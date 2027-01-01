[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('sync', 'ai', 'qa', 'worker', 'ingest-once', 'model', 'vectors', 'vector-once', 'search', 'search-once', 'feedback', 'feedback-once', 'check', 'test', 'verify')]
    [string]$Action
)

$ErrorActionPreference = 'Stop'
$apps = @('insurepulse-ai', 'insurepulse-worker')
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$cert = Join-Path $root '.local/opensearch-ca.pem'

function Invoke-ProjectUv {
    param([string]$Project, [string[]]$CommandArgs)
    $directory = Join-Path $PSScriptRoot $Project
    & uv --directory $directory --no-python-downloads @CommandArgs
    if ($LASTEXITCODE -ne 0) { throw "uv failed for $Project ($LASTEXITCODE)" }
}

function Export-LocalSearchCertificate {
    $pem = docker exec SalesPulse-opensearch cat /usr/share/opensearch/config/root-ca.pem
    if ($LASTEXITCODE -ne 0 -or $pem[0] -ne '-----BEGIN CERTIFICATE-----' -or
        $pem[-1] -ne '-----END CERTIFICATE-----') {
        throw 'Start SalesPulse-opensearch and retry. No CA certificate was written.'
    }
    [void][System.IO.Directory]::CreateDirectory((Split-Path -Parent $cert))
    [System.IO.File]::WriteAllLines($cert, [string[]]$pem, [System.Text.Encoding]::ASCII)
}

if ($Action -eq 'sync') {
    foreach ($app in $apps) {
        Invoke-ProjectUv $app @('sync', '--locked', '--inexact')
    }
}

if ($Action -notin 'test', 'worker', 'ingest-once', 'model', 'vectors', 'vector-once' -and -not $env:OPENSEARCH_CA_FILE -and
    ($Action -eq 'sync' -or -not (Test-Path -LiteralPath $cert))) {
    Export-LocalSearchCertificate
}

if ($Action -in 'test', 'verify') {
    foreach ($app in $apps) {
        Invoke-ProjectUv $app @('run', '--locked', 'pytest', '-q')
    }
}

switch ($Action) {
    'qa' { Invoke-ProjectUv 'insurepulse-ai' @('run', '--locked', '--extra', 'vector', 'insurepulse-ai') }
    'ai' { Invoke-ProjectUv 'insurepulse-ai' @('run', '--locked', 'insurepulse-ai') }
    'ingest-once' { Invoke-ProjectUv 'insurepulse-worker' @('run', '--locked', 'insurepulse-worker', '--ingest-once') }
    'model' { Invoke-ProjectUv 'insurepulse-worker' @('run', '--locked', '-m', 'insurepulse_worker.embedding') }
    { $_ -in 'vectors', 'vector-once', 'feedback', 'feedback-once' } {
        Invoke-ProjectUv 'insurepulse-worker' @('run', '--locked', '--extra', 'vector', 'insurepulse-worker', "--$Action")
    }
    { $_ -in 'search', 'search-once' } {
        Invoke-ProjectUv 'insurepulse-worker' @('run', '--locked', 'insurepulse-worker', "--$Action")
    }
    'worker' { Invoke-ProjectUv 'insurepulse-worker' @('run', '--locked', 'insurepulse-worker') }
    { $_ -in 'check', 'verify' } {
        Invoke-ProjectUv 'insurepulse-worker' @('run', '--locked', 'insurepulse-worker', '--once')
    }
}
