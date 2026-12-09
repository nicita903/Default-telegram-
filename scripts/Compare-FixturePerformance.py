"""Flag changes worth retesting in matched synthetic Android runs."""

import argparse
import json
import re
import statistics
from pathlib import Path


def collect(path):
    results = {}
    for row in json.loads(path.read_text(encoding="utf-8-sig")):
        hwui = "\n".join(row["hwui"])
        startup = "\n".join(row["startup"])
        values = (
            re.search(r"^95th percentile: (\d+)ms", hwui, re.M),
            re.search(r"^Janky frames: \d+ \(([\d.]+)%\)", hwui, re.M),
            re.search(r"^TotalTime: (\d+)", startup, re.M),
        )
        if not all(values):
            raise ValueError(f"{path}: incomplete timing for {row['scenario']} run {row['run']}")
        results.setdefault(row["scenario"], []).append(tuple(float(x.group(1)) for x in values))
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--check", action="store_true", help="Exit 1 when a threshold is exceeded.")
    args = parser.parse_args()
    before, after = collect(args.baseline), collect(args.candidate)
    if before.keys() != after.keys():
        parser.error("Baseline and candidate must contain the same scenarios.")

    flagged = False
    print("| Scenario and metric | Baseline median | Candidate median | Review threshold exceeded |")
    print("|---|---:|---:|---|")
    for name in sorted(before):
        if min(len(before[name]), len(after[name])) < 3 or len(before[name]) != len(after[name]):
            parser.error(f"{name} needs at least three matched trials per build.")
        for index, (label, floor) in enumerate((("P95 ms", 2), ("janky %", 1), ("startup ms", 50))):
            old = statistics.median(row[index] for row in before[name])
            new = statistics.median(row[index] for row in after[name])
            review = new - old > max(floor, old * .2)
            flagged |= review
            print(f"| {name} {label} | {old:g} | {new:g} | {'yes' if review else 'no'} |")
    return int(args.check and flagged)


if __name__ == "__main__":
    raise SystemExit(main())
