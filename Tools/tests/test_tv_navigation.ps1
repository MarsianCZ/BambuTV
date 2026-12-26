param(
    [Parameter(Mandatory)]
    [ValidatePattern('^emulator-\d+$')]
    [string] $Serial,
    [string] $Adb = "$env:LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe",
    [ValidateRange(1, 65535)]
    [int] $UntrustedTlsPort,
    [switch] $RecoveryOnly,
    [switch] $FloatingOnly,
    [switch] $CameraOnly
)

$ErrorActionPreference = 'Stop'
$app = 'cz.marsian.bambutv'
$activity = "$app/.MainActivity"
$dumpPath = "/data/local/tmp/bambutv-ui-$PID.xml"
$middleDot = [char]0xB7
$degree = [char]0xB0

function Invoke-TvAdb {
    & $Adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "ADB failed on $Serial." }
}

function Send-RemoteKey {
    foreach ($key in $args) {
        Invoke-TvAdb shell input keyevent "KEYCODE_$key"
        Start-Sleep -Milliseconds 250
    }
}

function Read-Screen {
    for ($attempt = 0; $attempt -lt 3; $attempt++) {
        Invoke-TvAdb shell rm -f $dumpPath | Out-Null
        $result = Invoke-TvAdb shell uiautomator dump $dumpPath
        if ($result -match 'dumped to:') {
            return [xml] (Invoke-TvAdb shell cat $dumpPath)
        }
    }
    throw "Unable to read the current TV window. $result"
}

function Assert-Text($screen, [string] $text, [switch] $Absent) {
    $present = @($screen.SelectNodes('//node/@text') | Where-Object Value -EQ $text).Count -gt 0
    if ($present -eq $Absent.IsPresent) { throw "Unexpected visibility for '$text'." }
}

function Assert-Focus($screen, [string] $label) {
    $node = $screen.SelectSingleNode('//node[@focused="true"]')
    $labels = if ($node) { $node.SelectNodes('.//@text') | Where-Object Value | Select-Object -ExpandProperty Value }
    if ($label -notin $labels) {
        throw "Expected D-pad focus on '$label'. Focus was '$($labels -join ' ')'."
    }
}

function Read-Progress($screen) {
    $progress = @($screen.SelectNodes('//node/@text') | Where-Object Value -Match '^\d+%$')
    if ($progress.Count -ne 1) { throw 'Expected one active print progress value.' }
    [int] ($progress[0].Value.TrimEnd('%'))
}

function Assert-KeepAwake([bool] $Expected, [switch] $Background) {
    $windows = (Invoke-TvAdb shell dumpsys window windows) -join "`n"
    $window = $windows -split '(?m)^  Window #\d+ ' | Where-Object {
        ($_ -split "`n", 2)[0] -match ([regex]::Escape("$app/$app.MainActivity"))
    }
    if (-not $Background -and -not $window) {
        throw 'BambuTV application window is missing from WindowManager.'
    }
    if ((($window -join "`n") -match '\bKEEP_SCREEN_ON\b') -ne $Expected) {
        throw "Expected BambuTV FLAG_KEEP_SCREEN_ON to be $Expected."
    }
}

function Assert-DashboardCamera($screen) {
    $camera = $screen.SelectSingleNode('//node[@resource-id="dashboard_camera"]')
    if (!$camera -or $camera.bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
        throw 'Dashboard camera bounds were unavailable.'
    }
    $width = [int] $Matches[3] - [int] $Matches[1]
    $height = [int] $Matches[4] - [int] $Matches[2]
    if ($width -le 0 -or $height -le 0 -or $width * 9 -ne $height * 16) {
        throw "Expected an exact 16:9 dashboard camera. Measured ${width}x${height}."
    }
}

function Test-Appearance {
    Invoke-TvAdb shell am force-stop --user current $app
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Assert-DashboardCamera (Read-Screen)
    Move-To 'Start simulation' DPAD_RIGHT
    Send-RemoteKey DPAD_CENTER
    Start-Sleep -Seconds 6
    $before = Read-Progress (Read-Screen)
    Send-RemoteKey DPAD_LEFT DPAD_CENTER

    # Start on Copper even when this test is run with an existing appearance preference.
    $screen = Read-Screen
    $appearance = $null
    for ($step = 0; $step -lt 12 -and !$appearance; $step++) {
        $appearance = $screen.SelectSingleNode('//node[@focused="true"]/descendant-or-self::node[starts-with(@text,"Appearance ")]')
        if (!$appearance) {
            Send-RemoteKey DPAD_DOWN
            $screen = Read-Screen
        }
    }
    if (!$appearance) { throw 'Appearance was not reachable by D-pad.' }
    Send-RemoteKey DPAD_CENTER
    Move-To 'Copper' DPAD_LEFT
    Send-RemoteKey DPAD_CENTER
    foreach ($theme in @('Iris', 'Coral', 'Glacier', 'Mint')) {
        Send-RemoteKey DPAD_RIGHT DPAD_CENTER
        $screen = Read-Screen
        Assert-Focus $screen $theme
        Assert-Text $screen "Color theme $middleDot $theme"
    }
    Send-RemoteKey BACK
    Assert-Focus (Read-Screen) "Appearance $middleDot Mint"
    Send-RemoteKey BACK
    $screen = Read-Screen
    Assert-Focus $screen 'Setup & diagnostics'
    Assert-DashboardCamera $screen
    if ((Read-Progress $screen) -lt $before) { throw 'Selecting a theme restarted the simulation.' }

    Restart-ToSetup
    Move-To "Appearance $middleDot Mint"
    Send-RemoteKey DPAD_CENTER
    $screen = Read-Screen
    Assert-Focus $screen 'Mint'
    Assert-Text $screen "Color theme $middleDot Mint"
    Move-To 'Copper' DPAD_LEFT
    Send-RemoteKey DPAD_CENTER BACK BACK
    Write-Output 'All five themes, immediate D-pad selection, focus restoration, persistence and simulator continuity passed.'
}

function Test-KeepAwake {
    Invoke-TvAdb shell am force-stop --user current $app
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    $screen = Read-Screen
    Assert-Text $screen 'BambuTV'
    Assert-Focus $screen 'Full-screen camera'
    Assert-Text $screen 'Keep awake: Off'
    Assert-KeepAwake $false
    Move-To 'Keep awake: Off' DPAD_RIGHT
    Send-RemoteKey DPAD_CENTER
    Assert-Focus (Read-Screen) 'Keep awake: On'
    Assert-KeepAwake $true
    Move-To 'Full-screen camera' DPAD_LEFT
    Send-RemoteKey DPAD_CENTER
    Assert-Focus (Read-Screen) 'Hide telemetry'
    Assert-KeepAwake $true
    Send-RemoteKey BACK DPAD_RIGHT DPAD_CENTER
    Assert-Text (Read-Screen) 'IP address or hostname'
    Assert-KeepAwake $true
    Send-RemoteKey BACK HOME
    Assert-KeepAwake $false -Background
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Assert-Text (Read-Screen) 'Keep awake: On'
    Assert-KeepAwake $true
    Move-To 'Keep awake: On' DPAD_RIGHT
    Send-RemoteKey DPAD_CENTER
    Assert-Focus (Read-Screen) 'Keep awake: Off'
    Assert-KeepAwake $false
    Write-Output 'Keep-awake D-pad toggle, navigation, Home and actual window flags passed.'
}

function Assert-Pip([bool] $Expected) {
    for ($attempt = 0; $attempt -lt 8; $attempt++) {
        $tasks = (Invoke-TvAdb shell dumpsys activity activities) -join "`n"
        $pinned = $tasks -match '(?m)^\s*\* Task\{[^\r\n]*cz\.marsian\.bambutv[^\r\n]*mode=pinned\b'
        if ($pinned -eq $Expected) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "Expected BambuTV pinned task to be $Expected."
}

function Test-CameraZoom {
    Invoke-TvAdb shell am force-stop --user current $app
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Move-To 'Start simulation' DPAD_RIGHT
    Send-RemoteKey DPAD_CENTER
    Move-To 'Full-screen camera' DPAD_LEFT
    Send-RemoteKey DPAD_CENTER
    Assert-Focus (Read-Screen) 'Hide telemetry'
    Send-RemoteKey DPAD_LEFT DPAD_CENTER
    $screen = Read-Screen
    Assert-Focus $screen '+'
    $times = [char]0xD7
    Assert-Text $screen "1$times"
    $pan = $screen.SelectSingleNode('//node[@text="Pan"]')
    if (!$pan -or $pan.SelectNodes('ancestor-or-self::node[@enabled="false"]').Count -eq 0) {
        throw 'Pan should be disabled at 1x.'
    }

    Send-RemoteKey DPAD_CENTER DPAD_CENTER DPAD_RIGHT
    $screen = Read-Screen
    Assert-Text $screen "1.5$times"
    Assert-Text $screen 'Remaining  1h 14m'
    Assert-Focus $screen 'Pan'
    $panHint = "Pan mode $middleDot Use the D-pad $middleDot Select or Back to finish"
    Send-RemoteKey DPAD_CENTER DPAD_RIGHT DPAD_RIGHT DPAD_DOWN DPAD_DOWN DPAD_LEFT DPAD_UP
    $screen = Read-Screen
    Assert-Focus $screen 'Pan'
    Assert-Text $screen $panHint
    Send-RemoteKey DPAD_CENTER
    $screen = Read-Screen
    Assert-Focus $screen 'Pan'
    Assert-Text $screen $panHint -Absent
    Send-RemoteKey DPAD_CENTER BACK
    $screen = Read-Screen
    Assert-Focus $screen 'Pan'
    Assert-Text $screen $panHint -Absent

    Move-To ([string][char]0x2212) DPAD_LEFT
    Send-RemoteKey DPAD_CENTER
    Assert-Text (Read-Screen) "1.25$times"
    Move-To 'Reset' DPAD_RIGHT
    Send-RemoteKey DPAD_CENTER
    Assert-Text (Read-Screen) "1$times"
    Move-To '+' DPAD_LEFT
    Send-RemoteKey DPAD_CENTER DPAD_RIGHT DPAD_CENTER DPAD_RIGHT DPAD_DOWN BACK BACK
    Assert-Focus (Read-Screen) 'Zoom'
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER
    $screen = Read-Screen
    Assert-Focus $screen 'Show telemetry'
    Assert-Text $screen 'Remaining  1h 14m' -Absent
    Send-RemoteKey DPAD_CENTER BACK
    Assert-Focus (Read-Screen) 'Full-screen camera'
    Assert-Text (Read-Screen) 'Zoom' -Absent
    Send-RemoteKey DPAD_CENTER DPAD_LEFT DPAD_CENTER
    Assert-Text (Read-Screen) "1$times"
    Send-RemoteKey BACK BACK
    Assert-Focus (Read-Screen) 'Full-screen camera'
    Write-Output 'Camera zoom, pan exits, reset, reopen, telemetry toggle and D-pad focus passed.'
}

function Test-SimulatorPip {
    Invoke-TvAdb shell am force-stop --user current $app
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Assert-Focus (Read-Screen) 'Full-screen camera'
    Move-To 'Start simulation' DPAD_RIGHT
    Send-RemoteKey DPAD_CENTER
    $screen = Read-Screen
    if (-not $script:pipSupported) {
        Assert-Text $screen 'PiP' -Absent
        Write-Output 'PiP entry is hidden on this unsupported TV image.'
        return
    }
    Move-To 'Keep awake: Off' DPAD_RIGHT
    Send-RemoteKey DPAD_CENTER DPAD_RIGHT
    Assert-Focus (Read-Screen) 'PiP'
    Assert-KeepAwake $true
    $before = Read-Progress (Read-Screen)
    Send-RemoteKey DPAD_CENTER
    Assert-Pip $true
    Assert-KeepAwake $false
    Start-Sleep -Seconds 7

    # KEYCODE_WINDOW opens the system menu on the Android TV test image.
    Send-RemoteKey WINDOW DPAD_CENTER
    Assert-Pip $false
    $screen = Read-Screen
    Assert-Focus $screen 'PiP'
    Assert-Text $screen "SIMULATED $middleDot Printing"
    if ((Read-Progress $screen) -le $before) { throw 'Simulation did not advance across PiP.' }
    Assert-KeepAwake $true
    Write-Output 'System PiP entry, simulator continuity, window flag and expansion focus passed.'
}

function Assert-FloatingWindow([bool] $Expected) {
    for ($attempt = 0; $attempt -lt 12; $attempt++) {
        $windows = (Invoke-TvAdb shell dumpsys window windows) -join "`n"
        $panel = ($windows -split '(?m)^  Window #\d+ ') | Where-Object {
            ($_ -split "`n", 2)[0] -match 'BambuTV Floating monitor'
        }
        if ([bool] $panel -eq $Expected) {
            if ($Expected -and ($panel -notmatch 'NOT_FOCUSABLE' -or
                $panel -notmatch 'NOT_TOUCHABLE' -or $panel -match 'KEEP_SCREEN_ON')) {
                throw 'Floating monitor window has unexpected input or wake flags.'
            }
            return
        }
        Start-Sleep -Milliseconds 500
    }
    throw "Expected Floating monitor window visibility to be $Expected."
}

function Test-FloatingMonitor {
    # Use AppOps only for the dedicated emulator fixture. Physical TVs use Settings.
    $originalPip = ((Invoke-TvAdb shell appops get --user current $app PICTURE_IN_PICTURE) -join ' ')
    $originalOverlay = ((Invoke-TvAdb shell appops get --user current $app SYSTEM_ALERT_WINDOW) -join ' ')
    $pipMode = if ($originalPip -match '(?:PICTURE_IN_PICTURE|Default mode): (\w+)') { $Matches[1] } else { 'default' }
    $overlayMode = if ($originalOverlay -match 'SYSTEM_ALERT_WINDOW: (\w+)') { $Matches[1] } else { 'default' }
    $grantNotifications = $api -ge 33 -and
        -not (Invoke-TvAdb shell dumpsys package $app | Select-String 'POST_NOTIFICATIONS: granted=true')
    try {
        Invoke-TvAdb shell appops set --user current $app PICTURE_IN_PICTURE ignore
        Invoke-TvAdb shell appops set --user current $app SYSTEM_ALERT_WINDOW ignore
        if ($grantNotifications) { Invoke-TvAdb shell pm grant $app android.permission.POST_NOTIFICATIONS }
        Invoke-TvAdb shell am force-stop --user current $app
        Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
        Move-To 'Start simulation' DPAD_RIGHT
        Send-RemoteKey DPAD_CENTER
        Move-To 'Floating monitor' DPAD_RIGHT
        Send-RemoteKey DPAD_CENTER
        Assert-Focus (Read-Screen) 'Open Settings'
        Send-RemoteKey BACK
        Assert-FloatingWindow $false

        Invoke-TvAdb shell appops set --user current $app SYSTEM_ALERT_WINDOW allow
        Send-RemoteKey DPAD_CENTER
        Assert-Text (Read-Screen) 'Stop floating monitor'
        Assert-FloatingWindow $false
        $before = Read-Progress (Read-Screen)
        Send-RemoteKey HOME
        Assert-FloatingWindow $true
        Send-RemoteKey DPAD_DOWN DPAD_RIGHT
        Start-Sleep -Seconds 8
        Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
        Assert-FloatingWindow $false
        $screen = Read-Screen
        Assert-Text $screen "SIMULATED $middleDot Printing"
        if ((Read-Progress $screen) -le $before) { throw 'Simulation did not advance while floating.' }

        Send-RemoteKey HOME
        Assert-FloatingWindow $true
        Invoke-TvAdb shell appops set --user current $app SYSTEM_ALERT_WINDOW ignore
        Assert-FloatingWindow $false
        Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
        Assert-Text (Read-Screen) 'Floating monitor'
        Assert-Text (Read-Screen) 'Stop floating monitor' -Absent

        Invoke-TvAdb shell appops set --user current $app SYSTEM_ALERT_WINDOW allow
        Move-To 'Floating monitor' DPAD_RIGHT
        Send-RemoteKey DPAD_CENTER
        Assert-Text (Read-Screen) 'Stop floating monitor'
        Send-RemoteKey DPAD_CENTER HOME
        Assert-FloatingWindow $false

        Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
        Move-To 'Floating monitor' DPAD_RIGHT
        Send-RemoteKey DPAD_CENTER HOME
        Assert-FloatingWindow $true
        Invoke-TvAdb shell am force-stop --user current $app
        Assert-FloatingWindow $false
        Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
        Assert-Text (Read-Screen) 'Stop floating monitor' -Absent
        Write-Output 'Floating monitor permission guidance, D-pad controls, background continuity, revocation and cleanup passed.'
    } finally {
        Invoke-TvAdb shell am force-stop --user current $app
        Invoke-TvAdb shell appops set --user current $app PICTURE_IN_PICTURE $pipMode
        Invoke-TvAdb shell appops set --user current $app SYSTEM_ALERT_WINDOW $overlayMode
        if ($grantNotifications) { Invoke-TvAdb shell pm revoke $app android.permission.POST_NOTIFICATIONS }
    }
}
function Restart-ToSetup {
    Invoke-TvAdb shell am force-stop --user current $app
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Assert-Focus (Read-Screen) 'Full-screen camera'
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER
}

function Move-To([string] $Label, [string] $Direction = 'DPAD_DOWN') {
    for ($step = 0; $step -lt 8; $step++) {
        $screen = Read-Screen
        $node = $screen.SelectSingleNode('//node[@focused="true"]')
        if ($node -and ($node.SelectNodes('.//@text') | Where-Object Value -EQ $Label)) { return }
        Send-RemoteKey $Direction
    }
    Assert-Focus (Read-Screen) $Label
}

function Assert-PlayerCleanup([string] $AppProcess, [int] $MinimumAttempts, [switch] $AllowActive) {
    $playerLog = Invoke-TvAdb logcat -d "--pid=$AppProcess" -s ExoPlayerImpl:I '*:S'
    $active = 0
    $attempts = 0
    foreach ($line in $playerLog) {
        if ($line -match 'ExoPlayerImpl: Init ') {
            $active++
            $attempts++
        }
        if ($line -match 'ExoPlayerImpl: Release ') { $active-- }
        if ($active -lt 0 -or $active -gt 1) { throw 'Media3 player lifetimes overlapped.' }
    }
    if ($attempts -lt $MinimumAttempts -or ($active -ne 0 -and -not $AllowActive)) {
        throw "Expected $MinimumAttempts or more released players. Saw $attempts attempts and $active active."
    }
    $attempts
}

function Test-TerminalChannel([int] $DevicePort, [string] $TerminalLabel, [string] $OtherLabel) {
    Invoke-TvAdb reverse --no-rebind "tcp:$DevicePort" "tcp:$UntrustedTlsPort" | Out-Null
    try {
        Move-To 'Connect saved printer'
        Send-RemoteKey DPAD_CENTER
        $screen = Read-Screen
        Assert-Text $screen $TerminalLabel
        Assert-Text $screen $OtherLabel
        $process = (Invoke-TvAdb shell pidof $app).Trim()
        $before = if ($DevicePort -eq 322) { Assert-PlayerCleanup $process -MinimumAttempts 1 }
        Start-Sleep -Seconds 5
        $screen = Read-Screen
        Assert-Text $screen $TerminalLabel
        Assert-Text $screen $OtherLabel
        if ($DevicePort -eq 322 -and (Assert-PlayerCleanup $process -MinimumAttempts $before) -ne $before) {
            throw 'The terminal camera failure allowed another player attempt.'
        }
        Move-To 'Disconnect all'
        Send-RemoteKey DPAD_CENTER
    } finally {
        Invoke-TvAdb reverse --remove "tcp:$DevicePort" | Out-Null
    }
}

function Assert-TelemetryDetails([string[]] $Expected) {
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER
    $screen = Read-Screen
    Assert-Focus $screen 'Close'
    Send-RemoteKey DPAD_RIGHT
    $seen = @()
    for ($page = 0; $page -lt 12; $page++) {
        $seen += @($screen.SelectNodes('//node/@text') | ForEach-Object Value)
        if (@($Expected | Where-Object { $_ -notin $seen }).Count -eq 0) { break }
        Send-RemoteKey DPAD_CENTER
        $screen = Read-Screen
    }
    foreach ($value in $Expected) {
        if ($value -notin $seen) { throw "Telemetry details did not show '$value'." }
    }
    Send-RemoteKey BACK
    Assert-Focus (Read-Screen) 'Telemetry details'
    Send-RemoteKey DPAD_LEFT
}

function Test-SimulatorNavigation {
    Invoke-TvAdb shell am force-stop --user current $app
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    $screen = Read-Screen
    Assert-Focus $screen 'Full-screen camera'
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER
    Assert-Text (Read-Screen) 'IP address or hostname'
    Send-RemoteKey BACK
    Assert-Focus (Read-Screen) 'Setup & diagnostics'
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER
    Start-Sleep -Seconds 7
    $screen = Read-Screen
    Assert-Text $screen "SIMULATED $([char]0xB7) Printing"
    Assert-Text $screen 'Modular storage organizer with reinforced corners and interchangeable drawer dividers'
    Assert-Text $screen 'Extruder 0'
    Assert-Text $screen 'Extruder 1'
    Assert-Text $screen 'AMS 0'
    Assert-DashboardCamera $screen
    Assert-Text $screen "Tray 2 $middleDot Not detected"
    if (-not ($screen.SelectNodes('//node/@text') | Where-Object Value -Match "^Tray \d+ \(active\) $middleDot ")) {
        throw 'Expected a resolved active filament on the dashboard.'
    }
    $beforeNavigation = Read-Progress $screen
    if ($beforeNavigation -le 42) { throw 'The printing fixture did not advance.' }

    Send-RemoteKey DPAD_LEFT DPAD_LEFT DPAD_CENTER
    Assert-Focus (Read-Screen) 'Hide telemetry'
    Send-RemoteKey DPAD_CENTER
    $screen = Read-Screen
    Assert-Focus $screen 'Show telemetry'
    Assert-Text $screen 'Synthetic camera preview'
    Assert-Text $screen 'Remaining  1h 14m' -Absent

    Send-RemoteKey BACK
    Assert-Focus (Read-Screen) 'Full-screen camera'
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER
    $screen = Read-Screen
    Assert-Focus $screen 'Back to dashboard'
    Assert-Text $screen 'Retry camera' -Absent
    Assert-Text $screen 'Retry MQTT' -Absent

    Send-RemoteKey BACK
    $screen = Read-Screen
    Assert-Focus $screen 'Setup & diagnostics'
    if ((Read-Progress $screen) -lt $beforeNavigation) { throw 'Navigation restarted the simulator.' }

    Send-RemoteKey HOME
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    $screen = Read-Screen
    Assert-Text $screen "SIMULATED $([char]0xB7) Printing"
    $null = Read-Progress $screen

    # Focus can default to the first dashboard control when the activity resumes.
    $screen = Read-Screen
    $focused = $screen.SelectSingleNode('//node[@focused="true"]')
    if ($focused.SelectNodes('.//@text') | Where-Object Value -EQ 'Full-screen camera') {
        Send-RemoteKey DPAD_RIGHT
    }
    Send-RemoteKey DPAD_RIGHT
    Assert-Focus (Read-Screen) 'Stop simulation'
    Send-RemoteKey DPAD_CENTER
    Assert-Text (Read-Screen) "SIMULATED $([char]0xB7) Stopped"
    Send-RemoteKey HOME
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    $screen = Read-Screen
    Assert-Text $screen "SIMULATED $([char]0xB7) Stopped"
    Assert-Text $screen 'Synthetic camera preview' -Absent
    Write-Output 'TV navigation, focus restoration, overlay, simulator continuity and explicit stop passed.'

    Invoke-TvAdb shell am force-stop --user current $app
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Assert-Focus (Read-Screen) 'Full-screen camera'
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN
    Assert-Focus (Read-Screen) 'Start simulation'
    Send-RemoteKey DPAD_CENTER DPAD_RIGHT
    Assert-Focus (Read-Screen) 'Next'
    foreach ($scenario in @(
        'Idle', 'Paused', 'Completed', 'Printer error', 'Unknown printer state',
        'Missing telemetry', 'Stale telemetry', 'MQTT failure', 'Camera unavailable', 'Camera interrupted',
        'Partial updates', 'Job transition', 'Health clearing'
    )) {
        Send-RemoteKey DPAD_CENTER
        $screen = Read-Screen
        Assert-Text $screen "Simulator $([char]0xB7) $scenario"
        switch ($scenario) {
            'Printer error' {
                $alert = "Intervention required $middleDot Abnormal heatbed temperature"
                Send-RemoteKey BACK
                $alertScreen = Read-Screen
                Assert-Text $alertScreen $alert
                Assert-DashboardCamera $alertScreen
                Send-RemoteKey DPAD_LEFT DPAD_CENTER DPAD_CENTER
                $camera = Read-Screen
                Assert-Focus $camera 'Show telemetry'
                Assert-Text $camera $alert
                Assert-Text $camera 'Synthetic camera preview'
                Start-Sleep -Seconds 7
                Assert-Text (Read-Screen) $alert -Absent
                Send-RemoteKey BACK DPAD_RIGHT DPAD_CENTER
                Move-To 'Stop simulation'
                Send-RemoteKey DPAD_RIGHT
                Assert-TelemetryDetails @(
                    "Fatal $middleDot Intervention required $middleDot HMS_0300_0100_0001_0001 $middleDot Abnormal heatbed temperature",
                    "Warning $middleDot HMS_0700_0000_0003_0007",
                    'HMS_0700_0000_0009_0007'
                )
                $screen = Read-Screen
            }
            'Stale telemetry' {
                Assert-TelemetryDetails @(
                    "Fatal $middleDot Intervention required $middleDot HMS_0300_0100_0001_0001 $middleDot Abnormal heatbed temperature $middleDot stale"
                )
                $screen = Read-Screen
            }
            { $_ -in 'Missing telemetry', 'MQTT failure', 'Camera unavailable' } {
                Send-RemoteKey BACK
                Assert-DashboardCamera (Read-Screen)
                Send-RemoteKey DPAD_CENTER
                Move-To 'Stop simulation'
                Send-RemoteKey DPAD_RIGHT
                $screen = Read-Screen
                if ($scenario -eq 'Camera unavailable') { Assert-Text $screen 'Simulated camera unavailable' }
                if ($scenario -eq 'MQTT failure') { Assert-Text $screen 'Synthetic camera preview' }
            }
            'Camera interrupted' { Assert-Text $screen 'Simulated camera interrupted' }
            'Partial updates' {
                Send-RemoteKey BACK
                Start-Sleep -Seconds 10
                $partial = Read-Screen
                Assert-Text $partial "42% $middleDot stale"
                Assert-Text $partial "40 $($degree)C $middleDot stale / 0 $($degree)C $middleDot stale"
                if (-not ($partial.SelectNodes('//node/@text') | Where-Object Value -Match "^(218|219|220) $($degree)C / 220 $($degree)C$")) {
                    throw 'Expected a fresh extruder delta with other job and hardware fields stale.'
                }
                Send-RemoteKey DPAD_CENTER
                Move-To 'Stop simulation'
                Send-RemoteKey DPAD_RIGHT
                $screen = Read-Screen
            }
            'Job transition' {
                Send-RemoteKey BACK
                Start-Sleep -Seconds 8
                $job = Read-Screen
                Assert-Text $job 'Calibration bracket'
                Assert-Text $job '3%'
                Assert-Text $job 'Modular storage organizer with reinforced corners and interchangeable drawer dividers' -Absent
                Send-RemoteKey DPAD_CENTER
                Move-To 'Stop simulation'
                Send-RemoteKey DPAD_RIGHT
                $screen = Read-Screen
            }
            'Health clearing' {
                Send-RemoteKey BACK
                $alertScreen = Read-Screen
                Assert-Text $alertScreen $alert
                Assert-DashboardCamera $alertScreen
                Start-Sleep -Seconds 16
                Assert-Text (Read-Screen) $alert -Absent
                Send-RemoteKey DPAD_CENTER
                Move-To 'Stop simulation'
                Send-RemoteKey DPAD_RIGHT
                Assert-TelemetryDetails @("HMS $middleDot none reported", "Print errors $middleDot none reported")
                $screen = Read-Screen
            }
        }
        Assert-Focus $screen 'Next'
    }
    Send-RemoteKey DPAD_CENTER DPAD_RIGHT
    Assert-Focus (Read-Screen) 'Telemetry details'
    Send-RemoteKey DPAD_CENTER
    $screen = Read-Screen
    Assert-Focus $screen 'Close'
    Assert-Text $screen "Telemetry details $middleDot SIMULATED"
    if (-not ($screen.SelectNodes('//node/@text') | Where-Object Value -Match '^Extruder 1 .*Diameter  0\.6 mm$')) {
        throw 'Expected the second nozzle diameter in diagnostics.'
    }
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER
    $screen = Read-Screen
    Assert-Text $screen "AMS 0   $middleDot   Temperature  29.5 ${degree}C"
    Assert-Text $screen "AMS 0 $middleDot Tray 2 $middleDot Not detected"
    Send-RemoteKey BACK
    Assert-Focus (Read-Screen) 'Telemetry details'
    Send-RemoteKey DPAD_LEFT
    Assert-TelemetryDetails @('Printer Wi-Fi  -63 dBm', 'Chamber light  On',
        "AMS 0 $middleDot Humidity  34% RH", "AMS 0 $middleDot Drying  1h 16m remaining")
    Write-Output 'All simulator scenarios were reachable by D-pad.'

}

try {
    $api = [int] (Invoke-TvAdb shell getprop ro.build.version.sdk)
    $features = Invoke-TvAdb shell pm list features
    $script:pipSupported = $api -ge 34 -and 'feature:android.software.picture_in_picture' -in $features
    if (Invoke-TvAdb shell dumpsys package $app | Select-String '\bandroid\.permission\.WAKE_LOCK\b') {
        throw 'BambuTV requested the wake-lock permission.'
    }
    if ($FloatingOnly) {
        Test-FloatingMonitor
        return
    }
    if ($CameraOnly) {
        Test-CameraZoom
        return
    }
    Restart-ToSetup
    Assert-Text (Read-Screen) 'IP address or hostname'
    if (-not $RecoveryOnly) {
        Test-Appearance
        Test-KeepAwake
        Test-SimulatorPip
        Test-FloatingMonitor
        Test-CameraZoom
        Test-SimulatorNavigation
    }

    # Closed loopback ports exercise automatic retries on both live adapters.
    Invoke-TvAdb shell am force-stop --user current $app
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Assert-Focus (Read-Screen) 'Full-screen camera'
    Send-RemoteKey DPAD_RIGHT DPAD_CENTER DPAD_DOWN DPAD_CENTER
    Invoke-TvAdb shell input text 127.0.0.1
    Send-RemoteKey BACK BACK DPAD_DOWN DPAD_CENTER
    Invoke-TvAdb shell input text TEST-PRINTER
    Send-RemoteKey BACK BACK DPAD_DOWN DPAD_CENTER
    Invoke-TvAdb shell input text fixture-code
    $editor = Read-Screen
    Assert-Text $editor 'fixture-code' -Absent
    if (-not $editor.SelectSingleNode('//node[@password="true"]')) {
        throw 'Expected a password field in the LAN access code editor.'
    }
    Send-RemoteKey BACK BACK
    $screen = Read-Screen
    Assert-Text $screen 'fixture-code' -Absent
    Assert-Text $screen ([string]::new([char]0x2022, 8))
    Send-RemoteKey DPAD_DOWN DPAD_CENTER
    Start-Sleep -Seconds 4
    $screen = Read-Screen
    Assert-Text $screen "Camera reconnecting$([char]0x2026)"
    Assert-Text $screen 'Retry camera'
    Assert-Text $screen 'Retry MQTT'
    Assert-Text $screen 'Disconnect MQTT'
    $appProcess = (Invoke-TvAdb shell pidof $app).Trim()
    Send-RemoteKey BACK
    Assert-DashboardCamera (Read-Screen)
    Send-RemoteKey DPAD_LEFT DPAD_CENTER
    Assert-Text (Read-Screen) "Camera reconnecting$([char]0x2026)"
    Send-RemoteKey BACK DPAD_RIGHT DPAD_CENTER
    Assert-Text (Read-Screen) 'Retry camera'
    $null = Assert-PlayerCleanup $appProcess -MinimumAttempts 3 -AllowActive

    if ($script:pipSupported) {
        Send-RemoteKey BACK
        Move-To 'PiP' DPAD_RIGHT
        Send-RemoteKey DPAD_CENTER
        Assert-Pip $true
        $pinnedAttempts = Assert-PlayerCleanup $appProcess -MinimumAttempts 3 -AllowActive
        $after = $pinnedAttempts
        for ($second = 0; $second -lt 35 -and $after -eq $pinnedAttempts; $second++) {
            Start-Sleep -Seconds 1
            $after = Assert-PlayerCleanup $appProcess -MinimumAttempts $pinnedAttempts -AllowActive
        }
        if ($after -eq $pinnedAttempts) { throw 'Camera retries did not continue in PiP.' }
        Send-RemoteKey WINDOW DPAD_RIGHT DPAD_CENTER
        Assert-Pip $false
        $dismissedAttempts = Assert-PlayerCleanup $appProcess -MinimumAttempts $after
        Start-Sleep -Seconds 5
        if ((Assert-PlayerCleanup $appProcess -MinimumAttempts $dismissedAttempts) -ne $dismissedAttempts) {
            throw 'A camera retry started after PiP dismissal.'
        }
        Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
        Move-To 'Full-screen camera' DPAD_LEFT
        Send-RemoteKey DPAD_RIGHT DPAD_CENTER
        Assert-Text (Read-Screen) 'Retry MQTT'
        Write-Output 'Camera retry and nonoverlapping Media3 lifetimes in PiP, dismissal cleanup and MQTT return passed.'
    }

    # Backgrounding during recovery cancels scheduled players and resumes the desired channels.
    Send-RemoteKey HOME
    $backgroundAttempts = Assert-PlayerCleanup $appProcess -MinimumAttempts 3
    Start-Sleep -Seconds 5
    if ((Assert-PlayerCleanup $appProcess -MinimumAttempts 3) -ne $backgroundAttempts) {
        throw 'A camera retry started while the app was in the background.'
    }
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Start-Sleep -Seconds 2
    $screen = Read-Screen
    if (-not $screen.SelectSingleNode('//node[@text="Back to dashboard"]')) {
        Move-To 'Setup & diagnostics' DPAD_RIGHT
        Send-RemoteKey DPAD_CENTER
    }
    Assert-Text (Read-Screen) 'Retry camera'
    $resumedAttempts = Assert-PlayerCleanup $appProcess -MinimumAttempts ($backgroundAttempts + 1) -AllowActive

    Move-To 'Disconnect all'
    Send-RemoteKey DPAD_CENTER
    $screen = Read-Screen
    Assert-Text $screen 'Disconnect camera' -Absent
    Assert-Text $screen 'Disconnect MQTT' -Absent
    Assert-Text $screen 'Connect saved printer'
    $stoppedAttempts = Assert-PlayerCleanup $appProcess -MinimumAttempts $resumedAttempts
    Start-Sleep -Seconds 5
    if ((Assert-PlayerCleanup $appProcess -MinimumAttempts $stoppedAttempts) -ne $stoppedAttempts) {
        throw 'Explicit disconnect allowed another camera retry.'
    }
    Write-Output 'Loopback backoff, navigation, background recovery and explicit retry cancellation passed.'

    if ($UntrustedTlsPort) {
        Test-TerminalChannel 322 'Camera failed' 'Retry MQTT'
        Test-TerminalChannel 8883 'MQTT TLS rejected the printer certificate or serial. Manual retry required.' "Camera reconnecting$([char]0x2026)"
        Write-Output 'Terminal TLS rejection and independent retries passed on both channels.'
    }

    # Explicit disconnect lasts until the process exits.
    Send-RemoteKey HOME
    Invoke-TvAdb shell am start --user current -W -n $activity | Out-Null
    Assert-Text (Read-Screen) 'Connect saved printer'
    Restart-ToSetup
    $screen = Read-Screen
    Assert-Text $screen 'Printer address  127.0.0.1'
    Assert-Text $screen 'Printer serial  TEST-PRINTER'
    Assert-Text $screen 'Disconnect all'
    Assert-Text $screen "Camera reconnecting$([char]0x2026)"
    Assert-Text $screen 'Disconnect MQTT'
    Assert-Text $screen 'fixture-code' -Absent
    $startupProcess = (Invoke-TvAdb shell pidof $app).Trim()
    $null = Assert-PlayerCleanup $startupProcess -MinimumAttempts 1 -AllowActive

    # Start and stop simulation, then reconnect using the saved code.
    Move-To 'Start simulation'
    Send-RemoteKey DPAD_CENTER
    Assert-Text (Read-Screen) 'Synthetic camera preview'
    Assert-Focus (Read-Screen) 'Stop simulation'
    Send-RemoteKey DPAD_CENTER
    Assert-Text (Read-Screen) 'Connect saved printer'
    Move-To 'Connect saved printer' DPAD_UP
    Send-RemoteKey DPAD_CENTER
    Assert-Text (Read-Screen) 'Disconnect all'

    # Change the address through the on-screen editor and save with a newly entered code.
    Move-To 'Edit printer'
    Send-RemoteKey DPAD_CENTER
    Assert-Focus (Read-Screen) '127.0.0.1'
    Send-RemoteKey DPAD_CENTER MOVE_END DEL
    Invoke-TvAdb shell input text 2
    Send-RemoteKey BACK BACK DPAD_DOWN DPAD_DOWN DPAD_CENTER
    Invoke-TvAdb shell input text edited-fixture
    Send-RemoteKey BACK BACK
    Assert-Text (Read-Screen) 'edited-fixture' -Absent
    Assert-Text (Read-Screen) ([string]::new([char]0x2022, 8))
    Move-To 'Save and connect'
    Send-RemoteKey DPAD_CENTER
    Assert-Text (Read-Screen) 'Printer address  127.0.0.2'
    Restart-ToSetup
    Assert-Text (Read-Screen) 'Printer address  127.0.0.2'

    Move-To 'Forget printer'
    Send-RemoteKey DPAD_CENTER
    Assert-Focus (Read-Screen) 'Cancel'
    Send-RemoteKey BACK
    Assert-Text (Read-Screen) 'Printer address  127.0.0.2'
    Move-To 'Forget printer'
    Send-RemoteKey DPAD_CENTER DPAD_RIGHT
    Assert-Focus (Read-Screen) 'Forget'
    Send-RemoteKey DPAD_CENTER
    Assert-Text (Read-Screen) 'IP address or hostname'
    Restart-ToSetup
    $screen = Read-Screen
    Assert-Text $screen 'IP address or hostname'
    Assert-Text $screen 'Disconnect all' -Absent
    Assert-Text $screen 'Connect saved printer' -Absent
    Write-Output 'Persistent startup, masked editing, simulator isolation, reconnect and confirmed deletion passed.'
} finally {
    Invoke-TvAdb shell rm -f $dumpPath | Out-Null
}
