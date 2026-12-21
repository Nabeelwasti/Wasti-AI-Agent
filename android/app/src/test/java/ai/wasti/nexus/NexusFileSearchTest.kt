package ai.wasti.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NexusFileSearchTest {
    @Test fun extractsOnlyMeaningfulStudyTermsFromNaturalLanguageLatestRequest() {
        val terms = NexusFileSearch.queryTerms("Find 3 latest files about my study in this phone's local internal storage")
        assertTrue(terms.contains("study"))
        assertEquals(3, NexusFileSearch.requestedResultLimit("Find 3 latest files about my study"))
        assertTrue(NexusFileSearch.wantsLatest("Find 3 latest files about my study"))
    }

    @Test fun latestIntentIsRecognizedWithoutChangingOrdinaryRelevanceSearch() {
        assertTrue(NexusFileSearch.wantsLatest("show the newest study notes"))
        assertFalse(NexusFileSearch.wantsLatest("find my study notes"))
        assertEquals(10, NexusFileSearch.requestedResultLimit("find study notes"))
    }

    @Test fun studySearchExpandsToCommonAcademicFileVocabulary() {
        val terms = NexusFileSearch.queryTerms("Find 3 latest files about my study in this phone's local internal storage")
        assertTrue(terms.contains("study"))
        assertTrue(terms.contains("notes"))
        assertTrue(terms.contains("assignment"))
        assertTrue(terms.contains("exam"))
    }

    @Test fun occurrenceScoringIsBoundedWithoutAllocatingWindowLists() {
        assertEquals(3, NexusFileSearch.countOccurrences("study study study study", "study", 3))
        assertEquals(0, NexusFileSearch.countOccurrences("nothing here", "study"))
        assertEquals(0, NexusFileSearch.countOccurrences("anything", ""))
    }

    @Test fun userFacingResultsIncludeExactPathAndModificationDate() {
        val hit = NexusFileHit("IDT Notes.pdf", "/storage/emulated/0/Documents/IDT Notes.pdf", "application/pdf", 2048, 1_700_000_000_000, "")
        val output = NexusFileSearch.formatForUser("Find latest study files", listOf(hit))
        assertTrue(output.contains("IDT Notes.pdf"))
        assertTrue(output.contains("/storage/emulated/0/Documents/IDT Notes.pdf"))
        assertTrue(output.contains("Modified:"))
        assertTrue(output.contains("not a full analysis"))
    }

    @Test fun detectsPersonalFileRequestsWithoutGenericFileNouns() {
        assertTrue(NexusFileSearch.isSearchRequest("Find my CV"))
        assertTrue(NexusFileSearch.isSearchRequest("Locate my passport"))
        assertTrue(NexusFileSearch.isSearchRequest("Show my latest payslip"))
        assertTrue(NexusFileSearch.isSearchRequest("Where is my bank statement"))
        assertFalse(NexusFileSearch.isSearchRequest("Find a better way to study"))
        assertFalse(NexusFileSearch.isSearchRequest("Find a better way to study photosynthesis"))
    }

    @Test fun ownerSearchEvidenceAsksTheModelToWriteACitedBiographyNotAFileList() {
        val prompt = "Tell me about the owner of this phone"
        val hit = NexusFileHit(
            "profile.txt", "/storage/emulated/0/Documents/profile.txt", "text/plain",
            100L, 1L, "I am studying instructional design and technology."
        )
        val result = NexusFileSearch.formatForModel(prompt, listOf(hit))
        assertTrue(result.contains("coherent, informative profile"))
        assertTrue(result.contains("natural biography"))
        assertTrue(result.contains("source filename"))
        assertTrue(result.contains("Do not infer sensitive attributes"))
    }

    @Test fun identifiesDeepAnalysisIntentsSeparatelyFromSimpleFileLookup() {
        assertTrue(NexusFileSearch.wantsDeepAnalysis("Analyze my CV"))
        assertTrue(NexusFileSearch.wantsDeepAnalysis("Analyze this PDF"))
        assertTrue(NexusFileSearch.wantsDeepAnalysis("Compare my last two payslips"))
        assertTrue(NexusFileSearch.wantsDeepAnalysis("What does my bank statement say?"))
        assertFalse(NexusFileSearch.wantsDeepAnalysis("Find my CV"))
    }

    @Test fun selectsARelevantBoundedExcerptAroundTheSearchTerms() {
        val text = "opening text ".repeat(200) + "PAYROLL TOTAL 54000 " + "closing text ".repeat(200)
        val excerpt = NexusFileSearch.selectRelevantExcerpt(text, listOf("payroll"), 200)
        assertTrue(excerpt.contains("PAYROLL TOTAL 54000"))
        assertTrue(excerpt.length <= 200)
        assertFalse(excerpt.startsWith("opening text opening text"))
    }

    @Test fun detectsTargetedReadAnalyzeAndCompareRequestsForPersonalFiles() {
        assertTrue(NexusFileSearch.isSearchRequest("Analyze my CV"))
        assertTrue(NexusFileSearch.isSearchRequest("Analyze this PDF"))
        assertTrue(NexusFileSearch.isSearchRequest("Read my employment contract"))
        assertTrue(NexusFileSearch.isSearchRequest("Compare my last two payslips"))
        assertTrue(NexusFileSearch.isSearchRequest("What does my bank statement say?"))
        assertTrue(NexusFileSearch.isSearchRequest("Summarize my latest invoice"))
        assertFalse(NexusFileSearch.isSearchRequest("Explain how photosynthesis works"))
    }

    @Test fun understandsWordNumberResultLimitsAndIgnoresIntentVerbsAsSearchTerms() {
        assertEquals(2, NexusFileSearch.requestedResultLimit("Compare my last two payslips"))
        val terms = NexusFileSearch.queryTerms("Compare my last two payslips")
        assertFalse(terms.contains("compare"))
        assertFalse(terms.contains("two"))
        assertTrue(terms.contains("salary"))
    }

    @Test fun expandsCommonPersonalDocumentSynonymsForRetrieval() {
        val cvTerms = NexusFileSearch.queryTerms("Find my CV")
        assertTrue(cvTerms.contains("resume"))
        assertTrue(cvTerms.contains("curriculum"))
        val payslipTerms = NexusFileSearch.queryTerms("Find my payslip")
        assertTrue(payslipTerms.contains("salary"))
        assertTrue(payslipTerms.contains("payroll"))
        val invoiceTerms = NexusFileSearch.queryTerms("Search my invoice")
        assertTrue(invoiceTerms.contains("bill"))
        assertTrue(invoiceTerms.contains("receipt"))
    }

    @Test fun removesRelativeDateWordsFromContentSearchTerms() {
        val terms = NexusFileSearch.queryTerms("Find the latest files from last week about my study")
        assertFalse(terms.contains("week"))
        assertFalse(terms.contains("latest"))
        assertTrue(terms.contains("study"))
    }

    @Test fun ownerAndPersonalBiographyQuestionsTriggerEvidenceRetrieval() {
        assertTrue(NexusFileSearch.isSearchRequest("Tell me about the owner of this phone"))
        assertTrue(NexusFileSearch.isSearchRequest("Who owns this phone?"))
        assertTrue(NexusFileSearch.isSearchRequest("Write my complete biography from files on this device"))
        assertTrue(NexusFileSearch.isSearchRequest("Describe my personal background"))
        assertFalse(NexusFileSearch.isSearchRequest("Who created the Android operating system?"))
    }

    @Test fun ownerQuestionsExpandToProfileAndBiographyVocabulary() {
        val terms = NexusFileSearch.queryTerms("Tell me about the owner of this phone")
        assertTrue(terms.contains("owner"))
        assertTrue(terms.contains("profile"))
        assertTrue(terms.contains("biography"))
        assertTrue(terms.contains("resume"))
        assertTrue(NexusFileSearch.wantsDeepAnalysis("Tell me about the owner of this phone"))
    }

    @Test fun detectsNaturalLanguageFileSearchRequests() {
        assertTrue(NexusFileSearch.isSearchRequest("Find my passport photo"))
        assertTrue(NexusFileSearch.isSearchRequest("Search for the salary spreadsheet"))
        assertTrue(NexusFileSearch.isSearchRequest("Where is my downloaded PDF?"))
    }

    @Test fun mapsRichDocumentAndMediaExtensionsToOpenableMimeTypes() {
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", NexusFileSearch.mimeFor("docx"))
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", NexusFileSearch.mimeFor("xlsx"))
        assertEquals("application/vnd.openxmlformats-officedocument.presentationml.presentation", NexusFileSearch.mimeFor("pptx"))
        assertEquals("audio/mpeg", NexusFileSearch.mimeFor("mp3"))
        assertEquals("video/mp4", NexusFileSearch.mimeFor("mp4"))
    }

    @Test fun remoteFileContextRequiresExplicitOptInEvenForAutoFallback() {
        assertFalse(NexusFileSearch.maySendFileContextRemotely(true, false))
        assertTrue(NexusFileSearch.maySendFileContextRemotely(true, true))
        assertTrue(NexusFileSearch.maySendFileContextRemotely(false, false))
    }

    @Test fun doesNotMisclassifyOrdinaryConversationAsFileSearch() {
        assertFalse(NexusFileSearch.isSearchRequest("Find a better way to organize my day"))
        assertFalse(NexusFileSearch.isSearchRequest("Explain how photosynthesis works"))
        assertFalse(NexusFileSearch.isSearchRequest("Search the internet for AI news"))
    }

    @Test fun fileContextLabelsUntrustedContentAndDoesNotClaimFullExtraction() {
        val hit = NexusFileHit(
            name = "salary.csv",
            path = "/storage/emulated/0/Download/salary.csv",
            mime = "text/csv",
            sizeBytes = 1024,
            modifiedAt = 1_700_000_000_000,
            excerpt = "Department,Salary\\nPrinting,50000"
        )
        val context = NexusFileSearch.formatForModel("Find salary spreadsheet", listOf(hit))
        assertTrue(context.contains("untrusted evidence"))
        assertTrue(context.contains("salary.csv"))
        assertTrue(context.contains("not the complete file"))
        assertTrue(context.contains("Best matches, ranked"))
        assertTrue(context.contains("metadata-only"))
        assertTrue(context.contains("Printing,50000"))
    }

    @Test fun canonicalPathGuardRejectsFilesOutsideSharedStorageRoot() {
        val parent = Files.createTempDirectory("nexus-file-search").toFile()
        val root = File(parent, "shared").apply { mkdirs() }
        val inside = File(root, "notes.txt").apply { writeText("private note") }
        val outside = File(parent, "outside.txt").apply { writeText("must not be read") }
        try {
            assertTrue(NexusFileSearch.isWithinRoot(root, inside))
            assertFalse(NexusFileSearch.isWithinRoot(root, outside))
            val link = File(root, "outside-link.txt")
            try {
                Files.createSymbolicLink(link.toPath(), outside.toPath())
                assertFalse(NexusFileSearch.isWithinRoot(root, link))
            } catch (_: UnsupportedOperationException) {
                // Symlink creation is unavailable on some CI hosts.
            } catch (_: java.io.IOException) {
                // Filesystem permissions may disable symlink creation.
            }
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test fun boundedTextReaderRejectsFilesThatExceedTheReadLimit() {
        val directory = Files.createTempDirectory("nexus-bounded-read").toFile()
        val valid = File(directory, "valid.txt").apply { writeText("safe text") }
        val oversized = File(directory, "oversized.txt").apply {
            writeBytes(ByteArray(4 * 1024 * 1024 + 1) { 'x'.code.toByte() })
        }
        try {
            assertEquals("safe text", NexusFileSearch.readTextBounded(valid)?.first)
            assertEquals(9, NexusFileSearch.readTextBounded(valid)?.second)
            assertEquals(null, NexusFileSearch.readTextBounded(oversized))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun emptyResultsAreExplicit() {
        val context = NexusFileSearch.formatForModel("Find missing file", emptyList())
        assertTrue(context.contains("No matching supported files"))
    }

    @Test fun sharedStoragePermissionIsRequestedOnlyForFileSearchWhenMissing() {
        assertTrue(NexusRuntimePolicy.shouldRequestSharedStorageAccess(true, false))
        assertFalse(NexusRuntimePolicy.shouldRequestSharedStorageAccess(true, true))
        assertFalse(NexusRuntimePolicy.shouldRequestSharedStorageAccess(false, false))
    }

    @Test fun validatesFilesAgainstAnyReadableStorageVolume() {
        val first = Files.createTempDirectory("nexus-primary").toFile()
        val second = Files.createTempDirectory("nexus-sdcard").toFile()
        try {
            val fileOnSecondVolume = File(second, "notes.txt").apply { writeText("secondary storage") }
            assertTrue(NexusFileSearch.isWithinAnyRoot(listOf(first, second), fileOnSecondVolume))
            assertFalse(NexusFileSearch.isWithinAnyRoot(listOf(first), fileOnSecondVolume))
        } finally {
            first.deleteRecursively()
            second.deleteRecursively()
        }
    }

}
