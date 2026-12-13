package com.musclequest.app

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SystemSettings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.musclequest.app.ui.MainViewModel
import com.musclequest.app.ui.screens.CycleScreen
import com.musclequest.app.ui.screens.FuelScreen
import com.musclequest.app.ui.screens.ProgressScreen
import com.musclequest.app.ui.screens.SettingsScreen
import com.musclequest.app.ui.screens.TodayScreen
import com.musclequest.app.ui.screens.WorkoutScreen
import com.musclequest.app.ui.theme.MuscleQuestTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("today", "Today", Icons.Filled.Checklist),
    Tab("train", "Train", Icons.Filled.FitnessCenter),
    Tab("fuel", "Fuel", Icons.Filled.Restaurant),
    Tab("progress", "Progress", Icons.Filled.EmojiEvents),
    Tab("settings", "Settings", Icons.Filled.Settings),
)

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    /** Activity-owned bookkeeping for the notification prompt (not app settings). */
    private val permissionPrefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    /** True when the system drops our notifications (permission denied or app notifications off). */
    private var notificationsBlocked by mutableStateOf(false)

    /** False on API 31+ when exact alarms are denied, so reminders fall back to inexact. */
    private var exactAlarmsAllowed by mutableStateOf(true)

    // The user asked for reminders and we went to get notification access first:
    // turn reminders on once access is granted (dialog) or found on return (system settings).
    private var enableRemindersOnGrant = false
    private var enableRemindersOnReturn = false

    // Set from launch until the result arrives. Android answers a second request
    // in that window at once with an empty "cancelled" result, so don't send one.
    private var notificationRequestInFlight = false

    /** shouldShowRequestPermissionRationale just before the request in flight was launched. */
    private var rationaleBeforeRequest = false

    /** Activity-level snackbar messages (the ViewModel's events cover everything else). */
    private val messages = Channel<String>(Channel.BUFFERED)

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            onNotificationPermissionResult(granted)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        savedInstanceState?.let {
            enableRemindersOnGrant = it.getBoolean(STATE_ENABLE_ON_GRANT)
            enableRemindersOnReturn = it.getBoolean(STATE_ENABLE_ON_RETURN)
            notificationRequestInFlight = it.getBoolean(STATE_REQUEST_IN_FLIGHT)
            rationaleBeforeRequest = it.getBoolean(STATE_RATIONALE_BEFORE_REQUEST)
        }
        refreshPermissionState()
        // Auto-prompt once ever, on a real first creation only. Rotation, a
        // dark-mode switch or process-death restore must not re-show the dialog
        // and burn the user's last allowed prompt; later asks come from the
        // Reminders toggle in Settings.
        if (savedInstanceState == null &&
            !permissionPrefs.getBoolean(KEY_NOTIF_PROMPTED, false) &&
            canRequestNotificationPermission()
        ) {
            launchNotificationPermission()
        }

        setContent {
            MuscleQuestTheme {
                val navController = rememberNavController()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(Unit) {
                    // collectLatest: a new event preempts the one on screen, so
                    // bulk check-offs don't queue a minute of stale toasts.
                    viewModel.events.collectLatest { snackbarHostState.showSnackbar(it) }
                }
                LaunchedEffect(Unit) {
                    for (message in messages) snackbarHostState.showSnackbar(message)
                }

                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        val backStack by navController.currentBackStackEntryAsState()
                        val currentRoute = backStack?.destination?.route
                        NavigationBar {
                            TABS.forEach { tab ->
                                NavigationBarItem(
                                    // Cycle Map is a child of Today, so Today stays lit there.
                                    selected = currentRoute == tab.route ||
                                        (tab.route == "today" && currentRoute == "cycle"),
                                    onClick = {
                                        // Pop Cycle Map before switching tabs so it is never
                                        // saved into Today's tab state and restored on the
                                        // next Today tap.
                                        if (navController.currentDestination?.route == "cycle") {
                                            navController.popBackStack("today", inclusive = false)
                                        }
                                        navController.navigate(tab.route) {
                                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    val todayState by viewModel.todayState.collectAsState()
                    val workoutState by viewModel.workoutState.collectAsState()
                    val progressState by viewModel.progressState.collectAsState()
                    val settings by viewModel.settings.collectAsState()
                    val fuelState by viewModel.fuelState.collectAsState()
                    val insights by viewModel.insights.collectAsState()
                    val targets by viewModel.targetsState.collectAsState()

                    NavHost(
                        navController = navController,
                        startDestination = "today",
                        modifier = Modifier.padding(innerPadding),
                    ) {
                        composable("today") {
                            TodayScreen(
                                state = todayState,
                                insights = insights,
                                fuel = fuelState,
                                onToggle = viewModel::toggleTask,
                                onOpenCycle = { navController.navigate("cycle") },
                            )
                        }
                        composable("train") {
                            WorkoutScreen(
                                state = workoutState,
                                onLogSet = viewModel::logSet,
                                onDeleteSet = viewModel::deleteSet,
                                onFinishWorkout = {
                                    // completeTask is check-only, so a double-tap
                                    // racing this stale snapshot can't un-check.
                                    todayState.tasks
                                        .firstOrNull { it.task.id == "workout" }
                                        ?.let(viewModel::completeTask)
                                },
                            )
                        }
                        composable("fuel") {
                            FuelScreen(
                                state = fuelState,
                                onLogPreset = viewModel::logFood,
                                onLogCustom = viewModel::logCustomFood,
                                onDelete = viewModel::deleteFood,
                            )
                        }
                        composable("cycle") {
                            CycleScreen(settings = settings, status = todayState.status)
                        }
                        composable("progress") {
                            ProgressScreen(
                                progress = progressState,
                                today = todayState,
                                onLogWeight = viewModel::logWeight,
                            )
                        }
                        composable("settings") {
                            SettingsScreen(
                                settings = settings,
                                targets = targets,
                                notificationsBlocked = notificationsBlocked,
                                exactAlarmsAllowed = exactAlarmsAllowed,
                                onSetCycleStart = viewModel::setCycleStart,
                                onSetActiveWeeks = viewModel::setActiveWeeks,
                                onSetReminders = { enabled -> handleRemindersToggle(enabled) },
                                onOpenNotificationSettings = { fixNotifications() },
                                onRequestExactAlarms = { openExactAlarmSettings() },
                                onSetAge = viewModel::setAge,
                                onSetHeight = viewModel::setHeightInches,
                                onSetIsMale = viewModel::setIsMale,
                                onSetActivity = viewModel::setActivity,
                                onSetSurplus = viewModel::setSurplus,
                                onSetStartWeight = viewModel::setStartWeight,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshToday()
        // Notification access and the exact-alarm grant can both change in
        // system settings while we're in the background.
        refreshPermissionState()
        if (enableRemindersOnReturn) {
            enableRemindersOnReturn = false
            if (!notificationsBlocked) {
                clearNotificationDismissals()
                // Persists the flag and re-syncs the alarms itself.
                viewModel.setRemindersEnabled(true)
                return
            }
        }
        resyncReminders()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ENABLE_ON_GRANT, enableRemindersOnGrant)
        outState.putBoolean(STATE_ENABLE_ON_RETURN, enableRemindersOnReturn)
        outState.putBoolean(STATE_REQUEST_IN_FLIGHT, notificationRequestInFlight)
        outState.putBoolean(STATE_RATIONALE_BEFORE_REQUEST, rationaleBeforeRequest)
    }

    /** Re-arms alarms so an exact-alarm grant made in system settings takes effect at once. */
    private fun resyncReminders() {
        lifecycleScope.launch {
            try {
                MuscleQuestApp.syncReminders(applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Reminder re-sync on resume failed", e)
            }
        }
    }

    private fun refreshPermissionState() {
        notificationsBlocked = notificationsUnavailable()
        exactAlarmsAllowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() != false
        } else {
            true
        }
    }

    /* ------------------------------------------------- notification access */

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * areNotificationsEnabled() is false both when POST_NOTIFICATIONS is denied
     * (API 33+) and when app notifications are switched off in system settings
     * (any API). The explicit permission check is a belt-and-braces extra.
     */
    private fun notificationsUnavailable(): Boolean =
        !NotificationManagerCompat.from(this).areNotificationsEnabled() || !hasNotificationPermission()

    private fun notificationRationale(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)

    /**
     * Whether the system dialog can still appear: never denied before, or denied
     * once (rationale = true). shouldShowRequestPermissionRationale is false both
     * before the first ask and after a permanent denial, hence the stored flag.
     * A dismissal (Back, tap outside) leaves it false too, and so does a
     * permanent denial we never saw, so after [DISMISSALS_BEFORE_SETTINGS] such
     * results in a row we go to system settings instead.
     */
    private fun canRequestNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (hasNotificationPermission()) return false
        if (notificationRationale()) return true
        return !permissionPrefs.getBoolean(KEY_NOTIF_DENIED, false) &&
            permissionPrefs.getInt(KEY_NOTIF_DISMISSALS, 0) < DISMISSALS_BEFORE_SETTINGS
    }

    /**
     * A grant ends a run of dismissals. Called from the grant paths rather than
     * refreshPermissionState, so onCreate/onResume never load the prefs file on
     * the main thread; the count is only ever written on API 33+.
     */
    private fun clearNotificationDismissals() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionPrefs.edit { remove(KEY_NOTIF_DISMISSALS) }
        }
    }

    private fun launchNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || notificationRequestInFlight) return
        permissionPrefs.edit { putBoolean(KEY_NOTIF_PROMPTED, true) }
        rationaleBeforeRequest = notificationRationale()
        // Set before launch(): a synchronous result clears it inside the call.
        notificationRequestInFlight = true
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun onNotificationPermissionResult(result: Boolean) {
        notificationRequestInFlight = false
        val wantedReminders = enableRemindersOnGrant
        enableRemindersOnGrant = false
        // An empty "cancelled" result (a duplicate request) can arrive while the
        // user allows the real one, so trust the actual permission state.
        if (result || hasNotificationPermission()) {
            clearNotificationDismissals()
            if (wantedReminders) viewModel.setRemindersEnabled(true)
        } else {
            // Rationale before -> after the request: false -> true is the first real
            // denial, true -> false the second, permanent one (the system stops
            // showing the dialog and the rationale goes false). true -> true is a
            // dismissal (Back, tap outside). false -> false is a dismissal, or no
            // dialog at all after a permanent denial we never saw.
            val rationaleNow = notificationRationale()
            val permanentDenial = rationaleBeforeRequest && !rationaleNow
            val realDenial = permanentDenial || (!rationaleBeforeRequest && rationaleNow)
            val dismissals = if (!rationaleBeforeRequest && !rationaleNow) {
                permissionPrefs.getInt(KEY_NOTIF_DISMISSALS, 0) + 1
            } else {
                0
            }
            permissionPrefs.edit {
                // Only the permanent denial needs the flag: while the rationale is
                // set, it says by itself that the dialog can still appear.
                if (permanentDenial) putBoolean(KEY_NOTIF_DENIED, true)
                putInt(KEY_NOTIF_DISMISSALS, dismissals)
            }
            // Never leave the switch claiming reminders work while every one is dropped.
            viewModel.setRemindersEnabled(false)
            if (realDenial) {
                messages.trySend("🔕 Reminders are off: notifications aren't allowed. Fix it anytime in Settings.")
            }
        }
        refreshPermissionState()
    }

    private fun handleRemindersToggle(enabled: Boolean) {
        if (enabled && notificationsUnavailable()) {
            // Don't persist "on" yet: reminders turn on once notifications are allowed.
            fixNotifications()
            return
        }
        viewModel.setRemindersEnabled(enabled)
    }

    /** Shows the permission dialog while it can still appear, else the app's notification settings. */
    private fun fixNotifications() {
        if (notificationRequestInFlight) {
            // The dialog is already on its way; only record that reminders are wanted.
            enableRemindersOnGrant = true
            return
        }
        if (canRequestNotificationPermission()) {
            enableRemindersOnGrant = true
            launchNotificationPermission()
        } else {
            enableRemindersOnReturn = openNotificationSettings()
        }
    }

    private fun openNotificationSettings(): Boolean {
        val appNotifications = Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName)
        return tryStartActivity(appNotifications) || tryStartActivity(appDetailsIntent())
    }

    /* ------------------------------------------------------- exact alarms */

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val request = Intent(SystemSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
        if (!tryStartActivity(request)) tryStartActivity(appDetailsIntent())
    }

    /* ------------------------------------------------------------ helpers */

    private fun appDetailsIntent(): Intent =
        Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    /** Some OEM builds lack a settings screen; never crash over it. */
    private fun tryStartActivity(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (e: RuntimeException) {
        // ActivityNotFoundException or SecurityException.
        Log.w(TAG, "Couldn't open ${intent.action}", e)
        false
    }

    private companion object {
        const val TAG = "MainActivity"
        const val PREFS_NAME = "main_activity"
        const val KEY_NOTIF_PROMPTED = "notif_prompted"
        const val KEY_NOTIF_DENIED = "notif_denied"
        const val KEY_NOTIF_DISMISSALS = "notif_dismissals"
        const val STATE_ENABLE_ON_GRANT = "enable_reminders_on_grant"
        const val STATE_ENABLE_ON_RETURN = "enable_reminders_on_return"
        const val STATE_REQUEST_IN_FLIGHT = "notification_request_in_flight"
        const val STATE_RATIONALE_BEFORE_REQUEST = "rationale_before_request"

        /** Not-granted results that left the rationale false, in a row, before we stop asking. */
        const val DISMISSALS_BEFORE_SETTINGS = 2
    }
}
