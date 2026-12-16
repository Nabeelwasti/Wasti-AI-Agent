import json
import pytest

from app.durable_tasks import DurableTaskStore

TEST_KEY = b"MDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDA="


def test_enqueue_is_idempotent_for_same_tenant_and_payload(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    first = store.enqueue("tenant-a", "task-1", {"prompt": "hello"})
    second = store.enqueue("tenant-a", "task-1", {"prompt": "hello"})
    assert first.task_id == second.task_id
    assert first.status == "queued"
    assert second.status == "queued"


def test_enqueue_rejects_reused_id_with_different_payload(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "hello"})
    with pytest.raises(ValueError, match="different payload"):
        store.enqueue("tenant-a", "task-1", {"prompt": "changed"})


def test_tenants_cannot_read_or_claim_each_others_tasks(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-a", {"prompt": "private"})
    assert store.get("tenant-b", "task-a") is None
    assert store.claim_next("worker-b", tenant_id="tenant-b") is None
    assert store.claim_next("worker-a", tenant_id="tenant-a").task_id == "task-a"


def test_claim_checkpoint_and_complete_survive_store_recreation(tmp_path):
    path = str(tmp_path / "tasks.sqlite3")
    store = DurableTaskStore(path, TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "hello"})
    claimed = store.claim_next("worker-1", lease_seconds=60)
    assert claimed.status == "running"
    store.checkpoint("tenant-a", "task-1", "worker-1", {"stage": "agent-1", "completed": ["agent-1"]})
    DurableTaskStore(path, TEST_KEY).complete("tenant-a", "task-1", "worker-1", {"answer": "done"})
    restored = DurableTaskStore(path, TEST_KEY).get("tenant-a", "task-1")
    assert restored.status == "succeeded"
    assert restored.checkpoint == {"stage": "agent-1", "completed": ["agent-1"]}
    assert restored.result == {"answer": "done"}


def test_expired_worker_lease_is_recovered_for_retry(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "hello"}, max_attempts=2)
    store.claim_next("worker-1", lease_seconds=10)
    recovered = store.recover_expired(now=10**12)
    assert recovered == 1
    task = store.get("tenant-a", "task-1")
    assert task.status == "queued"
    assert task.attempt == 1


def test_retry_exhaustion_marks_task_failed(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "hello"}, max_attempts=1)
    store.claim_next("worker-1", lease_seconds=10)
    assert store.recover_expired(now=10**12) == 1
    task = store.get("tenant-a", "task-1")
    assert task.status == "failed"
    assert task.error_code == "worker_lease_expired"


def test_cancel_queued_task_is_terminal_and_tenant_scoped(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "hello"})
    assert store.cancel("tenant-b", "task-1") is None
    task = store.cancel("tenant-a", "task-1")
    assert task.status == "cancelled"
    assert store.claim_next("worker-1") is None


def test_running_task_cancellation_is_cooperative(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "hello"})
    store.claim_next("worker-1")
    task = store.cancel("tenant-a", "task-1")
    assert task.status == "running"
    assert task.cancel_requested is True
    store.complete("tenant-a", "task-1", "worker-1", {"answer": "ignored"})
    assert store.get("tenant-a", "task-1").status == "cancelled"


def test_checkpoint_requires_current_worker_lease(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "hello"})
    store.claim_next("worker-1")
    with pytest.raises(ValueError, match="lease"):
        store.checkpoint("tenant-a", "task-1", "worker-2", {"stage": "bad"})


def test_worker_heartbeat_renews_only_the_current_lease(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "long running"})
    claimed = store.claim_next("worker-1", lease_seconds=10)
    renewed = store.heartbeat("tenant-a", "task-1", "worker-1", lease_seconds=300)
    assert renewed.lease_until > claimed.lease_until
    with pytest.raises(ValueError, match="lease"):
        store.heartbeat("tenant-a", "task-1", "worker-2", lease_seconds=300)


def test_non_retryable_provider_error_fails_without_requeue(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "invalid"}, max_attempts=5)
    store.claim_next("worker-1")
    failed = store.fail("tenant-a", "task-1", "worker-1", "http_400", retryable=False)
    assert failed.status == "failed"
    assert failed.error_code == "http_400"


def test_payload_checkpoint_and_result_are_ciphertext_at_rest(tmp_path):
    import sqlite3

    path = str(tmp_path / "tasks.sqlite3")
    store = DurableTaskStore(path, TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "PRIVATE PROMPT TEXT"})
    claimed = store.claim_next("worker-1")
    store.checkpoint("tenant-a", "task-1", "worker-1", {"stage": "PRIVATE CHECKPOINT"})
    store.complete("tenant-a", "task-1", "worker-1", {"answer": "PRIVATE RESULT"})
    with sqlite3.connect(path) as db:
        row = db.execute(
            "SELECT payload_json,checkpoint_json,result_json FROM nexus_tasks WHERE task_id='task-1'"
        ).fetchone()
    serialized = " ".join(str(value) for value in row)
    assert "PRIVATE PROMPT TEXT" not in serialized
    assert "PRIVATE CHECKPOINT" not in serialized
    assert "PRIVATE RESULT" not in serialized
    assert store.get("tenant-a", "task-1").result == {"answer": "PRIVATE RESULT"}


def test_encrypted_task_data_cannot_be_opened_with_wrong_key(tmp_path):
    import sqlite3

    path = str(tmp_path / "tasks.sqlite3")
    store = DurableTaskStore(path, TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "private"})
    wrong = b"MTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTE="
    with pytest.raises(ValueError, match="authenticated decryption"):
        DurableTaskStore(path, wrong).get("tenant-a", "task-1")


def test_encrypted_database_backup_restores_with_recovery_key(tmp_path):
    live_path = str(tmp_path / "live.sqlite3")
    backup_path = str(tmp_path / "backup" / "tasks.sqlite3")
    store = DurableTaskStore(live_path, TEST_KEY)
    store.enqueue("tenant-a", "task-1", {"prompt": "backup secret"})
    store.claim_next("worker-1")
    store.complete("tenant-a", "task-1", "worker-1", {"answer": "recovered"})
    created = store.backup_to(backup_path)
    restored = DurableTaskStore(created, TEST_KEY)
    assert restored.get("tenant-a", "task-1").result == {"answer": "recovered"}


def test_terminal_retention_never_deletes_queued_or_running_tasks(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "done", {"prompt": "delete"})
    store.enqueue("tenant-a", "queued", {"prompt": "keep"})
    store.claim_next("worker-1")
    store.complete("tenant-a", "done", "worker-1", {"answer": "done"})
    task = store.get("tenant-a", "done")
    assert store.purge_terminal(retention_seconds=24 * 3600, now=task.updated_at + 24 * 3600 + 1) == 1
    assert store.get("tenant-a", "done") is None
    assert store.get("tenant-a", "queued").status == "queued"


def test_metrics_are_aggregated_and_do_not_expose_tenant_or_payload(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("private-tenant", "queued-1", {"prompt": "secret prompt"})
    store.enqueue("another-tenant", "queued-2", {"prompt": "another secret"})
    metrics = store.metrics(now=10**12)
    assert metrics["total_tasks"] == 2
    assert metrics["status_counts"]["queued"] == 2
    assert metrics["status_counts"]["running"] == 0
    assert metrics["oldest_queued_age_seconds"] > 0
    assert metrics["expired_running_leases"] == 0
    assert metrics["database_bytes_including_wal"] > 0
    assert "private-tenant" not in str(metrics)
    assert "secret prompt" not in str(metrics)


def test_tenant_task_deletion_refuses_active_work_and_deletes_only_target(tmp_path):
    store = DurableTaskStore(str(tmp_path / "tasks.sqlite3"), TEST_KEY)
    store.enqueue("tenant-a", "active", {"prompt": "not drained"})
    store.enqueue("tenant-b", "terminal", {"prompt": "other tenant"})
    store.claim_next("worker", tenant_id="tenant-a")
    with pytest.raises(ValueError, match="queued or running"):
        store.delete_tenant_tasks("tenant-a")
    # Cancel the running task and verify it becomes terminal before erasure.
    store.cancel("tenant-a", "active")
    store.complete("tenant-a", "active", "worker", {})
    assert store.delete_tenant_tasks("tenant-a") == 1
    assert store.get("tenant-a", "active") is None
    assert store.get("tenant-b", "terminal").status == "queued"
