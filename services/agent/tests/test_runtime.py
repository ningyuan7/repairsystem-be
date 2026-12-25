"""Agent 运行时测试：工具错误处理、置信度规则、证据校验、中断恢复与步数护栏。"""
from __future__ import annotations

from typing import Any

from checkpointer import InMemoryCheckpointBackend, ThinMySqlCheckpointer
from graph import (
    AgentGraphRunner,
    compute_confidence,
    validate_proposal_evidence,
)
from tool_client import JavaToolClient, ToolCallResult


class FakeTransport:
    def __init__(self, responses: list[dict[str, Any]]):
        self._responses = list(responses)
        self.calls: list[dict[str, Any]] = []

    def post(self, tool: str, payload: dict[str, Any], token: str) -> dict[str, Any]:
        self.calls.append({"tool": tool, "payload": payload, "has_token": bool(token)})
        if self._responses:
            return self._responses.pop(0)
        return {"ok": False, "error": {"code": "UPSTREAM_ERROR", "message": "empty"}}


def test_forbidden_and_not_found_never_retry():
    transport = FakeTransport([
        {"ok": False, "error": {"code": "FORBIDDEN", "message": "查不到或无权限"}},
    ])
    client = JavaToolClient(base_url="http://localhost:8080", transport=transport)
    res = client.call("get_engineer_load", {}, token="secret-tok", trace_id="t1", call_id="c1")
    assert not res.ok
    assert res.error_code == "FORBIDDEN"
    assert len(transport.calls) == 1, "FORBIDDEN 严禁重试"


def test_timeout_retries_once_then_stops():
    transport = FakeTransport([
        {"ok": False, "error": {"code": "TIMEOUT", "message": "timeout"}},
        {"ok": True, "data": {"ticketId": "100"}, "truncated": False, "next_cursor": None, "meta": {"duration_ms": 12, "rows": 1}},
    ])
    client = JavaToolClient(base_url="http://localhost:8080", transport=transport)
    res = client.call("get_ticket", {"ticketId": "100"}, token="secret-tok", trace_id="t2", call_id="c2")
    assert res.ok
    assert len(transport.calls) == 2


def test_confidence_rule_follows_sample_size():
    assert compute_confidence(0) == "LOW"
    assert compute_confidence(2) == "LOW"
    assert compute_confidence(3) == "MEDIUM"
    assert compute_confidence(9) == "MEDIUM"
    assert compute_confidence(10) == "HIGH"


def test_proposal_without_evidence_is_rejected():
    bad = {
        "proposal_id": "p-bad",
        "kind": "REVIEW",
        "ticket_id": "100",
        "summary": "建议更换",
        "recommendation": {"plan": "PART_REPAIR"},
        "rationale": [{"claim": "无证据理由", "evidence": []}],
        "confidence": "LOW",
        "expires_at": "2026-12-20T10:00:00Z",
    }
    assert not validate_proposal_evidence(bad)

    good = {
        **bad,
        "rationale": [{"claim": "近12个月同型号故障4次", "evidence": [{"tool": "get_asset_history", "ref": "T-100"}]}],
    }
    assert validate_proposal_evidence(good)


def test_graph_interrupt_and_resume_persists_state():
    saver = ThinMySqlCheckpointer(backend=InMemoryCheckpointBackend())

    class StubToolClient:
        def call(self, tool: str, arguments: dict[str, Any], token: str, trace_id: str, call_id: str) -> ToolCallResult:
            if tool == "get_ticket":
                return ToolCallResult(
                    ok=True,
                    data={"ticketId": "100", "ticketNo": "T-100", "status": "SUBMITTED", "description": "冷柜门封条老化漏冷"},
                    truncated=False,
                    duration_ms=10,
                    rows=1,
                )
            if tool == "get_asset_history":
                return ToolCallResult(
                    ok=True,
                    data={"sampleSize": 4, "history": [{"ticketNo": "T-080"}, {"ticketNo": "T-081"}, {"ticketNo": "T-082"}, {"ticketNo": "T-083"}]},
                    truncated=False,
                    duration_ms=15,
                    rows=4,
                )
            return ToolCallResult(ok=True, data={}, truncated=False, duration_ms=5, rows=0)

    runner = AgentGraphRunner(checkpointer=saver, tool_client=StubToolClient(), max_steps=8, timeout_seconds=60)
    events = list(
        runner.run_message(
            session_id="sess-hitl-1",
            trace_id="trace-1",
            user={"id": "1", "role": "HQ_ADMIN"},
            ticket_id="100",
            content="请给当前工单生成审核建议",
            agent_token="tok-mem",
            shadow=False,
        )
    )
    event_types = [e[0] for e in events]
    assert "proposal" in event_types
    assert "awaiting_decision" in event_types
    assert events[-1][0] == "done"
    assert events[-1][1]["finish_reason"] == "awaiting_decision"

    # 验证图状态已落盘可恢复
    tup = saver.get_tuple({"configurable": {"thread_id": "sess-hitl-1", "checkpoint_ns": ""}})
    assert tup is not None

    # 人工确认后恢复
    proposal_id = next(e[1]["proposal_id"] for e in events if e[0] == "proposal")
    resume_events = list(
        runner.resume(
            session_id="sess-hitl-1",
            trace_id="trace-2",
            proposal_id=proposal_id,
            decision="ACCEPT",
            reason=None,
        )
    )
    assert any(e[0] == "token" for e in resume_events)
    assert resume_events[-1] == ("done", {"seq": resume_events[-1][1]["seq"], "finish_reason": "stop"})


def test_after_sales_proposal_uses_warranty_tool_and_evidence():
    saver = ThinMySqlCheckpointer(backend=InMemoryCheckpointBackend())

    class StubAfterSalesTools:
        def call(self, tool: str, arguments: dict[str, Any], token: str, trace_id: str, call_id: str) -> ToolCallResult:
            if tool == "get_ticket":
                return ToolCallResult(ok=True, data={"ticketId": "105", "ticketNo": "WX105", "status": "COMPLETED"}, duration_ms=5, rows=1)
            if tool == "get_warranty":
                return ToolCallResult(
                    ok=True,
                    data={"ticketId": "105", "partsDays": 180, "laborDays": 90, "inWarranty": True},
                    duration_ms=6,
                    rows=1,
                )
            if tool == "get_after_sales":
                return ToolCallResult(ok=True, data={"orders": []}, duration_ms=5, rows=0)
            return ToolCallResult(ok=True, data={}, duration_ms=5, rows=0)

    runner = AgentGraphRunner(checkpointer=saver, tool_client=StubAfterSalesTools())
    events = list(
        runner.run_message(
            session_id="sess-afs-1",
            trace_id="trace-afs",
            user={"id": "1", "role": "HQ_ADMIN"},
            ticket_id="105",
            content="请核查保修状态并给出售后建议",
            agent_token="tok-afs",
            shadow=False,
        )
    )
    proposals = [e[1] for e in events if e[0] == "proposal"]
    assert len(proposals) == 1
    assert proposals[0]["kind"] == "AFTER_SALES"
    assert proposals[0]["recommendation"]["inWarranty"] is True
    assert validate_proposal_evidence(proposals[0])


def test_shadow_mode_emits_proposal_without_awaiting_decision_interrupt():
    saver = ThinMySqlCheckpointer(backend=InMemoryCheckpointBackend())

    class StubTools:
        def call(self, tool: str, arguments: dict[str, Any], token: str, trace_id: str, call_id: str) -> ToolCallResult:
            if tool == "get_ticket":
                return ToolCallResult(ok=True, data={"ticketId": "100", "ticketNo": "WX100", "status": "SUBMITTED", "description": "门封条老化"}, duration_ms=5, rows=1)
            return ToolCallResult(ok=True, data={"sampleSize": 5, "history": []}, duration_ms=5, rows=5)

    runner = AgentGraphRunner(checkpointer=saver, tool_client=StubTools())
    events = list(
        runner.run_message(
            session_id="sess-shadow-py",
            trace_id="trace-shadow-py",
            user={"id": "1", "role": "HQ_ADMIN"},
            ticket_id="100",
            content="请给当前工单生成审核建议",
            agent_token="tok-shadow",
            shadow=True,
        )
    )
    event_types = [e[0] for e in events]
    assert "proposal" in event_types
    assert "awaiting_decision" not in event_types
    assert events[-1][0] == "done"
    assert events[-1][1]["finish_reason"] == "stop"


