$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
Push-Location $project
try {
    if (-not (Test-Path 'node_modules')) {
        npm install --no-audit --no-fund
    }
    npm run build
    npm test
} finally {
    Pop-Location
}
