import React from "react";
import { AbsoluteFill, Audio, Sequence, staticFile, useCurrentFrame } from "remotion";
import { appleSpring, clamp01, easeInOutCubic, lerp } from "./appleBeat";
import {
  AppleDropBreathCard,
  AppleFastIntroCard,
  AppleKineticWordCard,
  AppleOutroCard,
} from "./components/AppleTitleCards";
import {
  PromoLang,
  PromoLangProvider,
  Silky60PhoneStage,
  SilkyDualPhoneStage,
  usePromoLang,
} from "./components/Silky60PhoneStage";
import {
  SilkyApprovalDiffScreen,
  SilkyBubbleReactionScreen,
  SilkyClaudeLiveStreamScreen,
  SilkyComposerModelPickerScreen,
  SilkyDockFrostedUsageScreen,
  SilkyEnginesPermsScreen,
  SilkyForkSessionScreen,
  SilkyGreetingMorphScreen,
  SilkyGroupTopicsReactScreen,
  SilkyLiveBrowserTakeoverScreen,
  SilkyProfilePokeSoulScreen,
  SilkySideChatsDragScreen,
  SilkyTimelineSubagentsContextScreen,
} from "./components/Silky60ScreensA";
import {
  SilkyGlobalSearchScreen,
  SilkyGrokbotZooScreen,
  SilkyMultiHostSyncScreen,
  SilkyProjectsTasksParallaxScreen,
  SilkyPullDownMiniProgramsScreen,
  SilkyPullDownPluginsScreen,
  SilkyTheme7ColorsScreen,
  SilkyThemeFlipDarkUsageScreen,
  SilkyTiboChiefDockScreen,
  SilkyVoiceMediaPreviewScreen,
} from "./components/Silky60ScreensB";

/** Milo Mobile v2.35.7 — 92.0s LIQUID-SILK PURE 60.00 FPS Ultimate 25-Feature Flagship Promo
 *  - ZERO <OffthreadVideo> emulator screen-record judder!
 *  - 100% Native Remotion 60fps Spring Physics + Lossless 1080x2400 Real v2.35.7 UI Layers (2x Retina!)
 *  - Exact 1080x1440 (3:4 portrait), true 60fps CFR, 120.0 BPM integer grid (46 Bars = 5520 frames)
 *  - ZERO DeepSeek anywhere (exclusively Gemini 4 Neon / Claude Opus 5.5 / GPT-6.2-Sol)
 *  - ZERO '绘画' spotlight (Tibo magnetic drags '幕僚长' Mascot to Dock Slot 4)
 *  - VIP Browser Takeover: 2.50 FULL SECONDS on the in-chat Google Sign-In card + 60fps shared-element zoom!
 */
export const MiloPromoUltimate34: React.FC<{ lang?: PromoLang }> = ({ lang = "zh" }) => {
  const isEn = lang === "en";
  return (
    <PromoLangProvider value={lang}>
      <AbsoluteFill style={{ backgroundColor: "#050507" }}>
        <Audio src={staticFile("milo_ultimate_master.wav")} />

        {/* 0:00.0–0:01.0 (f=0..60 | EXACT 1.0s!): Fast Apple Logo Hook */}
        <Sequence from={0} durationInFrames={60}>
          <FastIntroAct />
        </Sequence>

        {/* =====================================================================
            ACT I (0:01.0–0:09.0 | f=60..540): 原生丝滑手感 & 全新浅色侧边栏用量
            ===================================================================== */}
        <Sequence from={60} durationInFrames={120}>
          <GreetingMorphAct />
        </Sequence>

        <Sequence from={180} durationInFrames={360}>
          <DockFrostedUsageAct />
        </Sequence>

        {/* =====================================================================
            ACT II (0:09.0–0:30.0 | f=540..1800): 王牌 AI 核心、输入框选模型、实时流式与安全可控
            ===================================================================== */}
        <Sequence from={540} durationInFrames={30}>
          <WordCard lines={isEn ? ["Think.", "In sight."] : ["思考，看得见。"]} isDark={true} fontSize={114} />
        </Sequence>

        <Sequence from={570} durationInFrames={210}>
          <ComposerModelPickerAct />
        </Sequence>

        <Sequence from={780} durationInFrames={240}>
          <ClaudeLiveStreamAct />
        </Sequence>

        <Sequence from={1020} durationInFrames={360}>
          <TimelineSubagentsContextAct />
        </Sequence>

        <Sequence from={1380} durationInFrames={150}>
          <EnginesPermsAct />
        </Sequence>

        <Sequence from={1530} durationInFrames={30}>
          <WordCard lines={isEn ? ["Yours to", "approve."] : ["安全，你做主。"]} isDark={false} fontSize={114} />
        </Sequence>

        <Sequence from={1560} durationInFrames={120}>
          <ApprovalDiffAct />
        </Sequence>

        <Sequence from={1680} durationInFrames={120}>
          <ForkSessionAct />
        </Sequence>

        {/* =====================================================================
            ACT III (0:30.0–0:52.0 | f=1800..3120): 王牌 AI 团队协作 & VIP 7.0s 实时 Google 浏览器接管
            ===================================================================== */}
        <Sequence from={1800} durationInFrames={30}>
          <WordCard lines={isEn ? ["Your AI", "studio."] : ["一整个 AI 团队"]} isDark={true} fontSize={112} />
        </Sequence>

        <Sequence from={1830} durationInFrames={210}>
          <GroupTopicsReactAct />
        </Sequence>

        <Sequence from={2040} durationInFrames={300}>
          <SideChatsDragAct />
        </Sequence>

        {/* ★ VIP 7.0s (420f): FULL 2.50s on In-Chat Google Card -> 60fps Shared-Element Zoom -> Live Sign-In -> Hand Back */}
        <Sequence from={2340} durationInFrames={420}>
          <LiveBrowserTakeoverAct />
        </Sequence>

        <Sequence from={2760} durationInFrames={120}>
          <BubbleReactionAct />
        </Sequence>

        <Sequence from={2880} durationInFrames={240}>
          <ProfilePokeSoulAct />
        </Sequence>

        {/* =====================================================================
            BAR 26 (0:52.0–0:54.0 | f=3120..3240): THE APPLE BREATH -> 0.35s DEAD SILENCE!
            ===================================================================== */}
        <Sequence from={3120} durationInFrames={30}>
          <WordCard lines={isEn ? ["Pull down."] : ["顺手一拉"]} isDark={true} fontSize={isEn ? 126 : 132} />
        </Sequence>
        <Sequence from={3150} durationInFrames={30}>
          <WordCard lines={isEn ? ["Drag. Pin."] : ["一拖，即固定。"]} isDark={false} fontSize={isEn ? 126 : 112} />
        </Sequence>
        <Sequence from={3180} durationInFrames={30}>
          <WordCard lines={isEn ? ["Total control."] : ["全域掌控"]} isDark={true} fontSize={isEn ? 112 : 132} />
        </Sequence>
        <Sequence from={3210} durationInFrames={30}>
          <DropBreathAct />
        </Sequence>

        {/* =====================================================================
            ACT IV ★ MAIN DROP (0:54.0–1:16.5 | f=3240..4590): 下拉暗色货架、磁吸底栏与全局效率
            ===================================================================== */}
        <Sequence from={3240} durationInFrames={150}>
          <PullDownMiniProgramsAct />
        </Sequence>

        <Sequence from={3390} durationInFrames={150}>
          <PullDownPluginsAct />
        </Sequence>

        <Sequence from={3540} durationInFrames={240}>
          <TiboChiefDockAct />
        </Sequence>

        <Sequence from={3780} durationInFrames={120}>
          <GlobalSearchAct />
        </Sequence>

        <Sequence from={3900} durationInFrames={120}>
          <MultiHostSwitchAct />
        </Sequence>

        <Sequence from={4020} durationInFrames={270}>
          <ProjectsTasksParallaxAct />
        </Sequence>

        <Sequence from={4290} durationInFrames={300}>
          <VoiceMediaPreviewAct />
        </Sequence>

        {/* =====================================================================
            ACT V (1:16.5–1:29.0 | f=4590..5340): 静奢美学高潮 — 7色、50萌宠、暗黑全新用量 & 双机终幕
            ===================================================================== */}
        <Sequence from={4590} durationInFrames={150}>
          <Theme7ColorsAct />
        </Sequence>

        <Sequence from={4740} durationInFrames={30}>
          <WordCard lines={isEn ? ["50+ AI", "companions."] : ["50+ 萌宠助手"]} isDark={true} fontSize={isEn ? 108 : 114} />
        </Sequence>

        <Sequence from={4770} durationInFrames={150}>
          <GrokbotZooAct />
        </Sequence>

        <Sequence from={4920} durationInFrames={300}>
          <ThemeFlipDarkUsageAct />
        </Sequence>

        <Sequence from={5220} durationInFrames={120}>
          <DualPhoneClimaxAct />
        </Sequence>

        {/* =====================================================================
            ACT VI (1:29.0–1:32.0 | f=5340..5520): QUIET LUXURY FINALE & WINK!
            ===================================================================== */}
        <Sequence from={5340} durationInFrames={180}>
          <OutroAct />
        </Sequence>
      </AbsoluteFill>
    </PromoLangProvider>
  );
};

export const MiloPromoUltimate34EN: React.FC = () => <MiloPromoUltimate34 lang="en" />;

/* ---------------------------------------------------------------------------
 * Scene Choreography Wrappers (Pure 60fps Native Remotion UI + Bolt Camera)
 * --------------------------------------------------------------------------- */

const FastIntroAct: React.FC = () => <AppleFastIntroCard localFrame={useCurrentFrame()} />;

const WordCard: React.FC<{ lines: string[]; isDark: boolean; fontSize?: number }> = ({
  lines,
  isDark,
  fontSize,
}) => <AppleKineticWordCard localFrame={useCurrentFrame()} lines={lines} isDark={isDark} fontSize={fontSize} />;

const DropBreathAct: React.FC = () => <AppleDropBreathCard localFrame={useCurrentFrame()} durationFrames={30} />;

const GreetingMorphAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={60 + f}
      durationFrames={120}
      headline={isEn ? "Minimal." : "极简交互"}
      headlineFadeOutAt={52}
      entryStyle="rise"
      camera={{ scaleFrom: 0.96, scaleTo: 1.09, panYFrom: 0, panYTo: -58, rotateYFrom: -5, rotateYTo: 0 }}
    >
      <SilkyGreetingMorphScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const DockFrostedUsageAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  const usageZoomT = easeInOutCubic((f - 256) / 38);
  const scale = lerp(0.94, 0.97, easeInOutCubic(f / 250)) + usageZoomT * 0.21;
  const panY = usageZoomT * -72;
  const panX = usageZoomT * -28;
  const rotY = lerp(4, -2, easeInOutCubic(f / 320));
  const titleText = isEn
    ? f >= 248
      ? "Live Usage"
      : f >= 176
      ? "Frosted Drawer"
      : "Kinetic Dock"
    : f >= 248
    ? "全新用量"
    : f >= 176
    ? "毛玻璃侧栏"
    : "弹性底栏";

  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={180 + f}
      durationFrames={360}
      headline={titleText}
      headlineFadeOutAt={335}
      headlineSwapAtFrames={[176, 248]}
      entryStyle="cut"
      camera={{ scaleFrom: 0.94, scaleTo: 0.97 }}
      overrideTransform={{ scale, panX, panY, rotY }}
    >
      <SilkyDockFrostedUsageScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const ComposerModelPickerAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={570 + f}
      durationFrames={210}
      headline={isEn ? "Pick Any Model" : "模型随选"}
      headlineFadeOutAt={96}
      entryStyle="rise"
      ambientTint="rgba(79, 70, 229, 0.08)"
      camera={{ scaleFrom: 0.96, scaleTo: 1.14, panXFrom: 0, panXTo: 32, panYFrom: 6, panYTo: -42, rotateYFrom: -4, rotateYTo: 2 }}
    >
      <SilkyComposerModelPickerScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const ClaudeLiveStreamAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={780 + f}
      durationFrames={240}
      headline={isEn ? "Live Streaming" : "实时流式"}
      headlineFadeOutAt={95}
      entryStyle="glideLeft"
      ambientTint="rgba(217, 119, 87, 0.08)"
      camera={{ scaleFrom: 0.96, scaleTo: 1.15, panYFrom: 6, panYTo: 86, rotateYFrom: 4, rotateYTo: -1 }}
    >
      <SilkyClaudeLiveStreamScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const TimelineSubagentsContextAct: React.FC = () => {
  const f = useCurrentFrame();
  // Gently pan from top Tool Timeline -> lower Subagents & 1M Context Ring!
  const panT = easeInOutCubic((f - 140) / 56);
  const scale = lerp(1.14, 1.16, panT);
  const panY = lerp(108, -110, panT);
  const rotY = lerp(3, -2, panT);

  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={1020 + f}
      durationFrames={360}
      entryStyle="cut"
      camera={{ scaleFrom: 1.14, scaleTo: 1.16 }}
      overrideTransform={{ scale, panX: 0, panY, rotY }}
    >
      <SilkyTimelineSubagentsContextScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const EnginesPermsAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={1380 + f}
      durationFrames={150}
      headline={isEn ? "Multi-Engine" : "多引擎 · 权限"}
      headlineFadeOutAt={62}
      entryStyle="glideRight"
      camera={{ scaleFrom: 0.96, scaleTo: 1.15, panYFrom: 4, panYTo: 66, rotateYFrom: -4, rotateYTo: 2 }}
    >
      <SilkyEnginesPermsScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const ApprovalDiffAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={1560 + f}
      durationFrames={120}
      headline={isEn ? "Approve & Diff" : "审批 · Diff"}
      headlineFadeOutAt={68}
      entryStyle="rise"
      ambientTint="rgba(16, 185, 129, 0.08)"
      camera={{ scaleFrom: 0.96, scaleTo: 1.15, panYFrom: 4, panYTo: 58, rotateYFrom: 4, rotateYTo: -1 }}
    >
      <SilkyApprovalDiffScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const ForkSessionAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={1680 + f}
      durationFrames={120}
      headline={isEn ? "Fork Anywhere" : "平行分叉"}
      headlineFadeOutAt={75}
      entryStyle="glideLeft"
      camera={{ scaleFrom: 0.96, scaleTo: 1.10, panYFrom: 0, panYTo: -78, rotateYFrom: -4, rotateYTo: 0 }}
    >
      <SilkyForkSessionScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const GroupTopicsReactAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={1830 + f}
      durationFrames={210}
      headline={isEn ? "Group Threads" : "多助手群聊"}
      headlineFadeOutAt={140}
      entryStyle="rise"
      camera={{ scaleFrom: 0.96, scaleTo: 1.08, panYFrom: 0, panYTo: 30, rotateYFrom: 5, rotateYTo: 0 }}
    >
      <SilkyGroupTopicsReactScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const SideChatsDragAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={2040 + f}
      durationFrames={300}
      headline={isEn ? "Drag to Reorder" : "旁聊拖拽"}
      headlineFadeOutAt={115}
      entryStyle="glideRight"
      ambientTint="rgba(225, 29, 72, 0.07)"
      camera={{ scaleFrom: 0.96, scaleTo: 1.20, panYFrom: 4, panYTo: 162, rotateYFrom: -4, rotateYTo: 1 }}
    >
      <SilkySideChatsDragScreen frame={f} />
    </Silky60PhoneStage>
  );
};

/** ★ VIP 7.0s Live Browser Takeover: 2.50s Hero Focus on In-Chat Google Card -> 60fps Fullscreen -> Hand Back! */
const LiveBrowserTakeoverAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  const cardZoomT = easeInOutCubic(f / 140);
  const fullZoomT = easeInOutCubic((f - 152) / 36);
  const scale = lerp(0.93, 0.985, cardZoomT) - fullZoomT * 0.03 + easeInOutCubic((f - 190) / 220) * 0.04;
  const panY = lerp(12, 4, cardZoomT) + fullZoomT * 8;
  const rotY = lerp(4, -2, easeInOutCubic(f / 420));

  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={2340 + f}
      durationFrames={420}
      headline={isEn ? "Browser Takeover" : "浏览器接管"}
      headlineFadeOutAt={385}
      entryStyle="rise"
      ambientTint="rgba(26, 115, 232, 0.09)"
      camera={{ scaleFrom: 0.93, scaleTo: 0.985 }}
      overrideTransform={{ scale, panX: 0, panY, rotY }}
    >
      <SilkyLiveBrowserTakeoverScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const BubbleReactionAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={2760 + f}
      durationFrames={120}
      headline={isEn ? "Tapback" : "弹性回应"}
      headlineFadeOutAt={68}
      entryStyle="glideLeft"
      camera={{ scaleFrom: 0.96, scaleTo: 1.16, panYFrom: 6, panYTo: 76, rotateYFrom: -3, rotateYTo: 1 }}
    >
      <SilkyBubbleReactionScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const ProfilePokeSoulAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={2880 + f}
      durationFrames={240}
      headline={isEn ? "Soul & Memory" : "灵魂与记忆"}
      headlineFadeOutAt={125}
      entryStyle="glideRight"
      camera={{ scaleFrom: 0.96, scaleTo: 1.13, panYFrom: 16, panYTo: -16, rotateYFrom: -4, rotateYTo: 2 }}
    >
      <SilkyProfilePokeSoulScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const PullDownMiniProgramsAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={3240 + f}
      durationFrames={150}
      headline={isEn ? "Mini Apps" : "一拉，小程序"}
      headlineFadeOutAt={105}
      entryStyle="rise"
      ambientTint="rgba(67, 56, 202, 0.08)"
      camera={{ scaleFrom: 0.96, scaleTo: 1.08, panYFrom: 0, panYTo: 40, rotateYFrom: -5, rotateYTo: 0 }}
    >
      <SilkyPullDownMiniProgramsScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const PullDownPluginsAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={3390 + f}
      durationFrames={150}
      headline={isEn ? "Plugins" : "一拉，全插件"}
      headlineFadeOutAt={105}
      entryStyle="glideLeft"
      ambientTint="rgba(15, 118, 110, 0.08)"
      camera={{ scaleFrom: 0.96, scaleTo: 1.08, panYFrom: 0, panYTo: 44, rotateYFrom: 5, rotateYTo: 0 }}
    >
      <SilkyPullDownPluginsScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const TiboChiefDockAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  const enterS = appleSpring(f, 0, { damping: 26, stiffness: 195, mass: 0.9 });
  const zoomInT = easeInOutCubic((f - 58) / 48);
  const zoomOutT = easeInOutCubic((f - 156) / 52);
  const macroAmt = clamp01(zoomInT - zoomOutT);

  const scale = lerp(0.95, 1.22, macroAmt);
  const panY = lerp(0, -162, macroAmt) + (1 - enterS) * 52;
  const rotY = lerp(-4.5, 0, easeInOutCubic(f / 60));

  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={3540 + f}
      durationFrames={240}
      headline={isEn ? "Snap to Dock" : "磁吸底栏"}
      headlineFadeOutAt={52}
      entryStyle="cut"
      camera={{ scaleFrom: 0.95, scaleTo: 1.22 }}
      overrideTransform={{ scale, panX: 0, panY, rotY }}
    >
      <SilkyTiboChiefDockScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const GlobalSearchAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={3780 + f}
      durationFrames={120}
      headline={isEn ? "Global Search" : "全域搜索"}
      entryStyle="glideLeft"
      camera={{ scaleFrom: 1.18, scaleTo: 1.35, panYFrom: 205, panYTo: 295, rotateYFrom: 4, rotateYTo: 0 }}
    >
      <SilkyGlobalSearchScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const MultiHostSwitchAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={3900 + f}
      durationFrames={120}
      headline={isEn ? "Multi-Host" : "多主机互联"}
      headlineFadeOutAt={68}
      entryStyle="glideRight"
      camera={{ scaleFrom: 0.96, scaleTo: 1.15, panYFrom: 4, panYTo: 90, rotateYFrom: -4, rotateYTo: 0 }}
    >
      <SilkyMultiHostSyncScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const ProjectsTasksParallaxAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={4020 + f}
      durationFrames={270}
      headline={isEn ? (f >= 158 ? "Scheduled" : "Projects") : f >= 158 ? "定时任务" : "项目管理"}
      headlineFadeOutAt={245}
      headlineSwapAtFrames={[158]}
      entryStyle="rise"
      camera={{ scaleFrom: 0.95, scaleTo: 1.04, panYFrom: 4, panYTo: 22, rotateYFrom: 4, rotateYTo: -2 }}
    >
      <SilkyProjectsTasksParallaxScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const VoiceMediaPreviewAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={4290 + f}
      durationFrames={300}
      headline={isEn ? (f >= 176 ? "Live Voice" : "Media Preview") : f >= 176 ? "实时语音" : "原生预览"}
      headlineFadeOutAt={275}
      headlineSwapAtFrames={[176]}
      entryStyle="glideLeft"
      camera={{ scaleFrom: 0.95, scaleTo: 1.05, panYFrom: 4, panYTo: 14, rotateYFrom: -4, rotateYTo: 2 }}
    >
      <SilkyVoiceMediaPreviewScreen frame={f} globalFrame={4290 + f} />
    </Silky60PhoneStage>
  );
};

const Theme7ColorsAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  const paletteTints = [
    "rgba(15, 18, 30, 0.08)",
    "rgba(26, 86, 219, 0.14)",
    "rgba(15, 138, 104, 0.14)",
    "rgba(91, 70, 229, 0.15)",
    "rgba(180, 83, 9, 0.14)",
    "rgba(190, 18, 60, 0.15)",
  ];
  const colorIdx = Math.min(paletteTints.length - 1, Math.floor(Math.max(0, f - 16) / 24));

  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={4590 + f}
      durationFrames={150}
      headline={isEn ? "7 Accents" : "主题随心"}
      headlineFadeOutAt={80}
      entryStyle="glideRight"
      ambientTint={paletteTints[colorIdx]}
      camera={{ scaleFrom: 0.95, scaleTo: 1.20, panYFrom: 6, panYTo: -58, rotateYFrom: -4, rotateYTo: 3 }}
    >
      <SilkyTheme7ColorsScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const GrokbotZooAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={4770 + f}
      durationFrames={150}
      entryStyle="rise"
      ambientTint="rgba(124, 58, 237, 0.09)"
      camera={{ scaleFrom: 1.00, scaleTo: 1.18, panYFrom: -8, panYTo: -68, rotateYFrom: 5, rotateYTo: -2 }}
    >
      <SilkyGrokbotZooScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const ThemeFlipDarkUsageAct: React.FC = () => {
  const f = useCurrentFrame();
  const isEn = usePromoLang() === "en";
  const usageZoomT = easeInOutCubic((f - 216) / 40);
  const scale = lerp(0.95, 0.99, easeInOutCubic(f / 210)) + usageZoomT * 0.20;
  const panY = usageZoomT * -68;
  const panX = usageZoomT * -24;
  const rotY = lerp(-5, 3, easeInOutCubic(f / 280));

  return (
    <Silky60PhoneStage
      localFrame={f}
      globalFrame={4920 + f}
      durationFrames={300}
      headline={isEn ? "Porcelain" : "瓷白"}
      darkHeadline={isEn ? "Obsidian" : "曜黑"}
      flipDarkAtFrame={60}
      headlineFadeOutAt={210}
      headlineSwapAtFrames={[64]}
      entryStyle="rise"
      ambientTint="rgba(160, 185, 255, 0.22)"
      camera={{ scaleFrom: 0.95, scaleTo: 0.99 }}
      overrideTransform={{ scale, panX, panY, rotY }}
    >
      <SilkyThemeFlipDarkUsageScreen frame={f} />
    </Silky60PhoneStage>
  );
};

const DualPhoneClimaxAct: React.FC = () => {
  const f = useCurrentFrame();
  return (
    <SilkyDualPhoneStage
      leftLayer="24_dual_light"
      rightLayer="24_dual_dark"
      localFrame={f}
      globalFrame={5220 + f}
      durationFrames={120}
    />
  );
};

const OutroAct: React.FC = () => (
  <AppleOutroCard localFrame={useCurrentFrame()} durationFrames={180} winkAtFrame={105} />
);
