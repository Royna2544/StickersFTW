package com.royna.stickersftw.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.R
import com.royna.stickersftw.model.StickerGridItem
import com.royna.stickersftw.model.StickerSound
import com.royna.stickersftw.model.StickerSoundSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StickerGridScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun lottieVisualEditingAndDeletingAtMinimumAreDisabled() {
        composeRule.setContent {
            MaterialTheme {
                StickerGridScreen(
                    packTitle = "Pack",
                    stickers = stickers(3).mapIndexed { index, item ->
                        if (index == 0) item.copy(canEditVisual = false) else item
                    },
                    onBack = {},
                )
            }
        }

        composeRule
            .onNodeWithContentDescription(context.getString(R.string.sticker_editor_sticker, 1))
            .performClick()

        composeRule.onNodeWithText(context.getString(R.string.sticker_editor_edit_visual))
            .assertIsNotEnabled()
        composeRule.onNodeWithText(
            context.getString(R.string.sticker_editor_visual_unavailable),
        ).fetchSemanticsNode()
        composeRule.onNodeWithText(
            context.getString(R.string.sticker_editor_delete_minimum),
        ).fetchSemanticsNode()
    }

    @Test
    fun aStickerWithoutClipAudioOffersOnlySilenceOrAFile() {
        composeRule.setContent {
            MaterialTheme {
                StickerGridScreen(packTitle = "Pack", stickers = stickers(3), onBack = {})
            }
        }
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.sticker_editor_sticker, 1))
            .performClick()

        composeRule.onNodeWithText(context.getString(R.string.sticker_sound_none))
            .assertIsSelected()
        composeRule.onNodeWithText(context.getString(R.string.sticker_sound_file))
            .assertIsNotSelected()
        composeRule.onNodeWithText(context.getString(R.string.sticker_sound_clip))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(R.string.sticker_sound_play))
            .assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.sticker_sound_body)).assertExists()
    }

    @Test
    fun soundChoicesActOnTheOpenedSticker() {
        val used = mutableListOf<Long>()
        val cleared = mutableListOf<Long>()
        val items = stickers(3).mapIndexed { index, item ->
            if (index == 1) {
                item.copy(sound = StickerSound("/missing.opus", StickerSoundSource.File, "meme.mp3"))
            } else {
                item
            }
        }
        composeRule.setContent {
            MaterialTheme {
                StickerGridScreen(
                    packTitle = "Pack",
                    stickers = items,
                    onBack = {},
                    clipHasSound = { true },
                    onUseClipSound = used::add,
                    onClearSound = cleared::add,
                    whatsappPlaysSounds = false,
                )
            }
        }
        fun open() = composeRule
            .onNodeWithContentDescription(context.getString(R.string.sticker_editor_sticker, 2), substring = true)
            .performClick()

        open()
        composeRule.onNodeWithText("meme.mp3", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.sticker_sound_unsupported)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.sticker_sound_clip))
            .performScrollTo()
            .performClick()
        composeRule.runOnIdle { assertEquals(listOf(items[1].rowId), used) }

        open()
        composeRule.onNodeWithText(context.getString(R.string.sticker_sound_none))
            .performScrollTo()
            .performClick()
        composeRule.runOnIdle { assertEquals(listOf(items[1].rowId), cleared) }
    }

    @Test
    fun accessibilityMoveActionCommitsTheNewStableIdOrder() {
        var committed: List<Long>? = null
        composeRule.setContent {
            MaterialTheme {
                StickerGridScreen(
                    packTitle = "Pack",
                    stickers = stickers(4),
                    onBack = {},
                    onReorder = { order ->
                        committed = order
                        true
                    },
                )
            }
        }

        val actions = composeRule
            .onNodeWithContentDescription(context.getString(R.string.sticker_editor_sticker, 2))
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        composeRule.runOnIdle {
            val moveEarlier = actions.first {
                it.label == context.getString(R.string.sticker_editor_move_earlier)
            }
            assertTrue(moveEarlier.action())
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            committed == listOf(2L, 1L, 3L, 4L)
        }
    }

    @Test
    fun replayedRemixDeleteOffersUndoOnTheDestinationGrid() {
        var undone = false
        var consumed = false
        val destinationStickers = mutableStateOf(emptyList<StickerGridItem>())
        composeRule.setContent {
            MaterialTheme {
                StickerGridScreen(
                    packTitle = "Remix",
                    stickers = destinationStickers.value,
                    onBack = {},
                    pendingUndo = StickerEditorPendingUndo.Delete,
                    onUndo = { undone = true },
                    onPendingUndoConsumed = { consumed = true },
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.action_undo)).assertIsDisplayed()
        composeRule.runOnIdle { destinationStickers.value = stickers(3) }
        composeRule.onNodeWithContentDescription(
            context.getString(R.string.sticker_editor_sticker, 1),
        ).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.action_undo)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { undone && consumed }
    }

    private fun stickers(count: Int): List<StickerGridItem> =
        (1..count).map { value ->
            StickerGridItem(
                rowId = value.toLong(),
                position = value - 1,
                path = "/missing/$value.webp",
                emoji = "🙂",
                isVideo = false,
                isTray = value == 1,
                canEditVisual = true,
            )
        }
}
