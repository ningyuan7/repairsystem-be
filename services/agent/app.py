"""FastAPI 入口（Java → Python 内部 SSE 推理服务，仅监听回环地址）。"""
from __future__ import annotations

import hmac
import json
from typing import Any, Iterator

from fastapi import FastAPI, Header, HTTPException
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, Field

from budget import MonthlyBudgetTracker
from checkpointer import InMemoryCheckpointBackend, MySqlCheckpointBackend, ThinMySqlCheckpointer
from config import AgentSettings
from graph import AgentGraphRunner
from llm_client import DeepSeekClient
from tool_client import JavaToolClient

settings = AgentSettings.from_env()

if settings.mysql_host and settings.mysql_database and settings.mysql_user:
    _backend = MySqlCheckpointBackend(
        host=settings.mysql_host,
        port=settings.mysql_port,
        user=settings.mysql_user,
        password=settings.mysql_password,
        database=settings.mysql_database,
    )
else:
    _backend = InMemoryCheckpointBackend()

checkpointer = ThinMySqlCheckpointer(backend=_backend, ttl_seconds=settings.checkpoint_ttl_seconds)
tool_client = JavaToolClient(base_url=settings.java_tool_base_url)
budget_tracker = MonthlyBudgetTracker(
    monthly_limit_cny=settings.monthly_budget_cny,
    input_price_per_million_cny=settings.price_input_per_million_cny,
    output_price_per_million_cny=settings.price_output_per_million_cny,
    storage_path=settings.budget_file,
)
llm_client = (
    DeepSeekClient(
        base_url=settings.llm_base_url,
        api_key=settings.llm_api_key,
        primary_model=settings.llm_primary_model,
        fallback_model=settings.llm_fallback_model,
        max_output_tokens=settings.max_output_tokens,
        timeout_seconds=settings.llm_timeout_seconds,
        max_retries=settings.llm_max_retries,
        retry_base_delay_seconds=settings.llm_retry_base_delay_seconds,
    )
    if settings.llm_api_key.strip()
    else None
)
runner = AgentGraphRunner(
    checkpointer=checkpointer,
    tool_client=tool_client,
    max_steps=settings.max_steps,
    timeout_seconds=settings.timeout_seconds,
    llm_client=llm_client,
    budget_tracker=budget_tracker,
    prompt_path=settings.prompt_path,
    max_input_tokens=settings.max_input_tokens,
)

app = FastAPI(title="RepairSystem Agent Service", version="1.0.0")


class UserContext(BaseModel):
    id: str
    role: str


class MessageRequest(BaseModel):
    trace_id: str
    message_id: str
    user: UserContext
    ticket_id: str | None = None
    content: str = Field(min_length=1)
    agent_token: str
    shadow: bool = False


class ResumeRequest(BaseModel):
    trace_id: str
    proposal_id: str
    decision: str
    reason: str | None = None


class CancelRequest(BaseModel):
    trace_id: str


def _verify_shared_secret(secret: str | None) -> None:
    expected = settings.shared_secret
    if not expected or not expected.strip() or not secret or not secret.strip():
        raise HTTPException(status_code=403, detail="invalid shared secret")
    if not hmac.compare_digest(secret.encode("utf-8"), expected.encode("utf-8")):
        raise HTTPException(status_code=403, detail="invalid shared secret")


def _sse_stream(events: Iterator[tuple[str, dict[str, Any]]]) -> Iterator[str]:
    for event_type, payload in events:
        yield f"event: {event_type}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


@app.get("/health")
def health() -> dict[str, Any]:
    return {
        "status": "ok",
        "model": settings.llm_primary_model,
        "llm_enabled": llm_client is not None,
        "checkpointer": checkpointer.backend_name,
        "budget": budget_tracker.snapshot(),
    }


@app.post("/v1/sessions/{session_id}/messages")
def run_messages(
    session_id: str,
    body: MessageRequest,
    x_agent_shared_secret: str | None = Header(default=None, alias="X-Agent-Shared-Secret"),
) -> StreamingResponse:
    _verify_shared_secret(x_agent_shared_secret)
    stream = runner.run_message(
        session_id=session_id,
        trace_id=body.trace_id,
        user=body.user.model_dump(),
        ticket_id=body.ticket_id,
        content=body.content,
        agent_token=body.agent_token,
        shadow=body.shadow,
    )
    return StreamingResponse(_sse_stream(stream), media_type="text/event-stream")


@app.post("/v1/sessions/{session_id}/resume")
def resume_session(
    session_id: str,
    body: ResumeRequest,
    x_agent_shared_secret: str | None = Header(default=None, alias="X-Agent-Shared-Secret"),
) -> StreamingResponse:
    _verify_shared_secret(x_agent_shared_secret)
    stream = runner.resume(
        session_id=session_id,
        trace_id=body.trace_id,
        proposal_id=body.proposal_id,
        decision=body.decision,
        reason=body.reason,
    )
    return StreamingResponse(_sse_stream(stream), media_type="text/event-stream")


@app.post("/v1/sessions/{session_id}/cancel")
def cancel_session(
    session_id: str,
    body: CancelRequest,
    x_agent_shared_secret: str | None = Header(default=None, alias="X-Agent-Shared-Secret"),
) -> dict[str, str]:
    _verify_shared_secret(x_agent_shared_secret)
    runner.cancel(session_id)
    return {"status": "cancelled", "trace_id": body.trace_id}
