package app.familymonitor.companion

import kotlinx.coroutines.flow.MutableStateFlow

enum class ScreenPhase { IDLE, REQUEST_PENDING, AWAITING_CONSENT, ACTIVE, ENDED, ERROR }

data class ScreenUiState(
    val phase: ScreenPhase = ScreenPhase.IDLE,
    val sessionId: String? = null,
    val message: String = "",
)

data class LocationSnapshot(
    val lat: Double,
    val lon: Double,
    val accuracyMeters: Double?,
    val timestamp: Long,
    val batteryPct: Int?,
    val charging: Boolean,
)

data class LocationUiState(
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyMeters: Double? = null,
    val timestamp: Long? = null,
    val lastSentAt: Long? = null,
    val lastError: String? = null,
    val batteryPct: Int? = null,
    val charging: Boolean = false,
)

/**
 * Process-local state shared by the foreground services and the Compose UI.
 * Nothing here is trusted by the server; it only drives what the UI shows.
 */
object Runtime {
    val location = MutableStateFlow(LocationUiState())
    val screen = MutableStateFlow(ScreenUiState())
    val backendReachable = MutableStateFlow<Boolean?>(null)
    val pairingRevoked = MutableStateFlow(false)
}

object Logic {
    /** A fix is stale when it is older than max(3 x interval, 2 minutes). */
    fun isStale(timestamp: Long?, intervalSec: Int, now: Long = System.currentTimeMillis()): Boolean {
        if (timestamp == null) return true
        val threshold = maxOf(intervalSec.coerceAtLeast(1) * 3L, 120L) * 1000L
        return now - timestamp > threshold
    }

    /** Accept only http(s) server URLs and return a normalized origin (no trailing slash). */
    fun normalizeServerUrl(raw: String): String? {
        val value = raw.trim().trimEnd('/')
        if (!value.startsWith("http://") && !value.startsWith("https://")) return null
        val hostPart = value.substringAfter("://")
        if (hostPart.isBlank() || hostPart.contains(" ")) return null
        return value
    }

    fun isPrivateOrLoopback(url: String): Boolean {
        val host = url.substringAfter("://").substringBefore("/").substringBefore(":").lowercase()
        return host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" || host.startsWith("192.168.") || host.startsWith("10.")
    }
}
