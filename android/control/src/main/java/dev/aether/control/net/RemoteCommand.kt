package dev.aether.control.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.aether.control.Mode
import kotlinx.coroutines.runBlocking

/**
 * Sends one catalog action from somewhere that has no view model: a Quick
 * Settings tile or a home-screen widget.
 *
 * Both surfaces run in this process but cannot own a poll loop, so this reads
 * the same pairing the app saved, fires a single action and reports back. The
 * work happens on a background thread because neither a tile nor a widget may
 * block the main thread, and `runBlocking` is scoped to that thread only.
 */
object RemoteCommand {

    private data class Config(
        val mode: Mode,
        val lanBase: String,
        val token: String,
        val cloudUrl: String,
        val key: String,
        val deviceId: String,
    )

    fun configured(context: Context): Boolean = read(context) != null

    fun dispatch(
        context: Context,
        action: String,
        callback: ((Boolean, String) -> Unit)? = null,
    ) {
        val config = read(context)
        if (config == null) {
            callback?.invoke(false, "Pair a machine first.")
            return
        }

        val appContext = context.applicationContext
        Thread {
            val result = runBlocking {
                runCatching {
                    when (config.mode) {
                        Mode.LAN -> HostApi().run(config.lanBase, config.token, action)
                        Mode.CLOUD -> {
                            val relay = RelayApi()
                            val response = relay.queue(
                                config.cloudUrl,
                                config.key,
                                config.deviceId,
                                action,
                            )
                            val id = response.optJSONObject("command")
                                ?.optString("id")
                                .orEmpty()
                            if (id.isBlank()) error("The relay did not queue that action.")
                            await(relay, config, id)
                        }
                    }
                }
            }
            val ok = result.isSuccess
            val message = result.getOrElse { it.message ?: "The action failed." }
            Handler(Looper.getMainLooper()).post { callback?.invoke(ok, message) }
        }.start()
    }

    private suspend fun await(relay: RelayApi, config: Config, commandId: String): String {
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < 20_000) {
            val history = relay.history(config.cloudUrl, config.key, config.deviceId)
            val done = history.firstOrNull {
                it.id == commandId && (it.status == "done" || it.status == "error")
            }
            if (done != null) {
                if (done.status == "error") error(done.output.ifBlank { "The action failed." })
                return done.output
            }
            kotlinx.coroutines.delay(1_000)
        }
        error("The machine did not answer in time.")
    }

    private fun read(context: Context): Config? {
        val prefs = context.getSharedPreferences("aether_control", Context.MODE_PRIVATE)
        val mode = runCatching {
            Mode.valueOf(prefs.getString("mode", Mode.LAN.name)!!)
        }.getOrDefault(Mode.LAN)

        return when (mode) {
            Mode.LAN -> {
                val host = prefs.getString("host", "").orEmpty().trim()
                    .removePrefix("http://")
                    .removePrefix("https://")
                    .trimEnd('/')
                val token = prefs.getString("token", "").orEmpty()
                if (host.isBlank() || token.isBlank()) {
                    null
                } else {
                    val port = prefs.getString("port", "7777").orEmpty().ifBlank { "7777" }
                    Config(mode, "http://$host:$port", token, "", "", "")
                }
            }
            Mode.CLOUD -> {
                val url = prefs.getString("cloudUrl", "").orEmpty().trim()
                val key = prefs.getString("cloudKey", "").orEmpty()
                val device = prefs.getString("deviceId", "").orEmpty()
                if (url.isBlank() || key.isBlank() || device.isBlank()) {
                    null
                } else {
                    Config(mode, "", "", url, key, device)
                }
            }
        }
    }
}
