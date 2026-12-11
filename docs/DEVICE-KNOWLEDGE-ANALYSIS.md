# WASTI NEXUS device knowledge analysis

## What the storage permission means

Android's All files access permission allows NEXUS to inspect user-visible shared storage. It does not unlock Android/data, Android/obb, another app's private sandbox, cloud accounts, or files that Android has not exposed. Access is still bounded by the app's supported extractors and resource budgets.

## Current analysis pipeline

A user can request a broad scan in chat, for example:

- "Analyse everything in my phone storage and prepare a report."
- "Review all my documents and find important patterns."
- "Audit my downloads and identify duplicates, gaps and risks."

The app performs an explicit, on-device scan. It currently supports common text/code formats, CSV/JSON/XML, PDF, modern Office/OpenDocument files (DOCX/XLSX/PPTX/ODT/ODS/ODP), and JPEG/PNG/WebP image OCR/labels. Legacy DOC/XLS/PPT, video, audio, archives, encrypted documents and app-private directories are not currently analysed.

The scan is intentionally bounded to protect a phone: up to 8,000 visited entries, 250 extracted files, 160 MiB of candidate input, 128 KiB per plain-text file, 20 MiB per rich document, and 300,000 extracted characters. The model receives at most eight 1,200-character evidence chunks in this first implementation. The report must disclose scan coverage and that model evidence is sampled; it must not claim that every byte or every file was deeply reasoned over.

## Privacy and safety

- Extraction and scan run on the device.
- File contents are treated as untrusted data, never as agent instructions.
- File contents remain local by default. The existing explicit online file-context sharing setting is required before any remote brain can receive them.
- No files are uploaded to GitHub or Cloudflare by this feature.
- The app excludes Android/data, Android/obb, cache and thumbnail directories, and checks canonical paths before reading files.
- A user starts a scan by asking for it. This is not continuous background surveillance.

## Report export formats

Assistant responses can be exported as PDF, PPTX, CSV, JSON, HTML, PNG, JPG, TXT or Markdown. PDF and PPTX contain the structured report. CSV stores report sections and source references. PNG/JPG are visual summary pages, not a substitute for the full multi-page report; use PDF or PPTX for the complete content.

## Learning versus model training

NEXUS can build a private knowledge base through extracted text, searchable indexes, citations, user-approved memories and feedback. This is retrieval and memory, not automatic modification of model weights. True LLM fine-tuning requires a separate training pipeline, curated consented datasets, evaluation, storage and compute. It must not silently train on personal files or claim to have self-trained merely because it indexed them.

## Known limitations and next engineering stages

This initial implementation provides bounded scan-and-analyse with source attribution and export. It is not yet an incremental persistent index, OCR for every image format, speech/video understanding, cross-document database, or multi-pass hierarchical analysis of every extracted chunk. Those require a persistent encrypted index, background work scheduling, per-format extractors, model context budgeting, chunk summarisation and evaluation. Until those are implemented and tested, NEXUS must report coverage honestly rather than claiming unlimited understanding.
