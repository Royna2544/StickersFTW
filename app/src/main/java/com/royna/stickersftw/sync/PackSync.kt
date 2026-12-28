package com.royna.stickersftw.sync

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.data.local.AppDatabase
import com.royna.stickersftw.data.model.PackOperationProgress
import com.royna.stickersftw.model.ConversionBias
import com.royna.stickersftw.network.TelegramBackendConfig
import com.royna.stickersftw.operation.PackOperationController
import com.royna.stickersftw.operation.PackOperationRequest
import com.royna.stickersftw.operation.PackOperationService
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

data class SyncUiState(
    val saved: SyncState = SyncState(),
    val isSyncing: Boolean = false,
    /** Telegram packs from other devices still to be downloaded. */
    val waiting: Int = 0,
)

/** Keeps this device's packs in step with the user's own Google Drive. One
 * per process, because two runs at once would work from the same notes. */
class PackSync internal constructor(
    private val context: Context,
    private val database: AppDatabase,
    private val preferences: SyncPreferences,
    private val openCloud: (AccessTokens) -> CloudStore,
    private val tokensFor: (email: String) -> AccessTokens,
    private val schedule: (PackSync, soon: Boolean, anyNetwork: Boolean) -> Unit,
) {
    enum class Outcome { Done, TryAgain }

    private val store = SyncPackStore(context, database)
    private val mutex = Mutex()
    private val isSyncing = MutableStateFlow(false)

    /** For what must not stop halfway because a screen was closed. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val isRunning: Boolean get() = isSyncing.value

    val state: Flow<SyncUiState> =
        combine(preferences.state, isSyncing, database.syncDao().observePendingCount(), ::SyncUiState)

    // ---- Turning it on and off ----------------------------------------------

    sealed interface SignInStep {
        data object Done : SignInStep
        data class AskUser(val screen: PendingIntent) : SignInStep
        data class Failed(val reason: DriveAuthorization.Reason, val detail: String) : SignInStep

        /** Signed in, but Drive then refused or could not be reached. */
        data class DriveFailed(val problem: SyncProblem) : SignInStep
    }

    /** @param sameAccount to renew access that ran out, instead of choosing an
     * account. */
    suspend fun signIn(sameAccount: Boolean): SignInStep {
        val email = if (sameAccount) preferences.current().email else null
        return continueSignIn(DriveAuthorization(context).request(email))
    }

    suspend fun finishSignIn(answer: Intent?): SignInStep =
        continueSignIn(DriveAuthorization(context).readAnswer(answer))

    private suspend fun continueSignIn(result: DriveAuthorization.Result): SignInStep = when (result) {
        is DriveAuthorization.Result.AskUser -> SignInStep.AskUser(result.screen)
        is DriveAuthorization.Result.Failed -> SignInStep.Failed(result.reason, result.detail)
        is DriveAuthorization.Result.Allowed -> try {
            turnOn(object : AccessTokens {
                override suspend fun get() = result.token
                override suspend fun invalidate(token: String) = Unit
            })
            SignInStep.Done
        } catch (error: CloudException) {
            SignInStep.DriveFailed(problemFor(error))
        }
    }

    internal suspend fun turnOn(tokens: AccessTokens) {
        val cloud = openCloud(tokens)
        val account = cloud.account()
        mutex.withLock {
            engine(cloud).clearTurnedOff()
            // Notes from another account's folder would read as deletions here.
            if (account.id != preferences.current().accountId) store.reset(keepNotes = false) else store.prepareToResume()
            preferences.turnOn(account)
        }
        schedule(this, true, true)
    }

    suspend fun turnOff() {
        SyncWorker.cancel(context)
        mutex.withLock {
            preferences.turnOff()
            store.reset(keepNotes = true)
        }
    }

    /** @return null when it worked. */
    suspend fun deleteCloudCopy(): SyncProblem? {
        SyncWorker.cancel(context)
        return scope.async {
            mutex.withLock {
                isSyncing.value = true
                try {
                    engine(openCloud(tokensFor(preferences.current().email))).deleteCloudCopy()
                    preferences.turnOff()
                    store.reset(keepNotes = false)
                    null
                } catch (error: CloudException) {
                    problemFor(error)
                } finally {
                    isSyncing.value = false
                }
            }
        }.await()
    }

    suspend fun setUseMobileData(allowed: Boolean) {
        preferences.setUseMobileData(allowed)
        if (allowed) schedule(this, true, true)
    }

    internal suspend fun mayUseMobileData(): Boolean = preferences.current().useMobileData

    // ---- Syncing ---------------------------------------------------------------

    suspend fun run(): Outcome {
        val outcome = mutex.withLock { runLocked() }
        startDownloads()
        return outcome
    }

    private suspend fun runLocked(): Outcome {
        val state = preferences.current()
        if (!state.isOn) return Outcome.Done
        isSyncing.value = true
        return try {
            val report = withContext(Dispatchers.IO) { engine(openCloud(tokensFor(state.email))).run() }
            val problem = when {
                report.storageFull -> SyncProblem.StorageFull
                report.needsNewerApp > 0 -> SyncProblem.NeedsNewerApp
                else -> null
            }
            preferences.synced(System.currentTimeMillis(), report.cloudBytes, problem)
            if (report.skipped > 0) Outcome.TryAgain else Outcome.Done
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: TurnedOffElsewhereException) {
            preferences.turnOff(SyncProblem.TurnedOffElsewhere)
            store.reset(keepNotes = false)
            Outcome.Done
        } catch (error: Exception) {
            Log.w(TAG, "Sync stopped", error)
            val problem = problemFor(error)
            preferences.setProblem(problem)
            if (problem == SyncProblem.Offline) Outcome.TryAgain else Outcome.Done
        } finally {
            isSyncing.value = false
        }
    }

    private fun engine(cloud: CloudStore) = PackSyncEngine(cloud, store, PackOperationController::isRunningOn)

    private fun problemFor(error: Exception): SyncProblem = when (error) {
        is CloudException.SignInNeeded -> SyncProblem.SignInNeeded
        is CloudException.StorageFull -> SyncProblem.StorageFull
        is CloudException.NotConfigured -> SyncProblem.NotConfigured
        is IOException -> SyncProblem.Offline
        else -> SyncProblem.Unexpected
    }

    /** Asked for by name, so it does not wait for Wi-Fi. */
    fun syncNow() = schedule(this, true, true)

    /** Along with refreshing My Packs, which is no reason to spend mobile data
     * the user wanted to save. */
    fun refresh() = schedule(this, true, false)

    /** Downloads cut off along with the app are not failures. */
    suspend fun resumeInterruptedDownloads() = store.retryFailedDownloads()

    /** Something may have changed elsewhere while the app was closed. */
    suspend fun onAppVisible() {
        val state = preferences.current()
        if (!state.isOn) return
        val age = System.currentTimeMillis() - state.lastSyncedAtMillis
        if (age !in 0..TimeUnit.MINUTES.toMillis(RECENT_MINUTES)) schedule(this, true, false)
        startDownloads()
    }

    /** Saves changes made on this device a little after they stop coming. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    internal fun watchLocalChanges(scope: CoroutineScope) {
        scope.launch {
            preferences.state.map { it.isOn }.distinctUntilChanged()
                .flatMapLatest { isOn ->
                    if (!isOn) {
                        emptyFlow()
                    } else {
                        database.invalidationTracker.createFlow("packs", "stickers", emitInitialState = false)
                    }
                }
                .debounce(CHANGE_PAUSE_MILLIS)
                .collect {
                    // Most writes are this app noting what WhatsApp has, or
                    // sync's own.
                    if (store.hasUnsavedChanges()) schedule(this@PackSync, false, false)
                }
        }
    }

    // ---- Downloading Telegram packs ----------------------------------------------

    /** Starts on the packs other devices added. They go through the same
     * service as any import, one at a time. */
    suspend fun startDownloads() {
        if (PackOperationController.isRunning || !preferences.current().isOn || !mayDownload()) return
        val next = nextDownload(emptySet()) ?: return
        try {
            PackOperationService.start(context, next)
        } catch (error: IllegalStateException) {
            // Not allowed with the app in the background. Opening it starts them.
            Log.i(TAG, "Downloads wait for the app to be opened", error)
        }
    }

    internal suspend fun nextDownload(skip: Set<String>): PackOperationRequest.Download? =
        store.nextDownload(skip)?.let { PackOperationRequest.Download(it.packId, it.title) }

    @SuppressLint("MissingPermission") // Merged in from WorkManager.
    internal suspend fun mayDownload(): Boolean {
        if (preferences.current().useMobileData) return true
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return true
        return !connectivity.isActiveNetworkMetered
    }

    internal suspend fun download(
        packId: String,
        packs: StickerPackRepository,
        backendConfig: TelegramBackendConfig,
        bias: ConversionBias,
    ): Flow<PackOperationProgress> {
        val download = store.download(packId) ?: return emptyFlow()
        return packs.importFromOtherDevice(packId, backendConfig, download.content, bias).onEach { progress ->
            if (progress is PackOperationProgress.Complete) {
                try {
                    store.finishDownload(packId)
                } catch (_: PackChangedException) {
                    // Edited the moment it arrived. It stays noted as pending,
                    // and nextDownload finishes it without fetching it again.
                }
            }
        }
    }

    /** The download was cut short, not refused. */
    internal suspend fun putBack(packId: String) = store.setWaiting(packId)

    companion object {
        private const val TAG = "PackSync"
        private const val RECENT_MINUTES = 10L
        private const val CHANGE_PAUSE_MILLIS = 15_000L

        @Volatile
        @SuppressLint("StaticFieldLeak") // Holds the application context.
        private var instance: PackSync? = null

        fun get(context: Context): PackSync = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        /** Lets a test connect the running app to a Drive of its own. */
        @VisibleForTesting
        internal fun replace(replacement: PackSync?) = synchronized(this) { instance = replacement }

        private fun create(context: Context): PackSync {
            val client by lazy {
                OkHttpClient.Builder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .writeTimeout(60, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build()
            }
            val authorization = DriveAuthorization(context)
            return PackSync(
                context = context,
                database = AppDatabase.getInstance(context),
                preferences = SyncPreferences(context),
                openCloud = { tokens -> DriveCloudStore(tokens, client) },
                tokensFor = authorization::tokensFor,
                schedule = { sync, soon, anyNetwork -> SyncWorker.enqueue(context, sync, soon, anyNetwork) },
            ).also { it.watchLocalChanges(CoroutineScope(SupervisorJob() + Dispatchers.Default)) }
        }
    }
}
