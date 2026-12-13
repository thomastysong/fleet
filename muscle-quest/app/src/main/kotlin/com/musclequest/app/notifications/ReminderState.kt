package com.musclequest.app.notifications

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate

/**
 * Small reminder bookkeeping store in device-protected storage, so it can be
 * read and written before the first unlock after a reboot (direct boot), when
 * the credential-encrypted DataStore is unreadable.
 *
 * It holds:
 *  - a mirror of the settings that scheduling needs, refreshed on every
 *    unlocked sync, so alarms can be re-armed on LOCKED_BOOT_COMPLETED;
 *  - per slot, the trigger time last armed and the trigger time last
 *    delivered, so a re-sync can tell a reminder that is due but still in
 *    flight from one that has already gone off.
 */
internal object ReminderState {

    private const val FILE = "reminder_state"
    private const val KEY_ENABLED = "mirror_reminders_enabled"
    private const val KEY_CYCLE_START = "mirror_cycle_start_epoch_day"
    private const val KEY_ACTIVE_WEEKS = "mirror_active_weeks"
    private const val PREFIX_ARMED = "armed_at_"
    private const val PREFIX_DELIVERED = "delivered_at_"

    /** The settings fields reminder scheduling depends on. */
    data class Mirror(
        val remindersEnabled: Boolean,
        val cycleStartEpochDay: Long,
        val activeWeeks: Int,
    ) {
        val cycleStart: LocalDate get() = LocalDate.ofEpochDay(cycleStartEpochDay)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun saveMirror(context: Context, mirror: Mirror) {
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, mirror.remindersEnabled)
            .putLong(KEY_CYCLE_START, mirror.cycleStartEpochDay)
            .putInt(KEY_ACTIVE_WEEKS, mirror.activeWeeks)
            .apply()
    }

    /** The last mirrored settings, or null if no unlocked sync has written them yet. */
    fun readMirror(context: Context): Mirror? {
        val p = prefs(context)
        if (!p.contains(KEY_ENABLED) || !p.contains(KEY_CYCLE_START) || !p.contains(KEY_ACTIVE_WEEKS)) {
            return null
        }
        return Mirror(
            remindersEnabled = p.getBoolean(KEY_ENABLED, true),
            cycleStartEpochDay = p.getLong(KEY_CYCLE_START, 0L),
            activeWeeks = p.getInt(KEY_ACTIVE_WEEKS, 0),
        )
    }

    /** Trigger time (epoch millis) the slot is armed for, or 0 if none. */
    fun armedAt(context: Context, requestCode: Int): Long =
        prefs(context).getLong(PREFIX_ARMED + requestCode, 0L)

    fun setArmed(context: Context, requestCode: Int, triggerAt: Long) {
        prefs(context).edit().putLong(PREFIX_ARMED + requestCode, triggerAt).apply()
    }

    fun clearArmed(context: Context, requestCode: Int) {
        prefs(context).edit().remove(PREFIX_ARMED + requestCode).apply()
    }

    /** Trigger time (epoch millis) of the slot's last delivered alarm, or 0 if none. */
    fun deliveredAt(context: Context, requestCode: Int): Long =
        prefs(context).getLong(PREFIX_DELIVERED + requestCode, 0L)

    /**
     * Records that the alarm armed for [triggerAt] went off. apply() updates
     * the shared in-memory copy at once, so a sync started right after sees
     * it, and the receiver's goAsync() finish waits for the disk write.
     */
    fun markDelivered(context: Context, requestCode: Int, triggerAt: Long) {
        prefs(context).edit().putLong(PREFIX_DELIVERED + requestCode, triggerAt).apply()
    }
}
