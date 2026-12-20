package app.familymonitor.admin

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// ---------- models ----------

data class AdminUser(val id: String, val name: String, val email: String, val role: String)

data class DeviceLocation(val lat: Double, val lon: Double, val accuracyMeters: Double?, val ts: String?)

data class ScreenSession(
    val id: String,
    val deviceId: String,
    val status: String,
    val requestedAt: String?,
    val acceptedAt: String?,
    val startedAt: String?,
    val endedAt: String?,
    val endedBy: String?,
    val reason: String?,
    val expiresAt: String?,
)

data class Device(
    val id: String,
    val name: String,
    val model: String?,
    val appVersion: String?,
    val online: Boolean,
    val stale: Boolean,
    val sharingEnabled: Boolean,
    val batteryPct: Double?,
    val charging: Boolean?,
    val lastSeen: String?,
    val lastLocationAt: String?,
    val lastUpdate: String?,
    val location: DeviceLocation?,
    val intervalSec: Int,
    val retentionDays: Int,
    val staleAfterSec: Int,
    val screenSession: ScreenSession?,
)

data class LocationPoint(
    val lat: Double,
    val lon: Double,
    val accuracyMeters: Double?,
    val batteryPct: Double?,
    val ts: String?,
)

data class AlertItem(
    val id: String,
    val deviceId: String?,
    val deviceName: String?,
    val type: String,
    val title: String,
    val body: String,
    val createdAt: String?,
    val read: Boolean,
)

data class HttpResult(val code: Int, val json: JSONObject?, val error: String?) {
    val ok: Boolean get() = code in 200..299
}

data class SessionResponse(val ok: Boolean, val accessToken: String, val refreshToken: String, val user: AdminUser?, val error: String?)

data class SimpleResult(val ok: Boolean, val code: Int, val error: String?)

// ---------- JSON helpers ----------

internal fun JSONObject.str(key: String): String? = if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

internal fun JSONObject.dbl(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val value = optDouble(key, Double.NaN)
    return if (value.isFinite()) value else null
}

internal fun JSONObject.bool(key: String): Boolean? = if (!has(key) || isNull(key)) null else optBoolean(key)

internal fun JSONObject.parseUser(): AdminUser? {
    val id = str("id") ?: return null
    return AdminUser(id, str("name") ?: "Administrator", str("email") ?: "", str("role") ?: "admin")
}

internal fun JSONObject.parseSession(): ScreenSession? {
    val id = str("id") ?: return null
    return ScreenSession(
        id = id, deviceId = str("deviceId") ?: "", status = str("status") ?: "unknown",
        requestedAt = str("requestedAt"), acceptedAt = str("acceptedAt"), startedAt = str("startedAt"),
        endedAt = str("endedAt"), endedBy = str("endedBy"), reason = str("reason"), expiresAt = str("expiresAt"),
    )
}

internal fun JSONObject.parseDevice(): Device? {
    val id = str("id") ?: return null
    val loc = optJSONObject("location")?.let { l ->
        DeviceLocation(l.optDouble("lat"), l.optDouble("lon"), l.dbl("accuracyMeters"), l.str("ts"))
    }
    return Device(
        id = id, name = str("name") ?: "Family device", model = str("model"), appVersion = str("appVersion"),
        online = optBoolean("online"), stale = optBoolean("stale"), sharingEnabled = optBoolean("sharingEnabled"),
        batteryPct = dbl("batteryPct"), charging = bool("charging"), lastSeen = str("lastSeen"),
        lastLocationAt = str("lastLocationAt"), lastUpdate = str("lastUpdate"), location = loc,
        intervalSec = optInt("intervalSec", 30), retentionDays = optInt("retentionDays", 30),
        staleAfterSec = optInt("staleAfterSec", 120), screenSession = optJSONObject("screenSession")?.parseSession(),
    )
}

internal fun JSONObject.parseAlert(): AlertItem? {
    val id = str("id") ?: return null
    return AlertItem(
        id = id, deviceId = str("deviceId"), deviceName = str("deviceName"), type = str("type") ?: "alert",
        title = str("title") ?: "Alert", body = str("body") ?: "", createdAt = str("createdAt"), read = optBoolean("read"),
    )
}

// ---------- API client ----------

class AdminApi(private val prefs: AdminPrefs) {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS).build()

    @Volatile private var serverUrl: String = prefs.serverUrl.trim().trimEnd('/')

    fun setServerUrl(url: String) {
        serverUrl = url.trim().trimEnd('/')
        prefs.serverUrl = serverUrl
    }

    fun currentServerUrl(): String = serverUrl

    private fun execute(method: String, path: String, body: JSONObject? = null, token: String? = null, basic: Boolean = false): HttpResult {
        return try {
            val builder = Request.Builder().url(serverUrl + path)
            if (!token.isNullOrBlank()) builder.header("Authorization", "Bearer $token")
            val requestBody = body?.toString()?.toRequestBody(jsonType)
            when (method) {
                "POST" -> builder.post(requestBody ?: "{}".toRequestBody(jsonType))
                "PATCH" -> builder.patch(requestBody ?: "{}".toRequestBody(jsonType))
                else -> builder.get()
            }
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val json = runCatching { if (text.isNotBlank()) JSONObject(text) else null }.getOrNull()
                val error = if (response.isSuccessful) null
                else when (response.code) {
                    401 -> json?.str("error") ?: "Authentication failed."
                    404 -> json?.str("error") ?: "Not found."
                    else -> json?.str("error") ?: "Server returned ${response.code}."
                }
                HttpResult(response.code, json, error)
            }
        } catch (t: Throwable) {
            HttpResult(0, null, t.message ?: "Cannot reach the server.")
        }
    }

    private fun sessionFrom(result: HttpResult): SessionResponse {
        if (!result.ok) return SessionResponse(false, "", "", null, result.error ?: "Request failed.")
        val json = result.json
        val access = json?.str("accessToken")
        val refresh = json?.str("refreshToken")
        if (access.isNullOrBlank() || refresh.isNullOrBlank()) return SessionResponse(false, "", "", null, "Server returned an incomplete session.")
        return SessionResponse(true, access, refresh, json.optJSONObject("user")?.parseUser(), null)
    }

    fun login(email: String, password: String): SessionResponse =
        sessionFrom(execute("POST", "/api/auth/login", JSONObject().put("email", email).put("password", password)))

    fun setup(name: String, email: String, password: String): SessionResponse =
        sessionFrom(execute("POST", "/api/auth/setup", JSONObject().put("name", name).put("email", email).put("password", password)))

    @Synchronized
    private fun refreshTokens(): Boolean {
        val refresh = prefs.refreshToken
        if (refresh.isBlank()) return false
        val result = execute("POST", "/api/auth/refresh", JSONObject().put("refreshToken", refresh))
        val access = result.json?.str("accessToken")
        val nextRefresh = result.json?.str("refreshToken")
        if (!result.ok || access.isNullOrBlank() || nextRefresh.isNullOrBlank()) return false
        prefs.saveTokens(access, nextRefresh)
        return true
    }

    private fun authorized(method: String, path: String, body: JSONObject? = null, retry: Boolean = true): HttpResult {
        val first = execute(method, path, body, prefs.accessToken)
        if (first.code == 401 && retry && refreshTokens()) {
            return authorized(method, path, body, retry = false)
        }
        return first
    }

    fun me(): HttpResult = authorized("GET", "/api/auth/me")

    fun logout() {
        val refresh = prefs.refreshToken
        if (refresh.isNotBlank()) execute("POST", "/api/auth/logout", JSONObject().put("refreshToken", refresh))
    }

    fun listDevices(): HttpResult = authorized("GET", "/api/devices")

    fun listNotifications(): HttpResult = authorized("GET", "/api/notifications")

    fun markRead(id: String): HttpResult = authorized("POST", "/api/notifications/$id/read", JSONObject())

    fun markAllRead(): HttpResult = authorized("POST", "/api/notifications/read-all", JSONObject())

    fun history(deviceId: String, hours: Int): HttpResult =
        authorized("GET", "/api/devices/$deviceId/locations?hours=$hours&limit=1000")

    fun getScreen(deviceId: String): HttpResult = authorized("GET", "/api/devices/$deviceId/screen")

    fun requestScreen(deviceId: String): HttpResult = authorized("POST", "/api/devices/$deviceId/screen/request", JSONObject())

    fun endScreen(deviceId: String): HttpResult = authorized("POST", "/api/devices/$deviceId/screen/end", JSONObject())

    fun changePassword(currentPassword: String, newPassword: String): HttpResult =
        authorized("POST", "/api/auth/change-password", JSONObject().put("currentPassword", currentPassword).put("newPassword", newPassword))

    /** WebSocket URL. The server accepts the short-lived access token as a query parameter. */
    fun screenStreamUrl(sessionId: String): String? {
        val base = when {
            serverUrl.startsWith("https://") -> "wss://" + serverUrl.removePrefix("https://")
            serverUrl.startsWith("http://") -> "ws://" + serverUrl.removePrefix("http://")
            else -> return null
        }
        val token = prefs.accessToken
        if (token.isBlank()) return null
        return "$base/api/screen/stream?sessionId=$sessionId&role=admin&token=$token"
    }

    fun parseAlerts(result: HttpResult): List<AlertItem> {
        val array: JSONArray = result.json?.optJSONArray("notifications") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.parseAlert() }
    }

    fun parseDevices(result: HttpResult): List<Device> {
        val array: JSONArray = result.json?.optJSONArray("devices") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.parseDevice() }
    }

    fun parseHistory(result: HttpResult): Pair<List<LocationPoint>, Double?> {
        val array: JSONArray = result.json?.optJSONArray("points") ?: return emptyList<LocationPoint>() to null
        val points = (0 until array.length()).mapNotNull { index ->
            val p = array.optJSONObject(index) ?: return@mapNotNull null
            LocationPoint(p.optDouble("lat"), p.optDouble("lon"), p.dbl("accuracyMeters"), p.dbl("batteryPct"), p.str("ts"))
        }
        return points to result.json?.dbl("batteryPct")
    }
}

object AdminLogic {
    fun normalizeServerUrl(raw: String): String? {
        val value = raw.trim().trimEnd('/')
        if (!value.startsWith("http://") && !value.startsWith("https://")) return null
        val host = value.substringAfter("://")
        if (host.isBlank() || host.contains(" ")) return null
        return value
    }

    fun screenStatusLabel(status: String): String = when (status) {
        "pending" -> "Waiting for the family phone to accept"
        "accepted" -> "Accepted — waiting for Android screen consent / stream"
        "active" -> "Screen sharing is active"
        "ended" -> "Session ended"
        "declined" -> "Declined on the family phone"
        "expired" -> "Request expired"
        "revoked" -> "Stopped because the device was revoked"
        else -> status
    }

    fun deviceStatusLabel(device: Device): String = when {
        !device.sharingEnabled -> "Sharing paused"
        device.stale -> if (device.online) "Location stale" else "Offline · stale"
        device.online -> "Online"
        else -> "Offline"
    }
}
