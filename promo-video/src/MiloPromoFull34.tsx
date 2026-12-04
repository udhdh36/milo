import React from "react";
import { AbsoluteFill, Audio, Sequence, staticFile, useCurrentFrame } from "remotion";
import { appleSpring, beatGlow, clamp01, easeInOutCubic, lerp } from "./appleBeat";
import {
  AppleDualPhoneStage,
  ApplePhoneStage,
  TitaniumPhoneFrame,
} from "./components/ApplePhoneStage";
import {
  AppleDropBreathCard,
  AppleFastIntroCard,
  AppleKineticWordCard,
  AppleOutroCard,
} from "./components/AppleTitleCards";
import { FONT_SANS } from "./theme";

/** Milo Mobile v2.35.7 (Latest 01:09 Build) — 60.0s Full-Feature Flagship Apple-Style Promo
 *  - Exact 1080x1440 (3:4 portrait), 60fps CFR, 120.0 BPM integer grid (30 Bars = 3600 frames)
 *  - 1.0s punchy logo hook -> Silky Native Interactions & NEW Sidebar Usage ->
 *    AI Core & Safety Controls (moved to #2) -> 7 Accent Colors & 50+ Grokbots & Profile Poke ->
 *    Multi-Bot Group Topics & Side-Chats & Browser Takeover -> 0.35s Dead Silence Drop ->
 *    Pull-Down Dark Mini-Programs -> 9-Cat Global Search & Multi-Host Switch ->
 *    Pull-Down Dark Plugins -> Tibo Drag '幕僚长' (ZERO 绘画!) ->
 *    Live Porcelain->Obsidian Flip + Dark NEW Sidebar Usage -> Dual-Phone Climax -> Wink Finale
 */
export const MiloPromoFull34: React.FC = () => {
  return (
    <AbsoluteFill style={{ backgroundColor: "#050507" }}>
      <Audio src={staticFile("milo_full_master.wav")} />

      {/* 0:00.0–0:01.0 (f=0..60 | EXACT 1.0s!): Fast Apple Logo Hook */}
      <Sequence from={0} durationInFrames={60}>
        <FastIntroAct />
      </Sequence>

      {/* =====================================================================
          ACT I (0:01.0–0:08.0 | f=60..480): 丝滑原生手感 & 全新侧边栏用量
          ===================================================================== */}
      {/* 0:01.0–0:03.0 (f=60..180): Poetic Zen Empty Greeting + Floating Morph Composer */}
      <Sequence from={60} durationInFrames={120}>
        <GreetingMorphAct />
      </Sequence>

      {/* 0:03.0–0:08.0 (f=180..480): Borderless Kinetic Dock -> Frosted Drawer -> ★ NEW Sidebar Usage! */}
      <Sequence from={180} durationInFrames={300}>
        <DockFrostedUsageAct />
      </Sequence>

      {/* =====================================================================
          ACT II (0:08.0–0:19.0 | f=480..1140): 旗舰 AI 对话与安全可控（前置到第二项！）
          ===================================================================== */}
      <Sequence from={480} durationInFrames={30}>
        <WordCard lines={["思考，看得见。"]} isDark={true} fontSize={114} />
      </Sequence>

      {/* 0:08.5–0:14.0 (f=510..840): Tool Timeline -> Subagents Track -> Context Window Ring */}
      <Sequence from={510} durationInFrames={330}>
        <TimelineSubagentsContextAct />
      </Sequence>

      {/* 0:14.0–0:16.0 (f=840..960): Multi-Engine + 6-Tier Reasoning + 4-Tier Permissions */}
      <Sequence from={840} durationInFrames={120}>
        <EnginesAct />
      </Sequence>

      <Sequence from={960} durationInFrames={30}>
        <WordCard lines={["安全，你做主。"]} isDark={false} fontSize={114} />
      </Sequence>

      {/* 0:16.5–0:19.0 (f=990..1140): Permission Approval Card + Code RunDiffCard (+24 -8) */}
      <Sequence from={990} durationInFrames={150}>
        <ApprovalDiffAct />
      </Sequence>

      {/* =====================================================================
          ACT III (0:19.0–0:29.0 | f=1140..1740): 静奢个性美学 & 50+ 萌宠人格
          ===================================================================== */}
      {/* 0:19.0–0:22.0 (f=1140..1320): 7 Theme Accent Colors Live Beat-Strobe! */}
      <Sequence from={1140} durationInFrames={180}>
        <Theme7ColorsAct />
      </Sequence>

      <Sequence from={1320} durationInFrames={30}>
        <WordCard lines={["50+ 萌宠助手"]} isDark={true} fontSize={114} />
      </Sequence>

      {/* 0:22.5–0:25.5 (f=1350..1530): 50-Grokbot Avatar Zoo Rapid 120 BPM Morphs */}
      <Sequence from={1350} durationInFrames={180}>
        <GrokbotZooAct />
      </Sequence>

      {/* 0:25.5–0:30.0 (f=1530..1800): Bot Profile Poke Bounce + Frosted SOUL.md + Proactive Pulse */}
      <Sequence from={1530} durationInFrames={270}>
        <ProfilePokeSoulAct />
      </Sequence>

      {/* =====================================================================
          ACT IV (0:30.0–0:34.0 | f=1800..2040): 独一份 AI 团队协作生态
          Multi-Bot Group Chat + #Topics switch + Reply Quote + 🔥 Reaction
          ===================================================================== */}
      <Sequence from={1800} durationInFrames={240}>
        <GroupTopicsReactAct />
      </Sequence>

      {/* =====================================================================
          BAR 17 (0:34.0–0:36.0 | f=2040..2160): THE APPLE BREATH -> 0.35s DEAD SILENCE!
          ===================================================================== */}
      <Sequence from={2040} durationInFrames={30}>
        <WordCard lines={["全域搜索"]} isDark={true} fontSize={132} />
      </Sequence>
      <Sequence from={2070} durationInFrames={30}>
        <WordCard lines={["顺手一拉"]} isDark={false} fontSize={132} />
      </Sequence>
      <Sequence from={2100} durationInFrames={30}>
        <WordCard lines={["一拖，即固定。"]} isDark={true} fontSize={112} />
      </Sequence>
      <Sequence from={2130} durationInFrames={30}>
        <DropBreathAct />
      </Sequence>

      {/* =====================================================================
          ACT V ★ MAIN DROP & CLIMAX (0:36.0–0:56.0 | f=2160..3360)
          ===================================================================== */}
      {/* 0:36.0–0:39.0 (f=2160..2340): ★ MAIN DROP — Bot Pull-Down Dark Mini-Programs + Prompt Studio */}
      <Sequence from={2160} durationInFrames={180}>
        <PullDownMiniProgramsAct />
      </Sequence>

      {/* 0:39.0–0:41.0 (f=2340..2460): 9-Category Unified Global Search */}
      <Sequence from={2340} durationInFrames={120}>
        <GlobalSearchAct />
      </Sequence>

      {/* 0:41.0–0:43.0 (f=2460..2580): Multi-Host Switch Top Progress Bar */}
      <Sequence from={2460} durationInFrames={120}>
        <MultiHostSwitchAct />
      </Sequence>

      {/* 0:43.0–0:46.0 (f=2580..2760): Panel Pull-Down Dark Plugin Vault + Live Toggles */}
      <Sequence from={2580} durationInFrames={180}>
        <PullDownPluginsAct />
      </Sequence>

      {/* 0:46.0–0:50.0 (f=2760..3000): Tibo Magnetic Drag-to-Dock ('幕僚长' Mascot, ZERO 绘画!) */}
      <Sequence from={2760} durationInFrames={240}>
        <TiboChiefDockAct />
      </Sequence>

      {/* 0:50.0–0:54.0 (f=3000..3240): ★ LIVE Porcelain->Obsidian Flip + Dark Frosted Drawer + ★ Dark NEW Usage! */}
      <Sequence from={3000} durationInFrames={240}>
        <ThemeFlipDarkUsageAct />
      </Sequence>

      {/* 0:54.0–0:56.0 (f=3240..3360): ★ APPLE DUAL-PHONE HERO CLIMAX (瓷白 | 曜黑) */}
      <Sequence from={3240} durationInFrames={120}>
        <DualPhoneClimaxAct />
      </Sequence>

      {/* =====================================================================
          ACT VI (0:56.0–1:00.0 | f=3360..3600): QUIET LUXURY FINALE & WINK!
          ===================================================================== */}
      <Sequence from={3360} durationInFrames={240}>
        <OutroAct />
      </Sequence>
    </AbsoluteFill>
  );
};

/* ---------------------------------------------------------------------------
 * Scene Components (Bolt-Arm Camera Choreography + Zero Small Text)
 * --------------------------------------------------------------------------- */

const FastIntroAct: React.FC = () => {
  const f = useCurrentFrame();
  return <AppleFastIntroCard localFrame={f} />;
};

const WordCard: React.FC<{ lines: string[]; isDark: boolean; fontSize?: number }> = ({
  lines,
  isDark,
  fontSize,
}) => {
  const f = useCurrentFrame();
  return <AppleKineticWordCard localFrame={f} lines={lines} isDark={isDark} fontSize={fontSize} />;
};

const DropBreathAct: React.FC = () => {
  const f = useCurrentFrame();
  return <AppleDropBreathCard localFrame={f} durationFrames={30} />;
};

const GreetingMorphAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/01_greeting_morph.mp4"
      clipOffsetFrames={24}
      localFrame={f}
      globalFrame={60 + f}
      durationFrames={120}
      headline="极简交互"
      headlineFadeOutAt={82}
      entryStyle="rise"
      camera={{
        scaleFrom: 0.96,
        scaleTo: 1.10,
        panYFrom: 0,
        panYTo: -64,
        rotateYFrom: -5,
        rotateYTo: 0,
      }}
    />
  );
};

/** Borderless Kinetic Dock -> Full-Screen Frosted Drawer -> ★ BRAND-NEW Sidebar Usage Card! */
const DockFrostedUsageAct: React.FC = () => {
  const f = useCurrentFrame();
  const globalFrame = 180 + f;
  const glow = beatGlow(globalFrame, 4.5);

  // Phase 1 (0..140): Hero phone showing Borderless Dock glides
  // Phase 2 (140..204): Frosted-Glass Sidebar opens
  // Phase 3 (204..234): Headline shifts cleanly to '全新用量' above bezel as NEW Usage opens (f=220)
  // Phase 4 (234..300): Macro focus glides smoothly into NEW Sidebar Usage while headline dissolves cleanly!
  const usageZoomT = easeInOutCubic((f - 234) / 36);
  const scale = lerp(0.94, 0.97, easeInOutCubic(f / 200)) + usageZoomT * 0.21;
  const panY = usageZoomT * -72;
  const panX = usageZoomT * -28;
  const rotY = lerp(4, -2, easeInOutCubic(f / 260));

  const showUsageTitle = f >= 204;
  const titleText = showUsageTitle ? "全新用量" : f >= 142 ? "毛玻璃侧栏" : "弹性底栏";
  const phoneTopY = 744 + panY - 616 * scale;
  const clearanceFade = clamp01((phoneTopY - 108) / 38);
  const headOp =
    clamp01(f / 10) * (1 - easeInOutCubic((f - 260) / 18)) * clearanceFade;
  const shadowOp = clamp01(1 - (scale - 1.04) * 3.5);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#FFFFFF",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        overflow: "hidden",
        fontFamily: FONT_SANS,
      }}
    >
      <div
        style={{
          position: "absolute",
          width: 1020,
          height: 1020,
          borderRadius: 999,
          background: "radial-gradient(circle, rgba(15,18,30,0.06) 0%, transparent 68%)",
          opacity: 0.65 + glow * 0.2,
          pointerEvents: "none",
        }}
      />

      {headOp > 0.01 && (
        <div
          style={{
            position: "absolute",
            top: 44,
            fontSize: 48,
            fontWeight: 700,
            letterSpacing: "-0.03em",
            color: "#0A0A0C",
            opacity: headOp,
            zIndex: 30,
          }}
        >
          {titleText}
        </div>
      )}

      {shadowOp > 0.02 && (
        <div
          style={{
            position: "absolute",
            bottom: 46,
            width: 468,
            height: 36,
            borderRadius: "50%",
            background:
              "radial-gradient(ellipse at center, rgba(15,18,28,0.22) 0%, rgba(15,18,28,0.06) 50%, transparent 78%)",
            filter: "blur(9px)",
            opacity: shadowOp,
            transform: `scale(${scale})`,
            pointerEvents: "none",
          }}
        />
      )}

      <div style={{ perspective: 2000, marginTop: 48 }}>
        <div
          style={{
            transform: `translate3d(${panX}px, ${panY}px, 0) scale(${scale}) rotateY(${rotY}deg)`,
          }}
        >
          <TitaniumPhoneFrame
            videoSrc="clips_full/02_dock_frosted_usage.mp4"
            clipOffsetFrames={24}
            isDark={false}
            glintProgress={0.15 + (f / 300) * 0.7}
          />
        </div>
      </div>
    </AbsoluteFill>
  );
};

/** Tool Timeline (upper macro) -> glides down smoothly to Subagents Track + Context Window (lower macro)! */
const TimelineSubagentsContextAct: React.FC = () => {
  const f = useCurrentFrame();
  const panT = easeInOutCubic((f - 145) / 55);
  const scale = lerp(1.22, 1.18, panT);
  const panY = lerp(128, -118, panT);
  const rotY = lerp(3, -2, panT);

  return (
    <ApplePhoneStage
      videoSrc="clips_full/03_timeline_subagents.mp4"
      clipOffsetFrames={20}
      localFrame={f}
      globalFrame={510 + f}
      durationFrames={330}
      entryStyle="cut"
      camera={{
        scaleFrom: scale,
        scaleTo: scale,
        panYFrom: panY,
        panYTo: panY,
        rotateYFrom: rotY,
        rotateYTo: rotY,
      }}
    />
  );
};

const EnginesAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/05_engines_perms.mp4"
      clipOffsetFrames={145}
      localFrame={f}
      globalFrame={840 + f}
      durationFrames={120}
      headline="多引擎"
      headlineFadeOutAt={42}
      entryStyle="glideLeft"
      camera={{
        scaleFrom: 0.96,
        scaleTo: 1.24,
        panYFrom: 0,
        panYTo: -175,
        rotateYFrom: -4,
        rotateYTo: 2,
      }}
    />
  );
};

const ApprovalDiffAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/04_approval_diff.mp4"
      clipOffsetFrames={10}
      localFrame={f}
      globalFrame={990 + f}
      durationFrames={150}
      headline="审批 · Diff"
      headlineFadeOutAt={75}
      entryStyle="rise"
      ambientTint="rgba(16, 185, 129, 0.07)"
      camera={{
        scaleFrom: 0.98,
        scaleTo: 1.20,
        panYFrom: 0,
        panYTo: 60,
        rotateYFrom: 4,
        rotateYTo: -1,
      }}
    />
  );
};

/** 7 Theme Accent Colors Live Beat-Strobe — ambient studio glow shifts color in 1:1 sync with taps! */
const Theme7ColorsAct: React.FC = () => {
  const f = useCurrentFrame();
  const paletteTints = [
    "rgba(26, 86, 219, 0.14)",  // Deep Sea Blue
    "rgba(15, 138, 104, 0.14)", // Emerald
    "rgba(91, 70, 229, 0.15)",  // Twilight Purple
    "rgba(180, 83, 9, 0.14)",   // Warm Amber
    "rgba(190, 18, 60, 0.15)",  // Crimson Rose
    "rgba(15, 18, 30, 0.08)",   // Obsidian
  ];
  const colorIdx = Math.min(paletteTints.length - 1, Math.floor(Math.max(0, f - 18) / 28));

  return (
    <ApplePhoneStage
      videoSrc="clips_full/06_theme_7colors.mp4"
      clipOffsetFrames={15}
      localFrame={f}
      globalFrame={1140 + f}
      durationFrames={180}
      headline="主题随心"
      headlineFadeOutAt={90}
      entryStyle="glideRight"
      ambientTint={paletteTints[colorIdx]}
      camera={{
        scaleFrom: 0.95,
        scaleTo: 1.22,
        panYFrom: 6,
        panYTo: -60,
        rotateYFrom: -4,
        rotateYTo: 3,
      }}
    />
  );
};

const GrokbotZooAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/07_grokbot_zoo.mp4"
      clipOffsetFrames={48}
      localFrame={f}
      globalFrame={1350 + f}
      durationFrames={180}
      entryStyle="rise"
      ambientTint="rgba(124, 58, 237, 0.09)"
      camera={{
        scaleFrom: 1.02,
        scaleTo: 1.20,
        panYFrom: -10,
        panYTo: -72,
        rotateYFrom: 5,
        rotateYTo: -2,
      }}
    />
  );
};

const ProfilePokeSoulAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/08_profile_poke_soul.mp4"
      clipOffsetFrames={20}
      localFrame={f}
      globalFrame={1530 + f}
      durationFrames={270}
      headline="个性灵魂"
      headlineFadeOutAt={125}
      entryStyle="glideLeft"
      camera={{
        scaleFrom: 0.98,
        scaleTo: 1.15,
        panYFrom: 25,
        panYTo: -24,
        rotateYFrom: -4,
        rotateYTo: 2,
      }}
    />
  );
};

const GroupTopicsReactAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/09_group_topics_react.mp4"
      clipOffsetFrames={16}
      localFrame={f}
      globalFrame={1800 + f}
      durationFrames={240}
      headline="多助手群聊"
      headlineFadeOutAt={150}
      entryStyle="rise"
      camera={{
        scaleFrom: 0.96,
        scaleTo: 1.08,
        panYFrom: 0,
        panYTo: 32,
        rotateYFrom: 5,
        rotateYTo: 0,
      }}
    />
  );
};

const PullDownMiniProgramsAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/12_pulldown_miniprograms.mp4"
      clipOffsetFrames={40}
      localFrame={f}
      globalFrame={2160 + f}
      durationFrames={180}
      headline="一拉，小程序"
      headlineFadeOutAt={125}
      entryStyle="rise"
      ambientTint="rgba(67, 56, 202, 0.08)"
      camera={{
        scaleFrom: 0.96,
        scaleTo: 1.08,
        panYFrom: 0,
        panYTo: 42,
        rotateYFrom: -5,
        rotateYTo: 0,
      }}
    />
  );
};

const GlobalSearchAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/11_search_multihost.mp4"
      clipOffsetFrames={250}
      localFrame={f}
      globalFrame={2340 + f}
      durationFrames={120}
      headline="全域搜索"
      entryStyle="glideLeft"
      camera={{
        scaleFrom: 1.18,
        scaleTo: 1.36,
        panYFrom: 205,
        panYTo: 300,
        rotateYFrom: 4,
        rotateYTo: 0,
      }}
    />
  );
};

const MultiHostSwitchAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/11b_multihost_switch.mp4"
      clipOffsetFrames={45}
      localFrame={f}
      globalFrame={2460 + f}
      durationFrames={120}
      headline="多主机互联"
      headlineFadeOutAt={68}
      entryStyle="glideRight"
      camera={{
        scaleFrom: 0.96,
        scaleTo: 1.16,
        panYFrom: 4,
        panYTo: 95,
        rotateYFrom: -4,
        rotateYTo: 0,
      }}
    />
  );
};

const PullDownPluginsAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_full/13_pulldown_plugins.mp4"
      clipOffsetFrames={45}
      localFrame={f}
      globalFrame={2580 + f}
      durationFrames={180}
      headline="一拉，全插件"
      headlineFadeOutAt={125}
      entryStyle="rise"
      ambientTint="rgba(15, 118, 110, 0.08)"
      camera={{
        scaleFrom: 0.97,
        scaleTo: 1.08,
        panYFrom: 0,
        panYTo: 48,
        rotateYFrom: 5,
        rotateYTo: 0,
      }}
    />
  );
};

/** 3-Point Bolt-Arm Camera Move for Tibo Magnetic Drag of '幕僚长' (Obsidian Mascot, ZERO 绘画!) */
const TiboChiefDockAct: React.FC = () => {
  const f = useCurrentFrame();
  const globalFrame = 2760 + f;
  const glow = beatGlow(globalFrame, 4.5);
  const enterS = appleSpring(f, 0, { damping: 22, stiffness: 210, mass: 0.85 });

  const zoomInT = easeInOutCubic((f - 48) / 48);
  const zoomOutT = easeInOutCubic((f - 150) / 52);
  const macroAmt = clamp01(zoomInT - zoomOutT);
  const snapPulse = f >= 82 && f < 104 ? Math.exp(-(f - 82) * 0.2) * 0.022 : 0;

  const scale = lerp(0.96, 1.24, macroAmt) + snapPulse;
  const panY = lerp(0, -172, macroAmt) + (1 - enterS) * 56;
  const rotY = lerp(-4.5, 0, easeInOutCubic(f / 60));

  const headIn = appleSpring(f, 2, { damping: 24, stiffness: 240 });
  const phoneTopY = 740 + panY - 616 * scale;
  const clearanceFade = clamp01((phoneTopY - 108) / 38);
  const headOp = clamp01(headIn * 1.4) * (1 - easeInOutCubic((f - 44) / 14)) * clearanceFade;
  const shadowOp = clamp01(1 - (scale - 1.04) * 3.5);

  return (
    <AbsoluteFill
      style={{
        backgroundColor: "#FFFFFF",
        display: "flex",
        flexDirection: "column",
        alignItems: "center",
        justifyContent: "center",
        overflow: "hidden",
        fontFamily: FONT_SANS,
      }}
    >
      <div
        style={{
          position: "absolute",
          width: 1020,
          height: 1020,
          borderRadius: 999,
          background: "radial-gradient(circle, rgba(15,18,30,0.07) 0%, transparent 68%)",
          opacity: 0.65 + glow * 0.25,
          pointerEvents: "none",
        }}
      />
      {headOp > 0.01 && (
        <div
          style={{
            position: "absolute",
            top: 44,
            fontSize: 48,
            fontWeight: 700,
            letterSpacing: "-0.03em",
            color: "#0A0A0C",
            opacity: headOp,
            transform: `translate3d(0, ${(1 - headIn) * -14}px, 0)`,
            zIndex: 30,
          }}
        >
          磁吸底栏
        </div>
      )}
      {shadowOp > 0.02 && (
        <div
          style={{
            position: "absolute",
            bottom: 46,
            width: 468,
            height: 36,
            borderRadius: "50%",
            background:
              "radial-gradient(ellipse at center, rgba(15,18,28,0.22) 0%, rgba(15,18,28,0.06) 50%, transparent 78%)",
            filter: "blur(9px)",
            opacity: shadowOp * enterS,
            transform: `scale(${scale})`,
            pointerEvents: "none",
          }}
        />
      )}
      <div style={{ perspective: 2000, marginTop: 40 }}>
        <div
          style={{
            transform: `translate3d(0, ${panY}px, 0) scale(${scale}) rotateY(${rotY}deg)`,
          }}
        >
          <TitaniumPhoneFrame
            videoSrc="clips_full/14_tibo_chief_dock.mp4"
            clipOffsetFrames={45}
            isDark={false}
            glintProgress={0.2 + (f / 240) * 0.65}
          />
        </div>
      </div>
    </AbsoluteFill>
  );
};

/** Live Porcelain -> Obsidian Flip (exact local=60 = global=3060!) -> Smoked Dark Frosted Drawer -> ★ Dark NEW Sidebar Usage! */
const ThemeFlipDarkUsageAct: React.FC = () => {
  const f = useCurrentFrame();
  const usageZoomT = easeInOutCubic((f - 178) / 42);
  const scale = lerp(0.95, 0.99, easeInOutCubic(f / 140)) + usageZoomT * 0.20;
  const panY = usageZoomT * -68;
  const panX = usageZoomT * -24;

  return (
    <ApplePhoneStage
      videoSrc="clips_full/15a_theme_flip_dark_usage.mp4"
      clipOffsetFrames={26}
      localFrame={f}
      globalFrame={3000 + f}
      durationFrames={240}
      headline="瓷白"
      darkHeadline="曜黑"
      flipDarkAtFrame={60}
      headlineFadeOutAt={176}
      entryStyle="rise"
      ambientTint="rgba(160, 185, 255, 0.22)"
      camera={{
        scaleFrom: scale,
        scaleTo: scale,
        panXFrom: panX,
        panXTo: panX,
        panYFrom: panY,
        panYTo: panY,
        rotateYFrom: lerp(-5, 3, easeInOutCubic(f / 220)),
        rotateYTo: lerp(-5, 3, easeInOutCubic(f / 220)),
      }}
    />
  );
};

const DualPhoneClimaxAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <AppleDualPhoneStage
      leftVideoSrc="clips_full/15b_dual_light_chat.mp4"
      rightVideoSrc="clips_full/15c_dual_dark_panel.mp4"
      leftOffsetFrames={20}
      rightOffsetFrames={20}
      localFrame={f}
      globalFrame={3240 + f}
      durationFrames={120}
    />
  );
};

const OutroAct: React.FC = () => {
  const f = useCurrentFrame();
  return <AppleOutroCard localFrame={f} durationFrames={240} winkAtFrame={150} />;
};
