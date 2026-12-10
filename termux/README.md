# WASTI NEXUS — Termux self-hosted inference

Termux can run llama.cpp locally on the same Android phone. The server binds to `127.0.0.1` only, so it is not exposed to Wi-Fi, mobile data or the public internet. No Cloudflare AI, provider API key, R2 or hosted GPU is involved.

## Install

Use a current Termux build. Then run:

```bash
pkg update && pkg upgrade -y
pkg install -y curl python
pkg install -y llama-cpp
mkdir -p "$HOME/.config/wasti-nexus" "$HOME/models"
cp termux/env.example "$HOME/.config/wasti-nexus/env"
nano "$HOME/.config/wasti-nexus/env"
chmod 600 "$HOME/.config/wasti-nexus/env"
cp termux/nexus "$PREFIX/bin/nexus"
chmod 700 "$PREFIX/bin/nexus"
```

Run `termux-setup-storage` once to let Termux access shared phone storage. WASTI NEXUS stores models in the user-visible `Documents/WASTI-NEXUS-Models/` folder; Termux discovers those files at `$HOME/storage/shared/Documents/WASTI-NEXUS-Models/`. It also checks `$HOME/models/`, shared `Download/`, and the legacy `$HOME/storage/downloads/` path. Run `nexus models local` to inspect discovered files. If you start the server without a model path or `NEXUS_MODEL_PATH`, NEXUS automatically selects the smallest local GGUF it can find. You can still specify a particular model explicitly. Do not copy a 20B+ model onto the phone expecting it to fit. Start with the smallest quantized model that has passed your device test.

## Start the local server

```bash
nexus models local
nexus server start "$HOME/models/your-model.gguf"
# Or auto-select the smallest discovered model:
# nexus server start
nexus server status
nexus models
nexus server token
# Paste the printed local pairing token into the app's endpoint key field.
nexus models
# Replace MODEL_ID with the model ID returned above.
nexus chat MODEL_ID "Reply in Urdu and English."
```

Stop it when finished:

```bash
nexus server stop
```

Default endpoint: `http://localhost:8088/v1`. The server requires a random local pairing token stored in Termux's private state directory; use `nexus server token` to view it. This is local authentication, not a vendor AI API key. The server defaults to a 2048-token context, four CPU threads, one concurrent request and CPU-only inference to reduce memory pressure on phones. Increase context or threads only after device-specific RAM, heat and battery testing. You can tune `NEXUS_SERVER_CTX`, `NEXUS_SERVER_THREADS` and `NEXUS_GPU_LAYERS` after measuring stability. Increasing them can cause heat, memory pressure or Android process termination.

## Automatic fallback

`nexus auto "prompt"` tries the local Termux model first. If the local server is unavailable, it may use `NEXUS_REMOTE_BASE_URL` only when you explicitly configure your own HTTPS self-hosted orchestrator and its bearer key. It never calls Cloudflare Workers AI. If both routes are unavailable, it returns an error rather than pretending the task completed.

## Android app integration

In WASTI NEXUS Settings, the self-hosted endpoint defaults to `http://localhost:8088`. This cleartext exception is restricted to the exact `localhost` hostname. Remote endpoints must use HTTPS and a strong bearer token. The app checks validated internet, Wi-Fi/mobile-data transport, metering, available RAM, thermal state and battery before selecting a route. Offline mode never falls through to an internet provider; it may use the local Termux loopback server if it is running.

The Android app and Termux still have separate private sandboxes, but they now share user-owned model files through `/storage/emulated/0/Documents/WASTI-NEXUS-Models/`. Enable WASTI NEXUS's Android **All files access** permission for persistent model storage, and run `termux-setup-storage` in Termux. Both apps can then use the same GGUF file without keeping duplicate copies. The shared folder is outside WASTI NEXUS's private app data and is not removed when WASTI NEXUS is uninstalled.

## Optional NEXUS auto-start from the Android app

The Android app can optionally start the configured Termux server when Auto/Offline routing needs it and the local server is not responding. This is **disabled by default**.

1. Use a current Termux build (0.109 or newer is recommended for the command label/description extras), complete the Termux install steps above, install one compatible GGUF model under `$HOME/models/`, and edit `$HOME/.config/wasti-nexus/env` so `NEXUS_MODEL_PATH` points to that exact file.
2. Start Termux once and verify manually with `nexus server start`, `nexus server status` and `nexus models`. Stop it with `nexus server stop`.
3. In Termux, enable the external-app policy only if you trust WASTI NEXUS:

```bash
mkdir -p "$HOME/.termux"
touch "$HOME/.termux/termux.properties"
grep -q '^allow-external-apps' "$HOME/.termux/termux.properties" || echo 'allow-external-apps=true' >> "$HOME/.termux/termux.properties"
termux-reload-settings
```

4. In Android Settings → Apps → WASTI NEXUS → Permissions → Additional permissions, grant **Run commands in Termux environment** (`com.termux.permission.RUN_COMMAND`). The exact label may vary by Android/HyperOS version.
5. In WASTI NEXUS → Settings → Termux Local Server, pair the local endpoint independently of the optional hosted-inference endpoint:
   - URL: `http://localhost:8088`
   - Key: output of `nexus server token`
   - Tap **Refresh online brains** once and confirm the local model appears.
6. Return to Auto or Offline mode, then enable **Start Termux automatically when needed** in the local model settings. You can optionally configure a separate HTTPS hosted-inference endpoint. When Agent tools are enabled, the app deliberately prefers the local Termux llama-server route because the current native Arm wrapper does not expose function calling. In Termux, `--jinja` is enabled when supported; tool use still depends on the model's chat template. The app requests approval for each action. In normal chat mode, Auto uses native Android first, Termux second, and online inference only when both local routes are unsuitable.

When required, NEXUS invokes only the fixed `$PREFIX/bin/nexus server start` command with no user prompt or arbitrary shell string, then polls the authenticated local model catalogue for up to 45 seconds. In Auto mode the router checks native Android first, then starts/uses Termux when the native route is unsuitable, and only then uses a configured hosted inference endpoint. If the local model is already running, it connects without starting a second instance. If the permission, model, token or server is missing, the request fails with an explanation rather than silently using another provider. If Android keeps stopping the background server, exempt Termux from battery optimization in Android Settings. No "draw over other apps" permission is needed for this background RUN_COMMAND flow.

**Security warning:** Android's RUN_COMMAND permission is powerful: it authorizes an app to run commands in Termux's environment. The NEXUS integration sends a fixed command, but the Android permission itself is broader. Keep the feature disabled unless you understand and accept this trust boundary. Revoke the permission or switch off the NEXUS setting at any time. Do not grant this permission to untrusted apps.

## Boundaries

- Self-hosting avoids per-token provider fees, but not electricity, device wear, hardware limits, download bandwidth or maintenance.
- A phone is not an unlimited GPU server. Android may stop background processes; keep Termux open and disable battery optimization only if you understand the battery impact.
- Loopback-only is intentional. Do not change the server host to `0.0.0.0` or expose it through port forwarding without a separate authenticated TLS reverse proxy, firewall and rate limits.
- Termux:API permissions are separate and limited to documented Android APIs. No root bypass or unrestricted access to other apps is implied.
- This CLI does not provide arbitrary shell execution through the NEXUS public API.

## Commands

- `nexus server install` — install the Termux `llama-cpp` package.
- `nexus server start MODEL.gguf` — start a loopback-only local server.
- `nexus server status` / `stop` — inspect or stop it.
- `nexus health`, `models`, `chat`, `auto` — test and use the local-first route.
- `nexus hybrid` — optional remote NEXUS orchestrator only; requires your own self-hosted HTTPS endpoint.

