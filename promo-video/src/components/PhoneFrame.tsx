import React from "react";
import { FONT_SANS, OBSIDIAN, PORCELAIN } from "../theme";
import { MiloIcon } from "./MiloIcon";

export type DockTab = "chat" | "bot" | "panel" | "pinned";

/** Flagship Titanium-Bezel Android Phone Mockup (412 x 868 logical px) with authentic
 * edge-to-edge screen, demo status bar (9:41 / 5G / 100%), specular glare & optional Liquid Glass Dock.
 */
export const PhoneFrame: React.FC<{
  isDark: boolean;
  darkStatusBar?: boolean;
  scale?: number;
  rotateY?: number;
  rotateX?: number;
  rotateZ?: number;
  translateX?: number;
  translateY?: number;
  glareX?: number; // 0..100%
  activeDock?: DockTab;
  showDock?: boolean;
  dockHoverSlot?: boolean;
  dockPinnedVisible?: boolean;
  dockPinnedPulse?: number;
  children: React.ReactNode;
}> = ({
  isDark,
  darkStatusBar,
  scale = 1,
  rotateY = 0,
  rotateX = 0,
  rotateZ = 0,
  translateX = 0,
  translateY = 0,
  glareX = 28,
  activeDock = "chat",
  showDock = true,
  dockHoverSlot = false,
  dockPinnedVisible = false,
  dockPinnedPulse = 0,
  children,
}) => {
  const p = isDark ? OBSIDIAN : PORCELAIN;
  const statusDark = darkStatusBar ?? isDark;

  return (
    <div
      style={{
        perspective: 1800,
        transformStyle: "preserve-3d",
      }}
    >
      <div
        style={{
          width: 416,
          height: 868,
          borderRadius: 54,
          padding: 10,
          position: "relative",
          background:
            "linear-gradient(145deg, #474A57 0%, #1C1D24 28%, #0E0F13 55%, #343744 100%)",
          boxShadow: isDark
            ? "0 48px 110px rgba(0,0,0,0.78), 0 0 0 1px rgba(255,255,255,0.16), inset 0 1px 1px rgba(255,255,255,0.35)"
            : "0 42px 96px rgba(15,18,30,0.22), 0 12px 32px rgba(15,18,30,0.10), 0 0 0 1px rgba(0,0,0,0.14), inset 0 1px 1px rgba(255,255,255,0.5)",
          transform: `translate3d(${translateX}px, ${translateY}px, 0) scale(${scale}) rotateY(${rotateY}deg) rotateX(${rotateX}deg) rotateZ(${rotateZ}deg)`,
          transformStyle: "preserve-3d",
          fontFamily: FONT_SANS,
        }}
      >
        {/* Hardware side buttons */}
        <div
          style={{
            position: "absolute",
            right: -3,
            top: 175,
            width: 3,
            height: 62,
            borderRadius: "0 3px 3px 0",
            background: "#3C3F4B",
          }}
        />
        <div
          style={{
            position: "absolute",
            right: -3,
            top: 260,
            width: 3,
            height: 92,
            borderRadius: "0 3px 3px 0",
            background: "#3C3F4B",
          }}
        />

        {/* Inner edge-to-edge screen */}
        <div
          style={{
            width: "100%",
            height: "100%",
            borderRadius: 45,
            backgroundColor: p.bgPrimary,
            position: "relative",
            overflow: "hidden",
            boxShadow: "inset 0 0 0 1px rgba(0,0,0,0.3)",
          }}
        >
          {/* Screen Content */}
          <div style={{ position: "absolute", inset: 0 }}>{children}</div>

          {/* Demo Status Bar (9:41 / 5G / 100%) */}
          <div
            style={{
              position: "absolute",
              top: 0,
              left: 0,
              right: 0,
              height: 44,
              padding: "12px 26px 0",
              display: "flex",
              alignItems: "center",
              justifyContent: "space-between",
              zIndex: 40,
              pointerEvents: "none",
              color: statusDark ? "#F4F4F7" : "#0D0D0F",
              fontSize: 13.5,
              fontWeight: 650,
              letterSpacing: "-0.01em",
            }}
          >
            <span>9:41</span>
            {/* Punch-hole camera */}
            <div
              style={{
                width: 15,
                height: 15,
                borderRadius: 99,
                backgroundColor: "#070709",
                boxShadow: "0 0 0 1.5px rgba(255,255,255,0.08)",
              }}
            />
            <div style={{ display: "flex", alignItems: "center", gap: 6, fontSize: 11.5 }}>
              <span style={{ fontWeight: 700 }}>5G</span>
              <div
                style={{
                  width: 22,
                  height: 11,
                  borderRadius: 3.5,
                  border: `1.4px solid ${statusDark ? "rgba(255,255,255,0.75)" : "rgba(0,0,0,0.75)"}`,
                  padding: 1.5,
                  display: "flex",
                }}
              >
                <div
                  style={{
                    flex: 1,
                    borderRadius: 1.5,
                    backgroundColor: statusDark ? "#F4F4F7" : "#0D0D0F",
                  }}
                />
              </div>
            </div>
          </div>

          {/* Floating Liquid Glass Bottom Dock (PrimaryBottomDockView.kt) */}
          {showDock && (
            <div
              style={{
                position: "absolute",
                left: 18,
                right: 18,
                bottom: 20,
                height: 58,
                borderRadius: 29,
                backgroundColor: p.dockBg,
                border: `1px solid ${dockHoverSlot ? p.textPrimary : p.dockBorder}`,
                boxShadow: isDark
                  ? "0 14px 36px rgba(0,0,0,0.55)"
                  : "0 12px 30px rgba(0,0,0,0.10)",
                backdropFilter: "blur(18px)",
                display: "flex",
                alignItems: "center",
                padding: 5,
                gap: 4,
                zIndex: 35,
              }}
            >
              {(
                [
                  { id: "chat", label: "对话", icon: "CHAT" },
                  { id: "bot", label: "Bot", icon: "BOT" },
                  { id: "panel", label: "面板", icon: "PANEL" },
                ] as const
              ).map((item) => {
                const active = activeDock === item.id;
                return (
                  <div
                    key={item.id}
                    style={{
                      flex: 1,
                      height: "100%",
                      borderRadius: 24,
                      backgroundColor: active ? p.dockActivePill : "transparent",
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                      gap: 6,
                      color: active ? p.textPrimary : p.textMuted,
                      fontSize: 12.5,
                      fontWeight: active ? 650 : 500,
                    }}
                  >
                    <MiloIcon name={item.icon} size={17} strokeWidth={active ? 2.1 : 1.7} />
                    <span>{item.label}</span>
                  </div>
                );
              })}

              {dockHoverSlot && !dockPinnedVisible && (
                <div
                  style={{
                    flex: 1,
                    height: "100%",
                    borderRadius: 24,
                    border: `1.5px dashed ${p.textPrimary}`,
                    backgroundColor: isDark
                      ? "rgba(255,255,255,0.08)"
                      : "rgba(0,0,0,0.05)",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                    color: p.textPrimary,
                    fontSize: 11.5,
                    fontWeight: 600,
                  }}
                >
                  松手固定
                </div>
              )}

              {dockPinnedVisible && (
                <div
                  style={{
                    flex: 1,
                    height: "100%",
                    borderRadius: 24,
                    backgroundColor: "#4338CA",
                    color: "#FFFFFF",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                    gap: 5,
                    fontSize: 12,
                    fontWeight: 650,
                    transform: `scale(${1 + dockPinnedPulse * 0.14})`,
                    boxShadow:
                      dockPinnedPulse > 0.05
                        ? `0 0 22px rgba(67, 56, 202, ${0.75 * dockPinnedPulse})`
                        : "none",
                  }}
                >
                  <MiloIcon name="FOLDER" size={15} color="#FFFFFF" strokeWidth={2.1} />
                  <span>项目</span>
                </div>
              )}
            </div>
          )}

          {/* Home Gesture Indicator */}
          <div
            style={{
              position: "absolute",
              bottom: 7,
              left: "50%",
              transform: "translateX(-50%)",
              width: 116,
              height: 4,
              borderRadius: 99,
              backgroundColor: isDark ? "rgba(255,255,255,0.28)" : "rgba(0,0,0,0.22)",
              zIndex: 42,
            }}
          />

          {/* Subtle Diagonal Glass Specular Glare */}
          <div
            style={{
              position: "absolute",
              inset: 0,
              background: `linear-gradient(115deg, transparent ${glareX - 18}%, rgba(255,255,255,${
                isDark ? 0.055 : 0.12
              }) ${glareX}%, transparent ${glareX + 18}%)`,
              pointerEvents: "none",
              zIndex: 45,
            }}
          />
        </div>
      </div>
    </div>
  );
};
