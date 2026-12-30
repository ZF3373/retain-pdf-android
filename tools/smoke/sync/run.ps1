# Only use the isolated test packages on an emulator.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [string]$Gradle = "gradle",
    [string]$Adb = "adb",
    [ValidatePattern('^emulator-[0-9]+$')][string]$PeerSerial
)

$ErrorActionPreference = "Stop"
$package = "com.retainpdf.android.syncqa"
$class = "com.retainpdf.android.SyncPersistenceSmoke"
$runner = "$package.test/androidx.test.runner.AndroidJUnitRunner"

function Invoke-SyncAdb([string]$Device) {
    & $Adb -s $Device @args
    if ($LASTEXITCODE -ne 0) { throw "adb failed ($LASTEXITCODE)" }
}

function Confirm-SyncTests([string[]]$Report, [int]$Count) {
    $Report
    if (-not ($Report -match "^OK \($Count tests?\)$")) {
        throw "Sync instrumentation failed or skipped a case."
    }
}

function Invoke-SyncTests([string[]]$Methods) {
    $cases = ($Methods | ForEach-Object { "$class#$_" }) -join ","
    $report = Invoke-SyncAdb $Serial shell am instrument -w -e class $cases $runner
    Confirm-SyncTests $report $Methods.Count
}

function Test-GitHubDrive {
    # The first emulator keeps the mock repository alive while the second edits the library.
    $forward = $reverse = $null
    $job = Start-Job -ArgumentList (Get-Command $Adb).Source,$Serial,"$class#githubHost",$runner -ScriptBlock {
        param($Tool, $Device, $Case, $Runner)
        & $Tool -s $Device shell am instrument -w -e class $Case $Runner
        if ($LASTEXITCODE -ne 0) { throw "Host instrumentation failed." }
    }
    try {
        $deadline = [datetime]::UtcNow.AddSeconds(60)
        while ($true) {
            $marker = Invoke-SyncAdb $Serial shell run-as $package ls | Where-Object { $_ -match '^drive-port-[0-9]+$' }
            if ($marker) { break }
            if ($job.State -ne "Running" -or [datetime]::UtcNow -gt $deadline) {
                Receive-Job $job
                throw "Mock repository did not start."
            }
            Start-Sleep -Milliseconds 250
        }
        $port = [int]($marker -replace '^drive-port-', '')
        $forward = [int](Invoke-SyncAdb $Serial forward tcp:0 "tcp:$port")
        $reverse = [int](Invoke-SyncAdb $PeerSerial reverse tcp:0 "tcp:$forward")
        $reply = Invoke-SyncAdb $PeerSerial shell am instrument -w -e class "$class#githubPeer" -e port $reverse $runner
        Confirm-SyncTests $reply 1
        Invoke-SyncAdb $Serial shell run-as $package touch files/peer-done
        if (-not (Wait-Job $job -Timeout 30)) { throw "Timed out receiving the peer's changes." }
        Confirm-SyncTests (Receive-Job $job) 1
    } finally {
        if ($reverse) { & $Adb -s $PeerSerial reverse --remove "tcp:$reverse" }
        if ($forward) { & $Adb -s $Serial forward --remove "tcp:$forward" }
        Remove-Job $job -Force
    }
}

Push-Location (Join-Path $PSScriptRoot "../../..")
$installed = @()
try {
    if ($PeerSerial -eq $Serial) { throw "Use two different emulators." }
    $devices = @($Serial)
    if ($PeerSerial) { $devices += $PeerSerial }
    foreach ($device in $devices) {
        $existing = Invoke-SyncAdb $device shell pm list packages $package
        if ($existing -contains "package:$package" -or $existing -contains "package:$package.test") {
            throw "Smoke packages already installed. Use a clean emulator."
        }
    }
    & $Gradle -I "$PSScriptRoot/init.gradle" -p . :app:assembleDebug :app:assembleDebugAndroidTest
    if ($LASTEXITCODE -ne 0) { throw "Smoke build failed." }

    $apk = "app/build/syncqa/outputs/apk"
    foreach ($device in $devices) {
        Invoke-SyncAdb $device install "$apk/debug/app-debug.apk"
        $installed += @{Device=$device; Name=$package}
        Invoke-SyncAdb $device install -t "$apk/androidTest/debug/app-debug-androidTest.apk"
        $installed += @{Device=$device; Name="$package.test"}
    }
    if ($PeerSerial) {
        Test-GitHubDrive
        return
    }
    Invoke-SyncTests -Methods rollbackIsolation,receive
    Invoke-SyncAdb $Serial shell am force-stop $package
    Invoke-SyncTests -Methods reopenOffline
} finally {
    Pop-Location
    foreach ($item in $installed) {
        & $Adb -s $item.Device uninstall $item.Name
        if ($LASTEXITCODE -ne 0) { Write-Warning "Could not remove $($item.Name) from $($item.Device)" }
    }
}
