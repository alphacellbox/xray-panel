# Stops only what listens on the panel ports (8090 backend, 5173 frontend).
foreach ($port in 8090, 5173) {
    Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue | ForEach-Object {
        $proc = Get-Process -Id $_.OwningProcess -ErrorAction SilentlyContinue
        if ($proc) { Write-Host "Stopping $($proc.ProcessName) (pid $($proc.Id)) on port $port"; Stop-Process -Id $proc.Id -Force }
    }
}
Write-Host 'Stopped.'
