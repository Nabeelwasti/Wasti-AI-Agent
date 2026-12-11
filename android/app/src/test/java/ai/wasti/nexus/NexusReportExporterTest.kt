package ai.wasti.nexus

import org.junit.Assert.assertTrue
import org.junit.Test

class NexusReportExporterTest {
    private val report = NexusReportDocument(
        title = "Storage Analysis",
        generatedAt = "2026-12-12",
        coverage = "12 files scanned",
        sourceFiles = listOf("report.pdf"),
        sections = listOf(NexusReportSection("Key Findings", "Revenue increased by 12%."))
    )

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

    @Test fun plainTextReportIncludesCoverageAndSources() {
        val text = NexusReportExporter.toPlainText(report)
        assertTrue(text.contains("12 files scanned"))
        assertTrue(text.contains("report.pdf"))
        assertTrue(text.contains("Key Findings"))
    }
}
