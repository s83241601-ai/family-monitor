package app.familymonitor.companion

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures this phone's screen only after Android's MediaProjection consent dialog
 * returned RESULT_OK. This follows the lifecycle used by RustDesk's Android client:
 * a mediaProjection foreground service, a registered MediaProjection.Callback, and
 * immediate shutdown when Android revokes the capture session.
 *
 * The capture consent is never treated as permanent. A new assistance request always
 * needs a new Android approval.
 */
class ScreenShareService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ending = AtomicBoolean(false)
    private lateinit var prefs: Prefs
    private lateinit var api: Api
    private var sessionId: String? = null
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: android.hardware.display.VirtualDisplay? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var webSocket: WebSocket? = null
    private var wsClient: OkHttpClient? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0
    private var lastFrameAt = 0L
    @Volatile private var wsOpen = false
    @Volatile private var closing = false
    @Volatile private var projectionActive = false

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        api = Api(prefs.serverUrl)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish("ended_by_device", "You stopped screen sharing.")
            return START_NOT_STICKY
        }
        val requestedSession = intent?.getStringExtra(EXTRA_SESSION_ID)
        if (requestedSession.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        sessionId = requestedSession

        // Android 14+ requires the mediaProjection foreground service to start before
        // getMediaProjection() is called. The mandatory notification stays visible.
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            finish("foreground_service_denied", "Android did not allow screen sharing to start.")
            return START_NOT_STICKY
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val resultData: Intent? = intent.getParcelableExtra(EXTRA_RESULT_DATA)
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            finish("permission_denied", "Screen capture was not approved. Nothing is shared.")
            return START_NOT_STICKY
        }

        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mediaProjection = manager.getMediaProjection(resultCode, resultData)
            if (mediaProjection == null) {
                finish("permission_denied", "Android did not provide a screen capture session.")
                return START_NOT_STICKY
            }
            projection = mediaProjection
            projectionActive = true
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    // Android revoked or the user stopped the capture (for example from
                    // the system status bar). Never keep streaming or silently restart.
                    projectionActive = false
                    finish("media_projection_stopped", "Android ended screen capture. Start a new assistance request to share again.")
                }
            }
            projectionCallback = callback
            mediaProjection.registerCallback(callback, mainHandler)
        } catch (t: Throwable) {
            finish("capture_failed", "Android rejected the screen capture session.")
            return START_NOT_STICKY
        }

        if (!startCapture()) {
            finish("capture_failed", "Could not start screen capture on this device.")
            return START_NOT_STICKY
        }
        Runtime.screen.value = ScreenUiState(
            ScreenPhase.ACTIVE, sessionId,
            "Screen sharing is active. Android shows a capture indicator while it runs.",
        )
        connectSocket()
        return START_NOT_STICKY
    }

    /** Returns true when the virtual display and frame reader are ready. */
    private fun startCapture(): Boolean {
        return try {
            val realWidth: Int
            val realHeight: Int
            val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                realWidth = bounds.width()
                realHeight = bounds.height()
            } else {
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(metrics)
                realWidth = metrics.widthPixels
                realHeight = metrics.heightPixels
            }
            if (realWidth <= 0 || realHeight <= 0) return false
            val width = minOf(720, realWidth).coerceAtLeast(2)
            val height = (realHeight.toLong() * width / realWidth).toInt().coerceAtLeast(2)
            val density = resources.displayMetrics.densityDpi

            val thread = HandlerThread("fm-screen-capture").also { it.start() }
            captureThread = thread
            val handler = Handler(thread.looper)
            captureHandler = handler

            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ r -> onImageAvailable(r, width, height) }, handler)

            val display = projection?.createVirtualDisplay(
                "FamilyMonitorScreen",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler,
            )
            virtualDisplay = display
            display != null
        } catch (t: Throwable) {
            false
        }
    }

    private fun onImageAvailable(reader: ImageReader, width: Int, height: Int) {
        val image = try { reader.acquireLatestImage() } catch (_: Throwable) { null } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            // About 1.2 frames per second is enough for assisted troubleshooting and
            // keeps battery and mobile-data use low.
            if (now - lastFrameAt < 800L) return
            val jpeg = imageToJpeg(image, width, height) ?: return
            lastFrameAt = now
            val socket = webSocket
            if (wsOpen && !closing && socket != null) {
                socket.send(jpeg.toByteString())
            }
        } catch (_: Throwable) {
            // A single bad frame must not stop the approved session.
        } finally {
            try { image.close() } catch (_: Throwable) {}
        }
    }

    private fun imageToJpeg(image: Image, width: Int, height: Int): ByteArray? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        buffer.rewind()
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0) return null
        val rowPadding = rowStride - pixelStride * width
        if (rowPadding < 0) return null
        val paddedWidth = width + rowPadding / pixelStride
        val bitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(buffer)
        val cropped = if (paddedWidth != width) Bitmap.createBitmap(bitmap, 0, 0, width, height) else bitmap
        return try {
            val out = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 55, out)
            out.toByteArray()
        } finally {
            if (cropped !== bitmap) cropped.recycle()
            bitmap.recycle()
        }
    }

    private fun connectSocket() {
        val id = sessionId ?: return
        if (closing || !projectionActive) return
        val httpBase = prefs.serverUrl.trim().trimEnd('/')
        val wsBase = when {
            httpBase.startsWith("https://") -> "wss://" + httpBase.removePrefix("https://")
            httpBase.startsWith("http://") -> "ws://" + httpBase.removePrefix("http://")
            else -> {
                finish("invalid_server", "The server address is not valid.")
                return
            }
        }
        val token = prefs.deviceToken
        if (token.isBlank()) {
            finish("not_paired", "This phone is no longer paired.")
            return
        }
        val encodedSession = URLEncoder.encode(id, "UTF-8")
        val encodedToken = URLEncoder.encode(token, "UTF-8")
        val url = "$wsBase/api/screen/stream?sessionId=$encodedSession&role=device&token=$encodedToken"
        val client = wsClient ?: OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build().also { wsClient = it }
        val request = Request.Builder().url(url).build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closing) { webSocket.close(1000, "closing"); return }
                wsOpen = true
                reconnectAttempts = 0
                Runtime.screen.value = ScreenUiState(
                    ScreenPhase.ACTIVE, id,
                    "Screen sharing is active. Android shows a capture indicator while it runs.",
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerText(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                // The device only uploads frames; downlink binary data is ignored.
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                wsOpen = false
                webSocket.close(code, null)
                if (closing) return
                when {
                    reason.contains("\"type\":\"ended\"") -> {
                        ending.set(true)
                        closing = true
                        Runtime.screen.value = ScreenUiState(ScreenPhase.ENDED, id, "The screen assistance session ended.")
                        stopSelf()
                    }
                    reason.contains("\"type\":\"error\"") -> finish("session_rejected", "The server rejected the screen session.")
                    code == 1008 -> finish("session_rejected", "The server rejected the screen session.")
                    else -> scheduleReconnect()
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                wsOpen = false
                if (!closing) scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                wsOpen = false
                if (closing) return
                val code = response?.code ?: 0
                if (code == 401 || code == 403 || code == 404 || code == 409 || code == 410) {
                    finish("session_rejected", "The server no longer accepts this screen session. It may have ended or the phone was unpaired.")
                } else {
                    scheduleReconnect()
                }
            }
        })
        webSocket = socket
    }

    private fun handleServerText(text: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (json.optString("type")) {
            "ended" -> {
                if (ending.compareAndSet(false, true)) {
                    closing = true
                    Runtime.screen.value = ScreenUiState(ScreenPhase.ENDED, sessionId, "The screen assistance session ended.")
                    stopSelf()
                }
            }
            "error" -> finish("session_rejected", json.optString("message").ifBlank { "The server rejected the screen session." })
        }
    }

    private fun scheduleReconnect() {
        if (closing || !projectionActive) return
        reconnectAttempts += 1
        val waitMs = minOf(10_000L, 2_000L * reconnectAttempts)
        Runtime.screen.value = ScreenUiState(
            ScreenPhase.ACTIVE, sessionId,
            "Stream reconnecting (${reconnectAttempts}). Keep this app open. Android screen consent is still valid for this session.",
        )
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(waitMs)
            if (!closing && projectionActive) connectSocket()
        }
    }

    /**
     * Ends the session once. Sends the end reason to the server, updates the UI, and
     * stops the foreground service. Repeated calls are ignored.
     */
    private fun finish(reason: String, uiMessage: String) {
        if (!ending.compareAndSet(false, true)) return
        closing = true
        wsOpen = false
        reconnectJob?.cancel()
        val id = sessionId
        Runtime.screen.value = ScreenUiState(ScreenPhase.ENDED, id, uiMessage)
        if (id.isNullOrBlank()) {
            stopSelf()
            return
        }
        val token = prefs.deviceToken
        scope.launch {
            runCatching { api.endScreen(token, id, reason) }
            withContext(Dispatchers.Main) { stopSelf() }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(this, 10, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = Intent(this, ScreenShareService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 11, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Screen sharing is active")
            .setContentText("Android is showing your screen to the paired administrator. Tap to stop.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openPending)
            .addAction(0, "Stop sharing", stopPending)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(CHANNEL_ID, "Screen sharing", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while an approved screen assistance session is active."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        closing = true
        wsOpen = false
        reconnectJob?.cancel()
        val wasEnding = ending.get()
        val id = sessionId
        val token = prefs.deviceToken
        runCatching { webSocket?.close(1000, "service_stopped") }
        webSocket = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        imageReader?.setOnImageAvailableListener(null, null)
        runCatching { imageReader?.close() }
        imageReader = null
        projectionCallback?.let { callback -> runCatching { projection?.unregisterCallback(callback) } }
        projectionCallback = null
        runCatching { projection?.stop() }
        projection = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        if (!wasEnding && !id.isNullOrBlank() && token.isNotBlank()) {
            // The system stopped the service without going through finish(). Best-effort
            // close so the family member is not shown a stale "active" session.
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { api.endScreen(token, id, "service_stopped") }
            }
        }
        scope.cancel()
        @Suppress("DEPRECATION")
        stopForeground(true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "family_monitor_screen"
        const val NOTIFICATION_ID = 4202
        const val ACTION_START = "app.familymonitor.companion.action.START_SCREEN"
        const val ACTION_STOP = "app.familymonitor.companion.action.STOP_SCREEN"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun start(context: Context, sessionId: String, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(Intent(context, ScreenShareService::class.java).setAction(ACTION_STOP))
            }
        }
    }
}
