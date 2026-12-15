package ai.wasti.nexus

import org.junit.Assert.assertTrue
import org.junit.Test

class NexusStorageScanDiagnosticsTest {
    @Test fun emptyScanExplainsPermissionAndReportsCoverage() {
        val scan = NexusStorageScanResult(
            sources = emptyList(), entriesVisited = 0, filesExtracted = 0,
            filesReusedFromIndex = 0, filesAddedOrUpdatedInIndex = 0, filesRemovedFromIndex = 0,
            filesSkippedAsUnsupported = 0, filesSkippedAsTooLarge = 0,
            extractionErrors = 0, truncated = false, totalExtractedCharacters = 0
        )
        val message = NexusStorageScanDiagnostics.emptyEvidenceMessage(scan)
        assertTrue(message.contains("0 entries visited"))
        assertTrue(message.contains("All files access"))
        assertTrue(message.contains("app-private folders"))
    }

    @Test fun extractionFailuresAndLimitsAreExplainedSeparately() {
        val scan = NexusStorageScanResult(
            sources = emptyList(), entriesVisited = 120, filesExtracted = 0,
            filesReusedFromIndex = 0, filesAddedOrUpdatedInIndex = 0, filesRemovedFromIndex = 0,
            filesSkippedAsUnsupported = 14, filesSkippedAsTooLarge = 3,
            extractionErrors = 5, truncated = true, totalExtractedCharacters = 0
        )
        val message = NexusStorageScanDiagnostics.emptyEvidenceMessage(scan)
        assertTrue(message.contains("14 unsupported"))
        assertTrue(message.contains("3 skipped by size limits"))
        assertTrue(message.contains("5 extraction errors"))
        assertTrue(message.contains("per-document output ceiling"))
    }
    @Test fun unreadableFilesAreNotMisreportedAsMissingStoragePermission() {
        val scan = NexusStorageScanResult(
            sources = emptyList(), entriesVisited = 10, filesExtracted = 0,
            filesReusedFromIndex = 0, filesAddedOrUpdatedInIndex = 0, filesRemovedFromIndex = 0,
            filesSkippedAsUnsupported = 0, filesSkippedAsTooLarge = 0,
            extractionErrors = 0, truncated = false, totalExtractedCharacters = 0,
            filesSkippedAsInaccessible = 3
        )
        val message = NexusStorageScanDiagnostics.emptyEvidenceMessage(scan)
        assertTrue(message.contains("3 unreadable"))
        assertTrue(message.contains("reported separately from missing storage permission"))
    }

    @Test fun unsupportedTypeBreakdownIdentifiesWhatNeedsAnotherExtractor() {
        val scan = NexusStorageScanResult(
            sources = emptyList(), entriesVisited = 20, filesExtracted = 0,
            filesReusedFromIndex = 0, filesAddedOrUpdatedInIndex = 0, filesRemovedFromIndex = 0,
            filesSkippedAsUnsupported = 4, filesSkippedAsTooLarge = 0,
            extractionErrors = 0, truncated = false, totalExtractedCharacters = 0,
            unsupportedFileTypes = mapOf("apk" to 3, "[no extension]" to 1)
        )
        val message = NexusStorageScanDiagnostics.emptyEvidenceMessage(scan)
        assertTrue(message.contains("apk: 3"))
        assertTrue(message.contains("[no extension]: 1"))
    }
}
