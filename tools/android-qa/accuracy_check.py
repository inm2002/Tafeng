"""Audit a closed preview DB against device.geo input. No app, ADB, or third-party libraries."""
import argparse
import csv
import json
import math
import sqlite3
import statistics as st
import sys
from bisect import bisect_left, bisect_right
from contextlib import closing
from itertools import pairwise
from pathlib import Path


def q(v):
    return round(v, 6) if v is not None else None


def spread(values):
    if not values:
        return {"n": 0}
    a = sorted(values)
    return dict(n=len(a), mean=q(st.mean(a)), min=q(a[0]), max=q(a[-1]),
                median=q(st.median(a)), p95=q(a[math.ceil(.95*len(a))-1]))


def errors(values):
    return (dict(n=len(values), bias=q(st.mean(values)), mae=q(st.mean(map(abs, values))),
                 p95_abs=spread(list(map(abs, values)))["p95"], max_abs=q(max(map(abs, values))),
                 rmse=q(math.sqrt(st.mean(x*x for x in values)))) if values else {"n": 0})


def difference(actual, expected):
    return dict(actual_m=q(actual), reference_m=q(expected), error_m=q(actual-expected),
                error_pct=q(100*(actual/expected-1)) if expected > 0 else None)


def meters(p, s):
    """Short horizontal legs. WGS84 midpoint radii M and N, angular quantities in radians."""
    a, f = 6378137.0, 1/298.257223563
    e2 = f*(2-f)
    phi = math.radians((p["lat"]+s["lat"])/2)
    v = 1-e2*math.sin(phi)**2
    m = a*(1-e2)/v**1.5
    n = a/math.sqrt(v)
    return math.hypot(m*math.radians(s["lat"]-p["lat"]),
                      n*math.cos(phi)*math.radians(math.remainder(s["lon"]-p["lon"], 360)))


def intervals(r, events):
    if not events or not events[0]["running"] or events[0]["time"] != r["start"]:
        raise ValueError("No matching start event")
    active, paused = [], []
    run = hold = None
    for e in events:
        if e["running"]:
            if run is not None:
                raise ValueError("Restart while running")
            if hold is not None:
                paused.append((hold, e["time"], reason))
                hold = None
            run = e["time"]
        elif run is not None:
            active.append((run, e["time"]))
            run = None
            hold, reason = e["time"], e["reason"]
        elif e["reason"] != "manual" or reason != "auto":
            raise ValueError("Unexpected repeated stop")
    if run is not None:
        if r["state"] != "recording":
            raise ValueError("Final stop missing")
        active.append((run, r["last"]))
    else:
        paused.append((hold, r["last"], reason))
    return active, paused


def annotate(blocks, rows, key):
    starts = [a for a, _ in blocks]
    for row in rows:
        t = row[key]
        i = bisect_right(starts, t)-1
        row["block"] = i if i >= 0 and t <= blocks[i][1] else None


def db_report(r, samples, blocks, pauses):
    annotate(blocks, samples, "time")
    t0 = r["start"]
    active = sum(b-a for a, b in blocks)
    inactive = sum(b-a for a, b, _ in pauses)
    paused_rows = sum(s["block"] is None for s in samples)
    if active != r["active"] or active+inactive != r["elapsed"] or r["last"]-t0 != r["elapsed"] or paused_rows:
        raise ValueError("Event durations, ride totals, or pause exclusion inconsistent")
    fixes = [s for s in samples if s["fixObservedMs"] is not None]
    if not fixes:
        raise ValueError("No timestamped fixes")
    missing = sum(max(0, b["elapsed"]-a["elapsed"]-1) for a, b in pairwise(samples) if a["block"] == b["block"])
    skipped = []
    good = []
    for a, b in pairwise(fixes):
        dt = b["fixObservedMs"]-a["fixObservedMs"]
        if a["block"] == b["block"] and a["segment"] == b["segment"] and 0 < dt <= 5000:
            good.append((a, b))
        else:
            skipped.append(dict(after_ms=a["fixObservedMs"]-t0, gap_ms=dt,
                                paused=a["block"] != b["block"], segment_break=a["segment"] != b["segment"],
                                odometer_change_m=q(b["distance"]-a["distance"])))
    valid = [s["speed"] for s in samples if s["speed"] is not None]
    observed = sum(b["distance"]-a["distance"] for a, b in good)
    geo = sum(meters(a, b) for a, b in good)
    return dict(
        ride=dict(id=r["id"], state=r["state"], start_ms=t0, elapsed_ms=r["elapsed"], active_ms=active, pause_ms=inactive,
                  pauses=[dict(from_ms=a-t0, to_ms=b-t0, reason=reason) for a, b, reason in pauses],
                  samples_during_pause=paused_rows, distance_m=q(r["distance"]),
                  active_average_kph=q(r["distance"]*3600/active) if active else None),
        sampling=dict(rows=len(samples), missing_interior_slots=missing, fixes=len(fixes),
                      rows_without_fix=len(samples)-len(fixes), rows_without_speed=len(samples)-len(valid),
                      zero_speed_rows=valid.count(0), nonzero_kph=spread([x for x in valid if x]),
                      age_at_record_ms=spread([s["time"]-s["fixObservedMs"] for s in fixes]),
                      gaps=skipped[:30], gap_count=len(skipped)),
        db_distance=dict(odometer_vs_recorded_coordinate_chords=difference(observed, geo),
                         unpaired_odometer_m=q(r["distance"]-observed),
                         note="Recorded fix chords are a consistency check; neither inputs nor independent truth."),
        terrain=dict(ascent_m=q(r["ascent"]), grade_pct=spread([s["grade"] for s in samples if s["grade"] is not None]),
                     altitude_m=spread([s["alt"] for s in fixes if s["alt"] is not None]),
                     pressure_hpa=spread([s["pressure"] for s in samples if s["pressure"] is not None]))), fixes, good


def wire(kph):
    return round(kph / 1.852, 2) * 1.852


def constant(fixes, good, target):
    # No command clock. Identify the initial standstill explicitly; include any later zero as an error.
    start = next((s["fixObservedMs"] for s in fixes if s["speed"] and s["speed"] > 0), None)
    if start is None:
        raise ValueError("No observed motion")
    measured = [s["speed"] for s in fixes if s["fixObservedMs"] >= start and s["speed"] is not None]
    legs = [(a, b) for a, b in good if a["fixObservedMs"] >= start]
    seconds = sum(b["fixObservedMs"]-a["fixObservedMs"] for a, b in legs)/1000
    odometer = sum(b["distance"]-a["distance"] for a, b in legs)
    return dict(target_kph=target, rounded_input_kph=q(wire(target)),
                initial_fix_count=sum(s["fixObservedMs"] < start for s in fixes),
                speed_error_kph=errors([x-target for x in measured]),
                rounded_input_error_kph=errors([x-wire(target) for x in measured]),
                covered_motion_s=q(seconds), covered_distance=difference(odometer, seconds*target/3.6),
                scope="Starts at first positive recorded speed; no independent startup or command timing. "
                      "Distance uses only pairs of continuous fixes after startup, excluding pauses and gaps.")


def parse_csv(stream, offset, blocks):
    table = csv.DictReader(stream)
    if not {"host_ms", "lat", "lon", "kph", "alt", "sent"} <= set(table.fieldnames or ()):
        raise ValueError("CSV requires host_ms,lat,lon,kph,alt,sent")
    data = []
    for row in table:
        t = float(row["host_ms"])+offset
        if not math.isfinite(t) or (data and t <= data[-1]["time"]):
            raise ValueError("CSV host_ms must be strictly increasing epoch milliseconds")
        sent = int(row["sent"])
        if sent not in (0, 1):
            raise ValueError("sent must be 0 or 1")
        point = dict(time=t, sent=sent)
        if sent:
            point.update((k, float(row[k])) for k in ("lat", "lon", "kph", "alt"))
            if not all(map(math.isfinite, point.values())) or not (-90 <= point["lat"] <= 90 and -180 <= point["lon"] <= 180 and point["kph"] >= 0):
                raise ValueError("Invalid command values")
            point["height"] = int(point["alt"])  # device.geo sends an integer
        data.append(point)
    annotate(blocks, data, "time")
    run = 0
    last = None
    sent = []
    for p in data:
        if not p["sent"] or p["block"] is None:
            last = None
            continue
        if last is None or p["block"] != last["block"] or p["time"]-last["time"] > 5000:
            run += 1
            p.update(path=0., climb=0.)
        else:
            p.update(path=last["path"]+meters(last, p), climb=last["climb"]+max(0, p["height"]-last["height"]))
        p["run"] = run
        last = p
        sent.append(p)
    if not sent:
        raise ValueError("No emitted commands overlap active recording time; check offset and ride ID")
    return data, sent


def withheld_windows(data, fixes):
    """A withheld console command is not necessarily the same as loss of Android GPS callbacks."""
    stamps = [s["fixObservedMs"] for s in fixes]
    windows = []
    i = 0
    while i < len(data):
        if data[i]["sent"] or data[i]["block"] is None:
            i += 1
            continue
        j = i+1
        while j < len(data) and not data[j]["sent"] and data[i]["block"] == data[j]["block"]:
            j += 1
        start = data[i]["time"]
        end = data[j]["time"] if j < len(data) and data[i]["block"] == data[j]["block"] else data[j-1]["time"]+1
        before = bisect_left(stamps, start)
        after = bisect_left(stamps, end)
        part = fixes[before:after]
        left = fixes[before-1] if before else None
        right = fixes[after] if after < len(fixes) else None
        window = dict(first_csv_row=i+2, withheld_rows=j-i, span_ms=q(end-start), timestamped_fixes=len(part),
                      positive_speed_fixes=sum((s["speed"] or 0) > 0 for s in part))
        if part:
            window.update(unique_positions=len({(s["lat"], s["lon"]) for s in part}),
                          internal_odometer_m=q(part[-1]["distance"]-part[0]["distance"]),
                          internal_path_m=q(sum(meters(a,b) for a,b in pairwise(part))))
        if left and right and left["block"] == right["block"] == data[i]["block"]:
            window.update(next_fix_after_resume_ms=q(right["fixObservedMs"]-end),
                          enclosing_odometer_m=q(right["distance"]-left["distance"]),
                          segment_break=left["segment"] != right["segment"])
        windows.append(window)
        i = j
    return windows


def reference(fixes, good, data, sent, offset, max_age):
    times = [p["time"] for p in data]
    matched, ages, positions, speed, rounded, grade, relative_alt = [], [], [], [], [], [], []
    steady, stopped = [], []
    no_command = withheld = stale = 0
    first = {}
    grade_start = 0
    for s in fixes:
        i = bisect_right(times, s["fixObservedMs"])-1
        if i < 0 or data[i]["block"] != s["block"]:
            no_command += 1
            continue
        p = data[i]
        age = s["fixObservedMs"]-p["time"]
        if not p["sent"]:
            withheld += 1
            continue
        if age > max_age:
            stale += 1
            continue
        s["ref"] = p
        matched.append(i)
        ages.append(age)
        positions.append(meters(s, p))
        if s["speed"] is not None:
            speed.append(s["speed"]-p["kph"])
            rounded.append(s["speed"]-wire(p["kph"]))
            (stopped if p["kph"] == 0 else steady).append(speed[-1])
        if s["alt"] is not None:
            # Group relative heights by sensor segment; do not interpret the datum offset as climb.
            dz = s["alt"] - p["height"]
            anchor = first.setdefault((s["segment"], p["run"]), dz)
            relative_alt.append(dz-anchor)
        # Diagnostic only. A 50 m secant cannot reproduce the app's adaptive terrain fit.
        while grade_start < i:
            a, b = data[grade_start], data[grade_start+1]
            if a.get("run") == p["run"] and b["path"] > p["path"]-50:
                break
            grade_start += 1
        a = data[grade_start]
        if s["grade"] is not None and p["path"]-a["path"] >= 50:
            grade.append(s["grade"]-100*(p["height"]-a["height"])/(p["path"]-a["path"]))
    if not matched:
        raise ValueError("No timestamp matches; verify CSV clock basis, offset and recording")
    valid_s = observed = geo = expected = raw_gain = recorded_gain = 0.
    gain_n = n = 0
    for a, b in good:
        u, v = a.get("ref"), b.get("ref")
        if not u or not v or u["run"] != v["run"] or u["time"] >= v["time"]:
            continue
        n += 1
        seconds = (b["fixObservedMs"]-a["fixObservedMs"])/1000
        valid_s += seconds
        observed += b["distance"]-a["distance"]
        geo += v["path"]-u["path"]
        expected += (u["kph"]+v["kph"])*seconds/7.2
        if None not in (a["cumulativeAscent"], b["cumulativeAscent"]):
            raw_gain += v["climb"]-u["climb"]
            recorded_gain += b["cumulativeAscent"]-a["cumulativeAscent"]
            gain_n += 1
    ends = {p["run"]:p for p in sent}
    return dict(
        input=dict(rows=len(data), sent=sum(p["sent"] for p in data), not_sent=sum(not p["sent"] for p in data),
                   sent_while_active=len(sent), runs=len(ends), active_sent_path_m=q(sum(p["path"] for p in ends.values()))),
        alignment=dict(device_minus_host_ms=offset, strategy="last CSV row at or before fixObservedMs; same active interval; sent=1",
                       limit_ms=max_age, matched_fixes=len(matched), unmatched_fixes=len(fixes)-len(matched),
                       fixes_before_commands_or_in_other_block=no_command, fixes_while_not_sending=withheld,
                       fixes_past_age_limit=stale, matched_fixes_missing_speed=len(matched)-len(speed),
                       matched_pct=q(100*len(matched)/len(fixes)), distinct_commands=len(set(matched)),
                       command_age_ms=spread(ages), position_separation_m=spread(positions)),
        speed_error_kph=errors(speed), rounded_input_error_kph=errors(rounded),
        moving_error_kph=errors(steady), stopped_error_kph=errors(stopped),
        withheld_windows=withheld_windows(data, fixes),
        distance=dict(continuous_pairs=n, covered_s=q(valid_s), vs_sent_path=difference(observed, geo),
                      vs_requested_speed=difference(observed, expected),
                      speed_integral="Sum((kph0+kph1)*delta_fixObservedMs/7200)",
                      path="Sum sqrt((M*dlat)^2+(N*cos(mid_lat)*dlon)^2) over intervening sent commands, "
                           "radians, WGS84 M=a(1-e2)/(1-e2*sin^2(mid_lat))^1.5, N=a/sqrt(1-e2*sin^2(mid_lat)), "
                           "a=6378137 m, f=1/298.257223563, e2=f*(2-f).",
                      scope="Only adjacent accepted fixes <=5s apart in same active interval and segment, "
                            "strictly increasing command indices; no skipped commands or >5s input gaps."),
        terrain_diagnostics=dict(relative_height_error_m=errors(relative_alt), grade_vs_50m_secant_pp=errors(grade),
                                 pairs_with_ascent=gain_n, odometer_gain_m=q(recorded_gain),
                                 positive_input_steps_m=q(raw_gain),
                                 note="Integer geo heights, sensor fusion, pressure anchoring, MSL vs ellipsoid, "
                                      "adaptive slope windows and ascent hysteresis make this a diagnostic, not ground truth."),
        note="Commands are not receipt acknowledgements. Recorder selects ~1 Hz; unused commands do not measure packet loss. "
             "Database time and speed cannot establish UI latency or prove every displayed reading.")


def displays(path, raw, ride, samples, blocks, offset):
    """UIAutomator provides a time bracket only. Midpoint values are estimates, never latency."""
    clock = [p["time"] for p in raw]
    row_times = [s["time"] for s in samples]
    compared = []
    unmatched = []
    speed_mid, speed_range, timer_mid, dist_mid = [], [], [], []
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        rec = json.loads(line)
        left, right = rec["start"]+offset, rec["end"]+offset
        mid = (left+right)/2
        if not ride["start"] <= mid <= ride["last"]:
            continue
        texts = [p[0] for p in rec["items"]]
        def number(value):
            try:
                return float(value.replace(",", "."))
            except ValueError:
                return None

        def previous(label):
            idx = texts.index(label) if label in texts else 0
            return texts[idx-1] if idx else ""
        # Keep the location of the current speed unambiguous if a meter has multiple km/h labels.
        speed = number(previous("km/h")) if texts.count("km/h") == 1 else None
        if "当前速度" in texts:
            j = texts.index("当前速度")
            if j+2 < len(texts) and texts[j+2] == "km/h":
                speed = number(texts[j+1])
        t = previous("骑行计时")
        distance = number(previous("已骑 m"))
        if distance is None:
            dk = number(previous("已骑 km"))
            distance = dk*1000 if dk is not None else None
        row = dict(step=rec["step"], capture_ms=q(right-left), ui_speed_kph=speed, ui_distance_m=q(distance))
        if speed is None:
            unmatched.append(rec["step"])
        i = bisect_right(clock, mid)-1
        if speed is not None and i >= 0 and raw[i]["sent"] and mid-clock[i] <= 1500:
            speed_mid.append(speed-raw[i]["kph"])
            row.update(mid_command_kph=q(raw[i]["kph"]), speed_diff_kph=q(speed_mid[-1]))
            candidates = [p["kph"] for p in raw[max(0, bisect_right(clock, left)-1):bisect_right(clock, right)]
                          if p["sent"] and p["time"] >= left-1500]
            if candidates:
                speed_range.append(max(0., min(candidates)-speed, speed-max(candidates)))
                row["command_range_kph"] = [min(candidates), max(candidates)]
        if t and all(a.isdigit() for a in t.split(":")) and len(t.split(":")) in (2, 3):
            seconds = sum(int(a)*60**i for i, a in enumerate(reversed(t.split(":"))))
            active = sum(max(0, min(mid,b)-a) for a,b in blocks)
            timer_mid.append(seconds-active//1000)
            row.update(ui_active_s=seconds, mid_clock_diff_s=q(timer_mid[-1]))
        if distance is not None and row_times:
            i = bisect_right(row_times, mid)-1
            if i >= 0 and mid-row_times[i] <= 1500:
                dist_mid.append(distance-samples[i]["distance"])
                row["diff_last_sample_before_mid_m"] = q(dist_mid[-1])
        compared.append(row)
    return dict(records=compared, no_unambiguous_speed=unmatched, speed_vs_midpoint_command_kph=errors(speed_mid),
                speed_outside_capture_command_range_kph=spread(speed_range), active_vs_midpoint_floor_s=errors(timer_mid),
                distance_vs_latest_sample_before_midpoint_m=errors(dist_mid),
                note="UI dump interval is not a frame timestamp. Missing/ambiguous labels are not assumed zero. "
                     "UI and stored readings may reflect different callbacks. No sensor-to-screen latency claim.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=Path)
    parser.add_argument("csv", type=Path, nargs="?")
    parser.add_argument("--ride-id", type=int)
    parser.add_argument("--snapshot", action="store_true", help="allow an unfinished checkpoint for provisional analysis")
    parser.add_argument("--display", type=Path, help="optional display.jsonl captured alongside reference.csv")
    parser.add_argument("--constant-kph", type=float, help="known constant-motion fixture without a CSV")
    parser.add_argument("--offset-ms", type=float, default=0., help="device wall milliseconds minus host wall milliseconds")
    parser.add_argument("--max-age-ms", type=float, default=1500.)
    args = parser.parse_args()
    if bool(args.csv) == (args.constant_kph is not None):
        parser.error("Pass either a CSV or --constant-kph")
    if args.display and not args.csv:
        parser.error("--display requires a timestamped CSV")
    try:
        path = args.database.resolve(strict=True)
        for suffix in ("-wal", "-journal"):
            side = Path(str(path)+suffix)
            if side.exists() and side.stat().st_size:
                raise ValueError("Supply a closed, checkpointed database copy")
        with closing(sqlite3.connect(path.as_uri()+"?mode=ro&immutable=1", uri=True)) as db:
            db.execute("PRAGMA query_only=ON")
            db.execute("PRAGMA temp_store=MEMORY")
            db.row_factory = sqlite3.Row
            r = db.execute("SELECT * FROM rides WHERE isSimulated=0 AND (? IS NULL OR id=?) "
                           "ORDER BY id DESC LIMIT 1", (args.ride_id, args.ride_id)).fetchone()
            if r is None or (r["state"] != "saved" and not args.snapshot):
                raise ValueError("Expected a saved, non-demo ride")
            events = list(db.execute("SELECT * FROM events WHERE ride=? ORDER BY time,rowid", (r["id"],)))
            samples = [dict(s) for s in db.execute("SELECT time,elapsed,distance,speed,segment,lat,lon,alt,pressure,"
                "grade,cumulativeAscent,fixObservedMs FROM samples WHERE ride=? ORDER BY time,rowid", (r["id"],))]
        blocks, pauses = intervals(r, events)
        report, fixes, good = db_report(r, samples, blocks, pauses)
        if args.csv:
            with args.csv.open(encoding="utf-8-sig", newline="") as f:
                data, sent = parse_csv(f, args.offset_ms, blocks)
            report["reference"] = reference(fixes, good, data, sent, args.offset_ms, args.max_age_ms)
            if args.display:
                report["display"] = displays(args.display, data, r, samples, blocks, args.offset_ms)
        else:
            if not math.isfinite(args.constant_kph) or args.constant_kph <= 0:
                raise ValueError("Expected a positive constant-kph value")
            report["constant_fixture"] = constant(fixes, good, args.constant_kph)
        print(json.dumps(report, indent=2, allow_nan=False))
    except Exception as exc:
        print(json.dumps({"error": f"{type(exc).__name__}: {exc}"}))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
