#!/usr/bin/env python3
"""Dependency vulnerability scan against the public OSV database (osv.dev).

Usage:
    mvn -q dependency:list -DincludeScope=runtime -DoutputFile=scan-output/runtime-deps.txt
    python tools/osv_scan.py scan-output/runtime-deps.txt [more files ...]

Reads the output of `mvn dependency:list` (lines of the form group:artifact:type:version:scope), queries OSV for
every distinct coordinate, prints each finding with its identifiers and severity, and exits 1 if anything is
reported. This is a coordinate-level check against a public advisory database. It does not analyse reachability,
and it can only report advisories that OSV currently knows about.
"""
import json
import re
import sys
import urllib.error
import urllib.request

OSV_BATCH = "https://api.osv.dev/v1/querybatch"
OSV_VULN = "https://api.osv.dev/v1/vulns/"
LINE = re.compile(r"^\s*([\w.\-]+):([\w.\-]+):([\w.\-]+):(?:([\w.\-]+):)?([\w.\-]+):(\w+)")


def coordinates(path):
    found = {}
    with open(path, encoding="utf-8") as handle:
        for raw in handle:
            parts = raw.strip().split(":")
            if len(parts) < 5 or raw.startswith("["):
                continue
            group, artifact = parts[0], parts[1]
            # group:artifact:type[:classifier]:version:scope
            version, scope = parts[-2], parts[-1].split(" ")[0]
            if not re.match(r"^\d", version):
                continue
            found[(group + ":" + artifact, version)] = scope
    return found


def post(url, payload):
    request = urllib.request.Request(
        url, data=json.dumps(payload).encode(), headers={"Content-Type": "application/json"}
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def get(url):
    with urllib.request.urlopen(url, timeout=60) as response:
        return json.load(response)


def severity(vuln):
    db = vuln.get("database_specific", {})
    if isinstance(db, dict) and db.get("severity"):
        return str(db["severity"])
    for entry in vuln.get("severity", []):
        return entry.get("type", "") + ":" + entry.get("score", "")
    return "UNKNOWN"


def main(paths):
    coords = {}
    for path in paths:
        coords.update(coordinates(path))
    items = sorted(coords.items())
    print(f"Checking {len(items)} distinct dependency coordinates against osv.dev")

    findings = []
    for start in range(0, len(items), 100):
        chunk = items[start:start + 100]
        queries = [
            {"package": {"name": name, "ecosystem": "Maven"}, "version": version} for (name, version), _ in chunk
        ]
        try:
            results = post(OSV_BATCH, {"queries": queries})["results"]
        except urllib.error.URLError as error:
            print(f"ERROR: could not reach osv.dev: {error}")
            return 2
        for ((name, version), scope), result in zip(chunk, results):
            for vuln in result.get("vulns", []):
                findings.append((name, version, scope, vuln["id"]))

    if not findings:
        print("No known vulnerabilities reported by OSV for these coordinates.")
        return 0

    for name, version, scope, vuln_id in sorted(findings):
        try:
            detail = get(OSV_VULN + vuln_id)
            summary = detail.get("summary", "")
            aliases = ",".join(detail.get("aliases", [])[:3])
            sev = severity(detail)
        except urllib.error.URLError:
            summary, aliases, sev = "(details unavailable)", "", "UNKNOWN"
        print(f"{name}:{version} [{scope}] {vuln_id} {aliases} severity={sev} :: {summary}")
    print(f"{len(findings)} advisory match(es).")
    return 1


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(sys.argv[1:]))
