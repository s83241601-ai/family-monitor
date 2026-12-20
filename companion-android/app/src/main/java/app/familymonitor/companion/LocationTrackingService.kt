package app.familymonitor.companion

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class LocationTrackingService : Service(), LocationListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: Prefs
    private lateinit var api: Api
    private lateinit var locationManager: LocationManager
    private lateinit var connectivity: ConnectivityManager
    private var latest: LocationSnapshot? = null
    private var lastFixTime = 0L
    private var sendJob: Job? = null
    private var retryJob: Job? = null
    private var retryDelayMs = 5_000L
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var tracking = false

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        api = Api(prefs.serverUrl)
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        connectivity = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.sharingEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        // Must become a foreground service quickly. The notification is always visible
        // while location sharing runs; the app never hides it.
        try {
            val notification = buildNotification("Location sharing is on", "Sharing this phone's location with your family administrator.")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Runtime.location.value = Runtime.location.value.copy(lastError = "Android did not allow the location service to start: ${t.message ?: "permission missing"}")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!prefs.isPaired() || !prefs.sharingEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!hasForegroundLocationPermission()) {
            Runtime.location.value = Runtime.location.value.copy(lastError = "Location permission is missing. Open the app and allow location access.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!tracking) startTracking()
        return START_STICKY
    }

    private fun hasForegroundLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @Suppress("MissingPermission")
    private fun startTracking() {
        tracking = true
        val intervalMs = prefs.intervalSec * 1000L
        var registered = false
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (locationManager.isProviderEnabled(provider)) {
                    locationManager.requestLocationUpdates(provider, intervalMs, 0f, this, Looper.getMainLooper())
                    registered = true
                }
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
        }
        if (!registered) {
            Runtime.location.value = Runtime.location.value.copy(lastError = "Location services are off. Turn on phone location so updates can resume.")
        }
        // Show a known fix immediately after a restart, then let live updates replace it.
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                locationManager.getLastKnownLocation(provider)?.let { onLocationChanged(it) }
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Data returned: retry the latest fix at once.
                scope.launch {
                    retryDelayMs = 5_000L
                    latest?.let { sendSnapshot(it) }
                }
            }
        }
        networkCallback = callback
        try {
            connectivity.registerDefaultNetworkCallback(callback)
        } catch (_: Throwable) {
            networkCallback = null
        }
    }

    override fun onLocationChanged(location: Location) {
        if (location.time < lastFixTime) return
        lastFixTime = location.time
        val snapshot = LocationSnapshot(
            lat = location.latitude,
            lon = location.longitude,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            timestamp = System.currentTimeMillis(),
            batteryPct = readBatteryPercent(),
            charging = isCharging(),
        )
        latest = snapshot
        Runtime.location.value = LocationUiState(
            lat = snapshot.lat,
            lon = snapshot.lon,
            accuracyMeters = snapshot.accuracyMeters,
            timestamp = snapshot.timestamp,
            lastSentAt = Runtime.location.value.lastSentAt ?: prefs.lastSentAt.takeIf { it > 0 },
            lastError = null,
            batteryPct = snapshot.batteryPct,
            charging = snapshot.charging,
        )
        scope.launch { sendSnapshot(snapshot) }
    }

    private fun sendSnapshot(snapshot: LocationSnapshot) {
        sendJob?.cancel()
        sendJob = scope.launch {
            val result = api.sendLocation(prefs.deviceToken, snapshot, prefs.intervalSec, prefs.retentionDays)
            if (result.ok) {
                val now = System.currentTimeMillis()
                prefs.lastSentAt = now
                retryDelayMs = 5_000L
                retryJob?.cancel()
                Runtime.location.value = Runtime.location.value.copy(lastSentAt = now, lastError = null)
                Runtime.backendReachable.value = true
            } else {
                Runtime.backendReachable.value = false
                Runtime.location.value = Runtime.location.value.copy(
                    lastError = if (result.httpCode == 401) "Pairing revoked. Ask your administrator for a new code." else "Update not sent yet. Will retry: ${result.error ?: "network error"}",
                )
                if (result.httpCode == 401) {
                    // Pairing was revoked. Stop reporting; do not retry with a dead token.
                    prefs.sharingEnabled = false
                    stopSelf()
                    return@launch
                }
                scheduleRetry()
            }
        }
    }

    private fun scheduleRetry() {
        if (!tracking) return
        val snapshot = latest ?: return
        retryJob?.cancel()
        val wait = retryDelayMs
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
        retryJob = scope.launch {
            delay(wait)
            if (tracking) sendSnapshot(snapshot)
        }
    }

    private fun readBatteryPercent(): Int? = try {
        val manager = getSystemService(BATTERY_SERVICE) as BatteryManager
        manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
    } catch (_: Throwable) {
        null
    }

    private fun isCharging(): Boolean = try {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    } catch (_: Throwable) {
        false
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = Intent(this, LocationTrackingService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(0, "Stop sharing", stopPending)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(CHANNEL_ID, "Location sharing", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while this phone shares its location with the paired administrator."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onProviderEnabled(provider: String) {}

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderDisabled(provider: String) {
        Runtime.location.value = Runtime.location.value.copy(lastError = "Location provider turned off. Waiting for location to be enabled.")
    }

    override fun onDestroy() {
        tracking = false
        try { locationManager.removeUpdates(this) } catch (_: Throwable) {}
        networkCallback?.let { try { connectivity.unregisterNetworkCallback(it) } catch (_: Throwable) {} }
        retryJob?.cancel()
        sendJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "family_monitor_location"
        const val NOTIFICATION_ID = 4201
        const val ACTION_STOP = "app.familymonitor.companion.action.STOP_LOCATION"

        fun start(context: Context) {
            val intent = Intent(context, LocationTrackingService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LocationTrackingService::class.java))
        }
    }
}
