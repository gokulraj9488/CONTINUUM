#!/usr/bin/env python3
"""Summarise executed test results from Maven's XML reports.

Usage (after `mvn verify`):
    python tools/test_summary.py

Reads target/surefire-reports (unit and architecture tests) and target/failsafe-reports (integration tests against
real PostgreSQL) and prints a Markdown table per phase plus totals. Numbers come only from the report files.
"""
import glob
import sys
import xml.etree.ElementTree as ET


def read(directory):
    rows = []
    for path in sorted(glob.glob(directory + "/TEST-*.xml")):
        root = ET.parse(path).getroot()
        rows.append(
            (
                root.get("name").replace("com.continuum.", ""),
                int(root.get("tests", 0)),
                int(root.get("failures", 0)),
                int(root.get("errors", 0)),
                int(root.get("skipped", 0)),
                float(root.get("time", 0)),
            )
        )
    return rows


def table(title, rows):
    print(f"### {title}\n")
    print("| Class | Tests | Failures | Errors | Skipped | Time (s) |")
    print("|---|---:|---:|---:|---:|---:|")
    for name, tests, failures, errors, skipped, seconds in rows:
        print(f"| {name} | {tests} | {failures} | {errors} | {skipped} | {seconds:.1f} |")
    totals = [sum(r[i] for r in rows) for i in range(1, 6)]
    print(f"| **Total** | **{totals[0]}** | **{totals[1]}** | **{totals[2]}** | **{totals[3]}** | **{totals[4]:.1f}** |\n")
    return totals


def main():
    unit = read("target/surefire-reports")
    integration = read("target/failsafe-reports")
    if not unit and not integration:
        print("No report files found. Run `mvn verify` first.")
        return 2
    totals = []
    if unit:
        totals.append(table("Unit and architecture tests (surefire)", unit))
    if integration:
        totals.append(table("Integration tests on real PostgreSQL (failsafe)", integration))
    tests = sum(t[0] for t in totals)
    bad = sum(t[1] + t[2] for t in totals)
    print(f"All reports: {tests} tests, {bad} failed or errored.")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
