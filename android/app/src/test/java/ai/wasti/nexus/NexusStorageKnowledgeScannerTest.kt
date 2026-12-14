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
    @Test fun visitsPersonalFoldersBeforeOtherTopLevelTrees() {
        val root = java.io.File.createTempFile("nexus-scan", "test")
        root.delete()
        root.mkdirs()
        try {
            val documents = java.io.File(root, "Documents").apply { mkdirs() }
            java.io.File(documents, "profile.txt").writeText("profile")
            val other = java.io.File(root, "ZOther").apply { mkdirs() }
            java.io.File(other, "misc.bin").writeBytes(byteArrayOf(1, 2, 3))

            val visited = NexusStorageKnowledgeScanner.walkStorageEntries(root).toList()
            val personalIndex = visited.indexOfFirst { it.name == "profile.txt" }
            val otherIndex = visited.indexOfFirst { it.name == "ZOther" }

            assertTrue("Documents content should be visited before unrelated root trees", personalIndex >= 0 && personalIndex < otherIndex)
        } finally {
            root.deleteRecursively()
        }
    }

}
