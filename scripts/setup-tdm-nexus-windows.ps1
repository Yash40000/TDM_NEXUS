param(
    [string]$DatabaseUrl = 'jdbc:postgresql://localhost:5433/forgetdm',
    [string]$DatabaseUser = 'forgetdm',
    [ValidateRange(1, 65535)][int]$Port = 8088,
    [string]$Profile = '',
    [switch]$ArchitectureApiDemo
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$configDir = Join-Path $root 'config'
$settingsPath = Join-Path $configDir 'runtime.local.json'
$secretsPath = Join-Path $configDir 'runtime.secrets.clixml'

if ($DatabaseUrl -notmatch '^jdbc:postgresql://') { throw 'Enter a PostgreSQL JDBC URL.' }
if ([string]::IsNullOrWhiteSpace($DatabaseUser)) { throw 'Enter the control database user.' }
if ($Profile -eq 'demo') { throw 'The demo profile uses an in-memory control database. Leave -Profile unset for PostgreSQL.' }

Write-Host 'Configure this Windows account to start TDM Nexus.'
Write-Host 'For an existing database, enter its ORIGINAL masking and capsule secrets. Changing them makes existing encrypted data unreadable.'
Write-Host 'For a fresh database, choose new stable secrets and store a backup in your password manager for future migrations.'
$dbPassword = Read-Host 'Control database password' -AsSecureString
$maskingSecret = Read-Host 'Masking secret (original or new)' -AsSecureString
$capsuleSecret = Read-Host 'Capsule secret (original or new)' -AsSecureString
if ($dbPassword.Length -eq 0 -or $maskingSecret.Length -eq 0 -or $capsuleSecret.Length -eq 0) {
    throw 'Database password and both original encryption secrets are required.'
}
if ($maskingSecret.Length -lt 32 -or $capsuleSecret.Length -lt 32) {
    Write-Warning 'An existing short secret was accepted to preserve data compatibility. Use 32+ character secrets for fresh installations.'
}

$settings = [ordered]@{ databaseUrl = $DatabaseUrl; databaseUser = $DatabaseUser; port = $Port;
    profile = $Profile; architectureApiDemoEnabled = [bool]$ArchitectureApiDemo }
$settings | ConvertTo-Json | Set-Content -LiteralPath $settingsPath -Encoding UTF8
@{
    dbPassword = ConvertFrom-SecureString $dbPassword
    maskingSecret = ConvertFrom-SecureString $maskingSecret
    capsuleSecret = ConvertFrom-SecureString $capsuleSecret
} | Export-Clixml -LiteralPath $secretsPath
Write-Host "Local configuration saved for $env:USERNAME. Start with scripts\start-tdm-nexus-windows.ps1."
Write-Host 'On another PC, run this setup again and enter the SAME existing secrets. The encrypted local file is tied to this Windows account and cannot be copied to another PC.'
