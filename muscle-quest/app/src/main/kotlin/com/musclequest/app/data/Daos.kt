package com.musclequest.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CompletionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(completion: Completion)

    @Query("DELETE FROM completions WHERE epochDay = :epochDay AND taskId = :taskId")
    suspend fun delete(epochDay: Long, taskId: String)

    @Query("DELETE FROM completions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM completions WHERE epochDay = :epochDay")
    fun forDay(epochDay: Long): Flow<List<Completion>>

    @Query("SELECT * FROM completions WHERE epochDay = :epochDay")
    suspend fun forDayOnce(epochDay: Long): List<Completion>

    @Query("SELECT completedAtMillis FROM completions WHERE taskId = 'workout'")
    suspend fun workoutCompletionTimes(): List<Long>

    @Query("SELECT * FROM completions WHERE epochDay >= :sinceEpochDay ORDER BY epochDay DESC")
    fun since(sinceEpochDay: Long): Flow<List<Completion>>

    @Query("SELECT COALESCE(SUM(xp), 0) FROM completions")
    fun totalXp(): Flow<Long>

    @Query("SELECT COUNT(*) FROM completions WHERE taskId = 'workout'")
    fun workoutCount(): Flow<Int>

    @Query(
        "SELECT COUNT(*) FROM (SELECT epochDay FROM completions WHERE taskId IN ('am_dose','pm_dose') " +
            "GROUP BY epochDay HAVING COUNT(DISTINCT taskId) = 2)",
    )
    fun bothDoseDays(): Flow<Int>

    @Query("SELECT COUNT(*) FROM completions WHERE taskId = 'water_goal'")
    fun waterGoalDays(): Flow<Int>

    @Query("SELECT COUNT(*) FROM completions WHERE taskId = :taskId")
    suspend fun countForTask(taskId: String): Int

    /** Days (inclusive range) on which [taskId] was completed; at most one row per day. */
    @Query(
        "SELECT COUNT(*) FROM completions WHERE taskId = :taskId " +
            "AND epochDay BETWEEN :fromEpochDay AND :toEpochDay",
    )
    suspend fun countForTaskBetween(taskId: String, fromEpochDay: Long, toEpochDay: Long): Int

    /** Days (inclusive range) on which [taskId] was completed. */
    @Query(
        "SELECT epochDay FROM completions WHERE taskId = :taskId " +
            "AND epochDay BETWEEN :fromEpochDay AND :toEpochDay",
    )
    suspend fun daysForTaskBetween(taskId: String, fromEpochDay: Long, toEpochDay: Long): List<Long>

    @Query("SELECT COUNT(*) FROM completions WHERE epochDay = :epochDay AND taskId = :taskId")
    suspend fun existsForDay(epochDay: Long, taskId: String): Int
}

@Dao
interface FoodDao {
    @Insert
    suspend fun insert(entry: FoodEntry)

    @Query("DELETE FROM food_entries WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM food_entries WHERE epochDay = :epochDay ORDER BY loggedAtMillis")
    fun forDay(epochDay: Long): Flow<List<FoodEntry>>

    @Query("SELECT COALESCE(SUM(proteinG), 0) FROM food_entries WHERE epochDay = :epochDay")
    suspend fun proteinForDay(epochDay: Long): Int

    @Query("SELECT COUNT(DISTINCT epochDay) FROM food_entries")
    fun daysLogged(): Flow<Int>
}

@Dao
interface WorkoutSetDao {
    /** Returns the new row id. */
    @Insert
    suspend fun insert(set: WorkoutSet): Long

    @Query("DELETE FROM workout_sets WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM workout_sets WHERE epochDay = :epochDay ORDER BY id")
    fun forDay(epochDay: Long): Flow<List<WorkoutSet>>

    /** Heaviest completed set (reps > 0) of [exercise] on any day before [beforeEpochDay]; null if none. */
    @Query(
        "SELECT MAX(weightLbs) FROM workout_sets " +
            "WHERE exercise = :exercise AND epochDay < :beforeEpochDay AND reps > 0",
    )
    suspend fun bestBefore(exercise: String, beforeEpochDay: Long): Double?

    @Query("SELECT * FROM workout_sets WHERE exercise = :exercise AND epochDay = :epochDay ORDER BY id")
    suspend fun forExerciseOnDay(exercise: String, epochDay: Long): List<WorkoutSet>

    /** Flags [prSetId] as the exercise-day's PR and clears the flag on every other set that day. */
    @Query(
        "UPDATE workout_sets SET isPr = CASE WHEN id = :prSetId THEN 1 ELSE 0 END " +
            "WHERE exercise = :exercise AND epochDay = :epochDay",
    )
    suspend fun setPrFlag(exercise: String, epochDay: Long, prSetId: Long)

    @Query("SELECT COALESCE(SUM(weightLbs * reps), 0) FROM workout_sets")
    fun totalVolume(): Flow<Double>

    @Query("SELECT COUNT(*) FROM workout_sets WHERE isPr = 1")
    fun prCount(): Flow<Int>

    @Query(
        "SELECT epochDay, COALESCE(SUM(weightLbs * reps), 0) AS volume FROM workout_sets " +
            "WHERE epochDay >= :sinceEpochDay GROUP BY epochDay ORDER BY epochDay",
    )
    fun dailyVolumeSince(sinceEpochDay: Long): Flow<List<DailyVolume>>

    @Query("SELECT * FROM workout_sets WHERE exercise IN (:exercises) AND epochDay < :beforeEpochDay")
    suspend fun historyFor(exercises: List<String>, beforeEpochDay: Long): List<WorkoutSet>

    @Query("SELECT COALESCE(SUM(weightLbs * reps), 0) FROM workout_sets WHERE epochDay = :epochDay")
    suspend fun volumeForDay(epochDay: Long): Double
}

data class DailyVolume(val epochDay: Long, val volume: Double)

@Dao
interface WeightDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: WeightEntry)

    @Query("SELECT * FROM weight_entries ORDER BY epochDay")
    fun all(): Flow<List<WeightEntry>>
}

@Dao
interface AchievementDao {
    /** Returns -1 when the achievement was already unlocked (conflict ignored). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(unlocked: UnlockedAchievement): Long

    @Query("SELECT * FROM unlocked_achievements")
    fun all(): Flow<List<UnlockedAchievement>>
}
