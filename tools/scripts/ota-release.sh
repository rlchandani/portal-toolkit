#!/usr/bin/env bash
# Publishes a Portal Toolkit wireless (OTA) update as a GitHub Release.
#
#   tools/scripts/ota-release.sh [--dry-run] [--notes "One-line what's new"] [--github-build]
#   tools/scripts/ota-release.sh --verify-only
#
# Spec: docs/plans/ota-github-releases-2026-11-08.md (portal repo). The phone installs
# releases/latest/download/portal-toolkit-latest.json, so this script:
#   1. guards: clean tree, on feat/toolkit-1.7.10 or main, versionCode > the published one,
#      tag not taken, HEAD already on the GitHub repo (publish only)
#   2. runs the gate (unit tests, debug build, androidTest compile)
#   3. checks the debug APK: package, versionCode, and that it is signed only by the pinned key
#   4. writes portal-toolkit-latest.json (sha256, size, apkUrl, ...)
#   5. gh release create toolkit-v<versionName> --latest with portal-toolkit.apk + the json
#   6. downloads both back from the public releases/latest/download/ URLs and re-verifies
# --dry-run does everything except step 5 and 6 (it verifies the staged files instead).
# --github-build compiles nothing here. Every check of this exact commit must have passed on GitHub, and the
# unsigned APK comes from .github/workflows/release-build.yml. GitHub's signed build record must name this
# repository, that workflow, main and this commit; only then is the APK signed here, so the key never leaves
# this machine. Needs a gh that knows --source-digest (GH_VERIFY can point at one).
# --verify-only repeats step 6 for the version in this checkout, after a run that stopped once it had published.
# It changes nothing. The local APK is gone by then, so the public files are checked against each other, the
# version and the pinned key.
# Never prints credentials: it only ever shows versions, digests, sizes and public URLs.
set -euo pipefail

readonly REPO="rlchandani/portal-toolkit"
readonly PACKAGE="com.portalinstaller"
readonly PINNED_SHA256="e24bdc86f409906e9db72807989760c6bbad43675f176553339f8fe299bb5f15"
readonly APK_ASSET="portal-toolkit.apk"
readonly JSON_ASSET="portal-toolkit-latest.json"
readonly TAG_PREFIX="toolkit-v"
readonly ALLOWED_BRANCHES=("feat/toolkit-1.7.10" "main")
readonly LATEST_BASE="https://github.com/${REPO}/releases/latest/download"
readonly BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-/opt/homebrew/share/android-commandlinetools/build-tools/36.0.0}"
readonly APKSIGNER="${BUILD_TOOLS}/apksigner"
readonly AAPT2="${BUILD_TOOLS}/aapt2"
readonly ZIPALIGN="${BUILD_TOOLS}/zipalign"
readonly BUILD_WORKFLOW=".github/workflows/release-build.yml"
readonly BUILD_ARTIFACT="release-apk-unsigned"
readonly UNSIGNED_APK="app-release-unsigned.apk"
readonly REQUIRED_CHECKS="Android checks|release build"
# The same file app/build.gradle.kts reads.
readonly SIGNING_PROPERTIES="${PORTAL_TOOLKIT_KEYSTORE_PROPERTIES:-$HOME/.portal-toolkit-signing/keystore.properties}"
readonly GH_VERIFY="${GH_VERIFY:-gh}"
readonly MANIFEST_SCHEMA=1
readonly DOWNLOAD_ATTEMPTS=18  # GitHub can take over a minute to point latest/ at a new release
readonly DOWNLOAD_WAIT_SECONDS=10
export JAVA_HOME="${JAVA_HOME:-$HOME/Library/Java/JavaVirtualMachines/jbr-21.0.11/Contents/Home}"

dry_run=0
github_build=0
verify_only=0
notes=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run) dry_run=1; shift ;;
    --github-build) github_build=1; shift ;;
    --verify-only) verify_only=1; shift ;;
    --notes) notes="${2:?--notes needs a value}"; shift 2 ;;
    -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

step() { printf '\n==> %s\n' "$*"; }
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
sha256_of() { shasum -a 256 "$1" | awk '{print $1}'; }
size_of() { wc -c < "$1" | tr -d ' '; }
json_field() { python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$1" "$2"; }

# Exactly one signer, and it is the pinned certificate.
check_signer() {
  local apk="$1" digests
  digests="$("$APKSIGNER" verify --print-certs "$apk" | sed -n 's/^Signer #[0-9]* certificate SHA-256 digest: //p')"
  [[ -n "$digests" ]] || fail "apksigner found no signer in $(basename "$apk")"
  [[ "$(printf '%s\n' "$digests" | wc -l | tr -d ' ')" == "1" ]] || fail "$(basename "$apk") has more than one signer"
  [[ "$digests" == "$PINNED_SHA256" ]] || fail "$(basename "$apk") is signed by $digests, not the pinned key $PINNED_SHA256"
  echo "Signer SHA-256: $digests (pinned)"
}

check_badging() {
  local apk="$1" badging
  badging="$("$AAPT2" dump badging "$apk")" || fail "aapt2 couldn't read $(basename "$apk")"
  badging="${badging%%$'\n'*}"  # first line only; piping to head would SIGPIPE under pipefail
  [[ "$badging" == *"name='${PACKAGE}'"* ]] || fail "APK package is not ${PACKAGE}"
  [[ "$badging" == *"versionCode='${version_code}'"* ]] || fail "APK versionCode is not ${version_code}"
  echo "APK: ${PACKAGE} versionCode ${version_code}"
}

verify_pair() {
  local dir="$1"
  [[ "$(sha256_of "$dir/$APK_ASSET")" == "$apk_sha" ]] || fail "$APK_ASSET SHA-256 differs from the manifest"
  [[ "$(size_of "$dir/$APK_ASSET")" == "$apk_size" ]] || fail "$APK_ASSET size differs from the manifest"
  [[ "$(json_field "$dir/$JSON_ASSET" sha256)" == "$apk_sha" ]] || fail "$JSON_ASSET sha256 is wrong"
  [[ "$(json_field "$dir/$JSON_ASSET" versionCode)" == "$version_code" ]] || fail "$JSON_ASSET versionCode is wrong"
  [[ "$(json_field "$dir/$JSON_ASSET" apkUrl)" == "$apk_url" ]] || fail "$JSON_ASSET apkUrl is wrong"
  check_signer "$dir/$APK_ASSET"
}

# Fetches what phones get into $work/back, once GitHub serves this version.
download_back() {
  local attempt
  step "Download back from ${LATEST_BASE}/ and re-verify"
  mkdir "$work/back"
  for attempt in $(seq 1 "$DOWNLOAD_ATTEMPTS"); do
    if curl -fsSL -o "$work/back/$JSON_ASSET" "${LATEST_BASE}/${JSON_ASSET}" &&
       [[ "$(json_field "$work/back/$JSON_ASSET" versionCode)" == "$version_code" ]]; then break; fi
    [[ "$attempt" == "$DOWNLOAD_ATTEMPTS" ]] && fail "The latest release doesn't serve versionCode $version_code yet"
    sleep "$DOWNLOAD_WAIT_SECONDS"
  done
  curl -fsSL -o "$work/back/$APK_ASSET" "${LATEST_BASE}/${APK_ASSET}" || fail "Couldn't download $APK_ASSET"
}

# gh uploads into a draft and publishes it last, so a run killed in between leaves the draft behind.
refuse_draft() {
  local draft
  draft="$(gh release view "$tag" --repo "$REPO" --json isDraft --jq .isDraft 2>/dev/null || true)"
  [[ "$draft" != true ]] || fail "An earlier run stopped halfway and left the draft $tag. Remove it, then release again: gh release delete $tag --repo $REPO"
}

# Runs at every exit: removes the work files and says what a stopped run left on GitHub.
clean_up() {
  rm -rf "$work"
  case "$stage" in
    publishing) echo "Stopped while publishing: GitHub may hold a draft of $tag. Run this again; it names the draft if there is one. If $tag is already public, use --verify-only." >&2 ;;
    published) echo "$tag is published, but the download check didn't finish. Repeat it with --verify-only." >&2 ;;
  esac
}

# Prints the release build's run id if every check of head_sha on main passed.
passed_build_run() {
  local runs
  runs="$(gh run list --repo "$REPO" --commit "$head_sha" --branch main --event push --limit 50 \
    --json databaseId,name,status,conclusion)" || fail "Couldn't read the checks on GitHub"
  REQUIRED="$REQUIRED_CHECKS" python3 -I -c '
import json, os, sys
runs = json.load(sys.stdin)
bad = {r["name"] for r in runs if (r["status"], r["conclusion"]) != ("completed", "success")}
missing = set(os.environ["REQUIRED"].split("|")) - {r["name"] for r in runs}
if bad or missing:
    sys.exit(f"Not passed: {sorted(bad | missing)}")
print(next(r["databaseId"] for r in runs if r["name"] == "release build"))' <<<"$runs"
}

# Downloads GitHub's unsigned APK to $1 and checks its build record.
fetch_github_build() {
  local target="$1" run_id
  run_id="$(passed_build_run)" || fail "Not every check of $head_sha has passed on GitHub"
  echo "Every check of $head_sha passed"
  gh run download "$run_id" --repo "$REPO" --name "$BUILD_ARTIFACT" --dir "$work/github" ||
    fail "Couldn't download the APK of run $run_id (kept 7 days; re-run the release build)"
  [[ -f "$work/github/$UNSIGNED_APK" ]] || fail "GitHub's build has no $UNSIGNED_APK"
  "$GH_VERIFY" attestation verify "$work/github/$UNSIGNED_APK" --repo "$REPO" \
    --signer-workflow "$REPO/$BUILD_WORKFLOW" --source-ref refs/heads/main --source-digest "$head_sha" \
    --signer-digest "$head_sha" --deny-self-hosted-runners >/dev/null ||
    fail "GitHub's build record doesn't match this APK, main and $head_sha"
  if "$APKSIGNER" verify "$work/github/$UNSIGNED_APK" >/dev/null 2>&1; then
    fail "GitHub's APK is already signed; no key belongs there"
  fi
  mv "$work/github/$UNSIGNED_APK" "$target"
  echo "GitHub built this APK from this commit"
}

# One value of the signing properties. Escapes are refused rather than misread.
signing_property() {
  python3 -I -c '
import sys
path, wanted = sys.argv[1:]
for line in open(path, encoding="utf-8"):
    key, found, value = line.lstrip().rstrip("\r\n").partition("=")
    if found and key.strip() == wanted:
        value = value.lstrip()
        if not value or "\\" in value:
            sys.exit(f"{wanted} is empty or has a backslash")
        print(value)
        break
else:
    sys.exit(f"{wanted} is missing")' "$SIGNING_PROPERTIES" "$1" || fail "Couldn't read $1 from the signing properties"
}

# Signs $1 in place with the household release key, scheme v2 only, as Gradle does. Passwords go by environment, not argv.
sign_apk() {
  local apk="$1" store alias store_pass key_pass
  store="$(signing_property storeFile)" || exit 1
  alias="$(signing_property keyAlias)" || exit 1
  store_pass="$(signing_property storePassword)" || exit 1
  key_pass="$(signing_property keyPassword)" || exit 1
  OTA_STORE_PASS="$store_pass" OTA_KEY_PASS="$key_pass" "$APKSIGNER" sign --ks "$store" --ks-key-alias "$alias" \
    --ks-pass env:OTA_STORE_PASS --key-pass env:OTA_KEY_PASS \
    --v3-signing-enabled false --v4-signing-enabled false "$apk" || fail "Signing failed"
  "$ZIPALIGN" -c -p 4 "$apk" >/dev/null || fail "The signed APK isn't aligned; Android would refuse it"
  echo "Signed on this machine"
}

cd "$(git rev-parse --show-toplevel)"
for tool in "$APKSIGNER" "$AAPT2"; do [[ -x "$tool" ]] || fail "Missing $tool (set ANDROID_BUILD_TOOLS)"; done
command -v gh >/dev/null || fail "Missing gh (GitHub CLI)"
command -v python3 >/dev/null || fail "Missing python3"
if [[ "$github_build" == 1 ]]; then
  [[ -x "$ZIPALIGN" ]] || fail "Missing $ZIPALIGN (set ANDROID_BUILD_TOOLS)"
  [[ -f "$SIGNING_PROPERTIES" ]] || fail "Missing the signing properties (set PORTAL_TOOLKIT_KEYSTORE_PROPERTIES)"
  verify_help="$("$GH_VERIFY" attestation verify --help 2>/dev/null || true)"
  [[ "$verify_help" == *--source-digest* ]] || fail "--github-build needs a newer gh (set GH_VERIFY)"
fi

gradle_file="app/build.gradle.kts"
version_code="$(sed -n 's/^ *versionCode = \([0-9][0-9]*\).*/\1/p' "$gradle_file" | head -1)"
version_name="$(sed -n 's/^ *versionName = "\([^"]*\)".*/\1/p' "$gradle_file" | head -1)"
min_sdk="$(sed -n 's/^ *minSdk = \([0-9][0-9]*\).*/\1/p' "$gradle_file" | head -1)"
[[ -n "$version_code" && -n "$version_name" && -n "$min_sdk" ]] || fail "Couldn't read versionCode/versionName/minSdk from $gradle_file"
[[ "$version_name" =~ ^[0-9A-Za-z._-]+$ ]] || fail "versionName '$version_name' isn't tag-safe"
tag="${TAG_PREFIX}${version_name}"
apk_url="https://github.com/${REPO}/releases/download/${tag}/${APK_ASSET}"
stage="preparing"
work="$(mktemp -d "${TMPDIR:-/tmp}/ota-release.XXXXXX")"
trap clean_up EXIT

if [[ "$verify_only" == 1 ]]; then
  refuse_draft
  download_back
  apk_sha="$(json_field "$work/back/$JSON_ASSET" sha256)"
  apk_size="$(json_field "$work/back/$JSON_ASSET" size)"
  verify_pair "$work/back"
  check_badging "$work/back/$APK_ASSET"
  echo "Verified Portal Toolkit $version_name: phones update from ${LATEST_BASE}/${JSON_ASSET}"
  exit 0
fi

step "Guards"
[[ -z "$(git status --porcelain)" ]] || fail "Working tree is not clean; commit or stash first"
branch="$(git rev-parse --abbrev-ref HEAD)"
allowed=0
for b in "${ALLOWED_BRANCHES[@]}"; do [[ "$branch" == "$b" ]] && allowed=1; done
[[ "$allowed" == 1 ]] || fail "Release from ${ALLOWED_BRANCHES[*]} only (on $branch)"
[[ -n "$notes" ]] || notes="$(git log -1 --format=%s)"
notes="$(printf '%s' "$notes" | tr '\n' ' ')"
head_sha="$(git rev-parse HEAD)"
echo "Branch $branch at ${head_sha:0:12}; Portal Toolkit $version_name (versionCode $version_code)"

refuse_draft
published_code=0
http_code="$(curl -sSL -o "$work/published.json" -w '%{http_code}' "${LATEST_BASE}/${JSON_ASSET}" || true)"
case "$http_code" in
  200) published_code="$(json_field "$work/published.json" versionCode)" ;;
  404)
    # Also what a release without the manifest, or a hiccup, looks like: then the version check would be skipped.
    releases="$(gh release list --repo "$REPO" --limit 1 --json tagName --jq length)" || fail "Couldn't read the releases on GitHub"
    [[ "$releases" == 0 ]] || fail "GitHub has releases, but the latest one serves no $JSON_ASSET"
    echo "No release published yet" ;;
  *) fail "Couldn't read the published manifest (HTTP $http_code)" ;;
esac
echo "Published versionCode: $published_code"
(( version_code > published_code )) || fail "versionCode $version_code must be higher than the published $published_code: bump the version"
if gh release view "$tag" --repo "$REPO" >/dev/null 2>&1; then fail "Release $tag already exists"; fi
if [[ "$dry_run" == 0 ]]; then
  remote="$(git remote -v | awk '$3 == "(push)" {print $1, $2}' |
    grep -E " (https://|git@)github\.com[/:]${REPO}(\.git)?$" | awk '{print $1; exit}' || true)"
  [[ -n "$remote" ]] || fail "No git remote points at ${REPO}"
  git fetch -q "$remote" "$branch" || fail "Couldn't fetch $branch from $remote"
  git merge-base --is-ancestor HEAD FETCH_HEAD || fail "Push $branch to $remote first: the release tag points at HEAD"
  # A tag left without a release would win over --target and point at another commit.
  remote_tag="$(git ls-remote --tags "$remote" "refs/tags/$tag")" || fail "Couldn't read the tags on $remote"
  [[ -z "$remote_tag" ]] || fail "Tag $tag already exists without a release"
fi

if [[ "$github_build" == 1 ]]; then
  step "Gate and build, done on GitHub"
  fetch_github_build "$work/$APK_ASSET"
  step "Sign and verify the APK"
  sign_apk "$work/$APK_ASSET"
else
  step "Gate"
  ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin \
    --no-daemon -q -Dorg.gradle.jvmargs=-Xmx4g

  step "Build and verify the APK"
  # Release build (not debuggable), signed with the household release key, like Hearth.
  ./gradlew :app:assembleRelease --no-daemon -q -Dorg.gradle.jvmargs=-Xmx4g
  built="app/build/outputs/apk/release/app-release.apk"
  [[ -f "$built" ]] || fail "Missing $built"
  cp "$built" "$work/$APK_ASSET"
fi
check_signer "$work/$APK_ASSET"
check_badging "$work/$APK_ASSET"
apk_sha="$(sha256_of "$work/$APK_ASSET")"
apk_size="$(size_of "$work/$APK_ASSET")"
echo "SHA-256 $apk_sha, $apk_size bytes"

step "Write $JSON_ASSET"
# Values travel as argv (never interpolated into code), so quotes in the notes can't break the JSON.
python3 -I - "$work/$JSON_ASSET" "$MANIFEST_SCHEMA" "$PACKAGE" "$version_code" "$version_name" \
  "$apk_sha" "$apk_size" "$apk_url" "$min_sdk" "$notes" <<'PY'
import json, sys
path, schema, package, code, name, sha, size, url, min_sdk, notes = sys.argv[1:]
manifest = {"schema": int(schema), "packageName": package, "versionCode": int(code), "versionName": name,
            "sha256": sha, "size": int(size), "apkUrl": url, "minSdk": int(min_sdk), "notes": notes.strip()}
with open(path, "w") as out:
    json.dump(manifest, out, indent=2)
    out.write("\n")
PY

if [[ "$dry_run" == 1 ]]; then
  step "Dry run: verify the staged assets"
  verify_pair "$work"
  echo "Manifest:"; cat "$work/$JSON_ASSET"
  echo "Dry run OK. Would run: gh release create $tag --repo $REPO --latest --target ${head_sha:0:12} $APK_ASSET $JSON_ASSET"
  exit 0
fi

step "Publish $tag"
stage="publishing"
gh release create "$tag" "$work/$APK_ASSET" "$work/$JSON_ASSET" --repo "$REPO" --latest \
  --target "$head_sha" --title "Portal Toolkit $version_name" --notes "$notes"

stage="published"
download_back
cmp -s "$work/back/$JSON_ASSET" "$work/$JSON_ASSET" || fail "Downloaded $JSON_ASSET differs from the uploaded one"
verify_pair "$work/back"
stage="done"
echo "Published Portal Toolkit $version_name: phones update from ${LATEST_BASE}/${JSON_ASSET}"
