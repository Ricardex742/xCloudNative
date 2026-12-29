#!/usr/bin/env bash
# The standard package has already passed its own launch and resume tests on this emulator.
set -euo pipefail
test "$(cat "$RUNNER_TEMP/beta/revision.txt")" = "$GITHUB_SHA"
bash scripts/smoke_device.sh "$RUNNER_TEMP/beta/xCLOUD-Beta.apk" emulator-5554 phone --experimental \
  --repeats 2 --report "$RUNNER_TEMP/android-beta-smoke.json"
python3 - <<'PY'
import json
import os
from pathlib import Path
root = Path(os.environ["RUNNER_TEMP"])
stable = json.loads((root / "signed-apk/app-release.apk.metadata.json").read_text())
beta = json.loads((root / "beta/xCLOUD-Beta.apk.metadata.json").read_text())
for field in ("versionCode", "versionName", "signingCertificateSHA256"):
    if stable[field] != beta[field]:
        raise SystemExit("As variantes divergem em " + field)
if stable["package"] + ".experimental" != beta["package"]:
    raise SystemExit("Pacotes incompatíveis com instalação em paralelo.")
PY
for suffix in '' '.experimental'; do
  package="com.xcloud.tclnative$suffix"
  adb -s emulator-5554 shell pm path "$package" | grep '^package:'
  scheme=xcloud
  if [ -n "$suffix" ]; then scheme=xcloud-beta; fi
  adb -s emulator-5554 shell cmd package resolve-activity --brief -a android.intent.action.VIEW \
    -d "$scheme://play/test" | grep -F "$package/"
done
