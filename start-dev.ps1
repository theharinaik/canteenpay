# Run with PowerShell 7. Only read literal, allowlisted settings. Never execute .env.
[CmdletBinding()]
param([switch]$CheckOnly)

$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
$names = @('POSTGRES_DB','POSTGRES_USER','POSTGRES_PASSWORD','DB_URL','DB_USERNAME','DB_PASSWORD',
    'RAZORPAY_KEY_ID','RAZORPAY_KEY_SECRET','RAZORPAY_WEBHOOK_SECRET')
$saved = @{}
foreach ($name in ($names + @('SPRING_PROFILES_ACTIVE','PGPASSWORD','COMPOSE_DISABLE_ENV_FILE'))) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name)
}

function Read-CanteenValue([string]$label) {
    $secure = Read-Host $label -AsSecureString
    try { return [Net.NetworkCredential]::new('', $secure).Password }
    finally { $secure.Dispose() }
}

try {
    if (Test-Path .env) {
        $seen = @{}
        foreach ($line in [IO.File]::ReadLines((Join-Path $PSScriptRoot '.env'))) {
            if ($line -match '^\s*(#|$)') { continue }
            if ($line -cnotmatch '^\s*([A-Z_]+)\s*=(.*)$') { throw 'Invalid .env line. Use NAME=value.' }
            $key = $Matches[1]
            $value = $Matches[2].Trim()
            if ($key -notin $names) { continue }
            if ($seen.ContainsKey($key)) { throw "Duplicate .env key $key." }
            $seen[$key] = $true
            if ($value -match '^([''"])(.*)\1$') { $value = $Matches[2] }
            if ($value -and $value -notmatch '^(rzp_test_)?replace_' -and !$saved[$key]) {
                [Environment]::SetEnvironmentVariable($key, $value)
            }
        }
    }
    if (Get-ChildItem Env:SPRING_DATASOURCE_* -ErrorAction SilentlyContinue) {
        throw 'Use a fresh shell without Spring datasource overrides.'
    }
    if ($env:SPRING_APPLICATION_JSON -or $env:SPRING_JPA_HIBERNATE_DDL_AUTO) {
        throw 'Remove Spring configuration overrides before starting the local database.'
    }
    $env:SPRING_PROFILES_ACTIVE = 'dev'
    $env:COMPOSE_DISABLE_ENV_FILE = 'true'
    if (!$env:POSTGRES_DB) { $env:POSTGRES_DB = 'canteenpay' }
    if (!$env:POSTGRES_USER) { $env:POSTGRES_USER = 'canteenpay_user' }
    if (!$env:DB_USERNAME) { $env:DB_USERNAME = $env:POSTGRES_USER }
    if (!$env:DB_URL) { $env:DB_URL = "jdbc:postgresql://127.0.0.1:5432/$env:POSTGRES_DB" }
    if ($env:POSTGRES_DB -cnotmatch '^[a-z_][a-z0-9_]{0,62}$' -or
        $env:POSTGRES_USER -cnotmatch '^[a-z_][a-z0-9_]{0,62}$' -or
        $env:DB_USERNAME -cne $env:POSTGRES_USER -or
        $env:DB_URL -cnotmatch "^jdbc:postgresql://(localhost|127\.0\.0\.1):5432/$env:POSTGRES_DB$") {
        throw 'Use matching local PostgreSQL names and a localhost JDBC URL on port 5432.'
    }
    if (!$env:POSTGRES_PASSWORD) { $env:POSTGRES_PASSWORD = $env:DB_PASSWORD }
    if (!$env:POSTGRES_PASSWORD) { $env:POSTGRES_PASSWORD = Read-CanteenValue 'Existing local PostgreSQL password' }
    if (!$env:DB_PASSWORD) { $env:DB_PASSWORD = $env:POSTGRES_PASSWORD }
    if ($env:DB_PASSWORD -cne $env:POSTGRES_PASSWORD) { throw 'Database passwords differ.' }
    foreach ($key in 'RAZORPAY_KEY_ID','RAZORPAY_KEY_SECRET','RAZORPAY_WEBHOOK_SECRET') {
        if (![Environment]::GetEnvironmentVariable($key)) {
            [Environment]::SetEnvironmentVariable($key, (Read-CanteenValue $key))
        }
    }
    foreach ($key in $names) {
        $value = [Environment]::GetEnvironmentVariable($key)
        if ([string]::IsNullOrWhiteSpace($value) -or $value -match '^(rzp_test_)?replace_') {
            throw "Missing or placeholder $key."
        }
    }
    if ($env:RAZORPAY_KEY_ID -cnotmatch '^rzp_test_[A-Za-z0-9]+$') { throw 'Use a Razorpay Test Mode key ID.' }

    docker info --format '{{.ServerVersion}}' *> $null
    if ($LASTEXITCODE) { throw 'Start Docker Desktop first.' }
    # Use the original Compose project and volume even when running the public checkout.
    docker compose -p canteenpay -f docker-compose.yml up -d --no-recreate --wait --wait-timeout 90 postgres
    if ($LASTEXITCODE) { throw 'PostgreSQL failed to start. Keep the existing volume.' }
    $env:PGPASSWORD = $env:DB_PASSWORD
    docker exec -e PGPASSWORD canteenpay-postgres psql -X -w -h 127.0.0.1 -U $env:DB_USERNAME -d $env:POSTGRES_DB -c 'SELECT 1' *> $null
    if ($LASTEXITCODE) { throw 'Database login failed. Use the original database password and names.' }
    $env:PGPASSWORD = $saved['PGPASSWORD']
    if ($CheckOnly) { Write-Host 'Local configuration and PostgreSQL login checked. No payment API calls.'; return }
    if (Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue) {
        throw 'Port 8080 is already in use. Stop the existing application before restarting.'
    }
    & .\mvnw.cmd spring-boot:run
    if ($LASTEXITCODE) { throw 'Spring Boot exited with an error.' }
} finally {
    foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    Pop-Location
}
