#!/usr/bin/env python3
"""Turn the spike's JSONL results into a readable table.

Works on device.jsonl (app) and libboxcheck.log (host harness).
"""
import json
import sys


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else "results/device.jsonl"
    rows = []
    with open(path, encoding="utf-8", errors="replace") as handle:
        for line in handle:
            line = line.strip()
            if not line.startswith("{"):
                continue
            try:
                item = json.loads(line)
            except json.JSONDecodeError:
                continue
            if "key" in item:
                rows.append((item["key"], item.get("value")))

    width = max((len(key) for key, _ in rows), default=10)
    for key, value in rows:
        if isinstance(value, (dict, list)):
            value = json.dumps(value, separators=(",", ":"))
        print(f"{key:<{width}}  {value}")


if __name__ == "__main__":
    main()
