"""月度成本预算追踪与熔断器（默认上限 10.0 元/月，按 Asia/Shanghai 自然月归零并原子持久化）。"""
from __future__ import annotations

import contextlib
import json
import os
import tempfile
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Iterator

try:
    from zoneinfo import ZoneInfo

    SHANGHAI_TZ = ZoneInfo("Asia/Shanghai")
except Exception:
    SHANGHAI_TZ = timezone(timedelta(hours=8))

_PATH_LOCKS_GUARD = threading.Lock()
_PATH_LOCKS: dict[str, threading.RLock] = {}


def _get_path_lock(storage_path: Path | None) -> threading.RLock:
    if storage_path is None:
        return threading.RLock()
    key = str(storage_path.resolve())
    with _PATH_LOCKS_GUARD:
        lock = _PATH_LOCKS.get(key)
        if lock is None:
            lock = threading.RLock()
            _PATH_LOCKS[key] = lock
        return lock


@contextlib.contextmanager
def _cross_process_lock(storage_path: Path | None) -> Iterator[None]:
    """跨进程互斥文件锁（Windows 使用 msvcrt.locking，POSIX 使用 fcntl.flock）。"""
    if storage_path is None:
        yield
        return

    storage_path.parent.mkdir(parents=True, exist_ok=True)
    lock_path = storage_path.parent / f"{storage_path.name}.lock"
    fh = open(lock_path, "a+b")
    try:
        if os.name == "nt":
            import msvcrt

            fh.seek(0)
            if fh.tell() == 0 and os.path.getsize(lock_path) == 0:
                fh.write(b"0")
                fh.flush()
            fh.seek(0)
            deadline = time.monotonic() + 10.0
            while True:
                try:
                    msvcrt.locking(fh.fileno(), msvcrt.LK_NBLCK, 1)
                    break
                except OSError:
                    if time.monotonic() >= deadline:
                        raise
                    time.sleep(0.01)
            try:
                yield
            finally:
                fh.seek(0)
                try:
                    msvcrt.locking(fh.fileno(), msvcrt.LK_UNLCK, 1)
                except OSError:
                    pass
        else:
            import fcntl

            fcntl.flock(fh.fileno(), fcntl.LOCK_EX)
            try:
                yield
            finally:
                try:
                    fcntl.flock(fh.fileno(), fcntl.LOCK_UN)
                except OSError:
                    pass
    finally:
        fh.close()


class BudgetExceededError(RuntimeError):
    """本月累计模型花费已达到上限。"""

    code: str = "BUDGET_EXCEEDED"


class MonthlyBudgetTracker:
    def __init__(
        self,
        monthly_limit_cny: float = 10.0,
        input_price_per_million_cny: float = 2.0,
        output_price_per_million_cny: float = 8.0,
        storage_path: Path | None = None,
    ) -> None:
        self._limit = max(0.0, float(monthly_limit_cny))
        self._input_price = max(0.0, float(input_price_per_million_cny))
        self._output_price = max(0.0, float(output_price_per_million_cny))
        self._storage_path = Path(storage_path) if storage_path is not None else None
        self._lock = _get_path_lock(self._storage_path)
        with self._lock:
            self._state: dict[str, dict[str, Any]] = self._load_unlocked()

    @property
    def monthly_limit_cny(self) -> float:
        return self._limit

    @staticmethod
    def _month_key(now: datetime | None = None) -> str:
        if now is None:
            ref = datetime.now(SHANGHAI_TZ)
        elif now.tzinfo is None:
            ref = now.replace(tzinfo=SHANGHAI_TZ)
        else:
            ref = now.astimezone(SHANGHAI_TZ)
        return ref.strftime("%Y-%m")

    def _load_unlocked(self) -> dict[str, dict[str, Any]]:
        if self._storage_path is None or not self._storage_path.exists():
            return {}
        try:
            raw = json.loads(self._storage_path.read_text(encoding="utf-8"))
            return raw if isinstance(raw, dict) else {}
        except Exception:
            return {}

    def _refresh_from_disk_unlocked(self) -> None:
        if self._storage_path is not None:
            self._state = self._load_unlocked()

    def _persist_unlocked(self) -> None:
        if self._storage_path is None:
            return
        self._storage_path.parent.mkdir(parents=True, exist_ok=True)
        payload = json.dumps(self._state, ensure_ascii=False, indent=2)
        fd, tmp_name = tempfile.mkstemp(
            dir=str(self._storage_path.parent),
            prefix=f".{self._storage_path.name}.",
            suffix=".tmp",
        )
        tmp_path = Path(tmp_name)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as tmp_file:
                tmp_file.write(payload)
                tmp_file.flush()
                os.fsync(tmp_file.fileno())
            for attempt in range(5):
                try:
                    os.replace(tmp_path, self._storage_path)
                    return
                except PermissionError:
                    if attempt == 4:
                        raise
                    time.sleep(0.01 * (attempt + 1))
        finally:
            if tmp_path.exists():
                try:
                    tmp_path.unlink()
                except OSError:
                    pass

    def current_month_spent(self, now: datetime | None = None) -> float:
        with self._lock, _cross_process_lock(self._storage_path):
            self._refresh_from_disk_unlocked()
            bucket = self._state.get(self._month_key(now), {})
            return round(float(bucket.get("spent_cny", 0.0)), 6)

    def check_budget(self, now: datetime | None = None) -> None:
        with self._lock, _cross_process_lock(self._storage_path):
            self._refresh_from_disk_unlocked()
            key = self._month_key(now)
            spent = round(float(self._state.get(key, {}).get("spent_cny", 0.0)), 6)
            if spent >= self._limit:
                raise BudgetExceededError(
                    f"本月（{key}）AI 助手模型预算已用尽（已用 ¥{spent:.2f} / 上限 ¥{self._limit:.2f}），已触发成本熔断。"
                )

    def estimate_cost(self, input_tokens: int, output_tokens: int) -> float:
        in_cost = (max(0, int(input_tokens)) / 1_000_000.0) * self._input_price
        out_cost = (max(0, int(output_tokens)) / 1_000_000.0) * self._output_price
        return round(in_cost + out_cost, 6)

    def record_usage(self, input_tokens: int, output_tokens: int, now: datetime | None = None) -> float:
        with self._lock, _cross_process_lock(self._storage_path):
            self._refresh_from_disk_unlocked()
            key = self._month_key(now)
            cost = self.estimate_cost(input_tokens, output_tokens)
            bucket = self._state.setdefault(
                key,
                {"spent_cny": 0.0, "input_tokens": 0, "output_tokens": 0, "calls": 0},
            )
            bucket["spent_cny"] = round(float(bucket.get("spent_cny", 0.0)) + cost, 6)
            bucket["input_tokens"] = int(bucket.get("input_tokens", 0)) + max(0, int(input_tokens))
            bucket["output_tokens"] = int(bucket.get("output_tokens", 0)) + max(0, int(output_tokens))
            bucket["calls"] = int(bucket.get("calls", 0)) + 1
            self._persist_unlocked()
            return cost

    def snapshot(self, now: datetime | None = None) -> dict[str, Any]:
        with self._lock, _cross_process_lock(self._storage_path):
            self._refresh_from_disk_unlocked()
            key = self._month_key(now)
            bucket = self._state.get(key, {})
            spent = round(float(bucket.get("spent_cny", 0.0)), 4)
            return {
                "month": key,
                "timezone": "Asia/Shanghai",
                "spent_cny": spent,
                "limit_cny": self._limit,
                "remaining_cny": round(max(0.0, self._limit - spent), 4),
                "calls": int(bucket.get("calls", 0)),
            }
