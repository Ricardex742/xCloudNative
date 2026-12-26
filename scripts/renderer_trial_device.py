#!/usr/bin/env python3
"""Run the on-device presentation comparison on a connected Android device."""
import argparse
import json
from pathlib import Path
import subprocess
import time
import uuid

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("output", type=Path)
parser.add_argument("--serial", required=True)
args = parser.parse_args()
adb = ["adb", "-s", args.serial]
token = str(uuid.uuid4())
activity = "com.xcloud.tclnative/.renderer.trial.RendererTrialActivity"
subprocess.run([*adb, "shell", "am", "start", "-W", "-n", activity, "--es", "trial_id", token], check=True)
deadline = time.monotonic() + 420
while time.monotonic() < deadline:
    lines = subprocess.check_output([*adb, "logcat", "-d", "-s", "RendererTrial:I", "*:S"], text=True)
    marker = "RESULT " + token + " "
    for line in reversed(lines.splitlines()):
        if marker not in line:
            continue
        report = json.loads(line.split(marker, 1)[1])
        prefix = "PASS " + token + " "
        passes = {}
        for entry in lines.splitlines():
            if prefix in entry:
                index, body = entry.split(prefix, 1)[1].split(" ", 1)
                passes[int(index)] = json.loads(body)
        report["runs"] = [passes[i] for i in sorted(passes)]
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        if not report["complete"]:
            raise SystemExit(report["error"])
        runs = report["runs"]
        paths = ["ORIGINAL", "DIRECT", "SHARP_100", "FSR1"]
        assert [r["path"] for r in runs] == paths + paths[::-1]
        errors = [r for r in runs if "error" in r]
        if errors:
            raise SystemExit(errors)
        assert len({r["decoder"] for r in runs}) == 1
        for result in runs:
            assert result["surfacePsnr"] > 0 and result["cpuMsPerSecond"] >= 0
            assert result.get("filterApplied", True), result.get("filter")
            assert not result["verticallyInverted"], result["path"]
            if result["path"] == "FSR1":
                assert result["surfaceWidth"] == 2560 and result["surfaceHeight"] == 1440
                assert result["draws"] == result["filteredDraws"] > 0
                # A misplaced marker or an upside-down frame (about 13 dB)
                # must not pass just because the filter submitted its draws.
                assert result["surfacePsnr"] >= 20, result["surfacePsnr"]
            print(result)
        raise SystemExit(0)
    time.sleep(3)
subprocess.run([*adb, "logcat", "-d", "-t", "250", "-s", "AndroidRuntime:E", "RendererTrial:I", "MediaCodec:E", "*:S"])
raise SystemExit("Renderer comparison timed out")
