param([ValidateRange(1024, 65535)][int]$Port = 25973)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path
$run = Join-Path $root ('build\aim-integration\' + [Guid]::NewGuid().ToString('N'))
$pack = Join-Path $PSScriptRoot 'pack'
$processes = @()

Push-Location -LiteralPath $root
try {
    foreach ($role in 'caster', 'observer') {
        $client = Join-Path $run $role
        New-Item -ItemType Directory -Path "$client\resourcepacks" -Force | Out-Null
        Copy-Item -LiteralPath $pack -Destination "$client\resourcepacks\aimcheck" -Recurse
        $settings = @(
            'resourcePacks:["vanilla","mod_resources","file/aimcheck"]',
            'incompatibleResourcePacks:[]', 'pauseOnLostFocus:false', 'fullscreen:false',
            'enableVsync:false', 'maxFps:260', 'renderDistance:16', 'guiScale:1', 'particles:1', 'biomeBlendRadius:0'
        )
        $optionKeys = ($settings | ForEach-Object { ($_ -split ':', 2)[0] }) -join '|'
        $localOptions = 'run\client\options.txt'
        if (Test-Path -LiteralPath $localOptions) {
            $settings += Get-Content -LiteralPath $localOptions | Where-Object { $_ -notmatch "^($optionKeys):" }
        }
        $settings | Set-Content -LiteralPath "$client\options.txt"
    }
    New-Item -ItemType Directory -Path "$run\server\world\datapacks" -Force | Out-Null
    Copy-Item -LiteralPath $pack -Destination "$run\server\world\datapacks\aimcheck" -Recurse
    @(
        'server-ip=127.0.0.1', "server-port=$Port", 'online-mode=false', 'enforce-secure-profile=false', 'spawn-protection=0',
        'level-type=minecraft\:flat', 'generate-structures=false', 'view-distance=8', 'simulation-distance=6'
    ) | Set-Content -LiteralPath "$run\server\server.properties"
    'eula=true' | Set-Content -LiteralPath "$run\server\eula.txt"

    Write-Output "Integration logs: $run"
    & .\gradlew.bat :createAimServerLaunchScript :createAimCasterLaunchScript :createAimObserverLaunchScript `
        --offline --no-daemon --no-configuration-cache --console=plain --max-workers=1 `
        --init-script "$PSScriptRoot\launch.gradle" "-PaimTestRun=$run" "-PaimTestPort=$Port"
    if ($LASTEXITCODE -ne 0) { throw "Could not prepare the two-client test" }

    $serverLog = "$run\server\logs\latest.log"
    foreach ($side in 'Server', 'Observer', 'Caster') {
        $sideDir = Join-Path $run ($side.ToLowerInvariant())
        $process = Start-Process -FilePath $env:ComSpec -ArgumentList "/d /c build\moddev\runAim$side.cmd" `
            -WorkingDirectory $root -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput "$sideDir\stdout.log" -RedirectStandardError "$sideDir\stderr.log"
        $processes += $process
        if ($side -eq 'Server') {
            $ready = $false
            for ($i = 0; $i -lt 45 -and !$process.HasExited; $i++) {
                if ((Test-Path -LiteralPath $serverLog) -and (Select-String -LiteralPath $serverLog -SimpleMatch 'For help, type' -Quiet)) {
                    $ready = $true
                    break
                }
                Start-Sleep -Seconds 1
            }
            if (!$ready) { throw "Test server failed to open the loopback port. See $sideDir\stdout.log" }
        }
    }
    for ($i = 0; $i -lt 95 -and !$processes[0].HasExited; $i++) {
        if (Test-Path -LiteralPath "$run\server-pass") { break }
        Start-Sleep -Seconds 1
    }
    if (!(Test-Path -LiteralPath "$run\server-pass")) { throw "Two-client aim test failed. See $serverLog" }
    $caster = Get-Content -LiteralPath "$run\caster-pass"
    $observer = Get-Content -LiteralPath "$run\observer-pass"
    if ($caster -ne $observer) { throw 'Late observer received a different muzzle' }
    foreach ($process in $processes) {
        if (!$process.WaitForExit(15000)) { throw 'A test process failed to stop after the test' }
    }
    foreach ($role in 'server', 'caster', 'observer') {
        Select-String -LiteralPath "$run\$role\logs\latest.log" -Pattern 'AIM_' | ForEach-Object { $_.Line }
    }
} finally {
    foreach ($process in $processes) {
        if (!$process.HasExited) { & taskkill.exe /PID $process.Id /T /F | Out-Null }
    }
    Pop-Location
}
