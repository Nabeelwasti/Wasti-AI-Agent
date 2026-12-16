package ai.wasti.nexus

import android.content.Context
import java.io.File
import java.util.Locale
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

internal data class NexusStorageScanResult(
    val sources: List<NexusAnalysisSource>,
    val entriesVisited: Int,
    val filesExtracted: Int,
    val filesReusedFromIndex: Int,
    val filesAddedOrUpdatedInIndex: Int,
    val filesRemovedFromIndex: Int,
    val filesSkippedAsUnsupported: Int,
    val filesSkippedAsTooLarge: Int,
    val extractionErrors: Int,
    val truncated: Boolean,
    val totalExtractedCharacters: Int,
    val unsupportedFileTypes: Map<String, Int> = emptyMap(),
    val nextOffset: Long = 0L,
    val hasMore: Boolean = false,
    val contentTruncated: Boolean = false,
    val filesSkippedAsInaccessible: Int = 0,
    val cancelled: Boolean = false
)

internal data class NexusStorageScanBudget(
    val maxVisitedEntries: Int,
    val maxFilesExtracted: Int,
    val maxTotalInputBytes: Long,
    val maxTotalExtractedChars: Int,
    val maxAudioTranscriptions: Int,
    val maxAudioTranscriptionBytes: Long
) {
    init {
        require(maxVisitedEntries > 0 && maxFilesExtracted > 0)
        require(maxTotalInputBytes > 0L && maxTotalExtractedChars > 0)
        require(maxAudioTranscriptions >= 0 && maxAudioTranscriptionBytes >= 0L)
    }
}

/**
 * Explicit, bounded, on-device scan of Android shared storage.
 * This is not a background surveillance service and never uploads file contents.
 */
internal object NexusStorageKnowledgeScanner {
    const val MAX_VISITED_ENTRIES = 8_000
    const val MAX_FILES_EXTRACTED = 250
    const val MAX_TOTAL_INPUT_BYTES = 1024L * 1024 * 1024
    const val MAX_TOTAL_EXTRACTED_CHARS = 300_000
    const val MAX_AUDIO_TRANSCRIPTIONS_PER_PAGE = 5
    const val MAX_AUTO_AUDIO_TRANSCRIPTION_BYTES = 100L * 1024 * 1024
    val DEFAULT_BUDGET = NexusStorageScanBudget(
        MAX_VISITED_ENTRIES, MAX_FILES_EXTRACTED, MAX_TOTAL_INPUT_BYTES,
        MAX_TOTAL_EXTRACTED_CHARS, MAX_AUDIO_TRANSCRIPTIONS_PER_PAGE, MAX_AUTO_AUDIO_TRANSCRIPTION_BYTES
    )
    val BACKGROUND_BUDGET = NexusStorageScanBudget(
        maxVisitedEntries = 1_000,
        maxFilesExtracted = 4,
        maxTotalInputBytes = 512L * 1024 * 1024,
        maxTotalExtractedChars = NexusDocumentExtractor.MAX_OUTPUT_CHARS,
        maxAudioTranscriptions = 1,
        maxAudioTranscriptionBytes = 100L * 1024 * 1024
    )
    private const val MAX_TEXT_FILE_BYTES = 4 * 1024 * 1024L
    private val mediaExtensions = setOf("mp4", "mkv", "mov", "webm", "3gp", "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr")
    private val ignoredBinaryExtensions = setOf("gguf", "litertlm", "tflite", "onnx", "safetensors", "apk", "apks", "xapk", "dex", "so", "jar")

    private val supported = setOf(
        "txt", "md", "csv", "json", "xml", "html", "htm", "log", "kt", "kts",
        "java", "py", "js", "ts", "css", "yaml", "yml", "ini", "conf",
        "properties", "sql", "sh", "pdf", "rtf", "epub", "docx", "xlsx", "pptx", "odt",
        "ods", "odp", "jpg", "jpeg", "png", "webp", "heic", "heif",
        "mp4", "mkv", "mov", "webm", "3gp", "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr"
    )
    private val text = setOf(
        "txt", "md", "csv", "json", "xml", "html", "htm", "log", "kt", "kts",
        "java", "py", "js", "ts", "css", "yaml", "yml", "ini", "conf",
        "properties", "sql", "sh"
    )

    private class ScanSession(
        val rootKey: String,
        val iterator: Iterator<File>,
        var nextOffset: Long,
        var pendingFile: File? = null
    )

    @Volatile
    private var activeSession: ScanSession? = null

    internal fun resetActiveSessionAfterFailure() { activeSession = null }

    private const val CHECKPOINT_PREFS = "nexus_storage_scan_checkpoint"
    private const val CHECKPOINT_ROOT = "root_fingerprint"
    private const val CHECKPOINT_OFFSET = "next_offset"

    internal fun resolveResumeOffset(
        requestedOffset: Long,
        savedRootFingerprint: String?,
        savedOffset: Long,
        currentRootFingerprint: String
    ): Long {
        require(requestedOffset >= 0L && savedOffset >= 0L)
        return if (savedRootFingerprint == currentRootFingerprint && savedOffset >= requestedOffset) {
            savedOffset
        } else requestedOffset
    }

    private fun storageRootFingerprint(roots: List<File>): String {
        val identity = roots.joinToString("|") { it.canonicalPath }
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun isSupportedExtension(extension: String): Boolean =
        extension.trim().removePrefix(".").lowercase(Locale.ROOT) in supported

    internal fun maxInputBytesForExtension(extension: String): Long =
        when (extension.trim().removePrefix(".").lowercase(Locale.ROOT)) {
            "pdf" -> NexusDocumentExtractor.MAX_PDF_INPUT_BYTES.toLong()
            in mediaExtensions -> NexusDocumentExtractor.MAX_MEDIA_INPUT_BYTES.toLong()
            else -> NexusDocumentExtractor.MAX_INPUT_BYTES.toLong()
        }

    internal fun shouldIgnoreBinaryFile(file: File): Boolean =
        file.extension.lowercase(Locale.ROOT) in ignoredBinaryExtensions

    internal fun shouldScheduleNextPage(
        hasMore: Boolean,
        workerStopped: Boolean,
        cancellationRequested: Boolean
    ): Boolean = hasMore && !workerStopped && !cancellationRequested

    internal fun shouldContinuePage(
        hasNext: Boolean,
        visited: Int,
        extracted: Int,
        outputChars: Int,
        inputBytes: Long,
        budget: NexusStorageScanBudget,
        cancellationRequested: Boolean
    ): Boolean =
        hasNext && !cancellationRequested &&
            visited < budget.maxVisitedEntries &&
            extracted < budget.maxFilesExtracted &&
            outputChars < budget.maxTotalExtractedChars &&
            inputBytes < budget.maxTotalInputBytes

    internal fun nextPageOffset(startOffset: Long, entriesVisited: Int, deferCurrentFile: Boolean): Long {
        require(startOffset >= 0L && entriesVisited >= 0)
        return startOffset + entriesVisited.toLong() - if (deferCurrentFile) 1L else 0L
    }

    internal fun shouldTranscribeAudioDuringScan(
        extension: String,
        sizeBytes: Long,
        transcribedCount: Int,
        maxTranscriptions: Int = MAX_AUDIO_TRANSCRIPTIONS_PER_PAGE,
        maxBytes: Long = MAX_AUTO_AUDIO_TRANSCRIPTION_BYTES
    ): Boolean =
        extension.trim().removePrefix(".").lowercase(Locale.ROOT) in setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr") &&
            sizeBytes in 1..maxBytes && transcribedCount < maxTranscriptions

    internal fun shouldTranscribeVideoAudioDuringScan(
        extension: String,
        sizeBytes: Long,
        transcribedCount: Int,
        maxTranscriptions: Int = MAX_AUDIO_TRANSCRIPTIONS_PER_PAGE,
        maxBytes: Long = MAX_AUTO_AUDIO_TRANSCRIPTION_BYTES
    ): Boolean =
        extension.trim().removePrefix(".").lowercase(Locale.ROOT) in setOf("mp4", "mkv", "webm", "3gp", "mov") &&
            sizeBytes in 1..maxBytes && transcribedCount < maxTranscriptions

    /** Bounded content sniffing for extensionless and incorrectly named files. */
    internal fun detectFileExtension(file: File): String? {
        val named = file.extension.lowercase(Locale.ROOT)
        if (named in supported) return named
        if (!file.isFile || !file.canRead() || file.length() !in 1..NexusDocumentExtractor.MAX_MEDIA_INPUT_BYTES.toLong()) return null
        val header = runCatching { file.inputStream().use { input ->
            val buffer = ByteArray(32); val count = input.read(buffer)
            if (count < 0) ByteArray(0) else buffer.copyOf(count)
        } }.getOrNull() ?: return null
        fun starts(vararg bytes: Int) = header.size >= bytes.size && bytes.indices.all { (header[it].toInt() and 255) == bytes[it] }
        if (starts(37, 80, 68, 70, 45)) return "pdf"
        if (header.size >= 5 && String(header, 0, 5, Charsets.US_ASCII) == "{\\rtf") return "rtf"
        if (starts(137, 80, 78, 71, 13, 10, 26, 10)) return "png"
        if (starts(255, 216, 255)) return "jpg"
        if (header.size >= 12 && String(header, 0, 4, Charsets.US_ASCII) == "RIFF") {
            when (String(header, 8, 4, Charsets.US_ASCII)) {
                "WEBP" -> return "webp"
                "WAVE" -> return "wav"
            }
        }
        if (header.size >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp") {
            val brand = String(header, 8, 4, Charsets.US_ASCII)
            return when {
                brand.startsWith("M4A") || brand.startsWith("M4B") -> "m4a"
                brand.startsWith("3gp") -> "3gp"
                else -> "mp4"
            }
        }
        if (starts(35, 33, 65, 77, 82)) return "amr"
        if (header.size >= 2 && (header[0].toInt() and 255) == 255 &&
            ((header[1].toInt() and 255) == 241 || (header[1].toInt() and 255) == 249)
        ) return "aac"
        if (starts(73, 68, 51) || starts(255, 251) || starts(255, 243)) return "mp3"
        if (starts(79, 103, 103, 83)) return "ogg"
        if (starts(102, 76, 97, 67)) return "flac"
        if (starts(80, 75, 3, 4)) {
            val office = runCatching { ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence().take(501).toList()
                if (entries.size > 500) return@use null
                val names = entries.map { it.name }.toSet()
                val mime = zip.getEntry("mimetype")?.takeIf { it.size in 1L..160L }?.let { entry ->
                    zip.getInputStream(entry).bufferedReader().use { it.readText() }
                }
                when {
                    "META-INF/container.xml" in names -> "epub"
                    "word/document.xml" in names -> "docx"
                    "xl/workbook.xml" in names -> "xlsx"
                    "ppt/presentation.xml" in names -> "pptx"
                    mime == "application/vnd.oasis.opendocument.text" -> "odt"
                    mime == "application/vnd.oasis.opendocument.spreadsheet" -> "ods"
                    mime == "application/vnd.oasis.opendocument.presentation" -> "odp"
                    "content.xml" in names -> "odt"
                    else -> null
                }
            } }.getOrNull()
            if (office != null) return office
        }
        if (file.length() <= MAX_TEXT_FILE_BYTES) {
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
            if (bytes.isNotEmpty() && bytes.none { it == 0.toByte() }) {
                val decoded = runCatching { StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
                if (decoded != null) {
                    val printable = decoded.count { it == '\n' || it == '\r' || it == '\t' || !it.isISOControl() }
                    if (printable.toDouble() / decoded.length.coerceAtLeast(1) >= 0.90) return "txt"
                }
            }
        }
        return null
    }

    /**
     * Visit likely user-created content before large app/media trees. A plain
     * filesystem walk can spend the entire entry budget in cache-like folders
     * before it reaches Documents, Downloads, photos or messaging exports.
     */
    internal fun walkStorageEntries(root: File): Sequence<File> = sequence {
        val priorityPaths = listOf(
            "Documents", "Download", "DCIM", "Pictures", "Movies", "Music",
            "Recordings", "Podcasts", "Audiobooks", "Bluetooth", "WhatsApp",
            "Telegram", "Android/media"
        )
        val priorityFiles = priorityPaths.map { File(root, it) }
            .filter { it.isDirectory && it.canRead() && NexusFileSearch.isWithinRoot(root, it) }
        val priorityTopLevels = priorityPaths.map { it.substringBefore('/') }.toSet()

        fun File.walkable(): Sequence<File> = walkTopDown().onEnter { directory ->
            val relative = directory.canonicalFile.path.removePrefix(root.path)
                .trimStart(File.separatorChar)
            !isExcludedRelativePath(relative) && directory.canRead() &&
                NexusFileSearch.isWithinRoot(root, directory)
        }

        for (directory in priorityFiles) yieldAll(directory.walkable())
        yieldAll(root.walkTopDown().onEnter { directory ->
            val relative = directory.canonicalFile.path.removePrefix(root.path)
                .trimStart(File.separatorChar)
            val topLevel = relative.substringBefore(File.separatorChar)
            !priorityTopLevels.contains(topLevel) && !isExcludedRelativePath(relative) &&
                directory.canRead() && NexusFileSearch.isWithinRoot(root, directory)
        })
    }

    fun isExcludedRelativePath(path: String): Boolean {
        val normalized = path.replace('\\', '/').trimStart('/')
        val lower = normalized.lowercase(Locale.ROOT)
        return lower == "android/data" || lower.startsWith("android/data/") ||
            lower == "android/obb" || lower.startsWith("android/obb/") ||
            lower.split('/').any {
                it in setOf(
                    ".thumbnails", "cache", "lost+found", "models", "ai-models",
                    "ai_models", "llm", "checkpoints", "weights", "huggingface"
                )
            }
    }

    /**
     * Scans one bounded page. Call again with nextOffset while hasMore is true.
     * Limits apply per page, not to the whole phone; this keeps memory and CPU
     * predictable while allowing a complete multi-page collection scan.
     */
    @Synchronized
    fun scan(
        context: Context,
        startOffset: Long = 0L,
        budget: NexusStorageScanBudget = DEFAULT_BUDGET,
        onProgress: (visited: Int, extracted: Int) -> Unit = { _, _ -> },
        shouldCancel: () -> Boolean = { false }
    ): NexusStorageScanResult {
        require(startOffset >= 0L) { "The storage scan cursor cannot be negative." }
        require(budget.maxVisitedEntries > 0 && budget.maxFilesExtracted > 0)
        check(NexusFileSearch.hasAccess()) { "Android All files access is required before scanning shared storage." }
        val roots = NexusStorageRoots.readableRoots(context)
        check(roots.isNotEmpty()) { "No readable shared-storage volume is available." }

        val sources = mutableListOf<NexusAnalysisSource>()
        val cachedLookup = NexusEncryptedDocumentIndex.openLookup(context)
        val changedDocuments = mutableListOf<NexusIndexDocument>()
        var reusedFromIndex = 0
        var visited = 0
        var extracted = 0
        var audioTranscriptions = 0
        var audioTranscriptionPermissionBlocked = false
        var unsupported = 0
        val unsupportedTypes = linkedMapOf<String, Int>()
        var tooLarge = 0
        var inaccessible = 0
        var errors = 0
        var inputBytes = 0L
        var outputChars = 0
        var contentTruncated = false
        var deferCurrentFile = false
        var fileForDeferredPage: File? = null

        val rootKey = roots.joinToString("|") { it.canonicalPath }
        val checkpoint = context.applicationContext.getSharedPreferences(CHECKPOINT_PREFS, Context.MODE_PRIVATE)
        val rootFingerprint = storageRootFingerprint(roots)
        val effectiveStartOffset = resolveResumeOffset(
            requestedOffset = startOffset,
            savedRootFingerprint = checkpoint.getString(CHECKPOINT_ROOT, null),
            savedOffset = checkpoint.getLong(CHECKPOINT_OFFSET, 0L),
            currentRootFingerprint = rootFingerprint
        )
        val session = activeSession?.takeIf { it.rootKey == rootKey && it.nextOffset == effectiveStartOffset }
            ?: ScanSession(
                rootKey = rootKey,
                iterator = roots.asSequence().flatMap { root -> walkStorageEntries(root) }
                    .drop(effectiveStartOffset.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    .iterator(),
                nextOffset = effectiveStartOffset
            ).also { activeSession = it }
        val entries = session.iterator

        while (
            shouldContinuePage(
                hasNext = session.pendingFile != null || entries.hasNext(),
                visited = visited,
                extracted = extracted,
                outputChars = outputChars,
                inputBytes = inputBytes,
                budget = budget,
                cancellationRequested = shouldCancel()
            )
        ) {
            val file = session.pendingFile?.also { session.pendingFile = null } ?: entries.next()
            visited++
            try {
                val root = roots.firstOrNull { NexusFileSearch.isWithinRoot(it, file) } ?: continue
                if (!file.isFile) continue
                if (!file.canRead()) {
                    inaccessible++
                    continue
                }
                if (shouldIgnoreBinaryFile(file)) continue
                val extension = detectFileExtension(file)
                if (extension == null) {
                    unsupported++
                    val label = file.extension.lowercase(Locale.ROOT).take(24).ifBlank { "[no extension]" }
                    unsupportedTypes[label] = (unsupportedTypes[label] ?: 0) + 1
                    continue
                }
                if (extension in ignoredBinaryExtensions) continue

                val perFileLimit = maxInputBytesForExtension(extension)
                if (file.length() <= 0L || file.length() > perFileLimit ||
                    (extension in text && file.length() > MAX_TEXT_FILE_BYTES)
                ) {
                    tooLarge++
                    continue
                }
                if (inputBytes + file.length() > budget.maxTotalInputBytes) {
                    // This file may fit on a fresh page. Keep it as the next
                    // cursor item instead of misclassifying it as too large.
                    deferCurrentFile = true
                    fileForDeferredPage = file
                    break
                }

                inputBytes += file.length()
                val canonicalPath = file.canonicalPath
                val contentSha256 = try {
                    NexusEncryptedDocumentIndex.sha256(file)
                } catch (_: Exception) {
                    errors++
                    continue
                }
                val cached = cachedLookup.find(canonicalPath)
                if (cached != null && cached.metadata.sizeBytes == file.length() &&
                    cached.metadata.modifiedAt == file.lastModified() &&
                    cached.metadata.contentSha256 == contentSha256 && cached.text.isNotBlank()
                ) {
                    val remaining = budget.maxTotalExtractedChars - outputChars
                    if (cached.text.length > remaining) {
                        deferCurrentFile = true
                        fileForDeferredPage = file
                        break
                    }
                    sources += NexusAnalysisSource(file.name.take(180), canonicalPath.take(700), cached.text)
                    outputChars += cached.text.length
                    extracted++
                    if (cached.text.length >= NexusDocumentExtractor.MAX_OUTPUT_CHARS ||
                        cached.text.contains("Scanned-page OCR is limited") ||
                        cached.text.contains("Text extraction reached")
                    ) contentTruncated = true
                    reusedFromIndex++
                    continue
                }

                val content = try {
                    when {
                        extension in text -> NexusFileSearch.readTextBounded(file)?.first?.take(NexusDocumentExtractor.MAX_OUTPUT_CHARS)
                        extension in setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr") &&
                            !audioTranscriptionPermissionBlocked &&
                            shouldTranscribeAudioDuringScan(extension, file.length(), audioTranscriptions, budget.maxAudioTranscriptions, budget.maxAudioTranscriptionBytes) -> {
                            audioTranscriptions++
                            try {
                                NexusDocumentExtractor.extractFileForSearch(context, file, extension)
                            } catch (transcriptionError: Exception) {
                                if (transcriptionError is SecurityException) audioTranscriptionPermissionBlocked = true
                                errors++
                                NexusDocumentExtractor.extractAudioMetadataForSearch(file)
                            }
                        }
                        extension in setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr") ->
                            NexusDocumentExtractor.extractAudioMetadataForSearch(file)
                        extension in setOf("mp4", "mkv", "webm", "3gp", "mov") &&
                            !audioTranscriptionPermissionBlocked &&
                            shouldTranscribeVideoAudioDuringScan(extension, file.length(), audioTranscriptions, budget.maxAudioTranscriptions, budget.maxAudioTranscriptionBytes) -> {
                            audioTranscriptions++
                            try {
                                NexusDocumentExtractor.extractFileForSearch(context, file, extension, transcribeVideoAudio = true)
                            } catch (transcriptionError: Exception) {
                                if (transcriptionError is SecurityException) audioTranscriptionPermissionBlocked = true
                                errors++
                                runCatching {
                                    NexusDocumentExtractor.extractFileForSearch(context, file, extension, transcribeVideoAudio = false)
                                }.getOrNull()
                            }
                        }
                        else -> NexusDocumentExtractor.extractFileForSearch(context, file, extension)
                    }
                } catch (_: Exception) {
                    errors++
                    null
                }

                if (!content.isNullOrBlank()) {
                    val remaining = budget.maxTotalExtractedChars - outputChars
                    if (content.length > remaining) {
                        // Do not cache a partial document as if it were complete. Leave
                        // the cursor on this file so the next page retries it with a
                        // fresh extraction budget.
                        deferCurrentFile = true
                        fileForDeferredPage = file
                        break
                    }
                    sources += NexusAnalysisSource(
                        name = file.name.take(180),
                        path = canonicalPath.take(700),
                        text = content
                    )
                    changedDocuments += NexusEncryptedDocumentIndex.createDocument(file, content, contentSha256)
                    outputChars += content.length
                    extracted++
                    if (content.length >= NexusDocumentExtractor.MAX_OUTPUT_CHARS ||
                        content.contains("Scanned-page OCR is limited") ||
                        content.contains("Text extraction reached")
                    ) contentTruncated = true
                }
            } finally {
                onProgress(visited, extracted)
            }
        }

        if (deferCurrentFile) session.pendingFile = fileForDeferredPage
        val hasMore = session.pendingFile != null || entries.hasNext()
        val cancelled = shouldCancel() && hasMore
        val nextOffset = nextPageOffset(effectiveStartOffset, visited, deferCurrentFile)
        session.nextOffset = nextOffset
        if (!hasMore) activeSession = null
        val indexDelta = try {
            NexusEncryptedDocumentIndex.merge(
                context,
                changedDocuments,
                pruneMissingFiles = !hasMore
            )
        } catch (error: Exception) {
            activeSession = null
            throw error
        }

        // Commit the cursor only after the encrypted index transaction succeeds.
        // If the process dies mid-page, the previous cursor is replayed idempotently.
        val checkpointWrite = if (hasMore) {
            checkpoint.edit()
                .putString(CHECKPOINT_ROOT, rootFingerprint)
                .putLong(CHECKPOINT_OFFSET, nextOffset)
                .commit()
        } else {
            checkpoint.edit()
                .remove(CHECKPOINT_ROOT)
                .remove(CHECKPOINT_OFFSET)
                .commit()
        }
        check(checkpointWrite) {
            "The storage scan checkpoint could not be saved. The encrypted index is safe; retry to resume this page."
        }

        return NexusStorageScanResult(
            sources = sources,
            entriesVisited = visited,
            filesExtracted = extracted,
            filesReusedFromIndex = reusedFromIndex,
            filesAddedOrUpdatedInIndex = indexDelta.changed.size,
            filesRemovedFromIndex = indexDelta.removedPaths.size,
            filesSkippedAsUnsupported = unsupported,
            filesSkippedAsTooLarge = tooLarge,
            extractionErrors = errors,
            truncated = hasMore || contentTruncated,
            totalExtractedCharacters = outputChars,
            unsupportedFileTypes = unsupportedTypes.toMap(),
            nextOffset = nextOffset,
            hasMore = hasMore,
            contentTruncated = contentTruncated,
            filesSkippedAsInaccessible = inaccessible,
            cancelled = cancelled
        )
    }
}
