use crate::theme::parse_hex_rgba_f64;
use gtk4::cairo;
use gtk4::gdk;
use gtk4::glib;
use gtk4::graphene;
use gtk4::prelude::*;
use gtk4::DrawingArea;
use qrcode::QrCode;
use std::cell::RefCell;
use std::collections::{HashMap, VecDeque};
use std::f64::consts::PI;
use std::fs::File;
use std::io::BufWriter;
use std::path::Path;

/// Lightweight GTK4 widget subclass that blits a cached `gdk::MemoryTexture` directly onto
/// the GSK `Snapshot` (`GskTextureNode`) instead of creating a `GskCairoNode` and re-parsing
/// SVG paths or 48-point `powf` geometry on every frame.
mod cached_paint {
    use super::*;
    use gtk4::subclass::prelude::*;
    use std::cell::Cell;

    pub type TextureResolver = Box<dyn Fn(&gtk4::Widget, i32, i32) -> Option<gdk::MemoryTexture>>;

    #[derive(Default)]
    pub struct MiloCachedPaintInner {
        pub content_size: Cell<i32>,
        pub resolver: RefCell<Option<TextureResolver>>,
        /// Per-widget memoized texture keyed by `(side, scale, quantized widget CSS RGBA)`
        /// so steady-state GTK4 snapshot frames avoid heap String/Vec keys and HashMap lookups.
        pub last_tex: RefCell<Option<(i32, i32, (u8, u8, u8, u8), gdk::MemoryTexture)>>,
    }

    #[glib::object_subclass]
    impl ObjectSubclass for MiloCachedPaintInner {
        const NAME: &'static str = "MiloCachedPaint";
        type Type = MiloCachedPaint;
        type ParentType = gtk4::Widget;
    }

    impl ObjectImpl for MiloCachedPaintInner {}

    impl WidgetImpl for MiloCachedPaintInner {
        fn measure(&self, _orientation: gtk4::Orientation, _for_size: i32) -> (i32, i32, i32, i32) {
            let s = self.content_size.get().max(0);
            (s, s, -1, -1)
        }

        fn snapshot(&self, snapshot: &gtk4::Snapshot) {
            let obj = self.obj();
            let w = obj.width();
            let h = obj.height();
            if w <= 0 || h <= 0 {
                return;
            }
            let side = w.min(h).max(1);
            let scale = obj.scale_factor().clamp(1, 4);
            let c = obj.color();
            let rgba = (
                (c.red().clamp(0.0, 1.0) * 255.0).round() as u8,
                (c.green().clamp(0.0, 1.0) * 255.0).round() as u8,
                (c.blue().clamp(0.0, 1.0) * 255.0).round() as u8,
                (c.alpha().clamp(0.0, 1.0) * 255.0).round() as u8,
            );
            let cached_tex = {
                let guard = self.last_tex.borrow();
                guard
                    .as_ref()
                    .and_then(|(s, sc, col, t)| (*s == side && *sc == scale && *col == rgba).then(|| t.clone()))
            };
            let tex = cached_tex.or_else(|| {
                let resolved = {
                    let resolver = self.resolver.borrow();
                    resolver
                        .as_ref()
                        .and_then(|f| f(obj.upcast_ref::<gtk4::Widget>(), side, scale))
                };
                if let Some(ref t) = resolved {
                    *self.last_tex.borrow_mut() = Some((side, scale, rgba, t.clone()));
                }
                resolved
            });
            if let Some(tex) = tex {
                let ox = ((w - side) as f32) * 0.5;
                let oy = ((h - side) as f32) * 0.5;
                snapshot.append_texture(
                    &tex,
                    &graphene::Rect::new(ox, oy, side as f32, side as f32),
                );
            }
        }
    }

    glib::wrapper! {
        pub struct MiloCachedPaint(ObjectSubclass<MiloCachedPaintInner>)
            @extends gtk4::Widget,
            @implements gtk4::Accessible, gtk4::Buildable, gtk4::ConstraintTarget;
    }

    impl MiloCachedPaint {
        pub fn new(size: i32, resolver: TextureResolver) -> Self {
            let obj: Self = glib::Object::new();
            obj.imp().content_size.set(size.max(1));
            *obj.imp().resolver.borrow_mut() = Some(resolver);
            obj.set_valign(gtk4::Align::Center);
            obj.set_halign(gtk4::Align::Center);
            obj
        }
    }
}

pub use cached_paint::MiloCachedPaint;

pub(crate) struct BoundedTexCache<K: Eq + std::hash::Hash + Clone> {
    map: HashMap<K, gdk::MemoryTexture>,
    order: VecDeque<K>,
    cap: usize,
}

impl<K: Eq + std::hash::Hash + Clone> BoundedTexCache<K> {
    pub(crate) fn new(cap: usize) -> Self {
        Self {
            map: HashMap::with_capacity(cap.min(256)),
            order: VecDeque::with_capacity(cap.min(256)),
            cap: cap.max(1),
        }
    }

    pub(crate) fn get_or_insert_with(
        &mut self,
        key: K,
        render: impl FnOnce() -> Option<gdk::MemoryTexture>,
    ) -> Option<gdk::MemoryTexture> {
        if let Some(tex) = self.map.get(&key) {
            return Some(tex.clone());
        }
        let tex = render()?;
        if self.map.len() >= self.cap {
            while let Some(oldest) = self.order.pop_front() {
                if self.map.remove(&oldest).is_some() {
                    break;
                }
            }
        }
        self.order.push_back(key.clone());
        self.map.insert(key, tex.clone());
        Some(tex)
    }

    #[cfg(test)]
    pub(crate) fn len(&self) -> usize {
        self.map.len()
    }
}

/// Rasterizes Cairo drawing commands onto a crisp HiDPI `ImageSurface` and packages the pixels
/// as a `gdk::MemoryTexture` ready for zero-copy GPU texture upload in GSK.
pub(crate) fn render_to_memory_texture(
    logical_size: i32,
    scale_factor: i32,
    draw: impl FnOnce(&cairo::Context, f64),
) -> Option<gdk::MemoryTexture> {
    let scale = scale_factor.clamp(1, 4);
    let side = logical_size.max(1);
    let px = (side * scale).clamp(1, 2048);
    let mut surface = cairo::ImageSurface::create(cairo::Format::ARgb32, px, px).ok()?;
    {
        let cr = cairo::Context::new(&surface).ok()?;
        cr.scale(scale as f64, scale as f64);
        draw(&cr, side as f64);
    }
    surface.flush();
    let stride = surface.stride() as usize;
    let data = surface.data().ok()?;
    let bytes = glib::Bytes::from(&*data);
    #[cfg(target_endian = "little")]
    let fmt = gdk::MemoryFormat::B8g8r8a8Premultiplied;
    #[cfg(target_endian = "big")]
    let fmt = gdk::MemoryFormat::A8r8g8b8Premultiplied;
    Some(gdk::MemoryTexture::new(px, px, fmt, &bytes, stride))
}

#[inline]
fn quantize_rgba(r: f64, g: f64, b: f64, a: f64) -> (u8, u8, u8, u8) {
    let to_u8 = |v: f64| (v.clamp(0.0, 1.0) * 255.0).round() as u8;
    (to_u8(r), to_u8(g), to_u8(b), to_u8(a))
}

#[derive(Clone, PartialEq, Eq, Hash)]
enum IconTexKey {
    Milo {
        icon: MiloIcon,
        rgba: (u8, u8, u8, u8),
        size: i32,
        scale: i32,
        lw_tenths: u16,
    },
    Provider {
        kind: ProviderLogoKind,
        rgba: (u8, u8, u8, u8),
        size: i32,
        scale: i32,
    },
    Brand {
        size: i32,
        scale: i32,
        is_dark: bool,
    },
}

thread_local! {
    static ICON_TEX_CACHE: RefCell<BoundedTexCache<IconTexKey>> =
        RefCell::new(BoundedTexCache::new(384));
}

pub(crate) fn cached_icon_texture(
    icon: MiloIcon,
    rgba: (u8, u8, u8, u8),
    size: i32,
    scale: i32,
    line_width: f64,
) -> Option<gdk::MemoryTexture> {
    let effective_lw = match icon {
        MiloIcon::MoreDots | MiloIcon::MoreVertical => line_width.max(2.6),
        _ => line_width,
    };
    let lw_tenths = (effective_lw * 10.0).round().clamp(1.0, 200.0) as u16;
    let key = IconTexKey::Milo {
        icon,
        rgba,
        size,
        scale,
        lw_tenths,
    };
    ICON_TEX_CACHE.with(|cache| {
        cache.borrow_mut().get_or_insert_with(key, || {
            render_to_memory_texture(size, scale, |cr, side| {
                let s = side / 24.0;
                cr.scale(s, s);
                cr.set_source_rgba(
                    rgba.0 as f64 / 255.0,
                    rgba.1 as f64 / 255.0,
                    rgba.2 as f64 / 255.0,
                    rgba.3 as f64 / 255.0,
                );
                cr.set_line_width(effective_lw);
                cr.set_line_cap(cairo::LineCap::Round);
                cr.set_line_join(cairo::LineJoin::Round);
                apply_svg_path(cr, icon.svg_path());
                if matches!(icon, MiloIcon::Stop) {
                    let _ = cr.fill();
                } else {
                    let _ = cr.stroke();
                }
            })
        })
    })
}

fn cached_provider_texture(
    kind: ProviderLogoKind,
    rgba: (u8, u8, u8, u8),
    size: i32,
    scale: i32,
) -> Option<gdk::MemoryTexture> {
    let uses_fg = matches!(
        kind,
        ProviderLogoKind::ChatGpt
            | ProviderLogoKind::OpenCode
            | ProviderLogoKind::Ollama
            | ProviderLogoKind::Custom
    );
    let key_rgba = if uses_fg { rgba } else { (0, 0, 0, 0) };
    let key = IconTexKey::Provider {
        kind,
        rgba: key_rgba,
        size,
        scale,
    };
    ICON_TEX_CACHE.with(|cache| {
        cache.borrow_mut().get_or_insert_with(key, || {
            render_to_memory_texture(size, scale, |cr, side| {
                draw_provider_logo(
                    cr,
                    kind,
                    side,
                    (
                        rgba.0 as f64 / 255.0,
                        rgba.1 as f64 / 255.0,
                        rgba.2 as f64 / 255.0,
                        rgba.3 as f64 / 255.0,
                    ),
                );
            })
        })
    })
}

pub(crate) fn cached_brand_emblem_texture(
    size: i32,
    scale: i32,
    is_dark: bool,
) -> Option<gdk::MemoryTexture> {
    let key = IconTexKey::Brand {
        size,
        scale,
        is_dark,
    };
    ICON_TEX_CACHE.with(|cache| {
        cache.borrow_mut().get_or_insert_with(key, || {
            render_to_memory_texture(size, scale, |cr, side| {
                draw_milo_brand_mark(cr, side, true, is_dark);
            })
        })
    })
}

/// Full Milo custom 24x24 Lucide-style vector icon set (exact paths from MiloIconData.swift).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[allow(dead_code)]
pub enum MiloIcon {
    Chat,
    Bot,
    Panel,
    Sidebar,
    NewChat,
    SendUp,
    Plus,
    Search,
    Voice,
    Folder,
    Sparkle,
    Drawing,
    Code,
    Globe,
    Pin,
    Unpin,
    MiniProgram,
    Plugin,
    Back,
    ArrowLeft,
    MoreDots,
    MoreVertical,
    CloseCircle,
    ClearCircle,
    ThemeToggle,
    Check,
    ChevronUp,
    ChevronDown,
    ChevronRight,
    Unlink,
    Users,
    Copy,
    Fork,
    Edit,
    Archive,
    Lock,
    Trash,
    Share,
    Reply,
    Stop,
    Zap,
    Clock,
    Play,
    Pause,
    Settings,
    Usage,
    Devices,
    Image,
    File,
    Plan,
    Close,
    Refresh,
    PointerHand,
    ClipboardPaste,
    Keyboard,
    PanelLeft,
    PanelRight,
    ListFilter,
    BranchSplit,
    Laptop,
    BellOff,
    User,
    Sliders,
    Key,
    SwitchHorizontal,
    LogIn,
}

impl MiloIcon {
    pub fn svg_path(self) -> &'static str {
        match self {
            Self::Chat => "M 7.9,20 A 9,9 0 1,0 4,16.1 L 2,22 Z",
            Self::Bot => "M 12,8 V 4 H 8 M 6,8 H 18 A 2,2 0 0,1 20,10 V 18 A 2,2 0 0,1 18,20 H 6 A 2,2 0 0,1 4,18 V 10 A 2,2 0 0,1 6,8 Z M 2,14 H 4 M 20,14 H 22 M 15,13 V 15 M 9,13 V 15",
            Self::Panel => "M 4.5,3 H 8.5 A 1.5,1.5 0 0,1 10,4.5 V 8.5 A 1.5,1.5 0 0,1 8.5,10 H 4.5 A 1.5,1.5 0 0,1 3,8.5 V 4.5 A 1.5,1.5 0 0,1 4.5,3 Z M 15.5,3 H 19.5 A 1.5,1.5 0 0,1 21,4.5 V 8.5 A 1.5,1.5 0 0,1 19.5,10 H 15.5 A 1.5,1.5 0 0,1 14,8.5 V 4.5 A 1.5,1.5 0 0,1 15.5,3 Z M 4.5,14 H 8.5 A 1.5,1.5 0 0,1 10,15.5 V 19.5 A 1.5,1.5 0 0,1 8.5,21 H 4.5 A 1.5,1.5 0 0,1 3,19.5 V 15.5 A 1.5,1.5 0 0,1 4.5,14 Z M 15.5,14 H 19.5 A 1.5,1.5 0 0,1 21,15.5 V 19.5 A 1.5,1.5 0 0,1 19.5,21 H 15.5 A 1.5,1.5 0 0,1 14,19.5 V 15.5 A 1.5,1.5 0 0,1 15.5,14 Z",
            Self::Sidebar => "M 4,9.5 H 20 M 4,15.5 H 13.5",
            Self::NewChat => "M 11.5,3.5 H 5.5 A 2,2 0 0,0 3.5,5.5 V 18.5 A 2,2 0 0,0 5.5,20.5 H 18.5 A 2,2 0 0,0 20.5,18.5 V 12.5 M 17.6,3.2 A 2.2627,2.2627 0 0,1 20.8,6.4 L 12.3,14.9 L 8.0,16.0 L 9.1,11.7 Z",
            Self::SendUp => "M 12,19 V 5 M 5,12 L 12,5 L 19,12",
            Self::Plus => "M 12,5 V 19 M 5,12 H 19",
            Self::Search => "M 4,11 a 7,7 0 1,0 14,0 a 7,7 0 1,0 -14,0 M 21,21 L 16.65,16.65",
            Self::Voice => "M 2,10 V 13 M 6,6 V 17 M 10,3 V 21 M 14,8 V 15 M 18,5 V 18 M 22,10 V 13",
            Self::Folder => "M 20,20 A 2,2 0 0,0 22,18 V 8 A 2,2 0 0,0 20,6 H 12.1 A 2,2 0 0,1 10.4,5.1 L 9.6,3.9 A 2,2 0 0,0 7.9,3 H 4 A 2,2 0 0,0 2,5 V 18 A 2,2 0 0,0 4,20 Z",
            Self::Sparkle => "M 9.937,15.5 A 2,2 0 0,0 8.5,14.063 L 2.365,12.487 A 0.5,0.5 0 0,1 2.365,11.517 L 8.5,9.94 A 2,2 0 0,0 9.937,8.503 L 11.513,2.368 A 0.5,0.5 0 0,1 12.483,2.368 L 14.06,8.503 A 2,2 0 0,0 15.497,9.94 L 21.632,11.517 A 0.5,0.5 0 0,1 21.632,12.487 L 15.497,14.064 A 2,2 0 0,0 14.06,15.5 L 12.483,21.635 A 0.5,0.5 0 0,1 11.513,21.635 Z",
            Self::Drawing => "M 21.64,3.64 L 20.36,2.36 A 1.21,1.21 0 0,0 18.64,2.36 L 2.36,18.64 A 1.21,1.21 0 0,0 2.36,20.36 L 3.64,21.64 A 1.21,1.21 0 0,0 5.36,21.64 L 21.64,5.36 A 1.21,1.21 0 0,0 21.64,3.64 Z M 14,7 L 17,10 M 5,6 V 2 M 3,4 H 7 M 19,18 V 14 M 17,16 H 21",
            Self::Code => "M 18,16 L 22,12 L 18,8 M 6,8 L 2,12 L 6,16 M 14.5,4 L 9.5,20",
            Self::Globe => "M 2,12 a 10,10 0 1,0 20,0 a 10,10 0 1,0 -20,0 M 12,2 A 14.5,14.5 0 0,0 12,22 A 14.5,14.5 0 0,0 12,2 M 2,12 H 22",
            Self::Pin => "M 12,17 V 22 M 9,10.76 A 2,2 0 0,1 7.89,12.55 L 7.11,12.94 A 2,2 0 0,0 6,14.73 V 16 A 1,1 0 0,0 7,17 H 17 A 1,1 0 0,0 18,16 V 14.73 A 2,2 0 0,0 16.89,12.94 L 16.11,12.55 A 2,2 0 0,1 15,10.76 V 7 A 1,1 0 0,1 16,6 A 2,2 0 0,0 16,2 H 8 A 2,2 0 0,0 8,6 A 1,1 0 0,1 9,7 Z",
            Self::Unpin => "M 2,2 L 22,22 M 12,17 V 22 M 9,9 V 10.76 A 2,2 0 0,1 7.89,12.55 L 7.11,12.94 A 2,2 0 0,0 6,14.73 V 16 A 1,1 0 0,0 7,17 H 17 M 15,9.34 V 7 A 1,1 0 0,1 16,6 A 2,2 0 0,0 16,2 H 8.89",
            Self::MiniProgram => "M 15,7 A 4,4 0 0,1 15,15 H 12 M 9,17 A 4,4 0 0,1 9,9 H 12 M 9,15 L 15,9",
            Self::Plugin => "M 12,22 V 17 M 9,8 V 2 M 15,8 V 2 M 18,8 V 13 A 4,4 0 0,1 14,17 H 10 A 4,4 0 0,1 6,13 V 8 Z",
            Self::Back => "M 15,18 L 9,12 L 15,6",
            Self::ArrowLeft => "M 19,12 H 5 M 12,19 L 5,12 L 12,5",
            Self::MoreDots => "M 5,12 H 5.01 M 12,12 H 12.01 M 19,12 H 19.01",
            Self::MoreVertical => "M 12,5 V 5.01 M 12,12 V 12.01 M 12,19 V 19.01",
            Self::CloseCircle => "M 3,12 a 9,9 0 1,0 18,0 a 9,9 0 1,0 -18,0 M 15,9 L 9,15 M 9,9 L 15,15",
            Self::ClearCircle => "M 3,12 a 9,9 0 1,0 18,0 a 9,9 0 1,0 -18,0 M 15,9 L 9,15 M 9,9 L 15,15",
            Self::ThemeToggle => "M 12,3 A 6,6 0 0,0 21,12 A 9,9 0 1,1 12,3 Z",
            Self::Check => "M 20,6 L 9,17 L 4,12",
            Self::ChevronUp => "M 18,15 L 12,9 L 6,15",
            Self::ChevronDown => "M 6,9 L 12,15 L 18,9",
            Self::ChevronRight => "M 9,18 L 15,12 L 9,6",
            Self::Unlink => "M 18.84,12.25 L 20.56,10.53 A 5,5 0 0,0 13.49,3.46 L 11.77,5.18 M 5.16,11.75 L 3.44,13.47 A 5,5 0 0,0 10.51,20.54 L 12.23,18.82 M 8,2 V 5 M 2,8 H 5 M 16,19 V 22 M 19,16 H 22",
            Self::Users => "M 16,21 V 19 A 4,4 0 0,0 12,15 H 6 A 4,4 0 0,0 2,19 V 21 M 5,7 a 4,4 0 1,0 8,0 a 4,4 0 1,0 -8,0 M 22,21 V 19 A 4,4 0 0,0 19,15.13 M 16,3.13 A 4,4 0 0,1 16,10.87",
            Self::Copy => "M 10,8 H 20 A 2,2 0 0,1 22,10 V 20 A 2,2 0 0,1 20,22 H 10 A 2,2 0 0,1 8,20 V 10 A 2,2 0 0,1 10,8 Z M 4,16 C 2.9,16 2,15.1 2,14 V 4 C 2,2.9 2.9,2 4,2 H 14 C 15.1,2 16,2.9 16,4",
            Self::Fork => "M 6,8 V 16 M 6,16 C 6,11 18,13 18,8 M 3.5,5.5 a 2.5,2.5 0 1,0 5,0 a 2.5,2.5 0 1,0 -5,0 M 15.5,5.5 a 2.5,2.5 0 1,0 5,0 a 2.5,2.5 0 1,0 -5,0 M 3.5,18.5 a 2.5,2.5 0 1,0 5,0 a 2.5,2.5 0 1,0 -5,0",
            Self::Edit => "M 17,3 A 2.85,2.85 0 1,1 21,7 L 7.5,20.5 L 2,22 L 3.5,16.5 Z M 15,5 L 19,9",
            Self::Archive => "M 3,4 H 21 V 8 H 3 Z M 5,8 V 19 A 2,2 0 0,0 7,21 H 17 A 2,2 0 0,0 19,19 V 8 M 10,12 H 14",
            Self::Lock => "M 5,11 H 19 A 2,2 0 0,1 21,13 V 20 A 2,2 0 0,1 19,22 H 5 A 2,2 0 0,1 3,20 V 13 A 2,2 0 0,1 5,11 Z M 7,11 V 7 A 5,5 0 0,1 17,7 V 11",
            Self::Trash => "M 3,6 H 21 M 19,6 V 20 A 2,2 0 0,1 17,22 H 7 A 2,2 0 0,1 5,20 V 6 M 8,6 V 4 A 2,2 0 0,1 10,2 H 14 A 2,2 0 0,1 16,4 V 6 M 10,11 V 17 M 14,11 V 17",
            Self::Share => "M 15,5 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0 M 3,12 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0 M 15,19 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0 M 8.59,13.51 L 15.42,17.49 M 15.41,6.51 L 8.59,10.49",
            Self::Reply => "M 9,14 L 4,9 L 9,4 M 20,20 V 13 A 4,4 0 0,0 16,9 H 4",
            Self::Stop => "M 6,8 A 2,2 0 0,1 8,6 H 16 A 2,2 0 0,1 18,8 V 16 A 2,2 0 0,1 16,18 H 8 A 2,2 0 0,1 6,16 Z",
            Self::Zap => "M 4,13.5 A 1,1 0 0,1 3.22,11.87 L 12.82,2.27 A 0.5,0.5 0 0,1 13.68,2.83 L 11.84,9.22 A 1,1 0 0,0 12.8,10.5 H 20 A 1,1 0 0,1 20.78,12.13 L 11.18,21.73 A 0.5,0.5 0 0,1 10.32,21.17 L 12.16,14.78 A 1,1 0 0,0 11.2,13.5 Z",
            Self::Clock => "M 3,12 a 9,9 0 1,0 18,0 a 9,9 0 1,0 -18,0 M 12,7 V 12 L 15.5,14",
            Self::Play => "M 6,4 L 20,12 L 6,20 Z",
            Self::Pause => "M 7,4 H 10 V 20 H 7 Z M 14,4 H 17 V 20 H 14 Z",
            Self::Settings => "M 12.22,2 H 11.78 A 2,2 0 0,0 9.78,4 V 4.18 A 2,2 0 0,1 8.78,5.91 L 8.35,6.16 A 2,2 0 0,1 6.35,6.16 L 6.2,6.07 A 2,2 0 0,0 3.47,6.8 L 3.25,7.18 A 2,2 0 0,0 3.98,9.91 L 4.13,10 A 2,2 0 0,1 5.13,11.73 V 12.27 A 2,2 0 0,1 4.13,14 L 3.98,14.09 A 2,2 0 0,0 3.25,16.82 L 3.47,17.2 A 2,2 0 0,0 6.2,17.93 L 6.35,17.84 A 2,2 0 0,1 8.35,17.84 L 8.78,18.09 A 2,2 0 0,1 9.78,19.82 V 20 A 2,2 0 0,0 11.78,22 H 12.22 A 2,2 0 0,0 14.22,20 V 19.82 A 2,2 0 0,1 15.22,18.09 L 15.65,17.84 A 2,2 0 0,1 17.65,17.84 L 17.8,17.93 A 2,2 0 0,0 20.53,17.2 L 20.75,16.82 A 2,2 0 0,0 20.02,14.09 L 19.87,14 A 2,2 0 0,1 18.87,12.27 V 11.73 A 2,2 0 0,1 19.87,10 L 20.02,9.91 A 2,2 0 0,0 20.75,7.18 L 20.53,6.8 A 2,2 0 0,0 17.8,6.07 L 17.65,6.16 A 2,2 0 0,1 15.65,6.16 L 15.22,5.91 A 2,2 0 0,1 14.22,4.18 V 4 A 2,2 0 0,0 12.22,2 Z M 9,12 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0",
            Self::Usage => "M 3,3 V 19 A 2,2 0 0,0 5,21 H 21 M 8,17 V 13 M 13,17 V 5 M 18,17 V 9",
            Self::Devices => "M 18,8 V 6 A 2,2 0 0,0 16,4 H 4 A 2,2 0 0,0 2,6 V 13 A 2,2 0 0,0 4,15 H 12 M 10,19 V 15 M 7,19 H 12 M 16,12 H 20 A 2,2 0 0,1 22,14 V 19 A 2,2 0 0,1 20,21 H 16 A 2,2 0 0,1 14,19 V 14 A 2,2 0 0,1 16,12 Z M 18,18 H 18.01",
            Self::Image => "M 5,3 H 19 A 2,2 0 0,1 21,5 V 19 A 2,2 0 0,1 19,21 H 5 A 2,2 0 0,1 3,19 V 5 A 2,2 0 0,1 5,3 Z M 7,9 a 2,2 0 1,0 4,0 a 2,2 0 1,0 -4,0 M 21,15 L 17.914,11.914 A 2,2 0 0,0 15.086,11.914 L 6,21",
            Self::File => "M 15,2 H 6 A 2,2 0 0,0 4,4 V 20 A 2,2 0 0,0 6,22 H 18 A 2,2 0 0,0 20,20 V 7 Z M 14,2 V 6 A 2,2 0 0,0 16,8 H 20 M 10,9 H 8 M 16,13 H 8 M 16,17 H 8",
            Self::Plan => "M 3,6.5 L 4.5,8 L 7.5,5 M 11,6 H 20 M 3,12.5 L 4.5,14 L 7.5,11 M 11,12 H 20 M 3,18.5 L 4.5,20 L 7.5,17 M 11,18 H 20",
            Self::Close => "M 18,6 L 6,18 M 6,6 L 18,18",
            Self::Refresh => "M 21,12 A 9,9 0 1,1 18.36,5.64 L 21,8 M 21,3 V 8 H 16",
            Self::PointerHand => "M 22,14 A 8,8 0 0,1 6,14 M 18,11 V 6 A 2,2 0 0,0 14,6 M 14,10 V 4 A 2,2 0 0,0 10,4 V 10 M 10,9.5 V 4 A 2,2 0 0,0 6,4 V 14 M 18,11 A 2,2 0 1,1 22,11 V 14",
            Self::ClipboardPaste => "M 9,2 H 15 A 1,1 0 0,1 16,3 V 5 A 1,1 0 0,1 15,6 H 9 A 1,1 0 0,1 8,5 V 3 A 1,1 0 0,1 9,2 Z M 16,4 H 18 A 2,2 0 0,1 20,6 V 20 A 2,2 0 0,1 18,22 H 6 A 2,2 0 0,1 4,20 V 6 A 2,2 0 0,1 6,4 H 8 M 9,12 H 15 M 9,16 H 13",
            Self::Keyboard => "M 4,6 H 20 A 2,2 0 0,1 22,8 V 16 A 2,2 0 0,1 20,18 H 4 A 2,2 0 0,1 2,16 V 8 A 2,2 0 0,1 4,6 Z M 6,10 H 6.01 M 10,10 H 10.01 M 14,10 H 14.01 M 18,10 H 18.01 M 8,14 H 16",
            Self::PanelLeft => "M 5,3 H 19 A 2,2 0 0,1 21,5 V 19 A 2,2 0 0,1 19,21 H 5 A 2,2 0 0,1 3,19 V 5 A 2,2 0 0,1 5,3 Z M 9,3 V 21",
            Self::PanelRight => "M 5,3 H 19 A 2,2 0 0,1 21,5 V 19 A 2,2 0 0,1 19,21 H 5 A 2,2 0 0,1 3,19 V 5 A 2,2 0 0,1 5,3 Z M 15,3 V 21",
            Self::ListFilter => "M 3,6 H 21 M 7,12 H 17 M 10,18 H 14",
            Self::BranchSplit => "M 3,12 H 9.5 L 14.5,7 H 20 M 17,4 L 20,7 L 17,10 M 9.5,12 L 14.5,17 H 20 M 17,14 L 20,17 L 17,20",
            Self::Laptop => "M 4,6 A 2,2 0 0,1 6,4 H 18 A 2,2 0 0,1 20,6 V 16 H 4 Z M 2,19 H 22",
            Self::BellOff => "M 8.7,3 A 6,6 0 0,1 18,8 C 18,11.09 18.83,13.06 19.65,14.23 M 17,17 H 4 C 5.5,15.5 6,13.5 6,8 A 6,6 0 0,1 6.3,6.1 M 10.3,21 A 1.94,1.94 0 0,0 13.7,21 M 2,2 L 22,22",
            Self::User => "M 20,21 V 19 A 4,4 0 0,0 16,15 H 8 A 4,4 0 0,0 4,19 V 21 M 8,7 a 4,4 0 1,0 8,0 a 4,4 0 1,0 -8,0",
            Self::Sliders => "M 4,7 H 10 M 14,7 H 20 M 10,7 a 2,2 0 1,0 4,0 a 2,2 0 1,0 -4,0 M 4,17 H 12 M 16,17 H 20 M 12,17 a 2,2 0 1,0 4,0 a 2,2 0 1,0 -4,0",
            Self::Key => "M 2.5,15.5 a 5,5 0 1,0 10,0 a 5,5 0 1,0 -10,0 M 11.04,11.96 L 20.5,2.5 M 15.5,7.5 L 18.2,10.2 M 18.2,4.8 L 20.9,7.5",
            Self::SwitchHorizontal => "M 16,3 L 20,7 L 16,11 M 20,7 H 4 M 8,21 L 4,17 L 8,13 M 4,17 H 20",
            Self::LogIn => "M 15,3 H 19 A 2,2 0 0,1 21,5 V 19 A 2,2 0 0,1 19,21 H 15 M 10,17 L 15,12 L 10,7 M 15,12 H 3",
        }
    }
}

/// Creates a crisp HiDPI cached-texture icon widget using the exact Milo vector path.
pub fn icon_widget(
    icon: MiloIcon,
    size: i32,
    color_hex: Option<&str>,
    line_width: f64,
) -> MiloCachedPaint {
    let fixed_rgba = color_hex.map(|hex| {
        let (r, g, b, a) = parse_hex_rgba_f64(hex);
        quantize_rgba(r, g, b, a)
    });
    MiloCachedPaint::new(
        size,
        Box::new(move |w, side, scale| {
            let rgba = fixed_rgba.unwrap_or_else(|| {
                let c = w.color();
                quantize_rgba(
                    c.red() as f64,
                    c.green() as f64,
                    c.blue() as f64,
                    c.alpha() as f64,
                )
            });
            cached_icon_texture(icon, rgba, side, scale, line_width)
        }),
    )
}

#[derive(Clone, Copy, PartialEq, Eq, Hash)]
enum ProviderLogoKind {
    Claude,
    ChatGpt,
    Antigravity,
    DeepSeek,
    Ollama,
    OpenCode,
    Custom,
}

fn draw_provider_logo(cr: &cairo::Context, kind: ProviderLogoKind, side: f64, fg_rgba: (f64, f64, f64, f64)) {
    let _ = cr.save();
    match kind {
        ProviderLogoKind::Claude => {
            let scale = side / 24.0;
            cr.scale(scale, scale);
            let (r, g, b, a) = parse_hex_rgba_f64("#D97757");
            cr.set_source_rgba(r, g, b, a);
            apply_svg_path(
                cr,
                "m4.7144 15.9555 4.7174-2.6471.079-.2307-.079-.1275h-.2307l-.7893-.0486-2.6956-.0729-2.3375-.0971-2.2646-.1214-.5707-.1215-.5343-.7042.0546-.3522.4797-.3218.686.0608 1.5179.1032 2.2767.1578 1.6514.0972 2.4468.255h.3886l.0546-.1579-.1336-.0971-.1032-.0972L6.973 9.8356l-2.55-1.6879-1.3356-.9714-.7225-.4918-.3643-.4614-.1578-1.0078.6557-.7225.8803.0607.2246.0607.8925.686 1.9064 1.4754 2.4893 1.8336.3643.3035.1457-.1032.0182-.0728-.164-.2733-1.3539-2.4467-1.445-2.4893-.6435-1.032-.17-.6194c-.0607-.255-.1032-.4674-.1032-.7285L6.287.1335 6.6997 0l.9957.1336.419.3642.6192 1.4147 1.0018 2.2282 1.5543 3.0296.4553.8985.2429.8318.091.255h.1579v-.1457l.1275-1.706.2368-2.0947.2307-2.6957.0789-.7589.3764-.9107.7468-.4918.5828.2793.4797.686-.0668.4433-.2853 1.8517-.5586 2.9021-.3643 1.9429h.2125l.2429-.2429.9835-1.3053 1.6514-2.0643.7286-.8196.85-.9046.5464-.4311h1.0321l.759 1.1293-.34 1.1657-1.0625 1.3478-.8804 1.1414-1.2628 1.7-.7893 1.36.0729.1093.1882-.0183 2.8535-.607 1.5421-.2794 1.8396-.3157.8318.3886.091.3946-.3278.8075-1.967.4857-2.3072.4614-3.4364.8136-.0425.0304.0486.0607 1.5482.1457.6618.0364h1.621l3.0175.2247.7892.522.4736.6376-.079.4857-1.2142.6193-1.6393-.3886-3.825-.9107-1.3113-.3279h-.1822v.1093l1.0929 1.0686 2.0035 1.8092 2.5075 2.3314.1275.5768-.3218.4554-.34-.0486-2.2039-1.6575-.85-.7468-1.9246-1.621h-.1275v.17l.4432.6496 2.3436 3.5214.1214 1.0807-.17.3521-.6071.2125-.6679-.1214-1.3721-1.9246L14.38 17.959l-1.1414-1.9428-.1397.079-.674 7.2552-.3156.3703-.7286.2793-.6071-.4614-.3218-.7468.3218-1.4753.3886-1.9246.3157-1.53.2853-1.9004.17-.6314-.0121-.0425-.1397.0182-1.4328 1.9672-2.1796 2.9446-1.7243 1.8456-.4128.164-.7164-.3704.0667-.6618.4008-.5889 2.386-3.0357 1.4389-1.882.929-1.0868-.0062-.1579h-.0546l-6.3385 4.3813Z",
            );
            let _ = cr.fill();
        }
        ProviderLogoKind::ChatGpt => {
            let scale = side / 24.0;
            cr.scale(scale, scale);
            cr.set_source_rgba(fg_rgba.0, fg_rgba.1, fg_rgba.2, fg_rgba.3);
            apply_svg_path(
                cr,
                "M22.2819 9.8211a5.9847 5.9847 0 0 0-.5157-4.9108 6.0462 6.0462 0 0 0-6.5098-2.9A6.0651 6.0651 0 0 0 4.9807 4.1818a5.9847 5.9847 0 0 0-3.9977 2.9 6.0462 6.0462 0 0 0 .7427 7.0966 5.98 5.98 0 0 0 .511 4.9107 6.051 6.051 0 0 0 6.5146 2.9001A5.9847 5.9847 0 0 0 13.2599 24a6.0557 6.0557 0 0 0 5.7718-4.2058 5.9894 5.9894 0 0 0 3.9977-2.9001 6.0557 6.0557 0 0 0-.7475-7.0729zm-9.022 12.6081a4.4755 4.4755 0 0 1-2.8764-1.0408l.1419-.0804 4.7783-2.7582a.7948.7948 0 0 0 .3927-.6813v-6.7369l2.02 1.1686a.071.071 0 0 1 .038.052v5.5826a4.504 4.504 0 0 1-4.4945 4.4944zm-9.6607-4.1254a4.4708 4.4708 0 0 1-.5346-3.0137l.142.0852 4.783 2.7582a.7712.7712 0 0 0 .7806 0l5.8428-3.3685v2.3324a.0804.0804 0 0 1-.0332.0615L9.74 19.9502a4.4992 4.4992 0 0 1-6.1408-1.6464zM2.3408 7.8956a4.485 4.485 0 0 1 2.3655-1.9728V11.6a.7664.7664 0 0 0 .3879.6765l5.8144 3.3543-2.0201 1.1685a.0757.0757 0 0 1-.071 0l-4.8303-2.7865A4.504 4.504 0 0 1 2.3408 7.872zm16.5963 3.8558L13.1038 8.364 15.1192 7.2a.0757.0757 0 0 1 .071 0l4.8303 2.7913a4.4944 4.4944 0 0 1-.6765 8.1042v-5.6772a.79.79 0 0 0-.407-.667zm2.0107-3.0231l-.142-.0852-4.7735-2.7818a.7759.7759 0 0 0-.7854 0L9.409 9.2297V6.8974a.0662.0662 0 0 1 .0284-.0615l4.8303-2.7866a4.4992 4.4992 0 0 1 6.6802 4.66zM8.3065 12.863l-2.02-1.1638a.0804.0804 0 0 1-.038-.0567V6.0742a4.4992 4.4992 0 0 1 7.3757-3.4537l-.142.0805L8.704 5.459a.7948.7948 0 0 0-.3927.6813zm1.0976-2.3654l2.602-1.4998 2.6069 1.4998v2.9994l-2.5974 1.4997-2.6067-1.4997Z",
            );
            let _ = cr.fill();
        }
        ProviderLogoKind::Antigravity => {
            let scale = side / 17.8;
            cr.scale(scale, scale);
            cr.translate(1.1, 1.6);
            // 4-color brand gradient (green -> blue -> red -> yellow, bottom-left to top-right)
            let grad = cairo::LinearGradient::new(0.0, 14.5, 15.6, 0.0);
            let (r1, g1, b1, _) = parse_hex_rgba_f64("#34A853");
            let (r2, g2, b2, _) = parse_hex_rgba_f64("#4285F4");
            let (r3, g3, b3, _) = parse_hex_rgba_f64("#EA4335");
            let (r4, g4, b4, _) = parse_hex_rgba_f64("#FBBC05");
            grad.add_color_stop_rgb(0.0, r1, g1, b1);
            grad.add_color_stop_rgb(0.36, r2, g2, b2);
            grad.add_color_stop_rgb(0.72, r3, g3, b3);
            grad.add_color_stop_rgb(1.0, r4, g4, b4);
            let _ = cr.set_source(&grad);
            apply_svg_path(
                cr,
                "M14.0777 13.984C14.945 14.6345 16.2458 14.2008 15.0533 13.0084C11.476 9.53949 12.2349 0 7.79033 0C3.34579 0 4.10461 9.53949 0.527295 13.0084C-0.773543 14.3092 0.635692 14.6345 1.50293 13.984C4.86344 11.7076 4.64663 7.69664 7.79033 7.69664C10.934 7.69664 10.7172 11.7076 14.0777 13.984Z",
            );
            let _ = cr.fill();
        }
        ProviderLogoKind::DeepSeek => {
            let scale = side / 24.0;
            cr.scale(scale, scale);
            let (r, g, b, a) = parse_hex_rgba_f64("#4D6BFE");
            cr.set_source_rgba(r, g, b, a);
            cr.set_fill_rule(cairo::FillRule::EvenOdd);
            apply_svg_path(
                cr,
                "M23.748 4.482c-.254-.124-.364.113-.512.234-.051.039-.094.09-.137.136-.372.397-.806.657-1.373.626-.829-.046-1.537.214-2.163.848-.133-.782-.575-1.248-1.247-1.548-.352-.156-.708-.311-.955-.65-.172-.241-.219-.51-.305-.774-.055-.16-.11-.323-.293-.35-.2-.031-.278.136-.356.276-.313.572-.434 1.202-.422 1.84.027 1.436.633 2.58 1.838 3.393.137.093.172.187.129.323-.082.28-.18.552-.266.833-.055.179-.137.217-.329.14a5.526 5.526 0 0 1-1.736-1.18c-.857-.828-1.631-1.742-2.597-2.458a11.365 11.365 0 0 0-.689-.471c-.985-.957.13-1.743.388-1.836.27-.098.093-.432-.779-.428-.872.004-1.67.295-2.687.684a3.055 3.055 0 0 1-.465.137 9.597 9.597 0 0 0-2.883-.102c-1.885.21-3.39 1.102-4.497 2.623C.082 8.606-.231 10.684.152 12.85c.403 2.284 1.569 4.175 3.36 5.653 1.858 1.533 3.997 2.284 6.438 2.14 1.482-.085 3.133-.284 4.994-1.86.47.234.962.327 1.78.397.63.059 1.236-.03 1.705-.128.735-.156.684-.837.419-.961-2.155-1.004-1.682-.595-2.113-.926 1.096-1.296 2.746-2.642 3.392-7.003.05-.347.007-.565 0-.845-.004-.17.035-.237.23-.256a4.173 4.173 0 0 0 1.545-.475c1.396-.763 1.96-2.015 2.093-3.517.02-.23-.004-.467-.247-.588zM11.581 18c-2.089-1.642-3.102-2.183-3.52-2.16-.392.024-.321.471-.235.763.09.288.207.486.371.739.114.167.192.416-.113.603-.673.416-1.842-.14-1.897-.167-1.361-.802-2.5-1.86-3.301-3.307-.774-1.393-1.224-2.887-1.298-4.482-.02-.386.093-.522.477-.592a4.696 4.696 0 0 1 1.529-.039c2.132.312 3.946 1.265 5.468 2.774.868.86 1.525 1.887 2.202 2.891.72 1.066 1.494 2.082 2.48 2.914.348.292.625.514.891.677-.802.09-2.14.11-3.054-.614zm1-6.44a.306.306 0 0 1 .415-.287.302.302 0 0 1 .2.288.306.306 0 0 1-.31.307.303.303 0 0 1-.304-.308zm3.11 1.596c-.2.081-.399.151-.59.16a1.245 1.245 0 0 1-.798-.254c-.274-.23-.47-.358-.552-.758a1.73 1.73 0 0 1 .016-.588c.07-.327-.008-.537-.239-.727-.187-.156-.426-.199-.688-.199a.559.559 0 0 1-.254-.078.253.253 0 0 1-.167-.373.252.252 0 0 1 .247-.145c.422.02.793.18 1.077.416.27.227.424.512.355.879-.043.23.031.39.215.543.164.137.36.196.567.195.27-.004.53-.086.778-.204a.255.255 0 0 1 .324.11.253.253 0 0 1-.09.336z",
            );
            let _ = cr.fill();
        }
        ProviderLogoKind::Ollama => {
            let scale = side / 24.0;
            cr.scale(scale, scale);
            cr.set_source_rgba(fg_rgba.0, fg_rgba.1, fg_rgba.2, fg_rgba.3);
            apply_svg_path(
                cr,
                "M12 2.2c-2.6 0-4.6 1.5-5.4 3.8C5.3 4.4 4.1 3.3 3.2 3.3c-1.1 0-1.6 1.4-1.3 3.2.2 1.2.8 2.4 1.6 3.3-.6 1.2-.9 2.5-.9 4 0 4.5 3.9 8 9.4 8s9.4-3.5 9.4-8c0-1.5-.3-2.8-.9-4 .8-.9 1.4-2.1 1.6-3.3.3-1.8-.2-3.2-1.3-3.2-.9 0-2.1 1.1-3.4 2.7-.8-2.3-2.8-3.8-5.4-3.8zm-3.1 9.5a1.3 1.3 0 1 1 0 2.6 1.3 1.3 0 0 1 0-2.6zm6.2 0a1.3 1.3 0 1 1 0 2.6 1.3 1.3 0 0 1 0-2.6zm-3.1 2.9c1.2 0 2.1.7 2.1 1.5s-.9 1.4-2.1 1.4-2.1-.6-2.1-1.4.9-1.5 2.1-1.5z",
            );
            let _ = cr.fill();
        }
        ProviderLogoKind::OpenCode => {
            let scale = side / 24.0;
            cr.scale(scale, scale);
            cr.set_source_rgba(fg_rgba.0, fg_rgba.1, fg_rgba.2, fg_rgba.3);
            cr.set_fill_rule(cairo::FillRule::EvenOdd);
            cr.rectangle(3.0, 3.0, 18.0, 18.0);
            cr.rectangle(6.5, 6.5, 11.0, 11.0);
            cr.rectangle(9.2, 9.2, 5.6, 5.6);
            let _ = cr.fill();
        }
        ProviderLogoKind::Custom => {
            let scale = side / 24.0;
            cr.scale(scale, scale);
            cr.set_source_rgba(fg_rgba.0, fg_rgba.1, fg_rgba.2, fg_rgba.3);
            apply_svg_path(
                cr,
                "M12 2L4.5 6.3v11.4L12 22l7.5-4.3V6.3L12 2zm0 2.3l5.3 3.1v6.2L12 16.7l-5.3-3.1V7.4L12 4.3zm0 2.7L8.8 8.9v3.8L12 14.6l3.2-1.9V8.9L12 7z",
            );
            let _ = cr.fill();
        }
    }
    let _ = cr.restore();
}

/// Renders a crisp Provider brand icon (Claude / ChatGPT / Antigravity / DeepSeek / Ollama / OpenCode / Custom).
pub fn provider_icon_widget(provider: &str, size: i32) -> MiloCachedPaint {
    let p = provider.to_lowercase();
    let kind = if p.contains("claude") {
        ProviderLogoKind::Claude
    } else if p.contains("chatgpt") || p.contains("openai") || p.contains("codex") {
        ProviderLogoKind::ChatGpt
    } else if p.contains("antigravity") || p.contains("gemini") {
        ProviderLogoKind::Antigravity
    } else if p.contains("deepseek") {
        ProviderLogoKind::DeepSeek
    } else if p.contains("ollama") {
        ProviderLogoKind::Ollama
    } else if p.contains("opencode") {
        ProviderLogoKind::OpenCode
    } else if p.contains("custom") || p.contains("自定义") {
        ProviderLogoKind::Custom
    } else {
        return icon_widget(MiloIcon::Sparkle, size, None, 1.8);
    };

    MiloCachedPaint::new(
        size,
        Box::new(move |w, side, scale| {
            let c = w.color();
            let rgba = quantize_rgba(
                c.red() as f64,
                c.green() as f64,
                c.blue() as f64,
                c.alpha() as f64,
            );
            cached_provider_texture(kind, rgba, side, scale)
        }),
    )
}

/// Renders the Milo context/quota circular ring gauge in Cairo.
pub fn ring_gauge_widget(fraction: f64, size: i32, color_hex: &str, track_rgba: (f64, f64, f64, f64)) -> DrawingArea {
    let area = DrawingArea::new();
    area.set_content_width(size);
    area.set_content_height(size);
    area.set_valign(gtk4::Align::Center);
    area.set_halign(gtk4::Align::Center);
    let col = color_hex.to_string();
    let frac = fraction.clamp(0.0, 1.0);
    area.set_draw_func(move |_w, cr, width, height| {
        let side = (width.min(height) as f64).max(1.0);
        let cx = width as f64 * 0.5;
        let cy = height as f64 * 0.5;
        let lw = (side * 0.13).clamp(1.8, 3.0);
        let radius = (side - lw) * 0.5 - 1.0;

        cr.set_line_width(lw);
        cr.set_line_cap(cairo::LineCap::Round);
        cr.set_source_rgba(track_rgba.0, track_rgba.1, track_rgba.2, track_rgba.3);
        cr.arc(cx, cy, radius, 0.0, 2.0 * PI);
        let _ = cr.stroke();

        if frac > 0.0 {
            let sweep = frac.max(0.06) * 2.0 * PI;
            let (r, g, b, a) = parse_hex_rgba_f64(&col);
            cr.set_source_rgba(r, g, b, a);
            cr.arc(cx, cy, radius, -PI * 0.5, -PI * 0.5 + sweep);
            let _ = cr.stroke();
        }
    });
    area
}

/// Renders a crisp pixel-snapped QR code in Cairo for mobile pairing (4-module quiet zone, zero AA bleed).
pub fn qr_code_widget(data: &str, size: i32) -> DrawingArea {
    let area = DrawingArea::new();
    area.set_content_width(size);
    area.set_content_height(size);
    let encoded = QrCode::new(data.as_bytes()).ok();
    area.set_draw_func(move |_w, cr, width, height| {
        let side = (width.min(height) as f64).max(1.0);
        let ox = ((width as f64 - side) * 0.5).floor();
        let oy = ((height as f64 - side) * 0.5).floor();

        // Crisp white porcelain card with subtle border so it remains clearly framed on light themes
        rounded_rect_path(cr, ox + 0.5, oy + 0.5, side - 1.0, side - 1.0, 12.0);
        cr.set_source_rgb(1.0, 1.0, 1.0);
        let _ = cr.fill_preserve();
        cr.set_source_rgba(0.0, 0.0, 0.0, 0.08);
        cr.set_line_width(1.0);
        let _ = cr.stroke();

        if let Some(ref qr) = encoded {
            let qr_w = qr.width() as f64;
            let quiet = 4.0_f64;
            let total_modules = qr_w + quiet * 2.0;
            let cell = (side / total_modules).floor().max(1.0);
            let drawn = qr_w * cell;
            let start_x = ox + ((side - drawn) * 0.5).floor();
            let start_y = oy + ((side - drawn) * 0.5).floor();

            let _ = cr.save();
            cr.set_antialias(cairo::Antialias::None);
            cr.set_source_rgb(0.07, 0.075, 0.10);
            for y in 0..qr.width() {
                for x in 0..qr.width() {
                    if qr[(x, y)] == qrcode::Color::Dark {
                        let rx = start_x + (x as f64) * cell;
                        let ry = start_y + (y as f64) * cell;
                        cr.rectangle(rx, ry, cell, cell);
                    }
                }
            }
            let _ = cr.fill();
            let _ = cr.restore();
        } else {
            // Clean fallback placeholder when payload exceeds QR capacity or fails encoding
            let inset = side * 0.22;
            cr.set_source_rgba(0.45, 0.45, 0.50, 0.45);
            cr.set_line_width(2.0);
            cr.set_line_cap(cairo::LineCap::Round);
            cr.move_to(ox + inset, oy + inset);
            cr.line_to(ox + side - inset, oy + side - inset);
            cr.move_to(ox + side - inset, oy + inset);
            cr.line_to(ox + inset, oy + side - inset);
            let _ = cr.stroke();
        }
    });
    area
}

/// Renders the signature Milo Grokbot squircle brand emblem (1:1 port of MiloAppIcon.swift),
/// supporting both Porcelain Light and Obsidian Dark modes.
pub fn draw_milo_brand_mark(cr: &cairo::Context, size: f64, include_squircle_bg: bool, is_dark: bool) {
    let _ = cr.save();
    if include_squircle_bg {
        let inset = size * 0.06;
        let sq = size - inset * 2.0;
        let corner = sq * 0.225;
        rounded_rect_path(cr, inset, inset, sq, sq, corner);
        let grad = cairo::LinearGradient::new(inset, inset, inset, inset + sq);
        if is_dark {
            grad.add_color_stop_rgb(0.0, 0x22 as f64 / 255.0, 0x24 as f64 / 255.0, 0x2E as f64 / 255.0);
            grad.add_color_stop_rgb(1.0, 0x11 as f64 / 255.0, 0x12 as f64 / 255.0, 0x18 as f64 / 255.0);
        } else {
            grad.add_color_stop_rgb(0.0, 0.985, 0.988, 0.996);
            grad.add_color_stop_rgb(1.0, 0.935, 0.942, 0.965);
        }
        let _ = cr.set_source(&grad);
        let _ = cr.fill_preserve();
        if is_dark {
            cr.set_source_rgba(1.0, 1.0, 1.0, 0.14);
        } else {
            cr.set_source_rgba(0.0, 0.0, 0.0, 0.09);
        }
        cr.set_line_width((size * 0.01).max(1.0));
        let _ = cr.stroke();
    }

    let (box_x, box_y, box_w) = if include_squircle_bg {
        (size * 0.06, size * 0.06, size * 0.88)
    } else {
        (0.0, 0.0, size)
    };
    // Fill ~75.2% of the squircle width (and ~73.6% height), optically centered on the
    // Grokbot silhouette's visual centroid (x=50.0, y=50.875) matching MiloAppIcon.swift.
    let grp_scale = if include_squircle_bg {
        box_w * 0.94 / 100.0
    } else {
        box_w * 1.04 / 100.0
    };
    cr.translate(
        box_x + box_w * 0.5 - 50.0 * grp_scale,
        box_y + box_w * 0.5 - 50.875 * grp_scale,
    );
    cr.scale(grp_scale, grp_scale);

    // Draw Milo Owl/Grokbot silhouette
    let add_silhouette = |cr: &cairo::Context| {
        // Superellipse head
        let count = 48;
        let power = 2.0 / 2.35;
        for i in 0..=count {
            let theta = (i as f64) * 2.0 * PI / (count as f64);
            let x = theta.cos();
            let y = theta.sin();
            let sx = if x < 0.0 { -1.0 } else { 1.0 };
            let sy = if y < 0.0 { -1.0 } else { 1.0 };
            let px = 50.0 + 37.0 * sx * x.abs().powf(power);
            let py = 55.0 + 35.0 * sy * y.abs().powf(power);
            if i == 0 {
                cr.move_to(px, py);
            } else {
                cr.line_to(px, py);
            }
        }
        cr.close_path();

        // Left pointed ear
        cr.move_to(18.0, 45.0);
        cr.curve_to(13.0, 37.0, 11.0, 23.0, 14.0, 14.0);
        cr.curve_to(15.0, 11.0, 17.0, 11.0, 19.0, 14.0);
        cr.curve_to(25.0, 22.0, 30.0, 21.0, 43.0, 27.0);
        cr.curve_to(36.0, 36.0, 25.0, 42.0, 18.0, 45.0);
        cr.close_path();

        // Right pointed ear
        cr.move_to(82.0, 45.0);
        cr.curve_to(75.0, 42.0, 64.0, 36.0, 57.0, 27.0);
        cr.curve_to(70.0, 21.0, 75.0, 22.0, 81.0, 14.0);
        cr.curve_to(83.0, 11.0, 85.0, 11.0, 86.0, 14.0);
        cr.curve_to(89.0, 23.0, 87.0, 37.0, 82.0, 45.0);
        cr.close_path();
    };

    let body_grad = cairo::RadialGradient::new(36.0, 28.0, 0.0, 36.0, 28.0, 64.0);
    if is_dark {
        body_grad.add_color_stop_rgb(0.0, 1.0, 1.0, 1.0);
        body_grad.add_color_stop_rgb(0.62, 0xED as f64 / 255.0, 0xEF as f64 / 255.0, 0xF5 as f64 / 255.0);
        body_grad.add_color_stop_rgb(1.0, 0xCB as f64 / 255.0, 0xD0 as f64 / 255.0, 0xDC as f64 / 255.0);
    } else {
        body_grad.add_color_stop_rgb(0.0, 0x3B as f64 / 255.0, 0x3D as f64 / 255.0, 0x45 as f64 / 255.0);
        body_grad.add_color_stop_rgb(0.62, 0x17 as f64 / 255.0, 0x19 as f64 / 255.0, 0x22 as f64 / 255.0);
        body_grad.add_color_stop_rgb(1.0, 0x14 as f64 / 255.0, 0x16 as f64 / 255.0, 0x1F as f64 / 255.0);
    }
    let _ = cr.set_source(&body_grad);

    add_silhouette(cr);
    let _ = cr.fill();

    // Cheek/wing tufts rotated ±17° (keep parent body_grad matrix seamless!)
    for (cx, cy, deg) in [(20.0_f64, 65.0_f64, -17.0_f64), (80.0, 65.0, 17.0)] {
        let _ = cr.save();
        cr.translate(cx, cy);
        cr.rotate(deg * PI / 180.0);
        rounded_rect_path(cr, -10.0, -13.3, 20.0, 26.6, 9.8);
        let _ = cr.fill();
        let _ = cr.restore();
    }

    // Twin upright capsule eyes (white on obsidian in Light mode, obsidian on porcelain in Dark mode)
    if is_dark {
        cr.set_source_rgb(0x15 as f64 / 255.0, 0x17 as f64 / 255.0, 0x1E as f64 / 255.0);
    } else {
        cr.set_source_rgb(1.0, 1.0, 1.0);
    }
    rounded_rect_path(cr, 36.95, 40.75, 7.60, 18.50, 3.80);
    let _ = cr.fill();
    rounded_rect_path(cr, 55.45, 40.75, 7.60, 18.50, 3.80);
    let _ = cr.fill();

    let _ = cr.restore();
}

pub fn brand_emblem_widget(size: i32, is_dark: bool) -> MiloCachedPaint {
    MiloCachedPaint::new(
        size,
        Box::new(move |_w, side, scale| cached_brand_emblem_texture(side, scale, is_dark)),
    )
}

/// Exports the Milo Grokbot app icon as a crisp PNG directly using Cairo + png crate.
pub fn export_app_icon_png(path: &Path, size: i32, is_dark: bool) -> Result<(), String> {
    let mut surface = cairo::ImageSurface::create(cairo::Format::ARgb32, size, size)
        .map_err(|e| format!("cairo surface: {e}"))?;
    {
        let cr = cairo::Context::new(&surface).map_err(|e| format!("cairo ctx: {e}"))?;
        cr.set_operator(cairo::Operator::Clear);
        let _ = cr.paint();
        cr.set_operator(cairo::Operator::Over);
        draw_milo_brand_mark(&cr, size as f64, true, is_dark);
    }
    surface.flush();
    let stride = surface.stride() as usize;
    let data = surface.data().map_err(|e| format!("surface data: {e}"))?;
    let mut rgba = vec![0u8; (size * size * 4) as usize];
    for y in 0..(size as usize) {
        for x in 0..(size as usize) {
            let src = y * stride + x * 4;
            let dst = (y * (size as usize) + x) * 4;
            // Cairo ARgb32 on little-endian is BGRA premultiplied
            let b = data[src];
            let g = data[src + 1];
            let r = data[src + 2];
            let a = data[src + 3];
            if a == 0 {
                rgba[dst..dst + 4].copy_from_slice(&[0, 0, 0, 0]);
            } else if a == 255 {
                rgba[dst] = r;
                rgba[dst + 1] = g;
                rgba[dst + 2] = b;
                rgba[dst + 3] = 255;
            } else {
                let af = a as f64 / 255.0;
                rgba[dst] = ((r as f64 / af).min(255.0)) as u8;
                rgba[dst + 1] = ((g as f64 / af).min(255.0)) as u8;
                rgba[dst + 2] = ((b as f64 / af).min(255.0)) as u8;
                rgba[dst + 3] = a;
            }
        }
    }
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let file = File::create(path).map_err(|e| format!("create png: {e}"))?;
    let w = BufWriter::new(file);
    let mut encoder = png::Encoder::new(w, size as u32, size as u32);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    let mut writer = encoder
        .write_header()
        .map_err(|e| format!("png header: {e}"))?;
    writer
        .write_image_data(&rgba)
        .map_err(|e| format!("png write: {e}"))?;
    Ok(())
}

pub fn rounded_rect_path(cr: &cairo::Context, x: f64, y: f64, w: f64, h: f64, r: f64) {
    let r = r.min(w * 0.5).min(h * 0.5).max(0.0);
    cr.new_sub_path();
    cr.arc(x + w - r, y + r, r, -PI * 0.5, 0.0);
    cr.arc(x + w - r, y + h - r, r, 0.0, PI * 0.5);
    cr.arc(x + r, y + h - r, r, PI * 0.5, PI);
    cr.arc(x + r, y + r, r, PI, 1.5 * PI);
    cr.close_path();
}

// ============================================================================
// Lightweight Complete SVG Path Parser (M, L, H, V, C, S, Q, A, Z + lowercase)
// ============================================================================

struct SvgScanner<'a> {
    bytes: &'a [u8],
    pos: usize,
}

impl<'a> SvgScanner<'a> {
    fn new(s: &'a str) -> Self {
        Self {
            bytes: s.as_bytes(),
            pos: 0,
        }
    }

    fn skip_ws_comma(&mut self) {
        while self.pos < self.bytes.len() {
            let b = self.bytes[self.pos];
            if b.is_ascii_whitespace() || b == b',' {
                self.pos += 1;
            } else {
                break;
            }
        }
    }

    fn peek_cmd(&mut self) -> Option<char> {
        self.skip_ws_comma();
        if self.pos < self.bytes.len() && self.bytes[self.pos].is_ascii_alphabetic() {
            Some(self.bytes[self.pos] as char)
        } else {
            None
        }
    }

    fn next_cmd(&mut self) -> Option<char> {
        let c = self.peek_cmd()?;
        self.pos += 1;
        Some(c)
    }

    fn has_number(&mut self) -> bool {
        self.skip_ws_comma();
        if self.pos >= self.bytes.len() {
            return false;
        }
        let b = self.bytes[self.pos];
        b.is_ascii_digit() || b == b'-' || b == b'+' || b == b'.'
    }

    fn next_num(&mut self) -> Option<f64> {
        self.skip_ws_comma();
        if self.pos >= self.bytes.len() {
            return None;
        }
        let start = self.pos;
        if self.bytes[self.pos] == b'-' || self.bytes[self.pos] == b'+' {
            self.pos += 1;
        }
        let mut seen_dot = false;
        while self.pos < self.bytes.len() {
            let b = self.bytes[self.pos];
            if b.is_ascii_digit() {
                self.pos += 1;
            } else if b == b'.' && !seen_dot {
                seen_dot = true;
                self.pos += 1;
            } else {
                break;
            }
        }
        if self.pos < self.bytes.len()
            && (self.bytes[self.pos] == b'e' || self.bytes[self.pos] == b'E')
        {
            self.pos += 1;
            if self.pos < self.bytes.len()
                && (self.bytes[self.pos] == b'-' || self.bytes[self.pos] == b'+')
            {
                self.pos += 1;
            }
            while self.pos < self.bytes.len() && self.bytes[self.pos].is_ascii_digit() {
                self.pos += 1;
            }
        }
        if self.pos == start {
            return None;
        }
        std::str::from_utf8(&self.bytes[start..self.pos])
            .ok()?
            .parse::<f64>()
            .ok()
    }

    fn next_flag(&mut self) -> Option<bool> {
        self.skip_ws_comma();
        if self.pos >= self.bytes.len() {
            return None;
        }
        let b = self.bytes[self.pos];
        if b == b'0' || b == b'1' {
            self.pos += 1;
            Some(b == b'1')
        } else {
            None
        }
    }
}

pub fn apply_svg_path(cr: &cairo::Context, d: &str) {
    let mut sc = SvgScanner::new(d);
    let mut cx = 0.0_f64;
    let mut cy = 0.0_f64;
    let mut sx = 0.0_f64;
    let mut sy = 0.0_f64;
    let mut last_ctrl: Option<(f64, f64)> = None;

    while let Some(cmd) = sc.next_cmd() {
        let rel = cmd.is_ascii_lowercase();
        match cmd.to_ascii_uppercase() {
            'M' => {
                let mut first = true;
                while sc.has_number() {
                    let (Some(x), Some(y)) = (sc.next_num(), sc.next_num()) else {
                        break;
                    };
                    let (nx, ny) = if rel { (cx + x, cy + y) } else { (x, y) };
                    if first {
                        cr.move_to(nx, ny);
                        sx = nx;
                        sy = ny;
                        first = false;
                    } else {
                        cr.line_to(nx, ny);
                    }
                    cx = nx;
                    cy = ny;
                    last_ctrl = None;
                }
            }
            'L' => {
                while sc.has_number() {
                    let (Some(x), Some(y)) = (sc.next_num(), sc.next_num()) else {
                        break;
                    };
                    let (nx, ny) = if rel { (cx + x, cy + y) } else { (x, y) };
                    cr.line_to(nx, ny);
                    cx = nx;
                    cy = ny;
                    last_ctrl = None;
                }
            }
            'H' => {
                while sc.has_number() {
                    let Some(x) = sc.next_num() else { break };
                    let nx = if rel { cx + x } else { x };
                    cr.line_to(nx, cy);
                    cx = nx;
                    last_ctrl = None;
                }
            }
            'V' => {
                while sc.has_number() {
                    let Some(y) = sc.next_num() else { break };
                    let ny = if rel { cy + y } else { y };
                    cr.line_to(cx, ny);
                    cy = ny;
                    last_ctrl = None;
                }
            }
            'C' => {
                while sc.has_number() {
                    let (Some(x1), Some(y1), Some(x2), Some(y2), Some(x), Some(y)) = (
                        sc.next_num(),
                        sc.next_num(),
                        sc.next_num(),
                        sc.next_num(),
                        sc.next_num(),
                        sc.next_num(),
                    ) else {
                        break;
                    };
                    let (ax1, ay1, ax2, ay2, ax, ay) = if rel {
                        (cx + x1, cy + y1, cx + x2, cy + y2, cx + x, cy + y)
                    } else {
                        (x1, y1, x2, y2, x, y)
                    };
                    cr.curve_to(ax1, ay1, ax2, ay2, ax, ay);
                    last_ctrl = Some((ax2, ay2));
                    cx = ax;
                    cy = ay;
                }
            }
            'S' => {
                while sc.has_number() {
                    let (Some(x2), Some(y2), Some(x), Some(y)) =
                        (sc.next_num(), sc.next_num(), sc.next_num(), sc.next_num())
                    else {
                        break;
                    };
                    let (ax1, ay1) = if let Some((lx, ly)) = last_ctrl {
                        (2.0 * cx - lx, 2.0 * cy - ly)
                    } else {
                        (cx, cy)
                    };
                    let (ax2, ay2, ax, ay) = if rel {
                        (cx + x2, cy + y2, cx + x, cy + y)
                    } else {
                        (x2, y2, x, y)
                    };
                    cr.curve_to(ax1, ay1, ax2, ay2, ax, ay);
                    last_ctrl = Some((ax2, ay2));
                    cx = ax;
                    cy = ay;
                }
            }
            'Q' => {
                while sc.has_number() {
                    let (Some(qx), Some(qy), Some(x), Some(y)) =
                        (sc.next_num(), sc.next_num(), sc.next_num(), sc.next_num())
                    else {
                        break;
                    };
                    let (aqx, aqy, ax, ay) = if rel {
                        (cx + qx, cy + qy, cx + x, cy + y)
                    } else {
                        (qx, qy, x, y)
                    };
                    let c1x = cx + (2.0 / 3.0) * (aqx - cx);
                    let c1y = cy + (2.0 / 3.0) * (aqy - cy);
                    let c2x = ax + (2.0 / 3.0) * (aqx - ax);
                    let c2y = ay + (2.0 / 3.0) * (aqy - ay);
                    cr.curve_to(c1x, c1y, c2x, c2y, ax, ay);
                    last_ctrl = Some((aqx, aqy));
                    cx = ax;
                    cy = ay;
                }
            }
            'T' => {
                while sc.has_number() {
                    let (Some(x), Some(y)) = (sc.next_num(), sc.next_num()) else {
                        break;
                    };
                    let (aqx, aqy) = if let Some((lx, ly)) = last_ctrl {
                        (2.0 * cx - lx, 2.0 * cy - ly)
                    } else {
                        (cx, cy)
                    };
                    let (ax, ay) = if rel { (cx + x, cy + y) } else { (x, y) };
                    let c1x = cx + (2.0 / 3.0) * (aqx - cx);
                    let c1y = cy + (2.0 / 3.0) * (aqy - cy);
                    let c2x = ax + (2.0 / 3.0) * (aqx - ax);
                    let c2y = ay + (2.0 / 3.0) * (aqy - ay);
                    cr.curve_to(c1x, c1y, c2x, c2y, ax, ay);
                    last_ctrl = Some((aqx, aqy));
                    cx = ax;
                    cy = ay;
                }
            }
            'A' => {
                while sc.has_number() {
                    let (Some(rx), Some(ry), Some(rot), Some(large), Some(sweep), Some(x), Some(y)) = (
                        sc.next_num(),
                        sc.next_num(),
                        sc.next_num(),
                        sc.next_flag(),
                        sc.next_flag(),
                        sc.next_num(),
                        sc.next_num(),
                    ) else {
                        break;
                    };
                    let (nx, ny) = if rel { (cx + x, cy + y) } else { (x, y) };
                    svg_arc_to_cairo(cr, cx, cy, rx, ry, rot, large, sweep, nx, ny);
                    cx = nx;
                    cy = ny;
                    last_ctrl = None;
                }
            }
            'Z' => {
                cr.close_path();
                cx = sx;
                cy = sy;
                last_ctrl = None;
            }
            _ => {}
        }
    }
}

/// Converts an SVG elliptical arc (endpoint parameterization) into Cairo cubic Bézier segments.
#[allow(clippy::too_many_arguments)]
fn svg_arc_to_cairo(
    cr: &cairo::Context,
    x1: f64,
    y1: f64,
    mut rx: f64,
    mut ry: f64,
    phi_deg: f64,
    large_arc: bool,
    sweep: bool,
    x2: f64,
    y2: f64,
) {
    if (x1 - x2).abs() < 1e-9 && (y1 - y2).abs() < 1e-9 {
        return;
    }
    rx = rx.abs();
    ry = ry.abs();
    if rx < 1e-9 || ry < 1e-9 {
        cr.line_to(x2, y2);
        return;
    }

    let phi = phi_deg.to_radians();
    let cos_phi = phi.cos();
    let sin_phi = phi.sin();

    let dx2 = (x1 - x2) * 0.5;
    let dy2 = (y1 - y2) * 0.5;
    let x1p = cos_phi * dx2 + sin_phi * dy2;
    let y1p = -sin_phi * dx2 + cos_phi * dy2;

    let mut rx_sq = rx * rx;
    let mut ry_sq = ry * ry;
    let x1p_sq = x1p * x1p;
    let y1p_sq = y1p * y1p;

    let lambda = x1p_sq / rx_sq + y1p_sq / ry_sq;
    if lambda > 1.0 {
        let s = lambda.sqrt();
        rx *= s;
        ry *= s;
        rx_sq = rx * rx;
        ry_sq = ry * ry;
    }

    let sign = if large_arc == sweep { -1.0 } else { 1.0 };
    let num = (rx_sq * ry_sq - rx_sq * y1p_sq - ry_sq * x1p_sq).max(0.0);
    let den = (rx_sq * y1p_sq + ry_sq * x1p_sq).max(1e-12);
    let coef = sign * (num / den).sqrt();
    let cxp = coef * (rx * y1p / ry);
    let cyp = coef * (-ry * x1p / rx);

    let cx = cos_phi * cxp - sin_phi * cyp + (x1 + x2) * 0.5;
    let cy = sin_phi * cxp + cos_phi * cyp + (y1 + y2) * 0.5;

    let vec_angle = |ux: f64, uy: f64, vx: f64, vy: f64| -> f64 {
        let dot = ux * vx + uy * vy;
        let len = ((ux * ux + uy * uy) * (vx * vx + vy * vy)).sqrt().max(1e-12);
        let cos_a = (dot / len).clamp(-1.0, 1.0);
        let mut ang = cos_a.acos();
        if ux * vy - uy * vx < 0.0 {
            ang = -ang;
        }
        ang
    };

    let ux = (x1p - cxp) / rx;
    let uy = (y1p - cyp) / ry;
    let vx = (-x1p - cxp) / rx;
    let vy = (-y1p - cyp) / ry;

    let theta1 = vec_angle(1.0, 0.0, ux, uy);
    let mut dtheta = vec_angle(ux, uy, vx, vy);
    if !sweep && dtheta > 0.0 {
        dtheta -= 2.0 * PI;
    } else if sweep && dtheta < 0.0 {
        dtheta += 2.0 * PI;
    }

    let segs = ((dtheta.abs() / (PI * 0.5)).ceil() as usize).max(1);
    let delta = dtheta / segs as f64;
    let alpha = (4.0 / 3.0) * (delta * 0.25).tan();

    let map_pt = |px: f64, py: f64| -> (f64, f64) {
        (
            cx + cos_phi * (rx * px) - sin_phi * (ry * py),
            cy + sin_phi * (rx * px) + cos_phi * (ry * py),
        )
    };

    let mut t1 = theta1;
    for _ in 0..segs {
        let t2 = t1 + delta;
        let (cos1, sin1) = (t1.cos(), t1.sin());
        let (cos2, sin2) = (t2.cos(), t2.sin());
        let (c1x, c1y) = map_pt(cos1 - alpha * sin1, sin1 + alpha * cos1);
        let (c2x, c2y) = map_pt(cos2 + alpha * sin2, sin2 - alpha * cos2);
        let (ex, ey) = map_pt(cos2, sin2);
        cr.curve_to(c1x, c1y, c2x, c2y, ex, ey);
        t1 = t2;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_luma(surface: &mut cairo::ImageSurface, x: usize, y: usize) -> f64 {
        surface.flush();
        let stride = surface.stride() as usize;
        let data = surface.data().expect("surface data");
        let idx = y * stride + x * 4;
        let b = data[idx] as f64 / 255.0;
        let g = data[idx + 1] as f64 / 255.0;
        let r = data[idx + 2] as f64 / 255.0;
        0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    #[test]
    fn brand_mark_supports_light_and_dark_modes_with_enlarged_silhouette() {
        let size = 256;
        let mut light = cairo::ImageSurface::create(cairo::Format::ARgb32, size, size).unwrap();
        {
            let cr = cairo::Context::new(&light).unwrap();
            draw_milo_brand_mark(&cr, size as f64, true, false);
        }
        let mut dark = cairo::ImageSurface::create(cairo::Format::ARgb32, size, size).unwrap();
        {
            let cr = cairo::Context::new(&dark).unwrap();
            draw_milo_brand_mark(&cr, size as f64, true, true);
        }

        // Squircle background above head (128, 28): bright porcelain vs deep obsidian
        assert!(sample_luma(&mut light, 128, 28) > 0.90);
        assert!(sample_luma(&mut dark, 128, 28) < 0.18);

        // Lower center owl body (128, 173): obsidian vs porcelain
        assert!(sample_luma(&mut light, 128, 173) < 0.18);
        assert!(sample_luma(&mut dark, 128, 173) > 0.80);

        // Left eye center (108, 126): white on obsidian vs obsidian on porcelain
        assert!(sample_luma(&mut light, 108, 126) > 0.90);
        assert!(sample_luma(&mut dark, 108, 126) < 0.18);
    }

    #[test]
    fn provider_logos_render_deepseek_evenodd_and_new_brands() {
        let size = 96;
        // DeepSeek whale eye/belly uses EvenOdd cutouts over transparent canvas
        let mut ds = cairo::ImageSurface::create(cairo::Format::ARgb32, size, size).unwrap();
        {
            let cr = cairo::Context::new(&ds).unwrap();
            draw_provider_logo(&cr, ProviderLogoKind::DeepSeek, size as f64, (0.1, 0.1, 0.1, 1.0));
        }
        // Whale body near (x=36, y=40) should be colored (alpha > 0); inner belly cutout near (24, 52) is punched out
        ds.flush();
        let stride = ds.stride() as usize;
        let data = ds.data().unwrap();
        let alpha_at = |x: usize, y: usize| data[y * stride + x * 4 + 3];
        assert!(alpha_at(48, 48) > 200, "DeepSeek whale body should be filled");
        assert_eq!(alpha_at(24, 52), 0, "DeepSeek whale belly cutout should be transparent via EvenOdd");
        assert!(alpha_at(56, 48) < 32, "DeepSeek whale cheek/eye cutout should be transparent via EvenOdd");

        // Ollama, OpenCode, Custom should all render non-empty alpha without panic
        for kind in [
            ProviderLogoKind::Ollama,
            ProviderLogoKind::OpenCode,
            ProviderLogoKind::Custom,
            ProviderLogoKind::Antigravity,
        ] {
            let mut surf = cairo::ImageSurface::create(cairo::Format::ARgb32, size, size).unwrap();
            {
                let cr = cairo::Context::new(&surf).unwrap();
                draw_provider_logo(&cr, kind, size as f64, (0.1, 0.1, 0.1, 1.0));
            }
            surf.flush();
            let buf = surf.data().unwrap();
            let non_zero = buf.chunks_exact(4).filter(|px| px[3] > 128).count();
            assert!(non_zero > 200, "Provider logo should draw visible pixels");
        }
    }

    #[test]
    fn cached_icon_textures_hit_cache_and_scale_hidpi() {
        let t1 = cached_icon_texture(MiloIcon::Sparkle, (13, 13, 13, 255), 16, 1, 1.8)
            .expect("1x icon texture");
        let t1_again = cached_icon_texture(MiloIcon::Sparkle, (13, 13, 13, 255), 16, 1, 1.8)
            .expect("cached 1x icon texture");
        assert_eq!(t1.width(), 16);
        assert_eq!(t1.height(), 16);
        assert_eq!(t1, t1_again, "Repeat lookup must reuse identical GdkMemoryTexture instance");

        let t2 = cached_icon_texture(MiloIcon::Sparkle, (13, 13, 13, 255), 16, 2, 1.8)
            .expect("2x HiDPI icon texture");
        assert_eq!(t2.width(), 32);
        assert_eq!(t2.height(), 32);
        assert_ne!(t1, t2);

        // Verify bounded cache eviction
        let mut small = BoundedTexCache::new(2);
        let _ = small.get_or_insert_with(1u8, || render_to_memory_texture(8, 1, |_, _| {}));
        let _ = small.get_or_insert_with(2u8, || render_to_memory_texture(8, 1, |_, _| {}));
        let _ = small.get_or_insert_with(3u8, || render_to_memory_texture(8, 1, |_, _| {}));
        assert_eq!(small.len(), 2);
    }

    #[test]
    fn key_new_chat_and_zap_icons_render_unclipped_inside_24x24_canvas() {
        for icon in [MiloIcon::NewChat, MiloIcon::Key, MiloIcon::Zap] {
            let px = 48usize;
            let mut surf = cairo::ImageSurface::create(cairo::Format::ARgb32, px as i32, px as i32).unwrap();
            {
                let cr = cairo::Context::new(&surf).unwrap();
                let s = px as f64 / 24.0;
                cr.scale(s, s);
                cr.set_source_rgba(1.0, 1.0, 1.0, 1.0);
                cr.set_line_width(2.0);
                cr.set_line_cap(cairo::LineCap::Round);
                cr.set_line_join(cairo::LineJoin::Round);
                apply_svg_path(&cr, icon.svg_path());
                let _ = cr.stroke();
            }
            surf.flush();
            let stride = surf.stride() as usize;
            let data = surf.data().unwrap();
            let alpha_at = |x: usize, y: usize| data[y * stride + x * 4 + 3];
            let mut visible_pixels = 0usize;
            for y in 0..px {
                for x in 0..px {
                    let a = alpha_at(x, y);
                    if a > 64 {
                        visible_pixels += 1;
                    }
                    if x == 0 || y == 0 || x == px - 1 || y == px - 1 {
                        assert_eq!(a, 0, "{icon:?} must not clip against outer canvas boundary at ({x}, {y})");
                    }
                }
            }
            assert!(visible_pixels > 80, "{icon:?} must render crisp non-empty stroke geometry");
        }
    }
}
