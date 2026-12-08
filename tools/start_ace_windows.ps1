[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string] $InstallDirectory,
    [ValidateSet('Vulkan0', 'CUDA0')]
    [string] $Device = 'Vulkan0',
    [ValidateRange(1, 65535)]
    [int] $RendererPort = 18137,
    [ValidateRange(1, 65535)]
    [int] $ApiPort = 18001,
    [ValidateRange(1, 24576)]
    [int] $MinimumVramMiB = 4200
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$root = (Resolve-Path -LiteralPath $InstallDirectory).Path
$renderer = Join-Path $root 'bin\ace-server.exe'
$backend = if ($Device -eq 'CUDA0') { 'ggml-cuda.dll' } else { 'ggml-vulkan.dll' }
$models = Join-Path $root 'models'
if (!(Test-Path -LiteralPath $renderer -PathType Leaf) -or
    !(Test-Path -LiteralPath (Join-Path $root "bin\$backend") -PathType Leaf) -or
    !(Test-Path -LiteralPath $models -PathType Container)) {
    throw 'Install the renderer, its GPU backend DLL and the GGUF models before launching.'
}

foreach ($port in @($RendererPort, $ApiPort)) {
    if (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue) {
        throw "Port $port is already in use."
    }
}
$python = & py.exe -3 -c 'import sys; print(sys.executable)'
if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath $python -PathType Leaf)) {
    throw 'Install Python 3 for the Windows ACE-Step bridge.'
}
$free = & nvidia-smi.exe -i 0 --query-gpu=memory.free --format=csv,noheader,nounits
if ($LASTEXITCODE -ne 0 -or [int]$free -lt $MinimumVramMiB) {
    throw "The GPU has less than $MinimumVramMiB MiB of free memory."
}

$logs = (New-Item -ItemType Directory -Path (Join-Path $root 'logs') -Force).FullName
$bridgeScript = Join-Path $root 'ace_cpp_compat.py'
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'ace_cpp_compat.py') -Destination $bridgeScript -Force

function Wait-Health([string] $Url, [System.Diagnostics.Process] $Process, [hashtable] $Headers) {
    $deadline = [DateTime]::UtcNow.AddSeconds(25)
    do {
        $Process.Refresh()
        if ($Process.HasExited) { throw "Audio service exited with code $($Process.ExitCode). See $logs." }
        try {
            $result = Invoke-WebRequest -Uri $Url -Headers $Headers -UseBasicParsing -TimeoutSec 2
            if ($result.StatusCode -eq 200) { return }
        } catch {
            Start-Sleep -Milliseconds 400
        }
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "Audio service readiness check timed out. See $logs."
}

$engine = $null
$bridge = $null
try {
    $engine = Start-Process -FilePath $renderer -WorkingDirectory $root -PassThru -WindowStyle Hidden `
        -ArgumentList @('--models', ('"' + $models + '"'), '--device', $Device, '--host', '127.0.0.1',
            '--port', "$RendererPort", '--max-batch', '1', '--max-seq', '2048',
            '--vae-chunk', '128', '--vae-overlap', '32', '--no-batch-cfg') `
        -RedirectStandardOutput (Join-Path $logs 'renderer.log') -RedirectStandardError (Join-Path $logs 'renderer.err.log')

    $upstream = "http://127.0.0.1:$RendererPort"
    Wait-Health "$upstream/health" $engine @{}
    $state = Join-Path $root "state-$ApiPort"
    $bridge = Start-Process -FilePath $python -WorkingDirectory $root -PassThru -WindowStyle Hidden `
        -ArgumentList @(('"' + $bridgeScript + '"'), '--upstream', $upstream,
            '--port', "$ApiPort", '--minimum-vram-mib', "$MinimumVramMiB", '--state-dir', ('"' + $state + '"')) `
        -RedirectStandardOutput (Join-Path $logs 'bridge.log') -RedirectStandardError (Join-Path $logs 'bridge.err.log')

    $headers = @{}
    if ($env:ACESTEP_API_KEY) { $headers.Authorization = 'Bearer ' + $env:ACESTEP_API_KEY }
    $url = "http://127.0.0.1:$ApiPort"
    Wait-Health "$url/health" $bridge $headers
    [PSCustomObject]@{ Url = $url; RendererPid = $engine.Id; BridgePid = $bridge.Id; Device = $Device; Logs = $logs }
} catch {
    if ($bridge -and !$bridge.HasExited) { Stop-Process -Id $bridge.Id }
    if ($engine -and !$engine.HasExited) { Stop-Process -Id $engine.Id }
    throw
}
