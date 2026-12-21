package ai.wasti.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Parses OpenAI-compatible server-sent event data without silently swallowing provider errors. */
internal object NexusSseEventParser {
    fun contentDelta(data: String): String? {
        val payload = data.trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        val event = try {
            JSONObject(payload)
        } catch (_: Exception) {
            throw IllegalStateException("Streaming provider returned an invalid event payload.")
        }
        val providerError = event.optJSONObject("error")
        if (providerError != null) {
            val detail = providerError.optString("message").ifBlank { "The provider returned an unspecified error." }
            throw IllegalStateException("Streaming provider error: ${detail.take(500)}")
        }
        val delta = event.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("delta")
            ?: return null
        return when (val content = delta.opt("content")) {
            is String -> content
            is JSONArray -> buildString {
                for (index in 0 until content.length()) {
                    val part = content.optJSONObject(index) ?: continue
                    if (part.optString("type") == "text") append(part.optString("text"))
                }
            }
            else -> null
        }?.takeIf { it.isNotEmpty() }
    }
}
