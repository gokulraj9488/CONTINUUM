#!/usr/bin/env python3
"""CONTINUUM lightweight local monitor (AP-4 D3). Standard library only; no agent, no cloud service, no cost.
It observes one compose project through the Docker CLI and the HTTPS proxy, evaluates alert rules with a
firing/resolved state machine (a rule fires after `for` consecutive failing cycles and resolves after one
passing cycle), and writes alerts to local files only:
  <out>/alerts.jsonl        append-only event log (FIRING / RESOLVED)
  <out>/active-alerts.json  the alerts firing now
  <out>/metrics.prom        the latest values in Prometheus text format (scrapable later if wanted)
Nothing is sent anywhere: notification beyond these files (desktop toast, localhost webhook) is a local
add-on and is NOT configured. It makes no change to the observed stack.

Usage: monitor.py --project continuum-hp --url https://localhost:8443/login --out DIR [--env-file F]
         [--backup-dir D] [--once | --interval 15] [--cycles N] [--set key=value ...]
Thresholds (all overridable with --set): see DEFAULTS. PGPASSWORD for the database checks is read from the
env file (POSTGRES_PASSWORD) and passed to docker exec by name, never on a command line."""
import argparse, json, os, re, shutil, socket, ssl, subprocess, sys, time
from datetime import datetime, timezone

DEFAULTS = {
    "http_timeout_s": 5, "latency_warn_ms": 5000, "cert_min_hours": 2,
    "db_conn_pct": 80, "outbox_lag_s": 120, "backup_max_age_h": 26,
    "tmpfs_pct": 85, "mem_pct": 90, "err_window_s": 120, "err_max": 5,
    "oom_window_s": 300, "disk_min_free_gb": 5, "restart_window_s": 300, "for_default": 2, "for_ContainerRestarted": 1,
}

def sh(cmd, env=None, timeout=60):
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, env=env)
        return r.returncode, r.stdout.strip(), r.stderr.strip()
    except Exception as e:  # a failing probe is itself a signal, never a crash
        return 99, "", str(e)

def docker_inspect(name):
    rc, out, _ = sh(["docker", "inspect", name])
    if rc != 0:
        return None
    return json.loads(out)[0]

def load_env(path):
    env = {}
    if path:
        for line in open(path, encoding="utf-8"):
            if "=" in line and not line.startswith("#"):
                k, v = line.rstrip("\n").split("=", 1); env[k] = v
    return env

class Monitor:
    def __init__(self, a, th):
        self.a, self.th = a, th
        self.env = load_env(a.env_file)
        self.p = a.project
        self.state = {}      # rule -> consecutive failures
        self.firing = {}     # rule -> since
        self.restarts = {}   # container -> baseline restart count
        os.makedirs(a.out, exist_ok=True)
        # alert state survives a monitor restart: an alert already firing is resolved by a later clean pass
        try: self.firing = {r: v["since"] for r, v in json.load(open(os.path.join(a.out, "active-alerts.json"))).items()}
        except Exception: pass

    def name(self, svc): return f"{self.p}-{svc}-1"

    # ---- observations: each returns {rule: (ok, detail)} and metrics ---------------------------------------
    def check_containers(self, m):
        res = {}
        # An OOM kill is only visible in `inspect` until the container restarts, so ask the event log for a window.
        rc, evo, _ = sh(["docker", "events", "--since", f"{int(self.th['oom_window_s'])}s", "--until", "0s", "--filter", "event=oom", "--format", "{{.Actor.Attributes.name}}"], timeout=30)
        ooms = set(evo.split()) if rc == 0 else set()
        for svc in ("postgres", "api", "console", "proxy"):
            d = docker_inspect(self.name(svc))
            running = bool(d and d["State"]["Running"])
            health = (d or {}).get("State", {}).get("Health", {}).get("Status", "none")
            restarts = d["RestartCount"] if d else -1
            oom = bool(d and d["State"].get("OOMKilled")) or self.name(svc) in ooms
            started = (d or {}).get("State", {}).get("StartedAt", "")
            prev = self.restarts.get(svc)
            if prev is None: self.restarts[svc] = (restarts, 0.0, started)  # first sight: no restart observed yet
            elif restarts > prev[0] or (started and started != prev[2]):    # policy restart OR any new start of the process
                self.restarts[svc] = (restarts, time.time(), started)
            count, last, _ = self.restarts[svc]
            recent = last and (time.time() - last) < self.th["restart_window_s"]
            m[f'continuum_container_up{{service="{svc}"}}'] = 1 if running else 0
            m[f'continuum_container_restarts{{service="{svc}"}}'] = restarts
            res[f"ContainerDown:{svc}"] = (running, f"{svc} state running={running} health={health}")
            if svc in ("api", "console", "postgres"):
                res[f"ContainerUnhealthy:{svc}"] = (not running or health in ("healthy", "none", "starting"), f"{svc} health={health}")
            res[f"ContainerRestarted:{svc}"] = (not recent, f"{svc} restarted (count now {restarts}) within the last {int(self.th['restart_window_s'])}s")
            res[f"ContainerOOMKilled:{svc}"] = (not oom, f"{svc} killed for exceeding its memory limit within the last {int(self.th['oom_window_s'])}s" if oom else f"{svc} no OOM kill")
        return res

    def check_https(self, m):
        res, url = {}, self.a.url
        host = re.match(r"https://([^/:]+)(?::(\d+))?", url)
        t0 = time.time(); code = 0
        try:
            ctx = ssl.create_default_context(); ctx.check_hostname = False; ctx.verify_mode = ssl.CERT_NONE  # observe, do not trust
            port = int(host.group(2) or 443)
            with socket.create_connection((host.group(1), port), timeout=self.th["http_timeout_s"]) as s:
                with ctx.wrap_socket(s, server_hostname=host.group(1)) as t:
                    der = t.getpeercert(binary_form=True)
                    t.sendall(f"GET {url.split(str(port),1)[-1] or '/'} HTTP/1.1\r\nHost: {host.group(1)}\r\nConnection: close\r\n\r\n".encode())
                    code = int(t.recv(64).split(b" ")[1])
            hours = cert_hours_left(der)
        except Exception as e:
            code, hours = 0, -1
        ms = (time.time() - t0) * 1000
        m["continuum_https_status"] = code; m["continuum_https_latency_ms"] = round(ms)
        m["continuum_cert_hours_left"] = round(hours, 1)
        res["HttpsDown"] = (200 <= code < 400, f"{url} -> {code}")
        res["HttpsSlow"] = (code == 0 or ms <= self.th["latency_warn_ms"], f"latency {ms:.0f} ms")
        res["CertExpiringSoon"] = (hours < 0 or hours >= self.th["cert_min_hours"], f"certificate valid for {hours:.1f} h more")
        return res

    def pg(self, sql):
        env = dict(os.environ); env["PGPASSWORD"] = self.env.get("POSTGRES_PASSWORD", "")
        rc, out, err = sh(["docker", "exec", "-e", "PGPASSWORD", self.name("postgres"), "psql", "-U", "postgres", "-d", "continuum", "-Atc", sql], env=env, timeout=30)
        return (out if rc == 0 else None)

    def check_db(self, m):
        res = {}
        out = self.pg("select (select count(*) from pg_stat_activity), (select setting::int from pg_settings where name='max_connections')")
        if out is None:
            res["DatabaseUnreachable"] = (False, "psql failed"); return res
        used, mx = map(int, out.split("|")); pct = 100 * used / mx
        m["continuum_db_connections"] = used; m["continuum_db_connections_pct"] = round(pct, 1)
        res["DatabaseUnreachable"] = (True, "ok")
        res["DatabaseConnectionsHigh"] = (pct < self.th["db_conn_pct"], f"{used}/{mx} connections ({pct:.0f}%)")
        lag = self.pg("select coalesce(extract(epoch from (now() - min(available_at)))::int, 0) from platform.outbox where processed_at is null and status not in ('DEAD','FAILED')")
        lag = int(lag) if lag not in (None, "") else 0
        m["continuum_outbox_oldest_pending_s"] = lag
        res["OutboxBacklog"] = (lag < self.th["outbox_lag_s"], f"oldest pending outbox message {lag}s old")
        return res

    def check_errors(self, m):
        since = f"{int(self.th['err_window_s'])}s"
        rc, out, err = sh(["docker", "logs", "--since", since, self.name("api")], timeout=30)
        text = out + "\n" + err
        n5 = len(re.findall(r"status=5\d\d", text)); ne = len(re.findall(r'"level":"ERROR"', text))
        m["continuum_api_5xx_window"] = n5; m["continuum_api_error_logs_window"] = ne
        return {"ApiErrorRate": (n5 + ne <= self.th["err_max"], f"{n5} 5xx responses and {ne} ERROR log lines in the last {since}")}

    def check_resources(self, m):
        res = {}
        for svc in ("api", "console", "proxy"):
            rc, out, _ = sh(["docker", "exec", self.name(svc), "sh", "-c", "df -P /tmp | tail -1"])
            if rc == 0 and out:
                pct = int(out.split()[4].rstrip("%"))
                m[f'continuum_tmpfs_used_pct{{service="{svc}"}}'] = pct
                res[f"TmpfsFull:{svc}"] = (pct < self.th["tmpfs_pct"], f"{svc} /tmp {pct}% used")
        rc, out, _ = sh(["docker", "stats", "--no-stream", "--format", "{{.Name}}|{{.MemPerc}}", self.name("api"), self.name("console"), self.name("postgres")], timeout=40)
        for line in out.splitlines():
            n, p = line.split("|"); pct = float(p.rstrip("%")); svc = n.split("-")[-2]
            m[f'continuum_mem_used_pct{{service="{svc}"}}'] = pct
            res[f"MemoryHigh:{svc}"] = (pct < self.th["mem_pct"], f"{svc} memory {pct:.0f}% of its limit")
        d = self.a.backup_dir or self.a.out
        try:
            free = shutil.disk_usage(d).free / 1e9
            m["continuum_disk_free_gb"] = round(free, 1)
            res["DiskLow"] = (free >= self.th["disk_min_free_gb"], f"{free:.1f} GB free where {d} lives")
        except Exception as e: res["MonitorError:disk"] = (False, str(e)[:120])
        return res

    def check_backup(self, m):
        d = self.a.backup_dir
        if not d: return {}
        files = [os.path.join(d, f) for f in os.listdir(d) if f.endswith(".dump.enc")] if os.path.isdir(d) else []
        age_h = (time.time() - max(os.path.getmtime(f) for f in files)) / 3600 if files else 9999
        m["continuum_backup_age_hours"] = round(age_h, 1)
        return {"BackupStale": (age_h <= self.th["backup_max_age_h"], f"newest backup is {age_h:.1f} h old" if files else "no backup found")}

    def check_integrity(self, m):
        if not self.a.integrity_db: return {}
        here = os.path.dirname(os.path.abspath(__file__))
        env = dict(os.environ); env["PGPASSWORD"] = self.env.get("POSTGRES_PASSWORD", "")
        c, db = self.a.integrity_db.split(":", 1)
        rc, out, err = sh([sys.executable, os.path.join(here, "..", "backup", "verify-db.py"), c, db, "postgres"], env=env, timeout=600)
        m["continuum_integrity_ok"] = 1 if rc == 0 else 0
        try: j = json.loads(out); det = f"audit violations={j['audit_chain']['violations']} invalid signatures={j['signatures']['invalid']} rls gaps={len(j['rls']['not_forced_or_no_policy'])}"
        except Exception: det = (err or out)[:120]
        return {"IntegrityCheckFailed": (rc == 0, det)}

    # ---- evaluation -----------------------------------------------------------------------------------------
    def cycle(self):
        m, res = {}, {}
        for f in (self.check_containers, self.check_https, self.check_db, self.check_errors, self.check_resources, self.check_backup, self.check_integrity):
            try: res.update(f(m))
            except Exception as e: res[f"MonitorError:{f.__name__}"] = (False, str(e)[:120])
        now = datetime.now(timezone.utc).isoformat(timespec="seconds")
        for rule, (ok, detail) in res.items():
            need = int(self.th.get("for_" + rule.split(":")[0], self.th["for_default"]))
            if ok:
                self.state[rule] = 0
                if rule in self.firing:
                    self.emit("RESOLVED", rule, detail, now); del self.firing[rule]
            else:
                self.state[rule] = self.state.get(rule, 0) + 1
                if self.state[rule] >= need and rule not in self.firing:
                    self.firing[rule] = now; self.emit("FIRING", rule, detail, now)
        json.dump({r: {"since": s} for r, s in self.firing.items()}, open(os.path.join(self.a.out, "active-alerts.json"), "w"), indent=1)
        with open(os.path.join(self.a.out, "metrics.prom"), "w") as f:
            for k, v in sorted(m.items()): f.write(f"{k} {v}\n")
        return res

    def emit(self, kind, rule, detail, ts):
        line = json.dumps({"ts": ts, "event": kind, "alert": rule, "detail": detail, "project": self.p})
        open(os.path.join(self.a.out, "alerts.jsonl"), "a").write(line + "\n")
        print(line, flush=True)

def cert_hours_left(der):
    # notAfter of a DER certificate via the openssl CLI (a temp file: binary stdin is unreliable on Windows).
    import tempfile
    with tempfile.TemporaryDirectory() as d:
        f = os.path.join(d, "c.der"); open(f, "wb").write(der)
        p = subprocess.run(["openssl", "x509", "-inform", "DER", "-in", f, "-noout", "-enddate"], capture_output=True, text=True)
    s = p.stdout.strip().split("=", 1)[1]
    end = datetime.strptime(re.sub(r"\s+", " ", s), "%b %d %H:%M:%S %Y %Z").replace(tzinfo=timezone.utc)
    return (end - datetime.now(timezone.utc)).total_seconds() / 3600

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--project", required=True); ap.add_argument("--url", required=True); ap.add_argument("--out", required=True)
    ap.add_argument("--env-file"); ap.add_argument("--backup-dir"); ap.add_argument("--integrity-db", help="container:database to verify (slow)")
    ap.add_argument("--interval", type=float, default=15); ap.add_argument("--cycles", type=int, default=0)
    ap.add_argument("--once", action="store_true"); ap.add_argument("--set", action="append", default=[])
    a = ap.parse_args()
    th = dict(DEFAULTS)
    for kv in a.set:
        k, v = kv.split("=", 1); th[k] = float(v) if re.fullmatch(r"[0-9.]+", v) else v
    mon = Monitor(a, th)
    n = 0
    while True:
        mon.cycle(); n += 1
        if a.once or (a.cycles and n >= a.cycles): break
        time.sleep(a.interval)

if __name__ == "__main__":
    main()
