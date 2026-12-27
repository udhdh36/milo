use crate::daemon::ConnectionConfig;
use crate::i18n::{detect_system_is_english, is_english, localize_dynamic, t};
use crate::icons::{brand_emblem_widget, icon_widget, provider_icon_widget, qr_code_widget, MiloIcon};
use crate::models::*;
use crate::theme::parse_hex_rgba_f64;
use crate::ui::modals::{gethostname_fallback, start_pending_pair_approval_poll};
use crate::ui::{attach_escape_to_close, clear_box, make_scrolled_list, AppController};
use gtk4::gdk;
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, DrawingArea, Entry, EventControllerKey, HeaderBar, Label,
    Orientation, PasswordEntry, Popover, Scale, ScrolledWindow, Switch, Window,
};
use serde_json::json;
use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::rc::Rc;

#[derive(Default)]
struct SubscriptionsUiState {
    expanded_provider: Option<String>,
    period_by_provider: HashMap<String, UsageStatsPeriod>,
    checking_update: HashSet<String>,
    updating_cli: HashSet<String>,
    pending_confirm_update: Option<String>,
    auth_busy_provider: Option<String>,
}

fn mutate_live_settings(ctrl: &Rc<AppController>, f: impl FnOnce(&mut ExecutionSettings)) {
    let next = {
        let mut st = ctrl.state.borrow_mut();
        f(&mut st.settings);
        st.settings.clone()
    };
    if let Ok(v) = serde_json::to_value(&next) {
        ctrl.daemon.fire_rpc("settings.update", v);
    }
}

fn active_level2_title(cat: SettingsCategory) -> &'static str {
    match cat {
        SettingsCategory::Language => t("语言", "Language"),
        SettingsCategory::Appearance => t("外观与排版", "Appearance"),
        SettingsCategory::Notifications => t("通知与后台连接", "Notifications & Sync"),
        SettingsCategory::Interaction => t("触感与功能入口", "Haptics & Shortcuts"),
        SettingsCategory::Hosts => t("连接电脑", "Connect Computer"),
        SettingsCategory::Subscriptions => t("提供商与用量", "Providers & Usage"),
        SettingsCategory::ProjectManagement => t("项目管理", "Projects"),
        SettingsCategory::Execution => t("默认模型与执行偏好", "Models & Execution"),
        SettingsCategory::DataStorage => t("数据、归档与缓存", "Data & Storage"),
        SettingsCategory::About => t("关于 Milo", "About Milo"),
    }
}

fn active_level3_title(ctrl: &Rc<AppController>, sub: &SettingsSubRoute) -> String {
    match sub {
        SettingsSubRoute::None => String::new(),
        SettingsSubRoute::WorktreeLocation => t("Worktree 目录位置", "Worktree Location").to_string(),
        SettingsSubRoute::ProjectDetail(pid) => ctrl
            .state
            .borrow()
            .project_by_id(pid)
            .map(|p| p.name.clone())
            .unwrap_or_else(|| t("项目详情", "Project Details").to_string()),
        SettingsSubRoute::DefaultModel => {
            t("默认模型与推理", "Default Model & Reasoning").to_string()
        }
        SettingsSubRoute::DefaultPermission => {
            t("新会话默认权限", "Default Permission").to_string()
        }
        SettingsSubRoute::ArchivedSessions => t("已归档对话", "Archived Chats").to_string(),
    }
}

// ============================================================================
// Multi-Level Settings Modal (Ctrl+,) — 1:1 Android L1 -> L2 -> L3 -> L4 Parity
// ============================================================================

pub fn open_settings_modal(ctrl: &Rc<AppController>, initial_cat: SettingsCategory) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(t("设置", "Settings"))
        .default_width(880)
        .default_height(640)
        .build();
    win.add_css_class("milo-window");
    let modal_hb = HeaderBar::new();
    modal_hb.add_css_class("milo-titlebar");
    win.set_titlebar(Some(&modal_hb));

    let active_cat = Rc::new(RefCell::new(initial_cat));
    let active_sub = Rc::new(RefCell::new(SettingsSubRoute::None));
    let last_rendered_route = Rc::new(RefCell::new((initial_cat, SettingsSubRoute::None)));
    let auto_offer_requested = Rc::new(Cell::new(false));
    let show_advanced_hosts = Rc::new(Cell::new(false));
    let subs_ui_state = Rc::new(RefCell::new(SubscriptionsUiState::default()));

    let root = GtkBox::new(Orientation::Horizontal, 0);
    root.set_hexpand(true);
    root.set_vexpand(true);

    let nav_slot = GtkBox::new(Orientation::Vertical, 4);
    nav_slot.add_css_class("milo-sidebar");
    nav_slot.set_width_request(228);
    let nav_sc = make_scrolled_list(&nav_slot);
    nav_sc.set_hexpand(false);
    nav_sc.set_width_request(228);

    let right_col = GtkBox::new(Orientation::Vertical, 0);
    right_col.set_hexpand(true);
    right_col.set_vexpand(true);

    let subbar_slot = GtkBox::new(Orientation::Vertical, 0);
    let content_slot = GtkBox::new(Orientation::Vertical, 16);
    content_slot.set_margin_top(20);
    content_slot.set_margin_bottom(24);
    content_slot.set_margin_start(22);
    content_slot.set_margin_end(22);
    content_slot.set_hexpand(true);

    let right_sc = make_scrolled_list(&content_slot);
    right_sc.add_css_class("milo-panel-canvas");
    right_col.append(&subbar_slot);
    right_col.append(&right_sc);

    root.append(&nav_sc);
    root.append(&right_col);
    win.set_child(Some(&root));

    let render: Rc<RefCell<Option<Rc<dyn Fn()>>>> = Rc::new(RefCell::new(None));
    let render_ref = render.clone();
    let ctrl_c = ctrl.clone();
    let active_cat_c = active_cat.clone();
    let active_sub_c = active_sub.clone();
    let last_route_c = last_rendered_route.clone();
    let auto_offer_c = auto_offer_requested.clone();
    let adv_hosts_c = show_advanced_hosts.clone();
    let subs_ui_c = subs_ui_state.clone();
    let nav_c = nav_slot.clone();
    let subbar_c = subbar_slot.clone();
    let content_c = content_slot.clone();
    let right_sc_c = right_sc.clone();
    let win_weak = win.downgrade();

    // Esc pops Level-3 sub-route back to Level-2 first, then closes modal.
    {
        let key_ctrl = EventControllerKey::new();
        let sub_esc = active_sub.clone();
        let rf_esc = render.clone();
        let win_esc = win.downgrade();
        key_ctrl.connect_key_pressed(move |_, key, _, _| {
            if key == gdk::Key::Escape {
                let has_sub = *sub_esc.borrow() != SettingsSubRoute::None;
                if has_sub {
                    *sub_esc.borrow_mut() = SettingsSubRoute::None;
                    if let Some(f) = rf_esc.borrow().as_ref() {
                        f();
                    }
                    return glib::Propagation::Stop;
                }
                if let Some(w) = win_esc.upgrade() {
                    w.close();
                }
                return glib::Propagation::Stop;
            }
            glib::Propagation::Proceed
        });
        win.add_controller(key_ctrl);
    }

    let rebuild: Rc<dyn Fn()> = Rc::new(move || {
        let Some(win_up) = win_weak.upgrade() else {
            return;
        };
        let cur_cat = *active_cat_c.borrow();
        let cur_sub = active_sub_c.borrow().clone();
        let prev_route = last_route_c.borrow().clone();
        let same_route = prev_route.0 == cur_cat && prev_route.1 == cur_sub;
        let saved_scroll = if same_route {
            right_sc_c.vadjustment().value()
        } else {
            0.0
        };
        *last_route_c.borrow_mut() = (cur_cat, cur_sub.clone());

        clear_box(&nav_c);
        clear_box(&subbar_c);
        clear_box(&content_c);

        // Left Level-1 Grouped Sidebar (exact 3 groups & 10 rows matching Android SettingsView.kt ROOT)
        let nav_pad = GtkBox::new(Orientation::Vertical, 4);
        nav_pad.set_margin_top(10);
        nav_pad.set_margin_bottom(14);
        nav_pad.set_margin_start(10);
        nav_pad.set_margin_end(10);

        let groups: [(&str, &[(SettingsCategory, &str, MiloIcon)]); 3] = [
            (
                t("通用与体验", "General"),
                &[
                    (SettingsCategory::Language, t("语言", "Language"), MiloIcon::Globe),
                    (
                        SettingsCategory::Appearance,
                        t("外观与排版", "Appearance"),
                        MiloIcon::ThemeToggle,
                    ),
                    (
                        SettingsCategory::Notifications,
                        t("通知与后台连接", "Notifications & Sync"),
                        MiloIcon::Zap,
                    ),
                    (
                        SettingsCategory::Interaction,
                        t("触感与功能入口", "Haptics & Shortcuts"),
                        MiloIcon::Panel,
                    ),
                ],
            ),
            (
                t("代理与工作区", "Agents & Workspace"),
                &[
                    (
                        SettingsCategory::Hosts,
                        t("连接电脑", "Connect Computer"),
                        MiloIcon::Devices,
                    ),
                    (
                        SettingsCategory::Subscriptions,
                        t("提供商与用量", "Providers & Usage"),
                        MiloIcon::Usage,
                    ),
                    (
                        SettingsCategory::ProjectManagement,
                        t("项目管理", "Projects"),
                        MiloIcon::Folder,
                    ),
                    (
                        SettingsCategory::Execution,
                        t("默认模型与执行偏好", "Models & Execution"),
                        MiloIcon::Sparkle,
                    ),
                ],
            ),
            (
                t("数据与关于", "Data & About"),
                &[
                    (
                        SettingsCategory::DataStorage,
                        t("数据、归档与缓存", "Data & Storage"),
                        MiloIcon::Archive,
                    ),
                    (
                        SettingsCategory::About,
                        t("关于 Milo", "About Milo"),
                        MiloIcon::Code,
                    ),
                ],
            ),
        ];

        for (group_title, items) in groups {
            let gh = Label::new(Some(group_title));
            gh.add_css_class("milo-settings-group-hdr");
            gh.set_xalign(0.0);
            nav_pad.append(&gh);

            for &(cat, label, ic) in items {
                let b = Button::new();
                b.add_css_class("milo-sidebar-row");
                if cur_cat == cat {
                    b.add_css_class("active");
                }
                let r = GtkBox::new(Orientation::Horizontal, 9);
                r.set_valign(Align::Center);
                r.append(&icon_widget(ic, 15, None, 1.85));
                let l = Label::new(Some(label));
                l.set_xalign(0.0);
                l.set_ellipsize(pango::EllipsizeMode::End);
                r.append(&l);
                b.set_child(Some(&r));
                let ac = active_cat_c.clone();
                let asub = active_sub_c.clone();
                let rf = render_ref.clone();
                b.connect_clicked(move |_| {
                    *ac.borrow_mut() = cat;
                    *asub.borrow_mut() = SettingsSubRoute::None;
                    if let Some(f) = rf.borrow().as_ref() {
                        f();
                    }
                });
                nav_pad.append(&b);
            }
        }
        nav_c.append(&nav_pad);

        let trigger = {
            let rf = render_ref.clone();
            Rc::new(move || {
                if let Some(f) = rf.borrow().as_ref() {
                    f();
                }
            })
        };

        // Level-3 Breadcrumb Back Header when drilled in
        if cur_sub != SettingsSubRoute::None {
            let subbar = GtkBox::new(Orientation::Horizontal, 8);
            subbar.add_css_class("milo-settings-subbar");
            subbar.set_valign(Align::Center);

            let back_btn = Button::new();
            back_btn.add_css_class("milo-pill-btn");
            let br = GtkBox::new(Orientation::Horizontal, 5);
            br.set_valign(Align::Center);
            br.append(&icon_widget(MiloIcon::Back, 13, None, 2.0));
            br.append(&Label::new(Some(active_level2_title(cur_cat))));
            back_btn.set_child(Some(&br));
            {
                let asub = active_sub_c.clone();
                let tr = trigger.clone();
                back_btn.connect_clicked(move |_| {
                    *asub.borrow_mut() = SettingsSubRoute::None;
                    tr();
                });
            }
            subbar.append(&back_btn);
            subbar.append(&icon_widget(MiloIcon::ChevronRight, 12, None, 1.85));
            let l3_title = Label::new(Some(&active_level3_title(&ctrl_c, &cur_sub)));
            l3_title.add_css_class("milo-title");
            l3_title.set_xalign(0.0);
            l3_title.set_ellipsize(pango::EllipsizeMode::End);
            subbar.append(&l3_title);
            subbar_c.append(&subbar);
        }

        // Dispatch Level-2 or Level-3 content
        match cur_cat {
            SettingsCategory::Language => {
                build_language_settings(&ctrl_c, &content_c, &win_up, trigger)
            }
            SettingsCategory::Appearance => {
                build_appearance_settings(&ctrl_c, &content_c, &win_up, trigger)
            }
            SettingsCategory::Notifications => {
                build_notifications_settings(&ctrl_c, &content_c)
            }
            SettingsCategory::Interaction => {
                build_interaction_settings(&ctrl_c, &content_c, trigger)
            }
            SettingsCategory::Hosts => build_hosts_settings(
                &ctrl_c,
                &content_c,
                &win_up,
                &auto_offer_c,
                &adv_hosts_c,
                trigger,
            ),
            SettingsCategory::Subscriptions => {
                build_subscriptions_settings(&ctrl_c, &content_c, &win_up, &subs_ui_c, trigger)
            }
            SettingsCategory::ProjectManagement => match &cur_sub {
                SettingsSubRoute::WorktreeLocation => {
                    build_worktree_location_settings(&ctrl_c, &content_c, trigger)
                }
                SettingsSubRoute::ProjectDetail(pid) => build_project_detail_settings(
                    &ctrl_c,
                    &content_c,
                    &win_up,
                    pid,
                    &active_sub_c,
                    trigger,
                ),
                _ => build_project_management_settings(
                    &ctrl_c,
                    &content_c,
                    &win_up,
                    &active_sub_c,
                    trigger,
                ),
            },
            SettingsCategory::Execution => match &cur_sub {
                SettingsSubRoute::DefaultModel => {
                    build_default_model_settings(&ctrl_c, &content_c, trigger)
                }
                SettingsSubRoute::DefaultPermission => {
                    build_default_permission_settings(&ctrl_c, &content_c, trigger)
                }
                _ => build_execution_settings(&ctrl_c, &content_c, &active_sub_c, trigger),
            },
            SettingsCategory::DataStorage => match &cur_sub {
                SettingsSubRoute::ArchivedSessions => {
                    build_archived_sessions_settings(&ctrl_c, &content_c, &win_up, trigger)
                }
                _ => build_data_storage_settings(&ctrl_c, &content_c, &active_sub_c, trigger),
            },
            SettingsCategory::About => build_about_settings(&ctrl_c, &content_c),
        }

        let sc_restore = right_sc_c.clone();
        glib::idle_add_local_once(move || {
            let adj = sc_restore.vadjustment();
            let max_v = (adj.upper() - adj.page_size()).max(0.0);
            adj.set_value(saved_scroll.clamp(0.0, max_v));
        });
    });

    *render.borrow_mut() = Some(rebuild.clone());

    {
        let rf_live = render.clone();
        let w_live = win.downgrade();
        ctrl.set_settings_refresh_hook(Some(Rc::new(move || {
            let Some(w) = w_live.upgrade() else {
                return;
            };
            if let Some(fw) = gtk4::prelude::GtkWindowExt::focus(&w) {
                if fw.is::<gtk4::Editable>()
                    || fw.is::<Entry>()
                    || fw.is::<PasswordEntry>()
                    || fw.is::<gtk4::Text>()
                {
                    return;
                }
            }
            if let Some(f) = rf_live.borrow().as_ref() {
                f();
            }
        })));
    }
    {
        let rf_cl = render.clone();
        let c_cl = ctrl.clone();
        win.connect_close_request(move |_| {
            c_cl.set_settings_refresh_hook(None);
            *rf_cl.borrow_mut() = None;
            glib::Propagation::Proceed
        });
    }

    rebuild();
    win.present();
}

// ============================================================================
// Shared Android-Parity Settings Row & Section Primitives
// ============================================================================

fn append_section_title(parent: &GtkBox, title: &str) {
    let l = Label::new(Some(title));
    l.add_css_class("milo-section-title");
    l.set_xalign(0.0);
    parent.append(&l);
}

fn append_section_footer(parent: &GtkBox, text: &str) {
    let l = Label::new(Some(text));
    l.add_css_class("milo-settings-footer");
    l.set_xalign(0.0);
    l.set_wrap(true);
    parent.append(&l);
}

fn make_settings_card() -> GtkBox {
    let card = GtkBox::new(Orientation::Vertical, 0);
    card.add_css_class("milo-settings-card");
    card
}

fn append_divider(card: &GtkBox) {
    let sep = GtkBox::new(Orientation::Horizontal, 0);
    sep.add_css_class("milo-settings-divider");
    card.append(&sep);
}

fn append_nav_row(
    card: &GtkBox,
    icon: Option<MiloIcon>,
    title: &str,
    subtitle: Option<&str>,
    value_label: Option<&str>,
    divider_above: bool,
    on_click: impl Fn() + 'static,
) {
    if divider_above {
        append_divider(card);
    }
    let btn = Button::new();
    btn.add_css_class("milo-settings-row");
    let row = GtkBox::new(Orientation::Horizontal, 12);
    row.set_valign(Align::Center);

    if let Some(ic) = icon {
        let icon_box = GtkBox::new(Orientation::Horizontal, 0);
        icon_box.add_css_class("milo-settings-icon-box");
        icon_box.set_valign(Align::Center);
        icon_box.set_halign(Align::Center);
        let w = icon_widget(ic, 15, None, 1.85);
        w.set_halign(Align::Center);
        w.set_valign(Align::Center);
        w.set_hexpand(true);
        icon_box.append(&w);
        row.append(&icon_box);
    }

    let col = GtkBox::new(Orientation::Vertical, 2);
    col.set_hexpand(true);
    let tl = Label::new(Some(title));
    tl.set_xalign(0.0);
    tl.set_ellipsize(pango::EllipsizeMode::End);
    col.append(&tl);
    if let Some(sub) = subtitle.filter(|s| !s.is_empty()) {
        let sl = Label::new(Some(sub));
        sl.add_css_class("milo-muted");
        sl.set_xalign(0.0);
        sl.set_wrap(true);
        col.append(&sl);
    }
    row.append(&col);

    if let Some(val) = value_label.filter(|s| !s.is_empty()) {
        let vl = Label::new(Some(val));
        vl.add_css_class("milo-muted");
        vl.set_ellipsize(pango::EllipsizeMode::Middle);
        vl.set_max_width_chars(24);
        row.append(&vl);
    }

    row.append(&icon_widget(MiloIcon::ChevronRight, 14, None, 1.85));
    btn.set_child(Some(&row));
    btn.connect_clicked(move |_| on_click());
    card.append(&btn);
}

fn append_option_check_row(
    ctrl: &Rc<AppController>,
    card: &GtkBox,
    title: &str,
    subtitle: Option<&str>,
    selected: bool,
    provider_logo: Option<&str>,
    right_badge: Option<&str>,
    divider_above: bool,
    on_click: impl Fn() + 'static,
) {
    if divider_above {
        append_divider(card);
    }
    let btn = Button::new();
    btn.add_css_class("milo-settings-row");
    let row = GtkBox::new(Orientation::Horizontal, 12);
    row.set_valign(Align::Center);

    if let Some(prov) = provider_logo {
        let icon_box = GtkBox::new(Orientation::Horizontal, 0);
        icon_box.add_css_class("milo-settings-icon-box");
        icon_box.set_valign(Align::Center);
        icon_box.set_halign(Align::Center);
        let w = provider_icon_widget(prov, 17);
        w.set_halign(Align::Center);
        w.set_valign(Align::Center);
        w.set_hexpand(true);
        icon_box.append(&w);
        row.append(&icon_box);
    }

    let col = GtkBox::new(Orientation::Vertical, 2);
    col.set_hexpand(true);
    let tl = Label::new(Some(title));
    if selected {
        tl.add_css_class("milo-title");
    }
    tl.set_xalign(0.0);
    tl.set_ellipsize(pango::EllipsizeMode::End);
    col.append(&tl);
    if let Some(sub) = subtitle.filter(|s| !s.is_empty()) {
        let sl = Label::new(Some(sub));
        sl.add_css_class("milo-muted");
        sl.set_xalign(0.0);
        sl.set_wrap(true);
        col.append(&sl);
    }
    row.append(&col);

    if let Some(badge) = right_badge.filter(|s| !s.is_empty()) {
        let bl = Label::new(Some(badge));
        bl.add_css_class("milo-badge");
        row.append(&bl);
    }

    let pal = ctrl.palette();
    if selected {
        row.append(&icon_widget(MiloIcon::Check, 16, Some(&pal.accent), 2.2));
    } else {
        let ph = GtkBox::new(Orientation::Horizontal, 0);
        ph.set_size_request(16, 16);
        row.append(&ph);
    }

    btn.set_child(Some(&row));
    btn.connect_clicked(move |_| on_click());
    card.append(&btn);
}

fn append_switch_row(
    card: &GtkBox,
    title: &str,
    subtitle: Option<&str>,
    checked: bool,
    divider_above: bool,
    on_toggle: impl Fn(bool) + 'static,
) {
    if divider_above {
        append_divider(card);
    }
    let row = GtkBox::new(Orientation::Horizontal, 12);
    row.add_css_class("milo-settings-row-static");
    row.set_valign(Align::Center);

    let col = GtkBox::new(Orientation::Vertical, 2);
    col.set_hexpand(true);
    let tl = Label::new(Some(title));
    tl.set_xalign(0.0);
    col.append(&tl);
    if let Some(sub) = subtitle.filter(|s| !s.is_empty()) {
        let sl = Label::new(Some(sub));
        sl.add_css_class("milo-muted");
        sl.set_xalign(0.0);
        sl.set_wrap(true);
        col.append(&sl);
    }
    row.append(&col);

    let sw = Switch::new();
    sw.set_active(checked);
    sw.set_valign(Align::Center);
    sw.connect_state_set(move |_, active| {
        on_toggle(active);
        glib::Propagation::Proceed
    });
    row.append(&sw);
    card.append(&row);
}

fn append_info_row(card: &GtkBox, label: &str, value: &str, divider_above: bool) {
    if divider_above {
        append_divider(card);
    }
    let row = GtkBox::new(Orientation::Horizontal, 12);
    row.add_css_class("milo-settings-row-static");
    row.set_valign(Align::Center);
    let l = Label::new(Some(label));
    l.set_xalign(0.0);
    l.set_hexpand(true);
    row.append(&l);
    let v = Label::new(Some(value));
    v.add_css_class("milo-secondary");
    v.set_selectable(true);
    v.set_ellipsize(pango::EllipsizeMode::Middle);
    row.append(&v);
    card.append(&row);
}

fn append_segmented_row<T: Copy + PartialEq + 'static>(
    card: &GtkBox,
    title: &str,
    options: &[(T, &str)],
    selected: T,
    subtitle: Option<&str>,
    divider_above: bool,
    on_select: Rc<dyn Fn(T)>,
) {
    if divider_above {
        append_divider(card);
    }
    let wrap = GtkBox::new(Orientation::Vertical, 8);
    wrap.add_css_class("milo-settings-row-static");
    let tl = Label::new(Some(title));
    tl.set_xalign(0.0);
    wrap.append(&tl);

    let track = GtkBox::new(Orientation::Horizontal, 4);
    track.add_css_class("milo-segmented-track");
    track.set_homogeneous(true);
    for &(val, lbl) in options {
        let b = Button::with_label(lbl);
        b.add_css_class("milo-seg-btn");
        if val == selected {
            b.add_css_class("active");
        }
        let cb = on_select.clone();
        b.connect_clicked(move |_| cb(val));
        track.append(&b);
    }
    wrap.append(&track);

    if let Some(sub) = subtitle.filter(|s| !s.is_empty()) {
        let sl = Label::new(Some(sub));
        sl.add_css_class("milo-muted");
        sl.set_xalign(0.0);
        sl.set_wrap(true);
        wrap.append(&sl);
    }
    card.append(&wrap);
}

// ============================================================================
// Level-2: LANGUAGE
// ============================================================================

fn build_language_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    win: &Window,
    refresh_modal: Rc<dyn Fn()>,
) {
    append_section_title(box_el, t("界面语言", "App Language"));
    let cur_lang = ctrl.state.borrow().prefs.app_language;
    let sys_en = detect_system_is_english();
    let card = make_settings_card();

    let rows = [
        (
            AppLanguage::SYSTEM,
            t("跟随系统", "Follow System"),
            t("自动匹配系统首选语言", "Match your system language"),
        ),
        (
            AppLanguage::ZH_CN,
            "简体中文",
            t("始终以简体中文显示界面", "Always use Simplified Chinese"),
        ),
        (
            AppLanguage::EN,
            "English",
            t("Always use English", "Always use English"),
        ),
    ];

    for (idx, (lang, title, sub)) in rows.into_iter().enumerate() {
        let badge = if lang == AppLanguage::SYSTEM && cur_lang == AppLanguage::SYSTEM {
            Some(if sys_en {
                t("当前英文", "Now English")
            } else {
                t("当前中文", "Now Chinese")
            })
        } else {
            None
        };
        let c = ctrl.clone();
        let w = win.downgrade();
        let rm = refresh_modal.clone();
        append_option_check_row(
            ctrl,
            &card,
            title,
            Some(sub),
            cur_lang == lang,
            None,
            badge,
            idx > 0,
            move || {
                c.set_app_language(lang);
                if let Some(win_up) = w.upgrade() {
                    win_up.set_title(Some(t("设置", "Settings")));
                }
                rm();
            },
        );
    }
    box_el.append(&card);
}

// ============================================================================
// Level-2: APPEARANCE (+ Level-3 HSV Custom Color Dialog)
// ============================================================================

fn build_appearance_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    win: &Window,
    refresh_modal: Rc<dyn Fn()>,
) {
    let (mode, preset, custom_hex, scale, code_wrap, is_dark_now) = {
        let st = ctrl.state.borrow();
        (
            st.prefs.theme_mode,
            st.prefs.theme_color_preset,
            st.prefs.custom_theme_color_hex.clone(),
            st.prefs.chat_font_scale,
            st.prefs.code_word_wrap,
            st.effective_dark(),
        )
    };

    // 1. Theme Mode
    append_section_title(box_el, t("主题模式", "Theme Mode"));
    let theme_card = make_settings_card();
    let theme_rows = [
        (ThemeMode::SYSTEM, t("跟随系统", "System")),
        (ThemeMode::LIGHT, t("浅色", "Light")),
        (ThemeMode::DARK, t("深色", "Dark")),
    ];
    for (idx, (m, lbl)) in theme_rows.into_iter().enumerate() {
        let badge = if m == ThemeMode::SYSTEM && mode == ThemeMode::SYSTEM {
            Some(if is_dark_now {
                t("当前深色", "Now Dark")
            } else {
                t("当前浅色", "Now Light")
            })
        } else {
            None
        };
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        append_option_check_row(
            ctrl,
            &theme_card,
            lbl,
            None,
            mode == m,
            None,
            badge,
            idx > 0,
            move || {
                c.set_theme_mode(m);
                rm();
            },
        );
    }
    box_el.append(&theme_card);

    // 2. Theme Accent + Live Preview Canvas + 4x2 Swatch Grid
    append_section_title(box_el, t("主题颜色", "Theme Accent"));
    let accent_card = make_settings_card();
    let accent_pad = GtkBox::new(Orientation::Vertical, 12);
    accent_pad.set_margin_top(14);
    accent_pad.set_margin_bottom(14);
    accent_pad.set_margin_start(14);
    accent_pad.set_margin_end(14);

    // Preview canvas (1:1 Android SettingsView.kt)
    let preview_canvas = GtkBox::new(Orientation::Vertical, 10);
    preview_canvas.add_css_class("milo-settings-preview-canvas");

    let top_preview = GtkBox::new(Orientation::Horizontal, 8);
    top_preview.set_valign(Align::Center);
    let dot_preview = GtkBox::new(Orientation::Horizontal, 0);
    dot_preview.add_css_class("milo-live-dot");
    dot_preview.set_valign(Align::Center);
    top_preview.append(&dot_preview);

    let pill_preview = Label::new(Some(t("已整理好", "Summary ready")));
    pill_preview.add_css_class("milo-settings-preview-pill");
    top_preview.append(&pill_preview);

    let link_preview = Label::new(Some(t("查看摘要", "View summary")));
    link_preview.add_css_class("milo-settings-preview-link");
    top_preview.append(&link_preview);
    preview_canvas.append(&top_preview);

    let bubble_row = GtkBox::new(Orientation::Horizontal, 0);
    bubble_row.set_halign(Align::End);
    let bubble_lbl = Label::new(Some(t("帮我整理一下", "Summarize this")));
    bubble_lbl.add_css_class("milo-settings-preview-bubble");
    bubble_row.append(&bubble_lbl);
    preview_canvas.append(&bubble_row);
    accent_pad.append(&preview_canvas);

    // 4x2 Swatch Grid
    let pal = ctrl.palette();
    for chunk in ThemeColorPreset::ALL.chunks(4) {
        let row = GtkBox::new(Orientation::Horizontal, 6);
        row.set_homogeneous(true);
        for &p in chunk {
            let is_sel = preset == p;
            let b = Button::new();
            b.add_css_class("milo-settings-swatch-btn");
            if is_sel {
                b.add_css_class("active");
            }
            let cell = GtkBox::new(Orientation::Vertical, 5);
            cell.set_halign(Align::Center);

            let swatch_hex = p.swatch_hex(is_dark_now, &custom_hex);
            let ring = DrawingArea::new();
            ring.set_content_width(28);
            ring.set_content_height(28);
            ring.set_halign(Align::Center);
            let sw_hex = swatch_hex.clone();
            let ring_stroke = if is_sel {
                pal.text_primary.clone()
            } else {
                pal.border_strong.clone()
            };
            ring.set_draw_func(move |_w, cr, width, height| {
                let cx = width as f64 * 0.5;
                let cy = height as f64 * 0.5;
                let r = (width.min(height) as f64) * 0.5 - 1.5;
                let (rr, gg, bb, aa) = parse_hex_rgba_f64(&sw_hex);
                cr.set_source_rgba(rr, gg, bb, aa);
                cr.arc(cx, cy, r, 0.0, std::f64::consts::TAU);
                let _ = cr.fill_preserve();
                let (sr, sg, sb, sa) = parse_hex_rgba_f64(&ring_stroke);
                cr.set_source_rgba(sr, sg, sb, sa);
                cr.set_line_width(if is_sel { 2.0 } else { 1.0 });
                let _ = cr.stroke();
                if is_sel {
                    let lum = 0.2126 * rr + 0.7152 * gg + 0.0722 * bb;
                    if lum > 0.45 {
                        cr.set_source_rgba(0.05, 0.05, 0.05, 1.0);
                    } else {
                        cr.set_source_rgba(1.0, 1.0, 1.0, 1.0);
                    }
                    cr.set_line_width(2.0);
                    cr.move_to(cx - 5.0, cy + 0.5);
                    cr.line_to(cx - 1.5, cy + 4.0);
                    cr.line_to(cx + 5.5, cy - 3.5);
                    let _ = cr.stroke();
                }
            });
            cell.append(&ring);

            let lbl = Label::new(Some(p.label()));
            lbl.add_css_class(if is_sel { "milo-title" } else { "milo-muted" });
            cell.append(&lbl);
            b.set_child(Some(&cell));

            let c = ctrl.clone();
            let w_weak = win.downgrade();
            let rm = refresh_modal.clone();
            let init_hex = custom_hex.clone();
            b.connect_clicked(move |_| {
                if p == ThemeColorPreset::CUSTOM {
                    if let Some(parent_win) = w_weak.upgrade() {
                        let c2 = c.clone();
                        let rm2 = rm.clone();
                        open_custom_color_dialog(&parent_win, &c, &init_hex, move |chosen_hex| {
                            {
                                let mut st = c2.state.borrow_mut();
                                st.prefs.theme_color_preset = ThemeColorPreset::CUSTOM;
                                st.prefs.custom_theme_color_hex = chosen_hex;
                                st.save_prefs();
                            }
                            c2.apply_theme_css();
                            c2.refresh_all();
                            rm2();
                        });
                    }
                } else {
                    {
                        let mut st = c.state.borrow_mut();
                        st.prefs.theme_color_preset = p;
                        st.save_prefs();
                    }
                    c.apply_theme_css();
                    c.refresh_all();
                    rm();
                }
            });
            row.append(&b);
        }
        accent_pad.append(&row);
    }
    accent_card.append(&accent_pad);
    box_el.append(&accent_card);

    // 3. Chat Typography
    append_section_title(box_el, t("会话阅读排版", "Chat Typography"));
    let reading_card = make_settings_card();

    let typo_wrap = GtkBox::new(Orientation::Vertical, 5);
    typo_wrap.add_css_class("milo-settings-typo-box");
    typo_wrap.set_margin_top(14);
    typo_wrap.set_margin_bottom(4);
    typo_wrap.set_margin_start(14);
    typo_wrap.set_margin_end(14);

    let tp_hdr = Label::new(Some(&if is_english() {
        format!("Preview · {}", scale.label())
    } else {
        format!("排版预览 · {}", scale.label())
    }));
    tp_hdr.add_css_class("milo-muted");
    tp_hdr.set_xalign(0.0);
    typo_wrap.append(&tp_hdr);

    let tp_body = Label::new(Some(t(
        "用 git worktree 为新功能创建独立工作区。",
        "Use git worktree to create a workspace for a new feature.",
    )));
    tp_body.add_css_class("milo-msg-body");
    tp_body.set_xalign(0.0);
    tp_body.set_wrap(true);
    typo_wrap.append(&tp_body);
    reading_card.append(&typo_wrap);

    let scale_opts = [
        (ChatFontScale::COMPACT, ChatFontScale::COMPACT.label()),
        (ChatFontScale::STANDARD, ChatFontScale::STANDARD.label()),
        (ChatFontScale::LARGE, ChatFontScale::LARGE.label()),
    ];
    let c_sc = ctrl.clone();
    let rm_sc = refresh_modal.clone();
    append_segmented_row(
        &reading_card,
        t("会话正文字号", "Message Font Size"),
        &scale_opts,
        scale,
        None,
        false,
        Rc::new(move |next_scale| {
            {
                let mut st = c_sc.state.borrow_mut();
                st.prefs.chat_font_scale = next_scale;
                st.save_prefs();
            }
            c_sc.apply_theme_css();
            rm_sc();
        }),
    );

    let c_cw = ctrl.clone();
    append_switch_row(
        &reading_card,
        t("代码块自动折行", "Wrap Code Blocks"),
        None,
        code_wrap,
        true,
        move |active| {
            let mut st = c_cw.state.borrow_mut();
            st.prefs.code_word_wrap = active;
            st.save_prefs();
        },
    );
    box_el.append(&reading_card);
}

// ============================================================================
// Level-2: NOTIFICATIONS
// ============================================================================

fn build_notifications_settings(ctrl: &Rc<AppController>, box_el: &GtkBox) {
    let (n_approval, n_complete, keep_alive) = {
        let st = ctrl.state.borrow();
        (
            st.prefs.notify_on_approval,
            st.prefs.notify_on_complete,
            st.prefs.keep_background_stream_alive,
        )
    };

    append_section_title(box_el, t("任务推送提醒", "Task Notifications"));
    let push_card = make_settings_card();
    {
        let c = ctrl.clone();
        append_switch_row(
            &push_card,
            t("待审批提醒", "Approval Alerts"),
            None,
            n_approval,
            false,
            move |active| {
                let mut st = c.state.borrow_mut();
                st.prefs.notify_on_approval = active;
                st.save_prefs();
            },
        );
    }
    {
        let c = ctrl.clone();
        append_switch_row(
            &push_card,
            t("任务完成与异常提醒", "Completion & Error Alerts"),
            None,
            n_complete,
            true,
            move |active| {
                let mut st = c.state.borrow_mut();
                st.prefs.notify_on_complete = active;
                st.save_prefs();
            },
        );
    }
    box_el.append(&push_card);

    append_section_title(box_el, t("连接保活", "Connection Keep-Alive"));
    let conn_card = make_settings_card();
    {
        let c = ctrl.clone();
        append_switch_row(
            &conn_card,
            t("后台流式保活", "Keep Background Stream Alive"),
            None,
            keep_alive,
            false,
            move |active| {
                let mut st = c.state.borrow_mut();
                st.prefs.keep_background_stream_alive = active;
                st.save_prefs();
            },
        );
    }
    box_el.append(&conn_card);
    append_section_footer(
        box_el,
        t(
            "关闭后台保活可降低驻留功耗；重新打开应用时会自动向宿主机补全断点输出。",
            "Disabling saves battery; reopening the app automatically resumes missed deltas from your host.",
        ),
    );
}

// ============================================================================
// Level-2: INTERACTION
// ============================================================================

fn build_interaction_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    refresh_modal: Rc<dyn Fn()>,
) {
    let (haptics_on, connect_style, mp_scheme) = {
        let st = ctrl.state.borrow();
        (
            st.prefs.haptics_enabled,
            st.prefs.haptic_connect_style,
            st.prefs.mini_program_scheme,
        )
    };

    append_section_title(box_el, t("触觉反馈", "Haptics"));
    let hap_card = make_settings_card();
    {
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        append_switch_row(
            &hap_card,
            t("线性马达触觉反馈", "Haptic Feedback"),
            None,
            haptics_on,
            false,
            move |active| {
                {
                    let mut st = c.state.borrow_mut();
                    st.prefs.haptics_enabled = active;
                    st.save_prefs();
                }
                rm();
            },
        );
    }
    if haptics_on {
        let style_opts: Vec<(HapticConnectStyle, &str)> = HapticConnectStyle::ALL
            .iter()
            .map(|&s| (s, s.label()))
            .collect();
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        append_segmented_row(
            &hap_card,
            t("连接触感", "Connection Feel"),
            &style_opts,
            connect_style,
            None,
            true,
            Rc::new(move |next_style| {
                {
                    let mut st = c.state.borrow_mut();
                    st.prefs.haptic_connect_style = next_style;
                    st.save_prefs();
                }
                rm();
            }),
        );
    }
    box_el.append(&hap_card);

    append_section_title(box_el, t("小程序唤起方式", "Mini-App Entry Layout"));
    let mp_card = make_settings_card();
    let mp_opts: Vec<(MiniProgramScheme, &str)> = MiniProgramScheme::ALL
        .iter()
        .map(|&s| (s, s.label()))
        .collect();
    let c_mp = ctrl.clone();
    let rm_mp = refresh_modal.clone();
    append_segmented_row(
        &mp_card,
        t("入口布局", "Entry Layout"),
        &mp_opts,
        mp_scheme,
        Some(mp_scheme.description()),
        false,
        Rc::new(move |next_scheme| {
            {
                let mut st = c_mp.state.borrow_mut();
                st.prefs.mini_program_scheme = next_scheme;
                st.save_prefs();
            }
            rm_mp();
        }),
    );
    box_el.append(&mp_card);
}

// ============================================================================
// Level-2: HOSTS (All REVIEW_FIXES.md Security Controls + Android Parity)
// ============================================================================

fn build_hosts_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    win: &Window,
    auto_offer_requested: &Rc<Cell<bool>>,
    show_advanced_hosts: &Rc<Cell<bool>>,
    refresh_modal: Rc<dyn Fn()>,
) {
    let (hi, current_ws, safety, connected, connected_hosts, show_other_devices) = {
        let st = ctrl.state.borrow();
        (
            st.host_info.clone(),
            st.prefs.daemon_ws_url.clone(),
            st.safety_code.clone(),
            st.connected,
            st.connected_hosts.clone(),
            st.prefs.show_other_devices,
        )
    };

    // 1. Mobile Pairing QR Card (REVIEW_FIXES.md: 10-min offerToken, zero pairing codes)
    let qr_card = GtkBox::new(Orientation::Horizontal, 16);
    qr_card.add_css_class("milo-card");

    let offer_uri = hi.pairing_offer_uri.clone().unwrap_or_default();
    if offer_uri.is_empty() && connected && !auto_offer_requested.get() {
        auto_offer_requested.set(true);
        let c_auto = ctrl.clone();
        let rm_auto = refresh_modal.clone();
        let rx = ctrl.daemon.fetch_pair_offer_future(false);
        glib::MainContext::default().spawn_local(async move {
            if let Ok(Ok(info)) = rx.await {
                let uri = if !info.pairing_offer_uri.is_empty() {
                    info.pairing_offer_uri
                } else {
                    info.offer_uri
                };
                if !uri.is_empty() {
                    c_auto.state.borrow_mut().host_info.pairing_offer_uri = Some(uri);
                    rm_auto();
                }
            }
        });
    }
    if !offer_uri.is_empty() {
        qr_card.append(&qr_code_widget(&offer_uri, 164));
    } else {
        let placeholder = Label::new(Some(t(
            "等待守护进程生成配对二维码…",
            "Waiting for daemon to generate pairing QR code…",
        )));
        placeholder.add_css_class("milo-muted");
        qr_card.append(&placeholder);
    }

    let info_col = GtkBox::new(Orientation::Vertical, 8);
    info_col.set_hexpand(true);
    let t_lbl = Label::new(Some(t("扫码连接到这台电脑", "Scan to Pair This Computer")));
    t_lbl.add_css_class("milo-title");
    t_lbl.set_xalign(0.0);
    info_col.append(&t_lbl);

    let desc = Label::new(Some(t(
        "10 分钟内有效 · 手机扫码配对，刷新或撤销设备后旧链接立即作废。",
        "Valid 10 min · Scan with Milo Mobile to pair. Refreshing or revoking invalidates old links.",
    )));
    desc.add_css_class("milo-secondary");
    desc.set_wrap(true);
    desc.set_xalign(0.0);
    info_col.append(&desc);

    if !hi.tailscale_endpoints.is_empty() {
        let ts = Label::new(Some(&format!(
            "{}{}",
            t("Tailscale 节点：", "Tailscale Nodes: "),
            hi.tailscale_endpoints.join(" / ")
        )));
        ts.add_css_class("milo-mono");
        ts.add_css_class("milo-muted");
        ts.set_xalign(0.0);
        ts.set_wrap(true);
        ts.set_selectable(true);
        info_col.append(&ts);
    }

    let btn_row = GtkBox::new(Orientation::Horizontal, 8);
    let copy_uri = Button::with_label(t("复制链接", "Copy Link"));
    copy_uri.add_css_class("milo-primary-btn");
    {
        let c1 = ctrl.clone();
        let u1 = offer_uri.clone();
        copy_uri.connect_clicked(move |_| {
            if !u1.is_empty() {
                c1.copy_to_clipboard(&u1, t("已复制连接链接", "Pairing link copied"));
            }
        });
    }

    let rotate_btn = Button::with_label(t("刷新二维码", "Refresh QR"));
    rotate_btn.add_css_class("milo-pill-btn");
    {
        let c2 = ctrl.clone();
        let rm2 = refresh_modal.clone();
        rotate_btn.connect_clicked(move |_| {
            let c3 = c2.clone();
            let rm3 = rm2.clone();
            let rx = c2.daemon.fetch_pair_offer_future(true);
            glib::MainContext::default().spawn_local(async move {
                match rx.await {
                    Ok(Ok(info)) => {
                        let uri = if !info.pairing_offer_uri.is_empty() {
                            info.pairing_offer_uri
                        } else {
                            info.offer_uri
                        };
                        if !uri.is_empty() {
                            c3.state.borrow_mut().host_info.pairing_offer_uri = Some(uri);
                        }
                        c3.show_toast(t("已刷新二维码", "QR code refreshed"));
                        rm3();
                    }
                    Ok(Err(e)) => c3.show_toast(&e),
                    Err(_) => {}
                }
            });
        });
    }
    btn_row.append(&copy_uri);
    btn_row.append(&rotate_btn);
    info_col.append(&btn_row);
    qr_card.append(&info_col);
    box_el.append(&qr_card);

    // 2. Pending Devices Approval Banner (REVIEW_FIXES.md)
    let pending_devices: Vec<&PairedDevice> = hi
        .paired_devices
        .iter()
        .filter(|d| d.status.eq_ignore_ascii_case("PENDING"))
        .collect();
    if !pending_devices.is_empty() {
        for d in pending_devices {
            let ap_card = GtkBox::new(Orientation::Horizontal, 10);
            ap_card.add_css_class("milo-approval-card");
            ap_card.set_valign(Align::Center);
            let col = GtkBox::new(Orientation::Vertical, 2);
            col.set_hexpand(true);
            let nl = Label::new(Some(&if is_english() {
                format!("{} requests to connect", d.device_name)
            } else {
                format!("{} 请求连接", d.device_name)
            }));
            nl.add_css_class("milo-title");
            nl.set_xalign(0.0);
            col.append(&nl);
            if let Some(fp) = d.safety_fingerprint.as_deref().filter(|s| !s.is_empty()) {
                let fl = Label::new(Some(&format!("{}{fp}", t("安全码 ", "Safety Code "))));
                fl.add_css_class("milo-mono");
                fl.add_css_class("milo-secondary");
                fl.set_xalign(0.0);
                col.append(&fl);
            }
            ap_card.append(&col);

            let deny_b = Button::with_label(t("拒绝", "Deny"));
            deny_b.add_css_class("milo-pill-btn");
            {
                let cr = ctrl.clone();
                let did = d.device_id.clone();
                let rm = refresh_modal.clone();
                deny_b.connect_clicked(move |_| {
                    let rx = cr
                        .daemon
                        .call_rpc_future("device.revoke", json!({ "deviceId": did }), 8);
                    let c2 = cr.clone();
                    let rm2 = rm.clone();
                    glib::MainContext::default().spawn_local(async move {
                        let _ = rx.await;
                        c2.show_toast(t("已拒绝连接请求", "Connection request denied"));
                        rm2();
                    });
                });
            }
            let allow_b = Button::with_label(t("允许", "Allow"));
            allow_b.add_css_class("milo-primary-btn");
            {
                let ca = ctrl.clone();
                let did = d.device_id.clone();
                allow_b.connect_clicked(move |_| {
                    ca.daemon
                        .fire_rpc("device.approve", json!({ "deviceIdOrCode": did }));
                });
            }
            ap_card.append(&deny_b);
            ap_card.append(&allow_b);
            box_el.append(&ap_card);
        }
    }

    // 3. My Computers (Android parity section)
    if !connected_hosts.is_empty() {
        append_section_title(box_el, t("我的电脑", "My Computers"));
        let hosts_card = make_settings_card();
        for (idx, h_item) in connected_hosts.iter().enumerate() {
            if idx > 0 {
                append_divider(&hosts_card);
            }
            let row = GtkBox::new(Orientation::Horizontal, 10);
            row.add_css_class("milo-settings-row-static");
            row.set_valign(Align::Center);
            row.append(&icon_widget(MiloIcon::Laptop, 17, None, 1.85));
            let col = GtkBox::new(Orientation::Vertical, 2);
            col.set_hexpand(true);
            let nl = Label::new(Some(&h_item.name));
            nl.add_css_class("milo-title");
            nl.set_xalign(0.0);
            let st_txt = if h_item.is_current && connected {
                t("已连接", "Connected")
            } else {
                t("未连接", "Offline")
            };
            let sl = Label::new(Some(st_txt));
            sl.add_css_class("milo-muted");
            sl.set_xalign(0.0);
            col.append(&nl);
            col.append(&sl);
            row.append(&col);
            if h_item.is_current && connected {
                let tag = Label::new(Some(t("当前电脑", "Current Host")));
                tag.add_css_class("milo-secondary");
                row.append(&tag);
            } else if let Some(ep) = h_item.endpoint.clone().filter(|s| !s.is_empty()) {
                let sw_btn = Button::with_label(if h_item.is_current {
                    t("重连", "Reconnect")
                } else {
                    t("切换", "Switch")
                });
                sw_btn.add_css_class("milo-pill-btn");
                let c_sw = ctrl.clone();
                let rm_sw = refresh_modal.clone();
                let h_sid = h_item
                    .server_id
                    .clone()
                    .unwrap_or_else(|| h_item.id.clone());
                let h_name = h_item.name.clone();
                sw_btn.connect_clicked(move |_| {
                    let (tok, pk) = {
                        let mut st = c_sw.state.borrow_mut();
                        if st.prefs.daemon_ws_url != ep {
                            st.reset_transient_state_for_host_switch();
                        }
                        let is_local = crate::daemon::is_supervised_local_url(
                            &ep,
                            crate::daemon::DEFAULT_SUPERVISED_PORT,
                        );
                        if is_local {
                            st.prefs.daemon_ws_url = ep.clone();
                            st.prefs.remote_device_token = None;
                            st.prefs.remote_host_pub_key = None;
                            st.prefs.remote_host_name = None;
                            st.save_prefs();
                            (None, None)
                        } else {
                            let saved = st
                                .find_saved_remote_host(Some(&h_sid), Some(&ep))
                                .cloned();
                            let next_tok = saved
                                .as_ref()
                                .and_then(|r| r.device_token.clone())
                                .or_else(|| st.prefs.remote_device_token.clone());
                            let next_pk = saved
                                .as_ref()
                                .and_then(|r| r.host_pub_key.clone())
                                .or_else(|| st.prefs.remote_host_pub_key.clone());
                            st.prefs.daemon_ws_url = ep.clone();
                            st.prefs.remote_device_token = next_tok.clone();
                            st.prefs.remote_host_pub_key = next_pk.clone();
                            st.prefs.remote_host_name = Some(h_name.clone());
                            st.save_prefs();
                            (next_tok, next_pk)
                        }
                    };
                    c_sw.daemon.reconnect(ConnectionConfig {
                        ws_url: ep.clone(),
                        device_token: tok,
                        pinned_host_pub_key: pk,
                    });
                    rm_sw();
                });
                row.append(&sw_btn);
            }
            hosts_card.append(&row);
        }
        box_el.append(&hosts_card);
    }

    // 4. Paired Devices (Approved)
    let approved_devices: Vec<&PairedDevice> = hi
        .paired_devices
        .iter()
        .filter(|d| d.status.eq_ignore_ascii_case("APPROVED"))
        .collect();
    let paired_hdr = if approved_devices.is_empty() {
        t("已连接设备", "Paired Devices").to_string()
    } else if is_english() {
        format!("Paired Devices ({})", approved_devices.len())
    } else {
        format!("已连接设备 ({})", approved_devices.len())
    };
    append_section_title(box_el, &paired_hdr);
    let dev_card = make_settings_card();
    if approved_devices.is_empty() {
        let em = Label::new(Some(t("暂无已连接设备", "No paired devices yet")));
        em.add_css_class("milo-muted");
        em.add_css_class("milo-settings-row-static");
        em.set_xalign(0.0);
        dev_card.append(&em);
    } else {
        for (idx, d) in approved_devices.iter().enumerate() {
            if idx > 0 {
                append_divider(&dev_card);
            }
            let row = GtkBox::new(Orientation::Horizontal, 10);
            row.add_css_class("milo-settings-row-static");
            row.set_valign(Align::Center);
            row.append(&icon_widget(MiloIcon::Devices, 16, None, 1.85));
            let col = GtkBox::new(Orientation::Vertical, 2);
            col.set_hexpand(true);
            let nl = Label::new(Some(&d.device_name));
            nl.add_css_class("milo-title");
            nl.set_xalign(0.0);
            let transport_lbl = format_paired_device_transport(
                d.transport.as_deref(),
                d.remote_addr.as_deref(),
            );
            let sub = Label::new(Some(&format!(
                "{} · {}{}",
                transport_lbl,
                t("安全码 ", "Safety Code "),
                d.safety_fingerprint.as_deref().unwrap_or("—")
            )));
            sub.add_css_class("milo-muted");
            sub.set_xalign(0.0);
            col.append(&nl);
            col.append(&sub);
            row.append(&col);

            let rv_b = Button::with_label(t("断开", "Disconnect"));
            rv_b.add_css_class("milo-danger-btn");
            let cr = ctrl.clone();
            let did = d.device_id.clone();
            let rm_rv = refresh_modal.clone();
            rv_b.connect_clicked(move |_| {
                let rx = cr
                    .daemon
                    .call_rpc_future("device.revoke", json!({ "deviceId": did }), 8);
                let c_after = cr.clone();
                let rm_after = rm_rv.clone();
                glib::MainContext::default().spawn_local(async move {
                    let _ = rx.await;
                    c_after.show_toast(t(
                        "已撤销设备令牌并刷新二维码",
                        "Device token revoked; refreshing QR code",
                    ));
                    // REVIEW_FIXES.md: revoking a device invalidates old offerToken immediately.
                    let rx_offer = c_after.daemon.fetch_pair_offer_future(false);
                    if let Ok(Ok(info)) = rx_offer.await {
                        let uri = if !info.pairing_offer_uri.is_empty() {
                            info.pairing_offer_uri
                        } else {
                            info.offer_uri
                        };
                        if !uri.is_empty() {
                            c_after.state.borrow_mut().host_info.pairing_offer_uri = Some(uri);
                        }
                    }
                    rm_after();
                });
            });
            row.append(&rv_b);
            dev_card.append(&row);
        }
    }
    box_el.append(&dev_card);

    // 5. Remote Access + Collapsible Advanced Settings (Android + REVIEW_FIXES.md parity)
    let adv_card = make_settings_card();
    let tun_running = hi.tunnel_status.as_deref() == Some("running")
        && !hi.tunnel_url.as_deref().unwrap_or("").is_empty();
    let tun_starting = hi.tunnel_status.as_deref() == Some("starting");
    let tun_sub = if tun_running {
        hi.tunnel_url.as_deref()
    } else if tun_starting {
        Some(t("正在开启外出远程连接…", "Starting remote tunnel…"))
    } else {
        None
    };
    {
        let c_tun = ctrl.clone();
        append_switch_row(
            &adv_card,
            t("外出远程连接", "Remote Access"),
            tun_sub,
            tun_running || tun_starting,
            false,
            move |active| {
                if active {
                    c_tun.daemon.fire_rpc("tunnel.start", json!({}));
                    c_tun.show_toast(t("正在开启外出远程连接…", "Starting remote tunnel…"));
                } else {
                    c_tun.daemon.fire_rpc("tunnel.stop", json!({}));
                    c_tun.show_toast(t("已关闭远程连接", "Remote access stopped"));
                }
            },
        );
    }

    append_divider(&adv_card);
    let adv_expanded = show_advanced_hosts.get();
    let adv_toggle = Button::new();
    adv_toggle.add_css_class("milo-settings-row");
    let adv_hdr = GtkBox::new(Orientation::Horizontal, 8);
    adv_hdr.set_valign(Align::Center);
    let adv_lbl = Label::new(Some(t("高级设置", "Advanced Settings")));
    adv_lbl.set_xalign(0.0);
    adv_lbl.set_hexpand(true);
    adv_hdr.append(&adv_lbl);
    adv_hdr.append(&icon_widget(
        if adv_expanded {
            MiloIcon::ChevronDown
        } else {
            MiloIcon::ChevronRight
        },
        14,
        None,
        1.85,
    ));
    adv_toggle.set_child(Some(&adv_hdr));
    {
        let flag = show_advanced_hosts.clone();
        let rm = refresh_modal.clone();
        adv_toggle.connect_clicked(move |_| {
            flag.set(!flag.get());
            rm();
        });
    }
    adv_card.append(&adv_toggle);

    if adv_expanded {
        // 5.0 Built-in userspace Tailscale (tsnet — zero system TUN / VPN conflict)
        {
            append_divider(&adv_card);
            let ts_wrap = GtkBox::new(Orientation::Vertical, 8);
            ts_wrap.set_margin_start(16);
            ts_wrap.set_margin_end(16);
            ts_wrap.set_margin_top(12);
            ts_wrap.set_margin_bottom(12);

            let emb_ts_row = GtkBox::new(Orientation::Horizontal, 8);
            emb_ts_row.set_valign(Align::Center);
            let emb_ts_lbl = Label::new(Some(t(
                "内置 Tailscale：检测中…",
                "Built-in Tailscale: Checking…",
            )));
            emb_ts_lbl.add_css_class("milo-secondary");
            emb_ts_lbl.set_xalign(0.0);
            emb_ts_lbl.set_hexpand(true);
            emb_ts_lbl.set_ellipsize(pango::EllipsizeMode::End);
            emb_ts_row.append(&emb_ts_lbl);

            let emb_key_entry = PasswordEntry::new();
            emb_key_entry.add_css_class("milo-entry");
            emb_key_entry.set_show_peek_icon(true);
            emb_key_entry.set_placeholder_text(Some(t(
                "Auth Key（留空则浏览器登录）",
                "Auth Key (empty for browser sign-in)",
            )));

            let emb_ctrl_entry = Entry::new();
            emb_ctrl_entry.add_css_class("milo-entry");
            emb_ctrl_entry.set_placeholder_text(Some(t(
                "Headscale 控制服务器（选填）",
                "Headscale Control URL (optional)",
            )));

            let start_emb_ts = Button::with_label(t("启动 / 登录", "Start / Sign In"));
            start_emb_ts.add_css_class("milo-pill-btn");
            let stop_emb_ts = Button::with_label(t("停止", "Stop"));
            stop_emb_ts.add_css_class("milo-chip-btn");
            let logout_emb_ts = Button::with_label(t("退出账号", "Sign Out"));
            logout_emb_ts.add_css_class("milo-chip-btn");

            {
                let lbl_init = emb_ts_lbl.clone();
                let ctrl_entry_init = emb_ctrl_entry.clone();
                let rx_st = ctrl.daemon.call_rpc_future("tailscale.status", json!({}), 6);
                glib::MainContext::default().spawn_local(async move {
                    if let Ok(Ok(v)) = rx_st.await {
                        if let Some(emb_val) = v.get("embedded") {
                            if let Ok(st) = serde_json::from_value::<crate::models::EmbeddedTailscaleStatus>(emb_val.clone()) {
                                let status_str = if st.running {
                                    format!("{}{}", t("内置 Tailscale：已就绪 ", "Built-in Tailscale: Connected "), st.self_ip)
                                } else if st.enabled && !st.auth_url.is_empty() {
                                    t("内置 Tailscale：待浏览器授权", "Built-in Tailscale: Waiting for browser sign-in").to_string()
                                } else if st.enabled {
                                    t("内置 Tailscale：正在连接…", "Built-in Tailscale: Connecting…").to_string()
                                } else {
                                    t("内置 Tailscale：未开启（免系统 VPN）", "Built-in Tailscale: Off (No system VPN)").to_string()
                                };
                                lbl_init.set_text(&status_str);
                                if !st.control_url.is_empty() && ctrl_entry_init.text().is_empty() {
                                    ctrl_entry_init.set_text(&st.control_url);
                                }
                            }
                        }
                    }
                });
            }
            {
                let c_ets = ctrl.clone();
                let lbl_c = emb_ts_lbl.clone();
                let key_c = emb_key_entry.clone();
                let ctrl_c = emb_ctrl_entry.clone();
                start_emb_ts.connect_clicked(move |_| {
                    let auth_key = key_c.text().trim().to_string();
                    let control_url = ctrl_c.text().trim().to_string();
                    let interactive = auth_key.is_empty();
                    c_ets.show_toast(t("正在启动内置 Tailscale…", "Starting built-in Tailscale…"));
                    let rx = c_ets.daemon.call_rpc_future(
                        "tailscale.start",
                        json!({
                            "authKey": auth_key,
                            "controlUrl": control_url,
                            "interactive": interactive,
                        }),
                        12,
                    );
                    let c_done = c_ets.clone();
                    let lbl_done = lbl_c.clone();
                    glib::MainContext::default().spawn_local(async move {
                        match rx.await {
                            Ok(Ok(v)) => {
                                if let Ok(st) = serde_json::from_value::<crate::models::EmbeddedTailscaleStatus>(v) {
                                    if st.running {
                                        lbl_done.set_text(&format!(
                                            "{}{}",
                                            t("内置 Tailscale：已就绪 ", "Built-in Tailscale: Connected "),
                                            st.self_ip
                                        ));
                                        c_done.show_toast(&format!(
                                            "{}{}",
                                            t("内置 Tailscale 已连接 ", "Tailscale connected "),
                                            st.self_ip
                                        ));
                                    } else if !st.auth_url.is_empty() {
                                        lbl_done.set_text(t(
                                            "内置 Tailscale：待浏览器授权",
                                            "Built-in Tailscale: Waiting for browser sign-in",
                                        ));
                                        if crate::ui::is_valid_http_https_url(&st.auth_url) {
                                            c_done.open_external_uri(&st.auth_url);
                                            c_done.show_toast(t(
                                                "已打开浏览器授权页",
                                                "Opened browser authorization page",
                                            ));
                                        } else {
                                            c_done.show_toast(t(
                                                "已拦截非安全外部链接协议",
                                                "Blocked unsafe external link protocol",
                                            ));
                                        }
                                    }
                                }
                            }
                            Ok(Err(e)) => c_done.show_toast(&e),
                            Err(_) => {}
                        }
                    });
                });
            }
            {
                let c_stp = ctrl.clone();
                let lbl_stp = emb_ts_lbl.clone();
                stop_emb_ts.connect_clicked(move |_| {
                    c_stp.daemon.fire_rpc("tailscale.stop", json!({}));
                    lbl_stp.set_text(t(
                        "内置 Tailscale：未开启（免系统 VPN）",
                        "Built-in Tailscale: Off (No system VPN)",
                    ));
                    c_stp.show_toast(t("已关闭内置 Tailscale", "Built-in Tailscale stopped"));
                });
            }
            {
                let c_out = ctrl.clone();
                let lbl_out = emb_ts_lbl.clone();
                logout_emb_ts.connect_clicked(move |_| {
                    c_out.daemon.fire_rpc("tailscale.logout", json!({}));
                    lbl_out.set_text(t(
                        "内置 Tailscale：已退出账号",
                        "Built-in Tailscale: Signed out",
                    ));
                    c_out.show_toast(t("已退出内置 Tailscale 账号", "Signed out of Tailscale"));
                });
            }

            emb_ts_row.append(&start_emb_ts);
            emb_ts_row.append(&stop_emb_ts);
            emb_ts_row.append(&logout_emb_ts);
            ts_wrap.append(&emb_ts_row);

            let emb_opt_row = GtkBox::new(Orientation::Horizontal, 6);
            emb_opt_row.set_valign(Align::Center);
            emb_key_entry.set_hexpand(true);
            emb_ctrl_entry.set_hexpand(true);
            emb_opt_row.append(&emb_key_entry);
            emb_opt_row.append(&emb_ctrl_entry);
            ts_wrap.append(&emb_opt_row);
            adv_card.append(&ts_wrap);
        }

        // 5.1 Require local confirmation for new devices (REVIEW_FIXES.md)
        {
            let c_ap = ctrl.clone();
            append_switch_row(
                &adv_card,
                t("新设备需本机确认", "Require Approval for New Devices"),
                None,
                hi.require_device_approval,
                true,
                move |active| {
                    c_ap.daemon
                        .fire_rpc("device.setApprovalPolicy", json!({ "require": active }));
                },
            );
        }

        // 5.2 Connect to another computer (Manual address / Pairing link / Switch back local)
        append_divider(&adv_card);
        let remote_wrap = GtkBox::new(Orientation::Vertical, 8);
        remote_wrap.add_css_class("milo-settings-row-static");
        let r_title = Label::new(Some(t(
            "手动输入地址（IP / Tailscale）或粘贴连接链接",
            "Manual Address (IP / Tailscale) or Pairing Link",
        )));
        r_title.add_css_class("milo-secondary");
        r_title.set_xalign(0.0);
        remote_wrap.append(&r_title);

        let cur_ep = Label::new(Some(&format!("{}{current_ws}", t("当前端点：", "Endpoint: "))));
        cur_ep.add_css_class("milo-mono");
        cur_ep.add_css_class("milo-muted");
        cur_ep.set_xalign(0.0);
        cur_ep.set_ellipsize(pango::EllipsizeMode::Middle);
        remote_wrap.append(&cur_ep);

        let remote_row = GtkBox::new(Orientation::Horizontal, 6);
        let remote_e = Entry::new();
        remote_e.add_css_class("milo-entry");
        remote_e.set_placeholder_text(Some(t(
            "粘贴 milo://pair#offer=... 或远程 IP/Tailscale 地址",
            "Paste milo://pair#offer=... or remote IP/Tailscale address",
        )));
        remote_e.set_hexpand(true);

        let conn_btn = Button::with_label(t("配对连接", "Pair & Connect"));
        conn_btn.add_css_class("milo-primary-btn");
        {
            let c_rem = ctrl.clone();
            let re_c = remote_e.clone();
            conn_btn.connect_clicked(move |_| {
                let input = re_c.text().trim().to_string();
                if input.is_empty() {
                    return;
                }
                let host_label = gethostname_fallback();
                c_rem.show_toast(t(
                    "正在与远程宿主机交换配对凭证…",
                    "Exchanging pairing credentials with remote host…",
                ));
                let c2 = c_rem.clone();
                let rx = c_rem
                    .daemon
                    .exchange_remote_pair_future(input, format!("{host_label} (Linux)"));
                glib::MainContext::default().spawn_local(async move {
                    match rx.await {
                        Ok(Ok((ex, ws_url, pinned_pk))) => {
                            if let Some(tok) = ex.device_token.filter(|s| !s.is_empty()) {
                                {
                                    let mut st = c2.state.borrow_mut();
                                    st.reset_transient_state_for_host_switch();
                                    st.prefs.daemon_ws_url = ws_url.clone();
                                    st.prefs.remote_device_token = Some(tok.clone());
                                    st.prefs.remote_host_pub_key = pinned_pk.clone();
                                    st.prefs.remote_host_name = ex.host_name.clone();
                                    st.remember_remote_host(
                                        ex.server_id.as_deref(),
                                        ex.host_name.as_deref(),
                                        None,
                                        &ws_url,
                                        Some(&tok),
                                        pinned_pk.as_deref(),
                                    );
                                    st.save_prefs();
                                }
                                c2.daemon.reconnect(ConnectionConfig {
                                    ws_url,
                                    device_token: Some(tok),
                                    pinned_host_pub_key: pinned_pk,
                                });
                                c2.show_toast(t(
                                    "远程宿主机配对成功，已切换连接！",
                                    "Paired with remote host and switched connection!",
                                ));
                                return;
                            }
                            if ex.pending_approval {
                                let code = ex.approval_code.unwrap_or_default();
                                let dev_id = ex.device_id.unwrap_or_default();
                                c2.show_toast(&if is_english() {
                                    format!("Click Allow on the target host (Code: {code}) — waiting automatically…")
                                } else {
                                    format!("请在目标宿主机点「允许」（验证码：{code}），正在自动等待…")
                                });
                                start_pending_pair_approval_poll(
                                    c2.clone(),
                                    ws_url,
                                    pinned_pk,
                                    dev_id,
                                    code,
                                    format!("{host_label} (Linux)"),
                                );
                            } else {
                                c2.show_toast(&format!(
                                    "{}{}",
                                    t("配对失败：", "Pairing failed: "),
                                    ex.error.unwrap_or_else(|| t("被拒绝", "Rejected").into())
                                ));
                            }
                        }
                        Ok(Err(e)) => c2.show_toast(&e),
                        Err(_) => {}
                    }
                });
            });
        }

        let local_btn = Button::with_label(t("切回本机", "Local Host"));
        local_btn.add_css_class("milo-pill-btn");
        {
            let c_loc = ctrl.clone();
            let rm_loc = refresh_modal.clone();
            local_btn.connect_clicked(move |_| {
                {
                    let mut st = c_loc.state.borrow_mut();
                    st.reset_transient_state_for_host_switch();
                    st.prefs.daemon_ws_url = "ws://127.0.0.1:8787/ws".into();
                    st.prefs.remote_device_token = None;
                    st.prefs.remote_host_pub_key = None;
                    st.prefs.remote_host_name = None;
                    st.save_prefs();
                }
                c_loc.daemon.reconnect(ConnectionConfig::default());
                c_loc.show_toast(t("已切换回本机守护进程", "Switched back to local daemon"));
                rm_loc();
            });
        }
        remote_row.append(&remote_e);
        remote_row.append(&conn_btn);
        remote_row.append(&local_btn);
        remote_wrap.append(&remote_row);
        adv_card.append(&remote_wrap);

        // 5.3 Relay Server (Level-3 text editor dialog)
        {
            let cur_relay = hi.relay_url.clone().unwrap_or_default();
            let val_lbl = if cur_relay.is_empty() {
                t("未配置", "Not Set").to_string()
            } else {
                cur_relay.clone()
            };
            let c_r = ctrl.clone();
            let w_weak = win.downgrade();
            let rm_r = refresh_modal.clone();
            append_nav_row(
                &adv_card,
                None,
                t("中继地址", "Relay Server"),
                None,
                Some(&val_lbl),
                true,
                move || {
                    if let Some(pw) = w_weak.upgrade() {
                        let c2 = c_r.clone();
                        let rm2 = rm_r.clone();
                        open_text_value_editor_dialog(
                            &pw,
                            t("中继地址", "Relay Server"),
                            t("自定义中继服务器", "Custom Relay URL"),
                            &cur_relay,
                            "wss://relay.example.com/v1/relay/host",
                            &[],
                            t("保存", "Save"),
                            move |url_val| {
                                let rx = c2.daemon.call_rpc_future(
                                    "relay.configure",
                                    json!({ "relayUrl": url_val }),
                                    8,
                                );
                                let c3 = c2.clone();
                                let rm3 = rm2.clone();
                                glib::MainContext::default().spawn_local(async move {
                                    match rx.await {
                                        Ok(Ok(_)) => {
                                            c3.show_toast(t("已保存中继地址", "Relay URL saved"));
                                            rm3();
                                        }
                                        Ok(Err(e)) => c3.show_toast(&e),
                                        Err(_) => {}
                                    }
                                });
                            },
                        );
                    }
                },
            );
        }

        // 5.4 Cross-device visibility
        {
            let c_od = ctrl.clone();
            append_switch_row(
                &adv_card,
                t("显示其他电脑对话", "Show Chats from Other Hosts"),
                None,
                show_other_devices,
                true,
                move |active| {
                    let mut st = c_od.state.borrow_mut();
                    st.prefs.show_other_devices = active;
                    st.save_prefs();
                },
            );
        }

        // 5.5 Safety Code
        append_info_row(
            &adv_card,
            t("安全码", "Safety Code"),
            safety.as_deref().filter(|s| !s.is_empty()).unwrap_or(t("未连接", "Not Connected")),
            true,
        );
    }

    box_el.append(&adv_card);
}

// ============================================================================
// Level-2: SUBSCRIPTIONS (+ Level-3 Provider / OpenCode Dialogs + Level-4 Auth Confirm)
// ============================================================================

fn build_subscriptions_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    win: &Window,
    ui_state: &Rc<RefCell<SubscriptionsUiState>>,
    refresh_modal: Rc<dyn Fn()>,
) {
    let hdr_row = GtkBox::new(Orientation::Horizontal, 10);
    hdr_row.set_valign(Align::Center);
    let h = Label::new(Some(t("提供商与用量", "Providers & Usage")));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    h.set_hexpand(true);
    hdr_row.append(&h);

    let refresh_btn = Button::new();
    refresh_btn.add_css_class("milo-icon-btn");
    refresh_btn.set_valign(Align::Center);
    refresh_btn.set_tooltip_text(Some(t("刷新提供商与用量", "Refresh Providers & Usage")));
    refresh_btn.set_child(Some(&icon_widget(MiloIcon::Refresh, 15, None, 1.9)));
    {
        let c_ref = ctrl.clone();
        let rm_ref = refresh_modal.clone();
        refresh_btn.connect_clicked(move |_| {
            c_ref
                .daemon
                .fire_rpc("subscriptions.refresh", serde_json::json!({}));
            c_ref.show_toast(t("正在刷新用量…", "Refreshing usage…"));
            rm_ref();
        });
    }
    hdr_row.append(&refresh_btn);
    box_el.append(&hdr_row);

    let (subs, cfgs, catalog) = {
        let st = ctrl.state.borrow();
        (
            st.provider_subscriptions.clone(),
            st.provider_configs.clone(),
            st.model_catalog.clone(),
        )
    };

    let list_col = GtkBox::new(Orientation::Vertical, 20);
    list_col.set_margin_top(6);

    for sub in &subs {
        let prov = sub.provider.clone();
        let prov_str = prov.as_str();
        let cfg = cfgs.get(prov_str).cloned();
        let is_account_cli = matches!(prov_str, "Claude" | "ChatGPT" | "Antigravity");
        let is_api_only = matches!(prov_str, "DeepSeek" | "Custom");

        let (is_expanded, cur_period, is_checking_upd, is_updating_cli, show_confirm_upd, is_auth_busy) = {
            let st = ui_state.borrow();
            (
                st.expanded_provider.as_deref() == Some(prov_str),
                st.period_by_provider
                    .get(prov_str)
                    .copied()
                    .unwrap_or(UsageStatsPeriod::Month),
                st.checking_update.contains(prov_str),
                st.updating_cli.contains(prov_str),
                st.pending_confirm_update.as_deref() == Some(prov_str),
                st.auth_busy_provider.as_deref() == Some(prov_str),
            )
        };

        let tier_text = if prov_str == "DeepSeek" {
            "API".to_string()
        } else if prov_str == "OpenCode" && sub.authenticated {
            t("免费", "Free").to_string()
        } else {
            let c = compact_plan_tier(&sub.provider, &sub.plan_label);
            if !sub.authenticated && matches!(c.as_str(), "未登录" | "未配置" | "未安装") {
                String::new()
            } else {
                c
            }
        };

        let block = GtkBox::new(Orientation::Vertical, 8);

        // Header Row: [Logo] [Name] [Tier] [Chevron] ... [Action Icon] [Switch]
        let top = GtkBox::new(Orientation::Horizontal, 8);
        top.set_valign(Align::Center);

        let expand_btn = Button::new();
        expand_btn.add_css_class("milo-provider-flat-btn");
        expand_btn.set_hexpand(true);
        let exp_inner = GtkBox::new(Orientation::Horizontal, 8);
        exp_inner.set_valign(Align::Center);
        exp_inner.append(&provider_icon_widget(prov_str, 19));
        let tl = Label::new(Some(prov_str));
        tl.add_css_class("milo-title");
        tl.set_xalign(0.0);
        exp_inner.append(&tl);
        if !tier_text.is_empty() {
            let tier_lbl = Label::new(Some(&tier_text));
            tier_lbl.add_css_class("milo-muted");
            exp_inner.append(&tier_lbl);
        }
        exp_inner.append(&icon_widget(
            if is_expanded {
                MiloIcon::ChevronUp
            } else {
                MiloIcon::ChevronDown
            },
            13,
            None,
            1.9,
        ));
        expand_btn.set_child(Some(&exp_inner));
        {
            let ui_c = ui_state.clone();
            let pname = prov.clone();
            let rm_c = refresh_modal.clone();
            expand_btn.connect_clicked(move |_| {
                {
                    let mut st = ui_c.borrow_mut();
                    if st.expanded_provider.as_deref() == Some(pname.as_str()) {
                        st.expanded_provider = None;
                        st.pending_confirm_update = None;
                    } else {
                        st.expanded_provider = Some(pname.clone());
                        st.pending_confirm_update = None;
                    }
                }
                rm_c();
            });
        }
        top.append(&expand_btn);

        let action_icon = match prov_str {
            "Claude" | "ChatGPT" | "Antigravity" => MiloIcon::User,
            "OpenCode" | "Ollama" => MiloIcon::Sliders,
            _ => MiloIcon::Key,
        };
        let act_btn = Button::new();
        act_btn.add_css_class("milo-icon-btn");
        act_btn.set_valign(Align::Center);
        act_btn.set_child(Some(&icon_widget(action_icon, 16, None, 1.8)));
        {
            let c_a = ctrl.clone();
            let w_a = win.downgrade();
            let ui_c = ui_state.clone();
            let pname = prov.clone();
            let cfg_c = cfg.clone();
            let auth = sub.authenticated;
            let has_key = sub.has_api_key;
            let base_u = sub.base_url.clone();
            let rm_c = refresh_modal.clone();
            act_btn.connect_clicked(move |_| {
                if !auth && matches!(pname.as_str(), "DeepSeek" | "Custom") {
                    if let Some(pw) = w_a.upgrade() {
                        open_provider_config_dialog(
                            &pw,
                            &c_a,
                            &pname,
                            cfg_c.as_ref(),
                            has_key,
                            base_u.as_deref(),
                            rm_c.clone(),
                        );
                    }
                    return;
                }
                {
                    let mut st = ui_c.borrow_mut();
                    if st.expanded_provider.as_deref() == Some(pname.as_str()) {
                        st.expanded_provider = None;
                        st.pending_confirm_update = None;
                    } else {
                        st.expanded_provider = Some(pname.clone());
                        st.pending_confirm_update = None;
                    }
                }
                rm_c();
            });
        }
        top.append(&act_btn);

        let en_sw = Switch::new();
        en_sw.set_active(sub.is_enabled);
        en_sw.set_valign(Align::Center);
        {
            let c_en = ctrl.clone();
            let w_en = win.downgrade();
            let ui_en = ui_state.clone();
            let pname_en = prov.clone();
            let cfg_en = cfg.clone();
            let auth_en = sub.authenticated;
            let has_key_en = sub.has_api_key;
            let base_en = sub.base_url.clone();
            let rm_en = refresh_modal.clone();
            en_sw.connect_state_set(move |sw, active| {
                if active && !auth_en {
                    sw.set_active(false);
                    c_en.show_toast(t(
                        "请先完成登录或配置 API 密钥",
                        "Sign in or configure API key first",
                    ));
                    if matches!(pname_en.as_str(), "DeepSeek" | "Custom") {
                        if let Some(pw) = w_en.upgrade() {
                            open_provider_config_dialog(
                                &pw,
                                &c_en,
                                &pname_en,
                                cfg_en.as_ref(),
                                has_key_en,
                                base_en.as_deref(),
                                rm_en.clone(),
                            );
                        }
                    } else {
                        ui_en.borrow_mut().expanded_provider = Some(pname_en.clone());
                        rm_en();
                    }
                    return glib::Propagation::Stop;
                }
                if !active {
                    let enabled_count = c_en
                        .state
                        .borrow()
                        .provider_subscriptions
                        .iter()
                        .filter(|s| s.is_enabled)
                        .count();
                    if enabled_count <= 1 {
                        sw.set_active(true);
                        c_en.show_toast(t(
                            "至少需保留一个启用中的提供商",
                            "At least one provider must stay enabled",
                        ));
                        return glib::Propagation::Stop;
                    }
                }
                c_en.daemon.fire_rpc(
                    "subscriptions.toggle",
                    json!({ "provider": pname_en, "enabled": active }),
                );
                glib::Propagation::Proceed
            });
        }
        top.append(&en_sw);
        block.append(&top);

        // Usage / Status Strip
        let usage_wrap = GtkBox::new(Orientation::Vertical, 6);
        if sub.authenticated && !sub.is_enabled {
            usage_wrap.set_opacity(0.48);
        }
        if sub.authenticated && sub.has_quota_window {
            if !sub.quota_windows.is_empty() {
                for qwin in &sub.quota_windows {
                    let w_label = compact_window_label(&qwin.id, &qwin.label);
                    let w_reset = compact_reset_countdown(&qwin.reset_label);
                    usage_wrap.append(&crate::ui::rail::build_quota_window_bar(
                        &w_label,
                        &w_reset,
                        qwin.remaining_percent,
                        sub.is_enabled,
                    ));
                }
            } else {
                let w_reset = compact_reset_countdown(&sub.window_reset_label);
                usage_wrap.append(&crate::ui::rail::build_quota_window_bar(
                    t("额度", "Quota"),
                    &w_reset,
                    sub.window_remaining_percent,
                    sub.is_enabled,
                ));
            }
        } else if sub.authenticated {
            let metrics = sub
                .usage_stats
                .as_ref()
                .map(|u| u.metrics(cur_period).clone())
                .unwrap_or_default();
            let is_paid_api = is_api_only
                || (sub.has_api_key && !sub.has_quota_window)
                || metrics.cost_usd > 0.0;

            let flat = GtkBox::new(Orientation::Horizontal, 10);
            flat.add_css_class("milo-usage-flat-row");
            flat.set_valign(Align::Center);

            let period_btn = Button::new();
            period_btn.add_css_class("milo-provider-flat-btn");
            let pb_row = GtkBox::new(Orientation::Horizontal, 4);
            pb_row.set_valign(Align::Center);
            let p_lbl = Label::new(Some(t(cur_period.label_zh(), cur_period.label_en())));
            p_lbl.add_css_class("milo-muted");
            pb_row.append(&p_lbl);
            pb_row.append(&icon_widget(MiloIcon::ChevronDown, 12, None, 2.0));
            period_btn.set_child(Some(&pb_row));
            {
                let ui_p = ui_state.clone();
                let pname_p = prov.clone();
                let rm_p = refresh_modal.clone();
                period_btn.connect_clicked(move |btn| {
                    let pop = Popover::new();
                    pop.connect_closed(|p| p.unparent());
                    let menu = GtkBox::new(Orientation::Vertical, 2);
                    menu.set_margin_top(4);
                    menu.set_margin_bottom(4);
                    menu.set_margin_start(4);
                    menu.set_margin_end(4);
                    for opt in UsageStatsPeriod::all() {
                        let b = Button::new();
                        b.add_css_class("milo-sidebar-row");
                        let r = GtkBox::new(Orientation::Horizontal, 8);
                        r.set_valign(Align::Center);
                        if *opt == cur_period {
                            r.append(&icon_widget(MiloIcon::Check, 13, None, 2.1));
                        } else {
                            let ph = GtkBox::new(Orientation::Horizontal, 0);
                            ph.set_size_request(13, 13);
                            r.append(&ph);
                        }
                        let ol = Label::new(Some(t(opt.label_zh(), opt.label_en())));
                        ol.set_xalign(0.0);
                        r.append(&ol);
                        b.set_child(Some(&r));
                        let ui_o = ui_p.clone();
                        let pn_o = pname_p.clone();
                        let rm_o = rm_p.clone();
                        let opt_v = *opt;
                        let pop_w = pop.downgrade();
                        b.connect_clicked(move |_| {
                            ui_o.borrow_mut().period_by_provider.insert(pn_o.clone(), opt_v);
                            if let Some(p) = pop_w.upgrade() {
                                p.popdown();
                            }
                            rm_o();
                        });
                        menu.append(&b);
                    }
                    pop.set_child(Some(&menu));
                    pop.set_parent(btn);
                    pop.popup();
                });
            }
            flat.append(&period_btn);

            let sp = GtkBox::new(Orientation::Horizontal, 0);
            sp.set_hexpand(true);
            flat.append(&sp);

            let tok_lbl = Label::new(Some(&compact_tokens_label(metrics.tokens)));
            tok_lbl.add_css_class("milo-quota-pill-pct");
            flat.append(&tok_lbl);

            let tok_unit = Label::new(Some("Tokens"));
            tok_unit.add_css_class("milo-muted");
            flat.append(&tok_unit);

            if is_paid_api {
                let cost_lbl = Label::new(Some(&compact_cost_usd_label(metrics.cost_usd)));
                cost_lbl.add_css_class("milo-quota-pill-pct");
                cost_lbl.set_margin_start(10);
                flat.append(&cost_lbl);
            }
            usage_wrap.append(&flat);
        } else {
            let status_txt = if is_api_only {
                t("未连接 API", "API Not Connected")
            } else if prov_str == "OpenCode" {
                t("未安装 OpenCode", "OpenCode Not Installed")
            } else {
                t("未登录", "Signed Out")
            };
            let action_txt = if is_api_only {
                t("配置密钥", "Configure Key")
            } else if prov_str == "OpenCode" {
                t("查看详情", "Details")
            } else {
                t("登录或配置", "Sign In / Key")
            };
            let empty_btn = Button::new();
            empty_btn.add_css_class("milo-usage-flat-row");
            let er = GtkBox::new(Orientation::Horizontal, 8);
            er.set_valign(Align::Center);
            let sl = Label::new(Some(status_txt));
            sl.add_css_class("milo-muted");
            sl.set_xalign(0.0);
            sl.set_hexpand(true);
            er.append(&sl);
            let al = Label::new(Some(action_txt));
            al.add_css_class("milo-quota-pill-label");
            er.append(&al);
            er.append(&icon_widget(MiloIcon::ChevronRight, 13, None, 1.9));
            empty_btn.set_child(Some(&er));
            {
                let c_e = ctrl.clone();
                let w_e = win.downgrade();
                let ui_c = ui_state.clone();
                let pname = prov.clone();
                let cfg_e = cfg.clone();
                let has_key_e = sub.has_api_key;
                let base_e = sub.base_url.clone();
                let rm_c = refresh_modal.clone();
                empty_btn.connect_clicked(move |_| {
                    if is_api_only {
                        if let Some(pw) = w_e.upgrade() {
                            open_provider_config_dialog(
                                &pw,
                                &c_e,
                                &pname,
                                cfg_e.as_ref(),
                                has_key_e,
                                base_e.as_deref(),
                                rm_c.clone(),
                            );
                        }
                    } else {
                        ui_c.borrow_mut().expanded_provider = Some(pname.clone());
                        rm_c();
                    }
                });
            }
            usage_wrap.append(&empty_btn);
        }
        block.append(&usage_wrap);

        // Expandable Inline Drawer
        if is_expanded {
            let drawer = GtkBox::new(Orientation::Vertical, 6);
            drawer.add_css_class("milo-provider-drawer");

            let add_info_row = |parent: &GtkBox, label: &str, val: &str, dot: Option<bool>| {
                let row = GtkBox::new(Orientation::Horizontal, 8);
                row.set_valign(Align::Center);
                row.set_margin_top(3);
                row.set_margin_bottom(3);
                let l = Label::new(Some(label));
                l.add_css_class("milo-muted");
                l.set_xalign(0.0);
                l.set_hexpand(true);
                row.append(&l);
                if let Some(online) = dot {
                    let d = GtkBox::new(Orientation::Horizontal, 0);
                    d.add_css_class(if online {
                        "milo-status-dot-online"
                    } else {
                        "milo-status-dot-offline"
                    });
                    d.set_valign(Align::Center);
                    row.append(&d);
                }
                let v = Label::new(Some(val));
                v.add_css_class("milo-quota-pill-label");
                row.append(&v);
                parent.append(&row);
            };

            let make_action_row = |title: &str, icon: MiloIcon, disabled: bool| -> Button {
                let btn = Button::new();
                btn.add_css_class("milo-provider-flat-btn");
                btn.set_sensitive(!disabled);
                let r = GtkBox::new(Orientation::Horizontal, 8);
                r.set_valign(Align::Center);
                let l = Label::new(Some(title));
                l.add_css_class(if disabled {
                    "milo-muted"
                } else {
                    "milo-quota-pill-label"
                });
                l.set_xalign(0.0);
                l.set_hexpand(true);
                r.append(&l);
                r.append(&icon_widget(icon, 15, None, 1.8));
                btn.set_child(Some(&r));
                btn
            };

            let append_cli_footer = |parent: &GtkBox| {
                let ver_raw = sub.version_label.as_deref().unwrap_or("");
                let cli_name = sub
                    .cli_display_name
                    .as_deref()
                    .filter(|s| !s.is_empty())
                    .unwrap_or(match prov_str {
                        "Claude" => "Claude Code",
                        "ChatGPT" => "Codex CLI",
                        "Antigravity" => "agy CLI",
                        "OpenCode" => "OpenCode",
                        _ => prov_str,
                    });
                if ver_raw.is_empty() && sub.cli_display_name.as_deref().unwrap_or("").is_empty() {
                    return;
                }
                let sep = GtkBox::new(Orientation::Horizontal, 0);
                sep.add_css_class("milo-quota-divider");
                sep.set_margin_top(4);
                sep.set_margin_bottom(4);
                parent.append(&sep);

                let ver_row = GtkBox::new(Orientation::Horizontal, 8);
                ver_row.set_valign(Align::Center);
                let ver_show = if ver_raw.is_empty() {
                    t("已安装", "Installed")
                } else {
                    ver_raw
                };
                let vl = Label::new(Some(&format!("{cli_name} · {ver_show}")));
                vl.add_css_class("milo-muted");
                vl.set_xalign(0.0);
                vl.set_hexpand(true);
                ver_row.append(&vl);

                let upd_status = sub.update_status.as_deref().unwrap_or("");
                if is_updating_cli {
                    let ul = Label::new(Some(t("更新中…", "Updating…")));
                    ul.add_css_class("milo-muted");
                    ver_row.append(&ul);
                } else if is_checking_upd {
                    let cl = Label::new(Some(t("检测中…", "Checking…")));
                    cl.add_css_class("milo-muted");
                    ver_row.append(&cl);
                } else if upd_status == "available" || upd_status == "manual" {
                    let up_btn = Button::with_label(t("更新", "Update"));
                    up_btn.add_css_class("milo-chip-btn");
                    let ui_u = ui_state.clone();
                    let pn_u = prov.clone();
                    let rm_u = refresh_modal.clone();
                    up_btn.connect_clicked(move |_| {
                        {
                            let mut st = ui_u.borrow_mut();
                            st.pending_confirm_update =
                                if st.pending_confirm_update.as_deref() == Some(pn_u.as_str()) {
                                    None
                                } else {
                                    Some(pn_u.clone())
                                };
                        }
                        rm_u();
                    });
                    ver_row.append(&up_btn);
                } else if upd_status == "latest" {
                    let ok_btn = Button::new();
                    ok_btn.add_css_class("milo-provider-flat-btn");
                    let r = GtkBox::new(Orientation::Horizontal, 4);
                    r.set_valign(Align::Center);
                    let pal_ok = ctrl.palette();
                    r.append(&icon_widget(MiloIcon::Check, 12, Some(&pal_ok.success), 2.2));
                    let ok_l = Label::new(Some(t("最新", "Up to date")));
                    ok_l.add_css_class("milo-update-ok-label");
                    r.append(&ok_l);
                    ok_btn.set_child(Some(&r));
                    let c_ck = ctrl.clone();
                    let ui_ck = ui_state.clone();
                    let pn_ck = prov.clone();
                    let rm_ck = refresh_modal.clone();
                    ok_btn.connect_clicked(move |_| {
                        ui_ck.borrow_mut().checking_update.insert(pn_ck.clone());
                        rm_ck();
                        let rx = c_ck
                            .daemon
                            .call_rpc_future("provider.checkUpdate", json!({ "provider": pn_ck }), 10);
                        let c2 = c_ck.clone();
                        let ui2 = ui_ck.clone();
                        let pn2 = pn_ck.clone();
                        let rm2 = rm_ck.clone();
                        glib::MainContext::default().spawn_local(async move {
                            if let Ok(Err(e)) = rx.await {
                                c2.show_toast(&e);
                            }
                            ui2.borrow_mut().checking_update.remove(&pn2);
                            rm2();
                        });
                    });
                    ver_row.append(&ok_btn);
                } else {
                    let ck_btn = Button::new();
                    ck_btn.add_css_class("milo-provider-flat-btn");
                    let cl = Label::new(Some(t("待检测", "Check")));
                    cl.add_css_class("milo-muted");
                    ck_btn.set_child(Some(&cl));
                    let c_ck = ctrl.clone();
                    let ui_ck = ui_state.clone();
                    let pn_ck = prov.clone();
                    let rm_ck = refresh_modal.clone();
                    ck_btn.connect_clicked(move |_| {
                        ui_ck.borrow_mut().checking_update.insert(pn_ck.clone());
                        rm_ck();
                        let rx = c_ck
                            .daemon
                            .call_rpc_future("provider.checkUpdate", json!({ "provider": pn_ck }), 10);
                        let c2 = c_ck.clone();
                        let ui2 = ui_ck.clone();
                        let pn2 = pn_ck.clone();
                        let rm2 = rm_ck.clone();
                        glib::MainContext::default().spawn_local(async move {
                            match rx.await {
                                Ok(Ok(v)) => {
                                    if v.get("updateStatus").and_then(|x| x.as_str()) == Some("latest") {
                                        c2.show_toast(t("已是最新版本", "Up to date"));
                                    }
                                }
                                Ok(Err(e)) => c2.show_toast(&e),
                                Err(_) => {}
                            }
                            ui2.borrow_mut().checking_update.remove(&pn2);
                            rm2();
                        });
                    });
                    ver_row.append(&ck_btn);
                }
                parent.append(&ver_row);

                if show_confirm_upd && !is_updating_cli {
                    let cf = GtkBox::new(Orientation::Horizontal, 8);
                    cf.set_valign(Align::Center);
                    let latest_s = sub.latest_version.as_deref().unwrap_or("");
                    let diff_txt = if !latest_s.is_empty() && !ver_raw.is_empty() {
                        format!("v{ver_raw} → v{latest_s}")
                    } else {
                        t("运行官方 CLI 更新命令", "Run official CLI updater").to_string()
                    };
                    let dl = Label::new(Some(&diff_txt));
                    dl.add_css_class("milo-muted");
                    dl.set_xalign(0.0);
                    dl.set_hexpand(true);
                    cf.append(&dl);

                    let cancel_b = Button::with_label(t("取消", "Cancel"));
                    cancel_b.add_css_class("milo-chip-btn");
                    {
                        let ui_c = ui_state.clone();
                        let rm_c = refresh_modal.clone();
                        cancel_b.connect_clicked(move |_| {
                            ui_c.borrow_mut().pending_confirm_update = None;
                            rm_c();
                        });
                    }
                    cf.append(&cancel_b);

                    let ok_b = Button::with_label(t("确认更新", "Confirm Update"));
                    ok_b.add_css_class("milo-primary-btn");
                    {
                        let c_u = ctrl.clone();
                        let ui_u = ui_state.clone();
                        let pn_u = prov.clone();
                        let rm_u = refresh_modal.clone();
                        ok_b.connect_clicked(move |_| {
                            {
                                let mut st = ui_u.borrow_mut();
                                st.pending_confirm_update = None;
                                st.updating_cli.insert(pn_u.clone());
                            }
                            c_u.show_toast(t("正在更新 CLI…", "Updating CLI…"));
                            rm_u();
                            let rx = c_u.daemon.call_rpc_future(
                                "provider.updateCli",
                                json!({ "provider": pn_u }),
                                125,
                            );
                            let c2 = c_u.clone();
                            let ui2 = ui_u.clone();
                            let pn2 = pn_u.clone();
                            let rm2 = rm_u.clone();
                            glib::MainContext::default().spawn_local(async move {
                                match rx.await {
                                    Ok(Ok(_)) => c2.show_toast(t("CLI 更新完成", "CLI updated")),
                                    Ok(Err(e)) => c2.show_toast(&e),
                                    Err(_) => {}
                                }
                                ui2.borrow_mut().updating_cli.remove(&pn2);
                                rm2();
                            });
                        });
                    }
                    cf.append(&ok_b);
                    parent.append(&cf);
                }
            };

            let spawn_auth_action = |action: &'static str| {
                let c_a = ctrl.clone();
                let w_a = win.downgrade();
                let ui_a = ui_state.clone();
                let pn_a = prov.clone();
                let rm_a = refresh_modal.clone();
                move |_: &Button| {
                    ui_a.borrow_mut().auth_busy_provider = Some(pn_a.clone());
                    rm_a();
                    let rx = c_a.daemon.call_rpc_future(
                        "provider.authAction",
                        json!({ "provider": pn_a, "action": action }),
                        12,
                    );
                    let c2 = c_a.clone();
                    let w2 = w_a.clone();
                    let ui2 = ui_a.clone();
                    let pn2 = pn_a.clone();
                    let rm2 = rm_a.clone();
                    glib::MainContext::default().spawn_local(async move {
                        match rx.await {
                            Ok(Ok(v)) => {
                                if let Some(u) = v
                                    .get("authUrl")
                                    .and_then(|x| x.as_str())
                                    .filter(|s| !s.is_empty())
                                {
                                    let url_owned = u.trim().to_string();
                                    if !crate::ui::is_valid_http_https_url(&url_owned) {
                                        c2.show_toast(t(
                                            "已拦截非安全外部链接协议",
                                            "Blocked unsafe external link protocol",
                                        ));
                                    } else if let Some(pw) = w2.upgrade() {
                                        let title = if is_english() {
                                            format!("{pn2} Sign In")
                                        } else {
                                            format!("{pn2} 账户登录")
                                        };
                                        let c_open = c2.clone();
                                        open_settings_confirm_dialog(
                                            &pw,
                                            &title,
                                            t(
                                                "宿主机已生成登录链接，可在浏览器打开完成授权，完成后返回点击刷新。",
                                                "Host generated a login link. Open in browser to authorize, then refresh.",
                                            ),
                                            t("打开登录页", "Open Link"),
                                            false,
                                            move || {
                                                c_open.open_external_uri(&url_owned);
                                            },
                                        );
                                    }
                                } else {
                                    let msg = v
                                        .get("message")
                                        .and_then(|x| x.as_str())
                                        .filter(|s| !s.is_empty())
                                        .unwrap_or(t("已发起账户操作", "Started auth flow"));
                                    c2.show_toast(msg);
                                }
                            }
                            Ok(Err(e)) => c2.show_toast(&e),
                            Err(_) => {}
                        }
                        ui2.borrow_mut().auth_busy_provider = None;
                        rm2();
                    });
                }
            };

            if is_account_cli {
                let auth_mode_val = sub
                    .auth_mode
                    .as_deref()
                    .filter(|s| !s.is_empty())
                    .map(localize_dynamic)
                    .unwrap_or_else(|| match prov_str {
                        "Claude" => t("Claude 账户", "Claude Account").to_string(),
                        "ChatGPT" => t("ChatGPT 账户", "ChatGPT Account").to_string(),
                        _ => t("Google 账户", "Google Account").to_string(),
                    });
                add_info_row(&drawer, t("认证方式", "Auth Method"), &auth_mode_val, None);
                add_info_row(
                    &drawer,
                    t("账户状态", "Account Status"),
                    if sub.authenticated {
                        t("已登录", "Signed In")
                    } else {
                        t("未登录", "Signed Out")
                    },
                    Some(sub.authenticated),
                );

                let switch_btn = make_action_row(
                    if is_auth_busy {
                        t("正在发起账户切换…", "Switching account…")
                    } else {
                        t("切换账户", "Switch Account")
                    },
                    MiloIcon::SwitchHorizontal,
                    is_auth_busy,
                );
                switch_btn.connect_clicked(spawn_auth_action("switch"));
                drawer.append(&switch_btn);

                let relogin_btn = make_action_row(
                    if sub.authenticated {
                        t("重新登录", "Sign In Again")
                    } else {
                        t("登录账户", "Sign In")
                    },
                    MiloIcon::LogIn,
                    is_auth_busy,
                );
                relogin_btn.connect_clicked(spawn_auth_action("relogin"));
                drawer.append(&relogin_btn);

                let api_btn = make_action_row(
                    if sub.has_api_key {
                        t("API 密钥（已配置）", "API Key (Configured)")
                    } else {
                        t("配置 API 密钥", "Configure API Key")
                    },
                    MiloIcon::ChevronRight,
                    false,
                );
                {
                    let c_p = ctrl.clone();
                    let w_p = win.downgrade();
                    let pn = prov.clone();
                    let cfg_p = cfg.clone();
                    let hk = sub.has_api_key;
                    let bu = sub.base_url.clone();
                    let rm_p = refresh_modal.clone();
                    api_btn.connect_clicked(move |_| {
                        if let Some(pw) = w_p.upgrade() {
                            open_provider_config_dialog(
                                &pw,
                                &c_p,
                                &pn,
                                cfg_p.as_ref(),
                                hk,
                                bu.as_deref(),
                                rm_p.clone(),
                            );
                        }
                    });
                }
                drawer.append(&api_btn);
                append_cli_footer(&drawer);
            } else if prov_str == "OpenCode" {
                let mc_btn = make_action_row(
                    t("模型配置", "Model Configuration"),
                    MiloIcon::ChevronRight,
                    false,
                );
                {
                    let c_oc = ctrl.clone();
                    let w_oc = win.downgrade();
                    let cat_oc = catalog.clone();
                    let rm_oc = refresh_modal.clone();
                    mc_btn.connect_clicked(move |_| {
                        if let Some(pw) = w_oc.upgrade() {
                            open_opencode_model_dialog(&pw, &c_oc, &cat_oc, rm_oc.clone());
                        }
                    });
                }
                drawer.append(&mc_btn);
                append_cli_footer(&drawer);
            } else if prov_str == "Ollama" {
                add_info_row(
                    &drawer,
                    t("认证方式", "Auth Method"),
                    t("本地 Ollama", "Local Ollama"),
                    None,
                );
                if let Some(u) = sub.base_url.as_deref().filter(|s| !s.is_empty()) {
                    add_info_row(&drawer, t("服务地址", "Endpoint"), u, None);
                }
                let ed_btn = make_action_row(
                    t("编辑端点与模型", "Edit Endpoint & Models"),
                    MiloIcon::ChevronRight,
                    false,
                );
                {
                    let c_p = ctrl.clone();
                    let w_p = win.downgrade();
                    let cfg_p = cfg.clone();
                    let bu = sub.base_url.clone();
                    let rm_p = refresh_modal.clone();
                    ed_btn.connect_clicked(move |_| {
                        if let Some(pw) = w_p.upgrade() {
                            open_provider_config_dialog(
                                &pw,
                                &c_p,
                                "Ollama",
                                cfg_p.as_ref(),
                                false,
                                bu.as_deref(),
                                rm_p.clone(),
                            );
                        }
                    });
                }
                drawer.append(&ed_btn);
            } else {
                add_info_row(&drawer, t("认证方式", "Auth Method"), "API Key", None);
                if sub.authenticated {
                    if let Some(bal) = sub.balance_label.as_deref().filter(|s| !s.is_empty()) {
                        add_info_row(&drawer, t("账户余额", "Balance"), bal, None);
                    }
                    let ed_btn = make_action_row(
                        t("编辑密钥与端点", "Edit Key & Endpoint"),
                        MiloIcon::ChevronRight,
                        false,
                    );
                    {
                        let c_p = ctrl.clone();
                        let w_p = win.downgrade();
                        let pn = prov.clone();
                        let cfg_p = cfg.clone();
                        let hk = sub.has_api_key;
                        let bu = sub.base_url.clone();
                        let rm_p = refresh_modal.clone();
                        ed_btn.connect_clicked(move |_| {
                            if let Some(pw) = w_p.upgrade() {
                                open_provider_config_dialog(
                                    &pw,
                                    &c_p,
                                    &pn,
                                    cfg_p.as_ref(),
                                    hk,
                                    bu.as_deref(),
                                    rm_p.clone(),
                                );
                            }
                        });
                    }
                    drawer.append(&ed_btn);

                    let disc = Button::with_label(t("断开连接", "Disconnect"));
                    disc.add_css_class("milo-chip-btn");
                    disc.set_hexpand(true);
                    disc.set_margin_top(4);
                    {
                        let c_d = ctrl.clone();
                        let ui_d = ui_state.clone();
                        let pn_d = prov.clone();
                        let rm_d = refresh_modal.clone();
                        disc.connect_clicked(move |_| {
                            let rx = c_d.daemon.call_rpc_future(
                                "provider.configure",
                                json!({
                                    "provider": pn_d,
                                    "clearApiKey": true,
                                    "baseUrl": "",
                                    "defaultModel": "",
                                    "customModels": [],
                                    "enabled": false,
                                }),
                                12,
                            );
                            let c2 = c_d.clone();
                            let ui2 = ui_d.clone();
                            let rm2 = rm_d.clone();
                            glib::MainContext::default().spawn_local(async move {
                                match rx.await {
                                    Ok(Ok(_)) => {
                                        ui2.borrow_mut().expanded_provider = None;
                                        c2.show_toast(t("已断开连接", "Disconnected"));
                                        rm2();
                                    }
                                    Ok(Err(e)) => c2.show_toast(&e),
                                    Err(_) => {}
                                }
                            });
                        });
                    }
                    drawer.append(&disc);
                } else {
                    let conn_btn = Button::with_label(t("配置密钥", "Configure API Key"));
                    conn_btn.add_css_class("milo-primary-btn");
                    conn_btn.set_hexpand(true);
                    conn_btn.set_margin_top(4);
                    {
                        let c_p = ctrl.clone();
                        let w_p = win.downgrade();
                        let pn = prov.clone();
                        let cfg_p = cfg.clone();
                        let bu = sub.base_url.clone();
                        let rm_p = refresh_modal.clone();
                        conn_btn.connect_clicked(move |_| {
                            if let Some(pw) = w_p.upgrade() {
                                open_provider_config_dialog(
                                    &pw,
                                    &c_p,
                                    &pn,
                                    cfg_p.as_ref(),
                                    false,
                                    bu.as_deref(),
                                    rm_p.clone(),
                                );
                            }
                        });
                    }
                    drawer.append(&conn_btn);
                }
            }
            block.append(&drawer);
        }

        list_col.append(&block);
    }

    if !subs.iter().any(|s| s.provider == "Custom") {
        let add_btn = Button::new();
        add_btn.add_css_class("milo-provider-flat-btn");
        let r = GtkBox::new(Orientation::Horizontal, 6);
        r.set_halign(Align::Center);
        r.set_valign(Align::Center);
        r.append(&icon_widget(MiloIcon::Plus, 14, None, 1.9));
        let l = Label::new(Some(t(
            "添加自定义 OpenAI 兼容通道",
            "Add Custom OpenAI-Compatible Provider",
        )));
        l.add_css_class("milo-muted");
        r.append(&l);
        add_btn.set_child(Some(&r));
        {
            let c_p = ctrl.clone();
            let w_p = win.downgrade();
            let rm_p = refresh_modal.clone();
            add_btn.connect_clicked(move |_| {
                if let Some(pw) = w_p.upgrade() {
                    open_provider_config_dialog(
                        &pw,
                        &c_p,
                        "Custom",
                        None,
                        false,
                        Some("https://api.openai.com/v1"),
                        rm_p.clone(),
                    );
                }
            });
        }
        list_col.append(&add_btn);
    }

    box_el.append(&list_col);
}

// ============================================================================
// Level-2: PROJECT_MANAGEMENT -> Level-3: WORKTREE_LOCATION & PROJECT_DETAIL
// ============================================================================

fn build_project_management_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    win: &Window,
    active_sub: &Rc<RefCell<SettingsSubRoute>>,
    refresh_modal: Rc<dyn Fn()>,
) {
    let (settings, projects) = {
        let st = ctrl.state.borrow();
        (st.settings.clone(), st.projects.clone())
    };
    let root_path = if settings.default_projects_root_path.trim().is_empty() {
        "~/Workspace".to_string()
    } else {
        settings.default_projects_root_path.clone()
    };
    let branch_prefix = if settings.default_branch_prefix.trim().is_empty() {
        "feat/".to_string()
    } else {
        settings.default_branch_prefix.clone()
    };
    let wt_mode = WorktreeLocationMode::from_wire(&settings.worktree_location_mode);

    // 1. Default Storage Path
    append_section_title(box_el, t("默认存储路径", "Default Storage Path"));
    let path_card = make_settings_card();
    {
        let root_sub = if is_english() {
            format!("New projects are created in {root_path}/<name>")
        } else {
            format!("新建项目默认创建于 {root_path}/<项目名>")
        };
        let c = ctrl.clone();
        let w = win.downgrade();
        let rm = refresh_modal.clone();
        let init_root = root_path.clone();
        append_nav_row(
            &path_card,
            Some(MiloIcon::Folder),
            t("新项目默认保存路径", "Default Projects Root"),
            Some(&root_sub),
            Some(&root_path),
            false,
            move || {
                if let Some(pw) = w.upgrade() {
                    let c2 = c.clone();
                    let rm2 = rm.clone();
                    open_text_value_editor_dialog(
                        &pw,
                        t("新项目默认保存路径", "Default Projects Root"),
                        t("宿主机工作区根目录", "Host Workspace Root"),
                        &init_root,
                        t("例如：~/Workspace 或 /srv/repos", "e.g. ~/Workspace or /srv/repos"),
                        &["~/Workspace", "~/Projects", "~/Documents", "~/Code", "/srv/repos"],
                        t("保存", "Save"),
                        move |new_path| {
                            let clean = if new_path.is_empty() {
                                "~/Workspace".to_string()
                            } else {
                                new_path
                            };
                            mutate_live_settings(&c2, |s| {
                                s.default_projects_root_path = clean.clone();
                            });
                            c2.show_toast(&if is_english() {
                                format!("Default root set to {clean}")
                            } else {
                                format!("默认保存路径已设为 {clean}")
                            });
                            rm2();
                        },
                    );
                }
            },
        );
    }
    {
        let asub = active_sub.clone();
        let rm = refresh_modal.clone();
        append_nav_row(
            &path_card,
            Some(MiloIcon::Fork),
            t("Worktree 目录位置", "Worktree Location"),
            Some(wt_mode.path_hint()),
            Some(wt_mode.label()),
            true,
            move || {
                *asub.borrow_mut() = SettingsSubRoute::WorktreeLocation;
                rm();
            },
        );
    }
    box_el.append(&path_card);

    // 2. Git & Branch Policy
    append_section_title(box_el, t("仓库与分支策略", "Git & Branch Policy"));
    let git_card = make_settings_card();
    {
        let c = ctrl.clone();
        let w = win.downgrade();
        let rm = refresh_modal.clone();
        let init_pref = branch_prefix.clone();
        append_nav_row(
            &git_card,
            Some(MiloIcon::Code),
            t("新分支命名前缀", "Branch Prefix"),
            None,
            Some(&branch_prefix),
            false,
            move || {
                if let Some(pw) = w.upgrade() {
                    let c2 = c.clone();
                    let rm2 = rm.clone();
                    open_text_value_editor_dialog(
                        &pw,
                        t("新分支命名前缀", "Branch Prefix"),
                        t("Git 分支前缀", "Git Branch Prefix"),
                        &init_pref,
                        t("例如：feat/ 或 ai/", "e.g. feat/ or ai/"),
                        &["feat/", "ai/", "dev/", "fix/", "task/"],
                        t("保存", "Save"),
                        move |prefix| {
                            let clean = if prefix.is_empty() {
                                "feat/".to_string()
                            } else {
                                prefix
                            };
                            mutate_live_settings(&c2, |s| {
                                s.default_branch_prefix = clean.clone();
                            });
                            c2.show_toast(&if is_english() {
                                format!("Branch prefix set to {clean}")
                            } else {
                                format!("新分支前缀已设为 {clean}")
                            });
                            rm2();
                        },
                    );
                }
            },
        );
    }
    {
        let c = ctrl.clone();
        append_switch_row(
            &git_card,
            t("新建项目自动初始化 Git", "Auto-Init Git on New Project"),
            None,
            settings.auto_init_git_on_create,
            true,
            move |active| mutate_live_settings(&c, |s| s.auto_init_git_on_create = active),
        );
    }
    {
        let c = ctrl.clone();
        append_switch_row(
            &git_card,
            t("检出前自动同步远端", "Auto-Pull Before Checkout"),
            None,
            settings.auto_pull_before_worktree,
            true,
            move |active| mutate_live_settings(&c, |s| s.auto_pull_before_worktree = active),
        );
    }
    box_el.append(&git_card);

    // 3. Managed Projects
    let proj_hdr = if is_english() {
        format!("Managed Projects ({})", projects.len())
    } else {
        format!("已托管项目 ({})", projects.len())
    };
    append_section_title(box_el, &proj_hdr);
    let proj_card = make_settings_card();
    for (idx, proj) in projects.iter().enumerate() {
        let resolved_path = if proj.workspace_path.trim().is_empty() {
            build_default_project_path(&root_path, &proj.name)
        } else {
            proj.workspace_path.clone()
        };
        let sub_txt = format!("{resolved_path} · {}", proj.branch);
        let pin_val = if proj.is_pinned {
            Some(t("置顶", "Pinned"))
        } else {
            None
        };
        let asub = active_sub.clone();
        let pid = proj.id.clone();
        let rm = refresh_modal.clone();
        append_nav_row(
            &proj_card,
            Some(MiloIcon::Folder),
            &proj.name,
            Some(&sub_txt),
            pin_val,
            idx > 0,
            move || {
                *asub.borrow_mut() = SettingsSubRoute::ProjectDetail(pid.clone());
                rm();
            },
        );
    }
    if !projects.is_empty() {
        append_divider(&proj_card);
    }
    let create_btn = Button::new();
    create_btn.add_css_class("milo-settings-row");
    let cr_row = GtkBox::new(Orientation::Horizontal, 8);
    cr_row.set_halign(Align::Center);
    cr_row.set_valign(Align::Center);
    let pal = ctrl.palette();
    cr_row.append(&icon_widget(MiloIcon::Plus, 15, Some(&pal.accent), 2.0));
    let cr_lbl = Label::new(Some(t("新建并托管项目", "Create & Manage Project")));
    cr_lbl.add_css_class("milo-title");
    cr_row.append(&cr_lbl);
    create_btn.set_child(Some(&cr_row));
    {
        let c = ctrl.clone();
        let w = win.downgrade();
        let rp = root_path.clone();
        let rm = refresh_modal.clone();
        create_btn.connect_clicked(move |_| {
            if let Some(pw) = w.upgrade() {
                let c2 = c.clone();
                let rp_hint = rp.clone();
                let rp2 = rp.clone();
                let rm2 = rm.clone();
                open_project_name_desc_dialog(
                    &pw,
                    t("新建并托管项目", "Create & Manage Project"),
                    "",
                    "",
                    Some(&rp_hint),
                    t("创建项目", "Create"),
                    move |name, desc| {
                        let ws_path = build_default_project_path(&rp2, &name);
                        let proj = Project {
                            id: format!("proj_{}", uuid::Uuid::new_v4().simple()),
                            name: name.clone(),
                            branch: "main".into(),
                            subtitle: desc,
                            accent_color: "#2563EB".into(),
                            is_pinned: false,
                            workspace_path: ws_path.clone(),
                            diff_files: Vec::new(),
                            section_name: None,
                        };
                        if let Ok(v) = serde_json::to_value(&proj) {
                            c2.daemon.fire_rpc("project.create", v);
                        }
                        c2.show_toast(&if is_english() {
                            format!("Created project at {ws_path}")
                        } else {
                            format!("已创建项目至 {ws_path}")
                        });
                        rm2();
                    },
                );
            }
        });
    }
    proj_card.append(&create_btn);
    box_el.append(&proj_card);
    append_section_footer(
        box_el,
        t(
            "所有项目均映射至宿主机本地路径；修改默认保存路径仅影响后续新建项目。",
            "All projects map to local paths on your host; changing the default root affects new projects only.",
        ),
    );
}

fn build_worktree_location_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    refresh_modal: Rc<dyn Fn()>,
) {
    append_section_title(box_el, t("选择 Worktree 存储方案", "Choose Worktree Location"));
    let cur_mode = WorktreeLocationMode::from_wire(&ctrl.state.borrow().settings.worktree_location_mode);
    let card = make_settings_card();
    for (idx, &mode) in WorktreeLocationMode::ALL.iter().enumerate() {
        let sub = format!("{} · {}", mode.path_hint(), mode.description());
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        append_option_check_row(
            ctrl,
            &card,
            mode.label(),
            Some(&sub),
            mode == cur_mode,
            None,
            None,
            idx > 0,
            move || {
                mutate_live_settings(&c, |s| {
                    s.worktree_location_mode = mode.wire_code().to_string();
                });
                rm();
            },
        );
    }
    box_el.append(&card);
    append_section_footer(
        box_el,
        t(
            "变更后对后续新派发的 Worktree 隔离任务生效，已创建的 Worktree 路径保持不变。",
            "Applies to newly created worktrees; existing worktree paths stay unchanged.",
        ),
    );
}

fn build_project_detail_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    win: &Window,
    project_id: &str,
    active_sub: &Rc<RefCell<SettingsSubRoute>>,
    refresh_modal: Rc<dyn Fn()>,
) {
    let (proj_opt, root_path, sess_count) = {
        let st = ctrl.state.borrow();
        let p = st.project_by_id(project_id).cloned();
        let r = st.settings.default_projects_root_path.clone();
        let sc = st
            .sessions
            .iter()
            .filter(|s| {
                s.project_id.as_deref() == Some(project_id)
                    && !s.is_archived
                    && s.parent_session_id.is_none()
            })
            .count();
        (p, r, sc)
    };

    let Some(proj) = proj_opt else {
        let empty_card = make_settings_card();
        let em = Label::new(Some(t(
            "未找到该项目关联，可能已被移除。",
            "Project not found; it may have been removed.",
        )));
        em.add_css_class("milo-muted");
        em.add_css_class("milo-settings-row-static");
        empty_card.append(&em);
        box_el.append(&empty_card);
        return;
    };

    let resolved_path = if proj.workspace_path.trim().is_empty() {
        build_default_project_path(&root_path, &proj.name)
    } else {
        proj.workspace_path.clone()
    };

    // 1. Directory & Branch
    append_section_title(box_el, t("目录与分支", "Directory & Branch"));
    let info_card = make_settings_card();
    {
        let p_c = proj.clone();
        let c = ctrl.clone();
        let w = win.downgrade();
        let rm = refresh_modal.clone();
        append_nav_row(
            &info_card,
            Some(MiloIcon::Edit),
            t("项目名称与说明", "Name & Description"),
            if proj.subtitle.is_empty() {
                None
            } else {
                Some(proj.subtitle.as_str())
            },
            Some(&proj.name),
            false,
            move || {
                if let Some(pw) = w.upgrade() {
                    let p_base = p_c.clone();
                    let c2 = c.clone();
                    let rm2 = rm.clone();
                    open_project_name_desc_dialog(
                        &pw,
                        t("项目名称与说明", "Name & Description"),
                        &p_c.name,
                        &p_c.subtitle,
                        None,
                        t("保存", "Save"),
                        move |name, desc| {
                            let mut p_next = p_base.clone();
                            p_next.name = name;
                            p_next.subtitle = desc;
                            if let Ok(v) = serde_json::to_value(&p_next) {
                                c2.daemon.fire_rpc("project.update", v);
                            }
                            c2.show_toast(t("已更新项目信息", "Project updated"));
                            rm2();
                        },
                    );
                }
            },
        );
    }
    {
        let p_c = proj.clone();
        let c = ctrl.clone();
        let w = win.downgrade();
        let rm = refresh_modal.clone();
        let def_p = build_default_project_path(&root_path, &proj.name);
        let rp = resolved_path.clone();
        append_nav_row(
            &info_card,
            Some(MiloIcon::Folder),
            t("宿主机保存路径", "Host Directory"),
            Some(&resolved_path),
            Some(t("修改", "Edit")),
            true,
            move || {
                if let Some(pw) = w.upgrade() {
                    let p_base = p_c.clone();
                    let c2 = c.clone();
                    let rm2 = rm.clone();
                    let p1 = def_p.clone();
                    let p2 = format!("~/Workspace/{}", p_c.name);
                    let p3 = format!("~/Projects/{}", p_c.name);
                    open_text_value_editor_dialog(
                        &pw,
                        t("宿主机保存路径", "Host Directory"),
                        t("完整工作区路径", "Full Workspace Path"),
                        &rp,
                        &def_p,
                        &[p1.as_str(), p2.as_str(), p3.as_str()],
                        t("保存", "Save"),
                        move |new_path| {
                            if !new_path.is_empty() {
                                let mut p_next = p_base.clone();
                                p_next.workspace_path = new_path;
                                if let Ok(v) = serde_json::to_value(&p_next) {
                                    c2.daemon.fire_rpc("project.update", v);
                                }
                                c2.show_toast(t("已更新项目保存路径", "Project directory updated"));
                                rm2();
                            }
                        },
                    );
                }
            },
        );
    }
    {
        let p_c = proj.clone();
        let c = ctrl.clone();
        let w = win.downgrade();
        let rm = refresh_modal.clone();
        append_nav_row(
            &info_card,
            Some(MiloIcon::Fork),
            t("默认基准分支", "Default Base Branch"),
            None,
            Some(&proj.branch),
            true,
            move || {
                if let Some(pw) = w.upgrade() {
                    let p_base = p_c.clone();
                    let c2 = c.clone();
                    let rm2 = rm.clone();
                    open_text_value_editor_dialog(
                        &pw,
                        t("默认基准分支", "Default Base Branch"),
                        t("Git 分支名", "Git Branch Name"),
                        &p_c.branch,
                        "main / master / develop",
                        &["main", "master", "develop", "release"],
                        t("保存", "Save"),
                        move |br| {
                            if !br.is_empty() {
                                let mut p_next = p_base.clone();
                                p_next.branch = br.clone();
                                if let Ok(v) = serde_json::to_value(&p_next) {
                                    c2.daemon.fire_rpc("project.update", v);
                                }
                                c2.show_toast(&if is_english() {
                                    format!("Base branch set to {br}")
                                } else {
                                    format!("基准分支已设为 {br}")
                                });
                                rm2();
                            }
                        },
                    );
                }
            },
        );
    }
    box_el.append(&info_card);

    // 2. Shortcuts & Workspace
    append_section_title(box_el, t("快捷入口与工作区", "Shortcuts & Workspace"));
    let shortcut_card = make_settings_card();
    {
        let p_base = proj.clone();
        let c = ctrl.clone();
        append_switch_row(
            &shortcut_card,
            t("在项目列表中置顶", "Pin in Projects List"),
            None,
            proj.is_pinned,
            false,
            move |active| {
                let mut p_next = p_base.clone();
                p_next.is_pinned = active;
                if let Ok(v) = serde_json::to_value(&p_next) {
                    c.daemon.fire_rpc("project.update", v);
                }
            },
        );
    }
    {
        let c = ctrl.clone();
        let w = win.downgrade();
        let pid = proj.id.clone();
        let count_lbl = if is_english() {
            format!("{sess_count} chats")
        } else {
            format!("{sess_count} 个会话")
        };
        append_nav_row(
            &shortcut_card,
            Some(MiloIcon::Chat),
            t("打开项目会话空间", "Open Project Workspace"),
            None,
            Some(&count_lbl),
            true,
            move || {
                if let Some(pw) = w.upgrade() {
                    pw.close();
                }
                c.open_project_overview(&pid);
            },
        );
    }
    box_el.append(&shortcut_card);

    // 3. Danger Zone
    append_section_title(box_el, t("危险操作", "Danger Zone"));
    let danger_card = make_settings_card();
    let rm_btn = Button::new();
    rm_btn.add_css_class("milo-settings-row");
    let rr = GtkBox::new(Orientation::Horizontal, 10);
    rr.set_valign(Align::Center);
    let pal = ctrl.palette();
    rr.append(&icon_widget(MiloIcon::Trash, 16, Some(&pal.danger), 1.85));
    let rl = Label::new(Some(t("移除项目关联", "Remove Project")));
    rl.add_css_class("milo-danger-label");
    rr.append(&rl);
    rm_btn.set_child(Some(&rr));
    {
        let c = ctrl.clone();
        let w = win.downgrade();
        let pid = proj.id.clone();
        let pname = proj.name.clone();
        let rp = resolved_path.clone();
        let asub = active_sub.clone();
        let rm = refresh_modal.clone();
        rm_btn.connect_clicked(move |_| {
            if let Some(pw) = w.upgrade() {
                let c2 = c.clone();
                let pid2 = pid.clone();
                let pn2 = pname.clone();
                let asub2 = asub.clone();
                let rm2 = rm.clone();
                let title = if is_english() {
                    format!("Remove \"{pname}\"?")
                } else {
                    format!("移除「{pname}」关联？")
                };
                let msg = if is_english() {
                    format!("Removes the project from Milo without deleting files or Git history in {rp}. Threads move to standalone chats.")
                } else {
                    format!("仅从应用列表移除项目映射，不会删除宿主机 {rp} 中的代码或 Git 历史；原项目会话将安全迁回独立对话。")
                };
                open_settings_confirm_dialog(
                    &pw,
                    &title,
                    &msg,
                    t("移除关联", "Remove"),
                    true,
                    move || {
                        c2.daemon.fire_rpc(
                            "project.delete",
                            json!({ "projectId": pid2, "deleteInnerSessions": false }),
                        );
                        *asub2.borrow_mut() = SettingsSubRoute::None;
                        c2.show_toast(&if is_english() {
                            format!("Removed project \"{pn2}\"")
                        } else {
                            format!("已移除项目「{pn2}」关联")
                        });
                        rm2();
                    },
                );
            }
        });
    }
    danger_card.append(&rm_btn);
    box_el.append(&danger_card);
}

// ============================================================================
// Level-2: EXECUTION -> Level-3: DEFAULT_MODEL & DEFAULT_PERMISSION
// ============================================================================

fn build_execution_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    active_sub: &Rc<RefCell<SettingsSubRoute>>,
    refresh_modal: Rc<dyn Fn()>,
) {
    let settings = ctrl.state.borrow().settings.clone();
    let eff_lbl = if settings.default_reasoning_effort.trim().is_empty() {
        String::new()
    } else {
        effort_label(&settings.default_reasoning_effort).to_string()
    };
    let model_val = if eff_lbl.is_empty() {
        settings.default_model_name.clone()
    } else {
        format!("{} · {eff_lbl}", settings.default_model_name)
    };
    let (perm_lbl, _) = permission_label(&settings.default_model_permission);

    // 1. Models & Safety Policy
    append_section_title(box_el, t("模型与安全策略", "Models & Safety Policy"));
    let policy_card = make_settings_card();
    {
        let asub = active_sub.clone();
        let rm = refresh_modal.clone();
        append_nav_row(
            &policy_card,
            Some(MiloIcon::Sparkle),
            t("默认模型与推理", "Default Model & Reasoning"),
            None,
            Some(&model_val),
            false,
            move || {
                *asub.borrow_mut() = SettingsSubRoute::DefaultModel;
                rm();
            },
        );
    }
    {
        let asub = active_sub.clone();
        let rm = refresh_modal.clone();
        append_nav_row(
            &policy_card,
            Some(MiloIcon::Lock),
            t("新会话默认权限", "Default Permission"),
            None,
            Some(perm_lbl),
            true,
            move || {
                *asub.borrow_mut() = SettingsSubRoute::DefaultPermission;
                rm();
            },
        );
    }
    box_el.append(&policy_card);

    // 2. Mid-Turn Send Mode
    append_section_title(box_el, t("会话运行中发送方式", "Mid-Turn Send Mode"));
    let mid_card = make_settings_card();
    let mid_cur = if settings.mid_turn_send_mode.eq_ignore_ascii_case("STEER") {
        "STEER"
    } else {
        "QUEUE"
    };
    let mid_rows = [
        (
            "QUEUE",
            t("加入队列", "Queue"),
            t(
                "等待当前回复完成后，按顺序自动执行下一条消息",
                "Wait for the current turn to finish, then run queued messages in order",
            ),
        ),
        (
            "STEER",
            t("实时引导", "Steer"),
            t(
                "立即介入当前执行中的任务，结合新指令调整推进方向",
                "Interject immediately into the running task to steer its direction",
            ),
        ),
    ];
    for (idx, (code, lbl, hint)) in mid_rows.into_iter().enumerate() {
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        append_option_check_row(
            ctrl,
            &mid_card,
            lbl,
            Some(hint),
            mid_cur == code,
            None,
            None,
            idx > 0,
            move || {
                mutate_live_settings(&c, |s| s.mid_turn_send_mode = code.into());
                rm();
            },
        );
    }
    box_el.append(&mid_card);

    // 3. Workspace Isolation
    append_section_title(box_el, t("代码工作区隔离", "Workspace Isolation"));
    let iso_card = make_settings_card();
    let iso_cur = if settings
        .default_workspace_isolation
        .eq_ignore_ascii_case("LOCAL")
    {
        "LOCAL"
    } else {
        "WORKTREE"
    };
    let iso_rows = [
        (
            "WORKTREE",
            "Git Worktree",
            t(
                "为并行任务自动创建独立 Git Worktree，互不污染主分支",
                "Automatically isolate parallel tasks in separate Git worktrees",
            ),
        ),
        (
            "LOCAL",
            t("本地分支", "Local Branch"),
            t(
                "直接在宿主机当前分支执行修改，适合单线快速迭代",
                "Edit directly on your current branch for fast single-thread iteration",
            ),
        ),
    ];
    for (idx, (code, lbl, desc)) in iso_rows.into_iter().enumerate() {
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        append_option_check_row(
            ctrl,
            &iso_card,
            lbl,
            Some(desc),
            iso_cur == code,
            None,
            None,
            idx > 0,
            move || {
                mutate_live_settings(&c, |s| s.default_workspace_isolation = code.into());
                rm();
            },
        );
    }
    box_el.append(&iso_card);
    append_section_footer(
        box_el,
        t(
            "以上默认值仅作用于新发起的对话；已有会话仍可在输入框胶囊内单独切换。",
            "Defaults apply to new chats; existing threads can be switched independently in the composer.",
        ),
    );
}

fn build_default_model_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    refresh_modal: Rc<dyn Fn()>,
) {
    let (settings, catalog, providers) = {
        let st = ctrl.state.borrow();
        let active_p = Some(st.settings.default_provider_name.as_str());
        let mut provs = st.configured_providers_for_selector(active_p);
        for m in &st.model_catalog {
            if !provs.iter().any(|p| p == &m.provider) {
                provs.push(m.provider.clone());
            }
        }
        (st.settings.clone(), st.model_catalog.clone(), provs)
    };

    let active_opt = catalog.iter().find(|m| {
        m.provider == settings.default_provider_name
            && (m.name == settings.default_model_name
                || m.slug.as_deref() == Some(settings.default_model_name.as_str()))
    });
    let supported_efforts: Vec<String> = active_opt
        .map(|m| m.supported_efforts.clone())
        .unwrap_or_else(|| vec!["LOW".into(), "MEDIUM".into(), "HIGH".into()]);
    let supports_fast = active_opt.map(|m| m.supports_fast_mode).unwrap_or(false);

    if !supported_efforts.is_empty() || supports_fast {
        append_section_title(
            box_el,
            if supported_efforts.is_empty() {
                t("输出通道", "Output Lane")
            } else {
                t("默认推理强度", "Default Reasoning Effort")
            },
        );
        let eff_card = make_settings_card();
        for (idx, eff) in supported_efforts.iter().enumerate() {
            let eff_owned = eff.clone();
            let c = ctrl.clone();
            let rm = refresh_modal.clone();
            append_option_check_row(
                ctrl,
                &eff_card,
                effort_label(eff),
                Some(effort_hint(eff)),
                settings
                    .default_reasoning_effort
                    .eq_ignore_ascii_case(eff),
                None,
                None,
                idx > 0,
                move || {
                    mutate_live_settings(&c, |s| {
                        s.default_reasoning_effort = eff_owned.clone();
                    });
                    rm();
                },
            );
        }
        if supports_fast {
            let fast_hint = active_opt
                .and_then(|m| m.fast_mode_hint.as_deref())
                .filter(|s| !s.trim().is_empty())
                .map(localize_dynamic)
                .unwrap_or_else(|| {
                    t(
                        "开启后优先分配低延迟算力通道",
                        "Prioritize low-latency fast compute lane",
                    )
                    .to_string()
                });
            let c = ctrl.clone();
            append_switch_row(
                &eff_card,
                t("Fast 极速输出通道", "Fast Mode"),
                Some(&fast_hint),
                settings.default_fast_mode.unwrap_or(false),
                !supported_efforts.is_empty(),
                move |active| mutate_live_settings(&c, |s| s.default_fast_mode = Some(active)),
            );
        }
        box_el.append(&eff_card);
    }

    for prov in providers {
        let models: Vec<&ModelOption> = catalog.iter().filter(|m| m.provider == prov).collect();
        if models.is_empty() {
            continue;
        }
        append_section_title(box_el, &prov);
        let group_card = make_settings_card();
        for (idx, opt) in models.iter().enumerate() {
            let selected = opt.provider == settings.default_provider_name
                && opt.name == settings.default_model_name;
            let tag_str = if opt.tag.trim().is_empty() {
                None
            } else {
                Some(localize_dynamic(&opt.tag))
            };
            let ctx_str = format_token_count(opt.context_window_tokens);
            let ctx_badge = if ctx_str.is_empty() {
                None
            } else {
                Some(ctx_str.as_str())
            };
            let c = ctrl.clone();
            let p_name = opt.provider.clone();
            let m_name = opt.name.clone();
            let def_eff = opt.default_effort.clone();
            let rm = refresh_modal.clone();
            append_option_check_row(
                ctrl,
                &group_card,
                &opt.name,
                tag_str.as_deref(),
                selected,
                Some(&opt.provider),
                ctx_badge,
                idx > 0,
                move || {
                    mutate_live_settings(&c, |s| {
                        s.default_provider_name = p_name.clone();
                        s.default_model_name = m_name.clone();
                        if !def_eff.is_empty() {
                            s.default_reasoning_effort = def_eff.clone();
                        }
                    });
                    rm();
                },
            );
        }
        box_el.append(&group_card);
    }
}

fn build_default_permission_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    refresh_modal: Rc<dyn Fn()>,
) {
    append_section_title(box_el, t("代理工具执行权限", "Agent Tool Permission"));
    let cur = ctrl.state.borrow().settings.default_model_permission.clone();
    let card = make_settings_card();
    for (idx, code) in ["READ_ONLY", "APPROVAL", "AUTO_EDIT", "FULL_ACCESS"]
        .into_iter()
        .enumerate()
    {
        let (lbl, hint) = permission_label(code);
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        append_option_check_row(
            ctrl,
            &card,
            lbl,
            Some(hint),
            cur.eq_ignore_ascii_case(code),
            None,
            None,
            idx > 0,
            move || {
                mutate_live_settings(&c, |s| s.default_model_permission = code.into());
                rm();
            },
        );
    }
    box_el.append(&card);
}

// ============================================================================
// Level-2: DATA_STORAGE -> Level-3: ARCHIVED_SESSIONS -> Level-4: Confirm Delete
// ============================================================================

pub(crate) const MAX_CACHE_SCAN_DEPTH: usize = 16;

pub(crate) fn compute_dir_bytes(path: &Path) -> u64 {
    compute_dir_bytes_at_depth(path, 0)
}

fn compute_dir_bytes_at_depth(path: &Path, depth: usize) -> u64 {
    if depth > MAX_CACHE_SCAN_DEPTH {
        return 0;
    }
    let Ok(root_meta) = std::fs::symlink_metadata(path) else {
        return 0;
    };
    if root_meta.file_type().is_symlink() || !root_meta.file_type().is_dir() {
        return 0;
    }
    let Ok(entries) = std::fs::read_dir(path) else {
        return 0;
    };
    let mut total = 0u64;
    for entry in entries.flatten() {
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_symlink() {
            continue;
        }
        if ft.is_dir() {
            if depth < MAX_CACHE_SCAN_DEPTH {
                total = total.saturating_add(compute_dir_bytes_at_depth(&entry.path(), depth + 1));
            }
        } else if ft.is_file() {
            if let Ok(meta) = entry.metadata() {
                total = total.saturating_add(meta.len());
            }
        }
    }
    total
}

pub(crate) fn collect_local_cache_dirs(cache_base: &Path) -> Vec<PathBuf> {
    let mut dirs = Vec::new();
    for app_folder in ["milo", "milo-desktop"] {
        let parent = cache_base.join(app_folder);
        for sub in ["attachments", "pasted", "pasted_media", "bot_pasted"] {
            dirs.push(parent.join(sub));
        }
    }
    dirs
}

pub(crate) fn compute_cache_dirs_bytes(dirs: &[PathBuf]) -> u64 {
    let mut total = 0u64;
    for d in dirs {
        total = total.saturating_add(compute_dir_bytes(d));
    }
    total
}

pub(crate) fn clear_cache_dirs_safely(dirs: &[PathBuf]) -> bool {
    let mut cleared = false;
    for dir in dirs {
        // Safety invariant: NEVER touch daemon's permanent ~/.milo/uploads store or follow symlinks.
        let dir_str = dir.to_string_lossy();
        if dir_str.ends_with("/.milo/uploads") || dir_str.contains("/.milo/uploads/") {
            continue;
        }
        let Ok(root_meta) = std::fs::symlink_metadata(dir) else {
            continue;
        };
        if root_meta.file_type().is_symlink() || !root_meta.file_type().is_dir() {
            continue;
        }
        let Ok(entries) = std::fs::read_dir(dir) else {
            continue;
        };
        for entry in entries.flatten() {
            let Ok(ft) = entry.file_type() else {
                continue;
            };
            let p = entry.path();
            let ok = if ft.is_symlink() || ft.is_file() {
                std::fs::remove_file(&p).is_ok()
            } else if ft.is_dir() {
                std::fs::remove_dir_all(&p).is_ok()
            } else {
                false
            };
            if ok {
                cleared = true;
            }
        }
    }
    cleared
}

fn format_cache_bytes(bytes: u64) -> String {
    if bytes == 0 {
        return "0 MB".to_string();
    }
    if bytes < 1_048_576 {
        format!("{} KB", (bytes / 1024).max(1))
    } else {
        format!("{:.1} MB", bytes as f64 / 1_048_576.0)
    }
}

fn archived_top_level_sessions(ctrl: &Rc<AppController>) -> Vec<ChatSession> {
    let st = ctrl.state.borrow();
    st.sessions
        .iter()
        .filter(|sess| {
            sess.is_archived
                && (sess.parent_session_id.is_none()
                    || !st.sessions.iter().any(|p| {
                        Some(p.id.as_str()) == sess.parent_session_id.as_deref() && p.is_archived
                    }))
        })
        .cloned()
        .collect()
}

fn build_data_storage_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    active_sub: &Rc<RefCell<SettingsSubRoute>>,
    refresh_modal: Rc<dyn Fn()>,
) {
    let archive_count = archived_top_level_sessions(ctrl).len();
    let cache_base = dirs::cache_dir().unwrap_or_else(std::env::temp_dir);
    let mut cache_dirs = collect_local_cache_dirs(&cache_base);
    let active_att_dir = ctrl.attachment_cache_dir();
    if !cache_dirs.iter().any(|d| active_att_dir.starts_with(d)) {
        cache_dirs.push(active_att_dir);
    }

    append_section_title(box_el, t("对话归档", "Archive"));
    let archive_card = make_settings_card();
    {
        let val_lbl = if is_english() {
            format!("{archive_count} threads")
        } else {
            format!("{archive_count} 条会话")
        };
        let asub = active_sub.clone();
        let rm = refresh_modal.clone();
        append_nav_row(
            &archive_card,
            Some(MiloIcon::Archive),
            t("已归档对话", "Archived Chats"),
            None,
            Some(&val_lbl),
            false,
            move || {
                *asub.borrow_mut() = SettingsSubRoute::ArchivedSessions;
                rm();
            },
        );
    }
    box_el.append(&archive_card);

    append_section_title(box_el, t("本机存储", "Local Storage"));
    let cache_card = make_settings_card();
    let cache_btn = Button::new();
    cache_btn.add_css_class("milo-settings-row");
    let crow = GtkBox::new(Orientation::Horizontal, 12);
    crow.set_valign(Align::Center);
    crow.append(&icon_widget(MiloIcon::Trash, 16, None, 1.85));
    let ccol = GtkBox::new(Orientation::Vertical, 2);
    ccol.set_hexpand(true);
    let cl1 = Label::new(Some(t("清理本地缓存", "Clear Local Cache")));
    cl1.set_xalign(0.0);
    let cl2 = Label::new(Some(t(
        "仅清除图片缩略图与临时渲染缓存",
        "Clears only thumbnails and temporary render caches",
    )));
    cl2.add_css_class("milo-muted");
    cl2.set_xalign(0.0);
    ccol.append(&cl1);
    ccol.append(&cl2);
    crow.append(&ccol);
    let sz_lbl = Label::new(Some("…"));
    sz_lbl.add_css_class("milo-muted");
    crow.append(&sz_lbl);
    cache_btn.set_child(Some(&crow));
    {
        let dirs_scan = cache_dirs.clone();
        let sz_weak = sz_lbl.downgrade();
        let rx = ctrl
            .daemon
            .spawn_blocking_io(move || compute_cache_dirs_bytes(&dirs_scan));
        glib::MainContext::default().spawn_local(async move {
            if let Ok(bytes) = rx.await {
                if let Some(lbl) = sz_weak.upgrade() {
                    lbl.set_text(&format_cache_bytes(bytes));
                }
            }
        });
    }
    {
        let c = ctrl.clone();
        let dirs_clear = cache_dirs;
        let rm = refresh_modal.clone();
        cache_btn.connect_clicked(move |btn| {
            btn.set_sensitive(false);
            let btn_weak = btn.downgrade();
            let c2 = c.clone();
            let rm2 = rm.clone();
            let target_dirs = dirs_clear.clone();
            let rx = c
                .daemon
                .spawn_blocking_io(move || clear_cache_dirs_safely(&target_dirs));
            glib::MainContext::default().spawn_local(async move {
                let cleared = rx.await.unwrap_or(false);
                if let Some(b) = btn_weak.upgrade() {
                    b.set_sensitive(true);
                }
                c2.show_toast(if cleared {
                    t("已清理本地缓存", "Local cache cleared")
                } else {
                    t("暂无可清理缓存", "No cache to clear")
                });
                rm2();
            });
        });
    }
    cache_card.append(&cache_btn);
    box_el.append(&cache_card);
    append_section_footer(
        box_el,
        t(
            "源码、工作区分支与完整会话记录均保存在个人电脑/宿主机上，应用仅缓存临时视图索引。",
            "Source code, branches, and full histories live on your host computer; the app stores only temporary caches.",
        ),
    );
}

fn build_archived_sessions_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    win: &Window,
    refresh_modal: Rc<dyn Fn()>,
) {
    let archived = archived_top_level_sessions(ctrl);
    let hdr = if is_english() {
        format!("Archived Threads ({})", archived.len())
    } else {
        format!("已归档会话 ({})", archived.len())
    };
    append_section_title(box_el, &hdr);
    let card = make_settings_card();

    if archived.is_empty() {
        let em = Label::new(Some(t(
            "暂无已归档对话\n在侧栏或会话右上角菜单归档的对话会收纳于此。",
            "No archived chats\nThreads you archive from the drawer or menu appear here.",
        )));
        em.add_css_class("milo-muted");
        em.set_justify(gtk4::Justification::Center);
        em.set_margin_top(26);
        em.set_margin_bottom(26);
        em.set_margin_start(20);
        em.set_margin_end(20);
        card.append(&em);
    } else {
        for (idx, sess) in archived.into_iter().enumerate() {
            if idx > 0 {
                append_divider(&card);
            }
            let row = GtkBox::new(Orientation::Horizontal, 8);
            row.add_css_class("milo-settings-row-static");
            row.set_valign(Align::Center);

            let col = GtkBox::new(Orientation::Vertical, 2);
            col.set_hexpand(true);
            let tl = Label::new(Some(&sess.title));
            tl.set_xalign(0.0);
            tl.set_ellipsize(pango::EllipsizeMode::End);
            let lock_tag = if sess.is_locked {
                t("已锁定 · ", "Locked · ")
            } else {
                ""
            };
            let grp = localize_dynamic(&sess.group_label);
            let meta_txt = if is_english() {
                format!("{lock_tag}{grp} · {} msgs", sess.messages.len())
            } else {
                format!("{lock_tag}{grp} · {} 条消息", sess.messages.len())
            };
            let ml = Label::new(Some(&meta_txt));
            ml.add_css_class("milo-muted");
            ml.set_xalign(0.0);
            col.append(&tl);
            col.append(&ml);
            row.append(&col);

            if sess.is_locked {
                let unlock_b = Button::with_label(t("解锁", "Unlock"));
                unlock_b.add_css_class("milo-chip-btn");
                let c = ctrl.clone();
                let s_base = sess.clone();
                let rm = refresh_modal.clone();
                unlock_b.connect_clicked(move |_| {
                    let mut s_next = s_base.clone();
                    s_next.is_locked = false;
                    c.upsert_session(s_next);
                    c.show_toast(t("已解除聊天锁", "Thread unlocked"));
                    rm();
                });
                row.append(&unlock_b);
            }

            let restore_b = Button::with_label(t("恢复", "Restore"));
            restore_b.add_css_class("milo-pill-btn");
            {
                let c = ctrl.clone();
                let s_base = sess.clone();
                let rm = refresh_modal.clone();
                restore_b.connect_clicked(move |_| {
                    let mut s_next = s_base.clone();
                    s_next.is_archived = false;
                    c.upsert_session(s_next);
                    c.show_toast(t("已恢复对话", "Chat restored"));
                    rm();
                });
            }
            row.append(&restore_b);

            let del_b = Button::with_label(t("删除", "Delete"));
            del_b.add_css_class(if sess.is_locked {
                "milo-chip-btn"
            } else {
                "milo-danger-btn"
            });
            {
                let c = ctrl.clone();
                let w = win.downgrade();
                let sid = sess.id.clone();
                let stitle = sess.title.clone();
                let locked = sess.is_locked;
                let rm = refresh_modal.clone();
                del_b.connect_clicked(move |_| {
                    if locked {
                        c.show_toast(t(
                            "该聊天已锁定，请先解锁后再删除",
                            "This thread is locked; unlock it first",
                        ));
                        return;
                    }
                    if let Some(pw) = w.upgrade() {
                        let c2 = c.clone();
                        let sid2 = sid.clone();
                        let rm2 = rm.clone();
                        let title = if is_english() {
                            format!("Delete \"{stitle}\" Permanently?")
                        } else {
                            format!("彻底删除「{stitle}」？")
                        };
                        open_settings_confirm_dialog(
                            &pw,
                            &title,
                            t(
                                "删除后无法恢复该归档对话中的消息记录。",
                                "Messages in this archived thread cannot be recovered after deletion.",
                            ),
                            t("彻底删除", "Delete Permanently"),
                            true,
                            move || {
                                c2.daemon
                                    .fire_rpc("session.delete", json!({ "sessionId": sid2 }));
                                c2.show_toast(t("已删除", "Deleted"));
                                rm2();
                            },
                        );
                    }
                });
            }
            row.append(&del_b);
            card.append(&row);
        }
    }
    box_el.append(&card);
}

// ============================================================================
// Level-2: ABOUT
// ============================================================================

fn build_about_settings(ctrl: &Rc<AppController>, box_el: &GtkBox) {
    let (hi, connected) = {
        let st = ctrl.state.borrow();
        (st.host_info.clone(), st.connected)
    };

    let brand_card = GtkBox::new(Orientation::Horizontal, 14);
    brand_card.add_css_class("milo-card");
    brand_card.set_valign(Align::Center);
    brand_card.append(&brand_emblem_widget(52, ctrl.palette().is_dark));
    let col = GtkBox::new(Orientation::Vertical, 3);
    col.set_valign(Align::Center);
    let t_lbl = Label::new(Some("Milo"));
    t_lbl.add_css_class("milo-title-lg");
    t_lbl.set_xalign(0.0);
    let v_txt = if is_english() {
        format!("Version v{}", env!("CARGO_PKG_VERSION"))
    } else {
        format!("版本 v{}", env!("CARGO_PKG_VERSION"))
    };
    let v = Label::new(Some(&v_txt));
    v.add_css_class("milo-secondary");
    v.set_xalign(0.0);
    col.append(&t_lbl);
    col.append(&v);
    brand_card.append(&col);
    box_el.append(&brand_card);

    append_section_title(box_el, t("连接信息", "Connection"));
    let spec_card = make_settings_card();
    append_info_row(
        &spec_card,
        t("连接模式", "Connection Mode"),
        if connected {
            t("宿主机 E2EE", "Host E2EE")
        } else {
            t("未配对宿主机", "Host Unpaired")
        },
        false,
    );
    let host_name = if hi.name.trim().is_empty() {
        t("未配对", "Unpaired")
    } else {
        hi.name.trim()
    };
    append_info_row(&spec_card, t("当前主机", "Active Host"), host_name, true);
    box_el.append(&spec_card);
}

// ============================================================================
// Level-3 & Level-4 Monochrome Modal Dialogs (1:1 Android MonochromeDialog.kt)
// ============================================================================

fn build_monochrome_dialog_window(parent: &Window, title: &str, width: i32) -> (Window, GtkBox) {
    let win = Window::builder()
        .transient_for(parent)
        .modal(true)
        .title(title)
        .default_width(width)
        .build();
    win.add_css_class("milo-window");
    let hb = HeaderBar::new();
    hb.add_css_class("milo-titlebar");
    win.set_titlebar(Some(&hb));
    attach_escape_to_close(&win);

    let bx = GtkBox::new(Orientation::Vertical, 12);
    bx.set_margin_top(18);
    bx.set_margin_bottom(18);
    bx.set_margin_start(18);
    bx.set_margin_end(18);
    (win, bx)
}

fn open_settings_confirm_dialog(
    parent: &Window,
    title: &str,
    message: &str,
    confirm_label: &str,
    is_destructive: bool,
    on_confirm: impl Fn() + 'static,
) {
    let (win, bx) = build_monochrome_dialog_window(parent, title, 400);
    let msg = Label::new(Some(message));
    msg.add_css_class("milo-secondary");
    msg.set_xalign(0.0);
    msg.set_wrap(true);
    bx.append(&msg);

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let wc = win.downgrade();
    cancel.connect_clicked(move |_| {
        if let Some(w) = wc.upgrade() {
            w.close();
        }
    });
    let confirm = Button::with_label(confirm_label);
    confirm.add_css_class(if is_destructive {
        "milo-danger-solid-btn"
    } else {
        "milo-primary-btn"
    });
    let ws = win.downgrade();
    confirm.connect_clicked(move |_| {
        if let Some(w) = ws.upgrade() {
            w.close();
        }
        on_confirm();
    });
    row.append(&cancel);
    row.append(&confirm);
    bx.append(&row);
    win.set_child(Some(&bx));
    win.present();
}

fn open_text_value_editor_dialog(
    parent: &Window,
    title: &str,
    field_label: &str,
    initial_value: &str,
    placeholder: &str,
    presets: &[&str],
    confirm_label: &str,
    on_confirm: impl Fn(String) + 'static,
) {
    let (win, bx) = build_monochrome_dialog_window(parent, title, 440);
    let fl = Label::new(Some(field_label));
    fl.add_css_class("milo-muted");
    fl.set_xalign(0.0);
    bx.append(&fl);

    let entry = Entry::new();
    entry.add_css_class("milo-entry");
    entry.set_text(initial_value);
    entry.set_placeholder_text(Some(placeholder));
    bx.append(&entry);

    if !presets.is_empty() {
        let p_row = GtkBox::new(Orientation::Horizontal, 6);
        for &p in presets {
            let pb = Button::with_label(p);
            pb.add_css_class("milo-chip-btn");
            let e_c = entry.clone();
            let pv = p.to_string();
            pb.connect_clicked(move |_| e_c.set_text(&pv));
            p_row.append(&pb);
        }
        let sc = ScrolledWindow::builder()
            .hscrollbar_policy(gtk4::PolicyType::Automatic)
            .vscrollbar_policy(gtk4::PolicyType::Never)
            .propagate_natural_height(true)
            .child(&p_row)
            .build();
        bx.append(&sc);
    }

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let wc = win.downgrade();
    cancel.connect_clicked(move |_| {
        if let Some(w) = wc.upgrade() {
            w.close();
        }
    });
    let confirm = Button::with_label(confirm_label);
    confirm.add_css_class("milo-primary-btn");
    let ws = win.downgrade();
    let e_s = entry.clone();
    confirm.connect_clicked(move |_| {
        let val = e_s.text().trim().to_string();
        if let Some(w) = ws.upgrade() {
            w.close();
        }
        on_confirm(val);
    });
    row.append(&cancel);
    row.append(&confirm);
    bx.append(&row);
    win.set_child(Some(&bx));
    win.present();
}

fn open_project_name_desc_dialog(
    parent: &Window,
    title: &str,
    initial_name: &str,
    initial_desc: &str,
    default_root_hint: Option<&str>,
    confirm_label: &str,
    on_confirm: impl Fn(String, String) + 'static,
) {
    let (win, bx) = build_monochrome_dialog_window(parent, title, 430);
    let nl = Label::new(Some(t("项目名称", "Project Name")));
    nl.add_css_class("milo-muted");
    nl.set_xalign(0.0);
    bx.append(&nl);
    let name_e = Entry::new();
    name_e.add_css_class("milo-entry");
    name_e.set_text(initial_name);
    name_e.set_placeholder_text(Some(t(
        "例如：Milo-Core 或 BillingAPI",
        "e.g. Milo-Core or BillingAPI",
    )));
    bx.append(&name_e);

    let dl = Label::new(Some(t("项目说明（可选）", "Description (Optional)")));
    dl.add_css_class("milo-muted");
    dl.set_xalign(0.0);
    bx.append(&dl);
    let desc_e = Entry::new();
    desc_e.add_css_class("milo-entry");
    desc_e.set_text(initial_desc);
    desc_e.set_placeholder_text(Some(t("一句话描述仓库用途", "Short repository summary")));
    bx.append(&desc_e);

    if let Some(root_hint) = default_root_hint {
        let hl = Label::new(Some(&if is_english() {
            format!("Creates at {root_hint}/<name>")
        } else {
            format!("将创建于 {root_hint}/<项目名>")
        }));
        hl.add_css_class("milo-mono");
        hl.add_css_class("milo-muted");
        hl.set_xalign(0.0);
        bx.append(&hl);
    }

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let wc = win.downgrade();
    cancel.connect_clicked(move |_| {
        if let Some(w) = wc.upgrade() {
            w.close();
        }
    });
    let confirm = Button::with_label(confirm_label);
    confirm.add_css_class("milo-primary-btn");
    let ws = win.downgrade();
    let ne = name_e.clone();
    let de = desc_e.clone();
    confirm.connect_clicked(move |_| {
        let name = ne.text().trim().to_string();
        if name.is_empty() {
            return;
        }
        let desc = de.text().trim().to_string();
        if let Some(w) = ws.upgrade() {
            w.close();
        }
        on_confirm(name, desc);
    });
    row.append(&cancel);
    row.append(&confirm);
    bx.append(&row);
    win.set_child(Some(&bx));
    win.present();
}

fn hex_to_hsv(hex: &str) -> (f64, f64, f64) {
    let (r, g, b, _) = parse_hex_rgba_f64(hex);
    let max_c = r.max(g).max(b);
    let min_c = r.min(g).min(b);
    let delta = max_c - min_c;
    let mut h = 0.0;
    if delta > 0.0001 {
        if (max_c - r).abs() < 0.0001 {
            h = ((g - b) / delta) % 6.0;
        } else if (max_c - g).abs() < 0.0001 {
            h = ((b - r) / delta) + 2.0;
        } else {
            h = ((r - g) / delta) + 4.0;
        }
        h /= 6.0;
        if h < 0.0 {
            h += 1.0;
        }
    }
    let s = if max_c > 0.0001 { delta / max_c } else { 0.0 };
    (h.clamp(0.0, 1.0), s.clamp(0.0, 1.0), max_c.clamp(0.0, 1.0))
}

fn hsv_to_hex(h: f64, s: f64, v: f64) -> String {
    let hh = h.clamp(0.0, 1.0) * 6.0;
    let c = v.clamp(0.0, 1.0) * s.clamp(0.0, 1.0);
    let x = c * (1.0 - ((hh % 2.0) - 1.0).abs());
    let m = v.clamp(0.0, 1.0) - c;
    let (r1, g1, b1) = match (hh as i32) % 6 {
        0 => (c, x, 0.0),
        1 => (x, c, 0.0),
        2 => (0.0, c, x),
        3 => (0.0, x, c),
        4 => (x, 0.0, c),
        _ => (c, 0.0, x),
    };
    let r = ((r1 + m) * 255.0).round().clamp(0.0, 255.0) as u8;
    let g = ((g1 + m) * 255.0).round().clamp(0.0, 255.0) as u8;
    let b = ((b1 + m) * 255.0).round().clamp(0.0, 255.0) as u8;
    format!("#{r:02X}{g:02X}{b:02X}")
}

fn open_custom_color_dialog(
    parent: &Window,
    ctrl: &Rc<AppController>,
    initial_hex: &str,
    on_apply: impl Fn(String) + 'static,
) {
    let (win, bx) = build_monochrome_dialog_window(
        parent,
        t("自定义主题颜色", "Custom Theme Accent"),
        430,
    );
    let norm = if is_valid_hex_color(initial_hex) {
        initial_hex.to_uppercase()
    } else {
        "#2563EB".to_string()
    };
    let (h0, s0, v0) = hex_to_hsv(&norm);
    let current_hex = Rc::new(RefCell::new(norm.clone()));
    let suppress = Rc::new(Cell::new(false));

    // Live color swatch preview
    let preview_area = DrawingArea::new();
    preview_area.set_content_height(46);
    {
        let ch = current_hex.clone();
        preview_area.set_draw_func(move |_w, cr, width, height| {
            let hex = ch.borrow().clone();
            let (r, g, b, _) = parse_hex_rgba_f64(&hex);
            cr.set_source_rgba(r, g, b, 1.0);
            let _ = cr.rectangle(0.0, 0.0, width as f64, height as f64);
            let _ = cr.fill();
        });
    }
    bx.append(&preview_area);

    let h_scale = Scale::with_range(Orientation::Horizontal, 0.0, 360.0, 1.0);
    h_scale.set_value(h0 * 360.0);
    let s_scale = Scale::with_range(Orientation::Horizontal, 0.0, 100.0, 1.0);
    s_scale.set_value(s0 * 100.0);
    let v_scale = Scale::with_range(Orientation::Horizontal, 0.0, 100.0, 1.0);
    v_scale.set_value(v0 * 100.0);

    for (lbl_txt, sc) in [
        (t("色相 (Hue)", "Hue"), &h_scale),
        (t("饱和度 (Saturation)", "Saturation"), &s_scale),
        (t("明度 (Brightness)", "Brightness"), &v_scale),
    ] {
        let l = Label::new(Some(lbl_txt));
        l.add_css_class("milo-muted");
        l.set_xalign(0.0);
        bx.append(&l);
        bx.append(sc);
    }

    let hex_e = Entry::new();
    hex_e.add_css_class("milo-entry");
    hex_e.set_text(&norm);
    hex_e.set_placeholder_text(Some("#2563EB"));
    bx.append(&hex_e);

    let sync_from_sliders = {
        let h_c = h_scale.clone();
        let s_c = s_scale.clone();
        let v_c = v_scale.clone();
        let he_c = hex_e.clone();
        let pa_c = preview_area.clone();
        let ch_c = current_hex.clone();
        let sup_c = suppress.clone();
        Rc::new(move || {
            if sup_c.get() {
                return;
            }
            let hex = hsv_to_hex(
                h_c.value() / 360.0,
                s_c.value() / 100.0,
                v_c.value() / 100.0,
            );
            *ch_c.borrow_mut() = hex.clone();
            sup_c.set(true);
            he_c.set_text(&hex);
            sup_c.set(false);
            pa_c.queue_draw();
        })
    };
    for sc in [&h_scale, &s_scale, &v_scale] {
        let cb = sync_from_sliders.clone();
        sc.connect_value_changed(move |_| cb());
    }
    {
        let h_c = h_scale.clone();
        let s_c = s_scale.clone();
        let v_c = v_scale.clone();
        let pa_c = preview_area.clone();
        let ch_c = current_hex.clone();
        let sup_c = suppress.clone();
        hex_e.connect_changed(move |e| {
            if sup_c.get() {
                return;
            }
            let txt = e.text().trim().to_uppercase();
            if is_valid_hex_color(&txt) {
                *ch_c.borrow_mut() = txt.clone();
                let (nh, ns, nv) = hex_to_hsv(&txt);
                sup_c.set(true);
                h_c.set_value(nh * 360.0);
                s_c.set_value(ns * 100.0);
                v_c.set_value(nv * 100.0);
                sup_c.set(false);
                pa_c.queue_draw();
            }
        });
    }

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let wc = win.downgrade();
    cancel.connect_clicked(move |_| {
        if let Some(w) = wc.upgrade() {
            w.close();
        }
    });
    let apply = Button::with_label(t("应用颜色", "Apply Color"));
    apply.add_css_class("milo-primary-btn");
    let ws = win.downgrade();
    let he_s = hex_e.clone();
    let c_s = ctrl.clone();
    apply.connect_clicked(move |_| {
        let val = he_s.text().trim().to_uppercase();
        if is_valid_hex_color(&val) {
            if let Some(w) = ws.upgrade() {
                w.close();
            }
            on_apply(val);
        } else {
            c_s.show_toast(t(
                "请输入合法 7 位十六进制色值（如 #2563EB）",
                "Enter a valid 7-character hex color (e.g. #2563EB)",
            ));
        }
    });
    row.append(&cancel);
    row.append(&apply);
    bx.append(&row);
    win.set_child(Some(&bx));
    win.present();
}

fn open_provider_config_dialog(
    parent: &Window,
    ctrl: &Rc<AppController>,
    provider: &str,
    cfg: Option<&ProviderUserConfig>,
    sub_has_key: bool,
    sub_base_url: Option<&str>,
    refresh_modal: Rc<dyn Fn()>,
) {
    let title = if is_english() {
        format!("Configure {provider}")
    } else {
        format!("配置 {provider}")
    };
    let (win, bx) = build_monochrome_dialog_window(parent, &title, 450);
    let is_ollama = provider == "Ollama";
    let has_saved_key = cfg.map(|c| c.has_api_key).unwrap_or(false) || sub_has_key;

    let key_e = PasswordEntry::new();
    key_e.add_css_class("milo-entry");
    key_e.set_show_peek_icon(true);
    key_e.set_placeholder_text(Some(if has_saved_key {
        t("已保存 API Key（留空保持不变）", "API Key saved (leave blank to keep)")
    } else {
        t("输入 API Key", "Enter API Key")
    }));

    let clear_key_flag = Rc::new(Cell::new(false));
    if !is_ollama {
        let kl = Label::new(Some("API Key"));
        kl.add_css_class("milo-muted");
        kl.set_xalign(0.0);
        bx.append(&kl);
        bx.append(&key_e);

        if has_saved_key {
            let clr_row = GtkBox::new(Orientation::Horizontal, 8);
            clr_row.set_valign(Align::Center);
            let cl = Label::new(Some(t("清除已保存的 API Key", "Clear saved API Key")));
            cl.add_css_class("milo-danger-label");
            cl.set_xalign(0.0);
            cl.set_hexpand(true);
            let sw = Switch::new();
            sw.set_valign(Align::Center);
            let cf = clear_key_flag.clone();
            let ke_c = key_e.clone();
            sw.connect_state_set(move |_, active| {
                cf.set(active);
                if active {
                    ke_c.set_text("");
                }
                glib::Propagation::Proceed
            });
            clr_row.append(&cl);
            clr_row.append(&sw);
            bx.append(&clr_row);
        }
    }

    let bl = Label::new(Some(if is_ollama {
        t("Ollama 服务地址", "Ollama Endpoint")
    } else {
        t("Base URL（可选）", "Base URL (Optional)")
    }));
    bl.add_css_class("milo-muted");
    bl.set_xalign(0.0);
    bx.append(&bl);

    let base_e = Entry::new();
    base_e.add_css_class("milo-entry");
    base_e.set_placeholder_text(Some(if is_ollama {
        "http://127.0.0.1:11434"
    } else if provider == "Custom" {
        "https://api.openai.com/v1"
    } else {
        t("自定义代理地址，留空使用官方", "Custom proxy URL, blank for official")
    }));
    let init_base = cfg
        .and_then(|c| c.base_url.as_deref())
        .filter(|s| !s.is_empty())
        .or_else(|| sub_base_url.filter(|s| !s.is_empty()))
        .unwrap_or(if is_ollama { "http://127.0.0.1:11434" } else { "" });
    base_e.set_text(init_base);
    bx.append(&base_e);

    let models_e = Entry::new();
    models_e.add_css_class("milo-entry");
    models_e.set_placeholder_text(Some(t(
        "自定义模型（逗号分隔，可选）",
        "Custom models (comma-separated, optional)",
    )));
    if let Some(c) = cfg {
        if !c.custom_models.is_empty() {
            models_e.set_text(&c.custom_models.join(", "));
        }
    }
    if matches!(provider, "Custom" | "Ollama") {
        let ml = Label::new(Some(t(
            "自定义模型（逗号分隔，可选）",
            "Custom Models (comma-separated, optional)",
        )));
        ml.add_css_class("milo-muted");
        ml.set_xalign(0.0);
        bx.append(&ml);
        bx.append(&models_e);
    }

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let wc = win.downgrade();
    cancel.connect_clicked(move |_| {
        if let Some(w) = wc.upgrade() {
            w.close();
        }
    });

    let save = Button::with_label(t("保存", "Save"));
    save.add_css_class("milo-primary-btn");
    {
        let c_s = ctrl.clone();
        let pn = provider.to_string();
        let ke = key_e.clone();
        let be = base_e.clone();
        let me = models_e.clone();
        let cf = clear_key_flag.clone();
        let ws = win.downgrade();
        let rm = refresh_modal.clone();
        save.connect_clicked(move |_| {
            let api_key = ke.text().trim().to_string();
            let base_url = be.text().trim().to_string();
            let custom_models: Vec<String> = me
                .text()
                .split(',')
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .collect();
            let clear_flag = cf.get();
            let mut body = json!({
                "provider": pn,
                "baseUrl": base_url,
                "defaultModel": custom_models.first().cloned().unwrap_or_default(),
                "customModels": custom_models,
                "clearApiKey": clear_flag,
                "enabled": true,
            });
            if !clear_flag && !api_key.is_empty() {
                body["apiKey"] = json!(api_key);
            }
            if let Some(w) = ws.upgrade() {
                w.close();
            }
            let rx = c_s.daemon.call_rpc_future("provider.configure", body, 12);
            let c2 = c_s.clone();
            let rm2 = rm.clone();
            glib::MainContext::default().spawn_local(async move {
                match rx.await {
                    Ok(Ok(_)) => {
                        c2.show_toast(t("已保存配置", "Saved configuration"));
                        rm2();
                    }
                    Ok(Err(e)) => c2.show_toast(&e),
                    Err(_) => {}
                }
            });
        });
    }
    row.append(&cancel);
    row.append(&save);
    bx.append(&row);
    win.set_child(Some(&bx));
    win.present();
}

fn open_opencode_model_dialog(
    parent: &Window,
    ctrl: &Rc<AppController>,
    catalog: &[ModelOption],
    refresh_modal: Rc<dyn Fn()>,
) {
    let (win, bx) = build_monochrome_dialog_window(
        parent,
        t("OpenCode 模型配置", "OpenCode Model Config"),
        460,
    );

    let status_lbl = Label::new(Some(t(
        "正在读取宿主机 OpenCode 配置…",
        "Loading OpenCode config from host…",
    )));
    status_lbl.add_css_class("milo-muted");
    status_lbl.set_xalign(0.0);
    status_lbl.set_wrap(true);
    bx.append(&status_lbl);

    let ml = Label::new(Some(t("主模型 (model)", "Primary Model (model)")));
    ml.add_css_class("milo-muted");
    ml.set_xalign(0.0);
    bx.append(&ml);
    let m_e = Entry::new();
    m_e.add_css_class("milo-entry");
    m_e.set_placeholder_text(Some("opencode/..."));
    bx.append(&m_e);

    let sml = Label::new(Some(t(
        "轻量模型 (small_model)",
        "Small Model (small_model)",
    )));
    sml.add_css_class("milo-muted");
    sml.set_xalign(0.0);
    bx.append(&sml);
    let sm_e = Entry::new();
    sm_e.add_css_class("milo-entry");
    sm_e.set_placeholder_text(Some(t(
        "可选，留空跟随默认",
        "Optional, blank uses default",
    )));
    bx.append(&sm_e);

    let avail_slot = GtkBox::new(Orientation::Vertical, 4);
    bx.append(&avail_slot);

    let populate_models = {
        let slot = avail_slot.clone();
        let me = m_e.clone();
        let sme = sm_e.clone();
        let c_t = ctrl.clone();
        move |models: Vec<String>| {
            clear_box(&slot);
            if models.is_empty() {
                return;
            }
            let h = Label::new(Some(t(
                "可用模型（点击设为主模型，右侧按钮设为轻量模型）",
                "Available models (click: primary, button: small model)",
            )));
            h.add_css_class("milo-muted");
            h.set_xalign(0.0);
            slot.append(&h);

            let list = GtkBox::new(Orientation::Vertical, 4);
            for slug in models.into_iter().take(12) {
                let row = GtkBox::new(Orientation::Horizontal, 6);
                let main_b = Button::with_label(&slug);
                main_b.add_css_class("milo-sidebar-row");
                main_b.set_hexpand(true);
                let me_c = me.clone();
                let sl1 = slug.clone();
                let ct1 = c_t.clone();
                main_b.connect_clicked(move |_| {
                    me_c.set_text(&sl1);
                    ct1.show_toast(&format!("{}{sl1}", t("已选为主模型：", "Primary: ")));
                });

                let small_b = Button::with_label(t("设轻量", "Small"));
                small_b.add_css_class("milo-chip-btn");
                let sme_c = sme.clone();
                let sl2 = slug.clone();
                let ct2 = c_t.clone();
                small_b.connect_clicked(move |_| {
                    sme_c.set_text(&sl2);
                    ct2.show_toast(&format!("{}{sl2}", t("已选为轻量模型：", "Small model: ")));
                });
                row.append(&main_b);
                row.append(&small_b);
                list.append(&row);
            }
            let sc = ScrolledWindow::builder()
                .hscrollbar_policy(gtk4::PolicyType::Never)
                .vscrollbar_policy(gtk4::PolicyType::Automatic)
                .max_content_height(160)
                .propagate_natural_height(true)
                .child(&list)
                .build();
            slot.append(&sc);
        }
    };

    let fallback_models: Vec<String> = catalog
        .iter()
        .filter(|m| m.provider == "OpenCode")
        .map(|m| {
            m.slug
                .as_deref()
                .filter(|s| !s.is_empty())
                .unwrap_or(&m.name)
                .to_string()
        })
        .collect();
    populate_models(fallback_models.clone());

    {
        let rx = ctrl
            .daemon
            .call_rpc_future("provider.opencodeConfig.get", json!({}), 8);
        let st_l = status_lbl.clone();
        let me_l = m_e.clone();
        let sme_l = sm_e.clone();
        let fb = fallback_models;
        glib::MainContext::default().spawn_local(async move {
            match rx.await {
                Ok(Ok(v)) => {
                    let m = v.get("model").and_then(|x| x.as_str()).unwrap_or("");
                    let sm = v.get("smallModel").and_then(|x| x.as_str()).unwrap_or("");
                    let cfg_p = v.get("configPath").and_then(|x| x.as_str()).unwrap_or("");
                    if !m.is_empty() {
                        me_l.set_text(m);
                    }
                    if !sm.is_empty() {
                        sme_l.set_text(sm);
                    }
                    let mut avail: Vec<String> = v
                        .get("availableModels")
                        .and_then(|x| x.as_array())
                        .map(|arr| {
                            arr.iter()
                                .filter_map(|i| i.as_str().map(|s| s.to_string()))
                                .collect()
                        })
                        .unwrap_or_default();
                    if avail.is_empty() {
                        avail = fb;
                    }
                    populate_models(avail);
                    st_l.set_text(if !cfg_p.is_empty() {
                        t(
                            "配置文件已同步，点击下方模型可快速填入",
                            "Config synced. Click a model below to populate.",
                        )
                    } else {
                        t(
                            "点击下方模型快速填入主模型或轻量模型",
                            "Click a model below to set primary or small model.",
                        )
                    });
                }
                _ => {
                    st_l.set_text(t(
                        "暂无法读取宿主机配置，可手动填入模型 ID",
                        "Could not read host config; enter model IDs manually.",
                    ));
                }
            }
        });
    }

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let wc = win.downgrade();
    cancel.connect_clicked(move |_| {
        if let Some(w) = wc.upgrade() {
            w.close();
        }
    });
    let save = Button::with_label(t("保存", "Save"));
    save.add_css_class("milo-primary-btn");
    {
        let c_s = ctrl.clone();
        let me = m_e.clone();
        let sme = sm_e.clone();
        let ws = win.downgrade();
        let rm = refresh_modal.clone();
        save.connect_clicked(move |_| {
            let m = me.text().trim().to_string();
            let sm = sme.text().trim().to_string();
            if let Some(w) = ws.upgrade() {
                w.close();
            }
            let rx = c_s.daemon.call_rpc_future(
                "provider.opencodeConfig.set",
                json!({ "model": m, "smallModel": sm }),
                12,
            );
            let c2 = c_s.clone();
            let rm2 = rm.clone();
            glib::MainContext::default().spawn_local(async move {
                match rx.await {
                    Ok(Ok(_)) => {
                        c2.show_toast(t(
                            "已更新 OpenCode 模型配置",
                            "Updated OpenCode model config",
                        ));
                        rm2();
                    }
                    Ok(Err(e)) => c2.show_toast(&e),
                    Err(_) => {}
                }
            });
        });
    }
    row.append(&cancel);
    row.append(&save);
    bx.append(&row);
    win.set_child(Some(&bx));
    win.present();
}

pub(crate) fn format_paired_device_transport<'a>(
    transport: Option<&str>,
    remote_addr: Option<&'a str>,
) -> &'a str {
    let is_ts_remote = remote_addr
        .map(|addr| {
            let trimmed = addr.trim();
            let lower = trimmed.to_ascii_lowercase();
            if lower.starts_with("fd7a:115c:a1e0:") || lower.starts_with("[fd7a:115c:a1e0:") {
                return true;
            }
            let h = trimmed
                .trim_start_matches('[')
                .split(&[']', ':'][..])
                .next()
                .unwrap_or("");
            let parts: Vec<u8> = h.split('.').filter_map(|p| p.parse::<u8>().ok()).collect();
            parts.len() == 4 && parts[0] == 100 && (64..=127).contains(&parts[1])
        })
        .unwrap_or(false);
    let transport_upper = transport.unwrap_or("").to_ascii_uppercase();
    if transport_upper.contains("TAILSCALE") || is_ts_remote {
        t("Tailscale 组网", "Tailscale")
    } else if transport_upper.contains("RELAY") {
        t("加密中继", "Relay")
    } else if transport_upper.contains("TUNNEL") {
        t("Cloudflare 隧道", "Tunnel")
    } else if transport_upper.contains("SSH") {
        t("SSH 隧道", "SSH")
    } else if transport_upper.contains("LAN") || transport_upper.contains("WIFI") {
        t("局域网直连", "Wi-Fi")
    } else {
        remote_addr.unwrap_or("—")
    }
}

#[cfg(test)]
mod tests {
    use super::{
        clear_cache_dirs_safely, collect_local_cache_dirs, compute_cache_dirs_bytes,
        compute_dir_bytes, format_paired_device_transport, MAX_CACHE_SCAN_DEPTH,
    };

    #[test]
    fn appearance_preview_uses_localized_conversation_copy() {
        let ui = include_str!("settings_modal.rs").split("#[cfg(test)]").next().unwrap();
        assert!(ui.contains("查看摘要") && ui.contains("View summary"));
        assert!(!ui.contains("引用链接.swift") && !ui.contains("明亮浅色界面"));
    }

    #[test]
    fn test_format_paired_device_transport_recognizes_tailscale_and_routes() {
        let ts1 = format_paired_device_transport(Some("TAILSCALE"), Some("100.124.216.68:51234"));
        assert!(ts1.contains("Tailscale"));
        let ts2 = format_paired_device_transport(Some("DIRECT"), Some("100.103.184.60:12160"));
        assert!(ts2.contains("Tailscale"));
        let ts_v6 = format_paired_device_transport(Some("DIRECT"), Some("[fd7a:115c:a1e0::9]:50000"));
        assert!(ts_v6.contains("Tailscale"));
        let lan = format_paired_device_transport(Some("LAN"), Some("192.168.1.25:50000"));
        assert!(!lan.contains("Tailscale"));
    }

    #[test]
    fn test_compute_and_clear_cache_dirs_ignore_symlink_loops_and_cap_depth() {
        let tmp = std::env::temp_dir().join(format!(
            "milo_cache_test_{}",
            uuid::Uuid::new_v4().simple()
        ));
        let outside = tmp.join("outside_protected");
        std::fs::create_dir_all(&outside).unwrap();
        let outside_file = outside.join("keep.bin");
        std::fs::write(&outside_file, vec![0xABu8; 4096]).unwrap();

        let cache_base = tmp.join("cache_root");
        let milo_att = cache_base.join("milo").join("attachments");
        let milo_pm = cache_base.join("milo").join("pasted_media");
        let milo_bp = cache_base.join("milo").join("bot_pasted");
        let desk_pasted = cache_base.join("milo-desktop").join("pasted");
        for d in [&milo_att, &milo_pm, &milo_bp, &desk_pasted] {
            std::fs::create_dir_all(d).unwrap();
        }
        std::fs::write(milo_att.join("a.bin"), vec![1u8; 100]).unwrap();
        std::fs::write(milo_pm.join("b.bin"), vec![2u8; 250]).unwrap();
        std::fs::write(milo_bp.join("c.bin"), vec![3u8; 350]).unwrap();
        std::fs::write(desk_pasted.join("d.bin"), vec![4u8; 300]).unwrap();

        // Self-referential symlink cycle + symlink to external directory MUST NOT loop or count external bytes!
        #[cfg(unix)]
        {
            std::os::unix::fs::symlink(&milo_att, milo_att.join("cycle_loop")).unwrap();
            std::os::unix::fs::symlink(&outside, milo_att.join("ext_dir_link")).unwrap();
            std::os::unix::fs::symlink(&outside_file, milo_pm.join("ext_file_link")).unwrap();
        }

        // File nested deeper than MAX_CACHE_SCAN_DEPTH (16) is safely ignored
        let mut deep = milo_att.clone();
        for i in 0..=(MAX_CACHE_SCAN_DEPTH + 3) {
            deep = deep.join(format!("d{i}"));
        }
        std::fs::create_dir_all(&deep).unwrap();
        std::fs::write(deep.join("too_deep.bin"), vec![9u8; 9999]).unwrap();

        let dirs = collect_local_cache_dirs(&cache_base);
        let bytes = compute_cache_dirs_bytes(&dirs);
        assert_eq!(bytes, 100 + 250 + 350 + 300);

        // Clearing removes cache entries and unlinks symlinks WITHOUT deleting external symlink target!
        assert!(clear_cache_dirs_safely(&dirs));
        assert_eq!(compute_cache_dirs_bytes(&dirs), 0);
        assert_eq!(compute_dir_bytes(&outside), 4096);
        assert!(outside_file.is_file());

        let _ = std::fs::remove_dir_all(&tmp);
    }
}
