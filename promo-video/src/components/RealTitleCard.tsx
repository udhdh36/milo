import React from "react";
import { AbsoluteFill, interpolate } from "remotion";
import { beatPulse, clamp01, uiSpring } from "../beat";
import { MiloMascot } from "./MiloIcon";
import { FONT_MONO, FONT_SANS } from "../theme";

/** Ultra-clean 3:4 (1080x1440) Kinetic Intro / Interstitial / Outro Card */
export const RealIntroCard: React.FC<{
  localFrame: number;
  globalFrame: number;
}> = ({ localFrame, globalFrame }) => {
  const eyesOpacity = interpolate(localFrame, [6, 30], [0, 1], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const bodyReveal = uiSpring(localFrame, 56, { damping: 18, stiffness: 170 });
  const titleS = uiSpring(localFrame, 68, { damping: 18, stiffness: 195 });
  const pulse = beatPulse(globalFrame, 4.2, 0.5);

  // Blink right at frame 112 (1.875s = Bar 2 Beat 1!)
  const blinkDist = Math.abs(localFrame - 114);
  const eyeScaleY = blinkDist < 6 ? interpolate(blinkDist, [0, 6], [0.1, 1]) : 1;

  const exitZoom = interpolate(localFrame, [198, 225], [1, 1.08], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const exitOp = interpolate(localFrame, [210, 225], [1, 0], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#0A0A0D",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        fontFamily: FONT_SANS,
        opacity: exitOp,
        transform: `scale(${exitZoom})`,
      }}
    >
      <div
        style={{
          position: "relative",
          marginBottom: 50,
          opacity: eyesOpacity,
          transform: `scale(${1 + pulse * 0.032})`,
        }}
      >
        <div
          style={{
            position: "absolute",
            inset: -65,
            borderRadius: 999,
            background:
              "radial-gradient(circle, rgba(255,255,255,0.16) 0%, transparent 68%)",
            opacity: 0.4 + pulse * 0.55,
          }}
        />
        <div
          style={{
            width: 230,
            height: 230,
            borderRadius: 60,
            backgroundColor: `rgba(24, 25, 32, ${bodyReveal * 0.95})`,
            border: `1.5px solid rgba(255,255,255,${bodyReveal * 0.14})`,
            boxShadow:
              bodyReveal > 0.1
                ? `0 36px 96px rgba(0,0,0,0.85), inset 0 1px 0 rgba(255,255,255,${0.22 * bodyReveal})`
                : "none",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
          }}
        >
          <MiloMascot
            size={168}
            bodyOpacity={bodyReveal}
            eyeScaleY={eyeScaleY}
            eyeGlow={0.45 + pulse * 0.55}
            uid="real34-intro"
          />
        </div>
      </div>

      <div
        style={{
          fontFamily: FONT_MONO,
          fontSize: 16,
          fontWeight: 600,
          letterSpacing: "0.2em",
          color: "#9FA4B2",
          marginBottom: 20,
          opacity: clamp01(titleS * 1.4),
        }}
      >
        MILO FOR ANDROID
      </div>

      <div
        style={{
          fontSize: 82,
          fontWeight: 800,
          lineHeight: 1.12,
          letterSpacing: "-0.04em",
          color: "#FFFFFF",
          textAlign: "center",
          opacity: clamp01(titleS * 1.4),
          transform: `translateY(${(1 - titleS) * 32}px)`,
        }}
      >
        随身原生
        <br />
        AI 工作台
      </div>
    </AbsoluteFill>
  );
};

export const RealBeatFlashCard: React.FC<{
  localFrame: number;
  globalFrame: number;
  eyebrow: string;
  lines: string[];
  isDark?: boolean;
  accent?: string;
}> = ({ localFrame, globalFrame, eyebrow, lines, isDark = true, accent = "#34D399" }) => {
  const s = uiSpring(localFrame, 0, { damping: 14, stiffness: 280 });
  const pulse = beatPulse(globalFrame, 5.0);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: isDark ? "#0A0A0D" : "#FFFFFF",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        fontFamily: FONT_SANS,
        padding: 64,
        textAlign: "center",
      }}
    >
      <div
        style={{
          fontFamily: FONT_MONO,
          fontSize: 18,
          fontWeight: 700,
          letterSpacing: "0.18em",
          color: accent,
          padding: "8px 20px",
          borderRadius: 999,
          backgroundColor: isDark ? "rgba(255,255,255,0.06)" : "#F4F4F7",
          border: `1px solid ${isDark ? "rgba(255,255,255,0.12)" : "rgba(0,0,0,0.08)"}`,
          marginBottom: 30,
          opacity: clamp01(s * 1.5),
          transform: `scale(${0.9 + 0.1 * s})`,
        }}
      >
        {eyebrow}
      </div>

      <div
        style={{
          fontSize: 96,
          fontWeight: 850,
          lineHeight: 1.08,
          letterSpacing: "-0.045em",
          color: isDark ? "#FFFFFF" : "#0D0D0F",
          transform: `scale(${0.92 + 0.08 * s + pulse * 0.025})`,
          opacity: clamp01(s * 1.4),
        }}
      >
        {lines.map((line, i) => (
          <div key={i}>{line}</div>
        ))}
      </div>
    </AbsoluteFill>
  );
};

export const RealOutroCard: React.FC<{
  localFrame: number;
  globalFrame: number;
  winkAtFrame?: number;
  totalFrames?: number;
}> = ({ localFrame, globalFrame, winkAtFrame = 225, totalFrames = 338 }) => {
  const iconS = uiSpring(localFrame, 6, { damping: 16, stiffness: 175 });
  const titleS = uiSpring(localFrame, 18, { damping: 18, stiffness: 185 });
  const subS = uiSpring(localFrame, 34, { damping: 18, stiffness: 175 });
  const pillsS = uiSpring(localFrame, 52, { damping: 18, stiffness: 170 });

  const winkDist = Math.abs(localFrame - winkAtFrame);
  const rightEyeScaleY =
    winkDist < 8 ? interpolate(winkDist, [0, 8], [0.1, 1]) : 1;
  const winkBloom =
    localFrame >= winkAtFrame - 6 && localFrame < winkAtFrame + 55
      ? Math.exp(-Math.max(0, localFrame - (winkAtFrame - 6)) * 0.065)
      : 0;

  const endFade = interpolate(localFrame, [totalFrames - 30, totalFrames - 1], [1, 0], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });

  const pulse = beatPulse(globalFrame, 4.0) * Math.max(0.08, 1 - localFrame / 150);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#0A0A0D",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        fontFamily: FONT_SANS,
        opacity: endFade,
        padding: 56,
        textAlign: "center",
      }}
    >
      <div
        style={{
          position: "relative",
          marginBottom: 44,
          transform: `scale(${0.8 + 0.2 * iconS + pulse * 0.025 + winkBloom * 0.04})`,
          opacity: clamp01(iconS * 1.4),
        }}
      >
        <div
          style={{
            position: "absolute",
            inset: -60,
            borderRadius: 999,
            background:
              "radial-gradient(circle, rgba(255,255,255,0.18) 0%, transparent 70%)",
            opacity: 0.4 + winkBloom * 0.6,
          }}
        />
        <div
          style={{
            width: 224,
            height: 224,
            borderRadius: 58,
            background: "linear-gradient(155deg, #272A36 0%, #111218 100%)",
            border: "1.5px solid rgba(255,255,255,0.16)",
            boxShadow:
              "0 36px 96px rgba(0,0,0,0.85), inset 0 1px 0 rgba(255,255,255,0.28)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
          }}
        >
          <MiloMascot
            size={162}
            leftEyeScaleY={1}
            rightEyeScaleY={rightEyeScaleY}
            eyeGlow={0.35 + winkBloom * 0.85}
            uid="real34-outro"
          />
        </div>
      </div>

      <div
        style={{
          fontSize: 120,
          fontWeight: 800,
          letterSpacing: "-0.05em",
          lineHeight: 1.0,
          color: "#FFFFFF",
          opacity: clamp01(titleS * 1.4),
          transform: `translateY(${(1 - titleS) * 28}px)`,
        }}
      >
        Milo
      </div>

      <div
        style={{
          marginTop: 22,
          fontSize: 32,
          fontWeight: 500,
          lineHeight: 1.45,
          color: "#A2A7B5",
          opacity: clamp01(subS * 1.4),
          transform: `translateY(${(1 - subS) * 20}px)`,
        }}
      >
        全端原生 · 端到端加密 AI 工作台
      </div>

      <div
        style={{
          marginTop: 46,
          display: "flex",
          flexWrap: "wrap",
          justifyContent: "center",
          gap: 12,
          maxWidth: 780,
          opacity: clamp01(pillsS * 1.4),
          transform: `translateY(${(1 - pillsS) * 16}px)`,
        }}
      >
        {["Android Native", "macOS", "Linux", "E2EE", "MIT Open Source"].map((tag) => (
          <div
            key={tag}
            style={{
              padding: "10px 20px",
              borderRadius: 99,
              backgroundColor: "rgba(255,255,255,0.06)",
              border: "1px solid rgba(255,255,255,0.12)",
              fontFamily: FONT_MONO,
              fontSize: 16,
              fontWeight: 600,
              color: "#D9DDE8",
            }}
          >
            {tag}
          </div>
        ))}
      </div>
    </AbsoluteFill>
  );
};
