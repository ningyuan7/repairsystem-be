# 访客示例预览更新

未登录打开站点时显示示例工作台，可切换工单、设施、门店、成员、数据汇总，搜索和筛选工单并查看详情。所有公开内容均为前端内置的虚构示例，不读取真实业务接口或生产附件。

新增、编辑、报修、上传、处理、权限变更和导出会打开小型登录窗口。登录后按原账号角色及门店范围加载真实数据；不会自动提交访客刚才点击的业务操作。原注册、找回密码、邀请激活入口保留。

页面底部统一显示用户提供的 `湘ICP备2026052149号`，链接至 `https://beian.miit.gov.cn/`。此更新不修改域名解析、HTTPS 或服务器已有的备案接入配置。

## 更新现有服务器

先在本机 PowerShell 上传新版包：

```powershell
Set-Location '<PATH_TO_REPAIRSYSTEM_BACKEND>'
scp '.\target\repair-upload.zip' ubuntu@<YOUR_SERVER_IP>:~/repair-upload.zip
```

再在服务器终端执行：

```bash
REPAIR_STAGE=$(mktemp -d "$HOME/repair-update.XXXXXX")
python3 -m zipfile -e "$HOME/repair-upload.zip" "$REPAIR_STAGE"
cd "$REPAIR_STAGE/repair-release"
sha256sum -c SHA256SUMS && sudo bash deploy/ubuntu22/upgrade.sh
```

使用已有安装的升级脚本，不重跑首次安装。脚本先备份再切换发布目录；保留数据库、账号、密钥、SMTP、OSS 配置及原有图片。

完成后在浏览器强制刷新（Ctrl+F5），或开无痕窗口检查：未登录先进入示例；点击写入动作弹出登录；取消后仍可浏览；登录后进入真实工作台；退出回到示例；底部备案号可点击。域名和 IP 使用同一份前端。

本机浏览器验收采用明确的 API 测试响应，不能代替实际服务器、SMTP 或 OSS 的联调。可通过 `scripts/repair-guest-browser-test.cjs` 重跑访客行为检查，运行前设置 `REPAIR_FRONTEND_DIST` 与 `REPAIR_PLAYWRIGHT_MODULE`，与其他浏览器脚本一致。
