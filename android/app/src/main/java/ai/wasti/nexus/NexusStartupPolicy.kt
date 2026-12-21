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
        localServerReady: Boolean,
        onlineReady: Boolean
    ): String = when {
        offlineMode && !hasInstalledLocalModel && !localServerReady ->
            "Offline mode is selected, but no local model or paired Termux inference server is ready. Install a model or start/configure the local server."
        offlineMode && !localModelReady && !localServerReady ->
            "Offline mode is selected. Your installed local model will be loaded when you send a message."
        autoMode && !hasInstalledLocalModel && !localServerReady && !onlineReady ->
            "Auto mode has no installed local model, paired Termux server or ready online provider. Install a model or configure a working gateway."
        autoMode ->
            "Auto mode will try a compatible local model first, then a ready Termux or online inference route."
        !offlineMode && !onlineReady && !localServerReady ->
            "Online mode needs a reachable HTTPS gateway, a valid key and at least one compatible model from the refreshed catalogue."
        else ->
            "Your selected inference route is ready when connected."
    }
}
