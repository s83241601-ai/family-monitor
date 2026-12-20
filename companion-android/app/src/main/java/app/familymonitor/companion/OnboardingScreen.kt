package app.familymonitor.companion

import android.Manifest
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val STEP_TITLES = listOf("Location", "Notifications", "Pairing", "Battery", "Screen assistance")

@Composable
fun OnboardingScreen(
    resumeTick: Int,
    onPermissionsChanged: () -> Unit,
    onComplete: (serverUrl: String, deviceId: String, token: String, name: String, intervalSec: Int, retentionDays: Int) -> Unit,
) {
    val context = LocalContext.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    val fine = remember(resumeTick) { hasFineLocation(context) }
    val background = remember(resumeTick) { hasBackgroundLocation(context) }
    val notifications = remember(resumeTick) { hasNotificationPermission(context) }
    val batteryOk = remember(resumeTick) { isIgnoringBatteryOptimizations(context) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onPermissionsChanged() }
    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onPermissionsChanged() }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onPermissionsChanged() }

    // Claim result stays in memory until the wizard finishes. It is saved to
    // encrypted storage only on the final step.
    var serverUrl by rememberSaveable { mutableStateOf("") }
    var pairingCode by rememberSaveable { mutableStateOf("") }
    var deviceName by rememberSaveable { mutableStateOf(Build.MODEL ?: "Android phone") }
    var pairedId by remember { mutableStateOf<String?>(null) }
    var pairedToken by remember { mutableStateOf<String?>(null) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var pairingBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(42.dp).background(Brand, RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center,
            ) { Text("FM", color = Color.White, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Family Companion", style = MaterialTheme.typography.titleMedium)
                Text("One-time setup", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(20.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            STEP_TITLES.indices.forEach { index ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(5.dp)
                        .background(if (index <= step) Brand else BrandSoft, RoundedCornerShape(6.dp)),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("Step ${step + 1} of ${STEP_TITLES.size} · ${STEP_TITLES[step]}", style = MaterialTheme.typography.labelLarge, color = Brand)
        Spacer(Modifier.height(14.dp))

        when (step) {
            0 -> {
                OnboardCard {
                    Text("Share this phone's location", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Family Companion shares this phone's location with the family administrator account that pairs it. You stay in control. You can stop sharing at any time in this app or from the ongoing notice.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(16.dp))
                    PermissionLine("Location access", fine, if (fine) "Allowed" else "Not allowed")
                    PermissionLine("Background location", background, if (background) "Allowed all the time" else "Not allowed yet")
                    Spacer(Modifier.height(12.dp))
                    if (!fine) {
                        Button(
                            onClick = {
                                permissionLauncher.launch(
                                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Allow location") }
                        Spacer(Modifier.height(8.dp))
                        Text("Android asks for approximate or precise location. Choose precise for the best results. This step does not allow background access yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (!background) {
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    // Android 11+ does not show "Allow all the time" in the
                                    // in-app dialog. Open this app's settings page instead.
                                    openAppDetails(context)
                                } else {
                                    backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Allow location all the time") }
                        Spacer(Modifier.height(8.dp))
                        Text("Android asks for location and background location separately. On Android 11 and newer, choose \"Allow all the time\" on the app settings page, then come back.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        InfoBox("Location permission is ready. Android will show an ongoing notice while sharing is on.", GreenSoft, GreenInk)
                    }
                    if (fine && !background) {
                        Spacer(Modifier.height(10.dp))
                        InfoBox("You can continue now, but Android may stop sharing while the app is in the background or after the phone restarts.", AmberSoft, AmberInk)
                    }
                }
                WizardButtons(
                    showBack = false, nextEnabled = fine, onBack = {}, onNext = { step = 1 },
                )
            }

            1 -> {
                OnboardCard {
                    Text("Keep sharing notices visible", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Android shows a small ongoing notice while location sharing runs. Family Companion also uses notices when sharing stops. Allow notifications so these notices stay visible. This is separate from the location permission.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(16.dp))
                    PermissionLine("Notifications", notifications, if (notifications) "Allowed" else "Not allowed")
                    Spacer(Modifier.height(12.dp))
                    if (!notifications) {
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    openAppDetails(context)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Allow notifications") }
                        Spacer(Modifier.height(8.dp))
                        Text("If Android will not ask again, open this app's settings and turn notifications on.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { openAppDetails(context) }) { Text("Open app settings") }
                    } else {
                        InfoBox("Notifications are allowed.", GreenSoft, GreenInk)
                    }
                }
                WizardButtons(
                    showBack = true, nextEnabled = notifications, onBack = { step = 0 }, onNext = { step = 2 },
                )
            }

            2 -> {
                OnboardCard {
                    Text("Pair with your family", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Ask your family administrator for the server address and an 8-character pairing code. A code works once and expires quickly.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it; pairingError = null },
                        label = { Text("Server address") },
                        placeholder = { Text("https://family.example.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("On an Android emulator, use http://10.0.2.2:8080 for a server on your computer.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val normalizedPreview = Logic.normalizeServerUrl(serverUrl)
                    if (normalizedPreview != null && !normalizedPreview.startsWith("https://") && !Logic.isPrivateOrLoopback(normalizedPreview)) {
                        Spacer(Modifier.height(8.dp))
                        InfoBox("Use an https:// address when the server is outside your home network.", AmberSoft, AmberInk)
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = pairingCode,
                        onValueChange = { raw ->
                            pairingCode = raw.filter { it.isLetterOrDigit() }.uppercase().take(8)
                            pairingError = null
                        },
                        label = { Text("Pairing code") },
                        placeholder = { Text("ABCD2345") },
                        singleLine = true,
                        enabled = pairedId == null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it.take(60) },
                        label = { Text("Name shown to your administrator") },
                        singleLine = true,
                        enabled = pairedId == null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (pairingError != null) {
                        Spacer(Modifier.height(12.dp))
                        InfoBox(pairingError ?: "", RedSoft, RedInk)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Pairing sends this device's name and model to your family server. It does not send location yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                WizardButtons(
                    showBack = pairedId == null,
                    nextLabel = if (pairingBusy) "Pairing…" else if (pairedId != null) "Paired — continue" else "Pair this phone",
                    nextEnabled = pairedId != null || (!pairingBusy && pairingCode.length == 8 && Logic.normalizeServerUrl(serverUrl) != null),
                    onBack = { step = 1 },
                    onNext = {
                        if (pairedId != null) {
                            step = 3
                        } else {
                            val normalized = Logic.normalizeServerUrl(serverUrl)
                            if (normalized == null) {
                                pairingError = "Enter a server address that starts with http:// or https://."
                            } else {
                                pairingBusy = true
                                pairingError = null
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        Api(normalized).claim(
                                            code = pairingCode,
                                            name = deviceName.trim().ifBlank { "Android phone" },
                                            model = Build.MODEL ?: "Android",
                                            appVersion = BuildConfig.VERSION_NAME,
                                            intervalSec = 30,
                                            retentionDays = 30,
                                        )
                                    }
                                    pairingBusy = false
                                    if (result.ok && result.deviceId != null && result.deviceToken != null) {
                                        serverUrl = normalized
                                        pairedId = result.deviceId
                                        pairedToken = result.deviceToken
                                        deviceName = deviceName.trim().ifBlank { "Android phone" }
                                        step = 3
                                    } else {
                                        pairingError = result.error ?: "Pairing failed. Check the code and try again."
                                    }
                                }
                            }
                        }
                    },
                )
            }

            3 -> {
                OnboardCard {
                    Text("Keep sharing reliable", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Android may pause apps in the background to save battery. Allow Family Companion to run without battery optimization so location updates keep working. This is optional and you can change it later in Android settings.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(16.dp))
                    PermissionLine("Battery optimization", batteryOk, if (batteryOk) "Off for this app" else "On for this app — may pause updates")
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { requestBatteryExemption(context) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Open battery settings")
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Some phone makers add extra battery controls. If updates stop, allow Family Companion to run in the background in your phone's settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                WizardButtons(showBack = false, nextEnabled = true, onBack = {}, onNext = { step = 4 })
            }

            else -> {
                OnboardCard {
                    Text("Screen assistance", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "A family administrator can ask to view this screen when you need help. You must accept each request in this app, then approve Android's own screen-capture dialog. Android shows an indicator while sharing is active.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    InfoBox(
                        "Screen consent cannot be made permanent. Family Companion never hides the Android dialog, the screen-capture indicator, or the ongoing notice. It never starts screen capture on its own, and it cannot access other apps without an active approved capture.",
                        BrandSoft, BrandDark,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("Nothing is captured during setup. Screen sharing starts only after a future request and your approval. You can stop it at any time from the notice or this app.", style = MaterialTheme.typography.bodyMedium)
                }
                WizardButtons(
                    showBack = false,
                    nextLabel = "Finish setup",
                    nextEnabled = pairedId != null && pairedToken != null,
                    onBack = {},
                    onNext = {
                        val id = pairedId
                        val token = pairedToken
                        if (id != null && token != null) {
                            onComplete(serverUrl, id, token, deviceName.trim().ifBlank { "Android phone" }, 30, 30)
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun OnboardCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(20.dp)) { content() }
    }
}

@Composable
private fun PermissionLine(label: String, granted: Boolean, status: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(10.dp).background(if (granted) Color(0xFF12857C) else Color(0xFFD97706), RoundedCornerShape(10.dp)),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun InfoBox(text: String, background: Color, foreground: Color) {
    Box(
        Modifier.fillMaxWidth().background(background, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 11.dp),
    ) { Text(text, style = MaterialTheme.typography.bodySmall, color = foreground) }
}

@Composable
private fun WizardButtons(
    showBack: Boolean,
    nextEnabled: Boolean,
    nextLabel: String = "Next",
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (showBack) {
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) { Text("Back") }
        }
        Button(onClick = onNext, enabled = nextEnabled, modifier = Modifier.weight(1f)) { Text(nextLabel) }
    }
}
