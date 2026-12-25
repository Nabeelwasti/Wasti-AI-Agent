# Open-source ecosystem integration plan

Updated: 2026-12-25  
Scope: WASTI NEXUS Android-first product, one shared brain API, optional same-phone Termux runtime.

## Executive decision

WASTI NEXUS should adopt proven **capabilities and compatible interfaces**, not bundle every referenced application or inference engine into one Android APK. PocketPal AI, ChatterUI, Open WebUI, AnythingLLM, Jan and GPT4All are complete applications or workspace layers; they are useful architectural references and possible API peers, not libraries that can be copied into NEXUS as a feature toggle. llama.cpp, LiteRT-LM, MLC LLM, whisper.cpp and selected voice runtimes are engine candidates. Each engine needs its own adapter, ABI/build footprint, model-format validation, lifecycle policy, licence review and device benchmark.

The target phone is a low-memory Android device. Its native NEXUS runtime intentionally loads one GGUF model at a time. Parallelism belongs in bounded independent remote tasks, queued local tasks, or separately provisioned runtimes; attempting to keep every local model or agent resident simultaneously is unsafe and does not create additional RAM.

No upstream source code, model weights, voice packs or application assets are copied by this plan. Any future vendoring requires an exact upstream revision, compatible licence, preserved notices, security review and reproducible build.

## Existing NEXUS foundation (repository evidence)

- Native Kotlin/Jetpack Compose client and GGUF inference through Arm AI Chat, a llama.cpp-based Android binding.
- Optional same-phone Termux llama.cpp server, loopback-only and authenticated with a generated pairing token.
- Local-first runtime policy with network validation, metered-network, RAM, thermal and battery inputs. Offline mode does not fall through to the network.
- One native model loaded at a time; models remain files on storage and still require runtime RAM/KV-cache memory.
- Encrypted local chat, user-managed personal notes, encrypted document knowledge index and user-triggered incremental document indexing.
- Bounded multi-stage document analysis with path/chunk evidence; extraction limits and unsupported formats are disclosed.
- Fixed Android tool allowlist with explicit per-call approval and encrypted audit. Native LiteRT-LM structured tool requests use the same approval-gated executor; the native Arm/GGUF binding remains text-generation-only, so GGUF tool tasks need a compatible Termux runtime.
- Optional Cloudflare gateway and Python orchestrator. Hybrid provider fan-out and `POST /v1/tasks/batch` support bounded parallel remote tasks; this is not simultaneous native multi-model inference on the phone.
- Model and licence registry separates candidate, blocked, approved, installable and device-validated states. Registry presence does not mean a model is downloaded or runnable.

See [ARCHITECTURE.md](ARCHITECTURE.md), [STATUS.md](STATUS.md), [ROADMAP.md](ROADMAP.md), [ANDROID_CAPABILITY_MATRIX.md](ANDROID_CAPABILITY_MATRIX.md), and [ORCHESTRATION_AND_COMPUTE.md](ORCHESTRATION_AND_COMPUTE.md).

## Reference projects: what to reuse and what not to bundle

| Project | Useful capability pattern | NEXUS integration decision |
|---|---|---|
| PocketPal AI | GGUF discovery/download, hardware-aware model UX, conversation/model state, voice pipeline patterns | Reuse UX and lifecycle ideas. Keep NEXUS's own verified downloader and model store; do not import PocketPal's private app runtime or data. Evaluate its exact native engine dependencies before considering code reuse. |
| ChatterUI | Provider switching, sampler controls, prompt templates, character-card import | Add compatible sampler/template controls only where the selected NEXUS runtime exposes them. Character-card import is a separate product feature, not an inference engine. |
| Blorple | Flutter-based local chat, RAG and connector patterns | Treat as a competing application architecture/reference. Do not embed a second Flutter app into the native Kotlin APK. Reimplement interoperable features natively or connect through a documented API. |
| RunAnywhere SDKs | Modular Android/C++ edge inference and speech/vision pipelines | Highest-priority alternate-runtime research candidate. Prototype behind a runtime interface; do not replace the working GGUF path until device benchmarks and APK/ABI impact justify it. |
| llama.cpp | GGUF execution, server API, grammar/constrained output, KV-cache and multimodal server evolution | Keep as the principal GGUF engine family. Use only options exposed by the actual Android binding; Termux server can expose its own supported server features. Native structured tool calling remains a tracked gap. |
| llama.rn | JNI/NDK integration patterns for React Native | Not directly useful to this Kotlin/Compose app. Borrow JNI lifecycle/build lessons only; do not add React Native solely to consume this binding. |
| MLC LLM | Compiler-based Android GPU/NPU execution | Experimental alternative for supported converted model formats. It is not a drop-in GGUF backend. Prototype separately and benchmark on target GPU/driver before shipping. |
| Ollama | Model lifecycle and OpenAI-compatible API conventions | Treat as an optional remote/local endpoint if reachable and compatible; not an Android runtime dependency. |
| Jan, GPT4All, KoboldCpp, LocalAI | Local API contracts, model lifecycle, prompt/session and tool UX patterns | Optional endpoint peers only after real capability probes. Do not label a peer as supported merely because it implements some OpenAI-compatible routes. |
| Open WebUI, AnythingLLM | Workspace/RAG/pipeline UX, knowledge collections and tool orchestration | Reference for information architecture. NEXUS already owns its mobile UX, encrypted local index and orchestrator; do not bundle a second web application into the APK. |
| whisper.cpp | Offline speech recognition engine | Candidate for a bounded on-device STT adapter. Validate Android ABI, model size, Urdu/Roman Urdu/English quality, latency, battery and thermal behavior. |
| Kokoro / Kitten / Android TTS | Speech synthesis choices | Candidate TTS adapters. Voice/model licences and language coverage must be reviewed individually; English voice quality is not evidence of Urdu support. Android system TTS remains the safe baseline. |
| OpenManus, AIlice, AutoGPT | Goal decomposition, task graphs and iterative verification | Reuse bounded planning/evaluation patterns, not unrestricted shell/browser agents. NEXUS device actions remain allowlisted and approval-gated. |
| MCP | Standardized tool discovery and invocation | A Streamable HTTP client is integrated into the remote/Termux agent tool loop: initialization/session negotiation, tool discovery, bounded JSON schemas and results, namespaced definitions, per-call user approval, encrypted audit and cancellation. It is optional and requires a user-configured external server; there is no in-app MCP server, OAuth discovery or multi-server orchestration. Production interoperability still needs tests against real servers and credentials. It does not add native GGUF function calling or an Offline-mode dependency. |

Official upstream repositories supplied for evaluation:
- https://github.com/a-ghorbani/pocketpal-ai
- https://github.com/Vali-98/ChatterUI
- https://github.com/blorpleapp/blorple
- https://github.com/RunanywhereAI/runanywhere-sdks
- https://github.com/ggml-org/llama.cpp
- https://github.com/mybigday/llama.rn
- https://github.com/mlc-ai/mlc-llm
- https://github.com/ollama/ollama
- https://github.com/menloresearch/jan
- https://github.com/open-webui/open-webui
- https://github.com/Mintplex-Labs/anything-llm
- https://github.com/nomic-ai/gpt4all
- https://github.com/mudler/LocalAI
- https://github.com/LostRuins/koboldcpp
- https://github.com/ggml-org/whisper.cpp
- https://github.com/FoundationAgents/OpenManus
- https://github.com/myshell-ai/AIlice
- https://github.com/Significant-Gravitas/AutoGPT
- https://github.com/menloresearch/jan
- https://github.com/open-webui/open-webui
- https://github.com/Mintplex-Labs/anything-llm
- https://github.com/nomic-ai/gpt4all
- https://github.com/mudler/LocalAI
- https://github.com/LostRuins/koboldcpp
- https://github.com/ollama/ollama

## Open-weight model families

The supplied model names — Meta Llama 3.1/3.2/3.3, Alibaba Qwen 2.5/Coder/Qwen 3.x, DeepSeek-R1/V3, Mistral 7B/Nemo/Small, Google Gemma 2/3 and Microsoft Phi-3.5/Phi-4 — are **weight families**, not inference engines or ready-to-install Android packages. A family name does not identify an exact tokenizer, chat template, quantization, multimodal projector, immutable revision or licence.

NEXUS must continue to gate each exact checkpoint separately:
- Pin the official or explicitly attributed GGUF/converted repository and immutable revision.
- Record exact file size, SHA-256, architecture, tokenizer/template and any projector or companion files.
- Preserve the base model and quantizer/converter licences and all NOTICE/acceptable-use terms.
- Treat custom/community licences and gated weights as review-required; do not infer commercial rights from a model family or from a third-party GGUF repository's licence badge.
- Keep workstation-scale models such as DeepSeek-V3-class checkpoints out of the phone catalogue unless the measured working set is demonstrably safe. Use a separately configured server only when the owner has explicitly provisioned one.
- Mark a model installable only after runtime-format validation; mark it device-supported only after a real target-device load, generation and thermal/battery test.

The existing 50-entry governance registry is a candidate/review catalogue, not proof that every named family or checkpoint is downloaded, licence-approved, supported by the current Android binding or usable on the target phone.

## Architecture required before adding more engines

Define a stable internal runtime contract before introducing a second native engine:

1. `RuntimeDescriptor`: runtime ID/version, supported ABIs, model formats/architectures, task capabilities, license/notice, context limits and required assets.
2. `ModelArtifact`: exact upstream repository, immutable revision, filename, size, SHA-256, tokenizer/projector companions, quantization, licence and provenance.
3. `RuntimeAdmission`: available RAM, model working-set estimate, context/KV-cache budget, thermal/battery state, storage headroom and concurrent native work.
4. `InferenceSession`: one owner for load/generate/cancel/unload; deterministic release on model switch, activity/process lifecycle and errors.
5. `CapabilityProbe`: test actual structured output, tool calls, vision, audio, streaming, cancellation and parallel requests independently. Do not infer one capability from another.
6. `TaskScheduler`: bounded queue, priorities, cancellation, per-task resource budgets and truthful partial-failure reporting. A phone-local queue is not an unlimited multi-agent executor.
7. `ToolBroker`: validated schemas, user-visible consent, allowlisted handlers, permission preflight, postcondition verification, audit and cancellation. Model output is untrusted input.
8. `KnowledgeProvider`: local encrypted index, source provenance, chunk references, deletion propagation and explicit remote-sharing consent.

Keep Android storage, inference memory and remote compute distinct. Never describe disk as virtual RAM, Termux as extra hardware, or remote inference as local/offline execution.

## Delivery phases and acceptance gates

### Phase A — release baseline and inventory
- [x] Merge the signed-release emulator invocation and install-resilience fixes.
- [x] Confirm no open pull requests remain at the current inventory check.
- [ ] Confirm post-merge main CI, signed release, emulator upgrade evidence and CodeQL scans on the exact main SHA.
- [ ] Reconcile stale release/version claims in README and Android handoff docs.
- Acceptance: exact main SHA, green required workflows, signed APK artifact, emulator report explicitly containing PASS, and no unresolved high/critical security alert.

### Phase B — runtime contract and benchmark harness
- [ ] Add the runtime/model/session contracts without changing the current default engine.
- [ ] Add deterministic capability-probe tests and adapter contract tests.
- [ ] Record model-load time, tokens/sec, peak PSS/RSS, RAM headroom, temperature and battery delta on the Redmi Note 14 Pro.
- Acceptance: baseline metrics exist for current native and Termux routes; failure paths unload native resources and preserve model files.

### Phase C — audio
- [ ] Prototype whisper.cpp or a compatible RunAnywhere STT adapter behind the runtime contract.
- [ ] Add explicit microphone/file consent, bounded audio duration/size, cancellation and offline guarantees.
- [ ] Evaluate Urdu, Roman Urdu, English, mixed-language and noisy-factory speech.
- [ ] Add a TTS adapter only after voice licences and Urdu voice quality are verified.
- Acceptance: real offline STT/TTS tests on the target phone; no unsupported-language or battery claims.

### Phase D — structured local tools and MCP
- [x] Expose constrained structured tool requests through the LiteRT-LM adapter, returning every proposed call to NEXUS for explicit approval, encrypted audit and bounded local execution.
- [x] Retain the compatible loopback Termux llama.cpp route for GGUF-based local tool requests; native Arm/GGUF function calling remains unavailable.
- [ ] Add a formal MCP client as a separate layer; begin with trusted loopback servers and explicit allowlists.
- [ ] Add server identity, transport restrictions, schema validation, per-tool consent, timeouts, cancellation, audit and postcondition verification.
- Acceptance: malicious/oversized schemas, prompt-injection attempts, server disconnects and denied permissions cannot trigger unapproved actions.

### Phase E — knowledge/RAG
- [x] Encrypted local document index and user-triggered incremental refresh are present.
- [x] Multi-stage document analysis and evidence-linked reporting are present with bounded extraction.
- [ ] Add background/incremental file-change detection only with a battery-conscious Android-compatible lifecycle and user-visible permission scope.
- [ ] Add local embeddings/vector retrieval only after measuring memory/storage and providing deterministic lexical fallback.
- [ ] Add deletion propagation, re-index recovery and index export/restore policy.
- Acceptance: every generated claim cites a source path and chunk; stale/deleted files are not returned; offline queries never upload document text.

### Phase F — multi-agent scheduling and multimodal
- [x] Bounded remote Hybrid fan-out and independent batch-task API are present.
- [ ] Add persistent task queue, retries with idempotency, progress events and per-task budgets.
- [ ] Keep phone-local tasks sequential unless the measured runtime/device budget proves safe bounded concurrency.
- [ ] Add VLM, audio/video semantic understanding and image generation only through verified specialist backends.
- Acceptance: simultaneous independent remote tasks return isolated results; one failure does not corrupt siblings; local battery/RAM limits remain enforced.

### Phase G — release and operations
- [ ] Redmi physical-device acceptance: install/upgrade, model download/resume, app uninstall/reinstall storage survival, offline mode, permissions, process death, low storage, heat and battery.
- [ ] Encrypted backup upload/restore after reinstall and recovery on a second device.
- [ ] Authenticated hosted-provider text/vision round trips, customer isolation, rate limits, logs, monitoring and incident-response drills.
- [ ] Dependency/licence review and third-party notice validation for every added engine/model/voice.
- Acceptance: all advertised features have reproducible test evidence; unsupported features remain clearly marked unavailable.

## Explicit non-goals

- Do not bundle every listed desktop/mobile application into one APK.
- Do not run all models simultaneously on the phone or promise unlimited background agents.
- Do not enable paid APIs, Workers AI billing, or metered hosted services without an explicit owner decision.
- Do not add arbitrary shell, unrestricted browser automation, root bypass, silent permission grants, SMS sending, calling, payments or destructive device actions.
- Do not label a model open-source solely because its weights are downloadable; evaluate code, weights, licence, acceptable-use terms and commercial restrictions separately.
