# Shared by start and stop. Fail closed on a missing or ambiguous command line.
function Test-PanelOwner {
    param([string]$Root,[int]$Port,[string]$Name,[string]$Command)
    if (-not $Command) { return $false }
    $commandLine = $Command.Replace('/','\').Replace('\\','\')
    $base = [IO.Path]::GetFullPath($Root).TrimEnd('\')
    if ($Port -eq 8090 -and $Name -eq 'java.exe') {
        foreach ($path in @('backend\target\xray-0.1.0.jar','.runtime\panel.jar')) {
            $jar = [regex]::Escape((Join-Path $base $path))
            if ($commandLine -match ('(?:^|\s)-jar\s+"?' + $jar + '"?(?:\s|$)')) { return $true }
        }
    }
    if ($Port -eq 5173 -and $Name -eq 'node.exe') {
        $dashboard = [regex]::Escape((Join-Path $base 'frontend\serve.mjs'))
        if ($commandLine -match ('^(?:"[^"]*node(?:\.exe)?"|\S*node(?:\.exe)?)\s+"?'+$dashboard+'"?\s*$')) { return $true }
        # Recognize the previous launcher to allow an owned upgrade or stop.
        $vite = [regex]::Escape((Join-Path $base 'frontend\node_modules\vite\bin\vite.js'))
        $normalized = $commandLine.Replace('\node_modules\.bin\..\','\node_modules\')
        return ($normalized -match ('(?:^|\s)"?'+$vite+'"?(?:\s|$)'))
    }
    return $false
}

function Get-PanelListener {
    param([string]$Root,[int]$Port)
    $owners = @(Get-NetTCPConnection -State Listen -ErrorAction Stop |
        Where-Object LocalPort -eq $Port | Select-Object -ExpandProperty OwningProcess -Unique)
    if ($owners.Count -eq 0) { return }
    if ($owners.Count -ne 1) { throw "Ambiguous ownership on port $Port. Leaving it alone." }
    $ownerId = $owners[0]
    $proc = Get-Process -Id $ownerId -ErrorAction Stop
    # Associate this handle with this process before checking its command line.
    $null = $proc.Handle
    $info = Get-CimInstance Win32_Process -Filter "ProcessId=$ownerId" -ErrorAction Stop
    if ($proc.HasExited -or -not (Test-PanelOwner $Root $Port $info.Name $info.CommandLine)) {
        throw "Port $Port is occupied by an unverified process (PID $ownerId). Leaving it alone."
    }
    return $proc
}

function Test-PanelWifiRestart {
    param($Config,[datetime]$Started,[bool]$Sharing)
    if (!$Config) { return $Sharing }
    return (!$Sharing -or $Config.LastWriteTimeUtc -gt $Started.ToUniversalTime())
}

function Test-PanelReady {
    param([string]$Root,[int]$Port)
    $process = Get-PanelListener $Root $Port
    if (-not $process) { return $false }
    try {
        if ($Port -eq 8090) {
            $health = Invoke-RestMethod 'http://127.0.0.1:8090/api/health' -TimeoutSec 3 -MaximumRedirection 0
            return (!$process.HasExited -and $health.app -eq 'xray-panel')
        }
        $page = Invoke-WebRequest 'http://localhost:5173/' -UseBasicParsing -TimeoutSec 3 -MaximumRedirection 0
        return (!$process.HasExited -and $page.StatusCode -eq 200 -and $page.Headers['X-XRay-Panel'] -eq 'dashboard' -and $page.Content.Contains('id="root"'))
    } catch { return $false }
}

function Stop-PanelListener {
    param([string]$Root,[int]$Port)
    $proc=Get-PanelListener $Root $Port
    if (!$proc) { return }
    Write-Host "Stopping panel service $Port (PID $($proc.Id))."
    if (!$proc.HasExited) { $proc.Kill() }
    if (!$proc.WaitForExit(10000)) { throw "Panel service $Port has not stopped." }
}
