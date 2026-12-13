package com.musclequest.app

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.core.os.UserManagerCompat
import com.musclequest.app.data.SettingsStore
import com.musclequest.app.notifications.ReminderScheduler
import com.musclequest.app.notifications.ReminderState
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MuscleQuestApp : Application() {

    // Startup work must never take the process down.
    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Log.w(TAG, "Background startup work failed", e) },
    )

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            // The reminder receivers are direct-boot aware, so this process can
            // start before the first unlock after a reboot. Credential-encrypted
            // storage (DataStore included) is unreadable then; syncReminders
            // falls back to the device-protected mirror.
            if (UserManagerCompat.isUserUnlocked(this@MuscleQuestApp)) {
                try {
                    SettingsStore(this@MuscleQuestApp).ensureInitialized()
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't initialize settings", e)
                }
            }
            syncReminders(this@MuscleQuestApp)
        }
    }

    companion object {
        private const val TAG = "MuscleQuestApp"

        /** Serializes syncs from launch, receivers, and the UI. */
        private val syncMutex = Mutex()

        /**
         * Arms or disarms the daily reminder alarms based on the saved settings.
         * Safe to call from anywhere and never throws (except cancellation).
         * While the user is unlocked it reads DataStore and refreshes the
         * device-protected mirror; before the first unlock after a reboot it
         * schedules from that mirror instead, or does nothing if there is none.
         */
        suspend fun syncReminders(context: Context) {
            try {
                syncMutex.withLock {
                    val source = if (UserManagerCompat.isUserUnlocked(context)) {
                        val settings = SettingsStore(context).settings.first()
                        ReminderState.Mirror(
                            remindersEnabled = settings.remindersEnabled,
                            cycleStartEpochDay = settings.cycleStartEpochDay,
                            activeWeeks = settings.activeWeeks,
                        ).also { ReminderState.saveMirror(context, it) }
                    } else {
                        ReminderState.readMirror(context)
                    }
                    if (source != null) {
                        if (source.remindersEnabled) {
                            ReminderScheduler.scheduleNext(context, source.cycleStart, source.activeWeeks)
                        } else {
                            ReminderScheduler.cancelAll(context)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't sync reminders", e)
            }
        }
    }
}
