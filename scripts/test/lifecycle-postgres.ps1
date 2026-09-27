# Runs BusinessEntityLifecycleServiceTest against a throwaway PostgreSQL container (Windows / PowerShell).
# See lifecycle-postgres.sh for the variables; with an existing server, set them yourself and run
#   mvn -Dtest=BusinessEntityLifecycleServiceTest test
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..\..')
$image = if ($env:PG_IMAGE) { $env:PG_IMAGE } else { 'postgres:16' }
$port = if ($env:PG_PORT) { $env:PG_PORT } else { '55433' }
$name = 'scenara-lifecycle-pg'

docker rm -f $name 2>$null | Out-Null
docker run -d --name $name -e POSTGRES_PASSWORD=lifecycle -p "127.0.0.1:${port}:5432" $image | Out-Null
try {
    $created = $false
    for ($i = 0; $i -lt 60 -and -not $created; $i++) {
        docker exec $name psql -U postgres -c "CREATE DATABASE lifet" 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { $created = $true } else { Start-Sleep -Seconds 1 }
    }
    if (-not $created) { throw 'PostgreSQL did not start.' }
    docker exec $name psql -U postgres -c "CREATE DATABASE lifem" | Out-Null

    $env:SCENARA_LIFECYCLE_PG_TARGET_URL = "jdbc:postgresql://localhost:$port/lifet?user=postgres&password=lifecycle"
    $env:SCENARA_LIFECYCLE_PG_META_URL = "jdbc:postgresql://localhost:$port/lifem?user=postgres&password=lifecycle"
    $mvn = if (Test-Path .\mvnw.cmd) { '.\mvnw.cmd' } else { 'mvn' }
    & $mvn -q '-Dtest=BusinessEntityLifecycleServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
    if ($LASTEXITCODE -ne 0) { throw "Tests failed ($LASTEXITCODE)." }
} finally {
    docker rm -f $name 2>$null | Out-Null
}
