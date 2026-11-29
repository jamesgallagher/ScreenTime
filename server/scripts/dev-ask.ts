// Makes a kid of the development database ask for more time from a phone, for the parent app's Inbox: it enrols a
// pretend Android phone through the API and sends one "Ask for more time" from it, so the parents get a pending
// request in the phone pool. One request per kid and pool can wait at a time: answer it before asking again.
// With `parent-mode` in place of the minutes, the pretend phone asks for parent mode instead (CARD-042); with `sos`,
// it starts an SOS at a Sydney position, so every parent app rings (CARD-044); with `message`, it sends a kid
// message (CARD-062). End the SOS with scripts/dev-sos.ts.
// With `answer yes` or `answer no`, the pretend phone answers the kid's newest open Yes / No question; with `read`,
// it reads every parent message; with `conversation`, it prints the conversation the device sees, oldest first
// (CARD-076).
// Usage (from the repo root, with DATABASE_URL set):
//   pnpm --filter @screentime/server exec tsx scripts/dev-ask.ts Alex 30 Finishing my homework video
//   pnpm --filter @screentime/server exec tsx scripts/dev-ask.ts Alex parent-mode
//   pnpm --filter @screentime/server exec tsx scripts/dev-ask.ts Alex sos
//   pnpm --filter @screentime/server exec tsx scripts/dev-ask.ts Alex message Can you pick me up at 5?
//   pnpm --filter @screentime/server exec tsx scripts/dev-ask.ts Alex answer yes
//   pnpm --filter @screentime/server exec tsx scripts/dev-ask.ts Alex read
//   pnpm --filter @screentime/server exec tsx scripts/dev-ask.ts Alex conversation
// Minutes are 15, 30 or 60; every word after them is the reason (none: no reason). For `message`, every word after
// `message` is the body. Each conversation line is `<createdAt> <sender> <byName or deviceName>: <body>` followed by
// `[question]`, `[answer=Yes]` and `[read]` when they apply. The API is at http://localhost:8080 unless API_URL says
// otherwise. Never run this against the production database.
import { randomUUID } from 'node:crypto';
import type { DeviceMessage, DeviceMessagePage } from '@screentime/schemas';
import { asc, eq, sql } from 'drizzle-orm';
import { createDb } from '../src/db/client.js';
import { enrolmentCodes, kids, parents } from '../src/db/schema.js';
import { newEnrolmentCode } from '../src/devices/token.js';

const databaseUrl = process.env.DATABASE_URL;
const kidName = process.argv[2]?.trim();
const parentMode = process.argv[3] === 'parent-mode';
const sos = process.argv[3] === 'sos';
const message = process.argv[3] === 'message';
const answer = process.argv[3] === 'answer';
const read = process.argv[3] === 'read';
const conversation = process.argv[3] === 'conversation';
const answerChoice = answer ? process.argv[4]?.trim() : undefined;
const validAnswer = answerChoice === 'yes' || answerChoice === 'no';
const minutes = Number(process.argv[3]);
const reason = process.argv.slice(4).join(' ').trim() || null;
const apiUrl = (process.env.API_URL ?? 'http://localhost:8080').replace(/\/+$/, '');
if (
  !databaseUrl ||
  !kidName ||
  !(parentMode || sos || message || (answer && validAnswer) || read || conversation || [15, 30, 60].includes(minutes))
) {
  console.error(
    'Usage: DATABASE_URL=postgres://... tsx scripts/dev-ask.ts <kid name> <15, 30, 60, parent-mode, sos, message, answer yes|no, read or conversation> [words]',
  );
  process.exit(1);
}

async function post(path: string, body: unknown, token?: string): Promise<unknown> {
  const response = await fetch(`${apiUrl}${path}`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) },
    body: JSON.stringify(body),
  });
  if (!response.ok) throw new Error(`${path}: the API said ${response.status}: ${await response.text()}`);
  if (response.status === 204) return null;
  return response.json();
}

async function get(path: string, token: string): Promise<unknown> {
  const response = await fetch(`${apiUrl}${path}`, { headers: { authorization: `Bearer ${token}` } });
  if (!response.ok) throw new Error(`${path}: the API said ${response.status}: ${await response.text()}`);
  return response.json();
}

/** The kid's whole conversation as this device sees it, newest first, following `nextBefore` through every page. */
async function deviceMessages(token: string): Promise<DeviceMessage[]> {
  const all: DeviceMessage[] = [];
  let before: string | null = null;
  // A page is 100 messages at most; stop after 50 pages so a server bug cannot loop here forever.
  for (let page = 0; page < 50; page++) {
    const query = before ? `&before=${encodeURIComponent(before)}` : '';
    const body = (await get(`/v1/device/messages?limit=100${query}`, token)) as DeviceMessagePage;
    all.push(...body.messages);
    if (body.nextBefore === null || body.messages.length === 0 || body.nextBefore === before) return all;
    before = body.nextBefore;
  }
  console.error(`Stopped after 50 pages: the conversation has at least ${all.length} messages.`);
  return all;
}

const { db, pool } = createDb(databaseUrl);
try {
  const [kid] = await db
    .select()
    .from(kids)
    .where(sql`lower(${kids.name}) = lower(${kidName})`)
    .orderBy(asc(kids.createdAt))
    .limit(1);
  if (!kid) throw new Error(`no kid named ${kidName}: run scripts/seed-dev.ts first`);
  const [parent] = await db
    .select()
    .from(parents)
    .where(eq(parents.familyId, kid.familyId))
    .orderBy(asc(parents.createdAt))
    .limit(1);
  if (!parent) throw new Error(`the family of ${kid.name} has no parent`);
  const code = newEnrolmentCode();
  await db.insert(enrolmentCodes).values({
    familyId: kid.familyId,
    kidId: kid.id,
    form: 'phone',
    code,
    expiresAt: sql`now() + interval '10 minutes'`,
    createdBy: parent.id,
  });

  const phone = `${kid.name}'s Dev Phone`;
  const enrolled = (await post('/v1/enrol', {
    code,
    platform: 'android',
    hasCellular: true,
    model: phone,
    osVersion: 'Android 14',
    appVersion: 'dev',
  })) as { deviceToken: string };
  if (sos) {
    const at = new Date().toISOString();
    const location = { at, lat: -33.8688, lng: 151.2093, accuracyM: 20, batteryPct: 54, via: 'data' };
    await post('/v1/device/sos', { id: randomUUID(), startedAt: at, location }, enrolled.deviceToken);
    console.log(`${kid.name} started an SOS from "${phone}".`);
  } else if (parentMode) {
    await post('/v1/device/parent-mode-requests', { id: randomUUID() }, enrolled.deviceToken);
    console.log(`${kid.name} asked for parent mode from "${phone}".`);
  } else if (message) {
    const body = reason ?? 'Hi!';
    await post('/v1/device/messages', { id: randomUUID(), body }, enrolled.deviceToken);
    console.log(`${kid.name} sent a message from "${phone}": "${body}"`);
  } else if (answer) {
    const newest = (await deviceMessages(enrolled.deviceToken)).find((m) => m.question && m.answer === null);
    if (!newest) {
      console.error(`${kid.name} has no open question to answer.`);
      process.exitCode = 1;
    } else {
      await post(
        `/v1/device/messages/${newest.id}/answer`,
        { id: randomUUID(), answer: answerChoice },
        enrolled.deviceToken,
      );
      console.log(`${kid.name} answered "${newest.body}" with ${answerChoice} from "${phone}".`);
    }
  } else if (read) {
    const ids = (await deviceMessages(enrolled.deviceToken))
      .filter((m) => m.sender === 'parent')
      .map((m) => m.id);
    if (ids.length === 0) {
      console.log(`No parent messages for ${kid.name} to read.`);
    } else {
      // The route takes at most 100 ids at a time, so read a long conversation in batches.
      for (let i = 0; i < ids.length; i += 100) {
        await post('/v1/device/messages/read', { ids: ids.slice(i, i + 100) }, enrolled.deviceToken);
      }
      console.log(`${kid.name} read ${ids.length} parent message${ids.length === 1 ? '' : 's'} from "${phone}".`);
    }
  } else if (conversation) {
    const messages = (await deviceMessages(enrolled.deviceToken)).slice().reverse();
    for (const m of messages) {
      const who = m.byName ?? m.deviceName ?? '-';
      const extra = [
        m.question ? '[question]' : '',
        m.answer !== null ? `[answer=${m.answer}]` : '',
        m.readAt !== null ? '[read]' : '',
      ]
        .filter(Boolean)
        .join(' ');
      console.log(`${m.createdAt} ${m.sender} ${who}: ${m.body}${extra ? ` ${extra}` : ''}`);
    }
    if (messages.length === 0) console.log(`${kid.name} has no messages.`);
  } else {
    await post('/v1/device/time-requests', { id: randomUUID(), minutes, reason }, enrolled.deviceToken);
    console.log(`${kid.name} asked for ${minutes} min more Phone from "${phone}"${reason ? `: "${reason}"` : '.'}`);
  }
} finally {
  await pool.end();
}
