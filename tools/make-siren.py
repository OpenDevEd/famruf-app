#!/usr/bin/env python3
"""Generate the alarm siren (res/raw/siren.wav) used on B's phone.

A wailing siren: the pitch sweeps up and down between LOW and HIGH Hz
(800–1600 Hz, which small phone speakers reproduce well), with some odd
harmonics so it cuts through. Exactly WAILS sweeps in DURATION seconds and
continuous phase, so it loops without a click. Own work, no licence issues.

Usage: make-siren.py [output.wav]
"""
import math
import struct
import sys
import wave

RATE = 22050
DURATION = 4.0
WAILS = 2          # up-and-down sweeps per loop
LOW, HIGH = 800.0, 1600.0
AMP = 0.85

def main() -> None:
    out = sys.argv[1] if len(sys.argv) > 1 else "siren.wav"
    n = int(RATE * DURATION)
    phase = 0.0
    frames = bytearray()
    for i in range(n):
        t = i / RATE
        # Triangle-ish sweep shaped with a cosine: smooth at the turning points.
        s = 0.5 - 0.5 * math.cos(2 * math.pi * WAILS * t / DURATION)
        f = LOW + (HIGH - LOW) * s
        phase += 2 * math.pi * f / RATE
        v = math.sin(phase) + 0.3 * math.sin(3 * phase) + 0.15 * math.sin(5 * phase)
        v = AMP * v / 1.45
        frames += struct.pack("<h", int(max(-1.0, min(1.0, v)) * 32767))
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(bytes(frames))
    print(f"{out}: {DURATION} s, {RATE} Hz, {LOW:.0f}-{HIGH:.0f} Hz, {WAILS} wails")

if __name__ == "__main__":
    main()
