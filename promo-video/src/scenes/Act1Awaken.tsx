import React from "react";
import { AbsoluteFill, interpolate, useCurrentFrame } from "remotion";
import { BEAT_FRAMES, beatPulse, clamp01, easeOutCubic, uiSpring } from "../beat";
import { BrandLogo, MiloIcon, MiloMascot } from "../components/MiloIcon";
import { PhoneFrame } from "../components/PhoneFrame";
import { KineticHeadline, StudioBackdrop } from "../components/StudioBackdrop";
import { FONT_MONO, FONT_SANS, OBSIDIAN, PORCELAIN } from "../theme";

/** Act 1 (Frames 0..450 | 0:00.00 - 0:07.50)
 *  Bar 1-2: Obsidian mascot twin-capsule eyes wake & blink (exact sync at f=169)
 *  Bar 3-4: 3D Phone sweeps in -> Porcelain QR Pair -> Noise_NK-v2 E2EE Lock (exact sync at f=338)
 */
export const Act1Awaken: React.FC = () => {
  const f = useCurrentFrame(); // 0..450
  const isPhase2 = f >= 225; // Bar 3 starts at frame 225 (3.750s)

  // --- Phase 1: Obsidian Wakeup (0..225) ---
  const eyesOpacity = interpolate(f, [8, 42], [0, 1], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const bodyReveal = uiSpring(f, 118, { damping: 20, stiffness: 150 });
  // Crisp blink centered on frame 169 (2.8125s - exact mascot blink chime!)
  const blinkDist = Math.abs(f - 171);
  const eyeScaleY = blinkDist < 6 ? interpolate(blinkDist, [0, 6], [0.1, 1]) : 1;
  const heartbeat = beatPulse(f, 3.8, 0.5); // half-note slow pulse
  const title1Spring = uiSpring(f, 128, { damping: 18, stiffness: 190 });
  const phase1Exit = interpolate(f, [212, 225], [1, 0], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });

  // --- Phase 2: Porcelain Phone + QR E2EE Pair (225..450) ---
  const f2 = Math.max(0, f - 225);
  const phoneEnter = uiSpring(f2, 0, { damping: 17, stiffness: 155 });
  const text2Spring = uiSpring(f2, 10, { damping: 18, stiffness: 200 });
  const isLocked = f >= 338; // Bar 4 Beat 1 = 5.625s (exact E2EE lock chime!)
  const lockSpring = uiSpring(f, 338, { damping: 15, stiffness: 240 });
  const pulse2 = beatPulse(f, 5.2);

  // Laser scan sweep before lock
  const scanProgress = (f2 % 56) / 56;
  const scanY = 20 + Math.sin(scanProgress * Math.PI) * 165;

  const hosts = [
    {
      name: "MacBook Pro · M4 Max",
      os: "apple" as const,
      route: "LAN 直连 · Noise_NK-v2",
      latency: "6ms",
      engines: "Claude · Codex · Gemini",
    },
    {
      name: "Ubuntu GPU · RTX 4090",
      os: "linux" as const,
      route: "Tailscale · E2EE 钉扎",
      latency: "11ms",
      engines: "Ollama · Claude CLI",
    },
  ];

  if (!isPhase2) {
    return (
      <AbsoluteFill>
        <StudioBackdrop
          globalFrame={f}
          isDark={true}
          accentGlow="rgba(228, 231, 239, 0.12)"
          glowX="50%"
          glowY="46%"
          hudTag="01 · WAKE"
          energy={0.25}
          showGrid={true}
        />

        <AbsoluteFill
          style={{
            display: "flex",
            flexDirection: "column",
            alignItems: "center",
            justifyContent: "center",
            opacity: phase1Exit,
            transform: `scale(${0.96 + 0.04 * phase1Exit})`,
          }}
        >
          {/* Ambient halo behind mascot */}
          <div
            style={{
              position: "relative",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              marginBottom: 42,
              opacity: eyesOpacity,
              transform: `scale(${1 + heartbeat * 0.032})`,
            }}
          >
            <div
              style={{
                position: "absolute",
                width: 300,
                height: 300,
                borderRadius: 999,
                background:
                  "radial-gradient(circle, rgba(255,255,255,0.14) 0%, transparent 70%)",
                opacity: 0.45 + heartbeat * 0.45,
              }}
            />
            <div
              style={{
                width: 210,
                height: 210,
                borderRadius: 54,
                backgroundColor: `rgba(22, 22, 28, ${bodyReveal * 0.9})`,
                border: `1px solid rgba(255,255,255,${bodyReveal * 0.14})`,
                boxShadow:
                  bodyReveal > 0.1
                    ? `0 30px 90px rgba(0,0,0,0.75), inset 0 1px 0 rgba(255,255,255,${0.2 * bodyReveal})`
                    : "none",
                display: "flex",
                alignItems: "center",
                justifyContent: "center",
              }}
            >
              <MiloMascot
                size={152}
                bodyOpacity={bodyReveal}
                eyeScaleY={eyeScaleY}
                eyeGlow={0.45 + heartbeat * 0.55}
                uid="act1-mascot"
              />
            </div>
          </div>

          <KineticHeadline
            eyebrow="MILO · ANDROID NATIVE"
            lines={["把整台电脑的 AI", "装进口袋"]}
            isDark={true}
            progress={title1Spring}
            align="center"
            size={80}
          />
        </AbsoluteFill>
      </AbsoluteFill>
    );
  }

  // Phase 2: Porcelain Studio + 3D Phone QR E2EE Pair
  const p = PORCELAIN;
  return (
    <AbsoluteFill>
      <StudioBackdrop
        globalFrame={f}
        isDark={false}
        accentGlow={isLocked ? "rgba(16, 185, 129, 0.15)" : "rgba(24, 25, 32, 0.07)"}
        glowX="66%"
        glowY="50%"
        hudTag="01 · E2EE PAIR"
        energy={0.48}
      />

      {/* Widescreen 16:9 Editorial Split Stage */}
      <AbsoluteFill
        style={{
          display: "flex",
          flexDirection: "row",
          alignItems: "center",
          justifyContent: "space-between",
          padding: "0 110px 0 120px",
        }}
      >
        {/* Left Copy + Floating Connected Host Cards */}
        <div style={{ width: 690, zIndex: 10 }}>
          <KineticHeadline
            eyebrow={isLocked ? "NOISE_NK-V2 · X25519 VERIFIED" : "01 · ZERO-TRUST PAIRING"}
            lines={["一扫直连", "端到端加密"]}
            subtitle="扫码秒连本机 Mac / Linux 算力，10 分钟过期签名令牌 + 公钥钉扎，局域网与公网中继全程密文透传。"
            isDark={false}
            progress={text2Spring}
            accentColor={isLocked ? "#059669" : undefined}
            size={84}
          />

          {/* Pop-out Connected Host Pills on Lock */}
          <div
            style={{
              marginTop: 38,
              display: "flex",
              flexDirection: "column",
              gap: 14,
            }}
          >
            {hosts.map((host, idx) => {
              const hs = uiSpring(f, 342 + idx * 14, { damping: 16, stiffness: 220 });
              return (
                <div
                  key={host.name}
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    padding: "16px 22px",
                    borderRadius: 20,
                    backgroundColor: "#FFFFFF",
                    border: "1px solid rgba(0,0,0,0.08)",
                    boxShadow: "0 12px 32px rgba(15,18,30,0.07)",
                    opacity: hs,
                    transform: `translateX(${(1 - hs) * -42}px) scale(${0.95 + 0.05 * hs})`,
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 15 }}>
                    <div
                      style={{
                        width: 44,
                        height: 44,
                        borderRadius: 13,
                        backgroundColor: "#141519",
                        color: "#FFFFFF",
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "center",
                      }}
                    >
                      <BrandLogo brand={host.os} size={22} color="#FFFFFF" />
                    </div>
                    <div>
                      <div
                        style={{
                          fontSize: 17,
                          fontWeight: 700,
                          color: p.textPrimary,
                          fontFamily: FONT_SANS,
                        }}
                      >
                        {host.name}
                      </div>
                      <div
                        style={{
                          fontSize: 13,
                          color: p.textSecondary,
                          marginTop: 2,
                          fontFamily: FONT_MONO,
                        }}
                      >
                        {host.route} · {host.engines}
                      </div>
                    </div>
                  </div>
                  <div
                    style={{
                      display: "flex",
                      alignItems: "center",
                      gap: 7,
                      padding: "6px 12px",
                      borderRadius: 99,
                      backgroundColor: "rgba(16, 185, 129, 0.12)",
                      color: "#059669",
                      fontFamily: FONT_MONO,
                      fontSize: 13,
                      fontWeight: 700,
                    }}
                  >
                    <span
                      style={{
                        width: 7,
                        height: 7,
                        borderRadius: 99,
                        backgroundColor: "#10B981",
                      }}
                    />
                    {host.latency}
                  </div>
                </div>
              );
            })}
          </div>
        </div>

        {/* Right Hero Flagship Phone */}
        <div style={{ position: "relative", marginRight: 20 }}>
          <PhoneFrame
            isDark={false}
            darkStatusBar={!isLocked}
            scale={0.96 + pulse2 * 0.008}
            rotateY={interpolate(phoneEnter, [0, 1], [-24, -8])}
            rotateX={interpolate(phoneEnter, [0, 1], [8, 2])}
            translateX={interpolate(phoneEnter, [0, 1], [180, 0])}
            glareX={22 + (f2 / 225) * 45}
            showDock={isLocked}
            activeDock="chat"
          >
            {!isLocked ? (
              /* Authentic Dark QR Scanner Viewfinder (QrScannerActivity.kt) */
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  background:
                    "radial-gradient(circle at 50% 42%, #1D202A 0%, #0D0E13 78%)",
                  display: "flex",
                  flexDirection: "column",
                  alignItems: "center",
                  justifyContent: "center",
                  padding: 32,
                  color: "#FFFFFF",
                }}
              >
                <div
                  style={{
                    fontFamily: FONT_MONO,
                    fontSize: 11.5,
                    letterSpacing: "0.14em",
                    color: "#34D399",
                    marginBottom: 14,
                  }}
                >
                  MILO SECURE OFFER TOKEN
                </div>
                <div style={{ fontSize: 22, fontWeight: 700, marginBottom: 32 }}>
                  扫描桌面端配对码
                </div>

                {/* Scanner Frame + Stylized QR Grid */}
                <div
                  style={{
                    width: 224,
                    height: 224,
                    borderRadius: 28,
                    position: "relative",
                    backgroundColor: "rgba(255,255,255,0.04)",
                    border: "1.5px solid rgba(255,255,255,0.16)",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                    overflow: "hidden",
                  }}
                >
                  {/* Stylized crisp QR Matrix */}
                  <div
                    style={{
                      width: 156,
                      height: 156,
                      borderRadius: 16,
                      backgroundColor: "#FFFFFF",
                      padding: 14,
                      display: "grid",
                      gridTemplateColumns: "repeat(7, 1fr)",
                      gap: 4,
                    }}
                  >
                    {[
                      1, 1, 1, 0, 1, 1, 1,
                      1, 0, 1, 1, 1, 0, 1,
                      1, 1, 1, 0, 1, 1, 1,
                      0, 1, 0, 1, 0, 1, 0,
                      1, 1, 1, 1, 0, 1, 1,
                      1, 0, 1, 0, 1, 0, 1,
                      1, 1, 1, 0, 1, 1, 0,
                    ].map((bit, i) => (
                      <div
                        key={i}
                        style={{
                          borderRadius: 2.5,
                          backgroundColor: bit ? "#111216" : "transparent",
                        }}
                      />
                    ))}
                  </div>

                  {/* Animated Emerald Scan Laser */}
                  <div
                    style={{
                      position: "absolute",
                      left: 14,
                      right: 14,
                      top: scanY,
                      height: 3,
                      borderRadius: 99,
                      background:
                        "linear-gradient(90deg, transparent, #34D399, #A7F3D0, #34D399, transparent)",
                      boxShadow: "0 0 18px 4px rgba(52, 211, 153, 0.75)",
                    }}
                  />
                </div>

                <div
                  style={{
                    marginTop: 28,
                    padding: "8px 16px",
                    borderRadius: 99,
                    backgroundColor: "rgba(255,255,255,0.08)",
                    fontFamily: FONT_MONO,
                    fontSize: 11.5,
                    color: "rgba(255,255,255,0.72)",
                  }}
                >
                  X25519 · ChaCha20-Poly1305
                </div>
              </div>
            ) : (
              /* E2EE Locked Success State in Porcelain */
              <div
                style={{
                  position: "absolute",
                  inset: 0,
                  backgroundColor: p.bgPrimary,
                  padding: "64px 22px 96px",
                  display: "flex",
                  flexDirection: "column",
                  alignItems: "center",
                }}
              >
                {/* Top App Header */}
                <div
                  style={{
                    width: "100%",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    marginBottom: 42,
                  }}
                >
                  <MiloIcon name="SIDEBAR" size={20} color={p.textPrimary} />
                  <div
                    style={{
                      padding: "6px 14px",
                      borderRadius: 99,
                      backgroundColor: "#FFFFFF",
                      border: "1px solid rgba(0,0,0,0.08)",
                      fontSize: 13,
                      fontWeight: 650,
                      color: p.textPrimary,
                      display: "flex",
                      alignItems: "center",
                      gap: 7,
                    }}
                  >
                    <span
                      style={{
                        width: 7,
                        height: 7,
                        borderRadius: 99,
                        backgroundColor: "#10B981",
                      }}
                    />
                    MacBook Pro · M4 Max
                  </div>
                  <MiloIcon name="NEW_CHAT" size={20} color={p.textPrimary} />
                </div>

                {/* Gleaming E2EE Verified Card */}
                <div
                  style={{
                    width: "100%",
                    borderRadius: 28,
                    backgroundColor: "#FFFFFF",
                    border: "1px solid rgba(16, 185, 129, 0.25)",
                    boxShadow: "0 20px 50px rgba(16, 185, 129, 0.12)",
                    padding: "36px 24px",
                    display: "flex",
                    flexDirection: "column",
                    alignItems: "center",
                    textAlign: "center",
                    transform: `scale(${0.84 + 0.16 * lockSpring})`,
                    opacity: clamp01(lockSpring * 1.4),
                  }}
                >
                  <div
                    style={{
                      width: 76,
                      height: 76,
                      borderRadius: 24,
                      background:
                        "linear-gradient(135deg, #10B981 0%, #059669 100%)",
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                      boxShadow: "0 14px 32px rgba(16, 185, 129, 0.36)",
                      marginBottom: 20,
                    }}
                  >
                    <MiloIcon name="LOCK" size={34} color="#FFFFFF" strokeWidth={2.2} />
                  </div>

                  <div
                    style={{
                      fontSize: 22,
                      fontWeight: 750,
                      color: p.textPrimary,
                      marginBottom: 8,
                    }}
                  >
                    端到端加密已锁定
                  </div>
                  <div
                    style={{
                      fontSize: 13.5,
                      color: p.textSecondary,
                      lineHeight: 1.5,
                      marginBottom: 22,
                    }}
                  >
                    宿主机公钥已钉扎 · 64 包防重放保护开启
                  </div>

                  {/* Crypto Spec Pills */}
                  <div
                    style={{
                      width: "100%",
                      display: "grid",
                      gridTemplateColumns: "1fr 1fr",
                      gap: 10,
                    }}
                  >
                    {[
                      { k: "握手协议", v: "Noise_NK-v2" },
                      { k: "对称加密", v: "ChaCha20" },
                      { k: "延迟", v: "6 ms · 直连" },
                      { k: "零知识中继", v: "自动热备" },
                    ].map((row) => (
                      <div
                        key={row.k}
                        style={{
                          padding: "10px 12px",
                          borderRadius: 14,
                          backgroundColor: p.bgElevated,
                          textAlign: "left",
                        }}
                      >
                        <div style={{ fontSize: 11, color: p.textMuted }}>{row.k}</div>
                        <div
                          style={{
                            fontSize: 13,
                            fontWeight: 700,
                            fontFamily: FONT_MONO,
                            color: p.textPrimary,
                            marginTop: 2,
                          }}
                        >
                          {row.v}
                        </div>
                      </div>
                    ))}
                  </div>
                </div>

                {/* Live Ready Banner */}
                <div
                  style={{
                    marginTop: 20,
                    width: "100%",
                    padding: "14px 18px",
                    borderRadius: 18,
                    backgroundColor: "#141519",
                    color: "#FFFFFF",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    opacity: easeOutCubic((f - 352) / 24),
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                    <MiloMascot size={30} uid="mini-banner" />
                    <span style={{ fontSize: 13.5, fontWeight: 600 }}>
                      4 引擎 CLI 已就绪
                    </span>
                  </div>
                  <span
                    style={{
                      fontFamily: FONT_MONO,
                      fontSize: 12,
                      color: "#34D399",
                    }}
                  >
                    READY →
                  </span>
                </div>
              </div>
            )}
          </PhoneFrame>
        </div>
      </AbsoluteFill>
    </AbsoluteFill>
  );
};
