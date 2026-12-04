pub mod bot;
pub mod chat;
pub mod inspector;
pub mod modals;
pub mod panel;
pub mod projects_tasks;
pub mod rail;
pub mod sidebar;

use crate::crypto::PairingOffer;
use crate::daemon::{ConnectionConfig, DaemonClient, DaemonEvent};
use crate::i18n::{self, is_english, t};
use crate::icons::{icon_widget, MiloIcon};
use crate::models::*;
use crate::state::{AppState, BotMarkReadRequest, DeltaChangeKind};
use crate::theme::MiloPalette;
use gtk4::gdk;
use gtk4::glib;
use gtk4::prelude::*;
use gtk4::{
    Align, Application, ApplicationWindow, Box as GtkBox, Button, ContentFit, CssProvider,
    EventControllerKey, FileDialog, FileLauncher, Label, Orientation, Overlay, Picture,
    ProgressBar, Revealer, RevealerTransitionType, ScrolledWindow, Stack, StackTransitionType,
    TextView, UriLauncher, Video, Widget, Window, WrapMode,
};
use serde_json::json;
use std::cell::RefCell;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc};
use std::time::Duration;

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
    if prev_stage == StageKind::Panel {
        return StackTransitionType::SlideLeft;
    }
    if prev_stage == StageKind::ProjectsHub && next_stage == StageKind::ProjectOverview {
        return StackTransitionType::SlideLeft;
    }
    if prev_stage == StageKind::ProjectOverview && next_stage == StageKind::ProjectsHub {
        return StackTransitionType::SlideRight;
    }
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
    inspector_slot: GtkBox,
    toast_slot: GtkBox,
    approval_slot: GtkBox,

    current_stage: RefCell<StageKind>,
    current_panel_section: RefCell<PanelSection>,
    stage_page_seq: RefCell<u64>,
    chat_view: RefCell<Option<Rc<chat::ChatWorkspaceView>>>,
    bot_view: RefCell<Option<Rc<bot::BotWorkspaceView>>>,
    inspector_view: RefCell<Option<Rc<inspector::RightInspectorView>>>,
    toast_seq: RefCell<u64>,
    upload_cancels: RefCell<HashMap<String, (Arc<AtomicBool>, String)>>,
    browser_listeners: RefCell<HashMap<u64, Rc<dyn Fn(&BrowserFrameEvent)>>>,
    browser_listener_seq: RefCell<u64>,
    follow_system_flag: Arc<std::sync::atomic::AtomicBool>,
    system_dark_latest: Arc<std::sync::atomic::AtomicBool>,
    stop_theme_watcher: Arc<std::sync::atomic::AtomicBool>,
}

impl AppController {
    pub fn build(app: &Application, cli_daemon_url: Option<String>, cli_pair_uri: Option<String>) -> Rc<Self> {
        let system_dark = detect_system_dark_mode();
        let mut initial_state = AppState::new(system_dark);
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

        // Load CSS provider on default display
        let css_provider = CssProvider::new();
        if let Some(display) = gdk::Display::default() {
            gtk4::style_context_add_provider_for_display(
                &display,
                &css_provider,
                gtk4::STYLE_PROVIDER_PRIORITY_APPLICATION,
            );
        }

        let (ev_tx, ev_rx) = mpsc::channel::<DaemonEvent>();
        let ev_rx = Rc::new(RefCell::new(ev_rx));

        // Wake callback schedules zero-CPU idle drain on GTK main thread
        let wake_flag = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let wake_flag_c = wake_flag.clone();
        let wake_ui: Arc<dyn Fn() + Send + Sync> = Arc::new(move || {
            wake_flag_c.store(true, std::sync::atomic::Ordering::Release);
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
        sidebar_revealer.set_transition_duration(240);
        sidebar_revealer.set_reveal_child(initial_state.prefs.sidebar_open);
        sidebar_revealer.set_hexpand(false);
        sidebar_revealer.set_vexpand(true);
        sidebar_revealer.set_child(Some(&sidebar_slot));

        let stage_stack = Stack::new();
        stage_stack.set_hexpand(true);
        stage_stack.set_vexpand(true);
        stage_stack.set_transition_duration(180);
        stage_stack.set_transition_type(StackTransitionType::None);

        let inspector_slot = GtkBox::new(Orientation::Vertical, 0);
        inspector_slot.set_width_request(360);
        inspector_slot.set_hexpand(false);
        inspector_slot.set_vexpand(true);

        hbox.append(&rail_slot);
        hbox.append(&sidebar_revealer);
        hbox.append(&stage_stack);
        hbox.append(&inspector_slot);
        overlay.set_child(Some(&hbox));

        // Top-right overlay stack (Pending device approvals + Toast)
        let top_right = GtkBox::new(Orientation::Vertical, 8);
        top_right.set_halign(Align::End);
        top_right.set_valign(Align::Start);
        top_right.set_margin_top(14);
        top_right.set_margin_end(16);

        let approval_slot = GtkBox::new(Orientation::Vertical, 8);
        let toast_slot = GtkBox::new(Orientation::Vertical, 6);
        top_right.append(&toast_slot);
        top_right.append(&approval_slot);
        overlay.add_overlay(&top_right);
        overlay.set_measure_overlay(&top_right, false);

        window.set_child(Some(&overlay));

        let follow_system_flag = Arc::new(std::sync::atomic::AtomicBool::new(
            initial_state.prefs.theme_mode == ThemeMode::SYSTEM,
        ));
        let system_dark_latest = Arc::new(std::sync::atomic::AtomicBool::new(system_dark));
        let system_dark_dirty = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let stop_theme_watcher = Arc::new(std::sync::atomic::AtomicBool::new(false));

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
            inspector_slot,
            toast_slot,
            approval_slot,
            current_stage: RefCell::new(StageKind::None),
            current_panel_section: RefCell::new(initial_panel_section),
            stage_page_seq: RefCell::new(0),
            chat_view: RefCell::new(None),
            bot_view: RefCell::new(None),
            inspector_view: RefCell::new(None),
            toast_seq: RefCell::new(0),
            upload_cancels: RefCell::new(HashMap::new()),
            browser_listeners: RefCell::new(HashMap::new()),
            browser_listener_seq: RefCell::new(0),
            follow_system_flag: follow_system_flag.clone(),
            system_dark_latest: system_dark_latest.clone(),
            stop_theme_watcher: stop_theme_watcher.clone(),
        });

        ctrl.apply_theme_css();
        ctrl.refresh_all();
        ctrl.install_shortcuts();

        // Background system appearance watcher (only queries OS when ThemeMode::SYSTEM is active)
        {
            let follow_w = follow_system_flag.clone();
            let latest_w = system_dark_latest.clone();
            let dirty_w = system_dark_dirty.clone();
            let stop_w = stop_theme_watcher.clone();
            let wake_w = wake_flag.clone();
            let _ = std::thread::Builder::new()
                .name("milo-theme-watch".into())
                .spawn(move || {
                    let mut tick: u8 = 0;
                    while !stop_w.load(std::sync::atomic::Ordering::Acquire) {
                        std::thread::sleep(Duration::from_millis(150));
                        tick = tick.wrapping_add(1);
                        if tick % 10 != 0 {
                            continue;
                        }
                        if !follow_w.load(std::sync::atomic::Ordering::Acquire) {
                            continue;
                        }
                        let detected = detect_system_dark_mode();
                        if detected != latest_w.load(std::sync::atomic::Ordering::Acquire) {
                            latest_w.store(detected, std::sync::atomic::Ordering::Release);
                            dirty_w.store(true, std::sync::atomic::Ordering::Release);
                            wake_w.store(true, std::sync::atomic::Ordering::Release);
                        }
                    }
                });
        }

        // Poll daemon event channel smoothly on GTK main thread (16ms, zero work when wake_flag is false)
        let ctrl_poll = ctrl.clone();
        let ev_rx_poll = ev_rx.clone();
        let wake_poll = wake_flag.clone();
        let dirty_poll = system_dark_dirty.clone();
        let latest_poll = system_dark_latest.clone();
        glib::timeout_add_local(Duration::from_millis(16), move || {
            if wake_poll.swap(false, std::sync::atomic::Ordering::Acquire) {
                if dirty_poll.swap(false, std::sync::atomic::Ordering::Acquire) {
                    let next_dark = latest_poll.load(std::sync::atomic::Ordering::Acquire);
                    let needs_retheme = ctrl_poll.state.borrow_mut().sync_system_dark_mode(next_dark);
                    if needs_retheme {
                        ctrl_poll.apply_theme_css();
                        ctrl_poll.refresh_all();
                    }
                }
                let mut events = Vec::new();
                while let Ok(ev) = ev_rx_poll.borrow().try_recv() {
                    events.push(ev);
                }
                if !events.is_empty() {
                    ctrl_poll.process_daemon_events(events);
                }
            }
            glib::ControlFlow::Continue
        });

        // Refresh time-based poetic greeting when returning to the window from background
        {
            let ctrl_act = ctrl.clone();
            let was_inactive = std::cell::Cell::new(false);
            window.connect_is_active_notify(move |win| {
                if win.is_active() {
                    if was_inactive.replace(false) {
                        let cv_opt = ctrl_act.chat_view.borrow().clone();
                        if let Some(cv) = cv_opt {
                            cv.roll_empty_greeting(&ctrl_act);
                        }
                    }
                } else {
                    was_inactive.set(true);
                }
            });
        }

        // Clean daemon client disconnect & theme watcher shutdown on window close
        let ctrl_close = ctrl.clone();
        window.connect_close_request(move |_| {
            ctrl_close
                .stop_theme_watcher
                .store(true, std::sync::atomic::Ordering::Release);
            ctrl_close.daemon.shutdown();
            glib::Propagation::Proceed
        });

        if let Some(uri) = cli_pair_uri {
            let ctrl_uri = ctrl.clone();
            glib::idle_add_local_once(move || {
                ctrl_uri.handle_deep_link(&uri);
            });
        }

        ctrl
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
        let refreshed_sys = if mode == ThemeMode::SYSTEM {
            let detected = detect_system_dark_mode();
            self.system_dark_latest
                .store(detected, std::sync::atomic::Ordering::Release);
            Some(detected)
        } else {
            None
        };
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
            settings.set_gtk_application_prefer_dark_theme(pal.is_dark);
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
        let mut needs_full = false;
        let mut chat_updated = false;
        let mut bot_updated = false;
        let mut stream_chat: Option<(String, String)> = None;
        let mut stream_bot: Option<(String, String)> = None;

        for ev in events {
            match ev {
                DaemonEvent::ConnectionChanged {
                    connected,
                    safety_code,
                    host_info,
                    status_message,
                } => {
                    {
                        let mut st = self.state.borrow_mut();
                        st.connected = connected;
                        st.connection_status = status_message;
                        st.safety_code = safety_code;
                        if let Some(hi) = host_info {
                            st.host_info = hi;
                        }
                    }
                    if connected {
                        self.flush_pending_bot_mark_reads();
                    }
                    needs_full = true;
                }
                DaemonEvent::Snapshot(snap) => {
                    self.state.borrow_mut().apply_snapshot(snap);
                    self.flush_pending_bot_mark_reads();
                    needs_full = true;
                }
                DaemonEvent::Delta(delta) => {
                    let change = self.state.borrow_mut().apply_delta(delta);
                    self.flush_pending_bot_mark_reads();
                    match change {
                        DeltaChangeKind::None => {}
                        DeltaChangeKind::ChatStreamChunk {
                            session_id,
                            message_id,
                        } => {
                            stream_chat = Some((session_id, message_id));
                        }
                        DeltaChangeKind::ChatUpdated(_) => {
                            chat_updated = true;
                        }
                        DeltaChangeKind::BotStreamChunk { conv_id, bubble_id } => {
                            stream_bot = Some((conv_id, bubble_id));
                        }
                        DeltaChangeKind::BotUpdated(_) => {
                            bot_updated = true;
                        }
                        DeltaChangeKind::Structural => {
                            needs_full = true;
                        }
                    }
                }
                DaemonEvent::Notify(note) => {
                    let show = {
                        let st = self.state.borrow();
                        let suppress_bot = !note.target_id.is_empty()
                            && (st
                                .bot_conversations
                                .iter()
                                .find(|c| c.id == note.target_id)
                                .map(|c| c.is_muted)
                                .unwrap_or(false)
                                || st.is_bot_conv_actively_viewed(&note.target_id));
                        if suppress_bot && note.kind != "deviceApprovalRequired" {
                            false
                        } else {
                            match note.kind.as_str() {
                                "deviceApprovalRequired" => true,
                                "approval_required" => st.prefs.notify_on_approval,
                                "task_complete" | "subagent_complete" | "routine_alert"
                                | "proactive_spark" => {
                                    st.prefs.notify_on_complete
                                }
                                _ => true,
                            }
                        }
                    };
                    if show {
                        let msg = crate::markdown::format_notification_toast(
                            &note.title,
                            &note.body,
                            t("：", ": "),
                        );
                        self.show_toast(&msg);
                    }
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

        if needs_full {
            self.refresh_all();
        } else {
            if chat_updated {
                if let Some(cv) = self.chat_view.borrow().as_ref() {
                    cv.refresh_messages(self, false);
                }
                self.refresh_sidebar();
            } else if let Some((sid, mid)) = stream_chat {
                if let Some(cv) = self.chat_view.borrow().as_ref() {
                    cv.apply_stream_chunk(self, &sid, &mid);
                }
            }
            if bot_updated {
                if let Some(bv) = self.bot_view.borrow().as_ref() {
                    bv.refresh_messages(self, false);
                }
                self.refresh_sidebar();
            } else if let Some((cid, bid)) = stream_bot {
                if let Some(bv) = self.bot_view.borrow().as_ref() {
                    bv.apply_stream_chunk(self, &cid, &bid);
                }
            }
        }
    }

    pub fn refresh_all(self: &Rc<Self>) {
        self.refresh_rail();
        self.refresh_sidebar();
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
                    if let Some(cv) = self.chat_view.borrow().as_ref() {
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
                    if let Some(bv) = self.bot_view.borrow().as_ref() {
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
        self.inspector_slot.set_visible(show);
        if !show {
            return;
        }
        if let Some(iv) = self.inspector_view.borrow().as_ref() {
            iv.refresh(self);
            return;
        }
        clear_box(&self.inspector_slot);
        let iv = inspector::RightInspectorView::new(self);
        self.inspector_slot.append(&iv.root);
        *self.inspector_view.borrow_mut() = Some(iv);
    }

    pub fn refresh_pending_approvals(self: &Rc<Self>) {
        clear_box(&self.approval_slot);
        let pending: Vec<PairedDevice> = {
            let st = self.state.borrow();
            st.pending_devices().into_iter().cloned().collect()
        };
        for dev in pending {
            let card = GtkBox::new(Orientation::Vertical, 8);
            card.add_css_class("milo-device-overlay");
            card.set_width_request(320);

            let top = GtkBox::new(Orientation::Horizontal, 8);
            top.append(&icon_widget(MiloIcon::Devices, 16, Some("#F59E0B"), 1.9));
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
        let lbl = Label::new(Some(msg));
        lbl.set_wrap(true);
        lbl.set_max_width_chars(46);
        box_el.append(&lbl);
        self.toast_slot.append(&box_el);

        let c = self.clone();
        glib::timeout_add_local_once(Duration::from_millis(2800), move || {
            if *c.toast_seq.borrow() == seq {
                clear_box(&c.toast_slot);
            }
        });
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
        if normalized.starts_with("milo://") {
            self.handle_deep_link(&normalized);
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
        let allowed = match url::Url::parse(&normalized) {
            Ok(parsed) => matches!(parsed.scheme(), "https" | "http" | "mailto"),
            Err(_) => false,
        };
        if !allowed {
            self.show_toast(t(
                "已拦截非安全外部链接协议",
                "Blocked unsafe external link protocol",
            ));
            return;
        }
        // Use GTK4 native UriLauncher; fall back to `xdg-open <uri>` WITHOUT `--`
        // (xdg-open rejects `--` as an invalid flag on Linux).
        let fallback_uri = normalized.clone();
        let ctrl_err = self.clone();
        UriLauncher::new(&normalized).launch(
            Some(&self.window),
            gtk4::gio::Cancellable::NONE,
            move |res| {
                if res.is_err() {
                    if std::process::Command::new("xdg-open")
                        .arg(&fallback_uri)
                        .spawn()
                        .is_err()
                    {
                        ctrl_err.copy_to_clipboard(
                            &fallback_uri,
                            t(
                                "未能调起系统浏览器，已复制链接到剪贴板",
                                "Could not open system browser; link copied to clipboard",
                            ),
                        );
                    }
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
            self.show_toast(t(
                "为防止误执行脚本/可执行文件，已改为在文件管理器中定位",
                "Revealed in file manager instead of running executable/script",
            ));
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
                if res.is_err() {
                    if std::process::Command::new("xdg-open")
                        .arg(&path_fallback)
                        .spawn()
                        .is_err()
                    {
                        c_err.show_toast(&format!(
                            "{}{}",
                            t("无法打开文件：", "Failed to open file: "),
                            path_fallback.display()
                        ));
                    }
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
                if res.is_err() {
                    if std::process::Command::new("xdg-open")
                        .arg(&fallback_dir)
                        .spawn()
                        .is_err()
                    {
                        c_err.show_toast(&format!(
                            "{}{}",
                            t("无法打开所在目录：", "Failed to open folder: "),
                            fallback_dir.display()
                        ));
                    }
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
        self.upload_cancels
            .borrow_mut()
            .insert(att_id.clone(), (cancel.clone(), upload_id.clone()));

        let (prog_tx, mut prog_rx) = tokio::sync::mpsc::unbounded_channel::<(i64, i64)>();
        let on_progress: Arc<dyn Fn(i64, i64) + Send + Sync> = Arc::new(move |sent, total| {
            let _ = prog_tx.send((sent, total));
        });
        let rx = self
            .daemon
            .upload_attachment_with_progress(path, kind, upload_id.clone(), cancel, on_progress);

        let c_prog = self.clone();
        let aid_prog = att_id.clone();
        glib::MainContext::default().spawn_local(async move {
            while let Some((sent, total)) = prog_rx.recv().await {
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
                            match std::fs::copy(&local, &dest) {
                                Ok(_) => c.show_toast(&format!(
                                    "{}{}",
                                    t("已保存到 ", "Saved to "),
                                    dest.display()
                                )),
                                Err(e) => {
                                    c.show_toast(&format!("{}{e}", t("保存失败：", "Save failed: ")))
                                }
                            }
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
                                Ok(Ok(downloaded)) => match std::fs::copy(&downloaded, &dest) {
                                    Ok(_) => c2.show_toast(&format!(
                                        "{}{}",
                                        t("已保存到 ", "Saved to "),
                                        dest.display()
                                    )),
                                    Err(e) => c2.show_toast(&format!(
                                        "{}{e}",
                                        t("保存失败：", "Save failed: ")
                                    )),
                                },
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
        let counter_lbl = Label::new(None);
        counter_lbl.add_css_class("milo-muted");
        let next_btn = Button::with_label("›");
        next_btn.add_css_class("milo-pill-btn");
        if items.len() > 1 {
            header.append(&prev_btn);
            header.append(&counter_lbl);
            header.append(&next_btn);
        }

        let close_btn = Button::with_label(t("关闭", "Close"));
        close_btn.add_css_class("milo-pill-btn");
        let w_cl = win.clone();
        close_btn.connect_clicked(move |_| w_cl.close());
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

        // Helper to apply zoom scale to active Picture
        let apply_zoom: Rc<dyn Fn()> = {
            let zoom_pct = zoom_pct.clone();
            let zoom_val_lbl = zoom_val_lbl.clone();
            let active_picture = active_picture.clone();
            Rc::new(move || {
                let pct = *zoom_pct.borrow();
                if pct == 0 {
                    zoom_val_lbl.set_text(t("适应", "Fit"));
                    if let Some(pic) = active_picture.borrow().as_ref() {
                        pic.set_size_request(-1, -1);
                    }
                } else {
                    zoom_val_lbl.set_text(&format!("{pct}%"));
                    if let Some(pic) = active_picture.borrow().as_ref() {
                        let base_w = 880.0 * (pct as f64 / 100.0);
                        let base_h = 560.0 * (pct as f64 / 100.0);
                        pic.set_size_request(base_w.round() as i32, base_h.round() as i32);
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
            let active_text_view = active_text_view.clone();
            let active_text_content = active_text_content.clone();
            let active_local_path = active_local_path.clone();
            let apply_zoom = apply_zoom.clone();
            Rc::new(move |att: &Attachment, local: &Path| {
                *active_local_path.borrow_mut() = Some(local.to_path_buf());
                clear_box(&stage_box);
                status_lbl.set_visible(false);
                *active_picture.borrow_mut() = None;
                *active_text_view.borrow_mut() = None;
                *active_text_content.borrow_mut() = None;

                if att.is_image() {
                    zoom_box.set_visible(true);
                    text_tools_box.set_visible(false);
                    let pic = Picture::for_filename(local);
                    pic.set_content_fit(ContentFit::Contain);
                    pic.set_hexpand(true);
                    pic.set_vexpand(true);
                    let scroll = ScrolledWindow::new();
                    scroll.set_hexpand(true);
                    scroll.set_vexpand(true);
                    scroll.set_child(Some(&pic));
                    stage_box.append(&scroll);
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
                        let banner = Label::new(Some(t(
                            "文件较大，当前仅预览前 256 KB，可另存为或系统打开查看完整内容",
                            "Large file; showing first 256 KB. Save As or Open Externally to view all.",
                        )));
                        banner.add_css_class("milo-muted");
                        banner.set_xalign(0.0);
                        stage_box.append(&banner);
                    }
                    let tv = TextView::new();
                    tv.set_editable(false);
                    tv.set_cursor_visible(false);
                    tv.set_monospace(true);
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
            let win = win.clone();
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
                win.set_title(Some(&att.name));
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
            let win_k = win.clone();
            let cur_idx = cur_idx.clone();
            let total = items.len();
            let load_current = load_current.clone();
            let active_video = active_video.clone();
            let active_picture = active_picture.clone();
            let zoom_pct = zoom_pct.clone();
            let apply_zoom = apply_zoom.clone();
            key_ctrl.connect_key_pressed(move |_, key, _, _| match key {
                gdk::Key::Escape => {
                    win_k.close();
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

        // Stop media playback cleanly when the preview window closes
        {
            let stop_v = stop_active_video.clone();
            win.connect_close_request(move |_| {
                stop_v();
                glib::Propagation::Proceed
            });
        }

        win.set_child(Some(&root));
        win.present();
        load_current();
    }

    pub fn handle_deep_link(self: &Rc<Self>, uri: &str) {
        match PairingOffer::decode_uri(uri, true) {
            Ok(offer) => {
                modals::open_pair_confirm_dialog(self, offer, uri.to_string());
            }
            Err(e) => {
                self.show_toast(&format!("{}{e}", t("配对链接无效：", "Invalid pairing link: ")));
            }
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
        let pending: Vec<BotMarkReadRequest> = {
            let mut st = self.state.borrow_mut();
            if !st.connected || st.pending_bot_mark_reads.is_empty() {
                return;
            }
            st.pending_bot_mark_reads
                .drain()
                .map(|(_, req)| req)
                .collect()
        };
        for req in pending {
            self.send_bot_conv_mark_read(req);
        }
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
        let mark_req = {
            let mut st = self.state.borrow_mut();
            st.active_dock = ActiveDock::Bot;
            st.active_bot_conv_id = Some(conv_id.to_string());
            st.bot_view_mode = BotViewMode::Chat;
            let mut snapshot_for_wm: Option<(BotConversation, Option<String>, Option<String>)> =
                None;
            let mut changed = false;
            if let Some(cv) = st.bot_conversations.iter_mut().find(|x| x.id == conv_id) {
                if let Some(tid) = topic_id {
                    if cv.topics.iter().any(|tp| tp.id == tid) {
                        cv.active_topic_id = Some(tid.to_string());
                    }
                }
                if let Some(sid) = side_chat_id {
                    if cv.side_chats.iter().any(|sc| sc.id == sid) {
                        cv.active_side_chat_id = Some(sid.to_string());
                    }
                }
                if cv.unread_count > 0 {
                    cv.unread_count = 0;
                    changed = true;
                }
                let active_tid = cv.active_topic_id.clone();
                let active_sid = cv.active_side_chat_id.clone();
                if let Some(ref tid) = active_tid {
                    if let Some(tp) = cv.topics.iter_mut().find(|t| &t.id == tid) {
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
                snapshot_for_wm = Some((cv.clone(), active_tid, active_sid));
            }
            if let Some((cv_snap, tid, sid)) = snapshot_for_wm {
                st.record_bot_read_watermark(&cv_snap, tid.as_deref(), sid.as_deref(), false);
                if changed {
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
            }
        };
        if let Some(req) = mark_req {
            self.send_bot_conv_mark_read(req);
        }
        self.refresh_all();
    }

    pub fn select_dock(self: &Rc<Self>, dock: ActiveDock) {
        let mut mark_req: Option<BotMarkReadRequest> = None;
        {
            let mut st = self.state.borrow_mut();
            st.active_dock = dock;
            if dock == ActiveDock::Chat {
                st.chat_sub_page = ChatSubPage::Chat;
            } else if dock == ActiveDock::Bot && st.bot_view_mode == BotViewMode::Chat {
                if let Some(cid) = st.active_bot_conv_id.clone() {
                    let mut snapshot_for_wm: Option<(
                        BotConversation,
                        Option<String>,
                        Option<String>,
                    )> = None;
                    let mut changed = false;
                    if let Some(cv) = st.bot_conversations.iter_mut().find(|x| x.id == cid) {
                        if cv.unread_count > 0 {
                            cv.unread_count = 0;
                            changed = true;
                        }
                        let active_tid = cv.active_topic_id.clone();
                        let active_sid = cv.active_side_chat_id.clone();
                        if let Some(ref tid) = active_tid {
                            if let Some(tp) = cv.topics.iter_mut().find(|t| &t.id == tid) {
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
                        snapshot_for_wm = Some((cv.clone(), active_tid, active_sid));
                    }
                    if let Some((cv_snap, tid, sid)) = snapshot_for_wm {
                        st.record_bot_read_watermark(
                            &cv_snap,
                            tid.as_deref(),
                            sid.as_deref(),
                            false,
                        );
                        if changed {
                            mark_req = Some(BotMarkReadRequest {
                                conversation_id: cid,
                                topic_id: tid,
                                side_chat_id: sid,
                                clear_all_scopes: false,
                            });
                        }
                    }
                }
            }
        }
        if let Some(req) = mark_req {
            self.send_bot_conv_mark_read(req);
        }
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
        self.refresh_sidebar();
    }

    pub fn toggle_inspector(self: &Rc<Self>) {
        let proj_id = {
            let mut st = self.state.borrow_mut();
            st.prefs.right_pane_open = !st.prefs.right_pane_open;
            st.save_prefs();
            if st.prefs.right_pane_open {
                st.active_session().and_then(|s| s.project_id.clone())
            } else {
                None
            }
        };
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
        self.refresh_all();
        if reselected_same_empty {
            let cv_opt = self.chat_view.borrow().clone();
            if let Some(cv) = cv_opt {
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
    sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    sc.set_child(Some(child));
    sc
}

fn detect_system_dark_mode() -> bool {
    // 1. XDG Desktop Portal standard (GNOME, KDE Plasma, Hyprland, Sway, Cosmic, Flatpak)
    if let Ok(out) = std::process::Command::new("gdbus")
        .args([
            "call",
            "--session",
            "--dest",
            "org.freedesktop.portal.Desktop",
            "--object-path",
            "/org/freedesktop/portal/desktop",
            "--method",
            "org.freedesktop.portal.Settings.Read",
            "org.freedesktop.appearance",
            "color-scheme",
        ])
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout);
            if let Some(is_dark) = crate::theme::parse_dbus_portal_color_scheme_output(&s) {
                return is_dark;
            }
        }
    }

    // 2. GNOME GSettings color-scheme
    if let Ok(out) = std::process::Command::new("gsettings")
        .args(["get", "org.gnome.desktop.interface", "color-scheme"])
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout);
            if let Some(is_dark) = crate::theme::parse_gnome_color_scheme_output(&s) {
                return is_dark;
            }
        }
    }

    // 3. Legacy GNOME / XFCE gtk-theme name fallback
    if let Ok(out) = std::process::Command::new("gsettings")
        .args(["get", "org.gnome.desktop.interface", "gtk-theme"])
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout);
            if let Some(is_dark) = crate::theme::parse_gtk_theme_name_is_dark(&s) {
                return is_dark;
            }
        }
    }

    // 4. GTK_THEME environment variable fallback
    if let Ok(env_theme) = std::env::var("GTK_THEME") {
        if let Some(is_dark) = crate::theme::parse_gtk_theme_name_is_dark(&env_theme) {
            return is_dark;
        }
    }

    false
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
            pb.set_fraction(a.upload_progress.clamp(0.02, 1.0));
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
            preview_btn.add_css_class("milo-sidebar-row");

            let pic = Picture::new();
            pic.set_content_fit(ContentFit::Contain);
            pic.set_size_request(240, 156);

            let dur_lbl = Label::new(None);
            dur_lbl.add_css_class("milo-muted");
            dur_lbl.set_visible(false);

            if is_vid {
                let ov = Overlay::new();
                ov.set_child(Some(&pic));
                let play_ic = icon_widget(MiloIcon::Play, 28, Some("#FFFFFF"), 2.0);
                play_ic.set_halign(Align::Center);
                play_ic.set_valign(Align::Center);
                ov.add_overlay(&play_ic);
                dur_lbl.set_halign(Align::End);
                dur_lbl.set_valign(Align::End);
                dur_lbl.set_margin_end(6);
                dur_lbl.set_margin_bottom(6);
                ov.add_overlay(&dur_lbl);
                preview_btn.set_child(Some(&ov));
            } else {
                preview_btn.set_child(Some(&pic));
            }

            let c_open = ctrl.clone();
            let gallery_atts = all_atts.clone();
            preview_btn.connect_clicked(move |_| {
                c_open.open_attachment_gallery(gallery_atts.clone(), idx);
            });
            card.append(&preview_btn);

            if !is_vid {
                if let Some(local) = ctrl.resolve_local_attachment_path(att) {
                    pic.set_filename(Some(&local));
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
                    pic.set_filename(Some(&thumb_dest));
                    if let Some(dur) = ctrl.read_cached_thumb_duration_label(&thumb_dest) {
                        dur_lbl.set_text(&dur);
                        dur_lbl.set_visible(true);
                    }
                } else {
                    let full_dest = ctrl.attachment_cache_path(att);
                    let rx_thumb = ctrl
                        .daemon
                        .fetch_attachment_thumb_future(src.clone(), thumb_dest.clone(), 480);
                    let pic_c = pic.clone();
                    let dur_c = dur_lbl.clone();
                    let c_dl = ctrl.clone();
                    glib::MainContext::default().spawn_local(async move {
                        if let Ok(Ok(tp)) = rx_thumb.await {
                            pic_c.set_filename(Some(&tp));
                            if let Some(dur) = c_dl.read_cached_thumb_duration_label(&tp) {
                                dur_c.set_text(&dur);
                                dur_c.set_visible(true);
                            }
                        } else if !is_vid {
                            let rx_full = c_dl.daemon.download_attachment_future(src, full_dest);
                            if let Ok(Ok(fp)) = rx_full.await {
                                pic_c.set_filename(Some(&fp));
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

            let open_btn = Button::new();
            open_btn.add_css_class("milo-sidebar-row");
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
            let c_sv = ctrl.clone();
            let att_sv = att.clone();
            save_btn.connect_clicked(move |_| c_sv.save_attachment_as(att_sv.clone()));
            row.append(&save_btn);
            wrap.append(&row);
        }
    }
    wrap
}

#[cfg(test)]
mod tests {
    use super::*;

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
        // Entering any feature from Panel slides in from right (SlideLeft)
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
                StageKind::Panel,
                PanelSection::Overview,
                StageKind::Bot,
                PanelSection::Overview,
            ),
            StackTransitionType::SlideLeft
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
        // Top-level dock switching uses gentle crossfade
        assert_eq!(
            choose_stage_transition(
                StageKind::Chat,
                PanelSection::Overview,
                StageKind::Panel,
                PanelSection::Overview,
            ),
            StackTransitionType::Crossfade
        );
    }
}
