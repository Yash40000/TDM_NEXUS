<#
  Restores a metadata backup into the running stack (replaces current rules, runs and audit data).
  .\scripts\deploy\restore-backup.ps1 backups\forgetdm-20260928-0200.dump
#>
param([Parameter(Mandatory = $true)][string]$Dump)
$ErrorActionPreference = "Stop"
$dumpPath = Resolve-Path -LiteralPath $Dump
Set-Location (Resolve-Path (Join-Path $PSScriptRoot "..\.."))
$compose = @("compose", "-f", "docker-compose.prod.yml")

docker @compose stop forgetdm
docker @compose cp "$dumpPath" forgetdm-db:/tmp/restore.dump
docker @compose exec -T forgetdm-db sh -c 'pg_restore -U "$POSTGRES_USER" -d forgetdm --clean --if-exists --no-owner /tmp/restore.dump; rm -f /tmp/restore.dump'
docker @compose start forgetdm
Write-Host "Restored $dumpPath"
