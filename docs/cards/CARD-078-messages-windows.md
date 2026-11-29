# CARD-078: Messages both ways on Windows

| Field | Value |
|---|---|
| Card | CARD-078 |
| Title | Messages both ways on Windows |
| Size | M |
| Depends on | CARD-076 merged to `main` (the device routes, `messages_changed`, `unreadMessages`, `dev-message.ts`, the regenerated C# client). Not CARD-077 |
| Spec sections | docs/SPEC.md §12.13 (read all of it), §9.3, §10, §16.3, §12.2 (the pipe) |
| Repository | https://github.com/jamesgallagher/ScreenTime |
| Local folder | `C:\Users\james\OpenCode\Testing\ScreenTime` |
| Base branch | `main` |
| Work branch | `bob/card-078-messages-windows` |
| PR title | `CARD-078: Messages both ways on Windows` |

## 1. Project context

Screen Time is a self-hosted parental screen-time limiter for one family. Read `AGENTS.md` first, and section 1 of `docs/cards/CARD-076-messages-server.md` for the feature.

**How this card works.** Claude designed it, built the tray's screens and wrote this card. **You write the code and the tests**, run every check and send the handback. Use the names the card gives exactly. Claude re-runs your tests, breaks your code on purpose, checks your run against the database and reviews every line.

**Use PowerShell 7 (`pwsh`) only.** Files are UTF-8 without a BOM. Runs that need a Windows desktop happen in **Windows Sandbox**, never on James's desktop (AGENTS.md rule 11).

**Why.** Parents can now reply (CARD-076). This card makes replies reach the kid on a PC. The tray flyout shows the newest message as a card with a reply box, **Messages** holds the conversation, and a toast says when a new message arrives. The tray never calls the server: the service fetches and passes everything over the pipe.

**What exists.**

- **CARD-076's device routes** and the regenerated C# client (`windows/src/ScreenTime.Core/Api/*.g.cs`: never edit them, search for the names).
- **The service's live channel** (`Worker.cs`, `OnFrame`). It reads frames with pure functions in `ScreenTime.Core/Service/Live.cs` (`Answer`, `ParentModeAnswer`).
- **The pipe.** `ScreenTime.Core/Service/PipeMessage.cs` holds every line (`view`, `answer`, `message`, `reply`, …). The tray reads them in `ScreenTime.Tray/TrayPipe.cs`.
- **Sending a kid's message.** `message` (tray → service), answered by `reply`. The service already posts it to `POST /v1/device/messages`.

**What Claude built** (merged to `main` with PR 231):

| File | What it is | Yours to change? |
|---|---|---|
| `ScreenTime.Core/Tray/TrayMessages.cs` | `TrayMessage`, `TrayMessageText` (pure helpers) | **No** |
| `ScreenTime.Tray/TrayModel.cs` | The seam: `SetMessages` (the pipe calls it, and it toasts a new parent message), `ExampleMessages`, `MarkRead`, `AddOwn`, `AnswerAsync` | **Only:** delete `ExampleMessages` and its `_exampled` flag, and the call in `FlyoutWindow.xaml.cs` `Render()` (that one line) |
| `ScreenTime.Tray/ITraySender.cs` | `ReadMessagesAsync` and `AnswerAsync` with not-wired-yet bodies | **Yes:** implement both in the pipe sender (`TrayPipe.cs`) and remove the defaults |
| `ScreenTime.Tray/FlyoutWindow.xaml`, `FlyoutWindow.xaml.cs` | The card and the Messages panel | **No**, apart from the one line above |

## 2. Goal

The service keeps each kid session's conversation fresh and sends it to that kid's tray with a new pipe line, `messages`. It refreshes:
- on `messages_changed`
- when the snapshot's `unreadMessages` changes
- at the start of a session

It carries the tray's reads and answers to the server. With this, the flyout's card, its Messages panel and the toast work with real messages.

## 3. Out of scope

- No change to the tray's screens or words. No server change: a wrong route is a blocker.
- No offline queue: a read that fails is sent again at the next refresh. A failed answer shows the card's error, and the kid taps again.
- The kid's Android app is CARD-077.

## 4. Tech and traps

- **Native AOT** (the service): every new JSON type needs the source-generated `JsonSerializerContext` entries (AGENTS.md table). A missing one throws only in the published build, so the Sandbox run is the proof.
- **New pipe lines** (`PipeMessage.cs`, with factory methods like the others, and tests like `PipeMessageTests.cs`):
  - `messages` (service → tray): `{ "type": "messages", "messages": [ TrayMessage … ] }`, oldest first, the newest 100.
  - `read` (tray → service): `{ "type": "read", "id": "<request id>", "ids": [ … ] }`, answered with `reply`.
  - `answer-question` (tray → service): `{ "type": "answer-question", "id": "<request id>", "questionId": "…", "yes": true }`, answered with `reply` (`Sent`, `Offline`). A 409 from the server counts as `Sent`, and the service refreshes.
  
  Do **not** reuse the name `answer`: it is the service's "a parent answered your ask" line.
- **Each session gets only its own kid's messages.** A PC can have two kid accounts (two sessions, two devices).
- **The toast** is already raised by `TrayModel.SetMessages` for a parent message new since the last list. The first list after the tray starts is never toasted: keep that.
- `Live.cs` gains `public static bool MessagesChanged(string frame)`, pure like `Answer`.
- `ScreenTime.Core/Sync/` (or a new `ScreenTime.Core/Messages/`) gets a pure `TrayMessages From(DeviceMessagePage page)` mapping: `IReadOnlyList<TrayMessage> ToTray(…)`, oldest first.

## 5. Design

- **`Worker.cs`:**
  - When a session starts (after the first `view`), fetch `GET /v1/device/messages?limit=100` and send `messages`.
  - In `OnFrame`, when `Live.MessagesChanged(frame)`, fetch for that session's device.
  - After a sync, fetch when the snapshot's `unreadMessages` differs from that session's last one.
  - Handle `read` and `answer-question` from the tray: call the route, reply, then fetch and send `messages`.
  - After the tray's `message` succeeds, fetch and send `messages` too, so the kid's own message gets its server id.
- **`TrayPipe.cs`:**
  - `case "messages"` calls `TrayModel.SetMessages`.
  - The sender's `ReadMessagesAsync` sends `read` and waits for the `reply`, and `AnswerAsync` does the same with `answer-question`, like `MessageAsync` does.

## 6. Acceptance criteria

Unit tests (xUnit; fixed times; `Australia/Sydney` where a zone matters):

1. **`Live.MessagesChanged`.**
   - True for `{"v":1,"type":"messages_changed","at":"2026-11-30T09:46:00Z","data":{"messageId":"0b3c…"}}`, and for `messageId` null.
   - False for `state_changed`, for `pong`, for bad JSON, and for an empty string.
2. **The `messages` line round-trips** through the pipe's JSON with two messages:
   - a kid "OK, thanks", `SeenByName` "Dad"
   - a parent question "Did you put the bins out?", `Answer` "Yes", `ReadAt` set
   
   Every field comes back equal. `read` and `answer-question` round-trip too.
3. **`ToTray` mapping.**
   - It turns a newest-first `DeviceMessagePage` of three into three `TrayMessage`s, oldest first, with every field.
   - An empty page gives an empty list.
4. **The AOT context** knows every new type (a test that serializes each through the source-generated context, as the existing pipe tests do).

Break it yourself (paste the failing test, then restore with `git checkout -- <file>`):

5. Make each change in turn:
   - (a) Return true for `state_changed` in `MessagesChanged`: criterion 1 fails.
   - (b) Drop the reversal in `ToTray`: criterion 3 fails.

Build:

6. `dotnet build ScreenTime.slnx` has 0 warnings. `dotnet test` passes, with the totals pasted.
7. `git diff --stat main -- windows/src/ScreenTime.Tray/FlyoutWindow.xaml windows/src/ScreenTime.Core/Tray/TrayMessages.cs android server web` prints nothing.
8. `git diff main -- windows/src/ScreenTime.Tray/FlyoutWindow.xaml.cs` shows only the removed `ExampleMessages` line.

Windows Sandbox run (section 8.2): the MSI built from this branch, installed and enrolled as Alex's PC against the dev server on the host. Read the flyout with UI Automation by the `AutomationId`s Claude gave: `MessageCard`, `CardBody`, `CardReplyBox`, `MessagesButton`, `ConversationList`.

9. **A message arrives.** On the host, `dev-message.ts Alex Ten more minutes then come and set the table please`. Within 15 s the flyout (opened with the service flags `--dry-lock --tray-open main`, as earlier Sandbox runs do) has `MessageCard` visible, `CardBody` with that text, and `MessagesButton` named `Messages · 1 new`. The service log shows the fetch.
10. **Reply from the card.** Type "Coming" into `CardReplyBox` and press Enter. The dev database then has a kid message "Coming" from the Sandbox PC's device, and the parent message has `read_at` set.
11. **A question.** `dev-message.ts Alex --question Did you put the bins out?` shows the card with `DAD IS ASKING`. Invoke its `Yes` button: `kid_messages` has the answer row "Yes" with `answer_to` set.
12. **Messages panel.** Invoke `MessagesButton`. `ConversationList` holds all five messages: the two parent messages, "Coming", the question, and "Yes".
13. **The toast.** With the flyout closed, `dev-message.ts Alex Night love`. The tray log has the line `toast: Dad: Night love` (`Toasts.Show` writes every toast there); paste it.

## 7. Tests you write

- `windows/tests/ScreenTime.Core.Tests/LiveTests.cs`: criterion 1.
- `PipeMessageTests.cs`: criteria 2 and 4.
- New `DeviceMessagesTests.cs`: criterion 3.
- `TrayMessagesTests.cs` must still pass unchanged.

## 8. Checks

### 8.1 Build and tests

```powershell
pnpm install --frozen-lockfile
pnpm build
cd windows
dotnet build ScreenTime.slnx -v q
dotnet test *> ..\..\temp\card078-test.txt; "exit code: $LASTEXITCODE"
Select-String -Path ..\..\temp\card078-test.txt -Pattern 'Passed!|Failed!|total|failed'
cd ..
git grep -l 'Â' -- windows/src windows/tests
```

### 8.2 The Sandbox run (criteria 9 to 13)

Write it as `windows/installer/sandbox/Test-Messages.ps1` with `in-sandbox-messages.ps1`. Copy `Test-Remote.ps1` and `in-sandbox-remote.ps1`: they start the dev server on the host, reach it from the guest through the gateway (`http://<gateway>:8080`), install the MSI and enrol. Add the UI Automation reads from `in-sandbox-ui.ps1`.

The host part runs `dev-message.ts` at the right moments (a file in the shared folder tells it when the guest is ready, as `Test-Remote.ps1` does). The guest writes every step's real output to `results.txt`, which the host prints whole. Print the `psql` rows after criteria 10 and 11.

Run it with Docker Desktop running and Windows Sandbox turned on:

```powershell
pwsh -File windows\installer\sandbox\Test-Messages.ps1 2>&1 | Tee-Object -FilePath ..\temp\card078-bob-out.txt
```

## 9. Git and pull request

The same as CARD-076 section 9, with these changes:
- branch `bob/card-078-messages-windows`
- commits `CARD-078: <what changed>`
- the PR title above
- the PR body from CARD-076 section 9, naming `docs/cards/CARD-078-messages-windows.md`

**Do not merge.**

## 10. If something is wrong

Stop, commit what works, and write it under "Blockers / questions". Do not change Claude's files.

## 11. Handback report (required)

Use the same rules and the same block as CARD-076 section 11, with CARD-078's names:
- every criterion 1 to 13, with `PASS`, `FAIL` or `NOT RUN`
- criterion 5's two failing tests, pasted
- the whole of `card078-bob-out.txt`, including the guest's `results.txt`
- every deviation and workaround
- anything changed outside the repo
