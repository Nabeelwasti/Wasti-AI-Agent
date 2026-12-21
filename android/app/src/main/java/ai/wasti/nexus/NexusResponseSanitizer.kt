package ai.wasti.nexus

/**
 * Prevents model-internal reasoning tags from reaching chat UI or persisted history.
 * This is output hygiene, not a substitute for provider-side reasoning controls.
 */
internal object NexusResponseSanitizer {
    private val reasoningBlocks = Regex(
        "(?is)[ \\t]*<think\\b[^>]*>.*?(?:</think\\s*>|$)[ \\t]*|[ \\t]*<analysis\\b[^>]*>.*?(?:</analysis\\s*>|$)[ \\t]*"
    )
    private val strayClosingTags = Regex("(?i)</(?:think|analysis)\\s*>")

    fun sanitize(response: String): String =
        response.replace(reasoningBlocks, " ")
            .replace(strayClosingTags, "")
            .trim()

    fun requireVisibleResponse(response: String, runtimeLabel: String): String {
        val visible = sanitize(response)
        require(visible.isNotBlank()) {
            "$runtimeLabel returned no visible answer text. Check that the model finished generation and that its prompt fits the local context window."
        }
        return visible
    }
}
