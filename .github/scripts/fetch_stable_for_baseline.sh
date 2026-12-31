#!/usr/bin/env bash
# Use the published current stable APK as a same-emulator startup/PSS baseline.
# No app data or tokens are passed to the test.
set -euo pipefail
out="${1:?output APK path}"
meta="${2:?output metadata path}"
gh api "repos/$GITHUB_REPOSITORY/releases/latest" > "$meta"
readarray -t info < <(python3 - "$meta" <<'PY'
import json, re, sys
data = json.load(open(sys.argv[1], encoding="utf-8"))
tag = data["tag_name"]
if data.get("draft") or data.get("prerelease") or not re.fullmatch(r"v[0-9]+\.[0-9]+", tag):
    raise SystemExit("Current release is not stable")
expected = f"SpeedTester-{tag[1:]}.apk"
assets = [a for a in data["assets"] if a["name"] == expected and a["state"] == "uploaded"]
if len(assets) != 1 or not re.fullmatch(r"sha256:[0-9a-f]{64}", assets[0].get("digest", "")):
    raise SystemExit("Missing unique stable APK/digest to benchmark")
print(tag)
print(expected)
print(assets[0]["digest"].split(":")[1])
PY
)
[[ ${#info[@]} -eq 3 ]] || { echo "Stable release metadata invalid" >&2; exit 1; }
gh release download "${info[0]}" --repo "$GITHUB_REPOSITORY" --pattern "${info[1]}" --output "$out"
echo "${info[2]}  $out" | sha256sum --check -
