package com.royna.stickersftw

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.data.SettingsRepository
import com.royna.stickersftw.model.ConversionUiState
import com.royna.stickersftw.notifications.PackOperationNotifier
import com.royna.stickersftw.operation.PackOperationController
import com.royna.stickersftw.operation.PackOperationRequest
import com.royna.stickersftw.operation.PackOperationService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PackOperationNotificationTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private val settings = SettingsRepository(context)
    private var originalPing = false
    private val originalState = PackOperationController.state.value
    private val success = "test-success"
    private val failure = "test-failure"
    private val ids = setOf(success, failure).map(PackOperationNotifier::idFor)

    @Before
    fun prepare() {
        runBlocking {
            originalPing = settings.settings.first().pingTestsEnabled
            settings.setPingTestsEnabled(false)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        PackOperationNotifier.ensureChannel(context)
    }

    @After
    fun restore() {
        notices().forEach { manager.cancel(it.tag, it.id) }
        PackOperationController.publish(originalState)
        runBlocking { settings.setPingTestsEnabled(originalPing) }
    }

    private fun notices() = manager.activeNotifications.filter { it.id in ids }

    @SuppressLint("MissingPermission") // Granted to the test app in prepare().
    @Test
    fun launcherAndRecentsClearResultsButKeepProgressAndOtherNotifications() {
        PackOperationNotifier.showSuccess(context, success, "Success", "Ready")
        PackOperationNotifier.showFailure(context, failure, "Failure", "Failed")
        compose.waitUntil(5_000) { notices().size == 2 }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(5_000) { notices().isEmpty() }
            scenario.moveToState(Lifecycle.State.CREATED)
            PackOperationNotifier.showSuccess(context, success, "Success", "Ready again")
            val id = PackOperationNotifier.idFor(success)
            val progress = PackOperationNotifier.buildProgress(context, success, "Retry", "Working", 0.4f)
            manager.notify(id, progress)
            manager.notify("other", id, progress)
            compose.waitUntil(5_000) { notices().size == 3 }

            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(5_000) { notices().size == 2 }
            assertEquals(setOf(null, "other"), notices().map { it.tag }.toSet())
            assertTrue(notices().all { it.isOngoing })
        }
    }

    @Test
    fun failedServiceLeavesOnlyADismissibleResultAndTapOpensItsError() {
        // ActivityScenario tracks lifecycle callbacks by Intent.filterEquals.
        // Use the same explicit component as the notification so onNewIntent
        // does not detach the scenario from the activity it must close.
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            // A missing pack fails locally without making a network request.
            scenario.onActivity {
                PackOperationService.start(it, PackOperationRequest.Reconvert(failure, "Missing"))
            }
            compose.waitUntil(10_000) {
                val notice = notices().singleOrNull()
                notice != null && !notice.isOngoing &&
                    notice.notification.flags and Notification.FLAG_FOREGROUND_SERVICE == 0 &&
                    PackOperationController.state.value.packId == failure &&
                    PackOperationController.state.value.errorMessage != null
            }
            // Here the visible instrumentation target sends the tap instead
            // of System UI. Recent Android versions require sender opt-in.
            val tap = checkNotNull(notices().single().notification.contentIntent)
            if (Build.VERSION.SDK_INT >= 34) {
                val options = ActivityOptions.makeBasic()
                @Suppress("DEPRECATION")
                options.pendingIntentBackgroundActivityStartMode = if (Build.VERSION.SDK_INT >= 36) {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
                } else {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                tap.send(context, 0, null, null, null, null, options.toBundle())
            } else {
                tap.send()
            }
            awaitText(R.string.err_pack_not_ready_for_reconversion)
            compose.waitUntil(5_000) { notices().isEmpty() }
        }
    }

    @Test
    fun staleNotificationOpensPackDetailEvenWhenAnotherOperationIsCurrent() {
        PackOperationController.publish(ConversionUiState(packId = success, isComplete = true))
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_PACK_ID, failure)
        ActivityScenario.launch<MainActivity>(intent).use {
            // This fixture has no row. The detail screen must report that
            // instead of claiming this pack completed the other operation.
            awaitText(R.string.pack_detail_not_found)
        }
    }

    private fun awaitText(resource: Int) {
        val text = context.getString(resource)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
