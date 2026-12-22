$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'panel-process.ps1')
$problem=$false
foreach ($port in 5173,8090) {
    try {
        Stop-PanelListener $PSScriptRoot $port
    } catch { Write-Warning $_.Exception.Message; $problem=$true }
}
if ($problem) { throw 'One or more listeners were left alone. Check the warning above.' }
Write-Host 'Panel stopped. PostgreSQL was left running.'
