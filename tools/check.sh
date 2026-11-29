#!/bin/bash
# All of Handheld Forge's checks on this PC, before any push to main:
# desktop lint and tests (GUI headless), the catalog's download links, the Android build and unit tests.
# Build output goes to RAM (/tmp/handheld-forge-build/check, emptied at the end); the Python test tools
# live in ~/.cache/handheld-forge/check-venv so they don't download again after a reboot.
#   tools/check.sh
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
cd "$repo"
build=/tmp/handheld-forge-build/check  # its own folder: builders use /tmp/handheld-forge-build/<piece>
venv=$HOME/.cache/handheld-forge/check-venv
trap 'rm -rf "$build"' EXIT
mkdir -p "$build"
before=$(git status --porcelain)
export PYTHONDONTWRITEBYTECODE=1 PYTHONPYCACHEPREFIX="$build/pycache"

step() { echo; echo "== $* ($(date +%H:%M:%S))"; }

step "Desktop: test tools"
if [ ! -x "$venv/bin/python" ]; then python3 -m venv "$venv"; fi
"$venv/bin/pip" install -q --disable-pip-version-check 'PySide6>=6.6' 'cryptography>=42' 'pytest>=8' 'ruff>=0.5'

step "Desktop: lint"
"$venv/bin/ruff" check --no-cache .

step "Desktop: tests (GUI headless)"
QT_QPA_PLATFORM=offscreen PYTHONPATH="$repo" "$venv/bin/python" -m pytest -q -p no:cacheprovider \
  --basetemp="$build/pytest" tests

step "Catalog: download links"
python3 -B tests/check_catalog_links.py

step "Android: build and unit tests"
echo 'allprojects { layout.buildDirectory.set(new File("/tmp/handheld-forge-build/check/out/${project.name}")) }' > "$build/ram.gradle"
distrobox enter dev -- bash -c "cd '$repo/android' && ANDROID_HOME=\$HOME/Android/Sdk ./gradlew --no-daemon -q --max-workers=8 \
  -I $build/ram.gradle --project-cache-dir $build/cache -Pkotlin.project.persistent.dir=$build/kotlin \
  :app:assembleDebug :app:testDebugUnitTest"

python3 - "$build/out/app/test-results" <<'PY'
import sys, pathlib, xml.etree.ElementTree as ET
t = f = 0
for x in pathlib.Path(sys.argv[1]).rglob("*.xml"):
    r = ET.parse(x).getroot(); t += int(r.get("tests", 0)); f += int(r.get("failures", 0)) + int(r.get("errors", 0))
print(f"Android unit tests: {t} run, {f} fail")
sys.exit(1 if f or not t else 0)
PY
if [ "$(git status --porcelain)" != "$before" ]; then
  echo "check: the checks left files in the repo:"; git status --short; exit 1
fi
step "All checks passed"
