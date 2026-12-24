package com.royna.stickersftw.ui.screens

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.royna.stickersftw.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An unfolded screen is close to square, so a preview as wide as the window
 * leaves no height for the buttons under it. */
@RunWith(AndroidJUnit4::class)
class UnfoldedLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun cropButtonsStayOnAnUnfoldedScreen() {
        showAt(unfolded) { Crop() }

        composeRule.onNodeWithText(context.getString(R.string.crop_confirm)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.crop_keep_full)).assertIsDisplayed()
    }

    @Test
    fun cropButtonsStayInAShortNarrowWindow() {
        showAt(DpSize(480.dp, 480.dp)) { Crop() }

        composeRule.onNodeWithText(context.getString(R.string.crop_confirm)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.crop_keep_full)).assertIsDisplayed()
    }

    @Test
    fun rangeButtonStaysOnAnUnfoldedScreen() {
        showAt(unfolded) {
            TrimVideoScreen(
                mediaUri = "file:///missing.mp4",
                durationMs = 8_000L,
                startMs = 0L,
                selectedDurationMs = 8_000L,
                onConfirm = { _, _ -> },
                onBack = {},
            )
        }

        composeRule.onNodeWithText(context.getString(R.string.trim_confirm)).assertIsDisplayed()
    }

    @Composable
    private fun Crop() {
        CropMediaScreen(
            previewFrame = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888),
            onConfirm = {},
            onKeepFull = {},
            onBack = {},
        )
    }

    private fun showAt(size: DpSize, content: @Composable () -> Unit) {
        composeRule.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
                MaterialTheme { content() }
            }
        }
    }

    private companion object {
        val unfolded = DpSize(750.dp, 832.dp)
    }
}
