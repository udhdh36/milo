#!/usr/bin/env python3
"""Extracts real Milo vector assets (50 Grokbot SVGs, UI icons, brand logos, launcher mascot)
from the Milo repository without modifying any app source files.
"""
import json
import os
import re
import subprocess
import tempfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
OUT_TS = Path(__file__).resolve().parents[1] / "src" / "assets" / "miloAssets.ts"


def parse_avatar_styles():
    models_kt = (REPO_ROOT / "app/src/main/java/com/nexusai/app/model/Models.kt").read_text("utf-8")
    m = re.search(r"enum class BotAvatarStyle\b.*?\{(.*?)\n\}", models_kt, re.S)
    assert m, "BotAvatarStyle enum not found"
    body = m.group(1)
    entries = []
    pattern = re.compile(
        r'([A-Z0-9_]+)\("([^"]+)",\s*"([^"]+)",\s*BotAvatarCategory\.([A-Z]+),\s*0xFF([0-9A-Fa-f]{6})\.toInt\(\)\)'
    )
    for match in pattern.finditer(body):
        entries.append(
            {
                "id": match.group(1),
                "nameZh": match.group(2),
                "nameEn": match.group(3),
                "category": match.group(4),
                "color": "#" + match.group(5).upper(),
            }
        )
    assert len(entries) == 50, f"Expected 50 avatars, got {len(entries)}"
    return entries


def export_avatar_svg_paths(entries):
    swift_src = (REPO_ROOT / "desktop/Sources/MiloCore/Views/Components/BotAvatarView.swift").read_text("utf-8")
    lines = swift_src.splitlines()
    # Keep lines 1..961 (BotAvatarGeometryPair + BotAvatarZooGeometry)
    geom_code = "\n".join(lines[:961])

    case_list = "\n".join(f"    case {e['id']}" for e in entries)
    runner = f"""import Foundation
import CoreGraphics

public enum BotAvatarStyle: String, CaseIterable, Sendable {{
{case_list}
}}

{geom_code}

func cgPathToSVG(_ path: CGPath) -> String {{
    var parts: [String] = []
    path.applyWithBlock {{ elemPtr in
        let elem = elemPtr.pointee
        let pts = elem.points
        func f(_ v: CGFloat) -> String {{ String(format: "%.2f", Double(v)) }}
        switch elem.type {{
        case .moveToPoint:
            parts.append("M\\(f(pts[0].x)),\\(f(pts[0].y))")
        case .addLineToPoint:
            parts.append("L\\(f(pts[0].x)),\\(f(pts[0].y))")
        case .addQuadCurveToPoint:
            parts.append("Q\\(f(pts[0].x)),\\(f(pts[0].y)) \\(f(pts[1].x)),\\(f(pts[1].y))")
        case .addCurveToPoint:
            parts.append("C\\(f(pts[0].x)),\\(f(pts[0].y)) \\(f(pts[1].x)),\\(f(pts[1].y)) \\(f(pts[2].x)),\\(f(pts[2].y))")
        case .closeSubpath:
            parts.append("Z")
        @unknown default:
            break
        }}
    }}
    return parts.joined(separator: " ")
}}

struct ExportedAvatar: Codable {{
    let id: String
    let bodyPath: String
    let leftEyeCx: Double
    let rightEyeCx: Double
    let eyeCy: Double
    let eyeWidth: Double
    let eyeHeight: Double
}}

var out: [ExportedAvatar] = []
for style in BotAvatarStyle.allCases {{
    let g = BotAvatarZooGeometry.paths(for: style)
    out.append(ExportedAvatar(
        id: style.rawValue,
        bodyPath: cgPathToSVG(g.bodyCGPath),
        leftEyeCx: Double(g.leftEyeCx),
        rightEyeCx: Double(g.rightEyeCx),
        eyeCy: Double(g.eyeCy),
        eyeWidth: Double(g.eyeWidth),
        eyeHeight: Double(g.eyeHeight)
    ))
}}
let data = try! JSONEncoder().encode(out)
print(String(data: data, encoding: .utf8)!)
"""
    with tempfile.NamedTemporaryFile("w", suffix=".swift", delete=False) as tf:
        tf.write(runner)
        swift_file = tf.name
    try:
        res = subprocess.run(
            ["swift", swift_file],
            capture_output=True,
            text=True,
            check=True,
        )
        raw = json.loads(res.stdout.strip())
    finally:
        os.unlink(swift_file)

    by_id = {r["id"]: r for r in raw}
    merged = []
    for e in entries:
        g = by_id[e["id"]]
        merged.append({**e, **g})
    return merged


def parse_icons_and_brands():
    icon_swift = (REPO_ROOT / "desktop/Sources/MiloCore/Theme/MiloIconData.swift").read_text("utf-8")
    icons = {}
    for m in re.finditer(r'case \.([A-Z0-9_]+):\s*return\s*"([^"]+)"', icon_swift):
        icons[m.group(1)] = m.group(2)

    brands = {}
    for m in re.finditer(r'static let ([a-zA-Z0-9_]+)\s*=\s*"([^"]+)"', icon_swift):
        brands[m.group(1)] = m.group(2)

    launcher_xml = (REPO_ROOT / "app/src/main/res/drawable/ic_launcher_foreground.xml").read_text("utf-8")
    paths = re.findall(r'android:pathData="([^"]+)"', launcher_xml)
    assert len(paths) >= 2, "Expected mascot body + eyes paths in ic_launcher_foreground.xml"

    return icons, brands, {"bodyPath": paths[0], "eyesPath": paths[1]}


def main():
    entries = parse_avatar_styles()
    avatars = export_avatar_svg_paths(entries)
    icons, brands, mascot = parse_icons_and_brands()

    OUT_TS.parent.mkdir(parents=True, exist_ok=True)
    ts = f"""// AUTO-GENERATED from Milo repository source files by scripts/extract_assets.py
export interface GrokbotAsset {{
  id: string;
  nameZh: string;
  nameEn: string;
  category: string;
  color: string;
  bodyPath: string;
  leftEyeCx: number;
  rightEyeCx: number;
  eyeCy: number;
  eyeWidth: number;
  eyeHeight: number;
}}

export const MILO_MASCOT = {json.dumps(mascot, ensure_ascii=False, indent=2)} as const;

export const MILO_ICONS: Record<string, string> = {json.dumps(icons, ensure_ascii=False, indent=2)};

export const MILO_BRANDS: Record<string, string> = {json.dumps(brands, ensure_ascii=False, indent=2)};

export const GROKBOT_AVATARS: GrokbotAsset[] = {json.dumps(avatars, ensure_ascii=False, indent=2)};

export const GROKBOT_BY_ID: Record<string, GrokbotAsset> = Object.fromEntries(
  GROKBOT_AVATARS.map((a) => [a.id, a])
);
"""
    OUT_TS.write_text(ts, encoding="utf-8")
    print(f"Exported {len(avatars)} avatars, {len(icons)} icons, {len(brands)} brands -> {OUT_TS}")


if __name__ == "__main__":
    main()
