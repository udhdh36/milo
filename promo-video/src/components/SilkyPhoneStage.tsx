import React from "react";
import { AbsoluteFill, OffthreadVideo, Sequence, staticFile, useCurrentFrame } from "remotion";
import { clamp01, easeInOutCubic } from "../beat";
import { FONT_MONO, FONT_SANS } from "../theme";

export interface RealClipSegment {
  id: string;
  videoSrc: string;
  startFrame: number; // global timeline frame where this clip begins
  durationFrames: number; // duration on timeline (always 1:1 playbackRate = 1.0 -> zero stutter!)
  clipOffsetFrames?: number; // trim start inside source mp4 (60fps frames)
  topTag: string;
  bottomLabel: string;
  accentColor: string;
  isDark?: boolean;
  /** Optional local frame within this segment where the real app flips to Obsidian Dark */
  flipDarkAtLocalFrame?: number;
  darkTopTag?: string;
}

/** Apple-grade, ZERO-JITTER continuous 3:4 (1080x1440) flagship phone stage:
 *  - ONE continuously mounted titanium phone (never unmounts, never shakes, never beat-bounces!)
 *  - Exact 1.0x native 60fps playback of genuine Pixel 7 recordings (zero fractional judder)
 *  - Silky 14-frame cubic cross-dissolve inside the glass display between segments
 *  - Smooth 18-frame studio background morph (#FFFFFF <-> #0A0A0D) synced to live theme toggle
 */
export const SilkyPhoneStage: React.FC<{
  segments: RealClipSegment[];
  stageStartFrame: number;
  stageDurationFrames: number;
}> = ({ segments, stageStartFrame, stageDurationFrames }) => {
  const localStageFrame = useCurrentFrame();
  const globalFrame = stageStartFrame + localStageFrame;

  // Determine active segment & smooth darkness interpolation (0 = pure white, 1 = pure obsidian)
  let activeSeg = segments[0];
  let darkAmount = 0;

  for (let i = 0; i < segments.length; i++) {
    const seg = segments[i];
    const segEnd = seg.startFrame + seg.durationFrames;
    if (globalFrame >= seg.startFrame && globalFrame < segEnd) {
      activeSeg = seg;
      const segLocal = globalFrame - seg.startFrame;
      if (seg.flipDarkAtLocalFrame !== undefined) {
        darkAmount = easeInOutCubic((segLocal - seg.flipDarkAtLocalFrame) / 16);
      } else {
        darkAmount = seg.isDark ? 1 : 0;
      }
      break;
    }
  }

  // Smooth stage entrance (first 24 frames) & smooth exit (last 20 frames)
  const enterT = easeInOutCubic(localStageFrame / 24);
  const exitT = easeInOutCubic((stageDurationFrames - localStageFrame) / 20);
  const stageOpacity = Math.min(enterT, exitT);
  const entryY = (1 - enterT) * 28;

  // Glacially smooth, subtle studio breathing (ZERO high-frequency beat shaking!)
  const calmScale = 0.992 + 0.008 * Math.sin(localStageFrame * 0.028);

  // Smoothly interpolate Studio White (#FFFFFF) <-> Studio Obsidian (#0A0A0D)
  const bgR = Math.round(255 + (10 - 255) * darkAmount);
  const bgG = Math.round(255 + (10 - 255) * darkAmount);
  const bgB = Math.round(255 + (13 - 255) * darkAmount);
  const bgHex = `rgb(${bgR}, ${bgG}, ${bgB})`;

  const pillBg =
    darkAmount > 0.5 ? "rgba(255,255,255,0.08)" : "#F4F4F7";
  const pillBorder =
    darkAmount > 0.5 ? "rgba(255,255,255,0.14)" : "rgba(0,0,0,0.07)";
  const pillText = darkAmount > 0.5 ? "#F4F4F7" : "#0D0D0F";
  const subText =
    darkAmount > 0.5 ? "rgba(255,255,255,0.52)" : "rgba(0,0,0,0.44)";

  const segLocal = globalFrame - activeSeg.startFrame;
  const tagOpacity = Math.min(
    clamp01(segLocal / 12),
    clamp01((activeSeg.durationFrames - segLocal) / 10)
  );
  const displayTag =
    activeSeg.flipDarkAtLocalFrame !== undefined &&
    segLocal >= activeSeg.flipDarkAtLocalFrame + 4 &&
    activeSeg.darkTopTag
      ? activeSeg.darkTopTag
      : activeSeg.topTag;

  return (
    <AbsoluteFill
      style={{
        backgroundColor: bgHex,
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        overflow: "hidden",
        fontFamily: FONT_SANS,
        opacity: stageOpacity,
      }}
    >
      {/* Clean Minimalist Top Pill (never overlaps bezel, silky fade between acts) */}
      <div
        style={{
          position: "absolute",
          top: 34,
          display: "inline-flex",
          alignItems: "center",
          gap: 10,
          padding: "9px 22px",
          borderRadius: 999,
          backgroundColor: pillBg,
          border: `1px solid ${pillBorder}`,
          fontSize: 20,
          fontWeight: 650,
          letterSpacing: "-0.01em",
          color: pillText,
          opacity: tagOpacity,
          zIndex: 20,
        }}
      >
        <span
          style={{
            width: 8,
            height: 8,
            borderRadius: 99,
            backgroundColor: activeSeg.accentColor,
          }}
        />
        <span>{displayTag}</span>
      </div>

      {/* Grounded Studio Contact Shadow directly under phone base (11318.jpg style) */}
      <div
        style={{
          position: "absolute",
          bottom: 70,
          width: 472,
          height: 36,
          borderRadius: "50%",
          background:
            darkAmount > 0.5
              ? "radial-gradient(ellipse at center, rgba(0,0,0,0.88) 0%, transparent 72%)"
              : "radial-gradient(ellipse at center, rgba(15,18,30,0.24) 0%, rgba(15,18,30,0.07) 48%, transparent 76%)",
          filter: "blur(8px)",
          pointerEvents: "none",
        }}
      />

      {/* ONE Continuously Mounted Rock-Steady Flagship Titanium Phone (572 x 1232) */}
      <div style={{ marginTop: 22, marginBottom: 18 }}>
        <div
          style={{
            width: 572,
            height: 1232,
            borderRadius: 68,
            padding: 16,
            position: "relative",
            background:
              "linear-gradient(145deg, #4B4F5E 0%, #1B1C22 26%, #0D0E12 52%, #393D4B 100%)",
            boxShadow:
              darkAmount > 0.5
                ? "0 44px 100px rgba(0,0,0,0.85), 0 0 0 1.5px rgba(255,255,255,0.16), inset 0 1px 1px rgba(255,255,255,0.34)"
                : "0 34px 82px rgba(15,18,30,0.16), 0 10px 26px rgba(15,18,30,0.08), 0 0 0 1.5px rgba(0,0,0,0.15), inset 0 1.5px 1px rgba(255,255,255,0.55)",
            transform: `translate3d(0, ${entryY}px, 0) scale(${calmScale})`,
          }}
        >
          {/* Hardware Side Buttons */}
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

          {/* Inner Crisp 540x1200 Screen (Exact 1:2 Retina downscale of 1080x2400!) */}
          <div
            style={{
              width: 540,
              height: 1200,
              borderRadius: 53,
              overflow: "hidden",
              position: "relative",
              backgroundColor: darkAmount > 0.5 ? "#0B0B0E" : "#F5F5F7",
              boxShadow: "inset 0 0 0 1px rgba(0,0,0,0.32)",
            }}
          >
            {/* Render active + 12-frame cross-dissolve overlap clip wrapped in Sequence for frame-exact 1:1 playback */}
            {segments.map((seg, idx) => {
              const FADE = 12;
              const start = seg.startFrame;
              const end = seg.startFrame + seg.durationFrames;
              const extendedDur = idx < segments.length - 1 ? seg.durationFrames + FADE : seg.durationFrames;
              if (globalFrame < start || globalFrame >= start + extendedDur) {
                return null;
              }
              const localF = globalFrame - start;
              const inOp = idx === 0 ? 1 : easeInOutCubic(localF / FADE);
              const outOp =
                idx < segments.length - 1 && globalFrame >= end
                  ? 1 - easeInOutCubic((globalFrame - end) / FADE)
                  : 1;
              const opacity = Math.min(inOp, outOp);
              const slideX = idx === 0 ? 0 : (1 - inOp) * 16;

              return (
                <Sequence
                  key={seg.id}
                  from={seg.startFrame - stageStartFrame}
                  durationInFrames={extendedDur}
                  layout="none"
                >
                  <div
                    style={{
                      position: "absolute",
                      inset: 0,
                      opacity,
                      transform: `translate3d(${slideX}px, 0, 0)`,
                      zIndex: idx + 1,
                    }}
                  >
                    <OffthreadVideo
                      src={staticFile(seg.videoSrc)}
                      startFrom={seg.clipOffsetFrames ?? 0}
                      playbackRate={1}
                      muted
                      style={{
                        width: 540,
                        height: 1200,
                        objectFit: "cover",
                        display: "block",
                      }}
                    />
                  </div>
                </Sequence>
              );
            })}

            {/* Subtle punch-hole camera dot */}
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
                zIndex: 50,
              }}
            />

            {/* Delicate glass edge reflection */}
            <div
              style={{
                position: "absolute",
                inset: 0,
                background: `linear-gradient(120deg, transparent 22%, rgba(255,255,255,${
                  darkAmount > 0.5 ? 0.035 : 0.075
                }) 36%, transparent 50%)`,
                pointerEvents: "none",
                zIndex: 52,
              }}
            />
          </div>
        </div>
      </div>

      {/* Minimal Bottom Telemetry Caption */}
      <div
        style={{
          position: "absolute",
          bottom: 26,
          fontFamily: FONT_MONO,
          fontSize: 15,
          fontWeight: 600,
          letterSpacing: "0.10em",
          color: subText,
          opacity: tagOpacity,
        }}
      >
        {activeSeg.bottomLabel}
      </div>
    </AbsoluteFill>
  );
};
