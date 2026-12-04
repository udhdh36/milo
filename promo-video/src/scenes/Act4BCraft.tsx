import React from "react";
import { AbsoluteFill, interpolate, useCurrentFrame } from "remotion";
import { BEAT_FRAMES, beatPulse, clamp01, easeInOutCubic, uiSpring } from "../beat";
import { BrandLogo, MiloIcon, MiloMascot } from "../components/MiloIcon";
import { PhoneFrame } from "../components/PhoneFrame";
import { KineticHeadline, StudioBackdrop } from "../components/StudioBackdrop";
import { FONT_MONO, FONT_SANS, OBSIDIAN, PORCELAIN, REAL_PLUGINS } from "../theme";

const ACCENT_CYCLE = ["#181920", "#4338CA", "#059669", "#D97706", "#E11D48", "#2563EB"];

/** Act 4B (Frames 1800..2250 | 0:30.00 - 0:37.50) — PEAK CRAFT & DUAL-THEME STROBE!
 *  Bar 17 (f=0..113): ★ Pull-Down Dark Plugin Vault (PanelTabView.kt) + MCP/Notion live toggles (f=56, 84)
 *  Bar 18 (f=113..225): Quiet Luxury Bento Panel + Tibo Drag-to-Dock Magnetic Snap (exact sync at f=169!)
 *  Bar 19 (f=225..338): Porcelain <-> Obsidian Half-Beat Hard Theme Flips!
 *  Bar 20 (f=338..450): Tri-Device Native Constellation (Android + macOS + Linux)
 */
export const Act4BCraft: React.FC = () => {
  const f = useCurrentFrame(); // 0..450
  const globalFrame = 1800 + f;
  const pulse = beatPulse(globalFrame, 5.5);

  // =========================================================================
  // BAR 17 (f=0..113): ★ PULL-DOWN DARK PLUGIN VAULT (PanelTabView.kt)
  // =========================================================================
  if (f < 113) {
    const p = PORCELAIN;
    const textS = uiSpring(f, 0, { damping: 17, stiffness: 220 });
    const pullT = easeInOutCubic(f / 26);
    const vaultHeight = interpolate(pullT, [0, 1], [0, 540]);

    // Live Toggle switches synced to audio clicks at Bar 17 Beat 3 (f=56) & Beat 4 (f=84)!
    const mcpOn = f >= 56;
    const notionOn = f >= 84;
    const mcpPop = f >= 56 && f < 74 ? Math.exp(-(f - 56) * 0.25) : 0;
    const notionPop = f >= 84 && f < 102 ? Math.exp(-(f - 84) * 0.25) : 0;

    return (
      <AbsoluteFill>
        <StudioBackdrop
          globalFrame={globalFrame}
          isDark={false}
          accentGlow="rgba(15, 118, 110, 0.16)"
          glowX="66%"
          glowY="44%"
          hudTag="05 · PULL-DOWN PLUGINS"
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
          <div style={{ width: 670 }}>
            <KineticHeadline
              eyebrow="PULL-DOWN VAULT · 面板下拉扩展插件"
              lines={["面板一拉到底", "插件能力热启停"]}
              subtitle="Bento 控制台顶部弹性下拉，随时切换 GitHub 连接器、Figma 解析、本地知识库与自定义 MCP 服务器。"
              isDark={false}
              progress={textS}
              accentColor="#0F766E"
              size={82}
            />

            <div
              style={{
                marginTop: 34,
                display: "flex",
                gap: 12,
                flexWrap: "wrap",
              }}
            >
              {[
                { label: "GitHub 连接器", on: true },
                { label: "MCP 服务器", on: mcpOn, highlight: mcpOn },
                { label: "Notion 同步", on: notionOn, highlight: notionOn },
                { label: "本地知识库", on: true },
              ].map((chip) => (
                <div
                  key={chip.label}
                  style={{
                    padding: "10px 18px",
                    borderRadius: 99,
                    backgroundColor: chip.on ? "#16171D" : "#FFFFFF",
                    color: chip.on ? "#FFFFFF" : p.textSecondary,
                    border: chip.highlight
                      ? "1.5px solid #34D399"
                      : "1px solid rgba(0,0,0,0.09)",
                    fontSize: 14.5,
                    fontWeight: 650,
                    display: "flex",
                    alignItems: "center",
                    gap: 8,
                    boxShadow: chip.highlight
                      ? "0 10px 26px rgba(16,185,129,0.22)"
                      : "none",
                  }}
                >
                  <span
                    style={{
                      width: 7,
                      height: 7,
                      borderRadius: 99,
                      backgroundColor: chip.on ? "#34D399" : "#9CA3AF",
                    }}
                  />
                  {chip.label}
                </div>
              ))}
            </div>
          </div>

          {/* Right Hero Phone: PanelTabView Pull-Down Reveal Dark Plugin Vault */}
          <div style={{ marginRight: 20 }}>
            <PhoneFrame
              isDark={false}
              darkStatusBar={true}
              scale={0.98 + pulse * 0.009}
              rotateY={-6}
              rotateX={2}
              activeDock="panel"
              showDock={true}
            >
              {/* Dark Obsidian Plugin Vault (#16171D) */}
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  backgroundColor: p.miniShelfBg,
                  padding: "56px 16px 24px",
                  display: "flex",
                  flexDirection: "column",
                }}
              >
                {/* Header (PanelTabView.kt:205) */}
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    marginBottom: 14,
                    padding: "0 4px",
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                    <MiloIcon name="PLUGIN" size={17} color="#34D399" />
                    <span style={{ fontSize: 15.5, fontWeight: 700, color: "#F4F4F7" }}>
                      扩展插件
                    </span>
                  </div>
                  <span style={{ fontSize: 12, color: "#A2A7B5" }}>收起</span>
                </div>

                {/* Real Plugin Extension Rows */}
                <div style={{ display: "flex", flexDirection: "column", gap: 9 }}>
                  {REAL_PLUGINS.map((pl, idx) => {
                    const isOn =
                      pl.id === "pl_mcp"
                        ? mcpOn
                        : pl.id === "pl_notion"
                        ? notionOn
                        : pl.defaultOn;
                    const justToggled =
                      (pl.id === "pl_mcp" && mcpPop > 0.02) ||
                      (pl.id === "pl_notion" && notionPop > 0.02);
                    const rowS = uiSpring(f, 12 + idx * 4, { damping: 16, stiffness: 250 });

                    return (
                      <div
                        key={pl.id}
                        style={{
                          padding: "11px 13px",
                          borderRadius: 15,
                          backgroundColor: justToggled
                            ? "rgba(52, 211, 153, 0.16)"
                            : "rgba(255, 255, 255, 0.075)",
                          border: justToggled
                            ? "1px solid rgba(52, 211, 153, 0.65)"
                            : "1px solid rgba(255, 255, 255, 0.06)",
                          display: "flex",
                          alignItems: "center",
                          justifyContent: "space-between",
                          gap: 10,
                          opacity: clamp01(rowS * 1.4),
                          transform: `translateY(${(1 - rowS) * 14}px) scale(${
                            justToggled ? 1.03 : 1
                          })`,
                        }}
                      >
                        <div style={{ minWidth: 0, flex: 1 }}>
                          <div style={{ display: "flex", alignItems: "center", gap: 7 }}>
                            <span style={{ fontSize: 13.5, fontWeight: 700, color: "#F4F4F7" }}>
                              {pl.name}
                            </span>
                            <span
                              style={{
                                fontSize: 10,
                                padding: "2px 6px",
                                borderRadius: 6,
                                backgroundColor: `${pl.color}55`,
                                color: "#E5E7EB",
                                fontWeight: 600,
                              }}
                            >
                              {pl.tag}
                            </span>
                          </div>
                          <div
                            style={{
                              fontSize: 11,
                              color: "#9FA4B2",
                              marginTop: 2,
                              whiteSpace: "nowrap",
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                            }}
                          >
                            {pl.desc}
                          </div>
                        </div>

                        {/* Crisp Toggle Switch */}
                        <div
                          style={{
                            width: 42,
                            height: 24,
                            borderRadius: 99,
                            backgroundColor: isOn ? "#10B981" : "rgba(255,255,255,0.16)",
                            padding: 3,
                            display: "flex",
                            justifyContent: isOn ? "flex-end" : "flex-start",
                            alignItems: "center",
                            flexShrink: 0,
                            boxShadow: isOn
                              ? "0 0 14px rgba(16, 185, 129, 0.55)"
                              : "none",
                          }}
                        >
                          <div
                            style={{
                              width: 18,
                              height: 18,
                              borderRadius: 99,
                              backgroundColor: "#FFFFFF",
                            }}
                          />
                        </div>
                      </div>
                    );
                  })}
                </div>
              </div>

              {/* Foreground Bento Panel Sheet Slid Down */}
              <div
                style={{
                  position: "absolute",
                  left: 0,
                  right: 0,
                  top: vaultHeight,
                  height: 868,
                  borderRadius: vaultHeight > 8 ? "28px 28px 0 0" : 0,
                  backgroundColor: p.bgPrimary,
                  boxShadow: "0 -14px 40px rgba(0,0,0,0.45)",
                  padding: "16px 18px",
                }}
              >
                <div
                  style={{
                    width: 40,
                    height: 4,
                    borderRadius: 99,
                    backgroundColor: "rgba(0,0,0,0.16)",
                    margin: "0 auto 14px",
                  }}
                />
                {/* Obsidian Quota Hero Card peeking below */}
                <div
                  style={{
                    borderRadius: 24,
                    backgroundColor: p.heroCardBg,
                    color: "#F4F4F7",
                    padding: "20px 20px",
                  }}
                >
                  <div style={{ fontSize: 12, color: "#9FA4B2" }}>本机算力额度 · 4 宿主机在线</div>
                  <div style={{ fontSize: 30, fontWeight: 800, marginTop: 6 }}>94% 可用</div>
                </div>
              </div>
            </PhoneFrame>
          </div>
        </AbsoluteFill>
      </AbsoluteFill>
    );
  }

  // =========================================================================
  // BAR 18 (f=113..225): BENTO PANEL + TIBO MAGNETIC DRAG-TO-DOCK (SNAP @ f=169)
  // =========================================================================
  if (f < 225) {
    const fl = f - 113; // 0..112
    const p = PORCELAIN;
    const textS = uiSpring(fl, 0, { damping: 17, stiffness: 220 });

    // Lift at fl=12, glide down to dock fl=18..55, SNAP at fl=56 (global 1969 = 32.8125s = exact Snap SFX!)
    const isDragging = fl >= 10 && fl < 56;
    const isSnapped = fl >= 56;
    const dragT = easeInOutCubic((fl - 14) / 40);
    const snapPulse = isSnapped ? Math.exp(-(fl - 56) * 0.16) : 0;

    // Floating tile coordinates inside the 396x848 phone screen
    const tileX = interpolate(dragT, [0, 1], [18, 250]);
    const tileY = interpolate(dragT, [0, 1], [312, 744]);
    const tileW = interpolate(dragT, [0, 1], [174, 114]);
    const tileH = interpolate(dragT, [0, 1], [132, 50]);

    return (
      <AbsoluteFill>
        <StudioBackdrop
          globalFrame={globalFrame}
          isDark={false}
          accentGlow="rgba(67, 56, 202, 0.16)"
          glowX="66%"
          glowY="56%"
          hudTag="05 · TIBO DRAG-TO-DOCK"
          energy={0.96}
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
              eyebrow="C++20 JNI SPRING ENGINE"
              lines={["Tibo 拖拽钉选", "一拉吸合 Dock"]}
              subtitle="长按任意高频项目或功能卡片拖入底部液态玻璃悬浮栏，原生 C++20 物理弹簧阻尼，清脆磁吸回弹。"
              isDark={false}
              progress={textS}
              accentColor="#4338CA"
              size={84}
            />

            <div
              style={{
                marginTop: 34,
                display: "inline-flex",
                alignItems: "center",
                gap: 12,
                padding: "13px 22px",
                borderRadius: 18,
                backgroundColor: isSnapped ? "#4338CA" : "#FFFFFF",
                color: isSnapped ? "#FFFFFF" : p.textPrimary,
                border: "1px solid rgba(0,0,0,0.08)",
                fontSize: 16,
                fontWeight: 700,
                transform: `scale(${1 + snapPulse * 0.08})`,
                boxShadow: isSnapped
                  ? "0 16px 40px rgba(67, 56, 202, 0.35)"
                  : "0 8px 24px rgba(0,0,0,0.06)",
              }}
            >
              <MiloIcon name="PIN" size={18} color={isSnapped ? "#FFFFFF" : "#4338CA"} />
              <span>{isSnapped ? "已钉选「项目」到底部 Dock！" : "长按 Bento 卡片拖拽到底部…"}</span>
            </div>
          </div>

          <div style={{ marginRight: 20 }}>
            <PhoneFrame
              isDark={false}
              scale={0.98 + pulse * 0.01}
              rotateY={-6}
              rotateX={2}
              activeDock="panel"
              showDock={true}
              dockHoverSlot={isDragging && dragT > 0.35}
              dockPinnedVisible={isSnapped}
              dockPinnedPulse={snapPulse}
            >
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  backgroundColor: p.bgPrimary,
                  padding: "56px 18px 94px",
                  display: "flex",
                  flexDirection: "column",
                  gap: 14,
                }}
              >
                {/* Pull Grip Hint */}
                <div
                  style={{
                    textAlign: "center",
                    fontSize: 11,
                    color: p.textMuted,
                    display: "flex",
                    flexDirection: "column",
                    alignItems: "center",
                    gap: 4,
                  }}
                >
                  <div style={{ width: 34, height: 3.5, borderRadius: 99, backgroundColor: "rgba(0,0,0,0.14)" }} />
                  <span>下拉打开插件库</span>
                </div>

                {/* Obsidian Quota Hero Card (#141418 verbatim) */}
                <div
                  style={{
                    borderRadius: 24,
                    backgroundColor: p.heroCardBg,
                    color: "#F4F4F7",
                    padding: "20px 20px",
                    boxShadow: "0 16px 36px rgba(15,18,30,0.18)",
                  }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                    <span style={{ fontSize: 12, color: "#9FA4B2" }}>算力额度总览</span>
                    <span
                      style={{
                        fontFamily: FONT_MONO,
                        fontSize: 11,
                        padding: "3px 8px",
                        borderRadius: 99,
                        backgroundColor: "rgba(52,211,153,0.16)",
                        color: "#34D399",
                      }}
                    >
                      4 HOSTS LIVE
                    </span>
                  </div>
                  <div style={{ fontSize: 34, fontWeight: 800, marginTop: 8, letterSpacing: "-0.03em" }}>
                    94.2%
                  </div>
                  <div
                    style={{
                      marginTop: 12,
                      height: 6,
                      borderRadius: 99,
                      backgroundColor: "rgba(255,255,255,0.12)",
                      overflow: "hidden",
                    }}
                  >
                    <div style={{ width: "94%", height: "100%", borderRadius: 99, backgroundColor: "#E4E7EF" }} />
                  </div>
                </div>

                {/* 2x2 Bento Pinnable Tiles */}
                <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 12 }}>
                  {[
                    { id: "projects", title: "项目中心", sub: "12 个活跃仓库", icon: "FOLDER", color: "#4338CA" },
                    { id: "chief", title: "幕僚长总控", sub: "3 个并行工单", icon: "SPARKLE", color: "#141519" },
                    { id: "schedule", title: "定时任务", sub: "每日 08:30 巡检", icon: "CLOCK", color: "#0F766E" },
                    { id: "studio", title: "小程序工坊", sub: "8 个内置工具", icon: "MINI_PROGRAM", color: "#BE185D" },
                  ].map((tile) => {
                    const lifted = tile.id === "projects" && isDragging;
                    return (
                      <div
                        key={tile.id}
                        style={{
                          height: 132,
                          borderRadius: 22,
                          backgroundColor: lifted ? "rgba(67, 56, 202, 0.06)" : "#FFFFFF",
                          border: lifted
                            ? "1.5px dashed rgba(67, 56, 202, 0.4)"
                            : `1px solid ${p.border}`,
                          padding: 16,
                          display: "flex",
                          flexDirection: "column",
                          justifyContent: "space-between",
                          opacity: lifted ? 0.45 : 1,
                        }}
                      >
                        <div
                          style={{
                            width: 38,
                            height: 38,
                            borderRadius: 12,
                            backgroundColor: `${tile.color}16`,
                            display: "flex",
                            alignItems: "center",
                            justifyContent: "center",
                          }}
                        >
                          <MiloIcon name={tile.icon} size={19} color={tile.color} />
                        </div>
                        <div>
                          <div style={{ fontSize: 15, fontWeight: 750, color: p.textPrimary }}>
                            {tile.title}
                          </div>
                          <div style={{ fontSize: 11.5, color: p.textMuted, marginTop: 2 }}>
                            {tile.sub}
                          </div>
                        </div>
                      </div>
                    );
                  })}
                </div>

                {/* Extra Bottom Bento Card */}
                <div
                  style={{
                    borderRadius: 20,
                    backgroundColor: "#FFFFFF",
                    border: `1px solid ${p.border}`,
                    padding: "14px 16px",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                    <MiloIcon name="DEVICES" size={18} color={p.textPrimary} />
                    <span style={{ fontSize: 14, fontWeight: 700, color: p.textPrimary }}>
                      多宿主机与零知识中继
                    </span>
                  </div>
                  <MiloIcon name="CHEVRON_RIGHT" size={16} color={p.textMuted} />
                </div>
              </div>

              {/* Floating Dragged Tibo Tile gliding into the Bottom Dock! */}
              {isDragging && (
                <div
                  style={{
                    position: "absolute",
                    left: tileX,
                    top: tileY,
                    width: tileW,
                    height: tileH,
                    borderRadius: interpolate(dragT, [0, 1], [22, 24]),
                    backgroundColor: "#4338CA",
                    color: "#FFFFFF",
                    boxShadow: "0 24px 48px rgba(67, 56, 202, 0.45)",
                    padding: dragT > 0.65 ? "0 12px" : 16,
                    display: "flex",
                    flexDirection: dragT > 0.65 ? "row" : "column",
                    alignItems: dragT > 0.65 ? "center" : "flex-start",
                    justifyContent: dragT > 0.65 ? "center" : "space-between",
                    gap: 6,
                    transform: `scale(${1.07 - dragT * 0.05}) rotate(${Math.sin(dragT * Math.PI) * 5}deg)`,
                    zIndex: 38,
                  }}
                >
                  <MiloIcon name="FOLDER" size={dragT > 0.65 ? 16 : 22} color="#FFFFFF" />
                  <div style={{ fontSize: dragT > 0.65 ? 13 : 15, fontWeight: 750 }}>
                    {dragT > 0.65 ? "项目" : "项目中心"}
                  </div>
                </div>
              )}
            </PhoneFrame>
          </div>
        </AbsoluteFill>
      </AbsoluteFill>
    );
  }

  // =========================================================================
  // BAR 19 (f=225..338): PORCELAIN <-> OBSIDIAN HALF-BEAT HARD THEME FLIPS!
  // =========================================================================
  if (f < 338) {
    const fl = f - 225;
    const flipIdx = Math.floor(fl / (BEAT_FRAMES / 2)); // flips every 14.06 frames = exact half-beat!
    const isDark = flipIdx % 2 === 1;
    const p = isDark ? OBSIDIAN : PORCELAIN;
    const accent = ACCENT_CYCLE[flipIdx % ACCENT_CYCLE.length];
    const flipPop = Math.exp(-((fl % (BEAT_FRAMES / 2)) / (BEAT_FRAMES / 2)) * 4.5);

    return (
      <AbsoluteFill>
        <StudioBackdrop
          globalFrame={globalFrame}
          isDark={isDark}
          accentGlow={`${accent}35`}
          glowX="66%"
          glowY="50%"
          hudTag={isDark ? "OBSIDIAN · DARK" : "PORCELAIN · LIGHT"}
          energy={1.0}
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
            <div
              style={{
                display: "inline-flex",
                alignItems: "center",
                gap: 8,
                padding: "8px 16px",
                borderRadius: 99,
                backgroundColor: isDark ? "rgba(255,255,255,0.08)" : "#FFFFFF",
                border: `1px solid ${p.borderStrong}`,
                fontFamily: FONT_MONO,
                fontSize: 13.5,
                fontWeight: 700,
                color: isDark ? "#F4F4F7" : "#0D0D0F",
                marginBottom: 24,
              }}
            >
              <MiloIcon name="THEME_TOGGLE" size={16} color={isDark ? "#F4F4F7" : "#0D0D0F"} />
              <span>{isDark ? "OBSIDIAN #0B0B0E" : "PORCELAIN #F5F5F7"}</span>
            </div>

            <div
              style={{
                fontSize: 94,
                fontWeight: 800,
                lineHeight: 1.04,
                letterSpacing: "-0.04em",
                color: p.textPrimary,
                transform: `scale(${1 + flipPop * 0.025})`,
                transformOrigin: "left center",
              }}
            >
              {isDark ? "曜黑 Obsidian" : "瓷白 Porcelain"}
            </div>
            <div
              style={{
                marginTop: 16,
                fontSize: 28,
                fontWeight: 600,
                color: p.textSecondary,
              }}
            >
              静奢双主题 · 零帧闪切 · 多色强调定制
            </div>

            {/* Theme Accent Swatch Row */}
            <div style={{ marginTop: 36, display: "flex", gap: 14, alignItems: "center" }}>
              {ACCENT_CYCLE.map((c, idx) => {
                const selected = idx === flipIdx % ACCENT_CYCLE.length;
                return (
                  <div
                    key={c}
                    style={{
                      width: selected ? 42 : 30,
                      height: selected ? 42 : 30,
                      borderRadius: 99,
                      backgroundColor: c,
                      border: selected
                        ? `3px solid ${isDark ? "#FFFFFF" : "#0D0D0F"}`
                        : "2px solid rgba(128,128,128,0.25)",
                      boxShadow: selected ? `0 0 24px ${c}88` : "none",
                    }}
                  />
                );
              })}
            </div>
          </div>

          {/* Zero-Pixel-Shift Exact Same Screen Flipping Light <-> Dark! */}
          <div style={{ marginRight: 20 }}>
            <PhoneFrame
              isDark={isDark}
              scale={0.99 + flipPop * 0.02}
              rotateY={isDark ? -4 : -8}
              rotateX={2}
              activeDock="chat"
              showDock={true}
            >
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  backgroundColor: p.bgChat,
                  padding: "56px 18px 92px",
                  display: "flex",
                  flexDirection: "column",
                  gap: 14,
                }}
              >
                <div
                  style={{
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    paddingBottom: 12,
                    borderBottom: `1px solid ${p.border}`,
                    color: p.textPrimary,
                  }}
                >
                  <MiloIcon name="SIDEBAR" size={20} color={p.textPrimary} />
                  <span style={{ fontSize: 14.5, fontWeight: 700 }}>Milo · Claude Opus</span>
                  <MiloIcon name="THEME_TOGGLE" size={19} color={p.textPrimary} />
                </div>

                {/* User Bubble with Dynamic Theme Accent! */}
                <div
                  style={{
                    alignSelf: "flex-end",
                    backgroundColor: isDark && accent === "#181920" ? "#282A36" : accent,
                    color: "#FFFFFF",
                    padding: "12px 16px",
                    borderRadius: "20px 20px 6px 20px",
                    fontSize: 14,
                    fontWeight: 600,
                  }}
                >
                  生成双端零色差设计规范并同步验证
                </div>

                <div
                  style={{
                    borderRadius: 18,
                    backgroundColor: p.bgSurface,
                    border: `1px solid ${p.border}`,
                    padding: 15,
                    color: p.textPrimary,
                    fontSize: 13.5,
                    lineHeight: 1.55,
                  }}
                >
                  <div style={{ fontWeight: 750, marginBottom: 6 }}>
                    双主题令牌已全量对齐
                  </div>
                  <div style={{ color: p.textSecondary }}>
                    Porcelain 瓷白与 Obsidian 曜黑均通过高对比排版门禁，代码块常驻深色高可读衬底。
                  </div>
                </div>

                <div
                  style={{
                    borderRadius: 16,
                    backgroundColor: p.codeBg,
                    color: p.codeText,
                    padding: 14,
                    fontFamily: FONT_MONO,
                    fontSize: 11.5,
                    lineHeight: 1.6,
                  }}
                >
                  <span style={{ color: "#34D399" }}>theme</span>: {isDark ? "ObsidianDark" : "PorcelainLight"}
                  <br />
                  <span style={{ color: "#818CF8" }}>accent</span>: &quot;{accent}&quot;
                  <br />
                  <span style={{ color: "#FBBF24" }}>fps</span>: 120Hz Native C++20
                </div>

                <div style={{ flex: 1 }} />

                <div
                  style={{
                    borderRadius: 24,
                    backgroundColor: p.composerBg,
                    border: `1px solid ${p.borderStrong}`,
                    padding: "12px 14px",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    color: p.textMuted,
                    fontSize: 13,
                  }}
                >
                  <span>输入指令…</span>
                  <div
                    style={{
                      width: 32,
                      height: 32,
                      borderRadius: 99,
                      backgroundColor: isDark && accent === "#181920" ? "#E4E7EF" : accent,
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                    }}
                  >
                    <MiloIcon
                      name="SEND_UP"
                      size={16}
                      color={isDark && accent === "#181920" ? "#0D0D0F" : "#FFFFFF"}
                    />
                  </div>
                </div>
              </div>
            </PhoneFrame>
          </div>
        </AbsoluteFill>
      </AbsoluteFill>
    );
  }

  // =========================================================================
  // BAR 20 (f=338..450): TRI-DEVICE NATIVE CONSTELLATION (Android + macOS + Linux)
  // =========================================================================
  const fl = f - 338;
  const constellationS = uiSpring(fl, 0, { damping: 16, stiffness: 180 });
  const dashOffset = -(fl * 3.5);

  return (
    <AbsoluteFill>
      <StudioBackdrop
        globalFrame={globalFrame}
        isDark={true}
        accentGlow="rgba(52, 211, 153, 0.16)"
        glowX="50%"
        glowY="56%"
        hudTag="05 · TRI-PLATFORM SYNC"
        energy={0.92}
      />

      <AbsoluteFill
        style={{
          display: "flex",
          flexDirection: "column",
          alignItems: "center",
          justifyContent: "center",
          paddingTop: 34,
        }}
      >
        <div
          style={{
            marginBottom: 42,
            textAlign: "center",
            transform: `translateY(${(1 - constellationS) * 28}px)`,
            opacity: clamp01(constellationS * 1.4),
          }}
        >
          <div
            style={{
              fontFamily: FONT_MONO,
              fontSize: 13.5,
              letterSpacing: "0.14em",
              color: "#34D399",
              marginBottom: 10,
            }}
          >
            GO DAEMON (MILOD) · NOISE_NK-V2 REALTIME SYNC
          </div>
          <div
            style={{
              fontSize: 68,
              fontWeight: 800,
              letterSpacing: "-0.038em",
              color: "#FFFFFF",
            }}
          >
            全端原生 · 一处对话 · 四端同频
          </div>
        </div>

        {/* Tri-Device Stage */}
        <div
          style={{
            position: "relative",
            width: 1580,
            height: 580,
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
          }}
        >
          {/* Animated Encrypted Sync Arcs SVG */}
          <svg
            width="1580"
            height="580"
            viewBox="0 0 1580 580"
            style={{ position: "absolute", inset: 0, pointerEvents: "none" }}
          >
            <path
              d="M 480 290 C 600 220, 680 220, 790 290"
              fill="none"
              stroke="#34D399"
              strokeWidth="2.5"
              strokeDasharray="10 8"
              strokeDashoffset={dashOffset}
              opacity={0.75}
            />
            <path
              d="M 1100 290 C 980 220, 900 220, 790 290"
              fill="none"
              stroke="#818CF8"
              strokeWidth="2.5"
              strokeDasharray="10 8"
              strokeDashoffset={dashOffset}
              opacity={0.75}
            />
          </svg>

          {/* Left: macOS SwiftUI Desktop Window */}
          <div
            style={{
              width: 470,
              height: 330,
              borderRadius: 22,
              backgroundColor: "#14151B",
              border: "1px solid rgba(255,255,255,0.14)",
              boxShadow: "0 30px 80px rgba(0,0,0,0.65)",
              padding: 20,
              display: "flex",
              flexDirection: "column",
              transform: `translateX(${(1 - constellationS) * -80}px) perspective(1200px) rotateY(10deg)`,
              opacity: clamp01(constellationS * 1.4),
            }}
          >
            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", marginBottom: 18 }}>
              <div style={{ display: "flex", gap: 7 }}>
                <span style={{ width: 11, height: 11, borderRadius: 99, backgroundColor: "#FF5F56" }} />
                <span style={{ width: 11, height: 11, borderRadius: 99, backgroundColor: "#FFBD2E" }} />
                <span style={{ width: 11, height: 11, borderRadius: 99, backgroundColor: "#27C93F" }} />
              </div>
              <div style={{ display: "flex", alignItems: "center", gap: 7, fontSize: 13, fontWeight: 700, color: "#E4E7EF" }}>
                <BrandLogo brand="apple" size={14} color="#E4E7EF" />
                <span>macOS · Swift 6 + SwiftUI</span>
              </div>
            </div>
            <div style={{ flex: 1, display: "grid", gridTemplateColumns: "110px 1fr", gap: 12 }}>
              <div style={{ borderRadius: 14, backgroundColor: "rgba(255,255,255,0.04)", padding: 10, display: "flex", flexDirection: "column", gap: 8 }}>
                {["主对话", "幕僚长", "项目", "插件"].map((t, i) => (
                  <div key={t} style={{ fontSize: 11.5, padding: "6px 8px", borderRadius: 8, backgroundColor: i === 0 ? "rgba(255,255,255,0.12)" : "transparent", color: i === 0 ? "#FFF" : "#8E93A2" }}>
                    {t}
                  </div>
                ))}
              </div>
              <div style={{ borderRadius: 14, backgroundColor: "#0E0F14", padding: 14, fontFamily: FONT_MONO, fontSize: 11, color: "#A2A7B5", lineHeight: 1.7 }}>
                <div style={{ color: "#34D399" }}>● milod :8787 synced</div>
                <div>seq #4092 · 6ms LAN</div>
                <div style={{ marginTop: 12, padding: 10, borderRadius: 10, backgroundColor: "rgba(255,255,255,0.05)", color: "#E4E7EF" }}>
                  CMiloNative C++20 Ready
                </div>
              </div>
            </div>
          </div>

          {/* Center Hero: Android Phone */}
          <div
            style={{
              zIndex: 10,
              transform: `scale(${0.66 + pulse * 0.012})`,
              marginTop: 10,
            }}
          >
            <PhoneFrame isDark={true} showDock={true} activeDock="chat">
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  backgroundColor: "#0E0F14",
                  display: "flex",
                  flexDirection: "column",
                  alignItems: "center",
                  justifyContent: "center",
                  padding: 28,
                  textAlign: "center",
                }}
              >
                <MiloMascot size={120} uid="tri-android" />
                <div style={{ fontSize: 28, fontWeight: 800, color: "#FFFFFF", marginTop: 22 }}>
                  Android 原生
                </div>
                <div style={{ fontFamily: FONT_MONO, fontSize: 14, color: "#34D399", marginTop: 8 }}>
                  Kotlin + C++20 JNI
                </div>
                <div
                  style={{
                    marginTop: 26,
                    width: "100%",
                    padding: "14px 18px",
                    borderRadius: 18,
                    backgroundColor: "rgba(255,255,255,0.06)",
                    border: "1px solid rgba(52,211,153,0.35)",
                    fontFamily: FONT_MONO,
                    fontSize: 13,
                    color: "#E4E7EF",
                  }}
                >
                  E2EE 实时增量同步 · 0 丢包
                </div>
              </div>
            </PhoneFrame>
          </div>

          {/* Right: Linux Rust + GTK4 Desktop Window */}
          <div
            style={{
              width: 470,
              height: 330,
              borderRadius: 22,
              backgroundColor: "#14151B",
              border: "1px solid rgba(255,255,255,0.14)",
              boxShadow: "0 30px 80px rgba(0,0,0,0.65)",
              padding: 20,
              display: "flex",
              flexDirection: "column",
              transform: `translateX(${(1 - constellationS) * 80}px) perspective(1200px) rotateY(-10deg)`,
              opacity: clamp01(constellationS * 1.4),
            }}
          >
            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", marginBottom: 18 }}>
              <div style={{ display: "flex", alignItems: "center", gap: 7, fontSize: 13, fontWeight: 700, color: "#E4E7EF" }}>
                <BrandLogo brand="linux" size={16} color="#818CF8" />
                <span>Linux · Rust + GTK 4 Vulkan</span>
              </div>
              <span style={{ fontFamily: FONT_MONO, fontSize: 11, color: "#818CF8" }}>Wayland</span>
            </div>
            <div style={{ flex: 1, borderRadius: 14, backgroundColor: "#0E0F14", padding: 16, fontFamily: FONT_MONO, fontSize: 11.5, color: "#A2A7B5", lineHeight: 1.8 }}>
              <div style={{ color: "#818CF8" }}>● systemd user service active</div>
              <div>Relay: Zero-Knowledge E2EE</div>
              <div>Noise_NK-v2 · ChaCha20-Poly1305</div>
              <div style={{ marginTop: 14, padding: 10, borderRadius: 10, backgroundColor: "rgba(129,140,248,0.12)", color: "#E4E7EF" }}>
                GPU Worker · Ollama + Claude CLI
              </div>
            </div>
          </div>
        </div>
      </AbsoluteFill>
    </AbsoluteFill>
  );
};
