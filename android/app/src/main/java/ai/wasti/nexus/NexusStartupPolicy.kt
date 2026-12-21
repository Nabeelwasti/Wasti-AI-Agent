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

    fun chatReadinessMessage(
        offlineMode: Boolean,
        autoMode: Boolean,
        hasInstalledLocalModel: Boolean,
        localModelReady: Boolean,
        onlineReady: Boolean
    ): String = when {
        offlineMode && !hasInstalledLocalModel ->
            "Offline mode is selected, but no local model is installed. Install a model in Models, or switch to Online/Auto and configure a working inference provider."
        offlineMode && !localModelReady ->
            "Offline mode is selected. Your installed local model will be loaded when you send a message."
        autoMode && !hasInstalledLocalModel && !onlineReady ->
            "Auto mode has no installed local model or ready online provider. Install a local model or configure and refresh a working gateway."
        autoMode ->
            "Auto mode will try a compatible local model first, then a configured online provider."
        !offlineMode && !onlineReady ->
            "Online mode needs a reachable HTTPS gateway, a valid key and at least one compatible model from the refreshed catalogue."
        else ->
            "Your selected online brain is ready when connected."
    }
}
