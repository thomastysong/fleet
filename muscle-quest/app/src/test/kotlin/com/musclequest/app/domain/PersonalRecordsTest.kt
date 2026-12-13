package com.musclequest.app.domain

import com.musclequest.app.data.Repository
import com.musclequest.app.data.WorkoutSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PR rules used by Repository.logSet / deleteSet. */
class PersonalRecordsTest {

    private val bench = "Barbell Bench Press"

    private fun set(id: Long, weight: Double, reps: Int = 6) =
        WorkoutSet(id = id, epochDay = 100, exercise = bench, weightLbs = weight, reps = reps, isPr = false)

    @Test
    fun `first ever session sets a baseline and earns no pr`() {
        val ramp = listOf(set(1, 135.0), set(2, 155.0), set(3, 175.0), set(4, 185.0))
        assertNull(Repository.prSetOf(ramp, priorBestLbs = null))
    }

    @Test
    fun `only the heaviest set that beats the prior best is the pr`() {
        val day = listOf(set(1, 135.0), set(2, 185.0), set(3, 190.0), set(4, 188.0))
        assertEquals(3L, Repository.prSetOf(day, priorBestLbs = 180.0)?.id)
    }

    @Test
    fun `matching the prior best is not a pr`() {
        assertNull(Repository.prSetOf(listOf(set(1, 180.0)), priorBestLbs = 180.0))
    }

    @Test
    fun `a repeat of todays pr weight leaves the flag on the first one`() {
        val day = listOf(set(1, 185.0), set(2, 185.0))
        assertEquals(1L, Repository.prSetOf(day, priorBestLbs = 180.0)?.id)
    }

    @Test
    fun `deleting the flagged duplicate moves the pr to the one left`() {
        val remaining = listOf(set(2, 185.0))
        assertEquals(2L, Repository.prSetOf(remaining, priorBestLbs = 180.0)?.id)
    }

    @Test
    fun `sets without reps never count`() {
        assertNull(Repository.prSetOf(listOf(set(1, 200.0, reps = 0)), priorBestLbs = 180.0))
    }

    @Test
    fun `one bonus id per exercise per day`() {
        assertEquals("pr_bonus:$bench", Repository.prBonusTaskId(bench))
    }

    @Test
    fun `bonus rows match the current id and legacy per-set ids only`() {
        assertTrue(Repository.isPrBonusFor("pr_bonus:$bench", bench))
        assertTrue(Repository.isPrBonusFor("pr_bonus:$bench:1767225600000", bench))
        assertFalse(Repository.isPrBonusFor("pr_bonus:Barbell Bench Press Close Grip", bench))
        assertFalse(Repository.isPrBonusFor("pr_bonus:$bench:extra", bench))
        assertFalse(Repository.isPrBonusFor("pr_bonus:$bench:", bench))
        assertFalse(Repository.isPrBonusFor("pr_bonus:Deadlift", bench))
        assertFalse(Repository.isPrBonusFor("workout", bench))
    }
}
