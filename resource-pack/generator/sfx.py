"""Synthesizes the Frontier sound effects (original, made from scratch) and writes sounds.json.
Everything is mono 44.1 kHz Ogg Vorbis, quiet by design (peaks well below full scale)."""
import json, os, subprocess, shutil
import numpy as np
from scipy import signal
from scipy.io import wavfile

SR = 44100
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, '..', 'Frontier-pack', 'assets', 'frontier')
TMP = os.path.join(HERE, '.sfx_tmp')
shutil.rmtree(TMP, ignore_errors=True)
os.makedirs(TMP, exist_ok=True)
rng = np.random.default_rng(7)


def t_of(sec):
    return np.arange(int(sec * SR)) / SR


def tone(freq, sec, phase=0.0):
    """Sine with a frequency that can be an array (glides)."""
    n = int(sec * SR)
    f = np.broadcast_to(np.asarray(freq, dtype=float), (n,)) if np.ndim(freq) == 0 else np.asarray(freq)[:n]
    return np.sin(2 * np.pi * np.cumsum(f) / SR + phase)


def glide(f0, f1, sec, curve='exp'):
    n = int(sec * SR)
    if curve == 'exp':
        return f0 * (f1 / f0) ** np.linspace(0, 1, n)
    return np.linspace(f0, f1, n)


def noise(sec):
    return rng.standard_normal(int(sec * SR))


def bp(x, lo, hi, order=2):
    sos = signal.butter(order, [lo, hi], btype='band', fs=SR, output='sos')
    return signal.sosfilt(sos, x)


def lp(x, f, order=2):
    return signal.sosfilt(signal.butter(order, f, btype='low', fs=SR, output='sos'), x)


def hp(x, f, order=2):
    return signal.sosfilt(signal.butter(order, f, btype='high', fs=SR, output='sos'), x)


def sweep_bp(x, f0, f1, q=4.0, steps=60):
    """Band-pass whose center moves from f0 to f1 (processed in small blocks, crossfaded)."""
    n = len(x)
    out = np.zeros(n)
    edges = np.linspace(0, n, steps + 1).astype(int)
    centers = f0 * (f1 / f0) ** np.linspace(0, 1, steps)
    win = 512
    for i in range(steps):
        a, b = max(0, edges[i] - win), min(n, edges[i + 1] + win)
        c = centers[i]
        y = bp(x[a:b], max(30, c / (1 + 1 / q)), min(SR / 2 - 100, c * (1 + 1 / q)))
        w = np.ones(b - a)
        ramp = min(win, (b - a) // 2)
        if a > 0:
            w[:ramp] = np.linspace(0, 1, ramp)
        if b < n:
            w[-ramp:] = np.linspace(1, 0, ramp)
        out[a:b] += y * w
    return out


def env(sec, attack=0.01, decay=None, sustain_to=None):
    """Attack ramp, then exponential decay (decay = time constant in seconds)."""
    n = int(sec * SR)
    e = np.ones(n)
    a = max(1, int(attack * SR))
    e[:a] = np.linspace(0, 1, a) ** 2
    if decay:
        e[a:] = np.exp(-np.arange(n - a) / (decay * SR))
    return e


def fade(x, fin=0.005, fout=0.05):
    x = x.copy()
    a, b = int(fin * SR), int(fout * SR)
    if a:
        x[:a] *= np.linspace(0, 1, a)
    if b:
        x[-b:] *= np.linspace(1, 0, b)
    return x


def reverb(x, sec=1.2, mix=0.25):
    ir = noise(sec) * np.exp(-np.arange(int(sec * SR)) / (sec * SR / 5))
    ir = lp(ir, 5000)
    ir /= np.sqrt(np.sum(ir ** 2))
    wet = signal.fftconvolve(x, ir)[:len(x) + int(sec * SR * 0.5)]
    dry = np.pad(x, (0, len(wet) - len(x)))
    return (1 - mix) * dry + mix * wet


def bell(freq, sec, partials=((1, 1, 1.0), (2.0, 0.5, 0.6), (2.76, 0.35, 0.45), (5.4, 0.2, 0.25), (8.93, 0.1, 0.15)), decay=1.0):
    """Inharmonic bell: (ratio, amplitude, decay factor)."""
    out = np.zeros(int(sec * SR))
    for ratio, amp, df in partials:
        out += amp * tone(freq * ratio, sec, rng.uniform(0, 6.28)) * env(sec, 0.002, decay * df)
    return fade(out, 0.0, min(0.08, sec / 4))


def at(base, x, start):
    x = fade(x, 0.002, 0.03)  # no clicks where a clip ends
    i = int(start * SR)
    end = min(len(base), i + len(x))
    base[i:end] += x[:end - i]
    return base


def norm(x, peak):
    m = np.max(np.abs(x))
    return x if m == 0 else x / m * peak


SOUNDS = {}


def write(name, x, peak, key=None, volume=1.0):
    x = fade(norm(x, peak), 0.003, 0.04)
    path = f'{TMP}/{name.replace("/", "_")}.wav'
    wavfile.write(path, SR, (x * 32767).astype(np.int16))
    dst = f'{OUT}/sounds/{name}.ogg'
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    subprocess.run(['ffmpeg', '-y', '-loglevel', 'error', '-i', path, '-ac', '1', '-c:a', 'libvorbis', '-q:a', '4', dst], check=True)
    k = key or name.replace('/', '.')
    SOUNDS.setdefault(k, {"sounds": []})["sounds"].append({"name": f"frontier:{name}", "volume": volume})


# ---------------------------------------------------------------- the Reckoning

def whisper():
    d = 3.2
    n = noise(d)
    breath = 0.55 + 0.45 * np.sin(2 * np.pi * 0.8 * t_of(d) - 1.2) ** 2
    voice = sweep_bp(n, 700, 1800, q=3) * breath + 0.6 * sweep_bp(n, 2600, 1500, q=5) * breath[::-1]
    drone = 0.35 * (tone(55, d) + tone(58.3, d)) * np.linspace(0, 1, int(d * SR)) ** 0.5
    x = (voice / np.max(np.abs(voice)) + drone) * env(d, 0.9, None)
    x[-int(1.2 * SR):] *= np.linspace(1, 0, int(1.2 * SR)) ** 2
    return reverb(x, 1.5, 0.35)


write('reckoning/whisper', whisper(), 0.30)


def toll(f=98):
    d = 5.0
    parts = ((0.5, 0.6, 1.6), (1, 1, 1.0), (1.19, 0.45, 0.7), (1.5, 0.35, 0.55), (2.0, 0.4, 0.45), (2.52, 0.2, 0.3), (3.01, 0.15, 0.2))
    x = bell(f, d, parts, decay=1.8) + 0.5 * bell(f * 1.003, d, parts, decay=1.8)
    return reverb(lp(x, 3000), 2.2, 0.4)


write('reckoning/toll', toll(), 0.40)


def heartbeat():
    d = 0.9
    x = np.zeros(int(d * SR))
    for start, amp in ((0.0, 1.0), (0.24, 0.7)):
        th = 0.18
        b = tone(glide(62, 38, th), th) * env(th, 0.004, 0.05) * amp
        at(x, fade(lp(b + 0.15 * lp(noise(th), 150) * env(th, 0.002, 0.03), 300), 0.002, 0.06), start)
    return x


write('reckoning/heartbeat', heartbeat(), 0.45)


def rise(seed_shift, top):
    global rng
    rng = np.random.default_rng(100 + seed_shift)
    d = 1.5
    swoosh = sweep_bp(noise(d), 250, top, q=2.5) * (np.linspace(0, 1, int(d * SR)) ** 2.2)
    swoosh[-int(0.35 * SR):] *= np.linspace(1, 0, int(0.35 * SR)) ** 2
    ghost = 0.25 * tone(glide(520, 360, d) * (1 + 0.012 * np.sin(2 * np.pi * 5.5 * t_of(d))), d) * env(d, 0.4, 0.6)
    return reverb(swoosh / np.max(np.abs(swoosh)) + ghost, 1.0, 0.3)


write('revenant/rise1', rise(1, 2600), 0.30, key='revenant.rise')
write('revenant/rise2', rise(2, 2000), 0.30, key='revenant.rise')


def calm():
    d = 3.8
    notes = (261.63, 329.63, 392.0, 523.25)
    pad = sum(0.5 * (tone(f, d) + 0.6 * tone(f * 1.004, d)) for f in notes)
    pad *= env(d, 0.7, None)
    pad[-int(1.6 * SR):] *= np.linspace(1, 0, int(1.6 * SR)) ** 1.5
    sparkle = np.zeros(int(d * SR))
    for i, f in enumerate((1046.5, 1318.5, 1568.0)):
        at(sparkle, bell(f, 1.6, decay=0.5) * 0.35, 0.5 + 0.25 * i)
    return reverb(lp(pad, 2500) + sparkle, 2.0, 0.35)


write('reckoning/calm', calm(), 0.35)

# ---------------------------------------------------------------- the Haven Beacon


def hum():
    d = 4.0
    t = t_of(d)
    x = tone(110, d) + 0.8 * tone(110.6, d) + 0.35 * tone(220.4, d) + 0.12 * tone(331, d)
    x *= 0.8 + 0.2 * np.sin(2 * np.pi * 0.5 * t)
    x = fade(x, 0.6, 0.6)
    return lp(x, 900)


write('beacon/hum', hum(), 0.22)


def crack(seed):
    global rng
    rng = np.random.default_rng(200 + seed)
    d = 0.4
    tick = hp(noise(d), 3500) * env(d, 0.001, 0.012)
    ping = fade(sum(a * tone(f * (1 + 0.01 * seed), d) * env(d, 0.001, dc) for f, a, dc in ((1850, 1, 0.09), (2710, 0.6, 0.06), (3930, 0.4, 0.04))), 0, 0.05)
    return reverb(tick * 0.8 + ping * 0.5, 0.5, 0.2)


write('beacon/crack1', crack(1), 0.30, key='beacon.crack')
write('beacon/crack2', crack(2), 0.30, key='beacon.crack')


def fall():
    d = 4.0
    boom = tone(glide(72, 32, d), d) * env(d, 0.01, 0.9)
    rumble = lp(noise(d), 180) * env(d, 0.05, 1.2) * 1.5
    shimmer = np.zeros(int(d * SR))
    for i, f in enumerate((1568, 1318.5, 1046.5, 784)):
        at(shimmer, bell(f, 2.0, decay=0.6) * 0.18, 0.15 + 0.3 * i)
    return reverb(lp(boom + rumble, 900) + shimmer, 2.2, 0.35)


write('beacon/fall', fall(), 0.45)


def relight():
    d = 3.2
    t = t_of(d)
    saw = sum(signal.sawtooth(2 * np.pi * f * t) * 0.3 for f in (130.8, 196.0, 261.6, 329.6))
    cutoff_env = np.linspace(0, 1, len(t)) ** 1.5
    swell = np.zeros(len(t))
    blocks = 40
    for i in range(blocks):
        a, b = i * len(t) // blocks, (i + 1) * len(t) // blocks
        swell[a:b] = lp(saw[max(0, a - 2000):b], 300 + 2500 * cutoff_env[a])[-(b - a):]
    swell *= env(d, 1.6, None)
    swell[-int(0.9 * SR):] *= np.linspace(1, 0, int(0.9 * SR)) ** 2
    bells = np.zeros(len(t))
    for i, f in enumerate((523.25, 659.25, 783.99, 1046.5)):
        at(bells, bell(f, 1.5, decay=0.7) * 0.3, 1.7 + 0.12 * i)
    return reverb(swell + bells, 1.8, 0.3)


write('beacon/relight', relight(), 0.40)

# ---------------------------------------------------------------- zones


def chimes():
    d = 2.6
    x = np.zeros(int(d * SR))
    scale = (1046.5, 1174.7, 1318.5, 1568.0, 1760.0)
    order = rng.permutation(5)
    for i, k in enumerate(order):
        at(x, bell(scale[k], 1.6, decay=0.45) * rng.uniform(0.5, 1.0), 0.05 + i * rng.uniform(0.12, 0.22))
    return reverb(x, 1.4, 0.35)


write('zone/haven', chimes(), 0.28)


def gust():
    d = 2.8
    n = noise(d)
    shape = np.sin(np.pi * np.linspace(0, 1, int(d * SR))) ** 1.6
    x = sweep_bp(n, 350, 900, q=1.5) * shape + 0.4 * sweep_bp(n, 1200, 700, q=3) * shape
    return x


write('zone/outskirts', gust(), 0.25)


def horn():
    d = 2.8
    t = t_of(d)
    vib = 1 + 0.006 * np.sin(2 * np.pi * 4.8 * t)
    x = sum(a * signal.sawtooth(2 * np.pi * np.cumsum(f * vib) / SR) for f, a in ((146.8, 1), (147.5, 0.7), (220.2, 0.35)))
    x = lp(x, 700, 4) * env(d, 0.7, None)
    x[-int(1.1 * SR):] *= np.linspace(1, 0, int(1.1 * SR)) ** 2
    return reverb(x, 2.4, 0.55)


write('zone/wilds', horn(), 0.25)


def deadlands():
    d = 3.8
    x = 0.9 * tone(41.2, d) + 0.6 * tone(61.7, d) + 0.25 * tone(82.6, d)
    x += 1.2 * lp(noise(d), 160)
    x *= env(d, 1.0, None)
    x[-int(1.4 * SR):] *= np.linspace(1, 0, int(1.4 * SR)) ** 2
    scrape = sweep_bp(noise(d), 3200, 1900, q=12) * (np.sin(np.pi * np.linspace(0, 1, int(d * SR))) ** 4) * 0.18
    return reverb(lp(x, 400) + scrape, 2.0, 0.4)


write('zone/deadlands', deadlands(), 0.35)

# ---------------------------------------------------------------- little UI sounds


def coin(base, seed):
    global rng
    rng = np.random.default_rng(300 + seed)
    d = 0.35
    x = np.zeros(int(d * SR))
    for start, f in ((0.0, base), (0.065, base * 1.24)):
        ping = sum(a * tone(f * r, 0.25) * env(0.25, 0.001, dc) for r, a, dc in ((1, 1, 0.06), (2.31, 0.45, 0.04), (3.87, 0.25, 0.025)))
        at(x, ping, start)
    return reverb(x, 0.4, 0.15)


write('ui/coin1', coin(2093, 1), 0.28, key='ui.coin')
write('ui/coin2', coin(2349, 2), 0.28, key='ui.coin')
write('ui/coin3', coin(1976, 3), 0.28, key='ui.coin')


def arpeggio(notes, gap, d, tail=0.6):
    x = np.zeros(int(d * SR))
    for i, f in enumerate(notes):
        last = i == len(notes) - 1
        at(x, bell(f, d - i * gap, decay=tail * (1.8 if last else 1)) * (1.0 if last else 0.8), i * gap)
    return reverb(x, 1.2, 0.3)


write('ui/levelup', arpeggio((783.99, 987.77, 1174.66), 0.12, 1.4), 0.32)
write('ui/title', arpeggio((523.25, 659.25, 783.99, 1046.5), 0.15, 2.0, 0.7), 0.32)


def whoosh(f0, f1, d, thump=False):
    x = sweep_bp(noise(d), f0, f1, q=2) * np.sin(np.pi * np.linspace(0, 1, int(d * SR))) ** 1.3
    x /= np.max(np.abs(x))
    if thump:
        th = 0.25
        at(x, 0.7 * tone(glide(90, 50, th), th) * env(th, 0.003, 0.07), d - th - 0.05)
    return x


def shrine_unlock():
    d = 2.0
    x = 0.4 * whoosh(400, 1600, d)
    for i, f in enumerate((587.33, 880.0, 1174.66)):
        at(x, bell(f, 1.5, decay=0.6) * 0.6, 0.35 + 0.05 * i)
    return reverb(x, 1.4, 0.3)


write('shrine/unlock', shrine_unlock(), 0.32)
write('shrine/travel', reverb(whoosh(2200, 280, 1.3, thump=True), 0.8, 0.2), 0.35)

# ---------------------------------------------------------------- bending


def charge():
    d = 0.75
    t = t_of(d)
    x = tone(glide(300, 900, d), d) * (0.7 + 0.3 * np.sin(2 * np.pi * 18 * t)) * env(d, 0.08, None)
    x += 0.5 * sweep_bp(noise(d), 800, 4000, q=3) * np.linspace(0, 1, len(t))
    x[-int(0.15 * SR):] *= np.linspace(1, 0, int(0.15 * SR))
    return reverb(x, 0.6, 0.2)


write('bend/charge', charge(), 0.28)


def guard():
    d = 0.6
    x = tone(glide(110, 55, d), d) * env(d, 0.005, 0.12)
    x += 0.6 * sweep_bp(noise(d), 1500, 400, q=2) * env(d, 0.02, 0.15)
    return reverb(lp(x, 2500), 0.5, 0.2)


write('bend/guard', guard(), 0.35)


def ward():
    d = 1.6
    x = bell(880, d, ((1, 1, 1.0), (1.503, 0.4, 0.7), (2.75, 0.3, 0.4), (4.1, 0.15, 0.2)), decay=0.9)
    x += 0.5 * bell(880 * 1.004, d, ((1, 1, 1.0),), decay=0.9)
    return reverb(x, 1.4, 0.35)


write('ward/place', ward(), 0.30)


def slam(seed):
    global rng
    rng = np.random.default_rng(400 + seed)
    d = 0.4
    x = tone(glide(85 + 6 * seed, 42, d), d) * env(d, 0.002, 0.07)
    x += 0.8 * lp(noise(d), 600) * env(d, 0.001, 0.04)
    x += 0.25 * bp(noise(d), 1500, 3500) * env(d, 0.001, 0.015)
    return lp(x, 3000)


write('combat/slam1', slam(1), 0.42, key='combat.slam')
write('combat/slam2', slam(2), 0.42, key='combat.slam')

with open(f'{OUT}/sounds.json', 'w') as f:
    json.dump(SOUNDS, f, indent=1)
print(len(SOUNDS), 'sound events,', sum(len(v['sounds']) for v in SOUNDS.values()), 'files')
