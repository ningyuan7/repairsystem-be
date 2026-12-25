"""DeepSeek OpenAI 兼容 HTTP 客户端（httpx 真调用、2 次指数退避重试、主备切换、usage 保守兜底与凭据脱敏）。"""
from __future__ import annotations

import json
import math
import re
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable

import httpx


@dataclass(frozen=True)
class LlmToolCall:
    id: str
    name: str
    arguments: dict[str, Any]


@dataclass(frozen=True)
class LlmResponse:
    content: str
    tool_calls: list[LlmToolCall]
    input_tokens: int
    output_tokens: int
    model: str
    cached_input_tokens: int = 0
    usage_estimated: bool = False


TransportFn = Callable[[str, dict[str, str], dict[str, Any], float], dict[str, Any]]

_SECRET_PATTERN = re.compile(r"(Bearer\s+\S+|sk-[A-Za-z0-9_\-]{6,})", re.IGNORECASE)


def load_openai_tools_schema(schema_path: Path | None = None) -> list[dict[str, Any]]:
    """从 contracts/agent/tools.schema.json 加载全部只读工具并转换为 OpenAI tools 格式。"""
    target = schema_path or (Path(__file__).resolve().parents[2] / "contracts" / "agent" / "tools.schema.json")
    if not target.exists():
        return []
    doc = json.loads(target.read_text(encoding="utf-8"))
    tools: list[dict[str, Any]] = []
    for item in doc.get("tools", []):
        tools.append(
            {
                "type": "function",
                "function": {
                    "name": item["name"],
                    "description": item.get("description", ""),
                    "parameters": item.get("input_schema", {"type": "object", "properties": {}}),
                },
            }
        )
    return tools


def _make_httpx_transport_fn(httpx_transport: httpx.BaseTransport | None = None) -> TransportFn:
    def _post(url: str, headers: dict[str, str], payload: dict[str, Any], timeout: float) -> dict[str, Any]:
        with httpx.Client(timeout=timeout, transport=httpx_transport) as client:
            resp = client.post(url, headers=headers, json=payload)
            resp.raise_for_status()
            return resp.json()

    return _post


def _estimate_tokens_conservatively(obj: Any) -> int:
    """响应缺失 usage 时的保守 Token 估算（宁高勿低，按约 2 字符/Token 兜底）。"""
    try:
        serialized = obj if isinstance(obj, str) else json.dumps(obj, ensure_ascii=False, default=str)
    except Exception:
        serialized = str(obj)
    return max(1, math.ceil(len(serialized) / 2.0))


def _extract_status_code(exc: Exception) -> int | None:
    if isinstance(exc, httpx.HTTPStatusError) and exc.response is not None:
        return exc.response.status_code
    status = getattr(exc, "status_code", None)
    if isinstance(status, int):
        return status
    resp = getattr(exc, "response", None)
    resp_status = getattr(resp, "status_code", None)
    return resp_status if isinstance(resp_status, int) else None


def _is_non_retryable_client_error(exc: Exception) -> bool:
    status = _extract_status_code(exc)
    return status is not None and 400 <= status < 500 and status != 429


def _is_retryable_error(exc: Exception) -> bool:
    if _is_non_retryable_client_error(exc):
        return False
    status = _extract_status_code(exc)
    if status is not None:
        return status >= 500 or status == 429
    return isinstance(exc, (httpx.TimeoutException, httpx.TransportError, TimeoutError, ConnectionError, RuntimeError))


class DeepSeekClient:
    """调用 DeepSeek / OpenAI 兼容 `/chat/completions`：
    - 主模型遇到超时或 5xx/429 时最多进行 `max_retries`（默认 2）次指数退避重试；
    - 主模型耗尽重试后自动切换 `fallback_model`；
    - 400/401/403 等不可重试客户端错误立即中止，且绝不在异常或日志中泄露 `LLM_API_KEY`。
    """

    def __init__(
        self,
        base_url: str,
        api_key: str,
        primary_model: str = "deepseek-chat",
        fallback_model: str = "deepseek-reasoner",
        max_output_tokens: int = 4000,
        timeout_seconds: float = 45.0,
        max_retries: int = 2,
        retry_base_delay_seconds: float = 0.5,
        sleep_fn: Callable[[float], None] | None = None,
        transport: TransportFn | httpx.BaseTransport | None = None,
        httpx_transport: httpx.BaseTransport | None = None,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._api_key = api_key
        self._primary_model = primary_model
        self._fallback_model = fallback_model
        self._max_output_tokens = max_output_tokens
        self._timeout = float(timeout_seconds)
        self._max_retries = max(0, int(max_retries))
        self._retry_base_delay = max(0.0, float(retry_base_delay_seconds))
        self._sleep = sleep_fn or time.sleep

        if httpx_transport is not None:
            self._transport: TransportFn = _make_httpx_transport_fn(httpx_transport)
        elif isinstance(transport, httpx.BaseTransport):
            self._transport = _make_httpx_transport_fn(transport)
        elif callable(transport):
            self._transport = transport
        else:
            self._transport = _make_httpx_transport_fn(None)

    def sanitize_message(self, message: str) -> str:
        sanitized = message
        if self._api_key:
            sanitized = sanitized.replace(self._api_key, "[REDACTED]")
        sanitized = _SECRET_PATTERN.sub("[REDACTED]", sanitized)
        return sanitized

    def _format_safe_error(self, exc: Exception) -> str:
        status = _extract_status_code(exc)
        if status is not None:
            return f"HTTP {status}"
        if isinstance(exc, (httpx.TimeoutException, TimeoutError)):
            return "请求超时"
        return self.sanitize_message(f"{type(exc).__name__}: {exc}")

    def chat(self, messages: list[dict[str, Any]], tools: list[dict[str, Any]] | None = None) -> LlmResponse:
        models = [self._primary_model]
        if self._fallback_model and self._fallback_model != self._primary_model:
            models.append(self._fallback_model)

        last_err_summary = "未知错误"
        for model in models:
            for attempt in range(self._max_retries + 1):
                try:
                    raw = self._invoke_model(model, messages, tools)
                    return self._parse_response(raw, model, messages, tools)
                except Exception as exc:
                    last_err_summary = self._format_safe_error(exc)
                    if _is_non_retryable_client_error(exc):
                        raise RuntimeError(f"DeepSeek 请求被拒绝（{last_err_summary}），请检查模型配置或凭据") from None
                    if attempt < self._max_retries and _is_retryable_error(exc):
                        delay = self._retry_base_delay * (2**attempt)
                        self._sleep(delay)
                        continue
                    break

        raise RuntimeError(f"DeepSeek 主备模型均调用失败（{last_err_summary}）")

    def _invoke_model(
        self,
        model: str,
        messages: list[dict[str, Any]],
        tools: list[dict[str, Any]] | None,
    ) -> dict[str, Any]:
        url = f"{self._base_url}/chat/completions"
        headers = {
            "Authorization": f"Bearer {self._api_key}",
            "Content-Type": "application/json",
        }
        payload: dict[str, Any] = {
            "model": model,
            "messages": messages,
            "max_tokens": self._max_output_tokens,
            "temperature": 0.1,
        }
        if tools:
            payload["tools"] = tools
            payload["tool_choice"] = "auto"
        return self._transport(url, headers, payload, self._timeout)

    @staticmethod
    def _parse_response(
        raw: dict[str, Any],
        requested_model: str,
        messages: list[dict[str, Any]],
        tools: list[dict[str, Any]] | None,
    ) -> LlmResponse:
        choices = raw.get("choices") or []
        message = choices[0].get("message", {}) if choices else {}
        content = str(message.get("content") or "")

        parsed_calls: list[LlmToolCall] = []
        for idx, tc in enumerate(message.get("tool_calls") or []):
            fn = tc.get("function") or {}
            name = str(fn.get("name") or "").strip()
            raw_args = fn.get("arguments")
            if isinstance(raw_args, dict):
                args = raw_args
            elif isinstance(raw_args, str) and raw_args.strip():
                try:
                    loaded = json.loads(raw_args)
                    args = loaded if isinstance(loaded, dict) else {}
                except json.JSONDecodeError:
                    args = {}
            else:
                args = {}
            if name:
                parsed_calls.append(
                    LlmToolCall(
                        id=str(tc.get("id") or f"call_{idx}"),
                        name=name,
                        arguments=args,
                    )
                )

        usage = raw.get("usage") if isinstance(raw.get("usage"), dict) else None
        usage_estimated = False
        prompt_tokens = int(usage.get("prompt_tokens") or 0) if usage else 0
        completion_tokens = int(usage.get("completion_tokens") or 0) if usage else 0

        cached_tokens = 0
        if usage:
            cached_tokens = int(usage.get("prompt_cache_hit_tokens") or 0)
            if not cached_tokens and isinstance(usage.get("prompt_tokens_details"), dict):
                cached_tokens = int(usage["prompt_tokens_details"].get("cached_tokens") or 0)

        # 缺失 usage 或为 0 时按保守估算兜底，避免漏记费用导致超支
        if usage is None or prompt_tokens <= 0:
            prompt_tokens = _estimate_tokens_conservatively({"messages": messages, "tools": tools or []})
            usage_estimated = True
        if usage is None or (completion_tokens <= 0 and (content or parsed_calls)):
            completion_tokens = _estimate_tokens_conservatively(
                {"content": content, "tool_calls": [tc.__dict__ for tc in parsed_calls]}
            )
            usage_estimated = True

        return LlmResponse(
            content=content,
            tool_calls=parsed_calls,
            input_tokens=prompt_tokens,
            output_tokens=completion_tokens,
            model=str(raw.get("model") or requested_model),
            cached_input_tokens=cached_tokens,
            usage_estimated=usage_estimated,
        )
