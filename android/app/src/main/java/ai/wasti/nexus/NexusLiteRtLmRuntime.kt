package ai.wasti.nexus

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

/**
 * Owns exactly one LiteRT-LM Engine and Conversation on one dedicated thread.
 * Native tool calls are returned to NEXUS for explicit approval; LiteRT-LM's
 * automatic tool executor is always disabled.
 */
internal class NexusLiteRtLmRuntime(
    private val appContext: Context,
    cacheDirectory: File
) : Closeable {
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
                            "Use natural wording and useful examples. Never invent facts, sources or actions. " +
                            "You may request a listed phone tool when it is genuinely needed. " +
                            "A tool request is not an action: NEXUS will show it to the user for approval. " +
                            "Never claim a phone action succeeded unless its tool result confirms it."
                    ),
                    tools = NexusLiteRtLmToolProvider.create(),
                    automaticToolCalling = false
                )
            )
            engine = candidate
            conversation = candidateConversation
        } catch (error: Throwable) {
            runCatching { candidate.close() }
            throw error
        }
    }

    suspend fun send(
        prompt: String,
        toolsEnabled: Boolean,
        approveTool: suspend (NexusAgentToolDraft) -> Boolean,
        onToken: suspend (String) -> Unit
    ): String = withContext(dispatcher) {
        check(!closed) { "LiteRT-LM runtime has been closed." }
        require(prompt.isNotBlank()) { "Enter a message before sending." }
        val activeConversation = conversation
            ?: throw IllegalStateException("Load a compatible .litertlm model before sending a message.")

        val output = StringBuilder()
        suspend fun collectMessage(message: Message): Message? {
            var requestedTools: Message? = null
            activeConversation.sendMessageAsync(message).collect { response ->
                if (response.toolCalls.isNotEmpty()) {
                    requestedTools = response
                    val visibleText = response.toString()
                    if (visibleText.isNotBlank()) {
                        output.append(visibleText)
                        onToken(visibleText)
                    }
                } else {
                    val chunk = response.toString()
                    if (chunk.isNotEmpty()) {
                        output.append(chunk)
                        onToken(chunk)
                    }
                }
            }
            return requestedTools
        }

        val modelPrompt = if (toolsEnabled) prompt else
            "[NEXUS SECURITY POLICY: phone tools are disabled for this turn. Do not request or attempt tool use.]\n\n$prompt"
        var pending = collectMessage(Message.user(modelPrompt))
        var rounds = 0
        var totalCalls = 0
        while (pending != null && rounds < MAX_TOOL_ROUNDS) {
            val toolResponses = mutableListOf<Content>()
            for (call in pending!!.toolCalls) {
                totalCalls++
                val args = JSONObject().apply {
                    call.arguments.forEach { (key, value) -> put(key, value) }
                }
                val rawCall = JSONObject()
                    .put("id", "litertlm-${rounds + 1}-$totalCalls")
                    .put("function", JSONObject()
                        .put("name", call.name)
                        .put("arguments", args.toString()))

                val draft = runCatching { NexusAgentToolRuntime.parse(rawCall, localOnly = true) }.getOrNull()
                val result = when {
                    draft == null -> {
                        runCatching {
                            NexusActionAuditStore.append(appContext, call.name, "DENIED", "Unsupported or malformed native tool request; no action was executed.")
                        }
                        "This tool request was blocked because its name or arguments were invalid. No action was executed."
                    }
                    !toolsEnabled -> {
                        runCatching {
                            NexusActionAuditStore.append(appContext, draft.name, "DENIED", "Native agent tools were disabled for this request.")
                        }
                        "Agent tools are disabled for this request. No phone action was executed."
                    }
                    totalCalls > MAX_TOOL_CALLS -> {
                        runCatching {
                            NexusActionAuditStore.append(appContext, draft.name, "DENIED", "Per-turn native tool-call limit reached.")
                        }
                        "The safe per-turn tool-call limit was reached. No further action was executed."
                    }
                    else -> {
                        val approved = approveTool(draft)
                        if (!approved) {
                            runCatching {
                                NexusActionAuditStore.append(appContext, draft.name, "DENIED", "User declined this local tool call; it was not executed.")
                            }
                            "The user declined this action. Do not retry it or attempt an equivalent action."
                        } else {
                            val recorded = runCatching {
                                NexusActionAuditStore.append(appContext, draft.name, "APPROVED", "User approved a local tool call. Sensitive content is not stored in the audit.")
                            }
                            if (recorded.isFailure) {
                                "The action was blocked because the encrypted security audit could not record approval."
                            } else {
                                try {
                                    // This call is executed only inside the local LiteRT-LM path.
                                    // File excerpts are returned to this local conversation, never a remote provider.
                                    val toolResult = NexusAgentToolRuntime.execute(appContext, draft, allowFileContextOnline = false, localOnly = true)
                                    runCatching {
                                        NexusActionAuditStore.append(appContext, draft.name, "COMPLETED", "Local tool returned a bounded result; sensitive result content was not stored.")
                                    }
                                    toolResult
                                } catch (error: Exception) {
                                    runCatching {
                                        NexusActionAuditStore.append(appContext, draft.name, "FAILED", "Local tool execution failed; sensitive details were not stored.")
                                    }
                                    "The approved action failed safely: ${error.message.orEmpty().take(240)}"
                                }
                            }
                        }
                    }
                }
                toolResponses += Content.ToolResponse(call.name, result)
            }
            rounds++
            pending = collectMessage(Message.tool(Contents.of(toolResponses)))
        }

        if (pending != null) {
            output.append("\n\nNEXUS stopped further tool execution because the safe tool-round limit was reached.")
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

    private companion object {
        const val MAX_TOOL_ROUNDS = 4
        const val MAX_TOOL_CALLS = 8
    }
}
