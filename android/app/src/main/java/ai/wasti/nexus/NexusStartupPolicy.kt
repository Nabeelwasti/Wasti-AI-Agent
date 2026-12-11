package ai.wasti.nexus

/**
 * Startup must never allocate a native LLM session merely because a model file exists.
 * Loading is allowed only after an explicit model selection/import changes the selected path.
 */
internal object NexusStartupPolicy {
    fun shouldAutoLoadSelectedModel(
        selectedPath: String,
        installedPaths: List<String>,
        loadedPath: String,
        attemptedPath: String
    ): Boolean {
        return selectedPath.isNotBlank() &&
            selectedPath in installedPaths &&
            loadedPath != selectedPath &&
            attemptedPath != selectedPath
    }
}
