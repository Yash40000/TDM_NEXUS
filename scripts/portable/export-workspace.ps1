param(
    [Parameter(Mandatory)][string]$Bundle,
    [string[]]$DatabaseNames = @('forgetdm'),
    [string]$PgBin = 'C:\Program Files\PostgreSQL\17\bin',
    [string]$KeyFile = '',
    [switch]$UseExistingDumps
)

$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'PowerShell 7 or later is required.' }
$DatabaseNames = @($DatabaseNames | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() })
Import-Module (Join-Path $PSScriptRoot 'StateCrypto.psm1') -Force
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$work = Join-Path $root 'target\portable-state'
$bundlePath = [IO.Path]::GetFullPath($(if ([IO.Path]::IsPathRooted($Bundle)) { $Bundle } else { Join-Path $root $Bundle }))
if (!$KeyFile) { $KeyFile = Join-Path $root 'config\portable-recovery-key.txt' }
$keyPath = [IO.Path]::GetFullPath($(if ([IO.Path]::IsPathRooted($KeyFile)) { $KeyFile } else { Join-Path $root $KeyFile }))
$settingsPath = Join-Path $root 'config\runtime.local.json'
$secretsPath = Join-Path $root 'config\runtime.secrets.clixml'
if (!(Test-Path $settingsPath) -or !(Test-Path $secretsPath)) {
    throw 'The saved Windows runtime configuration is required for an exact workspace export.'
}
if (Get-NetTCPConnection -State Listen -LocalPort 8088 -ErrorAction SilentlyContinue) {
    throw 'Stop the verified backend before exporting the H2 demo files, then restart it afterward.'
}
if ($DatabaseNames.Count -eq 0 -or $DatabaseNames.Count -ne @($DatabaseNames | Select-Object -Unique).Count -or
    @($DatabaseNames | Where-Object { $_ -notmatch '^[a-z][a-z0-9_]{0,62}$' }).Count) {
    throw 'Choose distinct, simple PostgreSQL database names.'
}
$settings = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json
if ($settings.databaseUrl -notmatch '^jdbc:postgresql://(localhost|127\.0\.0\.1):([0-9]{1,5})/([a-z][a-z0-9_]*)$') {
    throw 'This exporter accepts only a local PostgreSQL runtime URL; review other databases separately.'
}
$pgHost = $Matches[1]; $pgPort = $Matches[2]; $controlDb = $Matches[3]
if ($DatabaseNames -notcontains $controlDb) { throw 'Include the configured control database in DatabaseNames.' }
$pgDump = Join-Path $PgBin 'pg_dump.exe'
$pgDumpAll = Join-Path $PgBin 'pg_dumpall.exe'
$pgRestore = Join-Path $PgBin 'pg_restore.exe'
foreach ($tool in @($pgDump, $pgDumpAll, $pgRestore)) {
    if (!(Test-Path -LiteralPath $tool)) { throw "PostgreSQL 17 utility missing: $tool" }
}
if (Test-Path -LiteralPath $bundlePath) { throw "Refusing to overwrite existing bundle: $bundlePath" }
[IO.Directory]::CreateDirectory($work) | Out-Null
[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($bundlePath)) | Out-Null
$stage = Join-Path $work ('staging-' + [guid]::NewGuid().ToString('N'))
$zip = Join-Path $work ('workspace-' + [guid]::NewGuid().ToString('N') + '.zip')
$roundTrip = Join-Path $work ('verify-' + [guid]::NewGuid().ToString('N') + '.zip')
[IO.Directory]::CreateDirectory($stage) | Out-Null

function Reveal([string]$encrypted) {
    $secure = ConvertTo-SecureString $encrypted
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}
function Copy-StageFile([string]$Source, [string]$Relative) {
    if (!(Test-Path -LiteralPath $Source -PathType Leaf)) { return }
    $destination = Join-Path $stage $Relative
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination)) | Out-Null
    Copy-Item -LiteralPath $Source -Destination $destination -ErrorAction Stop
}
function Clear-Stage([string]$Path) {
    $full = [IO.Path]::GetFullPath($Path)
    $allowed = [IO.Path]::GetFullPath($work).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    if (!$full.StartsWith($allowed, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to clear path outside the portable staging directory: $full"
    }
    if (Test-Path -LiteralPath $full) { Remove-Item -LiteralPath $full -Recurse -Force }
}

try {
    $secrets = Import-Clixml -LiteralPath $secretsPath
    $databasePassword = Reveal $secrets.dbPassword
    $maskingSecret = Reveal $secrets.maskingSecret
    $capsuleSecret = Reveal $secrets.capsuleSecret
    $env:PGPASSWORD = $databasePassword
    [IO.Directory]::CreateDirectory((Join-Path $stage 'postgres')) | Out-Null
    foreach ($name in $DatabaseNames) {
        $sourceDump = Join-Path $work "$name.dump"
        if (!$UseExistingDumps) {
            & $pgDump -h $pgHost -p $pgPort -U $settings.databaseUser -d $name -Fc -Z 9 -f $sourceDump
            if ($LASTEXITCODE -ne 0) { throw "pg_dump failed for $name" }
        }
        if (!(Test-Path -LiteralPath $sourceDump)) { throw "Database dump missing: $sourceDump" }
        & $pgRestore -l $sourceDump | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Invalid PostgreSQL dump: $sourceDump" }
        Copy-StageFile $sourceDump "postgres/$name.dump"
    }
    $globals = Join-Path $work 'globals.sql'
    if (!$UseExistingDumps) {
        & $pgDumpAll -h $pgHost -p $pgPort -U $settings.databaseUser --globals-only --file $globals
        if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL role export failed.' }
    }
    Copy-StageFile $globals 'postgres/globals.sql'
    if (!(Test-Path -LiteralPath (Join-Path $stage 'postgres/globals.sql'))) {
        throw 'PostgreSQL role export is missing.'
    }
    foreach ($folder in @('architecture-api-demo', 'guidewire-demo', 'guidewire-acceptance')) {
        $source = Join-Path $root "data/$folder"
        if (Test-Path -LiteralPath $source) {
            foreach ($file in Get-ChildItem -LiteralPath $source -Filter '*.mv.db' -File) {
                Copy-StageFile $file.FullName "data/$folder/$($file.Name)"
            }
        }
    }
    foreach ($folder in @('forgetdm-file-vault', 'forgetdm-key-manifests')) {
        $source = Join-Path $env:TEMP $folder
        if (Test-Path -LiteralPath $source) {
            foreach ($file in Get-ChildItem -LiteralPath $source -Recurse -File) {
                $relative = [IO.Path]::GetRelativePath($source, $file.FullName)
                Copy-StageFile $file.FullName "runtime/$folder/$relative"
            }
        }
    }
    $bdd = Join-Path $root 'integrations/tdm-nexus-mcp/bdd-agent/outputs'
    if (Test-Path -LiteralPath $bdd) {
        foreach ($file in Get-ChildItem -LiteralPath $bdd -Recurse -File) {
            $relative = [IO.Path]::GetRelativePath($bdd, $file.FullName)
            Copy-StageFile $file.FullName "runtime/bdd-outputs/$relative"
        }
    }
    $secretJson = @{ databasePassword = $databasePassword; maskingSecret = $maskingSecret;
        capsuleSecret = $capsuleSecret } | ConvertTo-Json -Compress
    [IO.Directory]::CreateDirectory((Join-Path $stage 'config')) | Out-Null
    [IO.File]::WriteAllText((Join-Path $stage 'config/secrets.json'), $secretJson,
        [Text.UTF8Encoding]::new($false))
    $databasePassword = $null; $maskingSecret = $null; $capsuleSecret = $null
    $files = @(Get-ChildItem -LiteralPath $stage -Recurse -File | ForEach-Object {
        @{ path = [IO.Path]::GetRelativePath($stage, $_.FullName).Replace('\', '/');
           bytes = $_.Length; sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() }
    })
    $manifest = @{ format = 1; createdUtc = (Get-Date).ToUniversalTime().ToString('o');
        sourceRoot = $root.Replace('\', '/'); sourceCommit = (& git -C $root rev-parse HEAD).Trim();
        controlDatabase = $controlDb; databaseUser = $settings.databaseUser;
        databaseNames = $DatabaseNames; sourcePostgresPort = [int]$pgPort;
        architectureApiDemoEnabled = [bool]$settings.architectureApiDemoEnabled;
        files = $files }
    [IO.File]::WriteAllText((Join-Path $stage 'manifest.json'),
        ($manifest | ConvertTo-Json -Depth 12), [Text.UTF8Encoding]::new($false))
    Add-Type -AssemblyName System.IO.Compression.ZipFile
    [IO.Compression.ZipFile]::CreateFromDirectory($stage, $zip,
        [IO.Compression.CompressionLevel]::NoCompression, $false)
    $key = if (Test-Path -LiteralPath $keyPath) { Read-StateKey $keyPath }
           else { New-StateKey $keyPath }
    Protect-StateFile $zip $bundlePath $key
    Unprotect-StateFile $bundlePath $roundTrip $key
    if ((Get-FileHash $zip -Algorithm SHA256).Hash -ne (Get-FileHash $roundTrip -Algorithm SHA256).Hash) {
        throw 'Encrypted bundle round-trip verification failed.'
    }
    $bundleFile = Get-Item -LiteralPath $bundlePath
    Write-Host "Verified encrypted bundle: $($bundleFile.FullName) ($($bundleFile.Length) bytes)"
    Write-Host "Recovery key is local only: $keyPath"
    Write-Host 'Transfer the recovery key to the other laptop separately; it is intentionally excluded from Git.'
} finally {
    Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
    $secrets = $null; $secretJson = $null
    Clear-Stage $stage
    Clear-Stage $zip
    Clear-Stage $roundTrip
}
