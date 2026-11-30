import { and, eq, isNull, type SQL, sql } from 'drizzle-orm';
import { alias } from 'drizzle-orm/pg-core';
import type { DeviceMessage, KidMessage } from '@screentime/schemas';
import type { FamilyTx } from '../db/family.js';
import { devices, events, kidMessages, kids, parents } from '../db/schema.js';
import { ApiError } from '../errors.js';

/** The parents joined twice: the one who wrote the message, and the one who saw it. */
const senderParent = alias(parents, 'sender_parent');
const seenParent = alias(parents, 'seen_parent');
/** The kid message that answers this question, if any. */
const answerRow = alias(kidMessages, 'answer_message');

/**
 * Messages with kid, device and parent names, newest first (docs/SPEC.md §12.13). A parent's message
 * has no device; `answer` is the body of the kid message that answers this question.
 */
export async function selectMessages(tx: FamilyTx, where: SQL | undefined, limit?: number) {
  const query = tx
    .select({
      message: kidMessages,
      kidName: kids.name,
      deviceName: devices.name,
      senderName: senderParent.displayName,
      seenByName: seenParent.displayName,
      answerBody: answerRow.body,
    })
    .from(kidMessages)
    .innerJoin(kids, eq(kids.id, kidMessages.kidId))
    .leftJoin(devices, eq(devices.id, kidMessages.deviceId))
    .leftJoin(senderParent, eq(senderParent.id, kidMessages.parentId))
    .leftJoin(seenParent, eq(seenParent.id, kidMessages.seenBy))
    .leftJoin(answerRow, eq(answerRow.answerTo, kidMessages.id))
    .where(where)
    .orderBy(sql`${kidMessages.createdAt} desc`, sql`${kidMessages.id} desc`);
  const rows = await (limit === undefined ? query : query.limit(limit));
  return rows.map(
    ({ message: m, kidName, deviceName, senderName, seenByName, answerBody }): KidMessage => ({
      id: m.id,
      kidId: m.kidId,
      kidName,
      sender: m.sender as 'kid' | 'parent',
      deviceId: m.deviceId,
      deviceName,
      byName: senderName ?? null,
      body: m.body,
      presetId: m.presetId,
      question: m.question,
      answerTo: m.answerTo,
      answer: answerBody ?? null,
      createdAt: m.createdAt.toISOString(),
      seenAt: m.seenAt?.toISOString() ?? null,
      seenByName,
      readAt: m.readAt?.toISOString() ?? null,
    }),
  );
}

/**
 * The conversation as one of the kid's devices sees it (docs/SPEC.md §9.3, §12.13): every message of
 * the kid, both directions, newest first, with only the fields a device needs. A parent's message has
 * no device; `answer` is the body of the kid message that answers this question.
 */
export async function selectDeviceMessages(
  tx: FamilyTx,
  where: SQL | undefined,
  limit?: number,
): Promise<DeviceMessage[]> {
  const query = tx
    .select({
      message: kidMessages,
      deviceName: devices.name,
      senderName: senderParent.displayName,
      seenByName: seenParent.displayName,
      answerBody: answerRow.body,
    })
    .from(kidMessages)
    .leftJoin(devices, eq(devices.id, kidMessages.deviceId))
    .leftJoin(senderParent, eq(senderParent.id, kidMessages.parentId))
    .leftJoin(seenParent, eq(seenParent.id, kidMessages.seenBy))
    .leftJoin(answerRow, eq(answerRow.answerTo, kidMessages.id))
    .where(where)
    .orderBy(sql`${kidMessages.createdAt} desc`, sql`${kidMessages.id} desc`);
  const rows = await (limit === undefined ? query : query.limit(limit));
  return rows.map(
    ({ message: m, deviceName, senderName, seenByName, answerBody }): DeviceMessage => ({
      id: m.id,
      sender: m.sender as 'kid' | 'parent',
      byName: senderName ?? null,
      deviceName,
      body: m.body,
      question: m.question,
      answerTo: m.answerTo,
      answer: answerBody ?? null,
      createdAt: m.createdAt.toISOString(),
      seenByName,
      readAt: m.readAt?.toISOString() ?? null,
    }),
  );
}

/**
 * Marks every unseen kid message of the kid seen, first wins (docs/SPEC.md §12.13): one UPDATE whose
 * WHERE only takes rows still unseen, so two parents doing it at the same moment still write each row
 * once (CARD-062's approach). Writes one history-only `kid_message.seen` event `{ messageId, byName }`
 * per row it marked — never pushed — unless `history` is false: a reply already says the parent saw
 * them, and its own `parent_message` line is the history (docs/SPEC.md §12.13). Returns how many rows
 * it marked.
 */
export async function markKidMessagesSeen(
  tx: FamilyTx,
  familyId: string,
  kidId: string,
  parentId: string,
  byName: string | null,
  history = true,
): Promise<number> {
  const marked = await tx
    .update(kidMessages)
    .set({ seenAt: sql`now()`, seenBy: parentId })
    .where(and(eq(kidMessages.kidId, kidId), eq(kidMessages.sender, 'kid'), isNull(kidMessages.seenAt)))
    .returning({ id: kidMessages.id, deviceId: kidMessages.deviceId });
  if (history && marked.length > 0) {
    await tx.insert(events).values(
      marked.map((row) => ({
        familyId,
        kidId,
        deviceId: row.deviceId,
        kind: 'kid_message.seen',
        at: sql`now()`,
        payload: { messageId: row.id, byName },
      })),
    );
  }
  return marked.length;
}

/**
 * A kid sends at most 20 messages in any 10 minutes, counted over all their devices from
 * `created_at` (docs/SPEC.md §12.13). Call it inside the insert's transaction, after any stored-id
 * idempotency check: the advisory lock serialises two devices of the kid counting at the same
 * moment, and being transaction-scoped it releases at commit or rollback. The 21st throws
 * 429 `rate_limited`.
 */
export async function assertKidCanSend(tx: FamilyTx, kidId: string): Promise<void> {
  await tx.execute(sql`select pg_advisory_xact_lock(hashtext(${kidId}))`);
  const [recent] = await tx
    .select({ n: sql<number>`count(*)::int` })
    .from(kidMessages)
    .where(
      and(
        eq(kidMessages.kidId, kidId),
        eq(kidMessages.sender, 'kid'),
        sql`${kidMessages.createdAt} > now() - interval '10 minutes'`,
      ),
    );
  if ((recent?.n ?? 0) >= 20)
    throw new ApiError('rate_limited', "That's a lot of messages. Try again in a few minutes.");
}
