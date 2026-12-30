# Run on a landscape Android tablet emulator. Only install and remove our own temporary packages.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [string]$Gradle = "gradle",
    [string]$Adb = "adb",
    [ValidatePattern('^emulator-[0-9]+$')][string]$PeerSerial,
    [switch]$SilentRecording,
    [ValidatePattern('^[A-Za-z][A-Za-z0-9]*$')][string[]]$Methods
)

$ErrorActionPreference = "Stop"
$package = "com.retainpdf.android.inkqa"
$testClass = "com.retainpdf.android.InkSmoke"

function Invoke-InkDevice([string]$Device) {
    & $Adb -s $Device @args
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE)" }
}

function Invoke-InkAdb { Invoke-InkDevice $Serial @args }

function Invoke-InkTests([string[]]$Methods, [string]$Resume = "no", [string]$Device = $Serial, [string]$Transfer = "local") {
    $classes = ($Methods | ForEach-Object { "$testClass#$_" }) -join ","
    $silent = "no"
    if ($Methods -contains "recording") {
        if (-not $SilentRecording -or -not ((Invoke-InkAdb emu avd hostmicoff) -match '^OK\s*$')) {
            throw "Host microphone isolation not confirmed. Recording test stopped."
        }
        $silent = "yes"
    }
    $report = Invoke-InkDevice $Device shell am instrument -w -e class $classes -e resume $Resume -e transfer $Transfer -e silentRecording $silent "$package.test/androidx.test.runner.AndroidJUnitRunner"
    $report
    if (-not ($report -match "^OK \($($Methods.Count) tests?\)$")) {
        throw "Ink instrumentation failed or skipped a case."
    }
}

function Test-LibraryContinue {
    Invoke-InkTests -Methods libraryContinue
    Invoke-InkAdb shell am force-stop $package
    Invoke-InkTests -Methods libraryContinue -Resume yes
}

function Test-InkTransfer([string]$ApkRoot) {
    $peerPackages = @()
    $files = "/sdcard/Android/data/$package/files"
    $work = Join-Path "app/build/inkqa" ("transfer-" + [guid]::NewGuid().ToString("N"))
    $existing = Invoke-InkDevice $PeerSerial shell pm list packages $package
    if ($existing -contains "package:$package" -or $existing -contains "package:$package.test") {
        throw "Use a separate, clean peer emulator."
    }
    New-Item -Path $work -ItemType Directory | Out-Null
    try {
        Invoke-InkTests -Methods annotationBackup -Transfer send
        Invoke-InkDevice $PeerSerial install "$ApkRoot/debug/app-debug.apk"
        $peerPackages += $package
        Invoke-InkDevice $PeerSerial install -t "$ApkRoot/androidTest/debug/app-debug-androidTest.apk"
        $peerPackages += "$package.test"
        Invoke-InkDevice $PeerSerial shell mkdir -p $files
        foreach ($file in "fixture.pdf","fixture.rpdfink") {
            Invoke-InkAdb pull "$files/$file" "$work/$file"
            Invoke-InkDevice $PeerSerial push "$work/$file" "$files/$file"
        }
        Invoke-InkTests -Device $PeerSerial -Methods annotationBackup -Transfer receive
    } finally {
        foreach ($name in $peerPackages) {
            & $Adb -s $PeerSerial uninstall $name
            if ($LASTEXITCODE -ne 0) { Write-Warning "Could not remove $name from peer" }
        }
        foreach ($file in "fixture.pdf","fixture.rpdfink") {
            $path = Join-Path $work $file
            if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path }
        }
        Remove-Item -LiteralPath $work
    }
}

Push-Location (Join-Path $PSScriptRoot "../../..")
$installed = @()
try {
    if ($PeerSerial -and ($Methods -or $SilentRecording -or $PeerSerial -eq $Serial)) {
        throw "Peer transfer requires a second emulator and runs separately from other methods."
    }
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
    if ($PeerSerial) {
        Test-InkTransfer $apk
        return
    }
    if ($Methods) {
        if ($Methods -contains "libraryContinue") { Test-LibraryContinue }
        $otherMethods = @($Methods | Where-Object { $_ -ne "libraryContinue" })
        if ($otherMethods) { Invoke-InkTests -Methods $otherMethods }
        return
    }
    Test-LibraryContinue
    Invoke-InkTests -Methods localPdfImport,librarySelection
    Invoke-InkTests -Methods readerOutline,readerScannedPages,readerSearch
    Invoke-InkTests -Methods readerImmersive,readerLinks,readerSummary,readerSummarySkins
    Invoke-InkTests -Methods fullTextCache,libraryFullText,fullTextQuestion
    Invoke-InkTests -Methods fullTextCitationSnapshot,fullTextReadingNote,fullTextFailureAndStop,termDefinition
    Invoke-InkTests -Methods libraryThumbnails,input,penDynamics,penStability,penMicroMoves,batchedPenPressure,penPressureDirections,continuousPen,isolation,twoFingerScroll,twoFingerFling,twoFingerAcrossColumns,zoomedScroll,pinchAndRotate,penZoom,workspace,tabPositions,media,landscapeAiPanel,landscapeAiModeSwitch,streamingMarkdown,streamingMath,selectedTextQuestion,selectedFormulaQuestion,selectionCancelAndInk,linkedReading,linkedUnequalHeights,linkedParagraphs,linkedDistantParagraphs,linkedSplitParagraphs,paragraphActions,stopAndRetryStream,syncedHighlights,translationHighlightGuards,persistentHighlights,manageNotes,pageQuestion,readerPaperContext,paperContextScope,failedPageHistory,annotationBackup,githubPapers,githubDrive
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
