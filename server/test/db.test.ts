import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { sql } from 'drizzle-orm';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { createDb } from '../src/db/client.js';
import { withFamily } from '../src/db/family.js';
import { runMigrations } from '../src/db/migrate.js';
import { devices, families, kidMessages, kids, otpCodes, parents } from '../src/db/schema.js';
import type { Mailer } from '../src/mailer.js';
import { client, resetDatabase, testConfig, tokenFor } from './helpers.js';

// Needs a throwaway PostgreSQL database: this test DELETES everything in it.
// CI sets TEST_DATABASE_URL; locally see deploy/README.md.
// The row-level security tests live in this file too, because files run in parallel and both need a clean database.
const url = process.env.TEST_DATABASE_URL;

/** Drizzle wraps the PostgreSQL error; 42501 is insufficient_privilege, which includes row-level security violations. */
const denied = { cause: { code: '42501' } };

describe.skipIf(!url)('database', () => {
  const { db, pool } = createDb(url ?? '');

  beforeAll(async () => {
    await pool.query('DROP SCHEMA IF EXISTS drizzle CASCADE');
    await pool.query('DROP SCHEMA IF EXISTS public CASCADE');
    await pool.query('CREATE SCHEMA public');
  });

  afterAll(async () => {
    await pool.end();
  });

  it('applies migrations to an empty database', async () => {
    await runMigrations(db);
    const result = await pool.query<{ table_name: string }>(
      "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
    );
    expect(result.rows.map((r) => r.table_name).sort()).toEqual([
      'app_rules',
      'app_usage_daily',
      'bedtime_extensions',
      'device_apps',
      'device_games',
      'device_programs',
      'devices',
      'enrolment_codes',
      'events',
      'families',
      'grants',
      'kid_contacts',
      'kid_messages',
      'kids',
      'message_presets',
      'notification_prefs',
      'otp_codes',
      'parent_mode_sessions',
      'parent_sessions',
      'parents',
      'reply_presets',
      'schedule_versions',
      'searches',
      'site_classes',
      'site_daily',
      'site_lookups',
      'site_overrides',
      'site_titles',
      'sos_acks',
      'sos_incidents',
      'sos_locations',
      'time_requests',
      'usage_segments',
    ]);
  });

  it('is safe to run migrations again', async () => {
    await expect(runMigrations(db)).resolves.toBeUndefined();
  });

  it('turns on row-level security for every table except otp_codes and the shared site_classes', async () => {
    const result = await pool.query<{ relname: string; relrowsecurity: boolean }>(
      "SELECT relname, relrowsecurity FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relkind = 'r'",
    );
    for (const row of result.rows) {
      // site_classes is shared by every family (a domain's kind says nothing about a family), so it has no RLS.
      expect({ table: row.relname, rls: row.relrowsecurity }).toEqual({
        table: row.relname,
        rls: row.relname !== 'otp_codes' && row.relname !== 'site_classes',
      });
    }
  });

  it('creates a family with server defaults', async () => {
    const [row] = await db
      .insert(families)
      .values({ name: 'Test family', timezone: 'Australia/Sydney', parentCodeSecret: 'JBSWY3DPEHPK3PXP' })
      .returning();
    expect(row).toBeDefined();
    expect(row?.id).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    expect(row?.emergencyNumber).toBe('000');
    expect(row?.createdAt).toBeInstanceOf(Date);
    expect(row?.disabledAt).toBeNull();
  });

  describe('row-level security', () => {
    let familyA = '';
    let familyB = '';

    beforeAll(async () => {
      const rows = await db
        .insert(families)
        .values([
          { name: 'Family A', timezone: 'Australia/Sydney', parentCodeSecret: 'AAAAAAAAAAAAAAAA' },
          { name: 'Family B', timezone: 'Australia/Perth', parentCodeSecret: 'BBBBBBBBBBBBBBBB' },
        ])
        .returning();
      familyA = rows[0]?.id ?? '';
      familyB = rows[1]?.id ?? '';
      await db.insert(kids).values([
        { familyId: familyA, name: 'Alex', avatarColor: '#0F766E' },
        { familyId: familyB, name: 'Bea', avatarColor: '#7C3AED' },
      ]);
    });

    it('shows a family only its own rows', async () => {
      const seen = await withFamily(db, familyA, async (tx) => ({
        families: await tx.select().from(families),
        kids: await tx.select().from(kids),
      }));
      expect(seen.families.map((f) => f.name)).toEqual(['Family A']);
      expect(seen.kids.map((k) => k.name)).toEqual(['Alex']);
    });

    it('lets a family write its own rows', async () => {
      const [kid] = await withFamily(db, familyA, (tx) =>
        tx.insert(kids).values({ familyId: familyA, name: 'Sam', avatarColor: '#2563EB' }).returning(),
      );
      expect(kid?.familyId).toBe(familyA);
    });

    it('refuses to write a row for another family', async () => {
      await expect(
        withFamily(db, familyA, (tx) =>
          tx.insert(kids).values({ familyId: familyB, name: 'Intruder', avatarColor: '#2563EB' }),
        ),
      ).rejects.toMatchObject(denied);
    });

    it('cannot move a row to another family', async () => {
      await expect(
        withFamily(db, familyA, (tx) => tx.update(kids).set({ familyId: familyB }).where(sql`true`)),
      ).rejects.toMatchObject(denied);
    });

    it("cannot change or delete another family's rows", async () => {
      const changed = await withFamily(db, familyA, async (tx) => ({
        updated: await tx.update(kids).set({ name: 'Hacked' }).where(sql`family_id = ${familyB}`).returning(),
        deleted: await tx.delete(kids).where(sql`family_id = ${familyB}`).returning(),
      }));
      expect(changed).toEqual({ updated: [], deleted: [] });
      const [bea] = await db.select().from(kids).where(sql`family_id = ${familyB}`);
      expect(bea?.name).toBe('Bea');
    });

    it('sees nothing when no family is set', async () => {
      const seen = await db.transaction(async (tx) => {
        await tx.execute(sql`SET LOCAL ROLE screentime_app`);
        return tx.select().from(kids);
      });
      expect(seen).toEqual([]);
    });

    it('does not leak the family to the next transaction on the same connection', async () => {
      const client = await pool.connect();
      try {
        await client.query('BEGIN');
        await client.query('SET LOCAL ROLE screentime_app');
        await client.query("SELECT set_config('app.family_id', $1, true)", [familyA]);
        await client.query('COMMIT');
        await client.query('BEGIN');
        await client.query('SET LOCAL ROLE screentime_app');
        const result = await client.query('SELECT name FROM kids');
        await client.query('COMMIT');
        expect(result.rows).toEqual([]);
      } finally {
        client.release();
      }
    });

    it('keeps sign-in codes away from the family role', async () => {
      await expect(withFamily(db, familyA, (tx) => tx.select().from(otpCodes))).rejects.toMatchObject(
        denied,
      );
    });
  });
});

// CARD-076 criteria 1 and 2: the messages-both-ways migration (0020) and its CHECK.
// Needs a throwaway PostgreSQL database: this block resets it, so it runs after the tests above.
describe.skipIf(!url)('messages both ways migration', () => {
  const { db, pool } = createDb(url ?? '');
  const mailer: Mailer = { async sendSignInCode() {} };

  const presets = ['OK', 'Calling now', 'On my way', "Dinner's ready", 'Time to wrap up', 'Love you'];

  let familyId = '';
  let kidId = '';
  let deviceId = '';
  let parentId = '';

  beforeAll(async () => {
    await resetDatabase(db, pool);
    const [family] = await db
      .insert(families)
      .values({ name: 'Gallaghers', timezone: 'Australia/Sydney', parentCodeSecret: 'AAAABBBBCCCCDDDD' })
      .returning();
    familyId = family?.id ?? '';
    const [kid] = await db
      .insert(kids)
      .values({ familyId, name: 'Alex', avatarColor: '#0F766E' })
      .returning();
    kidId = kid?.id ?? '';
    const [parent] = await db
      .insert(parents)
      .values({ familyId, email: 'dad@example.com', displayName: 'Dad' })
      .returning();
    parentId = parent?.id ?? '';
    const [device] = await db
      .insert(devices)
      .values({
        familyId,
        kidId,
        platform: 'android',
        form: 'phone',
        pool: 'phone',
        name: 'Pixel 7',
        tokenHash: 'hash-pixel-7',
      })
      .returning();
    deviceId = device?.id ?? '';
  });

  afterAll(async () => {
    await pool.end();
  });

  it('a kid_messages row from before the migration reads back with sender kid', async () => {
    const id = randomUUID();
    // A row written before the migration has no sender column; it must still insert and default to 'kid'.
    await pool.query(
      'INSERT INTO kid_messages (id, family_id, kid_id, device_id, body) VALUES ($1, $2, $3, $4, $5)',
      [id, familyId, kidId, deviceId, 'Can you call me? Bus is late'],
    );
    const result = await pool.query<{ sender: string }>('SELECT sender FROM kid_messages WHERE id = $1', [id]);
    expect(result.rows[0]?.sender).toBe('kid');
  });

  it('every existing family gets the six reply presets from the migration, in order', async () => {
    // Two families that look pre-migration: inserted directly, then their presets removed.
    const [first, second] = await db
      .insert(families)
      .values([
        { name: 'Gallaghers', timezone: 'Australia/Sydney', parentCodeSecret: 'AAAABBBBCCCCDDDD' },
        { name: 'Existing Two', timezone: 'Australia/Sydney', parentCodeSecret: 'EEEEFFFFGGGGHHHH' },
      ])
      .returning();
    const existingFamilyIds = [first?.id ?? '', second?.id ?? ''];
    for (const existingFamilyId of existingFamilyIds) {
      await pool.query('DELETE FROM reply_presets WHERE family_id = $1', [existingFamilyId]);
    }

    const file = await readFile(new URL('../drizzle/0020_messages_both_ways.sql', import.meta.url), 'utf8');
    const statement = file
      .split('--> statement-breakpoint')
      .map((part) => part.trim())
      .find((part) => part.startsWith('INSERT INTO reply_presets'));
    if (!statement) throw new Error('the migration has no INSERT INTO reply_presets statement');
    await pool.query(statement);

    // Both families get exactly the six texts, in order.
    for (const existingFamilyId of existingFamilyIds) {
      const result = await pool.query<{ text: string }>(
        'SELECT text FROM reply_presets WHERE family_id = $1 ORDER BY sort, id',
        [existingFamilyId],
      );
      expect(result.rows.map((row) => row.text)).toEqual(presets);
    }
  });

  it('a family created after the migration gets the same six', async () => {
    const api = client({ db, config: testConfig(url ?? '', 'admin@example.com'), mailer });
    const superAdmin = await tokenFor({ parentId: null, familyId: null }, ['superadmin']);
    const res = await api.post('/v1/admin/families', superAdmin, {
      name: 'Gallaghers',
      timezone: 'Australia/Sydney',
      firstParent: { email: 'dad2@example.com', displayName: 'Dad' },
    });
    expect(res.status).toBe(201);
    const createdFamilyId: string = res.body.family.id;
    const result = await pool.query<{ text: string }>(
      'SELECT text FROM reply_presets WHERE family_id = $1 ORDER BY sort, id',
      [createdFamilyId],
    );
    expect(result.rows.map((row) => row.text)).toEqual(presets);
  });

  it('a parent row with a device_id fails', async () => {
    await expect(
      db.insert(kidMessages).values({
        id: randomUUID(),
        familyId,
        kidId,
        deviceId,
        parentId,
        sender: 'parent',
        body: 'Calling now',
      }),
    ).rejects.toMatchObject({ cause: { code: '23514' } });

    // The positive control: the same row without a device is a parent's message and inserts.
    const [valid] = await db
      .insert(kidMessages)
      .values({
        id: randomUUID(),
        familyId,
        kidId,
        parentId,
        sender: 'parent',
        body: 'Calling now',
      })
      .returning();
    expect(valid?.sender).toBe('parent');
  });

  it('a kid row without a device_id fails', async () => {
    await expect(
      db.insert(kidMessages).values({
        id: randomUUID(),
        familyId,
        kidId,
        parentId,
        sender: 'kid',
        body: 'Hello?',
      }),
    ).rejects.toMatchObject({ cause: { code: '23514' } });

    // The positive control: a kid message from a device inserts.
    const [valid] = await db
      .insert(kidMessages)
      .values({ id: randomUUID(), familyId, kidId, deviceId, sender: 'kid', body: 'Hello?' })
      .returning();
    expect(valid?.sender).toBe('kid');
  });
});
