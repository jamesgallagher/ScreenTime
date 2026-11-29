# CARD-076: Messages both ways: server, web and parent app

| Field | Value |
|---|---|
| Card | CARD-076 |
| Title | Messages both ways: server, web and parent app |
| Size | L |
| Depends on | CARD-075 merged to `main`; Claude's front end (PR 231, with the spec PR 230) merged to `main` |
| Spec sections | docs/SPEC.md §12.13 (read all of it), §6.1 `kid_messages` and `reply_presets`, §9.2, §9.3, §10, §13 |
| Repository | https://github.com/jamesgallagher/ScreenTime |
| Local folder | `C:\Users\james\OpenCode\Testing\ScreenTime` |
| Base branch | `main` |
| Work branch | `bob/card-076-messages-server` |
| PR title | `CARD-076: Messages both ways: server, web and parent app` |

## 1. Project context

Screen Time is a self-hosted parental screen-time limiter for one family. Kid devices (Android phones and tablets, Windows 11 PCs) enforce daily time limits locally. A TypeScript server on Docker keeps the shared record, and parents use a web app and an Android parent app. Everything is in one monorepo. The full specification is `docs/SPEC.md` and the order of work is `docs/BUILD-PLAN.md`. Repository rules for coding agents are in `AGENTS.md` at the repo root: read it first.

**How this card works.** Claude did the design, built every screen, and wrote this card: the behaviour, the interfaces and the acceptance criteria. **You write the code and the tests**, run every check, and send the handback. There is no code to copy. Where the card names a type, a route, a field, a file or a function, use that name exactly. Everything else is your choice, as long as it follows the repo's existing patterns and `AGENTS.md`. Claude will re-run your tests, break your code on purpose, check your run's ids and times against the database, and review the code line by line before merging.

**Use PowerShell 7 (`pwsh`) for every command in this card, never Windows PowerShell 5.1.** Check with `$PSVersionTable.PSVersion` (it must be 7.x). Write every file as UTF-8 without a BOM.

**Why (James, 30 Nov 2026).** Kids can already send Mum and Dad a message, locked or not (Q29, CARD-035), but a parent can only press **Got it** (CARD-062). James wants a conversation:
- a parent replies or starts a message, or asks a Yes / No question
- the kid reads and answers on any of their devices
- both ends can see the whole conversation

This card does the **server** (for both ends), and wires the **web app** and the **parent app** to it. The kid's Android app is CARD-077 and Windows is CARD-078: both use the device routes you build here.

**What exists today.**

- `kid_messages` and `message_presets` (`server/src/db/schema.ts`). Routes in `server/src/messages/routes.ts`: `POST /v1/device/messages`, `GET /v1/messages`, `POST /v1/messages/{id}/seen` (CARD-062: first-wins, one `kid_message.seen` event).
- `GET /v1/waiting` in `server/src/waiting/routes.ts`. Parent pushes go through `notifyParents`, and kid-device messages through `sendToDevices` / `stateChanged`, both in `server/src/notify/dispatch.ts`. The device snapshot is built in `server/src/sync/routes.ts`.
- `server/scripts/dev-ask.ts` enrols a pretend phone and sends a request, parent mode, an SOS or a `message` from it.

**What Claude built** (front end, merged to `main` before this card). Every screen works today on a fake:

| File | What it is | Yours to change? |
|---|---|---|
| `web/src/lib/messages.ts` | The web seam: the `Message`, `Conversation`, `ConversationView` types, `fetchConversations`, `fetchConversation`, `sendMessage`, `markKidSeen`, `fetchReplyPresets`, `saveReplyPresets`, and pure helpers below the line `// ---- Pure helpers` | **Yes, the seam part only:** make each fetch function call its route, take the types from `@screentime/schemas`, and delete the `// ---- The fake` section and `resetFakeMessages`. Do not change the pure helpers |
| `web/src/components/messages-panel.tsx`, `web/src/pages/inbox.tsx`, `web/src/pages/today.tsx`, `web/src/components/presets-card.tsx`, `web/src/lib/inbox.ts` | The web screens | **No** (Claude's) |
| `web/src/lib/settings.ts` | `NOTIFICATION_TEXT` | **Yes, one line:** add `parent_message` (section 5.4) |
| `android/app-parent/.../inbox/Messages.kt` | The parent app seam: `ChatMessage`, `Conversation`, `ConversationView`, `ConversationNote`, `MessagesSource`, `Messages.source`, pure helpers | **Only the seam lines:** `Messages.source` becomes your `ServerMessages`, and the comment that says the fake is in use. Not the helpers |
| `android/app-parent/.../inbox/FakeMessages.kt` | The fake | **Delete it** |
| `android/app-parent/.../inbox/MessagesViewModel.kt` | Holds the Messages state; loads, opens, sends | **Yes:** remove every `FakeMessages` line; nothing else should need to change |
| `android/app-parent/.../push/MessageReply.kt` | Reply and Got it on a message notification | **Yes:** remove the `FakeMessages.session` line only |
| `android/app-parent/.../inbox/WaitingApi.kt` | Maps `WaitingItem` to `Waiting` | **Yes:** fill `answerToBody` |
| `MessagesScreen.kt`, `InboxScreen.kt`, `WaitingStrip.kt`, `Waiting.kt`, `QuickRepliesEditor.kt`, `TodayScreen.kt`, `HomeScreen.kt`, `SettingsScreen.kt`, `Notifications.kt`, `Inbox.kt` | The parent app screens | **No** (Claude's) |

The kid app (`android/app-kid`) and `windows/` are **not** part of this card. The only exception is the regenerated clients that `pnpm contract` writes there. If you think one of Claude's files is wrong, do not change it: write it under "Blockers / questions" (AGENTS.md rule 10).

## 2. Goal

The server stores messages both ways and serves:
- the conversation list and one conversation
- quick replies
- Yes / No questions and their answers
- read and seen states
- the device routes CARD-077 and CARD-078 need

It tells kid devices when something changed, and tells the other parent when one replies. The web app and the parent app show the real conversation instead of the fake, and a parent's reply reaches the kid's row in the database.

## 3. Out of scope

- The kid's Android app and the Windows service and tray (CARD-077, CARD-078). You build their routes and push here, but none of their code.
- No change to any screen, words or layout (the files marked "No" in section 1).
- No SMS, no attachments, no edit or delete of a message, no typing indicator.
- No new library or package. Generated files only through `pnpm contract`, never by hand.

## 4. Tech and traps

The existing stack only: TypeScript (Hono, `@hono/zod-openapi`, zod, Drizzle, Vitest), Kotlin with Jetpack Compose, JUnit 6 (Jupiter), PowerShell 7.

- **Schemas stay flat** (no zod unions): the Kotlin generator does not handle `oneOf`. Every field is present on every message and `null` when it does not apply.
- **`KidMessage` keeps its schema id** (the generated clients and CARD-062's code use it) and gains fields. Its `deviceId` and `deviceName` become nullable: a parent's message has no device. Fix every use the compiler finds in the parent app and the C# and Kotlin generated code (a regenerated client is fine). `GET /v1/waiting` stays as it is apart from `answerToBody`.
- **The migration** (generate with `pnpm --filter @screentime/server db:generate`, then edit the SQL by hand, named `server/drizzle/0020_messages_both_ways.sql`). It must:
  - add the columns of §6.1 (`sender` not null default `'kid'`)
  - make `device_id` nullable
  - add the CHECK (`parent` has `parent_id` and no `device_id`; `kid` the other way round)
  - add a unique index on `answer_to`
  - create `reply_presets` with RLS and the `family_isolation` policy (copy `0009_device_games.sql`)
  - **insert the six default quick replies for every family that exists**, in order
  
  Check `meta/_journal.json` was updated.
- **New families** get the six quick replies in the same transaction that seeds the kids' presets (find where `message_presets` are seeded on family creation).
- **Seen is first-wins and family-wide.** A reply (`POST /v1/messages`), `POST /v1/kids/{kidId}/messages/seen` and `POST /v1/messages/{id}/seen` all mark **every** unseen kid message of that kid. Each message is marked once, with one `kid_message.seen` event, even when two parents do it at the same moment (CARD-062 has a test for the race: keep it passing and copy its approach). An existing test that expects `/v1/messages/{id}/seen` to mark only one message must change to this card's criterion 9: say so in the handback.
- **Rate limit** for kid messages: at most 20 per kid in any 10 minutes, counted over all the kid's devices from `created_at`. The 21st → 429 `rate_limited` with the message `That's a lot of messages. Try again in a few minutes.`. A repeat of an id that is already stored is still 200, not counted.
- **Pushes after the commit**, as everywhere else. `parent_message` goes to every parent except the one who wrote it. It is a notification kind (not essential: it can be turned off) on the `requests` channel.
- **`messages_changed`** is a new envelope type in `packages/schemas` (the same `Envelope`, `data: { messageId: uuid | null }`). It goes:
  - **high-priority FCM, TTL 24 h, plus WebSocket**, to every device of the kid when a parent sends
  - **WebSocket only, never the device that did it**, when a kid message comes from another device, a parent marks messages seen, or a device reads or answers
- **The kid's answer** to a question is a kid message ("Yes" or "No") with `answer_to` set. It raises a `kid_message` event like any other, with the payload `{ messageId, body, answerTo: { messageId, body } }`. On the question, `answer` (in the API) is that kid message's body.
- `GET /v1/conversations` lists kids and shared devices that are not archived and have at least one message. A kid with no messages is not listed.
- On a fresh checkout, `pnpm build` must run before `pnpm contract`.

## 5. Design (what to build)

### 5.1 Schemas (`packages/schemas/src/requests.ts`, exported from the index, each with `.meta({ id })`)

- `KidMessage` gains:
  - `sender` (`MessageSender`: `'kid' | 'parent'`)
  - `byName` (string or null)
  - `question` (bool)
  - `answerTo` (uuid or null)
  - `answer` (`'Yes' | 'No'` as a string, or null)
  - `readAt` (datetime or null)
  
  `deviceId` and `deviceName` become nullable.
- `ParentMessageCreate`: `{ id: uuid, kidId: uuid, body: string 1..160 trimmed, question?: boolean }`.
- `Conversation`: `{ kidId, kidName, kidKind, last: KidMessage, unseen: int }`. `ConversationList`: `{ conversations: Conversation[] }`.
- `MessagesSeen`: `{ seen: int }`.
- `DeviceMessage`: `{ id, sender, byName, deviceName, body, question, answerTo, answer, createdAt, seenByName, readAt }`. `DeviceMessagePage`: `{ messages, nextBefore }`.
- `MessagesRead`: `{ ids: uuid[] 1..100 }`. `MessageAnswer`: `{ id: uuid, answer: 'yes' | 'no' }`.
- `ReplyPreset` is the same shape as `MessagePreset`. `ReplyPresetsPut` is the same as `MessagePresetsPut`.
- The device snapshot gains `unreadMessages: int`. `WaitingItem` gains `answerToBody: string | null`. `NotificationKind` gains `parent_message`.

### 5.2 Server routes

Put the new parent and device message routes in `server/src/messages/routes.ts` (split the file if it grows past about 400 lines), each as §9.2 and §9.3 of the spec say:

| Route | Who | Answer |
|---|---|---|
| `POST /v1/messages` | parent | 201 `KidMessage` (`sender: 'parent'`, `byName` = the parent). Same id again → 200, nothing sent again. Archived or other family's kid → 404. Body empty after trimming or over 160 → 422 |
| `GET /v1/messages?kidId=&before=&limit=` | parent | as today, both directions, new fields |
| `GET /v1/conversations` | parent | 200 `ConversationList` |
| `POST /v1/kids/{kidId}/messages/seen` | parent | 200 `{ seen }` |
| `POST /v1/messages/{id}/seen` | parent | as today, and also marks the kid's other unseen messages |
| `GET / PUT /v1/family/reply-presets` | parent | like `/v1/family/message-presets` (10 at most, 1..160 each after trimming, in order) |
| `POST /v1/device/messages` | device | as today, plus the rate limit and `messages_changed` to the kid's other devices |
| `GET /v1/device/messages?before=&limit=` | device | 200 `DeviceMessagePage`, the kid's whole conversation from every device of the kid, newest first, `limit` 1..100 default 50 |
| `POST /v1/device/messages/read` | device | 204 |
| `POST /v1/device/messages/{id}/answer` | device | 201 `DeviceMessage` (the kid's answer). Not a question of this kid → 404. Already answered → 409, body `{ error: { code: 'conflict', message: 'Already answered', details: { answer: 'Yes' } } }`. The same answer id again → 200 |

The snapshot's `unreadMessages` counts the kid's parent messages with `read_at` null. Make sure the snapshot's ETag / `stateVersion` changes when that number changes.

`server/scripts/dev-ask.ts` gains three modes, all from the pretend phone:
- `answer yes|no`: answers the kid's newest open question
- `read`: reads every parent message
- `conversation`: prints the conversation the device sees, one line per message, oldest first: `<createdAt> <sender> <byName or deviceName>: <body> [question] [answer=…] [read]`

Update its header comment.

New `server/scripts/dev-message.ts`, which CARD-077 and CARD-078 use: it sends a parent's message through the API, signed in as the family's first parent, the way `dev-grant.ts` signs in. Usage:
- `tsx scripts/dev-message.ts Alex Night love` sends a message
- `tsx scripts/dev-message.ts Alex --question Did you put the bins out?` asks a question

It prints the new message's id and `byName`.

Then run `pnpm contract` and commit `contract/openapi.json` and the regenerated Kotlin and C# clients.

### 5.3 Web (`web/src/lib/messages.ts`, seam part)

- `fetchConversations` → `GET /v1/conversations`.
- `fetchConversation(kidId)` → `GET /v1/messages?kidId=…&limit=100`, oldest first. The notes are the kid's `grant.added` events at or after the oldest message, as the fake does now (keep the fake's `grantText` words).
- `sendMessage` → `POST /v1/messages`. `markKidSeen` → `POST /v1/kids/{kidId}/messages/seen`, returning `seen`.
- `fetchReplyPresets` / `saveReplyPresets` → the reply-presets routes.

The types come from `@screentime/schemas`, so delete the hand-written ones. The pure helpers and `web/test/messages.test.ts` stay and must still pass.

### 5.4 Notification switch text (web and app)

`web/src/lib/settings.ts` `NOTIFICATION_TEXT` gains:

```
'parent_message': { title: 'Replies from the other parent', detail: "When another parent writes to a kid." }
```

The parent app reads the same kinds from the server: check the Settings notification list shows it, and paste what you see in the run.

### 5.5 Parent app

- **`inbox/ServerMessages.kt`**: `object ServerMessages : MessagesSource`, using the app's `Session` (from `ParentApp`, as `InboxViewModel` does). It maps the generated types to Claude's `ChatMessage` and `Conversation`. Put the mapping in pure functions `chatMessageFrom(m: KidMessage): ChatMessage` and `conversationFrom(c: …): Conversation` so they can be unit-tested. The notes come from `getEvents(kidId, kind = "grant.added")`, mapped by a pure `grantNote(e: EventItem): ConversationNote?` with exactly the web's words:
  - "Mum added 15m of Phone"
  - "Dad took away 30m of Screens"
  - "Mum locked Phone"
  - "Time" for a shared device
- `Messages.source = ServerMessages`. Delete `FakeMessages.kt` and every use of it.
- `WaitingApi.kt`: `answerToBody` from the item.

## 6. Acceptance criteria

Fixed inputs only: AGENTS.md "Tests that prove the card". Use the family "Gallaghers" with time zone `Australia/Sydney`, kid **Alex** (one phone, "Pixel 7", and one PC, "Study PC"), kid **Sam** (no devices), parents **Dad** (first) and **Mum**. Each criterion is its own test, with these exact words and numbers.

Server (Vitest; new `server/test/conversations.test.ts`, `server/test/device-messages.test.ts`, and `server/test/messages.test.ts`):

1. **Migration.** A `kid_messages` row from before the migration reads back with `sender` `kid`. After the migration, every existing family has exactly six reply presets, in the order "OK", "Calling now", "On my way", "Dinner's ready", "Time to wrap up", "Love you". A family created after it gets the same six. (Test it as `server/test/db.test.ts` tests migrations, or say how you proved it.)
2. **CHECK.** Inserting a `parent` row with a `device_id`, or a `kid` row without one, fails.
3. **Parent sends.** Dad's `POST /v1/messages` `{ id, kidId: Alex, body: "  Calling now  " }` → 201 with these fields:
   - `sender` `parent`
   - `byName` `Dad`
   - `body` `Calling now`
   - `deviceId` null and `deviceName` null
   - `question` false and `readAt` null
   
   The same id again → 200 with the same row, and no second event or push.
4. **Parent send errors.** An empty body after trimming → 422. 161 characters → 422. An archived kid → 404. Another family's kid → 404. No sign-in → 401.
5. **Pushes for a parent send.**
   - Mum gets one `parent_message` push with payload `{ messageId, kidId, body: "Calling now", question: false, byName: "Dad" }`, and Dad gets none.
   - Alex's phone and PC both get `messages_changed` with that `messageId` by WebSocket.
   - The phone also gets it by FCM at high priority with a 24 h TTL.
   - Sam's devices get nothing.
   
   Use the test pusher and hub the notify and live tests use.
6. **Mum can mute it.** With Mum's `parent_message` switch off, nobody gets a push. The event is still in `/v1/events`.
7. **Reply marks seen.** Alex sends "Can you call me? Bus is late" and "Hello?" from the phone, then Dad sends "Calling now". Both kid messages have `seenAt` set and `seenByName` `Dad`, and there are exactly two `kid_message.seen` events.
8. **Seen route.** After two new kid messages, `POST /v1/kids/{Alex}/messages/seen` by Mum → `{ seen: 2 }`. Again → `{ seen: 0 }`, with no new event. Sam → `{ seen: 0 }`. Another family's kid → 404.
9. **Got it marks them all.** With two unseen kid messages, `POST /v1/messages/{first}/seen` marks both (both `seenAt` set, two events).
10. **Conversations.** With Alex's three messages from criterion 7, and Sam with none:
    - `GET /v1/conversations` → exactly one row: `kidId` Alex, `kidName` "Alex", `kidKind` "kid", `last.body` "Calling now", `unseen` 0.
    - After another kid message, `unseen` is 1 and `last.body` is that message.
    - An archived kid's conversation is not listed.
    - A shared device with a message is listed with `kidKind` "shared".
11. **Ordering.** Messages created at fixed times (insert them with `created_at` 2026-11-30T04:10:00Z, 04:12:00Z, 04:42:00Z) come out of `GET /v1/messages?kidId=` newest first. `GET /v1/conversations` orders two kids by their newest message.
12. **Question and answer.**
    - Dad sends `{ body: "Did you put the bins out?", question: true }`.
    - The PC answers `POST /v1/device/messages/{q}/answer` `{ id: a1, answer: "yes" }` → 201 with these fields: `sender` `kid`, `body` `Yes`, `answerTo` q.
    - `GET /v1/messages` then shows the question with `answer` `Yes`, and it is read (`readAt` set).
    - Both parents get a `kid_message` push with payload `answerTo: { messageId: q, body: "Did you put the bins out?" }`.
    - `GET /v1/waiting` has the item with `body` "Yes" and `answerToBody` "Did you put the bins out?".
13. **Answer errors.**
    - The phone answers the same question with a new id → 409 with `details.answer` `Yes`.
    - The same `a1` again → 200.
    - Answering a message that is not a question, another kid's question, or an unknown id → 404.
    - `answer: "maybe"` → 422.
14. **Device conversation.** The phone's `GET /v1/device/messages` lists, newest first:
    - Alex's messages from both devices, with `deviceName`
    - the parents' messages, with `byName`
    
    It never lists Sam's or another family's. `limit=2` gives two and a `nextBefore`, and the next page gives the rest.
15. **Read.**
    - `POST /v1/device/messages/read` `{ ids: [p1] }` → 204. `readAt` is set, and the parents' `GET /v1/messages` shows it.
    - Reading p1 again does not move `readAt`.
    - A kid message id, or another kid's id, in `ids` is skipped (still 204).
    - The PC gets `messages_changed` by WebSocket, and the phone (which read it) gets none.
16. **Snapshot.**
    - The phone's `GET /v1/device/state` has `unreadMessages` 2 after Dad sends two messages, and 0 after it reads them.
    - The ETag differs between the two.
    - A device whose kid has no parent messages has `unreadMessages` 0.
17. **Rate limit.**
    - Alex sends 20 messages (10 from the phone, 10 from the PC): all 201. The 21st → 429 with the message `That's a lot of messages. Try again in a few minutes.`.
    - Sending the 20th's id again → 200.
    - After moving those 20 rows' `created_at` back 11 minutes in the test, the next message → 201.
18. **Kid sends from one device.** The phone's `POST /v1/device/messages` sends `messages_changed` to the PC by WebSocket, and nothing to the phone.
19. **Reply presets.**
    - `GET /v1/family/reply-presets` → the six.
    - `PUT` with 11 → 422. One empty after trimming → 422.
    - `PUT` with ["OK", "Be home by 6"] → 200, then `GET` returns those two in that order.
    - Another family's list is unchanged.

Web (Vitest, `web/test/messages.test.ts` and a new `web/test/messages-api.test.ts`):

20. With a stubbed `api` (as `web/test/api.test.ts` stubs fetch), `fetchConversation(kidId)` returns the messages oldest first and one note "Mum added 15m of Phone" for a `grant.added` event of 15 minutes, pool `phone`, by Mum, after the oldest message. A grant before the oldest message is left out.
21. `dev-message.ts Alex --question Did you put the bins out?` against the dev server prints an id and `Dad`; the dev database then has a `parent` row with `question` true (paste the output and the row). `web/test/messages.test.ts` still passes unchanged. `grep -n "The fake\|resetFakeMessages" web/src/lib/messages.ts` prints nothing.

Parent app (JUnit, new `android/app-parent/src/test/kotlin/au/screentime/parent/inbox/ServerMessagesTest.kt`):

22. `chatMessageFrom` maps a kid message and a parent question with every field. `conversationFrom` maps `kidKind` `shared`.
23. `grantNote` gives:
    - "Mum added 15m of Phone"
    - "Dad took away 30m of Screens"
    - "Mum locked Phone" (a lock-now grant)
    - "Mum added 1h 00m of Time" for a shared device
    - null for an event of another kind
24. `MessagesTest`, `WaitingApiTest` and `WaitingTest` still pass unchanged. `FakeMessages.kt` no longer exists.

Break it yourself (paste each failing test, then restore with `git checkout -- <file>`):

25. In turn, make each of these changes and run the tests:
    - (a) Remove the "except the sender" filter on `parent_message`. A criterion 5 test must fail.
    - (b) Count the rate limit for this device only. A criterion 17 test must fail.
    - (c) Mark only the message itself in `POST /v1/messages/{id}/seen`. The criterion 9 test must fail.
    - (d) Drop the `read_at is null` check from the `read` update. The criterion 15 "does not move" test must fail.

Build and contract:

26. `pnpm contract` leaves `git status --short contract android windows` clean after your commit. `git diff --stat main -- web/src/components web/src/pages android/app-parent/src/main/kotlin/au/screentime/parent/inbox/MessagesScreen.kt android/app-parent/src/main/kotlin/au/screentime/parent/inbox/InboxScreen.kt android/app-parent/src/main/kotlin/au/screentime/parent/inbox/WaitingStrip.kt android/app-kid` prints nothing.

Emulator run (section 8.2):

27. A message from Alex shows in Waiting for you with `Calling now`, `On my way`, `OK` and `Got it, no reply`. Tapping `Calling now` takes it off the strip. The database then has these rows:
    - a `parent` row "Calling now" by Dad
    - the kid message with `seen_at` set
28. Inbox › Messages shows `Alex` and `Dad: Calling now`. After `dev-ask.ts Alex read` and a pull to refresh (or 35 s), the line is `Dad: Calling now · Seen`.
29. In the conversation, sending "Did you put the bins out?" with **Ask with Yes / No buttons** ticked shows `YES / NO QUESTION` and `Waiting for an answer`. After `dev-ask.ts Alex answer yes` and 35 s, it shows `Alex said Yes`. `dev-ask.ts Alex conversation` prints the question with `[question] [answer=Yes]`.
30. Settings › Quick replies lists the six. Adding "Be home by 6" and tapping Save leaves seven rows in `reply_presets` for the family.
31. Today's message button for Alex (content description `Message Alex`) opens the conversation with Alex's name at the top.

## 7. Tests you write

- `server/test/conversations.test.ts`: criteria 3 to 11 and 19.
- `server/test/device-messages.test.ts`: criteria 12 to 18.
- `server/test/messages.test.ts` or `server/test/db.test.ts`: criteria 1 and 2.
- `web/test/messages-api.test.ts`: criterion 20.
- `android/app-parent/src/test/kotlin/au/screentime/parent/inbox/ServerMessagesTest.kt`: criteria 22 and 23.

Use the helpers in `server/test/helpers.ts` (family, parents, kids, enrolled devices), the way `requests.test.ts` and `waiting.test.ts` do. Fix the family time zone in every test.

## 8. Checks

### 8.1 Build and tests

From the repo root, in `pwsh`, saving slow output to a file as AGENTS.md says:

```powershell
pnpm install --frozen-lockfile
pnpm build
pnpm contract
git status --short contract android windows
pnpm typecheck
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --wait db
$pw = (Select-String -Path deploy\.env -Pattern '^POSTGRES_PASSWORD=(.*)').Matches[0].Groups[1].Value
$env:TEST_DATABASE_URL = "postgres://screentime:$pw@localhost:5432/screentime_test"
$out = 'C:\Users\james\OpenCode\Testing\temp\card076-test.txt'
pnpm test *> $out; "exit code: $LASTEXITCODE"
(Get-Content $out) -replace '\x1B\[[0-9;]*m', '' | Set-Content $out
Select-String -Path $out -Pattern 'Test Files|Tests |FAIL|failed'
cd android
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug test *> ..\..\temp\card076-gradle.txt; "exit code: $LASTEXITCODE"
Select-String -Path ..\..\temp\card076-gradle.txt -Pattern 'BUILD (SUCCESSFUL|FAILED)|FAILED'
.\gradlew.bat --stop
cd ..\windows
dotnet build ScreenTime.slnx -v q
cd ..
git grep -l 'Â' -- packages server web android/app-parent/src
```

Paste each command's key output and the totals the runners print. `git status --short contract android windows` must print nothing (after you committed), and so must the last `git grep`.

### 8.2 The emulator run (criteria 27 to 31)

Write the run as `docs/cards/CARD-076-run.ps1`. Copy the helpers, the wiped emulator, the fresh server and the parent sign-in from `docs/cards/CARD-075-run.ps1`: it signs in as `dad@example.com` on Android Studio's `Medium_Phone_API_37.0`. Seed with `seed-dev.ts dad@example.com` (it makes Alex), then `dev-ask.ts` enrols the pretend phone. No kid app is needed. In order, printing every step's real output:

1. Wipe the emulator and start a fresh server. Install the parent debug APK and sign in.
2. Run `dev-ask.ts Alex message Can you call me? Bus is late`, then wait 35 s. Print `Screen-Text` and check criterion 27's four words. Tap `Calling now`, wait 3 s, print `Screen-Text` and check `Message from Alex` is gone. Print `select sender, body, parent_id is not null as by_parent, seen_at is not null as seen from kid_messages order by created_at`. Take `Shot 'card076-waiting'` before the tap.
3. Tap `Inbox`. Print `Screen-Text` and check `Alex` and `Dad: Calling now`. Run `dev-ask.ts Alex read`, refresh, print `Screen-Text` and check `· Seen`.
4. Tap `Alex`. Type the question with `adb shell input text`, tick the box, tap `Send`, then print `Screen-Text` and check `YES / NO QUESTION`. Run `dev-ask.ts Alex answer yes`, wait 35 s, print `Screen-Text` and check `Alex said Yes`. Take `Shot 'card076-conversation'`. Print `dev-ask.ts Alex conversation`.
5. Settings: print `Screen-Text` and check the six quick replies and the `Replies from the other parent` switch. Add "Be home by 6", Save, then print `select count(*) from reply_presets`.
6. Today: tap the `Message Alex` button (by content description), print `Screen-Text` and check `Alex`.
7. Stop the emulator and print `--- Finished with <n> failed.`

Close other programs first: **the emulator freezes when the PC runs out of memory** (`adb` then hangs with no error). Run it with:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
pwsh -File docs\cards\CARD-076-run.ps1 2>&1 | Tee-Object -FilePath ..\temp\card076-bob-out.txt
```

It wipes the emulator and the development database, as CARD-075's run does. Not tested on the emulator:
- real pushes (the dev server has no Firebase)
- the notification's Reply
- the other parent's `parent_message` notification

The unit and server tests cover them. Do not try to sign in to Google.

### 8.3 CI

Every check on the PR is green.

## 9. Git and pull request

1. Start from the latest `main`:
   ```powershell
   git checkout main
   git pull origin main
   git checkout -b bob/card-076-messages-server
   ```
2. Commit in small logical commits. Message format: `CARD-076: <what changed>`.
3. Before pushing, run section 8.1 again and make sure it passes.
4. Push: `git push -u origin bob/card-076-messages-server`
5. Open a PR into `main` titled `CARD-076: Messages both ways: server, web and parent app`, with its body in a file in `C:\Users\james\OpenCode\Testing\temp\`:
   ```markdown
   ## Card
   docs/cards/CARD-076-messages-server.md

   ## What I did
   - ...

   ## Acceptance criteria
   - [x] 1 — how it is proven (test name or run step) and the output
   - ...

   ## Deviations from the card
   None. (Or list each one and why.)

   ## Blockers / questions
   None. (Or list them.)
   ```
6. **Do not merge the PR.** Do not push to `main`. Claude reviews and merges.
7. Send James the handback report (section 11).

## 10. If something is wrong

If the card is wrong or impossible, or a command fails in a way you cannot fix within the card's scope: stop, and do not improvise a different design. Commit what works and describe the problem under "Blockers / questions" in the PR. If Claude's screens do something you think is wrong once they get real data, describe it with the `Screen-Text` output; do not change Claude's files.

## 11. Handback report (required)

When the PR is open, your **last message to James** must be the handback report below, inside one fenced code block so James can copy it in one go and paste it to Claude. Claude checks every line of it against the PR, the CI logs, the dev database and its own run of your tests, so write only what you actually saw.

Rules:

- Every command line shows the **real** output you saw, copied, not retyped from the card. If you did not run a command, write `NOT RUN` and the reason. Never write the expected output from the card as if you saw it.
- **Every acceptance criterion (1 to 31)** gets one line: the test name or the run step that proves it, and `PASS`, `FAIL` or `NOT RUN`.
- Criterion 25 pastes each of the four failing tests.
- The emulator run is pasted **whole**: every line of `card076-bob-out.txt`. A step without its pasted output counts as `NOT RUN`.
- "Deviations" lists every way your work differs from the card, every test whose check you changed, and every workaround you used in the run (a restart, a retry, an extra command) with why you needed it.
- "Outside the repo" lists anything you changed on James's PC outside the repo folder. Write `None` if there was nothing.

````text
Claude, here is Bob's handback for CARD-076. Please review and merge if it is good.

CARD: CARD-076 Messages both ways: server, web and parent app
PR: <full PR URL>
Branch: bob/card-076-messages-server
Head commit: <output of `git rev-parse HEAD`>

Files changed (`git diff --name-only main...HEAD`):
<paste the list>

Tests I wrote (file: test names):
<list>

Commands run, with real output:
- <command> -> <key output lines, or NOT RUN: reason>
- ...

Acceptance criteria:
- 1: <test name or run step> PASS / FAIL / NOT RUN: <reason>
- ...
- 31: ...

Break it yourself (criterion 25):
- (a) <the change> -> <the failing test's output>
- (b) ...
- (c) ...
- (d) ...

Emulator run (all of ..\temp\card076-bob-out.txt):
<paste every line>

What the screenshots show:
- card076-waiting.png: <what you see>
- card076-conversation.png: <what you see>

Deviations from the card:
<None, or each one: file, what differs, why; and every workaround in the run>

Outside the repo:
<None, or each change>

Questions / blockers:
<None, or each one>
````
