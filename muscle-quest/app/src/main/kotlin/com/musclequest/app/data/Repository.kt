package com.musclequest.app.data

import androidx.room.withTransaction
import com.musclequest.app.domain.Achievement
import com.musclequest.app.domain.DailyPlanner
import com.musclequest.app.domain.PlannedTask
import com.musclequest.app.domain.Xp
import java.time.LocalDate

enum class ToggleResult { CHECKED, CHECKED_PERFECT, UNCHECKED }

/** What re-judging a day against its plan did to the stored perfect-day bonus. */
enum class PerfectDayChange { NONE, AWARDED, REVOKED }

/** What logging a set did to the exercise's PR for the day. */
enum class PrResult {
    /** Not a PR. */
    NONE,

    /** First PR on this exercise today; the day's PR bonus was banked with it. */
    NEW_PR,

    /** Beat today's earlier PR on this exercise; the day's one bonus moved to this set, no extra XP. */
    PR_RAISED,
}

/**
 * Single write-side entry point. All XP is stored as rows in `completions`
 * (task check-offs, perfect-day bonuses, PR bonuses, achievement rewards) so
 * total XP is always SUM(xp) — no separate ledger to drift out of sync.
 */
class Repository(private val db: AppDatabase) {

    val completionDao get() = db.completionDao()
    val workoutSetDao get() = db.workoutSetDao()
    val weightDao get() = db.weightDao()
    val achievementDao get() = db.achievementDao()
    val foodDao get() = db.foodDao()

    /**
     * Toggles a checklist task. Completion state is re-read from the database
     * inside a transaction (never trusted from the UI snapshot) so rapid taps
     * can't award the perfect-day bonus on an incomplete day or skip it on a
     * complete one. Checking the final open task awards the bonus
     * (base + streak bonus); unchecking any task revokes it.
     *
     * The streak is counted from those bonus rows, so every check-off path
     * ([toggleTask], [completeTask]) goes through [check] to write it, and a
     * plan change without a check-off goes through [reconcilePerfectDay].
     */
    suspend fun toggleTask(
        date: LocalDate,
        task: PlannedTask,
        plannedTasks: List<PlannedTask>,
        streakBeforeToday: Int,
        nowMillis: Long,
    ): ToggleResult = db.withTransaction {
        val epochDay = date.toEpochDay()
        val existing = completionDao.forDayOnce(epochDay).map { it.taskId }.toSet()
        if (task.id in existing) {
            completionDao.delete(epochDay, task.id)
            completionDao.delete(epochDay, DailyPlanner.PERFECT_DAY_TASK_ID)
            ToggleResult.UNCHECKED
        } else {
            check(epochDay, task, plannedTasks, existing, streakBeforeToday, nowMillis)
        }
    }

    /**
     * Marks a task done, never un-done: a repeat call (e.g. a double-tapped
     * "Finish workout" button racing stale UI state) is a no-op (null) instead
     * of a toggle that would silently revoke the completion.
     */
    suspend fun completeTask(
        date: LocalDate,
        task: PlannedTask,
        plannedTasks: List<PlannedTask>,
        streakBeforeToday: Int,
        nowMillis: Long,
    ): ToggleResult? = db.withTransaction {
        val epochDay = date.toEpochDay()
        val existing = completionDao.forDayOnce(epochDay).map { it.taskId }.toSet()
        if (task.id in existing) {
            null
        } else {
            check(epochDay, task, plannedTasks, existing, streakBeforeToday, nowMillis)
        }
    }

    private suspend fun check(
        epochDay: Long,
        task: PlannedTask,
        plannedTasks: List<PlannedTask>,
        existing: Set<String>,
        streakBeforeToday: Int,
        nowMillis: Long,
    ): ToggleResult {
        completionDao.insert(
            Completion(epochDay = epochDay, taskId = task.id, xp = task.xp, completedAtMillis = nowMillis),
        )
        val doneNow = existing + task.id
        return if (isPerfectDay(plannedTasks.map { it.id }, doneNow)) {
            completionDao.insert(perfectDayBonus(epochDay, streakBeforeToday, nowMillis))
            ToggleResult.CHECKED_PERFECT
        } else {
            ToggleResult.CHECKED
        }
    }

    /**
     * Makes the day's stored perfect-day bonus match [plannedTaskIds], for a
     * plan that changed without a check-off (a cycle-settings change can drop
     * the only open tasks, or add new ones). Banks the bonus at [check]'s rate
     * when every planned task is done and none is stored; revokes it when a
     * planned task is open. Idempotent and safe to race [check]: the day is
     * re-read inside the transaction, and the unique (epochDay, taskId) index
     * keeps a second bonus insert out.
     */
    suspend fun reconcilePerfectDay(
        date: LocalDate,
        plannedTaskIds: Collection<String>,
        nowMillis: Long,
    ): PerfectDayChange = db.withTransaction {
        val epochDay = date.toEpochDay()
        val doneIds = completionDao.forDayOnce(epochDay).mapTo(HashSet()) { it.taskId }
        val change = perfectDayChange(plannedTaskIds, doneIds)
        when (change) {
            PerfectDayChange.AWARDED -> {
                // The streak before this day, counted from the stored bonus rows
                // the same way the UI counts it.
                val perfectBefore = completionDao.daysForTaskBetween(
                    DailyPlanner.PERFECT_DAY_TASK_ID,
                    fromEpochDay = epochDay - STREAK_LOOKBACK_DAYS,
                    toEpochDay = epochDay - 1,
                ).toSet()
                val streakBeforeToday = Xp.streak(perfectBefore, epochDay, todayPerfect = false)
                completionDao.insert(perfectDayBonus(epochDay, streakBeforeToday, nowMillis))
            }
            PerfectDayChange.REVOKED -> completionDao.delete(epochDay, DailyPlanner.PERFECT_DAY_TASK_ID)
            PerfectDayChange.NONE -> Unit
        }
        change
    }

    /**
     * Logs a set and reports whether it is a weight PR. A PR has to beat the
     * best from earlier days (so the first session of an exercise only sets
     * the baseline) and everything already logged today. Each exercise earns
     * at most one PR bonus per day, and the flag sits on the day's heaviest
     * qualifying set.
     */
    suspend fun logSet(date: LocalDate, exercise: String, weightLbs: Double, reps: Int, nowMillis: Long): PrResult =
        db.withTransaction {
            val epochDay = date.toEpochDay()
            val id = workoutSetDao.insert(
                WorkoutSet(epochDay = epochDay, exercise = exercise, weightLbs = weightLbs, reps = reps, isPr = false),
            )
            val pr = reconcilePr(exercise, epochDay, nowMillis)
            when {
                pr.prSet?.id != id -> PrResult.NONE
                pr.hadBonus -> PrResult.PR_RAISED
                else -> PrResult.NEW_PR
            }
        }

    /**
     * Deletes a logged set, then re-derives that exercise-day's PR from the
     * sets that remain. The flag and bonus move to a remaining set that still
     * qualifies, or the bonus is revoked when none does, so re-logging a
     * weight can't mint a fresh bonus and a duplicate PR set keeps it.
     */
    suspend fun deleteSet(set: WorkoutSet, nowMillis: Long) {
        db.withTransaction {
            workoutSetDao.delete(set.id)
            reconcilePr(set.exercise, set.epochDay, nowMillis)
        }
    }

    private class PrState(val prSet: WorkoutSet?, val hadBonus: Boolean)

    /**
     * Makes one exercise-day's stored PR state match its sets: only the PR
     * set (if any) is flagged, and exactly one PR-bonus row exists while there
     * is a PR, none otherwise. Any extra rows from older versions, which
     * banked one per set, are removed. Call inside a transaction.
     */
    private suspend fun reconcilePr(exercise: String, epochDay: Long, nowMillis: Long): PrState {
        val prSet = prSetOf(
            daySets = workoutSetDao.forExerciseOnDay(exercise, epochDay),
            priorBestLbs = workoutSetDao.bestBefore(exercise, epochDay),
        )
        workoutSetDao.setPrFlag(exercise, epochDay, prSet?.id ?: NO_SET_ID)
        val bonusRows = completionDao.forDayOnce(epochDay)
            .filter { isPrBonusFor(it.taskId, exercise) }
            .sortedBy { it.completedAtMillis }
        when {
            prSet == null -> bonusRows.forEach { completionDao.deleteById(it.id) }
            bonusRows.isEmpty() -> completionDao.insert(
                Completion(
                    epochDay = epochDay,
                    taskId = prBonusTaskId(exercise),
                    xp = DailyPlanner.PR_XP,
                    completedAtMillis = nowMillis,
                ),
            )
            else -> bonusRows.drop(1).forEach { completionDao.deleteById(it.id) }
        }
        return PrState(prSet, hadBonus = bonusRows.isNotEmpty())
    }

    suspend fun logWeight(date: LocalDate, weightLbs: Double) {
        weightDao.upsert(WeightEntry(epochDay = date.toEpochDay(), weightLbs = weightLbs))
    }

    /**
     * Logs food and banks the once-per-day protein bonus the moment the day's
     * total crosses the target. Returns true when this entry earned it.
     */
    suspend fun logFood(entry: FoodEntry, proteinTargetG: Int): Boolean = db.withTransaction {
        foodDao.insert(entry)
        val proteinNow = foodDao.proteinForDay(entry.epochDay)
        val alreadyBanked = completionDao.existsForDay(entry.epochDay, DailyPlanner.FUEL_PROTEIN_TASK_ID) > 0
        if (!alreadyBanked && proteinNow >= proteinTargetG && proteinTargetG > 0) {
            completionDao.insert(
                Completion(
                    epochDay = entry.epochDay,
                    taskId = DailyPlanner.FUEL_PROTEIN_TASK_ID,
                    xp = DailyPlanner.FUEL_PROTEIN_XP,
                    completedAtMillis = entry.loggedAtMillis,
                ),
            )
            true
        } else {
            false
        }
    }

    /** Deleting food revokes the protein bonus if the day drops below target. */
    suspend fun deleteFood(entry: FoodEntry, proteinTargetG: Int) = db.withTransaction {
        foodDao.delete(entry.id)
        if (foodDao.proteinForDay(entry.epochDay) < proteinTargetG) {
            completionDao.delete(entry.epochDay, DailyPlanner.FUEL_PROTEIN_TASK_ID)
        }
    }

    /**
     * Returns true when this call actually unlocked the achievement. The XP
     * reward is only banked on a real insert, so racing callers (or a stale
     * UI snapshot at startup) can't award it twice.
     */
    suspend fun unlock(achievement: Achievement, date: LocalDate, nowMillis: Long): Boolean = db.withTransaction {
        val inserted = achievementDao.insert(UnlockedAchievement(achievement.id, nowMillis)) != -1L
        if (inserted) {
            completionDao.insert(
                Completion(
                    epochDay = date.toEpochDay(),
                    taskId = "achievement:${achievement.id}",
                    xp = achievement.xpReward,
                    completedAtMillis = nowMillis,
                ),
            )
        }
        inserted
    }

    companion object {
        /** Autogenerated row ids start at 1, so this matches no set. */
        private const val NO_SET_ID = -1L

        /**
         * Days of history the perfect-day streak can reach: [Xp.streak] stops
         * its walk back from yesterday after about a year.
         */
        internal const val STREAK_LOOKBACK_DAYS = 366L

        /** Every planned task is done. An empty plan (state not loaded yet) is never a perfect day. */
        internal fun isPerfectDay(plannedTaskIds: Collection<String>, doneIds: Set<String>): Boolean =
            plannedTaskIds.isNotEmpty() && plannedTaskIds.all { it in doneIds }

        /** The perfect-day bonus row: base XP plus the bonus for the streak this day extends. */
        internal fun perfectDayBonus(epochDay: Long, streakBeforeToday: Int, nowMillis: Long): Completion =
            Completion(
                epochDay = epochDay,
                taskId = DailyPlanner.PERFECT_DAY_TASK_ID,
                xp = DailyPlanner.PERFECT_DAY_BONUS + Xp.streakBonus(streakBeforeToday + 1),
                completedAtMillis = nowMillis,
            )

        /**
         * What [reconcilePerfectDay] must do, given the day's plan and the task
         * ids stored for it ([doneIds], bonus rows included). An empty plan is
         * unknown rather than unfinished, so it leaves the stored bonus alone.
         */
        internal fun perfectDayChange(plannedTaskIds: Collection<String>, doneIds: Set<String>): PerfectDayChange {
            if (plannedTaskIds.isEmpty()) return PerfectDayChange.NONE
            val banked = DailyPlanner.PERFECT_DAY_TASK_ID in doneIds
            val perfect = isPerfectDay(plannedTaskIds, doneIds)
            return when {
                perfect && !banked -> PerfectDayChange.AWARDED
                !perfect && banked -> PerfectDayChange.REVOKED
                else -> PerfectDayChange.NONE
            }
        }

        /**
         * One id per exercise, so the unique (epochDay, taskId) index allows
         * at most one PR bonus per exercise per day.
         */
        internal fun prBonusTaskId(exercise: String): String = "${DailyPlanner.PR_TASK_PREFIX}$exercise"

        /**
         * True for [exercise]'s PR-bonus rows: the current per-day id, and the
         * per-set "pr_bonus:<exercise>:<millis>" ids that older versions wrote.
         */
        internal fun isPrBonusFor(taskId: String, exercise: String): Boolean {
            val id = prBonusTaskId(exercise)
            if (taskId == id) return true
            if (!taskId.startsWith("$id:")) return false
            val millis = taskId.substring(id.length + 1)
            return millis.isNotEmpty() && millis.all { it.isDigit() }
        }

        /**
         * The day's PR set for one exercise: the heaviest set with reps that
         * beats [priorBestLbs], the best from earlier days. The earliest set
         * wins a tie, so repeating today's PR weight is not a new PR. With no
         * earlier history ([priorBestLbs] null) there is no PR.
         */
        internal fun prSetOf(daySets: List<WorkoutSet>, priorBestLbs: Double?): WorkoutSet? {
            if (priorBestLbs == null) return null
            return daySets
                .filter { it.reps > 0 && it.weightLbs > priorBestLbs }
                .sortedBy { it.id }
                .maxByOrNull { it.weightLbs }
        }
    }
}
