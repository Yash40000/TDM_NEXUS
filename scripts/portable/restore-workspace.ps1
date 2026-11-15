param(
    [string]$Bundle = 'portable-state/tdm-nexus-workspace-20261115.enc',
    [string]$KeyFile = 'config/portable-recovery-key.txt',
    [string]$PgBin = 'C:\Program Files\PostgreSQL\17\bin',
    [int]$PgPort = 5433,
    [switch]$Restore
)

$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'PowerShell 7 or later is required.' }
Import-Module (Join-Path $PSScriptRoot 'StateCrypto.psm1') -Force
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$bundlePath = [IO.Path]::GetFullPath($(if ([IO.Path]::IsPathRooted($Bundle)) { $Bundle } else { Join-Path $root $Bundle }))
$keyPath = [IO.Path]::GetFullPath($(if ([IO.Path]::IsPathRooted($KeyFile)) { $KeyFile } else { Join-Path $root $KeyFile }))
if (!(Test-Path -LiteralPath $bundlePath -PathType Leaf)) { throw "Bundle missing. Run git lfs pull: $bundlePath" }
$key = Read-StateKey $keyPath
$work = Join-Path $root 'target\portable-state'
[IO.Directory]::CreateDirectory($work) | Out-Null
$stage = Join-Path $work ('restore-' + [guid]::NewGuid().ToString('N'))
$zip = Join-Path $work ('restore-' + [guid]::NewGuid().ToString('N') + '.zip')
function Clear-Temporary([string]$Path) {
    $full = [IO.Path]::GetFullPath($Path)
    $allowed = [IO.Path]::GetFullPath($work).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    if (!$full.StartsWith($allowed, [StringComparison]::OrdinalIgnoreCase)) { throw 'Unsafe temporary path.' }
    if (Test-Path -LiteralPath $full) { Remove-Item -LiteralPath $full -Recurse -Force }
}
function Reveal([string]$value) {
    $secure = ConvertTo-SecureString $value
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}
function Sql-Literal([string]$value) { return "'" + $value.Replace("'", "''") + "'" }

try {
    Unprotect-StateFile $bundlePath $zip $key
    Add-Type -AssemblyName System.IO.Compression.ZipFile
    $archive = [IO.Compression.ZipFile]::OpenRead($zip)
    try {
        foreach ($entry in $archive.Entries) {
            $name = $entry.FullName.Replace('\', '/')
            if ($name.StartsWith('/') -or $name -match '(^|/)\.\.(/|$)' -or $name -match '^[A-Za-z]:') {
                throw "Unsafe archive path: $name"
            }
        }
        [IO.Compression.ZipFile]::ExtractToDirectory($zip, $stage, $false)
    } finally { $archive.Dispose() }
    $manifestPath = Join-Path $stage 'manifest.json'
    if (!(Test-Path -LiteralPath $manifestPath)) { throw 'Bundle manifest missing.' }
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    if ($manifest.format -ne 1 -or $manifest.controlDatabase -notmatch '^[a-z][a-z0-9_]{0,62}$' -or
        $manifest.databaseUser -notmatch '^[a-z][a-z0-9_]{0,62}$') { throw 'Unsupported bundle manifest.' }
    $expected = @{}
    foreach ($item in $manifest.files) {
        $path = [string]$item.path
        if ($path -notmatch '^(postgres|config|data|runtime)/[a-zA-Z0-9_./-]+$' -or
            $path -match '(^|/)\.\.(/|$)' -or $expected.ContainsKey($path)) { throw "Invalid manifest path: $path" }
        $file = Join-Path $stage $path
        if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Bundle file missing: $path" }
        $actual = Get-Item -LiteralPath $file
        if ($actual.Length -ne [long]$item.bytes -or
            (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant() -ne [string]$item.sha256) {
            throw "Bundle integrity check failed: $path"
        }
        $expected[$path] = $true
    }
    $actualFiles = @(Get-ChildItem -LiteralPath $stage -Recurse -File | Where-Object {
        [IO.Path]::GetRelativePath($stage, $_.FullName).Replace('\', '/') -ne 'manifest.json'
    })
    if ($actualFiles.Count -ne $expected.Count) { throw 'Unexpected file count in portable bundle.' }
    foreach ($name in $manifest.databaseNames) {
        if ([string]$name -notmatch '^[a-z][a-z0-9_]{0,62}$' -or
            !(Test-Path -LiteralPath (Join-Path $stage "postgres/$name.dump"))) {
            throw "Missing or invalid database dump: $name"
        }
    }
    Write-Host "Verified encrypted state: $($manifest.databaseNames.Count) PostgreSQL databases, $($expected.Count) files."
    Write-Host "Source commit: $($manifest.sourceCommit)"
    if (!$Restore) {
        Write-Host 'Verification complete. Add -Restore on a clean laptop after installing PostgreSQL 17 on the original port.'
        return
    }
    if ($PgPort -ne [int]$manifest.sourcePostgresPort) {
        throw "Install PostgreSQL on port $($manifest.sourcePostgresPort), or update saved connection URLs after restore."
    }
    if (Get-NetTCPConnection -State Listen -LocalPort 8088 -ErrorAction SilentlyContinue) {
        throw 'Stop the backend before restoring the workspace.'
    }
    foreach ($path in @('config/runtime.local.json','config/runtime.secrets.clixml')) {
        if (Test-Path -LiteralPath (Join-Path $root $path)) { throw "Refusing to overwrite: $path" }
    }
    foreach ($item in $manifest.files | Where-Object { $_.path -like 'data/*' }) {
        if (Test-Path -LiteralPath (Join-Path $root $item.path)) { throw "Refusing to overwrite: $($item.path)" }
    }
    $psql = Join-Path $PgBin 'psql.exe'
    $pgRestore = Join-Path $PgBin 'pg_restore.exe'
    foreach ($tool in @($psql, $pgRestore)) { if (!(Test-Path -LiteralPath $tool)) { throw "PostgreSQL 17 tool missing: $tool" } }
    if (!(Get-NetTCPConnection -State Listen -LocalPort $PgPort -ErrorAction SilentlyContinue)) {
        throw "PostgreSQL is not listening on port $PgPort."
    }
    $adminPassword = Reveal (ConvertFrom-SecureString (Read-Host 'Local PostgreSQL postgres password' -AsSecureString))
    $env:PGPASSWORD = $adminPassword
    $role = (& $psql -h localhost -p $PgPort -U postgres -d postgres -At -v ON_ERROR_STOP=1 -c "SELECT rolname FROM pg_roles WHERE rolname = '$($manifest.databaseUser)'" | Out-String).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Cannot connect to PostgreSQL as postgres.' }
    if ($role) { throw "Role $role already exists; use a clean PostgreSQL instance or restore manually." }
    $names = @($manifest.databaseNames | ForEach-Object { "'$_'" }) -join ','
    $existing = (& $psql -h localhost -p $PgPort -U postgres -d postgres -At -v ON_ERROR_STOP=1 -c "SELECT datname FROM pg_database WHERE datname IN ($names)" | Out-String).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect target PostgreSQL databases.' }
    if ($existing) { throw "Refusing to overwrite existing database(s): $existing" }
    $secrets = Get-Content -LiteralPath (Join-Path $stage 'config/secrets.json') -Raw | ConvertFrom-Json
    $dbPassword = [string]$secrets.databasePassword
    $setupSql = Join-Path $stage 'setup.sql'
    $sql = "CREATE ROLE `"$($manifest.databaseUser)`" LOGIN PASSWORD $(Sql-Literal $dbPassword);`n"
    foreach ($name in $manifest.databaseNames) {
        $sql += "CREATE DATABASE `"$name`" OWNER `"$($manifest.databaseUser)`";`n"
    }
    [IO.File]::WriteAllText($setupSql, $sql, [Text.UTF8Encoding]::new($false))
    & $psql -h localhost -p $PgPort -U postgres -d postgres -v ON_ERROR_STOP=1 -f $setupSql | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the empty databases. Resolve the PostgreSQL error before retrying.' }
    Remove-Item -LiteralPath $setupSql -Force
    $env:PGPASSWORD = $dbPassword
    foreach ($name in $manifest.databaseNames) {
        Write-Host "Restoring database $name..."
        & $pgRestore -h localhost -p $PgPort -U $manifest.databaseUser -d $name --no-owner --no-acl --exit-on-error (Join-Path $stage "postgres/$name.dump")
        if ($LASTEXITCODE -ne 0) { throw "Database $name did not restore completely. Inspect it before retrying." }
    }
    $oldRoot = [string]$manifest.sourceRoot
    $newRoot = $root.Replace('\', '/')
    $rebaseSql = "UPDATE data_sources SET jdbc_url = REPLACE(jdbc_url, $(Sql-Literal $oldRoot), $(Sql-Literal $newRoot)) WHERE jdbc_url LIKE $(Sql-Literal ('%' + $oldRoot + '%'));"
    & $psql -h localhost -p $PgPort -U $manifest.databaseUser -d $manifest.controlDatabase -v ON_ERROR_STOP=1 -c $rebaseSql | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Database restored, but local demo H2 paths were not rebased.' }
    foreach ($item in $manifest.files | Where-Object { $_.path -like 'data/*' }) {
        $destination = Join-Path $root $item.path
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination)) | Out-Null
        Copy-Item -LiteralPath (Join-Path $stage $item.path) -Destination $destination
    }
    foreach ($item in $manifest.files | Where-Object { $_.path -like 'runtime/*' }) {
        $tail = [string]$item.path
        if ($tail.StartsWith('runtime/bdd-outputs/')) {
            $relative = 'integrations/tdm-nexus-mcp/bdd-agent/outputs/' + $tail.Substring(20)
            $destination = Join-Path $root $relative
        } else { $destination = Join-Path $env:TEMP $tail.Substring(8) }
        if (Test-Path -LiteralPath $destination) { throw "Refusing to overwrite runtime file: $destination" }
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination)) | Out-Null
        Copy-Item -LiteralPath (Join-Path $stage $tail) -Destination $destination
    }
    $settings = [ordered]@{ databaseUrl = "jdbc:postgresql://localhost:$PgPort/$($manifest.controlDatabase)";
        databaseUser = $manifest.databaseUser; port = 8088; profile = '';
        architectureApiDemoEnabled = [bool]$manifest.architectureApiDemoEnabled }
    $settings | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $root 'config/runtime.local.json') -Encoding utf8
    function Protect-Local([string]$value) {
        return ConvertFrom-SecureString (ConvertTo-SecureString $value -AsPlainText -Force)
    }
    @{ dbPassword = Protect-Local $dbPassword; maskingSecret = Protect-Local ([string]$secrets.maskingSecret);
        capsuleSecret = Protect-Local ([string]$secrets.capsuleSecret) } |
        Export-Clixml -LiteralPath (Join-Path $root 'config/runtime.secrets.clixml')
    Write-Host 'State restored. Build the backend and frontend, then start them using the migration guide.'
} finally {
    Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
    $adminPassword = $null; $dbPassword = $null; $secrets = $null; $key = $null
    Clear-Temporary $stage
    Clear-Temporary $zip
}
