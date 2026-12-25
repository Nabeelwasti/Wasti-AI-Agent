# WASTI NEXUS — Mobile AI architecture research and upgrade plan

**Purpose:** guide a safe Android-first upgrade for a phone that has ample built-in storage but limited RAM. This document distinguishes implemented behavior from future work.

## 1. Non-negotiable hardware truth

Model weights can be stored on flash storage. Inference still requires working memory for active weight pages, compute buffers, token/context state and the key/value (KV) cache. Memory mapping can avoid eagerly copying every model byte into anonymous heap memory, but it does not turn flash storage into RAM. Random reads from flash are slower than RAM; page faults, Android memory pressure, thermal throttling and process limits still apply.

A catalogue of twelve models should mean **twelve models available on storage**, not twelve models loaded concurrently. The supported safe default is one active native GGUF engine. Switching models should unload and release the old engine before loading the new one. Never promise that all twelve can run simultaneously on a low-RAM phone.

## 2. Current repository facts

- Android client uses Kotlin, Jetpack Compose and Arm AI Chat `com.arm:ai-chat:0.1.0`, a llama.cpp-based Android library.
- Model weights are managed in the shared built-in phone storage folder `Documents/WASTI-NEXUS-Models`; Android exposes this through shared storage. It is not RAM and is not app-private `filesDir`.
- Shared storage is intentional: users and Termux can access the same files, and model files can survive app removal. The app also scans Downloads/Documents and retains an app-private compatibility fallback.
- The UI exposes a twelve-entry catalogue; catalogue files are individually downloadable/archivable. The native engine loads one model at a time.
- Current native integration exposes text generation. Native GGUF function calling, parallel native agents and a full native tool executor are not implemented.
- The app has a RAM preflight estimate and runtime load/unload lifecycle. The estimate is conservative and is not a measured guarantee.
- Optional LiteRT-LM is implemented as a separate .litertlm runtime. Its structured tool requests return through the NEXUS allowlist, explicit per-call approval, encrypted audit and bounded executor; automatic tool execution is disabled. This does not add native GGUF function calling. The separate optional MCP client is integrated into the remote/Termux agent tool loop; it is not a local GGUF runtime capability or an Offline-mode dependency.
- The wrapper integration currently does not expose a verified user-selectable context/KV-cache setting. Do not invent or display a context control until the underlying library exposes and tests it.

## 3. Research findings from maintained projects

### llama.cpp

The upstream Android guide demonstrates loading GGUF from an app-private file path or a local file and explicitly warns that context size must be kept reasonable because memory can spike and kill the process. The upstream server documents memory-mapped loading, lazy tensor reads, KV-cache data types and optional locking. Memory mapping is a loading strategy, not a promise of zero RAM use; locking a mapping explicitly keeps pages resident and increases RAM pressure.

### Arm AI Chat

Arm's Android guide describes GGUF metadata parsing, a high-level inference facade, model loading and Kotlin Flow token generation. NEXUS already uses this family of integration. Keep this as the stable baseline until a tested benchmark proves a replacement is better on the target handset.

### PocketPal AI

PocketPal's public documentation demonstrates useful mobile UX patterns: model downloads and model switching, full-response copy icon, long-press copy of a paragraph, editing a user prompt followed by regeneration, retry, personalized system prompts, and on-device benchmarking. Adopt the interaction patterns, not unverified assumptions about its internal runtime.

### Google AI Edge / LiteRT-LM

Google's LiteRT-LM is a credible future second runtime to evaluate for supported converted model formats. Its published capabilities include CPU/GPU/NPU execution, multimodal models, embeddings and constrained tool use. It is not a drop-in GGUF replacement: model conversion, supported architecture coverage, runtime packaging and handset-specific compatibility must be tested first.

### MLC LLM

MLC's Android docs demonstrate pre-converted model packages and explicitly tune context-window and prefill chunk sizes to control memory. Its documentation also emphasizes real-device GPU testing and notes that larger models need more accelerator memory. Treat it as a separate optional backend experiment, not an automatic replacement for GGUF.

## 4. Recommended NEXUS architecture

### Model library (storage layer)
- Keep all twelve supported catalogue weights on built-in storage when the user chooses to download them.
- Show file size, checksum state, download/resume state, installed state, load state, last-used time and compatibility notes per model.
- Verify catalogue SHA-256 and GGUF metadata before marking an install as verified.
- Use temporary `.part` files, HTTP Range resume, atomic finalization and sufficient-free-space checks.
- Never delete an original file from Downloads/Documents without an explicit user action.
- Add a safe cleanup view for partial files and unused cached assets; do not auto-delete user model weights.

### Inference manager (RAM layer)
- Enforce one native model loaded at a time.
- On switch: stop active generation, await cancellation, release the previous engine, re-check RAM/thermal state, then load the requested model.
- Use runtime-supported mmap/lazy loading only when the exact Arm AI Chat build exposes it; verify with source/API inspection and device profiling.
- Do not use `mlock` on low-RAM devices.
- Add adaptive prefill/prediction limits only through a supported engine API. Avoid arbitrary native flags that the wrapper does not expose.
- Keep the UI responsive: perform file I/O and model load/unload off the main thread, show progress and a cancellable state where the runtime supports cancellation.
- On OutOfMemoryError, release native resources, preserve the downloaded model file, and explain that the file is installed but cannot currently run with available memory.

### Smart routing
- Choose a small compatible local model for general tasks on low-memory devices.
- Route vision, audio, image generation, training and unsupported tool calls to an explicitly configured compatible backend; otherwise explain that the capability is unavailable offline.
- Prefer remote inference only in Auto/Online modes and only through user-configured endpoints. Offline must never use network.
- Do not silently send private chat, files or memory to remote providers.

### Chat experience
- Use compact icon-only message actions with accessibility labels and touch targets.
- Copy the full assistant response, copy user prompt, edit user prompt, and regenerate the previous answer as separate actions.
- Long-press/select text for partial copy; preserve Markdown text when copying the full response.
- Show a brief, non-intrusive copied confirmation.
- Add retry/regenerate cancellation, per-message timestamps/model attribution, and response feedback only after the core controls are stable.

### Benchmarks and diagnostics
- Benchmark each model on the actual device after load: load time, prompt processing time, tokens/second, peak process PSS/RSS where available, Android available RAM before/after, thermal state and battery impact.
- Run repeatable prompts with fixed context and sampling settings. Never infer performance from model file size alone.
- Persist only local diagnostic summaries unless the user explicitly exports them.
- Use test results to build a device compatibility tier; do not hard-code a model as supported solely from its parameter count.

## 5. Phased delivery gates

1. **UX and documentation:** accessible icon controls, clear storage-vs-RAM documentation, and no false claims.
2. **Storage correctness:** audit every model import/download/archive/delete path; prove checksum, resume, atomic finalization and uninstall persistence.
3. **Runtime lifecycle:** add tests for stop/unload/switch/reload and low-memory failure handling.
4. **Device benchmark:** run all twelve candidates individually on the target handset; record successful load and stable generation, not just download success.
5. **Runtime comparison:** benchmark the implemented LiteRT-LM adapter against the GGUF/Arm runtime on the target handset. Compare memory, tokens/sec, stability, ABI size, supported model formats and maintenance burden. A direct llama.cpp JNI replacement remains a separate experiment.
6. **Agent capabilities:** LiteRT-LM structured tool requests are implemented behind per-action approval and encrypted audit. Native GGUF function calling remains future work until the selected Android GGUF runtime exposes a verified structured-call API. MCP client code is already integrated into the remote/Termux agent loop; test real external servers, authorization, schemas, cancellation and side effects before production interoperability claims.
7. **Release certification:** CI, CodeQL triage, signed APK verification, in-place upgrade test, and physical-phone smoke test.

## 6. Acceptance criteria

- Copy and edit controls are icon-based, discoverable by TalkBack, and have at least 48dp touch targets.
- The user can retain all twelve catalogue files on phone storage without loading them into memory.
- Only one native model is loaded at a time; switching releases the prior engine before loading the next.
- The app never claims that storage eliminates RAM requirements.
- A model is marked **installed** only after checksum and metadata verification; **ready** only after successful runtime load.
- Low-memory failures do not corrupt or delete installed model files.
- Every claimed performance improvement is backed by a repeatable target-device benchmark.

## References

- llama.cpp Android guide: https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md
- llama.cpp server loading, mmap and KV-cache options: https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md
- Arm AI Chat Android guide: https://github.com/arm/ai-chat/blob/master/docs/android.md
- PocketPal AI project and UX documentation: https://github.com/a-ghorbani/pocketpal-ai
- Google LiteRT-LM overview: https://developers.google.com/edge/litert-lm/overview
- Android LiteRT deployment: https://developer.android.com/ai/custom
- MLC LLM Android deployment and memory overrides: https://llm.mlc.ai/docs/deploy/android.html
- Android accessibility and touch-target guidance: https://developer.android.com/guide/topics/accessibility/principles

## 7. LiteRT-LM second runtime

WASTI NEXUS now has an optional LiteRT-LM path for imported .litertlm files, alongside the existing GGUF/Arm AI Chat path.

- Google marks the MediaPipe LLM Inference API as maintenance-only and recommends LiteRT-LM for new work. NEXUS therefore uses the LiteRT-LM Kotlin Android runtime, pinned to 0.21.0, rather than adding the legacy tasks-genai dependency.
- GGUF and .litertlm are separate formats. A GGUF file cannot be loaded by LiteRT-LM simply by changing its extension; use a genuine LiteRT-LM container from a supported model release.
- Model import accepts both extensions. GGUF still receives GGUF metadata validation. LiteRT-LM's full container/architecture validation occurs when its Engine initializes; the app does not claim that filename/size alone proves compatibility.
- LiteRT-LM uses a single dedicated background executor for Engine initialization, Conversation streaming and release. Switching from GGUF to LiteRT-LM closes the old engine first, and switching back releases LiteRT-LM first.
- CPU is the conservative initial backend. GPU/NPU acceleration is not enabled automatically because delegate support, driver availability, native buffer allocation and thermal/memory behaviour vary by device. A later measured device profile can safely enable a faster backend.
- The LiteRT-LM route uses a 768 MiB minimum free-RAM admission floor rather than multiplying the file size by a guessed factor. This is only a minimum launch gate; it is not a claim that a 4.9 GB model fits in 2 GB RAM. The engine may still fail or Android may terminate the process.
- The app keeps the selected model on shared storage. Runtime cache is app-private and disposable. No model weights are bundled into the APK.
- android:largeHeap is not enabled: it changes the ART heap ceiling, not the native/GPU memory budget controlled by Android's memory manager. A foreground service is also not a way to bypass LMK and is not appropriate for foreground-only interactive generation.
- The existing Arm AI Chat GGUF binding does not expose verified mmap, mlock, KV-cache type or context controls. NEXUS does not inject unsupported flags or claim Q8 KV cache without a real runtime API.

### Required device benchmark

Before marking LiteRT-LM as device-certified, test each exact .litertlm model on the Redmi Note 14 Pro and record model SHA-256, runtime version, backend, Android/HyperOS build, free RAM, peak process RSS/PSS and GPU memory where available, load time, first-token latency, decode tokens/sec, context length, thermal state, battery impact, OOM/crash result and repeat-load behaviour. Keep the previous signed APK for rollback. Do not use the 2 GB RAM anecdote or another phone's benchmark as a compatibility guarantee.

