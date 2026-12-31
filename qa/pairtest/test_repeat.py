# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.
"""repeat.sh with an adb that only writes down what it was asked, and the same two patterns in the workflow."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
WORKFLOW = HERE.parents[1] / ".github/workflows/pair-test.yml"
CLASS = "com.portalinstaller.ui.controlcenter.PhotoPreviewUiTest"
ADB = """#!/bin/bash
echo "$*" >> "$ASKED"
case "$*" in *instrument*)
    n=$(grep -c instrument "$ASKED")
    if [ "$n" = "$BAD" ]; then printf 'INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: loads: 3\\r\\nFAILURES!!!\\r\\n'
    else printf '\\r\\n%s\\r\\n' "$ANSWER"; fi ;;
esac
"""


class Repeat(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.at = Path(folder.name)
        adb = self.at / "adb"
        adb.write_text(ADB)
        adb.chmod(0o755)
        # macOS has no timeout
        timeout = self.at / "timeout"
        timeout.write_text('#!/bin/bash\nshift\nexec "$@"\n')
        timeout.chmod(0o755)

    def run_it(self, only=CLASS, times="3", bad="0", answer="OK (8 tests)"):
        self.asked = self.at / "asked"
        self.asked.write_text("")
        env = {"PATH": f"{self.at}:{os.environ['PATH']}", "ASKED": str(self.asked), "BAD": bad, "ANSWER": answer}
        return subprocess.run(["bash", str(HERE / "repeat.sh"), only, times, str(self.at / "out")], env=env, capture_output=True, text=True)

    def starts(self):
        return [line for line in self.asked.read_text().splitlines() if "instrument" in line]

    def test_every_time_is_one_start(self):
        done = self.run_it()
        self.assertEqual((done.returncode, len(self.starts())), (0, 3), done)
        self.assertIn("3 times, 0 failed", done.stdout)

    def test_one_failure_is_counted_shown_and_does_not_stop_the_rest(self):
        done = self.run_it(bad="2")
        self.assertEqual((done.returncode, len(self.starts())), (1, 3), done)
        self.assertIn("2: FAILED", done.stdout)
        self.assertIn("AssertionError: loads: 3", done.stdout)
        self.assertIn("3 times, 1 failed", done.stdout)

    def test_no_test_at_all_is_not_a_pass(self):
        for answer in ("OK (0 tests)", "INSTRUMENTATION_FAILED: com.portalinstaller.test", ""):
            self.assertEqual(self.run_it(answer=answer).returncode, 1, answer)

    BAD_NAMES = ("", "PhotoPreviewUiTest", "com.other.Test", CLASS + ";id", CLASS + " -e x y", CLASS + "\nid", "$(id)", CLASS + "$(id)",
                 CLASS + "`id`", CLASS + "'", CLASS + "&id", CLASS + "#one", CLASS + ".", "com.portalinstaller", "-" + CLASS)
    BAD_NUMBERS = ("", "0", "51", "100", "05", "-1", "1;id", "1 2", "1\n2", "a", "$(id)", "a[$(id)]", "1.0")

    def test_nothing_else_gets_through(self):
        for name in self.BAD_NAMES:
            self.assertEqual((self.run_it(only=name).returncode, self.asked.read_text()), (2, ""), repr(name))
        for number in self.BAD_NUMBERS:
            self.assertEqual((self.run_it(times=number).returncode, self.asked.read_text()), (2, ""), repr(number))
        self.assertEqual(self.run_it(times="50").returncode, 0)

    def test_the_workflow_checks_the_same_and_puts_no_input_into_a_command(self):
        lines = WORKFLOW.read_text().splitlines()
        script = (HERE / "repeat.sh").read_text().splitlines()
        for wanted in ("class=", "number="):
            pattern = next(line for line in script if line.startswith(wanted))
            self.assertIn(pattern, [line.strip() for line in lines])
        for line in lines:
            if "inputs.only" in line or "inputs.times" in line or "outputs.only" in line or "outputs.times" in line:
                self.assertRegex(line.strip(), r"^(ONLY|TIMES|only|times|if): [^;`$]*(\$\{\{ [a-z.]+ \}\})?$")


if __name__ == "__main__":
    unittest.main()
