package com.royna.stickersftw.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Material's boundary between a compact and a medium window. */
private val WIDE_LAYOUT_MIN_WIDTH = 600.dp
private val READABLE_WIDTH = 600.dp
private val POPUP_WIDTH = 640.dp

/** Whether there is room for two columns: an unfolded foldable, a tablet, or a
 * phone on its side. Follows the window, so split screen counts as narrow. */
@Composable
fun isWideLayout(): Boolean = LocalWindowInfo.current.containerDpSize.width >= WIDE_LAYOUT_MIN_WIDTH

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
    if (isWideLayout()) {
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
                Box(Modifier.padding(top = 22.dp)) { content() }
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
