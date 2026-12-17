#!/usr/bin/env bash
# First deployment only. Never use this script to update an existing installation.
set -Eeuo pipefail
umask 077
trap 'printf "\n安装在第 %s 行停止。请保留现场并查看错误，不要删除数据库或密钥重试。\n" "$LINENO" >&2' ERR
[[ $EUID -eq 0 ]] || { echo '请用 sudo bash deploy/ubuntu22/setup-first.sh 执行'; exit 1; }
repair_script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repair_package_root=$(cd -- "$repair_script_dir/../.." && pwd)
for repair_command in java mysql openssl python3 curl systemctl install sha256sum; do
    command -v "$repair_command" >/dev/null || { echo "缺少命令：$repair_command"; exit 1; }
done
repair_java_version=$(java -version 2>&1)
[[ "$repair_java_version" =~ version\ \"21[.] ]] || { echo '需要 Java 21'; exit 1; }
[[ -f "$repair_package_root/repair-system.jar" && -f "$repair_package_root/frontend/index.html" ]] || { echo '部署包不完整'; exit 1; }
[[ ! -e /etc/repair/repair.env && ! -e /opt/repair/current ]] || { echo '已有安装，停止；更新请按手册操作，不重新初始化。'; exit 1; }
[[ ! -e /etc/repair/keys/private.pem && ! -e /etc/repair/keys/public.pem ]] || { echo '已有密钥，停止，绝不覆盖。'; exit 1; }
[[ ! -e /etc/redis/repair.conf ]] || { echo '已有 repair Redis 配置，停止，请先核查。'; exit 1; }
[[ -f /etc/redis/redis.conf && -d /etc/mysql/mysql.conf.d ]] || { echo '需要 Ubuntu 官方 MySQL/Redis 软件包目录'; exit 1; }
(cd -- "$repair_package_root" && sha256sum -c SHA256SUMS)
systemctl is-active --quiet mysql
systemctl is-active --quiet redis-server
repair_table_count=$(mysql --protocol=socket --batch --skip-column-names -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='repair_system'")
[[ "$repair_table_count" == 0 ]] || { echo 'repair_system 已有数据表，停止首次安装；不会改现有数据或密码。'; exit 1; }

read -r -p '正式域名（只填域名，不含 https://、端口或路径）：' repair_domain </dev/tty
repair_domain=${repair_domain,,}
REPAIR_SETUP_DOMAIN="$repair_domain" python3 - <<'PY'
import os, re
domain = os.environ['REPAIR_SETUP_DOMAIN']
labels = domain.split('.')
if len(domain) > 253 or len(labels) < 2 or any(not re.fullmatch(r'[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?', s) for s in labels):
    raise SystemExit('域名格式错误，尚未修改业务配置')
PY
read -r -p '正式管理员邮箱：' repair_admin_email </dev/tty
[[ "$repair_admin_email" =~ ^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+[.][A-Za-z]{2,}$ ]] || { echo '邮箱格式错误'; exit 1; }
read -r -p '管理员显示姓名：' repair_admin_name </dev/tty
[[ -n "$repair_admin_name" ]] || { echo '姓名不能为空'; exit 1; }
read -r -s -p '管理员密码（至少12位，含字母和数字，输入不显示）：' repair_admin_password </dev/tty
printf '\n'
read -r -s -p '再次输入管理员密码：' repair_admin_confirmation </dev/tty
printf '\n'
[[ "$repair_admin_password" == "$repair_admin_confirmation" ]] || { echo '两次密码不同'; exit 1; }
REPAIR_SETUP_PASSWORD="$repair_admin_password" REPAIR_SETUP_NAME="$repair_admin_name" python3 - <<'PY'
import os, re
value = os.environ['REPAIR_SETUP_PASSWORD']
if len(value) < 12 or len(value.encode('utf-8')) > 72 or not re.search('[A-Za-z]', value) or not re.search('[0-9]', value):
    raise SystemExit('密码至少12位、含字母数字、UTF-8最多72字节')
if len(os.environ['REPAIR_SETUP_NAME']) > 64:
    raise SystemExit('姓名最多64字符')
PY

repair_release_id=$(date -u +%Y%m%dT%H%M%SZ)
repair_release_dir="/opt/repair/releases/$repair_release_id"
[[ ! -e "$repair_release_dir" ]] || { echo '发布目录已存在'; exit 1; }
repair_db_password=$(openssl rand -hex 24)
repair_redis_password=$(openssl rand -hex 24)
id repair >/dev/null 2>&1 || useradd --system --user-group --home-dir /var/lib/repair --shell /usr/sbin/nologin repair
install -d -m 0755 /opt/repair /opt/repair/releases
install -d -m 0750 -o root -g repair /etc/repair /etc/repair/keys
install -d -m 0700 -o repair -g repair /var/lib/repair /var/lib/repair/private
install -d -m 0700 /var/backups/repair
install -d -m 0755 "$repair_release_dir" "$repair_release_dir/frontend"
install -m 0644 "$repair_package_root/repair-system.jar" "$repair_release_dir/repair-system.jar"
cp -a -- "$repair_package_root/frontend/." "$repair_release_dir/frontend/"
chown -R root:root "$repair_release_dir"
find "$repair_release_dir/frontend" -type d -exec chmod 0755 {} +
find "$repair_release_dir/frontend" -type f -exec chmod 0644 {} +
install -d -m 0755 /opt/repair/tools
install -m 0644 "$repair_script_dir/nginx.conf.example" /opt/repair/tools/nginx.conf.example
install -m 0750 "$repair_script_dir/enable-https.sh" /opt/repair/tools/enable-https.sh
install -m 0750 "$repair_script_dir/prepare-acme.sh" /opt/repair/tools/prepare-acme.sh
install -m 0750 "$repair_script_dir/backup.sh" /opt/repair/tools/backup.sh
install -m 0750 "$repair_script_dir/enable-ip-test.sh" /opt/repair/tools/enable-ip-test.sh
install -m 0644 "$repair_script_dir/nginx-ip.conf.example" /opt/repair/tools/nginx-ip.conf.example

# This first-install guard above proved the application schema has no tables.
# Reset the previously created repair account to a new generated credential.
MYSQL_HISTFILE=/dev/null mysql --protocol=socket <<SQL
CREATE DATABASE IF NOT EXISTS repair_system CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS 'repair'@'127.0.0.1' IDENTIFIED BY '$repair_db_password';
ALTER USER 'repair'@'127.0.0.1' IDENTIFIED BY '$repair_db_password';
GRANT SELECT,INSERT,UPDATE,DELETE,CREATE,ALTER,INDEX,REFERENCES ON repair_system.* TO 'repair'@'127.0.0.1';
SQL
cat > /etc/mysql/mysql.conf.d/99-repair-budget.cnf <<'MYSQL'
[mysqld]
bind-address=127.0.0.1
innodb_buffer_pool_size=512M
max_connections=60
MYSQL
chmod 0644 /etc/mysql/mysql.conf.d/99-repair-budget.cnf
mysqld --validate-config
systemctl restart mysql
cp -a -- /etc/redis/redis.conf "/etc/redis/redis.conf.before-repair-$repair_release_id"
printf 'bind 127.0.0.1\nprotected-mode yes\nrequirepass %s\nmaxmemory 128mb\nmaxmemory-policy noeviction\nappendonly yes\n' "$repair_redis_password" > /etc/redis/repair.conf
chown root:redis /etc/redis/repair.conf
chmod 0640 /etc/redis/repair.conf
printf '\n# RepairSystem local-only instance settings\ninclude /etc/redis/repair.conf\n' >> /etc/redis/redis.conf
systemctl restart redis-server

openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out /etc/repair/keys/private.pem
openssl pkey -in /etc/repair/keys/private.pem -pubout -out /etc/repair/keys/public.pem
chown root:repair /etc/repair/keys/*.pem
chmod 0640 /etc/repair/keys/*.pem
REPAIR_SETUP_TEMPLATE="$repair_script_dir/repair.env.example" \
REPAIR_SETUP_DOMAIN="$repair_domain" REPAIR_SETUP_EMAIL="$repair_admin_email" \
REPAIR_SETUP_NAME="$repair_admin_name" REPAIR_SETUP_PASSWORD="$repair_admin_password" \
REPAIR_SETUP_DB_PASSWORD="$repair_db_password" REPAIR_SETUP_REDIS_PASSWORD="$repair_redis_password" python3 - <<'PY'
import os
from pathlib import Path
values = {
    'REPAIR_DB_PASSWORD': os.environ['REPAIR_SETUP_DB_PASSWORD'],
    'REPAIR_REDIS_PASSWORD': os.environ['REPAIR_SETUP_REDIS_PASSWORD'],
    'REPAIR_CORS_ORIGINS': 'https://' + os.environ['REPAIR_SETUP_DOMAIN'],
    'REPAIR_BOOTSTRAP_ENABLED': 'true',
    'REPAIR_BOOTSTRAP_EMAIL': os.environ['REPAIR_SETUP_EMAIL'],
    'REPAIR_BOOTSTRAP_NAME': os.environ['REPAIR_SETUP_NAME'],
    'REPAIR_BOOTSTRAP_PASSWORD': os.environ['REPAIR_SETUP_PASSWORD'],
}
def quote(value):
    return '"' + value.replace('\\', '\\\\').replace('"', '\\"') + '"'
lines = Path(os.environ['REPAIR_SETUP_TEMPLATE']).read_text().splitlines()
output = [line.split('=', 1)[0] + '=' + quote(values[line.split('=', 1)[0]])
          if '=' in line and not line.startswith('#') and line.split('=', 1)[0] in values else line for line in lines]
text = '\n'.join(output) + '\n'
if 'REPLACE_' in '\n'.join(line for line in output if not line.startswith('#')):
    raise SystemExit('仍有未填写参数，停止')
Path('/etc/repair/repair.env').write_text(text)
Path('/etc/repair/site-domain').write_text(os.environ['REPAIR_SETUP_DOMAIN'] + '\n')
Path('/etc/repair/admin-email').write_text(os.environ['REPAIR_SETUP_EMAIL'] + '\n')
PY
chmod 0600 /etc/repair/repair.env /etc/repair/site-domain /etc/repair/admin-email
unset repair_admin_password repair_admin_confirmation repair_db_password repair_redis_password
ln -s -- "$repair_release_dir" /opt/repair/current
install -m 0644 "$repair_script_dir/repair.service" /etc/systemd/system/repair.service
systemd-analyze verify /etc/systemd/system/repair.service
systemctl daemon-reload
systemctl enable --now repair
repair_wait_health() {
    local repair_attempt
    for repair_attempt in {1..45}; do
        if curl --fail --silent --max-time 2 http://127.0.0.1:8080/actuator/health | grep -q '"UP"'; then return 0; fi
        sleep 2
    done
    echo '后端未就绪，请执行 sudo journalctl -u repair -n 100 --no-pager' >&2
    return 1
}
repair_wait_health
repair_hq_count=0
for repair_attempt in {1..15}; do
    repair_hq_count=$(mysql --protocol=socket --batch --skip-column-names -e "SELECT COUNT(*) FROM repair_system.repair_members WHERE role='HQ_ADMIN' AND status='ACTIVE'")
    if [[ "$repair_hq_count" -ge 1 ]]; then break; fi
    sleep 2
done
[[ "$repair_hq_count" -ge 1 ]] || { echo '总部初始化未完成'; exit 1; }
python3 - <<'PY'
from pathlib import Path
path = Path('/etc/repair/repair.env')
lines = path.read_text().splitlines()
lines = ['REPAIR_BOOTSTRAP_ENABLED=false' if line.startswith('REPAIR_BOOTSTRAP_ENABLED=') else
         'REPAIR_BOOTSTRAP_PASSWORD=' if line.startswith('REPAIR_BOOTSTRAP_PASSWORD=') else line for line in lines]
path.write_text('\n'.join(lines) + '\n')
PY
systemctl restart repair
repair_wait_health
echo '后端首次部署完成；正式管理员已创建，初始化密码已从环境文件清除。'
echo '数据库与 Redis 密码在 /etc/repair/repair.env（仅 root 可读），不要发到聊天。'
echo '继续执行 sudo bash /opt/repair/tools/enable-ip-test.sh 服务器公网IP，即可启动前端和 API 的 IP 测试入口。'
