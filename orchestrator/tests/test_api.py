import os
import json
import asyncio
from fastapi import HTTPException
from fastapi.testclient import TestClient
from app.main import app

client = TestClient(app)

def setup_function():
    os.environ["NEXUS_API_KEY"] = "nexus-test-secret-" + "x" * 40
    os.environ["NEXUS_AGENTS_JSON"] = "{}"

def test_healthz_is_public():
    response = client.get("/healthz")
    assert response.status_code == 200
    assert response.json()["service"] == "wasti-nexus-orchestrator"

def test_models_requires_bearer_key():
    assert client.get("/v1/models").status_code == 401

def test_models_only_reports_configured_agents():
    response = client.get("/v1/models", headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]})
    assert response.status_code == 200
    assert response.json()["data"] == []

def test_hybrid_does_not_fake_participation_when_unconfigured():
    response = client.post("/v1/chat/completions",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json={"model": "nexus-hybrid", "messages": [{"role": "user", "content": "Test"}]})
    assert response.status_code == 503

def test_models_expose_auto_only_when_a_licensed_provider_is_configured():
    os.environ["NEXUS_AGENTS_JSON"] = json.dumps({
        "qwen-local": {"model": "qwen3-4b-q4", "base_url": "https://inference.example/v1", "capabilities": ["chat", "coding"], "commercial_allowed": True, "license_status": "verified"}
    })
    response = client.get("/v1/models", headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]})
    assert response.status_code == 200
    data = response.json()["data"]
    assert data[0]["id"] == "qwen-local"
    assert data[0]["capabilities"] == ["chat", "coding"]
    assert data[0]["inference"] == "self-hosted"
    assert data[-1]["id"] == "nexus-auto"
    assert not any(item["id"] == "nexus-hybrid" for item in data)


def test_customer_mode_hides_pending_or_restricted_licences():
    os.environ["NEXUS_AGENTS_JSON"] = json.dumps({
        "pending": {"model": "unreviewed", "base_url": "https://inference.example/v1", "capabilities": ["chat"], "commercial_allowed": True, "license_status": "review_required"}
    })
    response = client.get("/v1/models", headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]})
    assert response.status_code == 200
    assert response.json()["data"] == []


def test_auto_mode_falls_back_after_first_provider_failure_without_logging_untrusted_provider_data(monkeypatch, caplog):
    os.environ["NEXUS_AGENTS_JSON"] = json.dumps({
        "coder": {"model": "coder-model", "base_url": "https://coder.example/v1", "capabilities": ["coding", "chat"], "commercial_allowed": True, "license_status": "verified", "priority": 1},
        "general": {"model": "general-model", "base_url": "https://general.example/v1", "capabilities": ["chat"], "commercial_allowed": True, "license_status": "verified", "priority": 2}
    })
    calls = []
    async def fake_call(agent_id, config, messages, temperature, max_tokens):
        calls.append(agent_id)
        if agent_id == "coder":
            raise RuntimeError("temporary provider failure")
        return {"agent": agent_id, "model": config["model"], "content": "Fallback succeeded."}
    monkeypatch.setattr("app.main.call_agent", fake_call)
    response = client.post("/v1/chat/completions",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json={"model": "nexus-auto", "messages": [{"role": "user", "content": "Debug this Python stack trace"}], "nexus": {"mode": "auto"}})
    assert response.status_code == 200
    data = response.json()
    assert data["choices"][0]["message"]["content"] == "Fallback succeeded."
    assert data["nexus"]["selected_agent"] == "general"
    assert data["nexus"]["failed_agents"][0]["agent"] == "coder"
    assert data["nexus"]["failed_agents"][0]["error"] == "Provider request failed"
    assert "temporary provider failure" not in response.text
    assert "coder" not in caplog.text
    assert "temporary provider failure" not in caplog.text
    assert calls == ["coder", "general"]


def test_auto_mode_fails_closed_for_image_without_vision_provider(monkeypatch):
    os.environ["NEXUS_AGENTS_JSON"] = json.dumps({
        "text": {"model": "text-model", "base_url": "https://text.example/v1", "capabilities": ["chat"], "commercial_allowed": True, "license_status": "verified"}
    })
    async def should_not_call(*args, **kwargs):
        raise AssertionError("text-only provider must not be called for image input")
    monkeypatch.setattr("app.main.call_agent", should_not_call)
    response = client.post("/v1/chat/completions",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json={"model": "nexus-auto", "messages": [{"role": "user", "content": "Analyze this image"}], "nexus": {"mode": "auto"}})
    assert response.status_code == 503



def test_single_mode_does_not_expose_upstream_exception_or_log_untrusted_provider_data(monkeypatch, caplog):
    import httpx

    os.environ["NEXUS_AGENTS_JSON"] = json.dumps({
        "private-provider": {
            "model": "private-model",
            "base_url": "https://private-inference.example/v1",
            "capabilities": ["chat"],
            "commercial_allowed": True,
            "license_status": "verified",
        }
    })

    async def fail_with_sensitive_upstream_details(*args, **kwargs):
        raise httpx.ConnectError("connect failed to https://private-inference.example with internal path /srv/weights")

    monkeypatch.setattr("app.main.call_agent", fail_with_sensitive_upstream_details)
    response = client.post(
        "/v1/chat/completions",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json={
            "model": "private-provider",
            "messages": [{"role": "user", "content": "hello"}],
            "nexus": {"mode": "single"},
        },
    )

    assert response.status_code == 502
    assert response.json()["detail"] == "Upstream provider request failed"
    assert "private-inference.example" not in response.text
    assert "/srv/weights" not in response.text
    assert "private-provider" not in caplog.text
    assert "private-inference.example" not in caplog.text
    assert "/srv/weights" not in caplog.text


def test_hybrid_synthesis_error_does_not_expose_upstream_details_or_log_untrusted_data(monkeypatch, caplog):
    import httpx

    os.environ["NEXUS_AGENTS_JSON"] = json.dumps({
        "specialist-a": {
            "model": "model-a", "base_url": "https://a.example/v1",
            "capabilities": ["chat"], "commercial_allowed": True, "license_status": "verified",
        },
        "specialist-b": {
            "model": "model-b", "base_url": "https://b.example/v1",
            "capabilities": ["chat"], "commercial_allowed": True, "license_status": "verified",
        },
        "synth": {
            "model": "synth-model", "base_url": "https://private-synthesis.example/v1",
            "capabilities": ["chat"], "commercial_allowed": True, "license_status": "verified",
        },
    })

    async def fake_call(agent_id, config, messages, temperature, max_tokens):
        if agent_id == "synth":
            raise httpx.ConnectError("private synthesis host https://private-synthesis.example and /srv/model-cache")
        return {"agent": agent_id, "model": config["model"], "content": f"Answer from {agent_id}"}

    monkeypatch.setattr("app.main.call_agent", fake_call)
    response = client.post(
        "/v1/chat/completions",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json={
            "model": "nexus-hybrid",
            "messages": [{"role": "user", "content": "Compare these perspectives."}],
            "nexus": {"mode": "hybrid", "agents": ["specialist-a", "specialist-b"], "review_rounds": 0, "synthesis_agent": "synth"},
        },
    )

    assert response.status_code == 502
    assert response.json()["detail"]["message"] == "Synthesis provider request failed"
    assert "private-synthesis.example" not in response.text
    assert "/srv/model-cache" not in response.text
    assert "synth-model" not in caplog.text
    assert "private-synthesis.example" not in caplog.text
    assert "/srv/model-cache" not in caplog.text


def _batch_payload(task_ids):
    return {
        "tasks": [
            {
                "task_id": task_id,
                "request": {
                    "model": "nexus-auto",
                    "messages": [{"role": "user", "content": f"Independent task {task_id}"}],
                    "nexus": {"mode": "auto"},
                },
            }
            for task_id in task_ids
        ]
    }


def test_batch_tasks_execute_concurrently_with_a_configurable_bound(monkeypatch):
    monkeypatch.setenv("NEXUS_MAX_PARALLEL_TASKS", "2")
    active = 0
    maximum_active = 0

    async def fake_chat(request, authorization=None):
        nonlocal active, maximum_active
        active += 1
        maximum_active = max(maximum_active, active)
        await asyncio.sleep(0.03)
        active -= 1
        return {"model": request.model, "content": "completed"}

    monkeypatch.setattr("app.main.chat_completions", fake_chat)
    response = client.post(
        "/v1/tasks/batch",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json=_batch_payload(["research", "coding", "summary"]),
    )

    assert response.status_code == 200
    data = response.json()
    assert data["total"] == 3
    assert data["completed"] == 3
    assert data["failed"] == 0
    assert data["max_parallel_tasks"] == 2
    assert maximum_active == 2
    assert {item["task_id"] for item in data["results"]} == {"research", "coding", "summary"}
    assert all(item["status"] == "completed" for item in data["results"])


def test_batch_task_failure_does_not_cancel_other_tasks(monkeypatch):
    async def fake_chat(request, authorization=None):
        if "task failed" in request.messages[0].content:
            raise HTTPException(status_code=503, detail="Provider temporarily unavailable")
        await asyncio.sleep(0)
        return {"content": "independent success"}

    monkeypatch.setattr("app.main.chat_completions", fake_chat)
    payload = _batch_payload(["good", "bad", "also-good"])
    payload["tasks"][1]["request"]["messages"][0]["content"] = "task failed"
    response = client.post(
        "/v1/tasks/batch",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json=payload,
    )

    assert response.status_code == 200
    data = response.json()
    assert data["completed"] == 2
    assert data["failed"] == 1
    by_id = {item["task_id"]: item for item in data["results"]}
    assert by_id["bad"]["status"] == "failed"
    assert by_id["bad"]["error"]["status_code"] == 503
    assert by_id["good"]["status"] == "completed"
    assert by_id["also-good"]["status"] == "completed"


def test_batch_rejects_duplicate_task_ids():
    response = client.post(
        "/v1/tasks/batch",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json=_batch_payload(["duplicate", "duplicate"]),
    )
    assert response.status_code == 422
    assert "unique" in response.json()["detail"]


def test_durable_task_api_persists_and_scopes_tasks_by_tenant(tmp_path, monkeypatch):
    from fastapi.testclient import TestClient
    import app.main as main
    from app.main import app

    async def idle_worker():
        await asyncio.Event().wait()
    monkeypatch.setattr(main, "_durable_task_worker", idle_worker)
    monkeypatch.setenv("NEXUS_TASK_DB_PATH", str(tmp_path / "durable.sqlite3"))
    monkeypatch.setenv("NEXUS_TASK_ENCRYPTION_KEY", "MDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDA=")
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({
        "tenant-a": "tenant-a-secret-" + "a" * 40,
        "tenant-b": "tenant-b-secret-" + "b" * 40,
    }))
    headers_a = {"Authorization": "Bearer tenant-a-secret-" + "a" * 40}
    headers_b = {"Authorization": "Bearer tenant-b-secret-" + "b" * 40}
    payload = {
        "task_id": "durable-check-1",
        "request": {"model": "nexus-auto", "messages": [{"role": "user", "content": "hello"}]},
        "max_attempts": 2,
    }
    with TestClient(app) as isolated_client:
        created = isolated_client.post("/v1/tasks", headers=headers_a, json=payload)
        assert created.status_code == 202
        assert created.json()["status"] == "queued"
        assert isolated_client.get("/v1/tasks/durable-check-1", headers=headers_a).status_code == 200
        assert isolated_client.get("/v1/tasks/durable-check-1", headers=headers_b).status_code == 404
        cancelled = isolated_client.delete("/v1/tasks/durable-check-1", headers=headers_a)
        assert cancelled.status_code == 200
        assert cancelled.json()["status"] in {"cancelled", "running"}
        if cancelled.json()["status"] == "running":
            assert cancelled.json()["cancel_requested"] is True


def test_durable_task_api_fails_closed_without_persistent_database(tmp_path, monkeypatch):
    from fastapi.testclient import TestClient
    from app.main import app

    monkeypatch.delenv("NEXUS_TASK_DB_PATH", raising=False)
    headers = {"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]}
    with TestClient(app) as isolated_client:
        response = isolated_client.post("/v1/tasks", headers=headers, json={
            "task_id": "no-db",
            "request": {"model": "nexus-auto", "messages": [{"role": "user", "content": "hello"}]},
        })
    assert response.status_code == 503


def test_durable_task_api_rejects_idempotency_key_payload_conflict(tmp_path, monkeypatch):
    import app.main as main
    from fastapi.testclient import TestClient
    from app.main import app

    async def idle_worker():
        await asyncio.Event().wait()
    monkeypatch.setattr(main, "_durable_task_worker", idle_worker)
    monkeypatch.setenv("NEXUS_TASK_DB_PATH", str(tmp_path / "durable.sqlite3"))
    monkeypatch.setenv("NEXUS_TASK_ENCRYPTION_KEY", "MDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDA=")
    headers = {"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]}
    first = {
        "task_id": "stable-id",
        "request": {"model": "nexus-auto", "messages": [{"role": "user", "content": "hello"}]},
    }
    changed = {
        "task_id": "stable-id",
        "request": {"model": "nexus-auto", "messages": [{"role": "user", "content": "different"}]},
    }
    with TestClient(app) as isolated_client:
        assert isolated_client.post("/v1/tasks", headers=headers, json=first).status_code == 202
        assert isolated_client.post("/v1/tasks", headers=headers, json=changed).status_code == 409



def test_customer_task_key_can_read_model_catalogue_but_not_master_operations(monkeypatch):
    from fastapi.testclient import TestClient
    from app.main import app

    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({
        "customer-a": "customer-a-secret-" + "a" * 40,
    }))
    monkeypatch.setenv("NEXUS_TENANT_AGENTS_JSON", json.dumps({"customer-a": {}}))
    headers = {"Authorization": "Bearer customer-a-secret-" + "a" * 40}
    with TestClient(app) as isolated_client:
        assert isolated_client.get("/v1/models", headers=headers).status_code == 200
        assert isolated_client.get("/v1/ops/task-queue", headers=headers).status_code == 401


def test_durable_task_api_fails_closed_without_encryption_key(tmp_path, monkeypatch):
    from fastapi.testclient import TestClient
    from app.main import app

    monkeypatch.setenv("NEXUS_TASK_DB_PATH", str(tmp_path / "durable.sqlite3"))
    monkeypatch.delenv("NEXUS_TASK_ENCRYPTION_KEY", raising=False)
    headers = {"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]}
    with TestClient(app) as isolated_client:
        response = isolated_client.post("/v1/tasks", headers=headers, json={
            "task_id": "no-encryption-key",
            "request": {"model": "nexus-auto", "messages": [{"role": "user", "content": "private"}]},
        })
    assert response.status_code == 503


def test_duplicate_customer_bearer_keys_fail_closed(monkeypatch):
    from fastapi.testclient import TestClient
    from app.main import app

    shared = "same-customer-secret-" + "z" * 40
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({
        "customer-a": shared,
        "customer-b": shared,
    }))
    headers = {"Authorization": "Bearer " + shared}
    with TestClient(app) as isolated_client:
        response = isolated_client.post("/v1/tasks", headers=headers, json={
            "task_id": "ambiguous-tenant",
            "request": {"model": "nexus-auto", "messages": [{"role": "user", "content": "hello"}]},
        })
    assert response.status_code == 503


def test_task_queue_metrics_require_master_key_and_hide_customer_identifiers(tmp_path, monkeypatch):
    import app.main as main
    from app.durable_tasks import DurableTaskStore
    from fastapi.testclient import TestClient

    async def idle_worker():
        await asyncio.Event().wait()

    monkeypatch.setattr(main, "_durable_task_worker", idle_worker)
    monkeypatch.setenv("NEXUS_TASK_DB_PATH", str(tmp_path / "durable.sqlite3"))
    monkeypatch.setenv("NEXUS_TASK_ENCRYPTION_KEY", "MDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDA=")
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({
        "customer-a": "customer-a-secret-" + "a" * 40,
    }))
    store = DurableTaskStore(
        str(tmp_path / "durable.sqlite3"),
        "MDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDA=",
    )
    store.enqueue("customer-a", "task-secret-id", {"prompt": "private customer text"})
    master = {"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]}
    customer = {"Authorization": "Bearer customer-a-secret-" + "a" * 40}

    with TestClient(app) as isolated_client:
        assert isolated_client.get("/v1/ops/task-queue").status_code == 401
        assert isolated_client.get("/v1/ops/task-queue", headers=customer).status_code == 401
        response = isolated_client.get("/v1/ops/task-queue", headers=master)

    assert response.status_code == 200
    metrics = response.json()
    assert metrics["status_counts"]["queued"] == 1
    assert metrics["total_tasks"] == 1
    assert "customer-a" not in response.text
    assert "task-secret-id" not in response.text
    assert "private customer text" not in response.text


def test_tenant_task_purge_is_master_only_confirmed_and_requires_drained_queue(tmp_path, monkeypatch):
    import app.main as main
    from app.durable_tasks import DurableTaskStore
    from fastapi.testclient import TestClient

    async def idle_worker():
        await asyncio.Event().wait()

    monkeypatch.setattr(main, "_durable_task_worker", idle_worker)
    database = str(tmp_path / "durable.sqlite3")
    key = "MDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDA="
    monkeypatch.setenv("NEXUS_TASK_DB_PATH", database)
    monkeypatch.setenv("NEXUS_TASK_ENCRYPTION_KEY", key)
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({
        "customer-a": "customer-a-secret-" + "a" * 40,
    }))
    store = DurableTaskStore(database, key)
    store.enqueue("customer-a", "terminal-task", {"prompt": "private"})
    store.claim_next("cleanup-worker", tenant_id="customer-a")
    store.complete("customer-a", "terminal-task", "cleanup-worker", {"status": "completed"})
    master = {"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]}
    customer = {"Authorization": "Bearer customer-a-secret-" + "a" * 40}

    with TestClient(app) as isolated_client:
        assert isolated_client.post(
            "/v1/ops/tenants/customer-a/tasks/purge",
            headers=customer, json={"confirm_tenant_id": "customer-a"},
        ).status_code == 401
        assert isolated_client.post(
            "/v1/ops/tenants/customer-a/tasks/purge",
            headers=master, json={"confirm_tenant_id": "customer-b"},
        ).status_code == 400
        response = isolated_client.post(
            "/v1/ops/tenants/customer-a/tasks/purge",
            headers=master, json={"confirm_tenant_id": "customer-a"},
        )

    assert response.status_code == 200
    assert response.json()["deleted_task_records"] == 1
    assert store.get("customer-a", "terminal-task") is None


def test_tenant_memory_write_is_scoped_to_authenticated_tenant(monkeypatch):
    from datetime import datetime, timezone
    import uuid

    captured = {}
    class FakeTenantMemoryStore:
        def __init__(self, tenant_id=None):
            captured["tenant_id"] = tenant_id
        async def save(self, record):
            captured["record"] = record
            return {"snapshot_id": record["record_id"], "commit_sha": "a" * 40, "path": "tenant/path"}

    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({"customer-a": "tenant-secret-" + "a" * 40}))
    monkeypatch.setattr("app.main.GitHubMemoryStore", FakeTenantMemoryStore)
    payload = {
        "snapshot_id": str(uuid.uuid4()),
        "created_at": datetime.now(timezone.utc).isoformat(),
        "key_id": "pbkdf2-sha256-600k-v1",
        "kdf": "PBKDF2-HMAC-SHA256",
        "iterations": 600000,
        "salt": "AAAAAAAAAAAAAAAAAAAAAA",
        "nonce": "YWJjZGVmZ2hpamts",
        "ciphertext": "MDEyMzQ1Njc4OWFiY2RlZg",
    }
    response = client.post(
        "/v1/memory/snapshots",
        headers={"Authorization": "Bearer " + "tenant-secret-" + "a" * 40},
        json=payload,
    )
    assert response.status_code == 201
    assert captured["tenant_id"] == "customer-a"
    assert captured["record"]["tenant_scope"] == "customer-a"


def test_personal_master_key_cannot_be_confused_with_customer_tenant(monkeypatch):
    from app.main import tenant_id_from_authorization
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({"customer-a": "tenant-secret-" + "a" * 40}))
    assert tenant_id_from_authorization("Bearer " + os.environ["NEXUS_API_KEY"]) == "personal"
    assert tenant_id_from_authorization("Bearer " + "tenant-secret-" + "a" * 40) == "customer-a"


def test_tenant_key_can_use_stateless_chat_without_master_key(monkeypatch):
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({"customer-a": "tenant-secret-" + "a" * 40}))
    monkeypatch.setenv("NEXUS_TENANT_AGENTS_JSON", json.dumps({"customer-a": {
        "shared-local": {
            "model": "local-model",
            "base_url": "https://inference.example/v1",
            "capabilities": ["chat"],
            "commercial_allowed": True,
            "license_status": "verified",
        }
    }}))
    async def fake_call(agent_id, config, messages, temperature, max_tokens):
        return {"agent": agent_id, "model": config["model"], "content": "tenant response"}
    monkeypatch.setattr("app.main.call_agent", fake_call)
    response = client.post(
        "/v1/chat/completions",
        headers={"Authorization": "Bearer " + "tenant-secret-" + "a" * 40},
        json={"model": "shared-local", "messages": [{"role": "user", "content": "hello"}]},
    )
    assert response.status_code == 200
    assert response.json()["choices"][0]["message"]["content"] == "tenant response"


def test_tenant_model_catalogue_isolated_from_personal_provider_configuration(monkeypatch):
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({"customer-a": "tenant-secret-" + "a" * 40}))
    monkeypatch.setenv("NEXUS_AGENTS_JSON", json.dumps({
        "personal-only": {"model": "personal-model", "base_url": "https://personal.example/v1",
                          "capabilities": ["chat"], "commercial_allowed": True, "license_status": "verified"}
    }))
    monkeypatch.setenv("NEXUS_TENANT_AGENTS_JSON", json.dumps({"customer-a": {
        "customer-model": {"model": "customer-model", "base_url": "https://customer.example/v1",
                           "capabilities": ["chat"], "commercial_allowed": True, "license_status": "verified"}
    }}))
    response = client.get("/v1/models", headers={"Authorization": "Bearer " + "tenant-secret-" + "a" * 40})
    assert response.status_code == 200
    ids = [item["id"] for item in response.json()["data"]]
    assert "customer-model" in ids
    assert "personal-only" not in ids


def test_tenant_api_fails_closed_without_tenant_specific_provider_configuration(monkeypatch):
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({"customer-a": "tenant-secret-" + "a" * 40}))
    monkeypatch.delenv("NEXUS_TENANT_AGENTS_JSON", raising=False)
    response = client.get("/v1/models", headers={"Authorization": "Bearer " + "tenant-secret-" + "a" * 40})
    assert response.status_code == 503


def test_personal_tenant_id_is_reserved_for_master_credential(monkeypatch):
    key = "reserved-personal-tenant-key-" + "z" * 40
    monkeypatch.setenv("NEXUS_TENANT_KEYS_JSON", json.dumps({"personal": key}))
    response = client.get("/v1/models", headers={"Authorization": "Bearer " + key})
    assert response.status_code == 503


def test_hybrid_specialist_failure_does_not_log_provider_id_or_exception_details(monkeypatch, caplog):
    os.environ["NEXUS_AGENTS_JSON"] = json.dumps({
        "private-specialist": {
            "model": "private-model",
            "base_url": "https://private-provider.example/v1",
            "capabilities": ["chat"],
            "commercial_allowed": True,
            "license_status": "verified",
        },
        "healthy-specialist": {
            "model": "healthy-model",
            "base_url": "https://healthy.example/v1",
            "capabilities": ["chat"],
            "commercial_allowed": True,
            "license_status": "verified",
        },
    })

    async def fake_call(agent_id, config, messages, temperature, max_tokens):
        if agent_id == "private-specialist":
            raise RuntimeError("private host https://private-provider.example /srv/private-weights")
        return {"agent": agent_id, "model": config["model"], "content": "A safe specialist result."}

    monkeypatch.setattr("app.main.call_agent", fake_call)
    response = client.post(
        "/v1/chat/completions",
        headers={"Authorization": "Bearer " + os.environ["NEXUS_API_KEY"]},
        json={
            "model": "nexus-hybrid",
            "messages": [{"role": "user", "content": "Compare two approaches."}],
            "nexus": {"mode": "hybrid", "agents": ["private-specialist", "healthy-specialist"], "review_rounds": 0},
        },
    )

    assert response.status_code == 200
    assert "A safe specialist result." in response.text
    assert "private-specialist" not in caplog.text
    assert "private-provider.example" not in caplog.text
    assert "/srv/private-weights" not in caplog.text
