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
  AppleIntroCard,
  AppleKineticWordCard,
  AppleOutroCard,
} from "./components/AppleTitleCards";
import { FONT_SANS } from "./theme";

/** Milo Mobile v2.35.7 — Apple Keynote Style 3:4 (1080x1440) 60fps Launch Film
 *  - Exact 120.0 BPM integer frame grid (1 beat = 30f, 1 bar = 120f, 17 bars = 2040f = 34.000s)
 *  - 100% genuine 1:1 60fps Pixel 7 recordings of Milo Android v2.35.7 (zero fractional playback stutter!)
 *  - 100% fictional creative-studio demo workspace (zero personal/real info)
 *  - Apple-minimalist typography: ZERO small text, ZERO badges, ZERO telemetry bars
 */
export const MiloPromoApple34: React.FC = () => {
  return (
    <AbsoluteFill style={{ backgroundColor: "#050507" }}>
      <Audio src={staticFile("milo_apple_master.wav")} />

      {/* =====================================================================
          BARS 0–1 (0:00.0–0:04.0 | f=0..240): ACT I — OBSIDIAN AWAKEN
          ===================================================================== */}
      <Sequence from={0} durationInFrames={240}>
        <IntroAct />
      </Sequence>

      {/* =====================================================================
          BARS 2–3 (0:04.0–0:08.0 | f=240..480): ACT II — BORDERLESS DOCK + FROSTED GLASS DRAWER
          Clip 01 (offset 30): Dock stretches Bot->Panel->Chat (f=262,309,352),
          then Full-Screen Frosted-Glass Overlay Sidebar glides open (f=400)!
          ===================================================================== */}
      <Sequence from={240} durationInFrames={240}>
        <SilkDrawerAct />
      </Sequence>

      {/* =====================================================================
          BAR 4 (0:08.0–0:10.0 | f=480..600): ACT III-A — THINKING VISIBLE
          Beat 1 (30f): Giant kinetic word hit -> Beats 2–4 (90f): Macro Tool Timeline expand!
          ===================================================================== */}
      <Sequence from={480} durationInFrames={30}>
        <WordCard lines={["思考，看得见。"]} isDark={true} fontSize={114} />
      </Sequence>
      <Sequence from={510} durationInFrames={90}>
        <TimelineMacroAct />
      </Sequence>

      {/* =====================================================================
          BAR 5 (0:10.0–0:12.0 | f=600..720): ACT III-B — MULTI-ENGINE SWITCHER
          Clip 02b (offset 140): Engine switches land on EXACT 120 BPM beats (f=630, 661, 692)!
          ===================================================================== */}
      <Sequence from={600} durationInFrames={120}>
        <EnginesAct />
      </Sequence>

      {/* =====================================================================
          BARS 6–7 (0:12.0–0:16.0 | f=720..960): ACT IV — 50+ GROKBOTS & TEAM CHAT
          - Bar 6 Beat 1 (30f): Giant white card '50+ 萌宠助手'
          - f=750..870 (120f): 50-Grokbot Zoo morphing on exact 120 BPM beats!
          - f=870..960 (90f): Multi-Bot Group Chat ('新品灵感小组')
          ===================================================================== */}
      <Sequence from={720} durationInFrames={30}>
        <WordCard lines={["50+ 萌宠助手"]} isDark={false} fontSize={114} />
      </Sequence>
      <Sequence from={750} durationInFrames={120}>
        <GrokbotZooAct />
      </Sequence>
      <Sequence from={870} durationInFrames={90}>
        <BotTeamAct />
      </Sequence>

      {/* =====================================================================
          BAR 8 (0:16.0–0:18.0 | f=960..1080): THE APPLE BREATH -> 0.35s DEAD SILENCE!
          3 razor-sharp 1-beat alternating Black/White word punches + coiled drop chevron
          ===================================================================== */}
      <Sequence from={960} durationInFrames={30}>
        <WordCard lines={["顺手一拉"]} isDark={true} fontSize={134} />
      </Sequence>
      <Sequence from={990} durationInFrames={30}>
        <WordCard lines={["万象尽现"]} isDark={false} fontSize={134} />
      </Sequence>
      <Sequence from={1020} durationInFrames={30}>
        <WordCard lines={["一拖，即固定。"]} isDark={true} fontSize={112} />
      </Sequence>
      <Sequence from={1050} durationInFrames={30}>
        <DropBreathAct />
      </Sequence>

      {/* =====================================================================
          BARS 9–10 (0:18.0–0:22.0 | f=1080..1320): ★ MAIN DROP — PULL-DOWN DARK SHELVES!
          - Bar 9 (120f): Bot Tab Pull-Down Dark Mini-Programs + Prompt Studio
          - Bar 10 (120f): Panel Tab Pull-Down Dark Plugin Vault + Live Toggle Flips
          ===================================================================== */}
      <Sequence from={1080} durationInFrames={120}>
        <PullDownMiniProgramsAct />
      </Sequence>
      <Sequence from={1200} durationInFrames={120}>
        <PullDownPluginsAct />
      </Sequence>

      {/* =====================================================================
          BARS 11–12 (0:22.0–0:26.0 | f=1320..1560): ACT VI — TIBO MAGNETIC DRAG-TO-DOCK!
          3-point Bolt-Arm camera move: Hero -> Macro zoom onto bottom dock snap -> Pull-back into Drawing!
          ===================================================================== */}
      <Sequence from={1320} durationInFrames={240}>
        <TiboMagneticDockAct />
      </Sequence>

      {/* =====================================================================
          BAR 13 (0:26.0–0:28.0 | f=1560..1680): ACT VII-A — LIVE PORCELAIN -> OBSIDIAN FLIP!
          Clip 06 (offset 18): Exact live dark-mode flip hits on localFrame=60 = globalFrame=1620 (Bar 13 Beat 3)!
          ===================================================================== */}
      <Sequence from={1560} durationInFrames={120}>
        <ThemeFlipAct />
      </Sequence>

      {/* =====================================================================
          BAR 14 (0:28.0–0:30.0 | f=1680..1800): ACT VII-B — APPLE DUAL-PHONE CLIMAX!
          Left: Porcelain Light Chat | Right: Obsidian Dark Panel in opposing parallax
          ===================================================================== */}
      <Sequence from={1680} durationInFrames={120}>
        <DualPhoneClimaxAct />
      </Sequence>

      {/* =====================================================================
          BARS 15–16 (0:30.0–0:34.0 | f=1800..2040): ACT VIII — QUIET LUXURY FINALE
          Pure Obsidian Mascot + 'Milo' + signature right-eye wink at f=1950 (32.500s)
          ===================================================================== */}
      <Sequence from={1800} durationInFrames={240}>
        <OutroAct />
      </Sequence>
    </AbsoluteFill>
  );
};

/* ---------------------------------------------------------------------------
 * Scene Wrappers (clean, readable, zero prop bloat)
 * --------------------------------------------------------------------------- */

const IntroAct: React.FC = () => {
  const f = useCurrentFrame();
  return <AppleIntroCard localFrame={f} globalFrame={f} />;
};

const WordCard: React.FC<{
  lines: string[];
  isDark: boolean;
  fontSize?: number;
}> = ({ lines, isDark, fontSize }) => {
  const f = useCurrentFrame();
  return <AppleKineticWordCard localFrame={f} lines={lines} isDark={isDark} fontSize={fontSize} />;
};

const DropBreathAct: React.FC = () => {
  const f = useCurrentFrame();
  return <AppleDropBreathCard localFrame={f} durationFrames={30} />;
};

const SilkDrawerAct: React.FC = () => {
  const f = useCurrentFrame();
  // Smooth two-phase camera: Hero dock glides (f=0..145) -> Macro push onto Frosted-Glass Drawer (f=145..235)
  const macroT = easeInOutCubic((f - 142) / 68);
  const scaleFrom = 0.96;
  const scaleTo = 1.02 + macroT * 0.16;
  const panY = macroT * 36;
  const rotY = lerp(-5.5, 0, easeInOutCubic(f / 80));

  return (
    <ApplePhoneStage
      videoSrc="clips_apple/01_dock_drawer_silk.mp4"
      clipOffsetFrames={30}
      localFrame={f}
      globalFrame={240 + f}
      durationFrames={240}
      headline="丝滑交互"
      headlineFadeOutAt={136}
      entryStyle="rise"
      camera={{
        scaleFrom,
        scaleTo,
        panYFrom: panY,
        panYTo: panY,
        rotateYFrom: rotY,
        rotateYTo: rotY,
        moveRange: [0, 145],
      }}
    />
  );
};

const TimelineMacroAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_apple/02a_tool_timeline.mp4"
      clipOffsetFrames={40}
      localFrame={f}
      globalFrame={510 + f}
      durationFrames={90}
      entryStyle="cut"
      camera={{
        scaleFrom: 1.24,
        scaleTo: 1.32,
        panYFrom: 130,
        panYTo: 96,
        rotateYFrom: 3,
        rotateYTo: 0,
      }}
    />
  );
};

const EnginesAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_apple/02b_engines_perms.mp4"
      clipOffsetFrames={140}
      localFrame={f}
      globalFrame={600 + f}
      durationFrames={120}
      headline="多引擎"
      headlineFadeOutAt={42}
      entryStyle="glideLeft"
      camera={{
        scaleFrom: 1.06,
        scaleTo: 1.26,
        panYFrom: -60,
        panYTo: -185,
        rotateYFrom: -4,
        rotateYTo: 2,
      }}
    />
  );
};

const GrokbotZooAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_apple/03a_grokbot_zoo.mp4"
      clipOffsetFrames={48}
      localFrame={f}
      globalFrame={750 + f}
      durationFrames={120}
      entryStyle="rise"
      ambientTint="rgba(124, 58, 237, 0.08)"
      camera={{
        scaleFrom: 1.02,
        scaleTo: 1.18,
        panYFrom: -12,
        panYTo: -72,
        rotateYFrom: 5,
        rotateYTo: -2,
      }}
    />
  );
};

const BotTeamAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_apple/03b_bot_group_chat.mp4"
      clipOffsetFrames={38}
      localFrame={f}
      globalFrame={870 + f}
      durationFrames={90}
      headline="多助手协同"
      entryStyle="glideRight"
      camera={{
        scaleFrom: 0.96,
        scaleTo: 1.03,
        rotateYFrom: -5,
        rotateYTo: 0,
      }}
    />
  );
};

const PullDownMiniProgramsAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_apple/04a_pulldown_miniprograms.mp4"
      clipOffsetFrames={44}
      localFrame={f}
      globalFrame={1080 + f}
      durationFrames={120}
      headline="一拉，小程序"
      headlineFadeOutAt={92}
      entryStyle="rise"
      ambientTint="rgba(67, 56, 202, 0.07)"
      camera={{
        scaleFrom: 0.96,
        scaleTo: 1.08,
        panYFrom: 0,
        panYTo: 48,
        rotateYFrom: -5,
        rotateYTo: 0,
      }}
    />
  );
};

const PullDownPluginsAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_apple/04b_pulldown_plugins.mp4"
      clipOffsetFrames={65}
      localFrame={f}
      globalFrame={1200 + f}
      durationFrames={120}
      headline="一拉，全插件"
      headlineFadeOutAt={96}
      entryStyle="glideLeft"
      ambientTint="rgba(15, 118, 110, 0.07)"
      camera={{
        scaleFrom: 0.97,
        scaleTo: 1.09,
        panYFrom: 0,
        panYTo: 52,
        rotateYFrom: 5,
        rotateYTo: 0,
      }}
    />
  );
};

/** Custom 3-point Bolt-Arm Camera Move for Act VI (Tibo Magnetic Drag-to-Dock):
 *  - f=0..46: Clean full-phone hero as finger lifts '绘画' tile
 *  - f=46..135: Smooth macro push-in (1.24x, panY=-175) squarely onto the Borderless Dock as tile MAGNETICALLY SNAPS IN at f=77!
 *  - f=152..210: Graceful pull-back (1.24x -> 1.00x) revealing the newly pinned '绘画' Studio canvas!
 */
const TiboMagneticDockAct: React.FC = () => {
  const f = useCurrentFrame();
  const globalFrame = 1320 + f;
  const glow = beatGlow(globalFrame, 4.5);
  const enterS = appleSpring(f, 0, { damping: 22, stiffness: 210, mass: 0.85 });

  const zoomInT = easeInOutCubic((f - 44) / 48);
  const zoomOutT = easeInOutCubic((f - 150) / 52);
  const macroAmt = clamp01(zoomInT - zoomOutT);

  // Subtle magnetic snap bounce right at f=77!
  const snapPulse =
    f >= 77 && f < 98 ? Math.exp(-(f - 77) * 0.2) * 0.022 : 0;

  const scale = lerp(0.96, 1.24, macroAmt) + snapPulse;
  const panY = lerp(0, -172, macroAmt) + (1 - enterS) * 58;
  const rotY = lerp(-4.5, 0, easeInOutCubic(f / 60));

  const headIn = appleSpring(f, 2, { damping: 24, stiffness: 240 });
  const headOp = clamp01(headIn * 1.4) * (1 - easeInOutCubic((f - 42) / 14));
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
          background:
            "radial-gradient(circle, rgba(190,24,93,0.065) 0%, transparent 68%)",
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
            videoSrc="clips_apple/05_tibo_magnetic_dock.mp4"
            clipOffsetFrames={45}
            isDark={false}
            glintProgress={0.2 + (f / 240) * 0.65}
          />
        </div>
      </div>
    </AbsoluteFill>
  );
};

const ThemeFlipAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <ApplePhoneStage
      videoSrc="clips_apple/06_theme_flip_dark.mp4"
      clipOffsetFrames={26}
      localFrame={f}
      globalFrame={1560 + f}
      durationFrames={120}
      headline="瓷白"
      darkHeadline="曜黑"
      flipDarkAtFrame={60}
      entryStyle="rise"
      ambientTint="rgba(160, 185, 255, 0.22)"
      camera={{
        scaleFrom: 0.96,
        scaleTo: 1.05,
        rotateYFrom: -5,
        rotateYTo: 4,
      }}
    />
  );
};

const DualPhoneClimaxAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <AppleDualPhoneStage
      leftVideoSrc="clips_apple/07_dual_light_chat.mp4"
      rightVideoSrc="clips_apple/08_dual_dark_panel.mp4"
      leftOffsetFrames={30}
      rightOffsetFrames={30}
      localFrame={f}
      globalFrame={1680 + f}
      durationFrames={120}
    />
  );
};

const OutroAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <AppleOutroCard
      localFrame={f}
      durationFrames={240}
      winkAtFrame={150}
    />
  );
};
