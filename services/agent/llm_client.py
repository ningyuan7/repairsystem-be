"""DeepSeek OpenAI 兼容 HTTP 客户端（支持 function-calling 工具调用与主备模型自动切换）。"""
from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable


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


TransportFn = Callable[[str, dict[str, str], dict[str, Any], float], dict[str, Any]]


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


def _default_httpx_transport(url: str, headers: dict[str, str], payload: dict[str, Any], timeout: float) -> dict[str, Any]:
    import httpx

    with httpx.Client(timeout=timeout) as client:
        resp = client.post(url, headers=headers, json=payload)
        resp.raise_for_status()
        return resp.json()


class DeepSeekClient:
    """调用 DeepSeek / OpenAI 兼容 `/chat/completions`，主模型失败时自动切换备用模型。"""

    def __init__(
        self,
        base_url: str,
        api_key: str,
        primary_model: str = "deepseek-chat",
        fallback_model: str = "deepseek-reasoner",
        max_output_tokens: int = 4000,
        timeout_seconds: float = 45.0,
        transport: TransportFn | None = None,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._api_key = api_key
        self._primary_model = primary_model
        self._fallback_model = fallback_model
        self._max_output_tokens = max_output_tokens
        self._timeout = timeout_seconds
        self._transport = transport or _default_httpx_transport

    def chat(self, messages: list[dict[str, Any]], tools: list[dict[str, Any]] | None = None) -> LlmResponse:
        models = [self._primary_model]
        if self._fallback_model and self._fallback_model != self._primary_model:
            models.append(self._fallback_model)

        last_err: Exception | None = None
        for model in models:
            try:
                raw = self._invoke_model(model, messages, tools)
                return self._parse_response(raw, model)
            except Exception as exc:
                last_err = exc
        raise RuntimeError(f"DeepSeek 主备模型均调用失败: {last_err}")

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
    def _parse_response(raw: dict[str, Any], requested_model: str) -> LlmResponse:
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

        usage = raw.get("usage") or {}
        return LlmResponse(
            content=content,
            tool_calls=parsed_calls,
            input_tokens=int(usage.get("prompt_tokens") or 0),
            output_tokens=int(usage.get("completion_tokens") or 0),
            model=str(raw.get("model") or requested_model),
        )
