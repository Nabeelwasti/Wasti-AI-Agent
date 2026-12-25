# WASTI NEXUS Android client

Native Kotlin + Jetpack Compose application. Android is the primary product surface; a PC is not required.

## Current architecture

- Native GGUF inference uses Arm AI Chat `com.arm:ai-chat:0.1.0`, a llama.cpp-based Android binding.
- Optional `.litertlm` files use Google's pinned LiteRT-LM Android Kotlin runtime `0.21.0`; this is a separate container/runtime, not a GGUF converter or replacement for the existing GGUF path.
- LiteRT-LM initialization, conversation streaming and close operations are serialized on one dedicated background thread. Switching formats releases the previous heavyweight engine before loading the next. LiteRT-LM uses a minimum free-RAM admission floor, not a prediction that a multi-GB model will fit.
- The native bridge exposes text generation, not native function calling. For local agent-tool execution, NEXUS can use the optional same-phone Termux llama.cpp server when a compatible tool-capable build is configured. Otherwise native offline chat remains text-only.
- Only one heavyweight local model runtime is active at a time (GGUF or LiteRT-LM). Model files can remain on storage without being resident in RAM. Storage is not virtual RAM; memory mapping does not guarantee that every model fits or runs fast on a low-RAM phone.
- The optional Termux server runs on the same phone and is bound to loopback with a generated pairing token. It is an alternate runtime, not additional hardware.
- The optional HTTPS gateway is a separately configured remote inference route. Local/offline chat does not require a provider API key. Offline mode never sends prompts to the gateway.
- Runtime selection considers task compatibility, validated connectivity, metered status, available RAM, thermal state and battery. A route is never advertised as available without a compatible configured runtime.

## Persistent shared model storage

Managed GGUF files are stored in the user-visible shared folder:

`/storage/emulated/0/Documents/WASTI-NEXUS-Models/`

This folder is outside the app sandbox. Model files can therefore remain after uninstall and can be accessed by File Manager and, after `termux-setup-storage`, Termux at:

`$HOME/storage/shared/Documents/WASTI-NEXUS-Models/`

NEXUS also discovers compatible files in shared Downloads/Documents and legacy app-private locations. Its managed model-removal action is restricted to the NEXUS model folder; files in Downloads are not deleted by that action. Android All files access is a special permission and must be granted by the user in Android Settings when the selected feature requires it.

Google Drive is an optional archive/restore source through Android's Storage Access Framework. It is not an inference runtime. Restored model files are checked before installation. GitHub is used for versioned source, curated knowledge/manifests and optional client-encrypted memory snapshots; it is not a model-weight runtime or a vector database.

## Model lifecycle and device constraints

1. Download/import a model into shared storage.
2. Verify its file integrity and GGUF metadata where the chosen import path supports those checks.
3. Check task compatibility, available RAM and runtime admission requirements.
4. Load one model explicitly; the app does not load all catalogue models at startup.
5. Stop generation and release the prior native session before switching models.
6. Preserve model files if loading fails because of RAM, thermal pressure or a runtime incompatibility.

The file size is a storage requirement, not the model's complete runtime memory requirement. Inference also needs tensors, compute buffers, tokenizer/context state and a KV cache. Memory mapping can reduce eager copying but does not remove RAM requirements or guarantee smooth execution. Large models in the catalogue are not automatically suitable for a low-RAM phone.

## Implemented capabilities

- Local GGUF model catalogue and model-file management.
- Resumable pinned-revision model downloads with size/hash and GGUF validation for supported catalogue entries.
- Local chat, cancellation, streaming where supported, encrypted chat history and Markdown export.
- User-managed personal notes encrypted with Android Keystore; online sharing is separately opt-in.
- Bounded text, PDF, modern Office and OpenDocument extraction; scanned-PDF OCR has explicit page limits.
- Image OCR and coarse local labels. This is not full offline visual reasoning.
- User-triggered shared-storage search and encrypted document knowledge indexing. Index refresh is incremental on the next explicit scan; it is not a continuous filesystem watcher.
- Multi-stage document analysis with source/path/chunk evidence, bounded by extraction and scanner limits.
- Fixed allowlisted Android actions/tools with per-call confirmation, permission checks and encrypted local audit. LiteRT-LM structured tool requests return to NEXUS for explicit approval; automatic runtime execution is disabled. The native GGUF/Arm bridge remains text-generation-only. No arbitrary shell/root access, silent permission grants, direct SMS sending or direct calling.
- Optional online single-model tool loop and bounded Hybrid/batch orchestration through configured providers. Native LiteRT-LM tools, remote tool loops, external MCP calls and the Termux tool-capable route are distinct execution paths.
- External MCP Streamable HTTP is integrated into the remote/Termux agent tool loop: endpoint and optional Keystore-encrypted token, initialization/session handling, tool discovery, bounded schemas/results, per-call approval, encrypted audit and cancellation. It requires a user-configured external server and is not available as an Offline-mode dependency.
- An optional authenticated orchestrator task path persists task handles in an encrypted app-private journal and uses WorkManager for status/cancellation recovery. This is remote durable execution, not a general durable offline inference scheduler.

## Not yet certified / not implemented

- Native Android GGUF function calling and configurable native KV-cache/context controls.
- Native GGUF function calling is not exposed by the current Arm Android binding. A compatible Termux llama.cpp server can provide a separate local tool-capable route; without it, GGUF local chat remains text-only.
- General durable offline agent execution across process death/reboot, with local checkpoints, idempotency and recovery, is not yet implemented. The existing journal/WorkManager path is an opt-in remote orchestrator workflow.
- External MCP integration is implemented for the remote/Termux agent loop, but production interoperability still requires testing against the actual configured server, credentials, quotas and side-effect behavior.
- A bundled, pinned offline STT model/runtime with guaranteed language coverage, full-duplex voice assistant, wake-word/VAD pipeline and verified offline neural TTS. Audio-file transcription is available only when Android's on-device SpeechRecognizer accepts audio-source streaming and a compatible offline language pack is installed.
- Full semantic video understanding or audio/video alignment. Existing bounded video keyframe analysis is not equivalent to that.
- Offline semantic vision/VLM, image generation and on-device model training.
- Continuous background document watching and full-index cross-device restore.
- Physical Redmi Note 14 Pro / HyperOS acceptance, sustained thermal/battery profiling and reinstall/recovery drills. Hosted-emulator success does not close these device-specific gates.
- Live authenticated hosted-provider text/vision round-trip and customer-grade multi-tenant operational certification.

See [the Android storage and inference guide](../docs/ANDROID_STORAGE_AND_INFERENCE.md), [capability and permission matrix](../docs/ANDROID_CAPABILITY_MATRIX.md), [latest verified status](../docs/STATUS.md), [roadmap](../docs/ROADMAP.md), and [open-source ecosystem integration plan](../docs/OPEN_SOURCE_ECOSYSTEM_INTEGRATION.md).

## Build

Toolchain:
- JDK 17
- Android Gradle Plugin 9.3.1
- Gradle 9.7.0
- Kotlin Compose plugin 2.4.21
- Android SDK 36 / Build Tools 36.0.0
- minSdk 33 (Android 13+)

Open `android/` in Android Studio or use the repository CI Gradle workflow. A successful CI build verifies compilation and automated tests; it does not replace real-device acceptance.
