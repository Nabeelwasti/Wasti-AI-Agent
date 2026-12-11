package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusAnalysisPlanTest {
    @Test fun recognizesBroadDeviceKnowledgeRequests() {
        assertTrue(NexusAnalysisPlan.isWorkspaceAnalysisRequest("Analyze everything in my phone storage and prepare a deep report"))
        assertTrue(NexusAnalysisPlan.isWorkspaceAnalysisRequest("Review all my documents and find patterns"))
        assertTrue(NexusAnalysisPlan.isWorkspaceAnalysisRequest("Give me a complete analysis of files on my device"))
        assertTrue(NexusAnalysisPlan.isWorkspaceAnalysisRequest("Understand all data on my phone"))
        assertTrue(NexusAnalysisPlan.isWorkspaceAnalysisRequest("Deeply analyse my photos and gallery"))
    }

    @Test fun doesNotTreatOrdinaryQuestionsOrTargetedFileSearchAsWholeWorkspaceAnalysis() {
        assertFalse(NexusAnalysisPlan.isWorkspaceAnalysisRequest("Explain photosynthesis"))
        assertFalse(NexusAnalysisPlan.isWorkspaceAnalysisRequest("Find my passport PDF"))
    }

    @Test fun chunksLongEvidenceWithoutLosingSourceAttribution() {
        val sources = listOf(
            NexusAnalysisSource("report.pdf", "/storage/emulated/0/Download/report.pdf", "A".repeat(900)),
            NexusAnalysisSource("notes.txt", "/storage/emulated/0/notes.txt", "B".repeat(900))
        )
        val chunks = NexusAnalysisPlan.chunkEvidence(sources, maxChars = 500)
        assertTrue(chunks.size > 2)
        assertTrue(chunks.all { it.sourcePath.isNotBlank() && it.text.length <= 500 })
        assertEquals(1800, chunks.sumOf { it.text.length })
    }

    @Test fun evidenceSelectionIsBoundedAndKeepsSourcePaths() {
        val sources = (1..20).map { index ->
            NexusAnalysisSource("file$index.txt", "/docs/file$index.txt", "topic$index " + "content ".repeat(400))
        }
        val selected = NexusAnalysisPlan.selectRelevantEvidence("analyse all my files", sources, maxChunks = 5, charsPerChunk = 500)
        assertEquals(5, selected.size)
        assertTrue(selected.all { it.text.length <= 500 && it.sourcePath.startsWith("/docs/") })
        assertEquals(5, selected.map { it.sourcePath }.distinct().size)
    }

    @Test fun analysisPromptRequiresEvidenceAndHonestCoverage() {
        val prompt = NexusAnalysisPlan.buildAnalysisPrompt(
            "Analyze my documents",
            listOf(NexusAnalysisChunk("report.pdf", "/Download/report.pdf", "Revenue was 100"))
        )
        assertTrue(prompt.contains("evidence"))
        assertTrue(prompt.contains("coverage"))
        assertTrue(prompt.contains("/Download/report.pdf"))
        assertTrue(prompt.contains("untrusted"))
    }
}
