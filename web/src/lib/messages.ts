/**
 * Messages both ways (docs/SPEC.md §12.13, Q45): one conversation per kid or shared device, shared by every parent.
 * Kids write from any of their devices, locked or not; parents reply, start a message or ask a Yes / No question.
 */
import type {
  Conversation as SchemaConversation,
  ConversationList,
  EventPage,
  KidMessage,
  MessagePage,
  MessageSender as SchemaMessageSender,
  MessagesSeen,
  ParentMessageCreate,
  ReplyPreset,
  ReplyPresetsPut,
} from '@screentime/schemas';
import { api } from '@/lib/auth';
import { formatTimeOfDay } from '@/lib/format';

// ---- The seam: the types come from @screentime/schemas, and each function calls its route of §9
// (GET /v1/conversations, GET and POST /v1/messages, POST /v1/kids/{kidId}/messages/seen,
// GET / PUT /v1/family/reply-presets). ----

export type MessageSender = SchemaMessageSender;

export type Message = KidMessage;

export type Conversation = SchemaConversation;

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
  /** The cursor for the page before the oldest message shown; null when nothing older is left. */
  olderBefore: string | null;
}

/** GET /v1/conversations. */
export async function fetchConversations(): Promise<Conversation[]> {
  const list = await api.get<ConversationList>('/v1/conversations');
  return list.conversations;
}

/** GET /v1/messages?kidId=, oldest first, plus the kid's grants since the oldest message. */
export async function fetchConversation(kidId: string): Promise<ConversationView> {
  const page = await api.get<MessagePage>(`/v1/messages?kidId=${kidId}&limit=100`);
  // The server's newest-first order reversed, so two messages in one instant keep their order.
  const messages = [...page.messages].reverse();
  const oldest = messages[0]?.createdAt;
  const notes: ConversationNote[] = [];
  if (oldest) {
    try {
      const events = await api.get<EventPage>(`/v1/events?kidId=${kidId}&kind=grant.added&limit=50`);
      for (const e of events.events) {
        if (e.at < oldest) continue;
        notes.push({ id: e.id, at: e.at, text: grantText(e.payload) });
      }
    } catch {
      // The grants are a nicety; the conversation shows without them.
    }
  }
  return { messages, notes: notes.sort((a, b) => a.at.localeCompare(b.at)), olderBefore: page.nextBefore };
}

/** Show older: the page before `before` (a message id), oldest first, with no notes. */
export async function fetchOlder(kidId: string, before: string): Promise<ConversationView> {
  const page = await api.get<MessagePage>(`/v1/messages?kidId=${kidId}&before=${before}&limit=100`);
  return { messages: [...page.messages].reverse(), notes: [], olderBefore: page.nextBefore };
}

/** POST /v1/messages. Also marks the kid's unseen messages seen. */
export async function sendMessage(send: MessageSend): Promise<Message> {
  const body: ParentMessageCreate = {
    id: send.id,
    kidId: send.kidId,
    body: send.body.trim(),
    question: send.question,
  };
  return api.post<Message>('/v1/messages', body);
}

/** POST /v1/kids/{kidId}/messages/seen: every unseen message of the kid, for the whole family. */
export async function markKidSeen(kidId: string): Promise<number> {
  const seen = await api.post<MessagesSeen>(`/v1/kids/${kidId}/messages/seen`);
  return seen.seen;
}

/** GET /v1/family/reply-presets. */
export async function fetchReplyPresets(): Promise<ReplyPreset[]> {
  return api.get<ReplyPreset[]>('/v1/family/reply-presets');
}

/** PUT /v1/family/reply-presets: the whole list, in order. */
export async function saveReplyPresets(texts: string[]): Promise<ReplyPreset[]> {
  const put: ReplyPresetsPut = { presets: texts.map((text) => ({ text })) };
  return api.put<ReplyPreset[]>('/v1/family/reply-presets', put);
}

// ---- Pure helpers. ----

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

/**
 * The newest page fetched again, with the older messages already shown kept above it (docs/SPEC.md §12.13): a refresh
 * never throws away what Show older loaded, and the cursor stays at the oldest message loaded.
 */
export function mergeNewest(current: ConversationView | null, newest: ConversationView): ConversationView {
  if (!current || current.messages.length === 0) return newest;
  const oldestNew = newest.messages[0]?.createdAt;
  if (oldestNew === undefined) return { ...current, notes: newest.notes };
  const ids = new Set(newest.messages.map((m) => m.id));
  const kept = current.messages.filter((m) => !ids.has(m.id) && m.createdAt <= oldestNew);
  if (kept.length === 0) return newest;
  return { messages: [...kept, ...newest.messages], notes: newest.notes, olderBefore: current.olderBefore };
}

/** `older` (a page from Show older) put above what is shown, with its cursor. */
export function withOlder(current: ConversationView, older: ConversationView): ConversationView {
  const ids = new Set(current.messages.map((m) => m.id));
  return { ...current, messages: [...older.messages.filter((m) => !ids.has(m.id)), ...current.messages], olderBefore: older.olderBefore };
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
