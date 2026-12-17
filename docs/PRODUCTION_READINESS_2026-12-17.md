# WASTI NEXUS production readiness — 2026-12-17

Repository: https://github.com/Nabeelwasti/Wasti-AI-Agent  
Mainline at review: `e4a36ad8b2ac5058f1a1ea5e58287273ebc1b797`  
Latest published Android release: `v0.5.54` (`versionCode 59`)

## Verified release evidence

- Signed release: https://github.com/Nabeelwasti/Wasti-AI-Agent/releases/tag/v0.5.54
- APK: `app-release.apk` (156,676,282 bytes)
- Distribution archive: `WASTI-NEXUS-0.5.54-distribution.zip` (156,678,311 bytes)
- The release workflow verified the APK signature, package metadata, alignment and ABI, performed a signed in-place emulator upgrade from the previous release, launched the updated app, checked process stability, created the five-file distribution archive recursively, validated the ZIP and compared the embedded APK byte-for-byte with the signed APK.
- The emulator upgrade/cold-start test passed. This is not Redmi Note 14 Pro / HyperOS certification.
- CI for the release source commit `4dfdac235f9ae057570c3103edffc6603f3197a5`: https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49889181971
- Signed release workflow: https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49889182064

## Work completed in the 2026-12-17 continuation

The optional Python orchestrator now supports stronger tenant boundaries:
- Per-tenant provider catalogues are configured using `NEXUS_TENANT_AGENTS_JSON`; a customer request fails closed if its catalogue is missing and never falls back to the personal `NEXUS_AGENTS_JSON`.
- Tenant identity is resolved from server-side bearer-key mapping. Customer task queue operations remain tenant-scoped.
- Encrypted GitHub memory snapshots use disjoint personal and customer prefixes. Snapshot routes resolve the authenticated tenant and stamp that tenant scope into the record.
- Master-only operational queue metrics and tenant task purge remain protected by the personal/master API key.
- Cloudflare Worker source now scopes provider catalogues through `NEXUS_TENANT_PROVIDERS_JSON` and encrypted memory through client IDs with explicit `memory` scope. Provider lookup, Auto/Hybrid/single/stream/batch paths receive the authenticated tenant identity. Cross-tenant Worker regression tests have been added for model visibility, upstream provider secrets, fail-closed provider lookup and memory namespace isolation; the corresponding CI run is pending.
- Environment and deployment documentation has been updated.
- Orchestrator CI passed on commit `7d96fbe`: https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49942525082
- Worker/Android main CI for source and test commit `58de53a` is pending: https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49943709949
- CodeQL for the latest code-bearing changes is in progress: https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49943779501

Important deployment boundary: the canonical online gateway documented in `docs/DEPLOYMENT.md` is the Cloudflare Worker. Its source now supports per-client provider catalogues through `NEXUS_TENANT_PROVIDERS_JSON` and isolated encrypted-memory namespaces for client keys explicitly granted the `memory` scope. The Python orchestrator has parallel tenant-scoped provider/task/memory support. These are source-level capabilities; no Cloudflare deployment or production secret/client-key provisioning was performed in this continuation. The live Worker must not be described as multi-tenant until the new source is deployed, each tenant is configured, and cross-tenant tests/security review pass.

## Remaining production gates

| Area | Current verified state | Required before closure |
|---|---|---|
| Android durable task recovery | WorkManager can recover bounded storage-index pages. Python server has a durable encrypted SQLite task queue. Android chat/agent tasks do not submit, poll, resume or reconcile against that queue. | Build an encrypted local job journal and scheduler; integrate idempotent server enqueue/status/cancel; restore after process death/reboot; prove retry, checkpoint, cancellation and duplicate-side-effect behavior on device. Qualify Android 16 JobScheduler quotas and foreground-service rules. |
| MCP | No complete MCP client is integrated. | Implement MCP Streamable HTTP lifecycle, initialization/session handling, tool discovery, pagination, schema validation, result bounds, timeout/cancellation, trust boundaries, per-call consent and audit; test against real compatible MCP servers. |
| Native GGUF structured tool calling | Arm AI Chat in-process GGUF path has no verified native structured function-calling interface. The Termux llama.cpp server route is separate and supports compatible tool handling. | Integrate a native runtime/API that exposes structured tool calls, or clearly retain this as unsupported. Do not market prompt-parsed JSON as native function calling. |
| LiteRT-LM approved tool calling | Runtime returns tool requests to the NEXUS allowlist and approval/audit flow; automatic execution is disabled. | Add model-backed end-to-end tests for malformed calls, multiple calls, denial, cancellation, retries, audit integrity and process interruption. Test on supported physical devices and model packs. |
| Offline speech and video | Speech uses Android system offline voices/recognition where installed. Dedicated bundled neural STT/TTS packs are absent. Video extraction samples bounded frames and may use audio transcription; it is not full temporal multimodal reasoning. | Select and pin licensed ASR/TTS model packs; checksum downloads, sequential model swapping and memory budgets; add timestamped frame/audio fusion with a vision-language runtime; measure quality, memory, latency and battery on device. |
| GPU/NPU qualification | No certified chipset/backend benchmark for the target Redmi device. | Identify exact SoC and driver, expose CPU/GPU/NPU selection and safe fallback, collect repeatable latency/throughput/RAM/thermal/power measurements, and qualify after sustained runs on the actual device. |
| Legacy Office | Modern DOCX/XLSX/PPTX and ODF formats are supported. Binary DOC/XLS/PPT remain unsupported. | Select a compatible parser/conversion approach, verify Android compatibility, licensing, package size and memory costs; add malicious-file, corruption and extraction-coverage tests. |
| Multi-tenant isolation | Python orchestrator separates tenant provider catalogues, tasks and memory paths. Cloudflare Worker source now scopes provider catalogues and encrypted memory by authenticated client ID. | Deploy the Worker changes with tenant client keys/provider secrets; verify live rate limits, audit, export/deletion and backup boundaries in every connected store; run cross-tenant penetration tests. No deployment was performed in this continuation. |
| Persistent operations and recovery | SQLite queue has unit-tested leases, retries, encryption, backup/restore and retention. Deployment still requires a real persistent local block volume and single replica. | Provision and verify persistent volume and secrets; kill/restart the deployed host; restore backup with separately stored key; exercise retention and tenant deletion; define alerts, SLOs, incident response and key rotation. Migrate to PostgreSQL/shared transactional queue before multiple replicas. |

## Additional release and customer-readiness gates

- Install and test on the real Redmi Note 14 Pro / HyperOS, including fresh install, in-place upgrade, app-data preservation, offline model loading, airplane-mode inference, model download interruption, low storage, process death, background limits, permissions, crash/ANR, thermal and battery behavior.
- Verify each model artifact's immutable source revision, SHA-256, runtime compatibility, memory/context needs and commercial redistribution terms. A model family name in a registry is not proof that a model is installed, usable or licensed.
- The release pipeline proves a signed artifact and emulator upgrade, not a physical-device or commercial production acceptance test.
- Configure and test live authenticated inference providers and rate limits in staging. Keep all provider credentials in secret storage, not APKs or this public repository.
- Complete privacy policy, terms, support/security contact, accessibility review, SBOM, vulnerability response, staged rollout and rollback procedures.
- No Cloudflare deployment was performed in this continuation.

## Release decision

WASTI NEXUS 0.5.54 is a signed Android release with passing CI/release verification and a passing hosted-emulator upgrade/cold-start check. The Python orchestrator has improved tenant isolation and passing tests. The complete app and service ecosystem is **not yet certified production-ready**. The remaining gates above are real engineering and operational work, not optional polish.
