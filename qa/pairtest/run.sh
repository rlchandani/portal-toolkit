#!/bin/bash
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

# Android emulators without a window, sound or camera, for GitHub's Linux runners (.github/workflows/pair-test.yml).
#   run.sh pair PART LAUNCHER APKS OUT   the phone app and the Portal launcher, each on one: PART is pair, update-1.8.16, update-1.8.21, ring or ring-closed
#   run.sh one API OUT COMMAND...        one phone with this Android; runs COMMAND, ends with its result
# Needs ANDROID_HOME with emulator, platform-tools and the "default" x86_64 images, and /dev/kvm. Everything it starts ends with it.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
PATH=$ANDROID_HOME/platform-tools:$PATH
WORK=$(mktemp -d)
export ANDROID_AVD_HOME=$WORK/avd ANDROID_SDK_ROOT=$ANDROID_HOME
PIDS=()
MORE=()         # further words for the next emulator

finish() {
    local pid
    for pid in ${PIDS[@]+"${PIDS[@]}"}; do kill "$pid" 2>/dev/null || true; done
    for pid in ${PIDS[@]+"${PIDS[@]}"}; do wait "$pid" 2>/dev/null || true; done
    rm -rf "$WORK"
}
trap finish EXIT

start() { # NAME API PORT WIDTH HEIGHT DENSITY MEMORY CORES
    local folder=$ANDROID_AVD_HOME/$1.avd
    mkdir -p "$folder"
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-%s\n' "$folder" "$2" > "$ANDROID_AVD_HOME/$1.ini"
    # hw.keyboard: the phone needs no keyboard on its screen, words are set directly
    cat > "$folder/config.ini" <<INI
AvdId=$1
PlayStore.enabled=false
abi.type=x86_64
disk.dataPartition.size=3G
hw.audioInput=no
hw.camera.back=none
hw.camera.front=none
hw.cpu.arch=x86_64
hw.cpu.ncore=$8
hw.gps=no
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader_indirect
hw.keyboard=yes
hw.lcd.density=$6
hw.lcd.height=$5
hw.lcd.width=$4
hw.mainKeys=yes
hw.ramSize=$7
hw.sdCard=no
image.sysdir.1=system-images/android-$2/default/x86_64/
showDeviceFrame=no
tag.id=default
vm.heapSize=384
INI
    "$ANDROID_HOME/emulator/emulator" -avd "$1" -port "$3" -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -accel on \
        -gpu swiftshader_indirect -cores "$8" -memory "$7" -camera-back none -camera-front none ${MORE[@]+"${MORE[@]}"} > "$OUT/emulator-$1.log" 2>&1 < /dev/null &
    PIDS+=($!)
}

# A call's sound goes straight from the phone to the Portal, and two emulators cannot reach each other. So the Portal gets a second card, on
# a line of its own to this machine (portal.py knows it by its number); the phone reaches it through its emulator's own way out.
wire() {
    if sudo -n ip tuntap add dev kit0 mode tap user "$(id -un)" && sudo -n ip addr add 192.168.77.1/24 dev kit0 && sudo -n ip link set kit0 up; then
        # only the emulators' own made-up addresses: did the sound go both ways?
        sudo -n timeout 3000 tcpdump -lni kit0 -c 400 udp and not port 5353 > "$OUT/line-for-sound.txt" 2>&1 &
        MORE=(-qemu -netdev "tap,id=kit,ifname=kit0,script=no,downscript=no" -device "virtio-net-pci,netdev=kit,mac=02:15:b2:77:00:02")
    else
        echo "no line for a call's sound: answered calls end after 15 s"
    fi
}

up() { # PORT...
    local port until=$((SECONDS + 600))
    for port in "$@"; do
        until [ "$(timeout 10 adb -s "emulator-$port" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
            [ "$SECONDS" -lt "$until" ] || { echo "emulator-$port did not start in 10 minutes"; adb devices; tail -n 20 "$OUT"/emulator-*.log; exit 4; }
            sleep 3
        done
        echo "emulator-$port is up after $SECONDS s, Android $(adb -s "emulator-$port" shell getprop ro.build.version.release | tr -d '\r')"
    done
}

what=$1
shift
case $what in
    pair)
        part=$1 launcher=$2 apks=$3 OUT=$4
        mkdir -p "$OUT"
        adb start-server
        case $part in ring*) wire ;; esac
        start portal 29 5554 2160 1440 160 4096 2
        MORE=()
        start phone 34 5556 1080 2400 420 3072 3
        up 5554 5556
        PAIRTEST_SLOW=${PAIRTEST_SLOW:-2} python3 -I "$HERE/check.py" --part "$part" --portal emulator-5554 --phone emulator-5556 \
            --launcher "$launcher" --apks "$apks" --out "$OUT"
        ;;
    one)
        api=$1 OUT=$2
        shift 2
        mkdir -p "$OUT"
        adb start-server
        start phone "$api" 5554 1080 2400 420 4096 4
        up 5554
        for name in window_animation_scale transition_animation_scale animator_duration_scale; do
            adb -s emulator-5554 shell settings put global "$name" 0
        done
        adb -s emulator-5554 shell input keyevent KEYCODE_WAKEUP
        adb -s emulator-5554 shell wm dismiss-keyguard
        "$@"
        ;;
    *) echo "pair or one, not $what" >&2; exit 2 ;;
esac
