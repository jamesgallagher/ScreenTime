# CARD-077 emulator run (criteria 8 to 12): the kid app as Device Owner, enrolled as Alex's phone, with Alex's
# Phone allowance at 0 so the phone is blocked from the start. Run from the repo root with:
#   $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
#   pwsh -File docs\cards\CARD-077-run.ps1 2>&1 | Tee-Object -FilePath ..\temp\card077-bob-out.txt
# It wipes the emulator and the development database. Every line it prints goes into the handback.
param([string]$Repo = (Get-Location).Path)
$ErrorActionPreference = 'Stop'
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$adb = "$sdk\platform-tools\adb.exe"
$t = Join-Path (Split-Path $Repo) 'temp'
New-Item -ItemType Directory -Force $t | Out-Null
$kidApk = "$Repo\android\app-kid\build\outputs\apk\debug\app-kid-debug.apk"
$kidPkg = 'au.screentime.kid'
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
# The Messages button can read "Messages" or "Messages · 2 new", so match a pattern.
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
function Focus { ((& $adb shell dumpsys window | Select-String 'mCurrentFocus') -join ' ').Trim() }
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
# The buzz is in the vibrator service's dump: `dumpsys vibrator_manager` on this Android, `dumpsys vibrator` if
# that service name prints nothing. Returns the lines; no Write-Output inside, like the other string helpers.
function Vibrator-Dump {
    $d = & $adb shell dumpsys vibrator_manager 2>&1
    if (-not $d -or [string]::IsNullOrWhiteSpace(($d -join "`n"))) { $d = & $adb shell dumpsys vibrator 2>&1 }
    return @($d)
}

Write-Output '--- 1. A wiped emulator'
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

Write-Output '--- 2. A fresh server, seeded'
Set-Content "$Repo\deploy\.env" "POSTGRES_PASSWORD=local-dev-only`nJWT_SECRET=local-dev-only-secret-at-least-32-characters`nSUPER_ADMIN_EMAIL=admin@example.com"
docker compose -f "$Repo\deploy\docker-compose.yml" --env-file "$Repo\deploy\.env" down -v 2>&1 | Out-Null
docker compose -f "$Repo\deploy\docker-compose.yml" --env-file "$Repo\deploy\.env" up -d --build --wait 2>&1 | Out-Null
$env:DATABASE_URL = 'postgres://screentime:local-dev-only@localhost:5432/screentime'
$env:JWT_SECRET = 'local-dev-only-secret-at-least-32-characters'
Set-Location $Repo
pnpm --silent --filter '@screentime/server' exec tsx scripts/seed-dev.ts dad@example.com
Check 'server health returned' (Wait-Health)

Write-Output '--- 3. The kid app as Device Owner, enrolled as Alex phone, Alex out of time'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
Push-Location "$Repo\android"
& .\gradlew.bat :app-kid:assembleDebug --quiet 2>&1 | Where-Object { $_ -notmatch '^w:' } | Select-Object -Last 3
if ($LASTEXITCODE -ne 0) { throw 'The kid app did not build' }
Pop-Location
& $adb install -t $kidApk | Select-Object -Last 1
foreach ($try in 1..8) {
    $said = (& $adb shell dpm set-device-owner au.screentime.kid/.admin.KidDeviceAdminReceiver 2>&1) -join "`n"
    if ($said -match '^Success') { Write-Output "  Device Owner on try $try"; break }
    Write-Output "  try ${try}: not yet"
    Start-Sleep -Seconds 20
}
& $adb shell cmd appops set au.screentime.kid GET_USAGE_STATS allow
& $adb logcat -c
# Alex's Phone allowance: the card allows a negative dev-grant or the schedule. The schedule it is: zero every
# day's phoneMin. A `dev-grant.ts Alex phone -1440` would leave the day 1440 minutes in debt, and the +30 grant
# of criterion 12 would still owe 1410, so the phone would stay blocked; zeroing the schedule keeps that exact
# command (`dev-grant.ts Alex phone 30`) the one that unblocks.
$zeroed = Db "update schedule_versions set days = (select jsonb_agg(jsonb_set(d, '{phoneMin}', '0'::jsonb)) from jsonb_array_elements(days) d) where kid_id = (select id from kids where name = 'Alex') returning kid_id"
Write-Output "  schedule_versions zeroed (kid_id): $zeroed"
Write-Output "  Alex's days now: $(Db "select days from schedule_versions where kid_id=(select id from kids where name='Alex')")"
$link = (pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-enrol-code.ts Alex phone | Select-String 'screentime://\S+').Matches[0].Value
Write-Output "  enrolment link: $link"
& $adb shell "am start -W -a android.intent.action.VIEW -d '$link' au.screentime.kid" | Out-Null
Start-Sleep -Seconds 4
Tap-Text 'Yes' 5
Write-Output "  screen after the enrolment tap: $(Screen-Text)"
Wake-Screen   # the build and the server took minutes; make sure the screen is on for the block screen.
$block3 = Wait-Screen 'New time tomorrow' 60
Write-Output "  block screen: $block3"
Check 'Alex phone is blocked: Out of Phone time, New time tomorrow' ($block3.Contains('Out of Phone time') -and $block3.Contains('New time tomorrow'))

Write-Output '--- 4. Criterion 8: blocked, the card and one buzz'
Wake-Screen   # insurance: the buzz needs the screen on, and the block screen must be the one in front.
$dumpBefore = @(Vibrator-Dump)
$beforeLines = @($dumpBefore | Where-Object { "$_" -match 'au\.screentime\.kid' })
if ($beforeLines.Count -gt 0) { $beforeLines | ForEach-Object { Write-Output "  vibrator before: $_" } }
else { Write-Output '  vibrator before: no au.screentime.kid lines in the dump' }
$buzzBefore = $beforeLines.Count
Write-Output "  vibrator lines mentioning au.screentime.kid before the message: $buzzBefore"
$msg8 = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-message.ts Alex Dinner in 10 minutes 2>&1
$msg8 | ForEach-Object { Write-Output "  dev-message: $_" }
if ($LASTEXITCODE -ne 0) { throw 'dev-message Dinner in 10 minutes failed' }
$card8 = Wait-Screen 'Dinner in 10 minutes' 10
Write-Output "  block screen: $card8"
Check 'criterion 8: the block screen card shows Dinner in 10 minutes' ($card8.Contains('Dinner in 10 minutes'))
Check 'criterion 8: the card offers Write back…' ($card8.Contains('Write back…'))
Shot 'card077-blocked-card'
$dumpAfter = @(Vibrator-Dump)
$afterLines = @($dumpAfter | Where-Object { "$_" -match 'au\.screentime\.kid' })
if ($afterLines.Count -gt 0) { $afterLines | ForEach-Object { Write-Output "  vibrator after: $_" } }
else { Write-Output '  vibrator after: no au.screentime.kid lines in the dump' }
Write-Output '  the last 25 lines of the vibrator dump:'
$dumpAfter | Select-Object -Last 25 | ForEach-Object { Write-Output "  | $_" }
$buzzAfter = $afterLines.Count
Write-Output "  vibrator lines mentioning au.screentime.kid after the message: $buzzAfter (before the message: $buzzBefore)"
Check 'criterion 8: exactly one more vibration since the step began' ($buzzAfter -eq ($buzzBefore + 1))

Write-Output '--- 5. Criterion 9: OK, thanks'
Tap-Text 'OK, thanks' 3
Write-Output "  screen after the tap: $(Screen-Text)"
$rows9 = ''
$deadline9 = (Get-Date).AddSeconds(20)
do {
    $rows9 = Db 'select sender, body, read_at is not null as read from kid_messages order by created_at'
    Write-Output "  db: $rows9"
    if (($rows9 -match 'kid\|OK, thanks') -and ($rows9 -match 'parent\|Dinner in 10 minutes\|t')) { break }
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline9)
Write-Output "  kid_messages at the end of criterion 9: $rows9"
Check 'criterion 9: a kid row with the body OK, thanks' ($rows9 -match 'kid\|OK, thanks')
Check 'criterion 9: the parent message Dinner in 10 minutes is read' ($rows9 -match 'parent\|Dinner in 10 minutes\|t')

Write-Output '--- 6. Criterion 10: a Yes / No question'
$q10 = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-message.ts Alex --question 'Did you put the bins out?' 2>&1
$q10 | ForEach-Object { Write-Output "  dev-message: $_" }
if ($LASTEXITCODE -ne 0) { throw 'dev-message question failed' }
$card10 = Wait-Screen 'DAD IS ASKING' 35
Write-Output "  block screen: $card10"
Check 'criterion 10: the card says DAD IS ASKING' ($card10.Contains('DAD IS ASKING'))
Check 'criterion 10: the card offers Yes' ($card10.Contains('Yes'))
Check 'criterion 10: the card offers No' ($card10.Contains('No'))
Shot 'card077-question'
Tap-Text 'Yes' 3
Write-Output "  screen after the tap: $(Screen-Text)"
$rows10 = ''
$deadline10 = (Get-Date).AddSeconds(20)
do {
    $rows10 = Db 'select m.body, m.answer_to is not null as linked, q.body as question from kid_messages m left join kid_messages q on q.id = m.answer_to where m.answer_to is not null'
    Write-Output "  db: $rows10"
    if ($rows10 -match 'Yes\|t\|Did you put the bins out\?') { break }
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline10)
Write-Output "  the answers at the end of criterion 10: $rows10"
Check 'criterion 10: the answer Yes is linked to the question' ($rows10 -match 'Yes\|t\|Did you put the bins out\?')

Write-Output '--- 7. Criterion 11: the Messages sheet'
Tap-Match '^Messages' 3
$sheet11 = Wait-Screen 'They both see what you send' 10
Write-Output "  sheet: $sheet11"
Shot 'card077-sheet'   # taken as the sheet opens, before the swipes page the list.
# The sheet opens scrolled to the newest message and the four fit on this screen, so no swipe: swiping down
# anywhere in it dismisses the modal sheet, which would lose the field below.
$all11 = Screen-Text
Write-Output "  the sheet: $all11"
Check 'criterion 11: the sheet has Dinner in 10 minutes' ($all11.Contains('Dinner in 10 minutes'))
Check 'criterion 11: the sheet has OK, thanks' ($all11.Contains('OK, thanks'))
Check 'criterion 11: the sheet has Did you put the bins out?' ($all11.Contains('Did you put the bins out?'))
Check 'criterion 11: the sheet has Yes' ($all11.Contains('Yes'))
Check 'criterion 11: the sheet says They both see what you send' ($all11.Contains('They both see what you send'))
# The kid's own words: focus the field by its "0/160" suffix (or, empty, its "Write to Dad" placeholder), type,
# hide the keyboard, then Send.
$field = (Ui).SelectNodes('//node') | Where-Object { ($_.text -match '^0/160$') -or ($_.text -like '*Write to Dad*') } | Select-Object -First 1
if (-not $field) { throw 'No message field on the sheet' }
$fb = [regex]::Matches($field.bounds, '\d+') | ForEach-Object { [int]$_.Value }
& $adb shell input tap ([int](($fb[0] + $fb[2]) / 2)) ([int](($fb[1] + $fb[3]) / 2))
Start-Sleep -Seconds 2
# %s is the space: "Home%ssoon" types "Home soon" ("Home%soon" loses the s to the escape).
& $adb shell input text 'Home%ssoon'
Start-Sleep -Seconds 1
& $adb shell input keyevent KEYCODE_BACK
Start-Sleep -Seconds 2
Write-Output "  screen after typing Home soon and hiding the keyboard: $(Screen-Text)"
Tap-Desc 'Send' 3
Write-Output "  screen after Send: $(Screen-Text)"
$rows11 = ''
$deadline11 = (Get-Date).AddSeconds(20)
do {
    $rows11 = Db 'select sender, body from kid_messages order by created_at'
    Write-Output "  db: $rows11"
    if ($rows11 -match 'kid\|Home soon') { break }
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline11)
Write-Output "  kid_messages at the end of criterion 11: $rows11"
Check 'criterion 11: a kid row with the body Home soon' ($rows11 -match 'kid\|Home soon')
& $adb shell input keyevent KEYCODE_BACK
Start-Sleep -Seconds 2
Write-Output "  screen after closing the sheet: $(Screen-Text)"

Write-Output '--- 8. Criterion 12: not blocked, a notification, then read'
$grant12 = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-grant.ts Alex phone 30 2>&1
$grant12 | ForEach-Object { Write-Output "  dev-grant: $_" }
if ($LASTEXITCODE -ne 0) { throw 'dev-grant Alex phone 30 failed' }
# "Ask for more time" is on the app home screen too, so its absence cannot mean the block screen is gone: the
# block screen's own line is "New time tomorrow", and the app home screen greets with "Hi Alex".
$screen12 = ''
$deadline12 = (Get-Date).AddSeconds(30)
do {
    $screen12 = Screen-Text
    Write-Output "  screen: $screen12"
    if (-not $screen12.Contains('New time tomorrow')) { break }
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline12)
Check 'criterion 12: the block screen is gone after the grant' (-not $screen12.Contains('New time tomorrow'))
Check 'criterion 12: the app home screen shows' ($screen12.Contains('Hi Alex'))
Wake-Screen   # insurance before going to the launcher.
& $adb shell input keyevent KEYCODE_HOME
Start-Sleep -Seconds 2
Write-Output "  focus: $(Focus)"
$night12 = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-message.ts Alex Night love 2>&1
$night12 | ForEach-Object { Write-Output "  dev-message: $_" }
if ($LASTEXITCODE -ne 0) { throw 'dev-message Night love failed' }
& $adb logcat -c
# Not blocked, and the dev server has no Firebase, so only the service's idle sync - every 5 minutes - picks the
# message up: be patient (up to 400 s). Each poll prints where it stands; the matching block when it is there.
$dumpFound = ''
$found12 = $false
$notifStart = Get-Date
$deadline12n = (Get-Date).AddSeconds(400)
do {
    $dump12 = @(& $adb shell dumpsys notification --noredact 2>&1)
    $joined12 = $dump12 -join "`n"
    $lines12 = @($dump12 | Where-Object { "$_" -match 'Night love|au\.screentime\.kid' })
    $age12 = [int]((Get-Date) - $notifStart).TotalSeconds
    if ($joined12.Contains('Night love')) {
        $found12 = $true
        $dumpFound = $joined12
        Write-Output "  the notification is there after $age12 s:"
        $lines12 | ForEach-Object { Write-Output "  | $_" }
        # Android 37 prints the extras as "android.title=String (Dad)"; older prints "android.title=Dad".
        $dump12 | Where-Object { "$_" -match 'android\.(title|text)=' } | ForEach-Object { Write-Output "  | $_" }
        break
    }
    $records12 = @($dump12 | Where-Object { "$_" -match 'NotificationRecord\(' -and "$_" -match 'au\.screentime\.kid' })
    $read12 = Db "select body, read_at from kid_messages where sender = 'parent' order by created_at"
    Write-Output "  poll at $age12 s: no Night love yet; kid app notification records: $($records12.Count); db parent rows: $read12"
    $records12 | ForEach-Object { Write-Output "  | $_" }
    Start-Sleep -Seconds 5
} while ((Get-Date) -lt $deadline12n)
Check 'criterion 12: a notification with title Dad and text Night love' ($found12 -and ($dumpFound -match 'android\.title=(String \()?Dad') -and ($dumpFound -match 'android\.text=(String \()?Night love'))
if (-not $found12) {
    Write-Output '  the notification dump had no Night love; the kid app log (KidService) follows:'
    & $adb logcat -d -s KidService:V *:S 2>&1 | Select-Object -Last 80 | ForEach-Object { Write-Output "  log| $_" }
}
Check 'criterion 12: the notification carries the msg: tag' ($dumpFound.Contains('msg:'))
Shot 'card077-notification'
Wake-Screen   # the phone sat on the launcher for minutes; make sure the screen is on before the app is opened.
Open-Package $kidPkg
$home12 = Wait-Screen 'Night love' 60
Write-Output "  main screen: $home12"
Check 'criterion 12: the main screen card shows Night love' ($home12.Contains('Night love'))
# The card reads the message as soon as it shows, and a read cancels the notification.
$gone12 = $false
$goneStart = Get-Date
$deadline12g = (Get-Date).AddSeconds(120)
do {
    $dump12g = @(& $adb shell dumpsys notification --noredact 2>&1)
    $joined12g = $dump12g -join "`n"
    $glines12 = @($dump12g | Where-Object { "$_" -match 'Night love|au\.screentime\.kid' })
    $gage12 = [int]((Get-Date) - $goneStart).TotalSeconds
    if (-not $joined12g.Contains('Night love')) {
        $gone12 = $true
        Write-Output "  Night love is gone from the notifications after $gage12 s:"
        $glines12 | ForEach-Object { Write-Output "  | $_" }
        break
    }
    Write-Output "  poll at $gage12 s: Night love is still posted"
    Start-Sleep -Seconds 5
} while ((Get-Date) -lt $deadline12g)
Check 'criterion 12: the notification is cancelled once the message is read' ($gone12)
Write-Output '  the kid app log since the Night love message (KidService):'
& $adb logcat -d -s KidService:V *:S 2>&1 | Select-Object -Last 60 | ForEach-Object { Write-Output "  log| $_" }

Write-Output '--- 9. Cleanup'
Get-Process emulator*, qemu-system* -ErrorAction SilentlyContinue | Stop-Process -Force -Confirm:$false
& $adb kill-server 2>&1 | Out-Null
& "$Repo\android\gradlew.bat" -p "$Repo\android" --stop 2>&1 | Out-Null
Write-Output "--- Finished with $failed failed."
