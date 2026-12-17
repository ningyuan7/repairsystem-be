#!/usr/bin/env bash
set -Eeuo pipefail
umask 022
[[ $EUID -eq 0 ]] || { echo '请使用 sudo 执行'; exit 1; }
install -d -m 0755 /var/www/repair-acme
python3 - <<'PY'
from pathlib import Path
domain = Path('/etc/repair/site-domain').read_text().strip()
available = Path('/etc/nginx/sites-available/repair-acme')
enabled = Path('/etc/nginx/sites-enabled/repair-acme')
if Path('/etc/nginx/sites-enabled/repair').exists() or available.exists() or enabled.exists() or enabled.is_symlink():
    raise SystemExit('已有相关站点配置，停止，请先核查')
available.write_text('server {\n'
    '    listen 80;\n'
    f'    server_name {domain};\n'
    '    access_log off;\n'
    '    location ^~ /.well-known/acme-challenge/ { root /var/www/repair-acme; }\n'
    '    location / { return 503; }\n'
    '}\n')
available.chmod(0o644)
enabled.symlink_to(available)
PY
nginx -t
systemctl reload nginx
echo '已加载证书验证入口；普通页面暂返回 503，继续按手册申请证书。'
