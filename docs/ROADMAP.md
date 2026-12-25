# WASTI NEXUS roadmap and release gates

A checkbox is complete only when the implementation exists and evidence is recorded in [STATUS.md](STATUS.md). The project remains one monorepo; routine implementation work should be committed directly to `main` in small, sequential, tested commits.

## Repository security

- [x] Scheduled and push-triggered CodeQL security-extended analysis for Java/Kotlin, Python and JavaScript/TypeScript; successful three-language run recorded in [STATUS.md](STATUS.md).
- [x] Review and triage exact-main CodeQL inventory on commit `38528a580448a169c5500de3b19aecbcca85b387`: zero open alerts. Re-run after every security-sensitive merge.

## Android client

- [x] Kotlin/Compose app shell and local-first routing.
- [x] Native GGUF import, one-model lifecycle, automatic selected-model loading and visible model health.
- [x] Optional LiteRT-LM .litertlm import, dedicated serialized runtime lifecycle, streaming chat and sequential GGUF/LiteRT engine switching.
- [ ] Benchmark LiteRT-LM CPU/GPU/NPU backends and exact model checkpoints on the Redmi Note 14 Pro; no 2 GB / multi-GB model fit claim before physical measurements.
- [x] Native LiteRT-LM structured tool requests connected to the existing NEXUS allowlist, per-call approval dialog, encrypted audit, bounded executor, cancellation and local-only result loop. LiteRT-LM automatic tool execution is disabled; GGUF/native Arm tool calling remains a separate gate.
- [x] External MCP Streamable HTTP client integrated into the remote/Termux agent tool loop with initialization/session negotiation, discovery, bounded schemas/results, per-call approval, encrypted audit and cancellation. Real-server production interoperability remains an acceptance gate; MCP is optional and not an Offline-mode dependency.
- [x] Task-aware local model selection and resource-aware routing.
- [x] Separate optional HTTPS remote-host and Termux loopback endpoint settings with independent encrypted credentials.
- [x] Auto-mode local-first routing with native Android → Termux → hosted inference priority; PC/server endpoints are optional future remote hosts.
- [x] When agent tools are enabled, route local requests to the Termux function-call runtime where available; preserve Offline mode's no-internet guarantee.
- [x] Opt-in fixed-command Termux RUN_COMMAND auto-start with explicit permission checks and bounded server readiness polling.
- [x] Prevent vision tasks from routing to the text-only Termux server.
- [x] Gate Hybrid mode on the actual `nexus-hybrid` gateway alias and two distinct configured models.
- [x] Local token streaming and Stop action.
- [x] Remote HTTP cancellation.
- [x] Copy/select/edit chat message controls.
- [x] Safe Markdown rendering for headings, emphasis, quotes, lists and fenced/inline code.
- [x] Gateway collaboration metadata panel using real provider outputs and orchestration metadata.
- [x] Bounded text/code attachments for local and remote prompts.
- [x] Bounded JPEG/PNG/WebP attachments for remote vision-capable providers.
- [x] Enable user-invoked picture-in-picture on supported devices and resizeable activity for OS-managed split screen.
- [ ] Real-device regression suite: install/upgrade, PiP/split screen, all model states, RAM, thermal, battery, airplane mode, Wi-Fi/LAN, mobile data and encrypted history recovery.
- [x] Encrypted local conversation history, search, open, rename, delete and Markdown export (AES-256-GCM / Android Keystore; local-only; no cross-device restore).
- [x] SSE remote token streaming for explicitly selected single models with upstream cancellation.
- [ ] Auto/Hybrid SSE progress, provider fallback and real-time inter-agent progress events.
- [x] Narrow deterministic device actions with per-action confirmation and conservative destructive-label rejection.
- [x] On-demand active notification reading and per-action-approved dismissal of up to 25 non-ongoing notifications; no background event storage or model forwarding.
- [x] Fixed allowlisted Android tool registry, per-call approval, bounded execution, encrypted local audit and Android permission-status dashboard. Arbitrary code/shell execution is not exposed.
- [ ] Full permission revocation UI, audit export/retention controls, and comprehensive audit coverage for every system-app handoff.
- [x] On-demand read-only contacts lookup and explicit system dialer/SMS composer handoff; no in-app SMS inbox or call-log access.
- [x] One-shot foreground approximate location with explicit permission, timeout/cancellation and Maps handoff; no background tracking.
- [x] Read-only Health Connect steps/heart-rate summaries and foreground-only TYPE_STEP_COUNTER integration with explicit permissions.
- [x] User-selected APK staging through Android PackageInstaller with install-source permission handoff and mandatory system confirmation.
- [x] Bounded model-generated tool calls for explicitly selected online models, Auto fallback and Hybrid synthesis: sequential approval, four rounds, eight calls per turn, cancellation and tool-result feedback.
- [x] Termux tool-call path with llama-server `--jinja` feature detection; tool-enabled local requests prefer Termux rather than claiming the native Arm wrapper can call tools.
- [ ] Native Android GGUF function calling (the current Arm wrapper exposes text generation only).
- [x] External MCP Streamable HTTP client integrated into the remote/Termux agent tool loop: endpoint configuration, Android-Keystore-encrypted bearer token, initialization/session negotiation, tool discovery, bounded JSON-schema validation, namespaced function definitions, per-call approval, encrypted audit, result return and active-call cancellation. The configured external MCP server is user-supplied; no in-app MCP server or independent real-server deployment certification is included. Native GGUF function calling remains separate.
- [ ] Formal postcondition verification for each action; accepted clicks/scrolls and system handoffs must not be reported as completed business outcomes.
- [x] Local persistent reminder manager with notification permission, inexact alarms, reboot/time-change restoration and delete/cancel.
- [x] Deterministic, strict natural-language reminder intents (relative minutes/hours/days; today/tomorrow with AM/PM) with an explicit confirmation dialog and local persistence.
- [x] Fixed remote agent tool executor for screen/notification access, contacts, shared files, reminders, safe accessibility actions, and user-confirmed system dialer/SMS handoffs.
- [ ] Broader permission-scoped capabilities, formal verification and full offline model tool calling.
- [x] Integrate bounded PDF/OOXML/ODF text extraction and bundled on-device OCR/coarse visual labels into attachments and shared-storage search, including scanned-PDF OCR for up to 20 pages per import. Legacy binary Office formats and semantic visual reasoning remain unsupported.
- [x] Multi-script offline OCR for Latin, Chinese, Devanagari, Japanese and Korean through bundled ML Kit recognizers; optional Arabic/Urdu Tesseract fast models are explicitly downloaded and checked against pinned size/SHA-256 values before offline use.
- [x] AES-256-GCM Android-Keystore encrypted persistent document index with atomic writes, SHA-256 validation, stale-file pruning after complete scans, and local-only storage.
- [x] Incremental refresh on the next user-triggered scan: reuse unchanged extracted documents, re-extract changed files, and reconcile deleted entries. This is not a continuous background watcher.
- [x] Local file-search Open/Share actions through a constrained FileProvider, with MIME detection and canonical shared-storage containment checks.
- [x] Multi-stage model analysis across every extracted supported document chunk, with per-stage progress, source/path/chunk references, bounded stage requests, final synthesis and explicit partial-coverage reporting. One-stage collections return the full stage report without lossy synthesis. This processes all text returned by the user-triggered scan, not every file on the device: the scanner's entry/file/character/size/format limits and extraction errors remain explicit limitations; truncated or incomplete scans must be labelled partial.
- [x] User-initiated resumable background indexing through WorkManager foreground pages, with battery/storage constraints, progress notification, cancellation between pages, retry and encrypted checkpoints.
- [ ] Continuous filesystem watching or scheduled unattended refresh; the current indexer starts only after an explicit user action.
- [x] Bounded local audio-file transcription through Android's on-device SpeechRecognizer when the installed service supports audio-source streaming and an offline language pack; audio is decoded locally to mono 16 kHz PCM with duration/output/time limits. This is device-service-dependent, not a bundled pinned STT model. MediaCodec decoding checks coroutine cancellation between bounded dequeue operations so timeouts and user cancellation can stop decode work promptly.
- [ ] Bundle and qualify a pinned offline STT model/runtime with explicit language coverage, licence, checksums, low-memory and physical-device tests; add a verified neural TTS pipeline.
- [x] User-selected video attachments support bounded on-device keyframe extraction (up to 12 frames, approximately 5-second sampling), timestamped multi-script OCR/coarse image labels and optional local soundtrack transcription when Android's offline speech service supports it; storage indexing samples frames only.
- [ ] Full semantic video understanding beyond sampled-frame OCR/coarse labels, including temporal action/event reasoning and audio-video alignment.
- [ ] Image generation and actual model fine-tuning/training runtimes (only when a verified implementation and licence exists).

## Gateway and orchestration

- [x] OpenAI-compatible model catalogue and chat-completion API.
- [x] Configurable self-hosted provider adapters and licence-aware model catalogue.
- [x] Auto task routing with capability matching and sequential fallback.
- [x] Hybrid parallel independent answers, bounded peer review and synthesis.
- [x] Truthful collaboration metadata and failure reporting.
- [x] Authentication, request size limits, provider timeouts and CORS allowlist.
- [x] Vision payload validation, capability-gated routing and bounded base64/image-size checks in Worker source.
- [x] Propagate client cancellation to self-hosted provider streams; Workers AI streaming source also cancels its upstream reader when the client aborts (regression tests pass in CI).
- [ ] Verify the optional Workers AI binding and adapter against a real Cloudflare account, model availability, quotas and billing before any enablement.
- [x] Single-model SSE stream proxy and Android incremental rendering.
- [x] Reject private/reserved provider endpoint addresses; require HTTPS and reject credential-bearing URLs.
- [x] Default customer-mode rate limiting and master-only personal-memory access.
- [x] Deployed the merged Worker source to `wasti-nexus-gateway` on 2026-12-13 (deployment `ea1a3f5e-2b57-40ca-b603-d53cf0d34a3b`); verified the existing `NEXUS_API_KEY`, `NEXUS_GITHUB_TOKEN`, plaintext configuration and rate-limit bindings remained present. Workers AI remains unbound and disabled.
- [ ] Configure an owner-controlled provider catalogue and provider secret; the deployed Worker currently has no inference models configured.
- [ ] Authenticated end-to-end text inference smoke test against a real configured provider.
- [ ] Authenticated end-to-end vision inference smoke test against a verified vision provider (requires provider configuration).
- [ ] Auto/Hybrid SSE progress and live inter-agent events; single-model SSE is complete.
- [ ] Per-customer tenant isolation, quotas, operational monitoring and alerting.

## Model archive and governance

- [x] Preserve the original twelve pinned GGUF archive entries and their manifests.
- [x] Extended candidate registry and explicit licence/usage review status.
- [x] Per-model direct Android GGUF downloads for all twelve in-app catalogue entries from pinned Hugging Face revisions with resumable transfers, exact-size/SHA-256 verification, GGUF metadata validation and atomic install; Google Drive remains optional archive/backup.
- [x] Termux smallest-model auto-discovery from its private model folder and shared Downloads; adaptive 1K/2K/4K context, small batch defaults, and Q8_0 KV cache when supported by the installed llama-server.
- [ ] Configurable native Android context length, batch size and K/V cache quantization; the current Arm AI Chat JNI wrapper hard-codes an 8192-token context and does not expose these controls.
- [ ] Exact checkpoint, immutable revision, licence evidence, checksum and runtime adapter for every additional model.
- [ ] Per-model task quality, memory, speed, thermal and battery benchmarks on the Redmi Note 14 Pro.
- [ ] Device acceptance for all twelve catalogue downloads and each model tier; only the smallest entries are plausible on a 3 GB device.
- [ ] Verified vision, speech, image-generation and fine-tuning models/runtimes before enabling those tasks.
- [x] Google Drive model restore now preserves interrupted `.part` files, verifies the saved prefix against the newly opened source before resuming, and requires exact size, SHA-256 and GGUF metadata validation before atomic installation. JVM tests cover matching, mismatched, short and empty prefixes.
- [ ] Run real Google Drive provider interruption/resume, process-death and storage-pressure drills on the Redmi device; extend direct-download lifecycle tests across app restart and low-storage conditions.

## Memory, tools and customer service

- [x] Client-side encrypted local memory snapshots.
- [x] Optional encrypted snapshot sync/restore API source.
- [x] Snapshot payload v1.1 includes the last 30 conversation turns and up to 100 saved personal-memory notes; v1.0 conversation-only snapshots remain readable. Personal notes are restored into the device's Android-Keystore-encrypted store only after authenticated decryption and validation.
- [x] Portable PBKDF2-HMAC-SHA256 (600,000 iterations) + AES-256-GCM codec extracted and covered by JVM round-trip, wrong-passphrase, ciphertext-tamper and malformed-parameter tests; existing base64url envelope format retained.
- [x] Explicitly confirmed deletion of the newest local or GitHub encrypted snapshot; the Worker delete route remains master-key-only, checks the current Git blob SHA, and documents that Git history/forks may retain previous ciphertext.
- [x] Explicitly confirmed deletion of the newest local or GitHub encrypted snapshot; the Worker delete route remains master-key-only, checks the current Git blob SHA, and documents that Git history/forks may retain previous ciphertext.
- [ ] Live upload, restore and cross-device recovery drill. The document knowledge index is deliberately device-local and must be rebuilt by a fresh permissioned scan after reinstall or on another device.
- [x] Documented current retention, deletion and export behavior in [DATA_RETENTION_AND_DELETION.md](DATA_RETENTION_AND_DELETION.md), including the limits of GitHub-history deletion and device-bound keys.
- [x] Permission-scoped tool registry and per-call approvals with bounded fixed-command execution; arbitrary code/shell execution remains unavailable.
- [ ] Sandboxed execution and complete audit trail.
- [ ] Customer identity, tenant isolation, key lifecycle, rate limits and abuse controls.
- [ ] Monitoring, incident response, backups and recovery runbooks.

## Release gates

A release can be signed after CI passes, but the product must not be labelled fully production-ready until:
1. Main CI and permanent-key signed release pass for the exact source revision.
2. Target-device tests pass without data loss or regression.
3. Updated Worker source is deployed and authenticated provider requests pass.
4. Memory recovery, security and operational drills pass.
5. All advertised model and modality capabilities have real evidence.
