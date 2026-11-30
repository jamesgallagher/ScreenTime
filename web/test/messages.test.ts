import { describe, expect, it } from 'vitest';
import {
  answerLine,
  canSend,
  type Conversation,
  conversationItems,
  dayHeading,
  lastLine,
  type Message,
  mergeNewest,
  metaLine,
  openingTab,
  parseInboxSearch,
  sortConversations,
  unseenKids,
  withOlder,
} from '../src/lib/messages';

const SYDNEY = 'Australia/Sydney';
const KID = '00000000-0000-4000-8000-000000000001';
// 30 Nov 2026, 4:00 pm in Sydney (UTC+11).
const NOW = new Date('2026-11-30T05:00:00Z');

function message(over: Partial<Message> = {}): Message {
  return {
    id: '00000000-0000-4000-8000-0000000000a1',
    kidId: KID,
    kidName: 'Alex',
    sender: 'kid',
    deviceId: '00000000-0000-4000-8000-0000000000d1',
    deviceName: 'Pixel 7',
    byName: null,
    body: 'Can you call me? Bus is late',
    presetId: null,
    question: false,
    answerTo: null,
    answer: null,
    createdAt: '2026-11-30T04:42:00Z',
    seenAt: null,
    seenByName: null,
    readAt: null,
    ...over,
  };
}

function parentMessage(over: Partial<Message> = {}): Message {
  return message({ sender: 'parent', deviceId: null, deviceName: null, byName: 'Dad', body: 'Calling now', ...over });
}

function conversation(kidId: string, createdAt: string, unseen: number): Conversation {
  return { kidId, kidName: kidId, kidKind: 'kid', last: message({ kidId, createdAt }), unseen };
}

describe('parseInboxSearch', () => {
  it('keeps a known tab and a kid id', () => {
    expect(parseInboxSearch({ tab: 'messages', kid: KID })).toEqual({ tab: 'messages', kid: KID });
  });

  it('drops an unknown tab and a kid that is not an id', () => {
    expect(parseInboxSearch({ tab: 'nope', kid: '../x' })).toEqual({});
  });
});

describe('openingTab', () => {
  it('takes the tab in the address first', () => {
    expect(openingTab({ tab: 'history' }, 2, 'messages')).toBe('history');
  });

  it('opens Messages for a kid in the address', () => {
    expect(openingTab({ kid: KID }, 0, 'history')).toBe('messages');
  });

  it('opens Messages while anything is unseen, over the last tab used', () => {
    expect(openingTab({}, 1, 'history')).toBe('messages');
  });

  it('opens the last tab used when nothing is unseen', () => {
    expect(openingTab({}, 0, 'history')).toBe('history');
  });

  it('opens Messages the first time', () => {
    expect(openingTab({}, 0, null)).toBe('messages');
  });
});

describe('canSend', () => {
  it('needs 1 to 160 characters after trimming', () => {
    expect(canSend('   ')).toBe(false);
    expect(canSend(' OK ')).toBe(true);
    expect(canSend('a'.repeat(160))).toBe(true);
    expect(canSend('a'.repeat(161))).toBe(false);
  });
});

describe('the conversation list', () => {
  it('puts the newest message first', () => {
    const list = sortConversations([
      conversation('a', '2026-11-30T01:00:00Z', 0),
      conversation('b', '2026-11-30T04:00:00Z', 0),
    ]);
    expect(list.map((c) => c.kidId)).toEqual(['b', 'a']);
  });

  it('counts kids, not messages, for the tab', () => {
    expect(unseenKids([conversation('a', '2026-11-30T01:00:00Z', 3), conversation('b', '2026-11-30T02:00:00Z', 0)])).toBe(1);
  });
});

describe('lastLine', () => {
  it("shows a kid's words as they are", () => {
    expect(lastLine(message())).toBe('Can you call me? Bus is late');
  });

  it('names the parent and says Seen once read', () => {
    expect(lastLine(parentMessage({ readAt: '2026-11-30T04:44:00Z' }))).toBe('Dad: Calling now · Seen');
    expect(lastLine(parentMessage())).toBe('Dad: Calling now');
  });

  it('says a question was asked', () => {
    expect(lastLine(parentMessage({ byName: 'Mum', body: 'Did you put the bins out?', question: true }))).toBe(
      'Mum asked: Did you put the bins out?',
    );
  });
});

describe('metaLine', () => {
  it("gives a kid's time and device", () => {
    expect(metaLine(message(), 'Dad', SYDNEY)).toBe('3:42 pm · Pixel 7');
  });

  it('marks a preset', () => {
    expect(metaLine(message({ presetId: '00000000-0000-4000-8000-0000000000f1' }), 'Dad', SYDNEY)).toBe(
      '3:42 pm · Pixel 7 · from a preset',
    );
  });

  it('calls your own message You, with the time it was seen', () => {
    const m = parentMessage({ createdAt: '2026-11-30T04:44:00Z', readAt: '2026-11-30T04:45:00Z' });
    expect(metaLine(m, 'Dad', SYDNEY)).toBe('You · 3:44 pm · Seen 3:45 pm');
  });

  it("names the other parent, with nothing before it is seen", () => {
    expect(metaLine(parentMessage({ byName: 'Mum', createdAt: '2026-11-30T04:12:00Z' }), 'Dad', SYDNEY)).toBe('Mum · 3:12 pm');
  });
});

describe('answerLine', () => {
  it('says what the kid answered', () => {
    expect(answerLine(parentMessage({ question: true, answer: 'Yes' }), 'Alex')).toBe('Alex said Yes');
  });

  it('is empty while the question is open, and for a plain message', () => {
    expect(answerLine(parentMessage({ question: true }), 'Alex')).toBeNull();
    expect(answerLine(parentMessage({ answer: 'Yes' }), 'Alex')).toBeNull();
  });
});

describe('dayHeading', () => {
  it('says Today and Yesterday in the family time zone', () => {
    expect(dayHeading('2026-11-29T14:30:00Z', NOW, SYDNEY)).toBe('Today'); // 1:30 am on the 30th in Sydney
    expect(dayHeading('2026-11-29T12:00:00Z', NOW, SYDNEY)).toBe('Yesterday'); // 11 pm on the 29th
  });

  it('gives the weekday and date before that', () => {
    expect(dayHeading('2026-11-23T01:00:00Z', NOW, SYDNEY)).toBe('Mon 23 Nov');
  });
});

describe('conversationItems', () => {
  it('puts a heading before each day and the grants between the messages', () => {
    const items = conversationItems(
      {
        messages: [
          message({ id: 'm2', createdAt: '2026-11-30T04:42:00Z' }),
          message({ id: 'm1', createdAt: '2026-11-29T09:00:00Z', body: 'Can I have more time?' }),
        ],
        notes: [{ id: 'g1', at: '2026-11-30T04:31:00Z', text: 'Mum added 15m of Phone' }],
        olderBefore: null,
      },
      NOW,
      SYDNEY,
    );
    expect(items.map((i) => (i.type === 'day' ? i.text : i.type === 'note' ? i.note.id : i.message.id))).toEqual([
      'Yesterday',
      'm1',
      'Today',
      'g1',
      'm2',
    ]);
  });

  it('is empty for an empty conversation', () => {
    expect(conversationItems({ messages: [], notes: [], olderBefore: null }, NOW, SYDNEY)).toEqual([]);
  });
});

describe('Show older', () => {
  const at = (id: string, createdAt: string) => message({ id, createdAt });
  const o1 = at('o1', '2026-11-29T01:00:00Z');
  const o2 = at('o2', '2026-11-29T02:00:00Z');
  const a = at('a', '2026-11-30T04:00:00Z');
  const b = at('b', '2026-11-30T04:10:00Z');
  const c = at('c', '2026-11-30T04:20:00Z');

  it('a refresh keeps the older messages Show older loaded, and their cursor', () => {
    const shown = { messages: [o1, o2, a, b], notes: [], olderBefore: 'o1' };
    // The newest page slid on by one: c came in, a dropped off its bottom.
    const newest = { messages: [b, c], notes: [], olderBefore: 'b' };
    const merged = mergeNewest(shown, newest);
    expect(merged.messages.map((m) => m.id)).toEqual(['o1', 'o2', 'a', 'b', 'c']);
    expect(merged.olderBefore).toBe('o1');
  });

  it('with nothing older shown, a refresh is just the newest page', () => {
    const newest = { messages: [b], notes: [], olderBefore: 'b' };
    expect(mergeNewest(null, newest)).toBe(newest);
    expect(mergeNewest({ messages: [b], notes: [], olderBefore: 'b' }, newest)).toBe(newest);
  });

  it('puts the page above, without repeats, and takes its cursor', () => {
    const view = withOlder({ messages: [b], notes: [], olderBefore: 'b' }, { messages: [o1, b], notes: [], olderBefore: null });
    expect(view.messages.map((m) => m.id)).toEqual(['o1', 'b']);
    expect(view.olderBefore).toBeNull();
  });
});
