package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusModelFormatPolicyTest {
    @Test fun recognizesSupportedModelContainersCaseInsensitively() {
        assertEquals(NexusModelFormat.GGUF, NexusModelFormatPolicy.detect("qwen.gguf"))
        assertEquals(NexusModelFormat.LITERTLM, NexusModelFormatPolicy.detect("gemma.LITERTLM"))
        assertEquals(NexusModelFormat.UNSUPPORTED, NexusModelFormatPolicy.detect("model.task"))
        assertEquals(NexusModelFormat.UNSUPPORTED, NexusModelFormatPolicy.detect("weights.bin"))
    }

    @Test fun onlyKnownContainersCanBeImported() {
        assertTrue(NexusModelFormatPolicy.canImport("model.gguf"))
        assertTrue(NexusModelFormatPolicy.canImport("model.litertlm"))
        assertFalse(NexusModelFormatPolicy.canImport("model.task"))
        assertFalse(NexusModelFormatPolicy.canImport("model.gguf.exe"))
    }

    @Test fun onlyGgufRequiresGgufMetadataReader() {
        assertTrue(NexusModelFormatPolicy.requiresGgufMetadataValidation("model.gguf"))
        assertFalse(NexusModelFormatPolicy.requiresGgufMetadataValidation("model.litertlm"))
    }
}
