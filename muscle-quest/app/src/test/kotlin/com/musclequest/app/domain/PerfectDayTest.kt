package com.musclequest.app.domain

import com.musclequest.app.data.PerfectDayChange
import com.musclequest.app.data.Repository
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Perfect-day rules used by Repository.toggleTask / completeTask / reconcilePerfectDay. */
class PerfectDayTest {

    private val monday: LocalDate = LocalDate.of(2026, 7, 6)
    private val bonus = DailyPlanner.PERFECT_DAY_TASK_ID

    private fun planIds(date: LocalDate, cycleStart: LocalDate) =
        DailyPlanner.tasksFor(date, CycleEngine.status(date, cycleStart, 4)).map { it.id }

    @Test
    fun `moving the start later banks the bonus when only the doses were open`() {
        val onCycle = planIds(monday, cycleStart = monday)
        val done = onCycle.toSet() - "am_dose" - "pm_dose"
        assertEquals(PerfectDayChange.NONE, Repository.perfectDayChange(onCycle, done))

        val preStart = planIds(monday, cycleStart = monday.plusWeeks(1))
        assertEquals(PerfectDayChange.AWARDED, Repository.perfectDayChange(preStart, done))
    }

    @Test
    fun `a banked perfect day is left alone`() {
        val plan = planIds(monday, cycleStart = monday.plusWeeks(1))
        assertEquals(PerfectDayChange.NONE, Repository.perfectDayChange(plan, plan.toSet() + bonus))
    }

    @Test
    fun `moving the start earlier revokes the bonus when it adds open tasks`() {
        val preStart = planIds(monday, cycleStart = monday.plusWeeks(1))
        val onCycle = planIds(monday, cycleStart = monday)
        assertEquals(PerfectDayChange.REVOKED, Repository.perfectDayChange(onCycle, preStart.toSet() + bonus))
    }

    @Test
    fun `an open day without a bonus is left alone`() {
        val plan = planIds(monday, cycleStart = monday)
        assertEquals(PerfectDayChange.NONE, Repository.perfectDayChange(plan, setOf("wake_water")))
    }

    @Test
    fun `an empty plan never awards or revokes`() {
        assertFalse(Repository.isPerfectDay(emptyList(), setOf("sleep")))
        assertEquals(PerfectDayChange.NONE, Repository.perfectDayChange(emptyList(), emptySet()))
        assertEquals(PerfectDayChange.NONE, Repository.perfectDayChange(emptyList(), setOf(bonus)))
    }

    /**
     * MainViewModel.watchPerfectDay reconciles whenever today shows perfect !=
     * banked. That must be exactly when the reconcile writes, and its write
     * must bring the two back in step, or the watcher would spin.
     */
    @Test
    fun `reconcile acts exactly on a mismatch and one pass settles it`() {
        val plans = listOf(
            planIds(monday, cycleStart = monday),
            planIds(monday, cycleStart = monday.plusWeeks(1)),
            planIds(monday.plusDays(5), cycleStart = monday.minusWeeks(5)),
        )
        for (plan in plans) {
            val doneSets = listOf(emptySet(), plan.toSet(), plan.toSet() - plan.first(), setOf(plan.last()))
            for (tasksDone in doneSets) {
                for (stored in listOf(tasksDone, tasksDone + bonus)) {
                    val mismatch = Repository.isPerfectDay(plan, stored) != (bonus in stored)
                    val change = Repository.perfectDayChange(plan, stored)
                    assertEquals("plan=$plan stored=$stored", mismatch, change != PerfectDayChange.NONE)

                    val after = when (change) {
                        PerfectDayChange.AWARDED -> stored + bonus
                        PerfectDayChange.REVOKED -> stored - bonus
                        PerfectDayChange.NONE -> stored
                    }
                    assertEquals(Repository.isPerfectDay(plan, after), bonus in after)
                    assertEquals(PerfectDayChange.NONE, Repository.perfectDayChange(plan, after))
                }
            }
        }
    }

    @Test
    fun `bonus pays the base plus the streak bonus for the streak it extends`() {
        val row = Repository.perfectDayBonus(epochDay = 100, streakBeforeToday = 0, nowMillis = 5)
        assertEquals(bonus, row.taskId)
        assertEquals(100L, row.epochDay)
        assertEquals(DailyPlanner.PERFECT_DAY_BONUS + 2, row.xp)
        assertEquals(
            DailyPlanner.PERFECT_DAY_BONUS + 20,
            Repository.perfectDayBonus(epochDay = 100, streakBeforeToday = 30, nowMillis = 5).xp,
        )
    }

    @Test
    fun `the lookback window covers the whole streak walk`() {
        val today = 1_000L
        val everyDay = (1L..Repository.STREAK_LOOKBACK_DAYS + 10).map { today - it }.toSet()
        val window = everyDay.filter { it >= today - Repository.STREAK_LOOKBACK_DAYS }.toSet()
        for (todayPerfect in listOf(false, true)) {
            assertEquals(Xp.streak(everyDay, today, todayPerfect), Xp.streak(window, today, todayPerfect))
        }
    }
}
