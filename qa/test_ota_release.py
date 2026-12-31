# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""ota-release.sh --github-build against fake GitHub and signing tools: no network, no key, no Gradle."""

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "tools/scripts/ota-release.sh"
REPO = "rlchandani/portal-toolkit"
PINNED = re.search(r'PINNED_SHA256="([0-9a-f]{64})"', SCRIPT.read_text()).group(1)
UNSIGNED = b"UNSIGNED APK"
PASSWORD = "fake-store-password"
FLAGS = {
    "--repo": REPO,
    "--signer-workflow": f"{REPO}/.github/workflows/release-build.yml",
    "--source-ref": "refs/heads/main",
}

# One program plays every outside tool. Its state is the directory in FAKE_STATE.
FAKE_TOOL = r'''
import hashlib, json, os, shutil, signal, sys
from pathlib import Path

state = Path(os.environ["FAKE_STATE"])
tool, args = Path(sys.argv[0]).name, sys.argv[1:]
with open(state / "calls.log", "a") as log:
    log.write(" ".join([tool, *args]) + "\n")
option = lambda name: args[args.index(name) + 1]

def gh():
    if args[:2] == ["run", "list"]:
        runs = json.loads((state / "runs.json").read_text())
        print(json.dumps(runs if option("--commit") == (state / "sha").read_text() else []))
    elif args[:2] == ["run", "download"]:
        target = Path(option("--dir"))
        target.mkdir(parents=True)
        shutil.copy(state / "built.apk", target / "app-release-unsigned.apk")
    elif args[:2] == ["attestation", "verify"]:
        if "--help" in args:
            print((state / "verify-help").read_text())
            return 0
        record = json.loads((state / "record.json").read_text())
        same_apk = hashlib.sha256(Path(args[2]).read_bytes()).hexdigest() == record["sha256"]
        same_source = all(option(flag) == value for flag, value in record["flags"].items())
        return 0 if same_apk and same_source and "--deny-self-hosted-runners" in args else 1
    elif args[:2] == ["release", "list"]:
        print((state / "release-count").read_text())
    elif args[:2] == ["release", "view"]:
        if not (state / "draft").exists():
            return 1
        print("true")
    elif args[:2] == ["release", "create"]:
        if (state / "killed-while-publishing").exists():
            os.kill(os.getppid(), signal.SIGTERM)
            return 1
        (state / "public").mkdir()
        for asset in args[3:5]:
            shutil.copy(asset, state / "public")
        if (state / "corrupt-upload").exists():
            (state / "public" / "portal-toolkit.apk").write_bytes(b"SOMETHING ELSE")
    return 0

def curl():
    source = state / "public" / args[-1].rsplit("/", 1)[1]
    if source.exists():
        shutil.copy(source, option("-o"))
    if "-w" in args:
        print("200" if source.exists() else "404", end="")
        return 0
    return 0 if source.exists() else 22

def apksigner():
    apk = Path(args[-1])
    content = apk.read_bytes()
    if args[0] == "sign":
        if os.environ.get("OTA_STORE_PASS") != "fake-store-password":
            return 1
        if not (state / "sign-does-nothing").exists():
            apk.write_bytes(content + b"|SIGNED:" + Path(option("--ks")).read_bytes())
        return 0
    if b"|SIGNED:" not in content:
        print("DOES NOT VERIFY", file=sys.stderr)
        return 1
    for number, digest in enumerate(content.split(b"|SIGNED:")[1].decode().split(","), 1):
        print(f"Signer #{number} certificate SHA-256 digest: {digest}")
    return 0

def aapt2():
    print((state / "badging").read_text())
    return 0

def zipalign():
    return 1 if (state / "misaligned").exists() else 0

sys.exit({"gh": gh, "curl": curl, "apksigner": apksigner, "aapt2": aapt2, "zipalign": zipalign}[tool]())
'''


class GithubBuildReleaseTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="ota-release-test-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        self.state = self.root / "state"
        self.tools = self.root / "tools"
        self.home = self.root / "home"
        self.repo = self.root / "repo"
        for directory in (self.state, self.tools, self.home, self.repo / "app"):
            directory.mkdir(parents=True)
        for name in ("gh", "curl", "apksigner", "aapt2", "zipalign"):
            self.write_program(self.tools / name, f"#!{sys.executable} -I\n{FAKE_TOOL}")

        keystore = self.home / "release.keystore"
        keystore.write_text(PINNED)
        self.keystore = keystore
        self.properties = self.home / "keystore.properties"
        self.properties.write_text(
            f"storeFile={keystore}\nstorePassword={PASSWORD}\nkeyAlias=release\nkeyPassword=fake-key-password\n"
        )
        self.environment = {
            "PATH": f"{self.tools}{os.pathsep}{os.environ['PATH']}",
            "HOME": str(self.home),
            "TMPDIR": str(self.root),
            "JAVA_HOME": str(self.root),
            "ANDROID_BUILD_TOOLS": str(self.tools),
            "PORTAL_TOOLKIT_KEYSTORE_PROPERTIES": str(self.properties),
            "FAKE_STATE": str(self.state),
            "GIT_CONFIG_NOSYSTEM": "1",
        }
        self.make_repo()
        (self.state / "sha").write_text(self.sha)
        (self.state / "verify-help").write_text("--source-digest string")
        (self.state / "badging").write_text("package: name='com.portalinstaller' versionCode='45' versionName='9.9.9'")
        (self.state / "release-count").write_text("0")
        self.set_runs()
        self.set_build(UNSIGNED)

    def write_program(self, path, text):
        path.write_text(text)
        path.chmod(0o755)

    def git(self, *arguments):
        return subprocess.run(
            ["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid", *arguments],
            cwd=self.repo, env=self.environment, check=True, capture_output=True, text=True,
        ).stdout.strip()

    def make_repo(self):
        (self.repo / "app/build.gradle.kts").write_text(
            '    minSdk = 26\n    versionCode = 45\n    versionName = "9.9.9"\n'
        )
        # Compiling here is what --github-build must never do.
        self.write_program(self.repo / "gradlew", '#!/bin/sh\necho "gradlew $*" >> "$FAKE_STATE/calls.log"\nexit 1\n')
        self.git("init", "-q")
        self.git("symbolic-ref", "HEAD", "refs/heads/main")
        self.git("add", ".")
        self.git("commit", "-qm", "chore: bump")
        self.sha = self.git("rev-parse", "HEAD")
        hosted = self.root / "hosted.git"
        self.git("init", "-q", "--bare", str(hosted))
        # Fetches from the local copy, while its push address is the one the script looks for.
        self.git("remote", "add", "fork", str(hosted))
        self.git("push", "-q", "fork", "main")
        self.git("remote", "set-url", "--push", "fork", f"https://github.com/{REPO}.git")

    def set_runs(self, **changed):
        results = {"Android checks": "success", "release build": "success", **changed.get("results", {})}
        runs = [
            {"databaseId": number, "name": name, "status": "completed" if result else "in_progress", "conclusion": result}
            for number, (name, result) in enumerate(results.items(), 100) if result is not None
        ]
        (self.state / "runs.json").write_text(json.dumps(runs))

    def set_build(self, content, **flags):
        (self.state / "built.apk").write_bytes(content)
        self.set_record(content, **flags)

    def set_record(self, content, **flags):
        expected = {**FLAGS, "--source-digest": self.sha, "--signer-digest": self.sha}
        record = {"sha256": hashlib.sha256(content).hexdigest(), "flags": {**expected, **flags}}
        (self.state / "record.json").write_text(json.dumps(record))

    def release(self, *arguments):
        return self.run_script("--github-build", *arguments)

    def run_script(self, *arguments):
        return subprocess.run(
            ["bash", str(SCRIPT), *arguments],
            cwd=self.repo, env=self.environment, capture_output=True, text=True, timeout=60,
        )

    def calls(self):
        log = self.state / "calls.log"
        return log.read_text() if log.exists() else ""

    def assert_refused(self, message, signed=False):
        result = self.release()
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn(message, result.stderr)
        self.assertNotIn("gh release create", self.calls())
        self.assertNotIn("gradlew", self.calls())
        self.assertEqual("apksigner sign" in self.calls(), signed, "signing step")

    def test_publishes_githubs_apk_signed_here_without_compiling(self):
        result = self.release()
        self.assertEqual(result.returncode, 0, result.stderr)
        published = (self.state / "public/portal-toolkit.apk").read_bytes()
        self.assertEqual(published, UNSIGNED + b"|SIGNED:" + PINNED.encode())
        manifest = json.loads((self.state / "public/portal-toolkit-latest.json").read_text())
        self.assertEqual(manifest["sha256"], hashlib.sha256(published).hexdigest())
        self.assertEqual((manifest["versionCode"], manifest["minSdk"]), (45, 26))
        self.assertIn(f"--target {self.sha}", self.calls())
        self.assertIn("gh run download 101 ", self.calls())
        self.assertNotIn("gradlew", self.calls())

    def test_passwords_are_never_printed_or_passed_as_arguments(self):
        result = self.release()
        self.assertEqual(result.returncode, 0, result.stderr)
        for secret in (PASSWORD, "fake-key-password"):
            self.assertNotIn(secret, result.stdout + result.stderr + self.calls())

    def test_dry_run_signs_and_checks_but_does_not_publish(self):
        result = self.release("--dry-run")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Dry run OK", result.stdout)
        self.assertIn("(pinned)", result.stdout)
        self.assertNotIn("gh release create", self.calls())

    def test_refuses_checks_that_failed_run_or_are_missing(self):
        for name in ("Android checks", "release build"):
            for conclusion in ("failure", "cancelled", "", None):
                with self.subTest(name=name, conclusion=conclusion):
                    self.set_runs(results={name: conclusion})
                    self.assert_refused("Not every check of")

    def test_refuses_when_another_check_of_the_commit_failed(self):
        self.set_runs(results={"extra check": "failure"})
        self.assert_refused("Not every check of")

    def test_refuses_checks_of_another_commit(self):
        (self.state / "sha").write_text("0" * 40)
        self.assert_refused("Not every check of")

    def test_refuses_an_apk_the_record_does_not_name(self):
        self.set_record(b"ANOTHER APK")
        self.assert_refused("build record doesn't match")

    def test_refuses_a_record_from_elsewhere(self):
        for flag, value in {
            "--repo": "someone/else",
            "--signer-workflow": f"{REPO}/.github/workflows/tests.yml",
            "--source-ref": "refs/heads/feature",
            "--source-digest": "0" * 40,
            "--signer-digest": "0" * 40,
        }.items():
            with self.subTest(flag=flag):
                self.set_record(UNSIGNED, **{flag: value})
                self.assert_refused("build record doesn't match")

    def test_refuses_an_apk_that_github_already_signed(self):
        self.set_build(UNSIGNED + b"|SIGNED:" + PINNED.encode())
        self.assert_refused("already signed")

    def test_refuses_an_apk_that_stayed_unsigned(self):
        (self.state / "sign-does-nothing").touch()
        self.assert_refused("DOES NOT VERIFY", signed=True)

    def test_refuses_another_key(self):
        self.keystore.write_text("ab" * 32)
        self.assert_refused("not the pinned key", signed=True)

    def test_refuses_a_second_signer(self):
        self.keystore.write_text(f"{PINNED},{'ab' * 32}")
        self.assert_refused("more than one signer", signed=True)

    def test_refuses_a_misaligned_apk(self):
        (self.state / "misaligned").touch()
        self.assert_refused("isn't aligned", signed=True)

    def test_refuses_another_version_than_the_commit(self):
        (self.state / "badging").write_text("package: name='com.portalinstaller' versionCode='44' versionName='9.9.8'")
        self.assert_refused("versionCode is not 45", signed=True)

    def test_refuses_signing_properties_it_could_misread(self):
        for text in ("storeFile=/x\n", f"storeFile={self.keystore}\nkeyAlias=a\\u0062\n"):
            with self.subTest(text=text):
                self.properties.write_text(text)
                self.assert_refused("signing properties")

    def test_refuses_a_gh_that_cannot_check_the_commit(self):
        (self.state / "verify-help").write_text("--repo string")
        self.assert_refused("needs a newer gh")

    def test_refuses_a_commit_that_is_not_on_github(self):
        self.git("commit", "-q", "--allow-empty", "-m", "local only")
        self.assert_refused("Push main to fork first")

    def test_refuses_a_tag_left_without_a_release(self):
        self.git("push", "-q", str(self.root / "hosted.git"), "HEAD:refs/tags/toolkit-v9.9.9")
        self.assert_refused("already exists without a release")

    def test_reports_a_download_that_differs_from_what_was_published(self):
        (self.state / "corrupt-upload").touch()
        result = self.release()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("SHA-256 differs from the manifest", result.stderr)
        self.assertIn("Repeat it with --verify-only", result.stderr)

    def test_refuses_a_missing_manifest_when_there_are_releases(self):
        (self.state / "release-count").write_text("1")
        self.assert_refused("GitHub has releases, but the latest one serves no")

    def test_names_the_draft_an_earlier_run_left(self):
        (self.state / "draft").touch()
        (self.state / "release-count").write_text("1")
        self.assert_refused("left the draft toolkit-v9.9.9")

    def test_says_what_may_be_left_when_killed_while_publishing(self):
        (self.state / "killed-while-publishing").touch()
        result = self.release()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("may hold a draft of toolkit-v9.9.9", result.stderr)
        self.assertEqual(list(self.root.glob("ota-release.*")), [])

    def test_verify_only_repeats_the_download_check_and_changes_nothing(self):
        self.assertEqual(self.release().returncode, 0)
        (self.state / "calls.log").unlink()
        (self.repo / "unfinished-work").touch()  # it only reads, so an unclean tree is fine
        result = self.run_script("--verify-only")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Verified Portal Toolkit 9.9.9", result.stdout)
        for change in ("gh release create", "apksigner sign", "gradlew", "gh run download"):
            self.assertNotIn(change, self.calls())

    def test_verify_only_refuses_wrong_public_files(self):
        self.assertEqual(self.release().returncode, 0)
        apk = self.state / "public/portal-toolkit.apk"
        manifest = self.state / "public/portal-toolkit-latest.json"
        good_apk, good_manifest = apk.read_bytes(), json.loads(manifest.read_text())

        def publish(content, **changed):
            apk.write_bytes(content)
            facts = {"sha256": hashlib.sha256(content).hexdigest(), "size": len(content)}
            manifest.write_text(json.dumps({**good_manifest, **facts, **changed}))

        foreign = UNSIGNED + b"|SIGNED:" + b"ab" * 32
        for message, content, changed in (
            ("SHA-256 differs", good_apk, {"sha256": "0" * 64}),
            ("size differs", good_apk, {"size": 1}),
            ("apkUrl is wrong", good_apk, {"apkUrl": "https://example.invalid/x.apk"}),
            ("not the pinned key", foreign, {}),
        ):
            with self.subTest(message=message):
                publish(content, **changed)
                result = self.run_script("--verify-only")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(message, result.stderr)

    def test_verify_only_names_a_draft_instead_of_waiting(self):
        (self.state / "draft").touch()
        result = self.run_script("--verify-only")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("left the draft toolkit-v9.9.9", result.stderr)

    def test_without_the_option_the_gate_still_runs_here(self):
        result = self.run_script("--dry-run")
        self.assertNotEqual(result.returncode, 0)  # the fake gradlew fails, and that stops the release
        self.assertIn("gradlew :app:testDebugUnitTest", self.calls())
        self.assertNotIn("apksigner sign", self.calls())


class ReleaseWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.workflow = (ROOT / ".github/workflows/release-build.yml").read_text()

    def test_has_no_secret_and_runs_only_from_main(self):
        self.assertNotIn("secrets.", self.workflow)
        self.assertNotIn("KEYSTORE", self.workflow.upper())
        self.assertIn("branches: [ main ]", self.workflow)
        for trigger in ("pull_request", "workflow_dispatch", "workflow_call"):
            self.assertNotIn(trigger, self.workflow)

    def test_only_the_pair_test_builds_a_release_for_emulators(self):
        switch = "toolkitEmulatorRelease"
        self.assertIn(f'gradleProperty("{switch}")', (ROOT / "app/build.gradle.kts").read_text())
        self.assertIn(f":app:packageRelease --no-daemon -P{switch}=true", (ROOT / ".github/workflows/pair-test.yml").read_text())
        for text in (self.workflow, SCRIPT.read_text(), (ROOT / "gradle.properties").read_text()):
            self.assertNotIn(switch, text)  # what phones download has no emulator libraries

    def test_every_action_is_pinned_to_a_commit(self):
        for name in ("tests.yml", "release-build.yml"):
            text = (ROOT / ".github/workflows" / name).read_text()
            for action in re.findall(r"uses: (\S+)", text):
                self.assertRegex(action, r"@[0-9a-f]{40}$", name)

    def test_names_match_what_the_script_looks_for(self):
        script = SCRIPT.read_text()
        self.assertIn('REQUIRED_CHECKS="Android checks|release build"', script)
        self.assertTrue(self.workflow.startswith("name: release build\n"))
        self.assertTrue((ROOT / ".github/workflows/tests.yml").read_text().startswith("name: Android checks\n"))
        artifact = re.search(r'BUILD_ARTIFACT="([^"]+)"', script).group(1)
        apk = re.search(r'UNSIGNED_APK="([^"]+)"', script).group(1)
        self.assertEqual(self.workflow.count(f"name: {artifact}\n"), 2)
        self.assertIn(f"release/{apk}\n", self.workflow)
        self.assertIn(f"subject-path: {apk}\n", self.workflow)


if __name__ == "__main__":
    unittest.main()
