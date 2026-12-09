#!/usr/bin/env python3
"""Markdown report of a CI run (YAW-224). Standard library only; run it through test-report.sh.

  test-report.py jobs  <jobs.jsonl> [--release-part true|false] [--stack true|false]
      jobs of the run (one JSON object per line, as `gh api .../actions/runs/<id>/jobs --paginate --jq '.jobs[]'`):
      which ran, which were skipped (and why) and which failed (and at which step).
  test-report.py tests <reports-dir> [--max-skipped N]
      totals per module and every skipped test one by one, from the surefire and failsafe XML found under the
      directory (<artifact>/<module>/target/{surefire,failsafe}-reports/TEST-*.xml). A test that appears in two
      artifacts (the functional job repeats the unit tests) is counted once.
"""
import json
import os
import re
import sys
import xml.etree.ElementTree as ET

MARKER = "<!-- yawar-test-report -->"
REPORT_DIR = re.compile(r"(?:^|/)([^/]+)/target/(surefire|failsafe)-reports/")


def cell(text):
    return re.sub(r"\s+", " ", str(text or "")).replace("|", "\\|").strip()


def skip_reason(job, release_part, stack):
    name = job["name"]
    if release_part == "true":
        return "part of the promotion to production: nothing is built or tested (scope output release_part=true)"
    if name in ("e2e", "load") and stack != "true":
        return "no module of the e2e and load stack changed (changes output stack=false)"
    return "a job it needs did not succeed or was skipped"


def jobs_report(path, release_part, stack):
    jobs = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                jobs.append(json.loads(line))
    jobs = [j for j in jobs if j["name"] != "test-report"]
    ran, skipped, failed = [], [], []
    for job in jobs:
        result = job.get("conclusion") or job.get("status")
        if result == "skipped":
            skipped.append((job["name"], skip_reason(job, release_part, stack)))
        elif result in ("failure", "cancelled", "timed_out"):
            bad = [s["name"] for s in job.get("steps", []) if s.get("conclusion") in ("failure", "cancelled", "timed_out")]
            failed.append((job["name"], result, bad[0] if bad else "(no step: the job did not start or timed out)"))
        else:
            ran.append((job["name"], result))
    out = ["### Jobs", ""]
    out.append(f"{len(ran)} passed, {len(failed)} failed, {len(skipped)} skipped.")
    out.append("")
    if failed:
        out += ["**Failed**", "", "| Job | Result | Failed step |", "|---|---|---|"]
        out += [f"| {cell(n)} | {r} | {cell(s)} |" for n, r, s in failed]
        out.append("")
    if skipped:
        out += ["**Skipped**", "", "| Job | Reason |", "|---|---|"]
        out += [f"| {cell(n)} | {cell(r)} |" for n, r in skipped]
        out.append("")
    if ran:
        out += ["**Passed**: " + ", ".join(cell(n) for n, _ in ran), ""]
    return "\n".join(out)


def collect(root):
    """{(module, kind, class, name): (status, message)}"""
    cases = {}
    for dirpath, _, files in os.walk(root):
        for fname in sorted(files):
            if not (fname.startswith("TEST-") and fname.endswith(".xml")):
                continue
            full = os.path.join(dirpath, fname)
            rel = os.path.relpath(full, root).replace(os.sep, "/")
            m = REPORT_DIR.search(rel)
            if m:
                module, kind = m.group(1), m.group(2)
            else:  # artifact with the reports at its root (e2e): the artifact name stands for the module
                module, kind = rel.split("/")[0].replace("-test-reports", ""), "failsafe"
            try:
                tree = ET.parse(full)
            except ET.ParseError:
                cases[(module, kind, fname, "(unreadable XML report)")] = ("error", "report is not valid XML")
                continue
            for tc in tree.iter("testcase"):
                status, message = "passed", ""
                for child in tc:
                    if child.tag in ("failure", "error", "skipped"):
                        status = "failed" if child.tag == "failure" else child.tag
                        lines = (child.text or "").strip().splitlines()
                        message = child.get("message") or (lines[0] if lines else "")
                        break
                key = (module, kind, tc.get("classname", ""), tc.get("name", ""))
                if key not in cases or cases[key][0] == "passed":
                    cases[key] = (status, message)
    return cases


def tests_report(root, max_skipped):
    cases = collect(root)
    if not cases:
        return "### Tests\n\nNo test reports found."
    totals = {}
    for (module, kind, _, _), (status, _) in cases.items():
        t = totals.setdefault(module, dict(tests=0, failed=0, error=0, skipped=0))
        t["tests"] += 1
        if status in t:
            t[status] += 1
    all_ = {k: sum(t[k] for t in totals.values()) for k in ("tests", "failed", "error", "skipped")}
    out = ["### Tests", "",
           f"**{all_['tests']} tests, {all_['failed']} failures, {all_['error']} errors, {all_['skipped']} skipped**", "",
           "| Module | Tests run | Failures | Errors | Skipped |", "|---|---|---|---|---|"]
    for module in sorted(totals):
        t = totals[module]
        out.append(f"| {cell(module)} | {t['tests']} | {t['failed']} | {t['error']} | {t['skipped']} |")
    out.append("")
    bad = sorted((k, v) for k, v in cases.items() if v[0] in ("failed", "error"))
    if bad:
        out += ["**Failed tests**", "", "| Module | Test | Message |", "|---|---|---|"]
        out += [f"| {cell(k[0])} | {cell(k[2].rsplit('.', 1)[-1] + '#' + k[3])} | {cell(v[1])[:200]} |" for k, v in bad[:max_skipped]]
        out.append("")
    skipped = sorted((k, v) for k, v in cases.items() if v[0] == "skipped")
    if skipped:
        out += [f"**Skipped tests ({len(skipped)})**", "", "| Module | Phase | Test | Reason |", "|---|---|---|---|"]
        for k, v in skipped[:max_skipped]:
            out.append(f"| {cell(k[0])} | {k[1]} | {cell(k[2].rsplit('.', 1)[-1] + '#' + k[3])} | {cell(v[1])[:200] or '(no reason: @Disabled or a failed assumption)'} |")
        if len(skipped) > max_skipped:
            out.append(f"| | | ... and {len(skipped) - max_skipped} more (see the job summary) | |")
        out.append("")
    else:
        out += ["No test was skipped.", ""]
    return "\n".join(out)


def main(argv):
    if len(argv) < 3 or argv[1] not in ("jobs", "tests"):
        sys.exit(__doc__)
    opts = {"--release-part": "false", "--stack": "true", "--max-skipped": "100000"}
    rest = argv[3:]
    for i in range(0, len(rest) - 1, 2):
        if rest[i] not in opts:
            sys.exit(f"unknown option {rest[i]}")
        opts[rest[i]] = rest[i + 1]
    if argv[1] == "jobs":
        print(jobs_report(argv[2], opts["--release-part"], opts["--stack"]))
    else:
        print(tests_report(argv[2], int(opts["--max-skipped"])))


if __name__ == "__main__":
    main(sys.argv)
