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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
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
        // Refresh the glance widget on app launch so newly granted
        // calendar/location permissions reflect immediately.
        NiagaraGlanceWidgetReceiver.updateAllWidgets(this)
        setContent {
            OneAppScreen()
        }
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
                    fontSize = 17.sp
                )
                Text(
                    text = if (isGranted) "Granted" else "Not Granted",
                    fontSize = 13.sp,
                    color = if (isGranted) Color(0xFF4CAF50) else Color(0xFFFF9800),
                    fontWeight = FontWeight.Medium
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
