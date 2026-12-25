"""自建薄 Checkpointer（MySQL / 内存兼容后端）独立测试：写入、读取、恢复、并发、过期清理。"""
from __future__ import annotations

import threading
from datetime import datetime, timedelta, timezone

from checkpointer import InMemoryCheckpointBackend, ThinMySqlCheckpointer


def test_put_get_and_resume_with_pending_writes():
    saver = ThinMySqlCheckpointer(backend=InMemoryCheckpointBackend())
    config = {"configurable": {"thread_id": "sess-001", "checkpoint_ns": ""}}

    cp1 = {"id": "cp-1", "channel_values": {"step": 1, "messages": ["hi"]}, "ts": "2026-12-20T00:00:00Z"}
    saved_cfg = saver.put(config, cp1, {"source": "input", "step": 1})
    assert saved_cfg["configurable"]["checkpoint_id"] == "cp-1"

    saver.put_writes(saved_cfg, [("proposal", {"proposal_id": "p-1", "kind": "REVIEW"})], task_id="task-1")

    tup = saver.get_tuple(config)
    assert tup is not None
    assert tup.checkpoint["id"] == "cp-1"
    assert tup.metadata["step"] == 1
    assert len(tup.pending_writes) == 1
    assert tup.pending_writes[0][1] == "proposal"
    assert tup.pending_writes[0][2]["proposal_id"] == "p-1"


def test_concurrent_writes_across_threads():
    saver = ThinMySqlCheckpointer(backend=InMemoryCheckpointBackend())
    errors: list[Exception] = []

    def worker(idx: int) -> None:
        try:
            cfg = {"configurable": {"thread_id": f"sess-conc-{idx % 4}", "checkpoint_ns": ""}}
            cp = {"id": f"cp-{idx}", "channel_values": {"idx": idx}}
            saved = saver.put(cfg, cp, {"idx": idx})
            saver.put_writes(saved, [("ch", {"v": idx})], task_id=f"t-{idx}")
        except Exception as exc:  # pragma: no cover
            errors.append(exc)

    threads = [threading.Thread(target=worker, args=(i,)) for i in range(20)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    assert not errors
    for tid in range(4):
        tup = saver.get_tuple({"configurable": {"thread_id": f"sess-conc-{tid}", "checkpoint_ns": ""}})
        assert tup is not None


def test_cleanup_expired_checkpoints():
    backend = InMemoryCheckpointBackend()
    saver = ThinMySqlCheckpointer(backend=backend, ttl_seconds=60)
    now = datetime(2026, 12, 20, 8, 0, 0, tzinfo=timezone.utc)

    saver.put(
        {"configurable": {"thread_id": "sess-old", "checkpoint_ns": ""}},
        {"id": "cp-old", "channel_values": {}},
        {"step": 1},
        now=now - timedelta(seconds=120),
    )
    saver.put(
        {"configurable": {"thread_id": "sess-fresh", "checkpoint_ns": ""}},
        {"id": "cp-fresh", "channel_values": {}},
        {"step": 1},
        now=now,
    )

    deleted = saver.cleanup_expired(now=now)
    assert deleted == 1
    assert saver.get_tuple({"configurable": {"thread_id": "sess-old", "checkpoint_ns": ""}}) is None
    assert saver.get_tuple({"configurable": {"thread_id": "sess-fresh", "checkpoint_ns": ""}}) is not None
