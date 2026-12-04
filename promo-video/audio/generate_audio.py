#!/usr/bin/env python3
"""Milo Mobile Promo — Studio-Grade 128 BPM Pure Instrumental & UI Foley Synthesizer.

Zero vocals. Zero chiptune buzz. Warm analog-modeled F minor 9 minimal electro-house
with sidechain kick pump, stereo unison glass plucks, dotted-8th ping-pong delay,
algorithmic stereo reverb, 0.45s dead-silence breakdown drop at Bar 12 Beat 4, and
millisecond-accurate diegetic UI foley percussion locked to the 60fps video beat map.
"""

import json
import math
import wave
from pathlib import Path
import numpy as np

SR = 48000
BPM = 128.0
BEAT = 60.0 / BPM          # 0.46875 s
BAR = 4.0 * BEAT           # 1.875 s
NUM_BARS = 24
DURATION = NUM_BARS * BAR  # 45.000 s exact
N = int(round(DURATION * SR))

OUT_DIR = Path(__file__).resolve().parents[1] / "public"
OUT_WAV = OUT_DIR / "milo_promo_master.wav"
OUT_MARKERS = Path(__file__).resolve().parent / "beat_markers.json"

RNG = np.random.default_rng(20261202)


def midi_to_hz(m: float) -> float:
    return 440.0 * (2.0 ** ((m - 69.0) / 12.0))


def biquad_filter(x: np.ndarray, mode: str, fc: float, q: float = 0.707) -> np.ndarray:
    """Fast vectorized-safe 2nd-order IIR biquad via FFT frequency-domain exact transfer function.
    Zero phase-blowup, studio-clean rolloff, runs in milliseconds in pure NumPy!
    """
    n = len(x)
    nfft = 1 << (n - 1).bit_length()
    freqs = np.fft.rfftfreq(nfft, d=1.0 / SR)
    w = 2.0 * np.pi * freqs
    w0 = 2.0 * np.pi * max(20.0, min(fc, SR * 0.46))
    s = 1j * (w / w0)
    denom = s * s + s / max(q, 0.25) + 1.0
    if mode == "lp":
        H = 1.0 / denom
    elif mode == "hp":
        H = (s * s) / denom
    elif mode == "bp":
        H = (s / max(q, 0.25)) / denom
    else:
        H = np.ones_like(denom)
    if x.ndim == 1:
        X = np.fft.rfft(x, n=nfft)
        return np.fft.irfft(X * H, n=nfft)[:n]
    else:
        out = np.empty_like(x)
        for ch in range(x.shape[1]):
            X = np.fft.rfft(x[:, ch], n=nfft)
            out[:, ch] = np.fft.irfft(X * H, n=nfft)[:n]
        return out


def add_stereo(buf: np.ndarray, sig: np.ndarray, start_sec: float, gain: float = 1.0, pan: float = 0.0):
    """Mix mono or stereo signal into stereo master bus at exact start_sec."""
    idx = int(round(start_sec * SR))
    if idx >= N or idx + len(sig) <= 0:
        return
    s0 = max(0, -idx)
    d0 = max(0, idx)
    length = min(len(sig) - s0, N - d0)
    if length <= 0:
        return
    if sig.ndim == 1:
        angle = (np.clip(pan, -1.0, 1.0) + 1.0) * 0.25 * np.pi
        gL = gain * math.cos(angle)
        gR = gain * math.sin(angle)
        chunk = sig[s0 : s0 + length]
        buf[d0 : d0 + length, 0] += chunk * gL
        buf[d0 : d0 + length, 1] += chunk * gR
    else:
        buf[d0 : d0 + length, :] += sig[s0 : s0 + length, :] * gain


# ---------------------------------------------------------------------------
# Instrument Generators (Warm Analog-Modeled, Zero Aliasing)
# ---------------------------------------------------------------------------

def synth_kick(punch: float = 1.0, sub_hz: float = 43.65, length: float = 0.34) -> np.ndarray:
    """Modern tight minimal-electro kick: rapid pitch drop + warm sub body + crisp click."""
    n = int(SR * length)
    t = np.arange(n) / SR
    # Smooth exponential pitch sweep 175 Hz -> sub_hz
    f_inst = sub_hz + 132.0 * np.exp(-t / 0.019) + 28.0 * np.exp(-t / 0.065)
    phase = 2.0 * np.pi * np.cumsum(f_inst) / SR
    amp = (1.0 - np.exp(-t / 0.0012)) * np.exp(-t / 0.115)
    body = np.sin(phase) * amp

    # Tactile click transient for laptop/phone speaker clarity
    click_env = np.exp(-t / 0.0028)
    click = np.sin(2.0 * np.pi * 2600.0 * t + 0.4) * click_env * 0.22 * punch
    click_n = biquad_filter(RNG.standard_normal(n), "bp", 3600.0, q=1.4) * np.exp(-t / 0.0035) * 0.18 * punch

    sig = np.tanh((body * 1.45 + click + click_n) * (1.1 + 0.25 * punch)) * 0.92
    # Fade end cleanly
    fade = min(400, n)
    sig[-fade:] *= np.linspace(1.0, 0.0, fade)
    return sig


def synth_sub_pulse(freq: float = 43.65, length: float = 0.48) -> np.ndarray:
    """Deep cinematic heartbeat sub pulse for Act 1 intro."""
    n = int(SR * length)
    t = np.arange(n) / SR
    f_inst = freq + 38.0 * np.exp(-t / 0.025)
    phase = 2.0 * np.pi * np.cumsum(f_inst) / SR
    env = (1.0 - np.exp(-t / 0.006)) * np.exp(-t / 0.17)
    sig = np.sin(phase) * env + 0.16 * np.sin(2.0 * phase) * np.exp(-t / 0.09)
    return np.tanh(sig * 1.15) * 0.72


def synth_hihat(is_open: bool = False, bright: float = 1.0) -> np.ndarray:
    """Crisp analog metallic + air hi-hat (TR-808/909 inspired)."""
    length = 0.22 if is_open else 0.055
    n = int(SR * length)
    t = np.arange(n) / SR
    # 6 inharmonic metallic partials
    ratios = [263.0, 400.0, 421.0, 474.0, 587.0, 845.0]
    metal = np.zeros(n)
    for f in ratios:
        metal += np.sign(np.sin(2.0 * np.pi * f * 3.1 * t + RNG.uniform(0, 6.28)))
    metal = biquad_filter(metal / len(ratios), "hp", 6800.0, q=0.9)
    air = biquad_filter(RNG.standard_normal(n), "hp", 8200.0 if bright > 0.9 else 6400.0, q=0.75)
    decay = 0.072 if is_open else 0.017
    env = (1.0 - np.exp(-t / 0.0008)) * np.exp(-t / decay)
    return (metal * 0.32 + air * 0.78) * env


def synth_clap(tight: float = 1.0) -> np.ndarray:
    """Modern layered electro clap + subtle snare body."""
    length = 0.24
    n = int(SR * length)
    t = np.arange(n) / SR
    raw = RNG.standard_normal(n)
    env = np.zeros(n)
    for delay_ms, amp in [(0.0, 0.75), (8.5, 0.65), (17.5, 0.7), (26.0, 1.0)]:
        dt = t - delay_ms / 1000.0
        m = dt >= 0
        tau = (0.042 / tight) if delay_ms >= 25.0 else 0.006
        env[m] += amp * np.exp(-dt[m] / tau)
    clap_n = biquad_filter(raw * env, "bp", 1850.0, q=0.95)
    air = biquad_filter(raw * env, "hp", 4200.0, q=0.7) * 0.35
    body = np.sin(2.0 * np.pi * (195.0 + 70.0 * np.exp(-t / 0.01)) * t) * np.exp(-t / 0.032) * 0.28
    return np.tanh((clap_n * 1.15 + air + body) * 1.1) * 0.62


def synth_rim_click(pitch_hz: float = 780.0) -> np.ndarray:
    """Tactile Apple/Nothing-style wood-glass rimshot percussion."""
    length = 0.05
    n = int(SR * length)
    t = np.arange(n) / SR
    f = pitch_hz * (1.0 + 0.45 * np.exp(-t / 0.004))
    phase = 2.0 * np.pi * np.cumsum(f) / SR
    body = np.sin(phase) * np.exp(-t / 0.011)
    snap = biquad_filter(RNG.standard_normal(n), "bp", 3800.0, q=1.8) * np.exp(-t / 0.003)
    return (body * 0.72 + snap * 0.48) * (1.0 - np.exp(-t / 0.0005))


def synth_bass_note(midi: float, dur: float, bright: float = 0.65) -> np.ndarray:
    """Warm stereo-sub analog bass (pure mono sub + rich filtered mid saw harmonics)."""
    length = dur + 0.04
    n = int(SR * length)
    t = np.arange(n) / SR
    f0 = midi_to_hz(midi)
    # Pure mono sub fundamental
    sub = np.sin(2.0 * np.pi * f0 * t)
    # Warm band-limited harmonics (k = 2..12) with snappy filter decay
    mid_L = np.zeros(n)
    mid_R = np.zeros(n)
    filt_env = np.exp(-t / (0.11 + 0.14 * bright))
    for k in range(2, 13):
        fk = f0 * k
        if fk > 4500.0:
            break
        # Dynamic spectral brightness per harmonic
        w_k = (1.0 / (k ** 1.15)) * (0.28 + 0.72 * (filt_env ** (0.35 * k)))
        det = 1.0 + 0.0022 * ((k % 2) * 2 - 1)
        mid_L += w_k * np.sin(2.0 * np.pi * fk * det * t)
        mid_R += w_k * np.sin(2.0 * np.pi * fk / det * t + 0.35 * k)

    env = (1.0 - np.exp(-t / 0.005)) * np.where(t < dur, 1.0, np.exp(-(t - dur) / 0.015))
    env *= (0.45 + 0.55 * np.exp(-t / 0.24))
    out = np.zeros((n, 2))
    out[:, 0] = np.tanh((sub * 0.85 + mid_L * (0.48 * bright)) * 1.25) * env
    out[:, 1] = np.tanh((sub * 0.85 + mid_R * (0.48 * bright)) * 1.25) * env
    return out


def synth_pluck(midi: float, dur: float = 0.32, brightness: float = 1.0) -> np.ndarray:
    """Glassy 4-voice stereo unison pluck synth — crisp, expensive, zero buzz."""
    n = int(SR * dur)
    t = np.arange(n) / SR
    f0 = midi_to_hz(midi)
    detunes = [-8.5, -2.8, 2.8, 8.5]  # cents
    pans = [-0.65, -0.22, 0.22, 0.65]
    out = np.zeros((n, 2))
    amp_env = (1.0 - np.exp(-t / 0.0022)) * np.exp(-t / (0.105 + 0.06 * brightness))
    filt_env = np.exp(-t / 0.055)

    for cents, p in zip(detunes, pans):
        fv = f0 * (2.0 ** (cents / 1200.0))
        voice = np.zeros(n)
        for k in range(1, 11):
            fk = fv * k
            if fk > 11000.0:
                break
            # Glassy odd-leaning harmonic profile with bright attack transient
            hk = (1.0 / (k ** (1.28 if k % 2 == 1 else 1.55))) * (0.22 + 0.78 * (filt_env ** (0.28 * k)))
            voice += hk * np.sin(2.0 * np.pi * fk * t + 0.7 * k + p)
        angle = (p + 1.0) * 0.25 * np.pi
        out[:, 0] += voice * math.cos(angle)
        out[:, 1] += voice * math.sin(angle)

    out = out / len(detunes) * amp_env[:, None]
    # Tiny crisp crystalline attack harmonic
    ping = np.sin(2.0 * np.pi * f0 * 3.0 * t) * np.exp(-t / 0.012) * 0.14 * brightness
    out[:, 0] += ping
    out[:, 1] += ping
    return out


def synth_pad_chord(midis: list[float], dur: float, shimmer: float = 0.5) -> np.ndarray:
    """Lush wide Quiet-Luxury glass pad chord with gentle motion."""
    n = int(SR * dur)
    t = np.arange(n) / SR
    out = np.zeros((n, 2))
    attack = min(0.45, dur * 0.28)
    release = min(0.65, dur * 0.35)
    env = np.minimum(1.0, t / max(attack, 0.01)) * np.minimum(1.0, np.maximum(0.0, (dur - t) / max(release, 0.01)))
    # Smooth S-curve envelope
    env = env * env * (3.0 - 2.0 * env)

    for idx, m in enumerate(midis):
        f0 = midi_to_hz(m)
        pan = -0.65 + 1.3 * (idx / max(len(midis) - 1, 1))
        for cents in (-6.0, 0.0, 6.0):
            f = f0 * (2.0 ** (cents / 1200.0))
            lfo = 1.0 + 0.0015 * np.sin(2.0 * np.pi * (0.45 + 0.13 * idx) * t)
            ph = 2.0 * np.pi * np.cumsum(f * lfo) / SR
            sig = np.sin(ph) + 0.24 * np.sin(2.0 * ph) + 0.09 * shimmer * np.sin(3.0 * ph)
            angle = (np.clip(pan + cents * 0.04, -1.0, 1.0) + 1.0) * 0.25 * np.pi
            out[:, 0] += sig * math.cos(angle)
            out[:, 1] += sig * math.sin(angle)

    out /= (len(midis) * 3.2)
    return out * env[:, None]


# ---------------------------------------------------------------------------
# Diegetic UI Foley SFX Generators (Tactile, Crisp, Musical)
# ---------------------------------------------------------------------------

def sfx_chime(midis: list[float], spacing: float = 0.055, decay: float = 0.22) -> np.ndarray:
    """Crystalline glass UI confirmation / blink / lock chime."""
    total = spacing * len(midis) + decay * 4.5
    n = int(SR * total)
    out = np.zeros((n, 2))
    for i, m in enumerate(midis):
        f = midi_to_hz(m)
        ln = int(SR * decay * 4.0)
        t = np.arange(ln) / SR
        tone = (
            np.sin(2.0 * np.pi * f * t) * np.exp(-t / decay)
            + 0.28 * np.sin(2.0 * np.pi * f * 2.0 * t) * np.exp(-t / (decay * 0.45))
            + 0.10 * np.sin(2.0 * np.pi * f * 3.0 * t) * np.exp(-t / (decay * 0.2))
        ) * (1.0 - np.exp(-t / 0.0015))
        s = int(round(i * spacing * SR))
        e = min(n, s + ln)
        pan = -0.25 + 0.5 * (i / max(len(midis) - 1, 1)) if len(midis) > 1 else 0.0
        angle = (pan + 1.0) * 0.25 * np.pi
        out[s:e, 0] += tone[: e - s] * math.cos(angle)
        out[s:e, 1] += tone[: e - s] * math.sin(angle)
    return out * 0.48


def sfx_whoosh(dur: float = 0.34, rising: bool = True) -> np.ndarray:
    """Sleek modern silk air whoosh for UI drawer/phone sweeps."""
    n = int(SR * dur)
    t = np.arange(n) / SR
    u = t / dur
    noiseL = RNG.standard_normal(n)
    noiseR = RNG.standard_normal(n)
    # Cross-fade 3 filtered bands to create smooth sweeping motion
    loL, loR = biquad_filter(noiseL, "bp", 380.0, 1.1), biquad_filter(noiseR, "bp", 380.0, 1.1)
    miL, miR = biquad_filter(noiseL, "bp", 1250.0, 1.2), biquad_filter(noiseR, "bp", 1250.0, 1.2)
    hiL, hiR = biquad_filter(noiseL, "bp", 3400.0, 1.2), biquad_filter(noiseR, "bp", 3400.0, 1.2)
    p = u if rising else (1.0 - u)
    w_lo = np.exp(-((p - 0.15) ** 2) / 0.06)
    w_mi = np.exp(-((p - 0.52) ** 2) / 0.07)
    w_hi = np.exp(-((p - 0.85) ** 2) / 0.05)
    env = np.sin(np.pi * u) ** 1.35
    out = np.zeros((n, 2))
    out[:, 0] = (loL * w_lo + miL * w_mi + hiL * w_hi) * env
    out[:, 1] = (loR * w_lo + miR * w_mi + hiR * w_hi) * env
    return out * 0.42


def sfx_ui_click(freq_hz: float = 1400.0, weight: float = 1.0) -> np.ndarray:
    """Ultra-crisp precision tactile click (taptic engine / mechanical micro-switch)."""
    n = int(SR * 0.045)
    t = np.arange(n) / SR
    f = freq_hz * (1.0 + 0.6 * np.exp(-t / 0.0022))
    ph = 2.0 * np.pi * np.cumsum(f) / SR
    pop = np.sin(ph) * np.exp(-t / 0.0065)
    low_thump = np.sin(2.0 * np.pi * 165.0 * t) * np.exp(-t / 0.012) * 0.45 * weight
    tick = biquad_filter(RNG.standard_normal(n), "hp", 3500.0, 0.8) * np.exp(-t / 0.0022) * 0.35
    return np.tanh((pop * 0.8 + low_thump + tick) * 1.2) * (1.0 - np.exp(-t / 0.0004))


def sfx_magnetic_snap() -> np.ndarray:
    """Satisfying Tibo dock magnet snap: elastic double-click + glass harmonic settle."""
    n = int(SR * 0.26)
    out = np.zeros((n, 2))
    c1 = sfx_ui_click(1150.0, weight=1.1)
    c2 = sfx_ui_click(2100.0, weight=0.6)
    ch = sfx_chime([77, 84], spacing=0.018, decay=0.09)  # F5 + C6 micro sparkle
    out[: len(c1), 0] += c1 * 0.85
    out[: len(c1), 1] += c1 * 0.85
    off = int(0.024 * SR)
    out[off : off + len(c2), 0] += c2 * 0.72
    out[off : off + len(c2), 1] += c2 * 0.72
    end = min(n, off + len(ch))
    out[off:end, :] += ch[: end - off, :] * 0.55
    return out


def sfx_riser(dur: float) -> np.ndarray:
    """Tension filter sweep + rising harmonic drone leading right up to the silence gap."""
    n = int(SR * dur)
    t = np.arange(n) / SR
    u = t / dur
    # Rising glassy harmonic pitch sweep F3 -> F5
    f = midi_to_hz(53.0 + 24.0 * (u ** 1.65))
    ph = 2.0 * np.pi * np.cumsum(f) / SR
    toneL = np.sin(ph) + 0.35 * np.sin(2.0 * ph + 0.3)
    toneR = np.sin(ph * 1.003) + 0.35 * np.sin(2.0 * ph * 0.997)
    # Filtered white noise tension sweep
    noise = RNG.standard_normal(n)
    hi = biquad_filter(noise, "bp", 2800.0, 1.3) * (u ** 2.2)
    mid = biquad_filter(noise, "bp", 950.0, 1.1) * (u ** 1.2)
    env = (u ** 1.7) * np.minimum(1.0, (dur - t) / 0.015)
    out = np.zeros((n, 2))
    out[:, 0] = (toneL * 0.22 + hi * 0.38 + mid * 0.18) * env
    out[:, 1] = (toneR * 0.22 + hi * 0.38 + mid * 0.18) * env
    return out


def sfx_sub_impact() -> np.ndarray:
    """Massive clean sub-bass drop impact at Bar 13 Beat 1 (Main Drop!)."""
    n = int(SR * 0.85)
    t = np.arange(n) / SR
    f = 43.65 + 95.0 * np.exp(-t / 0.035)
    ph = 2.0 * np.pi * np.cumsum(f) / SR
    sub = np.sin(ph) * np.exp(-t / 0.34) * (1.0 - np.exp(-t / 0.002))
    air = biquad_filter(RNG.standard_normal(n), "bp", 1600.0, 0.7) * np.exp(-t / 0.14) * 0.22
    out = np.zeros((n, 2))
    out[:, 0] = np.tanh((sub * 1.25 + air) * 1.15) * 0.85
    out[:, 1] = np.tanh((sub * 1.25 - air * 0.85) * 1.15) * 0.85
    return out


# ---------------------------------------------------------------------------
# Stereo Effects (Dotted-8th Ping-Pong Delay + Lush Algorithmic Reverb)
# ---------------------------------------------------------------------------

def apply_pingpong_delay(x: np.ndarray, delay_sec: float = BEAT * 0.75, feedback: float = 0.36, wet: float = 0.30) -> np.ndarray:
    d = int(round(delay_sec * SR))
    out = np.zeros_like(x)
    # 5 stereo ping-pong taps (fast vectorized shift!)
    cur = biquad_filter(x, "lp", 5200.0, 0.7)
    gain = wet
    for tap in range(1, 6):
        shift = tap * d
        if shift >= len(x):
            break
        if tap % 2 == 1:
            out[shift:, 0] += cur[:-shift, 1] * gain
            out[shift:, 1] += cur[:-shift, 0] * (gain * 0.75)
        else:
            out[shift:, 0] += cur[:-shift, 0] * (gain * 0.75)
            out[shift:, 1] += cur[:-shift, 1] * gain
        gain *= feedback
        cur = biquad_filter(cur, "lp", 3800.0, 0.7)
    return out


def apply_stereo_reverb(x: np.ndarray, wet: float = 0.24, decay: float = 1.45) -> np.ndarray:
    """Smooth stereo plate/hall reverb via multi-tap decorrelated impulse convolution (FFT)."""
    ir_len = int(SR * min(decay * 1.8, 2.4))
    t = np.arange(ir_len) / SR
    irL = RNG.standard_normal(ir_len) * np.exp(-t / (decay * 0.38))
    irR = RNG.standard_normal(ir_len) * np.exp(-t / (decay * 0.39))
    # Pre-delay 18ms + silky high damping
    pre = int(0.018 * SR)
    irL[:pre] = 0.0
    irR[:pre] = 0.0
    irL = biquad_filter(irL, "lp", 4600.0, 0.7)
    irR = biquad_filter(irR, "lp", 4400.0, 0.7)
    irL = biquad_filter(irL, "hp", 180.0, 0.7)
    irR = biquad_filter(irR, "hp", 180.0, 0.7)
    # Normalize IR energy
    norm = math.sqrt(np.sum(irL ** 2) + 1e-12)
    irL /= norm
    irR /= norm

    nfft = 1 << (len(x) + ir_len - 1).bit_length()
    out = np.zeros_like(x)
    out[:, 0] = np.fft.irfft(np.fft.rfft(x[:, 0], nfft) * np.fft.rfft(irL, nfft), nfft)[: len(x)]
    out[:, 1] = np.fft.irfft(np.fft.rfft(x[:, 1], nfft) * np.fft.rfft(irR, nfft), nfft)[: len(x)]
    return out * wet


# ---------------------------------------------------------------------------
# Arrangement (24 Bars @ 128 BPM = 45.000s Exact)
# ---------------------------------------------------------------------------

def build_track():
    drums_bus = np.zeros((N, 2), dtype=np.float64)
    bass_bus = np.zeros((N, 2), dtype=np.float64)
    synth_bus = np.zeros((N, 2), dtype=np.float64)
    pad_bus = np.zeros((N, 2), dtype=np.float64)
    sfx_bus = np.zeros((N, 2), dtype=np.float64)

    # Sidechain gain envelope (1.0 normal, ducks smoothly on every kick)
    sc_env = np.ones(N, dtype=np.float64)

    def trigger_sidechain(t_sec: float, depth: float = 0.72, release: float = 0.16):
        idx = int(round(t_sec * SR))
        ln = int(SR * (release * 2.5))
        if idx >= N:
            return
        end = min(N, idx + ln)
        t = np.arange(end - idx) / SR
        duck = 1.0 - depth * np.exp(-t / (release * 0.48))
        sc_env[idx:end] = np.minimum(sc_env[idx:end], duck)

    # Chord progression per bar index mod 4: Fm9 -> Dbmaj9 -> Ebadd9 -> Cm7
    CHORDS = [
        {"root": 41, "pad": [53, 56, 60, 63, 67], "arp": [65, 68, 72, 75, 79, 75, 72, 68]},  # Fm9
        {"root": 37, "pad": [49, 53, 56, 60, 63], "arp": [61, 65, 68, 72, 75, 72, 68, 65]},  # Dbmaj9
        {"root": 39, "pad": [51, 55, 58, 65, 67], "arp": [63, 67, 70, 77, 79, 77, 70, 67]},  # Ebadd9
        {"root": 36, "pad": [48, 55, 58, 63, 67], "arp": [60, 67, 70, 75, 79, 75, 70, 67]},  # Cm7
    ]

    kick_soft = synth_kick(punch=0.72)
    kick_hard = synth_kick(punch=1.18)
    hat_c = synth_hihat(is_open=False, bright=1.0)
    hat_soft = synth_hihat(is_open=False, bright=0.7)
    hat_o = synth_hihat(is_open=True, bright=1.0)
    clap_std = synth_clap(tight=1.0)
    clap_tight = synth_clap(tight=1.45)
    rim_lo = synth_rim_click(680.0)
    rim_hi = synth_rim_click(1020.0)

    # =========================================================================
    # ACT 1 (Bars 0..3 | 0:00.00 - 0:07.50): Obsidian Wakeup & E2EE Pair
    # =========================================================================
    # Atmospheric intro pad (Fm9 -> Dbmaj9)
    add_stereo(pad_bus, synth_pad_chord(CHORDS[0]["pad"], BAR * 2.1, shimmer=0.35), 0.0, gain=0.40)
    add_stereo(pad_bus, synth_pad_chord(CHORDS[1]["pad"], BAR * 2.1, shimmer=0.45), BAR * 2.0, gain=0.44)

    # Subtle cinematic heartbeat pulse on Bar 1-2
    for b in [0, 2, 4, 6]:
        add_stereo(drums_bus, synth_sub_pulse(43.65), b * BEAT, gain=0.68)
        trigger_sidechain(b * BEAT, depth=0.35, release=0.22)

    # Bar 3-4: Porcelain reveal + soft rhythmic tick & light hats enter
    for bar in (2, 3):
        t_bar = bar * BAR
        for beat in range(4):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_soft, t_b, gain=0.58)
            trigger_sidechain(t_b, depth=0.48, release=0.16)
            # 1/8th offbeat crisp hats
            add_stereo(drums_bus, hat_soft, t_b + 0.5 * BEAT, gain=0.20, pan=0.18 if beat % 2 == 0 else -0.18)
        # Subtle bass foundation on Bar 3-4
        r = CHORDS[bar % 4]["root"]
        add_stereo(bass_bus, synth_bass_note(r, BAR * 0.9, bright=0.35), t_bar, gain=0.52)
        # Sparse glassy bell plucks
        for step, note_idx in [(0, 0), (3, 2), (6, 3)]:
            m = CHORDS[bar % 4]["arp"][note_idx]
            add_stereo(synth_bus, synth_pluck(m, 0.36, brightness=0.65), t_bar + step * BEAT * 0.5, gain=0.34, pan=-0.2 if step % 2 == 0 else 0.25)

    # =========================================================================
    # ACT 2 (Bars 4..7 | 0:07.50 - 0:15.00): Build-up — Multi-Engine & Reasoning
    # =========================================================================
    for bar in range(4, 8):
        t_bar = bar * BAR
        ch = CHORDS[bar % 4]
        add_stereo(pad_bus, synth_pad_chord(ch["pad"], BAR * 1.08, shimmer=0.6), t_bar, gain=0.38)
        # 4-on-the-floor kick
        for beat in range(4):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_soft if bar < 6 else kick_hard, t_b, gain=0.78 if bar < 6 else 0.88)
            trigger_sidechain(t_b, depth=0.62, release=0.15)
            # Clap on 2 & 4
            if beat in (1, 3):
                add_stereo(drums_bus, clap_tight, t_b, gain=0.42 if bar < 6 else 0.55)
            # 16th-note driving hats with micro-swing & velocity groove
            for sub in range(4):
                swing = 0.011 if sub in (1, 3) else 0.0
                vel = [0.14, 0.11, 0.30, 0.13][sub] * (0.85 if bar < 6 else 1.05)
                h = hat_o if (sub == 2 and beat in (1, 3) and bar >= 6) else hat_c
                add_stereo(drums_bus, h, t_b + sub * (BEAT * 0.25) + swing, gain=vel, pan=-0.22 if sub % 2 == 0 else 0.24)
            # Tactile rim syncopation
            if beat in (0, 2):
                add_stereo(drums_bus, rim_lo, t_b + 0.75 * BEAT, gain=0.22, pan=-0.35)

        # Rolling octave bassline (8th-note syncopated groove)
        root = ch["root"]
        bass_pattern = [(0.0, root, 0.45), (0.75, root, 0.35), (1.5, root + 12, 0.35),
                        (2.0, root, 0.45), (2.75, root, 0.35), (3.5, root + 7, 0.32)]
        for b_off, note, dur_b in bass_pattern:
            add_stereo(bass_bus, synth_bass_note(note, dur_b * BEAT, bright=0.62 if bar < 6 else 0.82),
                       t_bar + b_off * BEAT, gain=0.62)

        # Arpeggiated glass pluck energy building up
        for i in range(8):
            note = ch["arp"][i % len(ch["arp"])]
            vel = (0.34 if i % 2 == 0 else 0.24) * (0.85 + 0.08 * (bar - 4))
            add_stereo(synth_bus, synth_pluck(note, 0.28, brightness=0.8 + 0.08 * (bar - 4)),
                       t_bar + i * 0.5 * BEAT, gain=vel, pan=-0.32 if i % 2 == 0 else 0.32)

        # Bar 7 (last bar before breakdown): quick tension snare/rim build on beats 3-4
        if bar == 7:
            for k in range(8):
                add_stereo(drums_bus, rim_hi, t_bar + 2.0 * BEAT + k * 0.25 * BEAT, gain=0.16 + 0.04 * k, pan=(k - 3.5) * 0.12)

    # =========================================================================
    # ACT 3 (Bars 8..11 | 0:15.00 - 0:22.50): Approval Breakdown -> 0.45s SILENCE!
    # =========================================================================
    # Drums drop out! Spacious, focused tension spotlight on the Approval Card
    add_stereo(pad_bus, synth_pad_chord(CHORDS[0]["pad"], BAR * 2.0, shimmer=0.35), 8 * BAR, gain=0.48)
    add_stereo(pad_bus, synth_pad_chord(CHORDS[1]["pad"], BAR * 1.72, shimmer=0.55), 10 * BAR, gain=0.48)
    # Deep sustained sub drone under breakdown (stops cleanly before Bar 12 Beat 4!)
    add_stereo(bass_bus, synth_bass_note(41, BAR * 1.9, bright=0.22), 8 * BAR, gain=0.56)
    add_stereo(bass_bus, synth_bass_note(37, BAR * 1.68, bright=0.30), 10 * BAR, gain=0.56)

    # Precision clockwork ticks (Bar 9-10) -> accelerating anticipation (Bar 11 - Bar 12 Beat 3)
    for b in range(8):
        t_tick = 8 * BAR + b * BEAT
        add_stereo(drums_bus, rim_lo if b % 2 == 0 else rim_hi, t_tick, gain=0.24, pan=-0.28 if b % 2 == 0 else 0.28)
        if b % 2 == 0:
            add_stereo(drums_bus, synth_sub_pulse(43.65, 0.36), t_tick, gain=0.55)

    # Bar 11 - Bar 12 Beat 3 (t = 18.75s -> 22.03125s): Accelerating riser + snare roll
    add_stereo(sfx_bus, sfx_riser(3.25), 10 * BAR, gain=0.82)
    # 8th -> 16th -> 32nd accelerating precision snare/rim roll up to 22.00s
    roll_times = (
        [10 * BAR + i * 0.5 * BEAT for i in range(8)]
        + [11 * BAR + i * 0.25 * BEAT for i in range(8)]
        + [11 * BAR + 2.0 * BEAT + i * 0.125 * BEAT for i in range(8)]
    )
    for idx, rt in enumerate(roll_times):
        prog = idx / max(len(roll_times) - 1, 1)
        add_stereo(drums_bus, clap_tight, rt, gain=0.14 + 0.42 * (prog ** 1.3), pan=math.sin(idx * 0.9) * 0.3)
        add_stereo(drums_bus, rim_hi, rt, gain=0.15 + 0.28 * prog, pan=-math.sin(idx * 0.9) * 0.3)

    # =========================================================================
    # ACT 4A & 4B (Bars 12..19 | 0:22.50 - 0:37.50): MAIN DROP & PEAK SHOWCASE!
    # =========================================================================
    for bar in range(12, 20):
        t_bar = bar * BAR
        ch = CHORDS[bar % 4]
        is_peak_flip = bar >= 18  # Bar 19-20 (Porcelain <-> Obsidian double-time strobe!)

        # Rich wide harmonic chords
        add_stereo(pad_bus, synth_pad_chord(ch["pad"], BAR * 1.06, shimmer=0.85), t_bar, gain=0.44 if not is_peak_flip else 0.50)

        # Full punchy 4-on-the-floor club/keynote groove
        for beat in range(4):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_hard, t_b, gain=0.96)
            trigger_sidechain(t_b, depth=0.78, release=0.155)
            # Crisp layered clap on 2 & 4
            if beat in (1, 3):
                add_stereo(drums_bus, clap_std, t_b, gain=0.68)
            # Driving 16th hi-hats + open hat lift on the '&' offbeats
            for sub in range(4):
                swing = 0.012 if sub in (1, 3) else 0.0
                if sub == 2:
                    add_stereo(drums_bus, hat_o, t_b + 0.5 * BEAT, gain=0.38 if not is_peak_flip else 0.44, pan=0.22 if beat % 2 == 0 else -0.22)
                else:
                    vel = [0.16, 0.15, 0.32, 0.22][sub] * (1.15 if is_peak_flip else 1.0)
                    add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT + swing, gain=vel, pan=-0.26 if sub % 2 == 0 else 0.26)
            # Syncopated rim perc ghost notes for irresistible head-nod groove
            add_stereo(drums_bus, rim_lo, t_b + 0.75 * BEAT, gain=0.28, pan=-0.42)
            if beat in (1, 3):
                add_stereo(drums_bus, rim_hi, t_b + 0.25 * BEAT, gain=0.22, pan=0.45)

        # Pumping octave-jumping synth bassline
        r = ch["root"]
        drop_bass = [
            (0.0, r, 0.42), (0.5, r + 12, 0.35), (0.75, r, 0.22),
            (1.25, r, 0.38), (1.5, r + 12, 0.35),
            (2.0, r, 0.42), (2.5, r + 7, 0.35), (2.75, r, 0.22),
            (3.25, r + 10, 0.35), (3.5, r + 12, 0.38),
        ]
        for b_off, note, dur_b in drop_bass:
            add_stereo(bass_bus, synth_bass_note(note, dur_b * BEAT, bright=0.95),
                       t_bar + b_off * BEAT, gain=0.72)

        # Signature catchy syncopated Pluck melody (pure instrumental hook!)
        # 16th-note dotted rhythmic motif (classic modern electro/Linear hook)
        hook_steps = [0, 3, 6, 8, 10, 12, 14] if bar % 2 == 0 else [0, 3, 6, 9, 12, 14, 15]
        hook_notes = [0, 2, 4, 3, 2, 1, 3] if bar % 2 == 0 else [4, 3, 2, 4, 3, 2, 0]
        for st, ni in zip(hook_steps, hook_notes):
            m = ch["arp"][ni % len(ch["arp"])] + (12 if is_peak_flip and st in (0, 6, 12) else 0)
            pan = -0.38 if st % 4 == 0 else (0.38 if st % 4 == 2 else 0.0)
            add_stereo(synth_bus, synth_pluck(m, 0.30, brightness=1.08),
                       t_bar + st * 0.25 * BEAT, gain=0.46, pan=pan)

    # =========================================================================
    # ACT 5 (Bars 20..23 | 0:37.50 - 0:45.00): Quiet Luxury Outro & Logo Resolve
    # =========================================================================
    # Warm sustained F minor 9 resolution pad + clean sub hold
    add_stereo(pad_bus, synth_pad_chord(CHORDS[0]["pad"], BAR * 3.8, shimmer=0.55), 20 * BAR, gain=0.54)
    add_stereo(bass_bus, synth_bass_note(41, BAR * 2.2, bright=0.25), 20 * BAR, gain=0.52)

    # Bar 21: gentle wind-down kicks (4 hits fading), Bar 22: 2 soft echoes, Bar 23-24: pure space
    for beat in range(4):
        t_b = 20 * BAR + beat * BEAT
        g = 0.65 * (0.72 ** beat)
        add_stereo(drums_bus, kick_soft, t_b, gain=g)
        trigger_sidechain(t_b, depth=0.45 * (0.7 ** beat), release=0.20)
        add_stereo(drums_bus, hat_soft, t_b + 0.5 * BEAT, gain=0.16 * (0.7 ** beat), pan=0.2)

    # Gentle descending glassy arpeggio settling to root F5
    outro_notes = [(0.0, 79), (0.5, 75), (1.0, 72), (1.5, 68), (2.0, 65), (3.0, 72), (4.0, 65)]
    for b_off, m in outro_notes:
        add_stereo(synth_bus, synth_pluck(m, 0.62, brightness=0.55), 20 * BAR + b_off * BEAT, gain=0.34, pan=0.0)

    # =========================================================================
    # DIEGETIC UI FOLEY SFX (Millisecond-Locked to On-Screen Interactions!)
    # =========================================================================
    markers = []

    def mark(name: str, t_sec: float):
        markers.append({"event": name, "sec": round(t_sec, 5), "frame60": int(round(t_sec * 60.0))})

    # Shot 1: Mascot wake blink chime (Bar 2 Beat 3 = 2.8125s)
    t_blink1 = 1 * BAR + 2 * BEAT
    add_stereo(sfx_bus, sfx_chime([77, 84], spacing=0.04, decay=0.20), t_blink1, gain=0.68)
    mark("act1_mascot_blink", t_blink1)

    # Shot 2: Phone 3D sweep into Porcelain (Bar 3 Beat 1 = 3.75s)
    t_sweep1 = 2 * BAR
    add_stereo(sfx_bus, sfx_whoosh(0.36, rising=True), t_sweep1 - 0.10, gain=0.72)
    mark("act1_phone_sweep", t_sweep1)

    # Shot 2: QR E2EE Noise_NK lock-on (Bar 4 Beat 1 = 5.625s)
    t_qr = 3 * BAR
    add_stereo(sfx_bus, sfx_ui_click(1650.0, 0.9), t_qr, gain=0.72)
    add_stereo(sfx_bus, sfx_chime([84, 89], spacing=0.045, decay=0.16), t_qr + 0.02, gain=0.78)
    mark("act1_e2ee_lock", t_qr)

    # Shot 3: Morph Composer expand (Bar 5 Beat 1 = 7.50s)
    t_morph = 4 * BAR
    add_stereo(sfx_bus, sfx_whoosh(0.28, rising=True), t_morph - 0.06, gain=0.64)
    mark("act2_composer_expand", t_morph)

    # Shot 3: 4x Model Capsule Beat-Synced Switch (Claude -> Codex -> Gemini -> Ollama)
    for i, (eng, freq) in enumerate([("claude", 920.0), ("codex", 1120.0), ("gemini", 1320.0), ("ollama", 1580.0)]):
        t_eng = 4 * BAR + 2 * BEAT + i * 1.0 * BEAT
        add_stereo(sfx_bus, sfx_ui_click(freq, weight=0.95), t_eng, gain=0.86, pan=-0.35 + 0.23 * i)
        mark(f"act2_model_{eng}", t_eng)

    # Shot 4: Reasoning Trace expand + Subagent track (Bar 7 Beat 1 = 11.25s)
    t_trace = 6 * BAR
    add_stereo(sfx_bus, sfx_whoosh(0.22, rising=True), t_trace - 0.04, gain=0.58)
    for k in range(4):
        add_stereo(sfx_bus, sfx_ui_click(1800.0 + k * 240.0, 0.45), t_trace + k * 0.117, gain=0.42, pan=-0.25 + 0.16 * k)
    mark("act2_reasoning_expand", t_trace)

    # Shot 5: Approval Card Popup Alert (Bar 9 Beat 1 = 15.00s)
    t_approve_show = 8 * BAR
    add_stereo(sfx_bus, sfx_chime([68, 65], spacing=0.08, decay=0.22), t_approve_show, gain=0.72)
    mark("act3_approval_popup", t_approve_show)

    # Shot 6: THE ICONIC 0.45s SILENCE GAP (Bar 12 Beat 4 = 22.03125s -> 22.48s)
    t_silence_start = 11 * BAR + 3 * BEAT        # 22.03125 s
    t_drop = 12 * BAR                             # 22.50000 s
    mark("act3_silence_start", t_silence_start)
    mark("act4_main_drop_allow_click", t_drop)

    # Shot 7: 50 Grokbot Matrix 16th-Note Strobe Scale (Bar 13: 22.50s -> 24.375s)
    grok_scale = [65, 68, 70, 72, 75, 77, 80, 82, 84, 87, 89, 87, 84, 82, 80, 89]
    for i, m in enumerate(grok_scale):
        t_g = 12 * BAR + i * 0.25 * BEAT
        add_stereo(sfx_bus, synth_pluck(m, 0.11, brightness=1.25), t_g, gain=0.40, pan=math.sin(i * 0.85) * 0.55)
        add_stereo(sfx_bus, sfx_ui_click(1350.0 + i * 55.0, 0.45), t_g, gain=0.36, pan=math.sin(i * 0.85) * 0.55)
    mark("act4a_grokbot_strobe", 12 * BAR)

    # Shot 8: Chief of Staff & Group Roundtable Message Pops (Bar 14: 24.375s -> 26.25s)
    for i, b_off in enumerate([0.0, 1.0, 2.0, 3.0]):
        t_pop = 13 * BAR + b_off * BEAT
        add_stereo(sfx_bus, sfx_ui_click(1200.0 + i * 240.0, 0.58), t_pop, gain=0.46, pan=-0.35 if i % 2 == 0 else 0.35)
    mark("act4a_bot_roundtable", 13 * BAR)

    # Shot 8B: Pull-Down Mini-Programs Shelf (Bar 15: 26.25s -> 28.125s)
    add_stereo(sfx_bus, sfx_whoosh(0.32, rising=False), 14 * BAR, gain=0.68)  # Elastic pull-down!
    mini_notes = [72, 75, 77, 80, 82, 84, 87, 89]
    for i, m in enumerate(mini_notes):
        t_mp = 14 * BAR + 1.0 * BEAT + i * 0.25 * BEAT
        add_stereo(sfx_bus, sfx_ui_click(1400.0 + i * 110.0, 0.42), t_mp, gain=0.40, pan=-0.45 + 0.13 * i)
        add_stereo(sfx_bus, synth_pluck(m, 0.10, brightness=1.15), t_mp, gain=0.28, pan=-0.45 + 0.13 * i)
    mark("act4a_miniprograms_pulldown", 14 * BAR)

    # Shot 9: Live Browser Takeover Sheet Slide-up & Done (Bar 16: 28.125s -> 30.000s)
    add_stereo(sfx_bus, sfx_whoosh(0.28, rising=True), 15 * BAR - 0.05, gain=0.65)
    add_stereo(sfx_bus, sfx_chime([77, 80, 84], spacing=0.04, decay=0.14), 15 * BAR + 3 * BEAT, gain=0.72)
    mark("act4a_browser_takeover", 15 * BAR)

    # Shot 10A: Panel Pull-Down Plugin Vault + 2 Toggle Switch Clicks (Bar 17: 30.00s -> 31.875s)
    add_stereo(sfx_bus, sfx_whoosh(0.34, rising=False), 16 * BAR, gain=0.68)          # Pull-down plugin vault
    add_stereo(sfx_bus, sfx_ui_click(1620.0, 0.85), 16 * BAR + 2.0 * BEAT, gain=0.76, pan=0.28)   # MCP Server ON
    add_stereo(sfx_bus, sfx_chime([84], spacing=0.02, decay=0.08), 16 * BAR + 2.0 * BEAT, gain=0.45)
    add_stereo(sfx_bus, sfx_ui_click(1920.0, 0.85), 16 * BAR + 3.0 * BEAT, gain=0.76, pan=0.28)   # Notion Sync ON
    add_stereo(sfx_bus, sfx_chime([89], spacing=0.02, decay=0.08), 16 * BAR + 3.0 * BEAT, gain=0.45)
    mark("act4b_panel_pulldown", 16 * BAR)

    # Shot 10B: Tibo Magnetic Drag-to-Dock Snap (Bar 18: 31.875s -> 33.75s)
    add_stereo(sfx_bus, sfx_ui_click(1050.0, 0.85), 17 * BAR, gain=0.70)              # Lift tile off bento
    add_stereo(sfx_bus, sfx_whoosh(0.34, rising=True), 17 * BAR + 1.1 * BEAT, gain=0.55)  # Drag arc to dock
    add_stereo(sfx_bus, sfx_magnetic_snap(), 17 * BAR + 2.0 * BEAT, gain=0.95)        # TIBO SNAP ON BEAT 3!
    mark("act4b_tibo_snap", 17 * BAR + 2.0 * BEAT)

    # Shot 11: Porcelain <-> Obsidian Half-Beat Hard Flips (Bar 19-20: 33.75s -> 37.50s)
    for i in range(16):
        t_flip = 18 * BAR + i * 0.5 * BEAT
        add_stereo(sfx_bus, sfx_ui_click(1950.0 if i % 2 == 0 else 1480.0, 0.72),
                   t_flip, gain=0.58, pan=-0.52 if i % 2 == 0 else 0.52)
    mark("act4b_theme_flips", 18 * BAR)

    # Shot 12: Outro Sweep Down + Final Mascot Wink Chime (Bar 21-24: 37.50s -> 45.00s)
    add_stereo(sfx_bus, sfx_whoosh(0.55, rising=False), 20 * BAR, gain=0.68)
    t_final_wink = 23 * BAR + 0.0 * BEAT  # 43.125 s
    add_stereo(sfx_bus, sfx_chime([84, 89], spacing=0.055, decay=0.45), t_final_wink, gain=0.78)
    mark("act5_outro_start", 20 * BAR)
    mark("act5_final_wink", t_final_wink)

    # =========================================================================
    # Apply Sidechain Ducking + Delay/Reverb Sends + Surgical Silence Gate
    # =========================================================================
    bass_bus *= sc_env[:, None]
    pad_bus *= (0.38 + 0.62 * sc_env)[:, None]
    synth_bus *= (0.48 + 0.52 * sc_env)[:, None]

    # Spatial FX sends (ping-pong delay on synth plucks + lush stereo reverb on synth/pad/clap/sfx)
    delay_wet = apply_pingpong_delay(synth_bus, delay_sec=BEAT * 0.75, feedback=0.35, wet=0.32)
    reverb_send = synth_bus * 0.55 + pad_bus * 0.45 + sfx_bus * 0.35 + drums_bus * 0.14
    reverb_wet = apply_stereo_reverb(reverb_send, wet=0.25, decay=1.40)

    master = drums_bus + bass_bus + synth_bus + pad_bus + sfx_bus + delay_wet + reverb_wet

    # Surgical dead-silence gate right before Main Drop (22.03125s -> 22.465s)
    # Leaves a breathtaking 430ms vacuum right before the tactile button click + drop!
    g_start = int(round(t_silence_start * SR))
    g_end = int(round((t_drop - 0.025) * SR))
    fade_dn = int(0.012 * SR)
    fade_up = int(0.006 * SR)
    master[g_start : g_start + fade_dn, :] *= np.linspace(1.0, 0.0, fade_dn)[:, None]
    master[g_start + fade_dn : g_end - fade_up, :] = 0.0
    master[g_end - fade_up : g_end, :] *= np.linspace(0.0, 1.0, fade_up)[:, None]

    # Inject the razor-sharp Allow Button Click + Main Drop Impact RIGHT AFTER the silence gate!
    post_drop_sfx = np.zeros((N, 2), dtype=np.float64)
    add_stereo(post_drop_sfx, sfx_ui_click(1750.0, weight=1.35), t_drop - 0.020, gain=1.05)
    add_stereo(post_drop_sfx, sfx_sub_impact(), t_drop, gain=0.95)
    master += post_drop_sfx

    # =========================================================================
    # Broadcast Mastering Chain (Mono-Tight Sub + Gentle Stereo Width + Limiter)
    # =========================================================================
    # Keep sub (< 120Hz) pure mono for rock-solid punch
    low_band = biquad_filter(master, "lp", 120.0, 0.707)
    hi_band = master - low_band
    low_mono = 0.5 * (low_band[:, 0] + low_band[:, 1])
    # Gentle M/S stereo enhancement (1.14x side on highs)
    mid = 0.5 * (hi_band[:, 0] + hi_band[:, 1])
    side = 0.5 * (hi_band[:, 0] - hi_band[:, 1]) * 1.14
    master[:, 0] = low_mono + mid + side
    master[:, 1] = low_mono + mid - side

    # Clean gentle fade-in (15ms) and tail fade-out (0.6s at 44.4s -> 45.0s)
    fi = int(0.015 * SR)
    fo = int(0.65 * SR)
    master[:fi, :] *= np.linspace(0.0, 1.0, fi)[:, None]
    master[-fo:, :] *= np.linspace(1.0, 0.0, fo)[:, None]

    # Loudness targeting (-13.5 dBFS RMS on the Drop) + soft brickwall limiting (-0.8 dBFS)
    drop_slice = master[int(12 * BAR * SR) : int(20 * BAR * SR), :]
    drop_rms = float(np.sqrt(np.mean(drop_slice ** 2)) + 1e-12)
    target_rms = 10.0 ** (-12.5 / 20.0)
    master *= (target_rms / drop_rms)

    # Smooth analog-style soft limiter at -0.8 dBFS (0.912)
    ceil_val = 0.912
    master = ceil_val * np.tanh(master / ceil_val)

    # Save 16-bit 48kHz stereo WAV
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    pcm = np.clip(np.round(master * 32767.0), -32768, 32767).astype(np.int16)
    with wave.open(str(OUT_WAV), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(SR)
        wf.writeframes(pcm.tobytes())

    OUT_MARKERS.write_text(json.dumps({"bpm": BPM, "fps": 60, "durationSec": DURATION, "markers": markers}, indent=2), "utf-8")
    peak_db = 20.0 * math.log10(float(np.max(np.abs(master))) + 1e-12)
    rms_db = 20.0 * math.log10(float(np.sqrt(np.mean(master ** 2))) + 1e-12)
    print(f"Mastered {OUT_WAV} ({DURATION:.3f}s, 48kHz stereo, peak={peak_db:.2f} dBFS, overall RMS={rms_db:.2f} dBFS)")


if __name__ == "__main__":
    build_track()
