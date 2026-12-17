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
