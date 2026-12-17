#!/usr/bin/env bash
# Upgrade an existing installation; preserves accounts, credentials and attachments.
set -Eeuo pipefail
umask 077
[[ $EUID -eq 0 ]] || { echo '需要 sudo 执行'; exit 1; }
repair_source=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)
[[ -f /etc/repair/repair.env && -L /opt/repair/current ]] || { echo '尚未完成首次安装，停止升级'; exit 1; }
(cd -- "$repair_source" && sha256sum -c SHA256SUMS)
[[ -f "$repair_source/repair-system.jar" && -f "$repair_source/frontend/index.html" ]] || exit 1
repair_previous=$(readlink -f /opt/repair/current)
repair_version=$(date -u +%Y%m%dT%H%M%SZ)
repair_destination="/opt/repair/releases/$repair_version"
[[ ! -e "$repair_destination" && ! -e /opt/repair/current.next && ! -L /opt/repair/current.next ]] || { echo '已有同名发布路径，停止'; exit 1; }
bash /opt/repair/tools/backup.sh
install -d -m 0755 "$repair_destination" "$repair_destination/frontend"
install -m 0644 "$repair_source/repair-system.jar" "$repair_destination/repair-system.jar"
cp -a -- "$repair_source/frontend/." "$repair_destination/frontend/"
chown -R root:root "$repair_destination"
find "$repair_destination/frontend" -type d -exec chmod 0755 {} +
find "$repair_destination/frontend" -type f -exec chmod 0644 {} +
printf '%s\n' "$repair_previous" > /etc/repair/previous-release
systemctl stop repair
ln -s -- "$repair_destination" /opt/repair/current.next
mv -Tf -- /opt/repair/current.next /opt/repair/current
systemctl start repair
repair_ready=false
for repair_attempt in {1..45}; do
    if curl --noproxy '*' --fail --silent --max-time 2 http://127.0.0.1:8080/actuator/health | grep -q '"UP"'; then repair_ready=true; break; fi
    sleep 2
done
[[ "$repair_ready" == true ]] || { echo "新版本未就绪，请检查 journalctl -u repair；旧程序保留于 $repair_previous，不要重跑初始化。"; exit 1; }
for repair_tool in enable-ip-test.sh enable-https.sh prepare-acme.sh backup.sh upgrade.sh; do
    install -m 0750 "$repair_source/deploy/ubuntu22/$repair_tool" "/opt/repair/tools/$repair_tool"
done
for repair_template in nginx-ip.conf.example nginx.conf.example; do
    install -m 0644 "$repair_source/deploy/ubuntu22/$repair_template" "/opt/repair/tools/$repair_template"
done
echo '前后端已更新，账号、权限、密钥和图片保持原配置。请刷新浏览器。'
echo '新注册入口需要有效 SMTP 配置；请按手册检查邮箱验证码投递。'
