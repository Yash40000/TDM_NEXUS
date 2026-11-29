param([string]$Java = '', [switch]$Build)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (!$Java) { if ($env:JAVA_HOME) { $Java = Join-Path $env:JAVA_HOME 'bin/java.exe' } else { $Java = (Get-Command java -ErrorAction Stop).Source } }
$jar = Join-Path $PSScriptRoot 'nexus-bank-lab.jar'
if ($Build -or !(Test-Path $jar)) {
    $built = Join-Path $PSScriptRoot 'target/nexus-bank-lab-1.0.0.jar'
    if ($Build -or !(Test-Path $built)) { & mvn -q -f (Join-Path $PSScriptRoot 'pom.xml') verify; if ($LASTEXITCODE -ne 0) { throw 'Build failed' } }
    $jar = $built
}
New-Item -ItemType Directory -Force data,logs | Out-Null
foreach ($entry in @(@{Mode='bank';Port=19091},@{Mode='studio';Port=19092})) {
    $mode=$entry.Mode; $port=$entry.Port
    if (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) {
        $pidFile=Join-Path $PSScriptRoot "logs/$mode.pid"
        $owned=$false
        if(Test-Path $pidFile){$savedPid=[int](Get-Content $pidFile);$proc=Get-CimInstance Win32_Process -Filter "ProcessId=$savedPid"; $owned=$proc -and $proc.CommandLine.Contains($jar) -and $proc.CommandLine.Contains("--lab.mode=$mode")}
        if($owned){Write-Host "$mode already running on $port";continue}
        throw "Port $port is occupied by another process. It was not stopped."
    }
    $arguments=@('-Xmx256m','-jar',('"'+$jar+'"'),"--lab.mode=$mode","--server.port=$port","--spring.datasource.url=jdbc:h2:file:./data/$mode;DB_CLOSE_ON_EXIT=FALSE")
    if($mode -eq 'bank'){$arguments+='--lab.jdbc-enabled=true'}
    $process=Start-Process -FilePath $Java -ArgumentList $arguments -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -RedirectStandardOutput "logs/$mode.out.log" -RedirectStandardError "logs/$mode.err.log" -PassThru
    Set-Content "logs/$mode.pid" $process.Id
    $ready=$false
    for($i=0;$i -lt 60;$i++){try{$health=Invoke-RestMethod "http://127.0.0.1:$port/api/health" -TimeoutSec 2;if($health.status -eq 'UP'){$ready=$true;break}}catch{};if($process.HasExited){break};Start-Sleep -Seconds 1}
    if(!$ready){throw "$mode did not start. Inspect logs/$mode.out.log and logs/$mode.err.log"}
    Write-Host "$mode is ready at http://127.0.0.1:$port"
}
Write-Host 'Bank: http://127.0.0.1:19091 | Workbench: http://127.0.0.1:19092'
