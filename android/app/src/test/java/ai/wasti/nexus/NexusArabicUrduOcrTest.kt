package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusArabicUrduOcrTest {
    @Test
    fun optionalArabicUrduModelsHavePinnedBoundedManifests() {
        val models = NexusArabicUrduOcr.modelDescriptors
        assertEquals(setOf("ara", "urd"), models.map { it.languageCode }.toSet())
        models.forEach { model ->
            assertTrue("Model size must be positive and bounded", model.expectedBytes in 1L..2_000_000L)
            assertTrue("Model SHA-256 must be a full lowercase digest", model.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue("Model download must use HTTPS", model.downloadUrl.startsWith("https://"))
            assertTrue("Model must come from the pinned official tessdata_fast path",
                model.downloadUrl.startsWith("https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/"))
            assertTrue(model.downloadUrl.endsWith("/${model.languageCode}.traineddata"))
        }
    }

    @Test
    fun bundledOcrCoverageListsEveryConfiguredMlKitScript() {
        assertEquals(
            setOf("Latin", "Chinese", "Devanagari", "Japanese", "Korean", "Arabic", "Urdu"),
            NexusDocumentExtractor.offlineOcrScriptLabels().toSet()
        )
    }
}
