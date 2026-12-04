import React from "react";
import { AbsoluteFill, interpolate, useCurrentFrame } from "remotion";
import { beatPulse, clamp01, uiSpring } from "../beat";
import { MiloMascot } from "../components/MiloIcon";
import { StudioBackdrop } from "../components/StudioBackdrop";
import { FONT_MONO, FONT_SANS } from "../theme";

/** Act 5 (Frames 2250..2700 | 0:37.50 - 0:45.00) — QUIET LUXURY OUTRO & LOGO RESOLVE
 *  Bar 21-22: Smooth glide to Obsidian center lockup
 *  Bar 24 Beat 1 (f=338 | global 2588 | 43.125s): Final signature mascot wink synced to crystalline chime!
 */
export const Act5Outro: React.FC = () => {
  const f = useCurrentFrame(); // 0..450
  const globalFrame = 2250 + f;

  const iconS = uiSpring(f, 8, { damping: 16, stiffness: 165 });
  const titleS = uiSpring(f, 24, { damping: 18, stiffness: 175 });
  const subS = uiSpring(f, 44, { damping: 18, stiffness: 170 });
  const pillsS = uiSpring(f, 68, { damping: 18, stiffness: 165 });

  // Gentle wind-down energy across Bar 21-22, serene hold across Bar 23-24
  const outroEnergy = interpolate(f, [0, 180], [0.55, 0.08], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const pulse = beatPulse(globalFrame, 3.8) * outroEnergy;

  // Signature right-eye playful wink synced to final chime at f=338 (43.125s)!
  const winkDist = Math.abs(f - 344);
  const rightEyeScaleY =
    winkDist < 8 ? interpolate(winkDist, [0, 8], [0.1, 1]) : 1;
  const winkBloom =
    f >= 338 && f < 395 ? Math.exp(-(f - 338) * 0.065) : 0;

  // Silky fade-to-obsidian at the very end (44.3s -> 45.0s)
  const endFade = interpolate(f, [415, 449], [1, 0], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });

  return (
    <AbsoluteFill>
      <StudioBackdrop
        globalFrame={globalFrame}
        isDark={true}
        accentGlow="rgba(228, 231, 239, 0.14)"
        glowX="50%"
        glowY="44%"
        energy={outroEnergy}
        showGrid={true}
      />

      <AbsoluteFill
        style={{
          display: "flex",
          flexDirection: "column",
          alignItems: "center",
          justifyContent: "center",
          fontFamily: FONT_SANS,
          opacity: endFade,
        }}
      >
        {/* Centered Gleaming Milo Mascot App Icon */}
        <div
          style={{
            position: "relative",
            marginBottom: 38,
            transform: `scale(${0.78 + 0.22 * iconS + pulse * 0.025 + winkBloom * 0.035})`,
            opacity: clamp01(iconS * 1.4),
          }}
        >
          <div
            style={{
              position: "absolute",
              inset: -52,
              borderRadius: 999,
              background:
                "radial-gradient(circle, rgba(255,255,255,0.18) 0%, transparent 70%)",
              opacity: 0.45 + winkBloom * 0.55,
            }}
          />
          <div
            style={{
              width: 196,
              height: 196,
              borderRadius: 50,
              background: "linear-gradient(155deg, #252731 0%, #111218 100%)",
              border: "1.5px solid rgba(255,255,255,0.16)",
              boxShadow:
                "0 36px 96px rgba(0,0,0,0.82), inset 0 1px 0 rgba(255,255,255,0.28)",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
            }}
          >
            <MiloMascot
              size={142}
              leftEyeScaleY={1}
              rightEyeScaleY={rightEyeScaleY}
              eyeGlow={0.35 + winkBloom * 0.8}
              uid="outro-mascot"
            />
          </div>
        </div>

        {/* Main Brand Title */}
        <div
          style={{
            fontSize: 112,
            fontWeight: 800,
            letterSpacing: "-0.048em",
            lineHeight: 1.0,
            color: "#FFFFFF",
            transform: `translateY(${(1 - titleS) * 32}px)`,
            opacity: clamp01(titleS * 1.3),
          }}
        >
          Milo
        </div>

        {/* Tagline */}
        <div
          style={{
            marginTop: 20,
            fontSize: 30,
            fontWeight: 500,
            letterSpacing: "0.02em",
            color: "#A2A7B5",
            transform: `translateY(${(1 - subS) * 22}px)`,
            opacity: clamp01(subS * 1.3),
          }}
        >
          全端原生 · 端到端加密的跨设备 AI 工作台
        </div>

        {/* Platform & Tech Spec Pills */}
        <div
          style={{
            marginTop: 42,
            display: "flex",
            gap: 12,
            alignItems: "center",
            transform: `translateY(${(1 - pillsS) * 18}px)`,
            opacity: clamp01(pillsS * 1.3),
          }}
        >
          {[
            "Android Native",
            "macOS SwiftUI",
            "Linux GTK 4",
            "Go Daemon",
            "Noise_NK-v2 E2EE",
            "MIT Open Source",
          ].map((tag) => (
            <div
              key={tag}
              style={{
                padding: "9px 17px",
                borderRadius: 99,
                backgroundColor: "rgba(255,255,255,0.055)",
                border: "1px solid rgba(255,255,255,0.11)",
                fontFamily: FONT_MONO,
                fontSize: 13.5,
                fontWeight: 600,
                color: "#D9DDE8",
              }}
            >
              {tag}
            </div>
          ))}
        </div>
      </AbsoluteFill>
    </AbsoluteFill>
  );
};
