// Sends a parent's message to a kid of the development database through the API, as a parent would in the app, so the
// kid's devices get `messages_changed` and the message shows in the conversation (CARD-076). With `--question` it is a
// Yes / No question. It signs a short-lived parent token with JWT_SECRET for the family's first parent; the server
// must use the same secret. CARD-077 and CARD-078 use it for their runs.
// Usage (from the repo root, with DATABASE_URL and JWT_SECRET set):
//   pnpm --filter @screentime/server exec tsx scripts/dev-message.ts Alex Night love
//   pnpm --filter @screentime/server exec tsx scripts/dev-message.ts Alex --question Did you put the bins out?
// Every word after the kid's name (or after `--question`) is the body. The API is at http://localhost:8080 unless
// API_URL says otherwise. Never run this against the production database.
import { randomUUID } from "node:crypto";
import type { KidMessage } from "@screentime/schemas";
import { and, asc, eq, isNull, sql } from "drizzle-orm";
import { signAccessToken } from "../src/auth/tokens.js";
import { createDb } from "../src/db/client.js";
import { kids, parents } from "../src/db/schema.js";

const databaseUrl = process.env.DATABASE_URL;
const jwtSecret = process.env.JWT_SECRET;
const kidName = process.argv[2]?.trim();
const question = process.argv[3] === "--question";
const body = (question ? process.argv.slice(4) : process.argv.slice(3))
  .join(" ")
  .trim();
const apiUrl = (process.env.API_URL ?? "http://localhost:8080").replace(/\/+$/, "");
if (!databaseUrl || !jwtSecret || !kidName || !body) {
  console.error(
    'Usage: DATABASE_URL=postgres://... JWT_SECRET=... tsx scripts/dev-message.ts <kid name> [--question] <words>',
  );
  process.exit(1);
}

const { db, pool } = createDb(databaseUrl);
try {
  const [kid] = await db
    .select()
    .from(kids)
    .where(sql`lower(${kids.name}) = lower(${kidName})`)
    .orderBy(asc(kids.createdAt))
    .limit(1);
  if (!kid)
    throw new Error(`no kid named ${kidName}: run scripts/seed-dev.ts first`);
  const [parent] = await db
    .select()
    .from(parents)
    .where(and(eq(parents.familyId, kid.familyId), isNull(parents.disabledAt)))
    .orderBy(asc(parents.createdAt))
    .limit(1);
  if (!parent) throw new Error(`the family of ${kid.name} has no parent`);

  const token = await signAccessToken(jwtSecret, {
    sessionId: randomUUID(),
    parentId: parent.id,
    familyId: kid.familyId,
    roles: ["parent"],
  });
  const response = await fetch(`${apiUrl}/v1/messages`, {
    method: "POST",
    headers: {
      authorization: `Bearer ${token}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({ id: randomUUID(), kidId: kid.id, body, question }),
  });
  if (!response.ok) {
    console.error(`the API said ${response.status}: ${await response.text()}`);
    process.exitCode = 1;
  } else {
    const sent = (await response.json()) as KidMessage;
    console.log(`${sent.id} by ${sent.byName}`);
  }
} finally {
  await pool.end();
}
