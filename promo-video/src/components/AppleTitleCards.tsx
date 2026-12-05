import React from "react";
import { AbsoluteFill, interpolate } from "remotion";
import { appleSpring, beatGlow, clamp01, easeInOutCubic, easeOutQuint } from "../appleBeat";
import { MiloMascot } from "./MiloIcon";
import { FONT_SANS } from "../theme";

/** 1.0-Second Ultra-Punchy Apple Logo Hook (EXACT 60 frames = 1.000s = 2 Beats @ 120 BPM!)
 *  - f=0..12: Pure black -> twin white capsule eyes snap awake & blink
 *  - f=14..46: Obsidian mascot vessel + crisp giant 'Milo' wordmark hit on Beat 2 (f=30)
 *  - f=48..60: Fast optical zoom + pure white flash bridge straight into live UI at 1.000s!
 */
export const AppleFastIntroCard: React.FC<{
  localFrame: number;
}> = ({ localFrame }) => {
  const eyesOp = clamp01(localFrame / 8);
  const blinkDist = Math.abs(localFrame - 14);
  const eyeScaleY = blinkDist < 4 ? interpolate(blinkDist, [0, 4], [0.1, 1]) : 1;

  const bodyS = appleSpring(localFrame, 8, { damping: 20, stiffness: 320, mass: 0.65 });
  const titleS = appleSpring(localFrame, 16, { damping: 20, stiffness: 320, mass: 0.65 });

  const exitT = easeInOutCubic((localFrame - 46) / 14);
  const zoomScale = 1 + exitT * 0.18;
  const whiteFlash = easeOutQuint((localFrame - 50) / 10);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#050507",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        fontFamily: FONT_SANS,
        overflow: "hidden",
      }}
    >
      <div
        style={{
          position: "absolute",
          width: 720,
          height: 720,
          borderRadius: 999,
          background:
            "radial-gradient(circle, rgba(255,255,255,0.14) 0%, transparent 66%)",
          opacity: bodyS * 0.7,
          pointerEvents: "none",
        }}
      />
      <div
        style={{
          display: "flex",
          flexDirection: "column",
          alignItems: "center",
          transform: `scale(${zoomScale})`,
        }}
      >
        <div
          style={{
            width: 244,
            height: 244,
            borderRadius: 62,
            background: `linear-gradient(150deg, rgba(46,49,60,${bodyS}) 0%, rgba(16,17,22,${bodyS}) 100%)`,
            border: `1.5px solid rgba(255,255,255,${bodyS * 0.16})`,
            boxShadow:
              bodyS > 0.05
                ? `0 42px 110px rgba(0,0,0,0.9), inset 0 1.5px 1px rgba(255,255,255,${bodyS * 0.28})`
                : "none",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            opacity: eyesOp,
            transform: `scale(${0.88 + 0.12 * bodyS})`,
          }}
        >
          <MiloMascot
            size={178}
            bodyOpacity={bodyS}
            eyeScaleY={eyeScaleY}
            eyeGlow={0.55}
            uid="apple-fast-intro"
          />
        </div>
        <div
          style={{
            marginTop: 44,
            fontSize: 136,
            fontWeight: 800,
            letterSpacing: "-0.055em",
            lineHeight: 0.96,
            color: "#FFFFFF",
            opacity: clamp01(titleS * 1.6),
            transform: `translate3d(0, ${(1 - titleS) * 26}px, 0)`,
          }}
        >
          Milo
        </div>
      </div>
      {whiteFlash > 0.005 && (
        <AbsoluteFill
          style={{
            backgroundColor: "#FFFFFF",
            opacity: whiteFlash,
            pointerEvents: "none",
          }}
        />
      )}
    </AbsoluteFill>
  );
};

/** ACT I — Pure Apple Obsidian Awaken (Bars 0–1, 0:00..0:04 = 240 frames @ 120 BPM)
 *  ZERO small text, ZERO eyebrow labels.
 *  - f=0..30: Pure black -> twin white capsule eyes awaken
 *  - f=30: Beat 2 crisp mascot blink!
 *  - f=75..120: Obsidian mascot silhouette & soft titanium specular rim emerge
 *  - f=120 (Bar 1 Beat 1): Crisp giant 'Milo' wordmark rises effortlessly
 *  - f=216..240: Clean optical zoom-in + crisp luminous transition into porcelain studio!
 */
export const AppleIntroCard: React.FC<{
  localFrame: number;
  globalFrame: number;
}> = ({ localFrame, globalFrame }) => {
  const glow = beatGlow(globalFrame, 4.0);

  // Twin capsule eyes illuminate from darkness
  const eyesOp = clamp01((localFrame - 4) / 18);

  // Crisp blink right on Beat 2 (f=30)!
  const blinkDist = Math.abs(localFrame - 34);
  const eyeScaleY = blinkDist < 6 ? interpolate(blinkDist, [0, 6], [0.09, 1]) : 1;

  // Obsidian silhouette & sleek squircle vessel materialize on Beat 3 (f=60)
  const bodyS = appleSpring(localFrame, 60, { damping: 20, stiffness: 185, mass: 0.85 });

  // Clean giant 'Milo' wordmark enters on Bar 1 Beat 1 (f=120)
  const titleS = appleSpring(localFrame, 120, { damping: 22, stiffness: 210, mass: 0.8 });

  // Crisp Apple optical zoom exit into Bar 2 (f=215..240)
  const exitT = easeInOutCubic((localFrame - 216) / 24);
  const zoomScale = 1 + exitT * 0.18;
  const whiteFlash = easeOutQuint((localFrame - 224) / 16);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#050507",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        fontFamily: FONT_SANS,
        overflow: "hidden",
      }}
    >
      {/* Deep studio rim aura */}
      <div
        style={{
          position: "absolute",
          width: 780,
          height: 780,
          borderRadius: 999,
          background:
            "radial-gradient(circle, rgba(255,255,255,0.13) 0%, transparent 66%)",
          opacity: bodyS * (0.45 + glow * 0.35),
          pointerEvents: "none",
        }}
      />

      <div
        style={{
          display: "flex",
          flexDirection: "column",
          alignItems: "center",
          transform: `scale(${zoomScale})`,
        }}
      >
        {/* Obsidian Mascot Vessel */}
        <div
          style={{
            width: 248,
            height: 248,
            borderRadius: 64,
            background:
              bodyS > 0.02
                ? `linear-gradient(150deg, rgba(46,49,60,${bodyS}) 0%, rgba(16,17,22,${bodyS}) 100%)`
                : "transparent",
            border: `1.5px solid rgba(255,255,255,${bodyS * 0.16})`,
            boxShadow:
              bodyS > 0.05
                ? `0 42px 110px rgba(0,0,0,0.9), inset 0 1.5px 1px rgba(255,255,255,${
                    bodyS * 0.28
                  })`
                : "none",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            opacity: eyesOp,
            transform: `translate3d(0, ${(1 - titleS) * 28}px, 0) scale(${
              0.92 + 0.08 * bodyS
            })`,
          }}
        >
          <MiloMascot
            size={180}
            bodyOpacity={bodyS}
            eyeScaleY={eyeScaleY}
            eyeGlow={0.35 + glow * 0.55}
            uid="apple-intro"
          />
        </div>

        {/* Pure Giant Wordmark — ZERO small subtitle! */}
        <div
          style={{
            marginTop: 48,
            fontSize: 136,
            fontWeight: 800,
            letterSpacing: "-0.055em",
            lineHeight: 0.96,
            color: "#FFFFFF",
            opacity: clamp01(titleS * 1.4),
            transform: `translate3d(0, ${(1 - titleS) * 34}px, 0)`,
          }}
        >
          Milo
        </div>
      </div>

      {/* Crisp optical Porcelain flash bridge into Act II */}
      {whiteFlash > 0.005 && (
        <AbsoluteFill
          style={{
            backgroundColor: "#FFFFFF",
            opacity: whiteFlash,
            pointerEvents: "none",
          }}
        />
      )}
    </AbsoluteFill>
  );
};

/** Apple "Don't Blink" Kinetic Full-Screen Word Hit:
 *  - ZERO eyebrows, ZERO sub-captions, ZERO clutter
 *  - Pure giant razor-sharp typography punching in on exact 120 BPM downbeats!
 */
export const AppleKineticWordCard: React.FC<{
  localFrame: number;
  lines: string[];
  isDark?: boolean;
  fontSize?: number;
  accentWord?: string;
}> = ({ localFrame, lines, isDark = true, fontSize = 124, accentWord }) => {
  const punch = appleSpring(localFrame, 0, { damping: 18, stiffness: 360, mass: 0.65 });
  const scale = 0.9 + 0.1 * punch;

  return (
    <AbsoluteFill
      style={{
        backgroundColor: isDark ? "#050507" : "#FFFFFF",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        fontFamily: FONT_SANS,
        padding: 56,
        textAlign: "center",
      }}
    >
      <div
        style={{
          fontSize,
          fontWeight: 800,
          lineHeight: 1.08,
          letterSpacing: "-0.048em",
          color: isDark ? "#FFFFFF" : "#0A0A0C",
          transform: `scale(${scale})`,
          opacity: clamp01(punch * 2.2),
        }}
      >
        {lines.map((line, i) => (
          <div
            key={i}
            style={{
              color:
                accentWord && line === accentWord
                  ? isDark
                    ? "#A5B4FC"
                    : "#4F46E5"
                  : undefined,
            }}
          >
            {line}
          </div>
        ))}
      </div>
    </AbsoluteFill>
  );
};

/** Pre-Drop Micro-Silence Breath (15-frame to 30-frame coiled chevron before Pull-Down Drop!) */
export const AppleDropBreathCard: React.FC<{
  localFrame: number;
  durationFrames: number;
}> = ({ localFrame, durationFrames }) => {
  const p = clamp01(localFrame / Math.max(1, durationFrames));
  const dropY = easeInOutCubic(p) * 34;
  const flash = easeOutQuint((localFrame - (durationFrames - 6)) / 6);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#050507",
        display: "flex",
        alignItems: "center",
        justifyContent: "center",
      }}
    >
      {/* Minimalist luminous pull-down cue chevron */}
      <svg
        width={116}
        height={116}
        viewBox="0 0 64 64"
        fill="none"
        style={{
          transform: `translate3d(0, ${dropY - 12}px, 0) scale(${1 + p * 0.14})`,
          opacity: 0.92,
        }}
      >
        <path
          d="M16 24L32 40L48 24"
          stroke="#FFFFFF"
          strokeWidth={4.5}
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      </svg>

      {flash > 0.01 && (
        <AbsoluteFill
          style={{
            backgroundColor: "#FFFFFF",
            opacity: flash * 0.42,
          }}
        />
      )}
    </AbsoluteFill>
  );
};

/** ACT VIII — Pure Quiet Luxury Apple Finale (Bars 15–16, 0:30..0:34 = 240 frames)
 *  ZERO 5-tag pills, ZERO verbose tagline.
 *  Just the Obsidian Mascot + crisp 'Milo' + playful signature right-eye wink on f=150 (32.5s)!
 */
export const AppleOutroCard: React.FC<{
  localFrame: number;
  durationFrames: number;
  winkAtFrame?: number;
}> = ({ localFrame, durationFrames, winkAtFrame = 150 }) => {
  const iconS = appleSpring(localFrame, 4, { damping: 20, stiffness: 180, mass: 0.85 });
  const titleS = appleSpring(localFrame, 18, { damping: 22, stiffness: 195, mass: 0.8 });

  const winkDist = Math.abs(localFrame - winkAtFrame);
  const rightEyeScaleY =
    winkDist < 7 ? interpolate(winkDist, [0, 7], [0.09, 1]) : 1;
  const winkHalo =
    localFrame >= winkAtFrame - 4 && localFrame < winkAtFrame + 60
      ? Math.exp(-Math.max(0, localFrame - (winkAtFrame - 4)) * 0.06)
      : 0;

  const endFade = interpolate(
    localFrame,
    [durationFrames - 28, durationFrames - 1],
    [1, 0],
    { extrapolateLeft: "clamp", extrapolateRight: "clamp" }
  );

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#050507",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        fontFamily: FONT_SANS,
        opacity: endFade,
      }}
    >
      {/* Ambient wink halo */}
      <div
        style={{
          position: "absolute",
          width: 720,
          height: 720,
          borderRadius: 999,
          background:
            "radial-gradient(circle, rgba(255,255,255,0.16) 0%, transparent 66%)",
          opacity: 0.35 + winkHalo * 0.65,
          transform: `scale(${1 + winkHalo * 0.08})`,
          pointerEvents: "none",
        }}
      />

      <div
        style={{
          width: 244,
          height: 244,
          borderRadius: 62,
          background: "linear-gradient(152deg, #2D303D 0%, #101116 100%)",
          border: "1.5px solid rgba(255,255,255,0.16)",
          boxShadow:
            "0 44px 110px rgba(0,0,0,0.92), inset 0 1.5px 1px rgba(255,255,255,0.3)",
          display: "flex",
          alignItems: "center",
          justifyContent: "center",
          opacity: clamp01(iconS * 1.4),
          transform: `scale(${0.86 + 0.14 * iconS + winkHalo * 0.03})`,
        }}
      >
        <MiloMascot
          size={178}
          leftEyeScaleY={1}
          rightEyeScaleY={rightEyeScaleY}
          eyeGlow={0.28 + winkHalo * 0.85}
          uid="apple-outro"
        />
      </div>

      <div
        style={{
          marginTop: 46,
          fontSize: 138,
          fontWeight: 800,
          letterSpacing: "-0.055em",
          lineHeight: 0.96,
          color: "#FFFFFF",
          opacity: clamp01(titleS * 1.4),
          transform: `translate3d(0, ${(1 - titleS) * 26}px, 0)`,
        }}
      >
        Milo
      </div>
    </AbsoluteFill>
  );
};
