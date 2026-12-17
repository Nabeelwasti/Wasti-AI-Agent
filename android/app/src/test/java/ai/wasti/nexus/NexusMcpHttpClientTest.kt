package ai.wasti.nexus

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class NexusMcpHttpClientTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    @Test fun initializesNegotiatesSessionAndDiscoversTools() {
        server.enqueue(MockResponse().setHeader("Mcp-Session-Id", "session-123")
            .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup","description":"Read data","inputSchema":{"type":"object","properties":{"q":{"type":"string"}}}}]}}"""))

        NexusMcpHttpClient(server.url("/mcp").toString()).use { client ->
            assertEquals("2025-03-26", client.initialize().getString("protocolVersion"))
            val tools = client.listTools()
            assertEquals(1, tools.size)
            assertEquals("lookup", tools.single().name)
        }

        val initialized = server.takeRequest()
        assertEquals("initialize", JSONObject(initialized.body.readUtf8()).getString("method"))
        assertEquals("session-123", server.takeRequest().getHeader("Mcp-Session-Id"))
        assertEquals("session-123", server.takeRequest().getHeader("Mcp-Session-Id"))
        assertEquals(3, server.requestCount)
    }

    @Test fun requiresExplicitApprovalBeforeCallingTool() {
        server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        NexusMcpHttpClient(server.url("/mcp").toString()).use { client ->
            client.initialize()
            try {
                client.callTool("dangerous", JSONObject(), approved = false)
                fail("Unapproved MCP call must be rejected.")
            } catch (_: IllegalArgumentException) {
                // Expected: no HTTP request is sent for a denied call.
            }
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun rejectsPlainHttpRemoteEndpoints() {
        try {
            NexusMcpHttpClient("http://example.com/mcp")
            fail("Non-loopback HTTP must be rejected.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test fun rejectsServerWithDifferentProtocolVersion() {
        server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2099-01-01","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        NexusMcpHttpClient(server.url("/mcp").toString()).use { client ->
            try {
                client.initialize()
                fail("Unknown MCP protocol version must be rejected.")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }
}
