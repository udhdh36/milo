import React from "react";
import { AbsoluteFill, OffthreadVideo, staticFile } from "remotion";
import { beatPulse, clamp01, uiSpring } from "../beat";
import { FONT_MONO, FONT_SANS } from "../theme";

/** Ultra-clean 3:4 (1080x1440) Studio Stage modeled directly after the user's 11318.jpg reference:
 *  - Giant flagship titanium phone dead-center filling ~86% of canvas height (574x1236 bezel, 540x1200 9:20 screen)
 *  - Realistic grounded contact shadow directly beneath phone bottom
 *  - Pure studio Porcelain (#FFFFFF) or Obsidian (#0A0A0D) backdrop — zero visual clutter
 *  - Optional sleek top/bottom minimalist kinetic tag cleanly outside the phone bezel
 */
export const RealPhoneStage: React.FC<{
  videoSrc: string;
  startFrom?: number; // frames at 60fps
  playbackRate?: number;
  globalFrame: number;
  localFrame: number;
  isDark?: boolean;
  topTag?: string;
  bottomLabel?: string;
  scale?: number;
  translateY?: number;
  rotateY?: number;
  rotateX?: number;
  beatBounce?: number;
  accentDot?: string;
}> = ({
  videoSrc,
  startFrom = 0,
  playbackRate = 1,
  globalFrame,
  localFrame,
  isDark = false,
  topTag,
  bottomLabel,
  scale = 1,
  translateY = 0,
  rotateY = 0,
  rotateX = 0,
  beatBounce = 0.01,
  accentDot,
}) => {
  const pulse = beatPulse(globalFrame, 5.2);
  const tagSpring = uiSpring(localFrame, 2, { damping: 18, stiffness: 220 });
  const bg = isDark ? "#0A0A0D" : "#FFFFFF";
  const textPrimary = isDark ? "#F4F4F7" : "#0D0D0F";
  const textMuted = isDark ? "rgba(255,255,255,0.52)" : "rgba(0,0,0,0.46)";
  const pillBg = isDark ? "rgba(255,255,255,0.07)" : "#F4F4F7";
  const pillBorder = isDark ? "rgba(255,255,255,0.12)" : "rgba(0,0,0,0.07)";

  const finalScale = scale * (1 + pulse * beatBounce);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: bg,
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        overflow: "hidden",
        fontFamily: FONT_SANS,
      }}
    >
      {/* Subtle beat-reactive ambient studio glow behind phone (whisper-clean on pure white!) */}
      <div
        style={{
          position: "absolute",
          width: 900,
          height: 900,
          borderRadius: 999,
          background: isDark
            ? `radial-gradient(circle, ${accentDot ?? "#6366F1"} 0%, transparent 68%)`
            : `radial-gradient(circle, ${accentDot ?? "#181920"} 0%, transparent 68%)`,
          opacity: isDark ? 0.14 + pulse * 0.08 : 0.045 + pulse * 0.035,
          transform: `scale(${1 + pulse * 0.035})`,
          pointerEvents: "none",
        }}
      />

      {/* Minimalist Top Kicker Pill (cleanly above bezel, never overlapping phone) */}
      {topTag && (
        <div
          style={{
            position: "absolute",
            top: 34,
            display: "inline-flex",
            alignItems: "center",
            gap: 10,
            padding: "9px 20px",
            borderRadius: 999,
            backgroundColor: pillBg,
            border: `1px solid ${pillBorder}`,
            fontSize: 20,
            fontWeight: 650,
            letterSpacing: "-0.01em",
            color: textPrimary,
            opacity: clamp01(tagSpring * 1.4),
            transform: `translateY(${(1 - tagSpring) * -14}px)`,
            zIndex: 20,
          }}
        >
          <span
            style={{
              width: 8,
              height: 8,
              borderRadius: 99,
              backgroundColor: accentDot ?? (isDark ? "#34D399" : "#111216"),
              opacity: 0.65 + pulse * 0.35,
            }}
          />
          <span>{topTag}</span>
        </div>
      )}

      {/* Grounded Studio Floor Contact Shadow (exact 11318.jpg feel!) */}
      <div
        style={{
          position: "absolute",
          bottom: 72,
          width: 470,
          height: 36,
          borderRadius: "50%",
          background: isDark
            ? "radial-gradient(ellipse at center, rgba(0,0,0,0.88) 0%, transparent 72%)"
            : "radial-gradient(ellipse at center, rgba(15,18,30,0.28) 0%, rgba(15,18,30,0.08) 45%, transparent 75%)",
          filter: "blur(8px)",
          transform: `scale(${finalScale})`,
          pointerEvents: "none",
        }}
      />

      {/* Centered Giant Flagship Titanium Phone (574 x 1236 outer | 540 x 1200 inner 9:20) */}
      <div
        style={{
          perspective: 1800,
          marginTop: topTag ? 22 : 0,
          marginBottom: bottomLabel ? 18 : 0,
        }}
      >
        <div
          style={{
            width: 572,
            height: 1232,
            borderRadius: 68,
            padding: 16,
            position: "relative",
            background:
              "linear-gradient(145deg, #4B4F5E 0%, #1B1C22 26%, #0D0E12 52%, #393D4B 100%)",
            boxShadow: isDark
              ? "0 44px 100px rgba(0,0,0,0.85), 0 0 0 1.5px rgba(255,255,255,0.16), inset 0 1px 1px rgba(255,255,255,0.34)"
              : "0 36px 86px rgba(15,18,30,0.18), 0 10px 26px rgba(15,18,30,0.10), 0 0 0 1.5px rgba(0,0,0,0.16), inset 0 1.5px 1px rgba(255,255,255,0.55)",
            transform: `translate3d(0, ${translateY}px, 0) scale(${finalScale}) rotateY(${rotateY}deg) rotateX(${rotateX}deg)`,
          }}
        >
          {/* Side hardware buttons */}
          <div
            style={{
              position: "absolute",
              right: -4,
              top: 255,
              width: 4,
              height: 76,
              borderRadius: "0 4px 4px 0",
              background: "#3C404E",
            }}
          />
          <div
            style={{
              position: "absolute",
              right: -4,
              top: 365,
              width: 4,
              height: 128,
              borderRadius: "0 4px 4px 0",
              background: "#3C404E",
            }}
          />

          {/* Inner Crisp 540x1200 (Exact 1:2 Retina scale of 1080x2400 real capture!) */}
          <div
            style={{
              width: 540,
              height: 1200,
              borderRadius: 53,
              overflow: "hidden",
              position: "relative",
              backgroundColor: isDark ? "#0B0B0E" : "#F5F5F7",
              boxShadow: "inset 0 0 0 1px rgba(0,0,0,0.35)",
            }}
          >
            <OffthreadVideo
              src={staticFile(videoSrc)}
              startFrom={startFrom}
              playbackRate={playbackRate}
              muted
              style={{
                width: 540,
                height: 1200,
                objectFit: "cover",
                display: "block",
              }}
            />

            {/* Subtle punch-hole camera dot aligned with Pixel 7 top bar */}
            <div
              style={{
                position: "absolute",
                top: 15,
                left: "50%",
                transform: "translateX(-50%)",
                width: 21,
                height: 21,
                borderRadius: 99,
                backgroundColor: "#060608",
                boxShadow: "0 0 0 1.5px rgba(255,255,255,0.08)",
                pointerEvents: "none",
              }}
            />

            {/* Delicate glass edge specular sheen */}
            <div
              style={{
                position: "absolute",
                inset: 0,
                background: `linear-gradient(120deg, transparent 22%, rgba(255,255,255,${
                  isDark ? 0.035 : 0.08
                }) 36%, transparent 50%)`,
                pointerEvents: "none",
              }}
            />
          </div>
        </div>
      </div>

      {/* Optional Minimal Bottom Subtitle / Cue */}
      {bottomLabel && (
        <div
          style={{
            position: "absolute",
            bottom: 26,
            fontFamily: FONT_MONO,
            fontSize: 15,
            fontWeight: 600,
            letterSpacing: "0.10em",
            color: textMuted,
            opacity: clamp01(tagSpring * 1.3),
          }}
        >
          {bottomLabel}
        </div>
      )}
    </AbsoluteFill>
  );
};
