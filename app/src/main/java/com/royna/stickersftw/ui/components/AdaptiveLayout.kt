package com.royna.stickersftw.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

/** Material's boundary between a compact and a medium window. */
private val WIDE_LAYOUT_MIN_WIDTH = 600.dp

/** Whether there is room for two columns: an unfolded foldable, a tablet, or a
 * phone on its side. Follows the window, so split screen counts as narrow. */
@Composable
fun isWideLayout(): Boolean = LocalWindowInfo.current.containerDpSize.width >= WIDE_LAYOUT_MIN_WIDTH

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
