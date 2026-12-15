#!/usr/bin/env python3
"""CONTINUUM lightweight local performance measurement (AP-4). stdlib only; deliberately small and bounded.
Starts one demonstration sandbox through the console, then issues a fixed number of GET requests per endpoint at stated
concurrency levels, over HTTPS to the hardened local stack, and records latency percentiles, throughput and errors, plus
docker stats and PostgreSQL connection counts before and after. This is a measurement of one machine under test conditions,
NOT a capacity claim. TLS verification is disabled because the local CA is not publicly trusted (loopback only).
Usage: bench.py --base https://localhost:8444 --project continuum-hd --out FILE.json [--n 60] [--levels 1,4,8]"""
import argparse, http.client, json, socket, ssl, statistics, subprocess, sys, threading, time, urllib.parse

def sh(c): return subprocess.run(c, capture_output=True, text=True).stdout.strip()

class _C(http.client.HTTPSConnection):
    """Connects to 127.0.0.1 but presents the name the certificate is for. Resolving "localhost" on this Windows host tries
    ::1 first and adds about 2 s to every new connection (measured: 2.06 s vs 0.03 s), which would swamp the measurement."""
    def connect(self):
        sock = socket.create_connection(("127.0.0.1", self.port), self.timeout)
        self.sock = self._context.wrap_socket(sock, server_hostname=self.host)

def conn(u):
    p = urllib.parse.urlparse(u)
    return _C(p.hostname, p.port, context=ssl._create_unverified_context(), timeout=120)

def req(base, method, path, headers=None):
    c = conn(base); t = time.perf_counter()
    try:
        c.request(method, path, headers=headers or {}); r = c.getresponse(); r.read()
        return r.status, (time.perf_counter() - t) * 1000, r.getheader("Set-Cookie"), r
    except Exception:
        return 0, (time.perf_counter() - t) * 1000, None, None
    finally: c.close()

def pct(v, p):
    s = sorted(v); return round(s[min(len(s) - 1, int(round(p / 100 * (len(s) - 1))))], 1) if s else None

def run(base, path, headers, n, conc):
    lat, codes, lock, idx = [], [], threading.Lock(), [0]
    def worker():
        while True:
            with lock:
                if idx[0] >= n: return
                idx[0] += 1
            st, ms, _, _ = req(base, "GET", path, headers)
            with lock: lat.append(ms); codes.append(st)
    t0 = time.perf_counter(); th = [threading.Thread(target=worker) for _ in range(conc)]
    [t.start() for t in th]; [t.join() for t in th]; wall = time.perf_counter() - t0
    err = sum(1 for c in codes if c == 0 or c >= 500)
    return {"path": path, "concurrency": conc, "requests": n, "wall_s": round(wall, 2), "throughput_rps": round(n / wall, 2),
            "p50_ms": pct(lat, 50), "p95_ms": pct(lat, 95), "p99_ms": pct(lat, 99), "max_ms": round(max(lat), 1),
            "status_counts": {str(k): codes.count(k) for k in sorted(set(codes))}, "errors_5xx_or_failed": err,
            "error_rate": round(err / n, 4)}

def snap(project, env):
    stats = sh(["docker", "stats", "--no-stream", "--format", "{{.Name}} cpu={{.CPUPerc}} mem={{.MemUsage}}"])
    rc = subprocess.run(["docker", "exec", "-e", "PGPASSWORD=" + env, f"{project}-postgres-1", "psql", "-U", "postgres", "-d", "continuum", "-Atc",
         "select count(*) from pg_stat_activity where datname='continuum'"], capture_output=True, text=True)
    return {"docker_stats": stats.splitlines(), "db_connections": rc.stdout.strip()}

def main():
    a = argparse.ArgumentParser(); a.add_argument("--base", required=True); a.add_argument("--project", required=True)
    a.add_argument("--out", required=True); a.add_argument("--n", type=int, default=60); a.add_argument("--levels", default="1,4,8")
    a.add_argument("--pg-password", default=""); a = a.parse_args()
    out = {"started": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "base": a.base, "requests_per_level": a.n, "tls_verification": "disabled (local CA, loopback)"}
    st, ms, cookie, _ = req(a.base, "POST", "/api/demo/start", {"x-continuum-console": "1", "content-length": "0"})
    out["sandbox_start"] = {"status": st, "ms": round(ms)}
    if st != 200 or not cookie: print(json.dumps(out)); sys.exit("sandbox start failed: %s" % st)
    h = {"Cookie": cookie.split(";")[0]}
    out["before"] = snap(a.project, a.pg_password); out["results"] = []
    for path, hh in [("/api/health", {}), ("/api/backend/api/v1/investigations", h), ("/api/backend/api/v1/assurance/runs", h)]:
        req(a.base, "GET", path, hh)   # one warm-up request, not counted
        for lv in [int(x) for x in a.levels.split(",")]:
            r = run(a.base, path, hh, a.n, lv); out["results"].append(r)
            print(f"{path:38} c={lv:<2} rps={r['throughput_rps']:<7} p50={r['p50_ms']:<8} p95={r['p95_ms']:<8} p99={r['p99_ms']:<8} err={r['errors_5xx_or_failed']} {r['status_counts']}", flush=True)
    out["after"] = snap(a.project, a.pg_password)
    json.dump(out, open(a.out, "w"), indent=1)
if __name__ == "__main__": main()
