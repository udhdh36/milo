use crate::models::{is_valid_hex_color, ChatFontScale, ThemeColorPreset};

#[allow(dead_code)]
#[derive(Debug, Clone)]
pub struct MiloPalette {
    pub is_dark: bool,
    pub bg_primary: String,
    pub bg_chat: String,
    pub bg_rail: String,
    pub bg_sidebar: String,
    pub bg_surface: String,
    pub bg_elevated: String,
    pub bg_hover: String,
    pub bg_active: String,
    pub composer_bg: String,
    pub text_primary: String,
    pub text_secondary: String,
    pub text_muted: String,
    pub border: String,
    pub border_strong: String,
    pub accent: String,
    pub accent_soft: String,
    pub on_accent: String,
    pub danger: String,
    pub danger_soft: String,
    pub warning: String,
    pub warning_soft: String,
    pub success: String,
    pub success_soft: String,
    pub user_bubble: String,
    pub user_bubble_text: String,
    pub code_bg: String,
    pub code_text: String,
    pub hero_bg: String,
    pub segmented_track: String,
    pub segmented_active: String,
}

pub fn parse_hex_rgb(hex: &str) -> (f64, f64, f64) {
    let clean = hex.trim().trim_start_matches('#');
    if clean.len() == 6 {
        if let Ok(v) = u32::from_str_radix(clean, 16) {
            return (
                ((v >> 16) & 0xFF) as f64,
                ((v >> 8) & 0xFF) as f64,
                (v & 0xFF) as f64,
            );
        }
    }
    (24.0, 25.0, 32.0)
}

pub fn parse_hex_rgba_f64(hex: &str) -> (f64, f64, f64, f64) {
    let (r, g, b) = parse_hex_rgb(hex);
    (r / 255.0, g / 255.0, b / 255.0, 1.0)
}

pub fn relative_luminance(rgb: (f64, f64, f64)) -> f64 {
    let lin = |c: f64| {
        let s = c / 255.0;
        if s <= 0.03928 {
            s / 12.92
        } else {
            ((s + 0.055) / 1.055).powf(2.4)
        }
    };
    0.2126 * lin(rgb.0) + 0.7152 * lin(rgb.1) + 0.0722 * lin(rgb.2)
}

pub fn contrasting_ink_hex(fill_hex: &str) -> String {
    let lum = relative_luminance(parse_hex_rgb(fill_hex));
    if lum > 0.36 {
        "#0D0D0F".to_string()
    } else {
        "#F9FAFB".to_string()
    }
}

pub fn hex_to_rgba_css(hex: &str, alpha: f64) -> String {
    let (r, g, b) = parse_hex_rgb(hex);
    format!("rgba({}, {}, {}, {:.3})", r as u8, g as u8, b as u8, alpha)
}

pub fn resolve_accent_hex(preset: ThemeColorPreset, custom_hex: &str, is_dark: bool) -> String {
    match preset {
        ThemeColorPreset::OBSIDIAN => if is_dark { "#E4E7EF" } else { "#181920" }.into(),
        ThemeColorPreset::OCEAN_BLUE => if is_dark { "#5B9BFF" } else { "#1A56DB" }.into(),
        ThemeColorPreset::EMERALD => if is_dark { "#19C396" } else { "#0F8A68" }.into(),
        ThemeColorPreset::TWILIGHT_PURPLE => if is_dark { "#8B7CFF" } else { "#5B46E5" }.into(),
        ThemeColorPreset::WARM_AMBER => if is_dark { "#F59E0B" } else { "#B45309" }.into(),
        ThemeColorPreset::CRIMSON_ROSE => if is_dark { "#FB4D70" } else { "#BE123C" }.into(),
        ThemeColorPreset::MIST_SLATE => if is_dark { "#94A3B8" } else { "#475569" }.into(),
        ThemeColorPreset::CUSTOM => {
            let s = custom_hex.trim();
            if is_valid_hex_color(s) {
                s.to_string()
            } else if is_dark {
                "#5B9BFF".into()
            } else {
                "#2563EB".into()
            }
        }
    }
}

impl MiloPalette {
    pub fn resolve(is_dark: bool, preset: ThemeColorPreset, custom_hex: &str) -> Self {
        let bubble_hex = preset.swatch_hex(is_dark, custom_hex);
        let bubble_ink = contrasting_ink_hex(&bubble_hex);
        let accent_hex = resolve_accent_hex(preset, custom_hex, is_dark);
        let on_accent = contrasting_ink_hex(&accent_hex);

        if is_dark {
            Self {
                is_dark: true,
                bg_primary: "#0B0B0E".into(),
                bg_chat: "#0E0E11".into(),
                bg_rail: "#17171C".into(),
                bg_sidebar: "#17171C".into(),
                bg_surface: "#1C1C22".into(),
                bg_elevated: "#202028".into(),
                bg_hover: "rgba(255, 255, 255, 0.06)".into(),
                bg_active: "rgba(255, 255, 255, 0.10)".into(),
                composer_bg: "#1B1C24".into(),
                text_primary: "#F4F4F7".into(),
                text_secondary: "#A6ABB8".into(),
                text_muted: "#848998".into(),
                border: "rgba(255, 255, 255, 0.08)".into(),
                border_strong: "rgba(255, 255, 255, 0.14)".into(),
                accent_soft: hex_to_rgba_css(&accent_hex, 0.16),
                accent: accent_hex,
                on_accent,
                danger: "#FF5147".into(),
                danger_soft: "rgba(255, 81, 71, 0.16)".into(),
                warning: "#F59E0B".into(),
                warning_soft: "rgba(245, 158, 11, 0.16)".into(),
                success: "#19C396".into(),
                success_soft: "rgba(25, 195, 150, 0.16)".into(),
                user_bubble: bubble_hex,
                user_bubble_text: bubble_ink,
                code_bg: "#111216".into(),
                code_text: "#D9E1EB".into(),
                hero_bg: "#181820".into(),
                segmented_track: "#1C1D25".into(),
                segmented_active: "#2B2C37".into(),
            }
        } else {
            Self {
                is_dark: false,
                bg_primary: "#F5F5F7".into(),
                bg_chat: "#FFFFFF".into(),
                bg_rail: "#F6F6F8".into(),
                bg_sidebar: "#F6F6F8".into(),
                bg_surface: "#FFFFFF".into(),
                bg_elevated: "#F1F2F6".into(),
                bg_hover: "rgba(15, 15, 18, 0.045)".into(),
                bg_active: "rgba(15, 15, 18, 0.075)".into(),
                composer_bg: "#FFFFFF".into(),
                text_primary: "#111216".into(),
                text_secondary: "#525665".into(),
                text_muted: "#858A99".into(),
                border: "rgba(0, 0, 0, 0.07)".into(),
                border_strong: "rgba(0, 0, 0, 0.12)".into(),
                accent_soft: hex_to_rgba_css(&accent_hex, 0.11),
                accent: accent_hex,
                on_accent,
                danger: "#E53935".into(),
                danger_soft: "rgba(229, 57, 53, 0.11)".into(),
                warning: "#D97706".into(),
                warning_soft: "rgba(217, 119, 6, 0.11)".into(),
                success: "#0F8A68".into(),
                success_soft: "rgba(15, 138, 104, 0.11)".into(),
                user_bubble: bubble_hex,
                user_bubble_text: bubble_ink,
                code_bg: "#14151A".into(),
                code_text: "#E6EAF0".into(),
                hero_bg: "#141418".into(),
                segmented_track: "#EDEEF2".into(),
                segmented_active: "#FFFFFF".into(),
            }
        }
    }

    /// Generates the complete Porcelain / Obsidian Quiet Luxury GTK4 CSS stylesheet.
    pub fn build_css(&self, font_scale: ChatFontScale) -> String {
        let chat_px = font_scale.body_px();
        let h1_px = chat_px + 6.0;
        let h2_px = chat_px + 3.5;
        let h3_px = chat_px + 1.5;
        let shadow_card = if self.is_dark {
            "0 4px 18px rgba(0, 0, 0, 0.36)"
        } else {
            "0 4px 16px rgba(17, 18, 22, 0.06)"
        };
        let shadow_composer = if self.is_dark {
            "0 6px 24px rgba(0, 0, 0, 0.42)"
        } else {
            "0 6px 22px rgba(17, 18, 22, 0.08)"
        };

        format!(
            r#"
window.milo-window {{
    background-color: {bg_chat};
    color: {text_primary};
    font-family: "Ubuntu Sans", "Noto Sans CJK SC", "Noto Sans CJK HK", "Inter", sans-serif;
    font-size: 14px;
}}

/* Native headerbar blend */
headerbar.milo-titlebar {{
    background-color: {bg_rail};
    color: {text_primary};
    border-bottom: 1px solid {border};
    box-shadow: none;
    min-height: 36px;
    padding: 0 8px;
}}

/* Activity Rail (52px) */
.milo-rail {{
    background-color: {bg_rail};
    border-right: 1px solid {border};
    padding: 8px 6px 12px 6px;
}}
.milo-rail-btn {{
    background: transparent;
    border: none;
    box-shadow: none;
    border-radius: 10px;
    min-width: 38px;
    min-height: 38px;
    padding: 0;
    color: {text_secondary};
    transition: background-color 140ms ease, color 140ms ease;
}}
.milo-rail-btn:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
.milo-rail-btn.active {{
    background-color: {bg_active};
    color: {accent};
}}
.milo-rail-sep {{
    background-color: {border};
    min-height: 1px;
    margin: 4px 8px;
}}

/* Sidebar (256px) */
.milo-sidebar {{
    background-color: {bg_sidebar};
    border-right: 1px solid {border};
}}
.milo-sidebar-header {{
    min-height: 50px;
    padding: 0 12px;
    border-bottom: 1px solid {border};
}}
.milo-sidebar-row {{
    background: transparent;
    border: none;
    box-shadow: none;
    border-radius: 9px;
    padding: 8px 10px;
    color: {text_primary};
    transition: background-color 120ms ease;
}}
.milo-sidebar-row:hover {{
    background-color: {bg_hover};
}}
.milo-sidebar-row.active {{
    background-color: {bg_active};
}}
.milo-section-title {{
    color: {text_muted};
    font-size: 12px;
    font-weight: 600;
    padding: 6px 10px 2px 10px;
}}

/* Stage & Topbar */
.milo-stage {{
    background-color: {bg_chat};
}}
.milo-canvas {{
    background-color: {bg_primary};
}}
.milo-topbar {{
    background-color: {bg_chat};
    border-bottom: 1px solid {border};
    min-height: 50px;
    padding: 0 14px;
}}

/* Right Inspector Pane */
.milo-inspector {{
    background-color: {bg_surface};
    border-left: 1px solid {border};
}}
.milo-inspector-header {{
    background-color: {bg_sidebar};
    border-bottom: 1px solid {border};
    min-height: 50px;
    padding: 0 10px;
}}

/* Typography */
.milo-title {{
    color: {text_primary};
    font-size: 15px;
    font-weight: 600;
}}
.milo-title-lg {{
    color: {text_primary};
    font-size: 20px;
    font-weight: 700;
}}
.milo-hero-title {{
    color: {text_primary};
    font-size: 24px;
    font-weight: 700;
}}
.milo-secondary {{
    color: {text_secondary};
    font-size: 13px;
}}
.milo-muted {{
    color: {text_muted};
    font-size: 12.5px;
}}
.milo-mono {{
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", "DejaVu Sans Mono", monospace;
    font-size: 13px;
}}

/* Chat Messages */
.milo-chat-body {{
    color: {text_primary};
    font-size: {chat_px}px;
}}
.milo-md-h1 {{
    color: {text_primary};
    font-size: {h1_px}px;
    font-weight: 700;
    margin-top: 8px;
    margin-bottom: 4px;
}}
.milo-md-h2 {{
    color: {text_primary};
    font-size: {h2_px}px;
    font-weight: 700;
    margin-top: 6px;
    margin-bottom: 3px;
}}
.milo-md-h3 {{
    color: {text_primary};
    font-size: {h3_px}px;
    font-weight: 600;
    margin-top: 4px;
    margin-bottom: 2px;
}}
.milo-md-quote {{
    border-left: 3px solid {border_strong};
    padding: 4px 10px;
    color: {text_secondary};
    background-color: {bg_elevated};
    border-radius: 0 6px 6px 0;
}}
.milo-user-bubble {{
    background-color: {user_bubble};
    color: {user_bubble_text};
    border-radius: 16px;
    padding: 10px 15px;
}}
.milo-user-bubble label {{
    color: {user_bubble_text};
}}
.milo-bot-bubble {{
    background-color: {bg_surface};
    border: 1px solid {border};
    border-radius: 14px;
    padding: 10px 14px;
}}
.milo-code-block {{
    background-color: {code_bg};
    color: {code_text};
    border-radius: 10px;
    border: 1px solid rgba(255, 255, 255, 0.08);
}}
.milo-code-header {{
    padding: 6px 12px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}}
.milo-code-lang {{
    color: #9CA3AF;
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", monospace;
    font-size: 12px;
    font-weight: 600;
}}
.milo-code-text {{
    background-color: transparent;
    color: {code_text};
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", "DejaVu Sans Mono", monospace;
    font-size: 13px;
    padding: 10px 12px;
}}
.milo-code-text text {{
    background-color: transparent;
    color: {code_text};
}}

/* Collapsible Thinking & Steps */
.milo-trace-card {{
    background-color: {bg_elevated};
    border: 1px solid {border};
    border-radius: 10px;
    padding: 8px 12px;
}}
.milo-step-row {{
    background-color: {bg_surface};
    border: 1px solid {border};
    border-radius: 8px;
    padding: 6px 10px;
}}

/* Cards & Surfaces */
.milo-card {{
    background-color: {bg_surface};
    border: 1px solid {border};
    border-radius: 14px;
    padding: 14px 16px;
    box-shadow: {shadow_card};
}}
.milo-card-flat {{
    background-color: {bg_surface};
    border: 1px solid {border};
    border-radius: 12px;
    padding: 12px 14px;
}}
.milo-hero-card {{
    background-color: {hero_bg};
    color: #F4F4F7;
    border-radius: 16px;
    padding: 18px 20px;
    border: 1px solid rgba(255, 255, 255, 0.10);
}}
.milo-hero-card label {{
    color: #F4F4F7;
}}
.milo-hero-card .milo-hero-muted {{
    color: #A6ABB8;
}}
.milo-approval-card {{
    background-color: {warning_soft};
    border: 1px solid {warning};
    border-radius: 12px;
    padding: 12px 14px;
}}
.milo-danger-card {{
    background-color: {danger_soft};
    border: 1px solid {danger};
    border-radius: 12px;
    padding: 10px 14px;
}}
.milo-diff-add {{
    color: {success};
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", monospace;
    font-size: 12.5px;
}}
.milo-diff-del {{
    color: {danger};
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", monospace;
    font-size: 12.5px;
}}

/* Floating Morph Composer */
.milo-composer-shell {{
    background-color: {composer_bg};
    border: 1px solid {border_strong};
    border-radius: 18px;
    padding: 10px 12px 8px 12px;
    box-shadow: {shadow_composer};
}}
.milo-composer-textview {{
    background-color: transparent;
    color: {text_primary};
    font-size: {chat_px}px;
    caret-color: {accent};
}}
.milo-composer-textview text {{
    background-color: transparent;
    color: {text_primary};
}}

/* Buttons & Pills */
button.milo-icon-btn {{
    background: transparent;
    border: none;
    box-shadow: none;
    border-radius: 8px;
    min-width: 32px;
    min-height: 32px;
    padding: 4px;
    color: {text_secondary};
    transition: background-color 120ms ease, color 120ms ease;
}}
button.milo-icon-btn:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
button.milo-icon-btn.active {{
    background-color: {accent_soft};
    color: {accent};
}}
button.milo-pill-btn {{
    background-color: {bg_elevated};
    color: {text_primary};
    border: 1px solid {border};
    box-shadow: none;
    border-radius: 999px;
    padding: 4px 12px;
    min-height: 30px;
    font-size: 13px;
    font-weight: 500;
}}
button.milo-pill-btn:hover {{
    background-color: {bg_hover};
    border-color: {border_strong};
}}
button.milo-pill-btn.active {{
    background-color: {accent};
    color: {on_accent};
    border-color: transparent;
}}
button.milo-pill-btn.active label {{
    color: {on_accent};
}}
button.milo-primary-btn {{
    background-color: {accent};
    color: {on_accent};
    border: none;
    box-shadow: none;
    border-radius: 10px;
    padding: 6px 14px;
    min-height: 32px;
    font-size: 13.5px;
    font-weight: 600;
}}
button.milo-primary-btn label {{
    color: {on_accent};
}}
button.milo-primary-btn:hover {{
    opacity: 0.90;
}}
button.milo-danger-btn {{
    background-color: {danger};
    color: #FFFFFF;
    border: none;
    box-shadow: none;
    border-radius: 10px;
    padding: 6px 14px;
    min-height: 32px;
    font-size: 13.5px;
    font-weight: 600;
}}
button.milo-danger-btn label {{
    color: #FFFFFF;
}}
button.milo-send-circle {{
    background-color: {accent};
    color: {on_accent};
    border: none;
    box-shadow: none;
    border-radius: 999px;
    min-width: 34px;
    min-height: 34px;
    padding: 0;
}}
button.milo-send-circle:hover {{
    opacity: 0.90;
}}
button.milo-stop-circle {{
    background-color: {danger};
    color: #FFFFFF;
    border: none;
    box-shadow: none;
    border-radius: 999px;
    min-width: 34px;
    min-height: 34px;
    padding: 0;
}}
button.milo-chip-btn {{
    background-color: {bg_elevated};
    color: {text_secondary};
    border: 1px solid {border};
    box-shadow: none;
    border-radius: 8px;
    padding: 3px 9px;
    min-height: 26px;
    font-size: 12.5px;
}}
button.milo-chip-btn:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
button.milo-chip-btn.active {{
    background-color: {accent_soft};
    color: {accent};
    border-color: {accent};
}}

/* Badges & Status */
.milo-badge {{
    background-color: {bg_elevated};
    color: {text_secondary};
    border: 1px solid {border};
    border-radius: 999px;
    padding: 2px 8px;
    font-size: 11.5px;
    font-weight: 600;
}}
.milo-badge-accent {{
    background-color: {accent_soft};
    color: {accent};
    border-radius: 999px;
    padding: 2px 8px;
    font-size: 11.5px;
    font-weight: 600;
}}
.milo-badge-success {{
    background-color: {success_soft};
    color: {success};
    border-radius: 999px;
    padding: 2px 8px;
    font-size: 11.5px;
    font-weight: 600;
}}
.milo-badge-warning {{
    background-color: {warning_soft};
    color: {warning};
    border-radius: 999px;
    padding: 2px 8px;
    font-size: 11.5px;
    font-weight: 600;
}}
.milo-badge-danger {{
    background-color: {danger};
    color: #FFFFFF;
    border-radius: 999px;
    padding: 1px 6px;
    font-size: 11px;
    font-weight: 700;
}}
.milo-unread-dot {{
    background-color: {accent};
    border-radius: 999px;
    min-width: 7px;
    min-height: 7px;
}}

/* Inputs */
entry.milo-entry, searchentry.milo-entry {{
    background-color: {bg_elevated};
    color: {text_primary};
    border: 1px solid {border};
    border-radius: 9px;
    padding: 6px 10px;
    min-height: 32px;
    box-shadow: none;
}}
entry.milo-entry:focus, searchentry.milo-entry:focus {{
    border-color: {accent};
}}
textview.milo-textarea {{
    background-color: {bg_elevated};
    color: {text_primary};
    border: 1px solid {border};
    border-radius: 9px;
    padding: 6px;
}}
textview.milo-textarea text {{
    background-color: {bg_elevated};
    color: {text_primary};
}}

/* Popovers & Dialogs */
popover > contents {{
    background-color: {bg_surface};
    color: {text_primary};
    border: 1px solid {border_strong};
    border-radius: 12px;
    padding: 8px;
    box-shadow: {shadow_composer};
}}
.milo-toast {{
    background-color: {hero_bg};
    color: #F4F4F7;
    border: 1px solid rgba(255, 255, 255, 0.14);
    border-radius: 12px;
    padding: 9px 16px;
    box-shadow: 0 8px 24px rgba(0, 0, 0, 0.32);
}}
.milo-toast label {{
    color: #F4F4F7;
}}
.milo-device-overlay {{
    background-color: {bg_surface};
    border: 1.5px solid {warning};
    border-radius: 14px;
    padding: 14px 16px;
    box-shadow: 0 10px 30px rgba(0, 0, 0, 0.35);
}}

/* Progress bar */
progressbar.milo-progress trough {{
    background-color: {bg_elevated};
    border-radius: 999px;
    min-height: 6px;
}}
progressbar.milo-progress progress {{
    background-color: {accent};
    border-radius: 999px;
    min-height: 6px;
}}

/* Scrollbar subtlety */
scrollbar slider {{
    background-color: {border_strong};
    border-radius: 999px;
    min-width: 5px;
    min-height: 5px;
}}
"#,
            bg_chat = self.bg_chat,
            bg_primary = self.bg_primary,
            bg_rail = self.bg_rail,
            bg_sidebar = self.bg_sidebar,
            bg_surface = self.bg_surface,
            bg_elevated = self.bg_elevated,
            bg_hover = self.bg_hover,
            bg_active = self.bg_active,
            composer_bg = self.composer_bg,
            text_primary = self.text_primary,
            text_secondary = self.text_secondary,
            text_muted = self.text_muted,
            border = self.border,
            border_strong = self.border_strong,
            accent = self.accent,
            accent_soft = self.accent_soft,
            on_accent = self.on_accent,
            danger = self.danger,
            danger_soft = self.danger_soft,
            warning = self.warning,
            warning_soft = self.warning_soft,
            success = self.success,
            success_soft = self.success_soft,
            user_bubble = self.user_bubble,
            user_bubble_text = self.user_bubble_text,
            code_bg = self.code_bg,
            code_text = self.code_text,
            hero_bg = self.hero_bg,
            chat_px = chat_px,
            h1_px = h1_px,
            h2_px = h2_px,
            h3_px = h3_px,
            shadow_card = shadow_card,
            shadow_composer = shadow_composer,
        )
    }
}

/// Parses XDG Desktop Portal `org.freedesktop.appearance` `color-scheme` uint32 values:
/// 1 = prefer-dark, 2 = prefer-light, 0 = no preference (light default).
pub fn parse_xdg_color_scheme_u32(val: u32) -> Option<bool> {
    match val {
        1 => Some(true),
        0 | 2 => Some(false),
        _ => None,
    }
}

/// Parses `gdbus call` output for `org.freedesktop.portal.Settings.Read`,
/// such as `(<uint32 1>,)`, `(<<uint32 1>>,)`, or `uint32 2`.
pub fn parse_dbus_portal_color_scheme_output(raw: &str) -> Option<bool> {
    let lower = raw.to_ascii_lowercase();
    if let Some(idx) = lower.find("uint32") {
        let rest = &lower[idx + "uint32".len()..];
        let digits: String = rest
            .trim_start()
            .chars()
            .take_while(|c| c.is_ascii_digit())
            .collect();
        if let Ok(v) = digits.parse::<u32>() {
            return parse_xdg_color_scheme_u32(v);
        }
    }
    let trimmed = lower.trim();
    if trimmed.starts_with('(') {
        for token in trimmed.split(|c: char| !c.is_ascii_digit()) {
            if !token.is_empty() {
                if let Ok(v) = token.parse::<u32>() {
                    if let Some(res) = parse_xdg_color_scheme_u32(v) {
                        return Some(res);
                    }
                }
            }
        }
    }
    None
}

/// Parses `gsettings get org.gnome.desktop.interface color-scheme` output.
pub fn parse_gnome_color_scheme_output(raw: &str) -> Option<bool> {
    let lower = raw.trim().to_ascii_lowercase();
    if lower.contains("prefer-dark") {
        Some(true)
    } else if lower.contains("prefer-light") || lower.contains("default") {
        Some(false)
    } else {
        None
    }
}

/// Parses GTK theme names (e.g. `Adwaita-dark`, `Adwaita:dark`, `Breeze-Dark`, `Adwaita`).
pub fn parse_gtk_theme_name_is_dark(raw: &str) -> Option<bool> {
    let cleaned = raw
        .trim()
        .trim_matches('\'')
        .trim_matches('"')
        .trim()
        .to_ascii_lowercase();
    if cleaned.is_empty() {
        return None;
    }
    if cleaned == "dark"
        || cleaned.ends_with("-dark")
        || cleaned.ends_with(":dark")
        || cleaned.ends_with(" dark")
        || cleaned.contains("-dark-")
    {
        Some(true)
    } else {
        Some(false)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn xdg_portal_color_scheme_parsing_works() {
        assert_eq!(parse_xdg_color_scheme_u32(1), Some(true));
        assert_eq!(parse_xdg_color_scheme_u32(2), Some(false));
        assert_eq!(parse_xdg_color_scheme_u32(0), Some(false));
        assert_eq!(parse_xdg_color_scheme_u32(9), None);

        assert_eq!(
            parse_dbus_portal_color_scheme_output("(<uint32 1>,)\n"),
            Some(true)
        );
        assert_eq!(
            parse_dbus_portal_color_scheme_output("(<<uint32 2>>,)\n"),
            Some(false)
        );
        assert_eq!(
            parse_dbus_portal_color_scheme_output("(<uint32 0>,)\n"),
            Some(false)
        );
        assert_eq!(parse_dbus_portal_color_scheme_output(""), None);
    }

    #[test]
    fn gnome_and_gtk_theme_parsing_works() {
        assert_eq!(parse_gnome_color_scheme_output("'prefer-dark'\n"), Some(true));
        assert_eq!(parse_gnome_color_scheme_output("'prefer-light'\n"), Some(false));
        assert_eq!(parse_gnome_color_scheme_output("'default'\n"), Some(false));
        assert_eq!(parse_gnome_color_scheme_output(""), None);

        assert_eq!(parse_gtk_theme_name_is_dark("'Adwaita-dark'\n"), Some(true));
        assert_eq!(parse_gtk_theme_name_is_dark("Adwaita:dark"), Some(true));
        assert_eq!(parse_gtk_theme_name_is_dark("'Yaru-dark'"), Some(true));
        assert_eq!(parse_gtk_theme_name_is_dark("'Adwaita'\n"), Some(false));
        assert_eq!(parse_gtk_theme_name_is_dark("   "), None);
    }
}
