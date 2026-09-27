#!/usr/bin/env bash
# Customer runtime helper. Never sources configuration as executable shell code.
set -Eeuo pipefail
umask 077
RELEASE_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
STATE_DIR=/opt/scenara/state
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
note() { printf '%s\n' "$*"; }
usage() {
  cat <<'HELP'
Scenara Linux runtime helper (Bash 4+, Docker Engine, Compose >= 2.24)
  bash scenara.sh [--state-dir /absolute/path] COMMAND [OPTIONS]

  verify                        Check the release's file checksums (no Docker needed)
  init --host DNS_NAME           Generate private, stable installation secrets
  install                       Load bundled images and start; wait for healthy services
  doctor                        Check prerequisites, settings and release integrity
  status                        Show service state; does not print secrets
  logs [SERVICE]                Show last 100 lines (default: forgetdm)
  start                         Start this installed release and wait for health checks
  stop                          Stop services, preserving all volumes
  backup --maintenance          Stop application writers; back up DB, files, CA and config
  upgrade --maintenance         Back up the installed release, then start this new release
  certificate                   Export the public local-CA root to the state directory

Do not use 'down -v': it destroys your data. Stop jobs before maintenance.
Backups contain sensitive customer data and must be protected and copied off-host.
HELP
}
if [[ ${1:-} == --state-dir ]]; then STATE_DIR=${2:?Missing state directory}; shift 2; fi
COMMAND=${1:-help}; if (($#)); then shift; fi
case "$COMMAND" in help|--help|-h) usage; exit 0;; esac

verify_release() {
  [[ -f "$RELEASE_DIR/SHA256SUMS" && -f "$RELEASE_DIR/release.env" && -f "$RELEASE_DIR/images.lock" ]] \
    || die 'Not a built release. Run scripts/release/build-linux.sh privately first.'
  # Check safe manifest entries before letting sha256sum read any named paths.
  local hash name count=0
  local -A seen=()
  while read -r hash name; do
    [[ $hash =~ ^[0-9a-f]{64}$ && $name =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ ]] || die 'Invalid release checksum entry.'
    [[ -f "$RELEASE_DIR/$name" && ! -L "$RELEASE_DIR/$name" ]] || die "Missing or linked release file: $name"
    [[ ${seen[$name]:-0} == 0 ]] || die "Duplicate release checksum entry: $name"
    seen[$name]=1
    ((count+=1))
  done < "$RELEASE_DIR/SHA256SUMS"
  [[ $count == 8 ]] || die 'Incomplete release manifest.'
  for name in scenara.sh compose.yaml Caddyfile INSTALL.md RELEASE-NOTES.txt release.env images.lock images.tar; do
    [[ ${seen[$name]:-0} == 1 ]] || die "Unlisted release file: $name"
  done
  (cd "$RELEASE_DIR" && sha256sum --check --status SHA256SUMS) || die 'Release checksum verification failed.'
}
[[ $COMMAND != verify ]] || { verify_release; note 'Release files verified. Checksums detect corruption, not publisher identity.'; exit 0; }
[[ $(uname -s) == Linux ]] || die 'This installer targets Linux. Use a Linux build/server environment.'
[[ $STATE_DIR == /* ]] || die 'Use a dedicated absolute state directory, for example /opt/scenara/state.'
[[ ! -L $STATE_DIR ]] || die 'State directory must not be a symbolic link.'
STATE_DIR=$(realpath -m -- "$STATE_DIR")
case "$STATE_DIR" in /|/opt|/opt/scenara|/home|/root|/tmp|/var|/usr|/etc|"$HOME") die 'Use a dedicated state subdirectory, not a system or home directory.';; esac
[[ $STATE_DIR != "$RELEASE_DIR" && $STATE_DIR != "$RELEASE_DIR/"* ]] || die 'Keep state outside the versioned release directory.'
verify_release

# Read one literal value. Do NOT use source, eval, or export $(cat ...).
read_value() {
  local file=$1 key=$2 line value='' found=0
  while IFS= read -r line || [[ -n $line ]]; do
    if [[ $line == "$key="* ]]; then value=${line#*=}; ((found+=1)); fi
  done < "$file"
  [[ $found == 1 ]] || die "Missing or duplicate setting: $key"
  printf '%s' "$value"
}
host_valid() { [[ $1 =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ && $1 != *..* && ${#1} -le 253 ]]; }
if [[ $COMMAND == init ]]; then
  [[ $# == 2 && $1 == --host ]] || die 'Usage: init --host scenara.example.internal'
  host_valid "$2" || die 'Use one DNS name or IPv4 address, without a scheme, port or spaces.'
  [[ ! -e "$STATE_DIR/config.env" ]] || die 'Configuration already exists; it was NOT overwritten.'
  mkdir -p -- "$STATE_DIR"
  chmod 700 "$STATE_DIR"
  STATE_DIR=$(cd "$STATE_DIR" && pwd -P)
  [[ $STATE_DIR != "$RELEASE_DIR" && $STATE_DIR != "$RELEASE_DIR/"* ]] || die 'Keep state outside the versioned release directory.'
  # noclobber also prevents simultaneous init calls from replacing keys.
  secret() { od -An -N32 -tx1 /dev/urandom | tr -d ' \n'; }
  (set -o noclobber; printf '%s\n' \
    "SCENARA_HOST=$2" 'SCENARA_PROJECT=scenara-linux' \
    "FORGETDM_DB_PASS=$(secret)" "FORGETDM_MASKING_SECRET=$(secret)" \
    "FORGETDM_CAPSULE_SECRET=$(secret)" "FORGETDM_ADMIN_PASSWORD=$(secret)" > "$STATE_DIR/config.env")
  note "Created $STATE_DIR/config.env (private). Secrets were not printed."
  note 'Admin username: admin. Retrieve FORGETDM_ADMIN_PASSWORD locally from this file; change it after first login.'
  note 'Next: run install with the same --state-dir.'
  exit 0
fi
[[ -d $STATE_DIR && -f "$STATE_DIR/config.env" && ! -L "$STATE_DIR/config.env" ]] || die 'Run init first.'
STATE_DIR=$(cd "$STATE_DIR" && pwd -P)
[[ $(stat -c '%a' "$STATE_DIR/config.env") == 600 ]] || die 'config.env must have mode 600: chmod 600 config.env'
[[ $(stat -c '%a' "$STATE_DIR") == 700 ]] || die 'The state directory must have mode 700.'
HOST=$(read_value "$STATE_DIR/config.env" SCENARA_HOST)
host_valid "$HOST" || die 'Invalid SCENARA_HOST.'
PROJECT=$(read_value "$STATE_DIR/config.env" SCENARA_PROJECT)
[[ $PROJECT =~ ^scenara-[a-z0-9-]+$ ]] || die 'SCENARA_PROJECT must start with scenara- and contain lowercase letters, digits or hyphens.'
for key in FORGETDM_DB_PASS FORGETDM_MASKING_SECRET FORGETDM_CAPSULE_SECRET FORGETDM_ADMIN_PASSWORD; do
  value=$(read_value "$STATE_DIR/config.env" "$key")
  [[ $value =~ ^[0-9a-f]{64}$ ]] || die "$key must be a generated 64-character hex secret. Do not rotate keys on an existing installation."
done
unset value
command -v docker >/dev/null || die 'Install Docker Engine and the Compose plugin first; see INSTALL.md.'
[[ -z ${DOCKER_HOST:-} || $DOCKER_HOST == unix://* ]] || die 'Use a local Docker daemon, not a remote DOCKER_HOST.'
endpoint=$(docker context inspect --format '{{(index .Endpoints "docker").Host}}')
[[ $endpoint == unix://* ]] || die 'Use a local Docker context; remote engines cannot access this installation directory safely.'
[[ $(docker info --format '{{.OSType}}') == linux ]] || die 'Docker must be reachable and run Linux containers.'
compose_version=$(docker compose version --short)
compose_version=${compose_version#v}
[[ $compose_version =~ ^([0-9]+)\.([0-9]+)\. ]] || die 'Cannot determine Compose version.'
(( BASH_REMATCH[1] > 2 || (BASH_REMATCH[1] == 2 && BASH_REMATCH[2] >= 24) )) || die 'Docker Compose 2.24 or later is required.'
platform=$(read_value "$RELEASE_DIR/release.env" SCENARA_PLATFORM)
case "$(uname -m):$platform" in x86_64:linux/amd64|aarch64:linux/arm64) ;; *) die "Release architecture does not match this host: $platform";; esac

# Make supplied config authoritative, not a caller's inherited Compose or secret variables.
compose() {
  local -a clean=(env -u COMPOSE_FILE -u COMPOSE_PROFILES -u COMPOSE_PROJECT_NAME)
  local file line key
  for file in "$RELEASE_DIR/release.env" "$STATE_DIR/config.env"; do
    while IFS= read -r line || [[ -n $line ]]; do
      key=${line%%=*}
      [[ $key =~ ^[A-Z][A-Z0-9_]*$ && $line == *=* ]] && clean+=(-u "$key")
    done < "$file"
  done
  "${clean[@]}" SCENARA_STATE_DIR="$STATE_DIR" docker compose --project-name "$PROJECT" \
    --project-directory "$RELEASE_DIR" --env-file "$RELEASE_DIR/release.env" \
    --env-file "$STATE_DIR/config.env" -f "$RELEASE_DIR/compose.yaml" "$@"
}
active=''
[[ ! -f "$STATE_DIR/active-release" ]] || IFS= read -r active < "$STATE_DIR/active-release"
if [[ -n $active && $COMMAND != upgrade && $RELEASE_DIR != "$active" ]]; then
  die "Use the installed release at $active, or use upgrade --maintenance from the new release."
fi
for id in $(docker ps -aq --filter "label=com.docker.compose.project=$PROJECT"); do
  owner=$(docker inspect --format '{{index .Config.Labels "com.scenara.state-directory"}}' "$id")
  [[ $owner == "$STATE_DIR" ]] || die "Project $PROJECT is already owned by another installation."
done
compose config --quiet
load_images() {
  docker image load --input "$RELEASE_DIR/images.tar" >/dev/null
  local ref expected actual os_arch rows=0
  while read -r ref expected; do
    [[ $ref =~ ^[a-z0-9][a-z0-9./:_-]+$ && $expected =~ ^sha256:[0-9a-f]{64}$ ]] || die 'Invalid image lock.'
    actual=$(docker image inspect --format '{{.Id}}' "$ref")
    os_arch=$(docker image inspect --format '{{.Os}}/{{.Architecture}}' "$ref")
    [[ $actual == "$expected" && $os_arch == "$platform" ]] || die "Image identity/platform mismatch: $ref"
    ((rows+=1))
  done < "$RELEASE_DIR/images.lock"
  [[ $rows == 4 ]] || die 'Expected exactly four locked images.'
  # No arbitrary images may be selected by editing config.env or the release metadata.
  local images locked matched
  images=$(compose config --images)
  [[ $(printf '%s\n' "$images" | wc -l) == 4 ]] || die 'Expected four Compose images.'
  [[ $(printf '%s\n' "$images" | sort -u | wc -l) == 4 ]] || die 'Duplicate Compose images.'
  while read -r ref; do
    matched=0
    while read -r locked expected; do [[ $ref != "$locked" ]] || matched=1; done < "$RELEASE_DIR/images.lock"
    [[ $matched == 1 ]] || die "Unlocked image: $ref"
  done <<< "$images"
}
up() { compose up -d --no-build --pull never --wait --wait-timeout 360; }
lock_state() { command -v flock >/dev/null || die 'Install util-linux (flock).'; exec 9>"$STATE_DIR/operation.lock"; flock -n 9 || die 'Another installation/backup operation is running.'; }
record_release() { printf '%s\n' "$RELEASE_DIR" > "$STATE_DIR/active-release.new"; mv "$STATE_DIR/active-release.new" "$STATE_DIR/active-release"; }
resume_required=0
cleanup() {
  local result=$?
  if [[ $resume_required == 1 ]]; then
    note 'Backup interrupted; attempting to restart the unchanged release.' >&2
    up || note 'Restart failed. Inspect status and logs; no automatic data restore was attempted.' >&2
  fi
  exit "$result"
}
trap cleanup EXIT
backup() {
  local keep_stopped=$1 stamp running service
  running=$(compose ps --status running --services)
  for service in forgetdm-db forgetdm frontend gateway; do
    grep -Fxq "$service" <<< "$running" || die "Backup requires a running stack ($service is not running). Use documented recovery procedures instead."
  done
  stamp=$(date -u +%Y%m%dT%H%M%SZ)
  BACKUP_DIR="$STATE_DIR/backups/$stamp"
  mkdir -p "$STATE_DIR/backups"
  mkdir "$BACKUP_DIR" || die 'Backup directory already exists; retry later.'
  resume_required=1
  compose stop --timeout 90 gateway frontend forgetdm
  compose exec -T forgetdm-db pg_dump -U forgetdm -d forgetdm -Fc > "$BACKUP_DIR/metadata.dump"
  [[ -s "$BACKUP_DIR/metadata.dump" ]] || die 'Empty database backup.'
  compose run --rm --no-deps -T --user 0 --entrypoint tar forgetdm -C /data -czf - . > "$BACKUP_DIR/files.tar.gz"
  compose run --rm --no-deps -T --entrypoint tar gateway -C /data -czf - . > "$BACKUP_DIR/certificates.tar.gz"
  tar -tzf "$BACKUP_DIR/files.tar.gz" >/dev/null
  tar -tzf "$BACKUP_DIR/certificates.tar.gz" >/dev/null
  cp "$STATE_DIR/config.env" "$BACKUP_DIR/config.env"
  cp "$RELEASE_DIR/release.env" "$BACKUP_DIR/release.env"
  printf '%s\n' "$RELEASE_DIR" > "$BACKUP_DIR/release-directory.txt"
  (cd "$BACKUP_DIR" && sha256sum metadata.dump files.tar.gz certificates.tar.gz config.env release.env release-directory.txt > SHA256SUMS)
  printf 'Complete application-quiesced backup: %s\n' "$stamp" > "$BACKUP_DIR/COMPLETE"
  if [[ $keep_stopped == 0 ]]; then up; fi
  resume_required=0
  note "Backup complete: $BACKUP_DIR. Copy it securely off-host. External databases are NOT backed up."
}
case "$COMMAND" in
  doctor) note "Prerequisites and release checks passed for $platform. This is not a live application test.";;
  status) compose ps;;
  logs)
    [[ $# -le 1 ]] || die 'Usage: logs [forgetdm|frontend|gateway|forgetdm-db]'
    case ${1:-forgetdm} in forgetdm|frontend|gateway|forgetdm-db) compose logs --tail 100 "${1:-forgetdm}";; *) die 'Unknown service.';; esac;;
  install|start)
    [[ $# == 0 ]] || die "Unexpected arguments for $COMMAND."
    lock_state
    [[ $COMMAND != start || -n $active ]] || die 'Run install first.'
    # Do not silently attach an old orphaned database to freshly generated secrets.
    if [[ -z $active ]] && [[ -n $(docker volume ls -q --filter "label=com.docker.compose.project=$PROJECT") ]]; then
      die 'Existing project volumes found without installation state. Recover the original state/secrets; do not reinitialize.'
    fi
    load_images
    record_release
    up
    note "Scenara is healthy at https://$HOST. Trust the exported CA and change the initial admin password.";;
  stop) lock_state; compose stop --timeout 90; note 'Stopped. Persistent volumes are unchanged.';;
  backup)
    [[ $# == 1 && $1 == --maintenance ]] || die 'Backup interrupts service. Stop active jobs, then use backup --maintenance.'
    lock_state; backup 0;;
  upgrade)
    [[ $# == 1 && $1 == --maintenance ]] || die 'Upgrade interrupts service. Stop active jobs, then use upgrade --maintenance.'
    lock_state
    [[ -n $active && $active != "$RELEASE_DIR" && -f "$active/scenara.sh" ]] || die 'No different installed release found. Use install to resume the current release.'
    load_images
    new_release=$RELEASE_DIR
    new_version=$(read_value "$RELEASE_DIR/release.env" SCENARA_VERSION)
    RELEASE_DIR=$active
    verify_release
    old_version=$(read_value "$RELEASE_DIR/release.env" SCENARA_VERSION)
    [[ $new_version != "$old_version" && $(printf '%s\n' "$old_version" "$new_version" | sort -V | tail -1) == "$new_version" ]] || die 'Downgrades and same-version upgrades are refused.'
    backup 1
    RELEASE_DIR=$new_release
    record_release
    note "Starting $new_version. If migration fails, services may be unavailable. Restore the matched backup; never roll back only the image."
    up
    note "Upgrade healthy. Pre-upgrade backup: $BACKUP_DIR";;
  certificate)
    lock_state
    compose cp gateway:/data/caddy/pki/authorities/local/root.crt "$STATE_DIR/scenara-root-ca.crt"
    chmod 644 "$STATE_DIR/scenara-root-ca.crt"
    note "Public CA certificate: $STATE_DIR/scenara-root-ca.crt. Never distribute the CA private key.";;
  *) die "Unknown command: $COMMAND (use --help).";;
esac
