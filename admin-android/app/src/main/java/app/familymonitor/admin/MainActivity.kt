package app.familymonitor.admin

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val vm: AdminViewModel = viewModel()
            val state by vm.state.collectAsState()
            FamilyAdminTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when {
                        !state.ready -> CenteredMessage("Starting Family Monitor Admin…")
                        !state.loggedIn -> LoginScreen(state, vm)
                        state.selectedDeviceId != null -> {
                            val device = state.devices.firstOrNull { it.id == state.selectedDeviceId }
                            if (device == null) {
                                Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
                                    TextButton(onClick = vm::clearSelected) { Text("‹ Back") }
                                    MessageBanner(state, vm)
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Loading device…", color = AdminMuted) }
                                }
                            } else {
                                DeviceDetailScreen(state, vm, device)
                            }
                        }
                        else -> MainTabs(state, vm)
                    }
                }
            }
        }
    }
}

// ---------- shared UI ----------

@Composable
private fun CenteredMessage(text: String) {
    Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = AdminMuted)
    }
}

@Composable
private fun Badge(text: String, soft: Color, ink: Color) {
    Box(Modifier.background(soft, RoundedCornerShape(20.dp)).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = ink)
    }
}

@Composable
private fun MessageBanner(state: AdminState, vm: AdminViewModel) {
    val error = state.error
    val notice = state.notice
    if (error == null && notice == null) return
    val soft = if (error != null) AdminRedSoft else AdminOkSoft
    val ink = if (error != null) AdminRedInk else AdminOkInk
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp).background(soft, RoundedCornerShape(12.dp)).padding(start = 13.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(error ?: notice ?: "", style = MaterialTheme.typography.bodySmall, color = ink, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
            TextButton(onClick = vm::clearMessage) { Text("Dismiss", color = ink) }
        }
    }
}

@Composable
private fun InfoBox(text: String, background: Color, foreground: Color) {
    Box(Modifier.fillMaxWidth().background(background, RoundedCornerShape(11.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = foreground)
    }
}

@Composable
private fun LabeledValue(label: String, value: String, valueColor: Color = AdminInk) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = AdminMuted)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor, fontWeight = FontWeight.SemiBold)
    }
}

private fun statusColors(device: Device): Pair<Color, Color> = when {
    !device.sharingEnabled -> Color(0xFFE5E7EB) to AdminMuted
    device.stale -> AdminWarnSoft to AdminWarnInk
    device.online -> AdminOkSoft to AdminOkInk
    else -> Color(0xFFE5E7EB) to Color(0xFF374151)
}

private fun batteryText(device: Device): String {
    val pct = device.batteryPct ?: return "Battery unknown"
    return "${pct.toInt()}%${if (device.charging == true) " · charging" else ""}"
}

private fun parseMillis(iso: String?): Long? {
    if (iso.isNullOrBlank()) return null
    return runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
}

private fun fmtTime(iso: String?): String {
    val ms = parseMillis(iso) ?: return "Never"
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
}

private fun fmtAgo(iso: String?): String {
    val ms = parseMillis(iso) ?: return "never"
    val seconds = ((System.currentTimeMillis() - ms) / 1000).coerceAtLeast(0)
    return when {
        seconds < 10 -> "just now"
        seconds < 60 -> "${seconds}s ago"
        seconds < 3600 -> "${seconds / 60}m ago"
        seconds < 86400 -> "${seconds / 3600}h ago"
        else -> "${seconds / 86400}d ago"
    }
}

@Composable
private fun HomeCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) { Column(Modifier.padding(16.dp)) { content() } }
}

// ---------- login ----------

@Composable
private fun LoginScreen(state: AdminState, vm: AdminViewModel) {
    var setupMode by rememberSaveable { mutableStateOf(false) }
    var serverUrl by rememberSaveable { mutableStateOf(state.serverUrl) }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).background(AdminBlue, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                Text("FM", color = Color.White, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Family Monitor Admin", style = MaterialTheme.typography.titleLarge)
                Text("Monitor authorized family devices", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            }
        }
        Spacer(Modifier.height(22.dp))
        HomeCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (setupMode) OutlinedButton(onClick = { setupMode = false; vm.clearMessage() }, modifier = Modifier.weight(1f)) { Text("Sign in") }
                else Button(onClick = { vm.clearMessage() }, modifier = Modifier.weight(1f)) { Text("Sign in") }
                if (setupMode) Button(onClick = { vm.clearMessage() }, modifier = Modifier.weight(1f)) { Text("First-time setup") }
                else OutlinedButton(onClick = { setupMode = true; vm.clearMessage() }, modifier = Modifier.weight(1f)) { Text("First-time setup") }
            }
            Spacer(Modifier.height(14.dp))
            if (setupMode) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
            }
            OutlinedTextField(value = serverUrl, onValueChange = { serverUrl = it }, label = { Text("Server address") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Text("Emulator: http://10.0.2.2:8080 · Phone: use your server's LAN or HTTPS address.", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = email, onValueChange = { email = it }, label = { Text("Email") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = password, onValueChange = { password = it }, label = { Text(if (setupMode) "Create password (8+ characters)" else "Password") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
            )
            if (setupMode) {
                Spacer(Modifier.height(8.dp))
                Text("First-time setup creates the only administrator account. It works only when the server has no account yet.", style = MaterialTheme.typography.bodySmall, color = AdminWarnInk)
            }
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = {
                    if (setupMode) vm.setup(name, email, password, serverUrl) else vm.login(serverUrl, email, password)
                },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (state.busy) "Please wait…" else if (setupMode) "Create administrator" else "Sign in") }
            if (state.error != null) {
                Spacer(Modifier.height(12.dp))
                InfoBox(state.error, AdminRedSoft, AdminRedInk)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("Only devices paired with this account are visible. Screen assistance always needs approval on the family phone.", style = MaterialTheme.typography.bodySmall, color = AdminMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

// ---------- main tabs ----------

@Composable
private fun MainTabs(state: AdminState, vm: AdminViewModel) {
    var tab by rememberSaveable { mutableStateOf("devices") }
    val context = LocalContext.current
    val unread = state.alerts.count { !it.read }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        MessageBanner(state, vm)
        Box(Modifier.weight(1f)) {
            when (tab) {
                "devices" -> DevicesScreen(state, vm)
                "alerts" -> AlertsScreen(state, vm)
                else -> SettingsScreen(state, vm)
            }
        }
        Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BottomTab("Devices", tab == "devices", Modifier.weight(1f)) { tab = "devices" }
            BottomTab(if (unread > 0) "Alerts ($unread)" else "Alerts", tab == "alerts", Modifier.weight(1f)) { tab = "alerts" }
            BottomTab("Settings", tab == "settings", Modifier.weight(1f)) { tab = "settings" }
        }
    }
}

@Composable
private fun BottomTab(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(vertical = 10.dp)) { Text(label, maxLines = 1) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(vertical = 10.dp)) { Text(label, maxLines = 1) }
    }
}

@Composable
private fun DevicesScreen(state: AdminState, vm: AdminViewModel) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Family devices", style = MaterialTheme.typography.titleLarge)
                Text("${state.devices.size} authorized device${if (state.devices.size == 1) "" else "s"} · updates every few seconds", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            }
            OutlinedButton(onClick = vm::refresh) { Text("Refresh") }
        }
        if (state.devices.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("No devices paired yet.\n\nSign in to the web dashboard and open Devices to create a pairing code. Enter that code in Family Companion on the family phone.", style = MaterialTheme.typography.bodyMedium, color = AdminMuted, textAlign = TextAlign.Center)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(state.devices, key = { it.id }) { device -> DeviceCard(device) { vm.selectDevice(device.id) } }
            }
        }
    }
}

@Composable
private fun DeviceCard(device: Device, onClick: () -> Unit) {
    val (soft, ink) = statusColors(device)
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(device.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1)
                Spacer(Modifier.width(8.dp))
                Badge(AdminLogic.deviceStatusLabel(device), soft, ink)
            }
            Spacer(Modifier.height(3.dp))
            Text("${device.model ?: "Android device"} · app ${device.appVersion ?: "unknown"}", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val batterySoft = when {
                    device.batteryPct == null -> Color(0xFFE5E7EB)
                    device.batteryPct <= 20 -> AdminRedSoft
                    device.batteryPct <= 40 -> AdminWarnSoft
                    else -> AdminOkSoft
                }
                val batteryInk = when {
                    device.batteryPct == null -> AdminMuted
                    device.batteryPct <= 20 -> AdminRedInk
                    device.batteryPct <= 40 -> AdminWarnInk
                    else -> AdminOkInk
                }
                Badge(batteryText(device), batterySoft, batteryInk)
                Badge(if (device.sharingEnabled) "Sharing on" else "Sharing paused", if (device.sharingEnabled) AdminOkSoft else Color(0xFFE5E7EB), if (device.sharingEnabled) AdminOkInk else AdminMuted)
            }
            Spacer(Modifier.height(10.dp))
            Text("Last location update: ${fmtTime(device.lastLocationAt)} (${fmtAgo(device.lastLocationAt)})", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            Text(
                if (device.location?.accuracyMeters != null) "Accuracy ±${device.location.accuracyMeters.toInt()} m" else "Accuracy unknown",
                style = MaterialTheme.typography.bodySmall, color = AdminMuted,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                device.screenSession?.let { "Screen assist: ${AdminLogic.screenStatusLabel(it.status)}" } ?: "Screen assist: idle · available on request",
                style = MaterialTheme.typography.bodySmall, color = AdminBlueDark, fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun AlertsScreen(state: AdminState, vm: AdminViewModel) {
    val unread = state.alerts.count { !it.read }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Alerts", style = MaterialTheme.typography.titleLarge)
                Text("$unread unread · duplicate alerts are suppressed", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            }
            OutlinedButton(onClick = vm::markAllRead, enabled = unread > 0) { Text("Mark all read") }
        }
        if (state.alerts.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("No alerts yet.\n\nDisconnection, stale location, low battery and screen assistance alerts will appear here.", style = MaterialTheme.typography.bodyMedium, color = AdminMuted, textAlign = TextAlign.Center)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(state.alerts, key = { it.id }) { alert -> AlertCard(alert) { if (!alert.read) vm.markRead(alert.id) } }
            }
        }
    }
}

@Composable
private fun AlertCard(alert: AlertItem, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = if (alert.read) Color.White else Color(0xFFF5F8FF)),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(15.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(if (alert.read) Color(0xFFD1D5DB) else Color(0xFFDC2626), RoundedCornerShape(9.dp)))
                Spacer(Modifier.width(8.dp))
                Text(alert.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (alert.deviceName != null) Badge(alert.deviceName, Color(0xFFEEF2F7), AdminMuted)
            }
            Spacer(Modifier.height(6.dp))
            Text(alert.body, style = MaterialTheme.typography.bodyMedium, color = AdminMuted)
            Spacer(Modifier.height(6.dp))
            Text("${alert.type.replace('_', ' ')} · ${fmtTime(alert.createdAt)} (${fmtAgo(alert.createdAt)})", style = MaterialTheme.typography.bodySmall, color = Color(0xFF6B7280))
        }
    }
}

@Composable
private fun SettingsScreen(state: AdminState, vm: AdminViewModel) {
    val user = state.user
    var currentPassword by rememberSaveable { mutableStateOf("") }
    var newPassword by rememberSaveable { mutableStateOf("") }
    var permissionTick by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permissionTick++ }
    val notificationsAllowed = remember(permissionTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text("Account & security", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))

        HomeCard {
            Text("Administrator", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            LabeledValue("Name", user?.name?.ifBlank { "Administrator" } ?: "Administrator")
            LabeledValue("Email", user?.email?.ifBlank { "Unknown" } ?: "Unknown")
            LabeledValue("Role", user?.role ?: "admin")
            LabeledValue("Server", state.serverUrl)
            Spacer(Modifier.height(8.dp))
            InfoBox("Only devices paired by a one-time code from this account are visible. Revoke a device from the web dashboard; its token stops working immediately.", Color(0xFFEEF2F7), AdminMuted)
        }
        Spacer(Modifier.height(12.dp))

        HomeCard {
            Text("Alert notifications", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(5.dp))
            Text(
                if (notificationsAllowed) "Android notifications are allowed. New alerts ring while this app is open or polling in the background, with duplicates suppressed."
                else "Android notifications are off. You will still see alerts inside the app, but new alerts will not ring on the phone.",
                style = MaterialTheme.typography.bodyMedium, color = AdminMuted,
            )
            if (!notificationsAllowed) {
                Spacer(Modifier.height(10.dp))
                Button(onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else openAdminAppDetails(context)
                }) { Text("Allow notifications") }
            }
        }
        Spacer(Modifier.height(12.dp))

        HomeCard {
            Text("Change password", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(5.dp))
            Text("Changing the password revokes refresh tokens for this account. Existing short-lived access tokens expire within 15 minutes.", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = currentPassword, onValueChange = { currentPassword = it }, label = { Text("Current password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = newPassword, onValueChange = { newPassword = it }, label = { Text("New password (8+ characters)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { vm.changePassword(currentPassword, newPassword); currentPassword = ""; newPassword = "" },
                enabled = !state.actionBusy && currentPassword.isNotBlank() && newPassword.length >= 8,
            ) { Text(if (state.actionBusy) "Please wait…" else "Change password") }
            Spacer(Modifier.height(8.dp))
            Text("Password recovery by email is not configured. If you lose the password, follow the recovery steps in docs/setup.md.", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
        }
        Spacer(Modifier.height(12.dp))

        OutlinedButton(
            onClick = vm::logout,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = AdminRedInk),
        ) { Text("Sign out") }
        Spacer(Modifier.height(24.dp))
    }
}

private fun openAdminAppDetails(context: Context) {
    runCatching {
        val intent = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

// ---------- device detail ----------

@Composable
private fun DeviceDetailScreen(state: AdminState, vm: AdminViewModel, device: Device) {
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = vm::clearSelected) { Text("‹ Back") }
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(device.model ?: "Android device", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            }
            OutlinedButton(onClick = vm::refreshSelected) { Text("Refresh") }
        }
        MessageBanner(state, vm)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { DeviceStatusCard(device) }
            item { DeviceMapCard(device, state.history) }
            item { HistoryCard(state, vm) }
            item { ScreenAssistCard(state, vm, device) }
        }
    }
}

@Composable
private fun DeviceStatusCard(device: Device) {
    val (soft, ink) = statusColors(device)
    HomeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Device status", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Badge(AdminLogic.deviceStatusLabel(device), soft, ink)
        }
        Spacer(Modifier.height(8.dp))
        LabeledValue("Battery", batteryText(device))
        LabeledValue("Location sharing", if (device.sharingEnabled) "On · every ${device.intervalSec}s" else "Paused on the family phone")
        LabeledValue("Last location update", "${fmtTime(device.lastLocationAt)} (${fmtAgo(device.lastLocationAt)})", if (device.stale) AdminWarnInk else AdminInk)
        LabeledValue("Freshness", if (device.stale) "Stale — older than ${device.staleAfterSec}s" else "Fresh", if (device.stale) AdminWarnInk else AdminOkInk)
        LabeledValue("Coordinates", if (device.location != null) String.format(Locale.US, "%.6f, %.6f", device.location.lat, device.location.lon) else "No location yet")
        LabeledValue("Accuracy", device.location?.accuracyMeters?.let { "±${it.toInt()} m" } ?: "Unknown")
        LabeledValue("History retention", "${device.retentionDays} days on the phone / server")
        LabeledValue("Last contact", fmtAgo(device.lastSeen))
    }
}

@Composable
private fun DeviceMapCard(device: Device, history: List<LocationPoint>) {
    HomeCard {
        Text("Live location map", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(3.dp))
        Text("OpenStreetMap tiles · blue line shows shared history in the selected range", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
        Spacer(Modifier.height(10.dp))
        DeviceMap(device, history, Modifier.fillMaxWidth().height(280.dp))
        Spacer(Modifier.height(6.dp))
        Text("Map data © OpenStreetMap contributors", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
    }
}

@Composable
private fun DeviceMap(device: Device, history: List<LocationPoint>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val mapView = remember {
        runCatching {
            val config = Configuration.getInstance()
            config.userAgentValue = context.packageName
            config.osmdroidBasePath = File(context.filesDir, "osmdroid")
            config.osmdroidTileCache = File(context.filesDir, "osmdroid/tiles")
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
        }
    }
    LaunchedEffect(device.location?.lat, device.location?.lon, history) {
        val map = mapView
        map.overlays.clear()
        if (history.size > 1) {
            val line = Polyline(map)
            line.setPoints(history.map { GeoPoint(it.lat, it.lon) })
            line.outlinePaint.color = android.graphics.Color.parseColor("#1D4ED8")
            line.outlinePaint.strokeWidth = 7f
            line.outlinePaint.strokeCap = Paint.Cap.ROUND
            map.overlays.add(line)
        }
        val lat = device.location?.lat
        val lon = device.location?.lon
        if (lat != null && lon != null) {
            val marker = Marker(map)
            marker.position = GeoPoint(lat, lon)
            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            marker.title = device.name
            marker.snippet = "Updated ${fmtAgo(device.lastLocationAt)}"
            ContextCompat.getDrawable(context, org.osmdroid.library.R.drawable.marker_default)?.let { marker.icon = it }
            map.overlays.add(marker)
            map.controller.setZoom(16.0)
            map.controller.setCenter(GeoPoint(lat, lon))
        } else if (history.isNotEmpty()) {
            val last = history.last()
            map.controller.setZoom(15.0)
            map.controller.setCenter(GeoPoint(last.lat, last.lon))
        } else {
            map.controller.setZoom(2.0)
            map.controller.setCenter(GeoPoint(20.0, 0.0))
        }
        map.invalidate()
    }
    DisposableEffect(Unit) {
        onDispose { runCatching { mapView.onDetach() } }
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}

@Composable
private fun HistoryCard(state: AdminState, vm: AdminViewModel) {
    val ranges = listOf(6 to "6 hours", 24 to "24 hours", 72 to "3 days", 168 to "7 days")
    HomeCard {
        Text("Location history", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ranges.forEach { (hours, label) ->
                if (state.historyHours == hours) Button(onClick = { vm.setHistoryHours(hours) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text(label) }
                else OutlinedButton(onClick = { vm.setHistoryHours(hours) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text(label) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (state.historyLoading) "Loading history…" else "${state.history.size} point${if (state.history.size == 1) "" else "s"} in this range · newer points are listed first",
            style = MaterialTheme.typography.bodySmall, color = AdminMuted,
        )
        if (state.history.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            state.history.takeLast(15).reversed().forEach { point ->
                Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    Text(fmtTime(point.ts), style = MaterialTheme.typography.bodySmall, color = AdminMuted)
                    Text(
                        String.format(Locale.US, "%.6f, %.6f", point.lat, point.lon) +
                            (point.accuracyMeters?.let { " · ±${it.toInt()} m" } ?: "") +
                            (point.batteryPct?.let { " · battery ${it.toInt()}%" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScreenAssistCard(state: AdminState, vm: AdminViewModel, device: Device) {
    val session = state.screen
    val status = session?.status ?: ""
    val isOpen = status == "pending" || status == "accepted" || status == "active"
    val canStream = (status == "accepted" || status == "active") && session != null

    HomeCard {
        Text("Screen assistance", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(5.dp))
        Text(
            "Request screen viewing for this device. The family member must accept the request in Family Companion, then approve Android's screen-capture dialog. Nothing is captured before that approval.",
            style = MaterialTheme.typography.bodyMedium, color = AdminMuted,
        )
        Spacer(Modifier.height(6.dp))
        Text("Android shows a capture indicator for every active session. Consent cannot be made permanent or pre-approved; Android can end capture at any time. If that happens, request assistance again.", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Badge(
                if (status.isBlank()) "No open session" else AdminLogic.screenStatusLabel(status),
                when (status) {
                    "active" -> AdminOkSoft
                    "pending", "accepted" -> AdminWarnSoft
                    else -> Color(0xFFE5E7EB)
                },
                when (status) {
                    "active" -> AdminOkInk
                    "pending", "accepted" -> AdminWarnInk
                    else -> AdminMuted
                },
            )
        }
        if (session != null) {
            Spacer(Modifier.height(4.dp))
            Text("Session ${session.id} · requested ${fmtTime(session.requestedAt)}" + (if (session.endedAt != null) " · ended ${fmtTime(session.endedAt)}" else ""), style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            if (session.reason == "waiting_for_device_reconnect" && isOpen) {
                Spacer(Modifier.height(6.dp))
                InfoBox("The family phone was disconnected. The session stays approved for a short time while Family Companion reconnects. Android's capture consent remains valid only for the current capture session.", AdminWarnSoft, AdminWarnInk)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (!isOpen) {
            Button(onClick = vm::requestScreen, enabled = !state.actionBusy) { Text(if (state.actionBusy) "Requesting…" else "Request screen assistance") }
        } else {
            OutlinedButton(
                onClick = vm::endScreen, enabled = !state.actionBusy,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AdminRedInk),
            ) { Text(if (state.actionBusy) "Ending…" else "End session") }
        }
        if (status == "pending") {
            Spacer(Modifier.height(10.dp))
            InfoBox("Waiting for the family phone. Ask the family member to open Family Companion, tap Accept, and approve Android's screen-capture dialog. The request expires after 5 minutes if unanswered.", AdminWarnSoft, AdminWarnInk)
        }
        if (canStream && session != null) {
            Spacer(Modifier.height(12.dp))
            val wsUrl = vm.screenStreamUrl(session.id)
            ScreenStream(wsUrl = wsUrl, sessionId = session.id, onEvent = vm::refresh)
        }
        if (status == "declined" || status == "expired" || status == "revoked" || status == "ended") {
            Spacer(Modifier.height(8.dp))
            InfoBox("Previous session: ${AdminLogic.screenStatusLabel(status)}" + (session?.reason?.let { " (${it.replace('_', ' ')})" } ?: "") + ". Request again to start a new one.", Color(0xFFEEF2F7), AdminMuted)
        }
    }
}

@Composable
private fun ScreenStream(wsUrl: String?, sessionId: String, onEvent: () -> Unit) {
    var frame by remember(sessionId) { mutableStateOf<ImageBitmap?>(null) }
    var status by remember(sessionId) { mutableStateOf("Connecting to live stream…") }
    var reconnectKey by remember(sessionId) { mutableIntStateOf(0) }
    val currentOnEvent by rememberUpdatedState(onEvent)
    val client = remember(sessionId) {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(15, TimeUnit.SECONDS).build()
    }

    DisposableEffect(wsUrl, sessionId, reconnectKey) {
        val disposed = AtomicBoolean(false)
        val ended = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        if (wsUrl == null) {
            status = "Streaming is unavailable because the session has no admin token. Refresh and try again."
            return@DisposableEffect onDispose {}
        }
        val socket = client.newWebSocket(Request.Builder().url(wsUrl).build(), object : WebSocketListener() {
            private fun post(block: () -> Unit) {
                handler.post { if (!disposed.get()) block() }
            }
            private fun retryLater(message: String) {
                post {
                    if (!ended.get()) {
                        status = message
                        handler.postDelayed({ if (!disposed.get() && !ended.get()) reconnectKey++ }, 2500)
                    }
                }
            }
            override fun onOpen(webSocket: WebSocket, response: Response) {
                post { status = "Connected — waiting for the family phone to send frames…" }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val raw = bytes.toByteArray()
                val bitmap = runCatching { BitmapFactory.decodeByteArray(raw, 0, raw.size) }.getOrNull() ?: return
                post {
                    frame = bitmap.asImageBitmap()
                    status = "Live frames from the family phone"
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (json.optString("type")) {
                    "ended" -> post { ended.set(true); status = "Session ended."; currentOnEvent() }
                    "error" -> post { status = json.optString("message").ifBlank { "The stream reported an error." } }
                    "screen_update" -> post { currentOnEvent() }
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                runCatching { webSocket.close(1000, null) }
                when {
                    reason.contains("\"type\":\"ended\"") -> post { ended.set(true); status = "Session ended."; currentOnEvent() }
                    reason.contains("\"type\":\"error\"") || code == 1008 -> post { ended.set(true); status = "The stream was rejected. Refresh or request a new session." }
                    else -> retryLater("Stream disconnected. Reconnecting…")
                }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!ended.get()) retryLater("Stream closed. Reconnecting…")
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code ?: 0
                if (code == 401 || code == 403 || code == 404 || code == 409 || code == 410) {
                    post { ended.set(true); status = "Stream rejected ($code). Refresh to renew sign-in, or request a new session." }
                } else {
                    retryLater("Connection failed. Reconnecting…")
                }
            }
        })
        onDispose {
            disposed.set(true)
            handler.removeCallbacksAndMessages(null)
            runCatching { socket.cancel() }
        }
    }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                status, style = MaterialTheme.typography.bodySmall,
                color = if (frame != null) AdminOkInk else AdminMuted, modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { reconnectKey++ }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) { Text("Reconnect") }
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth().heightIn(min = 190.dp, max = 380.dp).background(Color(0xFF0B1220), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            val shown = frame
            if (shown != null) {
                Image(
                    bitmap = shown, contentDescription = "Live screen from the family phone",
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp), contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    "No screen frames yet.\n\nThe family phone must accept the request and approve Android's screen-capture dialog. Frames appear here when the phone connects to the media relay.",
                    style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1), textAlign = TextAlign.Center, modifier = Modifier.padding(20.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("Frames are relayed through your server only to signed-in administrators. They are not stored.", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
    }
}
