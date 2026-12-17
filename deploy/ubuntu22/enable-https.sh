#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
[[ $EUID -eq 0 ]] || { echo '请用 sudo bash /opt/repair/tools/enable-https.sh 执行'; exit 1; }
repair_domain=$(cat /etc/repair/site-domain)
[[ -f "/etc/letsencrypt/live/$repair_domain/fullchain.pem" && -f "/etc/letsencrypt/live/$repair_domain/privkey.pem" ]] || { echo '尚未取得本域名的 Certbot 证书，请先按手册申请。'; exit 1; }
[[ ! -e /etc/nginx/sites-enabled/repair && ! -L /etc/nginx/sites-enabled/repair ]] || { echo 'HTTPS 站点已存在，停止重复启用。'; exit 1; }
install -d -m 0700 /etc/repair/tls
ln -s -- "/etc/letsencrypt/live/$repair_domain/fullchain.pem" /etc/repair/tls/fullchain.pem
ln -s -- "/etc/letsencrypt/live/$repair_domain/privkey.pem" /etc/repair/tls/privkey.pem
REPAIR_SETUP_DOMAIN="$repair_domain" python3 - <<'PY'
import os
from pathlib import Path
text = Path('/opt/repair/tools/nginx.conf.example').read_text()
Path('/etc/nginx/sites-available/repair').write_text(text.replace('REPLACE_DOMAIN', os.environ['REPAIR_SETUP_DOMAIN']))
PY
chmod 0644 /etc/nginx/sites-available/repair
# Rename only this deployment's ACME symlink; never remove unrelated sites.
if [[ -L /etc/nginx/sites-enabled/repair-acme ]]; then
    mv -- /etc/nginx/sites-enabled/repair-acme /etc/nginx/sites-available/repair-acme.saved-link
fi
ln -s -- /etc/nginx/sites-available/repair /etc/nginx/sites-enabled/repair
nginx -t
cp -a -- /etc/repair/repair.env "/etc/repair/repair.env.before-https-$(date -u +%Y%m%dT%H%M%SZ)"
REPAIR_SETUP_DOMAIN="$repair_domain" python3 - <<'PY'
import os
from pathlib import Path
path = Path('/etc/repair/repair.env')
values = {'REPAIR_AUTH_COOKIE_SECURE': 'true', 'REPAIR_AUTH_COOKIE_SAME_SITE': 'Lax',
          'REPAIR_CORS_ORIGINS': 'https://' + os.environ['REPAIR_SETUP_DOMAIN']}
lines = path.read_text().splitlines()
for key, value in values.items():
    lines = [line for line in lines if not line.startswith(key + '=')]
    lines.append(key + '=' + value)
path.write_text('\n'.join(lines) + '\n')
path.chmod(0o600)
PY
systemctl restart repair
repair_ready=false
for repair_attempt in {1..45}; do
    if curl --fail --silent --max-time 2 http://127.0.0.1:8080/actuator/health | grep -q '"UP"'; then repair_ready=true; break; fi
    sleep 2
done
[[ "$repair_ready" == true ]] || { echo '后端未就绪，请检查 repair 日志'; exit 1; }
if [[ -L /etc/nginx/sites-enabled/repair-ip ]]; then
    mv -- /etc/nginx/sites-enabled/repair-ip /etc/nginx/sites-available/repair-ip.saved-link
fi
nginx -t
systemctl reload nginx
echo "HTTPS 配置已加载：https://$repair_domain"
