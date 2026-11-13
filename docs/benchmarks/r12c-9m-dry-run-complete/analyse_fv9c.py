import re, statistics, sys
lines = open("scan-output/resources-fv9c.txt", encoding="utf-8", errors="replace").read().splitlines()
samples = []; cur = None
for l in lines:
    if l.startswith("== "):
        cur = {"t": l[3:], "cpu": None, "used": None, "load": None, "java": {}}; samples.append(cur)
    elif cur is not None:
        if l.startswith("cpu "):
            f = [int(x) for x in l.split()[1:9]]; cur["cpu"] = (sum(f), f[3] + f[4])
        elif l.startswith("Mem:"):
            p = l.split(); cur["used"] = int(p[2]); cur["total"] = int(p[1])
        elif re.match(r"^[\d.]+ [\d.]+ [\d.]+ ", l):
            cur["load"] = float(l.split()[0])
        elif l.startswith("java pid="):
            m = re.match(r"java pid=(\d+) cpuSec=(\d+) wsMB=(\d+)", l)
            cur["java"][int(m.group(1))] = (int(m.group(2)), int(m.group(3)))
# the benchmark JVM is the one with the largest CPU
pid = max({p for s in samples for p in s["java"]}, key=lambda p: max(s["java"].get(p, (0, 0))[0] for s in samples))
vm = []; jv = []; ws = []; mem = []; load = []
for a, b in zip(samples, samples[1:]):
    if a["cpu"] and b["cpu"]:
        dt = b["cpu"][0] - a["cpu"][0]
        if dt > 0:
            vm.append(100.0 * (1 - (b["cpu"][1] - a["cpu"][1]) / dt) * 12)
    if pid in a["java"] and pid in b["java"]:
        jv.append((b["java"][pid][0] - a["java"][pid][0]) / 30.0 * 100)
        ws.append(b["java"][pid][1])
for s in samples:
    if s["used"] is not None: mem.append(s["used"])
    if s["load"] is not None: load.append(s["load"])
def q(v, p): v = sorted(v); return v[min(len(v) - 1, int(len(v) * p))]
def row(n, v, u): return f"{n}: mean {statistics.mean(v):.0f}, p95 {q(v,.95):.0f}, max {max(v):.0f} {u}" if v else f"{n}: no data"
print(f"samples {len(samples)}, {samples[0]['t']} to {samples[-1]['t']}; benchmark JVM pid {pid}")
print(row("Docker VM (PostgreSQL) CPU, percent of one core (12 logical CPUs)", vm, "percent"))
print(row("Docker VM memory used", mem, "MB of 3411"))
print(row("Docker VM load average (1 min)", load, ""))
print(row("Benchmark JVM CPU, percent of one core", jv, "percent"))
print(row("Benchmark JVM working set", ws, "MB"))
