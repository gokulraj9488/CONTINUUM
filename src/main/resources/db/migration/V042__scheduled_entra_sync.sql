-- V042: scheduled synchronisation of the Entra ID snapshot source (AP3-R5c, ADR-032).
--
--   platform.list_active_tenants()      the ids of active tenants, for the scheduler only. platform.tenant is under forced
--                                       row-level security, so the application role sees only its own tenant row and cannot
--                                       enumerate tenants. This narrow SECURITY DEFINER function (the same pattern as
--                                       platform.resolve_tenant) returns identifiers and nothing else; no table is added
--                                       across tenants, and every schedule and fetch is still read inside its own tenant.
--   assurance.snapshot_source_schedule  how often a tenant wants its source synchronised (0 = off). Insert-only, latest wins,
--                                       forced row-level security, like snapshot_source_config.
--   snapshot_source_fetch.trigger_kind  MANUAL or SCHEDULED, so the history says who started a fetch.

CREATE FUNCTION platform.list_active_tenants() RETURNS SETOF uuid
  LANGUAGE sql STABLE SECURITY DEFINER
  SET search_path = pg_catalog, platform
  AS $$ SELECT t.id FROM platform.tenant t WHERE t.status = 'ACTIVE' ORDER BY t.id $$;
REVOKE ALL ON FUNCTION platform.list_active_tenants() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.list_active_tenants() TO continuum_app;

CREATE TABLE assurance.snapshot_source_schedule (
  tenant_id      uuid        NOT NULL REFERENCES platform.tenant (id),
  schedule_id    uuid        NOT NULL,
  source_key     text        NOT NULL CHECK (source_key IN ('entra-id')),
  interval_hours integer     NOT NULL CHECK (interval_hours IN (0, 1, 6, 12, 24)),
  set_by         uuid        NOT NULL,
  set_at         timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, schedule_id)
);
CREATE INDEX snapshot_source_schedule_latest ON assurance.snapshot_source_schedule (tenant_id, source_key, set_at DESC);

ALTER TABLE assurance.snapshot_source_schedule ENABLE ROW LEVEL SECURITY;
ALTER TABLE assurance.snapshot_source_schedule FORCE ROW LEVEL SECURITY;
CREATE POLICY snapshot_source_schedule_isolation_insert ON assurance.snapshot_source_schedule FOR INSERT TO continuum_app
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY snapshot_source_schedule_isolation_select ON assurance.snapshot_source_schedule FOR SELECT TO continuum_app
  USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT, INSERT ON assurance.snapshot_source_schedule TO continuum_app;
CREATE TRIGGER snapshot_source_schedule_append_only BEFORE UPDATE OR DELETE ON assurance.snapshot_source_schedule
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER snapshot_source_schedule_no_truncate BEFORE TRUNCATE ON assurance.snapshot_source_schedule
  FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation();

ALTER TABLE assurance.snapshot_source_fetch
  ADD COLUMN trigger_kind text NOT NULL DEFAULT 'MANUAL' CHECK (trigger_kind IN ('MANUAL', 'SCHEDULED'));

-- The tenant's internal system actor may run the scheduled synchronisation: the same three permissions a person needs
-- to sync (run the source, import the snapshot, register its evidence), and nothing else. They are
-- added to the template; existing tenants receive it through the policy rollout, which adds missing template rules.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (396, 'platform_system', 'assurance.source.sync',    'ALLOW', '{"actorType":["SYSTEM"]}'),
  (397, 'platform_system', 'assurance.snapshot.import', 'ALLOW', '{"actorType":["SYSTEM"]}'),
  (398, 'platform_system', 'assurance.evidence.write',  'ALLOW', '{"actorType":["SYSTEM"]}');
