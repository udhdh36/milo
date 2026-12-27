pub mod bot;
pub mod chat;
pub mod inspector;
pub mod modals;
pub mod panel;
pub mod projects_tasks;
pub mod rail;
pub mod settings_modal;
pub mod sidebar;

use crate::avatars::bot_avatar_widget;
use crate::crypto::PairingOffer;
use crate::daemon::{ConnectionConfig, DaemonClient, DaemonEvent};
use crate::i18n::{self, is_english, t};
use crate::icons::{icon_widget, MiloIcon};
use crate::models::*;
use crate::state::{flush_private_file_writes, AppState, BotMarkReadRequest, DirtyFlags};
use crate::theme::MiloPalette;
use gtk4::gdk;
use gtk4::gio;
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Allocation, Application, ApplicationWindow, AspectFrame, Box as GtkBox, Button,
    ContentFit, CssProvider, EventControllerKey, FileDialog, FileLauncher, HeaderBar, Label,
    LayoutManager, Orientation, Overlay, Picture, ProgressBar, Revealer, RevealerTransitionType,
    ScrolledWindow, SizeRequestMode, Stack, StackTransitionType, TextView, UriLauncher, Video,
    Widget, Window, WrapMode,
};
use serde_json::json;
use std::cell::RefCell;
use std::collections::{HashMap, HashSet, VecDeque};
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc};
use std::time::{Duration, UNIX_EPOCH};

fn current_upload(entry: Option<&(Arc<AtomicBool>, String)>, id: &str) -> bool {
    entry.is_some_and(|(_, active)| active == id)
}

#[derive(Clone, PartialEq, Eq, Hash)]
struct ThumbTexKey {
    path: PathBuf,
    len: u64,
    mtime_secs: u64,
}

struct BoundedThumbCache {
    map: HashMap<ThumbTexKey, gdk::Texture>,
    order: VecDeque<ThumbTexKey>,
    cap: usize,
}

impl BoundedThumbCache {
    fn new(cap: usize) -> Self {
        Self {
            map: HashMap::with_capacity(cap),
            order: VecDeque::with_capacity(cap),
            cap: cap.max(1),
        }
    }

    fn get_or_load(&mut self, path: &Path) -> Option<gdk::Texture> {
        let md = std::fs::metadata(path).ok()?;
        if !md.is_file() || md.len() == 0 {
            return None;
        }
        let mtime_secs = md
            .modified()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let key = ThumbTexKey {
            path: path.to_path_buf(),
            len: md.len(),
            mtime_secs,
        };
        if let Some(tex) = self.map.get(&key) {
            return Some(tex.clone());
        }
        let tex = gdk::Texture::from_filename(path).ok()?;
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
}

thread_local! {
    static THUMB_TEX_CACHE: RefCell<BoundedThumbCache> =
        RefCell::new(BoundedThumbCache::new(96));
}

/// Decodes and caches a local image / thumbnail file as a reusable `gdk::Texture`
/// so message refreshes and modals never re-decode PNG/JPEG bytes on every rebuild.
pub fn load_cached_texture(path: &Path) -> Option<gdk::Texture> {
    THUMB_TEX_CACHE.with(|c| c.borrow_mut().get_or_load(path))
}

pub fn set_picture_cached_file(pic: &Picture, path: &Path) {
    if let Some(tex) = load_cached_texture(path) {
        pic.set_paintable(Some(&tex));
    } else {
        pic.set_filename(Some(path));
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum StageKind {
    None,
    Chat,
    ProjectsHub,
    ProjectOverview,
    ScheduledTasks,
    Bot,
    Panel,
}

fn choose_stage_transition(
    prev_stage: StageKind,
    prev_panel_section: PanelSection,
    next_stage: StageKind,
    next_panel_section: PanelSection,
) -> StackTransitionType {
    if prev_stage == StageKind::None || next_stage == StageKind::None {
        return StackTransitionType::None;
    }
    if prev_stage == StageKind::Panel && next_stage == StageKind::Panel {
        if prev_panel_section == next_panel_section {
            return StackTransitionType::None;
        }
        return if next_panel_section == PanelSection::Overview {
            StackTransitionType::SlideRight
        } else {
            StackTransitionType::SlideLeft
        };
    }
    if prev_stage == next_stage {
        return StackTransitionType::None;
    }
    let is_panel_drill = |s: StageKind| {
        matches!(
            s,
            StageKind::ProjectsHub | StageKind::ProjectOverview | StageKind::ScheduledTasks
        )
    };
    if prev_stage == StageKind::Panel && is_panel_drill(next_stage) {
        return StackTransitionType::SlideLeft;
    }
    if is_panel_drill(prev_stage) && next_stage == StageKind::Panel {
        return StackTransitionType::SlideRight;
    }
    if prev_stage == StageKind::ProjectsHub && next_stage == StageKind::ProjectOverview {
        return StackTransitionType::SlideLeft;
    }
    if prev_stage == StageKind::ProjectOverview && next_stage == StageKind::ProjectsHub {
        return StackTransitionType::SlideRight;
    }
    // Symmetric Crossfade for all peer top-level dock switches (Chat <-> Bot <-> Panel)
    StackTransitionType::Crossfade
}

pub struct AppController {
    pub state: RefCell<AppState>,
    pub daemon: DaemonClient,
    pub window: ApplicationWindow,
    pub css_provider: CssProvider,

    rail_slot: GtkBox,
    sidebar_revealer: Revealer,
    sidebar_slot: GtkBox,
    stage_stack: Stack,
    inspector_revealer: Revealer,
    inspector_slot: GtkBox,
    toast_revealer: Revealer,
    toast_slot: GtkBox,
    approval_revealer: Revealer,
    approval_slot: GtkBox,
    header_host_dot: GtkBox,
    header_host_lbl: Label,
    header_search_lbl: Label,

    current_stage: RefCell<StageKind>,
    current_panel_section: RefCell<PanelSection>,
    stage_page_seq: RefCell<u64>,
    chat_view: RefCell<Option<Rc<chat::ChatWorkspaceView>>>,
    bot_view: RefCell<Option<Rc<bot::BotWorkspaceView>>>,
    inspector_view: RefCell<Option<Rc<inspector::RightInspectorView>>>,
    settings_refresh_hook: RefCell<Option<Rc<dyn Fn()>>>,
    toast_seq: RefCell<u64>,
    conn_fail_notice_seq: std::cell::Cell<u64>,
    conn_fail_notice_armed: std::cell::Cell<bool>,
    upload_cancels: RefCell<HashMap<String, (Arc<AtomicBool>, String)>>,
    in_flight_thumbs: RefCell<HashSet<PathBuf>>,
    browser_listeners: RefCell<HashMap<u64, Rc<dyn Fn(&BrowserFrameEvent)>>>,
    browser_listener_seq: RefCell<u64>,
    follow_system_flag: Arc<std::sync::atomic::AtomicBool>,
    system_dark_latest: Arc<std::sync::atomic::AtomicBool>,
    is_applying_gtk_theme: std::cell::Cell<bool>,
    portal_theme_active: std::cell::Cell<bool>,
}

impl AppController {
    pub fn build(app: &Application, cli_daemon_url: Option<String>, cli_pair_uri: Option<String>) -> Rc<Self> {
        let (system_dark, system_dark_authoritative) = detect_system_dark_mode_fast_probe();
        let mut initial_state = AppState::new_with_system_dark(system_dark, system_dark_authoritative);
        if let Some(url) = cli_daemon_url {
            initial_state.prefs.daemon_ws_url = crate::daemon::normalize_ws_url(&url);
        }

        let initial_conn = ConnectionConfig {
            ws_url: initial_state.prefs.daemon_ws_url.clone(),
            device_token: initial_state.prefs.remote_device_token.clone(),
            pinned_host_pub_key: initial_state.prefs.remote_host_pub_key.clone(),
        };

        let window = ApplicationWindow::builder()
            .application(app)
            .title("Milo")
            .default_width(1240)
            .default_height(800)
            .width_request(860)
            .height_request(600)
            .build();
        window.add_css_class("milo-window");

        // Integrated functional Quiet Luxury HeaderBar (eliminates wasted empty double-decker chrome)
        let headerbar = HeaderBar::new();
        headerbar.add_css_class("milo-titlebar");
        headerbar.set_show_title_buttons(true);

        let hb_left = GtkBox::new(Orientation::Horizontal, 6);
        hb_left.set_valign(Align::Center);
        let hb_sidebar_btn = Button::new();
        hb_sidebar_btn.add_css_class("milo-icon-btn");
        hb_sidebar_btn.set_tooltip_text(Some(t("切换侧栏 (Ctrl+B)", "Toggle Sidebar (Ctrl+B)")));
        hb_sidebar_btn.set_child(Some(&icon_widget(MiloIcon::Sidebar, 15, None, 1.8)));
        hb_left.append(&hb_sidebar_btn);

        let hb_host_btn = Button::new();
        hb_host_btn.add_css_class("milo-header-host-pill");
        hb_host_btn.set_tooltip_text(Some(t("宿主机与连接状态", "Host & Connection Status")));
        let hb_host_row = GtkBox::new(Orientation::Horizontal, 6);
        hb_host_row.set_valign(Align::Center);
        let header_host_dot = GtkBox::new(Orientation::Horizontal, 0);
        header_host_dot.set_valign(Align::Center);
        header_host_dot.add_css_class("milo-conn-dot-connecting");
        let header_host_lbl = Label::new(Some("Milo"));
        header_host_lbl.add_css_class("milo-secondary");
        header_host_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        header_host_lbl.set_max_width_chars(22);
        hb_host_row.append(&header_host_dot);
        hb_host_row.append(&header_host_lbl);
        hb_host_btn.set_child(Some(&hb_host_row));
        hb_left.append(&hb_host_btn);
        headerbar.pack_start(&hb_left);

        let hb_search_btn = Button::new();
        hb_search_btn.add_css_class("milo-header-search-pill");
        let hb_search_row = GtkBox::new(Orientation::Horizontal, 6);
        hb_search_row.set_valign(Align::Center);
        hb_search_row.append(&icon_widget(MiloIcon::Search, 13, None, 1.8));
        let header_search_lbl = Label::new(Some(t("搜索…  Ctrl+K", "Search…  Ctrl+K")));
        hb_search_row.append(&header_search_lbl);
        hb_search_btn.set_child(Some(&hb_search_row));
        headerbar.set_title_widget(Some(&hb_search_btn));

        let hb_right = GtkBox::new(Orientation::Horizontal, 4);
        hb_right.set_valign(Align::Center);
        let hb_inspector_btn = Button::new();
        hb_inspector_btn.add_css_class("milo-icon-btn");
        hb_inspector_btn.set_tooltip_text(Some(t("切换检查器 (Ctrl+/)", "Toggle Inspector (Ctrl+/)")));
        hb_inspector_btn.set_child(Some(&icon_widget(MiloIcon::PanelRight, 15, None, 1.8)));
        hb_right.append(&hb_inspector_btn);
        headerbar.pack_end(&hb_right);

        window.set_titlebar(Some(&headerbar));

        // Load CSS provider on default display at USER priority so Yaru/Adwaita gradients never bleed through
        let css_provider = CssProvider::new();
        css_provider.connect_parsing_error(|_, section, err| {
            eprintln!("milo css warning ({section}): {err}");
        });
        if let Some(display) = gdk::Display::default() {
            gtk4::style_context_add_provider_for_display(
                &display,
                &css_provider,
                gtk4::STYLE_PROVIDER_PRIORITY_USER,
            );
        }

        let (ev_tx, ev_rx) = mpsc::channel::<DaemonEvent>();
        let ev_rx = Rc::new(RefCell::new(ev_rx));

        // Zero-CPU event-driven wakeup via async channel (no 62.5Hz polling timer, no Rc leak!)
        let (wake_tx, mut wake_rx) = tokio::sync::mpsc::unbounded_channel::<()>();
        let wake_tx_for_daemon = wake_tx.clone();
        let wake_ui: Arc<dyn Fn() + Send + Sync> = Arc::new(move || {
            let _ = wake_tx_for_daemon.send(());
        });

        let daemon = DaemonClient::start(initial_conn, ev_tx, wake_ui);

        // Main 4-column layout inside an Overlay for Toast & Pending Device Approval banners
        let overlay = Overlay::new();
        let hbox = GtkBox::new(Orientation::Horizontal, 0);
        hbox.set_hexpand(true);
        hbox.set_vexpand(true);

        let rail_slot = GtkBox::new(Orientation::Vertical, 0);
        rail_slot.set_width_request(52);
        rail_slot.set_hexpand(false);
        rail_slot.set_vexpand(true);

        let sidebar_slot = GtkBox::new(Orientation::Vertical, 0);
        sidebar_slot.set_width_request(256);
        sidebar_slot.set_hexpand(false);
        sidebar_slot.set_vexpand(true);

        let sidebar_revealer = Revealer::new();
        sidebar_revealer.set_transition_type(RevealerTransitionType::SlideRight);
        sidebar_revealer.set_transition_duration(220);
        sidebar_revealer.set_reveal_child(initial_state.prefs.sidebar_open);
        sidebar_revealer.set_hexpand(false);
        sidebar_revealer.set_vexpand(true);
        sidebar_revealer.set_child(Some(&sidebar_slot));

        let stage_stack = Stack::new();
        stage_stack.set_hexpand(true);
        stage_stack.set_vexpand(true);
        stage_stack.set_hhomogeneous(false);
        stage_stack.set_vhomogeneous(false);
        stage_stack.set_transition_duration(180);
        stage_stack.set_transition_type(StackTransitionType::None);

        let inspector_slot = GtkBox::new(Orientation::Vertical, 0);
        inspector_slot.set_width_request(340);
        inspector_slot.set_hexpand(false);
        inspector_slot.set_vexpand(true);

        let inspector_revealer = Revealer::new();
        inspector_revealer.set_transition_type(RevealerTransitionType::SlideLeft);
        inspector_revealer.set_transition_duration(220);
        inspector_revealer.set_reveal_child(false);
        inspector_revealer.set_hexpand(false);
        inspector_revealer.set_vexpand(true);
        inspector_revealer.set_child(Some(&inspector_slot));

        hbox.append(&rail_slot);
        hbox.append(&sidebar_revealer);
        hbox.append(&stage_stack);
        hbox.append(&inspector_revealer);
        overlay.set_child(Some(&hbox));

        // Top-right overlay stack (positioned cleanly below the 50px stage topbar; smooth Revealer motion)
        let top_right = GtkBox::new(Orientation::Vertical, 8);
        top_right.set_halign(Align::End);
        top_right.set_valign(Align::Start);
        top_right.set_margin_top(58);
        top_right.set_margin_end(16);

        let toast_slot = GtkBox::new(Orientation::Vertical, 6);
        let toast_revealer = Revealer::new();
        toast_revealer.set_transition_type(RevealerTransitionType::SlideDown);
        toast_revealer.set_transition_duration(180);
        toast_revealer.set_reveal_child(false);
        toast_revealer.set_child(Some(&toast_slot));

        let approval_slot = GtkBox::new(Orientation::Vertical, 8);
        let approval_revealer = Revealer::new();
        approval_revealer.set_transition_type(RevealerTransitionType::SlideDown);
        approval_revealer.set_transition_duration(180);
        approval_revealer.set_reveal_child(false);
        approval_revealer.set_child(Some(&approval_slot));

        top_right.append(&toast_revealer);
        top_right.append(&approval_revealer);
        overlay.add_overlay(&top_right);
        overlay.set_measure_overlay(&top_right, false);

        window.set_child(Some(&overlay));

        let follow_system_flag = Arc::new(std::sync::atomic::AtomicBool::new(
            initial_state.prefs.theme_mode == ThemeMode::SYSTEM,
        ));
        let system_dark_latest = Arc::new(std::sync::atomic::AtomicBool::new(system_dark));

        let initial_panel_section = initial_state.panel_section;
        let ctrl = Rc::new(Self {
            state: RefCell::new(initial_state),
            daemon,
            window: window.clone(),
            css_provider,
            rail_slot,
            sidebar_revealer,
            sidebar_slot,
            stage_stack,
            inspector_revealer,
            inspector_slot,
            toast_revealer,
            toast_slot,
            approval_revealer,
            approval_slot,
            header_host_dot,
            header_host_lbl,
            header_search_lbl,
            current_stage: RefCell::new(StageKind::None),
            current_panel_section: RefCell::new(initial_panel_section),
            stage_page_seq: RefCell::new(0),
            chat_view: RefCell::new(None),
            bot_view: RefCell::new(None),
            inspector_view: RefCell::new(None),
            settings_refresh_hook: RefCell::new(None),
            toast_seq: RefCell::new(0),
            conn_fail_notice_seq: std::cell::Cell::new(0),
            conn_fail_notice_armed: std::cell::Cell::new(false),
            upload_cancels: RefCell::new(HashMap::new()),
            in_flight_thumbs: RefCell::new(HashSet::new()),
            browser_listeners: RefCell::new(HashMap::new()),
            browser_listener_seq: RefCell::new(0),
            follow_system_flag: follow_system_flag.clone(),
            system_dark_latest: system_dark_latest.clone(),
            is_applying_gtk_theme: std::cell::Cell::new(false),
            portal_theme_active: std::cell::Cell::new(false),
        });

        // Wire HeaderBar actions cleanly with weak controller references
        {
            let cw = Rc::downgrade(&ctrl);
            hb_sidebar_btn.connect_clicked(move |_| {
                if let Some(c) = cw.upgrade() {
                    c.toggle_sidebar();
                }
            });
            let cw = Rc::downgrade(&ctrl);
            hb_host_btn.connect_clicked(move |_| {
                if let Some(c) = cw.upgrade() {
                    modals::open_settings_modal(&c, SettingsCategory::Hosts);
                }
            });
            let cw = Rc::downgrade(&ctrl);
            hb_search_btn.connect_clicked(move |_| {
                if let Some(c) = cw.upgrade() {
                    modals::open_search_modal(&c);
                }
            });
            let cw = Rc::downgrade(&ctrl);
            hb_inspector_btn.connect_clicked(move |_| {
                if let Some(c) = cw.upgrade() {
                    c.toggle_inspector();
                }
            });
        }

        ctrl.apply_theme_css();
        ctrl.refresh_all();
        ctrl.install_shortcuts();

        // Async XDG Desktop Portal D-Bus appearance monitor + GTK Settings fallback
        ctrl.install_async_portal_theme_monitor();
        ctrl.install_gtk_settings_theme_fallback_monitor();

        // Event-driven daemon event pump on GTK main context (exits cleanly when window closes)
        let ctrl_weak = Rc::downgrade(&ctrl);
        let ev_rx_pump = ev_rx.clone();
        glib::MainContext::default().spawn_local(async move {
            while wake_rx.recv().await.is_some() {
                while wake_rx.try_recv().is_ok() {}
                let Some(c) = ctrl_weak.upgrade() else {
                    break;
                };
                let mut events = Vec::new();
                while let Ok(ev) = ev_rx_pump.borrow().try_recv() {
                    events.push(ev);
                }
                if !events.is_empty() {
                    c.process_daemon_events(events);
                }
            }
        });
        // Trigger initial drain in case any event arrived before spawn_local ran
        let _ = wake_tx.send(());

        // Responsive 4-column breakpoint handler matching macOS layout ergonomics
        {
            let cw = Rc::downgrade(&ctrl);
            window.connect_default_width_notify(move |_| {
                if let Some(c) = cw.upgrade() {
                    c.apply_responsive_pane_widths();
                }
            });
        }

        // Track window focus & mark visible conversations read when returning from background
        {
            let ctrl_act = Rc::downgrade(&ctrl);
            let was_inactive = std::cell::Cell::new(false);
            window.connect_is_active_notify(move |win| {
                let active = win.is_active();
                if let Some(c) = ctrl_act.upgrade() {
                    c.state.borrow_mut().is_window_active = active;
                    if active {
                        let cleared = c.mark_active_visible_targets_read();
                        if was_inactive.replace(false) {
                            let cv_opt = c.chat_view.borrow().clone();
                            if let Some(cv) = cv_opt {
                                cv.roll_empty_greeting(&c);
                            }
                        }
                        if cleared {
                            c.refresh_all();
                        }
                    } else {
                        was_inactive.set(true);
                    }
                } else if !active {
                    was_inactive.set(true);
                }
            });
        }

        // Clean daemon client disconnect & flush debounced private file writes on window close
        let ctrl_close = Rc::downgrade(&ctrl);
        window.connect_close_request(move |_| {
            if let Some(c) = ctrl_close.upgrade() {
                c.settings_refresh_hook.borrow_mut().take();
                c.daemon.shutdown();
            }
            flush_private_file_writes();
            glib::Propagation::Proceed
        });

        if let Some(uri) = cli_pair_uri {
            let ctrl_uri = Rc::downgrade(&ctrl);
            glib::idle_add_local_once(move || {
                if let Some(c) = ctrl_uri.upgrade() {
                    c.handle_deep_link(&uri);
                }
            });
        }

        ctrl
    }

    pub fn set_settings_refresh_hook(&self, hook: Option<Rc<dyn Fn()>>) {
        *self.settings_refresh_hook.borrow_mut() = hook;
    }

    pub fn notify_settings_refresh(&self) {
        let hook = self.settings_refresh_hook.borrow().clone();
        if let Some(cb) = hook {
            cb();
        }
    }

    fn apply_responsive_pane_widths(&self) {
        let w = self.window.width().max(self.window.default_width());
        let (sb_w, insp_w) = if w < 1040 {
            (224, 300)
        } else {
            (256, 340)
        };
        if self.sidebar_slot.width_request() != sb_w {
            self.sidebar_slot.set_width_request(sb_w);
        }
        if self.inspector_slot.width_request() != insp_w {
            self.inspector_slot.set_width_request(insp_w);
        }
    }

    fn install_async_portal_theme_monitor(self: &Rc<Self>) {
        // On Linux/XDG desktops, listen asynchronously to org.freedesktop.portal.Settings.SettingChanged
        // without ever spawning periodic gdbus/gsettings subprocesses.
        let cw = Rc::downgrade(self);
        glib::MainContext::default().spawn_local(async move {
            let Ok(proxy) = gio::DBusProxy::for_bus_future(
                gio::BusType::Session,
                gio::DBusProxyFlags::NONE,
                None,
                "org.freedesktop.portal.Desktop",
                "/org/freedesktop/portal/desktop",
                "org.freedesktop.portal.Settings",
            )
            .await
            else {
                return;
            };
            // Initial non-blocking read of color-scheme
            if let Ok(val) = proxy
                .call_future(
                    "Read",
                    Some(&("org.freedesktop.appearance", "color-scheme").to_variant()),
                    gio::DBusCallFlags::NONE,
                    2000,
                )
                .await
            {
                if let Some(is_dark) = parse_portal_variant_is_dark(&val) {
                    if let Some(c) = cw.upgrade() {
                        c.portal_theme_active.set(true);
                        c.system_dark_latest.store(is_dark, Ordering::Release);
                        let changed = c
                            .state
                            .borrow_mut()
                            .reconcile_persisted_theme_with_system(is_dark);
                        c.sync_follow_system_flag();
                        if changed {
                            c.apply_theme_css();
                            c.refresh_all();
                            c.notify_settings_refresh();
                        }
                    }
                }
            }
            let cw_sig = cw.clone();
            proxy.connect_local("g-signal", false, move |args| {
                let Some(sig_name) = args.get(2).and_then(|v| v.get::<String>().ok()) else {
                    return None;
                };
                if sig_name != "SettingChanged" {
                    return None;
                }
                if let Some(params) = args.get(3).and_then(|v| v.get::<glib::Variant>().ok()) {
                    let ns = params.try_child_get::<String>(0).ok().flatten().unwrap_or_default();
                    let key = params.try_child_get::<String>(1).ok().flatten().unwrap_or_default();
                    if ns == "org.freedesktop.appearance" && key == "color-scheme" {
                        if let Some(inner) = params.try_child_value(2) {
                            if let Some(is_dark) = parse_portal_variant_is_dark(&inner) {
                                if let Some(c) = cw_sig.upgrade() {
                                    c.portal_theme_active.set(true);
                                    c.handle_live_system_dark_change(is_dark);
                                }
                            }
                        }
                    }
                }
                None
            });
            // Keep proxy alive while AppController exists
            std::future::pending::<()>().await;
        });
    }

    fn install_gtk_settings_theme_fallback_monitor(self: &Rc<Self>) {
        let Some(settings) = gtk4::Settings::default() else {
            return;
        };
        let cw = Rc::downgrade(self);
        settings.connect_gtk_theme_name_notify(move |s| {
            let Some(c) = cw.upgrade() else { return };
            if c.is_applying_gtk_theme.get() || c.portal_theme_active.get() {
                return;
            }
            if let Some(theme_name) = s.gtk_theme_name() {
                if let Some(is_dark) = crate::theme::parse_gtk_theme_name_is_dark(theme_name.as_str()) {
                    c.handle_live_system_dark_change(is_dark);
                }
            }
        });
    }

    fn sync_follow_system_flag(&self) {
        let is_system = self.state.borrow().prefs.theme_mode == ThemeMode::SYSTEM;
        self.follow_system_flag
            .store(is_system, std::sync::atomic::Ordering::Release);
    }

    fn handle_live_system_dark_change(self: &Rc<Self>, is_dark: bool) {
        self.system_dark_latest.store(is_dark, Ordering::Release);
        let changed = self.state.borrow_mut().sync_system_dark_mode(is_dark);
        self.sync_follow_system_flag();
        if changed {
            self.apply_theme_css();
            self.refresh_all();
            self.notify_settings_refresh();
        }
    }

    pub fn palette(&self) -> MiloPalette {
        let st = self.state.borrow();
        MiloPalette::resolve(
            st.effective_dark(),
            st.prefs.theme_color_preset,
            &st.prefs.custom_theme_color_hex,
        )
    }

    pub fn set_theme_mode(self: &Rc<Self>, mode: ThemeMode) {
        self.follow_system_flag
            .store(mode == ThemeMode::SYSTEM, std::sync::atomic::Ordering::Release);
        let refreshed_sys = Some(self.system_dark_latest.load(Ordering::Acquire));
        self.state.borrow_mut().set_theme_mode(mode, refreshed_sys);
        self.apply_theme_css();
        self.refresh_all();
    }

    pub fn set_app_language(self: &Rc<Self>, lang: AppLanguage) {
        let resolved_code = {
            let mut st = self.state.borrow_mut();
            st.set_app_language(lang);
            let sys_en = if lang == AppLanguage::SYSTEM {
                i18n::detect_system_is_english()
            } else {
                false
            };
            lang.resolved_wire_code(sys_en).to_string()
        };
        let next_settings = {
            let mut st = self.state.borrow_mut();
            st.settings.app_language = Some(resolved_code);
            st.settings.clone()
        };
        if let Ok(v) = serde_json::to_value(&next_settings) {
            self.daemon.fire_rpc("settings.update", v);
        }
        *self.current_stage.borrow_mut() = StageKind::None;
        *self.chat_view.borrow_mut() = None;
        *self.bot_view.borrow_mut() = None;
        *self.inspector_view.borrow_mut() = None;
        self.refresh_all();
    }

    pub fn apply_theme_css(&self) {
        let (pal, scale) = {
            let st = self.state.borrow();
            (
                MiloPalette::resolve(
                    st.effective_dark(),
                    st.prefs.theme_color_preset,
                    &st.prefs.custom_theme_color_hex,
                ),
                st.prefs.chat_font_scale,
            )
        };
        if let Some(settings) = gtk4::Settings::default() {
            self.is_applying_gtk_theme.set(true);
            // GTK 4.20+ deprecates `gtk-application-prefer-dark-theme` in favor of `gtk-interface-color-scheme`.
            if let Some(pspec) = settings.find_property("gtk-interface-color-scheme") {
                if let Some(enum_cls) = glib::EnumClass::with_type(pspec.value_type()) {
                    let nick = if pal.is_dark { "dark" } else { "light" };
                    if let Some(gval) = enum_cls.to_value_by_nick(nick) {
                        settings.set_property_from_value("gtk-interface-color-scheme", &gval);
                    }
                }
            } else {
                settings.set_gtk_application_prefer_dark_theme(pal.is_dark);
            }
            self.is_applying_gtk_theme.set(false);
        }
        let css = pal.build_css(scale);
        self.css_provider.load_from_string(&css);
    }

    fn install_shortcuts(self: &Rc<Self>) {
        let key_ctrl = EventControllerKey::new();
        let c = self.clone();
        key_ctrl.connect_key_pressed(move |_, key, _, mods| {
            let ctrl_down = mods.contains(gdk::ModifierType::CONTROL_MASK);
            if ctrl_down {
                match key {
                    gdk::Key::k | gdk::Key::K => {
                        modals::open_search_modal(&c);
                        return glib::Propagation::Stop;
                    }
                    gdk::Key::comma => {
                        modals::open_settings_modal(&c, SettingsCategory::Appearance);
                        return glib::Propagation::Stop;
                    }
                    gdk::Key::slash => {
                        c.toggle_inspector();
                        return glib::Propagation::Stop;
                    }
                    gdk::Key::b | gdk::Key::B => {
                        c.toggle_sidebar();
                        return glib::Propagation::Stop;
                    }
                    gdk::Key::n | gdk::Key::N => {
                        c.create_new_chat(None);
                        return glib::Propagation::Stop;
                    }
                    _ => {}
                }
            }
            glib::Propagation::Proceed
        });
        self.window.add_controller(key_ctrl);
    }

    fn process_daemon_events(self: &Rc<Self>, events: Vec<DaemonEvent>) {
        let mut dirty = DirtyFlags::NONE;
        let mut is_snapshot_or_conn = false;
        let mut stream_chats: Vec<(String, String)> = Vec::new();
        let mut stream_bots: Vec<(String, String)> = Vec::new();

        for ev in events {
            match ev {
                DaemonEvent::ConnectionChanged {
                    connected,
                    safety_code,
                    host_info,
                    status_message,
                } => {
                    let (was_connected, status_changed, host_changed, safety_changed) = {
                        let mut st = self.state.borrow_mut();
                        let prev_conn = st.connected;
                        let s_changed = st.connection_status != status_message;
                        let sc_changed = st.safety_code != safety_code;
                        let h_changed = host_info
                            .as_ref()
                            .map(|hi| {
                                hi.server_id != st.host_info.server_id
                                    || hi.name != st.host_info.name
                            })
                            .unwrap_or(false);
                        st.connected = connected;
                        st.connection_status = status_message;
                        st.safety_code = safety_code;
                        if let Some(hi) = host_info {
                            if !st.host_info.server_id.is_empty()
                                && !hi.server_id.is_empty()
                                && st.host_info.server_id != hi.server_id
                            {
                                st.reset_transient_state_for_host_switch();
                            }
                            st.host_info = hi;
                            st.sync_active_remote_host_metadata();
                        }
                        (prev_conn, s_changed, h_changed, sc_changed)
                    };
                    if connected {
                        self.conn_fail_notice_seq
                            .set(self.conn_fail_notice_seq.get().wrapping_add(1));
                        self.conn_fail_notice_armed.set(false);
                        self.state.borrow_mut().reset_connection_failure_notice();
                        self.flush_pending_bot_mark_reads();
                    } else {
                        let should_arm = {
                            let st = self.state.borrow();
                            !st.connection_failure_notified && !self.conn_fail_notice_armed.get()
                        };
                        if should_arm {
                            let seq = self.conn_fail_notice_seq.get().wrapping_add(1);
                            self.conn_fail_notice_seq.set(seq);
                            self.conn_fail_notice_armed.set(true);
                            let c = self.clone();
                            glib::timeout_add_local_once(Duration::from_millis(3500), move || {
                                if c.conn_fail_notice_seq.get() != seq {
                                    return;
                                }
                                c.conn_fail_notice_armed.set(false);
                                let msg = c
                                    .state
                                    .borrow_mut()
                                    .take_connection_failure_toast(c.daemon.is_loopback_connection());
                                if let Some(m) = msg {
                                    c.show_toast(&m);
                                }
                            });
                        }
                    }
                    // Never trigger full `refresh_all()` when `connected` stays `false -> false`!
                    if was_connected != connected || connected {
                        dirty.insert(DirtyFlags::FULL);
                        is_snapshot_or_conn = true;
                    } else {
                        if host_changed || status_changed || safety_changed {
                            dirty.insert(DirtyFlags::HEADER);
                            dirty.insert(DirtyFlags::SETTINGS);
                        }
                        if status_changed {
                            let showing_empty_chat = {
                                let st = self.state.borrow();
                                st.active_dock == ActiveDock::Chat
                                    && st.chat_sub_page == ChatSubPage::Chat
                                    && st
                                        .active_session()
                                        .map(|s| s.messages.is_empty())
                                        .unwrap_or(true)
                            };
                            if showing_empty_chat {
                                dirty.insert(DirtyFlags::ACTIVE_CHAT_LIST);
                            }
                        }
                    }
                }
                DaemonEvent::Snapshot(snap) => {
                    self.conn_fail_notice_seq
                        .set(self.conn_fail_notice_seq.get().wrapping_add(1));
                    self.conn_fail_notice_armed.set(false);
                    {
                        let mut st = self.state.borrow_mut();
                        st.reset_connection_failure_notice();
                        st.apply_snapshot(snap);
                    }
                    self.flush_pending_bot_mark_reads();
                    dirty.insert(DirtyFlags::FULL);
                    is_snapshot_or_conn = true;
                }
                DaemonEvent::Delta(delta) => {
                    let outcome = self.state.borrow_mut().apply_delta(delta);
                    self.flush_pending_bot_mark_reads();
                    dirty.insert(outcome.dirty);
                    if let Some(pair) = outcome.chat_stream {
                        if !stream_chats.contains(&pair) {
                            stream_chats.push(pair);
                        }
                    }
                    if let Some(pair) = outcome.bot_stream {
                        if !stream_bots.contains(&pair) {
                            stream_bots.push(pair);
                        }
                    }
                }
                DaemonEvent::Notify(note) => {
                    self.handle_incoming_notify(note);
                }
                DaemonEvent::BrowserFrame(bf) => {
                    let cbs: Vec<Rc<dyn Fn(&BrowserFrameEvent)>> = self
                        .browser_listeners
                        .borrow()
                        .values()
                        .cloned()
                        .collect();
                    for cb in cbs {
                        cb(&bf);
                    }
                }
            }
        }

        if dirty.is_empty() {
            self.try_fulfill_pending_notify_target();
            return;
        }

        if dirty == DirtyFlags::FULL {
            if !is_snapshot_or_conn && self.is_editing_non_chat_stage_input() {
                self.refresh_header_chrome();
                self.refresh_rail();
                self.refresh_sidebar_if_not_searching();
                self.refresh_pending_approvals();
            } else {
                self.refresh_all();
            }
            self.notify_settings_refresh();
            self.try_fulfill_pending_notify_target();
            return;
        }

        let stage_kind = *self.current_stage.borrow();

        if dirty.intersects(DirtyFlags::HEADER.union(DirtyFlags::CONNECTION)) {
            self.refresh_header_chrome();
            if stage_kind == StageKind::Chat {
                if let Some(cv) = self.chat_view.borrow().clone() {
                    cv.refresh_header(self);
                }
            }
        }
        if dirty.intersects(DirtyFlags::RAIL.union(DirtyFlags::QUOTA)) {
            self.refresh_rail();
        }
        if dirty.contains(DirtyFlags::SIDEBAR) {
            self.refresh_sidebar_if_not_searching();
        }

        match stage_kind {
            StageKind::Chat => {
                if let Some(cv) = self.chat_view.borrow().clone() {
                    if dirty.contains(DirtyFlags::ACTIVE_CHAT_LIST) {
                        cv.refresh_messages(self, false);
                    } else if dirty.contains(DirtyFlags::ACTIVE_CHAT_STREAM)
                        && !stream_chats.is_empty()
                    {
                        for (sid, mid) in &stream_chats {
                            cv.apply_stream_chunk(self, sid, mid);
                        }
                    }
                    if dirty.contains(DirtyFlags::COMPOSER) {
                        cv.refresh_composer_chrome(self);
                    }
                }
            }
            StageKind::Bot => {
                if let Some(bv) = self.bot_view.borrow().clone() {
                    if dirty.contains(DirtyFlags::ACTIVE_BOT_CHROME) {
                        bv.refresh_chrome(self);
                    }
                    if dirty.contains(DirtyFlags::ACTIVE_BOT_LIST) {
                        bv.refresh_messages(self, false);
                    } else if dirty.contains(DirtyFlags::ACTIVE_BOT_STREAM)
                        && !stream_bots.is_empty()
                    {
                        for (cid, bid) in &stream_bots {
                            bv.apply_stream_chunk(self, cid, bid);
                        }
                    }
                }
            }
            StageKind::ProjectsHub
            | StageKind::ProjectOverview
            | StageKind::ScheduledTasks
            | StageKind::Panel => {
                if dirty.contains(DirtyFlags::NON_CHAT_STAGE)
                    && !self.is_editing_non_chat_stage_input()
                {
                    self.refresh_stage();
                }
            }
            StageKind::None => {}
        }

        if dirty.contains(DirtyFlags::INSPECTOR) {
            self.refresh_inspector();
        }
        if dirty.contains(DirtyFlags::APPROVALS) {
            self.refresh_pending_approvals();
        }
        if dirty.contains(DirtyFlags::SETTINGS) {
            self.notify_settings_refresh();
        }
        self.try_fulfill_pending_notify_target();
    }

    fn is_focus_inside_editable(&self, container: &impl IsA<Widget>) -> bool {
        let Some(focus) = gtk4::prelude::GtkWindowExt::focus(&self.window) else {
            return false;
        };
        if !focus.is_ancestor(container) {
            return false;
        }
        focus.is::<gtk4::Text>()
            || focus.is::<gtk4::Entry>()
            || focus.is::<gtk4::SearchEntry>()
            || focus.is::<gtk4::PasswordEntry>()
            || focus.is::<gtk4::TextView>()
    }

    fn is_editing_non_chat_stage_input(&self) -> bool {
        let stage_kind = *self.current_stage.borrow();
        if stage_kind == StageKind::Chat {
            return false;
        }
        if stage_kind == StageKind::Bot {
            let mode = self.state.borrow().bot_view_mode;
            if mode == BotViewMode::Chat {
                return false;
            }
        }
        self.is_focus_inside_editable(&self.stage_stack)
    }

    fn refresh_header_chrome(&self) {
        let (connected, host_label) = {
            let st = self.state.borrow();
            let name = if !st.host_info.name.trim().is_empty() {
                st.host_info.name.clone()
            } else if let Some(ref rn) = st.prefs.remote_host_name {
                rn.clone()
            } else {
                t("本机", "Local").to_string()
            };
            (st.connected, name)
        };
        self.header_host_dot.remove_css_class("milo-conn-dot-online");
        self.header_host_dot.remove_css_class("milo-conn-dot-connecting");
        if connected {
            self.header_host_dot.add_css_class("milo-conn-dot-online");
        } else {
            self.header_host_dot.add_css_class("milo-conn-dot-connecting");
        }
        self.header_host_lbl.set_text(&host_label);
        self.header_search_lbl
            .set_text(t("搜索…  Ctrl+K", "Search…  Ctrl+K"));
    }

    pub fn refresh_sidebar_if_not_searching(self: &Rc<Self>) {
        if self.is_focus_inside_editable(&self.sidebar_slot) {
            return;
        }
        self.refresh_sidebar();
    }

    pub fn refresh_all(self: &Rc<Self>) {
        self.refresh_header_chrome();
        self.apply_responsive_pane_widths();
        self.refresh_rail();
        self.refresh_sidebar_if_not_searching();
        self.refresh_stage();
        self.refresh_inspector();
        self.refresh_pending_approvals();
    }

    pub fn register_browser_listener(
        &self,
        cb: Rc<dyn Fn(&BrowserFrameEvent)>,
    ) -> u64 {
        let mut seq = self.browser_listener_seq.borrow_mut();
        *seq += 1;
        let id = *seq;
        self.browser_listeners.borrow_mut().insert(id, cb);
        id
    }

    pub fn unregister_browser_listener(&self, id: u64) {
        if id > 0 {
            self.browser_listeners.borrow_mut().remove(&id);
        }
    }

    pub fn refresh_rail(self: &Rc<Self>) {
        clear_box(&self.rail_slot);
        let w = rail::build_rail(self);
        self.rail_slot.append(&w);
    }

    pub fn refresh_sidebar(self: &Rc<Self>) {
        let open = self.state.borrow().prefs.sidebar_open;
        self.sidebar_revealer.set_reveal_child(open);
        if !open {
            return;
        }
        clear_box(&self.sidebar_slot);
        let w = sidebar::build_sidebar(self);
        self.sidebar_slot.append(&w);
    }

    fn present_stage_widget(&self, widget: &impl IsA<Widget>, transition: StackTransitionType) {
        let prev_visible = self.stage_stack.visible_child();
        let seq = {
            let mut s = self.stage_page_seq.borrow_mut();
            *s = s.wrapping_add(1);
            *s
        };
        let page_name = format!("stage_{seq}");
        self.stage_stack.add_named(widget, Some(&page_name));
        self.stage_stack.set_transition_type(transition);
        self.stage_stack.set_visible_child_name(&page_name);

        if let Some(old_child) = prev_visible {
            if transition == StackTransitionType::None {
                if self.stage_stack.visible_child().as_ref() != Some(&old_child) {
                    self.stage_stack.remove(&old_child);
                }
            } else {
                let stack = self.stage_stack.clone();
                glib::timeout_add_local_once(Duration::from_millis(220), move || {
                    if stack.visible_child().as_ref() != Some(&old_child)
                        && old_child.parent().as_ref() == Some(stack.upcast_ref::<Widget>())
                    {
                        stack.remove(&old_child);
                    }
                });
            }
        }
    }

    pub fn refresh_stage(self: &Rc<Self>) {
        let (desired, desired_panel_section) = {
            let st = self.state.borrow();
            let stage = match st.active_dock {
                ActiveDock::Bot => StageKind::Bot,
                ActiveDock::Panel => StageKind::Panel,
                ActiveDock::Chat => match st.chat_sub_page {
                    ChatSubPage::Chat => StageKind::Chat,
                    ChatSubPage::ProjectsHub => StageKind::ProjectsHub,
                    ChatSubPage::ProjectOverview => StageKind::ProjectOverview,
                    ChatSubPage::ScheduledTasks => StageKind::ScheduledTasks,
                },
            };
            (stage, st.panel_section)
        };

        let prev = *self.current_stage.borrow();
        let prev_panel_section = *self.current_panel_section.borrow();
        let transition =
            choose_stage_transition(prev, prev_panel_section, desired, desired_panel_section);

        match desired {
            StageKind::Chat => {
                if prev == StageKind::Chat {
                    let cv_opt = self.chat_view.borrow().clone();
                    if let Some(cv) = cv_opt {
                        cv.refresh_full(self);
                        return;
                    }
                }
                let cv = chat::ChatWorkspaceView::new(self);
                self.present_stage_widget(&cv.root, transition);
                *self.chat_view.borrow_mut() = Some(cv);
                *self.bot_view.borrow_mut() = None;
                *self.current_stage.borrow_mut() = StageKind::Chat;
                *self.current_panel_section.borrow_mut() = desired_panel_section;
            }
            StageKind::Bot => {
                if prev == StageKind::Bot {
                    let bv_opt = self.bot_view.borrow().clone();
                    if let Some(bv) = bv_opt {
                        bv.refresh_full(self);
                        return;
                    }
                }
                let bv = bot::BotWorkspaceView::new(self);
                self.present_stage_widget(&bv.root, transition);
                *self.bot_view.borrow_mut() = Some(bv);
                *self.chat_view.borrow_mut() = None;
                *self.current_stage.borrow_mut() = StageKind::Bot;
                *self.current_panel_section.borrow_mut() = desired_panel_section;
            }
            StageKind::ProjectsHub => {
                *self.chat_view.borrow_mut() = None;
                *self.bot_view.borrow_mut() = None;
                let w = projects_tasks::build_projects_hub(self);
                self.present_stage_widget(&w, transition);
                *self.current_stage.borrow_mut() = StageKind::ProjectsHub;
                *self.current_panel_section.borrow_mut() = desired_panel_section;
            }
            StageKind::ProjectOverview => {
                *self.chat_view.borrow_mut() = None;
                *self.bot_view.borrow_mut() = None;
                let w = projects_tasks::build_project_overview(self);
                self.present_stage_widget(&w, transition);
                *self.current_stage.borrow_mut() = StageKind::ProjectOverview;
                *self.current_panel_section.borrow_mut() = desired_panel_section;
            }
            StageKind::ScheduledTasks => {
                *self.chat_view.borrow_mut() = None;
                *self.bot_view.borrow_mut() = None;
                let w = projects_tasks::build_scheduled_tasks(self);
                self.present_stage_widget(&w, transition);
                *self.current_stage.borrow_mut() = StageKind::ScheduledTasks;
                *self.current_panel_section.borrow_mut() = desired_panel_section;
            }
            StageKind::Panel => {
                *self.chat_view.borrow_mut() = None;
                *self.bot_view.borrow_mut() = None;
                let w = panel::build_panel_dashboard(self);
                self.present_stage_widget(&w, transition);
                *self.current_stage.borrow_mut() = StageKind::Panel;
                *self.current_panel_section.borrow_mut() = desired_panel_section;
            }
            StageKind::None => {}
        }
    }

    pub fn refresh_inspector(self: &Rc<Self>) {
        let show = {
            let st = self.state.borrow();
            st.prefs.right_pane_open
                && st.active_dock == ActiveDock::Chat
                && st.chat_sub_page == ChatSubPage::Chat
        };
        self.inspector_revealer.set_reveal_child(show);
        if !show {
            return;
        }
        if self.is_focus_inside_editable(&self.inspector_slot) {
            return;
        }
        let iv_opt = self.inspector_view.borrow().clone();
        if let Some(iv) = iv_opt {
            iv.refresh(self);
            return;
        }
        clear_box(&self.inspector_slot);
        let iv = inspector::RightInspectorView::new(self);
        self.inspector_slot.append(&iv.root);
        *self.inspector_view.borrow_mut() = Some(iv);
    }

    pub fn refresh_pending_approvals(self: &Rc<Self>) {
        let (pending, pal) = {
            let st = self.state.borrow();
            (
                st.pending_devices().into_iter().cloned().collect::<Vec<PairedDevice>>(),
                self.palette(),
            )
        };
        if pending.is_empty() {
            if self.approval_revealer.reveals_child() {
                self.approval_revealer.set_reveal_child(false);
                let c = self.clone();
                glib::timeout_add_local_once(Duration::from_millis(190), move || {
                    if !c.approval_revealer.reveals_child() {
                        clear_box(&c.approval_slot);
                    }
                });
            } else {
                clear_box(&self.approval_slot);
            }
            return;
        }
        clear_box(&self.approval_slot);
        for dev in pending {
            let card = GtkBox::new(Orientation::Vertical, 8);
            card.add_css_class("milo-device-overlay");
            card.set_width_request(320);

            let top = GtkBox::new(Orientation::Horizontal, 8);
            top.append(&icon_widget(MiloIcon::Devices, 16, Some(&pal.warning), 1.9));
            let title = Label::new(Some(t("新设备请求连接", "New Device Connection Request")));
            title.add_css_class("milo-title");
            title.set_halign(Align::Start);
            title.set_hexpand(true);
            top.append(&title);
            card.append(&top);

            let detail_txt = if is_english() {
                format!(
                    "{} ({}) · Code {}",
                    dev.device_name,
                    dev.remote_addr.as_deref().unwrap_or("LAN / Relay"),
                    dev.approval_code.as_deref().unwrap_or("------")
                )
            } else {
                format!(
                    "{} ({}) · 验证码 {}",
                    dev.device_name,
                    dev.remote_addr.as_deref().unwrap_or("局域网/中继"),
                    dev.approval_code.as_deref().unwrap_or("------")
                )
            };
            let detail = Label::new(Some(&detail_txt));
            detail.add_css_class("milo-secondary");
            detail.set_wrap(true);
            detail.set_xalign(0.0);
            card.append(&detail);

            let btns = GtkBox::new(Orientation::Horizontal, 8);
            btns.set_halign(Align::End);

            let reject = Button::with_label(t("拒绝", "Reject"));
            reject.add_css_class("milo-pill-btn");
            let c1 = self.clone();
            let did1 = dev.device_id.clone();
            reject.connect_clicked(move |_| {
                c1.state.borrow_mut().dismissed_approval_ids.insert(did1.clone());
                c1.daemon.fire_rpc("device.revoke", json!({ "deviceId": did1 }));
                c1.show_toast(t("已拒绝并撤销该设备请求", "Device request rejected and revoked"));
                c1.refresh_pending_approvals();
            });

            let approve = Button::with_label(t("允许连接", "Allow"));
            approve.add_css_class("milo-primary-btn");
            let c2 = self.clone();
            let did2 = dev.device_id.clone();
            let code2 = dev.approval_code.clone().unwrap_or_default();
            approve.connect_clicked(move |_| {
                let id_or_code = if !did2.is_empty() { did2.clone() } else { code2.clone() };
                c2.daemon
                    .fire_rpc("device.approve", json!({ "deviceIdOrCode": id_or_code }));
                c2.show_toast(t("已允许设备接入", "Device approved"));
                c2.refresh_pending_approvals();
            });

            btns.append(&reject);
            btns.append(&approve);
            card.append(&btns);
            self.approval_slot.append(&card);
        }
        self.approval_revealer.set_reveal_child(true);
    }

    fn dismiss_toast_if_current(self: &Rc<Self>, seq: u64) {
        if *self.toast_seq.borrow() != seq {
            return;
        }
        self.toast_revealer.set_reveal_child(false);
        let c = self.clone();
        glib::timeout_add_local_once(Duration::from_millis(190), move || {
            if *c.toast_seq.borrow() == seq {
                clear_box(&c.toast_slot);
            }
        });
    }

    pub fn show_toast(self: &Rc<Self>, msg: &str) {
        let seq = {
            let mut s = self.toast_seq.borrow_mut();
            *s += 1;
            *s
        };
        clear_box(&self.toast_slot);
        let box_el = GtkBox::new(Orientation::Horizontal, 8);
        box_el.add_css_class("milo-toast");
        box_el.set_can_target(false);
        let lbl = Label::new(Some(msg));
        lbl.set_wrap(true);
        lbl.set_max_width_chars(46);
        box_el.append(&lbl);
        self.toast_slot.append(&box_el);
        self.toast_revealer.set_reveal_child(true);

        let c = self.clone();
        glib::timeout_add_local_once(Duration::from_millis(2800), move || {
            c.dismiss_toast_if_current(seq);
        });
    }

    pub fn show_notification_toast(
        self: &Rc<Self>,
        note: &NotifyEvent,
        sender_title: &str,
        detail_body: &str,
        avatar_style: Option<&str>,
        avatar_color: Option<&str>,
        fallback_glyph: &str,
    ) {
        let seq = {
            let mut s = self.toast_seq.borrow_mut();
            *s += 1;
            *s
        };
        let is_dark = self.state.borrow().effective_dark();
        clear_box(&self.toast_slot);

        let btn = Button::new();
        btn.add_css_class("milo-toast-card");
        let row = GtkBox::new(Orientation::Horizontal, 10);
        row.set_valign(Align::Center);

        if let Some(style) = avatar_style.filter(|s| !s.is_empty()) {
            let color = avatar_color.filter(|c| !c.is_empty()).unwrap_or("#5B8DEF");
            row.append(&bot_avatar_widget(style, color, 32, is_dark));
        } else {
            let badge = Label::new(Some(if fallback_glyph.is_empty() {
                "M"
            } else {
                fallback_glyph
            }));
            badge.add_css_class("milo-toast-badge");
            badge.set_halign(Align::Center);
            badge.set_valign(Align::Center);
            row.append(&badge);
        }

        let col = GtkBox::new(Orientation::Vertical, 2);
        col.set_valign(Align::Center);
        let title_lbl = Label::new(Some(sender_title));
        title_lbl.add_css_class("milo-toast-title");
        title_lbl.set_xalign(0.0);
        title_lbl.set_ellipsize(pango::EllipsizeMode::End);
        title_lbl.set_max_width_chars(32);
        col.append(&title_lbl);

        if !detail_body.is_empty() {
            let body_lbl = Label::new(Some(detail_body));
            body_lbl.add_css_class("milo-toast-body");
            body_lbl.set_xalign(0.0);
            body_lbl.set_wrap(true);
            body_lbl.set_lines(2);
            body_lbl.set_ellipsize(pango::EllipsizeMode::End);
            body_lbl.set_max_width_chars(38);
            col.append(&body_lbl);
        }
        row.append(&col);
        row.append(&icon_widget(MiloIcon::ChevronRight, 14, None, 1.8));
        btn.set_child(Some(&row));

        let c_click = self.clone();
        let note_click = note.clone();
        btn.connect_clicked(move |_| {
            c_click.dismiss_toast_if_current(seq);
            c_click.open_notification_target(&note_click);
        });
        self.toast_slot.append(&btn);
        self.toast_revealer.set_reveal_child(true);

        let c = self.clone();
        glib::timeout_add_local_once(Duration::from_millis(4200), move || {
            c.dismiss_toast_if_current(seq);
        });
    }

    fn handle_incoming_notify(self: &Rc<Self>, note: NotifyEvent) {
        let is_window_active = self.window.is_active();
        let is_immediate_system =
            note.kind == "deviceApprovalRequired" || note.kind == "proactive_status";

        let resolved = {
            let st = self.state.borrow();
            let target_type = st.infer_notify_target_type(&note);
            let matched_conv = if target_type == "bot" {
                let Ok(target) = st.bot_notify_target(&note) else {
                    return;
                };
                target
            } else {
                None
            };
            let matched_session = if target_type == "session" && !note.target_id.is_empty() {
                st.sessions.iter().find(|s| s.id == note.target_id)
            } else {
                None
            };

            if !is_immediate_system {
                if matched_conv.is_some_and(|c| c.is_muted) {
                    return;
                }
                if is_window_active {
                    if target_type == "bot" {
                        let cid = matched_conv
                            .map(|c| c.id.as_str())
                            .unwrap_or(note.target_id.as_str());
                        if !cid.is_empty()
                            && st.is_bot_conv_scope_actively_viewed(
                                cid,
                                &note.topic_id,
                                &note.side_chat_id,
                            )
                        {
                            return;
                        }
                    } else if target_type == "session"
                        && st.is_session_actively_viewed(&note.target_id)
                    {
                        return;
                    }
                }
                let allowed = match note.kind.as_str() {
                    "approval_required" => st.prefs.notify_on_approval,
                    "task_complete" | "subagent_complete" | "routine_alert"
                    | "proactive_spark" => st.prefs.notify_on_complete,
                    _ => true,
                };
                if !allowed {
                    return;
                }
            }

            let clean_title = crate::markdown::strip_markdown_for_notification(&note.title);
            let clean_body = crate::markdown::strip_markdown_for_notification(&note.body);
            let clean_wire_sender =
                crate::markdown::strip_markdown_for_notification(&note.sender_name);
            let clean_wire_conv =
                crate::markdown::strip_markdown_for_notification(&note.conversation_name);

            let is_group = note.is_group || matched_conv.is_some_and(|c| c.kind == "GROUP");
            let speaker_bot = if !note.sender_id.is_empty() {
                st.bots.iter().find(|b| b.id == note.sender_id)
            } else if let Some(cv) = matched_conv.filter(|c| c.kind != "GROUP") {
                st.bots.iter().find(|b| b.id == cv.bot_id)
            } else {
                None
            };

            let resolved_target_id = if target_type == "bot" {
                matched_conv
                    .map(|c| c.id.clone())
                    .unwrap_or_else(|| note.target_id.clone())
            } else {
                note.target_id.clone()
            };
            let resolved_sender_id = if !note.sender_id.is_empty() {
                note.sender_id.clone()
            } else {
                speaker_bot.map(|b| b.id.clone()).unwrap_or_default()
            };

            let avatar_style = if !note.sender_avatar_style.is_empty() {
                Some(note.sender_avatar_style.clone())
            } else {
                speaker_bot.map(|b| b.avatar_style.clone())
            };
            let avatar_color = if !note.sender_avatar_color.is_empty() {
                Some(note.sender_avatar_color.clone())
            } else {
                speaker_bot.map(|b| b.avatar_color.clone())
            };

            let (os_title, in_app_title, display_body, fallback_glyph) = match target_type {
                "bot" => {
                    let sender_name = if !clean_wire_sender.is_empty() {
                        clean_wire_sender
                    } else if let Some(b) = speaker_bot {
                        b.name.clone()
                    } else if !is_group {
                        matched_conv.map(|c| c.title.clone()).unwrap_or_default()
                    } else {
                        String::new()
                    };
                    let group_name = if !clean_wire_conv.is_empty() {
                        clean_wire_conv
                    } else if is_group {
                        matched_conv.map(|c| c.title.clone()).unwrap_or_default()
                    } else {
                        String::new()
                    };
                    let (title_os, title_ui, body_out) = if is_group {
                        let stripped =
                            AppState::strip_redundant_sender_prefix(&clean_body, &sender_name);
                        let body_text = if stripped.is_empty() {
                            clean_title.clone()
                        } else {
                            stripped
                        };
                        let title_base = if !group_name.is_empty() {
                            group_name.clone()
                        } else if !sender_name.is_empty() {
                            sender_name.clone()
                        } else {
                            clean_title.clone()
                        };
                        let combined = if !group_name.is_empty()
                            && !sender_name.is_empty()
                            && sender_name != group_name
                        {
                            format!("{group_name} · {sender_name}")
                        } else {
                            title_base
                        };
                        (combined.clone(), combined, body_text)
                    } else {
                        let base = if !sender_name.is_empty() {
                            sender_name
                        } else if !clean_title.is_empty() {
                            clean_title.clone()
                        } else {
                            "Bot".to_string()
                        };
                        let tag = match note.kind.as_str() {
                            "approval_required" => t("需要审批", "Approval required").to_string(),
                            "routine_alert" => t("定时提醒", "Routine alert").to_string(),
                            "proactive_spark" => {
                                if let Some((_, tail)) = clean_title.split_once(" · ") {
                                    let trimmed = tail.trim();
                                    if trimmed.is_empty() {
                                        t("主动消息", "Proactive").to_string()
                                    } else {
                                        crate::i18n::localize_dynamic(trimmed)
                                    }
                                } else {
                                    t("主动消息", "Proactive").to_string()
                                }
                            }
                            _ => String::new(),
                        };
                        let combined = if tag.is_empty() {
                            base.clone()
                        } else {
                            format!("{base} · {tag}")
                        };
                        let body_text = if clean_body.is_empty() {
                            clean_title.clone()
                        } else {
                            clean_body.clone()
                        };
                        (combined.clone(), combined, body_text)
                    };
                    let glyph = title_os
                        .chars()
                        .next()
                        .map(|ch| ch.to_uppercase().to_string())
                        .unwrap_or_else(|| "B".to_string());
                    (title_os, title_ui, body_out, glyph)
                }
                "session" => {
                    let base = if !clean_wire_sender.is_empty() {
                        clean_wire_sender
                    } else if !clean_wire_conv.is_empty() {
                        clean_wire_conv
                    } else if let Some(s) = matched_session {
                        s.title.clone()
                    } else if !clean_title.is_empty() {
                        clean_title.clone()
                    } else {
                        t("会话", "Chat").to_string()
                    };
                    let tag = match note.kind.as_str() {
                        "approval_required" => t("需要审批", "Approval required"),
                        "subagent_complete" => t("子代理已完成", "Subagent finished"),
                        _ => "",
                    };
                    let combined = if tag.is_empty() {
                        base.clone()
                    } else {
                        format!("{base} · {tag}")
                    };
                    let body_text = if clean_body.is_empty() {
                        clean_title.clone()
                    } else {
                        clean_body.clone()
                    };
                    let glyph = base
                        .chars()
                        .next()
                        .map(|ch| ch.to_uppercase().to_string())
                        .unwrap_or_else(|| "C".to_string());
                    (combined.clone(), combined, body_text, glyph)
                }
                "device" => {
                    let base = if !clean_wire_sender.is_empty() {
                        clean_wire_sender
                    } else if !clean_title.is_empty() {
                        clean_title.clone()
                    } else {
                        t("新设备请求连接", "New device request").to_string()
                    };
                    let body_text = if clean_body.is_empty() {
                        t("设备连接审批", "Device pairing approval").to_string()
                    } else {
                        clean_body.clone()
                    };
                    (base.clone(), base, body_text, "⌘".to_string())
                }
                _ => {
                    let base = if clean_title.is_empty() {
                        "Milo".to_string()
                    } else {
                        clean_title.clone()
                    };
                    let body_text = if clean_body.is_empty() {
                        base.clone()
                    } else {
                        clean_body.clone()
                    };
                    (base.clone(), base, body_text, "M".to_string())
                }
            };

            let mut routed_note = note.clone();
            routed_note.target_type = target_type.to_string();
            routed_note.target_id = resolved_target_id.clone();
            routed_note.sender_id = resolved_sender_id;
            let notif_id = AppState::build_notify_id(
                target_type,
                &resolved_target_id,
                &note.topic_id,
                &note.side_chat_id,
            );
            (
                routed_note,
                notif_id,
                os_title,
                in_app_title,
                display_body,
                avatar_style,
                avatar_color,
                fallback_glyph,
            )
        };

        let (
            routed_note,
            notif_id,
            os_title,
            in_app_title,
            display_body,
            avatar_style,
            avatar_color,
            fallback_glyph,
        ) = resolved;

        if is_window_active {
            if routed_note.is_navigable() {
                self.show_notification_toast(
                    &routed_note,
                    &in_app_title,
                    &display_body,
                    avatar_style.as_deref(),
                    avatar_color.as_deref(),
                    &fallback_glyph,
                );
            } else {
                let msg = crate::markdown::format_notification_toast(
                    &in_app_title,
                    &display_body,
                    t("：", ": "),
                );
                self.show_toast(&msg);
            }
        } else if let Some(app) = self.window.application() {
            let notif = gio::Notification::new(if os_title.is_empty() {
                "Milo"
            } else {
                &os_title
            });
            if !display_body.is_empty() {
                notif.set_body(Some(&display_body));
            }
            if routed_note.is_navigable() {
                if let Ok(payload_json) = serde_json::to_string(&routed_note) {
                    notif.set_default_action_and_target_value(
                        "app.open-notify",
                        Some(&payload_json.to_variant()),
                    );
                }
            }
            app.send_notification(Some(&notif_id), &notif);
        }
    }

    pub fn copy_to_clipboard(self: &Rc<Self>, text: &str, toast: &str) {
        if let Some(display) = gdk::Display::default() {
            display.clipboard().set_text(text);
            self.show_toast(toast);
        }
    }

    pub fn open_uri(self: &Rc<Self>, uri: &str) {
        let Some(normalized) = crate::markdown::normalize_link_url(uri) else {
            if !uri.trim().is_empty() {
                self.show_toast(t(
                    "已拦截非安全外部链接协议",
                    "Blocked unsafe external link protocol",
                ));
            }
            return;
        };
        if normalized.starts_with("conversation://") {
            let target = normalized
                .trim_start_matches("conversation://")
                .trim_matches('/');
            let found = self.state.borrow().sessions.iter().any(|s| s.id == target);
            if found {
                self.select_session(target);
            } else {
                self.show_toast(t(
                    "未找到对应的子代理会话",
                    "Subagent conversation not found",
                ));
            }
            return;
        }
        if PairingOffer::is_offer_uri(&normalized) {
            self.handle_deep_link(&normalized);
            return;
        }
        if normalized.to_ascii_lowercase().starts_with("milo://") {
            return;
        }
        if normalized.starts_with("/v1/attachments/") {
            let clean = normalized.split('?').next().unwrap_or(&normalized);
            let name = clean.rsplit('/').next().unwrap_or("attachment").to_string();
            let kind = Attachment::classify_kind_for_path(Path::new(&name));
            let att = Attachment {
                id: format!("link_{}", uuid::Uuid::new_v4().simple()),
                kind,
                name,
                uri_string: Some(normalized.clone()),
                remote_path: Some(normalized),
                ..Default::default()
            };
            self.open_attachment_preview(att);
            return;
        }
        if normalized.starts_with("file://")
            || normalized.starts_with('/')
            || normalized.starts_with("~/")
        {
            let raw_path = if normalized.starts_with("file://") {
                url::Url::parse(&normalized)
                    .ok()
                    .and_then(|u| u.to_file_path().ok())
                    .map(|p| p.display().to_string())
                    .unwrap_or_else(|| normalized.trim_start_matches("file://").to_string())
            } else if let Some(rest) = normalized.strip_prefix("~/") {
                dirs::home_dir()
                    .map(|h| h.join(rest).display().to_string())
                    .unwrap_or_else(|| normalized.clone())
            } else {
                normalized.clone()
            };
            let fs_path = raw_path.split('#').next().unwrap_or(&raw_path);
            let p = PathBuf::from(fs_path);
            if p.is_file() {
                let name = p
                    .file_name()
                    .and_then(|s| s.to_str())
                    .unwrap_or("file")
                    .to_string();
                let kind = Attachment::classify_kind_for_path(&p);
                let size_bytes = std::fs::metadata(&p)
                    .map(|m| m.len().min(i64::MAX as u64) as i64)
                    .unwrap_or(0);
                let att = Attachment {
                    id: format!("local_{}", uuid::Uuid::new_v4().simple()),
                    kind,
                    name,
                    local_file_path: Some(p.display().to_string()),
                    uri_string: Some(p.display().to_string()),
                    size_bytes,
                    ..Default::default()
                };
                if att.is_image() || att.is_video() || att.is_audio() || att.is_text_previewable() {
                    self.open_attachment_preview(att);
                } else {
                    self.open_local_file_safely(&p);
                }
            } else if p.exists() {
                self.open_local_file_safely(&p);
            } else {
                self.copy_to_clipboard(
                    &raw_path,
                    &format!("{}{raw_path}", t("已复制文件路径：", "Copied file path: ")),
                );
            }
            return;
        }
        self.open_external_uri(&normalized);
    }

    pub fn open_external_uri(self: &Rc<Self>, uri: &str) {
        let trimmed = uri.trim();
        if !is_allowed_external_uri_scheme(trimmed) {
            self.show_toast(t(
                "已拦截非安全外部链接协议",
                "Blocked unsafe external link protocol",
            ));
            return;
        }
        let normalized = trimmed.to_string();
        // Use GTK4 native UriLauncher; fall back to `xdg-open <uri>` WITHOUT `--`
        // (xdg-open rejects `--` as an invalid flag on Linux).
        let fallback_uri = normalized.clone();
        let ctrl_err = self.clone();
        UriLauncher::new(&normalized).launch(
            Some(&self.window),
            gtk4::gio::Cancellable::NONE,
            move |res| {
                if res.is_err() && !spawn_xdg_open_reaped(&fallback_uri) {
                    ctrl_err.copy_to_clipboard(
                        &fallback_uri,
                        t(
                            "未能调起系统浏览器，已复制链接到剪贴板",
                            "Could not open system browser; link copied to clipboard",
                        ),
                    );
                }
            },
        );
    }

    pub fn open_local_file_safely(self: &Rc<Self>, path: &Path) {
        let ext = path
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        let is_executable_ext = matches!(
            ext.as_str(),
            "sh" | "bash"
                | "zsh"
                | "fish"
                | "appimage"
                | "desktop"
                | "run"
                | "bin"
                | "elf"
                | "exe"
                | "msi"
                | "deb"
                | "rpm"
                | "py"
                | "pl"
                | "rb"
        );
        let gfile = gtk4::gio::File::for_path(path);
        let launcher = FileLauncher::new(Some(&gfile));
        if is_executable_ext {
            self.show_toast(t("已在文件管理器中显示", "Shown in file manager"));
            launcher.open_containing_folder(
                Some(&self.window),
                gtk4::gio::Cancellable::NONE,
                |_| {},
            );
            return;
        }
        let path_fallback = path.to_path_buf();
        let c_err = self.clone();
        launcher.launch(
            Some(&self.window),
            gtk4::gio::Cancellable::NONE,
            move |res| {
                if res.is_err() && !spawn_xdg_open_reaped(&path_fallback) {
                    c_err.show_toast(&format!(
                        "{}{}",
                        t("无法打开文件：", "Failed to open file: "),
                        path_fallback.display()
                    ));
                }
            },
        );
    }

    pub fn reveal_local_file_in_folder(self: &Rc<Self>, path: &Path) {
        let gfile = gtk4::gio::File::for_path(path);
        let launcher = FileLauncher::new(Some(&gfile));
        let fallback_dir = path.parent().unwrap_or(path).to_path_buf();
        let c_err = self.clone();
        launcher.open_containing_folder(
            Some(&self.window),
            gtk4::gio::Cancellable::NONE,
            move |res| {
                if res.is_err() && !spawn_xdg_open_reaped(&fallback_dir) {
                    c_err.show_toast(&format!(
                        "{}{}",
                        t("无法打开所在目录：", "Failed to open folder: "),
                        fallback_dir.display()
                    ));
                }
            },
        );
    }

    pub fn attachment_cache_dir(&self) -> PathBuf {
        let base = dirs::cache_dir().unwrap_or_else(std::env::temp_dir);
        base.join("milo-desktop")
            .join("attachments")
            .join(self.daemon.current_cache_namespace())
    }

    pub fn attachment_cache_path(&self, att: &Attachment) -> PathBuf {
        let raw = att
            .remote_path
            .as_deref()
            .or(att.uri_string.as_deref())
            .unwrap_or(&att.name);
        let clean = raw.split('?').next().unwrap_or(raw).trim();
        let fname = clean
            .rsplit('/')
            .next()
            .filter(|s| !s.is_empty() && *s != "." && *s != "..")
            .unwrap_or_else(|| {
                if att.name.is_empty() {
                    "attachment"
                } else {
                    att.name.as_str()
                }
            })
            .replace('/', "_");
        self.attachment_cache_dir().join(fname)
    }

    pub fn attachment_thumb_cache_path(&self, att: &Attachment, max_dim: u32) -> PathBuf {
        let full = self.attachment_cache_path(att);
        let name = full
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("thumb");
        // Bump filename suffix to _v2 so stale cached black video posters refresh cleanly.
        self.attachment_cache_dir()
            .join(".thumbs")
            .join(format!("{name}_{max_dim}_v2.jpg"))
    }

    pub fn read_cached_thumb_duration_label(&self, thumb_path: &Path) -> Option<String> {
        let dur_path = PathBuf::from(format!("{}.dur", thumb_path.display()));
        let raw = std::fs::read_to_string(dur_path).ok()?;
        let ms = raw.trim().parse::<i64>().ok()?;
        Attachment::format_duration_ms(ms)
    }

    pub fn resolve_local_attachment_path(&self, att: &Attachment) -> Option<PathBuf> {
        if let Some(ref lp) = att.local_file_path {
            let p = PathBuf::from(lp);
            if p.is_file() {
                return Some(p);
            }
        }
        if self.daemon.is_loopback_connection() {
            for cand in [att.uri_string.as_deref(), att.remote_path.as_deref()]
                .into_iter()
                .flatten()
            {
                let clean = cand
                    .strip_prefix("file://")
                    .unwrap_or(cand)
                    .split('?')
                    .next()
                    .unwrap_or(cand)
                    .trim();
                if clean.starts_with('/') && !clean.starts_with("/v1/attachments/") {
                    let p = PathBuf::from(clean);
                    if p.is_file() {
                        return Some(p);
                    }
                }
            }
            if let Some(home) = dirs::home_dir() {
                let raw = att
                    .remote_path
                    .as_deref()
                    .or(att.uri_string.as_deref())
                    .unwrap_or("");
                let fname = raw
                    .split('?')
                    .next()
                    .unwrap_or(raw)
                    .rsplit('/')
                    .next()
                    .unwrap_or("");
                if !fname.is_empty() && fname != "." && fname != ".." {
                    let up = home.join(".milo").join("uploads").join(fname);
                    if up.is_file() {
                        return Some(up);
                    }
                }
            }
        }
        let cached = self.attachment_cache_path(att);
        if cached.is_file()
            && std::fs::metadata(&cached)
                .map(|m| m.len() > 0)
                .unwrap_or(false)
        {
            return Some(cached);
        }
        None
    }

    pub fn refresh_staged_attachments_ui(self: &Rc<Self>, is_bot: bool) {
        if is_bot {
            if let Some(bv) = self.bot_view.borrow().as_ref() {
                bv.refresh_attachments_bar(self);
            }
        } else if let Some(cv) = self.chat_view.borrow().as_ref() {
            cv.refresh_attachments_bar(self);
        }
    }

    pub fn start_attachment_upload(
        self: &Rc<Self>,
        is_bot: bool,
        scope_key: String,
        path: PathBuf,
    ) {
        let name = path
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("attachment")
            .to_string();
        let kind = Attachment::classify_kind_for_path(&path);
        let size_bytes = std::fs::metadata(&path).map(|m| m.len() as i64).unwrap_or(0);
        let att_id = format!("att_{}", uuid::Uuid::new_v4().simple());
        let upload_id = format!("up_{}", uuid::Uuid::new_v4().simple());

        if size_bytes > 512 * 1024 * 1024 {
            let failed = Attachment {
                id: att_id,
                kind,
                name: name.clone(),
                size_bytes,
                upload_status: AttachmentUploadStatus::Failed,
                upload_error: Some(t("超过 512 MB 大小上限", "Exceeds 512 MB limit").into()),
                local_file_path: Some(path.display().to_string()),
                ..Default::default()
            };
            {
                let mut st = self.state.borrow_mut();
                let map = if is_bot {
                    &mut st.bot_staged_attachments
                } else {
                    &mut st.staged_attachments
                };
                map.entry(scope_key).or_default().push(failed);
            }
            self.refresh_staged_attachments_ui(is_bot);
            self.show_toast(&if is_english() {
                format!("Attachment \"{name}\" exceeds 512 MB limit")
            } else {
                format!("附件「{name}」超过 512 MB 大小上限")
            });
            return;
        }

        let staged = Attachment {
            id: att_id.clone(),
            kind: kind.clone(),
            name: name.clone(),
            size_bytes,
            upload_status: AttachmentUploadStatus::Uploading,
            upload_progress: 0.02,
            uploaded_bytes: 0,
            upload_error: None,
            upload_id: Some(upload_id.clone()),
            local_file_path: Some(path.display().to_string()),
            ..Default::default()
        };
        {
            let mut st = self.state.borrow_mut();
            let map = if is_bot {
                &mut st.bot_staged_attachments
            } else {
                &mut st.staged_attachments
            };
            map.entry(scope_key).or_default().push(staged);
        }
        self.refresh_staged_attachments_ui(is_bot);
        self.begin_upload_task(is_bot, att_id, name, kind, path, upload_id);
    }

    pub fn retry_attachment_upload(self: &Rc<Self>, is_bot: bool, att: Attachment) {
        let Some(local_path) = att.local_file_path.clone().map(PathBuf::from) else {
            self.show_toast(t(
                "找不到本地附件文件，无法重试",
                "Local attachment file not found; cannot retry",
            ));
            return;
        };
        let upload_id = format!("up_{}", uuid::Uuid::new_v4().simple());
        self.state.borrow_mut().mutate_staged_attachment(&att.id, |a| {
            a.upload_status = AttachmentUploadStatus::Uploading;
            a.upload_progress = 0.02;
            a.uploaded_bytes = 0;
            a.upload_error = None;
            a.upload_id = Some(upload_id.clone());
        });
        self.refresh_staged_attachments_ui(is_bot);
        self.begin_upload_task(is_bot, att.id, att.name, att.kind, local_path, upload_id);
    }

    pub fn cancel_attachment_upload(self: &Rc<Self>, is_bot: bool, attachment_id: &str) {
        if let Some((flag, upload_id)) = self.upload_cancels.borrow_mut().remove(attachment_id) {
            flag.store(true, Ordering::Relaxed);
            self.daemon.abort_attachment_upload(upload_id);
        }
        {
            let mut st = self.state.borrow_mut();
            let map = if is_bot {
                &mut st.bot_staged_attachments
            } else {
                &mut st.staged_attachments
            };
            for list in map.values_mut() {
                list.retain(|x| x.id != attachment_id);
            }
        }
        self.refresh_staged_attachments_ui(is_bot);
    }

    fn begin_upload_task(
        self: &Rc<Self>,
        is_bot: bool,
        att_id: String,
        att_name: String,
        kind: String,
        path: PathBuf,
        upload_id: String,
    ) {
        let cancel = Arc::new(AtomicBool::new(false));
        let previous = self.upload_cancels.borrow_mut()
            .insert(att_id.clone(), (cancel.clone(), upload_id.clone()));
        if let Some((flag, old_id)) = previous {
            flag.store(true, Ordering::Relaxed);
            self.daemon.abort_attachment_upload(old_id);
        }

        let (prog_tx, mut prog_rx) = tokio::sync::mpsc::unbounded_channel::<(i64, i64)>();
        let on_progress: Arc<dyn Fn(i64, i64) + Send + Sync> = Arc::new(move |sent, total| {
            let _ = prog_tx.send((sent, total));
        });
        let rx = self
            .daemon
            .upload_attachment_with_progress(path, kind, upload_id.clone(), cancel, on_progress);

        let c_prog = self.clone();
        let aid_prog = att_id.clone();
        let progress_id = upload_id.clone();
        glib::MainContext::default().spawn_local(async move {
            while let Some((sent, total)) = prog_rx.recv().await {
                if !current_upload(c_prog.upload_cancels.borrow().get(&aid_prog), &progress_id) {
                    return;
                }
                let mut latest = (sent, total);
                while let Ok(next) = prog_rx.try_recv() {
                    latest = next;
                }
                let (s, t) = latest;
                let ratio = if t > 0 {
                    (s as f64 / t as f64).clamp(0.02, 1.0)
                } else {
                    0.05
                };
                let scope_bot = {
                    c_prog.state.borrow_mut().mutate_staged_attachment(&aid_prog, |a| {
                        if matches!(
                            a.upload_status,
                            AttachmentUploadStatus::Uploading | AttachmentUploadStatus::Preparing
                        ) {
                            a.upload_progress = ratio;
                            a.uploaded_bytes = s;
                            if t > 0 && a.size_bytes <= 0 {
                                a.size_bytes = t;
                            }
                        }
                    })
                };
                if let Some(scope_bot) = scope_bot {
                    c_prog.refresh_staged_attachments_ui(scope_bot);
                }
            }
        });

        let c_done = self.clone();
        let aid_done = att_id;
        glib::MainContext::default().spawn_local(async move {
            let outcome = rx.await;
            if !current_upload(c_done.upload_cancels.borrow().get(&aid_done), &upload_id) {
                return;
            }
            c_done.upload_cancels.borrow_mut().remove(&aid_done);
            match outcome {
                Ok(Ok(up)) => {
                    c_done.state.borrow_mut().mutate_staged_attachment(&aid_done, |a| {
                        // Protocol alignment: uriString = daemon localPath, remotePath = /v1/attachments/<file>
                        a.uri_string = Some(up.local_path.clone());
                        a.remote_path = Some(up.download_path.clone());
                        if up.size_bytes > 0 {
                            a.size_bytes = up.size_bytes;
                        }
                        if !up.mime_type.is_empty() {
                            a.mime_type = Some(up.mime_type.clone());
                        }
                        a.upload_status = AttachmentUploadStatus::Uploaded;
                        a.upload_progress = 1.0;
                        a.uploaded_bytes = up.size_bytes;
                        a.upload_error = None;
                    });
                    c_done.refresh_staged_attachments_ui(is_bot);
                }
                Ok(Err(e)) if e == "CANCELLED" => {}
                Ok(Err(e)) => {
                    c_done.state.borrow_mut().mutate_staged_attachment(&aid_done, |a| {
                        a.upload_status = AttachmentUploadStatus::Failed;
                        a.upload_progress = 0.0;
                        a.upload_error = Some(e.clone());
                    });
                    c_done.refresh_staged_attachments_ui(is_bot);
                    c_done.show_toast(&if is_english() {
                        format!("Failed to upload \"{att_name}\": {e}")
                    } else {
                        format!("附件「{att_name}」上传失败：{e}")
                    });
                }
                Err(_) => {
                    c_done.state.borrow_mut().mutate_staged_attachment(&aid_done, |a| {
                        a.upload_status = AttachmentUploadStatus::Failed;
                        a.upload_progress = 0.0;
                        a.upload_error = Some(
                            t("上传连接中断", "Upload connection interrupted").into(),
                        );
                    });
                    c_done.refresh_staged_attachments_ui(is_bot);
                }
            }
        });
    }

    pub fn save_attachment_as(self: &Rc<Self>, att: Attachment) {
        let initial_name = if att.name.trim().is_empty() {
            "attachment".to_string()
        } else {
            att.name.clone()
        };
        let dlg = FileDialog::builder()
            .title(t("另存为", "Save As"))
            .initial_name(&initial_name)
            .build();
        let c = self.clone();
        dlg.save(
            Some(&self.window),
            gtk4::gio::Cancellable::NONE,
            move |res| {
                if let Ok(file) = res {
                    if let Some(dest) = file.path() {
                        if let Some(local) = c.resolve_local_attachment_path(&att) {
                            let (tx, rx) = tokio::sync::oneshot::channel::<Result<(), String>>();
                            let dest_copy = dest.clone();
                            std::thread::spawn(move || {
                                let r = std::fs::copy(&local, &dest_copy)
                                    .map(|_| ())
                                    .map_err(|e| e.to_string());
                                let _ = tx.send(r);
                            });
                            let c2 = c.clone();
                            glib::MainContext::default().spawn_local(async move {
                                match rx.await {
                                    Ok(Ok(())) => c2.show_toast(&format!(
                                        "{}{}",
                                        t("已保存到 ", "Saved to "),
                                        dest.display()
                                    )),
                                    Ok(Err(e)) => c2.show_toast(&format!(
                                        "{}{e}",
                                        t("保存失败：", "Save failed: ")
                                    )),
                                    Err(_) => {}
                                }
                            });
                            return;
                        }
                        let source_ref = att
                            .remote_path
                            .clone()
                            .or_else(|| att.uri_string.clone())
                            .unwrap_or_else(|| att.name.clone());
                        c.show_toast(&if is_english() {
                            format!("Downloading \"{}\"…", att.name)
                        } else {
                            format!("正在下载「{}」…", att.name)
                        });
                        let cache_dest = c.attachment_cache_path(&att);
                        let rx = c.daemon.download_attachment_future(source_ref, cache_dest);
                        let c2 = c.clone();
                        glib::MainContext::default().spawn_local(async move {
                            match rx.await {
                                Ok(Ok(downloaded)) => {
                                    let (tx_cp, rx_cp) =
                                        tokio::sync::oneshot::channel::<Result<(), String>>();
                                    let dest_copy = dest.clone();
                                    std::thread::spawn(move || {
                                        let r = std::fs::copy(&downloaded, &dest_copy)
                                            .map(|_| ())
                                            .map_err(|e| e.to_string());
                                        let _ = tx_cp.send(r);
                                    });
                                    match rx_cp.await {
                                        Ok(Ok(())) => c2.show_toast(&format!(
                                            "{}{}",
                                            t("已保存到 ", "Saved to "),
                                            dest.display()
                                        )),
                                        Ok(Err(e)) => c2.show_toast(&format!(
                                            "{}{e}",
                                            t("保存失败：", "Save failed: ")
                                        )),
                                        Err(_) => {}
                                    }
                                }
                                Ok(Err(e)) => c2.show_toast(&format!(
                                    "{}{e}",
                                    t("下载失败：", "Download failed: ")
                                )),
                                Err(_) => c2.show_toast(t("下载已取消", "Download cancelled")),
                            }
                        });
                    }
                }
            },
        );
    }

    pub fn open_attachment_preview(self: &Rc<Self>, att: Attachment) {
        self.open_attachment_gallery(vec![att], 0);
    }

    /// Unified modal preview gallery for images (with zoom), videos/audio (inline GTK4 Video autoplay),
    /// text/code files (monospace TextView + Copy + Wrap toggle), and generic files (Open / Reveal / Save As).
    pub fn open_attachment_gallery(
        self: &Rc<Self>,
        attachments: Vec<Attachment>,
        initial_index: usize,
    ) {
        if attachments.is_empty() {
            return;
        }
        let items = Rc::new(attachments);
        let start_idx = initial_index.min(items.len().saturating_sub(1));
        let cur_idx = Rc::new(RefCell::new(start_idx));
        let render_gen = Rc::new(RefCell::new(0u64));
        let zoom_pct = Rc::new(RefCell::new(0u32)); // 0 = Fit, 50..=400 = explicit zoom %
        let wrap_lines = Rc::new(RefCell::new(true));
        let active_video: Rc<RefCell<Option<Video>>> = Rc::new(RefCell::new(None));
        let active_picture: Rc<RefCell<Option<Picture>>> = Rc::new(RefCell::new(None));
        let active_image_scroll: Rc<RefCell<Option<ScrolledWindow>>> = Rc::new(RefCell::new(None));
        let active_text_view: Rc<RefCell<Option<TextView>>> = Rc::new(RefCell::new(None));
        let active_text_content: Rc<RefCell<Option<String>>> = Rc::new(RefCell::new(None));
        let active_local_path: Rc<RefCell<Option<PathBuf>>> = Rc::new(RefCell::new(None));

        let win = Window::builder()
            .transient_for(&self.window)
            .modal(true)
            .title(&items[start_idx].name)
            .default_width(940)
            .default_height(680)
            .build();
        win.add_css_class("milo-window");
        let modal_hb = HeaderBar::new();
        modal_hb.add_css_class("milo-titlebar");
        win.set_titlebar(Some(&modal_hb));
        attach_escape_to_close(&win);

        let root = GtkBox::new(Orientation::Vertical, 10);
        root.set_margin_top(14);
        root.set_margin_bottom(14);
        root.set_margin_start(16);
        root.set_margin_end(16);

        // Header row: title + meta + prev/counter/next + close
        let header = GtkBox::new(Orientation::Horizontal, 8);
        let title_col = GtkBox::new(Orientation::Vertical, 2);
        title_col.set_hexpand(true);
        let title_lbl = Label::new(Some(&items[start_idx].name));
        title_lbl.add_css_class("milo-title");
        title_lbl.set_xalign(0.0);
        title_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
        title_col.append(&title_lbl);

        let meta_lbl = Label::new(None);
        meta_lbl.add_css_class("milo-muted");
        meta_lbl.set_xalign(0.0);
        title_col.append(&meta_lbl);
        header.append(&title_col);

        let prev_btn = Button::with_label("‹");
        prev_btn.add_css_class("milo-pill-btn");
        prev_btn.set_valign(Align::Center);
        let counter_lbl = Label::new(None);
        counter_lbl.add_css_class("milo-muted");
        counter_lbl.set_valign(Align::Center);
        let next_btn = Button::with_label("›");
        next_btn.add_css_class("milo-pill-btn");
        next_btn.set_valign(Align::Center);
        if items.len() > 1 {
            header.append(&prev_btn);
            header.append(&counter_lbl);
            header.append(&next_btn);
        }

        let close_btn = Button::with_label(t("关闭", "Close"));
        close_btn.add_css_class("milo-pill-btn");
        close_btn.set_valign(Align::Center);
        let w_cl = win.downgrade();
        close_btn.connect_clicked(move |_| {
            if let Some(w) = w_cl.upgrade() {
                w.close();
            }
        });
        header.append(&close_btn);
        root.append(&header);

        // Secondary toolbar: Zoom controls (image) / Copy & Wrap (text) + Save As / Folder / Open Externally
        let toolbar = GtkBox::new(Orientation::Horizontal, 8);

        let zoom_box = GtkBox::new(Orientation::Horizontal, 6);
        let zoom_out_btn = Button::with_label("−");
        zoom_out_btn.add_css_class("milo-chip-btn");
        let zoom_val_lbl = Label::new(Some(t("适应", "Fit")));
        zoom_val_lbl.add_css_class("milo-muted");
        let zoom_in_btn = Button::with_label("+");
        zoom_in_btn.add_css_class("milo-chip-btn");
        let zoom_fit_btn = Button::with_label(t("适应窗口", "Fit"));
        zoom_fit_btn.add_css_class("milo-chip-btn");
        zoom_box.append(&zoom_out_btn);
        zoom_box.append(&zoom_val_lbl);
        zoom_box.append(&zoom_in_btn);
        zoom_box.append(&zoom_fit_btn);
        zoom_box.set_visible(false);
        toolbar.append(&zoom_box);

        let text_tools_box = GtkBox::new(Orientation::Horizontal, 6);
        let copy_text_btn = Button::with_label(t("复制内容", "Copy"));
        copy_text_btn.add_css_class("milo-chip-btn");
        let wrap_toggle_btn = Button::with_label(t("自动换行：开", "Wrap: On"));
        wrap_toggle_btn.add_css_class("milo-chip-btn");
        text_tools_box.append(&copy_text_btn);
        text_tools_box.append(&wrap_toggle_btn);
        text_tools_box.set_visible(false);
        toolbar.append(&text_tools_box);

        let spacer = GtkBox::new(Orientation::Horizontal, 0);
        spacer.set_hexpand(true);
        toolbar.append(&spacer);

        let save_btn = Button::with_label(t("另存为…", "Save As…"));
        save_btn.add_css_class("milo-pill-btn");
        toolbar.append(&save_btn);

        let folder_btn = Button::with_label(t("打开目录", "Show in Folder"));
        folder_btn.add_css_class("milo-pill-btn");
        toolbar.append(&folder_btn);

        let open_btn = Button::with_label(t("系统打开", "Open Externally"));
        open_btn.add_css_class("milo-pill-btn");
        toolbar.append(&open_btn);
        root.append(&toolbar);

        let status_lbl = Label::new(None);
        status_lbl.add_css_class("milo-muted");
        status_lbl.set_visible(false);
        root.append(&status_lbl);

        let stage_box = GtkBox::new(Orientation::Vertical, 0);
        stage_box.set_hexpand(true);
        stage_box.set_vexpand(true);
        root.append(&stage_box);

        // Helper to apply zoom scale to active Picture (using true intrinsic paintable size)
        let apply_zoom: Rc<dyn Fn()> = {
            let zoom_pct = zoom_pct.clone();
            let zoom_val_lbl = zoom_val_lbl.clone();
            let active_picture = active_picture.clone();
            let active_image_scroll = active_image_scroll.clone();
            Rc::new(move || {
                let pct = *zoom_pct.borrow();
                if pct == 0 {
                    zoom_val_lbl.set_text(t("适应", "Fit"));
                    if let Some(sc) = active_image_scroll.borrow().as_ref() {
                        sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Never);
                    }
                    if let Some(pic) = active_picture.borrow().as_ref() {
                        pic.set_can_shrink(true);
                        pic.set_size_request(-1, -1);
                    }
                } else {
                    zoom_val_lbl.set_text(&format!("{pct}%"));
                    if let Some(sc) = active_image_scroll.borrow().as_ref() {
                        sc.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Automatic);
                    }
                    if let Some(pic) = active_picture.borrow().as_ref() {
                        let (nat_w, nat_h) = pic
                            .paintable()
                            .map(|p| (p.intrinsic_width(), p.intrinsic_height()))
                            .filter(|(w, h)| *w > 0 && *h > 0)
                            .unwrap_or((880, 560));
                        let scale = pct as f64 / 100.0;
                        let target_w = ((nat_w as f64) * scale).round().clamp(64.0, 8192.0) as i32;
                        let target_h = ((nat_h as f64) * scale).round().clamp(64.0, 8192.0) as i32;
                        pic.set_can_shrink(false);
                        pic.set_size_request(target_w, target_h);
                    }
                }
            })
        };

        // Helper to stop any active GTK4 Video stream cleanly
        let stop_active_video: Rc<dyn Fn()> = {
            let active_video = active_video.clone();
            Rc::new(move || {
                if let Some(v) = active_video.borrow_mut().take() {
                    if let Some(stream) = v.media_stream() {
                        stream.pause();
                    }
                    v.set_file(None::<&gtk4::gio::File>);
                }
            })
        };

        // Render resolved local file into stage_box according to media/file category
        let render_resolved: Rc<dyn Fn(&Attachment, &Path)> = {
            let ctrl = self.clone();
            let stage_box = stage_box.clone();
            let status_lbl = status_lbl.clone();
            let zoom_box = zoom_box.clone();
            let text_tools_box = text_tools_box.clone();
            let wrap_lines = wrap_lines.clone();
            let active_video = active_video.clone();
            let active_picture = active_picture.clone();
            let active_image_scroll = active_image_scroll.clone();
            let active_text_view = active_text_view.clone();
            let active_text_content = active_text_content.clone();
            let active_local_path = active_local_path.clone();
            let apply_zoom = apply_zoom.clone();
            Rc::new(move |att: &Attachment, local: &Path| {
                *active_local_path.borrow_mut() = Some(local.to_path_buf());
                clear_box(&stage_box);
                status_lbl.set_visible(false);
                *active_picture.borrow_mut() = None;
                *active_image_scroll.borrow_mut() = None;
                *active_text_view.borrow_mut() = None;
                *active_text_content.borrow_mut() = None;

                if att.is_image() {
                    zoom_box.set_visible(true);
                    text_tools_box.set_visible(false);
                    let pic = Picture::for_filename(local);
                    pic.set_content_fit(ContentFit::Contain);
                    pic.set_can_shrink(true);
                    pic.set_hexpand(true);
                    pic.set_vexpand(true);
                    let scroll = ScrolledWindow::new();
                    scroll.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Never);
                    scroll.set_hexpand(true);
                    scroll.set_vexpand(true);
                    scroll.set_child(Some(&pic));
                    stage_box.append(&scroll);
                    *active_image_scroll.borrow_mut() = Some(scroll);
                    *active_picture.borrow_mut() = Some(pic);
                    apply_zoom();
                } else if att.is_video() || att.is_audio() {
                    zoom_box.set_visible(false);
                    text_tools_box.set_visible(false);
                    let video = Video::new();
                    video.set_autoplay(true);
                    video.set_hexpand(true);
                    video.set_vexpand(true);
                    video.set_filename(Some(local));
                    stage_box.append(&video);
                    *active_video.borrow_mut() = Some(video);
                } else if att.is_text_previewable() {
                    zoom_box.set_visible(false);
                    text_tools_box.set_visible(true);
                    const MAX_PREVIEW_BYTES: usize = 256 * 1024;
                    let file_len = std::fs::metadata(local).map(|m| m.len() as usize).unwrap_or(0);
                    let truncated = file_len > MAX_PREVIEW_BYTES;
                    let content = std::fs::File::open(local)
                        .ok()
                        .and_then(|f| {
                            use std::io::Read;
                            let mut buf = Vec::with_capacity(file_len.min(MAX_PREVIEW_BYTES));
                            let _ = f.take(MAX_PREVIEW_BYTES as u64).read_to_end(&mut buf);
                            Some(String::from_utf8_lossy(&buf).into_owned())
                        })
                        .unwrap_or_default();

                    if truncated {
                        let banner = Label::new(Some(t("仅预览前 256 KB", "Previewing first 256 KB")));
                        banner.add_css_class("milo-muted");
                        banner.set_xalign(0.0);
                        stage_box.append(&banner);
                    }
                    let tv = TextView::new();
                    tv.add_css_class("milo-text-preview");
                    tv.set_editable(false);
                    tv.set_cursor_visible(false);
                    tv.set_monospace(true);
                    tv.set_left_margin(12);
                    tv.set_right_margin(12);
                    tv.set_top_margin(10);
                    tv.set_bottom_margin(10);
                    tv.set_wrap_mode(if *wrap_lines.borrow() {
                        WrapMode::WordChar
                    } else {
                        WrapMode::None
                    });
                    tv.buffer().set_text(&content);
                    let scroll = ScrolledWindow::new();
                    scroll.set_hexpand(true);
                    scroll.set_vexpand(true);
                    scroll.set_child(Some(&tv));
                    stage_box.append(&scroll);
                    *active_text_view.borrow_mut() = Some(tv);
                    *active_text_content.borrow_mut() = Some(content);
                } else {
                    zoom_box.set_visible(false);
                    text_tools_box.set_visible(false);
                    let card = GtkBox::new(Orientation::Vertical, 10);
                    card.add_css_class("milo-card-flat");
                    card.set_halign(Align::Center);
                    card.set_valign(Align::Center);
                    card.set_margin_top(24);
                    card.set_margin_bottom(24);
                    let pal = ctrl.palette();
                    card.append(&icon_widget(MiloIcon::File, 36, Some(&pal.accent), 1.8));
                    let name_l = Label::new(Some(&att.name));
                    name_l.add_css_class("milo-title");
                    card.append(&name_l);
                    let path_l = Label::new(Some(&local.display().to_string()));
                    path_l.add_css_class("milo-muted");
                    path_l.set_selectable(true);
                    card.append(&path_l);

                    let btn_row = GtkBox::new(Orientation::Horizontal, 8);
                    btn_row.set_halign(Align::Center);
                    let open_now = Button::with_label(t("用默认应用打开", "Open Externally"));
                    open_now.add_css_class("milo-pill-btn");
                    let c_op = ctrl.clone();
                    let p_op = local.to_path_buf();
                    open_now.connect_clicked(move |_| c_op.open_local_file_safely(&p_op));
                    btn_row.append(&open_now);

                    let reveal_now = Button::with_label(t("在文件管理器中显示", "Show in Folder"));
                    reveal_now.add_css_class("milo-pill-btn");
                    let c_rv = ctrl.clone();
                    let p_rv = local.to_path_buf();
                    reveal_now.connect_clicked(move |_| c_rv.reveal_local_file_in_folder(&p_rv));
                    btn_row.append(&reveal_now);
                    card.append(&btn_row);
                    stage_box.append(&card);
                }
            })
        };

        // Load item at `cur_idx`
        let load_current: Rc<dyn Fn()> = {
            let ctrl = self.clone();
            let items = items.clone();
            let cur_idx = cur_idx.clone();
            let render_gen = render_gen.clone();
            let zoom_pct = zoom_pct.clone();
            let win_weak = win.downgrade();
            let title_lbl = title_lbl.clone();
            let meta_lbl = meta_lbl.clone();
            let prev_btn = prev_btn.clone();
            let next_btn = next_btn.clone();
            let counter_lbl = counter_lbl.clone();
            let status_lbl = status_lbl.clone();
            let stage_box = stage_box.clone();
            let zoom_box = zoom_box.clone();
            let text_tools_box = text_tools_box.clone();
            let active_local_path = active_local_path.clone();
            let stop_active_video = stop_active_video.clone();
            let render_resolved = render_resolved.clone();

            Rc::new(move || {
                stop_active_video();
                *zoom_pct.borrow_mut() = 0;
                *active_local_path.borrow_mut() = None;
                let gen = {
                    let mut g = render_gen.borrow_mut();
                    *g += 1;
                    *g
                };
                let idx = *cur_idx.borrow();
                let att = items[idx].clone();
                if let Some(w) = win_weak.upgrade() {
                    w.set_title(Some(&att.name));
                }
                title_lbl.set_text(&att.name);
                let mut meta_parts = vec![att.inferred_extension()];
                if let Some(sz) = att.formatted_size_label() {
                    meta_parts.push(sz);
                }
                if let Some(ref mt) = att.mime_type {
                    if !mt.is_empty() {
                        meta_parts.push(mt.clone());
                    }
                }
                meta_lbl.set_text(&meta_parts.join(" · "));
                if items.len() > 1 {
                    counter_lbl.set_text(&format!("{} / {}", idx + 1, items.len()));
                    prev_btn.set_sensitive(idx > 0);
                    next_btn.set_sensitive(idx + 1 < items.len());
                }

                if let Some(local) = ctrl.resolve_local_attachment_path(&att) {
                    render_resolved(&att, &local);
                    return;
                }

                clear_box(&stage_box);
                zoom_box.set_visible(false);
                text_tools_box.set_visible(false);
                status_lbl.set_text(t("正在从宿主机下载附件…", "Downloading attachment from host…"));
                status_lbl.set_visible(true);

                let source_ref = att
                    .remote_path
                    .clone()
                    .or_else(|| att.uri_string.clone())
                    .unwrap_or_else(|| att.name.clone());
                let dest = ctrl.attachment_cache_path(&att);
                let rx = ctrl.daemon.download_attachment_future(source_ref, dest);
                let render_gen_c = render_gen.clone();
                let st_c = status_lbl.clone();
                let render_c = render_resolved.clone();
                glib::MainContext::default().spawn_local(async move {
                    match rx.await {
                        Ok(Ok(path)) => {
                            if *render_gen_c.borrow() == gen {
                                render_c(&att, &path);
                            }
                        }
                        Ok(Err(e)) => {
                            if *render_gen_c.borrow() == gen {
                                st_c.set_text(&format!("{}{e}", t("加载失败：", "Load failed: ")));
                            }
                        }
                        Err(_) => {
                            if *render_gen_c.borrow() == gen {
                                st_c.set_text(t("加载已取消", "Load cancelled"));
                            }
                        }
                    }
                });
            })
        };

        // Wire toolbar & gallery controls
        {
            let cur_idx = cur_idx.clone();
            let load_current = load_current.clone();
            prev_btn.connect_clicked(move |_| {
                let mut i = cur_idx.borrow_mut();
                if *i > 0 {
                    *i -= 1;
                    drop(i);
                    load_current();
                }
            });
        }
        {
            let cur_idx = cur_idx.clone();
            let total = items.len();
            let load_current = load_current.clone();
            next_btn.connect_clicked(move |_| {
                let mut i = cur_idx.borrow_mut();
                if *i + 1 < total {
                    *i += 1;
                    drop(i);
                    load_current();
                }
            });
        }
        {
            let zoom_pct = zoom_pct.clone();
            let apply_zoom = apply_zoom.clone();
            zoom_out_btn.connect_clicked(move |_| {
                let mut z = zoom_pct.borrow_mut();
                *z = if *z == 0 { 75 } else { z.saturating_sub(25).max(50) };
                drop(z);
                apply_zoom();
            });
        }
        {
            let zoom_pct = zoom_pct.clone();
            let apply_zoom = apply_zoom.clone();
            zoom_in_btn.connect_clicked(move |_| {
                let mut z = zoom_pct.borrow_mut();
                *z = if *z == 0 { 150 } else { (*z + 50).min(400) };
                drop(z);
                apply_zoom();
            });
        }
        {
            let zoom_pct = zoom_pct.clone();
            let apply_zoom = apply_zoom.clone();
            zoom_fit_btn.connect_clicked(move |_| {
                *zoom_pct.borrow_mut() = 0;
                apply_zoom();
            });
        }
        {
            let ctrl = self.clone();
            let active_text_content = active_text_content.clone();
            copy_text_btn.connect_clicked(move |_| {
                if let Some(txt) = active_text_content.borrow().as_ref() {
                    ctrl.copy_to_clipboard(txt, t("已复制文件内容", "Copied file content"));
                }
            });
        }
        {
            let wrap_lines = wrap_lines.clone();
            let active_text_view = active_text_view.clone();
            let btn_ref = wrap_toggle_btn.clone();
            wrap_toggle_btn.connect_clicked(move |_| {
                let next = {
                    let mut w = wrap_lines.borrow_mut();
                    *w = !*w;
                    *w
                };
                btn_ref.set_label(if next {
                    t("自动换行：开", "Wrap: On")
                } else {
                    t("自动换行：关", "Wrap: Off")
                });
                if let Some(tv) = active_text_view.borrow().as_ref() {
                    tv.set_wrap_mode(if next {
                        WrapMode::WordChar
                    } else {
                        WrapMode::None
                    });
                }
            });
        }
        {
            let ctrl = self.clone();
            let items = items.clone();
            let cur_idx = cur_idx.clone();
            save_btn.connect_clicked(move |_| {
                let att = items[*cur_idx.borrow()].clone();
                ctrl.save_attachment_as(att);
            });
        }
        {
            let ctrl = self.clone();
            let active_local_path = active_local_path.clone();
            folder_btn.connect_clicked(move |_| {
                if let Some(local) = active_local_path.borrow().as_ref() {
                    ctrl.reveal_local_file_in_folder(local);
                } else {
                    ctrl.show_toast(t("附件仍在下载中，请稍候", "Attachment is still downloading, please wait"));
                }
            });
        }
        {
            let ctrl = self.clone();
            let active_local_path = active_local_path.clone();
            open_btn.connect_clicked(move |_| {
                if let Some(local) = active_local_path.borrow().as_ref() {
                    ctrl.open_local_file_safely(local);
                } else {
                    ctrl.show_toast(t("附件仍在下载中，请稍候", "Attachment is still downloading, please wait"));
                }
            });
        }

        // Keyboard shortcuts: Esc close, Left/Right navigate, Space play/pause video, +/-/0 zoom image
        let key_ctrl = EventControllerKey::new();
        {
            let win_k = win.downgrade();
            let cur_idx = cur_idx.clone();
            let total = items.len();
            let load_current = load_current.clone();
            let active_video = active_video.clone();
            let active_picture = active_picture.clone();
            let zoom_pct = zoom_pct.clone();
            let apply_zoom = apply_zoom.clone();
            key_ctrl.connect_key_pressed(move |_, key, _, _| match key {
                gdk::Key::Escape => {
                    if let Some(w) = win_k.upgrade() {
                        w.close();
                    }
                    glib::Propagation::Stop
                }
                gdk::Key::Left if total > 1 => {
                    let mut i = cur_idx.borrow_mut();
                    if *i > 0 {
                        *i -= 1;
                        drop(i);
                        load_current();
                    }
                    glib::Propagation::Stop
                }
                gdk::Key::Right if total > 1 => {
                    let mut i = cur_idx.borrow_mut();
                    if *i + 1 < total {
                        *i += 1;
                        drop(i);
                        load_current();
                    }
                    glib::Propagation::Stop
                }
                gdk::Key::space => {
                    if let Some(v) = active_video.borrow().as_ref() {
                        if let Some(stream) = v.media_stream() {
                            if stream.is_playing() {
                                stream.pause();
                            } else {
                                stream.play();
                            }
                            return glib::Propagation::Stop;
                        }
                    }
                    glib::Propagation::Proceed
                }
                gdk::Key::plus | gdk::Key::equal | gdk::Key::KP_Add
                    if active_picture.borrow().is_some() =>
                {
                    let mut z = zoom_pct.borrow_mut();
                    *z = if *z == 0 { 150 } else { (*z + 50).min(400) };
                    drop(z);
                    apply_zoom();
                    glib::Propagation::Stop
                }
                gdk::Key::minus | gdk::Key::KP_Subtract
                    if active_picture.borrow().is_some() =>
                {
                    let mut z = zoom_pct.borrow_mut();
                    *z = if *z == 0 { 75 } else { z.saturating_sub(25).max(50) };
                    drop(z);
                    apply_zoom();
                    glib::Propagation::Stop
                }
                gdk::Key::_0 | gdk::Key::KP_0 if active_picture.borrow().is_some() => {
                    *zoom_pct.borrow_mut() = 0;
                    apply_zoom();
                    glib::Propagation::Stop
                }
                _ => glib::Propagation::Proceed,
            });
        }
        win.add_controller(key_ctrl);

        // Stop media playback and cancel any in-flight downloads cleanly when preview closes
        {
            let stop_v = stop_active_video.clone();
            let render_gen_cl = render_gen.clone();
            win.connect_close_request(move |_| {
                *render_gen_cl.borrow_mut() += 1;
                stop_v();
                glib::Propagation::Proceed
            });
        }

        win.set_child(Some(&root));
        win.present();
        load_current();
    }

    pub fn handle_deep_link(self: &Rc<Self>, uri: &str) {
        if !PairingOffer::is_offer_uri(uri) {
            return;
        }
        match PairingOffer::decode_uri(uri, true) {
            Ok(offer) => {
                modals::open_pair_confirm_dialog(self, offer, uri.to_string());
            }
            Err(e) => {
                self.show_toast(&format!("{}{e}", t("配对链接无效：", "Invalid pairing link: ")));
            }
        }
    }

    pub fn withdraw_notification(&self, id: &str) {
        if let Some(app) = self.window.application() {
            app.withdraw_notification(id);
        }
    }

    /// Deep-links from a clicked desktop `gio::Notification` or in-app banner directly to the
    /// exact Bot DM / Group Topic / SideChat, Chat session, or Settings Hosts tab.
    pub fn open_notification_target(self: &Rc<Self>, note: &NotifyEvent) -> bool {
        if !note.is_navigable() {
            self.window.present();
            return false;
        }
        let target_type = self.state.borrow().infer_notify_target_type(note);
        let nid = AppState::build_notify_id(
            target_type,
            &note.target_id,
            &note.topic_id,
            &note.side_chat_id,
        );
        self.withdraw_notification(&nid);
        match target_type {
            "device" => {
                self.state.borrow_mut().pending_notify_target = None;
                modals::open_settings_modal(self, SettingsCategory::Hosts);
                true
            }
            "bot" => {
                let target = self.state.borrow().bot_notify_target(note).map(|c| c.map(|c| c.id.clone()));
                let cid = match target {
                    Ok(Some(cid)) => cid,
                    Ok(None) => {
                        self.state.borrow_mut().pending_notify_target = Some(note.clone());
                        return false;
                    }
                    Err(()) => {
                        self.state.borrow_mut().pending_notify_target = None;
                        return false;
                    }
                };
                self.state.borrow_mut().pending_notify_target = None;
                let topic = (!note.topic_id.trim().is_empty()).then_some(note.topic_id.trim());
                let side = (!note.side_chat_id.trim().is_empty()).then_some(note.side_chat_id.trim());
                self.open_bot_conversation_with_scope_reset(&cid, topic, side, true);
                true
            }
            "session" => {
                let sid = note.target_id.trim();
                let exists = self
                    .state
                    .borrow()
                    .sessions
                    .iter()
                    .any(|s| s.id == sid);
                if !exists {
                    self.state.borrow_mut().pending_notify_target = Some(note.clone());
                    return false;
                }
                self.state.borrow_mut().pending_notify_target = None;
                self.select_session(sid);
                true
            }
            _ => {
                self.window.present();
                false
            }
        }
    }

    fn try_fulfill_pending_notify_target(self: &Rc<Self>) {
        let pending = self.state.borrow().pending_notify_target.clone();
        if let Some(note) = pending {
            self.open_notification_target(&note);
        }
    }

    // ========================================================================
    // High-level Navigation & Mutation Actions
    // ========================================================================

    pub fn send_bot_conv_mark_read(&self, req: BotMarkReadRequest) {
        let connected = self.state.borrow().connected;
        if connected {
            self.state
                .borrow_mut()
                .pending_bot_mark_reads
                .remove(&req.conversation_id);
            let mut body = json!({
                "conversationId": req.conversation_id,
                "clearAllScopes": req.clear_all_scopes,
            });
            if let Some(tid) = req.topic_id.filter(|s| !s.is_empty()) {
                body["topicId"] = json!(tid);
            }
            if let Some(sid) = req.side_chat_id.filter(|s| !s.is_empty()) {
                body["sideChatId"] = json!(sid);
            }
            self.daemon.fire_rpc("botConv.markRead", body);
        } else {
            self.state.borrow_mut().queue_bot_mark_read(req);
        }
    }

    pub fn flush_pending_bot_mark_reads(&self) {
        let pending = self
            .state
            .borrow_mut()
            .take_pending_bot_mark_reads_for_current_host();
        for req in pending {
            self.send_bot_conv_mark_read(req);
        }
    }

    pub fn mark_active_visible_targets_read(&self) -> bool {
        let (changed, mark_read_sess, withdraw_ids) =
            self.state.borrow_mut().mark_active_visible_targets_read();
        self.flush_pending_bot_mark_reads();
        if let Some(sid) = mark_read_sess {
            self.daemon
                .fire_rpc("session.markRead", json!({ "sessionId": sid }));
        }
        for nid in withdraw_ids {
            self.withdraw_notification(&nid);
        }
        changed
    }

    pub fn return_to_bot_chat(self: &Rc<Self>) {
        {
            let mut st = self.state.borrow_mut();
            st.bot_view_mode = BotViewMode::Chat;
        }
        self.mark_active_visible_targets_read();
        self.refresh_all();
    }

    pub fn open_bot_conversation(self: &Rc<Self>, conv_id: &str) {
        self.open_bot_conversation_in_scope(conv_id, None, None);
    }

    pub fn open_bot_conversation_in_scope(
        self: &Rc<Self>,
        conv_id: &str,
        topic_id: Option<&str>,
        side_chat_id: Option<&str>,
    ) {
        self.open_bot_conversation_with_scope_reset(conv_id, topic_id, side_chat_id, false);
    }

    pub fn open_bot_conversation_with_scope_reset(
        self: &Rc<Self>,
        conv_id: &str,
        topic_id: Option<&str>,
        side_chat_id: Option<&str>,
        force_scope: bool,
    ) {
        let leaving_other_bot = {
            let st = self.state.borrow();
            st.active_bot_conv_id
                .as_deref()
                .map(|cur| cur != conv_id && st.is_bot_conv_actively_viewed(cur))
                .unwrap_or(false)
        };
        if leaving_other_bot {
            self.mark_active_visible_targets_read();
        }
        let (mark_req, sync_conv, withdraw_id) = {
            let mut st = self.state.borrow_mut();
            st.active_dock = ActiveDock::Bot;
            st.active_bot_conv_id = Some(conv_id.to_string());
            st.bot_view_mode = BotViewMode::Chat;
            let existing_wm_bubble = st
                .lookup_bot_read_watermark(conv_id)
                .map(|w| w.last_read_bubble_id.clone())
                .unwrap_or_default();
            let mut snapshot_for_wm: Option<(BotConversation, Option<String>, Option<String>)> =
                None;
            let mut changed = false;
            let mut watermark_advanced = false;
            let mut scope_changed = false;
            let mut sync_conv_out: Option<BotConversation> = None;
            let mut notif_id_out = AppState::build_notify_id("bot", conv_id, "", "");
            if let Some(cv) = st.bot_conversations.iter_mut().find(|x| x.id == conv_id) {
                if cv.kind == "GROUP" {
                    if let Some(tid) = topic_id {
                        if cv.topics.iter().any(|tp| tp.id == tid) {
                            if cv.active_topic_id.as_deref() != Some(tid) {
                                scope_changed = true;
                            }
                            cv.active_topic_id = Some(tid.to_string());
                            cv.active_side_chat_id = None;
                        }
                    }
                } else if force_scope || side_chat_id.is_some() {
                    let next_side = side_chat_id
                        .filter(|sid| cv.side_chats.iter().any(|sc| sc.id == *sid))
                        .map(|s| s.to_string());
                    if cv.active_side_chat_id != next_side {
                        scope_changed = true;
                    }
                    cv.active_side_chat_id = next_side;
                    cv.active_topic_id = None;
                }
                if cv.unread_count > 0 {
                    cv.unread_count = 0;
                    changed = true;
                }
                let mut active_tid = cv.active_topic_id.clone();
                let active_sid = cv.active_side_chat_id.clone();
                if cv.kind.eq_ignore_ascii_case("GROUP") {
                    let target_tp = if let Some(ref tid) = active_tid {
                        cv.topics.iter_mut().find(|t| &t.id == tid)
                    } else {
                        cv.topics.first_mut()
                    };
                    if let Some(tp) = target_tp {
                        active_tid = Some(tp.id.clone());
                        if tp.has_unread {
                            tp.has_unread = false;
                            changed = true;
                        }
                    }
                }
                if let Some(ref sid) = active_sid {
                    if let Some(sc) = cv.side_chats.iter_mut().find(|s| &s.id == sid) {
                        if sc.has_unread {
                            sc.has_unread = false;
                            changed = true;
                        }
                    }
                }
                let latest_id = crate::state::latest_bot_conv_bubble_id(cv);
                if !latest_id.is_empty() {
                    if cv.last_read_bubble_id != latest_id || existing_wm_bubble != latest_id {
                        watermark_advanced = true;
                    }
                    cv.last_read_bubble_id = latest_id;
                }
                notif_id_out = AppState::build_notify_id(
                    "bot",
                    conv_id,
                    if cv.kind == "GROUP" {
                        active_tid.as_deref().unwrap_or("")
                    } else {
                        ""
                    },
                    if cv.kind != "GROUP" {
                        active_sid.as_deref().unwrap_or("")
                    } else {
                        ""
                    },
                );
                if scope_changed {
                    sync_conv_out = Some(cv.without_drafts());
                }
                snapshot_for_wm = Some((cv.clone(), active_tid, active_sid));
            }
            let req = if let Some((cv_snap, tid, sid)) = snapshot_for_wm {
                st.record_bot_read_watermark_with_pending(
                    &cv_snap,
                    tid.as_deref(),
                    sid.as_deref(),
                    false,
                    changed || watermark_advanced,
                );
                if changed || watermark_advanced {
                    Some(BotMarkReadRequest {
                        conversation_id: conv_id.to_string(),
                        topic_id: tid,
                        side_chat_id: sid,
                        clear_all_scopes: false,
                    })
                } else {
                    None
                }
            } else {
                None
            };
            (req, sync_conv_out, notif_id_out)
        };
        if let Some(next_cv) = sync_conv {
            if let Ok(v) = serde_json::to_value(&next_cv) {
                self.daemon.fire_rpc("botConv.upsert", v);
            }
        }
        if let Some(req) = mark_req {
            self.send_bot_conv_mark_read(req);
        }
        self.withdraw_notification(&withdraw_id);
        self.refresh_all();
        let bv_opt = self.bot_view.borrow().clone();
        if let Some(bv) = bv_opt {
            bv.scroll_to_bottom_for_entry();
        }
    }

    pub fn select_dock(self: &Rc<Self>, dock: ActiveDock) {
        self.mark_active_visible_targets_read();
        {
            let mut st = self.state.borrow_mut();
            st.active_dock = dock;
            if dock == ActiveDock::Chat {
                st.chat_sub_page = ChatSubPage::Chat;
            }
        }
        self.mark_active_visible_targets_read();
        self.refresh_all();
    }

    pub fn open_projects_hub(self: &Rc<Self>) {
        {
            let mut st = self.state.borrow_mut();
            st.active_dock = ActiveDock::Chat;
            st.chat_sub_page = ChatSubPage::ProjectsHub;
        }
        self.refresh_all();
    }

    pub fn open_project_overview(self: &Rc<Self>, project_id: &str) {
        {
            let mut st = self.state.borrow_mut();
            st.active_dock = ActiveDock::Chat;
            st.chat_sub_page = ChatSubPage::ProjectOverview;
            st.viewing_project_id = Some(project_id.to_string());
        }
        self.refresh_all();
        self.daemon
            .fire_rpc("project.diffRefresh", json!({ "projectId": project_id }));
    }

    pub fn open_scheduled_tasks(self: &Rc<Self>) {
        {
            let mut st = self.state.borrow_mut();
            st.active_dock = ActiveDock::Chat;
            st.chat_sub_page = ChatSubPage::ScheduledTasks;
        }
        self.refresh_all();
    }

    pub fn open_chief_conversation(self: &Rc<Self>) {
        let cid = self.state.borrow().resolve_chief_conv_id();
        if let Some(id) = cid {
            self.open_bot_conversation(&id);
        } else {
            self.select_dock(ActiveDock::Bot);
        }
    }

    pub fn toggle_sidebar(self: &Rc<Self>) {
        {
            let mut st = self.state.borrow_mut();
            st.prefs.sidebar_open = !st.prefs.sidebar_open;
            st.save_prefs();
        }
        self.apply_responsive_pane_widths();
        self.refresh_sidebar();
    }

    pub fn toggle_inspector(self: &Rc<Self>) {
        let win_w = self.window.width();
        let (proj_id, collapsed_sidebar) = {
            let mut st = self.state.borrow_mut();
            st.prefs.right_pane_open = !st.prefs.right_pane_open;
            let mut collapsed = false;
            if st.prefs.right_pane_open && win_w > 0 && win_w < 920 && st.prefs.sidebar_open {
                st.prefs.sidebar_open = false;
                collapsed = true;
            }
            st.save_prefs();
            (
                if st.prefs.right_pane_open {
                    st.active_session().and_then(|s| s.project_id.clone())
                } else {
                    None
                },
                collapsed,
            )
        };
        self.apply_responsive_pane_widths();
        if collapsed_sidebar {
            self.refresh_sidebar();
        }
        self.refresh_inspector();
        if let Some(pid) = proj_id {
            self.refresh_project_git_and_scripts(&pid);
        }
    }

    pub fn select_session(self: &Rc<Self>, session_id: &str) {
        let (needs_mark_read, proj_id, reselected_same_empty) = {
            let mut st = self.state.borrow_mut();
            let was_chat_same = st.active_dock == ActiveDock::Chat
                && st.chat_sub_page == ChatSubPage::Chat
                && st.active_session_id == session_id;
            st.active_dock = ActiveDock::Chat;
            st.chat_sub_page = ChatSubPage::Chat;
            st.active_session_id = session_id.to_string();
            let mut mark = false;
            let mut pid = None;
            let mut is_empty = false;
            if let Some(s) = st.sessions.iter_mut().find(|x| x.id == session_id) {
                if s.has_unread_completion {
                    s.has_unread_completion = false;
                    mark = true;
                }
                pid = s.project_id.clone();
                is_empty = s.messages.is_empty();
            }
            (mark, pid, was_chat_same && is_empty)
        };
        if needs_mark_read {
            self.daemon
                .fire_rpc("session.markRead", json!({ "sessionId": session_id }));
        }
        self.withdraw_notification(&AppState::build_notify_id("session", session_id, "", ""));
        self.refresh_all();
        let cv_opt = self.chat_view.borrow().clone();
        if let Some(cv) = cv_opt {
            cv.scroll_to_bottom_for_entry();
            if reselected_same_empty {
                cv.roll_empty_greeting(self);
            }
        }
        if let Some(pid) = proj_id {
            if self.state.borrow().prefs.right_pane_open {
                self.refresh_project_git_and_scripts(&pid);
            }
        }
    }

    pub fn create_new_chat(self: &Rc<Self>, project_id: Option<String>) {
        let new_sess = {
            let st = self.state.borrow();
            let prov = if st.settings.default_provider_name.is_empty() {
                "Antigravity".to_string()
            } else {
                st.settings.default_provider_name.clone()
            };
            let mdl = if st.settings.default_model_name.is_empty() {
                st.model_catalog
                    .iter()
                    .find(|m| m.provider == prov)
                    .map(|m| m.name.clone())
                    .unwrap_or_else(|| "Gemini 3 Pro".into())
            } else {
                st.settings.default_model_name.clone()
            };
            let eff = if st.settings.default_reasoning_effort.is_empty() {
                "HIGH".to_string()
            } else {
                st.settings.default_reasoning_effort.clone()
            };
            let perm = if st.settings.default_model_permission.is_empty() {
                "APPROVAL".to_string()
            } else {
                st.settings.default_model_permission.clone()
            };
            ChatSession {
                id: format!("sess_{}", uuid::Uuid::new_v4().simple()),
                title: t("新对话", "New Chat").into(),
                project_id,
                group_label: t("今天", "Today").into(),
                model_name: mdl,
                updated_at: t("刚刚", "Just now").into(),
                updated_at_ms: chrono::Utc::now().timestamp_millis(),
                provider_name: prov,
                reasoning_effort: eff,
                permission: perm,
                fast_mode: st.settings.default_fast_mode.unwrap_or(false),
                subagent_status: "COMPLETED".into(),
                ..Default::default()
            }
        };
        let sid = new_sess.id.clone();
        {
            let mut st = self.state.borrow_mut();
            st.sessions.insert(0, new_sess.clone());
            st.active_dock = ActiveDock::Chat;
            st.chat_sub_page = ChatSubPage::Chat;
            st.active_session_id = sid;
        }
        if let Ok(val) = serde_json::to_value(&new_sess) {
            self.daemon.fire_rpc("session.upsert", val);
        }
        self.refresh_all();
    }

    pub fn upsert_session(self: &Rc<Self>, sess: ChatSession) {
        {
            let mut st = self.state.borrow_mut();
            st.invalidate_session_token_cache(&sess.id);
            if let Some(existing) = st.sessions.iter_mut().find(|s| s.id == sess.id) {
                *existing = sess.clone();
            } else {
                st.sessions.insert(0, sess.clone());
            }
        }
        let mut wire = sess;
        wire.draft_text.clear();
        if let Ok(val) = serde_json::to_value(&wire) {
            self.daemon.fire_rpc("session.upsert", val);
        }
        self.refresh_all();
    }

    pub fn refresh_project_git_and_scripts(self: &Rc<Self>, project_id: &str) {
        let pid = project_id.to_string();
        let pid2 = pid.clone();
        let c1 = self.clone();
        let rx1 = self
            .daemon
            .call_rpc_future("git.status", json!({ "projectId": pid }), 8);
        glib::MainContext::default().spawn_local(async move {
            if let Ok(Ok(val)) = rx1.await {
                if let Ok(gs) = serde_json::from_value::<GitStatusSummary>(val) {
                    c1.state.borrow_mut().git_statuses.insert(pid2, gs);
                    c1.refresh_inspector();
                }
            }
        });

        let pid3 = project_id.to_string();
        let pid4 = pid3.clone();
        let c2 = self.clone();
        let rx2 = self
            .daemon
            .call_rpc_future("workspace.scripts.list", json!({ "projectId": pid3 }), 8);
        glib::MainContext::default().spawn_local(async move {
            if let Ok(Ok(val)) = rx2.await {
                let scripts: Vec<WorkspaceScript> =
                    serde_json::from_value::<Vec<WorkspaceScript>>(val.clone())
                        .or_else(|_| {
                            val.get("scripts")
                                .cloned()
                                .map(serde_json::from_value)
                                .unwrap_or(Ok(Vec::new()))
                        })
                        .unwrap_or_default();
                c2.state.borrow_mut().workspace_scripts.insert(pid4, scripts);
                c2.refresh_inspector();
            }
        });
    }
}

pub fn clear_box(b: &GtkBox) {
    while let Some(child) = b.first_child() {
        b.remove(&child);
    }
}

pub fn make_scrolled_list(child: &impl IsA<gtk4::Widget>) -> ScrolledWindow {
    let sc = ScrolledWindow::new();
    sc.set_vexpand(true);
    sc.set_hexpand(true);
    sc.set_kinetic_scrolling(true);
    sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    sc.set_child(Some(child));
    sc
}

/// Fast, non-blocking startup dark-mode probe (zero subprocess forks).
/// Returns `(is_dark, is_authoritative)`: `is_authoritative` is true when GTK/env explicitly
/// declares dark/light scheme; otherwise async XDG Desktop Portal Read resolves it authoritatively.
fn detect_system_dark_mode_fast_probe() -> (bool, bool) {
    if let Some(settings) = gtk4::Settings::default() {
        if let Some(pspec) = settings.find_property("gtk-interface-color-scheme") {
            let v = settings.property_value("gtk-interface-color-scheme");
            if let Some(enum_cls) = glib::EnumClass::with_type(pspec.value_type()) {
                if let Ok(raw) = v.get::<i32>() {
                    if let Some(ev) = enum_cls.value(raw) {
                        if ev.nick().eq_ignore_ascii_case("dark") {
                            return (true, true);
                        }
                        if ev.nick().eq_ignore_ascii_case("light") {
                            return (false, true);
                        }
                    }
                }
            }
        }
        if settings.is_gtk_application_prefer_dark_theme() {
            return (true, true);
        }
        if let Some(theme_name) = settings.gtk_theme_name() {
            if let Some(is_dark) = crate::theme::parse_gtk_theme_name_is_dark(theme_name.as_str()) {
                return (is_dark, is_dark);
            }
        }
    }
    if let Ok(env_theme) = std::env::var("GTK_THEME") {
        if let Some(is_dark) = crate::theme::parse_gtk_theme_name_is_dark(&env_theme) {
            return (is_dark, is_dark);
        }
    }
    (false, false)
}

/// Unwraps XDG Desktop Portal `org.freedesktop.appearance` `color-scheme` D-Bus Variant
/// (which may be nested `((<uint32 1>,),)`, `(<uint32 1>,)`, `<uint32 1>`, or `uint32 1`).
/// Spec: 0 = no preference, 1 = prefer dark, 2 = prefer light.
fn parse_portal_variant_is_dark(val: &glib::Variant) -> Option<bool> {
    let mut cur = val.clone();
    for _ in 0..6 {
        if cur.is_type(glib::VariantTy::UINT32) {
            if let Some(code) = cur.get::<u32>() {
                return crate::theme::parse_xdg_color_scheme_u32(code);
            }
        }
        if cur.is_type(glib::VariantTy::INT32) {
            if let Some(code) = cur.get::<i32>() {
                return u32::try_from(code)
                    .ok()
                    .and_then(crate::theme::parse_xdg_color_scheme_u32);
            }
        }
        if cur.is_type(glib::VariantTy::VARIANT) {
            if let Some(inner) = cur.as_variant() {
                cur = inner;
                continue;
            }
        }
        if cur.is_container() && cur.n_children() > 0 {
            cur = cur.child_value(0);
            continue;
        }
        break;
    }
    None
}

pub fn open_multi_attachment_dialog(ctrl: &Rc<AppController>, is_bot: bool, scope_key: String) {
    let dlg = FileDialog::builder()
        .title(t("选择要上传的附件", "Select Attachments to Upload"))
        .build();
    let c = ctrl.clone();
    dlg.open_multiple(
        Some(&ctrl.window),
        gtk4::gio::Cancellable::NONE,
        move |res| {
            if let Ok(list_model) = res {
                let count = list_model.n_items();
                for idx in 0..count {
                    if let Some(obj) = list_model.item(idx) {
                        if let Ok(file) = obj.downcast::<gtk4::gio::File>() {
                            if let Some(path) = file.path() {
                                c.start_attachment_upload(is_bot, scope_key.clone(), path);
                            }
                        }
                    }
                }
            }
        },
    );
}

pub fn attach_file_drop_target(
    target: &impl IsA<gtk4::Widget>,
    ctrl: &Rc<AppController>,
    is_bot: bool,
    scope_provider: Rc<dyn Fn() -> Option<String>>,
) {
    let drop_target = gtk4::DropTarget::new(gdk::FileList::static_type(), gdk::DragAction::COPY);
    let c = ctrl.clone();
    drop_target.connect_drop(move |_, value, _, _| {
        if let Ok(file_list) = value.get::<gdk::FileList>() {
            let Some(scope_key) = scope_provider() else {
                return false;
            };
            let mut accepted = false;
            for f in file_list.files() {
                if let Some(path) = f.path() {
                    if path.is_file() {
                        c.start_attachment_upload(is_bot, scope_key.clone(), path);
                        accepted = true;
                    }
                }
            }
            return accepted;
        }
        false
    });
    target.add_controller(drop_target);
}

pub fn populate_staged_attachments_slot(
    slot: &GtkBox,
    ctrl: &Rc<AppController>,
    is_bot: bool,
    atts: &[Attachment],
) {
    clear_box(slot);
    slot.set_visible(!atts.is_empty());
    let pal = ctrl.palette();
    for a in atts {
        let pill_outer = GtkBox::new(Orientation::Vertical, 3);
        pill_outer.add_css_class("milo-badge");

        let row = GtkBox::new(Orientation::Horizontal, 5);
        let icon = if a.is_video() {
            MiloIcon::Play
        } else if a.is_image() {
            MiloIcon::Image
        } else {
            MiloIcon::File
        };
        let tint = if a.upload_status == AttachmentUploadStatus::Failed {
            Some(pal.danger.as_str())
        } else {
            None
        };
        row.append(&icon_widget(icon, 13, tint, 1.85));

        let label_text = match a.formatted_size_label() {
            Some(sz) => format!("{} · {}", a.name, sz),
            None => a.name.clone(),
        };
        let name_lbl = Label::new(Some(&label_text));
        name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
        name_lbl.set_max_width_chars(24);
        row.append(&name_lbl);

        match a.upload_status {
            AttachmentUploadStatus::Preparing | AttachmentUploadStatus::Uploading => {
                if let Some(prog_txt) = a.formatted_upload_progress_label() {
                    let st_lbl = Label::new(Some(&prog_txt));
                    st_lbl.add_css_class("milo-muted");
                    row.append(&st_lbl);
                }
            }
            AttachmentUploadStatus::Uploaded => {
                row.append(&icon_widget(MiloIcon::Check, 12, Some(&pal.accent), 2.2));
            }
            AttachmentUploadStatus::Failed => {
                let err_txt = a
                    .formatted_upload_progress_label()
                    .unwrap_or_else(|| t("上传失败", "Upload failed").into());
                let err_lbl = Label::new(Some(&err_txt));
                err_lbl.add_css_class("milo-muted");
                row.append(&err_lbl);

                let retry_btn = Button::new();
                retry_btn.add_css_class("milo-icon-btn");
                retry_btn.set_tooltip_text(Some(t("重试上传", "Retry upload")));
                retry_btn.set_child(Some(&icon_widget(
                    MiloIcon::Refresh,
                    12,
                    Some(&pal.danger),
                    2.0,
                )));
                let c_r = ctrl.clone();
                let att_r = a.clone();
                retry_btn.connect_clicked(move |_| c_r.retry_attachment_upload(is_bot, att_r.clone()));
                row.append(&retry_btn);
            }
            AttachmentUploadStatus::Idle => {}
        }

        let rm = Button::new();
        rm.add_css_class("milo-icon-btn");
        rm.set_tooltip_text(Some(
            if matches!(
                a.upload_status,
                AttachmentUploadStatus::Preparing | AttachmentUploadStatus::Uploading
            ) {
                t("取消上传", "Cancel upload")
            } else {
                t("移除附件", "Remove attachment")
            },
        ));
        rm.set_child(Some(&icon_widget(MiloIcon::Close, 11, None, 2.0)));
        let c_rm = ctrl.clone();
        let aid = a.id.clone();
        rm.connect_clicked(move |_| c_rm.cancel_attachment_upload(is_bot, &aid));
        row.append(&rm);
        pill_outer.append(&row);

        if matches!(
            a.upload_status,
            AttachmentUploadStatus::Preparing | AttachmentUploadStatus::Uploading
        ) {
            let pb = ProgressBar::new();
            pb.add_css_class("milo-progress");
            let safe_progress = if a.upload_progress.is_finite() {
                a.upload_progress.clamp(0.02, 1.0)
            } else {
                0.02
            };
            pb.set_fraction(safe_progress);
            pb.set_hexpand(true);
            pill_outer.append(&pb);
        }

        slot.append(&pill_outer);
    }
}

pub fn build_message_attachments_widget(
    ctrl: &Rc<AppController>,
    attachments: &[Attachment],
    pal: &MiloPalette,
) -> GtkBox {
    let wrap = GtkBox::new(Orientation::Vertical, 6);
    let all_atts: Vec<Attachment> = attachments.to_vec();
    for (idx, att) in attachments.iter().enumerate() {
        if att.is_image() || att.is_video() {
            let is_vid = att.is_video();
            let card = GtkBox::new(Orientation::Vertical, 4);
            card.add_css_class("milo-card-flat");
            card.set_halign(Align::Start);

            let preview_btn = Button::new();
            preview_btn.add_css_class("milo-flat-btn");

            let pic = Picture::new();
            pic.set_content_fit(ContentFit::Contain);
            pic.set_can_shrink(true);
            let frame = AspectFrame::new(0.5, 0.5, 240.0 / 156.0, false);
            frame.set_size_request(240, 156);
            frame.set_child(Some(&pic));

            let dur_lbl = Label::new(None);
            dur_lbl.add_css_class("milo-media-dur-pill");
            dur_lbl.set_visible(false);

            if is_vid {
                let ov = Overlay::new();
                ov.set_child(Some(&frame));
                let play_badge = GtkBox::new(Orientation::Horizontal, 0);
                play_badge.add_css_class("milo-video-play-badge");
                play_badge.set_halign(Align::Center);
                play_badge.set_valign(Align::Center);
                let play_ic = icon_widget(MiloIcon::Play, 18, Some("#FFFFFF"), 2.0);
                play_ic.set_hexpand(true);
                play_ic.set_halign(Align::Center);
                play_ic.set_valign(Align::Center);
                play_ic.set_margin_start(2);
                play_badge.append(&play_ic);
                ov.add_overlay(&play_badge);
                dur_lbl.set_halign(Align::End);
                dur_lbl.set_valign(Align::End);
                dur_lbl.set_margin_end(6);
                dur_lbl.set_margin_bottom(6);
                ov.add_overlay(&dur_lbl);
                preview_btn.set_child(Some(&ov));
            } else {
                preview_btn.set_child(Some(&frame));
            }

            let c_open = ctrl.clone();
            let gallery_atts = all_atts.clone();
            preview_btn.connect_clicked(move |_| {
                c_open.open_attachment_gallery(gallery_atts.clone(), idx);
            });
            card.append(&preview_btn);

            if !is_vid {
                if let Some(local) = ctrl.resolve_local_attachment_path(att) {
                    set_picture_cached_file(&pic, &local);
                }
            }
            if (is_vid || ctrl.resolve_local_attachment_path(att).is_none())
                && att
                    .remote_path
                    .as_deref()
                    .or(att.uri_string.as_deref())
                    .map(|s| !s.trim().is_empty())
                    .unwrap_or(false)
            {
                let src = att
                    .remote_path
                    .clone()
                    .or_else(|| att.uri_string.clone())
                    .unwrap_or_default();
                let thumb_dest = ctrl.attachment_thumb_cache_path(att, 480);
                if thumb_dest.is_file() {
                    set_picture_cached_file(&pic, &thumb_dest);
                    if let Some(dur) = ctrl.read_cached_thumb_duration_label(&thumb_dest) {
                        dur_lbl.set_text(&dur);
                        dur_lbl.set_visible(true);
                    }
                } else if ctrl.in_flight_thumbs.borrow_mut().insert(thumb_dest.clone()) {
                    let full_dest = ctrl.attachment_cache_path(att);
                    let rx_thumb = ctrl
                        .daemon
                        .fetch_attachment_thumb_future(src.clone(), thumb_dest.clone(), 480);
                    let pic_c = pic.clone();
                    let dur_c = dur_lbl.clone();
                    let c_dl = ctrl.clone();
                    let td_key = thumb_dest.clone();
                    glib::MainContext::default().spawn_local(async move {
                        let got_thumb = rx_thumb.await;
                        c_dl.in_flight_thumbs.borrow_mut().remove(&td_key);
                        if let Ok(Ok(tp)) = got_thumb {
                            set_picture_cached_file(&pic_c, &tp);
                            if let Some(dur) = c_dl.read_cached_thumb_duration_label(&tp) {
                                dur_c.set_text(&dur);
                                dur_c.set_visible(true);
                            }
                        } else if !is_vid {
                            let rx_full = c_dl.daemon.download_attachment_future(src, full_dest);
                            if let Ok(Ok(fp)) = rx_full.await {
                                set_picture_cached_file(&pic_c, &fp);
                            }
                        }
                    });
                } else {
                    // Another identical widget already started fetching `thumb_dest`; wait briefly for cache file.
                    let pic_c = pic.clone();
                    let dur_c = dur_lbl.clone();
                    let c_dl = ctrl.clone();
                    let td_watch = thumb_dest.clone();
                    glib::MainContext::default().spawn_local(async move {
                        for _ in 0..20 {
                            glib::timeout_future(Duration::from_millis(250)).await;
                            if td_watch.is_file() {
                                set_picture_cached_file(&pic_c, &td_watch);
                                if let Some(dur) = c_dl.read_cached_thumb_duration_label(&td_watch) {
                                    dur_c.set_text(&dur);
                                    dur_c.set_visible(true);
                                }
                                break;
                            }
                            if !c_dl.in_flight_thumbs.borrow().contains(&td_watch) {
                                break;
                            }
                        }
                    });
                }
            }

            let meta = GtkBox::new(Orientation::Horizontal, 6);
            let name_lbl = Label::new(Some(&att.name));
            name_lbl.add_css_class("milo-muted");
            name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
            name_lbl.set_max_width_chars(24);
            name_lbl.set_hexpand(true);
            name_lbl.set_xalign(0.0);
            meta.append(&name_lbl);

            let save_btn = Button::with_label(t("另存为", "Save As"));
            save_btn.add_css_class("milo-chip-btn");
            save_btn.set_valign(Align::Center);
            let c_sv = ctrl.clone();
            let att_sv = att.clone();
            save_btn.connect_clicked(move |_| c_sv.save_attachment_as(att_sv.clone()));
            meta.append(&save_btn);
            card.append(&meta);
            wrap.append(&card);
        } else {
            let row = GtkBox::new(Orientation::Horizontal, 8);
            row.add_css_class("milo-card-flat");
            row.set_halign(Align::Start);
            row.set_valign(Align::Center);

            let open_btn = Button::new();
            open_btn.add_css_class("milo-flat-btn");
            open_btn.set_valign(Align::Center);
            let inner = GtkBox::new(Orientation::Horizontal, 8);
            let ic = if att.is_audio() {
                MiloIcon::Voice
            } else {
                MiloIcon::File
            };
            inner.append(&icon_widget(ic, 16, Some(&pal.accent), 1.85));

            let info_col = GtkBox::new(Orientation::Vertical, 1);
            let name_lbl = Label::new(Some(&att.name));
            name_lbl.add_css_class("milo-title");
            name_lbl.set_xalign(0.0);
            name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
            name_lbl.set_max_width_chars(32);
            info_col.append(&name_lbl);

            let mut sub_parts = vec![att.inferred_extension()];
            if let Some(sz) = att.formatted_size_label() {
                sub_parts.push(sz);
            }
            let sub_lbl = Label::new(Some(&sub_parts.join(" · ")));
            sub_lbl.add_css_class("milo-muted");
            sub_lbl.set_xalign(0.0);
            info_col.append(&sub_lbl);
            inner.append(&info_col);
            open_btn.set_child(Some(&inner));

            let c_op = ctrl.clone();
            let gallery_atts = all_atts.clone();
            open_btn.connect_clicked(move |_| {
                c_op.open_attachment_gallery(gallery_atts.clone(), idx);
            });
            row.append(&open_btn);

            let save_btn = Button::with_label(t("另存为", "Save As"));
            save_btn.add_css_class("milo-chip-btn");
            save_btn.set_valign(Align::Center);
            let c_sv = ctrl.clone();
            let att_sv = att.clone();
            save_btn.connect_clicked(move |_| c_sv.save_attachment_as(att_sv.clone()));
            row.append(&save_btn);
            wrap.append(&row);
        }
    }
    wrap
}

mod clamped_layout {
    use super::*;
    use gtk4::subclass::prelude::*;
    use std::cell::Cell;

    #[derive(Default)]
    pub struct ClampedColumnLayoutInner {
        pub max_width: Cell<i32>,
        pub min_margin: Cell<i32>,
        pub cached_child_min_w: Cell<i32>,
    }

    #[glib::object_subclass]
    impl ObjectSubclass for ClampedColumnLayoutInner {
        const NAME: &'static str = "MiloClampedColumnLayout";
        type Type = ClampedColumnLayout;
        type ParentType = LayoutManager;
    }

    impl ObjectImpl for ClampedColumnLayoutInner {}

    impl LayoutManagerImpl for ClampedColumnLayoutInner {
        fn request_mode(&self, _widget: &Widget) -> SizeRequestMode {
            SizeRequestMode::HeightForWidth
        }

        fn measure(
            &self,
            widget: &Widget,
            orientation: Orientation,
            for_size: i32,
        ) -> (i32, i32, i32, i32) {
            let Some(child) = widget.first_child() else {
                return (0, 0, -1, -1);
            };
            if !child.should_layout() {
                return (0, 0, -1, -1);
            }
            let max_w = self.max_width.get().max(1);
            let margin = self.min_margin.get().max(0);
            match orientation {
                Orientation::Horizontal => {
                    let (c_min, c_nat, _, _) = child.measure(Orientation::Horizontal, for_size);
                    self.cached_child_min_w.set(c_min);
                    let min_w = c_min + margin * 2;
                    let nat_w = c_nat.min(max_w).max(c_min) + margin * 2;
                    (min_w, nat_w, -1, -1)
                }
                Orientation::Vertical => {
                    let child_for_w = if for_size > 0 {
                        let cached = self.cached_child_min_w.get();
                        let c_min_w = if cached >= 0 {
                            cached
                        } else {
                            let (m, _, _, _) = child.measure(Orientation::Horizontal, -1);
                            self.cached_child_min_w.set(m);
                            m
                        };
                        let avail = (for_size - margin * 2).max(0);
                        avail.min(max_w).max(c_min_w.min(for_size)).max(1)
                    } else {
                        -1
                    };
                    child.measure(Orientation::Vertical, child_for_w)
                }
                _ => (0, 0, -1, -1),
            }
        }

        fn allocate(&self, widget: &Widget, width: i32, height: i32, baseline: i32) {
            let Some(child) = widget.first_child() else {
                return;
            };
            if !child.should_layout() {
                return;
            }
            let max_w = self.max_width.get().max(1);
            let margin = self.min_margin.get().max(0);
            // Reuse cached horizontal min width from the preceding `measure` pass (zero redundant measure inside allocate)
            let c_min_w = self.cached_child_min_w.get().max(0);
            let avail = (width - margin * 2).max(0);
            let alloc_w = avail.min(max_w).max(c_min_w.min(width)).max(0);
            let x = ((width - alloc_w) / 2).max(0);
            child.size_allocate(&Allocation::new(x, 0, alloc_w, height), baseline);
        }
    }

    glib::wrapper! {
        pub struct ClampedColumnLayout(ObjectSubclass<ClampedColumnLayoutInner>)
            @extends LayoutManager;
    }

    impl ClampedColumnLayout {
        pub fn new(max_width: i32, min_margin: i32) -> Self {
            let obj: Self = glib::Object::new();
            obj.imp().max_width.set(max_width);
            obj.imp().min_margin.set(min_margin);
            obj.imp().cached_child_min_w.set(-1);
            obj
        }
    }
}

/// Wraps `inner` in an adaptive centered column using a synchronous GTK4 `LayoutManager`:
/// shrinks smoothly on narrow windows (zero shrink deadlock, zero dynamic-margin flicker)
/// while capping symmetrically at `max_width` on wide displays.
pub fn wrap_clamped_column(inner: &impl IsA<Widget>, max_width: i32, min_margin: i32) -> GtkBox {
    let container = GtkBox::new(Orientation::Vertical, 0);
    container.set_hexpand(true);

    let child_w: Widget = inner.as_ref().clone();
    child_w.set_hexpand(true);
    child_w.set_halign(Align::Fill);
    container.append(&child_w);

    container.set_layout_manager(Some(clamped_layout::ClampedColumnLayout::new(
        max_width, min_margin,
    )));
    container
}

/// Attaches Esc-to-close to any modal `Window` (bubble phase so focused inputs/IME handle Esc first).
pub fn attach_escape_to_close(win: &Window) {
    let key_ctrl = EventControllerKey::new();
    let w_cl = win.downgrade();
    key_ctrl.connect_key_pressed(move |_, key, _, _| {
        if key == gdk::Key::Escape {
            if let Some(w) = w_cl.upgrade() {
                w.close();
            }
            return glib::Propagation::Stop;
        }
        glib::Propagation::Proceed
    });
    win.add_controller(key_ctrl);
}

pub fn is_valid_http_https_url(raw: &str) -> bool {
    match url::Url::parse(raw.trim()) {
        Ok(parsed) => {
            matches!(parsed.scheme(), "http" | "https")
                && parsed.host_str().map(|h| !h.is_empty()).unwrap_or(false)
        }
        Err(_) => false,
    }
}

pub fn is_allowed_external_uri_scheme(raw: &str) -> bool {
    match url::Url::parse(raw.trim()) {
        Ok(parsed) => match parsed.scheme() {
            "http" | "https" => parsed.host_str().map(|h| !h.is_empty()).unwrap_or(false),
            "mailto" => !parsed.path().trim().is_empty(),
            _ => false,
        },
        Err(_) => false,
    }
}

pub(crate) fn spawn_and_reap_child(mut cmd: std::process::Command) -> Option<u32> {
    cmd.stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null());
    match cmd.spawn() {
        Ok(mut child) => {
            let pid = child.id();
            std::thread::spawn(move || {
                let _ = child.wait();
            });
            Some(pid)
        }
        Err(_) => None,
    }
}

fn spawn_xdg_open_reaped(target: impl AsRef<std::ffi::OsStr>) -> bool {
    let mut cmd = std::process::Command::new("xdg-open");
    cmd.arg(target);
    spawn_and_reap_child(cmd).is_some()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cancelled_or_replaced_uploads_cannot_finish_a_retry() {
        let entry = (Arc::new(AtomicBool::new(false)), "retry".to_string());
        assert!(!current_upload(None, "old"));
        assert!(!current_upload(Some(&entry), "old"));
        assert!(current_upload(Some(&entry), "retry"));
    }

    #[test]
    fn stage_transition_animates_panel_feature_entries_and_returns() {
        assert_eq!(
            choose_stage_transition(
                StageKind::None,
                PanelSection::Overview,
                StageKind::Panel,
                PanelSection::Overview,
            ),
            StackTransitionType::None
        );
        // Entering hierarchical sub-pages from Panel slides in from right (SlideLeft)
        // and returning to Panel slides back symmetrically (SlideRight)
        assert_eq!(
            choose_stage_transition(
                StageKind::Panel,
                PanelSection::Overview,
                StageKind::ProjectsHub,
                PanelSection::Overview,
            ),
            StackTransitionType::SlideLeft
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::ProjectsHub,
                PanelSection::Overview,
                StageKind::Panel,
                PanelSection::Overview,
            ),
            StackTransitionType::SlideRight
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::Panel,
                PanelSection::Overview,
                StageKind::ScheduledTasks,
                PanelSection::Overview,
            ),
            StackTransitionType::SlideLeft
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::ScheduledTasks,
                PanelSection::Overview,
                StageKind::Panel,
                PanelSection::Overview,
            ),
            StackTransitionType::SlideRight
        );
        // Navigating within Panel sections slides in for sub-sections and slides back for Overview
        assert_eq!(
            choose_stage_transition(
                StageKind::Panel,
                PanelSection::Overview,
                StageKind::Panel,
                PanelSection::Workspaces,
            ),
            StackTransitionType::SlideLeft
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::Panel,
                PanelSection::Workspaces,
                StageKind::Panel,
                PanelSection::Overview,
            ),
            StackTransitionType::SlideRight
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::Panel,
                PanelSection::Overview,
                StageKind::Panel,
                PanelSection::Overview,
            ),
            StackTransitionType::None
        );
        // ProjectsHub <-> ProjectOverview push/pop transitions
        assert_eq!(
            choose_stage_transition(
                StageKind::ProjectsHub,
                PanelSection::Overview,
                StageKind::ProjectOverview,
                PanelSection::Overview,
            ),
            StackTransitionType::SlideLeft
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::ProjectOverview,
                PanelSection::Overview,
                StageKind::ProjectsHub,
                PanelSection::Overview,
            ),
            StackTransitionType::SlideRight
        );
        // Peer top-level dock switching uses symmetric crossfade in both directions
        assert_eq!(
            choose_stage_transition(
                StageKind::Chat,
                PanelSection::Overview,
                StageKind::Panel,
                PanelSection::Overview,
            ),
            StackTransitionType::Crossfade
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::Panel,
                PanelSection::Overview,
                StageKind::Chat,
                PanelSection::Overview,
            ),
            StackTransitionType::Crossfade
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::Panel,
                PanelSection::Overview,
                StageKind::Bot,
                PanelSection::Overview,
            ),
            StackTransitionType::Crossfade
        );
        assert_eq!(
            choose_stage_transition(
                StageKind::Bot,
                PanelSection::Overview,
                StageKind::Panel,
                PanelSection::Overview,
            ),
            StackTransitionType::Crossfade
        );
    }

    #[test]
    fn panel_and_scroll_lists_keep_native_frame_clock_and_kinetic_scrolling() {
        let mod_full = include_str!("mod.rs");
        let mod_src = mod_full.split("#[cfg(test)]").next().unwrap_or(mod_full);
        assert!(
            mod_src.contains("sc.set_kinetic_scrolling(true);"),
            "make_scrolled_list must explicitly enable native GdkFrameClock kinetic scrolling"
        );
        let panel_src = include_str!("panel.rs");
        for banned in ["from_millis(16)", "from_millis(17)", "from_millis(33)"] {
            assert!(
                !panel_src.contains(banned) && !mod_src.contains(banned),
                "desktop-linux UI must never throttle animations to 30Hz/60Hz via {}",
                banned
            );
        }
        let chat_src = include_str!("chat.rs");
        let bot_src = include_str!("bot.rs");
        assert!(
            chat_src.contains("self.scrolled.set_kinetic_scrolling(false);\n        self.scrolled.set_kinetic_scrolling(true);"),
            "Chat scroll_to_bottom_soon must cancel active GTK4 kinetic deceleration so bottom jump outranks scrolling"
        );
        assert!(
            bot_src.contains("self.scrolled.set_kinetic_scrolling(false);\n        self.scrolled.set_kinetic_scrolling(true);"),
            "Bot scroll_to_bottom_soon must cancel active GTK4 kinetic deceleration so bottom jump outranks scrolling"
        );
    }

    #[test]
    fn strict_external_uri_scheme_validation_blocks_prefix_smuggling() {
        assert!(is_valid_http_https_url("https://login.tailscale.com/a/123"));
        assert!(is_valid_http_https_url("http://127.0.0.1:8080/callback"));
        assert!(is_allowed_external_uri_scheme("https://example.com"));
        assert!(is_allowed_external_uri_scheme("mailto:support@milo.ai"));

        // Prefix smuggling that previously bypassed `starts_with("http")` MUST be rejected!
        for bad in [
            "http-evil://payload",
            "httpsx://payload",
            "http:javascript:alert(1)",
            "http://",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "data:text/html,<script>alert(1)</script>",
            "mailto:",
        ] {
            assert!(!is_valid_http_https_url(bad), "Should reject web URL: {bad}");
            assert!(!is_allowed_external_uri_scheme(bad), "Should reject external URI: {bad}");
        }
        assert!(!is_valid_http_https_url("mailto:support@milo.ai"));
    }

    #[test]
    fn spawn_and_reap_child_prevents_defunct_zombie() {
        let cmd = std::process::Command::new("true");
        let pid = spawn_and_reap_child(cmd).expect("spawn `true`");
        let stat_path = PathBuf::from(format!("/proc/{pid}/stat"));
        let mut reaped = false;
        for _ in 0..40 {
            if !stat_path.exists() {
                reaped = true;
                break;
            }
            if let Ok(stat) = std::fs::read_to_string(&stat_path) {
                // Ensure it doesn't sit permanently in 'Z' (zombie) state
                if !stat.contains(") Z ") {
                    std::thread::sleep(Duration::from_millis(10));
                    continue;
                }
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        assert!(reaped, "Reaper thread must wait() on exited child so /proc/{pid} disappears");
    }
}
