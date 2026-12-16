from __future__ import annotations

import json
import os
import sqlite3
from cryptography.fernet import Fernet, InvalidToken
import time
from contextlib import closing
from dataclasses import dataclass
from pathlib import Path
from typing import Any


@dataclass(frozen=True)
class DurableTask:
    task_id: str
    tenant_id: str
    payload: dict[str, Any]
    status: str
    attempt: int
    max_attempts: int
    checkpoint: dict[str, Any] | None
    result: dict[str, Any] | None
    error_code: str | None
    cancel_requested: bool
    lease_owner: str | None
    lease_until: float | None
    created_at: float
    updated_at: float


class DurableTaskStore:
    """SQLite-backed, tenant-scoped task journal.

    Use a persistent volume for DB_PATH. WAL + FULL synchronous mode make
    committed task state recoverable after process or host restart. Workers
    must claim with a lease and checkpoint before reporting stage completion.
    """

    def __init__(self, database_path: str, encryption_key: str | bytes):
        if not database_path or database_path == ":memory:":
            raise ValueError("A persistent SQLite path is required for durable tasks")
        try:
            key_bytes = encryption_key.encode("ascii") if isinstance(encryption_key, str) else encryption_key
            self._cipher = Fernet(key_bytes)
        except (TypeError, ValueError, UnicodeEncodeError) as exc:
            raise ValueError("A valid URL-safe 32-byte Fernet key is required") from exc
        self.path = str(Path(database_path).expanduser())
        Path(self.path).parent.mkdir(parents=True, exist_ok=True)
        self._initialize()
        os.chmod(self.path, 0o600)

    def _connect(self) -> sqlite3.Connection:
        db = sqlite3.connect(self.path, timeout=15, isolation_level=None)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA busy_timeout=15000")
        db.execute("PRAGMA synchronous=FULL")
        db.execute("PRAGMA foreign_keys=ON")
        return db

    def _initialize(self) -> None:
        with closing(self._connect()) as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute("PRAGMA synchronous=FULL")
            db.execute("""
                CREATE TABLE IF NOT EXISTS nexus_tasks (
                    tenant_id TEXT NOT NULL,
                    task_id TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    status TEXT NOT NULL CHECK(status IN ('queued','running','succeeded','failed','cancelled')),
                    attempt INTEGER NOT NULL DEFAULT 0,
                    max_attempts INTEGER NOT NULL,
                    checkpoint_json TEXT,
                    result_json TEXT,
                    error_code TEXT,
                    cancel_requested INTEGER NOT NULL DEFAULT 0,
                    lease_owner TEXT,
                    lease_until REAL,
                    available_at REAL NOT NULL,
                    created_at REAL NOT NULL,
                    updated_at REAL NOT NULL,
                    PRIMARY KEY(tenant_id, task_id)
                )
            """)
            db.execute("CREATE INDEX IF NOT EXISTS nexus_tasks_claim_idx ON nexus_tasks(status, available_at, created_at)")
            db.execute("CREATE INDEX IF NOT EXISTS nexus_tasks_tenant_idx ON nexus_tasks(tenant_id, created_at DESC)")

    def _encrypt_json(self, value: dict[str, Any]) -> str:
        raw = json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode("utf-8")
        return self._cipher.encrypt(raw).decode("ascii")

    def _decrypt_json(self, token: str | None) -> dict[str, Any] | None:
        if token is None:
            return None
        try:
            value = json.loads(self._cipher.decrypt(token.encode("ascii")).decode("utf-8"))
        except (InvalidToken, UnicodeEncodeError, UnicodeDecodeError, json.JSONDecodeError) as exc:
            raise ValueError("durable task data failed authenticated decryption") from exc
        if not isinstance(value, dict):
            raise ValueError("durable task data has an invalid structure")
        return value

    def _decode(self, row: sqlite3.Row | None) -> DurableTask | None:
        if row is None:
            return None
        return DurableTask(
            task_id=row["task_id"], tenant_id=row["tenant_id"],
            payload=self._decrypt_json(row["payload_json"]) or {}, status=row["status"],
            attempt=row["attempt"], max_attempts=row["max_attempts"],
            checkpoint=self._decrypt_json(row["checkpoint_json"]),
            result=self._decrypt_json(row["result_json"]),
            error_code=row["error_code"], cancel_requested=bool(row["cancel_requested"]),
            lease_owner=row["lease_owner"], lease_until=row["lease_until"],
            created_at=row["created_at"], updated_at=row["updated_at"],
        )

    def enqueue(self, tenant_id: str, task_id: str, payload: dict[str, Any], max_attempts: int = 3) -> DurableTask:
        if not tenant_id or len(tenant_id) > 128:
            raise ValueError("tenant_id is required and must be <=128 characters")
        if not task_id or len(task_id) > 128:
            raise ValueError("task_id is required and must be <=128 characters")
        if not isinstance(payload, dict):
            raise ValueError("payload must be an object")
        if not 1 <= max_attempts <= 8:
            raise ValueError("max_attempts must be between 1 and 8")
        raw_payload = json.dumps(payload, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
        if len(raw_payload.encode("utf-8")) > 128 * 1024:
            raise ValueError("task payload exceeds 128 KiB")
        encoded = self._encrypt_json(payload)
        now = time.time()
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?", (tenant_id, task_id)).fetchone()
            if row:
                if self._decrypt_json(row["payload_json"]) != payload:
                    db.rollback()
                    raise ValueError("task_id already exists with a different payload")
                db.commit()
                return self._decode(row)
            db.execute("""
                INSERT INTO nexus_tasks(tenant_id,task_id,payload_json,status,max_attempts,available_at,created_at,updated_at)
                VALUES(?,?,?,'queued',?,?,?,?)
            """, (tenant_id, task_id, encoded, max_attempts, now, now, now))
            row = db.execute("SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?", (tenant_id, task_id)).fetchone()
            db.commit()
            return self._decode(row)

    def get(self, tenant_id: str, task_id: str) -> DurableTask | None:
        with closing(self._connect()) as db:
            return self._decode(db.execute(
                "SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?", (tenant_id, task_id)
            ).fetchone())

    def claim_next(self, worker_id: str, tenant_id: str | None = None, lease_seconds: int = 120) -> DurableTask | None:
        if not worker_id or not 10 <= lease_seconds <= 3600:
            raise ValueError("worker_id and a lease between 10 and 3600 seconds are required")
        now = time.time()
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            query = "SELECT * FROM nexus_tasks WHERE status='queued' AND cancel_requested=0 AND available_at<=?"
            args: list[Any] = [now]
            if tenant_id is not None:
                query += " AND tenant_id=?"
                args.append(tenant_id)
            query += " ORDER BY created_at ASC LIMIT 1"
            row = db.execute(query, args).fetchone()
            if row is None:
                db.commit()
                return None
            db.execute("""
                UPDATE nexus_tasks SET status='running',attempt=attempt+1,lease_owner=?,lease_until=?,updated_at=?
                WHERE tenant_id=? AND task_id=? AND status='queued'
            """, (worker_id, now + lease_seconds, now, row["tenant_id"], row["task_id"]))
            claimed = db.execute("SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?",
                                 (row["tenant_id"], row["task_id"])).fetchone()
            db.commit()
            return self._decode(claimed)

    def heartbeat(self, tenant_id: str, task_id: str, worker_id: str, lease_seconds: int = 120) -> DurableTask:
        if not 10 <= lease_seconds <= 3600:
            raise ValueError("lease_seconds must be between 10 and 3600")
        now = time.time()
        with closing(self._connect()) as db:
            changed = db.execute("""
                UPDATE nexus_tasks SET lease_until=?,updated_at=?
                WHERE tenant_id=? AND task_id=? AND status='running' AND lease_owner=? AND lease_until>?
            """, (now + lease_seconds, now, tenant_id, task_id, worker_id, now)).rowcount
            if changed != 1:
                raise ValueError("task lease is missing, expired or owned by another worker")
            return self._decode(db.execute("SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?",
                                           (tenant_id, task_id)).fetchone())

    def checkpoint(self, tenant_id: str, task_id: str, worker_id: str, checkpoint: dict[str, Any]) -> DurableTask:
        encoded = self._encrypt_json(checkpoint)
        if len(encoded.encode("utf-8")) > 64 * 1024:
            raise ValueError("checkpoint exceeds 64 KiB")
        now = time.time()
        with closing(self._connect()) as db:
            changed = db.execute("""
                UPDATE nexus_tasks SET checkpoint_json=?,updated_at=?
                WHERE tenant_id=? AND task_id=? AND status='running' AND lease_owner=? AND lease_until>?
            """, (encoded, now, tenant_id, task_id, worker_id, now)).rowcount
            if changed != 1:
                raise ValueError("task lease is missing, expired or owned by another worker")
            return self._decode(db.execute("SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?",
                                           (tenant_id, task_id)).fetchone())

    def complete(self, tenant_id: str, task_id: str, worker_id: str, result: dict[str, Any]) -> DurableTask:
        if len(json.dumps(result, ensure_ascii=False, separators=(",", ":")).encode("utf-8")) > 512 * 1024:
            raise ValueError("task result exceeds 512 KiB")
        encoded = self._encrypt_json(result)
        now = time.time()
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute(
                "SELECT cancel_requested FROM nexus_tasks WHERE tenant_id=? AND task_id=? AND status='running' AND lease_owner=? AND lease_until>?",
                (tenant_id, task_id, worker_id, now),
            ).fetchone()
            if row is None:
                db.rollback()
                raise ValueError("task lease is missing, expired or owned by another worker")
            status = "cancelled" if row["cancel_requested"] else "succeeded"
            db.execute(
                "UPDATE nexus_tasks SET status=?,result_json=?,lease_owner=NULL,lease_until=NULL,updated_at=? WHERE tenant_id=? AND task_id=?",
                (status, encoded if status == "succeeded" else None, now, tenant_id, task_id),
            )
            result_row = db.execute(
                "SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?", (tenant_id, task_id)
            ).fetchone()
            db.commit()
            return self._decode(result_row)

    def fail(
        self, tenant_id: str, task_id: str, worker_id: str, error_code: str,
        retry_delay_seconds: int = 10, retryable: bool = True
    ) -> DurableTask:
        if not error_code or len(error_code) > 80:
            raise ValueError("a bounded error code is required")
        now = time.time()
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute(
                "SELECT attempt,max_attempts,cancel_requested FROM nexus_tasks WHERE tenant_id=? AND task_id=? AND status='running' AND lease_owner=? AND lease_until>?",
                (tenant_id, task_id, worker_id, now),
            ).fetchone()
            if row is None:
                db.rollback()
                raise ValueError("task lease is missing, expired or owned by another worker")
            if row["cancel_requested"]:
                status = "cancelled"
            elif retryable and row["attempt"] < row["max_attempts"]:
                status = "queued"
            else:
                status = "failed"
            delay = max(1, min(retry_delay_seconds, 3600)) if status == "queued" else 0
            db.execute(
                "UPDATE nexus_tasks SET status=?,error_code=?,available_at=?,lease_owner=NULL,lease_until=NULL,updated_at=? WHERE tenant_id=? AND task_id=?",
                (status, error_code, now + delay, now, tenant_id, task_id),
            )
            result_row = db.execute(
                "SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?", (tenant_id, task_id)
            ).fetchone()
            db.commit()
            return self._decode(result_row)

    def cancel(self, tenant_id: str, task_id: str) -> DurableTask | None:
        now = time.time()
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute(
                "SELECT status FROM nexus_tasks WHERE tenant_id=? AND task_id=?", (tenant_id, task_id)
            ).fetchone()
            if row is None:
                db.commit()
                return None
            if row["status"] == "queued":
                db.execute(
                    "UPDATE nexus_tasks SET status='cancelled',updated_at=? WHERE tenant_id=? AND task_id=?",
                    (now, tenant_id, task_id),
                )
            elif row["status"] == "running":
                db.execute(
                    "UPDATE nexus_tasks SET cancel_requested=1,updated_at=? WHERE tenant_id=? AND task_id=?",
                    (now, tenant_id, task_id),
                )
            result_row = db.execute(
                "SELECT * FROM nexus_tasks WHERE tenant_id=? AND task_id=?", (tenant_id, task_id)
            ).fetchone()
            db.commit()
            return self._decode(result_row)


    def metrics(self, now: float | None = None) -> dict[str, Any]:
        """Return aggregate queue health without exposing task IDs, tenants or payloads."""
        current = time.time() if now is None else now
        with closing(self._connect()) as db:
            rows = db.execute(
                "SELECT status,COUNT(*) AS count FROM nexus_tasks GROUP BY status"
            ).fetchall()
            counts = {str(row["status"]): int(row["count"]) for row in rows}
            oldest = db.execute(
                "SELECT MIN(created_at) AS oldest FROM nexus_tasks WHERE status='queued'"
            ).fetchone()["oldest"]
            expired = db.execute(
                "SELECT COUNT(*) AS count FROM nexus_tasks WHERE status='running' AND lease_until<=?",
                (current,),
            ).fetchone()["count"]
            total = sum(counts.values())
        database = Path(self.path)
        disk_bytes = database.stat().st_size if database.exists() else 0
        for suffix in ("-wal", "-shm"):
            sidecar = Path(self.path + suffix)
            if sidecar.exists():
                disk_bytes += sidecar.stat().st_size
        return {
            "status_counts": {key: counts.get(key, 0) for key in ("queued", "running", "succeeded", "failed", "cancelled")},
            "total_tasks": total,
            "oldest_queued_age_seconds": max(0.0, current - float(oldest)) if oldest is not None else None,
            "expired_running_leases": int(expired),
            "database_bytes_including_wal": disk_bytes,
            "observed_at": current,
        }


    def delete_tenant_tasks(self, tenant_id: str) -> int:
        """Delete one tenant's terminal task records after all active work is drained."""
        if not tenant_id or len(tenant_id) > 128:
            raise ValueError("tenant_id is required and must be <=128 characters")
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            active = db.execute(
                "SELECT COUNT(*) AS count FROM nexus_tasks WHERE tenant_id=? AND status IN ('queued','running')",
                (tenant_id,),
            ).fetchone()["count"]
            if active:
                db.rollback()
                raise ValueError("tenant still has queued or running tasks; cancel and drain them before deletion")
            removed = db.execute("DELETE FROM nexus_tasks WHERE tenant_id=?", (tenant_id,)).rowcount
            db.commit()
            return int(removed)

    def backup_to(self, destination_path: str) -> str:
        destination = Path(destination_path).expanduser()
        if destination.resolve() == Path(self.path).resolve():
            raise ValueError("backup destination must differ from the live task database")
        destination.parent.mkdir(parents=True, exist_ok=True)
        target = sqlite3.connect(str(destination), timeout=15)
        try:
            with closing(self._connect()) as source:
                source.backup(target)
                target.commit()
        finally:
            target.close()
        os.chmod(destination, 0o600)
        return str(destination)

    def purge_terminal(self, retention_seconds: int = 30 * 24 * 3600, now: float | None = None) -> int:
        if not 24 * 3600 <= retention_seconds <= 365 * 24 * 3600:
            raise ValueError("terminal task retention must be between one and 365 days")
        current = time.time() if now is None else now
        cutoff = current - retention_seconds
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            removed = db.execute(
                "DELETE FROM nexus_tasks WHERE status IN ('succeeded','failed','cancelled') AND updated_at<?",
                (cutoff,),
            ).rowcount
            db.commit()
            return removed

    def recover_expired(self, now: float | None = None) -> int:
        current = time.time() if now is None else now
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            rows = db.execute("SELECT tenant_id,task_id,attempt,max_attempts,cancel_requested FROM nexus_tasks WHERE status='running' AND lease_until<=?", (current,)).fetchall()
            for row in rows:
                status = "cancelled" if row["cancel_requested"] else ("queued" if row["attempt"] < row["max_attempts"] else "failed")
                db.execute("""
                    UPDATE nexus_tasks SET status=?,error_code='worker_lease_expired',
                    lease_owner=NULL,lease_until=NULL,available_at=?,updated_at=?
                    WHERE tenant_id=? AND task_id=?
                """, (status, current, current, row["tenant_id"], row["task_id"]))
            db.commit()
            return len(rows)
