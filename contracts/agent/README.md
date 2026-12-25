# Agent v1 契约目录

本目录存放门店设施报修 Agent 助手 v1 的跨端与跨语言契约（单一事实来源），对应设计文档 `19-agent-v1-contracts.md` 与 `20-agent-v1-runtime.md`。

## 文件清单

| 文件 | 适用链路 | 说明 |
| --- | --- | --- |
| `frontend-openapi.json` | 浏览器 ↔ Java (`/api/v1/agent`) | 6 个业务端点、7 类 SSE 事件结构、建议卡片 `Proposal` 结构 |
| `java-python-openapi.json` | Java ↔ Python | Java → Python 控制流与 SSE 响应；Python → Java 只读工具调用协议与错误码 |
| `tools.schema.json` | Python → Java 工具清单 | 全部 9 个只读工具（第 3–5 步 7 个，第 6–7 步补 2 个售后工具）的 JSON Schema；语义对齐 MCP |

## 变更规则

1. 先修改本目录契约文件，再修改 Java / Python / 前端实现。
2. `asOf` 时间点放于短时效 agent 令牌中，不出现在任何工具入参。
3. 破坏性变更需升级版本号（`/v1` → `/v2`），不原地修改。
4. 合并前执行校验脚本：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/check-agent-contracts.ps1
```
