package app.familymonitor.companion

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private var onboarded by mutableStateOf(false)
    private var sharingEnabled by mutableStateOf(false)
    private var intervalSec by mutableStateOf(30)
    private var retentionDays by mutableStateOf(30)
    private var resumeTick by mutableIntStateOf(0)
    private var pendingConsentSessionId: String? = null

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val sessionId = pendingConsentSessionId
        pendingConsentSessionId = null
        if (sessionId == null) return@registerForActivityResult
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            // The user approved Android's MediaProjection dialog. The foreground
            // service starts now and the mandatory capture indicator appears.
            ScreenShareService.start(this, sessionId, result.resultCode, data)
        } else {
            Runtime.screen.value = ScreenUiState(ScreenPhase.ENDED, sessionId, "You did not approve screen capture. Nothing is shared.")
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { Api(prefs.serverUrl).declineScreen(prefs.deviceToken, sessionId, "permission_denied") }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        onboarded = prefs.onboarded && prefs.isPaired()
        sharingEnabled = prefs.sharingEnabled
        intervalSec = prefs.intervalSec
        retentionDays = prefs.retentionDays
        if (onboarded && sharingEnabled) {
            Runtime.location.value = Runtime.location.value.copy(lastSentAt = prefs.lastSentAt.takeIf { it > 0 })
            if (hasFineLocation(this)) {
                runCatching { LocationTrackingService.start(this) }
            } else {
                Runtime.location.value = Runtime.location.value.copy(lastError = "Location permission is missing. Allow location so sharing can start.")
            }
        }

        setContent {
            val location by Runtime.location.collectAsState()
            val screen by Runtime.screen.collectAsState()
            val reachable by Runtime.backendReachable.collectAsState()
            val pairingRevoked by Runtime.pairingRevoked.collectAsState()

            FamilyMonitorTheme {
                if (!onboarded) {
                    OnboardingScreen(
                        resumeTick = resumeTick,
                        onPermissionsChanged = { resumeTick++ },
                        onComplete = { serverUrl, deviceId, token, name, interval, retention ->
                            prefs.savePairing(serverUrl, deviceId, token, name)
                            prefs.intervalSec = interval
                            prefs.retentionDays = retention
                            intervalSec = prefs.intervalSec
                            retentionDays = prefs.retentionDays
                            sharingEnabled = prefs.sharingEnabled
                            Runtime.location.value = LocationUiState()
                            Runtime.screen.value = ScreenUiState()
                            Runtime.backendReachable.value = null
                            Runtime.pairingRevoked.value = false
                            onboarded = true
                            if (hasFineLocation(this@MainActivity)) {
                                runCatching { LocationTrackingService.start(this@MainActivity) }
                            }
                        },
                    )
                } else {
                    HomeScreen(
                        context = this@MainActivity,
                        deviceName = prefs.deviceName,
                        serverUrl = prefs.serverUrl,
                        sharingEnabled = sharingEnabled,
                        intervalSec = intervalSec,
                        retentionDays = retentionDays,
                        resumeTick = resumeTick,
                        location = location,
                        screen = screen,
                        reachable = reachable,
                        pairingRevoked = pairingRevoked,
                        onPermissionsChanged = { resumeTick++ },
                        onToggleSharing = { enabled -> setSharing(enabled) },
                        onIntervalChange = { value ->
                            prefs.intervalSec = value
                            intervalSec = value
                            restartLocationServiceSoon()
                        },
                        onRetentionChange = { value ->
                            prefs.retentionDays = value
                            retentionDays = value
                        },
                        onAcceptScreen = { sessionId -> acceptScreenRequest(sessionId) },
                        onDeclineScreen = { sessionId -> declineScreenRequest(sessionId) },
                        onStopScreen = {
                            Runtime.screen.value = Runtime.screen.value.copy(message = "Stopping screen sharing…")
                            ScreenShareService.stop(this@MainActivity)
                        },
                        onDismissScreen = { Runtime.screen.value = ScreenUiState() },
                        onUnpair = { unpair() },
                    )
                }
            }

            // Poll for pairing status and screen assistance requests only while paired.
            LaunchedEffect(onboarded) {
                if (!onboarded) return@LaunchedEffect
                while (true) {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { Api(prefs.serverUrl).getMe(prefs.deviceToken) }.getOrElse { MeResult(false, 0, error = it.message) }
                    }
                    if (result.ok) {
                        Runtime.backendReachable.value = true
                        Runtime.pairingRevoked.value = false
                        val request = result.pendingRequest
                        val current = Runtime.screen.value
                        if (request != null && request.id.isNotBlank()) {
                            val ownedByCurrent = current.sessionId == request.id && current.phase in listOf(
                                ScreenPhase.AWAITING_CONSENT, ScreenPhase.ACTIVE, ScreenPhase.ENDED, ScreenPhase.ERROR,
                            )
                            if (!ownedByCurrent) {
                                Runtime.screen.value = ScreenUiState(
                                    ScreenPhase.REQUEST_PENDING, request.id,
                                    "Your family administrator asks to view this screen.",
                                )
                            }
                        } else {
                            when (current.phase) {
                                ScreenPhase.REQUEST_PENDING -> Runtime.screen.value = ScreenUiState()
                                ScreenPhase.AWAITING_CONSENT -> Runtime.screen.value = ScreenUiState(
                                    ScreenPhase.ENDED, current.sessionId,
                                    "The screen request expired or ended before sharing started.",
                                )
                                else -> {}
                            }
                        }
                    } else {
                        Runtime.backendReachable.value = false
                        if (result.httpCode == 401) Runtime.pairingRevoked.value = true
                    }
                    delay(3000)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
        // The user may have just returned from Android settings. Re-check and resume
        // location sharing when it is still enabled and permission is present.
        if (onboarded && sharingEnabled && hasFineLocation(this)) {
            runCatching { LocationTrackingService.start(this) }
        }
    }

    private fun setSharing(enabled: Boolean) {
        prefs.sharingEnabled = enabled
        sharingEnabled = enabled
        if (enabled) {
            if (!hasFineLocation(this)) {
                Runtime.location.value = Runtime.location.value.copy(lastError = "Allow location before turning sharing on.")
                prefs.sharingEnabled = false
                sharingEnabled = false
                return
            }
            Runtime.location.value = Runtime.location.value.copy(lastError = null, lastSentAt = prefs.lastSentAt.takeIf { it > 0 })
            runCatching { LocationTrackingService.start(this) }
        } else {
            LocationTrackingService.stop(this)
            Runtime.location.value = Runtime.location.value.copy(lastError = null)
        }
    }

    private fun restartLocationServiceSoon() {
        if (!sharingEnabled) return
        LocationTrackingService.stop(this)
        Handler(Looper.getMainLooper()).postDelayed({
            if (prefs.sharingEnabled && hasFineLocation(this)) {
                runCatching { LocationTrackingService.start(this) }
            }
        }, 700)
    }

    private fun acceptScreenRequest(sessionId: String) {
        Runtime.screen.value = ScreenUiState(
            ScreenPhase.AWAITING_CONSENT, sessionId,
            "Approve Android's screen-capture dialog to start sharing. Nothing is captured until you approve.",
        )
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { Api(prefs.serverUrl).acceptScreen(prefs.deviceToken, sessionId) }
                    .getOrElse { ApiResult(0, null, it.message) }
            }
            if (!result.ok) {
                Runtime.screen.value = ScreenUiState(
                    ScreenPhase.ERROR, sessionId,
                    result.error ?: "Could not accept the request. Ask your administrator to try again.",
                )
                return@launch
            }
            pendingConsentSessionId = sessionId
            try {
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                // Android always shows its own consent dialog here. We never bypass it.
                projectionLauncher.launch(manager.createScreenCaptureIntent())
            } catch (t: Throwable) {
                pendingConsentSessionId = null
                Runtime.screen.value = ScreenUiState(ScreenPhase.ERROR, sessionId, "This phone could not open Android's screen-capture dialog.")
                withContext(Dispatchers.IO) {
                    runCatching { Api(prefs.serverUrl).declineScreen(prefs.deviceToken, sessionId, "consent_dialog_failed") }
                }
            }
        }
    }

    private fun declineScreenRequest(sessionId: String) {
        Runtime.screen.value = ScreenUiState(ScreenPhase.ENDED, sessionId, "You declined the screen assistance request. Nothing is shared.")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { Api(prefs.serverUrl).declineScreen(prefs.deviceToken, sessionId, "declined_by_device") }
                    .getOrElse { ApiResult(0, null, it.message) }
            }
            if (!result.ok) {
                Runtime.screen.value = ScreenUiState(
                    ScreenPhase.ERROR, sessionId,
                    "Could not send your decline. Check the connection. The request will expire on its own.",
                )
            }
        }
    }

    private fun unpair() {
        LocationTrackingService.stop(this)
        ScreenShareService.stop(this)
        prefs.clearPairing()
        onboarded = false
        sharingEnabled = false
        Runtime.location.value = LocationUiState()
        Runtime.screen.value = ScreenUiState()
        Runtime.backendReachable.value = null
        Runtime.pairingRevoked.value = false
    }
}

internal fun hasFineLocation(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun hasBackgroundLocation(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

internal fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return power.isIgnoringBatteryOptimizations(context.packageName)
}

internal fun openAppDetails(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

internal fun requestBatteryExemption(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallback)
        }
    }
}
