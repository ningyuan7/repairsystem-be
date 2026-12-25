# RepairSystem Python Agent 服务（FastAPI + LangGraph）

本目录为报修 Agent 助手 v1 的 Python 推理运行时，对应设计文档 `19-agent-v1-contracts.md` 与 `20-agent-v1-runtime.md`。

## 架构约束

- **无状态业务隔离**：不直连 MySQL 业务表，不持有用户长期凭证；所有业务读取通过短时效 `agent_token` 调用 Java 内部工具网关 `/internal/agent/tools/{tool}`。
- **自建薄 Checkpointer**：按 LangGraph `BaseCheckpointSaver` 接口实现，状态落 `agent_checkpoints` / `agent_checkpoint_writes`（不依赖 RediSearch/RedisJSON）。
- **护栏与重试策略**：最大步数 `8`、整轮超时 `60s`、输入 Token 上限 `30k`、输出 `4k`；主模型遇到超时或 5xx/429 时执行**初始尝试 + 最多 2 次指数退避重试**（默认 `0.5s`、`1.0s`），耗尽重试后自动切换备用模型；400/401/403 等不可重试客户端错误立即中止且严禁泄露密钥；无 `LLM_API_KEY` 时自动降级离线确定性 mock 模式，不访问外网、不消耗预算。
- **月度 10 元成本熔断**：调用真模型前按 `Asia/Shanghai` 自然月（`YYYY-MM`）核对账本累计花费，达到或超过上限时立即熔断拒绝发往 DeepSeek，返回错误码 `BUDGET_EXCEEDED`、中文提示及 `finish_reason=budget_exceeded`。响应缺失 `usage` 时按保守字符估算兜底计入，存在 `prompt_cache_hit_tokens` 时亦按全额 `prompt_tokens` 保守计价；账本采用同目录临时文件 `fsync + os.replace` 原子落盘并配合线程锁与跨进程文件锁防并发丢账。
- **安全加固**：内部接口强制校验 `X-Agent-Shared-Secret`，使用 `hmac.compare_digest`（UTF-8 字节）常量时间比对，服务端未配置或配置空白密钥时一律返回 `403`。**生产与测试启用前请务必生成高熵强随机的 `AGENT_SHARED_SECRET`**（如 `openssl rand -hex 32`），并与 Java 侧 `REPAIR_AGENT_SHARED_SECRET` 保持一致；同时确保外网 Nginx 已屏蔽 `/internal/agent/tools/`（返回 `403`）。
- **Prompt 版本化**：所有系统提示词独立存放在 `prompts/` 目录，变更前需跑完整评测集。

## 环境变量（严禁入库）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `AGENT_HOST` | `127.0.0.1` | 仅监听回环地址 |
| `AGENT_PORT` | `8602` | 服务端口 |
| `AGENT_SHARED_SECRET` | 无（必填） | 与 Java 侧一致的预共享密钥，**务必使用强随机值**；为空或纯空白时所有推理/控制请求均被 `403` 拒绝 |
| `JAVA_TOOL_BASE_URL` | `http://localhost:8080` | Java 内部工具网关地址 |
| `LLM_BASE_URL` | `https://api.deepseek.com/v1` | OpenAI 兼容推理地址 |
| `LLM_API_KEY` | 无 | DeepSeek 模型密钥；为空或未设置时自动降级本地确定性 mock 模式 |
| `LLM_PRIMARY_MODEL` | `deepseek-chat` | 主模型名称 |
| `LLM_FALLBACK_MODEL` | `deepseek-reasoner` | 备用模型名称（主模型耗尽重试后自动切换） |
| `LLM_TIMEOUT_SECONDS` | `45.0` | 单次模型 HTTP 请求超时时间（秒） |
| `LLM_MAX_RETRIES` | `2` | 主/备模型遇到超时或 5xx/429 时的最大指数退避重试次数（不含初始尝试） |
| `LLM_RETRY_BASE_DELAY_SECONDS` | `0.5` | 指数退避基础间隔（秒），第 `k` 次重试等待 `base * 2^k` |
| `AGENT_MAX_STEPS` | `8` | 单轮最大推理步数 |
| `AGENT_TIMEOUT_SECONDS` | `60` | 单轮推理超时上限（秒） |
| `AGENT_MAX_INPUT_TOKENS` | `30000` | 单轮输入 Token 预算上限 |
| `AGENT_MAX_OUTPUT_TOKENS` | `4000` | 单轮输出 Token 上限 |
| `AGENT_MONTHLY_BUDGET_CNY` | `10.0` | 月度模型费用熔断上限（单位：元人民币，按 `Asia/Shanghai` 自然月 `YYYY-MM` 自动归零） |
| `AGENT_BUDGET_LEDGER_PATH` | `services/agent/.agent_budget.json` | 月度费用账本落盘文件路径（兼容旧别名 `AGENT_BUDGET_FILE`，已加入 `.gitignore`） |
| `AGENT_LLM_INPUT_PRICE_PER_1M_CNY` | `2.0` | 输入 Token 保守单价（单位：元人民币 / 百万 Token，兼容旧别名 `AGENT_PRICE_INPUT_PER_MILLION_CNY`） |
| `AGENT_LLM_OUTPUT_PRICE_PER_1M_CNY` | `8.0` | 输出 Token 保守单价（单位：元人民币 / 百万 Token，兼容旧别名 `AGENT_PRICE_OUTPUT_PER_MILLION_CNY`） |
| `AGENT_MYSQL_HOST` | 无 | Checkpointer MySQL 主机（与 `AGENT_MYSQL_USER`、`AGENT_MYSQL_DATABASE` 同时配置时启用 MySQL 后端，否则回退内存后端；仅操作 `agent_checkpoint*` 表） |
| `AGENT_MYSQL_PORT` | `3306` | Checkpointer MySQL 端口 |
| `AGENT_MYSQL_USER` | 无 | Checkpointer MySQL 用户名 |
| `AGENT_MYSQL_PASSWORD` | 无 | Checkpointer MySQL 密码 |
| `AGENT_MYSQL_DATABASE` | 无 | Checkpointer MySQL 库名 |
| `AGENT_CHECKPOINT_TTL_SECONDS` | `604800` | Checkpoint 过期时间（默认 7 天，单位秒） |
