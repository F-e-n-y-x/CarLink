#!/usr/bin/env python3
"""Summarise performance KPIs from an exported CarLink connection log, offline.

The log is the file Diagnostics > Share log writes (carlink-connection-log-*.txt); field logs live
in docs/perf/field/. Prints the device facts, then one block per CarLink session (#s<n>): start,
path, time to first picture, stop time, retries, stalls, the experiment variants and every
PERF stream's percentiles. No adb, no device.

    scripts/perf/analyze.py docs/perf/field/2026-12-01-dolphin.txt [--json]
"""
import argparse
import json
import re
import statistics
import sys
from collections import defaultdict

LINE = re.compile(r"^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})\s+(CP|AA|CL)\s+(\S)\s+(.*)$")
SESSION = re.compile(r"#s(\d+)\s*$")
CONNECTED = re.compile(r"(CARPLAY|ANDROID_AUTO) connected on (.+?) in (\d+) ms")
STOPPED = re.compile(r"(CARPLAY|ANDROID_AUTO) stopped in (\d+) ms")
RETRY = re.compile(r"(CARPLAY|ANDROID_AUTO) retrying at (\S+) \(attempt (\d+), ([A-Z_]+)")
STALL = re.compile(r"^stall: ")
START = re.compile(r"^start (CARPLAY|ANDROID_AUTO) (\S+)")
WARMUP = re.compile(r"Bluetooth warm-up finished in (\d+) ms")
TIMING = re.compile(r"(WIRED_TIMING|WIRELESS_TIMING) (\S+) (?:plug|start)\+(\d+)ms")
PERF = re.compile(r"PERF (\S+) (.*)")
KV = re.compile(r"(\w[\w.-]*)=(\S+)")


def parse(path):
    caps, build, experiments_state = [], {}, []
    sessions = defaultdict(lambda: {
        "engine": None, "transport": None, "path": None, "connected_ms": None, "stopped_ms": None,
        "retries": [], "stalls": 0, "warmup_ms": None, "timing": {}, "exp": None, "perf": defaultdict(list), "events": [],
    })
    current = 0
    with open(path, encoding="utf-8", errors="replace") as f:
        for raw in f:
            raw = raw.rstrip("\n")
            if raw.startswith("PERF caps"):
                caps.append(dict(KV.findall(raw)) | {"_kind": raw.split()[2] if raw.split()[2] == "decoder" else "device"})
                continue
            if raw.startswith("PERF build"):
                build = dict(KV.findall(raw))
                continue
            if raw.startswith("PERF exp state"):
                experiments_state.append(raw[len("PERF exp state "):])
                continue
            m = LINE.match(raw)
            if not m:
                continue
            _, source, _, text = m.groups()
            sm = SESSION.search(text)
            if source == "CL" and sm:
                current = int(sm.group(1))
                text = text[: sm.start()].rstrip()
            s = sessions[current]
            if source == "CL":
                if (x := START.search(text)):
                    s["engine"], s["transport"] = x.group(1), x.group(2)
                elif (x := CONNECTED.search(text)):
                    s["path"], s["connected_ms"] = x.group(2), int(x.group(3))
                elif (x := STOPPED.search(text)):
                    s["stopped_ms"] = int(x.group(2))
                elif (x := RETRY.search(text)):
                    s["retries"].append(f"{x.group(2)}:{x.group(4)}")
                elif STALL.search(text):
                    s["stalls"] += 1
                elif (x := WARMUP.search(text)):
                    s["warmup_ms"] = int(x.group(1))
            if (x := TIMING.search(text)):
                # Keep the first occurrence of each milestone per session.
                s["timing"].setdefault(f"{x.group(1).split('_')[0].lower()}.{x.group(2)}", int(x.group(3)))
            if (x := PERF.search(text)):
                stream, rest = x.group(1), x.group(2)
                if stream == "exp" and rest.startswith("session="):
                    s["exp"] = rest.split(" ", 1)[1] if " " in rest else ""
                elif stream in ("redial", "drop"):
                    # One-off decision lines (cp-reconnect-long, cp-signal-aware-drop), kept as written.
                    s["events"].append(f"{stream} {rest}")
                elif stream not in ("exp", "caps", "build"):
                    metric = rest.split(" ", 1)[0]
                    fields = dict(KV.findall(rest))
                    name = f"{stream}.{metric}"
                    if name == "cp-video.recovery":
                        # Flush and rebuild recoveries are compared, so they are summed apart; -1 means
                        # another recovery came before the picture returned, not a time.
                        name += "." + fields.get("mode", "unknown")
                        if fields.get("back-ms") == "-1":
                            del fields["back-ms"]
                    s["perf"][name].append(fields)
    return caps, build, experiments_state, sessions


def summarise_perf(rows):
    """Median of each per-second p50/p95/p99 and the worst max, over a session."""
    out = {}
    for key in ("p50", "p95", "p99"):
        values = [int(r[key]) for r in rows if r.get(key, "").lstrip("-").isdigit()]
        if values:
            out[key] = int(statistics.median(values))
    maxes = [int(r["max"]) for r in rows if r.get("max", "").lstrip("-").isdigit()]
    if maxes:
        out["max"] = max(maxes)
    # Any other number on a PERF line (a flow or ping counter, a gap in ms): summed over the session.
    # "...-max" gauges take their worst value, "...-min" their lowest, and averages, "...-ms" times and
    # per-window percentiles ("...-p50", "...-p95") their mean. A trailing "ms" on the value is ignored.
    keys = {k for r in rows for k in r} - {"p50", "p95", "p99", "max", "n", "s"}
    number = re.compile(r"^(\d+(?:\.\d+)?)(?:ms)?$")
    for key in sorted(keys):
        values = [float(m.group(1)) for r in rows if (m := number.match(r.get(key, "")))]
        if not values:
            continue
        if key.endswith("-max"):
            out[key] = max(values)
        elif key.endswith("-min"):
            out[key] = min(values)
        elif key.endswith(("-avg", "-ms", "-p50", "-p95")):
            out[key] = round(statistics.mean(values), 1)
        else:
            out[key] = int(sum(values))
        if isinstance(out[key], float) and out[key].is_integer() and not key.endswith(("-avg", "-ms")):
            out[key] = int(out[key])
    out["periods"] = len(rows)
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("log")
    ap.add_argument("--json", action="store_true", help="machine-readable output")
    args = ap.parse_args()
    caps, build, state, sessions = parse(args.log)
    report = {
        "caps": caps, "build": build, "experiments": state,
        "sessions": {
            n: {k: v for k, v in s.items() if k != "perf"} | {"perf": {m: summarise_perf(r) for m, r in s["perf"].items()}}
            for n, s in sorted(sessions.items()) if n > 0
        },
    }
    if args.json:
        json.dump(report, sys.stdout, indent=2, default=str)
        print()
        return
    for c in caps:
        print("caps:", " ".join(f"{k}={v}" for k, v in c.items() if k != "_kind"))
    if build:
        print("build:", " ".join(f"{k}={v}" for k, v in build.items()))
    for line in state:
        print("experiment:", line)
    connected = []
    for n, s in report["sessions"].items():
        head = f"#s{n} {s['engine'] or '?'} {s['transport'] or '?'}"
        parts = [f"path={s['path']}" if s["path"] else "no picture"]
        if s["connected_ms"] is not None:
            parts.append(f"first-picture={s['connected_ms']} ms")
            connected.append((s["engine"], s["transport"], s["connected_ms"]))
        if s["stopped_ms"] is not None:
            parts.append(f"stop={s['stopped_ms']} ms")
        if s["warmup_ms"] is not None:
            parts.append(f"bt-warmup={s['warmup_ms']} ms")
        if s["retries"]:
            parts.append("retries=" + ",".join(s["retries"]))
        if s["stalls"]:
            parts.append(f"stalls={s['stalls']}")
        print(head + ": " + " ".join(parts))
        if s["exp"]:
            print("    " + s["exp"])
        for milestone, ms in s["timing"].items():
            print(f"    {milestone} +{ms} ms")
        for event in s["events"]:
            print(f"    PERF {event}")
        for metric, v in s["perf"].items():
            print(f"    PERF {metric} " + " ".join(f"{k}={x}" for k, x in v.items()))
    if connected:
        print("\nfirst picture by engine/transport (median ms, n):")
        groups = defaultdict(list)
        for engine, transport, ms in connected:
            groups[(engine, transport)].append(ms)
        for (engine, transport), values in sorted(groups.items(), key=lambda kv: str(kv[0])):
            print(f"  {engine} {transport}: {int(statistics.median(values))} ({len(values)})")


if __name__ == "__main__":
    main()
