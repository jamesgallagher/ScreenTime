import type { EventItem, Pool, SosLocation } from '@screentime/schemas';
import { formatDuration, formatTimeOfDay } from '@/lib/format';
import { formatClock } from '@/lib/schedule';
import { POOL_NAMES } from '@/lib/today';

/** How an event reads in the history: the icon group and colour come from `tone`. */
export type EventTone = 'sos' | 'alert' | 'request' | 'message' | 'time' | 'info';

export interface EventView {
  text: string;
  /** A second line: the kid's own words, or a detail. */
  detail: string | null;
  tone: EventTone;
}

function str(payload: Record<string, unknown>, key: string): string | null {
  const value = payload[key];
  return typeof value === 'string' ? value : null;
}

function num(payload: Record<string, unknown>, key: string): number | null {
  const value = payload[key];
  return typeof value === 'number' ? value : null;
}

/** The pool in words; "time" for a shared device, which has only one (docs/SPEC.md §12.8). */
function poolName(payload: Record<string, unknown>, shared = false): string {
  if (shared) return 'time';
  const pool = str(payload, 'pool');
  return pool === 'screens' || pool === 'phone' ? POOL_NAMES[pool as Pool] : 'time';
}

function minutesText(minutes: number): string {
  return formatDuration(Math.abs(minutes) * 60);
}

/** “text” in curly quotes. */
function quoted(text: string): string {
  return `“${text}”`;
}

const TAMPER: Record<string, string> = {
  'tamper.clock': 'the clock was changed',
  'tamper.timezone': 'the time zone was changed',
  'tamper.tray_killed': 'the ScreenTime tray app was closed',
  'tamper.policy': 'a protected setting was changed',
  'tamper.call_blocked': 'a call was blocked',
};

/**
 * One line of the event history (docs/SPEC.md §13) in plain words. Payload fields are read defensively:
 * an event from a newer server, or with a missing field, still reads as something sensible. `shared` is true when
 * the event is about a shared device.
 */
export function eventView(event: EventItem, timeZone: string, shared = false): EventView {
  const p = event.payload;
  const kid = event.kidName ?? 'A kid';
  const device = event.deviceName ?? str(p, 'deviceName') ?? 'a device';
  const by = str(p, 'byName');
  switch (event.kind) {
    case 'time_request': {
      const reason = str(p, 'reason');
      return {
        text: `${kid} asked for ${minutesText(num(p, 'minutes') ?? 0)} more ${poolName(p, shared)}`,
        detail: reason ? quoted(reason) : null,
        tone: 'request',
      };
    }
    case 'time_request.resolved':
      return p.approved === true
        ? { text: `${by ?? 'A parent'} said yes to ${kid}: ${minutesText(num(p, 'minutes') ?? 0)} more`, detail: null, tone: 'time' }
        : { text: `${by ?? 'A parent'} said no to ${kid}'s request`, detail: null, tone: 'info' };
    case 'grant.added': {
      const minutes = num(p, 'minutes') ?? 0;
      const who = by ?? 'A parent';
      if (p.lockNow === true) return { text: `${who} locked ${kid}'s ${poolName(p, shared)}`, detail: null, tone: 'time' };
      return minutes >= 0
        ? { text: `${who} added ${minutesText(minutes)} of ${poolName(p, shared)} for ${kid}`, detail: null, tone: 'time' }
        : { text: `${who} took away ${minutesText(minutes)} of ${poolName(p, shared)} from ${kid}`, detail: null, tone: 'time' };
    }
    case 'bedtime.extended': {
      const who = by ?? 'A parent';
      const bedtime = str(p, 'bedtime');
      const scheduled = str(p, 'scheduled');
      return bedtime === null
        ? { text: `${who} put ${kid}'s bedtime back to ${scheduled ? formatClock(scheduled) : 'usual'}`, detail: null, tone: 'time' }
        : {
            text: `${who} moved ${kid}'s bedtime to ${formatClock(bedtime)} tonight`,
            detail: scheduled ? `Usually ${formatClock(scheduled)}` : null,
            tone: 'time',
          };
    }
    case 'kid_message': {
      // A Yes / No answer names its question (docs/SPEC.md §12.13): "Alex said Yes", to “Did you feed the dog?”.
      const question = p.answerTo && typeof p.answerTo === 'object' ? str(p.answerTo as Record<string, unknown>, 'body') : null;
      if (question !== null) return { text: `${kid} said ${str(p, 'body') ?? ''}`, detail: `to ${quoted(question)}`, tone: 'message' };
      return { text: `Message from ${kid}`, detail: quoted(str(p, 'body') ?? ''), tone: 'message' };
    }
    case 'parent_message':
      // docs/SPEC.md §12.13: another parent wrote to a kid.
      return {
        text: p.question === true ? `${by ?? 'A parent'} asked ${kid}` : `${by ?? 'A parent'} replied to ${kid}`,
        detail: quoted(str(p, 'body') ?? ''),
        tone: 'message',
      };
    case 'kid_message.seen':
      return { text: `${by ?? 'A parent'} saw ${kid}'s message`, detail: null, tone: 'info' };
    case 'parent_mode.request':
      return { text: `${kid} asked for parent mode on ${device}`, detail: null, tone: 'request' };
    case 'parent_mode.used': {
      const duration = num(p, 'durationMin');
      const length = duration === null ? 'until ended' : duration === 60 ? 'for 1 hour' : `for ${duration} min`;
      return {
        text: `Parent mode on ${device} ${length}`,
        detail: by ? `Started by ${by}` : 'Started with the parent code',
        tone: 'info',
      };
    }
    case 'parent_mode.denied':
      return { text: `${by ?? 'A parent'} said no to parent mode on ${device}`, detail: null, tone: 'info' };
    case 'parent_mode.ended':
      return { text: `Parent mode ended on ${device}`, detail: by ? `Ended by ${by}` : null, tone: 'info' };
    case 'sos.started':
      return { text: `SOS from ${kid}`, detail: `On ${device}`, tone: 'sos' };
    case 'sos.acked':
      return { text: `${by ?? 'A parent'} is on ${kid}'s SOS`, detail: null, tone: 'sos' };
    case 'sos.extended': {
      const until = str(p, 'autoStopAt');
      return {
        text: `${by ?? 'A parent'} kept ${kid}'s SOS on`,
        detail: until ? `Until ${formatTimeOfDay(until, timeZone)}` : null,
        tone: 'sos',
      };
    }
    case 'sos.ended': {
      const endedBy = str(p, 'endedBy');
      const text =
        endedBy === 'kid'
          ? `${kid} ended the SOS: safe`
          : endedBy === 'auto'
            ? `${kid}'s SOS stopped by itself`
            : `${by ?? 'A parent'} ended ${kid}'s SOS`;
      return { text, detail: null, tone: 'sos' };
    }
    case 'overspend':
      return {
        text: `${kid} went ${formatDuration(num(p, 'overspendSec') ?? 0)} over on ${poolName(p, shared)}`,
        detail: `${device} was offline, so it could not know the time had run out`,
        tone: 'alert',
      };
    case 'device.offline': {
      const lastSeenAt = str(p, 'lastSeenAt');
      return {
        text: `${device} is offline`,
        detail: lastSeenAt ? `Last seen at ${formatTimeOfDay(lastSeenAt, timeZone)}` : null,
        tone: 'info',
      };
    }
    case 'app.approval':
    case 'app.installed': {
      const source = str(p, 'source');
      const from = source === 'play' ? 'From Play Store' : source === 'preinstalled' ? 'Came with the device' : 'Installed another way';
      return { text: `${kid} installed ${str(p, 'label') ?? 'an app'}`, detail: `${from} on ${device}`, tone: 'info' };
    }
    case 'app.answered':
      return {
        text: `${by ?? 'A parent'} ${p.approved === true ? 'allowed' : 'blocked'} ${str(p, 'label') ?? 'an app'} for ${kid}`,
        detail: null,
        tone: 'info',
      };
    case 'app.first_used':
      return { text: `${kid} opened ${str(p, 'label') ?? 'an app'} for the first time`, detail: `On ${device}`, tone: 'info' };
    case 'device.removed':
      return { text: `Screen Time was removed from ${device}`, detail: 'With the parent code, on the device', tone: 'alert' };
    case 'device.enrolled':
      return { text: `${str(p, 'name') ?? device} was added for ${kid}`, detail: null, tone: 'info' };
    default:
      if (event.kind.startsWith('tamper.')) {
        const number = str(p, 'number');
        return {
          text: `${device}: ${TAMPER[event.kind] ?? 'something was tampered with'}`,
          detail: number ? `Number: ${number}` : null,
          tone: 'alert',
        };
      }
      return { text: event.kind, detail: null, tone: 'info' };
  }
}

/** Parent mode waits this long for an answer (docs/SPEC.md §12.3). */
const PARENT_MODE_WAIT_MS = 10 * 60_000;

/**
 * Parent-mode requests still waiting for an answer, newest first: a `parent_mode.request` from the last
 * 10 minutes with no later `parent_mode.used`, `.denied` or `.ended` for the same session. The server
 * keeps the real state, so an answer to a request that just ran out gets a 409 with a message.
 */
export function pendingParentModeRequests(events: EventItem[], now: Date): EventItem[] {
  const answered = new Set<string>();
  for (const e of events) {
    if (e.kind === 'parent_mode.used' || e.kind === 'parent_mode.denied' || e.kind === 'parent_mode.ended') {
      const id = str(e.payload, 'sessionId');
      if (id) answered.add(id);
    }
  }
  return events.filter((e) => {
    if (e.kind !== 'parent_mode.request') return false;
    const id = str(e.payload, 'requestId');
    return id !== null && !answered.has(id) && now.getTime() - new Date(e.at).getTime() < PARENT_MODE_WAIT_MS;
  });
}

/**
 * New apps still waiting for an answer, newest first: an `app.approval` with no later `app.answered` for the same
 * kid and package (docs/SPEC.md §12.4).
 */
export function pendingAppApprovals(events: EventItem[]): EventItem[] {
  const key = (e: EventItem) => `${e.kidId} ${str(e.payload, 'package')}`;
  const answered = new Map<string, number>();
  for (const e of events) {
    if (e.kind !== 'app.answered') continue;
    const at = new Date(e.at).getTime();
    answered.set(key(e), Math.max(answered.get(key(e)) ?? 0, at));
  }
  return events.filter((e) => e.kind === 'app.approval' && (answered.get(key(e)) ?? 0) < new Date(e.at).getTime());
}

function dayKey(instant: Date, timeZone: string): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone, year: 'numeric', month: '2-digit', day: '2-digit' }).format(instant);
}

/** "3:42 pm" today, "Yesterday, 3:42 pm", then "Sat 24 Oct, 3:42 pm", in the family time zone. */
export function whenText(at: string, now: Date, timeZone: string): string {
  const instant = new Date(at);
  const time = formatTimeOfDay(instant, timeZone);
  const day = dayKey(instant, timeZone);
  if (day === dayKey(now, timeZone)) return time;
  if (day === dayKey(new Date(now.getTime() - 86_400_000), timeZone)) return `Yesterday, ${time}`;
  const date = new Intl.DateTimeFormat('en-AU', { timeZone, weekday: 'short', day: 'numeric', month: 'short' })
    .format(instant)
    .replace(',', '');
  return `${date}, ${time}`;
}

/** A Google Maps link to a position; it opens the Maps app on phones. */
export function mapUrl(location: Pick<SosLocation, 'lat' | 'lng'>): string {
  return `https://www.google.com/maps/search/?api=1&query=${location.lat},${location.lng}`;
}
