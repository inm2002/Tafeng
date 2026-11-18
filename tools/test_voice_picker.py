"""Check the voice picker on an Android emulator already showing 设置 → 语音播报."""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
from xml.etree import ElementTree


class Device:
    def __init__(self, adb, serial, package):
        self.command = [adb, "-s", serial]
        self.serial = serial
        self.package = package

    def run(self, *args):
        result = subprocess.run([*self.command, *map(str, args)], capture_output=True, timeout=25)
        if result.returncode:
            raise RuntimeError(f"ADB command {args[0]} failed (exit {result.returncode})")
        return result.stdout.decode("utf-8", errors="replace").strip()

    def locate(self, label):
        for _ in range(3):
            data = self.run("exec-out", "uiautomator", "dump", "/dev/tty")
            start = data.find("<hierarchy")
            end = data.rfind("</hierarchy>")
            if start >= 0 and end > start:
                root = ElementTree.fromstring(data[start:end + len("</hierarchy>")])
                for node in reversed(list(root.iter("node"))):
                    if node.get("package") == self.package and label in (node.get("text"), node.get("content-desc")):
                        return node
            time.sleep(0.3)
        raise RuntimeError(f"Expected app control missing: {label}")

    def tap(self, label):
        node = self.locate(label)
        bounds = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
        if not bounds:
            raise RuntimeError(f"Missing control bounds: {label}")
        left, top, right, bottom = map(int, bounds.groups())
        if left >= right or top >= bottom:
            raise RuntimeError(f"Control is not visible: {label}")
        self.run("shell", "input", "tap", (left + right) // 2, (top + bottom) // 2)

    def back(self):
        self.run("shell", "input", "keyevent", "KEYCODE_BACK")


def check(device):
    if not re.fullmatch(r"emulator-\d+", device.serial) and not any(
        device.run("shell", "getprop", prop) == "1" for prop in ("ro.boot.qemu", "ro.kernel.qemu")
    ):
        raise RuntimeError("An Android test emulator is required")
    device.locate("语音播报")
    pid = device.run("shell", "pidof", device.package)
    device.tap("更换")
    device.locate("里程播报声音")
    device.tap("管理")
    device.locate("声音管理")
    device.tap("系统声音")
    device.locate("系统声线")
    device.back()
    device.locate("声音管理")
    device.back()
    device.locate("里程播报声音")
    device.back()
    device.tap("更换")
    device.locate("里程播报声音")
    device.back()
    device.locate("更换")
    if device.run("shell", "pidof", device.package) != pid:
        raise RuntimeError("App restarted during navigation")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    executable = "adb.exe" if os.name == "nt" else "adb"
    adb = shutil.which("adb") or (str(Path(sdk) / "platform-tools" / executable) if sdk else executable)
    parser.add_argument("--adb", default=adb)
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--package", choices=("cn.roadmeter", "cn.roadmeter.showcase"), default="cn.roadmeter")
    args = parser.parse_args()
    try:
        check(Device(args.adb, args.serial, args.package))
    except (OSError, subprocess.TimeoutExpired, RuntimeError, ElementTree.ParseError) as error:
        sys.exit(f"FAIL: {error}")
    print("PASS: voice picker, management, system voice, back, close and reopen")
