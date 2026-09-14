param(
  [Parameter(Mandatory)][string]$JavaHome,
  [Parameter(Mandatory)][string]$Jar,
  [Parameter(Mandatory)][string]$DatabaseUrl,
  [int]$Port = 18088,
  [int]$ManagementPort = 18090
)
$ErrorActionPreference = 'Stop'
# This script never points a second backend at the user's working metadata database.
if ($DatabaseUrl -notmatch '^jdbc:postgresql://(localhost|127\.0\.0\.1):[0-9]+/forgetdm_java_compat_[0-9]+$') {
  throw 'Use a separately created local forgetdm_java_compat_<digits> database.'
}
$java = Join-Path $JavaHome 'bin\java.exe'
if (!(Test-Path -LiteralPath $java)) { throw 'JDK executable not found' }
$artifact = (Resolve-Path -LiteralPath $Jar).Path
$output = Join-Path (Split-Path $artifact) ('smoke-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $output | Out-Null
$names = @('FORGETDM_DB_URL','FORGETDM_API_FLOW_DEMO_ENABLED','SERVER_PORT','FORGETDM_MANAGEMENT_PORT')
$before = @{}
foreach ($name in $names) { $before[$name] = [Environment]::GetEnvironmentVariable($name,'Process') }
$process = $null
try {
  $env:FORGETDM_DB_URL = $DatabaseUrl
  $env:FORGETDM_API_FLOW_DEMO_ENABLED = 'false'
  $env:SERVER_PORT = [string]$Port
  $env:FORGETDM_MANAGEMENT_PORT = [string]$ManagementPort
  $process = Start-Process -FilePath $java -ArgumentList @('-Xms128m','-Xmx640m','-jar',('"' + $artifact + '"')) -PassThru -WindowStyle Hidden -RedirectStandardOutput (Join-Path $output 'stdout.log') -RedirectStandardError (Join-Path $output 'stderr.log')
  $deadline = [DateTime]::UtcNow.AddSeconds(90)
  $healthy = $false
  while ([DateTime]::UtcNow -lt $deadline) {
    if ($process.HasExited) { throw "Smoke backend exited with code $($process.ExitCode); see $output" }
    try {
      $health = Invoke-RestMethod -Uri "http://127.0.0.1:$ManagementPort/actuator/health" -TimeoutSec 2
      if ($health.status -eq 'UP') { $healthy = $true; break }
    } catch { }
    Start-Sleep -Seconds 1
  }
  if (!$healthy) { throw "Smoke health did not become UP; see $output" }
  $apiDocs = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/v3/api-docs" -TimeoutSec 20
  if (!$apiDocs.openapi) { throw 'OpenAPI response missing version' }
  "PASS: packaged application health UP and OpenAPI $($apiDocs.openapi); logs: $output"
} finally {
  # Only stop the exact temporary process created by this invocation.
  if ($process -and !$process.HasExited) { Stop-Process -Id $process.Id; $process.WaitForExit() }
  foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name,$before[$name],'Process') }
}
