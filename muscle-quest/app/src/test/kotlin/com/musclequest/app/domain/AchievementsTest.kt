package com.musclequest.app.domain

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AchievementsTest {

    private val zone: ZoneId = ZoneId.of("America/Chicago")
    private val day: LocalDate = LocalDate.of(2026, 7, 6)

    private fun at(hour: Int, minute: Int): Long =
        day.atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    private fun stats(
        earlyWorkouts: Int = 0,
        cycleCompleted: Boolean = false,
        pctCompleted: Boolean = false,
    ) = StatsSnapshot(
        workoutsCompleted = 0,
        earlyWorkouts = earlyWorkouts,
        currentStreak = 0,
        bothDoseDays = 0,
        prCount = 0,
        totalVolumeLbs = 0,
        waterGoalDays = 0,
        level = 1,
        phase = Phase.ON_CYCLE,
        cycleCompleted = cycleCompleted,
        pctCompleted = pctCompleted,
    )

    @Test
    fun `a 5-30 session checked off at the end still counts as early`() {
        assertTrue(Achievements.isEarlyWorkout(at(6, 30), zone))
        assertTrue(Achievements.isEarlyWorkout(at(6, 59), zone))
    }

    @Test
    fun `seven am and later is not early`() {
        assertFalse(Achievements.isEarlyWorkout(at(7, 0), zone))
        assertFalse(Achievements.isEarlyWorkout(at(17, 30), zone))
    }

    @Test
    fun `early bird needs five early workouts and says so`() {
        assertTrue(Achievements.earned(stats(earlyWorkouts = 4)).none { it.id == "early_bird" })
        assertTrue(Achievements.earned(stats(earlyWorkouts = 5)).any { it.id == "early_bird" })
        assertEquals("Finish 5 workouts before 7 AM", Achievements.byId("early_bird")!!.description)
    }

    @Test
    fun `cycle and pct badges follow their flags only`() {
        val none = Achievements.earned(stats()).map { it.id }
        assertFalse("cycle_complete" in none)
        assertFalse("pct_complete" in none)
        val both = Achievements.earned(stats(cycleCompleted = true, pctCompleted = true)).map { it.id }
        assertTrue("cycle_complete" in both)
        assertTrue("pct_complete" in both)
    }

    @Test
    fun `pct badge asks for most of the pct days`() {
        assertTrue(Achievements.PCT_DOSE_DAYS_REQUIRED in 1..CycleEngine.PCT_DAYS)
        assertTrue(
            "${Achievements.PCT_DOSE_DAYS_REQUIRED}+" in Achievements.byId("pct_complete")!!.description,
        )
    }
}
