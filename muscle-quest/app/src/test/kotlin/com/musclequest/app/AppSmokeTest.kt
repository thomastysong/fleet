package com.musclequest.app

import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Launches the real MainActivity (real Room DB, DataStore, ViewModel, alarms)
 * on the JVM and walks every tab with real interactions, so startup,
 * navigation, and runtime crashes fail here instead of on a phone. Runs on
 * minSdk (26) and a current SDK (35). With native graphics, screenshots are
 * written to -Pmusclequest.shots=<dir> on the current-SDK run.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [26, 35], qualifiers = "w411dp-h891dp-xxhdpi")
class AppSmokeTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val shotsDir = System.getProperty("musclequest.shots") ?: "build/screenshots"

    private fun shot(name: String) {
        val nativeGraphics = System.getProperty("robolectric.graphicsMode") == "NATIVE"
        if (nativeGraphics && Build.VERSION.SDK_INT >= 35) compose.onRoot().captureRoboImage("$shotsDir/$name.png")
    }

    private fun openTab(label: String) {
        val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(hasText(label) and isTab).performClick()
        compose.waitForIdle()
    }

    /** Swipes the screen's main list to the end so every lazy item composes, then back to the top. */
    private fun scrollThrough() {
        val list = compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
        if (list.isEmpty()) return
        repeat(14) {
            compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
            compose.waitForIdle()
        }
    }

    @Test
    fun walksEveryScreenWithoutCrashing() {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Hydrate on waking").fetchSemanticsNodes().isNotEmpty() }
        shot("1-today")

        // Check off a task: the checkbox flips and XP is banked.
        compose.onAllNodes(isToggleable()).onFirst().performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onAllNodes(isToggleable()).onFirst().assertIsOn() }.isSuccess
        }
        shot("2-today-checked")
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Lights out"))
        compose.waitForIdle()

        openTab("Train"); shot("3-train"); scrollThrough()

        openTab("Fuel")
        shot("4-fuel")
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Meal 1 — 2c rice + 3 eggs"))
        compose.onAllNodesWithText("Meal 1 — 2c rice + 3 eggs").onFirst().performClick()
        compose.waitForIdle()
        scrollThrough()

        openTab("Progress")
        shot("5-progress")
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Today's weight (lb)"))
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("171.4")
        compose.onAllNodesWithText("Log").onFirst().performClick()
        compose.waitForIdle()
        scrollThrough()

        openTab("Settings")
        shot("6-settings")
        scrollThrough()
        // Reminders toggle: off then on again drives the alarm cancel + schedule paths.
        val reminderSwitch = compose.onAllNodes(isToggleable()).fetchSemanticsNodes()
        if (reminderSwitch.isNotEmpty()) {
            compose.onAllNodes(isToggleable()).onFirst().performClick(); compose.waitForIdle()
            compose.onAllNodes(isToggleable()).onFirst().performClick(); compose.waitForIdle()
        }

        // Cycle map is reached from the Today phase banner.
        openTab("Today")
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasContentDescription("Open cycle map"))
        compose.onNode(hasContentDescription("Open cycle map")).performClick()
        compose.waitForIdle()
        shot("7-cycle")
        scrollThrough()

        assertFalse(compose.activity.isFinishing)
    }
}
