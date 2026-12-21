package ai.wasti.nexus

/**
 * Prevents model-internal reasoning tags from reaching chat UI or persisted history.
 * This is output hygiene, not a substitute for provider-side reasoning controls.
 */
internal object NexusResponseSanitizer {
    private val reasoningBlocks = Regex(
        "(?is)<think\\b[^>]*>.*?(?:</think\\s*>|$)|<analysis\\b[^>]*>.*?(?:</analysis\\s*>|$)"
    )
    private val strayClosingTags = Regex("(?i)</(?:think|analysis)\\s*>")

    fun sanitize(response: String): String =
        response.replace(reasoningBlocks, "")
            .replace(strayClosingTags, "")
            .trim()
}
