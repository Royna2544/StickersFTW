package com.royna.stickersftw

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.data.SettingsRepository
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.model.BackendMode
import com.royna.stickersftw.notifications.PackOperationNotifier
import com.royna.stickersftw.operation.PackOperationController
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in on a disposable AVD running against tools/mock_botserver. */
@RunWith(AndroidJUnit4::class)
class MockBotServerFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val endpoint = "http://127.0.0.1:18080"

    private fun control(action: String): JSONObject {
        val connection = URL("$endpoint/_mock/$action").openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            if (action != "state") connection.requestMethod = "POST"
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(60_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun clickIcon(id: Int) =
        compose.onNodeWithContentDescription(context.getString(id)).performClick()

    private fun clickButton(id: Int) {
        val text = context.getString(id)
        awaitText(text)
        compose.onNodeWithText(text).performScrollTo().performClick()
    }

    @Test
    fun delayedPreviewImportLauncherReturnAndUpdate() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mockBotServer") == "true")
        val settings = SettingsRepository(context)
        val repository = StickerPackRepository(context)
        val original = runBlocking { settings.settings.first() }
        val previous = PackOperationController.state.value
        check(!previous.isRunning && runBlocking { repository.observePacks().first().isEmpty() }) {
            "Use a fresh emulator with an empty pack list"
        }
        control("reset")
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.uiAutomation.grantRuntimePermission(
                    context.packageName, Manifest.permission.POST_NOTIFICATIONS,
                )
            }
            runBlocking {
                settings.setServerUrl(endpoint)
                settings.setBackendMode(BackendMode.ServerUrl)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                clickIcon(R.string.cd_expand_actions)
                clickIcon(R.string.import_pack_card_label)
                val field = compose.onNode(hasSetTextAction())
                field.performTextReplacement("BrokenPack")
                control("hold-preview")
                clickButton(R.string.action_load_preview)
                compose.waitUntil(15_000) { control("state").getBoolean("waitingPreview") }
                field.performTextReplacement("https://t.me/addstickers/MockPack/?source=test#link")
                clickButton(R.string.action_load_preview)
                awaitText("Mock Pack")
                control("release")
                compose.onAllNodesWithText("Broken Pack").assertCountEquals(0)

                control("hold")
                clickButton(R.string.action_import_and_convert)
                clickButton(R.string.action_run_in_background)
                compose.waitUntil(30_000) { control("state").getBoolean("waitingDownload") }
                scenario.moveToState(Lifecycle.State.CREATED)
                val id = checkNotNull(PackOperationController.state.value.packId)
                val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
                fun notices() = manager.activeNotifications.filter { it.id == PackOperationNotifier.idFor(id) }
                control("release")
                compose.waitUntil(90_000) {
                    PackOperationController.state.value.isComplete && notices().any { !it.isOngoing }
                }

                // Reopen via the app icon, without sending the result PendingIntent.
                val component = ComponentName(context, MainActivity::class.java).flattenToString()
                val launch = instrumentation.uiAutomation.executeShellCommand(
                    "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $component",
                )
                val output = ParcelFileDescriptor.AutoCloseInputStream(launch).bufferedReader().use { it.readText() }
                check("Status: ok" in output) { output }
                compose.waitUntil(30_000) { scenario.state == Lifecycle.State.RESUMED && notices().isEmpty() }
                compose.onNodeWithText(context.getString(R.string.nav_my_packs)).performClick()
                val imported = context.getString(R.string.telegram_imported)
                val unpublished = context.getString(R.string.freshness_telegram_not_pushed)
                awaitText(imported)
                compose.onAllNodesWithText(unpublished).assertCountEquals(0)
                compose.onNodeWithText("Mock Pack").performClick()
                awaitText(context.getString(R.string.pack_detail_view_title))
                compose.onNodeWithText(imported).performScrollTo().assertIsDisplayed()
                compose.onAllNodesWithText(unpublished).assertCountEquals(0)

                control("update")
                clickIcon(R.string.cd_force_refresh)
                compose.waitUntil(30_000) {
                    runBlocking { repository.observePacks().first().single().updateAvailable }
                }
                clickIcon(R.string.cd_back)
                clickIcon(R.string.cd_pack_menu)
                compose.onNodeWithText(context.getString(R.string.action_review_update)).performClick()
                awaitText(context.getString(R.string.update_diff_section_added, 1))
                clickButton(R.string.action_update)
                // The controller may briefly still hold the first import's success.
                compose.waitUntil(90_000) {
                    val updated = runBlocking { repository.observePacks().first().single() }
                    updated.id == id && updated.stickerCount == 4 && !updated.updateAvailable
                }
                awaitText(context.getString(R.string.conversion_ready_title))
                clickButton(R.string.action_open_my_packs)
                awaitText(imported)
                compose.onNodeWithText(context.resources.getQuantityString(R.plurals.stickers_count, 4, 4))
                    .assertIsDisplayed()
            }
        } finally {
            runBlocking {
                if (!PackOperationController.isRunning) {
                    PackOperationController.state.value.packId?.takeIf { it != previous.packId }
                        ?.let { repository.deletePack(it) }
                    PackOperationController.publish(previous)
                }
                settings.setBackendMode(original.backendMode)
                settings.setServerUrl(original.serverUrl)
            }
            control("reset")
        }
    }
}
