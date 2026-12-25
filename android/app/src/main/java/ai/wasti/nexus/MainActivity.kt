package ai.wasti.nexus

import android.app.ActivityManager
import android.content.Context
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.ClipData
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import android.speech.RecognizerIntent
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import com.arm.aichat.AiChat
import com.arm.aichat.InferenceEngine
import com.arm.aichat.gguf.GgufMetadataReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class NexusAttachment(val name: String, val mimeType: String, val textContent: String? = null, val imageDataUrl: String? = null)
private data class PendingNexusAgentApproval(val draft: NexusAgentToolDraft, val completion: CompletableDeferred<Boolean>)

private suspend fun readNexusAttachment(context: Context, uri: Uri): NexusAttachment {
    val resolver = context.contentResolver
    val mime = (resolver.getType(uri) ?: "").lowercase().substringBefore(';')
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }?.takeIf { it.isNotBlank() } ?: "attachment"
    val extension = name.substringAfterLast('.', "").lowercase()
    val textTypes = setOf("text/plain", "text/markdown", "text/csv", "application/json", "application/xml", "text/xml", "text/html")
    val textExtensions = setOf("txt", "md", "csv", "json", "xml", "html", "kt", "py", "js", "log")
    val imageTypes = setOf("image/jpeg", "image/png", "image/webp")
    val videoExtensions = setOf("mp4", "mkv", "webm", "3gp", "mov")
    val audioExtensions = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr")
    val isVideo = mime.startsWith("video/") || extension in videoExtensions
    val isAudio = mime.startsWith("audio/") || extension in audioExtensions
    val richExtensions = setOf("pdf", "docx", "xlsx", "pptx", "odt", "ods", "odp")
    val isText = mime in textTypes || extension in textExtensions
    val isImage = mime in imageTypes || extension in setOf("jpg", "jpeg", "png", "webp")
    val isRichDocument = extension in richExtensions || mime == "application/pdf"
    val normalizedMime = when {
        isText -> mime.takeIf { it in textTypes } ?: when (extension) {
            "json" -> "application/json"; "xml" -> "application/xml"; "csv" -> "text/csv"
            "html" -> "text/html"; "md" -> "text/markdown"; else -> "text/plain"
        }
        else -> mime
    }
    require(isText || isImage || isRichDocument || isVideo || isAudio) {
        "Supported: text/code, PDF, DOCX/XLSX/PPTX/ODF, common images, MP4/MKV/WebM/3GP/MOV video and MP3/WAV/M4A/AAC/OGG/FLAC/OPUS/AMR audio. Legacy DOC/XLS/PPT files are not supported."
    }
    if (isVideo || isAudio) {
        val queriedSize = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
        } ?: -1L
        val size = if (queriedSize > 0L) queriedSize else runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull() ?: -1L
        require(size in 1L..NexusDocumentExtractor.MAX_MEDIA_INPUT_BYTES.toLong()) {
            "Media attachments must have a readable file size and be no larger than 512 MB."
        }
        val analysis = NexusDocumentExtractor.extract(context, uri, name, mime)
        val resolvedMime = when {
            isVideo -> mime.takeIf { it.startsWith("video/") } ?: "video/*"
            isAudio -> mime.takeIf { it.startsWith("audio/") } ?: "audio/*"
            else -> mime
        }
        return NexusAttachment(name, resolvedMime, textContent = analysis)
    }
    val limit = when {
        isRichDocument -> NexusDocumentExtractor.MAX_INPUT_BYTES
        isText -> 128 * 1024
        else -> 1_000_000
    }
    val bytes = resolver.openInputStream(uri)?.use { input ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "The selected file exceeds " + (limit / (1024 * 1024)) + " MB." }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: throw IllegalStateException("Could not open the selected attachment.")
    require(bytes.isNotEmpty()) { "The selected file is empty." }
    return when {
        isText -> {
            val content = String(bytes, Charsets.UTF_8)
            require('\u0000' !in content) { "The selected file is not valid UTF-8 text." }
            NexusAttachment(name, normalizedMime, textContent = content)
        }
        isRichDocument -> {
            val extracted = NexusDocumentExtractor.extract(context, uri, name, mime)
            NexusAttachment(name, mime.ifBlank { "application/octet-stream" }, textContent = extracted)
        }
        else -> {
            val analysis = NexusDocumentExtractor.extract(context, uri, name, mime)
            NexusAttachment(
                name, normalizedMime,
                textContent = analysis,
                imageDataUrl = "data:" + normalizedMime + ";base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            )
        }
    }
}

internal class GatewayHttpException(
    val statusCode: Int,
    message: String
) : IllegalStateException(message)

internal data class ModelContentRange(val first: Long, val last: Long, val total: Long)


internal fun parseModelContentRange(value: String?): ModelContentRange? {
    val match = Regex("^bytes (\\d+)-(\\d+)/(\\d+)$", RegexOption.IGNORE_CASE)
        .matchEntire(value?.trim().orEmpty()) ?: return null
    val first = match.groupValues[1].toLongOrNull() ?: return null
    val last = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    if (first > last || last >= total) return null
    return ModelContentRange(first, last, total)
}

internal fun shouldFallbackToLocal(error: Exception): Boolean {
    if (error is java.io.IOException) return true
    if (error is IllegalArgumentException) {
        val message = error.message.orEmpty()
        return message.contains("Gateway URL", ignoreCase = true) ||
            message.contains("API key", ignoreCase = true)
    }
    val status = (error as? GatewayHttpException)?.statusCode ?: return false
    return status in setOf(408, 429, 500, 502, 503, 504)
}

class MainActivity : ComponentActivity() {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .build()
    private val alias = "wasti.nexus.gateway.key"
    private suspend fun executeCancellable(request: Request): okhttp3.Response = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        // Bound a single remote generation so a server that never closes its stream
        // cannot leave the chat spinner active forever. Cancellation still aborts immediately.
        call.timeout().timeout(5, TimeUnit.MINUTES)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, error: java.io.IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }
    private val prefs by lazy { getSharedPreferences("nexus-config", MODE_PRIVATE) }
    private val chatStore by lazy { EncryptedNexusChatStore(applicationContext) }
    private val localEngineDelegate = lazy { AiChat.getInferenceEngine(applicationContext) }
    private val localEngine: InferenceEngine by localEngineDelegate
    private val liteRtRuntime by lazy {
        NexusLiteRtLmRuntime(applicationContext, File(cacheDir, "litertlm-runtime-cache"))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var chatHistoryResult by remember { mutableStateOf<Result<List<NexusChatSession>>?>(null) }
            LaunchedEffect(Unit) {
                chatHistoryResult = withContext(Dispatchers.IO) { runCatching { chatStore.load() } }
            }
            MaterialTheme(
                colorScheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(this@MainActivity)
                else dynamicLightColorScheme(this@MainActivity)
            ) {
                if (chatHistoryResult == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    val historyResult = requireNotNull(chatHistoryResult)
                    val savedEndpoint = prefs.getString("url", null)?.takeIf { it.isNotBlank() }.orEmpty()
                    val legacyTermuxEndpoint = NexusRuntimePolicy.isLoopbackHttp(savedEndpoint)
                    if (legacyTermuxEndpoint && decryptTermuxSecret().isBlank()) {
                        val legacyToken = decryptSecret()
                        if (legacyToken.isNotBlank()) encryptTermuxSecret(legacyToken)
                        prefs.edit().putString("url", "").apply()
                        encryptSecret("")
                    }
                    NexusScreen(
                    initialUrl = if (legacyTermuxEndpoint) "" else savedEndpoint,
                    initialPrompt = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty().take(12000),
                    initialKey = if (legacyTermuxEndpoint) "" else decryptSecret(),
                    initialTermuxKey = decryptTermuxSecret().ifBlank { if (legacyTermuxEndpoint) decryptSecret() else "" },
                    initialMcpEndpoint = prefs.getString("mcp_endpoint", "") ?: "",
                    initialMcpToken = decryptMcpSecret(),
                    initialMcpEnabled = prefs.getBoolean("mcp_enabled", false),
                    initialModelPath = prefs.getString("local_model_path", "") ?: "",
                    initialModels = installedModels(),
                    initialWorkspaceModels = DriveModelWorkspace.loadCatalog(this),
                    initialRegistryModels = NexusModelRegistry.load(this),
                    initialModelNotices = NexusModelRegistry.loadNotices(this),
                    initialLicenseTexts = NexusModelRegistry.loadLicenseTexts(this),
                    initialDriveWorkspaceUri = prefs.getString("drive_workspace_uri", "") ?: "",
                    initialFreeStorageBytes = runCatching { NexusModelStorage.availableBytes(this@MainActivity) }.getOrDefault(0L),
                    initialChatSessions = historyResult.getOrDefault(emptyList()),
                    initialChatError = historyResult.exceptionOrNull()?.message.orEmpty(),
                    onPersistChatSessions = { sessions -> withContext(Dispatchers.IO) { chatStore.save(sessions) } },
                    onListModels = { installedModels() },
                    onSelectModel = { path -> prefs.edit().putString("local_model_path", path).apply() },
                    onDeleteModel = { path -> deleteModel(path) },
                    onFreeStorage = { NexusModelStorage.availableBytes(this@MainActivity) },
                    onSave = { url, key ->
                        prefs.edit().putString("url", url).apply()
                        encryptSecret(key)
                    },
                    onSaveTermuxKey = { token -> encryptTermuxSecret(token) },
                    onSaveMcpConfig = { endpoint, token, enabled ->
                        prefs.edit().putString("mcp_endpoint", endpoint.trim()).putBoolean("mcp_enabled", enabled).apply()
                        encryptMcpSecret(token)
                    },
                    onImportModel = { uri -> importModel(uri) },
                    onConnectDriveWorkspace = { uri ->
                        DriveModelWorkspace.persistWorkspaceAccess(this, uri)
                        val name = DriveModelWorkspace.validateWorkspace(this, uri)
                        prefs.edit().putString("drive_workspace_uri", uri.toString()).apply()
                        name
                    },
                    onInstallDriveModel = { uri, model, progress ->
                        DriveModelWorkspace.installModel(this, uri, model, progress)
                    },
                    onDownloadModel = { model, progress ->
                        downloadLocalModel(model, progress)
                    },
                    onArchiveAllModelsToDrive = { uri, models, progress ->
                        DriveModelWorkspace.archiveAllModelsToDrive(this, uri, models, progress)
                    },
                    onLoadLocal = { path -> loadLocalModel(path) },
                    onUnloadLocal = { unloadLocalModel() },
                    onSendLocal = { prompt, toolsEnabled, approveTool, onToken -> sendLocal(prompt, toolsEnabled, approveTool, onToken) },
                    onSaveMemory = { turns, passphrase -> saveMemorySnapshot(turns, passphrase) },
                    onRestoreMemory = { passphrase -> restoreLatestLocalMemorySnapshot(passphrase) },
                    onRestoreRemoteMemory = { url, key, passphrase -> restoreLatestRemoteMemorySnapshot(url, key, passphrase) },
                    onFetchModels = { url, key -> fetchRemoteModels(url, key) },
                    onSyncMemory = { url, key, turns, passphrase -> syncMemorySnapshot(url, key, turns, passphrase) },
                    onDeleteLocalMemory = { deleteLatestLocalMemorySnapshot() },
                    onDeleteRemoteMemory = { url, key -> deleteLatestRemoteMemorySnapshot(url, key) },
                    onSendRemote = { url, key, history, prompt, hybrid, agentId, attachments, allowAgentTools, allowFileContextOnline, approveTool, onCollaboration, onToken ->
                        sendRemote(url, key, history, prompt, hybrid, agentId, attachments, allowAgentTools, allowFileContextOnline, approveTool, onCollaboration, onToken)
                    },
                    onRunParallelTasks = { url, key, tasks -> runParallelRemoteTasks(url, key, tasks) }
                    )
                }
            }
        }
    }

    private fun encryptionKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encryptSecret(value: String) {
        if (value.isBlank()) {
            prefs.edit().remove("key_iv").remove("key_ciphertext").apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        prefs.edit()
            .putString("key_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("key_ciphertext", Base64.encodeToString(cipher.doFinal(value.toByteArray()), Base64.NO_WRAP))
            .apply()
    }

    private fun decryptSecret(): String = try {
        val iv = Base64.decode(prefs.getString("key_iv", null), Base64.NO_WRAP)
        val ciphertext = Base64.decode(prefs.getString("key_ciphertext", null), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ciphertext))
    } catch (_: Exception) {
        ""
    }

    private fun encryptTermuxSecret(value: String) {
        if (value.isBlank()) {
            prefs.edit().remove("termux_key_iv").remove("termux_key_ciphertext").apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        prefs.edit()
            .putString("termux_key_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("termux_key_ciphertext", Base64.encodeToString(cipher.doFinal(value.toByteArray()), Base64.NO_WRAP))
            .apply()
    }

    private fun decryptTermuxSecret(): String = try {
        val iv = Base64.decode(prefs.getString("termux_key_iv", null), Base64.NO_WRAP)
        val ciphertext = Base64.decode(prefs.getString("termux_key_ciphertext", null), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ciphertext))
    } catch (_: Exception) {
        ""
    }

    private fun encryptMcpSecret(value: String) {
        if (value.isBlank()) {
            prefs.edit().remove("mcp_token_iv").remove("mcp_token_ciphertext").apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        prefs.edit().putString("mcp_token_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("mcp_token_ciphertext", Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)).apply()
    }

    private fun decryptMcpSecret(): String = try {
        val iv = Base64.decode(prefs.getString("mcp_token_iv", null), Base64.NO_WRAP)
        val ciphertext = Base64.decode(prefs.getString("mcp_token_ciphertext", null), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    } catch (_: Exception) { "" }

    private fun createEncryptedMemorySnapshot(
        turns: List<Pair<String, String>>,
        passphrase: String
    ): JSONObject {
        require(turns.isNotEmpty()) { "There is no conversation to save yet." }
        require(passphrase.length >= 12) { "Choose a memory recovery passphrase with at least 12 characters." }
        val messages = JSONArray()
        turns.takeLast(30).forEach { (user, assistant) ->
            messages.put(JSONObject().put("role", "user").put("content", user))
            messages.put(JSONObject().put("role", "assistant").put("content", assistant))
        }
        val personalNotes = JSONArray().apply {
            NexusPersonalMemoryStore.list(applicationContext).forEach { note ->
                put(JSONObject()
                    .put("id", note.id)
                    .put("created_at", note.createdAt)
                    .put("text", note.text))
            }
        }
        val plaintext = JSONObject()
            .put("schema_version", "1.1")
            .put("messages", messages)
            .put("personal_notes", personalNotes)
            .toString()
            .toByteArray(Charsets.UTF_8)
        require(plaintext.size <= 700 * 1024) { "Memory snapshot is too large. Save a shorter conversation." }

        val encrypted = NexusMemorySnapshotCrypto.encrypt(plaintext, passphrase)
        return JSONObject()
            .put("snapshot_id", UUID.randomUUID().toString())
            .put("created_at", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).toString())
            .put("key_id", NexusMemorySnapshotCrypto.KEY_ID)
            .put("kdf", NexusMemorySnapshotCrypto.KDF)
            .put("iterations", NexusMemorySnapshotCrypto.ITERATIONS)
            .put("salt", encrypted.salt)
            .put("nonce", encrypted.nonce)
            .put("ciphertext", encrypted.ciphertext)
            .put("content_type", "conversation-summary")
            .put("tags", JSONArray().put("wasti-nexus").put("android"))
    }

    private suspend fun saveMemorySnapshot(
        turns: List<Pair<String, String>>,
        passphrase: String
    ): String = withContext(Dispatchers.IO) {
            val record = createEncryptedMemorySnapshot(turns, passphrase)
            val directory = File(filesDir, "memory/snapshots").apply { mkdirs() }
            val target = File(directory, record.getString("snapshot_id") + ".json")
            val temporary = File(directory, target.name + ".tmp")
            try {
                temporary.writeText(record.toString(), Charsets.UTF_8)
                require(temporary.renameTo(target)) { "Could not atomically save the encrypted memory snapshot." }
            } catch (error: Exception) {
                temporary.delete()
                throw error
            }
            record.getString("snapshot_id")
        }


    private fun decryptMemoryEnvelope(record: JSONObject, passphrase: String): List<Pair<String, String>> {
        require(passphrase.length >= 12) { "Enter the same memory recovery passphrase used when saving this snapshot." }
        require(record.optString("key_id") == NexusMemorySnapshotCrypto.KEY_ID) {
            "Unsupported memory snapshot key version."
        }
        val plaintext = NexusMemorySnapshotCrypto.decrypt(
            passphrase,
            record.optString("kdf"),
            record.optInt("iterations"),
            record.getString("salt"),
            record.getString("nonce"),
            record.getString("ciphertext")
        )
        val payload = JSONObject(String(plaintext, Charsets.UTF_8))
        require(payload.optString("schema_version") in setOf("1.0", "1.1")) {
            "Unsupported memory snapshot payload version."
        }
        val messages = payload.getJSONArray("messages")
        require(messages.length() <= 60) { "Memory snapshot contains too many conversation messages." }
        val restored = mutableListOf<Pair<String, String>>()
        var pendingUser: String? = null
        for (index in 0 until messages.length()) {
            val message = messages.getJSONObject(index)
            when (message.optString("role")) {
                "user" -> pendingUser = message.optString("content")
                "assistant" -> {
                    val user = pendingUser
                    if (user != null) {
                        restored += user to message.optString("content")
                        pendingUser = null
                    }
                }
            }
        }
        require(restored.isNotEmpty()) { "The encrypted snapshot contains no complete conversation turns." }
        // Version 1.0 snapshots remain compatible and leave existing personal notes untouched.
        // Version 1.1 restores notes only after the encrypted payload and chat history validate.
        if (payload.optString("schema_version") == "1.1") {
            require(payload.has("personal_notes") && payload.optJSONArray("personal_notes") != null) {
                "Version 1.1 memory snapshot is missing its personal-notes collection."
            }
        }
        payload.optJSONArray("personal_notes")?.let { notesArray ->
            require(notesArray.length() <= 100) { "Memory snapshot contains too many personal notes." }
            val notes = (0 until notesArray.length()).map { index ->
                val item = notesArray.getJSONObject(index)
                NexusPersonalMemoryNote(
                    id = item.getString("id"),
                    createdAt = item.getLong("created_at"),
                    text = item.getString("text")
                )
            }
            NexusPersonalMemoryStore.replaceAll(applicationContext, notes)
        }
        return restored
    }

    private fun persistMemoryEnvelope(record: JSONObject) {
        val directory = File(filesDir, "memory/snapshots").apply { mkdirs() }
        val target = File(directory, record.getString("snapshot_id") + ".json")
        val temporary = File(directory, target.name + ".tmp")
        try {
            temporary.writeText(record.toString(), Charsets.UTF_8)
            require(temporary.renameTo(target)) { "Could not atomically save the encrypted memory snapshot." }
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    private suspend fun restoreLatestLocalMemorySnapshot(passphrase: String): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            val directory = File(filesDir, "memory/snapshots")
            val latest = directory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".json") }
                ?.maxByOrNull { it.lastModified() }
                ?: throw IllegalStateException("No local encrypted memory snapshots were found.")
            decryptMemoryEnvelope(JSONObject(latest.readText(Charsets.UTF_8)), passphrase)
        }

    private suspend fun restoreLatestRemoteMemorySnapshot(
        url: String,
        key: String,
        passphrase: String
    ): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val root = url.trim().trimEnd('/')
        require(root.startsWith("https://")) { "Gateway URL must use HTTPS." }
        require(key.length >= 32) { "Enter the Termux pairing token or a strong remote server bearer key." }
        val apiRoot = NexusRuntimePolicy.normalizeApiRoot(root)
        val listRequest = Request.Builder()
            .url("$apiRoot/memory/snapshots?limit=1")
            .header("Authorization", "Bearer $key")
            .get()
            .build()
        val snapshotId = http.newCall(listRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("GitHub memory list returned HTTP ${response.code}: $body")
            val items = JSONObject(body).optJSONArray("data")
            require(items != null && items.length() > 0) { "No encrypted snapshots are available in GitHub yet." }
            items.getJSONObject(0).getString("snapshot_id")
        }
        val readRequest = Request.Builder()
            .url("$apiRoot/memory/snapshots/$snapshotId")
            .header("Authorization", "Bearer $key")
            .get()
            .build()
        val envelope = http.newCall(readRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("GitHub memory read returned HTTP ${response.code}: $body")
            val stored = JSONObject(body).getJSONObject("data")
            val cipher = stored.getJSONObject("cipher")
            JSONObject()
                .put("snapshot_id", stored.getString("record_id"))
                .put("created_at", stored.getString("created_at"))
                .put("key_id", cipher.getString("key_id"))
                .put("kdf", cipher.getString("kdf"))
                .put("iterations", cipher.getInt("iterations"))
                .put("salt", cipher.getString("salt"))
                .put("nonce", cipher.getString("nonce"))
                .put("ciphertext", cipher.getString("ciphertext"))
                .put("content_type", stored.optString("content_type", "conversation-summary"))
                .put("tags", stored.optJSONArray("tags") ?: JSONArray())
        }
        persistMemoryEnvelope(envelope)
        decryptMemoryEnvelope(envelope, passphrase)
    }

    private suspend fun syncMemorySnapshot(
        url: String,
        key: String,
        turns: List<Pair<String, String>>,
        passphrase: String
    ): String = withContext(Dispatchers.IO) {
        val record = createEncryptedMemorySnapshot(turns, passphrase)
        val directory = File(filesDir, "memory/snapshots").apply { mkdirs() }
        val target = File(directory, record.getString("snapshot_id") + ".json")
        val temporary = File(directory, target.name + ".tmp")
        temporary.writeText(record.toString(), Charsets.UTF_8)
        require(temporary.renameTo(target)) { "Encrypted snapshot was saved locally but could not be finalized." }

        val root = url.trim().trimEnd('/')
        require(root.startsWith("https://")) { "Gateway URL must use HTTPS." }
        require(key.length >= 32) { "API key must be at least 32 characters." }
        val apiRoot = NexusRuntimePolicy.normalizeApiRoot(root)
        val request = Request.Builder()
            .url("$apiRoot/memory/snapshots")
            .header("Authorization", "Bearer $key")
            .post(record.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "Snapshot saved locally. GitHub sync returned HTTP ${response.code}: $body"
                )
            }
            "Encrypted snapshot ${record.getString("snapshot_id")} saved locally and synced to GitHub."
        }
    }

    private suspend fun deleteLatestLocalMemorySnapshot(): String = withContext(Dispatchers.IO) {
        val directory = File(filesDir, "memory/snapshots")
        val latest = directory.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }
            ?.maxByOrNull { it.lastModified() }
            ?: throw IllegalStateException("No local encrypted memory snapshots were found.")
        require(latest.delete()) { "Could not delete the local encrypted memory snapshot." }
        "Deleted local encrypted snapshot ${latest.name.removeSuffix(".json")}. The open conversation was not changed."
    }

    private suspend fun deleteLatestRemoteMemorySnapshot(url: String, key: String): String = withContext(Dispatchers.IO) {
        val root = url.trim().trimEnd('/')
        require(root.startsWith("https://")) { "Gateway URL must use HTTPS." }
        require(key.length >= 32) { "Enter a strong remote server bearer key." }
        val apiRoot = NexusRuntimePolicy.normalizeApiRoot(root)
        val listRequest = Request.Builder().url("$apiRoot/memory/snapshots?limit=1")
            .header("Authorization", "Bearer " + key).get().build()
        val snapshotId = http.newCall(listRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("GitHub memory list returned HTTP ${response.code}: $body")
            val items = JSONObject(body).optJSONArray("data")
            require(items != null && items.length() > 0) { "No encrypted GitHub snapshots are available to delete." }
            items.getJSONObject(0).getString("snapshot_id")
        }
        val deleteRequest = Request.Builder().url("$apiRoot/memory/snapshots/$snapshotId")
            .header("Authorization", "Bearer " + key).delete().build()
        http.newCall(deleteRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("GitHub memory delete returned HTTP ${response.code}: $body")
        }
        "Deleted latest encrypted GitHub snapshot $snapshotId. Any local encrypted copy remains on this phone."
    }

    /** Resumable, revision-pinned model download directly to this Android device. */
    private suspend fun downloadLocalModel(
        model: WorkspaceModel,
        onProgress: (Long, Long) -> Unit
    ): String = withContext(Dispatchers.IO) {
        require(model.downloadable) { "This model does not have a verified source, revision, size and SHA-256." }
        val expectedSize = requireNotNull(model.sizeBytes)
        require(expectedSize in 1..(8L * 1024L * 1024L * 1024L)) {
            "This model exceeds the app's 8 GB per-download safety limit."
        }
        require(model.sha256?.matches(Regex("^[a-fA-F0-9]{64}$")) == true) {
            "The model SHA-256 manifest is invalid."
        }
        val source = Uri.parse(model.source)
        val segments = source.pathSegments
        require(source.scheme == "https" && source.host == "huggingface.co" && segments.size == 2) {
            "The pinned model source must be an official Hugging Face repository URL."
        }
        require(model.sourceRevision.matches(Regex("^[a-fA-F0-9]{40}$"))) {
            "The model source revision is not immutable."
        }
        val downloadUrl = Uri.Builder()
            .scheme("https")
            .authority("huggingface.co")
            .appendPath(segments[0])
            .appendPath(segments[1])
            .appendPath("resolve")
            .appendPath(model.sourceRevision)
            .appendPath(model.fileName)
            .appendQueryParameter("download", "true")
            .build()
            .toString()

        val modelDirectory = NexusModelStorage.directory(this@MainActivity)
        val target = File(modelDirectory, "${model.id}-${model.fileName}")
        val temporary = File(modelDirectory, "${model.id}-${model.fileName}.part")
        val reserveBytes = 512L * 1024L * 1024L

        fun digestFile(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        if (target.isFile && target.length() == expectedSize &&
            digestFile(target).equals(model.sha256, ignoreCase = true)
        ) {
            return@withContext target.absolutePath
        }

        var offset = temporary.length()
        if (offset !in 0..expectedSize) {
            temporary.delete()
            offset = 0L
        }

        if (offset < expectedSize) {
            val remaining = expectedSize - offset
            val freeBytes = StatFs(modelDirectory.absolutePath).availableBytes
            require(freeBytes >= remaining + reserveBytes) {
                "Not enough phone storage. Keep at least 512 MB free after downloading this model."
            }
            val requestBuilder = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "WASTI-NEXUS-Android/0.5")
                .get()
            if (offset > 0L) requestBuilder.header("Range", "bytes=$offset-")

            executeCancellable(requestBuilder.build()).use { response ->
                val body = response.body ?: throw IllegalStateException("The model host returned an empty response.")
                val append = offset > 0L && response.code == 206
                val totalLength: Long
                if (append) {
                    val range = parseModelContentRange(response.header("Content-Range"))
                        ?: throw IllegalStateException("The model host returned an invalid resume range.")
                    require(range.first == offset && range.total == expectedSize && range.last >= range.first) {
                        temporary.delete()
                        "The model host returned a mismatched resume range. The partial file was rejected."
                    }
                    totalLength = range.total
                } else {
                    if (offset > 0L) {
                        temporary.delete()
                        offset = 0L
                    }
                    require(response.code == 200) {
                        "Model download failed with HTTP ${response.code}."
                    }
                    totalLength = expectedSize
                    val responseLength = body.contentLength()
                    require(responseLength < 0L || responseLength == expectedSize) {
                        "The model host returned a file length that differs from the pinned manifest."
                    }
                }
                val expectedRemaining = totalLength - if (append) offset else 0L
                val responseLength = body.contentLength()
                require(expectedRemaining > 0L && (responseLength < 0L || responseLength == expectedRemaining)) {
                    "The resumed download length does not match the pinned model size."
                }
                var written = if (append) offset else 0L
                withContext(Dispatchers.Main.immediate) { onProgress(written, expectedSize) }
                body.byteStream().use { input ->
                    java.io.RandomAccessFile(temporary, "rw").use { output ->
                        if (!append) output.setLength(0L)
                        output.seek(written)
                        val buffer = ByteArray(1024 * 1024)
                        var lastReported = written
                        while (true) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            written += count
                            require(written <= expectedSize) {
                                "Downloaded data exceeded the pinned model size."
                            }
                            output.write(buffer, 0, count)
                            if (written - lastReported >= 4L * 1024L * 1024L) {
                                withContext(Dispatchers.Main.immediate) { onProgress(written, expectedSize) }
                                lastReported = written
                            }
                        }
                        output.fd.sync()
                    }
                }
                require(written == expectedSize) {
                    "Model download is incomplete. The partial file is saved; tap Resume download to continue."
                }
            }
        }

        val actualSha256 = digestFile(temporary)
        if (!actualSha256.equals(model.sha256, ignoreCase = true)) {
            temporary.delete()
            throw IllegalStateException("Model SHA-256 verification failed. The partial file was deleted.")
        }
        try {
            temporary.inputStream().use { GgufMetadataReader.create().readStructuredMetadata(it) }
        } catch (metadataError: Exception) {
            temporary.delete()
            throw IllegalStateException("The downloaded file failed GGUF metadata validation and was rejected.", metadataError)
        }

        val backup = File(modelDirectory, "${target.name}.previous-${UUID.randomUUID()}")
        var previousMoved = false
        try {
            if (target.exists()) {
                require(target.renameTo(backup)) { "Could not safely preserve the previous model installation." }
                previousMoved = true
            }
            require(temporary.renameTo(target)) { "Could not finalize the verified model download." }
            prefs.edit().putString("local_model_path", target.absolutePath).apply()
            if (previousMoved) backup.delete()
            withContext(Dispatchers.Main.immediate) { onProgress(expectedSize, expectedSize) }
            target.absolutePath
        } catch (installError: Exception) {
            if (previousMoved && !target.exists()) backup.renameTo(target)
            throw installError
        }
    }

    private fun installedModels(): List<String> {
        // Migrate models from pre-shared-storage app versions before uninstall can remove them.
        val sharedDirectory = runCatching { NexusModelStorage.directory(this) }.getOrNull()
        if (sharedDirectory != null) {
            File(filesDir, "models").listFiles()
                ?.filter { NexusModelStorage.isUsableGguf(it) }
                ?.forEach { legacy ->
                    val destination = File(sharedDirectory, legacy.name)
                    if (!destination.exists()) {
                        val temporary = File(sharedDirectory, legacy.name + ".migration")
                        runCatching {
                            legacy.copyTo(temporary, overwrite = true)
                            check(temporary.renameTo(destination)) { "Could not finish model migration." }
                        }.onFailure { temporary.delete() }
                    }
                }
        }
        return NexusModelStorage.listModels(this)
    }

    private fun deleteModel(path: String) {
        require(NexusModelStorage.isManagedModel(this, path)) {
            "Only models inside Documents/WASTI-NEXUS-Models can be removed here. Files in Downloads are left untouched."
        }
        require(File(path).delete()) { "Could not delete the selected model file." }
    }

    private suspend fun importModel(uri: Uri): String = withContext(Dispatchers.IO) {
        val metadata = contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) null
            else {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                val displayName = if (nameIndex >= 0) cursor.getString(nameIndex) else null
                val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
                displayName to size
            }
        } ?: (null to -1L)

        val displayName = metadata.first ?: throw IllegalArgumentException("Could not read the selected file name.")
        val format = NexusModelFormatPolicy.detect(displayName)
        require(format != NexusModelFormat.UNSUPPORTED) {
            "Choose a supported GGUF or LiteRT-LM (.litertlm) model file."
        }
        val declaredSize = metadata.second
        val maxModelBytes = 8L * 1024L * 1024L * 1024L
        require(declaredSize <= maxModelBytes || declaredSize < 0) {
            "This model file is larger than the current 8 GB import limit."
        }
        val modelDirectory = NexusModelStorage.directory(this@MainActivity)
        val freeBytes = StatFs(modelDirectory.absolutePath).availableBytes
        require(declaredSize < 0 || freeBytes > declaredSize + 256L * 1024L * 1024L) {
            "Not enough free storage. Keep at least 256 MB free after importing a model."
        }

        val safeName = displayName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").take(100)
        val target = File(modelDirectory, "${UUID.randomUUID()}-$safeName")
        val temporary = File(modelDirectory, target.name + ".importing")
        try {
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("Android could not open the selected model.")
            input.use { source ->
                temporary.outputStream().buffered().use { destination ->
                    val buffer = ByteArray(1024 * 1024)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= maxModelBytes) { "Model exceeds the 8 GB import limit." }
                        destination.write(buffer, 0, count)
                    }
                }
            }
            require(temporary.length() > 1024L * 1024L) { "The selected model file is too small." }
            if (format == NexusModelFormat.GGUF) {
                temporary.inputStream().use { stream ->
                    GgufMetadataReader.create().readStructuredMetadata(stream)
                }
            }
            // LiteRT-LM validates its model container during Engine.initialize().
            require(temporary.renameTo(target)) { "Could not finalize the imported model file." }
            prefs.edit().putString("local_model_path", target.absolutePath).apply()
            target.absolutePath
        } catch (error: Exception) {
            temporary.delete()
            target.delete()
            throw error
        }
    }

    private suspend fun loadLocalModel(path: String) = withContext(Dispatchers.Default) {
        val model = File(path).canonicalFile
        val modelRequirements = DriveModelWorkspace.loadCatalog(this@MainActivity)
        when (NexusModelFormatPolicy.detect(model.name)) {
            NexusModelFormat.LITERTLM -> {
                require(model.isFile && model.length() > 1024L * 1024L) {
                    "Select a valid installed .litertlm model first."
                }
                val memory = ActivityManager.MemoryInfo()
                (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
                val minimumAdmission = NexusRuntimePolicy.minimumLocalAdmissionBytes(
                    model.absolutePath, modelRequirements
                )
                require(!memory.lowMemory && memory.availMem >= minimumAdmission) {
                    val availableMb = memory.availMem / (1024L * 1024L)
                    val requiredMb = minimumAdmission / (1024L * 1024L)
                    "Android reports $availableMb MB free. LiteRT-LM requires at least $requiredMb MB as a launch floor. " +
                        "This is not a guarantee that the selected model will fit; try a smaller quantized model if loading fails."
                }
                // Release GGUF before initializing LiteRT-LM: never hold two large models at once.
                if (localEngineDelegate.isInitialized()) runCatching { localEngine.cleanUp() }
                try {
                    val backendPreference = NexusLiteRtBackendPreference.fromStored(
                        prefs.getString("litert_backend_preference", "auto")
                    )
                    val backendUsed = kotlinx.coroutines.withTimeout(5 * 60_000L) {
                        liteRtRuntime.load(model.absolutePath, backendPreference)
                    }
                    prefs.edit().putString("litert_backend_last", backendUsed.key).apply()
                } catch (error: OutOfMemoryError) {
                    runCatching { liteRtRuntime.unload() }
                    throw IllegalStateException(
                        "Android ran out of memory while initializing this LiteRT-LM model. " +
                            "The installed model file was kept. Try a smaller quantization or close other apps.",
                        error
                    )
                } catch (error: Exception) {
                    runCatching { liteRtRuntime.unload() }
                    throw error
                }
            }
            NexusModelFormat.GGUF -> {
                liteRtRuntime.unload()
                require(model.isFile) { "Select a valid installed GGUF model first." }
                val memory = ActivityManager.MemoryInfo()
                (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
                val estimatedNeed = NexusRuntimePolicy.minimumLocalAdmissionBytes(
                    model.absolutePath, modelRequirements
                )
                require(!memory.lowMemory && memory.availMem >= estimatedNeed) {
                    val modelMb = model.length() / (1024L * 1024L)
                    val availableMb = memory.availMem / (1024L * 1024L)
                    val estimatedMb = estimatedNeed / (1024L * 1024L)
                    "Android reports ${availableMb} MB available for a ${modelMb} MB GGUF. " +
                        "The model's minimum launch admission is ${estimatedMb} MB (catalogue requirement when pinned, otherwise native working-set estimate). " +
                        "Android low-memory state: ${memory.lowMemory}. This is a safety preflight, not a guarantee."
                }
                try {
                    val engineState = kotlinx.coroutines.withTimeout(45_000L) {
                        localEngine.state.first {
                            it is InferenceEngine.State.Initialized ||
                                it is InferenceEngine.State.ModelReady ||
                                it is InferenceEngine.State.Error
                        }
                    }
                    when (engineState) {
                        is InferenceEngine.State.Error,
                        is InferenceEngine.State.ModelReady -> localEngine.cleanUp()
                        else -> Unit
                    }
                    kotlinx.coroutines.withTimeout(5 * 60_000L) {
                        localEngine.loadModel(model.absolutePath)
                    }
                    localEngine.setSystemPrompt(
                        "You are WASTI NEXUS, a capable, friendly and practical assistant. " +
                            "Answer the user directly in their language, including Urdu or Roman Urdu. " +
                            "Use natural, human wording and useful examples. Do not refuse ordinary requests; " +
                            "if something is uncertain, say so and still give the safest useful help. " +
                            "Never invent facts, sources, or actions."
                    )
                } catch (error: OutOfMemoryError) {
                    runCatching { localEngine.cleanUp() }
                    throw IllegalStateException(
                        "Native inference ran out of memory while loading ${model.length() / (1024L * 1024L)} MB GGUF. " +
                            "Android's process limit or the model's context/batch working set was reached. " +
                            "Try closing memory-heavy apps or use a smaller quantization; the estimate was not a guarantee.",
                        error
                    )
                } catch (error: Exception) {
                    runCatching { localEngine.cleanUp() }
                    throw error
                }
            }
            NexusModelFormat.UNSUPPORTED -> throw IllegalArgumentException(
                "Unsupported model format. Choose a GGUF or LiteRT-LM (.litertlm) model."
            )
        }
    }

    private suspend fun unloadLocalModel() = withContext(Dispatchers.Default) {
        liteRtRuntime.unload()
        if (localEngineDelegate.isInitialized()) localEngine.cleanUp()
    }

    private suspend fun sendLocal(
        prompt: String,
        toolsEnabled: Boolean,
        approveTool: suspend (NexusAgentToolDraft) -> Boolean,
        onToken: (String) -> Unit
    ): String =
        withContext(Dispatchers.Default) {
            val selectedPath = prefs.getString("local_model_path", "").orEmpty()
            if (NexusModelFormatPolicy.detect(selectedPath) == NexusModelFormat.LITERTLM) {
                try {
                    return@withContext kotlinx.coroutines.withTimeout(10 * 60_000L) {
                        NexusResponseSanitizer.requireVisibleResponse(
                            liteRtRuntime.send(prompt, toolsEnabled, approveTool) { token ->
                                withContext(Dispatchers.Main.immediate) { onToken(token) }
                            },
                            "Offline LiteRT-LM model"
                        )
                    }
                } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                    runCatching { liteRtRuntime.unload() }
                    throw IllegalStateException(
                        "Offline LiteRT-LM generation exceeded ten minutes. Stop the task or use a smaller model.",
                        timeout
                    )
                } catch (error: OutOfMemoryError) {
                    runCatching { liteRtRuntime.unload() }
                    throw IllegalStateException(
                        "Offline LiteRT-LM ran out of memory while generating. The model was unloaded safely; try a smaller quantized model.",
                        error
                    )
                }
            }
            val output = StringBuilder()
            try {
                val memory = ActivityManager.MemoryInfo()
                getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
                val predictionBudget = NexusRuntimePolicy.localPredictionBudget(memory.availMem)
                kotlinx.coroutines.withTimeout(10 * 60_000L) {
                    localEngine.sendUserPrompt(prompt, predictLength = predictionBudget).collect { token ->
                        output.append(token)
                        withContext(Dispatchers.Main.immediate) { onToken(token) }
                    }
                }
                check(localEngine.state.value is InferenceEngine.State.ModelReady) {
                    "The inference engine did not return to its ready state. Reload the model before sending another message."
                }
                NexusResponseSanitizer.requireVisibleResponse(output.toString(), "Offline GGUF model")
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                runCatching { localEngine.cleanUp() }
                throw IllegalStateException(
                    "Offline GGUF generation exceeded ten minutes. The local engine was reset; try a smaller model or shorter prompt.",
                    timeout
                )
            } catch (error: OutOfMemoryError) {
                runCatching { localEngine.cleanUp() }
                throw IllegalStateException(
                    "Offline GGUF generation ran out of memory. The local engine was reset; try a smaller quantized model or shorter conversation.",
                    error
                )
            } catch (error: Exception) {
                if (localEngine.state.value is InferenceEngine.State.Error) {
                    runCatching { localEngine.cleanUp() }
                }
                throw error
            }
        }


    private suspend fun fetchRemoteModels(url: String, key: String): List<String> =
        withContext(Dispatchers.IO) {
            val root = url.trim().trimEnd('/')
            val local = NexusRuntimePolicy.isLoopbackHttp(root)
            require(root.startsWith("https://") || local) { "Use HTTPS for remote servers; HTTP is permitted only for loopback Termux." }
            require(key.length >= 32) { "Enter the Termux pairing token or a strong remote server bearer key." }
            val apiRoot = NexusRuntimePolicy.normalizeApiRoot(root)
            val requestBuilder = Request.Builder().url("$apiRoot/models").get()
            if (key.isNotBlank()) requestBuilder.header("Authorization", "Bearer $key")
            val request = requestBuilder.build()
            http.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IllegalStateException("Model catalogue returned HTTP ${response.code}: $body")
                val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
                (0 until data.length())
                    .mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }
                    .distinct()
                    .sorted()
            }
        }

    private suspend fun runParallelRemoteTasks(
        url: String,
        key: String,
        tasks: List<String>
    ): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val cleanTasks = tasks.map { it.trim() }.filter { it.isNotEmpty() }
        require(cleanTasks.size in 1..8) { "Enter between one and eight independent tasks." }
        val root = url.trim().trimEnd('/')
        val local = NexusRuntimePolicy.isLoopbackHttp(root)
        require(root.startsWith("https://") || local) { "Use HTTPS for remote servers; HTTP is permitted only for loopback Termux." }
        require(key.length >= 32) { "Enter a strong remote server bearer key." }
        val apiRoot = NexusRuntimePolicy.normalizeApiRoot(root)
        val indexedTasks = cleanTasks.mapIndexed { index, task -> index to task }

        // Run at most four independent Hybrid requests at once. Each request fans out
        // to the gateway's eligible configured models; the phone does not load extra GGUFs.
        indexedTasks.chunked(4).flatMap { group ->
            coroutineScope {
                group.map { (index, task) ->
                    async {
                        try {
                            val chatRequest = JSONObject()
                                .put("model", "nexus-hybrid")
                                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", task)))
                                .put("stream", false)
                                .put("nexus", JSONObject().put("mode", "hybrid").put("review_rounds", 1))
                            val request = Request.Builder()
                                .url("$apiRoot/chat/completions")
                                .post(chatRequest.toString().toRequestBody("application/json".toMediaType()))
                                .header("Authorization", "Bearer " + key)
                                .build()
                            executeCancellable(request).use { response ->
                                val responseText = response.body?.string().orEmpty()
                                if (!response.isSuccessful) {
                                    throw GatewayHttpException(response.code, "Gateway HTTP ${response.code}: $responseText")
                                }
                                val data = JSONObject(responseText)
                                val message = data.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                                val content = message?.optString("content").orEmpty()
                                    .ifBlank { "Task completed without a text response." }
                                val metadata = data.optJSONObject("nexus")
                                val participants = metadata?.optJSONArray("participants")
                                    ?: metadata?.optJSONArray("participating_agents")
                                val participantNames = participants?.let { array ->
                                    (0 until array.length()).mapNotNull { itemIndex ->
                                        val item = array.opt(itemIndex)
                                        when (item) {
                                            is JSONObject -> item.optString("id").takeIf(String::isNotBlank)
                                                ?: item.optString("agent").takeIf(String::isNotBlank)
                                            is String -> item.takeIf(String::isNotBlank)
                                            else -> null
                                        }
                                    }.distinct()
                                }.orEmpty()
                                val report = if (participantNames.isNotEmpty()) {
                                    content + "\n\nParticipating brains: " + participantNames.joinToString(", ")
                                } else content
                                "task-${index + 1}" to report
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            "task-${index + 1}" to "Task failed: ${error.message ?: "Unknown error"}"
                        }
                    }
                }.awaitAll()
            }
        }
    }

    private suspend fun sendRemote(
        url: String,
        key: String,
        history: List<Pair<String, String>>,
        prompt: String,
        hybrid: Boolean,
        agentId: String,
        attachments: List<NexusAttachment>,
        allowAgentTools: Boolean,
        allowFileContextOnline: Boolean,
        approveTool: suspend (NexusAgentToolDraft) -> Boolean,
        onCollaboration: (String) -> Unit,
        onToken: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val root = url.trim().trimEnd('/')
        val local = NexusRuntimePolicy.isLoopbackHttp(root)
        require(root.startsWith("https://") || local) { "Use HTTPS for remote servers; HTTP is permitted only for loopback Termux." }
        require(key.length >= 32) { "Enter the Termux pairing token or a strong remote server bearer key." }
        val automatic = agentId == "nexus-auto"
        require(!allowAgentTools || !automatic) {
            "Automatic tool execution must use a selected tool-capable brain; refresh the model catalogue and choose a verified model."
        }

        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", NexusConversationContext.systemInstruction))
        NexusConversationContext.boundedHistory(history).forEach { (user, assistant) ->
            if (user.isNotBlank()) messages.put(JSONObject().put("role", "user").put("content", user))
            if (assistant.isNotBlank()) messages.put(JSONObject().put("role", "assistant").put("content", assistant))
        }
        val textAttachments = attachments.filter { it.textContent != null }
        val promptWithFiles = buildString {
            append(prompt)
            textAttachments.forEach { attachment ->
                append("\n\n[Attached file: ").append(attachment.name).append("]\n")
                append(attachment.textContent.orEmpty())
            }
        }
        val images = attachments.mapNotNull { it.imageDataUrl }
        val currentContent: Any = if (images.isEmpty()) promptWithFiles else JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", promptWithFiles))
            images.forEach { dataUrl -> put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", dataUrl))) }
        }
        messages.put(JSONObject().put("role", "user").put("content", currentContent))
        // Durable execution is an explicit opt-in for a self-hosted orchestrator.
        // The Cloudflare/OpenAI-compatible gateway does not expose /v1/tasks.
        val durableTasksEnabled = prefs.getBoolean("durable_tasks_enabled", false)
        val stream = !durableTasksEnabled && !hybrid && !automatic && !allowAgentTools
        val apiRoot = NexusRuntimePolicy.normalizeApiRoot(root)
        val mcpEnabled = allowAgentTools && prefs.getBoolean("mcp_enabled", false)
        val mcpEndpoint = prefs.getString("mcp_endpoint", "").orEmpty().trim()
        val mcpClient = if (mcpEnabled) {
            require(mcpEndpoint.isNotBlank()) { "MCP is enabled but no server endpoint is configured. Open Settings and save a valid endpoint." }
            NexusMcpHttpClient(mcpEndpoint, decryptMcpSecret()).also { client ->
                currentCoroutineContext().job.invokeOnCompletion { client.close() }
                client.initialize()
            }
        } else null
        val mcpExposedTools = if (mcpClient != null) NexusMcpAgentBridge.expose(mcpClient.listTools()) else emptyList()
        val tools = if (allowAgentTools) JSONArray().apply {
            val native = NexusAgentToolRuntime.definitions()
            for (index in 0 until native.length()) put(native.getJSONObject(index))
            val external = NexusMcpAgentBridge.definitions(mcpExposedTools)
            for (index in 0 until external.length()) put(external.getJSONObject(index))
        } else null
        if (mcpClient != null) withContext(Dispatchers.Main.immediate) {
            onCollaboration("MCP connected: ${mcpExposedTools.size} tools discovered. External tools require individual approval.")
        }
        var totalToolCalls = 0
        var toolRounds = 0
        var hybridSynthesisAgent = ""
        val traceLines = mutableListOf<String>()

        suspend fun sendPayload(): okhttp3.Response {
            val payload = JSONObject()
                .put("model", when { hybrid -> "nexus-hybrid"; automatic -> "nexus-auto"; else -> agentId })
                .put("messages", messages)
                .put("stream", stream)
            if (automatic) payload.put("nexus", JSONObject().put("mode", "auto"))
            if (hybrid) {
                val nexusOptions = JSONObject().put("mode", "hybrid").put("review_rounds", 1)
                if (hybridSynthesisAgent.isNotBlank()) nexusOptions.put("synthesis_agent", hybridSynthesisAgent)
                payload.put("nexus", nexusOptions)
            }
            if (tools != null) payload.put("tools", tools)
            if (durableTasksEnabled) {
                val coordinator = NexusDurableTaskCoordinator(applicationContext)
                var task = coordinator.submit(root, key, payload.toString())
                while (!task.status.isTerminal) {
                    delay(2_000L)
                    task = coordinator.refresh(task.id, key)
                }
                if (task.status != NexusDurableTaskStatus.COMPLETED) {
                    val detail = task.errorCode?.take(120) ?: task.status.name.lowercase()
                    throw GatewayHttpException(500, "Durable orchestrator task $detail.")
                }
                val result = task.resultJson
                    ?: throw IllegalStateException("Durable orchestrator completed without a chat response.")
                val syntheticRequest = Request.Builder().url("$apiRoot/chat/completions").build()
                return okhttp3.Response.Builder()
                    .request(syntheticRequest)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("x-nexus-provider", "durable-orchestrator")
                    .body(result.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            val request = Request.Builder()
                .url("$apiRoot/chat/completions")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .header("Authorization", "Bearer $key")
                .build()
            return executeCancellable(request)
        }

        while (true) {
            val response = sendPayload()
            response.use { current ->
                val responseBody = current.body ?: throw IllegalStateException("Gateway returned an empty response body.")
                if (!current.isSuccessful) {
                    val errorText = responseBody.string()
                    throw GatewayHttpException(current.code, "Gateway HTTP ${current.code}: $errorText")
                }
                if (stream) {
                    val output = StringBuilder()
                    responseBody.charStream().buffered().use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data == "[DONE]" || data.isBlank()) continue
                            val delta = NexusSseEventParser.contentDelta(data) ?: continue
                            output.append(delta)
                            withContext(Dispatchers.Main.immediate) { onToken(delta) }
                        }
                    }
                    val streamedAnswer = output.toString()
                    if (streamedAnswer.isBlank()) throw IllegalStateException("The streaming provider returned no text tokens.")
                    val provider = current.header("x-nexus-provider").orEmpty()
                    val model = current.header("x-nexus-model").orEmpty()
                    withContext(Dispatchers.Main.immediate) {
                        onCollaboration("Mode: single-model stream\nSelected brain: ${model.ifBlank { agentId }}\nProvider: ${provider.ifBlank { "configured inference host" }}")
                    }
                    return@withContext streamedAnswer
                }

                val responseJson = JSONObject(responseBody.string())
                responseJson.optJSONObject("nexus")?.optString("synthesis_agent")
                    ?.takeIf { it.isNotBlank() }?.let { hybridSynthesisAgent = it }
                val message = responseJson.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                    ?: throw IllegalStateException("Gateway response did not contain an assistant message.")
                val calls = message.optJSONArray("tool_calls")
                if (calls == null || calls.length() == 0) {
                    val answer = message.optString("content").takeIf { it.isNotBlank() }
                        ?: throw IllegalStateException("Gateway response did not contain an answer.")
                    responseJson.optJSONObject("nexus")?.let { metadata ->
                        val trace = formatCollaborationTrace(metadata)
                        withContext(Dispatchers.Main.immediate) { onCollaboration(trace) }
                    }
                    if (traceLines.isNotEmpty()) {
                        withContext(Dispatchers.Main.immediate) {
                            onCollaboration((traceLines + listOf("", "Final response returned by the selected brain.")).joinToString("\n"))
                        }
                    }
                    return@withContext answer
                }
                require(allowAgentTools && tools != null) {
                    "The model attempted a tool call, but approved agent tools are disabled."
                }
                require(calls.length() <= 4 && totalToolCalls + calls.length() <= 8) {
                    "The agent reached the per-turn tool-call limit. Review the results and start a new request if needed."
                }
                require(toolRounds < 4) {
                    "The agent reached the four-round limit. The last tool results were not followed by another model request."
                }
                val assistantMessage = JSONObject()
                    .put("role", "assistant")
                    .put("content", message.opt("content") ?: JSONObject.NULL)
                    .put("tool_calls", calls)
                messages.put(assistantMessage)
                toolRounds++
                for (index in 0 until calls.length()) {
                    val call = calls.getJSONObject(index)
                    val mcpCall = NexusMcpAgentBridge.parse(call, mcpExposedTools)
                    val draft = mcpCall?.draft ?: NexusAgentToolRuntime.parse(call)
                    val approved = approveTool(draft)
                    val toolResult = if (!approved) {
                        runCatching {
                            NexusActionAuditStore.append(applicationContext, draft.name, "DENIED", "User declined this tool call; it was not executed.")
                        }
                        "The user declined this action. Do not retry it or attempt an equivalent action."
                    } else {
                        val recorded = runCatching {
                            NexusActionAuditStore.append(applicationContext, draft.name, "APPROVED", "User approved this tool call. Sensitive content is not stored in the audit.")
                        }
                        if (recorded.isFailure) {
                            "The action was blocked because the encrypted security audit could not record approval."
                        } else {
                            try {
                                val result = if (mcpCall != null) {
                                    val activeClient = mcpClient ?: error("MCP connection is no longer available.")
                                    val mcpResult = activeClient.callTool(mcpCall.toolName, mcpCall.arguments, approved = true)
                                    require(!mcpResult.optBoolean("isError", false)) { "MCP server reported that the tool execution failed." }
                                    mcpResult.toString().take(6000)
                                } else NexusAgentToolRuntime.execute(applicationContext, draft, allowFileContextOnline)
                                runCatching {
                                    NexusActionAuditStore.append(applicationContext, draft.name, "COMPLETED", "Tool returned a bounded result; sensitive result content was not stored.")
                                }
                                result
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                runCatching {
                                    NexusActionAuditStore.append(applicationContext, draft.name, "FAILED", "Tool execution failed; sensitive details were not stored.")
                                }
                                "Tool execution failed: ${error.message ?: "unknown error"}. Do not claim it succeeded."
                            }
                        }
                    }
                    messages.put(JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", draft.id)
                        .put("content", toolResult.take(6000)))
                    traceLines += "Tool ${totalToolCalls + 1}: ${draft.name} · ${if (approved) "approved" else "declined"}"
                    totalToolCalls++
                }
            }
        }
        error("Agent tool loop exited without a final model response.")
    }

    private fun formatCollaborationTrace(metadata: JSONObject): String {
        val lines = mutableListOf<String>()
        listOf("mode" to "Mode", "task" to "Task", "trace_id" to "Trace", "selected_agent" to "Selected brain", "synthesis_agent" to "Synthesis brain").forEach { (key, label) ->
            metadata.optString(key).takeIf { it.isNotBlank() }?.let { lines += "$label: $it" }
        }
        if (metadata.has("duration_ms")) lines += "Duration: ${metadata.optLong("duration_ms")} ms"
        val participants = metadata.optJSONArray("participants") ?: metadata.optJSONArray("participating_agents")
        if (participants != null && participants.length() > 0) {
            lines += "Participating brains:"
            for (i in 0 until participants.length()) {
                val item = participants.opt(i)
                val id = if (item is JSONObject) item.optString("id", item.optString("agent")) else item?.toString().orEmpty()
                if (id.isNotBlank()) lines += "• $id"
            }
        }
        fun reports(title: String, items: JSONArray?, key: String = "content") {
            if (items == null || items.length() == 0) return
            lines += ""; lines += "$title:"
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val id = item.optString("id", item.optString("agent", "Brain ${i + 1}"))
                lines += "[$id${if (item.has("ok") && !item.optBoolean("ok")) " · failed" else ""}]"
                item.optString(key).takeIf { it.isNotBlank() }?.let { lines += it.take(6000) }
                item.optString("error").takeIf { it.isNotBlank() }?.let { lines += "Error: $it" }
            }
        }
        reports("Independent model responses", metadata.optJSONArray("independent_answers") ?: metadata.optJSONArray("specialist_results"))
        reports("Peer review / discussion", metadata.optJSONArray("peer_reviews") ?: metadata.optJSONArray("peer_review_reports"))
        reports("Failed agents", metadata.optJSONArray("failed_agents"), "error")
        return lines.joinToString("\n").ifBlank { "The connected server returned no detailed collaboration trace." }
    }
    override fun onDestroy() {
        // AiChat.getInferenceEngine() returns a process-wide singleton. An Activity can be
        // destroyed for configuration changes while the process remains alive; destroying the
        // singleton here would leave the next Activity with a cancelled, unusable engine.
        // Native resources are reclaimed when the Android process exits. Users can explicitly
        // unload a model from Settings to release its working memory while the process is alive.
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NexusScreen(
    initialUrl: String,
    initialPrompt: String,
    initialKey: String,
    initialTermuxKey: String,
    initialMcpEndpoint: String,
    initialMcpToken: String,
    initialMcpEnabled: Boolean,
    initialModelPath: String,
    initialModels: List<String>,
    initialWorkspaceModels: List<WorkspaceModel>,
    initialRegistryModels: List<NexusCapabilityModel>,
    initialModelNotices: String,
    initialLicenseTexts: String,
    initialDriveWorkspaceUri: String,
    initialFreeStorageBytes: Long,
    initialChatSessions: List<NexusChatSession>,
    initialChatError: String,
    onPersistChatSessions: suspend (List<NexusChatSession>) -> Unit,
    onListModels: () -> List<String>,
    onSelectModel: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
    onFreeStorage: () -> Long,
    onSave: (String, String) -> Unit,
    onSaveTermuxKey: (String) -> Unit,
    onSaveMcpConfig: (String, String, Boolean) -> Unit,
    onImportModel: suspend (Uri) -> String,
    onConnectDriveWorkspace: (Uri) -> String,
    onInstallDriveModel: suspend (Uri, WorkspaceModel, (Long, Long) -> Unit) -> String,
    onDownloadModel: suspend (WorkspaceModel, (Long, Long) -> Unit) -> String,
    onArchiveAllModelsToDrive: suspend (Uri, List<WorkspaceModel>, (Long, Long) -> Unit) -> Int,
    onLoadLocal: suspend (String) -> Unit,
    onUnloadLocal: suspend () -> Unit,
    onSendLocal: suspend (String, Boolean, suspend (NexusAgentToolDraft) -> Boolean, (String) -> Unit) -> String,
    onSaveMemory: suspend (List<Pair<String, String>>, String) -> String,
    onRestoreMemory: suspend (String) -> List<Pair<String, String>>,
    onRestoreRemoteMemory: suspend (String, String, String) -> List<Pair<String, String>>,
    onFetchModels: suspend (String, String) -> List<String>,
    onSyncMemory: suspend (String, String, List<Pair<String, String>>, String) -> String,
    onDeleteLocalMemory: suspend () -> String,
    onDeleteRemoteMemory: suspend (String, String) -> String,
    onSendRemote: suspend (String, String, List<Pair<String, String>>, String, Boolean, String, List<NexusAttachment>, Boolean, Boolean, suspend (NexusAgentToolDraft) -> Boolean, (String) -> Unit, (String) -> Unit) -> String,
    onRunParallelTasks: suspend (String, String, List<String>) -> List<Pair<String, String>>
) {
    var url by remember { mutableStateOf(initialUrl) }
    var key by remember { mutableStateOf(initialKey) }
    val termuxUrl = "http://localhost:8088"
    var termuxKey by remember { mutableStateOf(initialTermuxKey) }
    var mcpEndpoint by remember { mutableStateOf(initialMcpEndpoint) }
    var mcpToken by remember { mutableStateOf(initialMcpToken) }
    var mcpEnabled by remember { mutableStateOf(initialMcpEnabled) }
    var localModelPath by remember {
        mutableStateOf(initialModelPath.takeIf { it in initialModels } ?: initialModels.minByOrNull { File(it).length() }.orEmpty())
    }
    var installedModels by remember { mutableStateOf(initialModels) }
    var workspaceModels by remember { mutableStateOf(initialWorkspaceModels) }
    var registryDialog by remember { mutableStateOf(false) }
    var noticesDialog by remember { mutableStateOf(false) }
    var licenseTextsDialog by remember { mutableStateOf(false) }
    var driveWorkspaceUri by remember { mutableStateOf(initialDriveWorkspaceUri) }
    var driveWorkspaceName by remember { mutableStateOf(if (initialDriveWorkspaceUri.isBlank()) "Not connected" else "Google Drive workspace") }
    var freeStorageBytes by remember { mutableLongStateOf(initialFreeStorageBytes) }
    var confirmDeleteModel by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf(initialPrompt) }
    var attachments by remember { mutableStateOf(emptyList<NexusAttachment>()) }
    var chatSessions by remember { mutableStateOf(initialChatSessions) }
    var activeSessionId by remember { mutableStateOf(initialChatSessions.firstOrNull()?.id ?: UUID.randomUUID().toString()) }
    var historyDialog by remember { mutableStateOf(false) }
    var historyQuery by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    var renameSessionId by remember { mutableStateOf<String?>(null) }
    var renameSessionTitle by remember { mutableStateOf("") }
    var deleteSessionId by remember { mutableStateOf<String?>(null) }
    var exportMarkdown by remember { mutableStateOf("") }
    var exportedFiles by remember { mutableStateOf(emptyList<NexusExportedFile>()) }
    var exportInProgress by remember { mutableStateOf(false) }
    var reportExportMenuIndex by remember { mutableStateOf<Int?>(null) }
    var speakingResponseIndex by remember { mutableStateOf<Int?>(null) }
    var lastAnalysisSourceFiles by remember { mutableStateOf(emptyList<String>()) }
    var lastAnalysisCoverage by remember { mutableStateOf("") }
    var historyNotice by remember { mutableStateOf(initialChatError) }
    var answer by remember { mutableStateOf("Welcome to WASTI NEXUS. Install a local model to begin private offline chat.") }
    var localFileSearchResults by remember { mutableStateOf<Map<String, List<NexusFileHit>>>(emptyMap()) }
    var conversation by remember { mutableStateOf(initialChatSessions.firstOrNull()?.turns ?: emptyList()) }
    var streamingResponse by remember { mutableStateOf("") }
    var remoteConversation by remember { mutableStateOf(initialChatSessions.firstOrNull()?.remoteTurns ?: emptyList()) }
    var memoryPassphrase by remember { mutableStateOf("") }
    var showDeleteLocalMemoryConfirmation by remember { mutableStateOf(false) }
    var showDeleteRemoteMemoryConfirmation by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var settingsExpanded by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadingModel by remember { mutableStateOf(false) }
    var archivingModels by remember { mutableStateOf(false) }
    var archiveProgress by remember { mutableFloatStateOf(0f) }
    var confirmArchiveAll by remember { mutableStateOf(false) }
    var hybrid by remember { mutableStateOf(false) }
    var parallelTasksDialog by remember { mutableStateOf(false) }
    var parallelTasksInput by remember { mutableStateOf("") }
    var parallelTasksResult by remember { mutableStateOf("") }
    var parallelTasksBusy by remember { mutableStateOf(false) }
    var autoMode by remember { mutableStateOf(false) }
    var offlineMode by remember { mutableStateOf(true) }
    var liteRtBackendPreference by remember {
        mutableStateOf(
            NexusLiteRtBackendPreference.fromStored(
                context.getSharedPreferences("nexus-config", android.content.Context.MODE_PRIVATE)
                    .getString("litert_backend_preference", "auto")
            )
        )
    }
    var liteRtBackendMenuExpanded by remember { mutableStateOf(false) }
    var activeLiteRtBackend by remember { mutableStateOf("") }
    var autoStartTermux by remember {
        mutableStateOf(context.getSharedPreferences("nexus-config", android.content.Context.MODE_PRIVATE)
            .getBoolean("auto_start_termux", false) && termuxKey.length >= 32)
    }
    var localReady by remember { mutableStateOf(false) }
    var loadedModelPath by remember { mutableStateOf("") }
    var autoLoadAttemptedPath by remember { mutableStateOf(localModelPath) }
    var modelLoadError by remember { mutableStateOf("") }
    var activityStatus by remember { mutableStateOf("Ready") }
    var activityEvents by remember { mutableStateOf(emptyList<String>()) }
    var collaborationTrace by remember { mutableStateOf("") }
    var collaborationExpanded by remember { mutableStateOf(false) }
    var activeGenerationJob by remember { mutableStateOf<Job?>(null) }
    var firstTokenSeen by remember { mutableStateOf(false) }
    fun recordActivity(message: String) {
        activityStatus = message
        activityEvents = NexusActivityLog.append(activityEvents, message)
    }
    var agentId by remember { mutableStateOf("nexus-gemma-4-26b-a4b") }
    var remoteModels by remember { mutableStateOf(emptyList<String>()) }
    var termuxModels by remember { mutableStateOf(emptyList<String>()) }
    var remoteMenuExpanded by remember { mutableStateOf(false) }
    var attachmentMenuExpanded by remember { mutableStateOf(false) }
    var drawerDestination by remember { mutableStateOf("Chat") }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    var agentToolsEnabled by remember {
        mutableStateOf(context.getSharedPreferences("nexus-agent-tools", android.content.Context.MODE_PRIVATE).getBoolean("enabled", false))
    }
    var showDeviceControlDisclosure by remember { mutableStateOf(false) }
    var pendingReminderDraft by remember { mutableStateOf<NexusReminderDraft?>(null) }
    var pendingDeviceAction by remember { mutableStateOf<NexusDeviceActionDraft?>(null) }
    var showPermissionDashboard by remember { mutableStateOf(false) }
    var showSharedStorageAccessDialog by remember { mutableStateOf(false) }
    var showActionAudit by remember { mutableStateOf(false) }
    var pendingAgentToolApproval by remember { mutableStateOf<PendingNexusAgentApproval?>(null) }
    var actionAuditRecords by remember { mutableStateOf(emptyList<NexusActionAuditRecord>()) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        answer = if (granted) "Reminder notification permission enabled." else "Reminder saved, but notifications are disabled. Enable them in Android App permissions to receive alerts."
    }
    var deviceControlEnabled by remember { mutableStateOf(NexusAccessibilityService.isEnabled(context)) }
    var allowFileContextOnline by remember {
        mutableStateOf(context.getSharedPreferences("nexus-accessibility", android.content.Context.MODE_PRIVATE)
            .getBoolean("allow_file_context_online", false))
    }
    var allowPersonalMemoryOnline by remember {
        mutableStateOf(context.getSharedPreferences("nexus-personal-memory", android.content.Context.MODE_PRIVATE)
            .getBoolean("allow_online_memory", false))
    }
    var durableTasksEnabled by remember {
        mutableStateOf(context.getSharedPreferences("nexus-config", android.content.Context.MODE_PRIVATE)
            .getBoolean("durable_tasks_enabled", false))
    }
    val clipboardManager = LocalClipboardManager.current
    val configuredRemoteModelCount = NexusRuntimePolicy.configuredRemoteBrainCount(remoteModels)
    val remoteHybridAvailable = NexusRuntimePolicy.supportsHybrid(remoteModels)
    LaunchedEffect(localReady, loadedModelPath) {
        activeLiteRtBackend = if (
            localReady && NexusModelFormatPolicy.detect(loadedModelPath) == NexusModelFormat.LITERTLM
        ) {
            context.getSharedPreferences("nexus-config", android.content.Context.MODE_PRIVATE)
                .getString("litert_backend_last", "").orEmpty()
        } else {
            ""
        }
    }
    val scope = rememberCoroutineScope()
    fun startOfflineSpeechInput() {
        if (busy) return
        busy = true
        recordActivity("Starting Android on-device speech recognition · no network recognizer will be used…")
        activeGenerationJob = scope.launch {
            try {
                val spoken = NexusOfflineSpeechInput.recognize(context)
                prompt = listOf(prompt.trim(), spoken).filter(String::isNotBlank).joinToString(" ")
                recordActivity("Speech captured locally · ready to send to the offline model.")
            } catch (cancelled: CancellationException) {
                recordActivity("On-device speech input cancelled.")
                throw cancelled
            } catch (error: Exception) {
                answer = "Offline voice input unavailable: ${error.message ?: error.javaClass.simpleName}"
                recordActivity("On-device speech input failed · check microphone permission and offline language pack.")
            } finally {
                activeGenerationJob = null
                busy = false
            }
        }
    }
    val speechPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startOfflineSpeechInput()
        } else {
            answer = "Microphone permission was not granted. No audio was recorded."
            recordActivity("Speech input not started · microphone permission denied.")
        }
    }
    LaunchedEffect(offlineMode, url, key) {
        // Offline mode must not contact the gateway, even for a model-catalogue probe.
        if (offlineMode) return@LaunchedEffect
        // A saved HTTPS endpoint should be ready for Auto/Online routing without
        // requiring the user to discover and press the manual catalogue-refresh button.
        if (!url.startsWith("https://") || key.length < 32) {
            remoteModels = emptyList()
        } else {
            delay(700)
            try {
                val fetchedModels = onFetchModels(url, key)
                val eligibleModels = NexusRuntimePolicy.filterKnownProviderFreeModels(url, fetchedModels)
                remoteModels = eligibleModels
                if (agentId !in eligibleModels) agentId = eligibleModels.firstOrNull().orEmpty()
                activityStatus = if (eligibleModels.isEmpty()) {
                    "Gateway is reachable, but no approved online inference models are configured."
                } else {
                    "Online catalogue ready · ${eligibleModels.size} compatible model entries loaded."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                remoteModels = emptyList()
                activityStatus = "Online catalogue unavailable · ${error.message ?: error.javaClass.simpleName}"
            }
        }
    }
    BackHandler(enabled = settingsExpanded || drawerState.isOpen) {
        if (drawerState.isOpen) {
            scope.launch { drawerState.close() }
        } else {
            settingsExpanded = false
            drawerDestination = "Chat"
        }
    }
    val chatScrollState = rememberScrollState()
    fun selectAndLoadModel(path: String) {
        if (busy || !File(path).isFile) return
        offlineMode = true
        autoMode = false
        localModelPath = path
        onSelectModel(path)
        if (localReady && loadedModelPath == path) {
            answer = "${File(path).name} is already loaded and ready for offline chat."
            return
        }
        scope.launch {
            busy = true
            try {
                if (localReady && loadedModelPath != path) onUnloadLocal()
                localReady = false
                loadedModelPath = ""
                modelLoadError = ""
                autoLoadAttemptedPath = path
                onLoadLocal(path)
                localReady = true
                loadedModelPath = path
                answer = "${File(path).name} selected and loaded. Offline chat is ready."
            } catch (error: Exception) {
                localReady = false
                loadedModelPath = ""
                modelLoadError = error.message ?: error.javaClass.simpleName
                answer = "Could not load ${File(path).name}: $modelLoadError"
            } finally {
                busy = false
            }
        }
    }
    // Coalesce native token callbacks into one bounded signal. Token text is accumulated
    // separately so a fast model cannot create an unbounded Channel<String> backlog.
    val streamTokens = remember { Channel<Unit>(Channel.CONFLATED) }
    val pendingStreamTokens = remember { StringBuilder() }
    val streamBuffer = remember { StringBuilder() }
    LaunchedEffect(streamTokens) {
        while (isActive) {
            streamTokens.receive()
            delay(40)
            val batch = synchronized(pendingStreamTokens) {
                pendingStreamTokens.toString().also { pendingStreamTokens.setLength(0) }
            }
            if (batch.isNotEmpty()) {
                streamBuffer.append(batch)
                streamingResponse = NexusResponseSanitizer.sanitize(streamBuffer.toString())
            }
        }
    }
    fun queueStreamToken(token: String) {
        synchronized(pendingStreamTokens) { pendingStreamTokens.append(token) }
        streamTokens.trySend(Unit)
    }
    fun receiveStreamToken(token: String) {
        if (!firstTokenSeen) {
            firstTokenSeen = true
            recordActivity("Model started responding · receiving answer tokens…")
        }
        queueStreamToken(token)
    }
    fun startNewChat() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        synchronized(pendingStreamTokens) { pendingStreamTokens.setLength(0) }
        while (streamTokens.tryReceive().isSuccess) Unit
        streamBuffer.setLength(0)
        streamingResponse = ""
        activityEvents = emptyList()
        conversation = emptyList()
        remoteConversation = emptyList()
        collaborationTrace = ""
        activeSessionId = UUID.randomUUID().toString()
        answer = "New conversation started."

        val resetPath = localModelPath
        if (localReady && resetPath.isNotBlank()) {
            busy = true
            recordActivity("Resetting local model context in background…")
            scope.launch {
                try {
                    onUnloadLocal()
                    localReady = false
                    loadedModelPath = ""
                    onLoadLocal(resetPath)
                    localReady = true
                    loadedModelPath = resetPath
                    recordActivity("Ready · local model loaded")
                } catch (error: Exception) {
                    localReady = false
                    loadedModelPath = ""
                    answer = "New chat is ready, but the model needs reloading: ${error.message}"
                } finally {
                    busy = false
                }
            }
        }
    }
    suspend fun persistConversation(turns: List<Pair<String, String>>, remoteTurns: List<Pair<String, String>>) {
        if (turns.isEmpty() || initialChatError.isNotBlank()) return
        val existing = chatSessions.firstOrNull { it.id == activeSessionId }
        val updatedSession = NexusChatSession.createOrUpdate(existing, turns, remoteTurns)
        val updatedSessions = (chatSessions.filterNot { it.id == activeSessionId } + updatedSession)
            .sortedByDescending { it.updatedAt }
        withContext(Dispatchers.IO) { onPersistChatSessions(updatedSessions) }
        chatSessions = updatedSessions
    }
    suspend fun requestAgentToolApproval(draft: NexusAgentToolDraft): Boolean {
        val completion = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main.immediate) {
            recordActivity("Waiting for your approval · ${draft.name}")
            pendingAgentToolApproval = PendingNexusAgentApproval(draft, completion)
        }
        return try {
            val approved = completion.await()
            withContext(Dispatchers.Main.immediate) {
                recordActivity(if (approved) "Tool approved · ${draft.name} · executing with audit" else "Tool declined · ${draft.name} · no action executed")
            }
            approved
        } finally {
            withContext(Dispatchers.Main.immediate) {
                if (pendingAgentToolApproval?.completion === completion) pendingAgentToolApproval = null
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(exportMarkdown) }
                    ?: error("Could not open the selected export destination.")
            }.onSuccess { historyNotice = "Conversation exported successfully." }
                .onFailure { historyNotice = "Export failed: ${it.message}" }
        }
    }
    fun exportReport(format: String, report: NexusReportDocument) {
        if (exportInProgress) return
        exportInProgress = true
        recordActivity("Creating $format report and saving it to Downloads…")
        scope.launch {
            try {
                val exported = withContext(Dispatchers.IO) {
                    NexusReportExporter.saveToDownloads(context, format, report)
                }
                exportedFiles = (listOf(exported) + exportedFiles.filterNot { it.uri == exported.uri }).take(10)
                recordActivity("Saved ${exported.fileName} · Downloads/WASTI NEXUS")
            } catch (error: Exception) {
                recordActivity("Report export failed: ${error.message ?: error.javaClass.simpleName}")
            } finally {
                exportInProgress = false
            }
        }
    }
    LaunchedEffect(conversation.size, busy, settingsExpanded) {
        if (!settingsExpanded) chatScrollState.animateScrollTo(chatScrollState.maxValue)
    }
    // Automatically load the selected model after launch, import or model selection.
    LaunchedEffect(localModelPath, installedModels) {
        androidx.compose.runtime.snapshotFlow { busy }.first { isBusy -> !isBusy }
        if (!NexusStartupPolicy.shouldAutoLoadSelectedModel(
                localModelPath, installedModels, loadedModelPath, autoLoadAttemptedPath
            )
        ) return@LaunchedEffect
        autoLoadAttemptedPath = localModelPath
        modelLoadError = ""
        busy = true
        try {
            if (localReady && loadedModelPath.isNotBlank()) onUnloadLocal()
            localReady = false
            loadedModelPath = ""
            onLoadLocal(localModelPath)
            localReady = true
            loadedModelPath = localModelPath
            answer = "${File(localModelPath).name} loaded automatically. Offline chat is ready."
        } catch (error: Exception) {
            localReady = false
            loadedModelPath = ""
            modelLoadError = error.message ?: error.javaClass.simpleName
            answer = "Automatic model load failed: $modelLoadError"
        } finally {
            busy = false
        }
    }
    val driveWorkspacePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                driveWorkspaceName = onConnectDriveWorkspace(uri)
                driveWorkspaceUri = uri.toString()
                answer = "Google Drive model workspace connected. Local model downloads need no AI API key."
            } catch (error: Exception) {
                answer = "Could not connect Google Drive folder: ${error.message}"
            }
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) {
            runCatching {
                require(attachments.size < 4) { "You can attach up to four files per message." }
                require(attachments.count { it.imageDataUrl != null } < 2) { "You can attach up to two images per message." }
                val output = java.io.ByteArrayOutputStream()
                require(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, output)) { "Could not encode the camera photo." }
                val encoded = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                attachments = attachments + NexusAttachment(
                    name = "camera-${System.currentTimeMillis()}.jpg",
                    mimeType = "image/jpeg",
                    imageDataUrl = "data:image/jpeg;base64,$encoded"
                )
                answer = "Photo captured and attached. Review it before sending."
            }.onFailure { answer = "Camera capture failed: ${it.message}" }
        }
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            try {
                require(attachments.size < 4) { "You can attach up to four files per message." }
                require(attachments.count { it.imageDataUrl != null } < 2) { "You can attach up to two images per message." }
                val attachment = withContext(Dispatchers.IO) { readNexusAttachment(context, uri) }
                attachments = attachments + attachment
                answer = "Attached " + attachment.name + ". On-device OCR and visual labels are ready."
            } catch (error: Exception) { answer = "Photo attachment failed: " + error.message }
        }
    }
    val attachmentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) scope.launch {
            try {
                require(attachments.size < 4) { "You can attach up to four files per message." }
                require(attachments.none { it.mimeType.startsWith("video/") }) { "Attach one video per message to keep analysis bounded." }
                val attachment = withContext(Dispatchers.IO) { readNexusAttachment(context, uri) }
                if (attachment.imageDataUrl != null) {
                    require(attachments.count { it.imageDataUrl != null } < 2) { "You can attach up to two images per message." }
                }
                attachments = attachments + attachment
                answer = "Attached " + attachment.name + when {
                    attachment.mimeType.startsWith("video/") -> ". Up to 12 video keyframes were sampled locally; on-device soundtrack transcription was attempted when supported."
                    attachment.mimeType.startsWith("audio/") -> ". On-device speech transcription is attached to this message."
                    else -> "."
                }
            } catch (error: Exception) {
                answer = "Attachment rejected: " + (error.message ?: "unsupported file")
            }
        }
    }
    val modelPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                try {
                    if (localReady) onUnloadLocal()
                    localReady = false
                    loadedModelPath = ""
                    localModelPath = onImportModel(uri)
                    installedModels = onListModels()
                    freeStorageBytes = onFreeStorage()
                    modelLoadError = ""
                    autoLoadAttemptedPath = ""
                    answer = if (NexusModelFormatPolicy.detect(localModelPath) == NexusModelFormat.GGUF) "GGUF metadata validated. The model is installed; load it from the model library when ready." else "LiteRT-LM model file imported. Its container and hardware compatibility will be checked when you load it."
                } catch (error: Exception) {
                    answer = "Model import failed: ${error.message}"
                } finally {
                    busy = false
                }
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !busy,
        drawerContent = {
            ModalDrawerSheet {
                Text("WASTI NEXUS", modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp), style = MaterialTheme.typography.titleLarge)
                NavigationDrawerItem(label = { Text("New chat") }, selected = false, icon = { Icon(Icons.Default.Add, contentDescription = null) }, onClick = {
                    drawerDestination = "Chat"
                    startNewChat()
                    scope.launch { drawerState.close() }
                })
                NavigationDrawerItem(label = { Text("Chat history") }, selected = drawerDestination == "History", icon = { Icon(Icons.Default.History, contentDescription = null) }, onClick = {
                    drawerDestination = "History"; historyDialog = true; scope.launch { drawerState.close() }
                })
                NavigationDrawerItem(label = { Text("Models & settings") }, selected = drawerDestination == "Settings", icon = { Icon(Icons.Default.Tune, contentDescription = null) }, onClick = {
                    drawerDestination = "Settings"; settingsExpanded = true; scope.launch { drawerState.close() }
                })
                NavigationDrawerItem(label = { Text("Contacts & calling") }, selected = false, icon = { Icon(Icons.Default.Person, contentDescription = null) }, onClick = {
                    context.startActivity(Intent(context, NexusContactsActivity::class.java))
                    scope.launch { drawerState.close() }
                })
                NavigationDrawerItem(label = { Text("My location") }, selected = false, icon = { Icon(Icons.Default.Place, contentDescription = null) }, onClick = {
                    context.startActivity(Intent(context, NexusLocationActivity::class.java))
                    scope.launch { drawerState.close() }
                })
                NavigationDrawerItem(label = { Text("Health & sensors") }, selected = false, icon = { Icon(Icons.Default.Favorite, contentDescription = null) }, onClick = {
                    context.startActivity(Intent(context, NexusHealthActivity::class.java))
                    scope.launch { drawerState.close() }
                })
                NavigationDrawerItem(label = { Text("Install APK") }, selected = false, icon = { Icon(Icons.Default.Android, contentDescription = null) }, onClick = {
                    context.startActivity(Intent(context, NexusApkInstallerActivity::class.java))
                    scope.launch { drawerState.close() }
                })
                NavigationDrawerItem(label = { Text(if (hybrid) "Hybrid Team · On" else "Hybrid Team") }, selected = hybrid, icon = { Icon(Icons.Default.Tune, contentDescription = null) }, onClick = {
                    if (!offlineMode && remoteHybridAvailable) hybrid = !hybrid
                    else answer = "Hybrid Team requires Online mode and at least two configured remote models."
                    scope.launch { drawerState.close() }
                })
                NavigationDrawerItem(label = { Text("Parallel Tasks") }, selected = parallelTasksDialog, icon = { Icon(Icons.Default.Add, contentDescription = null) }, onClick = {
                    if (!offlineMode && remoteHybridAvailable && key.length >= 32) {
                        parallelTasksResult = ""
                        parallelTasksDialog = true
                    } else {
                        answer = "Parallel Tasks requires Online mode, a valid gateway key, and at least two configured online brains."
                    }
                    scope.launch { drawerState.close() }
                })
                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                Text("Private on-device inference and your configured model workspace.", modifier = Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) {
    SelectionContainer {
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = {
                        if (settingsExpanded) {
                            settingsExpanded = false
                            drawerDestination = "Chat"
                        } else {
                            scope.launch { drawerState.open() }
                        }
                    }) {
                        if (settingsExpanded) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to chat")
                        } else {
                            Icon(Icons.Default.Menu, contentDescription = "Open navigation")
                        }
                    }
                },
                title = {
                    Column {
                        Text("WASTI NEXUS")
                        Text(
                            when {
                                offlineMode -> "OFFLINE · PRIVATE ON-DEVICE"
                                autoMode -> "AUTO · LOCAL FIRST WITH ONLINE FALLBACK"
                                else -> "ONLINE · HOSTED AI"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
                    ) {
                        TextButton(onClick = {
                            val activity = context as? Activity
                            if (activity != null) {
                                runCatching {
                                    val params = PictureInPictureParams.Builder()
                                        .setAspectRatio(Rational(16, 9))
                                        .build()
                                    if (!activity.enterPictureInPictureMode(params)) {
                                        answer = "Android could not enter picture-in-picture mode on this device."
                                    }
                                }.onFailure { answer = "Picture-in-picture is unavailable: " + (it.message ?: "unsupported by Android") }
                            }
                        }) { Text("PiP") }
                    }
                    IconButton(onClick = { startNewChat() }) { Icon(Icons.Default.Add, contentDescription = "New chat") }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth()) {
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (attachments.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            attachments.forEachIndexed { index, attachment ->
                                AssistChip(
                                    onClick = { if (!busy) attachments = attachments.filterIndexed { itemIndex, _ -> itemIndex != index } },
                                    label = { Text(attachment.name + "  ×", maxLines = 1) },
                                    enabled = !busy
                                )
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box {
                            IconButton(enabled = !busy && attachments.size < 4, onClick = { attachmentMenuExpanded = true }) {
                                Icon(Icons.Default.Add, contentDescription = "Add photos or files")
                            }
                            DropdownMenu(expanded = attachmentMenuExpanded, onDismissRequest = { attachmentMenuExpanded = false }) {
                                DropdownMenuItem(text = { Text("Choose a photo") }, leadingIcon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) }, onClick = {
                                    attachmentMenuExpanded = false; photoPicker.launch("image/*")
                                })
                                DropdownMenuItem(text = { Text("Take a photo") }, leadingIcon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) }, onClick = {
                                    attachmentMenuExpanded = false
                                    runCatching { cameraLauncher.launch(null) }
                                        .onFailure { answer = "No compatible camera app is available." }
                                })
                                DropdownMenuItem(text = { Text("Browse files on device") }, leadingIcon = { Icon(Icons.Default.AttachFile, contentDescription = null) }, onClick = {
                                    attachmentMenuExpanded = false; attachmentPicker.launch(arrayOf("*/*"))
                                })
                            }
                        }
                        Text(
                            if (attachments.isEmpty()) "Add photos or files" else "${attachments.size} attachment(s) · tap a chip to remove",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.weight(1f))
                        if (!offlineMode) {
                            FilterChip(
                                selected = hybrid,
                                onClick = { hybrid = !hybrid },
                                enabled = !busy && remoteHybridAvailable,
                                label = { Text("Hybrid team") }
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = prompt,
                            onValueChange = { prompt = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Message WASTI NEXUS") },
                            maxLines = 5,
                            enabled = !busy
                        )
                        IconButton(enabled = !busy, onClick = {
                            if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                startOfflineSpeechInput()
                            } else {
                                speechPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                            }
                        }) { Icon(Icons.Default.Mic, contentDescription = "Offline voice input") }
                        if (activeGenerationJob != null) {
                            IconButton(onClick = { activeGenerationJob?.cancel() }) {
                                Icon(Icons.Default.Stop, contentDescription = "Stop generation")
                            }
                        } else Button(
                            enabled = !busy && (prompt.isNotBlank() || attachments.isNotEmpty()) &&
                                (!offlineMode || attachments.any { it.imageDataUrl != null } ||
                                    localReady || File(localModelPath).isFile || termuxModels.isNotEmpty() || termuxKey.length >= 32),
                            onClick = {
                                val submittedPrompt = prompt.trim()
                                val deviceActionDraft = NexusDeviceActionParser.parse(submittedPrompt)
                                if (deviceActionDraft != null) {
                                    pendingDeviceAction = deviceActionDraft
                                    return@Button
                                }
                                val reminderDraft = NexusReminderParser.parse(submittedPrompt, System.currentTimeMillis())
                                if (reminderDraft != null) {
                                    pendingReminderDraft = reminderDraft
                                    return@Button
                                }
                                val submittedAttachments = attachments.toList()
                                val imageAttachments = submittedAttachments.any { it.imageDataUrl != null }
                                collaborationTrace = ""
                                collaborationExpanded = false
                                streamBuffer.clear()
                                streamingResponse = ""
                                firstTokenSeen = false
                                activityEvents = emptyList()
                                recordActivity("Request received · classifying task and checking available AI runtimes…")
                                busy = true
                                activeGenerationJob = scope.launch {
                                    var usedRemote = false
                                    var usedTermux = false
                                    var attemptedLocalInference = false
                                    try {
                                        val mode = when {
                                            offlineMode -> NexusMode.OFFLINE
                                            autoMode -> NexusMode.AUTO
                                            else -> NexusMode.ONLINE
                                        }
                                        recordActivity("Understanding your request and classifying the task...")
                                        if (imageAttachments && !offlineMode) {
                                            require(!offlineMode) { "Image understanding requires Online or Auto mode and a configured vision-capable self-hosted model." }
                                            val root = url.trim().trimEnd('/')
                                            val targetAgent = NexusRuntimePolicy.selectRemoteModelId(
                                                NexusTask.VISION, remoteModels, agentId, preferGatewayAuto = autoMode
                                            )
                                            require(key.length >= 32 && root.startsWith("https://") &&
                                                targetAgent != null
                                            ) {
                                                "Configure and refresh a remote endpoint with a verified vision-capable model before sending images."
                                            }
                                            val imageAnalysisContext = buildString {
                                            append(submittedPrompt.ifBlank { "Analyze attached image(s)." })
                                            submittedAttachments.filter { it.imageDataUrl != null && !it.textContent.isNullOrBlank() }.forEach { attachment ->
                                                append("\n\n[On-device OCR and visual labels for ").append(attachment.name).append("]\n")
                                                append(attachment.textContent.orEmpty())
                                            }
                                        }
                                        val baseImagePrompt = NexusAppKnowledge.enrich(context, imageAnalysisContext)
                                        val imageMemories = if (allowPersonalMemoryOnline) withContext(Dispatchers.IO) {
                                            NexusPersonalMemoryStore.relevant(context, imageAnalysisContext)
                                        } else emptyList()
                                        val appAwarePrompt = NexusAppKnowledge.withPersonalMemory(baseImagePrompt, imageMemories)
                                        val result = NexusResponseSanitizer.requireVisibleResponse(
                                            onSendRemote(url, key, remoteConversation, appAwarePrompt, false, requireNotNull(targetAgent), submittedAttachments, false, allowFileContextOnline, { draft -> requestAgentToolApproval(draft) }, { collaborationTrace = it }, { token -> receiveStreamToken(token) }),
                                            "Online vision runtime"
                                        )
                                            val displayPrompt = (submittedPrompt.ifBlank { "Analyze attached image(s)." }) +
                                                submittedAttachments.joinToString(prefix = "\n\n[Attached: ", postfix = "]") { it.name }
                                            val updatedConversation = conversation + (displayPrompt to result)
                                            val updatedRemoteConversation = remoteConversation + (displayPrompt to result)
                                            conversation = updatedConversation
                                            remoteConversation = updatedRemoteConversation
                                            runCatching { persistConversation(updatedConversation, updatedRemoteConversation) }
                                                .onFailure { historyNotice = "Reply completed, but local history could not be saved: ${it.message}" }
                                            streamingResponse = ""
                                            prompt = ""
                                            attachments = emptyList()
                                            recordActivity("Completed · online vision inference")
                                            answer = "Completed via configured self-hosted vision model."
                                            return@launch
                                        }
                                        var textContextPrompt = buildString {
                                            append(submittedPrompt)
                                            submittedAttachments.filter { it.textContent != null }.forEach { attachment ->
                                                append("\n\n[Attached file: ").append(attachment.name).append("]\n")
                                                append(attachment.textContent.orEmpty())
                                            }
                                        }
                                        val offlineImageEvidence = submittedAttachments.any {
                                            it.imageDataUrl != null && !it.textContent.isNullOrBlank()
                                        }
                                        val offlineAudioEvidence = submittedAttachments.any {
                                            (it.mimeType.startsWith("audio/") || it.mimeType.startsWith("video/")) &&
                                                !it.textContent.isNullOrBlank()
                                        }
                                        if (offlineMode && offlineImageEvidence) {
                                            textContextPrompt += "\n\n[OFFLINE IMAGE EVIDENCE LIMIT] The local model receives only on-device OCR and coarse image labels extracted above, not the original image pixels. Answer only from that extracted evidence. Do not claim full visual understanding or invent objects, colors, layouts, people, or details that were not extracted."
                                        }
                                        if (offlineMode && offlineAudioEvidence) {
                                            textContextPrompt += "\n\n[OFFLINE AUDIO/VIDEO EVIDENCE LIMIT] The local model receives only the on-device transcript and/or sampled frame OCR/coarse labels included above. Do not claim full audio-video understanding, exact speaker identity, emotion, or events that the extracted evidence does not establish."
                                        }
                                        // Device/system facts are read from Android APIs only when requested.
                                        // They are separate from shared-storage permission and file-search evidence.
                                        if (NexusDeviceContext.isDeviceInfoRequest(submittedPrompt)) {
                                            textContextPrompt += "\n\n" + withContext(Dispatchers.IO) {
                                                NexusDeviceContext.capture(context)
                                            }
                                        }
                                        if (NexusModelIdentityContext.isCreatorQuestion(submittedPrompt)) {
                                            val activeModelId = if (offlineMode) {
                                                localModelPath.substringAfterLast('/').substringBeforeLast('.')
                                            } else {
                                                agentId.ifBlank {
                                                    localModelPath.substringAfterLast('/').substringBeforeLast('.')
                                                }
                                            }
                                            textContextPrompt += "\n\n" + withContext(Dispatchers.IO) {
                                                NexusModelIdentityContext.capture(context, activeModelId)
                                            }
                                        }
                                        val fileSearchRequest = NexusFileSearch.isSearchRequest(submittedPrompt)
                                        val storageAnalysisIntent = NexusAnalysisPlan.isWorkspaceAnalysisRequest(submittedPrompt)
                                        val sharedStorageAvailable = NexusFileSearch.hasAccess()
                                        val storageAnalysisRequest = storageAnalysisIntent && sharedStorageAvailable
                                        var storageAnalysisEmptyEvidenceMessage: String? = null
                                        val storageAnalysisStageReports = mutableListOf<String>()
                                        var storageAnalysisReportsHierarchical = false
                                        var storageAnalysisSynthesisRound = 1
                                        var searchedFileHits: List<NexusFileHit> = emptyList()
                                        if (!storageAnalysisRequest) {
                                            lastAnalysisSourceFiles = emptyList()
                                            lastAnalysisCoverage = ""
                                        }
                                        val fileContextIntent = fileSearchRequest || storageAnalysisIntent
                                        val fileContextRequest = fileContextIntent && sharedStorageAvailable
                                        val sharedStoragePermissionMissing = NexusRuntimePolicy.shouldRequestSharedStorageAccess(
                                            fileContextIntent, sharedStorageAvailable
                                        )
                                        if (sharedStoragePermissionMissing) {
                                            if (NexusFileSearch.isPersonalIdentityRequest(submittedPrompt)) {
                                                // Do not block a useful profile answer when saved memory is available.
                                                // The model must explicitly disclose that shared files were not searched.
                                                textContextPrompt += "\n\n[SHARED STORAGE NOT SEARCHED] Android has not granted NEXUS all-files access. Use only saved personal memory and other evidence actually supplied. Do not claim to have inspected phone files."
                                                recordActivity("Using saved personal memory · shared-storage permission not granted")
                                            } else {
                                                showSharedStorageAccessDialog = true
                                                recordActivity("Waiting for shared-storage permission")
                                                answer = "Android needs your approval before NEXUS can inspect shared phone storage. No files are accessed until you grant it."
                                                return@launch
                                            }
                                        }
                                        if (fileSearchRequest && sharedStorageAvailable) {
                                            recordActivity("Searching shared storage locally…")
                                            val searchProgressHandler = android.os.Handler(android.os.Looper.getMainLooper())
                                            val deepFileAnalysis = NexusFileSearch.wantsDeepAnalysis(submittedPrompt)
                                            if (deepFileAnalysis) {
                                                recordActivity("Extracting deeper content from the strongest file matches…")
                                            }
                                            searchedFileHits = withContext(Dispatchers.IO) {
                                                val candidates = NexusFileSearch.search(context, submittedPrompt) { visited, textScanned, richScanned, matches ->
                                                    if (visited % 500 == 1) {
                                                        searchProgressHandler.post {
                                                            recordActivity("Searching storage · $visited entries · $textScanned text files · $richScanned documents/images inspected · $matches matches")
                                                        }
                                                    }
                                                }
                                                if (deepFileAnalysis) NexusFileSearch.expandForAnalysis(context, submittedPrompt, candidates)
                                                else candidates
                                            }
                                            // Feed source-attributed local results into the selected model so it can
                                            // explain relevance and distinguish metadata from actual extracted evidence.
                                            textContextPrompt += "\n\n" + NexusFileSearch.formatForModel(submittedPrompt, searchedFileHits)
                                            recordActivity("Found ${searchedFileHits.size} candidate files · asking the selected brain to evaluate relevance…")
                                        } else if (storageAnalysisRequest) {
                                            NexusStorageIndexWork.cancel(context)
                                            recordActivity("Finishing any background index page, then scanning shared storage locally…")
                                            val progressHandler = android.os.Handler(android.os.Looper.getMainLooper())
                                            val sourcePaths = linkedSetOf<String>()
                                            val unsupportedTypes = linkedMapOf<String, Int>()
                                            var scanOffset = 0L
                                            var scanPages = 0
                                            var entriesVisited = 0
                                            var filesExtracted = 0
                                            var filesReused = 0
                                            var filesAddedOrUpdated = 0
                                            var filesRemoved = 0
                                            var filesUnsupported = 0
                                            var filesTooLarge = 0
                                            var filesInaccessible = 0
                                            var extractionErrors = 0
                                            var extractedCharacters = 0
                                            var contentTruncated = false
                                            while (true) {
                                                val previousOffset = scanOffset
                                                val page = withContext(Dispatchers.IO) {
                                                    NexusStorageKnowledgeScanner.scan(context, startOffset = scanOffset, onProgress = { visited, extracted ->
                                                        if (visited % 20 == 0 || (extracted > 0 && extracted % 10 == 0)) {
                                                            progressHandler.post {
                                                                recordActivity("Inspecting storage page ${scanPages + 1} · $visited entries · $extracted files extracted")
                                                            }
                                                        }
                                                    })
                                                }
                                                scanPages++
                                                entriesVisited = (entriesVisited.toLong() + page.entriesVisited).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                filesExtracted = (filesExtracted.toLong() + page.filesExtracted).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                filesReused = (filesReused.toLong() + page.filesReusedFromIndex).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                filesAddedOrUpdated = (filesAddedOrUpdated.toLong() + page.filesAddedOrUpdatedInIndex).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                filesRemoved = (filesRemoved.toLong() + page.filesRemovedFromIndex).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                filesUnsupported = (filesUnsupported.toLong() + page.filesSkippedAsUnsupported).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                filesTooLarge = (filesTooLarge.toLong() + page.filesSkippedAsTooLarge).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                filesInaccessible = (filesInaccessible.toLong() + page.filesSkippedAsInaccessible).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                extractionErrors = (extractionErrors.toLong() + page.extractionErrors).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                extractedCharacters = (extractedCharacters.toLong() + page.totalExtractedCharacters).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                contentTruncated = contentTruncated || page.contentTruncated
                                                sourcePaths.addAll(page.sources.map { it.path })
                                                page.unsupportedFileTypes.forEach { (extension, count) ->
                                                    unsupportedTypes[extension] = ((unsupportedTypes[extension] ?: 0).toLong() + count)
                                                        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                                                }
                                                scanOffset = page.nextOffset
                                                if (!page.hasMore) break
                                                check(scanOffset > previousOffset) {
                                                    "The shared-storage scan could not advance its cursor. Stop and retry rather than looping forever."
                                                }
                                                recordActivity("Continuing complete storage scan · page $scanPages · $entriesVisited entries visited · $filesExtracted files extracted")
                                            }
                                            lastAnalysisSourceFiles = sourcePaths.toList()
                                            val completeScan = NexusStorageScanResult(
                                                sources = emptyList(),
                                                entriesVisited = entriesVisited,
                                                filesExtracted = filesExtracted,
                                                filesReusedFromIndex = filesReused,
                                                filesAddedOrUpdatedInIndex = filesAddedOrUpdated,
                                                filesRemovedFromIndex = filesRemoved,
                                                filesSkippedAsUnsupported = filesUnsupported,
                                                filesSkippedAsTooLarge = filesTooLarge,
                                                extractionErrors = extractionErrors,
                                                truncated = contentTruncated,
                                                totalExtractedCharacters = extractedCharacters,
                                                unsupportedFileTypes = unsupportedTypes.toMap(),
                                                nextOffset = scanOffset,
                                                hasMore = false,
                                                contentTruncated = contentTruncated,
                                                filesSkippedAsInaccessible = filesInaccessible
                                            )
                                            storageAnalysisEmptyEvidenceMessage = NexusStorageScanDiagnostics.emptyEvidenceMessage(completeScan)
                                            lastAnalysisCoverage = "Completed $scanPages bounded scan pages across $entriesVisited accessible shared-storage entries; extracted $filesExtracted supported files ($filesReused reused from the encrypted on-device index, $filesAddedOrUpdated added/updated, $filesRemoved missing or changed entries pruned); $filesUnsupported unsupported; $filesTooLarge skipped by format or page input budgets; $filesInaccessible unreadable files skipped; $extractionErrors extraction errors; $extractedCharacters characters extracted; truncated=$contentTruncated. Extracted text is stored only in the AES-256-GCM encrypted local index. Evidence is streamed from encrypted shards into bounded model stages. Unsupported formats, Android-inaccessible folders, and extractor-reported truncation remain explicit coverage limitations."
                                            recordActivity("Storage scan complete · $filesExtracted files indexed across $scanPages pages. Preparing streamed evidence analysis…")
                                        }
                                        // Retrieval and routing must use the user's query, not extracted file contents.
                                        // Otherwise arbitrary document text can trigger unrelated app knowledge,
                                        // personal-memory matches or the wrong task/model route.
                                        val appKnowledgePrompt = if (fileSearchRequest || storageAnalysisRequest) submittedPrompt
                                            else NexusAppKnowledge.enrich(context, submittedPrompt)
                                        val baseAppAwarePrompt = if (storageAnalysisRequest) textContextPrompt
                                            else appKnowledgePrompt + textContextPrompt.removePrefix(submittedPrompt)
                                        val relevantPersonalMemories = if (storageAnalysisRequest) emptyList() else withContext(Dispatchers.IO) {
                                            NexusPersonalMemoryStore.relevant(context, submittedPrompt)
                                        }
                                        val localAppAwarePrompt = NexusAppKnowledge.withPersonalMemory(baseAppAwarePrompt, relevantPersonalMemories)
                                        // Reuse only the already-encrypted local index. This retrieval never scans new files,
                                        // never asks for broader access, and is added only to the local-runtime prompt.
                                        val localDocumentEvidence = if (!storageAnalysisRequest && !fileSearchRequest && NexusFileSearch.hasAccess()) {
                                            withContext(Dispatchers.IO) {
                                                runCatching {
                                                    NexusEncryptedDocumentIndex.search(context, submittedPrompt)
                                                }.getOrDefault(emptyList())
                                            }
                                        } else emptyList()
                                        val localRagPrompt = NexusLocalRagPrompt.appendEvidence(
                                            localAppAwarePrompt, localDocumentEvidence
                                        )
                                        val appAwarePrompt = if (allowPersonalMemoryOnline) localAppAwarePrompt else baseAppAwarePrompt
                                        val localTextEvidenceAvailable = offlineMode && (offlineImageEvidence || offlineAudioEvidence)
                                        val task = NexusRuntimePolicy.classify(
                                            submittedPrompt,
                                            fileSearchRequest = fileSearchRequest,
                                            deepFileAnalysis = fileSearchRequest && NexusFileSearch.wantsDeepAnalysis(submittedPrompt),
                                            localTextEvidenceAvailable = localTextEvidenceAvailable
                                        )
                                        if (localTextEvidenceAvailable) {
                                            recordActivity("Using on-device OCR/transcript evidence · local text model will analyze extracted evidence only.")
                                        } else {
                                            recordActivity("Task: ${task.name.lowercase()} · selecting the best available route...")
                                        }
                                        val termuxLoopback = NexusRuntimePolicy.isLoopbackHttp(termuxUrl)
                                        if (mode == NexusMode.AUTO && key.length >= 32 && url.startsWith("https://")) {
                                            // Probe the PC/gateway before choosing it so a powered-off host
                                            // falls back to the local model or Termux instead of stale routing.
                                            val refreshed = try {
                                                onFetchModels(url, key)
                                            } catch (error: Exception) {
                                                val message = error.message.orEmpty()
                                                if (message.contains("HTTP 401") || message.contains("HTTP 403")) throw error
                                                emptyList()
                                            }
                                            val eligibleRemoteModels = NexusRuntimePolicy.filterKnownProviderFreeModels(url, refreshed)
                                            remoteModels = eligibleRemoteModels
                                            if (agentId !in eligibleRemoteModels) {
                                                agentId = NexusRuntimePolicy.selectRemoteModelId(
                                                    task, eligibleRemoteModels, "", preferGatewayAuto = true
                                                ).orEmpty()
                                            }
                                        }
                                        if (termuxKey.length >= 32) {
                                            suspend fun fetchTermuxModels(): List<String>? = try {
                                                onFetchModels(termuxUrl, termuxKey)
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                // A stale/unreachable local endpoint must not prevent Auto from
                                                // checking native inference and then the configured online fallback.
                                                null
                                            }
                                            // Verify the local server on every request; never trust a stale catalogue.
                                            var discovered = fetchTermuxModels()
                                            termuxModels = discovered.orEmpty()
                                            if ((discovered == null ||
                                                !NexusRuntimePolicy.hasCompatibleRemoteModel(discovered, task)) &&
                                                autoStartTermux &&
                                                task in setOf(NexusTask.GENERAL, NexusTask.REASONING, NexusTask.CODING)
                                            ) {
                                                val beforeTermux = NexusRuntimeProbe.read(
                                                    context, localModelPath, localReady && loadedModelPath == localModelPath
                                                )
                                                val localDecision = NexusRuntimePolicy.decide(
                                                    mode, beforeTermux,
                                                    remoteConfigured = mode != NexusMode.OFFLINE &&
                                                        NexusRuntimePolicy.selectRemoteModelId(
                                                            task, remoteModels, agentId, preferGatewayAuto = autoMode
                                                        ) != null && key.length >= 32 && url.startsWith("https://"),
                                                    localServerAvailable = false,
                                                    prompt = submittedPrompt,
                                                    fileSearchRequest = fileSearchRequest,
                                                    deepFileAnalysis = fileSearchRequest && NexusFileSearch.wantsDeepAnalysis(submittedPrompt),
                                                    localTextEvidenceAvailable = localTextEvidenceAvailable,
                                                    modelRequirements = workspaceModels
                                                )
                                                if (mode != NexusMode.ONLINE &&
                                                    (agentToolsEnabled || localDecision.route != NexusRoute.LOCAL)
                                                ) {
                                                    recordActivity("Starting your approved Termux local inference server…")
                                                    val started = runCatching {
                                                        NexusTermuxBridge.startConfiguredServer(context)
                                                    }.isSuccess
                                                    if (started) {
                                                        for (attempt in 0 until 45) {
                                                            delay(1_000)
                                                            val candidate = fetchTermuxModels()
                                                            if (candidate != null &&
                                                                NexusRuntimePolicy.hasCompatibleRemoteModel(candidate, task)
                                                            ) {
                                                                discovered = candidate
                                                                break
                                                            }
                                                        }
                                                    }
                                                    val readyModels = discovered?.takeIf {
                                                        NexusRuntimePolicy.hasCompatibleRemoteModel(it, task)
                                                    }
                                                    if (readyModels != null) {
                                                        termuxModels = readyModels
                                                    } else {
                                                        // Keep going: Auto may still use a safe native model or
                                                        // a configured online provider. Offline mode will fail closed.
                                                        termuxModels = emptyList()
                                                        recordActivity("Termux is unavailable; checking the next safe route…")
                                                    }
                                                }
                                            }
                                        } else {
                                            termuxModels = emptyList()
                                        }
                                        val selectedRemoteForTask = if (mode == NexusMode.OFFLINE) null else
                                            NexusRuntimePolicy.selectRemoteModelId(task, remoteModels, agentId, preferGatewayAuto = autoMode)
                                        val remoteConfigured = mode != NexusMode.OFFLINE && selectedRemoteForTask != null &&
                                            key.length >= 32 && url.startsWith("https://")
                                        val beforeSelection = NexusRuntimeProbe.read(context, localModelPath, localReady && loadedModelPath == localModelPath)
                                        val reclaimableBytes = if (localReady && loadedModelPath.isNotBlank()) {
                                            (NexusRuntimePolicy.estimatedLocalWorkingSet(loadedModelPath).coerceAtMost(beforeSelection.totalRamBytes) * 3L) / 4L
                                        } else 0L
                                        val shouldSelectLocal = NexusRuntimePolicy.shouldSelectLocalModel(mode)
                                        val preferredLocalPath = NexusRuntimePolicy.selectLocalModelPath(
                                            mode, task, installedModels,
                                            beforeSelection.availableRamBytes + reclaimableBytes,
                                            localModelPath,
                                            localTextEvidenceAvailable = localTextEvidenceAvailable,
                                            modelRequirements = workspaceModels
                                        )
                                        if (shouldSelectLocal && preferredLocalPath.isNotBlank() && preferredLocalPath != loadedModelPath) {
                                            if (localReady) onUnloadLocal()
                                            localReady = false
                                            loadedModelPath = ""
                                            localModelPath = preferredLocalPath
                                            onSelectModel(preferredLocalPath)
                                        }
                                        val effectiveLocalPath = if (shouldSelectLocal) preferredLocalPath else localModelPath
                                        val snapshot = NexusRuntimeProbe.read(
                                            context, effectiveLocalPath, localReady && loadedModelPath == effectiveLocalPath
                                        )
                                        val localServerAvailable = termuxLoopback &&
                                            NexusRuntimePolicy.hasCompatibleRemoteModel(termuxModels, task)
                                        val policyDecision = NexusRuntimePolicy.decide(
                                            mode = mode,
                                            snapshot = snapshot,
                                            remoteConfigured = remoteConfigured,
                                            localServerAvailable = localServerAvailable,
                                            prompt = submittedPrompt,
                                            fileSearchRequest = fileSearchRequest,
                                            deepFileAnalysis = fileSearchRequest && NexusFileSearch.wantsDeepAnalysis(submittedPrompt),
                                            localTextEvidenceAvailable = localTextEvidenceAvailable,
                                            modelRequirements = workspaceModels
                                        )
                                        // The Arm/llama.cpp bridge remains text-only. A selected LiteRT-LM
                                        // model can expose structured tools through the approval-gated NEXUS loop;
                                        // otherwise use the compatible Termux tool server or keep local chat text-only.
                                        val decision = NexusRuntimePolicy.resolveAgentToolRoute(
                                            policyDecision,
                                            toolsEnabled = agentToolsEnabled && !storageAnalysisRequest && mode != NexusMode.ONLINE,
                                            termuxAvailable = localServerAvailable,
                                            nativeToolsAvailable = NexusModelFormatPolicy.detect(effectiveLocalPath) == NexusModelFormat.LITERTLM
                                        )
                                        if (fileContextRequest && decision.route == NexusRoute.REMOTE && !allowFileContextOnline) {
                                            throw IllegalStateException(
                                                "Your file contents stayed on this phone. Switch to Offline mode or explicitly enable online file-context sharing in Settings before using a remote brain."
                                            )
                                        }
                                        val localInferenceHistory = NexusRuntimePolicy.conversationHistoryForRoute(
                                            NexusRoute.TERMUX, conversation, remoteConversation, storageAnalysisRequest
                                        )
                                        val remoteInferenceHistory = NexusRuntimePolicy.conversationHistoryForRoute(
                                            NexusRoute.REMOTE, conversation, remoteConversation, storageAnalysisRequest
                                        )
                                        val toolsForInference = agentToolsEnabled && !storageAnalysisRequest

                                        suspend fun sendTermuxWithAutoFallback(requestPrompt: String): String {
                                            try {
                                                val termuxModel = NexusRuntimePolicy.selectRemoteModelId(
                                                    task, termuxModels, "", preferGatewayAuto = false
                                                ) ?: throw IllegalStateException(
                                                    "The running Termux server has no model compatible with this task."
                                                )
                                                val response = NexusResponseSanitizer.requireVisibleResponse(
                                                    onSendRemote(
                                                        termuxUrl, termuxKey, localInferenceHistory, requestPrompt, false,
                                                        termuxModel, emptyList(), toolsForInference, allowFileContextOnline,
                                                        { draft -> requestAgentToolApproval(draft) },
                                                        { collaborationTrace = it },
                                                        { token -> receiveStreamToken(token) }
                                                    ),
                                                    "Local Termux runtime"
                                                )
                                                usedTermux = true
                                                return response
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (termuxError: Exception) {
                                                if (!NexusRuntimePolicy.mayFallbackFromTermux(
                                                        mode, snapshot.internetValidated, remoteConfigured
                                                    )
                                                ) throw termuxError
                                                if (fileContextRequest &&
                                                    !NexusFileSearch.maySendFileContextRemotely(
                                                        fileContextRequest, allowFileContextOnline
                                                    )
                                                ) {
                                                    throw IllegalStateException(
                                                        "Your file contents stayed on this phone. Enable online file-context sharing before Auto can send them to an online fallback.",
                                                        termuxError
                                                    )
                                                }
                                                val fallbackModel = NexusRuntimePolicy.selectRemoteModelId(
                                                    task, remoteModels, agentId, preferGatewayAuto = autoMode
                                                ) ?: throw IllegalStateException(
                                                    "Termux failed and no compatible online fallback model is available.",
                                                    termuxError
                                                )
                                                recordActivity("Termux failed; trying the configured online provider…")
                                                onSave(url, key)
                                                val response = NexusResponseSanitizer.requireVisibleResponse(
                                                    onSendRemote(
                                                        url, key, remoteInferenceHistory, requestPrompt, false,
                                                        fallbackModel, emptyList(), false, allowFileContextOnline,
                                                        { draft -> requestAgentToolApproval(draft) },
                                                        { collaborationTrace = it },
                                                        { token -> receiveStreamToken(token) }
                                                    ),
                                                    "Online fallback provider"
                                                )
                                                usedRemote = true
                                                return response
                                            }
                                        }

                                        suspend fun inferWithSelectedRoute(
                                            remotePrompt: String,
                                            localPrompt: String
                                        ): String {
                                            recordActivity("Route selected · ${decision.route.name.lowercase()} · ${decision.reason.take(140)}")
                                            val rawResponse = when (decision.route) {
                                            NexusRoute.LOCAL -> {
                                                recordActivity("Preparing on-device inference · checking selected model readiness…")
                                                try {
                                                    if (!localReady || loadedModelPath != effectiveLocalPath) {
                                                        recordActivity("Loading selected local model into the inference runtime…")
                                                        if (localReady) onUnloadLocal()
                                                        onLoadLocal(effectiveLocalPath)
                                                        localReady = true
                                                        loadedModelPath = effectiveLocalPath
                                                    }
                                                    recordActivity("Local model ready · generating your response…")
                                                    streamingResponse = ""
                                                    attemptedLocalInference = true
                                                    val isLiteRtLocal = NexusModelFormatPolicy.detect(effectiveLocalPath) == NexusModelFormat.LITERTLM
                                                    val localCurrentPromptBudget = if (isLiteRtLocal) {
                                                        (NexusRuntimePolicy.liteRtContextTokenBudget(snapshot.availableRamBytes) * 2)
                                                            .coerceAtMost(NexusConversationContext.LOCAL_MAX_CURRENT_PROMPT_CHARS)
                                                    } else NexusConversationContext.LOCAL_MAX_CURRENT_PROMPT_CHARS
                                                    val localHistoryBudget = if (isLiteRtLocal) 1_500 else NexusConversationContext.LOCAL_MAX_HISTORY_CHARS
                                                    onSendLocal(
                                                        NexusConversationContext.buildLocalPrompt(
                                                            localPrompt,
                                                            if (storageAnalysisRequest) emptyList() else conversation,
                                                            maxChars = localHistoryBudget,
                                                            maxCurrentPromptChars = localCurrentPromptBudget
                                                        ),
                                                        toolsForInference && isLiteRtLocal,
                                                        { draft -> requestAgentToolApproval(draft) }
                                                    ) { token -> receiveStreamToken(token) }
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (localError: Exception) {
                                                    localReady = false
                                                    loadedModelPath = ""
                                                    if (NexusRuntimePolicy.mayFallbackFromNativeLocalToTermux(mode, localServerAvailable)) {
                                                        recordActivity("Native Android inference failed · switching to the paired local Termux runtime without internet…")
                                                        sendTermuxWithAutoFallback(remotePrompt)
                                                    } else {
                                                        if (!NexusFileSearch.maySendFileContextRemotely(fileContextRequest, allowFileContextOnline)) {
                                                            throw localError
                                                        }
                                                        if (mode != NexusMode.AUTO) throw localError
                                                        if (snapshot.internetValidated && remoteConfigured) {
                                                            onSave(url, key)
                                                            usedRemote = true
                                                            val fallbackRemoteModel = NexusRuntimePolicy.selectRemoteModelId(
                                                                task, remoteModels, agentId, preferGatewayAuto = autoMode
                                                            ) ?: throw IllegalStateException("No compatible online model is available for fallback.")
                                                            onSendRemote(
                                                                url, key, remoteInferenceHistory, remotePrompt, false,
                                                                fallbackRemoteModel, emptyList(), false, allowFileContextOnline,
                                                                { draft -> requestAgentToolApproval(draft) },
                                                                { collaborationTrace = it },
                                                                { token -> receiveStreamToken(token) }
                                                            )
                                                        } else {
                                                            throw localError
                                                        }
                                                    }
                                                }
                                            }
                                            NexusRoute.TERMUX -> {
                                                if (localReady) onUnloadLocal()
                                                localReady = false
                                                loadedModelPath = ""
                                                recordActivity("Connecting to the local Termux inference server…")
                                                sendTermuxWithAutoFallback(remotePrompt)
                                            }
                                            NexusRoute.REMOTE -> {
                                                if (localReady) onUnloadLocal()
                                                localReady = false
                                                loadedModelPath = ""
                                                onSave(url, key)
                                                usedRemote = true
                                                recordActivity("Connecting to the configured AI gateway · waiting for the selected model…")
                                                val toolsForThisRequest = toolsForInference
                                                val remoteAgent = NexusRuntimePolicy.selectRemoteModelId(
                                                    task, remoteModels, agentId,
                                                    preferGatewayAuto = mode == NexusMode.AUTO && !toolsForThisRequest
                                                ) ?: throw IllegalStateException("No compatible online model is available for this task.")
                                                onSendRemote(
                                                    url, key, remoteInferenceHistory, remotePrompt,
                                                    hybrid && mode != NexusMode.AUTO, remoteAgent, emptyList(),
                                                    toolsForThisRequest, allowFileContextOnline,
                                                    { draft -> requestAgentToolApproval(draft) },
                                                    { collaborationTrace = it },
                                                    { token -> receiveStreamToken(token) }
                                                )
                                            }
                                            NexusRoute.BLOCKED -> throw IllegalStateException(decision.reason)
                                            }
                                            return NexusResponseSanitizer.requireVisibleResponse(rawResponse, "${decision.route.name.lowercase()} runtime")
                                        }

                                        val result = if (storageAnalysisRequest) {
                                            val reader = withContext(Dispatchers.IO) {
                                                NexusEncryptedDocumentIndex.openReader(context)
                                            }
                                            val pendingChunks = mutableListOf<NexusAnalysisChunk>()
                                            var stageNumber = 0
                                            var directStageReport: String? = null

                                            suspend fun analyzeStreamingStage(chunks: List<NexusAnalysisChunk>) {
                                                stageNumber++
                                                recordActivity("Analyzing complete collection · evidence stage $stageNumber · ${chunks.size} chunks")
                                                streamingResponse = ""
                                                val stagePrompt = NexusAnalysisPlan.buildStreamingStagePrompt(
                                                    submittedPrompt, stageNumber, chunks, lastAnalysisCoverage
                                                )
                                                // File evidence is untrusted and isolated from unrelated app context,
                                                // memories and tool execution. Each model call receives at most 8 chunks.
                                                val stageResult = inferWithSelectedRoute(stagePrompt, stagePrompt)
                                                require(stageResult.isNotBlank()) {
                                                    "Analysis stage $stageNumber returned no report. The collection result is incomplete."
                                                }
                                                if (stageNumber == 1) directStageReport = stageResult else directStageReport = null
                                                storageAnalysisStageReports += buildString {
                                                    appendLine(NexusAnalysisPlan.streamingStageCoverageSummary(stageNumber, chunks))
                                                    append(stageResult.take(1_500))
                                                }

                                                // Keep only a small rolling set of reports in memory. Large collections
                                                // are reduced hierarchically while preserving source references.
                                                if (storageAnalysisStageReports.size > 8) {
                                                    val batches = NexusAnalysisPlan.buildSynthesisBatches(
                                                        storageAnalysisStageReports, reportsPerBatch = 4
                                                    )
                                                    val reducedReports = mutableListOf<String>()
                                                    batches.forEachIndexed { batchIndex, batch ->
                                                        recordActivity("Reconciling evidence · synthesis round $storageAnalysisSynthesisRound · batch ${batchIndex + 1} of ${batches.size}")
                                                        streamingResponse = ""
                                                        val promptForBatch = NexusAnalysisPlan.buildIntermediateSynthesisPrompt(
                                                            submittedPrompt, storageAnalysisSynthesisRound,
                                                            batchIndex + 1, batches.size, batch, lastAnalysisCoverage
                                                        )
                                                        val summary = inferWithSelectedRoute(promptForBatch, promptForBatch)
                                                        require(summary.isNotBlank()) {
                                                            "Hierarchical synthesis round $storageAnalysisSynthesisRound failed at batch ${batchIndex + 1}."
                                                        }
                                                        reducedReports += summary.take(1_500)
                                                    }
                                                    storageAnalysisStageReports.clear()
                                                    storageAnalysisStageReports.addAll(reducedReports)
                                                    storageAnalysisReportsHierarchical = true
                                                    storageAnalysisSynthesisRound++
                                                }
                                            }

                                            while (true) {
                                                val documents = withContext(Dispatchers.IO) { reader.nextPage(8) }
                                                if (documents.isEmpty()) break
                                                documents.forEach { document ->
                                                    val source = NexusAnalysisSource(document.name, document.path, document.text)
                                                    NexusAnalysisPlan.chunkEvidence(listOf(source), maxChars = 700).forEach { chunk ->
                                                        pendingChunks += chunk
                                                        if (pendingChunks.size == 4) {
                                                            analyzeStreamingStage(pendingChunks.toList())
                                                            pendingChunks.clear()
                                                        }
                                                    }
                                                }
                                            }
                                            if (pendingChunks.isNotEmpty()) analyzeStreamingStage(pendingChunks.toList())
                                            check(stageNumber > 0) {
                                                storageAnalysisEmptyEvidenceMessage
                                                    ?: "No readable text was extracted from the indexed files."
                                            }

                                            if (stageNumber == 1 && directStageReport != null) {
                                                directStageReport!!
                                            } else {
                                                while (storageAnalysisStageReports.size > 4) {
                                                    val batches = NexusAnalysisPlan.buildSynthesisBatches(
                                                        storageAnalysisStageReports, reportsPerBatch = 4
                                                    )
                                                    val reducedReports = mutableListOf<String>()
                                                    batches.forEachIndexed { batchIndex, batch ->
                                                        recordActivity("Final cross-document reconciliation · round $storageAnalysisSynthesisRound · batch ${batchIndex + 1} of ${batches.size}")
                                                        streamingResponse = ""
                                                        val promptForBatch = NexusAnalysisPlan.buildIntermediateSynthesisPrompt(
                                                            submittedPrompt, storageAnalysisSynthesisRound,
                                                            batchIndex + 1, batches.size, batch, lastAnalysisCoverage
                                                        )
                                                        val summary = inferWithSelectedRoute(promptForBatch, promptForBatch)
                                                        require(summary.isNotBlank()) {
                                                            "Final hierarchical synthesis round $storageAnalysisSynthesisRound failed at batch ${batchIndex + 1}."
                                                        }
                                                        reducedReports += summary.take(1_500)
                                                    }
                                                    storageAnalysisStageReports.clear()
                                                    storageAnalysisStageReports.addAll(reducedReports)
                                                    storageAnalysisReportsHierarchical = true
                                                    storageAnalysisSynthesisRound++
                                                }
                                                recordActivity("Synthesizing $stageNumber completed document-analysis stages…")
                                                streamingResponse = ""
                                                val synthesisPrompt = NexusAnalysisPlan.buildSynthesisPrompt(
                                                    submittedPrompt, stageNumber, storageAnalysisStageReports,
                                                    lastAnalysisCoverage,
                                                    completedStages = stageNumber,
                                                    reportsAreHierarchicalSummaries = storageAnalysisReportsHierarchical
                                                )
                                                inferWithSelectedRoute(synthesisPrompt, synthesisPrompt)
                                            }
                                        } else {
                                            inferWithSelectedRoute(appAwarePrompt, localRagPrompt)
                                        }
                                        if (fileSearchRequest) {
                                            localFileSearchResults = (localFileSearchResults + (result to searchedFileHits))
                                                .entries.toList().takeLast(5).associate { it.key to it.value }
                                        }
                                        val displayPrompt = submittedPrompt +
                                            submittedAttachments.takeIf { it.isNotEmpty() }?.joinToString(prefix = "\n\n[Attached: ", postfix = "]") { it.name }.orEmpty()
                                        val updatedConversation = conversation + (displayPrompt to result)
                                        val updatedRemoteConversation = if (usedRemote) remoteConversation + (submittedPrompt to result) else remoteConversation
                                        conversation = updatedConversation
                                        remoteConversation = updatedRemoteConversation
                                        runCatching { persistConversation(updatedConversation, updatedRemoteConversation) }
                                            .onFailure { historyNotice = "Reply completed, but local history could not be saved: ${it.message}" }
                                        streamingResponse = ""
                                        prompt = ""
                                        attachments = emptyList()
                                        val completedVia = when {
                                            usedRemote -> "online self-hosted inference"
                                            usedTermux -> "local Termux inference"
                                            else -> "native on-device inference"
                                        }
                                        recordActivity("Completed · $completedVia")
                                        answer = "Completed via $completedVia. ${decision.reason}"
                                    } catch (cancelled: CancellationException) {
                                        streamingResponse = ""
                                        recordActivity("Stopped by user")
                                        answer = "Generation stopped by user."
                                        throw cancelled
                                    } catch (error: Exception) {
                                        streamingResponse = ""
                                        if (attemptedLocalInference) {
                                            localReady = false
                                            loadedModelPath = ""
                                        }
                                        recordActivity("Failed · ${error.message ?: "unknown error"}")
                                        answer = "Request failed: ${error.message}"
                                    } finally {
                                        activeGenerationJob = null
                                        busy = false
                                    }
                                }
                            }
                        ) { Icon(Icons.Default.Send, contentDescription = "Send message") }
                    }
                }
            }
        }
    ) { inset ->
        Column(
            Modifier.fillMaxSize().padding(inset).padding(horizontal = 16.dp).verticalScroll(chatScrollState),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (settingsExpanded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("SETTINGS & MODEL LIBRARY", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { settingsExpanded = false; drawerDestination = "Chat" }) {
                        Text("Back to chat")
                    }
                }
                Text("DEVICE CONTROL", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (deviceControlEnabled) "Accessibility service is enabled in Android Settings."
                    else "Optional Android permission. It enables a small set of chat actions only after you review and approve each action.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = { deviceControlEnabled = NexusAccessibilityService.isEnabled(context) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Refresh device-control status") }
                OutlinedButton(
                    onClick = { showDeviceControlDisclosure = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (deviceControlEnabled) "Review device-control permission" else "Set up device control") }
                OutlinedButton(
                    onClick = {
                        val service = NexusAccessibilityService.current()
                        if (service == null) {
                            answer = "Enable WASTI NEXUS Device Control in Android Accessibility settings first."
                        } else if (attachments.size >= 4 || attachments.count { it.imageDataUrl != null } >= 2) {
                            answer = "Attachment limit reached. Remove an attachment before capturing the screen."
                        } else {
                            answer = "Capturing the current screen…"
                            service.captureScreenshot { bitmap ->
                                if (bitmap == null) {
                                    answer = "Screenshot unavailable. Android may block capture on secure or protected screens."
                                } else {
                                    try {
                                        runCatching {
                                            val output = java.io.ByteArrayOutputStream()
                                            require(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, output)) {
                                                "Could not encode the screenshot."
                                            }
                                            val encoded = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                                            attachments = attachments + NexusAttachment(
                                                name = "screen-${System.currentTimeMillis()}.jpg",
                                                mimeType = "image/jpeg",
                                                imageDataUrl = "data:image/jpeg;base64,$encoded"
                                            )
                                            answer = "Screenshot attached locally. Review it; it is not sent until you press Send."
                                        }.onFailure { answer = "Screenshot processing failed: ${it.message}" }
                                    } finally {
                                        bitmap.recycle()
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Capture current screen for this chat") }
                if (showDeviceControlDisclosure) {
                    AlertDialog(
                        onDismissRequest = { showDeviceControlDisclosure = false },
                        title = { Text("WASTI NEXUS device-control access") },
                        text = {
                            SelectionContainer {
                                Text(
                                    "If you enable this optional Android Accessibility Service, WASTI NEXUS can read interface labels and controls exposed by the active app and perform exact visible-label clicks, scrolling and navigation. It does not enter text or credentials. Password fields are redacted. Android may restrict sensitive screens and some apps may not expose their controls. The service does not continuously record the screen or send screen content to a server by itself. Chat commands support only a narrow approved set: exact visible-label clicks, scrolling, Back, Home, opening notifications, and local screen-text reading. Every action requires a separate confirmation. Sending, deleting, payments, installation, permission changes, and credential entry are not supported. You can disable the service at any time in Android Accessibility settings."
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showDeviceControlDisclosure = false
                                context.getSharedPreferences("nexus-accessibility", android.content.Context.MODE_PRIVATE)
                                    .edit().putBoolean("disclosure_accepted", true).apply()
                                runCatching {
                                    context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                }.onFailure {
                                    answer = "Could not open Android Accessibility settings: ${it.message}"
                                }
                            }) { Text("I understand · Open settings") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showDeviceControlDisclosure = false }) { Text("Cancel") }
                        }
                    )
                }
                Text("ANDROID ACCESS & INTEGRATIONS", style = MaterialTheme.typography.titleMedium)
                Text(
                    "NEXUS opens Android's own consent screens and apps when a task needs them. Grant access only for a feature you choose. Android does not offer a safe or supported grant-everything switch.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.openAppDetails(context)) "Opened NEXUS app permissions. Enable only the access you need."
                    else "Android app settings are unavailable on this device."
                }, modifier = Modifier.fillMaxWidth()) { Text("App permissions & notifications") }
                OutlinedButton(onClick = { showPermissionDashboard = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Permission dashboard · current Android status")
                }
                OutlinedButton(onClick = {
                    context.startActivity(Intent(context, NexusPersonalMemoryActivity::class.java))
                }, modifier = Modifier.fillMaxWidth()) { Text("Manage personal memory") }
                OutlinedButton(onClick = {
                    actionAuditRecords = runCatching { NexusActionAuditStore.read(context) }
                        .getOrElse { historyNotice = "Security audit could not be read."; emptyList() }
                    showActionAudit = true
                }, modifier = Modifier.fillMaxWidth()) { Text("Security action audit · encrypted on this phone") }
                OutlinedButton(onClick = {
                    answer = "Downloading and verifying the official Arabic and Urdu OCR models…"
                    scope.launch { answer = NexusArabicUrduOcr.downloadModels(context) }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("Download Arabic/Urdu offline OCR models · 2.8 MB")
                }
                Text(
                    "One-time, explicit download. Only OCR model files are downloaded; your documents and images stay on this phone. After verification, Arabic/Urdu OCR runs offline.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = {
                    if (!NexusSystemAccess.hasAllFilesAccess()) {
                        answer = "Enable All files access first. Android will open its system permission screen."
                        NexusSystemAccess.openAllFilesAccess(context)
                    } else {
                        runCatching { NexusStorageIndexWork.enqueue(context) }
                            .onSuccess { answer = "Background indexing queued. NEXUS processes small resumable pages and shows an ongoing notification. Android may wait until battery and storage are not low." }
                            .onFailure { answer = "Could not queue background indexing: ${it.message.orEmpty()}" }
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("Start resumable background storage indexing")
                }
                OutlinedButton(onClick = {
                    NexusStorageIndexWork.cancel(context)
                    answer = "Cancellation requested. The current file operation will finish, the encrypted index checkpoint will be saved, and no next page will be queued."
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel background storage indexing")
                }
                Text(
                    "This local-only index does not upload document contents. WorkManager waits for battery and storage to be healthy, and Android may defer background jobs under system quotas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.hasAllFilesAccess()) {
                        "All files access is enabled. NEXUS can search shared storage and keep GGUF models in Documents/WASTI-NEXUS-Models, outside app-private storage so Termux and File Manager can use them."
                    } else if (NexusSystemAccess.openAllFilesAccess(context)) {
                        "Review Android's All files access screen and explicitly allow WASTI NEXUS. Android/data and other apps' private storage remain protected."
                    } else {
                        "Android All files access settings are unavailable on this device."
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (NexusSystemAccess.hasAllFilesAccess()) "Persistent shared storage, file search & analysis · enabled" else "Enable shared storage for model files, search & analysis")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = allowFileContextOnline,
                        onCheckedChange = {
                            allowFileContextOnline = it
                            context.getSharedPreferences("nexus-accessibility", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("allow_file_context_online", it).apply()
                        }
                    )
                    Column(Modifier.weight(1f)) {
                        Text("Allow selected file excerpts to online AI models", style = MaterialTheme.typography.bodyMedium)
                        Text("Off by default. When off, file-search requests must use an on-device model.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = agentToolsEnabled,
                        onCheckedChange = {
                            agentToolsEnabled = it
                            context.getSharedPreferences("nexus-agent-tools", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("enabled", it).apply()
                        }
                    )
                    Column(Modifier.weight(1f)) {
                        Text("Enable AI-requested phone tools", style = MaterialTheme.typography.bodyMedium)
                        Text("Optional, off by default. With a compatible .litertlm model, NEXUS can request local tools through its approval-gated executor. GGUF uses a compatible local Termux tool server; online mode can use a selected remote brain. Every proposed phone action needs your approval. Local tool results stay in the local conversation; remote tool results are shared with the selected remote runtime.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = mcpEnabled, onCheckedChange = { mcpEnabled = it })
                        Column(Modifier.weight(1f)) {
                            Text("Enable external MCP tools", style = MaterialTheme.typography.bodyMedium)
                            Text("Optional and off by default. The selected remote or Termux agent can discover tools from this one server. Every external call requires your approval. Server output is untrusted.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    OutlinedTextField(value = mcpEndpoint, onValueChange = { mcpEndpoint = it.take(2048) }, label = { Text("MCP Streamable HTTP endpoint") }, placeholder = { Text("https://your-server.example/mcp") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = mcpToken, onValueChange = { mcpToken = it.take(4096) }, label = { Text("MCP bearer token (optional)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = {
                        val endpoint = mcpEndpoint.trim()
                        val loopback = runCatching { NexusRuntimePolicy.isLoopbackHttp(endpoint) }.getOrDefault(false)
                        if (mcpEnabled && endpoint.isBlank()) answer = "Enter an MCP endpoint before enabling MCP tools."
                        else if (endpoint.isNotBlank() && !(endpoint.startsWith("https://") || loopback)) answer = "MCP requires HTTPS; plain HTTP is allowed only for loopback development servers."
                        else {
                            onSaveMcpConfig(endpoint, mcpToken, mcpEnabled)
                            answer = if (mcpEnabled) "MCP settings saved. NEXUS will initialize the server and discover its tools when you send a request with AI-requested phone tools enabled." else "MCP disabled. The endpoint remains saved, but no connection will be opened."
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Save MCP settings") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = allowPersonalMemoryOnline,
                        onCheckedChange = {
                            allowPersonalMemoryOnline = it
                            context.getSharedPreferences("nexus-personal-memory", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("allow_online_memory", it).apply()
                        }
                    )
                    Column(Modifier.weight(1f)) {
                        Text("Allow relevant personal memory to online AI", style = MaterialTheme.typography.bodyMedium)
                        Text("Off by default. Only notes you explicitly save are retrieved; relevant notes are shared with an online model only while this is enabled.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.openOverlayAccess(context)) "Opened Display over other apps settings. Allow only if you later enable a floating assistant."
                    else "Overlay settings are unavailable."
                }, modifier = Modifier.fillMaxWidth()) { Text("Display over other apps · optional") }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.openNotificationListenerSettings(context)) "Opened notification access settings. If you enable WASTI NEXUS, you can explicitly ask to read active notifications locally; the app does not collect or forward them in the background."
                    else "Notification access settings are unavailable."
                }, modifier = Modifier.fillMaxWidth()) { Text("Notification access settings") }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.openUsageAccessSettings(context)) "Opened usage access settings. NEXUS does not currently collect app-usage history."
                    else "Usage access settings are unavailable."
                }, modifier = Modifier.fillMaxWidth()) { Text("Usage access settings") }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.openBatterySettings(context)) "Opened battery optimization settings. Exempt NEXUS only if background tasks need it."
                    else "Battery settings are unavailable."
                }, modifier = Modifier.fillMaxWidth()) { Text("Background & battery settings") }
                OutlinedButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(context, NexusReminderActivity::class.java))
                        answer = "Opened your on-device reminder manager."
                    }.onFailure { answer = "Could not open reminders: ${it.message}" }
                }, modifier = Modifier.fillMaxWidth()) { Text("My reminders · on this phone") }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.createAlarm(context)) "Opened Android Clock to create an alarm. Review and save it there."
                    else "No compatible Clock app was found."
                }, modifier = Modifier.fillMaxWidth()) { Text("Create an alarm in Clock") }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.createCalendarEvent(context)) "Opened the Calendar event form. Review details and save it there."
                    else "No compatible Calendar app was found."
                }, modifier = Modifier.fillMaxWidth()) { Text("Create a Calendar event") }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.openContacts(context)) "Opened Contacts. Choose and share a contact yourself when ready."
                    else "No compatible Contacts app was found."
                }, modifier = Modifier.fillMaxWidth()) { Text("Open Contacts") }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.openWifiSettings(context)) "Opened Android Wi-Fi settings. Confirm network changes in system settings."
                    else "Wi-Fi settings are unavailable."
                }, modifier = Modifier.fillMaxWidth()) { Text("Wi-Fi settings") }
                OutlinedButton(onClick = {
                    answer = if (NexusSystemAccess.openLocationSettings(context)) "Opened Android Location settings. App location permission can be managed under App permissions."
                    else "Location settings are unavailable."
                }, modifier = Modifier.fillMaxWidth()) { Text("Location settings") }
                Text(
                    "GGUF model files are kept in Documents/WASTI-NEXUS-Models so File Manager and Termux can use the same files; this shared folder is not deleted when WASTI NEXUS is uninstalled. Enable All files access to use this location. SMS inbox and call-log history are not accessed; Android restricts these permissions and NEXUS uses system app handoffs instead. Device-owner privileges and background location are not requested. Shared-storage search excludes Android/data, Android/obb and other apps' private sandboxes. PDF and modern Office/OpenDocument files are extracted locally within size/page limits; scanned PDF pages use bounded OCR. Images receive local OCR and coarse labels, not full semantic captioning. Video attachments can be sampled locally (up to 12 timestamped keyframes with OCR and coarse labels); audio transcription is not implemented. Remote file-context sharing is off until you enable it above.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("One intelligence. Many brains.", style = MaterialTheme.typography.headlineSmall)
                Text("MODEL GOVERNANCE", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${initialRegistryModels.size} model families and tools are catalogued with their licence, capability, hosting and hardware status. Catalogue entries are not automatically installable.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = { registryDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Browse extended model and licence registry") }
                OutlinedButton(
                    onClick = { noticesDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Open Source Licences & Upstream Notices") }
                OutlinedButton(
                    onClick = { licenseTextsDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Read full Apache 2.0 & MIT licence texts") }
                if (licenseTextsDialog) {
                    AlertDialog(
                        onDismissRequest = { licenseTextsDialog = false },
                        title = { Text("Apache 2.0 & MIT Licence Texts") },
                        text = {
                            Column(
                                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState())
                            ) {
                                SelectionContainer { Text(initialLicenseTexts, style = MaterialTheme.typography.bodySmall) }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { licenseTextsDialog = false }) { Text("Close") }
                        }
                    )
                }
                if (noticesDialog) {
                    AlertDialog(
                        onDismissRequest = { noticesDialog = false },
                        title = { Text("Open Source Licences & Notices") },
                        text = {
                            Column(
                                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState())
                            ) {
                                SelectionContainer { Text(initialModelNotices, style = MaterialTheme.typography.bodySmall) }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { noticesDialog = false }) { Text("Close") }
                        }
                    )
                }
                if (registryDialog) {
                    AlertDialog(
                        onDismissRequest = { registryDialog = false },
                        title = { Text("WASTI NEXUS · Model Governance") },
                        text = {
                            Column(
                                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                initialRegistryModels.forEach { item ->
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(item.name, style = MaterialTheme.typography.titleSmall)
                                        Text("${item.creator} · ${item.license}", style = MaterialTheme.typography.bodySmall)
                                        Text("${item.placement.replace('_', ' ')} · ${item.licenseStatus} · ${item.status}", style = MaterialTheme.typography.labelSmall)
                                        Text(item.notes, style = MaterialTheme.typography.bodySmall)
                                        Text(item.commercialUse, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            "Open upstream source",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.clickable {
                                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.sourceUrl))) }
                                            }
                                        )
                                    }
                                    HorizontalDivider()
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { registryDialog = false }) { Text("Close") }
                        }
                    )
                }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = autoMode,
                    onClick = { autoMode = true; offlineMode = false },
                    label = { Text("Auto") }
                )
                FilterChip(
                    selected = !autoMode && !offlineMode,
                    onClick = { autoMode = false; offlineMode = false },
                    label = { Text("Online") }
                )
                FilterChip(
                    selected = offlineMode,
                    onClick = { autoMode = false; offlineMode = true },
                    label = { Text("Offline") }
                )
            }

            if (offlineMode || autoMode) {
                Text("LOCAL MODEL", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        try {
                            installedModels = onListModels()
                            freeStorageBytes = runCatching { onFreeStorage() }.getOrDefault(0L)
                            if (localModelPath !in installedModels) {
                                localModelPath = installedModels.firstOrNull().orEmpty()
                                onSelectModel(localModelPath)
                                autoLoadAttemptedPath = ""
                            }
                            answer = if (installedModels.isEmpty()) {
                                "No shared GGUF files found. Enable All files access in Settings, then check Documents/WASTI-NEXUS-Models or Downloads."
                            } else {
                                "Found ${installedModels.size} GGUF model file(s) in shared phone storage."
                            }
                        } catch (error: Exception) {
                            answer = "Could not refresh shared model files: ${error.message}"
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Refresh shared model files") }
                Text(
                    "Select any installed model directly from its card in the model library below. " +
                        "The selected model loads into the local inference engine; only one model is loaded at a time.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Installed: ${installedModels.size} model(s) · Free storage: ${"%.1f".format(freeStorageBytes / (1024.0 * 1024.0 * 1024.0))} GB",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Start Termux automatically when needed", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Optional. NEXUS can start only its fixed local llama.cpp server command after you grant Termux command permission.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = autoStartTermux,
                        onCheckedChange = { enabled ->
                            autoStartTermux = enabled
                            context.getSharedPreferences("nexus-config", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("auto_start_termux", enabled).apply()
                        },
                        enabled = !busy && termuxKey.length >= 32 && NexusTermuxBridge.isInstalled(context)
                    )
                }
                if (autoStartTermux) {
                    Text(
                        "Requires the Termux app, the NEXUS companion script and Android's 'Run commands in Termux environment' permission. Termux must also have allow-external-apps enabled. This is a powerful optional permission; leave this off if you do not want NEXUS to start Termux commands.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "The catalogue contains 12 pinned GGUF entries with checksums and licence metadata. Auto selection respects each model's minimum-RAM tier and favours the smallest compatible model; having enough storage does not mean every model should be loaded or run together. Approved public-source downloads and offline inference do not need an AI API key.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("OPTIONAL GOOGLE DRIVE ARCHIVE / BACKUP", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(
                    enabled = !busy,
                    onClick = { driveWorkspacePicker.launch(null) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (driveWorkspaceUri.isBlank()) "Connect Google Drive folder" else "Change Google Drive folder") }
                if (driveWorkspaceUri.isNotBlank()) {
                    Text("Connected folder: ${driveWorkspaceName.ifBlank { "Google Drive workspace" }}", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(
                        enabled = !busy && workspaceModels.size == 12 && workspaceModels.all { it.downloadable },
                        onClick = { confirmArchiveAll = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Archive all 12 models to Drive · 9.59 GB") }
                    Text("Copies the pinned public GGUF files into your private Drive folder. Wi-Fi is recommended. Requires Drive write permission; no AI API key is needed.", style = MaterialTheme.typography.bodySmall)
                    if (archivingModels) {
                        LinearProgressIndicator(progress = { archiveProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        Text("Archiving all models: ${(archiveProgress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    }

                } else {
                    Text("Choose the WASTI-NEXUS-MODEL-WORKSPACE folder from Google Drive. NEXUS receives access only to the folder you select.", style = MaterialTheme.typography.bodySmall)
                }
                Text("LOCAL MODEL LIBRARY", style = MaterialTheme.typography.titleMedium)
                Text("Each model's install, verification and live device status stays on its own action card.", style = MaterialTheme.typography.bodySmall)
                    workspaceModels.forEach { model ->
                        val onDevicePath = installedModels.firstOrNull { path ->
                            val name = File(path).name
                            name.equals(model.fileName, ignoreCase = true) || name.endsWith("-${model.fileName}", ignoreCase = true)
                        }
                        val partialOnDevice = runCatching {
                            NexusModelStorage.partialFile(context, model.id, model.fileName).exists()
                        }.getOrDefault(false)
                        val deviceStatus = when {
                            onDevicePath != null && localReady && loadedModelPath == onDevicePath -> "READY · loaded in inference engine"
                            onDevicePath != null -> "INSTALLED · file present, not currently loaded"
                            partialOnDevice -> "INCOMPLETE · partial transfer; resume/reinstall required"
                            else -> "NOT FOUND in shared model storage"
                        }
                        val isSelectedModel = onDevicePath != null && onDevicePath == localModelPath
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable(
                                enabled = onDevicePath != null && !busy
                            ) {
                                onDevicePath?.let { selectAndLoadModel(it) }
                            }
                        ) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(model.displayName, style = MaterialTheme.typography.titleSmall)
                                Text("${model.family} · ${model.quantization} · ${model.license}", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "ON THIS DEVICE: $deviceStatus" + if (isSelectedModel) " · SELECTED" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (onDevicePath != null && localReady && loadedModelPath == onDevicePath)
                                        MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text("File: ${model.fileName}", style = MaterialTheme.typography.bodySmall)
                                if (onDevicePath != null) {
                                    Text(
                                        if (isSelectedModel && localReady && loadedModelPath == onDevicePath)
                                            "READY · tap card to keep this model selected"
                                        else "TAP THIS CARD TO SELECT & LOAD",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                if (model.downloadable) {
                                    Text("Pinned source · ${model.sizeBytes?.div(1_000_000)} MB · catalogue RAM estimate ~${model.minimumAvailableRamGb} GB · live free-RAM preflight before loading · device runtime test pending", style = MaterialTheme.typography.bodySmall)
                                    Button(
                                        enabled = !busy,
                                        onClick = {
                                            downloadingModel = true
                                            downloadProgress = 0f
                                            busy = true
                                            scope.launch {
                                                try {
                                                    val downloadedPath = onDownloadModel(model) { received, total ->
                                                        downloadProgress = if (total > 0L) received.toFloat() / total.toFloat() else 0f
                                                    }
                                                    installedModels = onListModels()
                                                    localModelPath = downloadedPath
                                                    onSelectModel(downloadedPath)
                                                    try {
                                                        onLoadLocal(downloadedPath)
                                                        localReady = true
                                                        loadedModelPath = downloadedPath
                                                        offlineMode = true
                                                        autoMode = false
                                                        answer = "${model.displayName} downloaded directly to this phone, SHA-256 verified, installed and loaded. Offline chat is ready."
                                                    } catch (loadError: Exception) {
                                                        localReady = false
                                                        loadedModelPath = ""
                                                        answer = "${model.displayName} was downloaded and verified on this phone, but could not be loaded with current RAM/thermal headroom: ${loadError.message}"
                                                    }
                                                    freeStorageBytes = onFreeStorage()
                                                } catch (error: Exception) {
                                                    localReady = false
                                                    answer = "Model download failed: ${error.message}"
                                                } finally {
                                                    downloadingModel = false
                                                    busy = false
                                                }
                                            }
                                        }
                                    ) { Text(if (partialOnDevice) "Resume download to phone" else "Download to phone") }
                                    if (driveWorkspaceUri.isNotBlank()) {
                                        OutlinedButton(
                                            enabled = !busy,
                                            onClick = {
                                                downloadingModel = true
                                                downloadProgress = 0f
                                                busy = true
                                                scope.launch {
                                                    try {
                                                        val installedPath = onInstallDriveModel(Uri.parse(driveWorkspaceUri), model) { received, total ->
                                                            downloadProgress = if (total > 0L) received.toFloat() / total.toFloat() else 0f
                                                        }
                                                        installedModels = onListModels()
                                                        localModelPath = installedPath
                                                        onSelectModel(installedPath)
                                                        answer = "${model.displayName} copied from your Drive archive and SHA-256 verified."
                                                    } catch (error: Exception) {
                                                        answer = "Drive installation failed: ${error.message}"
                                                    } finally {
                                                        downloadingModel = false
                                                        busy = false
                                                    }
                                                }
                                            }
                                        ) { Text("Install from Drive archive") }
                                    }
                                    if (downloadingModel && downloadProgress > 0f) {
                                        LinearProgressIndicator(progress = { downloadProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                        Text("Transfer and verification: ${(downloadProgress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                                    }
                                } else {
                                    Text("Not yet downloadable · ${model.note}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                if (confirmArchiveAll) {
                    AlertDialog(
                        onDismissRequest = { if (!busy) confirmArchiveAll = false },
                        title = { Text("Archive all twelve models?") },
                        text = {
                            SelectionContainer {
                                Text("This transfers 9.59 GB of public model files into the selected private Google Drive folder. Use Wi-Fi and keep the app open. Files are checked against pinned sizes and SHA-256 values. If Drive write access is unavailable, the app will explain the manual upload fallback.")
                            }
                        },
                        confirmButton = {
                            Button(
                                enabled = !busy,
                                onClick = {
                                    confirmArchiveAll = false
                                    busy = true
                                    archivingModels = true
                                    archiveProgress = 0f
                                    scope.launch {
                                        try {
                                            val count = onArchiveAllModelsToDrive(
                                                Uri.parse(driveWorkspaceUri),
                                                workspaceModels
                                            ) { completed, total ->
                                                archiveProgress = if (total > 0L) completed.toFloat() / total.toFloat() else 0f
                                            }
                                            answer = "Archived $count model files to your private Google Drive folder. Each source file passed its pinned size and SHA-256 checks. Select Download from Drive on any model to install it locally."
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            answer = "Google Drive model archive failed: ${error.message}"
                                        } finally {
                                            archivingModels = false
                                            busy = false
                                        }
                                    }
                                }
                            ) { Text("Start archive") }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !busy,
                                onClick = { confirmArchiveAll = false }
                            ) { Text("Cancel") }
                        }
                    )
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { modelPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Import GGUF or LiteRT-LM model") }
                if (modelLoadError.isNotBlank()) {
                    Text("MODEL LOAD ERROR: $modelLoadError", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled = !busy, onClick = {
                        autoLoadAttemptedPath = ""
                        modelLoadError = ""
                        scope.launch {
                            busy = true
                            try {
                                onLoadLocal(localModelPath)
                                localReady = true
                                loadedModelPath = localModelPath
                                answer = "Model loaded successfully."
                            } catch (error: Exception) {
                                localReady = false
                                loadedModelPath = ""
                                modelLoadError = error.message ?: error.javaClass.simpleName
                                answer = "Model load failed: $modelLoadError"
                            } finally { busy = false }
                        }
                    }) { Text("Retry model load") }
                } else {
                    Text(if (localReady && loadedModelPath == localModelPath) "Selected model is loaded and ready." else "Model loading is manual to keep startup stable and protect phone memory. Tap an installed model card when you are ready to load it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (localModelPath.isNotBlank() && NexusModelStorage.isManagedModel(context, localModelPath)) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = { confirmDeleteModel = true }
                    ) { Text("Remove managed model copy") }
                }
                if (confirmDeleteModel) {
                    AlertDialog(
                        onDismissRequest = { confirmDeleteModel = false },
                        title = { Text("Remove downloaded model?") },
                        text = { SelectionContainer { Text("This removes the managed copy from Documents/WASTI-NEXUS-Models. Files in Downloads and your Google Drive archive are not affected.") } },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmDeleteModel = false
                                busy = true
                                scope.launch {
                                    try {
                                        if (localReady) onUnloadLocal()
                                        localReady = false
                                        loadedModelPath = ""
                                        onDeleteModel(localModelPath)
                                        installedModels = onListModels()
                                        localModelPath = installedModels.firstOrNull().orEmpty()
                                        onSelectModel(localModelPath)
                                        freeStorageBytes = onFreeStorage()
                                        answer = "Model removed from this device."
                                    } catch (error: Exception) {
                                        answer = "Could not remove model: ${error.message}"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }) { Text("Delete") }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmDeleteModel = false }) { Text("Cancel") }
                        }
                    )
                }
                if (localReady) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    onUnloadLocal()
                                    localReady = false
                                    loadedModelPath = ""
                                    answer = "Local model unloaded and native memory released."
                                } catch (error: Exception) {
                                    answer = "Could not unload local model: ${error.message}"
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    ) { Text("Unload model") }
                }
                Text("TERMUX LOCAL SERVER", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Private loopback endpoint: $termuxUrl. This server runs on the phone and shares the phone's RAM, CPU and battery.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = termuxKey,
                    onValueChange = { termuxKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Termux pairing token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy && termuxKey.length >= 32,
                        onClick = {
                            onSaveTermuxKey(termuxKey)
                            answer = "Termux pairing token saved encrypted with Android Keystore."
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Save Termux token") }
                    OutlinedButton(
                        enabled = !busy && termuxKey.length >= 32,
                        onClick = {
                            busy = true
                            scope.launch {
                                answer = try {
                                    onSaveTermuxKey(termuxKey)
                                    val models = onFetchModels(termuxUrl, termuxKey)
                                    termuxModels = models
                                    "Connected to Termux. Found ${models.size} local model(s)."
                                } catch (error: Exception) {
                                    "Termux is not ready: ${error.message}"
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Refresh Termux") }
                }
                Text(
                    when {
                        !NexusTermuxBridge.isInstalled(context) -> "Termux is not installed."
                        !NexusTermuxBridge.canRunCommands(context) -> "Termux is installed; RUN_COMMAND permission is not granted yet."
                        else -> "Termux is installed and RUN_COMMAND permission is granted."
                    } + " Detected models: ${termuxModels.size}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Start Termux automatically when needed", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Optional. NEXUS starts only its fixed local llama.cpp server command after you grant Termux command permission.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = autoStartTermux,
                        onCheckedChange = { enabled ->
                            autoStartTermux = enabled
                            context.getSharedPreferences("nexus-config", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("auto_start_termux", enabled).apply()
                        },
                        enabled = !busy && termuxKey.length >= 32 && NexusTermuxBridge.isInstalled(context)
                    )
                }
                if (autoStartTermux) {
                    Text(
                        "Termux must have allow-external-apps enabled. Android's RUN_COMMAND permission is powerful; leave auto-start off if you do not trust this app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                                Text(
                    "GGUF models use the native Android runtime; .litertlm models use LiteRT-LM. Hardware acceleration is best-effort and depends on the exact model, Android build and device support.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("LITERT-LM BACKEND", style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = { liteRtBackendMenuExpanded = true }
                    ) { Text(liteRtBackendPreference.label) }
                    DropdownMenu(
                        expanded = liteRtBackendMenuExpanded,
                        onDismissRequest = { liteRtBackendMenuExpanded = false }
                    ) {
                        NexusLiteRtBackendPreference.values().forEach { choice ->
                            DropdownMenuItem(
                                text = { Text(choice.label) },
                                onClick = {
                                    liteRtBackendPreference = choice
                                    context.getSharedPreferences("nexus-config", android.content.Context.MODE_PRIVATE)
                                        .edit().putString("litert_backend_preference", choice.key).apply()
                                    liteRtBackendMenuExpanded = false
                                    answer = "LiteRT-LM backend preference saved. Unload and reload the .litertlm model to apply it."
                                }
                            )
                        }
                    }
                }
                Text(
                    if (activeLiteRtBackend.isNotBlank()) {
                        "Active backend: ${activeLiteRtBackend.uppercase()}. The preference applies only to .litertlm models."
                    } else {
                        "Auto tries GPU → NPU → CPU. NPU-first and GPU-first preferences fall back safely; CPU-only disables accelerator attempts."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!offlineMode) {
                Text("ONLINE INFERENCE · THIRD FALLBACK", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    url, { url = it }, Modifier.fillMaxWidth(),
                    label = { Text("Optional HTTPS hosted inference endpoint (third fallback)") }, singleLine = true
                )
                OutlinedTextField(
                    key, { key = it }, Modifier.fillMaxWidth(),
                    label = { Text("Remote server bearer token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                Button(
                    onClick = {
                        onSave(url, key)
                        answer = "Connection settings saved. API key encrypted with Android Keystore."
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save connection") }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Durable remote tasks", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Use the self-hosted WASTI orchestrator /v1/tasks queue. Do not enable this for Cloudflare or ordinary OpenAI-compatible gateways.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = durableTasksEnabled,
                        onCheckedChange = { enabled ->
                            durableTasksEnabled = enabled
                            context.getSharedPreferences("nexus-config", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("durable_tasks_enabled", enabled).apply()
                        },
                        enabled = !busy
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = hybrid,
                        onClick = { hybrid = true },
                        enabled = remoteHybridAvailable,
                        label = { Text("Hybrid orchestration") }
                    )
                    FilterChip(selected = !hybrid, onClick = { hybrid = false }, label = { Text("Single brain") })
                }
                Text(
                    "Hybrid team splits a request across configured specialist models, compares their independent outputs, then synthesizes one answer. It needs at least two distinct online models.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!remoteHybridAvailable) {
                    Text(
                        "Hybrid needs a gateway that exposes the nexus-hybrid route and at least two distinct configured models. A direct PC model server does not automatically provide orchestration.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            answer = try {
                                onSave(url, key)
                                val fetchedModels = onFetchModels(url, key)
                                val eligibleModels = NexusRuntimePolicy.filterKnownProviderFreeModels(url, fetchedModels)
                                remoteModels = eligibleModels
                                if (agentId !in eligibleModels) agentId = eligibleModels.firstOrNull().orEmpty()
                                val fetchedBrainCount = NexusRuntimePolicy.configuredRemoteBrainCount(eligibleModels)
                                if (!NexusRuntimePolicy.supportsHybrid(fetchedModels)) hybrid = false
                                if (!NexusRuntimePolicy.supportsHybrid(fetchedModels)) {
                                    "Loaded $fetchedBrainCount configured online brain(s). Hybrid stays disabled until the gateway exposes nexus-hybrid and at least two distinct models are configured."
                                } else {
                                    "Loaded $fetchedBrainCount configured online brain(s). Hybrid orchestration is available."
                                }
                            } catch (error: Exception) {
                                "Could not load online brains: ${error.message}"
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) { Text("Refresh online brains") }
                if (!hybrid) {
                    if (remoteModels.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { remoteMenuExpanded = true },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(agentId.ifBlank { "Choose online brain" }) }
                        DropdownMenu(
                            expanded = remoteMenuExpanded,
                            onDismissRequest = { remoteMenuExpanded = false }
                        ) {
                            remoteModels.forEach { modelId ->
                                DropdownMenuItem(
                                    text = { Text(modelId) },
                                    onClick = {
                                        agentId = modelId
                                        remoteMenuExpanded = false
                                    }
                                )
                            }
                        }
                    } else {
                        OutlinedTextField(
                            agentId, { agentId = it }, Modifier.fillMaxWidth(),
                            label = { Text("Configured agent ID (for example: qwen)") }, singleLine = true
                        )
                    }
                }
            }


                            OutlinedTextField(
                value = memoryPassphrase,
                onValueChange = { memoryPassphrase = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Memory recovery passphrase (12+ characters)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !busy && memoryPassphrase.length >= 12,
                    onClick = {
                        busy = true
                        scope.launch {
                            answer = try {
                                val restored = onRestoreMemory(memoryPassphrase)
                                conversation = restored
                                "Restored ${restored.size} encrypted conversation turn(s) from local storage."
                            } catch (error: Exception) {
                                "Could not restore local memory: ${error.message}"
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) { Text("Restore latest local memory") }
                OutlinedButton(
                    enabled = !busy && !offlineMode && memoryPassphrase.length >= 12,
                    onClick = {
                        busy = true
                        scope.launch {
                            answer = try {
                                val restored = onRestoreRemoteMemory(url, key, memoryPassphrase)
                                conversation = restored
                                "Restored ${restored.size} encrypted conversation turn(s) from GitHub."
                            } catch (error: Exception) {
                                "Could not restore GitHub memory: ${error.message}"
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) { Text("Restore from GitHub") }
                OutlinedButton(
                    enabled = !busy && conversation.isNotEmpty() && memoryPassphrase.length >= 12,
                    onClick = {
                        busy = true
                        scope.launch {
                            answer = try {
                                "Encrypted memory snapshot saved locally: ${onSaveMemory(conversation, memoryPassphrase)}"
                            } catch (error: Exception) {
                                "Could not save encrypted memory: ${error.message}"
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) { Text("Save encrypted memory") }
                OutlinedButton(
                    enabled = !busy && conversation.isNotEmpty() && !offlineMode && memoryPassphrase.length >= 12,
                    onClick = {
                        busy = true
                        scope.launch {
                            answer = try {
                                onSyncMemory(url, key, conversation, memoryPassphrase)
                            } catch (error: Exception) {
                                error.message ?: "Memory sync failed."
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) { Text("Sync to GitHub") }
            }
            OutlinedButton(
                enabled = !busy,
                onClick = { showDeleteLocalMemoryConfirmation = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Delete latest local encrypted backup") }
            OutlinedButton(
                enabled = !busy && !offlineMode && key.length >= 32,
                onClick = { showDeleteRemoteMemoryConfirmation = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Delete latest GitHub encrypted backup") }
            Text(
                "GitHub backups are encrypted ciphertext in the public repository; filenames and timestamps remain visible. Deleting a GitHub backup does not delete the local copy. The current open conversation is not cleared by either backup deletion.",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Memory uses PBKDF2-HMAC-SHA256 (600,000 iterations) and AES-256-GCM. Use the same 12+ character recovery passphrase on every device. The passphrase is not uploaded or stored by NEXUS; if you forget it, encrypted snapshots cannot be recovered.",
                style = MaterialTheme.typography.bodySmall
            )

                Text(answer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                if (conversation.isEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 72.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Hello, I'm WASTI NEXUS.", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            "Your personal AI workspace. Ask a question, explore an idea, or start creating.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            NexusStartupPolicy.chatReadinessMessage(
                                offlineMode = offlineMode,
                                autoMode = autoMode,
                                hasInstalledLocalModel = installedModels.any { File(it).isFile },
                                localModelReady = localReady && loadedModelPath == localModelPath,
                                localServerReady = termuxKey.length >= 32 && termuxModels.isNotEmpty(),
                                onlineReady = key.length >= 32 && url.startsWith("https://") && remoteModels.isNotEmpty()
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                conversation.forEachIndexed { conversationIndex, (user, assistant) ->
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.End
                    ) {
                        Card(
                            modifier = Modifier.fillMaxWidth(0.88f),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                SelectionContainer { Text(user, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(0.88f),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(user))
                                    recordActivity("Message copied to clipboard")
                                },
                                modifier = Modifier.size(40.dp)
                            ) { Icon(Icons.Filled.ContentCopy, contentDescription = "Copy message") }
                            IconButton(
                                onClick = {
                                    prompt = user
                                    val editedTurns = conversation.take(conversationIndex)
                                    conversation = editedTurns
                                    remoteConversation = emptyList()
                                    streamingResponse = ""
                                    scope.launch {
                                        runCatching { persistConversation(editedTurns, emptyList()) }
                                            .onFailure { historyNotice = "Edited conversation could not be saved: ${it.message}" }
                                    }
                                    recordActivity("Message ready to edit. Review it and send again.")
                                },
                                modifier = Modifier.size(40.dp)
                            ) { Icon(Icons.Filled.Edit, contentDescription = "Edit and resend message") }
                        }
                    }
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text("WASTI NEXUS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        SelectionContainer { Text(parseNexusMarkdown(assistant), Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) }
                        localFileSearchResults[assistant].orEmpty().forEach { hit ->
                                val targetFile = File(hit.path)
                                val sharedRoot = android.os.Environment.getExternalStorageDirectory()
                                if (targetFile.isFile && targetFile.canRead() && NexusFileSearch.isWithinRoot(sharedRoot, targetFile)) {
                                    val mimeType = hit.mime
                                    val contentUri = runCatching {
                                        FileProvider.getUriForFile(context, "${context.packageName}.files", targetFile)
                                    }.getOrNull()
                                    if (contentUri != null) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(targetFile.name, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                            TextButton(onClick = {
                                                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                                    setDataAndType(contentUri, mimeType)
                                                    clipData = ClipData.newUri(context.contentResolver, targetFile.name, contentUri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                runCatching {
                                                    context.startActivity(Intent.createChooser(viewIntent, "Open ${targetFile.name}"))
                                                }.onFailure {
                                                    recordActivity("Could not open ${targetFile.name}: ${it.message}")
                                                }
                                            }) { Text("Open") }
                                            TextButton(onClick = {
                                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = mimeType
                                                    putExtra(Intent.EXTRA_STREAM, contentUri)
                                                    clipData = ClipData.newUri(context.contentResolver, targetFile.name, contentUri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                runCatching {
                                                    context.startActivity(Intent.createChooser(shareIntent, "Share ${targetFile.name}"))
                                                }.onFailure {
                                                    recordActivity("Could not share ${targetFile.name}: ${it.message}")
                                                }
                                            }) { Text("Share") }
                                        }
                                    }
                                }
                            }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start, verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    if (speakingResponseIndex == conversationIndex) {
                                        scope.launch {
                                            NexusOfflineSpeechSynthesizer.stop()
                                            recordActivity("Offline speech stopped")
                                        }
                                    } else {
                                        scope.launch {
                                            speakingResponseIndex = conversationIndex
                                            recordActivity("Preparing an installed offline voice…")
                                            try {
                                                NexusOfflineSpeechSynthesizer.speak(context, assistant)
                                                recordActivity("Offline speech finished")
                                            } catch (cancelled: CancellationException) {
                                                recordActivity("Offline speech stopped")
                                            } catch (error: Exception) {
                                                recordActivity(error.message ?: "Offline speech could not be played")
                                            } finally {
                                                speakingResponseIndex = null
                                            }
                                        }
                                    }
                                },
                                enabled = speakingResponseIndex == null || speakingResponseIndex == conversationIndex,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    if (speakingResponseIndex == conversationIndex) Icons.Filled.Stop else Icons.Filled.VolumeUp,
                                    contentDescription = if (speakingResponseIndex == conversationIndex) "Stop speech" else "Speak response offline"
                                )
                            }
                            IconButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(assistant))
                                    recordActivity("Response copied to clipboard")
                                },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "Copy response")
                            }
                            Box {
                                TextButton(onClick = { reportExportMenuIndex = conversationIndex }) { Text("Export") }
                                DropdownMenu(
                                    expanded = reportExportMenuIndex == conversationIndex,
                                    onDismissRequest = { reportExportMenuIndex = null }
                                ) {
                                    NexusAnalysisPlan.supportedReportFormats().forEach { format ->
                                        DropdownMenuItem(
                                            text = { Text(format) },
                                            onClick = {
                                                reportExportMenuIndex = null
                                                val isLatestTurn = conversationIndex == conversation.lastIndex
                                                val report = NexusReportExporter.fromAssistantResponse(
                                                    assistant,
                                                    if (isLatestTurn) lastAnalysisSourceFiles else emptyList(),
                                                    if (isLatestTurn) lastAnalysisCoverage.ifBlank { "Chat response; no full storage scan attached." } else "Conversation response; no per-turn storage scan metadata attached."
                                                )
                                                exportReport(format, report)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (collaborationTrace.isNotBlank()) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("NEXUS · MODEL COLLABORATION", style = MaterialTheme.typography.labelLarge)
                                TextButton(onClick = { collaborationExpanded = !collaborationExpanded }) { Text(if (collaborationExpanded) "Hide" else "View discussion") }
                            }
                            if (collaborationExpanded) {
                                Text(collaborationTrace, style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { clipboardManager.setText(AnnotatedString(collaborationTrace)) }) { Text("Copy collaboration log") }
                            } else Text("The connected server returned actual model participation and review metadata.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (streamingResponse.isNotBlank()) {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text("WASTI NEXUS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        SelectionContainer { Text(parseNexusMarkdown(streamingResponse), Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                            IconButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(streamingResponse))
                                    recordActivity("Response copied to clipboard")
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "Copy response")
                            }
                        }
                    }
                }
                if (activityEvents.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (busy) {
                                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                } else {
                                    Text("✓", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                }
                                Text(if (busy) "LIVE ACTIVITY" else "ACTIVITY LOG", style = MaterialTheme.typography.labelLarge)
                            }
                            activityEvents.takeLast(6).forEachIndexed { index, event ->
                                Text(
                                    "${index + 1}. $event",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                "Progress details only · private model reasoning is not displayed.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (answer.startsWith("Request failed:")) {
                    Text(answer, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (busy || exportInProgress) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(activityStatus, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Text(activityStatus, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
                if (exportedFiles.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("EXPORTED FILES", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            exportedFiles.take(5).forEach { file ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(file.fileName, style = MaterialTheme.typography.bodyMedium)
                                    Text("${file.relativePath} · ${android.text.format.Formatter.formatShortFileSize(context, file.sizeBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = {
                                            runCatching {
                                                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                            }.onFailure { activityStatus = "No compatible app could open this file: ${it.message}" }
                                        }) { Text("Open") }
                                        TextButton(onClick = {
                                            runCatching {
                                                val send = Intent(Intent.ACTION_SEND).apply {
                                                    type = file.mimeType
                                                    putExtra(Intent.EXTRA_STREAM, file.uri)
                                                    clipData = android.content.ClipData.newUri(context.contentResolver, file.fileName, file.uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(send, "Share ${file.fileName}"))
                                            }.onFailure { activityStatus = "Could not share this file: ${it.message}" }
                                        }) { Text("Share") }
                                        TextButton(onClick = {
                                            clipboardManager.setText(AnnotatedString("${file.relativePath}/${file.fileName}"))
                                            recordActivity("File path copied.")
                                        }) { Text("Copy path") }
                                    }
                                }
                                if (file != exportedFiles.take(5).last()) HorizontalDivider()
                            }
                        }
                    }
                }
                if (historyNotice.isNotBlank()) {
                    Text(historyNotice, color = if (initialChatError.isNotBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                if (showSharedStorageAccessDialog) {
                    AlertDialog(
                        onDismissRequest = { showSharedStorageAccessDialog = false },
                        title = { Text("Allow shared-storage search?") },
                        text = {
                            Text(
                                "Android requires your approval for broad shared-storage access. NEXUS uses this permission to search supported personal documents, photos, videos and audio on shared storage. " +
                                    "It will search only user-visible shared storage, not Android/data or other apps' private folders. " +
                                    "File contents stay on this phone unless you separately enable online file-context sharing."
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showSharedStorageAccessDialog = false
                                answer = if (NexusSystemAccess.openAllFilesAccess(context)) {
                                    "Review Android's All files access screen and explicitly allow WASTI NEXUS. Return here and send your search or analysis request again."
                                } else {
                                    "Android's All files access settings could not be opened on this device."
                                }
                            }) { Text("Continue to Android settings") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showSharedStorageAccessDialog = false }) { Text("Not now") }
                        }
                    )
                }
                if (showPermissionDashboard) {
                    val statuses = NexusSystemAccess.permissionSnapshot(context)
                    AlertDialog(
                        onDismissRequest = { showPermissionDashboard = false },
                        title = { Text("Android permission dashboard") },
                        text = {
                            SelectionContainer {
                                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    statuses.forEach { (name, status) ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Text("This is a status snapshot, not a permission grant. Android remains in control of all access.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { showPermissionDashboard = false }) { Text("Close") } }
                    )
                }
                if (showDeleteLocalMemoryConfirmation) {
                    AlertDialog(
                        onDismissRequest = { showDeleteLocalMemoryConfirmation = false },
                        title = { Text("Delete latest local encrypted backup?") },
                        text = { Text("This permanently deletes the newest local backup file only. It does not delete your current open conversation or personal-memory notes.") },
                        confirmButton = {
                            TextButton(onClick = {
                                showDeleteLocalMemoryConfirmation = false
                                busy = true
                                scope.launch {
                                    answer = try { onDeleteLocalMemory() }
                                    catch (error: Exception) { "Local backup deletion failed: ${error.message}" }
                                    finally { busy = false }
                                }
                            }) { Text("Delete backup") }
                        },
                        dismissButton = { TextButton(onClick = { showDeleteLocalMemoryConfirmation = false }) { Text("Cancel") } }
                    )
                }
                if (showDeleteRemoteMemoryConfirmation) {
                    AlertDialog(
                        onDismissRequest = { showDeleteRemoteMemoryConfirmation = false },
                        title = { Text("Delete latest GitHub backup?") },
                        text = { Text("This permanently deletes the newest encrypted snapshot from the configured GitHub repository. Any local copy remains. The public repository may retain commit history and forks; do not treat this as guaranteed erasure from all copies.") },
                        confirmButton = {
                            TextButton(onClick = {
                                showDeleteRemoteMemoryConfirmation = false
                                busy = true
                                scope.launch {
                                    answer = try { onDeleteRemoteMemory(url, key) }
                                    catch (error: Exception) { "GitHub backup deletion failed: ${error.message}" }
                                    finally { busy = false }
                                }
                            }) { Text("Delete remote backup") }
                        },
                        dismissButton = { TextButton(onClick = { showDeleteRemoteMemoryConfirmation = false }) { Text("Cancel") } }
                    )
                }
                if (showActionAudit) {
                    AlertDialog(
                        onDismissRequest = { showActionAudit = false },
                        title = { Text("Security action audit") },
                        text = {
                            SelectionContainer {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Encrypted local log · last 200 approvals and outcomes. Sensitive screen, notification, contact and file contents are never stored in this audit.", style = MaterialTheme.typography.bodySmall)
                                    if (actionAuditRecords.isEmpty()) Text("No recorded device actions yet.")
                                    actionAuditRecords.asReversed().take(40).forEach { record ->
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(record.action + " · " + record.outcome, style = MaterialTheme.typography.titleSmall)
                                            Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(record.atMillis)), style = MaterialTheme.typography.labelSmall)
                                            Text(record.summary, style = MaterialTheme.typography.bodySmall)
                                        }
                                        Divider()
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { showActionAudit = false }) { Text("Close") } },
                        dismissButton = {
                            TextButton(onClick = {
                                runCatching {
                                    NexusActionAuditStore.clear(context)
                                    actionAuditRecords = emptyList()
                                    historyNotice = "Encrypted action audit cleared on this phone."
                                }.onFailure { historyNotice = "Could not clear audit." }
                            }) { Text("Clear audit") }
                        }
                    )
                }
                val agentApproval = pendingAgentToolApproval
                if (agentApproval != null) {
                    AlertDialog(
                        onDismissRequest = {
                            agentApproval.completion.complete(false)
                            pendingAgentToolApproval = null
                        },
                        title = { Text("Approve AI tool action?") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(agentApproval.draft.description, style = MaterialTheme.typography.titleMedium)
                                if (agentApproval.draft.name.startsWith("MCP:")) {
                                    Text("This tool runs on the external MCP server you configured. The server receives the displayed arguments and may access systems connected to that server. Its result is untrusted and will be sent back to the selected AI model. NEXUS cannot independently verify the server's claims.")
                                } else {
                                    Text("The selected AI model requested this phone tool. NEXUS will run only this one approved action. Its result will be sent back to that model so it can continue the task.")
                                }
                                Text("Review carefully: screen text, notification content and selected file excerpts can contain private information. File excerpts also require the separate online file-sharing switch.")
                                Text("NEXUS blocks arbitrary shell commands, password entry, SMS sending, calls, payments, purchases, app installation and permission changes. You can decline any step.")
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                agentApproval.completion.complete(true)
                                pendingAgentToolApproval = null
                            }) { Text("Approve this step") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                agentApproval.completion.complete(false)
                                pendingAgentToolApproval = null
                            }) { Text("Decline") }
                        }
                    )
                }
                val deviceActionToConfirm = pendingDeviceAction
                if (deviceActionToConfirm != null) {
                    AlertDialog(
                        onDismissRequest = {
                            runCatching { NexusActionAuditStore.append(context, "Device action", "DENIED", "Approval dialog dismissed; action was not run.") }
                            pendingDeviceAction = null
                        },
                        title = { Text("Approve phone action?") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(deviceActionToConfirm.description, style = MaterialTheme.typography.titleMedium)
                                Text("This action uses the optional Android Accessibility Service. Screen text stays on this phone. NEXUS will not execute it until you approve.")
                                Text("High-impact actions such as sending, deleting, paying, installing, changing permissions or entering credentials are blocked by this command tool.")
                            }
                        },
                        confirmButton = {
                            TextButton(enabled = !busy, onClick = {
                                val approved = deviceActionToConfirm
                                pendingDeviceAction = null
                                val auditAction = when (approved.action) {
                                    is NexusDeviceAction.ClickLabel -> "Click visible control"
                                    else -> approved.action::class.simpleName ?: "Device action"
                                }
                                val approvalRecorded = runCatching {
                                    NexusActionAuditStore.append(context, auditAction, "APPROVED", "User explicitly approved this action.")
                                }
                                if (approvalRecorded.isFailure) {
                                    answer = "Action was not executed because the encrypted security audit could not record approval."
                                    recordActivity("Action blocked · audit unavailable")
                                    return@TextButton
                                }
                                val originalPrompt = prompt.trim()
                                val execution = runCatching { NexusDeviceActionExecutor.execute(approved.action) }
                                val result = execution.getOrElse { error ->
                                    runCatching { NexusActionAuditStore.append(context, auditAction, "FAILED", "Execution failed; sensitive details were not stored.") }
                                    "Device action failed: ${error.message ?: "unknown error"}"
                                }
                                if (execution.isSuccess) {
                                    runCatching { NexusActionAuditStore.append(context, auditAction, "COMPLETED", "Action returned; sensitive result content was not stored.") }
                                        .onFailure { historyNotice = "Action returned, but its completion could not be written to the audit log." }
                                }
                                actionAuditRecords = runCatching { NexusActionAuditStore.read(context) }.getOrDefault(actionAuditRecords)
                                val reply = result
                                val updatedTurns = conversation + (originalPrompt to reply)
                                conversation = updatedTurns
                                prompt = ""
                                answer = reply
                                recordActivity("Device action returned")
                                scope.launch {
                                    runCatching { persistConversation(updatedTurns, remoteConversation) }
                                        .onFailure { historyNotice = "Action completed, but chat history could not be updated: ${it.message}" }
                                }
                            }) { Text("Approve & execute") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                runCatching { NexusActionAuditStore.append(context, "Device action", "DENIED", "User declined the requested action; nothing was run.") }
                                pendingDeviceAction = null
                            }) { Text("Cancel") }
                        }
                    )
                }
                val reminderDraftToConfirm = pendingReminderDraft
                if (reminderDraftToConfirm != null) {
                    val draft = reminderDraftToConfirm
                    AlertDialog(
                        onDismissRequest = { pendingReminderDraft = null },
                        title = { Text("Confirm this reminder") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(draft.title, style = MaterialTheme.typography.titleMedium)
                                Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(draft.triggerAtMillis)))
                                Text("This will be saved on this phone. Android may delay the notification because NEXUS uses battery-friendly inexact alarms.")
                            }
                        },
                        confirmButton = {
                            TextButton(enabled = !busy, onClick = {
                                val now = System.currentTimeMillis()
                                val validation = NexusReminderPolicy.validate(draft.title, draft.triggerAtMillis, now)
                                if (validation != null) {
                                    answer = validation
                                    pendingReminderDraft = null
                                } else {
                                    busy = true
                                    recordActivity("Saving your reminder…")
                                    val originalPrompt = prompt.trim()
                                    scope.launch {
                                        try {
                                            val existing = withContext(Dispatchers.IO) { NexusReminderStore.load(context) }
                                            val reminder = NexusReminder(
                                                NexusReminderParser.nextId(existing, now),
                                                draft.title,
                                                draft.triggerAtMillis
                                            )
                                            val updated = (existing + reminder).sortedBy { it.triggerAtMillis }
                                            withContext(Dispatchers.IO) {
                                                NexusReminderStore.save(context, updated)
                                                if (!NexusReminderStore.schedule(context, reminder)) {
                                                    NexusReminderStore.save(context, existing)
                                                    error("Android could not schedule this reminder.")
                                                }
                                            }
                                            val reply = "Reminder saved on this phone: ${draft.title} · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(draft.triggerAtMillis))}. Android may delay the alert to protect battery life."
                                            val updatedTurns = conversation + (originalPrompt to reply)
                                            conversation = updatedTurns
                                            runCatching { persistConversation(updatedTurns, remoteConversation) }
                                                .onFailure { historyNotice = "Reminder was saved, but chat history could not be updated: ${it.message}" }
                                            prompt = ""
                                            answer = reply
                                            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                                            ) {
                                                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                            }
                                            recordActivity("Reminder saved")
                                        } catch (failure: Exception) {
                                            answer = "Could not save reminder: ${failure.message}"
                                            recordActivity("Reminder failed")
                                        } finally {
                                            pendingReminderDraft = null
                                            busy = false
                                        }
                                    }
                                }
                            }) { Text("Save reminder") }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingReminderDraft = null }) { Text("Cancel") }
                        }
                    )
                }
                if (historyDialog) {
                    AlertDialog(
                        onDismissRequest = { historyDialog = false },
                        title = { Text("Conversation history") },
                        text = {
                            Column(
                                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = historyQuery,
                                    onValueChange = { historyQuery = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("Search conversations") }
                                )
                                if (initialChatError.isNotBlank()) {
                                    Text("Encrypted history could not be opened. Existing data has been preserved; no new history will overwrite it. Details: $initialChatError", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                                val matchingSessions = NexusChatHistory.search(chatSessions, historyQuery)
                                if (matchingSessions.isEmpty()) {
                                    Text("No saved conversations found.", style = MaterialTheme.typography.bodySmall)
                                }
                                matchingSessions.forEach { session ->
                                    Card(Modifier.fillMaxWidth()) {
                                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(session.title, style = MaterialTheme.typography.titleSmall)
                                            Text("${session.turns.size} turns · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(session.updatedAt))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                TextButton(onClick = {
                                                    val updated = chatSessions.map { if (it.id == session.id) it.copy(pinned = !it.pinned, updatedAt = System.currentTimeMillis()) else it }
                                                    scope.launch {
                                                        try { withContext(Dispatchers.IO) { onPersistChatSessions(updated) }; chatSessions = updated.sortedWith(compareByDescending<NexusChatSession> { it.pinned }.thenByDescending { it.updatedAt }) }
                                                        catch (error: Exception) { historyNotice = "Could not update pin: ${error.message}" }
                                                    }
                                                }) { Text(if (session.pinned) "Unpin" else "Pin") }
                                                TextButton(onClick = {
                                                    conversation = session.turns
                                                    remoteConversation = session.remoteTurns
                                                    activeSessionId = session.id
                                                    collaborationTrace = ""
                                                    streamingResponse = ""
                                                    historyDialog = false
                                                    answer = "Opened ${session.title}."
                                                }) { Text("Open") }
                                                TextButton(onClick = {
                                                    renameSessionId = session.id
                                                    renameSessionTitle = session.title
                                                }) { Text("Rename") }
                                                TextButton(onClick = {
                                                    exportMarkdown = NexusChatHistory.exportMarkdown(session)
                                                    val safeName = session.title.replace(Regex("[^A-Za-z0-9_-]"), "-").trim('-').take(48).ifBlank { "nexus-chat" }
                                                    exportLauncher.launch("$safeName.md")
                                                }) { Text("Export") }
                                                TextButton(onClick = { deleteSessionId = session.id }) { Text("Delete") }
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { historyDialog = false }) { Text("Close") } },
                        dismissButton = { TextButton(onClick = { historyQuery = ""; historyDialog = false }) { Text("Clear search") } }
                    )
                }
                if (renameSessionId != null) {
                    AlertDialog(
                        onDismissRequest = { renameSessionId = null },
                        title = { Text("Rename conversation") },
                        text = {
                            OutlinedTextField(
                                value = renameSessionTitle,
                                onValueChange = { renameSessionTitle = it.take(100) },
                                singleLine = true,
                                label = { Text("Conversation name") }
                            )
                        },
                        confirmButton = {
                            TextButton(enabled = renameSessionTitle.isNotBlank() && !busy, onClick = {
                                val targetId = renameSessionId ?: return@TextButton
                                val updated = chatSessions.map { if (it.id == targetId) it.copy(title = renameSessionTitle.trim(), updatedAt = System.currentTimeMillis()) else it }
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { onPersistChatSessions(updated) }
                                        chatSessions = updated.sortedByDescending { it.updatedAt }
                                        historyNotice = "Conversation renamed."
                                    } catch (error: Exception) {
                                        historyNotice = "Could not rename conversation: ${error.message}"
                                    } finally { renameSessionId = null }
                                }
                            }) { Text("Save") }
                        },
                        dismissButton = { TextButton(onClick = { renameSessionId = null }) { Text("Cancel") } }
                    )
                }
                if (parallelTasksDialog) {
                    val taskLines = parallelTasksInput.lines().map(String::trim).filter(String::isNotEmpty).distinct()
                    AlertDialog(
                        onDismissRequest = { if (!parallelTasksBusy) parallelTasksDialog = false },
                        title = { Text("Run multiple tasks together") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "Enter one independent task per line (up to 8). NEXUS runs the tasks concurrently; each task is analysed by all eligible configured online brains through Hybrid Team. Provider limits still apply. Device tools and attachments are disabled in this batch for safety.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                OutlinedTextField(
                                    value = parallelTasksInput,
                                    onValueChange = { parallelTasksInput = it.take(8000) },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 4,
                                    maxLines = 8,
                                    label = { Text("One task per line") },
                                    placeholder = { Text("Research this topic\nReview this code\nCreate an action plan") },
                                    enabled = !parallelTasksBusy
                                )
                                Text(
                                    "${taskLines.size}/8 tasks ready · Server controls parallel capacity",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (parallelTasksBusy) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                        Text("Running independent tasks and coordinating the online brains…", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                if (parallelTasksResult.isNotBlank()) {
                                    HorizontalDivider()
                                    SelectionContainer {
                                        Text(parallelTasksResult, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = !parallelTasksBusy && !busy && taskLines.size in 1..8 && !offlineMode && remoteHybridAvailable && key.length >= 32,
                                onClick = {
                                    parallelTasksBusy = true
                                    busy = true
                                    parallelTasksResult = ""
                                    activeGenerationJob = scope.launch {
                                        try {
                                            val results = onRunParallelTasks(url, key, taskLines)
                                            parallelTasksResult = results.joinToString("\n\n") { (id, result) -> "$id\n$result" }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            parallelTasksResult = "Batch request failed: ${error.message ?: "Unknown error"}"
                                        } finally {
                                            parallelTasksBusy = false
                                            busy = false
                                            activeGenerationJob = null
                                        }
                                    }
                                }
                            ) { Text(if (parallelTasksBusy) "Running…" else "Run tasks together") }
                        },
                        dismissButton = {
                            TextButton(enabled = !parallelTasksBusy, onClick = { parallelTasksDialog = false }) { Text("Close") }
                        }
                    )
                }
                if (deleteSessionId != null) {
                    AlertDialog(
                        onDismissRequest = { deleteSessionId = null },
                        title = { Text("Delete conversation?") },
                        text = { SelectionContainer { Text("This permanently removes the selected encrypted conversation from this device. Export it first if you need a copy.") } },
                        confirmButton = {
                            TextButton(onClick = {
                                val targetId = deleteSessionId ?: return@TextButton
                                val updated = chatSessions.filterNot { it.id == targetId }
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { onPersistChatSessions(updated) }
                                        chatSessions = updated
                                        if (activeSessionId == targetId) {
                                            conversation = emptyList()
                                            remoteConversation = emptyList()
                                            activeSessionId = UUID.randomUUID().toString()
                                        }
                                        historyNotice = "Conversation deleted from this device."
                                    } catch (error: Exception) {
                                        historyNotice = "Could not delete conversation: ${error.message}"
                                    } finally { deleteSessionId = null }
                                }
                            }) { Text("Delete") }
                        },
                        dismissButton = { TextButton(onClick = { deleteSessionId = null }) { Text("Cancel") } }
                    )
                }
            }
        }
    }
    }
}
    }
