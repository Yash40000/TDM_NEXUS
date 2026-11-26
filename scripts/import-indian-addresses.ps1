# Reproducible normalization of a downloaded GeoNames IN.txt (CC BY 4.0).
param([Parameter(Mandatory=$true)][string]$InputFile)
$rows = [System.Collections.Generic.SortedSet[string]]::new([StringComparer]::Ordinal)
foreach ($line in [IO.File]::ReadLines((Resolve-Path $InputFile))) {
    $fields = $line.Split("`t")
    if ($fields.Length -ge 5 -and $fields[0] -eq 'IN' -and $fields[1] -match '^[1-9][0-9]{5}$' -and $fields[2] -and $fields[3]) {
        [void]$rows.Add(($fields[2], $fields[3], $fields[1] -join "`t"))
    }
}
if ($rows.Count -lt 10000) { throw 'Incomplete location input; refusing to replace catalogue' }
$destination = Join-Path $PSScriptRoot '../src/main/resources/seedlists/india-postal.tsv'
[IO.File]::WriteAllLines([IO.Path]::GetFullPath($destination), $rows, [Text.UTF8Encoding]::new($false))
Write-Output "Imported $($rows.Count) locality/state/PIN tuples"
