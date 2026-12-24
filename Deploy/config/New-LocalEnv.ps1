# Generate unique local development credentials once. Never overwrite an existing .env.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$file = Join-Path $root '.env'
if (Test-Path -LiteralPath $file) { throw '.env exists. Keep the original passwords for existing volumes.' }

function New-LocalPassword {
    $bytes = New-Object byte[] 24
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return 'Sp7-' + [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
}

$settings = Get-Content -LiteralPath (Join-Path $root '.env.example') | ForEach-Object {
    if ($_ -match '^([A-Z_]+_PASSWORD)=$') { $matches[1] + '=' + (New-LocalPassword) }
    else { $_ }
}
$stream = [System.IO.File]::Open($file, 'CreateNew', 'Write', 'None')
try {
    $data = [System.Text.Encoding]::UTF8.GetBytes(($settings -join "`n") + "`n")
    $stream.Write($data, 0, $data.Length)
} finally { $stream.Dispose() }
