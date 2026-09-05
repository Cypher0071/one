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
import android.net.Uri
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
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

    var currentTimeout by remember {
        mutableIntStateOf(ScreenTimeoutHelper.getCurrentTimeout(context))
    }

    // Settings-backed grants (battery optimization, exact alarms, write settings) have no
    // activity-result callback. Re-query everything on return so the cards
    // flip to Granted immediately (fixes stale Zero-Lag status).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val mainHandler = Handler(Looper.getMainLooper())
        val timeoutObserver = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                currentTimeout = ScreenTimeoutHelper.getCurrentTimeout(context)
                hasWriteSettingsPermission = ScreenTimeoutHelper.hasWriteSettingsPermission(context)
            }
        }
        val timeoutUri = Settings.System.getUriFor(Settings.System.SCREEN_OFF_TIMEOUT)
        if (timeoutUri != null) {
            try {
                context.contentResolver.registerContentObserver(timeoutUri, false, timeoutObserver)
            } catch (_: Exception) {
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasCalendarPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_CALENDAR
                ) == PackageManager.PERMISSION_GRANTED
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
                currentTimeout = ScreenTimeoutHelper.getCurrentTimeout(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            try {
                context.contentResolver.unregisterContentObserver(timeoutObserver)
            } catch (_: Exception) {
            }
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
        // Agenda can now be read: push it to the widget immediately.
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
                text = "Personal Super-App & Niagara Glance Widget",
                fontSize = 15.sp,
                fontFamily = WorkSans,
                color = Color(0xFF9E9E9E),
                modifier = Modifier.padding(top = 4.dp, bottom = 28.dp)
            )

            // Screen Timeout Quick Settings Tile Card
            ScreenTimeoutCard(
                hasPermission = hasWriteSettingsPermission,
                currentTimeout = currentTimeout,
                onGrantPermission = {
                    val opened = ScreenTimeoutHelper.openWriteSettings(context)
                    if (!opened) {
                        Toast.makeText(context, "Unable to open system settings", Toast.LENGTH_SHORT).show()
                    }
                },
                onSelectTimeout = { timeoutMs ->
                    if (!hasWriteSettingsPermission) {
                        Toast.makeText(context, "Grant 'Modify system settings' permission first", Toast.LENGTH_SHORT).show()
                        ScreenTimeoutHelper.openWriteSettings(context)
                    } else {
                        val success = ScreenTimeoutHelper.setTimeout(context, timeoutMs)
                        if (success) {
                            currentTimeout = timeoutMs
                            val verbose = ScreenTimeoutHelper.formatTimeoutVerbose(timeoutMs)
                            Toast.makeText(context, "Screen timeout set to $verbose", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Failed to update timeout", Toast.LENGTH_SHORT).show()
                        }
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

@Composable
fun ScreenTimeoutCard(
    hasPermission: Boolean,
    currentTimeout: Int,
    onGrantPermission: () -> Unit,
    onSelectTimeout: (Int) -> Unit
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
                    text = stringResource(R.string.screen_timeout_card_title),
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = WorkSans,
                    color = Color.White,
                    fontSize = 17.sp,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                )
                Text(
                    text = stringResource(if (hasPermission) R.string.status_granted else R.string.status_not_granted),
                    fontSize = 13.sp,
                    color = if (hasPermission) Color(0xFF4CAF50) else Color(0xFFFF9800),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(R.string.screen_timeout_card_desc),
                fontSize = 13.sp,
                color = Color(0xFF9E9E9E),
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.screen_timeout_current_label),
                    fontSize = 14.sp,
                    color = Color(0xFFCCCCCC),
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = ScreenTimeoutHelper.formatTimeoutVerbose(currentTimeout),
                    fontSize = 14.sp,
                    color = if (ScreenTimeoutHelper.isExtendedTimeout(currentTimeout)) Color(0xFF81C784) else Color.White,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.screen_timeout_presets_title),
                fontSize = 12.sp,
                color = Color(0xFF888888),
                fontWeight = FontWeight.Medium
            )

            Spacer(modifier = Modifier.height(8.dp))

            val presets = ScreenTimeoutHelper.PRESET_TIMEOUTS
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                presets.forEach { preset ->
                    val isSelected = (preset == currentTimeout)
                    Button(
                        onClick = { onSelectTimeout(preset) },
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSelected) Color(0xFF4CAF50) else Color(0xFF2C2C2C),
                            contentColor = if (isSelected) Color.Black else Color.White
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = ScreenTimeoutHelper.formatTimeout(preset),
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }

            if (!hasPermission) {
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onGrantPermission,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.btn_grant_modify_settings),
                        color = Color.Black,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.screen_timeout_qs_instructions),
                fontSize = 12.sp,
                color = Color(0xFFAAAAAA),
                lineHeight = 18.sp
            )
        }
    }
}
