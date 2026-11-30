import { randomUUID } from 'node:crypto';
import { eq } from 'drizzle-orm';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import type { Envelope } from '@screentime/schemas';
import { signAccessToken } from '../src/auth/tokens.js';
import { createDb } from '../src/db/client.js';
import {
  devices,
  events,
  families,
  kidMessages,
  kids,
  notificationPrefs,
  parentSessions,
  parents,
  replyPresets,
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

const SIX_REPLIES = ['OK', 'Calling now', 'On my way', "Dinner's ready", 'Time to wrap up', 'Love you'];

/** A socket that records what it was sent (the live tests' fakeSocket). */
function fakeSocket() {
  const sent: string[] = [];
  const closed: number[] = [];
  const socket: LiveSocket = {
    send: (data) => sent.push(data),
    close: (code) => closed.push(code ?? 0),
  };
  return { socket, sent, closed };
}

describe.skipIf(!url)('messages both ways (CARD-076 criteria 3 to 11 and 19)', () => {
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
  const api = client({ db, config: testConfig(url ?? ''), mailer, pusher, hub });

  const sentTo = (token: string) => sent.filter((m) => m.token === token);
  const pushesOfType = (type: string) => sent.filter((m) => m.msg.type === type);
  const framesOfType = (frames: string[], type: string) =>
    frames.map((frame) => JSON.parse(frame) as Envelope).filter((envelope) => envelope.type === type);

  let familyA = '';
  let familyB = '';
  let dadId = '';
  let mumId = '';
  let dad = '';
  let mum = '';
  let bea = '';
  let alexId = '';
  let samId = '';
  let familyBKidId = '';
  const alexPhone = { id: '', token: '' };
  const alexPc = { id: '', token: '' };
  const phoneFcm = 'fcm-alex-phone';
  const phoneSocket = fakeSocket();
  const pcSocket = fakeSocket();

  async function signIn(familyId: string, parentId: string, fcmToken: string) {
    const [session] = await db
      .insert(parentSessions)
      .values({ familyId, parentId, refreshTokenHash: randomUUID(), client: 'android', clientLabel: 'Pixel', fcmToken })
      .returning();
    if (!session) throw new Error('no session');
    return signAccessToken(TEST_SECRET, { sessionId: session.id, parentId, familyId, roles: ['parent'] });
  }

  async function addKid(familyId: string, name: string, kind = 'kid') {
    const [kid] = await db.insert(kids).values({ familyId, name, avatarColor: '#0F766E', kind }).returning();
    if (!kid) throw new Error('no kid');
    await db.insert(scheduleVersions).values({ familyId, kidId: kid.id, version: 1, days: flatWeek });
    return kid.id;
  }

  async function addDevice(
    familyId: string,
    kidId: string,
    form: 'phone' | 'pc',
    name: string,
    fcmToken: string | null = null,
  ) {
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
        fcmToken,
      })
      .returning();
    if (!device) throw new Error('no device');
    return { id: device.id, token };
  }

  /** The kid device sends a message; returns its id. */
  async function sendKid(device: { token: string }, body: string) {
    const id = randomUUID();
    const res = await api.post('/v1/device/messages', device.token, { id, body });
    expect(res.status).toBe(201);
    return id;
  }

  /** A parent sends a message; returns its id. */
  async function sendParent(token: string, kidId: string, body: string, question = false) {
    const id = randomUUID();
    const res = await api.post('/v1/messages', token, { id, kidId, body, question });
    expect(res.status).toBe(201);
    return id;
  }

  function clearRecordings() {
    sent.length = 0;
    phoneSocket.sent.length = 0;
    pcSocket.sent.length = 0;
  }

  beforeAll(async () => {
    await resetDatabase(db, pool);
    const [a, b] = await db
      .insert(families)
      .values([
        { name: 'Gallaghers', timezone: 'Australia/Sydney', parentCodeSecret: 'G'.repeat(32) },
        { name: 'Others', timezone: 'Australia/Perth', parentCodeSecret: 'B'.repeat(32) },
      ])
      .returning();
    familyA = a?.id ?? '';
    familyB = b?.id ?? '';

    // Dad is inserted first, as the card fixes.
    const [dadRow, mumRow, beaRow] = await db
      .insert(parents)
      .values([
        { familyId: familyA, email: 'dad@example.com', displayName: 'Dad' },
        { familyId: familyA, email: 'mum@example.com', displayName: 'Mum' },
        { familyId: familyB, email: 'bea@example.com', displayName: 'Bea' },
      ])
      .returning();
    dadId = dadRow?.id ?? '';
    mumId = mumRow?.id ?? '';
    mum = await signIn(familyA, mumId, 'fcm-mum');
    dad = await signIn(familyA, dadId, 'fcm-dad');
    bea = await signIn(familyB, beaRow?.id ?? '', 'fcm-bea');

    await db
      .insert(replyPresets)
      .values(SIX_REPLIES.map((text, sort) => ({ familyId: familyA, text, sort })));
    await db
      .insert(replyPresets)
      .values([
        { familyId: familyB, text: 'Hi', sort: 0 },
        { familyId: familyB, text: 'OK', sort: 1 },
      ]);

    alexId = await addKid(familyA, 'Alex');
    samId = await addKid(familyA, 'Sam');
    familyBKidId = await addKid(familyB, 'Bea Kid');
    Object.assign(alexPhone, await addDevice(familyA, alexId, 'phone', 'Pixel 7', phoneFcm));
    Object.assign(alexPc, await addDevice(familyA, alexId, 'pc', 'Study PC'));

    hub.add(alexPhone.id, phoneSocket.socket);
    hub.add(alexPc.id, pcSocket.socket);
  });

  beforeEach(async () => {
    clearRecordings();
    await db.delete(kidMessages);
    await db.delete(events);
    await db.delete(notificationPrefs);
  });

  afterAll(async () => {
    await pool.end();
  });

  it('3. Parent sends: 201 with the trimmed body, sender parent, byName Dad and no device; the same id again is 200 with no second event or push', async () => {
    const id = randomUUID();
    const res = await api.post('/v1/messages', dad, { id, kidId: alexId, body: '  Calling now  ' });
    expect(res.status).toBe(201);
    expect(res.body).toMatchObject({
      id,
      kidId: alexId,
      kidName: 'Alex',
      sender: 'parent',
      byName: 'Dad',
      body: 'Calling now',
      deviceId: null,
      deviceName: null,
      question: false,
      readAt: null,
    });

    clearRecordings();
    const again = await api.post('/v1/messages', dad, { id, kidId: alexId, body: 'Calling now' });
    expect(again.status).toBe(200);
    // The whole repeated message is the same row, not just its id and body.
    expect(again.body).toEqual(res.body);
    expect(sent).toHaveLength(0);
    expect(phoneSocket.sent).toHaveLength(0);
    expect(pcSocket.sent).toHaveLength(0);

    const parentEvents = (await db.select().from(events).where(eq(events.kind, 'parent_message'))).filter(
      (event) => (event.payload as { messageId?: string }).messageId === id,
    );
    expect(parentEvents).toHaveLength(1);
  });

  it('4. Parent send errors: empty after trimming 422, 161 characters 422, archived kid 404, another family 404, no sign-in 401', async () => {
    expect((await api.post('/v1/messages', dad, { id: randomUUID(), kidId: alexId, body: '   ' })).status).toBe(422);
    expect((await api.post('/v1/messages', dad, { id: randomUUID(), kidId: alexId, body: 'x'.repeat(161) })).status).toBe(422);

    const [throwaway] = await db
      .insert(kids)
      .values({ familyId: familyA, name: 'Throwaway', avatarColor: '#0F766E' })
      .returning();
    if (!throwaway) throw new Error('no throwaway kid');
    expect((await api.del(`/v1/kids/${throwaway.id}`, mum)).status).toBe(204);
    expect((await api.post('/v1/messages', dad, { id: randomUUID(), kidId: throwaway.id, body: 'Hi' })).status).toBe(404);

    expect((await api.post('/v1/messages', dad, { id: randomUUID(), kidId: familyBKidId, body: 'Hi' })).status).toBe(404);
    expect((await api.post('/v1/messages', null, { id: randomUUID(), kidId: alexId, body: 'Hi' })).status).toBe(401);
  });

  it('5. Pushes for a parent send: one parent_message to Mum and none to Dad, messages_changed by socket to the phone and the PC, and by high 24 h FCM to the phone only', async () => {
    clearRecordings();
    const id = randomUUID();
    const res = await api.post('/v1/messages', dad, { id, kidId: alexId, body: 'Calling now' });
    expect(res.status).toBe(201);

    const parentPushes = pushesOfType('parent_message');
    expect(parentPushes).toHaveLength(1);
    expect(parentPushes[0]?.token).toBe('fcm-mum');
    expect(parentPushes[0]?.msg).toMatchObject({
      type: 'parent_message',
      data: {
        payload: { messageId: id, kidId: alexId, body: 'Calling now', question: false, byName: 'Dad' },
      },
    });
    expect(sentTo('fcm-dad').filter((m) => m.msg.type === 'parent_message')).toHaveLength(0);

    const phoneFrames = framesOfType(phoneSocket.sent, 'messages_changed');
    expect(phoneFrames).toHaveLength(1);
    expect(phoneFrames[0]?.data).toMatchObject({ messageId: id });
    const pcFrames = framesOfType(pcSocket.sent, 'messages_changed');
    expect(pcFrames).toHaveLength(1);
    expect(pcFrames[0]?.data).toMatchObject({ messageId: id });

    const fcmChanges = pushesOfType('messages_changed');
    expect(fcmChanges).toHaveLength(1);
    expect(fcmChanges[0]).toMatchObject({
      token: phoneFcm,
      high: true,
      ttlSec: 86400,
      msg: { type: 'messages_changed', data: { messageId: id } },
    });
  });

  it('6. Mum can mute it: with her parent_message switch off nobody gets a parent_message push, and the event is still in /v1/events', async () => {
    await db.insert(notificationPrefs).values({ familyId: familyA, parentId: mumId, kind: 'parent_message', enabled: false });
    clearRecordings();
    const id = randomUUID();
    const res = await api.post('/v1/messages', dad, { id, kidId: alexId, body: 'Calling now' });
    expect(res.status).toBe(201);

    // The mute is the `parent_message` notification (SPEC §13); the kid's `messages_changed`
    // sync signal is not a notification and is covered by criterion 5.
    expect(pushesOfType('parent_message')).toHaveLength(0);

    const listed = await api.get('/v1/events?kind=parent_message', dad);
    expect(listed.status).toBe(200);
    expect(listed.body.events.some((event: { payload: { messageId?: string } }) => event.payload.messageId === id)).toBe(true);
  });

  it('7. Reply marks seen: after two kid messages Dad’s reply sets seenAt and seenByName Dad on both; the reply is the history, so no kid_message.seen events (changed after the cross review)', async () => {
    await sendKid(alexPhone, 'Can you call me? Bus is late');
    await sendKid(alexPhone, 'Hello?');
    const replyId = await sendParent(dad, alexId, 'Calling now');
    expect(replyId).toBeTruthy();

    const list = await api.get(`/v1/messages?kidId=${alexId}`, mum);
    expect(list.status).toBe(200);
    const kidMessagesList = list.body.messages.filter((m: { sender: string }) => m.sender === 'kid');
    expect(kidMessagesList).toHaveLength(2);
    for (const message of kidMessagesList) {
      expect(message.seenAt).not.toBeNull();
      expect(message.seenByName).toBe('Dad');
    }

    const seenEvents = await db.select().from(events).where(eq(events.kind, 'kid_message.seen'));
    expect(seenEvents).toHaveLength(0);
  });

  it('8. Seen route: Mum marks two → { seen: 2 }, again → { seen: 0 } with no new event, Sam → { seen: 0 }, another family → 404', async () => {
    await sendKid(alexPhone, 'One');
    await sendKid(alexPhone, 'Two');

    clearRecordings();
    const first = await api.post(`/v1/kids/${alexId}/messages/seen`, mum);
    expect(first.status).toBe(200);
    expect(first.body).toEqual({ seen: 2 });
    const eventsAfterFirst = await db.select().from(events).where(eq(events.kind, 'kid_message.seen'));
    expect(eventsAfterFirst).toHaveLength(2);

    // The kid's devices are told by WebSocket that messages changed, with no messageId.
    const phoneAfterSeen = framesOfType(phoneSocket.sent, 'messages_changed');
    expect(phoneAfterSeen).toHaveLength(1);
    expect(phoneAfterSeen[0]?.data).toMatchObject({ messageId: null });
    const pcAfterSeen = framesOfType(pcSocket.sent, 'messages_changed');
    expect(pcAfterSeen).toHaveLength(1);
    expect(pcAfterSeen[0]?.data).toMatchObject({ messageId: null });
    expect(pushesOfType('messages_changed')).toHaveLength(0);

    const again = await api.post(`/v1/kids/${alexId}/messages/seen`, mum);
    expect(again.status).toBe(200);
    expect(again.body).toEqual({ seen: 0 });
    const eventsAfterAgain = await db.select().from(events).where(eq(events.kind, 'kid_message.seen'));
    expect(eventsAfterAgain).toHaveLength(2);

    const sam = await api.post(`/v1/kids/${samId}/messages/seen`, mum);
    expect(sam.status).toBe(200);
    expect(sam.body).toEqual({ seen: 0 });

    expect((await api.post(`/v1/kids/${familyBKidId}/messages/seen`, mum)).status).toBe(404);
  });

  it('9. Got it marks them all: POST /v1/messages/{first}/seen marks both unseen kid messages and writes two events', async () => {
    const firstId = await sendKid(alexPhone, 'First');
    await sendKid(alexPhone, 'Second');

    clearRecordings();
    const res = await api.post(`/v1/messages/${firstId}/seen`, mum);
    expect(res.status).toBe(200);

    // The kid's devices are told by WebSocket that messages changed, with no messageId.
    const phoneAfterSeen = framesOfType(phoneSocket.sent, 'messages_changed');
    expect(phoneAfterSeen).toHaveLength(1);
    expect(phoneAfterSeen[0]?.data).toMatchObject({ messageId: null });
    const pcAfterSeen = framesOfType(pcSocket.sent, 'messages_changed');
    expect(pcAfterSeen).toHaveLength(1);
    expect(pcAfterSeen[0]?.data).toMatchObject({ messageId: null });
    expect(pushesOfType('messages_changed')).toHaveLength(0);

    const list = await api.get(`/v1/messages?kidId=${alexId}`, mum);
    const kidMessagesList = list.body.messages.filter((m: { sender: string }) => m.sender === 'kid');
    expect(kidMessagesList).toHaveLength(2);
    for (const message of kidMessagesList) {
      expect(message.seenAt).not.toBeNull();
      expect(message.seenByName).toBe('Mum');
    }

    const seenEvents = await db.select().from(events).where(eq(events.kind, 'kid_message.seen'));
    expect(seenEvents).toHaveLength(2);
  });

  it('10. Conversations: one row for Alex with last Calling now and unseen 0, then unseen 1; an archived kid is not listed and a shared device is listed as shared', async () => {
    await sendKid(alexPhone, 'Can you call me? Bus is late');
    await sendKid(alexPhone, 'Hello?');
    const replyId = await sendParent(dad, alexId, 'Calling now');

    const list = await api.get('/v1/conversations', mum);
    expect(list.status).toBe(200);
    expect(list.body.conversations).toHaveLength(1);
    expect(list.body.conversations[0]).toMatchObject({
      kidId: alexId,
      kidName: 'Alex',
      kidKind: 'kid',
      unseen: 0,
    });
    expect(list.body.conversations[0].last.id).toBe(replyId);
    expect(list.body.conversations[0].last.body).toBe('Calling now');

    const extraId = await sendKid(alexPhone, 'Still there?');
    const afterExtra = await api.get('/v1/conversations', mum);
    const alexRow = afterExtra.body.conversations.find((c: { kidId: string }) => c.kidId === alexId);
    expect(alexRow.unseen).toBe(1);
    expect(alexRow.last.id).toBe(extraId);
    expect(alexRow.last.body).toBe('Still there?');

    const [archived] = await db
      .insert(kids)
      .values({ familyId: familyA, name: 'Archived Kid', avatarColor: '#0F766E' })
      .returning();
    if (!archived) throw new Error('no archived kid');
    await sendParent(dad, archived.id, 'Bye');
    expect((await api.del(`/v1/kids/${archived.id}`, mum)).status).toBe(204);
    const afterArchive = await api.get('/v1/conversations', mum);
    expect(afterArchive.body.conversations.some((c: { kidId: string }) => c.kidId === archived.id)).toBe(false);

    const sharedId = await addKid(familyA, 'Kitchen PC', 'shared');
    const sharedDevice = await addDevice(familyA, sharedId, 'pc', 'Kitchen PC');
    await db.insert(kidMessages).values({
      id: randomUUID(),
      familyId: familyA,
      kidId: sharedId,
      deviceId: sharedDevice.id,
      body: 'Hi from the kitchen',
    });
    const withShared = await api.get('/v1/conversations', mum);
    const sharedRow = withShared.body.conversations.find((c: { kidId: string }) => c.kidId === sharedId);
    expect(sharedRow).toMatchObject({ kidId: sharedId, kidName: 'Kitchen PC', kidKind: 'shared' });
    expect(sharedRow.last.body).toBe('Hi from the kitchen');
  });

  it('11. Ordering: messages at fixed created_at times come out newest first, and conversations order two kids by their newest message', async () => {
    const ids = [randomUUID(), randomUUID(), randomUUID()];
    const rows = [
      { id: ids[0] ?? '', body: 'first', createdAt: new Date('2026-11-30T04:10:00Z') },
      { id: ids[1] ?? '', body: 'second', createdAt: new Date('2026-11-30T04:12:00Z') },
      { id: ids[2] ?? '', body: 'third', createdAt: new Date('2026-11-30T04:42:00Z') },
    ];
    for (const row of rows) {
      await db.insert(kidMessages).values({
        id: row.id,
        familyId: familyA,
        kidId: alexId,
        deviceId: alexPhone.id,
        body: row.body,
        createdAt: row.createdAt,
      });
    }

    const list = await api.get(`/v1/messages?kidId=${alexId}`, mum);
    expect(list.status).toBe(200);
    expect(list.body.messages.map((m: { id: string }) => m.id)).toEqual([ids[2], ids[1], ids[0]]);
    expect(list.body.messages.map((m: { body: string }) => m.body)).toEqual(['third', 'second', 'first']);

    const roryId = await addKid(familyA, 'Rory');
    const roryDevice = await addDevice(familyA, roryId, 'pc', 'Rory PC');
    await db.insert(kidMessages).values({
      id: randomUUID(),
      familyId: familyA,
      kidId: roryId,
      deviceId: roryDevice.id,
      body: 'rory message',
      createdAt: new Date('2026-11-30T04:20:00Z'),
    });

    const conversations = await api.get('/v1/conversations', mum);
    expect(conversations.status).toBe(200);
    expect(conversations.body.conversations.map((c: { kidId: string }) => c.kidId)).toEqual([alexId, roryId]);
    expect(conversations.body.conversations[0].last.body).toBe('third');
    expect(conversations.body.conversations[1].last.body).toBe('rory message');
  });

  it('conversations take each kid’s newest message by time, not the last one written, and only one row per kid', async () => {
    // Written newest first, so the last row inserted is the oldest one.
    const rows = [
      { body: 'newest', createdAt: new Date('2026-11-30T04:42:00Z') },
      { body: 'middle', createdAt: new Date('2026-11-30T04:12:00Z') },
      { body: 'oldest', createdAt: new Date('2026-11-30T04:10:00Z') },
    ];
    for (const row of rows) {
      await db.insert(kidMessages).values({
        id: randomUUID(),
        familyId: familyA,
        kidId: alexId,
        deviceId: alexPhone.id,
        body: row.body,
        createdAt: row.createdAt,
      });
    }
    const conversations = await api.get('/v1/conversations', mum);
    expect(conversations.status).toBe(200);
    expect(conversations.body.conversations).toHaveLength(1);
    expect(conversations.body.conversations[0].last.body).toBe('newest');
    expect(conversations.body.conversations[0].unseen).toBe(3);
  });

  it('19. Reply presets: the six in order, 11 entries 422, an empty entry 422, PUT two then GET returns them, and the other family is unchanged', async () => {
    const initial = await api.get('/v1/family/reply-presets', dad);
    expect(initial.status).toBe(200);
    expect(initial.body.map((preset: { text: string }) => preset.text)).toEqual(SIX_REPLIES);

    const otherBefore = await api.get('/v1/family/reply-presets', bea);
    expect(otherBefore.status).toBe(200);

    const eleven = Array.from({ length: 11 }, (_, index) => ({ text: `Reply ${index + 1}` }));
    expect((await api.put('/v1/family/reply-presets', dad, { presets: eleven })).status).toBe(422);
    expect(
      (
        await api.put('/v1/family/reply-presets', dad, {
          presets: [{ text: 'OK' }, { text: '   ' }],
        })
      ).status,
    ).toBe(422);

    const put = await api.put('/v1/family/reply-presets', dad, {
      presets: [{ text: 'OK' }, { text: 'Be home by 6' }],
    });
    expect(put.status).toBe(200);
    expect(put.body.map((preset: { text: string }) => preset.text)).toEqual(['OK', 'Be home by 6']);

    const after = await api.get('/v1/family/reply-presets', mum);
    expect(after.body.map((preset: { text: string }) => preset.text)).toEqual(['OK', 'Be home by 6']);

    const otherAfter = await api.get('/v1/family/reply-presets', bea);
    expect(otherAfter.body).toEqual(otherBefore.body);
  });
});
