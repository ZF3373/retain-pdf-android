# Only use the isolated test packages on an emulator.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [string]$Gradle = "gradle",
    [string]$Adb = "adb"
)

$ErrorActionPreference = "Stop"
$package = "com.retainpdf.android.syncqa"
$class = "com.retainpdf.android.SyncPersistenceSmoke"

function Invoke-SyncAdb {
    & $Adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE)" }
}

function Invoke-SyncTests([string[]]$Methods) {
    $cases = ($Methods | ForEach-Object { "$class#$_" }) -join ","
    $report = Invoke-SyncAdb shell am instrument -w -e class $cases "$package.test/androidx.test.runner.AndroidJUnitRunner"
    $report
    if (-not ($report -match "^OK \($($Methods.Count) tests?\)$")) {
        throw "Sync instrumentation failed or skipped a case."
    }
}

Push-Location (Join-Path $PSScriptRoot "../../..")
$installed = @()
try {
    $existing = Invoke-SyncAdb shell pm list packages $package
    if ($existing -contains "package:$package" -or $existing -contains "package:$package.test") {
        throw "Smoke packages already installed. Use a clean emulator."
    }
    & $Gradle -I "$PSScriptRoot/init.gradle" -p . :app:assembleDebug :app:assembleDebugAndroidTest
    if ($LASTEXITCODE -ne 0) { throw "Smoke build failed." }

    $apk = "app/build/syncqa/outputs/apk"
    Invoke-SyncAdb install "$apk/debug/app-debug.apk"
    $installed += $package
    Invoke-SyncAdb install -t "$apk/androidTest/debug/app-debug-androidTest.apk"
    $installed += "$package.test"
    Invoke-SyncTests -Methods rollbackIsolation,receive
    Invoke-SyncAdb shell am force-stop $package
    Invoke-SyncTests -Methods reopenOffline
} finally {
    Pop-Location
    foreach ($name in $installed) {
        & $Adb -s $Serial uninstall $name
        if ($LASTEXITCODE -ne 0) { Write-Warning "Could not remove $name" }
    }
}
