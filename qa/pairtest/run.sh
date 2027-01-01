#!/bin/bash
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

# Android emulators without a window, sound or camera, for GitHub's Linux runners (.github/workflows/pair-test.yml).
#   run.sh pair PART LAUNCHER APKS OUT   the phone app and the Portal launcher, each on one: PART is pair, update-1.8.16, update-1.8.21, ring, ring-closed, connect, nearby, whereis, address, address-old, address-key, address-gap, address-token or duo-...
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
SOUND=()        # how it hears and speaks; without words: not at all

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
hw.audioInput=$([ -z "${SOUND[*]-}" ] && echo no || echo yes)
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
    local quiet=-no-audio
    [ -z "${SOUND[*]-}" ] || quiet=-allow-host-audio
    env ${SOUND[@]+"${SOUND[@]}"} "$ANDROID_HOME/emulator/emulator" -avd "$1" -port "$3" -no-window "$quiet" -no-boot-anim -no-snapshot -no-metrics -accel on \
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
        elif [[ $part == address* ]]; then
            # the phone's own end, with the heads of its requests; the kit deletes this file, for it has the run's keys in it
            sudo -n tcpdump --immediate-mode -i kit1 -U -s 2000 -Z "$(id -un)" -w "$OUT/line.pcap" tcp port 8723 or udp port 5353 > "$OUT/line.txt" 2>&1 < /dev/null &
        elif [ "$part" = nearby ]; then
            sudo -n tcpdump -i kit0 -U -s 600 -Z "$(id -un)" -w "$OUT/line.pcap" udp port 5353 > "$OUT/line.txt" 2>&1 < /dev/null &
        fi
    else
        echo "no line for a call's sound: answered calls end after 15 s"
    fi
}

# A sound server of its own, with a mouth and an ear for each emulator; nothing is played aloud and nothing is kept (mute.py).
sound() {
    command -v pulseaudio pacat > /dev/null || sudo -n apt-get install -y -q pulseaudio pulseaudio-utils > "$OUT/sound.txt" 2>&1
    # The emulator looks for the server only where a user's own one would be, and for its number beside it.
    local place=$WORK/run/pulse
    mkdir -p "$place"
    chmod 700 "$WORK/run" "$place"
    export KIT_SOUND=unix:$place/native PULSE_RUNTIME_PATH=$place PULSE_COOKIE=$place/cookie
    head -c 256 /dev/zero > "$place/cookie"
    pulseaudio -n --daemonize=no --exit-idle-time=-1 --use-pid-file=no --log-level=info -L "module-native-protocol-unix auth-anonymous=1 socket=$place/native" \
        -L "module-null-sink sink_name=talk_a" -L "module-null-sink sink_name=ear_a" \
        -L "module-null-sink sink_name=talk_b" -L "module-null-sink sink_name=ear_b" >> "$OUT/sound.txt" 2>&1 < /dev/null &
    PIDS+=($!)
    echo "$!" > "$place/pid"
    for _ in $(seq 20); do [ ! -S "$place/native" ] || break; sleep 0.5; done
    pactl --server="$KIT_SOUND" list short sinks
}

hears() { # a or b: the next emulator
    SOUND=(XDG_RUNTIME_DIR="$WORK/run" PULSE_SERVER="$KIT_SOUND" PULSE_SINK="ear_$1" PULSE_SOURCE="talk_$1.monitor"
        QEMU_AUDIO_DRV=pa QEMU_PA_SERVER="$KIT_SOUND" QEMU_PA_SINK="ear_$1" QEMU_PA_SOURCE="talk_$1.monitor")
}

# For now: which way of speaking to the sound server the emulator takes. Each way some seconds only.
ways() {
    local bin n=0 log way
    bin=$(ls "$ANDROID_HOME"/emulator/qemu/linux-x86_64/qemu-system-x86_64-headless)
    sudo -n apt-get install -y -q strace libasound2-plugins > /dev/null 2>&1 || true
    echo "--- what the emulator says about sound"
    "$ANDROID_HOME/emulator/emulator" -help-audio 2>&1 | head -20 || true
    "$ANDROID_HOME/emulator/emulator" -help-allow-host-audio 2>&1 | head -8 || true
    strings -n 4 "$bin" | grep -E "QEMU_(AUDIO|PA|ALSA)|^(pa|alsa|oss|sdl|wav|none|spice)$|PA context|pa_context|PA_(SERVER|SOURCE|SINK)|XDG_RUNTIME" | sort -u | head -40 || true
    printf 'pcm.!default { type pulse server "%s" sink "ear_a" source "talk_a.monitor" }\nctl.!default { type pulse server "%s" }\n' "$KIT_SOUND" "$KIT_SOUND" > "$WORK/asoundrc"
    mkdir -p "$ANDROID_AVD_HOME"
    for way in "QEMU_AUDIO_DRV=pa" "QEMU_AUDIO_DRV=pa QEMU_PA_SERVER=$KIT_SOUND" "A=-audio_pa" "QEMU_AUDIO_DRV=alsa ALSA_CONFIG_PATH=/usr/share/alsa/alsa.conf:$WORK/asoundrc" "A=nothing"; do
        n=$((n + 1)) log=$OUT/way-$n.txt
        echo "--- way $n: $way"
        ( SOUND=(XDG_RUNTIME_DIR="$WORK/run" PULSE_SERVER="$KIT_SOUND" PULSE_LOG=4 PULSE_SINK=ear_a PULSE_SOURCE=talk_a.monitor $way)
          MORE=(); [[ $way != *-audio_pa ]] || MORE=(-audio pa)
          start "way$n" 29 5554 1280 800 160 2048 2 ) &
        sleep 12
        pactl --server="$KIT_SOUND" list short clients || true
        pactl --server="$KIT_SOUND" list short source-outputs || true
        if [ "$n" = 1 ]; then
            sudo -n timeout 3 strace -f -e trace=connect -p "$(pgrep -n -f "avd way$n")" 2>&1 | grep -v ENOENT | head -5 || true
        fi
        pgrep -f "avd way$n" | while read -r pid; do kill "$pid" 2>/dev/null || true; done
        sleep 4
        grep -iE "pulse|audio|alsa|\[qemu|memfd|shm|cookie|context" "$OUT/emulator-way$n.log" | head -25 | cut -c1-220 || true
    done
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
        case $part in ring* | connect | nearby | whereis | address* | duo*) wire ;; esac
        [ "$part" != duo-mute ] || { sound; ways; exit 3; }
        [ "$part" != duo-mute ] || { sound; hears a; FRONT=emulated; }
        card 0
        start portal 29 5554 2160 1440 160 4096 2
        card 1
        [ "$part" != duo-mute ] || hears b
        FRONT=${FRONT_OF_PHONE:-none}
        if [[ $part == duo* ]]; then start second 29 5556 2160 1440 160 4096 2; [ "$part" != duo-phone ] || { MORE=(); start phone 34 5558 1080 2400 420 3072 2; }; else start phone 34 5556 1080 2400 420 3072 3; fi
        up 5554 5556 $([ "$part" != duo-phone ] || echo 5558)
        if [ "$part" = duo-mute ]; then
            echo "who is connected to the sound server:"
            pactl --server="$KIT_SOUND" list short clients
            ldd "$ANDROID_HOME"/emulator/qemu/linux-x86_64/qemu-system-x86_64* | grep -i pulse || echo "the emulator loads its sound library by itself"
        fi
        PAIRTEST_SLOW=${PAIRTEST_SLOW:-2} python3 -I "$HERE/check.py" --part "$part" --portal emulator-5554 --phone emulator-5556 \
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
