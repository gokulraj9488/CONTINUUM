-- V002: tenant registry and token-claim-to-tenant resolution.

CREATE TABLE platform.tenant (
  id         uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
  slug       text        NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,62}$'),
  name       text        NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
  status     text        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
  created_at timestamptz NOT NULL DEFAULT now()
);

-- Maps a validated token (issuer + tenant claim value) to exactly one tenant.
CREATE TABLE platform.tenant_identity_mapping (
  tenant_id   uuid        NOT NULL REFERENCES platform.tenant (id),
  issuer      text        NOT NULL CHECK (length(issuer) BETWEEN 1 AND 500),
  claim_value text        NOT NULL CHECK (length(claim_value) BETWEEN 1 AND 200),
  created_at  timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (issuer, claim_value)
);
CREATE INDEX tenant_identity_mapping_tenant ON platform.tenant_identity_mapping (tenant_id);

ALTER TABLE platform.tenant ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.tenant FORCE ROW LEVEL SECURITY;
ALTER TABLE platform.tenant_identity_mapping ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.tenant_identity_mapping FORCE ROW LEVEL SECURITY;

-- The application sees only its own tenant row.
CREATE POLICY tenant_isolation_select ON platform.tenant
  FOR SELECT TO continuum_app
  USING (id = (SELECT platform.current_tenant_id()));

-- The owner role (used only by SECURITY DEFINER functions below and by migrations) may resolve
-- tenants across the registry and insert the tenant being provisioned in the current context.
CREATE POLICY tenant_owner_select ON platform.tenant
  FOR SELECT TO continuum_owner USING (true);
CREATE POLICY tenant_owner_insert ON platform.tenant
  FOR INSERT TO continuum_owner WITH CHECK (id = (SELECT platform.current_tenant_id()));

CREATE POLICY mapping_owner_select ON platform.tenant_identity_mapping
  FOR SELECT TO continuum_owner USING (true);
CREATE POLICY mapping_owner_insert ON platform.tenant_identity_mapping
  FOR INSERT TO continuum_owner WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));

GRANT SELECT ON platform.tenant TO continuum_app;
-- The mapping table is deliberately not readable by the application role; it is reached only through
-- platform.resolve_tenant().

-- Resolution runs before any tenant context exists, so it is a narrow SECURITY DEFINER function.
CREATE FUNCTION platform.resolve_tenant(p_issuer text, p_claim_value text) RETURNS uuid
  LANGUAGE sql STABLE SECURITY DEFINER
  SET search_path = pg_catalog, platform
  AS $$
    SELECT t.id
      FROM platform.tenant_identity_mapping m
      JOIN platform.tenant t ON t.id = m.tenant_id
     WHERE m.issuer = p_issuer
       AND m.claim_value = p_claim_value
       AND t.status = 'ACTIVE'
  $$;

REVOKE ALL ON FUNCTION platform.resolve_tenant(text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.resolve_tenant(text, text) TO continuum_app;
