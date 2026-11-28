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

data class RelayDevice(
    val id: String,
    val name: String,
    val platform: String,
    val arch: String,
    val lastSeen: Long,
    val online: Boolean,
    val stats: HostStats?,
)

data class RelayCommand(
    val id: String,
    val action: String,
    val status: String,
    val output: String,
    val createdAt: Long,
)

/**
 * Client for the Aether relay Worker. The phone talks to the same Cloudflare
 * deployment the web panel uses, authenticating with the workspace API key.
 */
class RelayApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun verify(baseUrl: String, key: String): String = withContext(Dispatchers.IO) {
        val root = get("$baseUrl/api/me", key)
        root.optJSONObject("workspace")?.optString("name").orEmpty().ifBlank { "workspace" }
    }

    /** Public: no key, because a client checking for updates may not have one. */
    suspend fun version(baseUrl: String): String = withContext(Dispatchers.IO) {
        val root = get("${baseUrl.trimEnd('/')}/api/version", "")
        root.optString("version", "0")
    }

    suspend fun devices(baseUrl: String, key: String): List<RelayDevice> =
        withContext(Dispatchers.IO) {
            val root = get("$baseUrl/api/devices", key)
            val array = root.optJSONArray("devices") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val stats = item.optJSONObject("stats")?.let {
                        runCatching { StatsParser.parse(it) }.getOrNull()
                    }
                    add(
                        RelayDevice(
                            id = item.optString("id"),
                            name = item.optString("name", "host"),
                            platform = item.optString("platform", "?"),
                            arch = item.optString("arch", "?"),
                            lastSeen = item.optLong("lastSeen", 0L),
                            online = item.optBoolean("online", false),
                            stats = stats,
                        ),
                    )
                }
            }
        }

    suspend fun queue(
        baseUrl: String,
        key: String,
        deviceId: String,
        action: String,
        args: JSONObject? = null,
    ) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("action", action)
        if (args != null && args.length() > 0) body.put("args", args)
        post("$baseUrl/api/devices/$deviceId/command", key, body.toString())
    }

    suspend fun history(baseUrl: String, key: String, deviceId: String?): List<RelayCommand> =
        withContext(Dispatchers.IO) {
            val suffix = if (deviceId.isNullOrBlank()) "" else "&device=$deviceId"
            val root = get("$baseUrl/api/commands?limit=40$suffix", key)
            val array = root.optJSONArray("commands") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    add(
                        RelayCommand(
                            id = item.optString("id"),
                            action = item.optString("action"),
                            status = item.optString("status"),
                            output = item.optString("output", ""),
                            createdAt = item.optLong("createdAt", 0L),
                        ),
                    )
                }
            }
        }

    private fun get(url: String, key: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .addHeader("X-Aether-Key", key)
            .get()
            .build()
        return execute(request)
    }

    private fun post(url: String, key: String, body: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .addHeader("X-Aether-Key", key)
            .post(body.toRequestBody(jsonType))
            .build()
        return execute(request)
    }

    private fun execute(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code == 401) {
                throw IOException("The relay rejected that key. Copy it from the Keys page.")
            }
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw IOException(detail?.ifBlank { null } ?: "Relay answered ${response.code}.")
            }
            return runCatching { JSONObject(text) }
                .getOrElse { throw IOException("The relay did not return JSON.") }
        }
    }
}
