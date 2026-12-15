#!/usr/bin/env python3
"""CONTINUUM database verification (AP-4 D2). Independent of the application: recomputes and checks, from
the stored rows only, (1) migration state, (2) forced row-level security on every tenant table, (3) the
audit hash chain of every tenant (AuditHasher V1), (4) every record signature (ES256 over the stored digest
with the stored public key, checked with the openssl CLI). Also prints a content fingerprint so a restored
database can be compared with its source. Read-only. Usage:
  verify-db.py <postgres-container> <db> <db-user> [--expect-version 041] [--fingerprint-out FILE]
PGPASSWORD must be set. Exit 0 only if every check passes."""
import hashlib, json, os, struct, subprocess, sys, tempfile

def psql(container, db, user, sql):
    env = dict(os.environ)
    r = subprocess.run(["docker", "exec", "-e", "PGPASSWORD", container, "psql", "-U", user, "-d", db,
                        "-At", "-F", "|", "-v", "ON_ERROR_STOP=1", "-c", sql],
                       capture_output=True, text=True, env=env)
    if r.returncode != 0:
        raise SystemExit("psql failed: " + r.stderr.strip()[:300])
    return [l for l in r.stdout.split("\n") if l != ""]

def frame(b):
    return struct.pack(">i", -1) if b is None else struct.pack(">i", len(b)) + b

def audit_hash(t, seq, rid, micros, actor, atype, cmd, outcome, corr, details, prev):
    h = hashlib.sha256(b"CONTINUUM-AUDIT-V1")
    for v in (t, str(seq), rid, str(micros), actor, atype, cmd, outcome):
        h.update(frame(v.encode()))
    h.update(frame(None if corr is None else corr.encode()))
    h.update(frame(details.encode()))
    h.update(frame(prev))
    return h.digest()

def main():
    a = sys.argv[1:]
    if len(a) < 3: raise SystemExit(__doc__)
    c, db, user = a[0:3]
    expect = a[a.index("--expect-version") + 1] if "--expect-version" in a else None
    fp_out = a[a.index("--fingerprint-out") + 1] if "--fingerprint-out" in a else None
    res, ok = {}, True

    # 1 migrations
    rows = psql(c, db, user, "select max(version::int), count(*), count(*) filter (where not success) from platform.flyway_schema_history where version is not null")
    mx, n, bad = rows[0].split("|")
    res["migrations"] = {"latest": int(mx), "applied": int(n), "failed": int(bad)}
    if int(bad) or (expect and int(mx) != int(expect)): ok = False

    # 2 forced RLS on every table that has a tenant_id column
    rows = psql(c, db, user, """select n.nspname||'.'||c.relname, c.relrowsecurity, c.relforcerowsecurity,
        (select count(*) from pg_policy p where p.polrelid=c.oid)
        from pg_class c join pg_namespace n on n.oid=c.relnamespace
        where c.relkind in ('r','p') and n.nspname not in ('pg_catalog','information_schema','identity')
        and exists (select 1 from pg_attribute at where at.attrelid=c.oid and at.attname='tenant_id' and not at.attisdropped)
        order by 1""")
    missing = [r.split("|")[0] for r in rows if r.split("|")[1:3] != ["t", "t"] or int(r.split("|")[3]) == 0]
    res["rls"] = {"tenant_tables": len(rows), "not_forced_or_no_policy": missing}
    if missing or not rows: ok = False
    # The identity schema (accounts, sessions, organisations) is isolated by privilege, not by RLS (V025,
    # DatabaseSecurityVerifier): the application role must have no access, and must not bypass RLS.
    priv = psql(c, db, user, """select has_schema_privilege('continuum_app','identity','USAGE'),
        (select rolsuper or rolbypassrls from pg_roles where rolname='continuum_app'),
        (select count(*) from pg_class c join pg_roles r on r.oid=c.relowner where r.rolname='continuum_app'),
        has_schema_privilege('continuum_identity','identity','USAGE')""")[0].split("|")
    res["rls"]["identity_schema"] = {"app_role_can_use": priv[0] == "t", "app_role_bypasses_rls": priv[1] == "t",
                                     "app_role_owned_tables": int(priv[2]), "identity_login_can_use": priv[3] == "t"}
    if priv[0] == "t" or priv[1] == "t" or int(priv[2]) != 0 or priv[3] != "t": ok = False

    # 3 audit hash chain
    rows = psql(c, db, user, """select tenant_id, sequence, id, (extract(epoch from occurred_at)*1000000)::bigint,
        actor_id, actor_type, command_type, outcome, coalesce(encode(convert_to(correlation_id,'UTF8'),'hex'),'-'),
        encode(convert_to(details,'UTF8'),'hex'), hash_version, coalesce(encode(previous_hash,'hex'),''), encode(record_hash,'hex')
        from platform.audit_record order by tenant_id, sequence""")
    chain_bad, last, count, tenants = [], {}, 0, set()
    for r in rows:
        f = r.split("|"); t, seq = f[0], int(f[1]); tenants.add(t); count += 1
        corr = None if f[8] == "-" else bytes.fromhex(f[8]).decode()
        details = bytes.fromhex(f[9]).decode(); prev = bytes.fromhex(f[11]) if f[11] else None
        exp_seq, exp_prev = (last[t][0] + 1, last[t][1]) if t in last else (1, None)
        if f[10] != "1" or seq != exp_seq or prev != exp_prev:
            chain_bad.append(f"{t}#{seq}: link")
        h = audit_hash(t, seq, f[2], int(f[3]), f[4], f[5], f[6], f[7], corr, details, prev)
        if h.hex() != f[12]: chain_bad.append(f"{t}#{seq}: hash")
        last[t] = (seq, h)
    res["audit_chain"] = {"records": count, "tenants": len(tenants), "violations": len(chain_bad), "first": chain_bad[:3]}
    if chain_bad: ok = False

    # 4 signatures
    keys = {}
    for r in psql(c, db, user, "select kid, encode(public_key,'hex') from trust.signing_key"):
        k, pk = r.split("|"); keys[k] = bytes.fromhex(pk)
    sigs = psql(c, db, user, "select signature_id, kid, encode(digest,'hex'), encode(signature,'hex') from trust.signature order by signature_id")
    bad_sig = []
    with tempfile.TemporaryDirectory() as d:
        pubs = {}
        for k, spki in keys.items():
            p = os.path.join(d, hashlib.sha256(k.encode()).hexdigest() + ".der"); open(p, "wb").write(spki); pubs[k] = p
        for s in sigs:
            sid, kid, dig, sig = s.split("|")
            if kid not in pubs: bad_sig.append(sid + ": unknown key"); continue
            open(os.path.join(d, "d"), "wb").write(bytes.fromhex(dig)); open(os.path.join(d, "s"), "wb").write(bytes.fromhex(sig))
            r = subprocess.run(["openssl", "pkeyutl", "-verify", "-pubin", "-keyform", "DER", "-inkey", pubs[kid],
                                "-in", os.path.join(d, "d"), "-sigfile", os.path.join(d, "s")], capture_output=True, text=True)
            if "Successfully" not in r.stdout: bad_sig.append(sid)
    res["signatures"] = {"checked": len(sigs), "keys": len(keys), "invalid": len(bad_sig), "first": bad_sig[:3]}
    if bad_sig: ok = False

    # fingerprint (content equality between source and restore)
    # Every base table of the application schemas, read from the catalogue, so a table added by a later migration
    # (for example the retained evidence bytes in memory.evidence_content and assurance.evidence_content) is always
    # compared. bytea columns are included through their text form, so stored evidence bytes are compared exactly.
    fp = {}
    tables = psql(c, db, user, "select table_schema || '.' || table_name from information_schema.tables where table_type = 'BASE TABLE'"
                  " and table_schema in ('platform','trust','assurance','investigation','memory','enrichment','identity','integration','intelligence')"
                  " and table_name <> 'flyway_schema_history' order by 1")
    for tbl in tables:
        try:  # ordered by the row text itself, so the result does not depend on physical order
            fp[tbl] = psql(c, db, user, f"select count(*), coalesce(md5(string_agg(t::text, '' order by t::text)),'-') from {tbl} t")[0]
        except SystemExit:
            fp[tbl] = "unavailable"
    res["fingerprint"] = fp
    res["ok"] = ok
    if fp_out: json.dump(res, open(fp_out, "w"), indent=1, sort_keys=True)
    print(json.dumps(res, indent=1, sort_keys=True))
    sys.exit(0 if ok else 1)

main()
