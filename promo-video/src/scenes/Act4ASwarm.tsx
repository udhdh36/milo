import React from "react";
import { AbsoluteFill, interpolate, useCurrentFrame } from "remotion";
import { GROKBOT_AVATARS } from "../assets/miloAssets";
import { BEAT_FRAMES, beatPulse, clamp01, easeInOutCubic, uiSpring } from "../beat";
import { GrokbotSvg } from "../components/GrokbotSvg";
import { MiloIcon } from "../components/MiloIcon";
import { PhoneFrame } from "../components/PhoneFrame";
import { KineticHeadline, StudioBackdrop } from "../components/StudioBackdrop";
import { FONT_MONO, FONT_SANS, OBSIDIAN, PORCELAIN, REAL_MINI_PROGRAMS } from "../theme";

// 16 distinct high-contrast iconic Grokbots for Bar 13 16th-note hero strobe
const HERO_BOT_IDS = [
  "KITSUNE_FOX",
  "WISE_OWL",
  "CAPYBARA_ZEN",
  "BABY_DRAGON",
  "SHIBA_INU",
  "OCTO_TAKOYAKI",
  "AXOLOTL_GILL",
  "RED_PANDA",
  "PENGUIN_PIP",
  "UNICORN_PUFF",
  "FROG_RIBBIT",
  "MOCHI_BUNNY",
  "ORCA_WHALE",
  "CORGI_LOAF",
  "LION_MANE",
  "NEKO_CAT",
];

/** Act 4A (Frames 1350..1800 | 0:22.50 - 0:30.00) — MAIN DROP!
 *  Bar 13 (f=0..113): 50 Real Grokbot Matrix + 16th-note Hero Strobe
 *  Bar 14 (f=113..225): Chief of Staff Ticket Dispatch & Group Roundtable
 *  Bar 15 (f=225..338): Pull-Down Dark Mini-Programs Shelf (BotTabView.kt)
 *  Bar 16 (f=338..450): Live Browser Portrait Takeover (LiveBrowserTakeoverSheet.kt)
 */
export const Act4ASwarm: React.FC = () => {
  const f = useCurrentFrame(); // 0..450
  const globalFrame = 1350 + f;
  const pulse = beatPulse(globalFrame, 5.5);

  // =========================================================================
  // BAR 13 (f=0..113): MAIN DROP — 50 REAL GROKBOTS 16TH-NOTE STROBE WALL
  // =========================================================================
  if (f < 113) {
    const step16 = Math.min(15, Math.floor(f / (BEAT_FRAMES / 4)));
    const heroId = HERO_BOT_IDS[step16 % HERO_BOT_IDS.length];
    const heroBot =
      GROKBOT_AVATARS.find((a) => a.id === heroId) ?? GROKBOT_AVATARS[0];
    const subPhase = (f % (BEAT_FRAMES / 4)) / (BEAT_FRAMES / 4);
    const heroPop = Math.exp(-subPhase * 4.2);
    const flashOpacity = interpolate(f, [0, 10], [0.95, 0], {
      extrapolateLeft: "clamp",
      extrapolateRight: "clamp",
    });

    return (
      <AbsoluteFill style={{ backgroundColor: "#0B0B0E", overflow: "hidden" }}>
        {/* Full-bleed 10x5 Kinetic Wall of ALL 50 REAL GROKBOTS */}
        <div
          style={{
            position: "absolute",
            inset: -24,
            display: "grid",
            gridTemplateColumns: "repeat(10, 1fr)",
            gridTemplateRows: "repeat(5, 1fr)",
            gap: 18,
            padding: 36,
            transform: `scale(${1.02 + pulse * 0.025})`,
          }}
        >
          {GROKBOT_AVATARS.map((bot, idx) => {
            const isActiveCell = bot.id === heroId;
            const waveBlink =
              Math.abs(((f + idx * 5) % 42) - 21) < 2.2 ? 0.9 : 0;
            const cellGlow = ((idx + step16) % 7 === 0) ? 0.95 : 0.36;
            return (
              <div
                key={bot.id}
                style={{
                  borderRadius: 28,
                  backgroundColor: isActiveCell
                    ? "rgba(255,255,255,0.14)"
                    : "rgba(255,255,255,0.03)",
                  border: isActiveCell
                    ? `1.5px solid ${bot.color}`
                    : "1px solid rgba(255,255,255,0.06)",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  opacity: isActiveCell ? 1 : cellGlow,
                  transform: `scale(${isActiveCell ? 1.12 : 0.94 + pulse * 0.04})`,
                }}
              >
                <GrokbotSvg
                  asset={bot}
                  size={104}
                  isDark={true}
                  blink={waveBlink}
                  uid={`wall-${idx}`}
                />
              </div>
            );
          })}
        </div>

        {/* Center Radial Vignette & Massive Hero Grokbot Spotlight */}
        <AbsoluteFill
          style={{
            background:
              "radial-gradient(circle 540px at 50% 50%, rgba(11,11,14,0.92) 0%, rgba(11,11,14,0.42) 64%, rgba(11,11,14,0.84) 100%)",
            display: "flex",
            flexDirection: "column",
            alignItems: "center",
            justifyContent: "center",
          }}
        >
          <div
            style={{
              width: 310,
              height: 310,
              borderRadius: 74,
              backgroundColor: "rgba(20, 21, 28, 0.92)",
              border: `2px solid ${heroBot.color}`,
              boxShadow: `0 36px 100px rgba(0,0,0,0.85), 0 0 70px ${heroBot.color}55`,
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              transform: `scale(${0.96 + heroPop * 0.12}) rotate(${(step16 % 2 === 0 ? -1 : 1) * heroPop * 3}deg)`,
            }}
          >
            <GrokbotSvg
              asset={heroBot}
              size={224}
              isDark={true}
              blink={subPhase > 0.72 ? 0.85 : 0}
              uid={`hero-${step16}`}
            />
          </div>

          <div
            style={{
              marginTop: 28,
              display: "flex",
              flexDirection: "column",
              alignItems: "center",
              fontFamily: FONT_SANS,
            }}
          >
            <div
              style={{
                fontFamily: FONT_MONO,
                fontSize: 15,
                fontWeight: 700,
                letterSpacing: "0.14em",
                color: "#34D399",
                padding: "6px 16px",
                borderRadius: 99,
                backgroundColor: "rgba(16, 185, 129, 0.14)",
                border: "1px solid rgba(52, 211, 153, 0.35)",
                marginBottom: 14,
              }}
            >
              ✓ 148 TESTS PASSED · {heroBot.nameZh} ({heroBot.nameEn.toUpperCase()})
            </div>
            <div
              style={{
                fontSize: 82,
                fontWeight: 800,
                letterSpacing: "-0.04em",
                color: "#FFFFFF",
                textShadow: "0 12px 40px rgba(0,0,0,0.7)",
              }}
            >
              50 套几何 Agent 形象
            </div>
          </div>
        </AbsoluteFill>

        {/* Initial Main Drop Emerald Impact Flash */}
        {flashOpacity > 0.01 && (
          <AbsoluteFill
            style={{
              backgroundColor: "#34D399",
              opacity: flashOpacity,
              pointerEvents: "none",
            }}
          />
        )}
      </AbsoluteFill>
    );
  }

  // =========================================================================
  // BAR 14 (f=113..225): CHIEF OF STAFF & MULTI-AGENT GROUP ROUNDTABLE
  // =========================================================================
  if (f < 225) {
    const fl = f - 113; // 0..112
    const p = PORCELAIN;
    const textS = uiSpring(fl, 0, { damping: 17, stiffness: 220 });
    const phoneS = uiSpring(fl, 0, { damping: 16, stiffness: 200 });

    const messages = [
      {
        bot: "KITSUNE_FOX",
        role: "架构狐 · Claude",
        tag: "工单 #01",
        text: "协议帧头已对齐四端，建议优先跑并发竞争回归。",
        delay: 0,
      },
      {
        bot: "WISE_OWL",
        role: "安全枭 · Codex",
        tag: "工单 #02",
        text: "已验证 Noise_NK 公钥钉扎与 64 包防重放边界，0 告警。",
        delay: 28,
      },
      {
        bot: "CAPYBARA_ZEN",
        role: "测试豚 · Gemini",
        tag: "工单 #03",
        text: "Android / macOS / Linux 回归全绿，随时可以合并。",
        delay: 56,
      },
      {
        bot: "BABY_DRAGON",
        role: "性能龙 · Ollama",
        tag: "汇总",
        text: "端到端延迟中位数 6.4ms，内存占用下降 18%。",
        delay: 84,
      },
    ];

    return (
      <AbsoluteFill>
        <StudioBackdrop
          globalFrame={globalFrame}
          isDark={false}
          accentGlow="rgba(115, 87, 255, 0.14)"
          glowX="66%"
          glowY="50%"
          hudTag="04 · MULTI-AGENT IM"
          energy={0.92}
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
          <div style={{ width: 670 }}>
            <KineticHeadline
              eyebrow="04 · CHIEF OF STAFF & ROUNDTABLE"
              lines={["幕僚长派单", "多引擎并行会诊"]}
              subtitle="复杂目标自动拆解为可见工单，指定回应、并行会诊、圆桌轮流三种群聊协作模式随手切换。"
              isDark={false}
              progress={textS}
              accentColor="#7357FF"
              size={84}
            />

            {/* Group Discussion Mode Pills (from Models.kt:98) */}
            <div style={{ marginTop: 34, display: "flex", gap: 12 }}>
              {[
                { label: "指定回应", active: false },
                { label: "并行会诊", active: true },
                { label: "圆桌轮流", active: false },
              ].map((m) => (
                <div
                  key={m.label}
                  style={{
                    padding: "12px 22px",
                    borderRadius: 99,
                    backgroundColor: m.active ? "#16171D" : "#FFFFFF",
                    color: m.active ? "#FFFFFF" : p.textSecondary,
                    border: "1px solid rgba(0,0,0,0.09)",
                    fontSize: 15.5,
                    fontWeight: 700,
                    boxShadow: m.active
                      ? "0 14px 30px rgba(22,23,29,0.22)"
                      : "none",
                  }}
                >
                  {m.label}
                </div>
              ))}
            </div>
          </div>

          <div style={{ marginRight: 20 }}>
            <PhoneFrame
              isDark={false}
              scale={0.97 + pulse * 0.01}
              rotateY={interpolate(phoneS, [0, 1], [-18, -7])}
              rotateX={2}
              activeDock="bot"
              showDock={true}
            >
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  backgroundColor: p.bgPrimary,
                  padding: "56px 16px 90px",
                  display: "flex",
                  flexDirection: "column",
                  gap: 12,
                }}
              >
                {/* Bot Group Header */}
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    padding: "8px 12px",
                    borderRadius: 18,
                    backgroundColor: "#FFFFFF",
                    border: `1px solid ${p.border}`,
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                    <MiloIcon name="BACK" size={18} color={p.textPrimary} />
                    <div>
                      <div style={{ fontSize: 15, fontWeight: 750, color: p.textPrimary }}>
                        核心研发评审群 (4)
                      </div>
                      <div style={{ fontSize: 11, color: "#7357FF", fontWeight: 600 }}>
                        幕僚长总控 · 并行会诊中
                      </div>
                    </div>
                  </div>
                  <div
                    style={{
                      padding: "4px 10px",
                      borderRadius: 99,
                      backgroundColor: "rgba(16,185,129,0.12)",
                      color: "#059669",
                      fontSize: 11,
                      fontWeight: 700,
                      fontFamily: FONT_MONO,
                    }}
                  >
                    4 LIVE
                  </div>
                </div>

                {/* Chief of Staff Ticket Dispatch Strip */}
                <div
                  style={{
                    padding: "11px 14px",
                    borderRadius: 16,
                    backgroundColor: "#141519",
                    color: "#F4F4F7",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    fontSize: 12,
                  }}
                >
                  <span style={{ fontWeight: 650 }}>幕僚长已派发 3 张并行工单</span>
                  <span style={{ fontFamily: FONT_MONO, color: "#34D399" }}>
                    3/3 SYNC
                  </span>
                </div>

                {/* 4 Beat-Synced Bot Messages */}
                <div style={{ display: "flex", flexDirection: "column", gap: 11 }}>
                  {messages.map((msg, idx) => {
                    const ms = uiSpring(fl, msg.delay, { damping: 15, stiffness: 250 });
                    return (
                      <div
                        key={msg.bot}
                        style={{
                          display: "flex",
                          alignItems: "flex-start",
                          gap: 10,
                          opacity: clamp01(ms * 1.4),
                          transform: `translateY(${(1 - ms) * 28}px) scale(${0.94 + 0.06 * ms})`,
                        }}
                      >
                        <div style={{ flexShrink: 0, marginTop: 2 }}>
                          <GrokbotSvg
                            asset={msg.bot}
                            size={42}
                            isDark={false}
                            uid={`chat-${idx}`}
                          />
                        </div>
                        <div
                          style={{
                            flex: 1,
                            backgroundColor: "#FFFFFF",
                            borderRadius: "6px 18px 18px 18px",
                            border: `1px solid ${p.border}`,
                            padding: "10px 13px",
                            boxShadow: "0 6px 18px rgba(0,0,0,0.04)",
                          }}
                        >
                          <div
                            style={{
                              display: "flex",
                              justifyContent: "space-between",
                              alignItems: "center",
                              marginBottom: 4,
                            }}
                          >
                            <span style={{ fontSize: 12, fontWeight: 700, color: p.textPrimary }}>
                              {msg.role}
                            </span>
                            <span
                              style={{
                                fontSize: 10,
                                fontFamily: FONT_MONO,
                                color: p.textMuted,
                              }}
                            >
                              {msg.tag}
                            </span>
                          </div>
                          <div
                            style={{
                              fontSize: 12.8,
                              lineHeight: 1.45,
                              color: p.textSecondary,
                            }}
                          >
                            {msg.text}
                          </div>
                        </div>
                      </div>
                    );
                  })}
                </div>
              </div>
            </PhoneFrame>
          </div>
        </AbsoluteFill>
      </AbsoluteFill>
    );
  }

  // =========================================================================
  // BAR 15 (f=225..338): ★ PULL-DOWN DARK MINI-PROGRAMS SHELF (BotTabView.kt)
  // =========================================================================
  if (f < 338) {
    const fl = f - 225; // 0..113
    const p = PORCELAIN;
    const textS = uiSpring(fl, 0, { damping: 17, stiffness: 220 });

    // Elastic pull-down animation: drags down smoothly f=0..30 and locks open cleanly!
    const pullT = easeInOutCubic(fl / 28);
    const shelfHeight = interpolate(pullT, [0, 1], [0, 412]);
    const isReady = fl >= 18;
    const isOpened = fl >= 28;

    return (
      <AbsoluteFill>
        <StudioBackdrop
          globalFrame={globalFrame}
          isDark={false}
          accentGlow="rgba(67, 56, 202, 0.16)"
          glowX="66%"
          glowY="42%"
          hudTag="04 · PULL-DOWN MINI-PROGRAMS"
          energy={0.94}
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
          {/* Left Editorial Copy */}
          <div style={{ width: 670 }}>
            <KineticHeadline
              eyebrow="PULL-DOWN SHELF · 最近使用的小程序"
              lines={["消息页下拉", "暗黑小程序托盘"]}
              subtitle="在 Bot 对话列表顶部顺手一拉，即刻滑出沉浸式暗黑小程序空间——提示词工坊、Token 估算、JSON 整理、接口速测一触即达。"
              isDark={false}
              progress={textS}
              accentColor="#4338CA"
              size={82}
            />

            {/* Gesture Hint Badge */}
            <div
              style={{
                marginTop: 34,
                display: "inline-flex",
                alignItems: "center",
                gap: 14,
                padding: "14px 22px",
                borderRadius: 20,
                backgroundColor: "#16171D",
                color: "#F4F4F7",
                boxShadow: "0 16px 38px rgba(22, 23, 29, 0.22)",
              }}
            >
              <MiloIcon name="MINI_PROGRAM" size={22} color="#818CF8" />
              <div style={{ fontSize: 16, fontWeight: 650 }}>
                {isOpened
                  ? "已展开 · 8 款内置 AI 效率小程序"
                  : isReady
                  ? "松手打开小程序"
                  : "下拉打开小程序"}
              </div>
              <span
                style={{
                  fontFamily: FONT_MONO,
                  fontSize: 12.5,
                  color: "#34D399",
                  paddingLeft: 8,
                  borderLeft: "1px solid rgba(255,255,255,0.14)",
                }}
              >
                PULL ↓
              </span>
            </div>
          </div>

          {/* Right Hero Phone showing REAL PullDownRevealLayout + Dark Mini-Program Shelf */}
          <div style={{ marginRight: 20 }}>
            <PhoneFrame
              isDark={false}
              darkStatusBar={true}
              scale={0.98 + pulse * 0.009}
              rotateY={-6}
              rotateX={2}
              activeDock="bot"
              showDock={true}
            >
              {/* Dark Underlying Mini-Program Shelf (#16171D verbatim from AppTheme.kt) */}
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  backgroundColor: p.miniShelfBg,
                  padding: "56px 20px 24px",
                  display: "flex",
                  flexDirection: "column",
                }}
              >
                {/* Shelf Header (BotTabView.kt:1055) */}
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    marginBottom: 18,
                    opacity: clamp01((pullT - 0.25) / 0.5),
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                    <MiloIcon name="MINI_PROGRAM" size={16} color="#818CF8" />
                    <span
                      style={{
                        fontSize: 14,
                        fontWeight: 650,
                        color: "#E5E7EB",
                      }}
                    >
                      最近使用的小程序
                    </span>
                  </div>
                  <span
                    style={{
                      fontSize: 12,
                      color: "rgba(255,255,255,0.58)",
                      padding: "4px 10px",
                      borderRadius: 99,
                      backgroundColor: "rgba(255,255,255,0.08)",
                    }}
                  >
                    收起
                  </span>
                </div>

                {/* 4x2 Real Mini-Program Grid — popping on exact 16th-note subdivisions! */}
                <div
                  style={{
                    display: "grid",
                    gridTemplateColumns: "repeat(4, 1fr)",
                    gap: "20px 12px",
                  }}
                >
                  {REAL_MINI_PROGRAMS.map((mp, idx) => {
                    // Synced to audio plucks at 14*BAR + 1*BEAT + i*0.25*BEAT -> fl = 28.125 + i*7.03
                    const pop = uiSpring(fl, 28 + idx * 7.03, {
                      damping: 13,
                      stiffness: 290,
                    });
                    return (
                      <div
                        key={mp.id}
                        style={{
                          display: "flex",
                          flexDirection: "column",
                          alignItems: "center",
                          gap: 8,
                          opacity: clamp01(pop * 1.4),
                          transform: `scale(${0.65 + 0.35 * pop}) translateY(${(1 - pop) * 18}px)`,
                        }}
                      >
                        <div
                          style={{
                            width: 58,
                            height: 58,
                            borderRadius: 18,
                            backgroundColor: mp.color,
                            boxShadow: `0 10px 24px ${mp.color}55, inset 0 1px 0 rgba(255,255,255,0.28)`,
                            display: "flex",
                            alignItems: "center",
                            justifyContent: "center",
                          }}
                        >
                          <MiloIcon name={mp.icon} size={25} color="#FFFFFF" strokeWidth={2} />
                        </div>
                        <span
                          style={{
                            fontSize: 11.5,
                            fontWeight: 600,
                            color: "#E5E7EB",
                            textAlign: "center",
                            whiteSpace: "nowrap",
                          }}
                        >
                          {mp.name}
                        </span>
                      </div>
                    );
                  })}
                </div>

                {/* Quick search bar inside dark shelf */}
                <div
                  style={{
                    marginTop: 22,
                    padding: "10px 14px",
                    borderRadius: 14,
                    backgroundColor: "rgba(255,255,255,0.07)",
                    border: "1px solid rgba(255,255,255,0.09)",
                    display: "flex",
                    alignItems: "center",
                    gap: 8,
                    color: "rgba(255,255,255,0.5)",
                    fontSize: 12,
                    opacity: clamp01((fl - 44) / 20),
                  }}
                >
                  <MiloIcon name="SEARCH" size={14} color="rgba(255,255,255,0.5)" />
                  <span>搜索或新建自定义 AI 小程序…</span>
                </div>
              </div>

              {/* Foreground Bot Tab Porcelain Sheet Sliding Down! */}
              <div
                style={{
                  position: "absolute",
                  left: 0,
                  right: 0,
                  top: shelfHeight,
                  height: 868,
                  borderRadius: shelfHeight > 8 ? "28px 28px 0 0" : 0,
                  backgroundColor: p.bgPrimary,
                  boxShadow: "0 -14px 40px rgba(0,0,0,0.45)",
                  padding: "18px 18px 90px",
                  overflow: "hidden",
                }}
              >
                {/* Elastic Pull Pill Grip */}
                <div
                  style={{
                    width: 40,
                    height: 4,
                    borderRadius: 99,
                    backgroundColor: "rgba(0,0,0,0.16)",
                    margin: "0 auto 14px",
                  }}
                />

                {/* Floating Liquid Glass [ 消息 | 联系人 ] Top Bar (BotTabView.kt:75) */}
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    marginBottom: 16,
                  }}
                >
                  <div
                    style={{
                      display: "flex",
                      backgroundColor: "#EFEFF4",
                      borderRadius: 99,
                      padding: 3,
                    }}
                  >
                    <div
                      style={{
                        padding: "6px 16px",
                        borderRadius: 99,
                        backgroundColor: "#FFFFFF",
                        fontSize: 13,
                        fontWeight: 700,
                        color: p.textPrimary,
                        boxShadow: "0 2px 8px rgba(0,0,0,0.06)",
                      }}
                    >
                      消息
                    </div>
                    <div
                      style={{
                        padding: "6px 16px",
                        fontSize: 13,
                        fontWeight: 550,
                        color: p.textMuted,
                      }}
                    >
                      联系人
                    </div>
                  </div>
                  <div style={{ display: "flex", gap: 10 }}>
                    <MiloIcon name="SEARCH" size={19} color={p.textPrimary} />
                    <MiloIcon name="PLUS" size={19} color={p.textPrimary} />
                  </div>
                </div>

                {/* Bot Conversation List Rows peeking below */}
                {[
                  { bot: "WISE_OWL", title: "幕僚长 · Chief of Staff", sub: "3 张工单已全部同步完成", time: "刚刚" },
                  { bot: "KITSUNE_FOX", title: "核心研发评审群", sub: "[并行会诊] 全端测试 100% 通过", time: "2分钟前" },
                  { bot: "CAPYBARA_ZEN", title: "QA 巡检值守 Bot", sub: "早间仓库巡检报告已送达", time: "08:30" },
                ].map((row, idx) => (
                  <div
                    key={row.title}
                    style={{
                      display: "flex",
                      alignItems: "center",
                      gap: 12,
                      padding: "11px 12px",
                      borderRadius: 16,
                      backgroundColor: "#FFFFFF",
                      marginBottom: 9,
                      border: `1px solid ${p.border}`,
                    }}
                  >
                    <GrokbotSvg asset={row.bot} size={42} isDark={false} uid={`list-${idx}`} />
                    <div style={{ flex: 1, minWidth: 0 }}>
                      <div style={{ display: "flex", justifyContent: "space-between" }}>
                        <span style={{ fontSize: 14, fontWeight: 700, color: p.textPrimary }}>
                          {row.title}
                        </span>
                        <span style={{ fontSize: 11, color: p.textMuted }}>{row.time}</span>
                      </div>
                      <div
                        style={{
                          fontSize: 12,
                          color: p.textSecondary,
                          marginTop: 2,
                          whiteSpace: "nowrap",
                          overflow: "hidden",
                          textOverflow: "ellipsis",
                        }}
                      >
                        {row.sub}
                      </div>
                    </div>
                  </div>
                ))}

                {/* Animated Pull-Down Touch Indicator during drag */}
                {fl < 32 && (
                  <div
                    style={{
                      position: "absolute",
                      left: "50%",
                      top: 26,
                      width: 44,
                      height: 44,
                      marginLeft: -22,
                      borderRadius: 99,
                      border: "2.5px solid #4338CA",
                      backgroundColor: "rgba(67, 56, 202, 0.2)",
                      opacity: interpolate(fl, [0, 6, 24, 32], [0, 1, 1, 0]),
                    }}
                  />
                )}
              </div>
            </PhoneFrame>
          </div>
        </AbsoluteFill>
      </AbsoluteFill>
    );
  }

  // =========================================================================
  // BAR 16 (f=338..450): LIVE BROWSER PORTRAIT TAKEOVER (LiveBrowserTakeoverSheet)
  // =========================================================================
  const fl = f - 338; // 0..112
  const textS = uiSpring(fl, 0, { damping: 17, stiffness: 220 });
  const sheetS = uiSpring(fl, 0, { damping: 16, stiffness: 210 });
  const progressPct = interpolate(fl, [4, 72], [18, 100], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const isDone = fl >= 84; // Beat 4 chime at 29.53s!
  const doneS = uiSpring(fl, 84, { damping: 14, stiffness: 260 });

  return (
    <AbsoluteFill>
      <StudioBackdrop
        globalFrame={globalFrame}
        isDark={true}
        accentGlow="rgba(43, 127, 255, 0.22)"
        glowX="66%"
        glowY="52%"
        hudTag="04 · LIVE BROWSER TAKEOVER"
        energy={0.95}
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
        <div style={{ width: 660 }}>
          <KineticHeadline
            eyebrow="LIVE BROWSER · 手机竖屏接管"
            lines={["遇人工登录", "手机随时接管"]}
            subtitle="Agent 在宿主机浏览器遇到登录或二次验证时，一键推流到手机竖屏直接点完，松手即刻续跑任务。"
            isDark={true}
            progress={textS}
            accentColor="#3B82F6"
            size={84}
          />
        </div>

        <div style={{ marginRight: 20 }}>
          <PhoneFrame
            isDark={true}
            scale={0.98 + pulse * 0.01}
            rotateY={-6}
            rotateX={2}
            showDock={false}
          >
            <div
              style={{
                position: "absolute",
                inset: 0,
                backgroundColor: "#0B0B0E",
                paddingTop: 48,
                display: "flex",
                flexDirection: "column",
                transform: `translateY(${(1 - sheetS) * 140}px)`,
              }}
            >
              {/* Browser Takeover Top Chrome */}
              <div
                style={{
                  padding: "10px 16px 12px",
                  backgroundColor: "#14151B",
                  borderBottom: "1px solid rgba(255,255,255,0.08)",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "space-between",
                }}
              >
                <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                  <span
                    style={{
                      width: 8,
                      height: 8,
                      borderRadius: 99,
                      backgroundColor: isDone ? "#34D399" : "#2B7FFF",
                    }}
                  />
                  <span style={{ fontFamily: FONT_MONO, fontSize: 12, color: "#E4E7EF" }}>
                    github.com/login/oauth
                  </span>
                </div>
                <span
                  style={{
                    fontSize: 11.5,
                    fontWeight: 700,
                    padding: "4px 10px",
                    borderRadius: 99,
                    backgroundColor: isDone ? "#10B981" : "#2B7FFF",
                    color: "#FFFFFF",
                  }}
                >
                  {isDone ? "已交回 Agent" : "实时接管中"}
                </span>
              </div>

              {/* Signature 2.5dp Muse-Blue Progress Bar (#2B7FFF from LiveBrowserTakeoverSheet.kt) */}
              <div style={{ height: 3, width: "100%", backgroundColor: "rgba(255,255,255,0.06)" }}>
                <div
                  style={{
                    height: "100%",
                    width: `${progressPct}%`,
                    backgroundColor: isDone ? "#34D399" : "#2B7FFF",
                    boxShadow: "0 0 12px #2B7FFF",
                  }}
                />
              </div>

              {/* Remote Webpage Portrait Stream Viewport */}
              <div
                style={{
                  flex: 1,
                  padding: "32px 22px",
                  display: "flex",
                  flexDirection: "column",
                  justifyContent: "center",
                  alignItems: "center",
                  backgroundColor: "#0F1117",
                  position: "relative",
                }}
              >
                <div
                  style={{
                    width: "100%",
                    borderRadius: 24,
                    backgroundColor: "#181A22",
                    border: "1px solid rgba(255,255,255,0.10)",
                    padding: "28px 22px",
                    textAlign: "center",
                  }}
                >
                  <div
                    style={{
                      width: 56,
                      height: 56,
                      borderRadius: 16,
                      backgroundColor: "rgba(43, 127, 255, 0.16)",
                      margin: "0 auto 16px",
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                    }}
                  >
                    <MiloIcon name="GLOBE" size={28} color="#3B82F6" />
                  </div>
                  <div style={{ fontSize: 18, fontWeight: 750, color: "#F4F4F7" }}>
                    远端持久化浏览器会话
                  </div>
                  <div
                    style={{
                      fontSize: 13,
                      color: "#9FA4B2",
                      marginTop: 8,
                      lineHeight: 1.5,
                      marginBottom: 24,
                    }}
                  >
                    请确认 OAuth 授权以继续发布流水线
                  </div>

                  {/* Interactive Authorize Button */}
                  <div
                    style={{
                      height: 48,
                      borderRadius: 14,
                      backgroundColor: isDone ? "#10B981" : "#2B7FFF",
                      color: "#FFFFFF",
                      fontSize: 15,
                      fontWeight: 750,
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                      gap: 8,
                      transform: `scale(${isDone ? 1 + (1 - doneS) * 0.08 : 1})`,
                      boxShadow: isDone
                        ? "0 12px 30px rgba(16,185,129,0.4)"
                        : "0 12px 30px rgba(43,127,255,0.4)",
                    }}
                  >
                    <MiloIcon name="CHECK" size={18} color="#FFFFFF" strokeWidth={2.4} />
                    <span>{isDone ? "验证通过 · 自动续跑" : "确认授权并交回 Agent"}</span>
                  </div>
                </div>

                {/* Toast Pill on completion */}
                {isDone && (
                  <div
                    style={{
                      marginTop: 22,
                      padding: "10px 18px",
                      borderRadius: 99,
                      backgroundColor: "rgba(16, 185, 129, 0.16)",
                      border: "1px solid rgba(52, 211, 153, 0.4)",
                      color: "#34D399",
                      fontSize: 13,
                      fontWeight: 650,
                      transform: `scale(${0.85 + 0.15 * doneS})`,
                      opacity: clamp01(doneS * 1.5),
                    }}
                  >
                    ✓ 会话 Cookie 已持久化 · 任务恢复执行
                  </div>
                )}
              </div>
            </div>
          </PhoneFrame>
        </div>
      </AbsoluteFill>
    </AbsoluteFill>
  );
};
