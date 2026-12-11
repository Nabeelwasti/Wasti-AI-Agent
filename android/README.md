# Android client

Native Kotlin + Jetpack Compose app with online single/Hybrid routing and a local GGUF inference path.

## Persistent shared GGUF storage

WASTI NEXUS stores installed model files in the user-owned shared folder:

`/storage/emulated/0/Documents/WASTI-NEXUS-Models/`

Enable Android **All files access** for WASTI NEXUS in Settings → Models & settings → Shared storage. This is required because the native inference runtime loads GGUF files by filesystem path. The folder is outside app-private storage, so uninstalling WASTI NEXUS does not remove the models. File Manager can browse the folder, and Termux can access the same files after running `termux-setup-storage`; the Termux path is `$HOME/storage/shared/Documents/WASTI-NEXUS-Models/`.

The app also discovers GGUF files placed directly in shared `Download/` and `Documents/` folders. Files in those folders are not deleted by the app's model-removal action. Google Drive remains an optional archive source; installing from Drive copies a verified model into the persistent shared folder.

## Connection modes

- **Auto (default):** tries the online gateway first. If the gateway URL/key is missing, the network request fails, or the gateway returns 408, 429 or a 5xx response, it falls back to the selected local GGUF model when one is loaded.
- **Online:** uses the configured HTTPS gateway only. Authentication/permission errors (401/403) remain visible rather than being silently hidden by local fallback.
- **Offline:** uses the local inference engine directly and does not call the gateway.
- Online conversation context is bounded and contains only prior online turns. Local-only and offline-fallback turns are not sent to the gateway.

## Storage-first model architecture and real memory limits

All catalogue model weights are files on the phone's built-in storage. The current managed location is `/storage/emulated/0/Documents/WASTI-NEXUS-Models/`; it is shared internal phone storage exposed through Android's shared-storage filesystem. It is not RAM, and it is not the same as the app-private `filesDir`. The folder is intentionally user-visible and Termux-accessible. Models remain after uninstall, subject to Android storage permissions. The app can also discover compatible GGUF files in Downloads/Documents and older app-private storage.

**Storage does not replace inference memory.** The runtime must still hold working tensors, compute buffers, tokenizer/context state and a KV cache in RAM (and possibly accelerator memory). A memory-mapped GGUF runtime can map model weights from storage and let Android page the required file-backed regions in as they are accessed; this can reduce eager loading, but it does not eliminate RAM pressure or make a model larger than the device's practical working set run smoothly. Android may reclaim pages, throttle or kill the process under pressure.

NEXUS therefore uses a **12-model library, one active native model at a time** design:
- Download and retain all compatible model files on storage; do not load all 12 into memory.
- Load only the selected model for inference; unload the previous model before switching.
- Keep partial downloads resumable and verify completed catalogue downloads before finalizing.
- Preflight available RAM and thermal/battery state; report a clear reason when a model is unsafe to load.
- Prefer small quantized models and modest context/prediction limits on low-memory devices.
- Treat model-file size as a storage requirement, not a RAM requirement or proof of runtime compatibility.

The current Arm AI Chat wrapper is based on llama.cpp and exposes one loaded GGUF engine with text generation. NEXUS does not currently expose a verified per-model context-size control or a supported way to keep twelve engines resident. We must not claim that internal storage makes RAM irrelevant. Device-specific memory-mapped behavior, context/KV-cache tuning, accelerator offload and performance must be benchmarked on the actual phone before changing the runtime's safety thresholds.

## Local inference

- Runtime: Arm AI Chat `com.arm:ai-chat:0.1.0`, an Android library built on llama.cpp.
- Model format: GGUF.
- Import: Android Storage Access Framework; selected GGUF files are validated and copied into the persistent on-device shared model folder `Documents/WASTI-NEXUS-Models/` (the phone's built-in shared storage, not RAM and not removable SD-card storage). Older app-private model files remain discoverable as a compatibility fallback.
- One-tap catalogue install: catalogue GGUF files download from their pinned public Hugging Face revisions without an AI/provider API key. The app supports HTTP Range resume into a `.part` file in the same on-device model folder, bounded size/storage checks, live progress, full-file SHA-256 verification, GGUF metadata validation and safe finalization that preserves an existing installation. Interrupted network transfers retain their partial bytes for retry; checksum- or metadata-invalid files are rejected and deleted.
- Model manager: multiple installed files can be selected, loaded one at a time, unloaded and removed.
- Runtime lifecycle: load, chat, unload and release native memory.
- Preflight: file size/storage checks and a conservative available-RAM estimate before model load.
- Offline requests use the local inference engine directly and do not call the gateway.

The first phone-sized candidate is Qwen2.5-0.5B-Instruct Q4_K_M (approximately 491 MB). See [../models/README.md](../models/README.md) for the pinned download workflow. The model is not bundled in the APK.


## Obtain the first model without Termux

Termux is **not required** to run NEXUS or perform local inference. The first Qwen2.5-0.5B Q4_K_M GGUF can be downloaded in the Android browser from an upstream model host:

- [Qwen official GGUF repository (Hugging Face)](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/tree/main)
- [Qwen GGUF on ModelScope](https://modelscope.cn/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF)

Choose the exact file `qwen2.5-0.5b-instruct-q4_k_m.gguf` (about 491 MB). The ModelScope page is an alternative host, not yet a checksum-verified mirror in the registry; use the pinned upstream SHA-256 in `models/registry.json` to verify the exact file before relying on it. The Android import flow currently validates GGUF metadata but does not yet compare the imported file against the registry SHA-256.

After the browser download completes, open NEXUS → **Offline → Import GGUF** and select the file from Downloads. NEXUS copies it into app-private storage. Keep at least 1 GB free after import. The guarded Python downloader remains an optional developer/reproducibility tool; it is not part of the Android runtime and does not require Termux on the phone if run on another computer.

**Current limits:** the first in-app one-tap installer is the verified Qwen 0.5B candidate only. Resume is available when the app is reopened and the user taps download again; this is not a background WorkManager transfer. A full multi-family catalogue, and automatic SHA-256 verification for manually imported files are not implemented. Device-level inference, speed, memory and thermal tests are still required.

## Online inference

Online inference is optional. Local model downloads and offline chat do not require a NEXUS API key. Configure the HTTPS gateway URL and a dedicated client bearer key only when you choose to use the protected gateway. The key is encrypted with Android Keystore AES-GCM. The gateway is a relay to owner-controlled self-hosted OpenAI-compatible providers; it does not perform Cloudflare Workers AI inference or host model weights. The repository CI verifies public gateway policy/health and protected unauthenticated access. A successful health check does not prove an authenticated chat round-trip or provider availability. The app can save and restore encrypted conversation snapshots locally and sync/restore ciphertext through the Worker using the configured GitHub token, but a live memory round-trip and cross-device recovery drill have not been verified. The passphrase is not stored or uploaded by NEXUS.

## Toolchain

- JDK 17
- Android Gradle Plugin 9.3.1
- Gradle 9.7.0
- Kotlin Compose plugin 2.4.21 (AGP built-in Kotlin)
- Android SDK 36 / Build Tools 36.0.0
- minSdk 33 (Android 13+)

Open `android/` in Android Studio or run the CI Gradle build. The native library integration has been compiled in CI. Real-device model load, offline generation, RAM/thermal behaviour and upgrade tests are still required before calling offline mode device-certified.


## Model health and chat experience (0.5.2)

- The selected app-private GGUF model is loaded automatically after launch, import or model selection; a manual load step is no longer the normal path. A failed load remains visible with the exact runtime error and a retry action.
- The Model Health panel lists all twelve catalogue entries and distinguishes loaded, installed-but-not-loaded, manually imported (GGUF metadata checked but pinned checksum not verified), incomplete transfer and not-installed states. A file in Downloads or a Drive folder is not yet installed into app-private runtime storage until imported/copied by NEXUS.
- Chat messages support text selection, copy actions, and editing a prior user prompt. Active local generation can be stopped; request progress shows task classification and completion/failure state.
- The current native Arm AI Chat integration loads one local GGUF model at a time and exposes text generation only. Text/code attachments (TXT, MD, CSV, JSON, XML, HTML, KT, PY, JS and LOG) are bounded to 128 KB each and are added to the local prompt context. JPEG/PNG/WebP images are bounded to 1 MB each, limited to two per request, and sent only to the configured online gateway; the gateway accepts them only when the selected provider is explicitly configured with the `vision` capability. Images are not sent in Offline mode. Local multi-model debate, offline vision, audio, document/PDF parsing, live inter-agent token streaming, background parallel agents and a full tool execution framework are not claimed as implemented. Online Hybrid can orchestrate only the distinct models actually configured on the connected gateway. UI progress reports actual workflow stages, not private chain-of-thought.
- Device-specific load success still depends on Android RAM, thermals and the exact GGUF. A catalogue file being present is not proof that its native runtime can initialize it; the status panel surfaces the load result.


## Multi-model collaboration activity (0.5.3)

- Online requests now display the collaboration metadata actually returned by the configured gateway: task/mode, trace ID, selected and participating models, synthesis model, duration, independent responses, peer reviews, and reported failures.
- The collaboration panel is expandable, selectable, and copyable. It does not fabricate hidden model reasoning; only provider outputs and orchestration metadata are displayed.
- Remote HTTP requests are cancellable by the Stop action. Cancellation closes the OkHttp call instead of waiting for the network read timeout.
- Collaboration traces are displayed after the gateway returns its response. The current gateway response is not an SSE live-progress stream; the UI does not pretend that model tokens or hidden reasoning are streaming.
- Hybrid collaboration requires at least two distinct, enabled and appropriately licensed models configured on the remote gateway. It is not a promise that all twelve on-device catalogue models run simultaneously.
