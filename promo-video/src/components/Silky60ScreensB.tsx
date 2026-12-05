import React from "react";
import { Img } from "remotion";
import { appleSpring, beatGlow, clamp01, easeInOutCubic, lerp } from "../appleBeat";
import { FONT_SANS } from "../theme";
import {
  FullScreenImg,
  PROMOTION_PARALLAX,
  PROMOTION_POPOVER,
  PROMOTION_PULLDOWN,
  PROMOTION_SHEET,
  PROMOTION_SLIDE,
  ParallaxPushView,
  TouchRipple,
  VelocityBlur,
  springWithVel,
  uiAsset,
  usePromoLang,
} from "./Silky60PhoneStage";

const easeInOutSine = (t: number): number => 0.5 - 0.5 * Math.cos(Math.PI * clamp01(t));

/** ★ #4a Bot Pull-Down Dark Mini-Programs Shelf + Prompt Studio (ProMotion 2-Layer Parallax + 180° Vertical Shutter Blur!) */
export const SilkyPullDownMiniProgramsScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const shelfH = isEn ? 758 : 767;
  const pullObj = springWithVel(frame, 10, PROMOTION_PULLDOWN);
  const pullS = pullObj.val;
  const pullVy = pullObj.vel * shelfH;

  const sheetObj = springWithVel(frame, 90, PROMOTION_SHEET);
  const sheetS = sheetObj.val;
  const sheetVy = -sheetObj.vel * 1900;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#141416" }}>
      <div
        style={{
          position: "absolute",
          left: 0,
          top: 0,
          width: 1080,
          height: shelfH,
          transformOrigin: "50% 42%",
          transform: `scale(${lerp(0.88, 1.0, pullS).toFixed(4)}) translate3d(0, ${lerp(-36, 0, pullS).toFixed(3)}px, 0)`,
          opacity: clamp01(pullS * 1.45),
        }}
      >
        <Img src={uiAsset("14_mini_shelf", lang)} style={{ width: 1080, height: shelfH, display: "block" }} />
      </div>

      <VelocityBlur
        id="mb-pulldown-mini"
        vy={pullVy}
        shutter={0.24}
        style={{
          position: "absolute",
          left: 0,
          top: 0,
          width: 1080,
          height: Math.ceil(2400 - lerp(0, shelfH, pullS) + 20),
          borderRadius: pullS > 0.02 ? "48px 48px 0 0" : "0px",
          overflow: "hidden",
          backgroundColor: "#FAFAFA",
          transform: `translate3d(0, ${lerp(0, shelfH, pullS).toFixed(3)}px, 0)`,
          boxShadow: pullS > 0.02 ? `0 -16px 48px rgba(0,0,0,${(clamp01(pullS * 2) * 0.32).toFixed(4)})` : "none",
        }}
      >
        <FullScreenImg name="14_mini_bots_base" style={{ top: -lerp(0, 108, pullS) }} />
        {pullS > 0.05 && (
          <div
            style={{
              position: "absolute",
              top: 20,
              left: 540 - 48,
              width: 96,
              height: 10,
              borderRadius: 99,
              backgroundColor: "rgba(120,120,130,0.34)",
              opacity: pullS,
            }}
          />
        )}
      </VelocityBlur>

      {sheetS > 0.005 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(8, 10, 14, ${(sheetS * 0.42).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {sheetS > 0.005 && (
        <VelocityBlur
          id="mb-prompt-sheet"
          vy={sheetVy}
          shutter={0.22}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 1080,
            height: 1887,
            borderRadius: "64px 64px 0 0",
            overflow: "hidden",
            transform: `translate3d(0, ${(513 + (1 - sheetS) * 1920).toFixed(3)}px, 0)`,
            boxShadow: "0 -24px 68px rgba(0,0,0,0.28)",
          }}
        >
          <Img src={uiAsset("14_prompt_sheet", lang)} style={{ width: 1080, height: 1887, display: "block" }} />
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={88} x={156} y={355} dark={true} />
    </div>
  );
};

/** ★ #4b Panel Pull-Down Dark Plugin Vault + Live 60fps Switches + 180° Vertical Shutter Blur! */
export const SilkyPullDownPluginsScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const shelfH = isEn ? 1511 : 1513;
  const sw3Top = isEn ? 606 : 625;
  const sw5Top = isEn ? 912 : 945;
  const pullObj = springWithVel(frame, 8, PROMOTION_PULLDOWN);
  const pullS = pullObj.val;
  const pullVy = pullObj.vel * shelfH;

  const notionOn = appleSpring(frame, 76, { damping: 20, stiffness: 260 });
  const webBounce = appleSpring(frame, 108, { damping: 18, stiffness: 250 });
  const webGlow = frame >= 108 && frame < 138 ? Math.exp(-(frame - 108) * 0.14) : 0;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#141416" }}>
      <div
        style={{
          position: "absolute",
          left: 0,
          top: 0,
          width: 1080,
          height: shelfH,
          transformOrigin: "50% 45%",
          transform: `scale(${lerp(0.90, 1.0, pullS).toFixed(4)}) translate3d(0, ${lerp(-40, 0, pullS).toFixed(3)}px, 0)`,
          opacity: clamp01(pullS * 1.45),
        }}
      >
        <Img src={uiAsset("15_plugins_shelf", lang)} style={{ width: 1080, height: shelfH, display: "block" }} />

        <div
          style={{
            position: "absolute",
            left: 882,
            top: sw3Top,
            width: 120,
            height: 64,
            borderRadius: 999,
            backgroundColor: `rgb(${Math.round(lerp(82, 52, notionOn))}, ${Math.round(lerp(84, 199, notionOn))}, ${Math.round(lerp(90, 134, notionOn))})`,
            padding: 7,
            boxShadow: notionOn > 0.2 ? `0 0 ${(24 * notionOn).toFixed(1)}px rgba(52, 199, 134, ${(0.42 * notionOn).toFixed(3)})` : "none",
          }}
        >
          <div
            style={{
              width: 50,
              height: 50,
              borderRadius: 999,
              backgroundColor: "#FFFFFF",
              transform: `translate3d(${lerp(0, 56, notionOn).toFixed(3)}px, 0, 0)`,
              boxShadow: "0 4px 10px rgba(0,0,0,0.35)",
            }}
          />
        </div>

        {webGlow > 0.02 && (
          <div
            style={{
              position: "absolute",
              left: 882,
              top: sw5Top,
              width: 120,
              height: 64,
              borderRadius: 999,
              backgroundColor: "rgb(52, 199, 134)",
              padding: 7,
              boxShadow: `0 0 ${(28 * webGlow).toFixed(1)}px rgba(52, 199, 134, ${(0.55 * webGlow).toFixed(3)})`,
            }}
          >
            <div
              style={{
                width: 50,
                height: 50,
                borderRadius: 999,
                backgroundColor: "#FFFFFF",
                transform: `translate3d(${lerp(42, 56, webBounce).toFixed(3)}px, 0, 0)`,
              }}
            />
          </div>
        )}
      </div>

      <VelocityBlur
        id="mb-pulldown-pl"
        vy={pullVy}
        shutter={0.22}
        style={{
          position: "absolute",
          left: 0,
          top: 0,
          width: 1080,
          height: Math.ceil(2400 - lerp(0, shelfH, pullS) + 20),
          borderRadius: pullS > 0.02 ? "48px 48px 0 0" : "0px",
          overflow: "hidden",
          backgroundColor: "#FAFAFA",
          transform: `translate3d(0, ${lerp(0, shelfH, pullS).toFixed(3)}px, 0)`,
          boxShadow: pullS > 0.02 ? `0 -18px 52px rgba(0,0,0,${(clamp01(pullS * 2) * 0.38).toFixed(4)})` : "none",
        }}
      >
        <FullScreenImg name="15_plugins_panel_base" style={{ top: -lerp(0, 108, pullS) }} />
        {pullS > 0.05 && (
          <div
            style={{
              position: "absolute",
              top: 22,
              left: 540 - 48,
              width: 96,
              height: 10,
              borderRadius: 99,
              backgroundColor: "rgba(120,120,130,0.34)",
              opacity: pullS,
            }}
          />
        )}
      </VelocityBlur>

      <TouchRipple frame={frame} at={74} x={944} y={sw3Top + 32} dark={true} />
      <TouchRipple frame={frame} at={106} x={944} y={sw5Top + 32} dark={true} />
    </div>
  );
};

/** ★ #5 Tibo Curved Bezier Magnetic Drag of '幕僚长' / 'Chief of Staff' -> Dock Slot 4! */
export const SilkyTiboChiefDockScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const toastLeft = isEn ? 212 : 229;
  const toastW = isEn ? 656 : 632;
  const toastH = isEn ? 100 : 104;
  const liftS = appleSpring(frame, 26, PROMOTION_POPOVER);
  const landed = frame >= 100;
  const snapS = appleSpring(frame, 100, { damping: 18, stiffness: 230 });
  const toastObj = springWithVel(frame, 104, PROMOTION_POPOVER);
  const toastS = toastObj.val;
  const openChiefObj = springWithVel(frame, 172, PROMOTION_PARALLAX);

  const calcPos = (fr: number) => {
    const t = easeInOutSine((fr - 40) / 60);
    const p0x = 554, p0y = 623;
    const p1x = 340, p1y = 1160;
    const p2x = 520, p2y = 1860;
    const p3x = 885 - 241, p3y = 2265 - 148;
    const u = 1 - t;
    const x = u * u * u * p0x + 3 * u * u * t * p1x + 3 * u * t * t * p2x + t * t * t * p3x;
    const y = u * u * u * p0y + 3 * u * u * t * p1y + 3 * u * t * t * p2y + t * t * t * p3y;
    return { x, y, t };
  };
  const cur = calcPos(frame);
  const prev = calcPos(Math.max(0, frame - 1));
  const cardVx = cur.x - prev.x;
  const cardVy = cur.y - prev.y;

  const cardScale = lerp(1.0, 1.09, liftS) * lerp(1.0, 0.36, easeInOutSine((cur.t - 0.55) / 0.45));
  const cardRot = Math.sin(cur.t * Math.PI) * -5.5;
  const cardOp = landed ? clamp01(1 - (frame - 100) / 8) : 1;
  const snapRing = frame >= 100 && frame < 136 ? Math.exp(-(frame - 100) * 0.13) : 0;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <ParallaxPushView
        id="mb-tibo-open"
        progress={openChiefObj.val}
        velocity={openChiefObj.vel}
        base={
          <div style={{ position: "absolute", inset: 0 }}>
            <FullScreenImg name="16_tibo_base" />

            {frame >= 26 && !landed && (
              <div
                style={{
                  position: "absolute",
                  left: 554,
                  top: 623,
                  width: 483,
                  height: 297,
                  borderRadius: 44,
                  backgroundColor: "rgba(244, 244, 246, 0.92)",
                  border: "3px dashed rgba(15, 18, 28, 0.16)",
                }}
              />
            )}

            {cur.t > 0.25 && !landed && (
              <div
                style={{
                  position: "absolute",
                  left: 885 - 76,
                  top: 2265 - 52,
                  width: 152,
                  height: 104,
                  borderRadius: 999,
                  backgroundColor: `rgba(15, 18, 28, ${(0.06 + cur.t * 0.08).toFixed(3)})`,
                  border: `3px dashed rgba(15, 18, 28, ${(0.25 + cur.t * 0.45).toFixed(3)})`,
                }}
              />
            )}

            {landed && (
              <>
                <FullScreenImg name="16_tibo_pinned" opacity={clamp01(snapS * 1.4)} />
                <div style={{ position: "absolute", left: 200, top: 145, width: 690, height: 132, backgroundColor: "#FAFAFA" }} />
                <VelocityBlur
                  id="mb-toast"
                  vy={toastObj.vel * 130}
                  style={{
                    position: "absolute",
                    left: 0,
                    top: 0,
                    width: toastW,
                    height: toastH,
                    borderRadius: 52,
                    overflow: "hidden",
                    transform: `translate3d(${toastLeft}px, ${(159 + (1 - toastS) * -130).toFixed(3)}px, 0) scale(${lerp(0.88, 1.0, toastS).toFixed(4)})`,
                    opacity: clamp01(toastS * 1.5),
                    boxShadow: "0 16px 40px rgba(0,0,0,0.22)",
                  }}
                >
                  <Img src={uiAsset("16_chief_toast", lang)} style={{ width: toastW, height: toastH, display: "block" }} />
                </VelocityBlur>
              </>
            )}

            {snapRing > 0.02 && (
              <div
                style={{
                  position: "absolute",
                  left: 885 - 88,
                  top: 2265 - 88,
                  width: 176,
                  height: 176,
                  borderRadius: 999,
                  border: `5px solid rgba(15, 18, 28, ${(snapRing * 0.72).toFixed(3)})`,
                  transform: `scale(${lerp(0.65, 1.45, 1 - snapRing).toFixed(4)})`,
                  pointerEvents: "none",
                }}
              />
            )}

            {/* Airborne '幕僚长' Card — 100% GPU translate3d + 2D directional velocity blur! */}
            {frame >= 24 && cardOp > 0.01 && (
              <VelocityBlur
                id="mb-tibo-fly"
                vx={cardVx}
                vy={cardVy}
                shutter={0.26}
                style={{
                  position: "absolute",
                  left: 0,
                  top: 0,
                  width: 483,
                  height: 297,
                  borderRadius: 44,
                  overflow: "hidden",
                  transform: `translate3d(${cur.x.toFixed(3)}px, ${cur.y.toFixed(3)}px, 0) scale(${cardScale.toFixed(4)}) rotate(${cardRot.toFixed(3)}deg)`,
                  opacity: cardOp,
                  boxShadow: `0 ${(36 * liftS).toFixed(1)}px ${(86 * liftS).toFixed(1)}px rgba(15,18,28,${(0.28 * liftS).toFixed(3)}), 0 0 0 2px rgba(15,18,28,0.08)`,
                  zIndex: 35,
                }}
              >
                <Img src={uiAsset("16_chief_card", lang)} style={{ width: 483, height: 297, display: "block" }} />
              </VelocityBlur>
            )}
          </div>
        }
        pushed={<FullScreenImg name="16_tibo_chief_chat" />}
      />

      <TouchRipple frame={frame} at={24} x={cur.x + 320} y={cur.y + 210} holdFrames={24} />
      <TouchRipple frame={frame} at={170} x={885} y={2265} />
    </div>
  );
};

/** ★ #21 9-Category Unified Global Search (Subpixel translate3d + Smooth Category Sweep!) */
export const SilkyGlobalSearchScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const resObj = springWithVel(frame, 16, PROMOTION_SHEET);
  const resS = resObj.val;
  const sweepT = easeInOutSine((frame - 44) / 62);
  const sweepPrev = easeInOutSine((frame - 45) / 62);
  const sweepX = lerp(120, 920, sweepT);
  const sweepVx = (sweepT - sweepPrev) * 800;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name="17_search_empty" />

      {resS > 0.005 && (
        <VelocityBlur
          id="mb-search"
          vy={-resObj.vel * 36}
          style={{
            position: "absolute",
            inset: 0,
            opacity: resS,
            transform: `translate3d(0, ${((1 - resS) * 36).toFixed(3)}px, 0)`,
          }}
        >
          <FullScreenImg name="17_search_results" />
        </VelocityBlur>
      )}

      {sweepT > 0 && sweepT < 1 && (
        <VelocityBlur
          id="mb-search-pill"
          vx={sweepVx}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 150,
            height: 76,
            borderRadius: 999,
            backgroundColor: "rgba(15, 18, 28, 0.08)",
            border: "2px solid rgba(15, 18, 28, 0.14)",
            transform: `translate3d(${sweepX.toFixed(3)}px, 158px, 0)`,
            pointerEvents: "none",
          }}
        >
          <div />
        </VelocityBlur>
      )}
    </div>
  );
};

/** ★ #22 Multi-Host Direct Connect + Top Floating Sync Progress Bar (TRUE 60FPS Subpixel Sweep!) */
export const SilkyMultiHostSyncScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const popOpen = springWithVel(frame, 8, PROMOTION_POPOVER);
  const popClose = springWithVel(frame, 52, PROMOTION_POPOVER);
  const popAmt = clamp01(popOpen.val - popClose.val);

  const syncObj = springWithVel(frame, 58, PROMOTION_POPOVER);
  const syncS = syncObj.val;
  const progT = easeInOutSine((frame - 62) / 52);
  const pct = lerp(18, 100, progT);
  const pctText = Math.round(pct);
  const hostsTop = isEn ? 1505 : 1489;
  const hostsH = isEn ? 655 : 671;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9", fontFamily: FONT_SANS }}>
      <FullScreenImg name="18_hosts_base" />

      {popAmt > 0.005 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(15, 18, 28, ${(popAmt * 0.07).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {popAmt > 0.005 && (
        <VelocityBlur
          id="mb-hosts"
          vy={-(popOpen.vel - popClose.vel) * 56}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 733,
            height: hostsH,
            borderRadius: 52,
            overflow: "hidden",
            transformOrigin: "55% 100%",
            transform: `translate3d(314px, ${(hostsTop + (1 - popAmt) * 56).toFixed(3)}px, 0) scale(${lerp(0.80, 1.0, popAmt).toFixed(4)})`,
            opacity: clamp01(popAmt * 1.45),
            boxShadow: `0 ${(28 * popAmt).toFixed(1)}px ${(76 * popAmt).toFixed(1)}px rgba(15,18,28,${(0.20 * popAmt).toFixed(3)}), 0 0 0 1.5px rgba(0,0,0,0.05)`,
          }}
        >
          <Img src={uiAsset("18_hosts_card", lang)} style={{ width: 733, height: hostsH, display: "block" }} />
        </VelocityBlur>
      )}

      {syncS > 0.005 && (
        <VelocityBlur
          id="mb-sync-pill"
          vy={syncObj.vel * 170}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: 820,
            height: 122,
            borderRadius: 42,
            backgroundColor: "rgba(255, 255, 255, 0.96)",
            border: "2px solid rgba(15, 18, 28, 0.07)",
            boxShadow: "0 20px 56px rgba(15, 18, 28, 0.14)",
            padding: "22px 36px 20px 36px",
            display: "flex",
            flexDirection: "column",
            justifyContent: "space-between",
            transform: `translate3d(130px, ${(158 + (1 - syncS) * -170).toFixed(3)}px, 0) scale(${lerp(0.90, 1.0, syncS).toFixed(4)})`,
            opacity: clamp01(syncS * 1.5),
          }}
        >
          <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between" }}>
            <div style={{ display: "flex", alignItems: "center", gap: 16 }}>
              <div style={{ width: 20, height: 20, borderRadius: 99, backgroundColor: pctText >= 99 ? "#16A34A" : "#111114" }} />
              <span style={{ fontSize: 31, fontWeight: 600, color: "#141416" }}>
                {isEn
                  ? pctText >= 99
                    ? "Synced MacBook-Pro workspace"
                    : "Syncing MacBook-Pro workspace…"
                  : pctText >= 99
                  ? "已同步 MacBook-Pro 工作区"
                  : "正在同步 MacBook-Pro 工作区…"}
              </span>
            </div>
            <span style={{ fontSize: 28, fontWeight: 600, color: pctText >= 99 ? "#16A34A" : "#71717A" }}>{pctText}%</span>
          </div>
          <div style={{ width: "100%", height: 10, borderRadius: 99, backgroundColor: "#EAEAEF", overflow: "hidden" }}>
            <div
              style={{
                width: "100%",
                height: "100%",
                borderRadius: 99,
                backgroundColor: pctText >= 99 ? "#16A34A" : "#141416",
                transformOrigin: "left center",
                transform: `scaleX(${(pct / 100).toFixed(4)})`,
              }}
            />
          </div>
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={48} x={620} y={1735} />
    </div>
  );
};

/** #23 Projects Hub + Project Detail + Scheduled Tasks + #6b SHOWSTOPPER ProMotion C++20 120Hz PARALLAX + 180° BLUR! */
export const SilkyProjectsTasksParallaxScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const pushDetObj = springWithVel(frame, 30, PROMOTION_PARALLAX);
  const popDetObj = springWithVel(frame, 102, PROMOTION_PARALLAX);
  const detailP = clamp01(pushDetObj.val - popDetObj.val);
  const detailV = pushDetObj.vel - popDetObj.vel;

  const pushTasksObj = springWithVel(frame, 156, PROMOTION_PARALLAX);
  const filterT = easeInOutSine((frame - 216) / 14);

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <ParallaxPushView
        id="mb-proj-tasks"
        progress={pushTasksObj.val}
        velocity={pushTasksObj.vel}
        base={
          <ParallaxPushView
            id="mb-proj-det"
            progress={detailP}
            velocity={detailV}
            base={<FullScreenImg name="19_proj_hub" />}
            pushed={<FullScreenImg name="19_proj_detail" />}
          />
        }
        pushed={
          <div style={{ position: "absolute", inset: 0 }}>
            <FullScreenImg name="19_tasks_all" />
            {filterT > 0.005 && <FullScreenImg name="19_tasks_enabled" opacity={filterT} />}
          </div>
        }
      />

      <TouchRipple frame={frame} at={28} x={480} y={445} />
      <TouchRipple frame={frame} at={100} x={112} y={206} />
      <TouchRipple frame={frame} at={214} x={385} y={325} />
    </div>
  );
};

/** #16 Rich Media Shared-Element Native Image Viewer + Realtime Duplex Voice Studio w/ LIVE 60fps Beat Waveform! */
export const SilkyVoiceMediaPreviewScreen: React.FC<{ frame: number; globalFrame: number }> = ({
  frame,
  globalFrame,
}) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const zoomObj = springWithVel(frame, 42, PROMOTION_SHEET);
  const zoomS = zoomObj.val;
  const breathe = zoomS > 0.8 ? 1 + easeInOutSine((frame - 70) / 100) * 0.032 : 1;

  const voiceObj = springWithVel(frame, 174, PROMOTION_PARALLAX);
  const beat = beatGlow(globalFrame, 4.0);

  // Floating-point subpixel clipPath zoom (ZERO Math.round!)
  const cTop = lerp(325, 0, zoomS);
  const cLeft = lerp(isEn ? 360 : 400, 0, zoomS);
  const cRight = lerp(isEn ? 1080 - (360 + 673) : 1080 - (400 + 634), 0, zoomS);
  const cBot = lerp(isEn ? 2400 - (325 + 435) : 2400 - (325 + 395), 0, zoomS);
  const cRad = lerp(36, 0, zoomS);

  const bars = 21;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#FAFAFA" }}>
      <ParallaxPushView
        id="mb-voice-push"
        progress={voiceObj.val}
        velocity={voiceObj.vel}
        base={
          <div style={{ position: "absolute", inset: 0 }}>
            <FullScreenImg name="20_media_chat" />
            {zoomS > 0.004 && (
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  clipPath: `inset(${cTop.toFixed(2)}px ${cRight.toFixed(2)}px ${cBot.toFixed(2)}px ${cLeft.toFixed(2)}px round ${cRad.toFixed(2)}px)`,
                  opacity: clamp01(zoomS * 2.2),
                }}
              >
                <FullScreenImg
                  name="20_media_viewer"
                  style={{ transform: `scale(${breathe.toFixed(4)})`, transformOrigin: "50% 48%" }}
                />
              </div>
            )}
          </div>
        }
        pushed={
          <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
            <FullScreenImg name="20_voice_studio" />

            <div
              style={{
                position: "absolute",
                left: 90,
                right: 90,
                top: 1220,
                height: 360,
                display: "flex",
                flexDirection: "column",
                alignItems: "center",
                justifyContent: "center",
                gap: 44,
              }}
            >
              <div style={{ display: "flex", alignItems: "center", justifyContent: "center", gap: 18, height: 220 }}>
                {Array.from({ length: bars }).map((_, idx) => {
                  const centerDist = Math.abs(idx - (bars - 1) / 2) / ((bars - 1) / 2);
                  const env = Math.cos(centerDist * Math.PI * 0.46);
                  const wave =
                    0.35 +
                    0.42 * Math.abs(Math.sin(frame * 0.14 + idx * 0.55)) +
                    0.23 * Math.abs(Math.cos(frame * 0.09 - idx * 0.35)) +
                    beat * 0.32;
                  const scaleY = Math.max(0.14, env * wave);
                  return (
                    <div
                      key={idx}
                      style={{
                        width: 14,
                        height: 205,
                        borderRadius: 99,
                        backgroundColor: idx % 2 === 0 ? "#141416" : "#3F3F46",
                        opacity: 0.72 + env * 0.28,
                        transform: `scaleY(${scaleY.toFixed(4)})`,
                      }}
                    />
                  );
                })}
              </div>
            </div>
          </div>
        }
      />

      <TouchRipple frame={frame} at={40} x={715} y={520} />
    </div>
  );
};

/** ★ #8 7 Theme Accent Colors + Custom Picker Beat-Synced 60fps Cross-Morphs! */
export const SilkyTheme7ColorsScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const layers = [
    { name: "21_color_0_obsidian", tapX: 158, tapY: 1388 },
    { name: "21_color_1_blue", tapX: 396, tapY: 1388 },
    { name: "21_color_2_emerald", tapX: 636, tapY: 1388 },
    { name: "21_color_3_purple", tapX: 874, tapY: 1388 },
    { name: "21_color_4_amber", tapX: 158, tapY: 1572 },
    { name: "21_color_5_rose", tapX: 396, tapY: 1572 },
  ];
  const step = 24;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F9F9F9" }}>
      <FullScreenImg name={layers[0].name} />
      {layers.slice(1).map((item, i) => {
        const startF = 18 + i * step;
        const op = easeInOutSine((frame - startF) / 10);
        if (op <= 0.004) return null;
        return <FullScreenImg key={item.name} name={item.name} opacity={op} />;
      })}
      {layers.slice(1).map((item, i) => (
        <TouchRipple key={`tr-${item.name}`} frame={frame} at={16 + i * step} x={item.tapX} y={item.tapY} />
      ))}
    </div>
  );
};

/** ★ #10a 50-Grokbot Avatar Zoo Rapid Beat-Synced Morphs & Smooth 60fps Vertical Scroll! */
export const SilkyGrokbotZooScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const sheetObj = springWithVel(frame, 0, PROMOTION_SHEET);
  const t1 = easeInOutSine((frame - 28) / 8);
  const t2 = easeInOutSine((frame - 54) / 8);
  const t3 = easeInOutSine((frame - 80) / 8);
  const t4 = easeInOutSine((frame - 100) / 8);
  const t5Obj = springWithVel(frame, 114, PROMOTION_SLIDE);
  const t5 = t5Obj.val;

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#F2F2F5" }}>
      <VelocityBlur
        id="mb-zoo"
        vy={-sheetObj.vel * 180}
        style={{
          position: "absolute",
          inset: 0,
          transform: `translate3d(0, ${((1 - sheetObj.val) * 180).toFixed(3)}px, 0)`,
        }}
      >
        <FullScreenImg name="22_zoo_0" />
        {t1 > 0.005 && <FullScreenImg name="22_zoo_1" opacity={t1 * (1 - t2)} />}
        {t2 > 0.005 && <FullScreenImg name="22_zoo_2" opacity={t2 * (1 - t3)} />}
        {t3 > 0.005 && <FullScreenImg name="22_zoo_3" opacity={t3 * (1 - t4)} />}
        {t4 > 0.005 && <FullScreenImg name="22_zoo_4" opacity={t4 * (1 - t5)} />}
        {t5 > 0.005 && (
          <VelocityBlur
            id="mb-zoo-scroll"
            vy={-t5Obj.vel * 140}
            style={{
              position: "absolute",
              inset: 0,
              opacity: t5,
              transform: `translate3d(0, ${((1 - t5) * 140).toFixed(3)}px, 0)`,
            }}
          >
            <FullScreenImg name="22_zoo_5" />
          </VelocityBlur>
        )}
      </VelocityBlur>

      <TouchRipple frame={frame} at={26} x={290} y={1200} />
      <TouchRipple frame={frame} at={52} x={170} y={1750} />
      <TouchRipple frame={frame} at={78} x={720} y={1750} />
      <TouchRipple frame={frame} at={98} x={560} y={910} />
    </div>
  );
};

/** ★ #7a Porcelain->Obsidian Subpixel Circular Flip (local=60) + #2b ProMotion Dark Drawer + ★ NEW Dark Usage! */
export const SilkyThemeFlipDarkUsageScreen: React.FC<{ frame: number }> = ({ frame }) => {
  const lang = usePromoLang();
  const isEn = lang === "en";
  const usageTop = isEn ? 968 : 964;
  const usageH = isEn ? 1192 : 1196;
  const flipS = appleSpring(frame, 60, PROMOTION_SHEET);
  const circleR = lerp(0, 2750, flipS);

  const drawerObj = springWithVel(frame, 142, PROMOTION_SLIDE);
  const drawerS = drawerObj.val;
  const drawerVx = drawerObj.vel * 1080;

  const usageObj = springWithVel(frame, 216, PROMOTION_POPOVER);
  const usageS = usageObj.val;
  const sheenT = clamp01((frame - 238) / 38);

  return (
    <div style={{ position: "absolute", inset: 0, backgroundColor: "#141416" }}>
      <div
        style={{
          position: "absolute",
          inset: 0,
          transform: `translate3d(${(drawerS * 92).toFixed(3)}px, 0, 0) scale(${lerp(1.0, 0.965, drawerS).toFixed(4)})`,
          filter: drawerS > 0.02 ? `blur(${(drawerS * 14).toFixed(1)}px)` : "none",
        }}
      >
        <FullScreenImg name="23_panel_light" />
        {flipS > 0.004 && (
          <div
            style={{
              position: "absolute",
              inset: 0,
              clipPath: `circle(${circleR.toFixed(2)}px at 972px 204px)`,
            }}
          >
            <FullScreenImg name="23_panel_dark" />
          </div>
        )}
      </div>

      {drawerS > 0.003 && (
        <VelocityBlur
          id="mb-drawer-d"
          vx={drawerVx}
          shutter={0.24}
          style={{
            position: "absolute",
            inset: 0,
            transform: `translate3d(${lerp(-1080, 0, drawerS).toFixed(3)}px, 0, 0)`,
            boxShadow:
              drawerS < 0.998
                ? `28px 0 72px rgba(0,0,0,${(clamp01((1 - drawerS) * 10) * 0.68).toFixed(4)})`
                : "none",
          }}
        >
          <FullScreenImg name="23_drawer_dark" />
        </VelocityBlur>
      )}

      {usageS > 0.004 && (
        <div
          style={{
            position: "absolute",
            inset: 0,
            backgroundColor: `rgba(0, 0, 0, ${(usageS * 0.28).toFixed(4)})`,
            pointerEvents: "none",
          }}
        />
      )}

      {usageS > 0.004 && (
        <VelocityBlur
          id="mb-usage-d"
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
            boxShadow: `0 ${(36 * usageS).toFixed(1)}px ${(96 * usageS).toFixed(1)}px rgba(0, 0, 0, ${(0.72 * usageS).toFixed(3)}), 0 0 0 2px rgba(255,255,255,0.10)`,
          }}
        >
          <Img src={uiAsset("23_usage_dark_card", lang)} style={{ width: 796, height: usageH, display: "block" }} />
          {sheenT > 0 && sheenT < 1 && (
            <div
              style={{
                position: "absolute",
                inset: 0,
                background: `linear-gradient(108deg, transparent ${(lerp(-25, 115, sheenT) - 18).toFixed(1)}%, rgba(255,255,255,0.16) ${lerp(-25, 115, sheenT).toFixed(1)}%, transparent ${(lerp(-25, 115, sheenT) + 18).toFixed(1)}%)`,
                pointerEvents: "none",
              }}
            />
          )}
        </VelocityBlur>
      )}

      <TouchRipple frame={frame} at={58} x={972} y={204} />
      <TouchRipple frame={frame} at={140} x={115} y={204} dark={true} />
      <TouchRipple frame={frame} at={214} x={885} y={2248} dark={true} />
    </div>
  );
};
