# RepairSystem Python Agent 服务（FastAPI + LangGraph）

本目录为报修 Agent 助手 v1 的 Python 推理运行时，对应设计文档 `19-agent-v1-contracts.md` 与 `20-agent-v1-runtime.md`。

## 架构约束

- **无状态业务隔离**：不直连 MySQL 业务表，不持有用户长期凭证；所有业务读取通过短时效 `agent_token` 调用 Java 内部工具网关 `/internal/agent/tools/{tool}`。
- **自建薄 Checkpointer**：按 LangGraph `BaseCheckpointSaver` 接口实现，状态落 `agent_checkpoints` / `agent_checkpoint_writes`（不依赖 RediSearch/RedisJSON）。
- **护栏参数**：最大步数 `8`、整轮超时 `60s`、输入 Token 上限 `30k`、输出 `4k`、主备模型自动切换。
- **Prompt 版本化**：所有系统提示词独立存放在 `prompts/` 目录，变更前需跑完整评测集。

## 环境变量（严禁入库）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `AGENT_HOST` | `127.0.0.1` | 仅监听回环地址 |
| `AGENT_PORT` | `8602` | 服务端口 |
| `AGENT_SHARED_SECRET` | 无 | 与 Java 侧一致的预共享密钥 |
| `JAVA_TOOL_BASE_URL` | `http://localhost:8080` | Java 内部工具网关地址 |
| `LLM_BASE_URL` | `https://api.deepseek.com/v1` | OpenAI 兼容推理地址 |
| `LLM_API_KEY` | 无 | 主模型密钥 |
| `LLM_PRIMARY_MODEL` | `deepseek-chat` | 主模型名称 |
| `LLM_FALLBACK_MODEL` | `deepseek-reasoner` | 备用模型名称 |
| `AGENT_MAX_STEPS` | `8` | 单轮最大推理步数 |
| `AGENT_TIMEOUT_SECONDS` | `60` | 单轮推理超时上限（秒） |
| `AGENT_MAX_INPUT_TOKENS` | `30000` | 单轮输入 Token 预算上限 |
| `AGENT_MAX_OUTPUT_TOKENS` | `4000` | 单轮输出 Token 上限 |
| `AGENT_MONTHLY_BUDGET_CNY` | `10.0` | 月度模型费用熔断上限（元人民币，按自然月自动归零） |
| `AGENT_PRICE_INPUT_PER_MILLION_CNY` | `2.0` | 输入 Token 单价（元/百万 Token） |
| `AGENT_PRICE_OUTPUT_PER_MILLION_CNY` | `8.0` | 输出 Token 单价（元/百万 Token） |
| `AGENT_BUDGET_FILE` | `services/agent/.agent_budget.json` | 月度费用统计落盘文件路径 |
| `AGENT_MYSQL_HOST` | 无 | Checkpointer MySQL 主机（与 `AGENT_MYSQL_USER`、`AGENT_MYSQL_DATABASE` 同时配置时启用 MySQL 后端，否则回退内存后端；仅操作 `agent_checkpoint*` 表） |
| `AGENT_MYSQL_PORT` | `3306` | Checkpointer MySQL 端口 |
| `AGENT_MYSQL_USER` | 无 | Checkpointer MySQL 用户名 |
| `AGENT_MYSQL_PASSWORD` | 无 | Checkpointer MySQL 密码 |
| `AGENT_MYSQL_DATABASE` | 无 | Checkpointer MySQL 库名 |
| `AGENT_CHECKPOINT_TTL_SECONDS` | `604800` | Checkpoint 过期时间（默认 7 天，单位秒） |
