package com.musclequest.app

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.musclequest.app.data.WorkoutSet
import com.musclequest.app.domain.WorkoutPlan
import com.musclequest.app.ui.WorkoutUiState
import com.musclequest.app.ui.screens.WorkoutScreen
import com.musclequest.app.ui.theme.MuscleQuestTheme
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Renders a weekday Train screen (the smoke test runs on whatever today is) and logs a set. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class WorkoutScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun mondayWorkoutLogsASet() {
        val logged = mutableListOf<Triple<String, Double, Int>>()
        var state by mutableStateOf(WorkoutUiState(workout = WorkoutPlan.forDay(DayOfWeek.MONDAY)))
        compose.setContent {
            MuscleQuestTheme {
                WorkoutScreen(
                    state = state,
                    onLogSet = { ex, w, r ->
                        logged += Triple(ex, w, r)
                        state = state.copy(
                            sets = state.sets + WorkoutSet(id = state.sets.size + 1L, epochDay = 0, exercise = ex, weightLbs = w, reps = r, isPr = true),
                            todayVolume = state.todayVolume + w * r,
                        )
                    },
                    onDeleteSet = {},
                    onFinishWorkout = {},
                )
            }
        }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("185")
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("8")
        compose.onAllNodesWithText("Log").onFirst().performClick()
        compose.waitForIdle()

        assertEquals(1, logged.size)
        assertEquals(185.0, logged[0].second, 0.0)
        assertEquals(8, logged[0].third)
        val shots = System.getProperty("musclequest.shots") ?: "build/screenshots"
        val nativeGraphics = System.getProperty("robolectric.graphicsMode") == "NATIVE"
        if (nativeGraphics && Build.VERSION.SDK_INT >= 35) compose.onRoot().captureRoboImage("$shots/3b-train-monday.png")
    }
}
