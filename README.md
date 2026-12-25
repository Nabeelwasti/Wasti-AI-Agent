# WASTI NEXUS

**One Android app. One monorepo. Local-first intelligence. Self-hosted models. Google Drive archive.**

WASTI NEXUS is a personal AI workspace with native Android GGUF inference, an optional Termux llama.cpp server, a self-hosted model orchestration API and an extended model/licence registry. It does not depend on Cloudflare Workers AI or any paid model-provider API for local inference.

The repository also includes a small ECC skill integration for compatible coding-agent runtimes. See [AGENTS.md](AGENTS.md) for the project agent workflow and [.agents/README.md](.agents/README.md) for the scope and attribution. These skills do not themselves provide model inference or automatically run subagents.

> **Latest verified signed Android release: WASTI NEXUS 0.5.66 (`versionCode 71`).** The signed APK and phone-friendly distribution ZIP are published in [release v0.5.66](https://github.com/Nabeelwasti/Wasti-AI-Agent/releases/tag/v0.5.66), built from main commit `76f2f777e28980b888aeeea0c3cb5b1938e049f9`. [Main CI](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/51794197697), [three-language CodeQL and alert inventory](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/51794197689), and [signed release plus hosted-emulator in-place upgrade](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/51794197625) all passed on that exact commit. The alert inventory reported zero open CodeQL alerts. This is a signed, CI-passing, emulator-upgrade-verified release—not physical Redmi/HyperOS certification or blanket production certification. See [current status](docs/STATUS.md) and [the device acceptance checklist](docs/REDMI_NOTE_14_PRO_ACCEPTANCE.md).

## Runtime hierarchy — Android first, no PC dependency

1. **Native Android inference (first):** choose a compatible installed GGUF using current free-memory, model-size, task, thermal and battery checks. Load only one local model at a time; model loading is user-initiated rather than automatic at app startup to avoid unexpected native-memory exhaustion. Use small quantized models and bounded context.
2. **Termux on the same phone (second):** use the optional loopback-only llama.cpp runtime when the native app runtime cannot serve the task or model. Termux is a separate runtime, not extra RAM or extra hardware.
3. **Online inference (third):** when internet is validated and both local routes are unavailable or unsuitable, use an explicitly configured HTTPS OpenAI-compatible hosted inference endpoint. Prefer genuinely free/open-weight hosting where available, but treat quotas, availability, account requirements and provider credentials as variable. Never silently incur charges.
4. **Optional PC/server (future only):** a user may add a private remote endpoint later. The app, setup, core features and releases must not require a PC.

The phrase "online virtual memory" is implemented as remote inference/offloading, not shared RAM: model execution happens on the remote host and only bounded prompts/results cross the network. A remote endpoint must advertise the required task capability. If no suitable endpoint is configured, report the limitation rather than claiming cloud memory exists.

Auto mode checks validated internet, Wi-Fi/mobile-data transport, metered status, available RAM, thermal state and battery before choosing a route. Offline mode never falls through to internet. Unsupported tasks such as image generation, speech or training are blocked unless an installed specialist runtime actually supports them. Local images support on-device OCR and coarse ML Kit labels; natural-language visual reasoning still requires a configured online vision-capable provider.

## Storage policy

Google Drive via Android Storage Access Framework is the sole user-controlled archive for model weights, datasets, LoRA adapters, evaluation reports and exported GGUFs. No Cloudflare R2/KV/D1 or other Cloudflare model storage is used. Drive is an archive, not an inference runtime.

## Implemented capabilities

- Native Kotlin/Jetpack Compose Android app with local GGUF model management, explicit, user-initiated model loading, per-model health state and offline chat.
- Optional Google LiteRT-LM 0.21.0 runtime for imported .litertlm models, alongside the existing GGUF/llama.cpp path. It uses one serialized engine/conversation and a minimum memory admission gate; GGUF and .litertlm are not interchangeable formats, and target-phone model compatibility still requires measured testing.
- Chat workspace with encrypted local history (Android Keystore AES-256-GCM), conversation search/rename/delete/Markdown export, safe Markdown rendering, selectable/copyable responses, prompt editing, Stop/cancellation and streaming for local plus explicitly selected remote models. Auto/Hybrid remote responses remain non-streaming.
- Bounded text/code, PDF (up to 500 pages and 200,000 extracted characters), DOCX/XLSX/PPTX and ODT/ODS/ODP attachments are extracted on-device. Scanned PDF pages use on-device OCR for up to 20 pages per import. Images receive local OCR and coarse visual labels, not full semantic captioning; image pixels are sent only to a configured online vision-capable self-hosted model. Legacy binary DOC/XLS/PPT remain unsupported. Audio attachments can be transcribed locally when the installed Android on-device speech service supports audio-source streaming and an offline language pack is installed. Explicit video attachments support up to 12 sampled keyframes with OCR/coarse labels and optional local soundtrack transcription; this is not full semantic video understanding.
- Direct resumable Hugging Face GGUF downloads to the shared `Documents/WASTI-NEXUS-Models` folder with pinned revision, exact-size/SHA-256 checks, GGUF validation and atomic installation. The shared model folder is intentionally outside the app sandbox so model files can survive app uninstall; Google Drive SAF is optional for archive/backup.
- Twelve original pinned model entries preserved in `nexus-model-catalog.json`.
- Task-aware Python orchestrator with `nexus-auto`, provider capability matching, explicit licence gates, task-specific priorities, circuit breakers and sequential fallback.
- Android runtime policy for network, metering, RAM, heat and battery-aware routing, plus task-aware selection among installed local GGUFs.
- Termux `llama-cpp` server setup and CLI, bound to loopback, authenticated with a generated local pairing token, one concurrent request and conservative defaults.
- In-app 50-entry model governance catalogue with creator, capability, licence, hosting, commercial status and source links.
- In-app third-party notices and full Apache-2.0/MIT licence texts.
- Optional Cloudflare Worker gateway with HTTPS-only self-hosted provider routing and an opt-in Workers AI adapter. Workers AI remains disabled unless the owner explicitly sets `NEXUS_WORKERS_AI_ENABLED=true`; its free daily allocation is limited and overage/plan restrictions apply, so it is not a guaranteed free or unlimited brain, licence/capability gates, request limits, customer-mode rate limiting, personal-memory isolation, provider-address SSRF checks, cancellable single-model SSE and validated OpenAI-compatible NEXUS function-call transport.
- Optional remote single-model agent loop with a fixed allowlist of 15 Android tools, explicit per-call approval, a four-round/eight-call cap, cancellation and encrypted local action audit. It includes one-time approximate location and seven-day Health Connect summary tools, both requiring per-call approval. Native LiteRT-LM structured tool requests are connected to the same allowlist, per-call approval dialog, bounded executor, cancellation and encrypted local audit. External MCP Streamable HTTP is integrated into the remote/Termux tool loop with session negotiation, discovery, bounded schemas/results, per-call approval, encrypted audit and cancellation; it requires a user-configured external server and is not an Offline-mode dependency. Tool execution is never automatic. The native GGUF/Arm binding remains text-generation-only; a compatible Termux server is a separate tool-capable local route. Arbitrary shell, password entry, direct SMS sending, direct calling, payments and permission changes are blocked.
- Contact-based calling and SMS use Android dialer/composer handoffs. SMS inbox and call history open their system apps but are not read by NEXUS.
- User-managed personal memory notes are AES-GCM encrypted with Android Keystore, explicitly saved/deleted by the user and retrieved by relevance. They are added to local prompts; online sharing is separately opt-in. This is retrieval memory, not autonomous model training.

## Model activation is deliberately gated

The 50-entry registry is not a claim that 50 weights are already downloaded or runnable. Each new model needs an exact official checkpoint, immutable revision, SHA-256, licence and usage-policy capture, runtime adapter, task-specific evaluation and device/server benchmark before it becomes installable. Large 27B–763B models are not phone downloads merely because they are open-weight.

Apache-2.0 and MIT weights can generally be used commercially with their required notices, but the model licence does not make hosted API inference free or unlimited. Usage policies, voice-pack licences, community licences, trademarks and third-party rights still matter. See [models/extended-model-registry.json](models/extended-model-registry.json) and [docs/MODEL_LICENSING_AND_HOSTING.md](docs/MODEL_LICENSING_AND_HOSTING.md).

## Optional future remote compute

A PC is not required. The optional remote HTTPS endpoint can later point to a private PC, rented server or compatible hosted inference service. Keep it unset unless a reachable provider has been configured and tested. See [orchestration and compute](docs/ORCHESTRATION_AND_COMPUTE.md).

## Open-source ecosystem integration

The capability-by-capability assessment of PocketPal AI, ChatterUI, Blorple, RunAnywhere, llama.cpp, MLC, Whisper, MCP and the other supplied projects is in [the Open-source Ecosystem Integration Plan](docs/OPEN_SOURCE_ECOSYSTEM_INTEGRATION.md). It separates reusable design patterns from embeddable runtimes and records the safety, licensing, hardware and validation gates. It does not claim that every reference app or model is integrated.

## Production handoff

See [the owner-facing production handoff checklist](docs/PRODUCTION_HANDOFF.md) for the exact remaining hosting, provider, physical-device, security and release steps.

## Current release and remaining gates

- Latest verified signed release: **0.5.66 / versionCode 71**, package `ai.wasti.nexus`, minimum Android 13 (API 33), target API 36. Exact source commit: `76f2f777e28980b888aeeea0c3cb5b1938e049f9`.
- [Signed release workflow](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/51794197625), [main CI](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/51794197697), and [three-language CodeQL](https://github.com/Nabeelwasti/Wasti-AI-Agent/actions/runs/51794197689) all passed. The hosted emulator upgraded the previous signed APK in place and observed the new app process alive for 15 seconds with no fatal exception or package ANR.
- APK SHA-256: `bc5d9d3f181f5d2eb4aab031bd3068a1f443c846edd00e58911627559b1a9130`. Download the signed APK and distribution ZIP from [release v0.5.66](https://github.com/Nabeelwasti/Wasti-AI-Agent/releases/tag/v0.5.66).
- CodeQL's exact-commit alert inventory reported zero open alerts. This is a point-in-time static-analysis result, not a penetration test or security certification.
- The deployed Worker remains a self-hosted-provider relay. No owner provider catalogue/secret is configured, so online inference is not a live customer service. Workers AI remains disabled unless separately configured and reviewed for billing/quota.
- Still-open production gates include physical Redmi/HyperOS acceptance, measured model/backend benchmarks, a dedicated pinned offline STT and neural TTS runtime, full semantic video understanding, native GGUF structured function calling, general durable offline-agent scheduling, live provider text/vision tests, production tenant isolation, operational monitoring, and backup/restore drills. MCP client code is integrated but still requires real-server interoperability testing.
- Do not label the entire product production-certified until the owner-dependent and hardware-dependent gates above are evidenced. See [STATUS.md](docs/STATUS.md), [ROADMAP.md](docs/ROADMAP.md), and [the production handoff](docs/PRODUCTION_HANDOFF.md).

## Chat workspace details

See [Chat features and storage boundaries](docs/CHAT_FEATURES.md), [verified implementation status](docs/STATUS.md) and [remaining release gates](docs/ROADMAP.md).

## Termux quick start

```bash
pkg update && pkg upgrade -y
pkg install -y curl python llama-cpp
mkdir -p "$HOME/models"
```

Copy one tested GGUF into `$HOME/models/`, configure `termux/env.example` as `~/.config/wasti-nexus/env`, then:

```bash
nexus server start "$HOME/models/your-model.gguf"
nexus server token
nexus models
nexus chat MODEL_ID "Hello in Urdu and English"
```

Replace `MODEL_ID` with the ID printed by `nexus models`. Paste the generated local pairing token into **Settings → Termux Local Server → Termux pairing token**. The Termux endpoint is stored separately from the optional HTTPS hosted-inference endpoint. This is local authentication, not an AI provider API key. See [termux/README.md](termux/README.md).

## Important limits

- A phone is not an unlimited GPU server. Android may terminate hot or memory-heavy processes.
- Termux runs on the same mobile hardware; it is an alternate runtime, not extra compute.
- Self-hosting avoids model-vendor token charges but still consumes hardware, power, bandwidth and maintenance.
- Colab free GPU sessions are not guaranteed and are not part of the core inference path.
- Do not expose llama-server on `0.0.0.0` or the public internet without a separate authenticated TLS reverse proxy and firewall.
- Android sandbox and Termux:API permissions remain in force. No unrestricted shell, root bypass or silent device control is claimed.
- Passing CI does not certify real-device inference quality, sustained thermals, battery life, Urdu quality or server uptime.

See [docs/STATUS.md](docs/STATUS.md), [docs/PROVIDER_SETUP.md](docs/PROVIDER_SETUP.md), [docs/FREE_HOSTED_INFERENCE.md](docs/FREE_HOSTED_INFERENCE.md) for quota-limited online fallback options, [docs/ORCHESTRATION_AND_COMPUTE.md](docs/ORCHESTRATION_AND_COMPUTE.md), and [docs/SECURITY.md](docs/SECURITY.md).
