#!/usr/bin/env python3
"""Generate ultra-clean, subtle tactile mouse-click and soft airy whoosh SFX (48 kHz mono 16-bit WAV)."""
import math, random, struct, wave
from pathlib import Path

OUT = Path("/Users/hona/repos/blood-shaders/bench/demo-v4/sfx")
OUT.mkdir(parents=True, exist_ok=True)
SR = 48000

def save_wav(path: Path, samples):
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SR)
        data = bytearray()
        for s in samples:
            v = max(-1.0, min(1.0, s))
            data += struct.pack("<h", int(v * 32767.0))
        wf.writeframes(bytes(data))

# 1. Crisp, refined tactile mechanical mouse click (switch down + tiny subtle release 55ms later)
rng = random.Random(42)
n_click = int(SR * 0.14)
click = [0.0] * n_click
# Simple 1-pole bandpass-ish shaped transient
lp = 0.0
for i in range(n_click):
    t = i / SR
    noise = rng.uniform(-1.0, 1.0)
    lp = 0.65 * lp + 0.35 * noise
    hp = noise - lp
    # Press transient at t=0
    env1 = math.exp(-t * 320.0)
    body1 = math.sin(2 * math.pi * 1650 * t) * math.exp(-t * 240.0) * 0.35
    thump1 = math.sin(2 * math.pi * 310 * t) * math.exp(-t * 140.0) * 0.35
    s = (hp * 0.70 + body1 + thump1) * env1 * 0.65
    # Subtle soft release click at t=0.062s
    tr = t - 0.062
    if tr > 0:
        env2 = math.exp(-tr * 380.0)
        body2 = math.sin(2 * math.pi * 2200 * tr) * math.exp(-tr * 290.0) * 0.25
        s += (hp * 0.45 + body2) * env2 * 0.28
    click[i] = s
save_wav(OUT / "click.wav", click)

# 2. Soft, sleek airy transition whoosh (0.55s, bandpass-swept pink-ish noise — NOT harsh EDM!)
n_w = int(SR * 0.60)
whoosh = [0.0] * n_w
b0 = b1 = b2 = 0.0
y1 = y2 = 0.0
for i in range(n_w):
    t = i / SR
    u = t / 0.60
    # Smooth bell envelope peaking slightly early at u=0.32
    env = (math.sin(math.pi * (u ** 0.78)) ** 1.8) * 0.42
    white = rng.uniform(-1.0, 1.0)
    b0 = 0.997 * b0 + white * 0.029
    b1 = 0.985 * b1 + white * 0.032
    b2 = 0.950 * b2 + white * 0.048
    pink = b0 + b1 + b2 + white * 0.12
    # Sweep cutoff frequency smoothly from 240 Hz -> 1450 Hz -> 320 Hz
    fc = 240.0 + 1250.0 * math.sin(math.pi * (u ** 0.85)) ** 1.4
    alpha = min(0.95, 2.0 * math.pi * fc / (2.0 * math.pi * fc + SR))
    y1 += alpha * (pink - y1)
    y2 += alpha * (y1 - y2)
    # High-pass gently at 110 Hz
    whoosh[i] = (y1 - 0.55 * y2) * env * 1.4
save_wav(OUT / "whoosh.wav", whoosh)

# 3. Soft subtle cut tick (0.08s) for Iris -> Bloodstream beat drop
n_cut = int(SR * 0.18)
cut = [0.0] * n_cut
for i in range(n_cut):
    t = i / SR
    f = 190.0 * math.exp(-t * 14.0) + 58.0
    env = math.exp(-t * 22.0) * min(1.0, t / 0.004)
    cut[i] = math.sin(2 * math.pi * f * t) * env * 0.35
save_wav(OUT / "subdrop.wav", cut)

print("Generated SFX:", sorted(p.name for p in OUT.glob("*.wav")))