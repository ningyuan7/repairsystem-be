#!/usr/bin/env bash
# Consistent single-instance backup: stops only RepairSystem while collecting.
set -Eeuo pipefail
umask 077
[[ $EUID -eq 0 ]] || { echo '需要 sudo 执行'; exit 1; }
repair_backup_dir="/var/backups/repair/$(date -u +%Y%m%dT%H%M%SZ)"
[[ ! -e "$repair_backup_dir" ]] || { echo '备份目录已存在，停止'; exit 1; }
install -d -m 0700 "$repair_backup_dir"
repair_was_active=false
if systemctl is-active --quiet repair; then repair_was_active=true; fi
repair_resume() {
    local repair_status=$?
    if [[ "$repair_was_active" == true ]]; then
        systemctl start repair || { echo '备份后服务重启失败，请立即检查 repair 服务' >&2; return 1; }
    fi
    if [[ $repair_status -ne 0 ]]; then echo '备份失败，此目录不能用于恢复。' >&2; fi
    return "$repair_status"
}
trap repair_resume EXIT
if [[ "$repair_was_active" == true ]]; then systemctl stop repair; fi
mysqldump --protocol=socket --single-transaction --skip-lock-tables --no-tablespaces repair_system | gzip > "$repair_backup_dir/database.sql.gz"
tar -C /var/lib/repair -czf "$repair_backup_dir/private-files.tar.gz" private
repair_config_paths=(etc/repair etc/redis/repair.conf etc/mysql/mysql.conf.d/99-repair-budget.cnf etc/systemd/system/repair.service)
if [[ -d /etc/letsencrypt ]]; then repair_config_paths+=(etc/letsencrypt); fi
tar -C / -czf "$repair_backup_dir/private-config.tar.gz" "${repair_config_paths[@]}"
readlink -f /opt/repair/current > "$repair_backup_dir/release-path.txt"
(cd -- "$repair_backup_dir" && sha256sum database.sql.gz private-files.tar.gz private-config.tar.gz release-path.txt > SHA256SUMS)
touch "$repair_backup_dir/COMPLETE"
echo "本机备份完成：$repair_backup_dir"
echo '含数据库、图片及密钥等敏感配置；仍需加密保存到异机，并验证恢复。'
