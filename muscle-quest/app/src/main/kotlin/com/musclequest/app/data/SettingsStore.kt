package com.musclequest.app.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.musclequest.app.domain.ActivityLevel
import com.musclequest.app.domain.BodyProfile
import com.musclequest.app.domain.CycleEngine
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen

// A corrupt preferences file is replaced with defaults instead of failing
// every read (and with it, every launch).
private val Context.dataStore by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

data class Settings(
    val cycleStartEpochDay: Long,
    val activeWeeks: Int,
    val remindersEnabled: Boolean,
    val ageYears: Int,
    val heightInches: Int,
    val isMale: Boolean,
    val activity: ActivityLevel,
    val surplusKcal: Int,
    /** Fallback until the first weigh-in is logged. */
    val startWeightLbs: Double,
) {
    val cycleStart: LocalDate get() = LocalDate.ofEpochDay(cycleStartEpochDay)

    fun profile(currentWeightLbs: Double?): BodyProfile = BodyProfile(
        ageYears = ageYears,
        heightInches = heightInches,
        weightLbs = currentWeightLbs ?: startWeightLbs,
        isMale = isMale,
        activity = activity,
        surplusKcal = surplusKcal,
    )
}

class SettingsStore(private val context: Context) {

    private object Keys {
        val CYCLE_START = longPreferencesKey("cycle_start_epoch_day")
        val ACTIVE_WEEKS = intPreferencesKey("active_weeks")
        val REMINDERS = booleanPreferencesKey("reminders_enabled")
        val AGE = intPreferencesKey("age_years")
        val HEIGHT_IN = intPreferencesKey("height_inches")
        val IS_MALE = booleanPreferencesKey("is_male")
        val ACTIVITY = stringPreferencesKey("activity_level")
        val SURPLUS = intPreferencesKey("surplus_kcal")
        val START_WEIGHT = intPreferencesKey("start_weight_lbs")
    }

    /**
     * Live settings. A read error (IOException) is retried with a capped
     * backoff instead of ending the flow or standing in defaults, so
     * collectors get no value until the real values can be read (collectors
     * that seed their own default, like stateIn, still show it meanwhile).
     * A corrupt file is not an error here: the corruption handler durably
     * resets it to defaults.
     */
    val settings: Flow<Settings> = context.dataStore.data
        .retryWhen { e, attempt ->
            if (e !is IOException) return@retryWhen false
            Log.w(TAG, "Couldn't read settings; retrying", e)
            delay(retryDelayMillis(attempt))
            true
        }
        .map(::toSettings)

    /**
     * One strict read for callers that act on or persist the result (the
     * reminder sync): a read error is thrown, never retried or defaulted.
     */
    suspend fun readOnce(): Settings = toSettings(context.dataStore.data.first())

    private fun toSettings(prefs: Preferences) = Settings(
        cycleStartEpochDay = prefs[Keys.CYCLE_START] ?: LocalDate.now().toEpochDay(),
        activeWeeks = prefs[Keys.ACTIVE_WEEKS] ?: CycleEngine.DEFAULT_ACTIVE_WEEKS,
        remindersEnabled = prefs[Keys.REMINDERS] ?: true,
        ageYears = prefs[Keys.AGE] ?: 31,
        heightInches = prefs[Keys.HEIGHT_IN] ?: 72,
        isMale = prefs[Keys.IS_MALE] ?: true,
        activity = prefs[Keys.ACTIVITY]?.let { name ->
            ActivityLevel.entries.firstOrNull { it.name == name }
        } ?: ActivityLevel.MODERATE,
        surplusKcal = prefs[Keys.SURPLUS] ?: 400,
        startWeightLbs = (prefs[Keys.START_WEIGHT] ?: 170).toDouble(),
    )

    // 200 ms, doubling, capped at 5 s; the shift is clamped so it can't overflow.
    private fun retryDelayMillis(attempt: Long): Long =
        (RETRY_BASE_MS shl attempt.coerceAtMost(5).toInt()).coerceAtMost(RETRY_MAX_MS)

    /**
     * The cycle-start default must be made durable on first launch: a value
     * synthesized at read time re-anchors to "today" on every process start,
     * so the cycle would sit on Day 1 forever and never reach PCT.
     */
    suspend fun ensureInitialized() {
        context.dataStore.edit { prefs ->
            if (prefs[Keys.CYCLE_START] == null) {
                prefs[Keys.CYCLE_START] = LocalDate.now().toEpochDay()
            }
        }
    }

    /** A failed write (e.g. a full disk) keeps the old value instead of crashing the caller. */
    private suspend fun update(transform: (MutablePreferences) -> Unit) {
        try {
            context.dataStore.edit { transform(it) }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save settings", e)
        }
    }

    suspend fun setCycleStart(date: LocalDate) {
        update { it[Keys.CYCLE_START] = date.toEpochDay() }
    }

    suspend fun setActiveWeeks(weeks: Int) {
        update {
            it[Keys.ACTIVE_WEEKS] = weeks.coerceIn(CycleEngine.DEFAULT_ACTIVE_WEEKS, CycleEngine.MAX_ACTIVE_WEEKS)
        }
    }

    suspend fun setRemindersEnabled(enabled: Boolean) {
        update { it[Keys.REMINDERS] = enabled }
    }

    suspend fun setAge(years: Int) {
        update { it[Keys.AGE] = years.coerceIn(16, 90) }
    }

    suspend fun setHeightInches(inches: Int) {
        update { it[Keys.HEIGHT_IN] = inches.coerceIn(48, 90) }
    }

    suspend fun setIsMale(male: Boolean) {
        update { it[Keys.IS_MALE] = male }
    }

    suspend fun setActivity(level: ActivityLevel) {
        update { it[Keys.ACTIVITY] = level.name }
    }

    suspend fun setSurplus(kcal: Int) {
        update { it[Keys.SURPLUS] = kcal.coerceIn(0, 1000) }
    }

    suspend fun setStartWeight(lbs: Int) {
        update { it[Keys.START_WEIGHT] = lbs.coerceIn(80, 400) }
    }

    private companion object {
        const val TAG = "SettingsStore"
        const val RETRY_BASE_MS = 200L
        const val RETRY_MAX_MS = 5_000L
    }
}
