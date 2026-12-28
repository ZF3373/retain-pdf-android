# Run on a landscape Android tablet emulator. Only install and remove our own temporary packages.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [string]$Gradle = "gradle",
    [string]$Adb = "adb",
    [switch]$SilentRecording
)

$ErrorActionPreference = "Stop"
$package = "com.retainpdf.android.inkqa"
$testClass = "com.retainpdf.android.InkSmoke"

function Invoke-InkAdb {
    & $Adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE)" }
}

function Invoke-InkTests([string[]]$Methods, [string]$Resume = "no") {
    $classes = ($Methods | ForEach-Object { "$testClass#$_" }) -join ","
    $silent = "no"
    if ($Methods -contains "recording") {
        if (-not $SilentRecording -or -not ((Invoke-InkAdb emu avd hostmicoff) -match '^OK\s*$')) {
            throw "Host microphone isolation not confirmed. Recording test stopped."
        }
        $silent = "yes"
    }
    $report = Invoke-InkAdb shell am instrument -w -e class $classes -e resume $Resume -e silentRecording $silent "$package.test/androidx.test.runner.AndroidJUnitRunner"
    $report
    if (-not ($report -match "^OK \($($Methods.Count) tests?\)$")) {
        throw "Ink instrumentation failed or skipped a case."
    }
}

Push-Location (Join-Path $PSScriptRoot "../../..")
$installed = @()
try {
    $existing = Invoke-InkAdb shell pm list packages $package
    if ($existing -contains "package:$package" -or $existing -contains "package:$package.test") {
        throw "Smoke packages already installed. Use a clean emulator."
    }
    $rotation = Invoke-InkAdb shell wm user-rotation
    & $Gradle -I "$PSScriptRoot/init.gradle" -p . :app:assembleDebug :app:assembleDebugAndroidTest
    if ($LASTEXITCODE -ne 0) { throw "Smoke build failed." }

    $apk = "app/build/inkqa/outputs/apk"
    Invoke-InkAdb install "$apk/debug/app-debug.apk"
    $installed += $package
    Invoke-InkAdb install -t "$apk/androidTest/debug/app-debug-androidTest.apk"
    $installed += "$package.test"
    Invoke-InkTests -Methods input,penDynamics,penStability,batchedPenPressure,penPressureDirections,continuousPen,isolation,twoFingerScroll,twoFingerFling,twoFingerAcrossColumns,zoomedScroll,pinchAndRotate,penZoom,workspace,tabPositions,media,landscapeAiPanel,landscapeAiModeSwitch,streamingMarkdown,streamingMath,selectedTextQuestion,selectedFormulaQuestion,selectionCancelAndInk,linkedReading,linkedUnequalHeights,linkedParagraphs,linkedDistantParagraphs,linkedSplitParagraphs,paragraphActions,stopAndRetryStream,syncedHighlights,translationHighlightGuards,persistentHighlights
    if ($SilentRecording) { Invoke-InkTests -Methods recording }
    Invoke-InkTests -Methods reopen
    Invoke-InkAdb shell am force-stop $package
    Invoke-InkTests -Methods reopen -Resume yes
} finally {
    Pop-Location
    if ($installed.Count -gt 0) {
        foreach ($name in $installed) {
            & $Adb -s $Serial uninstall $name
            if ($LASTEXITCODE -ne 0) { Write-Warning "Could not remove $name" }
        }
        if ($rotation -match '^lock ([0-3])$') { & $Adb -s $Serial shell wm user-rotation lock $Matches[1] }
    }
}
