package ai.wasti.nexus

/** Small bounded activity history for transparent user-facing progress, never model chain-of-thought. */
internal object NexusActivityLog {
    const val MAX_EVENTS = 8

    fun append(current: List<String>, message: String): List<String> {
        val clean = message.trim().take(240)
        if (clean.isBlank() || current.lastOrNull() == clean) return current.takeLast(MAX_EVENTS)
        return (current + clean).takeLast(MAX_EVENTS)
    }
}
