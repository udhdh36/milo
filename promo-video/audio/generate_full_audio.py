#!/usr/bin/env python3
"""Studio-Grade 60.000s (30 Bars @ 120.0 BPM = 3600 frames) Flagship Apple Keynote
Percussive Electronic Soundtrack & Frame-Locked UI Foley for MiloPromoFull34.
"""

import json
import math
import sys
import wave
from pathlib import Path
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import generate_audio as dsp
import generate_apple_audio as ap

SR = 48000
BPM = 120.0
BEAT = 60.0 / BPM          # 0.500 s exact (30f)
BAR = 4.0 * BEAT           # 2.000 s exact (120f)
NUM_BARS = 30
DURATION = NUM_BARS * BAR  # 60.000 s exact (3600f)
N = int(round(DURATION * SR))

OUT_WAV = Path(__file__).resolve().parents[1] / "public" / "milo_full_master.wav"
CUES_JSON = Path(__file__).resolve().parent / "full_foley_cues.json"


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


def build_full_master():
    drums_bus = np.zeros((N, 2), dtype=np.float64)
    bass_bus = np.zeros((N, 2), dtype=np.float64)
    keys_bus = np.zeros((N, 2), dtype=np.float64)
    pad_bus = np.zeros((N, 2), dtype=np.float64)
    sfx_bus = np.zeros((N, 2), dtype=np.float64)
    sc_env = np.ones(N, dtype=np.float64)

    def duck_sc(t_sec: float, depth: float = 0.68, release: float = 0.15):
        idx = int(round(t_sec * SR))
        ln = int(SR * (release * 2.5))
        if idx >= N:
            return
        end = min(N, idx + ln)
        t = np.arange(end - idx) / SR
        duck = 1.0 - depth * np.exp(-t / (release * 0.45))
        sc_env[idx:end] = np.minimum(sc_env[idx:end], duck)

    CHORDS = [
        {"root": 36, "stab": [60, 63, 67, 70, 74], "pad": [48, 55, 62, 63, 67], "arp": [72, 74, 75, 79, 82, 79, 75, 74]},  # Cm9
        {"root": 44, "stab": [56, 60, 63, 67, 70], "pad": [44, 51, 58, 60, 67], "arp": [68, 72, 75, 79, 82, 79, 75, 72]},  # Abmaj9
        {"root": 39, "stab": [58, 62, 63, 67, 74], "pad": [51, 55, 58, 62, 67], "arp": [70, 74, 75, 79, 86, 79, 75, 74]},  # Ebmaj9
        {"root": 46, "stab": [58, 60, 62, 65, 72], "pad": [46, 53, 60, 62, 65], "arp": [70, 72, 74, 77, 84, 77, 74, 72]},  # Bbadd9
    ]

    kick_soft = ap.synth_apple_kick(punch=0.80, sub_hz=48.0)
    kick_hard = ap.synth_apple_kick(punch=1.18, sub_hz=46.0)
    wood_lo = ap.synth_woodblock(740.0)
    wood_hi = ap.synth_woodblock(1110.0)
    snap = ap.synth_finger_snap()
    clap = dsp.synth_clap(tight=1.28)
    hat_c = dsp.synth_hihat(is_open=False, bright=0.95)
    hat_o = dsp.synth_hihat(is_open=True, bright=0.98)

    # =========================================================================
    # BAR 0 Beats 1-2 (0:00.0 - 0:01.0 | f=0..60): 1.0s INSTANT APPLE LOGO HOOK
    # =========================================================================
    add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS[0]["pad"], 1.4, shimmer=0.45), 0.0, gain=0.40)
    add_stereo(drums_bus, dsp.synth_sub_pulse(48.0, 0.34), 0.0, gain=0.72)
    add_stereo(sfx_bus, dsp.sfx_chime([79, 86], spacing=0.04, decay=0.16), 0.22, gain=0.72)  # Fast blink chime
    add_stereo(drums_bus, snap, 0.50, gain=0.58)
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.38, rising=True), 0.64, gain=0.76)

    # Bar 0 Beats 3-4 (1.0s..2.0s): Groove drops IMMEDIATELY at 1.000s!
    for beat in (2, 3):
        t_b = beat * BEAT
        add_stereo(drums_bus, kick_soft, t_b, gain=0.82)
        duck_sc(t_b, depth=0.56, release=0.14)
        if beat == 3:
            add_stereo(drums_bus, snap, t_b, gain=0.56)
        for sub in range(4):
            vel = [0.12, 0.09, 0.22, 0.13][sub]
            add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT, gain=vel, pan=-0.22 if sub % 2 == 0 else 0.22)
    add_stereo(keys_bus, ap.synth_rhodes_stab(CHORDS[0]["stab"], dur=0.24, bright=0.84), 1.0, gain=0.56)
    add_stereo(keys_bus, ap.synth_rhodes_stab(CHORDS[0]["stab"], dur=0.18, bright=0.80), 1.75, gain=0.42)
    add_stereo(bass_bus, dsp.synth_bass_note(36, 0.42 * BEAT, bright=0.60), 1.0, gain=0.62)
    add_stereo(bass_bus, dsp.synth_bass_note(48, 0.30 * BEAT, bright=0.60), 1.75, gain=0.58)

    # =========================================================================
    # BARS 1..16 (0:02.0 - 0:34.0): DRIVING GROOVE -> AI CORE -> 7 COLORS & 50 BOTS
    # =========================================================================
    for bar in range(1, 17):
        t_bar = bar * BAR
        ch = CHORDS[bar % 4]
        tier = 0 if bar < 5 else (1 if bar < 12 else 2)  # Progressive energy lift across acts!

        add_stereo(pad_bus, dsp.synth_pad_chord(ch["pad"], BAR * 1.06, shimmer=0.48 + 0.12 * tier),
                   t_bar, gain=0.28 + 0.05 * tier)

        for beat in range(4):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_hard if tier >= 1 else kick_soft, t_b, gain=0.80 + 0.05 * tier)
            duck_sc(t_b, depth=0.58 + 0.07 * tier, release=0.15)
            if beat in (1, 3):
                add_stereo(drums_bus, snap, t_b, gain=0.56, pan=0.08 if beat == 1 else -0.08)
                if tier >= 1:
                    add_stereo(drums_bus, clap, t_b, gain=0.44 + 0.08 * (tier - 1))
            for sub in range(4):
                swing = 0.009 if sub in (1, 3) else 0.0
                if sub == 2 and beat in (1, 3) and tier >= 1:
                    add_stereo(drums_bus, hat_o, t_b + 0.5 * BEAT, gain=0.28 + 0.05 * (tier - 1), pan=0.22)
                else:
                    vel = [0.12, 0.09, 0.24, 0.14][sub] * (0.88 + 0.10 * tier)
                    add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT + swing, gain=vel,
                               pan=-0.24 if sub % 2 == 0 else 0.24)

        # Signature Apple Keynote syncopated woodblock bounce
        for off, is_hi, pan, g in [
            (0.75, False, -0.36, 0.28),
            (1.50, True, 0.34, 0.22),
            (2.75, False, -0.32, 0.28),
            (3.25, True, 0.38, 0.22),
        ]:
            add_stereo(drums_bus, wood_hi if is_hi else wood_lo, t_bar + off * BEAT, gain=g, pan=pan)

        # Groovy muted octave bassline
        r = ch["root"]
        for b_off, note, dur_b in [
            (0.0, r, 0.42), (0.75, r, 0.28), (1.5, r + 12, 0.30),
            (2.0, r, 0.42), (2.75, r + 7, 0.28), (3.5, r + 12, 0.30),
        ]:
            add_stereo(bass_bus, dsp.synth_bass_note(note, dur_b * BEAT, bright=0.56 + 0.14 * tier),
                       t_bar + b_off * BEAT, gain=0.62)

        # Crisp staccato Rhodes chord stabs
        for b_off, dur_s, g in [(0.0, 0.24, 0.54), (0.75, 0.18, 0.36), (1.5, 0.20, 0.44), (2.75, 0.22, 0.42)]:
            add_stereo(keys_bus, ap.synth_rhodes_stab(ch["stab"], dur=dur_s, bright=0.78 + 0.12 * tier),
                       t_bar + b_off * BEAT, gain=g)

        # Sparkling kalimba counter-melody from Bar 5 onward
        if tier >= 1:
            steps = [0, 3, 6, 8, 10, 14] if tier == 1 else [0, 2, 4, 6, 9, 12, 14]
            for idx, step in enumerate(steps):
                m = ch["arp"][idx % len(ch["arp"])] + (12 if tier == 2 and idx % 3 == 0 else 0)
                pan = -0.36 if idx % 2 == 0 else 0.36
                add_stereo(keys_bus, ap.synth_kalimba_pluck(m, dur=0.20, bright=1.05),
                           t_bar + step * 0.25 * BEAT, gain=0.32, pan=pan)

    # =========================================================================
    # BAR 17 (0:34.0 - 0:36.0 | f=2040..2160): THE APPLE BREATH -> 0.35s DEAD SILENCE!
    # =========================================================================
    for idx, t_hit in enumerate([34.0, 34.5, 35.0]):
        add_stereo(drums_bus, kick_hard, t_hit, gain=0.88)
        add_stereo(drums_bus, clap, t_hit, gain=0.68)
        add_stereo(keys_bus, ap.synth_rhodes_stab(CHORDS[idx % 3]["stab"], dur=0.16, bright=1.08), t_hit, gain=0.54)
    roll_t = [34.25, 34.75, 35.125, 35.25, 35.375, 35.50, 35.58]
    for i, rt in enumerate(roll_t):
        prog = i / max(len(roll_t) - 1, 1)
        add_stereo(drums_bus, wood_hi if i % 2 else wood_lo, rt, gain=0.22 + 0.36 * prog, pan=math.sin(i * 1.1) * 0.35)
    add_stereo(sfx_bus, dsp.sfx_whoosh(1.60, rising=True), 34.02, gain=0.80)

    # =========================================================================
    # BARS 18..27 (0:36.0 - 0:56.0): ★ MAIN DROP -> BOT TEAM -> PULL-DOWNS -> TIBO -> DUAL CLIMAX!
    # =========================================================================
    add_stereo(sfx_bus, ap.synth_sub_drop_impact(), 36.000, gain=0.68)

    for bar in range(18, 28):
        t_bar = bar * BAR
        ch = CHORDS[(bar - 18) % 4]
        is_super_climax = bar >= 25  # Tibo + Dark Flip + Dual Phone Climax!

        add_stereo(pad_bus, dsp.synth_pad_chord(ch["pad"], BAR * 1.06, shimmer=0.90 if is_super_climax else 0.72),
                   t_bar, gain=0.44 if is_super_climax else 0.36)

        for beat in range(4):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_hard, t_b, gain=0.96)
            duck_sc(t_b, depth=0.76, release=0.15)
            if beat in (1, 3):
                add_stereo(drums_bus, clap, t_b, gain=0.66)
                add_stereo(drums_bus, snap, t_b, gain=0.45)
            for sub in range(4):
                swing = 0.010 if sub in (1, 3) else 0.0
                if sub == 2:
                    add_stereo(drums_bus, hat_o, t_b + 0.5 * BEAT, gain=0.38, pan=0.24 if beat % 2 == 0 else -0.24)
                else:
                    vel = [0.15, 0.13, 0.30, 0.19][sub] * (1.12 if is_super_climax else 1.0)
                    add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT + swing, gain=vel,
                               pan=-0.26 if sub % 2 == 0 else 0.26)

        for off, is_hi, pan in [(0.75, False, -0.40), (1.25, True, 0.42), (2.75, False, -0.38), (3.50, True, 0.40)]:
            add_stereo(drums_bus, wood_hi if is_hi else wood_lo, t_bar + off * BEAT, gain=0.30, pan=pan)

        r = ch["root"]
        for b_off, note, dur_b in [
            (0.0, r, 0.40), (0.5, r + 12, 0.32), (0.75, r, 0.22),
            (1.25, r, 0.36), (1.5, r + 12, 0.32),
            (2.0, r, 0.40), (2.5, r + 7, 0.32), (2.75, r, 0.22),
            (3.25, r + 10, 0.32), (3.5, r + 12, 0.36),
        ]:
            add_stereo(bass_bus, dsp.synth_bass_note(note, dur_b * BEAT, bright=0.92),
                       t_bar + b_off * BEAT, gain=0.70)

        for b_off, dur_s, g in [(0.0, 0.26, 0.58), (0.75, 0.20, 0.42), (1.5, 0.22, 0.48), (2.5, 0.22, 0.44), (3.25, 0.18, 0.38)]:
            add_stereo(keys_bus, ap.synth_rhodes_stab(ch["stab"], dur=dur_s, bright=1.0),
                       t_bar + b_off * BEAT, gain=g)

        steps = [0, 3, 6, 8, 10, 12, 14] if bar % 2 == 0 else [0, 3, 6, 9, 12, 14, 15]
        notes = [0, 2, 4, 3, 2, 1, 3] if bar % 2 == 0 else [4, 3, 2, 4, 3, 2, 0]
        for st, ni in zip(steps, notes):
            m = ch["arp"][ni % len(ch["arp"])] + (12 if bar == 27 and st in (0, 6, 12) else 0)
            pan = -0.38 if st % 4 == 0 else (0.38 if st % 4 == 2 else 0.0)
            add_stereo(keys_bus, dsp.synth_pluck(m, 0.26, brightness=1.06),
                       t_bar + st * 0.25 * BEAT, gain=0.40, pan=pan)

    # =========================================================================
    # BARS 28..29 (0:56.0 - 1:00.0 | f=3360..3600): QUIET LUXURY FINALE & WINK!
    # =========================================================================
    add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS[2]["pad"], BAR * 1.95, shimmer=0.62), 56.0, gain=0.52)
    add_stereo(bass_bus, dsp.synth_bass_note(36, 2.2, bright=0.25), 56.0, gain=0.46)
    add_stereo(drums_bus, kick_soft, 56.0, gain=0.56)
    duck_sc(56.0, depth=0.42, release=0.22)
    for off, m in [(0.0, 82), (0.5, 79), (1.0, 75), (1.5, 74), (2.0, 72)]:
        add_stereo(keys_bus, ap.synth_kalimba_pluck(m, dur=0.42, bright=0.72), 56.0 + off * BEAT, gain=0.34, pan=(off - 1.0) * 0.2)
    # Final Mascot right-eye WINK crystalline 2-note chime at EXACT f=3510 (58.500s)!
    add_stereo(sfx_bus, dsp.sfx_chime([84, 91], spacing=0.055, decay=0.36), 58.500, gain=0.82)

    # =========================================================================
    # LOAD FRAME-EXACT DIEGETIC UI FOLEY CUES FROM full_foley_cues.json!
    # =========================================================================
    if CUES_JSON.exists():
        cues = json.loads(CUES_JSON.read_text("utf-8"))
        for c in cues:
            t_sec = c["frame"] / 60.0
            kind = c["kind"]
            gain = float(c.get("gain", 0.72))
            pan = float(c.get("pan", 0.0))
            if kind == "click":
                add_stereo(sfx_bus, dsp.sfx_ui_click(float(c.get("freq", 1500.0)), float(c.get("weight", 0.8))), t_sec, gain=gain, pan=pan)
            elif kind == "whoosh_up":
                add_stereo(sfx_bus, dsp.sfx_whoosh(float(c.get("dur", 0.34)), rising=True), t_sec, gain=gain)
            elif kind == "whoosh_down":
                add_stereo(sfx_bus, dsp.sfx_whoosh(float(c.get("dur", 0.40)), rising=False), t_sec, gain=gain)
            elif kind == "chime":
                add_stereo(sfx_bus, dsp.sfx_chime(c.get("notes", [79, 84]), spacing=0.035, decay=0.12), t_sec, gain=gain)
            elif kind == "kalimba":
                add_stereo(sfx_bus, ap.synth_kalimba_pluck(float(c.get("midi", 79)), dur=0.18, bright=1.18), t_sec, gain=gain, pan=pan)
            elif kind == "magnetic":
                add_stereo(sfx_bus, ap.synth_magnetic_thud(), t_sec, gain=gain)
            elif kind == "impact":
                add_stereo(sfx_bus, ap.synth_sub_drop_impact(), t_sec, gain=gain)

    # =========================================================================
    # SIDECHAIN + SPATIAL POLISH + 0.35s DEAD SILENCE + BROADCAST MASTERING
    # =========================================================================
    bass_bus *= sc_env[:, None]
    pad_bus *= (0.42 + 0.58 * sc_env)[:, None]
    keys_bus *= (0.50 + 0.50 * sc_env)[:, None]

    delay_wet = dsp.apply_pingpong_delay(keys_bus, delay_sec=BEAT * 0.75, feedback=0.30, wet=0.25)
    reverb_send = keys_bus * 0.48 + pad_bus * 0.42 + sfx_bus * 0.30 + drums_bus * 0.12
    reverb_wet = dsp.apply_stereo_reverb(reverb_send, wet=0.22, decay=1.25)

    master = drums_bus + bass_bus + keys_bus + pad_bus + sfx_bus + delay_wet + reverb_wet

    # Surgical 0.35s dead silence at 35.64s..35.992s (right before Bar 18 Main Drop at 36.000s!)
    sil_start = int(round(35.64 * SR))
    sil_end = int(round(35.992 * SR))
    fade_in_sil = int(0.012 * SR)
    master[sil_start - fade_in_sil : sil_start, :] *= np.linspace(1.0, 0.0, fade_in_sil)[:, None]
    master[sil_start:sil_end, :] = 0.0

    master = dsp.biquad_filter(master, "hp", 28.0, q=0.707)
    rms = np.sqrt(np.mean(master ** 2))
    master *= 0.21 / max(rms, 1e-6)
    master = np.tanh(master * 1.12) / np.tanh(1.12)

    peak = np.max(np.abs(master))
    if peak > 0:
        master *= 0.912 / peak

    fade_n = int(0.55 * SR)
    master[-fade_n:, :] *= (np.linspace(1.0, 0.0, fade_n) ** 1.6)[:, None]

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
    print(f"  Peak: {final_peak_db:.2f} dBFS | Integrated RMS: {final_rms_db:.2f} dBFS | Silence RMS: {sil_rms:.6f}")


if __name__ == "__main__":
    build_full_master()
