package ai.wasti.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusStorageKnowledgeScannerTest {
    @Test fun recognizesSupportedLocalKnowledgeFormats() {
        listOf("pdf", "docx", "xlsx", "pptx", "odt", "ods", "odp", "txt", "md", "csv", "json", "jpg", "png", "webp", "heic", "heif").forEach {
            assertTrue("$it should be supported", NexusStorageKnowledgeScanner.isSupportedExtension(it))
        }
        assertFalse(NexusStorageKnowledgeScanner.isSupportedExtension("apk"))
        assertFalse(NexusStorageKnowledgeScanner.isSupportedExtension("exe"))
    }

    @Test fun excludesAndroidPrivateAndCachePaths() {
        assertTrue(NexusStorageKnowledgeScanner.isExcludedRelativePath("Android/data/com.example"))
        assertTrue(NexusStorageKnowledgeScanner.isExcludedRelativePath("Android/obb/com.example"))
        assertTrue(NexusStorageKnowledgeScanner.isExcludedRelativePath("Pictures/.thumbnails"))
        assertFalse(NexusStorageKnowledgeScanner.isExcludedRelativePath("Documents/Work"))
    }
}
