package ai.wasti.nexus

import android.content.Context
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class NexusReportSection(val heading: String, val body: String)
internal data class NexusReportDocument(
    val title: String,
    val generatedAt: String,
    val coverage: String,
    val sourceFiles: List<String>,
    val sections: List<NexusReportSection>
)

internal data class NexusExportFormatSpec(val extension: String, val mimeType: String)
internal data class NexusExportedFile(
    val uri: Uri,
    val fileName: String,
    val mimeType: String,
    val relativePath: String,
    val sizeBytes: Long
)

internal object NexusReportExporter {

    fun formatSpec(format: String): NexusExportFormatSpec = when (format.trim().uppercase(Locale.ROOT)) {
        "PDF" -> NexusExportFormatSpec("pdf", "application/pdf")
        "PPTX" -> NexusExportFormatSpec("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation")
        "CSV" -> NexusExportFormatSpec("csv", "text/csv")
        "JSON" -> NexusExportFormatSpec("json", "application/json")
        "HTML" -> NexusExportFormatSpec("html", "text/html")
        "PNG" -> NexusExportFormatSpec("png", "image/png")
        "JPG", "JPEG" -> NexusExportFormatSpec("jpg", "image/jpeg")
        "TXT" -> NexusExportFormatSpec("txt", "text/plain")
        "MD", "MARKDOWN" -> NexusExportFormatSpec("md", "text/markdown")
        else -> throw IllegalArgumentException("Unsupported report format: $format")
    }

    fun fileNameFor(report: NexusReportDocument, format: String, timestamp: String): String {
        val spec = formatSpec(format)
        val slug = report.title.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(48)
            .ifBlank { "report" }
        val safeTimestamp = timestamp.replace(Regex("[^0-9-]"), "").take(24).ifBlank { "export" }
        return "WASTI-NEXUS-$slug-$safeTimestamp.${spec.extension}"
    }

    fun saveToDownloads(context: Context, format: String, report: NexusReportDocument): NexusExportedFile {
        val spec = formatSpec(format)
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val fileName = fileNameFor(report, format, timestamp)
        val relativePath = Environment.DIRECTORY_DOWNLOADS + "/WASTI NEXUS"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, spec.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Android could not create the report in Downloads.")
        try {
            val output = resolver.openOutputStream(uri, "w")
                ?: throw IllegalStateException("Android could not open the new report file.")
            output.use { writeTo(it, format, report) }
            val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, published, null, null)
            val size = resolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            } ?: 0L
            return NexusExportedFile(uri, fileName, spec.mimeType, relativePath, size)
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    fun fromAssistantResponse(
        response: String,
        sourceFiles: List<String> = emptyList(),
        coverage: String = "No local storage scan was attached to this response."
    ): NexusReportDocument {
        val sections = mutableListOf<NexusReportSection>()
        var heading = "Analysis"
        val body = StringBuilder()
        response.lines().forEach { line ->
            val candidate = line.trim().trimStart('#').trim()
            val isHeading = line.trimStart().startsWith("#") && candidate.isNotBlank()
            if (isHeading) {
                if (body.isNotEmpty()) sections += NexusReportSection(heading, body.toString().trim())
                heading = candidate.take(160)
                body.clear()
            } else {
                body.appendLine(line)
            }
        }
        if (body.isNotEmpty()) sections += NexusReportSection(heading, body.toString().trim())
        if (sections.isEmpty()) sections += NexusReportSection("Analysis", response.trim())
        return NexusReportDocument(
            title = "WASTI NEXUS Analysis Report",
            generatedAt = java.text.DateFormat.getDateTimeInstance().format(java.util.Date()),
            coverage = coverage,
            sourceFiles = sourceFiles.distinct().take(250),
            sections = sections
        )
    }

    fun toPlainText(report: NexusReportDocument): String = buildString {
        appendLine(report.title)
        appendLine("Generated: ${report.generatedAt}")
        appendLine("Coverage: ${report.coverage}")
        appendLine()
        appendLine("Sources:")
        report.sourceFiles.forEach { appendLine("- $it") }
        report.sections.forEach {
            appendLine()
            appendLine(it.heading)
            appendLine(it.body)
        }
    }

    fun toJson(report: NexusReportDocument): String = buildString {
        append("{\n")
        append("  \"title\": \"").append(jsonEscape(report.title)).append("\",\n")
        append("  \"generatedAt\": \"").append(jsonEscape(report.generatedAt)).append("\",\n")
        append("  \"coverage\": \"").append(jsonEscape(report.coverage)).append("\",\n")
        append("  \"sourceFiles\": [")
        append(report.sourceFiles.joinToString(", ") { "\"${jsonEscape(it)}\"" })
        append("],\n  \"sections\": [")
        append(report.sections.joinToString(",\n") { section ->
            "{\"heading\": \"${jsonEscape(section.heading)}\", \"body\": \"${jsonEscape(section.body)}\"}"
        })
        append("]\n}\n")
    }

    fun toHtml(report: NexusReportDocument): String = buildString {
        append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>")
        append(htmlEscape(report.title))
        append("</title><style>body{font:16px/1.6 system-ui,sans-serif;max-width:900px;margin:40px auto;padding:0 22px;color:#1d2939}h1{color:#17345c}h2{color:#285ca8;margin-top:32px}pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#f5f7fb;padding:16px;border-radius:10px}.meta{color:#526173}</style></head><body><h1>")
        append(htmlEscape(report.title)).append("</h1><p class=\"meta\">Generated: ")
        append(htmlEscape(report.generatedAt)).append("<br>Coverage: ").append(htmlEscape(report.coverage))
        append("</p><h2>Sources</h2><ul>")
        report.sourceFiles.forEach { append("<li>").append(htmlEscape(it)).append("</li>") }
        append("</ul>")
        report.sections.forEach { section ->
            append("<h2>").append(htmlEscape(section.heading)).append("</h2><pre>")
                .append(htmlEscape(section.body)).append("</pre>")
        }
        append("</body></html>")
    }

    private fun jsonEscape(value: String): String = buildString {
        value.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 0x20) append("\\u%04x".format(char.code)) else append(char)
            }
        }
    }

    private fun htmlEscape(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")


    fun toCsv(report: NexusReportDocument): String = buildString {
        appendLine("\"Section\",\"Content\"")
        appendCsvRow("Title", report.title)
        appendCsvRow("Generated", report.generatedAt)
        appendCsvRow("Coverage", report.coverage)
        report.sourceFiles.forEach { appendCsvRow("Source", it) }
        report.sections.forEach { appendCsvRow(it.heading, it.body) }
    }

    private fun StringBuilder.appendCsvRow(first: String, second: String) {
        append('"').append(first.replace("\"", "\"\"")).append("\",\"")
            .append(second.replace("\"", "\"\"")).appendLine("\"")
    }

    fun powerPointParts(report: NexusReportDocument): Map<String, String> {
        val slideContent = buildList {
            add(NexusReportSection(report.title, "Generated: ${report.generatedAt}\nCoverage: ${report.coverage}"))
            report.sections.forEach { section ->
                val chunks = section.body.chunked(1_200).ifEmpty { listOf("") }
                chunks.forEachIndexed { index, chunk ->
                    val heading = if (chunks.size > 1) "${section.heading} (${index + 1}/${chunks.size})" else section.heading
                    add(NexusReportSection(heading, chunk))
                }
            }
            report.sourceFiles.chunked(25).forEachIndexed { index, sources ->
                add(NexusReportSection("Sources ${index + 1}", sources.joinToString("\n")))
            }
        }
        val contentTypes = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
            append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>""")
            append("""<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
            append("""<Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""")
            append("""<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
            append("""<Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""")
            slideContent.indices.forEach { append("""<Override PartName="/ppt/slides/slide${it + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""") }
            append("</Types>")
        }
        val slideIds = slideContent.indices.joinToString("") { """<p:sldId id="${256 + it}" r:id="rId${it + 2}"/>""" }
        val presentationRels = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
            append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
            slideContent.indices.forEach { append("""<Relationship Id="rId${it + 2}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide${it + 1}.xml"/>""") }
            append("</Relationships>")
        }
        val slideMaster = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvGrpSpPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld><p:clrMap accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" bg1="lt1" bg2="lt2" folHlink="folHlink" hlink="hlink" tx1="dk1" tx2="dk2"/><p:sldLayoutIdLst><p:sldLayoutId id="1" r:id="rId1"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle/><p:bodyStyle/><p:otherStyle/></p:txStyles></p:sldMaster>"""
        val masterRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/></Relationships>"""
        val slideLayout = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank" preserve="1"><p:cSld name="Blank"><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvGrpSpPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"""
        val layoutRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>"""
        val theme = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="WASTI NEXUS"><a:themeElements><a:clrScheme name="NEXUS"><a:dk1><a:srgbClr val="172033"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="26364A"/></a:dk2><a:lt2><a:srgbClr val="F2F5FA"/></a:lt2><a:accent1><a:srgbClr val="356AE6"/></a:accent1><a:accent2><a:srgbClr val="18A999"/></a:accent2><a:accent3><a:srgbClr val="E09F3E"/></a:accent3><a:accent4><a:srgbClr val="9B5DE5"/></a:accent4><a:accent5><a:srgbClr val="F15BB5"/></a:accent5><a:accent6><a:srgbClr val="00BBF9"/></a:accent6><a:hlink><a:srgbClr val="0000FF"/></a:hlink><a:folHlink><a:srgbClr val="800080"/></a:folHlink></a:clrScheme><a:fontScheme name="NEXUS"><a:majorFont><a:latin typeface="Aptos Display"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont><a:minorFont><a:latin typeface="Aptos"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont></a:fontScheme><a:fmtScheme name="NEXUS"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln w="6350"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:prstDash val="solid"/></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
        val parts = linkedMapOf(
            "[Content_Types].xml" to contentTypes,
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/></Relationships>""",
            "ppt/presentation.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>$slideIds</p:sldIdLst><p:sldSz cx="12192000" cy="6858000" type="wide"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to presentationRels,
            "ppt/slideMasters/slideMaster1.xml" to slideMaster,
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to masterRels,
            "ppt/slideLayouts/slideLayout1.xml" to slideLayout,
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to layoutRels,
            "ppt/theme/theme1.xml" to theme
        )
        slideContent.forEachIndexed { index, section ->
            val paragraphs = (listOf(section.heading) + section.body.split('\n')).joinToString("") { line ->
                """<a:p><a:r><a:rPr lang="en-US" dirty="0"/><a:t xml:space="preserve">${xmlEscape(line)}</a:t></a:r><a:endParaRPr lang="en-US"/></a:p>"""
            }
            parts["ppt/slides/slide${index + 1}.xml"] = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvGrpSpPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr><p:sp><p:nvSpPr><p:cNvPr id="2" name="Report text"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr><a:xfrm><a:off x="457200" y="457200"/><a:ext cx="11277600" cy="5943600"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/><a:ln><a:noFill/></a:ln></p:spPr><p:txBody><a:bodyPr wrap="square" anchor="t"/><a:lstStyle/>$paragraphs</p:txBody></p:sp></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"""
            parts["ppt/slides/_rels/slide${index + 1}.xml.rels"] = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>"""
        }
        return parts
    }

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    fun write(context: Context, uri: Uri, format: String, report: NexusReportDocument) {
        val output = context.contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("Android could not open the report destination.")
        output.use { writeTo(it, format, report) }
    }

    private fun writeTo(stream: OutputStream, format: String, report: NexusReportDocument) {
        when (format.trim().uppercase(Locale.ROOT)) {
            "CSV" -> stream.write(toCsv(report).toByteArray(Charsets.UTF_8))
            "JSON" -> stream.write(toJson(report).toByteArray(Charsets.UTF_8))
            "HTML" -> stream.write(toHtml(report).toByteArray(Charsets.UTF_8))
            "TXT", "MD", "MARKDOWN" -> stream.write(toPlainText(report).toByteArray(Charsets.UTF_8))
            "PPTX" -> writeZip(stream, powerPointParts(report))
            "PDF" -> writePdf(stream, report)
            "PNG", "JPG", "JPEG" -> writeImage(stream, report, format.equals("PNG", true))
            else -> throw IllegalArgumentException("Unsupported report format: $format")
        }
    }

    private fun writeZip(output: OutputStream, parts: Map<String, String>) {
        ZipOutputStream(output).use { zip ->
            parts.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    private fun wrap(text: String, paint: Paint, width: Float): List<String> {
        val result = mutableListOf<String>()
        text.split('\n').forEach { paragraph ->
            if (paragraph.isEmpty()) {
                result += ""
            } else {
                var current = ""
                paragraph.split(Regex("\\s+")).forEach { word ->
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    if (paint.measureText(candidate) <= width || current.isEmpty()) current = candidate
                    else { result += current; current = word }
                }
                if (current.isNotEmpty()) result += current
            }
        }
        return result
    }

    private fun writePdf(output: OutputStream, report: NexusReportDocument) {
        val pdf = PdfDocument()
        try {
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = android.graphics.Color.DKGRAY }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); color = android.graphics.Color.rgb(28, 45, 75) }
        val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); color = android.graphics.Color.rgb(40, 85, 160) }
        val lines = mutableListOf<Pair<String, Int>>()
        wrap(report.title, titlePaint, 520f).forEach { lines += it to 2 }
        wrap("Generated: ${report.generatedAt}", bodyPaint, 520f).forEach { lines += it to 0 }
        wrap("Coverage: ${report.coverage}", bodyPaint, 520f).forEach { lines += it to 0 }
        report.sections.forEach { section ->
            wrap(section.heading, headingPaint, 520f).forEach { lines += it to 1 }
            wrap(section.body, bodyPaint, 520f).forEach { lines += it to 0 }
        }
        if (report.sourceFiles.isNotEmpty()) {
            lines += "Sources" to 1
            report.sourceFiles.forEach { source ->
                wrap(source, bodyPaint, 520f).forEach { lines += it to 0 }
            }
        }
        var pageNumber = 1
        var page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, pageNumber).create())
        var canvas = page.canvas
        var y = 54f
        lines.forEach { (line, kind) ->
            val paint = when (kind) { 2 -> titlePaint; 1 -> headingPaint; else -> bodyPaint }
            val spacing = when (kind) { 2 -> 34f; 1 -> 26f; else -> 17f }
            if (y + spacing > 790f) {
                pdf.finishPage(page)
                pageNumber++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, pageNumber).create())
                canvas = page.canvas
                y = 54f
            }
            canvas.drawText(line, 42f, y, paint)
            y += spacing
        }
        pdf.finishPage(page)
        pdf.writeTo(output)
        } finally {
            pdf.close()
        }
    }

    private fun writeImage(output: OutputStream, report: NexusReportDocument, png: Boolean) {
        val bitmap = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(28, 45, 75); textSize = 42f; typeface = Typeface.DEFAULT_BOLD }
        val heading = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(40, 85, 160); textSize = 30f; typeface = Typeface.DEFAULT_BOLD }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.DKGRAY; textSize = 23f }
        var y = 90f
        wrap(report.title, title, 1060f).forEach { canvas.drawText(it, 70f, y, title); y += 52f }
        y += 18f
        wrap("Generated: ${report.generatedAt} · ${report.coverage}", body, 1060f).forEach { canvas.drawText(it, 70f, y, body); y += 34f }
        report.sections.take(5).forEach { section ->
            y += 34f
            if (y > 1450f) return@forEach
            canvas.drawText(section.heading.take(80), 70f, y, heading)
            y += 42f
            wrap(section.body, body, 1060f).take(5).forEach { line ->
                if (y < 1510f) { canvas.drawText(line.take(120), 70f, y, body); y += 34f }
            }
        }
        bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92, output)
        bitmap.recycle()
    }
}
