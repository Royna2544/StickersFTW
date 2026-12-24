package com.royna.stickersftw.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListDetailPanesTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var windowWidth by mutableStateOf(UNFOLDED)
    private var isDetailOpen by mutableStateOf(true)

    @Test
    fun foldingAndUnfoldingKeepTheOpenDetailsState() {
        val recreation = StateRestorationTester(composeRule)
        recreation.setContent { Panes() }
        composeRule.onNodeWithText("Detail 0").performClick()
        composeRule.onNodeWithText("List 0").assertIsDisplayed()

        windowWidth = FOLDED
        recreation.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("List 0").assertDoesNotExist()
        composeRule.onNodeWithText("Detail 1").assertIsDisplayed().performClick()

        windowWidth = UNFOLDED
        recreation.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("List 0").assertIsDisplayed()
        composeRule.onNodeWithText("Detail 2").assertIsDisplayed()
    }

    @Test
    fun backUncoversTheListAsItWas() {
        composeRule.setContent { Panes() }
        composeRule.onNodeWithText("List 0").performClick()
        composeRule.runOnIdle { windowWidth = FOLDED }
        composeRule.onNodeWithText("List 1").assertDoesNotExist()

        Espresso.pressBack()

        composeRule.onNodeWithText("List 1").assertIsDisplayed()
        composeRule.onNodeWithText("Detail 0").assertDoesNotExist()
    }

    @Test
    fun theDetailEndsAboveTheBottomBar() {
        composeRule.setContent { Panes { name -> Box(Modifier.fillMaxSize().testTag(name)) } }

        val list = composeRule.onNodeWithTag("List").getUnclippedBoundsInRoot()
        val detail = composeRule.onNodeWithTag("Detail").getUnclippedBoundsInRoot()

        // Compared in the scaled-down density the panes were drawn with.
        val scale = list.height / WINDOW_HEIGHT
        assertEquals(BOTTOM_BAR.value * scale, (list.bottom - detail.bottom).value, 1f)
    }

    @Composable
    private fun Panes(pane: @Composable (String) -> Unit = { Counter(it) }) {
        val size = DpSize(windowWidth, WINDOW_HEIGHT)
        val window = object : WindowInfo {
            override val isWindowFocused = true
            override val containerDpSize = size
        }
        // Scales the panes down to fit when the device running this is a phone.
        DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                MaterialTheme {
                    ListDetailPanes(
                        isDetailOpen = isDetailOpen,
                        onCloseDetail = { isDetailOpen = false },
                        bottomBarPadding = BOTTOM_BAR,
                        list = { pane("List") },
                        detail = { pane("Detail") },
                    )
                }
            }
        }
    }

    @Composable
    private fun Counter(name: String) {
        var count by rememberSaveable { mutableIntStateOf(0) }
        Button(onClick = { count += 1 }) { Text("$name $count") }
    }

    private companion object {
        val UNFOLDED: Dp = 750.dp
        val FOLDED: Dp = 411.dp
        val WINDOW_HEIGHT = 832.dp
        val BOTTOM_BAR = 80.dp
    }
}
