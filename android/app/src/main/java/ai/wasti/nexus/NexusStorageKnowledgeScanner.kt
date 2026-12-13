package ai.wasti.nexus

import android.content.Context
import java.io.File
import java.util.Locale

internal enum class NexusFileCoverageStatus {
    EXTRACTED, REUSED, UNSUPPORTED, TOO_LARGE, UNREADABLE, EMPTY, EXTRACTION_ERROR, LIMIT_REACHED
}

internal data class NexusFileCoverage(
    val name: String,
    val path: String,
    val status: NexusFileCoverageStatus,
    val sizeBytes: Long,
    val extractedCharacters: Int = 0,
    val detail: String = ""
)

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
    val coverageRecords: List<NexusFileCoverage> = emptyList()
)

/**
 * Explicit, bounded, on-device scan of Android shared storage.
 * This is not a background surveillance service and never uploads file contents.
 */
internal object NexusStorageKnowledgeScanner {
    const val MAX_VISITED_ENTRIES = 8_000
    const val MAX_FILES_EXTRACTED = 250
    const val MAX_TOTAL_INPUT_BYTES = 160L * 1024 * 1024
    const val MAX_TOTAL_EXTRACTED_CHARS = 300_000
    private const val MAX_TEXT_FILE_BYTES = 128 * 1024L

    private val supported = setOf(
        "txt", "md", "csv", "json", "xml", "html", "htm", "log", "kt", "kts",
        "java", "py", "js", "ts", "css", "yaml", "yml", "ini", "conf",
        "properties", "sql", "sh", "pdf", "docx", "xlsx", "pptx", "odt",
        "ods", "odp", "jpg", "jpeg", "png", "webp"
    )
    private val text = setOf(
        "txt", "md", "csv", "json", "xml", "html", "htm", "log", "kt", "kts",
        "java", "py", "js", "ts", "css", "yaml", "yml", "ini", "conf",
        "properties", "sql", "sh"
    )

    fun isSupportedExtension(extension: String): Boolean =
        extension.trim().removePrefix(".").lowercase(Locale.ROOT) in supported

    fun isExcludedRelativePath(path: String): Boolean {
        val normalized = path.replace('\\', '/').trimStart('/')
        val lower = normalized.lowercase(Locale.ROOT)
        return lower == "android/data" || lower.startsWith("android/data/") ||
            lower == "android/obb" || lower.startsWith("android/obb/") ||
            lower.split('/').any { it in setOf(".thumbnails", "cache", "lost+found") }
    }

    fun scan(
        context: Context,
        onProgress: (visited: Int, extracted: Int) -> Unit = { _, _ -> }
    ): NexusStorageScanResult {
        check(NexusFileSearch.hasAccess()) { "Android All files access is required before scanning shared storage." }
        val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
        check(root.isDirectory && root.canRead()) { "Shared storage is not readable." }

        val sources = mutableListOf<NexusAnalysisSource>()
        val coverageRecords = mutableListOf<NexusFileCoverage>()
        fun recordCoverage(
            file: File,
            status: NexusFileCoverageStatus,
            detail: String = "",
            extractedCharacters: Int = 0
        ) {
            val path = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath).take(700)
            coverageRecords += NexusFileCoverage(
                name = file.name.take(180),
                path = path,
                status = status,
                sizeBytes = runCatching { file.length() }.getOrDefault(0L),
                extractedCharacters = extractedCharacters,
                detail = detail.take(240)
            )
        }
        val cachedByPath = NexusEncryptedDocumentIndex.load(context).associateBy { it.path }
        val changedDocuments = mutableListOf<NexusIndexDocument>()
        var reusedFromIndex = 0
        var visited = 0
        var extracted = 0
        var unsupported = 0
        var tooLarge = 0
        var errors = 0
        var inputBytes = 0L
        var outputChars = 0
        var truncated = false

        root.walkTopDown().onEnter { directory ->
            val relative = directory.canonicalFile.path.removePrefix(root.path).trimStart(File.separatorChar)
            !isExcludedRelativePath(relative) && directory.canRead() &&
                NexusFileSearch.isWithinRoot(root, directory)
        }.take(MAX_VISITED_ENTRIES).forEach { file ->
            visited++
            if (!NexusFileSearch.isWithinRoot(root, file)) return@forEach
            if (!file.isFile || !file.canRead()) {
                if (file.isFile) recordCoverage(file, NexusFileCoverageStatus.UNREADABLE, "File is not readable.")
                onProgress(visited, extracted)
                return@forEach
            }
            val extension = file.extension.lowercase(Locale.ROOT)
            if (!isSupportedExtension(extension)) {
                unsupported++
                recordCoverage(file, NexusFileCoverageStatus.UNSUPPORTED, "Unsupported file extension: .$extension")
                onProgress(visited, extracted)
                return@forEach
            }
            if (extracted >= MAX_FILES_EXTRACTED || outputChars >= MAX_TOTAL_EXTRACTED_CHARS) {
                truncated = true
                recordCoverage(file, NexusFileCoverageStatus.LIMIT_REACHED, "Scan file-count or extracted-character limit reached.")
                return@forEach
            }
            if (file.length() <= 0L || file.length() > NexusDocumentExtractor.MAX_INPUT_BYTES ||
                inputBytes + file.length() > MAX_TOTAL_INPUT_BYTES ||
                (extension in text && file.length() > MAX_TEXT_FILE_BYTES)
            ) {
                tooLarge++
                val reason = when {
                    file.length() <= 0L -> "Empty file."
                    file.length() > NexusDocumentExtractor.MAX_INPUT_BYTES -> "File exceeds the per-file extraction limit."
                    inputBytes + file.length() > MAX_TOTAL_INPUT_BYTES -> "Total scan input-byte limit reached."
                    extension in text && file.length() > MAX_TEXT_FILE_BYTES -> "Text file exceeds the text extraction limit."
                    else -> "File exceeds a configured scan limit."
                }
                val status = if (file.length() <= 0L) NexusFileCoverageStatus.EMPTY else NexusFileCoverageStatus.TOO_LARGE
                recordCoverage(file, status, reason)
                onProgress(visited, extracted)
                return@forEach
            }

            inputBytes += file.length()
            val canonicalPath = file.canonicalPath
            val contentSha256 = try {
                NexusEncryptedDocumentIndex.sha256(file)
            } catch (error: Exception) {
                errors++
                recordCoverage(file, NexusFileCoverageStatus.EXTRACTION_ERROR, "SHA-256 failed: ${error.message.orEmpty()}")
                onProgress(visited, extracted)
                return@forEach
            }
            val cached = cachedByPath[canonicalPath]
            if (cached != null && cached.metadata.sizeBytes == file.length() &&
                cached.metadata.modifiedAt == file.lastModified() &&
                cached.metadata.contentSha256 == contentSha256 && cached.text.isNotBlank()
            ) {
                val bounded = cached.text.take(MAX_TOTAL_EXTRACTED_CHARS - outputChars)
                if (bounded.isNotBlank()) {
                    sources += NexusAnalysisSource(file.name.take(180), canonicalPath.take(700), bounded)
                    outputChars += bounded.length
                    extracted++
                    reusedFromIndex++
                    recordCoverage(file, NexusFileCoverageStatus.REUSED, "Unchanged file reused from encrypted index.", bounded.length)
                }
                if (coverageRecords.none { it.path == canonicalPath }) {
                    recordCoverage(file, NexusFileCoverageStatus.EMPTY, "No reusable text was present in the encrypted index.")
                }
                onProgress(visited, extracted)
                return@forEach
            }

            val content = try {
                if (extension in text) NexusFileSearch.readTextBounded(file)?.first
                else NexusDocumentExtractor.extractFileForSearch(context, file)
            } catch (error: Exception) {
                errors++
                recordCoverage(file, NexusFileCoverageStatus.EXTRACTION_ERROR, "Extraction failed: ${error.message.orEmpty()}")
                null
            }
            if (!content.isNullOrBlank()) {
                val remaining = MAX_TOTAL_EXTRACTED_CHARS - outputChars
                val bounded = content.take(remaining)
                if (bounded.isNotBlank()) {
                    sources += NexusAnalysisSource(
                        name = file.name.take(180),
                        path = canonicalPath.take(700),
                        text = bounded
                    )
                    changedDocuments += NexusEncryptedDocumentIndex.createDocument(file, bounded, contentSha256)
                    outputChars += bounded.length
                    extracted++
                    if (bounded.length < content.length) truncated = true
                    recordCoverage(
                        file,
                        NexusFileCoverageStatus.EXTRACTED,
                        if (bounded.length < content.length) "Extracted text was truncated by the collection character limit." else "Text extracted successfully.",
                        bounded.length
                    )
                }
            } else if (coverageRecords.none { it.path == canonicalPath }) {
                recordCoverage(file, NexusFileCoverageStatus.EMPTY, "No text could be extracted from this file.")
            }
            onProgress(visited, extracted)
        }
        if (visited >= MAX_VISITED_ENTRIES || extracted >= MAX_FILES_EXTRACTED ||
            outputChars >= MAX_TOTAL_EXTRACTED_CHARS || inputBytes >= MAX_TOTAL_INPUT_BYTES
        ) truncated = true

        val indexDelta = NexusEncryptedDocumentIndex.merge(
            context,
            changedDocuments,
            pruneMissingFiles = !truncated
        )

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
            truncated = truncated,
            totalExtractedCharacters = outputChars,
            coverageRecords = coverageRecords.toList()
        )
    }
}
