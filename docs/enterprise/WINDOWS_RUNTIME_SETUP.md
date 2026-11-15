# Windows backend startup

Use this when starting the packaged backend on this PC or installing it on another Windows PC. It keeps the control database password and the stable masking/capsule secrets in an ignored, Windows user-encrypted local file. AI provider API keys are separate, request-scoped credentials and are not backend startup settings.

1. Install Java 21, PostgreSQL, and the packaged `target/forgetdm-1.0.0.jar` (or build it with `mvn -DskipTests package`). Create the control database and user first. Back up existing data and retain the **original** masking and capsule secrets before moving an installation.
2. From the project directory, run:

   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\setup-tdm-nexus-windows.ps1 -DatabaseUrl 'jdbc:postgresql://localhost:5433/forgetdm' -DatabaseUser 'forgetdm' -Port 8088
   ```

   This changes execution policy for that process only. If an organization enforces signed scripts, use its approved signing process. The setup asks for the database password and the existing masking and capsule secrets without echoing them. Leave `-Profile` unset for PostgreSQL; the `demo` profile uses an in-memory H2 control database and is refused by this startup script.
   For the optional, fictional architecture/API QA demo, add `-ArchitectureApiDemo`. This sets only a local runtime toggle; it is off by default. After startup, an administrator can install the demo from **Self-Service → Find & fill QA data**. The demo uses a separate H2 file and localhost HTTP API, not a production database.
3. Start the backend in a separate terminal:

   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-tdm-nexus-windows.ps1
   ```

   For a background process, add `-Detached`. It starts a hidden Java process and writes its PID to the console; logs go to ignored `target/runtime-logs/`. Check health after startup before opening the UI.

4. Check `http://localhost:8090/actuator/health` (the default management port). For a source checkout, install and build the frontend on the new PC from a second PowerShell window:

   ```powershell
   cd .\frontend
   npm ci
   $env:FORGETDM_API_BASE = 'http://localhost:8088'
   npm run build
   npm run start
   ```

   Open `http://localhost:3000`. Set `FORGETDM_API_BASE` to the actual backend URL **before** building or starting Next.js on a separate host. The startup script binds the backend and management endpoint to localhost; use an approved reverse proxy for remote access. The backend start command remains in its own terminal.

`config/runtime.local.json` and `config/runtime.secrets.clixml` are ignored by Git. The encrypted secrets file only works for the Windows user that created it. Run setup again on another PC and enter the **same** secrets for a migrated database. Do not commit, email, or paste those secrets into chat. Setup does not generate replacement secrets for an existing database.

For an entirely new control database, choose two new stable secrets of at least 32 characters and retain them in a password manager. The existing database on this PC was configured with its verified original values; do not replace them during a move.
