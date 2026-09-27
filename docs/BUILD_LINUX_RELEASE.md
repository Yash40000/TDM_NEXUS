# Build a private Scenara Linux release

This is the **publisher's guide**, not the customer installer. Build only on a
trusted private Linux host/CI runner with your source repository. Customers get
the resulting runtime archive and checksum, never this repository. There is no
registry upload, Git commit, or push in the release command.

## Build prerequisites and command

Use a Linux Docker daemon, Bash, Python 3.9+, Git, GNU tar and sha256sum. The
build needs network access to approved Maven/npm/container registries and any
frontend build-time font endpoints. Use a machine with adequate build RAM/disk;
do not build on a small production server. The runtime platform defaults to
Linux x86-64. ARM64/cross-builds require a builder capable of that platform.

From the private repository root:

```bash
# Existing source unit/integration tests must be run as part of release approval.
python3 -m unittest discover -s scripts/release/tests -v
# Version example: choose a new immutable version for every release.
bash scripts/release/build-linux.sh 1.0.0 linux/amd64
```

From a Windows workstation, copy/clone the private repository to your private
Linux builder or use WSL2 **with an installed, reachable Linux Docker daemon**.
For a configured WSL builder, the equivalent command is:

```powershell
wsl -d Ubuntu-24.04 -- bash -lc 'cd /mnt/c/Users/ForgeTDM_V1/forgetdm-private-complete-main && bash scripts/release/build-linux.sh 1.0.0 linux/amd64'
```

Having WSL installed alone is not sufficient. The helper fails rather than
creating a supposedly complete release when Docker is unavailable.

## Output and distribution

```text
dist-linux/scenara-linux-1.0.0-amd64.tar.gz
dist-linux/scenara-linux-1.0.0-amd64.tar.gz.sha256
```

Deliver **only those two files** using an authenticated channel. The unpacked
release is retained for inspection. `.building-*` directories are private
diagnostic staging, may be large, and must never be delivered. Clean these up
deliberately after reviewing them; the builder does not broadly delete files.
Output is ignored by Git. This builder includes current uncommitted application
changes and records the base commit; it does not pretend that a dirty build is
reproducible from that commit alone. Prefer approved commits for customer releases.

The builder:

1. Produces a Java 21 runtime image from `deploy/linux/api.Dockerfile` and a
   production Next.js standalone image. No build stages/cache are exported.
2. Pulls PostgreSQL 17 and Caddy 2, tags all four images with the release version
   and architecture, and records exact image IDs. Those IDs are checked after
   loading at install time. Base tags resolve at build time, not at customer startup.
3. Inspects exported first-party runtime payloads for original source files,
   source maps, developer environment files and known private-key/token patterns.
   Intentional generated-test templates and database migrations remain usable.
   Third-party dependency sources/licenses are not stripped.
4. Bundles exactly nine allowlisted files: four runtime images in `images.tar`,
   helper, Compose file, gateway config, guide, notes, version config, image lock
   and checksums. No blanket repository ZIP, local `.env`, data or backup is copied.
5. Produces SHA-256 integrity checks for both the inner files and final archive.

The source/token inspection is a release gate, **not** an exhaustive security
scanner or dependency-license audit. Java bytecode and server/browser JavaScript
are still inspectable. Runtime resources intentionally include generated-project
templates and SQL migrations; this is not a zero-readable-code product.

## Required acceptance before customer distribution

- Run application tests and dependency/vulnerability scans; review redistribution
  terms, particularly Oracle/IBM JDBC and other bundled third-party components.
  Preserve required notices. This change does not supply a commercial license,
  SBOM/signing service, obfuscation or legal clearance.
- Test the actual built images on a clean server: install, healthy startup, HTTPS,
  admin login/change, saved entity/API/agent flow round-trip and a fictional data run.
- Reboot and verify persistence. Complete a backup and isolated recovery rehearsal.
- Upgrade an older release with real metadata; test a migration/startup failure
  and restore the matching backup. An image downgrade alone is not recovery.
- Test source-map/source/credential absence in image layers as well as final
  filesystems, and verify the exact shipped archive contents.
- Check intended production data governance, provider/connector policies, TLS,
  sizing and permissions. Native Linux/ZFS functionality needs separate acceptance.

Repository tests cover helper control flow using a fake Docker executable and
crafted image archives. They do not prove Docker builds or application health.
See [customer installation commands](INSTALL_LINUX.md). The old
`docker-compose.prod.yml` remains available for trusted source-based deployments.

## Verification recorded on 2026 10 03

- 29 release/helper tests passed on Ubuntu 24.04 under WSL, using simulated Docker
  calls and fixture images. Coverage includes the exact archive allowlist, secret
  preservation, image mismatch refusal, project collision checks, maintenance
  locking, backup failure and upgrade failure behavior.
- Bash syntax checks, YAML structural checks and targeted whitespace checks passed.
- A real build attempt stopped with `Missing build prerequisite: docker`; Docker
  is not installed in this workstation's Linux environment. No deployable image
  archive was produced here. Real image builds, clean-server installation,
  reboot, recovery and upgrade acceptance remain to be performed on a Docker host.
