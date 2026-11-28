package dev.aether.control

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.aether.control.net.HostAction
import dev.aether.control.net.HostApi
import dev.aether.control.net.HostStats
import dev.aether.control.net.ProcRow
import dev.aether.control.net.RelayApi
import dev.aether.control.net.RelayDevice
import dev.aether.control.net.RelayCommand
import dev.aether.control.net.StatsParser
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class Mode { LAN, CLOUD }

data class CommandEntry(
    val id: String,
    val action: String,
    val label: String,
    val status: String,
    val output: String,
    val at: Long,
)

data class ResultSheet(
    val title: String,
    val body: String,
    val ok: Boolean,
)

data class ControlState(
    val mode: Mode = Mode.LAN,
    val host: String = "",
    val port: String = "7777",
    val token: String = "",
    val cloudUrl: String = "https://aether-control-cloud-2lt50m-preview.freebuff.site",
    val cloudKey: String = "",
    val workspace: String = "",
    val devices: List<RelayDevice> = emptyList(),
    val deviceId: String? = null,
    val connected: Boolean = false,
    val busy: Boolean = false,
    val stats: HostStats = HostStats.Empty,
    val actions: List<HostAction> = emptyList(),
    val processes: List<ProcRow> = emptyList(),
    val cpuHistory: List<Float> = emptyList(),
    val history: List<CommandEntry> = emptyList(),
    val error: String? = null,
    val result: ResultSheet? = null,
    // Straight from versionName in build.gradle.kts, so the check can't lie
    // after a bump.
    val appVersion: String = BuildConfig.VERSION_NAME,
    val update: String? = null,
    val checkingUpdate: Boolean = false,
    val runningAction: String? = null,
    val page: Int = 0,
    val accent: String = "Aurora",
    val animations: Boolean = true,
    /** A process waiting on the user's confirmation before it is signalled. */
    val pendingKill: ProcRow? = null,
)

class ControlViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("aether_control", Context.MODE_PRIVATE)
    private val api = HostApi()
    private val relay = RelayApi()

    private val _state = MutableStateFlow(
        ControlState(
            mode = runCatching { Mode.valueOf(prefs.getString("mode", "LAN")!!) }.getOrDefault(Mode.LAN),
            host = prefs.getString("host", "").orEmpty(),
            port = prefs.getString("port", "7777").orEmpty(),
            token = prefs.getString("token", "").orEmpty(),
            cloudUrl = prefs.getString("cloudUrl", null)
                ?: "https://aether-control-cloud-2lt50m-preview.freebuff.site",
            cloudKey = prefs.getString("cloudKey", "").orEmpty(),
            deviceId = prefs.getString("deviceId", null),
            accent = prefs.getString("accent", "Aurora") ?: "Aurora",
            animations = prefs.getBoolean("animations", true),
        ),
    )
    val state = _state.asStateFlow()

    private var pollJob: Job? = null
    private var pendingCommand: String? = null
    private var catalogJson = ""

    /* ------------------------------------------------------------ editing */

    fun setMode(mode: Mode) {
        disconnect()
        _state.update { it.copy(mode = mode, error = null) }
        prefs.edit().putString("mode", mode.name).apply()
    }

    fun setHost(value: String) = _state.update { it.copy(host = value, error = null) }

    fun setPort(value: String) =
        _state.update { it.copy(port = value.filter { c -> c.isDigit() }, error = null) }

    fun setToken(value: String) = _state.update { it.copy(token = value.trim(), error = null) }

    fun setCloudUrl(value: String) = _state.update { it.copy(cloudUrl = value.trim(), error = null) }

    fun setCloudKey(value: String) = _state.update { it.copy(cloudKey = value.trim(), error = null) }

    fun setPage(page: Int) = _state.update { it.copy(page = page) }

    fun setAccent(name: String) {
        _state.update { it.copy(accent = name) }
        prefs.edit().putString("accent", name).apply()
    }

    fun setAnimations(enabled: Boolean) {
        _state.update { it.copy(animations = enabled) }
        prefs.edit().putBoolean("animations", enabled).apply()
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    fun clearResult() = _state.update { it.copy(result = null) }

    fun selectDevice(id: String) {
        _state.update { it.copy(deviceId = id) }
        prefs.edit().putString("deviceId", id).apply()
        refresh()
    }

    /** Re-poll immediately instead of waiting for the next tick. */
    fun refresh() {
        if (!_state.value.connected) return
        pollJob?.cancel()
        startPolling()
    }

    /* ----------------------------------------------------------- connect */

    fun connect() {
        val snapshot = _state.value
        if (snapshot.busy) return

        if (snapshot.mode == Mode.LAN) {
            if (snapshot.host.isBlank() || snapshot.token.isBlank()) {
                _state.update { it.copy(error = "Enter the host address and pairing token.") }
                return
            }
        } else {
            if (snapshot.cloudKey.isBlank()) {
                _state.update { it.copy(error = "Paste the workspace API key from the web panel.") }
                return
            }
        }

        _state.update { it.copy(busy = true, error = null) }

        viewModelScope.launch {
            try {
                if (snapshot.mode == Mode.LAN) {
                    val base = lanBase(snapshot)
                    val stats = api.stats(base, snapshot.token)
                    val actions = api.actions(base, snapshot.token).ifEmpty { stats.actions }
                    prefs.edit()
                        .putString("host", snapshot.host.trim())
                        .putString("port", snapshot.port.trim())
                        .putString("token", snapshot.token)
                        .apply()
                    _state.update {
                        it.copy(
                            busy = false,
                            connected = true,
                            stats = stats,
                            actions = actions,
                            error = null,
                            cpuHistory = listOf(stats.cpuPercent),
                        )
                    }
                } else {
                    val workspace = relay.verify(snapshot.cloudUrl, snapshot.cloudKey)
                    val devices = relay.devices(snapshot.cloudUrl, snapshot.cloudKey)
                    if (devices.isEmpty()) {
                        // verify() succeeded, so the key is good — there is just no
                        // host dialling in yet. Refusing to connect here forced a
                        // re-pair once the agent started; staying connected lets the
                        // poll pick the machine up on its own.
                        prefs.edit()
                            .putString("cloudUrl", snapshot.cloudUrl)
                            .putString("cloudKey", snapshot.cloudKey)
                            .remove("deviceId")
                            .apply()
                        _state.update {
                            it.copy(
                                busy = false,
                                connected = true,
                                workspace = workspace,
                                devices = emptyList(),
                                deviceId = null,
                                stats = HostStats.Empty,
                                actions = emptyList(),
                                processes = emptyList(),
                                cpuHistory = emptyList(),
                                error = null,
                            )
                        }
                        startPolling()
                        return@launch
                    }
                    val chosen = devices.firstOrNull { it.id == snapshot.deviceId } ?: devices.first()
                    prefs.edit()
                        .putString("cloudUrl", snapshot.cloudUrl)
                        .putString("cloudKey", snapshot.cloudKey)
                        .putString("deviceId", chosen.id)
                        .apply()

                    _state.update {
                        it.copy(
                            busy = false,
                            connected = true,
                            workspace = workspace,
                            devices = devices,
                            deviceId = chosen.id,
                            stats = chosen.stats ?: HostStats.Empty,
                            actions = chosen.stats?.actions.orEmpty(),
                            error = null,
                            cpuHistory = listOf(chosen.stats?.cpuPercent ?: 0f),
                        )
                    }
                }
                startPolling()
                loadProcesses()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.update {
                    it.copy(busy = false, error = error.message ?: "Could not reach the host.")
                }
            }
        }
    }

    /**
     * Asks the relay what it publishes, and says whether this build is behind.
     * Reads the version from /api/version — public, because a client that is out
     * of date may not have a usable key.
     */
    fun checkForUpdates() {
        if (_state.value.checkingUpdate) return
        val snapshot = _state.value
        _state.update { it.copy(checkingUpdate = true, update = null) }

        viewModelScope.launch {
            try {
                val latest = relay.version(snapshot.cloudUrl)
                val behind = compareVersions(latest, snapshot.appVersion) > 0
                _state.update {
                    it.copy(
                        checkingUpdate = false,
                        update = if (behind) {
                            "Update available: $latest — you have ${it.appVersion}."
                        } else {
                            "Up to date · ${it.appVersion}"
                        },
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        checkingUpdate = false,
                        update = "Could not reach the relay: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    private fun compareVersions(a: String, b: String): Int {
        val left = a.split(".").map { it.toIntOrNull() ?: 0 }
        val right = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(left.size, right.size)) {
            val diff = (left.getOrNull(i) ?: 0) - (right.getOrNull(i) ?: 0)
            if (diff != 0) return diff
        }
        return 0
    }

    fun disconnect() {
        pollJob?.cancel()
        _state.update {
            it.copy(
                connected = false,
                stats = HostStats.Empty,
                processes = emptyList(),
                cpuHistory = emptyList(),
                result = null,
                error = null,
                devices = emptyList(),
            )
        }
    }

    /* ---------------------------------------------------------- actions */

    fun runAction(action: HostAction, args: JSONObject? = null) {
        val snapshot = _state.value
        if (snapshot.runningAction != null || !snapshot.connected) return

        _state.update { it.copy(runningAction = action.id) }

        viewModelScope.launch {
            try {
                if (snapshot.mode == Mode.LAN) {
                    val output = api.run(lanBase(snapshot), snapshot.token, action.id, args)
                    _state.update {
                        it.copy(
                            runningAction = null,
                            result = ResultSheet(action.label, output, true),
                            history = listOf(
                                CommandEntry(
                                    id = action.id + System.currentTimeMillis(),
                                    action = action.id,
                                    label = action.label,
                                    status = "done",
                                    output = output,
                                    at = System.currentTimeMillis(),
                                ),
                            ) + it.history,
                        )
                    }
                } else {
                    val deviceId = snapshot.deviceId
                        ?: throw IllegalStateException("Pick a device first.")
                    relay.queue(snapshot.cloudUrl, snapshot.cloudKey, deviceId, action.id, args)
                    pendingCommand = action.id
                    _state.update {
                        it.copy(
                            runningAction = null,
                            result = ResultSheet(action.label, "Queued on the relay. Waiting for the machine…", true),
                        )
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        runningAction = null,
                        result = ResultSheet(action.label, error.message ?: "Unknown error", false),
                    )
                }
            }
        }
    }

    /* ---------------------------------------------------------- processes */

    /**
     * Killing a process is irreversible, so the tap only opens the question.
     * The action itself is allow-listed on the agent and validated there too:
     * this is a confirmation step, not the security boundary.
     */
    fun requestKill(row: ProcRow) = _state.update { it.copy(pendingKill = row) }

    fun cancelKill() = _state.update { it.copy(pendingKill = null) }

    fun confirmKill() {
        val row = _state.value.pendingKill ?: return
        _state.update { it.copy(pendingKill = null) }
        // runAction() returns silently when offline; a closed dialog with no
        // result is the worst possible answer to "kill this process".
        if (!_state.value.connected) {
            _state.update { it.copy(error = "Not connected to a machine.") }
            return
        }
        runAction(
            HostAction(
                id = "proc.kill",
                label = "Kill ${row.name}",
                group = "Processes",
                confirm = true,
            ),
            JSONObject().put("pid", row.pid),
        )
    }

    fun loadProcesses() {
        val snapshot = _state.value
        if (!snapshot.connected || snapshot.mode != Mode.LAN) return
        viewModelScope.launch {
            runCatching { api.run(lanBase(snapshot), snapshot.token, "proc.top") }
                .onSuccess { output ->
                    val rows = StatsParser.parseProcesses(output)
                    if (rows.isNotEmpty()) _state.update { it.copy(processes = rows) }
                }
        }
    }

    /* ---------------------------------------------------------- polling */

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            var failures = 0
            while (isActive && _state.value.connected) {
                val snapshot = _state.value
                try {
                    if (snapshot.mode == Mode.LAN) {
                        val stats = api.stats(lanBase(snapshot), snapshot.token)
                        failures = 0
                        _state.update {
                            it.copy(
                                stats = stats,
                                actions = if (stats.actions.isNotEmpty()) stats.actions else it.actions,
                                cpuHistory = (it.cpuHistory + stats.cpuPercent).takeLast(40),
                            )
                        }
                    } else {
                        val devices = relay.devices(snapshot.cloudUrl, snapshot.cloudKey)
                        val chosen = devices.firstOrNull { it.id == snapshot.deviceId }
                        val history = runCatching {
                            relay.history(snapshot.cloudUrl, snapshot.cloudKey, snapshot.deviceId)
                        }.getOrDefault(emptyList())

                        failures = 0
                        _state.update {
                            it.copy(
                                devices = devices,
                                stats = chosen?.stats ?: it.stats,
                                actions = chosen?.stats?.actions?.ifEmpty { it.actions } ?: it.actions,
                                cpuHistory = chosen?.stats?.let { s ->
                                    (it.cpuHistory + s.cpuPercent).takeLast(40)
                                } ?: it.cpuHistory,
                                history = history.map { command -> command.toEntry(it.actions) },
                            )
                        }

                        val pending = pendingCommand
                        if (pending != null) {
                            val done = history.firstOrNull {
                                it.action == pending && (it.status == "done" || it.status == "error")
                            }
                            if (done != null) {
                                pendingCommand = null
                                _state.update {
                                    it.copy(
                                        result = ResultSheet(
                                            it.actions.firstOrNull { a -> a.id == done.action }?.label ?: done.action,
                                            done.output.ifBlank { done.status },
                                            done.status == "done",
                                        ),
                                    )
                                }
                            }
                        }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failures += 1
                    if (failures >= 3) {
                        _state.update {
                            it.copy(
                                connected = false,
                                stats = HostStats.Empty,
                                error = if (it.mode == Mode.LAN) {
                                    "Lost the connection to ${it.host}."
                                } else {
                                    "Lost the relay connection."
                                },
                            )
                        }
                        return@launch
                    }
                }
                // The widget picker reads this cache, and a widget can be
                // configured while the host is offline.
                cacheCatalog(_state.value.actions)
                delay(2000)
            }
        }
    }

    private fun cacheCatalog(actions: List<HostAction>) {
        if (actions.isEmpty()) return
        val json = JSONArray().apply {
            actions.forEach { put(JSONObject().put("id", it.id).put("label", it.label)) }
        }.toString()
        if (json == catalogJson) return
        catalogJson = json
        WidgetActions.cacheCatalog(getApplication(), json)
    }

    private fun RelayCommand.toEntry(actions: List<HostAction>) = CommandEntry(
        id = id,
        action = action,
        label = actions.firstOrNull { it.id == action }?.label ?: action,
        status = status,
        output = output,
        at = createdAt,
    )

    private fun lanBase(snapshot: ControlState): String {
        val host = snapshot.host.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        val port = snapshot.port.trim().ifBlank { "7777" }
        return "http://$host:$port"
    }

    override fun onCleared() {
        pollJob?.cancel()
        super.onCleared()
    }
}
