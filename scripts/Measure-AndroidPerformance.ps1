param(
    [Parameter(Mandatory)] [string] $Serial,
    [Parameter(Mandatory)] [string] $OutputDirectory,
    [string] $Adb = "adb",
    [string] $Method = "",
    [switch] $DryRun,
    [switch] $GenerateProfile
)

$ErrorActionPreference = "Stop"
$app = "com.vector.messenger"
$runner = "com.vector.messenger.macrobenchmark/androidx.test.runner.AndroidJUnitRunner"
$output = New-Item -ItemType Directory -Force -Path $OutputDirectory
$remote = "/sdcard/Android/media/com.vector.messenger.macrobenchmark/default-" + [Guid]::NewGuid().ToString("N")

function Invoke-Device {
    & $Adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "ADB command failed with exit code $LASTEXITCODE" }
}

function Save-Environment($Name) {
    @(
        "Model: $(Invoke-Device shell getprop ro.product.model)"
        "Android: $(Invoke-Device shell getprop ro.build.version.release)"
        "Compilation: Ignore (preserves installed ART state)"
        Invoke-Device shell dumpsys display | Select-String 'mActiveModeId|mRefreshRate|renderFrameRate|mActiveMode='
        Invoke-Device shell dumpsys thermalservice | Select-String 'Thermal Status'
        Invoke-Device shell dumpsys meminfo $app | Select-String 'TOTAL PSS|TOTAL RSS|Native Heap|Dalvik Heap|Graphics'
        Invoke-Device shell dumpsys cpuinfo | Select-String ("/" + [regex]::Escape($app) + ":")
    ) | Set-Content -LiteralPath (Join-Path $output.FullName "environment-$Name.txt")
}

Save-Environment "before"
$options = @("-e", "additionalTestOutputDir", $remote)
$className = if ($GenerateProfile) { "DefaultBaselineProfile" } else { "DefaultBenchmark" }
$testClass = "com.vector.messenger.macrobenchmark.$className"
if ($Method) { $testClass += "#$Method" }
$options += @("-e", "class", $testClass)
if ($DryRun) { $options += @("-e", "androidx.benchmark.dryRunMode.enable", "true") }
$result = Invoke-Device shell am instrument -w @options $runner
$result | Tee-Object -FilePath (Join-Path $output.FullName "instrumentation.txt")
Save-Environment "after"
Invoke-Device shell dumpsys gfxinfo $app |
    Select-String 'Total frames rendered|Janky frames:|percentile:|Number Frame deadline missed' |
    Set-Content -LiteralPath (Join-Path $output.FullName "hwui.txt")
if (($result -join "`n") -notmatch '(?m)^OK \(\d+ tests?\)') {
    throw "Instrumentation did not report success. See instrumentation.txt."
}
if (!$DryRun) { Invoke-Device pull $remote $output.FullName }
