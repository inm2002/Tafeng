"""Local-only HeadingLab launcher. The only target is the dedicated Tafeng_API33 AVD."""
import argparse
import csv
import datetime
import hashlib
import io
import json
import math
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid

HERE = Path(__file__).resolve().parent
PACKAGE = "cn.roadmeter.preview.headinglab"
PROBE = PACKAGE+"/.HeadingProbe"
STATE = HERE/"pending-appop.json"
HEADER = "sec,lat,lon,kph,bearing,alt,hacc,vacc,sacc,bacc,sent"
OP = "MOCK_LOCATION"
AVD = "Tafeng_API33"


def need(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def demo():
    """Synthetic 85 s route. Smooth launch, N -> E -> N, brake, 10 s stop."""
    x = y = prev = 0.
    records = [HEADER]
    for i in range(171):
        sec = i/2.
        heading = max(0., min(90., 9*(sec-20), 9*(55-sec)))
        speed = max(0., min(5., sec, 75-sec))
        if i:
            yaw = math.radians((prev+heading)/2)
            ds = (speed + last_speed)/4
            x += math.sin(yaw)*ds
            y += math.cos(yaw)*ds
        records.append(f"{sec:.1f},{30.240612+y/110857:.9f},{120.118609+x/96251:.9f},"
                       f"{speed*3.6:.2f},{heading:.1f},43,3,4,0.25,2,1")
        prev, last_speed = heading, speed
    return "\n".join(records)+"\n"


def validate(raw, lead, tail):
    data = raw.strip().splitlines()
    need(3 <= len(data) <= 172802 and data[0] == HEADER, "Expected header "+HEADER+" and 2..172801 data rows")
    for i, row in enumerate(data[1:]):
        fields = row.split(",")
        need(len(fields) == 11 and fields[-1] in ("0", "1"), f"Invalid fields at line {i+2}")
        sec, lat, lon, kph, brg, alt, h, v, s, b, sent = map(float, fields)
        need(sec == i*.5 and -90 <= lat <= 90 and -180 <= lon <= 180 and 0 <= kph <= 144 and
             0 <= brg < 360 and math.isfinite(alt) and 0 < h <= 1000 and 0 < v <= 1000 and
             0 <= s <= 100 and 0 <= b <= 180, f"Invalid data at line {i+2}")
    need(any(r.endswith(",1") for r in data[1:]), "Empty replay")
    need(0 <= lead <= 600 and 0 <= tail <= 600, "Lead and tail must be in 0..600 s")
    need((not lead or data[1].endswith(",1")) and (not tail or data[-1].endswith(",1")), "Hold requires sent=1")
    return ("\n".join(data)+"\n").encode("ascii")


class Device:
    def __init__(self, args):
        need(re.fullmatch(r"emulator-\d+", args.serial), "Expected an emulator serial")
        self.serial = args.serial
        self.cmd = [args.adb, "-s", args.serial]
        name = self.text("emu", "avd", "name").splitlines()[0].strip()
        need(name == AVD, f"Wrong AVD: {name}")
        emulated = any(self.text("shell", "getprop", prop) == "1" for prop in ("ro.kernel.qemu", "ro.boot.qemu"))
        need(self.text("shell", "getprop", "ro.build.version.sdk") == "33" and emulated, "API 33 emulator required")
        need(self.text("shell", "am", "get-current-user") == "0", "QA AVD owner profile required")

    def execute(self, *args, data=None, timeout=20, check=True):
        proc = subprocess.run(self.cmd+list(args), input=data, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, timeout=timeout)
        if check and proc.returncode:
            raise RuntimeError(f"adb {args[:3]} failed: "+(proc.stdout+proc.stderr)[:800].decode("utf-8", "replace"))
        return proc

    def text(self, *args, **kw):
        return self.execute(*args, **kw).stdout.decode("utf-8", "replace").strip()

    def mode(self):
        raw = self.text("shell", "cmd", "appops", "get", "--user", "0", PACKAGE, OP)
        match = re.search(r"(?im)^\s*(?:MOCK_LOCATION|android:mock_location):\s*(allow|ignore|deny|default|foreground)\b", raw)
        if match:
            return match[1].lower()
        if "No operations" in raw:
            return "default"
        raise RuntimeError("Unknown appops response, no changes made: "+raw[:300])

    def set_mode(self, mode):
        need(mode in ("allow", "deny", "ignore", "default", "foreground"), "Invalid mode")
        self.text("shell", "cmd", "appops", "set", "--user", "0", PACKAGE, OP, mode)
        need(self.mode() == mode, "Could not confirm app-op mode "+mode)

    def running(self):
        return bool(self.text("shell", "pidof", PACKAGE, check=False))

    def pending(self):
        listing = self.text("shell", "run-as", PACKAGE, "ls", "-1", "files")
        return "own-provider.pending" in listing.splitlines()

    def stop(self):
        self.text("shell", "run-as", PACKAGE, "touch", "files/stop")
        print("Stop requested", flush=True)

    def upload(self, data):
        self.text("shell", "run-as", PACKAGE, "mkdir", "-p", "files")
        self.execute("shell", "-T", "run-as", PACKAGE, "tee", "files/route.csv", data=data, timeout=90)
        back = self.execute("exec-out", "run-as", PACKAGE, "cat", "files/route.csv", timeout=90).stdout
        need(data == back, "CSV round-trip mismatch")
        self.execute("shell", "-T", "run-as", PACKAGE, "tee", "files/injected.csv", data=b"")

    def cleanup(self):
        saved = json.loads(STATE.read_text()) if STATE.is_file() else None
        if saved:
            need(saved["serial"] == self.serial and saved["package"] == PACKAGE, "Check pending-appop.json")
        old = saved["mode"] if saved else self.mode()
        try:
            if self.pending():
                if self.running():
                    self.stop()
                    deadline = time.monotonic()+12
                    while self.pending() and time.monotonic() < deadline:
                        time.sleep(.4)
                if self.pending():
                    need(not self.running(), "Helper is still running; retry cleanup after it exits")
                    self.set_mode("allow")
                    result = self.text("shell", "am", "instrument", "-w", "-r", "-e", "mode", "cleanup", PROBE)
                    print(result)
                    need("verdict=CLEAN" in result and not self.pending(), "Provider cleanup could not be confirmed")
        finally:
            if self.mode() != old:
                self.set_mode(old)
            print(f"{PACKAGE} {OP} restored to {old}", flush=True)
        if saved:
            STATE.unlink()

    def run(self, data, lead, tail):
        need(not STATE.exists(), "Run cleanup for the previous session first")
        need(not self.running(), "The heading helper is already running")
        apk = HERE/"HeadingLab.apk"
        need(apk.is_file(), "Build HeadingLab.apk first")
        need("Success" in self.text("install", "-r", "-t", str(apk), timeout=120), "Test APK installation failed")
        self.text("shell", "run-as", PACKAGE, "mkdir", "-p", "files")
        need(not self.pending(), "Previous test provider marker found. Run cleanup first.")
        self.upload(data)
        out = HERE/"runs"/(datetime.datetime.now().strftime("%Y%m%d-%H%M%S")+"-"+uuid.uuid4().hex[:6])
        out.mkdir(parents=True)
        (out/"route.csv").write_bytes(data)
        rows = data.count(b"\n")-1
        print("output", out, "rows", rows, "sha256", hashlib.sha256(data).hexdigest(), flush=True)
        state = dict(package=PACKAGE, serial=self.serial, mode=self.mode())
        with STATE.open("x") as f:
            json.dump(state, f)
        try:
            self.set_mode("allow")
            call = self.cmd+["shell", "am", "instrument", "-w", "-r", "-e", "leadSec", str(lead),
                            "-e", "tailSec", str(tail), PROBE]
            log = out/"instrument.log"
            with log.open("wb") as f:
                job = subprocess.Popen(call, stdout=f, stderr=subprocess.STDOUT,
                                       creationflags=getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0))
                try:
                    job.wait(timeout=rows/2+lead+tail+90)
                except (KeyboardInterrupt, subprocess.TimeoutExpired):
                    self.stop()
                    job.wait(timeout=15)
                    raise
            result = log.read_text(encoding="utf-8", errors="replace")
            print(result, flush=True)
            need(job.returncode == 0 and "verdict=PASS" in result and "provider_removed=true" in result
                 and "INSTRUMENTATION_CODE: -1" in result, "No successful completion; inspect instrument.log")
        finally:
            try:
                self.cleanup()
            finally:
                actual = self.execute("exec-out", "run-as", PACKAGE, "cat", "files/injected.csv", timeout=90).stdout
                (out/"injected.csv").write_bytes(actual)
        reader = csv.DictReader(io.StringIO(actual.decode("ascii")))
        points = list(reader)
        need(len(points) == rows+2*(lead+tail) and all(r["requested"] == r["sent"] for r in points),
             "Missing or skipped injection rows")
        with (out/"reference.csv").open("w", encoding="ascii", newline="") as f:
            w = csv.writer(f)
            w.writerow(["host_ms", "lat", "lon", "kph", "alt", "sent"])
            for p in points:
                # The column name is for accuracy_check.py compatibility. These are device epoch timestamps.
                w.writerow([p["wall_ms"], p["lat"], p["lon"], p["kph"], p["alt"], p["sent"]])
        print("PASS", len(points), "slots", sum(r["sent"] == "1" for r in points), "calls", out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", default="emulator-5584")
    actions = parser.add_subparsers(dest="action", required=True)
    for name in ("demo", "run"):
        sub = actions.add_parser(name)
        if name == "run":
            sub.add_argument("route", type=Path)
        sub.add_argument("--lead-sec", type=int, default=0)
        sub.add_argument("--tail-sec", type=int, default=0)
    for action in ("stop", "cleanup", "example"):
        actions.add_parser(action)
    args = parser.parse_args()
    if args.action == "example":
        print(demo(), end="")
        return
    if args.action in ("run", "demo"):
        raw = args.route.read_text(encoding="utf-8-sig") if args.action == "run" else demo()
        content = validate(raw, args.lead_sec, args.tail_sec)
        Device(args).run(content, args.lead_sec, args.tail_sec)
    elif args.action == "stop":
        Device(args).stop()
    else:
        Device(args).cleanup()


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        print(type(e).__name__+": "+str(e), file=sys.stderr)
        sys.exit(1)
