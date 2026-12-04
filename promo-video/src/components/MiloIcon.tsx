import React from "react";
import { MILO_BRANDS, MILO_ICONS, MILO_MASCOT } from "../assets/miloAssets";

export const MiloIcon: React.FC<{
  name: string;
  size?: number;
  color?: string;
  strokeWidth?: number;
}> = ({ name, size = 20, color = "currentColor", strokeWidth = 1.9 }) => {
  const d = MILO_ICONS[name] ?? MILO_ICONS.SPARKLE;
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke={color}
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
    >
      <path d={d} />
    </svg>
  );
};

export const BrandLogo: React.FC<{
  brand: "claude" | "codex" | "gemini" | "ollama" | "apple" | "linux";
  size?: number;
  color?: string;
}> = ({ brand, size = 20, color = "currentColor" }) => {
  if (brand === "claude") {
    return (
      <svg width={size} height={size} viewBox="0 0 24 24" fill={color}>
        <path d={MILO_BRANDS.claude} />
      </svg>
    );
  }
  if (brand === "codex") {
    return (
      <svg width={size} height={size} viewBox="0 0 24 24" fill={color}>
        <path d={MILO_BRANDS.chatGPT} />
      </svg>
    );
  }
  if (brand === "gemini") {
    return (
      <svg width={size} height={size} viewBox="0 0 16 15" fill={color}>
        <path d={MILO_BRANDS.antigravity} />
      </svg>
    );
  }
  if (brand === "apple") {
    return (
      <svg width={size} height={size} viewBox="0 0 24 24" fill={color}>
        <path d={MILO_BRANDS.apple} />
      </svg>
    );
  }
  if (brand === "linux") {
    // Clean geometric terminal emblem for Linux/GTK4
    return (
      <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke={color} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round">
        <rect x="3" y="4" width="18" height="16" rx="3" />
        <path d="M7.5 9.5L11 12L7.5 14.5" />
        <path d="M13 14.5H16.5" />
      </svg>
    );
  }
  // Ollama clean llama/local emblem
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke={color} strokeWidth={1.9} strokeLinecap="round" strokeLinejoin="round">
      <circle cx="12" cy="13" r="6.5" />
      <path d="M8.5 7.5V4.5a1.5 1.5 0 0 1 3 0v2" />
      <path d="M15.5 7.5V4.5a1.5 1.5 0 0 0-3 0v2" />
      <circle cx="9.8" cy="12.5" r="1" fill={color} stroke="none" />
      <circle cx="14.2" cy="12.5" r="1" fill={color} stroke="none" />
    </svg>
  );
};

/** Authentic Milo Chief-of-Staff Obsidian Mascot with independently animatable twin capsule eyes. */
export const MiloMascot: React.FC<{
  size?: number;
  bodyOpacity?: number;
  eyeScaleY?: number;
  leftEyeScaleY?: number;
  rightEyeScaleY?: number;
  eyeGlow?: number;
  porcelain?: boolean;
  uid?: string;
}> = ({
  size = 160,
  bodyOpacity = 1,
  eyeScaleY = 1,
  leftEyeScaleY,
  rightEyeScaleY,
  eyeGlow = 0,
  porcelain = false,
  uid = "milo-mascot",
}) => {
  const ly = leftEyeScaleY ?? eyeScaleY;
  const ry = rightEyeScaleY ?? eyeScaleY;
  const eyeColor = porcelain ? "#14161F" : "#FFFFFF";

  return (
    <svg width={size} height={size} viewBox="0 0 100 100" style={{ overflow: "visible" }}>
      <defs>
        <radialGradient id={`${uid}-grad`} cx="36%" cy="28%" r="68%">
          {porcelain ? (
            <>
              <stop offset="0%" stopColor="#FFFFFF" />
              <stop offset="65%" stopColor="#ECEEF3" />
              <stop offset="100%" stopColor="#D7DBE5" />
            </>
          ) : (
            <>
              <stop offset="0%" stopColor="#4A4E5E" />
              <stop offset="56%" stopColor="#1F222E" />
              <stop offset="100%" stopColor="#12141C" />
            </>
          )}
        </radialGradient>
        <filter id={`${uid}-shadow`} x="-25%" y="-25%" width="150%" height="150%">
          <feDropShadow dx="0" dy="4" stdDeviation="4" floodColor="#000000" floodOpacity="0.45" />
        </filter>
        {eyeGlow > 0.01 && (
          <filter id={`${uid}-glow`} x="-40%" y="-40%" width="180%" height="180%">
            <feGaussianBlur stdDeviation={2.8 * eyeGlow} result="blur" />
            <feMerge>
              <feMergeNode in="blur" />
              <feMergeNode in="SourceGraphic" />
            </feMerge>
          </filter>
        )}
      </defs>

      {/* Seamless matte vinyl body silhouette (no interior seam strokes) */}
      <path
        d={MILO_MASCOT.bodyPath}
        fill={`url(#${uid}-grad)`}
        filter={`url(#${uid}-shadow)`}
        opacity={bodyOpacity}
      />

      {/* Signature upright twin capsule eyes (cx=40.75 / 59.25, cy=50, w=7.6, h=18.5) */}
      <g filter={eyeGlow > 0.01 ? `url(#${uid}-glow)` : undefined}>
        <g transform={`translate(40.75, 50) scale(1, ${Math.max(0.08, ly)}) translate(-40.75, -50)`}>
          <rect x={36.95} y={40.75} width={7.6} height={18.5} rx={3.8} fill={eyeColor} />
        </g>
        <g transform={`translate(59.25, 50) scale(1, ${Math.max(0.08, ry)}) translate(-59.25, -50)`}>
          <rect x={55.45} y={40.75} width={7.6} height={18.5} rx={3.8} fill={eyeColor} />
        </g>
      </g>
    </svg>
  );
};
