package ai.wasti.nexus

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NexusDurableTaskApiClientTest {
    private lateinit var server: MockWebServer
    private val client = NexusDurableTaskApiClient()
    private val token = "test-bearer-token-that-is-long-enough-123456"
    private val taskId = UUID.randomUUID().toString()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun enqueueUsesOrchestratorContractAndReturnsQueuedState() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody(
            """{"object":"nexus.task","task_id":"$taskId","status":"queued","attempt":0,"result":null,"error_code":null}"""
        ))
        val response = client.enqueue(endpoint(), token, task())
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/tasks", request.path)
        assertEquals("Bearer $token", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals(taskId, body.getString("task_id"))
        assertEquals(3, body.getInt("max_attempts"))
        assertEquals("nexus-auto", body.getJSONObject("request").getString("model"))
        assertEquals(NexusDurableTaskStatus.QUEUED, response.status)
        assertEquals(taskId, response.id)
    }

    @Test
    fun statusMapsSucceededAndPreservesStructuredResult() = runBlocking {
        server.enqueue(MockResponse().setBody(
            """{"object":"nexus.task","task_id":"$taskId","status":"succeeded","attempt":1,"result":{"choices":[{"message":{"content":"finished"}}]},"error_code":null}"""
        ))
        val response = client.status(endpoint(), token, taskId)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/tasks/$taskId", request.path)
        assertEquals(NexusDurableTaskStatus.COMPLETED, response.status)
        assertNotNull(response.resultJson)
        assertTrue(JSONObject(requireNotNull(response.resultJson)).getJSONArray("choices").length() == 1)
    }

    @Test
    fun cancelUsesDeleteAndMapsCancelledState() = runBlocking {
        server.enqueue(MockResponse().setBody(
            """{"object":"nexus.task","task_id":"$taskId","status":"cancelled","attempt":0,"result":null,"error_code":null}"""
        ))
        val response = client.cancel(endpoint(), token, taskId)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/v1/tasks/$taskId", request.path)
        assertEquals(NexusDurableTaskStatus.CANCELLED, response.status)
    }

    private fun endpoint(): String = server.url("/v1").toString().trimEnd('/')

    private fun task() = NexusDurableTask(
        id = taskId,
        endpoint = endpoint(),
        requestJson = """{"model":"nexus-auto","messages":[{"role":"user","content":"hello"}]}""",
        status = NexusDurableTaskStatus.QUEUED,
        createdAt = 1L,
        updatedAt = 1L
    )
}
