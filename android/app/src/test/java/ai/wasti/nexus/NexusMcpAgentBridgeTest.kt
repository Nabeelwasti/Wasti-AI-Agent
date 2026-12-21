package ai.wasti.nexus

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class NexusMcpAgentBridgeTest {
    @Test fun exposesDiscoveredToolsWithNamespacedFunctionDefinitions() {
        val schema = JSONObject("""{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}""")
        val exposed = NexusMcpAgentBridge.expose(listOf(McpTool("search", "Search project data", schema)))
        val definitions = NexusMcpAgentBridge.definitions(exposed)
        assertEquals("nexus_mcp_1", exposed.single().exposedName)
        assertEquals("nexus_mcp_1", definitions.getJSONObject(0).getJSONObject("function").getString("name"))
    }

    @Test fun parsesDiscoveredCallAndPreservesArgumentsForApproval() {
        val schema = JSONObject("""{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}""")
        val exposed = NexusMcpAgentBridge.expose(listOf(McpTool("search", "Search project data", schema)))
        val function = JSONObject().put("name", "nexus_mcp_1").put("arguments", JSONObject().put("query", "release notes").toString())
        val call = JSONObject().put("id", "call_1").put("type", "function").put("function", function)
        val parsed = NexusMcpAgentBridge.parse(call, exposed)
        assertNotNull(parsed)
        assertEquals("search", parsed!!.toolName)
        assertEquals("release notes", parsed.arguments.getString("query"))
        assertEquals("MCP: search", parsed.draft.name)
        assert(parsed.draft.description.contains("release notes"))
    }

    @Test fun leavesNativeToolCallsToExistingParser() {
        val call = JSONObject("""{"id":"call_1","type":"function","function":{"name":"nexus_read_screen","arguments":"{}"}}""")
        assertNull(NexusMcpAgentBridge.parse(call, emptyList()))
    }

    @Test fun rejectsNamesThatWereNotDiscovered() {
        val call = JSONObject("""{"id":"call_1","type":"function","function":{"name":"nexus_mcp_99","arguments":"{}"}}""")
        assertThrows(IllegalArgumentException::class.java) { NexusMcpAgentBridge.parse(call, emptyList()) }
    }

    @Test fun rejectsExternalReferencesAndUnboundedToolSchemas() {
        val referenced = JSONObject().put("type", "object").put("$" + "ref", "https://example.invalid/schema")
        assertThrows(IllegalArgumentException::class.java) {
            NexusMcpAgentBridge.expose(listOf(McpTool("referenced", "", referenced)))
        }
        val oversizedProperties = JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { repeat(65) { put("field_$it", JSONObject().put("type", "string")) } })
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusMcpAgentBridge.expose(listOf(McpTool("oversized", "", oversizedProperties)))
        }
    }

    @Test fun rejectsDuplicateServerToolNames() {
        val schema = JSONObject("""{"type":"object","properties":{}}""")
        assertThrows(IllegalArgumentException::class.java) {
            NexusMcpAgentBridge.expose(listOf(McpTool("same", "", schema), McpTool("same", "", schema)))
        }
    }
}
