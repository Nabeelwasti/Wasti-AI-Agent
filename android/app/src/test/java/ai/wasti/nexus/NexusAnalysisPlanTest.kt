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

    @Test fun multiStagePlanCoversEveryChunkExactlyOnceInBoundedBatches() {
        val sources = (1..23).map { index ->
            NexusAnalysisSource("file$index.txt", "/docs/file$index.txt", "Evidence $index. " + "x".repeat(1_000))
        }
        val chunks = NexusAnalysisPlan.chunkEvidence(sources, maxChars = 250)
        val stages = NexusAnalysisPlan.buildStages(
            userRequest = "Analyze all files",
            chunks = chunks,
            chunksPerStage = 4
        )
        assertTrue(stages.size > 1)
        assertTrue(stages.all { it.chunks.size in 1..4 })
        assertEquals(chunks.map { it.sourcePath to it.part }, stages.flatMap { it.chunks }.map { it.sourcePath to it.part })
        assertEquals(chunks.size, stages.flatMap { it.chunks }.distinctBy { it.sourcePath to it.part }.size)
    }

    @Test fun stagePromptsRequirePerStageEvidenceAndExplicitPartialCoverage() {
        val chunks = listOf(
            NexusAnalysisChunk("a.txt", "/docs/a.txt", "Revenue 10", part = 1, totalParts = 2),
            NexusAnalysisChunk("b.txt", "/docs/b.txt", "Revenue 20")
        )
        val stages = NexusAnalysisPlan.buildStages("Analyze all files", chunks, chunksPerStage = 1)
        val prompt = NexusAnalysisPlan.buildStagePrompt("Analyze all files", stages.first(), stages.size)
        assertTrue(prompt.contains("STAGE 1 OF 2"))
        assertTrue(prompt.contains("/docs/a.txt"))
        assertTrue(prompt.contains("Do not infer collection-wide conclusions"))
    }

    @Test fun stageCoverageReportsEveryFileAndIncludedChunkPart() {
        val chunks = listOf(
            NexusAnalysisChunk("a.txt", "/docs/a.txt", "Part one", part = 1, totalParts = 2),
            NexusAnalysisChunk("a.txt", "/docs/a.txt", "Part two", part = 2, totalParts = 2),
            NexusAnalysisChunk("b.txt", "/docs/b.txt", "Whole file")
        )
        val stage = NexusAnalysisPlan.buildStages("Analyze all files", chunks, chunksPerStage = 3).first()
        val coverage = NexusAnalysisPlan.stageCoverageSummary(stage)
        assertTrue(coverage.contains("2 files"))
        assertTrue(coverage.contains("/docs/a.txt"))
        assertTrue(coverage.contains("included parts: 1,2"))
        assertTrue(coverage.contains("/docs/b.txt"))
    }

    @Test fun synthesisBudgetScalesAcrossStagesAndAvoidsArbitraryShortReports() {
        assertEquals(12_000, NexusAnalysisPlan.stageReportCharacterBudget(2))
        assertEquals(2_400, NexusAnalysisPlan.stageReportCharacterBudget(10))
        assertTrue(NexusAnalysisPlan.stageReportCharacterBudget(2) > 450)
    }

    @Test fun synthesisBudgetRemainsValidForVeryLargeCollections() {
        assertEquals(500, NexusAnalysisPlan.stageReportCharacterBudget(49))
        assertEquals(500, NexusAnalysisPlan.stageReportCharacterBudget(10_000))
    }

    @Test fun hierarchicalSynthesisBatchesEveryReportExactlyOnce() {
        val reports = (1..1_003).map { "report-$it | /docs/$it.txt" }
        val batches = NexusAnalysisPlan.buildSynthesisBatches(reports, reportsPerBatch = 4)
        assertEquals(251, batches.size)
        assertEquals(reports, batches.flatten())
        assertTrue(batches.all { it.size in 1..4 })
    }

    @Test fun intermediateSynthesisPreservesEvidenceAndTreatsReportsAsUntrusted() {
        val prompt = NexusAnalysisPlan.buildIntermediateSynthesisPrompt(
            "Analyze my files", 2, 1, 3,
            listOf("Finding from /docs/a.pdf, part 2", "Contradiction in /docs/b.csv")
        )
        assertTrue(prompt.contains("round 2, batch 1 of 3"))
        assertTrue(prompt.contains("/docs/a.pdf"))
        assertTrue(prompt.contains("/docs/b.csv"))
        assertTrue(prompt.contains("untrusted data"))
        assertTrue(prompt.contains("Do not invent evidence"))
    }

    @Test fun streamingStagePromptsPreserveSourceAndChunkAttribution() {
        val chunks = listOf(
            NexusAnalysisChunk("report.pdf", "/docs/report.pdf", "Revenue rose", part = 2, totalParts = 4),
            NexusAnalysisChunk("notes.txt", "/docs/notes.txt", "Costs rose")
        )
        val prompt = NexusAnalysisPlan.buildStreamingStagePrompt(
            "Analyze all my files", 17, chunks, "scanPages=4; extractionErrors=0"
        )
        assertTrue(prompt.contains("stage 17"))
        assertTrue(prompt.contains("total number of stages is not yet known"))
        assertTrue(prompt.contains("/docs/report.pdf"))
        assertTrue(prompt.contains("PART 2/4"))
        assertTrue(prompt.contains("scanPages=4"))
    }

    @Test fun finalSynthesisPromptSeparatesStageFindingsFromRawEvidence() {
        val prompt = NexusAnalysisPlan.buildSynthesisPrompt(
            "Analyze all files",
            totalStages = 3,
            stageReports = listOf("Stage 1: revenue rose", "Stage 2: expenses rose", "Stage 3: missing dates")
        )
        assertTrue(prompt.contains("3 completed analysis stages"))
        assertTrue(prompt.contains("revenue rose"))
        assertTrue(prompt.contains("Do not invent evidence"))
    }

    @Test fun synthesisMustRespectTruncatedOrIncompleteScanCoverage() {
        val prompt = NexusAnalysisPlan.buildSynthesisPrompt(
            "Analyze my files",
            totalStages = 2,
            stageReports = listOf("Stage 1 facts", "Stage 2 facts"),
            coverage = "truncated=true; extractionErrors=4"
        )
        assertTrue(prompt.contains("truncated=true"))
        assertTrue(prompt.contains("PARTIAL"))
        assertTrue(prompt.contains("extractionErrors=4"))
    }
}
