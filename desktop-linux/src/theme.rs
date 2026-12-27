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
    pub on_danger: String,
    pub warning: String,
    pub warning_soft: String,
    pub caution: String,
    pub success: String,
    pub success_soft: String,
    pub user_bubble: String,
    pub user_bubble_text: String,
    pub bot_bubble_in: String,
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
    (24.0, 24.0, 24.0)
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
    if lum > 0.42 {
        "#0D0D0D".to_string()
    } else {
        "#FFFFFF".to_string()
    }
}

/// Clamps a user-provided custom accent color into a readable luminance range
/// (Dark mode `lum >= 0.22`, Light mode `lum <= 0.36`, strictly `<= 0.40`),
/// matching macOS `MiloColorMath.ensureReadableAccentHex` and Android `ensureReadableAccentArgb`.
pub fn ensure_readable_accent_hex(raw_hex: &str, is_dark: bool) -> String {
    let s = raw_hex.trim();
    if !is_valid_hex_color(s) {
        return if is_dark { "#5B9BFF" } else { "#1A56DB" }.to_string();
    }
    let normalized = s.to_ascii_uppercase();
    let rgb = parse_hex_rgb(&normalized);
    let lum = relative_luminance(rgb);
    if is_dark {
        if lum >= 0.22 {
            return normalized;
        }
        for step in 1..=20 {
            let t = step as f64 / 20.0;
            let nr = (rgb.0 + (236.0 - rgb.0) * t).round().clamp(0.0, 255.0) as u8;
            let ng = (rgb.1 + (236.0 - rgb.1) * t).round().clamp(0.0, 255.0) as u8;
            let nb = (rgb.2 + (236.0 - rgb.2) * t).round().clamp(0.0, 255.0) as u8;
            if relative_luminance((nr as f64, ng as f64, nb as f64)) >= 0.24 {
                return format!("#{nr:02X}{ng:02X}{nb:02X}");
            }
        }
        "#ECECEC".to_string()
    } else {
        if lum <= 0.36 {
            return normalized;
        }
        for step in 1..=20 {
            let t = step as f64 / 20.0;
            let nr = (rgb.0 + (13.0 - rgb.0) * t).round().clamp(0.0, 255.0) as u8;
            let ng = (rgb.1 + (13.0 - rgb.1) * t).round().clamp(0.0, 255.0) as u8;
            let nb = (rgb.2 + (13.0 - rgb.2) * t).round().clamp(0.0, 255.0) as u8;
            if relative_luminance((nr as f64, ng as f64, nb as f64)) <= 0.34 {
                return format!("#{nr:02X}{ng:02X}{nb:02X}");
            }
        }
        "#0D0D0D".to_string()
    }
}

pub fn hex_to_rgba_css(hex: &str, alpha: f64) -> String {
    let (r, g, b) = parse_hex_rgb(hex);
    format!("rgba({}, {}, {}, {:.3})", r as u8, g as u8, b as u8, alpha)
}

pub fn resolve_accent_hex(preset: ThemeColorPreset, custom_hex: &str, is_dark: bool) -> String {
    match preset {
        ThemeColorPreset::OBSIDIAN => if is_dark { "#ECECEC" } else { "#0D0D0D" }.into(),
        ThemeColorPreset::OCEAN_BLUE => if is_dark { "#5B9BFF" } else { "#1A56DB" }.into(),
        ThemeColorPreset::EMERALD => if is_dark { "#19C396" } else { "#0F8A68" }.into(),
        ThemeColorPreset::TWILIGHT_PURPLE => if is_dark { "#8B7CFF" } else { "#5B46E5" }.into(),
        ThemeColorPreset::WARM_AMBER => if is_dark { "#F59E0B" } else { "#B45309" }.into(),
        ThemeColorPreset::CRIMSON_ROSE => if is_dark { "#FB4D70" } else { "#BE123C" }.into(),
        ThemeColorPreset::MIST_SLATE => if is_dark { "#A3A3A3" } else { "#5D5D5D" }.into(),
        ThemeColorPreset::CUSTOM => ensure_readable_accent_hex(custom_hex, is_dark),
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
                bg_primary: "#181818".into(),
                bg_chat: "#212121".into(),
                bg_rail: "#171717".into(),
                bg_sidebar: "#171717".into(),
                bg_surface: "#282828".into(),
                bg_elevated: "#2F2F2F".into(),
                bg_hover: "rgba(255, 255, 255, 0.06)".into(),
                bg_active: "rgba(255, 255, 255, 0.10)".into(),
                composer_bg: "#303030".into(),
                text_primary: "#ECECEC".into(),
                text_secondary: "#B4B4B4".into(),
                text_muted: "#8E8E8E".into(),
                border: "rgba(255, 255, 255, 0.08)".into(),
                border_strong: "rgba(255, 255, 255, 0.14)".into(),
                accent_soft: hex_to_rgba_css(&accent_hex, 0.16),
                accent: accent_hex,
                on_accent,
                danger: "#FF5147".into(),
                danger_soft: "rgba(255, 81, 71, 0.16)".into(),
                on_danger: "#FFFFFF".into(),
                warning: "#F59E0B".into(),
                warning_soft: "rgba(245, 158, 11, 0.16)".into(),
                caution: "#FB923C".into(),
                success: "#19C396".into(),
                success_soft: "rgba(25, 195, 150, 0.16)".into(),
                user_bubble: bubble_hex,
                user_bubble_text: bubble_ink,
                bot_bubble_in: "#2A2A2A".into(),
                code_bg: "#171717".into(),
                code_text: "#ECECEC".into(),
                hero_bg: "#171717".into(),
                segmented_track: "#282828".into(),
                segmented_active: "#3A3A3A".into(),
            }
        } else {
            Self {
                is_dark: false,
                bg_primary: "#F4F4F4".into(),
                bg_chat: "#F9F9F9".into(),
                bg_rail: "#F3F3F3".into(),
                bg_sidebar: "#F3F3F3".into(),
                bg_surface: "#FFFFFF".into(),
                bg_elevated: "#EFEFEF".into(),
                bg_hover: "rgba(13, 13, 13, 0.045)".into(),
                bg_active: "rgba(13, 13, 13, 0.075)".into(),
                composer_bg: "#FFFFFF".into(),
                text_primary: "#0D0D0D".into(),
                text_secondary: "#5D5D5D".into(),
                text_muted: "#868686".into(),
                border: "rgba(0, 0, 0, 0.06)".into(),
                border_strong: "rgba(0, 0, 0, 0.11)".into(),
                accent_soft: hex_to_rgba_css(&accent_hex, 0.11),
                accent: accent_hex,
                on_accent,
                danger: "#E53935".into(),
                danger_soft: "rgba(229, 57, 53, 0.11)".into(),
                on_danger: "#FFFFFF".into(),
                warning: "#D97706".into(),
                warning_soft: "rgba(217, 119, 6, 0.11)".into(),
                caution: "#EA580C".into(),
                success: "#0F8A68".into(),
                success_soft: "rgba(15, 138, 104, 0.11)".into(),
                user_bubble: bubble_hex,
                user_bubble_text: bubble_ink,
                bot_bubble_in: "#F3F3F3".into(),
                code_bg: "#171717".into(),
                code_text: "#ECECEC".into(),
                hero_bg: "#171717".into(),
                segmented_track: "#EDEDED".into(),
                segmented_active: "#FFFFFF".into(),
            }
        }
    }

    /// Generates the complete Milo Design System v2.0 Porcelain / Obsidian GTK4 CSS stylesheet.
    pub fn build_css(&self, font_scale: ChatFontScale) -> String {
        let chat_px = font_scale.body_px();
        let h1_px = chat_px + 6.0;
        let h2_px = chat_px + 3.5;
        let h3_px = chat_px + 1.5;
        let shadow_card = if self.is_dark {
            "0 2px 10px rgba(0, 0, 0, 0.28)"
        } else {
            "0 2px 10px rgba(0, 0, 0, 0.05)"
        };
        // Refined lightweight elevation blur so GSK software/GL renderer stays fast while keeping the floating capsule feel
        let shadow_composer = if self.is_dark {
            "0 2px 10px rgba(0, 0, 0, 0.30)"
        } else {
            "0 2px 10px rgba(0, 0, 0, 0.06)"
        };
        let shadow_popover = if self.is_dark {
            "0 4px 14px rgba(0, 0, 0, 0.34)"
        } else {
            "0 4px 14px rgba(0, 0, 0, 0.08)"
        };
        let shadow_toast = if self.is_dark {
            "0 6px 18px rgba(0, 0, 0, 0.34)"
        } else {
            "0 6px 18px rgba(0, 0, 0, 0.08)"
        };
        let shadow_toast_card = if self.is_dark {
            "0 8px 22px rgba(0, 0, 0, 0.32)"
        } else {
            "0 8px 20px rgba(0, 0, 0, 0.08)"
        };
        let shadow_overlay = if self.is_dark {
            "0 8px 24px rgba(0, 0, 0, 0.36)"
        } else {
            "0 8px 20px rgba(0, 0, 0, 0.10)"
        };
        let shadow_switch_knob = if self.is_dark {
            "0 1px 3px rgba(0, 0, 0, 0.30)"
        } else {
            "0 1px 2px rgba(0, 0, 0, 0.10)"
        };
        let shadow_seg_active = if self.is_dark {
            "0 1px 2px rgba(0, 0, 0, 0.24)"
        } else {
            "0 1px 2px rgba(0, 0, 0, 0.06)"
        };
        let rail_active_pill = if self.is_dark {
            "rgba(255, 255, 255, 0.11)"
        } else {
            "rgba(0, 0, 0, 0.068)"
        };
        let sidebar_frosted_bg = if self.is_dark {
            "rgba(23, 23, 23, 0.90)"
        } else {
            "rgba(243, 243, 243, 0.90)"
        };
        let sidebar_hairline = if self.is_dark {
            "rgba(255, 255, 255, 0.05)"
        } else {
            "rgba(0, 0, 0, 0.045)"
        };
        let quota_track_bg = if self.is_dark {
            "rgba(255, 255, 255, 0.06)"
        } else {
            "#F0F0F0"
        };
        let quota_fill_bg = if self.is_dark {
            "rgba(255, 255, 255, 0.11)"
        } else {
            "rgba(0, 0, 0, 0.085)"
        };
        let switch_off_bg = if self.is_dark {
            "rgba(255, 255, 255, 0.14)"
        } else {
            "rgba(0, 0, 0, 0.12)"
        };
        let switch_off_knob = if self.is_dark { "#D4D4D4" } else { "#FFFFFF" };
        let table_alt_bg = if self.is_dark {
            "rgba(255, 255, 255, 0.03)"
        } else {
            "rgba(0, 0, 0, 0.025)"
        };
        let popover_seg_track = if self.is_dark {
            self.bg_chat.as_str()
        } else {
            self.segmented_track.as_str()
        };
        let bg_press = if self.is_dark {
            "rgba(255, 255, 255, 0.16)"
        } else {
            "rgba(13, 13, 13, 0.14)"
        };

        format!(
            r#"
@keyframes milo-breathe {{
    0% {{ opacity: 0.35; }}
    50% {{ opacity: 1.0; }}
    100% {{ opacity: 0.35; }}
}}

window.milo-window {{
    background-color: {bg_chat};
    color: {text_primary};
    font-family: "Inter", "Ubuntu Sans", "Noto Sans CJK SC", "Noto Sans CJK HK", sans-serif;
    font-size: 14.5px;
}}

/* Global native-theme sanitization so system theme gradients never bleed over Milo controls */
window.milo-window button,
popover button {{
    background-image: none;
    border-image: none;
    text-shadow: none;
    outline: none;
}}
window.milo-window button:focus-visible,
popover button:focus-visible {{
    outline: 2px solid {accent_soft};
    outline-offset: -2px;
}}
window.milo-window separator,
popover separator {{
    background-color: {border};
    background-image: none;
    min-width: 1px;
    min-height: 1px;
}}

/* Native headerbar blend (main window + modals) */
window.milo-window headerbar,
headerbar.milo-titlebar {{
    background-color: {bg_rail};
    background-image: none;
    color: {text_primary};
    border-bottom: 1px solid {border};
    box-shadow: none;
    min-height: 36px;
    padding: 0 10px;
}}
window.milo-window headerbar windowcontrols button,
window.milo-window headerbar windowcontrols button.close,
headerbar.milo-titlebar windowcontrols button,
headerbar.milo-titlebar windowcontrols button.close {{
    background-color: transparent;
    background-image: none;
    border: none;
    box-shadow: none;
    border-radius: 999px;
    min-width: 24px;
    min-height: 24px;
    padding: 0;
    color: {text_secondary};
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
window.milo-window headerbar windowcontrols button > image,
headerbar.milo-titlebar windowcontrols button > image {{
    background-color: transparent;
    background-image: none;
    color: {text_secondary};
}}
window.milo-window headerbar windowcontrols button:hover,
headerbar.milo-titlebar windowcontrols button:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
window.milo-window headerbar windowcontrols button:active,
headerbar.milo-titlebar windowcontrols button:active {{
    background-color: {bg_active};
}}
window.milo-window headerbar windowcontrols button:hover > image,
headerbar.milo-titlebar windowcontrols button:hover > image {{
    color: {text_primary};
}}
window.milo-window headerbar windowcontrols button.close:hover,
headerbar.milo-titlebar windowcontrols button.close:hover {{
    background-color: {danger_soft};
    color: {danger};
}}
window.milo-window headerbar windowcontrols button.close:hover > image,
headerbar.milo-titlebar windowcontrols button.close:hover > image {{
    color: {danger};
}}
button.milo-header-host-pill {{
    background-color: transparent;
    background-image: none;
    color: {text_secondary};
    border: none;
    box-shadow: none;
    border-radius: 8px;
    padding: 2px 8px;
    min-height: 24px;
    font-size: 13px;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-header-host-pill:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
button.milo-header-host-pill:active {{
    background-color: {bg_active};
}}
button.milo-header-search-pill {{
    background-color: {bg_elevated};
    background-image: none;
    color: {text_muted};
    border: 1px solid {border};
    box-shadow: none;
    border-radius: 999px;
    padding: 2px 12px;
    min-height: 26px;
    font-size: 13px;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), border-color 120ms cubic-bezier(0.22, 1, 0.36, 1), color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-header-search-pill:hover {{
    background-color: {bg_hover};
    border-color: {border_strong};
    color: {text_primary};
}}
button.milo-header-search-pill:active {{
    background-color: {bg_active};
}}

/* Borderless Activity Rail (52px) */
.milo-rail {{
    background-color: {bg_rail};
    border-right: none;
    padding: 8px 6px 12px 6px;
}}
.milo-rail-btn {{
    background: transparent;
    background-image: none;
    border: none;
    box-shadow: none;
    border-radius: 10px;
    min-width: 38px;
    min-height: 38px;
    padding: 0;
    color: {text_secondary};
    transition: none;
}}
.milo-rail-btn:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
.milo-rail-btn:active {{
    background-color: {bg_press};
    transition: none;
}}
.milo-rail-btn.active {{
    background-color: {rail_active_pill};
    border: none;
    box-shadow: none;
    color: {text_primary};
}}
.milo-rail-btn.active:active {{
    background-color: {bg_press};
    transition: none;
}}
.milo-rail-sep {{
    background-color: {border};
    min-height: 1px;
    margin: 4px 8px;
}}
.milo-conn-dot-online {{
    background-color: {success};
    border-radius: 999px;
    padding: 0;
    min-width: 8px;
    min-height: 8px;
    border: 1.5px solid {bg_rail};
}}
.milo-conn-dot-connecting {{
    background-color: {warning};
    border-radius: 999px;
    padding: 0;
    min-width: 8px;
    min-height: 8px;
    border: 1.5px solid {bg_rail};
}}
.milo-live-dot {{
    background-color: {accent};
    border-radius: 999px;
    min-width: 7px;
    min-height: 7px;
    animation: milo-breathe 2.4s ease-in-out infinite;
}}

/* Frosted Sidebar (256px / 224px narrow) */
.milo-sidebar {{
    background-color: {sidebar_frosted_bg};
    border-right: 1px solid {sidebar_hairline};
}}
.milo-sidebar-header {{
    min-height: 50px;
    padding: 0 12px;
    border-bottom: 1px solid {sidebar_hairline};
}}
.milo-sidebar-row {{
    background: transparent;
    background-image: none;
    border: none;
    box-shadow: none;
    border-radius: 10px;
    padding: 8px 10px;
    color: {text_primary};
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
.milo-sidebar-row:hover {{
    background-color: {bg_hover};
}}
.milo-sidebar-row:active {{
    background-color: {bg_press};
    transition: none;
}}
.milo-sidebar-row.active {{
    background-color: {rail_active_pill};
}}
.milo-sidebar-row.active:active {{
    background-color: {bg_press};
    transition: none;
}}
button.milo-row-more-btn {{
    opacity: 0;
    transition: opacity 120ms cubic-bezier(0.22, 1, 0.36, 1), background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-row-more-btn.revealed,
button.milo-row-more-btn:hover,
button.milo-row-more-btn:focus,
button.milo-row-more-btn:active {{
    opacity: 1;
}}
button.milo-row-more-btn:active {{
    background-color: {bg_active};
}}
button.milo-flat-btn {{
    background: transparent;
    background-image: none;
    border: none;
    box-shadow: none;
    border-radius: 8px;
    padding: 2px 4px;
    color: {text_primary};
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-flat-btn:hover {{
    background-color: {bg_hover};
}}
button.milo-flat-btn:active {{
    background-color: {bg_active};
}}
.milo-section-title {{
    color: {text_muted};
    font-size: 13px;
    font-weight: 600;
    padding: 6px 10px 2px 10px;
}}

/* Stage & Topbar */
.milo-stage {{
    background-color: {bg_chat};
}}
.milo-canvas {{
    background-color: {bg_chat};
}}
.milo-panel-canvas {{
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
    background-color: {bg_primary};
    border-left: 1px solid {border};
}}
.milo-inspector-header {{
    background-color: {bg_sidebar};
    border-bottom: 1px solid {border};
    min-height: 50px;
    padding: 0 10px;
}}

/* Typography (Design System v2.0 >= 13px Floor) */
.milo-title {{
    color: {text_primary};
    font-size: 16.5px;
    font-weight: 600;
}}
.milo-title-lg {{
    color: {text_primary};
    font-size: 22px;
    font-weight: 700;
}}
.milo-hero-title {{
    color: {text_primary};
    font-size: 26px;
    font-weight: 700;
}}
.milo-greeting-quote {{
    color: {text_primary};
    font-size: 26px;
    font-weight: 500;
    letter-spacing: 0.8px;
}}
.milo-greeting-quote-latin {{
    color: {text_primary};
    font-size: 24px;
    font-weight: 500;
    letter-spacing: -0.2px;
}}
.milo-secondary {{
    color: {text_secondary};
    font-size: 13.5px;
}}
.milo-muted {{
    color: {text_muted};
    font-size: 13px;
}}
.milo-caution {{
    color: {caution};
}}
.milo-mono {{
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", "DejaVu Sans Mono", monospace;
    font-size: 13.5px;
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
    margin-top: 12px;
    margin-bottom: 4px;
}}
.milo-md-h2 {{
    color: {text_primary};
    font-size: {h2_px}px;
    font-weight: 700;
    margin-top: 10px;
    margin-bottom: 3px;
}}
.milo-md-h3 {{
    color: {text_primary};
    font-size: {h3_px}px;
    font-weight: 600;
    margin-top: 8px;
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
    border-radius: 18px;
    padding: 10px 15px;
}}
.milo-user-bubble label {{
    color: {user_bubble_text};
}}
.milo-bot-bubble {{
    background-color: {bot_bubble_in};
    border: none;
    border-radius: 18px;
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
.milo-code-header button.milo-icon-btn {{
    color: #B4B4B4;
}}
.milo-code-header button.milo-icon-btn:hover {{
    background-color: rgba(255, 255, 255, 0.12);
    color: #FFFFFF;
}}
.milo-code-lang {{
    color: #8E8E8E;
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", monospace;
    font-size: 13px;
    font-weight: 600;
}}
.milo-code-text {{
    background-color: transparent;
    color: {code_text};
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", "DejaVu Sans Mono", monospace;
    font-size: 13.5px;
}}
.milo-code-text text {{
    background-color: transparent;
    color: {code_text};
}}
.milo-text-preview {{
    background-color: {bg_surface};
    color: {text_primary};
    border: 1px solid {border};
    border-radius: 10px;
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", "DejaVu Sans Mono", monospace;
    font-size: 13.5px;
}}
.milo-text-preview text {{
    background-color: {bg_surface};
    color: {text_primary};
}}

/* Quiet-Luxury Editorial Thinking & Steps */
.milo-trace-card {{
    background-color: transparent;
    border: none;
    border-radius: 10px;
    padding: 0;
}}
.milo-trace-header {{
    background-color: transparent;
    background-image: none;
    border: none;
    border-radius: 8px;
    padding: 4px 6px 4px 0px;
    min-height: 28px;
    box-shadow: none;
    color: {text_secondary};
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
.milo-trace-header:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
.milo-trace-header:active {{
    background-color: {bg_active};
}}
.milo-trace-title-error {{
    color: {danger};
    font-weight: 600;
}}
.milo-trace-header-sep {{
    background-color: transparent;
    min-height: 0px;
    margin: 0;
}}
.milo-trace-chevron {{
    transform: rotate(0deg);
    transition: transform 240ms cubic-bezier(0.22, 1, 0.36, 1);
}}
.milo-trace-chevron.milo-open {{
    transform: rotate(180deg);
}}
.milo-trace-body {{
    padding: 4px 2px 6px 0px;
    opacity: 0;
    transition: opacity 220ms cubic-bezier(0.22, 1, 0.36, 1);
}}
.milo-trace-body.milo-open {{
    opacity: 1;
}}
.milo-thinking-quote {{
    border-left: 1.5px solid {border};
    margin-left: 6px;
    padding-left: 11px;
}}
.milo-trace-sep {{
    background-color: {border};
    min-height: 1px;
    margin: 4px 0;
}}
.milo-step-row {{
    background-color: {bg_surface};
    border: 1px solid {border};
    border-radius: 8px;
    padding: 6px 10px;
}}

/* Markdown Tables */
.milo-table-card {{
    background-color: {bg_surface};
    border: 1px solid {border_strong};
    border-radius: 10px;
    padding: 0;
}}
.milo-table-header-cell {{
    background-color: {bg_elevated};
    border-bottom: 1px solid {border_strong};
    padding: 11px 14px;
    color: {text_primary};
    font-weight: 600;
}}
.milo-table-cell {{
    padding: 10px 14px;
    border-bottom: 1px solid {border};
}}
.milo-table-cell-alt {{
    background-color: {table_alt_bg};
    padding: 10px 14px;
    border-bottom: 1px solid {border};
}}
.milo-table-col-divider {{
    border-right: 1px solid {border};
}}
.milo-table-row-last {{
    border-bottom: none;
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
    background-image: none;
    border: 1px solid {border};
    box-shadow: none;
    border-radius: 14px;
    padding: 12px 14px;
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1), border-color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-card-flat:hover {{
    background-color: {bg_hover};
    border-color: {border_strong};
}}
button.milo-card-flat:active {{
    background-color: {bg_press};
    transition: none;
}}
.milo-hero-card {{
    background-color: {hero_bg};
    color: #ECECEC;
    border-radius: 18px;
    padding: 18px 20px;
    border: 1px solid rgba(255, 255, 255, 0.10);
}}
.milo-hero-card label {{
    color: #ECECEC;
}}
.milo-hero-card .milo-muted,
.milo-hero-card .milo-hero-muted {{
    color: #B4B4B4;
}}
.milo-hero-card progressbar.milo-progress trough {{
    background-color: rgba(255, 255, 255, 0.16);
    background-image: none;
    border: none;
}}
.milo-hero-card progressbar.milo-progress progress {{
    background-color: rgba(255, 255, 255, 0.92);
    background-image: none;
    border: none;
}}
.milo-hero-card progressbar.milo-progress.milo-bar-warn progress {{
    background-color: #F59E0B;
}}
.milo-hero-card progressbar.milo-progress.milo-bar-danger progress {{
    background-color: #FF5147;
}}
.milo-approval-card {{
    background-color: {warning_soft};
    border: 1px solid {warning};
    border-radius: 14px;
    padding: 12px 14px;
}}
.milo-danger-card {{
    background-color: {danger_soft};
    border: 1px solid {danger};
    border-radius: 14px;
    padding: 10px 14px;
}}
.milo-diff-add {{
    color: {success};
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", monospace;
    font-size: 13px;
    font-feature-settings: "tnum";
}}
.milo-diff-del {{
    color: {danger};
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", monospace;
    font-size: 13px;
    font-feature-settings: "tnum";
}}
.milo-diff-hunk {{
    color: {accent};
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", monospace;
    font-size: 13px;
    font-weight: 600;
}}
button.milo-model-trigger {{
    background-color: transparent;
    background-image: none;
    color: {text_primary};
    border: 1px solid transparent;
    box-shadow: none;
    border-radius: 10px;
    padding: 4px 10px;
    min-height: 30px;
    font-size: 13.5px;
    font-weight: 500;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), border-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-model-trigger:hover {{
    background-color: {bg_hover};
    border-color: {border};
}}
button.milo-model-trigger:active {{
    background-color: {bg_active};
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
.milo-composer-placeholder {{
    color: {text_muted};
    font-size: {chat_px}px;
    padding: 2px 4px;
}}

/* Segmented Controls & Avatar Picker */
.milo-segmented-track {{
    background-color: {segmented_track};
    border: 1px solid {border};
    border-radius: 10px;
    padding: 3px;
}}
popover .milo-segmented-track {{
    background-color: {popover_seg_track};
    border: 1px solid {border};
    border-radius: 10px;
    padding: 3px;
}}
button.milo-seg-btn {{
    background-color: transparent;
    background-image: none;
    color: {text_muted};
    border: none;
    box-shadow: none;
    border-radius: 8px;
    padding: 4px 6px;
    min-height: 28px;
    font-size: 13px;
    font-weight: 500;
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1), color 160ms cubic-bezier(0.22, 1, 0.36, 1), box-shadow 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-seg-btn:hover {{
    color: {text_primary};
}}
button.milo-seg-btn:active {{
    background-color: {bg_active};
}}
button.milo-seg-btn.active {{
    background-color: {segmented_active};
    color: {text_primary};
    font-weight: 600;
    box-shadow: {shadow_seg_active};
}}
button.milo-seg-btn.active:active {{
    background-color: {bg_active};
}}
button.milo-provider-seg-btn {{
    background-color: transparent;
    background-image: none;
    color: {text_muted};
    border: none;
    box-shadow: none;
    border-radius: 8px;
    padding: 6px 4px;
    min-height: 44px;
    font-size: 13px;
    font-weight: 500;
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1), color 160ms cubic-bezier(0.22, 1, 0.36, 1), box-shadow 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-provider-seg-btn:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
button.milo-provider-seg-btn:active {{
    background-color: {bg_active};
    color: {text_primary};
}}
button.milo-provider-seg-btn.active {{
    background-color: {segmented_active};
    color: {text_primary};
    font-weight: 600;
    box-shadow: {shadow_seg_active};
}}
button.milo-provider-seg-btn.active:active {{
    background-color: {bg_active};
}}
button.milo-provider-seg-btn.disabled-provider {{
    opacity: 0.48;
}}
button.milo-fast-seg-btn {{
    background-color: transparent;
    background-image: none;
    color: {text_muted};
    border: 1px solid transparent;
    box-shadow: none;
    border-radius: 8px;
    padding: 4px 10px;
    min-height: 28px;
    font-size: 13px;
    font-weight: 500;
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1), color 160ms cubic-bezier(0.22, 1, 0.36, 1), border-color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-fast-seg-btn:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
button.milo-fast-seg-btn:active {{
    background-color: {bg_active};
    color: {text_primary};
}}
button.milo-fast-seg-btn.active {{
    background-color: {segmented_active};
    color: {accent};
    border-color: {accent};
    font-weight: 600;
    box-shadow: {shadow_seg_active};
}}
button.milo-fast-seg-btn.active:active {{
    background-color: {bg_active};
}}
.milo-model-list-card {{
    background-color: {bg_elevated};
    border: 1px solid {border};
    border-radius: 14px;
    padding: 0;
}}
button.milo-model-list-card {{
    background-color: {bg_elevated};
    background-image: none;
    border: 1px solid {border};
    border-radius: 14px;
    padding: 8px 12px;
    min-height: 52px;
    box-shadow: none;
    color: {text_primary};
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), border-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-model-list-card:hover {{
    background-color: {bg_hover};
}}
button.milo-model-list-card:active {{
    background-color: {bg_active};
}}
button.milo-model-list-card.active {{
    border-color: {accent};
}}
button.milo-model-row {{
    background-color: transparent;
    background-image: none;
    border: none;
    box-shadow: none;
    border-radius: 0;
    padding: 8px 12px;
    min-height: 54px;
    color: {text_primary};
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-model-row:hover {{
    background-color: {bg_hover};
}}
button.milo-model-row:active {{
    background-color: {bg_active};
}}
.milo-model-row-title {{
    color: {text_primary};
    font-size: 14.5px;
    font-weight: 500;
}}
.milo-model-row-title.selected {{
    font-weight: 600;
}}
.milo-model-divider {{
    background-color: {border};
    min-height: 1px;
    margin-left: 12px;
}}
button.milo-avatar-pick-btn {{
    background-color: {bg_elevated};
    background-image: none;
    border: 1.5px solid transparent;
    box-shadow: none;
    border-radius: 10px;
    padding: 4px;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), border-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-avatar-pick-btn:hover {{
    border-color: {border_strong};
}}
button.milo-avatar-pick-btn:active {{
    background-color: {bg_active};
}}
button.milo-avatar-pick-btn.active {{
    background-color: {accent_soft};
    border-color: {accent};
}}

/* Video Thumbnail Overlays */
.milo-video-play-badge {{
    background-color: rgba(0, 0, 0, 0.62);
    border-radius: 999px;
    min-width: 38px;
    min-height: 38px;
    padding: 0;
    border: 1px solid rgba(255, 255, 255, 0.22);
}}
.milo-media-dur-pill {{
    background-color: rgba(0, 0, 0, 0.72);
    color: #FFFFFF;
    border-radius: 999px;
    padding: 2px 7px;
    font-size: 13px;
    font-weight: 600;
    font-family: "JetBrains Mono", "Ubuntu Sans Mono", monospace;
    font-feature-settings: "tnum";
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
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-icon-btn:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
button.milo-icon-btn:active {{
    background-color: {bg_active};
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
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), border-color 120ms cubic-bezier(0.22, 1, 0.36, 1), color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-pill-btn:hover {{
    background-color: {bg_hover};
    border-color: {border_strong};
}}
button.milo-pill-btn:active {{
    background-color: {bg_active};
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
    transition: opacity 120ms cubic-bezier(0.22, 1, 0.36, 1), background-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-primary-btn label {{
    color: {on_accent};
}}
button.milo-primary-btn:hover {{
    opacity: 0.90;
}}
button.milo-primary-btn:active {{
    opacity: 0.80;
}}
button.milo-danger-btn {{
    background-color: {danger};
    color: {on_danger};
    border: none;
    box-shadow: none;
    border-radius: 10px;
    padding: 6px 14px;
    min-height: 32px;
    font-size: 13.5px;
    font-weight: 600;
    transition: opacity 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-danger-btn label {{
    color: {on_danger};
}}
button.milo-danger-btn:hover {{
    opacity: 0.90;
}}
button.milo-danger-btn:active {{
    opacity: 0.80;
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
    transition: opacity 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-send-circle:hover {{
    opacity: 0.90;
}}
button.milo-send-circle:active {{
    opacity: 0.80;
}}
button.milo-stop-circle {{
    background-color: {danger};
    color: {on_danger};
    border: none;
    box-shadow: none;
    border-radius: 999px;
    min-width: 34px;
    min-height: 34px;
    padding: 0;
    transition: opacity 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-stop-circle:hover {{
    opacity: 0.90;
}}
button.milo-stop-circle:active {{
    opacity: 0.80;
}}
button.milo-chip-btn {{
    background-color: {bg_elevated};
    color: {text_secondary};
    border: 1px solid {border};
    box-shadow: none;
    border-radius: 8px;
    padding: 3px 9px;
    min-height: 26px;
    font-size: 13px;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), border-color 120ms cubic-bezier(0.22, 1, 0.36, 1), color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-chip-btn:hover {{
    background-color: {bg_hover};
    color: {text_primary};
}}
button.milo-chip-btn:active {{
    background-color: {bg_active};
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
    font-size: 13px;
    font-weight: 600;
}}
.milo-badge-accent {{
    background-color: {accent_soft};
    color: {accent};
    border-radius: 999px;
    padding: 2px 8px;
    font-size: 13px;
    font-weight: 600;
}}
.milo-badge-success {{
    background-color: {success_soft};
    color: {success};
    border-radius: 999px;
    padding: 2px 8px;
    font-size: 13px;
    font-weight: 600;
}}
.milo-badge-warning {{
    background-color: {warning_soft};
    color: {warning};
    border-radius: 999px;
    padding: 2px 8px;
    font-size: 13px;
    font-weight: 600;
}}
.milo-badge-danger {{
    background-color: {danger};
    color: {on_danger};
    border-radius: 999px;
    padding: 1px 6px;
    font-size: 13px;
    font-weight: 700;
    font-feature-settings: "tnum";
}}
.milo-unread-dot {{
    background-color: {accent};
    border-radius: 999px;
    min-width: 7px;
    min-height: 7px;
}}

/* Inputs & Native Form Controls */
entry.milo-entry,
searchentry.milo-entry,
passwordentry.milo-entry {{
    background-color: {bg_elevated};
    background-image: none;
    color: {text_primary};
    border: 1px solid {border};
    border-radius: 8px;
    padding: 6px 10px;
    min-height: 32px;
    box-shadow: none;
    transition: border-color 160ms cubic-bezier(0.22, 1, 0.36, 1), background-color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
passwordentry.milo-entry > text {{
    background-color: transparent;
    color: {text_primary};
}}
entry.milo-entry:focus-within,
searchentry.milo-entry:focus-within,
passwordentry.milo-entry:focus-within {{
    border-color: {accent};
    outline: none;
    box-shadow: none;
}}
textview.milo-textarea {{
    background-color: {bg_elevated};
    color: {text_primary};
    border: 1px solid {border};
    border-radius: 8px;
    padding: 6px;
}}
textview.milo-textarea text {{
    background-color: {bg_elevated};
    color: {text_primary};
}}

switch {{
    background-color: {switch_off_bg};
    background-image: none;
    border: 1px solid {border_strong};
    border-radius: 999px;
    min-width: 42px;
    min-height: 24px;
    padding: 2px;
    box-shadow: none;
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1), border-color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
switch:checked {{
    background-color: {accent};
    border-color: {accent};
}}
switch > slider {{
    background-color: {switch_off_knob};
    background-image: none;
    border: none;
    border-radius: 999px;
    min-width: 18px;
    min-height: 18px;
    box-shadow: {shadow_switch_knob};
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1), margin 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
switch:checked > slider {{
    background-color: {on_accent};
}}
switch image {{
    color: transparent;
}}

checkbutton check {{
    background-color: {bg_elevated};
    background-image: none;
    border: 1.5px solid {border_strong};
    border-radius: 6px;
    min-width: 17px;
    min-height: 17px;
    box-shadow: none;
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1), border-color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
checkbutton:checked check {{
    background-color: {accent};
    border-color: {accent};
    color: {on_accent};
}}

/* Popovers & Dialogs */
popover > contents {{
    background-color: {bg_surface};
    background-image: none;
    color: {text_primary};
    border: 1px solid {border_strong};
    border-radius: 14px;
    padding: 8px;
    box-shadow: {shadow_popover};
}}
popover > arrow {{
    background-color: {bg_surface};
    border: 1px solid {border_strong};
}}
.milo-toast {{
    background-color: {hero_bg};
    color: #ECECEC;
    border: 1px solid rgba(255, 255, 255, 0.14);
    border-radius: 14px;
    padding: 9px 16px;
    box-shadow: {shadow_toast};
}}
.milo-toast label {{
    color: #ECECEC;
}}
button.milo-toast-card {{
    background-color: {bg_surface};
    background-image: none;
    color: {text_primary};
    border: 1px solid {border_strong};
    border-radius: 14px;
    padding: 10px 12px;
    box-shadow: {shadow_toast_card};
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), border-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-toast-card:hover {{
    background-color: {bg_elevated};
}}
button.milo-toast-card:active {{
    background-color: {bg_active};
}}
.milo-toast-badge {{
    min-width: 32px;
    min-height: 32px;
    border-radius: 999px;
    background-color: {accent_soft};
    color: {accent};
    font-weight: 700;
    font-size: 13px;
}}
.milo-toast-title {{
    color: {text_primary};
    font-weight: 600;
    font-size: 13.5px;
}}
.milo-toast-body {{
    color: {text_secondary};
    font-size: 13px;
}}
.milo-device-overlay {{
    background-color: {bg_surface};
    border: 1.5px solid {warning};
    border-radius: 14px;
    padding: 14px 16px;
    box-shadow: {shadow_overlay};
}}

/* Progress bar */
progressbar.milo-progress trough {{
    background-color: {bg_elevated};
    background-image: none;
    border: none;
    border-radius: 999px;
    min-height: 6px;
    margin: 0;
}}
progressbar.milo-progress progress {{
    background-color: {accent};
    background-image: none;
    border: none;
    border-radius: 999px;
    min-height: 6px;
    margin: 0;
}}

/* Embedded-text quota pill bar (Neutral monochrome fill matching macOS & Android) */
progressbar.milo-quota-pill trough {{
    background-color: {quota_track_bg};
    background-image: none;
    border: none;
    border-radius: 10px;
    min-height: 38px;
    margin: 0;
}}
progressbar.milo-quota-pill progress {{
    background-color: {quota_fill_bg};
    background-image: none;
    border: none;
    border-radius: 10px;
    min-height: 38px;
    margin: 0;
    transition: background-color 180ms cubic-bezier(0.22, 1, 0.36, 1);
}}
progressbar.milo-quota-pill.milo-quota-warn progress {{
    background-color: {warning_soft};
}}
progressbar.milo-quota-pill.milo-quota-danger progress {{
    background-color: {danger_soft};
}}
.milo-quota-pill-label {{
    color: {text_primary};
    font-size: 13.5px;
    font-weight: 500;
}}
.milo-quota-pill-reset {{
    color: {text_muted};
    font-size: 13px;
    font-feature-settings: "tnum";
}}
.milo-quota-pill-pct {{
    color: {text_primary};
    font-size: 13.5px;
    font-weight: 600;
    font-feature-settings: "tnum";
}}
.milo-quota-pill-pct-danger {{
    color: {danger};
    font-size: 13.5px;
    font-weight: 600;
    font-feature-settings: "tnum";
}}
.milo-quota-divider {{
    background-color: {border};
    min-height: 1px;
}}
.milo-usage-flat-row {{
    background-color: {quota_track_bg};
    border-radius: 10px;
    min-height: 40px;
    padding: 0 14px;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-usage-flat-row {{
    border: none;
    background-image: none;
    box-shadow: none;
}}
button.milo-usage-flat-row:hover {{
    background-color: {bg_hover};
}}
button.milo-usage-flat-row:active {{
    background-color: {bg_active};
}}
.milo-provider-drawer {{
    background-color: {bg_surface};
    border: 1px solid {border};
    border-radius: 14px;
    padding: 8px 14px 10px 14px;
}}
button.milo-provider-flat-btn {{
    background-color: transparent;
    background-image: none;
    border: none;
    box-shadow: none;
    padding: 4px 2px;
    min-height: 0;
    transition: opacity 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-provider-flat-btn:hover {{
    opacity: 0.85;
}}
button.milo-provider-flat-btn:active {{
    opacity: 0.72;
}}
.milo-status-dot-online {{
    background-color: {success};
    border-radius: 999px;
    min-width: 7px;
    min-height: 7px;
}}
.milo-status-dot-offline {{
    background-color: {text_muted};
    border-radius: 999px;
    min-width: 7px;
    min-height: 7px;
}}
.milo-update-ok-label {{
    color: {success};
    font-size: 13px;
    font-weight: 500;
}}

/* Scrollbar subtlety */
scrollbar {{
    background-color: transparent;
    border: none;
}}
scrollbar trough {{
    background-color: transparent;
    border: none;
}}
scrollbar slider {{
    background-color: {border_strong};
    border-radius: 999px;
    min-width: 5px;
    min-height: 5px;
    margin: 2px;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
scrollbar slider:hover {{
    background-color: {text_muted};
}}
scrolledwindow > undershoot.top,
scrolledwindow > undershoot.bottom,
scrolledwindow > undershoot.left,
scrolledwindow > undershoot.right,
scrolledwindow > overshoot.top,
scrolledwindow > overshoot.bottom {{
    background-image: none;
    background-color: transparent;
}}

/* Android-Parity Multi-Level Settings Primitives */
.milo-settings-group-hdr {{
    color: {text_muted};
    font-size: 13px;
    font-weight: 600;
    padding: 8px 10px 3px 10px;
}}
.milo-settings-card {{
    background-color: {bg_surface};
    border: 1px solid {border};
    border-radius: 14px;
    padding: 0;
}}
.milo-settings-divider {{
    background-color: {border};
    min-height: 1px;
    margin-left: 16px;
    margin-right: 0;
}}
.milo-settings-row-static {{
    padding: 12px 16px;
}}
button.milo-settings-row {{
    background-color: transparent;
    background-image: none;
    color: {text_primary};
    border: none;
    box-shadow: none;
    border-radius: 0;
    padding: 12px 16px;
    transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-settings-row:hover {{
    background-color: {bg_hover};
}}
button.milo-settings-row:active {{
    background-color: {bg_press};
    transition: none;
}}
.milo-settings-icon-box {{
    background-color: {bg_elevated};
    border-radius: 8px;
    min-width: 28px;
    min-height: 28px;
}}
.milo-settings-preview-canvas {{
    background-color: {bg_chat};
    border: 1px solid {border_strong};
    border-radius: 14px;
    padding: 12px;
}}
.milo-settings-preview-pill {{
    background-color: {accent_soft};
    color: {accent};
    border: 1px solid {accent};
    border-radius: 10px;
    padding: 2px 8px;
    font-size: 13px;
    font-weight: 500;
}}
.milo-settings-preview-link {{
    color: {accent};
    font-size: 13px;
    font-weight: 500;
    text-decoration-line: underline;
}}
.milo-settings-preview-bubble {{
    background-color: {user_bubble};
    color: {user_bubble_text};
    border-radius: 14px;
    padding: 7px 13px;
    font-size: 14px;
    font-weight: 500;
}}
.milo-settings-typo-box {{
    background-color: {bg_elevated};
    border-radius: 14px;
    padding: 12px;
}}
.milo-settings-swatch-btn {{
    background-color: transparent;
    background-image: none;
    border: 1px solid transparent;
    border-radius: 10px;
    padding: 8px 4px;
    box-shadow: none;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
.milo-settings-swatch-btn:hover {{
    background-color: {bg_hover};
}}
.milo-settings-swatch-btn:active {{
    background-color: {bg_active};
}}
.milo-settings-swatch-btn.active {{
    background-color: {bg_elevated};
    border-color: {border_strong};
}}
.milo-settings-swatch-btn.active:active {{
    background-color: {bg_active};
}}
.milo-danger-label {{
    color: {danger};
    font-size: 14px;
    font-weight: 500;
}}
button.milo-danger-btn {{
    background-color: {danger_soft};
    background-image: none;
    color: {danger};
    border: none;
    box-shadow: none;
    border-radius: 8px;
    padding: 5px 11px;
    font-size: 13px;
    font-weight: 600;
    transition: background-color 120ms cubic-bezier(0.22, 1, 0.36, 1), opacity 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-danger-btn:hover {{
    background-color: {danger};
    color: {on_danger};
}}
button.milo-danger-btn:active {{
    background-color: {danger};
    color: {on_danger};
    opacity: 0.84;
}}
button.milo-danger-solid-btn {{
    background-color: {danger};
    background-image: none;
    color: {on_danger};
    border: none;
    box-shadow: none;
    border-radius: 10px;
    padding: 8px 16px;
    font-size: 14px;
    font-weight: 600;
    transition: opacity 120ms cubic-bezier(0.22, 1, 0.36, 1);
}}
button.milo-danger-solid-btn:hover {{
    opacity: 0.92;
}}
button.milo-danger-solid-btn:active {{
    opacity: 0.78;
}}
.milo-settings-subbar {{
    background-color: {bg_primary};
    border-bottom: 1px solid {border};
    padding: 8px 20px;
}}
.milo-settings-footer {{
    color: {text_muted};
    font-size: 13px;
    padding: 2px 4px;
}}
"#,
            bg_primary = self.bg_primary,
            bg_chat = self.bg_chat,
            bg_rail = self.bg_rail,
            bg_sidebar = self.bg_sidebar,
            bg_surface = self.bg_surface,
            bg_elevated = self.bg_elevated,
            bg_hover = self.bg_hover,
            bg_active = self.bg_active,
            bg_press = bg_press,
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
            on_danger = self.on_danger,
            warning = self.warning,
            warning_soft = self.warning_soft,
            caution = self.caution,
            success = self.success,
            success_soft = self.success_soft,
            user_bubble = self.user_bubble,
            user_bubble_text = self.user_bubble_text,
            bot_bubble_in = self.bot_bubble_in,
            code_bg = self.code_bg,
            code_text = self.code_text,
            hero_bg = self.hero_bg,
            segmented_track = self.segmented_track,
            segmented_active = self.segmented_active,
            chat_px = chat_px,
            h1_px = h1_px,
            h2_px = h2_px,
            h3_px = h3_px,
            shadow_card = shadow_card,
            shadow_composer = shadow_composer,
            shadow_popover = shadow_popover,
            shadow_toast = shadow_toast,
            shadow_toast_card = shadow_toast_card,
            shadow_overlay = shadow_overlay,
            shadow_switch_knob = shadow_switch_knob,
            shadow_seg_active = shadow_seg_active,
            rail_active_pill = rail_active_pill,
            sidebar_frosted_bg = sidebar_frosted_bg,
            sidebar_hairline = sidebar_hairline,
            quota_track_bg = quota_track_bg,
            quota_fill_bg = quota_fill_bg,
            switch_off_bg = switch_off_bg,
            switch_off_knob = switch_off_knob,
            table_alt_bg = table_alt_bg,
            popover_seg_track = popover_seg_track,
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
#[allow(dead_code)]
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
#[allow(dead_code)]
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

/// Quiet-Luxury monochrome silk shimmer constants matching Android `ShimmerTextView`,
/// iOS `MiloShimmerMath`, and macOS `MiloShimmerMath` (`2800ms` left-to-right sweep).
pub const SHIMMER_PERIOD_SECS: f64 = 2.8;
pub const SHIMMER_MIN_BASE_WIDTH: f64 = 160.0;
pub const SHIMMER_SPAN_FACTOR: f64 = 0.85;
pub const SHIMMER_TRAILING_OVERSHOOT: f64 = 0.35;

/// Normalized left-to-right shimmer sweep phase in `[0.0, 1.0)`.
pub fn shimmer_phase(elapsed_secs: f64) -> f64 {
    if !elapsed_secs.is_finite() {
        return 0.0;
    }
    let rem = elapsed_secs.rem_euclid(SHIMMER_PERIOD_SECS);
    (rem / SHIMMER_PERIOD_SECS).clamp(0.0, 1.0)
}

/// Pure neutral `R = G = B` 5-stop silk shimmer gray values matching Android `ColorUtils.blendARGB`:
/// - Light: `(0x74, 0x50, 0x23)` (`#747474` -> `#505050` -> `#232323`)
/// - Dark:  `(0x9F, 0xBA, 0xDC)` (`#9F9F9F` -> `#BABABA` -> `#DCDCDC`)
pub fn shimmer_gray_stops(is_dark: bool) -> (u8, u8, u8) {
    if is_dark {
        (0x9F, 0xBA, 0xDC)
    } else {
        (0x74, 0x50, 0x23)
    }
}

/// Evaluates the 5-stop horizontal shimmer gradient `[0.00, 0.28, 0.50, 0.72, 1.00]`
/// at normalized character position `u_fraction` in `[0.0, 1.0]` for a label of `width_px`.
pub fn shimmer_sample_gray(u_fraction: f64, width_px: f64, phase: f64, is_dark: bool) -> u8 {
    let (base, mid, highlight) = shimmer_gray_stops(is_dark);
    let w = if width_px.is_finite() {
        width_px.max(1.0)
    } else {
        1.0
    };
    let span = w.max(SHIMMER_MIN_BASE_WIDTH) * SHIMMER_SPAN_FACTOR;
    let travel_start = -span;
    let travel_end = w + span * SHIMMER_TRAILING_OVERSHOOT;
    let p = if phase.is_finite() {
        phase.clamp(0.0, 1.0)
    } else {
        0.0
    };
    let tx = travel_start + (travel_end - travel_start) * p;
    let x = u_fraction.clamp(0.0, 1.0) * w;
    let g = ((x - tx) / span).clamp(0.0, 1.0);

    let (a, b, t) = if g <= 0.28 {
        (base as f64, mid as f64, g / 0.28)
    } else if g <= 0.50 {
        (mid as f64, highlight as f64, (g - 0.28) / 0.22)
    } else if g <= 0.72 {
        (highlight as f64, mid as f64, (g - 0.50) / 0.22)
    } else {
        (mid as f64, base as f64, (g - 0.72) / 0.28)
    };
    (a + (b - a) * t).round().clamp(0.0, 255.0) as u8
}

/// Builds a coalesced Pango `AttrList` encoding the smooth left-to-right silk shimmer wave
/// across every UTF-8 character of a single-line reasoning/status header label.
pub fn build_shimmer_pango_attrs(
    text: &str,
    width_px: f64,
    phase: f64,
    is_dark: bool,
) -> gtk4::pango::AttrList {
    let attrs = gtk4::pango::AttrList::new();
    let total_chars = text.chars().count();
    if total_chars == 0 {
        return attrs;
    }

    let mut run_start: usize = 0;
    let mut run_gray: Option<u8> = None;

    for (char_idx, (byte_idx, ch)) in text.char_indices().enumerate() {
        let u = (char_idx as f64 + 0.5) / (total_chars as f64);
        let gray = shimmer_sample_gray(u, width_px, phase, is_dark);
        match run_gray {
            None => {
                run_start = byte_idx;
                run_gray = Some(gray);
            }
            Some(prev) if prev != gray => {
                let c16 = (prev as u16) * 257;
                let mut attr = gtk4::pango::AttrColor::new_foreground(c16, c16, c16);
                attr.set_start_index(run_start as u32);
                attr.set_end_index(byte_idx as u32);
                attrs.insert(attr);
                run_start = byte_idx;
                run_gray = Some(gray);
            }
            _ => {}
        }
        let _ = ch;
    }

    if let Some(last_gray) = run_gray {
        let c16 = (last_gray as u16) * 257;
        let mut attr = gtk4::pango::AttrColor::new_foreground(c16, c16, c16);
        attr.set_start_index(run_start as u32);
        attr.set_end_index(text.len() as u32);
        attrs.insert(attr);
    }

    attrs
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

    #[test]
    fn borderless_rail_and_frosted_sidebar_css_tokens_are_emitted() {
        let light_pal = MiloPalette::resolve(false, ThemeColorPreset::OBSIDIAN, "");
        assert_eq!(light_pal.bg_chat, "#F9F9F9");
        assert_eq!(light_pal.bot_bubble_in, "#F3F3F3");
        assert_eq!(light_pal.composer_bg, "#FFFFFF");
        assert_eq!(light_pal.text_primary, "#0D0D0D");
        assert_eq!(light_pal.text_secondary, "#5D5D5D");
        let light_css = light_pal.build_css(ChatFontScale::STANDARD);
        assert!(light_css.contains("border-right: none;"));
        assert!(light_css.contains("rgba(0, 0, 0, 0.068)"));
        assert!(light_css.contains("rgba(243, 243, 243, 0.90)"));

        let dark_pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "");
        assert_eq!(dark_pal.bg_chat, "#212121");
        assert_eq!(dark_pal.bot_bubble_in, "#2A2A2A");
        assert_eq!(dark_pal.bg_sidebar, "#171717");
        assert_eq!(dark_pal.composer_bg, "#303030");
        assert_eq!(dark_pal.text_primary, "#ECECEC");
        let dark_css = dark_pal.build_css(ChatFontScale::STANDARD);
        assert!(dark_css.contains("border-right: none;"));
        assert!(dark_css.contains("rgba(255, 255, 255, 0.11)"));
        assert!(dark_css.contains("rgba(23, 23, 23, 0.90)"));
    }

    #[test]
    fn full_width_trace_card_css_and_no_legacy_short_pill_tokens() {
        for is_dark in [false, true] {
            let css = MiloPalette::resolve(is_dark, ThemeColorPreset::OBSIDIAN, "")
                .build_css(ChatFontScale::STANDARD);
            assert!(css.contains(".milo-trace-card {"));
            assert!(css.contains(".milo-trace-header {"));
            assert!(css.contains(".milo-trace-header-sep {"));
            assert!(css.contains(".milo-trace-chevron {"));
            assert!(css.contains(".milo-trace-chevron.milo-open {"));
            assert!(css.contains(".milo-trace-body {"));
            assert!(css.contains(".milo-trace-body.milo-open {"));
            assert!(!css.contains(".milo-trace-pill"));
            assert!(css.contains("progressbar.milo-quota-pill trough {"));
            assert!(css.contains(".milo-quota-pill-label {"));
        }
    }

    #[test]
    fn gtk4_native_chrome_reset_and_component_css_tokens_are_emitted() {
        for is_dark in [false, true] {
            let css = MiloPalette::resolve(is_dark, ThemeColorPreset::OBSIDIAN, "")
                .build_css(ChatFontScale::STANDARD);
            assert!(css.contains("background-image: none;"));
            assert!(css.contains("entry.milo-entry:focus-within"));
            assert!(css.contains("passwordentry.milo-entry:focus-within"));
            assert!(css.contains("switch {"));
            assert!(css.contains("checkbutton check {"));
            assert!(css.contains("popover > arrow {"));
            assert!(css.contains("headerbar.milo-titlebar {"));
            assert!(css.contains(".milo-conn-dot-online {"));
            assert!(css.contains(".milo-hero-card progressbar.milo-progress trough {"));
            assert!(css.contains(".milo-table-card {"));
            assert!(css.contains(".milo-table-col-divider {"));
            assert!(css.contains("padding: 10px 14px;"));
            assert!(css.contains(".milo-segmented-track {"));
            assert!(css.contains("popover .milo-segmented-track {"));
            assert!(css.contains(".milo-model-list-card {"));
            assert!(css.contains("button.milo-provider-seg-btn {"));
            assert!(css.contains("button.milo-fast-seg-btn {"));
            assert!(css.contains("button.milo-model-row {"));
            assert!(css.contains(".milo-model-divider {"));
            if is_dark {
                assert!(css.contains("popover .milo-segmented-track {\n    background-color: #212121;"));
            } else {
                assert!(css.contains("popover .milo-segmented-track {\n    background-color: #EDEDED;"));
            }
            assert!(css.contains(".milo-avatar-pick-btn.active {"));
            assert!(css.contains(".milo-composer-placeholder {"));
            assert!(css.contains(".milo-trace-title-error {"));
            assert!(css.contains(".milo-text-preview {"));
            assert!(css.contains(".milo-hero-card .milo-muted"));
            assert!(!css.contains("-gtk-icon-shadow"));
            assert!(!css.contains("line-height:"));
            assert!(css.contains("\"Inter\", \"Ubuntu Sans\""));
        }
    }

    #[test]
    fn typography_floor_no_tiny_css_text_gate() {
        assert_eq!(ChatFontScale::COMPACT.body_px(), 14.5);
        assert_eq!(ChatFontScale::STANDARD.body_px(), 15.5);
        assert_eq!(ChatFontScale::LARGE.body_px(), 17.5);

        for is_dark in [false, true] {
            let pal = MiloPalette::resolve(is_dark, ThemeColorPreset::OBSIDIAN, "");
            for scale in [
                ChatFontScale::COMPACT,
                ChatFontScale::STANDARD,
                ChatFontScale::LARGE,
            ] {
                let css = pal.build_css(scale);
                let mut found = 0usize;
                for line in css.lines() {
                    let trimmed = line.trim();
                    if let Some(rest) = trimmed.strip_prefix("font-size:") {
                        let val = rest.trim().trim_end_matches(';').trim();
                        if let Some(num_str) = val.strip_suffix("px") {
                            let px: f64 = num_str.trim().parse().unwrap_or_else(|e| {
                                panic!("Invalid font-size '{val}' in CSS: {e}")
                            });
                            assert!(
                                px >= 13.0,
                                "Sub-13px typography floor violation ({px}px) on line: {trimmed}"
                            );
                            found += 1;
                        }
                    }
                }
                assert!(found >= 20, "Expected >= 20 font-size rules, found {found}");
                assert!(!css.contains("line-height:"));
            }
        }

        let md_src = include_str!("markdown.rs");
        assert!(md_src.contains("new_line_height(1.48)"));
        assert!(md_src.contains("milo-chat-body"));
    }

    #[test]
    fn pure_neutral_gray_and_semantic_palette_gate() {
        assert_eq!(parse_hex_rgb("not-a-hex"), (24.0, 24.0, 24.0));
        // Luminance ~0.39 -> must pick white under 0.42 threshold; ~0.47 -> must pick dark ink.
        assert_eq!(contrasting_ink_hex("#A8A8A8"), "#FFFFFF");
        assert_eq!(contrasting_ink_hex("#B8B8B8"), "#0D0D0D");

        for is_dark in [false, true] {
            let pal = MiloPalette::resolve(is_dark, ThemeColorPreset::OBSIDIAN, "");
            let neutral_tokens = [
                ("bg_primary", pal.bg_primary.as_str()),
                ("bg_chat", pal.bg_chat.as_str()),
                ("bg_rail", pal.bg_rail.as_str()),
                ("bg_sidebar", pal.bg_sidebar.as_str()),
                ("bg_surface", pal.bg_surface.as_str()),
                ("bg_elevated", pal.bg_elevated.as_str()),
                ("composer_bg", pal.composer_bg.as_str()),
                ("text_primary", pal.text_primary.as_str()),
                ("text_secondary", pal.text_secondary.as_str()),
                ("text_muted", pal.text_muted.as_str()),
                ("bot_bubble_in", pal.bot_bubble_in.as_str()),
                ("code_bg", pal.code_bg.as_str()),
                ("code_text", pal.code_text.as_str()),
                ("hero_bg", pal.hero_bg.as_str()),
                ("segmented_track", pal.segmented_track.as_str()),
                ("segmented_active", pal.segmented_active.as_str()),
            ];
            for (name, hex) in neutral_tokens {
                let (r, g, b) = parse_hex_rgb(hex);
                assert!(
                    (r - g).abs() < 0.01 && (g - b).abs() < 0.01,
                    "Neutral token '{name}' ({hex}) is not pure achromatic gray (R=G=B)"
                );
            }

            let css = pal.build_css(ChatFontScale::STANDARD);
            assert!(css.contains("cubic-bezier(0.22, 1, 0.36, 1)"));
            assert!(css.contains("@keyframes milo-breathe"));
            assert!(css.contains(".milo-live-dot {"));
            for banned in [
                "#F4F4F5", "#D4D4D8", "#9CA3AF", "#F4F4F7", "#22C55E", "#FBBF24", "#FF6961",
            ] {
                assert!(
                    !css.contains(banned),
                    "Banned cool-gray or drifted semantic hex {banned} found in CSS (is_dark={is_dark})"
                );
            }
        }

        // Dark-mode segmented control active pill must pop cleanly above track.
        let dark_pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "");
        assert!(
            parse_hex_rgb(&dark_pal.segmented_active).0 > parse_hex_rgb(&dark_pal.segmented_track).0,
            "Dark segmented_active ({}) must be lighter than segmented_track ({})",
            dark_pal.segmented_active,
            dark_pal.segmented_track
        );

        // Custom accent readability clamp parity with macOS & Android.
        let dark_custom = MiloPalette::resolve(true, ThemeColorPreset::CUSTOM, "#101010");
        assert!(
            relative_luminance(parse_hex_rgb(&dark_custom.accent)) >= 0.22,
            "Dark custom accent '{}' must meet luminance >= 0.22",
            dark_custom.accent
        );
        let light_custom = MiloPalette::resolve(false, ThemeColorPreset::CUSTOM, "#F5F500");
        assert!(
            relative_luminance(parse_hex_rgb(&light_custom.accent)) <= 0.40,
            "Light custom accent '{}' must meet luminance <= 0.40",
            light_custom.accent
        );
    }

    #[test]
    fn copy_hygiene_and_widget_style_gate() {
        let all_sources: &[(&str, &str)] = &[
            ("models.rs", include_str!("models.rs")),
            ("i18n.rs", include_str!("i18n.rs")),
            ("markdown.rs", include_str!("markdown.rs")),
            ("avatars.rs", include_str!("avatars.rs")),
            ("ui/mod.rs", include_str!("ui/mod.rs")),
            ("ui/rail.rs", include_str!("ui/rail.rs")),
            ("ui/sidebar.rs", include_str!("ui/sidebar.rs")),
            ("ui/chat.rs", include_str!("ui/chat.rs")),
            ("ui/bot.rs", include_str!("ui/bot.rs")),
            ("ui/panel.rs", include_str!("ui/panel.rs")),
            ("ui/inspector.rs", include_str!("ui/inspector.rs")),
            ("ui/projects_tasks.rs", include_str!("ui/projects_tasks.rs")),
            ("ui/modals.rs", include_str!("ui/modals.rs")),
            ("ui/settings_modal.rs", include_str!("ui/settings_modal.rs")),
        ];
        let banned_copy = [
            "/home/fc/",
            "自动改写",
            "完全放权",
            "长按拖入底栏",
            "竖屏浏览器",
            "opencode/mimo-v2.5-free",
            "⚡ Fast 极速通道",
        ];
        for (file, src) in all_sources {
            for pat in banned_copy {
                assert!(
                    !src.contains(pat),
                    "Banned copy '{pat}' found in {file}"
                );
            }
        }

        // Every native Entry / PasswordEntry / ProgressBar in UI files must carry a `milo-` CSS class.
        let ui_sources = &all_sources[4..];
        for (file, src) in ui_sources {
            let lines: Vec<&str> = src.lines().collect();
            for (idx, line) in lines.iter().enumerate() {
                if line.contains("Entry::new()")
                    || line.contains("PasswordEntry::new()")
                    || line.contains("ProgressBar::new()")
                {
                    let end = (idx + 7).min(lines.len());
                    let window = lines[idx..end].join("\n");
                    assert!(
                        window.contains("add_css_class(\"milo-"),
                        "Unstyled native widget at {file}:{} ({})",
                        idx + 1,
                        line.trim()
                    );
                }
            }
        }
    }

    #[test]
    fn border_radius_scale_and_light_shadow_gate() {
        let allowed = ["0", "6px", "8px", "10px", "14px", "18px", "999px"];
        for is_dark in [false, true] {
            let css = MiloPalette::resolve(is_dark, ThemeColorPreset::OBSIDIAN, "")
                .build_css(ChatFontScale::STANDARD);
            for line in css.lines() {
                let trimmed = line.trim();
                if let Some(rest) = trimmed.strip_prefix("border-radius:") {
                    let val = rest.trim().trim_end_matches(';').trim();
                    for part in val.split_whitespace() {
                        assert!(
                            allowed.contains(&part),
                            "Unapproved border-radius token '{part}' in '{trimmed}' (is_dark={is_dark})"
                        );
                    }
                }
            }
            assert!(css.contains(".milo-user-bubble {\n    background-color:"));
            assert!(css.contains(".milo-bot-bubble {\n    background-color:"));
        }

        let light_css = MiloPalette::resolve(false, ThemeColorPreset::OBSIDIAN, "")
            .build_css(ChatFontScale::STANDARD);
        for harsh in [
            "rgba(0, 0, 0, 0.24)",
            "rgba(0, 0, 0, 0.28)",
            "rgba(0, 0, 0, 0.32)",
            "rgba(0, 0, 0, 0.35)",
            "rgba(0, 0, 0, 0.40)",
        ] {
            assert!(
                !light_css.contains(harsh),
                "Harsh muddy shadow '{harsh}' leaked into Porcelain Light CSS"
            );
        }
    }

    #[test]
    fn preset_swatches_and_quota_bar_parity_gate() {
        assert_eq!(ThemeColorPreset::EMERALD.swatch_hex(true, ""), "#109872");
        assert_eq!(ThemeColorPreset::TWILIGHT_PURPLE.swatch_hex(true, ""), "#6350EC");
        assert_eq!(ThemeColorPreset::WARM_AMBER.swatch_hex(true, ""), "#C25E0E");
        assert_eq!(ThemeColorPreset::CRIMSON_ROSE.swatch_hex(true, ""), "#CA1B46");

        let light_pal = MiloPalette::resolve(false, ThemeColorPreset::EMERALD, "");
        assert_eq!(light_pal.caution, "#EA580C");
        assert_eq!(light_pal.on_danger, "#FFFFFF");
        let dark_pal = MiloPalette::resolve(true, ThemeColorPreset::EMERALD, "");
        assert_eq!(dark_pal.caution, "#FB923C");
        assert_eq!(dark_pal.on_danger, "#FFFFFF");

        // Quota window bar must use neutral monochrome fill (not accent_soft).
        let light_css = light_pal.build_css(ChatFontScale::STANDARD);
        let dark_css = dark_pal.build_css(ChatFontScale::STANDARD);
        assert!(light_css.contains("progressbar.milo-quota-pill progress {\n    background-color: rgba(0, 0, 0, 0.085);"));
        assert!(dark_css.contains("progressbar.milo-quota-pill progress {\n    background-color: rgba(255, 255, 255, 0.11);"));

        // Responsive breakpoint hygiene: child panes must not override narrow-mode widths.
        assert!(!include_str!("ui/sidebar.rs").contains("set_width_request(256)"));
        assert!(!include_str!("ui/inspector.rs").contains("set_width_request(360)"));
    }

    #[test]
    fn interactive_buttons_have_active_press_shading_gate() {
        for is_dark in [false, true] {
            let css = MiloPalette::resolve(is_dark, ThemeColorPreset::OBSIDIAN, "")
                .build_css(ChatFontScale::STANDARD);
            for selector in [
                ".milo-rail-btn:active {",
                ".milo-rail-btn.active:active {",
                ".milo-sidebar-row:active {",
                ".milo-sidebar-row.active:active {",
                "button.milo-row-more-btn:active {",
                "button.milo-card-flat:active {",
                "button.milo-settings-row:active {",
                "button.milo-seg-btn:active {",
                "button.milo-seg-btn.active:active {",
                "button.milo-provider-seg-btn:active {",
                "button.milo-provider-seg-btn.active:active {",
                "button.milo-fast-seg-btn:active {",
                "button.milo-fast-seg-btn.active:active {",
                "button.milo-model-list-card:active {",
                "button.milo-usage-flat-row:active {",
                ".milo-settings-swatch-btn:active {",
                ".milo-settings-swatch-btn.active:active {",
                "button.milo-danger-btn:active {",
                "button.milo-danger-solid-btn:active {",
            ] {
                assert!(
                    css.contains(selector),
                    "Missing CSS pressed shading rule '{selector}' (is_dark={is_dark})"
                );
            }
            let expected_press = if is_dark {
                "rgba(255, 255, 255, 0.16)"
            } else {
                "rgba(13, 13, 13, 0.14)"
            };
            assert!(
                css.contains(&format!(
                    "button.milo-settings-row:active {{\n    background-color: {expected_press};\n    transition: none;"
                )),
                "Settings rows must snap instantaneously to deeper pure-neutral press shading on :active"
            );
            assert!(
                css.contains(&format!(
                    ".milo-sidebar-row:active {{\n    background-color: {expected_press};\n    transition: none;"
                )),
                "Sidebar rows must snap instantaneously to deeper pure-neutral press shading on :active"
            );
            assert!(
                css.contains(".milo-rail-btn {\n    background: transparent;\n    background-image: none;\n    border: none;\n    box-shadow: none;\n    border-radius: 10px;\n    min-width: 38px;\n    min-height: 38px;\n    padding: 0;")
                    && css.contains("color: ")
                    && css.contains(".milo-rail-btn:hover {"),
                "Rail navigation buttons must stay crisp"
            );
            let rail_block = css
                .split(".milo-rail-btn {")
                .nth(1)
                .and_then(|s| s.split('}').next())
                .expect(".milo-rail-btn rule must exist");
            assert!(
                rail_block.contains("transition: none;"),
                "Rail navigation buttons must snap directly with transition: none (zero trailing fade)"
            );
            assert!(
                css.contains("transition: background-color 160ms cubic-bezier(0.22, 1, 0.36, 1);"),
                "Desktop rows must dissolve pressed shading crisply over 160ms on release"
            );
        }
    }

    #[test]
    fn shimmer_wave_sweeps_left_to_right_with_pure_neutral_stops() {
        assert_eq!(shimmer_gray_stops(false), (0x74, 0x50, 0x23));
        assert_eq!(shimmer_gray_stops(true), (0x9F, 0xBA, 0xDC));

        // Phase wraps smoothly within [0, 1) for positive and negative timestamps
        assert!((shimmer_phase(0.0) - 0.0).abs() < 1e-9);
        assert!((shimmer_phase(1.4) - 0.5).abs() < 1e-9);
        assert!((shimmer_phase(2.8) - 0.0).abs() < 1e-9);
        assert!((shimmer_phase(-0.7) - 0.75).abs() < 1e-9);

        // Light mode: darker ink wave moves left -> right as phase advances
        let w = 240.0;
        let left_early = shimmer_sample_gray(0.10, w, 0.25, false);
        let right_early = shimmer_sample_gray(0.90, w, 0.25, false);
        assert!(
            left_early < right_early,
            "Light shimmer wave should darken left side first (left={left_early}, right={right_early})"
        );
        let left_late = shimmer_sample_gray(0.10, w, 0.65, false);
        let right_late = shimmer_sample_gray(0.90, w, 0.65, false);
        assert!(
            right_late < left_late,
            "Light shimmer wave should darken right side later (left={left_late}, right={right_late})"
        );

        // Dark mode: brighter silver wave moves left -> right as phase advances
        let d_left_early = shimmer_sample_gray(0.10, w, 0.25, true);
        let d_right_early = shimmer_sample_gray(0.90, w, 0.25, true);
        assert!(
            d_left_early > d_right_early,
            "Dark shimmer wave should brighten left side first (left={d_left_early}, right={d_right_early})"
        );
        let d_left_late = shimmer_sample_gray(0.10, w, 0.65, true);
        let d_right_late = shimmer_sample_gray(0.90, w, 0.65, true);
        assert!(
            d_right_late > d_left_late,
            "Dark shimmer wave should brighten right side later (left={d_left_late}, right={d_right_late})"
        );

        // Pango AttrList builder handles multi-byte CJK + ASCII cleanly without panicking
        let attrs = build_shimmer_pango_attrs("正在整理结果并思考…", 180.0, 0.42, false);
        assert!(!attrs.attributes().is_empty());
    }
}
