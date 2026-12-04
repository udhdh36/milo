import React from "react";
import { AbsoluteFill, OffthreadVideo, staticFile } from "remotion";
import { appleSpring, beatGlow, clamp01, easeInOutCubic, lerp } from "../appleBeat";
import { FONT_SANS } from "../theme";

export interface CameraMotion {
  scaleFrom: number;
  scaleTo: number;
  panXFrom?: number;
  panXTo?: number;
  panYFrom?: number;
  panYTo?: number;
  rotateYFrom?: number;
  rotateYTo?: number;
  rotateXFrom?: number;
  rotateXTo?: number;
  /** Optional frame window [start, end] inside local clip for camera move; defaults to full clip */
  moveRange?: [number, number];
}

/** Museum-grade Flagship Titanium Hardware Shell (540x1200 inner Retina 1:2 of 1080x2400).
 *  At up to 1.85x macro zoom, the 1080x2400 real capture stays razor-sharp with zero softness!
 */
export const TitaniumPhoneFrame: React.FC<{
  videoSrc: string;
  clipOffsetFrames?: number;
  isDark?: boolean;
  glintProgress?: number; // 0..1 diagonal specular light sweep
  showCameraDot?: boolean;
  style?: React.CSSProperties;
}> = ({
  videoSrc,
  clipOffsetFrames = 0,
  isDark = false,
  glintProgress = 0.35,
  showCameraDot = true,
  style,
}) => {
  const sheenPos = lerp(-35, 135, clamp01(glintProgress));
  return (
    <div
      style={{
        width: 572,
        height: 1232,
        borderRadius: 68,
        padding: 16,
        position: "relative",
        background: isDark
          ? "linear-gradient(148deg, #525666 0%, #1F212A 24%, #0B0C10 54%, #3A3E4C 100%)"
          : "linear-gradient(148deg, #626675 0%, #24262E 24%, #101116 54%, #454958 100%)",
        boxShadow: isDark
          ? "0 48px 110px rgba(0,0,0,0.92), 0 0 0 1.5px rgba(255,255,255,0.16), inset 0 1.5px 1px rgba(255,255,255,0.34)"
          : "0 38px 92px rgba(15,18,28,0.16), 0 12px 28px rgba(15,18,28,0.08), 0 0 0 1.5px rgba(0,0,0,0.14), inset 0 1.5px 1.5px rgba(255,255,255,0.52)",
        ...style,
      }}
    >
      {/* Precision titanium side buttons */}
      <div
        style={{
          position: "absolute",
          right: -4,
          top: 252,
          width: 4,
          height: 76,
          borderRadius: "0 4px 4px 0",
          background: "linear-gradient(180deg, #595D6D 0%, #2E313B 100%)",
        }}
      />
      <div
        style={{
          position: "absolute",
          right: -4,
          top: 364,
          width: 4,
          height: 126,
          borderRadius: "0 4px 4px 0",
          background: "linear-gradient(180deg, #595D6D 0%, #2E313B 100%)",
        }}
      />

      {/* Inner Crisp 540x1200 Display (Exact 1:1 60fps real footage!) */}
      <div
        style={{
          width: 540,
          height: 1200,
          borderRadius: 53,
          overflow: "hidden",
          position: "relative",
          backgroundColor: isDark ? "#181818" : "#F9F9F9",
          boxShadow: "inset 0 0 0 1px rgba(0,0,0,0.34)",
        }}
      >
        <OffthreadVideo
          src={staticFile(videoSrc)}
          startFrom={clipOffsetFrames}
          playbackRate={1}
          muted
          style={{
            width: 540,
            height: 1200,
            objectFit: "cover",
            display: "block",
          }}
        />

        {/* Authentic Pixel 7 top-center punch-hole lens */}
        {showCameraDot && (
          <div
            style={{
              position: "absolute",
              top: 15,
              left: "50%",
              transform: "translateX(-50%)",
              width: 20,
              height: 20,
              borderRadius: 99,
              backgroundColor: "#050507",
              boxShadow: "0 0 0 1.5px rgba(255,255,255,0.08)",
              pointerEvents: "none",
            }}
          />
        )}

        {/* Delicate moving specular glass highlight across bevel */}
        <div
          style={{
            position: "absolute",
            inset: 0,
            background: `linear-gradient(118deg, transparent ${sheenPos - 14}%, rgba(255,255,255,${
              isDark ? 0.045 : 0.095
            }) ${sheenPos}%, transparent ${sheenPos + 14}%)`,
            pointerEvents: "none",
          }}
        />
      </div>
    </div>
  );
};

/** Apple Keynote Single-Phone Motion-Control Stage:
 *  - ZERO small text, ZERO badges, ZERO telemetry bars
 *  - Optional single clean bold 2-5 char editorial headline floating in negative space
 *  - Supports seamless Hero <-> Macro camera choreography + live Porcelain <-> Obsidian canvas flip
 */
export const ApplePhoneStage: React.FC<{
  videoSrc: string;
  clipOffsetFrames?: number;
  localFrame: number;
  globalFrame: number;
  durationFrames: number;
  headline?: string;
  darkHeadline?: string;
  isDark?: boolean;
  /** Optional local frame where studio backdrop flips Porcelain -> Obsidian (12f smooth morph!) */
  flipDarkAtFrame?: number;
  /** Optional headline fade-out frame (e.g. before a dramatic macro zoom-in) */
  headlineFadeOutAt?: number;
  camera: CameraMotion;
  entryStyle?: "rise" | "cut" | "glideLeft" | "glideRight";
  ambientTint?: string;
}> = ({
  videoSrc,
  clipOffsetFrames = 0,
  localFrame,
  globalFrame,
  durationFrames,
  headline,
  darkHeadline,
  isDark = false,
  flipDarkAtFrame,
  headlineFadeOutAt,
  camera,
  entryStyle = "rise",
  ambientTint,
}) => {
  const glow = beatGlow(globalFrame, 4.5);

  // Smooth Porcelain (0) <-> Obsidian (1) canvas morph
  const darkT =
    flipDarkAtFrame !== undefined
      ? easeInOutCubic((localFrame - flipDarkAtFrame) / 14)
      : isDark
      ? 1
      : 0;

  // Motion-control camera interpolation
  const [mStart, mEnd] = camera.moveRange ?? [0, durationFrames];
  const camT = easeInOutCubic((localFrame - mStart) / Math.max(1, mEnd - mStart));

  const scale = lerp(camera.scaleFrom, camera.scaleTo, camT);
  const panX = lerp(camera.panXFrom ?? 0, camera.panXTo ?? 0, camT);
  const panY = lerp(camera.panYFrom ?? 0, camera.panYTo ?? 0, camT);
  const rotY = lerp(camera.rotateYFrom ?? 0, camera.rotateYTo ?? 0, camT);
  const rotX = lerp(camera.rotateXFrom ?? 0, camera.rotateXTo ?? 0, camT);

  // Snappy spring entry without bounce-jitter
  const enterS =
    entryStyle === "cut"
      ? 1
      : appleSpring(localFrame, 0, { damping: 22, stiffness: 210, mass: 0.85 });
  const enterY = entryStyle === "rise" ? (1 - enterS) * 72 : 0;
  const enterX =
    entryStyle === "glideLeft"
      ? (1 - enterS) * 110
      : entryStyle === "glideRight"
      ? (1 - enterS) * -110
      : 0;

  // Delicate impact scale breathe right when dark mode flips
  const flipBump =
    flipDarkAtFrame !== undefined &&
    localFrame >= flipDarkAtFrame &&
    localFrame < flipDarkAtFrame + 24
      ? Math.exp(-(localFrame - flipDarkAtFrame) * 0.16) * 0.018
      : 0;

  // Studio background RGB interpolation (#FFFFFF <-> #050507)
  const bgR = Math.round(lerp(255, 5, darkT));
  const bgG = Math.round(lerp(255, 5, darkT));
  const bgB = Math.round(lerp(255, 7, darkT));
  const bgColor = `rgb(${bgR}, ${bgG}, ${bgB})`;

  // Text ink interpolation (#0A0A0C <-> #F5F5F7)
  const txR = Math.round(lerp(10, 245, darkT));
  const txG = Math.round(lerp(10, 245, darkT));
  const txB = Math.round(lerp(12, 247, darkT));
  const inkColor = `rgb(${txR}, ${txG}, ${txB})`;

  // Editorial headline entrance + optional fade out before macro zoom
  // Automatic bezel-clearance dissolve guarantees headline NEVER collides with phone top bezel!
  const headIn = appleSpring(localFrame, 2, { damping: 24, stiffness: 250 });
  const headOut =
    headlineFadeOutAt !== undefined
      ? 1 - easeInOutCubic((localFrame - headlineFadeOutAt) / 14)
      : clamp01((durationFrames - localFrame) / 10);
  const activeHeadline =
    flipDarkAtFrame !== undefined && localFrame >= flipDarkAtFrame + 4 && darkHeadline
      ? darkHeadline
      : headline;
  const phoneTopY = (activeHeadline ? 748 : 720) + panY + enterY - 616 * (scale + flipBump);
  const clearanceFade = clamp01((phoneTopY - 108) / 38);
  const headOpacity = clamp01(headIn * 1.4) * headOut * clearanceFade;

  // Contact shadow softens naturally during macro zoom
  const shadowOpacity = clamp01(1 - (scale - 1.04) * 3.5);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: bgColor,
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        overflow: "hidden",
        fontFamily: FONT_SANS,
      }}
    >
      {/* Whisper-subtle studio radial ambient depth (beat-reactive luminance only!) */}
      <div
        style={{
          position: "absolute",
          width: 1080,
          height: 1080,
          borderRadius: 999,
          background:
            darkT > 0.5
              ? `radial-gradient(circle, ${ambientTint ?? "rgba(180,195,255,0.22)"} 0%, transparent 66%)`
              : `radial-gradient(circle, ${ambientTint ?? "rgba(15,18,30,0.06)"} 0%, transparent 68%)`,
          opacity: darkT > 0.5 ? 0.5 + glow * 0.25 : 0.65 + glow * 0.2,
          pointerEvents: "none",
        }}
      />

      {/* Single Ultra-Clean Apple Editorial Headline (MAX 2-5 chars, ZERO small text!) */}
      {activeHeadline && headOpacity > 0.01 && (
        <div
          style={{
            position: "absolute",
            top: 44,
            fontSize: 48,
            fontWeight: 700,
            letterSpacing: "-0.03em",
            lineHeight: 1.05,
            color: inkColor,
            opacity: headOpacity,
            transform: `translate3d(0, ${(1 - headIn) * -16}px, 0)`,
            zIndex: 30,
            textAlign: "center",
          }}
        >
          {activeHeadline}
        </div>
      )}

      {/* Grounded Studio Floor Contact Shadow */}
      {shadowOpacity > 0.02 && (
        <div
          style={{
            position: "absolute",
            bottom: 46,
            width: 468,
            height: 36,
            borderRadius: "50%",
            background:
              darkT > 0.5
                ? "radial-gradient(ellipse at center, rgba(0,0,0,0.92) 0%, transparent 72%)"
                : "radial-gradient(ellipse at center, rgba(15,18,28,0.24) 0%, rgba(15,18,28,0.06) 50%, transparent 78%)",
            filter: "blur(9px)",
            opacity: shadowOpacity * enterS,
            transform: `translate3d(${panX * 0.4}px, 0, 0) scale(${scale})`,
            pointerEvents: "none",
          }}
        />
      )}

      {/* 3D Motion-Control Flagship Titanium Phone */}
      <div
        style={{
          perspective: 2000,
          marginTop: activeHeadline ? 56 : 0,
        }}
      >
        <div
          style={{
            transform: `translate3d(${panX + enterX}px, ${panY + enterY}px, 0) scale(${
              scale + flipBump
            }) rotateY(${rotY}deg) rotateX(${rotX}deg)`,
            transformOrigin: "center center",
          }}
        >
          <TitaniumPhoneFrame
            videoSrc={videoSrc}
            clipOffsetFrames={clipOffsetFrames}
            isDark={darkT > 0.5}
            glintProgress={0.18 + (localFrame / Math.max(1, durationFrames)) * 0.64}
          />
        </div>
      </div>
    </AbsoluteFill>
  );
};

/** Apple Keynote Dual-Phone Hero Climax:
 *  Left Phone (Porcelain Light Chat) + Right Phone (Obsidian Dark Panel)
 *  gliding in opposing parallax across a sleek dual-tone studio canvas!
 */
export const AppleDualPhoneStage: React.FC<{
  leftVideoSrc: string;
  rightVideoSrc: string;
  leftOffsetFrames?: number;
  rightOffsetFrames?: number;
  localFrame: number;
  globalFrame: number;
  durationFrames: number;
}> = ({
  leftVideoSrc,
  rightVideoSrc,
  leftOffsetFrames = 0,
  rightOffsetFrames = 0,
  localFrame,
  globalFrame,
  durationFrames,
}) => {
  const s = appleSpring(localFrame, 0, { damping: 22, stiffness: 195, mass: 0.9 });
  const drift = easeInOutCubic(localFrame / Math.max(1, durationFrames));
  const glow = beatGlow(globalFrame, 4.0);

  // Subtle opposing vertical parallax float + gradual push-in
  const leftY = lerp(52, -14, s) + lerp(16, -16, drift);
  const rightY = lerp(-52, 22, s) + lerp(-16, 16, drift);
  const leftX = lerp(-340, -238, s);
  const rightX = lerp(340, 238, s);
  const heroScale = lerp(0.75, 0.79, drift);

  const headIn = appleSpring(localFrame, 6, { damping: 24, stiffness: 220 });
  const exitFade = clamp01((durationFrames - localFrame) / 14);

  return (
    <AbsoluteFill
      style={{
        background:
          "linear-gradient(96deg, #F6F6F8 0%, #EFF1F4 49.7%, #08090C 50.3%, #050507 100%)",
        display: "flex",
        alignItems: "center",
        justifyContent: "center",
        overflow: "hidden",
        fontFamily: FONT_SANS,
        opacity: exitFade,
      }}
    >
      {/* Subtle center seam luminous glow */}
      <div
        style={{
          position: "absolute",
          width: 440,
          height: 1440,
          background:
            "radial-gradient(ellipse at center, rgba(255,255,255,0.12) 0%, transparent 70%)",
          opacity: 0.35 + glow * 0.25,
          pointerEvents: "none",
        }}
      />

      {/* Split Editorial Dual Headline: Centered cleanly in each half for 100% razor contrast */}
      <div
        style={{
          position: "absolute",
          top: 64,
          left: 0,
          right: 0,
          display: "flex",
          fontSize: 58,
          fontWeight: 800,
          letterSpacing: "-0.04em",
          opacity: clamp01(headIn * 1.4),
          transform: `translate3d(0, ${(1 - headIn) * -18}px, 0)`,
          zIndex: 30,
        }}
      >
        <div style={{ width: "50%", textAlign: "center", color: "#0A0A0C", paddingRight: 18 }}>
          瓷白
        </div>
        <div style={{ width: "50%", textAlign: "center", color: "#FFFFFF", paddingLeft: 18 }}>
          曜黑
        </div>
      </div>

      {/* Left Phone — Porcelain Light */}
      <div
        style={{
          position: "absolute",
          perspective: 1800,
          zIndex: 12,
          marginTop: 72,
        }}
      >
        <div
          style={{
            transform: `translate3d(${leftX}px, ${leftY}px, 0) scale(${heroScale}) rotateY(9deg) rotateZ(-1.5deg)`,
          }}
        >
          <TitaniumPhoneFrame
            videoSrc={leftVideoSrc}
            clipOffsetFrames={leftOffsetFrames}
            isDark={false}
            glintProgress={0.2 + drift * 0.5}
          />
        </div>
      </div>

      {/* Right Phone — Obsidian Dark */}
      <div
        style={{
          position: "absolute",
          perspective: 1800,
          zIndex: 14,
          marginTop: 72,
        }}
      >
        <div
          style={{
            transform: `translate3d(${rightX}px, ${rightY}px, 0) scale(${heroScale}) rotateY(-9deg) rotateZ(1.5deg)`,
          }}
        >
          <TitaniumPhoneFrame
            videoSrc={rightVideoSrc}
            clipOffsetFrames={rightOffsetFrames}
            isDark={true}
            glintProgress={0.8 - drift * 0.5}
          />
        </div>
      </div>
    </AbsoluteFill>
  );
};
