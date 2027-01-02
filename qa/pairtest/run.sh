#!/bin/bash
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

# Android emulators without a window, sound or camera, for GitHub's Linux runners (.github/workflows/pair-test.yml).
#   run.sh pair PART LAUNCHER APKS OUT   the phone app and the Portal launcher, each on one: PART is pair, update-1.8.16, update-1.8.21, ring, ring-closed, connect, nearby, whereis, address, address-old, address-key, address-gap, address-token, gate, gate-photo, gate-old, gate-seen or duo-...
#   run.sh one API OUT COMMAND...        one phone with this Android; runs COMMAND, ends with its result
# Needs ANDROID_HOME with emulator, platform-tools and the "default" x86_64 images, and /dev/kvm. Everything it starts ends with it.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
PATH=$ANDROID_HOME/platform-tools:$PATH
WORK=$(mktemp -d)
export ANDROID_AVD_HOME=$WORK/avd ANDROID_SDK_ROOT=$ANDROID_HOME
PIDS=()
MORE=()         # further words for the next emulator
FRONT=none      # its front camera
VOICE=          # the port at which one can speak into its microphone and hear its loudspeaker (mute.py); without one it has neither

finish() {
    local pid
    for pid in ${PIDS[@]+"${PIDS[@]}"}; do kill "$pid" 2>/dev/null || true; done
    for pid in ${PIDS[@]+"${PIDS[@]}"}; do wait "$pid" 2>/dev/null || true; done
    rm -rf "$WORK"
    # what went over the line stays on this machine
    [ -z "${OUT:-}" ] || rm -f "$OUT/line.pcap"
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
hw.audioInput=$([ -z "$VOICE" ] && echo no || echo yes)
hw.camera.back=none
hw.camera.front=$FRONT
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
    local sound=(-no-audio) kind=()
    # no loudspeaker of this machine: the emulator's own remote control, on this machine only
    [ -z "$VOICE" ] || { sound=(-allow-host-audio -grpc "$VOICE"); kind=(env QEMU_AUDIO_DRV=none); }
    ${kind[@]+"${kind[@]}"} "$ANDROID_HOME/emulator/emulator" -avd "$1" -port "$3" -no-window "${sound[@]}" -no-boot-anim -no-snapshot -no-metrics -accel on \
        -gpu swiftshader_indirect -cores "$8" -memory "$7" -camera-back none -camera-front "$FRONT" ${MORE[@]+"${MORE[@]}"} > "$OUT/emulator-$1.log" 2>&1 < /dev/null &
    PIDS+=($!)
}

# A call's sound goes straight from the phone to the Portal, and two emulators cannot reach each other. So each gets a second card, both on
# one line of this machine (portal.py and phone.py know them by their numbers). No way leads from there to anywhere else.
wire() {
    if sudo -n ip link add kitline type bridge && sudo -n ip addr add 192.168.77.1/24 dev kitline && sudo -n ip link set kitline up &&
        for card in kit0 kit1; do
            sudo -n ip tuntap add dev "$card" mode tap user "$(id -un)" && sudo -n ip link set "$card" master kitline up || exit 5
        done; then
        # Docker's rules would drop what goes from one card to the other
        sudo -n iptables -I FORWARD -i kitline -o kitline -j ACCEPT || true
        LINE=yes
        if [ "$part" = connect ]; then
            sudo -n tcpdump -i kit0 -U -s 128 -Z "$(id -un)" -w "$OUT/line.pcap" udp and not port 5353 > "$OUT/line.txt" 2>&1 < /dev/null &
            FRONT_OF_PHONE=emulated
        elif [[ $part == duo* ]]; then
            sudo -n tcpdump -i kit0 -U -s 128 -Z "$(id -un)" -w "$OUT/line.pcap" udp and not port 5353 > "$OUT/line.txt" 2>&1 < /dev/null &
        elif [[ $part == address* || $part == gate* ]]; then
            # the phone's own end, with the heads of its requests; the kit deletes this file, for it has the run's keys in it
            sudo -n tcpdump --immediate-mode -i kit1 -U -s 2000 -Z "$(id -un)" -w "$OUT/line.pcap" tcp port 8723 or udp port 5353 > "$OUT/line.txt" 2>&1 < /dev/null &
        elif [ "$part" = nearby ]; then
            sudo -n tcpdump -i kit0 -U -s 600 -Z "$(id -un)" -w "$OUT/line.pcap" udp port 5353 > "$OUT/line.txt" 2>&1 < /dev/null &
        fi
    else
        echo "no line for a call's sound: answered calls end after 15 s"
    fi
}

# The words of the emulator's remote control, for mute.py, from the emulator's own description of it.
voices() {
    python3 -m venv "$WORK/python"
    "$WORK/python/bin/pip" install -q --disable-pip-version-check --only-binary :all: grpcio-tools==1.76.0
    mkdir -p "$WORK/words"
    "$WORK/python/bin/python" -m grpc_tools.protoc -I "$ANDROID_HOME/emulator/lib" --python_out="$WORK/words" --grpc_python_out="$WORK/words" emulator_controller.proto
    PYTHON=$WORK/python/bin/python
    export KIT_WORDS=$WORK/words
}

card() { # NUMBER: the next emulator's second card
    MORE=()
    [ -z "${LINE:-}" ] || MORE=(-qemu -netdev "tap,id=kit,ifname=kit$1,script=no,downscript=no" -device "virtio-net-pci,netdev=kit,mac=02:15:b2:77:00:0$(($1 + 2))")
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
        case $part in ring* | connect | nearby | whereis | address* | gate* | duo*) wire ;; esac
        PYTHON=python3
        [ "$part" != duo-mute ] || { voices; VOICE=8554 FRONT=emulated; }
        card 0
        start portal 29 5554 2160 1440 160 4096 2
        card 1
        [ "$part" != duo-mute ] || VOICE=8556
        FRONT=${FRONT_OF_PHONE:-none}
        if [[ $part == duo* ]]; then start second 29 5556 2160 1440 160 4096 2; [ "$part" != duo-phone ] || { MORE=(); start phone 34 5558 1080 2400 420 3072 2; }; else start phone 34 5556 1080 2400 420 3072 3; fi
        up 5554 5556 $([ "$part" != duo-phone ] || echo 5558)
        PAIRTEST_SLOW=${PAIRTEST_SLOW:-2} "$PYTHON" -I "$HERE/check.py" --part "$part" --portal emulator-5554 --phone emulator-5556 \
            --launcher "$launcher" --second "${SECOND_LAUNCHER:-$launcher}" --apks "$apks" --out "$OUT"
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
