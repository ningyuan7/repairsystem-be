"""安全加固测试：shared secret 常量时间比对（空/空白/非 ASCII）与 Nginx 屏蔽内部工具端点。"""
from __future__ import annotations

import inspect
import re
from dataclasses import replace
from pathlib import Path

import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

import app as agent_app


def test_verify_shared_secret_uses_hmac_compare_digest():
    source = inspect.getsource(agent_app._verify_shared_secret)
    assert "compare_digest" in source, "_verify_shared_secret 必须使用 hmac.compare_digest 常量时间比对"


@pytest.mark.parametrize("configured_secret", ["", "   ", "\t\n"])
def test_verify_shared_secret_rejects_empty_or_blank_server_secret(monkeypatch: pytest.MonkeyPatch, configured_secret: str):
    monkeypatch.setattr(agent_app, "settings", replace(agent_app.settings, shared_secret=configured_secret))
    with pytest.raises(HTTPException) as exc_info:
        agent_app._verify_shared_secret(configured_secret)
    assert exc_info.value.status_code == 403

    with pytest.raises(HTTPException) as exc_info2:
        agent_app._verify_shared_secret("some-header-secret")
    assert exc_info2.value.status_code == 403


@pytest.mark.parametrize("provided_secret", [None, "", "   ", "wrong-secret", "密钥-错误"])
def test_verify_shared_secret_rejects_missing_blank_wrong_or_non_ascii_mismatch(
    monkeypatch: pytest.MonkeyPatch, provided_secret: str | None
):
    monkeypatch.setattr(agent_app, "settings", replace(agent_app.settings, shared_secret="strong-random-secret-01"))
    with pytest.raises(HTTPException) as exc_info:
        agent_app._verify_shared_secret(provided_secret)
    assert exc_info.value.status_code == 403


def test_verify_shared_secret_handles_utf8_non_ascii_safely(monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setattr(agent_app, "settings", replace(agent_app.settings, shared_secret="强随机密钥-αβγ"))
    # 相同 UTF-8 密钥放行且不抛 TypeError
    agent_app._verify_shared_secret("强随机密钥-αβγ")
    # 不同 UTF-8 密钥拒绝
    with pytest.raises(HTTPException) as exc_info:
        agent_app._verify_shared_secret("强随机密钥-错误")
    assert exc_info.value.status_code == 403


def test_fastapi_endpoints_reject_requests_when_shared_secret_unset_or_invalid(monkeypatch: pytest.MonkeyPatch):
    client = TestClient(agent_app.app)
    payload = {
        "trace_id": "tr-sec-1",
        "message_id": "msg-sec-1",
        "user": {"id": "1", "role": "HQ_ADMIN"},
        "ticket_id": None,
        "content": "查我的工单",
        "agent_token": "tok-sec",
        "shadow": False,
    }

    # 服务端未配置密钥时一律 403 拒绝（禁止静默放行）
    monkeypatch.setattr(agent_app, "settings", replace(agent_app.settings, shared_secret=""))
    resp_unset = client.post("/v1/sessions/s1/messages", json=payload)
    assert resp_unset.status_code == 403

    # 服务端已配置密钥，请求头错误/缺失返回 403
    monkeypatch.setattr(agent_app, "settings", replace(agent_app.settings, shared_secret="strong-test-secret-xyz"))
    resp_missing = client.post("/v1/sessions/s1/cancel", json={"trace_id": "tr-1"})
    assert resp_missing.status_code == 403
    resp_wrong = client.post(
        "/v1/sessions/s1/cancel",
        json={"trace_id": "tr-1"},
        headers={"X-Agent-Shared-Secret": "wrong"},
    )
    assert resp_wrong.status_code == 403

    # 正确密钥放行
    resp_ok = client.post(
        "/v1/sessions/s1/cancel",
        json={"trace_id": "tr-1"},
        headers={"X-Agent-Shared-Secret": "strong-test-secret-xyz"},
    )
    assert resp_ok.status_code == 200
    assert resp_ok.json()["status"] == "cancelled"


def test_nginx_templates_block_internal_agent_tools_with_403():
    repo_root = Path(__file__).resolve().parents[3]
    templates = [
        repo_root / "deploy" / "ubuntu22" / "nginx.conf.example",
        repo_root / "deploy" / "ubuntu22" / "nginx-ip.conf.example",
    ]
    pattern = re.compile(r"location\s+\^~\s+/internal/agent/tools/\s*\{\s*return\s+403;\s*\}")
    for tpl in templates:
        assert tpl.exists(), f"缺少 Nginx 模板: {tpl}"
        content = tpl.read_text(encoding="utf-8")
        assert pattern.search(content), f"{tpl.name} 必须包含 location ^~ /internal/agent/tools/ {{ return 403; }}"
