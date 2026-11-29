import { z } from 'zod';
import { Pool } from './devices.js';
import { KidKind } from './kids.js';
import { StateGrant } from './sync.js';

/** Who wrote a message: the kid (from a device) or a parent. */
export const MessageSender = z.enum(['kid', 'parent']).meta({ id: 'MessageSender' });

export type MessageSender = z.infer<typeof MessageSender>;

/** What happened to a time request. A pending request expires at the family's local midnight. */
export const TimeRequestStatus = z.enum(['pending', 'approved', 'denied', 'expired']).meta({ id: 'TimeRequestStatus' });
export type TimeRequestStatus = z.infer<typeof TimeRequestStatus>;

/** Body of POST /v1/device/time-requests: the kid's "Ask for more time" (Q25). The device makes the id. */
export const TimeRequestCreate = z
  .object({
    id: z.uuid(),
    minutes: z.union([z.literal(15), z.literal(30), z.literal(60)]),
    reason: z.string().trim().min(1).max(160).nullable().optional(),
  })
  .meta({ id: 'TimeRequestCreate' });

export type TimeRequestCreate = z.infer<typeof TimeRequestCreate>;

/** A kid's time request, as parents and the asking device see it. */
export const TimeRequest = z
  .object({
    id: z.uuid(),
    kidId: z.uuid(),
    kidName: z.string(),
    deviceId: z.uuid(),
    deviceName: z.string(),
    /** The pool of the device that asked. */
    pool: Pool,
    /** What the kid asked for. */
    minutes: z.int(),
    reason: z.string().nullable(),
    status: TimeRequestStatus,
    createdAt: z.iso.datetime(),
    /** When a parent said yes or no. null while pending, and for expired requests. */
    resolvedAt: z.iso.datetime().nullable(),
    resolvedByName: z.string().nullable(),
    /** The grant made by a yes. */
    grantId: z.uuid().nullable(),
    /** Minutes the yes gave, which may differ from `minutes`. null unless approved. */
    grantedMinutes: z.int().nullable(),
  })
  .meta({ id: 'TimeRequest' });

export type TimeRequest = z.infer<typeof TimeRequest>;

/** Body of POST /v1/requests/{id}/approve. Leave `minutes` out to give what the kid asked for. */
export const TimeRequestApprove = z
  .object({
    minutes: z
      .int()
      .min(15)
      .max(1440)
      .refine((m) => m % 15 === 0, 'minutes must be a multiple of 15.')
      .optional(),
  })
  .meta({ id: 'TimeRequestApprove' });

export type TimeRequestApprove = z.infer<typeof TimeRequestApprove>;

/** Data of the `request_resolved` message to kid devices (docs/SPEC.md §10). */
export const RequestResolved = z
  .object({
    requestId: z.uuid(),
    approved: z.boolean(),
    /** Minutes given; 0 when the answer was no. */
    minutes: z.int(),
    byName: z.string(),
    /** The new grant when the answer was yes, so the device can count it before it syncs. */
    grant: StateGrant.nullable(),
  })
  .meta({ id: 'RequestResolved' });

export type RequestResolved = z.infer<typeof RequestResolved>;

/** Body of POST /v1/device/messages (Q29). The device makes the id. */
export const KidMessageCreate = z
  .object({
    id: z.uuid(),
    body: z.string().trim().min(1).max(160),
    /** The preset the kid tapped, if any. A preset that no longer exists is stored as null. */
    presetId: z.uuid().nullable().optional(),
  })
  .meta({ id: 'KidMessageCreate' });

export type KidMessageCreate = z.infer<typeof KidMessageCreate>;

export const KidMessage = z
  .object({
    id: z.uuid(),
    kidId: z.uuid(),
    kidName: z.string(),
    sender: MessageSender,
    /** The parent who wrote it; null for a kid's message. */
    byName: z.string().nullable(),
    /** A parent's message has no device. */
    deviceId: z.uuid().nullable(),
    deviceName: z.string().nullable(),
    body: z.string(),
    presetId: z.uuid().nullable(),
    /** True when the parent asked a Yes / No question. */
    question: z.boolean(),
    /** The question this message answers, if any. */
    answerTo: z.uuid().nullable(),
    /** The kid's "Yes" or "No" on a question, as a plain string; null otherwise. */
    answer: z.string().nullable(),
    createdAt: z.iso.datetime(),
    /** When a parent said "Got it". null when nobody has seen it yet, or when the row predates the column. */
    seenAt: z.iso.datetime().nullable(),
    /** The parent who saw it; null when nobody has seen it yet, or when the row predates the column. */
    seenByName: z.string().nullable(),
    /** When the kid's device read a parent's message. null when unread, or for a kid's message. */
    readAt: z.iso.datetime().nullable(),
  })
  .meta({ id: 'KidMessage' });

export type KidMessage = z.infer<typeof KidMessage>;

/** Body of POST /v1/messages: a parent's reply or a new message to a kid. The client makes the id. */
export const ParentMessageCreate = z
  .object({
    id: z.uuid(),
    kidId: z.uuid(),
    body: z.string().trim().min(1).max(160),
    /** Ask a Yes / No question. */
    question: z.boolean().optional(),
  })
  .meta({ id: 'ParentMessageCreate' });

export type ParentMessageCreate = z.infer<typeof ParentMessageCreate>;

/** One row of GET /v1/conversations. */
export const Conversation = z
  .object({
    kidId: z.uuid(),
    kidName: z.string(),
    kidKind: KidKind,
    last: KidMessage,
    /** Kid messages nobody has seen yet. */
    unseen: z.int(),
  })
  .meta({ id: 'Conversation' });

export type Conversation = z.infer<typeof Conversation>;

/** GET /v1/conversations. */
export const ConversationList = z
  .object({
    conversations: z.array(Conversation),
  })
  .meta({ id: 'ConversationList' });

export type ConversationList = z.infer<typeof ConversationList>;

/** Response of POST /v1/kids/{kidId}/messages/seen: how many messages this marked. */
export const MessagesSeen = z
  .object({
    seen: z.int(),
  })
  .meta({ id: 'MessagesSeen' });

export type MessagesSeen = z.infer<typeof MessagesSeen>;

/** A message as a kid's device sees it (GET /v1/device/messages). */
export const DeviceMessage = z
  .object({
    id: z.uuid(),
    sender: MessageSender,
    /** The parent who wrote it; null for a kid's message. */
    byName: z.string().nullable(),
    deviceName: z.string().nullable(),
    body: z.string(),
    question: z.boolean(),
    answerTo: z.uuid().nullable(),
    /** The kid's "Yes" or "No" on a question, as a plain string; null otherwise. */
    answer: z.string().nullable(),
    createdAt: z.iso.datetime(),
    seenByName: z.string().nullable(),
    readAt: z.iso.datetime().nullable(),
  })
  .meta({ id: 'DeviceMessage' });

export type DeviceMessage = z.infer<typeof DeviceMessage>;

/** GET /v1/device/messages. */
export const DeviceMessagePage = z
  .object({
    /** Newest first. */
    messages: z.array(DeviceMessage),
    /** Pass as `before` to get the next, older page. null on the last page. */
    nextBefore: z.uuid().nullable(),
  })
  .meta({ id: 'DeviceMessagePage' });

export type DeviceMessagePage = z.infer<typeof DeviceMessagePage>;

/** Body of POST /v1/device/messages/read: the parent messages this device has read. */
export const MessagesRead = z
  .object({
    ids: z.array(z.uuid()).min(1).max(100),
  })
  .meta({ id: 'MessagesRead' });

export type MessagesRead = z.infer<typeof MessagesRead>;

/** Body of POST /v1/device/messages/{id}/answer. */
export const MessageAnswer = z
  .object({
    id: z.uuid(),
    answer: z.enum(['yes', 'no']),
  })
  .meta({ id: 'MessageAnswer' });

export type MessageAnswer = z.infer<typeof MessageAnswer>;

/** A parent's quick reply to a kid (GET /v1/family/reply-presets). Same shape as `MessagePreset`. */
export const ReplyPreset = z
  .object({
    id: z.uuid(),
    text: z.string(),
  })
  .meta({ id: 'ReplyPreset' });

export type ReplyPreset = z.infer<typeof ReplyPreset>;

/** Body of PUT /v1/family/reply-presets: the whole list, in display order. */
export const ReplyPresetsPut = z
  .object({
    presets: z
      .array(z.object({ text: z.string().trim().min(1).max(160) }))
      .max(10),
  })
  .meta({ id: 'ReplyPresetsPut' });

export type ReplyPresetsPut = z.infer<typeof ReplyPresetsPut>;

/**
 * One thing that waits for a parent (docs/SPEC.md §16.4). The schema is flat: every kind-specific
 * field is present on every item and null when it does not apply, because the Kotlin client generator
 * does not handle `oneOf`. `kind` is one of `'time_request'`, `'parent_mode_request'`, `'app_approval'`,
 * `'kid_message'`; a kind the app does not know is skipped, never a crash.
 */
export const WaitingItem = z
  .object({
    kind: z.string(),
    /** The request id, the parent-mode session id, `<kidId>:<package>` for an app, or the message id. */
    id: z.string(),
    /** The event whose push made the notification, so the notification can be cleared; null when unknown. */
    eventId: z.uuid().nullable(),
    /** When it came in. */
    at: z.iso.datetime(),
    kidId: z.uuid(),
    kidName: z.string(),
    deviceId: z.uuid().nullable(),
    deviceName: z.string().nullable(),
    /** The time request (the same object `GET /v1/requests` returns); `time_request` kind only. */
    request: TimeRequest.nullable(),
    /** Requested at + 10 minutes; `parent_mode_request` kind only. */
    expiresAt: z.iso.datetime().nullable(),
    /** The app's package; `app_approval` kind only. */
    package: z.string().nullable(),
    /** The app's label; `app_approval` kind only. */
    label: z.string().nullable(),
    /** The app's source; `app_approval` kind only. */
    source: z.string().nullable(),
    /** The message body; `kid_message` kind only. */
    body: z.string().nullable(),
    /** The question's body when this kid message answers one; null otherwise. */
    answerToBody: z.string().nullable(),
  })
  .meta({ id: 'WaitingItem' });

export type WaitingItem = z.infer<typeof WaitingItem>;

/** GET /v1/waiting. */
export const WaitingList = z
  .object({
    /** Newest first, at most 100. */
    items: z.array(WaitingItem),
  })
  .meta({ id: 'WaitingList' });

export type WaitingList = z.infer<typeof WaitingList>;

/** GET /v1/messages. */
export const MessagePage = z
  .object({
    /** Newest first. */
    messages: z.array(KidMessage),
    /** Pass as `before` to get the next, older page. null on the last page. */
    nextBefore: z.uuid().nullable(),
  })
  .meta({ id: 'MessagePage' });

export type MessagePage = z.infer<typeof MessagePage>;
