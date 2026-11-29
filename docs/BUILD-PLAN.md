# Build plan

Ordered list of small cards. Each card is one pull request with one concern. The spec is [SPEC.md](SPEC.md); cards point to the sections they implement.

## How a card moves

1. **Claude** writes the card as `docs/cards/CARD-NNN-<slug>.md` (from [TEMPLATE.md](cards/TEMPLATE.md)) and merges it to `main`.
2. **James** hands the card to **Bob** (local coder LLM, VS Code + QwenCode on James's PC).
3. **Bob** creates branch `bob/card-NNN-<slug>` from the latest `main`, does the work, runs every acceptance command, commits, pushes and opens a PR titled `CARD-NNN: <title>`. Bob never merges.
4. **Claude** reviews the PR on GitHub, asks for fixes or merges it.
5. Cards are written a few at a time, just ahead of Bob, so later cards can use what earlier ones taught us.
6. **UI is Claude's.** When a card has a user interface, Claude builds the front end first, in its own PR merged to `main`: the screens sit behind a small, named seam (a view model or interface) with fake data, so they build and run on their own, and Claude checks them on screen. The card then gives Bob the logic behind the seam, and lists the front-end files Bob must not change. A tiny piece of UI (one toast or dialog) may instead be a copied file in the card.

Rules for sizing (James, 30 Oct 2026): a card is one whole feature, changing roughly 200 to 1,000 lines: its logic with the tests, its wiring and its run on a device, together. It must be checkable with commands. Claude rehearses every card before Bob gets it (the tests pass against a throwaway implementation, and the device run is done once with it), so a bigger card stays safe. Bob has about 400k tokens of context. Anything bigger than one feature is split.

Legend: **Size** S (under an hour for Bob), M (a session), L (split if possible). **James** = needs James's hands (hardware, accounts, installs).

## Phase 0: foundation and risk spikes

Spikes come early on purpose: Device Owner + Lock Task on the real phones, and a Windows service that can lock a session, are the two riskiest assumptions.

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 001 | Monorepo skeleton: pnpm workspace, `@screentime/schemas`, server `/health`, placeholder folders | none | S | Node 24 + pnpm installed | 5 |
| 002 | CI for TypeScript: GitHub Actions install, typecheck, test, path filters | 001 | S | | 4.1 |
| 003 | Time engine in TypeScript (`packages/engine`) + first 20 test vectors | 001 | M | | 7 |
| 004 | Android Gradle skeleton: `app-kid`, `app-parent`, `core-model`, `core-time`, `core-ui`, theme tokens, empty screens | 001 | M | Android Studio + SDK (minSdk 34) | 5, 16.1 |
| 005 | Spike: Device Owner + Lock Task + dialer allowlist on Pixel 7 and XPPen; FCM in Doze; Play services check | 004 | M | Phones, ADB | 12.1 |
| 006 | Windows .NET 10 solution skeleton (`.slnx`): Core, Service, Tray, Core.Tests (Installer folder only; MSI is 052) | 001 | S | .NET 10 SDK | 5 |
| 007 | Spike: service session events, tray in kid session, `LockWorkStation`, pipe, RAM, sleep/resume | 006 | M | Kid test account on PC | 12.2 |

## Phase 1: server

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 008 | Docker: server Dockerfile, `deploy/docker-compose.yml` with Postgres 18, Drizzle setup, migration runner | 001 | M | Docker Desktop | 4.2 |
| 009 | API conventions: `@hono/zod-openapi`, error shape, logging, OpenAPI export to `contract/openapi.json`, CI drift check | 002, 008 | M | | 9 |
| 010 | Database schema: every table in section 6, RLS policies, seed script for a dev family | 008 | M | | 6 |
| 011 | Parent auth: OTP request/verify, SMTP mailer, JWT + refresh rotation, rate limits, super admin role, `GET /v1/me` | 009, 010 | M | | 11.1, 6.2 |
| 012 | Family settings, parents, message presets, parent-code secret; super admin `/v1/admin/*` | 011 | M | | 9.2, 6.2 |
| 012b | Kids, schedules (versioned), always-callable contacts endpoints | 012 | M | | 6.1, 9.2 |
| 013 | Enrolment codes, `/v1/enrol`, device token auth, device list/rename/revoke | 012b | M | | 11.3 |
| 014 | Device state snapshot with ETag, usage upload, `/v1/today` using the engine | 003, 013 | M | | 8, 9.3 |
| 015 | Grants endpoints (add, remove, lock now) | 014 | S | | 7, 9.2 |
| 016 | Push: firebase-admin sender, push tokens, notification dispatcher with prefs and essentials, events feed, `overspend` events on usage upload | 015 | M | Firebase project | 10, 13 |
| 017 | Device WebSocket hub (`/v1/device/ws`), ping/pong, fan-out of envelopes | 014 | M | | 8.3, 10 |
| 018 | Time requests and kid messages (device + parent endpoints) | 016 | M | | 9 |
| 019 | Parent mode: requests, approve/deny, remote start/end, parent code secret, `parent_mode.used` | 016 | M | | 12.3 |
| 019b | Device events: `POST /v1/device/events` for `tamper.*` (section 14), stored and pushed to parents | 016 | S | | 14 |
| 020 | SOS endpoints, locations, acks, extend, end, email backup | 019b | M | | 15 |
| 021 | Background sweep (in process, once a minute): device offline, SOS auto stop. Time and parent-mode requests already expire when read (018, 019) | 020 | S | | 8.4, 14, 15 |

## Phase 2: parent web app

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 022 | Web skeleton: Vite, React 19, TanStack Router/Query, Tailwind v4, shadcn/ui, tokens, layout shell, sign-in; web refresh token in an HttpOnly cookie | 021 | M | | 11.1, 16.1, 16.5 |
| 023 | Today page and adjust dialog (web: − and + buttons and quick amounts instead of the wheel) | 015, 022 | M | | 16.4, 16.5 |
| 024 | Kids list and kid detail: schedule editor, contacts, devices, add device (QR, `qrcode.react`) | 013, 023 | M | | 16.4, 16.5 |
| 025 | Inbox (time and parent-mode requests, event history) and SOS banner | 018, 019, 020, 024 | M | | 13, 15, 16.5 |
| 025b | Settings: notification switches, message presets, parents, family, parent code | 025 | M | | 12.3, 13, 16.5 |
| 026 | Super admin pages | 022 | S | | 6.2 |
| 027 | Server serves the web build; production image | 008, 022 | S | | 4.2 |

## Phase 3: Android kid app

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 028 | `core-time`: Kotlin engine passing all test vectors | 003, 004 | M | | 7 |
| 029 | `core-model`: generated Kotlin client from `contract/openapi.json` | 009, 004 | S | | 4.1 |
| 030 | Device Owner policies + setup and enrolment screen (code entry), tested on the emulator | 013, 029 | M | Emulator, ADB | 12.1, 16.2 |
| 030b | QR scan on the setup screen (CameraX + ML Kit, bundled model) | 030 | S | Emulator | 11.3, 16.2 |
| 031 | Usage tracking, Room outbox, upload, state sync, trusted time | 014, 028, 030 | M | | 8, 12.1 |
| 032 | Enforcement service: alarms, warnings, persistent notification, main screen | 031 | M | | 12.1, 16.2 |
| 033 | Block screen in Lock Task | 032 | M | | 12.1, 16.2 |
| 034 | WebSocket while blocked | 017, 033 | M | | 8.3 |
| 034b | FCM receiver (Firebase app registration by James) | 016, 034 | M | Firebase console | 8.3 |
| 035 | Ask for more time and Message sheets | 018, 033 | M | | 16.2 |
| 036 | Calls from the block screen + `CallRedirectionService` | 033 | M | Phone with SIM | 12.1 |
| 037 | Parent mode (push approval + code) | 019, 033 | M | | 12.3 |
| 038 | SOS | 020, 036 | L | Phone with SIM | 15 |
| 039 | Tamper detection + caught screen | 021, 033 | M | | 14 |

## Phase 4: Android parent app

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 040 | Sign in, biometric lock, Today screen | 011, 015, 029 | M | | 11.1, 16.4 |
| 041 | Adjust sheet, inbox, requests, messages | 018, 040 | M | | 16.4 |
| 042 | FCM channels, parent-mode approval, parent code screen | 016, 019, 040 | M | | 13, 16.4 |
| 043 | Kid detail: schedule, contacts, devices, add device | 013, 040 | M | | 16.4 |
| 044 | SOS critical alert | 020, 042 | M | | 15 |

## Phase 5: Windows

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 045 | `ScreenTime.Core`: C# engine passing all test vectors | 003, 006 | M | | 7 |
| 046 | `ScreenTime.Core`: generated C# client + SQLite store | 009, 006 | M | | 4.1 |
| 047 | Service: enrolment CLI, session tracking per account, usage upload, state sync | 007, 013, 014, 045, 046 | M | | 12.2 |
| 048 | Service: lock and relock, WebSocket, tray launcher, named pipe | 017, 047 | M | | 12.2 |
| 049 | Tray logic: status for the flyout, warning and grant toasts, `view` pipe message (front end by Claude, PR #124) | 048 | M | | 16.3 |
| 049b | Tray wiring: the service sends `view` and the toasts, the tray shows them, the tray exits when the service is gone | 049 | M | | 12.2, 16.3 |
| 050 | Tray logic for Ask and Message: presets and pending ask in the status, `request_resolved` answers, `ask`/`message`/`reply`/`answer` pipe lines (front end by Claude, PR #130) | 018, 049b | S | | 16.2, 16.3 |
| 050b | Tray wiring for Ask and Message: the service calls the server and relays answers, the tray pipe implements the sender; a dev `--session` flag so runs work over Remote Desktop; the run repeats the 049b checks | 050 | M | | 12.2, 16.3 |
| 050c | Parent mode logic: TOTP parent code, code sessions and the effective snapshot, `parent_mode` answers, parent pipe lines (front end by Claude, PR #136) | 019, 050b | M | | 12.3, 16.3 |
| 050d | Parent mode wiring: the service checks the code, keeps and reports code sessions and End now, stops counting during parent mode, relays answers; the tray pipe implements the parent calls; run | 050c | M | | 12.3, 16.3 |
| 051 | Tamper detection (clock, time zone, tray killed) with the caught toast and card, the events outbox, and parent mode kept across a service restart (front end by Claude, PR #142) | 021, 050d | L | | 12.2, 14 |
| 052 | Installer: WiX MSI built in CI (native AOT service), service registration with restart and Safe Mode, the time zone right taken from Users (`harden`), tried in Windows Sandbox | 051 | L | | 12.2 |
| 052b | Setup app (front end by Claude): server address, the PC's standard accounts, an enrolment code each; run after the MSI | 052 | L | | 12.2 |

## Phase 5b: Android app control

Android phones and tablets only. These come before cards 054 and 055, although their numbers are higher, because setup gains an adb step and the guides and the rollout should include it. Each card has a front-end PR by Claude first.

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 056 | App list and alerts (front end by Claude, PR #154): `device_apps`, `PUT /v1/device/apps`, `GET /v1/kids/{kidId}/apps`, the first list as a silent baseline, install and first-use detection with usage access, `app.installed` and `app.first_used`, the Apps page without rules, the usage access step in the guide | 039, 042, 043b | L | | 6, 9, 12.4, 13, 16.4, 16.5 |
| 057 | Blocking (front end by Claude, PR #157): `app_rules`, the rule route and the snapshot, suspend with hide as the fallback for Play Store, the never-block list, parent mode releasing blocks, new app approval with `app.approval` | 056 | L | | 6, 8.2, 9, 12.4, 13, 16.4, 16.5 |
| 058 | Daily limits (front end by Claude, PR #160): `app_usage_daily`, `POST /v1/device/app-usage`, the Kotlin sum with tests, warning and block at the limit, sharing across the kid's devices, the usage access tamper check, the kid's limits list | 057 | L | | 6, 8.2, 9, 12.4, 14, 16.2, 16.4 |

## Phase 6: deploy and rollout

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 053 | Deploy to Unraid: compose, tunnel route, backups, `docs/guides/deploy.md` | 027 | M | Unraid, Cloudflare | 4.2 |
| 059 | Release builds: signing, the kid app updating itself from the server (`publish-kid.ps1`, one device first), Remove Screen Time with the parent code, the app version on the devices panel. Comes before 054, although its number is higher, because the guide describes it | 058 | L | | 12.1 |
| 054 | Guides: Android provisioning (with the usage access step and the release path), Windows install, the releases folder in the deploy guide; the parent app's release signing, and an MSI build on request | 038, 052, 056, 059 | S | | 12 |
| 055 | Household rollout and end-to-end acceptance checklist | all | S | All devices | all |

## Phase 7: after rollout

Features James asked for once the household was using it.

| Card | Title | Depends on | Size | James | Spec |
|---|---|---|---|---|---|
| 060 | Games on a PC (front end by Claude, PR #180): the service finds known games, `device_games`, `PUT /v1/device/games`, the parent routes and the snapshot's `games`, desktop shortcuts from the tray, `--play` starting a game without asking for an administrator and fixing its `config.ini` | 059 | L | | 6, 8.2, 9.3, 12.6, 16.5 |
| 061 | Windows updates itself: the server offers `windows.json` to PCs (one PC first with `-DeviceId`), `GET /v1/device/app-update/msi`, the service downloads and verifies the MSI, closes its trays (`quit` pipe line) and installs it from a one-time SYSTEM task when the PC is not in use, no restart; Bob writes the code and tests to the acceptance criteria | 060 | L | | 9.3, 12.2, 12.5 |
| 062 | Waiting for you (front end by Claude, in PR #185 with this card): `GET /v1/waiting` (time requests, parent-mode requests, held apps, unseen messages), `POST /v1/messages/{id}/seen` with `kid_messages.seen_at` backfilled, the parent app's strip on real data, notifications tagged `waiting:<event id>` that open the strip and are cleared when no longer waiting; Bob writes the code and tests to the acceptance criteria | 061 | M | | 9.2, 13, 16.4 |
| 063 | Extend bedtime tonight (front end by Claude, PR #186): `bedtime_extensions`, `PUT`/`DELETE /v1/kids/{kidId}/bedtime-tonight`, tonight's bedtime in the snapshot, Today, lock now, overspend and the sweep, `bedtime.extended` with pushes, wiring the web and Android parent seams; no kid device code (the installed devices already read the snapshot's bedtime) | 062 | L | | 3 (Q39), 6, 7.5, 8.2, 9.2, 13, 16.4 |
| 064 | The parent app updates itself (front end by Claude, with this card): `POST /v1/me/app-update/check` and `GET /v1/me/app-update/apk` offering `parent.json` (one parent first with `-ParentId`), `parent_sessions.app_version`, the parent app checks and downloads by itself and installs on a tap of **Update** (Android asks the first time; Play Protect may ask per version), an emulator run through three versions; Bob writes the code and tests to the acceptance criteria | 063 | M | | 9, 12.1, 12.5, 12.7, 16.4 |
| 065 | Shared devices (front end by Claude, with this card): `kids.kind` (`kid` / `shared`) in `Kid`, `TodayKid` and the snapshot, defaults at creation (0 minutes, kids' latest wake and earliest bedtime, new-app approval on), one device at most, always Screens, no contacts, the kid app's words, no calls or SOS, and parent mode ending at screen off; wiring the web and parent-app seams; Bob writes the code and tests to the acceptance criteria | 064 | L | | 3 (Q40), 6.1, 8.2, 12.8, 16.4, 16.5 |
| 066 | Reports, apps (front end by Claude, with this card): `GET /v1/reports/apps` from one server function (`app_usage_daily` summed per package, screen time as the union of `usage_segments` per pool, removed apps and devices kept, no new table or cache), the dev report script and a one-year speed check, the kid app uploading the last 8 days with parent mode kept out of each, wiring the web seam; Bob writes the code and tests to the acceptance criteria. Later Reports phases (Windows programs, websites, parent app, emails) get their own cards | 065 | L | | 3 (Q41), 6.1, 7.2, 9.2, 12.4, 12.9, 16.5 |
| 067 | Reports, programs on a PC: the tray watches the window in front (Store apps through `ApplicationFrameHost`, the desktop and Start menu not counted) and sends `front`, the service counts it while the account is counting into `program_days` and uploads 8 days with `POST /v1/device/app-usage` (now taken from a PC, with labels), `device_programs` for the names, the report's labels and `appsRecorded`, a run in Windows Sandbox; Bob writes the code and tests to the acceptance criteria | 066 | L | | 6.1, 9.3, 12.2, 12.9 |
| 068 | Websites, Android collection and the server's store: Device Owner network logging in the kid app (batches into `kid.db`, own app and parent mode left out, Chrome's Secure DNS off by managed configuration), `POST /v1/device/site-lookups`, `site_lookups` (90 days) and `site_daily` (forever, by registrable domain with `tldts`), the dev sites script, an emulator run. Websites on Windows (CARD-069) and the classifier with the report (CARD-070) follow | 067 | L | | 6.1, 9.3, 12.10 |
| 069 | Websites on a PC: browser policies written by the service (Edge, Chrome, Brave: DNS over HTTPS and the built-in DNS client off, extensions blocked, Brave Tor off; Firefox: DNS over HTTPS off, extensions blocked; removed by `unharden`), the DNS Client log (event 3008, account from its SID, repeats and noise dropped) into `site-lookups`, browser window titles timed per account into `POST /v1/device/site-titles` and `site_titles` (90 days), a Windows Sandbox run | 068 | L | | 6.1, 9.3, 12.10 |
| 070 | Websites, the classifier and the report (front end by Claude, PR 213): active minutes (`site_lookups.site`, `site_daily.minutes`, a backfill script), the hourly classifier on the family's vLLM (`site_classes`, batches of 50, at most 200 a run, Cloudflare's family resolver for unknown sites, Bark's echo lookups skipped), `GET /v1/reports/sites` with PC searches, private time and pages read from titles, `PUT`/`DELETE /v1/sites/{site}/class` (`site_overrides`), dev scripts, a check against the real vLLM | 069 | L | | 6.1, 9.2, 12.10 |
| 071 | Version and Update now on every app (front end by Claude, with this card): the version link in parent mode on the Windows tray and the kid app and in the parent app's Settings, an Updates sheet or panel that checks at once and asks "Update now?", the same words in all three from `test-vectors/update-words.json`; wiring the kid `UpdateSource`, the Windows `update-check` / `update-now` / `update` pipe lines and `Asked` in `UpdateDecision`, `check-failed` in the parent app; an emulator and a Windows Sandbox run | 069 | L | | 12.1, 12.2, 12.3, 12.7, 12.11 |
| 072 | Remote Update now from the parent app (front end by Claude, with this card), like an MDM push: `POST /v1/devices/{id}/app-update` stores the request on the device, the snapshot's `appUpdate` and an `app_update` message make the kid phone or PC run CARD-071's Update now once, `devices.app_version_code`, `Device.appUpdate` for the parent app's device row; automatic updates unchanged; an emulator and a Windows Sandbox run | 071 | M | | 8.2, 12.1, 12.2, 12.11 |
| 073 | The PC service must not stall, and must lock even if it does (after Jordan ran 1 h 52 min over on 21 Nov 2026): tray pipe writes bounded to 3 s, the lock never waits on the tray, the 1-second lock loop waits at most 2 s for the shared lock, a watchdog restarts a service whose lock loop stops for 60 s; a frozen-tray and a stall run in Windows Sandbox | none | M | | 12.2 |
| 074 | Searches (front end by Claude, with this card): an accessibility service in the kid app (Chrome, the Google app, YouTube; only sent searches; turns itself back on with an adb-granted `WRITE_SECURE_SETTINGS`), `POST /v1/device/searches`, PC searches read from the browser titles already sent, `searches` kept forever, `GET /v1/reports/searches`, the seam swapped, `SiteReport.searches` removed, the provisioning guide, an emulator run | 073 | L | | 6.1, 9.2, 9.3, 12.10, 12.12 |
| 075 | Reports in the parent app (front end by Claude, with this card; Q44 parity): `ServerReports` behind Claude's `ReportsSource` seam, the fake deleted, the view model's errors and stale-answer drop as pure functions, every report helper proven on fixed fixtures, `dev-report-data.ts`, an emulator run of Apps, Websites (set and reset a site) and Searches | 074 | M | | 12.9, 12.10, 12.12, 16.4, 16.6 |
| 076 | Messages both ways: server, web and parent app (front end by Claude, PR 231): `kid_messages` both ways and `reply_presets` (migration 0020), the parent and device message routes, conversations, seen for a kid, Yes / No answers, the kid rate limit, `messages_changed` to kid devices, `parent_message` to the other parent, the snapshot's `unreadMessages`, `dev-message.ts`; the web and parent app seams wired, the fakes deleted; an emulator run of reply, read, question and Quick replies | 075 | L | | 12.13, 9.2, 9.3, 10, 13 |
| 077 | Messages both ways on the kid's Android app: `ServerKidMessages` behind Claude's seam, refresh on `messages_changed` and `unreadMessages`, reads and answers, the heads-up notification with Reply, one buzz on a locked phone; an emulator run blocked and not blocked | 076 | M | | 12.13, 16.2 |
| 078 | Messages both ways on Windows: the service fetches the conversation per session and sends the `messages` pipe line, `read` and `answer-question` from the tray, the toast; a Sandbox run of the card, a reply, a question and the toast | 076 | M | | 12.13, 16.3 |

## Pending decisions that block cards

See SPEC section 17. None of the remaining pending decisions block an early card.
