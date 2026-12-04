import React from "react";
import { AbsoluteFill, interpolate, useCurrentFrame } from "remotion";
import { beatPulse, clamp01, uiSpring } from "../beat";
import { BrandLogo, MiloIcon } from "../components/MiloIcon";
import { PhoneFrame } from "../components/PhoneFrame";
import { KineticHeadline, StudioBackdrop } from "../components/StudioBackdrop";
import { FONT_MONO, FONT_SANS, PORCELAIN } from "../theme";

const ENGINES = [
  {
    id: "claude",
    name: "Claude Opus 4.6",
    badge: "思考 · 高",
    desc: "深度架构重构 · 本机 CLI",
    color: "#D97757",
    brand: "claude" as const,
  },
  {
    id: "codex",
    name: "Codex GPT-5.4",
    badge: "思考 · 高",
    desc: "极速代码生成 · 并发修复",
    color: "#10A37F",
    brand: "codex" as const,
  },
  {
    id: "gemini",
    name: "Gemini 2.5 Pro",
    badge: "超长上下文",
    desc: "全仓库检索 · 多模态理解",
    color: "#3B82F6",
    brand: "gemini" as const,
  },
  {
    id: "ollama",
    name: "Ollama · Qwen3",
    badge: "纯本机离线",
    desc: "零云端外发 · 隐私算力",
    color: "#181920",
    brand: "ollama" as const,
  },
];

/** Act 2 (Frames 450..900 | 0:07.50 - 0:15.00)
 *  Bar 5-6 (f=0..225): Floating Morph Composer expand + 4-engine half-beat rapid switcher (f=56,84,113,141)
 *  Bar 7-8 (f=225..450): Streaming Markdown + Reasoning Trace expand + Subagents parallel track
 */
export const Act2Engines: React.FC = () => {
  const f = useCurrentFrame(); // 0..450
  const globalFrame = 450 + f;
  const p = PORCELAIN;
  const pulse = beatPulse(globalFrame, 5.2);

  // Exact half-beat engine index matching audio SFX at f = 56, 84, 113, 141
  const engineIdx =
    f < 84 ? 0 : f < 113 ? 1 : f < 141 ? 2 : f < 225 ? 3 : 0;
  const activeEngine = ENGINES[engineIdx];

  const isPhase2 = f >= 225; // Bar 7 starts at f=225 (11.25s)
  const composerSpring = uiSpring(f, 0, { damping: 16, stiffness: 210 });
  const text1Spring = uiSpring(f, 4, { damping: 18, stiffness: 200 });
  const text2Spring = uiSpring(f, 225, { damping: 18, stiffness: 210 });
  const traceSpring = uiSpring(f, 228, { damping: 16, stiffness: 220 });
  const subagentSpring = uiSpring(f, 260, { damping: 16, stiffness: 210 });

  // Snappy bounce whenever engine changes
  const engineSwitchFrames = [56, 84, 113, 141];
  let switchPop = 0;
  for (const sf of engineSwitchFrames) {
    if (f >= sf && f < sf + 18) {
      switchPop = Math.max(switchPop, Math.exp(-(f - sf) * 0.25));
    }
  }

  // Streaming code reveal in Phase 2
  const codeLines = [
    "fun decodeWireFrame(raw: ByteArray): WirePacket {",
    "    val header = NoiseNK.decryptHeader(raw, key)",
    "    require(replayWindow.accept(header.seq))",
    "    return WirePacket.parse(header.payload)",
    "}",
  ];
  const visibleChars = isPhase2
    ? Math.floor(interpolate(f, [242, 410], [0, 210], { extrapolateLeft: "clamp", extrapolateRight: "clamp" }))
    : 0;

  return (
    <AbsoluteFill>
      <StudioBackdrop
        globalFrame={globalFrame}
        isDark={false}
        accentGlow={
          isPhase2
            ? "rgba(59, 130, 246, 0.11)"
            : `${activeEngine.color}22`
        }
        glowX="65%"
        glowY="52%"
        hudTag={isPhase2 ? "02 · REASONING TRACE" : "02 · MULTI-ENGINE"}
        energy={0.72}
      />

      <AbsoluteFill
        style={{
          display: "flex",
          flexDirection: "row",
          alignItems: "center",
          justifyContent: "space-between",
          padding: "0 110px 0 120px",
        }}
      >
        {/* Left Stage: Editorial Headlines + Pop-out Engine Rack / Subagent Metrics */}
        <div style={{ width: 680, zIndex: 12 }}>
          {!isPhase2 ? (
            <>
              <KineticHeadline
                eyebrow="02 · FLOATING MORPH COMPOSER"
                lines={["全引擎掌控", "单指秒切算力"]}
                subtitle="本机 Claude Code、Codex、Gemini CLI 与本地 Ollama 统一编排，推理档位单指直达。"
                isDark={false}
                progress={text1Spring}
                accentColor={activeEngine.color}
                size={84}
              />

              {/* 4-Engine Rapid Switcher Deck (syncs 1:1 with the 4 half-beat clicks!) */}
              <div
                style={{
                  marginTop: 38,
                  display: "grid",
                  gridTemplateColumns: "1fr 1fr",
                  gap: 14,
                }}
              >
                {ENGINES.map((eng, idx) => {
                  const active = idx === engineIdx;
                  const cardS = uiSpring(f, 16 + idx * 6, { damping: 17, stiffness: 220 });
                  return (
                    <div
                      key={eng.id}
                      style={{
                        padding: "18px 20px",
                        borderRadius: 22,
                        backgroundColor: active ? "#141519" : "#FFFFFF",
                        color: active ? "#F4F4F7" : p.textPrimary,
                        border: active
                          ? `1.5px solid ${eng.color}`
                          : "1px solid rgba(0,0,0,0.08)",
                        boxShadow: active
                          ? `0 20px 44px rgba(15,18,30,0.22), 0 0 0 4px ${eng.color}24`
                          : "0 8px 24px rgba(15,18,30,0.05)",
                        display: "flex",
                        alignItems: "center",
                        gap: 14,
                        opacity: cardS,
                        transform: `scale(${
                          active ? 1.03 + switchPop * 0.035 : 0.97
                        }) translateY(${(1 - cardS) * 20}px)`,
                      }}
                    >
                      <div
                        style={{
                          width: 44,
                          height: 44,
                          borderRadius: 14,
                          backgroundColor: active
                            ? eng.color
                            : "rgba(0,0,0,0.05)",
                          display: "flex",
                          alignItems: "center",
                          justifyContent: "center",
                          flexShrink: 0,
                        }}
                      >
                        <BrandLogo
                          brand={eng.brand}
                          size={22}
                          color={active ? "#FFFFFF" : eng.color}
                        />
                      </div>
                      <div style={{ minWidth: 0 }}>
                        <div
                          style={{
                            fontSize: 16.5,
                            fontWeight: 700,
                            whiteSpace: "nowrap",
                            overflow: "hidden",
                            textOverflow: "ellipsis",
                          }}
                        >
                          {eng.name}
                        </div>
                        <div
                          style={{
                            fontSize: 12.5,
                            marginTop: 3,
                            color: active
                              ? "rgba(255,255,255,0.68)"
                              : p.textSecondary,
                          }}
                        >
                          {eng.badge}
                        </div>
                      </div>
                    </div>
                  );
                })}
              </div>
            </>
          ) : (
            <>
              <KineticHeadline
                eyebrow="02 · REALTIME STREAM & SUBAGENTS"
                lines={["思考过程", "一目了然"]}
                subtitle="推理轨迹折叠展开、深色高对比代码块流式渲染、多子代理并发轨道底部实时追踪。"
                isDark={false}
                progress={text2Spring}
                size={84}
              />

              {/* Floating Spec Strip */}
              <div
                style={{
                  marginTop: 36,
                  display: "flex",
                  gap: 14,
                  opacity: clamp01(text2Spring * 1.2),
                }}
              >
                {[
                  { label: "推理档位", value: "思考 · 高" },
                  { label: "并发子代理", value: "3 Active" },
                  { label: "首帧延迟", value: "< 40ms" },
                ].map((stat) => (
                  <div
                    key={stat.label}
                    style={{
                      flex: 1,
                      padding: "16px 18px",
                      borderRadius: 18,
                      backgroundColor: "#FFFFFF",
                      border: "1px solid rgba(0,0,0,0.08)",
                      boxShadow: "0 10px 28px rgba(0,0,0,0.05)",
                    }}
                  >
                    <div
                      style={{
                        fontSize: 12,
                        color: p.textMuted,
                        fontFamily: FONT_MONO,
                      }}
                    >
                      {stat.label}
                    </div>
                    <div
                      style={{
                        fontSize: 20,
                        fontWeight: 750,
                        color: p.textPrimary,
                        marginTop: 4,
                      }}
                    >
                      {stat.value}
                    </div>
                  </div>
                ))}
              </div>
            </>
          )}
        </div>

        {/* Right Hero Phone: Authentic Milo Tab 1 Chat + Floating Morph Composer */}
        <div style={{ position: "relative", marginRight: 20 }}>
          <PhoneFrame
            isDark={false}
            scale={0.97 + pulse * 0.008}
            rotateY={isPhase2 ? -5 : -9}
            rotateX={2}
            glareX={30 + (f / 450) * 35}
            activeDock="chat"
            showDock={true}
          >
            <div
              style={{
                position: "absolute",
                inset: 0,
                backgroundColor: p.bgChat,
                display: "flex",
                flexDirection: "column",
                padding: "56px 18px 88px",
              }}
            >
              {/* Top Session Bar */}
              <div
                style={{
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "space-between",
                  paddingBottom: 14,
                  borderBottom: `1px solid ${p.border}`,
                }}
              >
                <MiloIcon name="SIDEBAR" size={20} color={p.textPrimary} />
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    gap: 8,
                    padding: "6px 13px",
                    borderRadius: 99,
                    backgroundColor: p.bgElevated,
                    fontSize: 13,
                    fontWeight: 650,
                    color: p.textPrimary,
                    transform: `scale(${1 + switchPop * 0.08})`,
                  }}
                >
                  <BrandLogo
                    brand={activeEngine.brand}
                    size={15}
                    color={activeEngine.color}
                  />
                  <span>{activeEngine.name}</span>
                  <span style={{ opacity: 0.35 }}>·</span>
                  <span style={{ fontSize: 11.5, color: p.textSecondary }}>
                    {activeEngine.badge}
                  </span>
                </div>
                <MiloIcon name="NEW_CHAT" size={19} color={p.textPrimary} />
              </div>

              {/* Chat Thread Area */}
              <div
                style={{
                  flex: 1,
                  paddingTop: 18,
                  display: "flex",
                  flexDirection: "column",
                  gap: 14,
                  overflow: "hidden",
                }}
              >
                {/* User Bubble (Obsidian #16171D from DESIGN_SYSTEM.md) */}
                <div style={{ alignSelf: "flex-end", maxWidth: "85%" }}>
                  <div
                    style={{
                      backgroundColor: p.userChatBubble,
                      color: p.userChatBubbleText,
                      padding: "12px 16px",
                      borderRadius: "20px 20px 6px 20px",
                      fontSize: 14,
                      lineHeight: 1.48,
                      fontWeight: 500,
                      boxShadow: "0 8px 20px rgba(22,23,29,0.14)",
                    }}
                  >
                    重构 WireCodec 流式解码器，补齐防重放窗口并跑全量单测
                  </div>
                </div>

                {/* Reasoning Trace Card (ReasoningTraceCardView.kt) */}
                <div
                  style={{
                    borderRadius: 18,
                    backgroundColor: p.bgPrimary,
                    border: `1px solid ${p.border}`,
                    padding: "12px 14px",
                    transform: `scale(${0.96 + 0.04 * (isPhase2 ? traceSpring : 1)})`,
                  }}
                >
                  <div
                    style={{
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "space-between",
                      fontSize: 12.5,
                      fontWeight: 650,
                      color: p.textPrimary,
                    }}
                  >
                    <div style={{ display: "flex", alignItems: "center", gap: 7 }}>
                      <MiloIcon name="SPARKLE" size={14} color={activeEngine.color} />
                      <span>已深度思考 2.4s</span>
                    </div>
                    <span style={{ fontFamily: FONT_MONO, fontSize: 11, color: p.textMuted }}>
                      {isPhase2 ? "3 步骤 · 展开" : "3 步骤"}
                    </span>
                  </div>

                  {isPhase2 && (
                    <div
                      style={{
                        marginTop: 10,
                        paddingTop: 10,
                        borderTop: `1px solid ${p.border}`,
                        display: "flex",
                        flexDirection: "column",
                        gap: 6,
                        fontFamily: FONT_MONO,
                        fontSize: 11,
                        color: p.textSecondary,
                        opacity: clamp01(traceSpring * 1.4),
                      }}
                    >
                      <div style={{ display: "flex", justifyContent: "space-between" }}>
                        <span>✓ read MiloWireCodec.kt</span>
                        <span style={{ color: "#10B981" }}>18ms</span>
                      </div>
                      <div style={{ display: "flex", justifyContent: "space-between" }}>
                        <span>✓ patch 64-pkt replay window</span>
                        <span style={{ color: "#10B981" }}>+42 -9</span>
                      </div>
                      <div style={{ display: "flex", justifyContent: "space-between" }}>
                        <span>● prepare ./gradlew testDebug</span>
                        <span style={{ color: "#D97706" }}>pending</span>
                      </div>
                    </div>
                  )}
                </div>

                {/* Assistant Markdown + High-Contrast Obsidian Code Block */}
                <div style={{ fontSize: 14, color: p.textPrimary, lineHeight: 1.55 }}>
                  <div style={{ fontWeight: 700, fontSize: 15, marginBottom: 6 }}>
                    解码链路已加固
                  </div>
                  <div style={{ fontSize: 13.5, color: p.textSecondary, marginBottom: 10 }}>
                    新增 64 包滑动窗口位图校验，隔离跨宿主机乱序帧：
                  </div>

                  {/* Dark Code Block (#141418 / #E6EAF0 verbatim) */}
                  <div
                    style={{
                      borderRadius: 16,
                      backgroundColor: p.codeBg,
                      color: p.codeText,
                      padding: "13px 14px",
                      fontFamily: FONT_MONO,
                      fontSize: 11.2,
                      lineHeight: 1.6,
                      boxShadow: "0 10px 26px rgba(0,0,0,0.14)",
                    }}
                  >
                    <div
                      style={{
                        display: "flex",
                        justifyContent: "space-between",
                        color: "#7A8296",
                        fontSize: 10,
                        marginBottom: 7,
                      }}
                    >
                      <span>MiloWireCodec.kt</span>
                      <span>Kotlin · E2EE</span>
                    </div>
                    {(() => {
                      let rem = isPhase2 ? visibleChars : 90;
                      return codeLines.map((line, idx) => {
                        const shown = line.slice(0, Math.max(0, rem));
                        rem -= line.length;
                        return (
                          <div key={idx} style={{ whiteSpace: "pre", minHeight: 18 }}>
                            {shown}
                            {isPhase2 && rem <= 0 && rem > -line.length && (
                              <span
                                style={{
                                  display: "inline-block",
                                  width: 6,
                                  height: 13,
                                  backgroundColor: "#34D399",
                                  marginLeft: 2,
                                  verticalAlign: "middle",
                                }}
                              />
                            )}
                          </div>
                        );
                      });
                    })()}
                  </div>
                </div>
              </div>

              {/* Subagents Parallel Track (ComposerSubagentsTrackView.kt) */}
              {isPhase2 && (
                <div
                  style={{
                    display: "flex",
                    gap: 8,
                    marginBottom: 10,
                    opacity: subagentSpring,
                    transform: `translateY(${(1 - subagentSpring) * 16}px)`,
                  }}
                >
                  {[
                    { name: "架构审查", status: "运行中", dot: "#3B82F6" },
                    { name: "单测补齐", status: "已完成", dot: "#10B981" },
                  ].map((sa) => (
                    <div
                      key={sa.name}
                      style={{
                        flex: 1,
                        padding: "8px 11px",
                        borderRadius: 13,
                        backgroundColor: p.bgElevated,
                        border: `1px solid ${p.border}`,
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "space-between",
                        fontSize: 11.5,
                        fontWeight: 600,
                      }}
                    >
                      <span style={{ display: "flex", alignItems: "center", gap: 6, color: p.textPrimary }}>
                        <span style={{ width: 6, height: 6, borderRadius: 99, backgroundColor: sa.dot }} />
                        {sa.name}
                      </span>
                      <span style={{ fontSize: 10.5, color: p.textMuted }}>{sa.status}</span>
                    </div>
                  ))}
                </div>
              )}

              {/* Floating Morph Composer (Liquid Glass Pill) */}
              <div
                style={{
                  borderRadius: 26,
                  backgroundColor: p.composerBg,
                  border: `1px solid ${p.borderStrong}`,
                  boxShadow: "0 12px 32px rgba(0,0,0,0.09)",
                  padding: "11px 12px 11px 16px",
                  display: "flex",
                  flexDirection: "column",
                  gap: 10,
                  transform: `scaleY(${0.72 + 0.28 * composerSpring})`,
                  transformOrigin: "bottom center",
                }}
              >
                <div style={{ fontSize: 13.5, color: p.textMuted }}>
                  给 Milo 发指令，或输入 / 唤醒技能…
                </div>
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                    <div
                      style={{
                        width: 30,
                        height: 30,
                        borderRadius: 99,
                        backgroundColor: p.bgElevated,
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "center",
                      }}
                    >
                      <MiloIcon name="PLUS" size={15} color={p.textPrimary} />
                    </div>
                    <div
                      style={{
                        padding: "5px 11px",
                        borderRadius: 99,
                        backgroundColor: p.bgElevated,
                        fontSize: 11.5,
                        fontWeight: 650,
                        color: p.textPrimary,
                        display: "flex",
                        alignItems: "center",
                        gap: 5,
                      }}
                    >
                      <BrandLogo brand={activeEngine.brand} size={13} color={activeEngine.color} />
                      <span>{activeEngine.badge}</span>
                    </div>
                  </div>
                  {/* Signature Obsidian Voice Circle (#141519) */}
                  <div
                    style={{
                      width: 34,
                      height: 34,
                      borderRadius: 99,
                      backgroundColor: p.voiceCircleBg,
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                    }}
                  >
                    <MiloIcon name="VOICE" size={16} color="#FFFFFF" />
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
