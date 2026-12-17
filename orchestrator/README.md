# NEXUS Orchestrator

Authenticated FastAPI service exposing health, agent/model discovery and OpenAI-compatible non-streaming chat completions.

## Run locally

```bash
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
export NEXUS_API_KEY="$(python -c 'import secrets; print(secrets.token_urlsafe(48))')"
export NEXUS_ALLOW_LOCAL_HTTP=1  # loopback development only
export NEXUS_AGENTS_JSON='{"qwen":{"base_url":"http://127.0.0.1:8001/v1","model":"Qwen2.5-1.5B-Instruct","commercial_allowed":true}}'
export NEXUS_SYNTHESIS_AGENT=qwen
export NEXUS_DEPLOYMENT_MODE=personal  # use only when your use is non-commercial/private
uvicorn app.main:app --host 127.0.0.1 --port 8080
```

Use `Authorization: Bearer $NEXUS_API_KEY`. Protected endpoints fail closed if the key is unset or still the example placeholder.

## Hybrid collaboration

Configure multiple agent IDs in `NEXUS_AGENTS_JSON`. Hybrid mode runs independent first-pass analysis concurrently, then up to two bounded peer-review rounds, and finally one configured synthesis agent. Use `model: "nexus-hybrid"` or `nexus.mode: "hybrid"`. The response reports successful participants, failed agents, review outputs and timing. If no synthesis agent is configured, the API returns a clearly labelled aggregation rather than pretending an LLM synthesized it.

Provider URLs must use HTTPS in production. Loopback HTTP is available only when `NEXUS_ALLOW_LOCAL_HTTP=1` is explicitly set for local development. Provider credentials should be supplied through environment variables named by `api_key_env`.

## Concurrent multi-task execution

The orchestrator supports two bounded concurrency levels:

- **Hybrid fan-out:** up to 12 configured agents can independently analyse one task at the same time. Optional peer review runs concurrently per round, then one configured synthesis agent produces the final answer.
- **Batch tasks:** `POST /v1/tasks/batch` accepts 1–8 independent chat/Auto/Hybrid requests. The default is four simultaneous tasks; set `NEXUS_MAX_PARALLEL_TASKS` from 1 to 8 to change the batch limit. Each task has a unique `task_id` and returns its own completed/failed status. A failed task does not erase successful sibling results. Client cancellation cancels the in-flight batch request.

Example:

```json
{
  "tasks": [
    {
      "task_id": "research",
      "request": {
        "model": "nexus-auto",
        "messages": [{"role": "user", "content": "Research the options"}],
        "nexus": {"mode": "auto"}
      }
    },
    {
      "task_id": "code-review",
      "request": {
        "model": "nexus-hybrid",
        "messages": [{"role": "user", "content": "Review this implementation"}],
        "nexus": {"mode": "hybrid", "agents": ["qwen-coder", "llama-review"]}
      }
    }
  ]
}
```

This is bounded concurrency, not unlimited compute. Remote providers still enforce their own capacity, rate limits and quotas. On the Redmi phone, native GGUF inference intentionally keeps one model loaded at a time; independent local tasks must queue or use a separately provisioned remote runtime. Do not try to load every GGUF into the phone's 3 GB RAM simultaneously.

## Runtime and application compatibility

NEXUS connects to runtimes through configured endpoints; it does not bundle every desktop application inside the Android APK.

- **Direct/local inference backends with compatible server APIs:** Ollama, llama.cpp `llama-server`, LocalAI, KoboldCpp, GPT4All Local API, and Jan's local API can be configured when their endpoint implements the required OpenAI-compatible chat contract. Verify tool calling, vision, streaming and concurrency separately; support is capability-specific, not assumed.
- **Application/workspace layers:** Open WebUI and AnythingLLM are front ends or orchestration/workspace products. Connect their API only when the selected endpoint and authentication mode are supported; they are not extra model weights and should not be counted as independent brains by themselves.
- **Mobile inference clients:** PocketPal AI, ChatterUI and MLC Chat are separate Android/iOS applications or runtimes. NEXUS cannot import their private app data, silently control them, or share their in-memory model instances. A documented local API/bridge is required before they can be connected as a provider.
- **Native NEXUS local runtime:** Android GGUF inference and the optional loopback Termux llama.cpp server are the supported on-device paths. The phone runs one native local model at a time by design.

Provider configuration should include a stable ID, `runtime` label, `base_url`, exact `model`, `capabilities`, `license`, `license_status`, `commercial_allowed`, `enabled`, `priority` and optional `api_key_env`. Only declare capabilities that have passed a real request test. Keep all provider keys on the orchestrator/Worker host, never in the Android APK.

Open-weight families such as Llama 3.x, Qwen 2.5/Coder, DeepSeek R1/V3, Mistral 7B/Nemo/Small, Gemma 2/3 and Phi-3.5/Phi-4 are model families, not runtimes. A model is not activated merely because its name appears in a list: pin the exact checkpoint and immutable revision, verify the licence and SHA-256, confirm runtime/architecture support, and benchmark memory, context, heat and latency. Large DeepSeek V3-class weights are not suitable for direct loading on a low-RAM phone; use a separately configured server if the exact licence and provider terms permit it.

## GitHub-backed tenant-scoped encrypted memory snapshots

The optional memory adapter stores client-encrypted snapshots as immutable files in the explicitly public GitHub repository. It does not decrypt the data.

Set these variables only on the trusted orchestrator server:

```bash
export NEXUS_MEMORY_REPOSITORY="Nabeelwasti/Wasti-AI-Agent"
export NEXUS_GITHUB_TOKEN="fine-grained-token-with-contents-read-write-for-that-repository"
export NEXUS_MEMORY_BRANCH="main"
# Optional:
export NEXUS_MEMORY_PREFIX="memory/personal/encrypted"
```

The repository is public: only ciphertext is stored there. Never put plaintext personal/customer information, `NEXUS_GITHUB_TOKEN` or encryption keys in Git, Android source, browser code, a public SDK or a customer app. The personal API key uses the personal vault prefix. Customer bearer keys use disjoint `memory/tenants/{tenant_id}/encrypted` prefixes, and the authenticated tenant ID is written into each envelope. A customer key cannot list or retrieve another tenant's snapshots. Keep a separate client-side encryption key for each tenant. GitHub is public, so ciphertext and tenant/path/timing metadata are visible; do not place plaintext or keys in the repository. The adapter verifies that the configured GitHub repository remains public and refuses writes if visibility changes.

Batch records into one AES-256-GCM encrypted snapshot before upload. The server validates the 12-byte nonce and authentication-tag-sized ciphertext, stores the encrypted envelope and returns the Git commit SHA. The Android app must retain its own encrypted local copy for offline use. See [../docs/API.md](../docs/API.md).


## Durable tasks and tenant-scoped execution

For work that must survive an Android client disconnect or an orchestrator process restart, configure a persistent database path and run one orchestrator replica against that volume:

```bash
export NEXUS_TASK_DB_PATH=/data/wasti-nexus-tasks.sqlite3
export NEXUS_TASK_ENCRYPTION_KEY=replace-with-a-generated-fernet-key
export NEXUS_TASK_RETENTION_DAYS=30
# Optional: map each customer to a distinct long random bearer key.
export NEXUS_TENANT_KEYS_JSON='{"customer-a":"<32+-character-secret>","customer-b":"<32+-character-secret>"}'
```

The durable API is separate from the request-scoped `/v1/tasks/batch` endpoint:

- `POST /v1/tasks` — enqueue an idempotent task (202 Accepted).
- `GET /v1/tasks/{task_id}` — read only the authenticated tenant's task.
- `DELETE /v1/tasks/{task_id}` — cancel queued work or request cooperative cancellation of running work.

The task journal stores bounded request payloads, attempt count, state, checkpoints, result, error code and worker lease. SQLite files are created with owner-only permissions. A SQLite online-backup API copies the encrypted database safely, and terminal records are purged after the configured retention window (default 30 days, 1–365 days). SQLite WAL with FULL synchronous commits is used. A background worker claims tasks under a lease, renews the lease while inference runs, checkpoints execution stages, retries bounded failures, and recovers expired leases after process restart. Duplicate task IDs with changed payloads are rejected. Tenant IDs are derived from server-side bearer-key configuration; task lookups and cancellation always include that tenant scope.

**Deployment requirements and limitations:**

- The durable endpoints return 503 unless `NEXUS_TASK_DB_PATH` is configured. This prevents a false durability promise when storage is ephemeral.
- Use a persistent, local block-backed volume. Do not place SQLite WAL databases on NFS or object storage.
- Run a single orchestrator replica for this SQLite queue. Multi-replica scheduling requires a shared transactional queue such as PostgreSQL and a separately qualified migration.
- Keep tenant keys and `NEXUS_TASK_ENCRYPTION_KEY` in a secret manager. Back up the encryption key separately from the database; losing it makes stored task payloads/results unrecoverable. Do not expose keys in Android, public configuration or logs. The legacy `NEXUS_API_KEY` remains the personal tenant key.
- Cancellation of an active provider request is cooperative. Provider-side work already accepted by a remote service may not be reversible.
- This queue persists execution state; it does not make inference itself deterministic. An expired lease may cause a request to be retried after a crash. Use provider idempotency support where available before enabling side-effecting tools.
- GitHub memory snapshots now have tenant-specific namespaces; this queue still does not provide tenant-wide deletion/export across all external storage providers.
