# CARD-077: Messages both ways on the kid's Android app

| Field | Value |
|---|---|
| Card | CARD-077 |
| Title | Messages both ways on the kid's Android app |
| Size | M |
| Depends on | CARD-076 merged to `main` (the device routes, `messages_changed`, `unreadMessages`, `dev-message.ts`) |
| Spec sections | docs/SPEC.md §12.13 (read all of it), §9.3, §10, §16.2 |
| Repository | https://github.com/jamesgallagher/ScreenTime |
| Local folder | `C:\Users\james\OpenCode\Testing\ScreenTime` |
| Base branch | `main` |
| Work branch | `bob/card-077-messages-kid` |
| PR title | `CARD-077: Messages both ways on the kid's Android app` |

## 1. Project context

Screen Time is a self-hosted parental screen-time limiter for one family; read `AGENTS.md` first, and section 1 of `docs/cards/CARD-076-messages-server.md` for the feature. **How this card works:** Claude designed it, built the screens and wrote this card; **you write the code and the tests**, run every check and send the handback. Use the names the card gives exactly. Claude re-runs your tests, breaks your code on purpose, checks your run against the database and reviews every line. **Use PowerShell 7 (`pwsh`) only**; files are UTF-8 without a BOM.

**Why.** Parents can now reply (CARD-076). This card makes the replies reach the kid's Android phone or tablet, locked or not: the card on the main and block screens, the Messages sheet, Yes / No answers, a heads-up notification when the device is not blocked, and one buzz on a locked phone.

**What exists.**

- The device routes of CARD-076: `GET /v1/device/messages`, `POST /v1/device/messages/read`, `POST /v1/device/messages/{id}/answer`; the snapshot's `unreadMessages`; the `messages_changed` envelope (WebSocket, and FCM at high priority for a parent's message).
- `service/KidService.kt`: `onNews(frame)` handles every WebSocket and FCM frame (grants, answers, parent mode, SOS) and asks for a sync. `service/Notifier.kt` has the "Answers from your parents" channel (`ANSWER_CHANNEL`, `showAnswer`). `live/Live.kt` has the pure frame readers (`answerOf`, `grantNewsOf`).
- `ask/Sender.kt` sends the kid's messages (CARD-035).

**What Claude built** (merged to `main` with PR 231):

| File | What it is | Yours to change? |
|---|---|---|
| `messages/KidMessages.kt` | The seam: `KidChatMessage`, `KidMessagesSource` (`messages`, `send`, `read`, `answer`), `KidMessages.source`, `FakeKidMessages`, and the pure helpers below `// ---- Pure helpers` (`cardMessage`, `ClosedCards`, `unreadCount`, `OpenMessages`, …) | **Only:** `KidMessages.source` becomes your `ServerKidMessages`; delete `FakeKidMessages`. Not the helpers |
| `messages/MessagesUi.kt` | `ReplyCard` and `MessagesSheet` | **Only** delete the two `LaunchedEffect(status.parentNames) { FakeKidMessages.seed(…) }` lines |
| `ask/Sheets.kt`, `home/HomeScreen.kt`, `block/BlockScreen.kt` | Where the card and the sheet sit | **No** (Claude's) |

If one of Claude's files looks wrong once it gets real data, describe it under "Blockers / questions"; do not change it.

## 2. Goal

The kid's device holds the real conversation, keeps it fresh on `messages_changed`, on a change of `unreadMessages` and at every start, sends reads and answers to the server, shows a parent's new message as a heads-up notification when the device is not blocked, and buzzes a locked phone once.

## 3. Out of scope

- No change to any screen or words (section 1). No server change (if a route is wrong, it is a blocker).
- No offline queue for reads or answers: a read that fails is sent again at the next fetch; an answer that fails shows the card's error line and the kid taps again.
- Windows is CARD-078.

## 4. Tech and traps

- **Lock Task hides the notification shade**: while blocked there is no notification (the card is the only way), only the buzz. While not blocked, the notification and the card both show.
- **The buzz**: a phone only (`form` phone), the screen on, the device blocked, and only for a parent message that is new since the last fetch (never for the kid's own, never twice for one message, never at the first fetch after a start). One 300 ms vibration with `VibrationEffect.createOneShot` (the app already vibrates for the second warning: copy how `Notifier` does it).
- **The notification**: channel `ANSWER_CHANNEL`; title the parent's name ("Mum"), text the body; tag `msg:<id>`, so it can be cancelled; **Reply** (inline, `RemoteInput`, sends with `KidMessages.source.send`) and a tap that opens the main screen with Messages open (`MainActivity` calls `OpenMessages.open()` when it sees the extra `au.screentime.kid.OPEN_MESSAGES`). A question gets **Yes** and **No** actions instead of Reply. It is cancelled as soon as that message has `readAt` set (read here, on another device, or answered).
- **Fetch**: the newest 100 with `GET /v1/device/messages?limit=100`, kept oldest first in the `StateFlow`. One fetch at a time; a fetch asked for while one runs runs once more after it.
- **Read** sends the ids the UI passed, and the state shows them read at once (do not wait for the next fetch).
- **Answer 409** (answered on another device) counts as done: fetch again and return `SendResult.SENT`.
- Pure logic in pure functions with tests: `messagesChangedOf(frame: String): Boolean` in `live/Live.kt`; `newParentMessages(before: List<KidChatMessage>, after: List<KidChatMessage>, firstFetch: Boolean): List<KidChatMessage>`, `shouldBuzz(form, blocked, screenOn, fresh: List<KidChatMessage>): Boolean` and `notificationsToCancel(active: List<String?>, messages: List<KidChatMessage>): List<String>` in a new `messages/KidMessageNews.kt`.

## 5. Design

- **`messages/ServerKidMessages.kt`**: `object ServerKidMessages : KidMessagesSource` with a `refresh(context)` that fetches. It uses the device's own token the way `ask/Sheets.kt`'s `withApi` does. `send` calls `Sender.message`, then refreshes; `read` calls `POST /v1/device/messages/read`; `answer` calls `POST /v1/device/messages/{id}/answer`.
- **`KidService`**: refresh at start; in `onNews`, when `messagesChangedOf(frame)`, refresh; after every sync, refresh when the snapshot's `unreadMessages` differs from the last one. After each refresh, show notifications for `newParentMessages(…)` (not blocked), buzz when `shouldBuzz(…)`, and cancel `notificationsToCancel(…)`.
- **`Notifier`**: `showParentMessage(m)` and `cancelMessage(tag)`, with the actions above and a small `BroadcastReceiver` for Reply / Yes / No (not exported).

## 6. Acceptance criteria

Unit tests (JUnit; fixed times, the zone `Australia/Sydney`; parents Mum and Dad):

1. `messagesChangedOf` is true for `{"v":1,"type":"messages_changed","at":"2026-11-30T09:46:00Z","data":{"messageId":"…"}}` and for `messageId` null; false for `state_changed`, for bad JSON and for an empty string.
2. `newParentMessages`: with `firstFetch` true → empty; a new parent message → it; a new kid message → empty; a parent message already in `before` → empty; two new ones → both, oldest first.
3. `shouldBuzz` is true only for a phone, blocked, screen on, with at least one fresh message; false for a tablet, not blocked, screen off, or nothing fresh (one test per case).
4. `notificationsToCancel` returns `msg:<id>` tags whose message has `readAt` set or is no longer in the list, ignores null and other tags, and returns nothing when all are still unread.
5. `ServerKidMessages` (with a fake `ApiClient` engine, as the sync tests do): a refresh puts the server's newest-first page in the flow oldest first; `read(["p1"])` shows `p1` read in the flow before the server answers; an answer that gets 409 returns `SENT` and refreshes.

Break it yourself (paste the failing test, restore with `git checkout -- <file>`):

6. (a) Drop the `firstFetch` check in `newParentMessages`: criterion 2 fails. (b) Allow a tablet in `shouldBuzz`: criterion 3 fails. (c) Keep a read message's tag in `notificationsToCancel`: criterion 4 fails.

Build:

7. `git diff --stat main -- android/app-kid/src/main/kotlin/au/screentime/kid/ask android/app-kid/src/main/kotlin/au/screentime/kid/home android/app-kid/src/main/kotlin/au/screentime/kid/block android/app-parent server web windows` prints nothing; `FakeKidMessages` no longer exists (`git grep -n FakeKidMessages` prints nothing).

Emulator run (section 8.2), the kid app as Device Owner on Android Studio's `Medium_Phone_API_37.0`, enrolled as Alex's phone, Alex's time set to 0 so the phone is blocked at the start:

8. Blocked: `dev-message.ts Alex Dinner in 10 minutes` → within 10 s the block screen shows `Dinner in 10 minutes` and `Write back…`, and `dumpsys vibrator_manager` (or `dumpsys vibrator`) shows one vibration since the step began.
9. Tap `OK, thanks`: the card goes; the dev database has a kid message "OK, thanks" from Alex's phone and the parent message with `read_at` set.
10. `dev-message.ts Alex --question Did you put the bins out?` → the card shows `DAD IS ASKING` and `Yes` / `No`; tap `Yes` → `kid_messages` has the question's answer row "Yes" with `answer_to` set.
11. Tap `Messages`: the sheet shows the whole conversation (all four messages) and `They both see what you send`; write "Home soon" and send → the database has it; close the sheet.
12. Give Alex 30 minutes (`dev-grant.ts Alex phone 30`), so the phone is not blocked, go to the home screen of the launcher, then `dev-message.ts Alex Night love` → a notification with title `Dad` and text `Night love` (from `dumpsys notification --noredact`). Open the app: the main screen card shows `Night love`; the notification is gone (it was read).

## 7. Tests you write

`android/app-kid/src/test/kotlin/au/screentime/kid/live/LiveTest.kt` (criterion 1), new `android/app-kid/src/test/kotlin/au/screentime/kid/messages/KidMessageNewsTest.kt` (2 to 4) and `ServerKidMessagesTest.kt` (5). `KidMessagesTest` must still pass unchanged.

## 8. Checks

### 8.1 Build and tests

```powershell
pnpm install --frozen-lockfile
pnpm build
cd android
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug :app-kid:testDebugUnitTest *> ..\..\temp\card077-gradle.txt; "exit code: $LASTEXITCODE"
Select-String -Path ..\..\temp\card077-gradle.txt -Pattern 'BUILD (SUCCESSFUL|FAILED)|FAILED'
Get-ChildItem app-kid\build\test-results\testDebugUnitTest\*.xml | Select-String 'testsuite name=".*(KidMessage|ServerKidMessages|Live)'
.\gradlew.bat --stop
cd ..
git grep -l 'Â' -- android/app-kid/src
```

### 8.2 The emulator run (criteria 8 to 12)

Write it as `docs/cards/CARD-077-run.ps1`. Copy the helpers, the wiped emulator, the fresh server, the kid app install, Device Owner and enrolment from `docs/cards/CARD-071-kid-run.ps1` (it enrols the kid app on the emulator; no parent app is needed here: `dev-message.ts` and `dev-grant.ts` act as the parent). Set Alex's Phone allowance to 0 for today before enrolling (a `dev-grant.ts Alex phone -<minutes>` or the schedule, your choice; say which). Every step prints its real output: `Screen-Text` after each tap, the `psql` rows after each database check, and the vibrator and notification dumps. Then:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
pwsh -File docs\cards\CARD-077-run.ps1 2>&1 | Tee-Object -FilePath ..\temp\card077-bob-out.txt
```

Close other programs first: the emulator freezes when the PC runs out of memory. Take `Shot 'card077-blocked-card'` at criterion 8 and `Shot 'card077-sheet'` at criterion 11. Not tested: FCM (the dev server has no Firebase; the WebSocket carries `messages_changed` while blocked, and the 30 s poll otherwise, so allow up to 35 s in criterion 12).

## 9. Git and pull request

As in CARD-076 section 9, with the branch `bob/card-077-messages-kid`, commits `CARD-077: <what changed>`, the PR title above and the body from CARD-076 section 9 with `docs/cards/CARD-077-messages-kid.md`. **Do not merge.**

## 10. If something is wrong

Stop, commit what works, and write it under "Blockers / questions". Do not change Claude's files.

## 11. Handback report (required)

The same rules and the same block as CARD-076 section 11, with CARD-077's names: every criterion 1 to 12 with `PASS`, `FAIL` or `NOT RUN`; criterion 6's three failing tests pasted; the whole of `card077-bob-out.txt`; what `card077-blocked-card.png` and `card077-sheet.png` show; every deviation and workaround; anything outside the repo.
