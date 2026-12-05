use crate::icons::{
    render_to_memory_texture, rounded_rect_path, BoundedTexCache, MiloCachedPaint,
};
use crate::models::BotContact;
use crate::theme::{parse_hex_rgb, relative_luminance};
use gtk4::cairo;
use gtk4::gdk;
use std::cell::RefCell;
use std::f64::consts::PI;

#[derive(Clone, PartialEq, Eq, Hash)]
enum AvatarTexKey {
    Single {
        style: String,
        color: String,
        size: i32,
        scale: i32,
        is_dark: bool,
    },
    GroupMosaic {
        items: Vec<(String, String)>,
        size: i32,
        scale: i32,
        is_dark: bool,
    },
}

thread_local! {
    static AVATAR_TEX_CACHE: RefCell<BoundedTexCache<AvatarTexKey>> =
        RefCell::new(BoundedTexCache::new(256));
}

pub(crate) fn cached_bot_avatar_texture(
    style: &str,
    color_hex: &str,
    size: i32,
    scale: i32,
    is_dark: bool,
) -> Option<gdk::MemoryTexture> {
    let key = AvatarTexKey::Single {
        style: style.to_string(),
        color: color_hex.to_string(),
        size,
        scale,
        is_dark,
    };
    AVATAR_TEX_CACHE.with(|cache| {
        cache.borrow_mut().get_or_insert_with(key, || {
            render_to_memory_texture(size, scale, |cr, side| {
                draw_bot_mascot(cr, style, color_hex, 0.0, 0.0, side, is_dark);
            })
        })
    })
}

fn cached_group_mosaic_texture(
    items: &[(String, String)],
    size: i32,
    scale: i32,
    is_dark: bool,
) -> Option<gdk::MemoryTexture> {
    let key = AvatarTexKey::GroupMosaic {
        items: items.to_vec(),
        size,
        scale,
        is_dark,
    };
    AVATAR_TEX_CACHE.with(|cache| {
        cache.borrow_mut().get_or_insert_with(key, || {
            render_to_memory_texture(size, scale, |cr, side| {
                draw_group_mosaic(cr, items, 0.0, 0.0, side, is_dark);
            })
        })
    })
}

#[allow(dead_code)]
pub struct BotAvatarMeta {
    pub style: &'static str,
    pub label: &'static str,
    pub label_en: &'static str,
    pub category: &'static str,
    pub category_en: &'static str,
    pub default_color: &'static str,
}

impl BotAvatarMeta {
    pub fn localized_label(&self) -> &'static str {
        crate::i18n::t(self.label, self.label_en)
    }

    #[allow(dead_code)]
    pub fn localized_category(&self) -> &'static str {
        crate::i18n::t(self.category, self.category_en)
    }
}

/// Complete 50-animal Grokbot mascot catalog (1:1 match with SeedData.swift & BotAvatarView.swift).
pub const BOT_AVATAR_CATALOG: &[BotAvatarMeta] = &[
    // Woodland
    BotAvatarMeta { style: "KITSUNE_FOX", label: "小狐狸", label_en: "Fox", category: "萌宠森林", category_en: "Woodland", default_color: "#7357FF" },
    BotAvatarMeta { style: "MOCHI_BUNNY", label: "糯米兔", label_en: "Bunny", category: "萌宠森林", category_en: "Woodland", default_color: "#DC477D" },
    BotAvatarMeta { style: "SHIBA_INU", label: "柴犬", label_en: "Shiba", category: "萌宠森林", category_en: "Woodland", default_color: "#E68A15" },
    BotAvatarMeta { style: "NEKO_CAT", label: "小黑猫", label_en: "Black Cat", category: "萌宠森林", category_en: "Woodland", default_color: "#171922" },
    BotAvatarMeta { style: "BAMBOO_PANDA", label: "圆滚熊猫", label_en: "Panda", category: "萌宠森林", category_en: "Woodland", default_color: "#2563EB" },
    BotAvatarMeta { style: "RED_PANDA", label: "小熊猫", label_en: "Red Panda", category: "萌宠森林", category_en: "Woodland", default_color: "#EA580C" },
    BotAvatarMeta { style: "RACCOON_BANDIT", label: "小浣熊", label_en: "Raccoon", category: "萌宠森林", category_en: "Woodland", default_color: "#129E68" },
    BotAvatarMeta { style: "TEDDY_BEAR", label: "泰迪熊", label_en: "Teddy Bear", category: "萌宠森林", category_en: "Woodland", default_color: "#B45334" },
    BotAvatarMeta { style: "KOALA_NAP", label: "树袋熊", label_en: "Koala", category: "萌宠森林", category_en: "Woodland", default_color: "#6366F1" },
    BotAvatarMeta { style: "CHIPMUNK_PUFF", label: "花栗鼠", label_en: "Chipmunk", category: "萌宠森林", category_en: "Woodland", default_color: "#D97706" },
    // Ocean
    BotAvatarMeta { style: "PENGUIN_PIP", label: "小企鹅", label_en: "Penguin", category: "极地海洋", category_en: "Ocean", default_color: "#26355E" },
    BotAvatarMeta { style: "BABY_SEAL", label: "海豹宝宝", label_en: "Baby Seal", category: "极地海洋", category_en: "Ocean", default_color: "#0891B2" },
    BotAvatarMeta { style: "SEA_OTTER", label: "小海獭", label_en: "Sea Otter", category: "极地海洋", category_en: "Ocean", default_color: "#A84B36" },
    BotAvatarMeta { style: "ORCA_WHALE", label: "虎鲸宝宝", label_en: "Orca", category: "极地海洋", category_en: "Ocean", default_color: "#0E94A6" },
    BotAvatarMeta { style: "NARWHAL_STAR", label: "独角鲸", label_en: "Narwhal", category: "极地海洋", category_en: "Ocean", default_color: "#4F46E5" },
    BotAvatarMeta { style: "AXOLOTL_GILL", label: "六角恐龙", label_en: "Axolotl", category: "极地海洋", category_en: "Ocean", default_color: "#F05A43" },
    BotAvatarMeta { style: "PUFFER_ROUND", label: "小河豚", label_en: "Pufferfish", category: "极地海洋", category_en: "Ocean", default_color: "#D97706" },
    BotAvatarMeta { style: "OCTO_TAKOYAKI", label: "小章鱼", label_en: "Octopus", category: "极地海洋", category_en: "Ocean", default_color: "#E11D48" },
    BotAvatarMeta { style: "JELLY_FLOAT", label: "水母宝宝", label_en: "Jellyfish", category: "极地海洋", category_en: "Ocean", default_color: "#9333EA" },
    BotAvatarMeta { style: "DOLPHIN_WAVE", label: "小海豚", label_en: "Dolphin", category: "极地海洋", category_en: "Ocean", default_color: "#0284C7" },
    // Sky
    BotAvatarMeta { style: "WISE_OWL", label: "猫头鹰", label_en: "Wise Owl", category: "飞羽天空", category_en: "Sky", default_color: "#171922" },
    BotAvatarMeta { style: "DUCKLING_QUACK", label: "小黄鸭", label_en: "Duckling", category: "飞羽天空", category_en: "Sky", default_color: "#CA7109" },
    BotAvatarMeta { style: "COCKATIEL_CREST", label: "玄凤鹦鹉", label_en: "Cockatiel", category: "飞羽天空", category_en: "Sky", default_color: "#EA580C" },
    BotAvatarMeta { style: "SWAN_CROWN", label: "小天鹅", label_en: "Swan", category: "飞羽天空", category_en: "Sky", default_color: "#4F46E5" },
    BotAvatarMeta { style: "TOUCAN_TROPIC", label: "大嘴鸟", label_en: "Toucan", category: "飞羽天空", category_en: "Sky", default_color: "#243047" },
    BotAvatarMeta { style: "KIWI_BERRY", label: "奇异鸟", label_en: "Kiwi", category: "飞羽天空", category_en: "Sky", default_color: "#4D7C0F" },
    BotAvatarMeta { style: "BAT_ECHO", label: "小蝙蝠", label_en: "Bat", category: "飞羽天空", category_en: "Sky", default_color: "#5B21B6" },
    BotAvatarMeta { style: "HUMMING_ZIP", label: "小蜂鸟", label_en: "Hummingbird", category: "飞羽天空", category_en: "Sky", default_color: "#059669" },
    BotAvatarMeta { style: "FLAMINGO_PINK", label: "火烈鸟", label_en: "Flamingo", category: "飞羽天空", category_en: "Sky", default_color: "#DB2777" },
    BotAvatarMeta { style: "CROW_SHADOW", label: "小乌鸦", label_en: "Crow", category: "飞羽天空", category_en: "Sky", default_color: "#25263C" },
    // Savanna
    BotAvatarMeta { style: "CAPYBARA_ZEN", label: "卡皮巴拉", label_en: "Capybara", category: "草原牧场", category_en: "Savanna", default_color: "#2B6BE6" },
    BotAvatarMeta { style: "CORGI_LOAF", label: "小柯基", label_en: "Corgi", category: "草原牧场", category_en: "Savanna", default_color: "#D55315" },
    BotAvatarMeta { style: "LOP_LAMB", label: "小绵羊", label_en: "Lamb", category: "草原牧场", category_en: "Savanna", default_color: "#7C3AED" },
    BotAvatarMeta { style: "HIGHLAND_CALF", label: "小奶牛", label_en: "Calf", category: "草原牧场", category_en: "Savanna", default_color: "#9A452F" },
    BotAvatarMeta { style: "PIGLET_BOOP", label: "小粉猪", label_en: "Piglet", category: "草原牧场", category_en: "Savanna", default_color: "#E83C73" },
    BotAvatarMeta { style: "GIRAFFE_SPOT", label: "长颈鹿", label_en: "Giraffe", category: "草原牧场", category_en: "Savanna", default_color: "#CB7309" },
    BotAvatarMeta { style: "LION_MANE", label: "小狮子", label_en: "Lion Cub", category: "草原牧场", category_en: "Savanna", default_color: "#C4580B" },
    BotAvatarMeta { style: "ELEPHANT_TRUNK", label: "小象", label_en: "Elephant", category: "草原牧场", category_en: "Savanna", default_color: "#2563EB" },
    BotAvatarMeta { style: "FENNEC_RADAR", label: "耳廓狐", label_en: "Fennec", category: "草原牧场", category_en: "Savanna", default_color: "#EF6430" },
    BotAvatarMeta { style: "DEER_FAWN", label: "梅花鹿", label_en: "Fawn", category: "草原牧场", category_en: "Savanna", default_color: "#A4511B" },
    // Critters
    BotAvatarMeta { style: "FROG_RIBBIT", label: "小青蛙", label_en: "Frog", category: "奇趣灵兽", category_en: "Critters", default_color: "#16863D" },
    BotAvatarMeta { style: "CHAMELEON_CURL", label: "变色龙", label_en: "Chameleon", category: "奇趣灵兽", category_en: "Critters", default_color: "#059669" },
    BotAvatarMeta { style: "TURTLE_SHELL", label: "小乌龟", label_en: "Turtle", category: "奇趣灵兽", category_en: "Critters", default_color: "#08776D" },
    BotAvatarMeta { style: "HONEY_BEE", label: "小蜜蜂", label_en: "Honey Bee", category: "奇趣灵兽", category_en: "Critters", default_color: "#CA7109" },
    BotAvatarMeta { style: "LADYBUG_DOT", label: "小瓢虫", label_en: "Ladybug", category: "奇趣灵兽", category_en: "Critters", default_color: "#E11D48" },
    BotAvatarMeta { style: "SNAIL_COZY", label: "小蜗牛", label_en: "Snail", category: "奇趣灵兽", category_en: "Critters", default_color: "#9333EA" },
    BotAvatarMeta { style: "BABY_DINO", label: "小恐龙", label_en: "Baby Dino", category: "奇趣灵兽", category_en: "Critters", default_color: "#0E8A66" },
    BotAvatarMeta { style: "TRICERA_HORN", label: "三角龙", label_en: "Triceratops", category: "奇趣灵兽", category_en: "Critters", default_color: "#0891B2" },
    BotAvatarMeta { style: "BABY_DRAGON", label: "小奶龙", label_en: "Baby Dragon", category: "奇趣灵兽", category_en: "Critters", default_color: "#4F46E5" },
    BotAvatarMeta { style: "UNICORN_PUFF", label: "独角兽", label_en: "Unicorn", category: "奇趣灵兽", category_en: "Critters", default_color: "#BE32AA" },
];

struct MascotColors {
    highlight: (f64, f64, f64),
    base: (f64, f64, f64),
    shade: (f64, f64, f64),
    eyes: (f64, f64, f64),
}

fn blend(a: (f64, f64, f64), b: (f64, f64, f64), t: f64) -> (f64, f64, f64) {
    (
        a.0 + (b.0 - a.0) * t,
        a.1 + (b.1 - a.1) * t,
        a.2 + (b.2 - a.2) * t,
    )
}

fn resolve_mascot_colors(hex: &str, is_dark: bool) -> MascotColors {
    let rgb = parse_hex_rgb(hex);
    let lum = relative_luminance(rgb);
    let use_porcelain = is_dark && lum < 0.08;
    let base_rgb = if use_porcelain {
        (242.0, 244.0, 248.0)
    } else if is_dark && lum < 0.16 {
        blend(rgb, (255.0, 255.0, 255.0), 0.20)
    } else if !is_dark && lum > 0.72 {
        blend(rgb, (30.0, 41.0, 59.0), 0.22)
    } else {
        rgb
    };
    let hi = blend(base_rgb, (255.0, 255.0, 255.0), 0.16);
    let sh = blend(base_rgb, (9.0, 11.0, 20.0), 0.18);
    let norm = |c: (f64, f64, f64)| (c.0 / 255.0, c.1 / 255.0, c.2 / 255.0);
    MascotColors {
        highlight: norm(hi),
        base: norm(base_rgb),
        shade: norm(sh),
        eyes: if use_porcelain {
            (0x15 as f64 / 255.0, 0x17 as f64 / 255.0, 0x1E as f64 / 255.0)
        } else {
            (1.0, 1.0, 1.0)
        },
    }
}

pub fn bot_avatar_widget(
    style: &str,
    color_hex: &str,
    size: i32,
    is_dark: bool,
) -> MiloCachedPaint {
    let st = style.to_uppercase();
    let col = if color_hex.trim().is_empty() {
        "#4F46E5".to_string()
    } else {
        color_hex.to_string()
    };
    MiloCachedPaint::new(
        size,
        Box::new(move |_w, side, scale| cached_bot_avatar_texture(&st, &col, side, scale, is_dark)),
    )
}

fn draw_group_mosaic(
    cr: &cairo::Context,
    items: &[(String, String)],
    ox: f64,
    oy: f64,
    side: f64,
    is_dark: bool,
) {
    let corner = side * 0.26;
    rounded_rect_path(cr, ox, oy, side, side, corner);
    if is_dark {
        cr.set_source_rgb(0.145, 0.145, 0.145);
    } else {
        cr.set_source_rgb(0.945, 0.945, 0.945);
    }
    let _ = cr.fill_preserve();
    if is_dark {
        cr.set_source_rgba(1.0, 1.0, 1.0, 0.10);
    } else {
        cr.set_source_rgba(0.0, 0.0, 0.0, 0.08);
    }
    cr.set_line_width(1.0);
    let _ = cr.stroke();

    let pad = (side * 0.09).max(2.0);
    let gap = (side * 0.05).max(1.5);
    let sub = ((side - pad * 2.0 - gap) * 0.5).max(8.0);
    match items.len() {
        0 => {
            draw_bot_mascot(
                cr,
                "WISE_OWL",
                "#52525B",
                ox + pad,
                oy + pad,
                side - pad * 2.0,
                is_dark,
            );
        }
        1 => {
            let (ref st, ref col) = items[0];
            let inset = side * 0.14;
            draw_bot_mascot(
                cr,
                st,
                col,
                ox + inset,
                oy + inset,
                side - inset * 2.0,
                is_dark,
            );
        }
        2 => {
            let ty = oy + (side - sub) * 0.5;
            for (idx, (st, col)) in items.iter().enumerate() {
                let tx = ox + pad + (idx as f64) * (sub + gap);
                draw_bot_mascot(cr, st, col, tx, ty, sub, is_dark);
            }
        }
        3 => {
            // Pyramid layout matching macOS/Android: top centered + two on bottom row
            let top_x = ox + (side - sub) * 0.5;
            let top_y = oy + pad;
            draw_bot_mascot(cr, &items[0].0, &items[0].1, top_x, top_y, sub, is_dark);
            let bot_y = oy + pad + sub + gap;
            draw_bot_mascot(cr, &items[1].0, &items[1].1, ox + pad, bot_y, sub, is_dark);
            draw_bot_mascot(
                cr,
                &items[2].0,
                &items[2].1,
                ox + pad + sub + gap,
                bot_y,
                sub,
                is_dark,
            );
        }
        _ => {
            for (idx, (st, col)) in items.iter().enumerate() {
                let gx = (idx % 2) as f64;
                let gy = (idx / 2) as f64;
                let tx = ox + pad + gx * (sub + gap);
                let ty = oy + pad + gy * (sub + gap);
                draw_bot_mascot(cr, st, col, tx, ty, sub, is_dark);
            }
        }
    }
}

pub fn group_mosaic_avatar_widget(
    members: &[BotContact],
    size: i32,
    is_dark: bool,
) -> MiloCachedPaint {
    let items: Vec<(String, String)> = members
        .iter()
        .take(4)
        .map(|b| (b.avatar_style.to_uppercase(), b.avatar_color.clone()))
        .collect();
    MiloCachedPaint::new(
        size,
        Box::new(move |_w, side, scale| cached_group_mosaic_texture(&items, side, scale, is_dark)),
    )
}

struct EyeSpec {
    cy: f64,
    spacing: f64,
    width: f64,
    height: f64,
    cx: f64,
}

impl Default for EyeSpec {
    fn default() -> Self {
        Self {
            cy: 54.0,
            spacing: 18.0,
            width: 7.6,
            height: 17.0,
            cx: 50.0,
        }
    }
}

pub fn draw_bot_mascot(
    cr: &cairo::Context,
    style: &str,
    color_hex: &str,
    ox: f64,
    oy: f64,
    side: f64,
    is_dark: bool,
) {
    let colors = resolve_mascot_colors(color_hex, is_dark);
    let scale = side / 100.0;
    let _ = cr.save();
    cr.translate(ox, oy);
    cr.scale(scale, scale);

    let grad = cairo::RadialGradient::new(36.0, 28.0, 0.0, 36.0, 28.0, 64.0);
    grad.add_color_stop_rgb(0.0, colors.highlight.0, colors.highlight.1, colors.highlight.2);
    grad.add_color_stop_rgb(0.62, colors.base.0, colors.base.1, colors.base.2);
    grad.add_color_stop_rgb(1.0, colors.shade.0, colors.shade.1, colors.shade.2);

    let _ = cr.set_source(&grad);

    let eye: EyeSpec;

    // Draw all 50 geometric animal silhouettes in 100x100 space
    match style {
        "KITSUNE_FOX" => {
            draw_fox_head(cr);
            draw_rounded_poly_pair(cr, 0.19, &[16, 42, 10, 9, 26, 14, 44, 33, 36, 50]);
            draw_rounded_poly_pair(cr, 0.18, &[29, 50, 7, 59, 24, 68, 38, 61]);
            eye = EyeSpec { cy: 55.0, height: 17.5, ..Default::default() };
        }
        "MOCHI_BUNNY" => {
            draw_superellipse(cr, 50.0, 63.0, 39.0, 28.0, 2.5);
            draw_capsule_pair(cr, 33.0, 31.0, 17.0, 46.0, -12.0);
            eye = EyeSpec { cy: 62.0, height: 18.5, ..Default::default() };
        }
        "SHIBA_INU" => {
            draw_superellipse(cr, 50.0, 57.0, 38.0, 33.0, 3.2);
            draw_rounded_poly_pair(cr, 0.25, &[15, 39, 19, 11, 27, 15, 43, 31, 36, 47]);
            eye = EyeSpec { cy: 54.0, ..Default::default() };
        }
        "NEKO_CAT" => {
            draw_superellipse(cr, 50.0, 57.0, 37.0, 32.0, 3.4);
            draw_rounded_poly_pair(cr, 0.18, &[15, 39, 14, 10, 42, 30, 36, 47]);
            draw_capsule_pair(cr, 16.0, 60.0, 15.0, 8.0, 13.0);
            draw_capsule_pair(cr, 17.0, 69.0, 13.0, 7.0, -9.0);
            eye = EyeSpec { cy: 56.0, width: 7.2, height: 18.5, ..Default::default() };
        }
        "BAMBOO_PANDA" => {
            draw_superellipse(cr, 50.0, 58.0, 39.0, 33.0, 2.4);
            draw_oval_pair(cr, 23.0, 27.0, 14.0, 14.0);
            draw_capsule(cr, 53.0, 22.0, 10.0, 21.0, 47.0);
            eye = EyeSpec { cy: 56.0, width: 8.2, ..Default::default() };
        }
        "RED_PANDA" => {
            draw_superellipse(cr, 50.0, 58.0, 35.0, 31.0, 2.5);
            draw_rounded_poly_pair(cr, 0.31, &[17, 44, 8, 16, 23, 10, 42, 31, 37, 48]);
            draw_capsule_pair(cr, 21.0, 56.0, 27.0, 15.0, -26.0);
            draw_capsule_pair(cr, 22.0, 65.0, 24.0, 13.0, -27.0);
            eye = EyeSpec { cy: 54.0, height: 16.5, ..Default::default() };
        }
        "RACCOON_BANDIT" => {
            draw_superellipse(cr, 50.0, 58.0, 35.0, 31.0, 2.7);
            draw_rounded_poly_pair(cr, 0.32, &[17, 42, 14, 14, 24, 11, 44, 33, 36, 48]);
            draw_rounded_poly_pair(cr, 0.23, &[34, 41, 9, 54, 18, 59, 7, 65, 17, 71, 27, 73, 39, 63]);
            eye = EyeSpec { cy: 55.0, spacing: 19.0, ..Default::default() };
        }
        "TEDDY_BEAR" => {
            draw_superellipse(cr, 50.0, 56.0, 37.0, 34.0, 2.55);
            draw_oval_pair(cr, 23.0, 24.0, 14.0, 14.0);
            eye = EyeSpec { cy: 53.0, width: 8.2, height: 15.5, ..Default::default() };
        }
        "KOALA_NAP" => {
            draw_oval(cr, 50.0, 56.0, 31.0, 32.0);
            draw_polar_blob_pair(cr, 24.0, 44.0, 17.0, 7, 1.2, 10.0);
            eye = EyeSpec { cy: 54.0, spacing: 16.0, height: 16.0, ..Default::default() };
        }
        "CHIPMUNK_PUFF" => {
            draw_oval(cr, 50.0, 49.0, 30.0, 32.0);
            draw_oval_pair(cr, 28.0, 23.0, 10.0, 11.0);
            draw_oval_pair(cr, 33.0, 65.0, 24.0, 24.0);
            eye = EyeSpec { cy: 53.0, spacing: 16.5, height: 15.5, ..Default::default() };
        }
        "PENGUIN_PIP" => {
            draw_oval(cr, 50.0, 52.0, 34.0, 41.0);
            draw_capsule_pair(cr, 19.0, 63.0, 13.0, 28.0, 29.0);
            eye = EyeSpec { cy: 47.0, ..Default::default() };
        }
        "BABY_SEAL" => {
            draw_superellipse(cr, 50.0, 54.0, 39.0, 30.0, 2.5);
            draw_capsule_pair(cr, 23.0, 75.0, 27.0, 14.0, -24.0);
            eye = EyeSpec { cy: 52.0, spacing: 18.5, height: 18.0, ..Default::default() };
        }
        "SEA_OTTER" => {
            draw_superellipse(cr, 50.0, 50.0, 32.0, 31.0, 3.5);
            draw_oval_pair(cr, 19.0, 49.0, 9.0, 10.0);
            draw_oval_pair(cr, 37.0, 70.0, 23.0, 16.0);
            eye = EyeSpec { cy: 50.0, height: 16.5, ..Default::default() };
        }
        "ORCA_WHALE" => {
            draw_superellipse(cr, 50.0, 58.0, 35.0, 30.0, 2.45);
            draw_capsule(cr, 52.0, 24.0, 14.0, 30.0, 24.0);
            draw_capsule_pair(cr, 22.0, 66.0, 26.0, 12.0, -34.0);
            eye = EyeSpec { cy: 54.0, height: 17.5, ..Default::default() };
        }
        "NARWHAL_STAR" => {
            draw_oval(cr, 50.0, 57.0, 36.0, 32.0);
            draw_capsule_pair(cr, 22.0, 66.0, 26.0, 12.0, -34.0);
            draw_rounded_poly(cr, 0.25, &[40, 38, 49, 8, 51, 8, 60, 38]);
            eye = EyeSpec { cy: 54.0, spacing: 18.5, ..Default::default() };
        }
        "AXOLOTL_GILL" => {
            draw_superellipse(cr, 50.0, 56.0, 32.0, 31.0, 3.15);
            draw_capsule_pair(cr, 22.0, 35.0, 32.0, 11.0, 39.0);
            draw_capsule_pair(cr, 21.0, 51.0, 31.0, 11.0, 7.0);
            draw_capsule_pair(cr, 21.0, 67.0, 29.0, 11.0, -23.0);
            eye = EyeSpec { cy: 54.0, spacing: 17.0, ..Default::default() };
        }
        "PUFFER_ROUND" => {
            draw_polar_blob(cr, 50.0, 50.0, 36.0, 12, 4.2, -90.0);
            draw_capsule_pair(cr, 16.0, 62.0, 18.0, 11.0, -25.0);
            eye = EyeSpec { cy: 49.0, spacing: 18.0, height: 16.0, ..Default::default() };
        }
        "OCTO_TAKOYAKI" => {
            draw_oval(cr, 50.0, 46.0, 36.0, 37.0);
            draw_oval_pair(cr, 22.0, 75.0, 13.0, 12.0);
            draw_oval_pair(cr, 41.0, 78.0, 11.0, 14.0);
            eye = EyeSpec { cy: 50.0, height: 18.0, ..Default::default() };
        }
        "JELLY_FLOAT" => {
            draw_dome(cr, 9.0, 68.0, 9.0);
            draw_capsule_pair(cr, 28.0, 70.0, 11.0, 35.0, 0.0);
            draw_capsule(cr, 50.0, 74.0, 12.0, 36.0, 0.0);
            eye = EyeSpec { cy: 43.0, spacing: 17.5, height: 17.0, ..Default::default() };
        }
        "DOLPHIN_WAVE" => {
            draw_superellipse(cr, 50.0, 57.0, 34.0, 28.0, 2.7);
            draw_capsule(cr, 54.0, 24.0, 14.0, 26.0, 36.0);
            draw_capsule_pair(cr, 20.0, 60.0, 25.0, 13.0, -24.0);
            eye = EyeSpec { cy: 55.0, width: 7.2, height: 16.5, ..Default::default() };
        }
        "DUCKLING_QUACK" => {
            draw_superellipse(cr, 50.0, 56.0, 34.0, 31.0, 2.45);
            draw_capsule(cr, 44.0, 22.0, 10.0, 22.0, -14.0);
            draw_capsule(cr, 56.0, 23.0, 10.0, 20.0, 28.0);
            draw_capsule_pair(cr, 20.0, 65.0, 24.0, 13.0, 28.0);
            eye = EyeSpec { cy: 53.0, width: 8.0, ..Default::default() };
        }
        "COCKATIEL_CREST" => {
            draw_oval(cr, 50.0, 56.0, 33.0, 33.0);
            draw_capsule(cr, 51.0, 20.0, 13.0, 28.0, 22.0);
            draw_capsule_pair(cr, 20.0, 59.0, 24.0, 14.0, -30.0);
            draw_capsule_pair(cr, 25.0, 67.0, 21.0, 13.0, -25.0);
            eye = EyeSpec { cy: 51.0, spacing: 17.5, height: 18.0, ..Default::default() };
        }
        "SWAN_CROWN" => {
            draw_superellipse(cr, 50.0, 55.0, 32.0, 33.0, 2.3);
            draw_rounded_poly(cr, 0.22, &[31, 34, 30, 17, 41, 23, 50, 10, 59, 23, 70, 17, 69, 34]);
            draw_capsule_pair(cr, 20.0, 57.0, 24.0, 12.0, 39.0);
            draw_capsule_pair(cr, 23.0, 66.0, 23.0, 12.0, 35.0);
            eye = EyeSpec { cy: 51.0, width: 7.2, height: 18.0, ..Default::default() };
        }
        "TOUCAN_TROPIC" => {
            draw_superellipse(cr, 50.0, 57.0, 33.0, 31.0, 2.6);
            draw_capsule(cr, 56.0, 24.0, 38.0, 14.0, -24.0);
            draw_capsule_pair(cr, 21.0, 67.0, 24.0, 12.0, 24.0);
            eye = EyeSpec { cy: 52.0, spacing: 18.5, width: 7.2, ..Default::default() };
        }
        "KIWI_BERRY" => {
            draw_superellipse(cr, 50.0, 59.0, 37.0, 33.0, 2.2);
            draw_capsule(cr, 42.0, 22.0, 10.0, 22.0, -35.0);
            eye = EyeSpec { cy: 56.0, spacing: 16.0, height: 15.5, ..Default::default() };
        }
        "BAT_ECHO" => {
            draw_superellipse(cr, 50.0, 57.0, 27.0, 29.0, 2.7);
            draw_rounded_poly_pair(cr, 0.20, &[23, 43, 20, 10, 31, 16, 44, 34, 37, 46]);
            draw_rounded_poly_pair(cr, 0.22, &[31, 50, 9, 35, 10, 70, 24, 72, 37, 73]);
            eye = EyeSpec { cy: 55.0, spacing: 16.5, height: 16.5, ..Default::default() };
        }
        "HUMMING_ZIP" => {
            draw_oval(cr, 50.0, 53.0, 27.0, 31.0);
            draw_capsule_pair(cr, 24.0, 42.0, 16.0, 46.0, -35.0);
            draw_rounded_poly(cr, 0.28, &[34, 75, 66, 75, 66, 88, 55, 86, 50, 92, 45, 86, 34, 88]);
            eye = EyeSpec { cy: 48.0, width: 7.2, height: 17.5, ..Default::default() };
        }
        "FLAMINGO_PINK" => {
            draw_oval(cr, 50.0, 55.0, 31.0, 32.0);
            draw_capsule(cr, 48.0, 19.0, 12.0, 26.0, 18.0);
            draw_capsule_pair(cr, 20.0, 62.0, 24.0, 14.0, 20.0);
            eye = EyeSpec { cy: 50.0, width: 7.2, height: 18.5, ..Default::default() };
        }
        "CROW_SHADOW" => {
            draw_superellipse(cr, 50.0, 55.0, 32.0, 34.0, 2.6);
            draw_rounded_poly(cr, 0.25, &[27, 35, 31, 15, 42, 20, 47, 8, 56, 19, 69, 13, 69, 36]);
            draw_capsule_pair(cr, 24.0, 68.0, 28.0, 15.0, -35.0);
            eye = EyeSpec { cy: 51.0, spacing: 19.0, height: 18.5, ..Default::default() };
        }
        "CAPYBARA_ZEN" => {
            draw_superellipse(cr, 50.0, 57.0, 39.0, 29.0, 4.5);
            draw_oval_pair(cr, 23.0, 32.0, 10.0, 11.0);
            draw_oval(cr, 50.0, 22.0, 13.0, 13.0);
            eye = EyeSpec { cy: 56.0, height: 15.5, ..Default::default() };
        }
        "CORGI_LOAF" => {
            draw_superellipse(cr, 50.0, 62.0, 40.0, 27.0, 3.1);
            draw_rounded_poly_pair(cr, 0.26, &[17, 54, 15, 11, 32, 20, 46, 48]);
            eye = EyeSpec { cy: 60.0, spacing: 19.0, height: 17.5, ..Default::default() };
        }
        "LOP_LAMB" => {
            draw_superellipse(cr, 50.0, 57.0, 32.0, 32.0, 2.5);
            draw_polar_blob(cr, 50.0, 44.0, 30.0, 9, 5.5, -90.0);
            draw_capsule_pair(cr, 19.0, 52.0, 24.0, 14.0, -28.0);
            eye = EyeSpec { cy: 54.0, spacing: 17.0, height: 16.0, ..Default::default() };
        }
        "HIGHLAND_CALF" => {
            draw_superellipse(cr, 50.0, 59.0, 33.0, 31.0, 3.1);
            draw_capsule_pair(cr, 24.0, 28.0, 12.0, 34.0, -24.0);
            draw_capsule_pair(cr, 19.0, 51.0, 22.0, 12.0, 17.0);
            eye = EyeSpec { cy: 55.0, width: 8.0, ..Default::default() };
        }
        "PIGLET_BOOP" => {
            draw_superellipse(cr, 50.0, 55.0, 38.0, 34.0, 2.25);
            draw_rounded_poly_pair(cr, 0.28, &[20, 48, 12, 16, 43, 28, 35, 35]);
            eye = EyeSpec { cy: 55.0, spacing: 16.0, width: 8.0, height: 15.0, ..Default::default() };
        }
        "GIRAFFE_SPOT" => {
            draw_superellipse(cr, 50.0, 60.0, 33.0, 30.0, 2.65);
            draw_capsule_pair(cr, 37.0, 29.0, 10.0, 30.0, -6.0);
            draw_oval_pair(cr, 36.0, 16.0, 8.0, 8.0);
            draw_capsule_pair(cr, 20.0, 43.0, 25.0, 13.0, 27.0);
            eye = EyeSpec { cy: 58.0, spacing: 16.0, ..Default::default() };
        }
        "LION_MANE" => {
            draw_polar_blob(cr, 50.0, 50.0, 36.5, 10, 5.5, -90.0);
            eye = EyeSpec { cy: 50.0, spacing: 19.5, height: 18.5, ..Default::default() };
        }
        "ELEPHANT_TRUNK" => {
            draw_superellipse(cr, 50.0, 51.0, 30.0, 33.0, 2.5);
            draw_oval_pair(cr, 22.0, 50.0, 16.0, 24.0);
            draw_capsule(cr, 50.0, 80.0, 15.0, 24.0, 0.0);
            eye = EyeSpec { cy: 48.0, spacing: 18.0, height: 17.0, ..Default::default() };
        }
        "FENNEC_RADAR" => {
            draw_oval(cr, 50.0, 64.0, 26.0, 25.0);
            draw_rounded_poly_pair(cr, 0.22, &[28, 63, 11, 12, 22, 11, 45, 55]);
            eye = EyeSpec { cy: 61.0, spacing: 15.5, width: 7.0, height: 17.0, ..Default::default() };
        }
        "DEER_FAWN" => {
            draw_oval(cr, 50.0, 61.0, 33.0, 29.0);
            draw_capsule_pair(cr, 22.0, 46.0, 27.0, 13.0, 17.0);
            draw_capsule_pair(cr, 34.0, 29.0, 8.0, 39.0, -14.0);
            draw_capsule_pair(cr, 27.0, 23.0, 8.0, 24.0, -36.0);
            draw_capsule_pair(cr, 37.0, 21.0, 8.0, 24.0, 18.0);
            eye = EyeSpec { cy: 58.0, spacing: 16.5, height: 16.5, ..Default::default() };
        }
        "FROG_RIBBIT" => {
            draw_superellipse(cr, 50.0, 59.0, 41.0, 30.0, 2.65);
            draw_oval_pair(cr, 31.0, 31.0, 17.0, 17.0);
            eye = EyeSpec { cy: 50.0, spacing: 19.5, width: 8.2, height: 15.0, ..Default::default() };
        }
        "CHAMELEON_CURL" => {
            // Render silhouette into an isolated group so DestOut tail spiral only punches out the mascot
            cr.push_group();
            let _ = cr.set_source(&grad);
            draw_superellipse(cr, 46.0, 56.0, 34.0, 29.0, 2.5);
            cr.move_to(28.0, 37.0);
            cr.curve_to(32.0, 22.0, 41.0, 14.0, 53.0, 9.0);
            cr.curve_to(57.0, 8.0, 59.0, 10.0, 58.0, 15.0);
            cr.curve_to(57.0, 25.0, 63.0, 31.0, 68.0, 38.0);
            cr.close_path();
            let _ = cr.fill();
            // Curled chameleon tail
            cr.move_to(62.0, 62.0);
            cr.curve_to(66.0, 52.0, 84.0, 49.0, 90.0, 64.0);
            cr.curve_to(98.0, 83.0, 80.0, 96.0, 65.0, 90.0);
            cr.curve_to(60.0, 88.0, 53.0, 84.0, 50.0, 81.0);
            cr.close_path();
            let _ = cr.fill();
            // Punch out spiral notch
            cr.set_operator(cairo::Operator::DestOut);
            cr.set_source_rgba(0.0, 0.0, 0.0, 1.0);
            cr.move_to(79.0, 61.0);
            cr.curve_to(86.0, 61.0, 88.0, 71.0, 83.0, 77.0);
            cr.curve_to(80.0, 80.0, 74.0, 81.0, 72.0, 77.0);
            cr.curve_to(70.0, 73.0, 74.0, 68.0, 78.0, 70.0);
            cr.curve_to(81.0, 71.0, 82.0, 67.0, 78.0, 66.0);
            cr.curve_to(75.0, 65.0, 76.0, 61.0, 79.0, 61.0);
            cr.close_path();
            let _ = cr.fill();
            let _ = cr.pop_group_to_source();
            cr.set_operator(cairo::Operator::Over);
            let _ = cr.paint();
            eye = EyeSpec { cy: 52.0, spacing: 17.0, height: 16.0, cx: 46.0, ..Default::default() };
        }
        "TURTLE_SHELL" => {
            draw_dome(cr, 11.0, 63.0, 8.0);
            draw_superellipse(cr, 50.0, 61.0, 32.0, 29.0, 2.8);
            draw_capsule_pair(cr, 22.0, 74.0, 24.0, 13.0, -24.0);
            eye = EyeSpec { cy: 55.0, width: 8.0, height: 16.5, ..Default::default() };
        }
        "HONEY_BEE" => {
            draw_oval(cr, 50.0, 57.0, 33.0, 33.0);
            draw_capsule_pair(cr, 30.0, 24.0, 8.0, 24.0, -18.0);
            draw_oval_pair(cr, 24.0, 15.0, 7.0, 7.0);
            draw_capsule_pair(cr, 19.0, 55.0, 19.0, 27.0, -40.0);
            eye = EyeSpec { cy: 53.0, spacing: 16.5, ..Default::default() };
        }
        "LADYBUG_DOT" => {
            cr.push_group();
            let _ = cr.set_source(&grad);
            draw_dome(cr, 23.0, 91.0, 10.0);
            draw_capsule_pair(cr, 34.0, 24.0, 8.0, 22.0, -29.0);
            draw_oval_pair(cr, 29.0, 15.0, 6.0, 6.0);
            // Wing split notch matching BotAvatarView.swift
            cr.set_operator(cairo::Operator::DestOut);
            cr.set_source_rgba(0.0, 0.0, 0.0, 1.0);
            draw_rounded_poly(cr, 0.34, &[44, 94, 48, 81, 52, 81, 56, 94]);
            let _ = cr.pop_group_to_source();
            cr.set_operator(cairo::Operator::Over);
            let _ = cr.paint();
            eye = EyeSpec { cy: 53.0, spacing: 17.5, height: 16.5, ..Default::default() };
        }
        "SNAIL_COZY" => {
            draw_superellipse(cr, 44.0, 61.0, 35.0, 26.0, 2.6);
            draw_oval(cr, 70.0, 62.0, 22.0, 24.0);
            draw_capsule(cr, 29.0, 33.0, 10.0, 35.0, 0.0);
            draw_capsule(cr, 58.0, 30.0, 10.0, 38.0, 0.0);
            draw_oval(cr, 29.0, 18.0, 9.0, 9.0);
            draw_oval(cr, 58.0, 14.0, 8.0, 8.0);
            eye = EyeSpec { cy: 56.0, spacing: 16.5, height: 16.0, cx: 45.0, ..Default::default() };
        }
        "BABY_DINO" => {
            draw_superellipse(cr, 50.0, 57.0, 38.0, 32.0, 2.7);
            draw_capsule(cr, 50.0, 23.0, 17.0, 30.0, 0.0);
            draw_capsule_pair(cr, 30.0, 26.0, 14.0, 27.0, -24.0);
            draw_capsule_pair(cr, 18.0, 38.0, 12.0, 23.0, -45.0);
            eye = EyeSpec { cy: 55.0, height: 17.5, ..Default::default() };
        }
        "TRICERA_HORN" => {
            draw_polar_blob(cr, 50.0, 53.0, 38.0, 7, 4.5, -90.0);
            draw_rounded_poly_pair(cr, 0.32, &[23, 43, 19, 11, 26, 11, 40, 37]);
            draw_rounded_poly(cr, 0.40, &[41, 28, 47, 8, 53, 8, 59, 28]);
            eye = EyeSpec { cy: 53.0, spacing: 18.5, width: 8.0, height: 17.0, ..Default::default() };
        }
        "BABY_DRAGON" => {
            draw_superellipse(cr, 50.0, 57.0, 30.0, 33.0, 3.3);
            draw_rounded_poly_pair(cr, 0.24, &[23, 42, 27, 11, 33, 15, 41, 33]);
            draw_rounded_poly_pair(cr, 0.22, &[30, 48, 11, 36, 11, 57, 18, 64, 26, 70, 35, 64]);
            eye = EyeSpec { cy: 54.0, spacing: 17.5, ..Default::default() };
        }
        "UNICORN_PUFF" => {
            draw_superellipse(cr, 50.0, 59.0, 38.0, 31.0, 2.45);
            draw_rounded_poly_pair(cr, 0.30, &[16, 43, 17, 21, 23, 18, 42, 34]);
            draw_rounded_poly(cr, 0.24, &[38, 37, 48, 9, 52, 9, 62, 37]);
            eye = EyeSpec { cy: 56.0, spacing: 18.0, height: 18.0, ..Default::default() };
        }
        _ => {
            // WISE_OWL (Signature default Grokbot)
            draw_superellipse(cr, 50.0, 55.0, 37.0, 35.0, 2.35);
            draw_rounded_poly_pair(cr, 0.20, &[18, 45, 14, 14, 19, 14, 43, 27]);
            draw_capsule_pair(cr, 20.0, 65.0, 17.0, 27.0, -17.0);
            eye = EyeSpec { cy: 50.0, spacing: 18.5, height: 18.5, ..Default::default() };
        }
    }

    // Draw signature upright twin capsule eyes
    cr.set_source_rgb(colors.eyes.0, colors.eyes.1, colors.eyes.2);
    let offset = eye.spacing * 0.5;
    let hw = eye.width * 0.5;
    let hh = eye.height * 0.5;
    let r = hw.min(hh);
    rounded_rect_path(cr, eye.cx - offset - hw, eye.cy - hh, eye.width, eye.height, r);
    let _ = cr.fill();
    rounded_rect_path(cr, eye.cx + offset - hw, eye.cy - hh, eye.width, eye.height, r);
    let _ = cr.fill();

    let _ = cr.restore();
}

fn draw_fox_head(cr: &cairo::Context) {
    cr.move_to(50.0, 27.0);
    cr.curve_to(71.0, 27.0, 85.0, 42.0, 84.0, 56.0);
    cr.curve_to(83.0, 71.0, 70.0, 77.0, 59.0, 86.0);
    cr.curve_to(54.0, 90.0, 46.0, 90.0, 41.0, 86.0);
    cr.curve_to(30.0, 77.0, 17.0, 71.0, 16.0, 56.0);
    cr.curve_to(15.0, 42.0, 29.0, 27.0, 50.0, 27.0);
    cr.close_path();
    let _ = cr.fill();
}

fn draw_superellipse(cr: &cairo::Context, cx: f64, cy: f64, rx: f64, ry: f64, exp: f64) {
    let count = 48;
    let power = 2.0 / exp;
    for i in 0..=count {
        let theta = (i as f64) * 2.0 * PI / (count as f64);
        let x = theta.cos();
        let y = theta.sin();
        let sx = if x < 0.0 { -1.0 } else { 1.0 };
        let sy = if y < 0.0 { -1.0 } else { 1.0 };
        let px = cx + rx * sx * x.abs().powf(power);
        let py = cy + ry * sy * y.abs().powf(power);
        if i == 0 {
            cr.move_to(px, py);
        } else {
            cr.line_to(px, py);
        }
    }
    cr.close_path();
    let _ = cr.fill();
}

fn draw_oval(cr: &cairo::Context, cx: f64, cy: f64, rx: f64, ry: f64) {
    let _ = cr.save();
    cr.translate(cx, cy);
    cr.scale(rx, ry);
    cr.arc(0.0, 0.0, 1.0, 0.0, 2.0 * PI);
    let _ = cr.fill();
    let _ = cr.restore();
}

fn draw_oval_pair(cr: &cairo::Context, cx: f64, cy: f64, rx: f64, ry: f64) {
    draw_oval(cr, cx, cy, rx, ry);
    draw_oval(cr, 100.0 - cx, cy, rx, ry);
}

fn draw_capsule(cr: &cairo::Context, cx: f64, cy: f64, w: f64, h: f64, angle_deg: f64) {
    let _ = cr.save();
    cr.translate(cx, cy);
    if angle_deg != 0.0 {
        cr.rotate(angle_deg.to_radians());
    }
    rounded_rect_path(cr, -w * 0.5, -h * 0.5, w, h, (w * 0.5).min(h * 0.5));
    let _ = cr.fill();
    let _ = cr.restore();
}

fn draw_capsule_pair(cr: &cairo::Context, cx: f64, cy: f64, w: f64, h: f64, angle_deg: f64) {
    draw_capsule(cr, cx, cy, w, h, angle_deg);
    draw_capsule(cr, 100.0 - cx, cy, w, h, -angle_deg);
}

fn draw_dome(cr: &cairo::Context, top: f64, bottom: f64, left: f64) {
    let mid = top + (bottom - top) * 0.78;
    cr.move_to(50.0, top);
    cr.curve_to(76.0, top, 100.0 - left, mid, 100.0 - left, bottom - 11.0);
    cr.curve_to(100.0 - left, bottom, 76.0, bottom, 50.0, bottom);
    cr.curve_to(24.0, bottom, left, bottom, left, bottom - 11.0);
    cr.curve_to(left, mid, 24.0, top, 50.0, top);
    cr.close_path();
    let _ = cr.fill();
}

fn draw_polar_blob(cr: &cairo::Context, cx: f64, cy: f64, r: f64, lobes: usize, depth: f64, phase_deg: f64) {
    let count = (lobes * 8).max(24);
    let phase = phase_deg.to_radians();
    for i in 0..=count {
        let theta = (i as f64) * 2.0 * PI / (count as f64);
        let angle = theta + phase;
        let dist = r + depth * (theta * lobes as f64).cos();
        let px = cx + dist * angle.cos();
        let py = cy + dist * angle.sin();
        if i == 0 {
            cr.move_to(px, py);
        } else {
            cr.line_to(px, py);
        }
    }
    cr.close_path();
    let _ = cr.fill();
}

fn draw_polar_blob_pair(cr: &cairo::Context, cx: f64, cy: f64, r: f64, lobes: usize, depth: f64, phase_deg: f64) {
    draw_polar_blob(cr, cx, cy, r, lobes, depth, phase_deg);
    let _ = cr.save();
    cr.translate(100.0, 0.0);
    cr.scale(-1.0, 1.0);
    draw_polar_blob(cr, cx, cy, r, lobes, depth, phase_deg);
    let _ = cr.restore();
}

fn draw_rounded_poly(cr: &cairo::Context, rounding: f64, pts: &[i32]) {
    let n = pts.len();
    if n < 6 {
        return;
    }
    let mut i = 0;
    while i < n {
        let prev = (i + n - 2) % n;
        let next = (i + 2) % n;
        let x = pts[i] as f64;
        let y = pts[i + 1] as f64;
        let sx = x + (pts[prev] as f64 - x) * rounding;
        let sy = y + (pts[prev + 1] as f64 - y) * rounding;
        let ex = x + (pts[next] as f64 - x) * rounding;
        let ey = y + (pts[next + 1] as f64 - y) * rounding;
        if i == 0 {
            cr.move_to(sx, sy);
        } else {
            cr.line_to(sx, sy);
        }
        let c1x = sx + (2.0 / 3.0) * (x - sx);
        let c1y = sy + (2.0 / 3.0) * (y - sy);
        let c2x = ex + (2.0 / 3.0) * (x - ex);
        let c2y = ey + (2.0 / 3.0) * (y - ey);
        cr.curve_to(c1x, c1y, c2x, c2y, ex, ey);
        i += 2;
    }
    cr.close_path();
    let _ = cr.fill();
}

fn draw_rounded_poly_pair(cr: &cairo::Context, rounding: f64, pts: &[i32]) {
    draw_rounded_poly(cr, rounding, pts);
    let mut mirrored = Vec::with_capacity(pts.len());
    let mut i = 0;
    while i + 1 < pts.len() {
        mirrored.push(100 - pts[i]);
        mirrored.push(pts[i + 1]);
        i += 2;
    }
    draw_rounded_poly(cr, rounding, &mirrored);
}

#[cfg(test)]
mod tests {
    use super::*;
    use gtk4::prelude::TextureExt;

    fn alpha_at(surface: &mut cairo::ImageSurface, x: usize, y: usize) -> u8 {
        surface.flush();
        let stride = surface.stride() as usize;
        let data = surface.data().expect("surface data");
        data[y * stride + x * 4 + 3]
    }

    #[test]
    fn koala_ears_mirror_symmetrically_and_cutout_mascots_punch_transparent_notches() {
        let size = 100;
        // Koala ears (odd 7-lobe polar blob pair) must be horizontally symmetric around x = 50
        let mut koala = cairo::ImageSurface::create(cairo::Format::ARgb32, size, size).unwrap();
        {
            let cr = cairo::Context::new(&koala).unwrap();
            draw_bot_mascot(&cr, "KOALA_NAP", "#6366F1", 0.0, 0.0, size as f64, false);
        }
        let mut asym = 0usize;
        for y in 20..68 {
            for x in 5..30 {
                let left = alpha_at(&mut koala, x, y) > 128;
                let right = alpha_at(&mut koala, 99 - x, y) > 128;
                if left != right {
                    asym += 1;
                }
            }
        }
        assert!(
            asym <= 12,
            "KOALA_NAP ears should be horizontally symmetric (asym pixels = {asym})"
        );

        // Chameleon curled tail spiral notch around (78, 74) should be punched out (transparent)
        let mut cham = cairo::ImageSurface::create(cairo::Format::ARgb32, size, size).unwrap();
        {
            let cr = cairo::Context::new(&cham).unwrap();
            draw_bot_mascot(&cr, "CHAMELEON_CURL", "#059669", 0.0, 0.0, size as f64, false);
        }
        assert!(alpha_at(&mut cham, 46, 56) > 200, "Chameleon body filled");
        assert!(alpha_at(&mut cham, 78, 74) < 32, "Chameleon tail spiral cutout punched");

        // Ladybug bottom wing notch at (50, 88) should be punched out (transparent)
        let mut bug = cairo::ImageSurface::create(cairo::Format::ARgb32, size, size).unwrap();
        {
            let cr = cairo::Context::new(&bug).unwrap();
            draw_bot_mascot(&cr, "LADYBUG_DOT", "#E11D48", 0.0, 0.0, size as f64, false);
        }
        assert!(alpha_at(&mut bug, 50, 60) > 200, "Ladybug body filled");
        assert!(alpha_at(&mut bug, 50, 88) < 32, "Ladybug wing notch punched");
    }

    #[test]
    fn cached_bot_avatar_textures_reuse_entries_and_respect_hidpi_scale() {
        let a1 = cached_bot_avatar_texture("WISE_OWL", "#171922", 32, 1, false)
            .expect("1x owl avatar");
        let a1_hit = cached_bot_avatar_texture("WISE_OWL", "#171922", 32, 1, false)
            .expect("cached 1x owl avatar");
        assert_eq!(a1, a1_hit);
        assert_eq!(a1.width(), 32);
        assert_eq!(a1.height(), 32);

        let a2 = cached_bot_avatar_texture("WISE_OWL", "#171922", 32, 2, true)
            .expect("2x dark owl avatar");
        assert_eq!(a2.width(), 64);
        assert_eq!(a2.height(), 64);
        assert_ne!(a1, a2);
    }
}
