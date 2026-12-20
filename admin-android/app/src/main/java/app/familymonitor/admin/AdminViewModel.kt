package app.familymonitor.admin

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class AdminState(
    val ready: Boolean = false,
    val loggedIn: Boolean = false,
    val busy: Boolean = false,
    val actionBusy: Boolean = false,
    val user: AdminUser? = null,
    val serverUrl: String = "",
    val devices: List<Device> = emptyList(),
    val alerts: List<AlertItem> = emptyList(),
    val selectedDeviceId: String? = null,
    val screen: ScreenSession? = null,
    val history: List<LocationPoint> = emptyList(),
    val historyHours: Int = 24,
    val historyLoading: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

class AdminViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = AdminPrefs(application)
    private val api = AdminApi(prefs)
    private val _state = MutableStateFlow(AdminState(serverUrl = prefs.serverUrl))
    val state: StateFlow<AdminState> = _state.asStateFlow()
    private var pollJob: Job? = null
    private var seenAlertIds: Set<String>? = null
    private val refreshMutex = Mutex()

    init {
        createAlertChannel()
        viewModelScope.launch { bootstrap() }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private suspend fun bootstrap() {
        if (!prefs.hasSession()) {
            _state.update { it.copy(ready = true, serverUrl = prefs.serverUrl) }
            return
        }
        api.setServerUrl(prefs.serverUrl)
        val result = io { api.me() }
        val user = result.json?.optJSONObject("user")?.parseUser()
        when {
            result.ok && user != null -> {
                _state.update { it.copy(ready = true, loggedIn = true, user = user, serverUrl = prefs.serverUrl) }
                startPolling()
            }
            result.code == 0 -> {
                // Keep the saved session and retry when the server is reachable.
                val cached = AdminUser("", prefs.userName.ifBlank { "Administrator" }, prefs.userEmail, prefs.userRole)
                _state.update {
                    it.copy(ready = true, loggedIn = true, user = cached, serverUrl = prefs.serverUrl, error = "Cannot reach the server. Will retry.")
                }
                startPolling()
            }
            else -> {
                prefs.clearSession()
                _state.update {
                    it.copy(
                        ready = true, loggedIn = false, serverUrl = prefs.serverUrl,
                        error = if (result.code == 401) "Your session expired. Sign in again." else result.error,
                    )
                }
            }
        }
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                refreshNow()
                delay(4000)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private suspend fun sessionExpired() {
        stopPolling()
        prefs.clearSession()
        seenAlertIds = null
        _state.value = AdminState(ready = true, loggedIn = false, serverUrl = prefs.serverUrl, error = "Your session expired. Sign in again.")
    }

    suspend fun refreshNow() {
        if (!_state.value.loggedIn) return
        refreshMutex.withLock {
            val deviceResult = io { api.listDevices() }
            if (deviceResult.code == 401) { sessionExpired(); return }
            if (!deviceResult.ok) {
                _state.update { it.copy(error = deviceResult.error ?: "Could not refresh devices.") }
                return
            }
            val devices = api.parseDevices(deviceResult)
            val alertResult = io { api.listNotifications() }
            if (alertResult.code == 401) { sessionExpired(); return }
            val alerts = if (alertResult.ok) api.parseAlerts(alertResult) else _state.value.alerts
            if (alertResult.ok) notifyNewAlerts(alerts)
            val selected = _state.value.selectedDeviceId
            val selectedStillExists = selected != null && devices.any { it.id == selected }
            _state.update {
                it.copy(
                    devices = devices, alerts = alerts,
                    selectedDeviceId = if (selectedStillExists) selected else null,
                    screen = if (selectedStillExists) it.screen else null,
                    history = if (selectedStillExists) it.history else emptyList(),
                    error = if (alertResult.ok) null else alertResult.error,
                )
            }
            if (selectedStillExists) loadScreenFor(selected!!)
        }
    }

    fun refreshSelected() {
        if (_state.value.selectedDeviceId == null) return
        viewModelScope.launch {
            refreshNow()
            val selected = _state.value.selectedDeviceId ?: return@launch
            loadHistoryFor(selected, _state.value.historyHours)
        }
    }

    fun login(serverUrlRaw: String, email: String, password: String) {
        viewModelScope.launch {
            val normalized = AdminLogic.normalizeServerUrl(serverUrlRaw)
            if (normalized == null) {
                _state.update { it.copy(error = "Enter a server address that starts with http:// or https://.") }
                return@launch
            }
            _state.update { it.copy(busy = true, error = null, notice = null) }
            api.setServerUrl(normalized)
            val result = io { api.login(email.trim(), password) }
            if (result.ok && result.user != null && result.accessToken.isNotBlank()) {
                prefs.saveTokens(result.accessToken, result.refreshToken)
                prefs.saveUser(result.user.name, result.user.email, result.user.role)
                seenAlertIds = null
                _state.update {
                    it.copy(busy = false, loggedIn = true, user = result.user, serverUrl = normalized, error = null, notice = null)
                }
                startPolling()
            } else {
                _state.update { it.copy(busy = false, error = result.error ?: "Sign in failed.") }
            }
        }
    }

    fun setup(name: String, email: String, password: String, serverUrlRaw: String) {
        viewModelScope.launch {
            val normalized = AdminLogic.normalizeServerUrl(serverUrlRaw)
            if (normalized == null) {
                _state.update { it.copy(error = "Enter a server address that starts with http:// or https://.") }
                return@launch
            }
            _state.update { it.copy(busy = true, error = null, notice = null) }
            api.setServerUrl(normalized)
            val result = io { api.setup(name.trim(), email.trim(), password) }
            if (result.ok && result.user != null && result.accessToken.isNotBlank()) {
                prefs.saveTokens(result.accessToken, result.refreshToken)
                prefs.saveUser(result.user.name, result.user.email, result.user.role)
                seenAlertIds = null
                _state.update {
                    it.copy(busy = false, loggedIn = true, user = result.user, serverUrl = normalized, error = null, notice = null)
                }
                startPolling()
            } else {
                _state.update { it.copy(busy = false, error = result.error ?: "Setup failed.") }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            stopPolling()
            io { runCatching { api.logout() } }
            prefs.clearSession()
            seenAlertIds = null
            _state.value = AdminState(ready = true, loggedIn = false, serverUrl = prefs.serverUrl)
        }
    }

    fun refresh() {
        viewModelScope.launch { refreshNow() }
    }

    fun screenStreamUrl(sessionId: String): String? = api.screenStreamUrl(sessionId)

    fun selectDevice(deviceId: String) {
        _state.update {
            it.copy(selectedDeviceId = deviceId, screen = null, history = emptyList(), historyHours = 24, notice = null, error = null)
        }
        viewModelScope.launch {
            loadScreenFor(deviceId)
            loadHistoryFor(deviceId, 24)
        }
    }

    fun clearSelected() {
        _state.update { it.copy(selectedDeviceId = null, screen = null, history = emptyList(), historyLoading = false) }
    }

    fun setHistoryHours(hours: Int) {
        val deviceId = _state.value.selectedDeviceId ?: return
        _state.update { it.copy(historyHours = hours) }
        viewModelScope.launch { loadHistoryFor(deviceId, hours) }
    }

    private suspend fun loadScreenFor(deviceId: String) {
        val result = io { api.getScreen(deviceId) }
        if (result.code == 401) { sessionExpired(); return }
        if (result.ok && _state.value.selectedDeviceId == deviceId) {
            val session = result.json?.optJSONObject("session")?.parseSession()
            _state.update { it.copy(screen = session) }
        }
    }

    private suspend fun loadHistoryFor(deviceId: String, hours: Int) {
        _state.update { it.copy(historyLoading = true) }
        val result = io { api.history(deviceId, hours) }
        if (result.code == 401) { sessionExpired(); return }
        val points = if (result.ok) api.parseHistory(result).first else emptyList()
        if (_state.value.selectedDeviceId == deviceId) {
            _state.update {
                it.copy(
                    history = points, historyLoading = false,
                    error = if (result.ok) it.error else result.error ?: "Could not load history.",
                )
            }
        }
    }

    fun requestScreen() {
        val deviceId = _state.value.selectedDeviceId ?: return
        viewModelScope.launch {
            _state.update { it.copy(actionBusy = true, error = null, notice = null) }
            val result = io { api.requestScreen(deviceId) }
            if (result.code == 401) { sessionExpired(); return@launch }
            if (result.ok) {
                val session = result.json?.optJSONObject("session")?.parseSession()
                _state.update { it.copy(screen = session, actionBusy = false, notice = "Screen request sent. It expires if the family phone does not answer.") }
                refreshNow()
            } else {
                _state.update { it.copy(actionBusy = false, error = result.error ?: "Could not request screen assistance.") }
            }
        }
    }

    fun endScreen() {
        val deviceId = _state.value.selectedDeviceId ?: return
        viewModelScope.launch {
            _state.update { it.copy(actionBusy = true, error = null, notice = null) }
            val result = io { api.endScreen(deviceId) }
            if (result.code == 401) { sessionExpired(); return@launch }
            if (result.ok) {
                val session = result.json?.optJSONObject("session")?.parseSession()
                _state.update { it.copy(screen = session, actionBusy = false, notice = "Screen session ended.") }
                refreshNow()
            } else {
                _state.update { it.copy(actionBusy = false, error = result.error ?: "Could not end the screen session.") }
            }
        }
    }

    fun markRead(alertId: String) {
        viewModelScope.launch {
            val result = io { api.markRead(alertId) }
            if (result.code == 401) { sessionExpired(); return@launch }
            refreshNow()
        }
    }

    fun markAllRead() {
        viewModelScope.launch {
            val result = io { api.markAllRead() }
            if (result.code == 401) { sessionExpired(); return@launch }
            refreshNow()
        }
    }

    fun changePassword(current: String, newPassword: String) {
        viewModelScope.launch {
            _state.update { it.copy(actionBusy = true, error = null, notice = null) }
            val result = io { api.changePassword(current, newPassword) }
            if (result.ok) {
                _state.update {
                    it.copy(actionBusy = false, notice = result.json?.str("message") ?: "Password changed.")
                }
            } else {
                _state.update { it.copy(actionBusy = false, error = result.error ?: "Could not change the password.") }
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(error = null, notice = null) }
    }

    private fun createAlertChannel() {
        val manager = getApplication<Application>().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(ALERT_CHANNEL_ID, "Family Monitor alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Device, location and screen assistance alerts. Duplicate alerts are suppressed by the server."
        }
        manager.createNotificationChannel(channel)
    }

    private fun notifyNewAlerts(alerts: List<AlertItem>) {
        val unread = alerts.filter { !it.read }
        val seen = seenAlertIds
        if (seen == null) {
            // The first load after sign-in is the baseline. Only later alerts ring.
            seenAlertIds = unread.map { it.id }.toSet()
            return
        }
        val fresh = unread.filter { it.id !in seen }
        seenAlertIds = seen + fresh.map { it.id }
        if (fresh.isEmpty()) return
        val context = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        for (alert in fresh.take(5)) {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pending = PendingIntent.getActivity(context, alert.id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(alert.title)
                .setContentText(alert.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(alert.body))
                .setAutoCancel(true)
                .setContentIntent(pending)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            runCatching { manager.notify(alert.id.hashCode(), notification) }
        }
    }

    companion object {
        const val ALERT_CHANNEL_ID = "family_monitor_admin_alerts"
    }
}
