"""Python Agent 运行时配置（全部敏感信息走环境变量，严禁硬编码入库）。"""
from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path


def _env_first(*names: str, default: str) -> str:
    for name in names:
        val = os.getenv(name)
        if val is not None and val != "":
            return val
    return default


@dataclass(frozen=True)
class AgentSettings:
    host: str = "127.0.0.1"
    port: int = 8602
    shared_secret: str = ""
    java_tool_base_url: str = "http://localhost:8080"
    llm_base_url: str = "https://api.deepseek.com/v1"
    llm_api_key: str = ""
    llm_primary_model: str = "deepseek-chat"
    llm_fallback_model: str = "deepseek-reasoner"
    llm_timeout_seconds: float = 45.0
    llm_max_retries: int = 2
    llm_retry_base_delay_seconds: float = 0.5
    max_steps: int = 8
    timeout_seconds: int = 60
    max_input_tokens: int = 30000
    max_output_tokens: int = 4000
    monthly_budget_cny: float = 10.0
    price_input_per_million_cny: float = 2.0
    price_output_per_million_cny: float = 8.0
    budget_file: Path = Path(__file__).resolve().parent / ".agent_budget.json"
    mysql_host: str = ""
    mysql_port: int = 3306
    mysql_user: str = ""
    mysql_password: str = ""
    mysql_database: str = ""
    checkpoint_ttl_seconds: int = 7 * 24 * 3600
    prompt_path: Path = Path(__file__).resolve().parent / "prompts" / "system-v1.md"

    @classmethod
    def from_env(cls) -> "AgentSettings":
        default_budget_file = str(Path(__file__).resolve().parent / ".agent_budget.json")
        return cls(
            host=os.getenv("AGENT_HOST", "127.0.0.1"),
            port=int(os.getenv("AGENT_PORT", "8602")),
            shared_secret=os.getenv("AGENT_SHARED_SECRET", ""),
            java_tool_base_url=os.getenv("JAVA_TOOL_BASE_URL", "http://localhost:8080").rstrip("/"),
            llm_base_url=os.getenv("LLM_BASE_URL", "https://api.deepseek.com/v1").rstrip("/"),
            llm_api_key=os.getenv("LLM_API_KEY", ""),
            llm_primary_model=os.getenv("LLM_PRIMARY_MODEL", "deepseek-chat"),
            llm_fallback_model=os.getenv("LLM_FALLBACK_MODEL", "deepseek-reasoner"),
            llm_timeout_seconds=float(os.getenv("LLM_TIMEOUT_SECONDS", "45.0")),
            llm_max_retries=int(os.getenv("LLM_MAX_RETRIES", "2")),
            llm_retry_base_delay_seconds=float(os.getenv("LLM_RETRY_BASE_DELAY_SECONDS", "0.5")),
            max_steps=int(os.getenv("AGENT_MAX_STEPS", "8")),
            timeout_seconds=int(os.getenv("AGENT_TIMEOUT_SECONDS", "60")),
            max_input_tokens=int(os.getenv("AGENT_MAX_INPUT_TOKENS", "30000")),
            max_output_tokens=int(os.getenv("AGENT_MAX_OUTPUT_TOKENS", "4000")),
            monthly_budget_cny=float(os.getenv("AGENT_MONTHLY_BUDGET_CNY", "10.0")),
            price_input_per_million_cny=float(
                _env_first("AGENT_LLM_INPUT_PRICE_PER_1M_CNY", "AGENT_PRICE_INPUT_PER_MILLION_CNY", default="2.0")
            ),
            price_output_per_million_cny=float(
                _env_first("AGENT_LLM_OUTPUT_PRICE_PER_1M_CNY", "AGENT_PRICE_OUTPUT_PER_MILLION_CNY", default="8.0")
            ),
            budget_file=Path(
                _env_first("AGENT_BUDGET_LEDGER_PATH", "AGENT_BUDGET_FILE", default=default_budget_file)
            ),
            mysql_host=os.getenv("AGENT_MYSQL_HOST", ""),
            mysql_port=int(os.getenv("AGENT_MYSQL_PORT", "3306")),
            mysql_user=os.getenv("AGENT_MYSQL_USER", ""),
            mysql_password=os.getenv("AGENT_MYSQL_PASSWORD", ""),
            mysql_database=os.getenv("AGENT_MYSQL_DATABASE", ""),
            checkpoint_ttl_seconds=int(os.getenv("AGENT_CHECKPOINT_TTL_SECONDS", str(7 * 24 * 3600))),
        )
