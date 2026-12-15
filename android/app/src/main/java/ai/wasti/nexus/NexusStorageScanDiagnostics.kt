package ai.wasti.nexus

/** Turns an empty shared-storage scan into a useful, evidence-based recovery message. */
internal object NexusStorageScanDiagnostics {
    fun emptyEvidenceMessage(scan: NexusStorageScanResult): String = buildString {
        appendLine("NEXUS scanned your accessible shared storage but could not extract readable text for this request.")
        appendLine(
            "Scan report: ${scan.entriesVisited} entries visited; ${scan.filesExtracted} files yielded text; " +
                "${scan.filesReusedFromIndex} reused from the encrypted index; ${scan.filesSkippedAsUnsupported} unsupported; " +
                "${scan.filesSkippedAsTooLarge} skipped by size limits; ${scan.filesSkippedAsInaccessible} unreadable; ${scan.extractionErrors} extraction errors; " +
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
            appendLine("- Some files use formats NEXUS cannot currently read. It extracts TXT, MD, CSV, JSON, XML, HTML, common code/log files, PDF, RTF, EPUB, DOCX, XLSX, PPTX, ODT, ODS and ODP; legacy binary DOC/XLS/PPT and proprietary formats still need dedicated decoders; recognizes common JPEG, PNG, WebP and HEIC/HEIF images; samples up to 12 keyframes in MP4, MKV, WebM, 3GP and MOV videos for on-screen OCR/coarse labels; and transcribes up to five MP3, WAV, M4A, AAC, OGG, FLAC, OPUS or AMR audio files per scan page (each up to 100 MB; more pages continue automatically) using Android's installed on-device speech recognizer when it supports audio-source input; other audio files contribute metadata. PDF and image OCR currently use the installed Latin-script text recognizer; Urdu/Arabic and other non-Latin scans may not be read correctly. Explicit audio attachments can be up to 512 MB. Extensionless and mislabeled PDF, image, Office, media and small UTF-8 text files are also identified by bounded content sniffing.")
        }
        if (scan.filesSkippedAsTooLarge > 0) {
            appendLine("- Plain-text files are limited to 4 MB each; PDFs are streamed from disk up to 512 MB and 5,000 pages (scanned-page OCR is limited to 20 pages per PDF); Office, RTF and EPUB documents remain limited to 20 MB each. Audio/video files can be up to 512 MB each, with a 1 GB input budget per page. NEXUS continues through additional pages automatically and transcribes up to five audio files per page, each up to 100 MB; larger or additional audio files contribute metadata only. Larger files are reported as skipped rather than loaded into memory.")
        }
        if (scan.filesSkippedAsInaccessible > 0) {
            appendLine("- Some files were visible in the directory listing but Android could not open them. This is reported separately from missing storage permission and unsupported file formats.")
        }
        if (scan.extractionErrors > 0) {
            appendLine("- Some supported files failed extraction. Check for password-protected/corrupt PDFs or Office files, unreadable files, poor-quality scans, unsupported media codecs, and whether an offline speech language pack is installed.")
        }
        if (scan.totalExtractedCharacters == 0 && scan.extractionErrors == 0 &&
            scan.filesSkippedAsUnsupported == 0 && scan.filesSkippedAsTooLarge == 0
        ) {
            appendLine("- The visited files may be empty, inaccessible, or image-only documents without recognizable text. The built-in OCR currently targets Latin script. Try a folder containing a normal TXT, PDF or DOCX file.")
        }
        if (scan.truncated) {
            appendLine("- An individual extractor reached its per-document output ceiling. NEXUS continues scanning other files, but this document's content is partial and the final report must say so.")
        }
        appendLine("AI model directories, model-weight files and APK/application binaries are intentionally skipped to avoid wasting scan time on non-personal assets.")
        append("NEXUS has not read inaccessible app-private folders, Android/data, Android/obb or cloud-only files. This report does not mean every item on the phone was inspected.")
    }
}
