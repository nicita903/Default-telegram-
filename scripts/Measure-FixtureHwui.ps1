param(
    [Parameter(Mandatory)] [string] $Serial,
    [Parameter(Mandatory)] [string] $OutputDirectory,
    [string] $Adb = "adb",
    [ValidateRange(1, 10)] [int] $Iterations = 3
)

$ErrorActionPreference = 'Stop'
$app = 'com.vector.messenger'
$activity = "$app/.performance.PerformanceFixtureActivity"
$output = New-Item -ItemType Directory -Force -Path $OutputDirectory

function Device {
    & $Adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "ADB command failed with exit code $LASTEXITCODE" }
}

$screen = Device shell wm size | Select-Object -Last 1
if ($screen -notmatch '(\d+)x(\d+)') { throw 'Could not read the portrait display size.' }
$thermals = Device shell dumpsys thermalservice | Select-String 'Thermal Status'
$model = Device shell getprop ro.product.model
$display = Device shell dumpsys display | Select-String 'renderFrameRate|mActiveModeId' | Select-Object -First 4
@($model, $screen, $thermals, $display) | Set-Content (Join-Path $output.FullName 'device.txt')
$results = foreach ($scenario in @('chats', 'conversation')) {
    for ($i = 1; $i -le $Iterations; $i++) {
        Device shell am force-stop $app
        $token = [Guid]::NewGuid().ToString('N')
        $launch = Device shell am start -W -n $activity --es scenario $scenario --es scrollRun $token
        if (($launch -join ' ') -notmatch 'Status: ok') { throw "Cannot launch fixture: $launch" }
        Start-Sleep -Milliseconds 650
        $foreground = Device shell dumpsys activity activities | Select-String 'topResumedActivity'
        if (($foreground -join ' ') -notmatch 'PerformanceFixtureActivity') {
            throw 'Fixture is not in the foreground. Unlock the phone and keep it awake.'
        }
        Device shell dumpsys gfxinfo $app reset | Out-Null
        $completed = $false
        for ($poll = 0; $poll -lt 24; $poll++) {
            Start-Sleep -Milliseconds 250
            if ((Device logcat -d -s 'DefaultFixture:I') -match "scroll-complete=$token") { $completed = $true; break }
        }
        if (!$completed) { throw 'Fixture did not finish its eight scrolls.' }
        $frames = Device shell dumpsys gfxinfo $app
        $summary = $frames | Select-String 'Total frames rendered|Janky frames:|percentile:|Number Frame deadline missed:' |
            ForEach-Object { $_.Line }
        $launch | Set-Content (Join-Path $output.FullName "$scenario-$i-startup.txt")
        $summary | Set-Content (Join-Path $output.FullName "$scenario-$i-hwui.txt")
        [pscustomobject]@{ scenario = $scenario; run = $i; startup = $launch; hwui = $summary }
    }
}
$results | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $output.FullName 'hwui.json')
Device shell dumpsys meminfo $app | Select-String 'TOTAL PSS|TOTAL RSS|Native Heap|Dalvik Heap|Graphics' |
    Set-Content (Join-Path $output.FullName 'memory-after.txt')
