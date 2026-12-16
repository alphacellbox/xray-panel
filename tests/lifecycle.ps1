$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
. (Join-Path $root 'panel-process.ps1')
function Assert-PanelCase($ok,$message) {if(!$ok){throw $message}}
$jar=Join-Path $root '.runtime\panel.jar'
$vite=Join-Path $root 'frontend\node_modules\vite\bin\vite.js'
Assert-PanelCase (Test-PanelOwner $root 8090 'java.exe' ('java -jar "'+$jar+'"')) 'Expected panel Java'
Assert-PanelCase (Test-PanelOwner $root 5173 'node.exe' ('node "'+$vite+'" --port 5173')) 'Expected panel Vite'
Assert-PanelCase (!(Test-PanelOwner $root 8090 'java.exe' 'java -jar other.jar')) 'Foreign jar'
Assert-PanelCase (!(Test-PanelOwner $root 5173 'node.exe' 'node C:\other\vite.js')) 'Foreign frontend'
Assert-PanelCase (!(Test-PanelOwner $root 8090 'java.exe' '')) 'Missing command'
Assert-PanelCase (!(Test-PanelOwner $root 8090 'java.exe' ('java -jar "'+$jar+'.old"'))) 'Lookalike jar'
function Get-PanelListener { [pscustomobject]@{HasExited=$false} }
function Invoke-RestMethod { [pscustomobject]@{app='another-app'} }
function Invoke-WebRequest { [pscustomobject]@{StatusCode=200;Content='<html>other</html>'} }
Assert-PanelCase (!(Test-PanelReady $root 8090)) 'Unrelated HTTP server'
Assert-PanelCase (!(Test-PanelReady $root 5173)) 'Unrelated site'
Write-Output '8 launcher checks passed'
