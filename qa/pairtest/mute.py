# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Whether a call is heard, and muted, in the other room. Packets do not tell: they go on while a call is muted. So speech-like tones are
played into A's microphone, and what comes out of B's loudspeaker is measured, both with the emulator's own remote control (run.sh).
The camera is the emulator's own and really opens. No sound is kept."""
import array
import math
import os
import random
import re
import statistics
import sys
import threading
import time
from contextlib import contextmanager, nullcontext

from longer import LongerTest
from results import Fault, Unproven

NAMES = {"duo-mute": ("duo-mute/is-heard", "duo-mute/mute-and-back", "duo-mute/again-after-hanging-up", "duo-mute/again-after-hanging-up-muted",
                      "duo-mute/muted-while-it-rings", "duo-mute/mute-while-the-camera-opens", "duo-mute/mute-and-back-while-the-camera-opens",
                      "duo-mute/camera-on-off-mute", "duo-mute/camera-off-mute", "duo-mute/hang-up-with-the-camera-on", "duo-mute/mute-while-the-camera-stands-still", "duo-mute/hang-up-while-the-camera-stands-still")}
RATE, STEP = 16000, 0.02    # samples a second; s of sound at a time
LOUD = 200                  # of 32767: what counts as heard
LIMIT = 1.0                 # s after hanging up: from then on nothing of the room may go out
MUTED = 1.0                 # s after an ordinary Mute, at the line where A sends; on an emulator it is 0.2 to 0.6 s
TIMES = 5                   # so often each way to mute is tried in one run
SAME, ONCE = 0.3, 0.6       # s: so much later than an ordinary Mute of this run the middle one may be, and the latest one
STILL = 4.0                 # s: so long nothing may be heard
PORTS = (8554, 8556)        # of A's and B's remote control, as in run.sh
TRIES = 12
OPUS = 111                  # the number of sound in a call's packets
SLOW = 1.5                  # s: so long the camera service waits in every second try, like a camera that closes slowly
SLOWLY = 1.0                # s: a camera that closed sooner says nothing about whether Mute waits for it
STUCK = 6.0                 # s: so long the camera service stands still


def speech(seconds: float = 3.0) -> list:
    """Syllables of changing pitch with short gaps; an even tone would be taken for noise and removed. In steps of 16-bit samples."""
    rnd, out, size = random.Random(7), array.array("h"), int(RATE * STEP)
    while len(out) < RATE * seconds:
        pitch, length = rnd.uniform(140, 260), int(RATE * rnd.uniform(0.10, 0.18))
        out.extend(int(9000 * math.sin(math.pi * i / length) * sum(math.sin(2 * math.pi * pitch * k * i / RATE) / k for k in (1, 2, 3, 5, 8)) / 2)
                   for i in range(length))
        out.extend([0] * int(RATE * rnd.uniform(0.03, 0.08)))
    return [out[i:i + size].tobytes() for i in range(0, len(out) - size, size)]


def loudness(sound: bytes) -> float:
    samples = array.array("h", sound[:len(sound) // 2 * 2])
    return math.sqrt(sum(s * s for s in samples) / max(1, len(samples)))


class Sound:
    """Speaks into one emulator, and hears the other one."""
    clock = staticmethod(time.monotonic)

    def __init__(self, into: int, out_of: int):
        import grpc                                     # only run.sh's own Python has it
        sys.path.insert(0, os.environ["KIT_WORDS"])
        import emulator_controller_pb2 as words
        import emulator_controller_pb2_grpc as calls
        self.words, self.speaks, self.ends = words, False, False
        self.heard, self.troubles = [], []              # heard: (moment, loudness)
        self.lines = [grpc.insecure_channel(f"127.0.0.1:{port}") for port in (into, out_of)]
        self.mouth, self.ear = (calls.EmulatorControllerStub(line) for line in self.lines)
        for work in (self.speak, self.listen):
            threading.Thread(target=self.kept_up, args=(work,), daemon=True).start()

    def kept_up(self, work) -> None:
        while not self.ends:
            try:
                work()
            except Exception as error:                  # noqa: BLE001 - told when nothing is heard
                self.troubles.append(f"{work.__name__}: {str(getattr(error, 'details', lambda: error)())[:120]}")
            time.sleep(0.5)

    def shape(self):
        return self.words.AudioFormat(samplingRate=RATE, channels=self.words.AudioFormat.Mono, format=self.words.AudioFormat.AUD_FMT_S16)

    def steps(self):
        """One step after the other, as fast as time goes by. What is not fetched in time is left out, not said later."""
        words, quiet, number, due = speech(), bytes(int(RATE * STEP) * 2), 0, self.clock()
        while not self.ends:
            yield self.words.AudioPacket(format=self.shape(), audio=words[number % len(words)] if self.speaks else quiet)
            number, due = number + 1, max(due + STEP, self.clock() - STEP)
            time.sleep(max(0.0, due - self.clock()))

    def speak(self) -> None:
        self.call = self.mouth.injectAudio.future(self.steps())
        self.call.result()

    call = None

    def anew(self, real: bool) -> None:
        """Takes hold of the microphone once more. `real`: whether the emulator also asks for one of this machine, which has none."""
        self.mouth.setMicrophoneState(self.words.MicrophoneState(realAudioEnabled=real))
        if self.call:
            self.call.cancel()

    def listen(self) -> None:
        size = int(RATE * STEP) * 2
        for packet in self.ear.streamAudio(self.shape()):
            at = self.clock()
            self.heard += [(at, loudness(packet.audio[i:i + size])) for i in range(0, len(packet.audio), size)]

    def since(self, moment: float) -> list:
        return [one for one in self.heard[:] if one[0] >= moment]

    def close(self) -> None:
        self.ends = True
        for line in self.lines:
            line.close()


def told(sizes: list) -> str:
    return f"{len(sizes)} packets of about {statistics.median(sizes):.0f} bytes" if sizes else "no packets"


def opening(log: str) -> list:
    """(from, until) of every time the camera opened, in "logcat -v epoch"."""
    begun = [float(at) for at in re.findall(r"(?m)^\s*(\d+\.\d+) .*HearthpaneCallMedia: camera \S+ opening", log)]
    there = [float(at) for at in re.findall(r"(?m)^\s*(\d+\.\d+) .*HearthpaneCallMedia: camera first frame", log)]
    return [(at, next((then for then in there if then > at), float("inf"))) for at in begun]


def closing(log: str) -> float:
    """Seconds from the kit's last mark until the camera was closed; -1 if it was not."""
    marks = [float(at) for at in re.findall(r"(?m)^\s*(\d+\.\d+) .*KitMute ?: closes", log)]
    done = [float(at) for at in re.findall(r"(?m)^\s*(\d+\.\d+) .*Camera2Session: Stop done", log) if marks and float(at) > marks[-1]]
    return done[0] - marks[-1] if done else -1.0


def within(log: str) -> bool:
    """Whether the time between the kit's two marks touches one in which the camera was opening."""
    marks = [float(at) for at in re.findall(r"(?m)^\s*(\d+\.\d+) .*KitMute ?: ", log)]
    return len(marks) >= 2 and any(begun <= marks[-1] and marks[-2] <= there < float("inf") for begun, there in opening(log))


class MuteTest(LongerTest):
    sound = None
    way = 0.0               # s from A's microphone to B's loudspeaker

    def run(self, part: str) -> None:
        works = (self.is_heard, self.mute_and_back, lambda: self.again(False), lambda: self.again(True), self.while_it_rings,
                 lambda: self.while_it_opens("camera on and Mute at once", False), self.back_while_it_opens,
                 lambda: self.while_it_opens("camera on, off and Mute at once", True), self.camera_off_mute, self.hang_up, self.stuck_mute, self.stuck_hang_up)
        for room in (self.a, self.b):                   # two big screens, a camera and a call are too much for one machine
            room.app.stop()
            room.app.set_size("small", 1.0)
            room.app.write_prefs("hearthpane_calling", {"quality": "save"})
            room.app.home()
            room.fleet.connect()
        self.hear()
        self.sound = self.sound or Sound(*PORTS)
        try:
            self.results.group(f"{part}/", lambda: self.each(NAMES[part], works))
        finally:
            self.sound.close()
            self.line.path.unlink(missing_ok=True)

    def each(self, names: tuple, works: tuple) -> None:
        for number, (name, work) in enumerate(zip(names, works)):       # without the first one nothing is measured
            with self.results.check(name, go_on=number > 0) as seen:
                seen.append(work())

    # ---- steps ----

    def begins(self) -> None:
        self.sound.speaks = False
        for room in (self.a, self.b):
            room.end_call()
        self.quiet()

    def mic(self, on: bool) -> float:
        """The same as the button. The moment before it."""
        at = self.clock()
        self.a.tell(f"mic&on={int(on)}")
        return at

    def loud(self, moment: float) -> list:
        return [at for at, how in self.sound.since(moment) if how >= LOUD]

    def comes(self, moment: float, seconds: float = 5.0):
        """The first sound after this moment that is followed by more."""
        found = self.until(lambda: len(self.loud(moment)) >= 10 and self.loud(moment), seconds)
        return found[0] if found else None

    def must_be_heard(self, when: str, moment: float = None, seconds: float = 5.0) -> float:
        self.sound.speaks = True
        moment = self.clock() if moment is None else moment
        first = self.comes(moment, seconds)
        if first is None:
            raise Fault(f"{when}: {self.a.name} speaks and is not heard in {self.b.name}; loudest {self.loudest(moment):.0f}; {self.states()} [{self.seen(when)}]")
        return first - moment

    def loudest(self, moment: float) -> float:
        return max((how for _, how in self.sound.since(moment)), default=-1.0)

    def states(self) -> dict:
        return {room.name: (room.phase(), room.calling().get("call", {}).get("micOn")) for room in (self.a, self.b)}

    def seen(self, name: str) -> str:
        return f"launcher/{self.a.app.photo(name)}, launcher-b/{self.b.app.photo(name)}"

    def silence(self) -> None:
        """What was said before is over in the other room too."""
        self.sound.speaks = False
        begun = self.clock()
        if not self.until(lambda: self.clock() - begun > 1 and not self.loud(self.clock() - 1), 8):
            raise Unproven(f"nobody speaks, and {self.b.name} is not silent: {self.loudest(self.clock() - 1):.0f}")

    def attached(self) -> bool:
        """The emulator's microphone has to be taken anew whenever the Portal has begun to record. Whether A is heard then."""
        self.sound.speaks = True
        for _ in range(4):
            self.sound.anew(True)
            self.a.app.pause(1.5)
            if self.comes(self.clock(), 6) is not None:
                return True
        return False

    def measure_way(self) -> None:
        """From a silence on: how long the first sound needs."""
        if not self.attached():
            raise Unproven(f"{self.a.name}'s microphone cannot be reached: {self.states()}; {told(self.sizes(1))}; {self.sound.troubles[-3:]}")
        self.silence()
        self.sound.speaks, begun = True, self.clock()
        first = self.comes(begun, 8)
        if first is None:
            raise Unproven(f"{self.a.name} was heard, and is not any more: {self.states()}")
        self.way = first - begun
        loud = self.sizes(2)
        self.silence()
        still = self.sizes(1.5)
        if min(len(loud), len(still)) < 20 or statistics.median(loud) < 1.25 * statistics.median(still):
            raise Unproven(f"the packets do not tell speech from silence: {told(loud)} while {self.a.name} speaks, {told(still)} while nobody does")
        self.bound = max((statistics.median(loud) + statistics.median(still)) / 2, sorted(still)[int(len(still) * 0.95)] + 1)
        self.sound.speaks = True
        self.a.app.pause(self.way + 1)

    bound = 0.0             # bytes: a packet with sound that is larger has speech in it

    def goes_out(self, moment: float) -> float:
        """How long after this moment A still sent speech: the last large packet, seen where A sends, so without any way."""
        since = moment + self.wall() - self.clock()
        return max((p[0] - since for p in self.line.media(since, self.a.wifi) if p[5] == OPUS and p[4] > self.bound), default=0.0)

    def silent_after(self, when: str, moment: float) -> float:
        """How long after this moment A still sends speech; and in the end B's loudspeaker is silent."""
        self.a.app.pause(LIMIT + self.way + STILL)
        last, heard = self.goes_out(moment), self.loud(self.clock() - STILL / 2)
        if last > MUTED or heard:
            raise Fault(f"{when}: {self.a.name} still sends speech for {last:.1f} s{f', and is heard in {self.b.name} all the time' if heard else ''}; "
                        f"{self.states()} [{self.seen(when)}]")
        return last

    def live(self) -> None:
        if not self.until(lambda: self.a.phase() == self.b.phase() == "LIVE", 20):
            raise Unproven(f"not connected: {self.states()}")

    # ---- checks ----

    def is_heard(self) -> str:
        """Shows that speech and silence are told apart, and that it lasts."""
        self.begins()
        self.answered(self.a, self.b)
        self.a.app.pause(2)
        self.measure_way()
        begun = self.clock()
        self.a.app.pause(5)
        part = len(self.loud(begun)) / max(1, len(self.sound.since(begun)))
        if part < 0.2:
            raise Unproven(f"speech is heard in {part:.0%} of the time only")
        return f"heard {self.way:.2f} s later, loud in {part:.0%} of the time, loudest {self.loudest(begun):.0f}; silence when nobody speaks"

    ordinary = ()           # s: how long speech went out after each ordinary Mute of this run

    def like_an_ordinary_one(self, when: str, times: list, told: list) -> str:
        """An emulator is slow, and not always the same. So this compares with the ordinary Mute of the same run, and every time is told."""
        words = f"speech goes out for {statistics.median(times):.2f} s, at most {max(times):.2f} s, after an ordinary Mute {', '.join(f'{s:.2f}' for s in self.ordinary)} s; {told}"
        if len(self.ordinary) < 3:
            raise Unproven(f"there is no ordinary Mute to compare with: {words}")
        if statistics.median(times) > statistics.median(self.ordinary) + SAME or max(times) > max(self.ordinary) + ONCE:
            raise Fault(f"{when}: {words} [{self.seen(when)}]")
        return words

    def in_the_end(self, when: str, told: list) -> None:
        if self.loud(self.clock() - STILL / 2):
            raise Fault(f"{when}: {self.a.name} is heard in {self.b.name} all the time; {told}; {self.states()} [{self.seen(when)}]")

    def mute_and_back(self) -> str:
        self.begins()
        self.answered(self.a, self.b)
        self.measure_way()
        silent, back = [], []
        for _ in range(TIMES):
            silent.append(self.silent_after("after Mute", self.mic(False)))
            back.append(self.must_be_heard("after Mute is taken back", self.mic(True)))
            self.a.app.pause(self.way + 1)
        self.ordinary = tuple(silent)
        return (f"no speech goes out {', '.join(f'{s:.2f}' for s in silent)} s after Mute, heard again {', '.join(f'{s:.1f}' for s in back)} s after it is taken back "
                f"(the sound needs {self.way:.2f} s)")

    def again(self, muted: bool) -> str:
        """Hangs up, and the two call each other again at once: that call is not muted."""
        self.begins()
        self.answered(self.a, self.b)
        self.measure_way()
        if muted:                                       # how quickly is not the question here
            self.mic(False)
            self.a.app.pause(LIMIT + self.way + STILL)
            self.in_the_end("after Mute", [])
        self.a.tell("hangup")
        self.until(lambda: not self.b.phase(), 5)
        told = self.answered(self.a, self.b)
        when = f"in the second call{', after hanging up while muted' if muted else ''}"
        if not self.attached():
            raise Fault(f"{when}: {self.a.name} speaks and is not heard in {self.b.name}; {self.states()} [{self.seen(when)}]")
        return f"{'muted, ' if muted else ''}hung up and called again ({told}): heard"

    def while_it_rings(self) -> str:
        """B calls A; A is muted while it rings, and then answers."""
        self.begins()
        self.b.ring(self.a)
        if not self.until(lambda: self.a.phase() == "RINGING", 8):
            raise Unproven(f"{self.a.name} does not ring: {self.states()}")
        self.mic(False)
        self.a.accept()
        self.live()
        self.a.app.pause(2)
        self.sound.anew(True)
        self.a.app.pause(1.5)
        return self.stays_silent("muted while it rang, then answered", attached=False)

    def stays_silent(self, when: str, attached: bool = True) -> str:
        if self.a.calling().get("call", {}).get("micOn") is not False:
            raise Fault(f"{when}: {self.a.name} is not muted any more: {self.states()} [{self.seen(when)}]")
        self.sound.speaks = True
        if attached:
            self.silent_after(when, self.clock())
        else:                                           # the way is not measured yet
            self.a.app.pause(2 * LIMIT + STILL)
            if self.loud(self.clock() - STILL):
                raise Fault(f"{when}: {self.a.name} is heard in {self.b.name}; {self.states()} [{self.seen(when)}]")
        taken = self.mic(True)
        first = self.comes(taken, 8)
        if first is None:
            if attached or not self.attached():
                raise Fault(f"{when}, and Mute is taken back: {self.a.name} is not heard in {self.b.name}; {self.states()} [{self.seen(when)}]")
            raise Unproven(f"{when}: silent, but the microphone was not reached before Mute was taken back, so this says nothing")
        back = first - taken
        return f"{when}: silent, and heard {back:.1f} s after Mute is taken back"

    def video(self) -> None:
        """A video call that is heard, and A's camera is off again."""
        self.begins()
        self.answered(self.a, self.b, video=True)
        if not self.until(lambda: opening(self.log())[-1:] and opening(self.log())[-1][1] < float("inf"), 10):
            raise Unproven(f"{self.a.name}'s camera gives no picture: {opening(self.log())[-1:]}")
        self.a.tell("camera&on=0")
        self.a.app.pause(2)
        self.measure_way()

    def back_while_it_opens(self) -> str:
        """Camera on, Mute and sound on at once: heard in the end. Only a try counts in which the camera was just opening."""
        told, shell, when = [], self.a.app.device.shell, "Mute and back while the camera opens"
        for number in range(1, TRIES + 1):
            self.video()
            self.a.tell("camera&on=1")
            shell("log -t KitMute before")
            self.mic(False)
            self.mic(True)
            shell("log -t KitMute after")
            words = f"heard after {self.must_be_heard(when, self.clock() + 1, 8):.1f} s"
            log = self.log()
            took = [round(there - begun, 2) for begun, there in opening(log)[-1:]]
            told.append(f"{number}: the camera took {took} s, {'in time' if within(log) else 'missed'}; {words}")
            if within(log):
                return "; ".join(told)
        raise Unproven(f"no try met the moment in which the camera opens: {told}")

    def while_it_opens(self, when: str, off: bool) -> str:
        """Camera on, and Mute right after it; with `off` it is turned off again in between, which waits until it has opened. Every time is told.
        In every second try the camera service is slow: a quick camera would say nothing about whether Mute waits for it."""
        told, times, slowed, shell = [], [], 0, self.a.app.device.shell
        for number in range(1, TRIES + 1):
            self.video()
            slow = number % 2 == 0
            with self.stands_still() if slow else nullcontext():
                self.a.tell("camera&on=1")
                shell("log -t KitMute before")
                if off:
                    self.a.tell("camera&on=0")
                muted = self.mic(False)
                shell("log -t KitMute after")
                if slow:
                    self.a.app.pause(SLOW)
            self.a.app.pause(LIMIT + self.way + STILL)
            log, last = self.log(), self.goes_out(muted)
            took = [round(there - begun, 2) for begun, there in opening(log)[-1:]]
            # without a first picture it was turned off before there was one: also in time
            met = slow or within(log) or off and took == [float("inf")]
            told.append(f"{number}: speech for {last:.2f} s after Mute, " +
                        ("the camera was slowed down" if slow else f"the camera took {took} s, {'in time' if met else 'missed'}"))
            slowed += slow
            self.in_the_end(when, told)
            if met:
                times.append(last)
            if len(times) >= TIMES and slowed >= 2:
                break
        if len(times) < TIMES or slowed < 2:
            raise Unproven(f"only {len(times)} tries met the moment in which the camera opens: {told}")
        words = self.like_an_ordinary_one(when, times, told)
        return words if off else f"{words}; {self.stays_silent(when)}"

    def after_the_camera(self, when: str, taps) -> str:
        """The camera has been on for a while, then come these taps. How long speech still goes out, and how long the camera needs to
        close: every time is told."""
        told, times, closings = [], [], []
        for number in range(1, TIMES + 1):
            self.video()
            self.a.tell("camera&on=1")
            self.a.app.pause(4)
            if opening(self.log())[-1][1] == float("inf"):
                raise Unproven(f"{self.a.name}'s camera gives no picture")
            self.a.app.device.shell("log -t KitMute closes")
            slow = number % 2 == 0
            with self.stands_still() if slow else nullcontext():
                last_tap = taps()
                if slow:
                    self.a.app.pause(SLOW)
            self.a.app.pause(LIMIT + self.way + STILL)
            times.append(self.goes_out(last_tap))
            closings.append(closing(self.log()))
            told.append(f"{number}: speech for {times[-1]:.2f} s, the camera{' (slowed down)' if slow else ''} is closed {closings[-1]:.2f} s after the first tap")
            self.in_the_end(when, told)
        words = self.like_an_ordinary_one(when, times, told)
        if sum(one >= SLOWLY for one in closings) < 2:
            raise Unproven(f"the camera closed too quickly to show anything: {words}")
        return words

    def camera_off_mute(self) -> str:
        def taps() -> float:
            self.a.tell("camera&on=0")
            return self.mic(False)
        return self.after_the_camera("camera off and Mute, one right after the other", taps)

    def hang_up(self) -> str:
        """Nobody hears it, for B knows that the call is over; but nothing of the room should go out."""
        def taps() -> float:
            at = self.clock()
            self.a.tell("hangup")
            return at
        return self.after_the_camera("an ordinary hang-up with the camera on", taps)

    @contextmanager
    def stands_still(self):
        """Android's camera service answers nothing for a while: an opening that takes long, as on a busy Portal."""
        shell = self.a.app.device.shell
        number = shell("pidof cameraserver", must=False).strip()
        if not number.isdigit():
            raise Unproven(f"no camera service: {number[:60]}")
        shell(f"kill -STOP {number}")
        try:
            if " T " not in shell(f"cat /proc/{number}/stat", must=False):
                raise Unproven("the camera service does not stand still")
            yield
        finally:
            shell(f"kill -CONT {number}")

    def stuck_mute(self) -> str:
        """Camera on, off again at once, then Mute. The room must not be heard for as long as the camera needs."""
        told, times, when = [], [], "Mute while the camera stands still"
        for number in range(1, TIMES + 1):
            self.video()
            with self.stands_still():
                self.a.tell("camera&on=1")
                self.a.tell("camera&on=0")
                muted = self.mic(False)
                self.a.app.pause(STUCK)
                times.append(self.goes_out(muted))
            told.append(f"{number}: the page says muted, speech for {times[-1]:.2f} of {STUCK:.0f} s")
            if times[-1] > STUCK - 1:                   # once is enough to know
                break
        words = self.like_an_ordinary_one(when, times, told)
        return f"{words}; {self.stays_silent(when)}"

    def sizes(self, seconds: float) -> list:
        """The lengths of A's packets with sound from now on. Speech needs clearly larger ones than silence."""
        begun = self.wall()
        self.a.app.pause(seconds)
        return [p[4] for p in self.line.media(begun, self.a.wifi) if p[5] == OPUS]

    def stuck_hang_up(self) -> str:
        """B stops playing by itself, so this looks at what A still sends over the line. The connection cannot be closed before the camera
        service goes on; until then there may be packets, but only with silence. Afterwards there are none."""
        self.video()
        self.sound.speaks = True
        loud = self.sizes(2)
        self.mic(False)
        self.a.app.pause(1)
        still = self.sizes(2)
        self.mic(True)
        self.a.app.pause(1)
        with self.stands_still():
            self.a.tell("camera&on=1")
            self.a.tell("camera&on=0")
            before = self.sizes(1)
            self.a.tell("hangup")
            self.a.app.pause(LIMIT)
            after = self.sizes(STUCK - 2)
        self.a.app.pause(3)
        closed = self.sizes(2)
        words = (f"speech {told(loud)}, muted {told(still)}; camera service still: {told(before)} before hanging up, {told(after)} from {LIMIT:.0f} s after it on; "
                 f"{told(closed)} when it goes on again")
        if sum(size > self.bound for size in before) < 5:
            raise Unproven(f"no speech on the line just before hanging up: {words}")
        if sum(size > self.bound for size in after) > 5:
            raise Fault(f"hung up while the camera stands still, and {self.a.name}'s room still goes out: {words}")
        if len(closed) > 5:
            raise Fault(f"hung up, and the connection is never closed: {words}")
        return words

    def log(self) -> str:
        return self.a.app.device.shell("logcat -d -b main -v epoch -t 6000 -s HearthpaneCallMedia KitMute org.webrtc.Logging", must=False, seconds=60)
