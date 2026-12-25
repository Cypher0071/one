package com.rudra.one

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.app.StatusBarManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.core.content.ContextCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.rudra.one.service.ScreenTimeoutTileService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rudra.one.timeout.KeepAwake
import com.rudra.one.timeout.KeepAwakeEngine
import com.rudra.one.timeout.TimeoutToggleActivity
import com.rudra.one.update.AppUpdateChecker
import com.rudra.one.update.ReleaseInfo
import com.rudra.one.update.UpdateCheckResult
import com.rudra.one.widget.NiagaraGlanceService
import com.rudra.one.widget.NiagaraGlanceWidgetReceiver

// Work Sans renders normally inside the app (custom fonts are only blocked in
// widget RemoteViews, not in-app). Used for the setup UI headers.
private val WorkSans = FontFamily(
    Font(R.font.work_sans_regular, FontWeight.Normal),
    Font(R.font.work_sans_semibold, FontWeight.SemiBold)
)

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
    val coroutineScope = rememberCoroutineScope()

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
    // activity-result callback. Re-query everything on return so the cards
    // flip to Granted immediately (fixes stale Zero-Lag status).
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

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF121212)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.Top,
            horizontalAlignment = Alignment.Start
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "One",
                fontSize = 38.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = WorkSans,
                color = Color.White
            )

            Text(
                text = "Personal Super-App",
                fontSize = 15.sp,
                fontFamily = WorkSans,
                color = Color(0xFF9E9E9E),
                modifier = Modifier.padding(top = 4.dp, bottom = 28.dp)
            )

            availableUpdate?.let { release ->
                UpdateAvailableCard(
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
                Spacer(modifier = Modifier.height(16.dp))
            }

            KeepAwakeCard(
                state = keepAwake,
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

            // Zero-Lag Background Execution Card
            PermissionCard(
                title = "Zero-Lag Clock & Sync",
                description = "ColorOS throttles background apps. Allow unrestricted background activity so your clock ticks at 00s with zero delay.",
                isGranted = isBatteryOptimizedIgnored,
                onGrantClick = {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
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

            Spacer(modifier = Modifier.height(16.dp))

            // Calendar Permission Card
            PermissionCard(
                title = "Calendar Access",
                description = "Required to display your upcoming events & agenda on the widget.",
                isGranted = hasCalendarPermission,
                onGrantClick = {
                    calendarLauncher.launch(Manifest.permission.READ_CALENDAR)
                }
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Location Permission Card
            PermissionCard(
                title = "Location Access",
                description = "Required to fetch local weather conditions & temperature.",
                isGranted = hasLocationPermission,
                onGrantClick = {
                    locationLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Spacer(modifier = Modifier.height(16.dp))
                PermissionCard(
                    title = "Foreground Sync Notification",
                    description = "Required on Android 13+ to maintain real-time background widget updates.",
                    isGranted = hasNotificationPermission,
                    onGrantClick = {
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Spacer(modifier = Modifier.height(16.dp))
                PermissionCard(
                    title = "Alarms & Reminders",
                    description = "Required on Android 12+ for sub-second widget clock synchronization.",
                    isGranted = canScheduleExactAlarms,
                    onGrantClick = {
                        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                        try {
                            context.startActivity(intent)
                        } catch (_: Exception) {
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(28.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "How to Stack in Niagara Launcher:",
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = WorkSans,
                        color = Color.White,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "1. Long press homescreen / widget area in Niagara.\n2. Tap 'Add Custom Widget' and select 'Niagara Glance'.\n3. Long press the widget to create or add to a Widget Stack!\n4. Enjoy your swipeable stacks with native Niagara aesthetics.",
                        fontSize = 14.sp,
                        color = Color(0xFFCCCCCC),
                        lineHeight = 22.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            AppUpdateFooterCard(
                currentVersion = currentVersion,
                isChecking = isCheckingUpdate,
                statusText = updateStatusText,
                onCheckClick = ::checkForUpdatesManually
            )
        }
    }
}

@Composable
private fun UpdateAvailableCard(
    release: ReleaseInfo,
    currentVersion: String,
    onDownloadClick: () -> Unit,
    onLaterClick: () -> Unit
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = context.getString(R.string.update_card_title),
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = WorkSans,
                    color = Color.White,
                    fontSize = 17.sp,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                )
                Text(
                    text = context.getString(R.string.update_version_badge, release.versionName),
                    fontSize = 13.sp,
                    color = Color(0xFF4CAF50),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = context.getString(
                    if (release.isDirectApk) R.string.update_card_desc_apk else R.string.update_card_desc_page,
                    currentVersion
                ),
                fontSize = 13.sp,
                color = Color(0xFF9E9E9E)
            )

            if (release.releaseNotes.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = release.releaseNotes,
                    fontSize = 13.sp,
                    color = Color(0xFFCCCCCC),
                    lineHeight = 19.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onDownloadClick,
                colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = context.getString(
                        if (release.isDirectApk) R.string.update_btn_download else R.string.update_btn_view_release
                    ),
                    color = Color.Black,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onLaterClick,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = context.getString(R.string.update_btn_later),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun AppUpdateFooterCard(
    currentVersion: String,
    isChecking: Boolean,
    statusText: String?,
    onCheckClick: () -> Unit
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
            ) {
                Text(
                    text = context.getString(R.string.update_footer_version, currentVersion),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = WorkSans,
                    color = Color.White
                )
                if (!statusText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = statusText,
                        fontSize = 12.sp,
                        color = Color(0xFF9E9E9E)
                    )
                }
            }
            OutlinedButton(
                onClick = onCheckClick,
                enabled = !isChecking,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = context.getString(
                        if (isChecking) R.string.update_btn_checking else R.string.update_btn_check
                    ),
                    color = if (isChecking) Color(0xFF9E9E9E) else Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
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

@Composable
fun KeepAwakeCard(
    state: KeepAwakeUiState,
    onToggleClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onResetTimeoutClick: () -> Unit,
    onOverlayClick: () -> Unit,
    onWriteSettingsClick: () -> Unit,
    onAddTileClick: () -> Unit
) {
    val context = LocalContext.current
    val statusText = if (state.active) {
        context.getString(R.string.keep_awake_status_active, state.endTime)
    } else {
        context.getString(
            R.string.keep_awake_status_inactive,
            state.systemTimeoutMs?.let { KeepAwake.formatTimeoutVerbose(it) } ?: "unknown"
        )
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = context.getString(R.string.keep_awake_card_title),
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = WorkSans,
                    color = Color.White,
                    fontSize = 17.sp,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                )
                Text(
                    text = if (state.active) "Active" else "Off",
                    fontSize = 13.sp,
                    color = if (state.active) Color(0xFF4CAF50) else Color(0xFF9E9E9E),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(text = statusText, fontSize = 13.sp, color = Color.White)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = context.getString(R.string.keep_awake_card_desc),
                fontSize = 13.sp,
                color = Color(0xFF9E9E9E)
            )

            state.restorePendingMs?.let { original ->
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = context.getString(R.string.keep_awake_restore_pending, KeepAwake.formatTimeoutVerbose(original)),
                    fontSize = 12.sp,
                    color = Color(0xFFFF9800)
                )
                OutlinedButton(
                    onClick = onRestoreClick,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    Text(text = context.getString(R.string.keep_awake_btn_restore), color = Color.White)
                }
            }

            if (state.active && !state.serviceRunning) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = context.getString(R.string.keep_awake_service_missing),
                    fontSize = 12.sp,
                    color = Color(0xFFFF9800)
                )
            } else if (
                !state.active &&
                state.restorePendingMs == null &&
                state.systemTimeoutMs == KeepAwakeEngine.DEFAULT_TARGET_TIMEOUT_MS
            ) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = context.getString(R.string.keep_awake_stuck_30m),
                    fontSize = 12.sp,
                    color = Color(0xFFFF9800)
                )
                if (state.canWriteSettings) {
                    OutlinedButton(
                        onClick = onResetTimeoutClick,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.padding(top = 6.dp)
                    ) {
                        Text(text = context.getString(R.string.keep_awake_btn_reset_30s), color = Color.White)
                    }
                }
            }

            if (!state.canDrawOverlays) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = context.getString(R.string.keep_awake_overlay_hint),
                    fontSize = 12.sp,
                    color = Color(0xFFCCCCCC)
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !state.canScheduleExactAlarms) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = context.getString(R.string.keep_awake_exact_alarm_hint),
                    fontSize = 12.sp,
                    color = Color(0xFF9E9E9E)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onToggleClick,
                colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = context.getString(if (state.active) R.string.keep_awake_btn_stop else R.string.keep_awake_btn_start),
                    color = Color.Black,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onAddTileClick,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = context.getString(R.string.keep_awake_btn_add_tile),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }

            KeepAwakePermissionRow(
                title = context.getString(R.string.keep_awake_overlay_title),
                description = context.getString(R.string.keep_awake_overlay_desc),
                granted = state.canDrawOverlays,
                onGrant = onOverlayClick
            )
            KeepAwakePermissionRow(
                title = context.getString(R.string.keep_awake_write_title),
                description = context.getString(R.string.keep_awake_write_desc),
                granted = state.canWriteSettings,
                onGrant = onWriteSettingsClick
            )
        }
    }
}

@Composable
private fun KeepAwakePermissionRow(
    title: String,
    description: String,
    granted: Boolean,
    onGrant: () -> Unit
) {
    Spacer(modifier = Modifier.height(16.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Medium)
            Text(text = description, fontSize = 12.sp, color = Color(0xFF9E9E9E))
        }
        if (granted) {
            Text(text = "Granted", fontSize = 13.sp, color = Color(0xFF4CAF50), fontWeight = FontWeight.Medium)
        } else {
            OutlinedButton(onClick = onGrant, shape = RoundedCornerShape(8.dp)) {
                Text(text = "Allow", color = Color.White)
            }
        }
    }
}

@Composable
fun PermissionCard(
    title: String,
    description: String,
    isGranted: Boolean,
    onGrantClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = WorkSans,
                    color = Color.White,
                    fontSize = 17.sp,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                )
                Text(
                    text = if (isGranted) "Granted" else "Not Granted",
                    fontSize = 13.sp,
                    color = if (isGranted) Color(0xFF4CAF50) else Color(0xFFFF9800),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = description,
                fontSize = 13.sp,
                color = Color(0xFF9E9E9E)
            )

            if (!isGranted) {
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = onGrantClick,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "Grant Permission",
                        color = Color.Black,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

