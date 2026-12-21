# WASTI NEXUS — offline model and low-memory guide

## What “all 12 models offline” means

The Android catalogue contains twelve pinned, verified GGUF download entries. You can download each model while connected to the internet, verify its exact file size and SHA-256, and keep it on the phone for later offline use.

The inference engine loads **one model at a time**. Twelve model files can be stored together, but they cannot all be loaded into a 3 GB phone's RAM at once. The app's model RAM gate is intentionally separate from its download gate: a model can be safely downloaded and stored even when the current phone cannot safely execute it.

The offline sequence is:

1. Connect to Wi-Fi and download the models you want from the in-app catalogue.
2. Wait for each file's byte-length, SHA-256 and GGUF metadata verification to complete.
3. Select one installed model and load it. Unload it before switching to another model.
4. Select **Offline** mode before a task that must never leave the phone. Offline mode never falls through to the internet.
5. If the native Android engine refuses a model because of memory limits, use the Termux runtime with a smaller context and quantized KV cache, provided enough physical RAM is available.

## Practical model tiers

The list below is a planning guide, not a promise that every model will run on every device. Actual available RAM, Android background use, context length, runtime overhead and thermal state determine whether a load is safe.

| Model | Approx. file size | Practical guidance |
|---|---:|---|
| SmolLM2 135M | 94 MB | First Termux test on a constrained phone |
| SmolLM2 360M | 271 MB | Small local assistant; still limited reasoning |
| Qwen3 0.6B | 414 MB | Small general chat candidate |
| Qwen2.5 0.5B | 491 MB | Small general chat candidate |
| TinyLlama 1.1B | 548 MB | Higher memory pressure |
| DeepSeek R1 Distill 1.5B | 924 MB | More memory and compute required |
| OLMo 2 1B | 936 MB | More memory and compute required |
| Qwen2.5 1.5B | 1.12 GB | Not a realistic default for a 3 GB phone |
| Qwen2.5 Coder 1.5B | 1.12 GB | Coding specialist; higher memory pressure |
| SmolLM2 1.7B | 1.06 GB | Higher memory pressure |
| Qwen3 1.7B | 1.07 GB | Higher memory pressure |
| Granite 3.1 2B | 1.55 GB | Not suitable as a default on a 3 GB phone |

For a phone with about 3 GB total RAM, start with SmolLM2 135M in Termux, then test 360M and the 0.5B–0.6B candidates one at a time. The current Arm native wrapper has a fixed 8192-token context; its minimum-memory gate is deliberately conservative. Termux can select a 1024-token context automatically on low free RAM and use Q8_0 KV cache when supported. Termux shares physical RAM with Android and does not create additional memory.

## Termux model discovery and offline use

Termux has a separate app sandbox. It cannot read WASTI NEXUS's private model directory directly. Place a GGUF file in `$HOME/models`, or enable shared storage with `termux-setup-storage` and place it in `$HOME/storage/downloads`.

Run:

```bash
nexus models local
nexus server start
```

With no explicit model path and no `NEXUS_MODEL_PATH`, the companion chooses the smallest discovered GGUF. You can choose any other model explicitly:

```bash
nexus server start "$HOME/models/your-model.gguf"
```

The server binds to loopback only and requires its local pairing token. Do not expose it to Wi-Fi or the public internet.

## Storage is not RAM

- A model on Google Drive, GitHub, Cloudflare R2 or another storage service is not automatically available as working RAM.
- Android zRAM/swap may help the OS manage memory pressure, but it is not equivalent to physical RAM and can make token generation painfully slow.
- Termux uses the same phone RAM, CPU, battery and cooling system as Android.
- Online inference is remote compute, not virtual RAM. Free quotas and model availability change, so no online free tier is guaranteed to be unlimited or permanently available.
- A PC is an optional future remote host only.

## Offline capabilities inside NEXUS

The offline path is intentionally composed of local specialist components rather than pretending one small language model can perform every modality:

- **Private text chat and reasoning:** one selected GGUF model through Arm's Android inference binding, or one selected `.litertlm` model through LiteRT-LM. NEXUS loads one large model at a time. LiteRT-LM's KV-cache/context and output-token budgets are reduced according to live available RAM; local prompts and history are bounded to protect the model context.
- **Local document retrieval:** the encrypted on-device document index supplies bounded, relevant excerpts to the local model. Files stay on-device unless the user explicitly enables a separate online-sharing option.
- **Image attachments:** on-device OCR and coarse ML Kit labels are extracted locally. The local text model can answer questions about the extracted evidence, but does not receive image pixels in the GGUF text path and must not claim full visual understanding.
- **Audio attachments:** Android's on-device speech recognizer can transcribe audio files when an offline recognition service/language pack is installed and microphone permission is granted. The transcript is then analyzed by the local text model.
- **Video attachments:** bounded keyframe OCR/coarse labels and an optional on-device soundtrack transcript are supplied as text evidence. This is not full continuous video understanding.
- **Live microphone input:** the chat microphone uses Android's explicit on-device speech-recognition service. It does not launch the general recognizer activity or silently fall back to cloud recognition. An offline language pack and microphone permission are required.
- **Read-aloud:** NEXUS selects only an installed Android TTS voice marked as not requiring a network connection. Install an offline voice package in Android TTS settings if no suitable voice is available.
- **Phone tools:** deterministic local actions and LiteRT-LM tool proposals remain behind per-action approval and encrypted audit. The Arm GGUF binding remains text-only and does not provide native structured function calling.

Offline image generation, full visual perception, bundled neural STT/TTS, full temporal video reasoning, model fine-tuning and native GGUF tool calling are not delivered by the current phone runtime. These require separate models, runtime integrations and device benchmarks; they must not be reported as completed merely because OCR, transcription, or text chat works.

## Current verification boundary

GitHub CI can verify catalogue schema, pinned download metadata, Android compilation, unit tests, Worker tests and Termux shell syntax. Only the actual Redmi device can establish model load success, tokens/second, peak memory, temperature, battery use, background survival, and whether HyperOS kills the Termux server. Those physical acceptance tests remain outstanding until run on the phone.
