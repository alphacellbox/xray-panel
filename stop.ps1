$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'panel-process.ps1')
$problem=$false
foreach ($port in 5173,8090) {
    try {
        $proc=Get-PanelListener $PSScriptRoot $port
        if (!$proc) { continue }
        Write-Host "Stopping panel service $port (PID $($proc.Id))."
        if (!$proc.HasExited) { $proc.Kill() }
        if (!$proc.WaitForExit(10000)) { throw "Panel service $port has not stopped." }
    } catch { Write-Warning $_.Exception.Message; $problem=$true }
}
if ($problem) { throw 'One or more listeners were left alone. Check the warning above.' }
Write-Host 'Panel stopped. PostgreSQL was left running.'
