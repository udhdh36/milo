#!/usr/bin/env python3
"""Studio-Grade 120.0 BPM Apple-Keynote Percussive Electronic Soundtrack & Diegetic UI Foley
strictly frame-locked to MiloPromoApple34 (1080x1440, 60fps, 34.000s = 17 Bars = 2040 frames).

Musical Direction (Apple 'Don't Blink' / iPhone Pro Reveal aesthetic):
- Exact 120.0 BPM (1 beat = 0.500s = 30f exact; 1 bar = 2.000s = 120f exact)
- Key: C minor 9 -> Ab maj9 -> Eb maj9 -> Bb add9 (modern, luminous, confident, zero dark-trance cheese)
- Crisp dry studio percussion (tight rounded sub-kick, organic woodblock/rim polyrhythm, finger-snaps, crisp air hats)
- Warm electric Rhodes / glass kalimba chord stabs + buoyant muted octave bassline with tight kick sidechain
- Surgical 0.35s dead-silence breakdown at 17.65s..18.00s slamming into the Bar 9 Main Drop
- Millisecond-locked tactile UI foley aligned to every exact visual event measured from real 60fps clips!
"""

import math
import sys
import wave
from pathlib import Path
import numpy as np

# Reuse clean zero-aliasing FFT biquad & stereo reverb/delay utilities from generate_audio.py
sys.path.insert(0, str(Path(__file__).resolve().parent))
import generate_audio as dsp

SR = 48000
BPM = 120.0
BEAT = 60.0 / BPM          # 0.500 s exact (30 frames @ 60fps)
BAR = 4.0 * BEAT           # 2.000 s exact (120 frames @ 60fps)
NUM_BARS = 17
DURATION = NUM_BARS * BAR  # 34.000 s exact (2040 frames @ 60fps)
N = int(round(DURATION * SR))

OUT_WAV = Path(__file__).resolve().parents[1] / "public" / "milo_apple_master.wav"
RNG = np.random.default_rng(20261204)


def add_stereo(buf: np.ndarray, sig: np.ndarray, start_sec: float, gain: float = 1.0, pan: float = 0.0):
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


def synth_apple_kick(punch: float = 1.0, sub_hz: float = 48.0, length: float = 0.28) -> np.ndarray:
    """Dry, tight, ultra-clean Apple Keynote studio kick — deep rounded thump, crisp click, zero mud."""
    n = int(SR * length)
    t = np.arange(n) / SR
    f_inst = sub_hz + 145.0 * np.exp(-t / 0.014) + 22.0 * np.exp(-t / 0.050)
    phase = 2.0 * np.pi * np.cumsum(f_inst) / SR
    amp = (1.0 - np.exp(-t / 0.0010)) * np.exp(-t / 0.095)
    body = np.sin(phase) * amp
    click = np.sin(2.0 * np.pi * 2900.0 * t) * np.exp(-t / 0.0022) * 0.24 * punch
    click_n = dsp.biquad_filter(RNG.standard_normal(n), "bp", 3800.0, q=1.5) * np.exp(-t / 0.0026) * 0.16 * punch
    sig = np.tanh((body * 1.48 + click + click_n) * (1.08 + 0.18 * punch)) * 0.92
    fade = min(360, n)
    sig[-fade:] *= np.linspace(1.0, 0.0, fade)
    return sig


def synth_woodblock(pitch_hz: float = 920.0) -> np.ndarray:
    """Crisp organic wooden marimba-click percussion (signature Apple rhythmic bounce)."""
    n = int(SR * 0.065)
    t = np.arange(n) / SR
    f1 = pitch_hz * (1.0 + 0.08 * np.exp(-t / 0.003))
    ph1 = 2.0 * np.pi * np.cumsum(f1) / SR
    tone = (
        np.sin(ph1) * np.exp(-t / 0.016)
        + 0.34 * np.sin(ph1 * 2.74) * np.exp(-t / 0.007)
        + 0.12 * np.sin(ph1 * 5.40) * np.exp(-t / 0.003)
    )
    attack = dsp.biquad_filter(RNG.standard_normal(n), "bp", 3200.0, q=2.0) * np.exp(-t / 0.0018) * 0.25
    return np.tanh((tone * 0.85 + attack) * 1.15) * (1.0 - np.exp(-t / 0.0004))


def synth_finger_snap() -> np.ndarray:
    """Dry crisp stereo-friendly studio finger snap."""
    n = int(SR * 0.11)
    t = np.arange(n) / SR
    raw = RNG.standard_normal(n)
    env = np.zeros(n)
    for ms, amp, tau in [(0.0, 0.55, 0.004), (6.0, 0.95, 0.015), (14.0, 0.40, 0.025)]:
        dt = t - ms / 1000.0
        m = dt >= 0
        env[m] += amp * np.exp(-dt[m] / tau)
    snap = dsp.biquad_filter(raw * env, "bp", 2400.0, q=1.2)
    air = dsp.biquad_filter(raw * env, "hp", 5200.0, q=0.8) * 0.32
    ping = np.sin(2.0 * np.pi * 1650.0 * t) * np.exp(-t / 0.007) * 0.22
    return np.tanh((snap * 1.3 + air + ping) * 1.1) * 0.72


def synth_rhodes_stab(midis: list[float], dur: float = 0.26, bright: float = 0.85) -> np.ndarray:
    """Silky staccato electric Rhodes / glassy bell-piano chord stab — super clean & expensive."""
    n = int(SR * (dur + 0.14))
    t = np.arange(n) / SR
    out = np.zeros((n, 2))
    amp_env = (1.0 - np.exp(-t / 0.0025)) * np.where(t < dur, np.exp(-t / 0.24), np.exp(-dur / 0.24) * np.exp(-(t - dur) / 0.032))
    tine_env = np.exp(-t / 0.022)

    for idx, m in enumerate(midis):
        f0 = dsp.midi_to_hz(m)
        pan = -0.52 + 1.04 * (idx / max(len(midis) - 1, 1))
        for cents in (-3.5, 3.5):
            f = f0 * (2.0 ** (cents / 1200.0))
            body = (
                np.sin(2.0 * np.pi * f * t)
                + 0.22 * np.sin(2.0 * np.pi * 2.0 * f * t) * np.exp(-t / 0.12)
                + 0.10 * bright * np.sin(2.0 * np.pi * 3.0 * f * t) * np.exp(-t / 0.06)
            )
            tine = 0.14 * bright * np.sin(2.0 * np.pi * 7.0 * f * t) * tine_env
            sig = (body + tine) * amp_env
            angle = (np.clip(pan + cents * 0.03, -1.0, 1.0) + 1.0) * 0.25 * np.pi
            out[:, 0] += sig * math.cos(angle)
            out[:, 1] += sig * math.sin(angle)

    return out / (len(midis) * 1.75)


def synth_kalimba_pluck(midi: float, dur: float = 0.22, bright: float = 1.0) -> np.ndarray:
    """Warm glossy marimba/kalimba pluck — crisp transient, rounded body, zero synth-buzz."""
    n = int(SR * dur)
    t = np.arange(n) / SR
    f0 = dsp.midi_to_hz(midi)
    env = (1.0 - np.exp(-t / 0.0018)) * np.exp(-t / (0.075 + 0.04 * bright))
    body = (
        np.sin(2.0 * np.pi * f0 * t)
        + 0.26 * bright * np.sin(2.0 * np.pi * 2.0 * f0 * t) * np.exp(-t / 0.045)
        + 0.12 * bright * np.sin(2.0 * np.pi * 3.98 * f0 * t) * np.exp(-t / 0.015)
    ) * env
    return body * 0.65


def synth_magnetic_thud() -> np.ndarray:
    """Signature Apple Taptic magnetic lock-in thud + crisp crystalline confirmation ping."""
    n = int(SR * 0.26)
    t = np.arange(n) / SR
    f = 62.0 + 130.0 * np.exp(-t / 0.011)
    ph = 2.0 * np.pi * np.cumsum(f) / SR
    thump = np.sin(ph) * (1.0 - np.exp(-t / 0.001)) * np.exp(-t / 0.055)
    click = np.sin(2.0 * np.pi * 2200.0 * t) * np.exp(-t / 0.004) * 0.35
    chime = (
        np.sin(2.0 * np.pi * dsp.midi_to_hz(84) * t) * np.exp(-t / 0.085) * 0.22
        + np.sin(2.0 * np.pi * dsp.midi_to_hz(91) * t) * np.exp(-t / 0.065) * 0.16
    )
    mono = np.tanh((thump * 1.15 + click + chime) * 1.15)
    out = np.zeros((n, 2))
    out[:, 0] = mono
    out[:, 1] = mono
    return out


def synth_sub_drop_impact() -> np.ndarray:
    """Clean cinematic sub-bass drop impact for Dark Mode Porcelain->Obsidian flip."""
    n = int(SR * 0.65)
    t = np.arange(n) / SR
    f = 38.0 + 95.0 * np.exp(-t / 0.055)
    ph = 2.0 * np.pi * np.cumsum(f) / SR
    env = (1.0 - np.exp(-t / 0.002)) * np.exp(-t / 0.22)
    sub = np.sin(ph) * env
    transient = dsp.biquad_filter(RNG.standard_normal(n), "bp", 2200.0, q=1.0) * np.exp(-t / 0.008) * 0.32
    mono = np.tanh((sub * 1.2 + transient) * 1.1)
    out = np.zeros((n, 2))
    out[:, 0] = mono
    out[:, 1] = mono
    return out


def build_apple_master():
    drums_bus = np.zeros((N, 2), dtype=np.float64)
    bass_bus = np.zeros((N, 2), dtype=np.float64)
    keys_bus = np.zeros((N, 2), dtype=np.float64)
    pad_bus = np.zeros((N, 2), dtype=np.float64)
    sfx_bus = np.zeros((N, 2), dtype=np.float64)
    sc_env = np.ones(N, dtype=np.float64)

    def duck_sidechain(t_sec: float, depth: float = 0.68, release: float = 0.15):
        idx = int(round(t_sec * SR))
        ln = int(SR * (release * 2.5))
        if idx >= N:
            return
        end = min(N, idx + ln)
        t = np.arange(end - idx) / SR
        duck = 1.0 - depth * np.exp(-t / (release * 0.45))
        sc_env[idx:end] = np.minimum(sc_env[idx:end], duck)

    # Modern luminous Apple Keynote progression: Cm9 -> Abmaj9 -> Ebmaj9 -> Bbadd9
    CHORDS = [
        {"root": 36, "stab": [60, 63, 67, 70, 74], "pad": [48, 55, 62, 63, 67], "arp": [72, 74, 75, 79, 82, 79, 75, 74]},
        {"root": 44, "stab": [56, 60, 63, 67, 70], "pad": [44, 51, 58, 60, 67], "arp": [68, 72, 75, 79, 82, 79, 75, 72]},
        {"root": 39, "stab": [58, 62, 63, 67, 74], "pad": [51, 55, 58, 62, 67], "arp": [70, 74, 75, 79, 86, 79, 75, 74]},
        {"root": 46, "stab": [58, 60, 62, 65, 72], "pad": [46, 53, 60, 62, 65], "arp": [70, 72, 74, 77, 84, 77, 74, 72]},
    ]

    kick_soft = synth_apple_kick(punch=0.78, sub_hz=48.0)
    kick_hard = synth_apple_kick(punch=1.18, sub_hz=46.0)
    wood_lo = synth_woodblock(740.0)
    wood_hi = synth_woodblock(1110.0)
    snap = synth_finger_snap()
    clap = dsp.synth_clap(tight=1.28)
    hat_c = dsp.synth_hihat(is_open=False, bright=0.95)
    hat_o = dsp.synth_hihat(is_open=True, bright=0.98)

    # =========================================================================
    # BARS 0..1 (0:00.0 - 0:04.0 | f=0..240): ACT I — MINIMALIST AWAKEN
    # =========================================================================
    add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS[0]["pad"], BAR * 2.05, shimmer=0.38), 0.0, gain=0.38)
    # Crisp heartbeat sub pulses + organic woodblock ticks
    for b in [0, 2, 4, 6]:
        add_stereo(drums_bus, dsp.synth_sub_pulse(48.0, 0.38), b * BEAT, gain=0.62)
        duck_sidechain(b * BEAT, depth=0.35, release=0.18)
    # Tactile Apple woodblock intro cadence on Bar 1
    for off, wb, pan in [(4.0, wood_lo, -0.25), (4.75, wood_hi, 0.25), (5.5, wood_lo, -0.18), (6.0, wood_hi, 0.28), (7.0, snap, 0.0)]:
        add_stereo(drums_bus, wb, off * BEAT, gain=0.34, pan=pan)
    # Mascot blink crystalline chime at f=30 (0.500s) + mascot reveal sparkle at f=120 (2.000s)
    add_stereo(sfx_bus, dsp.sfx_chime([79, 86], spacing=0.045, decay=0.18), 0.500, gain=0.70)
    add_stereo(sfx_bus, dsp.sfx_chime([72, 79, 84], spacing=0.04, decay=0.22), 2.000, gain=0.52)
    # Bright glossy swell right into Porcelain studio reveal (f=240 = 4.000s)
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.42, rising=True), 3.62, gain=0.72)

    # =========================================================================
    # BARS 2..7 (0:04.0 - 0:16.0 | f=240..960): SILK, THINKING, ENGINES, GROKBOTS
    # =========================================================================
    for bar in range(2, 8):
        t_bar = bar * BAR
        ch = CHORDS[(bar - 2) % 4]
        elevated = bar >= 4  # Bar 4+ brings fuller claps & sparkle!

        add_stereo(pad_bus, dsp.synth_pad_chord(ch["pad"], BAR * 1.06, shimmer=0.52), t_bar, gain=0.30)

        for beat in range(4):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_hard if elevated else kick_soft, t_b, gain=0.88 if elevated else 0.78)
            duck_sidechain(t_b, depth=0.66 if elevated else 0.55, release=0.15)

            if beat in (1, 3):
                add_stereo(drums_bus, snap, t_b, gain=0.56, pan=0.08 if beat == 1 else -0.08)
                if elevated:
                    add_stereo(drums_bus, clap, t_b, gain=0.46)

            # Crisp 16th-note air hi-hat pocket with subtle swing
            for sub in range(4):
                swing = 0.009 if sub in (1, 3) else 0.0
                if sub == 2 and beat in (1, 3) and elevated:
                    add_stereo(drums_bus, hat_o, t_b + 0.5 * BEAT, gain=0.30, pan=0.22)
                else:
                    vel = [0.12, 0.09, 0.24, 0.14][sub] * (1.05 if elevated else 0.85)
                    add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT + swing, gain=vel, pan=-0.24 if sub % 2 == 0 else 0.24)

        # Signature Apple Keynote syncopated woodblock polyrhythm!
        for off, is_hi, pan, g in [
            (0.75, False, -0.36, 0.30),
            (1.50, True, 0.34, 0.24),
            (2.75, False, -0.32, 0.30),
            (3.25, True, 0.38, 0.22),
        ]:
            add_stereo(drums_bus, wood_hi if is_hi else wood_lo, t_bar + off * BEAT, gain=g, pan=pan)

        # Groovy muted octave bassline
        r = ch["root"]
        for b_off, note, dur_b in [
            (0.0, r, 0.42), (0.75, r, 0.28), (1.5, r + 12, 0.30),
            (2.0, r, 0.42), (2.75, r + 7, 0.28), (3.5, r + 12, 0.30),
        ]:
            add_stereo(bass_bus, dsp.synth_bass_note(note, dur_b * BEAT, bright=0.72 if elevated else 0.54),
                       t_bar + b_off * BEAT, gain=0.62)

        # Bouncy staccato Rhodes chord stabs (Apple commercial lift!)
        for b_off, dur_s, g in [(0.0, 0.24, 0.56), (0.75, 0.18, 0.36), (1.5, 0.20, 0.44), (2.75, 0.22, 0.42)]:
            add_stereo(keys_bus, synth_rhodes_stab(ch["stab"], dur=dur_s, bright=0.88 if elevated else 0.72),
                       t_bar + b_off * BEAT, gain=g)

        # Sparkling kalimba counter-melody from Bar 4 onward
        if elevated:
            for idx, step in enumerate([0, 3, 6, 8, 10, 14]):
                m = ch["arp"][idx % len(ch["arp"])]
                pan = -0.36 if idx % 2 == 0 else 0.36
                add_stereo(keys_bus, synth_kalimba_pluck(m, dur=0.22, bright=1.05),
                           t_bar + step * 0.25 * BEAT, gain=0.34, pan=pan)

    # =========================================================================
    # BAR 8 (0:16.0 - 0:18.0 | f=960..1080): THE APPLE BREATH -> 0.35s DEAD SILENCE!
    # =========================================================================
    # Beats 1, 2, 3 = 3 stark kinetic word hits (16.0s, 16.5s, 17.0s)
    for idx, t_hit in enumerate([16.0, 16.5, 17.0]):
        add_stereo(drums_bus, kick_hard, t_hit, gain=0.86)
        add_stereo(drums_bus, clap, t_hit, gain=0.66)
        add_stereo(keys_bus, synth_rhodes_stab(CHORDS[idx % 3]["stab"], dur=0.16, bright=1.05), t_hit, gain=0.52)
    # Accelerating crisp woodblock roll into 17.65s
    roll_t = [16.25, 16.75, 17.125, 17.25, 17.375, 17.50, 17.58]
    for i, rt in enumerate(roll_t):
        prog = i / max(len(roll_t) - 1, 1)
        add_stereo(drums_bus, wood_hi if i % 2 else wood_lo, rt, gain=0.22 + 0.34 * prog, pan=math.sin(i * 1.1) * 0.35)
    # Bright crisp air riser ending cleanly at 17.64s (leaving 0.35s razor-sharp silence before 18.00s!)
    add_stereo(sfx_bus, dsp.sfx_whoosh(1.62, rising=True), 16.02, gain=0.78)

    # =========================================================================
    # BARS 9..14 (0:18.0 - 0:30.0 | f=1080..1800): ★ MAIN DROP & DUAL-THEME CLIMAX!
    # =========================================================================
    # Crisp clean drop impact right at 18.000s (Bar 9 Beat 1)
    add_stereo(sfx_bus, synth_sub_drop_impact(), 18.000, gain=0.64)

    for bar in range(9, 15):
        t_bar = bar * BAR
        ch = CHORDS[(bar - 9) % 4]
        is_climax = bar >= 13  # Bar 13 (Dark Flip) & Bar 14 (Dual-Phone Climax)

        add_stereo(pad_bus, dsp.synth_pad_chord(ch["pad"], BAR * 1.06, shimmer=0.88 if is_climax else 0.72),
                   t_bar, gain=0.44 if is_climax else 0.36)

        for beat in range(4):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_hard, t_b, gain=0.96)
            duck_sidechain(t_b, depth=0.76, release=0.15)
            if beat in (1, 3):
                add_stereo(drums_bus, clap, t_b, gain=0.66)
                add_stereo(drums_bus, snap, t_b, gain=0.45)
            for sub in range(4):
                swing = 0.010 if sub in (1, 3) else 0.0
                if sub == 2:
                    add_stereo(drums_bus, hat_o, t_b + 0.5 * BEAT, gain=0.38, pan=0.24 if beat % 2 == 0 else -0.24)
                else:
                    vel = [0.15, 0.13, 0.30, 0.19][sub] * (1.12 if is_climax else 1.0)
                    add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT + swing, gain=vel, pan=-0.26 if sub % 2 == 0 else 0.26)

        # Crisp Apple percussion bounce
        for off, is_hi, pan in [(0.75, False, -0.40), (1.25, True, 0.42), (2.75, False, -0.38), (3.50, True, 0.40)]:
            add_stereo(drums_bus, wood_hi if is_hi else wood_lo, t_bar + off * BEAT, gain=0.30, pan=pan)

        # Driving octave bass
        r = ch["root"]
        for b_off, note, dur_b in [
            (0.0, r, 0.40), (0.5, r + 12, 0.32), (0.75, r, 0.22),
            (1.25, r, 0.36), (1.5, r + 12, 0.32),
            (2.0, r, 0.40), (2.5, r + 7, 0.32), (2.75, r, 0.22),
            (3.25, r + 10, 0.32), (3.5, r + 12, 0.36),
        ]:
            add_stereo(bass_bus, dsp.synth_bass_note(note, dur_b * BEAT, bright=0.92),
                       t_bar + b_off * BEAT, gain=0.70)

        # Rhodes chord rhythm
        for b_off, dur_s, g in [(0.0, 0.26, 0.58), (0.75, 0.20, 0.42), (1.5, 0.22, 0.48), (2.5, 0.22, 0.44), (3.25, 0.18, 0.38)]:
            add_stereo(keys_bus, synth_rhodes_stab(ch["stab"], dur=dur_s, bright=1.0),
                       t_bar + b_off * BEAT, gain=g)

        # Sparkling top hook melody (lifts an octave on Climax Bar 14!)
        steps = [0, 3, 6, 8, 10, 12, 14] if bar % 2 == 1 else [0, 3, 6, 9, 12, 14, 15]
        notes = [0, 2, 4, 3, 2, 1, 3] if bar % 2 == 1 else [4, 3, 2, 4, 3, 2, 0]
        for st, ni in zip(steps, notes):
            m = ch["arp"][ni % len(ch["arp"])] + (12 if bar == 14 and st in (0, 6, 12) else 0)
            pan = -0.38 if st % 4 == 0 else (0.38 if st % 4 == 2 else 0.0)
            add_stereo(keys_bus, dsp.synth_pluck(m, 0.26, brightness=1.06),
                       t_bar + st * 0.25 * BEAT, gain=0.40, pan=pan)

    # =========================================================================
    # BARS 15..16 (0:30.0 - 0:34.0 | f=1800..2040): QUIET LUXURY FINALE & WINK!
    # =========================================================================
    add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS[2]["pad"], BAR * 1.95, shimmer=0.60), 30.0, gain=0.52)
    add_stereo(bass_bus, dsp.synth_bass_note(36, 2.2, bright=0.25), 30.0, gain=0.46)
    # Gentle soft dissolving kick on Bar 15 Beat 1 only
    add_stereo(drums_bus, kick_soft, 30.0, gain=0.56)
    duck_sidechain(30.0, depth=0.42, release=0.22)
    # Delicate descending glass kalimba resolve
    for off, m in [(0.0, 82), (0.5, 79), (1.0, 75), (1.5, 74), (2.0, 72)]:
        add_stereo(keys_bus, synth_kalimba_pluck(m, dur=0.42, bright=0.72), 30.0 + off * BEAT, gain=0.34, pan=(off - 1.0) * 0.2)
    # Signature playful right-eye WINK crystalline chime at EXACT f=1950 (32.500s = Bar 16 Beat 2)!
    add_stereo(sfx_bus, dsp.sfx_chime([84, 91], spacing=0.055, decay=0.36), 32.500, gain=0.80)

    # =========================================================================
    # DIEGETIC TACTILE UI FOLEY — MATHEMATICALLY LOCKED TO EXACT REAL 60FPS FRAMES!
    # =========================================================================
    def f_to_sec(global_frame: float) -> float:
        return global_frame / 60.0

    # Act II (f=240..480, clip 01 offset=30):
    # Dock glides at global 262, 309, 352; Frosted Glass Drawer glides open at global 400!
    add_stereo(sfx_bus, dsp.sfx_ui_click(1350.0, 0.72), f_to_sec(262), gain=0.66, pan=-0.15)
    add_stereo(sfx_bus, dsp.sfx_ui_click(1550.0, 0.72), f_to_sec(309), gain=0.66, pan=0.15)
    add_stereo(sfx_bus, dsp.sfx_ui_click(1750.0, 0.78), f_to_sec(352), gain=0.68, pan=-0.20)
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.32, rising=True), f_to_sec(398), gain=0.62)  # Frosted Glass Drawer sweep!

    # Act III-A (f=510..600, clip 02a offset=40): Tool Timeline springs open at global 527!
    add_stereo(sfx_bus, dsp.sfx_ui_click(1600.0, 0.85), f_to_sec(527), gain=0.74)
    add_stereo(sfx_bus, dsp.sfx_chime([79, 84], spacing=0.035, decay=0.10), f_to_sec(530), gain=0.40)

    # Act III-B (f=600..720, clip 02b offset=140): Engine switches on EXACT beats 630, 661, 692!
    for i, gf in enumerate([630, 661, 692]):
        add_stereo(sfx_bus, dsp.sfx_ui_click(1400.0 + i * 220.0, 0.85), f_to_sec(gf), gain=0.76, pan=-0.2 + i * 0.2)

    # Act IV-A (f=750..870, clip 03a offset=48): 50 Grokbot Zoo morphs on exact beats 752, 782, 812, 842!
    zoo_notes = [72, 75, 79, 84]
    for i, (gf, m) in enumerate(zip([752, 782, 812, 842], zoo_notes)):
        pan = -0.3 + i * 0.2
        add_stereo(sfx_bus, dsp.sfx_ui_click(1500.0 + i * 160.0, 0.65), f_to_sec(gf), gain=0.58, pan=pan)
        add_stereo(sfx_bus, synth_kalimba_pluck(m, dur=0.16, bright=1.18), f_to_sec(gf), gain=0.42, pan=pan)

    # Act IV-B (f=870..960, clip 03b offset=42): Group chat opens at global 896!
    add_stereo(sfx_bus, dsp.sfx_ui_click(1650.0, 0.72), f_to_sec(896), gain=0.64)
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.24, rising=True), f_to_sec(896), gain=0.44)

    # Act V-A (f=1080..1200, MAIN DROP, clip 04a offset=44): Pull-Down Dark Mini-Programs (1086) + Prompt Studio (1192)!
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.42, rising=False), f_to_sec(1086), gain=0.78)
    add_stereo(sfx_bus, dsp.sfx_chime([79, 82, 86], spacing=0.04, decay=0.14), f_to_sec(1110), gain=0.50)
    add_stereo(sfx_bus, dsp.sfx_ui_click(1800.0, 0.85), f_to_sec(1192), gain=0.70)

    # Act V-B (f=1200..1320, clip 04b offset=65): Pull-Down Dark Plugin Vault + Figma (1275) & Notion (1305) toggles!
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.36, rising=False), f_to_sec(1202), gain=0.72)
    for i, (gf, m) in enumerate([(1275, 82), (1305, 86)]):
        add_stereo(sfx_bus, dsp.sfx_ui_click(1750.0 + i * 240.0, 0.90), f_to_sec(gf), gain=0.82, pan=0.25)
        add_stereo(sfx_bus, dsp.sfx_chime([m], spacing=0.02, decay=0.09), f_to_sec(gf), gain=0.48)

    # Act VI (f=1320..1560, clip 05 offset=45): Tibo Drag lift (1358) -> ★ MAGNETIC SNAP (1397) -> Open Drawing (1476)!
    add_stereo(sfx_bus, dsp.sfx_ui_click(1180.0, 0.85), f_to_sec(1358), gain=0.70)
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.40, rising=True), f_to_sec(1366), gain=0.52)
    add_stereo(sfx_bus, synth_magnetic_thud(), f_to_sec(1397), gain=1.05)  # ★ TIBO MAGNETIC LOCK!
    add_stereo(sfx_bus, dsp.sfx_ui_click(1720.0, 0.80), f_to_sec(1476), gain=0.72)

    # Act VII-A (f=1560..1680, clip 06 offset=18): ★ LIVE PORCELAIN -> OBSIDIAN DARK FLIP AT EXACT f=1620 (27.000s)!
    add_stereo(sfx_bus, dsp.sfx_ui_click(2100.0, 1.05), f_to_sec(1620), gain=0.92)
    add_stereo(sfx_bus, synth_sub_drop_impact(), f_to_sec(1620), gain=0.86)  # ★ DRAMATIC DARK-MODE IMPACT!

    # Act VII-B (f=1680..1800): Dual-Phone Climax sweep
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.36, rising=True), f_to_sec(1676), gain=0.58)
    # Transition into Quiet Luxury Finale (f=1800)
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.45, rising=False), f_to_sec(1796), gain=0.58)

    # =========================================================================
    # SIDECHAIN + SPATIAL POLISH + SURGICAL 0.35s DEAD SILENCE + BROADCAST MASTERING
    # =========================================================================
    bass_bus *= sc_env[:, None]
    pad_bus *= (0.42 + 0.58 * sc_env)[:, None]
    keys_bus *= (0.50 + 0.50 * sc_env)[:, None]

    delay_wet = dsp.apply_pingpong_delay(keys_bus, delay_sec=BEAT * 0.75, feedback=0.30, wet=0.26)
    reverb_send = keys_bus * 0.48 + pad_bus * 0.42 + sfx_bus * 0.30 + drums_bus * 0.12
    reverb_wet = dsp.apply_stereo_reverb(reverb_send, wet=0.22, decay=1.25)

    master = drums_bus + bass_bus + keys_bus + pad_bus + sfx_bus + delay_wet + reverb_wet

    # Surgical 0.35s dead silence at 17.65s..17.99s (right before Main Drop at 18.000s!)
    sil_start = int(round(17.64 * SR))
    sil_end = int(round(17.992 * SR))
    fade_in_sil = int(0.012 * SR)
    master[sil_start - fade_in_sil : sil_start, :] *= np.linspace(1.0, 0.0, fade_in_sil)[:, None]
    master[sil_start:sil_end, :] = 0.0

    # Clean sub high-pass (28 Hz) + silky air sheen + warm soft-clip mastering
    master = dsp.biquad_filter(master, "hp", 28.0, q=0.707)
    rms = np.sqrt(np.mean(master ** 2))
    target_rms = 0.21
    master *= target_rms / max(rms, 1e-6)
    master = np.tanh(master * 1.12) / np.tanh(1.12)

    # Peak normalize to -0.8 dBFS (0.912)
    peak = np.max(np.abs(master))
    if peak > 0:
        master *= 0.912 / peak

    # Clean velvety fade-out on final 0.55s
    fade_n = int(0.55 * SR)
    master[-fade_n:, :] *= (np.linspace(1.0, 0.0, fade_n) ** 1.6)[:, None]

    # Write 16-bit 48kHz stereo PCM WAV
    OUT_WAV.parent.mkdir(parents=True, exist_ok=True)
    pcm = np.clip(master * 32767.0, -32768, 32767).astype("<i2")
    with wave.open(str(OUT_WAV), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(SR)
        wf.writeframes(pcm.tobytes())

    final_rms_db = 20.0 * math.log10(max(float(np.sqrt(np.mean(master ** 2))), 1e-9))
    final_peak_db = 20.0 * math.log10(max(float(np.max(np.abs(master))), 1e-9))
    sil_rms = float(np.sqrt(np.mean(master[sil_start + 100 : sil_end - 100] ** 2)))
    print(f"Mastered {OUT_WAV} ({DURATION:.3f}s @ {BPM:.0f} BPM, 48kHz stereo)")
    print(f"  Peak: {final_peak_db:.2f} dBFS | Integrated RMS: {final_rms_db:.2f} dBFS | Pre-Drop Silence RMS: {sil_rms:.6f}")


if __name__ == "__main__":
    build_apple_master()
