# WASTI NEXUS — optional future Windows inference host

> **This is an optional future guide only. WASTI NEXUS does not require a PC for development, installation, local inference or normal operation. Current Auto priority is Android native → Termux on the phone → hosted HTTPS inference.**

This is the recommended way to use genuinely larger models from the Android app without trying to force them into phone RAM. The Windows PC runs inference; the Android app is the secure chat client.

## Architecture

```text
WASTI NEXUS Android
   | HTTPS over your private Tailscale network
   v
Tailscale Serve (private tailnet only)
   | local loopback proxy
   v
LM Studio API server (127.0.0.1:1234)
   |
   v
One selected model loaded on the Windows PC
```

The PC and phone must both be powered on, connected to the same Tailscale account/tailnet, and the PC must keep the model server running. This route does not need Cloudflare, a paid model API, or a public port-forward.

## First: measure the PC before selecting a model

Do not download a 30B/70B model until we know the PC's RAM, GPU and VRAM. Model weights, context/KV cache and runtime overhead all need memory. Quantization shrinks weights; it does not remove the runtime/context memory requirement.

1. Open the WASTI NEXUS repository on your PC and download the repository ZIP, or download the diagnostic script directly from `scripts/windows/diagnose-host.ps1`.
2. Open **Windows Terminal** or **PowerShell**.
3. Run:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\diagnose-host.ps1
```

If you downloaded the file to Downloads, use its full path, for example:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
& "$env:USERPROFILE\Downloads\diagnose-host.ps1"
```

4. It creates `wasti-nexus-host-diagnostic.json` on your Desktop and prints the same report. It reports Windows version, CPU, physical RAM, GPU/VRAM, free disk space and whether the `lms`, `ollama`, `tailscale`, `git` and `nvidia-smi` command-line tools are available. It deliberately excludes serial numbers, IP addresses, usernames and file contents.
5. Share the JSON report here. It contains hardware details, not passwords or API tokens.

## Recommended PC runtime: LM Studio

LM Studio is the first choice for this setup because its local server supports OpenAI-compatible chat endpoints, API-token authentication, local model loading/unloading and a JIT model-loading option. Ollama is a good alternative, but its local API does not provide the same built-in token authentication by default.

1. Install LM Studio from [the official website](https://lmstudio.ai/).
2. Download **one model only after the PC diagnostic has been reviewed**. We'll select a suitable Q4/Q5 quantization and context size based on RAM and GPU/VRAM.
3. Open the Developer tab and start the API server. Default port is `1234`; the local endpoint is `http://127.0.0.1:1234/v1`.
4. In Developer → Server Settings:
   - Enable **Require Authentication**.
   - Create a dedicated API token for WASTI NEXUS and copy it once.
   - Enable **JIT model loading** so the requested model can load on demand.
   - Enable **Auto unload unused JIT models** and **Only keep the last JIT loaded model** (if available in your LM Studio version) to release PC RAM when switching models.
   - Leave MCP/plugin server execution disabled unless separately reviewed.
   - Keep the API server bound to localhost. Do not enable broad LAN exposure when using Tailscale Serve.
5. Enable the server's start-on-login option if your installed LM Studio version provides it. Otherwise start the server from Developer after Windows login. Keep Tailscale running on the PC.
6. Confirm that the PC can answer a test request locally before connecting the phone.

LM Studio's API token is a local-server credential, not a paid vendor AI key. Store it only in the Android app's encrypted connection settings. Never put it in GitHub.

## Private phone-to-PC connection with Tailscale

1. Install [Tailscale for Windows](https://tailscale.com/download/windows) on the PC and [Tailscale for Android](https://play.google.com/store/apps/details?id=com.tailscale.ipn) on the phone.
2. Sign both devices into the same private tailnet.
3. On the Windows PC, open **Windows Terminal as Administrator** and run:

```powershell
tailscale serve --bg 1234
tailscale serve status
```

This creates a private HTTPS endpoint for the local LM Studio port. Tailscale Serve is visible only to authorized devices in your tailnet; do **not** use Tailscale Funnel and do not configure router port-forwarding.

4. Tailscale prints the private HTTPS hostname, for example:

```text
https://YOUR-PC-NAME.YOUR-TAILNET.ts.net
```

5. In WASTI NEXUS → Models & settings:
   - Select **Auto** or **Online**.
   - Endpoint: `https://YOUR-PC-NAME.YOUR-TAILNET.ts.net/v1`
   - Bearer key: the LM Studio API token you created.
   - Tap **Refresh online brains** and select the actual model ID returned by LM Studio.
6. Test a simple prompt. Then test Auto mode with no native model loaded: it should try a compatible Termux model first when Termux is configured and reachable, and only then use this optional remote host.

If Tailscale Serve asks to enable HTTPS certificates for your tailnet, follow its official consent flow. Do not expose port 1234 directly to the public internet.

## Model-size planning (rough only)

Approximate Q4 weight storage is often around 0.5 bytes per parameter, before context cache, runtime buffers and system overhead. Therefore:
- 7B: roughly 4–5 GB of weights.
- 14B: roughly 8–10 GB.
- 30B: roughly 17–20 GB.
- 70B: roughly 38–45 GB.

These are not RAM recommendations or guarantees. A 30B/70B model may need substantially more memory than its weight file, especially at longer context lengths. GPU offload depends on available VRAM and supported backend. We will choose after seeing your PC report; do not assume your current PC can run 70B.

## Memory and runtime strategy

Do not try to create "app RAM" or rely on storage-backed swap to fit huge weights. Android's zRAM is compressed physical memory, and the OS can still reclaim or kill memory-heavy processes. Adding `android:largeHeap` would not create physical RAM or make 30B/70B models safe.

The upstream llama.cpp Android JNI binding uses an 8192-token default context, and NEXUS's current Kotlin wrapper does not expose a per-model context-size control. Changing that default requires rebuilding/forking the native binding; it is not a safe runtime toggle. The Termux server now defaults to a configurable 2048-token context, four CPU threads, one parallel request, a 512-token batch and a 128-token micro-batch for constrained phones. LM Studio lets you set the context on the optional PC. We will only consider a native 2K/4K context fork after Redmi hardware tests.

[MLC LLM](https://github.com/mlc-ai/mlc-llm) is a possible future GPU runtime for Adreno/Mali OpenCL devices, but it requires model conversion and a compiled model/runtime package. It is not a drop-in speed switch for the existing GGUF llama.cpp engine, and it does not remove model-weight memory requirements.

## What Auto mode should do

- Small, compatible GGUF installed and enough memory/thermal/battery headroom: use the phone.
- Phone model does not fit, local model errors, or the phone is too hot/low on battery: use a compatible configured remote model if internet and the private endpoint are reachable.
- Termux at `http://localhost:8088` is the second local runtime and is preferred before any online endpoint.
- A PC/server endpoint is optional and used only after native Android and Termux are unsuitable.
- Offline mode: never send prompts to the PC or internet.
- No suitable route: stop with a clear error rather than silently switching to a paid/public service.

The Android router uses model IDs to select general/reasoning/coding/vision specialists. A server's `/v1/models` list does not prove that a model supports vision or function calling. Use only model IDs whose actual capabilities have been verified.

## Why not "virtual RAM" or huge swap?

Android uses RAM, compressed zRAM and storage differently from desktop swap. Storage-backed "RAM expansion" cannot provide the bandwidth/latency of real RAM, and Android's memory manager can still reclaim memory or kill an app under pressure. It is not a safe way to run a 30B/70B model on a phone. Use it only as a device-level multitasking aid if the phone vendor provides it; do not make NEXUS depend on it.

## Termux's proper role

Termux is useful for:
- Running a small local `llama.cpp` server when the app's native runtime is unsuitable.
- Providing a loopback OpenAI-compatible endpoint without any vendor API key.
- Running CLI diagnostics and controlled scripts.

Termux shares the phone's physical RAM, CPU, battery and thermal limits with Android. It does not add RAM or make a large model fit. The current NEXUS Termux server binds to loopback only and requires a pairing token. Keep it that way; never change it to `0.0.0.0` for convenience.

NEXUS can automatically select a running compatible Termux endpoint in Auto/Offline routing. Starting Termux automatically through Android's RUN_COMMAND interface is a separate, optional integration that requires a powerful user-granted Termux command permission and Termux's `allow-external-apps` setting. It should remain opt-in and disabled by default; a manual start is safer until the device has been tested.

## Research and upstream projects reviewed

- [llama.cpp Android binding](https://github.com/ggml-org/llama.cpp/tree/master/examples/llama.android) — native Android GGUF runtime; the current app already uses the Arm AI Chat wrapper around llama.cpp.
- [Arm AI Chat](https://github.com/arm/ai-chat) — Android binding and Termux guidance for llama.cpp.
- [MLC LLM](https://github.com/mlc-ai/mlc-llm) — Android GPU path via OpenCL for Adreno/Mali, but requires model conversion/packaging and a separate runtime; it is not a drop-in switch for the existing GGUF/llama.cpp path.
- [AnythingLLM Mobile](https://docs.anythingllm.com/mobile/overview) — useful reference for hybrid local/desktop/mobile architecture and local document RAG.
- [Maid Native](https://github.com/HatsyRei/maid-native) — lightweight native Android client for OpenAI-compatible endpoints.
- [Pocket AI](https://github.com/Airuxn/Pocket-AI) — example of a model catalogue, device-fit tiers and llama.cpp JNI integration.
- [LM Studio server docs](https://lmstudio.ai/docs/developer/core/server) and [authentication](https://lmstudio.ai/docs/developer/core/authentication).
- [Tailscale Serve](https://tailscale.com/docs/reference/tailscale-cli/serve).
- [Android memory management](https://developer.android.com/topic/performance/memory-management).

These projects are references, not code copied wholesale into WASTI NEXUS. The current app's runtime and licence boundaries remain authoritative.
