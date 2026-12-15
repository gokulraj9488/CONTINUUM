#!/usr/bin/env python3
"""CONTINUUM monitoring fault-injection test (AP-4 D3). For each alert it injects a REAL, controlled fault in the
local stack (or, where a real fault would be destructive or impossible, states plainly that the threshold was
lowered), runs the monitor until the alert FIRES, removes the fault, and requires the alert to RESOLVE. A quiet
baseline (no alerts) is required first. Exit 0 only if every case passes. Touches only the named compose project;
the synthetic outbox row and temporary files it creates are removed.
Usage: fault-test.py --project continuum-hd --url https://localhost:8444/demo --env-file F --out DIR [--only NAME ...]
       [--set threshold=value ...]   (applies to every case; a case that lowers a threshold still overrides it)"""
import argparse, json, os, subprocess, sys, tempfile, time

HERE = os.path.dirname(os.path.abspath(__file__))

def sh(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, **kw)

def base_sets(a):
    """Thresholds given with --set apply to every monitor process; a case's own --set comes later and wins."""
    return [x for kv in (a.set or []) for x in ("--set", kv)]

def run_monitor(a, out, extra, cycles, interval=3):
    cmd = [sys.executable, os.path.join(HERE, "monitor.py"), "--project", a.project, "--url", a.url, "--out", out,
           "--env-file", a.env_file, "--cycles", str(cycles), "--interval", str(interval)] + base_sets(a) + extra
    r = sh(cmd, env=os.environ.copy())
    events = [json.loads(l) for l in r.stdout.splitlines() if l.startswith("{")]
    return events, r

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--project", required=True); ap.add_argument("--url", required=True)
    ap.add_argument("--env-file", required=True); ap.add_argument("--out", required=True); ap.add_argument("--only", nargs="*")
    ap.add_argument("--set", action="append", default=[], help="monitor threshold for every case, e.g. http_timeout_s=20 on a slow host (report it)")
    a = ap.parse_args()
    env = {}
    for line in open(a.env_file, encoding="utf-8"):
        if "=" in line: k, v = line.rstrip("\n").split("=", 1); env[k] = v
    os.environ["PGPASSWORD"] = env.get("POSTGRES_PASSWORD", "")
    name = lambda s: f"{a.project}-{s}-1"
    results = []

    def events(out):
        f = os.path.join(out, "alerts.jsonl")
        return [json.loads(l) for l in open(f, encoding="utf-8")] if os.path.exists(f) else []

    def wait_event(out, kind, alert, timeout):
        end = time.time() + timeout
        while time.time() < end:
            hit = [e for e in events(out) if e["event"] == kind and e["alert"] == alert]
            if hit: return hit[0]
            time.sleep(2)
        return None

    def case(title, alert, inject, recover, extra=None, kind="real fault", fire_timeout=120, resolve_timeout=150):
        """One monitor process watches the whole case, so FIRING and RESOLVED come from the same state machine."""
        if a.only and title not in a.only: return
        out = os.path.join(a.out, title); os.makedirs(out, exist_ok=True)
        for f in ("alerts.jsonl", "active-alerts.json"):
            try: os.remove(os.path.join(out, f))
            except FileNotFoundError: pass
        t0 = time.time(); ok = False; why = ""
        cmd = [sys.executable, os.path.join(HERE, "monitor.py"), "--project", a.project, "--url", a.url, "--out", out,
               "--env-file", a.env_file, "--interval", "3"] + base_sets(a) + (extra or [])
        mon = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            time.sleep(8)                      # let the monitor take its first (quiet) readings
            inject()
            fired = wait_event(out, "FIRING", alert, fire_timeout)
            recover()
            resolved = wait_event(out, "RESOLVED", alert, resolve_timeout) if fired else None
            ok = bool(fired and resolved)
            why = ("FIRING '" + fired["detail"] + "'" if fired else "never fired") + ("; RESOLVED after recovery" if resolved else ("; did NOT resolve" if fired else ""))
        except Exception as e:
            why = "error: " + str(e)[:160]
            try: recover()
            except Exception: pass
        finally:
            mon.terminate()
        results.append((title, alert, kind, ok, why, round(time.time() - t0)))
        print(f"{'PASS' if ok else 'FAIL'}  {title:20} {alert:26} [{kind}] ({round(time.time()-t0)}s) {why}", flush=True)

    # --- settle: a stack that was just (re)started may still be warming up; wait (bounded) for one clean reading ---
    for attempt in range(5):
        settle_out = os.path.join(a.out, "settle", str(attempt)); os.makedirs(settle_out, exist_ok=True)
        ev, _ = run_monitor(a, settle_out, [], 1)
        if not [e for e in ev if e["event"] == "FIRING"]: break
        time.sleep(20)

    # --- baseline: a healthy stack raises nothing --------------------------------------------------------------
    base_out = os.path.join(a.out, "baseline"); os.makedirs(base_out, exist_ok=True)
    ev, _ = run_monitor(a, base_out, [], 3)
    fire = [e["alert"] for e in ev if e["event"] == "FIRING"]
    print(("PASS" if not fire else "FAIL") + f"  baseline (3 cycles on a healthy stack)  alerts: {fire or 'none'}", flush=True)
    results.append(("baseline", "(none)", "healthy", not fire, f"alerts: {fire or 'none'}", 0))
    if fire: return finish(results)

    def threshold_case(title, alert, extra):
        """No safe real fault exists: the threshold is lowered so the alert fires, then a second monitor process with the
        NORMAL threshold on the same output directory (alert state is persisted) must emit RESOLVED."""
        if a.only and title not in a.only: return
        out = os.path.join(a.out, title); os.makedirs(out, exist_ok=True)
        for f in ("alerts.jsonl", "active-alerts.json"):
            try: os.remove(os.path.join(out, f))
            except FileNotFoundError: pass
        t0 = time.time()
        ev1, _ = run_monitor(a, out, extra, 3)
        fired = [e for e in ev1 if e["event"] == "FIRING" and e["alert"] == alert]
        ev2, _ = run_monitor(a, out, [], 3)
        resolved = [e for e in ev2 if e["event"] == "RESOLVED" and e["alert"] == alert]
        ok = bool(fired) and bool(resolved)
        why = (f"FIRING '{fired[0]['detail']}'" if fired else "never fired") + ("; RESOLVED at the normal threshold" if resolved else "; did NOT resolve")
        results.append((title, alert, "threshold lowered", ok, why, round(time.time() - t0)))
        print(f"{'PASS' if ok else 'FAIL'}  {title:20} {alert:26} [threshold lowered] ({round(time.time()-t0)}s) {why}", flush=True)

    dk = lambda *c: sh(["docker", *c])
    case("api-stopped", "ContainerDown:api", lambda: dk("stop", name("api")), lambda: (dk("start", name("api")), wait_healthy(name("api"))))
    case("api-crash-restart", "ContainerRestarted:api", lambda: (dk("kill", name("api")), time.sleep(6), dk("start", name("api"))),  # crash, then the process is started again
         
         lambda: (wait_healthy(name("api")), time.sleep(1)), extra=["--set", "restart_window_s=25"])
    case("database-stopped", "DatabaseUnreachable", lambda: dk("stop", name("postgres")), lambda: (dk("start", name("postgres")), wait_healthy(name("postgres")), wait_healthy(name("api"), 90)))
    case("proxy-stopped", "HttpsDown", lambda: dk("stop", name("proxy")), lambda: dk("start", name("proxy")))
    case("console-stopped", "ContainerDown:console", lambda: dk("stop", name("console")), lambda: (dk("start", name("console")), wait_healthy(name("console"))))

    def fill(): dk("exec", name("api"), "sh", "-c", "dd if=/dev/zero of=/tmp/fill bs=1M count=115 2>/dev/null")
    case("tmpfs-full", "TmpfsFull:api", fill, lambda: dk("exec", name("api"), "rm", "-f", "/tmp/fill"))

    # outbox backlog: one synthetic, stuck (PROCESSING, locked), long-pending message (removed afterwards)
    def psql(sql): return sh(["docker", "exec", "-e", "PGPASSWORD", name("postgres"), "psql", "-U", "postgres", "-d", "continuum", "-Atc", sql])
    def outbox_in():
        r = psql("set session_replication_role=replica; insert into platform.outbox (tenant_id,id,aggregate_type,aggregate_id,event_type,partition_key,payload,created_at,available_at,status,attempts,locked_until) "
                 "select id, gen_random_uuid(),'monitor-test','fault-injection','monitor.fault','p','{}'::jsonb, now()-interval '1 hour', now()-interval '1 hour','PROCESSING',1, now()+interval '1 hour' from platform.tenant limit 1")
        if r.returncode: raise RuntimeError("outbox insert: " + r.stderr[:120])
    def outbox_out(): psql("set session_replication_role=replica; delete from platform.outbox where aggregate_type='monitor-test'")
    case("outbox-backlog", "OutboxBacklog", outbox_in, outbox_out, extra=["--set", "outbox_lag_s=60"])

    # stale backup: a directory whose newest backup is 3 days old
    bd = tempfile.mkdtemp(prefix="cv-bk-mon-"); f = os.path.join(bd, "continuum-old.dump.enc"); open(f, "wb").write(b"x")
    old = time.time() - 3 * 86400; os.utime(f, (old, old))
    case("backup-stale", "BackupStale", lambda: None, lambda: os.utime(f, None), extra=["--backup-dir", bd])
    # threshold-driven cases: no safe real fault exists, so the threshold is moved (stated in the result)
    # threshold-driven cases: the alert must fire at the moved threshold. Resolution is shown by a monitor with the
    # normal threshold on the same output directory not raising it (a firing alert is only closed by a RESOLVED event, so
    # these two are reported as FIRING-only and labelled).

    # --- the five rule families that were previously untested --------------------------------------------------------
    def api_errors():
        dk("stop", name("postgres"))
        for _ in range(10):   # requests that need the database fail with 5xx while it is down
            dk("exec", name("api"), "wget", "-qO-", "-T", "3", "--post-data=", "http://127.0.0.1:8080/api/v1/demo/sandboxes")
    case("api-error-rate", "ApiErrorRate", api_errors,
         lambda: (dk("start", name("postgres")), wait_healthy(name("postgres")), wait_healthy(name("api"), 90)),
         extra=["--set", "err_window_s=60"], fire_timeout=150, resolve_timeout=240)
    case("container-unhealthy", "ContainerUnhealthy:console", lambda: dk("pause", name("console")), lambda: dk("unpause", name("console")),
         fire_timeout=300, resolve_timeout=240)
    # OOM: the console's memory limit is lowered below its working set so the kernel kills it for real; the limit is restored after.
    case("container-oom-killed", "ContainerOOMKilled:console",
         lambda: dk("update", "--memory", "24m", "--memory-swap", "24m", name("console")),
         lambda: (dk("update", "--memory", "768m", "--memory-swap", "1536m", name("console")), wait_healthy(name("console"))),
         extra=["--set", "oom_window_s=45"], fire_timeout=90, resolve_timeout=200)
    threshold_case("https-slow", "HttpsSlow", ["--set", "latency_warn_ms=1"])
    threshold_case("db-connections-high", "DatabaseConnectionsHigh", ["--set", "db_conn_pct=1"])
    threshold_case("cert-expiry", "CertExpiringSoon", ["--set", "cert_min_hours=100000"])
    threshold_case("disk-low", "DiskLow", ["--set", "disk_min_free_gb=100000"])
    threshold_case("memory-high", "MemoryHigh:api", ["--set", "mem_pct=0.001"])

    # integrity failure: a scratch copy of the database is tampered (an audit row's details), the verifier-backed alert must
    # fire, the row is restored, and the alert must resolve. Needs the API stopped while the copy is made (template).
    if not a.only or "integrity-failure" in a.only:
        pgx = lambda db, sql: sh(["docker", "exec", "-e", "PGPASSWORD", name("postgres"), "psql", "-U", "postgres", "-d", db, "-Atc", sql])
        dk("stop", name("api")); pgx("postgres", "drop database if exists cv_integ")
        r = pgx("postgres", "create database cv_integ template continuum")
        dk("start", name("api"))
        if r.returncode: results.append(("integrity-failure", "IntegrityCheckFailed", "real fault", False, "copy failed: " + r.stderr[:100], 0)); print("FAIL  integrity-failure copy:", r.stderr[:100]); return finish(results)
        row = pgx("cv_integ", "select tenant_id||'|'||sequence||'|'||details from platform.audit_record order by occurred_at limit 1").stdout.strip()
        tid, seq, det = row.split("|", 2)
        where = f"tenant_id='{tid}' and sequence={seq}"
        def tamper(): pgx("cv_integ", f"set session_replication_role=replica; update platform.audit_record set details=details||' ' where {where}")
        def revert(): pgx("cv_integ", f"set session_replication_role=replica; update platform.audit_record set details=rtrim(details) where {where}")
        case("integrity-failure", "IntegrityCheckFailed", tamper, revert, extra=["--integrity-db", name("postgres") + ":cv_integ"], fire_timeout=400, resolve_timeout=400)
        pgx("postgres", "drop database if exists cv_integ")

    finish(results)

def wait_healthy(c, tries=60):
    for _ in range(tries):
        r = sh(["docker", "inspect", "-f", "{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}", c])
        if r.stdout.strip() in ("healthy", "running"): return
        time.sleep(3)

def finish(results):
    bad = [r for r in results if not r[3]]
    print(f"\n{len(results) - len(bad)} of {len(results)} cases passed")
    sys.exit(1 if bad else 0)

main()
