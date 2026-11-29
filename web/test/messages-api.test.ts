import { describe, expect, it, vi } from 'vitest';

const { get } = vi.hoisted(() => ({ get: vi.fn() }));

vi.mock('@/lib/auth', () => ({ api: { get, post: vi.fn(), put: vi.fn() } }));

import { fetchConversation } from '../src/lib/messages';

const KID = '00000000-0000-4000-8000-000000000001';

/** Two messages the way GET /v1/messages answers: newest first. */
const MESSAGES = [
  {
    id: '00000000-0000-4000-8000-0000000000a2',
    kidId: KID,
    kidName: 'Alex',
    sender: 'kid',
    byName: null,
    deviceId: '00000000-0000-4000-8000-0000000000d1',
    deviceName: 'Pixel 7',
    body: 'Hello?',
    presetId: null,
    question: false,
    answerTo: null,
    answer: null,
    createdAt: '2026-11-30T04:42:00Z',
    seenAt: null,
    seenByName: null,
    readAt: null,
  },
  {
    id: '00000000-0000-4000-8000-0000000000a1',
    kidId: KID,
    kidName: 'Alex',
    sender: 'kid',
    byName: null,
    deviceId: '00000000-0000-4000-8000-0000000000d1',
    deviceName: 'Pixel 7',
    body: 'Can you call me? Bus is late',
    presetId: null,
    question: false,
    answerTo: null,
    answer: null,
    createdAt: '2026-11-30T04:10:00Z',
    seenAt: null,
    seenByName: null,
    readAt: null,
  },
];

const GRANT_AFTER = {
  id: '00000000-0000-4000-8000-0000000000e2',
  kind: 'grant.added',
  at: '2026-11-30T04:31:00Z',
  kidId: KID,
  kidName: 'Alex',
  deviceId: '00000000-0000-4000-8000-0000000000d1',
  deviceName: 'Pixel 7',
  payload: { minutes: 15, pool: 'phone', byName: 'Mum' },
};

const GRANT_BEFORE = {
  id: '00000000-0000-4000-8000-0000000000e1',
  kind: 'grant.added',
  at: '2026-11-30T04:05:00Z',
  kidId: KID,
  kidName: 'Alex',
  deviceId: '00000000-0000-4000-8000-0000000000d1',
  deviceName: 'Pixel 7',
  payload: { minutes: 30, pool: 'screens', byName: 'Dad' },
};

function stub(grantEvents: unknown[]) {
  get.mockImplementation(async (path: string): Promise<unknown> => {
    if (path === `/v1/messages?kidId=${KID}&limit=100`) return { messages: MESSAGES, nextBefore: null };
    if (path === `/v1/events?kidId=${KID}&kind=grant.added&limit=50`) return { events: grantEvents, nextBefore: null };
    throw new Error(`unexpected path ${path}`);
  });
}

describe('fetchConversation', () => {
  it('returns the messages oldest first', async () => {
    stub([]);

    const view = await fetchConversation(KID);

    expect(view.messages.map((m) => m.body)).toEqual(['Can you call me? Bus is late', 'Hello?']);
  });

  it('turns a grant since the oldest message into one note', async () => {
    stub([GRANT_AFTER]);

    const view = await fetchConversation(KID);

    expect(view.notes).toEqual([{ id: GRANT_AFTER.id, at: '2026-11-30T04:31:00Z', text: 'Mum added 15m of Phone' }]);
  });

  it('leaves out a grant from before the oldest message', async () => {
    stub([GRANT_AFTER, GRANT_BEFORE]);

    const view = await fetchConversation(KID);

    expect(view.notes).toEqual([{ id: GRANT_AFTER.id, at: '2026-11-30T04:31:00Z', text: 'Mum added 15m of Phone' }]);
  });
});
