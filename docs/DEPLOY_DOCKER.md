# Installing Scenara on another machine with Docker

For a customer/server installation **without the source repository**, use
[the Linux runtime installer](INSTALL_LINUX.md) and
[the private release builder](BUILD_LINUX_RELEASE.md). The guide below is the
older **source-based** deployment for trusted development/internal installations.

This sets up Scenara on one machine (a laptop, a workstation or a small Windows or Linux server) so
other people can use it over HTTPS. It is not the demo setup: secrets are generated, only HTTPS is
exposed, and the metadata database is backed up every day.

`docker-compose.yml` is still the demo (sample bank databases, fixed passwords). This guide uses
`docker-compose.prod.yml`.

## What runs

| Container | What it does | Reachable from |
|---|---|---|
| `gateway` (Caddy 2) | HTTPS on 443 (80 redirects). Sends `/api/*` to the API and everything else to the console | the network |
| `frontend` | Next.js console, standalone Node server on 3000 | the stack only |
| `forgetdm` | Spring Boot API on 8088, health and metrics on 8090 | the stack only |
| `forgetdm-db` | PostgreSQL 17 metadata database | this machine only (127.0.0.1:55432) |
| `db-backup` | `pg_dump` once a day into `./backups`, keeps 14 days | nothing |

Data lives in Docker volumes: `scenara_db` (metadata), `scenara_files` (file vault and staging,
encrypted), `scenara_caddy_data` (certificates). Removing containers keeps them;
`docker compose down -v` deletes them.

## 1. Prepare the machine

- **Supported Windows desktop versions:** install Docker Desktop with the WSL 2 backend. Linux containers
  (the default) are required.
- **Windows Server:** Docker Desktop is not supported. Use a separately managed
  Linux VM for this Linux-container stack; this is not a native Windows installer.
- **Linux:** install Docker Engine and the Compose plugin.
- 4 CPU cores, 8 GB RAM and 20 GB free disk are a sensible minimum.
- The first build downloads from Docker Hub, Maven Central, the npm registry and Google Fonts.
  Behind a corporate proxy, set the proxy in Docker Desktop (Settings, Resources, Proxies) first.

## 2. Copy the source

Clone the repository or copy the source folder (without `node_modules`, `target` or `.next`) to the
new machine. Open a terminal in that folder.

## 3. Create `.env`

Windows (PowerShell):

```powershell
.\scripts\deploy\init-env.ps1 -HostNames "scenara-laptop, 192.168.1.50, localhost"
```

Linux or macOS:

```sh
sh scripts/deploy/init-env.sh "scenara-box, 192.168.1.50, localhost"
```

`HostNames` are the names or IP addresses people will type in the browser. The script writes random
secrets and prints the first admin password. Store a copy of `.env` in a password manager; it is
never committed (it is in `.gitignore`).

**Keep masked values the same as an existing install.** Masking is deterministic: the same input and
the same `FORGETDM_MASKING_SECRET` give the same output. If this machine must produce the same masked
keys as your current Scenara (for example to join to data masked earlier), pass the existing secrets:

```powershell
.\scripts\deploy\init-env.ps1 -MaskingSecret "<current value>" -CapsuleSecret "<current value>"
```

A new secret means new masked values. That is fine for a fresh install, but never change the secret
on a running install unless you mean to re-key everything.

## 4. Start

```sh
docker compose -f docker-compose.prod.yml up -d --build
docker compose -f docker-compose.prod.yml ps
```

The first build takes several minutes. The API is ready when `forgetdm` shows `healthy`; the gateway
starts after that. Open `https://<one of your host names>` and sign in as `admin` with the printed
password, then change it under Access Control and create named users.

## 5. Trust the certificate

Caddy issues the certificate from its own local certificate authority, so browsers warn until that
authority is trusted. Export it once:

```sh
docker compose -f docker-compose.prod.yml cp gateway:/data/caddy/pki/authorities/local/root.crt ./scenara-root-ca.crt
```

- Windows: double-click the file, Install Certificate, Local Machine, "Trusted Root Certification
  Authorities". Do the same on each user's machine, or ask IT to push it by group policy.
- Linux: copy it to `/usr/local/share/ca-certificates/` and run `update-ca-certificates`.

With a company certificate instead, see the comment at the top of `deploy/docker/Caddyfile`.

## 6. Let other people reach it

- Open inbound TCP 443 (and 80 for the redirect) in the machine's firewall. On Windows:
  `New-NetFirewallRule -DisplayName "Scenara HTTPS" -Direction Inbound -Protocol TCP -LocalPort 80,443 -Action Allow`
- A laptop's IP address changes between networks. Use its host name, or ask IT for a DNS name or a
  reserved IP, and list it in `SCENARA_HOST` (then `docker compose -f docker-compose.prod.yml up -d`).
- Set the laptop not to sleep while others use it.

## 7. Connect your databases

In Data Sources, use the database server's real host name or IP. A database running on this same
machine is `host.docker.internal`, not `localhost` (inside a container, `localhost` is the container).

## Day-to-day

| Task | Command (add `-f docker-compose.prod.yml` to each) |
|---|---|
| Stop / start | `docker compose stop` / `docker compose start` |
| API logs | `docker compose logs -f forgetdm` |
| Upgrade after pulling new source | `docker compose up -d --build` (Flyway updates the schema on start) |
| Manual backup | `docker compose exec db-backup sh -c 'pg_dump -Fc -f /backups/manual-$(date +%Y%m%d).dump'` |
| Restore a backup | `scripts/deploy/restore-backup.ps1 <file>` or `scripts/deploy/restore-backup.sh <file>` |

Copy `./backups` and `.env` off the machine regularly; a backup is useless without the `.env` that
matches it (capsules and encrypted staging are keyed from those secrets).

## Moving your current data to the new machine

On the current machine, dump the metadata database (your local PostgreSQL 17, for example on port 5433):

```sh
pg_dump -h localhost -p 5433 -U forgetdm -Fc -f forgetdm-move.dump forgetdm
```

Copy the file to the new machine, start the stack once (step 4), then run the restore script with that
file. Use the same `FORGETDM_MASKING_SECRET` and `FORGETDM_CAPSULE_SECRET` as the old install (step 3).

## Limits of this setup

- One machine: no failover. For several servers or autoscaling use `deploy/kubernetes` or
  `deploy/openshift`.
- ZFS-based virtual copies need a Linux host with ZFS and are not set up here.
- Native bulk loaders (Oracle SQL*Loader, Db2 client) are not in the API image; JDBC loading and
  PostgreSQL COPY work without them.
- Secrets sit in `.env` on disk. For central key custody, point the API at HashiCorp Vault
  (`FORGETDM_VAULT_*` settings) instead.
