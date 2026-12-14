package ai.wasti.nexus

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusAudioTranscriberTest {
    @Test fun convertsStereoPcmToMonoWithoutChangingSampleRate() {
        val input = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        input.putShort(1_000).putShort(3_000)
            .putShort((-2_000).toShort()).putShort(0)
        input.flip()
        val result = NexusAudioTranscriber.convertToMono16k(
            input, channels = 2, sourceSampleRate = 16_000,
            pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
        )
        val decoded = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, result.size / 2)
        assertEquals(2_000, decoded.short.toInt())
        assertEquals(-1_000, decoded.short.toInt())
    }

    @Test fun resamplesThirtyTwoKhzPcmToSixteenKhz() {
        val input = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        input.putShort(0).putShort(1_000).putShort(2_000).putShort(3_000)
            .putShort(4_000).putShort(5_000).putShort(6_000).putShort(7_000)
        input.flip()
        val result = NexusAudioTranscriber.convertToMono16k(
            input, channels = 1, sourceSampleRate = 32_000,
            pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
        )
        assertEquals(4, result.size / 2)
        assertTrue(ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).short.toInt() in 0..1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedPcmEncoding() {
        NexusAudioTranscriber.convertToMono16k(
            ByteBuffer.allocate(4), channels = 1, sourceSampleRate = 16_000,
            pcmEncoding = 99_999
        )
    }
}
