// Messages both ways end to end (docs/SPEC.md §12.13): one family, two parents, one kid with a phone and a PC, walked
// through the whole journey, checking every view after each step (Claude's cross review before rollout).
import { randomUUID } from 'node:crypto';
import { sql } from 'drizzle-orm';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { Envelope } from '@screentime/schemas';
import { createApp } from '../src/app.js';
import { signAccessToken } from '../src/auth/tokens.js';
import { createDb } from '../src/db/client.js';
import { devices, families, kidMessages, kids, parentSessions, parents, scheduleVersions } from '../src/db/schema.js';
import { hashDeviceToken, newDeviceToken } from '../src/devices/token.js';
import { LiveHub, type LiveSocket } from '../src/live/hub.js';
import type { Mailer } from '../src/mailer.js';
import type { PushMessage, Pusher } from '../src/push.js';
import { client, resetDatabase, TEST_SECRET, testConfig } from './helpers.js';

const url = process.env.TEST_DATABASE_URL;
const week = [1, 2, 3, 4, 5, 6, 7].map((weekday) => ({ weekday, screensMin: 120, phoneMin: 60, wake: '00:00', bedtime: '24:00' }));

function fakeSocket() {
  const sent: string[] = [];
  const socket: LiveSocket = { send: (d) => sent.push(d), close: () => {} };
  return { socket, sent };
}
const changed = (s: { sent: string[] }) =>
  s.sent.map((d) => JSON.parse(d) as Envelope).filter((e) => e.type === 'messages_changed');

describe.skipIf(!url)('journey: messages both ways', () => {
  const { db, pool } = createDb(url ?? '');
  const mailer: Mailer = { async sendSignInCode() {} };
  const pushed: PushMessage[] = [];
  const pusher: Pusher = { async send(m) { pushed.push(...m); return []; } };
  const hub = new LiveHub();
  const deps = { db, config: testConfig(url ?? ''), mailer, pusher, hub };
  const api = client(deps);
  const app = createApp(deps);
  let dad = '', mum = '', alexId = '';
  const phone = { id: '', token: '' }, pc = { id: '', token: '' };
  const phoneWs = fakeSocket(), pcWs = fakeSocket();
  const pushedTo = (t: string) => pushed.filter((m) => m.token === t);
  const reset = () => { pushed.length = 0; phoneWs.sent.length = 0; pcWs.sent.length = 0; };

  async function session(familyId: string, parentId: string, fcm: string) {
    const [s] = await db.insert(parentSessions).values({ familyId, parentId, refreshTokenHash: randomUUID(), client: 'android', clientLabel: fcm, fcmToken: fcm }).returning();
    return signAccessToken(TEST_SECRET, { sessionId: s!.id, parentId, familyId, roles: ['parent'] });
  }
  async function device(familyId: string, kidId: string, form: 'phone' | 'pc', name: string) {
    const token = newDeviceToken();
    const [d] = await db.insert(devices).values({ familyId, kidId, platform: form === 'pc' ? 'windows' : 'android', form, pool: form === 'phone' ? 'phone' : 'screens', name, tokenHash: hashDeviceToken(token) }).returning();
    return { id: d!.id, token };
  }
  async function snapshot(token: string) {
    const res = await app.request('/v1/device/state', { headers: { authorization: `Bearer ${token}` } });
    const body = (await res.json()) as { unreadMessages: number };
    return { etag: res.headers.get('etag'), unread: body.unreadMessages };
  }

  beforeAll(async () => {
    await resetDatabase(db, pool);
    const [f] = await db.insert(families).values({ name: 'G', timezone: 'Australia/Sydney', parentCodeSecret: 'A'.repeat(32) }).returning();
    const [d, m] = await db.insert(parents).values([
      { familyId: f!.id, email: 'dad@example.com', displayName: 'Dad' },
      { familyId: f!.id, email: 'mum@example.com', displayName: 'Mum' },
    ]).returning();
    dad = await session(f!.id, d!.id, 'fcm-dad');
    mum = await session(f!.id, m!.id, 'fcm-mum');
    const [k] = await db.insert(kids).values({ familyId: f!.id, name: 'Alex', avatarColor: '#0F766E' }).returning();
    alexId = k!.id;
    await db.insert(scheduleVersions).values({ familyId: f!.id, kidId: alexId, version: 1, days: week });
    Object.assign(phone, await device(f!.id, alexId, 'phone', 'Pixel 7'));
    Object.assign(pc, await device(f!.id, alexId, 'pc', 'Study PC'));
    hub.add(phone.id, phoneWs.socket);
    hub.add(pc.id, pcWs.socket);
  });
  afterAll(async () => { await pool.end(); });

  it('walks the whole journey, and every view agrees after each step', async () => {
    // 1. Alex writes from the phone.
    reset();
    const k1 = randomUUID();
    expect((await api.post('/v1/device/messages', phone.token, { id: k1, body: 'Can you pick me up?' })).status).toBe(201);
    expect(pushedTo('fcm-dad')).toHaveLength(1);
    expect(pushedTo('fcm-mum')).toHaveLength(1);
    expect(changed(phoneWs)).toHaveLength(0);
    expect(changed(pcWs)).toHaveLength(1);
    for (const t of [dad, mum]) {
      const w = await api.get('/v1/waiting', t);
      expect(w.body.items.map((i: { kind: string; id: string }) => `${i.kind}:${i.id}`)).toEqual([`kid_message:${k1}`]);
      const c = await api.get('/v1/conversations', t);
      expect(c.body.conversations).toMatchObject([{ kidId: alexId, unseen: 1, last: { id: k1, deviceName: 'Pixel 7' } }]);
    }
    const pcView1 = await api.get('/v1/device/messages', pc.token);
    expect(pcView1.body.messages.map((x: { id: string }) => x.id)).toEqual([k1]);

    // 2. Mum replies. Dad hears; Mum does not; both kid devices are told; waiting empties for Dad too.
    reset();
    const before = await snapshot(phone.token);
    const r1 = randomUUID();
    const sentReply = await api.post('/v1/messages', mum, { id: r1, kidId: alexId, body: 'On my way' });
    expect(sentReply.status).toBe(201);
    expect(pushedTo('fcm-mum')).toHaveLength(0);
    expect(pushedTo('fcm-dad')).toHaveLength(1);
    expect(changed(phoneWs).map((e) => (e.data as { messageId: string | null }).messageId)).toEqual([r1]);
    expect(changed(pcWs).map((e) => (e.data as { messageId: string | null }).messageId)).toEqual([r1]);
    expect((await api.get('/v1/waiting', dad)).body.items).toEqual([]);
    const after = await snapshot(phone.token);
    expect(after.unread).toBe(1);
    expect(after.etag).not.toBe(before.etag);
    const pcView2 = (await api.get('/v1/device/messages', pc.token)).body.messages;
    expect(pcView2[0]).toMatchObject({ id: r1, sender: 'parent', byName: 'Mum', deviceName: null, readAt: null });
    expect(pcView2[1]).toMatchObject({ id: k1, seenByName: 'Mum' });

    // 3. The PC shows it (read). The phone is told; the PC is not; the count drops on both snapshots.
    reset();
    expect((await api.post('/v1/device/messages/read', pc.token, { ids: [r1] })).status).toBe(204);
    expect(changed(pcWs)).toHaveLength(0);
    expect(changed(phoneWs)).toHaveLength(1);
    expect((await snapshot(phone.token)).unread).toBe(0);
    expect((await snapshot(pc.token)).unread).toBe(0);
    const dadConv = (await api.get('/v1/conversations', dad)).body.conversations[0];
    expect(dadConv).toMatchObject({ unseen: 0, last: { id: r1, byName: 'Mum' } });
    expect(dadConv.last.readAt).not.toBeNull();
    // Reading again does not move read_at, and tells nobody.
    const readAt = dadConv.last.readAt;
    reset();
    await api.post('/v1/device/messages/read', phone.token, { ids: [r1] });
    expect(changed(pcWs)).toHaveLength(0);
    expect((await api.get('/v1/conversations', dad)).body.conversations[0].last.readAt).toBe(readAt);

    // 4. Dad asks a question; the phone says Yes, then the PC says No and is told the stored answer.
    reset();
    const q = randomUUID();
    await api.post('/v1/messages', dad, { id: q, kidId: alexId, body: 'Did you feed the dog?', question: true });
    expect((await snapshot(pc.token)).unread).toBe(1);
    const yes = await api.post(`/v1/device/messages/${q}/answer`, phone.token, { id: randomUUID(), answer: 'yes' });
    expect(yes.status).toBe(201);
    const no = await api.post(`/v1/device/messages/${q}/answer`, pc.token, { id: randomUUID(), answer: 'no' });
    expect(no.status).toBe(409);
    expect(JSON.stringify(no.body)).toContain('Yes');
    expect((await snapshot(pc.token)).unread).toBe(0);
    const waiting = (await api.get('/v1/waiting', mum)).body.items;
    expect(waiting).toHaveLength(1);
    expect(waiting[0]).toMatchObject({ kind: 'kid_message', id: yes.body.id, answerToBody: 'Did you feed the dog?' });
    const dadMsgs = (await api.get(`/v1/messages?kidId=${alexId}`, dad)).body.messages;
    expect(dadMsgs.find((x: { id: string }) => x.id === q)).toMatchObject({ question: true, answer: 'Yes' });

    // 5. Dad opens the conversation: everything is seen, waiting empties, the kid devices are told.
    reset();
    expect((await api.post(`/v1/kids/${alexId}/messages/seen`, dad, undefined)).body).toEqual({ seen: 1 });
    expect((await api.get('/v1/waiting', mum)).body.items).toEqual([]);
    expect(changed(phoneWs)).toHaveLength(1);
    expect(changed(pcWs)).toHaveLength(1);
    expect((await api.post(`/v1/kids/${alexId}/messages/seen`, mum, undefined)).body).toEqual({ seen: 0 });

    // 6. History tells the story in order.
    const history = (await api.get(`/v1/events?kidId=${alexId}&limit=50`, mum)).body.events as { kind: string }[];
    // A reply writes no 'saw' line: the reply is the history.
    expect(history.map((e) => e.kind).reverse()).toEqual([
      'kid_message',
      'parent_message',
      'parent_message',
      'kid_message',
      'kid_message.seen',
    ]);
  });

  it('pages through 130 messages, with ties in one instant, without a gap or a repeat, on both ends', async () => {
    await db.delete(kidMessages);
    const at = new Date('2026-11-30T09:00:00Z');
    const rows = Array.from({ length: 130 }, (_, i) => ({ id: randomUUID(), i }));
    const [{ family_id: familyId }] = (await db.execute(sql`select family_id from devices where id = ${pc.id}`)).rows as { family_id: string }[];
    // 10 instants, 13 messages each: ties everywhere.
    await db.insert(kidMessages).values(rows.map((r) => ({
      id: r.id, familyId, kidId: alexId, deviceId: phone.id, body: `m${r.i}`,
      createdAt: new Date(at.getTime() + Math.floor(r.i / 13) * 1000),
    })));
    for (const [path, token] of [['/v1/device/messages', pc.token], [`/v1/messages?kidId=${alexId}`, dad]] as const) {
      const ids: string[] = [];
      let before: string | null = null;
      let pages = 0;
      do {
        const sep = path.includes('?') ? '&' : '?';
        const res = await api.get(`${path}${before ? `${sep}before=${before}` : ''}`, token);
        expect(res.status).toBe(200);
        ids.push(...res.body.messages.map((m: { id: string }) => m.id));
        before = res.body.nextBefore;
        pages++;
      } while (before && pages < 10);
      expect(pages).toBe(3);
      expect(new Set(ids).size).toBe(130);
      expect(ids).toHaveLength(130);
    }
  });

  it('the rate limit counts the phone and the PC together, answers included', async () => {
    await db.delete(kidMessages);
    for (let i = 0; i < 19; i++) {
      const d = i % 2 === 0 ? phone : pc;
      expect((await api.post('/v1/device/messages', d.token, { id: randomUUID(), body: `n${i}` })).status).toBe(201);
    }
    const q = randomUUID();
    await api.post('/v1/messages', dad, { id: q, kidId: alexId, body: 'Home by 6?', question: true });
    expect((await api.post(`/v1/device/messages/${q}/answer`, pc.token, { id: randomUUID(), answer: 'yes' })).status).toBe(201);
    const over = await api.post('/v1/device/messages', phone.token, { id: randomUUID(), body: 'one more' });
    expect(over.status).toBe(429);
  });
});
