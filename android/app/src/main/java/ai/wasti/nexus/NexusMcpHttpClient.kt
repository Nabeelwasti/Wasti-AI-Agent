package ai.wasti.nexus

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded MCP Streamable HTTP client.
 *
 * It supports the JSON response mode of Streamable HTTP. Tool execution is
 * impossible until the caller explicitly passes approved=true after showing
 * the discovered tool and arguments to the user. This class never executes
 * tools returned by a server automatically.
 */
internal class NexusMcpHttpClient(
    endpoint: String,
    private val bearerToken: String? = null,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()
) : Closeable {
    private val url = validateEndpoint(endpoint)
    private val ids = AtomicLong(0)
    private var sessionId: String? = null
    private var protocolVersion: String? = null
    private var initialized = false
    private var closed = false
    @Volatile private var activeCall: Call? = null
    private var discoveredTools: Map<String, McpTool> = emptyMap()

    @Synchronized
    fun initialize(): JSONObject {
        checkOpen()
        check(!initialized) { "This MCP session is already initialized." }
        val response = request(
            JSONObject()
                .put("jsonrpc", JSON_RPC)
                .put("id", ids.incrementAndGet())
                .put("method", "initialize")
                .put("params", JSONObject()
                    .put("protocolVersion", PROTOCOL_VERSION)
                    .put("capabilities", JSONObject())
                    .put("clientInfo", JSONObject()
                        .put("name", "WASTI NEXUS")
                        .put("version", "0.5.61")))
        )
        val result = response.getJSONObject("result")
        val negotiated = result.optString("protocolVersion")
        require(negotiated == PROTOCOL_VERSION) {
            "MCP server selected an unsupported protocol version."
        }
        protocolVersion = negotiated
        try {
            notification("notifications/initialized")
        } catch (error: Exception) {
            // The session is not usable until the initialized notification is
            // accepted. Clear partial negotiation so callers can retry safely.
            resetSession()
            throw error
        }
        initialized = true
        return result
    }

    @Synchronized
    fun listTools(): List<McpTool> {
        checkReady()
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        var pages = 0
        do {
            require(++pages <= MAX_PAGES) { "MCP tool catalogue has too many pages." }
            val params = JSONObject()
            cursor?.let { params.put("cursor", it) }
            val result = rpc("tools/list", params)
            val page = result.optJSONArray("tools") ?: JSONArray()
            require(tools.size + page.length() <= MAX_TOOLS) {
                "MCP server exposes more tools than NEXUS allows."
            }
            for (index in 0 until page.length()) {
                val item = page.getJSONObject(index)
                val name = item.optString("name")
                require(name.matches(Regex("^[A-Za-z0-9_.-]{1,128}$"))) {
                    "MCP server returned an invalid tool name."
                }
                val schema = item.optJSONObject("inputSchema")
                    ?: throw IllegalArgumentException("MCP tool has no input schema.")
                require(schema.toString().length <= MAX_SCHEMA_CHARS) {
                    "MCP tool schema is too large."
                }
                tools += McpTool(name, item.optString("description").take(1000), schema)
            }
            cursor = result.optString("nextCursor").takeIf { it.isNotBlank() }
        } while (cursor != null)
        require(tools.map { it.name }.distinct().size == tools.size) {
            "MCP server returned duplicate tool names."
        }
        discoveredTools = tools.associateBy { it.name }
        return tools
    }

    @Synchronized
    fun callTool(name: String, arguments: JSONObject, approved: Boolean): JSONObject {
        checkReady()
        require(approved) { "MCP tool execution requires explicit user approval." }
        require(name.matches(Regex("^[A-Za-z0-9_.-]{1,128}$"))) { "Invalid MCP tool name." }
        val discovered = discoveredTools[name] ?: throw IllegalArgumentException("MCP tool must be discovered before it can be called.")
        require(arguments.toString().length <= MAX_ARGUMENT_CHARS) { "MCP tool arguments are too large." }
        validateArguments(discovered.inputSchema, arguments)
        val params = JSONObject()
            .put("name", name)
            .put("arguments", JSONObject(arguments.toString()))
        val result = rpc("tools/call", params)
        require(result.toString().length <= MAX_RESULT_CHARS) {
            "MCP tool result exceeds the safe response limit."
        }
        return result
    }

    private fun rpc(method: String, params: JSONObject): JSONObject {
        val response = request(JSONObject()
            .put("jsonrpc", JSON_RPC)
            .put("id", ids.incrementAndGet())
            .put("method", method)
            .put("params", params))
        if (!response.has("result")) {
            throw IOException("MCP $method response did not include a result object: ${response.toString().take(512)}")
        }
        return response.optJSONObject("result")
            ?: throw IOException("MCP $method result was not a JSON object.")
    }

    private fun notification(method: String) {
        val body = JSONObject()
            .put("jsonrpc", JSON_RPC)
            .put("method", method)
        val request = baseRequest().post(body.toString().toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404 && sessionId != null) {
                resetSession()
                throw IOException("MCP session expired. Reinitialize the server connection.")
            }
            if (response.code != 202) {
                throw IOException("MCP initialization notification expected HTTP 202 but received HTTP ${response.code}.")
            }
        }
    }

    private fun request(payload: JSONObject): JSONObject {
        val request = baseRequest()
            .post(payload.toString().toRequestBody(JSON))
            .build()
        val call = http.newCall(request)
        activeCall = call
        try {
            call.execute().use { response ->
            if (response.code == 404 && sessionId != null && payload.optString("method") != "initialize") {
                resetSession()
                throw IOException("MCP session expired. Reinitialize the server connection.")
            }
            if (!response.isSuccessful) throw IOException("MCP server returned HTTP ${response.code}.")
            val responseSessionId = response.header("Mcp-Session-Id")
            if (!responseSessionId.isNullOrBlank()) {
                if (responseSessionId.length > 256 || responseSessionId.any { it.code !in 0x21..0x7e }) {
                    throw IOException("MCP server returned an invalid session identifier.")
                }
                if (sessionId != null && sessionId != responseSessionId) {
                    throw IOException("MCP server changed its session identifier unexpectedly.")
                }
                sessionId = responseSessionId
            }
            val body = response.body ?: throw IOException("MCP server returned an empty response.")
            val mediaType = body.contentType()?.let { "${it.type}/${it.subtype}" }?.lowercase()
            if (mediaType != "application/json" && mediaType != "text/event-stream") {
                throw IOException("MCP server returned an unsupported content type.")
            }
            val declaredLength = body.contentLength()
            require(declaredLength < 0 || declaredLength <= MAX_RESPONSE_BYTES) {
                "MCP response exceeds the safe response limit."
            }
            val bytes = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_RESPONSE_BYTES) { "MCP response exceeds the safe response limit." }
                    bytes.write(buffer, 0, count)
                }
            }
            val text = bytes.toString(Charsets.UTF_8.name())
            val json = try {
                if (mediaType == "text/event-stream") parseSse(text, payload.opt("id")) else JSONObject(text)
            } catch (error: org.json.JSONException) {
                throw IOException(
                    "MCP server returned invalid JSON-RPC data (content-type=$mediaType, preview=${text.take(512)}).",
                    error
                )
            }
            if (json.optString("jsonrpc") != JSON_RPC) {
                throw IOException("MCP server returned a response without JSON-RPC 2.0.")
            }
            if (json.has("error")) {
                val error = json.getJSONObject("error")
                throw IOException("MCP request failed (${error.optInt("code")}): ${error.optString("message").take(240)}")
            }
            val expectedId = payload.opt("id")
            if (expectedId != null && json.optLong("id", Long.MIN_VALUE) != (expectedId as Number).toLong()) {
                throw IOException("MCP server response ID did not match the request.")
            }
            return json
            }
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    fun cancelActiveCall(): Boolean {
        val call = activeCall ?: return false
        call.cancel()
        return true
    }

    private fun parseSse(source: String, expectedId: Any?): JSONObject {
        val data = source.lineSequence()
            .filter { it.startsWith("data:") }
            .map { it.removePrefix("data:").trim() }
            .filter { it.isNotEmpty() }
        var match: JSONObject? = null
        for (line in data) {
            val event = runCatching { JSONObject(line) }.getOrNull() ?: continue
            if (expectedId == null || event.optLong("id", Long.MIN_VALUE) == (expectedId as Number).toLong()) {
                match = event
            }
        }
        return match ?: throw IOException("MCP event stream did not contain the matching JSON-RPC response.")
    }

    private fun validateArguments(schema: JSONObject, arguments: JSONObject) {
        require(schema.optString("type") == "object" && !schema.has("\$ref")) {
            "MCP tool schema must be a bounded object schema without external references."
        }
        val properties = schema.optJSONObject("properties") ?: JSONObject()
        val required = schema.optJSONArray("required") ?: JSONArray()
        for (index in 0 until required.length()) {
            val key = required.getString(index)
            require(arguments.has(key) && !arguments.isNull(key)) { "Required MCP argument '$key' is missing." }
        }
        if (schema.has("additionalProperties") && !schema.optBoolean("additionalProperties", true)) {
            val keys = arguments.keys().asSequence().toSet()
            val allowed = properties.keys().asSequence().toSet()
            require(allowed.containsAll(keys)) { "MCP arguments contain an unexpected property." }
        }
        val keys = arguments.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val property = properties.optJSONObject(key) ?: continue
            val value = arguments.opt(key)
            when (property.optString("type")) {
                "string" -> {
                    require(value is String) { "MCP argument '$key' must be a string." }
                    require(value.length <= property.optInt("maxLength", MAX_ARGUMENT_CHARS)) {
                        "MCP argument '$key' is too long."
                    }
                    require(value.length >= property.optInt("minLength", 0)) {
                        "MCP argument '$key' is too short."
                    }
                }
                "integer" -> require(value is Number && value.toDouble() % 1.0 == 0.0) {
                    "MCP argument '$key' must be an integer."
                }
                "number" -> require(value is Number && value.toDouble().isFinite()) {
                    "MCP argument '$key' must be a finite number."
                }
                "boolean" -> require(value is Boolean) { "MCP argument '$key' must be a boolean." }
                "object" -> require(value is JSONObject) { "MCP argument '$key' must be an object." }
                "array" -> {
                    require(value is JSONArray) { "MCP argument '$key' must be an array." }
                    require(value.length() <= property.optInt("maxItems", 128)) {
                        "MCP argument '$key' has too many items."
                    }
                }
                else -> throw IllegalArgumentException("MCP argument '$key' uses an unsupported schema type.")
            }
        }
    }

    private fun baseRequest(): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", protocolVersion ?: PROTOCOL_VERSION)
            .header("Content-Type", "application/json")
        sessionId?.let { builder.header("Mcp-Session-Id", it) }
        bearerToken?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
        return builder
    }

    private fun checkReady() {
        checkOpen()
        check(initialized) { "Initialize the MCP session before using tools." }
    }

    private fun checkOpen() = check(!closed) { "MCP client has been closed." }

    private fun resetSession() {
        sessionId = null
        protocolVersion = null
        initialized = false
        discoveredTools = emptyMap()
    }

    override fun close() {
        cancelActiveCall()
        val deleteRequest = synchronized(this) {
            if (closed) return
            val request = if (initialized && sessionId != null) baseRequest().delete().build() else null
            closed = true
            resetSession()
            request
        }
        deleteRequest?.let { request ->
            http.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) = Unit
                override fun onResponse(call: Call, response: Response) {
                    response.close()
                }
            })
        }
    }

    companion object {
        private const val JSON_RPC = "2.0"
        private const val PROTOCOL_VERSION = "2025-03-26"
        private const val MAX_RESPONSE_BYTES = 1024 * 1024
        private const val MAX_RESULT_CHARS = 256 * 1024
        private const val MAX_ARGUMENT_CHARS = 32 * 1024
        private const val MAX_SCHEMA_CHARS = 64 * 1024
        private const val MAX_TOOLS = 128
        private const val MAX_PAGES = 20
        private val JSON = "application/json; charset=utf-8".toMediaType()

        private fun validateEndpoint(value: String): String {
            val uri = URI(value)
            require(uri.scheme == "https" || (uri.scheme == "http" && isLoopback(uri.host))) {
                "MCP endpoints must use HTTPS; plain HTTP is allowed only for loopback development servers."
            }
            require(!uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) {
                "MCP endpoint URL is invalid."
            }
            require(uri.query == null) { "MCP endpoint URLs must not contain query parameters." }
            return value
        }

        private fun isLoopback(host: String?): Boolean {
            val normalized = host?.trim()?.removePrefix("[")?.removeSuffix("]")?.lowercase() ?: return false
            // Do not resolve arbitrary hostnames here: DNS rebinding could turn a host
            // that resolves to loopback during validation into a remote target later.
            return normalized in setOf("localhost", "127.0.0.1", "::1")
        }
    }
}

internal data class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JSONObject
)
