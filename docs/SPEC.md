# Screen Time: specification

Status: v1 draft for review, 22 Oct 2026. This file is the single source of truth for what we build. If a card, a PR or a comment disagrees with this file, this file wins until it is changed by a reviewed PR.

Philosophy: **keep it simple**. Build the smallest thing that meets the requirement, and prefer boring, well documented platform features over clever ones.

Markers used below:

- **[PENDING]** a decision we know we still need. Listed again in section 17.
- **[PROPOSED]** a detail the architect chose that James has not yet confirmed. (All v1 proposals were accepted on 22 Oct 2026.)

---

## Contents

1. Product summary
2. Household and devices (v1)
3. Requirements decisions (interview log Q1 to Q45)
4. System architecture
5. Repository layout
6. Data model
7. The time engine (shared maths)
8. Sync model
9. API surface
10. Push and WebSocket messages
11. Authentication and security
12. Enforcement per platform
13. Notifications
14. Tamper detection
15. SOS
16. UX and visual direction
17. Pending decisions
18. Future (not v1)

---

## 1. Product summary

A self-hosted parental screen-time limiter for one family (multi-tenant underneath, so other families could be added later).

- Each kid has two **pools** of time per day: **Screens** (tablets and PCs, shared) and **Phone**.
- **Kid devices** run an enforcer app that counts usage and locks the device when the pool is empty, at bedtime, or before wake-up. Enforcement happens on the device, so it keeps working offline.
- **Parents** use a web app and a basic Android parent app to see today's usage, add or remove time, answer requests, receive messages and SOS alerts, and edit schedules.
- On **Android kid devices**, parents also see which apps are installed and first used, and can block an app or give it a daily limit (section 12.4).
- A **server** on James's Unraid box (Docker, behind a Cloudflare Tunnel) holds the shared ledger and relays pushes.

Platforms in v1: Android kid app (one APK for phone and tablet), Windows 11 kid enforcer, Android parent app, parent web app. The REST API is platform agnostic so an iOS app can be added later.

## 2. Household and devices (v1)

| Person | Devices managed | Pools used |
|---|---|---|
| Daughter, 13 | Pixel 7 (phone), XPPen Magic Drawing Pad 12.2 (Android tablet), own Windows 11 PC | Phone (Pixel 7), Screens (tablet + PC) |
| Son, 11 | Own Windows 11 PC | Screens |
| James | Pixel 10, parent app | n/a |
| Partner | Galaxy S23+, parent app | n/a |

The daughter's school laptop is **not** managed.

XPPen tablet runs Android 14 (sets minSdk 34, see 12.1). Both kids' PCs run **Windows 11 Pro**. The XPPen tablet has Google Play services, so FCM push works on every Android device.

## 3. Requirements decisions (interview log)

These are James's answers from the requirements interview (22 Oct 2026). Section references show where each is specified in detail.

| # | Decision | Spec |
|---|---|---|
| Q1 | Each kid has two pools: **Screens** (tablets and PCs) and **Phone**. Device types must be extensible later. | 6, 7 |
| Q2 | When the phone is out of time it shows an undismissable blocker. From the blocker the kid can still call a whitelist, make emergency calls and SMS, and press SOS. | 12.1, 15 |
| Q3 | The parent app receives SOS as a critical alert. | 13, 15 |
| Q4 | All Android in v1. The REST API must be platform agnostic for a future iOS app. | 9 |
| Q5 | Push uses Firebase Cloud Messaging (approved). Android-only push is accepted for v1. Use the best free services. | 10, 13 |
| Q6 / Q9 | Android enforcer becomes **Device Owner via ADB**, with no factory wipe. | 12.1 |
| Q7 | Two warnings before lock, configurable (default 15 and 5 minutes). On a PC they are toasts. Windows **locks** at zero and never signs the kid out. | 7, 12.2 |
| Q8 | Parent adjustments apply to **today only**, can be plus or minus, are entered with a 15-minute-step roller, and have no cap. Bedtime always locks. After bedtime the kid can use only the time a parent grants after bedtime. Adjustments are per kid per pool. | 7 |
| Q10 | On Windows, enforcement is per **Windows user account** (each kid account maps to a kid). | 6, 12.2 |
| Q11 | Each Android device is dedicated to one kid. | 6 |
| Q12 | Offline first: each device enforces locally from a cached schedule. | 8 |
| Q13 / Q30 | No app allowlists in v1. Choosing apps to block on Android was added later (Q35); allowing only listed apps is still future. | 12.4, 18 |
| Q14 | Parent auth by email + one-time code. The parent phone app is unlocked with biometrics or PIN. A super admin is set by a Docker environment variable. Families contain parents and kids. Multi-tenant. | 6, 11 |
| Q15 | "Parent mode" on a kid device: the parent approves by push and picks 2 min, 5 min, 15 min, 1 h or indefinite, and the device is unlocked and not counting. If the kid device is offline, a rotating code from the parent app works instead. All parents are notified. | 12.3 |
| Q16 | Multi-family: v1 serves only James's family, but is multi-tenant from day one with strict per-family isolation (Postgres row-level security), so other families can be added later. Self sign-up and the 20-device sideload limit are later concerns. | 6, 11.4, 18 |
| Q17 | Each parent can opt out of non-essential notifications. Essential ones are always on: SOS, parent mode requests and "ask for more time" (James, 25 Oct 2026). | 13 |
| Q18 | Reporting in v1: time used and time remaining today, per kid per pool. | 16.4 |
| Q19 | Counting: a phone or tablet counts while the screen is on **and** unlocked. A PC counts while the kid is signed in **and** the session is unlocked. There is no idle pause. | 12 |
| Q20 | Tamper attempts show a cheesy "caught you" screen (kids are 11 and 13) and notify parents. | 14 |
| Q21 | Schedule is per kid, 7 days. Each day has a Screens allowance, a Phone allowance, a bedtime and a wake-up time. Allowances reset at midnight. | 6, 7 |
| Q22 | Enrolment: parent app "Add device" shows a QR code and a 6-digit code. | 11.3 |
| Q23 | Kid UI: on Android a persistent notification; on Windows a tray icon flyout. | 16 |
| Q24 | Kids cannot pause their own counting. The only pause is parent mode. | 12.3 |
| Q25 | "Ask for more time" from the kid UI and from the block screen, with an optional reason. | 12, 16 |
| Q26 | Using two devices of the same pool at the same time counts **once** (overlap is merged). | 7 |
| Q27 | Offline overspend is allowed, then reported to parents (flagged). No carry over. | 7, 8 |
| Q28 | Out of time looks and behaves the same as the bedtime lock. Call and SMS features exist only on devices with cellular. | 12.1 |
| Q29 | From the block screen the kid can message Mum/Dad: editable preset messages plus custom text up to 160 characters. | 12, 16 |
| Q31 | SOS: phone only, goes to all parents, triggered by press-and-hold then a 5-second countdown, sends SMS and a critical alert, shares live location every 30 s, parents can acknowledge, and the child or a parent can end it. | 15 |
| Q32 | A locked Windows PC has no buttons. The kid asks a parent in person (or from their phone). | 12.2 |
| Q33 | Each kid has an "always callable" contact list managed in the parent app. Calls use the phone's native dialer. | 12.1 |
| Q34 | (5 Nov 2026) A parent is told each time an app is installed on an Android kid device, and the first time each app is used on that device, so pre-installed apps show up too. Android phones and tablets only. | 12.4, 13 |
| Q35 | (5 Nov 2026) A parent can see the apps on an Android kid device and block any of them, for example Play Store, Gemini or Chrome. | 12.4 |
| Q36 | (5 Nov 2026) A parent can give an app a daily limit, for example 30 minutes of YouTube. The limit is per kid and shared across the kid's Android devices. App time still counts towards the pool. | 12.4 |
| Q37 | (5 Nov 2026) Per kid switch: new apps stay blocked until a parent approves them. Off by default. Waiting for an answer makes this notification essential, as Q17's rule says. | 12.4, 13 |
| Q38 | (5 Nov 2026) A kid cannot ask for more time on one app yet. A parent can change the limit at any time. | 12.4, 18 |
| Q39 | (18 Nov 2026) A parent can **extend bedtime** for one kid, tonight only, without giving time. Until the new bedtime the kid keeps any time that is left; with none left, the device stays locked as out of time, so the always-allowed apps keep working (homework, for example). Adding time after bedtime still unlocks everything, as before. | 7.5 |
| Q40 | (19 Nov 2026) A **shared device** belongs to no kid, for example Mum's tablet that the kids borrow. It has its own time (0 by default), bedtime, app blocks, always-allowed apps and new-app approval (on by default), and kids ask for time on it like on their own device. Time on it never comes off a kid. A parent who wants to use it uses parent mode, which on a shared device ends when the screen goes off. Shown in its own **Shared devices** section in the web and parent apps. | 12.8 |
| Q41 | (20 Nov 2026; PC programs added the same day) **Reports**: per kid or shared device, then all devices or one, which apps were used and for how long, by day, week (Monday to Sunday) and calendar month, kept forever, screen time on top, removed apps and devices still shown. No alerts. Windows programs, websites (a separate report), the parent app and emails come in later phases. | 12.9 |
| Q42 | (20 Nov 2026) **Websites**: which sites a kid or shared device visited, in any browser and in private windows, as a separate report; system level only (Android Device Owner network logging so Bark keeps its VPN, the Windows DNS log, browser policies and window titles), no extensions; classified by the family's local LLM; raw lookups 90 days, daily per-site totals forever; no alerts or blocking yet. | 12.10 |
| Q43 | (25 Nov 2026) **Searches**: every complete search a kid or shared device sent, in private windows too, as its own Reports tab next to Apps and Websites (Day / Week / Month, all devices or one), kept forever; Android through an accessibility service in ST Kid (Chrome, the Google app, YouTube), PCs from the browser window titles; only sent searches, no alerts yet. Every report opens on Day. | 12.12 |
| Q44 | (28 Nov 2026) **The parent web app and the Android parent app keep feature parity.** Anything a parent can see or do in one can be done in the other; a new parent feature is designed, built and checked in both. Reports (Apps, Websites, Searches) come to the parent app as a fifth tab (CARD-075). | 12.9, 16.6 |
| Q45 | (30 Nov 2026) **Messages both ways.** One conversation per kid or shared device, shared by both parents. A parent replies from Waiting for you, the notification or the conversation, or starts a message from Today, with quick replies and optional Yes / No questions. The kid reads and answers on any device, locked or not: a calm card on the block screen and main screen, a Messages screen (a sheet while locked) and a tray window on PCs. Never takes over the screen. Both parent apps (Q44). | 12.13 |
| Future | School-hours blocks, a cooldown between time requests, app allowlists. | 18 |

Also decided in research (22 Oct 2026): the tech stack in section 4, the sync design in section 8, Device Owner with Lock Task for Android, and a LocalSystem service plus tray helper for Windows.

## 4. System architecture

```
                    Unraid (Docker)
             ┌────────────────────────────────┐
 Cloudflare  │  api container                  │
  Tunnel ────┤   Hono API  /v1/*  + WebSocket  │──── PostgreSQL 18 container
             │   static parent web app  /      │
             └──────────┬─────────────────────┘
                        │ firebase-admin
                        ▼
                Firebase Cloud Messaging ──► Android kid app, Android parent app

 Windows PC:  ScreenTime.Service (LocalSystem) ◄─named pipe─► ScreenTime.Tray (per kid session)
              └── REST + always-on WebSocket to the API
```

### 4.1 Tech stack (approved)

| Piece | Choice | Why |
|---|---|---|
| Android kid app + parent app | Kotlin, Jetpack Compose, Material 3 | Device Owner, Lock Task, telephony and SMS are native APIs. No extra runtime, lowest battery. One Gradle project, two APKs. |
| Android shared code | Plain Kotlin modules: Ktor client, kotlinx.serialization, java.time | Shared by both apps, and KMP-ready for a future iOS parent app. |
| Windows enforcer | C# on .NET 10 (LTS), Worker Service as a Windows service, Native AOT | First-class Windows service support, small native exe, session lock/unlock events. |
| Windows tray | C# WinUI 3 (Windows App SDK) + H.NotifyIcon | Native Windows 11 look (Mica, Fluent) and shares code with the service. |
| Server | TypeScript on Node 24 LTS, Hono, Zod (schemas → OpenAPI), firebase-admin; background work is an in-process sweep once a minute (CARD-021, no job queue: one server process) | Small and fast, same language as the web app, reference FCM SDK, native WebSockets. |
| Database | PostgreSQL 18, Drizzle ORM | Row-level security per family, typed queries, migrations. |
| Web | TypeScript, React 19, Vite SPA, TanStack Router + Query, Tailwind CSS v4, shadcn/ui | Modern, typed, static build served by the API container. |
| Contract | Zod schemas → `contract/openapi.json` (committed). Kotlin and C# clients generated from it. CI fails on drift. | One API definition for three languages. |
| Shared maths | `test-vectors/` JSON cases run by the TS, Kotlin and C# engines | All three must compute the same remaining time. |

**Kotlin client (CARD-029).** `pnpm contract` also runs `server/scripts/kotlin-client.ts`, which turns `contract/openapi.json` into `ApiModels.kt` and `ApiClient.kt` in `android/core-model/src/main/kotlin/au/screentime/core/model/api/` (committed; `server/test/kotlin-client.test.ts` fails on drift). It is a small generator of our own (`server/scripts/kotlin-gen.ts`), not openapi-generator: no Java tool in the TypeScript build, the output is short and readable, and it throws on any schema shape it does not know. The hand-written half is `ApiSupport.kt`: `ApiClientBase` (Ktor, bearer token, `ApiException` on an error), `ApiJson` (unknown fields ignored), `Opt` and `Conditional`. Rules:
- A required field is `T`; required and nullable is `T?`; optional is `T? = null` (left out of the JSON when null); optional and nullable is `Opt<T> = Opt.Absent`, and `Opt.Value(null)` sends `null` (for example `ParentPatch.phoneE164`, where null removes the number).
- Ids, dates and times stay `String` in the models; the apps parse them with `java.time` where they need to. Enums are Kotlin enums with the API text in `wire`. Inline objects and enums are named after their owner and field (`DeviceStateParentsItem`, `SosEndedBy`).
- One function per operation, named by the method and the path, with `ById` when the path ends in an id: `getKids`, `getKidsById`, `postDeviceSos`. Path parameters, then `body`, then query parameters. `GET /v1/device/state` takes `ifNoneMatch` and returns `Conditional<DeviceState>` (`value` is null on 304).
- The client takes a Ktor engine, so each app picks its own and the tests use `MockEngine`. The token function gives the parent's access token or the device token.

### 4.2 Hosting

- Two containers on Unraid: `api` (also serves the built web app) and `postgres`. Docker Compose file in `deploy/`.
  Details (CARD-027): the `api` image builds `web/` and serves `web/dist` from `WEB_DIR` (`/app/public`) after every API route. A file that exists is sent (files under `/assets/` cached for a year, the rest `no-cache`); any other GET path without a file extension gets `index.html`; `/v1/...`, `/health` and missing files get the JSON 404. Web responses carry a strict Content-Security-Policy (own origin only, inline styles allowed, no framing), `nosniff`, `no-referrer` and `X-Frame-Options: DENY`. Without `WEB_DIR` (development, tests) the server is the API only.
- One public hostname through the Cloudflare Tunnel: **`screentime.example.com`** (decided 22 Oct 2026; DNS and tunnel route are set up in the deploy card). Set as `PUBLIC_HOSTNAME`.
- Web app at `/`, API at `/v1/*`, health at `/health`, device WebSocket at `/v1/device/ws`.
- Cloudflare Access must **not** be put in front of `/v1/*`, because devices authenticate with their own tokens.
- Nightly `pg_dump` to an Unraid share.
- As built (CARD-053, `docs/guides/deploy.md`): GitHub Actions publishes `ghcr.io/jamesgallagher/screentime-server` (`latest` and the commit) on every push to `main`; Unraid runs `deploy/unraid/docker-compose.yml` from `/mnt/user/appdata/screentime/` with the database in `appdata/screentime/postgres`. The API is published on Unraid's port 8086 (bridge networking), and the existing tunnel route sends `screentime.example.com` to `http://192.0.2.10:8086`. A `backup` container dumps the database at 02:30 Sydney time to `/mnt/user/Backup/screentime/` and keeps 30 days.
- Firebase project `screentime-d307c` (free Spark plan) provides FCM for both Android apps. The service account JSON is passed as `FIREBASE_SERVICE_ACCOUNT_JSON`; `google-services.json` files are never committed.

## 5. Repository layout

Monorepo at `github.com/jamesgallagher/ScreenTime`, default branch `main`.

```
ScreenTime/
├── AGENTS.md                 rules for coding agents (Bob)
├── README.md
├── package.json              pnpm workspace root (TypeScript parts only)
├── pnpm-workspace.yaml
├── tsconfig.base.json
├── contract/
│   └── openapi.json          generated from packages/schemas, committed
├── packages/
│   ├── schemas/              Zod schemas: API bodies + push/WS messages (@screentime/schemas)
│   └── engine/               TypeScript time engine, pure functions (@screentime/engine)
├── server/                   Hono API, Drizzle, jobs, Dockerfile (@screentime/server)
├── web/                      React parent web app (@screentime/web)
├── android/                  one Gradle project
│   ├── app-kid/              enforcer APK (Device Owner)
│   ├── app-parent/           parent APK
│   ├── core-model/           generated API client + models
│   ├── core-time/            Kotlin time engine
│   └── core-ui/              theme + shared Compose components
├── windows/                  one .NET solution (ScreenTime.slnx)
│   ├── src/ScreenTime.Core/       generated client, cache, C# time engine
│   ├── src/ScreenTime.Service/    LocalSystem worker
│   ├── src/ScreenTime.Tray/       WinUI 3 tray helper
│   ├── src/ScreenTime.Installer/  WiX MSI
│   └── tests/ScreenTime.Core.Tests/
├── test-vectors/
│   └── engine/*.json         shared time-engine cases
├── deploy/                   docker-compose.yml, .env.example, backup script, Unraid notes
└── docs/
    ├── SPEC.md               this file
    ├── BUILD-PLAN.md         ordered cards
    ├── cards/                one file per card + TEMPLATE.md
    └── guides/               setup guides (ADB provisioning, Windows install, deploy)
```

## 6. Data model

PostgreSQL. All ids are UUIDs (v7 where the server generates them; clients generate ids for rows they create offline, such as usage segments and requests, so re-sending is idempotent). All timestamps are `timestamptz` in UTC. Local dates (`day`) are `date` in the family's time zone.

Every family-owned table (all except `otp_codes`) has `family_id` and a row-level security policy `family_id = NULLIF(current_setting('app.family_id', true), '')::uuid` (on `families` itself the column is `id`). Each family request runs in a transaction that does `SET LOCAL ROLE screentime_app` and sets `app.family_id` (`withFamily` in `server/src/db/family.ts`). The database user the server connects as owns the tables and so bypasses the policies; only sign-in and `/v1/admin/*` use it directly. `screentime_app` has no access to `otp_codes`.

### 6.1 Tables

**families**: `id`, `name`, `timezone` (IANA, for example `Australia/Sydney`; set when the family is created), `emergency_number` (default `000`), `parent_code_secret` (base32, 20 random bytes, for parent-mode codes), `created_at`, `disabled_at`.

**parents**: `id`, `family_id`, `email` (unique, lower case), `display_name` (what kids see, for example "Mum", "Dad"), `phone_e164` (nullable; used for SOS SMS and the call list), `created_at`, `disabled_at`.

**otp_codes**: `id`, `email`, `code_hash`, `expires_at` (10 min), `attempts`, `consumed_at`, `created_at`. Not family scoped.

**parent_sessions**: `id`, `parent_id`, `family_id` (both null for a super admin who is not a parent), `refresh_token_hash`, `client` (`web` | `android`), `client_label`, `fcm_token` (nullable, Android only), `created_at`, `last_used_at`, `revoked_at`.

**notification_prefs**: `family_id`, `parent_id`, `kind`, `enabled`. Missing row means enabled. Essential kinds ignore this table (section 13).

**kids**: `id`, `family_id`, `name`, `avatar_color` (one of the 8 tokens in 16.1), `kind` (`kid` | `shared`, default `kid`, set at creation and never changed; section 12.8), `created_at`, `archived_at`.

**kid_contacts** (Q33 always-callable list): `id`, `family_id`, `kid_id`, `label` (for example "Dad", "Grandma"), `phone_e164`, `sort`. At most 10 per kid. Parents with a phone number appear automatically at the top and are not stored here.

**message_presets** (Q29): `id`, `family_id`, `text` (max 160), `sort`. At most 10 per family. Seeded on family creation with: "Can I have more time?", "I'm done, you can lock it", "Can you call me?", "I'm on my way home", "I need help with homework".

**reply_presets** (Q45, 12.13): parents' quick replies, the same columns and rules as `message_presets`, RLS like every family table. Seeded on family creation (and by the migration, for every family) with: "OK", "Calling now", "On my way", "Dinner's ready", "Time to wrap up", "Love you". Never sent to devices.

**schedule_versions** (Q21, append only): `id`, `family_id`, `kid_id`, `version` (int, increments per kid), `warn1_min` (default 15), `warn2_min` (default 5), `days` (jsonb, exactly 7 entries, ISO weekday 1 = Monday to 7 = Sunday), `created_by`, `created_at`. The current schedule is the highest version.

```json
{ "weekday": 1, "screensMin": 120, "phoneMin": 90, "wake": "07:00", "bedtime": "20:30" }
```

Rules: allowances are whole minutes 0 to 1440. `wake` and `bedtime` are `HH:MM` local, `wake` < `bedtime`. `wake` may be `00:00` and `bedtime` may be `24:00`, which means no curfew on that side. Bedtime after midnight is not supported in v1. `warn1_min` > `warn2_min` ≥ 1, both ≤ 60.

**devices**: `id`, `family_id`, `kid_id`, `platform` (`android` | `windows`), `form` (`phone` | `tablet` | `pc`), `pool` (`screens` | `phone`, defaults from form: phone → phone, tablet and pc → screens), `name` (for example "Pixel 7", editable), `has_cellular` (bool), `model`, `os_version`, `app_version`, `machine_id` (Windows: machine GUID, so two kid accounts on one PC are linked), `windows_user_sid`, `windows_user_name`, `token_hash`, `fcm_token`, `enrolled_at`, `last_seen_at`, `revoked_at`.
A Windows device row is one PC **plus** one Windows user account (Q10). Pools and forms are text with a CHECK constraint so new ones can be added by migration (Q1).

**enrolment_codes** (Q22): `id`, `family_id`, `kid_id`, `form`, `code` (6 digits, unique among unexpired), `expires_at` (10 min), `attempts`, `created_by`, `consumed_at`, `device_id`.

**grants** (Q8, append only): `id` (client generated), `family_id`, `kid_id`, `pool`, `minutes` (int, non-zero, may be negative), `day` (local date, set by server from `created_at`), `created_at` (server time), `created_by` (parent id), `request_id` (nullable), `note` (nullable).

**usage_segments** (Q19, append only, upsert by id): `id` (device generated), `family_id`, `kid_id`, `device_id`, `pool`, `started_at`, `ended_at` (nullable while open), `recorded_offline` (bool: the device had no server contact while recording), `received_at`. Upsert rule: same id may be sent again with a later `ended_at`; the server keeps the latest `ended_at` and never moves `started_at`.

**time_requests** (Q25): `id` (client generated), `family_id`, `kid_id`, `device_id`, `pool`, `minutes` (15, 30 or 60), `reason` (nullable, max 160), `status` (`pending` | `approved` | `denied` | `expired`), `created_at`, `resolved_by`, `resolved_at`, `grant_id`. Pending requests expire at local midnight: the server marks them `expired` before it lists or answers requests or takes a new one. A kid has at most one pending request per pool.

**kid_messages** (Q29): `id` (client generated), `family_id`, `kid_id`, `device_id`, `body` (max 160), `preset_id` (nullable; set to null when the preset is deleted, the body keeps the text), `created_at`. CARD-062 added `seen_at` and `seen_by` (a parent saw a kid message). Both directions from Q45 (12.13): `sender` (`kid` | `parent`, default `kid`), `parent_id` (set for `parent`), `device_id` (nullable; null for `parent`), `question` (bool, default false, `parent` only), `answer_to` (nullable, unique: the question a kid message answers), `read_at` (`parent` only: first shown on a kid device). A CHECK keeps the pairs right: `parent` has `parent_id` and no `device_id`, `kid` the other way round.

**parent_mode_sessions** (Q15): `id`, `family_id`, `kid_id`, `device_id`, `method` (`push` | `code` | `remote`), `requested_at`, `approved_by` (nullable for `code`), `duration_min` (2, 5, 15, 60, or null = indefinite), `started_at`, `ends_at` (null = indefinite), `ended_at`, `ended_by`.

**sos_incidents** (Q31): `id` (device generated), `family_id`, `kid_id`, `device_id`, `started_at`, `auto_stop_at` (start + 2 h, extendable), `ended_at`, `ended_by_kind` (`kid` | `parent` | `auto`), `ended_by_parent`.
**sos_locations**: `id`, `family_id`, `sos_id`, `at`, `lat`, `lng`, `accuracy_m`, `battery_pct`, `via` (`data` | `sms`).
**sos_acks**: `family_id`, `sos_id`, `parent_id`, `at`.

**events** (audit and notification feed): `id` (client or server generated), `family_id`, `kid_id`, `device_id`, `kind`, `at`, `payload` (jsonb), `created_at`. Kinds are listed in sections 13 and 14.

**App control (Android only, section 12.4).** `kids` also has `new_app_approval` (bool, default false).

**device_apps** (Q34, one row per device and package): `family_id`, `kid_id`, `device_id`, `package`, `label` (max 80), `source` (`preinstalled` | `play` | `other`), `installer` (nullable), `blockable` (bool), `installed_at`, `first_seen_at`, `first_used_at` (nullable), `removed_at` (nullable; cleared if it comes back), `baseline` (bool: it was in the device's first list, so it raised no alert).

**app_rules** (Q35 to Q37, one row per kid and package): `family_id`, `kid_id`, `package`, `mode` (`allowed` | `held` | `blocked` | `limit`), `daily_minutes` (only for `limit`: 5 to 480 in steps of 5), `updated_at`, `updated_by` (null when the server wrote `held`). No row means allowed.

**app_usage_daily** (one row per device, package and day): `family_id`, `kid_id`, `device_id`, `package`, `day`, `seconds`. Upsert keeps the larger value, so a repeat or an older upload never lowers it.

**device_programs** (one row per PC account and program, CARD-067): `family_id`, `kid_id`, `device_id`, `package` (the exe file name in lower case), `label`, `first_seen_at`, `last_seen_at`. Only the name of a program a PC has reported (section 12.9); its time is in `app_usage_daily` like an Android app's.

**site_lookups** and **site_daily** (websites, section 12.10, CARD-068): the raw lookups of each device, kept 90 days, and the daily lookups per device, site and app, kept forever. **site_titles** (CARD-069): the browser pages a PC account had in front, with their time, kept 90 days. CARD-070 adds `site_lookups.site` and `site_daily.minutes` (active minutes), **site_classes** (each site's kind and category from the classifier, shared by every family, no RLS) and **site_overrides** (a parent's own kind and category for a site, per family).

**Games on a PC (Windows only, section 12.6).**

**bedtime_extensions** (Q39, one row per kid and local day): `family_id`, `kid_id`, `day` (local date), `bedtime` (`HH:MM`, a quarter hour, at most `24:00`), `created_by` (parent id), `updated_at`. Primary key `(kid_id, day)`. Setting it again replaces the time; going back to the usual bedtime deletes the row. Section 7.5.

**device_games** (one row per Windows device and game): `family_id`, `kid_id`, `device_id`, `game` (`genshin`, `starrail`, or `custom-<uuid>` for a program a parent added), `label` (max 60), `exe_path`, `source` (`found` | `custom`), `shortcut` (bool, default false: a parent wants it on the kid's desktop), `first_seen_at`, `removed_at` (nullable; set when the PC no longer finds it, cleared if it comes back).

### 6.2 Super admin

The super admin is not a table row. The Docker env var `SUPER_ADMIN_EMAIL` names one email. Signing in with that email (normal OTP flow) gives the `superadmin` role, which can list, create and disable families and add the first parent to a family. Creating a family also creates its first parent, the default message presets and a parent-code secret, in one transaction. Disabling a family signs out every parent session in it at once. Removing `SUPER_ADMIN_EMAIL` takes the role away at once, without waiting for tokens to expire. The admin routes use the owner connection, not `withFamily`. A super admin who is also a parent in a family sees that family normally.

## 7. The time engine (shared maths)

The same pure function is implemented three times: `packages/engine` (TypeScript, used by server and web), `android/core-time` (Kotlin) and `windows/src/ScreenTime.Core` (C#). All three must pass every case in `test-vectors/engine/`.

Kotlin (CARD-028): `au.screentime.core.time.evaluate(EngineInput): EngineResult` in `android/core-time`, on `java.time` only, following `engine.ts` step for step in epoch milliseconds. `EngineVectorsTest` runs every vector file as its own JUnit test; it reads JSON with `kotlinx-serialization-json` as a test-only dependency.

### 7.1 Inputs

For one kid, one pool, one local date `D`:

- `tz`: family IANA time zone.
- `now`: trusted current instant (section 8.5).
- `day`: today's schedule entry for that pool: `allowanceMin`, `wake`, `bedtime`.
- `grants`: grants for this kid, pool and `D`: `{ minutes, createdAt }`.
- `segments`: usage segments of **all devices in the pool** overlapping `D`: `{ start, end | null }`. A null end means "still open", read as `now`.

### 7.2 Definitions

Using local time in `tz` on date `D`:

- `dayStart` = D 00:00, `dayEnd` = D+1 00:00 (handle daylight saving by converting through `tz`, never by adding 24 h).
- `wakeAt` = D at `wake`, `bedAt` = D at `bedtime` (`24:00` = `dayEnd`).
- Three periods: **morning curfew** `[dayStart, wakeAt)`, **allowed** `[wakeAt, bedAt)`, **evening curfew** `[bedAt, dayEnd)`.
- `used(P)` = length of the **union** of all segments, clipped to period `P` and to `[dayStart, now)`. Overlapping segments from different devices count once (Q26).
- A grant belongs to the period that contains its `createdAt`. Grants in the allowed period are **allowance grants**. Grants in a curfew period are **curfew grants** for that period only (Q8: after bedtime only granted time counts).

### 7.3 Outputs

```
allowanceLeft = allowanceMin*60 + Σ(allowance grants)*60 − used(allowed)            (seconds, may be negative)

if now in allowed:
    remainingSec = max(0, allowanceLeft)
    locked       = allowanceLeft <= 0
    lockReason   = locked ? "out_of_time" : null
    nextLockAt   = locked ? null : min(now + remainingSec, bedAt)

if now in a curfew period P:
    curfewLeft   = Σ(curfew grants in P)*60 − used(P)
    remainingSec = max(0, curfewLeft)
    locked       = curfewLeft <= 0
    lockReason   = locked ? (P is morning ? "before_wake" : "bedtime") : null
    nextLockAt   = locked ? null : now + remainingSec, except:
                   morning: if now + remainingSec >= wakeAt, the allowed period takes over at wakeAt,
                            so nextLockAt = allowanceLeft > 0 ? min(wakeAt + allowanceLeft, bedAt) : wakeAt
                   evening: if now + remainingSec >= dayEnd, nextLockAt = null (tomorrow decides)

nextLockAt is null when the device will not lock before dayEnd. When bedAt = dayEnd, use null instead of dayEnd.

reevaluateAt = earliest of: nextLockAt, the next period boundary after now (wakeAt, bedAt), dayEnd
overspendSec = max(0, −allowanceLeft)      reported to parents (Q27)
```

Devices schedule their single alarm at the earliest of `nextLockAt − warn1`, `nextLockAt − warn2`, `nextLockAt` and `reevaluateAt`, and re-run the engine whenever it fires or any input changes.

The engine also returns `usedSec` = `used(allowed)` + `used(both curfew periods)` for reporting (Q18).

Notes:

- Seconds internally. Kid UI shows whole minutes rounded **down**, and "less than a minute" under 60 s.
- Reset at midnight is automatic: a new `D` has no grants and no segments (Q21). A segment that crosses midnight is split by clipping.
- Bedtime always locks (Q8). A parent can still unlock after bedtime by granting time (a curfew grant) or by parent mode.
- Parent mode is outside the engine: while a parent-mode session is active the device is unlocked and records no segments.
- "Lock now" in the parent app is just a negative grant of the current remaining minutes, rounded up to a whole minute. The server works it out (`POST /v1/kids/{kidId}/lock-now`), so both parents' apps agree; a pool that is already locked answers 409.

### 7.4 Test vector format

One JSON file per case in `test-vectors/engine/`, named `NNN-short-name.json`:

```json
{
  "name": "grant after bedtime unlocks only for the granted time",
  "tz": "Australia/Sydney",
  "date": "2026-10-22",
  "now": "2026-10-22T21:10:00+11:00",
  "day": { "allowanceMin": 120, "wake": "07:00", "bedtime": "20:30" },
  "grants": [ { "minutes": 15, "createdAt": "2026-10-22T21:00:00+11:00" } ],
  "segments": [ { "start": "2026-10-22T21:01:00+11:00", "end": null } ],
  "expect": {
    "locked": false,
    "lockReason": null,
    "remainingSec": 360,
    "nextLockAt": "2026-10-22T21:16:00+11:00",
    "reevaluateAt": "2026-10-22T21:16:00+11:00",
    "usedSec": 540,
    "overspendSec": 0
  }
}
```

The cases must cover at least: plain allowance, zero allowance, grants plus and minus, negative grant that locks, two overlapping devices, back-to-back devices, segment crossing wake, crossing bedtime, crossing midnight, bedtime grant, morning grant, open segment, overspend, `wake = 00:00`, `bedtime = 24:00`, and both daylight-saving change days in `Australia/Sydney`.

### 7.5 Extend bedtime tonight (Q39, James 18 Nov 2026)

A parent moves one kid's bedtime later for **today only**. It is per kid, so it covers both pools and every device of the kid. It gives no time.

- **Tonight's bedtime** is the later of today's schedule bedtime and the kid's `bedtime_extensions` row for today (6.1). Everything that reads today's schedule for enforcing or reporting uses tonight's bedtime instead: the engine's `day.bedtime` on the server, the device snapshot (8.2), `GET /v1/today`, lock now, the overspend check and the offline sweep (8.5). The schedule itself is not changed: `schedule_versions`, `GET /v1/kids/{kidId}/schedule` and the schedule editor still show the usual bedtime.
- **The engine is unchanged.** The allowed period simply runs to the new bedtime. A kid with time left keeps using it; at zero the pool is locked with `out_of_time`, which on Android is when the always-allowed apps run (12.4); at the new bedtime it locks with `bedtime` as usual. Example: Alex ran out at 7 pm and the phone locked for bedtime at 8:30 pm. At 8:40 Dad extends bedtime to 9:30 pm: the phone goes back to "Out of Phone time", the always-allowed apps (for example Google Classroom) work until 9:30, then it is bedtime.
- A grant made between the usual and the new bedtime now falls in the allowed period, so it counts as an allowance grant, and use in that window counts against the allowance. The two balance: 15 minutes granted at 8:35 and used until 8:50 still leave the allowance where it was.
- **No device code.** The snapshot's `schedule.days` entry for today's weekday carries tonight's bedtime (only on the extension's day), so kid apps and PCs already installed honour it on their next sync, and show it ("Bedtime 9:30 pm"). Known limit, accepted: a device that gets no snapshot for a whole week would reuse that weekday's extended bedtime from its cache a week later.
- **What a parent can pick:** a quarter hour (`HH:00`, `:15`, `:30`, `:45`, or `24:00` = midnight) that is later than today's schedule bedtime and later than now (the earliest is the first quarter hour after both), at most midnight. A kid whose bedtime today is already `24:00` cannot be extended. Setting it again replaces the time, earlier or later, while it is still a valid pick. **Back to usual** deletes it at any time, and the device locks for bedtime at once if the usual bedtime has passed.
- It writes a `bedtime.extended` event (13); the other parents hear about it as `grant.by_other_parent`; the kid's devices get `state_changed` at high priority.

## 8. Sync model

### 8.1 Principle

Each device is the authority over its own enforcement and never asks the server for permission. The server is the authority over the record: schedule, grants and usage. Records are append only with client ids, so sending twice or out of order is safe (Q12).

### 8.2 Device state snapshot

KISS: there is no cursor protocol. A device fetches one small snapshot, `GET /v1/device/state`, which contains everything it needs to enforce today and the rest of the week (section 9.3). The response carries an `ETag` (`stateVersion`); the device sends `If-None-Match` and gets `304` when nothing changed. The device caches the last snapshot on disk and enforces from it indefinitely when offline.

The snapshot includes the other pool devices' segments for today, so the device can merge its own unsent segments with them and run the engine locally.

Details:

- `stateVersion` is a hash of the whole snapshot except `serverTime`, so it changes only when something the device enforces changes. The `ETag` header is the version in double quotes. `If-None-Match` may hold several tags or a weak tag (`W/"…"`, which Cloudflare can produce); any match gives `304` with no body. A `304` still has the standard `Date` header, which the device uses as `serverTime`.
- `today.grants` holds only grants for this device's pool. `today.poolSegments` holds the segments of every device of this kid in this pool, this device's own too, that overlap today. The device merges them with its unsent segments by id.
- An open segment (no `endedAt`) of a device that has not been heard from for 10 minutes is shown as ending at that device's `last_seen_at`, so a phone that died while in use does not keep using up the pool. Devices upload at least every 5 minutes while in use (8.3), so a working device never looks stale. The stored segment is not changed.
- `parents` lists every enabled parent, oldest first, with `phoneE164` null when the parent has no phone. `pendingRequest` is the newest pending time request for this kid and pool made today, as `{ id, minutes, createdAt }`. `activeSos` is the kid's newest SOS that has not ended or auto-stopped, as `{ id, startedAt }`.
- `apps` (section 12.4) holds the kid's `newAppApproval` switch and every rule, `allowed` ones too, so a second device does not hold an app a parent has already approved. `today.appUsage` holds today's seconds per package from the kid's **other** Android devices, only for packages with a `limit` rule, so an upload only changes another device's snapshot when it matters. On a Windows device both are empty.
- `schedule` is the kid's current schedule, except that the entry for today's weekday has **tonight's** bedtime when a parent extended it (section 7.5). The `version` is unchanged.
- `games` (section 12.6) holds the games this PC account gets a desktop shortcut for, as `{ id, label, exePath }` by id: the ones a parent turned on that the PC still finds. On an Android device it is empty.

### 8.3 When devices sync

| Trigger | Android | Windows |
|---|---|---|
| Live channel | FCM high-priority data message. WebSocket only while the blocker is on screen and the screen is on. | WebSocket from the service, always on. |
| Heartbeat | n/a | ping every 30 s, dead after 75 s |
| Reconnect backoff | 1, 2, 4 … 60 s, ±20% jitter | same |
| Fallback poll, normal | none (FCM) | 60 s while the socket is down |
| Fallback poll, while locked | 10 s for 2 min, then 30 s, screen on only | 10 s while the socket is down |
| Safety-net | WorkManager every 60 min | covered by socket |
| Event-driven | screen on or unlock (if last sync > 2 min), network regained, boot | sign-in, unlock, resume, network regained, boot |
| Usage upload | every 5 min while screen on, every 1 min under 15 min left, and at screen off | every 60 s |
| Push TTL | until local midnight | n/a |
| Offline buffer | 30 days | 30 days |

On every push or socket message the device applies the payload if it carries one (for example a grant), then fetches the snapshot. On every reconnect it does a full sync.

Expected grant latency: PC about 1 s, Android 1 to 5 s, worst case about 10 s.

### 8.4 Offline and overspend (Q27)

A device that cannot reach the server keeps enforcing with what it knows. Segments recorded without server contact are flagged `recorded_offline`. When they arrive, the server recomputes the uploading device's pool for today; if `overspendSec` is at least 60 it writes an `overspend` event (payload `{ pool, overspendSec, day, deviceName }`) and notifies parents ("Screens went 12 min over: tablet was offline"). A later upload only writes another one when the overspend has grown by at least 60 s over the largest already reported for that kid, pool and day, so re-sent segments never repeat it. Uploads with only online segments never write one. Overspend is never carried to the next day. If an upload makes another online device's pool empty, that device gets the normal warnings, then locks.

### 8.5 Trusted time

- Every server response includes `serverTime`. The device stores `offset = serverTime − monotonic` using a clock the user cannot change (`SystemClock.elapsedRealtime()` on Android, `Environment.TickCount64` / `Stopwatch` on Windows). `trustedNow = monotonic + offset`.
- After a reboot while offline the monotonic clock resets; fall back to wall clock, but never earlier than the last saved trusted time.
- If the wall clock differs from `trustedNow` by more than 2 minutes, keep using `trustedNow` and raise a `tamper.clock` event.
- Local dates, wake and bedtime always use the **family** time zone from the snapshot, never the device's time zone.
- A device not seen for 6 hours during allowed hours raises `device.offline` for parents: the server's sweep (once a minute) reports a device whose `last_seen_at` is more than 6 hours ago when all of those 6 hours fall in today's allowed hours of its kid (`wake` to `bedtime`, family time zone), so a device that was off overnight is not reported in the morning. One event per absence, payload `{ lastSeenAt, deviceName }`; seen again and then silent again is a new absence (CARD-021).

## 9. API surface

REST + JSON over HTTPS. Base path `/v1`. Zod schemas in `packages/schemas` are the source; `contract/openapi.json` is generated and committed. Field names are camelCase. Errors use one shape:

```json
{ "error": { "code": "validation_failed", "message": "Human readable", "details": {} } }
```

Common codes: `unauthorized` (401), `forbidden` (403), `not_found` (404), `conflict` (409), `validation_failed` (422), `rate_limited` (429), `internal` (500).

Two kinds of caller: **parent** (Bearer access token from OTP login) and **device** (Bearer device token from enrolment).

### 9.1 Public

| Method | Path | Purpose |
|---|---|---|
| GET | `/health` | `{ status: "ok", service, time }` |
| POST | `/v1/auth/otp/request` | `{ email }` → always 204 (does not reveal whether the email exists) |
| POST | `/v1/auth/otp/verify` | `{ email, code, client, clientLabel }` → `{ accessToken, refreshToken, expiresIn, me }` |
| POST | `/v1/auth/refresh` | `{ refreshToken }` → same shape as verify (refresh token rotates) |
| POST | `/v1/auth/logout` | Bearer access token; revokes the session's refresh token (the access token runs out within 15 min) |
| POST | `/v1/enrol` | `{ code, platform, hasCellular, model, osVersion, appVersion, machineId?, windowsUserSid?, windowsUserName? }` (the three Windows fields are required on Windows) → 201 `{ deviceId, deviceToken, kid, family }`. The code decides the kid and the form |

### 9.2 Parent

| Method | Path | Purpose |
|---|---|---|
| GET | `/v1/me` | parent, family, roles |
| PUT | `/v1/me/push-token` | `{ fcmToken \| null }` for the session of the access token → 204. The same token is taken off the parent's other sessions. A revoked session → 401 |
| GET / PUT | `/v1/me/notification-prefs` | GET: every kind of section 13 in a fixed order, each `{ kind, enabled, essential }`. PUT: list of `{ kind, enabled }`, each kind at most once; kinds left out keep their setting; turning off an essential kind → 422. Answers the full list |
| POST | `/v1/me/app-update/check` | The parent app's own update (section 12.7, CARD-064): `{ versionCode, versionName }` → `{ offer \| null }` as for a device. Stores the version on the session of the access token. Offers `parent.json` when it is newer and, if it lists `parentIds`, the caller is one of them; a web session always gets null |
| GET | `/v1/me/app-update/apk` | The published parent APK as plain bytes, not in the contract, for a parent it is offered to. 404 otherwise |
| GET / PATCH | `/v1/family` | name, timezone, emergency number |
| GET / POST | `/v1/family/parents` | list, add parent (`email`, `displayName`, `phoneE164`) |
| PATCH / DELETE | `/v1/family/parents/{id}` | edit, disable |
| GET / PUT | `/v1/family/message-presets` | whole list replaced on PUT |
| GET | `/v1/family/parent-code` | `{ secret }` for offline parent-mode codes (cached by the parent app) |
| POST | `/v1/family/parent-code/rotate` | new secret; devices pick it up on next sync |
| GET | `/v1/today` | dashboard `{ serverTime, date, kids }`: every kid (oldest first) and both pools (Screens first): `allowanceMin`, `grantedMin`, `usedSec`, `remainingSec`, `locked`, `lockReason`, `nextLockAt`, `overspendSec`, and the pool's devices with `inUse`, `lastSeenAt` and active parent mode. Worked out by the engine (section 7) |
| GET / POST | `/v1/kids` | list, create |
| GET / PATCH / DELETE | `/v1/kids/{kidId}` | read, edit, archive |
| GET / PUT | `/v1/kids/{kidId}/schedule` | PUT writes a new version |
| GET / PUT | `/v1/kids/{kidId}/contacts` | whole list replaced on PUT |
| GET | `/v1/kids/{kidId}/grants?day=YYYY-MM-DD` | both pools, oldest first, each `{ id, pool, minutes, day, createdAt, byName, note, requestId }`; today by default |
| POST | `/v1/kids/{kidId}/grants` | `{ id, pool, minutes, note? }` → 201 grant. `minutes` is a non-zero multiple of 15 from the roller, −1440 to 1440; `note` 1 to 160 characters. Counts for the family's today. The same `id` again → 200 with the stored grant; an `id` used for another kid → 409 |
| POST | `/v1/kids/{kidId}/lock-now` | `{ id, pool }` → 201 grant of minus the pool's remaining minutes, rounded up, note "Lock now" (section 7.3). Already locked → 409. Same `id` again → 200 |
| POST | `/v1/kids/{kidId}/enrolment-codes` | `{ form }` → `{ code, qrPayload, expiresAt }` |
| GET | `/v1/devices` | all devices in family |
| PATCH / DELETE | `/v1/devices/{id}` | rename, change pool; DELETE revokes the token |
| POST / DELETE | `/v1/devices/{id}/parent-mode` | POST `{ durationMin }` (2, 5, 15, 60 or null = until ended) → 201 session, method `remote`; ends any other parent mode on the device first. DELETE ends it → 204 (nothing on is fine). Revoked device → 404 |
| GET | `/v1/requests?status=&kidId=&limit=` | time requests, newest first, archived kids left out. Each `{ id, kidId, kidName, deviceId, deviceName, pool, minutes, reason, status, createdAt, resolvedAt, resolvedByName, grantId, grantedMinutes }`. `limit` 1 to 100, default 50 |
| POST | `/v1/requests/{id}/approve` | `{ minutes? }` (a multiple of 15 from 15 to 1440; defaults to what was asked) → 200 request. Creates a grant for today in the request's pool, note "Asked for more time". Already answered or expired → 409 |
| POST | `/v1/requests/{id}/deny` | → 200 request. Already answered or expired → 409 |
| POST | `/v1/parent-mode-requests/{id}/approve` | `{ durationMin }` → 200 session, parent mode on. Already answered or expired → 409 |
| POST | `/v1/parent-mode-requests/{id}/deny` | → 200 session, status `denied`. Already answered or expired → 409 |
| GET | `/v1/messages?kidId=&before=&limit=` | `{ messages, nextBefore }`, newest first, archived kids included, both directions (12.13). Each `{ id, kidId, kidName, sender, deviceId, deviceName, byName, body, presetId, question, answerTo, answer, createdAt, seenAt, seenByName, readAt }`: `sender` `kid` or `parent`; `byName` the parent for `parent` (else null); `deviceId`/`deviceName` null for `parent`; `answer` on a question, the kid's answer body or null; `readAt` for `parent` only. Paged like `/v1/events` |
| POST | `/v1/messages` | `{ id, kidId, body, question? }` → 201 message, a parent's message to a kid or shared device (12.13). `body` 1 to 160 characters after trimming. Also marks every unseen message of that kid seen (as below). Writes `parent_message` `{ messageId, kidId, body, question, byName }` and sends `messages_changed` to every device of the kid. Archived or another family's kid → 404. Same `id` again → 200 |
| GET | `/v1/conversations` | `{ conversations }`: one per kid or shared device that is not archived and has any message, newest message first. Each `{ kidId, kidName, kidKind, last: <message>, unseen }`, `unseen` the kid's messages not yet seen (12.13) |
| POST | `/v1/kids/{kidId}/messages/seen` | marks every unseen kid message of that kid seen → `{ seen }` (how many). One `kid_message.seen` per message it marks, first wins. Archived or another family's kid → 404 (12.13) |
| POST | `/v1/messages/{id}/seen` | a parent has read the message, for the whole family → 200 message. The first time writes `seen_at`, `seen_by` and the history-only event `kid_message.seen` `{ messageId, byName }`; again → 200, unchanged, no event. Another family's or unknown → 404 (CARD-062). From 12.13 it also marks the kid's other unseen messages, as the route above |
| GET / PUT | `/v1/family/reply-presets` | parents' quick replies, whole list replaced on PUT, as message presets (12.13) |
| GET | `/v1/waiting` | `{ items }`: everything a kid is waiting on, newest first, at most 100, archived kids left out: pending time requests, pending parent-mode requests, held apps and unseen messages. Each item is flat: `{ kind, id, eventId, at, kidId, kidName, deviceId, deviceName, request, expiresAt, package, label, source, body }`, the kind-specific fields null for other kinds. `kind` is `time_request` (`request` set), `parent_mode_request` (`expiresAt`), `app_approval` (`id` = `<kidId>:<package>`, `package`, `label`, `source`) or `kid_message` (`body`, and `answerToBody`: the question's body when the message answers one, else null, 12.13). `eventId` is the event whose push made the notification (CARD-062) |
| GET | `/v1/events?kidId=&kind=&before=&limit=` | `{ events, nextBefore }`, newest first, every kind (muted ones too), archived kids included. Each event `{ id, kind, at, kidId, kidName, deviceId, deviceName, payload }`. `kind` matches the event kind or its start (`sos` matches `sos.started`). `limit` 1 to 100, default 50. Next page: `before` = `nextBefore` (null on the last page) |
| GET | `/v1/sos?active=&kidId=&limit=` | SOS alerts, newest first, archived kids included. Each `{ id, kidId, kidName, deviceId, deviceName, status, startedAt, autoStopAt, endedAt, endedBy, endedByName, lastLocation, acks }`. `status` `active` or `ended`; `endedBy` `kid`, `parent` or `auto` (ran out: `endedAt` = `autoStopAt`). `acks` `[{ parentId, byName, at }]` oldest first. `active` `true` or `false`; `limit` 1 to 100, default 50 |
| GET | `/v1/sos/{id}` | the SOS plus `locations` (every position, oldest first). The parent app reads it every 30 s while the SOS screen is open: positions are not pushed |
| POST | `/v1/sos/{id}/ack` | "I'm on it" → 200 SOS. Writes `sos.acked`, tells the phone (`sos_ack`). Again by the same parent → 200, nothing sent. Ended → 409 |
| POST | `/v1/sos/{id}/extend` | `autoStopAt` + 2 h → 200 SOS. Writes `sos.extended`, tells the phone (`sos_extended`). Ended → 409 |
| POST | `/v1/sos/{id}/end` | → 200 SOS. Writes `sos.ended`, tells the phone (`sos_ended`). Already ended → 409 (also when two parents end it at once) |

Super admin: `GET/POST /v1/admin/families`, `POST /v1/admin/families/{id}/parents`, `POST /v1/admin/families/{id}/disable`.

Rules for the family routes:

- Every family route needs a parent of an enabled family. A super admin who is not a parent gets 403. A parent who was removed, or whose family was disabled, gets 401 straight away, without waiting for the access token to expire.
- Parent emails are unique across all families and stored in lower case. Adding an email that is already used gives 409.
- A parent cannot remove themselves (409). Removing a parent sets `disabled_at` and signs out all their sessions. Removed parents are not listed.
- Message presets: at most 10, each 1 to 160 characters after trimming. PUT replaces the whole list, in the order given.
- `parentCodeSecret` is 32 base32 characters (20 random bytes).

Rules for the kid routes:

- A new kid starts with schedule version 1: Monday to Friday 120 min Screens, 90 min Phone, 07:00 to 20:30; Saturday and Sunday 180 and 120 min, 08:00 to 21:00; warnings 15 and 5 min. A kid name is 1 to 40 characters after trimming.
- DELETE archives the kid (`archived_at`) and revokes the kid's devices; the history stays. An archived kid is left out of lists and every `/v1/kids/{kidId}...` route answers 404.
- Schedule PUT takes `{ warn1Min, warn2Min, days }` with exactly 7 days in order Monday (1) to Sunday (7) and the rules in 6.1, and stores the next version. Two saves at the same moment: the second gets 409 and tries again.
- Contacts: at most 10, each with a label of 1 to 40 characters and an E.164 number. PUT replaces the whole list, in the order given.

App control routes (Android only, section 12.4):

| Method | Path | Purpose |
|---|---|---|
| GET | `/v1/kids/{kidId}/apps` | `{ newAppApproval, apps: [{ package, label, source, blockable, todaySeconds, rule: { mode, dailyMinutes } \| null, devices: [{ deviceId, deviceName, installedAt, firstUsedAt, removedAt }] }] }`, across the kid's Android devices. An app gone from every device is still listed, with `removedAt` set |
| GET | `/v1/reports/apps?kidId=&period=&date=&deviceId=` | The apps report (section 12.9, CARD-066) → `AppReport { kidId, period, from, to, today, deviceId, devices: [{ deviceId, name, form, platform, removedAt, appsRecorded }], screenTime: [{ pool, usedSec }], apps: [{ package, label, totalSec, devices: [{ deviceId, sec }], installedAt, removedAt }] }`. `period` `day`, `week` or `month`, `date` any day in it (default today; after today → 422), `deviceId` optional, one of the kid's devices (removed too) |
| GET | `/v1/reports/sites?kidId=&period=&date=&deviceId=` | The websites report (section 12.10, CARD-070) → `SiteReport { kidId, period, from, to, today, deviceId, devices: [{ deviceId, name, form, platform, removedAt, sitesRecorded }], categories: [{ category, minutes, sites }], sites, behindTheScenes: [{ site, label, kind, category, source, owner, minutes, lookups, days, firstAt, lastAt, apps: [{ package, label, browser, minutes }], devices: [{ deviceId, minutes }] }], browserSec, privateSec, searches: [{ engine, query, sec, private, firstAt, deviceId }], pages: [{ page, package, sec, private }], titlesKeptFrom }`. Same `period`, `date` and `deviceId` rules as the apps report |
| PUT | `/v1/sites/{site}/class` | `{ kind, category }` → `{ site, kind, category }`: the family's own kind (`website`, `cdn`, `ads_tracking`, `app_service`) and category for a site, over the classifier's (section 12.10, CARD-070). A `site` that breaks the host rule → 422 |
| DELETE | `/v1/sites/{site}/class` | Back to the classifier's → 204 (also when there was none) |
| PUT | `/v1/kids/{kidId}/apps/{package}/rule` | `{ mode, dailyMinutes }` → the app's rule (`dailyMinutes` null unless `limit`). `mode` is `allowed`, `blocked` or `limit`; `held` is only written by the server (422). `dailyMinutes` 5 to 480 in steps of 5 for `limit`, and anything but null otherwise is refused (422). A package not on any of the kid's devices → 404; one that any of them says is not `blockable` → 409. Answering a `held` app also writes `app.answered` |
| PUT | `/v1/kids/{kidId}/app-settings` | `{ newAppApproval }` → 204 |

Extend bedtime tonight (section 7.5):

| Method | Path | Purpose |
|---|---|---|
| PUT | `/v1/kids/{kidId}/bedtime-tonight` | `{ bedtime }` (`HH:MM`) → 200 `TodayBedtime`. Not a quarter hour, not later than today's schedule bedtime, not later than now, or after `24:00` → 422. The same time again → 200, nothing written or sent |
| DELETE | `/v1/kids/{kidId}/bedtime-tonight` | back to the usual bedtime → 200 `TodayBedtime`. None set → 200, nothing written or sent |

`TodayBedtime` is `{ scheduled, tonight, extendedBy, earliest }`: today's schedule bedtime, tonight's bedtime, the display name of the parent who extended it (null when `tonight` is the schedule's), and the earliest time a parent can pick now (null when none). `GET /v1/today` has it on every kid as `bedtime`.

### 9.3 Device

| Method | Path | Purpose |
|---|---|---|
| GET | `/v1/device/me` | `{ device, kid, family }`; a 401 means the device was revoked and must enrol again |
| GET | `/v1/device/state` | snapshot, ETag (below) |
| POST | `/v1/device/usage` | `{ segments: [{ id, startedAt, endedAt \| null, recordedOffline }] }` 1 to 500 per call → `{ received }`. Upsert by id (6.1): `startedAt` never moves, the latest `endedAt` wins and a closed segment never reopens, `recordedOffline` once true stays true. Repeats of one id in a call are joined first. An id that belongs to another device is ignored (not counted in `received`). A new segment takes the device's current pool |
| POST | `/v1/device/events` | `{ events: [{ id, kind, at, payload? }] }` 1 to 50 tamper events (section 14) → 204. `kind` one of `tamper.clock`, `tamper.timezone`, `tamper.tray_killed`, `tamper.policy`, `tamper.call_blocked`; `at` with offset, stored as `least(at, now())`; `payload` up to 10 flat fields (string ≤ 200, number, boolean, null). An id already stored is skipped. Parents get one push per kind per upload (the newest) |
| PUT | `/v1/device/push-token` | `{ fcmToken \| null }` (Android) → 204. The same token is taken off any other device |
| POST | `/v1/device/time-requests` | `{ id, minutes, reason? }` → 201 request (shape of `/v1/requests`). `minutes` 15, 30 or 60, `reason` 1 to 160 characters. For the device's pool. While the kid has a pending request for that pool → 409. Same `id` again → 200 |
| POST | `/v1/device/messages` | `{ id, body, presetId? }` → 201 message (shape of `/v1/messages`). `body` 1 to 160 characters. A `presetId` that no longer exists is stored as null. Same `id` again → 200. From 12.13: the 21st message of a kid in 10 minutes → 429; sends `messages_changed` to the kid's other devices |
| GET | `/v1/device/messages?before=&limit=` | the kid's whole conversation, both directions, from every device of the kid: `{ messages, nextBefore }`, newest first, each `{ id, sender, byName, deviceName, body, question, answerTo, answer, createdAt, seenByName, readAt }`. `limit` 1 to 100, default 50 (12.13) |
| POST | `/v1/device/messages/read` | `{ ids }` 1 to 100 parent messages shown on screen → 204. Sets `read_at` the first time; ids that are not this kid's, or not parent messages, are skipped. Sends `messages_changed` to the kid's other devices when anything changed (12.13) |
| POST | `/v1/device/messages/{id}/answer` | `{ id, answer }`, `answer` `yes` or `no` → 201 kid message with body "Yes" or "No" and `answerTo` set; also marks the question read. Not a question of this kid → 404; already answered → 409 with the stored answer. Same answer `id` again → 200. Raises `kid_message` like any kid message (12.13) |
| POST | `/v1/device/parent-mode-requests` | `{ id }` → 201 session, status `pending`. Waits 10 min for a parent; a newer request from the same device expires older ones. Parent mode already on → 409. Same `id` again → 200 |
| POST | `/v1/device/parent-mode` | `{ id, durationMin, startedAt }`: parent mode the device started after a correct parent code (maybe offline) → 201 session, method `code`. A `startedAt` in the future counts as now. Ends any other parent mode on the device. Same `id` again → 200 |
| POST | `/v1/device/parent-mode/end` | kid device "End now" button → 204 (nothing on is fine) |
| POST | `/v1/device/sos` | `{ id, startedAt, location? }` → 201 SOS (shape of `/v1/sos`). Phones only (else 409). Stored from `least(startedAt, now())`, auto stop 2 h later. While the kid has an active SOS → 409. Same `id` again → 200. Writes `sos.started` (critical push) and emails every enabled parent |
| POST | `/v1/device/sos/{id}/locations` | `{ locations: [{ at, lat, lng, accuracyM?, batteryPct?, via }] }` 1 to 100 → 204. Also after the end (queued positions). A position with the same `at` as a stored one is skipped. Another device's SOS → 404 |
| POST | `/v1/device/sos/{id}/end` | kid held "I'm safe" → 204, writes `sos.ended`. Already ended is fine |
| PUT | `/v1/device/apps` | `{ apps: [{ package, label, source, installer, blockable, installedAt, firstUsedAt }] }` (`installer` and `firstUsedAt` may be null) 1 to 500, the device's **whole** list → 204. Android only (a PC → 409). What it stores and raises is in 12.4 |
| POST | `/v1/device/app-usage` | `{ days: [{ day, apps: [{ package, seconds, label? }] }] }` at most 8 days and 500 apps a day → 204. Upsert keeps the larger value. From a PC (CARD-067) each `package` is a lower-case `….exe` file name (422 otherwise) and `label` (1 to 80 characters) is kept in `device_programs` (section 12.9); Android ignores `label` |
| POST | `/v1/device/site-lookups` | `{ lookups: [{ at, host, package }] }` 1 to 1,000 → `{ received }` (new rows). Any device kind. Stored in `site_lookups` (90 days) and added up in `site_daily` (section 12.10, CARD-068). A lookup more than 30 days old or more than 1 day ahead is skipped. From CARD-070 each raw row keeps its `site` and `site_daily.minutes` is recounted for the rows touched |
| POST | `/v1/device/site-titles` | `{ titles: [{ at, sec, package, title }] }` 1 to 500 → `{ received }` (new rows). Any device kind (only PCs send it). Stored in `site_titles` (90 days, section 12.10, CARD-069). A title more than 30 days old or more than 1 day ahead is skipped |
| PUT | `/v1/device/games` | `{ games: [{ id, label, exePath }] }` 0 to 50, every known game the PC finds now → 204. Windows only (an Android device → 409). A game left out is marked removed; programs a parent added are not touched; no `custom-` ids (422). See 12.6 |
| POST | `/v1/device/app-update/check` | `{ versionCode, versionName }` → `{ offer: { versionCode, versionName, sha256, sizeBytes } \| null }`. Stores the version. `offer` is null when nothing newer is published for this device. An Android device is offered `kid.json`, a PC `windows.json` (CARD-061) |
| GET | `/v1/device/app-update/apk` | The published APK as plain bytes, not in the contract. 404 when there is none for this device |
| GET | `/v1/device/app-update/msi` | The published MSI as plain bytes for a PC it is offered to, not in the contract. 404 otherwise (CARD-061) |
| POST | `/v1/device/removed` | After a right parent code on the device → 204. Revokes the device and writes `device.removed` |
| GET | `/v1/device/ws` | WebSocket upgrade, `Authorization: Bearer <deviceToken>`. A wrong or revoked token gets 401 and no socket; a request that is not an upgrade gets 422. Details in section 10 |

Device state snapshot:

```json
{
  "serverTime": "2026-10-22T09:00:00Z",
  "stateVersion": "b3f1…",
  "device": { "id": "…", "name": "Pixel 7", "form": "phone", "pool": "phone", "hasCellular": true },
  "kid": { "id": "…", "name": "Alex", "kind": "kid" },
  "family": { "timezone": "Australia/Sydney", "emergencyNumber": "000", "parentCodeSecret": "BASE32…" },
  "parents": [ { "id": "…", "displayName": "Dad", "phoneE164": "+614…" } ],
  "contacts": [ { "label": "Grandma", "phoneE164": "+614…" } ],
  "messagePresets": [ { "id": "…", "text": "Can I have more time?" } ],
  "schedule": { "version": 3, "warn1Min": 15, "warn2Min": 5, "days": [ { "weekday": 1, "screensMin": 120, "phoneMin": 90, "wake": "07:00", "bedtime": "20:30" } ] },
  "today": {
    "date": "2026-10-22",
    "grants": [ { "id": "…", "minutes": 15, "createdAt": "…", "byName": "Dad" } ],
    "poolSegments": [ { "id": "…", "deviceId": "…", "startedAt": "…", "endedAt": "…" } ],
    "appUsage": [ { "package": "com.google.android.youtube", "deviceId": "…", "seconds": 720 } ]
  },
  "apps": {
    "newAppApproval": false,
    "rules": [ { "package": "com.google.android.youtube", "mode": "limit", "dailyMinutes": 30 } ]
  },
  "parentMode": { "active": false, "endsAt": null, "byName": null },
  "pendingRequest": null,
  "activeSos": null,
  "unreadMessages": 1
}
```

`unreadMessages` (12.13): parent messages to this kid with no `read_at`. The device fetches the conversation with `GET /v1/device/messages` when the number or `stateVersion` changes, and on `messages_changed`.

## 10. Push and WebSocket messages

One envelope, defined in `packages/schemas`, used for FCM data messages and WebSocket frames:

```json
{ "v": 1, "type": "grant_added", "at": "2026-10-22T09:00:00Z", "data": { } }
```

FCM data values must be strings, so the whole envelope is sent as one string field `msg`.

To kid devices:

| type | data | Device shows |
|---|---|---|
| `state_changed` | `{}` | nothing, re-syncs (with `If-None-Match`, so an unchanged snapshot costs a 304) |
| `grant_added` | `{ grant: {id, pool, minutes, createdAt, byName, requestId}, byName }` | "Dad added 15 minutes" (or "Dad removed 15 minutes") |
| `request_resolved` | `{ requestId, approved, minutes, byName, grant }` (`minutes` 0 and `grant` null for a no) | "Dad said yes: +15 min" / "Dad said not this time", then re-syncs |
| `parent_mode` | `{ active, endsAt, byName, requestId }` (`requestId` set when it answers the device's request; `active: false` with a `requestId` is a no) | parent mode banner, or closes the "Hand to a parent" screen |
| `sos_ack` | `{ sosId, byName }` | "Dad has seen your SOS" |
| `sos_extended` | `{ sosId, byName, autoStopAt }` | keeps sharing its location until the new `autoStopAt` |
| `sos_ended` | `{ sosId, byName }` | SOS screen closes |
| `messages_changed` | `{ messageId }` (null when nothing new arrived) | fetches the conversation; a new parent message shows the reply card, and the notification when not blocked (12.13) |

Every Android push that changes time produces a visible notification, which keeps FCM high priority from being downgraded.

To parent apps: `type` is the notification kind of section 13 and `data` is the event exactly as `/v1/events` lists it, so the app shows the same text in the notification and the inbox. Essential kinds use FCM `priority: high` (SOS also uses the critical channel); the rest use normal priority.

Delivery (CARD-016): pushes are sent after the database transaction commits. A failed push is logged and dropped (the event is in the history anyway, and devices also sync). Tokens that FCM reports as unregistered or invalid are cleared. `grant_added` to kid devices goes to the kid's Android devices in the grant's pool, with an FCM time to live that ends at local midnight. Without `FIREBASE_SERVICE_ACCOUNT_JSON` nothing is sent.

As planned (CARD-034b), the Android kid app: starts Firebase itself from `BuildConfig` values read from the git-ignored `app-kid/google-services.json` (as the parent app, CARD-042), sends its token with `PUT /v1/device/push-token` each time its service starts and when the token changes, and hands every push's `msg` to the same handler as a WebSocket frame. A `grant_added` that is not the answer to a request shows "Dad added 15 min of Phone time" (or "took away") on the answers channel, one notification id for all grants, so the same grant from both paths shows once.

When the server sends to kid devices (CARD-017). Every message goes by WebSocket to each connected device it is for; "and FCM" means Android devices with a push token get it by FCM too:

| Change | Message | To | FCM |
|---|---|---|---|
| A grant or lock now | `grant_added` | the kid's devices in the grant's pool | high priority, time to live until local midnight |
| Schedule, contacts or kid name changed | `state_changed` | the kid's devices | normal priority, time to live 24 h |
| Family settings, parents (added, edited, removed), message presets, parent-code secret | `state_changed` | every device of the family | normal, 24 h |
| Device renamed or moved to another pool | `state_changed` | that device | normal, 24 h |
| A kid asks for more time (CARD-018) | `state_changed` | the kid's other devices in that pool | normal, 24 h |
| A parent answers a time request (CARD-018) | `request_resolved` | the kid's devices in the request's pool | high priority, time to live until local midnight |
| A parent approves or denies parent mode, or starts or ends it from the app (CARD-019) | `parent_mode` | that device | high priority; time to live until it ends (24 h for "until ended", 1 h for an end or a no) |
| A parent sends a message (12.13) | `messages_changed` `{ messageId }` | every device of the kid | high priority, time to live 24 h |
| A kid message from another device, a parent saw the kid's messages, a message read or a question answered on another device (12.13) | `messages_changed` `{ messageId: null }` | the kid's devices (not the one that did it) | none |
| Usage uploaded | `state_changed` | the kid's other devices in that pool | none (uploads come every minute; Android counts the others' use at its next sync) |
| A parent changes an app rule or the approval switch, or an install is held (section 12.4) | `state_changed` | the kid's Android devices | normal, 24 h |
| App usage uploaded for a package with a `limit` rule | `state_changed` | the kid's other Android devices | none (as usage uploads) |
| Device revoked, kid archived, or a PC account enrolled again | the socket is closed with code 4401 | those devices | none |

Messages are sent after the change commits; a failure is logged and dropped.

WebSocket details: the device sends `{ "type": "ping" }` every 30 s and the server answers with the envelope `{ "v": 1, "type": "pong", "at": <server time>, "data": {} }`. Any message from the device counts as a sign of life; a socket silent for 75 s is closed with code 4408, and the device reconnects (section 8.3). Other messages from the device are ignored: usage uploads and everything else stay on REST. The server keeps the connected sockets in memory (one server process); a device may briefly have two while it reconnects.

## 11. Authentication and security

### 11.1 Parents (Q14)

1. Enter email → server emails a 6-digit code (expires 10 min, max 5 attempts, max 5 codes per email per hour).
2. Verify → access token (JWT, HS256, 15 min, claims: `sid` session id, `sub` parent id, `fam` family id, `roles`) and refresh token (opaque 32 random bytes, stored hashed, 90-day sliding, rotated on each use).
   Details (CARD-011): a code row is stored for every requested email, known or not, so the per-email limit does not reveal which emails exist; only emails of enabled parents in enabled families, and `SUPER_ADMIN_EMAIL`, are actually sent a code. Only the newest unexpired code for an email works, and a successful sign-in uses up all of that email's codes. Codes are stored as HMAC-SHA256 keyed with `JWT_SECRET`. Per IP (Cloudflare's `CF-Connecting-IP`): 20 code requests per hour and 30 verify attempts per 15 minutes, in memory.
3. Android parent app stores tokens in app storage encrypted with an Android Keystore key, and requires `BiometricPrompt` (strong biometric **or** device PIN/pattern) every time the app is opened after 5 minutes in the background.
4. The web app keeps the refresh token in an `HttpOnly; Secure; SameSite=Strict` cookie and the access token in memory.
   Details (CARD-022): for `client: "web"` the server sets `st_refresh` (`Path=/v1/auth`, 90 days) and leaves `refreshToken` out of the JSON body; the web app refreshes with `{}` and the cookie, and logout deletes it. The session's stored `client` decides body or cookie. Android is unchanged.

Email is sent over SMTP with nodemailer using env vars, so the provider can be swapped by config alone. Provider (decided 22 Oct 2026): **Brevo SMTP relay**, reusing James's existing Brevo account (the one the Stremio AI Recommender uses):

| Env var | Value |
|---|---|
| `SMTP_HOST` | `smtp-relay.brevo.com` |
| `SMTP_PORT` | `587` (STARTTLS; `465` means implicit TLS) |
| `SMTP_USER` | Brevo SMTP login (secret-ish, from the existing deployment, never committed) |
| `SMTP_PASS` | Brevo SMTP key `xsmtpsib-…` (secret, from the existing deployment, never committed) |
| `SMTP_FROM` | `no-reply@example.com` (already a verified Brevo sender) |
| `SMTP_FROM_NAME` | `ScreenTime App` |

If `SMTP_USER`, `SMTP_PASS` or `SMTP_FROM` is unset, the server logs the code to the console instead of sending (dev and tests only). Email subject: "Your ScreenTime sign-in code: 123456".

### 11.2 Devices

Each kid device gets an opaque 32-byte token at enrolment, stored hashed on the server. Revoking a device in the parent app kills the token. Android stores it in app private storage (protected by Device Owner restrictions). Windows stores it in `C:\ProgramData\ScreenTime\` with an ACL of SYSTEM and Administrators only.

### 11.3 Enrolment (Q22)

1. Parent: kid → "Add device" → picks Phone, Tablet or PC.
2. Server creates a 6-digit code valid for 10 minutes, unique among unused unexpired codes. The app shows the code in large digits and a QR code containing `screentime://enrol?host=<hostname>&code=<code>`, where the hostname is the one the parent app used to reach the server (the public hostname in production).
3. Kid device: Android setup screen scans the QR (CameraX + ML Kit barcode, bundled model) or takes the code typed in. Windows: the installer asks for server hostname and code.
4. `POST /v1/enrol` → device token. A code works once. A wrong code matches no row, so guesses are limited per IP: 10 enrol calls per 15 minutes, then 429. The code's form must fit the platform (phone and tablet: Android; PC: Windows), else 409 and the code stays usable. The device's form comes from the code and its pool from the form. Enrolling the same Windows machine and account again revokes the old device row. `enrolment_codes.attempts` is not used in v1.
5. A `device.enrolled` event is written (payload `{ name, form, platform }`); parents get it as a notification once push exists. The device name starts as the model (Windows: `<user name> on <model>`), at most 40 characters; parents can rename it.

### 11.4 Server

- Postgres RLS by `family_id` (section 6). The super admin role is used only in `/v1/admin/*`.
- Rate limits per IP and per email on auth and enrolment.
- `JWT_SECRET`, `DATABASE_URL`, `SUPER_ADMIN_EMAIL`, `PUBLIC_HOSTNAME`, SMTP vars (11.1), `FIREBASE_SERVICE_ACCOUNT_JSON` and `WEB_DIR` (set by the image) come from env. Never commit secrets; `deploy/.env.example` lists them.

## 12. Enforcement per platform

### 12.1 Android kid app (phone and tablet, one APK)

**Setup (Q6/Q9, no wipe)**, documented in `docs/guides/android-provisioning.md`:

1. On the kid device: temporarily remove every account (Settings › Accounts), extra users and guest, and any work profile. Turn on USB debugging.
2. From James's PC: `adb install app-kid.apk`, then `adb shell dpm set-device-owner au.screentime.kid/.admin.KidDeviceAdminReceiver`, and on a phone with a SIM `adb shell cmd role add-role-holder android.app.role.CALL_REDIRECTION au.screentime.kid` (an app cannot give itself the call redirection role, CARD-036). On every Android device also `adb shell cmd appops set au.screentime.kid GET_USAGE_STATS allow` (Device Owner cannot grant usage access, section 12.4).
3. Re-add the Google account. Open the app, scan the enrolment QR.
4. The app then applies restrictions, and USB debugging is turned off by `DISALLOW_DEBUGGING_FEATURES`.
5. Also turn on Android's own Emergency SOS with the parents as emergency contacts.

**Device Owner policies applied at startup** (once enrolment is confirmed, then on every start; CARD-030 applies the restrictions, auto time and permission grants, CARD-033 and CARD-036 the Lock Task packages; a **debug** build is test-only, keeps USB debugging on and does not block uninstalling, so a developer can always undo it with `adb shell dpm remove-active-admin`):

- `setUninstallBlocked(self)`, user restrictions `DISALLOW_APPS_CONTROL`, `DISALLOW_SAFE_BOOT`, `DISALLOW_FACTORY_RESET`, `DISALLOW_CONFIG_DATE_TIME`, `DISALLOW_DEBUGGING_FEATURES`, `DISALLOW_ADD_USER`, `DISALLOW_AIRPLANE_MODE`. Auto time and auto time zone forced on.
- **USB debugging in parent mode** (James, 12 Nov 2026): while parent mode is on, from the parent app, the web app or the parent code on the device, `DISALLOW_DEBUGGING_FEATURES` is lifted, so a parent can use adb (over USB or wireless debugging) on the kid's device, for example to debug an app. It comes back within a minute of parent mode ending, and on every start. Android turns the USB debugging setting off whenever the block comes back, so the parent turns it on in Developer options each time. Lifting it is not a `tamper.policy` attempt.
- Factory Reset Protection is **not built** (James, 6 Nov 2026): a known gap. Reset from Settings is blocked, but a reset from the recovery menu takes Screen Time off the device. It would need James's numeric Google ID as a family setting and a way to take it off again.
- Self-grant runtime permissions (phone, SMS, notifications, camera for QR) with `setPermissionGrantState`. **Location only during an SOS** (James, 11 Nov 2026): while the app held it, Android kept telling the kid "ST Kid has location access". The SOS grants it at its start, and the service gives it back once the SOS has ended and everything is sent, with the screen off, because Android stops the app when a permission is taken away and then starts the service again.
- Lock Task packages: our app, plus the system dialer / in-call UI package (resolved at runtime from `TelecomManager.getDefaultDialerPackage()`) only on devices with cellular.

**Counting (Q19):** a segment starts on `ACTION_USER_PRESENT` (unlocked) and ends on `ACTION_SCREEN_OFF`, on shutdown, and whenever the device becomes locked by us or enters parent mode. Timestamps only, no ticking timers. Open segment flushed to the local database every minute and on every event.

**Missed unlocks (25 Nov 2026).** On some devices the app hears the unlock while Android still says the lock screen is up, or not at all (Riley's tablet and Pixel counted nothing for days). So a segment also starts (1) at the service's check while the device is in use and counting with nothing open, and (2) at `ACTION_SCREEN_OFF` with nothing open while counting, for a look shorter than that check; an unlock that still looks locked is also looked at again 2 seconds later. The start is where Android's own events (`KEYGUARD_HIDDEN`, or `SCREEN_INTERACTIVE` within the lock delay; read with usage access, moved to the trusted clock) say the device was last unlocked, but never before counting last started (service start, or the end of a block, parent mode, an SOS or an always-allowed app) or the end of the device's last segment, so nothing counts twice; without such an event, the time of the check (none at screen off). The log says each time (`unlock: missed …`).

**Foreground service:** type `systemExempted` (allowed for Device Owner). Holds the persistent notification (16.2). Schedules exactly one `AlarmManager.setExactAndAllowWhileIdle` alarm for the next event (warn 1, warn 2, lock, bedtime, wake, midnight). Starts on boot (`BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED`).

As built (CARD-031): `service/KidService` is the `systemExempted` foreground service, started when the kid taps **Yes**, on every later app start, after a reboot (`BOOT_COMPLETED`) and after an app update (`MY_PACKAGE_REPLACED`). Its notification says only "Screen Time is on" until CARD-032. It listens for `SCREEN_ON`, `USER_PRESENT` and `SCREEN_OFF` while it runs. "In use" means interactive and the keyguard not locked: a segment starts when that becomes true (a second event does not start a second segment) and ends at screen off. Once a minute while in use the open segment's last-seen time is saved; a segment left open by a crash, a reboot or an update ends at its last-seen time when the service starts again. Segments live in a Room table (`kid.db`, Room 2.8 with KSP) with a version per row, so a change made during an upload is sent again; sent segments are deleted 30 days after they end. Sync = upload every changed segment (500 per call), then `GET /v1/device/state` with `If-None-Match`; the snapshot and its ETag are kept in `state.json` and `state.etag`. Syncs happen when the service starts, every 5 minutes while in use, at screen off, at unlock when the last sync is older than 2 minutes or failed, and when the network comes back after a failure. A failed sync marks the open segment `recordedOffline`, or when none is open the newest segment the server has not got (the sync at screen off failed). The trusted clock is the server time of the last answer (body `serverTime`, or the `Date` header on a 304) plus `elapsedRealtime`, kept per boot (`Settings.Global.BOOT_COUNT`); after a reboot without the server it is the wall clock, never earlier than the last trusted time. After every sync and unlock the service runs the engine on the snapshot with its own segments in place of the server's copies, and logs it (`adb logcat -s KidService`); the screens use it from CARD-032. A 401 is only logged for now.

As built (CARD-032): there is **no AlarmManager alarm**. Warnings and locks only matter while the device is in use, and then the screen is on and the service runs, so the service's own loop wakes up at the next warning, lock or period boundary (`nextCheckAtMs`, at least once a minute) and runs the engine again; when the screen comes back on, the unlock runs it at once. A bedtime or midnight that passes while the screen is off is picked up at the next unlock. Each run publishes a `KidStatus` (`status/`): the notification (title "Phone · 1h 12m left" or the lock headline, text "Bedtime 8:30 pm", "Phone is back at 7:00 am" or "New time tomorrow", sub text "Offline" after a failed sync, the chronometer counting down to the lock on the wall clock), the main screen through `StatusHub`, and the warnings. `WarningTracker` shows each warning once when the time to the lock falls to `warn1Min` or `warn2Min` while in use; more time from a parent lets it show again. "Time to the lock" is the time until `nextLockAt`, so bedtime counts too. Warnings use the channel "Time warnings" (high importance, no sound); the second one buzzes on a phone. The notification has no actions yet (ask and message come in CARD-035). The main screen replaces "All set": "Hi Alex", the 240 dp ring (the part of today's time that is left; `displayMedium` bold for the number, since `displayLarge` does not fit "10h 30m" in the ring), "Phone left", the bedtime line and "Offline · still counting". It counts down every second from `elapsedRealtime`. Its buttons come with their cards (035, 037, 038). `server/scripts/dev-bedtime.ts` moves a kid's bedtime to a few minutes from now for testing.

As built (CARD-033): when the engine says locked, the service ends the open segment and opens `block/BlockActivity` (its own task, out of Recents), which pins itself with `startLockTask()`. Lock Task allows only our package, with the power menu and the phone's own lock screen (`LOCK_TASK_FEATURE_GLOBAL_ACTIONS`, `LOCK_TASK_FEATURE_KEYGUARD`), so Home, Recents and the shade are gone but the lock screen's emergency call still works; the dialer joins the list in CARD-036. Nothing counts while blocked ("in use" also means not blocked). While blocked with the screen on the service syncs at least every 30 seconds, so a grant or a later bedtime shows within about 30 seconds (FCM and the WebSocket make it faster in CARD-034). When the engine says unlocked, the block screen calls `stopLockTask()` and closes, and a segment starts if the screen is on and unlocked. The service opens the block screen from the background; Android lets a Device Owner do that, and the CARD-033 emulator run checks it, also after a reboot. The policies are applied again at every service start. The block screen shows the time, a moon (bedtime, early morning) or an hourglass (out of time), the headline and when the device is back; its buttons come with CARD-035 to CARD-038. A failed sync now marks every segment the server has not got as `recordedOffline`, not only the newest, and syncs never overlap (CARD-032 found a slow failing sync plus a quick unlock marking the wrong segment).

As built (CARD-034): while the device is blocked with the screen on, the service keeps the WebSocket (`live/LiveChannel.kt`) open to `GET /v1/device/ws`, with the device token in the upgrade request; the address is the server address with `https` turned into `wss` (`http` into `ws` for the emulator). It sends `{ "type": "ping" }` every 30 s and treats a socket that has said nothing for 75 s as dead. Every envelope except `pong` makes the service sync, and so does every connect, since a message may have been missed while it was down; the service's own loop does the sync, never the socket's coroutine. After a failure or a close the channel waits 1, 2, 4 … 60 s (±20%) and tries again, a revoked device too (a 401 screen comes later). While the socket is open the 30-second poll stops; while it is down the poll runs as in CARD-033 (the "10 s for 2 min" poll of section 8.3 is not built: the socket makes it unneeded). When the device unlocks or the screen goes off, the socket is closed. A grant reaches the emulator in about a second. FCM, for a device that is not blocked or has its screen off, comes in CARD-034b. `server/scripts/dev-grant.ts` adds or removes time through the API as the family's first parent, so the push can be tried without the parent app.

As built (CARD-035): the main screen and the block screen have **Ask for more time** and **Message Mum and Dad** (the names are the family's parents, oldest first: "Message Dad", "Waiting for Mum or Dad…"). The ask sheet sends `POST /v1/device/time-requests` with 15, 30 or 60 minutes and an optional reason; the message sheet sends a preset (with its `presetId`) or the kid's own words with `POST /v1/device/messages`, then shows "Sent ✓" for 1.5 s. Each send keeps its id for a retry and gets a new one when the kid changes what is sent. There is no queue: offline, the sheet says "Can't reach Dad right now. Check the internet and try again." and the kid taps **Send** again; a 409 (already asked) closes the sheet like a success. After a send the screen asks the service to sync, so the snapshot's `pendingRequest` shows "Waiting for Dad…" (pulsing dot) and greys out **Ask for more time**. While a request waits and the screen is on, the live channel stays open even when the device is not blocked. A `request_resolved` envelope shows "Dad said yes! +30 min 🎉" (green) or "Dad said not this time" for 4 s on whichever screen is up, and as a heads-up notification (channel "Answers from your parents"); the snapshot then brings the grant. The notification actions, the contact row, Emergency, SOS and "I'm the parent" come in later cards. `server/scripts/dev-answer.ts` answers the kid's pending request as the family's first parent, for trying it on the emulator.

As built (CARD-036): on a phone with a SIM (`device.form` phone and `hasCellular`), the block screen has a row of round call buttons above **Ask for more time** (each parent with a mobile, oldest first, then the kid's contacts in the parents' order; 64 dp circles in the avatar colours with the initials, the name under it; the row scrolls sideways) and **Emergency 000** (the family's number, outlined in the dark theme's light red) under **Message**; tablets and phones without a SIM have neither. A tap calls at once with `TelecomManager.placeCall`; **Emergency** opens the dialer with the number filled in (`ACTION_DIAL`). The Lock Task list now holds, on a phone, the default phone app, the phone app the phone came with and `com.android.server.telecom` (the "Call with" choice on two-SIM phones), so the call screen and the dialer open over the block screen and Back or hanging up returns to it. `calls/CallGuard` is the `CallRedirectionService`: while blocked it cancels a call to any number that is not on the list or the family's emergency number, with a toast "Right now you can only call the people on your list"; numbers match after taking out spaces, dashes, dots and brackets, and the national form with a leading 0 matches the international one. Android never asks it about emergency numbers, and while the device may be used, or before the first status, every call goes through. It only works while the app holds the call redirection role, given with adb at setup; without it the app logs a warning at every start (the tamper event and the "caught" screen for a stopped call, and for a missing role, come with CARD-039). The block screen now scrolls when it does not fit (a phone on its side). `server/scripts/dev-contacts.ts` gives the family's first parent a mobile number and sets a kid's contacts through the API, for trying it on the emulator.

**Blocked state (Q2, Q28):** when the engine says `locked`, the app starts `BlockActivity` and calls `startLockTask()`. Home, Recents and the notification shade are disabled. The same screen is used for out of time, bedtime and before wake; only the copy changes. On unlock (grant, wake-up or parent mode) it calls `stopLockTask()` and finishes.

From the block screen:

- **Phones with cellular:** call buttons for each parent and each always-callable contact (`ACTION_CALL`), an emergency button that opens the dialer with the family emergency number filled in (`ACTION_DIAL`, apps cannot place emergency calls directly), and SOS (section 15). While locked, `CallRedirectionService` cancels outgoing calls to numbers not on the list; emergency numbers always go through.
- **All devices:** Ask for more time, Message Mum/Dad, I'm the parent.
- **Tablets and Wi-Fi devices:** no call, emergency or SOS buttons (Q28, Q31).

Messages and requests are sent through the server. If the phone has no data, the message is offered as an SMS to all parents instead ("No internet. Send as a text?").

**Updates (CARD-059, James, 6 Nov 2026).** A release build has USB debugging off and cannot be uninstalled, so the kid app updates itself from the family's server. `android/publish-kid.ps1` puts a signed APK and `kid.json` in the server's releases folder (`RELEASES_DIR`, a read-only mount), the file first and `kid.json` last; `-DeviceId` offers it to one device first, so a bad version does not reach every device. After a sync the service asks `POST /v1/device/app-update/check` (every 6 hours; every minute in a debug build), which also stores the app version for the parents to see. It downloads on a network that is not metered, checks the size and SHA-256, and installs with `PackageInstaller`, without asking because it is Device Owner, when the screen is off and no SOS is running. Android itself refuses a file with another signature or an older version. Once a checked file is ready, a notification says "An update to Screen Time is ready" with **Update now** (James, 11 Nov 2026), which installs at once, screen on or not, unless an SOS is on; if nobody taps it, it still installs by itself at the next screen off. The signing key is in `android/keystore.properties` and a keystore outside the repo: **losing it means no more updates without setting every device up again.** A debug build is test-only, which Android refuses to update silently, so a run that proves updating builds with `-PkidTestOnly=false`.

**One-tap updates for the family's own apps (James, 13 Dec 2026).** On a real kid's device the Install button of Android's installer was dead outside parent mode (cause not found: it works on the emulator with every policy on), so an app of the family's own could not update itself. `PartnerInstallProvider` lets such an app hand over its downloaded APK (`call("install")` with a file descriptor) and installs it as Device Owner, without asking. It trusts nothing the caller says: Android names the caller, the app must be on the list in the code (`PARTNER_APPS`, package and signing certificate; today only Word Games), the file must be the same app with the same signature and a higher version, and it is checked from the kid app's own copy. It never installs an app that is not on the device. Afterwards the app opens again, unless the screen is off, time is up or an SOS is on. On a device without the kid app, or with an older one, the app uses Android's installer as before.

**Removal (CARD-059).** In parent mode the main screen has **Remove Screen Time**. It always asks for the parent code, even though parent mode is already on, because parent mode can be turned on remotely while the kid holds the device. Then the app tells the server (`POST /v1/device/removed`: the device is revoked and parents get `device.removed`; offline it carries on, and the device stays listed until a parent removes it), frees every blocked app, clears its policies, gives up Device Owner, forgets its enrolment and opens Android's uninstall question. If that question is cancelled, the app shows the setup screen. Without Device Owner the service does not start, since Android refuses its foreground type.

**The parent app (CARD-054)** is signed with the same key file and needs no Device Owner. It is installed once from the download page (or with adb) and then updates itself on a parent's tap (section 12.7).

**minSdk = 34 (Android 14)**, decided 22 Oct 2026: the XPPen tablet runs Android 14 and the Pixel 7 is newer. This lets the app use foreground service type `systemExempted` everywhere with no fallback code. `targetSdk` = 36 and `compileSdk` = 37 (Compose 1.12, in BOM 2026.09, requires compileSdk 37; found 22 Oct 2026). The parent app uses the same minSdk.

### 12.2 Windows kid enforcer

**Install** (documented in `docs/guides/windows-install.md`): kids use **standard** accounts, parents use admin accounts. A parent runs the MSI as admin. The installer asks for the server hostname, then a parent signs in once and picks the kid for each local standard account (or enters an enrolment code per account). The service is registered for automatic start, restart on failure (0 s, 5 s, 30 s) and Safe Mode (`SafeBoot\Minimal` and `Network` registry keys). As built (CARD-052b): the asking is a setup window in the tray program (`Tray\ScreenTime.Tray.exe --setup`, Start menu "Screen Time Setup"), which restarts itself as administrator (UAC). It checks the server (`GET /health`), then a parent signs in once (email, then the emailed 6-digit code: `POST /v1/auth/otp/request` and `/v1/auth/otp/verify` with `client: web` and the label "Screen Time Setup on <PC name>"; the access token stays in the window's memory, the refresh cookie is dropped, and Finish or closing the window signs out with `POST /v1/auth/logout`). It lists the enabled local accounts without Windows' built-in ones (administrators show as parents, never limited); each standard account gets a picker of the family's kids (`GET /v1/kids`) plus "Not limited". Picking a kid and Connect makes a PC code for that kid as the parent (`POST /v1/kids/{kidId}/enrolment-codes`, `form: pc`) and enrols the account with it through `ScreenTime.Service.exe enrol`, so the parent never sees a code; an enrolled account shows its kid and can change to another kid. "Have a code instead?" keeps the typed 6-digit code per account for a parent who can't get the email on that PC. Finish restarts the service.

**Updates and removal (CARD-054, tried in Windows Sandbox):** a newer MSI, from CI's build, replaces the old one in place and keeps the accounts connected. Uninstalling removes the service and gives the time zone right back, and leaves `C:\ProgramData\ScreenTime`. The version a PC reports to the server is the service's own, not the MSI's.

**Self-update (CARD-061, James, 16 Nov 2026).** The service asks `POST /v1/device/app-update/check` at the first sync after start and every 6 hours; the server offers `windows.json` from the releases folder (written by `deploy/publish-downloads.ps1 -Windows`, with `versionCode` = the CI run number, and `-DeviceId` to offer it to one PC first). The service downloads `GET /v1/device/app-update/msi` into `C:\ProgramData\ScreenTime\updates` (SYSTEM and Administrators only), keeps it only when its size and SHA-256 match the offer, and installs it when no kid session is unlocked or in parent mode, or 24 hours after the download at the latest. To install, it stops restarting and judging its trays, sends each the pipe line `{"type":"quit"}`, and runs `msiexec /i … /qn /norestart` from a one-time SYSTEM scheduled task (`ScreenTimeUpdate`); the MSI stops the old service and starts the new one. **No restart:** tried in Windows Sandbox on 16 Nov 2026 (0.1.88 to 0.1.89), msiexec returned 0 with nothing of Screen Time waiting for a reboot. The same test showed the old tray keeps running through an upgrade (two trays afterwards), which is why the service closes them first. The new service checks the stored pending update at start; after 3 failed attempts it stops trying that version until a newer one is offered. A console run never installs. A PC on a version without this feature needs one manual install.

**ScreenTime.Service** (LocalSystem, Native AOT):

- Tracks sessions with `SERVICE_CONTROL_SESSIONCHANGE`: segment starts on logon or unlock of a **mapped** kid account on the active console session; ends on lock, logoff, disconnect, suspend and shutdown (Q19, no idle pause).
- Keeps the WebSocket, uploads usage every 60 s, runs the engine per mapped account, stores state in SQLite at `C:\ProgramData\ScreenTime\state.db`.
- Starts `ScreenTime.Tray.exe` in each mapped kid session with `CreateProcessAsUser`, and restarts it within 2 s if it exits.
- Talks to the tray over a named pipe `\\.\pipe\ScreenTime.<sessionId>`, ACL: SYSTEM and that kid's SID only. Messages are JSON lines.

**Lock (Q7):** at zero (or bedtime, or before wake) the service tells the tray to call `LockWorkStation()`. If the tray does not confirm within 2 s, the service calls `WTSDisconnectSession` on that session, which also returns to the lock screen. The kid is never signed out. If the kid unlocks while still out of time, the tray shows a toast "Out of Screens time. Ask Mum or Dad." and the session is locked again after 10 s. Usage during those 10 s is not counted.

**Stall guard (CARD-073, after 21 Nov 2026, when a PC ran 1 h 52 min over because the service stopped working for 4 h 51 min).** No call the service makes may wait without end: a write to the tray's pipe is given up after 3 s (the pipe is dropped and the tray reconnects), and the lock never waits on the tray. The 1-second lock loop waits at most 2 s for the service's shared lock and still locks an out-of-time session without it. A watchdog that does not use the shared lock logs and then ends the service process (so Windows restarts it, 0 s) when the lock loop has made no pass for 60 s, whether or not a kid is using the PC; the restarted service locks an out-of-time session as at any start.

**Locked PC (Q32):** the Windows lock screen cannot show our buttons. The kid asks in person or from their phone; a parent grants time or starts parent mode remotely from the parent app, and the kid can then unlock normally.

**Hardening at install** (PCs are Windows 11 Pro): remove the "Change the time zone" right (`SeTimeZonePrivilege`) from the **Users** group via `LsaRemoveAccountRights` (works on any edition, no Group Policy needed). Windows grants it to Users, not to accounts one by one, so it cannot be taken from kid accounts alone; parents keep it as Administrators. As built (CARD-052): the service's `harden` command does it during install and `unharden` gives it back on uninstall, both run by the MSI as SYSTEM; the guide also recommends a BIOS password and disabling USB boot. Pro also allows Local Group Policy and AppLocker, which the future app-allowlist feature can use.

### 12.3 Parent mode (Q15, Q24)

Parent mode makes one kid device unlocked and not counting for a chosen time. It is the only pause.

1. On the kid device the parent taps **I'm the parent**.
2. Device sends `POST /v1/device/parent-mode-requests`. Every parent gets a `parent_mode.request` push with actions. A parent opens it (biometric unlock), picks **2 min, 5 min, 15 min, 1 h or Until I end it**, and approves. The device gets a `parent_mode` push and unlocks.
3. If the device is offline, or no one answers, the same screen offers **Enter parent code**: a 6-digit TOTP (RFC 6238, SHA-1, 30 s step, accept ±1 step) shown in the parent app, computed from the family `parent_code_secret`. After a correct code the device asks the duration and starts locally, then reports it with `POST /v1/device/parent-mode` (sent again until the server has it), which raises a `parent_mode.used` event.
4. A parent can also start parent mode remotely from the parent app's device screen (needed for a locked Windows PC).
5. While active: no segments are recorded, Lock Task is off, and a banner/notification says "Parent mode · ends 4:15 pm" with **End now**.
6. "Until I end it" lasts until a parent ends it on the device or in the parent app.
7. All parents get a `parent_mode.used` notification whenever it starts (Q15).

As built (CARD-037), on the Android kid app: **I'm the parent** is a quiet text button at the bottom of the main screen and the block screen. It opens "Hand to a parent", which at once sends `POST /v1/device/parent-mode-requests` (one id each time it opens; a 409 means parent mode is already on) and says "We've asked Mum and Dad to approve." with a spinner; while it is open the live channel stays open, so a parent's yes unlocks within seconds and a no shows "Dad said no.". **Enter parent code instead** asks for the 6 digits (number keypad), checks them on the device against the family secret from the state snapshot (`family.parentCodeSecret`) and the trusted clock, and then asks "How long?" (2 min, 5 min, 15 min, 1 hour, Until I end it). The service keeps a code session and an **End now** in SharedPreferences (`parent_mode`) until the server has them, and sends them before each sync (`POST /v1/device/parent-mode`, then `POST /v1/device/parent-mode/end`). Parent mode is on when the snapshot's `parentMode` says so (until its `endsAt`), or when a code session the latest snapshot cannot know about yet is still running; an **End now** on the device beats any snapshot made before it. While it is on, the block screen closes, nothing is recorded, the notification says "Parent mode · ends 4:15 pm" / "Time isn't counting" with an **End now** action, the main screen shows the same line with **End now** in place of the kid's buttons, and the live channel stays open while the screen is on so a parent can end it from the app. When it ends (its time runs out, **End now**, or a parent ends it) the device is blocked again at once if it is out of time or bedtime. `server/scripts/dev-parent-mode.ts` answers yes or no, prints the parent code, or ends parent mode as the family's first parent, for trying it on the emulator.

### 12.4 App control (Android phones and tablets only: Q34 to Q38)

Windows has none of this. Everything is enforced on the device from the snapshot, so it keeps working offline.

**What Android allows.** Tried as Device Owner on the API 37 Play Store emulator, 5 Nov 2026, with throwaway code:

| Thing tried | Result |
|---|---|
| `setPackagesSuspended` on Chrome, YouTube, Gemini, Google | Works. The icon greys out and the app will not open. YouTube closed at once when suspended in front |
| The same on Play Store | Refused: "required for package verification" |
| The same on Settings, the default dialer, the launcher, our app | Refused |
| The same on Google Play services (`com.google.android.gms`) | **Accepted, and would break FCM.** Android does not protect it, so we must |
| `setApplicationHidden` on Play Store | Works. No launcher activity, and `market://` links stop resolving |
| Opening a suspended app | Android's own dialog: "Blocked by work policy", then "For more info, contact your IT admin" until `setShortSupportMessage` replaces that line (CARD-057) |
| `setPermissionGrantState` for `PACKAGE_USAGE_STATS` | Refused, so setup uses adb (12.1) |
| `getInstalledPackages` plus a launcher query | 266 packages, 22 with an icon |
| `getInstallSourceInfo` | Pre-installed: no installer. adb: initiated by `com.android.shell` |
| `UsageStatsManager.queryEvents` with usage access | Gives each app's `ACTIVITY_RESUMED` and `ACTIVITY_PAUSED` with times |
| `PACKAGE_ADDED` and `PACKAGE_REMOVED`, registered in code | Delivered to a running app, on a reinstall |
| `pm suspend` from the adb shell | Refused because of `DISALLOW_APPS_CONTROL`, so tests must go through `DevicePolicyManager` |

Not tried yet, so **each card's rehearsal or the rollout must prove it**: a real Play Store install (expected installer `com.android.vending`); audio from a blocked app stopping; whether hiding Play Store stops updates; a real private space being refused; and all of it on the real Pixel and XPPen tablet, since makers can change these rules. CARD-057's rehearsal proved a new package's broadcast, the dialog's new line, and that an app reinstalled after a block comes back free, so the device must ask Android what is blocked instead of trusting what it saved. CARD-058's proved that **a kid can turn off usage access with one tap in Settings**, with the app as Device Owner, and that an upload must leave out parent mode even when it has just ended, because the server never lowers a value.

**Permissions and policies.** The manifest adds `QUERY_ALL_PACKAGES` and `PACKAGE_USAGE_STATS`. `Policies` adds `DISALLOW_ADD_PRIVATE_PROFILE` on Android 15 and later, because apps in a private space cannot be listed or blocked. A device set up before this card has USB debugging off, so a parent turns usage access on in Settings during parent mode instead of using adb.

**The app list (Q34).** The list holds apps with a launcher icon, except the kid app itself; other packages cannot be opened by a kid. `source` is `preinstalled` for a system app, even one updated later, `play` when the installer is `com.android.vending`, and `other` for the rest. `blockable` is false for the never-block list below. The service registers for `PACKAGE_ADDED` and `PACKAGE_REMOVED` while it runs and also compares against its last list at every start and sync, so an install made while it was down is still found. An app the device itself hid (below) stays on the list as installed. It sends the whole list with `PUT /v1/device/apps` when the list changes, and retries until the server has it.

**What the server does with a list.**

- The device's first list is the baseline: rows get `baseline = true` and raise nothing. `firstUsedAt` in that list comes from the usage history Android still holds, so apps already in use never raise a first-use alert.
- After that, a package new to the device, or back after being removed, writes `app.installed` (payload `{ package, label, source, deviceName }`). With `new_app_approval` on and no rule for the kid, the server also writes a `held` rule, and the event's kind is `app.approval` instead, with the same payload.
- The first non-null `firstUsedAt` for a row writes `app.first_used` (payload `{ package, label, deviceName }`), per device and only once, even after a reinstall. The earliest time wins.
- A package missing from the list gets `removed_at`. That raises no event.

**First use.** While the screen is on, the service reads usage events at least every 30 s. The first `ACTIVITY_RESUMED` of a package on the list sets its `firstUsedAt`. Our own app and the launcher are never reported.

**Blocking (Q35).** After every sync, every list change and every end of parent mode, the service works out which packages should be blocked from the snapshot, and makes the device match: blocked if the rule is `blocked` or `held`, or `limit` with the time used up. It first tries `setPackagesSuspended`. A package Android refuses is hidden with `setApplicationHidden`, which is how Play Store is blocked. A package that is no longer meant to be blocked is released. The service keeps what it applied in SharedPreferences, so it can release packages after a restart and keep hidden apps on the list, and it checks that against Android each time. A rule for an app not on this device is skipped.

**Never blocked,** whatever the snapshot says, and reported with `blockable: false`: our own app, Google Play services (`com.google.android.gms`, `com.google.android.gsf`), Settings, the launcher, the default dialer and the system dialer, the default SMS app (SOS texts need it, section 15) and the permission controller.

**New apps (Q37).** With `newAppApproval` on, a package the device has not seen before and has no rule for is suspended by the device at once, without waiting for the server. Apps already on the device when the switch is turned on are not touched. A parent answers from the inbox or the Apps page: **Allow** writes `allowed`, **Block** writes `blocked`, and either writes the history event `app.answered` (payload `{ package, label, approved, byName }`), so the card leaves the inbox. Rules outlive an uninstall, so reinstalling a blocked app blocks it again.

**Daily limits (Q36).** The service adds up each package's time since local midnight in the family time zone from the usage events (resumed to paused, and ending at screen off), leaving out parent mode. Used time is that number plus `today.appUsage` from the kid's other devices. Two devices using one app at the same time count twice, which is simple and errs on the short side. Totals go up with `POST /v1/device/app-usage` at each sync, for every app and the last 8 days (12.9), so parents see them. While a limited app is in front, the service's loop also wakes when its time should run out. A warning shows at 5 minutes left. At the limit the app is blocked and a notification says "That's all your YouTube for today", on the "Time warnings" channel. Limits reset at the first check after local midnight; with the screen off, that is the next unlock. A device offline can run over; this is not reported, and nothing carries over. The sum is a small pure Kotlin function with JUnit tests. It is not part of the time engine, which is unchanged: app time keeps counting towards the pool as before.

**Parent mode and locks.** Parent mode releases every blocked app, including hidden ones, so a parent can use the Play Store and it can run updates; its end blocks them again. App time does not count during parent mode. When the device is locked by the engine, Lock Task still decides what can open. App blocks do not change during an SOS.

**Tamper.** Usage access is checked at each read. If it is off when it used to be on, the device raises `tamper.policy` with `missing: usage_access` and shows the caught screen. Blocks stay, since they do not need usage access. Until it is back, apps with a `limit` rule are blocked and first use is not detected. A package that should be blocked but is not, found at the check after a sync, is applied again without an event.

**Always allowed (James, 11 Nov 2026).** A parent can let an app run on one device even when that device's time is up, for example Clock for alarms, Calculator or Duolingo: per device, not per kid, from the Apps page (web and parent app), one switch per device under the app. It is stored as `device_apps.always_allowed` and set with `PUT /v1/devices/{deviceId}/apps/{package}/always-allowed`; the snapshot carries this device's list in `apps.alwaysAllowed`, leaving out apps that are blocked or waiting for a parent. An app that cannot be blocked cannot be ticked, and neither can a blocked or waiting one (409). Its time **never counts**, even while time remains: when one comes to the front the device ends its segment where the usage events say it came to the front, and starts a new one where it left. While time is up the block screen has **Apps you can still use**, a sheet of the apps' icons; each opens in front of the block screen and runs in Lock Task, which lets those packages in only then, and Back returns to the block screen. **From bedtime to wake-up they are closed**: the list is empty, Lock Task lets none in, and the block screen comes back over an open one. A block, an app waiting for a parent or a used-up daily limit wins over always allowed; time in the app still counts towards its own daily limit. Without usage access the device cannot see one in front, so its time counts.

**Known gaps, accepted.** Blocking an app does not block its website: youtube.com still works in Chrome. Parents who mean it should block browsers too, and turn on new app approval so a new browser cannot arrive. The in-app browsers of allowed apps stay open. The blocked dialog's title is Android's. Blocking Play Store may also stop app updates outside parent mode.

### 12.5 Download page (James, 11 Nov 2026)

`https://screentime.example.com/app` needs no sign-in. It reads the browser's user agent: Android with "Mobile" is a phone, Android without it a tablet, "Windows NT" a PC, and anything else gets everything; buttons at the bottom switch by hand. A phone gets **ST Parent** first and **ST Kid** second, a tablet the two side by side, a PC the **MSI** first and both APKs under "Setting up an Android phone or tablet from this PC". Each card has the version, the size, short steps and a link to the guide. `GET /v1/downloads` lists the latest file of each (`kid`, `parent`, `windows`, null when none) and `GET /v1/downloads/{app}/file` serves it as `ScreenTime-Parent-0.1.1.apk`, `ScreenTime-Kid-0.1.1.apk` or `ScreenTime-0.1.70.msi`. They read the releases folder: `kid.json` (from `android/publish-kid.ps1`, also when it is offered to one device only), and `parent.json` and `windows.json` from `deploy/publish-downloads.ps1`, which builds the signed parent app or takes the newest MSI that CI built on `main`. The files hold no secrets.

### 12.6 Games that ask for an administrator (Windows only: James, 16 Nov 2026)

Some games ask for an administrator at every start. Kids have standard accounts, so a parent had to type a password each time. Tried with Genshin Impact and Honkai: Star Rail, the games do not need it: only their launcher does. The PC starts them without it from a desktop shortcut that a parent turns on.

**What was tried.** On James's PC (Genshin 7.2, Google Play Games build) and on a kid's PC (standard account; Genshin 7.2 and Star Rail 4.7, both Epic Games builds), 16 Nov 2026:

| Thing tried | Result |
|---|---|
| The launcher (`HYP.exe`, HoYoPlay) | Its manifest says `requireAdministrator`, and `launcher.exe` starts it with an explicit "run as administrator". A per-user `RUNASINVOKER` compatibility flag does not stop the prompt |
| The game exe's manifest (`GenshinImpact.exe`, `StarRail.exe`) | `requireAdministrator` too. One prompt covers both because the game inherits the launcher's rights |
| The game exe started directly with the environment variable `__COMPAT_LAYER=RunAsInvoker` | Runs at medium integrity. Genshin on James's PC: signed in, entered the world, no kick. Both games on the kid's PC: reached the sign-in screen |
| The anti-cheat driver (`HoYoKProtect.sys` in the game folder) | Never seen registered or loaded, elevated or not. "Anti-cheat needs an administrator" was an assumption |
| A Google Play Games build started directly | Closes with "It will restart through Google Play Games", until `config.ini` next to the exe has `sub_channel=0` (it had `6`) |
| Star Rail's Epic build started directly | Loops on "Game initialization error", until `config.ini` has `sub_channel=0` (it had `3`). Genshin's Epic build starts as it is |
| From C#: `Process.Start` with `UseShellExecute = false` on an exe whose manifest demands an administrator | Error 740 without the variable; with it set only in the child's environment, the exe runs and is not elevated |
| Silver Palace, Epic build (the maintainer's PC, launcher 1.2.8.2379, 22 Dec 2026) | Epic starts `epic\Launcher.exe`, which asks for an administrator ("run as") to start `epic\<version>\SilverPalaceLauncherGlobal.exe`. The variable does not stop that. The game's own exe does not ask |
| `SilverPalaceLauncherGlobal.exe` started directly with the variable | Runs, not elevated, but only with what Epic passed on that start. Without it: "Please launch the game from the Epic platform". With only `-EpicPortal` and the product's ids it did not get in either |
| Epic asked by its link, `Launcher.exe` ended as soon as it opened (5 ms), then the launcher started directly with Epic's arguments | The launcher opened with no administrator prompt |
| A shortcut written with `IShellLinkW`, its icon set to the game's exe | Works from the tray (not Native AOT), also on a desktop that OneDrive moved |

Not tried: Silver Palace on a kid's PC, or past its launcher, or from its own website instead of Epic; a long play session on the kid's PC, whether a game update puts `config.ini` back (so the fix is applied before every start), whether a purchase on the official channel goes to the kid's Epic account, and any other game.

**Finding games.** The service looks over every fixed drive at start and every 6 hours, beside its other loops: folders nearest the root first, at most 6 folders deep and 200,000 folders, skipping `Windows`, `ProgramData`, `Users`, `Documents and Settings`, `$Recycle.Bin`, `System Volume Information`, `Recovery`, `PerfLogs`, `$WinREAgent`, `WindowsApps`, `node_modules` and `.git`, and never following links. It knows three games by their exe name: `genshin` (Genshin Impact, `GenshinImpact.exe`), `starrail` (Honkai: Star Rail, `StarRail.exe`) and `silverpalace` (Silver Palace from Epic, `SilverPalaceLauncherEpic\epic\Launcher.exe`). It sends what it found with `PUT /v1/device/games` once per account, and again only when the list changes.

**What the server keeps.** `device_games` has one row per PC account and game. A found game left out of a later list gets `removed_at` and leaves the snapshot, but keeps its `shortcut` choice for when it comes back. A parent can also add a program by its path (`custom`, id `custom-<uuid>`, shortcut on at once), at most 20 per PC account; the PC's list never touches those. Only an `.exe` on a drive letter is taken: `^[a-zA-Z]:\\[^<>:"|?*]*\.exe$`, up to 260 characters. Parent routes, all under a Windows device of the family (404 for none, 409 for an Android device):

| Method | Path | Body → answer |
|---|---|---|
| GET | `/v1/devices/{deviceId}/games` | → `{ games: [{ id, label, exePath, source, shortcut, removedAt }] }`, by label |
| PUT | `/v1/devices/{deviceId}/games/{gameId}/shortcut` | `{ shortcut }` → 204. On for a game that is gone → 409 |
| POST | `/v1/devices/{deviceId}/games` | `{ label, exePath }` → 201 and the game. The same path again, or a 21st → 409 |
| DELETE | `/v1/devices/{deviceId}/games/{gameId}` | → 204. A found game → 409 |

Each of them, and a PC's list that changes a game whose shortcut is on, sends `state_changed` to that device only.

**The shortcut.** After every sync, and when the tray connects, the service sends the tray the snapshot's `games` as a `games` pipe line. The tray makes the kid's desktop match: one shortcut per game, named `Play <label>.lnk` without the characters a file name cannot have (two games with one name get ` (2)`), with the game's own icon. The plain name is left to the launcher's shortcut, which asks for an administrator. A shortcut the kid deletes comes back at the next sync; one for a game turned off, or no longer found, is removed. The tray only ever deletes shortcuts it made, which it lists in `%LOCALAPPDATA%\ScreenTime\games.json`.

**Starting.** A shortcut runs `ScreenTime.Tray.exe --play <id>`, which reads `games.json`, starts the exe in its own folder with `__COMPAT_LAYER=RunAsInvoker`, and ends. For a known game it first reads `config.ini` next to the exe and, when `sub_channel` is one that stops a direct start (6 for Genshin, 3 for Star Rail), writes `sub_channel=0` and `cps=hoyoverse`, leaving every other line as it was. A program a parent added is started as it is. If the game is not in the list or cannot be started, a small message says so. Nothing runs elevated at any point, so a shortcut can only start what the kid could already start.

**Starting Silver Palace.** Only Epic can sign it in, so its shortcut asks Epic to start it (`com.epicgames.launcher://apps/…?action=launch`), waits up to 2 minutes for `epic\Launcher.exe`, reads its command line and ends it before it asks for an administrator, then starts `SilverPalaceLauncherGlobal.exe` from the newest version folder with the same arguments and `__COMPAT_LAYER=RunAsInvoker`. The arguments hold a sign-in and are never logged or saved. When the program is not caught in time, Windows asks for the administrator as before; choosing No is safe. When Epic does not start the game, a message says so. A second click while the first is waiting only asks Epic again.

**What it does not do.** Updating a game still goes through its launcher and needs a parent. Time is counted as before: Windows counts the session, not the game. The Android parent app has no Games screen yet; the web app does (16.5).

### 12.7 Parent app updates (James, 18 Nov 2026; CARD-064)

The parent app finds and downloads its own updates and installs one when a parent taps **Update**. It cannot install silently like the kid app, which is Device Owner. What Android does, from the spike and the CARD-064 emulator run (18 and 19 Nov 2026, API 37 Play Store image):

- **The first time, Android asks to allow "Install unknown apps" for ST Parent** ("For your security, your phone currently isn't allowed to install unknown apps from this source", **Settings**). Once that is on, it stays on.
- **After that, Android itself asks nothing**, not even "Update this app?" on the first update of an app the browser installed, because the app declares `REQUEST_INSTALL_PACKAGES` and `UPDATE_PACKAGES_WITHOUT_USER_ACTION` and asks with `setRequireUserAction(USER_ACTION_NOT_REQUIRED)`. Without the second permission every update asks "Update this app?". After the first update the app is its own installer of record.
- **Play Protect asked for every version it had not seen** ("App scan recommended": **Scan app** sends the APK to Google, **Install without scanning** is under **More details**). The install waits on that dialog. Whether a real parent phone does the same is not proven.
- After the install, Android opened the app again by itself on the new version.

So installing waits for a tap: whatever question comes, it comes right after the parent asked for it.

- **Publishing.** `deploy/publish-downloads.ps1 -Parent` writes `parent.json` as before (section 12.5). `-ParentId <id>` adds `parentIds`, to offer a version to one parent's phone first; the download page shows it to everyone either way.
- **Checking.** When the app comes to the front and a parent is signed in, it asks `POST /v1/me/app-update/check`: the first time after the app starts, then at most every 6 hours (every minute in a debug build). That also stores the version on the session, so the server knows which version each parent phone has. A failed check is ignored and tried at the next one.
- **Downloading.** On a network that is not metered the app downloads `GET /v1/me/app-update/apk` by itself; on mobile data it waits and the row says how big it is, and **Update** downloads first. A file is kept only when its size and SHA-256 match the offer, in the app's cache, and older files are deleted.
- **Installing.** **Update** installs with `PackageInstaller` as described above. If Android needs the parent (`STATUS_PENDING_USER_ACTION`), the app opens Android's screen at once. Any question answered no, or any failure, shows "didn't install" with **Update** to try again. While an SOS is on, nothing is offered: an install closes the app, and with it the alarm.
- **The screens.** A quiet row at the top of every tab, under the SOS banner and above Waiting for you: "ST Parent 0.1.3 is out · Update downloads 34 MB." / "Getting ST Parent 0.1.3…" / "ST Parent 0.1.3 is ready · Takes a few seconds. The app opens again by itself." / "Updating ST Parent…" / "ST Parent 0.1.3 didn't install · Tap Update to try again." Settings shows "Version 0.1.2" with "Up to date", "0.1.3 is ready" and the like under it, and **Check for updates** when there is nothing newer to act on.
- A phone on 0.1.2 or older has no updater: it needs one install of the first version that has it, from the download page.

### 12.8 Shared devices (Q40, James, 19 Nov 2026; CARD-065)

A device that belongs to no kid: the first one is Mum's Lenovo tablet, which the kids borrow. It gets no time unless a parent gives some, Play Store stays blocked and new apps wait for a parent, and a parent who wants to use it hands it to themselves with parent mode.

**Model: a kid row of kind `shared`.** A shared device is stored as a `kids` row with `kind = 'shared'` (6.1), named after the device ("Mum's tablet"). So everything already keyed by kid works for it unchanged: the schedule, grants, time requests, messages, the time engine, app rules, new-app approval, always-allowed apps, bedtime tonight, lock now, parent mode, events and pushes. Parents never see the word kid for it: the apps call it a shared device. Rules that differ:

- **One device at most.** `POST /v1/kids/{kidId}/enrolment-codes` for a shared one that already has a device that is not revoked answers **409** `shared_has_device`. Removing the device frees the slot. Its form may be phone, tablet or PC.
- **One pool: Screens.** The device's `pool` is always `screens`, whatever its form, and the parent apps call it **Time**, not Screens. `GET /v1/today` lists only its `screens` pool. The schedule keeps `phoneMin`, which nothing reads and the parent apps do not show.
- **Defaults at creation** (`POST /v1/kids` with `kind: 'shared'`): `new_app_approval` is on, and the first schedule gives 0 minutes every day, with each day's wake-up the latest and bedtime the earliest of the family's kids' current schedules for that weekday (07:00 and 20:00 when the family has no kids), warnings 15 and 5.
- **No contacts and no SOS.** `GET /v1/kids/{kidId}/contacts` answers `[]` and `PUT` answers **409** `shared_device`. The snapshot's `contacts` is empty. The kid app shows no call row, emergency button or SOS on a shared device, even a phone with a SIM.
- **Parent mode ends at screen off** (Android): on a shared device any parent-mode session, "Until I end it" too, ends when the screen goes off, exactly as **End now** does (the device sends `POST /v1/device/parent-mode/end` and locks again if it is out of time). So a parent can put it down without leaving it open for a kid. The parent apps' duration choices do not change.
- **Words.** The kid app names the device, never a kid: the main screen says "Mum's tablet" where it says "Hi Alex", and "Time left" where it says "Screens left"; locks say "Out of time" and "Bedtime". Pushes and the inbox use the name as they use a kid's. The web inbox says "time" in place of the pool's name ("Mum's tablet asked for 30m more time"); the parent app's pushes and inbox still say "Screens" (they cannot tell a shared device yet, accepted).
- `kind` is in `Kid` (`GET /v1/kids`, `GET /v1/kids/{kidId}`), `TodayKid` and the snapshot's `kid` (8.2). `POST /v1/kids` takes an optional `kind` (default `kid`); `PATCH` does not take it.
- **Windows:** a PC account can be a shared device with the same rules, except that parent mode does not end when the PC locks (not built).

**The screens.** Web Kids page and parent app Kids tab: a **Shared devices** section under the kids, one row each with a device-form icon on the avatar colour instead of an initial, and its device's name and last seen. The web page has **Add shared device** (name, for example "Mum's tablet", and a colour), then opens its page; the parent app does not add them, as with kids. A shared device's page has Today (one **Time** row, the bedtime row, chips), Schedule (per day **Time**, wake-up and bedtime; warnings), Device (its one device with Parent mode, rename, remove, games for a PC, and **Add device** only while it has none) and Apps (with an Android device; the approval switch reads "A new app on Mum's tablet stays blocked until a parent says yes"). No Contacts. Today lists shared devices after the kids, under a **Shared devices** heading.

### 12.9 Reports (Q41, James, 20 Nov 2026; CARD-066)

A parent can see, for each kid or shared device, **which apps were used and for how long**, by day, by week (Monday to Sunday) and by calendar month, with every device together or one device at a time. The page is **Reports**. It is for looking back, not for limits, and raises no alerts. Later phases add Windows programs, websites (a separate report with its own classification), the Android parent app and daily or weekly emails; this section is the apps report, which CARD-066 builds on the Android data the devices already send.

**How others do it.** Apple Screen Time, Google Family Link, Microsoft Family Safety and Qustodio all show a child's report across all devices first and let a parent narrow it to one device; Microsoft mixes PC and phone apps in one list and warns that app time need not add up to device time. Reports does the same.

**Decided with James (20 Nov 2026):**

- Per kid or shared device, then **All devices** (the default) or one device. A shared device has one device, so it has no device choice.
- **Day**, **Week** (Monday to Sunday) and **Month** (calendar month) in the family time zone, stepping back as far as the data goes. History is kept **forever**: nothing deletes `app_usage_daily` or `usage_segments`.
- **Screen time at the top, then the apps**, ranked from most to least used. Each app row shows its time and, in All devices, the split per device under it ("Pixel 1h 10m · XPPen 30m"). The same Android package on two devices is one row.
- **Removed apps and removed devices still show**, marked as removed, with when the app was installed and removed: a kid who installs an app and deletes it quickly is exactly what a parent wants to see.
- **Every package that came to the front is listed**, system and helper apps too. Apps under one minute in the period are folded into an **Other** row that opens.
- Parent mode is left out, as everywhere else.
- **No cache.** `app_usage_daily` is already one row per device, package and day (about 20,000 rows a device a year), and its `(kid_id, day)` index makes a month a quick query. A cache of past periods would go wrong when an offline device uploads a day late, which the upsert allows.
- The report is built by one server function, so the emails of a later phase show the same numbers.

**Where the numbers come from.**

- **Apps:** `app_usage_daily` (6.1) of the devices in the report, summed per package over the period's days. Only Android devices record apps so far (`appsRecorded: false` for a PC; Windows programs are a later phase).
- **Screen time:** `usage_segments` of the devices in the report, per pool: the length of the **union** of their segments (two devices used at once count once, as in 7.2), clipped to the period (from local midnight of its first day to local midnight after its last day, through the time zone) and to now. All devices of a kid gives the kid's **Screens** and **Phone**, the same time the rest of the app uses; one device gives that device's pool. A segment still open (`ended_at` null) ends at the device's `last_seen_at` (never before its start, never after now), so a device that went quiet does not keep growing in a report.
- **The app's name** is the `label` of its `device_apps` row on the report's devices (the one seen most recently), else on any of the kid's devices, else the package name (a package with no launcher icon is never listed, 12.4).
- **Installed and removed:** `installedAt` is the earliest `device_apps.installed_at` of the package on the report's devices; `removedAt` is the latest `removed_at` when it is removed from **every** one of them that listed it, and null while any still has it. Both are null when no device listed it.
- App time need not add up to screen time: the kid app itself counts only as screen time, and always-allowed apps count towards apps but not the pool (12.4). The home screen (launcher) is listed as an app, by its package name when it has no launcher icon of its own (seen on the emulator in CARD-066). The page says so in one line.

**Android: a week of days at each upload.** Until CARD-066 the kid app sent only yesterday and today, so a device offline for two days or more lost those days' app time for good. It now sends **the last 8 days** (today and the 7 before, the most `POST /v1/device/app-usage` takes) at every sync, still only when the body changed. It keeps parent mode's spans for those 8 days, not just today, so an older day still leaves parent mode out (the server keeps the larger value and could never take it back). Android keeps usage events for about a week; a day it no longer fully has just sends less, and the server keeps the larger value it already has.

**The API (9.2).** `GET /v1/reports/apps?kidId=&period=&date=&deviceId=` answers `AppReport`:

```json
{
  "kidId": "…", "period": "week", "from": "2026-11-16", "to": "2026-11-22", "today": "2026-11-20", "deviceId": null,
  "devices": [ { "deviceId": "…", "name": "Pixel", "form": "phone", "platform": "android", "removedAt": null, "appsRecorded": true } ],
  "screenTime": [ { "pool": "screens", "usedSec": 15300 }, { "pool": "phone", "usedSec": 9120 } ],
  "apps": [ { "package": "com.google.android.youtube", "label": "YouTube", "totalSec": 6000,
              "devices": [ { "deviceId": "…", "sec": 4200 }, { "deviceId": "…", "sec": 1800 } ],
              "installedAt": "2026-10-02T03:11:00.000Z", "removedAt": null } ]
}
```

- `period` is `day`, `week` or `month`; `date` (default the family's today) is any day in it, and `from` and `to` are its first and last day (a week from Monday, a month from the 1st). `to` may be after today. A `date` after the family's today, or not a real date → 422. `deviceId`, when given, must be one of the kid's devices, removed ones too (404 otherwise); the report is then that device only.
- `devices`: the kid's devices, oldest enrolment first: every one not removed, and each removed one with any segment or app time in the period. `removedAt` is the device's `revoked_at`. It always lists them all, also when `deviceId` is given, so the page can show its chips.
- `screenTime`: one entry per pool that a device in the report belongs to, Screens first (none when the report has no device).
- `apps`: packages with more than 0 seconds in the period, most used first, then by label, then by package; `devices` lists each device with time, in the order of `devices`.
- No such kid, or a kid of another family → 404. An archived kid still answers.

**The screens (16.5; the parent app's are below and in 16.4).** A **Reports** page in the sidebar after Kids. At the top: the kid or shared device (kids first, then shared devices; archived ones are not offered), **Day / Week / Month**, and the period with ‹ and › ("Thu 20 Nov", "17 – 23 Nov", "November 2026"; › stops at the period that holds today, and **Today**, **This week** or **This month** jumps back). Under it, chips for **All devices** and each device (a removed one says so), not shown for a shared device. Then a **Screen time** card (Screens and Phone, or Time for a shared device, or the one device's time) and the **Apps** list: rows with the name, a bar against the most used app, the time, and in All devices with more than one device the split line. A removed app says "Installed 3 Nov · removed 4 Nov". A PC in the report says "Apps on a PC aren't recorded yet". The choices are in the address (`/reports?kid=…&device=…&period=week&date=2026-11-20`), so a report can be bookmarked or sent to the other parent.

**Windows programs (CARD-067, James, 20 Nov 2026).** A PC reports the program in front, so Reports shows "Genshin Impact 2h 10m · Google Chrome 45m" for a PC as it does apps for Android. James's rules: a program counts **while it is in front and the account is unlocked and counting**, with **no idle cut-off** (a kid watching a video does not touch the mouse); **with nothing open** (the desktop, the taskbar, the Start menu) **nothing counts**. Parent mode is left out, as on Android.

- **Who looks.** The service runs in session 0 and cannot see a desktop, so the **tray** (in the kid's session) looks: on every change of the window in front (a `SetWinEventHook` for `EVENT_SYSTEM_FOREGROUND`) and every 5 s besides (some changes raise no event). It sends the pipe line `{"type":"front","program":"notepad.exe","text":"Notepad"}` when the program in front changes, `{"type":"front"}` (no program) when nothing counts, and the current one again after each `hello`. The service stamps the times with its own trusted clock; the tray sends none.
- **Naming a program** (tried on James's PC, 20 Nov 2026, from a normal non-elevated process). The window in front → its process (`GetWindowThreadProcessId`) → the exe path (`OpenProcess` with `PROCESS_QUERY_LIMITED_INFORMATION`, then `QueryFullProcessImageName`); this works for Store apps under `C:\Program Files\WindowsApps` too. A Store app's window belongs to `ApplicationFrameHost.exe`: the real program is the process of its child window with a different process id (Calculator → `CalculatorApp.exe`). The **id** is the exe's file name in lower case (`calculatorapp.exe`). The **label** is the exe's `FileDescription` with a trailing `.exe` taken off ("Calculator", "Claude", "Windows Explorer"; Notepad's is "Notepad.exe", so "Notepad"); when that is empty, its `ProductName`; else the file name without `.exe`. At most 80 characters. A path that cannot be read counts as nothing.
- **Not counted (nothing in front):** no window; `explorer.exe` windows of class `Progman`, `WorkerW`, `Shell_TrayWnd` or `Shell_SecondaryTrayWnd` (the desktop and taskbars; File Explorer's own windows, class `CabinetWClass`, do count); and the processes `LockApp.exe`, `StartMenuExperienceHost.exe`, `SearchHost.exe`, `ShellExperienceHost.exe`, `ShellHost.exe`, `ScreenTime.Tray.exe` and `ScreenTime.Service.exe`.
- **Counting** (service). Per account it keeps the program in front and adds time to it only while the account is unlocked, not in parent mode and its tray is connected; a tray that goes away means nothing is in front until it says so again. Time is split at local midnight in the family time zone and stored per account, local date and program in `state.db` (`program_days`, kept 31 days). A clock that steps backwards adds nothing.
- **Upload.** At every sync, after the usage segments, the service sends **the last 8 days** with `POST /v1/device/app-usage`, now also taken from a PC, each app with its `label`; only when the body changed since the last success. The server keeps the larger value per device, program and day, as for Android, and keeps each PC program's latest label in `device_programs` (`family_id`, `kid_id`, `device_id`, `package`, `label`, `first_seen_at`, `last_seen_at`). PC programs never reach the Apps page, rules, limits or new-app approval, which stay Android only.
- **In the report.** A program's name comes from `device_apps` (Android) or `device_programs` (PC) of the report's devices, else of any of the kid's devices, else the id. `installedAt` and `removedAt` are null for a PC program (Windows says nothing about installs). A PC has `appsRecorded: true` once it has sent any program (a PC on an older version still says "Apps on a PC aren't recorded yet").

**Later phases.** Websites (section 12.10), daily and weekly emails. The Android parent app has the three reports since CARD-075 (below, and section 16.4).

**In the Android parent app (Q44, James, 28 Nov 2026; CARD-075).** A fifth bottom tab, **Reports**, between Kids and Settings, with everything the web Reports page has: **Apps · Websites · Searches** (the kid, device, period and date carry over between them), the kid or shared device (a menu, kids first, then shared devices), **Day / Week / Month**, the period with ‹ and › (› stops at the period holding today; **Today**, **This week** or **This month** jumps back), the device chips (not for a shared device, none with one device), and the same cards, words and numbers: Screen time and Apps (Other under a minute, removed apps, the split line, "Apps on a PC aren't recorded yet"); Websites (worth a look, categories that filter the list, the first 25 sites and **Show all**, behind the scenes, On PCs with pages, the note for a device that sends none) and the **⋮** on every site opening a sheet that sets what the site is for the family or goes back to automatic (`PUT` / `DELETE /v1/sites/{site}/class`); Searches (the off and never notes, the three totals, **Find a word**, one card per day for a week or month). It opens on Day, today, the first kid, All devices; the choice is kept while the app runs, not across restarts. The report shown stays (dimmed) while the next one loads; a failed load says so with **Try again**, and pulling down loads it again. Durations use the parent app's own format ("1h 5m"). Same routes as the web, no server change.

### 12.10 Websites (Q42, James, 20 Nov 2026; CARD-068 onwards)

A parent can see **which websites a kid or shared device visited**, in any browser and **in private / incognito windows too**, as a **separate Websites report** next to Apps (12.9). For now it only gathers and classifies: **no alerts and no blocking** (later phases may add both, and a real-time "is this site appropriate?" check). Everything is done at system level, **with no browser extension** (kids turn extensions off).

**Decided with James (20 Nov 2026):**

- Android: **Device Owner network logging**, not a VPN of our own. Bark (bark.us) is on every kid's Android device for message monitoring and uses Android's one always-on VPN slot; a VPN of ours would switch Bark's off. James does not use Bark for web filtering.
- Windows: the **DNS Client's operational log** in the service, the **browser's window title** in the tray, and **browser policies** written by the service (CARD-069).
- Classification by the family's **local LLM** (vLLM on Unraid, OpenAI API), hourly, each site classified once (CARD-070). Categories: social, video, games, chat, search, education, shopping, news, adult, gambling, violence_weapons, drugs, self_harm, other; kinds: website, cdn, ads_tracking, app_service, unknown. Unknown sites are never fetched (CARD-070, 21 Nov 2026).
- Keep the **raw lookups 90 days** and the **daily totals per site forever**.

**What the spikes proved.**

- **Android** (Redmi 14C, Android 16 / HyperOS 3, ST Kid as Device Owner, Bark 7.27 with its VPN connected, 20 Nov 2026): `DevicePolicyManager.setNetworkLoggingEnabled(admin, true)` works; the `DeviceAdminReceiver` gets `onNetworkLogsAvailable` with a batch token, and `retrieveNetworkLogs` gives `DnsEvent`s with the **hostname, the app's package and the time** (`com.android.chrome www.khanacademy.org`). It works **while Bark's VPN is connected** and **in Chrome's incognito tabs** (`www.crazygames.com`). Batches came every few minutes, 135 to 570 lookups each; `adb shell dpm force-network-logs` delivers one at once. Android shows the kid a notice, "Device is managed: your organisation manages this device and may monitor network traffic", that cannot be hidden. Bark resolves every host Chrome opens a moment later (`com.pt.bark`), which is noise for the report. A reinstall of ST Kid drops USB debugging on a real device, even in parent mode.
- **Windows** (Windows Sandbox, Edge 157, 20 Nov 2026): event 3008 of `Microsoft-Windows-DNS-Client/Operational` (turned on with `wevtutil sl Microsoft-Windows-DNS-Client/Operational /e:true`) has the query name and, in its header, the process id. **With Edge's default settings its lookups never reach that log** (it resolves names itself). With the policies `DnsOverHttpsMode = off` and `BuiltInDnsClientEnabled = 0` (`HKLM\SOFTWARE\Policies\Microsoft\Edge`; Chrome has the same names), **every Edge lookup is logged as `msedge`, InPrivate included**. The window title gives the page and any search, and marks private windows: `minecraft cheats - Search and 1 more page - [InPrivate] - Microsoft Edge` (only the tab in front).
- **Classifier** (`Qwen3.8-27B`, JSON-schema output, thinking off): the 58 real hostnames of the Android spike in 13 s in one call; all 10 real sites found with the right category, 18 ads/tracking, 14 CDNs tied to their site, 15 app services, 1 unknown.
- **Windows, second look** (Windows Sandbox, Edge 157, 20 Nov 2026, with the two policies): each event 3008 also names the **Windows account** that asked (`<Security UserID='S-1-5-21-…'/>` in the header), so a lookup belongs to an account without looking up its process. Lookups by Windows itself come from `svchost` as `S-1-5-18` or `S-1-5-19`. A page repeats its lookups many times (`www.abc.net.au` 8 times in 2 s, as `QueryType` 1 and 28); failed ones have a `QueryStatus` other than 0 (87, 9003). Edge's window titles: `Wikipedia - Profile 1 - Microsoft Edge` (Windows gives "Microsoft Edge" with a zero-width space, U+200B, after "Microsoft"), `Example Domain and 1 more page - Profile 1 - Microsoft Edge` (the other tabs of the window counted), `how to draw - Search and 2 more pages - [InPrivate] - Microsoft Edge`.
- **A lookup is not a visit**: `www.facebook.com` and `connect.facebook.net` appeared because other pages embed Facebook. The report (CARD-070) has to weigh this; the raw data keeps everything.

**Data (6.1).**

- **site_lookups** (raw, kept 90 days by the sweep): `family_id`, `kid_id`, `device_id`, `at` (the device's time of the lookup), `host` (lower case, no trailing dot), `package` (the app or program that asked: an Android package, or a PC program's exe id), `received_at`. Primary key (`device_id`, `at`, `host`, `package`), so a repeat upload adds nothing. Indexes on (`kid_id`, `at`) and (`at`).
- **site_daily** (kept forever): `family_id`, `kid_id`, `device_id`, `day` (the family's local date of `at`), `site` (the registrable domain of `host`, from the public suffix list: `www.khanacademy.org` → `khanacademy.org`, `www.abc.net.au` → `abc.net.au`; the host itself when it has none), `package`, `lookups`, `first_at`, `last_at`. Primary key (`device_id`, `day`, `site`, `package`); index on (`kid_id`, `day`). Updated in the same transaction as each new raw row.

**Upload (9.3).** `POST /v1/device/site-lookups` `{ lookups: [{ at, host, package }] }`, 1 to 1,000 per call → `{ received }` (rows that were new). From any device kind (Windows uses it from CARD-069). A body that breaks the schema → 422 and nothing stored. A lookup with `at` more than 30 days ago or more than 1 day ahead is skipped (not counted in `received`).

**Android collection (CARD-068).** The kid service turns network logging on whenever it starts as Device Owner. The admin receiver keeps each batch's `DnsEvent`s in `kid.db` (`site_lookups`): the host lower-cased without a trailing dot, the package, the time; it drops lookups by the kid app itself, bare IP addresses, empty hosts, and those inside parent mode's spans (the 8 days kept for app usage, 12.9). At each sync, after app usage, it uploads the oldest 1,000 at a time and deletes what the server took. At most 50,000 wait on the device; beyond that the oldest go. It also gives Chrome the managed configuration `DnsOverHttpsMode = "off"` (`setApplicationRestrictions` for `com.android.chrome`), so Chrome's Secure DNS can never hide lookups; incognito stays allowed.

**Windows collection (CARD-069, James, 20 Nov 2026).** Only Edge, Chrome, Brave and Firefox are covered (the kids use no other browser); a browser that ignores policies (Opera, Opera GX) is a known gap for a later card.

- **Browser policies** (the service, as LocalSystem, writes them at every start and logs `sites: browser policies set`; `unharden`, run by the uninstaller, removes these values again). Edge (`HKLM\SOFTWARE\Policies\Microsoft\Edge`), Chrome (`…\Policies\Google\Chrome`) and Brave (`…\Policies\BraveSoftware\Brave`): `DnsOverHttpsMode` = `off` (string), `BuiltInDnsClientEnabled` = 0 (DWORD), and the subkey `ExtensionInstallBlocklist` with value `1` = `*` (string: no extensions, installed ones are turned off). Brave also `TorDisabled` = 1 (its Tor windows resolve names over Tor). Firefox (`…\Policies\Mozilla\Firefox`): subkey `DNSOverHTTPS` with `Enabled` = 0 and `Locked` = 1 (DWORDs), and `ExtensionSettings` = `{"*":{"installation_mode":"blocked"}}` (string). Private windows stay allowed: they are seen. Each browser then says "managed by your organisation".
- **The DNS log.** At every start the service turns on `Microsoft-Windows-DNS-Client/Operational` and subscribes to its new events 3008 (live, from now: lookups while the service is not running are not recorded). It keeps a lookup only when `QueryStatus` is 0; the `UserID` is an enrolled kid account; that account is not in parent mode; and the host, lower-cased without a trailing dot, has a dot, is not an IP address, matches the server's host rule, and does not end in `.local`, `.lan`, `.home.arpa` or `.arpa`. The program is the exe file name in lower case of the event's process id (`msedge.exe`), or `unknown` when the process is gone; lookups by `screentime.tray.exe` and `screentime.service.exe` are dropped. **The same host by the same program for the same account within 10 s of the last one kept is dropped** (a page repeats its lookups). Kept lookups wait in `state.db` (`site_lookups`, at most 50,000 per account, the oldest go), are sent at each sync after the programs, the oldest 1,000 at a time (at most 10 calls), and deleted once the server answers 200.
- **Browser titles.** The tray reads the **title of the window in front** when its program is `msedge.exe`, `chrome.exe`, `brave.exe` or `firefox.exe` (only these: other programs' titles are never read), at each change of the window in front and every 5 s, and adds it to the `front` pipe line: `{"type":"front","program":"msedge.exe","text":"Microsoft Edge","title":"how to draw - Search - [InPrivate] - Microsoft Edge"}`. A new title alone sends the line again. The title is cleaned (zero-width characters and control characters removed, spaces trimmed, at most 300 characters; empty is none). The service counts each title's time with the same rules as programs (unlocked, not in parent mode, tray connected): a **title span** (start, seconds, program, title) closes when the title or program changes or counting stops, and is kept when it lasted 1 s or more. Spans wait in `state.db` (`title_spans`, at most 20,000 per account), are sent at each sync after the lookups with `POST /v1/device/site-titles`, the oldest 500 at a time (at most 10 calls), and deleted once the server answers 200. The title is kept as Windows shows it; reading the page, the search and the private marker out of it is the report's job (CARD-070), so a rule can change without a PC update.
- **site_titles** (server, kept 90 days by the sweep): `family_id`, `kid_id`, `device_id`, `at` (the start), `sec` (1 to 86,400), `package` (the exe id), `title` (1 to 300 characters), `received_at`. Primary key (`device_id`, `at`, `package`); indexes on (`kid_id`, `at`) and (`at`).

**Classifier and report (CARD-070, James, 21 Nov 2026).** The Websites page (16.5) sits next to Apps under Reports, with the same kid, Day / Week / Month, period and device choices (`/reports/websites?kid=…&device=…&period=week&date=2026-11-20`). Front end by Claude (PR 213, behind the seam `web/src/lib/sites.ts`).

**Decided with James (21 Nov 2026):**

- **Bark's lookups are kept but left out.** Bark (`com.pt.bark`) looks up every host Chrome opens a moment later: 58% of the Redmi's first upload. The raw data keeps them; the report and the classifier skip the server's **echo packages** (`com.pt.bark` only, for now), so a site only Bark looked up is never shown or classified. The list lives on the server, so it can grow without a kid app release.
- **A lookup is not a visit.** The main list is the sites sorted as `website` or `unknown`, and those not sorted yet, ranked by **active minutes**: the minutes in which the site was looked up, per app and device, added up (a page that repeats its lookups in one minute counts once). Each row names the apps that looked it up ("Chrome, Roblox"). CDNs, ads and tracking and app services fold into **Behind the scenes**. The page says "Seen on the device, not necessarily opened".
- **PC titles** are read on the server into **searches** (Google, Bing, DuckDuckGo, with their time), **time in private windows** and **pages** (page titles by time in front). They are not tied to sites: nothing in a title names the site reliably. The searches moved to their own page in CARD-074 (12.12).
- **Unknown sites are never fetched.** The LLM sees only the domain, a few of its hostnames and the apps that looked it up. For a site it calls `unknown`, or is less than 0.6 sure of, the server asks **Cloudflare's family resolver (1.1.1.3)**, which answers `0.0.0.0` for adult and malware sites: only the site's name leaves the house. A blocked site becomes a `website` in `adult`, marked as blocked by a family filter. A parent can set any site's kind and category for the family.
- **Hourly.** Each site is classified once and kept; the vLLM being stopped, or the other model being loaded, only means the next hour tries again. Nothing ever starts a vLLM container.

**Active minutes (changes CARD-068's store).** `site_lookups` gains `site` (the same registrable domain as `site_daily`; null on rows stored before CARD-070 until the backfill), and `site_daily` gains `minutes` (default 0). After each upload's new rows, the route sets `minutes` of every `site_daily` row they touched to the number of distinct minutes (`date_trunc('minute', at)`) among that device's raw rows of the same site and package within that local day (from local midnight to the next, through the family's zone). Counting from the raw rows, not adding 1 per row, keeps it right when a minute's lookups arrive in two uploads. Raw rows are kept 90 days and a lookup is accepted up to 30 days late, so the count never misses one. `server/scripts/backfill-sites.ts` fills `site` and recomputes `minutes` once, after the deploy; running it again changes nothing.

**Classifying (server).**

- **Config.** `CLASSIFIER_URL` (the OpenAI API base, `http://192.0.2.10:8686/v1` in production), `CLASSIFIER_MODEL` (default `Qwen3.8-27B`), `CLASSIFIER_FAMILY_DNS` (default `1.1.1.3`; empty turns the check off). With no `CLASSIFIER_URL` the classifier is off (tests, development) and logs `classifier: off` once.
- **When.** A timer in the API process, like the sweep: the first run a minute after start, then every hour; a run still going is not doubled.
- **What.** Every site in `site_daily` (all families) from a package that is not an echo package, with no `site_classes` row or one still unsorted (`kind` null) with fewer than 3 attempts. Most lookups first (over all families), then by site; at most **200 a run**, in requests of **50**. For each site the request gives up to 5 hostnames (most looked-up first in `site_lookups`, echo packages left out) and up to 5 packages (most lookups first). Kid names, devices, times and titles are never sent.
- **The request.** `POST {CLASSIFIER_URL}/chat/completions`, `temperature` 0, `max_tokens` 8192, `chat_template_kwargs: { enable_thinking: false }`, `response_format` a strict JSON schema (`{ sites: [{ site, kind, category, owner, label, confidence }] }`, kinds and categories as enums), a fixed system prompt (in CARD-070) and the sites as a JSON array. 120 s time-out.
- **The answer.** Each result whose `site` was asked is stored in `site_classes`; `owner` only for `cdn` and `app_service` (else null), `label` at most 80 characters, `confidence` 0 to 1. An asked site missing from the answer gets one more attempt; at the third it is stored as `unknown` / `other` with confidence 0. No connection, an HTTP error or a time-out ends the run and changes nothing (`classifier: unavailable (…)`). An answer that is not valid JSON for the schema ends the run and counts an attempt for each site of that request.
- **Family filter.** For each newly stored result that is `unknown` or below 0.6: resolve the site's A record at `CLASSIFIER_FAMILY_DNS` (5 s), and when that gives no address, its most looked-up hostname. An answer of `0.0.0.0` → `family_dns_blocked` true, `kind` `website`, `category` `adult`. Anything else (another address, no such name, an error) changes nothing. Tried (21 Nov 2026): `nudity.testcategory.com` and `malware.testcategory.com` answer `0.0.0.0`, `khanacademy.org` a real address.
- **Tried** (21 Nov 2026, the prompt in CARD-070, `Qwen3.8-27B`, 27 real sites in one call): 5.5 s; every kind and category sensible (`kastatic.org` CDN for `khanacademy.org`, `googlevideo.com` CDN for `youtube.com`, `sportsbet.com.au` gambling, `zlkj7q.xyz` unknown at 0.1, `bark.us` app service).

**Data (6.1).**

- **site_classes** (one row per site, for every family: a domain's kind says nothing about a family; no RLS): `site` (primary key), `kind`, `category` (both null until sorted), `owner`, `label`, `confidence`, `family_dns_blocked` (default false), `model`, `attempts` (default 0), `classified_at`.
- **site_overrides** (a parent's own kind and category, per family, RLS): `family_id`, `site`, `kind` (`website`, `cdn`, `ads_tracking` or `app_service`), `category`, `parent_id`, `set_at`. Primary key (`family_id`, `site`).

**The API (9.2).** `GET /v1/reports/sites?kidId=&period=&date=&deviceId=` answers `SiteReport`, with the same `period`, `date`, `deviceId`, 404 and 422 rules as `AppReport` (12.9):

```json
{
  "kidId": "…", "period": "week", "from": "2026-11-09", "to": "2026-11-15", "today": "2026-11-12", "deviceId": null,
  "devices": [ { "deviceId": "…", "name": "Redmi", "form": "phone", "platform": "android", "removedAt": null, "sitesRecorded": true } ],
  "categories": [ { "category": "education", "minutes": 4, "sites": 1 }, { "category": null, "minutes": 2, "sites": 1 } ],
  "sites": [ { "site": "khanacademy.org", "label": "Khan Academy", "kind": "website", "category": "education", "source": "classifier", "owner": null,
               "minutes": 4, "lookups": 5, "days": 2, "firstAt": "2026-11-10T01:00:05.000Z", "lastAt": "2026-11-11T02:00:00.000Z",
               "apps": [ { "package": "com.android.chrome", "label": "Chrome", "browser": true, "minutes": 3 } ],
               "devices": [ { "deviceId": "…", "minutes": 3 } ] } ],
  "behindTheScenes": [],
  "browserSec": 472, "privateSec": 77,
  "searches": [ { "engine": "bing", "query": "how to draw", "sec": 67, "private": true, "firstAt": "2026-11-11T02:00:00.000Z", "deviceId": "…" } ],
  "pages": [ { "page": "Wikipedia", "package": "msedge.exe", "sec": 300, "private": false } ],
  "titlesKeptFrom": "2026-08-15"
}
```

- `devices`: the kid's devices, oldest enrolment first: every one not removed, and each removed one with a `site_daily` row (days `from` to `to`) or a `site_titles` row (in the period); always all of these, also when `deviceId` is given. `sitesRecorded`: the device has any `site_daily` row, ever.
- **Sites** come from the `site_daily` rows of the report's devices with `day` from `from` to `to`, **echo packages left out**, grouped by site: `minutes` and `lookups` added up, `days` the distinct days, `firstAt` / `lastAt` the earliest `first_at` and latest `last_at`; `apps` per package (`minutes` added up, most first, then by label), `browser` true for the known browsers (`com.android.chrome`, `org.mozilla.firefox`, `com.brave.browser`, `com.microsoft.emmx`, `com.sec.android.app.sbrowser`, `com.mi.globalbrowser`, `com.opera.browser`, `com.duckduckgo.mobile.android`, `msedge.exe`, `chrome.exe`, `brave.exe`, `firefox.exe`), `label` as an app's name in the Apps report (12.9), else the package; `devices` each device with a row, in the order of `devices`. The kind and category are the family's `site_overrides` row (`source` `parent`), else the `site_classes` row when sorted (`source` `family_dns` when `family_dns_blocked`, else `classifier`), else null (not sorted yet). `label` and `owner` come from `site_classes`.
- `sites`: kind `website`, `unknown` or null; `behindTheScenes`: `cdn`, `ads_tracking`, `app_service`. Both most active first, then most lookups, then by site. `categories` add up `sites` (not `behindTheScenes`) per category, null as its own entry, most minutes first, then by category with null last.
- **Titles** come from the `site_titles` rows of the report's devices with `at` in the period (local midnight of `from` to local midnight after `to`), each read by the title rules below. `browserSec` adds up every row's `sec`; `privateSec` the private ones'. `searches`: rows with a search, grouped by engine and the query in lower case, trimmed: `sec` added up, `private` when any row was, `firstAt`, `deviceId` and the query's spelling from the earliest row; newest `firstAt` first, at most 200. `pages`: rows with a page and no search, grouped by package and page: `sec` added up, `private` when any was; most `sec` first, then by page, at most 50. `titlesKeptFrom`: the family's today minus 89 days.
- `PUT /v1/sites/{site}/class` `{ kind, category }` (kind not `unknown`) → 200 `{ site, kind, category }`, replacing the family's override; `DELETE /v1/sites/{site}/class` → 204, also when there is none. `site` must match the host rule (12.10 "Upload"), else 422. Parents only.

**Title rules** (`parseTitle(package, title)` → `{ page, private, search }`, on the server, so they can change without a PC update). Only Edge's titles are proven (the spikes); the others follow each browser's usual window title and may need a tweak once real titles arrive.

1. Take off the browser's ending, by package: `msedge.exe` ` - Microsoft Edge`; `chrome.exe` ` - Google Chrome (Incognito)` (private) or ` - Google Chrome`; `brave.exe` ` - Brave (Private)` (private) or ` - Brave`; `firefox.exe` ` — Mozilla Firefox Private Browsing` or ` — Firefox Private Browsing` (private) or ` — Mozilla Firefox` (each with an em dash or a plain ` - `). A title that is only the browser's name has no page. Any other package: the whole title is the page.
2. Edge only: an ending ` - [InPrivate]` → private, taken off; else an ending ` - Profile <number>`, ` - Personal` or ` - Work` (the profile) is taken off.
3. An ending ` and <n> more page` or ` and <n> more pages` (Edge's other tabs) is taken off.
4. What is left, trimmed, is the page; none when it is empty or is `New tab`, `New InPrivate tab`, `New private tab`, `New Incognito tab`, `Start` or `about:blank` (any case).
5. A search: page `<q> - Google Search` → `google`; `<q> - Search` or `<q> - Bing` → `bing` (Edge shows Bing's results as "… - Search"); `<q> at DuckDuckGo` → `duckduckgo`; the query trimmed, 1 to 200 characters.

**The screens.** An **Apps · Websites** switch at the top of Reports keeps the kid, device, period and date. The Websites page shows: a notice naming any device in the report that has sent no websites yet (a PC on an older version); a **worth a look** card listing the sites in adult, gambling, violence and weapons, drugs and self-harm (it only shows them: no alerts); **Categories** with active time and the number of sites (pick one to filter the list); **Websites** (25, then "Show all"): a letter badge, the name and the site, a bar, active time, the category (or "Unknown", "Not sorted yet"), the apps, the first and last time on a day or the number of days otherwise, the split per device in All devices, "Set by a parent" or "Blocked by a family filter: adult or unsafe", and ⋮ to set its kind and category ("Go back to automatic" once set); **Behind the scenes**, closed, with each site's kind and the site it serves; and, when the report has a PC, **On PCs**: time in a browser, in private windows (amber when any), and the pages, with a note that they are kept 90 days. (Until CARD-074 this card also listed the PC searches; they moved to the Searches page, 12.12.)

**Later (not CARD-070):** blocking and alerts (the "worth a look" card raises nothing), the report in emails, browsers that ignore policies, Bark's lookups dropped on the phone.

### 12.11 Version and updates on every app (James, 21 Nov 2026; CARD-071)

James asked for every app to show which version it is running, with a way for a parent to check for an update and apply it straight away: the Windows tray and the Android kid app while in parent mode, and the parent app always. **The automatic updates (sections 12.1, 12.2, 12.7) do not change at all**: when they check, download and install, and every rule they follow, stay exactly as they are. This only adds a way to see the version running and a manual trigger: **Check for updates** and **Update now**, which force a check or an install straight away when a parent taps them. Without a tap, nothing behaves differently from before.

**One pattern, the same in all three apps** (the way Chrome's About page, Windows Update and the Play Store work: open it and it checks; when there is something, one clear button applies it):

1. **A quiet version link at the bottom**: "Version 0.1.8", small and muted, a link (Windows `HyperlinkButton`; Android a `TextButton` with a 48 dp touch target). Where it is:
   - **Windows tray**: the flyout's footer, right-aligned on the line with "Synced just now", **only while parent mode is on** for that account.
   - **Android kid app**: the main screen, under the parent mode banner (its **End now** and **Remove Screen Time**), **only while parent mode is on**.
   - **Parent app**: the bottom of Settings, always (it replaces the CARD-064 footer, which had "Version" and **Check for updates** without a way to install from there).
   A kid never sees the version or the update controls: outside parent mode the link is not there, and on Windows the service refuses the pipe lines too.
2. **The link opens "Updates"**: on Android a bottom sheet (`ModalBottomSheet`, as **Remove Screen Time** uses), on Windows a panel inside the flyout with a Back arrow (as **Ask for more time** uses). It shows the app's name, "Version 0.1.8", one status line, and one main button. **Opening it checks at once**, unless something is already under way (getting, ready, updating) or a check finished in the last 60 seconds.
3. **When there is a newer version, it asks**: "0.1.9 is ready. Update now?" with the main button **Update now**, a line under it saying what will happen, and **Later** (which only closes Updates; the automatic update still happens by itself later). The tap on **Update now** is the "yes": there is no second dialog.

**States and words** (exactly these, in every app; `test-vectors/update-words.json` holds the table and the Kotlin and C# tests both read it, so the words cannot drift apart):

| State | Status line | Main button |
|---|---|---|
| unknown | (none) | **Check for updates** |
| checking | Checking for updates… | (none, a spinner) |
| up-to-date | You're up to date | **Check for updates** |
| check-failed | Couldn't check. Check the internet and try again. | **Check for updates** |
| available | 0.1.9 is out (34 MB). Update now? | **Update now** (downloads, then installs) |
| downloading | Getting 0.1.9… | (none, a spinner) |
| ready | 0.1.9 is ready. Update now? | **Update now** |
| installing | Updating… | (none, a spinner) |
| failed | 0.1.9 didn't install. | **Try again** (the same as **Update now**) |

**What will happen** (the line under **Update now**, per app):
- Windows tray: "Screen Time closes for about a minute, then opens again. Parent mode stays on."
- Android kid app: "Screen Time restarts in a few seconds. Parent mode stays on."
- Parent app: "Takes a few seconds. The app opens again by itself." (as in section 12.7)

**Rules behind it:**

- **Check for updates** asks the server at once (`POST /v1/device/app-update/check`, or `/v1/me/app-update/check` for the parent app), whatever the 6-hour timer says, and leaves that timer alone (the next automatic check comes when it would have anyway). A check that fails gives `check-failed`, never `up-to-date`. An automatic check that fails still says nothing.
- **Update now** downloads first when the file is not here yet (on Android also on mobile data: a parent asked, and the size is shown), checks its size and SHA-256 as always, then installs at once: on Windows even with a kid account in use (all trays close for about a minute: the parent asked), on the kid phone even with the screen on. Never while an SOS is on (Android: the button is not offered).
- **Android kid app**: before an install that a parent asked for, the app notes the time (SharedPreferences `update_asked_at`). When the new version starts (`MY_PACKAGE_REPLACED`) within 10 minutes of that, it opens its main screen again (a Device Owner app may start an activity from the background) and clears the note. Parent mode is kept as before (SharedPreferences and the snapshot).
- **Windows**: the tray sends `{"type":"update-check","id":"…"}` and `{"type":"update-now","id":"…"}`. The service answers each with `reply` (`result` `Sent`, or `Refused` when that session is not in parent mode, which also logs `update: refused, not in parent mode`), and sends `{"type":"update","update":{"version":"0.1.130","state":"ready","offered":"0.1.131","sizeBytes":41234567}}` to every tray on `hello` and whenever it changes. A parent's **Update now** installs at the next tick through the CARD-061 path (closes the trays with `quit`, the one-time SYSTEM task, msiexec), and tries even a version that has failed 3 times (one more attempt per tap). After the update the new service starts the trays again and parent mode is still on with the same end time.
- **Parent app**: as section 12.7, plus `check-failed` after a parent-asked check fails, and Updates' **Update now** is the same as the top row's **Update**.
- **Remote Update now (James, 21 Nov 2026; CARD-072)**, the way a work phone's MDM pushes an update. On a kid's page in the parent app, each kid device shows its version and, when the server has a newer one for it, **Update now**. It asks the device to do exactly what a tap on its own **Update now** does (CARD-071): download if needed and install at once, even with a kid using it (phone: the app restarts for a few seconds; PC: the trays close for about a minute). Never during an SOS. The automatic updates still do not change.
  - `POST /v1/devices/{id}/app-update` (parent) → 202 `{ versionName, requestedAt }`: stores `devices.update_requested_at` and `devices.update_requested_code` (the version offered to that device now). 409 `no_update` when nothing newer is offered to it; 404 for a revoked device or another family's.
  - The request lives in the **snapshot** (`appUpdate: { versionCode, requestedAt } | null`), so a device that is off or offline gets it when it next syncs; a `{ "type": "app_update" }` message (WebSocket, and FCM on Android) only makes it sync now. A device acts on a request once (it keeps the `requestedAt` it last acted on), and only when `versionCode` is above its own. The snapshot carries `null` once the device has reported that version or higher (`devices.app_version_code`, stored by every `POST /v1/device/app-update/check`).
  - `Device` gains `appUpdate: { versionName, state: "available" | "requested", requestedAt } | null`: `available` when the server offers the device something newer and nothing is requested, `requested` while a request is open. The row says "Version 0.1.8 · Up to date", "0.1.9 is out" with **Update now**, or "Updating to 0.1.9 · asked 5 min ago" (with **Update now** again after 30 minutes, to ask once more).
  - A remote install does not reopen the kid app (the kid may be in another app). A device that was blocked is blocked again as soon as the new version starts, as after any update.
  - The parent app itself cannot be updated remotely: it is not Device Owner, so its install needs a parent's tap on that phone (section 12.7).
- **Who builds what**: Claude builds the shared words and state (`android/core-ui/.../update/`, `windows/src/ScreenTime.Core/Update/UpdateView.cs`, the test vectors), the Updates sheet and panel and the version links, behind seams with fake data. CARD-071 wires them to the real updaters.

### 12.12 Searches (Q43, James, 25 Nov 2026; CARD-074)

A parent can see **every complete search** a kid or shared device sent ("how to bake a cake", "how do I bypass Screen Time"), in private / incognito windows too, as a **Searches report** next to Apps (12.9) and Websites (12.10), with the same kid, Day / Week / Month, period and device choices (`/reports/searches?kid=…&device=…&period=day&date=2026-11-25`). Like Websites, it only gathers and shows: **no alerts and no blocking**. Front end by Claude (behind the seam `web/src/lib/searches.ts`).

**Decided with James (25 Nov 2026):**

- Searches are their **own tab**, and they leave the Websites page (whose **On PCs** card keeps browser time, private-window time and pages).
- **Every report opens on Day**, not Week (Apps, Websites and Searches).
- **Searches are kept forever** (they are small); the PC titles they are read from are still kept 90 days.
- Only a **sent** search counts (Enter, the search button, a suggestion tapped), never words typed and deleted, and never single keystrokes.
- Android reads searches with an **accessibility service in ST Kid**, the way Bark, Qustodio and Kaspersky Safe Kids do; there is no other way on Android (DNS lookups and network logging never carry the words, and Chrome has no history API).

**What others do (research, 25 Nov 2026).** Qustodio logs searches on Google, Bing, YouTube and others in Chrome and Firefox on Android, and the YouTube app's searches. Norton Family has a "Search terms" list per period (Google, Bing, YouTube, Yahoo) on Windows and Android. Kaspersky Safe Kids lists search queries and YouTube app searches, and highlights risky ones. Bark needs Accessibility on Android and shows only flagged snippets, not a full list. Microsoft Family Safety shows Bing searches made in Edge only. Google Family Link's own help pages disagree on whether a parent can see past searches. So: the products that show real search words on Android read them on the device, through Accessibility.

**What the spike proved** (Redmi 14C, Android 16 / HyperOS 3, ST Kid 0.1.11 as Device Owner, Bark 7.27 with its own accessibility service on, 25 Nov 2026; a separate throwaway app, uninstalled afterwards):

- **Two accessibility services run side by side**: ours and Bark's, both in `enabled_accessibility_services`, neither disturbed.
- **The app can turn its own service on, and back on.** After `adb shell pm grant <package> android.permission.WRITE_SECURE_SETTINGS`, the app wrote itself into `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` (keeping Bark's entry, `:`-separated) and set `ACCESSIBILITY_ENABLED` to 1: the service connected 70 ms later, with no "restricted settings" prompt. Taken out of the setting, Android stopped it; written back, it connected again 3 s later. The grant is a development permission: it survives app updates and is lost on uninstall. A release device has USB debugging off after pairing (step 4 of the provisioning guide), so the grant is given while USB debugging is on.
- **Chrome** (`com.android.chrome`): the address bar is the node `com.android.chrome:id/url_bar`. While typing it shows every keystroke and Chrome's suggestions ("how to bake a cage", "Minecraft characters"); **once the search is sent it reads `google.com/search?q=how+to+bake+a+cake&oq=…`**, so the words come from `q`. The same for a search typed in google.com's own box and for a new search typed on a results page. **Incognito searches come through the same way** (`q=how+to+get+extra+time+on+phone`), but nothing on Chrome's results page marks a tab as incognito (only the new incognito tab page has `ntp_content` with the description "New Incognito tab"), so Android searches carry no private flag. Chrome shows the same results address again when the tab is revisited.
- **The Google app and its home-screen widget** (`com.google.android.googlequicksearchbox`): the box is `com.google.android.googlequicksearchbox:id/googleapp_search_box`; its text is the typed words (or its hint "Ask Google"); the results open as a WebView with no address, about 2 s after the search is sent. So a sent search is the box's text when the results open.
- **The YouTube app** was not tried (turned off on the Redmi); CARD-074 tries it on the emulator.
- To install a test app over USB, HyperOS needs **Install via USB** in Developer options (`INSTALL_FAILED_USER_RESTRICTED` without it).

**Android collection (CARD-074).**

- **The service.** `au.screentime.kid.searches.SearchService`, an `AccessibilityService` that only listens to `com.android.chrome`, `com.google.android.googlequicksearchbox` and `com.google.android.youtube` (`packageNames` in its XML), with window state and content changes, view ids reported, window content retrieved. It reads only the address bar and the two apps' search fields, keeps only sent searches, and stores nothing else. Its label is "Screen Time" and its description says what it does.
- **The rules** (pure functions, unit-tested):
  - **Chrome**: the `url_bar` text read as an address (`https://` added when it has no scheme). A search is: host `google.<suffix>` or `www.google.<suffix>` with path `/search` → `google`, words from `q`; `bing.com` or `www.bing.com` with path `/search` → `bing`, `q`; `duckduckgo.com` or `www.duckduckgo.com` with path `/` or `/html` → `duckduckgo`, `q`; `youtube.com`, `www.youtube.com` or `m.youtube.com` with path `/results` → `youtube`, `search_query`. Anything else (typed text, other sites, an empty query) is no search.
  - **Google app**: the last text of `googleapp_search_box` that was not its hint (`isShowingHintText` false), emitted once when a WebView appears in the app's window after it; a cleared or hint-only box emits nothing.
  - **YouTube app**: the same idea as the Google app, with the ids and the "results opened" signal CARD-074 finds on the emulator. If no clear signal of a sent search exists, YouTube app searches are left out (YouTube searches in Chrome still count).
  - **The words**: `+` and `%xx` decoded, spaces trimmed and runs of spaces made one, at most 200 characters.
- **Repeats.** A sighting of the same engine, the same words (any case) and the same package **within 10 minutes of that search's last sighting** is the same search: its `lastAt` moves and its `count` goes up. Otherwise it is a new search.
- **Left out**: searches inside parent mode's spans (as for site lookups, 12.10).
- **Kept** in `kid.db` (`searches`: `atMs` first seen, `lastAtMs`, `count`, `engine`, `query`, `package`, `version`, `sentVersion`), uploaded at each sync after the site lookups, the oldest 500 changed rows at a time (at most 10 calls), and a row is deleted once its latest version is sent and its `lastAt` is more than 10 minutes old. At most 5,000 wait on the device; beyond that the oldest go.
- **Staying on.** At every start of the kid service, on every change of `enabled_accessibility_services` (a content observer) and at each sync: when the service is not in the setting and the app holds `WRITE_SECURE_SETTINGS`, the app adds itself (keeping every other entry) and logs `searches: turned on`. Without the grant it cannot; the parent turns it on by hand in Settings → Accessibility (in parent mode), and "Allow restricted settings" in ST Kid's App info if Android asks.
- **Capture.** `on` when the service is in the setting, else `off`; sent with every upload, also when there are no searches.

**Windows.** Nothing changes on the PC: the searches come from the window titles the PC already sends (12.10 "Browser titles"), read by the title rules on the server. A YouTube search on a PC cannot be told from a video's page (both are "… - YouTube"), so PCs give Google, Bing and DuckDuckGo searches only.

**Data (6.1).**

- **searches** (kept forever, RLS): `family_id`, `kid_id`, `device_id`, `at` (first seen), `last_at`, `count` (1 to 1,000), `engine` (`google`, `bing`, `duckduckgo`, `youtube`), `query` (1 to 200 characters), `package`, `private` (true or false from a PC title, null from Android), `source` (`android` or `title`), `received_at`. Primary key (`device_id`, `at`, `package`); index on (`kid_id`, `at`).
- **devices** gains `search_capture` (`on`, `off`, or null: never said) and `search_capture_at`.

**Upload (9.3).** `POST /v1/device/searches` `{ capture: "on" | "off", searches: [{ at, lastAt, count, engine, query, package }] }`, 0 to 500 searches per call → `{ received }` (rows new or changed). Stores the device's `search_capture` and `search_capture_at` (the server's time). A search with `at` more than 30 days ago or more than 1 day ahead is skipped. A repeat of a row (`device_id`, `at`, `package`) keeps the later `last_at` and the higher `count`, so sending the same row again, or an older version of it, changes nothing. A body that breaks the schema → 422 and nothing stored.

**From PC titles.** When `POST /v1/device/site-titles` stores new rows, each new row whose title has a search (the title rules, 12.10) becomes a sighting, in order of `at`: it joins the device's search with the same engine and the same query in lower case whose `last_at` is at most 10 minutes before the row's `at` (`last_at` becomes the later of it and the row's `at` + `sec`, `count` goes up by 1, `private` becomes true if the row's is), or else starts a new search (`at`, `last_at` = `at` + `sec`, `count` 1, the row's `private`, its package, `source` `title`). Rows that were already stored add nothing. The upload also sets the device's `search_capture` to `on`. At start-up, when no `title` search exists yet, the server reads every kept `site_titles` row into searches the same way, once.

**The API (9.2).** `GET /v1/reports/searches?kidId=&period=&date=&deviceId=` answers `SearchReport`, with the same `period`, `date`, `deviceId`, 404 and 422 rules as `AppReport` (12.9):

```json
{
  "kidId": "…", "period": "day", "from": "2026-11-12", "to": "2026-11-12", "today": "2026-11-12", "deviceId": null,
  "devices": [ { "deviceId": "…", "name": "Redmi", "form": "phone", "platform": "android", "removedAt": null, "capture": "on" } ],
  "searches": [ { "query": "how to bake a cake", "engine": "google", "package": "com.android.chrome", "appLabel": "Chrome",
                  "deviceId": "…", "at": "2026-11-12T05:05:00.000Z", "lastAt": "2026-11-12T05:05:00.000Z", "count": 1, "private": null } ]
}
```

- `devices`: the kid's devices, oldest enrolment first: every one not removed, and each removed one with a search in the period; always all of these, also when `deviceId` is given. `capture` is the device's `search_capture`, `never` when null.
- `searches`: the rows of the report's devices with `at` in the period (local midnight of `from` to local midnight after `to`, through the family's zone), newest `at` first, at most 5,000. `appLabel` is the package's name as in the Apps report (12.9), else the package.
- `SiteReport` loses `searches` (they are here now).

**The screens.** An **Apps · Websites · Searches** switch at the top of Reports keeps the kid, device, period and date. The Searches page shows: an amber notice naming any device in the report whose capture is `off` ("Searches are off on Redmi…", with how to turn it back on); a grey one naming those that have never said ("…hasn't sent any searches yet. It needs the latest Screen Time"); three totals, **Searches**, **Different words** (any case) and **In private windows** (amber when any); then the **Searches** card: a line on what counts, a **Find a word** box that filters the list, and the searches newest first, under a heading per day ("Today", "Yesterday", "Thu 20 Nov") in a week or month. Each row: the words in quotes, where ("Google in Chrome", "Google app", "YouTube app", "Bing in Edge"), the device in All devices with more than one device, the time (a range when seen again), "×3" when seen more than once, and a Private badge when a PC saw it in a private window.

**Later (not CARD-074):** alerts on worrying searches (the obvious next step: "how do I bypass Screen Time"), other Android browsers (Firefox, Samsung Internet), searches inside other apps (TikTok, Instagram, Roblox), an incognito flag on Android, the report in emails.

### 12.13 Messages both ways (Q45, James, 30 Nov 2026)

Kids already send messages to Mum and Dad (Q29, CARD-035), and a parent can only press **Got it** (CARD-062). This section makes it a **conversation**: a parent replies or starts a message, the kid reads and answers it on any of their devices, **locked or not**, and both ends have a place to see it all. Mock-ups (10 boards, 30 Nov 2026): <https://claude.ai/artifact/Pqk82WFRZgXdbB1mKsdF3Q>. James approved every option as drawn. Front end by Claude, behind seams named in the card.

**Decided with James (30 Nov 2026):**

- **One conversation per kid** (or shared device), shared by both parents. Every parent message is named ("Mum", "Dad") on both ends, and both parents see everything. There are no private threads with one parent.
- A parent **replies from Waiting for you** (quick replies and a reply box in the message's card) or from the notification. **Got it, no reply** stays for messages that don't need an answer.
- The parent app's **Inbox has two tabs, Messages | History**. Messages lists one conversation per kid; History is the event history the Inbox shows now.
- A parent can **start** a message to a kid from the kid's Today card, or with **New message** on the Messages tab.
- A parent can ask a **Yes / No question**. The kid answers with one tap.
- On a **locked** device the parent's message shows as a calm card on the block screen. It never takes over the screen, never needs an answer to unlock and makes no alarm sound.
- The kid gets a **Messages** screen (Android) or window (Windows) with the whole conversation. On a locked Android device it opens as a sheet over the block screen.
- Parents have their own **quick replies**, a family list like the kid's presets.
- Shared devices (12.8) take part like a kid; their conversation is named after the device.
- The **web app has the same features** (Q44): Inbox › Messages as two panes, the message button on Today, quick replies in Settings.

**What others do (research, 30 Nov 2026).** Kids' messaging apps have moved from big coloured tiles to a plain list of conversations, unread ones in bold with a dot (Messenger Kids, 2020). ReplyASAP takes over the kid's phone with an alarm until they answer; this is the heavy-handed option we rejected. The big parental-control apps (Family Link, MMGuardian) lock and unlock remotely but have no conversation that works while the device is locked.

**The conversation.** The newest message is at the bottom. Kid messages are on the left in the parent apps and on the right on the kid's device. Under each message, in small muted text: who sent it (parents' names; the kid's device on the parent side, "Pixel 7 · locked" when it was sent from the block screen), the time, and the read state. Grants and lock-now from the same day show between the messages as small grey rows ("Mum added 15m of Phone · 3:31 pm"), read from the events. Day headings: "Today", "Yesterday", then "Mon 23 Nov".

- **Read states.** On the parent side a parent message says "Seen 3:44 pm" once one of the kid's devices showed it on screen, and nothing before that. On the kid side a kid message says "Seen by Dad" once a parent saw it (`seen_by` of CARD-062).
- **What counts as seen.** By a parent: **Got it**, any reply to that kid, or opening that kid's conversation, in either app. Each marks **every** unseen message of that kid as seen, for the whole family; CARD-062's **Got it** marked only its own message, and from now on it marks them all. By the kid: the message was on screen, in the reply card or the conversation, on any of the kid's devices.
- **Length.** Every message is 1 to 160 characters after trimming, both ways. A question too.
- **Kept forever**, like messages now. An archived kid's conversation is not listed, but its messages stay in History.
- **Rate limit.** A kid sends at most 20 messages in 10 minutes (all devices together). The 21st gets 429, and the kid sees "That's a lot of messages. Try again in a few minutes." Parents have no limit.

**Yes / No questions.** A parent ticks **Ask with Yes / No buttons** before sending. On the kid side the message has the label "MUM IS ASKING" and two buttons, **Yes** and **No**. One tap sends the answer as a kid message ("Yes" or "No") linked to the question, and the buttons are replaced by "You said Yes". The first answer from any device counts; a second gets 409 and the device shows the stored answer. The kid can still write their own words as well. The parent sees "Alex said Yes" under the question, and a Waiting for you item "Alex said Yes · Did you put the bins out?". A question nobody answers stays open: there is no expiry.

**Parent quick replies.** A family list like the kid's presets: up to 10, 1 to 160 characters each, in order. It is seeded on family creation, and for families that already exist, with "OK", "Calling now", "On my way", "Dinner's ready", "Time to wrap up" and "Love you". The Waiting for you card and the notification show the first three. The conversation shows all of them in a sideways-scrolling row, and a tap sends at once. They are edited in Settings in both apps (**Quick replies**, under the kid's message presets), and they are never sent to devices.

**Android parent app (mock-ups P1 to P4).**

- **Waiting for you** (P1): a message item shows the kid's avatar, "Alex · Pixel 7 · locked · 3:42 pm", the text, the first three quick replies as chips, a "Reply to Alex…" field with a send button, then **Open conversation** and **Got it, no reply**. A kid's answer to a question shows "Alex said Yes · Did you put the bins out?" with **Got it** and **Open conversation**. Sending anything removes the item for both parents (the messages are now seen).
- **Today**: each kid card has a round message button (44 dp, outline) at the end of the name row. It opens that kid's conversation.
- **Inbox › Messages** (P2): one row per kid or shared device that has any message, newest first. Each row has the avatar (form icon for a shared device), name, time of the last message, and the last message with its sender ("Dad: Calling now · Seen"). A kid with unseen messages is shown in bold with a teal dot. The Inbox tab badge counts kids with unseen messages. A **New message** button opens a kid picker (every kid and shared device that is not archived), then the conversation. The tab opens on Messages when anything is unseen, otherwise on the tab last used.
- **Conversation** (P3): back, avatar, name, a status line (the same words as Today, "Phone locked · Screens 45m left"), and a call button when the kid has a phone with a number. At the bottom: the quick replies row, "Message Alex" with 0/160, send, and the **Ask with Yes / No buttons** tick box (unticked after every send). Your own messages are filled teal; the other parent's are light teal and named.
- **Notification** (P4): a `kid_message` notification gets two actions: **Reply** (Android inline reply, with the first three quick replies offered as choices) and **Got it**. Tapping the notification opens the conversation. After an inline reply the notification updates to "Replied · Calling now" and goes away after a few seconds. The other parents get `parent_message` ("Dad replied to Alex: Calling now"), which they can turn off.

**Android kid app (K1 to K4).**

- **Main screen** (K1): the newest unread parent message shows as a white card above the ring: avatar in the parent's colour, "Dad · just now", the text, **OK, thanks** (sends "OK, thanks" at once) and **Reply** (opens Messages). For a question, **Yes** and **No** take their place, under "MUM IS ASKING". Being on the card counts as read, but the card stays until the kid answers (**OK, thanks**, their own words or **Yes** / **No**), opens Messages or closes it with **×**; an open question comes back after a later message until it is answered. **Message Mum and Dad** becomes **Messages**, "Messages · 2 new" while anything is unread.
- **Messages** (K2): title "Mum and Dad" (the family's parents, oldest first, as in CARD-035), "They both see what you send", and the whole conversation in 17 sp text. Below it: the family presets as chips, "Or write your own" with 0/160, and **Send**. This replaces the message sheet of 16.2. Offline it keeps the CARD-035 behaviour: the words, **Send** again, and the SMS offer of 12.1.
- **Block screen** (K3): the same card on the night gradient (white at 12%, a light outline), with **OK, thanks** and **Write back…** (or **Yes** and **No**), above **Ask for more time** and **Messages** ("Messages · 2 new" while anything is unread). When a parent message arrives while the screen is on, the phone buzzes once (not a tablet). There is no sound.
- **Messages sheet while locked** (K4): **Messages** and **Write back…** open the conversation as a sheet over the block screen, in the night colours, with "Write to Mum and Dad". The device stays locked; closing the sheet goes back to the block screen.
- **Notification**: when the device is not blocked, a parent message shows as a heads-up notification on the "Answers from your parents" channel ("Mum: Night love…"). It has a **Reply** action (inline) and opens Messages on a tap. It is cleared once the message has been read on any device.

**Windows (K5).** The tray flyout shows the parent message as a card on its main panel (chosen and closed as on Android), with a Reply box, **Send** (Enter sends too), **OK, thanks** and **×** (or **Yes** and **No**). A toast shows "Dad: Ten more minutes…" when one arrives, and clicking it opens the flyout. **Message Mum or Dad** becomes **Messages** ("Messages · 2 new"); it opens a Messages panel in the flyout with the same conversation, presets (a tap sends) and field as Android. While the card or the Messages panel is up, the flyout is 560 high instead of 440. The service fetches the messages and passes them to the tray over the pipe; the tray never calls the server.

**Parent web app (W1).** Inbox gets **Messages | History** tabs. Messages has the conversation list on the left (340 px) and the open conversation on the right, with the same rows, words, quick replies and Yes / No tick box as the app. Below 900 px it shows one pane at a time. Today's kid cards get the message button. Settings gets **Quick replies**. The Messages tab says how many kids have unseen messages ("Messages · 1"); opening a conversation marks them seen. The Inbox opens on Messages while anything is unseen, otherwise on the tab last used, and the address carries the tab and the kid (`/inbox?tab=messages&kid=…`).

**Front end (Claude, 30 Nov 2026).** Built behind seams with made-up data; the card swaps each fake for the real calls and does not change the screens. Until it is merged nothing of this is released: the fakes show an example conversation.

- Web: `web/src/lib/messages.ts` (types, the fetch and send functions, pure helpers). The fake reads the real kids and kid messages, keeps what a parent sends in memory and adds an example conversation for the first kid.
- Parent app: `inbox/Messages.kt` (`MessagesSource`, `Messages.source`, pure helpers) with `inbox/FakeMessages.kt`. `Waiting.Message` gains `kidId` and `answerToBody`. `push/MessageReply.kt` adds **Reply** and **Got it** to a `kid_message` notification; a reply goes through `Messages.source`.
- Kid app: `messages/KidMessages.kt` (`KidMessagesSource`, `KidMessages.source`, pure helpers) with `FakeKidMessages`. The kid's own messages really go, with `POST /v1/device/messages`; parent messages, reading and answering stay on the device.
- Windows: `ScreenTime.Core/Tray/TrayMessages.cs` (`TrayMessage`, `TrayMessageText`). The pipe calls `TrayModel.SetMessages` with the conversation (it toasts a new parent message); until then `ExampleMessages` stands in. `ITraySender.ReadMessagesAsync` and `AnswerAsync` have not-wired-yet bodies.
- Left for the card (not front end): the kid's heads-up notification for a parent message, the buzz on the block screen, the pipe lines and the service's fetch.

**Data.** `kid_messages` (6.1) holds both directions; the name stays so the CARD-062 routes keep working. New columns:

- `sender`: `kid` or `parent`, default `kid`.
- `parent_id`: the sender, for `parent`.
- `device_id`: now nullable, null for `parent`.
- `question`: bool, default false. Only for `parent`.
- `answer_to`: the question's id, for a kid's answer; unique, so a question has one answer.
- `read_at`: the first time a kid device showed it. Only for `parent`.

`seen_at` and `seen_by` stay for kid messages only. New table `reply_presets` (`id`, `family_id`, `text`, `sort`), like `message_presets`.

**API.** All in section 9:

- **Parent.** `POST /v1/messages` sends. `GET /v1/messages` gains the new fields. `GET /v1/conversations` gives the Messages list. `POST /v1/kids/{kidId}/messages/seen` marks a kid's messages seen. `GET / PUT /v1/family/reply-presets`.
- **Device.** `GET /v1/device/messages`, `POST /v1/device/messages/read` and `POST /v1/device/messages/{id}/answer`.
- **Snapshot and push.** The snapshot gains `unreadMessages`. Kid devices get the `messages_changed` envelope (section 10). Parents get the `parent_message` notification kind (section 13). `/v1/waiting` gains `answerToBody` on `kid_message` items.

**Traps.**

- **Notification actions.** An Android notification shows at most three actions. Offer the quick replies as the inline Reply's choices (`RemoteInput` choices), never as extra buttons.
- **Lock Task.** The block screen runs in Lock Task. The notification shade is hidden there, so the card on the block screen is the only way a locked kid sees a reply. The keyboard already works there (CARD-035's message sheet).
- **"Seen" on a locked tablet.** It means the screen was on and showed the card or the conversation. A message that arrives while the screen is off is not read until the kid turns the screen on and sees it.
- **Two parents at once.** Two parents answering at the same moment both get sent; that is fine. Marking messages seen is first-wins, as in CARD-062: one `kid_message.seen` event per message, except when a reply marks them (see below).
- **Shared devices.** A message to a shared device reaches only that device, as a shared device is its own kid row (12.8).

**After the cross review (Claude, 30 Nov 2026, before rollout).** Bugs fixed and small upgrades James asked for:

- **Seen only while on screen (parent app).** A conversation counts as seen when it opens, and on each refresh only while it is on screen with the app resumed. A conversation left open behind another tab, or with the app in the background, no longer marks the kid's new messages seen (which emptied Waiting for you and showed the kid a false "Seen"). The web app already did this.
- **A reply is its own history.** A parent's reply still marks the kid's messages seen, but writes no `kid_message.seen` events: History shows "Mum replied to Alex", not that and "Mum saw Alex's message" at the same instant. **Got it** and opening the conversation still write them.
- **Answers name their question.** A kid's Yes / No reads "Alex said Yes", with "to “Did you feed the dog?”" under it, in History and in the parent's notification, from the `answerTo` of the `kid_message` payload.
- **Show older messages.** The conversation in both parent apps loads the newest 100 and has **Show older messages** at the top while `nextBefore` is set; a refresh keeps what it loaded. The kid's devices still show only their newest page (100 on Android, 50 on Windows).
- **Kid notification actions that fail.** A Reply, Yes or No from a kid's notification that does not reach the server replaces the notification with "That didn't send" and the words, under its own `unsent:<id>` tag; a tap opens Messages. Before, the notification went away as if it had been sent.
- **Messages that came while a phone was off.** The first fetch after the kid service starts still shows a notification (never a buzz) for each unread parent message from the last 12 hours that is not already showing.
- **The PC's first message toasts.** The tray toasts a new parent message after the first conversation it gets from the service, even when that conversation was empty; before, the first message a kid ever got on a PC was never toasted.
- **Notification switches in the parent app.** Settings gets **Notifications**, the web's switches and words (`GET` / `PUT /v1/me/notification-prefs`), for parity.

## 13. Notifications

Parent notifications go to the Android parent app by FCM. The web app shows the same items in its inbox and as banners while open (polling `/v1/events` every 30 s), and sends no browser push in v1.

| Kind | When | Essential (cannot be turned off) |
|---|---|---|
| `sos.started`, `sos.acked`, `sos.extended`, `sos.ended` | Section 15 | Yes, critical alert |
| `tamper.*` | Section 14 | No |
| `parent_mode.request` | Kid asks for parent mode | Yes |
| `parent_mode.used` | Parent mode started on any device | No |
| `time_request` | Kid asks for more time | Yes (James, 25 Oct 2026) |
| `kid_message` | Kid sends a message (an answer to a question too: "Alex said Yes · Did you put the bins out?") | No |
| `parent_message` | Another parent sent a kid a message (12.13): "Dad replied to Alex: Calling now". Not sent to the parent who wrote it | No |
| `overspend` | Offline overspend detected | No |
| `app.approval` | A new app is held until a parent answers (Android, 12.4) | Yes |
| `app.installed` | A new app was installed (Android, 12.4) | No |
| `app.first_used` | An app was used for the first time on that device (Android, 12.4) | No |
| `device.offline` | Not seen for 6 h during allowed hours | No |
| `device.enrolled` | New device added | No |
| `device.removed` | Screen Time removed on the device, with the parent code (payload `{ deviceName }`) | No |
| `grant.by_other_parent` | The other parent changed time (from the `grant.added` event every grant writes, payload `{ grantId, pool, minutes, byName, lockNow }`), or moved bedtime tonight (from `bedtime.extended`, payload `{ day, scheduled, bedtime, byName, parentId }`, `bedtime` null when put back to usual; section 7.5) | No |

Rule (James, 22 Oct 2026, confirmed 25 Oct for "ask for more time"): SOS and every request that waits for a parent's answer (`parent_mode.request`, `time_request`, `app.approval`) are essential; every informational kind can be switched off per parent. Sign-in code emails are always sent. Tamper and parent-mode-used are informational (confirmed). Muting only stops the push: **every** kind is always written to `events` and always shown in the event history (Inbox) in the parent app and web app.

Who gets a push: every signed-in parent app (an unrevoked parent session with a push token) of an enabled parent in the family, unless that parent turned the kind off. `sos` covers every `sos.*` event and `tamper` every `tamper.*` event. `grant.by_other_parent` is not sent to the parent who made the grant. Event kinds without a notification kind are history only: `app.answered` (12.4), `kid_message.seen` (payload `{ messageId, byName }`, CARD-062), `time_request.resolved` (payload `{ requestId, approved, minutes, byName }`, written when a parent answers; a yes also writes `grant.added`, so the other parent hears about it as `grant.by_other_parent`). Payloads (CARD-018): `time_request` `{ requestId, pool, minutes, reason }`, `kid_message` `{ messageId, body, answerTo }` (`answerTo` `{ messageId, body }` of the question, or null; 12.13), `parent_message` `{ messageId, kidId, body, question, byName }` (12.13). Parent mode (CARD-019): `parent_mode.request` `{ requestId }`; `parent_mode.used` `{ sessionId, method, durationMin, endsAt, byName }` (every start, `byName` null for the code; all parents get it, the one who started it too); history only: `parent_mode.denied` and `parent_mode.ended` `{ sessionId, byName }` (`byName` null when the device ended it). SOS (CARD-020): `sos.started` `{ sosId, startedAt, location }` (`location` as in `/v1/sos`, or null), `sos.acked` `{ sosId, byName }`, `sos.extended` `{ sosId, autoStopAt, byName }`, `sos.ended` `{ sosId, endedBy, byName }` (`endedBy` `kid` with `byName` null, or `parent`); every parent gets each, the one who acted too, and the parent app only rings the alarm for `sos.started`. Tamper (CARD-019b), suggested payloads from the device: `tamper.clock` `{ deviceTime, trustedTime, skewSec }`, `tamper.timezone` `{ from, to }`, `tamper.tray_killed` `{ exits }`, `tamper.policy` `{ policy }`, `tamper.call_blocked` `{ number }`.

Android parent app channels: `critical` (SOS: high importance, bypass Do Not Disturb, full-screen intent, alarm sound on the alarm stream looping until acknowledged), `alerts` (tamper, parent mode: high importance), `requests` (time requests, messages, the `app.*` kinds: default importance), `info` (the rest: low). First-run setup asks the parent to allow notifications, Do Not Disturb access and full-screen intents.

Kid device notifications: persistent status (silent), warnings at `warn1Min` and `warn2Min` before `nextLockAt` (heads-up with vibration, "15 minutes of Phone left"), time changes ("Dad added 15 minutes"), request answers, parent mode.

## 14. Tamper detection (Q20)

| Event kind | Detected by | Device reaction |
|---|---|---|
| `tamper.clock` | Wall clock jumps > 2 min from trusted time | Keep trusted time, caught screen |
| `tamper.timezone` | Device time zone changed (Windows) | Keep family time zone, caught screen |
| `tamper.tray_killed` | Tray helper exits 3 times in 10 min (Windows) | Restart, caught screen |
| `tamper.policy` | A Device Owner policy found missing at startup (Android) and re-applied | Re-apply, caught screen |
| `tamper.call_blocked` | Outgoing call to a non-listed number while locked | Call cancelled, caught screen |
| `tamper.offline_usage` | Usage uploaded that was recorded offline for > 30 min | none (server side) |
| `device.offline` | Server job: not seen 6 h during allowed hours | n/a |

Things Device Owner simply blocks (uninstall, force stop, safe mode, factory reset from Settings, date change) are not events.

**Caught screen:** cheesy on purpose, for ages 11 and 13. Full screen on Android (shown over everything for 8 seconds, then returns to whatever state applies); on Windows a large toast plus a flyout card. Copy rotates through:

- "Nice try, Agent Alex! 🕵️ Mum and Dad have been told."
- "Busted! 🚨 The Time Police have filed a report."
- "Whoa there, hacker! 💻 This attempt has been sent to HQ (Mum and Dad)."

Parents get a `tamper.*` notification with what happened and when. Devices report through `POST /v1/device/events` (section 9.2) and keep a queue while offline; sending the queue again is safe.

As built (CARD-039), on the Android kid app: three attempts are detected. **`tamper.clock`**: when Android says the clock was set (`TIME_SET`) and the trusted clock has the server's time for this boot, a wall clock more than 2 minutes from trusted time is an attempt, with payload `offsetMin` (minutes ahead, negative when behind). Trusted time does not move, so nothing extra counts. Device Owner already stops the kid changing the date in Settings; `adb shell cmd alarm set-time` still can (USB debugging, which release builds turn off), and the emulator run uses it. **`tamper.policy`**: every `Policies.apply` (each service start and each time the setup screen is shown after enrolment) reads back which policies are on (the user restrictions, auto time, auto time zone, and in release builds no debugging and uninstall blocked) before and after applying them, and keeps the "after" set in SharedPreferences (`policies`); one that was on after the last run and is found off is turned on again, logged, and reported with payload `missing` (comma-separated names, for example `auto_time`). A policy new in an app update is not missing. A missing call redirection role is still only a warning in the log. **`tamper.call_blocked`**: each call `CallGuard` stops while blocked, with no payload (the number is never sent or logged). The same kind again within a minute is the same attempt: logged only, no event and no caught screen. Events wait in SharedPreferences (`tamper`, the newest 100) and are sent before every sync, 50 per upload; any answer from the server counts as sent. The **caught screen** is `tamper/CaughtActivity`: full screen, fading between police blue and red, a big emoji, the headline, the line under it with the parents' names ("Nice try, Agent Alex!" / "Dad has been told.", "Busted!" / "The Time Police have filed a report.", "Whoa there, hacker!" / "This attempt has been sent to HQ (Dad)."), taking turns, a tilted white "REPORTED" stamp and "Back in 8 s". It shows as soon as the screen is on and unlocked (an attempt with the screen off waits for the next unlock), never over an SOS, and closes itself after 8 seconds; Back does nothing. The status and navigation bars stay over its colours: hiding them made Android put its "Viewing full screen" hint on top (CARD-039b). It opens in the block screen's task, so while blocked it sits on top of the block screen in Lock Task and the block screen is what is left when it closes.

## 15. SOS (Q31)

Phones with cellular only.

1. **Trigger:** a red SOS button on the block screen and in the kid app's main screen. Press and hold for 2 seconds (a ring fills), then a 5-second countdown with a large **Cancel** button.
2. **SMS at once:** `SmsManager` sends to every parent with a phone number (no prompt, Device Owner grants SMS): "SOS from Alex. Location: https://maps.google.com/?q=-33.8,151.2 (±20 m). Battery 54%." Works without data.
3. **Server:** `POST /v1/device/sos` → `sos.started` critical push to every parent app and an email to every enabled parent (subject "SOS from Alex", the local time, the map link and battery, CARD-020).
4. **Live location:** fused location every 30 s over data (`/locations`), or one SMS every 5 min if there is no data. Auto stop after 2 h; a parent can extend by 2 h.
5. **Parent app:** full-screen red alert with the kid's name, time, last location (lat/lng, accuracy, age), battery, **Open in Maps** (geo intent), **Call Alex**, **I'm on it** (ack) and **End SOS**.
6. **Acknowledge:** the kid sees "Dad has seen your SOS" and big call buttons for each parent, plus a separate emergency number button.
7. **End:** the kid holds **I'm safe** for 2 s, or a parent taps **End SOS**. Every parent gets "SOS ended" by push and SMS with the last location. History is kept.
8. SOS usage is not counted and SOS works in any state (locked, unlocked, parent mode, offline).
9. **Auto stop:** the API shows an SOS past `autoStopAt` as ended by `auto` at once; the server's sweep (once a minute) then stores it (`ended_at = auto_stop_at`, `ended_by_kind = auto`) and writes `sos.ended` `{ sosId, endedBy: 'auto', byName: null }`, which every parent gets. Nothing is sent to the phone: it stops sharing by itself (CARD-021).

As built (CARD-038), on the Android kid app: only a phone with a SIM has the **SOS** button, a 72 dp red circle in the top corner of the main screen and the block screen. A tap only shows "Hold the SOS button for 2 seconds"; holding it fills a ring for 2 seconds, then a full-screen red countdown from 5 with a big white **Cancel**. At zero the SOS screen covers whatever is up (main screen or block screen, in any state): "SOS is on", "Telling Mum and Dad…" until the server has it, then "Sent to Mum and Dad. They can see where you are." (or "No internet. We texted Mum and Dad where you are."), "✓ Dad has seen your SOS" after a parent's "I'm on it", a call button for each parent with a mobile, **Emergency 000**, and **Hold: I'm safe** (2 seconds). The phone waits up to 10 seconds for a position from Android's own location providers (fused, GPS, network; no Play services), texts every parent with a mobile ("SOS from Alex. Location: https://maps.google.com/?q=-33.86880,151.20930 (±20 m). Battery 54%."), then sends `POST /v1/device/sos` with that position. Every 30 seconds, screen on or off, it takes the newest position and sends what the server does not have (`/locations`, 100 at a time); with no answer from the server for 5 minutes it texts the position again, and that position goes up later as `via: sms`. Everything waits in SharedPreferences (`sos`) until the server has it. Device Owner grants SMS, phone state (splitting a text into parts reads the SIM's group id, which needs `READ_PHONE_STATE`) and location (including background), and turns location on when an SOS starts (CARD-038b). Texts go out on their own thread, because Android calls the default messaging app while sending and a slow one must not hold up the SOS (CARD-038c). During an SOS the phone syncs every 5 minutes while the live channel is open and every 30 seconds while it is down, and at once when the network comes back with something still to send. Nothing counts during an SOS, the live channel stays open while the screen is on, and the notification says "SOS is on" and who has seen it. The SOS ends when the kid holds **I'm safe** (`POST /v1/device/sos/{id}/end`), when a parent ends it (`sos_ended`, or a snapshot made after the server got the SOS whose `activeSos` no longer has it), or at `autoStopAt` (moved by `sos_extended`); then every parent gets a text ("Alex is safe: SOS ended. Last location: …", "Alex's SOS was ended by Dad.", "Alex's SOS has stopped by itself."). A parent's "I'm on it" only reaches the phone over the live channel until FCM (CARD-034b). `server/scripts/dev-sos.ts` plays the parent (seen, longer, end) and shows the kid's newest SOS, for trying it on the emulator.

As planned (CARD-044), on the Android parent app: `sos.started` starts a foreground service that loops Android's alarm sound on the alarm stream and vibrates, with an ongoing notification on the `critical` channel whose full-screen intent opens a red SOS page over the lock screen (kid's name, start time, last position with accuracy and age, battery, **Open in Maps** as a `geo:` link, who is on it, **I'm on it**, **Silence alarm**, **Keep on 2 more hours**, **End SOS** with a confirm). The page reads `GET /v1/sos/{id}` every 30 s and on every `sos.*` push. The alarm stops on this parent's **I'm on it**, **Silence alarm** or **End SOS**, or on `sos.ended`. While any SOS is on, the app shows a red banner with **See it**. Settings has an **SOS alarm** card for full-screen alerts and Do Not Disturb access. "Call Alex" waits for a kid phone number field. `server/scripts/dev-ask.ts <kid> sos` starts an SOS from a pretend phone.

## 16. UX and visual direction

### 16.1 Design tokens (all apps)

Calm, friendly, rounded. Kids see big type and few words; parents see dense but tidy information.

| Token | Light | Dark | Use |
|---|---|---|---|
| `primary` | `#0F766E` | `#2DD4BF` | buttons, rings with plenty of time |
| `onPrimary` | `#FFFFFF` | `#042F2E` | |
| `background` | `#F7F7F5` | `#0C0A09` | |
| `surface` | `#FFFFFF` | `#1C1917` | cards, sheets |
| `surfaceVariant` | `#EFEFEB` | `#292524` | chips, inputs |
| `onSurface` | `#1C1917` | `#F5F5F4` | text |
| `muted` | `#57534E` | `#A8A29E` | secondary text |
| `outline` | `#D6D3D1` | `#44403C` | borders |
| `warning` | `#D97706` | `#FBBF24` | 15 min or less |
| `critical` | `#EA580C` | `#FB923C` | 5 min or less |
| `danger` | `#DC2626` | `#F87171` | SOS and destructive only |
| `night` | gradient `#1E1B4B` → `#312E81` | same | block screen background |
| `onNight` | `#E0E7FF` | same | text on block screen |

Kid avatar colours (8): `#0F766E` teal, `#7C3AED` violet, `#DB2777` pink, `#2563EB` blue, `#EA580C` orange, `#16A34A` green, `#CA8A04` gold, `#475569` slate.

Typography: Android uses the system font (Roboto) with Material 3 type scale; the big remaining-time number is `displayLarge` 57 sp, bold, tabular figures. Web uses Inter (self-hosted via `@fontsource-variable/inter`). Windows uses Segoe UI Variable.

Shape and spacing: 8 px grid; cards 16 px radius; buttons fully rounded (pill) 48 dp minimum height (56 dp for kid buttons); sheets 28 px top radius.

Icons: Material Symbols Rounded on Android, lucide on web, Segoe Fluent Icons on Windows.

Time formatting: "1h 12m", "45m", "less than a minute". Times of day in the family locale, 12-hour with am/pm ("8:30 pm") (en-AU, decided).

Copy tone: short, warm, Australian English ("Mum"). The kid UI never shows error codes.

### 16.2 Android kid app

**Persistent notification (Q23):** silent channel, small icon hourglass, title "Phone · 1h 12m left", text "Bedtime 8:30 pm". Uses the notification chronometer counting down to `nextLockAt` (no app wake-ups). Actions: **Ask for more**, **Message**. While locked: "Out of Phone time". While parent mode: "Parent mode · ends 4:15 pm" with **End now**.

**Main screen** (opened from launcher or notification), phone portrait:

```
┌──────────────────────────────┐
│ Hi Alex                 ⚙︎?  │  (no settings for kids; only a help icon)
│                              │
│        ╭──────────╮          │
│       │  1h 12m   │          │  ring 240 dp, stroke 20 dp
│       │ Phone left │          │  ring colour primary > 15 min, warning ≤ 15, critical ≤ 5
│        ╰──────────╯          │
│      Bedtime 8:30 pm         │
│                              │
│  [  Ask for more time     ]  │  filled primary, 56 dp
│  [  Message Mum or Dad    ]  │  tonal
│                              │
│  (SOS)  hold for help        │  red circle 72 dp, phones only
│                              │
│        I'm the parent        │  text button, muted
└──────────────────────────────┘
```

Tablet or landscape (window width ≥ 600 dp): ring on the left half, buttons in a column on the right.

**Block screen:** full screen, `night` gradient, no system bars. Top: current time small (`onNight` 70% opacity). Centre: an illustration (moon and stars for bedtime and before wake, hourglass for out of time, 160 dp, simple flat vector), headline 32 sp bold ("It's bedtime", "Out of Phone time", "Not yet, it's early"), subline ("Phone is back at 7:00 am" / "New time tomorrow"). Below: on phones a horizontal row of round contact buttons (64 dp circles with initials in avatar colours, label under), then a 2×2 grid of large rounded buttons: **Ask for more time**, **Message**, **Emergency 000** (outlined `danger`), **SOS** (filled `danger`). Tablets show only **Ask for more time** and **Message**. Bottom: **I'm the parent** text button.

**Ask for more time sheet:** title "How much more?", three large chips **15 min**, **30 min**, **1 hour** (15 selected), optional reason field "Why? (optional)" with 0/160 counter, **Send** button. After sending, the block screen shows a card "Waiting for Mum or Dad…" with a gentle pulsing dot; one pending request at a time. Answer arrives as "Dad said yes! +15 min 🎉" (green card, 4 s) or "Dad said not this time" (neutral card).

**Message sheet:** title "Message Mum and Dad", presets as tappable full-width chips, then "Or write your own" field with 0/160 counter, **Send**. Confirmation "Sent ✓". From Q45 the sheet is replaced by the **Messages** screen, and by a sheet of it while locked (12.13).

**Parent mode screen:** title "Hand to a parent", text "We've asked Mum and Dad to approve.", spinner, then **Enter parent code instead** which reveals a 6-digit code entry (large boxes, numeric keypad). After a correct code: duration chips **2 min, 5 min, 15 min, 1 hour, Until I end it**.

**Warnings:** heads-up notification at warn 1 and warn 2. At warn 2 on the phone also a brief vibration pattern.

**SOS screens:** countdown: red full screen, huge number 5…1, **Cancel** button white pill. Active: red background, "SOS sent", list of parents with a tick when they have seen it, call buttons, emergency button, **I'm safe** (hold 2 s).

**Setup screen** (first run): if not Device Owner, show "Ask a parent to finish setup on a computer" with the guide URL. If Device Owner but not enrolled: **Scan QR code** (camera) or **Enter code** (6 boxes), then "This phone belongs to Alex. Correct?" **Yes**.

As built (CARD-030 and CARD-030b): not Device Owner → "Ask a parent to finish setup", the guide path and **Check again**. Device Owner, not enrolled → "Connect to your family", **Scan QR code**, "or type the code", 6 code boxes, **Connect**, and under it "Server: screentime.example.com **Change**" (debug builds start at `http://10.0.2.2:8080`, the PC as seen from the emulator, and also accept `http://`). **Scan QR code** grants the camera through Device Owner (asks only if that fails) and shows the back camera full screen with a white 260 dp frame, "Point the camera at the QR code on Mum or Dad's phone" and **Cancel**. The first QR code seen is read with `parseEnrolLink`: a `screentime://enrol` link fills the server and code and connects at once; anything else goes back with "That QR code isn't from Screen Time." The app also opens `screentime://enrol` links itself (the phone's camera app, or `adb shell am start` on the emulator), which do the same as a scan. The QR host is reached over `https://`; debug builds use `http://` for a host with a port, like `10.0.2.2:8080`. Errors are short sentences, never codes (401 wrong or expired code, 409 a PC code, 429 too many tries, no connection). After `POST /v1/enrol` the token is stored at once and the kid sees "This phone belongs to Alex. Correct?" **Yes** / **No, that's not me**. **No** forgets the token (the device stays listed until a parent removes it). **Yes** applies the Device Owner policies and shows "All set, Alex"; the main screen replaces that in CARD-032.

**App limits (12.4):** when the kid has apps with a limit, the main screen has a small list under the ring: "YouTube · 12m left" or "YouTube · done for today". Warnings and the "That's all your YouTube for today" notification use the "Time warnings" channel. A blocked app shows Android's own dialog, with "Ask Mum or Dad" in place of the IT admin line if the rehearsal proves it can be changed.

### 16.3 Windows tray

**Tray icon:** hourglass glyph, with a small dot: teal (plenty), amber (≤ 15 min), orange (≤ 5 min), grey (offline, still counting). Tooltip "Screens · 1h 12m left".

**Flyout** (left click; 360 × 440 px, Mica, 8 px radius, anchored above the tray):

```
┌────────────────────────────────┐
│  Alex · Screens                │  14 pt semibold
│  1h 12m                        │  40 pt semibold, tabular
│  left today                    │
│  ███████████░░░░░  (progress)  │  colour by state
│  Bedtime 8:30 pm               │
│                                │
│  [ Ask for more time ]         │  accent button
│  [ Message Mum or Dad ]        │  standard button
│                                │
│  I'm the parent                │  hyperlink button
│  ───────────────────────────── │
│  Synced just now               │  caption, muted; "Offline · still counting"
└────────────────────────────────┘
```

Ask and Message open small dialogs with the same options as Android. From Q45, **Message** becomes **Messages** and opens the Messages window (12.13). Parent mode on Windows: dialog "Approve on your phone, or enter the parent code", 6-digit box, then duration choice.

**Toasts:** at warn 1 "15 minutes of Screens left", at warn 2 "5 minutes left. Save your work.", on grants "Dad added 15 minutes", and the relock toast in 12.2.

### 16.4 Android parent app

Navigation: bottom bar on phones (**Today**, **Inbox**, **Kids**, **Reports**, **Settings**; Reports since CARD-075, section 12.9), navigation rail on tablets with list-detail layout.

**Today** (Q18): one card per kid: avatar circle (40 dp, initial on avatar colour), name, then one row per pool:

```
Screens   ███████░░░  45m left · 1h 15m used     [ ± ]
Phone     ██░░░░░░░░  Locked · bedtime            [ ± ]
```

Status chips under each kid: "Using PC now", "Parent mode on Pixel 7 · 10 min", "Tablet offline 7h". An overspend shows an amber chip "12m over (tablet was offline)".

**Bedtime row (Q39, section 7.5):** under the pools, a moon in a 36 dp circle, "Bedtime 8:30 pm" and an **Extend** button; once extended, "Bedtime 9:30 pm tonight", "Extended by Dad · usually 8:30 pm", a primary-tinted moon and **Change**; "No bedtime today" and no button for a `24:00` bedtime, and no button when it is too late to pick a time. **Extend bedtime sheet:** "Extend bedtime for Alex" ("Change Alex's bedtime tonight" once extended), a line saying it is tonight only and what happens to time left and the always-allowed apps, the time in display size with − and + in 15-minute steps from the earliest pick to midnight, "1h later than usual" under it, chips +30m, +1h and +2h (disabled when they cannot be picked), **Extend to 9:30 pm**, and once extended a small danger-coloured **Back to 8:30 pm**. It opens an hour later than usual, or on the current extension. The inbox reads `bedtime.extended` as "Dad moved Alex's bedtime to 9:30 pm tonight · Usually 8:30 pm" or "Mum put Alex's bedtime back to 8:30 pm".

**Adjust sheet (Q8):** pool segmented control (Screens | Phone), a vertical wheel picker in 15-minute steps from −4h to +8h, default +15m, with live preview "Now 45m left → 1h 00m left". Buttons **Apply** and a small **Lock now** text button (danger colour, confirm dialog).

**Inbox:** pending time requests at top as cards ("Alex wants 30 min of Phone · 'finishing homework video'") with **Yes** (opens the roller preset to the requested amount) and **No**; then messages and events in time order. From Q45 the Inbox has the tabs **Messages | History** (12.13).

**Waiting for you** (James, 18 Nov 2026; CARD-062): a small card at the top of every tab, under the SOS banner and above the tab's title, listing everything a kid is waiting on until a parent answers it: time requests (**Other amount**, **No**, **Yes, 30m**), parent-mode requests ("answer by 3:40 pm", **Answer** opens the approval page), new apps held for approval (**Block**, **Allow**) and messages (**Got it**, which marks it seen for both parents). Nothing is drawn when nothing waits. Folded it shows the newest item and **Show 2 more**; open, every item, scrolling inside the card past 360 dp. A tapped notification for a waiting item opens the card, and a notification for something no longer waiting is cleared when the list next loads (tag `waiting:<event id>`). The Inbox tab keeps only the history and loses its badge. SOS is not a waiting item: it keeps its own red banner.

**Update row** (James, 18 Nov 2026; CARD-064): when a newer ST Parent is out, one row at the top of every tab, under the SOS banner and above Waiting for you, in the surface colour with an outline (not the waiting card's tint), with the words of section 12.7 and **Update** on the right, or a small spinner while it downloads or installs. The title turns the critical colour when it didn't install. Nothing while an SOS is on. Settings ends with the version, its status and **Check for updates**.

**Kids › kid:** today summary, devices (name, form icon, last seen, **Parent mode**, rename, remove), **Schedule** editor (7 rows: day, Screens, Phone, Wake, Bedtime as tappable time chips; **Copy Monday to weekdays** and **Copy Saturday to weekend**; warnings 15/5 steppers), **Always callable** contacts list (add from phone contacts or type), **Add device** (pick Phone, Tablet, PC → full-screen QR code plus the 6 digits in 48 sp and a 10-minute countdown).

**Kids › kid › Apps (12.4):** only for a kid with an Android device. A **New apps need approval** switch, then the apps, newest install first, with waiting apps at the top. A row has a circle with the app's initial (no icons), the name, a line such as "From Play Store · 3 Nov on Pixel 7", then "First used 4 Nov" or "Never opened", and today's time. **Allowed | Blocked | Limit** sets the rule, and Limit shows − and + in 5-minute steps, default 30 minutes. An app that cannot be blocked shows "Always allowed" instead, and a removed app shows "Removed" and stays until its rule is cleared. The inbox shows `app.approval` as a card with **Allow** and **Block**, and the other `app.*` events as plain rows.

**Shared devices (12.8):** Today and Kids show them after the kids under a **Shared devices** heading, with a form icon in place of the initial and a single **Time** row; the page has Today, Schedule (Time, wake-up, bedtime), the device and Apps, no contacts.

**Parent code:** reachable from Settings and from the parent mode notification: the 6-digit code in 48 sp with a circular 30-second countdown.

**SOS alert:** full-screen red activity (shown over the lock screen), as in section 15.

**Settings:** notification switches (essential ones shown on and disabled with "Always on"), message presets editor, quick replies editor (12.13), family (parents list, add parent), time zone, sign out.

Unlock: biometric prompt on open (section 11.1). App lock screen shows the app icon and **Unlock**.

As built (CARD-040): sign-in is email then the 6-digit code; the refresh token is AES-GCM encrypted under an Android Keystore key in SharedPreferences `session`, and the access token stays in memory; one token swap at a time, a 401 swaps and retries once, and only a refused refresh token signs out (never a lost connection). The lock uses the framework `BiometricPrompt` (strong biometric or device credential) on a fresh start and after 5 minutes away, never straight after signing in, and not at all on a phone with no screen lock. Today shows each pool as name and "45m left" on one line, the bar under it and "1h 15m used of 2h" under that, asks the server every 30 s while on screen and on pull-down, and a ± button per pool row (CARD-041). Inbox and Kids are placeholders; Settings has who is signed in, the app lock note and **Sign out** with a confirm step. Phones only: no navigation rail yet.

As built (CARD-041): the adjust sheet is a bottom sheet with Screens | Phone, − and + in 15-minute steps from −4h to +8h (default +15m) and quick amounts +15m, +30m, +1h, +2h instead of the wheel, the preview, **Apply** (disabled at 0) and **Lock now** with a confirm dialog, hidden when the pool is already locked; each attempt has its own grant id, so a retry never adds twice. Inbox: waiting time requests as cards with **Other amount** (a 15-minute stepper from 15m to 8h), **No** and **Yes, 30m**; then the last 50 events in one card, each with a tone dot and the time. The home screen asks for the Inbox every 30 s on every tab, and the Inbox tab shows a badge with the number of waiting requests. An answer that comes too late (409) says "Someone already answered this request." and reloads. Parent-mode requests come with push (CARD-042).

As planned (CARD-043): Kids lists each kid with the number of devices; the kid page lists devices with **Rename** and **Remove** and has **Add device** (Phone, Tablet or PC, then the QR code drawn with zxing core, the code in 48 sp and a countdown; it checks the device list every 3 s and says **Connected**). The schedule editor and always-callable contacts follow in CARD-043b; adding kids stays in the web app.

As planned (CARD-043b): the kid page's **Settings** card opens **Schedule** (the two warnings and, per day, Screens, Phone, wake-up and bedtime, each with −/+ steppers of one option, 15 minutes for times and allowances; Copy Monday to weekdays, Copy Saturday to weekend; Save schedule) and **Always callable** (up to 10 names and numbers, Australian `04…` numbers saved as `+61…`; Save numbers). Leaving with unsaved changes asks to discard them.

As planned (CARD-042): the parent app starts Firebase itself from four `BuildConfig` values that the build reads from the git-ignored `app-parent/google-services.json` (no `google-services` plugin; without the file there is no push), sends its FCM token with `PUT /v1/me/push-token` after sign-in and when it changes, asks for the notification permission, makes the four channels of section 13 and shows each push with the Inbox's words. Tapping a parent-mode request opens **Parent mode for Alex?** with **How long?** (2 min, 5 min, 15 min, 1 hour, Until I end it), **Approve** and **Say no**. Settings › **Show parent code** shows the code in 48 sp with a 30-second ring; the secret is fetched each time and not stored on the phone. SOS pushes are plain notifications on `critical` until CARD-044.

### 16.5 Parent web app

**Reports** (section 12.9) is a page in the sidebar after Kids. Inbox has the tabs **Messages | History**, Today's kid cards a message button and Settings **Quick replies** (12.13, Q45). Kid detail has an **Apps** tab with the same content as 16.4. Shared devices (12.8) have their own section on Kids with **Add shared device**, and their page has the tabs Today, Schedule, Device and Apps. The bedtime row and the extend bedtime sheet of 16.4 are on Today's kid cards and the kid's Today tab; the sheet is a dialog. On the Devices tab, a PC's **More** menu has **Games…** (section 12.6): a dialog with a switch per game the PC found ("Not on this PC any more" for one that is gone, with its switch disabled), the programs a parent added with a remove button, and **Add another program** (a name and the full path to an .exe; a bad path says what is wrong). The Android parent app does not have it yet. Same functions as the parent app except SOS alarms (the web shows a red banner at the top of every page while an SOS is active, with the map link) and parent code (also shown in Settings).

Development (CARD-022): `pnpm dev:web` serves the app on http://localhost:5173 and passes `/v1/*` and `/health` to the API on :8080, so the browser sees one origin (in production the server serves the build, CARD-027). Routes are defined in code (TanStack Router, no generator); components are shadcn/ui-style files in `web/src/components/ui` with our tokens, not the shadcn defaults.

Layout: left sidebar 240 px on ≥ 1024 px (Today, Inbox, Kids, Reports, Settings, and Admin for the super admin), top bar with a menu sheet below 1024 px. Content max width 1100 px. shadcn/ui components themed with the tokens in 16.1; light and dark follow the OS.

Pages: Sign in (email, then 6-digit code boxes), Today (kid cards as 16.4 in a responsive grid; the adjust sheet is a dialog with − and + buttons in 15-minute steps and quick amounts +15m, +30m, +1h, +2h instead of the wheel, CARD-023; a device silent for 6 hours shows an offline chip), Kids (one row per kid, **Add kid**, CARD-024), Kid detail (tabs: Today, Schedule, Devices, Contacts, CARD-024: the schedule uses selects in 15-minute steps instead of time chips, allowances up to 12 h and bedtime up to midnight; warnings are picked from 10/15/20/30/45/60 and 1/2/3/5/10 min; **Add device** asks for the device list every 3 s while the code is valid and says when the new device is connected; a PC code has no QR code; contact numbers are stored in E.164, and a 10-digit Australian number starting with 0 gets +61), Inbox (CARD-025: waiting time requests with **Yes**, **No** and **Other amount**, and parent-mode requests found in the events, a parent_mode.request under 10 minutes old with no used/denied/ended event for its session; then the event history, 50 at a time, refreshed every 30 s; the SOS banner checks `/v1/sos?active=true` every 15 s and uses the light theme's danger red in both themes), Settings (CARD-025b: one column of cards: the parent code first, hidden until **Show code**, worked out in the browser with Web Crypto and a 30 s ring, and **Make a new code** to rotate the secret; notification switches for the signed-in parent with the essential kinds shown as always on and listed first; up to 10 message presets saved as one list, with move up; parents add, edit and remove, never yourself, with a warning when a parent has no mobile; family name, time zone and emergency number, after which the sign-in is refreshed so every page uses the new time zone), Admin (CARD-026: families list, oldest first, with time zone, parent count, start date and a Disabled chip; **New family** dialog: name, time zone (the browser's by default), emergency number (000) and the first parent's email, name and optional mobile; each enabled family has **Add parent** and **Disable family** with a confirm step; a disabled family cannot be turned back on; a super admin with no family goes straight from sign-in to Admin).

### 16.6 Feature parity between the two parent apps (Q44, James, 28 Nov 2026)

The parent web app (16.5) and the Android parent app (16.4) offer the same features. A new parent feature is specified for both in its SPEC section, both front ends are built together (each behind its seam), and its card wires and checks both. Layout may differ (a page in the web sidebar is a bottom tab or a kid page in the app; a dialog is a bottom sheet), the words and numbers do not. A feature in only one app needs James's say-so, written here.

Known gaps on 28 Nov 2026 (from this SPEC; a full audit is still to do): the parent app has no **Games…** for a PC (12.6), and does not add kids or shared devices (12.8, decided before Q44). By design the web shows the parent code in Settings and SOS as a banner (16.5). Reports are closed by CARD-075. Messages both ways (12.13) are specified for both apps from the start.

## 17. Pending decisions

| # | Decision | Blocks |
|---|---|---|
| P1 | ~~XPPen Android version~~ Decided: Android 14, minSdk 34 | none |
| P2 | ~~Essential notifications~~ Decided: only SOS and approval requests; everything else mutable but always in event history | none |
| P3 | ~~Email provider~~ Decided: Brevo SMTP relay, sender "ScreenTime App" <no-reply@example.com> | none |
| P4 | ~~Public hostname~~ Decided: `screentime.example.com` (not configured yet) | none |
| P5 | ~~Windows edition~~ Decided: Windows 11 Pro on both PCs | none |
| P6 | ~~XPPen Play services~~ Decided: yes, it has the Play Store, so FCM works on all Android devices | none |
| P7 | ~~FRP account~~ Dropped 6 Nov 2026: Factory Reset Protection is not built (section 12.1) | none |
| P8 | ~~Firebase project~~ Done: project "ScreenTime", ID `screentime-d307c` (James's Gmail account) | none |
| P9 | ~~Architect's proposed details~~ Accepted by James 22 Oct 2026: time request amounts 15/30/60, "Lock now" as negative grant, SMS fallback for messages, remote parent mode, 12-hour times, package name | none |

## 18. Future (not v1)

- School-hours blocks.
- Cooldown between time requests.
- App allowlists / always-allowed apps (Lock Task allowlist on Android; restricted mode with exe and URL allowlists on Windows). Blocking chosen apps on Android is section 12.4.
- App alerts, blocks and limits on Windows.
- A kid asking for more time on one app (Q38), and app icons in the parent's list.
- iOS kid and parent apps (the API is ready).
- Windows credential provider so the lock screen can show Ask / Message / Parent buttons.
- Offline unlock codes for extra time (not just parent mode).
- Offline cap: a device unsynced for 30 minutes may only use half of what was left.
- Later phases of Reports (12.9): emails.
- MDM extras: install/remove apps, location outside SOS, remote wipe.
- Accessibility-service fallback for devices that cannot be Device Owner.
- Browser push for the web app.
- Self sign-up for other families (super admin creates families in v1).
- Android developer verification (2027): register a free limited-distribution account and re-check that ADB installs stay exempt.
