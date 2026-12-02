"""Run the production-layout instrumentation on a selected, already running firmware VM.

Install the release APK and its matching releaseAndroidTest APK beforehand using
replace mode for the active user. This script never boots, installs, clears data,
changes authorizations, or writes telemetry. It restores the original night mode.
"""
import argparse
import base64
import json
from pathlib import Path
import re
import shlex
import subprocess

PACKAGE = "com.catfish.battery"
RUNNER = PACKAGE + ".test/" + PACKAGE + ".UiSmokeInstrumentation"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only explicit emulator transports are allowed")
    args.output.mkdir(parents=True, exist_ok=True)

    def adb(*parts, timeout=40):
        return subprocess.check_output(["adb", "-s", args.serial, *parts], timeout=timeout).decode(errors="replace").strip()

    def shell(*parts, timeout=40):
        return adb("shell", shlex.join(parts), timeout=timeout)

    assert shell("getprop", "ro.kernel.qemu") == "1", "Not a VM"
    user = shell("am", "get-current-user")
    original = shell("cmd", "uimode", "night").split(":")[-1].strip()
    assert original in ("yes", "no", "auto"), original
    report = {"serial": args.serial, "user": user, "model": shell("getprop", "ro.product.model"),
              "sdk": shell("getprop", "ro.build.version.sdk"), "size": shell("wm", "size"),
              "density": shell("wm", "density"), "originalNightMode": original,
              "inputMethods": shell("ime", "list", "-s"), "themes": {}}
    try:
        for theme, mode in [("day", "no"), ("night", "yes")]:
            print(args.serial + " " + theme + " starting", flush=True)
            shell("cmd", "uimode", "night", mode)
            raw = shell("am", "instrument", "--user", user, "-w", "-e", "user", user, "-e", "theme", theme, RUNNER, timeout=240)
            (args.output / (theme + "-instrumentation.txt")).write_text("\n".join(
                line for line in raw.splitlines() if not line.startswith(("INSTRUMENTATION_STATUS: image", "INSTRUMENTATION_RESULT: views="))))
            folder = args.output / theme
            folder.mkdir(exist_ok=True)
            event, written = {}, set()
            for line in raw.splitlines():
                if line.startswith("INSTRUMENTATION_STATUS: "):
                    key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
                    event[key] = value
                elif line.startswith("INSTRUMENTATION_STATUS_CODE:"):
                    if "imageChunk" in event:
                        name = event["imageName"]
                        assert re.fullmatch(r"[a-z-]+", name)
                        with (folder / (name + ".png")).open("ab" if name in written else "wb") as image:
                            image.write(base64.b64decode(event["imageChunk"]))
                        written.add(name)
                    event = {}
                elif line.startswith("INSTRUMENTATION_RESULT: views="):
                    (folder / "views.json").write_text(line.partition("views=")[2])
            report["themes"][theme] = "PASS" if "INSTRUMENTATION_RESULT: result=PASS" in raw else "FAILED"
            assert report["themes"][theme] == "PASS", raw[-2500:]
            print(args.serial + " " + theme + " PASS", flush=True)
    finally:
        shell("cmd", "uimode", "night", original)
        report["restoredNightMode"] = shell("cmd", "uimode", "night")
        (args.output / "coverage.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
        # Some OEMs leave a black target window after instrumentation ends. Start a fresh process after
        # this VM-only test, preserving all application data and authorization.
        shell("am", "force-stop", "--user", user, PACKAGE)
        shell("am", "start", "--user", user, "-n", PACKAGE + "/.BatteryActivity", "--es", "page", "status", "--es", "view", "schematic")


if __name__ == "__main__":
    main()
