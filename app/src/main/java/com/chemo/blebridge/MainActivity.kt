package com.chemo.blebridge

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            BleBridgeScreen()
        }
    }
}

@Composable
fun BleBridgeScreen() {
    val context = LocalContext.current
    val bgBlack = Color(0xFF000000)
    val neonGreen = Color(0xFF00FF41)

    val powerManager = remember {
        context.getSystemService(PowerManager::class.java)
    }

    var running by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("IDLE // ws://127.0.0.1:8765") }
    var batteryUnrestricted by remember {
        mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true)
    }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    fun hasAllPermissions(): Boolean = requiredPermissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun startBridge() {
        val intent = Intent(context, BleBridgeService::class.java)
        ContextCompat.startForegroundService(context, intent)
        running = true
        statusText = "ACTIVE // LISTENING ON 127.0.0.1:8765"
    }

    fun stopBridge() {
        context.stopService(Intent(context, BleBridgeService::class.java))
        running = false
        statusText = "STOPPED // ws://127.0.0.1:8765"
    }

    fun openBatterySettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        batteryUnrestricted = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it }) {
            statusText = "READY // PERMISSIONS GRANTED"
        } else {
            statusText = "ERR // PERMISSIONS DENIED"
        }
    }

    LaunchedEffect(Unit) {
        if (!hasAllPermissions()) {
            permLauncher.launch(requiredPermissions)
        } else {
            statusText = "READY // PERMISSIONS GRANTED"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBlack)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "BLE_BRIDGE v1.0",
            color = neonGreen,
            fontFamily = FontFamily.Monospace,
            fontSize = 22.sp
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = statusText,
            color = neonGreen,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp
        )
        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = {
                if (running) {
                    stopBridge()
                } else if (hasAllPermissions()) {
                    startBridge()
                } else {
                    permLauncher.launch(requiredPermissions)
                }
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = bgBlack,
                contentColor = neonGreen
            ),
            modifier = Modifier
                .border(1.dp, neonGreen)
                .fillMaxWidth(0.75f)
        ) {
            Text(
                text = if (running) "[ STOP SERVICE ]" else "[ START SERVICE ]",
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = { openBatterySettings() },
            colors = ButtonDefaults.buttonColors(
                containerColor = bgBlack,
                contentColor = neonGreen
            ),
            modifier = Modifier
                .border(1.dp, neonGreen)
                .fillMaxWidth(0.75f)
        ) {
            Text(
                text = if (batteryUnrestricted) "[ BATTERY: UNRESTRICTED ]" else "[ ALLOW UNRESTRICTED BATTERY ]",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp
            )
        }
    }
}
