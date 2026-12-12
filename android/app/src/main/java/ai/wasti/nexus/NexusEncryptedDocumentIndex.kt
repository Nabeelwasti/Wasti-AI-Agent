package ai.wasti.nexus

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class NexusIndexMetadata(
    val path: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val contentSha256: String
)

internal data class NexusIndexDocument(
    val metadata: NexusIndexMetadata,
    val name: String,
    val mime: String,
    val text: String
) {
    val path: String get() = metadata.path
}

internal data class NexusIndexDelta(
    val changed: List<NexusIndexMetadata>,
    val unchanged: List<NexusIndexMetadata>,
    val removedPaths: List<String>
)

internal object NexusIndexDeltaPlanner {
    fun plan(
        previous: Collection<NexusIndexMetadata>,
        current: Collection<NexusIndexMetadata>
    ): NexusIndexDelta {
        val oldByPath = previous.associateBy { it.path }
        val currentByPath = current.associateBy { it.path }
        val changed = current.filter { oldByPath[it.path] != it }
        val unchanged = current.filter { oldByPath[it.path] == it }
        val removed = oldByPath.keys.filterNot(currentByPath::containsKey).sorted()
        return NexusIndexDelta(changed, unchanged, removed)
    }
}

/**
 * Local encrypted full-text index for user-visible shared-storage documents.
 *
 * The entire index is encrypted with an AES-256-GCM key held by Android Keystore.
 * It lives in noBackupFilesDir, is never synced, and is never sent to an AI provider.
 * A file is considered reusable only while its canonical path, byte size and modified
 * timestamp still match. New/changed files are re-extracted on the next explicit scan.
 */
internal object NexusEncryptedDocumentIndex {
    private const val KEY_ALIAS = "wasti_nexus_document_index_v1"
    private const val FORMAT_VERSION = 1
    private const val MAX_INDEX_BYTES = 16 * 1024 * 1024
    private const val MAX_DOCUMENT_TEXT = 200_000
    private const val MAGIC = 0x4E584931 // NXI1

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "nexus-document-index.enc"))

    @Synchronized
    fun load(context: Context): List<NexusIndexDocument> {
        val atomic = file(context)
        if (!atomic.baseFile.exists()) return emptyList()
        val encrypted = atomic.openRead().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_INDEX_BYTES) { "The encrypted knowledge index is unexpectedly large." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val input = DataInputStream(encrypted.inputStream())
        require(input.readInt() == MAGIC) { "The knowledge index format is not recognized." }
        require(input.readInt() == FORMAT_VERSION) { "The knowledge index needs a newer app version." }
        val ivSize = input.readInt()
        require(ivSize == 12) { "The encrypted knowledge index header is invalid." }
        val iv = ByteArray(ivSize).also(input::readFully)
        val ciphertext = ByteArray(input.available()).also(input::readFully)
        require(ciphertext.isNotEmpty()) { "The encrypted knowledge index is empty or damaged." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val plain = cipher.doFinal(ciphertext)
        val root = JSONObject(String(plain, Charsets.UTF_8))
        require(root.optInt("version") == FORMAT_VERSION) { "The knowledge index schema is not supported." }
        val documents = root.optJSONArray("documents") ?: JSONArray()
        return buildList {
            for (i in 0 until documents.length()) {
                val item = documents.optJSONObject(i) ?: continue
                val path = item.optString("path")
                val text = item.optString("text")
                if (path.isBlank() || text.isBlank()) continue
                add(
                    NexusIndexDocument(
                        metadata = NexusIndexMetadata(
                            path = path,
                            sizeBytes = item.optLong("sizeBytes"),
                            modifiedAt = item.optLong("modifiedAt"),
                            contentSha256 = item.optString("sha256")
                        ),
                        name = item.optString("name").take(180),
                        mime = item.optString("mime").ifBlank { "application/octet-stream" },
                        text = text.take(MAX_DOCUMENT_TEXT)
                    )
                )
            }
        }
    }

    @Synchronized
    fun merge(
        context: Context,
        updates: Collection<NexusIndexDocument>,
        pruneMissingFiles: Boolean
    ): NexusIndexDelta {
        val existing = load(context)
        val merged = existing.associateBy { it.path }.toMutableMap()
        updates.forEach { document ->
            require(document.path.isNotBlank() && document.text.isNotBlank())
            require(document.text.length <= MAX_DOCUMENT_TEXT)
            merged[document.path] = document
        }
        val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
        merged.toMap().forEach { (path, document) ->
            val candidate = File(path)
            val missing = !candidate.exists() || !candidate.isFile
            val changed = candidate.isFile && (
                candidate.length() != document.metadata.sizeBytes ||
                    candidate.lastModified() != document.metadata.modifiedAt
                )
            if (!NexusFileSearch.isWithinRoot(root, candidate) || changed ||
                (missing && pruneMissingFiles)
            ) {
                // A stale excerpt must never be returned for a file that has changed.
                // Missing paths are pruned only after a complete scan; changed paths
                // and paths outside shared storage are invalidated immediately.
                merged.remove(path)
            }
        }
        val current = merged.values.sortedBy { it.path }
        val delta = NexusIndexDeltaPlanner.plan(
            existing.map { it.metadata },
            current.map { it.metadata }
        )
        write(context, current)
        return delta
    }

    @Synchronized
    fun search(context: Context, prompt: String): List<NexusFileHit> {
        val terms = NexusFileSearch.queryTerms(prompt)
        if (terms.isEmpty()) return emptyList()
        val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
        val candidates = load(context).mapNotNull { document ->
            val file = File(document.path)
            if (!NexusFileSearch.isWithinRoot(root, file) || !file.isFile ||
                !NexusStorageKnowledgeScanner.isSupportedExtension(file.extension) ||
                file.length() != document.metadata.sizeBytes ||
                file.lastModified() != document.metadata.modifiedAt ||
                runCatching { sha256(file) != document.metadata.contentSha256 }.getOrDefault(true)
            ) return@mapNotNull null
            val lower = document.text.lowercase()
            val name = document.name.lowercase()
            val nameScore = terms.sumOf { if (name.contains(it)) 12 else 0 }
            val contentScore = terms.sumOf { NexusFileSearch.countOccurrences(lower, it) * 2 }
            val score = nameScore + contentScore
            if (score <= 0) return@mapNotNull null
            val firstMatch = terms.map { lower.indexOf(it) }.filter { it >= 0 }.minOrNull()
            val start = ((firstMatch ?: 0) - 240).coerceAtLeast(0)
            score to NexusFileHit(
                name = document.name,
                path = document.path,
                mime = document.mime,
                sizeBytes = document.metadata.sizeBytes,
                modifiedAt = document.metadata.modifiedAt,
                excerpt = document.text.substring(start, (start + 900).coerceAtMost(document.text.length))
            )
        }
        val ordered = if (NexusFileSearch.wantsLatest(prompt)) {
            candidates.sortedWith(compareByDescending<Pair<Int, NexusFileHit>> { it.second.modifiedAt }.thenByDescending { it.first })
        } else {
            candidates.sortedWith(compareByDescending<Pair<Int, NexusFileHit>> { it.first }.thenByDescending { it.second.modifiedAt })
        }
        return ordered.take(NexusFileSearch.requestedResultLimit(prompt)).map { it.second }
    }

    fun createDocument(file: File, text: String, contentSha256: String? = null): NexusIndexDocument {
        val canonical = file.canonicalFile
        val extension = canonical.extension.lowercase()
        return NexusIndexDocument(
            metadata = NexusIndexMetadata(
                path = canonical.path,
                sizeBytes = canonical.length(),
                modifiedAt = canonical.lastModified(),
                contentSha256 = contentSha256 ?: sha256(canonical)
            ),
            name = canonical.name.take(180),
            mime = mimeFor(extension),
            text = text.take(MAX_DOCUMENT_TEXT)
        )
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun write(context: Context, documents: List<NexusIndexDocument>) {
        val json = JSONObject().put("version", FORMAT_VERSION).put("documents", JSONArray().apply {
            documents.forEach { document ->
                put(JSONObject()
                    .put("path", document.path)
                    .put("name", document.name)
                    .put("mime", document.mime)
                    .put("sizeBytes", document.metadata.sizeBytes)
                    .put("modifiedAt", document.metadata.modifiedAt)
                    .put("sha256", document.metadata.contentSha256)
                    .put("text", document.text))
            }
        }).toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ciphertext = cipher.doFinal(json)
        val bytes = ByteArrayOutputStream().use { output ->
            DataOutputStream(output).use { data ->
                data.writeInt(MAGIC)
                data.writeInt(FORMAT_VERSION)
                data.writeInt(cipher.iv.size)
                data.write(cipher.iv)
                data.write(ciphertext)
            }
            output.toByteArray()
        }
        require(bytes.size <= MAX_INDEX_BYTES) { "The encrypted knowledge index is too large to store safely." }
        val atomic = file(context)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun mimeFor(extension: String): String = when (extension) {
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "txt", "log" -> "text/plain"
        "md" -> "text/markdown"
        "csv" -> "text/csv"
        "json" -> "application/json"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        else -> "application/octet-stream"
    }
}
