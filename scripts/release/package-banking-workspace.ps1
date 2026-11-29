param([string]$Destination='')
$ErrorActionPreference='Stop'
$root=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
Set-Location $root
$demo=Join-Path $root 'demo/banking-lab/target/TDM-Nexus-Banking-Demo.zip'
if(!(Test-Path -LiteralPath $demo)){throw 'Build and package the banking lab first'}
if(!$Destination){$Destination=Join-Path $root 'demo/banking-lab/target/TDM-Nexus-Complete-With-Banking-Demo.zip'}
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$tracked=((& git -c core.quotepath=false ls-files -z) -join "`n") -split "`0" | Where-Object { $_ }
if($LASTEXITCODE -ne 0){throw 'Cannot list tracked files'}
$output=[IO.File]::Open($Destination,[IO.FileMode]::Create,[IO.FileAccess]::Write)
$zip=New-Object IO.Compression.ZipArchive($output,[IO.Compression.ZipArchiveMode]::Create,$false)
$demoZip=$null
try{
 foreach($relative in $tracked){
  $absolute=[IO.Path]::GetFullPath((Join-Path $root $relative))
  if(!$absolute.StartsWith($root+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw "Path outside repository: $relative"}
  if($relative -match '(^|/)(local\.env\.ps1|portable-recovery-key\.txt|\.env)$'){throw "Refusing a local secret/configuration file: $relative"}
  if($relative -like 'portable-state/*.enc'){
   $stream=[IO.File]::OpenRead($absolute)
   try{$bytes=New-Object byte[] 128;$read=$stream.Read($bytes,0,128);if([Text.Encoding]::UTF8.GetString($bytes,0,$read).StartsWith('version https://git-lfs.github.com/spec/')){throw 'Encrypted state is an LFS pointer. Run git lfs pull first.'}}finally{$stream.Dispose()}
  }
  [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$absolute,('TDM_NEXUS/'+$relative.Replace('\','/')),[IO.Compression.CompressionLevel]::Fastest) | Out-Null
 }
 $demoZip=[IO.Compression.ZipFile]::OpenRead($demo)
 foreach($entry in $demoZip.Entries){
  if($entry.FullName.EndsWith('/')){continue}
  $target=$zip.CreateEntry(('Runnable-banking-demo/'+$entry.FullName),[IO.Compression.CompressionLevel]::Fastest)
  $inputStream=$entry.Open();$outputStream=$target.Open()
  try{$inputStream.CopyTo($outputStream)}finally{$inputStream.Dispose();$outputStream.Dispose()}
 }
 [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,(Join-Path $root 'docs/COMPLETE_BANKING_DOWNLOAD.md'),'START_HERE.md',[IO.Compression.CompressionLevel]::Fastest) | Out-Null
}finally{if($demoZip){$demoZip.Dispose()};$zip.Dispose();$output.Dispose()}
Write-Host "Created $Destination with $($tracked.Count) tracked project files and the runnable banking demo."
