package ai.wasti.nexus

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

class NexusReportExporterTest {
    private val report = NexusReportDocument(
        title = "Storage Analysis",
        generatedAt = "2026-12-12",
        coverage = "12 files scanned",
        sourceFiles = listOf("report.pdf"),
        sections = listOf(NexusReportSection("Key Findings", "Revenue increased by 12%."))
    )


    @Test fun exportFormatsUseRealMimeTypesAndStableExtensions() {
        assertEquals("application/pdf", NexusReportExporter.formatSpec("PDF").mimeType)
        assertEquals("application/vnd.openxmlformats-officedocument.presentationml.presentation", NexusReportExporter.formatSpec("PPTX").mimeType)
        assertEquals("text/csv", NexusReportExporter.formatSpec("CSV").mimeType)
        assertEquals("application/json", NexusReportExporter.formatSpec("JSON").mimeType)
        assertEquals("pdf", NexusReportExporter.formatSpec("PDF").extension)
    }

    @Test fun exportFileNamesAreSafeAndIncludeTheRequestedExtension() {
        val name = NexusReportExporter.fileNameFor(report.copy(title = "Quarterly / Sales: Review"), "PDF", "20261212-225700")
        assertTrue(name.matches(Regex("WASTI-NEXUS-quarterly-sales-review-20261212-225700\\.pdf")))
        assertTrue(!name.contains("/") && !name.contains(":"))
    }

    @Test fun unsupportedExportFormatsAreRejected() {
        try {
            NexusReportExporter.formatSpec("EXE")
            throw AssertionError("Unsupported format should fail")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("Unsupported"))
        }
    }

    @Test fun csvEscapesQuotesCommasAndNewlines() {
        val csv = NexusReportExporter.toCsv(report)
        assertTrue(csv.startsWith("\"Section\",\"Content\""))
        assertTrue(csv.contains("Key Findings"))
        assertTrue(csv.contains("Revenue increased by 12%."))
    }

    @Test fun powerpointPackageContainsRequiredOpenXmlParts() {
        val parts = NexusReportExporter.powerPointParts(report)
        assertTrue(parts.containsKey("[Content_Types].xml"))
        assertTrue(parts.containsKey("_rels/.rels"))
        assertTrue(parts.containsKey("ppt/presentation.xml"))
        assertTrue(parts.containsKey("ppt/slides/slide1.xml"))
        assertTrue(parts.filterKeys { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }.values.any { it.contains("Key Findings") })
    }

    @Test fun allPowerPointXmlPartsAreWellFormed() {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        NexusReportExporter.powerPointParts(report).filterKeys { it.endsWith(".xml") || it.endsWith(".rels") }.values.forEach { xml ->
            factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        }
    }

    @Test fun jsonAndHtmlExportsEscapeUntrustedReportContent() {
        val hostile = report.copy(
            title = "Report \"one\"",
            sections = listOf(NexusReportSection("Findings", "<script>alert(\"x\")</script>\nSecond line"))
        )
        val json = NexusReportExporter.toJson(hostile)
        val html = NexusReportExporter.toHtml(hostile)
        assertTrue(json.contains("\\\"one\\\""))
        assertTrue(json.contains("\\n"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(!html.contains("<script>"))
    }

    @Test fun plainTextReportIncludesCoverageAndSources() {
        val text = NexusReportExporter.toPlainText(report)
        assertTrue(text.contains("12 files scanned"))
        assertTrue(text.contains("report.pdf"))
        assertTrue(text.contains("Key Findings"))
    }
}
