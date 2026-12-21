package ai.wasti.nexus

import org.json.JSONArray
import org.json.JSONObject

internal data class NexusMcpExposedTool(val exposedName: String, val tool: McpTool)
internal data class NexusMcpAgentCall(val draft: NexusAgentToolDraft, val toolName: String, val arguments: JSONObject)

/** Converts discovered MCP tools into a namespaced function catalogue. It never executes calls. */
internal object NexusMcpAgentBridge {
    private const val PREFIX = "nexus_mcp_"
    private const val MAX_ARGUMENT_CHARS = 32 * 1024

    fun expose(tools: List<McpTool>): List<NexusMcpExposedTool> {
        require(tools.size <= 128) { "MCP server exposes more tools than NEXUS allows." }
        require(tools.map { it.name }.distinct().size == tools.size) { "MCP tool names must be unique." }
        return tools.mapIndexed { index, tool -> NexusMcpExposedTool(PREFIX + (index + 1), tool) }
    }

    fun definitions(exposed: List<NexusMcpExposedTool>): JSONArray = JSONArray().apply {
        exposed.forEach { entry ->
            val description = entry.tool.description.replace(Regex("[\\p{Cntrl}&&[^\\n\\t]]"), " ").take(1000)
            put(JSONObject().put("type", "function").put("function", JSONObject()
                .put("name", entry.exposedName)
                .put("description", "External MCP tool: " + entry.tool.name + " — " + description)
                .put("parameters", JSONObject(entry.tool.inputSchema.toString()))))
        }
    }

    fun parse(call: JSONObject, exposed: List<NexusMcpExposedTool>): NexusMcpAgentCall? {
        val function = call.optJSONObject("function") ?: return null
        val exposedName = function.optString("name")
        if (!exposedName.startsWith(PREFIX)) return null
        val entry = exposed.firstOrNull { it.exposedName == exposedName }
            ?: throw IllegalArgumentException("The model requested an MCP tool that was not discovered in this session.")
        val id = call.optString("id")
        require(id.matches(Regex("^[A-Za-z0-9_-]{1,128}$"))) { "The model returned an invalid MCP tool-call ID." }
        val rawArguments = function.optString("arguments")
        require(rawArguments.length <= MAX_ARGUMENT_CHARS) { "MCP tool arguments are too large." }
        val arguments = JSONObject(rawArguments)
        val description = "External MCP server requested tool " + entry.tool.name.take(128) + ". Server description: " + entry.tool.description.take(500) + "\\nArguments requiring your approval: " + arguments.toString().take(1500)
        val draft = NexusAgentToolDraft(id, "MCP: " + entry.tool.name.take(128), description.take(2200), arguments)
        return NexusMcpAgentCall(draft, entry.tool.name, arguments)
    }
}
