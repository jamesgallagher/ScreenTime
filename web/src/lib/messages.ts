/**
 * Messages both ways (docs/SPEC.md §12.13, Q45): one conversation per kid or shared device, shared by every parent.
 * Kids write from any of their devices, locked or not; parents reply, start a message or ask a Yes / No question.
 */
import type { EventPage, Kid, KidKind, KidMessage, MessagePreset } from '@screentime/schemas';
import { api } from '@/lib/auth';
import { formatTimeOfDay } from '@/lib/format';

// ---- The seam: the Message and Conversation types and the routes of §9 (GET /v1/conversations, GET and POST
// /v1/messages, POST /v1/kids/{kidId}/messages/seen, GET / PUT /v1/family/reply-presets). Until the server has them,
// a fake answers: it reads the family's real kids and their real messages, keeps what a parent sends in memory
// (nothing is written to the server) and adds a short example conversation for the first kid. The card moves the
// types to @screentime/schemas and swaps every fake function for its call. ----

export type MessageSender = 'kid' | 'parent';

export interface Message {
  id: string;
  kidId: string;
  kidName: string;
  sender: MessageSender;
  /** The kid's device; null for a parent's message. */
  deviceId: string | null;
  deviceName: string | null;
  /** The parent who wrote it; null for a kid's message. */
  byName: string | null;
  body: string;
  presetId: string | null;
  /** A parent's Yes / No question. */
  question: boolean;
  /** The question a kid's message answers ("Yes" or "No"). */
  answerTo: string | null;
  /** On a question: the kid's answer ("Yes" or "No"), or null while open. */
  answer: string | null;
  createdAt: string;
  /** A kid message: when a parent saw it. */
  seenAt: string | null;
  seenByName: string | null;
  /** A parent message: when one of the kid's devices showed it. */
  readAt: string | null;
}

export interface Conversation {
  kidId: string;
  kidName: string;
  kidKind: KidKind;
  last: Message;
  /** The kid's messages no parent has seen yet. */
  unseen: number;
}

export interface MessageSend {
  id: string;
  kidId: string;
  body: string;
  question: boolean;
}

/** A grant or lock-now shown between the messages (from the events). */
export interface ConversationNote {
  id: string;
  at: string;
  text: string;
}

/** One kid's conversation, oldest first, with the grants of the same days. */
export interface ConversationView {
  messages: Message[];
  notes: ConversationNote[];
}

/** GET /v1/conversations. */
export async function fetchConversations(): Promise<Conversation[]> {
  const store = await fakeStore();
  return fakeConversations(store);
}

/** GET /v1/messages?kidId=, oldest first, plus the kid's grants since the oldest message. */
export async function fetchConversation(kidId: string): Promise<ConversationView> {
  const store = await fakeStore();
  const messages = store.messages.filter((m) => m.kidId === kidId).sort(byTime);
  const oldest = messages[0]?.createdAt;
  const notes: ConversationNote[] = [];
  if (oldest) {
    try {
      const page = await api.get<EventPage>(`/v1/events?kidId=${kidId}&kind=grant.added&limit=50`);
      for (const e of page.events) {
        if (e.at < oldest) continue;
        notes.push({ id: e.id, at: e.at, text: grantText(e.payload) });
      }
    } catch {
      // The grants are a nicety; the conversation shows without them.
    }
  }
  return { messages, notes: notes.sort((a, b) => a.at.localeCompare(b.at)) };
}

/** POST /v1/messages. Also marks the kid's unseen messages seen. */
export async function sendMessage(send: MessageSend): Promise<Message> {
  const store = await fakeStore();
  const kid = store.kids.find((k) => k.id === send.kidId);
  const message: Message = {
    id: send.id,
    kidId: send.kidId,
    kidName: kid?.name ?? 'Kid',
    sender: 'parent',
    deviceId: null,
    deviceName: null,
    byName: store.me,
    body: send.body.trim(),
    presetId: null,
    question: send.question,
    answerTo: null,
    answer: null,
    createdAt: new Date().toISOString(),
    seenAt: null,
    seenByName: null,
    readAt: null,
  };
  store.messages.push(message);
  markSeenIn(store, send.kidId);
  return message;
}

/** POST /v1/kids/{kidId}/messages/seen: every unseen message of the kid, for the whole family. */
export async function markKidSeen(kidId: string): Promise<number> {
  const store = await fakeStore();
  return markSeenIn(store, kidId);
}

/** GET /v1/family/reply-presets. */
export async function fetchReplyPresets(): Promise<MessagePreset[]> {
  const store = await fakeStore();
  return store.replyPresets.map((p) => ({ ...p }));
}

/** PUT /v1/family/reply-presets: the whole list, in order. */
export async function saveReplyPresets(texts: string[]): Promise<MessagePreset[]> {
  const store = await fakeStore();
  store.replyPresets = texts.map((text) => ({ id: crypto.randomUUID(), text: text.trim() }));
  return store.replyPresets.map((p) => ({ ...p }));
}

// ---- The fake (removed by the card). ----

interface FakeStore {
  me: string;
  kids: Kid[];
  messages: Message[];
  replyPresets: MessagePreset[];
}

let store: Promise<FakeStore> | null = null;
/** The signed-in parent's name, which the server will set as `byName` itself. */
let fakeMe = 'You';
api.onAuthChange((auth) => {
  fakeMe = auth?.me.parent?.displayName ?? 'You';
});

/** For tests: forget the fake's memory. */
export function resetFakeMessages(): void {
  store = null;
}

function fakeStore(): Promise<FakeStore> {
  store ??= buildStore().catch((err: unknown) => {
    store = null;
    throw err;
  });
  return store;
}

async function buildStore(): Promise<FakeStore> {
  const [kids, page] = await Promise.all([
    api.get<Kid[]>('/v1/kids'),
    api.get<{ messages: KidMessage[] }>('/v1/messages?limit=100').catch(() => ({ messages: [] as KidMessage[] })),
  ]);
  const me = fakeMe;
  const real: Message[] = page.messages.map((m) => ({
    ...m,
    sender: 'kid',
    byName: null,
    question: false,
    answerTo: null,
    answer: null,
    readAt: null,
  }));
  return {
    me,
    kids,
    messages: [...exampleMessages(kids, me), ...real],
    replyPresets: DEFAULT_REPLY_PRESETS.map((text) => ({ id: crypto.randomUUID(), text })),
  };
}

/** A short conversation for the first kid, an hour ago, so the page has something to show. */
function exampleMessages(kids: Kid[], me: string): Message[] {
  const kid = kids.find((k) => k.kind !== 'shared') ?? kids[0];
  if (!kid) return [];
  const other = me === 'Mum' ? 'Dad' : 'Mum';
  const at = (minutesAgo: number) => new Date(Date.now() - minutesAgo * 60_000).toISOString();
  const base = {
    kidId: kid.id,
    kidName: kid.name,
    presetId: null,
    question: false,
    answerTo: null,
    answer: null,
    seenAt: null,
    seenByName: null,
    readAt: null,
  };
  const kidSays = (id: string, minutesAgo: number, body: string, seen: string | null): Message => ({
    ...base,
    id,
    sender: 'kid',
    deviceId: null,
    deviceName: 'Phone',
    byName: null,
    body,
    createdAt: at(minutesAgo),
    seenAt: seen ? at(minutesAgo - 1) : null,
    seenByName: seen,
  });
  const parentSays = (id: string, minutesAgo: number, by: string, body: string, extra: Partial<Message> = {}): Message => ({
    ...base,
    id,
    sender: 'parent',
    deviceId: null,
    deviceName: null,
    byName: by,
    body,
    createdAt: at(minutesAgo),
    readAt: at(minutesAgo - 1),
    ...extra,
  });
  return [
    kidSays('00000000-0000-4000-8000-00000000a001', 70, 'Can I have more time?', other),
    parentSays('00000000-0000-4000-8000-00000000a002', 68, other, 'Homework first, then yes'),
    parentSays('00000000-0000-4000-8000-00000000a003', 40, me, 'Did you put the bins out?', { question: true, answer: 'Yes' }),
    {
      ...kidSays('00000000-0000-4000-8000-00000000a004', 38, 'Yes', me),
      answerTo: '00000000-0000-4000-8000-00000000a003',
    },
    kidSays('00000000-0000-4000-8000-00000000a005', 6, 'Can you call me? Bus is late', null),
  ];
}

function markSeenIn(s: FakeStore, kidId: string): number {
  const now = new Date().toISOString();
  let count = 0;
  for (const m of s.messages) {
    if (m.kidId === kidId && m.sender === 'kid' && m.seenAt === null) {
      m.seenAt = now;
      m.seenByName = s.me;
      count++;
    }
  }
  return count;
}

function fakeConversations(s: FakeStore): Conversation[] {
  const list: Conversation[] = [];
  for (const kid of s.kids) {
    const mine = s.messages.filter((m) => m.kidId === kid.id).sort(byTime);
    const last = mine.at(-1);
    if (!last) continue;
    list.push({
      kidId: kid.id,
      kidName: kid.name,
      kidKind: kid.kind,
      last: { ...last },
      unseen: mine.filter((m) => m.sender === 'kid' && m.seenAt === null).length,
    });
  }
  return sortConversations(list);
}

// ---- Pure helpers, kept when the fake goes. ----

export type InboxTab = 'messages' | 'history';

export interface InboxSearch {
  tab?: InboxTab;
  /** The open conversation on the Messages tab. */
  kid?: string;
}

/** /inbox?tab=messages&kid=…: anything else is dropped, so a bad link still opens the Inbox. */
export function parseInboxSearch(search: Record<string, unknown>): InboxSearch {
  const out: InboxSearch = {};
  if (search.tab === 'messages' || search.tab === 'history') out.tab = search.tab;
  if (typeof search.kid === 'string' && /^[0-9a-f-]{36}$/i.test(search.kid)) out.kid = search.kid;
  return out;
}

/**
 * The tab the Inbox opens on: the one in the address, else Messages while any kid has unseen messages, else the tab
 * last used (docs/SPEC.md §12.13).
 */
export function openingTab(search: InboxSearch, unseen: number, lastUsed: InboxTab | null): InboxTab {
  if (search.tab) return search.tab;
  if (search.kid) return 'messages';
  if (unseen > 0) return 'messages';
  return lastUsed ?? 'messages';
}

/** Parents' quick replies a new family starts with (docs/SPEC.md §6.1 reply_presets). */
export const DEFAULT_REPLY_PRESETS = ['OK', 'Calling now', 'On my way', "Dinner's ready", 'Time to wrap up', 'Love you'];

/** The Waiting card and the notification offer this many quick replies. */
export const QUICK_REPLIES_SHOWN = 3;

/** A message is 1 to 160 characters after trimming, both ways. */
export const MESSAGE_MAX_LENGTH = 160;

export function byTime(a: { createdAt: string }, b: { createdAt: string }): number {
  return a.createdAt.localeCompare(b.createdAt);
}

/** Newest message first. */
export function sortConversations(list: Conversation[]): Conversation[] {
  return [...list].sort((a, b) => b.last.createdAt.localeCompare(a.last.createdAt));
}

/** How many kids have messages no parent has seen: the Messages tab's count. */
export function unseenKids(list: Conversation[]): number {
  return list.filter((c) => c.unseen > 0).length;
}

/** Whether a body can be sent: 1 to 160 characters after trimming. */
export function canSend(body: string): boolean {
  const length = body.trim().length;
  return length >= 1 && length <= MESSAGE_MAX_LENGTH;
}

/** "Dad: Calling now · Seen", "Can you call me? Bus is late", "Mum asked: Did you put the bins out?". */
export function lastLine(message: Message): string {
  if (message.sender === 'kid') return message.body;
  const who = message.byName ?? 'A parent';
  const text = message.question ? `${who} asked: ${message.body}` : `${who}: ${message.body}`;
  return message.readAt ? `${text} · Seen` : text;
}

function dayKey(instant: Date, timeZone: string): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone, year: 'numeric', month: '2-digit', day: '2-digit' }).format(instant);
}

/** "Today", "Yesterday", then "Mon 23 Nov", in the family time zone. */
export function dayHeading(at: string, now: Date, timeZone: string): string {
  const day = dayKey(new Date(at), timeZone);
  if (day === dayKey(now, timeZone)) return 'Today';
  if (day === dayKey(new Date(now.getTime() - 86_400_000), timeZone)) return 'Yesterday';
  return new Intl.DateTimeFormat('en-AU', { timeZone, weekday: 'short', day: 'numeric', month: 'short' })
    .format(new Date(at))
    .replace(',', '');
}

export type ConversationItem =
  | { type: 'day'; key: string; text: string }
  | { type: 'message'; key: string; message: Message }
  | { type: 'note'; key: string; note: ConversationNote };

/** The conversation in time order with a day heading before each new day; notes sit between the messages. */
export function conversationItems(view: ConversationView, now: Date, timeZone: string): ConversationItem[] {
  const merged: ({ at: string } & ({ message: Message } | { note: ConversationNote }))[] = [
    ...view.messages.map((message) => ({ at: message.createdAt, message })),
    ...view.notes.map((note) => ({ at: note.at, note })),
  ].sort((a, b) => a.at.localeCompare(b.at));
  const items: ConversationItem[] = [];
  let lastDay = '';
  for (const entry of merged) {
    const heading = dayHeading(entry.at, now, timeZone);
    if (heading !== lastDay) {
      items.push({ type: 'day', key: `day-${entry.at}`, text: heading });
      lastDay = heading;
    }
    if ('message' in entry) items.push({ type: 'message', key: entry.message.id, message: entry.message });
    else items.push({ type: 'note', key: `note-${entry.note.id}`, note: entry.note });
  }
  return items;
}

/**
 * The small line under a message in the parent apps (docs/SPEC.md §12.13): the kid's "3:42 pm · Phone", or a parent's
 * "You · 3:44 pm · Seen 3:44 pm" / "Mum · 3:12 pm". `me` is the signed-in parent's name.
 */
export function metaLine(message: Message, me: string, timeZone: string): string {
  const time = formatTimeOfDay(message.createdAt, timeZone);
  if (message.sender === 'kid') {
    const parts = [time];
    if (message.deviceName) parts.push(message.deviceName);
    if (message.presetId) parts.push('from a preset');
    return parts.join(' · ');
  }
  const who = message.byName === me ? 'You' : (message.byName ?? 'A parent');
  const parts = [who, time];
  if (message.readAt) parts.push(`Seen ${formatTimeOfDay(message.readAt, timeZone)}`);
  return parts.join(' · ');
}

/** "Alex said Yes", or null while a question is open. */
export function answerLine(message: Message, kidName: string): string | null {
  return message.question && message.answer ? `${kidName} said ${message.answer}` : null;
}

function grantText(payload: Record<string, unknown>): string {
  const by = typeof payload.byName === 'string' ? payload.byName : 'A parent';
  const minutes = typeof payload.minutes === 'number' ? payload.minutes : 0;
  const pool = payload.pool === 'phone' ? 'Phone' : payload.pool === 'screens' ? 'Screens' : 'time';
  if (payload.lockNow === true) return `${by} locked ${pool}`;
  const amount = Math.abs(minutes) >= 60 ? `${Math.floor(Math.abs(minutes) / 60)}h ${String(Math.abs(minutes) % 60).padStart(2, '0')}m` : `${Math.abs(minutes)}m`;
  return minutes >= 0 ? `${by} added ${amount} of ${pool}` : `${by} took away ${amount} of ${pool}`;
}
