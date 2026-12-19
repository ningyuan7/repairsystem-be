# RepairSystem Backend · 门店设施报修后端

面向连锁门店内部：门店提交设施报修，总部审核并采购配件或替换设备，上传订单图并通过 OCR 辅助填写，派单给工程师维修，门店验收，总部汇总费用和时效。

## 应用预览

![门店设施报修系统总部工作台：工单待办与工程师派单一览](docs/images/hq-dashboard.png)

总部工作台展示待审核、待采购、待派单、待验收概览，以及待协调事项和工程师任务分布。截图使用隔离演示数据。

这是独立 Java 后端仓库，前端单独维护于 RepairSystem-frontend。JDK 21 / Maven 3.9+ / Spring Boot 3.2.4 / MyBatis / MySQL 8 / Redis / Flyway / Spring Security JWT；可选 Canal 工程师列表预热和本地 OCR，不依赖前端或其他项目源码。

```text
src/             Java 业务、数据库迁移和测试
scripts/         启动、诊断、OpenAPI 和可选浏览器联调脚本
docs/            业务设计、接口合同、集成与验收文档
services/ocr/    可选本地 OCR 推理服务
.env.example     环境变量示例（Spring 不自动加载）
```

## 构建和运行

所有后端命令均在本仓库根目录执行。

1. 建立独立 repair_system 数据库，按 .env.example 设置进程环境变量和 Redis 连接。
2. 执行 `java scripts/GenerateKeys.java` 生成自己的 JWT 密钥。
3. 首次启动配置 REPAIR_BOOTSTRAP_ENABLED=true、REPAIR_BOOTSTRAP_EMAIL、REPAIR_BOOTSTRAP_PASSWORD、REPAIR_BOOTSTRAP_NAME；初始化后关闭 bootstrap。
4. 执行 `mvn verify`，随后 `java -jar target/repair-system.jar`。默认端口 8080，健康检查 GET /actuator/health。

本机私有配置继续位于被 Git 忽略的 config/。已配置的环境可以执行 `powershell -ExecutionPolicy Bypass -File scripts/start-local.ps1`，只启动后端及已启用的本项目 Canal/OCR；前端独立启动。OCR 安装和配置见 [集成说明](docs/integrations.md)。SMTP 仅用于注册验证和找回密码，业务通知全部在系统内。

## 前后端连接

开发前端将 /api 代理到后端；生产环境可使用同源反向代理。跨域部署时将前端域名加入 REPAIR_CORS_ORIGINS（逗号分隔）。前端 VITE_API_BASE_URL 应包含 /api/v1。

接口合同为 [OpenAPI](docs/repair-system/openapi.json)。打包后执行 `powershell -File scripts/generate-repair-openapi.ps1` 离线生成，接口变更时同步前端合同快照。

登录页支持工作邮箱注册：总部先添加邮箱和角色/门店授权，成员验证邮箱并设置密码后自动登录，无需邀请码。需要配置真实 SMTP；注册资格有效期72小时。原邀请链接保留兼容。线上更新见 [注册功能更新](deploy/ubuntu22/registration-update.md)，不重新初始化数据库。

图片存储支持 LOCAL / 阿里云 OSS：服务端写入私有对象，仍通过当前用户权限读取；切换后旧本地图片继续可用。启用与验证见 [OSS 配置](deploy/ubuntu22/oss-setup.md)。HTTP IP 测试环境的上传摘要有兼容实现，不依赖 SubtleCrypto。

## 测试与上传

普通 `mvn verify` 不需要前端、数据库或 Redis。完整集成测试使用 REPAIR_TEST_* 或 config/repair-test.yml，只操作隔离测试库。浏览器联调是可选项：先独立构建前端，再设置 REPAIR_FRONTEND_DIST 为它的 dist 绝对路径；详见 [独立项目说明](docs/standalone-project.md)。

本目录是独立 Git 仓库，可单独关联后端远程仓库并上传。config/、data/、target/、密钥、环境文件和 OCR 虚拟环境均被忽略；只提交源码、依赖清单、示例配置与文档。

- [业务文档](docs/repair-system/README.md)
- [前后端仓库拆分说明](docs/repository-split.md)
- [Canal 缓存与预热](docs/repair-system/15-canal-engineer-cache.md)

登录态采用可撤销 sid、内存 Access Token 与 HttpOnly Refresh Cookie；退出当前会话即时失效，重置密码撤销全部会话。生产默认 Secure Cookie，HTTP 本地开发需显式设置 REPAIR_AUTH_COOKIE_SECURE=false。详见 [登录态安全与部署配置](docs/repair-system/17-revocable-browser-sessions.md)。

## 合成数据生成器（repair_* 隔离导入）

用于离线评测、本地演示与历史回放对照。生成器严格执行目标库命名空间隔离：**允许连接任意合法的 `repair_*` 库（如 `repair_seed`、`repair_system`、`repair_test_*`）**，对一切非 `repair_*` 库名（如 `mysql`、`prod_db`、空库名或含非法字符的库名）硬拒绝并报错退出；复用现有 V001–V011 Flyway 迁移，不改任何业务表结构或业务规则。幂等重跑时保留表结构、`flyway_schema_history` 与 `repair_system_locks`，通过 `DELETE FROM` + `ALTER TABLE ... AUTO_INCREMENT = 1` 清空业务数据（不执行 `DROP` / `TRUNCATE`），适配无 `CREATE DATABASE` / `DROP` 权限的最小权限数据库账号。

- 独立审核规则策略文件：[seed/review-policy.json](seed/review-policy.json)（带 `version` 字段，全部业务阈值、噪声比例、规则关键词均在策略文件中配置，代码零硬编码）。
- 默认随机种子：`20261217`（支持 `-Seed` 覆盖），默认总噪声率 `10%`（支持 `-NoiseRate` 覆盖，`UNDECIDED` 绝不加噪）。
- 结果照片为每张提交过维修结果的工单生成 1 张最小合法 JPG 与对应 `repair_attachments` 记录，默认写入被 `.gitignore` 忽略的 `data/repair-seed-private` 目录；启动后端应用时设置 `REPAIR_STORAGE_LOCAL_ROOT=./data/repair-seed-private` 即可通过应用接口读取。

### 必填环境变量（零硬编码）

仓库内不提供任何默认演示密码或数据库凭据，执行前需在当前会话中显式设置：

| 环境变量 | 说明 | 必填 |
| --- | --- | --- |
| `REPAIR_SEED_DEMO_PASSWORD` | 演示账号统一登录密码（经 BCrypt 哈希入库；至少 8 位且含字母与数字；未设置或为空时直接报错退出） | `seed` 模式必填 |
| `REPAIR_SEED_DB_USERNAME` | MySQL 用户名 | 必填 |
| `REPAIR_SEED_DB_PASSWORD` | MySQL 密码 | 必填 |
| `REPAIR_SEED_DB_URL` | 目标库 JDBC URL（仅允许 `repair_*` 库，默认 `jdbc:mysql://localhost:3306/repair_seed?...`，写入 `repair_system` 时设为 `jdbc:mysql://localhost:3306/repair_system?...`） | 可选 |
| `REPAIR_SEED_STORAGE_DIR` | 结果照片本地私有目录（默认 `data/repair-seed-private`） | 可选 |

### 一条命令运行与独立校验

```powershell
# 1) 在当前会话设置临时环境变量（勿写入 git 跟踪文件）
$env:REPAIR_SEED_DB_URL = "jdbc:mysql://localhost:3306/repair_system?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&characterEncoding=utf8"
$env:REPAIR_SEED_DB_USERNAME = "<mysql_user>"
$env:REPAIR_SEED_DB_PASSWORD = "<mysql_password>"
$env:REPAIR_SEED_DEMO_PASSWORD = "<your_demo_password>"

# 2) 幂等生成并导入目标 repair_* 库，随后自动执行全部 6 项不变量校验与无噪声规则回放对照
powershell -ExecutionPolicy Bypass -File scripts/seed-repair-db.ps1 -Mode seed -Seed 20261217 -ReportJson target/seed-report.json

# 3) 独立只读运行不变量校验（不修改数据库）
powershell -ExecutionPolicy Bypass -File scripts/seed-repair-db.ps1 -Mode verify -ReportJson target/seed-verify-report.json
```

三角色演示账号（密码均为 `REPAIR_SEED_DEMO_PASSWORD`）：
- 总部管理员：`hq@repair-seed.example`、`hq2@repair-seed.example`
- 门店经理：`store01@repair-seed.example` ~ `store15@repair-seed.example`（覆盖单店与多店管理）
- 工程师：`eng01@repair-seed.example` ~ `eng08@repair-seed.example`（含负载差异）
