# Starts the X-Ray panel: backend (8090) + frontend (5173). Safe to run twice.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$jar  = Join-Path $root 'backend\target\xray-0.1.0.jar'
$envf = Join-Path $root '.env.local'

if (-not (Test-Path $envf)) { throw "Missing $envf (DB_URL, DB_USER, DB_PASSWORD)." }

function Test-Port($p) { [bool](Get-NetTCPConnection -State Listen -LocalPort $p -ErrorAction SilentlyContinue) }

# Build the backend if the jar is missing or any source file is newer.
$newest = Get-ChildItem (Join-Path $root 'backend\src'), (Join-Path $root 'backend\pom.xml') -Recurse -File | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not (Test-Path $jar) -or $newest.LastWriteTime -gt (Get-Item $jar).LastWriteTime) {
    Write-Host 'Building backend...'
    Push-Location (Join-Path $root 'backend')
    cmd /c "mvn -q -DskipTests package > ..\build.log 2>&1"; $code = $LASTEXITCODE
    Pop-Location
    if ($code -ne 0) { Get-Content (Join-Path $root 'build.log') -Tail 30; throw 'Backend build failed (see build.log).' }
}

if (-not (Test-Port 8090)) {
    Get-Content $envf | ForEach-Object { $k, $v = $_ -split '=', 2; if ($k) { Set-Item "Env:$k" $v } }
    $p = Start-Process java -ArgumentList '-jar', "`"$jar`"" -WorkingDirectory $root -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $root 'backend.log') -RedirectStandardError (Join-Path $root 'backend.err.log')
    Write-Host "Backend started (pid $($p.Id))."
} else { Write-Host 'Backend already running on 8090.' }

if (-not (Test-Port 5173)) {
    $fe = Join-Path $root 'frontend'
    if (-not (Test-Path (Join-Path $fe 'node_modules'))) { Push-Location $fe; npm install; Pop-Location }
    $p = Start-Process npm.cmd -ArgumentList 'run', 'dev', '--', '--port', '5173', '--strictPort' -WorkingDirectory $fe -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $root 'frontend.log') -RedirectStandardError (Join-Path $root 'frontend.err.log')
    Write-Host "Frontend started (pid $($p.Id))."
} else { Write-Host 'Frontend already running on 5173.' }

for ($i = 0; $i -lt 40 -and -not ((Test-Port 8090) -and (Test-Port 5173)); $i++) { Start-Sleep 1 }
if ((Test-Port 8090) -and (Test-Port 5173)) { Write-Host 'Ready: http://localhost:5173  (MCP: http://127.0.0.1:8090/mcp)'; Start-Process 'http://localhost:5173' }
else { Write-Host 'Not ready yet. Check backend.err.log / frontend.err.log in the xray-panel folder.' }
