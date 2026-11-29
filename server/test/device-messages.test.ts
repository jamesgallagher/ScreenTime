import { randomUUID } from 'node:crypto';
import { eq, sql } from 'drizzle-orm';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import type { Envelope } from '@screentime/schemas';
import { createApp } from '../src/app.js';
import { signAccessToken } from '../src/auth/tokens.js';
import { createDb } from '../src/db/client.js';
import {
  devices,
  events,
  families,
  kidMessages,
  kids,
  parentSessions,
  parents,
  scheduleVersions,
} from '../src/db/schema.js';
import { hashDeviceToken, newDeviceToken } from '../src/devices/token.js';
import { LiveHub, type LiveSocket } from '../src/live/hub.js';
import type { Mailer } from '../src/mailer.js';
import type { PushMessage, Pusher } from '../src/push.js';
import { client, resetDatabase, TEST_SECRET, testConfig } from './helpers.js';

// Needs a throwaway PostgreSQL database: this test DELETES everything in it.
const url = process.env.TEST_DATABASE_URL;

const flatWeek = [1, 2, 3, 4, 5, 6, 7].map((weekday) => ({
  weekday,
  screensMin: 120,
  phoneMin: 60,
  wake: '00:00',
  bedtime: '24:00',
}));

/** A socket that records what it was sent, as the live tests do. */
function fakeSocket() {
  const sent: string[] = [];
  const closed: number[] = [];
  const socket: LiveSocket = {
    send: (data) => sent.push(data),
    close: (code) => closed.push(code ?? 0),
  };
  return { socket, sent, closed };
}

/** The `messages_changed` frames a fake socket recorded. */
function changedFrames(socket: { sent: string[] }): Envelope[] {
  return socket.sent.map((data) => JSON.parse(data) as Envelope).filter((envelope) => envelope.type === 'messages_changed');
}

describe.skipIf(!url)('device messages', () => {
  const { db, pool } = createDb(url ?? '');
  const mailer: Mailer = { async sendSignInCode() {} };

  const sent: PushMessage[] = [];
  const pusher: Pusher = {
    async send(messages) {
      sent.push(...messages);
      return [];
    },
  };
  const hub = new LiveHub();
  const deps = { db, config: testConfig(url ?? ''), mailer, pusher, hub };
  const api = client(deps);
  const app = createApp(deps);
  const sentTo = (token: string) => sent.filter((m) => m.token === token);

  let familyA = '';
  let familyB = '';
  let dadId = '';
  let dad = '';
  let mum = '';
  let alexId = '';
  let samId = '';
  let otherKidId = '';
  const alexPhone = { id: '', token: '' };
  const alexPc = { id: '', token: '' };
  const samTablet = { id: '', token: '' };
  const otherDevice = { id: '', token: '' };

  const phoneSocket = fakeSocket();
  const pcSocket = fakeSocket();

  async function signIn(familyId: string, parentId: string, fcmToken: string, clientLabel: string) {
    const [session] = await db
      .insert(parentSessions)
      .values({ familyId, parentId, refreshTokenHash: randomUUID(), client: 'android', clientLabel, fcmToken })
      .returning();
    if (!session) throw new Error('no session');
    return signAccessToken(TEST_SECRET, { sessionId: session.id, parentId, familyId, roles: ['parent'] });
  }

  async function addKid(familyId: string, name: string) {
    const [kid] = await db.insert(kids).values({ familyId, name, avatarColor: '#0F766E' }).returning();
    if (!kid) throw new Error('no kid');
    await db.insert(scheduleVersions).values({ familyId, kidId: kid.id, version: 1, days: flatWeek });
    return kid.id;
  }

  async function addDevice(familyId: string, kidId: string, form: 'phone' | 'tablet' | 'pc', name: string) {
    const token = newDeviceToken();
    const [device] = await db
      .insert(devices)
      .values({
        familyId,
        kidId,
        platform: form === 'pc' ? 'windows' : 'android',
        form,
        pool: form === 'phone' ? 'phone' : 'screens',
        name,
        tokenHash: hashDeviceToken(token),
      })
      .returning();
    if (!device) throw new Error('no device');
    return { id: device.id, token };
  }

  /** A parent sends a message or a question; returns its id. */
  async function parentSend(token: string, kidId: string, body: string, question = false) {
    const id = randomUUID();
    const res = await api.post('/v1/messages', token, { id, kidId, body, question });
    expect(res.status).toBe(201);
    return id;
  }

  /** A kid device sends a message; returns its id. */
  async function kidSend(device: { token: string }, body: string) {
    const id = randomUUID();
    const res = await api.post('/v1/device/messages', device.token, { id, body });
    expect(res.status).toBe(201);
    return id;
  }

  /** The device snapshot with its headers, so the ETag can be read. */
  async function state(token: string) {
    const res = await app.request('/v1/device/state', { headers: { authorization: `Bearer ${token}` } });
    const body = (await res.json()) as { unreadMessages?: number; stateVersion?: string };
    return { status: res.status, etag: res.headers.get('etag'), body };
  }

  beforeAll(async () => {
    await resetDatabase(db, pool);
    const [a, b] = await db
      .insert(families)
      .values([
        { name: 'Gallaghers', timezone: 'Australia/Sydney', parentCodeSecret: 'A'.repeat(32) },
        { name: 'Others', timezone: 'Australia/Perth', parentCodeSecret: 'B'.repeat(32) },
      ])
      .returning();
    familyA = a?.id ?? '';
    familyB = b?.id ?? '';
    // Dad is inserted first, then Mum, as the card's fixed inputs say.
    const [dadRow, mumRow] = await db
      .insert(parents)
      .values([
        { familyId: familyA, email: 'dad@example.com', displayName: 'Dad' },
        { familyId: familyA, email: 'mum@example.com', displayName: 'Mum' },
        { familyId: familyB, email: 'chris@example.com', displayName: 'Chris' },
      ])
      .returning();
    dadId = dadRow?.id ?? '';
    dad = await signIn(familyA, dadId, 'fcm-dad', 'Dad');
    mum = await signIn(familyA, mumRow?.id ?? '', 'fcm-mum', 'Mum');
    alexId = await addKid(familyA, 'Alex');
    samId = await addKid(familyA, 'Sam');
    otherKidId = await addKid(familyB, 'Kai');
    Object.assign(alexPhone, await addDevice(familyA, alexId, 'phone', 'Pixel 7'));
    Object.assign(alexPc, await addDevice(familyA, alexId, 'pc', 'Study PC'));
    // The card says Sam has no devices; criterion 16 needs a device whose kid has no parent messages.
    Object.assign(samTablet, await addDevice(familyA, samId, 'tablet', 'Sam Tablet'));
    Object.assign(otherDevice, await addDevice(familyB, otherKidId, 'phone', 'Kai Phone'));

    hub.add(alexPhone.id, phoneSocket.socket);
    hub.add(alexPc.id, pcSocket.socket);
  });

  beforeEach(async () => {
    sent.length = 0;
    phoneSocket.sent.length = 0;
    pcSocket.sent.length = 0;
    await db.delete(kidMessages);
    await db.delete(events);
  });

  afterAll(async () => {
    await pool.end();
  });

  it('12 — a question is answered from one device, both parents are pushed, and waiting shows it', async () => {
    const q = await parentSend(dad, alexId, 'Did you put the bins out?', true);
    const a1 = randomUUID();

    const answer = await api.post(`/v1/device/messages/${q}/answer`, alexPc.token, { id: a1, answer: 'yes' });
    expect(answer.status).toBe(201);
    expect(answer.body).toMatchObject({
      id: a1,
      sender: 'kid',
      body: 'Yes',
      answerTo: q,
      deviceName: 'Study PC',
      byName: null,
    });

    // The parents' view shows the answer on the question, and the question is read.
    const shown = await api.get(`/v1/messages?kidId=${alexId}`, mum);
    expect(shown.status).toBe(200);
    const question = shown.body.messages.find((m: { id: string }) => m.id === q);
    expect(question).toMatchObject({ question: true, answer: 'Yes' });
    expect(question.readAt).not.toBeNull();

    // Both parents hear the answer, with the question it answers.
    for (const token of ['fcm-dad', 'fcm-mum']) {
      const push = sentTo(token).find((m) => m.msg.type === 'kid_message');
      expect(push?.msg.data.payload).toMatchObject({
        messageId: a1,
        body: 'Yes',
        answerTo: { messageId: q, body: 'Did you put the bins out?' },
      });
    }

    // "Waiting for you" shows the answer and the question's body.
    const waiting = await api.get('/v1/waiting', mum);
    expect(waiting.status).toBe(200);
    const item = waiting.body.items.find((i: { id: string }) => i.id === a1);
    expect(item).toMatchObject({ body: 'Yes', answerToBody: 'Did you put the bins out?' });
  });

  it('13 — an answered question clashes with 409, the same answer is 200, and non-questions and other ids are 404', async () => {
    const q = await parentSend(dad, alexId, 'Did you put the bins out?', true);
    const a1 = randomUUID();
    expect((await api.post(`/v1/device/messages/${q}/answer`, alexPc.token, { id: a1, answer: 'yes' })).status).toBe(201);

    // The phone answers the same question with a different id: 409 with the stored answer.
    const clash = await api.post(`/v1/device/messages/${q}/answer`, alexPhone.token, { id: randomUUID(), answer: 'no' });
    expect(clash.status).toBe(409);
    expect(clash.body.error).toMatchObject({ code: 'conflict', message: 'Already answered', details: { answer: 'Yes' } });

    // The same answer id again is the same answer: 200.
    const again = await api.post(`/v1/device/messages/${q}/answer`, alexPhone.token, { id: a1, answer: 'yes' });
    expect(again.status).toBe(200);
    expect(again.body).toMatchObject({ id: a1, body: 'Yes', answerTo: q });

    // A message that is not a question.
    const plain = await parentSend(dad, alexId, 'Just a note');
    expect((await api.post(`/v1/device/messages/${plain}/answer`, alexPhone.token, { id: randomUUID(), answer: 'yes' })).status).toBe(404);

    // Another kid's question.
    const samQuestion = await parentSend(dad, samId, 'Bed made?', true);
    expect((await api.post(`/v1/device/messages/${samQuestion}/answer`, alexPhone.token, { id: randomUUID(), answer: 'yes' })).status).toBe(404);

    // An unknown id, and a bad answer.
    expect((await api.post(`/v1/device/messages/${randomUUID()}/answer`, alexPhone.token, { id: randomUUID(), answer: 'yes' })).status).toBe(404);
    expect((await api.post(`/v1/device/messages/${q}/answer`, alexPhone.token, { id: randomUUID(), answer: 'maybe' })).status).toBe(422);
  });

  it('14 — the conversation lists the kid’s messages from both devices and the parents’ messages, in pages', async () => {
    const phoneOne = await kidSend(alexPhone, 'Phone one');
    const pcOne = await kidSend(alexPc, 'PC one');
    const dadOne = await parentSend(dad, alexId, 'Dad one');
    const mumOne = await parentSend(mum, alexId, 'Mum one');
    const samOne = await kidSend(samTablet, 'Sam one');
    const otherOne = await kidSend(otherDevice, 'Other one');

    const res = await api.get('/v1/device/messages', alexPhone.token);
    expect(res.status).toBe(200);
    const messages = res.body.messages as Array<{
      id: string;
      sender: string;
      byName: string | null;
      deviceName: string | null;
      body: string;
      createdAt: string;
    }>;

    // Alex's own messages from both devices, and the parents' messages.
    expect(messages.find((m) => m.id === phoneOne)).toMatchObject({ sender: 'kid', deviceName: 'Pixel 7', byName: null });
    expect(messages.find((m) => m.id === pcOne)).toMatchObject({ sender: 'kid', deviceName: 'Study PC', byName: null });
    expect(messages.find((m) => m.id === dadOne)).toMatchObject({ sender: 'parent', deviceName: null, byName: 'Dad' });
    expect(messages.find((m) => m.id === mumOne)).toMatchObject({ sender: 'parent', deviceName: null, byName: 'Mum' });

    // Never Sam's or another family's.
    const ids = messages.map((m) => m.id);
    expect(ids).toHaveLength(4);
    expect(ids).not.toContain(samOne);
    expect(ids).not.toContain(otherOne);

    // Newest first.
    for (let i = 1; i < messages.length; i++) {
      expect(Date.parse(messages[i - 1]!.createdAt)).toBeGreaterThanOrEqual(Date.parse(messages[i]!.createdAt));
    }

    // limit=2 gives two and a nextBefore; the next page has the rest.
    const page1 = await api.get('/v1/device/messages?limit=2', alexPhone.token);
    expect(page1.body.messages).toHaveLength(2);
    expect(page1.body.nextBefore).toBe(page1.body.messages[1].id);
    const page2 = await api.get(`/v1/device/messages?limit=2&before=${page1.body.nextBefore}`, alexPhone.token);
    expect(page2.body.messages).toHaveLength(2);
    expect(page2.body.nextBefore).toBeNull();
    expect([...page1.body.messages, ...page2.body.messages].map((m: { id: string }) => m.id)).toEqual(ids);
  });

  it('15 — reading marks readAt once, skips other ids, and tells the other device only', async () => {
    const p1 = await parentSend(dad, alexId, 'Read me');
    const kidMessage = await kidSend(alexPhone, 'Kid message');
    const samMessage = await kidSend(samTablet, 'Sam message');
    phoneSocket.sent.length = 0;
    pcSocket.sent.length = 0;

    const read = await api.post('/v1/device/messages/read', alexPhone.token, { ids: [p1] });
    expect(read.status).toBe(204);

    const parents = await api.get(`/v1/messages?kidId=${alexId}`, dad);
    const firstReadAt = parents.body.messages.find((m: { id: string }) => m.id === p1).readAt;
    expect(firstReadAt).not.toBeNull();

    // The other device is told by WebSocket; the device that read is not.
    expect(changedFrames(pcSocket).length).toBeGreaterThan(0);
    expect(changedFrames(phoneSocket)).toHaveLength(0);

    // Reading it again does not move readAt and sends nothing.
    phoneSocket.sent.length = 0;
    pcSocket.sent.length = 0;
    const again = await api.post('/v1/device/messages/read', alexPhone.token, { ids: [p1] });
    expect(again.status).toBe(204);
    const after = await api.get(`/v1/messages?kidId=${alexId}`, dad);
    expect(after.body.messages.find((m: { id: string }) => m.id === p1).readAt).toBe(firstReadAt);
    expect(changedFrames(pcSocket)).toHaveLength(0);
    expect(changedFrames(phoneSocket)).toHaveLength(0);

    // A kid message id and another kid's id are skipped, and the call is still 204.
    phoneSocket.sent.length = 0;
    pcSocket.sent.length = 0;
    const skipped = await api.post('/v1/device/messages/read', alexPhone.token, { ids: [kidMessage, samMessage] });
    expect(skipped.status).toBe(204);
    const [kidRow] = await db.select().from(kidMessages).where(eq(kidMessages.id, kidMessage));
    expect(kidRow?.readAt).toBeNull();
    const [samRow] = await db.select().from(kidMessages).where(eq(kidMessages.id, samMessage));
    expect(samRow?.readAt).toBeNull();
    expect(changedFrames(pcSocket)).toHaveLength(0);
    expect(changedFrames(phoneSocket)).toHaveLength(0);
  });

  it('16 — the snapshot counts unread parent messages and its ETag changes when they are read', async () => {
    await parentSend(dad, alexId, 'First');
    await parentSend(dad, alexId, 'Second');

    const before = await state(alexPhone.token);
    expect(before.status).toBe(200);
    expect(before.body.unreadMessages).toBe(2);
    expect(before.etag).not.toBeNull();

    const ids = (await api.get('/v1/device/messages', alexPhone.token)).body.messages
      .filter((m: { sender: string }) => m.sender === 'parent')
      .map((m: { id: string }) => m.id);
    expect(ids).toHaveLength(2);
    expect((await api.post('/v1/device/messages/read', alexPhone.token, { ids })).status).toBe(204);

    const after = await state(alexPhone.token);
    expect(after.status).toBe(200);
    expect(after.body.unreadMessages).toBe(0);
    expect(after.etag).not.toBe(before.etag);

    // A device whose kid has no parent messages.
    const sam = await state(samTablet.token);
    expect(sam.status).toBe(200);
    expect(sam.body.unreadMessages).toBe(0);
  });

  it('17 — a kid may send 20 messages in 10 minutes, the 21st is 429, a repeat is 200, and old rows free it', async () => {
    const ids: string[] = [];
    for (let i = 0; i < 10; i++) {
      const id = randomUUID();
      const res = await api.post('/v1/device/messages', alexPhone.token, { id, body: `Phone ${i}` });
      expect(res.status).toBe(201);
      ids.push(id);
    }
    for (let i = 0; i < 10; i++) {
      const id = randomUUID();
      const res = await api.post('/v1/device/messages', alexPc.token, { id, body: `PC ${i}` });
      expect(res.status).toBe(201);
      ids.push(id);
    }
    const twentieth = ids[19]!;

    // The 21st is refused with the card's words.
    const refused = await api.post('/v1/device/messages', alexPhone.token, { id: randomUUID(), body: 'One too many' });
    expect(refused.status).toBe(429);
    expect(refused.body.error.message).toBe("That's a lot of messages. Try again in a few minutes.");

    // The 20th's id again is the same message: 200, not counted.
    const repeat = await api.post('/v1/device/messages', alexPc.token, { id: twentieth, body: 'PC 9 again' });
    expect(repeat.status).toBe(200);
    expect(repeat.body.body).toBe('PC 9');

    // Move the 20 rows back 11 minutes: the next message is inside the limit again.
    await db.execute(sql`update kid_messages set created_at = created_at - interval '11 minutes' where kid_id = ${alexId}`);
    expect((await api.post('/v1/device/messages', alexPhone.token, { id: randomUUID(), body: 'After the window' })).status).toBe(201);
  });

  it('18 — a kid message tells the other device by WebSocket and never the sender', async () => {
    phoneSocket.sent.length = 0;
    pcSocket.sent.length = 0;

    const res = await api.post('/v1/device/messages', alexPhone.token, { id: randomUUID(), body: 'From the phone' });
    expect(res.status).toBe(201);

    expect(changedFrames(pcSocket).length).toBeGreaterThan(0);
    // Docs/SPEC.md §10: a kid-send frame carries `messageId: null`. The type is what this checks.
    const pcFrames = pcSocket.sent.map((data) => JSON.parse(data) as Envelope);
    expect(pcFrames.some((envelope) => envelope.type === 'messages_changed')).toBe(true);
    expect(changedFrames(phoneSocket)).toHaveLength(0);
    expect(phoneSocket.sent).toHaveLength(0);
  });
});
