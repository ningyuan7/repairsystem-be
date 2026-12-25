"""自建薄 Checkpointer：兼容 LangGraph CheckpointTuple 语义，落现有 MySQL 的 agent_checkpoints / agent_checkpoint_writes 表。

不依赖 RediSearch/RedisJSON，也不依赖维护不活跃的第三方 MySQL checkpointer 包。
"""
from __future__ import annotations

import json
import threading
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Any, Protocol


@dataclass(frozen=True)
class CheckpointTuple:
    config: dict[str, Any]
    checkpoint: dict[str, Any]
    metadata: dict[str, Any]
    parent_config: dict[str, Any] | None
    pending_writes: list[tuple[str, str, Any]]


class CheckpointBackend(Protocol):
    def save_checkpoint(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
        parent_checkpoint_id: str | None,
        checkpoint_blob: bytes,
        metadata_json: str,
        expires_at: datetime,
    ) -> None: ...

    def save_writes(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
        task_id: str,
        writes: list[tuple[int, str, bytes]],
    ) -> None: ...

    def load_checkpoint(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str | None,
    ) -> tuple[str, str | None, bytes, str] | None: ...

    def load_writes(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
    ) -> list[tuple[str, str, bytes]]: ...

    def delete_expired(self, now: datetime) -> int: ...


class InMemoryCheckpointBackend:
    """线程安全内存后端：用于单测与无数据库本地开发。"""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        # (thread_id, ns) -> list of records
        self._checkpoints: dict[tuple[str, str], list[dict[str, Any]]] = {}
        # (thread_id, ns, checkpoint_id) -> list of (task_id, idx, channel, blob)
        self._writes: dict[tuple[str, str, str], list[tuple[str, int, str, bytes]]] = {}

    def save_checkpoint(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
        parent_checkpoint_id: str | None,
        checkpoint_blob: bytes,
        metadata_json: str,
        expires_at: datetime,
    ) -> None:
        with self._lock:
            key = (thread_id, checkpoint_ns)
            bucket = self._checkpoints.setdefault(key, [])
            bucket[:] = [r for r in bucket if r["checkpoint_id"] != checkpoint_id]
            bucket.append(
                {
                    "checkpoint_id": checkpoint_id,
                    "parent_checkpoint_id": parent_checkpoint_id,
                    "checkpoint_blob": checkpoint_blob,
                    "metadata_json": metadata_json,
                    "expires_at": expires_at,
                }
            )

    def save_writes(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
        task_id: str,
        writes: list[tuple[int, str, bytes]],
    ) -> None:
        with self._lock:
            wkey = (thread_id, checkpoint_ns, checkpoint_id)
            bucket = self._writes.setdefault(wkey, [])
            for idx, channel, blob in writes:
                bucket[:] = [w for w in bucket if not (w[0] == task_id and w[1] == idx)]
                bucket.append((task_id, idx, channel, blob))

    def load_checkpoint(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str | None,
    ) -> tuple[str, str | None, bytes, str] | None:
        with self._lock:
            bucket = self._checkpoints.get((thread_id, checkpoint_ns), [])
            if not bucket:
                return None
            if checkpoint_id is None:
                rec = bucket[-1]
            else:
                rec = next((r for r in bucket if r["checkpoint_id"] == checkpoint_id), None)
            if rec is None:
                return None
            return (
                rec["checkpoint_id"],
                rec["parent_checkpoint_id"],
                rec["checkpoint_blob"],
                rec["metadata_json"],
            )

    def load_writes(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
    ) -> list[tuple[str, str, bytes]]:
        with self._lock:
            rows = self._writes.get((thread_id, checkpoint_ns, checkpoint_id), [])
            return [(task_id, channel, blob) for task_id, _idx, channel, blob in rows]

    def delete_expired(self, now: datetime) -> int:
        with self._lock:
            deleted = 0
            for key, bucket in list(self._checkpoints.items()):
                kept = []
                for rec in bucket:
                    if rec["expires_at"] <= now:
                        deleted += 1
                        self._writes.pop((key[0], key[1], rec["checkpoint_id"]), None)
                    else:
                        kept.append(rec)
                if kept:
                    self._checkpoints[key] = kept
                else:
                    del self._checkpoints[key]
            return deleted


class MySqlCheckpointBackend:
    """仅操作 agent_checkpoints / agent_checkpoint_writes 两张表的薄 MySQL 后端，不触碰任何业务表。"""

    def __init__(self, host: str, port: int, user: str, password: str, database: str) -> None:
        self._conn_kwargs = {
            "host": host,
            "port": port,
            "user": user,
            "password": password,
            "database": database,
            "charset": "utf8mb4",
            "autocommit": True,
        }

    def _connect(self):
        import pymysql  # 延迟导入，确保无驱动环境下单测也可运行

        return pymysql.connect(**self._conn_kwargs)

    def save_checkpoint(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
        parent_checkpoint_id: str | None,
        checkpoint_blob: bytes,
        metadata_json: str,
        expires_at: datetime,
    ) -> None:
        sql = (
            "INSERT INTO agent_checkpoints"
            "(thread_id, checkpoint_ns, checkpoint_id, parent_checkpoint_id, checkpoint_type, checkpoint_blob, metadata_json, expires_at) "
            "VALUES (%s, %s, %s, %s, 'json', %s, %s, %s) "
            "ON DUPLICATE KEY UPDATE checkpoint_blob=VALUES(checkpoint_blob), metadata_json=VALUES(metadata_json), expires_at=VALUES(expires_at)"
        )
        with self._connect() as conn, conn.cursor() as cur:
            cur.execute(
                sql,
                (
                    thread_id,
                    checkpoint_ns,
                    checkpoint_id,
                    parent_checkpoint_id,
                    checkpoint_blob,
                    metadata_json,
                    expires_at.astimezone(timezone.utc).replace(tzinfo=None),
                ),
            )

    def save_writes(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
        task_id: str,
        writes: list[tuple[int, str, bytes]],
    ) -> None:
        sql = (
            "INSERT INTO agent_checkpoint_writes"
            "(thread_id, checkpoint_ns, checkpoint_id, task_id, idx, channel, value_type, value_blob) "
            "VALUES (%s, %s, %s, %s, %s, %s, 'json', %s) "
            "ON DUPLICATE KEY UPDATE channel=VALUES(channel), value_blob=VALUES(value_blob)"
        )
        with self._connect() as conn, conn.cursor() as cur:
            for idx, channel, blob in writes:
                cur.execute(sql, (thread_id, checkpoint_ns, checkpoint_id, task_id, idx, channel, blob))

    def load_checkpoint(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str | None,
    ) -> tuple[str, str | None, bytes, str] | None:
        with self._connect() as conn, conn.cursor() as cur:
            if checkpoint_id:
                cur.execute(
                    "SELECT checkpoint_id, parent_checkpoint_id, checkpoint_blob, metadata_json "
                    "FROM agent_checkpoints WHERE thread_id=%s AND checkpoint_ns=%s AND checkpoint_id=%s LIMIT 1",
                    (thread_id, checkpoint_ns, checkpoint_id),
                )
            else:
                cur.execute(
                    "SELECT checkpoint_id, parent_checkpoint_id, checkpoint_blob, metadata_json "
                    "FROM agent_checkpoints WHERE thread_id=%s AND checkpoint_ns=%s ORDER BY created_at DESC LIMIT 1",
                    (thread_id, checkpoint_ns),
                )
            row = cur.fetchone()
            if not row:
                return None
            return (row[0], row[1], bytes(row[2]), row[3] if isinstance(row[3], str) else json.dumps(row[3]))

    def load_writes(
        self,
        thread_id: str,
        checkpoint_ns: str,
        checkpoint_id: str,
    ) -> list[tuple[str, str, bytes]]:
        with self._connect() as conn, conn.cursor() as cur:
            cur.execute(
                "SELECT task_id, channel, value_blob FROM agent_checkpoint_writes "
                "WHERE thread_id=%s AND checkpoint_ns=%s AND checkpoint_id=%s ORDER BY idx ASC",
                (thread_id, checkpoint_ns, checkpoint_id),
            )
            return [(r[0], r[1], bytes(r[2])) for r in cur.fetchall()]

    def delete_expired(self, now: datetime) -> int:
        cutoff = now.astimezone(timezone.utc).replace(tzinfo=None)
        with self._connect() as conn, conn.cursor() as cur:
            cur.execute(
                "DELETE w FROM agent_checkpoint_writes w "
                "JOIN agent_checkpoints c ON c.thread_id=w.thread_id AND c.checkpoint_ns=w.checkpoint_ns AND c.checkpoint_id=w.checkpoint_id "
                "WHERE c.expires_at IS NOT NULL AND c.expires_at <= %s",
                (cutoff,),
            )
            cur.execute(
                "DELETE FROM agent_checkpoints WHERE expires_at IS NOT NULL AND expires_at <= %s",
                (cutoff,),
            )
            return int(cur.rowcount or 0)


class ThinMySqlCheckpointer:
    """薄 Saver 封装：支持写入、读取、中断恢复（含 pending_writes）、并发安全与过期清理。"""

    def __init__(self, backend: CheckpointBackend, ttl_seconds: int = 7 * 24 * 3600) -> None:
        self._backend = backend
        self._ttl_seconds = ttl_seconds

    @property
    def backend_name(self) -> str:
        return self._backend.__class__.__name__

    def put(
        self,
        config: dict[str, Any],
        checkpoint: dict[str, Any],
        metadata: dict[str, Any],
        now: datetime | None = None,
    ) -> dict[str, Any]:
        conf = config.get("configurable", {})
        thread_id = str(conf["thread_id"])
        checkpoint_ns = str(conf.get("checkpoint_ns", ""))
        parent_id = conf.get("checkpoint_id")
        checkpoint_id = str(checkpoint["id"])
        ref_now = now or datetime.now(timezone.utc)
        expires_at = ref_now + timedelta(seconds=self._ttl_seconds)

        blob = json.dumps(checkpoint, ensure_ascii=False, default=str).encode("utf-8")
        meta_json = json.dumps(metadata or {}, ensure_ascii=False, default=str)
        self._backend.save_checkpoint(thread_id, checkpoint_ns, checkpoint_id, parent_id, blob, meta_json, expires_at)

        return {
            "configurable": {
                "thread_id": thread_id,
                "checkpoint_ns": checkpoint_ns,
                "checkpoint_id": checkpoint_id,
            }
        }

    def put_writes(
        self,
        config: dict[str, Any],
        writes: list[tuple[str, Any]],
        task_id: str,
    ) -> None:
        conf = config.get("configurable", {})
        thread_id = str(conf["thread_id"])
        checkpoint_ns = str(conf.get("checkpoint_ns", ""))
        checkpoint_id = str(conf["checkpoint_id"])
        encoded = [
            (idx, channel, json.dumps(value, ensure_ascii=False, default=str).encode("utf-8"))
            for idx, (channel, value) in enumerate(writes)
        ]
        self._backend.save_writes(thread_id, checkpoint_ns, checkpoint_id, task_id, encoded)

    def get_tuple(self, config: dict[str, Any]) -> CheckpointTuple | None:
        conf = config.get("configurable", {})
        thread_id = str(conf["thread_id"])
        checkpoint_ns = str(conf.get("checkpoint_ns", ""))
        requested_id = conf.get("checkpoint_id")

        loaded = self._backend.load_checkpoint(thread_id, checkpoint_ns, requested_id)
        if loaded is None:
            return None
        cp_id, parent_id, blob, meta_json = loaded
        checkpoint = json.loads(blob.decode("utf-8"))
        metadata = json.loads(meta_json) if meta_json else {}
        raw_writes = self._backend.load_writes(thread_id, checkpoint_ns, cp_id)
        pending_writes = [(task_id, ch, json.loads(val.decode("utf-8"))) for task_id, ch, val in raw_writes]

        parent_cfg = (
            {"configurable": {"thread_id": thread_id, "checkpoint_ns": checkpoint_ns, "checkpoint_id": parent_id}}
            if parent_id
            else None
        )
        return CheckpointTuple(
            config={"configurable": {"thread_id": thread_id, "checkpoint_ns": checkpoint_ns, "checkpoint_id": cp_id}},
            checkpoint=checkpoint,
            metadata=metadata,
            parent_config=parent_cfg,
            pending_writes=pending_writes,
        )

    def cleanup_expired(self, now: datetime | None = None) -> int:
        return self._backend.delete_expired(now or datetime.now(timezone.utc))
