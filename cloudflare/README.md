# WASTI NEXUS — optional Cloudflare edge relay

Cloudflare is primarily the optional gateway/relay in the WASTI NEXUS architecture. The Worker source includes an opt-in Workers AI adapter and Wrangler binding, but inference remains disabled unless `NEXUS_WORKERS_AI_ENABLED=true` is explicitly set. The live deployment remains self-hosted-provider-relay-only. Workers AI is metered: review the [current pricing and model restrictions](https://developers.cloudflare.com/workers-ai/platform/pricing/) before enabling it. The Android app defaults to native local inference and can use the optional Termux llama.cpp endpoint (`http://localhost:8088`).

## Optional Cloudflare Workers AI adapter

When explicitly enabled, the Worker can expose three hosted models through its existing `AI` binding:

- `nexus-glm-4.7-flash` — multilingual text, reasoning and function calling.
- `nexus-granite-4.0-h-micro` — low-cost text generation.
- `nexus-qwen3.8-27b-vision` — Apache-2.0 image/text understanding, reasoning and function calling.

The Qwen route accepts inline image messages. Hosted requests have a configurable 30-second default deadline, a 15-second stream-idle deadline, fail-fast capacity handling and bounded output tokens. `nexus-auto` tries other compatible, configured models when a candidate fails; it cannot invent a vision fallback if no second vision model is configured.

Enable only by setting `NEXUS_WORKERS_AI_ENABLED=true` in the Worker environment and deploying the configured `AI` binding. The source keeps the feature opt-in by default. No separate model-provider API key is needed for the binding, but every NEXUS API request still requires a valid NEXUS bearer key.

Cloudflare documents a 10,000-Neuron daily free allocation; on Workers Paid, usage above that allocation is billed at $0.011 per 1,000 Neurons. Review the [official pricing page](https://developers.cloudflare.com/workers-ai/platform/pricing/) before enabling. The current live Worker has not yet been updated with the AI binding, so repository configuration and direct account-level tests do not mean the deployed NEXUS gateway is active.

## What this Worker is allowed to do

- Serve the optional web console.
- Authenticate client requests and enforce basic edge rate limits.
- Relay requests to explicitly configured, owner-controlled HTTPS OpenAI-compatible inference endpoints.
- Expose only providers whose model records are enabled and have approved licence status.
- Provide the existing encrypted-memory sync endpoints (the Worker does not store model weights).

## What this Worker does not do

- Workers AI is never enabled by default. The source requires the explicit `NEXUS_WORKERS_AI_ENABLED=true` runtime flag and an `AI` binding; do not enable or deploy it without an owner-approved billing/quota review.
- No R2, KV, D1, Durable Objects, Vectorize or other Cloudflare object/model storage.
- No model download, model conversion, fine-tuning or training.
- No promise of unlimited compute or zero request/CPU/memory limits.

Cloudflare Workers still has platform request, CPU, memory, concurrency and plan limits. A relay can fail or time out even when the actual inference server is healthy. Therefore **do not make the Worker relay a mandatory step in a critical or long-running task**. Prefer direct Android-to-self-hosted-server HTTPS connections when possible. The local Termux route bypasses Cloudflare entirely.

## API

- `GET /healthz` — public health; reports whether the opt-in Workers AI runtime flag and binding are active, and identifies the active inference backend.
- `GET /v1/models` — authenticated list of configured, enabled and licence-approved self-hosted provider models, plus a synthetic `nexus-auto` router when at least one eligible model exists.
- `POST /v1/chat/completions` — explicit model requests or task-aware `nexus-auto` routing (general, coding, reasoning and capability-gated vision) across configured self-hosted OpenAI-compatible providers. Image inputs are inline JPEG/PNG/WebP data URLs only, at most two per request and 1 MB each. Unsupported image/audio/training tasks are rejected.
- `POST /v1/hybrid/chat/completions` — bounded multi-model review using at least two distinct configured self-hosted model IDs.
- `POST /v1/tasks/batch` — up to eight independent chat/Auto/Hybrid tasks with bounded concurrency, isolated outcomes and per-task customer rate-limit charging; streaming and device-tool requests are rejected. This route is in source and requires a Worker deployment before it is available on the live gateway.
- `GET/POST/DELETE /v1/memory/snapshots` — encrypted memory sync through GitHub Contents API; master key uses the personal vault and explicitly scoped client keys use isolated tenant prefixes. This is separate from the Google Drive model archive.

## Configure a self-hosted provider (optional)

The personal/master key uses Worker variable `NEXUS_PROVIDERS_JSON`. Scoped customer keys use `NEXUS_TENANT_PROVIDERS_JSON`, a JSON object keyed by the exact safe client ID from `NEXUS_CLIENT_KEYS_JSON`; each value contains that tenant's `providers` array. A missing tenant catalogue fails closed and never falls back to the personal catalogue. See [tenant-providers.example.json](tenant-providers.example.json). Both catalogues contain model metadata and endpoint URLs, not credentials. Each provider must use a trusted HTTPS endpoint and a unique server-side secret name:

```json
{
  "providers": [
    {
      "id": "my-owned-server",
      "base_url": "https://inference.example/v1",
      "api_key_env": "NEXUS_INFERENCE_KEY",
      "models": [
        {
          "id": "wasti-qwen-local",
          "upstream_model": "qwen3-4b-q4",
          "enabled": true,
          "commercial_allowed": true,
          "license": "Apache-2.0",
          "license_status": "verified",
          "capabilities": ["chat", "reasoning", "coding"]
        }
      ]
    }
  ]
}
```

Set `NEXUS_INFERENCE_KEY` as a Worker secret. For image understanding, add `vision` to a model only after verifying that its exact checkpoint and provider adapter accept OpenAI-style inline image content. Never place provider credentials in repository files, Android builds or browser code. The `license_status` value must be `verified` or `approved` and `commercial_allowed` must be explicitly true for customer mode. Restricted, pending or unknown licence records are hidden and blocked.

See [the complete provider setup and release checklist](../docs/PROVIDER_SETUP.md). No inference provider is currently configured in the deployed Worker; its health endpoint alone does not prove that a model is available.\n\n## Google Drive archive rule

All model weights, datasets, LoRA adapters, evaluation reports and exported GGUF files belong in the user's selected Google Drive workspace through Android Storage Access Framework. The Worker never stores or proxies model files. Do not add R2 or any Cloudflare storage binding.

## Encrypted memory note

The memory sync uses GitHub to store client-encrypted snapshots and is not the model archive. The master key accesses the personal namespace; client keys with an explicit `memory` scope access `memory/tenants/{client_id}/encrypted` only. Client IDs are path-safe and the Worker checks the tenant scope in retrieved records. Only AES-256-GCM ciphertext and non-sensitive metadata are sent. The configured repository is public, so do not store plaintext personal/customer data or encryption keys there. Use a separate encryption key per tenant. This GitHub sync is not a replacement for Google Drive model storage.

## Operational recommendation

Treat this Worker as optional convenience infrastructure only. Keep the phone's local GGUF engine and the Termux loopback server as independent paths. If the Worker is unavailable, the app should continue local inference. For long-running heavy work, connect directly to a self-hosted machine you control, with authenticated TLS, resource monitoring, queueing and explicit spend/power controls.
