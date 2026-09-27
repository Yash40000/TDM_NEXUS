#!/usr/bin/env sh
# Creates the .env file for docker-compose.prod.yml with random secrets.
#
#   scripts/deploy/init-env.sh "scenara-box, 192.168.1.50, localhost"
#
# To keep masked values identical to another install, export its secrets first:
#   MASKING_SECRET=... CAPSULE_SECRET=... scripts/deploy/init-env.sh
#
# Refuses to overwrite an existing .env (new secrets would change every masked value) unless FORCE=1.
set -eu

root=$(cd "$(dirname "$0")/../.." && pwd)
env_file="$root/.env"

if [ -f "$env_file" ] && [ "${FORCE:-0}" != "1" ]; then
  echo ".env already exists at $env_file - leaving it unchanged."
  echo "Set FORCE=1 only if you really want new secrets (existing masked values will no longer match)."
  exit 1
fi

secret() { od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'; }

hosts=${1:-"$(hostname | tr 'A-Z' 'a-z'), localhost"}
masking=${MASKING_SECRET:-$(secret 32)}
capsule=${CAPSULE_SECRET:-$(secret 32)}
db_pass=$(secret 24)
admin_pass=$(secret 12)

sed -e "s|^SCENARA_HOST=.*|SCENARA_HOST=$hosts|" \
    -e "s|^FORGETDM_DB_PASS=.*|FORGETDM_DB_PASS=$db_pass|" \
    -e "s|^FORGETDM_MASKING_SECRET=.*|FORGETDM_MASKING_SECRET=$masking|" \
    -e "s|^FORGETDM_CAPSULE_SECRET=.*|FORGETDM_CAPSULE_SECRET=$capsule|" \
    -e "s|^FORGETDM_ADMIN_PASSWORD=.*|FORGETDM_ADMIN_PASSWORD=$admin_pass|" \
    "$root/.env.example" > "$env_file"
chmod 600 "$env_file"

echo "Wrote $env_file"
echo "  Host names : $hosts"
echo "  Admin login: admin / $admin_pass   (change it after the first login)"
echo
echo "Keep a copy of .env in a safe place (password manager or vault)."
echo "Next: docker compose -f docker-compose.prod.yml up -d --build"
