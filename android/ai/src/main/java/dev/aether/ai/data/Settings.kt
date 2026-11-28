package dev.aether.ai.data

import android.content.Context

/**
 * Which backend the app talks to. Every provider except Anthropic speaks the
 * OpenAI chat-completions dialect, so one client covers OpenAI, Gemini's
 * compatibility endpoint, OpenRouter, Groq, vLLM, Ollama and LM Studio.
 */
enum class Provider(
    val label: String,
    val short: String,
    val defaultBase: String,
    val defaultModel: String,
    val models: List<String>,
    val keyHint: String,
) {
    OPENAI(
        "OpenAI",
        "OpenAI",
        "https://api.openai.com/v1",
        "gpt-4o",
        listOf("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini", "o3-mini"),
        "sk-…",
    ),
    ANTHROPIC(
        "Anthropic · Claude",
        "Claude",
        "https://api.anthropic.com",
        "claude-sonnet-4-5",
        listOf("claude-sonnet-4-5", "claude-opus-4-1", "claude-3-7-sonnet-latest", "claude-3-5-haiku-latest"),
        "sk-ant-…",
    ),
    GEMINI(
        "Google · Gemini",
        "Gemini",
        "https://generativelanguage.googleapis.com/v1beta/openai",
        "gemini-2.5-flash",
        listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"),
        "AIza…",
    ),
    OPENROUTER(
        "OpenRouter",
        "OpenRouter",
        "https://openrouter.ai/api/v1",
        "anthropic/claude-sonnet-4.5",
        listOf(
            "anthropic/claude-sonnet-4.5",
            "openai/gpt-4o",
            "google/gemini-2.5-pro",
            "meta-llama/llama-3.3-70b-instruct",
            "deepseek/deepseek-r1",
        ),
        "sk-or-…",
    ),
    LOCAL(
        "Local · Ollama / LM Studio",
        "Local",
        "http://192.168.1.10:11434/v1",
        "llama3.2",
        listOf("llama3.2", "qwen2.5", "mistral", "phi4"),
        "not needed",
    );

    val isAnthropic: Boolean get() = this == ANTHROPIC
}

data class Settings(
    val provider: Provider = Provider.OPENAI,
    val baseUrl: String = Provider.OPENAI.defaultBase,
    val model: String = Provider.OPENAI.defaultModel,
    val apiKey: String = "",
    val systemPrompt: String = DEFAULT_SYSTEM,
    val temperature: Float = 0.7f,
    val maxTokens: Int = 2048,
    val accent: String = "Aurora",
    val animations: Boolean = true,
    val haptics: Boolean = true,
    val streamReplies: Boolean = true,
    /** Ask a second model the same question and show both answers side by side. */
    val compareEnabled: Boolean = false,
    val compareModel: String = "",
    /** Relay pairing. Empty until the user connects the chat app to their workspace. */
    val relayUrl: String = DEFAULT_RELAY,
    val workspaceKey: String = "",
    val deviceId: String = "",
) {
    val relayReady: Boolean
        get() = relayUrl.isNotBlank() && workspaceKey.isNotBlank()

    val ready: Boolean
        get() = model.isNotBlank() && baseUrl.isNotBlank() &&
            (provider == Provider.LOCAL || apiKey.isNotBlank())

    companion object {
        const val DEFAULT_RELAY = "https://aether-control-cloud-2lt50m-preview.freebuff.site"

        const val DEFAULT_SYSTEM =
            "You are Aether, a precise and capable assistant. Answer directly, use short paragraphs, " +
                "and put code in fenced blocks with a language tag."
    }
}

class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("aether_settings", Context.MODE_PRIVATE)

    fun load(): Settings {
        val provider = runCatching {
            Provider.valueOf(prefs.getString(KEY_PROVIDER, Provider.OPENAI.name)!!)
        }.getOrDefault(Provider.OPENAI)

        return Settings(
            provider = provider,
            baseUrl = prefs.getString(KEY_BASE, null) ?: provider.defaultBase,
            model = prefs.getString(KEY_MODEL, null) ?: provider.defaultModel,
            apiKey = readKey(),
            systemPrompt = prefs.getString(KEY_SYSTEM, null) ?: Settings.DEFAULT_SYSTEM,
            temperature = prefs.getFloat(KEY_TEMP, 0.7f),
            maxTokens = prefs.getInt(KEY_MAX, 2048),
            accent = prefs.getString(KEY_ACCENT, "Aurora") ?: "Aurora",
            animations = prefs.getBoolean(KEY_ANIM, true),
            haptics = prefs.getBoolean(KEY_HAPTIC, true),
            streamReplies = prefs.getBoolean(KEY_STREAM, true),
            compareEnabled = prefs.getBoolean(KEY_COMPARE, false),
            compareModel = prefs.getString(KEY_COMPARE_MODEL, "").orEmpty(),
            relayUrl = prefs.getString(KEY_RELAY, null) ?: Settings.DEFAULT_RELAY,
            workspaceKey = prefs.getString(KEY_WORKSPACE_KEY, "").orEmpty(),
            deviceId = prefs.getString(KEY_DEVICE, "").orEmpty(),
        )
    }

    /**
     * Prefers the sealed key. A key written by an older build is still plain
     * text, so it is read once and re-written encrypted on the next save; the
     * plaintext copy is removed immediately so it cannot linger.
     */
    private fun readKey(): String {
        val sealed = prefs.getString(KEY_KEY_SEALED, "").orEmpty()
        if (sealed.isNotEmpty()) {
            val opened = SecureKey.open(sealed)
            if (opened != null) return opened
        }
        val legacy = prefs.getString(KEY_KEY, "").orEmpty()
        if (legacy.isNotEmpty()) {
            val resealed = SecureKey.seal(legacy)
            if (resealed != null) {
                prefs.edit().putString(KEY_KEY_SEALED, resealed).remove(KEY_KEY).apply()
            }
        }
        return legacy
    }

    fun save(settings: Settings) {
        val editor = prefs.edit()
        val sealed = SecureKey.seal(settings.apiKey)
        if (sealed != null) {
            editor.putString(KEY_KEY_SEALED, sealed).remove(KEY_KEY)
        } else {
            // Keystore unavailable: keep the app usable rather than silently
            // dropping the key the user just typed.
            editor.putString(KEY_KEY, settings.apiKey).remove(KEY_KEY_SEALED)
        }
        editor
            .putString(KEY_PROVIDER, settings.provider.name)
            .putString(KEY_BASE, settings.baseUrl)
            .putString(KEY_MODEL, settings.model)
            .putString(KEY_SYSTEM, settings.systemPrompt)
            .putFloat(KEY_TEMP, settings.temperature)
            .putInt(KEY_MAX, settings.maxTokens)
            .putString(KEY_ACCENT, settings.accent)
            .putBoolean(KEY_ANIM, settings.animations)
            .putBoolean(KEY_HAPTIC, settings.haptics)
            .putBoolean(KEY_STREAM, settings.streamReplies)
            .putBoolean(KEY_COMPARE, settings.compareEnabled)
            .putString(KEY_COMPARE_MODEL, settings.compareModel)
            .putString(KEY_RELAY, settings.relayUrl)
            .putString(KEY_WORKSPACE_KEY, settings.workspaceKey)
            .putString(KEY_DEVICE, settings.deviceId)
            .apply()
    }

    private companion object {
        const val KEY_PROVIDER = "provider"
        const val KEY_BASE = "baseUrl"
        const val KEY_MODEL = "model"
        const val KEY_KEY = "apiKey"
        const val KEY_KEY_SEALED = "apiKeySealed"
        const val KEY_COMPARE = "compare"
        const val KEY_COMPARE_MODEL = "compareModel"
        const val KEY_RELAY = "relayUrl"
        const val KEY_WORKSPACE_KEY = "workspaceKey"
        const val KEY_DEVICE = "deviceId"
        const val KEY_SYSTEM = "systemPrompt"
        const val KEY_TEMP = "temperature"
        const val KEY_MAX = "maxTokens"
        const val KEY_ACCENT = "accent"
        const val KEY_ANIM = "animations"
        const val KEY_HAPTIC = "haptics"
        const val KEY_STREAM = "stream"
    }
}
