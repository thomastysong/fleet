package com.musclequest.app.notifications

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.musclequest.app.MuscleQuestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Re-arms the reminder alarms after a reboot, and re-anchors their local-time
 * triggers after clock or timezone changes (DST included) so a 4:30 AM dose
 * reminder stays 4:30 AM wall-clock. Direct-boot aware: LOCKED_BOOT_COMPLETED
 * arrives before the first unlock, so a phone that restarts overnight still
 * gets its morning reminder; [MuscleQuestApp.syncReminders] schedules from the
 * device-protected mirror then. Also re-syncs when the exact-alarm permission
 * is granted, so reminders switch to exact timing at once, and after an app
 * update: AlarmManager keeps a package's alarms across an update, so without
 * a re-sync the old build's alarms (and slot meanings) would fire until the
 * app next ran.
 */
class BootReceiver : BroadcastReceiver() {

    private val actions = setOf(
        Intent.ACTION_LOCKED_BOOT_COMPLETED,
        Intent.ACTION_BOOT_COMPLETED,
        Intent.ACTION_TIMEZONE_CHANGED,
        Intent.ACTION_TIME_CHANGED,
        AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        Intent.ACTION_MY_PACKAGE_REPLACED,
    )

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in actions) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                MuscleQuestApp.syncReminders(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
