package ai.wasti.nexus

import android.content.Context
import android.content.Intent
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale

/**
 * Live speech input that explicitly creates Android's on-device recognizer.
 * It never launches the general recognition activity, which may use a network service.
 */
internal object NexusOfflineSpeechInput {
    private const val RECOGNITION_TIMEOUT_MS = 120_000L

    internal fun createIntent(locale: Locale = Locale.getDefault()): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }

    suspend fun recognize(
        context: Context,
        locale: Locale = Locale.getDefault()
    ): String {
        val appContext = context.applicationContext
        val available = withContext(Dispatchers.Main.immediate) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        }
        check(available) {
            "On-device speech recognition is unavailable. Install an offline language pack in Android speech settings, then retry. NEXUS did not use online recognition."
        }

        val result = CompletableDeferred<String>()
        val recognizer = withContext(Dispatchers.Main.immediate) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        }
        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: android.os.Bundle?) = Unit
            override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
            override fun onSegmentResults(segmentResults: android.os.Bundle?) = Unit
            override fun onEndOfSegmentedSession() = Unit

            override fun onResults(results: android.os.Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                    .trim()
                if (spoken.isBlank()) {
                    result.completeExceptionally(
                        IllegalStateException("The on-device recognizer returned no speech. Try again closer to the microphone.")
                    )
                } else {
                    result.complete(spoken)
                }
            }

            override fun onError(error: Int) {
                result.completeExceptionally(
                    IllegalStateException("On-device speech recognition failed (code $error). Check the offline language pack and microphone permission.")
                )
            }
        }

        try {
            withContext(Dispatchers.Main.immediate) {
                recognizer.setRecognitionListener(listener)
                recognizer.startListening(createIntent(locale))
            }
            return withTimeout(RECOGNITION_TIMEOUT_MS) { result.await() }
        } finally {
            withContext(Dispatchers.Main.immediate) {
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
            }
        }
    }
}
