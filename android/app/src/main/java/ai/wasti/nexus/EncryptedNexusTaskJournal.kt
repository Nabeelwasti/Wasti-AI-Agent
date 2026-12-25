package ai.wasti.nexus

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal enum class NexusDurableTaskStatus {
    QUEUED, SUBMITTED, RUNNING, COMPLETED, FAILED, CANCELLED;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED

    companion object {
        fun fromServer(value: String): NexusDurableTaskStatus = when (value.lowercase()) {
            "queued" -> QUEUED
            "running" -> RUNNING
            "succeeded" -> COMPLETED
            "failed" -> FAILED
            "cancelled" -> CANCELLED
            else -> throw IllegalArgumentException("Server returned an unknown task status.")
        }
    }
}

internal data class NexusDurableTask(
    val id: String,
    val endpoint: String,
    val requestJson: String,
    val status: NexusDurableTaskStatus,
    val createdAt: Long,
    val updatedAt: Long,
    val attempt: Int = 0,
    val resultJson: String? = null,
    val errorCode: String? = null
) {
    init {
        require(runCatching { UUID.fromString(id) }.isSuccess) { "Task ID must be a UUID." }
        require(endpoint.length <= 2048 && isAllowedEndpoint(endpoint)) {
            "Task endpoint must use HTTPS or loopback HTTP."
        }
        require(requestJson.isNotBlank() && requestJson.length <= MAX_REQUEST_CHARS && requestJson.toByteArray(Charsets.UTF_8).size <= 128 * 1024) {
            "Task request is empty or exceeds the durable-task limit."
        }
        require(runCatching { JSONObject(requestJson) }.isSuccess) { "Task request must be a JSON object." }
        require(createdAt > 0L && updatedAt >= createdAt) { "Task timestamps are invalid." }
        require(attempt in 0..8) { "Task attempt is outside the supported range." }
        require(resultJson == null || resultJson.length <= MAX_RESULT_CHARS) { "Task result is too large." }
        require(errorCode == null || errorCode.length <= 128) { "Task error code is too long." }
    }

    fun transition(next: NexusDurableTaskStatus, now: Long): NexusDurableTask {
        require(now >= updatedAt) { "Task update time cannot move backwards." }
        val allowed = when (status) {
            NexusDurableTaskStatus.QUEUED -> setOf(NexusDurableTaskStatus.SUBMITTED, NexusDurableTaskStatus.RUNNING, NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.FAILED, NexusDurableTaskStatus.CANCELLED)
            NexusDurableTaskStatus.SUBMITTED -> setOf(NexusDurableTaskStatus.RUNNING, NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.FAILED, NexusDurableTaskStatus.CANCELLED)
            NexusDurableTaskStatus.RUNNING -> setOf(NexusDurableTaskStatus.SUBMITTED, NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.FAILED, NexusDurableTaskStatus.CANCELLED)
            NexusDurableTaskStatus.FAILED -> setOf(NexusDurableTaskStatus.QUEUED, NexusDurableTaskStatus.CANCELLED)
            NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.CANCELLED -> emptySet()
        }
        check(next in allowed) { "Invalid durable-task transition: $status -> $next." }
        return copy(status = next, updatedAt = now, attempt = if (next == NexusDurableTaskStatus.QUEUED && status == NexusDurableTaskStatus.FAILED) attempt + 1 else attempt)
    }

    companion object {
        const val MAX_REQUEST_CHARS = 128 * 1024
        const val MAX_RESULT_CHARS = 512 * 1024
        const val MAX_JOURNAL_ENTRIES = 32

        private fun isAllowedEndpoint(value: String): Boolean = runCatching {
            val uri = java.net.URI(value)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            uri.userInfo == null && uri.query == null && uri.fragment == null &&
                ((scheme == "https" && !host.isNullOrBlank()) ||
                    (scheme == "http" && host in setOf("127.0.0.1", "localhost", "::1")))
        }.getOrDefault(false)
    }
}

/** App-private, AES-GCM encrypted task journal. Request bodies and results never enter WorkManager input data. */
internal class EncryptedNexusTaskJournal(
    context: Context,
    private val testKeyProvider: (() -> SecretKey)? = null
) {
    private val alias = "wasti.nexus.durable.tasks.v1"
    private val directory = File(context.applicationContext.filesDir, "tasks").apply {
        check(exists() || mkdirs()) { "Could not create the private durable-task directory." }
    }
    private val atomicFile = AtomicFile(File(directory, "tasks.v1.enc"))
    private val aad = "WASTI-NEXUS-DURABLE-TASKS-V1".toByteArray(Charsets.UTF_8)

    @Synchronized
    fun list(): List<NexusDurableTask> = readAll().sortedByDescending { it.updatedAt }

    @Synchronized
    fun get(id: String): NexusDurableTask? {
        require(runCatching { UUID.fromString(id) }.isSuccess) { "Task ID must be a UUID." }
        return readAll().firstOrNull { it.id == id }
    }

    @Synchronized
    fun upsert(task: NexusDurableTask) {
        val entries = readAll().associateBy { it.id }.toMutableMap()
        val previous = entries[task.id]
        if (previous != null) {
            require(previous.endpoint == task.endpoint && previous.requestJson == task.requestJson) {
                "A task ID cannot be reused for a different endpoint or request."
            }
            require(task.updatedAt >= previous.updatedAt) { "Task update time cannot move backwards." }
            if (previous.status != task.status) {
                require(task.status in allowedTransitions(previous.status)) {
                    "Invalid durable-task transition: ${previous.status} -> ${task.status}."
                }
            }
        }
        entries[task.id] = task
        val overflow = entries.size - NexusDurableTask.MAX_JOURNAL_ENTRIES
        if (overflow > 0) {
            // Never silently discard queued, submitted or running work. Only the
            // oldest terminal records are eligible for bounded-history eviction.
            val evictable = entries.values
                .filter { it.status.isTerminal }
                .sortedBy { it.updatedAt }
            require(evictable.size >= overflow) {
                "The durable-task journal is full of active tasks. Finish or cancel existing tasks before queuing more work."
            }
            evictable.take(overflow).forEach { entries.remove(it.id) }
        }
        writeAll(entries.values.sortedByDescending { it.updatedAt })
    }

    @Synchronized
    fun remove(id: String) {
        require(runCatching { UUID.fromString(id) }.isSuccess) { "Task ID must be a UUID." }
        writeAll(readAll().filterNot { it.id == id })
    }

    private fun allowedTransitions(status: NexusDurableTaskStatus): Set<NexusDurableTaskStatus> = when (status) {
        NexusDurableTaskStatus.QUEUED -> setOf(NexusDurableTaskStatus.SUBMITTED, NexusDurableTaskStatus.RUNNING, NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.FAILED, NexusDurableTaskStatus.CANCELLED)
        NexusDurableTaskStatus.SUBMITTED -> setOf(NexusDurableTaskStatus.RUNNING, NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.FAILED, NexusDurableTaskStatus.CANCELLED)
        NexusDurableTaskStatus.RUNNING -> setOf(NexusDurableTaskStatus.SUBMITTED, NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.FAILED, NexusDurableTaskStatus.CANCELLED)
        NexusDurableTaskStatus.FAILED -> setOf(NexusDurableTaskStatus.QUEUED, NexusDurableTaskStatus.CANCELLED)
        NexusDurableTaskStatus.COMPLETED, NexusDurableTaskStatus.CANCELLED -> emptySet()
    }

    private fun readAll(): List<NexusDurableTask> {
        val base = atomicFile.baseFile
        if (!base.exists() && !File(base.path + ".bak").exists()) return emptyList()
        val envelopeText = atomicFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        require(envelopeText.length <= MAX_ENVELOPE_CHARS) { "Encrypted task journal exceeds its safety limit." }
        val envelope = JSONObject(envelopeText)
        require(envelope.optInt("version") == 1) { "Unsupported task journal version." }
        val iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
        val ciphertext = Base64.decode(envelope.getString("ciphertext"), Base64.NO_WRAP)
        require(iv.size == 12 && ciphertext.size >= 16) { "Encrypted task journal is damaged." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val payload = JSONObject(String(cipher.doFinal(ciphertext), Charsets.UTF_8))
        require(payload.optInt("schema_version") == 1) { "Unsupported task journal schema." }
        val array = payload.getJSONArray("tasks")
        require(array.length() <= NexusDurableTask.MAX_JOURNAL_ENTRIES) { "Task journal contains too many entries." }
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            NexusDurableTask(
                id = item.getString("id"),
                endpoint = item.getString("endpoint"),
                requestJson = item.getString("request_json"),
                status = NexusDurableTaskStatus.valueOf(item.getString("status")),
                createdAt = item.getLong("created_at"),
                updatedAt = item.getLong("updated_at"),
                attempt = item.optInt("attempt"),
                resultJson = item.optString("result_json").takeIf { it.isNotEmpty() },
                errorCode = item.optString("error_code").takeIf { it.isNotEmpty() }
            )
        }
    }

    private fun writeAll(tasks: List<NexusDurableTask>) {
        require(tasks.size <= NexusDurableTask.MAX_JOURNAL_ENTRIES)
        val payload = JSONObject().put("schema_version", 1).put("tasks", JSONArray().apply {
            tasks.forEach { task ->
                put(JSONObject()
                    .put("id", task.id)
                    .put("endpoint", task.endpoint)
                    .put("request_json", task.requestJson)
                    .put("status", task.status.name)
                    .put("created_at", task.createdAt)
                    .put("updated_at", task.updatedAt)
                    .put("attempt", task.attempt)
                    .put("result_json", task.resultJson ?: "")
                    .put("error_code", task.errorCode ?: ""))
            }
        }).toString().toByteArray(Charsets.UTF_8)
        require(payload.size <= MAX_PLAINTEXT_BYTES) { "Task journal reached its storage safety limit." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        cipher.updateAAD(aad)
        val envelope = JSONObject()
            .put("version", 1)
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("ciphertext", Base64.encodeToString(cipher.doFinal(payload), Base64.NO_WRAP))
            .toString()
            .toByteArray(Charsets.UTF_8)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomicFile.startWrite()
            stream.write(envelope)
            stream.fd.sync()
            atomicFile.finishWrite(stream)
        } catch (error: Exception) {
            if (stream != null) atomicFile.failWrite(stream)
            throw error
        }
    }

    private fun encryptionKey(): SecretKey {
        testKeyProvider?.let { return it() }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val MAX_PLAINTEXT_BYTES = 8 * 1024 * 1024
        const val MAX_ENVELOPE_CHARS = 12 * 1024 * 1024
    }
}

internal data class NexusDurableTaskResponse(
    val id: String,
    val status: NexusDurableTaskStatus,
    val attempt: Int,
    val resultJson: String?,
    val errorCode: String?
)

/** Thin client for the orchestrator's authenticated /v1/tasks API. */
internal class NexusDurableTaskApiClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
        .build()
) {
    suspend fun enqueue(endpoint: String, bearerToken: String, task: NexusDurableTask): NexusDurableTaskResponse {
        require(bearerToken.length >= 32) { "A strong bearer token is required." }
        require(task.requestJson.toByteArray(Charsets.UTF_8).size <= 128 * 1024) {
            "Task request exceeds the orchestrator payload limit."
        }
        val body = JSONObject()
            .put("task_id", task.id)
            .put("request", JSONObject(task.requestJson))
            .put("max_attempts", 3)
        return execute(endpoint.trimEnd('/') + "/tasks", bearerToken, "POST", body)
    }

    suspend fun status(endpoint: String, bearerToken: String, taskId: String): NexusDurableTaskResponse {
        require(runCatching { UUID.fromString(taskId) }.isSuccess) { "Task ID must be a UUID." }
        return execute(endpoint.trimEnd('/') + "/tasks/" + taskId, bearerToken, "GET")
    }

    suspend fun cancel(endpoint: String, bearerToken: String, taskId: String): NexusDurableTaskResponse {
        require(runCatching { UUID.fromString(taskId) }.isSuccess) { "Task ID must be a UUID." }
        return execute(endpoint.trimEnd('/') + "/tasks/" + taskId, bearerToken, "DELETE")
    }

    private suspend fun execute(
        url: String,
        token: String,
        method: String,
        json: JSONObject? = null
    ): NexusDurableTaskResponse = suspendCancellableCoroutine { continuation ->
        val builder = Request.Builder().url(url).header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
        when (method) {
            "POST" -> builder.post(requireNotNull(json).toString().toRequestBody("application/json".toMediaType()))
            "DELETE" -> builder.delete()
            else -> builder.get()
        }
        require(token.length >= 32) { "A strong bearer token is required." }
        val parsedUrl = java.net.URI(url)
        val host = parsedUrl.host?.lowercase()
        require(parsedUrl.userInfo == null && parsedUrl.query == null && parsedUrl.fragment == null &&
            (parsedUrl.scheme == "https" || (parsedUrl.scheme == "http" && host in setOf("127.0.0.1", "localhost", "::1")))) {
            "Durable task API requires HTTPS or loopback HTTP."
        }
        val call = http.newCall(builder.build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, error: java.io.IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    try {
                        val text = it.body?.string().orEmpty()
                        if (!it.isSuccessful) {
                            val detail = runCatching { JSONObject(text).optString("detail") }.getOrDefault("")
                            throw GatewayHttpException(it.code, "Durable task API HTTP ${it.code}: ${detail.take(240)}")
                        }
                        val payload = JSONObject(text)
                        val taskId = payload.getString("task_id")
                        require(runCatching { UUID.fromString(taskId) }.isSuccess) { "Server returned an invalid task ID." }
                        val status = NexusDurableTaskStatus.fromServer(payload.getString("status"))
                        val result = payload.opt("result").takeUnless { value -> value == null || value == JSONObject.NULL }
                            ?.let { value -> if (value is JSONObject || value is JSONArray) value.toString() else value.toString() }
                            ?.also { value -> require(value.length <= NexusDurableTask.MAX_RESULT_CHARS) { "Server task result exceeds the local journal limit." } }
                        val parsed = NexusDurableTaskResponse(
                            id = taskId,
                            status = status,
                            attempt = payload.optInt("attempt"),
                            resultJson = result,
                            errorCode = payload.optString("error_code").takeIf { value -> value.isNotBlank() && value != "null" }
                        )
                        if (continuation.isActive) continuation.resume(parsed)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }
}


/** Coordinates local-first persistence with the authenticated orchestrator task API. */
internal class NexusDurableTaskCoordinator(
    context: Context,
    private val api: NexusDurableTaskApiClient = NexusDurableTaskApiClient()
) {
    private val appContext = context.applicationContext
    private val journal = EncryptedNexusTaskJournal(appContext)

    fun list(): List<NexusDurableTask> = journal.list()
    fun get(taskId: String): NexusDurableTask? = journal.get(taskId)

    suspend fun submit(
        endpoint: String,
        bearerToken: String,
        requestJson: String,
        taskId: String = UUID.randomUUID().toString()
    ): NexusDurableTask {
        val normalizedEndpoint = NexusRuntimePolicy.normalizeApiRoot(endpoint)
        val task = NexusDurableTask(
            id = taskId,
            endpoint = normalizedEndpoint,
            requestJson = requestJson,
            status = NexusDurableTaskStatus.QUEUED,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        // Persist and schedule before network I/O. A process death or lost response
        // is recovered by the worker using the same idempotency UUID and payload.
        journal.upsert(task)
        NexusDurableTaskScheduler.enqueue(context = appContext, taskId = task.id)
        val response = api.enqueue(normalizedEndpoint, bearerToken, task)
        return applyServerState(task, response)
    }

    suspend fun refresh(taskId: String, bearerToken: String): NexusDurableTask {
        val task = journal.get(taskId) ?: throw IllegalArgumentException("Durable task was not found on this device.")
        require(!task.status.isTerminal) { "This durable task is already finished." }
        // A crash or network loss may leave a locally queued task that never reached
        // the server. Re-enqueueing the same UUID and identical payload is idempotent.
        val response = if (task.status == NexusDurableTaskStatus.QUEUED) {
            api.enqueue(task.endpoint, bearerToken, task)
        } else {
            api.status(task.endpoint, bearerToken, taskId)
        }
        return applyServerState(task, response)
    }

    suspend fun cancel(taskId: String, bearerToken: String): NexusDurableTask {
        val task = journal.get(taskId) ?: throw IllegalArgumentException("Durable task was not found on this device.")
        if (task.status.isTerminal) return task
        // If submission never reached the server, cancellation is a local-only
        // terminal transition; do not issue a DELETE that would return a misleading 404.
        if (task.status == NexusDurableTaskStatus.QUEUED) {
            val cancelled = task.transition(NexusDurableTaskStatus.CANCELLED, maxOf(System.currentTimeMillis(), task.updatedAt))
            journal.upsert(cancelled)
            return cancelled
        }
        val response = api.cancel(task.endpoint, bearerToken, taskId)
        return applyServerState(task, response)
    }

    private fun applyServerState(
        current: NexusDurableTask,
        response: NexusDurableTaskResponse
    ): NexusDurableTask {
        require(response.id == current.id) { "Orchestrator returned a different task identifier." }
        val target = if (response.status == NexusDurableTaskStatus.QUEUED) {
            NexusDurableTaskStatus.SUBMITTED
        } else response.status
        val now = maxOf(System.currentTimeMillis(), current.updatedAt)
        val updated = if (target == current.status) current.copy(
            updatedAt = now,
            attempt = response.attempt.coerceIn(0, 8),
            resultJson = response.resultJson,
            errorCode = response.errorCode
        ) else current.transition(target, now).copy(
            attempt = response.attempt.coerceIn(0, 8),
            resultJson = response.resultJson,
            errorCode = response.errorCode
        )
        journal.upsert(updated)
        return updated
    }
}


/** Schedules only a task identifier; credentials and request bodies never enter WorkManager Data. */
internal object NexusDurableTaskScheduler {
    fun enqueue(context: Context, taskId: String) {
        require(runCatching { UUID.fromString(taskId) }.isSuccess) { "Task ID must be a UUID." }
        val request = OneTimeWorkRequestBuilder<NexusDurableTaskWorker>()
            .setInputData(workDataOf(NexusDurableTaskWorker.KEY_TASK_ID to taskId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "nexus-durable-task-$taskId",
            ExistingWorkPolicy.KEEP,
            request
        )
    }
}

/** Resumes queued submissions and polls server-owned work after process death or reboot. */
internal class NexusDurableTaskWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID)
            ?: return Result.failure()
        val coordinator = NexusDurableTaskCoordinator(applicationContext)
        val initial = runCatching { coordinator.get(taskId) }.getOrNull() ?: return Result.success()
        if (initial.status.isTerminal) return Result.success()
        val token = NexusDurableTaskCredentials.read(applicationContext, initial.endpoint)
            ?: return Result.failure()
        val deadline = System.currentTimeMillis() + MAX_RUN_WINDOW_MS
        return try {
            var current = if (initial.status == NexusDurableTaskStatus.QUEUED) {
                coordinator.refresh(taskId, token)
            } else {
                coordinator.refresh(taskId, token)
            }
            while (!current.status.isTerminal && System.currentTimeMillis() < deadline) {
                delay(POLL_INTERVAL_MS)
                current = coordinator.refresh(taskId, token)
            }
            if (current.status.isTerminal) Result.success() else Result.retry()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_TASK_ID = "nexus_durable_task_id"
        private const val POLL_INTERVAL_MS = 5_000L
        private const val MAX_RUN_WINDOW_MS = 8 * 60 * 1000L
    }
}

/** Reads the existing AES-GCM protected gateway credential without exposing it to worker input data. */
private object NexusDurableTaskCredentials {
    fun read(context: Context, endpoint: String): String? = runCatching {
        val preferences = context.getSharedPreferences("nexus-config", Context.MODE_PRIVATE)
        val termux = NexusRuntimePolicy.isLoopbackHttp(endpoint)
        val ivKey = if (termux) "termux_key_iv" else "key_iv"
        val cipherKey = if (termux) "termux_key_ciphertext" else "key_ciphertext"
        val ivText = preferences.getString(ivKey, null) ?: return null
        val encryptedText = preferences.getString(cipherKey, null) ?: return null
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val secret = store.getKey("wasti.nexus.gateway.key", null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(encryptedText, Base64.NO_WRAP)), Charsets.UTF_8)
            .takeIf { it.length >= 32 }
    }.getOrNull()
}
