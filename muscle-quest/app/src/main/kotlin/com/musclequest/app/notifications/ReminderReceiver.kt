package com.musclequest.app.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.musclequest.app.MainActivity
import com.musclequest.app.MuscleQuestApp
import com.musclequest.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Posts a reminder and re-arms the slots. Direct-boot aware, so it can run
 * before the first unlock after a reboot: it only touches device-protected
 * storage, and [MuscleQuestApp.syncReminders] handles the locked state.
 */
class ReminderReceiver : BroadcastReceiver() {

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_ID = "id"
        /** Scheduled time (epoch millis) of the occurrence this alarm is for. */
        const val EXTRA_TRIGGER_AT = "trigger_at"
        const val CHANNEL_ID = "musclequest_reminders"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_ID, 0)
        // Record the delivery before re-syncing: the scheduler fires an armed
        // occurrence that is overdue but undelivered right away, so without
        // this record it would fire this one again.
        val triggerAt = intent.getLongExtra(EXTRA_TRIGGER_AT, 0L)
        if (triggerAt > 0L) ReminderState.markDelivered(context, id, triggerAt)

        // One-shot alarms: re-arm all slots for their next occurrence before
        // anything else, so a missing notification permission can't stop the
        // reminder chain.
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                MuscleQuestApp.syncReminders(context.applicationContext)
            } finally {
                pending.finish()
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        ensureChannel(context)

        val tapIntent = PendingIntent.getActivity(
            context,
            0,
            launchIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(intent.getStringExtra(EXTRA_TITLE) ?: "MuscleQuest")
            .setContentText(intent.getStringExtra(EXTRA_MESSAGE) ?: "Time to check your plan.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(intent.getStringExtra(EXTRA_MESSAGE)))
            .setContentIntent(tapIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        NotificationManagerCompat.from(context).notify(id, notification)
    }

    /**
     * The launcher's own intent (MAIN/LAUNCHER for MainActivity), so a tap
     * brings an existing task to the front instead of stacking a second
     * MainActivity on it. The package is cleared because launchers set only
     * the component, and on older releases Intent.filterEquals also compares
     * the package. getLaunchIntentForPackage can return null before the first
     * unlock (MainActivity is not direct-boot aware), so an equivalent intent
     * is built by hand then.
     */
    private fun launchIntent(context: Context): Intent {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(context, MainActivity::class.java)
        return intent
            .setPackage(null)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Daily reminders",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = "Dose, training, and sleep reminders" },
        )
    }
}
