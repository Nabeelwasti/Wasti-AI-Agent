# WASTI NEXUS API reference

**Gateway:** `https://wasti-nexus-gateway.wastinabeel99.workers.dev`  
**API prefix:** `/v1`

Do not append `/v1` to the configured base URL; clients append the route themselves.

## Authentication

Protected requests use:

```http
Authorization: Bearer YOUR_NEXUS_API_KEY
Content-Type: application/json
```

The bearer key authenticates to your NEXUS gateway. It is **not a paid model-vendor API key**. Offline Android GGUF inference does not need this gateway or any online key. Remote gateway use requires gateway authentication; upstream self-hosted provider credentials are kept as Worker secrets and are never sent to the Android app.

The master `NEXUS_API_KEY` uses the personal provider catalogue `NEXUS_PROVIDERS_JSON` and personal encrypted-memory namespace. Scoped client keys configured through `NEXUS_CLIENT_KEYS_JSON` may be granted `models`, `chat`, and/or `memory`. Each client ID must have a dedicated entry in `NEXUS_TENANT_PROVIDERS_JSON`; customer requests fail closed if it is missing and never fall back to the personal catalogue. Upstream provider credentials are stored as Worker secrets and referenced by each tenant's `api_key_env` field. A client key with the `memory` scope accesses only its own `memory/tenants/{id}/encrypted` namespace; it cannot list or retrieve another tenant's snapshots or the personal vault. Client IDs must match `[A-Za-z0-9][A-Za-z0-9._-]{0,127}`. Customer mode defaults when `NEXUS_DEPLOYMENT_MODE` is absent and fails closed if the `NEXUS_RATE_LIMIT` binding is missing. Rate limits are keyed per client credential. See [tenant provider catalogue example](../cloudflare/tenant-providers.example.json).

## Endpoints

| Method | Path | Authentication | Purpose |
|---|---|---|---|
| GET | `/healthz` | Public | Liveness and safe configured-model count; no secrets |
| GET | `/v1/models` | Required | List enabled, licence-approved self-hosted models |
| POST | `/v1/chat/completions` | Required | Single model, Auto routing or Hybrid mode |
| POST | `/v1/tasks/batch` | Required | Up to eight bounded parallel independent tasks |
| POST | `/v1/hybrid/chat/completions` | Required | Explicit multi-model Hybrid orchestration |
| GET | `/v1/memory/snapshots` | Master key or client key with `memory` scope | List snapshots in the authenticated tenant namespace |
| POST | `/v1/memory/snapshots` | Master key or client key with `memory` scope | Store a client-encrypted snapshot in the authenticated tenant namespace |
| GET | `/v1/memory/snapshots/{snapshot_id}` | Master key or client key with `memory` scope | Retrieve ciphertext only from the authenticated tenant namespace |
| DELETE | `/v1/memory/snapshots/{snapshot_id}` | Master key or client key with `memory` scope | Delete one snapshot from the authenticated tenant namespace |

## Parallel multi-task execution

`POST /v1/tasks/batch` runs up to eight independent tasks in one authenticated request. Each task contains a unique `task_id` and a normal `ChatRequest` payload, so a batch can mix selected models, Auto routing and Hybrid collaboration.

```json
{
  "tasks": [
    {
      "task_id": "research",
      "request": {
        "model": "nexus-auto",
        "messages": [{"role": "user", "content": "Research this topic"}],
        "nexus": {"mode": "auto"}
      }
    },
    {
      "task_id": "review",
      "request": {
        "model": "nexus-hybrid",
        "messages": [{"role": "user", "content": "Review this code"}],
        "nexus": {"mode": "hybrid", "agents": ["coder-a", "reviewer-b"]}
      }
    }
  ]
}
```

The default batch parallelism is four tasks. The server setting `NEXUS_MAX_PARALLEL_TASKS` is clamped to 1–8. Customer-mode gateway rate limits charge one unit per task, not per batch HTTP request. Results are returned independently with `completed` or `failed` status; one failed task does not cancel successful siblings. Hybrid mode independently fans out to up to 12 configured agents per task, with bounded review rounds and one synthesis step. The API does not promise unlimited provider concurrency. Streaming and device-tool requests are rejected inside a batch: device actions must remain in interactive chat so each can receive its own approval. The Android Parallel Tasks screen currently sends up to four independent Hybrid requests concurrently through the existing `/v1/chat/completions` route, so that UI does not depend on deploying the new batch route. The `/v1/tasks/batch` Worker route is available in source after the corresponding Worker deployment.

## Model catalogue and provider setup

The gateway exposes only models from the owner-configured `NEXUS_PROVIDERS_JSON` Worker variable. A model must be enabled and pass the deployment-mode licence gate. Provider credentials are referenced by `api_key_env` and stored as individual Worker secrets.

**Current deployment state (2026-11-27):** the Worker has no `NEXUS_PROVIDERS_JSON` variable and no inference provider configured. The health endpoint and relay-policy tests can pass while the model catalogue is empty. Configure an owner-controlled HTTPS OpenAI-compatible inference server before expecting remote chat to work. See [PROVIDER_SETUP.md](PROVIDER_SETUP.md). The relay does not store model weights and does not invoke Cloudflare Workers AI.

## Chat request

```json
{
  "model": "your-configured-model-id",
  "messages": [
    {"role": "user", "content": "Explain this concept simply."}
  ],
  "temperature": 0.3,
  "max_tokens": 1200,
  "stream": true
}
```

- `messages`: 1–40 entries; supported roles are `system`, `user` and `assistant`.
- `temperature`: optional number from 0 to 2.
- `max_tokens`: optional integer from 1 to 8192; the relay clamps the upstream request to 4096.
- `stream`: optional boolean; defaults to non-streaming behavior.
- `nexus.mode`: optional `auto` or `hybrid` orchestration mode.
- Provider responses are OpenAI-compatible chat completions.

### Remote streaming

Set `stream: true` only with one explicitly selected configured model. The Worker proxies OpenAI-compatible Server-Sent Events, the Android app renders arriving text tokens, and client cancellation is propagated upstream.

- **Single selected model:** SSE supported.
- **Auto:** use `stream: false`; sequential fallback must finish before the answer is returned.
- **Hybrid:** use `stream: false`; independent answers, reviews and synthesis complete before the final trace is returned.
- An Auto or Hybrid request with `stream: true` is rejected rather than pretending to stream.

### Auto mode

```json
{
  "model": "nexus-auto",
  "nexus": {"mode": "auto"},
  "messages": [{"role": "user", "content": "Review this Kotlin code."}],
  "stream": false
}
```

Auto currently routes only general chat, coding, reasoning and vision to compatible configured models. It does not claim support for audio, image generation or training runtimes that are not installed.

### Hybrid mode

```json
{
  "model": "nexus-hybrid",
  "nexus": {"mode": "hybrid", "review_rounds": 1},
  "messages": [{"role": "user", "content": "Compare these approaches."}],
  "stream": false
}
```

Hybrid requires at least two distinct eligible model IDs. The response includes actual provider participants, independent outputs, peer-review results, synthesis model, failures, trace ID and duration. It does not expose hidden chain-of-thought.

## Attachment and request limits

- Up to 40 messages per request.
- Text message limit: 24,000 characters; combined text limit: 30,000 characters.
- Overall request body limit: 5.5 MB.
- Structured user content: up to five parts per message.
- Images: inline JPEG, PNG or WebP data URLs only; at most two images, each no larger than 1 MB.
- Remote image URLs are rejected. Vision requests are routed only to models whose configured capability list explicitly includes `vision`.
- The Android client additionally limits text/code files to 128 KB each, combined attachment context to 24,000 characters, and four total attachments per request.

## Encrypted memory

Memory payloads are encrypted client-side before upload. The Worker stores and returns ciphertext only; it cannot decrypt the payload. The master key uses the personal prefix (`NEXUS_MEMORY_PREFIX`, default `memory/personal/encrypted`). A client key with the `memory` scope uses `NEXUS_MEMORY_TENANT_PREFIX/{client_id}/encrypted` (default root `memory/tenants`). The Worker stamps the authenticated tenant ID into the envelope and checks it again when retrieving a snapshot. Keep a separate encryption key per tenant. The configured GitHub repository is public: ciphertext, client IDs in paths, timestamps and other non-sensitive metadata are visible. Never store plaintext, bearer keys or encryption keys in the repository.

## Error behavior

Responses use JSON errors with an HTTP status and a safe message. Common statuses:

| Status | Meaning |
|---:|---|
| 400 | Invalid request, unsupported stream mode or unsupported content |
| 401 | Missing/invalid bearer key |
| 403 | Valid scoped client key lacks permission |
| 413 | Request exceeds a size limit |
| 429 | Rate limit exceeded |
| 502 | Upstream inference provider failed |
| 503 | Provider configuration, licence gate or required rate-limit binding unavailable |
| 504 | Upstream provider timed out |

Do not expose provider secrets, raw upstream credentials or internal stack traces to clients.
