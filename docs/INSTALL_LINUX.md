# Install Scenara on a Linux server

This guide installs an **image-only Scenara release** on one Linux server. The
server needs no Git checkout, Java development kit, Maven, npm or application
source. The release includes the API, production web console, PostgreSQL 17
metadata database and HTTPS gateway as prebuilt images.

This is a single-server deployment, not high availability or a certification of
all database adapters. Native Oracle/PostgreSQL ZFS workers are not included or
enabled. They need separately configured and qualified infrastructure.

## What you receive

Your administrator supplies these two files from the private release build:

```text
scenara-linux-1.0.0-amd64.tar.gz
scenara-linux-1.0.0-amd64.tar.gz.sha256
```

The version is an example; use the exact filenames delivered to you. An ARM64
server needs an `arm64` release. The archive contains `images.tar`, `compose.yaml`,
`scenara.sh`, this guide and integrity/version files. It does not contain the
source repository. Never install a source ZIP as a substitute for this release.

## Prepare the server

Initial qualification target: Ubuntu Server 24.04 LTS, x86-64. Other Linux
distributions and ARM64 require their own acceptance run. Allow TCP 443 to your
users and TCP 80 for HTTPS redirection. Reserve a DNS name such as
`scenara.example.internal`. Metadata PostgreSQL, API and management ports are
**not published** to the host network.

Plan initially for 4 CPU cores, 8 GB RAM and at least 40 GB free storage for
images/application files, **plus** enough for your datasets, exports, retained
releases and full backups. These are starting estimates, not load-test results.
The default container memory limits total about 6.25 GB; size and test larger
workloads before production use. Install Bash 4+, GNU coreutils/tar and util-linux.

Install Docker Engine and Docker Compose **2.24 or newer** using your distribution's
approved package-management process. Do not run unreviewed `curl | sh` installers.
Docker access is effectively administrative access to the host.

For Ubuntu, after your administrator has configured Docker's official apt
repository using [Docker's Ubuntu instructions](https://docs.docker.com/engine/install/ubuntu/):

```bash
sudo apt-get update
sudo apt-get install docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo systemctl enable --now docker
sudo docker version
sudo docker compose version
uname -m
df -h /opt /var/lib/docker
free -h
```

Docker-published ports can bypass ordinary UFW rules. Have your administrator
review the host/network firewall and Docker's firewall rules, not just UFW.
For an offline server, preinstall approved Docker packages and their dependencies
using your internal mirror or offline package process. Scenara includes its four
runtime images; it does **not** include the operating system or Docker installer.

## Install commands

Copy the two release files to the Linux server, then run from that directory.
Authenticate the download/source with your administrator before extraction.
SHA-256 checks detect corruption, not a malicious publisher.

```bash
# 1. Verify the delivered archive before extracting it.
sha256sum --check scenara-linux-1.0.0-amd64.tar.gz.sha256

# 2. Extract into a versioned directory; do not overwrite an existing release.
sudo install -d -m 755 /opt/scenara/releases
sudo tar --no-same-owner -xzf scenara-linux-1.0.0-amd64.tar.gz -C /opt/scenara/releases
cd /opt/scenara/releases/scenara-linux-1.0.0-amd64
sudo bash scenara.sh verify

# 3. Create stable, private secrets. Use the DNS name users will browse.
sudo bash scenara.sh init --host scenara.example.internal

# 4. Check prerequisites, load the bundled images, and wait for healthy services.
sudo bash scenara.sh doctor
sudo bash scenara.sh install
sudo bash scenara.sh status
```

`init` refuses to overwrite existing configuration. Settings and secrets live in
`/opt/scenara/state/config.env` (mode 600), outside the release directory. Docker
named volumes hold metadata, artifacts and gateway certificates. The private
state directory uses mode 700. Never delete it or rotate its secrets casually.

The helper never installs Docker, changes the firewall, publishes images to a
registry, starts an AI model, or modifies your existing source/target databases.
Starting the API does apply Scenara's metadata-database Flyway migrations.

Only one installation with a given `SCENARA_PROJECT` name may run on a Docker
host. The default is `scenara-linux`. Do not change that name after installation.
For a non-default state location, put `--state-dir /absolute/path` **before every
command**, including `init`, `install`, `status` and `upgrade`.

## HTTPS and first login

The default gateway issues certificates using its own local CA, which works
without internet access. Export **only the public root certificate**:

```bash
sudo bash scenara.sh certificate
# On an Ubuntu client/server where this CA should be trusted:
sudo install -m 644 /opt/scenara/state/scenara-root-ca.crt /usr/local/share/ca-certificates/scenara.crt
sudo update-ca-certificates
curl --cacert /opt/scenara/state/scenara-root-ca.crt -I https://scenara.example.internal/login
```

Client browsers on other computers also need to trust that public CA. Ask IT to
distribute it through the approved certificate policy. Never distribute Caddy's
CA private key. Do not train users to ignore TLS warnings. A company/public
certificate configuration is an administrator-reviewed release customization;
editing the immutable release's Caddyfile invalidates its checksum.

Open `https://scenara.example.internal`. Username: **admin**. Retrieve the
first-start password locally, without putting it in chat or a shared log:

```bash
sudo awk -F= '$1 == "FORGETDM_ADMIN_PASSWORD" {print $2}' /opt/scenara/state/config.env
```

Change the password in Access Control and create named user accounts. Editing
the bootstrap password in the config file does not reset an existing account.
Release defaults require provisioning approval, including admin agent approval;
hosted requirements AI is disabled. Provider keys are not shipped in the release.

## Daily commands

Run these from the **active versioned release directory**:

```bash
sudo bash scenara.sh status
sudo bash scenara.sh logs forgetdm
sudo bash scenara.sh logs frontend
sudo bash scenara.sh logs gateway
sudo bash scenara.sh stop
sudo bash scenara.sh start
```

Services use `restart: unless-stopped` and restart after host reboot when Docker
starts. Intentionally stopped services stay stopped until `start` is requested.
Logs rotate at 10 MB per file, five files per container. Logs can contain
operational/customer details: review and redact before sharing.

Register application databases through Data Sources using their actual hostname
or IP, not `localhost` (which means the API container). For a database on the
Docker host, use `host.docker.internal` and configure appropriate firewall/database
access. Installing Scenara does not import your old saved entities, flows or jobs:
those live in your previous metadata database and must be migrated separately
with their artifacts and original secrets.

## Backups

Stop or finish active jobs first and schedule a maintenance window. This command
temporarily stops the gateway, frontend and API, leaving PostgreSQL available
for a consistent `pg_dump`. It then archives persistent application files and
CA data and restarts the unchanged release:

```bash
sudo bash scenara.sh backup --maintenance
sudo ls -l /opt/scenara/state/backups
```

Each backup contains `metadata.dump`, `files.tar.gz`, `certificates.tar.gz`,
`config.env`, matching release metadata, checksums and a `COMPLETE` marker. A
failed backup has **no COMPLETE marker** and must not be used for recovery.
These archives contain secrets and customer data. Store them encrypted and copy
them securely off-host. No automatic retention deletion or backup schedule is
enabled; arrange both according to your policy. External application databases,
native/ZFS hosts and in-progress remote operations are **not** backed up here.

## Upgrade commands

Keep the old release and its images. Stop active jobs, obtain the next release,
verify/extract it into a **new directory**, and run its helper:

```bash
sha256sum --check scenara-linux-1.0.1-amd64.tar.gz.sha256
sudo tar --no-same-owner -xzf scenara-linux-1.0.1-amd64.tar.gz -C /opt/scenara/releases
cd /opt/scenara/releases/scenara-linux-1.0.1-amd64
sudo bash scenara.sh upgrade --maintenance
sudo bash scenara.sh status
```

Upgrade verifies images, makes a full backup using the old release, then starts
the new release with the same secrets/volumes. It refuses downgrades and refuses
to proceed after a failed backup. If the new API or a migration fails, it returns
failure rather than claiming success. **It does not automatically roll back**:
database migrations may already have committed. Merely starting an older image
is not a safe rollback. Restore the matching complete backup on an isolated
recovery server and verify it before routing users there.

## Recovery on a clean isolated server

Restore testing is mandatory before production. These steps are for a **new,
isolated server**, not for overwriting a live installation. Block outbound access
to application databases/APIs during recovery: restored schedules/hooks can resume
when the API starts. Use the release version recorded in the backup, not the
newest release. Back up any existing installation separately before proceeding.

1. Authenticate the backup, require `COMPLETE`, then run `sha256sum --check SHA256SUMS`
   inside its directory. Confirm the saved release/platform matches your release.
2. Copy its `config.env` into `/opt/scenara/state/config.env` with directory mode
   700 and file mode 600. **Do not run init or generate new secrets.**
3. From the matching release directory, load the image archive and define this
   local shell helper. It does not print configuration values:

```bash
sudo docker image load --input images.tar
sc_compose() {
  sudo env SCENARA_STATE_DIR=/opt/scenara/state docker compose \
    --project-name scenara-linux --project-directory "$PWD" \
    --env-file "$PWD/release.env" --env-file /opt/scenara/state/config.env \
    -f "$PWD/compose.yaml" "$@"
}
# Verify restored SCENARA_PROJECT is scenara-linux before using these commands.
# Start ONLY metadata PostgreSQL; the application must remain stopped.
sc_compose up -d --no-build --pull never --wait forgetdm-db
# Replace /secure/backup with your verified complete backup directory.
sudo cat /secure/backup/metadata.dump | sc_compose exec -T forgetdm-db \
  pg_restore -U forgetdm -d forgetdm --clean --if-exists --exit-on-error --no-owner
sudo cat /secure/backup/files.tar.gz | sc_compose run --rm --no-deps -T --user 0 \
  --entrypoint tar forgetdm -C /data -xzf -
sudo cat /secure/backup/certificates.tar.gz | sc_compose run --rm --no-deps -T \
  --entrypoint tar gateway -C /data -xzf -
# Record the matching release ONLY after all restore commands succeed.
printf '%s\n' "$PWD" | sudo tee /opt/scenara/state/active-release >/dev/null
sudo bash scenara.sh start
sudo bash scenara.sh status
```

Use a shell with `set -e -o pipefail` for recovery; stop at the first error. Restore
only trusted archives. Verify login, saved entities/flows, encrypted artifacts and
job settings before lifting network restrictions. Reconcile externally running
jobs rather than blindly replaying them. This procedure needs a real recovery
acceptance test on your infrastructure; helper unit tests are not that evidence.

## Troubleshooting and safety

- `Not a built release`: the repository template is not an installable bundle.
  Ask the publisher to run the private release builder; do not copy source instead.
- Failed checksum or image identity: stop and obtain a trusted replacement.
- Port 80/443 conflict: inspect `sudo ss -lntp`; do not kill unrelated services.
- API unhealthy: inspect `logs forgetdm`, disk space and metadata DB health. Do
  not delete the database or regenerate secrets to resolve a startup error.
- Browser certificate warning: verify DNS and install the correct public CA.
- Never use `docker compose down -v`, `docker volume prune`, or delete state to
  upgrade. These actions can permanently remove data or decryption keys.
- Docker administrators can inspect containers and secrets. Runtime packaging
  avoids shipping original application source; it does not prevent decompilation
  of Java or inspection of JavaScript. No obfuscation/licensing system is claimed.

Official references: [Docker Compose startup and wait](https://docs.docker.com/reference/cli/docker/compose/up/),
[Docker offline image export](https://docs.docker.com/reference/cli/docker/image/save/),
[Docker security](https://docs.docker.com/engine/security/),
[Caddy automatic HTTPS](https://caddyserver.com/docs/automatic-https).
