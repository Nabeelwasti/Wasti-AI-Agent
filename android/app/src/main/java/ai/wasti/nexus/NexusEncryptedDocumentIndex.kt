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
 * Transactional, sharded, encrypted full-text index for shared-storage documents.
 *
 * Each immutable shard is encrypted with AES-256-GCM using an Android Keystore key.
 * An AtomicFile manifest switches the active shard set only after every new shard
 * has been written successfully. A failed update therefore leaves the previous
 * index readable. The legacy monolithic index is read and migrated on the next merge.
 */
internal object NexusEncryptedDocumentIndex {
    private const val KEY_ALIAS = "wasti_nexus_document_index_v1"
    private const val FORMAT_VERSION = 2
    private const val LEGACY_FORMAT_VERSION = 1
    private const val MAX_SHARD_BYTES = 16 * 1024 * 1024
    private const val MAX_DOCUMENT_TEXT = 200_000
    private const val MAGIC = 0x4E584932 // NXI2
    private const val LEGACY_MAGIC = 0x4E584931 // NXI1
    private const val SHARD_HASH_CHARS = 3

    private fun legacyFile(context: Context) =
        AtomicFile(File(context.noBackupFilesDir, "nexus-document-index.enc"))

    private fun indexRoot(context: Context) =
        File(context.noBackupFilesDir, "nexus-document-index-v2")

    private fun shardDirectory(context: Context) =
        File(indexRoot(context), "shards")

    private fun manifestFile(context: Context) =
        AtomicFile(File(indexRoot(context), "manifest.json"))

    private fun validatedShardFile(directory: File, bucket: String, fileName: String): File {
        require(bucket.matches(Regex("[a-f0-9]{3}"))) { "The knowledge index manifest has an invalid shard key." }
        require(fileName.matches(Regex("[a-f0-9]{3}-[a-f0-9]{64}\\.enc")) && fileName.startsWith("$bucket-")) {
            "The knowledge index manifest contains an invalid shard filename."
        }
        val file = File(directory, fileName)
        require(file.parentFile?.canonicalFile == directory.canonicalFile) {
            "The knowledge index shard path is invalid."
        }
        return file
    }

    /** Stable 12-bit partition key; exposed internally for deterministic tests. */
    internal fun shardId(path: String): String =
        sha256(path.toByteArray(Charsets.UTF_8)).take(SHARD_HASH_CHARS)

    @Synchronized
    fun load(context: Context): List<NexusIndexDocument> {
        val manifest = readManifest(context)
        if (manifest == null) return readLegacyIndex(context)
        val directory = shardDirectory(context)
        val documents = mutableListOf<NexusIndexDocument>()
        val seenPaths = HashSet<String>()
        manifest.toSortedMap().forEach { (bucket, fileName) ->
            val shard = validatedShardFile(directory, bucket, fileName)
            require(shard.isFile) { "A knowledge index shard is missing." }
            val bucketDocuments = readShard(shard)
            bucketDocuments.forEach { document ->
                require(shardId(document.path) == bucket) { "A document is stored in the wrong knowledge index shard." }
                require(seenPaths.add(document.path)) { "The knowledge index contains a duplicate document path." }
                documents += document
            }
        }
        return documents.sortedBy { it.path }
    }

    @Synchronized
    fun merge(
        context: Context,
        updates: Collection<NexusIndexDocument>,
        pruneMissingFiles: Boolean
    ): NexusIndexDelta {
        val manifest = readManifest(context)
        val legacyBuckets = if (manifest == null) readLegacyIndex(context).groupBy { shardId(it.path) } else emptyMap()
        val active = manifest?.toMutableMap() ?: mutableMapOf()
        val updatesByBucket = updates.groupBy { shardId(it.path) }
        val roots = NexusStorageRoots.readableRoots(context)
        val previousMetadata = mutableListOf<NexusIndexMetadata>()
        val currentMetadata = mutableListOf<NexusIndexMetadata>()
        val directory = shardDirectory(context)
        require(directory.exists() || directory.mkdirs()) { "Could not create the encrypted knowledge index directory." }

        // During ordinary pages, touch only buckets containing new or changed
        // documents. Reconcile every shard once, on the final page, to prune
        // removed/changed paths without rescanning the whole index per page.
        val bucketKeys = if (pruneMissingFiles || manifest == null) manifest.orEmpty().keys else emptySet()
        val buckets = (bucketKeys + legacyBuckets.keys + updatesByBucket.keys).toSortedSet()
        if (buckets.isEmpty()) return NexusIndexDelta(emptyList(), emptyList(), emptyList())
        buckets.forEach { bucket ->
            val oldDocuments = when {
                manifest != null -> manifest[bucket]?.let { readShard(validatedShardFile(directory, bucket, it)) }.orEmpty()
                else -> legacyBuckets[bucket].orEmpty()
            }
            previousMetadata += oldDocuments.map { it.metadata }
            val merged = oldDocuments.associateBy { it.path }.toMutableMap()

            oldDocuments.forEach { document ->
                val candidate = File(document.path)
                val missing = !candidate.exists() || !candidate.isFile
                val changed = candidate.isFile && (
                    candidate.length() != document.metadata.sizeBytes ||
                        candidate.lastModified() != document.metadata.modifiedAt
                    )
                val withinRoot = NexusFileSearch.isWithinAnyRoot(roots, candidate)
                val contentChanged = pruneMissingFiles && withinRoot && candidate.isFile &&
                    runCatching { sha256(candidate) != document.metadata.contentSha256 }.getOrDefault(true)
                if (!withinRoot || changed || contentChanged || (missing && pruneMissingFiles)) {
                    // A stale excerpt must never be returned for a changed file.
                    merged.remove(document.path)
                }
            }

            updatesByBucket[bucket].orEmpty().forEach { document ->
                require(document.path.isNotBlank() && document.text.isNotBlank())
                require(document.text.length <= MAX_DOCUMENT_TEXT)
                require(NexusFileSearch.isWithinAnyRoot(roots, File(document.path))) {
                    "An indexed document is outside readable shared storage."
                }
                merged[document.path] = document
            }

            val newDocuments = merged.values.sortedBy { it.path }
            currentMetadata += newDocuments.map { it.metadata }
            if (newDocuments.isEmpty()) {
                active.remove(bucket)
            } else if (oldDocuments != newDocuments || bucket !in active) {
                active[bucket] = writeShard(directory, bucket, newDocuments)
            }
        }

        // The manifest is the atomic transaction commit point. A failed shard or
        // manifest write leaves the prior index generation active and readable.
        writeManifest(context, active.toSortedMap())
        val retained = active.values.toSet()
        directory.listFiles()?.filter { it.isFile && (it.name.endsWith(".enc") || it.name.endsWith(".bak")) && it.name !in retained }
            ?.forEach { it.delete() }
        legacyFile(context).baseFile.takeIf { it.exists() }?.delete()

        return NexusIndexDeltaPlanner.plan(previousMetadata, currentMetadata)
    }

    @Synchronized
    fun search(context: Context, prompt: String): List<NexusFileHit> {
        val terms = NexusFileSearch.queryTerms(prompt)
        if (terms.isEmpty()) return emptyList()
        val reader = openReader(context)
        val resultLimit = NexusFileSearch.requestedResultLimit(prompt).coerceIn(1, 200)
        val candidateLimit = (resultLimit * 8).coerceAtMost(2_000)
        val latestFirst = NexusFileSearch.wantsLatest(prompt)
        val candidates = mutableListOf<Pair<Int, NexusFileHit>>()
        fun orderedCandidates(): List<Pair<Int, NexusFileHit>> =
            if (latestFirst) {
                candidates.sortedWith(compareByDescending<Pair<Int, NexusFileHit>> { it.second.modifiedAt }.thenByDescending { it.first })
            } else {
                candidates.sortedWith(compareByDescending<Pair<Int, NexusFileHit>> { it.first }.thenByDescending { it.second.modifiedAt })
            }

        while (true) {
            val documents = reader.nextPage(32)
            if (documents.isEmpty()) break
            documents.forEach { document ->
                val lower = document.text.lowercase()
                val name = document.name.lowercase()
                val nameScore = terms.sumOf { if (name.contains(it)) 12 else 0 }
                val contentScore = terms.sumOf { NexusFileSearch.countOccurrences(lower, it) * 2 }
                val score = nameScore + contentScore
                if (score > 0) {
                    val firstMatch = terms.map { lower.indexOf(it) }.filter { it >= 0 }.minOrNull()
                    val start = ((firstMatch ?: 0) - 240).coerceAtLeast(0)
                    candidates += score to NexusFileHit(
                        name = document.name,
                        path = document.path,
                        mime = document.mime,
                        sizeBytes = document.metadata.sizeBytes,
                        modifiedAt = document.metadata.modifiedAt,
                        excerpt = document.text.substring(start, (start + 900).coerceAtMost(document.text.length))
                    )
                }
            }
            if (candidates.size > candidateLimit * 2) {
                val retained = orderedCandidates().take(candidateLimit)
                candidates.clear()
                candidates.addAll(retained)
            }
        }
        return orderedCandidates().take(resultLimit).map { it.second }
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

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    internal fun openReader(context: Context): NexusDocumentIndexReader {
        val manifest = readManifest(context)
        val legacy = if (manifest == null) readLegacyIndex(context) else emptyList()
        val files = manifest.orEmpty().map { (bucket, name) -> validatedShardFile(shardDirectory(context), bucket, name) }.sortedBy { it.name }
        return NexusDocumentIndexReader(
            files = files,
            legacyDocuments = legacy,
            roots = NexusStorageRoots.readableRoots(context),
            readShard = ::readShard
        )
    }

    internal fun openLookup(context: Context): NexusDocumentIndexLookup {
        val manifest = readManifest(context)
        val legacy = if (manifest == null) readLegacyIndex(context).associateBy { it.path } else emptyMap()
        val directory = shardDirectory(context)
        val validatedManifest = manifest.orEmpty().mapValues { (bucket, name) ->
            validatedShardFile(directory, bucket, name).name
        }
        return NexusDocumentIndexLookup(
            manifest = validatedManifest,
            legacyDocuments = legacy,
            directory = directory,
            readShard = ::readShard
        )
    }

    private fun writeShard(
        directory: File,
        bucket: String,
        documents: List<NexusIndexDocument>
    ): String {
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
        val encrypted = encrypt(json)
        val bytes = ByteArrayOutputStream().use { output ->
            DataOutputStream(output).use { data ->
                data.writeInt(MAGIC)
                data.writeInt(FORMAT_VERSION)
                data.writeInt(encrypted.first.size)
                data.write(encrypted.first)
                data.write(encrypted.second)
            }
            output.toByteArray()
        }
        require(bytes.size <= MAX_SHARD_BYTES) {
            "One encrypted knowledge-index shard exceeds 16 MB. The index was not changed; retry after storage cleanup."
        }
        val fileName = "${bucket}-${sha256(bytes)}.enc"
        val target = AtomicFile(File(directory, fileName))
        val existingMatches = target.baseFile.isFile &&
            runCatching { readBounded(target.baseFile).contentEquals(bytes) }.getOrDefault(false)
        if (!existingMatches) {
            target.delete()
            val stream = target.startWrite()
            try {
                stream.write(bytes)
                stream.fd.sync()
                target.finishWrite(stream)
            } catch (error: Exception) {
                target.failWrite(stream)
                throw error
            }
        }
        return fileName
    }

    private fun readShard(file: File): List<NexusIndexDocument> {
        val encrypted = readBounded(file)
        val expectedHash = file.name.substringAfter('-', "").removeSuffix(".enc")
        require(expectedHash.matches(Regex("[a-f0-9]{64}")) && sha256(encrypted) == expectedHash) {
            "The encrypted knowledge-index shard failed its filename integrity check."
        }
        val input = DataInputStream(encrypted.inputStream())
        require(input.readInt() == MAGIC) { "The encrypted knowledge-index shard format is not recognized." }
        require(input.readInt() == FORMAT_VERSION) { "The encrypted knowledge-index shard needs a newer app version." }
        val ivSize = input.readInt()
        require(ivSize == 12) { "The encrypted knowledge-index shard header is invalid." }
        val iv = ByteArray(ivSize).also(input::readFully)
        val ciphertext = ByteArray(input.available()).also(input::readFully)
        require(ciphertext.isNotEmpty()) { "The encrypted knowledge-index shard is empty or damaged." }
        val root = JSONObject(String(decrypt(iv, ciphertext), Charsets.UTF_8))
        require(root.optInt("version") == FORMAT_VERSION) { "The knowledge-index shard schema is not supported." }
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

    private fun readManifest(context: Context): Map<String, String>? {
        val atomic = manifestFile(context)
        if (!atomic.baseFile.exists()) return null
        val root = JSONObject(atomic.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
        require(root.optInt("version") == FORMAT_VERSION) { "The knowledge-index manifest needs a newer app version." }
        val shards = root.optJSONObject("shards")
            ?: throw IllegalStateException("The knowledge-index manifest is missing its shard map.")
        return buildMap {
            val keys = shards.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                put(key, shards.getString(key))
            }
        }
    }

    private fun writeManifest(context: Context, shards: Map<String, String>) {
        val root = indexRoot(context)
        require(root.exists() || root.mkdirs()) { "Could not create the knowledge-index manifest directory." }
        val bytes = JSONObject().put("version", FORMAT_VERSION).put("shards", JSONObject(shards)).toString()
            .toByteArray(Charsets.UTF_8)
        val atomic = manifestFile(context)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }

    private fun readLegacyIndex(context: Context): List<NexusIndexDocument> {
        val atomic = legacyFile(context)
        if (!atomic.baseFile.exists()) return emptyList()
        val encrypted = readBounded(atomic.openRead())
        val input = DataInputStream(encrypted.inputStream())
        require(input.readInt() == LEGACY_MAGIC) { "The legacy knowledge index format is not recognized." }
        require(input.readInt() == LEGACY_FORMAT_VERSION) { "The legacy knowledge index needs a newer app version." }
        val ivSize = input.readInt()
        require(ivSize == 12) { "The legacy encrypted knowledge index header is invalid." }
        val iv = ByteArray(ivSize).also(input::readFully)
        val ciphertext = ByteArray(input.available()).also(input::readFully)
        require(ciphertext.isNotEmpty()) { "The legacy encrypted knowledge index is empty or damaged." }
        val root = JSONObject(String(decrypt(iv, ciphertext), Charsets.UTF_8))
        require(root.optInt("version") == LEGACY_FORMAT_VERSION) { "The legacy knowledge index schema is not supported." }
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

    private fun readBounded(file: File): ByteArray =
        file.inputStream().use { readBounded(it) }

    private fun readBounded(input: java.io.InputStream): ByteArray {
        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_SHARD_BYTES) { "The encrypted knowledge index shard is unexpectedly large." }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }

    private fun encrypt(plain: ByteArray): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        return cipher.iv to cipher.doFinal(plain)
    }

    private fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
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
        "rtf" -> "application/rtf"
        "epub" -> "application/epub+zip"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "txt", "log" -> "text/plain"
        "md" -> "text/markdown"
        "csv" -> "text/csv"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "html", "htm" -> "text/html"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "mp4", "mkv", "mov", "webm", "3gp" -> "video/*"
        "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr" -> "audio/*"
        else -> "application/octet-stream"
    }
}


/** Reads encrypted index records a shard at a time to keep peak memory bounded. */
internal class NexusDocumentIndexReader(
    private val files: List<File>,
    private val legacyDocuments: List<NexusIndexDocument>,
    private val roots: List<File>,
    private val readShard: (File) -> List<NexusIndexDocument>
) {
    private var fileIndex = 0
    private var currentDocuments: Iterator<NexusIndexDocument> = legacyDocuments.iterator()

    fun nextPage(limit: Int = 8): List<NexusIndexDocument> {
        require(limit in 1..128) { "Index reader page size must be between 1 and 128 documents." }
        val result = ArrayList<NexusIndexDocument>(limit)
        while (result.size < limit) {
            if (currentDocuments.hasNext()) {
                val document = currentDocuments.next()
                val file = File(document.path)
                val valid = NexusFileSearch.isWithinAnyRoot(roots, file) &&
                    file.isFile &&
                    NexusStorageKnowledgeScanner.detectFileExtension(file) != null &&
                    file.length() == document.metadata.sizeBytes &&
                    file.lastModified() == document.metadata.modifiedAt &&
                    runCatching { NexusEncryptedDocumentIndex.sha256(file) == document.metadata.contentSha256 }.getOrDefault(false)
                if (valid) result += document
                continue
            }
            if (fileIndex >= files.size) break
            currentDocuments = readShard(files[fileIndex++]).iterator()
        }
        return result
    }
}

/** Lazily reads only the relevant encrypted shard while scanning files. */
internal class NexusDocumentIndexLookup(
    private val manifest: Map<String, String>,
    private val legacyDocuments: Map<String, NexusIndexDocument>,
    private val directory: File,
    private val readShard: (File) -> List<NexusIndexDocument>
) {
    // Keep only a few decrypted shards resident while a long storage scan runs.
    private val cache = LinkedHashMap<String, Map<String, NexusIndexDocument>>(8, 0.75f, true)

    fun find(path: String): NexusIndexDocument? {
        legacyDocuments[path]?.let { return it }
        val bucket = NexusEncryptedDocumentIndex.shardId(path)
        val fileName = manifest[bucket] ?: return null
        if (!cache.containsKey(bucket)) {
            if (cache.size >= 4) cache.remove(cache.keys.first())
            cache[bucket] = readShard(File(directory, fileName)).associateBy { it.path }
        }
        return cache[bucket]?.get(path)
    }
}
