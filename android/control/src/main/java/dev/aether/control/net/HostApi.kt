package dev.aether.control.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class HostAction(
    val id: String,
    val label: String,
    val group: String,
    val confirm: Boolean,
)

data class ProcRow(
    val pid: String,
    val name: String,
    val cpu: Float,
    val mem: Float,
)

data class HostStats(
    val host: String,
    val platform: String,
    val arch: String,
    val release: String,
    val uptimeSeconds: Long,
    val cpuPercent: Float,
    val cpuCores: Int,
    val cpuModel: String,
    val load: List<Float>,
    val memoryPercent: Float,
    val memoryUsed: Long,
    val memoryTotal: Long,
    val diskPercent: Float?,
    val diskUsed: Long?,
    val diskTotal: Long?,
    val agentVersion: String,
    val actions: List<HostAction>,
    val relay: String?,
) {
    companion object {
        val Empty = HostStats(
            host = "—",
            platform = "?",
            arch = "?",
            release = "?",
            uptimeSeconds = 0,
            cpuPercent = 0f,
            cpuCores = 0,
            cpuModel = "",
            load = emptyList(),
            memoryPercent = 0f,
            memoryUsed = 0,
            memoryTotal = 0,
            diskPercent = null,
            diskUsed = null,
            diskTotal = null,
            agentVersion = "?",
            actions = emptyList(),
            relay = null,
        )
    }
}

/** One parser shared by the LAN client and the cloud relay client. */
object StatsParser {

    fun parse(root: JSONObject): HostStats {
        val s = root.optJSONObject("stats") ?: root
        val cpu = s.optJSONObject("cpu") ?: JSONObject()
        val memory = s.optJSONObject("memory") ?: JSONObject()
        val disk = s.optJSONObject("disk")
        val agent = s.optJSONObject("agent")

        val load = buildList {
            val array = cpu.optJSONArray("load")
            if (array != null) {
                for (i in 0 until array.length()) add(array.optDouble(i, 0.0).toFloat())
            }
        }

        val actions = buildList {
            val array = s.optJSONArray("actions")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    add(
                        HostAction(
                            id = item.optString("id"),
                            label = item.optString("label", item.optString("id")),
                            group = item.optString("group", "Other"),
                            confirm = item.optBoolean("confirm", false),
                        ),
                    )
                }
            }
        }

        return HostStats(
            host = s.optString("host", "host"),
            platform = s.optString("platform", "?"),
            arch = s.optString("arch", "?"),
            release = s.optString("release", "?"),
            uptimeSeconds = s.optLong("uptime", 0L),
            cpuPercent = cpu.optDouble("percent", 0.0).toFloat(),
            cpuCores = cpu.optInt("cores", 0),
            cpuModel = cpu.optString("model", ""),
            load = load,
            memoryPercent = memory.optDouble("percent", 0.0).toFloat(),
            memoryUsed = memory.optLong("used", 0L),
            memoryTotal = memory.optLong("total", 0L),
            diskPercent = disk?.optDouble("percent", 0.0)?.toFloat(),
            diskUsed = disk?.optLong("used", 0L),
            diskTotal = disk?.optLong("total", 0L),
            agentVersion = agent?.optString("version", "?") ?: "?",
            actions = actions,
            relay = agent?.optString("relay", "")?.ifBlank { null },
        )
    }

    private val PROC = Regex("""^\s*(\d+)\s+(.+?)\s+([\d.]+)\s+([\d.]+)\s*$""")

    fun parseProcesses(output: String): List<ProcRow> = output.lineSequence()
        .mapNotNull { line ->
            val match = PROC.find(line) ?: return@mapNotNull null
            val (pid, name, cpu, mem) = match.destructured
            ProcRow(
                pid = pid,
                name = name.trim().take(28),
                cpu = cpu.toFloatOrNull() ?: 0f,
                mem = mem.toFloatOrNull() ?: 0f,
            )
        }
        .filterNot { it.name.equals("COMMAND", true) }
        .take(10)
        .toList()
}

class HostApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun stats(baseUrl: String, token: String): HostStats = withContext(Dispatchers.IO) {
        StatsParser.parse(get("$baseUrl/api/stats", token))
    }

    suspend fun actions(baseUrl: String, token: String): List<HostAction> =
        withContext(Dispatchers.IO) {
            val root = get("$baseUrl/api/actions", token)
            val array = root.optJSONArray("actions") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    add(
                        HostAction(
                            id = item.getString("id"),
                            label = item.optString("label", item.getString("id")),
                            group = item.optString("group", "Other"),
                            confirm = item.optBoolean("confirm", false),
                        ),
                    )
                }
            }
        }

    suspend fun run(
        baseUrl: String,
        token: String,
        actionId: String,
        args: JSONObject? = null,
    ): String =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().put("id", actionId)
            if (args != null && args.length() > 0) payload.put("args", args)
            val body = payload.toString().toRequestBody(jsonType)
            val request = Request.Builder()
                .url("$baseUrl/api/action")
                .addHeader("X-Aether-Token", token)
                .post(body)
                .build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val parsed = runCatching { JSONObject(text) }.getOrNull()
                    ?: throw IOException("Unreadable response (${response.code}).")
                if (!response.isSuccessful) {
                    throw IOException(parsed.optString("error", "Request failed (${response.code})."))
                }
                parsed.optString("output", "Done.")
            }
        }

    private fun get(url: String, token: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .addHeader("X-Aether-Token", token)
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            when {
                response.code == 401 ->
                    throw IOException("The host rejected that token. Copy the pairing token again.")
                !response.isSuccessful ->
                    throw IOException("Host answered ${response.code}. Is the agent running?")
            }
            return runCatching { JSONObject(text) }
                .getOrElse { throw IOException("The host did not return JSON.") }
        }
    }
}
