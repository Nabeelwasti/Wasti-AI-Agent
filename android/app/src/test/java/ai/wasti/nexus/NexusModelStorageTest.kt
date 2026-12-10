package ai.wasti.nexus

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusModelStorageTest {
    @Test
    fun onlyCompleteSizedGgufFilesAreRecognized() {
        val directory = java.nio.file.Files.createTempDirectory("nexus-model-storage-test").toFile()
        try {
            val valid = File(directory, "qwen.gguf").apply { writeBytes(ByteArray(1024 * 1024 + 1)) }
            val wrongType = File(directory, "notes.txt").apply { writeBytes(ByteArray(1024 * 1024 + 1)) }
            val tooSmall = File(directory, "partial.gguf").apply { writeBytes(ByteArray(1024)) }

            assertTrue(NexusModelStorage.isUsableGguf(valid))
            assertFalse(NexusModelStorage.isUsableGguf(wrongType))
            assertFalse(NexusModelStorage.isUsableGguf(tooSmall))
        } finally {
            directory.deleteRecursively()
        }
    }
}
