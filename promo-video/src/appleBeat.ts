import { interpolate, spring } from "remotion";

/** Exact integer-frame 120 BPM timing grid @ 60fps:
 *  - 1 Beat (quarter note) = 0.500s = 30 frames EXACT
 *  - 1/2 Beat (eighth note) = 0.250s = 15 frames EXACT
 *  - 1 Bar (4 beats)        = 2.000s = 120 frames EXACT
 *  - 17 Bars total          = 34.000s = 2040 frames EXACT
 *  Zero sub-frame drift across the entire film!
 */
export const APPLE_FPS = 60;
export const APPLE_BPM = 120;
export const APPLE_BEAT_FRAMES = 30;
export const APPLE_BAR_FRAMES = 120;
export const APPLE_TOTAL_BARS = 17;
export const APPLE_TOTAL_FRAMES = APPLE_TOTAL_BARS * APPLE_BAR_FRAMES; // 2040 frames (34.000s)

export const FULL_TOTAL_BARS = 30;
export const FULL_TOTAL_FRAMES = FULL_TOTAL_BARS * APPLE_BAR_FRAMES; // 3600 frames (60.000s)

export const ULTIMATE_TOTAL_BARS = 46;
export const ULTIMATE_TOTAL_FRAMES = ULTIMATE_TOTAL_BARS * APPLE_BAR_FRAMES; // 5520 frames (92.000s)

export const barF = (bar: number, beatOffset = 0): number =>
  Math.round(bar * APPLE_BAR_FRAMES + beatOffset * APPLE_BEAT_FRAMES);

export const clamp01 = (v: number): number => Math.max(0, Math.min(1, v));

export const easeOutCubic = (t: number): number => 1 - Math.pow(1 - clamp01(t), 3);

export const easeInOutCubic = (t: number): number => {
  const u = clamp01(t);
  return u < 0.5 ? 4 * u * u * u : 1 - Math.pow(-2 * u + 2, 3) / 2;
};

export const easeOutQuint = (t: number): number => 1 - Math.pow(1 - clamp01(t), 5);

/** Crisp Apple Keynote spring (snappy, critically damped, zero cheap wobble). */
export const appleSpring = (
  frame: number,
  delay = 0,
  opts: { damping?: number; stiffness?: number; mass?: number } = {}
): number =>
  spring({
    frame: Math.max(0, frame - delay),
    fps: APPLE_FPS,
    config: {
      damping: opts.damping ?? 24,
      stiffness: opts.stiffness ?? 260,
      mass: opts.mass ?? 0.8,
    },
  });

/** Subtle rhythmic ambient luminance pulse locked cleanly to 120 BPM beats.
 *  Never shakes geometry — used ONLY for delicate light/glow breathing!
 */
export const beatGlow = (globalFrame: number, decay = 4.2): number => {
  const phase = ((globalFrame % APPLE_BEAT_FRAMES) + APPLE_BEAT_FRAMES) % APPLE_BEAT_FRAMES;
  return Math.exp(-(phase / APPLE_BEAT_FRAMES) * decay);
};

export const lerp = (a: number, b: number, t: number): number => a + (b - a) * clamp01(t);

export const smoothInterp = (
  frame: number,
  inStart: number,
  inEnd: number,
  outStart: number,
  outEnd: number
): number => {
  if (inEnd <= inStart) return frame >= inStart ? outEnd : outStart;
  const t = easeInOutCubic((frame - inStart) / (inEnd - inStart));
  return outStart + (outEnd - outStart) * t;
};

export const linearInterp = (
  frame: number,
  inRange: [number, number],
  outRange: [number, number]
): number =>
  interpolate(frame, inRange, outRange, {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
