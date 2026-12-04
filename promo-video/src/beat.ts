import { interpolate, spring } from "remotion";

export const FPS = 60;
export const BPM = 128;
export const BEAT_SEC = 60 / BPM; // 0.46875 s
export const BAR_SEC = BEAT_SEC * 4; // 1.875 s
export const BEAT_FRAMES = BEAT_SEC * FPS; // 28.125 frames
export const BAR_FRAMES = BAR_SEC * FPS; // 112.5 frames
export const TOTAL_BARS = 24;
export const TOTAL_FRAMES = Math.round(TOTAL_BARS * BAR_FRAMES); // 2700 frames (45.000s)

export const beatToFrame = (beat: number): number => beat * BEAT_FRAMES;
export const barToFrame = (bar: number): number => bar * BAR_FRAMES;

/** Smoothly decaying pulse (1 at each beat hit -> 0 before next beat). */
export const beatPulse = (
  globalFrame: number,
  sharpness = 4.5,
  divisor = 1
): number => {
  const period = BEAT_FRAMES / divisor;
  const phase = ((globalFrame % period) + period) % period;
  const u = phase / period;
  return Math.exp(-u * sharpness);
};

/** Snappy C++20-inspired critically damped UI spring. */
export const uiSpring = (
  frame: number,
  delay = 0,
  config: { damping?: number; stiffness?: number; mass?: number } = {}
): number => {
  return spring({
    frame: Math.max(0, frame - delay),
    fps: FPS,
    config: {
      damping: config.damping ?? 18,
      stiffness: config.stiffness ?? 240,
      mass: config.mass ?? 0.72,
    },
  });
};

export const clamp01 = (v: number): number => Math.max(0, Math.min(1, v));

export const easeOutCubic = (t: number): number => 1 - Math.pow(1 - clamp01(t), 3);

export const easeInOutCubic = (t: number): number => {
  const u = clamp01(t);
  return u < 0.5 ? 4 * u * u * u : 1 - Math.pow(-2 * u + 2, 3) / 2;
};

export const fadeRange = (
  frame: number,
  start: number,
  end: number,
  from = 0,
  to = 1
): number =>
  interpolate(frame, [start, end], [from, to], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
