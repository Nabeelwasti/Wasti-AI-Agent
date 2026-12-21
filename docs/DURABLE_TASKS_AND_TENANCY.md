# Durable tasks and tenant isolation

## What is implemented

The Python orchestrator includes a SQLite-backed task journal in `orchestrator/app/durable_tasks.py` and authenticated task endpoints in `orchestrator/app/main.py`. The Android app now has an opt-in remote durable-task path: the chat coordinator enqueues work through the authenticated task API, persists the task handle in its encrypted app-private journal, and uses WorkManager to resume status polling and cancellation after ordinary process recreation. This is an implemented client/server path, but it is not yet certified across force-stop, reboot, network interruption, app upgrade, or real production deployment; those recovery drills remain open.

- Idempotent enqueue scoped by tenant and task ID.
- Persistent task state, bounded JSON payload, checkpoints, result and error code.
- Atomic worker claiming with a time-limited lease.
- Lease heartbeat during inference.
- Checkpoint updates restricted to the current unexpired lease owner.
- Bounded retries and expired-lease recovery.
- Queued cancellation and cooperative cancellation of running tasks.
- Tenant-scoped read and cancellation operations.
- Fail-closed behavior when persistent storage is not configured.

## API

- `POST /v1/tasks`: enqueue a task; returns 202.
- `GET /v1/tasks/{task_id}`: retrieve task state for the authenticated tenant.
- `DELETE /v1/tasks/{task_id}`: cancel or request cancellation.
- `GET /v1/ops/task-queue`: aggregate queue health; requires the personal/master `NEXUS_API_KEY`, never a customer task key. It returns counts by state, oldest queued age, expired running leases, SQLite+WAL disk bytes and observation time. It never returns tenant IDs, task IDs, prompts, checkpoints or results.
- `POST /v1/ops/tenants/{tenant_id}/tasks/purge`: explicitly deletes one tenant's terminal task records. Requires the master key and a JSON `confirm_tenant_id` that exactly matches the path. It refuses deletion while any queued or running work remains; cancel/drain that work first. This endpoint deletes durable-task records only, not personal memory snapshots, Android chat history, Google Drive files, provider logs or backups.

Task payloads are limited to 128 KiB; checkpoints to 64 KiB; results to 512 KiB; retry count to eight. Provider request limits still apply.

## Required deployment configuration

- `NEXUS_TASK_DB_PATH`: absolute path on a persistent local block volume.
- `NEXUS_TASK_ENCRYPTION_KEY`: a dedicated Fernet key generated with `Fernet.generate_key()` and held in a secret manager, separate from API bearer keys.
- `NEXUS_TASK_RETENTION_DAYS`: terminal-task retention, 1–365 days; defaults to 30 days.
- `NEXUS_TENANT_KEYS_JSON`: optional server-side mapping of tenant IDs to long random bearer keys.
- `NEXUS_API_KEY`: existing personal bearer key, mapped to the personal tenant.

The API intentionally returns 503 when the durable database path or encryption key is absent. Task payloads, checkpoints and results are Fernet-encrypted before being written to SQLite; tenant IDs and task metadata remain visible. Back up the encryption key separately from the database, and do not rotate it without a tested decrypt/re-encrypt migration. Do not mount the database on NFS/object storage. The current SQLite implementation is for a single orchestrator replica. A multi-replica production deployment requires PostgreSQL or another shared transactional queue, migration tests and worker coordination.

## Backup and retention

The task store exposes `backup_to(destination_path)`, which uses SQLite's online backup API so committed WAL data is included in the copy. The destination is created with owner-only file permissions and contains ciphertext for payloads, checkpoints and results. A recovery drill must restore the copy using the same `NEXUS_TASK_ENCRYPTION_KEY` and verify known task IDs/results. Back up the encryption key separately. Losing it makes the encrypted task data unrecoverable. The worker purges only terminal tasks older than the configured retention window; queued and running tasks are never removed by retention cleanup.

## Recovery semantics

A worker claims a task and receives a lease. It periodically renews that lease while the provider call is active. On process termination, the lease eventually expires; the next worker pass requeues it if retry attempts remain, otherwise marks it failed. This provides at-least-once execution, not exactly-once provider execution. Remote side effects must use provider idempotency keys or remain behind explicit user approval.

## Security boundary

Tenant identity is derived from a server-side bearer-key mapping, not from model-supplied fields. The task primary key includes tenant ID. Retrieval, cancellation, claiming and checkpointing are tenant/lease scoped. Keys must never be placed in the Android APK or Git. The GitHub memory snapshot API now resolves the tenant from the bearer credential and writes/reads under disjoint namespaces: memory/personal/encrypted for the personal key and memory/tenants/{tenant_id}/encrypted for customer keys. Snapshot records carry the authenticated tenant scope. This prevents one tenant's API calls from listing or retrieving another tenant's snapshots. The public GitHub repository still exposes ciphertext and path/timing metadata; client-side encryption keys must remain separate per tenant and must never be stored in the repository or server configuration.

## Queue monitoring and alert runbook

Poll `GET /v1/ops/task-queue` from a private monitoring system using the master key stored in its secret manager. Do not expose this endpoint publicly through a dashboard or put the key in a browser/mobile client. Suggested initial alerts (tune after observing real traffic):

- Critical: `expired_running_leases > 0` for two consecutive polls, or any task remains queued for more than 15 minutes while the worker is healthy.
- Warning: oldest queued age exceeds 5 minutes, failed tasks increase on consecutive polls, or database+WAL usage exceeds 70% of the persistent volume.
- Critical: database+WAL usage exceeds 85%; stop accepting new work and expand/clean storage only after backup verification.
- Recovery: verify the latest encrypted backup and separately stored encryption key before restoring. Restore to a new path, start a single worker, then verify known task IDs and statuses. Never overwrite the live database during an unverified drill.
- Incident containment: revoke/rotate the affected tenant bearer key in the secret manager; preserve the encrypted DB and audit logs; do not copy prompts/results into incident tickets; identify impacted tenant scope from protected server-side records.

The metrics endpoint is an observability primitive, not a complete alerting service. Alert delivery, paging ownership, service-level objectives and a staffed incident rota still require deployment configuration.

## Operational acceptance gates still required

- Provision a persistent volume and configure `NEXUS_TASK_DB_PATH` in the actual orchestrator deployment.
- Perform process-kill and host-restart recovery drills against that volume.
- Verify backup/restore of the task database and define retention/cleanup.
- Configure per-customer secrets in the production secret manager and rotate them.
- Add production metrics/alerts for queue age, retries, lease expiry, dead-letter failures and tenant-level consumption.
- Migrate to a shared database before enabling more than one orchestrator replica.


## Tenant API boundary (current)
- /v1/tasks and task read/cancel remain tenant-scoped through NEXUS_TENANT_KEYS_JSON; the personal NEXUS_API_KEY maps to the personal tenant. Tenant IDs are validated and the reserved personal identity cannot be claimed by a customer key.
- /v1/memory/snapshots uses a separate GitHub content prefix for each tenant. Tenant scope is written into the encrypted snapshot envelope. Tenant memory prefixes are validated against unsafe path components and overlap with the personal namespace.
- /v1/chat/completions, /v1/agents, and /v1/models accept tenant credentials. Provider/model configuration is selected from NEXUS_TENANT_AGENTS_JSON for the authenticated customer tenant; the personal NEXUS_AGENTS_JSON catalogue is never used as a fallback for a customer tenant. Provider credentials are resolved server-side through environment variable names and are never returned in model responses.
- Master-only operational routes, queue metrics, and tenant purge remain protected by NEXUS_API_KEY.
- Cloudflare Worker source has the parallel boundary through NEXUS_TENANT_PROVIDERS_JSON and client-ID-scoped memory paths. These source changes are not live until the Worker is deployed and each tenant's keys/provider secrets are provisioned.
- This is not yet a full enterprise multi-tenant certification. Production closure still requires tenant-specific quotas, audit retention, tenant-wide export/deletion across every storage provider, external backup isolation, production secret provisioning, cross-tenant penetration testing, and security review of logs and operational tooling.
- The SQLite task journal remains a single-replica design on a persistent local block volume. Do not scale the orchestrator horizontally until it is migrated to a shared transactional store and worker coordination is verified.
