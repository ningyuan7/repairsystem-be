"""报修 Agent 单图运行时（支持只读问答、带证据建议生成、人工确认 interrupt/resume、步数与超时护栏）。"""
from __future__ import annotations

import json
import threading
import time
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Iterator

from budget import BudgetExceededError, MonthlyBudgetTracker
from checkpointer import ThinMySqlCheckpointer
from llm_client import LlmResponse, load_openai_tools_schema
from tool_client import JavaToolClient, ToolCallResult


def compute_confidence(sample_size: int) -> str:
    """按 19-agent-v1-contracts.md 第 5 节：置信度由样本量规则确定，不由模型自评。"""
    if sample_size < 3:
        return "LOW"
    if sample_size <= 9:
        return "MEDIUM"
    return "HIGH"


def validate_proposal_evidence(proposal: dict[str, Any]) -> bool:
    """每条建议理由必须带至少一条有效证据引用。"""
    rationale = proposal.get("rationale")
    if not isinstance(rationale, list) or not rationale:
        return False
    for item in rationale:
        if not isinstance(item, dict) or not str(item.get("claim", "")).strip():
            return False
        evidence = item.get("evidence")
        if not isinstance(evidence, list) or not evidence:
            return False
        for ev in evidence:
            if not isinstance(ev, dict) or not str(ev.get("tool", "")).strip() or not str(ev.get("ref", "")).strip():
                return False
    return True


class AgentGraphRunner:
    """单图执行器：支持只读工具编排、中断落盘、恢复收尾与节点边界取消。"""

    def __init__(
        self,
        checkpointer: ThinMySqlCheckpointer,
        tool_client: Any,
        max_steps: int = 8,
        timeout_seconds: int = 60,
        llm_client: Any | None = None,
        budget_tracker: MonthlyBudgetTracker | None = None,
        prompt_path: Path | None = None,
        max_input_tokens: int = 30000,
    ) -> None:
        self._saver = checkpointer
        self._tools = tool_client
        self._llm = llm_client
        self._budget = budget_tracker
        self._max_steps = max_steps
        self._timeout_seconds = timeout_seconds
        self._max_input_tokens = max_input_tokens
        self._system_prompt = self._load_system_prompt(prompt_path)
        self._openai_tools = load_openai_tools_schema()
        self._cancelled: set[str] = set()
        self._lock = threading.Lock()

    @staticmethod
    def _load_system_prompt(prompt_path: Path | None) -> str:
        target = prompt_path or (Path(__file__).resolve().parent / "prompts" / "system-v1.md")
        if target.exists():
            return target.read_text(encoding="utf-8")
        return "你是门店设施报修系统的只读 AI 运维助手，事实只能来自工具返回，不得越权或编造数据。"

    def cancel(self, session_id: str) -> None:
        with self._lock:
            self._cancelled.add(session_id)

    def _is_cancelled(self, session_id: str) -> bool:
        with self._lock:
            return session_id in self._cancelled

    def _clear_cancel(self, session_id: str) -> None:
        with self._lock:
            self._cancelled.discard(session_id)

    def run_message(
        self,
        session_id: str,
        trace_id: str,
        user: dict[str, str],
        ticket_id: str | None,
        content: str,
        agent_token: str,
        shadow: bool = False,
    ) -> Iterator[tuple[str, dict[str, Any]]]:
        self._clear_cancel(session_id)
        started = time.monotonic()
        seq = 0
        steps = 0
        role = user.get("role", "STORE_MANAGER")

        def next_seq() -> int:
            nonlocal seq
            seq += 1
            return seq

        def check_guardrails() -> str | None:
            if self._is_cancelled(session_id):
                return "cancelled"
            if time.monotonic() - started > self._timeout_seconds:
                return "timeout"
            if steps >= self._max_steps:
                return "budget_exceeded"
            return None

        tool_outputs: dict[str, ToolCallResult] = {}
        llm_final_text: str | None = None

        if self._llm is not None:
            # 仅在调用真模型前校验月度成本预算熔断（默认 10 元/月，Asia/Shanghai 自然月）
            if self._budget is not None:
                try:
                    self._budget.check_budget()
                except BudgetExceededError as exc:
                    yield ("error", {"code": getattr(exc, "code", "BUDGET_EXCEEDED"), "message": str(exc)})
                    yield ("token", {"seq": next_seq(), "text": str(exc)})
                    yield ("done", {"seq": next_seq(), "finish_reason": "budget_exceeded"})
                    return

            # 真实 DeepSeek / OpenAI 兼容 function-calling 循环
            messages: list[dict[str, Any]] = [
                {"role": "system", "content": self._system_prompt},
                {
                    "role": "user",
                    "content": (
                        f"[当前上下文] user_role={role}, ticket_id={ticket_id or '无'}\n"
                        f"[用户问题] {content}"
                    ),
                },
            ]
            cumulative_input_tokens = 0
            while True:
                stop_reason = check_guardrails()
                if stop_reason:
                    yield ("done", {"seq": next_seq(), "finish_reason": stop_reason})
                    return

                if self._budget is not None:
                    try:
                        self._budget.check_budget()
                    except BudgetExceededError as exc:
                        yield ("error", {"code": getattr(exc, "code", "BUDGET_EXCEEDED"), "message": str(exc)})
                        yield ("token", {"seq": next_seq(), "text": str(exc)})
                        yield ("done", {"seq": next_seq(), "finish_reason": "budget_exceeded"})
                        return

                try:
                    llm_resp: LlmResponse = self._llm.chat(messages, self._openai_tools)
                except Exception as exc:
                    safe_msg = (
                        self._llm.sanitize_message(str(exc))
                        if hasattr(self._llm, "sanitize_message")
                        else str(exc)
                    )
                    yield ("error", {"code": "UPSTREAM_ERROR", "message": f"模型推理失败：{safe_msg}"})
                    yield ("done", {"seq": next_seq(), "finish_reason": "error"})
                    return

                cumulative_input_tokens += llm_resp.input_tokens
                if self._budget is not None:
                    self._budget.record_usage(llm_resp.input_tokens, llm_resp.output_tokens)
                if cumulative_input_tokens > self._max_input_tokens:
                    yield ("token", {"seq": next_seq(), "text": "本轮上下文 Token 已超过上限，已停止继续推理。"})
                    yield ("done", {"seq": next_seq(), "finish_reason": "budget_exceeded"})
                    return

                if not llm_resp.tool_calls:
                    llm_final_text = llm_resp.content.strip()
                    break

                assistant_msg: dict[str, Any] = {
                    "role": "assistant",
                    "content": llm_resp.content or "",
                    "tool_calls": [
                        {
                            "id": tc.id,
                            "type": "function",
                            "function": {
                                "name": tc.name,
                                "arguments": json.dumps(tc.arguments, ensure_ascii=False),
                            },
                        }
                        for tc in llm_resp.tool_calls
                    ],
                }
                messages.append(assistant_msg)

                for tc in llm_resp.tool_calls:
                    stop_reason = check_guardrails()
                    if stop_reason:
                        yield ("done", {"seq": next_seq(), "finish_reason": stop_reason})
                        return

                    steps += 1
                    call_id = tc.id or str(uuid.uuid4())
                    yield (
                        "tool_call",
                        {
                            "seq": next_seq(),
                            "call_id": call_id,
                            "tool": tc.name,
                            "args_digest": JavaToolClient.args_digest(tc.arguments),
                        },
                    )
                    res = self._tools.call(tc.name, tc.arguments, agent_token, trace_id, call_id)
                    tool_outputs[tc.name] = res
                    yield (
                        "tool_result",
                        {
                            "seq": next_seq(),
                            "call_id": call_id,
                            "status": res.frontend_status(),
                            "summary": res.summary(),
                            "duration_ms": res.duration_ms,
                        },
                    )

                    if not res.ok and res.error_code in ("FORBIDDEN", "NOT_FOUND"):
                        yield ("token", {"seq": next_seq(), "text": "查不到或无权限查看该业务信息。"})
                        yield ("done", {"seq": next_seq(), "finish_reason": "stop"})
                        return

                    messages.append(
                        {
                            "role": "tool",
                            "tool_call_id": call_id,
                            "name": tc.name,
                            "content": json.dumps(
                                res.data if res.ok else {"error": res.error_code, "message": res.error_message},
                                ensure_ascii=False,
                                default=str,
                            ),
                        }
                    )
        else:
            # 未配置 LLM_API_KEY 时的离线/规则兜底模式（便于无外网单测）
            plan = self._plan_tools(content, role, ticket_id)
            for tool_name, raw_arguments in plan:
                stop_reason = check_guardrails()
                if stop_reason:
                    yield ("done", {"seq": next_seq(), "finish_reason": stop_reason})
                    return

                arguments = dict(raw_arguments)
                if tool_name == "get_asset_history" and "get_ticket" in tool_outputs and tool_outputs["get_ticket"].ok:
                    real_asset_id = (tool_outputs["get_ticket"].data or {}).get("assetId")
                    if real_asset_id:
                        arguments["assetId"] = str(real_asset_id)

                steps += 1
                call_id = str(uuid.uuid4())
                yield (
                    "tool_call",
                    {
                        "seq": next_seq(),
                        "call_id": call_id,
                        "tool": tool_name,
                        "args_digest": JavaToolClient.args_digest(arguments),
                    },
                )
                res = self._tools.call(tool_name, arguments, agent_token, trace_id, call_id)
                tool_outputs[tool_name] = res
                yield (
                    "tool_result",
                    {
                        "seq": next_seq(),
                        "call_id": call_id,
                        "status": res.frontend_status(),
                        "summary": res.summary(),
                        "duration_ms": res.duration_ms,
                    },
                )

                if not res.ok and res.error_code in ("FORBIDDEN", "NOT_FOUND"):
                    yield ("token", {"seq": next_seq(), "text": "查不到或无权限查看该业务信息。"})
                    yield ("done", {"seq": next_seq(), "finish_reason": "stop"})
                    return

        # 总部发起的建议类请求：生成带证据的建议卡片并 interrupt 等待人工确认
        proposal_kind = self._detect_proposal_kind(content, role)
        if proposal_kind and ticket_id:
            proposal = self._build_proposal(proposal_kind, ticket_id, tool_outputs, llm_summary=llm_final_text)
            if proposal and validate_proposal_evidence(proposal):
                cfg = {"configurable": {"thread_id": session_id, "checkpoint_ns": ""}}
                cp = {
                    "id": str(uuid.uuid4()),
                    "channel_values": {
                        "status": "AWAITING_DECISION",
                        "proposal": proposal,
                        "ticket_id": ticket_id,
                        "role": role,
                    },
                }
                saved_cfg = self._saver.put(cfg, cp, {"trace_id": trace_id, "step": steps, "shadow": shadow})
                self._saver.put_writes(saved_cfg, [("proposal", proposal)], task_id=trace_id)

                yield ("proposal", proposal)
                if not shadow:
                    yield (
                        "awaiting_decision",
                        {"proposal_id": proposal["proposal_id"], "expires_at": proposal["expires_at"]},
                    )
                    yield ("done", {"seq": next_seq(), "finish_reason": "awaiting_decision"})
                    return

        # 普通只读问答：优先使用 DeepSeek 基于工具结果生成的回答，否则回退本地汇总
        answer = llm_final_text if llm_final_text else self._synthesize_answer(content, tool_outputs)
        yield ("token", {"seq": next_seq(), "text": answer})
        yield ("done", {"seq": next_seq(), "finish_reason": "stop"})

    def resume(
        self,
        session_id: str,
        trace_id: str,
        proposal_id: str,
        decision: str,
        reason: str | None = None,
    ) -> Iterator[tuple[str, dict[str, Any]]]:
        seq = 0

        def next_seq() -> int:
            nonlocal seq
            seq += 1
            return seq

        cfg = {"configurable": {"thread_id": session_id, "checkpoint_ns": ""}}
        tup = self._saver.get_tuple(cfg)
        if tup is None:
            yield ("error", {"code": "NOT_FOUND", "message": "未找到可恢复的会话中断状态"})
            yield ("done", {"seq": next_seq(), "finish_reason": "error"})
            return

        if decision == "ACCEPT":
            text = f"已记录您对建议 {proposal_id} 的采纳决定，相关业务状态已由系统接口完成更新。"
        else:
            note = f"（原因：{reason}）" if reason else ""
            text = f"已记录您对建议 {proposal_id} 的拒绝决定{note}，原业务状态未发生变更。"

        next_cp = {
            "id": str(uuid.uuid4()),
            "channel_values": {
                **tup.checkpoint.get("channel_values", {}),
                "status": "ACTIVE",
                "last_decision": {"proposal_id": proposal_id, "decision": decision, "reason": reason},
            },
        }
        self._saver.put(tup.config, next_cp, {"trace_id": trace_id, "resumed": True})
        yield ("token", {"seq": next_seq(), "text": text})
        yield ("done", {"seq": next_seq(), "finish_reason": "stop"})

    def _plan_tools(self, content: str, role: str, ticket_id: str | None) -> list[tuple[str, dict[str, Any]]]:
        text = content.strip()
        plan: list[tuple[str, dict[str, Any]]] = []

        if ticket_id:
            plan.append(("get_ticket", {"ticketId": ticket_id}))
            if any(k in text for k in ("采购", "材料", "开工", "配件", "单价", "金额", "供应商")):
                plan.append(("get_procurement_status", {"ticketId": ticket_id}))
            if any(k in text for k in ("物流", "运单", "快递", "到哪", "签收", "包裹")):
                plan.append(("get_shipment", {"ticketId": ticket_id}))
            if any(k in text for k in ("审核", "历史", "方案", "建议")):
                plan.append(("get_asset_history", {"assetId": ticket_id}))
            if any(k in text for k in ("派单", "工程师", "负载")):
                plan.append(("get_engineer_load", {}))
            if any(k in text for k in ("时间线", "记录", "进度")):
                plan.append(("get_ticket_timeline", {"ticketId": ticket_id, "limit": 20}))
            if any(k in text for k in ("保修", "质保", "在保", "过保", "售后")):
                plan.append(("get_warranty", {"ticketId": ticket_id}))
            if any(k in text for k in ("售后", "退货", "换货", "返修", "冲正")):
                plan.append(("get_after_sales", {"ticketId": ticket_id}))
        else:
            if any(k in text for k in ("待审核", "我的工单", "工单有哪些", "待办")):
                plan.append(("list_my_tickets", {"limit": 20}))
            elif any(k in text for k in ("工程师", "负载")):
                plan.append(("get_engineer_load", {}))
            else:
                plan.append(("list_my_tickets", {"limit": 10}))
        return plan[: self._max_steps]

    def _detect_proposal_kind(self, content: str, role: str) -> str | None:
        if role != "HQ_ADMIN":
            return None
        if "审核建议" in content:
            return "REVIEW"
        if "派单建议" in content:
            return "DISPATCH"
        if "物流异常" in content:
            return "LOGISTICS_EXCEPTION"
        if "售后" in content or "保修" in content:
            return "AFTER_SALES"
        return None

    def _build_proposal(
        self,
        kind: str,
        ticket_id: str,
        outputs: dict[str, ToolCallResult],
        llm_summary: str | None = None,
    ) -> dict[str, Any]:
        ticket_data = (outputs.get("get_ticket").data if outputs.get("get_ticket") and outputs["get_ticket"].ok else {}) or {}
        ticket_no = str(ticket_data.get("ticketNo") or f"T-{ticket_id}")
        expires_at = (datetime.now(timezone.utc) + timedelta(minutes=30)).isoformat().replace("+00:00", "Z")
        summary_override = llm_summary.splitlines()[0][:180] if llm_summary else None

        if kind == "REVIEW":
            hist = (outputs.get("get_asset_history").data if outputs.get("get_asset_history") and outputs["get_asset_history"].ok else {}) or {}
            sample_size = int(hist.get("sampleSize", 0))
            desc = str(ticket_data.get("description") or "")
            need_proc = any(k in desc for k in ("更换", "门封条", "温控器", "压缩机", "主板", "损坏"))
            plan = "PART_REPAIR" if need_proc else "REPAIR"
            return {
                "proposal_id": str(uuid.uuid4()),
                "kind": "REVIEW",
                "ticket_id": str(ticket_id),
                "summary": summary_override or f"工单 {ticket_no} 建议采用 {'配件维修' if need_proc else '直接维修'}（历史样本 {sample_size} 条）",
                "recommendation": {"needProcurement": need_proc, "plan": plan},
                "rationale": [
                    {
                        "claim": f"工单当前状态为 {ticket_data.get('status', 'SUBMITTED')}，近 12 个月历史维修记录共 {sample_size} 条",
                        "evidence": [{"tool": "get_ticket", "ref": ticket_no}],
                    }
                ],
                "confidence": compute_confidence(sample_size),
                "expires_at": expires_at,
            }

        if kind == "DISPATCH":
            load_data = (outputs.get("get_engineer_load").data if outputs.get("get_engineer_load") and outputs["get_engineer_load"].ok else {}) or {}
            engineers = load_data.get("engineers") or []
            top = engineers[0] if engineers else None
            summary = (
                f"建议优先派单给 {top.get('displayName')}（当前在手 {top.get('activeTicketCount', 0)} 单）"
                if top
                else "当前暂无可用空闲工程师，建议人工协调"
            )
            return {
                "proposal_id": str(uuid.uuid4()),
                "kind": "DISPATCH",
                "ticket_id": str(ticket_id),
                "summary": summary,
                "recommendation": {"engineerId": top.get("engineerId") if top else None},
                "rationale": [
                    {
                        "claim": summary,
                        "evidence": [{"tool": "get_engineer_load", "ref": ticket_no}],
                    }
                ],
                "confidence": compute_confidence(len(engineers)),
                "expires_at": expires_at,
            }

        if kind == "AFTER_SALES":
            w_data = (outputs.get("get_warranty").data if outputs.get("get_warranty") and outputs["get_warranty"].ok else {}) or {}
            afs_data = (outputs.get("get_after_sales").data if outputs.get("get_after_sales") and outputs["get_after_sales"].ok else {}) or {}
            in_warranty = bool(w_data.get("inWarranty", False))
            orders = afs_data.get("orders") or []
            warranty_text = "保修期内（免人工费）" if in_warranty else "已过保（按报价核算）"
            return {
                "proposal_id": str(uuid.uuid4()),
                "kind": "AFTER_SALES",
                "ticket_id": str(ticket_id),
                "summary": f"工单 {ticket_no} 当前判定为{warranty_text}，关联 {len(orders)} 张售后单；退换货请走冲正流程且不重开原工单",
                "recommendation": {"inWarranty": in_warranty, "suggestedType": "REPAIR" if in_warranty else "RETURN"},
                "rationale": [
                    {
                        "claim": f"保修纯函数判定：partsDays={w_data.get('partsDays', 0)}, laborDays={w_data.get('laborDays', 0)}, inWarranty={in_warranty}",
                        "evidence": [{"tool": "get_warranty", "ref": ticket_no}],
                    }
                ],
                "confidence": compute_confidence(max(1, len(orders) + (3 if w_data else 0))),
                "expires_at": expires_at,
            }

        ship_data = (outputs.get("get_shipment").data if outputs.get("get_shipment") and outputs["get_shipment"].ok else {}) or {}
        shipments = ship_data.get("shipments") or []
        return {
            "proposal_id": str(uuid.uuid4()),
            "kind": "LOGISTICS_EXCEPTION",
            "ticket_id": str(ticket_id),
            "summary": f"工单 {ticket_no} 关联 {len(shipments)} 条运单，请结合对账告警与轨迹人工核查",
            "recommendation": {"action": "MANUAL_CHECK"},
            "rationale": [
                {
                    "claim": f"已检索到 {len(shipments)} 条运单状态与告警记录",
                    "evidence": [{"tool": "get_shipment", "ref": ticket_no}],
                }
            ],
            "confidence": compute_confidence(len(shipments)),
            "expires_at": expires_at,
        }

    def _synthesize_answer(self, content: str, outputs: dict[str, ToolCallResult]) -> str:
        parts: list[str] = []
        if "get_ticket" in outputs and outputs["get_ticket"].ok:
            t = outputs["get_ticket"].data or {}
            parts.append(
                f"工单 {t.get('ticketNo', t.get('ticketId'))} 当前状态为 {t.get('status')}，"
                f"材料就绪：{'是' if t.get('materialsReady') else '否'}。"
            )
        if "get_procurement_status" in outputs and outputs["get_procurement_status"].ok:
            p = outputs["get_procurement_status"].data or {}
            reason = p.get("blockingReason")
            parts.append(f"采购状态：{p.get('status')}。" + (f"阻断原因：{reason}。" if reason else ""))
        if "get_shipment" in outputs and outputs["get_shipment"].ok:
            s = outputs["get_shipment"].data or {}
            ships = s.get("shipments") or []
            if ships:
                first = ships[0]
                parts.append(f"关联运单 {first.get('waybillNo')} 当前状态：{first.get('state')}。")
            else:
                parts.append("当前尚未登记关联发货运单。")
        if "list_my_tickets" in outputs and outputs["list_my_tickets"].ok:
            lst = (outputs["list_my_tickets"].data or {}).get("tickets") or []
            nos = "、".join(str(item.get("ticketNo")) for item in lst[:10])
            parts.append(f"共查到 {len(lst)} 条可见工单：{nos or '无'}。")
        if "get_warranty" in outputs and outputs["get_warranty"].ok:
            w = outputs["get_warranty"].data or {}
            parts.append(
                f"保修状态：{'保修期内' if w.get('inWarranty') else '已过保'}（配件 {w.get('partsDays')} 天 / 人工 {w.get('laborDays')} 天）。"
            )
        if "get_after_sales" in outputs and outputs["get_after_sales"].ok:
            orders = (outputs["get_after_sales"].data or {}).get("orders") or []
            parts.append(f"关联售后单共 {len(orders)} 张。")
        if not parts:
            return f"已收到您的问题“{content}”，但当前工具未查到更多相关业务记录。"
        return "\n".join(parts)
