package com.royna.stickersftw.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Material's boundary between a compact and a medium window. */
private val WIDE_LAYOUT_MIN_WIDTH = 600.dp
private val READABLE_WIDTH = 600.dp
private val POPUP_WIDTH = 640.dp

/** The narrowest an open pack still reads well beside the list. */
private val MIN_LIST_PANE_WIDTH = 320.dp
private val MAX_LIST_PANE_WIDTH = 480.dp
private val MIN_DETAIL_PANE_WIDTH = 330.dp

/** Set inside a pane, which can be narrow in a wide window. */
private val LocalPaneWidth = compositionLocalOf<Dp?> { null }

@Composable
private fun windowWidth(): Dp = LocalWindowInfo.current.containerDpSize.width

/** Whether there is room for two columns: an unfolded foldable, a tablet, or a
 * phone on its side. Follows the window, so split screen counts as narrow, and
 * inside a pane follows the pane. */
@Composable
fun isWideLayout(): Boolean = (LocalPaneWidth.current ?: windowWidth()) >= WIDE_LAYOUT_MIN_WIDTH

/** Whether [ListDetailPanes] shows both of its panes. */
@Composable
fun isTwoPaneLayout(): Boolean = windowWidth() >= MIN_LIST_PANE_WIDTH + MIN_DETAIL_PANE_WIDTH

/** Keeps a single-column form from running the full width of a wide window,
 * and centres it there. Does nothing on a phone. */
fun Modifier.readableWidth(): Modifier =
    fillMaxWidth()
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = READABLE_WIDTH)
        .fillMaxWidth()

/** Two groups of content, side by side when there is room and stacked when
 * there is not. */
@Composable
fun AdaptivePanes(
    spacing: Dp,
    modifier: Modifier = Modifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    first: @Composable ColumnScope.() -> Unit,
    second: @Composable ColumnScope.() -> Unit,
) {
    val arrangement = Arrangement.spacedBy(spacing)
    if (isWideLayout()) {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            Column(Modifier.weight(1f), arrangement, horizontalAlignment, first)
            Column(Modifier.weight(1f), arrangement, horizontalAlignment, second)
        }
    } else {
        Column(modifier.fillMaxWidth(), arrangement, horizontalAlignment) {
            first()
            second()
        }
    }
}

/** A list with the item opened from it on its right, or whichever of the two is
 * in use when there is only room for one.
 *
 * The list gets half the window, so the gap falls on the fold of a foldable.
 * Each pane is called from one place whatever the layout. Folding recreates
 * the Activity, and saved state is matched by position: were the detail called
 * from elsewhere when folded, the result of a photo picker or of WhatsApp's
 * Add dialog that was open at the time would have nowhere to go. */
@Composable
fun ListDetailPanes(
    isDetailOpen: Boolean,
    onCloseDetail: () -> Unit,
    /** Height of the bar along the bottom of both panes. Kept clear for the
     * detail here; the list is expected to pad itself. */
    bottomBarPadding: Dp,
    list: @Composable BoxScope.() -> Unit,
    detail: @Composable () -> Unit,
) {
    val isTwoPane = isTwoPaneLayout()
    val listState = rememberSaveableStateHolder()
    BackHandler(enabled = isDetailOpen && !isTwoPane, onBack = onCloseDetail)

    Row(Modifier.fillMaxSize()) {
        if (isTwoPane || !isDetailOpen) {
            val width = if (isTwoPane) {
                Modifier.width((windowWidth() / 2).coerceIn(MIN_LIST_PANE_WIDTH, MAX_LIST_PANE_WIDTH))
            } else {
                Modifier.fillMaxWidth()
            }
            Box(width.fillMaxHeight()) {
                // Keeps the scroll position and filters while a folded device
                // shows only the detail.
                listState.SaveableStateProvider("list") { list() }
            }
        }
        if (isTwoPane || isDetailOpen) {
            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (isTwoPane) {
                            Modifier
                                .padding(bottom = bottomBarPadding)
                                .consumeWindowInsets(PaddingValues(bottom = bottomBarPadding))
                                // The list is between this pane and the start edge.
                                .consumeWindowInsets(WindowInsets.systemBars.only(WindowInsetsSides.Start))
                        } else {
                            Modifier
                        },
                    ),
            ) {
                CompositionLocalProvider(LocalPaneWidth provides maxWidth) { detail() }
            }
        }
    }
}

/** A media preview with its controls, for the crop and range screens.
 *
 * The preview only gets the space the controls leave. Sized from the width
 * alone, a square one fills an unfolded screen and pushes the confirm button
 * off the bottom. */
@Composable
fun PreviewWithControls(
    previewAspectRatio: Float,
    modifier: Modifier = Modifier,
    instructions: @Composable ColumnScope.() -> Unit,
    preview: @Composable (Modifier) -> Unit,
    controls: @Composable ColumnScope.() -> Unit,
) {
    if (isWideLayout()) {
        Row(
            modifier = modifier.fillMaxSize().padding(22.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1.3f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                preview(Modifier.aspectRatio(previewAspectRatio))
            }
            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                instructions()
                controls()
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxSize().padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            instructions()
            preview(Modifier.weight(1f, fill = false).aspectRatio(previewAspectRatio))
            controls()
        }
    }
}

/** A bottom sheet on a phone, and a centred popup on a wide window, where a
 * sheet sits far from the middle and opens with most of its content below the
 * edge. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptivePopup(
    onDismissRequest: () -> Unit,
    skipPartiallyExpanded: Boolean = false,
    sheetGesturesEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    // The window's width even inside a pane, because a popup covers both.
    if (windowWidth() >= WIDE_LAYOUT_MIN_WIDTH) {
        Dialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier
                    .padding(24.dp)
                    .widthIn(max = POPUP_WIDTH)
                    // Takes the focus a new window hands out, which would
                    // otherwise go to a text field and raise the keyboard.
                    .focusTarget(),
                shape = RoundedCornerShape(28.dp),
                color = BottomSheetDefaults.ContainerColor,
            ) {
                // Stands in for the sheet's drag handle.
                Box(Modifier.padding(top = 22.dp)) {
                    CompositionLocalProvider(LocalPaneWidth provides null, content = content)
                }
            }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded),
            sheetGesturesEnabled = sheetGesturesEnabled,
        ) {
            content()
        }
    }
}
