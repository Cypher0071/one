package com.rudra.one

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rudra.one.service.ScreenTimeoutTileService
import com.rudra.one.timeout.KeepAwake
import com.rudra.one.timeout.TimeoutToggleActivity
import com.rudra.one.ui.GuideAndAppCard
import com.rudra.one.ui.KeepAwakeHeroCard
import com.rudra.one.ui.OneHeader
import com.rudra.one.ui.OneTokens
import com.rudra.one.ui.PermissionsSectionCard
import com.rudra.one.ui.SetupPermissionItem
import com.rudra.one.ui.UpdateBannerCard
import com.rudra.one.update.AppUpdateChecker
import com.rudra.one.update.UpdateCheckResult
import com.rudra.one.widget.NiagaraGlanceService
import com.rudra.one.widget.NiagaraGlanceWidgetReceiver
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        NiagaraGlanceService.startIfWidgetsExist(this)
        NiagaraGlanceWidgetReceiver.updateAllWidgets(this)
        setContent {
            OneAppScreen()
        }
    }

    override fun onResume() {
        super.onResume()
        // Foreground: the best moment to retry an owed restore or re-attach the service.
        KeepAwake.reconcile(this)
        NiagaraGlanceService.startIfWidgetsExist(this)
        // Re-register the calendar observer (it is skipped while permission is
        // denied) and pull the latest event: returning from the Calendar app
        // after adding "Play" must show it immediately, not after the 5-min poll.
        NiagaraGlanceWidgetReceiver.refreshCalendar(this)
        NiagaraGlanceWidgetReceiver.pushFast(this, force = true)
    }
}

@Composable
fun OneAppScreen() {
    val context = LocalContext.current
    var hasCalendarPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CALENDAR
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var isBatteryOptimizedIgnored by remember {
        mutableStateOf(
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true
        )
    }

    var hasNotificationPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    var canScheduleExactAlarms by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val am = context.getSystemService(android.app.AlarmManager::class.java)
                am?.canScheduleExactAlarms() == true
            } else {
                true
            }
        )
    }

    var keepAwake by remember { mutableStateOf(KeepAwakeUiState.read(context)) }
    val currentVersion = remember { AppUpdateChecker.currentVersionName(context) }
    var availableUpdate by remember { mutableStateOf(AppUpdateChecker.cachedAvailableUpdate(context)) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var guideExpanded by remember { mutableStateOf(false) }
    var setupSectionTopPx by remember { mutableIntStateOf(0) }
    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    fun refreshTimeoutState() {
        keepAwake = KeepAwakeUiState.read(context)
    }

    fun checkForUpdatesManually() {
        if (isCheckingUpdate) return
        isCheckingUpdate = true
        updateStatusText = null
        coroutineScope.launch {
            try {
                when (val result = AppUpdateChecker.checkForUpdate(context, force = true)) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        availableUpdate = result.release
                        updateStatusText = context.getString(
                            R.string.update_status_available,
                            result.release.versionName
                        )
                        Toast.makeText(
                            context,
                            context.getString(R.string.update_toast_available, result.release.versionName),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    UpdateCheckResult.UpToDate -> {
                        availableUpdate = null
                        updateStatusText = context.getString(R.string.update_status_up_to_date)
                    }
                    UpdateCheckResult.Skipped -> Unit
                    is UpdateCheckResult.NoRelease -> {
                        updateStatusText = result.message
                    }
                    is UpdateCheckResult.Error -> {
                        updateStatusText = result.message
                    }
                }
            } finally {
                isCheckingUpdate = false
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current

    // Silent background check on launch; respects AppUpdateChecker's cooldown.
    LaunchedEffect(Unit) {
        when (AppUpdateChecker.checkForUpdate(context, force = false)) {
            is UpdateCheckResult.UpdateAvailable -> {
                availableUpdate = AppUpdateChecker.cachedAvailableUpdate(context)
            }
            UpdateCheckResult.UpToDate -> availableUpdate = null
            UpdateCheckResult.Skipped,
            is UpdateCheckResult.NoRelease,
            is UpdateCheckResult.Error -> Unit
        }
    }

    // Cheap poll so the card flips when the tile/notification/expiry changes the session.
    // Runs only while STARTED so backgrounded Activities stop polling.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(5_000)
                val now = KeepAwakeUiState.read(context)
                if (now != keepAwake) keepAwake = now
            }
        }
    }

    // Settings-backed grants (battery optimization, exact alarms, write settings) have no
    // activity-result callback. Re-query everything on return so the rows flip immediately.
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val calendarGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_CALENDAR
                ) == PackageManager.PERMISSION_GRANTED
                // Calendar granted via Settings (no activity-result callback):
                // re-register observer + pull event immediately.
                if (calendarGranted && !hasCalendarPermission) {
                    NiagaraGlanceService.startIfWidgetsExist(context)
                    NiagaraGlanceWidgetReceiver.refreshCalendar(context)
                }
                hasCalendarPermission = calendarGranted
                val locationGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                // Granted via Settings: fetch now instead of waiting out the failure back-off.
                if (locationGranted && !hasLocationPermission) {
                    NiagaraGlanceWidgetReceiver.refreshWeatherNow(context)
                }
                hasLocationPermission = locationGranted
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                isBatteryOptimizedIgnored =
                    pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
                canScheduleExactAlarms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val am = context.getSystemService(android.app.AlarmManager::class.java)
                    am?.canScheduleExactAlarms() == true
                } else {
                    true
                }
                refreshTimeoutState()
                val previousUpdate = availableUpdate
                val cachedUpdate = AppUpdateChecker.cachedAvailableUpdate(context)
                availableUpdate = cachedUpdate
                if (previousUpdate != null && cachedUpdate == null) {
                    val staleAvailableStatus = context.getString(
                        R.string.update_status_available,
                        previousUpdate.versionName
                    )
                    if (updateStatusText == staleAvailableStatus) {
                        updateStatusText = null
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasNotificationPermission = isGranted
        NiagaraGlanceService.startIfWidgetsExist(context)
    }

    val calendarLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasCalendarPermission = isGranted
        if (isGranted) {
            // Agenda can now be read: re-register the ContentObserver (skipped while
            // denied) and pull the event immediately, bypassing the empty-cache TTL.
            NiagaraGlanceService.startIfWidgetsExist(context)
            NiagaraGlanceWidgetReceiver.refreshCalendar(context)
            NiagaraGlanceWidgetReceiver.updateAllWidgets(context)
        }
    }

    val locationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasLocationPermission = isGranted
        if (isGranted) {
            // Location unlocks local weather: fetch now, bypassing the failure back-off
            // left by the earlier no-location attempt.
            NiagaraGlanceWidgetReceiver.refreshWeatherNow(context)
        }
    }

    val setupItems = buildList {
        add(
            SetupPermissionItem(
                iconRes = R.drawable.ic_ui_battery,
                title = stringResource(R.string.perm_background_title),
                missingHint = stringResource(R.string.perm_background_hint),
                isGranted = isBatteryOptimizedIgnored,
                onGrantClick = {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = "package:${context.packageName}".toUri()
                    }
                    try {
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        try {
                            context.startActivity(fallback)
                        } catch (_: Exception) {
                        }
                    }
                }
            )
        )
        add(
            SetupPermissionItem(
                iconRes = R.drawable.ic_ui_calendar,
                title = stringResource(R.string.perm_calendar_title),
                missingHint = stringResource(R.string.perm_calendar_hint),
                isGranted = hasCalendarPermission,
                onGrantClick = { calendarLauncher.launch(Manifest.permission.READ_CALENDAR) }
            )
        )
        add(
            SetupPermissionItem(
                iconRes = R.drawable.ic_ui_location,
                title = stringResource(R.string.perm_location_title),
                missingHint = stringResource(R.string.perm_location_hint),
                isGranted = hasLocationPermission,
                onGrantClick = { locationLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }
            )
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(
                SetupPermissionItem(
                    iconRes = R.drawable.ic_ui_bell,
                    title = stringResource(R.string.perm_notifications_title),
                    missingHint = stringResource(R.string.perm_notifications_hint),
                    isGranted = hasNotificationPermission,
                    onGrantClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                )
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(
                SetupPermissionItem(
                    iconRes = R.drawable.ic_ui_alarm,
                    title = stringResource(R.string.perm_exact_alarms_title),
                    missingHint = stringResource(R.string.perm_exact_alarms_hint),
                    isGranted = canScheduleExactAlarms,
                    onGrantClick = {
                        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                            data = "package:${context.packageName}".toUri()
                        }
                        try {
                            context.startActivity(intent)
                        } catch (_: Exception) {
                        }
                    }
                )
            )
        }
    }

    val missingCount = setupItems.count { !it.isGranted }
    var setupExpanded by remember { mutableStateOf(missingCount > 0) }
    LaunchedEffect(missingCount > 0) {
        if (missingCount > 0) {
            setupExpanded = true
        }
    }

    val highlightUpdateStatus = availableUpdate?.let { release ->
        updateStatusText == context.getString(R.string.update_status_available, release.versionName)
    } == true

    MaterialTheme(colorScheme = OneTokens.ColorScheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = OneTokens.Bg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.Top,
                horizontalAlignment = Alignment.Start
            ) {
                OneHeader(
                    missingCount = missingCount,
                    onStatusClick = {
                        if (missingCount > 0) {
                            setupExpanded = true
                            coroutineScope.launch {
                                scrollState.animateScrollTo(
                                    value = setupSectionTopPx,
                                    animationSpec = tween(
                                        durationMillis = OneTokens.MotionDurationMs,
                                        easing = OneTokens.EaseOut
                                    )
                                )
                            }
                        } else {
                            setupExpanded = !setupExpanded
                        }
                    }
                )

                availableUpdate?.let { release ->
                    UpdateBannerCard(
                        release = release,
                        currentVersion = currentVersion,
                        onDownloadClick = {
                            if (!AppUpdateChecker.openUpdateDownload(context, release)) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.update_open_failed_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onLaterClick = {
                            AppUpdateChecker.dismissUpdate(context, release.versionName)
                            availableUpdate = null
                            updateStatusText = null
                        }
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                }

                KeepAwakeHeroCard(
                    state = keepAwake,
                    showExactAlarmHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !keepAwake.canScheduleExactAlarms,
                    onToggleClick = {
                        // MainActivity is resumed here, so the FGS start and Settings write are allowed.
                        Toast.makeText(context, TimeoutToggleActivity.toggle(context), Toast.LENGTH_LONG).show()
                        refreshTimeoutState()
                    },
                    onRestoreClick = {
                        KeepAwake.reconcile(context)
                        refreshTimeoutState()
                        if (keepAwake.restorePendingMs != null && !keepAwake.canWriteSettings) {
                            KeepAwake.openWriteSettings(context)
                        }
                    },
                    onResetTimeoutClick = {
                        val ok = KeepAwake.resetTimeoutToDefault(context)
                        Toast.makeText(
                            context,
                            context.getString(if (ok) R.string.keep_awake_reset_ok else R.string.keep_awake_reset_failed),
                            Toast.LENGTH_LONG
                        ).show()
                        refreshTimeoutState()
                    },
                    onOverlayClick = { KeepAwake.openOverlaySettings(context) },
                    onWriteSettingsClick = { KeepAwake.openWriteSettings(context) },
                    onAddTileClick = { requestAddTile(context) }
                )

                Spacer(modifier = Modifier.height(16.dp))

                PermissionsSectionCard(
                    items = setupItems,
                    expanded = setupExpanded,
                    onToggleExpanded = { setupExpanded = !setupExpanded },
                    modifier = Modifier.onGloballyPositioned { coordinates ->
                        setupSectionTopPx = coordinates.positionInParent().y.toInt()
                    }
                )

                Spacer(modifier = Modifier.height(12.dp))

                GuideAndAppCard(
                    guideExpanded = guideExpanded,
                    onToggleGuide = { guideExpanded = !guideExpanded },
                    currentVersion = currentVersion,
                    isCheckingUpdate = isCheckingUpdate,
                    updateStatusText = updateStatusText,
                    highlightUpdateStatus = highlightUpdateStatus,
                    onCheckUpdateClick = ::checkForUpdatesManually
                )

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

/** Snapshot of everything the keep-awake card shows; data class so polling can diff it. */
data class KeepAwakeUiState(
    val active: Boolean,
    val serviceRunning: Boolean,
    val endTime: String,
    val systemTimeoutMs: Int?,
    val restorePendingMs: Int?,
    val canDrawOverlays: Boolean,
    val canWriteSettings: Boolean,
    val canScheduleExactAlarms: Boolean,
) {
    companion object {
        fun read(context: Context): KeepAwakeUiState {
            val active = KeepAwake.isActive(context)
            val engine = KeepAwake.engine(context)
            val exactAlarms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val am = context.getSystemService(android.app.AlarmManager::class.java)
                am?.canScheduleExactAlarms() == true
            } else {
                true
            }
            return KeepAwakeUiState(
                active = active,
                serviceRunning = KeepAwake.isServiceRunning(),
                endTime = if (active) KeepAwake.formatEndTime(context) else "",
                systemTimeoutMs = KeepAwake.systemTimeout(context),
                restorePendingMs = if (!active && engine.restoreOwed()) engine.originalTimeout() else null,
                canDrawOverlays = KeepAwake.canDrawOverlays(context),
                canWriteSettings = KeepAwake.canWriteSettings(context),
                canScheduleExactAlarms = exactAlarms,
            )
        }
    }
}

private fun requestAddTile(context: Context) {
    fun manual() = Toast.makeText(context, context.getString(R.string.keep_awake_tile_manual), Toast.LENGTH_LONG).show()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return manual()
    try {
        val sbm = context.getSystemService(StatusBarManager::class.java) ?: return manual()
        sbm.requestAddTileService(
            ComponentName(context, ScreenTimeoutTileService::class.java),
            context.getString(R.string.tile_screen_timeout_label),
            Icon.createWithResource(context, R.drawable.ic_screen_timeout),
            ContextCompat.getMainExecutor(context)
        ) { result ->
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                    Toast.makeText(context, context.getString(R.string.keep_awake_tile_added), Toast.LENGTH_SHORT).show()
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    Toast.makeText(context, context.getString(R.string.keep_awake_tile_exists), Toast.LENGTH_SHORT).show()
                else -> manual()
            }
        }
    } catch (_: Exception) {
        manual()
    }
}
