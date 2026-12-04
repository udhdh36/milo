#!/usr/bin/env python3
"""Studio-Grade 90.000s (45 Bars @ 120.0 BPM = 5400 frames) Flagship Apple Keynote
Percussive Electronic Soundtrack & Frame-Locked UI Foley for MiloPromoUltimate34 (All 25 Features).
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
NUM_BARS = 46
DURATION = NUM_BARS * BAR  # 92.000 s exact (5520f)
N = int(round(DURATION * SR))

OUT_WAV = Path(__file__).resolve().parents[1] / "public" / "milo_ultimate_master.wav"
CUES_JSON = Path(__file__).resolve().parent / "ultimate_foley_cues.json"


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


def build_ultimate_master():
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

    CHORDS_A = [
        {"root": 36, "stab": [60, 63, 67, 70, 74], "pad": [48, 55, 62, 63, 67], "arp": [72, 74, 75, 79, 82, 79, 75, 74]},  # Cm9
        {"root": 44, "stab": [56, 60, 63, 67, 70], "pad": [44, 51, 58, 60, 67], "arp": [68, 72, 75, 79, 82, 79, 75, 72]},  # Abmaj9
        {"root": 39, "stab": [58, 62, 63, 67, 74], "pad": [51, 55, 58, 62, 67], "arp": [70, 74, 75, 79, 86, 79, 75, 74]},  # Ebmaj9
        {"root": 46, "stab": [58, 60, 62, 65, 72], "pad": [46, 53, 60, 62, 65], "arp": [70, 72, 74, 77, 84, 77, 74, 72]},  # Bbadd9
    ]
    # Fresh lifted bridge progression for Act III AI Team & Live Browser Takeover (Fm9 -> Db/Ab -> Ebmaj9 -> G7sus4)
    CHORDS_B = [
        {"root": 41, "stab": [60, 63, 65, 68, 72], "pad": [41, 48, 55, 60, 63], "arp": [72, 75, 77, 80, 84, 80, 77, 75]},  # Fm9
        {"root": 44, "stab": [56, 60, 63, 67, 70], "pad": [44, 51, 58, 60, 67], "arp": [68, 72, 75, 79, 82, 79, 75, 72]},  # Abmaj9
        {"root": 39, "stab": [58, 62, 63, 67, 74], "pad": [51, 55, 58, 62, 67], "arp": [70, 74, 75, 79, 86, 79, 75, 74]},  # Ebmaj9
        {"root": 43, "stab": [58, 60, 62, 67, 74], "pad": [43, 50, 58, 60, 67], "arp": [70, 72, 74, 79, 86, 79, 74, 72]},  # Gm11
    ]

    kick_soft = ap.synth_apple_kick(punch=0.80, sub_hz=48.0)
    kick_hard = ap.synth_apple_kick(punch=1.20, sub_hz=46.0)
    wood_lo = ap.synth_woodblock(740.0)
    wood_hi = ap.synth_woodblock(1110.0)
    snap = ap.synth_finger_snap()
    clap = dsp.synth_clap(tight=1.28)
    hat_c = dsp.synth_hihat(is_open=False, bright=0.95)
    hat_o = dsp.synth_hihat(is_open=True, bright=0.98)

    # =========================================================================
    # BAR 0 Beats 1-2 (0:00.0 - 0:01.0 | f=0..60): 1.0s INSTANT APPLE LOGO HOOK
    # =========================================================================
    add_stereo(pad_bus, dsp.synth_pad_chord(CHORDS_A[0]["pad"], 1.4, shimmer=0.45), 0.0, gain=0.40)
    add_stereo(drums_bus, dsp.synth_sub_pulse(48.0, 0.34), 0.0, gain=0.72)
    add_stereo(sfx_bus, dsp.sfx_chime([79, 86], spacing=0.04, decay=0.16), 0.22, gain=0.72)
    add_stereo(drums_bus, snap, 0.50, gain=0.58)
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.38, rising=True), 0.64, gain=0.76)

    # Bar 0 Beats 3-4 (1.0s..2.0s): Groove kicks in right at 1.000s!
    for beat in (2, 3):
        t_b = beat * BEAT
        add_stereo(drums_bus, kick_soft, t_b, gain=0.82)
        duck_sc(t_b, depth=0.56, release=0.14)
        if beat == 3:
            add_stereo(drums_bus, snap, t_b, gain=0.56)
        for sub in range(4):
            vel = [0.12, 0.09, 0.22, 0.13][sub]
            add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT, gain=vel, pan=-0.22 if sub % 2 == 0 else 0.22)
    add_stereo(keys_bus, ap.synth_rhodes_stab(CHORDS_A[0]["stab"], dur=0.24, bright=0.84), 1.0, gain=0.56)
    add_stereo(keys_bus, ap.synth_rhodes_stab(CHORDS_A[0]["stab"], dur=0.18, bright=0.80), 1.75, gain=0.42)
    add_stereo(bass_bus, dsp.synth_bass_note(36, 0.42 * BEAT, bright=0.60), 1.0, gain=0.62)
    add_stereo(bass_bus, dsp.synth_bass_note(48, 0.30 * BEAT, bright=0.60), 1.75, gain=0.58)

    # =========================================================================
    # BARS 1..25 (0:02.0 - 0:52.0): ACT I -> ACT II (AI Core) -> ACT III (AI Team & 7s Google Takeover)
    # =========================================================================
    for bar in range(1, 26):
        t_bar = bar * BAR
        ch = (CHORDS_B if bar >= 15 else CHORDS_A)[bar % 4]
        tier = 0 if bar < 5 else (1 if bar < 15 else 2)

        add_stereo(pad_bus, dsp.synth_pad_chord(ch["pad"], BAR * 1.06, shimmer=0.46 + 0.12 * tier),
                   t_bar, gain=0.26 + 0.05 * tier)

        for beat in range(4):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_hard if tier >= 1 else kick_soft, t_b, gain=0.80 + 0.05 * tier)
            duck_sc(t_b, depth=0.58 + 0.06 * tier, release=0.15)
            if beat in (1, 3):
                add_stereo(drums_bus, snap, t_b, gain=0.56, pan=0.08 if beat == 1 else -0.08)
                if tier >= 1:
                    add_stereo(drums_bus, clap, t_b, gain=0.42 + 0.09 * (tier - 1))
            for sub in range(4):
                swing = 0.009 if sub in (1, 3) else 0.0
                if sub == 2 and beat in (1, 3) and tier >= 1:
                    add_stereo(drums_bus, hat_o, t_b + 0.5 * BEAT, gain=0.28 + 0.05 * (tier - 1), pan=0.22)
                else:
                    vel = [0.12, 0.09, 0.24, 0.14][sub] * (0.88 + 0.10 * tier)
                    add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT + swing, gain=vel,
                               pan=-0.24 if sub % 2 == 0 else 0.24)

        for off, is_hi, pan, g in [
            (0.75, False, -0.36, 0.28),
            (1.50, True, 0.34, 0.22),
            (2.75, False, -0.32, 0.28),
            (3.25, True, 0.38, 0.22),
        ]:
            add_stereo(drums_bus, wood_hi if is_hi else wood_lo, t_bar + off * BEAT, gain=g, pan=pan)

        r = ch["root"]
        for b_off, note, dur_b in [
            (0.0, r, 0.42), (0.75, r, 0.28), (1.5, r + 12, 0.30),
            (2.0, r, 0.42), (2.75, r + 7, 0.28), (3.5, r + 12, 0.30),
        ]:
            add_stereo(bass_bus, dsp.synth_bass_note(note, dur_b * BEAT, bright=0.56 + 0.14 * tier),
                       t_bar + b_off * BEAT, gain=0.62)

        for b_off, dur_s, g in [(0.0, 0.24, 0.54), (0.75, 0.18, 0.36), (1.5, 0.20, 0.44), (2.75, 0.22, 0.42)]:
            add_stereo(keys_bus, ap.synth_rhodes_stab(ch["stab"], dur=dur_s, bright=0.78 + 0.12 * tier),
                       t_bar + b_off * BEAT, gain=g)

        if tier >= 1:
            steps = [0, 3, 6, 8, 10, 14] if tier == 1 else [0, 2, 4, 6, 9, 12, 14]
            for idx_s, s in enumerate(steps):
                note = ch["arp"][(idx_s + bar) % len(ch["arp"])]
                pan = -0.32 + 0.64 * (idx_s / max(1, len(steps) - 1))
                add_stereo(keys_bus, ap.synth_kalimba_pluck(note, dur=0.19),
                           t_bar + s * 0.25 * BEAT, gain=0.22 + 0.04 * (tier - 1), pan=pan)

        # Mini transition whoosh into Act II (Bar 5) & Act III (Bar 15)
        if bar in (4, 14):
            add_stereo(sfx_bus, dsp.sfx_whoosh(0.45, rising=True), t_bar + 3.1 * BEAT, gain=0.72)

    # =========================================================================
    # BAR 26 (0:52.0 - 0:54.0 | f=3120..3240): 3-WORD BUILD + 0.35s DEAD SILENCE DROP BREATH!
    # =========================================================================
    t_26 = 26 * BAR  # 52.000s
    for k, note_hit in enumerate([60, 63, 67]):
        t_hit = t_26 + k * BEAT
        add_stereo(drums_bus, kick_hard, t_hit, gain=0.92)
        add_stereo(drums_bus, clap, t_hit, gain=0.72)
        add_stereo(keys_bus, ap.synth_rhodes_stab(CHORDS_A[0]["stab"], dur=0.22, bright=1.08), t_hit, gain=0.68)
        add_stereo(sfx_bus, ap.synth_kalimba_pluck(note_hit + 12, dur=0.22), t_hit, gain=0.45)
    add_stereo(sfx_bus, dsp.sfx_riser(1.55), t_26, gain=0.65)
    # 53.64s .. 53.992s -> ZERO-SOUND VACUUM SILENCE before Bar 27 MAIN DROP!

    # =========================================================================
    # BARS 27..44.5 (0:54.0 - 1:29.0 | f=3240..5340): ★ MAIN DROP & DUAL-PHONE HERO CLIMAX!
    # =========================================================================
    t_drop = 27 * BAR  # 54.000s
    add_stereo(sfx_bus, ap.synth_sub_drop_impact(), t_drop, gain=0.92)
    add_stereo(sfx_bus, dsp.sfx_whoosh(0.55, rising=False), t_drop, gain=0.66)

    for bar in range(27, 45):
        t_bar = bar * BAR
        ch = CHORDS_A[(bar - 27) % 4]
        is_half_final = (bar == 44)  # Bar 44 Beats 1-2 = end of DualPhoneClimax (5220..5340), Beats 3-4 = Outro starts!
        beats_in_bar = 2 if is_half_final else 4
        climax_boost = 1.08 if bar >= 41 else 1.0

        add_stereo(pad_bus, dsp.synth_pad_chord(ch["pad"], (BAR * 0.55 if is_half_final else BAR * 1.06), shimmer=0.82),
                   t_bar, gain=0.38 * climax_boost)

        for beat in range(beats_in_bar):
            t_b = t_bar + beat * BEAT
            add_stereo(drums_bus, kick_hard, t_b, gain=0.95 * climax_boost)
            duck_sc(t_b, depth=0.72, release=0.14)
            if beat in (1, 3):
                add_stereo(drums_bus, clap, t_b, gain=0.76 * climax_boost)
                add_stereo(drums_bus, snap, t_b, gain=0.60, pan=0.12 if beat == 1 else -0.12)
            for sub in range(4):
                swing = 0.008 if sub in (1, 3) else 0.0
                if sub == 2:
                    add_stereo(drums_bus, hat_o, t_b + 0.5 * BEAT, gain=0.36, pan=0.24 if beat % 2 == 0 else -0.24)
                else:
                    vel = [0.16, 0.12, 0.28, 0.18][sub]
                    add_stereo(drums_bus, hat_c, t_b + sub * 0.25 * BEAT + swing, gain=vel,
                               pan=-0.26 if sub % 2 == 0 else 0.26)

        wood_seq = [(0.75, False, -0.40, 0.32), (1.50, True, 0.40, 0.28)]
        if not is_half_final:
            wood_seq += [(2.75, False, -0.36, 0.32), (3.25, True, 0.42, 0.28)]
        for off, is_hi, pan, g in wood_seq:
            add_stereo(drums_bus, wood_hi if is_hi else wood_lo, t_bar + off * BEAT, gain=g, pan=pan)

        r = ch["root"]
        bass_seq = [(0.0, r, 0.40), (0.5, r + 12, 0.26), (1.0, r, 0.34), (1.75, r + 7, 0.24)]
        if not is_half_final:
            bass_seq += [(2.0, r, 0.40), (2.5, r + 12, 0.26), (3.0, r + 7, 0.30), (3.5, r + 12, 0.28)]
        for b_off, note, dur_b in bass_seq:
            add_stereo(bass_bus, dsp.synth_bass_note(note, dur_b * BEAT, bright=0.88),
                       t_bar + b_off * BEAT, gain=0.72)

        stab_seq = [(0.0, 0.22, 0.64), (0.75, 0.18, 0.46), (1.5, 0.20, 0.52)]
        if not is_half_final:
            stab_seq += [(2.25, 0.18, 0.46), (2.75, 0.22, 0.54), (3.5, 0.18, 0.46)]
        for b_off, dur_s, g in stab_seq:
            add_stereo(keys_bus, ap.synth_rhodes_stab(ch["stab"], dur=dur_s, bright=1.02),
                       t_bar + b_off * BEAT, gain=g)

        max_sub = 8 if is_half_final else 16
        for s in range(0, max_sub, 2):
            note = ch["arp"][(s // 2 + bar) % len(ch["arp"])]
            pan = -0.38 + 0.76 * ((s // 2) / 7.0)
            add_stereo(keys_bus, ap.synth_kalimba_pluck(note + (12 if bar >= 40 and s % 4 == 0 else 0), dur=0.18),
                       t_bar + s * 0.25 * BEAT, gain=0.28, pan=pan)

        # Extra dramatic mini-lift into Act V Aesthetics (Bar 38) and Obsidian Flip (Bar 41)
        if bar in (37, 40):
            add_stereo(sfx_bus, dsp.sfx_whoosh(0.45, rising=True), t_bar + 3.1 * BEAT, gain=0.76)

    # =========================================================================
    # QUIET LUXURY FINALE & WINK (1:29.0 - 1:32.0 | f=5340..5520)
    # =========================================================================
    t_out = 5340 / 60.0  # 89.000s
    add_stereo(pad_bus, dsp.synth_pad_chord([48, 55, 62, 63, 67, 74], 3.1, shimmer=0.62), t_out, gain=0.58)
    add_stereo(drums_bus, dsp.synth_sub_pulse(48.0, 0.50), t_out, gain=0.78)
    add_stereo(keys_bus, ap.synth_rhodes_stab([60, 63, 67, 70, 74], dur=1.4, bright=0.74), t_out, gain=0.52)
    # Iconic Milo wink chime locked to Outro localFrame=105 -> globalFrame=5445 (90.750s)!
    add_stereo(sfx_bus, dsp.sfx_chime([79, 86, 91], spacing=0.05, decay=0.45), 5445 / 60.0, gain=0.76)

    # =========================================================================
    # FRAME-LOCKED TACTILE UI FOLEY
    # =========================================================================
    cues = json.loads(CUES_JSON.read_text("utf-8"))
    for c in cues:
        t_c = c["frame"] / 60.0
        kind = c["kind"]
        gain = float(c.get("gain", 0.72))
        pan = float(c.get("pan", 0.0))
        if kind == "click":
            sig = dsp.sfx_ui_click(float(c.get("freq", 1600.0)), float(c.get("weight", 0.7)))
            add_stereo(sfx_bus, sig, t_c, gain=gain, pan=pan)
        elif kind == "whoosh_up":
            add_stereo(sfx_bus, dsp.sfx_whoosh(float(c.get("dur", 0.32)), rising=True), t_c, gain=gain, pan=pan)
        elif kind == "whoosh_down":
            add_stereo(sfx_bus, dsp.sfx_whoosh(float(c.get("dur", 0.34)), rising=False), t_c, gain=gain, pan=pan)
        elif kind == "magnetic":
            add_stereo(sfx_bus, ap.synth_magnetic_thud(), t_c, gain=gain, pan=pan)
        elif kind == "impact":
            add_stereo(sfx_bus, ap.synth_sub_drop_impact(), t_c, gain=gain, pan=pan)
        elif kind == "chime":
            add_stereo(sfx_bus, dsp.sfx_chime(c.get("notes", [79, 86]), spacing=0.045, decay=0.22), t_c, gain=gain, pan=pan)
        elif kind == "kalimba":
            add_stereo(sfx_bus, ap.synth_kalimba_pluck(int(c.get("midi", 72)), dur=0.18), t_c, gain=gain, pan=pan)

    # =========================================================================
    # BUS MIXING, SPATIAL POLISH, TRUE 0.35s DEAD SILENCE GATE (51.64s..51.992s) & MASTERING
    # =========================================================================
    sc2 = sc_env[:, None]
    bass_bus *= sc2
    pad_bus *= (0.42 + 0.58 * sc2)
    keys_bus *= (0.52 + 0.48 * sc2)

    delay_wet = dsp.apply_pingpong_delay(keys_bus, delay_sec=BEAT * 0.75, feedback=0.28, wet=0.22)
    reverb_send = keys_bus * 0.46 + pad_bus * 0.40 + sfx_bus * 0.28 + drums_bus * 0.10
    reverb_wet = dsp.apply_stereo_reverb(reverb_send, wet=0.20, decay=1.22)

    mix = drums_bus + bass_bus + keys_bus + pad_bus + sfx_bus + delay_wet + reverb_wet

    # Hard vacuum silence gate right before Main Drop (53.64s .. 53.992s)
    s0 = int(53.62 * SR)
    s1 = int(53.64 * SR)
    s2 = int(53.992 * SR)
    s3 = int(54.000 * SR)
    mix[s0:s1, :] *= np.linspace(1.0, 0.0, s1 - s0)[:, None]
    mix[s1:s2, :] = 0.0
    mix[s2:s3, :] *= np.linspace(0.0, 1.0, s3 - s2)[:, None]

    # High-pass sub-rumble filter + broadcast loudness polish (-0.80 dBFS ceiling)
    mix = dsp.biquad_filter(mix, "hp", 28.0, q=0.707)
    rms = float(np.sqrt(np.mean(mix ** 2)))
    mix *= 0.21 / max(rms, 1e-6)
    mix = np.tanh(mix * 1.12) / math.tanh(1.12)

    # Re-zero exact silence gate after HPF/tanh so silence stays digital-zero
    mix[s1:s2, :] = 0.0

    # Clean fade-out at 91.2s..92.0s
    f0 = int(91.2 * SR)
    mix[f0:, :] *= np.linspace(1.0, 0.0, N - f0)[:, None]

    peak = float(np.max(np.abs(mix)))
    if peak > 0:
        mix *= (10 ** (-0.80 / 20.0)) / peak

    pcm = np.clip(mix * 32767.0, -32768, 32767).astype("<i2")
    OUT_WAV.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(OUT_WAV), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(SR)
        wf.writeframes(pcm.tobytes())

    rms_db = 20.0 * math.log10(max(1e-9, float(np.sqrt(np.mean(mix ** 2)))))
    pk_db = 20.0 * math.log10(max(1e-9, float(np.max(np.abs(mix)))))
    sil_rms = float(np.sqrt(np.mean(mix[int(53.68 * SR) : int(53.96 * SR)] ** 2)))
    print(f"Mastered {OUT_WAV} ({DURATION:.3f}s @ {BPM:.0f} BPM, 48kHz stereo)")
    print(f"  Peak: {pk_db:.2f} dBFS | Integrated RMS: {rms_db:.2f} dBFS | Silence RMS: {sil_rms:.6f}")


if __name__ == "__main__":
    build_ultimate_master()
