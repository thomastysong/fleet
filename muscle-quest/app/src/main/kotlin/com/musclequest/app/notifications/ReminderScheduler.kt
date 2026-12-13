package com.musclequest.app.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.musclequest.app.data.Settings
import com.musclequest.app.domain.CycleEngine
import com.musclequest.app.domain.CycleStatus
import com.musclequest.app.domain.Phase
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

/**
 * Four daily reminder slots, armed as one-shot alarms: inexact repeating
 * alarms are deferred for hours by Doze — fatal for a 4:30 AM dose window.
 * Each slot is computed for the date it will actually fire on, so the text
 * follows the cycle phase (Alpha-AF during PCT, nothing misleading
 * off-cycle) and the time follows the weekend shift.
 * [ReminderReceiver] re-arms every slot after each firing, and app launch,
 * boot, and clock/timezone changes re-anchor local time.
 */
object ReminderScheduler {

    /** Every slot must be listed here so [cancelAll] covers it. */
    enum class Slot(val requestCode: Int) { AM(1001), PM(1002), WIND_DOWN(1003), PCT_DOSE(1004) }

    private data class Spec(val hour: Int, val minute: Int, val title: String, val message: String)

    private const val TAG = "ReminderScheduler"

    /** PM dose pauses off-cycle, so a slot's next applicable day can be ahead. */
    private const val LOOKAHEAD_DAYS = 14

    /**
     * How long after its trigger time an armed but undelivered alarm is still
     * worth firing. Inexact alarms can legitimately arrive up to an hour late
     * on Android 12+, so a re-sync inside that window must not skip the slot
     * to its next day.
     */
    private const val OVERDUE_GRACE_MS = 60 * 60 * 1000L

    /** Small delay for an overdue reminder that is fired right away. */
    private const val CATCH_UP_DELAY_MS = 5_000L

    fun scheduleNext(context: Context, settings: Settings) {
        scheduleNext(context, settings.cycleStart, settings.activeWeeks)
    }

    fun scheduleNext(context: Context, cycleStart: LocalDate, activeWeeks: Int) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        Slot.entries.forEach { slot ->
            scheduleSlot(context, alarmManager, slot, today, zone, now, cycleStart, activeWeeks)
        }
    }

    private fun scheduleSlot(
        context: Context,
        alarmManager: AlarmManager,
        slot: Slot,
        today: LocalDate,
        zone: ZoneId,
        now: Long,
        cycleStart: LocalDate,
        activeWeeks: Int,
    ) {
        val code = slot.requestCode
        val armedAt = ReminderState.armedAt(context, code)
        val deliveredAt = ReminderState.deliveredAt(context, code)
        for (offset in 0 until LOOKAHEAD_DAYS) {
            val date = today.plusDays(offset.toLong())
            val status = CycleEngine.status(date, cycleStart, activeWeeks)
            val spec = specFor(slot, date, status) ?: continue
            val triggerAt = date.atTime(spec.hour, spec.minute).atZone(zone).toInstant().toEpochMilli()
            // An occurrence that already went off is never armed again.
            if (triggerAt == deliveredAt) continue
            if (triggerAt > now) {
                setAlarm(alarmManager, triggerAt, pendingIntent(context, slot, spec, triggerAt))
                ReminderState.setArmed(context, code, triggerAt)
                return
            }
            // Today's time has passed. If this exact occurrence was armed and
            // has not been delivered yet (an inexact alarm still inside its
            // window, or one lost to a reboot), fire it now instead of
            // silently moving the slot to its next day.
            if (triggerAt == armedAt && now - triggerAt <= OVERDUE_GRACE_MS) {
                setAlarm(alarmManager, now + CATCH_UP_DELAY_MS, pendingIntent(context, slot, spec, triggerAt))
                return
            }
        }
        alarmManager.cancel(pendingIntent(context, slot, null, 0L))
        ReminderState.clearArmed(context, code)
    }

    fun cancelAll(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        Slot.entries.forEach {
            alarmManager.cancel(pendingIntent(context, it, null, 0L))
            ReminderState.clearArmed(context, it.requestCode)
        }
    }

    private fun setAlarm(alarmManager: AlarmManager, triggerAt: Long, pi: PendingIntent) {
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (canExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                return
            } catch (e: SecurityException) {
                // Exact-alarm access was revoked between the check and the call.
                Log.w(TAG, "Exact alarm refused, falling back to inexact", e)
            }
        }
        // Still fires during Doze, but inexact: on Android 12+ the system may
        // deliver it up to an hour after triggerAt (75% of the lead time,
        // capped at 1 h). Settings offers the exact-alarm permission for this.
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }

    private fun specFor(slot: Slot, date: LocalDate, status: CycleStatus): Spec? {
        val weekend = date.dayOfWeek.isWeekend()
        return when (slot) {
            Slot.AM -> when (status.phase) {
                Phase.ON_CYCLE -> Spec(
                    if (weekend) 6 else 4, 30,
                    "Rise & dose 💊",
                    "AM andro dose on an empty stomach, 16 oz water." +
                        if (weekend) "" else " Gym in 60 minutes.",
                )
                // PCT has no AM dose (that is the PCT_DOSE slot), but the
                // weekday wake-up for the 5:30 workout still applies.
                else -> if (weekend) {
                    null
                } else {
                    Spec(4, 30, "Rise & grind 🏋️", "Wake-up call — gym in 60 minutes.")
                }
            }
            Slot.PCT_DOSE -> if (status.phase == Phase.PCT) {
                Spec(
                    if (weekend) 9 else 7, 15,
                    "Alpha-AF with breakfast 💊",
                    "3 capsules with your first meal — every day of PCT, no exceptions.",
                )
            } else {
                null
            }
            Slot.PM -> if (status.phase == Phase.ON_CYCLE) {
                Spec(
                    if (weekend) 18 else 16, 30,
                    "PM dose window ⏰",
                    "Empty stomach? Take the PM dose now — dinner in 45 minutes.",
                )
            } else {
                null
            }
            Slot.WIND_DOWN -> {
                // Bedtime follows the next morning's wake-up: Friday and
                // Saturday nights are late (6:30 wake), Sunday night is early
                // (4:30 Monday wake).
                val lateNight = date.plusDays(1).dayOfWeek.isWeekend()
                Spec(
                    if (lateNight) 21 else 20, 45,
                    "Wind down 😴",
                    "Evening shake, screens off. Lights out at ${if (lateNight) 10 else 9} — " +
                        "that's where the muscle gets built.",
                )
            }
        }
    }

    private fun DayOfWeek.isWeekend(): Boolean = this == DayOfWeek.SATURDAY || this == DayOfWeek.SUNDAY

    /**
     * One PendingIntent per slot (same request code), so arming a slot
     * replaces its previous alarm. [triggerAt] is the occurrence's scheduled
     * time, which the receiver records as delivered.
     */
    private fun pendingIntent(context: Context, slot: Slot, spec: Spec?, triggerAt: Long): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra(ReminderReceiver.EXTRA_ID, slot.requestCode)
            putExtra(ReminderReceiver.EXTRA_TRIGGER_AT, triggerAt)
            if (spec != null) {
                putExtra(ReminderReceiver.EXTRA_TITLE, spec.title)
                putExtra(ReminderReceiver.EXTRA_MESSAGE, spec.message)
            }
        }
        return PendingIntent.getBroadcast(
            context,
            slot.requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
