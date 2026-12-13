package com.musclequest.app

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.core.os.UserManagerCompat
import com.musclequest.app.data.Settings
import com.musclequest.app.data.SettingsStore
import com.musclequest.app.notifications.ReminderScheduler
import com.musclequest.app.notifications.ReminderState
import java.util.concurrent.TimeoutException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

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

        /** Runs settings reads that [readSettings] may abandon on timeout. */
        private val readScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        // Well inside a receiver's goAsync window; a normal read takes milliseconds.
        private const val READ_TIMEOUT_MS = 4_000L

        /**
         * Arms or disarms the daily reminder alarms based on the saved settings.
         * Safe to call from anywhere and never throws (except cancellation).
         * While the user is unlocked it reads DataStore and refreshes the
         * device-protected mirror; before the first unlock after a reboot it
         * schedules from that mirror instead, or does nothing if there is none.
         * If DataStore can't be read (or the read stalls), it schedules from
         * the last good mirror and leaves the mirror as it is: skipping the
         * sync would leave a slot that just fired, or every slot after a
         * reboot, unarmed.
         */
        suspend fun syncReminders(context: Context) {
            try {
                syncMutex.withLock {
                    val source = if (UserManagerCompat.isUserUnlocked(context)) {
                        refreshMirror(context) ?: ReminderState.readMirror(context)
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

        /**
         * Reads DataStore and saves the result as the mirror. Returns null,
         * leaving the mirror untouched, if the read fails or stalls.
         */
        private suspend fun refreshMirror(context: Context): ReminderState.Mirror? {
            val settings = try {
                readSettings(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read settings; scheduling from the last mirror", e)
                return null
            }
            return ReminderState.Mirror(
                remindersEnabled = settings.remindersEnabled,
                cycleStartEpochDay = settings.cycleStartEpochDay,
                activeWeeks = settings.activeWeeks,
            ).also { ReminderState.saveMirror(context, it) }
        }

        /**
         * Strict, time-bounded read: throws on a read error or a stalled read,
         * so syncMutex isn't held past [READ_TIMEOUT_MS]. DataStore runs the
         * read under its own Job, so cancelling the caller (and with it a
         * plain withTimeout) can't cut a stalled read short; awaiting it from
         * a detached scope can. The timeout is thrown as a plain exception
         * because refreshMirror rethrows CancellationException.
         */
        private suspend fun readSettings(context: Context): Settings {
            val read = readScope.async { SettingsStore(context).readOnce() }
            return withTimeoutOrNull(READ_TIMEOUT_MS) { read.await() }
                ?: throw TimeoutException("Settings read took over $READ_TIMEOUT_MS ms")
        }
    }
}
