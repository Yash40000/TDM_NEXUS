# Move this TDM Nexus workspace to another Windows laptop

The private `Yash40000/yash` repository contains source code, setup scripts and an **encrypted** snapshot under `portable-state/`. The snapshot contains the saved metadata database (architectures, flows, requests, approvals, run history), the local PostgreSQL demo databases, fictional H2 demo files, file vault, and generated BDD output. It is a point-in-time copy, not continuous synchronization. Changes made after the snapshot require a new export and push.

The 32-byte recovery key is deliberately **not in Git**. The encrypted snapshot contains database credentials and the original masking/capsule secrets, so putting the key beside it would expose them to anyone with repository access. Copy `config/portable-recovery-key.txt` privately to the other laptop (USB or password manager). Keep the original; a different key cannot open the snapshot.

External Oracle, MySQL, DB2, Guidewire and hosted AI services are not copied. Saved connection metadata may still point at this laptop or a test server; reconnect and validate those separately. Session-only AI API keys must be entered again. The local PostgreSQL databases named in the manifest and the three fictional H2 files **are** copied. Do not represent this snapshot as an external production database backup.

## On the other laptop

1. Install Git with Git LFS, PowerShell 7, PostgreSQL 17, Java 21 JDK, Maven 3.9, and Node.js compatible with the checked-in Next.js version. Install PostgreSQL on **port 5433** with a `postgres` administrator account. Keep the original repository private.
2. In PowerShell 7:

   ```powershell
   git clone https://github.com/Yash40000/yash.git C:\TDM-Nexus
   cd C:\TDM-Nexus
   git lfs install
   git lfs pull
   git status --short
   ```

   GitHub's **Download ZIP** may contain an LFS pointer rather than the state file; use `git clone` and `git lfs pull`.
3. Privately copy the original `portable-recovery-key.txt` into `C:\TDM-Nexus\config\portable-recovery-key.txt`. Do not commit or send it in chat.
4. Verify the encrypted snapshot before making changes:

   ```powershell
   pwsh -NoProfile -File .\scripts\portable\restore-workspace.ps1
   ```

5. On a **new, empty** PostgreSQL 17 cluster, restore. This checks that the named databases and `forgetdm` role do not already exist and refuses to overwrite local configuration or demo files. It prompts for the new laptop's `postgres` admin password; the original application secrets come from the encrypted snapshot and are rebound to this Windows account.

   ```powershell
   pwsh -NoProfile -File .\scripts\portable\restore-workspace.ps1 -Restore
   ```

   If PostgreSQL 17 is installed elsewhere, add `-PgBin 'C:\path\to\PostgreSQL\17\bin'`. If a restore fails after creating a database, inspect and resolve that partial restore before retrying; do not bypass the preflight by deleting databases blindly.
6. Build and start. Run the backend and frontend in **separate** terminals:

   ```powershell
   # Terminal 1, at C:\TDM-Nexus
   mvn -DskipTests package
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-tdm-nexus-windows.ps1
   ```

   ```powershell
   # Terminal 2, at C:\TDM-Nexus
   cd .\frontend
   npm ci
   npm run dev
   ```

   Open `http://localhost:3000`. Backend API is `http://localhost:8088`; management health is `http://localhost:8090/actuator/health`. Confirm the saved Entity Architecture, Self Service requests, API and agent flows, and Kemper demo records before presenting them. For durable frontend serving, run `npm run build` then `npm run start` instead of `npm run dev`.

## Refresh the snapshot from the original laptop

The exporter accepts the configured local PostgreSQL installation and has a hard preflight requiring the backend to be stopped while it copies H2 files. Stop **only the verified TDM Nexus backend**, keep PostgreSQL running, then:

```powershell
pwsh -NoProfile -File .\scripts\portable\export-workspace.ps1 `
  -Bundle portable-state/tdm-nexus-workspace-YYYYMMDD.enc `
  -DatabaseNames forgetdm,sourcedb,targetdb,pii_discovery,sourcedb1,testers,forgetdm_findfill_acceptance_20261115,forgetdm_portable_findfill_20261115,scenara_guidewire_acceptance
git add .gitattributes portable-state/tdm-nexus-workspace-YYYYMMDD.enc
git commit -m "Refresh portable demo state"
git push yash main
```

Start the backend again with `scripts/start-tdm-nexus-windows.ps1 -Detached`, then verify health. Do not rotate the recovery key unless you transfer the new key too. The exporter refuses to overwrite an existing encrypted bundle. Update the default `-Bundle` in the restore command to select a newer snapshot.

The source repository excludes build caches, dependency downloads, local logs, plain database dumps and raw credentials. Restore recreates local DPAPI-protected runtime settings for the new Windows user. The encrypted snapshot is a point-in-time recovery artifact; retain a second independent backup outside Git for disaster recovery.
