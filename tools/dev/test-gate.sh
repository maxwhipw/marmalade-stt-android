#!/usr/bin/env bash
# Merge gate: the unit tests of both fdroid variants, :textproc and release lint, run fresh,
# under the shared Gradle lock. Exits non-zero on any failure, so chain the push on it:
#   tools/dev/test-gate.sh && git commit ... && git push origin main
# Old test results are deleted first, so the printed counts can't come from an earlier run.
#
# It also fails when the version in app/build.gradle.kts is below the newest v* release tag's,
# and, when the native code, the patches or the build changed since origin/main (or with
# GATE_ASSEMBLE=1), builds the arm64 debug APK: that applies the patches, compiles sherpa-onnx
# and runs the packaged-bytes guard (no espeak/piper, no telemetry). The unit tests include the
# lockfile's telemetry denylist (DependencyDenylistTest) on every run.
#
# When the harness or an app file it mirrors changed since origin/main (tools/dev/asr-bench-paths.txt),
# or with GATE_ASRBENCH=1, it first runs the whole tools/asr-bench suite (#250) in the venv
# ASRBENCH_VENV names (absolute, or relative to $HOME; remote-gate.sh's 4th argument). That venv must
# be built from this ref's third_party/patches (asrbench.venv_check): the gate never rebuilds it, it
# fails and prints the rebuild command. A ref that changes the patches needs a venv built for it
# (setup.sh with VENV=<another name>); the shared one is rebuilt when the patches merge.
#
#   tools/dev/test-gate.sh --plan   # only print which optional steps would run, and why
set -euo pipefail
cd "$(dirname "$0")/../.."
plan=
if [[ "${1:-}" == --plan ]]; then plan=1; fi

# The working tree against where it branched from main, so uncommitted and new files count too.
base=$(git merge-base origin/main HEAD 2>/dev/null || true)
changed() {  # <pathspec...>: the files under them that changed since $base
  git diff --name-only "$base" -- "$@" && git ls-files --others --exclude-standard -- "$@"
}
native_paths=(third_party app/src/main/cpp ':(glob)app/src/*/jniLibs/**' app/build.gradle.kts app/gradle.lockfile
  textproc/build.gradle.kts build.gradle.kts settings.gradle.kts gradle.properties gradle)
mapfile -t asrbench_paths < <(grep -v -e '^#' -e '^[[:space:]]*$' tools/dev/asr-bench-paths.txt)
native_changes=
asrbench_changes=
if [[ -n "$base" ]] && ! { native_changes=$(changed "${native_paths[@]}") &&
                           asrbench_changes=$(changed "${asrbench_paths[@]}"); }; then
  echo "GATE FAILED: can't list the changes since origin/main" >&2
  exit 1
fi
why_run() {  # <force variable's value> <changes>: why an optional step runs, or nothing when it doesn't
  if [[ "$1" == 1 ]]; then echo "forced"
  elif [[ -z "$base" ]]; then echo "no merge-base with origin/main"
  elif [[ -n "$2" ]]; then echo "changed: $(head -3 <<<"$2" | paste -sd' ')$( (($(wc -l <<<"$2") > 3)) && echo " …")"
  fi
}
native_why=$(why_run "${GATE_ASSEMBLE:-}" "$native_changes")
asrbench_why=$(why_run "${GATE_ASRBENCH:-}" "$asrbench_changes")
if [[ -n "$plan" ]]; then
  plan_line() { if [[ -n "$2" ]]; then echo "$1: runs ($2)"; else echo "$1: skipped"; fi; }
  plan_line "asr-bench suite" "$asrbench_why"
  plan_line "Native build" "$native_why"
  exit 0
fi

# A release is cut on a release branch, so main can fall behind the published version (#145).
# Building over a newer install, or bumping "one patch" from there, would then be a downgrade.
# Final releases only (vX.Y.Z, F-Droid's UpdateCheckMode filter): a v1.3.0-rc1 must not count.
newest=$(git tag -l 'v[0-9]*' | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -1 || true)
if [[ -z "$newest" ]]; then
  echo "GATE FAILED: no vX.Y.Z release tags in this clone (git fetch --tags origin)" >&2
  exit 1
fi
version_of() {  # <build.gradle.kts text on stdin> <versionName|versionCode>
  sed -nE "s/^ *$1 = \"?([^\"]+)\"?\$/\\1/p" | head -1
}
name=$(version_of versionName <app/build.gradle.kts)
code=$(version_of versionCode <app/build.gradle.kts)
tag_name=${newest#v}
tag_code=$(git show "$newest:app/build.gradle.kts" 2>/dev/null | version_of versionCode || true)
if ! [[ $code =~ ^[0-9]+$ && $tag_code =~ ^[0-9]+$ && -n $name ]]; then
  echo "GATE FAILED: can't read the version from app/build.gradle.kts or $newest's ('$name', '$code', '$tag_code')" >&2
  exit 1
fi
if [[ "$(printf '%s\n%s\n' "$tag_name" "$name" | sort -V | head -1)" != "$tag_name" ]] || ((code < tag_code)); then
  echo "GATE FAILED: app/build.gradle.kts has $name ($code), below the newest release $newest ($tag_code)" >&2
  exit 1
fi
echo "Version $name ($code), newest release $newest ($tag_code)"

log=$(mktemp)
trap 'rm -f "$log"' EXIT

# The asr-bench suite (about a minute), before the long Gradle run so a red harness fails fast.
# #127 and #234 each left it red on main: the Gradle tests don't cover it.
if [[ -n "$asrbench_why" ]]; then
  echo "asr-bench suite runs ($asrbench_why)"
  venv=${ASRBENCH_VENV:-}
  if [[ -z "$venv" ]]; then
    echo "GATE FAILED: the asr-bench suite must run, but ASRBENCH_VENV doesn't name the harness venv" \
         "(the one tools/asr-bench/setup.sh built; remote-gate.sh's 4th argument)" >&2
    exit 1
  fi
  venv=${venv#\~/}  # a quoted ~/ reaches here literally (remote-gate.sh quotes its arguments)
  [[ "$venv" == /* ]] || venv=$HOME/$venv
  if [[ ! -x "$venv/bin/python" ]]; then
    echo "GATE FAILED: $venv/bin/python doesn't exist (ASRBENCH_VENV)" >&2
    exit 1
  fi
  # The venv stays read-only to the gate: a stale one fails it with the rebuild command, never a rebuild.
  if ! (cd tools/asr-bench && env -u PATCH_ROOT "$venv/bin/python" -m asrbench.venv_check --venv "$venv"); then
    if grep -q '^third_party/patches' <<<"$asrbench_changes"; then
      echo "This ref changes third_party/patches: build a venv for it (setup.sh with VENV=<another name>)" \
           "and pass that, rather than rebuilding the shared one before the merge." >&2
    fi
    echo "GATE FAILED (asr-bench venv)" >&2
    exit 1
  fi
  if ! (cd tools/asr-bench && ORT_DISABLE_TELEMETRY=1 env -u PATCH_ROOT timeout 1800 \
          "$venv/bin/python" -m unittest discover -s tests -v) >"$log" 2>&1; then
    grep -E '^(FAIL|ERROR):' "$log" || true
    tail -60 "$log"
    echo "GATE FAILED (asr-bench suite)" >&2
    exit 1
  fi
  # The gate runs in a full checkout and a setup.sh venv, so a test skipping for a missing repo file, venv
  # record or harness package means it lost what it checks (#184: a "248 OK" hid a real failure that way).
  # Expected: the two turbo_quantize tests ("needs onnx", which only the turbo export venv has).
  if grep -E "skipped '(needs the repo|not a setup.sh venv|[a-z_-]+ not installed)" "$log"; then
    echo "GATE FAILED: asr-bench tests skipped for a file, venv record or package they need (above)" >&2
    exit 1
  fi
  grep -E '^(Ran|OK)' "$log"
else
  echo "asr-bench suite skipped: nothing in tools/dev/asr-bench-paths.txt changed since origin/main"
fi

rm -rf app/build/test-results/testFdroidDebugUnitTest app/build/test-results/testFdroidReleaseUnitTest
# The timeout covers only the build: waiting for the shared Gradle lock (another project's build) doesn't count.
gradle() {
  flock "$HOME/.cache/marmalade-gradle.lock" timeout 3000 ./gradlew --no-daemon \
    -Pkotlin.compiler.execution.strategy=in-process "$@" >"$log" 2>&1
}
if ! gradle :app:testFdroidDebugUnitTest :app:testFdroidReleaseUnitTest :textproc:test :app:lintFdroidRelease -q; then
  grep -v '^w:' "$log" | tail -30
  echo "GATE FAILED" >&2
  exit 1
fi
python3 - <<'PY'
import glob, re, sys
bad = 0
for v in ("testFdroidDebugUnitTest", "testFdroidReleaseUnitTest"):
    t = f = 0
    for p in glob.glob(f"app/build/test-results/{v}/*.xml"):
        m = re.search(r'tests="(\d+)".*?failures="(\d+)".*?errors="(\d+)"', open(p).read(2000), re.S)
        t += int(m[1]); f += int(m[2]) + int(m[3])
    print(v, "tests", t, "failures", f)
    bad |= f > 0 or t == 0
sys.exit(1 if bad else 0)
PY

if [[ -n "$native_why" ]]; then
  # The guard writes its report only when its scan passed. Deleting it first means the scan can't be
  # skipped as up to date, and no report afterwards means it didn't run or didn't pass.
  report=app/build/reports/packaged-bytes/fdroidDebug-apk.txt
  rm -f "$report"
  # Its own run: -PabiFilters must not apply to the unit tests above.
  if ! gradle :app:assembleFdroidDebug -PabiFilters=arm64-v8a; then
    grep -v '^w:' "$log" | tail -30
    echo "GATE FAILED (native build or packaged-bytes guard)" >&2
    exit 1
  fi
  if [[ ! -s "$report" ]]; then
    echo "GATE FAILED: the packaged-bytes guard left no report ($report): it didn't scan the APKs" >&2
    exit 1
  fi
  echo "Packaged-bytes guard passed:"
  cat "$report"
else
  echo "Native build skipped: nothing under ${native_paths[*]} changed since origin/main"
fi
echo "GATE OK"
