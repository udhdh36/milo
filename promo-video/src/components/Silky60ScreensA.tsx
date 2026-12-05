import React from "react";
import { Img } from "remotion";
import { appleSpring, clamp01, easeInOutCubic, lerp } from "../appleBeat";
import { FONT_SANS } from "../theme";
import {
  FullScreenImg,
  PROMOTION_PARALLAX,
  PROMOTION_POPOVER,
  PROMOTION_SHEET,
  PROMOTION_SLIDE,
  ParallaxPushView,
  TouchRipple,
  VelocityBlur,
  springWithVel,
  uiAsset,
  usePromoLang,
} from "./Silky60PhoneStage";

/** Smooth responsive S-curve (never flat-stalls at t≈0 like cubic!) */
const easeInOutSine = (t: number): number => 0.5 - 0.5 * Math.cos(Math.PI * clamp01(t));

/** #9 Poetic Zen Greeting + #3 Floating Morph Composer (TRUE 60FPS Subpixel Spring + Shutter Blur!) */
export const SilkyGreetingMorphScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const pop = springWithVel(frame, 36, PROMOTION_POPOVER);
  const popS = pop.val;
  const composerCross = easeInOutSine((frame - 36) / 14);
  const cardTop = isEn ? 1326 : 1302;
  const cardH = isEn ? 713 : 737;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name="01_zen_base" />

      {composerCross > 0.01 && (
        <div
          style={{
            position: "absolute",
            left: 0,
            top: 2020,
            width: 1080,
            height: 380,
            overflow: "hidden",
            opacity: composerCross,
          }}
        >
          <FullScreenImg name="01_zen_morph_open" style={{ transform: "translate3d(0, -2020px, 0)" }} />
        </div>
      )}

      {popS > 0.005 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(15, 18, 28, ${(popS * 0.055).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {popS > 0.005 && (
        <VelocityBlur
          id="mb-morph"
          vy={-pop.vel * 48}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 513,
            height: cardH,
            borderRadius: 46,
            overflow: "hidden",
            transformOrigin: "14% 100%",
            transform: `translate3d(33px, ${(cardTop + (1 - popS) * 44).toFixed(3)}px, 0) scale(${lerp(0.76, 1.0, popS).toFixed(4)})`,
            opacity: clamp01(popS * 1.45),
            boxShadow: `0 ${(26 * popS).toFixed(1)}px ${(64 * popS).toFixed(1)}px rgba(15, 18, 28, ${(0.14 * popS).toFixed(3)}), 0 0 0 1.5px rgba(0,0,0,0.05)`,
          }}
        >
          <Img src={uiAsset("01_morph_card", lang)} style={{ width: 513, height: cardH, display: "block" }} />
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={34} x={112} y={2114} />
    </div>
  );
};

/** #1 Borderless Kinetic Dock -> #2a ProMotion Frosted Drawer -> ★ NEW Light Sidebar Usage Popover */
export const SilkyDockFrostedUsageScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const usageTop = isEn ? 968 : 964;
  const usageH = isEn ? 1192 : 1196;
  const bObj = springWithVel(frame, 42, PROMOTION_PARALLAX);
  const pObj = springWithVel(frame, 92, PROMOTION_PARALLAX);
  const cObj = springWithVel(frame, 142, PROMOTION_PARALLAX);

  const sBots = bObj.val;
  const sPanel = pObj.val;
  const sBackChat = cObj.val;

  // Gliding kinetic dock indicator pill across 3 tabs: Chat(218) -> Bots(540) -> Panel(862) -> Chat(218)
  const dockCenterX =
    lerp(218, 540, sBots) + lerp(0, 322, sPanel) + lerp(0, -644, sBackChat);
  const dockVx = bObj.vel * 322 + pObj.vel * 322 - cObj.vel * 644;

  // ProMotion Frosted Drawer slide from left at f=176 (smooth 35-frame glide + horizontal shutter blur!)
  const drawerObj = springWithVel(frame, 176, PROMOTION_SLIDE);
  const drawerS = drawerObj.val;
  const drawerVx = drawerObj.vel * 1080;

  // NEW Light Sidebar Usage Popover spring-up at f=254
  const usageObj = springWithVel(frame, 254, PROMOTION_POPOVER);
  const usageS = usageObj.val;
  const sheenT = clamp01((frame - 274) / 36);

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <div
        style={{
          position: "absolute",
          inset: 0,
          transform: `translate3d(${(drawerS * 92).toFixed(3)}px, 0, 0) scale(${lerp(1.0, 0.965, drawerS).toFixed(4)})`,
          filter: drawerS > 0.02 ? `blur(${(drawerS * 14).toFixed(1)}px)` : "none",
        }}
      >
        <FullScreenImg name="02_tab_chat" />

        {sBots > 0.004 && sBackChat < 0.996 && (
          <VelocityBlur
            id="mb-tab-bots"
            vx={-bObj.vel * 140}
            style={{
              position: "absolute",
              inset: 0,
              opacity: sBots * (1 - sPanel),
              transform: `translate3d(${lerp(140, 0, sBots).toFixed(3)}px, 0, 0)`,
            }}
          >
            <FullScreenImg name="02_tab_bots" />
          </VelocityBlur>
        )}

        {sPanel > 0.004 && sBackChat < 0.996 && (
          <VelocityBlur
            id="mb-tab-panel"
            vx={-pObj.vel * 140}
            style={{
              position: "absolute",
              inset: 0,
              opacity: sPanel * (1 - sBackChat),
              transform: `translate3d(${lerp(140, 0, sPanel).toFixed(3)}px, 0, 0)`,
            }}
          >
            <FullScreenImg name="02_tab_panel" />
          </VelocityBlur>
        )}

        {sBackChat > 0.004 && (
          <VelocityBlur
            id="mb-tab-chat"
            vx={cObj.vel * 140}
            style={{
              position: "absolute",
              inset: 0,
              opacity: sBackChat,
              transform: `translate3d(${lerp(-140, 0, sBackChat).toFixed(3)}px, 0, 0)`,
            }}
          >
            <FullScreenImg name="02_tab_chat" />
          </VelocityBlur>
        )}

        {/* Kinetic Glass Dock Capsule Pill visibly gliding at TRUE 60FPS across the 3 tabs! */}
        {Math.abs(dockVx) > 1.5 && (
          <VelocityBlur
            id="mb-dock-pill"
            vx={dockVx}
            shutter={0.22}
            style={{
              position: "absolute",
              left: 0,
              top: 0,
              width: 176,
              height: 112,
              borderRadius: 999,
              backgroundColor: "rgba(15, 18, 28, 0.075)",
              border: "2px solid rgba(15, 18, 28, 0.06)",
              opacity: clamp01((Math.abs(dockVx) - 1.5) / 6),
              transform: `translate3d(${(dockCenterX - 88).toFixed(3)}px, 2212px, 0) scaleX(${(1 + Math.min(0.18, Math.abs(dockVx) * 0.003)).toFixed(4)})`,
              pointerEvents: "none",
            }}
          >
            <div />
          </VelocityBlur>
        )}
      </div>

      {/* ProMotion 60fps Frosted Overlay Drawer with 180° Horizontal Shutter Blur! */}
      {drawerS > 0.003 && (
        <VelocityBlur
          id="mb-drawer-l"
          vx={drawerVx}
          shutter={0.24}
          style={{
            position: "absolute",
            inset: 0,
            transform: `translate3d(${lerp(-1080, 0, drawerS).toFixed(3)}px, 0, 0)`,
            boxShadow:
              drawerS < 0.998
                ? `28px 0 68px rgba(15,18,28,${(clamp01((1 - drawerS) * 10) * 0.16).toFixed(4)})`
                : "none",
          }}
        >
          <FullScreenImg name="02_drawer_light" />
        </VelocityBlur>
      )}

      {usageS > 0.004 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(15, 18, 28, ${(usageS * 0.09).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {/* ★ NEW Light Sidebar Usage Floating Popover springing up at TRUE 60FPS! */}
      {usageS > 0.004 && (
        <VelocityBlur
          id="mb-usage-l"
          vy={-usageObj.vel * 96}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 796,
            height: usageH,
            borderRadius: 56,
            overflow: "hidden",
            transformOrigin: "78% 100%",
            transform: `translate3d(251px, ${(usageTop + (1 - usageS) * 64).toFixed(3)}px, 0) scale(${lerp(0.80, 1.0, usageS).toFixed(4)})`,
            opacity: clamp01(usageS * 1.45),
            boxShadow: `0 ${(34 * usageS).toFixed(1)}px ${(88 * usageS).toFixed(1)}px rgba(15, 18, 28, ${(0.22 * usageS).toFixed(3)}), 0 0 0 1.5px rgba(0,0,0,0.06)`,
          }}
        >
          <Img src={uiAsset("02_usage_light_card", lang)} style={{ width: 796, height: usageH, display: "block" }} />
          {sheenT > 0 && sheenT < 1 && (
            <div
              style={{
                position: "absolute",
                inset: 0,
                background: `linear-gradient(108deg, transparent ${(lerp(-25, 115, sheenT) - 18).toFixed(1)}%, rgba(255,255,255,0.42) ${lerp(-25, 115, sheenT).toFixed(1)}%, transparent ${(lerp(-25, 115, sheenT) + 18).toFixed(1)}%)`,
                pointerEvents: "none",
              }}
            />
          )}
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={40} x={540} y={2268} />
      <TouchRipple frame={frame} at={90} x={862} y={2268} />
      <TouchRipple frame={frame} at={140} x={218} y={2268} />
      <TouchRipple frame={frame} at={174} x={115} y={205} />
      <TouchRipple frame={frame} at={252} x={885} y={2248} />
    </div>
  );
};

/** ★ BONUS B: Composer ModelSelectorSheet Popover (pure subpixel transform + velocity blur!) */
export const SilkyComposerModelPickerScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const openObj = springWithVel(frame, 18, PROMOTION_POPOVER);
  const agyObj = springWithVel(frame, 76, PROMOTION_SHEET);
  const gptObj = springWithVel(frame, 142, PROMOTION_SHEET);

  const openS = openObj.val;
  const toAgy = agyObj.val;
  const toGpt = gptObj.val;

  const clTop = isEn ? 892 : 887;
  const agTop = isEn ? 448 : 437;
  const gpTop = isEn ? 466 : 434;
  const clW = isEn ? 828 : 817;
  const clH = isEn ? 1172 : 1173;
  const agH = isEn ? 1616 : 1623;
  const gpH = isEn ? 1598 : 1626;

  const cardTop = lerp(clTop, agTop, toAgy) + lerp(0, gpTop - agTop, toGpt);
  const cardLeft = lerp(isEn ? 33 : 38, 33, toAgy);
  const cardW = lerp(clW, 828, toAgy);
  const cardH = lerp(clH, agH, toAgy) + lerp(0, gpH - agH, toGpt);
  const velY = -openObj.vel * 76 - agyObj.vel * (clTop - agTop);

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name="03_picker_base" />

      {toAgy > 0.04 && (
        <div style={{ position: "absolute", left: 0, top: 2050, width: 1080, height: 350, overflow: "hidden", opacity: toAgy * (1 - toGpt) }}>
          <FullScreenImg name="03_picker_antigravity" style={{ transform: "translate3d(0, -2050px, 0)" }} />
        </div>
      )}
      {toGpt > 0.04 && (
        <div style={{ position: "absolute", left: 0, top: 2050, width: 1080, height: 350, overflow: "hidden", opacity: toGpt }}>
          <FullScreenImg name="03_picker_chatgpt" style={{ transform: "translate3d(0, -2050px, 0)" }} />
        </div>
      )}

      {openS > 0.005 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(15, 18, 28, ${(openS * 0.075).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {openS > 0.005 && (
        <VelocityBlur
          id="mb-picker"
          vy={velY * 0.45}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: cardW,
            height: cardH,
            borderRadius: 56,
            overflow: "hidden",
            backgroundColor: "#FFFFFF",
            transformOrigin: "32% 100%",
            transform: `translate3d(${cardLeft.toFixed(3)}px, ${(cardTop + (1 - openS) * 64).toFixed(3)}px, 0) scale(${lerp(0.80, 1.0, openS).toFixed(4)})`,
            opacity: clamp01(openS * 1.45),
            boxShadow: `0 ${(32 * openS).toFixed(1)}px ${(84 * openS).toFixed(1)}px rgba(15, 18, 28, ${(0.18 * openS).toFixed(3)}), 0 0 0 1.5px rgba(0,0,0,0.05)`,
          }}
        >
          <Img
            src={uiAsset("03_sheet_claude", lang)}
            style={{ position: "absolute", left: 0, bottom: 0, width: clW, height: clH, opacity: 1 - toAgy, display: "block" }}
          />
          {toAgy > 0.005 && toGpt < 0.995 && (
            <Img
              src={uiAsset("03_sheet_antigravity", lang)}
              style={{ position: "absolute", left: 0, top: 0, width: 828, height: agH, opacity: toAgy * (1 - toGpt), display: "block" }}
            />
          )}
          {toGpt > 0.005 && (
            <Img
              src={uiAsset("03_sheet_chatgpt", lang)}
              style={{ position: "absolute", left: 0, top: 0, width: 828, height: gpH, opacity: toGpt, display: "block" }}
            />
          )}
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={16} x={315} y={2112} />
      <TouchRipple frame={frame} at={74} x={isEn ? 535 : 556} y={isEn ? 1168 : 1210} />
      <TouchRipple frame={frame} at={140} x={isEn ? 340 : 360} y={isEn ? 724 : 775} />
    </div>
  );
};

/** ★ #12a TRUE 60FPS Native Claude Opus 5.5 Star-Orbit Thinking & Token-by-Token Streaming! */
export const SilkyClaudeLiveStreamScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const sendObj = springWithVel(frame, 6, PROMOTION_SHEET);
  const sendS = sendObj.val;
  const badgeS = appleSpring(frame, 18, PROMOTION_POPOVER);
  const isDone = frame >= 204;
  const doneT = easeInOutSine((frame - 204) / 14);

  const streamLines = isEn
    ? [
        { kind: "h1", text: "Kyoto in 3 Days · Light & Coffee" },
        { kind: "h2", text: "• Day 1 · Higashiyama Dawn" },
        { kind: "body", text: "Nanzen-ji Aqueduct → % Arabica Higashiyama" },
        { kind: "h2", text: "• Day 2 · Kamogawa Geometry" },
        { kind: "body", text: "Garden of Fine Arts → Weekenders Coffee" },
        { kind: "h2", text: "• Day 3 · Arashiyama Stillness" },
        { kind: "body", text: "Fukuda Art Museum → Katsura River Timelapse" },
        { kind: "quote", text: "Skip peak crowds — seamless walk & rail rhythm." },
      ]
    : [
        { kind: "h1", text: "京都三日 · 光影与咖啡" },
        { kind: "h2", text: "• Day 1 · 东山晨光" },
        { kind: "body", text: "南禅寺水路阁 → % Arabica 东山首店" },
        { kind: "h2", text: "• Day 2 · 鸭川几何" },
        { kind: "body", text: "陶板名画之庭 → Weekenders Coffee" },
        { kind: "h2", text: "• Day 3 · 岚山静谧" },
        { kind: "body", text: "福田美术馆 → 桂川日落延时" },
        { kind: "quote", text: "避开人流高峰，全程步行与电车无缝衔接。" },
      ];
  const totalChars = streamLines.reduce((acc, l) => acc + l.text.length, 0);
  const progress = easeInOutSine((frame - 58) / 142);
  const visibleChars = Math.floor(progress * totalChars);

  let consumed = 0;
  const renderedLines = streamLines.map((line) => {
    const start = consumed;
    consumed += line.text.length;
    const shown = Math.max(0, Math.min(line.text.length, visibleChars - start));
    return { ...line, shownText: line.text.slice(0, shown) };
  });

  const orbitDeg = frame * 6.5;
  const elapsedSec = frame < 110 ? "0s" : frame < 170 ? "1s" : "1.2s";
  const thinkText = isEn
    ? frame < 62
      ? "Analyzing context & planning..."
      : isDone
      ? "Thought · 1.2s"
      : "Thinking: Sequencing Higashiyama, Kamogawa & Arashiyama..."
    : frame < 62
    ? "正在分析上下文与规划..."
    : isDone
    ? "已思考 · 1.2s"
    : "思考：按光影层次串联东山、鸭川与岚山三段路线...";

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#FAFAFA", fontFamily: FONT_SANS }}>
      <div style={{ position: "absolute", left: 0, top: 0, width: 1080, height: 265, overflow: "hidden" }}>
        <FullScreenImg name="04_claude_thinking" />
      </div>

      <div style={{ position: "absolute", left: 0, top: 1930, width: 1080, height: 470, overflow: "hidden" }}>
        <FullScreenImg name="04_claude_thinking" style={{ transform: "translate3d(0, -1930px, 0)", opacity: 1 - doneT }} />
        {doneT > 0.01 && (
          <FullScreenImg name="04_claude_done" style={{ transform: "translate3d(0, -1930px, 0)", opacity: doneT }} />
        )}
      </div>

      <div style={{ position: "absolute", left: 48, right: 48, top: 292 }}>
        <VelocityBlur
          id="mb-send"
          vy={-sendObj.vel * 160}
          style={{
            display: "flex",
            justifyContent: "flex-end",
            transform: `translate3d(0, ${((1 - sendS) * 160).toFixed(3)}px, 0) scale(${lerp(0.92, 1.0, sendS).toFixed(4)})`,
            opacity: clamp01(sendS * 1.5),
            marginBottom: 44,
          }}
        >
          <div
            style={{
              backgroundColor: "#141416",
              color: "#FFFFFF",
              fontSize: 39,
              lineHeight: 1.42,
              fontWeight: 500,
              padding: "30px 40px",
              borderRadius: 48,
              maxWidth: 830,
              boxShadow: "0 12px 32px rgba(0,0,0,0.08)",
            }}
          >
            Plan 3-day Kyoto minimal architecture route
          </div>
        </VelocityBlur>

        {badgeS > 0.01 && (
          <div
            style={{
              display: "flex",
              alignItems: "center",
              gap: 16,
              marginBottom: 24,
              opacity: badgeS,
              transform: `translate3d(0, ${((1 - badgeS) * 18).toFixed(2)}px, 0)`,
            }}
          >
            <div
              style={{
                display: "inline-flex",
                alignItems: "center",
                gap: 12,
                backgroundColor: "#F1F1F3",
                padding: "11px 22px",
                borderRadius: 999,
                fontSize: 30,
                fontWeight: 600,
                color: "#1B1B1E",
              }}
            >
              <svg width="28" height="28" viewBox="0 0 24 24" fill="none">
                <path
                  d="M12 2L14.2 8.2L20.5 6.5L15.8 11.4L21.5 15L14.8 15.2L15.8 21.8L11.5 16.5L7.2 21.5L8.6 15L2 14.5L7.8 11L3.5 6L9.8 8.2L12 2Z"
                  fill="#D97757"
                />
              </svg>
              <span>Claude Opus 5.5</span>
            </div>
            <div
              style={{
                backgroundColor: "#F1F1F3",
                padding: "11px 22px",
                borderRadius: 999,
                fontSize: 28,
                fontWeight: 500,
                color: "#6B6B72",
              }}
            >
              {isEn ? "Thinking · Medium" : "思考 · 中"}
            </div>
          </div>
        )}

        {badgeS > 0.01 && (
          <div
            style={{
              display: "flex",
              alignItems: "center",
              justifyContent: "space-between",
              backgroundColor: "#F3F3F6",
              border: "2px solid #E6E6EB",
              borderRadius: 34,
              padding: "24px 32px",
              marginBottom: 42,
              opacity: badgeS,
              transform: `translate3d(0, ${((1 - badgeS) * 20).toFixed(2)}px, 0)`,
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 18, overflow: "hidden" }}>
              {isDone ? (
                <div
                  style={{
                    width: 34,
                    height: 34,
                    borderRadius: 99,
                    backgroundColor: "#16A34A",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                    flexShrink: 0,
                  }}
                >
                  <svg width="20" height="20" viewBox="0 0 20 20" fill="none">
                    <path d="M5 10.5L8.5 14L15 6.5" stroke="#FFFFFF" strokeWidth="2.8" strokeLinecap="round" strokeLinejoin="round" />
                  </svg>
                </div>
              ) : (
                <svg
                  width="36"
                  height="36"
                  viewBox="0 0 36 36"
                  style={{ transform: `rotate(${orbitDeg.toFixed(1)}deg)`, flexShrink: 0 }}
                >
                  <circle cx="18" cy="18" r="13" stroke="rgba(217,119,87,0.22)" strokeWidth="3.2" fill="none" />
                  <path d="M18 5 A13 13 0 0 1 31 18" stroke="#D97757" strokeWidth="3.6" strokeLinecap="round" fill="none" />
                  <circle cx="18" cy="18" r="4" fill="#1B1B1E" />
                </svg>
              )}
              <div
                style={{
                  fontSize: 31,
                  fontWeight: 500,
                  color: isDone ? "#2B2B30" : "#4A4A52",
                  whiteSpace: "nowrap",
                  overflow: "hidden",
                  textOverflow: "ellipsis",
                }}
              >
                {thinkText}
              </div>
            </div>
            {!isDone && (
              <div style={{ fontSize: 28, color: "#8E8E96", fontWeight: 500, marginLeft: 16, flexShrink: 0 }}>
                {elapsedSec}
              </div>
            )}
          </div>
        )}

        <div style={{ display: "flex", flexDirection: "column", gap: 22 }}>
          {renderedLines.map((l, idx) => {
            if (!l.shownText) return null;
            if (l.kind === "h1") {
              return (
                <div key={idx} style={{ fontSize: 44, fontWeight: 700, color: "#111113", letterSpacing: "-0.02em", marginBottom: 4 }}>
                  {l.shownText}
                </div>
              );
            }
            if (l.kind === "h2") {
              return (
                <div key={idx} style={{ fontSize: 38, fontWeight: 700, color: "#18181B", marginTop: 8 }}>
                  {l.shownText}
                </div>
              );
            }
            if (l.kind === "quote") {
              return (
                <div
                  key={idx}
                  style={{
                    fontSize: 34,
                    color: "#4E4E56",
                    borderLeft: "6px solid #18181B",
                    paddingLeft: 24,
                    marginTop: 12,
                    lineHeight: 1.5,
                  }}
                >
                  {l.shownText}
                </div>
              );
            }
            return (
              <div key={idx} style={{ fontSize: 35, color: "#2D2D32", paddingLeft: 32, lineHeight: 1.5 }}>
                {l.shownText}
              </div>
            );
          })}

          {frame >= 24 && !isDone && (
            <div style={{ display: "flex", alignItems: "center", gap: 12, marginTop: 8, opacity: 0.72 }}>
              {[0, 1, 2].map((dot) => {
                const pulse = 0.35 + 0.65 * Math.abs(Math.sin(frame * 0.14 - dot * 0.7));
                return (
                  <div
                    key={dot}
                    style={{
                      width: 11,
                      height: 11,
                      borderRadius: 99,
                      backgroundColor: "#D97757",
                      opacity: pulse,
                      transform: `scale(${(0.8 + pulse * 0.3).toFixed(3)})`,
                    }}
                  />
                );
              })}
              <span style={{ fontSize: 28, color: "#888890", marginLeft: 4 }}>
                {isEn
                  ? frame < 58
                    ? "Reasoning..."
                    : "Generating..."
                  : frame < 58
                  ? "正在推理中..."
                  : "正在继续生成..."}
              </span>
            </div>
          )}

          {doneT > 0.05 && (
            <div
              style={{
                display: "flex",
                alignItems: "center",
                gap: 44,
                marginTop: 18,
                opacity: doneT,
                transform: `translate3d(0, ${((1 - doneT) * 14).toFixed(2)}px, 0)`,
                color: "#7C7C85",
              }}
            >
              {[
                "M8 4h10v12H8z M4 8h2v12h10v2H4z",
                "M6 4v10a4 4 0 004 4h6M16 14l4 4-4 4",
                "M19 12a7 7 0 11-2-4.9L19 9",
                "M12 4v12M8 8l4-4 4 4",
              ].map((d, i) => (
                <svg key={i} width="34" height="34" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                  <path d={d} />
                </svg>
              ))}
            </div>
          )}
        </div>
      </div>
    </div>
  );
};

/** ★ #12b Gemini 4 Neon Tool Timeline -> #14 Subagent 2 -> #15a 1M Context Window Ring (Subpixel + Shutter Blur!) */
export const SilkyTimelineSubagentsContextScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const tlOpen = springWithVel(frame, 18, PROMOTION_SHEET);
  const tlClose = springWithVel(frame, 128, PROMOTION_SHEET);
  const tlAmt = clamp01(tlOpen.val - tlClose.val);

  const subOpen = springWithVel(frame, 150, PROMOTION_POPOVER);
  const subClose = springWithVel(frame, 240, PROMOTION_POPOVER);
  const subAmt = clamp01(subOpen.val - subClose.val);
  const subVy = -(subOpen.vel - subClose.vel) * 64;

  const ctxObj = springWithVel(frame, 256, PROMOTION_POPOVER);
  const ctxS = ctxObj.val;
  const barGlow = clamp01((frame - 275) / 36);

  const subTop = isEn ? 1300 : 1266;
  const subH = isEn ? 450 : 463;
  const ctxLeft = isEn ? 300 : 265;
  const ctxTop = isEn ? 1605 : 1595;
  const ctxH = isEn ? 447 : 457;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name="05_neon_collapsed" />

      {tlAmt > 0.004 && (
        <div
          style={{
            position: "absolute",
            left: 0,
            top: 560,
            width: 1080,
            height: 1380,
            overflow: "hidden",
            clipPath: `inset(0px 0px ${((1 - tlAmt) * 1380).toFixed(2)}px 0px)`,
            opacity: clamp01(tlAmt * 1.6),
          }}
        >
          <FullScreenImg name="05_neon_timeline" style={{ transform: "translate3d(0, -560px, 0)" }} />
        </div>
      )}

      {subAmt > 0.004 && (
        <VelocityBlur
          id="mb-subagent"
          vy={subVy}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 986,
            height: subH,
            borderRadius: 46,
            overflow: "hidden",
            backgroundColor: "#FFFFFF",
            transformOrigin: "18% 100%",
            transform: `translate3d(47px, ${(subTop + (1 - subAmt) * 52).toFixed(3)}px, 0) scale(${lerp(0.84, 1.0, subAmt).toFixed(4)})`,
            opacity: clamp01(subAmt * 1.45),
            boxShadow: `0 ${(26 * subAmt).toFixed(1)}px ${(68 * subAmt).toFixed(1)}px rgba(15, 18, 28, ${(0.18 * subAmt).toFixed(3)}), 0 0 0 1.5px rgba(0,0,0,0.06)`,
          }}
        >
          <Img src={uiAsset("05_subagent_card", lang)} style={{ width: 986, height: subH, display: "block" }} />
        </VelocityBlur>
      )}

      {ctxS > 0.004 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(15, 18, 28, ${(ctxS * 0.08).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {ctxS > 0.004 && (
        <VelocityBlur
          id="mb-ctx"
          vy={-ctxObj.vel * 64}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 733,
            height: ctxH,
            borderRadius: 52,
            overflow: "hidden",
            transformOrigin: "78% 100%",
            transform: `translate3d(${ctxLeft}px, ${(ctxTop + (1 - ctxS) * 54).toFixed(3)}px, 0) scale(${lerp(0.80, 1.0, ctxS).toFixed(4)})`,
            opacity: clamp01(ctxS * 1.45),
            boxShadow: `0 ${(30 * ctxS).toFixed(1)}px ${(80 * ctxS).toFixed(1)}px rgba(15, 18, 28, ${(0.22 * ctxS).toFixed(3)}), 0 0 0 1.5px rgba(0,0,0,0.06)`,
          }}
        >
          <Img src={uiAsset("05_context_card", lang)} style={{ width: 733, height: ctxH, display: "block" }} />
          {barGlow > 0 && barGlow < 1 && (
            <div
              style={{
                position: "absolute",
                inset: 0,
                background: `linear-gradient(108deg, transparent ${(lerp(-20, 120, barGlow) - 18).toFixed(1)}%, rgba(255,255,255,0.45) ${lerp(-20, 120, barGlow).toFixed(1)}%, transparent ${(lerp(-20, 120, barGlow) + 18).toFixed(1)}%)`,
                pointerEvents: "none",
              }}
            />
          )}
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={16} x={540} y={635} />
      <TouchRipple frame={frame} at={148} x={isEn ? 207 : 235} y={isEn ? 1787 : 1795} />
      <TouchRipple frame={frame} at={254} x={isEn ? 666 : 795} y={isEn ? 2118 : 2114} />
    </div>
  );
};

/** ★ #11 Multi-Engine (ChatGPT GPT-6.2-Sol -> 自动编辑 -> Claude Opus 5.5 -> 超高) */
export const SilkyEnginesPermsScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const tAuto = easeInOutSine((frame - 36) / 14);
  const tClaude = easeInOutSine((frame - 74) / 16);
  const tUHigh = easeInOutSine((frame - 112) / 14);

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name="06_eng_chatgpt" />
      {tAuto > 0.005 && <FullScreenImg name="06_eng_chatgpt_auto" opacity={tAuto * (1 - tClaude)} />}
      {tClaude > 0.005 && <FullScreenImg name="06_eng_claude" opacity={tClaude * (1 - tUHigh)} />}
      {tUHigh > 0.005 && <FullScreenImg name="06_eng_claude_uhigh" opacity={tUHigh} />}

      <TouchRipple frame={frame} at={34} x={680} y={445} />
      <TouchRipple frame={frame} at={72} x={175} y={725} />
      <TouchRipple frame={frame} at={110} x={675} y={580} />
    </div>
  );
};

/** ★ #13 Claude Opus 5.5 Approval Card (Amber 待审批 -> Tap -> Emerald 已批准) + Code Diff (+24 -8) Unfurl! */
export const SilkyApprovalDiffScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const approveS = appleSpring(frame, 42, PROMOTION_POPOVER);
  const diffS = appleSpring(frame, 52, PROMOTION_SHEET);
  const glowPulse = frame >= 42 && frame < 76 ? Math.exp(-(frame - 42) * 0.14) : 0;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#FAFAFA", fontFamily: FONT_SANS }}>
      <FullScreenImg name="07_approval_diff" />

      {diffS < 0.998 && (
        <div
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 1080,
            height: 440,
            backgroundColor: "#FAFAFA",
            transform: `translate3d(0, ${lerp(isEn ? 1004 : 1062, 1420, diffS).toFixed(3)}px, 0)`,
            pointerEvents: "none",
          }}
        />
      )}

      {approveS < 0.99 && (
        <div
          style={{
            position: "absolute",
            left: isEn ? 842 : 828,
            top: isEn ? 806 : 855,
            padding: isEn ? "8px 24px" : "10px 26px",
            borderRadius: 999,
            backgroundColor: "#FEF3C7",
            border: "2px solid #F59E0B",
            color: "#B45309",
            fontSize: 27,
            fontWeight: 700,
            opacity: 1 - approveS,
            transform: `scale(${lerp(1.0, 0.85, approveS).toFixed(4)})`,
          }}
        >
          {isEn ? "Pending" : "待审批"}
        </div>
      )}

      {glowPulse > 0.02 && (
        <div
          style={{
            position: "absolute",
            left: 44,
            top: isEn ? 792 : 826,
            width: 992,
            height: isEn ? 204 : 234,
            borderRadius: 36,
            border: `4px solid rgba(16, 185, 129, ${(glowPulse * 0.75).toFixed(3)})`,
            boxShadow: `0 0 ${(44 * glowPulse).toFixed(1)}px rgba(16, 185, 129, ${(glowPulse * 0.35).toFixed(3)})`,
            pointerEvents: "none",
          }}
        />
      )}

      <TouchRipple frame={frame} at={40} x={isEn ? 920 : 885} y={isEn ? 838 : 890} />
    </div>
  );
};

/** #15b Gemini 4 Neon ForkSessionSheet (ProMotion Bottom Sheet Glide + Vertical Shutter Blur!) */
export const SilkyForkSessionScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const sheetObj = springWithVel(frame, 18, PROMOTION_SHEET);
  const sheetS = sheetObj.val;
  const sheetTop = isEn ? 1678 : 1670;
  const sheetH = isEn ? 722 : 730;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name="08_fork_base" />

      {sheetS > 0.004 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(10, 12, 18, ${(sheetS * 0.34).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {sheetS > 0.004 && (
        <VelocityBlur
          id="mb-fork"
          vy={-sheetObj.vel * 760}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 1080,
            height: sheetH,
            borderRadius: "64px 64px 0 0",
            overflow: "hidden",
            transform: `translate3d(0, ${(sheetTop + (1 - sheetS) * 760).toFixed(3)}px, 0)`,
            boxShadow: "0 -24px 64px rgba(0,0,0,0.16)",
          }}
        >
          <Img src={uiAsset("08_fork_sheet", lang)} style={{ width: 1080, height: sheetH, display: "block" }} />
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={16} x={isEn ? 358 : 315} y={isEn ? 1576 : 1645} />
      <TouchRipple frame={frame} at={78} x={480} y={1975} />
    </div>
  );
};

/** ★ #17 Multi-Bot Parallel Group Chat + #Topics + Reply Quote + Elastic 🔥 Pop (ProMotion Parallax + Shutter Blur!) */
export const SilkyGroupTopicsReactScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const pushObj = springWithVel(frame, 18, PROMOTION_PARALLAX);
  const topicObj = springWithVel(frame, 88, PROMOTION_SHEET);
  const firePop = appleSpring(frame, 136, { damping: 14, stiffness: 240, mass: 0.78 });
  const fireHalo = frame >= 136 && frame < 170 ? Math.exp(-(frame - 136) * 0.14) : 0;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <ParallaxPushView
        id="mb-group"
        progress={pushObj.val}
        velocity={pushObj.vel}
        base={<FullScreenImg name="09_group_list" />}
        pushed={
          <div style={{ position: "absolute", inset: 0 }}>
            <FullScreenImg name="09_group_topic2" />
            {topicObj.val > 0.005 && (
              <VelocityBlur
                id="mb-topic"
                vx={topicObj.vel * 64}
                style={{
                  position: "absolute",
                  inset: 0,
                  opacity: topicObj.val,
                  transform: `translate3d(${lerp(-64, 0, topicObj.val).toFixed(3)}px, 0, 0)`,
                }}
              >
                <FullScreenImg name="09_group_topic1" />
              </VelocityBlur>
            )}
            {fireHalo > 0.02 && (
              <div
                style={{
                  position: "absolute",
                  left: 938,
                  top: 1088,
                  width: 82,
                  height: 82,
                  borderRadius: 99,
                  border: `4px solid rgba(249, 115, 22, ${(fireHalo * 0.85).toFixed(3)})`,
                  transform: `scale(${lerp(0.75, 1.45, 1 - fireHalo).toFixed(4)})`,
                  pointerEvents: "none",
                }}
              />
            )}
            {frame >= 136 && frame < 172 && (
              <div
                style={{
                  position: "absolute",
                  left: 944,
                  top: 1094,
                  width: 70,
                  height: 70,
                  borderRadius: 99,
                  backgroundColor: "rgba(255,255,255,0.92)",
                  border: "2px solid rgba(249,115,22,0.45)",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  fontSize: 36,
                  opacity: clamp01((172 - frame) / 12),
                  transform: `scale(${lerp(0.4, 1.0, firePop).toFixed(4)})`,
                  boxShadow: "0 8px 24px rgba(249,115,22,0.22)",
                }}
              >
                🔥
              </div>
            )}
          </div>
        }
      />

      <TouchRipple frame={frame} at={16} x={480} y={415} />
      <TouchRipple frame={frame} at={86} x={198} y={345} />
    </div>
  );
};

/** ★ #18 Single-Bot Top Side Chats + SHOWSTOPPER 100% Subpixel GPU translate3d 60fps Drag Reorder + Shutter Blur! */
export const SilkySideChatsDragScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const toMotion = springWithVel(frame, 42, PROMOTION_PARALLAX);

  const liftObj = springWithVel(frame, 88, { damping: 20, stiffness: 210, mass: 0.9 });
  const dropObj = springWithVel(frame, 206, { damping: 22, stiffness: 210, mass: 0.9 });
  const isLifted = clamp01(liftObj.val - dropObj.val);

  const dragStartX = isEn ? 736 : 742;
  const dragEndX = isEn ? 216 : 232;

  // Responsive smooth S-curve (easeInOutSine) — glides continuously on every single frame (ZERO 2-frame stall!)
  const calcDrag = (fr: number) => {
    const t = easeInOutSine((fr - 108) / 92);
    const x = lerp(dragStartX, dragEndX, t);
    const y = 310 - isLifted * 16 - Math.sin(t * Math.PI) * 18;
    return { x, y, t };
  };
  const cur = calcDrag(frame);
  const prev = calcDrag(Math.max(0, frame - 1));
  const dragVx = cur.x - prev.x;
  const dragVy = cur.y - prev.y;

  const dragScale = lerp(1.0, 1.13, isLifted);
  const dragRot = Math.sin(cur.t * Math.PI) * -2.8;

  // Sibling pills spring-displace right via PURE subpixel translate3d + horizontal motion blur!
  const shiftLightObj = springWithVel(frame, 138, PROMOTION_PARALLAX);
  const shiftColorObj = springWithVel(frame, 166, PROMOTION_PARALLAX);
  const lightX = lerp(isEn ? 426 : 486, isEn ? 746 : 752, shiftLightObj.val);
  const colorX = lerp(isEn ? 216 : 232, isEn ? 536 : 496, shiftColorObj.val);

  const pillBaseStyle: React.CSSProperties = {
    position: "absolute",
    left: 0,
    top: 0,
    height: 74,
    padding: isEn ? "0 24px" : "0 28px",
    borderRadius: 999,
    display: "flex",
    alignItems: "center",
    gap: 10,
    fontSize: isEn ? 27 : 29,
    fontWeight: 500,
    whiteSpace: "nowrap",
    fontFamily: FONT_SANS,
  };

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name="10_side_color" />
      {toMotion.val > 0.005 && (
        <VelocityBlur
          id="mb-side-switch"
          vx={-toMotion.vel * 160}
          style={{
            position: "absolute",
            inset: 0,
            opacity: toMotion.val,
            transform: `translate3d(${lerp(160, 0, toMotion.val).toFixed(3)}px, 0, 0)`,
          }}
        >
          <FullScreenImg name="10_side_motion_pre" />
        </VelocityBlur>
      )}

      {frame >= 74 && (
        <>
          <div style={{ position: "absolute", left: 0, top: 290, width: 1080, height: 112, backgroundColor: "#FAFAFA" }} />

          {/* Pill 0: # 主聊 / # Main (fixed) */}
          <div style={{ ...pillBaseStyle, transform: "translate3d(42px, 310px, 0)", backgroundColor: "#F1F1F4", color: "#6E6E75" }}>
            {isEn ? "# Main" : "# 主聊"}
          </div>

          {/* Pill 1: # 配色灵感 / # Palette */}
          <VelocityBlur
            id="mb-pill-color"
            vx={shiftColorObj.vel * (isEn ? 320 : 264)}
            style={{
              ...pillBaseStyle,
              transform: `translate3d(${colorX.toFixed(3)}px, 310px, 0)`,
              backgroundColor: "#F1F1F4",
              color: "#6E6E75",
            }}
          >
            {isEn ? "# Palette" : "# 配色灵感"}
          </VelocityBlur>

          {/* Pill 2: # 微距光影 / # Macro Light */}
          <VelocityBlur
            id="mb-pill-light"
            vx={shiftLightObj.vel * (isEn ? 320 : 266)}
            style={{
              ...pillBaseStyle,
              transform: `translate3d(${lightX.toFixed(3)}px, 310px, 0)`,
              backgroundColor: "#F1F1F4",
              color: "#6E6E75",
            }}
          >
            {isEn ? "# Macro Light" : "# 微距光影"}
          </VelocityBlur>

          {/* Red '拖入删除' / 'Drop to delete' floating drop zone */}
          {isLifted > 0.02 && (
            <div
              style={{
                position: "absolute",
                left: 0,
                top: 0,
                width: 240,
                display: "flex",
                flexDirection: "column",
                alignItems: "center",
                gap: 18,
                opacity: isLifted,
                transform: `translate3d(420px, ${(1120 + (1 - isLifted) * 44).toFixed(3)}px, 0) scale(${lerp(0.84, 1.0, isLifted).toFixed(4)})`,
              }}
            >
              <div
                style={{
                  width: 136,
                  height: 136,
                  borderRadius: 999,
                  backgroundColor: "rgba(255, 245, 245, 0.96)",
                  border: "3px solid #EF4444",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  boxShadow: "0 18px 46px rgba(239, 68, 68, 0.16)",
                }}
              >
                <svg width="54" height="54" viewBox="0 0 24 24" fill="none" stroke="#EF4444" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                  <path d="M3 6h18M8 6V4h8v2M19 6l-1 14H6L5 6M10 11v6M14 11v6" />
                </svg>
              </div>
              <div style={{ fontSize: 28, color: "#7B7B82", fontWeight: 500, whiteSpace: "nowrap" }}>
                {isEn ? "Drop to delete" : "拖入删除"}
              </div>
            </div>
          )}

          {/* DRAGGED Pill: • # 动效曲线 / • # Spring Curves */}
          <VelocityBlur
            id="mb-pill-drag"
            vx={dragVx}
            vy={dragVy}
            shutter={0.28}
            style={{
              ...pillBaseStyle,
              backgroundColor: "#FFFFFF",
              color: "#111114",
              fontWeight: 700,
              border: `2px solid ${isLifted > 0.1 ? "rgba(15,18,28,0.12)" : "rgba(15,18,28,0.06)"}`,
              transform: `translate3d(${cur.x.toFixed(3)}px, ${cur.y.toFixed(3)}px, 0) scale(${dragScale.toFixed(4)}) rotate(${dragRot.toFixed(3)}deg)`,
              boxShadow:
                isLifted > 0.05
                  ? `0 ${(26 * isLifted).toFixed(1)}px ${(56 * isLifted).toFixed(1)}px rgba(15,18,28,${(0.18 * isLifted).toFixed(3)})`
                  : "0 4px 12px rgba(0,0,0,0.05)",
              zIndex: 25,
            }}
          >
            <span style={{ width: 14, height: 14, borderRadius: 99, backgroundColor: "#141416", display: "inline-block" }} />
            <span>{isEn ? "# Spring Curves" : "# 动效曲线"}</span>
          </VelocityBlur>
        </>
      )}

      <TouchRipple frame={frame} at={40} x={845} y={345} />
      <TouchRipple frame={frame} at={88} x={cur.x + 165} y={cur.y + 56} holdFrames={22} />
    </div>
  );
};

/** ★ #20 VIP UPGRADE: REAL accounts.google.com Live Browser Takeover (dur=420f = 7.0s, 2.50s Chat Card + Subpixel Shared-Element Morph!) */
export const SilkyLiveBrowserTakeoverScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const cardBreath = frame >= 36 && frame < 148 ? 0.5 + 0.5 * Math.sin((frame - 36) * 0.14) : 0;

  const expObj = springWithVel(frame, 152, PROMOTION_SHEET);
  const expS = expObj.val;
  const focusT = easeInOutSine((frame - 238) / 12);
  const handbackS = appleSpring(frame, 326, PROMOTION_SHEET);

  // Floating-point subpixel clipPath expansion matching exact chat preview box!
  const clipTop = lerp(isEn ? 1139 : 900, 0, expS);
  const clipLeft = lerp(isEn ? 98 : 71, 0, expS);
  const clipRight = lerp(isEn ? 1080 - (98 + 843) : 1080 - (71 + 870), 0, expS);
  const clipBottom = lerp(isEn ? 2400 - (1139 + 861) : 2400 - (900 + 950), 0, expS);
  const clipRad = lerp(42, 0, expS);

  const caretVis =
    frame >= 244 && frame < 324
      ? 0.2 + 0.8 * Math.pow(0.5 + 0.5 * Math.sin((frame - 244) * 0.14), 2)
      : 0;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name="11_tk_chat_card" />

      {cardBreath > 0.01 && expS < 0.02 && (
        <div
          style={{
            position: "absolute",
            left: 92,
            top: isEn ? 1938 : 1946,
            width: isEn ? 423 : 424,
            height: 122,
            borderRadius: 999,
            border: `4px solid rgba(59, 130, 246, ${(0.25 + cardBreath * 0.55).toFixed(3)})`,
            boxShadow: `0 0 ${(16 + cardBreath * 22).toFixed(1)}px rgba(59, 130, 246, ${(0.18 + cardBreath * 0.30).toFixed(3)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {expS > 0.004 && (
        <VelocityBlur
          id="mb-tk-exp"
          vy={-expObj.vel * 120}
          shutter={0.18}
          style={{
            position: "absolute",
            inset: 0,
            clipPath: `inset(${clipTop.toFixed(2)}px ${clipRight.toFixed(2)}px ${clipBottom.toFixed(2)}px ${clipLeft.toFixed(2)}px round ${clipRad.toFixed(2)}px)`,
            opacity: clamp01(expS * 2.2),
            boxShadow:
              expS < 0.998
                ? `0 30px 90px rgba(0,0,0,${(clamp01((1 - expS) * 10) * 0.45).toFixed(4)})`
                : "none",
          }}
        >
          <FullScreenImg name="11_tk_fullscreen" />

          {focusT > 0.005 && handbackS < 0.995 && (
            <FullScreenImg name="11_tk_focused" opacity={focusT * (1 - handbackS)} />
          )}

          {!isEn && caretVis > 0 && handbackS < 0.1 && (
            <div
              style={{
                position: "absolute",
                left: 112,
                top: 1224,
                width: 4,
                height: 54,
                borderRadius: 2,
                backgroundColor: "#8AB4F8",
                opacity: caretVis,
              }}
            />
          )}

          {handbackS > 0.005 && <FullScreenImg name="11_tk_handback" opacity={handbackS} />}
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={148} x={303} y={isEn ? 1999 : 2007} />
      <TouchRipple frame={frame} at={234} x={390} y={isEn ? 1170 : 1255} dark={!isEn} />
      <TouchRipple frame={frame} at={322} x={isEn ? 794 : 852} y={isEn ? 204 : 214} dark={true} />
    </div>
  );
};

/** #6a Long-Press Bubble Elastic Reaction Bar & Micro-Haptic Bounce (Subpixel + Shutter Blur!) */
export const SilkyBubbleReactionScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const openObj = springWithVel(frame, 18, PROMOTION_POPOVER);
  const closeObj = springWithVel(frame, 76, PROMOTION_POPOVER);
  const menuAmt = clamp01(openObj.val - closeObj.val);
  const reactedT = easeInOutSine((frame - 78) / 10);
  const badgePop = appleSpring(frame, 80, { damping: 14, stiffness: 250, mass: 0.75 });

  const menuLeft = isEn ? 70 : 162;
  const menuTop = isEn ? 475 : 808;
  const menuH = isEn ? 436 : 442;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#FAFAFA" }}>
      <FullScreenImg name="12_bubble_base" />
      {reactedT > 0.005 && <FullScreenImg name="12_bubble_reacted" opacity={reactedT} />}

      {menuAmt > 0.004 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(15, 18, 28, ${(menuAmt * 0.07).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {menuAmt > 0.004 && (
        <VelocityBlur
          id="mb-bubble"
          vy={(openObj.vel - closeObj.vel) * 32}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 597,
            height: menuH,
            borderRadius: 48,
            overflow: "hidden",
            transformOrigin: "32% 0%",
            transform: `translate3d(${menuLeft}px, ${(menuTop + (1 - menuAmt) * -22).toFixed(3)}px, 0) scale(${lerp(0.68, 1.0, menuAmt).toFixed(4)})`,
            opacity: clamp01(menuAmt * 1.45),
            boxShadow: `0 ${(28 * menuAmt).toFixed(1)}px ${(72 * menuAmt).toFixed(1)}px rgba(15, 18, 28, ${(0.18 * menuAmt).toFixed(3)}), 0 0 0 1.5px rgba(0,0,0,0.05)`,
          }}
        >
          <Img src={uiAsset("12_bubble_menu", lang)} style={{ width: 597, height: menuH, display: "block" }} />
        </VelocityBlur>
      )}

      {frame >= 80 && frame < 112 && (
        <div
          style={{
            position: "absolute",
            left: isEn ? 146 : 966,
            top: isEn ? 386 : 562,
            width: 68,
            height: 68,
            borderRadius: 99,
            border: `4px solid rgba(250, 204, 21, ${((1 - clamp01((frame - 80) / 30)) * 0.85).toFixed(3)})`,
            transform: `scale(${lerp(0.65, 1.35, badgePop).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      <TouchRipple frame={frame} at={16} x={isEn ? 450 : 435} y={isEn ? 480 : 660} holdFrames={8} />
      <TouchRipple frame={frame} at={74} x={isEn ? 160 : 232} y={isEn ? 550 : 885} />
    </div>
  );
};

/** ★ #10b Avatar Poke Squash-Bounce + #19 Real GPU Frosted SOUL.md Reveal + Smooth 60fps Scroll! */
export const SilkyProfilePokeSoulScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const pokeRel = frame - 28;
  const pokeOsc =
    pokeRel >= 0 && pokeRel < 44 ? Math.exp(-pokeRel * 0.11) * Math.sin(pokeRel * 0.48) : 0;
  const pokeScaleX = 1 + pokeOsc * 0.16;
  const pokeScaleY = 1 - pokeOsc * 0.14;
  const pokeRot = pokeOsc * -10;

  const pokedT = easeInOutSine((frame - 32) / 10);
  const revealS = appleSpring(frame, 96, PROMOTION_SHEET);

  const scrollObj = springWithVel(frame, 152, PROMOTION_SLIDE);
  const scrollT = scrollObj.val;
  const scrollVy = -scrollObj.vel * 220;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9", fontFamily: FONT_SANS }}>
      <VelocityBlur
        id="mb-prof-top"
        vy={scrollVy}
        style={{
          position: "absolute",
          inset: 0,
          transform: `translate3d(0, ${lerp(0, -220, scrollT).toFixed(3)}px, 0)`,
          opacity: 1 - scrollT,
        }}
      >
        <FullScreenImg name="13_profile_frosted" />
        {pokedT > 0.005 && revealS < 0.995 && <FullScreenImg name="13_profile_poked" opacity={pokedT * (1 - revealS)} />}
        {revealS > 0.005 && <FullScreenImg name="13_profile_revealed" opacity={revealS} />}

        {pokeRel >= 0 && pokeRel < 48 && (
          <div
            style={{
              position: "absolute",
              left: 75,
              top: 340,
              width: 200,
              height: 200,
              borderRadius: 999,
              overflow: "hidden",
              transform: `scaleX(${pokeScaleX.toFixed(4)}) scaleY(${pokeScaleY.toFixed(4)}) rotate(${pokeRot.toFixed(2)}deg)`,
            }}
          >
            <Img src={uiAsset("13_avatar_crop", lang)} style={{ width: 200, height: 200, display: "block" }} />
          </div>
        )}

        {revealS > 0.01 && revealS < 0.98 && (
          <div
            style={{
              position: "absolute",
              left: 44,
              top: 840,
              width: 992,
              height: 270,
              borderRadius: 42,
              backgroundColor: `rgba(255, 255, 255, ${((1 - revealS) * 0.72).toFixed(3)})`,
              backdropFilter: `blur(${((1 - revealS) * 20).toFixed(1)}px)`,
              WebkitBackdropFilter: `blur(${((1 - revealS) * 20).toFixed(1)}px)`,
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              fontSize: 32,
              fontWeight: 500,
              color: `rgba(55, 55, 62, ${(1 - revealS).toFixed(3)})`,
              pointerEvents: "none",
            }}
          >
            {isEn ? "✦ Tap to reveal role" : "✦ 轻触显示职责内容"}
          </div>
        )}
      </VelocityBlur>

      {scrollT > 0.005 && (
        <VelocityBlur
          id="mb-prof-bot"
          vy={scrollVy}
          style={{
            position: "absolute",
            inset: 0,
            opacity: scrollT,
            transform: `translate3d(0, ${lerp(220, 0, scrollT).toFixed(3)}px, 0)`,
          }}
        >
          <FullScreenImg name="13_profile_scrolled" />
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={26} x={175} y={440} />
      <TouchRipple frame={frame} at={94} x={540} y={965} />
    </div>
  );
};
