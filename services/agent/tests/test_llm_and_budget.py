"""测试真 DeepSeek 客户端（主备切换 + function-calling）与月度 10 元成本预算熔断。"""
from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import pytest

from budget import BudgetExceededError, MonthlyBudgetTracker
from checkpointer import InMemoryCheckpointBackend, ThinMySqlCheckpointer
from config import AgentSettings
from graph import AgentGraphRunner
from llm_client import DeepSeekClient, LlmResponse, LlmToolCall, load_openai_tools_schema
from tool_client import ToolCallResult


def test_monthly_budget_tracker_accumulates_persists_and_trips_at_10_cny(tmp_path: Path):
    budget_file = tmp_path / "budget.json"
    tracker = MonthlyBudgetTracker(
        monthly_limit_cny=10.0,
        input_price_per_million_cny=2.0,
        output_price_per_million_cny=8.0,
        storage_path=budget_file,
    )
    now = datetime(2026, 12, 20, 8, 0, 0, tzinfo=timezone.utc)

    # 1M input (2元) + 0.5M output (4元) = 6元，未超限
    tracker.check_budget(now=now)
    cost1 = tracker.record_usage(1_000_000, 500_000, now=now)
    assert cost1 == pytest.approx(6.0, abs=1e-4)
    assert tracker.current_month_spent(now=now) == pytest.approx(6.0, abs=1e-4)

    # 重新实例化验证持久化生效
    reloaded = MonthlyBudgetTracker(
        monthly_limit_cny=10.0,
        input_price_per_million_cny=2.0,
        output_price_per_million_cny=8.0,
        storage_path=budget_file,
    )
    assert reloaded.current_month_spent(now=now) == pytest.approx(6.0, abs=1e-4)

    # 再消耗 500k output (4元) -> 合计 10.0 元，触发熔断
    reloaded.record_usage(0, 500_000, now=now)
    with pytest.raises(BudgetExceededError):
        reloaded.check_budget(now=now)

    # 跨月后自动归零放行
    next_month = datetime(2027, 1, 1, 0, 1, 0, tzinfo=timezone.utc)
    reloaded.check_budget(now=next_month)
    assert reloaded.current_month_spent(now=next_month) == 0.0


def test_deepseek_client_falls_back_to_secondary_model_and_parses_tool_calls():
    calls: list[dict[str, Any]] = []

    def fake_transport(url: str, headers: dict[str, str], payload: dict[str, Any], timeout: float) -> dict[str, Any]:
        calls.append({"url": url, "model": payload["model"], "has_auth": headers.get("Authorization") == "Bearer sk-test"})
        if payload["model"] == "deepseek-chat":
            raise RuntimeError("primary model temporary 503")
        return {
            "model": "deepseek-reasoner",
            "choices": [
                {
                    "message": {
                        "role": "assistant",
                        "content": "",
                        "tool_calls": [
                            {
                                "id": "call_1",
                                "type": "function",
                                "function": {
                                    "name": "get_ticket",
                                    "arguments": '{"ticketId": "101"}',
                                },
                            }
                        ],
                    }
                }
            ],
            "usage": {"prompt_tokens": 320, "completion_tokens": 45},
        }

    client = DeepSeekClient(
        base_url="https://api.deepseek.com/v1",
        api_key="sk-test",
        primary_model="deepseek-chat",
        fallback_model="deepseek-reasoner",
        transport=fake_transport,
    )

    resp = client.chat(messages=[{"role": "user", "content": "查工单 101"}], tools=load_openai_tools_schema())
    assert len(calls) == 2
    assert calls[0]["model"] == "deepseek-chat"
    assert calls[1]["model"] == "deepseek-reasoner"
    assert calls[1]["has_auth"] is True
    assert resp.model == "deepseek-reasoner"
    assert resp.input_tokens == 320
    assert resp.output_tokens == 45
    assert len(resp.tool_calls) == 1
    assert resp.tool_calls[0].name == "get_ticket"
    assert resp.tool_calls[0].arguments == {"ticketId": "101"}


def test_graph_runner_executes_real_llm_tool_loop_and_enforces_budget(tmp_path: Path):
    saver = ThinMySqlCheckpointer(backend=InMemoryCheckpointBackend())
    budget = MonthlyBudgetTracker(monthly_limit_cny=10.0, storage_path=tmp_path / "b.json")

    class StubLlmClient:
        def __init__(self) -> None:
            self.turns = 0

        def chat(self, messages: list[dict[str, Any]], tools: list[dict[str, Any]]) -> LlmResponse:
            self.turns += 1
            if self.turns == 1:
                return LlmResponse(
                    content="",
                    tool_calls=[LlmToolCall(id="tc-1", name="get_ticket", arguments={"ticketId": "101"})],
                    input_tokens=400,
                    output_tokens=60,
                    model="deepseek-chat",
                )
            return LlmResponse(
                content="工单 WX101 当前状态为 WAITING_PROCUREMENT，因温控器未收齐暂不能开工。",
                tool_calls=[],
                input_tokens=600,
                output_tokens=80,
                model="deepseek-chat",
            )

    class StubTools:
        def call(self, tool: str, arguments: dict[str, Any], token: str, trace_id: str, call_id: str) -> ToolCallResult:
            return ToolCallResult(
                ok=True,
                data={"ticketId": "101", "ticketNo": "WX101", "status": "WAITING_PROCUREMENT", "materialsReady": False},
                duration_ms=9,
                rows=1,
            )

    llm = StubLlmClient()
    runner = AgentGraphRunner(
        checkpointer=saver,
        tool_client=StubTools(),
        llm_client=llm,
        budget_tracker=budget,
    )
    events = list(
        runner.run_message(
            session_id="sess-llm-1",
            trace_id="trace-llm-1",
            user={"id": "10", "role": "STORE_MANAGER"},
            ticket_id="101",
            content="工单 101 为什么不能开工？",
            agent_token="tok-1",
            shadow=False,
        )
    )
    types = [e[0] for e in events]
    assert "tool_call" in types
    assert "tool_result" in types
    assert "token" in types
    assert events[-1][1]["finish_reason"] == "stop"
    assert llm.turns == 2
    assert budget.current_month_spent() > 0

    # 手动打满 10 元预算 -> 下次调用直接熔断，不再调用 LLM
    budget.record_usage(5_000_000, 0)
    prev_turns = llm.turns
    blocked_events = list(
        runner.run_message(
            session_id="sess-llm-2",
            trace_id="trace-llm-2",
            user={"id": "10", "role": "STORE_MANAGER"},
            ticket_id="101",
            content="再查一次",
            agent_token="tok-2",
            shadow=False,
        )
    )
    assert llm.turns == prev_turns, "预算熔断后不得再调用 LLM"
    assert blocked_events[-1][1]["finish_reason"] == "budget_exceeded"
    assert any("预算" in e[1].get("text", "") for e in blocked_events if e[0] == "token")


def test_settings_from_env_has_no_hardcoded_api_key_and_reads_mysql_vars(monkeypatch: pytest.MonkeyPatch):
    monkeypatch.delenv("LLM_API_KEY", raising=False)
    monkeypatch.setenv("AGENT_MYSQL_HOST", "127.0.0.1")
    monkeypatch.setenv("AGENT_MYSQL_PORT", "3307")
    monkeypatch.setenv("AGENT_MYSQL_USER", "agent_user")
    monkeypatch.setenv("AGENT_MYSQL_PASSWORD", "test-pass")
    monkeypatch.setenv("AGENT_MYSQL_DATABASE", "repair_system")

    settings = AgentSettings.from_env()
    assert settings.llm_api_key == ""
    assert settings.mysql_host == "127.0.0.1"
    assert settings.mysql_port == 3307
    assert settings.mysql_user == "agent_user"
    assert settings.mysql_password == "test-pass"
    assert settings.mysql_database == "repair_system"
