package com.royna.stickersftw.operation

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.royna.stickersftw.R
import com.royna.stickersftw.data.SettingsRepository
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.data.model.PackOperationProgress
import com.royna.stickersftw.model.ConversionUiState
import com.royna.stickersftw.model.backendConfig
import com.royna.stickersftw.notifications.PackOperationNotifier
import com.royna.stickersftw.sync.PackSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs one pack operation as a foreground service.
 *
 * The work used to live in the ViewModel's scope, which meant it was only
 * ever as durable as the Activity: leaving the app put the process on the
 * shortlist for reclaim, and a conversion that takes six minutes is a long
 * time to ask someone to stare at a progress bar. A foreground service is
 * the only thing that actually tells Android this work matters.
 *
 * The notification is therefore no longer optional -- a foreground service
 * cannot run without one -- so it is posted the moment the operation starts
 * rather than when the user opts in. "Run in background" is now just a way
 * out of the screen; the work was never tied to it.
 *
 * Typed dataSync rather than shortService: shortService caps out at three
 * minutes and cannot be extended, and these routinely run past that. */
class PackOperationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var latestStartId = 0

    /** What is running, and the coroutine doing it. These, and
     * [replacement], are only touched on the main thread. */
    private var current: PackOperationRequest? = null
    private var work: Job? = null

    /** Takes over once [current] has stopped. */
    private var replacement: PackOperationRequest? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A second start still advances Android's start ID. Keep the active
        // job and its progress intact, then stop using the latest ID.
        latestStartId = startId
        val request = PackOperationRequest.readFrom(intent)
        val running = current
        if (running != null) {
            val isSameDownload = request is PackOperationRequest.Download && request.packId == running.packId
            if (request != null && running is PackOperationRequest.Download && !isSameDownload) {
                replacement = request
                announce(request)
                work?.cancel()
            }
            return START_NOT_STICKY
        }
        if (PackOperationController.isRunning) return START_NOT_STICKY

        if (request == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        PackOperationNotifier.ensureChannel(this)
        current = request
        announce(request)
        scope.launch { runAll(request) }
        return START_NOT_STICKY
    }

    /** Shows [request] as running before any of its work has begun. */
    private fun announce(request: PackOperationRequest) {
        PackOperationNotifier.dismissResult(this, request.packId)
        // Must happen within a few seconds of the start call or Android kills
        // the process, so it uses whatever is already known rather than
        // waiting for the first real progress.
        startForegroundCompat(request, getString(R.string.stage_starting), 0f)
        publish(
            request,
            ConversionUiState(
                packId = request.packId,
                stage = getString(R.string.stage_starting),
                isRunning = true,
                startedAtMillis = System.currentTimeMillis(),
            ),
        )
    }

    private fun publish(request: PackOperationRequest, state: ConversionUiState) {
        if (request is PackOperationRequest.Download) {
            PackOperationController.publishDownload(state)
        } else {
            PackOperationController.publish(state)
        }
    }

    /** Runs [first], then the packs sync still has to download. They follow
     * here instead of in a service of their own, because Android does not let
     * the app start one from the background. */
    private suspend fun runAll(first: PackOperationRequest) {
        val sync = PackSync.get(this)
        val attempted = mutableSetOf<String>()
        var request = first
        while (true) {
            current = request
            val isDownload = request is PackOperationRequest.Download
            if (isDownload) attempted += request.packId
            val result = runUnlessReplaced(request)

            var canDownloadMore = true
            if (isDownload && result?.progress !is PackOperationProgress.Complete) {
                // Out of reach is not the same as refused: that pack, like the
                // ones after it, can wait for a better moment.
                canDownloadMore = replacement != null || result != null && canReachTelegram()
                if (replacement != null || !canDownloadMore) {
                    sync.putBack(request.packId)
                    attempted -= request.packId
                }
            }
            // Asked for before looking at [replacement], which can still
            // appear while this suspends.
            val download = if (canDownloadMore && sync.mayDownload()) sync.nextDownload(attempted) else null
            val next = replacement ?: download
            val replaced = replacement != null
            replacement = null
            if (next == null) {
                // Serialize the handoff with Activity resume and subsequent
                // starts. The tagged result is independent of FGS progress.
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                conclude(request, result)
                current = null
                stopSelf(latestStartId)
                return
            }
            if (!replaced) announce(next)
            conclude(request, result)
            request = next
        }
    }

    private class Outcome(val progress: PackOperationProgress, val startedAt: Long, val slowFormat: Boolean)

    /** @return null when it was stopped to make way for something else. */
    private suspend fun runUnlessReplaced(request: PackOperationRequest): Outcome? = coroutineScope {
        // A child job, so that stopping this pack does not stop the loop.
        val running = async { runOne(request) }
        work = running
        try {
            running.await()
        } catch (cancelled: CancellationException) {
            ensureActive()
            null
        } finally {
            work = null
        }
    }

    private suspend fun runOne(request: PackOperationRequest): Outcome? {
        val startedAt = System.currentTimeMillis()
        var slowFormat = false
        var result: PackOperationProgress? = null
        withContext(Dispatchers.Default) {
            buildFlow(request).collect { progress ->
                if (progress is PackOperationProgress.Progress) {
                    if (progress.slowFormat) slowFormat = true
                    withContext(Dispatchers.Main) {
                        // Once replaced, the notification is the next one's.
                        if (replacement == null) report(request, progress, startedAt, slowFormat)
                    }
                } else {
                    result = progress
                }
            }
        }
        return result?.let { Outcome(it, startedAt, slowFormat) }
    }

    private fun report(
        request: PackOperationRequest,
        progress: PackOperationProgress,
        startedAt: Long,
        slowFormat: Boolean,
    ) {
        // The visible Conversion screen can dismiss the result as soon as the
        // UI state changes, so always post it first.
        notify(request, progress)
        publish(request, progress.toUiState(this, request.packId, startedAt, slowFormat))
    }

    private fun conclude(request: PackOperationRequest, result: Outcome?) {
        if (request is PackOperationRequest.Download) {
            // The pack itself shows how it went, and the next download may
            // already have been announced here.
            if (PackOperationController.download.value.packId == request.packId) {
                PackOperationController.publishDownload(ConversionUiState())
            }
        } else if (result != null) {
            report(request, result.progress, result.startedAt, result.slowFormat)
        }
    }

    private suspend fun canReachTelegram(): Boolean {
        val settings = SettingsRepository(applicationContext).settings.first()
        return StickerPackRepository(applicationContext).pingServer(settings.backendConfig)
    }

    private suspend fun buildFlow(request: PackOperationRequest): Flow<PackOperationProgress> {
        val settings = SettingsRepository(applicationContext).settings.first()
        val packs = StickerPackRepository(applicationContext)
        return when (request) {
            is PackOperationRequest.Import -> packs.importAndConvert(
                request.packId,
                settings.backendConfig,
                request.input,
                request.partIndex,
                settings.conversionBias,
                PackOperationController::askMixedPack,
            )
            is PackOperationRequest.ImportCustom -> packs.importAndConvertCustom(
                request.packId,
                settings.backendConfig,
                request.input,
                request.selectedIds,
                settings.conversionBias,
                PackOperationController::askMixedPack,
            )
            is PackOperationRequest.Update -> packs.applyPackUpdate(
                request.packId,
                settings.backendConfig,
                settings.conversionBias,
            )
            is PackOperationRequest.Reconvert -> packs.reconvertImportedPack(
                request.packId,
                settings.conversionBias,
            )
            is PackOperationRequest.Publish -> packs.publishPack(
                request.packId,
                request.pushToTelegram,
                request.addToWhatsapp,
                settings.backendConfig,
                settings.telegramUserId,
                settings.conversionBias,
            )
            is PackOperationRequest.AddStickers -> packs.addStickersToPack(
                request.packId,
                request.items,
                settings.conversionBias,
            )
            is PackOperationRequest.EditSticker -> packs.editSticker(
                request.packId,
                request.rowId,
                request.item,
                settings.conversionBias,
            )
            is PackOperationRequest.Download -> PackSync.get(this).download(
                request.packId,
                packs,
                settings.backendConfig,
                settings.conversionBias,
            )
        }
    }

    private fun notify(request: PackOperationRequest, progress: PackOperationProgress) {
        when (progress) {
            is PackOperationProgress.Progress ->
                startForegroundCompat(request, progress.stage, progress.fraction)
            is PackOperationProgress.Complete -> PackOperationNotifier.showSuccess(
                this,
                request.packId,
                request.packTitle,
                getString(R.string.conversion_ready_body),
            )
            is PackOperationProgress.Failed -> PackOperationNotifier.showFailure(
                this,
                request.packId,
                request.packTitle,
                progress.message,
            )
        }
    }

    /** Re-calling startForeground is how a foreground notification is
     * updated; posting it separately would leave the service's own copy
     * frozen at whatever it started with. */
    private fun startForegroundCompat(request: PackOperationRequest, stage: String, fraction: Float) {
        val notification = PackOperationNotifier.buildProgress(this, request.packId, request.packTitle, stage, fraction)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, PackOperationNotifier.idFor(request.packId), notification, type)
    }

    /** Android 15 and later allow this kind of service six hours a day in the
     * background, and stop the app if it does not end when told to. Only a
     * very long line of downloads could take that long. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        current?.let { request ->
            if (request is PackOperationRequest.Download) {
                PackOperationController.publishDownload(ConversionUiState())
            } else {
                val stopped = PackOperationProgress.Failed(getString(R.string.err_operation_interrupted))
                report(request, stopped, startedAt = 0L, slowFormat = false)
            }
        }
        current = null
        val app = applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            StickerPackRepository(app).failInterruptedOperations()
            PackSync.get(app).resumeInterruptedDownloads()
        }
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    companion object {
        fun start(context: Context, request: PackOperationRequest) {
            val intent = request.writeTo(Intent(context, PackOperationService::class.java))
            ContextCompat.startForegroundService(context, intent)
        }
    }
}

/** Mirrors a pipeline progress event into the shape the UI observes. Lives
 * here rather than in the ViewModel because the service is what produces it
 * now; the ViewModel only reads the result. */
private fun PackOperationProgress.toUiState(
    context: Context,
    packId: String,
    startedAtMillis: Long,
    slowFormat: Boolean,
): ConversionUiState = when (this) {
    is PackOperationProgress.Progress -> ConversionUiState(
        packId = packId,
        stage = stage,
        progress = fraction,
        isRunning = true,
        startedAtMillis = startedAtMillis,
        isSlowFormat = slowFormat,
    )
    is PackOperationProgress.Complete -> ConversionUiState(
        packId = packId,
        stage = context.getString(R.string.pack_status_ready),
        progress = 1f,
        isRunning = false,
        isComplete = true,
        startedAtMillis = startedAtMillis,
        isSlowFormat = slowFormat,
        splitPackId = splitPackId,
    )
    is PackOperationProgress.Failed -> ConversionUiState(
        packId = packId,
        stage = context.getString(R.string.pack_status_failed),
        isRunning = false,
        errorMessage = message,
        startedAtMillis = startedAtMillis,
        isSlowFormat = slowFormat,
    )
}
