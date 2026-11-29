param([string]$Destination = (Join-Path $PSScriptRoot 'target/TDM-Nexus-Banking-Demo.zip'))
$ErrorActionPreference='Stop'
$jar=Join-Path $PSScriptRoot 'target/nexus-bank-lab-1.0.0.jar'
if(!(Test-Path $jar)){throw 'Run mvn verify first'}
$stage=Join-Path $PSScriptRoot ('target/portable-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
Copy-Item -LiteralPath $jar -Destination (Join-Path $stage 'nexus-bank-lab.jar')
foreach($name in @('start-demo.ps1','stop-demo.ps1','start-demo.sh','stop-demo.sh','README.md','RESEARCH.md','VERIFICATION.md','MAINFRAME_DEMO.md','register-with-nexus.ps1')) {Copy-Item -LiteralPath (Join-Path $PSScriptRoot $name) -Destination $stage}
New-Item -ItemType Directory -Path (Join-Path $stage 'test-kit') | Out-Null
Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'test-kit') -File | Copy-Item -Destination (Join-Path $stage 'test-kit')
Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $Destination -Force
Write-Host "Portable demo: $Destination (Java 17+ required; no Maven, Node, external DB or Internet needed to run the applications)"
