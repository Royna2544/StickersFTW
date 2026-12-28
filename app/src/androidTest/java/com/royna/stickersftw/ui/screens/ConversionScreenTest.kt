package com.royna.stickersftw.ui.screens

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.royna.stickersftw.R
import com.royna.stickersftw.model.ConversionUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** In a real NavHost, whose own back handling is what must not get through. */
@RunWith(AndroidJUnit4::class)
class ConversionScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(RUNNING)
    private var sentToBackground = 0

    private fun string(id: Int) = composeRule.activity.getString(id)

    private fun show() = composeRule.setContent {
        MaterialTheme {
            val navController = rememberNavController()
            NavHost(navController, startDestination = "before") {
                composable("before") { Text(BEFORE) }
                composable("conversion") {
                    ConversionScreen(
                        pack = null,
                        state = state,
                        whatsappAvailable = true,
                        whatsappBusiness = false,
                        onBack = { navController.popBackStack() },
                        onOpenPacks = {},
                        onBuildWhatsappIntent = { null },
                        onWhatsappResult = { _, _, _ -> },
                        onRunInBackground = { sentToBackground++ },
                    )
                }
            }
            LaunchedEffect(Unit) { navController.navigate("conversion") }
        }
    }

    private fun assertOnConversion() {
        composeRule.onNodeWithText(string(R.string.conversion_title)).assertIsDisplayed()
        composeRule.onNodeWithText(BEFORE).assertDoesNotExist()
    }

    @Test
    fun whileWorkingOnlyRunInBackgroundLeaves() {
        show()
        assertOnConversion()
        composeRule.onNodeWithContentDescription(string(R.string.cd_back)).assertDoesNotExist()
        repeat(2) { Espresso.pressBack() }
        assertOnConversion()
        assertEquals(0, sentToBackground)

        composeRule.onNodeWithText(string(R.string.action_run_in_background)).performClick()
        composeRule.onNodeWithText(BEFORE).assertIsDisplayed()
        assertEquals(1, sentToBackground)
    }

    @Test
    fun aFinishedConversionCanBeLeftWithBack() {
        show()
        Espresso.pressBack()
        composeRule.runOnIdle { state = RUNNING.copy(isRunning = false, isComplete = true, progress = 1f) }
        composeRule.onNodeWithContentDescription(string(R.string.cd_back)).assertIsDisplayed()
        Espresso.pressBack()
        composeRule.onNodeWithText(BEFORE).assertIsDisplayed()
        assertEquals(0, sentToBackground)
    }

    @Test
    fun aFailedConversionCanBeLeftWithTheArrow() {
        state = RUNNING.copy(isRunning = false, errorMessage = "It broke")
        show()
        composeRule.onNodeWithContentDescription(string(R.string.cd_back)).performClick()
        composeRule.onNodeWithText(BEFORE).assertIsDisplayed()
    }

    private companion object {
        const val BEFORE = "Where it was started"
        val RUNNING = ConversionUiState(packId = "pack", stage = "Converting", progress = 0.4f, isRunning = true)
    }
}
