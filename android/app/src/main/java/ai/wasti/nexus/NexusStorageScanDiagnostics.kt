package ai.wasti.nexus

/** Turns an empty shared-storage scan into a useful, evidence-based recovery message. */
internal object NexusStorageScanDiagnostics {
    fun emptyEvidenceMessage(scan: NexusStorageScanResult): String = buildString {
        appendLine("NEXUS scanned your accessible shared storage but could not extract readable text for this request.")
        appendLine(
            "Scan report: ${scan.entriesVisited} entries visited; ${scan.filesExtracted} files yielded text; " +
                "${scan.filesReusedFromIndex} reused from the encrypted index; ${scan.filesSkippedAsUnsupported} unsupported; " +
                "${scan.filesSkippedAsTooLarge} skipped by size limits; ${scan.extractionErrors} extraction errors; " +
                "${scan.totalExtractedCharacters} characters extracted; truncated=${scan.truncated}."
        )
        appendLine("What to check:")
        if (scan.entriesVisited == 0) {
            appendLine("- No storage entries were visited. Check Android Settings > Apps > NEXUS > Special app access > All files access, enable it, then retry.")
        }
        if (scan.unsupportedFileTypes.isNotEmpty()) {
            val breakdown = scan.unsupportedFileTypes.entries
                .sortedByDescending { it.value }
                .take(8)
                .joinToString(", ") { (extension, count) -> "$extension: $count" }
            appendLine("- Unsupported file-type breakdown: $breakdown.")
        }
        if (scan.filesSkippedAsUnsupported > 0) {
            appendLine("- Some files use formats NEXUS cannot currently read. Supported text includes TXT, MD, CSV, JSON, XML, HTML and common code/log files; documents include PDF, DOCX, XLSX, PPTX, ODT, ODS and ODP; image OCR/labels include JPEG, PNG, WebP and supported HEIC/HEIF devices. Video analysis samples up to 12 keyframes for on-screen OCR and coarse visual labels. Audio extraction reads available file metadata only; speech is not transcribed.")
        }
        if (scan.filesSkippedAsTooLarge > 0) {
            appendLine("- Some files exceeded current per-file or total scan size limits. Try a smaller folder or split large documents.")
        }
        if (scan.extractionErrors > 0) {
            appendLine("- Some supported files failed extraction. Check for password-protected/corrupt PDFs or Office files, unreadable files, and scanned PDFs with poor image quality.")
        }
        if (scan.totalExtractedCharacters == 0 && scan.extractionErrors == 0 &&
            scan.filesSkippedAsUnsupported == 0 && scan.filesSkippedAsTooLarge == 0
        ) {
            appendLine("- The visited files may be empty, inaccessible, or image-only documents without recognizable text. Try a folder containing a normal TXT, PDF or DOCX file.")
        }
        if (scan.truncated) {
            appendLine("- The scan reached a safety limit. Narrow the scan to a smaller folder and retry.")
        }
        append("NEXUS has not read inaccessible app-private folders, Android/data, Android/obb or cloud-only files. This report does not mean every item on the phone was inspected.")
    }
}
