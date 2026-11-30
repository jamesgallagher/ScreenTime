# CARD-078: runs inside Windows Sandbox at logon (as its administrator, WDAGUtilityAccount).
# Proves criteria 9-13: a parent message shows on the flyout's card (the flyout stays open from
# the service's --tray-open main flag; being on the card counts as read, so the host proves the
# read with the parent message's read_at in the dev database, and the "1 new" badge is only ever
# printed as evidence, never asserted), the kid replies "Coming" from the card's reply box,
# answers the Yes/No question, the Messages panel lists the conversation, and with the flyout
# closed a toast line lands in tray.log. The service EventLog line "messages: fetched" is the
# fetch proof for criterion 9. Every step's real output goes to C:\out\results.txt, which the
# host prints whole. Runs under Windows PowerShell 5.1 inside the Sandbox: no ?? or pwsh-only
# syntax, and no non-ASCII literals anywhere (the file is UTF-8 without BOM, which 5.1 would
# read as ANSI, so any non-ASCII literal would be mangled).
$results = "C:\out\results.txt"
function Say([string]$text) { Add-Content $results "$(Get-Date -Format HH:mm:ss) $text" -Encoding UTF8 }
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
Add-Type -Namespace W -Name T -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)] public static extern System.IntPtr FindWindow(string c, string w);
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern bool PostMessageW(System.IntPtr h, uint m, System.IntPtr w, System.IntPtr l);
'@
Add-Type -Namespace W -Name K -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll")] public static extern void keybd_event(System.Byte vk, System.Byte scan, System.UInt32 flags, System.IntPtr extra);
'@
$A = [System.Windows.Automation.AutomationElement]

$exe = "C:\Program Files\ScreenTime\ScreenTime.Service.exe"
$trayExe = "C:\Program Files\ScreenTime\Tray\ScreenTime.Tray.exe"
$serviceKey = "HKLM:\SYSTEM\CurrentControlSet\Services\ScreenTime"
$trayLog = Join-Path $env:LOCALAPPDATA "ScreenTime\tray.log"

Set-Content $results "sandbox messages run at $(Get-Date -Format o) as $(whoami), session $((Get-Process -Id $PID).SessionId)" -Encoding UTF8

function Run([string]$path, [string[]]$arguments) {
  $p = Start-Process $path -ArgumentList $arguments -Wait -PassThru -NoNewWindow -RedirectStandardOutput C:\out\cmd.txt -RedirectStandardError C:\out\cmd-err.txt
  foreach ($line in (Get-Content C:\out\cmd.txt, C:\out\cmd-err.txt -ErrorAction SilentlyContinue)) { if ($line.Trim()) { Say "  $($line.Trim())" } }
  $p.ExitCode
}

# Find the tray flyout: top-level window whose ProcessId is the ScreenTime.Tray.exe pid and Name "Screen Time".
function TrayPid {
  foreach ($p in (Get-Process -Name ScreenTime.Tray -ErrorAction SilentlyContinue)) { return $p.Id }
  0
}
function Flyout {
  $trayProcId = TrayPid
  if (-not $trayProcId) { return $null }
  foreach ($w in $A::RootElement.FindAll("Children", [System.Windows.Automation.Condition]::TrueCondition)) {
    try {
      if ($w.Current.Name -eq "Screen Time" -and $w.Current.ProcessId -eq $trayProcId -and -not $w.Current.IsOffscreen) { return $w }
    } catch { }
  }
  $null
}
# Post the tray icon's toggle message (0x8001): opens a closed flyout, closes an open one.
function OpenFlyout {
  $hwnd = [W.T]::FindWindow("ScreenTime.TrayIcon", "ScreenTime.TrayIcon")
  if ($hwnd -eq [IntPtr]::Zero) { Say "    FindWindow returned 0 (HWND not found)"; return $false }
  Say "    FindWindow returned HWND=$hwnd"
  [W.T]::PostMessageW($hwnd, 0x8001, [IntPtr]1, [IntPtr]0x400) | Out-Null
  $true
}
# Make sure the flyout is open: if absent, post the message and retry up to 5 times.
function EnsureFlyout {
  for ($i = 0; $i -lt 5; $i++) {
    $w = Flyout
    if ($w) { return $w }
    $posted = OpenFlyout
    Say "    (flyout absent; posted=$posted; retry $($i+1)/5)"
    Start-Sleep 1
  }
  $null
}
function El($window, [string]$id) {
  if (-not $window) { return $null }
  try { return $window.FindFirst("Descendants", (New-Object System.Windows.Automation.PropertyCondition($A::AutomationIdProperty, $id))) } catch { return $null }
}
function Press([string]$id) {
  $w = Flyout
  $e = El $w $id
  if (-not $e) { Say "  Press($id): not found"; return $false }
  try { $e.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke(); return $true } catch { Say "  Press($id): invoke failed: $($_.Exception.Message)"; return $false }
}
# InvokePattern on the visible element whose Name is $name, anywhere in the flyout (the card's
# Yes/No/Send buttons have Name, not AutomationId, and MessageCard is a Border, which has no
# automation peer of its own, so its children are found from the window).
function PressName([string]$name) {
  $w = Flyout
  if (-not $w) { Say "  PressName($name): no flyout"; return $false }
  $b = $null
  try {
    foreach ($e in $w.FindAll("Descendants", (New-Object System.Windows.Automation.PropertyCondition($A::NameProperty, $name)))) {
      try { if (-not $e.Current.IsOffscreen) { $b = $e; break } } catch { }
    }
  } catch { }
  if (-not $b) { Say "  PressName($name): not found (visible)"; return $false }
  try { $b.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke(); Say "  PressName($name): invoked"; return $true } catch { Say "  PressName($name): invoke failed: $($_.Exception.Message)"; return $false }
}
# Every visible TextBlock Name in the flyout, so the results show the card's or the panel's words.
$textCondition = New-Object System.Windows.Automation.PropertyCondition($A::ControlTypeProperty, [System.Windows.Automation.ControlType]::Text)
function VisibleTexts($window) {
  $out = @()
  if (-not $window) { return $out }
  try {
    foreach ($e in $window.FindAll("Descendants", $textCondition)) {
      try {
        if (-not $e.Current.IsOffscreen -and $e.Current.Name) { $out += $e.Current.Name }
      } catch { }
    }
  } catch { }
  $out
}
function CardTexts($window) { return (VisibleTexts $window) }
# The card is a Border with no automation peer: the card is on screen when its CardBody TextBlock is.
function CardShown($window) {
  $body = El $window "CardBody"
  if (-not $body) { return $false }
  try { return (-not $body.Current.IsOffscreen) } catch { return $false }
}
function CardBodyText($window) {
  $body = El $window "CardBody"
  if (-not $body) { return "(no CardBody)" }
  try { return $body.Current.Name } catch { return "(CardBody unreadable)" }
}
# Letters only, typed with keybd_event (a fallback for a reply box without ValuePattern).
function Type-Text([string]$text) {
  foreach ($ch in $text.ToCharArray()) {
    $vk = [int][char]::ToUpper($ch)
    if ([char]::IsUpper($ch)) { [W.K]::keybd_event(0x10, 0, 0, [IntPtr]::Zero) }
    [W.K]::keybd_event($vk, 0, 0, [IntPtr]::Zero)
    Start-Sleep -Milliseconds 20
    [W.K]::keybd_event($vk, 0, 2, [IntPtr]::Zero)
    if ([char]::IsUpper($ch)) { [W.K]::keybd_event(0x10, 0, 2, [IntPtr]::Zero) }
    Start-Sleep -Milliseconds 20
  }
}
# The send happened when the card has collapsed, or the reply box is cleared, or the conversation list shows the kid's own 'Coming'.
function Send-Sign {
  $w = Flyout
  if (-not $w) { return $false }
  try {
    if (-not (CardShown $w)) { return $true }
    $replyEl = El $w "CardReplyBox"
    if ($replyEl) {
      $t = ""
      try { $t = $replyEl.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value } catch { $t = $replyEl.Current.Name }
      if ($t -eq "") { return $true }
    }
    if ((VisibleTexts $w) -contains "Coming") { return $true }
  } catch { }
  $false
}

Say "=== 1. install"
$code = (Start-Process msiexec.exe -ArgumentList @("/i", "C:\in\ScreenTime.msi", "/qn", "/l*v", "C:\out\install.log") -Wait -PassThru).ExitCode
Say "msiexec install exit $code"
Say "files: $(Test-Path $exe) service, $(Test-Path $trayExe) tray"
# The MSI creates no event-log source, so the .NET EventLog provider has nowhere to write the
# service's Information lines (criterion 9's fetch proof). Register it here, as the Sandbox's admin.
try {
  if (-not [System.Diagnostics.EventLog]::SourceExists("ScreenTime")) {
    New-EventLog -LogName Application -Source ScreenTime
    Say "event source ScreenTime: registered"
  } else {
    Say "event source ScreenTime: already there"
  }
} catch { Say "event source ScreenTime: could not register ($($_.Exception.Message))" }

Say "=== 2. gateway health and enrol"
$gateway = (Get-NetIPConfiguration | Where-Object IPv4DefaultGateway | Select-Object -First 1).IPv4DefaultGateway.NextHop
Say "gateway: $gateway"
try {
  $health = Invoke-WebRequest "http://${gateway}:8080/health" -UseBasicParsing -TimeoutSec 5
  Say "server health: $($health.StatusCode) $($health.Content)"
} catch {
  Say "server health: FAILED ($($_.Exception.Message))"
}
if (Test-Path C:\in\code.txt) {
  $enrolCode = (Get-Content C:\in\code.txt).Trim()
  $exit = Run $exe @("enrol", "--server", "http://${gateway}:8080", "--code", $enrolCode, "--user", $env:USERNAME)
  Say "enrol exit $exit"
} else {
  Say "C:\in\code.txt missing; enrol skipped"
}

Say "=== 3. service flags: session 1, dry-lock, tray-open main"
try {
  Set-ItemProperty $serviceKey ImagePath "`"$exe`" --session 1 --dry-lock --tray-open main"
  Say "service ImagePath: $((Get-ItemProperty $serviceKey).ImagePath)"
} catch { Say "Set-ItemProperty failed: $($_.Exception.Message)" }
try { Restart-Service ScreenTime; Say "Restart-Service ScreenTime completed" } catch { Say "Restart-Service failed: $($_.Exception.Message)" }

# Poll up to 120 s: service Running, exactly one tray in session 1, and the flyout open from --tray-open main.
$flyoutUp = $false
for ($i = 0; $i -lt 24; $i++) {
  $svc = Get-Service ScreenTime -ErrorAction SilentlyContinue
  $svcState = if ($svc) { $svc.Status.ToString() } else { "(no service)" }
  $trays = @(Get-CimInstance Win32_Process -Filter "Name = 'ScreenTime.Tray.exe'" | Where-Object { $_.SessionId -eq 1 })
  $w = Flyout
  Say "  poll $($i+1)/24: service=$svcState, tray count in session 1 = $($trays.Count), flyout=$([bool]$w)"
  if ($svcState -eq "Running" -and $trays.Count -eq 1 -and $w) { $flyoutUp = $true; break }
  if ($svcState -eq "Running" -and $trays.Count -eq 1 -and -not $w -and (($i + 1) % 6 -eq 0)) {
    $posted = OpenFlyout
    Say "    (no flyout from --tray-open main; posted toggle=$posted)"
  }
  Start-Sleep 5
}
if (-not $flyoutUp) {
  Say "  no flyout after 120 s; one EnsureFlyout attempt"
  $w = EnsureFlyout
  if ($w) { $flyoutUp = $true }
}
Say "flyout up: $flyoutUp (it stays open: being on the card counts as read)"

Say "=== 4. signal ready, with the flyout open"
Set-Content C:\out\ready.txt "ready"
Say "ready.txt written"

Say "=== 5. criterion 9: a message arrives on the open flyout"
$goSeen = $false
for ($i = 0; $i -lt 24; $i++) {
  if (Test-Path C:\in\go9.txt) { $goSeen = $true; Say "go9.txt seen after $($i * 5) s"; break }
  Start-Sleep 5
}
if (-not $goSeen) { Say "go9.txt never appeared within 120 s" }

$expectedBody = "Ten more minutes then come and set the table please"
$samples = @()
$c9Card = $false
$cardEvidence = @()
$sw = [System.Diagnostics.Stopwatch]::StartNew()
for ($i = 0; $i -lt 300; $i++) {
  $cardVisible = $false
  $body = "(no flyout)"
  $button = "(no flyout)"
  $texts = @()
  try {
    $w = Flyout
    if ($w) {
      if (CardShown $w) {
        $cardVisible = $true
        $body = CardBodyText $w
        $texts = CardTexts $w
      } else {
        $body = "(card hidden)"
      }
      $buttonEl = El $w "MessagesButton"
      if ($buttonEl) { $button = $buttonEl.Current.Name } else { $button = "(no MessagesButton)" }
    }
  } catch { }
  $key = "card=$body; button=$button"
  if ($samples -notcontains $key) {
    $samples += $key
    Say "  sample at $($sw.ElapsedMilliseconds) ms: cardVisible=$cardVisible $key"
    if ($texts.Count -gt 0) { Say "    card texts: $($texts -join ' | ')" }
  }
  if ($cardVisible -and $body -eq $expectedBody) {
    $c9Card = $true
    $cardEvidence = $texts
    Say "  card with the right body seen at $($sw.ElapsedMilliseconds) ms"
    Say "  MessagesButton Name at the match: '$button' (evidence only)"
    break
  }
  Start-Sleep -Milliseconds 50
}
if ($cardEvidence.Count -gt 0) {
  Say "  card texts at the match:"
  foreach ($t in $cardEvidence) { Say "  card text: $t" }
} else {
  Say "  (no card texts: the card never showed the right body within 15 s)"
}

$c9Fetch = $false
try {
  $events = Get-EventLog -LogName Application -Source ScreenTime -Newest 200 -ErrorAction Stop
  $hits = @($events | Where-Object { $_.Message -and $_.Message -like "*messages: fetched*" } | Select-Object -First 3)
  if ($hits.Count -gt 0) {
    $c9Fetch = $true
    foreach ($e in $hits) {
      $msg = $e.Message
      if ($msg.Length -gt 200) { $msg = $msg.Substring(0, 200) }
      Say "  eventlog fetch: $($e.TimeGenerated.ToString('HH:mm:ss')) $msg"
    }
  } else {
    Say "  eventlog: no 'messages: fetched' line in the newest 60 ScreenTime events"
  }
} catch { Say "  EventLog query failed: $($_.Exception.Message)" }

if ($c9Card) { Say "criterion 9 card: PASS" } else { Say "criterion 9 card: FAIL" }
if ($c9Fetch) { Say "criterion 9 fetch log: PASS" } else { Say "criterion 9 fetch log: FAIL" }
Set-Content C:\out\step9-done.txt "done"

Say "=== 6. criterion 10: reply 'Coming' from the card"
$replySet = $false
$w = Flyout
$reply = El $w "CardReplyBox"
if (-not $reply) {
  Say "  CardReplyBox: not found (flyout=$([bool]$w))"
} else {
  Say "  CardReplyBox: Name='$($reply.Current.Name)' IsOffscreen=$($reply.Current.IsOffscreen)"
  try { $reply.SetFocus(); Say "  SetFocus ok" } catch { Say "  SetFocus failed: $($_.Exception.Message)" }
  $setOk = $false
  try {
    $vp = $reply.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern)
    $vp.SetValue("Coming")
    $setOk = $true
    Say "  ValuePattern.SetValue('Coming') ok"
  } catch { Say "  ValuePattern missing or failed: $($_.Exception.Message)" }
  if (-not $setOk) {
    Say "  falling back to typing 'Coming' with keybd_event"
    try { Type-Text "Coming"; $setOk = $true } catch { Say "  typing failed: $($_.Exception.Message)" }
  }
  if ($setOk) { $replySet = $true }
}
$readBack = ""
$fw = Flyout
$reply2 = El $fw "CardReplyBox"
if ($reply2) {
  try { $readBack = $reply2.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value } catch { $readBack = $reply2.Current.Name }
}
Say "  reply box text read back: '$readBack'"

$entered = $false
if ($replySet) {
  [W.K]::keybd_event(0x0D, 0, 0, [IntPtr]::Zero)
  Start-Sleep -Milliseconds 30
  [W.K]::keybd_event(0x0D, 0, 2, [IntPtr]::Zero)
  Say "  Enter (VK_RETURN) sent"
  for ($i = 0; $i -lt 100; $i++) {
    if (Send-Sign) { $entered = $true; Say "  send sign after Enter at $($i * 100) ms"; break }
    Start-Sleep -Milliseconds 100
  }
  if (-not $entered) {
    Say "criterion 10: used the Send button because Enter did nothing"
    $pressed = PressName "Send"
    Say "  PressName('Send'): $pressed"
    for ($i = 0; $i -lt 100; $i++) {
      if (Send-Sign) { $entered = $true; Say "  send sign after the Send button at $($i * 100) ms"; break }
      Start-Sleep -Milliseconds 100
    }
  }
}
$c10 = ($replySet -and $entered)
if ($c10) { Say "criterion 10 sent: PASS" } else { Say "criterion 10 sent: FAIL" }
Set-Content C:\out\step10-done.txt "done"

Say "=== 7. criterion 11: the question and its Yes"
$go11 = $false
for ($i = 0; $i -lt 24; $i++) {
  if (Test-Path C:\in\go11.txt) { $go11 = $true; Say "go11.txt seen after $($i * 5) s"; break }
  Start-Sleep 5
}
if (-not $go11) { Say "go11.txt never appeared within 120 s" }

$questionBody = "Did you put the bins out?"
$qCard = $false
$asking = $false
for ($i = 0; $i -lt 150; $i++) {
  $cardVisible = $false
  $body = ""
  $texts = @()
  try {
    $w = Flyout
    if ($w) {
      if (CardShown $w) {
        $cardVisible = $true
        $body = CardBodyText $w
        $texts = CardTexts $w
      }
    }
  } catch { }
  if ($cardVisible -and $body -eq $questionBody) { $qCard = $true }
  if ($texts -contains "DAD IS ASKING") { $asking = $true }
  if ($qCard -and $asking) { Say "  question card seen at $($i * 100) ms"; break }
  Start-Sleep -Milliseconds 100
}
Say "  question card body '$questionBody' seen: $qCard"
Say "  DAD IS ASKING seen: $asking"
$wNow = Flyout
foreach ($t in (CardTexts $wNow)) { Say "  card text: $t" }
$yesPressed = $false
if ($qCard -and $asking) { $yesPressed = PressName "Yes" }
Say "  PressName('Yes'): $yesPressed"
$saidYes = $false
for ($i = 0; $i -lt 100; $i++) {
  $w = Flyout
  if ($w) {
    foreach ($t in (CardTexts $w)) {
      if ($t -like "*You said Yes*") { $saidYes = $true; Say "  card text at $($i * 100) ms: $t"; break }
    }
  }
  if ($saidYes) { break }
  Start-Sleep -Milliseconds 100
}
# 'You said Yes' is evidence only: answering collapses the card (TrayModel.AnswerAsync appends the
# kid's "Yes"), so that line lives in a conversation bubble, not on this card. The database row and
# the answer_to id (checked by the host) are criterion 11's proof.
Say "  'You said Yes' on the card: $saidYes (evidence only)"
$c11 = ($qCard -and $asking -and $yesPressed)
if ($c11) { Say "criterion 11 question answered Yes: PASS" } else { Say "criterion 11 question answered Yes: FAIL" }
Set-Content C:\out\step11-done.txt "done"

Say "=== 8. criterion 12: the Messages panel"
$go12 = $false
for ($i = 0; $i -lt 24; $i++) {
  if (Test-Path C:\in\go12.txt) { $go12 = $true; Say "go12.txt seen after $($i * 5) s"; break }
  Start-Sleep 5
}
if (-not $go12) { Say "go12.txt never appeared within 120 s" }
$w = EnsureFlyout
$pressedMessages = $false
if ($w) { $pressedMessages = Press "MessagesButton" } else { Say "  no flyout for the Messages panel" }
Say "  MessagesButton invoke: $pressedMessages"
Start-Sleep -Milliseconds 500
$bubbles = @()
# ConversationList is a StackPanel, which has no automation peer of its own: the bubbles are the
# flyout's visible TextBlocks once the Messages panel is up. Poll a moment for the panel to switch.
for ($i = 0; $i -lt 20; $i++) {
  $w2 = Flyout
  if ($w2) { $bubbles = VisibleTexts $w2 } else { Say "  no flyout when reading the conversation" }
  if ($bubbles -contains "Coming") { break }
  Start-Sleep -Milliseconds 250
}
Say "  visible TextBlocks in the Messages panel: $($bubbles.Count)"
foreach ($b in $bubbles) { Say "  conversation: $b" }
$wanted = @("Ten more minutes then come and set the table please", "Coming", "Did you put the bins out?", "Yes")
$allFour = $true
foreach ($b in $wanted) {
  if ($bubbles -contains $b) {
    Say "criterion 12 body '$b': PASS"
  } else {
    Say "criterion 12 body '$b': FAIL"
    $allFour = $false
  }
}
Say "message bubbles: $($bubbles.Count)"
$c12Ok = $allFour
if ($c12Ok) { Say "criterion 12 conversation panel: PASS" } else { Say "criterion 12 conversation panel: FAIL" }
Set-Content C:\out\step12-done.txt "done"

Say "=== 9. criterion 13: the toast with the flyout closed"
$closedToast = $false
$w = Flyout
if ($w) {
  $posted = OpenFlyout
  Say "  posted toggle to close the flyout: $posted"
  for ($i = 0; $i -lt 100; $i++) {
    if (-not (Flyout)) { $closedToast = $true; break }
    Start-Sleep -Milliseconds 100
  }
} else {
  $closedToast = $true
  Say "  (the flyout was already closed)"
}
Say "flyout closed for the toast: $closedToast"
Set-Content C:\out\step13-ready.txt "ready"
Say "step13-ready.txt written"

$go13 = $false
for ($i = 0; $i -lt 12; $i++) {
  if (Test-Path C:\in\go13.txt) { $go13 = $true; Say "go13.txt seen after $($i * 5) s"; break }
  Start-Sleep 5
}
if (-not $go13) { Say "go13.txt never appeared within 60 s" }

$toast = $false
for ($i = 0; $i -lt 30; $i++) {
  try {
    if (Test-Path $trayLog) {
      $hits = @(Select-String -Path $trayLog -Pattern "toast: Dad: Night love" -ErrorAction SilentlyContinue)
      if ($hits.Count -gt 0) {
        $toast = $true
        foreach ($h in $hits) { Say "  tray.log: $($h.Line)" }
        break
      }
    }
  } catch { }
  Start-Sleep -Milliseconds 500
}
$c13 = ($closedToast -and $toast)
if ($c13) { Say "criterion 13 toast: PASS" } else { Say "criterion 13 toast: FAIL" }
Set-Content C:\out\step13-done.txt "done"

Say "=== 10. diagnostics and done"
try {
  if (Test-Path $trayLog) {
    Say "tray.log (last 25 lines):"
    Get-Content $trayLog | Select-Object -Last 25 | ForEach-Object { Say "  $_" }
  } else {
    Say "tray.log not found at $trayLog"
  }
} catch { Say "reading tray.log failed: $($_.Exception.Message)" }
try {
  Say "EventLog Application source ScreenTime (last 30):"
  $events = Get-EventLog -LogName Application -Source ScreenTime -Newest 30 -ErrorAction Stop
  foreach ($e in $events) {
    $msg = "(no message)"
    if ($e.Message) { $msg = $e.Message; if ($msg.Length -gt 200) { $msg = $msg.Substring(0, 200) } }
    Say "  $($e.TimeGenerated.ToString('HH:mm:ss')) $($e.EntryType): $msg"
  }
} catch { Say "  EventLog query failed: $($_.Exception.Message)" }
# Which source carries the service's own lines? The newest Application entries, with their source.
try {
  Say "EventLog Application, newest 25 entries (source in brackets):"
  $all = Get-EventLog -LogName Application -Newest 25 -ErrorAction Stop
  foreach ($e in $all) {
    $msg = ""
    if ($e.Message) { $msg = $e.Message; if ($msg.Length -gt 120) { $msg = $msg.Substring(0, 120) } }
    Say "  $($e.TimeGenerated.ToString('HH:mm:ss')) [$($e.Source)] $msg"
  }
} catch { Say "  EventLog newest query failed: $($_.Exception.Message)" }

$anyFail = -not ($c9Card -and $c9Fetch -and $c10 -and $c11 -and $c12Ok -and $c13)
if ($anyFail) {
  Set-Content C:\out\done.txt "failed"
} else {
  Set-Content C:\out\done.txt "done"
}
Say "done"
