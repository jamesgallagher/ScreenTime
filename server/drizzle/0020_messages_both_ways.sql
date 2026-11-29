CREATE TABLE "reply_presets" (
	"id" uuid PRIMARY KEY DEFAULT uuidv7() NOT NULL,
	"family_id" uuid NOT NULL,
	"text" text NOT NULL,
	"sort" integer DEFAULT 0 NOT NULL,
	CONSTRAINT "reply_presets_text_length" CHECK (char_length("reply_presets"."text") between 1 and 160)
);
--> statement-breakpoint
ALTER TABLE "kid_messages" ALTER COLUMN "device_id" DROP NOT NULL;--> statement-breakpoint
ALTER TABLE "kid_messages" ADD COLUMN "sender" text DEFAULT 'kid' NOT NULL;--> statement-breakpoint
ALTER TABLE "kid_messages" ADD COLUMN "parent_id" uuid;--> statement-breakpoint
ALTER TABLE "kid_messages" ADD COLUMN "question" boolean DEFAULT false NOT NULL;--> statement-breakpoint
ALTER TABLE "kid_messages" ADD COLUMN "answer_to" uuid;--> statement-breakpoint
ALTER TABLE "kid_messages" ADD COLUMN "read_at" timestamp with time zone;--> statement-breakpoint
ALTER TABLE "reply_presets" ADD CONSTRAINT "reply_presets_family_id_families_id_fk" FOREIGN KEY ("family_id") REFERENCES "public"."families"("id") ON DELETE no action ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "kid_messages" ADD CONSTRAINT "kid_messages_parent_id_parents_id_fk" FOREIGN KEY ("parent_id") REFERENCES "public"."parents"("id") ON DELETE no action ON UPDATE no action;--> statement-breakpoint
CREATE UNIQUE INDEX "kid_messages_answer_to_unique" ON "kid_messages" USING btree ("answer_to");--> statement-breakpoint
ALTER TABLE "kid_messages" ADD CONSTRAINT "kid_messages_sender_pair" CHECK (("kid_messages"."sender" = 'parent' and "kid_messages"."parent_id" is not null and "kid_messages"."device_id" is null and "kid_messages"."question" is not null) or ("kid_messages"."sender" = 'kid' and "kid_messages"."device_id" is not null and "kid_messages"."parent_id" is null));
--> statement-breakpoint
ALTER TABLE reply_presets ENABLE ROW LEVEL SECURITY;
--> statement-breakpoint
CREATE POLICY family_isolation ON reply_presets
  USING (family_id = NULLIF(current_setting('app.family_id', true), '')::uuid)
  WITH CHECK (family_id = NULLIF(current_setting('app.family_id', true), '')::uuid);
--> statement-breakpoint
INSERT INTO reply_presets (family_id, text, sort)
SELECT f.id, v.text, v.sort FROM families f CROSS JOIN (VALUES ('OK',0),('Calling now',1),('On my way',2),('Dinner''s ready',3),('Time to wrap up',4),('Love you',5)) AS v(text, sort)
WHERE NOT EXISTS (SELECT 1 FROM reply_presets r WHERE r.family_id = f.id);