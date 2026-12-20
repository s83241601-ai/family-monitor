package app.familymonitor.companion

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val INTERVALS = listOf(15 to "15 seconds", 30 to "30 seconds", 60 to "1 minute", 120 to "2 minutes", 300 to "5 minutes")
private val RETENTIONS = listOf(7 to "7 days", 14 to "14 days", 30 to "30 days", 90 to "90 days")

@Composable
fun HomeScreen(
    context: Context,
    deviceName: String,
    serverUrl: String,
    sharingEnabled: Boolean,
    intervalSec: Int,
    retentionDays: Int,
    resumeTick: Int,
    location: LocationUiState,
    screen: ScreenUiState,
    reachable: Boolean?,
    pairingRevoked: Boolean,
    onPermissionsChanged: () -> Unit,
    onToggleSharing: (Boolean) -> Unit,
    onIntervalChange: (Int) -> Unit,
    onRetentionChange: (Int) -> Unit,
    onAcceptScreen: (String) -> Unit,
    onDeclineScreen: (String) -> Unit,
    onStopScreen: () -> Unit,
    onDismissScreen: () -> Unit,
    onUnpair: () -> Unit,
) {
    val fine = remember(resumeTick) { hasFineLocation(context) }
    val background = remember(resumeTick) { hasBackgroundLocation(context) }
    val notifications = remember(resumeTick) { hasNotificationPermission(context) }
    val batteryOk = remember(resumeTick) { isIgnoringBatteryOptimizations(context) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onPermissionsChanged() }
    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onPermissionsChanged() }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onPermissionsChanged() }

    var showUnpair by remember { mutableStateOf(false) }
    var intervalMenu by remember { mutableStateOf(false) }
    var retentionMenu by remember { mutableStateOf(false) }

    val intervalLabel = INTERVALS.firstOrNull { it.first == intervalSec }?.second ?: "$intervalSec seconds"
    val retentionLabel = RETENTIONS.firstOrNull { it.first == retentionDays }?.second ?: "$retentionDays days"
    val stale = Logic.isStale(location.timestamp, intervalSec)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Family Companion", style = MaterialTheme.typography.titleLarge)
                Text(deviceName, style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            val badgeText = when {
                pairingRevoked -> "Pairing problem"
                reachable == false -> "Server offline"
                reachable == true -> "Connected"
                else -> "Checking…"
            }
            val badgeColor = when {
                pairingRevoked || reachable == false -> RedSoft to RedInk
                reachable == true -> GreenSoft to GreenInk
                else -> BrandSoft to BrandDark
            }
            Box(Modifier.background(badgeColor.first, RoundedCornerShape(20.dp)).padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(badgeText, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = badgeColor.second)
            }
        }
        Spacer(Modifier.height(16.dp))

        if (pairingRevoked) {
            HomeCard(container = RedSoft) {
                Text("This phone is no longer paired", style = MaterialTheme.typography.titleMedium, color = RedInk)
                Spacer(Modifier.height(4.dp))
                Text("Your administrator revoked this device, or the pairing was removed. Location and screen sharing are stopped. Pair again with a new code from your administrator.", style = MaterialTheme.typography.bodyMedium, color = RedInk)
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { showUnpair = true },
                    colors = ButtonDefaults.buttonColors(containerColor = RedInk),
                ) { Text("Pair again") }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (!fine) {
            HomeCard(container = AmberSoft) {
                Text("Location permission is off", style = MaterialTheme.typography.titleMedium, color = AmberInk)
                Spacer(Modifier.height(4.dp))
                Text("Android has revoked location access, or it was never granted. Location sharing cannot run until you allow it again.", style = MaterialTheme.typography.bodyMedium, color = AmberInk)
                Spacer(Modifier.height(10.dp))
                Button(onClick = { permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) {
                    Text("Allow location")
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (fine && !background) {
            HomeCard(container = AmberSoft) {
                Text("Background location is off", style = MaterialTheme.typography.titleMedium, color = AmberInk)
                Spacer(Modifier.height(4.dp))
                Text("Android may stop location updates when this app is in the background or after a phone restart. Allow \"all the time\" access to keep sharing reliable.", style = MaterialTheme.typography.bodyMedium, color = AmberInk)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) openAppDetails(context)
                        else backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    },
                ) { Text("Allow all the time") }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (sharingEnabled && !notifications) {
            HomeCard(container = AmberSoft) {
                Text("Notifications are off", style = MaterialTheme.typography.titleMedium, color = AmberInk)
                Spacer(Modifier.height(4.dp))
                Text("Android may hide the ongoing location and screen-sharing notices while sharing runs. Allow notifications to keep them visible.", style = MaterialTheme.typography.bodyMedium, color = AmberInk)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else openAppDetails(context)
                    },
                ) { Text("Allow notifications") }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Screen assistance request / active session card.
        when (screen.phase) {
            ScreenPhase.REQUEST_PENDING -> {
                HomeCard(container = AmberSoft) {
                    Text("Screen assistance request", style = MaterialTheme.typography.titleMedium, color = AmberInk)
                    Spacer(Modifier.height(6.dp))
                    Text(screen.message.ifBlank { "Your family administrator asks to view this screen." }, style = MaterialTheme.typography.bodyMedium, color = AmberInk)
                    Spacer(Modifier.height(6.dp))
                    Text("If you accept, Android will ask you to approve screen capture. Nothing is shared if you decline.", style = MaterialTheme.typography.bodySmall, color = AmberInk)
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { screen.sessionId?.let(onAcceptScreen) },
                            enabled = screen.sessionId != null,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Brand),
                        ) { Text("Accept") }
                        OutlinedButton(
                            onClick = { screen.sessionId?.let(onDeclineScreen) },
                            enabled = screen.sessionId != null,
                            modifier = Modifier.weight(1f),
                        ) { Text("Decline") }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            ScreenPhase.AWAITING_CONSENT -> {
                HomeCard(container = AmberSoft) {
                    Text("Approve screen capture on Android", style = MaterialTheme.typography.titleMedium, color = AmberInk)
                    Spacer(Modifier.height(6.dp))
                    Text(screen.message, style = MaterialTheme.typography.bodyMedium, color = AmberInk)
                    Spacer(Modifier.height(6.dp))
                    Text("Android shows its own dialog now. Sharing starts only after you approve it. The screen-capture indicator stays visible while sharing.", style = MaterialTheme.typography.bodySmall, color = AmberInk)
                }
                Spacer(Modifier.height(12.dp))
            }

            ScreenPhase.ACTIVE -> {
                HomeCard(container = GreenSoft) {
                    Text("Screen sharing is on", style = MaterialTheme.typography.titleMedium, color = GreenInk)
                    Spacer(Modifier.height(6.dp))
                    Text(screen.message, style = MaterialTheme.typography.bodyMedium, color = GreenInk)
                    Spacer(Modifier.height(6.dp))
                    Text("Android shows a screen-capture indicator while this runs. Tap Stop to end it now. If Android ends capture, sharing stops and needs a new approval next time.", style = MaterialTheme.typography.bodySmall, color = GreenInk)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onStopScreen,
                        colors = ButtonDefaults.buttonColors(containerColor = RedInk),
                    ) { Text("Stop sharing") }
                }
                Spacer(Modifier.height(12.dp))
            }

            ScreenPhase.ENDED, ScreenPhase.ERROR -> {
                HomeCard(container = if (screen.phase == ScreenPhase.ERROR) RedSoft else Color(0xFFEEF2F1)) {
                    Text("Screen sharing", style = MaterialTheme.typography.titleMedium, color = if (screen.phase == ScreenPhase.ERROR) RedInk else Ink)
                    Spacer(Modifier.height(4.dp))
                    Text(screen.message.ifBlank { "Screen sharing is off." }, style = MaterialTheme.typography.bodyMedium, color = if (screen.phase == ScreenPhase.ERROR) RedInk else Muted)
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = onDismissScreen) { Text("Dismiss") }
                }
                Spacer(Modifier.height(12.dp))
            }

            ScreenPhase.IDLE -> Unit
        }

        HomeCard {
            Text("Status", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            StatusRow(
                "Connection",
                when (reachable) {
                    true -> "Connected to server"
                    false -> "Cannot reach server — will retry"
                    null -> "Checking…"
                },
                if (reachable == false) AmberInk else Ink,
            )
            StatusRow(
                "Device pairing",
                if (pairingRevoked) "Revoked or removed" else "Paired",
                if (pairingRevoked) RedInk else Ink,
            )
            StatusRow(
                "Location sharing",
                if (sharingEnabled) "On" else "Off",
                if (sharingEnabled) BrandDark else Muted,
            )
            StatusRow(
                "Battery",
                when {
                    location.batteryPct == null -> "Not reported yet"
                    else -> "${location.batteryPct}%${if (location.charging) " · charging" else ""}"
                },
            )
            StatusRow(
                "Last successful update",
                when {
                    location.lastSentAt != null -> "${formatTime(location.lastSentAt)} (${ago(location.lastSentAt)})"
                    else -> "None yet"
                },
            )
            StatusRow(
                "Screen sharing",
                when (screen.phase) {
                    ScreenPhase.IDLE -> "Off"
                    ScreenPhase.REQUEST_PENDING -> "Request waiting for your answer"
                    ScreenPhase.AWAITING_CONSENT -> "Waiting for Android approval"
                    ScreenPhase.ACTIVE -> "On"
                    ScreenPhase.ENDED -> "Off — last session ended"
                    ScreenPhase.ERROR -> "Not available — see message"
                },
                if (screen.phase == ScreenPhase.ACTIVE) GreenInk else Ink,
            )
        }
        Spacer(Modifier.height(12.dp))

        HomeCard {
            Text("Location", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            if (location.timestamp == null) {
                Text(
                    if (sharingEnabled) "Waiting for the first location fix. Make sure phone location is on and you are near a window or outdoors."
                    else "Sharing is off. No location is being sent.",
                    style = MaterialTheme.typography.bodyMedium, color = Muted,
                )
            } else {
                Text(
                    String.format(Locale.US, "%.5f, %.5f", location.lat, location.lon),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Accuracy: ${location.accuracyMeters?.let { "±${it.toInt()} m" } ?: "unknown"}",
                    style = MaterialTheme.typography.bodyMedium, color = Muted,
                )
                Text("Last fix: ${formatTime(location.timestamp)} (${ago(location.timestamp)})", style = MaterialTheme.typography.bodyMedium, color = Muted)
                Spacer(Modifier.height(8.dp))
                if (!sharingEnabled) {
                    InfoBox("Sharing is off. This is the last known location and is not being updated.", Color(0xFFEEF2F1), Muted)
                } else if (stale) {
                    InfoBox("This location is stale. The last fix is older than expected. The phone may be offline, indoors, or Android may have paused the service.", AmberSoft, AmberInk)
                } else {
                    InfoBox("This location is fresh. It updates about every $intervalLabel while sharing is on.", GreenSoft, GreenInk)
                }
            }
            if (location.lastError != null && sharingEnabled) {
                Spacer(Modifier.height(8.dp))
                InfoBox(location.lastError ?: "", AmberSoft, AmberInk)
            }
            Spacer(Modifier.height(6.dp))
            Text("History retention: $retentionLabel. Location data is sent over your server connection.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Spacer(Modifier.height(12.dp))

        HomeCard {
            Text("Settings", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Share my location", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (sharingEnabled) "Android shows an ongoing notice while this is on." else "No location is sent while this is off.",
                        style = MaterialTheme.typography.bodySmall, color = Muted,
                    )
                }
                Switch(checked = sharingEnabled, onCheckedChange = onToggleSharing)
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Location interval", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("Longer intervals save battery.", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                Box {
                    OutlinedButton(onClick = { intervalMenu = true }) { Text(intervalLabel) }
                    DropdownMenu(expanded = intervalMenu, onDismissRequest = { intervalMenu = false }) {
                        INTERVALS.forEach { (value, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                intervalMenu = false
                                onIntervalChange(value)
                            })
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("History retention", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("Older history is deleted automatically.", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                Box {
                    OutlinedButton(onClick = { retentionMenu = true }) { Text(retentionLabel) }
                    DropdownMenu(expanded = retentionMenu, onDismissRequest = { retentionMenu = false }) {
                        RETENTIONS.forEach { (value, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                retentionMenu = false
                                onRetentionChange(value)
                            })
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Permissions", style = MaterialTheme.typography.bodySmall, color = Muted, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            StatusRow("Location", if (fine) "Allowed" else "Not allowed", if (fine) GreenInk else AmberInk)
            StatusRow("Background location", if (background) "Allowed all the time" else "Not allowed — updates may stop", if (background) GreenInk else AmberInk)
            StatusRow("Notifications", if (notifications) "Allowed" else "Not allowed", if (notifications) GreenInk else AmberInk)
            StatusRow("Battery optimization", if (batteryOk) "Off for this app (recommended)" else "On — may pause updates", if (batteryOk) GreenInk else AmberInk)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!batteryOk) OutlinedButton(onClick = { requestBatteryExemption(context) }) { Text("Battery settings") }
                OutlinedButton(onClick = { openAppDetails(context) }) { Text("App settings") }
            }
            Spacer(Modifier.height(6.dp))
            Text("Server: $serverUrl", style = MaterialTheme.typography.bodySmall, color = Muted)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { showUnpair = true }) { Text("Unpair this phone", color = RedInk) }
        }
        Spacer(Modifier.height(14.dp))

        Text(
            "Family Companion never hides Android's permission dialogs, screen-capture indicator, or ongoing notices. Android can pause or stop sharing at any time; this app reports when data is stale or a permission is missing.",
            style = MaterialTheme.typography.bodySmall, color = Muted,
        )
        Spacer(Modifier.height(24.dp))
    }

    if (showUnpair) {
        AlertDialog(
            onDismissRequest = { showUnpair = false },
            title = { Text(if (pairingRevoked) "Pair this phone again?" else "Unpair this phone?") },
            text = {
                Text(
                    if (pairingRevoked) "This clears the revoked pairing on the phone and returns to setup. Ask your administrator for a new pairing code first."
                    else "Location sharing and screen sharing stop immediately. This phone is removed from the server. You will need a new pairing code to set it up again.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showUnpair = false
                    onUnpair()
                }) { Text(if (pairingRevoked) "Continue to setup" else "Unpair", color = RedInk) }
            },
            dismissButton = { TextButton(onClick = { showUnpair = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun HomeCard(container: Color = Color.White, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        elevation = CardDefaults.cardElevation(defaultElevation = if (container == Color.White) 1.dp else 0.dp),
    ) {
        Column(Modifier.padding(17.dp)) { content() }
    }
}

@Composable
private fun StatusRow(label: String, value: String, valueColor: Color = Ink) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(0.40f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(0.60f))
    }
}

@Composable
private fun InfoBox(text: String, background: Color, foreground: Color) {
    Box(Modifier.fillMaxWidth().background(background, RoundedCornerShape(11.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = foreground)
    }
}

private fun formatTime(timestamp: Long?): String {
    if (timestamp == null) return "Never"
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestamp))
}

private fun ago(timestamp: Long?): String {
    if (timestamp == null) return "never"
    val seconds = ((System.currentTimeMillis() - timestamp) / 1000).coerceAtLeast(0)
    return when {
        seconds < 10 -> "just now"
        seconds < 60 -> "${seconds}s ago"
        seconds < 3600 -> "${seconds / 60}m ago"
        seconds < 86400 -> "${seconds / 3600}h ago"
        else -> "${seconds / 86400}d ago"
    }
}
