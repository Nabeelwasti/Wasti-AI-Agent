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
}
