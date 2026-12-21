package ai.wasti.nexus

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class NexusMcpHttpClientTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    @Test fun initializesNegotiatesSessionAndDiscoversTools() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Mcp-Session-Id", "session-123")
            .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup","description":"Read data","inputSchema":{"type":"object","properties":{"q":{"type":"string"}}}}]}}"""))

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
        val delete = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull("Session termination DELETE must be sent", delete)
        assertEquals("DELETE", delete!!.method)
        assertEquals("session-123", delete.getHeader("Mcp-Session-Id"))
        assertEquals(4, server.requestCount)
    }

    @Test fun failedInitializationNotificationCanBeRetriedOnSameClient() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Mcp-Session-Id", "failed-session")
            .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Mcp-Session-Id", "recovered-session")
            .setBody("""{"jsonrpc":"2.0","id":2,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":3,"result":{"tools":[]}}"""))

        NexusMcpHttpClient(server.url("/mcp").toString()).use { client ->
            try {
                client.initialize()
                fail("A failed initialized notification must fail initialization.")
            } catch (_: java.io.IOException) { }
            assertEquals("2025-03-26", client.initialize().getString("protocolVersion"))
            assertTrue(client.listTools().isEmpty())
        }

        assertEquals("initialize", JSONObject(server.takeRequest().body.readUtf8()).getString("method"))
        assertEquals("failed-session", server.takeRequest().getHeader("Mcp-Session-Id"))
        assertEquals("initialize", JSONObject(server.takeRequest().body.readUtf8()).getString("method"))
        assertEquals("recovered-session", server.takeRequest().getHeader("Mcp-Session-Id"))
        assertEquals("recovered-session", server.takeRequest().getHeader("Mcp-Session-Id"))
        val delete = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull("Recovered MCP session must be terminated", delete)
        assertEquals("recovered-session", delete!!.getHeader("Mcp-Session-Id"))
    }

    @Test fun requiresExplicitApprovalBeforeCallingTool() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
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
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2099-01-01","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        NexusMcpHttpClient(server.url("/mcp").toString()).use { client ->
            try {
                client.initialize()
                fail("Unknown MCP protocol version must be rejected.")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }

    @Test fun callsOnlyDiscoveredToolsAndSendsTheSessionHeader() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Mcp-Session-Id", "bound-session")
            .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup","inputSchema":{"type":"object","properties":{"query":{"type":"string","maxLength":40}},"required":["query"],"additionalProperties":false}}]}}"""))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"ok"}]}}"""))

        NexusMcpHttpClient(server.url("/mcp").toString()).use { client ->
            client.initialize()
            client.listTools()
            val result = client.callTool("lookup", JSONObject().put("query", "hello"), approved = true)
            assertEquals("ok", result.getJSONArray("content").getJSONObject(0).getString("text"))
        }
        val initialize = server.takeRequest()
        val notification = server.takeRequest()
        val list = server.takeRequest()
        val call = server.takeRequest()
        assertNull(initialize.getHeader("Mcp-Session-Id"))
        assertEquals("bound-session", notification.getHeader("Mcp-Session-Id"))
        assertEquals("bound-session", list.getHeader("Mcp-Session-Id"))
        assertEquals("bound-session", call.getHeader("Mcp-Session-Id"))
        assertEquals("tools/call", JSONObject(call.body.readUtf8()).getString("method"))
        val delete = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull("Session termination DELETE must be sent", delete)
        assertEquals("DELETE", delete!!.method)
        assertEquals("bound-session", delete.getHeader("Mcp-Session-Id"))
    }

    @Test fun rejectsUndiscoveredToolsAndSchemaViolations() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup","inputSchema":{"type":"object","properties":{"query":{"type":"string","maxLength":40}},"required":["query"],"additionalProperties":false}}]}}"""))
        NexusMcpHttpClient(server.url("/mcp").toString()).use { client ->
            client.initialize()
            client.listTools()
            try {
                client.callTool("not-listed", JSONObject(), approved = true)
                fail("Undiscovered tool must not run.")
            } catch (_: IllegalArgumentException) { }
            try {
                client.callTool("lookup", JSONObject(), approved = true)
                fail("Missing required arguments must be rejected.")
            } catch (_: IllegalArgumentException) { }
            try {
                client.callTool("lookup", JSONObject().put("query", "hello").put("unexpected", true), approved = true)
                fail("Unexpected arguments must be rejected.")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals(3, server.requestCount)
    }


    @Test fun cancelActiveCallInterruptsAnInFlightMcpToolRequest() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"slow","inputSchema":{"type":"object","properties":{}}}]}}"""))
        server.enqueue(MockResponse().setHeadersDelay(30, TimeUnit.SECONDS)
            .setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"late"}]}}"""))

        val client = NexusMcpHttpClient(server.url("/mcp").toString())
        client.initialize()
        client.listTools()
        assertEquals("initialize", JSONObject(server.takeRequest().body.readUtf8()).getString("method"))
        server.takeRequest() // notifications/initialized
        assertEquals("tools/list", JSONObject(server.takeRequest().body.readUtf8()).getString("method"))
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val worker = Thread {
            runCatching { client.callTool("slow", JSONObject(), approved = true) }
                .onFailure { failure.set(it) }
        }
        worker.start()
        val request = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("MCP tool request should reach the server", request)
        assertTrue("An MCP request must be active before cancellation", client.cancelActiveCall())
        worker.join(5_000)
        assertFalse("Cancelling the MCP call should release the blocked worker", worker.isAlive)
        assertNotNull("Cancelled request should report an I/O failure", failure.get())
        client.close()
    }

    @Test fun expiredSessionMustBeReinitializedBeforeMoreToolsCanRun() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Mcp-Session-Id", "old-session")
            .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Mcp-Session-Id", "new-session")
            .setBody("""{"jsonrpc":"2.0","id":3,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"test","version":"1"}}}"""))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"jsonrpc":"2.0","id":4,"result":{"tools":[]}}"""))

        NexusMcpHttpClient(server.url("/mcp").toString()).use { client ->
            client.initialize()
            try {
                client.listTools()
                fail("Expired session must be rejected.")
            } catch (_: java.io.IOException) { }
            assertEquals("2025-03-26", client.initialize().getString("protocolVersion"))
            assertTrue(client.listTools().isEmpty())
        }
    }


}
