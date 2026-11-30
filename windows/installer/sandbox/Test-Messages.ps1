# CARD-078: proves criteria 9-13 in Windows Sandbox. The host builds (or takes) this branch's MSI,
# starts a fresh dev stack, enrols Alex's pc, then runs the guest script that reads the tray flyout
# with UI Automation. The flyout stays open from the service's --tray-open main flag: being on the
# card counts as read (SPEC 12.13), so criterion 9's read is proven with the parent message's
# read_at in the dev database, never by racing the "1 new" badge. dev-message.ts is sent at each
# step (a file in the read-only in\ folder is the go signal; the guest writes step files and
# results.txt to out\). The psql rows for criteria 10 and 11 print when the guest reports each
# step, and the guest's results.txt prints whole at the end. Run from the repo root, with Docker
# Desktop running and Windows Sandbox turned on:
#   pwsh -File windows\installer\sandbox\Test-Messages.ps1
# or with an MSI already built:
#   pwsh -File windows\installer\sandbox\Test-Messages.ps1 -Msi windows\out\msi\ScreenTime.msi
param([string]$Msi)
$ErrorActionPreference = "Stop"
$here = $PSScriptRoot
$root = Split-Path (Split-Path (Split-Path $here))
$work = "C:\Users\james\OpenCode\Testing\temp\sandbox-messages-$(Get-Date -Format yyyyMMdd-HHmmss)"
$in = Join-Path $work "in"
$out = Join-Path $work "out"
New-Item -ItemType Directory -Force $in, $out | Out-Null
$resultsFile = Join-Path $out "results.txt"
$wsbId = $null

function Stop-SandboxIfRunning {
  if ($wsbId) {
    "--- cleanup: stopping Sandbox $wsbId"
    try { wsb stop --id $wsbId 2>&1 | Out-Null } catch { }
  }
}
function Show-SandboxDiagnostics {
  if (Test-Path $resultsFile) {
    "--- guest results.txt at failure:"
    Get-Content $resultsFile
  } else {
    "--- guest results.txt: not present"
  }
  $installLog = Join-Path $out "install.log"
  if (Test-Path $installLog) {
    "--- last 40 lines of install.log:"
    Get-Content $installLog | Select-Object -Last 40
  }
}
trap {
  "--- FAILURE: $($_.Exception.Message)"
  Show-SandboxDiagnostics
  Stop-SandboxIfRunning
  exit 1
}

function Print-Results([string]$label) {
  "--- $label"
  if (Test-Path $resultsFile) { Get-Content $resultsFile } else { "(no results.txt yet)" }
}
function Wait-GuestFile([string]$name, [int]$timeoutSec) {
  $path = Join-Path $out $name
  $waited = 0
  while ($waited -lt $timeoutSec) {
    if (Test-Path $path) { return }
    Start-Sleep 2
    $waited += 2
  }
  throw "the guest never wrote $name within $timeoutSec s"
}
function Send-Message([string[]]$arguments) {
  Push-Location $root
  try {
    $output = pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-message.ts @arguments 2>&1
    foreach ($line in $output) { "  $line" }
  } finally { Pop-Location }
}
# Prints "query: <sql>" then every row; the rows are kept in $script:dbRows for the host checks.
$script:dbRows = @()
function Db([string]$sql) {
  "query: $sql"
  $script:dbRows = @(docker exec screentime-db-1 psql -U screentime -d screentime -t -A -F " | " -c $sql 2>&1 | Where-Object { "$_" -ne "" })
  foreach ($r in $script:dbRows) { "  $r" }
}

try {
  "--- 1. the MSI"
  if (-not $Msi) {
    "--- building the MSI from this branch (native AOT)"
    Push-Location (Join-Path $root "windows")
    try {
      pwsh -File installer\build-msi.ps1 -Version 0.1.900
      if ($LASTEXITCODE -ne 0) { throw "build-msi.ps1 failed with exit code $LASTEXITCODE" }
    } finally { Pop-Location }
    $Msi = Join-Path $root "windows\out\msi\ScreenTime.msi"
  }
  if (-not (Test-Path $Msi)) { throw "MSI not found at '$Msi' (build it with build-msi.ps1 or pass -Msi)" }
  "MSI: $Msi ($((Get-Item $Msi).Length) bytes)"
  Copy-Item $Msi (Join-Path $in "ScreenTime.msi")
  Copy-Item (Join-Path $here "in-sandbox-messages.ps1") $in

  "--- 2. a fresh dev stack, and Alex's enrol code"
  Push-Location $root
  try {
    Set-Content deploy\.env "POSTGRES_PASSWORD=local-dev-only`nJWT_SECRET=local-dev-only-secret-at-least-32-characters`nSUPER_ADMIN_EMAIL=admin@example.com"
    docker compose -f deploy/docker-compose.yml --env-file deploy/.env down -v 2>&1 | Out-Null
    docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --build --wait 2>&1 | Select-Object -Last 1
    $env:DATABASE_URL = "postgres://screentime:local-dev-only@localhost:5432/screentime"
    $env:JWT_SECRET = "local-dev-only-secret-at-least-32-characters"
    pnpm --filter '@screentime/server' exec tsx scripts/seed-dev.ts dad@example.com
    $code = (pnpm --silent --filter '@screentime/server' exec tsx scripts/dev-enrol-code.ts Alex pc | Select-String '\d{6}').Matches[0].Value
    Set-Content (Join-Path $in "code.txt") $code
    "enrol code for Alex's pc: $code"
  } finally { Pop-Location }

  "--- 3. the Sandbox (a window opens and runs the guest script; do not use it)"
  $wsb = Join-Path $work "run.wsb"
  Set-Content $wsb @"
<Configuration>
  <Networking>Enable</Networking>
  <MappedFolders>
    <MappedFolder><HostFolder>$in</HostFolder><SandboxFolder>C:\in</SandboxFolder><ReadOnly>true</ReadOnly></MappedFolder>
    <MappedFolder><HostFolder>$out</HostFolder><SandboxFolder>C:\out</SandboxFolder><ReadOnly>false</ReadOnly></MappedFolder>
  </MappedFolders>
  <LogonCommand><Command>powershell.exe -NoProfile -ExecutionPolicy Bypass -File C:\in\in-sandbox-messages.ps1</Command></LogonCommand>
</Configuration>
"@
  Start-Process $wsb
  $waited = 0
  while ($waited -lt 180) {
    Start-Sleep 5
    $waited += 5
    $wsbId = (wsb list 2>&1 | Select-Object -First 1)
    if ($wsbId) { $wsbId = $wsbId.Trim() }
    if ($wsbId) { break }
  }
  if (-not $wsbId) { throw "could not get the Sandbox id within 180 s" }
  "Sandbox id: $wsbId"

  "--- 4. wait for the guest to be ready (up to 900 s; the flyout stays open)"
  $waited = 0
  while ($waited -lt 900) {
    if (Test-Path (Join-Path $out "ready.txt")) { break }
    if (Test-Path (Join-Path $out "done.txt")) { throw "the guest exited early (done.txt before ready.txt)" }
    Start-Sleep 5
    $waited += 5
  }
  if (-not (Test-Path (Join-Path $out "ready.txt"))) { throw "the guest never wrote ready.txt within 900 s" }
  "the guest is ready (after $waited s)"
  Print-Results "checkpoint: guest results so far"

  "--- 5a. criterion 9: the first message, sent while the guest waits (flyout open)"
  Send-Message @("Alex", "Ten", "more", "minutes", "then", "come", "and", "set", "the", "table", "please")
  Set-Content (Join-Path $in "go9.txt") "go"
  Wait-GuestFile "step9-done.txt" 60
  Print-Results "checkpoint: guest results so far (after criterion 9)"

  "--- 5a (host). criterion 9: the parent message's read_at (poll psql every 1 s, up to 15 s)"
  $c9Sql = "select body, coalesce(read_at::text,'(null)') from kid_messages where sender='parent' and body like 'Ten more minutes%'"
  "query: $c9Sql"
  $c9Row = "(no row)"
  $c9ReadAt = $false
  for ($i = 0; $i -lt 15; $i++) {
    $rows = @(docker exec screentime-db-1 psql -U screentime -d screentime -t -A -F " | " -c $c9Sql 2>&1 | Where-Object { "$_" -ne "" })
    if ($rows.Count -gt 0) {
      $c9Row = "$($rows[0])"
      if ($c9Row -notmatch '\(null\)') { $c9ReadAt = $true; break }
    }
    Start-Sleep 1
  }
  "  $c9Row"
  if ($c9ReadAt) { "criterion 9 read_at: PASS" } else { "criterion 9 read_at: FAIL" }

  "--- 5b. criterion 10: the guest types Coming itself"
  Wait-GuestFile "step10-done.txt" 60
  $deviceId = $null
  $waited = 0
  while ($waited -lt 60) {
    Db "select id from devices where platform = 'windows'"
    if ($script:dbRows.Count -gt 0) { $deviceId = $script:dbRows[0]; break }
    Start-Sleep 2
    $waited += 2
  }
  "Sandbox PC device id: $deviceId"
  Db "select sender, body, coalesce(device_id::text,'(null)'), coalesce(seen_at::text,'(null)') from kid_messages order by created_at"
  $c10KidRows = $script:dbRows
  Db "select body, coalesce(read_at::text,'(null)') from kid_messages where sender='parent' order by created_at"
  $c10ReadRows = $script:dbRows
  # Criterion 10: the kid's "Coming" came from this PC's device, and the parent message it answers has read_at.
  $c10Kid = @($c10KidRows | Where-Object { $_ -match '^kid \| Coming \|' -and $deviceId -and $_ -match [regex]::Escape($deviceId) })
  $c10Read = @($c10ReadRows | Where-Object { $_ -match 'Ten more minutes' -and $_ -notmatch '\(null\)' })
  if ($c10Kid.Count -gt 0 -and $c10Read.Count -gt 0) {
    "criterion 10 Coming from the Sandbox PC, parent read_at set: PASS"
  } else {
    "criterion 10 Coming from the Sandbox PC, parent read_at set: FAIL"
  }
  Print-Results "checkpoint: guest results so far (after criterion 10)"

  "--- 5c. criterion 11: the question"
  Send-Message @("Alex", "--question", "Did", "you", "put", "the", "bins", "out?")
  Set-Content (Join-Path $in "go11.txt") "go"
  Wait-GuestFile "step11-done.txt" 60
  Db "select body, coalesce(answer_to::text,'(null)') from kid_messages where answer_to is not null"
  $c11AnswerRows = $script:dbRows
  Db "select id from kid_messages where question and body = 'Did you put the bins out?' order by created_at desc limit 1"
  $questionId = ""
  if ($script:dbRows.Count -gt 0) { $questionId = "$($script:dbRows[0])".Trim() }
  Db "select answer_to::text from kid_messages where answer_to is not null"
  $answerTo = ""
  if ($script:dbRows.Count -gt 0) { $answerTo = "$($script:dbRows[0])".Trim() }
  "question id: $questionId"
  "answer_to:   $answerTo"
  if ($questionId -ne "" -and $answerTo -ne "" -and $questionId -eq $answerTo) {
    $c11IdOk = $true
    "criterion 11 answer_to is the question id: PASS"
  } else {
    $c11IdOk = $false
    "criterion 11 answer_to is the question id: FAIL"
  }
  Print-Results "checkpoint: guest results so far (after criterion 11)"

  "--- 5d. criterion 12: the Messages panel"
  Set-Content (Join-Path $in "go12.txt") "go"
  Wait-GuestFile "step12-done.txt" 60
  Print-Results "checkpoint: guest results so far (after criterion 12)"
  "--- 5d (host). criterion 12: every message in the conversation is in the panel"
  Db "select body from kid_messages order by created_at"
  $c12Bodies = @($script:dbRows | ForEach-Object { "$_".Trim() })
  $panel = @()
  if (Test-Path $resultsFile) {
    $panel = @(Get-Content $resultsFile | Where-Object { $_ -match 'conversation: ' } | ForEach-Object { ($_ -split 'conversation: ', 2)[1].Trim() })
  }
  $c12Missing = @()
  foreach ($b in $c12Bodies) { if ($panel -notcontains $b) { $c12Missing += $b } }
  "  database messages: $($c12Bodies.Count); panel text lines: $($panel.Count); missing from the panel: $($c12Missing.Count)"
  foreach ($b in $c12Bodies) { "  db: $b" }
  foreach ($b in $c12Missing) { "  missing: $b" }
  if ($c12Bodies.Count -gt 0 -and $c12Missing.Count -eq 0) {
    "criterion 12 every conversation message is in the panel: PASS"
  } else {
    "criterion 12 every conversation message is in the panel: FAIL"
  }

  "--- 5e. criterion 13: the toast with the flyout closed"
  Wait-GuestFile "step13-ready.txt" 60
  Send-Message @("Alex", "Night", "love")
  Set-Content (Join-Path $in "go13.txt") "go"
  Wait-GuestFile "step13-done.txt" 60
  Print-Results "checkpoint: guest results so far (after criterion 13)"

  "--- 5f. the guest finishing"
  Wait-GuestFile "done.txt" 120
  Db "select count(*) from kid_messages"
  $countRows = $script:dbRows
} finally {
  Stop-SandboxIfRunning
}

"--- the guest's results.txt, whole:"
if (Test-Path $resultsFile) { Get-Content $resultsFile } else { "NOT RUN: no results.txt" }

"--- host checks"
$guest = @()
if (Test-Path $resultsFile) { $guest = @(Get-Content $resultsFile) }
function GuestCriterion([string]$pattern, [string]$label) {
  $found = @($guest | Where-Object { $_ -match $pattern })
  if ($found.Count -eq 0) { "$label : MISSING (no such line in the guest's results)"; return $false }
  if (@($found | Where-Object { $_ -match ": PASS$" }).Count -gt 0) { "$label : PASS"; return $true }
  "$label : FAIL"
  return $false
}
$hostFail = $false
if (-not (GuestCriterion "criterion 9 card: (PASS|FAIL)$" "criterion 9 card (guest)")) { $hostFail = $true }
if (-not (GuestCriterion "criterion 9 fetch log: (PASS|FAIL)$" "criterion 9 fetch log (guest)")) { $hostFail = $true }
if ($c9ReadAt) { "criterion 9 read_at: PASS" } else { "criterion 9 read_at: FAIL"; $hostFail = $true }
if (-not (GuestCriterion "criterion 10 sent: (PASS|FAIL)$" "criterion 10 sent (guest)")) { $hostFail = $true }
if ($c10Kid.Count -gt 0 -and $c10Read.Count -gt 0) { "criterion 10 Coming from the Sandbox PC, parent read_at set: PASS" } else { "criterion 10 Coming from the Sandbox PC, parent read_at set: FAIL"; $hostFail = $true }
if (-not (GuestCriterion "criterion 11 question answered Yes: (PASS|FAIL)$" "criterion 11 question answered Yes (guest)")) { $hostFail = $true }
if ($c11IdOk) { "criterion 11 answer_to is the question id: PASS" } else { "criterion 11 answer_to is the question id: FAIL"; $hostFail = $true }
if (-not (GuestCriterion "criterion 12 conversation panel: (PASS|FAIL)$" "criterion 12 conversation panel (guest)")) { $hostFail = $true }
if ($c12Bodies.Count -gt 0 -and $c12Missing.Count -eq 0) { "criterion 12 every conversation message is in the panel: PASS" } else { "criterion 12 every conversation message is in the panel: FAIL"; $hostFail = $true }
if (-not (GuestCriterion "criterion 13 toast: (PASS|FAIL)$" "criterion 13 toast (guest)")) { $hostFail = $true }
"  psql evidence, criterion 9 (the parent message's read_at):"
"    $c9Row"
"  psql evidence, criterion 10 (kid_messages; the device's row must be kid | Coming):"
foreach ($r in $c10KidRows) { "    $r" }
"  psql evidence, criterion 10 (parent messages; read_at must be set):"
foreach ($r in $c10ReadRows) { "    $r" }
"  psql evidence, criterion 11 (answers with answer_to):"
foreach ($r in $c11AnswerRows) { "    $r" }
"  question id: $questionId"
"  answer_to:   $answerTo"
"  psql evidence, kid_messages count after the run:"
foreach ($r in $countRows) { "    $r" }
"Sandbox PC device id: $deviceId"
$doneContent = ""
if (Test-Path (Join-Path $out "done.txt")) { $doneContent = (Get-Content (Join-Path $out "done.txt") -Raw).Trim() }
"guest done.txt: $doneContent"
if ($doneContent -eq "failed") { "--- the guest reported failure"; $hostFail = $true }
if ($hostFail) { exit 1 }
"=== done"
