param([switch]$RestartDashboard)
$ErrorActionPreference='Stop'
$root=$PSScriptRoot
. (Join-Path $root 'panel-process.ps1')
$backend=Get-PanelListener $root 8090
$frontend=Get-PanelListener $root 5173
if ($RestartDashboard) {
    if (!(Test-PanelReady $root 8090)) { throw 'Backend is not ready. Use start.cmd to start the whole panel.' }
    Stop-PanelListener $root 5173
    $frontend=$null
}
if (!$backend) {
    $envFile=Join-Path $root '.env.local'
    $runtime=Join-Path $root '.runtime'
    $build=Join-Path $root 'backend\target\xray-0.1.0.jar'
    $jar=Join-Path $runtime 'panel.jar'
    if (!(Test-Path $envFile)) { throw 'Missing .env.local with database settings.' }
    $newest=Get-ChildItem (Join-Path $root 'backend\src'),(Join-Path $root 'backend\pom.xml') -Recurse -File |
        Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
    if (!(Test-Path $build) -or (Get-Item $build).Length -lt 1000000 -or $newest.LastWriteTimeUtc -gt (Get-Item $build).LastWriteTimeUtc) {
        Push-Location (Join-Path $root 'backend')
        try {
            & mvn.cmd -B -ntp -DskipTests package
            if ($LASTEXITCODE -ne 0) { throw 'Backend build failed.' }
        } finally { Pop-Location }
    }
    New-Item -ItemType Directory $runtime -Force | Out-Null
    Copy-Item -LiteralPath $build -Destination $jar -Force
    try {
        foreach ($line in (Get-Content $envFile)) {
            $key,$value=$line -split '=',2
            if ($key -in 'DB_URL','DB_USER','DB_PASSWORD') { Set-Item "Env:$key" $value }
        }
        $p=Start-Process java -ArgumentList '-jar', ('"'+$jar+'"') -WorkingDirectory $root -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $root 'backend.log') -RedirectStandardError (Join-Path $root 'backend.err.log')
        Write-Host "Starting backend (PID $($p.Id))."
    } finally {
        foreach ($key in 'DB_URL','DB_USER','DB_PASSWORD') { Remove-Item "Env:$key" -ErrorAction SilentlyContinue }
    }
}
if (!$frontend) {
    $fe=Join-Path $root 'frontend'
    foreach ($key in 'DB_URL','DB_USER','DB_PASSWORD') { Remove-Item "Env:$key" -ErrorAction SilentlyContinue }
    if (!(Test-Path (Join-Path $fe 'node_modules'))) {
        Push-Location $fe
        try {
            & npm.cmd ci
            if ($LASTEXITCODE -ne 0) { throw 'Frontend dependency installation failed.' }
        } finally { Pop-Location }
    }
    $dashboard=Join-Path $fe 'serve.mjs'
    $p=Start-Process node -ArgumentList ('"'+$dashboard+'"') -WorkingDirectory $fe -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $root 'frontend.log') -RedirectStandardError (Join-Path $root 'frontend.err.log')
    Write-Host "Starting dashboard (PID $($p.Id))."
    $frontend=$p
}
for ($i=0; $i -lt 40; $i++) {
    if ($frontend.HasExited) { throw 'Dashboard stopped during startup. Check frontend.err.log.' }
    if ((Test-PanelReady $root 8090) -and (Test-PanelReady $root 5173)) {
        Write-Host 'Ready at http://localhost:5173 (MCP http://127.0.0.1:8090/mcp)'
        $addresses=@(Get-NetTCPConnection -State Listen -LocalPort 5173 -OwningProcess $frontend.Id |
            Where-Object {$_.LocalAddress -notin '127.0.0.1','::1'} | Select-Object -ExpandProperty LocalAddress)
        foreach ($address in $addresses) { Write-Host "Phone: http://${address}:5173/ (no login; anyone who connects has owner access)" }
        if (!$addresses.Count -and (Test-Path (Join-Path $root 'wifi.local'))) { Write-Warning 'Wi-Fi is unavailable. Check the network and frontend.err.log.' }
        if (!$env:PANEL_NO_BROWSER -and !$RestartDashboard) { Start-Process 'http://localhost:5173' }
        return
    }
    Start-Sleep -Seconds 1
}
throw 'Panel health check failed. Check backend.log and frontend.log. Stop and restart after updating.'
