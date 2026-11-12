-- V015: resolving the target of an inbound signed webhook before any tenant context exists.
--
-- An HMAC-signed webhook carries no bearer token, so the tenant is named in the URL by its slug and the
-- source by its key. Both are untrusted until the signature verifies; this function only locates the
-- candidate, and the caller verifies the signature with the secret of that exact source before anything
-- is persisted. It returns nothing for an unknown tenant, an unknown source or a suspended source, and
-- the caller answers all of those identically so the endpoint is not an oracle.

CREATE POLICY source_owner_select ON integration.source_system FOR SELECT TO continuum_owner
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY source_state_owner_select ON integration.source_system_state FOR SELECT TO continuum_owner
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY actor_owner_select ON platform.actor FOR SELECT TO continuum_owner
  USING (tenant_id = (SELECT platform.current_tenant_id()));

CREATE FUNCTION integration.resolve_webhook_source(p_slug text, p_key text)
  RETURNS TABLE (tenant_id uuid, source_id uuid, actor_id uuid, actor_subject text)
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, integration, platform
  AS $$
DECLARE
  v_prev   text := current_setting('app.tenant_id', true);
  v_tenant uuid;
BEGIN
  SELECT t.id INTO v_tenant FROM platform.tenant t WHERE t.slug = p_slug AND t.status = 'ACTIVE';
  IF v_tenant IS NULL THEN
    RETURN;
  END IF;
  PERFORM set_config('app.tenant_id', v_tenant::text, true);
  RETURN QUERY
    SELECT s.tenant_id, s.source_id, s.actor_id, a.subject
      FROM integration.source_system s
      JOIN platform.actor a ON a.tenant_id = s.tenant_id AND a.id = s.actor_id
     WHERE s.tenant_id = v_tenant AND s.source_key = p_key
       AND COALESCE((SELECT st.state FROM integration.source_system_state st
                      WHERE st.tenant_id = s.tenant_id AND st.source_id = s.source_id
                      ORDER BY st.seq DESC LIMIT 1), 'SUSPENDED') = 'ACTIVE';
  PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
END
$$;

REVOKE ALL ON FUNCTION integration.resolve_webhook_source(text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION integration.resolve_webhook_source(text, text) TO continuum_app;
