import { createRoute, z } from '@hono/zod-openapi';
import { and, count, desc, eq, inArray, isNull, type SQL, sql } from 'drizzle-orm';
import {
  type Conversation,
  ConversationList,
  DeviceMessage,
  DeviceMessagePage,
  KidMessage,
  KidMessageCreate,
  MessageAnswer,
  MessagePage,
  MessagesRead,
  MessagesSeen,
  ParentMessageCreate,
} from '@screentime/schemas';
import type { AppDeps } from '../app.js';
import { requireFamilyParent } from '../auth/guards.js';
import { withFamily } from '../db/family.js';
import { isUniqueViolation } from '../db/errors.js';
import { events, kidMessages, kids, messagePresets, parents } from '../db/schema.js';
import { requireDevice } from '../devices/auth.js';
import { ApiError } from '../errors.js';
import { findKid } from '../kids/routes.js';
import { notifyParents, sendToDevices } from '../notify/dispatch.js';
import { bearer, deviceBearer, errorResponses, jsonBody, jsonResponse } from '../openapi.js';
import type { createRouter } from '../router.js';
import { assertKidCanSend, markKidMessagesSeen, selectDeviceMessages, selectMessages } from './rows.js';

type Router = ReturnType<typeof createRouter>;

const MessagesQuery = z.object({
  kidId: z.uuid().optional(),
  /** `nextBefore` of the previous page. */
  before: z.uuid().optional(),
  limit: z.coerce.number().int().min(1).max(100).default(50),
});

const sendMessageRoute = createRoute({
  method: 'post',
  path: '/v1/device/messages',
  tags: ['device'],
  summary: 'Send a message to the parents',
  description:
    'Sending the same `id` again returns the stored message with 200. A kid sends at most 20 messages in 10 minutes over all their devices; the 21st gets 429 `rate_limited`.',
  security: deviceBearer,
  request: { body: jsonBody(KidMessageCreate) },
  responses: {
    201: jsonResponse('Sent to the parents.', KidMessage),
    200: jsonResponse('Already stored with this id.', KidMessage),
    ...errorResponses(401, 409, 422, 429),
  },
});

const parentMessageRoute = createRoute({
  method: 'post',
  path: '/v1/messages',
  tags: ['messages'],
  summary: "A parent's message to a kid",
  description:
    'A reply or a Yes / No question. Sending the same `id` again returns the stored message with 200. ' +
      'Also marks every unseen kid message of that kid seen, with no `kid_message.seen` events: the reply is the history (docs/SPEC.md §12.13).',
  security: bearer,
  request: { body: jsonBody(ParentMessageCreate) },
  responses: {
    201: jsonResponse('Sent to the kid.', KidMessage),
    200: jsonResponse('Already stored with this id.', KidMessage),
    ...errorResponses(401, 403, 404, 409, 422),
  },
});

const listMessagesRoute = createRoute({
  method: 'get',
  path: '/v1/messages',
  tags: ['messages'],
  summary: 'Messages from the kids',
  description:
    'Newest first, archived kids included, both directions. `limit` defaults to 50. ' +
      'For the next page pass `nextBefore` as `before`.',
  security: bearer,
  request: { query: MessagesQuery },
  responses: { 200: jsonResponse('One page of messages.', MessagePage), ...errorResponses(401, 403, 422) },
});

const conversationsRoute = createRoute({
  method: 'get',
  path: '/v1/conversations',
  tags: ['messages'],
  summary: 'One row per kid or shared device with messages, newest message first',
  description:
    'Kids and shared devices that are not archived and have at least one message (docs/SPEC.md §12.13).',
  security: bearer,
  responses: { 200: jsonResponse('The conversations.', ConversationList), ...errorResponses(401, 403) },
});

const kidSeenRoute = createRoute({
  method: 'post',
  path: '/v1/kids/{kidId}/messages/seen',
  tags: ['messages'],
  summary: "Mark the kid's unseen messages seen",
  description:
    'Marks every unseen kid message of that kid seen, one `kid_message.seen` event each, first wins. ' +
      'When it marks any, tells every device of the kid by WebSocket only, no FCM (docs/SPEC.md §10, §12.13).',
  security: bearer,
  request: { params: z.object({ kidId: z.uuid() }) },
  responses: { 200: jsonResponse('How many messages were marked.', MessagesSeen), ...errorResponses(401, 403, 404, 422) },
});

const seenMessageRoute = createRoute({
  method: 'post',
  path: '/v1/messages/{id}/seen',
  tags: ['messages'],
  summary: 'Mark a kid message as seen',
  description:
    'Marks every unseen kid message of the message’s kid seen (CARD-062, and from 12.13 all of them), ' +
      'one `kid_message.seen` event each, first wins. A repeat call marks nothing new and returns the ' +
      'stored message. When it marks any, tells every device of the kid by WebSocket only, no FCM (docs/SPEC.md §10).',
  security: bearer,
  request: { params: z.object({ id: z.uuid() }) },
  responses: { 200: jsonResponse('The message.', KidMessage), ...errorResponses(401, 403, 404, 422) },
});

const DeviceMessagesQuery = z.object({
  /** `nextBefore` of the previous page. */
  before: z.uuid().optional(),
  limit: z.coerce.number().int().min(1).max(100).default(50),
});

const deviceMessagesRoute = createRoute({
  method: 'get',
  path: '/v1/device/messages',
  tags: ['device'],
  summary: 'The conversation as this kid’s device sees it',
  description:
    'Every message of the kid, both directions and from all of the kid’s devices, newest first. ' +
    'A parent’s message has `byName`; a kid’s message has `deviceName`. `limit` defaults to 50. ' +
    'For the next page pass `nextBefore` as `before` (docs/SPEC.md §9.3, §12.13).',
  security: deviceBearer,
  request: { query: DeviceMessagesQuery },
  responses: { 200: jsonResponse('One page of messages.', DeviceMessagePage), ...errorResponses(401, 422) },
});

const readMessagesRoute = createRoute({
  method: 'post',
  path: '/v1/device/messages/read',
  tags: ['device'],
  summary: 'Mark parent messages read',
  description:
    'Sets `read_at` the first time only, so reading a message again does not move it. Ids that are ' +
    'not this kid’s, or not a parent’s message, are skipped. Tells the kid’s other devices by ' +
    'WebSocket when anything changed (docs/SPEC.md §9.3, §12.13).',
  security: deviceBearer,
  request: { body: jsonBody(MessagesRead) },
  responses: { 204: { description: 'Read.' }, ...errorResponses(401, 422) },
});

const answerQuestionRoute = createRoute({
  method: 'post',
  path: '/v1/device/messages/{id}/answer',
  tags: ['device'],
  summary: 'Answer a parent’s Yes / No question',
  description:
    'The question is the path `id`; the body `id` is the answer message’s own id. Stores the kid’s ' +
    '"Yes" or "No" as a kid message answering the question and marks the question read. Not a ' +
    'question of this kid → 404. Already answered → 409 with the stored answer. The same answer ' +
    '`id` again → 200. The answer is a kid message, so the kid’s 10-minute rate limit applies: the ' +
    '21st → 429 (docs/SPEC.md §9.3, §12.13).',
  security: deviceBearer,
  request: { params: z.object({ id: z.uuid() }), body: jsonBody(MessageAnswer) },
  responses: {
    201: jsonResponse('The answer.', DeviceMessage),
    200: jsonResponse('Already answered with this id.', DeviceMessage),
    ...errorResponses(401, 404, 409, 422, 429),
  },
});

/** Kid and parent messages (docs/SPEC.md §9.2, §12.13, Q29). */
export function registerMessageRoutes(app: Router, deps: AppDeps) {
  const { db, config } = deps;

  app.openapi(sendMessageRoute, async (c) => {
    const { deviceId, kidId, familyId } = await requireDevice(c, db);
    const body = c.req.valid('json');
    const result = await withFamily(db, familyId, async (tx) => {
      const [stored] = await tx.select({ deviceId: kidMessages.deviceId }).from(kidMessages).where(eq(kidMessages.id, body.id));
      if (stored) {
        if (stored.deviceId !== deviceId) throw new ApiError('conflict', 'That message id is already used.');
        const [message] = await selectMessages(tx, eq(kidMessages.id, body.id));
        return { message, eventId: null };
      }
      // The rate limit is per kid over all their devices, not per device (docs/SPEC.md §12.13). A
      // repeat of a stored id above is not counted and never rate limited.
      await assertKidCanSend(tx, kidId);
      // Parents may have changed the presets since the device last synced: the text is what counts.
      let presetId: string | null = null;
      if (body.presetId) {
        const [preset] = await tx
          .select({ id: messagePresets.id })
          .from(messagePresets)
          .where(eq(messagePresets.id, body.presetId));
        presetId = preset?.id ?? null;
      }
      const [row] = await tx
        .insert(kidMessages)
        .values({ id: body.id, familyId, kidId, deviceId, body: body.body, presetId })
        .returning({ createdAt: kidMessages.createdAt });
      if (!row) throw new Error('message insert returned nothing');
      const [event] = await tx
        .insert(events)
        .values({
          familyId,
          kidId,
          deviceId,
          kind: 'kid_message',
          at: row.createdAt,
          payload: { messageId: body.id, body: body.body },
        })
        .returning({ id: events.id });
      if (!event) throw new Error('event insert returned nothing');
      const [message] = await selectMessages(tx, eq(kidMessages.id, body.id));
      return { message, eventId: event.id };
    });
    if (!result.message) throw new Error('message vanished after insert');
    if (!result.eventId) return c.json(result.message, 200);
    await notifyParents(deps, familyId, [result.eventId]);
    // After the commit, by WebSocket only: the kid's other devices refetch, never the one that sent
    // (docs/SPEC.md §10: a kid message from another device sends `messageId: null`).
    await sendToDevices(
      deps,
      familyId,
      { kidId, exceptDeviceId: deviceId },
      { v: 1, type: 'messages_changed', at: new Date().toISOString(), data: { messageId: null } },
      null,
    );
    return c.json(result.message, 201);
  });

  app.openapi(parentMessageRoute, async (c) => {
    const { familyId, parentId } = await requireFamilyParent(c, db, config.jwtSecret);
    const body = c.req.valid('json');
    const result = await withFamily(db, familyId, async (tx) => {
      // An archived or another family's kid: row-level security hides the other family's.
      await findKid(tx, body.kidId);
      const [stored] = await tx
        .select({ kidId: kidMessages.kidId })
        .from(kidMessages)
        .where(eq(kidMessages.id, body.id));
      if (stored) {
        if (stored.kidId !== body.kidId) throw new ApiError('conflict', 'That message id is already used.');
        const [message] = await selectMessages(tx, eq(kidMessages.id, body.id));
        return { message, eventId: null };
      }
      const [parent] = await tx.select({ name: parents.displayName }).from(parents).where(eq(parents.id, parentId));
      const byName = parent?.name ?? null;
      const [row] = await tx
        .insert(kidMessages)
        .values({
          id: body.id,
          familyId,
          kidId: body.kidId,
          sender: 'parent',
          parentId,
          deviceId: null,
          body: body.body,
          question: body.question ?? false,
        })
        .returning({ createdAt: kidMessages.createdAt });
      if (!row) throw new Error('message insert returned nothing');
      // A reply tells the kid the parent has seen their messages (docs/SPEC.md §12.13). No "saw" line in
      // History: the reply's own line says it, and the two would share one instant.
      await markKidMessagesSeen(tx, familyId, body.kidId, parentId, byName, false);
      const [event] = await tx
        .insert(events)
        .values({
          familyId,
          kidId: body.kidId,
          deviceId: null,
          kind: 'parent_message',
          at: row.createdAt,
          payload: { messageId: body.id, kidId: body.kidId, body: body.body, question: body.question ?? false, byName },
        })
        .returning({ id: events.id });
      if (!event) throw new Error('event insert returned nothing');
      const [message] = await selectMessages(tx, eq(kidMessages.id, body.id));
      return { message, eventId: event.id };
    });
    if (!result.message) throw new Error('message vanished after insert');
    if (!result.eventId) return c.json(result.message, 200);
    // Pushes after the commit: the other parent hears about it, and the kid's devices fetch it now.
    await notifyParents(deps, familyId, [result.eventId], { excludeParentId: parentId });
    await sendToDevices(
      deps,
      familyId,
      { kidId: body.kidId },
      { v: 1, type: 'messages_changed', at: new Date().toISOString(), data: { messageId: body.id } },
      { high: true, ttlSec: 86400 },
    );
    return c.json(result.message, 201);
  });

  app.openapi(listMessagesRoute, async (c) => {
    const { familyId } = await requireFamilyParent(c, db, config.jwtSecret);
    const { kidId, before, limit } = c.req.valid('query');
    const rows = await withFamily(db, familyId, (tx) =>
      selectMessages(
        tx,
        and(
          kidId ? eq(kidMessages.kidId, kidId) : undefined,
          before
            ? sql`(${kidMessages.createdAt}, ${kidMessages.id}) < (select m.created_at, m.id from ${kidMessages} m where m.id = ${before})`
            : undefined,
        ),
        limit + 1,
      ),
    );
    const page = rows.slice(0, limit);
    const last = page.at(-1);
    return c.json({ messages: page, nextBefore: rows.length > limit && last ? last.id : null }, 200);
  });

  app.openapi(conversationsRoute, async (c) => {
    const { familyId } = await requireFamilyParent(c, db, config.jwtSecret);
    const conversations = await withFamily(db, familyId, async (tx) => {
      const kidRows = await tx
        .select({ id: kids.id, name: kids.name, kind: kids.kind })
        .from(kids)
        .where(isNull(kids.archivedAt));
      // Only each kid's newest message, not the whole history: both parent apps poll this every 30 s
      // and messages are kept forever. DISTINCT ON takes the first row per kid in this order.
      const newest = await tx
        .selectDistinctOn([kidMessages.kidId], { id: kidMessages.id })
        .from(kidMessages)
        .orderBy(kidMessages.kidId, desc(kidMessages.createdAt), desc(kidMessages.id));
      const messages =
        newest.length === 0 ? [] : await selectMessages(tx, inArray(kidMessages.id, newest.map((row) => row.id)));
      const unseen = await tx
        .select({ kidId: kidMessages.kidId, n: count() })
        .from(kidMessages)
        .where(and(eq(kidMessages.sender, 'kid'), isNull(kidMessages.seenAt)))
        .groupBy(kidMessages.kidId);
      const kidById = new Map(kidRows.map((kid) => [kid.id, kid]));
      const unseenByKid = new Map(unseen.map((row) => [row.kidId, Number(row.n)]));
      const lastByKid = new Map<string, KidMessage>();
      for (const message of messages) {
        if (kidById.has(message.kidId) && !lastByKid.has(message.kidId)) lastByKid.set(message.kidId, message);
      }
      return [...lastByKid.entries()].map(([kidId, last]): Conversation => {
        const kid = kidById.get(kidId);
        return {
          kidId,
          kidName: kid?.name ?? '',
          kidKind: kid?.kind === 'shared' ? 'shared' : 'kid',
          last,
          unseen: unseenByKid.get(kidId) ?? 0,
        };
      });
    });
    return c.json({ conversations }, 200);
  });

  app.openapi(kidSeenRoute, async (c) => {
    const { familyId, parentId } = await requireFamilyParent(c, db, config.jwtSecret);
    const { kidId } = c.req.valid('param');
    const seen = await withFamily(db, familyId, async (tx) => {
      await findKid(tx, kidId);
      const [parent] = await tx.select({ name: parents.displayName }).from(parents).where(eq(parents.id, parentId));
      return markKidMessagesSeen(tx, familyId, kidId, parentId, parent?.name ?? null);
    });
    if (seen > 0) {
      // After the commit, by WebSocket only: a parent saw the kid's messages, so every device of
      // the kid refetches — a parent did it, so no device is excluded (docs/SPEC.md §10).
      await sendToDevices(
        deps,
        familyId,
        { kidId },
        { v: 1, type: 'messages_changed', at: new Date().toISOString(), data: { messageId: null } },
        null,
      );
    }
    return c.json({ seen }, 200);
  });

  app.openapi(seenMessageRoute, async (c) => {
    const { familyId, parentId } = await requireFamilyParent(c, db, config.jwtSecret);
    const { id } = c.req.valid('param');
    const { message, seen } = await withFamily(db, familyId, async (tx) => {
      const [before] = await selectMessages(tx, eq(kidMessages.id, id));
      if (!before) throw new ApiError('not_found', 'No such message in your family.');
      const [parent] = await tx.select({ name: parents.displayName }).from(parents).where(eq(parents.id, parentId));
      // From 12.13 this marks every unseen kid message of that kid, not just this one: the one UPDATE
      // inside makes it first-wins, so a repeat call marks nothing new and a race writes each row once.
      const seen = await markKidMessagesSeen(tx, familyId, before.kidId, parentId, parent?.name ?? null);
      const [after] = await selectMessages(tx, eq(kidMessages.id, id));
      if (!after) throw new Error('message vanished after update');
      return { message: after, seen };
    });
    if (seen > 0) {
      // After the commit, by WebSocket only: a parent saw the kid's messages, so every device of
      // the kid refetches — a parent did it, so no device is excluded (docs/SPEC.md §10).
      await sendToDevices(
        deps,
        familyId,
        { kidId: message.kidId },
        { v: 1, type: 'messages_changed', at: new Date().toISOString(), data: { messageId: null } },
        null,
      );
    }
    return c.json(message, 200);
  });

  app.openapi(deviceMessagesRoute, async (c) => {
    const { kidId, familyId } = await requireDevice(c, db);
    const { before, limit } = c.req.valid('query');
    // RLS scopes the family; the kid's devices share one conversation, whichever device calls.
    const rows = await withFamily(db, familyId, (tx) =>
      selectDeviceMessages(
        tx,
        and(
          eq(kidMessages.kidId, kidId),
          before
            ? sql`(${kidMessages.createdAt}, ${kidMessages.id}) < (select m.created_at, m.id from ${kidMessages} m where m.id = ${before})`
            : undefined,
        ),
        limit + 1,
      ),
    );
    const page = rows.slice(0, limit);
    const last = page.at(-1);
    return c.json({ messages: page, nextBefore: rows.length > limit && last ? last.id : null }, 200);
  });

  app.openapi(readMessagesRoute, async (c) => {
    const { deviceId, kidId, familyId } = await requireDevice(c, db);
    const { ids } = c.req.valid('json');
    // One UPDATE: the WHERE skips kid messages, other kids' ids and rows already read, so reading a
    // message again does not move `read_at` (docs/SPEC.md §12.13).
    const marked = await withFamily(db, familyId, (tx) =>
      tx
        .update(kidMessages)
        .set({ readAt: sql`now()` })
        .where(
          and(
            eq(kidMessages.kidId, kidId),
            eq(kidMessages.sender, 'parent'),
            inArray(kidMessages.id, ids),
            isNull(kidMessages.readAt),
          ),
        )
        .returning({ id: kidMessages.id }),
    );
    if (marked.length > 0) {
      // After the commit, by WebSocket only: the kid's other devices refetch, never the one that read.
      await sendToDevices(
        deps,
        familyId,
        { kidId, exceptDeviceId: deviceId },
        { v: 1, type: 'messages_changed', at: new Date().toISOString(), data: { messageId: null } },
        null,
      );
    }
    return c.body(null, 204);
  });

  app.openapi(answerQuestionRoute, async (c) => {
    const { deviceId, kidId, familyId } = await requireDevice(c, db);
    const { id: questionId } = c.req.valid('param');
    const body = c.req.valid('json');
    const answerBody = body.answer === 'yes' ? 'Yes' : 'No';

    let result: { message: DeviceMessage; eventId: string | null };
    try {
      result = await withFamily(db, familyId, async (tx) => {
        // Only a parent's Yes / No question of this kid can be answered; RLS hides other families.
        const [question] = await tx
          .select({ id: kidMessages.id, body: kidMessages.body })
          .from(kidMessages)
          .where(
            and(
              eq(kidMessages.id, questionId),
              eq(kidMessages.sender, 'parent'),
              eq(kidMessages.question, true),
              eq(kidMessages.kidId, kidId),
            ),
          );
        if (!question) throw new ApiError('not_found', 'No such question for this kid.');
        const [existing] = await tx
          .select({ id: kidMessages.id, body: kidMessages.body })
          .from(kidMessages)
          .where(eq(kidMessages.answerTo, question.id));
        if (existing) {
          // The same answer id again is the same answer; a different one clashes with the stored one.
          if (existing.id !== body.id) throw new ApiError('conflict', 'Already answered', { answer: existing.body });
          const [message] = await selectDeviceMessages(tx, eq(kidMessages.id, existing.id));
          if (!message) throw new Error('answer vanished');
          return { message, eventId: null };
        }
        // The answer is a kid message, so the kid's rate limit applies (docs/SPEC.md §12.13); the
        // already-answered checks above still win over it, and a stored answer id is never limited.
        await assertKidCanSend(tx, kidId);
        const [row] = await tx
          .insert(kidMessages)
          .values({
            id: body.id,
            familyId,
            kidId,
            deviceId,
            sender: 'kid',
            body: answerBody,
            answerTo: question.id,
            question: false,
          })
          .returning({ createdAt: kidMessages.createdAt });
        if (!row) throw new Error('message insert returned nothing');
        // Answering counts as reading the question.
        await tx
          .update(kidMessages)
          .set({ readAt: sql`now()` })
          .where(and(eq(kidMessages.id, question.id), isNull(kidMessages.readAt)));
        const [event] = await tx
          .insert(events)
          .values({
            familyId,
            kidId,
            deviceId,
            kind: 'kid_message',
            at: row.createdAt,
            payload: { messageId: body.id, body: answerBody, answerTo: { messageId: question.id, body: question.body } },
          })
          .returning({ id: events.id });
        if (!event) throw new Error('event insert returned nothing');
        const [message] = await selectDeviceMessages(tx, eq(kidMessages.id, body.id));
        if (!message) throw new Error('message vanished after insert');
        return { message, eventId: event.id };
      });
    } catch (err) {
      // Another device answered the same question at the same moment: the unique index on `answer_to`.
      if (!isUniqueViolation(err)) throw err;
      result = await withFamily(db, familyId, async (tx) => {
        const [existing] = await tx
          .select({ id: kidMessages.id, body: kidMessages.body })
          .from(kidMessages)
          .where(eq(kidMessages.answerTo, questionId));
        if (!existing) throw new ApiError('conflict', 'That message id is already used.');
        if (existing.id !== body.id) throw new ApiError('conflict', 'Already answered', { answer: existing.body });
        const [message] = await selectDeviceMessages(tx, eq(kidMessages.id, existing.id));
        if (!message) throw new Error('answer vanished');
        return { message, eventId: null };
      });
    }
    if (!result.eventId) return c.json(result.message, 200);
    // Pushes after the commit: the parents hear about the answer, the kid's other devices refetch.
    // A question answered on another device sends `messageId: null` (docs/SPEC.md §10).
    await notifyParents(deps, familyId, [result.eventId]);
    await sendToDevices(
      deps,
      familyId,
      { kidId, exceptDeviceId: deviceId },
      { v: 1, type: 'messages_changed', at: new Date().toISOString(), data: { messageId: null } },
      null,
    );
    return c.json(result.message, 201);
  });
}
