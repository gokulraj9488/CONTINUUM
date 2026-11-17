-- CONTINUUM database roles (run ONCE per database, before the first Flyway migration).
--
-- Run as a superuser (or a role with CREATEROLE and database ownership). This script is NOT a
-- Flyway migration because it handles credentials and needs privileges the application never has.
--
-- Placeholders (replace before running, e.g. with sed; never commit real values):
--   __OWNER_PASSWORD__  __APP_PASSWORD__  __WORKER_PASSWORD__  __PROVISIONER_PASSWORD__  __PAYLOAD_PASSWORD__
--   __IDENTITY_PASSWORD__
--
-- Role model (SECURITY_AND_TRUST SEC-10, SEC-12, SEC-30; ADR-012):
--   continuum_owner        owns all schemas and tables; runs Flyway migrations only.
--   continuum_app          the application runtime role. NOT owner, NOT superuser, NO BYPASSRLS.
--   continuum_worker       outbox worker role. Can read/claim outbox rows across tenants and nothing else.
--   continuum_provisioner  operational role allowed to call platform.provision_tenant only.
--   continuum_payload      reads encrypted raw event payloads (integration.raw_payload) and nothing else.
--                          The application role can insert a payload but cannot read one (V020, SEC-24).
--   continuum_identity     product identity (schema identity only: accounts, sessions, memberships; V025).
--                          No privilege on any tenant schema; the application role has none on identity.
--   continuum_eraser       NOLOGIN. Owns the controlled erasure function with column-level UPDATE only.

DO $roles$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'continuum_owner') THEN
    CREATE ROLE continuum_owner LOGIN PASSWORD '__OWNER_PASSWORD__'
      NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOREPLICATION;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'continuum_app') THEN
    CREATE ROLE continuum_app LOGIN PASSWORD '__APP_PASSWORD__'
      NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOREPLICATION;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'continuum_worker') THEN
    CREATE ROLE continuum_worker LOGIN PASSWORD '__WORKER_PASSWORD__'
      NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOREPLICATION;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'continuum_provisioner') THEN
    CREATE ROLE continuum_provisioner LOGIN PASSWORD '__PROVISIONER_PASSWORD__'
      NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOREPLICATION;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'continuum_payload') THEN
    CREATE ROLE continuum_payload LOGIN PASSWORD '__PAYLOAD_PASSWORD__'
      NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOREPLICATION;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'continuum_identity') THEN
    CREATE ROLE continuum_identity LOGIN PASSWORD '__IDENTITY_PASSWORD__'
      NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOREPLICATION;
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'continuum_eraser') THEN
    CREATE ROLE continuum_eraser NOLOGIN
      NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOREPLICATION;
  END IF;

  -- The owner must be able to assign function ownership to the erasure role (migration V010).
  GRANT continuum_eraser TO continuum_owner;

  -- Database-level privileges. CONNECT is granted explicitly rather than inherited from PUBLIC.
  EXECUTE format('REVOKE ALL ON DATABASE %I FROM PUBLIC', current_database());
  EXECUTE format('GRANT CONNECT ON DATABASE %I TO continuum_owner, continuum_app, continuum_worker, continuum_provisioner,
                 continuum_payload, continuum_identity',
                 current_database());
  -- The owner creates the schemas (Flyway create-schemas).
  EXECUTE format('GRANT CREATE ON DATABASE %I TO continuum_owner', current_database());
END
$roles$;
