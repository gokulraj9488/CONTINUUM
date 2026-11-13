"""Read-only progress monitor for the 9M benchmark (fvC).

Touches nothing the benchmark uses: reads run.log, asks `docker stats`/`tasklist`
for resource figures and runs ONE cheap catalogue query (planner statistics,
database size, session count). It never counts rows and never writes to the
benchmark's database. Output: fvC/progress.log (full reports) and
fvC/progress-notify.log (one line per report or event).
"""
import datetime as dt
import json
import os
import re
import subprocess
import sys
import time

FVC = r"C:\Users\ADMIN\AppData\Local\Temp\claude\a5609fa284a3ea5b\36da276d-028f-4974-84d5-649c2d9dc72c\scratchpad\fvC"
RUNLOG = os.path.join(FVC, "run.log")
PROGRESS = os.path.join(FVC, "progress.log")
NOTIFY = os.path.join(FVC, "progress-notify.log")
STATE = os.path.join(FVC, "monitor-state.json")
JAVA_PID = int(sys.argv[1]) if len(sys.argv) > 1 else 22580
EVENTS = 9_000_000
FACTS_PER_EVENT = 1.592  # measured at 1M (1,592,285 facts); an estimate for 9M
EXPECTED_FACTS = int(EVENTS * FACTS_PER_EVENT)
TOTAL_SLICES = 360
IST = dt.timezone(dt.timedelta(hours=5, minutes=30))
INTERVAL = 3600
POLL = 30


def now():
    return dt.datetime.now(IST)


def stamp(t=None):
    return (t or now()).strftime("%Y-%m-%d %H:%M:%S IST")


def run(cmd, timeout=40):
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, shell=isinstance(cmd, str))
        return r.stdout.strip()
    except Exception as e:  # noqa: BLE001 - a monitor must never die
        return f"ERR {e}"


def write(path, text):
    with open(path, "a", encoding="utf-8", newline="\n") as f:
        f.write(text + "\n")


def tail_log(max_bytes=3_000_000):
    try:
        size = os.path.getsize(RUNLOG)
        with open(RUNLOG, "rb") as f:
            if size > max_bytes:
                f.seek(size - max_bytes)
            return f.read().decode("utf-8", "replace")
    except OSError:
        return ""


def head_log():
    try:
        with open(RUNLOG, "rb") as f:
            return f.read(60000).decode("utf-8", "replace")
    except OSError:
        return ""


def pid_alive(pid):
    return str(pid) in run(f'tasklist /FI "PID eq {pid}" /FO CSV /NH')


def java_stats(pid):
    out = run(["powershell", "-NoProfile", "-Command",
               f"$p=Get-Process -Id {pid} -ErrorAction SilentlyContinue; if($p){{'{{0}} {{1}}' -f [math]::Round($p.CPU,1),[math]::Round($p.WorkingSet64/1MB)}}"])
    m = re.match(r"([\d.]+) (\d+)", out or "")
    return (float(m.group(1)), int(m.group(2))) if m else (None, None)


def pg_container():
    return run('docker ps --filter ancestor=postgres:16.4-alpine --format "{{.Names}}"').split("\n")[0].strip()


def pg_stats(name):
    stats = run(f'docker stats --no-stream --format "{{{{.CPUPerc}}}} {{{{.MemUsage}}}}" {name}')
    sql = ("select coalesce((select n_live_tup from pg_stat_user_tables where relname='fact' and schemaname='memory'),0),"
           "pg_database_size('continuum'),"
           "(select count(*) from pg_stat_activity where datname='continuum'),"
           "(select count(*) from pg_stat_activity where datname='continuum' and state='active')")
    q = run(f'docker exec {name} psql -U postgres -d continuum -Atc "{sql}"')
    parts = q.split("|")
    if len(parts) == 4 and all(p.strip().isdigit() for p in parts):
        return stats, int(parts[0]), int(parts[1]), int(parts[2]), int(parts[3])
    return stats, None, None, None, None


def parse_ts(line):
    m = re.match(r"(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d+)([+-]\d\d:\d\d)", line)
    if not m:
        return None
    try:
        return dt.datetime.fromisoformat(m.group(1)[:26] + m.group(2))
    except ValueError:
        return None


def fmt_dur(seconds):
    if seconds is None:
        return "unknown"
    seconds = int(seconds)
    return f"{seconds // 3600} h {seconds % 3600 // 60:02d} min"


def load_state():
    try:
        with open(STATE, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def save_state(s):
    with open(STATE, "w", encoding="utf-8") as f:
        json.dump(s, f)


def analyse(text):
    info = {"loaded": None, "dry_start": None, "dry_finish": None, "progress": [], "errors": [], "build": None, "tests": None}
    for line in text.splitlines():
        if "History loaded in" in line:
            info["loaded"] = line.split("FullVolumeDryRunIT")[-1].strip(" :")
        elif "Dry-run of R-ACCESS" in line:
            info["dry_start"] = (parse_ts(line), line.split(":", 3)[-1].strip() if False else line[line.find("Dry-run of"):])
        elif "Dry-run finished" in line:
            info["dry_finish"] = line[line.find("Dry-run finished"):]
        elif "dry-run progress:" in line:
            m = re.search(r"progress: (\d+)/(\d+) slices, (\d+) evaluations", line)
            t = parse_ts(line)
            if m and t:
                info["progress"].append((t, int(m.group(1)), int(m.group(3))))
        elif re.search(r"\bERROR\b|BUILD FAILURE|AssertionError|Tests run:.*(Failures: [1-9]|Errors: [1-9])|OutOfMemory", line):
            info["errors"].append(line.strip()[:220])
        if "BUILD SUCCESS" in line:
            info["build"] = "SUCCESS"
        elif "BUILD FAILURE" in line:
            info["build"] = "FAILURE"
        m = re.search(r"Tests run: \d+, Failures: \d+, Errors: \d+, Skipped: \d+", line)
        if m:
            info["tests"] = m.group(0)
    return info


def report(kind, st, prev):
    t = now()
    text = tail_log()
    head = head_log()
    info = analyse(text)
    m = re.search(r"Date: (\S+)Z", head)
    started = None
    if m:
        started = dt.datetime.fromisoformat(m.group(1)[:26]).replace(tzinfo=dt.timezone.utc).astimezone(IST)
    elapsed = (t - started).total_seconds() if started else None
    alive = pid_alive(JAVA_PID)
    cpu_s, ws = java_stats(JAVA_PID) if alive else (None, None)
    name = pg_container()
    pg, facts, dbsize, conns, active = pg_stats(name) if name else ("container missing", None, None, None, None)

    lines = [f"CONTINUUM - 9M DRY-RUN PROGRESS  [{kind}]", f"Timestamp: {stamp(t)}"]
    phase = "LOADING HISTORY"
    if info["dry_finish"] or info["build"]:
        phase = "FINISHED (" + (info["build"] or "see log") + ")"
    elif info["dry_start"]:
        phase = "DRY-RUN"
    elif not alive:
        phase = "PROCESS NOT RUNNING"
    lines.append(f"Phase: {phase}; benchmark JVM pid {JAVA_PID} {'alive' if alive else 'NOT RUNNING'}; elapsed since start {fmt_dur(elapsed)}")

    summary = f"{stamp(t)} {kind} phase={phase}"
    if not info["dry_start"]:
        if facts is not None:
            pct = 100.0 * facts / EXPECTED_FACTS
            lines.append(f"Load: about {facts:,} of about {EXPECTED_FACTS:,} facts ({pct:.1f} percent). Facts is a planner estimate (the load commits in large COPY chunks) and the expected total is {FACTS_PER_EVENT} per event measured at 1M, not exact")
            rate_all = facts / elapsed * 60 if elapsed else None
            rate_hr = None
            if prev.get("facts") is not None and prev.get("ts"):
                dtm = t.timestamp() - prev["ts"]
                if dtm > 60:
                    rate_hr = (facts - prev["facts"]) / dtm * 60
            use = rate_hr if rate_hr and rate_hr > 0 else rate_all
            lines.append(f"Load rate: {rate_hr:,.0f} facts/min since last report; {rate_all:,.0f} facts/min since start" if rate_hr else f"Load rate: {rate_all:,.0f} facts/min since start" if rate_all else "Load rate: unknown")
            eta = (EXPECTED_FACTS - facts) / use * 60 if use and use > 0 else None
            lines.append(f"Estimated remaining load: {fmt_dur(eta)} (linear; indexes grow, so it may be slower). Dry-run duration unknown until it starts")
            summary += f" load={pct:.0f}% facts~{facts:,} eta_load~{fmt_dur(eta)}"
        lines.append("Slices: 0 of 360 (0.0 percent); evaluations: 0. The dry-run has not started")
    else:
        ds_ts = info["dry_start"][0]
        lines.append(f"Dry-run: {info['dry_start'][1][:200]}")
        lines.append(f"History: {info['loaded'] or 'load line not found'}"[:400])
        prog = info["progress"]
        if prog:
            lt, ls, le = prog[-1]
            lines.append(f"Slices completed: {ls} of {TOTAL_SLICES} ({100.0 * ls / TOTAL_SLICES:.1f} percent); remaining {TOTAL_SLICES - ls}")
            lines.append(f"Evaluations so far: {le:,} (total expected for 9M is NOT established, so no evaluation percentage)")
            cur = None
            if len(prog) >= 2:
                a, b = prog[-2], prog[-1]
                dtm = (b[0] - a[0]).total_seconds()
                cur = (b[2] - a[2]) / dtm if dtm > 0 else None
            hour = None
            ref = None
            for p in prog:
                if (lt - p[0]).total_seconds() >= 3600:
                    ref = p
            if ref is None:
                ref = prog[0]
            dtm = (lt - ref[0]).total_seconds()
            if dtm > 0:
                hour = (le - ref[2]) / dtm
                slice_rate = (ls - ref[1]) / dtm
                eta = (TOTAL_SLICES - ls) / slice_rate if slice_rate > 0 else None
            else:
                eta = None
            lines.append(f"Throughput: current (last two log points) {cur:.1f} evals/s; latest hour window {hour:.1f} evals/s" if cur is not None and hour is not None else "Throughput: not enough progress points yet")
            lines.append(f"Estimated remaining: {fmt_dur(eta)} by slice rate over the window (later slices cover more history and may be slower; evaluation total unknown)")
            lines.append(f"Last progress log line: {stamp(lt)}")
            summary += f" slices={ls}/360 ({100.0 * ls / TOTAL_SLICES:.1f}%) evals={le:,} eta~{fmt_dur(eta)}"
        else:
            lines.append("Slices completed: 0 of 360 so far (no progress line yet; one is logged every 20 slices)")
            summary += " slices=0/360"
        if info["dry_finish"]:
            lines.append(info["dry_finish"][:400])
    jcpu = None
    if cpu_s is not None and prev.get("cpu_s") is not None and prev.get("ts"):
        dtm = t.timestamp() - prev["ts"]
        if dtm > 60:
            jcpu = (cpu_s - prev["cpu_s"]) / dtm * 100
    lines.append(f"PostgreSQL container {name}: {pg}")
    lines.append(f"Application JVM: working set {ws} MB; CPU {f'{jcpu:.0f} percent of one core since last report' if jcpu is not None else 'baseline set'}; total CPU {cpu_s} s")
    lines.append(f"Database: size {dbsize / 1e9:.2f} GB; sessions {conns} ({active} active)" if dbsize is not None else "Database: stats unavailable")
    errs = info["errors"]
    lines.append(f"Errors in run.log: {len(errs)}" + ("" if not errs else "; last: " + errs[-1]))
    lines.append("Failed slices and retries: none logged (a failed slice would fail the run)" if not errs else "Failed slices and retries: see errors above")
    lines.append("Live mutation: asserted by the run at the end (facts, derived conclusions, findings, finding versions and outbox unchanged); not verifiable earlier. The dry-run writes nothing live by design")
    summary += f" errors={len(errs)}"
    write(PROGRESS, "\n".join(lines) + "\n" + "-" * 78)
    write(NOTIFY, summary)
    st["facts"] = facts
    st["cpu_s"] = cpu_s
    st["ts"] = t.timestamp()
    return info, alive


def main():
    write(PROGRESS, f"monitor started {stamp()} (pid {os.getpid()}); watching java pid {JAVA_PID}; report every {INTERVAL // 60} min")
    st = load_state() if False else {}
    seen = set()
    last_report = 0.0
    while True:
        try:
            if time.time() - last_report >= INTERVAL:
                info, alive = report("HOURLY", st, st)
                last_report = time.time()
                for k in ("loaded", "dry_start", "dry_finish"):
                    if info[k]:
                        seen.add(k)
            else:
                text = tail_log()
                info = analyse(text)
                alive = pid_alive(JAVA_PID)
                if info["loaded"] and "loaded" not in seen:
                    seen.add("loaded")
                    report("EVENT: HISTORY LOAD FINISHED", st, st)
                if info["dry_start"] and "dry_start" not in seen:
                    seen.add("dry_start")
                    report("EVENT: DRY-RUN STARTED", st, st)
                if info["dry_finish"] and "dry_finish" not in seen:
                    seen.add("dry_finish")
                    report("EVENT: DRY-RUN FINISHED (assertions still running)", st, st)
                if not alive and not info["build"]:
                    missed = st.get("missed", 0) + 1
                    st["missed"] = missed
                else:
                    st["missed"] = 0
                if (info["build"] or st.get("missed", 0) >= 4) and "end" not in seen:
                    seen.add("end")
                    ok = info["build"] == "SUCCESS"
                    report("EVENT: BENCHMARK COMPLETE (build SUCCESS; verify every assertion)" if ok else
                           "EVENT: BENCHMARK FAILED OR STOPPED (build not successful or process gone)", st, st)
                    write(PROGRESS, "monitor exiting after terminal event")
                    return
        except Exception as e:  # noqa: BLE001
            write(PROGRESS, f"monitor error (continuing): {e}")
        time.sleep(POLL)


if __name__ == "__main__":
    main()
