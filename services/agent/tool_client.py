"""Python → Java 只读工具 HTTP 客户端。

规则（对应 19-agent-v1-contracts.md 第 3 节）：
- 单次调用超时 3 秒，携带短时效 agent_token（绝不打印日志、绝不落盘）。
- FORBIDDEN / NOT_FOUND：严禁重试、严禁换工具绕过。
- TIMEOUT / UPSTREAM_ERROR：最多重试一次。
"""
from __future__ import annotations

import hashlib
import json
import time
from dataclasses import dataclass
from typing import Any, Protocol


@dataclass(frozen=True)
class ToolCallResult:
    ok: bool
    data: dict[str, Any] | None = None
    truncated: bool = False
    next_cursor: str | None = None
    duration_ms: int = 0
    rows: int = 0
    error_code: str | None = None
    error_message: str | None = None

    def summary(self) -> str:
        if self.ok:
            suffix = "（已截断）" if self.truncated else ""
            return f"查询正常，返回 {self.rows} 条{suffix}"
        if self.error_code in ("FORBIDDEN", "NOT_FOUND"):
            return "查不到或无权限"
        return self.error_message or "工具查询失败"

    def frontend_status(self) -> str:
        if self.ok:
            return "TRUNCATED" if self.truncated else "OK"
        if self.error_code in ("FORBIDDEN", "NOT_FOUND"):
            return "FORBIDDEN"
        return "ERROR"


class ToolTransport(Protocol):
    def post(self, tool: str, payload: dict[str, Any], token: str) -> dict[str, Any]: ...


class HttpxToolTransport:
    def __init__(self, base_url: str, timeout_seconds: float = 3.0) -> None:
        self._base_url = base_url.rstrip("/")
        self._timeout = timeout_seconds

    def post(self, tool: str, payload: dict[str, Any], token: str) -> dict[str, Any]:
        import httpx

        url = f"{self._base_url}/internal/agent/tools/{tool}"
        headers = {
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
        }
        try:
            with httpx.Client(timeout=self._timeout) as client:
                resp = client.post(url, json=payload, headers=headers)
                if resp.status_code >= 500:
                    return {"ok": False, "error": {"code": "UPSTREAM_ERROR", "message": f"HTTP {resp.status_code}"}}
                return resp.json()
        except httpx.TimeoutException:
            return {"ok": False, "error": {"code": "TIMEOUT", "message": "工具调用超时"}}
        except Exception as exc:
            return {"ok": False, "error": {"code": "UPSTREAM_ERROR", "message": str(exc)}}


class JavaToolClient:
    def __init__(self, base_url: str, transport: ToolTransport | None = None) -> None:
        self._transport = transport or HttpxToolTransport(base_url=base_url, timeout_seconds=3.0)

    @staticmethod
    def args_digest(arguments: dict[str, Any]) -> str:
        raw = json.dumps(arguments or {}, sort_keys=True, ensure_ascii=False).encode("utf-8")
        return hashlib.sha256(raw).hexdigest()[:16]

    def call(
        self,
        tool: str,
        arguments: dict[str, Any],
        token: str,
        trace_id: str,
        call_id: str,
    ) -> ToolCallResult:
        payload = {"trace_id": trace_id, "call_id": call_id, "arguments": arguments or {}}
        attempts = 0
        while True:
            attempts += 1
            start = time.perf_counter()
            raw = self._transport.post(tool, payload, token)
            elapsed_ms = int((time.perf_counter() - start) * 1000)

            if raw.get("ok") is True:
                meta = raw.get("meta") or {}
                return ToolCallResult(
                    ok=True,
                    data=raw.get("data") or {},
                    truncated=bool(raw.get("truncated", False)),
                    next_cursor=raw.get("next_cursor"),
                    duration_ms=int(meta.get("duration_ms", elapsed_ms)),
                    rows=int(meta.get("rows", 0)),
                )

            err = raw.get("error") or {}
            code = str(err.get("code") or "UPSTREAM_ERROR")
            msg = str(err.get("message") or "工具调用失败")

            # FORBIDDEN / NOT_FOUND / RATE_LIMITED / INVALID_ARGUMENT 不重试
            if code in ("TIMEOUT", "UPSTREAM_ERROR") and attempts < 2:
                continue

            return ToolCallResult(
                ok=False,
                duration_ms=elapsed_ms,
                error_code=code,
                error_message="查不到或无权限" if code in ("FORBIDDEN", "NOT_FOUND") else msg,
            )
