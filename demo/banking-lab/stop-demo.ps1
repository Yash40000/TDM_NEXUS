$ErrorActionPreference='Stop'
foreach($mode in @('studio','bank')){
    $pidFile=Join-Path $PSScriptRoot "logs/$mode.pid"
    if(!(Test-Path $pidFile)){continue}
    $savedPid=[int](Get-Content $pidFile)
    $process=Get-CimInstance Win32_Process -Filter "ProcessId=$savedPid"
    if($process){
        if(!$process.CommandLine.Contains($PSScriptRoot) -or !$process.CommandLine.Contains("--lab.mode=$mode")){throw "PID $savedPid is not owned by this demo; refused to stop"}
        Stop-Process -Id $savedPid
    }
    Remove-Item -LiteralPath $pidFile
}
