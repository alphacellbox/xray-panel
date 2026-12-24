$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
. (Join-Path $root 'panel-process.ps1')
function Assert-PanelCase($ok,$message) {if(!$ok){throw $message}}
$jar=Join-Path $root '.runtime\panel.jar'
$vite=Join-Path $root 'frontend\node_modules\vite\bin\vite.js'
$dashboard=Join-Path $root 'frontend\serve.mjs'
Assert-PanelCase (Test-PanelOwner $root 8090 'java.exe' ('java -jar "'+$jar+'"')) 'Expected panel Java'
Assert-PanelCase (Test-PanelOwner $root 5173 'node.exe' ('node "'+$vite+'" --port 5173')) 'Expected panel Vite'
Assert-PanelCase (Test-PanelOwner $root 5173 'node.exe' ('"C:\Program Files\nodejs\node.exe" "'+$dashboard+'"')) 'Built dashboard'
Assert-PanelCase (!(Test-PanelOwner $root 5173 'node.exe' ('node "'+$dashboard+'.old"'))) 'Lookalike dashboard'
Assert-PanelCase (!(Test-PanelOwner $root 5173 'node.exe' ('node other.mjs "'+$dashboard+'"'))) 'Dashboard is only an argument'
Assert-PanelCase (!(Test-PanelOwner $root 5173 'node.exe' 'node C:\other\frontend\serve.mjs')) 'Foreign dashboard'
Assert-PanelCase (!(Test-PanelOwner $root 8090 'java.exe' 'java -jar other.jar')) 'Foreign jar'
Assert-PanelCase (!(Test-PanelOwner $root 5173 'node.exe' 'node C:\other\vite.js')) 'Foreign frontend'
Assert-PanelCase (!(Test-PanelOwner $root 8090 'java.exe' '')) 'Missing command'
Assert-PanelCase (!(Test-PanelOwner $root 8090 'java.exe' ('java -jar "'+$jar+'.old"'))) 'Lookalike jar'
function Get-PanelListener { [pscustomobject]@{HasExited=$false} }
function Invoke-RestMethod { [pscustomobject]@{app='another-app'} }
function Invoke-WebRequest { [pscustomobject]@{StatusCode=200;Content='<html>other</html>'} }
Assert-PanelCase (!(Test-PanelReady $root 8090)) 'Unrelated HTTP server'
Assert-PanelCase (!(Test-PanelReady $root 5173)) 'Unrelated site'
function Invoke-WebRequest { [pscustomobject]@{StatusCode=200;Headers=@{'X-XRay-Panel'='dashboard'};Content='<div id="root"></div>'} }
Assert-PanelCase (Test-PanelReady $root 5173) 'Production dashboard readiness'
$now=[datetime]::UtcNow
$config=[pscustomobject]@{LastWriteTimeUtc=$now.AddMinutes(-1)}
Assert-PanelCase (Test-PanelWifiRestart $config $now $false) 'Retry missing Wi-Fi listener'
Assert-PanelCase (!(Test-PanelWifiRestart $config $now $true)) 'Reuse healthy Wi-Fi listener'
Assert-PanelCase (Test-PanelWifiRestart $config $now.AddMinutes(-2) $true) 'Reload newer Wi-Fi settings'
Assert-PanelCase (Test-PanelWifiRestart $null $now $true) 'Stop sharing when configuration removed'
Assert-PanelCase (!(Test-PanelWifiRestart $null $now $false)) 'Keep laptop-only mode'
Write-Output '18 launcher checks passed'
