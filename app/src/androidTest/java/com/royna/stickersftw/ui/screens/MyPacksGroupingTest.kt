package com.royna.stickersftw.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.R
import com.royna.stickersftw.model.ConversionUiState
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.model.StickerPack
import com.royna.stickersftw.model.WhatsappFreshnessState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MyPacksGroupingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sourceTitle = "Birds"
    private val first = StickerPack(
        id = "saved-first",
        title = sourceTitle + context.getString(R.string.pack_part_suffix, 1, 2),
        sourceTitle = sourceTitle,
        author = "@BirdsPack",
        origin = PackOrigin.Imported,
        telegramSetName = "BirdsPack",
        importPartIndex = 0,
        sourcePartIndex = 0,
        stickerCount = 30,
        isAnimated = false,
        isPinned = true,
        status = PackStatus.Ready,
    )
    private val second = first.copy(
        id = "saved-second",
        title = sourceTitle + context.getString(R.string.pack_part_suffix, 2, 2),
        telegramSetName = "birdspack",
        importPartIndex = 1,
        sourcePartIndex = 1,
        stickerCount = 6,
        isPinned = false,
        updateAvailable = true,
        whatsappFreshness = WhatsappFreshnessState.Current,
    )
    private val opened = mutableListOf<String>()
    private val resumed = mutableListOf<String>()
    private val pinChanges = mutableListOf<String>()
    private val updates = mutableListOf<String>()

    @Test
    fun onlyTheCardOfTheOpenPackIsMarked() {
        val other = first.copy(id = "other", title = "Other pack", telegramSetName = "other", importPartIndex = 0, sourcePartIndex = null)
        // The open pack is a part, so its group's card is the one to mark.
        showPacks(packs = listOf(second, first, other), openPackId = second.id)

        composeRule.onNode(isSelected()).assertTextContains(sourceTitle)
        composeRule.onNodeWithText("Other pack").assert(!isSelectable())
    }

    @Test
    fun differentlyCasedSetNamesShareOneCardAndSelectionOpensTheSavedPart() {
        showPacks(ConversionUiState(packId = first.id, isRunning = true, progress = 0.4f))
        composeRule.onAllNodesWithText(sourceTitle).assertCountEquals(1)
        composeRule.onAllNodesWithText(first.title).assertCountEquals(0)
        composeRule.onAllNodesWithText(second.title).assertCountEquals(0)
        openGroup()

        scrollToPart(1)
        scrollToPart(2)
        composeRule.onNodeWithText(partLabel(2)).performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(second.id), opened)
            assertTrue(resumed.isEmpty())
        }
    }

    @Test
    fun mixedDestinationsShowProgressOnTheGroupAndIndividualStatusesInTheSheet() {
        showPacks()
        composeRule.onNodeWithText(context.getString(R.string.telegram_imported)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.pack_parts_whatsapp_added, 1, 2))
            .assertIsDisplayed()
        composeRule.onAllNodesWithText(context.getString(R.string.freshness_whatsapp_current))
            .assertCountEquals(0)
        openGroup()

        scrollToPart(1)
        composeRule.onNodeWithText(context.getString(R.string.freshness_whatsapp_not_added))
            .performScrollTo().assertIsDisplayed()
        scrollToPart(2)
        composeRule.onNodeWithText(context.getString(R.string.freshness_whatsapp_current))
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun stalePartsAreCountedSeparatelyFromMissingAndCurrentParts() {
        val stale = first.copy(
            id = "stale",
            importPartIndex = 2,
            sourcePartIndex = 2,
            whatsappFreshness = WhatsappFreshnessState.NeedsRefresh,
        )
        showPacks(packs = listOf(first, second, stale))
        composeRule.onNodeWithText(context.getString(R.string.pack_parts_whatsapp_needs_refresh, 1, 3))
            .assertIsDisplayed()
        composeRule.onAllNodesWithText(context.getString(R.string.freshness_whatsapp_current))
            .assertCountEquals(0)
    }

    @Test
    fun choosingTheRunningPartResumesItsConversion() {
        showPacks(ConversionUiState(packId = first.id, isRunning = true, progress = 0.4f))
        openGroup()
        scrollToPart(1)
        composeRule.onNodeWithText(partLabel(1)).performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(first.id), resumed)
            assertTrue(opened.isEmpty())
        }
    }

    @Test
    fun pinnedFilterLeavesASinglePartThatOpensDirectly() {
        showPacks()
        composeRule.onNodeWithText(context.getString(R.string.pack_filter_pinned)).performClick()
        composeRule.onNodeWithText(first.title).performScrollTo().performClick()

        composeRule.runOnIdle { assertEquals(listOf(first.id), opened) }
    }

    private val imports = mutableListOf<Triple<String, Int, Int>>()

    @Test
    fun aPartlyImportedSetShowsAndOffersWhatIsMissing() {
        // 65 stickers come in three parts.
        val only = second.copy(sourceStickerCount = 65)
        showPacks(packs = listOf(only))
        composeRule.onNodeWithText(
            context.getString(
                R.string.pack_parts_imported_summary, 1, 3,
                context.resources.getQuantityString(R.plurals.stickers_count, 6, 6),
            ),
        ).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.cd_part_not_imported, 1)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.cd_part_imported, 2)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.cd_part_not_imported, 3)).assertIsDisplayed()

        openGroup()
        val importThird = hasContentDescription(context.getString(R.string.cd_import_part, 3))
        composeRule.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText(partLabel(1))))
            .performScrollToNode(importThird)
        composeRule.onNode(importThird).performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(Triple(only.id, 2, 3)), imports)
            assertTrue(opened.isEmpty())
        }
        // The sheet makes way for the import.
        composeRule.onNode(importThird).assertDoesNotExist()
    }

    @Test
    fun filteringShowsOnlyWhatIsHere() {
        showPacks(packs = listOf(first.copy(sourceStickerCount = 65)))
        composeRule.onNodeWithText(context.getString(R.string.pack_filter_pinned)).performClick()
        composeRule.onNodeWithText(first.title).performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(listOf(first.id), opened) }
    }

    @Test
    fun unpinFromTheFirstMenuTargetsOnlyThePinnedPart() {
        showPacks()
        openGroup()
        openPartMenu(1)
        composeRule.onNodeWithText(context.getString(R.string.action_unpin)).performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(first.id), pinChanges)
            assertTrue(opened.isEmpty())
        }
    }

    @Test
    fun reviewUpdateFromTheSecondMenuTargetsOnlyTheUpdatedPart() {
        showPacks()
        openGroup()
        openPartMenu(2)
        composeRule.onNodeWithText(context.getString(R.string.action_review_update)).performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(second.id), updates)
            assertTrue(opened.isEmpty())
        }
    }

    private fun openGroup() {
        composeRule.onNodeWithText(sourceTitle).performScrollTo().performClick()
    }

    private fun partLabel(number: Int) = context.getString(R.string.pack_part_number, number)

    private fun openPartMenu(number: Int) {
        scrollToPart(number)
        composeRule.onNode(
            hasContentDescription(context.getString(R.string.cd_pack_menu)) and
                hasAnyAncestor(hasText(partLabel(number))),
        ).performScrollTo().performClick()
    }

    private fun scrollToPart(number: Int) {
        // Only the sheet's list contains part labels. Its second row can be offscreen.
        val anyPart = hasText(partLabel(1)) or hasText(partLabel(2))
        composeRule.onNode(hasScrollToIndexAction() and hasAnyDescendant(anyPart))
            .performScrollToNode(hasText(partLabel(number)))
        composeRule.onNodeWithText(partLabel(number)).assertIsDisplayed()
    }

    private fun showPacks(
        active: ConversionUiState = ConversionUiState(),
        packs: List<StickerPack> = listOf(second, first),
        openPackId: String? = null,
    ) {
        composeRule.setContent {
            MaterialTheme {
                MyPacksScreen(
                    packs = packs,
                    onOpenPack = { opened += it },
                    onTogglePinned = { pinChanges += it },
                    onDeletePack = {},
                    isRefreshing = false,
                    onRefresh = {},
                    onRequestUpdate = { updates += it },
                    onDisableUpdates = {},
                    contentPadding = PaddingValues(),
                    activeConversion = active,
                    onResumeConversion = { resumed += it },
                    openPackId = openPackId,
                    onImportPart = { pack, index, count -> imports += Triple(pack.id, index, count) },
                )
            }
        }
    }
}
