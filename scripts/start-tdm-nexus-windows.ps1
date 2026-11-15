param(
    [string]$Jar = 'target\forgetdm-1.0.0.jar',
    [int]$MaxHeapMb = 768,
    [switch]$Detached
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$settingsPath = Join-Path $root 'config\runtime.local.json'
$secretsPath = Join-Path $root 'config\runtime.secrets.clixml'
if (!(Test-Path -LiteralPath $settingsPath) -or !(Test-Path -LiteralPath $secretsPath)) {
    throw 'Run scripts\setup-tdm-nexus-windows.ps1 first. Existing installations must use their original masking and capsule secrets.'
}
if ($MaxHeapMb -lt 256 -or $MaxHeapMb -gt 65536) { throw 'MaxHeapMb must be between 256 and 65536.' }

$settings = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json
$secrets = Import-Clixml -LiteralPath $secretsPath
if (Get-NetTCPConnection -State Listen -LocalPort ([int]$settings.port) -ErrorAction SilentlyContinue) {
    throw "Port $($settings.port) is already in use. Stop the intended old backend explicitly or choose another port in setup."
}
function Reveal-LocalSecret([string]$encrypted) {
    $secure = ConvertTo-SecureString $encrypted
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}

$env:FORGETDM_DB_URL = [string]$settings.databaseUrl
$env:FORGETDM_DB_USER = [string]$settings.databaseUser
$env:FORGETDM_DB_PASS = Reveal-LocalSecret $secrets.dbPassword
$env:FORGETDM_MASKING_SECRET = Reveal-LocalSecret $secrets.maskingSecret
$env:FORGETDM_CAPSULE_SECRET = Reveal-LocalSecret $secrets.capsuleSecret
$env:FORGETDM_ARCHITECTURE_API_DEMO_ENABLED = if ($settings.architectureApiDemoEnabled -eq $true) { 'true' } else { 'false' }

$jarPath = Join-Path $root $Jar
if (!(Test-Path -LiteralPath $jarPath)) { throw "Backend package missing: $jarPath" }
$java = Get-Command java.exe -ErrorAction Stop
Write-Host "Starting TDM Nexus on port $($settings.port) using $jarPath"
$appArguments = @("--server.port=$($settings.port)", '--server.address=127.0.0.1', '--management.server.address=127.0.0.1')
if (![string]::IsNullOrWhiteSpace([string]$settings.profile)) {
    if ([string]$settings.profile -eq 'demo') {
        throw 'The demo profile uses an in-memory control database. Re-run setup without -Profile for a PostgreSQL installation.'
    }
    $appArguments += "--spring.profiles.active=$($settings.profile)"
}
if ($Detached) {
    $logDir = Join-Path $root 'target\runtime-logs'
    New-Item -ItemType Directory -Force -Path $logDir | Out-Null
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $arguments = @("-Xmx${MaxHeapMb}m", '-jar', ('"' + $jarPath + '"')) + $appArguments
    $process = Start-Process -FilePath $java.Source -ArgumentList $arguments -WorkingDirectory $root `
        -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logDir "backend-$stamp.out.log") `
        -RedirectStandardError (Join-Path $logDir "backend-$stamp.err.log") -PassThru
    Write-Host "Backend process started: PID $($process.Id). Logs: $logDir"
} else {
    & $java.Source "-Xmx${MaxHeapMb}m" -jar $jarPath @appArguments
}
