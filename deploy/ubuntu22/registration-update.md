# 工作邮箱注册更新

登录页新增“注册账号”，总部添加工作邮箱后，同事无需邀请码即可注册。填写邮箱验证码、显示姓名、密码和确认密码，成功后自动登录。角色和门店范围取自总部的有效授权；未添加邮箱、过期授权、验证码错误、重复账号、自行提交 role/storeIds 都不能绕过校验。原邀请深链接保留兼容。

总部生成邀请后的窗口现在展示“工作邮箱已添加”、注册截止时间及统一 `/register` 地址。仍为内部成员注册，添加后 72 小时有效；过期需总部重新添加。不能自行注册总部管理员。

## 更新已有服务器

不要重新执行 setup-first.sh，也不要使用只允许同后端版本的 enable-ip-test.sh 升级这次后端。

先在 Windows PowerShell 上传最新包：

```powershell
Set-Location '<PATH_TO_REPAIRSYSTEM_BACKEND>'
scp '.\target\repair-upload.zip' ubuntu@<YOUR_SERVER_IP>:~/repair-upload.zip
```

然后在服务器：

```bash
REPAIR_STAGE=$(mktemp -d "$HOME/repair-registration.XXXXXX")
python3 -m zipfile -e "$HOME/repair-upload.zip" "$REPAIR_STAGE"
cd "$REPAIR_STAGE/repair-release"
sha256sum -c SHA256SUMS
```

全部 OK 后执行：

```bash
sudo bash deploy/ubuntu22/upgrade.sh
```

脚本先调用现有备份工具，在维护时段短暂停止服务进行一致性备份，然后切换新的前后端发布目录并检查健康。账号、密码、权限、图片、JWT 密钥和 IP/HTTPS 配置保留。本次 Flyway V010 只添加注册邮箱查询索引。旧程序目录保留，未就绪时输出排错提示，不会删除数据库。

## 配置邮箱验证码

如果服务器尚未配置 SMTP，注册页会提示“邮件服务尚未配置”，不会假报验证码已发送。执行：

```bash
sudoedit /etc/repair/repair.env
```

填写已有 REPAIR_MAIL_* 项：发件邮箱、SMTP 授权码、供应商主机、端口及 TLS 设置。发件邮箱可以和管理员登录邮箱不同。QQ 常见配置为 smtp.qq.com、465、SSL=true、STARTTLS=false；使用 163 或其他邮箱时以该供应商已开通的 SMTP 参数为准，不直接套用 QQ 主机。

修改后：

```bash
sudo systemctl restart repair
curl --fail http://127.0.0.1:8080/actuator/health
```

由你在注册页主动向自己的已添加工作邮箱发送验证码，确认实际收到再验证注册。不要把授权码或验证码发到聊天。

## 本次验证边界

后端 40 项实际执行测试通过，包含 12 项新增注册授权/验证码/权限边界检查；72 项条件集成测试跳过（本机缺独立测试数据库凭据）。前端 TypeScript 与生产构建通过。浏览器使用明确测试接口响应验证邮件失败/重试、倒计时、密码确认、请求字段、注册成功但登录失败的恢复，以及 390px 手机布局；桌面和手机截图已查看。这些页面测试不能代替真实 MySQL、SMTP 和线上业务验收。
