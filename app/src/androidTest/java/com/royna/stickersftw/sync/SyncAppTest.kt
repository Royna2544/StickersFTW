package com.royna.stickersftw.sync

import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.royna.stickersftw.MainActivity
import com.royna.stickersftw.R
import com.royna.stickersftw.data.SettingsRepository
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.data.local.AppDatabase
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.operation.PackOperationController
import com.royna.stickersftw.operation.PackOperationRequest
import com.royna.stickersftw.operation.PackOperationService
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The app itself, with its service and screens, next to another device. */
@RunWith(AndroidJUnit4::class)
class SyncAppTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val drive = FakeDrive()
    private val telegram = FakeTelegram()
    private val other = TestDevice(context, "other", drive.store())
    private val database = AppDatabase.getInstance(context)
    private val repository = StickerPackRepository(context)
    private val settings = SettingsRepository(context)
    private val originalSettings = runBlocking { settings.settings.first() }
    private val originalPacks = runBlocking { database.packDao().getAllIds().toSet() }
    private val preferencesFile = File(context.cacheDir, "sync-${UUID.randomUUID()}.preferences_pb")
    private val preferences = SyncPreferences(PreferenceDataStoreFactory.create(scope = scope) { preferencesFile })
    private val tokens = object : AccessTokens {
        override suspend fun get() = "token"
        override suspend fun invalidate(token: String) = Unit
    }
    private val sync = PackSync(
        context, database, preferences,
        openCloud = { drive.store() },
        tokensFor = { tokens },
        schedule = { sync, _, _ -> scope.launch { sync.run() } },
    )

    @Before
    fun prepare() = runBlocking {
        settings.setServerUrl((telegram.backend as com.royna.stickersftw.network.TelegramBackendConfig.ServerUrl).url)
        settings.setPingTestsEnabled(false)
        preferences.setUseMobileData(true)
        notifications.cancelAll()
        PackSync.replace(sync)
    }

    @After
    fun restore() = runBlocking {
        waitFor("the service to finish") { !PackOperationController.isRunning }
        PackSync.replace(null)
        (database.packDao().getAllIds() - originalPacks).forEach { repository.deletePack(it) }
        database.syncDao().clear()
        settings.setServerUrl(originalSettings.serverUrl)
        settings.setPingTestsEnabled(originalSettings.pingTestsEnabled)
        scope.cancel()
        preferencesFile.delete()
        listOf(other, drive, telegram).forEach { it.close() }
    }

    private fun waitFor(what: String, timeoutMillis: Long = 60_000, condition: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMillis
        while (!runBlocking { condition() }) {
            assertTrue("waited too long for $what", System.currentTimeMillis() < end)
            Thread.sleep(100)
        }
    }

    private suspend fun newPacks() = (database.packDao().getAllIds() - originalPacks).map { database.packDao().getPack(it)!! }
    private suspend fun statusOf(id: String) = database.packDao().getPack(id)?.status

    private suspend fun importOnOther(vararg stickers: Int) {
        other.repository.importAndConvertCustom(
            UUID.randomUUID().toString(), telegram.backend, telegram.setName, stickers.map { "file-$it" }.toSet(),
        ).last()
    }

    private fun text(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun awaitText(text: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    /** Kept in /sdcard for looking at; nothing is compared. */
    private fun screenshot(name: String) {
        compose.waitForIdle()
        Thread.sleep(700)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand("screencap -p /sdcard/sync-$name.png"),
        ).use { it.readBytes() }
    }

    @Test
    fun telegramPacksFromElsewhereDownloadOneAfterAnother() = runBlocking {
        importOnOther(0, 1, 2)
        importOnOther(1, 2, 3)
        other.sync()
        sync.turnOn(tokens)
        waitFor("both packs") { newPacks().count { it.status == PackStatus.Ready.name } == 2 }
        waitFor("the service to finish") { !PackOperationController.isRunning }
        assertEquals("me@example.com", preferences.current().email)
        assertEquals(null, preferences.current().problem)
        assertTrue("one notification per pack would be noise", notifications.activeNotifications.isEmpty())
        sync.run()
        other.sync()
        assertEquals(other.contents(), other.store.entries().associate { it.key to it.content?.state })
        assertFalse(other.store.hasUnsavedChanges())
    }

    @Test
    fun whatTheUserStartsGoesFirst() = runBlocking {
        importOnOther(0, 1, 2)
        other.sync()
        telegram.delayMillis = 1_500
        sync.turnOn(tokens)
        waitFor("the download to start") { PackOperationController.download.value.isRunning }
        val waiting = newPacks().single().id
        waitFor("the download to be under way") { statusOf(waiting) == PackStatus.Downloading.name }

        assertTrue(PackOperationController.canStart("mine"))
        telegram.delayMillis = 0
        PackOperationService.start(context, PackOperationRequest.Import("mine", "Mine", telegram.setName, 0))
        waitFor("the user's import") { statusOf("mine") == PackStatus.Ready.name }
        assertTrue(statusOf(waiting) in setOf(PackStatus.Waiting.name, PackStatus.Downloading.name))
        waitFor("the download to finish after it") { statusOf(waiting) == PackStatus.Ready.name }
        waitFor("the service to finish") { !PackOperationController.isRunning }
        // Its result is still there to be seen, not replaced by the download's.
        assertEquals("mine", PackOperationController.state.value.packId)
        assertTrue(PackOperationController.state.value.isComplete)
    }

    @Test
    fun anUnreachableServerLeavesPacksWaiting() = runBlocking {
        importOnOther(0, 1, 2)
        importOnOther(1, 2, 3)
        other.sync()
        telegram.isDown = true
        sync.turnOn(tokens)
        waitFor("the packs to be listed") { newPacks().size == 2 }
        Thread.sleep(2_000)
        waitFor("the service to give up") { !PackOperationController.isRunning }
        assertEquals(setOf(PackStatus.Waiting.name), newPacks().map { it.status }.toSet())
        telegram.isDown = false
        sync.onAppVisible()
        waitFor("both packs") { newPacks().count { it.status == PackStatus.Ready.name } == 2 }
    }

    /** From an edit, through the watcher and WorkManager, to Drive. */
    @Test
    fun aChangeHereIsSavedByItself() = runBlocking {
        val sync = PackSync(
            context, database, preferences, { drive.store() }, { tokens },
            schedule = { sync, soon, anyNetwork -> SyncWorker.enqueue(context, sync, soon, anyNetwork) },
        )
        PackSync.replace(sync)
        sync.turnOn(tokens)
        waitFor("the first sync") { preferences.current().lastSyncedAtMillis > 0 }
        sync.watchLocalChanges(scope)
        repository.importAndConvertCustom(
            "mine", telegram.backend, telegram.setName, setOf("file-0", "file-1", "file-2"),
        ).last()
        assertEquals(0, drive.files.count { "fakecats" in it.name })
        waitFor("the change to be saved") { drive.files.count { "fakecats" in it.name } == 1 }
        waitFor("it to be noted here") { !SyncPackStore(context, database).hasUnsavedChanges() }
        sync.turnOff()
        repository.deletePack("mine")
        Thread.sleep(20_000)
        assertEquals("nothing is saved once it is off", 1, drive.files.count { "fakecats" in it.name })
    }

    @Test
    fun aDeviceWithoutPlayServicesIsToldSo() {
        val availability = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        assumeTrue(availability != ConnectionResult.SUCCESS)
        val step = runBlocking { sync.signIn(sameAccount = false) }
        assertEquals(DriveAuthorization.Reason.Unsupported, (step as PackSync.SignInStep.Failed).reason)
        assertFalse(runBlocking { preferences.current().isOn })
    }

    @Test
    fun settingsAndPacksShowWhatIsHappening() {
        runBlocking {
            other.createPack("Made elsewhere", listOf(Color.RED, Color.GREEN, Color.BLUE), moving = setOf(1))
            importOnOther(0, 1, 2)
            other.sync()
            preferences.setUseMobileData(false)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithText(text(R.string.nav_settings)).performClick()
            compose.onNodeWithText(text(R.string.action_sync_turn_on)).performScrollTo()
            screenshot("settings-off")

            telegram.isDown = true
            runBlocking { sync.turnOn(tokens) }
            awaitText("me@example.com")
            compose.onNodeWithText(text(R.string.action_sync_delete)).performScrollTo()
            waitFor("the packs") { newPacks().size == 2 }
            screenshot("settings-on")
            compose.onNodeWithText(text(R.string.action_sync_delete)).performClick()
            awaitText(text(R.string.sync_delete_body))
            screenshot("settings-delete")
            compose.onNodeWithText(text(R.string.action_cancel)).performClick()

            compose.onNodeWithText(text(R.string.nav_my_packs)).performClick()
            val search = compose.onNodeWithText(text(R.string.search_packs_placeholder))
            search.performTextInput("Fake")
            awaitText(text(R.string.pack_status_waiting))
            screenshot("packs-waiting")
            waitFor("the service to give up") { !PackOperationController.isRunning }

            // The pack made elsewhere: usable, but its video is not here.
            compose.onNodeWithText("Fake").performTextReplacement("elsewhere")
            awaitText("Made elsewhere")
            compose.onAllNodesWithText("Made elsewhere").onFirst().performClick()
            awaitText(text(R.string.sync_push_elsewhere))
            compose.onNodeWithText(text(R.string.sync_push_elsewhere)).performScrollTo()
            screenshot("pack-elsewhere")
            compose.onNode(hasText(text(R.string.action_delete_local_pack))).performScrollTo().performClick()
            awaitText(text(R.string.sync_delete_pack_title))
            screenshot("pack-delete")
            compose.onNodeWithText(text(R.string.action_cancel)).performClick()
            assertEquals(2, runBlocking { newPacks().size })
        }
    }
}
