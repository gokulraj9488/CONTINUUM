-- V001: foundation.
-- Schema privileges, the fail-closed tenant-context helper and the append-only guard trigger function.
-- Schemas `platform` and `memory` are created by Flyway (create-schemas) and owned by continuum_owner.

REVOKE ALL ON SCHEMA platform FROM PUBLIC;
REVOKE ALL ON SCHEMA memory FROM PUBLIC;

GRANT USAGE ON SCHEMA platform TO continuum_app, continuum_worker, continuum_provisioner, continuum_eraser;
GRANT USAGE ON SCHEMA memory   TO continuum_app, continuum_eraser;

-- Tenant context (SEC-12). The application sets `app.tenant_id` with set_config(..., is_local => true) as the
-- first statement of every transaction, so the value cannot leak across pooled connections.
--   * unset or empty  -> NULL  -> no row can match a policy (fail closed)
--   * malformed text  -> the uuid cast raises an error (fail loudly, never an empty-success)
CREATE FUNCTION platform.current_tenant_id() RETURNS uuid
  LANGUAGE sql STABLE PARALLEL SAFE
  AS $$ SELECT NULLIF(current_setting('app.tenant_id', true), '')::uuid $$;

REVOKE ALL ON FUNCTION platform.current_tenant_id() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.current_tenant_id()
  TO continuum_app, continuum_worker, continuum_provisioner, continuum_eraser;

-- Append-only guard used by triggers on insert-only tables (defence in depth: the application role also
-- has no UPDATE/DELETE privilege). A privileged operator can disable triggers; see SECURITY review.
CREATE FUNCTION platform.reject_mutation() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
BEGIN
  RAISE EXCEPTION 'table %.% is append-only: % rejected', TG_TABLE_SCHEMA, TG_TABLE_NAME, TG_OP
    USING ERRCODE = '55000';
END
$$;
