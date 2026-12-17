# 阿里云 OSS 私有图片配置

此版本支持新图片写入阿里云 OSS，已有 LOCAL 图片继续从 /var/lib/repair/private 读取；不要删除原目录。前端不接触 AccessKey，不提供公共图片 URL；每次读取仍由后端验证当前角色和工单/门店权限，OCR 也通过同一存储读取图片。

## 1. 准备阿里云资源

- 使用已创建的 OSS Bucket，读写权限设为**私有**并保持阻止公共访问。不要为了上传把 Bucket 改成公共读。
- 记录 Bucket 的 Endpoint、Region 和 Bucket 名称。腾讯云服务器不在阿里云 VPC，通常填写公网 HTTPS Endpoint，如 `https://oss-cn-guangzhou.aliyuncs.com`；Region 示例为 `cn-guangzhou`，以实际 Bucket 所在地域为准。Endpoint 不带 Bucket、路径和访问密钥，也不填网站域名。
- 使用服务端专用 RAM 用户 AccessKey，只授予本 Bucket 专用前缀的 `oss:PutObject`、`oss:GetObject`、`oss:DeleteObject`、`oss:PutObjectAcl`。不需要创建/删除 Bucket、访问全账户或浏览器直传权限。上传对象显式设置 private ACL。
- 本项目专用前缀默认 `repair-private/`；不要与其他应用共享此前缀。服务器转发图片，浏览器无需配置 OSS CORS。

依据：[阿里云 Java SDK](https://github.com/aliyun/aliyun-oss-java-sdk)、[官方 SDK 文档](https://www.alibabacloud.com/help/en/oss/developer-reference/oss-java-sdk/)。当前使用官方 SDK 3.18.5、V4 签名及有限连接/超时配置。

## 2. 先更新程序，再填配置

按 registration-update.md 中的上传、解压、校验及 `upgrade.sh` 更新，不重跑 setup-first.sh。升级会保留已有账号、环境文件和图片目录。旧版程序不识别 OSS 配置，单填变量不会自动获得对象存储能力。

在服务器执行：

```bash
sudoedit /etc/repair/repair.env
```

补充或修改下面各项。先填完全部真实参数，最后把 backend 改成 OSS；空白不能原样保留后启用：

```ini
REPAIR_STORAGE_BACKEND=OSS
REPAIR_OSS_ENDPOINT=
REPAIR_OSS_REGION=
REPAIR_OSS_BUCKET=
REPAIR_OSS_ACCESS_KEY_ID=
REPAIR_OSS_ACCESS_KEY_SECRET=
REPAIR_OSS_PREFIX=repair-private/
```

保留原有 `REPAIR_STORAGE_LOCALROOT=/var/lib/repair/private`，用于读取旧图片。密钥只填服务器，不发到聊天、不放进 VITE_* 或源码。配置文件保持 root:root、0600。

```bash
sudo chmod 600 /etc/repair/repair.env
sudo systemctl restart repair
sudo systemctl status repair --no-pager
```

参数缺失或格式错误会拒绝启动，避免误以为已启用 OSS。启动健康 UP 只证明应用依赖就绪，不代表 OSS 密钥和网络已验证。

## 3. 验证实际上传和读取

刷新浏览器，在自己的测试工单上传一张小 JPG/PNG；查看预览，重新打开后仍应可读。检查 OSS 控制台专用前缀是否出现对象，并确认对象权限 private。

服务器可只读检查新记录：

```bash
sudo mysql -e "SELECT id,storage_backend,object_key,status FROM repair_system.repair_attachments ORDER BY created_at DESC LIMIT 5;"
```

新记录 backend 应为 OSS，object_key 保存 Bucket/实际前缀/文件名；旧记录 LOCAL 保留。换无权账号不能读取照片，再核对老工单图片仍正常。报修图、维修过程/结果、采购图和收货凭证共用此路径。

遇到 503 查看服务日志和 Bucket 权限、地域、Endpoint、公网连通性。不要反复更换密钥或将 Bucket 改成公共读；不要分享完整环境文件。

## 4. 保存和清理边界

过期未绑定且已入库的图片由后台任务删除，删除失败会继续重试。极端网络/数据库故障可能留下没有数据库记录的孤立云对象，当前不自动扫描整个 Bucket；后续应结合审计做专用前缀核查。不要设置对整个前缀按天自动删除的生命周期规则，那会删掉仍有效的工单图片。

Bucket/前缀记录在每张 OSS 图片引用中；同地域换 Bucket 时旧 Bucket 的读取权限仍须保留。切换地域或关闭 OSS 不能自动迁移旧 OSS 图片，应先规划迁移。现有本地图片不会自动搬入 OSS，备份继续覆盖本地图片；云图片还需独立的数据保护和费用监控。

## 本机验收边界

SDK 上传、读取、删除、对象私有元信息、大小限制、错误脱敏和本地/OSS 旧记录路由有模拟客户端测试。Java 21 客户端初始化通过，无真实密钥或云请求。HTTP 上传前端已修复 SubtleCrypto 缺失，并检查同文件失败重试复用请求标识。真实 OSS 投递与读取需你填完上述参数后验收。
