# WASTI NEXUS orchestration and compute

## Primary architecture

- Android native local GGUF engine — primary inference runtime.
- Optional Termux llama.cpp server bound to `127.0.0.1:8088` — second runtime on the same phone.
- Optional HTTPS hosted inference endpoint — third fallback for remote model execution.
- Optional future private PC/server endpoint — never a prerequisite.
- Python orchestrator with task classification, capability matching, commercial licence gates and sequential fallback.
- Google Drive SAF as the user-controlled archive for model weights, datasets, adapters and exports.
- Cloudflare Worker, if retained, is an optional relay/control plane. Workers AI inference is disabled; R2/KV/D1 and other Cloudflare storage are not used.

## Runtime decision order

1. Classify task capability: general chat, reasoning, coding, vision, image generation, speech-to-text, text-to-speech or training.
2. Read Android runtime state: validated internet, Wi-Fi/mobile-data transport, metered state, free RAM, battery, charging and thermal status.
3. Offline mode permits only native Android inference, then the loopback Termux server. It never uses the internet.
4. Auto mode first tries a compatible native model when measured RAM/thermal/battery headroom is safe.
5. If native inference is unsuitable, use a reachable and task-compatible Termux server.
6. Only when both local paths are unavailable or unsuitable may Auto use a configured HTTPS hosted inference endpoint.
7. A PC/server is an optional future endpoint, not a required stage or development prerequisite.
8. If no valid route exists, preserve the prompt and return a truthful blocked/unavailable result.

## Safety thresholds

- Native model loading uses a conservative estimate based on GGUF file size plus a fixed reserve; the actual native load check remains authoritative.
- Severe thermal status and critically low battery block new local loads even when a model is already loaded.
- Only one local chat model should be loaded at a time.
- Metered cellular internet is detected and called out. Model-weight downloads are never silently started by Auto inference.
- Termux server defaults to CPU-only, one parallel request, four CPU threads and a 2048-token context to reduce memory pressure on phones.
- Termux server binds to loopback only. Do not bind to `0.0.0.0` or expose it publicly.

## Provider fallback

The Python router selects only configured, enabled and licence-approved providers whose declared capabilities match the task. It tries candidates in priority order and reports failed agents. Vision, audio, image generation and training tasks fail closed if no matching specialist exists. A generic chat model is not silently substituted for a missing modality.

Provider configuration should declare `capabilities`, `license`, `license_status`, `commercial_allowed`, `enabled`, `priority`, `base_url`, `model` and optional `api_key_env`. Customer mode requires explicit commercial clearance and approved/verified licence status. Keep secrets in server-side secret stores.

## Multi-agent and multi-task scheduling

Hybrid mode sends the first-pass request to eligible agents concurrently (up to the configured 12-agent limit), then runs bounded parallel peer-review rounds and a final synthesis request. The authenticated orchestrator also exposes `POST /v1/tasks/batch` for up to eight independent tasks, with default batch parallelism four and a configurable hard clamp of eight. Each task returns an isolated result or safe error. Provider-side rate limits still apply.

Concurrency is intentionally resource-aware. NEXUS does not load multiple native GGUF models into the Redmi's 3 GB RAM at once. Native local inference remains single-model; Termux defaults to one request. Concurrent work across separate remote endpoints is possible only when those endpoints have capacity. A batch is a scheduler, not a source of extra RAM or compute.

## Hosted inference and long-running work

Cloudflare Workers AI is not currently enabled. The Worker relay is optional and has platform request/CPU/memory limits. Hosted inference can use a compatible free/open-weight endpoint when its current terms and quotas permit; never assume free hosting is permanent or unlimited. Remote execution is not virtual RAM: inference happens remotely and only bounded inputs/results are transferred. No task may silently switch to a paid endpoint. A PC/server is a future optional endpoint, not a dependency.

## Termux and Android boundary

Termux is a separate Android app sandbox. Its local llama.cpp server can use model files in Termux `$HOME/models`; it cannot silently read the Android app's private model directory. The Android app connects to the loopback server via `localhost`. Termux:API exposes selected APIs after their own permission flows; it does not bypass Android sandbox restrictions or grant unrestricted root/device control.

## Google Drive archive

Drive is the archive, not inference. Use SAF folder permissions; validate file size and SHA-256; atomically install verified artifacts into app-private storage. No Cloudflare object storage is introduced. Keep model manifests separate from the runtime model registry: a candidate is not downloadable until the exact artifact is pinned and verified.
