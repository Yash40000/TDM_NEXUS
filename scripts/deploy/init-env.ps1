<#
  Creates the .env file for docker-compose.prod.yml with random secrets.

  .\scripts\deploy\init-env.ps1 -HostNames "scenara-laptop, 192.168.1.50, localhost"

  To keep masked values identical to another Scenara install, pass that install's secrets:
  .\scripts\deploy\init-env.ps1 -MaskingSecret "<existing value>" -CapsuleSecret "<existing value>"

  Refuses to overwrite an existing .env (new secrets would change every masked value) unless -Force.
#>
param(
  [string]$HostNames = "",
  [string]$MaskingSecret = "",
  [string]$CapsuleSecret = "",
  [switch]$Force
)

$ErrorActionPreference = "Stop"
$root = Resolve-Path (Join-Path $PSScriptRoot "..\..")
$envFile = Join-Path $root ".env"

if ((Test-Path -LiteralPath $envFile) -and -not $Force) {
  Write-Host ".env already exists at $envFile - leaving it unchanged." -ForegroundColor Yellow
  Write-Host "Use -Force only if you really want new secrets (existing masked values will no longer match)."
  exit 1
}

function New-Secret([int]$bytes = 32) {
  $buffer = New-Object byte[] $bytes
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try { $rng.GetBytes($buffer) } finally { $rng.Dispose() }
  return -join ($buffer | ForEach-Object { $_.ToString("x2") })
}

if (-not $HostNames) {
  $HostNames = "$($env:COMPUTERNAME.ToLower()), localhost"
}
if (-not $MaskingSecret) { $MaskingSecret = New-Secret 32 }
if (-not $CapsuleSecret) { $CapsuleSecret = New-Secret 32 }
$dbPass = New-Secret 24
$adminPass = New-Secret 12

$template = Get-Content -LiteralPath (Join-Path $root ".env.example") -Raw
$values = @{
  "SCENARA_HOST"            = $HostNames
  "FORGETDM_DB_PASS"        = $dbPass
  "FORGETDM_MASKING_SECRET" = $MaskingSecret
  "FORGETDM_CAPSULE_SECRET" = $CapsuleSecret
  "FORGETDM_ADMIN_PASSWORD" = $adminPass
}
foreach ($key in $values.Keys) {
  $template = [regex]::Replace($template, "(?m)^$key=.*$", "$key=$($values[$key])")
}

# UTF-8 without BOM: Docker Compose would read a BOM as part of the first variable name.
[System.IO.File]::WriteAllText($envFile, $template.Replace("`r`n", "`n"), (New-Object System.Text.UTF8Encoding($false)))

Write-Host "Wrote $envFile"
Write-Host "  Host names : $HostNames"
Write-Host "  Admin login: admin / $adminPass   (change it after the first login)"
Write-Host ""
Write-Host "Keep a copy of .env in a safe place (password manager or vault)." -ForegroundColor Yellow
Write-Host "Next: docker compose -f docker-compose.prod.yml up -d --build"
