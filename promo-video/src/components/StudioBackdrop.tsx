import React from "react";
import { AbsoluteFill } from "remotion";
import { beatPulse } from "../beat";
import { FONT_MONO, FONT_SANS, OBSIDIAN, PORCELAIN } from "../theme";

export const StudioBackdrop: React.FC<{
  globalFrame: number;
  isDark: boolean;
  accentGlow?: string;
  glowX?: string;
  glowY?: string;
  hudTag?: string;
  energy?: number; // 0..1 for subtle live corner waveform bars
  showGrid?: boolean;
}> = ({
  globalFrame,
  isDark,
  accentGlow,
  glowX = "68%",
  glowY = "50%",
  hudTag,
  energy = 0.6,
  showGrid = true,
}) => {
  const p = isDark ? OBSIDIAN : PORCELAIN;
  const pulse = beatPulse(globalFrame, 4.8) * energy;
  const glowColor =
    accentGlow ?? (isDark ? "rgba(125, 145, 255, 0.16)" : "rgba(24, 25, 32, 0.06)");

  return (
    <AbsoluteFill
      style={{
        backgroundColor: p.bgPrimary,
        overflow: "hidden",
        fontFamily: FONT_SANS,
      }}
    >
      {/* Subtle architectural hairline grid */}
      {showGrid && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundImage: isDark
              ? "linear-gradient(rgba(255,255,255,0.032) 1px, transparent 1px), linear-gradient(90deg, rgba(255,255,255,0.032) 1px, transparent 1px)"
              : "linear-gradient(rgba(0,0,0,0.035) 1px, transparent 1px), linear-gradient(90deg, rgba(0,0,0,0.035) 1px, transparent 1px)",
            backgroundSize: "96px 96px",
            maskImage:
              "radial-gradient(ellipse 85% 85% at 50% 50%, black 35%, transparent 100%)",
          }}
        />
      )}

      {/* Beat-reactive volumetric studio spotlight */}
      <div
        style={{
          position: "absolute",
          inset: -120,
          background: `radial-gradient(circle 680px at ${glowX} ${glowY}, ${glowColor}, transparent 72%)`,
          opacity: 0.72 + pulse * 0.38,
          transform: `scale(${1 + pulse * 0.035})`,
        }}
      />

      {/* Minimal top-left / top-right Quiet Luxury telemetry bar */}
      {hudTag && (
        <>
          <div
            style={{
              position: "absolute",
              top: 44,
              left: 72,
              display: "flex",
              alignItems: "center",
              gap: 12,
              fontFamily: FONT_MONO,
              fontSize: 13,
              letterSpacing: "0.14em",
              color: p.textMuted,
              textTransform: "uppercase",
            }}
          >
            <span
              style={{
                width: 7,
                height: 7,
                borderRadius: 99,
                backgroundColor: isDark ? "#34D399" : "#181920",
                opacity: 0.55 + pulse * 0.45,
                boxShadow: isDark ? "0 0 12px rgba(52,211,153,0.7)" : "none",
              }}
            />
            <span>MILO · MOBILE</span>
            <span style={{ opacity: 0.35 }}>/</span>
            <span style={{ color: p.textSecondary }}>{hudTag}</span>
          </div>

          {/* Subtle live audio rhythm indicator bars (top-right) */}
          <div
            style={{
              position: "absolute",
              top: 46,
              right: 72,
              display: "flex",
              alignItems: "center",
              gap: 4,
              height: 18,
            }}
          >
            {[0.65, 1.0, 0.78, 0.92, 0.55].map((w, i) => {
              const wave =
                0.22 +
                energy *
                  (0.25 +
                    0.55 *
                      Math.abs(
                        Math.sin(globalFrame * 0.22 + i * 1.15)
                      ) *
                      (0.5 + 0.5 * pulse));
              return (
                <div
                  key={i}
                  style={{
                    width: 3,
                    height: Math.max(4, Math.round(18 * w * wave)),
                    borderRadius: 2,
                    backgroundColor: p.textMuted,
                    opacity: 0.45 + energy * 0.35,
                  }}
                />
              );
            })}
          </div>
        </>
      )}
    </AbsoluteFill>
  );
};

export const KineticHeadline: React.FC<{
  eyebrow?: string;
  lines: string[];
  subtitle?: string;
  isDark: boolean;
  progress: number; // 0..1 spring
  accentColor?: string;
  align?: "left" | "center";
  size?: number;
}> = ({
  eyebrow,
  lines,
  subtitle,
  isDark,
  progress,
  accentColor,
  align = "left",
  size = 86,
}) => {
  const p = isDark ? OBSIDIAN : PORCELAIN;
  return (
    <div
      style={{
        display: "flex",
        flexDirection: "column",
        alignItems: align === "center" ? "center" : "flex-start",
        textAlign: align,
        fontFamily: FONT_SANS,
      }}
    >
      {eyebrow && (
        <div
          style={{
            display: "inline-flex",
            alignItems: "center",
            gap: 8,
            padding: "7px 15px",
            borderRadius: 999,
            border: `1px solid ${p.borderStrong}`,
            backgroundColor: isDark
              ? "rgba(255,255,255,0.05)"
              : "rgba(255,255,255,0.85)",
            fontFamily: FONT_MONO,
            fontSize: 13,
            fontWeight: 600,
            letterSpacing: "0.08em",
            color: accentColor ?? p.textSecondary,
            marginBottom: 24,
            opacity: progress,
            transform: `translateY(${(1 - progress) * 16}px)`,
          }}
        >
          {eyebrow}
        </div>
      )}

      {lines.map((line, idx) => {
        const y = (1 - progress) * (46 + idx * 14);
        return (
          <div key={idx} style={{ overflow: "hidden", paddingBottom: 4 }}>
            <div
              style={{
                fontSize: size,
                fontWeight: 750,
                lineHeight: 1.08,
                letterSpacing: "-0.035em",
                color: p.textPrimary,
                transform: `translateY(${y}px)`,
                opacity: Math.min(1, progress * 1.25),
              }}
            >
              {line}
            </div>
          </div>
        );
      })}

      {subtitle && (
        <div
          style={{
            marginTop: 22,
            fontSize: 22,
            fontWeight: 450,
            lineHeight: 1.5,
            color: p.textSecondary,
            maxWidth: 580,
            opacity: Math.max(0, (progress - 0.18) / 0.82),
            transform: `translateY(${(1 - progress) * 18}px)`,
          }}
        >
          {subtitle}
        </div>
      )}
    </div>
  );
};
