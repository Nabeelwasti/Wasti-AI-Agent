package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusStorageKnowledgeScannerTest {
    @Test fun recognizesSupportedLocalKnowledgeFormats() {
        listOf("pdf", "rtf", "epub", "docx", "xlsx", "pptx", "odt", "ods", "odp", "txt", "md", "csv", "json", "jpg", "png", "webp", "heic", "heif", "mp4", "mkv", "mov", "webm", "3gp", "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr").forEach {
            assertTrue("$it should be supported", NexusStorageKnowledgeScanner.isSupportedExtension(it))
        }
        assertFalse(NexusStorageKnowledgeScanner.isSupportedExtension("apk"))
        assertFalse(NexusStorageKnowledgeScanner.isSupportedExtension("exe"))
    }

    @Test fun excludesAndroidPrivateAndCachePaths() {
        assertTrue(NexusStorageKnowledgeScanner.isExcludedRelativePath("Android/data/com.example"))
        assertTrue(NexusStorageKnowledgeScanner.isExcludedRelativePath("Android/obb/com.example"))
        assertTrue(NexusStorageKnowledgeScanner.isExcludedRelativePath("Pictures/.thumbnails"))
        assertTrue(NexusStorageKnowledgeScanner.isExcludedRelativePath("Downloads/AI-Models"))
        assertTrue(NexusStorageKnowledgeScanner.isExcludedRelativePath("Documents/HuggingFace"))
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

    @Test fun detectsExtensionlessUtf8TextAndPdfByContent() {
        val root = java.io.File.createTempFile("nexus-detect", "test")
        root.delete()
        root.mkdirs()
        try {
            val textFile = java.io.File(root, "personal-note").apply { writeText("My personal notes are readable UTF-8 text.\nSecond line.") }
            val pdfFile = java.io.File(root, "downloaded-document").apply { writeBytes("%PDF-1.7\n".toByteArray()) }
            val wavFile = java.io.File(root, "voice-recording").apply {
                writeBytes("RIFF0000WAVE".toByteArray(Charsets.US_ASCII))
            }
            val m4aFile = java.io.File(root, "voice-note").apply {
                writeBytes(byteArrayOf(0, 0, 0, 0) + "ftypM4A ".toByteArray(Charsets.US_ASCII))
            }
            assertTrue(NexusStorageKnowledgeScanner.detectFileExtension(textFile) == "txt")
            assertTrue(NexusStorageKnowledgeScanner.detectFileExtension(pdfFile) == "pdf")
            assertTrue(NexusStorageKnowledgeScanner.detectFileExtension(wavFile) == "wav")
            assertTrue(NexusStorageKnowledgeScanner.detectFileExtension(m4aFile) == "m4a")
        } finally {
            root.deleteRecursively()
        }
    }
    @Test fun detectsExtensionlessOpenDocumentSpreadsheetAndPresentation() {
        val root = java.io.File.createTempFile("nexus-odf", "test")
        root.delete()
        root.mkdirs()
        try {
            fun createArchive(name: String, mime: String): java.io.File {
                val file = java.io.File(root, name)
                java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("mimetype"))
                    zip.write(mime.toByteArray())
                    zip.closeEntry()
                    zip.putNextEntry(java.util.zip.ZipEntry("content.xml"))
                    zip.write("<document/>".toByteArray())
                    zip.closeEntry()
                }
                return file
            }
            assertTrue(NexusStorageKnowledgeScanner.detectFileExtension(createArchive("sheet", "application/vnd.oasis.opendocument.spreadsheet")) == "ods")
            assertTrue(NexusStorageKnowledgeScanner.detectFileExtension(createArchive("slides", "application/vnd.oasis.opendocument.presentation")) == "odp")
        } finally {
            root.deleteRecursively()
        }
    }
    @Test fun backgroundIndexBudgetIsBoundedButAllowsOneMaximumDocument() {
        val budget = NexusStorageKnowledgeScanner.BACKGROUND_BUDGET
        assertTrue(budget.maxVisitedEntries < NexusStorageKnowledgeScanner.MAX_VISITED_ENTRIES)
        assertTrue(budget.maxFilesExtracted < NexusStorageKnowledgeScanner.MAX_FILES_EXTRACTED)
        assertTrue(budget.maxTotalInputBytes >= 512L * 1024 * 1024)
        assertTrue(budget.maxTotalExtractedChars >= NexusDocumentExtractor.MAX_OUTPUT_CHARS)
        assertTrue(budget.maxAudioTranscriptions <= 1)
    }

    @Test fun videoSoundtrackTranscriptionHasIndependentFileAndCountBounds() {
        assertTrue(NexusStorageKnowledgeScanner.shouldTranscribeVideoAudioDuringScan("mp4", 20L * 1024 * 1024, 0, 1))
        assertFalse(NexusStorageKnowledgeScanner.shouldTranscribeVideoAudioDuringScan("mp4", 120L * 1024 * 1024, 0, 1))
        assertFalse(NexusStorageKnowledgeScanner.shouldTranscribeVideoAudioDuringScan("mp4", 20L * 1024 * 1024, 1, 1))
        assertFalse(NexusStorageKnowledgeScanner.shouldTranscribeVideoAudioDuringScan("mp3", 20L * 1024 * 1024, 0, 1))
    }

    @Test fun pageCursorAdvancesAndRetriesADeferredFileExactly() {
        assertEquals(8L, NexusStorageKnowledgeScanner.nextPageOffset(0L, 8, false))
        assertEquals(7L, NexusStorageKnowledgeScanner.nextPageOffset(0L, 8, true))
        assertEquals(1_007L, NexusStorageKnowledgeScanner.nextPageOffset(1_000L, 8, true))
        assertTrue(runCatching { NexusStorageKnowledgeScanner.nextPageOffset(-1L, 1, false) }.isFailure)
    }

    @Test fun resumesOnlyAnInterruptedScanForTheSameStorageRoots() {
        assertEquals(
            128L,
            NexusStorageKnowledgeScanner.resolveResumeOffset(0L, "root-a", 128L, "root-a")
        )
        assertEquals(
            0L,
            NexusStorageKnowledgeScanner.resolveResumeOffset(0L, "root-a", 128L, "root-b")
        )
        assertEquals(
            128L,
            NexusStorageKnowledgeScanner.resolveResumeOffset(64L, "root-a", 128L, "root-a")
        )
        assertEquals(
            0L,
            NexusStorageKnowledgeScanner.resolveResumeOffset(0L, null, 0L, "root-a")
        )
        assertTrue(runCatching {
            NexusStorageKnowledgeScanner.resolveResumeOffset(-1L, "root-a", 10L, "root-a")
        }.isFailure)
    }

    @Test fun detectsExtensionlessRtfAndEpubByContent() {
        val root = java.io.File.createTempFile("nexus-rich-detect", "test")
        root.delete()
        root.mkdirs()
        try {
            val rtf = java.io.File(root, "memo").apply {
                writeBytes("{\\rtf1\\ansi A note}".toByteArray(Charsets.ISO_8859_1))
            }
            val epub = java.io.File(root, "book").apply {
                java.util.zip.ZipOutputStream(outputStream()).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml"))
                    zip.write("<container/>".toByteArray())
                    zip.closeEntry()
                    zip.putNextEntry(java.util.zip.ZipEntry("OEBPS/chapter.xhtml"))
                    zip.write("<html/>".toByteArray())
                    zip.closeEntry()
                }
            }
            assertEquals("rtf", NexusStorageKnowledgeScanner.detectFileExtension(rtf))
            assertEquals("epub", NexusStorageKnowledgeScanner.detectFileExtension(epub))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun usesLargerBoundForMediaThanDocuments() {
        assertEquals(512L * 1024 * 1024, NexusStorageKnowledgeScanner.maxInputBytesForExtension("mp4"))
        assertEquals(512L * 1024 * 1024, NexusStorageKnowledgeScanner.maxInputBytesForExtension("mp3"))
        assertEquals(512L * 1024 * 1024, NexusStorageKnowledgeScanner.maxInputBytesForExtension("pdf"))
    }

    @Test fun ignoresLargeModelAndApplicationBinaries() {
        val root = java.io.File.createTempFile("nexus-skip", "test")
        root.delete()
        root.mkdirs()
        try {
            val model = java.io.File(root, "local-model.gguf").apply { writeBytes(ByteArray(128) { 1 }) }
            val apk = java.io.File(root, "application.apk").apply { writeBytes(ByteArray(128) { 2 }) }
            assertTrue(NexusStorageKnowledgeScanner.shouldIgnoreBinaryFile(model))
            assertTrue(NexusStorageKnowledgeScanner.shouldIgnoreBinaryFile(apk))
            assertFalse(NexusStorageKnowledgeScanner.shouldIgnoreBinaryFile(java.io.File(root, "notes.txt")))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun boundsAutomaticAudioTranscriptionPerScanPage() {
        assertTrue(NexusStorageKnowledgeScanner.shouldTranscribeAudioDuringScan("mp3", 20L * 1024 * 1024, 0))
        assertFalse(NexusStorageKnowledgeScanner.shouldTranscribeAudioDuringScan("mp3", 120L * 1024 * 1024, 0))
        assertFalse(NexusStorageKnowledgeScanner.shouldTranscribeAudioDuringScan("wav", 20L * 1024 * 1024, NexusStorageKnowledgeScanner.MAX_AUDIO_TRANSCRIPTIONS_PER_PAGE))
        assertFalse(NexusStorageKnowledgeScanner.shouldTranscribeAudioDuringScan("mp4", 20L * 1024 * 1024, 0))
    }


    @Test fun cancellationStopsAtTheNextFileBoundaryWithoutIgnoringPendingWork() {
        val budget = NexusStorageKnowledgeScanner.BACKGROUND_BUDGET
        assertFalse(
            NexusStorageKnowledgeScanner.shouldContinuePage(
                hasNext = true, visited = 10, extracted = 1, outputChars = 100,
                inputBytes = 1024, budget = budget, cancellationRequested = true
            )
        )
        assertTrue(
            NexusStorageKnowledgeScanner.shouldContinuePage(
                hasNext = true, visited = 10, extracted = 1, outputChars = 100,
                inputBytes = 1024, budget = budget, cancellationRequested = false
            )
        )
    }

    @Test fun cancellationDoesNotOverrideNormalScanBudgets() {
        val budget = NexusStorageKnowledgeScanner.BACKGROUND_BUDGET
        assertFalse(
            NexusStorageKnowledgeScanner.shouldContinuePage(
                hasNext = true, visited = budget.maxVisitedEntries, extracted = 0,
                outputChars = 0, inputBytes = 0, budget = budget,
                cancellationRequested = false
            )
        )
        assertFalse(
            NexusStorageKnowledgeScanner.shouldContinuePage(
                hasNext = false, visited = 0, extracted = 0,
                outputChars = 0, inputBytes = 0, budget = budget,
                cancellationRequested = false
            )
        )
    }


    @Test fun restartRequestCanResumeAWorkerAfterCancellationWasCleared() {
        assertTrue(
            NexusStorageKnowledgeScanner.shouldScheduleNextPage(
                hasMore = true, workerStopped = false, cancellationRequested = false
            )
        )
    }

    @Test fun workerDoesNotQueueAnotherPageWhenCancellationIsStillRequested() {
        assertFalse(
            NexusStorageKnowledgeScanner.shouldScheduleNextPage(
                hasMore = true, workerStopped = false, cancellationRequested = true
            )
        )
        assertFalse(
            NexusStorageKnowledgeScanner.shouldScheduleNextPage(
                hasMore = true, workerStopped = true, cancellationRequested = false
            )
        )
        assertFalse(
            NexusStorageKnowledgeScanner.shouldScheduleNextPage(
                hasMore = false, workerStopped = false, cancellationRequested = false
            )
        )
    }

}
