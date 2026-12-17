# Ubuntu 22.04 单机部署准备

使用阿里云 OSS 存储图片时，先更新程序，再按 [OSS 配置指南](oss-setup.md) 在服务器填写密钥与私有 Bucket 参数。原本地图片目录继续保留。

已部署系统需要新增注册功能时，按 [注册更新步骤](registration-update.md) 执行 upgrade.sh，保留账号与业务数据；无需重新初始化。

实际安装请从 [完整上线操作](完整上线操作.md) 开始，包含上传包、交互式首次安装、DNS/证书、备份、更新和排错。以下保留配置设计说明，手工 SQL 与环境模板中的密码占位符不应直接执行。首次脚本自动生成数据库和 Redis 密码。

当前流程支持备案期间公网 IP 的完整前后端测试：首次安装后执行 `sudo bash /opt/repair/tools/enable-ip-test.sh <YOUR_SERVER_IP>`，浏览器访问 http://<YOUR_SERVER_IP>。已有旧安装按完整手册顶部的补齐入口流程操作，不重跑初始化。正式 HTTPS 启用脚本会关闭 IP 测试站点并恢复 Secure Cookie。

适配用户已确认的腾讯云广州 4 核 / 4GB / 40GB / 3Mbps 空服务器。主业务先用 Nginx + JDK 21 + MySQL 8 + Redis；OCR、Canal 首发关闭。备案仍在进行，当前文件是部署模板，未在目标服务器执行。依赖安全升级、独立测试库完整回归及备份恢复仍是发布前待办，见 [检查记录](../../docs/prelaunch-check-2026-10-30.md)。

本机已使用项目 Spring Boot 库验证 7 项部署环境变量绑定，以及附件路径的占位符读取。当前是 Windows 环境，没有 Nginx 和 systemd，二者的实际语法及运行检查仍需在服务器执行。

## 1. 安装运行环境

以下在服务器终端执行。先检查更新来源；Ubuntu 22.04 的更新仓库提供 [OpenJDK 21 headless](https://packages.ubuntu.com/en/jammy-updates/amd64/java/openjdk-21-jre-headless)。若找不到该包，检查 jammy-updates 与 universe 是否启用，不要改装不匹配的 Java 主版本。

```bash
sudo apt update
sudo apt install -y openjdk-21-jre-headless nginx mysql-server redis-server openssl
java -version
mysql --version
redis-server --version
```

服务器只运行构建产物，不需要安装 Node、Maven 或 Python。仅放行管理来源的 SSH；正式接入时开放 80/443。8080、3306、6379、8601 和 Canal 端口不对公网开放。不要直接执行会切断 SSH 的防火墙重置。

## 2. 配置本机数据服务

用 `sudo mysql` 进入管理终端，使用自行生成并安全保存的密码执行以下 SQL（占位符必须替换；不使用本机开发密码）：

```sql
CREATE DATABASE repair_system CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'repair'@'127.0.0.1' IDENTIFIED BY 'REPLACE_DB_PASSWORD';
GRANT SELECT,INSERT,UPDATE,DELETE,CREATE,ALTER,INDEX,REFERENCES
ON repair_system.* TO 'repair'@'127.0.0.1';
```

这是首次空库初始化命令；若提示库或用户已存在，先核查，不能删除重建。Flyway 将在后端启动时自动执行迁移，数据库名必须为 repair_*。

检查 `/etc/mysql/mysql.conf.d/mysqld.cnf` 的 bind-address 为 `127.0.0.1`。4GB 单机可将 InnoDB buffer pool 初始预算设为 512M，后续根据数据库实际指标调整。修改配置后按该服务的配置校验与重启流程处理。

Redis 保持回环绑定与 protected-mode，并在 `/etc/redis/redis.conf` 中配置独立 requirepass；该密码与环境文件一致。当前应用使用默认 Redis 用户，不要只创建自定义 ACL 用户却没有配置用户名。重启后验证认证及本机访问，不把密码放进命令参数或发到聊天中。

## 3. 文件布局与权限

采用以下目录，发布产物与持久化数据分开：

```text
/opt/repair/releases/<版本>/repair-system.jar
/opt/repair/releases/<版本>/frontend/index.html
/opt/repair/current -> 某一个完整发布目录
/etc/repair/repair.env
/etc/repair/keys/private.pem
/etc/repair/keys/public.pem
/etc/repair/tls/fullchain.pem
/etc/repair/tls/privkey.pem
/var/lib/repair/private/
```

新建 `repair` 系统用户并禁止登录；发布目录由管理员持有，应用只读；附件目录由 repair 用户持有。Nginx 的 www-data 用户需要对 frontend 和所有父目录有读取/遍历权限。不要给整个项目 777。

在服务器上单独生成 RSA 密钥。以下命令先检查目标不存在，使用临时文件再安装；不覆盖已有生产密钥：

```bash
sudo install -d -m 0750 -o root -g repair /etc/repair/keys
sudo test ! -e /etc/repair/keys/private.pem
sudo test ! -e /etc/repair/keys/public.pem
```

两个检查都成功后，在受限临时目录中用 `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072` 生成私钥，使用 `openssl pkey -pubout` 导出公钥；安装为 root:repair、0640。私钥需要 PKCS#8 的 BEGIN PRIVATE KEY 格式。完成后安全清理临时副本。不要每次发版重新生成密钥。

## 4. 填写环境文件与首次启动

把 `repair.env.example` 复制成服务器 `/etc/repair/repair.env`，设为 root:root、0600。systemd 管理器会读取并传给进程；不要使用 shell source 代替 EnvironmentFile 的解析规则。填入：

- 数据库、Redis 密码。
- 正式域名 origin：例如 `https://实际备案域名`。默认本机 origin 会导致正式登录、刷新等写请求被拒绝。
- 有效 SMTP 配置（可先留空启动，但找回密码暂不可用）。
- 首次初始化时临时填写管理员真实邮箱、姓名和强密码，并设 REPAIR_BOOTSTRAP_ENABLED=true。确认管理员创建后立即改回 false，清空初始化密码并重启。

`repair.service` 提供 Java 初始堆预算 768MiB，并限制线程数；Java 的总进程内存还包括非堆、线程栈及本地库，不能只按 Xmx 判断整机容量。附件存储指定绝对路径，服务只允许写 `/var/lib/repair`。

上传经过回归的 jar 和前端 dist 到新的发布目录，确认完整后设置 current 链接。安装服务文件到 `/etc/systemd/system/repair.service`，检查文件和账号准备好后再执行：

```bash
sudo systemd-analyze verify /etc/systemd/system/repair.service
sudo systemctl daemon-reload
sudo systemctl enable --now repair
sudo systemctl status repair --no-pager
curl --fail http://127.0.0.1:8080/actuator/health
```

不要把整个开发仓库、config/、本机密钥和演示数据上传。Ubuntu 不复用 Windows OCR 虚拟环境。

访客示例浏览、小型登录窗口及底部备案号的更新说明见 [visitor-preview-update.md](visitor-preview-update.md)。

## 5. HTTPS 与 Nginx

先为真实域名准备证书，放置于模板指定路径，私钥仅 root 可读；配置证书续期与 Nginx reload。替换 nginx.conf.example 的全部 REPLACE_DOMAIN，然后放到 sites-available 并启用。模板在证书未准备时不能通过 nginx -t。

```bash
sudo nginx -t
sudo systemctl reload nginx
```

模板保留 `/api/v1`、支持 history 路由、上传 6MB multipart、静态压缩，访问日志不记录查询参数。没有把私有附件目录映射到公网。健康检查仅用于服务器本机。

业务写接口（POST / PUT / PATCH / DELETE）默认每个来源 IP 合计 300 次/分钟、每个登录账号合计 60 次/分钟。可在 `/etc/repair/repair.env` 设置 `REPAIR_WRITE_IP_PER_MINUTE`、`REPAIR_WRITE_ACCOUNT_PER_MINUTE` 后重启服务。多个门店账号共用出口 IP 时，共用 IP 额度，各自仍有独立账号额度。Redis 不可用时业务写接口返回 503；超限返回 429 和以秒为单位的 `Retry-After`。查询不计入这两项额度。

模板假设 Nginx 直连公网：它覆盖外部传入的客户端 IP 转发头，Java 仅信任 127.0.0.1 代理。加入 CDN、负载均衡或容器后需重新配置可信代理。依据：[Nginx 代理指令](https://nginx.org/en/docs/http/ngx_http_proxy_module.html)、[Spring Boot 代理配置](https://docs.spring.io/spring-boot/3.5/how-to/webserver.html)。

## 6. 运行验证与 OCR 决策

已知空机 MemAvailable 2.9GiB、磁盘剩余 32GB、无 swap。主服务运行后检查：

```bash
free -h
df -h /
sudo systemctl status repair mysql redis-server nginx --no-pager
sudo journalctl -u repair -n 80 --no-pager
```

先做三角色完整业务验收、真实 IP 限流和重启持久化验证。连续观测业务高峰的 MemAvailable、各进程峰值与 OOM 记录；有稳定余量再临时启动单进程本地 OCR，测试模型预热、普通订单及接近最大尺寸图片。没有余量或影响主业务就停止 OCR 服务并保持 REPAIR_OCR_ENABLED=false，不自动启用收费云服务。没有测量结果前不承诺本地 OCR 能稳定共存。

正式放行前还需：数据库及附件一致性备份、异机保存与恢复演练、磁盘及进程告警、journald 日志上限、证书续期。新增 Flyway 迁移后，回滚不能只切换 jar；需验证旧应用与数据库兼容或使用恢复方案。不要在同一个 40GB 系统盘无限累积发布包和备份。
