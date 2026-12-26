"""Offline audit for a single synthetic, uninterrupted GPS ride on a test AVD.

Uses Python 3.10+ standard library only. By default prints counts, no files, paths or coordinates.
See README.md for capture format and limitations.
"""

import argparse
import csv
import json
import math
import re
import sqlite3
import sys
from bisect import bisect_left, bisect_right
from collections import Counter, defaultdict
from contextlib import closing
from itertools import pairwise
from operator import itemgetter
from pathlib import Path
from statistics import median

MS = 1_000_000

PRE_REJECT = {"accuracy", "invalid_or_stale_clock", "duplicate_or_previous_segment", "invalid_coordinates"}


class AuditError(ValueError):
    """Safe to display: only static messages from this script."""


def require(ok, msg):
    if not ok:
        raise AuditError(msg)


def reliable(x):
    return x["speed"] is not None and 1 < x["speed"] <= 40 and x["error"] is not None and 0 <= x["error"] <= 1


class Clock:
    """Replay the recording gate, independent of app and listener receipt times."""

    def __init__(self):
        self.seen = self.anchor = self.selected = self.slot = -1
        self.moving = False

    def skip(self, x):
        t = x["stamp"]
        diff = t - self.seen
        if diff <= 0:
            return "nonmonotonic"
        self.seen = t
        if self.selected < 0 or diff >= 900:
            self.anchor = t
            slot = 0
        else:
            seconds, phase = divmod(t - self.anchor, 1000)
            slot = seconds + int(phase >= (800 if diff >= 800 else 900))
            if slot <= self.slot:
                return "same_slot"
            elapsed = t - self.selected
            relax = self.moving and reliable(x) and diff == elapsed and elapsed >= 650
            if elapsed < 800 and not relax:
                return "min_spacing"
        self.selected, self.slot, self.moving = t, slot, reliable(x)
        return None


def dist(a, b):
    phi = math.radians((a["lat"] + b["lat"]) * 0.5)
    f = 1 / 298.257223563
    e = f * (2 - f)
    v = 1 - e * math.sin(phi) ** 2
    return 6378137 * math.hypot(
        (1 - e) * math.radians(b["lat"] - a["lat"]) / v**1.5,
        math.cos(phi) * math.radians(b["lon"] - a["lon"]) / math.sqrt(v),
    )


def stats(values):
    a = sorted(values)
    if not a:
        return {"n": 0}
    return {
        k: round(v, 3)
        for k, v in {
            "n": len(a),
            "min": a[0],
            "median": median(a),
            "p95": a[math.ceil(len(a) * 0.95) - 1],
            "max": a[-1],
        }.items()
    }


def readcsv(path):
    with path.open(encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def concat(values):
    return "|".join(map(str, values))


def match_key(x):
    return x["stamp"], x["lat"], x["lon"]


def coords(x):
    return x["lat"], x["lon"]


def positions_near(points, radius_m):
    """Index the larger coordinate span once for long, straight emulator runs."""
    if not points:
        return lambda fix: iter(())
    key = max(("lat", "lon"), key=lambda k: max(x[k] for x in points) - min(x[k] for x in points))
    ordered = sorted(points, key=itemgetter(key))
    values = [x[key] for x in ordered]
    delta = radius_m / 110_000
    if key == "lon":
        delta /= max(1e-12, math.cos(math.radians(max(abs(x["lat"]) for x in points) + delta)))

    def neighbors(fix):
        lo = bisect_left(values, fix[key] - delta)
        hi = bisect_right(values, fix[key] + delta)
        return (point for point in ordered[lo:hi] if dist(point, fix) < radius_m)

    return neighbors


def mark_freeze(rows):
    prev = None
    for x in rows:
        x["frozen"] = bool(
            prev and (x["speed"] or 0) > 1 and (prev["speed"] or 0) > 1 and coords(prev) == coords(x)
        )
        prev = x


def stream(rows):
    return {
        "count": len(rows),
        "unique_timestamps": len({x["ns"] for x in rows}),
        "unique_coordinates": len({coords(x) for x in rows}),
        "unique_moving_coordinates": len({coords(x) for x in rows if (x["speed"] or 0) > 1}),
        "frozen_moving": len([x for x in rows if x["frozen"]]),
        "measurement_interval_ms": stats((b["ns"] - a["ns"]) / MS for a, b in pairwise(rows)),
        "delivery_ms": stats((x["arrival"] - x["ns"]) / MS for x in rows),
    }


def intersection(a, b):
    left = {x["ns"]: x for x in a}
    right = {x["ns"]: x for x in b}
    common = sorted(left.keys() & right.keys())
    only_left = [left[i] for i in sorted(left.keys() - right.keys())]
    coincident = positions_near(b, 0.001)
    return {
        "both": len(common),
        "only_left": len(left.keys() - right.keys()),
        "only_right": len(right.keys() - left.keys()),
        "only_left_ns": sorted(left.keys() - right.keys()),
        "only_right_ns": sorted(right.keys() - left.keys()),
        "only_left_frozen": sum(x["frozen"] for x in only_left),
        "only_left_coordinate_absent_from_right": sum(not any(coincident(x)) for x in only_left),
        "different_coordinate_ns": [i for i in common if dist(left[i], right[i]) > 0.001],
        "right_minus_left_arrival_ms": stats((right[i]["arrival"] - left[i]["arrival"]) / MS for i in common),
    }


def collect(d, ride_id):
    # Accept either a filtered export or concatenated diagnostic ring files.
    events = []
    with (d / "events.jsonl").open(encoding="utf-8-sig") as logs:
        for line in logs:
            if not line.strip():
                continue
            item = json.loads(line)
            if (
                item.get("detailed")
                and item.get("rideId") is not None
                and (ride_id is None or item["rideId"] == ride_id)
                and item.get("action") in {"fix_received", "fix_accepted", "fix_rejected", "sample_sources"}
            ):
                events.append(item)
    events.sort(key=lambda e: e["seq"])
    require(len({e["session"] for e in events}) == len({e["rideId"] for e in events}) == 1, "Mixed rides")
    require(all(a["seq"] < b["seq"] for a, b in pairwise(events)), "Duplicate seq")
    version = events[0]["appVersion"].split("-")[-1]
    rid = events[0]["rideId"]
    db = d / "saved.sqlite"
    for suffix in ("-wal", "-journal"):
        p = Path(str(db) + suffix)
        require(not p.exists() or not p.stat().st_size, "Unmerged SQLite sidecar")
    with closing(sqlite3.connect(db.resolve(strict=True).as_uri() + "?mode=ro&immutable=1", uri=True)) as c:
        c.row_factory = sqlite3.Row
        c.execute("PRAGMA query_only=ON")
        c.execute("PRAGMA temp_store=MEMORY")
        ride = c.execute(
            "SELECT * FROM rides WHERE id=? AND state='saved' AND isSimulated=0", (rid,)
        ).fetchone()
        require(ride is not None, "Saved ride not found in database")
        ride = dict(ride)
        samples = [
            dict(x) for x in c.execute("SELECT * FROM samples WHERE ride=? ORDER BY time,rowid", (rid,))
        ]
        blocks = [
            tuple(x)
            for x in c.execute("SELECT time,running FROM events WHERE ride=? ORDER BY time,rowid", (rid,))
        ]
    require(
        blocks == [(ride["start"], 1), (ride["start"] + ride["active"], 0)] and ride["segment"] == 1,
        "Expected single uninterrupted recording",
    )
    traces = {"passive": [], "500ms": []}
    for x in readcsv(d / "trace.csv"):
        n = int(x["elapsed_ns"])
        traces[x["kind"]].append(
            {
                "ns": n,
                "stamp": n // MS,
                "arrival": int(x["arrival_ns"]),
                "wall": int(x["wall_ms"]),
                "lat": float(x["lat"]),
                "lon": float(x["lon"]),
                "speed": float(x["mps"]),
            }
        )
    for kind, rows in traces.items():
        require(rows and all(a["ns"] <= b["ns"] for a, b in pairwise(rows)), "Missing or unordered " + kind)
        mark_freeze(rows)
    app, ticks, paused = [], [], []
    current = None
    for e in events:
        t, f = e["action"], e["fields"]
        if t == "fix_received":
            n = f["fixElapsedNanos"]
            current = {
                "ns": n,
                "stamp": n // MS,
                "arrival": f["receivedElapsedNanos"],
                "seq": e["seq"],
                "lat": f["lat"],
                "lon": f["lon"],
                "speed": f["speedMps"],
                "error": f["speedAccuracyMps"],
                "status": "unresolved",
                "step": 0,
            }
            (app if f["requestedIntervalMs"] == 500 else paused).append(current)
        elif t in ("fix_accepted", "fix_rejected"):
            if f.get("deferred"):
                current = next(x for x in reversed(app) if x["stamp"] == f["fixElapsedMs"])
            require(current and current["status"] == "unresolved", "Unpaired disposition")
            current["deferred"] = f.get("deferred", False)
            current["decision_seq"] = e["seq"]
            if t == "fix_accepted":
                require(f["fixElapsedMs"] == current["stamp"], "Acceptance time mismatch")
                current["status"] = "accepted"
                current["step"] = f["meters"]
                current["recording"] = f["recording"]
            else:
                current["status"] = f["reason"]
        elif t == "sample_sources":
            ticks.append(e)
    require(len(ticks) == len(samples), "Sample sources incomplete")
    require(all(x.get("recording", True) for x in app), "500ms input outside recording")
    mark_freeze(app)
    # The recorder translates exact (integer ms) monotonic measurements to its own ride clock.
    # Find the translation by majority vote on unique, exact coordinate pairs, then validate ALL.
    locations = defaultdict(list)
    for x in app:
        locations[coords(x)].append(x)
    votes = Counter(
        locations[coords(s)][0]["stamp"] - s["fixObservedMs"] + ride["start"]
        for s in samples
        if s["fixObservedMs"] and len(locations[coords(s)]) == 1
    )
    require(votes, "No unique-coordinate epoch anchors")
    base = votes.most_common(1)[0][0]
    return version, ride, samples, ticks, traces, app, paused, base, votes


def calibration(d, refs, passive, base):
    log_file = d / "clocks.txt"
    if not log_file.is_file():
        log_file = d.parent / (d.name + ".log")
    log = log_file.read_text(encoding="utf-8-sig", errors="replace")
    pairs = [(int(a), int(b), int(c)) for a, b, c in re.findall(r"clocks(?:_end)? (\d+) (\d+) (\d+)", log)]
    require(len(pairs) == 2, "Need host/guest clock checks at both ends")
    wall = [x["wall"] - x["ns"] / MS for x in passive]
    offset = [b - (a + c) / 2 for a, b, c in pairs]
    mid = [(a + c) / 2 for a, b, c in pairs]
    require(mid[0] < mid[1] and all(a <= c for a, b, c in pairs), "Invalid sync ordering")
    err = max((c - a) / 2 for a, b, c in pairs) + max(wall) - min(wall) + 1
    epoch = median(wall)
    for r in refs:
        q = (r["host"] - mid[0]) / (mid[1] - mid[0])
        r["at"] = r["host"] + offset[0] + q * (offset[1] - offset[0]) - epoch
    return {
        "host_to_guest_offset_ms": offset,
        "guest_wall_minus_elapsed_ms": stats(wall),
        "sync_slack_ms": round(err, 3),
        "first_send_ride_ms": round(refs[0]["at"] - base, 3),
        "last_send_ride_ms": round(refs[-1]["at"] - base, 3),
    }


def associate(rows, refs):
    # 2.5m spacing, emulator NMEA coordinate quantization <0.3m. Reject rather than guess.
    byref = defaultdict(list)
    unmatched = 0
    nearby = positions_near(refs, 0.5)
    for x in rows:
        if (x["speed"] or 0) <= 1:
            continue
        hits = list(nearby(x))
        if len(hits) != 1:
            unmatched += 1
        else:
            r = hits[0]
            x["ref"] = r["id"]
            byref[r["id"]].append(x)
    return {
        "unique_commands_matched": len(byref),
        "missing_command_indices": [r["id"] for r in refs if r["id"] not in byref],
        "unmatched_moving_reports": unmatched,
        "command_to_first_measurement_estimate_ms": stats(
            byref[r["id"]][0]["ns"] / MS - r["at"] for r in refs if r["id"] in byref
        ),
        "command_to_first_callback_estimate_ms": stats(
            byref[r["id"]][0]["arrival"] / MS - r["at"] for r in refs if r["id"] in byref
        ),
    }


def replay_clock(clock, app, ticks, base, start, version, check):
    """Replay RecordFixWindow by event order. Only a successful deferred fix reanchors time."""
    accepted = -1
    cursor = 0
    for tick in [*ticks, None]:
        selected = False
        pending = None
        deferred = []
        while cursor < len(app) and (tick is None or app[cursor]["seq"] < tick["seq"]):
            x = app[cursor]
            cursor += 1
            if x["status"] in PRE_REJECT:
                x["clock"] = "pre_reject"
                continue
            pending = None
            skip = clock.skip(x)
            x["clock"] = skip or "selected"
            if not skip:
                selected = True
                if x["status"] == "accepted":
                    accepted = x["stamp"]
            elif (
                version == "beta17"
                and not selected
                and reliable(x)
                and clock.moving
                and clock.selected == accepted
                and x["stamp"] == clock.seen
                and x["stamp"] - accepted >= 450
            ):
                pending = x
            if x.get("deferred"):
                deferred.append(x)
            if x["status"] == "unresolved" and skip:
                x["status"] = "clock_skipped"
            else:
                check(
                    bool(skip) == x.get("deferred", False) and x["status"] != "unresolved",
                    "Clock/disposition conflict at seq " + str(x["seq"]),
                )
        if tick is None:
            check(not deferred, "Deferred callback after last sample")
            continue
        now = base + tick["fields"]["sampleTimeMs"] - start
        expected = [pending] if pending and 0 <= now - pending["stamp"] <= 1500 else []
        check(deferred == expected, "Deferred candidate mismatch at seq " + str(tick["seq"]))
        if expected and pending["status"] == "accepted":
            # Mirrors acceptedDeferred(). Motion rejection must leave the previous anchor intact.
            accepted = pending["stamp"]
            clock.anchor = clock.selected = accepted
            clock.slot = 0
            clock.moving = True


def analyze(d, ride_id=None):
    ver, ride, samples, ticks, traces, app, paused, base, votes = collect(d, ride_id)
    refs = [
        {"id": i, "host": int(r["host_ms"]), "lat": float(r["lat"]), "lon": float(r["lon"])}
        for i, r in enumerate(readcsv(d / "reference.csv"))
        if int(r["sent"]) == 1
    ]
    require(
        len(refs) > 1 and all(a["host"] < b["host"] and dist(a, b) > 1 for a, b in pairwise(refs)),
        "Expected unique, increasing straight-ride commands (>1m spacing)",
    )
    sync = calibration(d, refs, traces["passive"], base)
    start, end = refs[0]["at"], refs[-1]["at"]
    slack = sync["sync_slack_ms"]
    pause = base + ride["active"]
    require(base < start < end < pause, "Clock sync failed")
    errors = []

    def check(ok, msg):
        if not ok:
            errors.append(msg)

    clock = Clock()
    require(ver in ("beta16", "beta17"), "Unexpected version")
    raw = defaultdict(list)
    for x in app:
        raw[match_key(x)].append(x)
    replay_clock(clock, app, ticks, base, ride["start"], ver, check)
    traces["app"] = app
    sent = {k: associate([x for x in v if base <= x["stamp"] < pause], refs) for k, v in traces.items()}
    app_by_ns = {x["ns"]: x for x in app}
    check(len(app_by_ns) == len(app), "Duplicate app timestamps")
    windows = []
    last = base
    prevseq = -1
    seen = set()
    saved = []
    credited = 0.0
    injections = [r["at"] for r in refs]
    require(all(a < b for a, b in pairwise(injections)), "Incorrect sync interpolation")
    for s, t in zip(samples, ticks):
        f = t["fields"]
        second = s["elapsed"]
        tick = base + s["time"] - ride["start"]
        check(
            f["sampleTimeMs"] == s["time"] and f["fixObservedMs"] == s["fixObservedMs"],
            f"DB mismatch {second}",
        )
        stage = (
            "head"
            if tick < start - slack
            else "tail"
            if last > end + slack
            else "start_edge"
            if last < start + slack
            else "end_edge"
            if tick > end - slack
            else "moving"
        )
        xs = app[
            bisect_right(app, prevseq, key=itemgetter("seq")) : bisect_left(
                app, t["seq"], key=itemgetter("seq")
            )
        ]
        accepted = [x for x in xs if x["status"] == "accepted"]
        check(all(x["decision_seq"] < t["seq"] for x in accepted), f"Late acceptance {second}")
        credited += sum(x["step"] for x in accepted)
        check(abs(credited - s["distance"]) < 0.001, f"Sample distance conflict {second}")
        good = None
        if s["fixObservedMs"] is not None:
            key = (base + s["fixObservedMs"] - ride["start"], *coords(s))
            hits = raw[key]
            check(len(hits) == 1, f"Saved fix matched {len(hits)} callbacks at {second}")
            if len(hits) == 1:
                good = hits[0]
                check(
                    good["ns"] not in seen and good["seq"] < t["seq"] and good["stamp"] <= tick,
                    f"Reused or future fix at {second}",
                )
                seen.add(good["ns"])
                saved.append(good)
        check(
            (good is not None) == (s["lat"] is not None) == (s["lon"] is not None),
            f"Partial coordinate at {second}",
        )
        check(good is (accepted[-1] if accepted else None), f"Saved vs accepted conflict {second}")
        skipped = [x for x in xs if x["status"] == "clock_skipped"]
        rejected = [x for x in xs if x["status"] not in ("accepted", "clock_skipped")]
        deferred = [x for x in xs if x.get("deferred")]
        status = (
            "saved_deferred"
            if good and good.get("deferred")
            else "saved_overwrite"
            if good and len(accepted) > 1
            else "saved"
            if good
            else "no_app_input"
            if not xs
            else "repeated"
            if any(x["status"] == "repeated_moving_fix" for x in rejected)
            else "rejected"
            if rejected
            else "clock_filtered"
        )
        row = {
            "second": second,
            "phase": stage,
            "tick_ms": tick - base,
            "window_ms": tick - last,
            "status": status,
            "sample_seq": t["seq"],
            "injection_count": bisect_right(injections, tick) - bisect_right(injections, last),
        }
        for kind in ("passive", "500ms"):
            rows = traces[kind]
            v = rows[
                bisect_right(rows, last * MS, key=itemgetter("ns")) : bisect_right(
                    rows, tick * MS, key=itemgetter("ns")
                )
            ]
            row.update(
                {
                    kind + "_n": len(v),
                    kind + "_frozen": sum(x["frozen"] for x in v),
                    kind + "_ns": concat(x["ns"] for x in v),
                    kind + "_ref": concat(x.get("ref", "-") for x in v),
                    kind + "_not_in_app": sum(x["ns"] not in app_by_ns for x in v),
                    kind + "_later_in_app": sum(
                        app_by_ns[x["ns"]]["seq"] > t["seq"] for x in v if x["ns"] in app_by_ns
                    ),
                }
            )
        row["gap_cause"] = (
            None
            if good
            else status
            if xs
            else "no_passive_measurement"
            if not row["passive_n"]
            else "callback_crossed_tick"
            if row["passive_later_in_app"]
            else "passive_only"
        )
        row.update(
            app_n=len(xs),
            app_frozen=sum(x["frozen"] for x in xs),
            app_seq=concat(x["seq"] for x in xs),
            app_ns=concat(x["ns"] for x in xs),
            app_arrival_ms=concat(round(x["arrival"] / MS - base, 3) for x in xs),
            app_lag_ms=concat(round((x["arrival"] - x["ns"]) / MS, 3) for x in xs),
            app_reference=concat(x.get("ref", "-") for x in xs),
            clock=concat(x["clock"] for x in xs),
            skipped=len(skipped),
            accepted=len(accepted),
            rejected=concat(x["status"] for x in rejected),
            deferred=len(deferred),
            overwritten=max(0, len(accepted) - 1),
            saved=int(good is not None),
            saved_ref=good.get("ref") if good else None,
            saved_seq=good["seq"] if good else None,
            saved_ns=good["ns"] if good else None,
            saved_observed_ms=s["fixObservedMs"],
            saved_age_ms=s["time"] - s["fixObservedMs"] if good else None,
            callback_lag_ms=round((good["arrival"] - good["ns"]) / MS, 3) if good else None,
            callback_to_sample_ms=round(tick - good["arrival"] / MS, 3) if good else None,
            distance_m=round(s["distance"], 4),
            speed_kph=s["speed"],
        )
        windows.append(row)
        last = tick
        prevseq = t["seq"]
    after = [x for x in app if x["seq"] > prevseq]
    check(abs(sum(x["step"] for x in app) - ride["distance"]) < 0.001, "Distance differs from accepted steps")
    check(len(votes) == 1, "Inconsistent ride clock epoch")
    check(all(a["ns"] < b["ns"] for a, b in pairwise(saved)), "Non-increasing saved timestamps")
    check(
        len(samples) == ride["active"] // 1000 and all(x["second"] == i for i, x in enumerate(windows, 1)),
        "Sample timer slots not continuous through active second",
    )

    def split(a, b):
        ss = {kind: [x for x in rows if a * MS <= x["ns"] < b * MS] for kind, rows in traces.items()}
        return {
            "streams": {k: stream(v) for k, v in ss.items()},
            "passive_vs_500ms": intersection(ss["passive"], ss["500ms"]),
            "passive_vs_app": intersection(ss["passive"], ss["app"]),
            "listener500_vs_app": intersection(ss["500ms"], ss["app"]),
        }

    def aggregate(rows):
        def total(key):
            return sum(r[key] for r in rows)

        return {
            "windows": len(rows),
            "saved": total("saved"),
            "missing": len(rows) - total("saved"),
            "saved_pct": round(total("saved") * 100 / len(rows), 2) if rows else None,
            "statuses": dict(Counter(r["status"] for r in rows)),
            "raw_app": total("app_n"),
            "gap_causes": dict(Counter(r["gap_cause"] for r in rows if not r["saved"])),
            "passive_only_callbacks": total("passive_not_in_app"),
            "crossed_tick": total("passive_later_in_app"),
            "frozen_callbacks": {"passive": total("passive_frozen"), "app": total("app_frozen")},
            "no_passive": sum(not r["passive_n"] for r in rows),
            "no_500ms": sum(not r["500ms_n"] for r in rows),
            "no_app": sum(not r["app_n"] for r in rows),
            "clock_skipped": total("skipped"),
            "accepted": total("accepted"),
            "deferred": total("deferred"),
            "overwritten": total("overwritten"),
            "missing_seconds": [r["second"] for r in rows if not r["saved"]],
            "saved_age_ms": stats(r["saved_age_ms"] for r in rows if r["saved"]),
            "callback_to_sample_ms": stats(r["callback_to_sample_ms"] for r in rows if r["saved"]),
        }

    sent["saved"] = associate(saved, refs)
    phases = {
        phase: aggregate([r for r in windows if r["phase"] == phase])
        for phase in ("head", "start_edge", "moving", "end_edge", "tail")
    }
    report = {
        "version": ver,
        "errors": errors,
        "method": {
            "interval": "System and app intersections use exact Android elapsed nanoseconds in [start,end). Counts are callbacks, differences sets of timestamps.",
            "windows": "Actual sample_sources seq splits app callbacks. Passive listener counts split by measurement time; near-edge differences are not necessarily lost callbacks.",
            "moving": "Only complete sample windows inside first to last send, excluding estimated sync slack at both ends. Head/tail and mixed boundary windows are separate.",
            "timing": "Host-to-device interpolation uses two ADB midpoint checks; command-to-fix is an estimate. Callback delays use the same device monotonic clock. Saved age is at sample creation, not disk write.",
            "coordinate": "Active moving (>1m/s) reports associate to a unique command within 0.5m. Frozen means consecutive identical moving coordinates. Only observer-visible output is measurable.",
            "clock": "beta16 recording clock replay; deferred beta17 decisions checked separately. Rejected movement is not counted as an unused clock skip.",
        },
        "calibration": sync,
        "ride_start_elapsed_ms": base,
        "active_ms": ride["active"],
        "distance_m": ride["distance"],
        "accepted_steps_m": sum(x["step"] for x in app),
        "reference_path_m": sum(dist(a, b) for a, b in pairwise(refs)),
        "sent": len(refs),
        "unique_sent": len({coords(r) for r in refs}),
        "command_matches": sent,
        "full_trace": {k: stream(v) for k, v in traces.items()},
        "active": split(base, pause),
        "send_interval": split(start, end),
        "clock_decisions": dict(Counter(x["clock"] for x in app)),
        "dispositions": dict(Counter(x["status"] for x in app)),
        "deferred_outcomes": dict(Counter(x["status"] for x in app if x.get("deferred"))),
        "samples": aggregate(windows),
        "phases": phases,
        "saved_map": {
            "saved_rows": sum(s["fixObservedMs"] is not None for s in samples),
            "exact_matches": len(saved),
            "unique_callbacks": len(seen),
            "unique_coordinates": len({coords(x) for x in saved}),
            "saved_intervals_ms": stats((b["ns"] - a["ns"]) / MS for a, b in pairwise(saved)),
            "frozen": sum(
                coords(a) == coords(b) and (a["speed"] or 0) > 1 and (b["speed"] or 0) > 1
                for a, b in pairwise(saved)
            ),
            "from_frozen_callback": sum(x["frozen"] for x in saved),
        },
        "boundaries": {
            "after_last_tick": [(x["seq"], x["ns"], x["status"]) for x in after],
            "excluded_non500ms_app": len(paused),
            "before_ride": {k: sum(x["stamp"] < base for x in v) for k, v in traces.items()},
            "after_pause": {k: sum(x["stamp"] >= pause for x in v) for k, v in traces.items()},
        },
    }
    check(phases["moving"]["windows"] > 0, "No complete movement windows")
    check(all(sent[k]["unique_commands_matched"] > 1 for k in sent), "No usable command matches")
    for comparison in ("passive_vs_app", "listener500_vs_app"):
        check(not report["active"][comparison]["different_coordinate_ns"], "Observer coordinates conflict")
        check(report["active"][comparison]["both"] > 0, "No overlap between listener and app")
    return report, windows


def write_details(d, report, windows):
    # Write only on request. Prevent symlink redirection or accidental replacement of prior reports.
    csv_path = d / "probecheck.csv"
    json_path = d / "probecheck.json"
    require(
        not csv_path.exists() and not json_path.exists(),
        "Existing report, move it before rerunning with --write",
    )
    with csv_path.open("x", encoding="utf-8-sig", newline="") as fp:
        writer = csv.DictWriter(fp, fieldnames=list(windows[0]))
        writer.writeheader()
        writer.writerows(windows)
    with json_path.open("x", encoding="utf8") as fp:
        json.dump(report, fp, indent=2, ensure_ascii=False, allow_nan=False)
        fp.write("\n")


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("captures", type=Path, nargs="+", help="Synthetic capture directories")
    cli.add_argument("--ride", type=int, help="Select a ride from merged preview diagnostics")
    cli.add_argument("--write", action="store_true", help="Create local JSON and CSV with timing details")
    args = cli.parse_args()
    ok = True
    for index, d in enumerate(args.captures, 1):
        try:
            r, rows = analyze(d, args.ride)
            if args.write:
                write_details(d, r, rows)
            m = r["phases"]["moving"]
            active = r["active"]
            print(
                "case",
                index,
                r["version"],
                "sent",
                r["sent"],
                "passive/500ms/app",
                *(z["count"] for z in active["streams"].values()),
                "saved",
                r["samples"]["saved"],
                "/",
                len(rows),
                "moving",
                m["saved"],
                "/",
                m["windows"],
                "missing",
                m["gap_causes"],
                "errors",
                len(r["errors"]),
            )
            if r["errors"]:
                ok = False
        except (
            OSError,
            sqlite3.Error,
            ValueError,
            TypeError,
            KeyError,
            IndexError,
            StopIteration,
            csv.Error,
        ) as error:
            # Raw parsing and OS errors may include absolute paths, identifiers and input values.
            detail = str(error) if isinstance(error, AuditError) else type(error).__name__
            print("case", index, "invalid capture:", detail, file=sys.stderr)
            ok = False
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
