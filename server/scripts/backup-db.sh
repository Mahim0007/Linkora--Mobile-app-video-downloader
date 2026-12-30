#!/usr/bin/env bash
# Daily Linkora database backup with 14-day retention.
# Works for the Docker Compose Postgres (default) or a local SQLite file.
#
# Install (on the VM, from the server/ directory):
#   chmod +x scripts/backup-db.sh
#   crontab -e   ->   15 3 * * *  cd /path/to/linkora/server && ./scripts/backup-db.sh >> backups/backup.log 2>&1
#
# Then copy backups/ off the VM regularly (e.g. rclone to Cloudflare R2 /
# Google Drive) — a backup on the same disk does not survive disk loss.
# Test a restore at least once: gunzip + psql, or sqlite3 .restore.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p backups
stamp="$(date +%Y%m%d-%H%M%S)"
out="backups/linkora-db-${stamp}.sql.gz"

if docker compose ps --status running postgres >/dev/null 2>&1 \
   && docker compose exec -T postgres pg_isready -U linkora >/dev/null 2>&1; then
  docker compose exec -T postgres pg_dump -U linkora -d linkora | gzip > "$out"
elif [ -f "${LINKORA_SQLITE_PATH:-linkora.db}" ]; then
  # SQLite online backup (safe while the app is running).
  sqlite3 "${LINKORA_SQLITE_PATH:-linkora.db}" ".backup 'backups/.tmp.db'"
  gzip -c backups/.tmp.db > "backups/linkora-db-${stamp}.db.gz"
  rm -f backups/.tmp.db
  out="backups/linkora-db-${stamp}.db.gz"
else
  echo "No running Postgres and no SQLite file found; nothing backed up." >&2
  exit 1
fi

chmod 600 "$out"
# Keep the newest 14 daily backups.
ls -1t backups/linkora-db-* 2>/dev/null | tail -n +15 | xargs -r rm -f
echo "backup ok: $out ($(du -h "$out" | cut -f1))"
