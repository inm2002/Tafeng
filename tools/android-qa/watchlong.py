"""Offline comparison of a passive Android GPS watch, a single ride and its replay.

    python -B watchlong.py path/to/case [--write]

Inputs per case: saved.sqlite, accuracy.json, trace.csv and reference.csv.
When the original database is absent, the QA bundle's relative-time samples.csv
can replay the window analysis, without independently verifying the database.
No app debug log or device required. Optional local exports include timestamps and position metrics.
"""
import argparse
import csv
import json
import math
import sqlite3
from bisect import bisect_left, bisect_right
from collections import Counter, defaultdict
from contextlib import closing
from itertools import pairwise
from pathlib import Path
from statistics import median

NS = 1_000_000
EDGE = 50  # ms, sensitivity margin, not a bound on scheduling or clock uncertainty


def require(ok, message):
    if not ok:
        raise ValueError(message)


def stats(xs):
    a = sorted(xs)
    if not a:
        return {"n": 0}
    return dict(n=len(a), min=round(a[0], 3), median=round(median(a), 3),
                p95=round(a[math.ceil(.95 * len(a)) - 1], 3), max=round(a[-1], 3))


def read_csv(path):
    with path.open(encoding="utf-8-sig", newline="") as f:
        yield from csv.DictReader(f)


def db_samples(d, ride):
    path = d / "saved.sqlite"
    for suffix in ("-wal", "-journal"):
        side = Path(str(path) + suffix)
        require(not side.exists() or side.stat().st_size == 0, "Uncheckpointed database")
    rid = ride["id"]
    with closing(sqlite3.connect(path.resolve(strict=True).as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA query_only=ON")
        db.execute("PRAGMA temp_store=MEMORY")
        row = db.execute("SELECT start,active,elapsed,distance FROM rides WHERE id=? AND state='saved' "
                         "AND isSimulated=0", (rid,)).fetchone()
        require(row and tuple(row)[:3] == (ride["start_ms"], ride["active_ms"], ride["elapsed_ms"])
                and abs(row["distance"] - ride["distance_m"]) < .001, "accuracy.json / ride mismatch")
        blocks = [tuple(e) for e in db.execute("SELECT time,running FROM events WHERE ride=? ORDER BY time,rowid", (rid,))]
        require(blocks == [(row["start"], 1), (row["start"] + row["active"], 0)],
                "Expected one active interval with only a final stop")
        return [dict(s) for s in db.execute(
            "SELECT time,elapsed,segment,distance,speed,lat,lon,fixObservedMs FROM samples WHERE ride=? ORDER BY time,rowid", (rid,))]


def load_ride(d, accuracy):
    ride = accuracy["ride"]
    start = ride["start_ms"]
    if (d / "saved.sqlite").exists():
        samples = db_samples(d, ride)
    else:
        require(ride["state"] == "saved" and all(p["from_ms"] >= ride["active_ms"] for p in ride["pauses"]),
                "The exported ride must contain only a final stop")
        samples = []
        for x in read_csv(d / "samples.csv"):
            def number(k):
                return float(x[k]) if x[k] else None
            samples.append(dict(time=start + int(x["wall_ms"]), elapsed=int(x["slot_s"]), segment=int(x["segment"]),
                                distance=float(x["distance_m"]), speed=number("speed_kmh"), lat=number("lat"),
                                lon=number("lon"), fixObservedMs=start+int(x["observed_ms"]) if x["observed_ms"] else None))
    require(len(samples) == accuracy["sampling"]["rows"] and samples, "Sample count mismatch")
    for s in samples:
        s["tick"] = s["time"] - start
        require((s["lat"] is None) == (s["lon"] is None) == (s["fixObservedMs"] is None), "Incomplete GPS fields")
        s["fix"] = s["fixObservedMs"] - start if s["lat"] is not None else None
    require(0 < samples[0]["tick"] <= samples[-1]["tick"] <= ride["active_ms"] and
            all(a["tick"] < b["tick"] for a, b in pairwise(samples)), "Non-monotonic sample times")
    return samples


def coord(x):
    # The observer writes 9 decimals, while SQLite retains the original doubles.
    return round(x["lat"], 7), round(x["lon"], 7)


def load_watch(d, saved):
    by_point = defaultdict(list)
    obs = []
    for r in read_csv(d / "trace.csv"):
        if r["kind"] != "passive":  # The second passive subscription can duplicate every fix.
            continue
        p = dict(ns=int(r["elapsed_ns"]), arrival=int(r["arrival_ns"]), wall=int(r["wall_ms"]),
                 lat=float(r["lat"]), lon=float(r["lon"]), v=float(r["mps"]),
                 hacc=float(r["hacc"]), sacc=float(r["sacc"]))
        by_point[coord(p)].append(p["ns"] // NS)
        obs.append(p)
    require(obs, "No passive trace")
    # Vote only on exact time differences. Sparse repeats allow out-and-back rides, while
    # excluding crowds of identical positions at long stops and during signal freezes.
    votes = Counter()
    anchors = 0
    for s in saved:
        stamps = by_point.get(coord(s), [])
        if 0 < len(stamps) <= 24:
            votes.update({t - s["fix"] for t in stamps})
            anchors += 1
    require(votes, "No common GPS points")
    base, peak = votes.most_common(1)[0]
    runner = votes.most_common(2)[1][1] if len(votes) > 1 else 0
    require(peak >= 10 and peak * 2 > anchors and peak > runner * 2, "Ambiguous monotonic clock offset")
    obs.sort(key=lambda p: p["ns"])
    lookup = defaultdict(list)
    prev = None
    for p in obs:
        p["at"] = p["ns"] / NS - base
        p["seen"] = p["arrival"] / NS - base
        p["same"] = prev is not None and (prev["lat"], prev["lon"]) == (p["lat"], p["lon"])
        p["frozen"] = p["same"] and min(p["v"], prev["v"]) > 2 / 3.6
        p["reliable"] = (not p["same"] and 1 < p["v"] <= 40 and 0 <= p["sacc"] <= 1
                         and 0 <= p["hacc"] <= 30 and 0 <= p["seen"] - p["at"] <= 5000)
        lookup[p["ns"] // NS - base].append(p)
        prev = p
    for s in saved:
        hits = [p for p in lookup[s["fix"]] if abs(p["lat"] - s["lat"]) <= 1e-8
                and abs(p["lon"] - s["lon"]) <= 1e-8]
        s["match"] = hits[0] if len(hits) == 1 else None
        for p in hits:
            p.setdefault("saved", []).append(s["elapsed"])
    return obs, dict(ride_start_elapsed_ms=base, voting_samples=anchors, winning_votes=peak,
                     next_best_votes=runner, observer_wall_minus_elapsed_ms=stats(p["wall"]-p["ns"]/NS for p in obs))


def vector(a, b):
    return ((b["lat"] - a["lat"]) * 111_200,
            (b["lon"] - a["lon"]) * 111_320 * math.cos(math.radians(a["lat"])))


def turnarounds(ref):
    # Compress consecutive identical positions so turning after a stop is visible.
    # Never bridge unsent sections. Direction changes do not establish navigation cues.
    distinct = []
    for p in ref:
        if p["mode"] == "withheld":
            distinct.append(p)
        elif distinct and distinct[-1]["mode"] != "withheld" and coord(distinct[-1]) == coord(p):
            distinct[-1] = p
        else:
            distinct.append(p)
    turns = []
    previous_index = -20
    for i in range(4, len(distinct) - 4):
        group = distinct[i-4:i+5]
        if any(p["mode"] == "withheld" for p in group):
            continue
        u, v = vector(group[0], group[4]), vector(group[4], group[8])
        if min(math.hypot(*u), math.hypot(*v)) < 3:
            continue
        cosine = sum(a*b for a,b in zip(u,v)) / (math.hypot(*u) * math.hypot(*v))
        t = distinct[i]["at"]
        if cosine < -.866:
            if i - previous_index <= 4:
                turns[-1] = t
            else:
                turns.append(t)
            previous_index = i
    return turns


def reference(d, accuracy, obs):
    offset = accuracy["reference"]["alignment"]["device_minus_host_ms"]
    shift = offset - accuracy["ride"]["start_ms"]
    ref = []
    for row in read_csv(d / "reference.csv"):
        kph = float(row["kph"])
        mode = "withheld" if not int(row["sent"]) else "moving" if kph > 3.6 else "stopped" if kph == 0 else "slow"
        ref.append(dict(at=int(row["host_ms"]) + shift, lat=float(row["lat"]), lon=float(row["lon"]), kph=kph, mode=mode))
    raw = accuracy["reference"]["input"]
    require(len(ref) == raw["rows"] and sum(x["mode"] == "withheld" for x in ref) == raw["not_sent"],
            "Replay and accuracy.json disagree")
    times = [r["at"] for r in ref]
    require(all(a < b for a,b in pairwise(times)), "Unordered reference")
    for p in obs:
        # Restrict association in time as well as space. The same road is ridden repeatedly.
        recent = ref[bisect_left(times, p["at"] - 1500):bisect_right(times, p["at"] + EDGE)]
        p["confirmed"] = p["reliable"] and any(r["mode"] == "moving" and
            abs(r["kph"] / 3.6 - p["v"]) <= .15 and math.hypot(*vector(p,r)) <= .5 for r in recent)
    return ref, times


def phase(ref, times, left, right):
    if right < times[0] - EDGE:
        return "head"
    if left > times[-1] + EDGE:
        return "tail"
    if left < times[0] + EDGE or right > times[-1] - EDGE:
        return "send_edge"
    lo = bisect_right(times, left - EDGE) - 1
    hi = bisect_right(times, right + EDGE)
    commands = ref[lo:hi]
    if any(b["at"] - a["at"] > 1500 for a,b in pairwise(ref[lo:hi+1])):
        return "command_gap"
    modes = {r["mode"] for r in commands}
    if len(modes) == 1:
        return modes.pop()
    return "withheld_edge" if "withheld" in modes else "speed_edge"


def windows(samples, obs, ref, times, turns):
    seen = sorted(obs, key=lambda p: p["arrival"])
    stamps, arrivals = [p["at"] for p in obs], [p["seen"] for p in seen]
    left = 0
    for s in samples:
        right = s["tick"]
        xs = obs[bisect_left(stamps,left):bisect_left(stamps,right)]
        ys = seen[bisect_left(arrivals,left):bisect_left(arrivals,right)]
        lo, hi = bisect_left(times,left), bisect_left(times,right)
        commands = ref[lo:hi]
        changes = [r["kph"] for r in ref[max(0,lo-1):hi] if r["mode"] != "withheld"]
        sent = [r["kph"] for r in commands if r["mode"] != "withheld"]
        good = [p for p in xs if p["reliable"]]
        confirmed = [p for p in good if p["confirmed"]]
        interior = [p for p in confirmed if left+EDGE <= p["at"] <= right-EDGE
                    and left+EDGE <= p["seen"] <= right-EDGE and not p.get("saved")]
        match = s.get("match")
        status = ("saved" if s["fix"] is not None else "credible_interior" if interior else
                  "confirmed_saved_elsewhere" if confirmed and all(p.get("saved") for p in confirmed) else
                  "confirmed_near_edge" if confirmed else "moving_unconfirmed" if good else
                  "no_passive_measurement" if not xs else "repeated_moving_only" if all(p["frozen"] for p in xs)
                  else "stationary_slow_or_uncertain")
        yield dict(second=s["elapsed"], start_ms=left, end_ms=right, width_ms=right-left,
                   phase=phase(ref,times,left,right), near_reversal=int(any(abs(t-right) <= 5000 for t in turns)),
                   sent=len(sent), withheld=len(commands)-len(sent), min_kph=min(sent,default=None), max_kph=max(sent,default=None),
                   variable=int(bool(changes) and max(changes)-min(changes) >= .5),
                   passive_n=len(xs), arrival_n=len(ys), repeated_moving=sum(p["frozen"] for p in xs),
                   fresh_moving=len(good), confirmed_moving=len(confirmed), confirmed_arrivals=sum(p["confirmed"] for p in ys),
                   interior_unused=len(interior), passive_ns="|".join(str(p["ns"]) for p in xs),
                   arrival_ns="|".join(str(p["arrival"]) for p in xs), crossed_edge=sum(p["seen"] >= right for p in xs),
                   status=status, saved=int(s["fix"] is not None), saved_fix_ms=s["fix"],
                   saved_age_ms=right-s["fix"] if s["fix"] is not None else None,
                   matched_ns=match["ns"] if match else None,
                   match_other_window=int(bool(match and not left <= match["at"] < right)),
                   arrival_other_window=int(bool(match and not left <= match["seen"] < right)),
                   segment=s["segment"], saved_kph=s["speed"], distance_m=round(s["distance"],3))
        left = right


def summarize(rows):
    missing = [r for r in rows if not r["saved"]]
    return dict(windows=len(rows), saved=len(rows)-len(missing), missing=len(missing),
                missing_breakdown=dict(Counter(r["status"] for r in missing)),
                missing_with_fresh_moving=sum(r["fresh_moving"] > 0 for r in missing),
                missing_with_confirmed_moving=sum(r["confirmed_moving"] > 0 for r in missing),
                missing_with_confirmed_arrival=sum(r["confirmed_arrivals"] > 0 for r in missing),
                missing_with_unused_interior=sum(r["interior_unused"] > 0 for r in missing),
                missing_without_measurement=sum(not r["passive_n"] for r in missing),
                missing_without_arrival=sum(not r["arrival_n"] for r in missing),
                missing_speed=sum(r["saved_kph"] is None for r in rows),
                zero_speed=sum(r["saved_kph"] == 0 for r in rows),
                measured=sum(r["passive_n"] for r in rows), frozen=sum(r["repeated_moving"] for r in rows),
                age_ms=stats(r["saved_age_ms"] for r in rows if r["saved"]))


def interruptions(ref, obs, saved):
    result = []
    for i,x in enumerate(ref):
        if x["mode"] != "withheld" or (i and ref[i-1]["mode"] == "withheld"):
            continue
        a = x["at"]
        b = next(r["at"] for r in ref[i+1:] if r["mode"] != "withheld")
        xs = [p for p in obs if a <= p["at"] < b]
        fixes = [s for s in saved if a <= s["fix"] < b]
        before = next(s for s in reversed(saved) if s["fix"] < b)
        after = next(s for s in saved if s["fix"] >= b)
        result.append(dict(start_ms=a, duration_ms=b-a, measured=len(xs), repeated_moving=sum(p["frozen"] for p in xs),
                           saved_fixes=len(fixes), interior_saved=sum(a+1500 <= s["fix"] < b-EDGE for s in fixes),
                           internal_odometer_m=round(fixes[-1]["distance"]-fixes[0]["distance"],3) if fixes else 0,
                           recovery_ms=after["fix"]-b, segment_changed=after["segment"] != before["segment"],
                           recovery_delta_m=round(after["distance"]-before["distance"],3)))
    return result


def analyze(folder, write=False):
    d = folder.resolve(strict=True)
    require(d.is_dir(), "Expected a case directory")
    if write:
        require(not any((d / f).exists() for f in ("watchwindows.csv", "watchaudit.json")), "Report exists")
    accuracy = json.loads((d/"accuracy.json").read_text(encoding="utf-8-sig"))
    samples = load_ride(d, accuracy)
    saved = [s for s in samples if s["fix"] is not None]
    require(len(saved) == accuracy["sampling"]["fixes"], "GPS count mismatch")
    obs, clock = load_watch(d, saved)
    ref, times = reference(d, accuracy, obs)
    turns = turnarounds(ref)
    rows = list(windows(samples,obs,ref,times,turns))
    phases = {mode:summarize([r for r in rows if r["phase"] == mode]) for mode in sorted({r["phase"] for r in rows})}
    active = [p for p in obs if 0 <= p["at"] < accuracy["ride"]["active_ms"]]
    matched = [s["match"] for s in saved if s["match"]]
    report = dict(case=d.name, ride=accuracy["ride"], clock=clock,
        sample_source="saved.sqlite" if (d/"saved.sqlite").exists() else "samples.csv",
        method=dict(
            windows="Actual consecutive DB sample boundaries [start,end) on Android elapsed time, in ms relative to ride start. No inferred fills or app event logs.",
            source="Passive trace only. A saved source must match floor(elapsed_ns/1e6) and both coordinates within 1e-8 degrees. Arrival is the observer's delivery time, not the app's.",
            phase="Last command held until next command. Entire window plus 50ms margins must be sent and >3.6km/h to count as moving. 0 is stopped. Slow and mixed windows separate.",
            evidence="Fresh moving requires changed coordinates, speed (1,40] m/s, speed error 0..1 m/s, accuracy 0..30m, delay 0..5s. Repeated moving requires identical consecutive positions, both above 2km/h.",
            confirmed="Also a sent moving command within 0.5m and 0.15m/s, from 1500ms before to 50ms after measurement. Association is local in time, not unique route progress.",
            interior="Confirmed measurement AND passive arrival at least 50ms inside the window, absent from all saved sources. This margin is a sensitivity check, not an uncertainty bound. Never proves delivery to or rejection by the app.",
            reversal="Direction change >150 degrees on two adjacent four-step chords over 3m. Stops compressed, no bridging withheld intervals. Within 5s of tick, moving windows only. Geometry proxy, not a navigation cue.",
            variable="Moving windows with commanded speed range >=0.5km/h including the last command before the window.",
            outages="Boundaries use host commands with the accuracy.json offset. Interior omits first 1500ms and last 50ms. Recovery uses last saved measurement before resumption."),
        reference=dict(accuracy["reference"]["input"], device_minus_host_ms=accuracy["reference"]["alignment"]["device_minus_host_ms"],
                       first_ms=times[0], last_ms=times[-1], moving_kph=stats(r["kph"] for r in ref if r["mode"]=="moving"),
                       reversal_ms=turns),
        passive=dict(active=len(active), unique_ns=len({p["ns"] for p in active}), repeated_moving=sum(p["frozen"] for p in active),
                     delivery_ms=stats(p["seen"]-p["at"] for p in active),
                     measurement_intervals_ms=stats(b["at"]-a["at"] for a,b in pairwise(active))),
        sources=dict(saved=len(saved), exact_matches=len(matched), unique_matched_ns=len({p["ns"] for p in matched}),
                     unmatched_seconds=[s["elapsed"] for s in saved if not s["match"]],
                     repeated_moving_matched=sum(p["frozen"] for p in matched),
                     measurement_other_window=sum(r["match_other_window"] for r in rows),
                     arrival_other_window=sum(r["arrival_other_window"] for r in rows),
                     future=sum(s["fix"]>s["tick"] for s in saved),
                     non_increasing=sum(a["fix"]>=b["fix"] for a,b in pairwise(saved))),
        all_windows=summarize(rows), phases=phases,
        near_reversal=summarize([r for r in rows if r["near_reversal"] and r["phase"]=="moving"]),
        variable_speed=summarize([r for r in rows if r["variable"] and r["phase"]=="moving"]),
        moving_missing_seconds=[r["second"] for r in rows if r["phase"]=="moving" and not r["saved"]],
        withheld=interruptions(ref,obs,saved))
    require("moving" in phases, "No full moving windows")
    if write:
        with (d/"watchwindows.csv").open("x",newline="",encoding="utf-8") as f:
            writer = csv.DictWriter(f,fieldnames=list(rows[0]))
            writer.writeheader()
            writer.writerows(rows)
        with (d/"watchaudit.json").open("x", encoding="utf-8") as audit:
            json.dump(report, audit, ensure_ascii=False, indent=2, allow_nan=False)
            audit.write("\n")
    moving = phases["moving"]
    print("saved", len(saved), "/", len(rows), "matched", len(matched),
          "moving", moving["saved"], "/", moving["windows"], "moving blanks", moving["missing_breakdown"],
          "withheld", len(report["withheld"]), "reversals", len(turns))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Audit long GPS replays on dedicated test AVDs")
    parser.add_argument("folders", nargs="+", type=Path)
    parser.add_argument("--write", action="store_true", help="Export new local reports alongside each capture")
    args = parser.parse_args()
    for i, folder in enumerate(args.folders, 1):
        try:
            analyze(folder, args.write)
        except (OSError, sqlite3.Error, ValueError, KeyError, TypeError, IndexError, ZeroDivisionError) as error:
            parser.exit(1, f"Case {i}: invalid input or report already present ({type(error).__name__})\n")
