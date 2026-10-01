package com.rudra.one

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import kotlinx.coroutines.delay
import com.rudra.one.service.ScreenTimeoutTileService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rudra.one.timeout.ScreenTimeoutHelper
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
        NiagaraGlanceService.startIfWidgetsExist(this)
        NiagaraGlanceWidgetReceiver.updateAllWidgets(this)
        setContent {
            OneAppScreen()
        }
    }

    override fun onResume() {
        super.onResume()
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            } else {
                true
            }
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

    var hasWriteSettingsPermission by remember {
        mutableStateOf(ScreenTimeoutHelper.hasWriteSettingsPermission(context))
    }

    var isTimeoutActive by remember { mutableStateOf(false) }
    var currentTimeoutMs by remember { mutableStateOf(ScreenTimeoutHelper.TIMEOUT_30S) }
    var remainingMs by remember { mutableStateOf(0L) }

    fun refreshTimeoutState() {
        hasWriteSettingsPermission = ScreenTimeoutHelper.hasWriteSettingsPermission(context)
        isTimeoutActive = ScreenTimeoutHelper.isTileActive(context)
        currentTimeoutMs = ScreenTimeoutHelper.getCurrentTimeout(context)
        remainingMs = ScreenTimeoutHelper.getRemainingTimeMs(context)
    }

    // Initial sync (runs once per composition entry). Poll loop skips recompose when
    // visible state is unchanged: only refresh when the active flag or the
    // remaining minute-bucket changed, so idle UI does not recompose every 5s.
    LaunchedEffect(Unit) {
        refreshTimeoutState()
        while (true) {
            delay(5_000)
            val nowActive = ScreenTimeoutHelper.isTileActive(context)
            val nowBucket = ScreenTimeoutHelper.getRemainingTimeMs(context) / 60_000L
            val prevBucket = remainingMs / 60_000L
            if (nowActive != isTimeoutActive || nowBucket != prevBucket) {
                refreshTimeoutState()
            }
            // Else idle and unchanged: skip recompose entirely.
        }
    }

    // Settings-backed grants (battery optimization, exact alarms, write settings) have no
    // activity-result callback. Re-query everything on return so the cards
    // flip to Granted immediately (fixes stale Zero-Lag status).
    val lifecycleOwner = LocalLifecycleOwner.current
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
                hasLocationPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    isBatteryOptimizedIgnored =
                        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                }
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
                hasWriteSettingsPermission = ScreenTimeoutHelper.hasWriteSettingsPermission(context)
                refreshTimeoutState()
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
        // Agenda can now be read: re-register the ContentObserver (skipped while
        // denied) and pull the event immediately, bypassing the empty-cache TTL.
        NiagaraGlanceService.startIfWidgetsExist(context)
        NiagaraGlanceWidgetReceiver.refreshCalendar(context)
        NiagaraGlanceWidgetReceiver.updateAllWidgets(context)
    }

    val locationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasLocationPermission = isGranted
        // Location unlocks local weather: push it to the widget immediately.
        NiagaraGlanceWidgetReceiver.updateAllWidgets(context)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF121212)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.Top,
            horizontalAlignment = Alignment.Start
        ) {
            Spacer(modifier = Modifier.height(32.dp))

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

            // Screen Timeout control: the actual toggle (previously the feature was only
            // reachable via a manually-added QS tile, so it looked dead out-of-box).
            @Suppress("DEPRECATION")
            ScreenTimeoutControlCard(
                isActive = isTimeoutActive,
                currentTimeoutMs = currentTimeoutMs,
                remainingMs = remainingMs,
                hasPermission = hasWriteSettingsPermission,
                onToggleClick = {
                    if (ScreenTimeoutHelper.isTileActive(context)) {
                        val restored = ScreenTimeoutHelper.deactivate(context)
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.screen_timeout_set_toast,
                                ScreenTimeoutHelper.formatTimeoutVerbose(restored)
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        if (!ScreenTimeoutHelper.hasWriteSettingsPermission(context)) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.permission_write_settings_toast),
                                Toast.LENGTH_LONG
                            ).show()
                            ScreenTimeoutHelper.openWriteSettings(context)
                        } else {
                            val applied = ScreenTimeoutHelper.activate(context, manageService = true)
                            if (applied == null) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.screen_timeout_failed_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    context.getString(
                                        R.string.screen_timeout_set_toast,
                                        ScreenTimeoutHelper.formatTimeoutVerbose(ScreenTimeoutHelper.TIMEOUT_30M)
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                    refreshTimeoutState()
                },
                onAddTileClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        try {
                            val sbm = context.getSystemService(StatusBarManager::class.java)
                            if (sbm == null) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.screen_timeout_tile_manual),
                                    Toast.LENGTH_LONG
                                ).show()
                            } else {
                                sbm.requestAddTileService(
                                    ComponentName(context, ScreenTimeoutTileService::class.java),
                                    context.getString(R.string.tile_screen_timeout_label),
                                    Icon.createWithResource(
                                        context,
                                        R.drawable.ic_screen_timeout
                                    ),
                                    ContextCompat.getMainExecutor(context)
                                ) { result ->
                                    val msg = when (result) {
                                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                                            context.getString(R.string.screen_timeout_tile_added)
                                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                                            context.getString(R.string.screen_timeout_tile_exists)
                                        else ->
                                            context.getString(R.string.screen_timeout_tile_denied)
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        } catch (_: Exception) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.screen_timeout_tile_manual),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    } else {
                        Toast.makeText(
                            context,
                            context.getString(R.string.screen_timeout_tile_manual),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            )

            Spacer(modifier = Modifier.height(16.dp))

            // TODO(i18n): extract hardcoded PermissionCard titles/descriptions to
            // strings.xml. Kept inline for now to avoid breaking UI.
            // Screen Timeout Quick Settings Tile Permission Card
            PermissionCard(
                title = "Screen Timeout Quick Tile",
                description = "Optional. Lets Auto screen off match the 30-minute keep-awake session. The tile works without it.",
                isGranted = hasWriteSettingsPermission,
                onGrantClick = {
                    val opened = ScreenTimeoutHelper.openWriteSettings(context)
                    if (!opened) {
                        Toast.makeText(context, "Unable to open system settings", Toast.LENGTH_SHORT).show()
                    }
                }
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Zero-Lag Background Execution Card
            PermissionCard(
                title = "Zero-Lag Clock & Sync",
                description = "ColorOS throttles background apps. Allow unrestricted background activity so your clock ticks at 00s with zero delay.",
                isGranted = isBatteryOptimizedIgnored,
                onGrantClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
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
        }
    }
}

@Composable
fun ScreenTimeoutControlCard(
    isActive: Boolean,
    currentTimeoutMs: Int,
    remainingMs: Long,
    hasPermission: Boolean,
    onToggleClick: () -> Unit,
    onAddTileClick: () -> Unit
) {
    val context = LocalContext.current
    val statusText = if (isActive) {
        val mins = ((remainingMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
        context.getString(R.string.screen_timeout_status_active, "$mins min")
    } else {
        context.getString(
            R.string.screen_timeout_status_inactive,
            ScreenTimeoutHelper.formatTimeoutVerbose(currentTimeoutMs)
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
                    text = context.getString(R.string.screen_timeout_control_title),
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = WorkSans,
                    color = Color.White,
                    fontSize = 17.sp,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                )
                Text(
                    text = if (isActive) "Active" else "Off",
                    fontSize = 13.sp,
                    color = if (isActive) Color(0xFF4CAF50) else Color(0xFFFF9800),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = statusText,
                fontSize = 13.sp,
                color = Color.White
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = context.getString(R.string.screen_timeout_control_desc),
                fontSize = 13.sp,
                color = Color(0xFF9E9E9E)
            )

            Spacer(modifier = Modifier.height(14.dp))

            Button(
                onClick = onToggleClick,
                colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isActive) {
                        context.getString(R.string.screen_timeout_btn_stop)
                    } else {
                        context.getString(R.string.screen_timeout_btn_start)
                    },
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
                    text = context.getString(R.string.screen_timeout_btn_add_tile),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false
                )
            }

            if (!hasPermission) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = context.getString(R.string.screen_timeout_need_permission),
                    fontSize = 12.sp,
                    color = Color(0xFFFF9800)
                )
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

