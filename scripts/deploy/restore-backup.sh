#!/usr/bin/env sh
# Restores a metadata backup into the running stack (replaces current rules, runs and audit data).
#   scripts/deploy/restore-backup.sh backups/forgetdm-20260928-0200.dump
set -eu
dump=${1:?Usage: restore-backup.sh <path to .dump>}
cd "$(dirname "$0")/../.."
compose="docker compose -f docker-compose.prod.yml"

$compose stop forgetdm
$compose cp "$dump" forgetdm-db:/tmp/restore.dump
$compose exec -T forgetdm-db sh -c 'pg_restore -U "$POSTGRES_USER" -d forgetdm --clean --if-exists --no-owner /tmp/restore.dump; rm -f /tmp/restore.dump'
$compose start forgetdm
echo "Restored $dump"
