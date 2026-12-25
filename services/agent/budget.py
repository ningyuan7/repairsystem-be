"""月度成本预算追踪与熔断器（默认上限 10.0 元/月，按自然月自动归零并落盘持久化）。"""
from __future__ import annotations

import json
import threading
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


class BudgetExceededError(RuntimeError):
    """本月累计模型花费已达到上限。"""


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
        self._storage_path = storage_path
        self._lock = threading.RLock()
        self._state: dict[str, dict[str, Any]] = self._load()

    @property
    def monthly_limit_cny(self) -> float:
        return self._limit

    @staticmethod
    def _month_key(now: datetime | None = None) -> str:
        ref = now or datetime.now(timezone.utc)
        return ref.strftime("%Y-%m")

    def _load(self) -> dict[str, dict[str, Any]]:
        if self._storage_path is None or not self._storage_path.exists():
            return {}
        try:
            raw = json.loads(self._storage_path.read_text(encoding="utf-8"))
            return raw if isinstance(raw, dict) else {}
        except Exception:
            return {}

    def _persist(self) -> None:
        if self._storage_path is None:
            return
        try:
            self._storage_path.parent.mkdir(parents=True, exist_ok=True)
            self._storage_path.write_text(
                json.dumps(self._state, ensure_ascii=False, indent=2),
                encoding="utf-8",
            )
        except Exception:
            pass

    def current_month_spent(self, now: datetime | None = None) -> float:
        with self._lock:
            bucket = self._state.get(self._month_key(now), {})
            return round(float(bucket.get("spent_cny", 0.0)), 6)

    def check_budget(self, now: datetime | None = None) -> None:
        with self._lock:
            spent = self.current_month_spent(now)
            if self._limit > 0 and spent >= self._limit:
                raise BudgetExceededError(
                    f"本月 AI 助手模型预算已用尽（已用 ¥{spent:.2f} / 上限 ¥{self._limit:.2f}），已触发成本熔断。"
                )

    def estimate_cost(self, input_tokens: int, output_tokens: int) -> float:
        in_cost = (max(0, int(input_tokens)) / 1_000_000.0) * self._input_price
        out_cost = (max(0, int(output_tokens)) / 1_000_000.0) * self._output_price
        return round(in_cost + out_cost, 6)

    def record_usage(self, input_tokens: int, output_tokens: int, now: datetime | None = None) -> float:
        with self._lock:
            key = self._month_key(now)
            cost = self.estimate_cost(input_tokens, output_tokens)
            bucket = self._state.setdefault(
                key,
                {"spent_cny": 0.0, "input_tokens": 0, "output_tokens": 0, "calls": 0},
            )
            bucket["spent_cny"] = round(float(bucket["spent_cny"]) + cost, 6)
            bucket["input_tokens"] = int(bucket["input_tokens"]) + max(0, int(input_tokens))
            bucket["output_tokens"] = int(bucket["output_tokens"]) + max(0, int(output_tokens))
            bucket["calls"] = int(bucket["calls"]) + 1
            self._persist()
            return cost

    def snapshot(self, now: datetime | None = None) -> dict[str, Any]:
        with self._lock:
            key = self._month_key(now)
            bucket = self._state.get(key, {})
            return {
                "month": key,
                "spent_cny": round(float(bucket.get("spent_cny", 0.0)), 4),
                "limit_cny": self._limit,
                "calls": int(bucket.get("calls", 0)),
            }
