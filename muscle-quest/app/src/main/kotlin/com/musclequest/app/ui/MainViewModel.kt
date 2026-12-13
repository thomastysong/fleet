package com.musclequest.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musclequest.app.MuscleQuestApp
import com.musclequest.app.data.AppDatabase
import com.musclequest.app.data.Completion
import com.musclequest.app.data.FoodEntry
import com.musclequest.app.data.PrResult
import com.musclequest.app.data.Repository
import com.musclequest.app.data.Settings
import com.musclequest.app.data.SettingsStore
import com.musclequest.app.data.ToggleResult
import com.musclequest.app.data.WeightEntry
import com.musclequest.app.data.WorkoutSet
import com.musclequest.app.domain.Achievement
import com.musclequest.app.domain.Achievements
import com.musclequest.app.domain.ActivityLevel
import com.musclequest.app.domain.BodyProfile
import com.musclequest.app.domain.CycleEngine
import com.musclequest.app.domain.CycleStatus
import com.musclequest.app.domain.DailyPlanner
import com.musclequest.app.domain.DayWorkout
import com.musclequest.app.domain.FoodPreset
import com.musclequest.app.domain.FoodPresets
import com.musclequest.app.domain.Insight
import com.musclequest.app.domain.InsightData
import com.musclequest.app.domain.InsightEngine
import com.musclequest.app.domain.LevelInfo
import com.musclequest.app.domain.MacroTargets
import com.musclequest.app.domain.NutritionEngine
import com.musclequest.app.domain.Phase
import com.musclequest.app.domain.PlannedTask
import com.musclequest.app.domain.StatsSnapshot
import com.musclequest.app.domain.WorkoutPlan
import com.musclequest.app.domain.Xp
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TaskUi(val task: PlannedTask, val done: Boolean)

data class TodayUiState(
    val date: LocalDate = LocalDate.now(),
    val status: CycleStatus? = null,
    val tasks: List<TaskUi> = emptyList(),
    val perfectDay: Boolean = false,
    /** Today's perfect-day bonus row is stored; lags [perfectDay] only until a plan change is reconciled. */
    val perfectDayBanked: Boolean = false,
    val streak: Int = 0,
    val totalXp: Long = 0,
    val level: LevelInfo = Xp.levelInfo(0),
    val xpEarnedToday: Int = 0,
)

/** Historical context for one exercise, for progressive-overload hints. */
data class ExerciseStats(
    val allTimeBestLbs: Double? = null,
    val lastTopSet: WorkoutSet? = null,
    val est1RmLbs: Double? = null,
)

data class WorkoutUiState(
    val workout: DayWorkout? = null,
    val sets: List<WorkoutSet> = emptyList(),
    val todayVolume: Double = 0.0,
    val workoutDone: Boolean = false,
    val stats: Map<String, ExerciseStats> = emptyMap(),
    /** Total volume from the same weekday last week, if any was logged. */
    val lastWeekVolume: Double? = null,
)

data class MacroTotals(
    val kcal: Int = 0,
    val proteinG: Int = 0,
    val carbsG: Int = 0,
    val fatG: Int = 0,
)

data class FuelUiState(
    val entries: List<FoodEntry> = emptyList(),
    val totals: MacroTotals = MacroTotals(),
    val targets: MacroTargets =
        NutritionEngine.targets(BodyProfile(31, 72, 170.0, true, ActivityLevel.MODERATE, 400)),
    val presets: List<FoodPreset> = FoodPresets.ALL,
    val proteinHit: Boolean = false,
)

data class ProgressUiState(
    val weights: List<WeightEntry> = emptyList(),
    val unlockedIds: Set<String> = emptySet(),
    val totalVolume: Long = 0,
    val prCount: Int = 0,
    val workoutsCompleted: Int = 0,
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = Repository(AppDatabase.get(app))
    private val settingsStore = SettingsStore(app)

    /** Bumped on resume so "today" flows recompute after midnight. */
    private val today = MutableStateFlow(LocalDate.now())

    /** One-shot celebration messages (XP toasts, PRs, achievement unlocks). */
    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    val settings: StateFlow<Settings?> = settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val statusFlow = combine(today, settingsStore.settings) { date, s ->
        Triple(date, s, CycleEngine.status(date, s.cycleStart, s.activeWeeks))
    }

    // Window covers computeStreak's year-long walk, so it never runs out of data.
    private val recentCompletions = today.flatMapLatest { date ->
        repo.completionDao.since(date.minusDays(Repository.STREAK_LOOKBACK_DAYS).toEpochDay())
    }

    val todayState: StateFlow<TodayUiState> = combine(
        statusFlow,
        recentCompletions,
        repo.completionDao.totalXp(),
    ) { (date, _, status), recent, totalXp ->
        val epochDay = date.toEpochDay()
        val tasks = DailyPlanner.tasksFor(date, status)
        val todayRows = recent.filter { it.epochDay == epochDay }
        val doneIds = todayRows.map { it.taskId }.toSet()
        // Same rule the repository banks the bonus by, so watchPerfectDay sees
        // a mismatch only when the stored bonus really is out of date.
        val perfect = Repository.isPerfectDay(tasks.map { it.id }, doneIds)
        val streak = computeStreak(date, recent, includeToday = perfect)
        TodayUiState(
            date = date,
            status = status,
            tasks = tasks.map { TaskUi(it, it.id in doneIds) },
            perfectDay = perfect,
            perfectDayBanked = DailyPlanner.PERFECT_DAY_TASK_ID in doneIds,
            streak = streak,
            totalXp = totalXp,
            level = Xp.levelInfo(totalXp),
            xpEarnedToday = todayRows.sumOf { it.xp },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TodayUiState())

    private val todaySets = today.flatMapLatest { date -> repo.workoutSetDao.forDay(date.toEpochDay()) }

    private val exerciseStats = combine(today, todaySets) { date, _ ->
        val workout = WorkoutPlan.forDay(date.dayOfWeek)
            ?: return@combine emptyMap<String, ExerciseStats>()
        val names = workout.exercises.map { it.name }
        val history = repo.workoutSetDao.historyFor(names, date.toEpochDay()).filter { it.reps > 0 }
        names.associateWith { name ->
            val h = history.filter { it.exercise == name }
            val lastDay = h.maxOfOrNull { it.epochDay }
            ExerciseStats(
                allTimeBestLbs = h.maxOfOrNull { it.weightLbs },
                lastTopSet = h.filter { it.epochDay == lastDay }.maxByOrNull { it.weightLbs },
                est1RmLbs = h.mapNotNull { NutritionEngine.estimate1Rm(it.weightLbs, it.reps) }.maxOrNull(),
            )
        }
    }

    val workoutState: StateFlow<WorkoutUiState> = combine(
        today, todaySets, todayState, exerciseStats,
    ) { date, sets, t, stats ->
        WorkoutUiState(
            workout = WorkoutPlan.forDay(date.dayOfWeek),
            sets = sets,
            todayVolume = sets.sumOf { it.weightLbs * it.reps },
            workoutDone = t.tasks.any { it.task.id == "workout" && it.done },
            stats = stats,
            lastWeekVolume = repo.workoutSetDao.volumeForDay(date.toEpochDay() - 7).takeIf { it > 0 },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, WorkoutUiState())

    private val latestWeight = repo.weightDao.all().map { it.lastOrNull()?.weightLbs }

    /**
     * Targets from the real profile, or null until settings have been read.
     * XP writes that depend on the protein target use this, never the
     * display default below.
     */
    private val loadedTargets: StateFlow<MacroTargets?> = combine(settingsStore.settings, latestWeight) { s, w ->
        NutritionEngine.targets(s.profile(w))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Live science targets — recomputed whenever profile or weight changes. */
    val targetsState: StateFlow<MacroTargets> = loadedTargets
        .map { it ?: FuelUiState().targets }
        .stateIn(viewModelScope, SharingStarted.Eagerly, FuelUiState().targets)

    /** 0 while the profile is unknown: Repository then neither banks nor revokes the protein bonus. */
    private fun proteinTargetForXp(): Int = loadedTargets.value?.proteinG ?: 0

    private val todayFood = today.flatMapLatest { repo.foodDao.forDay(it.toEpochDay()) }

    val fuelState: StateFlow<FuelUiState> = combine(todayFood, targetsState) { entries, targets ->
        val totals = MacroTotals(
            kcal = entries.sumOf { it.kcal },
            proteinG = entries.sumOf { it.proteinG },
            carbsG = entries.sumOf { it.carbsG },
            fatG = entries.sumOf { it.fatG },
        )
        FuelUiState(
            entries = entries,
            totals = totals,
            targets = targets,
            presets = FoodPresets.ALL,
            proteinHit = targets.proteinG > 0 && totals.proteinG >= targets.proteinG,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, FuelUiState())

    /** Top-3 coach cards for today, recomputed as the day's data changes. */
    val insights: StateFlow<List<Insight>> = combine(
        todayState, fuelState, repo.weightDao.all(), recentCompletions, todaySets,
    ) { t, f, weightsAll, recent, sets ->
        val status = t.status ?: return@combine emptyList()
        val epoch = t.date.toEpochDay()
        val byDay = recent.groupBy({ it.epochDay }, { it.taskId })
        // Only days that have activity at all count as trackable misses.
        val sleepMisses = (1..7).count { d ->
            byDay[epoch - d]?.let { "sleep" !in it } == true
        }
        val creatineDays = recent
            .filter { it.taskId == "pwo_shake" || it.taskId == "creatine_rest" }
            .map { it.epochDay }.distinct().size
        InsightEngine.insightsFor(
            t.date,
            InsightData(
                status = status,
                weights = weightsAll.filter { it.epochDay >= epoch - 30 }
                    .map { it.epochDay to it.weightLbs },
                currentWeightLbs = weightsAll.lastOrNull()?.weightLbs
                    ?: (f.targets.proteinG / 1.2), // protein target is 1.2 g/lb, so this recovers profile weight
                proteinTodayG = f.totals.proteinG,
                kcalToday = f.totals.kcal,
                targets = f.targets,
                foodLoggedToday = f.entries.isNotEmpty(),
                sleepMisses7d = sleepMisses,
                creatineDays = creatineDays,
                todayVolumeLbs = sets.sumOf { it.weightLbs * it.reps },
                lastSameWeekdayVolumeLbs = repo.workoutSetDao.volumeForDay(epoch - 7).takeIf { it > 0 },
                streak = t.streak,
            ),
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val progressState: StateFlow<ProgressUiState> = combine(
        repo.weightDao.all(),
        repo.achievementDao.all(),
        repo.workoutSetDao.totalVolume(),
        repo.workoutSetDao.prCount(),
        repo.completionDao.workoutCount(),
    ) { weights, unlocked, volume, prs, workouts ->
        ProgressUiState(
            weights = weights,
            unlockedIds = unlocked.map { it.achievementId }.toSet(),
            totalVolume = volume.toLong(),
            prCount = prs,
            workoutsCompleted = workouts,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ProgressUiState())

    init {
        watchPerfectDay()
        watchAchievements()
    }

    fun refreshToday() {
        today.value = LocalDate.now()
    }

    fun toggleTask(taskUi: TaskUi) {
        val t = todayState.value
        viewModelScope.launch {
            val result = repo.toggleTask(
                date = t.date,
                task = taskUi.task,
                plannedTasks = t.tasks.map { it.task },
                streakBeforeToday = if (t.perfectDay) (t.streak - 1).coerceAtLeast(0) else t.streak,
                nowMillis = System.currentTimeMillis(),
            )
            announce(result, taskUi)
        }
    }

    /** Check-only variant for buttons like "Finish workout": never un-checks. */
    fun completeTask(taskUi: TaskUi) {
        val t = todayState.value
        viewModelScope.launch {
            val result = repo.completeTask(
                date = t.date,
                task = taskUi.task,
                plannedTasks = t.tasks.map { it.task },
                streakBeforeToday = if (t.perfectDay) (t.streak - 1).coerceAtLeast(0) else t.streak,
                nowMillis = System.currentTimeMillis(),
            ) ?: return@launch
            announce(result, taskUi)
        }
    }

    private suspend fun announce(result: ToggleResult, taskUi: TaskUi) {
        when (result) {
            ToggleResult.CHECKED_PERFECT ->
                _events.send("PERFECT DAY! +${taskUi.task.xp} XP + bonus 🏆")
            ToggleResult.CHECKED ->
                _events.send("+${taskUi.task.xp} XP — ${taskUi.task.title}")
            ToggleResult.UNCHECKED -> Unit
        }
    }

    fun logSet(exercise: String, weightLbs: Double, reps: Int) {
        viewModelScope.launch {
            val pr = repo.logSet(today.value, exercise, weightLbs, reps, System.currentTimeMillis())
            _events.send(
                when (pr) {
                    PrResult.NEW_PR ->
                        "NEW PR on $exercise — ${weightLbs.trimZeros()} lb! +${DailyPlanner.PR_XP} XP 🎉"
                    // One PR bonus per exercise per day: it already moved to this set.
                    PrResult.PR_RAISED ->
                        "PR raised on $exercise — ${weightLbs.trimZeros()} lb! 🎉"
                    PrResult.NONE ->
                        "Set logged: $exercise ${weightLbs.trimZeros()} lb × $reps"
                },
            )
        }
    }

    fun deleteSet(set: WorkoutSet) {
        viewModelScope.launch { repo.deleteSet(set, System.currentTimeMillis()) }
    }

    fun logWeight(weightLbs: Double) {
        viewModelScope.launch {
            repo.logWeight(today.value, weightLbs)
            _events.send("Body weight logged: ${weightLbs.trimZeros()} lb")
        }
    }

    fun logFood(preset: FoodPreset) =
        logCustomFood(preset.name, preset.kcal, preset.proteinG, preset.carbsG, preset.fatG)

    fun logCustomFood(name: String, kcal: Int, proteinG: Int, carbsG: Int, fatG: Int) {
        viewModelScope.launch {
            val entry = FoodEntry(
                epochDay = today.value.toEpochDay(),
                name = name,
                kcal = kcal,
                proteinG = proteinG,
                carbsG = carbsG,
                fatG = fatG,
                loggedAtMillis = System.currentTimeMillis(),
            )
            val hitTarget = repo.logFood(entry, proteinTargetForXp())
            _events.send(
                if (hitTarget) {
                    "🎯 Protein target hit! +${DailyPlanner.FUEL_PROTEIN_XP} XP"
                } else {
                    "Logged: $name"
                },
            )
        }
    }

    fun deleteFood(entry: FoodEntry) {
        viewModelScope.launch { repo.deleteFood(entry, proteinTargetForXp()) }
    }

    fun setAge(years: Int) = viewModelScope.launch { settingsStore.setAge(years) }
    fun setHeightInches(inches: Int) = viewModelScope.launch { settingsStore.setHeightInches(inches) }
    fun setIsMale(male: Boolean) = viewModelScope.launch { settingsStore.setIsMale(male) }
    fun setActivity(level: ActivityLevel) = viewModelScope.launch { settingsStore.setActivity(level) }
    fun setSurplus(kcal: Int) = viewModelScope.launch { settingsStore.setSurplus(kcal) }

    /** Profile weight used for the targets until the first weigh-in is logged. */
    fun setStartWeight(lbs: Int) = viewModelScope.launch { settingsStore.setStartWeight(lbs) }

    // Cycle changes move phase boundaries, so reminder alarms are re-derived
    // after every write (sequentially, to avoid racing the DataStore read).
    // Today's perfect-day bonus follows the new plan through watchPerfectDay.
    fun setCycleStart(date: LocalDate) = viewModelScope.launch {
        settingsStore.setCycleStart(date)
        MuscleQuestApp.syncReminders(getApplication())
    }

    fun setActiveWeeks(weeks: Int) = viewModelScope.launch {
        settingsStore.setActiveWeeks(weeks)
        MuscleQuestApp.syncReminders(getApplication())
    }

    fun setRemindersEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsStore.setRemindersEnabled(enabled)
        MuscleQuestApp.syncReminders(getApplication())
    }

    /**
     * A plan change can finish or reopen today without a check-off (a later
     * cycle start drops the open dose tasks, an earlier one adds them, and so
     * can a settings reset or an app update). The streak counts past days by
     * their stored bonus row, so whenever today's state shows the row out of
     * step with the plan, it is banked or revoked to match; otherwise a day
     * shown as perfect would drop out of the streak tomorrow.
     *
     * Driven by the state itself rather than by the setters, so a repair cut
     * short (the process dying right after a settings write) is redone on the
     * next launch. It can't loop: the reconcile re-reads the day in a
     * transaction, and the row it writes brings the two sides back in step.
     */
    private fun watchPerfectDay() {
        viewModelScope.launch {
            todayState.collect { t ->
                if (t.status == null || t.perfectDay == t.perfectDayBanked) return@collect
                repo.reconcilePerfectDay(t.date, t.tasks.map { it.task.id }, System.currentTimeMillis())
            }
        }
    }

    /**
     * Streak = consecutive perfect days ending yesterday (plus today when
     * [includeToday]). Past days count from their stored outcome, the
     * perfect-day bonus row banked when the day's last task was checked off
     * (and revoked on any uncheck), not by re-deriving that day's plan from
     * the current cycle settings.
     */
    private fun computeStreak(
        date: LocalDate,
        recent: List<Completion>,
        includeToday: Boolean,
    ): Int {
        val perfectDays = recent
            .filter { it.taskId == DailyPlanner.PERFECT_DAY_TASK_ID }
            .mapTo(HashSet()) { it.epochDay }
        return Xp.streak(perfectDays, date.toEpochDay(), todayPerfect = includeToday)
    }

    /** Everything the achievement watcher reacts to, captured together. */
    private class AchievementInputs(
        val settings: Settings,
        val status: CycleStatus,
        val today: TodayUiState,
        val progress: ProgressUiState,
        val foodLoggedDays: Int,
    )

    private fun watchAchievements() {
        viewModelScope.launch {
            // Guards against re-announcing an unlock while progressState is
            // still catching up to the freshly inserted row.
            val announced = mutableSetOf<String>()
            combine(
                statusFlow,
                todayState,
                progressState,
                // Live, so logging food on a new day re-checks Fuel Accountant
                // even when no completion row changes.
                repo.foodDao.daysLogged(),
            ) { (_, s, status), t, p, foodDays -> AchievementInputs(s, status, t, p, foodDays) }
                .collect { input ->
                    val t = input.today
                    val p = input.progress
                    if (t.status == null) return@collect // todayState hasn't loaded yet
                    // Phase and cycle windows come from one settings snapshot, so
                    // a just-changed start date can't mix old and new values.
                    val s = input.settings
                    val status = input.status
                    val started = status.daysUntilStart == 0
                    val pastActive = started && status.phase != Phase.ON_CYCLE
                    val pastPct = started &&
                        (status.phase == Phase.RECOVERY || status.phase == Phase.MAINTENANCE)
                    // Full Send and Landed the Plane count only work dated inside
                    // their windows, so moving the start date into the past (or a
                    // workout before the cycle) can't unlock them.
                    val cycleWorkouts = if (pastActive) {
                        val active = CycleEngine.activeEpochDays(s.cycleStart, s.activeWeeks)
                        repo.completionDao.countForTaskBetween("workout", active.first, active.last)
                    } else {
                        0
                    }
                    val pctDoseDays = if (pastPct) {
                        val pct = CycleEngine.pctEpochDays(s.cycleStart, s.activeWeeks)
                        repo.completionDao.countForTaskBetween("pct_dose", pct.first, pct.last)
                    } else {
                        0
                    }
                    val zone = ZoneId.systemDefault()
                    val earlyWorkouts = repo.completionDao.workoutCompletionTimes().count {
                        Achievements.isEarlyWorkout(it, zone)
                    }
                    val stats = StatsSnapshot(
                        workoutsCompleted = p.workoutsCompleted,
                        earlyWorkouts = earlyWorkouts,
                        currentStreak = t.streak,
                        bothDoseDays = repo.completionDao.bothDoseDays().first(),
                        prCount = p.prCount,
                        totalVolumeLbs = p.totalVolume,
                        waterGoalDays = repo.completionDao.waterGoalDays().first(),
                        level = t.level.level,
                        phase = status.phase,
                        cycleCompleted = pastActive && cycleWorkouts > 0,
                        pctCompleted = pastPct && pctDoseDays >= Achievements.PCT_DOSE_DAYS_REQUIRED,
                        proteinTargetDays =
                            repo.completionDao.countForTask(DailyPlanner.FUEL_PROTEIN_TASK_ID),
                        foodLoggedDays = input.foodLoggedDays,
                    )
                    // Unlock state is read from the DAO, not the progressState
                    // snapshot: at startup that StateFlow still holds its empty
                    // default and would re-award everything already unlocked.
                    val unlockedNow = repo.achievementDao.all().first()
                        .map { it.achievementId }
                        .toSet()
                    val fresh = Achievements.earned(stats)
                        .filter { it.id !in unlockedNow && announced.add(it.id) }
                    fresh.forEach { a ->
                        if (repo.unlock(a, today.value, System.currentTimeMillis())) {
                            _events.send("${a.emoji} Achievement unlocked: ${a.title}! +${a.xpReward} XP")
                        }
                    }
                }
        }
    }
}

private fun Double.trimZeros(): String =
    if (this == this.toLong().toDouble()) this.toLong().toString() else "%.1f".format(this)
