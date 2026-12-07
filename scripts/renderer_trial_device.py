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
deadline = time.monotonic() + 150
while time.monotonic() < deadline:
    lines = subprocess.check_output([*adb, "logcat", "-d", "-s", "RendererTrial:I", "*:S"], text=True)
    marker = "RESULT " + token + " "
    for line in reversed(lines.splitlines()):
        if marker not in line:
            continue
        report = json.loads(line.split(marker, 1)[1])
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        if not report["complete"]:
            raise SystemExit(report["error"])
        runs = report["runs"]
        assert [r["path"] for r in runs] == ["ORIGINAL","DIRECT","LINHA_CLARA","LINHA_CLARA","DIRECT","ORIGINAL"]
        assert len({r["decoder"] for r in runs}) == 1
        for result in runs:
            assert result["surfacePsnr"] > 0 and result["cpuMsPerSecond"] >= 0
            print(result)
        raise SystemExit(0)
    time.sleep(3)
raise SystemExit("Renderer comparison timed out")
