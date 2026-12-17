#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
[[ $EUID -eq 0 ]] || { echo '请使用 sudo bash 执行'; exit 1; }
repair_ip=${1:-}
[[ -n "$repair_ip" ]] || { echo '用法：sudo bash enable-ip-test.sh 服务器公网IPv4'; exit 1; }
REPAIR_TEST_IP="$repair_ip" python3 - <<'PY'
import ipaddress, os
address = ipaddress.ip_address(os.environ['REPAIR_TEST_IP'])
if address.version != 4 or not address.is_global:
    raise SystemExit('请填写服务器公网IPv4地址')
PY
[[ -f /etc/repair/repair.env && -f /opt/repair/current/frontend/index.html ]] || { echo '请先完成首次安装；不会创建或重置数据库。'; exit 1; }
[[ ! -e /etc/nginx/sites-enabled/repair && ! -L /etc/nginx/sites-enabled/repair ]] || { echo '正式HTTPS站点已启用，拒绝降级为HTTP。'; exit 1; }
repair_script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
[[ -f "$repair_script_dir/nginx-ip.conf.example" ]] || { echo '缺少配套 Nginx IP 模板'; exit 1; }
repair_stamp=$(date -u +%Y%m%dT%H%M%SZ)
repair_package_root=$(cd -- "$repair_script_dir/../.." && pwd)
# Applying a new package to an already installed backend must keep its binary.
# Only matching-backend packages may refresh the bundled HTTP-compatible frontend.
if [[ -f "$repair_package_root/repair-system.jar" && -f "$repair_package_root/frontend/index.html" ]]; then
    (cd -- "$repair_package_root" && sha256sum -c SHA256SUMS)
    [[ "$(sha256sum "$repair_package_root/repair-system.jar" | cut -d ' ' -f 1)" == "$(sha256sum /opt/repair/current/repair-system.jar | cut -d ' ' -f 1)" ]] || { echo '包内后端与已安装版本不同，请按升级流程处理；没有替换程序。'; exit 1; }
    if ! diff -qr /opt/repair/current/frontend "$repair_package_root/frontend" >/dev/null; then
        repair_updated_release="/opt/repair/releases/ip-test-$repair_stamp"
        [[ ! -e "$repair_updated_release" && ! -e /opt/repair/current.ip-next && ! -L /opt/repair/current.ip-next ]] || { echo '已有同名发布路径，停止'; exit 1; }
        install -d -m 0755 "$repair_updated_release" "$repair_updated_release/frontend"
        install -m 0644 /opt/repair/current/repair-system.jar "$repair_updated_release/repair-system.jar"
        cp -a -- "$repair_package_root/frontend/." "$repair_updated_release/frontend/"
        chown -R root:root "$repair_updated_release"
        find "$repair_updated_release/frontend" -type d -exec chmod 0755 {} +
        find "$repair_updated_release/frontend" -type f -exec chmod 0644 {} +
        ln -s -- "$repair_updated_release" /opt/repair/current.ip-next
        mv -Tf -- /opt/repair/current.ip-next /opt/repair/current
    fi
    install -d -m 0755 /opt/repair/tools
    if [[ "$repair_script_dir" != /opt/repair/tools ]]; then
        for repair_tool in enable-ip-test.sh enable-https.sh prepare-acme.sh backup.sh; do
            install -m 0750 "$repair_script_dir/$repair_tool" "/opt/repair/tools/$repair_tool"
        done
        for repair_template in nginx-ip.conf.example nginx.conf.example; do
            install -m 0644 "$repair_script_dir/$repair_template" "/opt/repair/tools/$repair_template"
        done
    fi
fi
cp -a -- /etc/repair/repair.env "/etc/repair/repair.env.before-ip-$repair_stamp"
REPAIR_TEST_IP="$repair_ip" REPAIR_TEST_TEMPLATE="$repair_script_dir/nginx-ip.conf.example" python3 - <<'PY'
import os
from pathlib import Path
ip = os.environ['REPAIR_TEST_IP']
config = Path('/etc/nginx/sites-available/repair-ip')
config.write_text(Path(os.environ['REPAIR_TEST_TEMPLATE']).read_text().replace('REPLACE_IP', ip))
config.chmod(0o644)
enabled = Path('/etc/nginx/sites-enabled/repair-ip')
if enabled.is_symlink():
    if enabled.resolve() != config.resolve():
        raise SystemExit('repair-ip 已指向其他配置，停止')
elif enabled.exists():
    raise SystemExit('repair-ip 是已有普通文件，停止')
else:
    enabled.symlink_to(config)
PY
nginx -t
REPAIR_TEST_IP="$repair_ip" python3 - <<'PY'
import os
from pathlib import Path
path = Path('/etc/repair/repair.env')
values = {'REPAIR_AUTH_COOKIE_SECURE': 'false',
          'REPAIR_AUTH_COOKIE_SAME_SITE': 'Lax',
          'REPAIR_CORS_ORIGINS': 'http://' + os.environ['REPAIR_TEST_IP']}
lines = path.read_text().splitlines()
for key, value in values.items():
    lines = [line for line in lines if not line.startswith(key + '=')]
    lines.append(key + '=' + value)
path.write_text('\n'.join(lines) + '\n')
path.chmod(0o600)
Path('/etc/repair/test-ip').write_text(os.environ['REPAIR_TEST_IP'] + '\n')
PY
systemctl restart repair
repair_ready=false
for repair_attempt in {1..45}; do
    if curl --fail --silent --max-time 2 http://127.0.0.1:8080/actuator/health | grep -q '"UP"'; then repair_ready=true; break; fi
    sleep 2
done
[[ "$repair_ready" == true ]] || { echo '后端未就绪，请查看 journalctl -u repair'; exit 1; }
systemctl enable --now nginx
systemctl reload nginx
# Reload signals the master; workers may still serve the previous default site.
# Require both the exact application index and the protected API before success.
repair_expected_index=$(sha256sum /opt/repair/current/frontend/index.html | cut -d ' ' -f 1)
repair_proxy_ready=false
repair_api_status=000
for repair_attempt in {1..30}; do
    repair_page_hash=$(curl --noproxy '*' --fail --silent --max-time 3 -H "Host: $repair_ip" http://127.0.0.1/ | sha256sum | cut -d ' ' -f 1 || true)
    repair_api_status=$(curl --noproxy '*' --silent --max-time 3 --output /dev/null --write-out '%{http_code}' -H "Host: $repair_ip" http://127.0.0.1/api/v1/repair/session || true)
    if [[ "$repair_page_hash" == "$repair_expected_index" && "$repair_api_status" == 401 ]]; then repair_proxy_ready=true; break; fi
    sleep 1
done
if [[ "$repair_proxy_ready" != true ]]; then
    repair_direct_status=$(curl --noproxy '*' --silent --max-time 3 --output /dev/null --write-out '%{http_code}' http://127.0.0.1:8080/api/v1/repair/session || true)
    echo "入口尚未就绪：后端直连=$repair_direct_status，Nginx API=$repair_api_status；未登录时两者都应为401。" >&2
    echo '请查看 sudo nginx -T 和 sudo journalctl -u repair；不要重跑首次初始化。' >&2
    exit 1
fi
echo "前后端测试入口已启动：http://$repair_ip"
echo '请在腾讯云防火墙放行 TCP 80，再用浏览器打开以上地址。'
echo '当前 HTTP 仅用于测试；正式域名 HTTPS 启用脚本会恢复 Secure Cookie 并移除 IP 站点。'
