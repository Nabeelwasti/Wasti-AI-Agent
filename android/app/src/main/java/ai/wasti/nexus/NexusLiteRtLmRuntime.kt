package ai.wasti.nexus

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

/**
 * Owns exactly one LiteRT-LM Engine and Conversation on one dedicated thread.
 * A .litertlm runtime is separate from the existing GGUF/llama.cpp runtime.
 */
internal class NexusLiteRtLmRuntime(cacheDirectory: File) : Closeable {
    private val dispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nexus-litertlm-runtime").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val cacheDir = cacheDirectory.apply { mkdirs() }
    private var engine: Engine? = null
    private var conversation: com.google.ai.edge.litertlm.Conversation? = null
    private var closed = false

    suspend fun load(modelPath: String) = withContext(dispatcher) {
        check(!closed) { "LiteRT-LM runtime has been closed." }
        val model = File(modelPath).canonicalFile
        require(model.isFile && model.extension.equals("litertlm", ignoreCase = true)) {
            "Select a valid installed .litertlm model first."
        }
        require(model.length() > 1024L * 1024L) { "The selected LiteRT-LM model file is too small." }

        closeResources()
        val candidate = Engine(EngineConfig(modelPath = model.absolutePath, backend = Backend.CPU(), cacheDir = cacheDir.absolutePath))
        // LiteRT-LM documents that an Engine whose initialize() failed must not be closed.
        candidate.initialize()
        try {
            val candidateConversation = candidate.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(
                        "You are WASTI NEXUS, a capable, friendly and practical assistant. " +
                            "Answer directly in the user's language, including Urdu or Roman Urdu. " +
                            "Use natural wording and useful examples. Never invent facts, sources or actions."
                    )
                )
            )
            engine = candidate
            conversation = candidateConversation
        } catch (error: Throwable) {
            runCatching { candidate.close() }
            throw error
        }
    }

    suspend fun send(prompt: String, onToken: suspend (String) -> Unit): String = withContext(dispatcher) {
        check(!closed) { "LiteRT-LM runtime has been closed." }
        require(prompt.isNotBlank()) { "Enter a message before sending." }
        val activeConversation = conversation
            ?: throw IllegalStateException("Load a compatible .litertlm model before sending a message.")
        val output = StringBuilder()
        activeConversation.sendMessageAsync(prompt).collect { message ->
            val chunk = message.toString()
            if (chunk.isNotEmpty()) {
                output.append(chunk)
                onToken(chunk)
            }
        }
        output.toString().ifBlank { "The LiteRT-LM model returned an empty response." }
    }

    suspend fun unload() = withContext(dispatcher) {
        if (!closed) closeResources()
    }

    private fun closeResources() {
        val activeConversation = conversation
        conversation = null
        runCatching { activeConversation?.close() }
        val activeEngine = engine
        engine = null
        runCatching { activeEngine?.close() }
    }

    override fun close() {
        if (closed) return
        kotlinx.coroutines.runBlocking(dispatcher) {
            closeResources()
            closed = true
        }
        dispatcher.close()
    }
}
