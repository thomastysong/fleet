package com.musclequest.app.domain

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

data class Achievement(
    val id: String,
    val title: String,
    val description: String,
    val emoji: String,
    val xpReward: Int,
)

/** Snapshot of lifetime stats used to evaluate achievement conditions. */
data class StatsSnapshot(
    val workoutsCompleted: Int,
    /** Workouts checked off before [Achievements.EARLY_WORKOUT_CUTOFF] local time. */
    val earlyWorkouts: Int,
    val currentStreak: Int,
    val bothDoseDays: Int,
    val prCount: Int,
    val totalVolumeLbs: Long,
    val waterGoalDays: Int,
    val level: Int,
    val phase: Phase,
    /** Past the active block, with at least one workout checked off during it. */
    val cycleCompleted: Boolean,
    /** Past PCT, with the PCT dose checked off on [Achievements.PCT_DOSE_DAYS_REQUIRED]+ of its days. */
    val pctCompleted: Boolean,
    /** Days the protein target was hit (fuel_protein bonus banked). */
    val proteinTargetDays: Int = 0,
    /** Distinct days with at least one food entry logged. */
    val foodLoggedDays: Int = 0,
)

object Achievements {

    /**
     * Early Bird cutoff. The plan's workout starts at 5:30 AM and runs about
     * 60 minutes, so a session done on schedule is checked off around 6:30.
     */
    val EARLY_WORKOUT_CUTOFF: LocalTime = LocalTime.of(7, 0)

    /** PCT dose days needed for Landed the Plane: most of the PCT, not every single day. */
    const val PCT_DOSE_DAYS_REQUIRED = 24

    val ALL = listOf(
        Achievement("first_blood", "First Blood", "Complete your first workout", "🩸", 25),
        Achievement("early_bird", "Early Bird", "Finish 5 workouts before 7 AM", "🌅", 50),
        Achievement("week_warrior", "Week Warrior", "Hit a 7-day perfect streak", "🔥", 75),
        Achievement("iron_month", "Iron Month", "Hit a 30-day perfect streak", "🗓️", 200),
        Achievement("dose_discipline", "Clockwork", "Log both doses on 14 different days", "⏰", 75),
        Achievement("pr_machine", "PR Machine", "Set 10 personal records", "📈", 100),
        Achievement("ton_club", "Ton Club", "Lift 100,000 lb of total volume", "🏗️", 150),
        Achievement("hydro_homie", "Hydro Homie", "Hit the water goal 10 times", "💧", 50),
        Achievement("level_10", "Double Digits", "Reach level 10", "🔟", 100),
        Achievement("cycle_complete", "Full Send", "Complete the active cycle", "🏁", 250),
        Achievement(
            "pct_complete", "Landed the Plane",
            "Finish PCT with $PCT_DOSE_DAYS_REQUIRED+ of ${CycleEngine.PCT_DAYS} doses logged", "🛬", 300,
        ),
        Achievement("protein_pro", "Protein Pro", "Hit your protein target 7 days", "🍗", 75),
        Achievement("fuel_accountant", "Fuel Accountant", "Log food on 14 different days", "📒", 50),
    )

    fun byId(id: String): Achievement? = ALL.firstOrNull { it.id == id }

    /** True when a workout checked off at [completedAtMillis] counts toward Early Bird. */
    fun isEarlyWorkout(completedAtMillis: Long, zone: ZoneId): Boolean =
        Instant.ofEpochMilli(completedAtMillis).atZone(zone).toLocalTime().isBefore(EARLY_WORKOUT_CUTOFF)

    /** Returns achievements whose conditions [stats] now satisfies. */
    fun earned(stats: StatsSnapshot): List<Achievement> = ALL.filter { a ->
        when (a.id) {
            "first_blood" -> stats.workoutsCompleted >= 1
            "early_bird" -> stats.earlyWorkouts >= 5
            "week_warrior" -> stats.currentStreak >= 7
            "iron_month" -> stats.currentStreak >= 30
            "dose_discipline" -> stats.bothDoseDays >= 14
            "pr_machine" -> stats.prCount >= 10
            "ton_club" -> stats.totalVolumeLbs >= 100_000
            "hydro_homie" -> stats.waterGoalDays >= 10
            "level_10" -> stats.level >= 10
            "cycle_complete" -> stats.cycleCompleted
            "pct_complete" -> stats.pctCompleted
            "protein_pro" -> stats.proteinTargetDays >= 7
            "fuel_accountant" -> stats.foodLoggedDays >= 14
            else -> false
        }
    }
}
