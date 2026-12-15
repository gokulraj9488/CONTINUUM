-- FR-X-05: outbound webhooks for investigation updates as well as findings. A subscription names the
-- kinds of change it receives; every subscription made before this migration keeps receiving
-- finding changes only, so no existing receiver gets a payload it did not ask for. The column is
-- added with a default, so no existing row is rewritten by the application.
ALTER TABLE intelligence.webhook_subscription
  ADD COLUMN event_kinds text[] NOT NULL DEFAULT ARRAY['FINDING']::text[];
ALTER TABLE intelligence.webhook_subscription
  ADD CONSTRAINT webhook_subscription_event_kinds_check
  CHECK (cardinality(event_kinds) BETWEEN 1 AND 2
         AND event_kinds <@ ARRAY['FINDING', 'INVESTIGATION']::text[]);
