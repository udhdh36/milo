import React from "react";
import { GROKBOT_BY_ID, GrokbotAsset } from "../assets/miloAssets";

function parseHex(hex: string): [number, number, number] {
  const c = hex.replace("#", "");
  return [
    parseInt(c.slice(0, 2), 16),
    parseInt(c.slice(2, 4), 16),
    parseInt(c.slice(4, 6), 16),
  ];
}

function blend(
  a: [number, number, number],
  b: [number, number, number],
  t: number
): string {
  const r = Math.round(a[0] + (b[0] - a[0]) * t);
  const g = Math.round(a[1] + (b[1] - a[1]) * t);
  const bl = Math.round(a[2] + (b[2] - a[2]) * t);
  return `rgb(${r}, ${g}, ${bl})`;
}

function luminance(rgb: [number, number, number]): number {
  const lin = (c: number) => {
    const s = c / 255;
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  };
  return 0.2126 * lin(rgb[0]) + 0.7152 * lin(rgb[1]) + 0.0722 * lin(rgb[2]);
}

/** Authentic 1:1 Matte-Vinyl Grokbot Mascot Renderer matching Android BotAvatarDrawable.kt */
export const GrokbotSvg: React.FC<{
  asset: GrokbotAsset | string;
  size?: number;
  isDark?: boolean;
  blink?: number; // 0 = open, 1 = fully closed
  eyeOffsetX?: number;
  eyeOffsetY?: number;
  uid?: string;
}> = ({
  asset,
  size = 64,
  isDark = false,
  blink = 0,
  eyeOffsetX = 0,
  eyeOffsetY = 0,
  uid,
}) => {
  const bot = typeof asset === "string" ? GROKBOT_BY_ID[asset] : asset;
  if (!bot) return null;

  const rawRgb = parseHex(bot.color);
  const lum = luminance(rawRgb);
  const usePorcelain = isDark && lum < 0.08;

  const baseRgb: [number, number, number] = usePorcelain
    ? [242, 244, 248]
    : isDark && lum < 0.16
    ? [
        rawRgb[0] + (255 - rawRgb[0]) * 0.2,
        rawRgb[1] + (255 - rawRgb[1]) * 0.2,
        rawRgb[2] + (255 - rawRgb[2]) * 0.2,
      ]
    : rawRgb;

  const highlight = blend(baseRgb, [255, 255, 255], 0.18);
  const base = blend(baseRgb, baseRgb, 0);
  const shade = blend(baseRgb, [9, 11, 20], 0.2);
  const eyeColor = usePorcelain ? "#15171E" : "#FFFFFF";
  const gradId = `gb-${bot.id}-${uid ?? size}`;
  const sy = Math.max(0.12, 1 - blink * 0.88);

  return (
    <svg width={size} height={size} viewBox="0 0 100 100" style={{ display: "block" }}>
      <defs>
        <radialGradient id={gradId} cx="35%" cy="28%" r="72%">
          <stop offset="0%" stopColor={highlight} />
          <stop offset="56%" stopColor={base} />
          <stop offset="100%" stopColor={shade} />
        </radialGradient>
      </defs>
      <path
        d={bot.bodyPath}
        fill={`url(#${gradId})`}
        stroke={isDark ? "rgba(255,255,255,0.12)" : "rgba(0,0,0,0.06)"}
        strokeWidth="0.9"
      />
      <g transform={`translate(${eyeOffsetX}, ${eyeOffsetY})`}>
        <g
          transform={`translate(${bot.leftEyeCx}, ${bot.eyeCy}) scale(1, ${sy}) translate(${-bot.leftEyeCx}, ${-bot.eyeCy})`}
        >
          <rect
            x={bot.leftEyeCx - bot.eyeWidth / 2}
            y={bot.eyeCy - bot.eyeHeight / 2}
            width={bot.eyeWidth}
            height={bot.eyeHeight}
            rx={Math.min(bot.eyeWidth, bot.eyeHeight) / 2}
            fill={eyeColor}
          />
        </g>
        <g
          transform={`translate(${bot.rightEyeCx}, ${bot.eyeCy}) scale(1, ${sy}) translate(${-bot.rightEyeCx}, ${-bot.eyeCy})`}
        >
          <rect
            x={bot.rightEyeCx - bot.eyeWidth / 2}
            y={bot.eyeCy - bot.eyeHeight / 2}
            width={bot.eyeWidth}
            height={bot.eyeHeight}
            rx={Math.min(bot.eyeWidth, bot.eyeHeight) / 2}
            fill={eyeColor}
          />
        </g>
      </g>
    </svg>
  );
};
