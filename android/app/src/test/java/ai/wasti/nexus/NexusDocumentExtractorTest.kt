package ai.wasti.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDocumentExtractorTest {
    @Test fun offlineOcrAdvertisesSupportedScriptModels() {
        assertEquals(
            listOf("Latin", "Chinese", "Devanagari", "Japanese", "Korean", "Arabic", "Urdu"),
            NexusDocumentExtractor.offlineOcrScriptLabels()
        )
    }

    @Test fun arabicAndUrduModelsUsePinnedOfficialTessdataFastBlobs() {
        val models = NexusArabicUrduOcr.modelDescriptors
        assertEquals(setOf("ara", "urd"), models.map { it.languageCode }.toSet())
        assertTrue(models.all { it.expectedBytes in 1_000_000L..2_000_000L })
        assertEquals("e3206d3dc87fd50c24a0fb9f01838615911d25168f4e64415244b67d2bb3e729", models.single { it.languageCode == "ara" }.sha256)
        assertEquals("62e8250ce2a994106e313a82e26a516a39e2cf159d0ce3c5b5008387fd0d555f", models.single { it.languageCode == "urd" }.sha256)
        assertTrue(models.all { it.sha256.matches(Regex("[a-f0-9]{64}")) })
        assertTrue(models.all { it.downloadUrl.startsWith("https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/") })
    }

    @Test fun extractsWordAndSpreadsheetTextWithoutExternalEntities() {
        val xml = """<?xml version="1.0"?><root><w:p xmlns:w="urn:w"><w:r><w:t>Hello world</w:t></w:r></w:p><c><v>42</v></c></root>"""
        val text = NexusDocumentExtractor.extractOfficeXmlText(xml.toByteArray())
        assertTrue(text.contains("Hello world"))
        assertTrue(text.contains("42"))
    }

    @Test fun rejectsDoctypeAndExternalEntityDeclarations() {
        val xml = """<!DOCTYPE root [<!ENTITY x SYSTEM "file:///etc/passwd">]><root>&x;</root>"""
        val result = runCatching { NexusDocumentExtractor.extractOfficeXmlText(xml.toByteArray()) }
        assertTrue(result.isFailure)
    }

    @Test fun pdfFileBackedInputBudgetSupportsLargeDocuments() {
        assertEquals(512 * 1024 * 1024, NexusDocumentExtractor.MAX_PDF_INPUT_BYTES)
    }

    @Test fun pdfPagePlanningCoversEveryPageWithinTheDocumentSafetyCeiling() {
        assertEquals(1, NexusDocumentExtractor.pdfPageLimit(1))
        assertEquals(5_000, NexusDocumentExtractor.pdfPageLimit(5_000))
        assertTrue(runCatching { NexusDocumentExtractor.pdfPageLimit(5_001) }.isFailure)
    }

    @Test fun videoSamplingIsEvenlySpacedAndBounded() {
        assertEquals(listOf(0L), NexusDocumentExtractor.videoSampleTimestampsMs(0L))
        assertEquals(listOf(0L, 5_000L, 10_000L), NexusDocumentExtractor.videoSampleTimestampsMs(10_000L))
        val duration = 10L * 60L * 60L * 1000L
        val longVideo = NexusDocumentExtractor.videoSampleTimestampsMs(duration)
        assertEquals(12, longVideo.size)
        assertEquals(0L, longVideo.first())
        assertEquals(duration, longVideo.last())
        assertTrue(longVideo.zipWithNext().all { (a, b) -> b > a })
    }

    @Test fun videoTimestampsAreFormattedWithMillisecondPrecision() {
        assertEquals("01:02:03.456", NexusDocumentExtractor.formatVideoTimestamp(3_723_456L))
    }

    @Test fun videoSamplingRejectsInvalidBounds() {
        assertTrue(runCatching { NexusDocumentExtractor.videoSampleTimestampsMs(-1L) }.isFailure)
        assertTrue(runCatching { NexusDocumentExtractor.videoSampleTimestampsMs(1L, 13) }.isFailure)
    }
    @Test fun extractsRtfParagraphsUnicodeAndSkipsMetadataGroups() {
        val rtf = """{\rtf1\ansi{\fonttbl{\f0 Arial;}} Hello\par world\tab done \u9731?}"""
        val text = NexusDocumentExtractor.extractRtfText(rtf.toByteArray(Charsets.ISO_8859_1))
        assertTrue(text.contains("Hello"))
        assertTrue(text.contains("world"))
        assertTrue(text.contains("done"))
        assertTrue(text.contains("☃"))
        assertTrue(!text.contains("Arial"))
    }

    @Test fun stripsActiveHtmlAndDecodesEpubTextEntities() {
        val text = NexusDocumentExtractor.htmlToPlainText(
            "<html><script>ignore me</script><body><h1>Book &amp; Notes</h1><p>Page &#49; &quot;ready&quot;</p></body></html>"
        )
        assertTrue(text.contains("Book & Notes"))
        assertTrue(text.contains("Page 1"))
        assertTrue(text.contains("\"ready\""))
        assertTrue(!text.contains("ignore me"))
    }

    @Test fun extractsEpubXhtmlFromBoundedArchive() {
        val bytes = java.io.ByteArrayOutputStream().use { output ->
            java.util.zip.ZipOutputStream(output).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml"))
                zip.write("<container/>".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("OEBPS/chapter.xhtml"))
                zip.write("<html><body><h1>Chapter One</h1><p>Evidence from the book.</p></body></html>".toByteArray())
                zip.closeEntry()
            }
            output.toByteArray()
        }
        val text = NexusDocumentExtractor.extractEpub(bytes)
        assertTrue(text.contains("Chapter One"))
        assertTrue(text.contains("Evidence from the book"))
    }

    @Test fun outputIsBounded() {
        val xml = "<root><t>" + "x".repeat(250_000) + "</t></root>"
        assertEquals(NexusDocumentExtractor.MAX_OUTPUT_CHARS, NexusDocumentExtractor.extractOfficeXmlText(xml.toByteArray()).length)
    }
}
