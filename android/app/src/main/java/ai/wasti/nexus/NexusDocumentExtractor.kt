package ai.wasti.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.rendering.ImageType
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Bounded, on-device extraction for PDF and modern Office/OpenDocument formats.
 * Extracted content is untrusted input and must never be interpreted as executable instructions.
 */
internal object NexusDocumentExtractor {
    const val MAX_INPUT_BYTES = 20 * 1024 * 1024
    const val MAX_PDF_INPUT_BYTES = 512 * 1024 * 1024
    const val MAX_MEDIA_INPUT_BYTES = 512 * 1024 * 1024
    const val MAX_OUTPUT_CHARS = 200_000
    private const val MAX_ARCHIVE_ENTRIES = 500
    private const val MAX_EXPANDED_BYTES = 32 * 1024 * 1024
    private const val MAX_PDF_OCR_PAGES = 20
    private const val MAX_PDF_OCR_PIXELS = 4_000_000.0
    private const val MAX_VIDEO_SAMPLES = 12
    private const val MAX_VIDEO_FRAME_PIXELS = 1_500_000.0
    private const val VIDEO_SAMPLE_INTERVAL_MS = 5_000L
    private val officeExtensions = setOf("docx", "xlsx", "pptx", "odt", "ods", "odp")

    suspend fun extract(context: Context, uri: Uri, name: String, mimeType: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return when {
            extension == "pdf" || mimeType.equals("application/pdf", true) ->
                withContext(Dispatchers.IO) {
                    val temporaryPdf = copyUriToTempFile(context, uri, MAX_PDF_INPUT_BYTES.toLong())
                    try {
                        extractPdf(context, temporaryPdf)
                    } finally {
                        temporaryPdf.delete()
                    }
                }
            extension == "rtf" || mimeType.equals("application/rtf", true) ->
                withContext(Dispatchers.IO) { extractRtfText(readBounded(context, uri)) }
            extension == "epub" || mimeType.equals("application/epub+zip", true) ->
                withContext(Dispatchers.IO) { extractEpub(readBounded(context, uri)) }
            extension in officeExtensions ->
                withContext(Dispatchers.IO) { extractOffice(readBounded(context, uri), extension) }
            extension in setOf("mp4", "mkv", "webm", "3gp", "mov") || mimeType.lowercase().startsWith("video/") ->
                analyzeVideo(context, uri, transcribeAudioTrack = true)
            extension in setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr") || mimeType.lowercase().startsWith("audio/") ->
                NexusAudioTranscriber.transcribe(context, uri)
            extension in setOf("jpg", "jpeg", "png", "webp", "heic", "heif") || mimeType.lowercase() in setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif") -> {
                withContext(Dispatchers.IO) { readBounded(context, uri) }
                analyzeImage(context, uri)
            }
            else -> throw IllegalArgumentException("Supported rich documents: PDF, RTF, EPUB, DOCX, XLSX, PPTX, ODT, ODS and ODP. Images: JPEG, PNG, WebP, HEIC. Video: MP4, MKV, WebM, 3GP and MOV.")
        }
    }

    internal fun extractFileForSearch(
        context: Context,
        file: java.io.File,
        extensionOverride: String? = null,
        transcribeVideoAudio: Boolean = false
    ): String? {
        require(file.isFile) { "The selected path is not a regular file." }
        require(file.canRead()) { "Android cannot read this file with the current storage permission." }
        val extension = (extensionOverride ?: file.extension).lowercase(java.util.Locale.ROOT)
        val isMedia = extension in setOf("mp4", "mkv", "webm", "3gp", "mov", "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr")
        val inputLimit = when {
            extension == "pdf" -> MAX_PDF_INPUT_BYTES
            isMedia -> MAX_MEDIA_INPUT_BYTES
            else -> MAX_INPUT_BYTES
        }
        require(file.length() in 1..inputLimit.toLong()) {
            "The file is empty or exceeds the ${inputLimit / (1024 * 1024)} MB extraction limit for this file type."
        }
        return when (extension) {
            "pdf" -> extractPdf(context, file)
            "rtf" -> extractRtfText(readFileBounded(file))
            "epub" -> extractEpub(readFileBounded(file))
            "docx", "xlsx", "pptx", "odt", "ods", "odp" ->
                extractOffice(readFileBounded(file), extension)
            "jpg", "jpeg", "png", "webp", "heic", "heif" ->
                analyzeImageBlocking(context, Uri.fromFile(file))
            "mp4", "mkv", "webm", "3gp", "mov" ->
                runBlocking { analyzeVideo(context, Uri.fromFile(file), transcribeAudioTrack = transcribeVideoAudio) }
            "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr" ->
                runBlocking { NexusAudioTranscriber.transcribe(context, Uri.fromFile(file)) }
            else -> throw IllegalArgumentException("No on-device extractor is registered for .$extension files.")
        }
    }


    /** Script-specific clients are created and closed one at a time to limit peak RAM. */
    internal fun offlineOcrScriptLabels(): List<String> = listOf("Latin", "Chinese", "Devanagari", "Japanese", "Korean", "Arabic", "Urdu")
    private fun offlineOcrRecognizerFactories(): List<Pair<String, () -> TextRecognizer>> = listOf(
        "Latin" to { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) },
        "Chinese" to { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) },
        "Devanagari" to { TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()) },
        "Japanese" to { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) },
        "Korean" to { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }
    )
    private suspend fun recognizeAllOfflineScripts(context: Context, image: InputImage, bitmap: Bitmap): String {
        val sections = linkedSetOf<String>()
        offlineOcrRecognizerFactories().forEach { (script, createRecognizer) ->
            val recognizer = runCatching { createRecognizer() }.getOrNull() ?: return@forEach
            try {
                val text = runCatching { recognizer.process(image).await().text.trim() }.getOrDefault("")
                if (text.isNotBlank()) sections += "[OCR: $script]\\n$text"
            } finally { recognizer.close() }
        }
        val arabicUrdu = NexusArabicUrduOcr.recognize(context, bitmap)
        if (arabicUrdu.text.isNotBlank()) sections += "[OCR: Arabic/Urdu]\\n${arabicUrdu.text}"
        return sections.joinToString("\\n\\n")
    }

    private fun recognizeAllOfflineScriptsBlocking(context: Context, image: InputImage, bitmap: Bitmap): String {
        val sections = linkedSetOf<String>()
        offlineOcrRecognizerFactories().forEach { (script, createRecognizer) ->
            val recognizer = runCatching { createRecognizer() }.getOrNull() ?: return@forEach
            try {
                val text = runCatching { Tasks.await(recognizer.process(image)).text.trim() }.getOrDefault("")
                if (text.isNotBlank()) sections += "[OCR: $script]\\n$text"
            } finally { recognizer.close() }
        }
        val arabicUrdu = NexusArabicUrduOcr.recognize(context, bitmap)
        if (arabicUrdu.text.isNotBlank()) sections += "[OCR: Arabic/Urdu]\\n${arabicUrdu.text}"
        return sections.joinToString("\\n\\n")
    }

    /**
     * Bounded timestamped frame OCR/coarse labels. Explicit video attachments may
     * also transcribe the soundtrack; storage indexing samples frames only.
     */
    private suspend fun analyzeVideo(
        context: Context,
        uri: Uri,
        transcribeAudioTrack: Boolean
    ): String = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(0L)
                ?: throw IllegalArgumentException("Android could not read the video duration or codec.")
            require(durationMs > 0L) { "The selected video has no readable duration." }
            val timestamps = videoSampleTimestampsMs(durationMs)
            val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
            val evidence = mutableListOf<String>()
            try {
                timestamps.forEachIndexed { index, timestampMs ->
                    val original = runCatching {
                        retriever.getFrameAtTime(timestampMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }.getOrNull() ?: return@forEachIndexed
                    val frame = downscaleVideoFrame(original)
                    try {
                        val input = InputImage.fromBitmap(frame, 0)
                        val recognized = runCatching { recognizeAllOfflineScripts(context, input, frame) }.getOrDefault("")
                        val labels = runCatching { labeler.process(input).await().sortedByDescending { it.confidence }.take(5) }
                            .getOrDefault(emptyList())
                            .map { it.text + " (" + String.format(java.util.Locale.ROOT, "%.2f", it.confidence) + ")" }
                        if (recognized.isNotBlank() || labels.isNotEmpty()) {
                            evidence += buildString {
                                append("[Frame ").append(index + 1).append("/").append(timestamps.size)
                                    .append(" at ").append(formatVideoTimestamp(timestampMs)).append("]")
                                if (recognized.isNotBlank()) append("\nOn-screen text (OCR):\n").append(recognized)
                                if (labels.isNotEmpty()) append("\nVisual labels (coarse, not a full caption):\n").append(labels.joinToString(", "))
                            }
                        }
                    } finally {
                        frame.recycle()
                    }
                }
            } finally {
                labeler.close()
            }
            val audioTranscript = if (transcribeAudioTrack) {
                runCatching { NexusAudioTranscriber.transcribe(context, uri) }.getOrNull()
            } else null
            require(evidence.isNotEmpty() || !audioTranscript.isNullOrBlank()) {
                "No readable video frames or audio transcript could be extracted."
            }
            buildString {
                append("Video analysis (on-device)\n")
                append("Duration: ").append(formatVideoTimestamp(durationMs)).append("\n")
                append("Visual sampling: ").append(timestamps.size).append(" keyframes maximum, approximately every 5 seconds, bounded to 12 frames.\n\n")
                if (evidence.isNotEmpty()) append(evidence.joinToString("\n\n"))
                append("\n\n[OCR coverage: ML Kit Latin, Chinese, Devanagari, Japanese and Korean; optional Arabic/Urdu models can be downloaded in Settings and then run offline.]")
                if (!audioTranscript.isNullOrBlank()) {
                    append("\n\n[Video soundtrack speech transcript]\n")
                    append(audioTranscript)
                } else if (transcribeAudioTrack) {
                    append("\n\n[Video soundtrack was not transcribed. Check for an audio track, Microphone permission and an installed offline speech language pack.]")
                } else {
                    append("\n\n[Soundtrack transcription is performed only for an explicitly attached video.]")
                }
            }.take(MAX_OUTPUT_CHARS)
        } finally {
            retriever.release()
        }
    }

    internal fun videoSampleTimestampsMs(durationMs: Long, maxSamples: Int = MAX_VIDEO_SAMPLES): List<Long> {
        require(durationMs >= 0L) { "Video duration cannot be negative." }
        require(maxSamples in 1..MAX_VIDEO_SAMPLES) { "Video sample count is outside the supported safety limit." }
        if (durationMs == 0L) return listOf(0L)
        val desired = ((durationMs + VIDEO_SAMPLE_INTERVAL_MS - 1L) / VIDEO_SAMPLE_INTERVAL_MS + 1L)
            .coerceAtLeast(2L).coerceAtMost(maxSamples.toLong()).toInt()
        return (0 until desired).map { index -> durationMs * index / (desired - 1) }
    }

    internal fun formatVideoTimestamp(milliseconds: Long): String {
        val safe = milliseconds.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return "%02d:%02d:%02d.%03d".format(java.util.Locale.ROOT, hours, minutes, seconds, millis)
    }

    private fun downscaleVideoFrame(bitmap: Bitmap): Bitmap {
        val pixels = bitmap.width.toDouble() * bitmap.height.toDouble()
        if (pixels <= MAX_VIDEO_FRAME_PIXELS) return bitmap
        val scale = kotlin.math.sqrt(MAX_VIDEO_FRAME_PIXELS / pixels)
        val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true).also { scaled ->
            if (scaled !== bitmap) bitmap.recycle()
        }
    }
    private fun readFileBounded(file: java.io.File): ByteArray {
        val output = ByteArrayOutputStream()
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_INPUT_BYTES) { "This file exceeds the 20 MB extraction limit." }
                output.write(buffer, 0, count)
            }
        }
        return output.toByteArray()
    }

    internal fun extractAudioMetadataForSearch(file: java.io.File): String = extractAudioMetadata(file)

    /** Metadata-only fallback for full-storage scans when transcription budget is exhausted. */
    private fun extractAudioMetadata(file: java.io.File): String {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val fields = listOf(
                MediaMetadataRetriever.METADATA_KEY_TITLE to "Title",
                MediaMetadataRetriever.METADATA_KEY_ARTIST to "Artist",
                MediaMetadataRetriever.METADATA_KEY_ALBUM to "Album",
                MediaMetadataRetriever.METADATA_KEY_GENRE to "Genre",
                MediaMetadataRetriever.METADATA_KEY_DATE to "Date",
                MediaMetadataRetriever.METADATA_KEY_MIMETYPE to "MIME type",
                MediaMetadataRetriever.METADATA_KEY_BITRATE to "Bitrate"
            )
            val values = fields.mapNotNull { (key, label) ->
                retriever.extractMetadata(key)?.takeIf { it.isNotBlank() }?.let { "$label: $it" }
            }.toMutableList()
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let {
                values += "Duration: ${formatVideoTimestamp(it)}"
            }
            require(values.isNotEmpty()) { "Android could not read metadata from this audio file." }
            return ("Audio file metadata (on-device; speech is not transcribed):\n" + values.joinToString("\n")).take(MAX_OUTPUT_CHARS)
        } finally {
            retriever.release()
        }
    }

    private fun analyzeImageBlocking(context: Context, uri: Uri): String {
        val image = InputImage.fromFilePath(context, uri)
        val bitmap = decodeBitmapForOcr(context, uri)
        try {
            val sections = mutableListOf<String>()
            val text = recognizeAllOfflineScriptsBlocking(context, image, bitmap)
            if (text.isNotBlank()) sections += "Text detected on-device (multi-script OCR):\n$text"
            val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
            try {
                val labels = Tasks.await(labeler.process(image)).sortedByDescending { it.confidence }.take(12)
                    .map { "${it.text} (${"%.2f".format(java.util.Locale.ROOT, it.confidence)})" }
                if (labels.isNotEmpty()) sections += "On-device visual labels:\n" + labels.joinToString(", ")
            } finally { labeler.close() }
            require(sections.isNotEmpty()) { "No text or visual labels could be recognized in this image." }
            sections += "[OCR coverage: ML Kit Latin, Chinese, Devanagari, Japanese and Korean; optional Arabic/Urdu models can be downloaded in Settings and then run offline.]"
            return sections.joinToString("\n\n").take(MAX_OUTPUT_CHARS)
        } finally { bitmap.recycle() }
    }

    private fun decodeBitmapForOcr(context: Context, uri: Uri): Bitmap {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw IllegalStateException("Android could not open the image for OCR.")
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "The image dimensions are invalid." }
        val pixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
        var sample = 1
        while (pixels / (sample.toLong() * sample) > 4_000_000L) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtMost(64) }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalArgumentException("The image could not be decoded within the OCR memory budget.")
    }

    private fun readBounded(context: Context, uri: Uri): ByteArray {
        val output = ByteArrayOutputStream()
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_INPUT_BYTES) { "This file exceeds the 20 MB on-device extraction limit." }
                output.write(buffer, 0, count)
            }
        } ?: throw IllegalStateException("Android could not open the selected file.")
        require(output.size() > 0) { "The selected file is empty." }
        return output.toByteArray()
    }

    private fun copyUriToTempFile(context: Context, uri: Uri, maxBytes: Long): java.io.File {
        val temporary = java.io.File.createTempFile("nexus-pdf-", ".pdf", context.cacheDir)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Android could not open the selected PDF.")
            input.use { source ->
                temporary.outputStream().use { target ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= maxBytes) { "This PDF exceeds the 512 MB streaming input ceiling." }
                        target.write(buffer, 0, count)
                    }
                    target.fd.sync()
                }
            }
            require(temporary.length() > 0L) { "The selected PDF is empty." }
            return temporary
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    private fun extractPdf(context: Context, file: java.io.File): String {
        PDFBoxResourceLoader.init(context)
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { document ->
            return extractPdfDocument(context, document)
        }
    }

    private fun extractPdf(context: Context, bytes: ByteArray): String {
        PDFBoxResourceLoader.init(context)
        PDDocument.load(ByteArrayInputStream(bytes), MemoryUsageSetting.setupTempFileOnly()).use { document ->
            return extractPdfDocument(context, document)
        }
    }

    private fun extractPdfDocument(context: Context, document: PDDocument): String {
        require(!document.isEncrypted) { "This PDF is password-protected. Unlock it locally before importing." }
        require(document.numberOfPages <= 5_000) { "This PDF has more than 5,000 pages; split it into smaller files." }
        val pageLimit = pdfPageLimit(document.numberOfPages)
        val stripper = PDFTextStripper().apply { sortByPosition = true }
        val renderer = PDFRenderer(document)
        val output = StringBuilder()
        var ocrPages = 0
        var outputTruncated = false
        for (pageIndex in 0 until pageLimit) {
                stripper.startPage = pageIndex + 1
                stripper.endPage = pageIndex + 1
                val selectable = stripper.getText(document).trim()
                val pageText = if (selectable.length >= 24 || ocrPages >= MAX_PDF_OCR_PAGES) {
                    selectable
                } else {
                    val page = document.getPage(pageIndex)
                    val box = page.mediaBox
                    val pagePixels = (box.width.toDouble() * box.height.toDouble()).coerceAtLeast(1.0)
                    val scale = minOf(1.0, sqrt(MAX_PDF_OCR_PIXELS / pagePixels)).toFloat()
                    if (scale < 0.05f) {
                        selectable
                    } else {
                        val bitmap = renderer.renderImage(pageIndex, scale, ImageType.RGB)
                        ocrPages++
                        try {
                            val recognized = recognizeAllOfflineScriptsBlocking(context, InputImage.fromBitmap(bitmap, 0), bitmap)
                            if (recognized.isNotBlank()) recognized else selectable
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                if (pageText.isNotBlank()) {
                    output.append("[Page ").append(pageIndex + 1).append("]\n")
                        .append(pageText).append("\n\n")
                    if (output.length >= MAX_OUTPUT_CHARS) {
                        outputTruncated = true
                        break
                    }
                }
        }
        val result = output.toString().trim().take(MAX_OUTPUT_CHARS)
        require(result.isNotBlank()) {
            "No selectable text or OCR text was found in the first $pageLimit PDF pages. The PDF may contain protected or unusually low-quality scans."
        }
        val note = buildString {
            if (outputTruncated) append("\n\n[Text extraction reached the $MAX_OUTPUT_CHARS character safety ceiling before all pages were processed.]")
            if (ocrPages >= MAX_PDF_OCR_PAGES) append("\n\n[Scanned-page OCR is limited to $MAX_PDF_OCR_PAGES pages per import; selectable text is still extracted from every processed page.]")
            append("\n\n[Offline OCR coverage: ML Kit supports Latin, Chinese, Devanagari, Japanese and Korean. Arabic/Urdu OCR uses optional Tesseract models that must be explicitly downloaded in Settings; once installed, those models run offline.]")
        }
        return (result + note).take(MAX_OUTPUT_CHARS)
    }

    private fun extractOffice(bytes: ByteArray, extension: String): String {
        val output = StringBuilder()
        var expanded = 0
        var entries = 0
        var outputTruncated = false
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                require(entries <= MAX_ARCHIVE_ENTRIES) { "The Office archive contains too many entries." }
                val path = entry.name
                val wanted = path.endsWith(".xml", true) && (
                    path.startsWith("word/", true) || path.startsWith("xl/", true) ||
                    path.startsWith("ppt/", true) || path.equals("content.xml", true)
                )
                if (!entry.isDirectory) {
                    val data = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        expanded += count
                        require(expanded <= MAX_EXPANDED_BYTES) { "The Office archive expands beyond the 32 MB safety limit." }
                        if (wanted) data.write(buffer, 0, count)
                    }
                    if (wanted) {
                        val xmlText = extractOfficeXmlText(data.toByteArray())
                        if (xmlText.isNotBlank()) {
                            val remaining = MAX_OUTPUT_CHARS - output.length
                            if (xmlText.length + 1 > remaining) {
                                output.append(xmlText.take((remaining - 1).coerceAtLeast(0)))
                                outputTruncated = true
                                break
                            }
                            output.append(xmlText).append('\n')
                            if (xmlText.length >= MAX_OUTPUT_CHARS) {
                                outputTruncated = true
                                break
                            }
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        val result = output.toString().trim()
        require(result.isNotBlank()) { "No readable text was found in this $extension document." }
        val note = if (outputTruncated) "\n[Office text extraction reached the $MAX_OUTPUT_CHARS character per-document ceiling.]" else ""
        return (result + note).take(MAX_OUTPUT_CHARS)
    }

    internal fun extractRtfText(bytes: ByteArray): String {
        val source = String(bytes, Charsets.ISO_8859_1)
        val output = StringBuilder()
        val skippedDestinations = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "header", "footer", "filetbl", "listtable", "listoverridetable")
        fun skipGroup(start: Int): Int {
            var depth = 0
            var cursor = start
            while (cursor < source.length) {
                when (source[cursor]) {
                    '\\' -> {
                        cursor++
                        if (cursor < source.length) cursor++
                    }
                    '{' -> { depth++; cursor++ }
                    '}' -> {
                        depth--
                        cursor++
                        if (depth == 0) return cursor
                    }
                    else -> cursor++
                }
            }
            return source.length
        }

        var index = 0
        while (index < source.length && output.length < MAX_OUTPUT_CHARS) {
            when (val ch = source[index]) {
                '{' -> {
                    var cursor = index + 1
                    while (cursor < source.length && source[cursor].isWhitespace()) cursor++
                    if (cursor < source.length && source[cursor] == '\\') {
                        cursor++
                        if (cursor < source.length && source[cursor] == '*') cursor++
                        val start = cursor
                        while (cursor < source.length && source[cursor].isLetter()) cursor++
                        val destination = source.substring(start, cursor).lowercase()
                        if (destination in skippedDestinations) {
                            index = skipGroup(index)
                        } else {
                            index++
                        }
                    } else index++
                }
                '}' -> index++
                '\\' -> {
                    index++
                    if (index >= source.length) break
                    when (val next = source[index]) {
                        '\\', '{', '}' -> { output.append(next); index++ }
                        '\'' -> {
                            if (index + 2 < source.length) {
                                val hex = source.substring(index + 1, index + 3)
                                val value = hex.toIntOrNull(16)
                                if (value != null) {
                                    val decoded = Charset.forName("windows-1252")
                                        .decode(ByteBuffer.wrap(byteArrayOf(value.toByte())))
                                        .toString()
                                    output.append(decoded)
                                }
                                index += 3
                            } else index++
                        }
                        '~' -> { output.append(' '); index++ }
                        '_' -> { output.append('-'); index++ }
                        '-' -> index++
                        '*' -> index++
                        else -> {
                            if (next.isLetter()) {
                                val start = index
                                while (index < source.length && source[index].isLetter()) index++
                                val word = source.substring(start, index).lowercase()
                                val numberStart = index
                                if (index < source.length && source[index] == '-') index++
                                while (index < source.length && source[index].isDigit()) index++
                                val parameter = source.substring(numberStart, index).toIntOrNull()
                                when (word) {
                                    "par", "line" -> output.append('\n')
                                    "tab" -> output.append('\t')
                                    "emdash" -> output.append('—')
                                    "endash" -> output.append('–')
                                    "bullet" -> output.append('•')
                                    "lquote" -> output.append('‘')
                                    "rquote" -> output.append('’')
                                    "ldblquote" -> output.append('“')
                                    "rdblquote" -> output.append('”')
                                    "u" -> parameter?.let { output.append(it.toChar()) }
                                    "bin" -> if (parameter != null && parameter > 0) index = (index + parameter).coerceAtMost(source.length)
                                }
                                if (index < source.length && source[index] == ' ') index++
                                if (word == "u" && index < source.length && source[index] != '\\') index++
                            } else index++
                        }
                    }
                }
                '\r', '\n' -> index++
                else -> {
                    if (!ch.isISOControl()) output.append(ch)
                    index++
                }
            }
        }
        val result = output.toString().trim()
        require(result.isNotBlank()) { "No readable text was found in this RTF document." }
        return result.take(MAX_OUTPUT_CHARS)
    }

    internal fun htmlToPlainText(html: String): String {
        val withoutExecutableContent = html
            .replace(Regex("(?is)<script\\b[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style\\b[^>]*>.*?</style>"), " ")
        val plain = withoutExecutableContent.replace(Regex("(?s)<[^>]*>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
        return Regex("&#(x[0-9a-fA-F]+|[0-9]+);").replace(plain) { match ->
            runCatching {
                val value = match.groupValues[1]
                val codePoint = if (value.startsWith("x", true)) value.substring(1).toInt(16) else value.toInt()
                String(Character.toChars(codePoint))
            }.getOrDefault(match.value)
        }.replace(Regex("[\\t\\r\\n ]+"), " ").trim()
    }

    internal fun extractEpub(bytes: ByteArray): String {
        val output = StringBuilder()
        var expandedBytes = 0
        var entries = 0
        var truncated = false
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                require(entries <= MAX_ARCHIVE_ENTRIES) { "The EPUB archive contains too many entries." }
                val wanted = !entry.isDirectory && entry.name.lowercase().let {
                    it.endsWith(".xhtml") || it.endsWith(".html") || it.endsWith(".htm")
                }
                val data = if (wanted) ByteArrayOutputStream() else null
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    expandedBytes += count
                    require(expandedBytes <= MAX_EXPANDED_BYTES) { "The EPUB archive expands beyond the 32 MB safety limit." }
                    data?.write(buffer, 0, count)
                }
                if (data != null) {
                    val html = String(data.toByteArray(), Charsets.UTF_8)
                    val text = htmlToPlainText(html).trim()
                    if (text.isNotBlank()) {
                        val remaining = MAX_OUTPUT_CHARS - output.length
                        if (text.length > remaining) {
                            output.append(text.take(remaining))
                            truncated = true
                            break
                        }
                        output.append(text).append('\n')
                    }
                    if (output.length >= MAX_OUTPUT_CHARS) {
                        truncated = true
                        break
                    }
                }
                zip.closeEntry()
            }
        }
        val result = output.toString().trim()
        require(result.isNotBlank()) { "No readable XHTML or HTML text was found in this EPUB book." }
        val note = if (truncated) "\n[EPUB text extraction reached the 200,000 character per-document ceiling.]" else ""
        return (result + note).take(MAX_OUTPUT_CHARS)
    }

    internal fun pdfPageLimit(pageCount: Int): Int {
        require(pageCount in 0..5_000) { "PDF page count exceeds the supported 5,000-page safety ceiling." }
        return pageCount
    }

    internal fun extractOfficeXmlText(xml: ByteArray): String {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(xml))
        val all = document.getElementsByTagName("*")
        val parts = ArrayList<String>()
        for (i in 0 until all.length) {
            val node = all.item(i)
            val tag = (node.localName ?: node.nodeName.substringAfter(':')).lowercase()
            if (tag == "t" || tag == "v" || (tag == "p" && node.namespaceURI?.contains("opendocument") == true)) {
                val value = node.textContent?.trim().orEmpty()
                if (value.isNotBlank()) parts += value
            }
        }
        return parts.joinToString("\n").take(MAX_OUTPUT_CHARS)
    }

    private suspend fun analyzeImage(context: Context, uri: Uri): String {
        val image = InputImage.fromFilePath(context, uri)
        val bitmap = decodeBitmapForOcr(context, uri)
        try {
            val sections = mutableListOf<String>()
            val recognized = recognizeAllOfflineScripts(context, image, bitmap)
            if (recognized.isNotBlank()) sections += "Text detected on-device (multi-script OCR):\n$recognized"
            val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
            try {
                val labels = labeler.process(image).await()
                    .sortedByDescending { it.confidence }.take(12)
                    .map { "${it.text} (${"%.2f".format(java.util.Locale.ROOT, it.confidence)})" }
                if (labels.isNotEmpty()) sections += "On-device visual labels (not a full caption):\n" + labels.joinToString(", ")
            } finally { labeler.close() }
            require(sections.isNotEmpty()) { "No text or visual labels could be recognized in this image." }
            sections += "[OCR coverage: ML Kit Latin, Chinese, Devanagari, Japanese and Korean; optional Arabic/Urdu models can be downloaded in Settings and then run offline.]"
            return sections.joinToString("\n\n").take(MAX_OUTPUT_CHARS)
        } finally { bitmap.recycle() }
    }
}
