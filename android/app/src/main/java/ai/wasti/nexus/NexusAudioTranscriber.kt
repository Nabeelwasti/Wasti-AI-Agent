package ai.wasti.nexus

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * On-device speech transcription for audio files.
 *
 * Android's installed on-device recognition service must support EXTRA_AUDIO_SOURCE.
 * Audio is decoded locally to mono 16 kHz PCM and streamed through a pipe; the source
 * file is never uploaded by NEXUS. A device without a compatible offline recognizer
 * receives a clear unsupported-runtime error instead of a false transcript.
 */
internal object NexusAudioTranscriber {
    private const val TARGET_SAMPLE_RATE = 16_000
    private const val TRANSCRIPTION_TIMEOUT_MS = 30 * 60 * 1_000L
    private const val MAX_AUDIO_DURATION_US = 4L * 60 * 60 * 1_000_000
    private const val MAX_DECODED_AUDIO_BYTES = 512L * 1024 * 1024
    private const val CODEC_TIMEOUT_US = 10_000L

    suspend fun transcribe(context: Context, uri: Uri): String {
        val offlineSpeechAvailable = withContext(Dispatchers.Main) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        }
        check(offlineSpeechAvailable) {
            "Offline speech recognition is not available on this device. Install an offline speech language pack or use a device with an on-device recognition service."
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val activity = findActivity(context)
            if (activity != null) {
                withContext(Dispatchers.Main) {
                    ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.RECORD_AUDIO), 7301)
                }
            }
            throw SecurityException("Allow Microphone permission for WASTI NEXUS, then retry the audio transcription.")
        }
        val pipe = ParcelFileDescriptor.createPipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]
        val result = CompletableDeferred<String>()
        val segments = mutableListOf<String>()
        val recognizer = withContext(Dispatchers.Main) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context.applicationContext)
        }

        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: android.os.Bundle?) = Unit
            override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
            override fun onSegmentResults(segmentResults: android.os.Bundle) {
                val segment = segmentResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (segment.isNotBlank()) synchronized(segments) { segments += segment.trim() }
            }
            override fun onEndOfSegmentedSession() {
                val transcript = synchronized(segments) { segments.joinToString(" ") }
                if (transcript.isNotBlank()) result.complete(transcript)
                else result.completeExceptionally(IllegalStateException("The on-device speech recognizer returned no transcript."))
            }
            override fun onResults(results: android.os.Bundle?) {
                val segmented = synchronized(segments) { segments.joinToString(" ") }
                val transcript = segmented.ifBlank {
                    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                }
                if (transcript.isBlank()) result.completeExceptionally(
                    IllegalStateException("The on-device speech recognizer returned no transcript.")
                ) else result.complete(transcript.trim())
            }
            override fun onError(error: Int) {
                val partialTranscript = synchronized(segments) { segments.joinToString(" ") }
                if (partialTranscript.isNotBlank()) result.complete(partialTranscript)
                else result.completeExceptionally(
                    IllegalStateException("On-device speech recognition failed (code $error). Confirm that an offline language pack is installed and that the audio codec is supported.")
                )
            }
        }

        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, TARGET_SAMPLE_RATE)
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            }
            withContext(Dispatchers.Main) {
                recognizer.setRecognitionListener(listener)
                recognizer.startListening(intent)
            }
            val transcript = withTimeout(TRANSCRIPTION_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    decodeToPcmPipe(context.applicationContext, uri, writeSide)
                }
                result.await()
            }
            return if (transcript.length > NexusDocumentExtractor.MAX_OUTPUT_CHARS) {
                transcript.take(NexusDocumentExtractor.MAX_OUTPUT_CHARS) + "\n[Transcript truncated at the local output safety limit.]"
            } else transcript
        } finally {
            runCatching { writeSide.close() }
            runCatching { readSide.close() }
            withContext(Dispatchers.Main) {
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
            }
        }
    }

    private fun findActivity(context: Context): Activity? {
        var current: Context = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    private suspend fun decodeToPcmPipe(context: Context, uri: Uri, pipe: ParcelFileDescriptor) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        ParcelFileDescriptor.AutoCloseOutputStream(pipe).use { output ->
            try {
                extractor.setDataSource(context, uri, null)
                val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                    extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                        ?.startsWith("audio/") == true
                } ?: throw IllegalArgumentException("No audio track was found in this file.")
                extractor.selectTrack(trackIndex)
                val inputFormat = extractor.getTrackFormat(trackIndex)
                if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                    require(inputFormat.getLong(MediaFormat.KEY_DURATION) in 1..MAX_AUDIO_DURATION_US) {
                        "Audio is longer than the four-hour on-device transcription limit. Split it into shorter files."
                    }
                }
                val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                    ?: throw IllegalArgumentException("The audio codec is unknown.")
                decoder = MediaCodec.createDecoderByType(mime).apply {
                    configure(inputFormat, null, null, 0)
                    start()
                }

                val codec = requireNotNull(decoder)
                val info = MediaCodec.BufferInfo()
                var inputEnded = false
                var outputEnded = false
                var outputFormat = codec.outputFormat
                var decodedBytes = 0L
                val coroutineContext = currentCoroutineContext()
                while (!outputEnded) {
                    // MediaCodec dequeue calls are bounded to 10 ms; check cancellation between
                    // calls so timeout/user cancellation cannot leave a long decode loop running.
                    coroutineContext.ensureActive()
                    if (!inputEnded) {
                        val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            val inputBuffer = codec.getInputBuffer(inputIndex)
                                ?: throw IllegalStateException("Audio decoder input buffer is unavailable.")
                            inputBuffer.clear()
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                val presentationTime = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inputIndex, 0, sampleSize, presentationTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    when (val outputIndex = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                        MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        else -> if (outputIndex >= 0) {
                            val buffer = codec.getOutputBuffer(outputIndex)
                            if (buffer != null && info.size > 0) {
                                val pcm = buffer.duplicate().apply {
                                    position(info.offset)
                                    limit(info.offset + info.size)
                                }.slice().order(ByteOrder.LITTLE_ENDIAN)
                                val sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                val channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                val encoding = if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                    outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                } else AudioFormat.ENCODING_PCM_16BIT
                                val converted = convertToMono16k(pcm, channels, sampleRate, encoding)
                                decodedBytes += converted.size
                                require(decodedBytes <= MAX_DECODED_AUDIO_BYTES) {
                                    "Decoded audio exceeds the 512 MB transcription safety limit. Split the audio into shorter files."
                                }
                                output.write(converted)
                            }
                            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
                output.flush()
            } finally {
                runCatching { decoder?.stop() }
                runCatching { decoder?.release() }
                extractor.release()
            }
        }
    }

    internal fun convertToMono16k(
        input: ByteBuffer,
        channels: Int,
        sourceSampleRate: Int,
        pcmEncoding: Int
    ): ByteArray {
        require(channels in 1..8) { "Unsupported audio channel count: $channels" }
        require(sourceSampleRate in 8_000..192_000) { "Unsupported audio sample rate: $sourceSampleRate" }
        val bytesPerSample = when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            AudioFormat.ENCODING_PCM_16BIT -> 2
            else -> throw IllegalArgumentException("The audio decoder returned an unsupported PCM encoding.")
        }
        val frameBytes = channels * bytesPerSample
        val frameCount = input.remaining() / frameBytes
        if (frameCount == 0) return ByteArray(0)
        val mono = FloatArray(frameCount)
        val data = input.slice().order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frameCount) {
            var sum = 0f
            repeat(channels) {
                val sample = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    data.float
                } else {
                    data.short / 32768f
                }
                sum += sample
            }
            mono[frame] = (sum / channels).coerceIn(-1f, 1f)
        }

        val outputFrames = (frameCount.toDouble() * TARGET_SAMPLE_RATE / sourceSampleRate)
            .toInt().coerceAtLeast(1)
        val output = ByteBuffer.allocate(outputFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until outputFrames) {
            val position = index.toDouble() * sourceSampleRate / TARGET_SAMPLE_RATE
            val left = position.toInt().coerceIn(0, frameCount - 1)
            val right = (left + 1).coerceAtMost(frameCount - 1)
            val fraction = (position - left).toFloat().coerceIn(0f, 1f)
            val value = mono[left] + (mono[right] - mono[left]) * fraction
            output.putShort((value * 32768f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        return output.array()
    }
}
