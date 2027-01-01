# Run from PowerShell without changing the caller's Java or database environment.
[CmdletBinding()]
param(
    [ValidateSet('run', 'verify', 'package', 'feedback-e2e', 'qa-e2e')]
    [string]$Action = 'run',
    [string]$JdkHome = $env:JAVA17_HOME,
    [switch]$SeedAccounts
)

$ErrorActionPreference = 'Stop'
$keys = @('POSTGRES_DB', 'POSTGRES_USER', 'POSTGRES_PASSWORD', 'POSTGRES_PORT',
          'POSTGRES_HOST', 'REDIS_PASSWORD', 'REDIS_PORT', 'REDIS_HOST', 'API_PORT', 'AI_PORT',
          'KEYCLOAK_PORT', 'KEYCLOAK_REALM', 'OIDC_ISSUER_URI', 'OIDC_AUDIENCE',
          'INGEST_WORKER_PASSWORD', 'FEEDBACK_AI_PASSWORD', 'QA_TOOL_PASSWORD', 'CLAMD_PORT', 'MINIO_API_PORT', 'MINIO_ENDPOINT', 'MINIO_DOCUMENT_BUCKET', 'MINIO_ROOT_USER',
          'MINIO_ROOT_PASSWORD', 'MINIO_ACCESS_KEY', 'MINIO_SECRET_KEY')
$saved = @{}
foreach ($key in $keys + @('JAVA_HOME', 'Path', 'INSUREPULSE_INTEGRATION_TESTS', 'INSUREPULSE_LOCAL_SUBJECTS')) {
    $saved[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}

Push-Location $PSScriptRoot
try {
    if (-not $JdkHome) {
        $candidates = @($env:JAVA_HOME)
        if ($env:JAVA_HOME) {
            $candidates += Join-Path $env:JAVA_HOME 'jdk17'
            $candidates += Join-Path (Split-Path -Parent $env:JAVA_HOME) 'jdk17'
        }
        $compiler = Get-Command javac.exe -ErrorAction SilentlyContinue
        if ($compiler) { $candidates += Split-Path -Parent (Split-Path -Parent $compiler.Source) }
        $JdkHome = $candidates | Where-Object {
            $_ -and (Test-Path -LiteralPath "$_\release") -and
            (Select-String -Quiet -LiteralPath "$_\release" -Pattern '^JAVA_VERSION="17[."]')
        } | Select-Object -First 1
    }
    if (-not $JdkHome -or -not (Test-Path -LiteralPath "$JdkHome\bin\javac.exe")) {
        throw 'Provide a JDK 17 directory with -JdkHome or JAVA17_HOME.'
    }
    $env:JAVA_HOME = (Resolve-Path -LiteralPath $JdkHome).Path
    $env:Path = "$env:JAVA_HOME\bin;$env:Path"

    if ($Action -ne 'package') {
        $file = Join-Path $PSScriptRoot '..\..\..\.env'
        if (Test-Path -LiteralPath $file) {
            foreach ($line in Get-Content -LiteralPath $file -Encoding UTF8) {
                if ($line -match '^([A-Z_]+)=(.*)$' -and $keys -contains $Matches[1]) {
                    if (-not $saved[$Matches[1]]) {
                        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
                    }
                }
            }
        }
        if (-not $env:POSTGRES_PASSWORD -or -not $env:REDIS_PASSWORD) {
            throw 'Set POSTGRES_PASSWORD and REDIS_PASSWORD in the root .env or process environment.'
        }
    }

    switch ($Action) {
        { $_ -in 'feedback-e2e', 'qa-e2e' } {
            if ($env:POSTGRES_DB -ne 'insurepulse' -or $env:POSTGRES_USER -ne 'insurepulse' -or
                ($env:POSTGRES_HOST -and $env:POSTGRES_HOST -ne '127.0.0.1')) {
                throw 'Expected the local Compose database configuration.'
            }
            & pnpm --dir ../../../Frontend/insurepulse-web build
            if ($LASTEXITCODE) { throw 'Build the frontend before testing.' }
            $directory = & node ../../../Deploy/config/setup-keycloak.mjs --subjects
            if ($LASTEXITCODE) { throw 'Keycloak identity lookup failed' }
            $env:INSUREPULSE_LOCAL_SUBJECTS = $directory | Select-Object -Last 1
            $testDb = 'insurepulse_w4_' + [Guid]::NewGuid().ToString('N')
            & docker exec -u postgres SalesPulse-postgres createdb -O insurepulse $testDb
            if ($LASTEXITCODE) { throw 'Temporary database creation failed.' }
            try {
                $env:POSTGRES_DB = $testDb
                $method = if ($Action -eq 'qa-e2e') { 'qaWorkspace' } else { 'realUsersAndBothSearchEngines' }
                & .\mvnw.cmd -B -ntp test "-Dtest=FeedbackAcceptanceIT#$method"
                if ($LASTEXITCODE) { throw "$Action failed." }
            } finally {
                & docker exec -u postgres SalesPulse-postgres dropdb $testDb
                if ($LASTEXITCODE) { throw "Check temporary database $testDb" }
            }
        }
        'verify' {
            $env:INSUREPULSE_INTEGRATION_TESTS = 'true'
            & .\mvnw.cmd -B -ntp verify
        }
        'package' { & .\mvnw.cmd -B -ntp package -DskipTests }
        'run' {
            if ($SeedAccounts) {
                $directory = & node ../../../Deploy/config/setup-keycloak.mjs --subjects
                if ($LASTEXITCODE) { throw 'Keycloak identity lookup failed' }
                $env:INSUREPULSE_LOCAL_SUBJECTS = $directory | Select-Object -Last 1
                & .\mvnw.cmd -B -ntp spring-boot:run '-Dspring-boot.run.profiles=local-seed'
            } else {
                & .\mvnw.cmd -B -ntp spring-boot:run
            }
        }
    }
    if ($LASTEXITCODE) { throw "Maven failed ($LASTEXITCODE)" }
} finally {
    Pop-Location
    foreach ($key in $saved.Keys) {
        if ($null -eq $saved[$key]) {
            Remove-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue
        } else {
            [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process')
        }
    }
}
