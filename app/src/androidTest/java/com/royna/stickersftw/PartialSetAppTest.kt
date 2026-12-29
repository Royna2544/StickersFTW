package com.royna.stickersftw

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.data.SettingsRepository
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.data.local.AppDatabase
import com.royna.stickersftw.data.model.PackOperationProgress
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.network.TelegramBackendConfig
import com.royna.stickersftw.operation.PackOperationController
import com.royna.stickersftw.sync.FakeTelegram
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** One part of a large set, and the others fetched from My Packs, through the
 * real screens, service and a stand-in for the Telegram server. */
@RunWith(AndroidJUnit4::class)
class PartialSetAppTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val telegram = FakeTelegram(setName = "PartialSet", count = 40)
    private val packs = AppDatabase.getInstance(context).packDao()
    private val repository = StickerPackRepository(context)
    private val settings = SettingsRepository(context)
    private val originalSettings = runBlocking { settings.settings.first() }
    private val originalPacks = runBlocking { packs.getAllIds().toSet() }

    @After
    fun restore() = runBlocking {
        (packs.getAllIds() - originalPacks).forEach { repository.deletePack(it) }
        settings.setServerUrl(originalSettings.serverUrl)
        settings.setPingTestsEnabled(originalSettings.pingTestsEnabled)
        telegram.close()
    }

    private fun text(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun screenshot(name: String) {
        compose.waitForIdle()
        Thread.sleep(700)
        ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("screencap -p /sdcard/parts-$name.png"),
        ).use { it.readBytes() }
    }

    private fun awaitDescription(description: String, timeoutMillis: Long = 20_000) =
        compose.waitUntil(timeoutMillis) {
            compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }

    @Test
    fun theOtherPartIsListedAndImportedFromMyPacks() {
        runBlocking {
            settings.setServerUrl((telegram.backend as TelegramBackendConfig.ServerUrl).url)
            settings.setPingTestsEnabled(false)
            val first = repository.importAndConvert("part-one", telegram.backend, telegram.setName, 0).last()
            assertEquals(PackOperationProgress.Complete("part-one"), first)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithText(text(R.string.nav_my_packs)).performClick()
            compose.onNodeWithText(text(R.string.search_packs_placeholder)).performTextInput("Fake")
            awaitDescription(text(R.string.cd_part_imported, 1))
            awaitDescription(text(R.string.cd_part_not_imported, 2))
            screenshot("card")

            compose.onAllNodesWithText("Fake Cats").onFirst().performScrollTo().performClick()
            val importSecond = hasContentDescription(text(R.string.cd_import_part, 2))
            awaitDescription(text(R.string.cd_import_part, 2))
            compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText(text(R.string.pack_choose_part))))
                .performScrollToNode(importSecond)
            screenshot("sheet")
            compose.onNode(importSecond).performClick()

            compose.waitUntil(20_000) {
                compose.onAllNodesWithText(text(R.string.conversion_title)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitUntil(180_000) {
                compose.onAllNodesWithText(text(R.string.action_open_my_packs)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitUntil(20_000) { !PackOperationController.isRunning }
            val saved = runBlocking { (packs.getAllIds() - originalPacks).map { packs.getPack(it)!! } }
            assertEquals(listOf(0, 1), saved.map { it.importPartIndex }.sorted())
            assertEquals(setOf(PackStatus.Ready.name), saved.map { it.status }.toSet())
            assertEquals(setOf("Fake Cats (Part 1/2)", "Fake Cats (Part 2/2)"), saved.map { it.title }.toSet())

            compose.onNodeWithText(text(R.string.action_open_my_packs)).performScrollTo().performClick()
            compose.waitUntil(20_000) {
                compose.onAllNodesWithText(
                    text(
                        R.string.pack_parts_summary,
                        context.resources.getQuantityString(R.plurals.parts_count, 2, 2),
                        context.resources.getQuantityString(R.plurals.stickers_count, 40, 40),
                    ),
                ).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodesWithContentDescription(text(R.string.cd_part_not_imported, 2)).fetchSemanticsNodes()
                .let { assertEquals(0, it.size) }
            screenshot("complete")
        }
    }
}
