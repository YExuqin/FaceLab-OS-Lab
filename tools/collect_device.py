"""Collect the debug app's private evidence with ADB run-as; never extracts templates."""
import argparse
import json
import re
import subprocess
from pathlib import Path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", help="Required when more than one device is connected")
    parser.add_argument("--output", type=Path, default=Path("evidence/device"))
    parser.add_argument("--trace-seconds", type=int, default=0)
    args = parser.parse_args()
    base = [args.adb] + (["-s", args.serial] if args.serial else [])

    def adb(*parts, binary=False):
        result = subprocess.run(base + list(parts), check=True, capture_output=True, timeout=120)
        return result.stdout if binary else result.stdout.decode("utf-8", "replace").strip()

    # get-state fails before writing outputs if no authorized target is connected.
    if adb("get-state") != "device":
        raise RuntimeError("No authorized Android device")
    args.output.mkdir(parents=True, exist_ok=True)
    metadata = {name: adb("shell", "getprop", prop) for name, prop in {"model": "ro.product.model", "manufacturer": "ro.product.manufacturer", "android_release": "ro.build.version.release", "sdk": "ro.build.version.sdk", "abis": "ro.product.cpu.abilist"}.items()}
    metadata["serial"] = adb("get-serialno")
    metadata["adb_version"] = adb("version")
    (args.output / "device.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8")
    listing = adb("shell", "run-as", "edu.swu.facelab", "find", "files/evidence", "-type", "f")
    count = 0
    for path in listing.splitlines():
        if not re.fullmatch(r"files/evidence/[a-zA-Z0-9_.-]+\.jsonl", path):
            raise ValueError(f"Unexpected evidence path: {path!r}")
        content = adb("exec-out", "run-as", "edu.swu.facelab", "cat", path, binary=True)
        (args.output / Path(path).name).write_bytes(content)
        count += 1
    for filename, command in {"meminfo.txt": ["shell", "dumpsys", "meminfo", "edu.swu.facelab"], "gfxinfo.txt": ["shell", "dumpsys", "gfxinfo", "edu.swu.facelab", "framestats"], "processes.txt": ["shell", "ps", "-A", "-T"]}.items():
        (args.output / filename).write_text(adb(*command), encoding="utf-8")
    if args.trace_seconds:
        if not 1 <= args.trace_seconds <= 60:
            parser.error("--trace-seconds must be 1..60")
        remote = "/data/misc/perfetto-traces/facelab.perfetto-trace"
        adb("shell", "perfetto", "-o", remote, "-t", f"{args.trace_seconds}s", "-a", "edu.swu.facelab,edu.swu.facelab:ai", "sched", "freq", "idle", "am", "wm", "gfx", "view", "binder_driver")
        adb("pull", remote, str(args.output / "facelab.perfetto-trace"))
    print(f"Collected {count} app event files to {args.output.resolve()}")


if __name__ == "__main__":
    main()
