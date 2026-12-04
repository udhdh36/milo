import React from "react";
import { AbsoluteFill, interpolate, useCurrentFrame } from "remotion";
import { clamp01, easeInOutCubic, uiSpring } from "../beat";
import { MiloIcon } from "../components/MiloIcon";
import { PhoneFrame } from "../components/PhoneFrame";
import { KineticHeadline, StudioBackdrop } from "../components/StudioBackdrop";
import { FONT_MONO, FONT_SANS, OBSIDIAN } from "../theme";

/** Act 3 (Frames 900..1350 | 0:15.00 - 0:22.50) — THE BREAKDOWN & SILENCE DROP!
 *  Bar 9-10 (f=0..225): Drums vanish -> Approval Card pops out in 2.5D spotlight
 *  Bar 11-12.75 (f=225..422): Touch ring glides to "允许执行" + accelerating charge ring
 *  Bar 12 Beat 4 (f=422..448 | 22.03s-22.47s): 0.45s DEAD SILENCE + micro-freeze -> PRESS SNAP -> MAIN DROP!
 */
export const Act3Approval: React.FC = () => {
  const f = useCurrentFrame(); // 0..450
  const globalFrame = 900 + f;
  const p = OBSIDIAN;

  const isSilence = f >= 422 && f < 448;
  const isPress = f >= 447;

  const cardSpring = uiSpring(f, 4, { damping: 16, stiffness: 200 });
  const textSpring = uiSpring(f, 8, { damping: 18, stiffness: 190 });

  // Slow cinematic push-in toward the approval card
  const zoom = interpolate(f, [0, 422], [0.97, 1.11], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });

  // Touch indicator glides from bottom-right onto "允许执行" button (f=225..365)
  const cursorT = easeInOutCubic((f - 210) / 140);
  const cursorOpacity = interpolate(f, [195, 225], [0, 1], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const cursorX = interpolate(cursorT, [0, 1], [150, 0]);
  const cursorY = interpolate(cursorT, [0, 1], [170, 0]);

  // Tension charge ring around Allow button (f=330..422)
  const charge = clamp01((f - 320) / 102);
  const pressScale = isPress ? 0.91 : isSilence ? 0.97 : 1;

  // Permission ladder highlight
  const levels = [
    { name: "只读 / 计划", desc: "仅分析与规划", active: false },
    { name: "需审批", desc: "写文件与终端均由手机确认", active: true },
    { name: "自动编辑", desc: "仅改代码 · 禁执行命令", active: false },
    { name: "完全访问", desc: "全自动无人值守", active: false },
  ];

  return (
    <AbsoluteFill>
      <StudioBackdrop
        globalFrame={globalFrame}
        isDark={true}
        accentGlow={
          isSilence
            ? "rgba(245, 158, 11, 0.06)"
            : "rgba(245, 158, 11, 0.20)"
        }
        glowX="64%"
        glowY="52%"
        hudTag={isSilence ? "AWAITING APPROVAL..." : "03 · APPROVAL GATE"}
        energy={isSilence ? 0.0 : 0.35 + charge * 0.55}
      />

      {/* Dramatic vignette during breakdown & silence */}
      <AbsoluteFill
        style={{
          background: isSilence
            ? "radial-gradient(circle 460px at 66% 56%, transparent 25%, rgba(0,0,0,0.82) 100%)"
            : "radial-gradient(circle 680px at 64% 52%, transparent 35%, rgba(0,0,0,0.52) 100%)",
          pointerEvents: "none",
          zIndex: 5,
        }}
      />

      <AbsoluteFill
        style={{
          display: "flex",
          flexDirection: "row",
          alignItems: "center",
          justifyContent: "space-between",
          padding: "0 110px 0 120px",
          zIndex: 10,
        }}
      >
        {/* Left Copy: Security Promise */}
        <div
          style={{
            width: 660,
            opacity: isSilence ? 0.32 : 1,
          }}
        >
          <KineticHeadline
            eyebrow="03 · TIERED PERMISSION CONTROL"
            lines={["越界操作", "由你一指把关"]}
            subtitle="AI 修改关键文件或运行终端命令前，手机端实时弹出审批卡片——地铁、咖啡馆，随时掌上拍板。"
            isDark={true}
            progress={textSpring}
            accentColor="#F59E0B"
            size={84}
          />

          {/* 4-Level Permission Matrix */}
          <div
            style={{
              marginTop: 34,
              display: "grid",
              gridTemplateColumns: "1fr 1fr",
              gap: 12,
            }}
          >
            {levels.map((lv, idx) => {
              const ls = uiSpring(f, 24 + idx * 8, { damping: 18, stiffness: 200 });
              return (
                <div
                  key={lv.name}
                  style={{
                    padding: "14px 16px",
                    borderRadius: 16,
                    backgroundColor: lv.active
                      ? "rgba(245, 158, 11, 0.14)"
                      : "rgba(255, 255, 255, 0.04)",
                    border: lv.active
                      ? "1.5px solid rgba(245, 158, 11, 0.65)"
                      : "1px solid rgba(255, 255, 255, 0.08)",
                    opacity: ls,
                    transform: `translateY(${(1 - ls) * 16}px)`,
                  }}
                >
                  <div
                    style={{
                      fontSize: 15,
                      fontWeight: 700,
                      color: lv.active ? "#FBBF24" : "#E4E7EF",
                      display: "flex",
                      alignItems: "center",
                      gap: 7,
                    }}
                  >
                    {lv.active && (
                      <span
                        style={{
                          width: 7,
                          height: 7,
                          borderRadius: 99,
                          backgroundColor: "#F59E0B",
                        }}
                      />
                    )}
                    {lv.name}
                  </div>
                  <div
                    style={{
                      fontSize: 12.5,
                      color: p.textSecondary,
                      marginTop: 4,
                    }}
                  >
                    {lv.desc}
                  </div>
                </div>
              );
            })}
          </div>
        </div>

        {/* Right Hero Phone + Pop-Out 2.5D Approval Card */}
        <div
          style={{
            position: "relative",
            marginRight: 24,
            transform: `scale(${zoom})`,
          }}
        >
          <PhoneFrame
            isDark={true}
            scale={0.94}
            rotateY={-6}
            rotateX={2}
            showDock={false}
          >
            {/* Dimmed Background Chat behind Modal Approval Sheet */}
            <div
              style={{
                position: "absolute",
                inset: 0,
                backgroundColor: p.bgChat,
                padding: "64px 20px",
                opacity: 0.28,
                filter: "blur(3px)",
              }}
            >
              <div
                style={{
                  height: 44,
                  borderRadius: 14,
                  backgroundColor: p.bgElevated,
                  marginBottom: 16,
                }}
              />
              <div
                style={{
                  height: 120,
                  borderRadius: 18,
                  backgroundColor: p.bgSurface,
                  marginBottom: 14,
                }}
              />
              <div
                style={{
                  height: 180,
                  borderRadius: 18,
                  backgroundColor: p.bgSurface,
                }}
              />
            </div>

            {/* Foreground Approval Sheet */}
            <div
              style={{
                position: "absolute",
                inset: 0,
                display: "flex",
                flexDirection: "column",
                justifyContent: "center",
                padding: "0 18px",
                zIndex: 20,
              }}
            >
              <div
                style={{
                  borderRadius: 28,
                  backgroundColor: "#171820",
                  border: isSilence
                    ? "1.5px solid rgba(251, 191, 36, 0.85)"
                    : "1.5px solid rgba(255, 255, 255, 0.16)",
                  boxShadow:
                    "0 36px 90px rgba(0,0,0,0.85), 0 0 40px rgba(245, 158, 11, 0.16)",
                  padding: "24px 20px",
                  transform: `translateY(${(1 - cardSpring) * 80}px) scale(${0.92 + 0.08 * cardSpring})`,
                  opacity: clamp01(cardSpring * 1.4),
                  fontFamily: FONT_SANS,
                }}
              >
                {/* Badge Header */}
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    marginBottom: 16,
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                    <div
                      style={{
                        width: 38,
                        height: 38,
                        borderRadius: 12,
                        backgroundColor: "rgba(245, 158, 11, 0.18)",
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "center",
                      }}
                    >
                      <MiloIcon name="LOCK" size={19} color="#FBBF24" strokeWidth={2.2} />
                    </div>
                    <div>
                      <div style={{ fontSize: 16.5, fontWeight: 750, color: "#F4F4F7" }}>
                        需审批 · 终端执行
                      </div>
                      <div style={{ fontSize: 11.5, color: "#9FA4B2", fontFamily: FONT_MONO }}>
                        MacBook Pro · Claude CLI
                      </div>
                    </div>
                  </div>
                  <span
                    style={{
                      padding: "4px 9px",
                      borderRadius: 99,
                      backgroundColor: "rgba(245,158,11,0.16)",
                      color: "#FBBF24",
                      fontSize: 11,
                      fontWeight: 700,
                      fontFamily: FONT_MONO,
                    }}
                  >
                    WAIT
                  </span>
                </div>

                {/* Command Preview Block */}
                <div
                  style={{
                    borderRadius: 16,
                    backgroundColor: "#0D0E13",
                    border: "1px solid rgba(255,255,255,0.09)",
                    padding: "14px 14px",
                    fontFamily: FONT_MONO,
                    fontSize: 12.2,
                    lineHeight: 1.6,
                    color: "#E4E7EF",
                    marginBottom: 14,
                  }}
                >
                  <span style={{ color: "#34D399" }}>$ </span>
                  git commit -m &quot;fix: replay window&quot;
                  <br />
                  <span style={{ color: "#34D399" }}>&amp;&amp; </span>
                  ./gradlew :app:testDebugUnitTest
                </div>

                {/* Diff Summary Row */}
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    padding: "10px 13px",
                    borderRadius: 13,
                    backgroundColor: "rgba(255,255,255,0.04)",
                    fontFamily: FONT_MONO,
                    fontSize: 12,
                    marginBottom: 22,
                  }}
                >
                  <span style={{ color: "#A2A7B5" }}>3 files changed</span>
                  <div style={{ display: "flex", gap: 10, fontWeight: 700 }}>
                    <span style={{ color: "#34D399" }}>+42</span>
                    <span style={{ color: "#FF453A" }}>-9</span>
                  </div>
                </div>

                {/* Action Buttons: Reject & ALLOW */}
                <div style={{ display: "flex", gap: 10, position: "relative" }}>
                  <div
                    style={{
                      flex: 1,
                      height: 50,
                      borderRadius: 16,
                      backgroundColor: "#252630",
                      color: "#A2A7B5",
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                      fontSize: 15,
                      fontWeight: 650,
                    }}
                  >
                    拒绝
                  </div>
                  <div
                    style={{
                      flex: 1.45,
                      height: 50,
                      borderRadius: 16,
                      backgroundColor: isPress ? "#34D399" : "#F4F4F7",
                      color: "#0B0B0E",
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                      gap: 7,
                      fontSize: 15.5,
                      fontWeight: 800,
                      position: "relative",
                      transform: `scale(${pressScale})`,
                      boxShadow:
                        charge > 0.05
                          ? `0 0 ${24 + charge * 26}px rgba(244, 244, 247, ${0.28 + charge * 0.45})`
                          : "0 8px 20px rgba(0,0,0,0.3)",
                    }}
                  >
                    <MiloIcon name="CHECK" size={17} color="#0B0B0E" strokeWidth={2.6} />
                    <span>允许执行</span>

                    {/* Animated Touch Target Ring Gliding onto Button */}
                    <div
                      style={{
                        position: "absolute",
                        left: "50%",
                        top: "50%",
                        width: 48,
                        height: 48,
                        marginLeft: -24,
                        marginTop: -24,
                        borderRadius: 99,
                        border: `2.5px solid ${isPress ? "#FFFFFF" : "#FBBF24"}`,
                        backgroundColor: isPress
                          ? "rgba(255,255,255,0.45)"
                          : "rgba(251, 191, 36, 0.22)",
                        transform: `translate(${cursorX}px, ${cursorY}px) scale(${
                          isPress ? 1.65 : 1 + (1 - charge) * 0.15
                        })`,
                        opacity: cursorOpacity,
                        boxShadow: "0 0 20px rgba(251,191,36,0.5)",
                      }}
                    />
                  </div>
                </div>
              </div>
            </div>
          </PhoneFrame>
        </div>
      </AbsoluteFill>
    </AbsoluteFill>
  );
};
