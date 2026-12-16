package ai.wasti.nexus

import android.speech.tts.Voice
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NexusOfflineSpeechSynthesizerTest {
    private fun voice(name: String, locale: Locale, quality: Int, latency: Int, network: Boolean) =
        Voice(name, locale, quality, latency, network, emptySet())

    @Test fun selectsOnlyOfflineVoiceMatchingRequestedLanguage() {
        val voices = setOf(
            voice("network-en", Locale.US, Voice.QUALITY_VERY_HIGH, Voice.LATENCY_LOW, true),
            voice("offline-hi", Locale("hi", "IN"), Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false),
            voice("offline-en", Locale.US, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false),
        )
        val selected = NexusOfflineSpeechSynthesizer.selectOfflineVoice(voices, Locale.US)
        assertEquals("offline-en", selected?.name)
        assertTrue(selected?.isNetworkConnectionRequired == false)
    }

    @Test fun prefersExactRegionAndHigherQualityAmongOfflineVoices() {
        val voices = setOf(
            voice("en-gb-high", Locale.UK, Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, false),
            voice("en-us-normal", Locale.US, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false),
            voice("en-us-high", Locale.US, Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false),
        )
        assertEquals("en-us-high", NexusOfflineSpeechSynthesizer.selectOfflineVoice(voices, Locale.US)?.name)
    }

    @Test fun returnsNoVoiceWhenOnlyNetworkVoicesExist() {
        val voices = setOf(
            voice("network-only", Locale.US, Voice.QUALITY_HIGH, Voice.LATENCY_LOW, true)
        )
        assertNull(NexusOfflineSpeechSynthesizer.selectOfflineVoice(voices, Locale.US))
    }

    @Test fun chunksLongSpeechWithoutDroppingCharacters() {
        val text = ("First sentence. Second sentence. ").repeat(500)
        val chunks = NexusOfflineSpeechSynthesizer.chunkText(text, 3500)
        assertTrue(chunks.all { it.length <= 3500 })
        assertEquals(text.replace(Regex("\\s+"), " ").trim(),
            chunks.joinToString(" ").replace(Regex("\\s+"), " ").trim())
    }
}
