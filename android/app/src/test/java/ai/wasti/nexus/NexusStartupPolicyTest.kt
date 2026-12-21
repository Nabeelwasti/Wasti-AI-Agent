package ai.wasti.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusStartupPolicyTest {
    @Test
    fun savedModelIsNotAutomaticallyLoadedOnColdStart() {
        val selected = "/storage/emulated/0/Documents/WASTI-NEXUS-Models/qwen.gguf"
        assertFalse(
            NexusStartupPolicy.shouldAutoLoadSelectedModel(
                selectedPath = selected,
                installedPaths = listOf(selected),
                loadedPath = "",
                attemptedPath = selected
            )
        )
    }

    @Test
    fun newlySelectedInstalledModelCanBeLoaded() {
        val selected = "/storage/emulated/0/Documents/WASTI-NEXUS-Models/qwen.gguf"
        assertTrue(
            NexusStartupPolicy.shouldAutoLoadSelectedModel(
                selectedPath = selected,
                installedPaths = listOf(selected),
                loadedPath = "",
                attemptedPath = ""
            )
        )
    }

    @Test
    fun missingOrAlreadyLoadedModelIsNotAutoLoaded() {
        val selected = "/models/qwen.gguf"
        assertFalse(NexusStartupPolicy.shouldAutoLoadSelectedModel(selected, emptyList(), "", ""))
        assertFalse(NexusStartupPolicy.shouldAutoLoadSelectedModel(selected, listOf(selected), selected, ""))
    }

    @Test
    fun offlineModeExplainsWhenNoModelIsInstalled() {
        val message = NexusStartupPolicy.chatReadinessMessage(
            offlineMode = true,
            autoMode = false,
            hasInstalledLocalModel = false,
            localModelReady = false,
            localServerReady = false,
            onlineReady = false
        )
        assertTrue(message.contains("no local model or paired Termux"))
        assertTrue(message.contains("Install a model"))
    }

    @Test
    fun offlineModeExplainsThatInstalledModelLoadsOnFirstMessage() {
        val message = NexusStartupPolicy.chatReadinessMessage(
            offlineMode = true,
            autoMode = false,
            hasInstalledLocalModel = true,
            localModelReady = false,
            localServerReady = false,
            onlineReady = false
        )
        assertTrue(message.contains("loaded when you send"))
    }

    @Test
    fun autoModeExplainsWhenNoInferenceRouteIsReady() {
        val message = NexusStartupPolicy.chatReadinessMessage(
            offlineMode = false,
            autoMode = true,
            hasInstalledLocalModel = false,
            localModelReady = false,
            localServerReady = false,
            onlineReady = false
        )
        assertTrue(message.contains("no installed local model"))
        assertTrue(message.contains("working gateway"))
    }
}
