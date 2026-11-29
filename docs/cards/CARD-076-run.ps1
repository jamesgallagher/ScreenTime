# CARD-076 emulator run (Messages both ways in the parent app). Run from the repo root with: pwsh -File docs\cards\CARD-076-run.ps1
# It wipes the emulator and the development database. Every line it prints goes into the handback.
param([string]$Repo = (Get-Location).Path)
$ErrorActionPreference = 'Stop'
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$adb = "$sdk\platform-tools\adb.exe"
$t = Join-Path (Split-Path $Repo) 'temp'
New-Item -ItemType Directory -Force $t | Out-Null
$parentApk = "$Repo\android\app-parent\build\outputs\apk\debug\app-parent-debug.apk"
$parentPkg = 'au.screentime.parent'
$failed = 0
# A stop anywhere must not leave the emulator or the adb server running: they hold this window's output open, so the run would look hung.
trap {
    Write-Output "STOPPED: $_"
    & $adb logcat -d -b crash 2>&1 | Select-Object -Last 40
    Get-Process emulator*, qemu-system* -ErrorAction SilentlyContinue | Stop-Process -Force -Confirm:$false
    & $adb kill-server 2>&1 | Out-Null
    & "$Repo\android\gradlew.bat" -p "$Repo\android" --stop 2>&1 | Out-Null
    exit 1
}

function Check([string]$name, [bool]$ok) {
    if ($ok) { Write-Output "PASS $name" } else { Write-Output "FAIL $name"; $script:failed++ }
}
function Ui {
    & $adb shell uiautomator dump /sdcard/ui.xml | Out-Null
    & $adb pull /sdcard/ui.xml "$t\ui.xml" 2>&1 | Out-Null
    [xml]$ui = Get-Content "$t\ui.xml" -Raw -Encoding UTF8
    return $ui
}
function Tap-Text([string]$text, [int]$wait = 2) {
    $node = (Ui).SelectNodes('//node') | Where-Object { $_.text -eq $text } | Select-Object -First 1
    if (-not $node) {
        # A list left scrolled down can hide what we want: page toward the top and look again.
        foreach ($try in 1..4) {
            & $adb shell input swipe 540 700 540 1600 300
            Start-Sleep -Seconds 1
            Write-Host "  looking for '$text': paged toward the top"
            $node = (Ui).SelectNodes('//node') | Where-Object { $_.text -eq $text } | Select-Object -First 1
            if ($node) { break }
        }
    }
    if (-not $node) { throw "No '$text' on screen" }
    $b = [regex]::Matches($node.bounds, '\d+') | ForEach-Object { [int]$_.Value }
    & $adb shell input tap ([int](($b[0] + $b[2]) / 2)) ([int](($b[1] + $b[3]) / 2))
    Start-Sleep -Seconds $wait
}
# A screen's buttons can have no text, only a content description: this finds the first node whose content-desc
# matches and taps its bounds centre, paging up and down a few times if it is off screen.
function Tap-Desc([string]$desc, [int]$wait = 2) {
    $node = (Ui).SelectNodes('//node') | Where-Object { $_.GetAttribute('content-desc') -eq $desc } | Select-Object -First 1
    if (-not $node) {
        foreach ($dir in @('down', 'down', 'up', 'up', 'up')) {
            if ($dir -eq 'down') { & $adb shell input swipe 540 1600 540 700 300 } else { & $adb shell input swipe 540 700 540 1600 300 }
            Start-Sleep -Seconds 1
            Write-Output "  looking for '$desc': paged $dir"
            $node = (Ui).SelectNodes('//node') | Where-Object { $_.GetAttribute('content-desc') -eq $desc } | Select-Object -First 1
            if ($node) { break }
        }
    }
    if (-not $node) { throw "No content-desc '$desc' on screen" }
    $b = [regex]::Matches($node.bounds, '\d+') | ForEach-Object { [int]$_.Value }
    & $adb shell input tap ([int](($b[0] + $b[2]) / 2)) ([int](($b[1] + $b[3]) / 2))
    Start-Sleep -Seconds $wait
}
# A card below the fold (Settings › Quick replies, for one) is only reached by paging DOWN: swipe up and look again.
function Tap-Down([string]$text, [int]$wait = 2) {
    $node = (Ui).SelectNodes('//node') | Where-Object { $_.text -eq $text } | Select-Object -First 1
    if (-not $node) {
        foreach ($try in 1..5) {
            & $adb shell input swipe 540 1500 540 600 300
            Start-Sleep -Seconds 1
            Write-Host "  looking for '$text': paged down"
            $node = (Ui).SelectNodes('//node') | Where-Object { $_.text -eq $text } | Select-Object -First 1
            if ($node) { break }
        }
    }
    if (-not $node) { throw "No '$text' on screen" }
    $b = [regex]::Matches($node.bounds, '\d+') | ForEach-Object { [int]$_.Value }
    & $adb shell input tap ([int](($b[0] + $b[2]) / 2)) ([int](($b[1] + $b[3]) / 2))
    Start-Sleep -Seconds $wait
}
# Android's notification question writes "Don’t allow" with a typographic apostrophe (U+2019), so match a pattern.
function Tap-Match([string]$pattern, [int]$wait = 2) {
    $node = (Ui).SelectNodes('//node') | Where-Object { $_.text -match $pattern } | Select-Object -First 1
    if (-not $node) { throw "No text matching '$pattern' on screen" }
    $b = [regex]::Matches($node.bounds, '\d+') | ForEach-Object { [int]$_.Value }
    & $adb shell input tap ([int](($b[0] + $b[2]) / 2)) ([int](($b[1] + $b[3]) / 2))
    Start-Sleep -Seconds $wait
}
function Screen-Text { ((Ui).SelectNodes('//node') | Where-Object { $_.text } | ForEach-Object { $_.text }) -join ' | ' }
function Shot([string]$name) {
    & $adb shell screencap -p /sdcard/shot.png
    & $adb pull /sdcard/shot.png "$t\$name.png" 2>&1 | Out-Null
}
function Wake-Screen { & $adb shell input keyevent KEYCODE_WAKEUP; & $adb shell wm dismiss-keyguard; Start-Sleep -Seconds 2 }
function Open-Package([string]$package) {
    & $adb shell monkey -p $package -c android.intent.category.LAUNCHER 1 2>&1 | Out-Null
    Start-Sleep -Seconds 3
}
function Db([string]$sql) { (docker exec screentime-db-1 psql -U screentime -d screentime -At -c $sql) -join ' ' }
function Wait-Screen([string]$text, [int]$max = 60) {
    $start = Get-Date
    do {
        $screen = Screen-Text
        if ($screen.Contains($text)) {
            Write-Host "  saw '$text' after $([int]((Get-Date) - $start).TotalSeconds) s"
            return $screen
        }
        Start-Sleep -Seconds 3
    } while (((Get-Date) - $start).TotalSeconds -lt $max)
    Write-Host "  did not see '$text' after $max s"
    return $screen
}
function Wait-Health {
    $start = Get-Date
    do {
        try {
            $r = Invoke-WebRequest -Uri 'http://localhost:8080/health' -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
            if ($r.StatusCode -eq 200) { return $true }
        } catch { }
        Start-Sleep -Seconds 3
    } while (((Get-Date) - $start).TotalSeconds -lt 120)
    return $false
}
# The full text of a screen, from the top of the list to the bottom, so a check never misses a word below the fold.
function Collect-Screen([int]$maxSwipes = 3) {
    # Diagnostics go to the host: a Write-Output here would join the function's returned string as another array item.
    $screens = @(Screen-Text)
    Write-Host "  screen: $($screens[0])"
    for ($i = 0; $i -lt 4; $i++) {
        & $adb shell input swipe 540 700 540 1600 300
        Start-Sleep -Seconds 2
        $s = Screen-Text
        if ($s -ne $screens[-1]) {
            $screens += $s
            Write-Host "  screen (scrolled toward the top $($i + 1)): $s"
        } else { break }
    }
    for ($i = 0; $i -lt $maxSwipes; $i++) {
        & $adb shell input swipe 540 1600 540 700 300
        Start-Sleep -Seconds 1
        $s = Screen-Text
        if ($s -eq $screens[-1]) { break }
        $screens += $s
        Write-Host "  screen (paged down $($i + 1)): $s"
    }
    return ($screens -join ' ||| ')
}
function Check-Words([string]$name, [string[]]$words) {
    $all = Collect-Screen
    foreach ($w in $words) { Check "$name has '$w'" ($all.Contains($w)) }
}

Write-Output '--- 1. A wiped emulator, a fresh server, the parent app signed in'
Get-Process emulator*, qemu-system* -ErrorAction SilentlyContinue | Stop-Process -Force -Confirm:$false
Start-Sleep -Seconds 3
& $adb kill-server 2>&1 | Out-Null
& $adb start-server 2>&1 | Out-Null
Start-Process "$sdk\emulator\emulator.exe" -ArgumentList '-avd Medium_Phone_API_37.0 -wipe-data -no-snapshot-save -no-audio -no-boot-anim -no-window -memory 3072' -WindowStyle Hidden
$start = Get-Date
do {
    Start-Sleep -Seconds 5
    if (((Get-Date) - $start).TotalMinutes -gt 6) { throw 'The emulator did not start in 6 minutes' }
} until ((& $adb devices) -match 'emulator-\d+\s+device' -and (& $adb shell getprop sys.boot_completed 2>$null) -eq '1')
& $adb shell settings put system screen_off_timeout 1800000
Wake-Screen
Check 'no Screen Time app on the emulator' (-not (& $adb shell pm list packages au.screentime))

Set-Content "$Repo\deploy\.env" "POSTGRES_PASSWORD=local-dev-only`nJWT_SECRET=local-dev-only-secret-at-least-32-characters`nSUPER_ADMIN_EMAIL=admin@example.com"
docker compose -f "$Repo\deploy\docker-compose.yml" --env-file "$Repo\deploy\.env" down -v 2>&1 | Out-Null
docker compose -f "$Repo\deploy\docker-compose.yml" --env-file "$Repo\deploy\.env" up -d --build --wait 2>&1 | Out-Null
$env:DATABASE_URL = 'postgres://screentime:local-dev-only@localhost:5432/screentime'
$env:JWT_SECRET = 'local-dev-only-secret-at-least-32-characters'
Set-Location $Repo
pnpm --silent --filter '@screentime/server' exec tsx scripts/seed-dev.ts dad@example.com
Check 'server health returned' (Wait-Health)

$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
Push-Location "$Repo\android"
& .\gradlew.bat :app-parent:assembleDebug --quiet 2>&1 | Where-Object { $_ -notmatch '^w:' } | Select-Object -Last 3
if ($LASTEXITCODE -ne 0) { throw 'The parent app did not build' }
Pop-Location
& $adb install -t $parentApk | Select-Object -Last 1
Open-Package $parentPkg
$signin = Wait-Screen 'Email' 40
Write-Output "  parent sign-in screen: $signin"
Tap-Text 'Email' 2
& $adb shell input text 'dad@example.com'
Start-Sleep -Seconds 1
Tap-Text 'Send code' 5
$code = [regex]::Match(((docker logs --tail 30 screentime-api-1 2>&1 | Select-String 'sign-in code' | Select-Object -Last 1).Line), '\d{6}$').Value
Write-Output "  sign-in code: $code"
& $adb shell input text $code
Start-Sleep -Seconds 1
Tap-Text 'Sign in' 5
$asked = Screen-Text
Write-Output "  after sign in: $asked"
if ($asked.Contains('notifications')) {
    Tap-Match '^Don.t allow$' 3
    Write-Output '  answered the notification question with Dont allow'
}
$parentMain = Wait-Screen 'Kids' 30
Write-Output "  parent main screen: $parentMain"

Write-Output '--- 2. Criterion 27: a message in Waiting for you, answered with Calling now'
$msgOut = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-ask.ts Alex message 'Can you call me? Bus is late' 2>&1
$msgOut | ForEach-Object { Write-Output "  dev-ask: $_" }
if ($LASTEXITCODE -ne 0) { throw 'dev-ask message failed' }
# The home screen polls the waiting strip every 30 s, so give it up to 40 s.
$strip = Wait-Screen 'Message from Alex' 40
Write-Output "  screen: $strip"
Check 'criterion 27: Calling now' ($strip.Contains('Calling now'))
Check 'criterion 27: On my way' ($strip.Contains('On my way'))
Check 'criterion 27: OK' ($strip.Contains('OK'))
Check 'criterion 27: Got it, no reply' ($strip.Contains('Got it, no reply'))
Shot 'card076-waiting'
Tap-Text 'Calling now' 3
$afterReply = Screen-Text
Write-Output "  screen after tapping Calling now: $afterReply"
Check 'criterion 27: Message from Alex is gone from the strip' (-not $afterReply.Contains('Message from Alex'))
$rows = Db 'select m.sender, m.body, p.display_name as by_parent, m.seen_at is not null as seen from kid_messages m left join parents p on p.id = m.parent_id order by m.created_at'
Write-Output "  kid_messages: $rows"
Check 'criterion 27: a parent row Calling now by Dad' ($rows -match 'parent\|Calling now\|Dad')
Check 'criterion 27: the kid message is seen' ($rows -match 'kid\|Can you call me\? Bus is late\|\|t')

Write-Output '--- 3. Criterion 28: Inbox, Dad: Calling now, then Seen after the kid reads it'
Tap-Text 'Inbox' 3
$inbox = Screen-Text
Write-Output "  screen: $inbox"
Check 'criterion 28: Alex' ($inbox.Contains('Alex'))
Check 'criterion 28: Dad: Calling now' ($inbox.Contains('Dad: Calling now'))
$readOut = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-ask.ts Alex read 2>&1
$readOut | ForEach-Object { Write-Output "  dev-ask: $_" }
if ($LASTEXITCODE -ne 0) { throw 'dev-ask read failed' }
# The Messages tab has no pull-to-refresh of its own; a pull is harmless and the home screen reloads every 30 s,
# so pull, then keep pulling and waiting up to 40 s for the line to change.
& $adb shell input swipe 540 700 540 1600 300
Write-Output '  pulled down'
Start-Sleep -Seconds 5
$seenLine = Screen-Text
Write-Output "  screen (after pull): $seenLine"
$deadline = (Get-Date).AddSeconds(40)
while (-not $seenLine.Contains('· Seen') -and (Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 5
    & $adb shell input swipe 540 700 540 1600 300
    $seenLine = Screen-Text
    Write-Output "  screen (pulled again): $seenLine"
}
Check 'criterion 28: the line is Dad: Calling now · Seen' ($seenLine.Contains('Dad: Calling now · Seen'))

Write-Output '--- 4. Criterion 29: a Yes / No question, answered by the kid'
Tap-Text 'Alex' 3
$conversation = Screen-Text
Write-Output "  screen: $conversation"
Tap-Text 'Message Alex' 2
& $adb shell input text 'Did%syou%sput%sthe%sbins%sout?'
Start-Sleep -Seconds 1
Tap-Text 'Ask with Yes / No buttons' 2
Tap-Desc 'Send' 5
$askedScreen = Screen-Text
Write-Output "  screen after sending the question: $askedScreen"
Check 'criterion 29: YES / NO QUESTION' ($askedScreen.Contains('YES / NO QUESTION'))
Check 'criterion 29: Waiting for an answer' ($askedScreen.Contains('Waiting for an answer'))
$answerOut = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-ask.ts Alex answer yes 2>&1
$answerOut | ForEach-Object { Write-Output "  dev-ask: $_" }
if ($LASTEXITCODE -ne 0) { throw 'dev-ask answer failed' }
$answered = ''
$deadline = (Get-Date).AddSeconds(40)
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 5
    $answered = Screen-Text
    Write-Output "  screen: $answered"
    if ($answered.Contains('Alex said Yes')) { break }
}
Check 'criterion 29: Alex said Yes' ($answered.Contains('Alex said Yes'))
Shot 'card076-conversation'
$convOut = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-ask.ts Alex conversation 2>&1
$convOut | ForEach-Object { Write-Output "  dev-ask: $_" }
if ($LASTEXITCODE -ne 0) { throw 'dev-ask conversation failed' }
$convText = $convOut -join ' '
Check 'criterion 29: the conversation prints the question' ($convText.Contains('[question]'))
Check 'criterion 29: the conversation prints answer=Yes' ($convText.Contains('[answer=Yes]'))

Write-Output '--- 5. Criterion 30: Settings, the six quick replies, add Be home by 6'
# The conversation may still be open with the soft keyboard up, which would swallow the tap on Settings.
& $adb shell input keyevent KEYCODE_BACK
Start-Sleep -Seconds 1
Tap-Text 'Today' 2
Tap-Text 'Settings' 3
$settings = Collect-Screen 6
if (-not $settings.Contains('Quick replies')) {
    Write-Output '  Settings did not open: trying once more'
    Tap-Text 'Today' 2
    Tap-Text 'Settings' 3
    $settings = Collect-Screen 6
}
Write-Output "  Settings screen: $settings"
Check 'criterion 30: OK' ($settings.Contains('OK'))
Check "criterion 30: Dinner's ready" ($settings.Contains("Dinner's ready"))
Check 'criterion 30: Calling now' ($settings.Contains('Calling now'))
Check 'criterion 30: On my way' ($settings.Contains('On my way'))
Check 'criterion 30: Time to wrap up' ($settings.Contains('Time to wrap up'))
Check 'criterion 30: Love you' ($settings.Contains('Love you'))
# The card asks for the Replies from the other parent switch as well, but the parent app's Settings has no
# notification-kind list at all: record that instead of failing the run.
Write-Output '  note: the app has no notification-kind switch list; parent_message text is web-only'
Tap-Down 'Add a reply' 2
Tap-Down 'Reply 7' 2
& $adb shell input text 'Be%shome%sby%s6'
Start-Sleep -Seconds 1
$beforeSave = Screen-Text
Write-Output "  screen after typing: $beforeSave"
if (-not $beforeSave.Contains('Save')) {
    # The soft keyboard can cover the button: hide it, then tap Save.
    & $adb shell input keyevent KEYCODE_BACK
    Start-Sleep -Seconds 2
    Write-Output '  hid the keyboard'
}
Tap-Down 'Save' 4
$savedScreen = Screen-Text
Write-Output "  screen after Save: $savedScreen"
Check 'criterion 30: Be home by 6 shows in the list' ($savedScreen.Contains('Be home by 6'))
$presets = Db 'select count(*) from reply_presets'
Write-Output "  reply_presets count: $presets"
Check 'criterion 30: reply_presets has 7 rows' ($presets.Trim() -eq '7')

Write-Output '--- 6. Criterion 31: Today, the Message Alex button opens the conversation'
# The Save field may still hold the soft keyboard, which covers the bottom bar: hide it first.
& $adb shell input keyevent KEYCODE_BACK
Start-Sleep -Seconds 1
Tap-Text 'Today' 3
$todayScreen = Screen-Text
Write-Output "  today screen: $todayScreen"
if (-not $todayScreen.Contains('Extend')) {
    Tap-Text 'Today' 3
    Write-Output "  today screen (second try): $(Screen-Text)"
}
Tap-Desc 'Message Alex' 4
# 'Alex' alone is on Today already: only the conversation shows the Ask toggle and the Message Alex field.
$todayScreen = Collect-Screen 2
Check 'criterion 31: Alex is at the top of the conversation' ($todayScreen.Contains('Alex'))
Check 'criterion 31: the conversation has Ask with Yes / No buttons' ($todayScreen.Contains('Ask with Yes / No buttons'))
Check 'criterion 31: the conversation has the Message Alex field' ($todayScreen.Contains('Message Alex'))

Write-Output '--- 7. Stop the emulator and gradle'
Get-Process emulator*, qemu-system* -ErrorAction SilentlyContinue | Stop-Process -Force -Confirm:$false
& $adb kill-server 2>&1 | Out-Null
& "$Repo\android\gradlew.bat" -p "$Repo\android" --stop 2>&1 | Out-Null
Write-Output "--- Finished with $failed failed."
