#!/usr/bin/env python3
"""Studio-grade 128 BPM Pure Instrumental + Real-Gesture Diegetic UI Foley Synthesizer
specifically time-locked to the exact real Pixel 7 recordings in MiloPromoReal34 (3:4, 45.0s).
"""

import json
import math
import sys
import wave
from pathlib import Path
import numpy as np

# Reuse all warm analog DSP synth & mastering primitives from generate_audio.py
sys.path.insert(0, str(Path(__file__).resolve().parent))
import generate_audio as dsp

SR = dsp.SR
BPM = dsp.BPM
BEAT = dsp.BEAT
BAR = dsp.BAR
N = dsp.N
OUT_WAV = Path(__file__).resolve().parents[1] / "public" / "milo_promo_real34.wav"


def build_real34_master():
    drums_bus = np.zeros((N, 2), dtype=np.float64)
    bass_bus = np.zeros((N, 2), dtype=np.float64)
    synth_bus = np.zeros((N, 2), dtype=np.float64)
    pad_bus = np.zeros((N, 2), dtype=np.float64)
    sfx_bus = np.zeros((N, 2), dtype=np.float64)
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

    CHORDS = [
        {"root": 41, "pad": [53, 56, 60, 63, 67], "arp": [65, 68, 72, 75, 79, 75, 72, 68]},  # Fm9
        {"root": 37, "pad": [49, 53, 56, 60, 63], "arp": [61, 65, 68, 72, 75, 72, 68, 65]},  # Dbmaj9
        {"root": 39, "pad": [51, 55, 58, 65, 67], "arp": [63, 67, 70, 77, 79, 77, 70, 67]},  # Ebadd9
        {"root": 36, "pad": [48, 55, 58, 63, 67], "arp": [60, 67, 70, 75, 79, 75, 70, 67]},  # Cm7
    ]

    kick_soft = dsp.synth_kick(punch=0.74)
    kick_hard = dsp.synth_kick(punch=1.20)
    hat_c = dsp.synth_hihat(is_open=False, bright=1.0)
    hat_soft = dsp.synth_hihat(is_open=False, bright=0.72)
    hat_o = dsp.synth_hihat(is_open=True, bright=1.0)
    clap_std = dsp.synth_clap(tight=1.0)
    clap_tight = dsp.synth_clap(tight=1.45)
    rim_lo = dsp.synth_rim_click(680.0)
    rim_hi = dsp.synth_rim_click(1020.0)

    # -------------------------------------------------------------------------
    # Bars 0..1 (0:00.0 - 0:03.75): Obsidian Mascot Intro
    # -------------------------------------------------------------------------
    dsp.add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS[0]["pad"], BAR * 2.1, shimmer=0.40), 0.0, gain=0.42)
    for b in [0, 2, 4, 6]:
        dsp.add_stereo(drums_bus, dsp.synth_sub_pulse(43.65), b * BEAT, gain=0.70)
        trigger_sidechain(b * BEAT, depth=0.38, release=0.20)

    # -------------------------------------------------------------------------
    # Bars 2..7 (0:03.75 - 0:15.00): Driving Build — Engines/Perms + 50 Grokbot Zoo
    # -------------------------------------------------------------------------
    for bar in range(2, 8):
        t_bar = bar * BAR
        ch = CHORDS[bar % 4]
        heavy = bar >= 5
        dsp.add_stereo(pad_bus, dsp.synth_pad_chord(ch["pad"], BAR * 1.08, shimmer=0.58), t_bar, gain=0.38)
        for beat in range(4):
            t_b = t_bar + beat * BEAT
            dsp.add_stereo(drums_bus, kick_hard if heavy else kick_soft, t_b, gain=0.88 if heavy else 0.72)
            trigger_sidechain(t_b, depth=0.64 if heavy else 0.52, release=0.15)
            if beat in (1, 3) and bar >= 3:
                dsp.add_stereo(drums_bus, clap_tight, t_b, gain=0.54 if heavy else 0.38)
            for sub in range(4):
                swing = 0.011 if sub in (1, 3) else 0.0
                vel = [0.14, 0.11, 0.28, 0.13][sub] * (1.05 if heavy else 0.8)
                h = hat_o if (sub == 2 and beat in (1, 3) and heavy) else hat_c
                dsp.add_stereo(drums_bus, h, t_b + sub * 0.25 * BEAT + swing, gain=vel, pan=-0.22 if sub % 2 == 0 else 0.22)
            if beat in (0, 2):
                dsp.add_stereo(drums_bus, rim_lo, t_b + 0.75 * BEAT, gain=0.22, pan=-0.35)

        root = ch["root"]
        for b_off, note, dur_b in [(0.0, root, 0.45), (0.75, root, 0.35), (1.5, root + 12, 0.35),
                                   (2.0, root, 0.45), (2.75, root, 0.35), (3.5, root + 7, 0.32)]:
            dsp.add_stereo(bass_bus, dsp.synth_bass_note(note, dur_b * BEAT, bright=0.78 if heavy else 0.52),
                           t_bar + b_off * BEAT, gain=0.64)

        for i in range(8):
            m = ch["arp"][i % len(ch["arp"])]
            vel = (0.34 if i % 2 == 0 else 0.22) * (0.78 + 0.06 * (bar - 2))
            dsp.add_stereo(synth_bus, dsp.synth_pluck(m, 0.26, brightness=0.85),
                           t_bar + i * 0.5 * BEAT, gain=vel, pan=-0.32 if i % 2 == 0 else 0.32)

    # -------------------------------------------------------------------------
    # Bars 8..11 (0:15.00 - 0:22.50): Tibo Drag Spotlight -> Pre-Drop Riser -> 0.43s SILENCE!
    # -------------------------------------------------------------------------
    dsp.add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS[0]["pad"], BAR * 2.0, shimmer=0.40), 8 * BAR, gain=0.46)
    dsp.add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS[1]["pad"], BAR * 1.72, shimmer=0.60), 10 * BAR, gain=0.48)
    dsp.add_stereo(bass_bus, dsp.synth_bass_note(41, BAR * 1.9, bright=0.28), 8 * BAR, gain=0.56)
    dsp.add_stereo(bass_bus, dsp.synth_bass_note(37, BAR * 1.68, bright=0.34), 10 * BAR, gain=0.56)

    for b in range(8):
        t_tick = 8 * BAR + b * BEAT
        dsp.add_stereo(drums_bus, rim_lo if b % 2 == 0 else rim_hi, t_tick, gain=0.24, pan=-0.28 if b % 2 == 0 else 0.28)
        if b % 2 == 0:
            dsp.add_stereo(drums_bus, dsp.synth_sub_pulse(43.65, 0.36), t_tick, gain=0.55)

    # Accelerating riser & snare roll across Bars 10..11.75 leading right to 0.43s silence gap
    dsp.add_stereo(sfx_bus, dsp.sfx_riser(3.25), 10 * BAR, gain=0.82)
    roll_times = (
        [10 * BAR + i * 0.5 * BEAT for i in range(8)]
        + [11 * BAR + i * 0.25 * BEAT for i in range(8)]
        + [11 * BAR + 2.0 * BEAT + i * 0.125 * BEAT for i in range(8)]
    )
    for idx, rt in enumerate(roll_times):
        prog = idx / max(len(roll_times) - 1, 1)
        dsp.add_stereo(drums_bus, clap_tight, rt, gain=0.14 + 0.42 * (prog ** 1.3), pan=math.sin(idx * 0.9) * 0.3)
        dsp.add_stereo(drums_bus, rim_hi, rt, gain=0.15 + 0.28 * prog, pan=-math.sin(idx * 0.9) * 0.3)

    # -------------------------------------------------------------------------
    # Bars 12..20 (0:22.50 - 0:39.375): MAIN DROP! Mini-Programs -> Plugins -> Dark Theme Flip!
    # -------------------------------------------------------------------------
    for bar in range(12, 21):
        t_bar = bar * BAR
        ch = CHORDS[bar % 4]
        is_dark_climax = bar >= 18
        dsp.add_stereo(pad_bus, dsp.synth_pad_chord(ch["pad"], BAR * 1.06, shimmer=0.88), t_bar, gain=0.45 if not is_dark_climax else 0.50)

        for beat in range(4):
            t_b = t_bar + beat * BEAT
            dsp.add_stereo(drums_bus, kick_hard, t_b, gain=0.96)
            trigger_sidechain(t_b, depth=0.78, release=0.155)
            if beat in (1, 3):
                dsp.add_stereo(drums_bus, clap_std, t_b, gain=0.68)
            for sub in range(4):
                swing = 0.012 if sub in (1, 3) else 0.0
                if sub == 2:
                    dsp.add_stereo(drums_bus, hat_o, t_b + 0.5 * BEAT, gain=0.40, pan=0.22 if beat % 2 == 0 else -0.22)
                else:
                    vel = [0.16, 0.15, 0.32, 0.22][sub] * (1.12 if is_dark_climax else 1.0)
                    dsp.add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT + swing, gain=vel, pan=-0.26 if sub % 2 == 0 else 0.26)
            dsp.add_stereo(drums_bus, rim_lo, t_b + 0.75 * BEAT, gain=0.28, pan=-0.42)
            if beat in (1, 3):
                dsp.add_stereo(drums_bus, rim_hi, t_b + 0.25 * BEAT, gain=0.22, pan=0.45)

        r = ch["root"]
        for b_off, note, dur_b in [
            (0.0, r, 0.42), (0.5, r + 12, 0.35), (0.75, r, 0.22),
            (1.25, r, 0.38), (1.5, r + 12, 0.35),
            (2.0, r, 0.42), (2.5, r + 7, 0.35), (2.75, r, 0.22),
            (3.25, r + 10, 0.35), (3.5, r + 12, 0.38),
        ]:
            dsp.add_stereo(bass_bus, dsp.synth_bass_note(note, dur_b * BEAT, bright=0.95),
                           t_bar + b_off * BEAT, gain=0.72)

        hook_steps = [0, 3, 6, 8, 10, 12, 14] if bar % 2 == 0 else [0, 3, 6, 9, 12, 14, 15]
        hook_notes = [0, 2, 4, 3, 2, 1, 3] if bar % 2 == 0 else [4, 3, 2, 4, 3, 2, 0]
        for st, ni in zip(hook_steps, hook_notes):
            m = ch["arp"][ni % len(ch["arp"])] + (12 if is_dark_climax and st in (0, 6, 12) else 0)
            pan = -0.38 if st % 4 == 0 else (0.38 if st % 4 == 2 else 0.0)
            dsp.add_stereo(synth_bus, dsp.synth_pluck(m, 0.30, brightness=1.08),
                           t_bar + st * 0.25 * BEAT, gain=0.46, pan=pan)

    # -------------------------------------------------------------------------
    # Bars 21..23 (0:39.375 - 0:45.000): Quiet Luxury Outro & Resolve
    # -------------------------------------------------------------------------
    dsp.add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS[0]["pad"], BAR * 3.0, shimmer=0.55), 21 * BAR, gain=0.54)
    dsp.add_stereo(bass_bus, dsp.synth_bass_note(41, BAR * 1.8, bright=0.25), 21 * BAR, gain=0.50)
    for beat in range(4):
        t_b = 21 * BAR + beat * BEAT
        dsp.add_stereo(drums_bus, kick_soft, t_b, gain=0.58 * (0.68 ** beat))
        trigger_sidechain(t_b, depth=0.40 * (0.68 ** beat), release=0.20)
    for b_off, m in [(0.0, 79), (0.5, 75), (1.0, 72), (1.5, 68), (2.0, 65), (3.0, 72), (4.0, 65)]:
        dsp.add_stereo(synth_bus, dsp.synth_pluck(m, 0.58, brightness=0.55), 21 * BAR + b_off * BEAT, gain=0.34)

    # -------------------------------------------------------------------------
    # DIEGETIC UI FOLEY LOCKED TO EXACT REAL PIXEL 7 RECORDED GESTURES!
    # -------------------------------------------------------------------------
    # 1. Intro mascot blink chime (Bar 2 Beat 1 = 1.875s)
    dsp.add_stereo(sfx_bus, dsp.sfx_chime([77, 84], spacing=0.04, decay=0.20), 1 * BAR, gain=0.72)
    # 2. Phone sweep in (Bar 3 Beat 1 = 3.750s)
    dsp.add_stereo(sfx_bus, dsp.sfx_whoosh(0.34, rising=True), 2 * BAR - 0.08, gain=0.70)

    # 3. Real Clip 02 (starts 3.75s, rate=0.86): crisp clicks on every real permission/engine tap!
    c02_taps = [0.457, 1.048, 1.513, 1.988, 2.488, 3.088, 3.699, 4.301]
    for i, ev_t in enumerate(c02_taps):
        t_hit = 3.75 + ev_t / 0.86
        dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1050.0 + i * 120.0, 0.85), t_hit, gain=0.76, pan=-0.3 + 0.08 * i)

    # 4. Real Clip 03 (starts 9.375s, rate=1.04): ascending glass marimba ticks on every real Grokbot tap!
    c03_taps = [0.456, 0.923, 1.403, 1.870, 2.340, 2.805, 3.274, 3.740, 4.163, 4.588]
    zoo_notes = [65, 68, 70, 72, 75, 77, 80, 82, 84, 87]
    for i, (ev_t, m) in enumerate(zip(c03_taps, zoo_notes)):
        t_hit = 9.375 + ev_t / 1.04
        dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1350.0 + i * 75.0, 0.55), t_hit, gain=0.56, pan=math.sin(i * 0.8) * 0.4)
        dsp.add_stereo(sfx_bus, dsp.synth_pluck(m, 0.14, brightness=1.18), t_hit, gain=0.34, pan=math.sin(i * 0.8) * 0.4)

    # 5. Real Clip 06 Tibo Drag-to-Dock (starts 15.000s, rate=1.05):
    dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1100.0, 0.9), 15.0 + 0.954 / 1.05, gain=0.72)  # Long-press lift
    dsp.add_stereo(sfx_bus, dsp.sfx_whoosh(0.45, rising=True), 15.0 + 1.45 / 1.05, gain=0.52)
    dsp.add_stereo(sfx_bus, dsp.sfx_magnetic_snap(), 15.0 + 2.172 / 1.05, gain=1.02)         # ★ TIBO DOCK SNAP!
    dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1650.0, 0.85), 15.0 + 3.476 / 1.05, gain=0.68)  # Open pinned Drawing

    # 6. Real Clip 04 Bot + Pull-Down Mini-Programs (starts 22.500s MAIN DROP, rate=1.15):
    dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1350.0, 0.7), 22.5 + 1.06 / 1.15, gain=0.55)    # Contacts tab
    dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1500.0, 0.7), 22.5 + 2.057 / 1.15, gain=0.55)   # Messages tab
    dsp.add_stereo(sfx_bus, dsp.sfx_whoosh(0.42, rising=False), 22.5 + 2.76 / 1.15, gain=0.78)  # ★ Pull-down Mini-Programs!
    dsp.add_stereo(sfx_bus, dsp.sfx_chime([77, 82, 84], spacing=0.045, decay=0.14), 22.5 + 3.20 / 1.15, gain=0.58)
    dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1750.0, 0.9), 22.5 + 4.792 / 1.15, gain=0.76)   # ★ Open Prompt Studio Sheet!
    dsp.add_stereo(sfx_bus, dsp.sfx_whoosh(0.26, rising=True), 22.5 + 4.792 / 1.15, gain=0.55)

    # 7. Real Clip 05 Panel + Pull-Down Plugins Vault (starts 28.125s, rate=1.02):
    dsp.add_stereo(sfx_bus, dsp.sfx_whoosh(0.44, rising=False), 28.125 + 1.115 / 1.02, gain=0.78)  # ★ Pull-down Plugins!
    for i, (ev_t, m) in enumerate([(2.649, 80), (3.379, 84), (4.090, 89)]):
        t_sw = 28.125 + ev_t / 1.02
        dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1650.0 + i * 220.0, 0.9), t_sw, gain=0.82, pan=0.25)
        dsp.add_stereo(sfx_bus, dsp.sfx_chime([m], spacing=0.02, decay=0.09), t_sw, gain=0.48)
    dsp.add_stereo(sfx_bus, dsp.sfx_whoosh(0.28, rising=True), 28.125 + 4.901 / 1.02, gain=0.56)

    # 8. Real Clip 07 Porcelain -> Obsidian Live Flip + Dark Mini-Programs (starts 33.750s, rate=1.02):
    t_dark_flip = 33.75 + 0.917 / 1.02  # ~34.65s!
    dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1980.0, 1.1), t_dark_flip, gain=0.92)
    dsp.add_stereo(sfx_bus, dsp.sfx_sub_impact(), t_dark_flip, gain=0.68)  # ★ Dramatic Dark-Mode Flip!
    dsp.add_stereo(sfx_bus, dsp.sfx_ui_click(1450.0, 0.7), 33.75 + 1.921 / 1.02, gain=0.55)
    dsp.add_stereo(sfx_bus, dsp.sfx_whoosh(0.38, rising=False), 33.75 + 2.821 / 1.02, gain=0.72)  # Dark Mini-Programs!

    # 9. Outro sweep & Final Mascot Wink Chime (43.125s = Bar 24 Beat 1)
    dsp.add_stereo(sfx_bus, dsp.sfx_whoosh(0.55, rising=False), 21 * BAR, gain=0.68)
    dsp.add_stereo(sfx_bus, dsp.sfx_chime([84, 89], spacing=0.055, decay=0.45), 23 * BAR, gain=0.82)

    # -------------------------------------------------------------------------
    # Sidechain + Spatial FX + Surgical 0.43s Silence Gate + Broadcast Mastering
    # -------------------------------------------------------------------------
    bass_bus *= sc_env[:, None]
    pad_bus *= (0.38 + 0.62 * sc_env)[:, None]
    synth_bus *= (0.48 + 0.52 * sc_env)[:, None]

    delay_wet = dsp.apply_pingpong_delay(synth_bus, delay_sec=BEAT * 0.75, feedback=0.35, wet=0.32)
    reverb_send = synth_bus * 0.55 + pad_bus * 0.45 + sfx_bus * 0.35 + drums_bus * 0.14
    reverb_wet = dsp.apply_stereo_reverb(reverb_send, wet=0.25, decay=1.40)

    master = drums_bus + bass_bus + synth_bus + pad_bus + sfx_bus + delay_wet + reverb_wet

    # Surgical 0.43s dead silence gap right before Bar 13 Main Drop!
    t_sil = 11 * BAR + 3 * BEAT   # 22.03125s
    t_drop = 12 * BAR             # 22.50000s
    g_start = int(round(t_sil * SR))
    g_end = int(round((t_drop - 0.024) * SR))
    fd, fu = int(0.012 * SR), int(0.006 * SR)
    master[g_start : g_start + fd, :] *= np.linspace(1.0, 0.0, fd)[:, None]
    master[g_start + fd : g_end - fu, :] = 0.0
    master[g_end - fu : g_end, :] *= np.linspace(0.0, 1.0, fu)[:, None]

    # Razor-sharp Main Drop Click + Sub Impact right at 22.500s!
    drop_hit = np.zeros((N, 2), dtype=np.float64)
    dsp.add_stereo(drop_hit, dsp.sfx_ui_click(1780.0, weight=1.35), t_drop - 0.018, gain=1.05)
    dsp.add_stereo(drop_hit, dsp.sfx_sub_impact(), t_drop, gain=0.95)
    master += drop_hit

    # Mono-tight sub (<120Hz) + gentle stereo widening on mids/highs
    low = dsp.biquad_filter(master, "lp", 120.0, 0.707)
    hi = master - low
    low_m = 0.5 * (low[:, 0] + low[:, 1])
    mid = 0.5 * (hi[:, 0] + hi[:, 1])
    side = 0.5 * (hi[:, 0] - hi[:, 1]) * 1.14
    master[:, 0] = low_m + mid + side
    master[:, 1] = low_m + mid - side

    fi, fo = int(0.015 * SR), int(0.65 * SR)
    master[:fi, :] *= np.linspace(0.0, 1.0, fi)[:, None]
    master[-fo:, :] *= np.linspace(1.0, 0.0, fo)[:, None]

    drop_slice = master[int(12 * BAR * SR) : int(20 * BAR * SR), :]
    drop_rms = float(np.sqrt(np.mean(drop_slice ** 2)) + 1e-12)
    master *= (10.0 ** (-12.5 / 20.0)) / drop_rms
    master = 0.912 * np.tanh(master / 0.912)

    OUT_WAV.parent.mkdir(parents=True, exist_ok=True)
    pcm = np.clip(np.round(master * 32767.0), -32768, 32767).astype(np.int16)
    with wave.open(str(OUT_WAV), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(SR)
        wf.writeframes(pcm.tobytes())

    peak_db = 20.0 * math.log10(float(np.max(np.abs(master))) + 1e-12)
    print(f"Mastered {OUT_WAV} ({dsp.DURATION:.3f}s, 48kHz stereo, peak={peak_db:.2f} dBFS)")


if __name__ == "__main__":
    build_real34_master()
