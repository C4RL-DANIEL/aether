package dev.aether.ai.data

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Reads a reply out loud with the platform TTS engine.
 *
 * Speech is tied to a message id, not to a chunk of text, so the transcript can
 * show which reply is currently playing and stop it from that same row. The
 * engine is created once and shut down with the view model: creating one per tap
 * leaks a service connection and races the previous engine.
 */
class Speaker(context: Context) {

    private var engine: TextToSpeech? = null
    private var ready = false
    private var queued: Pair<String, String>? = null

    /** Called with the message id while speaking, and with null when it stops. */
    var onState: ((String?) -> Unit)? = null

    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            if (status != TextToSpeech.SUCCESS) {
                // No engine data on this device. Release it so the button can
                // say so instead of queueing into a dead service forever.
                engine?.shutdown()
                engine = null
                onState?.invoke(null)
                return@TextToSpeech
            }
            val tts = engine ?: return@TextToSpeech
            tts.language = Locale.getDefault()
            tts.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = notify(utteranceId)
                    override fun onDone(utteranceId: String?) = notify(null)
                    @Deprecated("Required by the platform interface")
                    override fun onError(utteranceId: String?) = notify(null)
                    override fun onError(utteranceId: String?, errorCode: Int) = notify(null)
                },
            )
            ready = true
            queued?.let { (id, text) -> speak(id, text) }
            queued = null
        }
        // A null engine (no TTS installed) simply never speaks; the button
        // reports "not available" instead of crashing on tap.
        if (engine == null) ready = false
    }

    val available: Boolean get() = engine != null

    fun speak(messageId: String, text: String) {
        val clean = plain(text)
        if (clean.isBlank()) return
        val tts = engine
        if (tts == null) {
            onState?.invoke(null)
            return
        }
        if (!ready) {
            queued = messageId to text
            return
        }
        tts.stop()
        notify(messageId)
        tts.speak(
            clean.take(MAX_CHARS),
            TextToSpeech.QUEUE_FLUSH,
            null,
            messageId,
        )
    }

    fun stop() {
        queued = null
        engine?.stop()
        notify(null)
    }

    fun shutdown() {
        engine?.stop()
        engine?.shutdown()
        engine = null
        ready = false
        notify(null)
    }

    private fun notify(id: String?) {
        onState?.invoke(id)
    }

    /**
     * TTS reads code fences as punctuation soup, so fenced blocks are replaced
     * with a short spoken marker and inline markers are dropped.
     */
    private fun plain(source: String): String = source
        .replace(Regex("```[\\s\\S]*?```"), " Code block. ")
        .replace(Regex("[`*_#>]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private companion object {
        // A very long reply would hold the engine's queue for minutes.
        const val MAX_CHARS = 4_000
    }
}
