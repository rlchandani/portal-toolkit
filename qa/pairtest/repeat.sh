#!/bin/bash
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

# One on-device test class many times on the emulator that runs, to count how often it fails.
#   repeat.sh CLASS TIMES OUT
# Both apps are installed already. Each time is a new process. Ends with 1 when any time failed, or ran no test at all.
set -euo pipefail
export LC_ALL=C
only=$1 times=$2 OUT=$3
class='^com\.portalinstaller(\.[A-Za-z][A-Za-z0-9_]*)+$'
number='^([1-9]|[1-4][0-9]|50)$'
[[ $only =~ $class ]] || { echo "only: a full class name of this app" >&2; exit 2; }
[[ $times =~ $number ]] || { echo "times: 1 to 50" >&2; exit 2; }
mkdir -p "$OUT"

failed=0
for ((n = 1; n <= times; n++)); do
    log=$OUT/time-$n.txt
    adb -s emulator-5554 logcat -c < /dev/null || true
    timeout 600 adb -s emulator-5554 shell am instrument -w -r -e class "$only" \
        com.portalinstaller.test/com.portalinstaller.AwakeTestRunner < /dev/null 2>&1 | tr -d '\r' > "$log" || true
    if grep -qE '^OK \([1-9][0-9]* tests?\)$' "$log"; then
        echo "$n: passed"
    else
        failed=$((failed + 1))
        echo "$n: FAILED"
        grep -E '^INSTRUMENTATION_STATUS: (stack|test)=' "$log" | grep -B 1 'stack=' | cut -c 1-600 || tail -n 5 "$log"
        adb -s emulator-5554 logcat -d < /dev/null > "$OUT/time-$n-logcat.txt" || true
    fi
done
echo "==== $only: $times times, $failed failed"
[ "$failed" = 0 ]
