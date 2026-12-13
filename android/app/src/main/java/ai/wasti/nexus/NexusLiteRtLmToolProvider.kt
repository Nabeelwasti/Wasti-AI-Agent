package ai.wasti.nexus

import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exposes only the existing NEXUS allowlisted tool schemas to LiteRT-LM.
 *
 * LiteRT-LM automatic execution is deliberately disabled by the caller. This
 * adapter refuses direct execution so every invocation must pass through the
 * NEXUS approval dialog, encrypted audit and bounded executor.
 */
internal object NexusLiteRtLmToolProvider {
    fun create(): List<ToolProvider> {
        val definitions = NexusAgentToolRuntime.definitions()
        return (0 until definitions.length()).map { index ->
            val wrapper = definitions.getJSONObject(index)
            val spec = wrapper.optJSONObject("function")
                ?: throw IllegalStateException("NEXUS tool schema is malformed.")
            tool(ManualApprovalOnlyTool(spec))
        }
    }

    private class ManualApprovalOnlyTool(private val spec: JSONObject) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = spec.toString()

        override fun execute(paramsJsonString: String): String {
            throw SecurityException(
                "Direct LiteRT-LM tool execution is disabled. NEXUS must approve and audit this action first."
            )
        }
    }
}
