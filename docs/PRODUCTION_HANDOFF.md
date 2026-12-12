# WASTI NEXUS — production handoff

**Latest signed Android build:** 0.5.28 (versionCode 33), source commit `d091fc26f486686bb4a9e9758400d93c455d361a`; follow-up source candidate 0.5.29 (versionCode 34) is pending CI/release checks.
**Purpose:** separate work that can be completed in source/CI from steps that require the owner's hardware, hosting decision or physical device.

## v0.5.28 document-index improvements

- Persistent encrypted index uses AES-256-GCM/Android Keystore and atomic persistence.
- Subsequent user-triggered scans reuse unchanged extracted text and reconcile changed/deleted files. This is incremental refresh, not a background watcher.
- File-search Open/Share actions are constrained to validated local hits and shared-storage-contained paths.
- PDF extraction ceiling is 500 pages / 200,000 extracted characters, with OCR still capped at 20 pages and each file input capped at 20 MB.
- Full multi-stage analysis of every indexed document and audio/video transcription remain unimplemented; see [roadmap](ROADMAP.md).

## What is already verified

- Exact-commit main CI [run 49017105358](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49017105358) passed Android debug build/JVM tests, Python/source validation, Worker checks and the deployed gateway policy smoke test.
- Three-language CodeQL [run 49017105360](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49017105360) completed successfully; findings still require individual alert triage.
- Signed release [run 49017105356](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49017105356) passed APK signature, metadata, ABI and alignment checks. Artifact `wasti-nexus-signed-release-apk` (ID `16635837379`) is available until 2027-01-11. Emulator verification is **NOT VERIFIED**: the hosted emulator timed out waiting to boot before upgrade/launch could run. A follow-up candidate increases the boot timeout to 600 seconds.
- The previous owner-signed 0.5.23 APK (`versionCode 28`) was built and its APK signature was verified by CI: [release run 46962708839](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/46962708839), artifact ID `15647864919`. Binary inspection confirms 0.5.23 and 0.5.24 both have the same compiled `extractNativeLibs=true` setting and signing certificate. The 0.5.24 manifest edit is not a proven cause. Version 0.5.25 restores the source declaration explicitly and adds package/SDK/ABI/alignment/manifest/SHA-256 checks plus an emulator upgrade test.
- The Cloudflare Worker has authentication, customer-mode rate limiting, encrypted-memory integration and a self-hosted-provider relay. Its current settings and bindings were inspected without reading secret values.
- Worker tests cover request validation, auth, rate limiting, provider endpoint checks, image handling, cancellation, memory boundaries and the NEXUS function-call protocol.
- Model-generated Android actions remain limited to a fixed allowlist and require an explicit user approval for each action.
- The Worker now rejects function calling unless the selected model explicitly declares the tools capability. This prevents a text-only model from being treated as an agent-capable model.

## Optional remote compute route (PC is not required)

See [Windows inference host setup](WINDOWS_INFERENCE_HOST.md). A safe PowerShell hardware diagnostic is included at `scripts/windows/diagnose-host.ps1`. Do not choose or download a 14B/30B/70B model until actual system RAM, GPU and VRAM are known. Recommended private route: LM Studio with API-token authentication on loopback, exposed only to the phone through Tailscale Serve HTTPS. Do not use Funnel or public router port forwarding.

The Android Auto router prioritizes native Android inference, then the Termux loopback runtime, then a configured HTTPS hosted inference endpoint. A PC may be configured as one optional remote host in the future, but the app does not require one. Termux auto-start is optional and disabled by default; it invokes only the fixed `nexus server start` command through RUN_COMMAND, requires explicit Android permission and `allow-external-apps`, and is attempted when the native Android route is unsuitable. It is preferred before online inference. See [Termux setup](../termux/README.md).

## Owner actions required before online AI is usable

### 1. Choose optional hosted inference (only after local routes)

The live Worker currently acts as a secure relay to owner-configured providers. The repository source also contains an optional Cloudflare Workers AI adapter and `[ai]` binding, but the runtime flag is off by default and that source has not been deployed or live-tested. Workers AI is hosted inference with a limited free daily allocation and metered/paid usage beyond it; it is not an unlimited free model host. Direct app-to-phone native/Termux inference does not require the Worker or a model-provider API key. The public Worker route for future products still requires a configured and tested provider.

The app's normal operation requires no PC. Native Android is first and Termux is second. A third hosted inference endpoint is optional and only used when local routes cannot safely handle the task. A PC/server can be added as a remote endpoint in the future.
- **Phone only:** use the app's native/offline GGUF runtime. No Cloudflare provider setup or vendor API key is needed. This is the simplest private option, but the model is limited by phone RAM, thermal and battery constraints.
- **Hosted GPU/server:** rent or use a server you control. Open-weight models may be free to download, but compute, electricity, storage, network and hosting are not automatically free.

Before selecting a host, record its OS, CPU, RAM, GPU and VRAM (if any), available disk, and whether it can remain online. Choose the model only after matching those resources to the model's documented requirements.

### 2. Provide the provider details (never send secrets in chat)

**This section is only for the public Cloudflare Worker/API route used by future products.** It is not required for direct WASTI NEXUS → Windows PC communication over Tailscale. For the direct route, use [the Windows inference host guide](WINDOWS_INFERENCE_HOST.md) and store the LM Studio token in the app's separate PC endpoint field.

For each provider, the configuration needs:
- A public HTTPS OpenAI-compatible base URL ending in /v1.
- The exact upstream model ID returned by that server.
- A provider bearer token, if the server requires one.
- Exact model checkpoint/revision and licence evidence.
- Confirmed capabilities: chat, and only when actually supported, vision and/or tools.

In Cloudflare Worker settings, add the non-secret NEXUS_PROVIDERS_JSON variable using the schema in [Provider setup](PROVIDER_SETUP.md). Add the provider token as the Worker secret named by that provider's api_key_env. Keep the existing NEXUS_API_KEY, NEXUS_GITHUB_TOKEN, NEXUS_RATE_LIMIT, customer deployment mode and memory settings. Do not replace or remove them. If considering Workers AI, first review the current Cloudflare pricing and model restrictions; only enable `NEXUS_WORKERS_AI_ENABLED=true` after an explicit billing/quota decision and a tested deployment.

Do not paste the provider token, master NEXUS key, GitHub token or keystore passwords into a public issue, repository file or chat. The provider endpoint and model ID are safe to share; secrets belong in Cloudflare's secret manager.

After configuration, test in this order:
1. GET /healthz returns healthy.
2. Authenticated GET /v1/models lists only the expected approved model IDs.
3. An authenticated text prompt succeeds through the app.
4. A small image test succeeds only for a verified vision model.
5. Function calling succeeds only for a tested model declaring tools; each Android action still requires approval.
6. Configure at least two distinct approved models before enabling Hybrid.

### 3. Test on the actual Redmi Note 14 Pro

Download the signed APK from [release workflow run 49017105356](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/49017105356), artifact `wasti-nexus-signed-release-apk` (ID `16635837379`), and extract the APK from the ZIP. CI verified the permanent-key signature, metadata, ABI and alignment. The emulator test is marked NOT VERIFIED because the hosted emulator timed out before boot completed. Install it as an upgrade over the existing NEXUS installation; do not uninstall first or clear app data. The artifact expires 2027-01-11. The app now stores the PC bearer token and Termux pairing token separately, both encrypted with Android Keystore.

Run this checklist and report any failure with the screen recording or exact error text:
- App opens; existing chat history and settings remain present.
- Install one compatible GGUF, load it, chat in airplane mode, stop generation, switch model and reopen the app.
- Test large-model load rejection and low-memory behaviour without repeatedly forcing the phone to crash.
- Test Wi-Fi, mobile data, airplane mode and network loss during generation.
- Test text, PDF, scanned PDF, Office and image attachments within documented size/page limits.
- Test reminders, reboot restoration, notification access, contact lookup, dialer/SMS handoff, location, Health Connect, PackageInstaller, PiP and split-screen.
- Revoke each granted permission in Android Settings and reopen the related feature; the app should fail safely and explain what is missing.
- Test personal memory add, retrieve, delete and clear. Confirm online-memory sharing remains off unless deliberately enabled.
- Test app upgrade without uninstalling and confirm signing identity is unchanged.

Some Android/HyperOS features can behave differently on physical hardware. A CI APK build cannot certify them.

## Security and operations before customer launch

- Review GitHub Security → Code scanning alerts. A successful CodeQL workflow means analysis ran; it does not prove there are zero alerts.
- Decide whether NEXUS is personal-only or will serve other users. Customer deployment needs tenant identity/isolation, scoped client keys, quotas, abuse controls, data retention/deletion rules and an incident-response owner.
- Establish provider uptime/monitoring, request and cost limits, backups and a recovery drill for encrypted memory.
- Back up the Android release keystore in at least two secure offline locations. Losing it can prevent future signed upgrades.
- Keep model checkpoint, revision, licence and capability evidence for every model. Do not advertise unverified models or modalities.

## What cannot be completed remotely

No agent can honestly perform the final Redmi/HyperOS acceptance test without the physical phone, and no online model can be enabled without an inference host and its configuration. Those are real external dependencies, not missing code switches. Until these gates pass, describe 0.5.28 as a **signed, emulator-verified release candidate**, not a fully production-certified product.
