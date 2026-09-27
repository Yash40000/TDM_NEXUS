#!/usr/bin/env bash
# Run ONLY on a trusted private Linux Docker build host, never on a customer server.
set -Eeuo pipefail
umask 077
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
VERSION=${1:-}
PLATFORM=${2:-linux/amd64}
[[ $# -ge 1 && $# -le 2 && $VERSION =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[a-z0-9.-]+)?$ ]] \
  || die 'Usage: bash scripts/release/build-linux.sh 1.0.0 [linux/amd64|linux/arm64]'
case "$PLATFORM" in linux/amd64|linux/arm64) ;; *) die 'Only Linux amd64/arm64 release targets are supported.';; esac
[[ $(uname -s) == Linux ]] || die 'Use a private Linux Docker build host (or a suitably configured Linux VM).'
for tool in docker python3 tar sha256sum git; do command -v "$tool" >/dev/null || die "Missing build prerequisite: $tool"; done
[[ $(docker info --format '{{.OSType}}') == linux ]] || die 'A running Linux Docker daemon is required.'
ARCH=${PLATFORM#linux/}
NAME="scenara-linux-$VERSION-$ARCH"
OUTPUT="$ROOT/dist-linux"
mkdir -p "$OUTPUT"
[[ ! -e "$OUTPUT/$NAME.tar.gz" && ! -e "$OUTPUT/$NAME" ]] || die 'Release already exists. Use a new version; releases are immutable.'
# Staging is never published on failure, and is deliberately retained for diagnostics.
STAGE=$(mktemp -d "$OUTPUT/.building-$NAME.XXXXXX")
PACKAGE="$STAGE/$NAME"
mkdir "$PACKAGE"
API="scenara/api:$VERSION-$ARCH"
CONSOLE="scenara/console:$VERSION-$ARCH"
DB="scenara/postgres:$VERSION-$ARCH"
GATEWAY="scenara/gateway:$VERSION-$ARCH"
for ref in "$API" "$CONSOLE" "$DB" "$GATEWAY"; do
  if docker image inspect "$ref" >/dev/null 2>&1; then die "Image tag already exists: $ref. Choose a fresh release version."; fi
done
printf 'Building %s from private workspace %s\n' "$NAME" "$ROOT"
if [[ -n $(git -C "$ROOT" status --porcelain) ]]; then
  printf 'NOTE: includes the current uncommitted workspace; does not alter or commit it.\n'
fi
docker build --pull --platform "$PLATFORM" -f "$ROOT/deploy/linux/api.Dockerfile" -t "$API" "$ROOT"
docker build --pull --platform "$PLATFORM" --build-arg FORGETDM_API_BASE=http://forgetdm:8088 \
  -f "$ROOT/frontend/Dockerfile" -t "$CONSOLE" "$ROOT/frontend"
docker pull --platform "$PLATFORM" postgres:17
docker pull --platform "$PLATFORM" caddy:2
docker tag postgres:17 "$DB"
docker tag caddy:2 "$GATEWAY"

# Export stopped runtime containers, not build-stage images/caches or the source context.
cid=''
cleanup() {
  local result=$?
  if [[ -n $cid ]]; then docker container rm "$cid" >/dev/null || true; fi
  if ((result)); then printf 'Release NOT published. Private staging retained: %s\n' "$STAGE" >&2; fi
  exit "$result"
}
trap cleanup EXIT
for ref in "$API" "$CONSOLE"; do
  cid=$(docker create "$ref")
  docker export --output "$STAGE/runtime.tar" "$cid"
  python3 "$ROOT/scripts/release/audit-runtime.py" "$STAGE/runtime.tar"
  docker container rm "$cid" >/dev/null
  cid=''
done
for ref in "$API" "$CONSOLE" "$DB" "$GATEWAY"; do
  [[ $(docker image inspect --format '{{.Os}}/{{.Architecture}}' "$ref") == "$PLATFORM" ]] || die "Wrong platform for $ref"
  printf '%s %s\n' "$ref" "$(docker image inspect --format '{{.Id}}' "$ref")" >> "$PACKAGE/images.lock"
done
printf '%s\n' "SCENARA_VERSION=$VERSION" "SCENARA_PLATFORM=$PLATFORM" \
  "SCENARA_API_IMAGE=$API" "SCENARA_CONSOLE_IMAGE=$CONSOLE" \
  "SCENARA_DB_IMAGE=$DB" "SCENARA_GATEWAY_IMAGE=$GATEWAY" > "$PACKAGE/release.env"
cp "$ROOT/deploy/linux/scenara.sh" "$ROOT/deploy/linux/compose.yaml" "$ROOT/deploy/linux/Caddyfile" "$PACKAGE/"
cp "$ROOT/docs/INSTALL_LINUX.md" "$PACKAGE/INSTALL.md"
printf '%s\n' "Scenara $VERSION ($PLATFORM)" \
  "Built UTC: $(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  "Source base revision: $(git -C "$ROOT" rev-parse HEAD) (current workspace, possibly modified)" \
  'Includes runtime images only; no Git repository, developer environment or build contexts.' \
  'Java bytecode, shipped resources and browser/server JavaScript remain inspectable.' \
  'Generated-test templates and database migrations are intentional runtime resources.' \
  'Checksums are integrity checks, not a digital publisher signature or license.' \
  'Third-party libraries retain upstream notices. Review redistribution terms before delivery.' \
  'Acceptance required: clean install, login, reboot, backup/restore, upgrade on target Linux.' \
  'Native Oracle/PostgreSQL ZFS execution is NOT enabled or qualified by this installer.' > "$PACKAGE/RELEASE-NOTES.txt"
docker image save --output "$PACKAGE/images.tar" "$API" "$CONSOLE" "$DB" "$GATEWAY"
[[ -s "$PACKAGE/images.tar" ]] || die 'Docker produced an empty image archive.'
chmod 755 "$PACKAGE/scenara.sh"
(cd "$PACKAGE" && sha256sum scenara.sh compose.yaml Caddyfile INSTALL.md RELEASE-NOTES.txt release.env images.lock images.tar > SHA256SUMS)
bash "$PACKAGE/scenara.sh" verify
# Exact allowlist: adding a file in the repository cannot silently add it to the release.
tar -C "$STAGE" -czf "$STAGE/$NAME.tar.gz" \
  "$NAME/scenara.sh" "$NAME/compose.yaml" "$NAME/Caddyfile" "$NAME/INSTALL.md" \
  "$NAME/RELEASE-NOTES.txt" "$NAME/release.env" "$NAME/images.lock" "$NAME/images.tar" "$NAME/SHA256SUMS"
mv "$PACKAGE" "$OUTPUT/$NAME"
mv "$STAGE/$NAME.tar.gz" "$OUTPUT/$NAME.tar.gz"
(cd "$OUTPUT" && sha256sum "$NAME.tar.gz" > "$NAME.tar.gz.sha256")
printf '\nRelease: %s/%s.tar.gz\nChecksum: %s/%s.tar.gz.sha256\n' "$OUTPUT" "$NAME" "$OUTPUT" "$NAME"
printf 'Deliver those two files only. Never deliver the workspace or .building-* directories.\n'
