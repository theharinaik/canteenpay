# Run in a separate PowerShell process. Never point create-drop tests at the dev DB.
$ErrorActionPreference = 'Stop'
Set-Location "$PSScriptRoot/.."
$container = 'canteenpay-postgres'
$db = 'cp_test_' + [Guid]::NewGuid().ToString('N')
$user = docker exec $container printenv POSTGRES_USER
$password = docker exec $container printenv POSTGRES_PASSWORD
if (!$user -or !$password) { throw 'Start the local Compose PostgreSQL container first.' }
docker exec $container createdb -U $user $db
if ($LASTEXITCODE -ne 0) { throw 'Could not create a dedicated test database.' }
try {
    $env:SPRING_DATASOURCE_URL = "jdbc:postgresql://127.0.0.1:5432/$db"
    $env:SPRING_DATASOURCE_USERNAME = $user
    $env:SPRING_DATASOURCE_PASSWORD = $password
    $env:SPRING_DATASOURCE_DRIVER_CLASS_NAME = 'org.postgresql.Driver'
    $env:SPRING_PROFILES_ACTIVE = 'test'
    .\mvnw.cmd test
    if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL regression tests failed.' }
} finally {
    docker exec $container dropdb -U $user $db
    if ($LASTEXITCODE -ne 0) { Write-Warning "Temporary database cleanup failed for $db" }
}
