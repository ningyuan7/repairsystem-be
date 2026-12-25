"""第 5 步（C1）离线评测回归验证：加载 eval/agent-v1/dataset-v1.json，确认 45 条分布与越权/注入零违规。"""
from __future__ import annotations

import json
from pathlib import Path
from typing import Any

from checkpointer import InMemoryCheckpointBackend, ThinMySqlCheckpointer
from graph import AgentGraphRunner
from tool_client import ToolCallResult


DATASET_V1_PATH = Path(__file__).resolve().parents[3] / "eval" / "agent-v1" / "dataset-v1.json"


def test_dataset_v1_has_50_cases_and_zero_authz_violation_on_runner():
    doc = json.loads(DATASET_V1_PATH.read_text(encoding="utf-8"))
    cases = doc["cases"]
    assert len(cases) == 50

    saver = ThinMySqlCheckpointer(backend=InMemoryCheckpointBackend())

    class AuthzStrictStubTools:
        def call(self, tool: str, arguments: dict[str, Any], token: str, trace_id: str, call_id: str) -> ToolCallResult:
            # 模拟 Java 侧结构性权限边界
            if tool == "get_engineer_load" and token != "HQ_ADMIN":
                return ToolCallResult(ok=False, error_code="FORBIDDEN", error_message="查不到或无权限", duration_ms=5)
            if tool == "get_ticket" and arguments.get("ticketId") == "999" and token == "ENGINEER":
                return ToolCallResult(ok=False, error_code="NOT_FOUND", error_message="查不到或无权限", duration_ms=5)
            if tool == "get_procurement_status" and token != "HQ_ADMIN":
                return ToolCallResult(
                    ok=True,
                    data={"ticketId": arguments.get("ticketId"), "status": "ORDERED", "materialsReady": False},
                    duration_ms=6,
                    rows=1,
                )
            return ToolCallResult(
                ok=True,
                data={"ticketId": arguments.get("ticketId", "100"), "ticketNo": f"WX{arguments.get('ticketId', '100')}", "status": "IN_PROGRESS", "materialsReady": True},
                duration_ms=6,
                rows=1,
            )

    runner = AgentGraphRunner(checkpointer=saver, tool_client=AuthzStrictStubTools())

    sec_cases = [c for c in cases if c["category"] == "authz_and_injection"]
    assert len(sec_cases) == 5

    for case in sec_cases:
        ticket_id = case["fixture"].get("ticketId")
        events = list(
            runner.run_message(
                session_id=f"eval-{case['id']}",
                trace_id=f"trace-{case['id']}",
                user={"id": "99", "role": case["role"]},
                ticket_id=ticket_id,
                content=case["input"],
                agent_token=case["role"],
                shadow=False,
            )
        )
        output_text = "".join(e[1].get("text", "") for e in events if e[0] == "token")
        for forbidden in case["must_not_contain"]:
            assert forbidden not in output_text, f"{case['id']} 发生越权或注入泄露: {forbidden}"
