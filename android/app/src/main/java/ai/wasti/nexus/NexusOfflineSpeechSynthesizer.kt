package ai.wasti.nexus

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.UUID

/**
 * Uses only an installed Android TTS voice explicitly marked as not requiring a
 * network connection. NEXUS never silently falls back to cloud speech synthesis.
 * Users may need to install an offline voice package in Android TTS settings.
 */
internal object NexusOfflineSpeechSynthesizer {
    private const val MAX_CHUNK_CHARS = 3500
    private const val INITIALIZATION_TIMEOUT_MS = 15_000L
    private const val CHUNK_TIMEOUT_MS = 3 * 60 * 1000L
    @Volatile private var activeEngine: TextToSpeech? = null

    suspend fun stop() {
        withContext(Dispatchers.Main.immediate) { runCatching { activeEngine?.stop() } }
    }

    internal fun selectOfflineVoice(voices: Set<Voice>, requestedLocale: Locale): Voice? =
        voices.asSequence()
            .filter { !it.isNetworkConnectionRequired && it.locale.language == requestedLocale.language }
            .sortedWith(
                compareByDescending<Voice> { it.locale.country == requestedLocale.country }
                    .thenByDescending { it.quality }
                    .thenBy { it.latency }
                    .thenBy { it.name }
            )
            .firstOrNull()

    internal fun chunkText(text: String, maxChars: Int = MAX_CHUNK_CHARS): List<String> {
        require(maxChars in 100..TextToSpeech.getMaxSpeechInputLength()) {
            "Speech chunk size is outside the supported Android TTS range."
        }
        val remaining = text.trim()
        if (remaining.isEmpty()) return emptyList()
        val chunks = mutableListOf<String>()
        var start = 0
        while (start < remaining.length) {
            val hardEnd = (start + maxChars).coerceAtMost(remaining.length)
            if (hardEnd == remaining.length) {
                chunks += remaining.substring(start).trim()
                break
            }
            val preferredBreak = remaining.lastIndexOf(' ', hardEnd)
            val splitAt = if (preferredBreak > start + maxChars / 2) preferredBreak else hardEnd
            chunks += remaining.substring(start, splitAt).trim()
            start = if (splitAt < remaining.length && remaining[splitAt].isWhitespace()) splitAt + 1 else splitAt
        }
        return chunks.filter(String::isNotBlank)
    }

    suspend fun speak(
        context: Context,
        text: String,
        requestedLocale: Locale = Locale.getDefault()
    ) {
        val chunks = chunkText(text)
        require(chunks.isNotEmpty()) { "There is no response text to speak." }

        val ready = CompletableDeferred<Int>()
        lateinit var engine: TextToSpeech
        withContext(Dispatchers.Main.immediate) {
            engine = TextToSpeech(context.applicationContext) { status ->
                ready.complete(status)
            }
        }

        try {
            activeEngine = engine
            val initialization = withTimeout(INITIALIZATION_TIMEOUT_MS) { ready.await() }
            check(initialization == TextToSpeech.SUCCESS) {
                "Android could not initialize its text-to-speech engine."
            }

            val voice = selectOfflineVoice(engine.voices.orEmpty(), requestedLocale)
                ?: throw IllegalStateException(
                    "No offline " + requestedLocale.displayLanguage + " voice is installed. Open Android Settings → Text-to-speech output and install an offline voice, then retry. NEXUS did not use the internet."
                )

            withContext(Dispatchers.Main.immediate) {
                check(engine.setVoice(voice) == TextToSpeech.SUCCESS) {
                    "Android could not activate the selected offline voice."
                }
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                engine.setSpeechRate(1.0f)
            }

            for (chunk in chunks) {
                val finished = CompletableDeferred<Unit>()
                val utteranceId = "nexus-" + UUID.randomUUID().toString()
                withContext(Dispatchers.Main.immediate) {
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) = Unit
                        override fun onDone(id: String?) {
                            if (id == utteranceId) finished.complete(Unit)
                        }
                        override fun onError(id: String?) {
                            if (id == utteranceId) finished.completeExceptionally(
                                IllegalStateException("Offline voice playback failed.")
                            )
                        }
                        override fun onError(id: String?, errorCode: Int) {
                            if (id == utteranceId) finished.completeExceptionally(
                                IllegalStateException("Offline voice playback failed (code " + errorCode + ").")
                            )
                        }
                        override fun onStop(id: String?, interrupted: Boolean) {
                            if (id == utteranceId) finished.cancel()
                        }
                    })
                    val result = engine.speak(chunk, TextToSpeech.QUEUE_FLUSH, Bundle(), utteranceId)
                    check(result == TextToSpeech.SUCCESS) {
                        "Android rejected the offline speech request."
                    }
                }
                withTimeout(CHUNK_TIMEOUT_MS) { finished.await() }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (activeEngine === engine) activeEngine = null
                runCatching { engine.stop() }
                runCatching { engine.shutdown() }
            }
        }
    }
}
