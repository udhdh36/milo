import React from "react";
import { AbsoluteFill, Audio, interpolate, Sequence, staticFile, useCurrentFrame } from "remotion";
import { uiSpring } from "./beat";
import { RealPhoneStage } from "./components/RealPhoneStage";
import { RealBeatFlashCard, RealIntroCard, RealOutroCard } from "./components/RealTitleCard";

/** 3:4 (1080x1440, 60fps, 45.000s, 128 BPM) 100% REAL LIVE DEMO FILM
 *  - Modeled directly on the user's 11318.jpg giant centered phone proportion (3:4 studio stage)
 *  - Uses genuine 60fps Pixel 7 recordings of real Milo Android running live
 *  - Features multi-engine/4-tier permissions, 50-Grokbot Zoo, Tibo drag-to-dock,
 *    Pull-Down Dark Mini-Programs + Prompt Studio modal, Pull-Down Dark Plugin Vault + live toggles,
 *    and live Porcelain <-> Obsidian theme switch synced to the entire studio canvas!
 */

const RealClipSequence: React.FC<{
  videoSrc: string;
  playbackRate?: number;
  startFrom?: number;
  globalStart: number;
  topTag: string;
  bottomLabel?: string;
  isDark?: boolean;
  accentDot?: string;
  entryTilt?: number;
  pushZoom?: [number, number];
  flipDarkAtLocalFrame?: number;
  darkTopTag?: string;
}> = ({
  videoSrc,
  playbackRate = 1,
  startFrom = 0,
  globalStart,
  topTag,
  bottomLabel,
  isDark = false,
  accentDot,
  entryTilt = -10,
  pushZoom = [0.985, 1.015],
  flipDarkAtLocalFrame,
  darkTopTag,
}) => {
  const f = useCurrentFrame();
  const globalFrame = globalStart + f;
  const enter = uiSpring(f, 0, { damping: 16, stiffness: 185 });

  const flippedDark =
    flipDarkAtLocalFrame !== undefined ? f >= flipDarkAtLocalFrame : isDark;
  const flipPop =
    flipDarkAtLocalFrame !== undefined &&
    f >= flipDarkAtLocalFrame &&
    f < flipDarkAtLocalFrame + 18
      ? Math.exp(-(f - flipDarkAtLocalFrame) * 0.22) * 0.025
      : 0;

  const baseScale = interpolate(f, [0, 320], pushZoom, {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });

  return (
    <RealPhoneStage
      videoSrc={videoSrc}
      startFrom={startFrom}
      playbackRate={playbackRate}
      globalFrame={globalFrame}
      localFrame={f}
      isDark={flippedDark}
      topTag={flippedDark && darkTopTag ? darkTopTag : topTag}
      bottomLabel={bottomLabel}
      scale={baseScale * (0.94 + 0.06 * enter) + flipPop}
      translateY={(1 - enter) * 48}
      rotateY={interpolate(enter, [0, 1], [entryTilt, 0])}
      rotateX={interpolate(enter, [0, 1], [4, 0])}
      accentDot={accentDot}
    />
  );
};

export const MiloPromoReal34: React.FC = () => {
  return (
    <AbsoluteFill style={{ backgroundColor: "#0A0A0D" }}>
      <Audio src={staticFile("milo_promo_real34.wav")} />

      {/* Bar 1-2 (0:00.00 - 0:03.75 | 0..225): Obsidian Mascot Wakeup */}
      <Sequence from={0} durationInFrames={225}>
        <IntroWrapper />
      </Sequence>

      {/* Bar 3-5 (0:03.75 - 0:09.375 | 225..563): Real Clip 02 — Multi-Engine & 4-Tier Permissions */}
      <Sequence from={225} durationInFrames={338}>
        <RealClipSequence
          videoSrc="clips/02_engines_perms.mp4"
          playbackRate={0.86}
          globalStart={225}
          topTag="多引擎 · 四级权限控制"
          bottomLabel="CLAUDE · CHATGPT · ANTIGRAVITY · OPENCODE"
          accentDot="#181920"
          entryTilt={-12}
        />
      </Sequence>

      {/* Bar 6-8 (0:09.375 - 0:15.000 | 563..900): Real Clip 03 — 50 Real Grokbot Vinyl Zoo */}
      <Sequence from={563} durationInFrames={337}>
        <RealClipSequence
          videoSrc="clips/03_grokbot_zoo.mp4"
          playbackRate={1.04}
          globalStart={563}
          topTag="50 款无边框 Grokbot 萌宠"
          bottomLabel="REALTIME ANIMATED AVATAR ZOO"
          accentDot="#7357FF"
          entryTilt={10}
        />
      </Sequence>

      {/* Bar 9-11 (0:15.000 - 0:20.625 | 900..1238): Real Clip 06 — Real Tibo Drag-to-Dock Pin! */}
      <Sequence from={900} durationInFrames={338}>
        <RealClipSequence
          videoSrc="clips/06_tibo_drag.mp4"
          playbackRate={1.05}
          globalStart={900}
          topTag="Tibo 长按拖拽 · 吸合底栏"
          bottomLabel="C++20 SPRING PHYSICS DOCK"
          accentDot="#BE185D"
          entryTilt={-8}
          pushZoom={[0.985, 1.035]}
        />
      </Sequence>

      {/* Bar 12 (0:20.625 - 0:22.500 | 1238..1350): Pre-Drop Tension Card + 0.43s SILENCE! */}
      <Sequence from={1238} durationInFrames={112}>
        <PreDropCardWrapper />
      </Sequence>

      {/* Bar 13-15 (0:22.500 - 0:28.125 | 1350..1688): ★ MAIN DROP — Real Bot + Pull-Down Dark Mini-Programs + Prompt Studio */}
      <Sequence from={1350} durationInFrames={338}>
        <RealClipSequence
          videoSrc="clips/04_bot_miniprograms.mp4"
          playbackRate={1.15}
          globalStart={1350}
          topTag="Bot 协同 · 下拉暗黑小程序"
          bottomLabel="PULL-DOWN MINI-PROGRAMS SHELF"
          accentDot="#4338CA"
          entryTilt={-10}
          pushZoom={[0.99, 1.025]}
        />
      </Sequence>

      {/* Bar 16-18 (0:28.125 - 0:33.750 | 1688..2025): ★ Real Bento Panel + Pull-Down Dark Plugins + Live Toggles! */}
      <Sequence from={1688} durationInFrames={337}>
        <RealClipSequence
          videoSrc="clips/05_panel_plugins.mp4"
          playbackRate={1.02}
          globalStart={1688}
          topTag="面板下拉 · 扩展插件热启停"
          bottomLabel="GITHUB · FIGMA · MCP · LOCAL RAG"
          accentDot="#0F766E"
          entryTilt={10}
          pushZoom={[0.99, 1.025]}
        />
      </Sequence>

      {/* Bar 19-21 (0:33.750 - 0:39.375 | 2025..2363): ★ Real Live Porcelain -> Obsidian Theme Flip + Dark Mini-Programs! */}
      <Sequence from={2025} durationInFrames={338}>
        <RealClipSequence
          videoSrc="clips/07_theme_flip.mp4"
          playbackRate={1.02}
          globalStart={2025}
          topTag="瓷白 Porcelain"
          darkTopTag="曜黑 Obsidian · 双主题瞬切"
          bottomLabel="PORCELAIN LIGHT ↔ OBSIDIAN DARK"
          accentDot="#34D399"
          entryTilt={-8}
          flipDarkAtLocalFrame={55}
        />
      </Sequence>

      {/* Bar 22-24 (0:39.375 - 0:45.000 | 2363..2700): Quiet Luxury Outro & Final Wink */}
      <Sequence from={2363} durationInFrames={337}>
        <OutroWrapper />
      </Sequence>
    </AbsoluteFill>
  );
};

const IntroWrapper: React.FC = () => {
  const f = useCurrentFrame();
  return <RealIntroCard localFrame={f} globalFrame={f} />;
};

const PreDropCardWrapper: React.FC = () => {
  const f = useCurrentFrame();
  // During the 0.43s silence gap (f=84..111 -> 22.03s..22.48s), hold crisp intense focus
  const isSilence = f >= 84;
  return (
    <RealBeatFlashCard
      localFrame={f}
      globalFrame={1238 + f}
      eyebrow={isSilence ? "READY · PULL DOWN" : "PULL-DOWN EXPERIENCE"}
      lines={["顺手一拉", "小程序 & 插件"]}
      isDark={true}
      accent={isSilence ? "#FBBF24" : "#34D399"}
    />
  );
};

const OutroWrapper: React.FC = () => {
  const f = useCurrentFrame();
  // Wink synced to final chime at 43.125s = global 2588 = local 225!
  return (
    <RealOutroCard
      localFrame={f}
      globalFrame={2363 + f}
      winkAtFrame={225}
      totalFrames={337}
    />
  );
};
