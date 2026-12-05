use crate::avatars::bot_avatar_widget;
use crate::crypto::PairingOffer;
use crate::daemon::ConnectionConfig;
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{brand_emblem_widget, icon_widget, provider_icon_widget, qr_code_widget, MiloIcon};
use crate::models::*;
use crate::theme::parse_hex_rgba_f64;
use crate::ui::{attach_escape_to_close, clear_box, make_scrolled_list, AppController};
use gtk4::gdk;
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, DrawingArea, Entry, EventControllerKey, HeaderBar, Label,
    Orientation, PasswordEntry, Popover, ScrolledWindow, Switch, UriLauncher, Window,
};
use serde_json::json;
use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::time::Duration;

#[derive(Default)]
struct SubscriptionsUiState {
    expanded_provider: Option<String>,
    period_by_provider: HashMap<String, UsageStatsPeriod>,
    checking_update: HashSet<String>,
    updating_cli: HashSet<String>,
    pending_confirm_update: Option<String>,
    auth_busy_provider: Option<String>,
    editing_api_provider: Option<String>,
    opencode_config_expanded: bool,
    opencode_config_loading: bool,
    opencode_model: String,
    opencode_small_model: String,
    opencode_available_models: Vec<String>,
    show_add_custom: bool,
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

fn start_pending_pair_approval_poll(
    ctrl: Rc<AppController>,
    ws_url: String,
    pinned_pk: Option<String>,
    device_id: String,
    approval_code: String,
    device_name: String,
) {
    if device_id.is_empty() && approval_code.is_empty() {
        return;
    }
    glib::MainContext::default().spawn_local(async move {
        for _ in 0..48 {
            glib::timeout_future(Duration::from_millis(2500)).await;
            let rx = ctrl.daemon.poll_pair_status_future(
                ws_url.clone(),
                pinned_pk.clone(),
                device_id.clone(),
                approval_code.clone(),
                device_name.clone(),
            );
            match rx.await {
                Ok(Ok(ex)) => {
                    if let Some(tok) = ex.device_token.filter(|s| !s.is_empty()) {
                        {
                            let mut st = ctrl.state.borrow_mut();
                            st.prefs.daemon_ws_url = ws_url.clone();
                            st.prefs.remote_device_token = Some(tok.clone());
                            st.prefs.remote_host_pub_key = pinned_pk.clone();
                            st.prefs.remote_host_name = ex.host_name.clone();
                            st.save_prefs();
                        }
                        ctrl.daemon.reconnect(ConnectionConfig {
                            ws_url,
                            device_token: Some(tok),
                            pinned_host_pub_key: pinned_pk,
                        });
                        ctrl.show_toast(t(
                            "目标宿主机已批准，已建立加密连接！",
                            "Approved on target host — encrypted connection active!",
                        ));
                        ctrl.notify_settings_refresh();
                        return;
                    }
                    if !ex.pending_approval {
                        if let Some(err) = ex.error.filter(|e| !e.is_empty()) {
                            ctrl.show_toast(&format!("{}{err}", t("配对未通过：", "Pairing rejected: ")));
                        }
                        return;
                    }
                }
                Ok(Err(_)) => {}
                Err(_) => return,
            }
        }
    });
}

// ============================================================================
// Preferences Modal (Ctrl+,)
// ============================================================================

pub fn open_settings_modal(ctrl: &Rc<AppController>, initial_cat: SettingsCategory) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(t("设置", "Settings"))
        .default_width(840)
        .default_height(600)
        .build();
    win.add_css_class("milo-window");
    let modal_hb = HeaderBar::new();
    modal_hb.add_css_class("milo-titlebar");
    win.set_titlebar(Some(&modal_hb));
    attach_escape_to_close(&win);

    let active_cat = Rc::new(RefCell::new(initial_cat));
    let last_rendered_cat = Rc::new(RefCell::new(initial_cat));
    let auto_offer_requested = Rc::new(Cell::new(false));
    let subs_ui_state = Rc::new(RefCell::new(SubscriptionsUiState::default()));
    let root = GtkBox::new(Orientation::Horizontal, 0);
    root.set_hexpand(true);
    root.set_vexpand(true);

    let nav_slot = GtkBox::new(Orientation::Vertical, 4);
    nav_slot.add_css_class("milo-sidebar");
    nav_slot.set_width_request(200);
    let nav_sc = make_scrolled_list(&nav_slot);
    nav_sc.set_hexpand(false);
    nav_sc.set_width_request(200);

    let content_slot = GtkBox::new(Orientation::Vertical, 16);
    content_slot.set_margin_top(20);
    content_slot.set_margin_bottom(24);
    content_slot.set_margin_start(22);
    content_slot.set_margin_end(22);
    content_slot.set_hexpand(true);

    let right_sc = make_scrolled_list(&content_slot);
    right_sc.add_css_class("milo-panel-canvas");
    root.append(&nav_sc);
    root.append(&right_sc);
    win.set_child(Some(&root));

    let render: Rc<RefCell<Option<Rc<dyn Fn()>>>> = Rc::new(RefCell::new(None));
    let render_ref = render.clone();
    let ctrl_c = ctrl.clone();
    let active_c = active_cat.clone();
    let last_cat_c = last_rendered_cat.clone();
    let auto_offer_c = auto_offer_requested.clone();
    let subs_ui_c = subs_ui_state.clone();
    let nav_c = nav_slot.clone();
    let content_c = content_slot.clone();
    let right_sc_c = right_sc.clone();
    let win_weak = win.downgrade();

    let rebuild: Rc<dyn Fn()> = Rc::new(move || {
        let Some(win_up) = win_weak.upgrade() else {
            return;
        };
        let cur = *active_c.borrow();
        let prev_cat = *last_cat_c.borrow();
        let saved_scroll = if cur == prev_cat {
            right_sc_c.vadjustment().value()
        } else {
            0.0
        };
        *last_cat_c.borrow_mut() = cur;
        clear_box(&nav_c);
        clear_box(&content_c);

        let nav_pad = GtkBox::new(Orientation::Vertical, 4);
        nav_pad.set_margin_top(12);
        nav_pad.set_margin_bottom(12);
        nav_pad.set_margin_start(10);
        nav_pad.set_margin_end(10);

        let nav_items = [
            (
                SettingsCategory::Appearance,
                t("语言与外观", "Language & Appearance"),
                MiloIcon::ThemeToggle,
            ),
            (
                SettingsCategory::Execution,
                t("默认模型与权限", "Models & Permissions"),
                MiloIcon::Sparkle,
            ),
            (
                SettingsCategory::Hosts,
                t("连接手机与宿主机", "Mobile & Hosts"),
                MiloIcon::Devices,
            ),
            (
                SettingsCategory::Subscriptions,
                t("提供商与用量", "Providers & Usage"),
                MiloIcon::Usage,
            ),
            (
                SettingsCategory::ProjectManagement,
                t("项目与 Worktree", "Projects & Worktree"),
                MiloIcon::Folder,
            ),
            (
                SettingsCategory::About,
                t("关于 Milo", "About Milo"),
                MiloIcon::Code,
            ),
        ];

        for (cat, label, ic) in nav_items {
            let b = Button::new();
            b.add_css_class("milo-sidebar-row");
            if cur == cat {
                b.add_css_class("active");
            }
            let r = GtkBox::new(Orientation::Horizontal, 9);
            r.set_valign(Align::Center);
            r.append(&icon_widget(ic, 16, None, 1.85));
            let l = Label::new(Some(label));
            l.set_xalign(0.0);
            r.append(&l);
            b.set_child(Some(&r));
            let ac = active_c.clone();
            let rf = render_ref.clone();
            b.connect_clicked(move |_| {
                *ac.borrow_mut() = cat;
                if let Some(f) = rf.borrow().as_ref() {
                    f();
                }
            });
            nav_pad.append(&b);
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

        match cur {
            SettingsCategory::Appearance => {
                build_appearance_settings(&ctrl_c, &content_c, &win_up, trigger)
            }
            SettingsCategory::Execution => build_execution_settings(&ctrl_c, &content_c, trigger),
            SettingsCategory::Hosts => {
                build_hosts_settings(&ctrl_c, &content_c, &win_up, &auto_offer_c, trigger)
            }
            SettingsCategory::Subscriptions => {
                build_subscriptions_settings(&ctrl_c, &content_c, &subs_ui_c, trigger)
            }
            SettingsCategory::ProjectManagement => {
                build_project_settings(&ctrl_c, &content_c, trigger)
            }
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

    // Live-refresh Settings modal on daemon deltas/snapshots (skip while editing text input!)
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
    // Break Rc self-cycle & unregister refresh hook cleanly on close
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

fn build_appearance_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    win: &Window,
    refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some(t("语言与外观", "Language & Appearance")));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    box_el.append(&h);

    let (app_lang, mode, preset, custom_hex, scale) = {
        let st = ctrl.state.borrow();
        (
            st.prefs.app_language,
            st.prefs.theme_mode,
            st.prefs.theme_color_preset,
            st.prefs.custom_theme_color_hex.clone(),
            st.prefs.chat_font_scale,
        )
    };

    // Language card
    let lang_card = GtkBox::new(Orientation::Vertical, 10);
    lang_card.add_css_class("milo-card-flat");
    let l_lang = Label::new(Some(t("界面语言", "Language")));
    l_lang.add_css_class("milo-title");
    l_lang.set_xalign(0.0);
    lang_card.append(&l_lang);

    let lang_row = GtkBox::new(Orientation::Horizontal, 8);
    for &lang in AppLanguage::ALL {
        let b = Button::with_label(lang.label());
        b.add_css_class("milo-pill-btn");
        if app_lang == lang {
            b.add_css_class("active");
        }
        let c = ctrl.clone();
        let w = win.downgrade();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            c.set_app_language(lang);
            if let Some(win_up) = w.upgrade() {
                win_up.set_title(Some(t("设置", "Settings")));
            }
            rm();
        });
        lang_row.append(&b);
    }
    lang_card.append(&lang_row);

    box_el.append(&lang_card);

    // Theme mode
    let card1 = GtkBox::new(Orientation::Vertical, 10);
    card1.add_css_class("milo-card-flat");
    let l1 = Label::new(Some(t("外观模式", "Appearance")));
    l1.add_css_class("milo-title");
    l1.set_xalign(0.0);
    card1.append(&l1);

    let mode_row = GtkBox::new(Orientation::Horizontal, 8);
    for (m, lbl) in [
        (ThemeMode::SYSTEM, t("跟随系统", "System")),
        (ThemeMode::LIGHT, t("浅色", "Light")),
        (ThemeMode::DARK, t("深色", "Dark")),
    ] {
        let b = Button::with_label(lbl);
        b.add_css_class("milo-pill-btn");
        if mode == m {
            b.add_css_class("active");
        }
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            c.set_theme_mode(m);
            rm();
        });
        mode_row.append(&b);
    }
    card1.append(&mode_row);

    let is_dark_now = ctrl.state.borrow().effective_dark();

    // Theme color presets
    let l2 = Label::new(Some(t("主题色预设", "Accent Color Preset")));
    l2.add_css_class("milo-title");
    l2.set_xalign(0.0);
    l2.set_margin_top(6);
    card1.append(&l2);

    let preset_flow = gtk4::FlowBox::new();
    preset_flow.set_max_children_per_line(4);
    preset_flow.set_selection_mode(gtk4::SelectionMode::None);
    preset_flow.set_row_spacing(6);
    preset_flow.set_column_spacing(6);
    for &p in ThemeColorPreset::ALL {
        let b = Button::new();
        b.add_css_class("milo-pill-btn");
        b.set_valign(Align::Center);
        if preset == p {
            b.add_css_class("active");
        }
        let inner = GtkBox::new(Orientation::Horizontal, 6);
        inner.set_valign(Align::Center);
        let swatch_hex = p.swatch_hex(is_dark_now, &custom_hex);
        let dot = DrawingArea::new();
        dot.set_content_width(11);
        dot.set_content_height(11);
        dot.set_valign(Align::Center);
        dot.set_halign(Align::Center);
        let dot_hex = swatch_hex.clone();
        let dot_border = if is_dark_now {
            (1.0, 1.0, 1.0, 0.14)
        } else {
            (0.0, 0.0, 0.0, 0.11)
        };
        dot.set_draw_func(move |_w, cr, width, height| {
            let side = (width.min(height) as f64).max(1.0);
            let cx = width as f64 * 0.5;
            let cy = height as f64 * 0.5;
            let r = side * 0.5 - 0.75;
            let (rr, gg, bb, aa) = parse_hex_rgba_f64(&dot_hex);
            cr.set_source_rgba(rr, gg, bb, aa);
            cr.arc(cx, cy, r, 0.0, std::f64::consts::TAU);
            let _ = cr.fill_preserve();
            cr.set_source_rgba(dot_border.0, dot_border.1, dot_border.2, dot_border.3);
            cr.set_line_width(0.9);
            let _ = cr.stroke();
        });
        inner.append(&dot);
        inner.append(&Label::new(Some(p.label())));
        b.set_child(Some(&inner));
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            {
                let mut st = c.state.borrow_mut();
                st.prefs.theme_color_preset = p;
                st.save_prefs();
            }
            c.apply_theme_css();
            c.refresh_all();
            rm();
        });
        preset_flow.insert(&b, -1);
    }
    card1.append(&preset_flow);

    if preset == ThemeColorPreset::CUSTOM {
        let row = GtkBox::new(Orientation::Horizontal, 6);
        row.set_valign(Align::Center);
        let hex_e = Entry::new();
        hex_e.add_css_class("milo-entry");
        hex_e.set_text(&custom_hex);
        hex_e.set_placeholder_text(Some("#2563EB"));
        let apply = Button::with_label(t("应用色值", "Apply Color"));
        apply.add_css_class("milo-primary-btn");
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        let hex_c = hex_e.clone();
        apply.connect_clicked(move |_| {
            let val = hex_c.text().trim().to_string();
            if is_valid_hex_color(&val) {
                {
                    let mut st = c.state.borrow_mut();
                    st.prefs.custom_theme_color_hex = val;
                    st.save_prefs();
                }
                c.apply_theme_css();
                c.refresh_all();
                rm();
            } else {
                c.show_toast(t(
                    "请输入合法 7 位十六进制色值（如 #2563EB）",
                    "Enter a valid 7-character hex color (e.g. #2563EB)",
                ));
            }
        });
        row.append(&hex_e);
        row.append(&apply);
        card1.append(&row);
    }

    // Chat Font Scale
    let l3 = Label::new(Some(t("对话字号", "Chat Font Size")));
    l3.add_css_class("milo-title");
    l3.set_xalign(0.0);
    l3.set_margin_top(6);
    card1.append(&l3);

    let sc_row = GtkBox::new(Orientation::Horizontal, 8);
    for s in [
        ChatFontScale::COMPACT,
        ChatFontScale::STANDARD,
        ChatFontScale::LARGE,
    ] {
        let b = Button::with_label(s.label());
        b.add_css_class("milo-pill-btn");
        if scale == s {
            b.add_css_class("active");
        }
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            {
                let mut st = c.state.borrow_mut();
                st.prefs.chat_font_scale = s;
                st.save_prefs();
            }
            c.apply_theme_css();
            rm();
        });
        sc_row.append(&b);
    }
    card1.append(&sc_row);
    box_el.append(&card1);

    // Desktop Notification preferences
    let (n_approval, n_complete) = {
        let st = ctrl.state.borrow();
        (st.prefs.notify_on_approval, st.prefs.notify_on_complete)
    };
    let notif_card = GtkBox::new(Orientation::Vertical, 10);
    notif_card.add_css_class("milo-card-flat");
    let ln = Label::new(Some(t("桌面通知", "Desktop Notifications")));
    ln.add_css_class("milo-title");
    ln.set_xalign(0.0);
    notif_card.append(&ln);

    for (label_txt, cur_val, is_approval) in [
        (
            t("需要审批权限或确认时推送通知", "Notify when approval is required"),
            n_approval,
            true,
        ),
        (
            t("任务完成与助手主动消息通知", "Notify on task completion & proactive alerts"),
            n_complete,
            false,
        ),
    ] {
        let nr = GtkBox::new(Orientation::Horizontal, 8);
        nr.set_valign(Align::Center);
        let nl = Label::new(Some(label_txt));
        nl.add_css_class("milo-secondary");
        nl.set_xalign(0.0);
        nl.set_hexpand(true);
        let sw = Switch::new();
        sw.set_active(cur_val);
        sw.set_valign(Align::Center);
        let c = ctrl.clone();
        sw.connect_state_set(move |_, active| {
            let mut st = c.state.borrow_mut();
            if is_approval {
                st.prefs.notify_on_approval = active;
            } else {
                st.prefs.notify_on_complete = active;
            }
            st.save_prefs();
            glib::Propagation::Proceed
        });
        nr.append(&nl);
        nr.append(&sw);
        notif_card.append(&nr);
    }
    box_el.append(&notif_card);
}

fn build_execution_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some(t(
        "默认模型与执行权限",
        "Default Model & Permissions",
    )));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    box_el.append(&h);

    let (settings, catalog) = {
        let st = ctrl.state.borrow();
        (st.settings.clone(), st.model_catalog.clone())
    };

    let card = GtkBox::new(Orientation::Vertical, 12);
    card.add_css_class("milo-card-flat");

    let l_perm = Label::new(Some(t(
        "新建对话默认权限模式",
        "Default Permission for New Chats",
    )));
    l_perm.add_css_class("milo-title");
    l_perm.set_xalign(0.0);
    card.append(&l_perm);

    let p_row = GtkBox::new(Orientation::Horizontal, 6);
    for code in ["READ_ONLY", "APPROVAL", "AUTO_EDIT", "FULL_ACCESS"] {
        let (lbl, hint) = permission_label(code);
        let b = Button::with_label(lbl);
        b.add_css_class("milo-pill-btn");
        b.set_tooltip_text(Some(hint));
        if settings.default_model_permission.eq_ignore_ascii_case(code) {
            b.add_css_class("active");
        }
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            mutate_live_settings(&c, |s| s.default_model_permission = code.into());
            rm();
        });
        p_row.append(&b);
    }
    card.append(&p_row);

    let l_mid = Label::new(Some(t(
        "生成中再次发送消息的行为",
        "Sending While Generating",
    )));
    l_mid.add_css_class("milo-title");
    l_mid.set_xalign(0.0);
    card.append(&l_mid);

    let m_row = GtkBox::new(Orientation::Horizontal, 6);
    for (code, lbl) in [
        ("QUEUE", t("加入队列", "Queue")),
        ("STEER", t("实时引导", "Steer")),
    ] {
        let b = Button::with_label(lbl);
        b.add_css_class("milo-pill-btn");
        if settings.mid_turn_send_mode.eq_ignore_ascii_case(code)
            || (settings.mid_turn_send_mode.is_empty() && code == "QUEUE")
        {
            b.add_css_class("active");
        }
        let c = ctrl.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            mutate_live_settings(&c, |s| s.mid_turn_send_mode = code.into());
            rm();
        });
        m_row.append(&b);
    }
    card.append(&m_row);

    let l_mod = Label::new(Some(t("默认主力模型", "Default Primary Model")));
    l_mod.add_css_class("milo-title");
    l_mod.set_xalign(0.0);
    card.append(&l_mod);

    let model_list = GtkBox::new(Orientation::Vertical, 4);
    for m in &catalog {
        let b = Button::new();
        b.add_css_class("milo-sidebar-row");
        if settings.default_model_name == m.name && settings.default_provider_name == m.provider {
            b.add_css_class("active");
        }
        let r = GtkBox::new(Orientation::Horizontal, 8);
        r.set_valign(Align::Center);
        r.append(&provider_icon_widget(&m.provider, 15));
        let ctx_str = format_token_count(m.context_window_tokens);
        let ctx_part = if ctx_str.is_empty() {
            String::new()
        } else {
            format!(" · {ctx_str}")
        };
        let lbl = Label::new(Some(&if m.tag.trim().is_empty() {
            format!("{} · {}{}", m.name, m.provider, ctx_part)
        } else {
            format!("{} · {} ({}){}", m.name, m.provider, localize_dynamic(&m.tag), ctx_part)
        }));
        lbl.set_xalign(0.0);
        lbl.set_hexpand(true);
        lbl.set_ellipsize(pango::EllipsizeMode::End);
        r.append(&lbl);
        b.set_child(Some(&r));
        let c = ctrl.clone();
        let prov = m.provider.clone();
        let name = m.name.clone();
        let eff = m.default_effort.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            mutate_live_settings(&c, |s| {
                s.default_provider_name = prov.clone();
                s.default_model_name = name.clone();
                if !eff.is_empty() {
                    s.default_reasoning_effort = eff.clone();
                }
            });
            c.show_toast(&format!(
                "{}{name}",
                t("已设置默认模型：", "Default model set: ")
            ));
            rm();
        });
        model_list.append(&b);
    }
    let model_sc = ScrolledWindow::new();
    model_sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    model_sc.set_max_content_height(280);
    model_sc.set_propagate_natural_height(true);
    model_sc.set_child(Some(&model_list));
    card.append(&model_sc);

    box_el.append(&card);
}

fn build_hosts_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    _win: &Window,
    auto_offer_requested: &Rc<Cell<bool>>,
    refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some(t(
        "连接手机与多机协同",
        "Mobile Pairing & Multi-Host",
    )));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    box_el.append(&h);

    let (hi, current_ws, safety, connected) = {
        let st = ctrl.state.borrow();
        (
            st.host_info.clone(),
            st.prefs.daemon_ws_url.clone(),
            st.safety_code.clone(),
            st.connected,
        )
    };

    // 1. Mobile Pairing QR Card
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
    let t_lbl = Label::new(Some(t("扫码配对", "QR Pairing")));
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
    let copy_uri = Button::with_label(t("复制配对链接", "Copy Pairing Link"));
    copy_uri.add_css_class("milo-primary-btn");
    let c1 = ctrl.clone();
    let u1 = offer_uri.clone();
    copy_uri.connect_clicked(move |_| {
        if !u1.is_empty() {
            c1.copy_to_clipboard(
                &u1,
                t("已复制加密配对链接", "Encrypted pairing link copied"),
            );
        }
    });

    let rotate_btn = Button::with_label(t("刷新二维码", "Refresh QR"));
    rotate_btn.add_css_class("milo-pill-btn");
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
                    c3.show_toast(t(
                        "已轮换配对令牌并作废旧二维码",
                        "Pairing token rotated; previous QR code invalidated",
                    ));
                    rm3();
                }
                Ok(Err(e)) => c3.show_toast(&e),
                Err(_) => {}
            }
        });
    });

    btn_row.append(&copy_uri);
    btn_row.append(&rotate_btn);
    info_col.append(&btn_row);

    // Require Device Approval Switch
    let ap_row = GtkBox::new(Orientation::Horizontal, 8);
    ap_row.set_valign(Align::Center);
    let ap_lbl = Label::new(Some(t(
        "新设备需本机确认",
        "Require local confirmation for new devices",
    )));
    ap_lbl.add_css_class("milo-secondary");
    ap_lbl.set_xalign(0.0);
    ap_lbl.set_hexpand(true);
    let ap_sw = Switch::new();
    ap_sw.set_active(hi.require_device_approval);
    ap_sw.set_valign(Align::Center);
    let c_ap = ctrl.clone();
    ap_sw.connect_state_set(move |_, active| {
        c_ap.daemon
            .fire_rpc("device.setApprovalPolicy", json!({ "require": active }));
        glib::Propagation::Proceed
    });
    ap_row.append(&ap_lbl);
    ap_row.append(&ap_sw);
    info_col.append(&ap_row);

    qr_card.append(&info_col);
    box_el.append(&qr_card);

    // 2. Paired & Pending Devices List
    let dev_card = GtkBox::new(Orientation::Vertical, 8);
    dev_card.add_css_class("milo-card-flat");
    let dt = Label::new(Some(&if is_english() {
        format!("Paired / Pending Devices ({})", hi.paired_devices.len())
    } else {
        format!("已配对 / 待审批设备（{}）", hi.paired_devices.len())
    }));
    dt.add_css_class("milo-title");
    dt.set_xalign(0.0);
    dev_card.append(&dt);

    if hi.paired_devices.is_empty() {
        let em = Label::new(Some(t("尚无外部配对设备", "No external paired devices yet")));
        em.add_css_class("milo-muted");
        em.set_xalign(0.0);
        dev_card.append(&em);
    } else {
        for d in &hi.paired_devices {
            let row = GtkBox::new(Orientation::Horizontal, 8);
            row.set_valign(Align::Center);
            let col = GtkBox::new(Orientation::Vertical, 1);
            col.set_hexpand(true);
            let nl = Label::new(Some(&format!("{} ({})", d.device_name, d.status)));
            nl.set_xalign(0.0);
            let sub = Label::new(Some(&format!(
                "{} · {}{}",
                d.remote_addr.as_deref().unwrap_or("—"),
                t("指纹 ", "Fingerprint "),
                d.safety_fingerprint.as_deref().unwrap_or("—")
            )));
            sub.add_css_class("milo-muted");
            sub.set_xalign(0.0);
            col.append(&nl);
            col.append(&sub);
            row.append(&col);

            if d.status.eq_ignore_ascii_case("PENDING") {
                let ok_b = Button::with_label(t("允许", "Allow"));
                ok_b.add_css_class("milo-primary-btn");
                let ca = ctrl.clone();
                let did = d.device_id.clone();
                ok_b.connect_clicked(move |_| {
                    ca.daemon
                        .fire_rpc("device.approve", json!({ "deviceIdOrCode": did }));
                });
                row.append(&ok_b);
            }
            if !d.status.eq_ignore_ascii_case("REVOKED") {
                let rv_b = Button::with_label(t("撤销", "Revoke"));
                rv_b.add_css_class("milo-chip-btn");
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
                        // REVIEW_FIXES.md: revoking a device invalidates the old offerToken immediately,
                        // so pull the freshly rotated QR offer right away.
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
            }
            dev_card.append(&row);
        }
    }
    box_el.append(&dev_card);

    // 3. Tunnel & Remote Host Connection
    let net_card = GtkBox::new(Orientation::Vertical, 8);
    net_card.add_css_class("milo-card-flat");
    let nt = Label::new(Some(t(
        "公网隧道与远程宿主机切换",
        "Public Tunnel & Remote Host",
    )));
    nt.add_css_class("milo-title");
    nt.set_xalign(0.0);
    net_card.append(&nt);

    let tun_row = GtkBox::new(Orientation::Horizontal, 8);
    tun_row.set_valign(Align::Center);
    let tun_state = hi
        .tunnel_status
        .as_deref()
        .map(localize_dynamic)
        .unwrap_or_else(|| t("未开启", "Disabled").to_string());
    let tun_lbl = Label::new(Some(&format!(
        "{}{} {}",
        t("Cloudflare 隧道：", "Cloudflare Tunnel: "),
        tun_state,
        hi.tunnel_url.as_deref().unwrap_or("")
    )));
    tun_lbl.add_css_class("milo-secondary");
    tun_lbl.set_xalign(0.0);
    tun_lbl.set_hexpand(true);
    tun_lbl.set_ellipsize(pango::EllipsizeMode::End);
    tun_row.append(&tun_lbl);

    let start_tun = Button::with_label(t("启动隧道", "Start Tunnel"));
    start_tun.add_css_class("milo-pill-btn");
    let c_ts = ctrl.clone();
    start_tun.connect_clicked(move |_| {
        c_ts.daemon.fire_rpc("tunnel.start", json!({}));
        c_ts.show_toast(t(
            "正在启动 Cloudflare Quick Tunnel…",
            "Starting Cloudflare Quick Tunnel…",
        ));
    });
    let stop_tun = Button::with_label(t("停止", "Stop"));
    stop_tun.add_css_class("milo-chip-btn");
    let c_tp = ctrl.clone();
    stop_tun.connect_clicked(move |_| {
        c_tp.daemon.fire_rpc("tunnel.stop", json!({}));
        c_tp.show_toast(t("已停止隧道", "Tunnel stopped"));
    });
    tun_row.append(&start_tun);
    tun_row.append(&stop_tun);
    net_card.append(&tun_row);

    let cur_lbl = Label::new(Some(&format!(
        "{}{current_ws}{}",
        t("当前连接端点：", "Current Endpoint: "),
        safety
            .as_deref()
            .map(|s| format!(" · {}{s}", t("安全指纹 ", "Safety Code ")))
            .unwrap_or_default()
    )));
    cur_lbl.add_css_class("milo-mono");
    cur_lbl.add_css_class("milo-muted");
    cur_lbl.set_xalign(0.0);
    cur_lbl.set_ellipsize(pango::EllipsizeMode::Middle);
    net_card.append(&cur_lbl);

    let remote_row = GtkBox::new(Orientation::Horizontal, 6);
    remote_row.set_valign(Align::Center);
    let remote_e = Entry::new();
    remote_e.add_css_class("milo-entry");
    remote_e.set_placeholder_text(Some(t(
        "粘贴 milo://pair#offer=... 或远程 Tailscale 地址",
        "Paste milo://pair#offer=... or remote Tailscale address",
    )));
    remote_e.set_hexpand(true);

    let conn_btn = Button::with_label(t("配对连接", "Pair & Connect"));
    conn_btn.add_css_class("milo-primary-btn");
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
                    if let Some(tok) = ex.device_token {
                        if !tok.is_empty() {
                            {
                                let mut st = c2.state.borrow_mut();
                                st.prefs.daemon_ws_url = ws_url.clone();
                                st.prefs.remote_device_token = Some(tok.clone());
                                st.prefs.remote_host_pub_key = pinned_pk.clone();
                                st.prefs.remote_host_name = ex.host_name.clone();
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
                            ex.error
                                .unwrap_or_else(|| t("被拒绝", "Rejected").into())
                        ));
                    }
                }
                Ok(Err(e)) => c2.show_toast(&e),
                Err(_) => {}
            }
        });
    });

    let local_btn = Button::with_label(t("切回本机", "Local Host"));
    local_btn.add_css_class("milo-pill-btn");
    let c_loc = ctrl.clone();
    let rm_loc = refresh_modal.clone();
    local_btn.connect_clicked(move |_| {
        {
            let mut st = c_loc.state.borrow_mut();
            st.prefs.daemon_ws_url = "ws://127.0.0.1:8787/ws".into();
            st.prefs.remote_device_token = None;
            st.prefs.remote_host_pub_key = None;
            st.prefs.remote_host_name = None;
            st.save_prefs();
        }
        c_loc.daemon.reconnect(ConnectionConfig::default());
        c_loc.show_toast(t(
            "已切换回本机守护进程",
            "Switched back to local daemon",
        ));
        rm_loc();
    });

    remote_row.append(&remote_e);
    remote_row.append(&conn_btn);
    remote_row.append(&local_btn);
    net_card.append(&remote_row);
    box_el.append(&net_card);
}

fn build_subscriptions_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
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
        let cfg = cfgs.get(prov_str);
        let is_account_cli = matches!(prov_str, "Claude" | "ChatGPT" | "Antigravity");
        let is_api_only = matches!(prov_str, "DeepSeek" | "Custom");

        let (
            is_expanded,
            cur_period,
            is_checking_upd,
            is_updating_cli,
            show_confirm_upd,
            is_auth_busy,
            is_editing_api,
            oc_expanded,
            oc_loading,
        ) = {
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
                st.editing_api_provider.as_deref() == Some(prov_str),
                st.opencode_config_expanded,
                st.opencode_config_loading,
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

        // Header Row: [Logo] [Name] [Tier] [Chevron]   ...   [Action Icon] [Switch]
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
            let auth = sub.authenticated;
            let rm_c = refresh_modal.clone();
            expand_btn.connect_clicked(move |_| {
                {
                    let mut st = ui_c.borrow_mut();
                    if st.expanded_provider.as_deref() == Some(pname.as_str()) {
                        st.expanded_provider = None;
                        st.pending_confirm_update = None;
                        st.editing_api_provider = None;
                        st.opencode_config_expanded = false;
                    } else {
                        st.expanded_provider = Some(pname.clone());
                        st.pending_confirm_update = None;
                        st.opencode_config_expanded = false;
                        st.editing_api_provider =
                            if !auth && matches!(pname.as_str(), "DeepSeek" | "Custom") {
                                Some(pname.clone())
                            } else {
                                None
                            };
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
            let ui_c = ui_state.clone();
            let pname = prov.clone();
            let auth = sub.authenticated;
            let rm_c = refresh_modal.clone();
            act_btn.connect_clicked(move |_| {
                {
                    let mut st = ui_c.borrow_mut();
                    if !auth && matches!(pname.as_str(), "DeepSeek" | "Custom") {
                        st.expanded_provider = Some(pname.clone());
                        st.editing_api_provider = Some(pname.clone());
                    } else if st.expanded_provider.as_deref() == Some(pname.as_str()) {
                        st.expanded_provider = None;
                        st.pending_confirm_update = None;
                        st.editing_api_provider = None;
                        st.opencode_config_expanded = false;
                    } else {
                        st.expanded_provider = Some(pname.clone());
                        st.pending_confirm_update = None;
                        st.editing_api_provider = None;
                        st.opencode_config_expanded = false;
                    }
                }
                rm_c();
            });
        }
        top.append(&act_btn);

        let en_sw = Switch::new();
        en_sw.set_active(sub.is_enabled);
        en_sw.set_valign(Align::Center);
        en_sw.set_tooltip_text(Some(t("启用或停用此模型通道", "Enable or disable this provider")));
        {
            let c_en = ctrl.clone();
            let ui_en = ui_state.clone();
            let pname_en = prov.clone();
            let auth_en = sub.authenticated;
            let rm_en = refresh_modal.clone();
            en_sw.connect_state_set(move |sw, active| {
                if active && !auth_en {
                    sw.set_active(false);
                    c_en.show_toast(t(
                        "请先完成登录或配置 API 密钥",
                        "Sign in or configure API key first",
                    ));
                    {
                        let mut st = ui_en.borrow_mut();
                        st.expanded_provider = Some(pname_en.clone());
                        if matches!(pname_en.as_str(), "DeepSeek" | "Custom") {
                            st.editing_api_provider = Some(pname_en.clone());
                        }
                    }
                    rm_en();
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

        // Usage / Status Strip directly below header
        let usage_wrap = GtkBox::new(Orientation::Vertical, 6);
        if sub.authenticated && !sub.is_enabled {
            usage_wrap.set_opacity(0.48);
        }
        if sub.authenticated && sub.has_quota_window {
            if !sub.quota_windows.is_empty() {
                for win in &sub.quota_windows {
                    let w_label = compact_window_label(&win.id, &win.label);
                    let w_reset = compact_reset_countdown(&win.reset_label);
                    usage_wrap.append(&crate::ui::rail::build_quota_window_bar(
                        &w_label,
                        &w_reset,
                        win.remaining_percent,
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
                let ui_c = ui_state.clone();
                let pname = prov.clone();
                let rm_c = refresh_modal.clone();
                empty_btn.connect_clicked(move |_| {
                    {
                        let mut st = ui_c.borrow_mut();
                        st.expanded_provider = Some(pname.clone());
                        if matches!(pname.as_str(), "DeepSeek" | "Custom") {
                            st.editing_api_provider = Some(pname.clone());
                        }
                    }
                    rm_c();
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

            let append_api_editor = |parent: &GtkBox| {
                let ed = GtkBox::new(Orientation::Vertical, 6);
                ed.set_margin_top(4);
                let key_e = PasswordEntry::new();
                key_e.add_css_class("milo-entry");
                key_e.set_show_peek_icon(true);
                key_e.set_placeholder_text(Some(if cfg.map(|c| c.has_api_key).unwrap_or(false) {
                    t("已保存 API Key（留空保持不变）", "API Key saved (leave blank to keep)")
                } else {
                    t("输入 API Key", "Enter API Key")
                }));
                if prov_str != "Ollama" {
                    ed.append(&key_e);
                }
                let base_e = Entry::new();
                base_e.add_css_class("milo-entry");
                base_e.set_placeholder_text(Some(if prov_str == "Ollama" {
                    "http://127.0.0.1:11434"
                } else {
                    t("Base URL（可选）", "Base URL (optional)")
                }));
                if let Some(u) = cfg.and_then(|c| c.base_url.as_deref()) {
                    base_e.set_text(u);
                }
                ed.append(&base_e);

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
                if matches!(prov_str, "Custom" | "Ollama") {
                    ed.append(&models_e);
                }

                let act = GtkBox::new(Orientation::Horizontal, 8);
                act.set_halign(Align::End);
                if cfg.map(|c| c.has_api_key).unwrap_or(false) && is_account_cli {
                    let clr = Button::with_label(t("清除密钥", "Clear Key"));
                    clr.add_css_class("milo-chip-btn");
                    let c_clr = ctrl.clone();
                    let pn_clr = prov.clone();
                    let rm_clr = refresh_modal.clone();
                    clr.connect_clicked(move |_| {
                        let rx = c_clr.daemon.call_rpc_future(
                            "provider.configure",
                            json!({ "provider": pn_clr, "clearApiKey": true }),
                            10,
                        );
                        let c2 = c_clr.clone();
                        let rm2 = rm_clr.clone();
                        glib::MainContext::default().spawn_local(async move {
                            match rx.await {
                                Ok(Ok(_)) => {
                                    c2.show_toast(t("已清除 API 密钥", "Cleared API key"));
                                    rm2();
                                }
                                Ok(Err(e)) => c2.show_toast(&e),
                                Err(_) => {}
                            }
                        });
                    });
                    act.append(&clr);
                }
                let save = Button::with_label(t("保存", "Save"));
                save.add_css_class("milo-pill-btn");
                {
                    let c_s = ctrl.clone();
                    let ui_s = ui_state.clone();
                    let pn_s = prov.clone();
                    let ke = key_e.clone();
                    let be = base_e.clone();
                    let me = models_e.clone();
                    let rm_s = refresh_modal.clone();
                    save.connect_clicked(move |_| {
                        let api_key = ke.text().trim().to_string();
                        let base_url = be.text().trim().to_string();
                        let custom_models: Vec<String> = me
                            .text()
                            .split(',')
                            .map(|s| s.trim().to_string())
                            .filter(|s| !s.is_empty())
                            .collect();
                        let mut body = json!({
                            "provider": pn_s,
                            "baseUrl": base_url,
                            "defaultModel": custom_models.first().cloned().unwrap_or_default(),
                            "customModels": custom_models,
                            "enabled": true,
                        });
                        if !api_key.is_empty() {
                            body["apiKey"] = json!(api_key);
                        }
                        let rx = c_s.daemon.call_rpc_future("provider.configure", body, 12);
                        let c2 = c_s.clone();
                        let ui2 = ui_s.clone();
                        let rm2 = rm_s.clone();
                        glib::MainContext::default().spawn_local(async move {
                            match rx.await {
                                Ok(Ok(_)) => {
                                    ui2.borrow_mut().editing_api_provider = None;
                                    c2.show_toast(t("已保存配置", "Saved configuration"));
                                    rm2();
                                }
                                Ok(Err(e)) => c2.show_toast(&e),
                                Err(_) => {}
                            }
                        });
                    });
                }
                act.append(&save);
                ed.append(&act);
                parent.append(&ed);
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
                            if st.pending_confirm_update.as_deref() == Some(pn_u.as_str()) {
                                st.pending_confirm_update = None;
                            } else {
                                st.pending_confirm_update = Some(pn_u.clone());
                            }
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
                            let res = rx.await;
                            ui2.borrow_mut().checking_update.remove(&pn2);
                            if let Ok(Err(e)) = res {
                                c2.show_toast(&e);
                            }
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

                    let ok_b = Button::with_label(t("更新 CLI", "Update CLI"));
                    ok_b.add_css_class("milo-pill-btn");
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
                {
                    let c_a = ctrl.clone();
                    let ui_a = ui_state.clone();
                    let pn_a = prov.clone();
                    let rm_a = refresh_modal.clone();
                    switch_btn.connect_clicked(move |_| {
                        ui_a.borrow_mut().auth_busy_provider = Some(pn_a.clone());
                        rm_a();
                        let rx = c_a.daemon.call_rpc_future(
                            "provider.authAction",
                            json!({ "provider": pn_a, "action": "switch" }),
                            12,
                        );
                        let c2 = c_a.clone();
                        let ui2 = ui_a.clone();
                        let rm2 = rm_a.clone();
                        glib::MainContext::default().spawn_local(async move {
                            match rx.await {
                                Ok(Ok(v)) => {
                                    if let Some(u) = v
                                        .get("authUrl")
                                        .and_then(|x| x.as_str())
                                        .filter(|s| !s.is_empty())
                                    {
                                        UriLauncher::new(u).launch(
                                            None::<&Window>,
                                            None::<&gtk4::gio::Cancellable>,
                                            |_| {},
                                        );
                                    }
                                    let msg = v
                                        .get("message")
                                        .and_then(|x| x.as_str())
                                        .filter(|s| !s.is_empty())
                                        .unwrap_or(t("已发起账户切换", "Started account switch"));
                                    c2.show_toast(msg);
                                }
                                Ok(Err(e)) => c2.show_toast(&e),
                                Err(_) => {}
                            }
                            ui2.borrow_mut().auth_busy_provider = None;
                            rm2();
                        });
                    });
                }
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
                {
                    let c_a = ctrl.clone();
                    let ui_a = ui_state.clone();
                    let pn_a = prov.clone();
                    let rm_a = refresh_modal.clone();
                    relogin_btn.connect_clicked(move |_| {
                        ui_a.borrow_mut().auth_busy_provider = Some(pn_a.clone());
                        rm_a();
                        let rx = c_a.daemon.call_rpc_future(
                            "provider.authAction",
                            json!({ "provider": pn_a, "action": "relogin" }),
                            12,
                        );
                        let c2 = c_a.clone();
                        let ui2 = ui_a.clone();
                        let rm2 = rm_a.clone();
                        glib::MainContext::default().spawn_local(async move {
                            match rx.await {
                                Ok(Ok(v)) => {
                                    if let Some(u) = v
                                        .get("authUrl")
                                        .and_then(|x| x.as_str())
                                        .filter(|s| !s.is_empty())
                                    {
                                        UriLauncher::new(u).launch(
                                            None::<&Window>,
                                            None::<&gtk4::gio::Cancellable>,
                                            |_| {},
                                        );
                                    }
                                    let msg = v
                                        .get("message")
                                        .and_then(|x| x.as_str())
                                        .filter(|s| !s.is_empty())
                                        .unwrap_or(t("已发起重新登录", "Started sign in"));
                                    c2.show_toast(msg);
                                }
                                Ok(Err(e)) => c2.show_toast(&e),
                                Err(_) => {}
                            }
                            ui2.borrow_mut().auth_busy_provider = None;
                            rm2();
                        });
                    });
                }
                drawer.append(&relogin_btn);

                let api_toggle = make_action_row(
                    if is_editing_api {
                        t("收起 API 密钥配置", "Hide API Key Settings")
                    } else if sub.has_api_key {
                        t("API 密钥（已配置）", "API Key (Configured)")
                    } else {
                        t("配置 API 密钥", "Configure API Key")
                    },
                    if is_editing_api {
                        MiloIcon::ChevronUp
                    } else {
                        MiloIcon::ChevronRight
                    },
                    false,
                );
                {
                    let ui_c = ui_state.clone();
                    let pn_c = prov.clone();
                    let rm_c = refresh_modal.clone();
                    api_toggle.connect_clicked(move |_| {
                        {
                            let mut st = ui_c.borrow_mut();
                            st.editing_api_provider =
                                if st.editing_api_provider.as_deref() == Some(pn_c.as_str()) {
                                    None
                                } else {
                                    Some(pn_c.clone())
                                };
                        }
                        rm_c();
                    });
                }
                drawer.append(&api_toggle);
                if is_editing_api {
                    append_api_editor(&drawer);
                }
                append_cli_footer(&drawer);
            } else if prov_str == "OpenCode" {
                let mc_btn = make_action_row(
                    t("模型配置", "Model Configuration"),
                    if oc_expanded {
                        MiloIcon::ChevronUp
                    } else {
                        MiloIcon::ChevronRight
                    },
                    false,
                );
                {
                    let c_oc = ctrl.clone();
                    let ui_oc = ui_state.clone();
                    let rm_oc = refresh_modal.clone();
                    mc_btn.connect_clicked(move |_| {
                        let will_open = !ui_oc.borrow().opencode_config_expanded;
                        {
                            let mut st = ui_oc.borrow_mut();
                            st.opencode_config_expanded = will_open;
                            if will_open {
                                st.opencode_config_loading = true;
                            }
                        }
                        rm_oc();
                        if will_open {
                            let rx = c_oc
                                .daemon
                                .call_rpc_future("provider.opencodeConfig.get", json!({}), 8);
                            let ui2 = ui_oc.clone();
                            let rm2 = rm_oc.clone();
                            glib::MainContext::default().spawn_local(async move {
                                if let Ok(Ok(v)) = rx.await {
                                    let mut st = ui2.borrow_mut();
                                    st.opencode_model = v
                                        .get("model")
                                        .and_then(|x| x.as_str())
                                        .unwrap_or("")
                                        .to_string();
                                    st.opencode_small_model = v
                                        .get("smallModel")
                                        .and_then(|x| x.as_str())
                                        .unwrap_or("")
                                        .to_string();
                                    st.opencode_available_models = v
                                        .get("availableModels")
                                        .and_then(|x| x.as_array())
                                        .map(|arr| {
                                            arr.iter()
                                                .filter_map(|i| i.as_str().map(|s| s.to_string()))
                                                .collect()
                                        })
                                        .unwrap_or_default();
                                }
                                ui2.borrow_mut().opencode_config_loading = false;
                                rm2();
                            });
                        }
                    });
                }
                drawer.append(&mc_btn);

                if oc_expanded {
                    if oc_loading {
                        let ld = Label::new(Some(t(
                            "正在读取 OpenCode 配置…",
                            "Loading OpenCode config…",
                        )));
                        ld.add_css_class("milo-muted");
                        ld.set_xalign(0.0);
                        drawer.append(&ld);
                    } else {
                        let (cur_m, cur_sm, avail_models) = {
                            let st = ui_state.borrow();
                            let mut list = st.opencode_available_models.clone();
                            if list.is_empty() {
                                list = catalog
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
                            }
                            (st.opencode_model.clone(), st.opencode_small_model.clone(), list)
                        };
                        let m_e = Entry::new();
                        m_e.add_css_class("milo-entry");
                        m_e.set_placeholder_text(Some(t("主模型 (model)", "Primary model")));
                        m_e.set_text(&cur_m);
                        drawer.append(&m_e);

                        let sm_e = Entry::new();
                        sm_e.add_css_class("milo-entry");
                        sm_e.set_placeholder_text(Some(t(
                            "轻量模型 (small_model，可选)",
                            "Small model (optional)",
                        )));
                        sm_e.set_text(&cur_sm);
                        drawer.append(&sm_e);

                        if !avail_models.is_empty() {
                            let hint = Label::new(Some(&format!(
                                "{}: {}",
                                t("可用模型", "Available"),
                                avail_models.iter().take(4).cloned().collect::<Vec<_>>().join(", ")
                            )));
                            hint.add_css_class("milo-muted");
                            hint.set_xalign(0.0);
                            hint.set_wrap(true);
                            drawer.append(&hint);
                        }

                        let save_row = GtkBox::new(Orientation::Horizontal, 8);
                        save_row.set_halign(Align::End);
                        let save_oc = Button::with_label(t("保存配置", "Save"));
                        save_oc.add_css_class("milo-pill-btn");
                        {
                            let c_s = ctrl.clone();
                            let ui_s = ui_state.clone();
                            let me = m_e.clone();
                            let sme = sm_e.clone();
                            let rm_s = refresh_modal.clone();
                            save_oc.connect_clicked(move |_| {
                                let m = me.text().trim().to_string();
                                let sm = sme.text().trim().to_string();
                                let rx = c_s.daemon.call_rpc_future(
                                    "provider.opencodeConfig.set",
                                    json!({ "model": m, "smallModel": sm }),
                                    12,
                                );
                                let c2 = c_s.clone();
                                let ui2 = ui_s.clone();
                                let rm2 = rm_s.clone();
                                glib::MainContext::default().spawn_local(async move {
                                    match rx.await {
                                        Ok(Ok(_)) => {
                                            ui2.borrow_mut().opencode_config_expanded = false;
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
                        save_row.append(&save_oc);
                        drawer.append(&save_row);
                    }
                }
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
                    if is_editing_api {
                        t("收起端点配置", "Hide Endpoint Settings")
                    } else {
                        t("编辑端点与模型", "Edit Endpoint & Models")
                    },
                    if is_editing_api {
                        MiloIcon::ChevronUp
                    } else {
                        MiloIcon::ChevronRight
                    },
                    false,
                );
                {
                    let ui_c = ui_state.clone();
                    let pn_c = prov.clone();
                    let rm_c = refresh_modal.clone();
                    ed_btn.connect_clicked(move |_| {
                        {
                            let mut st = ui_c.borrow_mut();
                            st.editing_api_provider =
                                if st.editing_api_provider.as_deref() == Some(pn_c.as_str()) {
                                    None
                                } else {
                                    Some(pn_c.clone())
                                };
                        }
                        rm_c();
                    });
                }
                drawer.append(&ed_btn);
                if is_editing_api {
                    append_api_editor(&drawer);
                }
            } else {
                add_info_row(&drawer, t("认证方式", "Auth Method"), "API Key", None);
                if sub.authenticated {
                    if let Some(bal) = sub.balance_label.as_deref().filter(|s| !s.is_empty()) {
                        add_info_row(&drawer, t("账户余额", "Balance"), bal, None);
                    }
                    let ed_btn = make_action_row(
                        if is_editing_api {
                            t("收起密钥配置", "Hide Key Settings")
                        } else {
                            t("编辑密钥与端点", "Edit Key & Endpoint")
                        },
                        if is_editing_api {
                            MiloIcon::ChevronUp
                        } else {
                            MiloIcon::ChevronRight
                        },
                        false,
                    );
                    {
                        let ui_c = ui_state.clone();
                        let pn_c = prov.clone();
                        let rm_c = refresh_modal.clone();
                        ed_btn.connect_clicked(move |_| {
                            {
                                let mut st = ui_c.borrow_mut();
                                st.editing_api_provider =
                                    if st.editing_api_provider.as_deref() == Some(pn_c.as_str()) {
                                        None
                                    } else {
                                        Some(pn_c.clone())
                                    };
                            }
                            rm_c();
                        });
                    }
                    drawer.append(&ed_btn);
                    if is_editing_api {
                        append_api_editor(&drawer);
                    }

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
                                        {
                                            let mut st = ui2.borrow_mut();
                                            st.expanded_provider = None;
                                            st.editing_api_provider = None;
                                        }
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
                    append_api_editor(&drawer);
                }
            }

            block.append(&drawer);
        }

        list_col.append(&block);
    }

    if !subs.iter().any(|s| s.provider == "Custom") {
        let show_custom = ui_state.borrow().show_add_custom;
        if show_custom {
            let custom_box = GtkBox::new(Orientation::Vertical, 8);
            custom_box.add_css_class("milo-provider-drawer");
            let ct = Label::new(Some(t("自定义通道", "Custom Provider")));
            ct.add_css_class("milo-title");
            ct.set_xalign(0.0);
            custom_box.append(&ct);
            let ke = PasswordEntry::new();
            ke.add_css_class("milo-entry");
            ke.set_placeholder_text(Some("API Key"));
            custom_box.append(&ke);
            let be = Entry::new();
            be.add_css_class("milo-entry");
            be.set_placeholder_text(Some("Base URL (https://api.openai.com/v1)"));
            be.set_text("https://api.openai.com/v1");
            custom_box.append(&be);
            let me = Entry::new();
            me.add_css_class("milo-entry");
            me.set_placeholder_text(Some(t(
                "模型列表（逗号分隔，可选）",
                "Models (comma-separated, optional)",
            )));
            custom_box.append(&me);
            let row = GtkBox::new(Orientation::Horizontal, 8);
            row.set_halign(Align::End);
            let cancel = Button::with_label(t("取消", "Cancel"));
            cancel.add_css_class("milo-chip-btn");
            {
                let ui_c = ui_state.clone();
                let rm_c = refresh_modal.clone();
                cancel.connect_clicked(move |_| {
                    ui_c.borrow_mut().show_add_custom = false;
                    rm_c();
                });
            }
            row.append(&cancel);
            let save = Button::with_label(t("保存并连接", "Save & Connect"));
            save.add_css_class("milo-pill-btn");
            {
                let c_s = ctrl.clone();
                let ui_s = ui_state.clone();
                let rm_s = refresh_modal.clone();
                save.connect_clicked(move |_| {
                    let api_key = ke.text().trim().to_string();
                    let base_url = be.text().trim().to_string();
                    let models: Vec<String> = me
                        .text()
                        .split(',')
                        .map(|s| s.trim().to_string())
                        .filter(|s| !s.is_empty())
                        .collect();
                    let rx = c_s.daemon.call_rpc_future(
                        "provider.configure",
                        json!({
                            "provider": "Custom",
                            "apiKey": api_key,
                            "baseUrl": base_url,
                            "defaultModel": models.first().cloned().unwrap_or_default(),
                            "customModels": models,
                            "enabled": true,
                        }),
                        12,
                    );
                    let c2 = c_s.clone();
                    let ui2 = ui_s.clone();
                    let rm2 = rm_s.clone();
                    glib::MainContext::default().spawn_local(async move {
                        match rx.await {
                            Ok(Ok(_)) => {
                                ui2.borrow_mut().show_add_custom = false;
                                c2.show_toast(t("已添加自定义通道", "Added Custom provider"));
                                rm2();
                            }
                            Ok(Err(e)) => c2.show_toast(&e),
                            Err(_) => {}
                        }
                    });
                });
            }
            row.append(&save);
            custom_box.append(&row);
            list_col.append(&custom_box);
        } else {
            let add_btn = Button::new();
            add_btn.add_css_class("milo-provider-flat-btn");
            let r = GtkBox::new(Orientation::Horizontal, 6);
            r.set_valign(Align::Center);
            r.append(&icon_widget(MiloIcon::Plus, 14, None, 1.9));
            let l = Label::new(Some(t("添加通道", "Add Provider")));
            l.add_css_class("milo-muted");
            r.append(&l);
            add_btn.set_child(Some(&r));
            let ui_c = ui_state.clone();
            let rm_c = refresh_modal.clone();
            add_btn.connect_clicked(move |_| {
                ui_c.borrow_mut().show_add_custom = true;
                rm_c();
            });
            list_col.append(&add_btn);
        }
    }

    box_el.append(&list_col);
}

fn build_project_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    _refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some(t("项目与 Worktree", "Projects & Worktree")));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    box_el.append(&h);

    let settings = ctrl.state.borrow().settings.clone();
    let card = GtkBox::new(Orientation::Vertical, 10);
    card.add_css_class("milo-card-flat");

    let root_e = Entry::new();
    root_e.add_css_class("milo-entry");
    root_e.set_text(&settings.default_projects_root_path);
    let prefix_e = Entry::new();
    prefix_e.add_css_class("milo-entry");
    prefix_e.set_text(&settings.default_branch_prefix);

    let auto_git = Switch::new();
    auto_git.set_active(settings.auto_init_git_on_create);
    auto_git.set_valign(Align::Center);
    let auto_pull = Switch::new();
    auto_pull.set_active(settings.auto_pull_before_worktree);
    auto_pull.set_valign(Align::Center);

    let l_root = Label::new(Some(t("默认项目根目录", "Default Projects Directory")));
    l_root.set_xalign(0.0);
    card.append(&l_root);
    card.append(&root_e);
    let l_pref = Label::new(Some(t(
        "默认 Worktree 分支前缀",
        "Default Worktree Branch Prefix",
    )));
    l_pref.set_xalign(0.0);
    card.append(&l_pref);
    card.append(&prefix_e);

    let r1 = GtkBox::new(Orientation::Horizontal, 8);
    r1.set_valign(Align::Center);
    let l1 = Label::new(Some(t(
        "创建项目时自动初始化 Git 仓库",
        "Auto-initialize Git repository on project creation",
    )));
    l1.set_xalign(0.0);
    l1.set_hexpand(true);
    r1.append(&l1);
    r1.append(&auto_git);
    card.append(&r1);

    let r2 = GtkBox::new(Orientation::Horizontal, 8);
    r2.set_valign(Align::Center);
    let l2 = Label::new(Some(t(
        "创建 Worktree 前自动同步远端最新提交",
        "Auto-pull latest remote commits before creating worktree",
    )));
    l2.set_xalign(0.0);
    l2.set_hexpand(true);
    r2.append(&l2);
    r2.append(&auto_pull);
    card.append(&r2);

    let save = Button::with_label(t("保存", "Save"));
    save.add_css_class("milo-primary-btn");
    save.set_halign(Align::End);
    let c = ctrl.clone();
    save.connect_clicked(move |_| {
        let root_val = root_e.text().trim().to_string();
        let pref_val = prefix_e.text().trim().to_string();
        let ag_val = auto_git.is_active();
        let ap_val = auto_pull.is_active();
        mutate_live_settings(&c, |s_next| {
            s_next.default_projects_root_path = root_val;
            s_next.default_branch_prefix = pref_val;
            s_next.auto_init_git_on_create = ag_val;
            s_next.auto_pull_before_worktree = ap_val;
        });
        c.show_toast(t(
            "已保存项目与 Worktree 设置",
            "Project & Worktree settings saved",
        ));
    });
    card.append(&save);
    box_el.append(&card);
}

fn build_about_settings(ctrl: &Rc<AppController>, box_el: &GtkBox) {
    let (hi, connected, safety) = {
        let st = ctrl.state.borrow();
        (st.host_info.clone(), st.connected, st.safety_code.clone())
    };
    let card = GtkBox::new(Orientation::Vertical, 12);
    card.add_css_class("milo-card");
    card.set_halign(Align::Fill);

    let head = GtkBox::new(Orientation::Horizontal, 16);
    head.set_valign(Align::Center);
    head.append(&brand_emblem_widget(64, ctrl.palette().is_dark));
    let col = GtkBox::new(Orientation::Vertical, 3);
    col.set_valign(Align::Center);
    let t_lbl = Label::new(Some("Milo"));
    t_lbl.add_css_class("milo-title-lg");
    t_lbl.set_xalign(0.0);
    let v = Label::new(Some(&format!("v{}", env!("CARGO_PKG_VERSION"))));
    v.add_css_class("milo-secondary");
    v.set_xalign(0.0);
    col.append(&t_lbl);
    col.append(&v);
    head.append(&col);
    card.append(&head);

    let mut lines = vec![format!(
        "{}{}{}",
        t("守护进程：", "Daemon: "),
        if connected {
            t("已连接", "Connected")
        } else {
            t("离线", "Offline")
        },
        if hi.version.is_empty() {
            String::new()
        } else {
            format!(" (v{})", hi.version)
        }
    )];
    if !hi.name.trim().is_empty() {
        lines.push(format!("{}{}", t("宿主机：", "Host: "), hi.name.trim()));
    }
    if let Some(code) = safety.as_deref().filter(|s| !s.trim().is_empty()) {
        lines.push(format!("{}{}", t("安全码：", "Safety Code: "), code));
    }
    for l in lines {
        let lbl = Label::new(Some(&l));
        lbl.add_css_class("milo-secondary");
        lbl.set_xalign(0.0);
        lbl.set_wrap(true);
        lbl.set_selectable(true);
        card.append(&lbl);
    }
    box_el.append(&card);
}

// ============================================================================
// Unified 9-Category Global Search Modal (Ctrl+K)
// ============================================================================

fn make_search_section_header(
    title: &str,
    show_all_count: Option<usize>,
    target_cat: Option<SearchCategory>,
    ac: Rc<RefCell<SearchCategory>>,
    rf: Rc<RefCell<Option<Rc<dyn Fn()>>>>,
) -> GtkBox {
    let row = GtkBox::new(Orientation::Horizontal, 8);
    let lbl = Label::new(Some(title));
    lbl.add_css_class("milo-muted");
    lbl.set_xalign(0.0);
    lbl.set_hexpand(true);
    row.append(&lbl);
    if let (Some(cnt), Some(tc)) = (show_all_count, target_cat) {
        let more = Button::with_label(&format!("{} ({cnt}) ›", t("全部", "All")));
        more.add_css_class("milo-pill-btn");
        more.connect_clicked(move |_| {
            *ac.borrow_mut() = tc;
            if let Some(f) = rf.borrow().as_ref() {
                f();
            }
        });
        row.append(&more);
    }
    row
}

pub fn open_search_modal(ctrl: &Rc<AppController>) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(t("搜索", "Search"))
        .default_width(720)
        .default_height(560)
        .build();
    win.add_css_class("milo-window");
    let modal_hb = HeaderBar::new();
    modal_hb.add_css_class("milo-titlebar");
    win.set_titlebar(Some(&modal_hb));

    let root = GtkBox::new(Orientation::Vertical, 10);
    root.set_margin_top(14);
    root.set_margin_bottom(14);
    root.set_margin_start(14);
    root.set_margin_end(14);

    // Minimalist search bar ("搜索" only)
    let search_bar = GtkBox::new(Orientation::Horizontal, 8);
    search_bar.set_valign(Align::Center);
    search_bar.append(&icon_widget(MiloIcon::Search, 16, None, 1.85));

    let entry = Entry::new();
    entry.add_css_class("milo-entry");
    entry.set_hexpand(true);
    entry.set_valign(Align::Center);
    entry.set_placeholder_text(Some(t("搜索", "Search")));
    search_bar.append(&entry);

    let clear_btn = Button::new();
    clear_btn.add_css_class("milo-icon-btn");
    clear_btn.set_valign(Align::Center);
    clear_btn.set_child(Some(&icon_widget(MiloIcon::Close, 13, None, 1.85)));
    clear_btn.set_visible(false);
    search_bar.append(&clear_btn);

    root.append(&search_bar);

    // Scrollable 9-category pill bar + filter toggle (visible when query is non-empty)
    let tabs_strip_wrap = GtkBox::new(Orientation::Horizontal, 8);
    tabs_strip_wrap.set_valign(Align::Center);
    tabs_strip_wrap.set_visible(false);

    let filter_btn = Button::new();
    filter_btn.add_css_class("milo-pill-btn");
    filter_btn.set_valign(Align::Center);
    tabs_strip_wrap.append(&filter_btn);

    let tabs_row = GtkBox::new(Orientation::Horizontal, 6);
    let tabs_sc = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Automatic)
        .vscrollbar_policy(gtk4::PolicyType::Never)
        .propagate_natural_height(true)
        .hexpand(true)
        .child(&tabs_row)
        .build();
    tabs_strip_wrap.append(&tabs_sc);
    root.append(&tabs_strip_wrap);

    let results_box = GtkBox::new(Orientation::Vertical, 12);
    root.append(&make_scrolled_list(&results_box));
    win.set_child(Some(&root));

    let active_cat = Rc::new(RefCell::new(SearchCategory::All));
    let active_filters = Rc::new(RefCell::new(SearchFilterOptions::default()));
    let render_fn: Rc<RefCell<Option<Rc<dyn Fn()>>>> = Rc::new(RefCell::new(None));
    let first_activate_cb: Rc<RefCell<Option<Rc<dyn Fn()>>>> = Rc::new(RefCell::new(None));

    // Contextual Escape: clear non-empty query first, close modal when query is empty
    {
        let key_ctrl = EventControllerKey::new();
        let en_k = entry.clone();
        let w_k = win.downgrade();
        key_ctrl.connect_key_pressed(move |_, key, _, _| {
            if key == gdk::Key::Escape {
                if !en_k.text().is_empty() {
                    en_k.set_text("");
                    en_k.grab_focus();
                } else if let Some(w) = w_k.upgrade() {
                    w.close();
                }
                return glib::Propagation::Stop;
            }
            glib::Propagation::Proceed
        });
        win.add_controller(key_ctrl);
    }

    let rebuild: Rc<dyn Fn()> = {
        let c = ctrl.clone();
        let rb = results_box.clone();
        let tr = tabs_row.clone();
        let tw = tabs_strip_wrap.clone();
        let fb = filter_btn.clone();
        let cb = clear_btn.clone();
        let en = entry.clone();
        let w_weak = win.downgrade();
        let ac = active_cat.clone();
        let af = active_filters.clone();
        let rf = render_fn.clone();
        let first_cb = first_activate_cb.clone();

        Rc::new(move || {
            let Some(w) = w_weak.upgrade() else {
                return;
            };
            clear_box(&rb);
            clear_box(&tr);
            *first_cb.borrow_mut() = None;

            let query_raw = en.text().to_string();
            let trimmed = query_raw.trim().to_string();
            let is_zero = trimmed.is_empty();
            cb.set_visible(!query_raw.is_empty());
            tw.set_visible(!is_zero);

            let cat = *ac.borrow();
            let filters = af.borrow().clone();

            // Rebuild 9-category pills
            for &item_cat in SearchCategory::ALL {
                let pill = Button::with_label(item_cat.label());
                pill.add_css_class("milo-pill-btn");
                if item_cat == cat {
                    pill.add_css_class("active");
                }
                let ac2 = ac.clone();
                let rf2 = rf.clone();
                pill.connect_clicked(move |_| {
                    *ac2.borrow_mut() = item_cat;
                    if let Some(f) = rf2.borrow().as_ref() {
                        f();
                    }
                });
                tr.append(&pill);
            }

            // Configure category-specific filter cycle button
            let filter_label: Option<&str> = match cat {
                SearchCategory::All | SearchCategory::Chats => Some(if filters.include_archived_chats {
                    t("含归档", "Incl. Archived")
                } else {
                    t("不含归档", "Active Only")
                }),
                SearchCategory::Bots => Some(match filters.bot_scope {
                    SearchBotScopeFilter::All => t("队友+记录", "All Bots"),
                    SearchBotScopeFilter::ContactsOnly => t("仅队友", "Teammates"),
                    SearchBotScopeFilter::MessagesOnly => t("仅记录", "Messages"),
                }),
                SearchCategory::Images => Some(match filters.image_scope {
                    SearchImageScopeFilter::All => t("全部图像", "All Images"),
                    SearchImageScopeFilter::StudioOnly => t("仅 AI 绘画", "AI Drawing"),
                    SearchImageScopeFilter::ConversationOnly => t("仅对话图片", "Chat Images"),
                }),
                SearchCategory::Tools => Some(match filters.tool_scope {
                    SearchToolScopeFilter::All => t("工具+插件", "All Tools"),
                    SearchToolScopeFilter::StudiosOnly => t("仅工具", "Studios"),
                    SearchToolScopeFilter::EnabledPluginsOnly => t("仅已启用插件", "Enabled Plugins"),
                }),
                _ => None,
            };
            if let Some(fl) = filter_label {
                fb.set_visible(true);
                let inner = GtkBox::new(Orientation::Horizontal, 4);
                inner.append(&icon_widget(MiloIcon::ListFilter, 13, None, 1.85));
                inner.append(&Label::new(Some(fl)));
                fb.set_child(Some(&inner));
            } else {
                fb.set_visible(false);
            }

            let is_dark = c.state.borrow().effective_dark();

            // Zero-query state: Recent searches + recent chats
            if is_zero {
                let recents = c.state.borrow().prefs.recent_searches.clone();
                if !recents.is_empty() {
                    let hdr = GtkBox::new(Orientation::Horizontal, 8);
                    let lbl = Label::new(Some(t("最近搜索", "Recent Searches")));
                    lbl.add_css_class("milo-muted");
                    lbl.set_xalign(0.0);
                    lbl.set_hexpand(true);
                    hdr.append(&lbl);
                    let clr = Button::with_label(t("清除", "Clear"));
                    clr.add_css_class("milo-pill-btn");
                    let c_clr = c.clone();
                    let rf_clr = rf.clone();
                    clr.connect_clicked(move |_| {
                        c_clr.state.borrow_mut().clear_recent_searches();
                        if let Some(f) = rf_clr.borrow().as_ref() {
                            f();
                        }
                    });
                    hdr.append(&clr);
                    rb.append(&hdr);

                    for term in recents {
                        let row_wrap = GtkBox::new(Orientation::Horizontal, 6);
                        let b = Button::new();
                        b.add_css_class("milo-sidebar-row");
                        b.set_hexpand(true);
                        let r = GtkBox::new(Orientation::Horizontal, 8);
                        r.append(&icon_widget(MiloIcon::Clock, 14, None, 1.8));
                        let l = Label::new(Some(&term));
                        l.set_xalign(0.0);
                        l.set_hexpand(true);
                        l.set_ellipsize(pango::EllipsizeMode::End);
                        r.append(&l);
                        b.set_child(Some(&r));
                        let en_c = en.clone();
                        let term_c = term.clone();
                        b.connect_clicked(move |_| {
                            en_c.set_text(&term_c);
                        });
                        row_wrap.append(&b);

                        let del_b = Button::new();
                        del_b.add_css_class("milo-icon-btn");
                        del_b.set_child(Some(&icon_widget(MiloIcon::Close, 12, None, 1.8)));
                        let c_del = c.clone();
                        let rf_del = rf.clone();
                        let term_del = term.clone();
                        del_b.connect_clicked(move |_| {
                            c_del.state.borrow_mut().remove_recent_search(&term_del);
                            if let Some(f) = rf_del.borrow().as_ref() {
                                f();
                            }
                        });
                        row_wrap.append(&del_b);
                        rb.append(&row_wrap);
                    }
                }

                let recent_chats = c
                    .state
                    .borrow()
                    .search_workspace("", SearchCategory::Chats, &SearchFilterOptions::default())
                    .sessions;
                if !recent_chats.is_empty() {
                    let hdr = Label::new(Some(t("最近聊天", "Recent Chats")));
                    hdr.add_css_class("milo-muted");
                    hdr.set_xalign(0.0);
                    rb.append(&hdr);
                    for s in recent_chats.into_iter().take(6) {
                        let b = Button::new();
                        b.add_css_class("milo-sidebar-row");
                        let r = GtkBox::new(Orientation::Horizontal, 8);
                        r.append(&icon_widget(MiloIcon::Chat, 14, None, 1.8));
                        let title = if s.title.trim().is_empty() {
                            t("新对话", "New Chat").to_string()
                        } else {
                            localize_dynamic(&s.title)
                        };
                        let l = Label::new(Some(&title));
                        l.set_xalign(0.0);
                        l.set_hexpand(true);
                        l.set_ellipsize(pango::EllipsizeMode::End);
                        let tag = Label::new(Some(&s.model_name));
                        tag.add_css_class("milo-muted");
                        r.append(&l);
                        r.append(&tag);
                        b.set_child(Some(&r));
                        let cc = c.clone();
                        let ww = w.clone();
                        let sid = s.id.clone();
                        b.connect_clicked(move |_| {
                            ww.close();
                            cc.select_session(&sid);
                        });
                        rb.append(&b);
                    }
                }
                return;
            }

            let res = c.state.borrow().search_workspace(&trimmed, cat, &filters);
            if res.is_empty() {
                let empty_box = GtkBox::new(Orientation::Vertical, 10);
                empty_box.set_margin_top(48);
                empty_box.set_halign(Align::Center);
                empty_box.append(&icon_widget(MiloIcon::Search, 26, None, 1.8));
                let em_lbl = Label::new(Some(t("未找到匹配结果", "No matching results")));
                em_lbl.add_css_class("milo-muted");
                empty_box.append(&em_lbl);

                let cta_info: Option<(&str, Box<dyn Fn()>)> = match cat {
                    SearchCategory::Tasks => {
                        let cc = c.clone();
                        let ww = w.clone();
                        Some((
                            t("查看定时任务", "Open Scheduled Tasks"),
                            Box::new(move || {
                                ww.close();
                                cc.open_scheduled_tasks();
                            }),
                        ))
                    }
                    SearchCategory::Projects => {
                        let cc = c.clone();
                        let ww = w.clone();
                        Some((
                            t("打开项目列表", "Open Projects"),
                            Box::new(move || {
                                ww.close();
                                cc.open_projects_hub();
                            }),
                        ))
                    }
                    SearchCategory::MiniPrograms | SearchCategory::Tools => {
                        let cc = c.clone();
                        let ww = w.clone();
                        let sec = if cat == SearchCategory::Tools {
                            PanelSection::Plugins
                        } else {
                            PanelSection::Workspaces
                        };
                        Some((
                            t("打开面板工具", "Open Panel Tools"),
                            Box::new(move || {
                                ww.close();
                                {
                                    let mut st = cc.state.borrow_mut();
                                    st.active_dock = ActiveDock::Panel;
                                    st.panel_section = sec;
                                }
                                cc.refresh_all();
                            }),
                        ))
                    }
                    _ => None,
                };
                if let Some((cta_lbl, cta_cb)) = cta_info {
                    let cta_btn = Button::with_label(cta_lbl);
                    cta_btn.add_css_class("milo-primary-btn");
                    cta_btn.connect_clicked(move |_| cta_cb());
                    empty_box.append(&cta_btn);
                }
                rb.append(&empty_box);
                return;
            }

            let is_all = cat == SearchCategory::All;
            let q_record = trimmed.clone();

            // 1. CHATS
            if !res.sessions.is_empty() {
                let limit = if is_all { 3 } else { res.sessions.len() };
                rb.append(&make_search_section_header(
                    t("聊天", "Chats"),
                    if is_all && res.sessions.len() > 3 {
                        Some(res.sessions.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::Chats),
                    ac.clone(),
                    rf.clone(),
                ));
                for s in res.sessions.iter().take(limit) {
                    let b = Button::new();
                    b.add_css_class("milo-sidebar-row");
                    let r = GtkBox::new(Orientation::Horizontal, 8);
                    r.append(&icon_widget(MiloIcon::Chat, 14, None, 1.8));
                    let col = GtkBox::new(Orientation::Vertical, 2);
                    col.set_hexpand(true);
                    let s_title = if s.title.trim().is_empty() {
                        t("新对话", "New Chat").to_string()
                    } else {
                        localize_dynamic(&s.title)
                    };
                    let l = Label::new(Some(&s_title));
                    l.set_xalign(0.0);
                    l.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&l);
                    if let Some(snip) = res.session_snippets.get(&s.id) {
                        if !snip.is_empty() {
                            let sl = Label::new(Some(snip));
                            sl.add_css_class("milo-muted");
                            sl.set_xalign(0.0);
                            sl.set_ellipsize(pango::EllipsizeMode::End);
                            col.append(&sl);
                        }
                    }
                    r.append(&col);
                    let badge_txt = if s.is_archived {
                        t("已归档", "Archived")
                    } else {
                        s.model_name.as_str()
                    };
                    let tag = Label::new(Some(badge_txt));
                    tag.add_css_class("milo-muted");
                    r.append(&tag);
                    b.set_child(Some(&r));
                    let cc = c.clone();
                    let ww = w.downgrade();
                    let sid = s.id.clone();
                    let qr = q_record.clone();
                    let act: Rc<dyn Fn()> = Rc::new(move || {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        if let Some(win_up) = ww.upgrade() {
                            win_up.close();
                        }
                        cc.select_session(&sid);
                    });
                    if first_cb.borrow().is_none() {
                        *first_cb.borrow_mut() = Some(act.clone());
                    }
                    b.connect_clicked(move |_| act());
                    rb.append(&b);
                }
            }

            // 2. BOTS (Teammates + Messages)
            if !res.bots.is_empty() {
                let limit = if is_all { 3 } else { res.bots.len() };
                rb.append(&make_search_section_header(
                    t("Bot 队友", "Bot Teammates"),
                    if is_all && (res.bots.len() > 3 || res.bot_messages.len() > 3) {
                        Some(res.bots.len() + res.bot_messages.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::Bots),
                    ac.clone(),
                    rf.clone(),
                ));
                for bot in res.bots.iter().take(limit) {
                    let b = Button::new();
                    b.add_css_class("milo-sidebar-row");
                    let r = GtkBox::new(Orientation::Horizontal, 8);
                    r.append(&bot_avatar_widget(
                        &bot.avatar_style,
                        &bot.avatar_color,
                        24,
                        is_dark,
                    ));
                    let col = GtkBox::new(Orientation::Vertical, 1);
                    col.set_hexpand(true);
                    let l = Label::new(Some(&localize_dynamic(&bot.name)));
                    l.set_xalign(0.0);
                    l.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&l);
                    let handle_clean = bot.handle.trim().trim_start_matches('@');
                    let handle_lbl = Label::new(Some(&format!(
                        "@{} · {}",
                        handle_clean,
                        localize_dynamic(&bot.role_tag)
                    )));
                    handle_lbl.add_css_class("milo-muted");
                    handle_lbl.set_xalign(0.0);
                    handle_lbl.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&handle_lbl);
                    r.append(&col);
                    b.set_child(Some(&r));
                    let cc = c.clone();
                    let ww = w.clone();
                    let bid = bot.id.clone();
                    let qr = q_record.clone();
                    b.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        ww.close();
                        let direct_cid = cc
                            .state
                            .borrow()
                            .bot_conversations
                            .iter()
                            .find(|cv| !cv.kind.eq_ignore_ascii_case("GROUP") && cv.bot_id == bid)
                            .map(|cv| cv.id.clone());
                        if let Some(cid) = direct_cid {
                            cc.open_bot_conversation(&cid);
                        } else {
                            {
                                let mut st = cc.state.borrow_mut();
                                st.active_dock = ActiveDock::Bot;
                                st.viewing_bot_profile_id = Some(bid.clone());
                                st.bot_view_mode = BotViewMode::Profile;
                            }
                            cc.refresh_all();
                        }
                    });
                    rb.append(&b);
                }
            }

            if !res.bot_messages.is_empty() {
                let limit = if is_all { 3 } else { res.bot_messages.len() };
                rb.append(&make_search_section_header(
                    t("Bot 聊天记录", "Bot Messages"),
                    if is_all && res.bots.is_empty() && res.bot_messages.len() > 3 {
                        Some(res.bot_messages.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::Bots),
                    ac.clone(),
                    rf.clone(),
                ));
                for hit in res.bot_messages.iter().take(limit) {
                    let b = Button::new();
                    b.add_css_class("milo-sidebar-row");
                    let r = GtkBox::new(Orientation::Horizontal, 8);
                    if let Some(ref sp) = hit.speaker_bot {
                        r.append(&bot_avatar_widget(
                            &sp.avatar_style,
                            &sp.avatar_color,
                            24,
                            is_dark,
                        ));
                    } else {
                        r.append(&icon_widget(MiloIcon::Bot, 16, None, 1.8));
                    }
                    let col = GtkBox::new(Orientation::Vertical, 2);
                    col.set_hexpand(true);
                    let scope = if let Some(ref tt) = hit.topic_title {
                        format!(" · #{tt}")
                    } else if let Some(ref st) = hit.side_chat_title {
                        format!(" · {st}")
                    } else {
                        String::new()
                    };
                    let head = Label::new(Some(&format!("{}{scope}", hit.conversation_title)));
                    head.set_xalign(0.0);
                    head.set_ellipsize(pango::EllipsizeMode::End);
                    let snip = Label::new(Some(&format!("{}: {}", hit.sender_name, hit.snippet)));
                    snip.add_css_class("milo-muted");
                    snip.set_xalign(0.0);
                    snip.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&head);
                    col.append(&snip);
                    r.append(&col);
                    let now_ms = chrono::Utc::now().timestamp_millis();
                    let ts_lbl = format_message_time(
                        &hit.timestamp,
                        hit.created_at_ms,
                        &hit.bubble_id,
                        now_ms,
                    );
                    let ts = Label::new(Some(&ts_lbl));
                    ts.add_css_class("milo-muted");
                    r.append(&ts);
                    b.set_child(Some(&r));
                    let cc = c.clone();
                    let ww = w.clone();
                    let cid = hit.conversation_id.clone();
                    let tid = hit.topic_id.clone();
                    let sid = hit.side_chat_id.clone();
                    let qr = q_record.clone();
                    b.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        ww.close();
                        cc.open_bot_conversation_in_scope(
                            &cid,
                            tid.as_deref(),
                            sid.as_deref(),
                        );
                    });
                    rb.append(&b);
                }
            }

            // 3. IMAGES (Visual 3-column card grid)
            if !res.images.is_empty() {
                let limit = if is_all { 6 } else { res.images.len() };
                rb.append(&make_search_section_header(
                    t("图像", "Images"),
                    if is_all && res.images.len() > 6 {
                        Some(res.images.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::Images),
                    ac.clone(),
                    rf.clone(),
                ));
                let grid = gtk4::FlowBox::new();
                grid.set_max_children_per_line(3);
                grid.set_min_children_per_line(2);
                grid.set_homogeneous(true);
                grid.set_row_spacing(8);
                grid.set_column_spacing(8);
                grid.set_selection_mode(gtk4::SelectionMode::None);

                for img in res.images.iter().take(limit) {
                    let card_btn = Button::new();
                    card_btn.add_css_class("milo-card-flat");
                    let v = GtkBox::new(Orientation::Vertical, 6);
                    v.set_margin_top(4);
                    v.set_margin_bottom(4);
                    v.set_margin_start(4);
                    v.set_margin_end(4);

                    let has_local = img
                        .local_path
                        .as_deref()
                        .map(|p| std::path::Path::new(p).exists())
                        .unwrap_or(false);
                    if has_local {
                        if let Some(ref lp) = img.local_path {
                            let pic = gtk4::Picture::new();
                            crate::ui::set_picture_cached_file(&pic, std::path::Path::new(lp));
                            pic.set_content_fit(gtk4::ContentFit::Contain);
                            pic.set_height_request(104);
                            pic.set_can_shrink(true);
                            v.append(&pic);
                        }
                    } else if let Some(ref rp) = img.remote_path.as_deref().filter(|s| !s.trim().is_empty()) {
                        let pic = gtk4::Picture::new();
                        pic.set_content_fit(gtk4::ContentFit::Contain);
                        pic.set_height_request(104);
                        pic.set_can_shrink(true);
                        let att_stub = Attachment {
                            id: img.id.clone(),
                            kind: "IMAGE".into(),
                            name: img.file_name.clone(),
                            remote_path: Some((*rp).to_string()),
                            ..Default::default()
                        };
                        let thumb_dest = c.attachment_thumb_cache_path(&att_stub, 320);
                        if thumb_dest.is_file() {
                            crate::ui::set_picture_cached_file(&pic, &thumb_dest);
                        } else {
                            let rx = c.daemon.fetch_attachment_thumb_future(
                                (*rp).to_string(),
                                thumb_dest,
                                320,
                            );
                            let pic_c = pic.clone();
                            glib::MainContext::default().spawn_local(async move {
                                if let Ok(Ok(tp)) = rx.await {
                                    crate::ui::set_picture_cached_file(&pic_c, &tp);
                                }
                            });
                        }
                        v.append(&pic);
                    } else {
                        let placeholder = GtkBox::new(Orientation::Vertical, 4);
                        placeholder.set_height_request(86);
                        placeholder.set_valign(Align::Center);
                        placeholder.set_halign(Align::Center);
                        placeholder.append(&icon_widget(MiloIcon::Image, 22, None, 1.85));
                        v.append(&placeholder);
                    }

                    let badge = Label::new(Some(img.source.label()));
                    badge.add_css_class("milo-badge");
                    badge.set_halign(Align::Start);
                    v.append(&badge);

                    let tl = Label::new(Some(&img.title));
                    tl.set_xalign(0.0);
                    tl.set_ellipsize(pango::EllipsizeMode::End);
                    v.append(&tl);

                    let sub = Label::new(Some(&img.subtitle));
                    sub.add_css_class("milo-muted");
                    sub.set_xalign(0.0);
                    sub.set_ellipsize(pango::EllipsizeMode::End);
                    v.append(&sub);

                    card_btn.set_child(Some(&v));
                    let cc = c.clone();
                    let ww = w.clone();
                    let img_c = img.clone();
                    let qr = q_record.clone();
                    card_btn.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        ww.close();
                        if img_c.local_path.is_some() || img_c.remote_path.is_some() {
                            let att = Attachment {
                                id: img_c.id.clone(),
                                kind: "IMAGE".into(),
                                name: if img_c.file_name.is_empty() {
                                    img_c.title.clone()
                                } else {
                                    img_c.file_name.clone()
                                },
                                uri_string: img_c.local_path.clone(),
                                remote_path: img_c.remote_path.clone(),
                                local_file_path: img_c.local_path.clone(),
                                ..Default::default()
                            };
                            cc.open_attachment_preview(att);
                        } else if let Some(ref sid) = img_c.session_id {
                            cc.select_session(sid);
                        } else if let Some(ref cid) = img_c.bot_conversation_id {
                            cc.open_bot_conversation_in_scope(
                                cid,
                                img_c.bot_topic_id.as_deref(),
                                img_c.bot_side_chat_id.as_deref(),
                            );
                        }
                    });
                    grid.insert(&card_btn, -1);
                }
                rb.append(&grid);
            }

            // 4. DOCUMENTS
            if !res.documents.is_empty() {
                let limit = if is_all { 3 } else { res.documents.len() };
                rb.append(&make_search_section_header(
                    t("文档", "Documents"),
                    if is_all && res.documents.len() > 3 {
                        Some(res.documents.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::Documents),
                    ac.clone(),
                    rf.clone(),
                ));
                for doc in res.documents.iter().take(limit) {
                    let b = Button::new();
                    b.add_css_class("milo-sidebar-row");
                    let r = GtkBox::new(Orientation::Horizontal, 8);
                    r.append(&icon_widget(MiloIcon::File, 14, None, 1.8));
                    let col = GtkBox::new(Orientation::Vertical, 1);
                    col.set_hexpand(true);
                    let l = Label::new(Some(&doc.title));
                    l.set_xalign(0.0);
                    l.set_ellipsize(pango::EllipsizeMode::End);
                    let sub = Label::new(Some(&doc.subtitle));
                    sub.add_css_class("milo-muted");
                    sub.set_xalign(0.0);
                    sub.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&l);
                    col.append(&sub);
                    r.append(&col);
                    let ext = Label::new(Some(&doc.extension_badge));
                    ext.add_css_class("milo-badge");
                    r.append(&ext);
                    b.set_child(Some(&r));
                    let cc = c.clone();
                    let ww = w.clone();
                    let doc_c = doc.clone();
                    let qr = q_record.clone();
                    b.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        ww.close();
                        if doc_c.local_path.is_some() || doc_c.remote_path.is_some() {
                            let att = Attachment {
                                id: doc_c.id.clone(),
                                kind: "FILE".into(),
                                name: doc_c.title.clone(),
                                uri_string: doc_c.local_path.clone(),
                                remote_path: doc_c.remote_path.clone(),
                                local_file_path: doc_c.local_path.clone(),
                                ..Default::default()
                            };
                            cc.open_attachment_preview(att);
                        } else if let Some(ref sid) = doc_c.session_id {
                            cc.select_session(sid);
                        } else if let Some(ref cid) = doc_c.bot_conversation_id {
                            cc.open_bot_conversation_in_scope(
                                cid,
                                doc_c.bot_topic_id.as_deref(),
                                doc_c.bot_side_chat_id.as_deref(),
                            );
                        }
                    });
                    rb.append(&b);
                }
            }

            // 5. PROJECTS
            if !res.projects.is_empty() {
                let limit = if is_all { 3 } else { res.projects.len() };
                rb.append(&make_search_section_header(
                    t("项目", "Projects"),
                    if is_all && res.projects.len() > 3 {
                        Some(res.projects.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::Projects),
                    ac.clone(),
                    rf.clone(),
                ));
                for p in res.projects.iter().take(limit) {
                    let b = Button::new();
                    b.add_css_class("milo-sidebar-row");
                    let r = GtkBox::new(Orientation::Horizontal, 8);
                    r.append(&icon_widget(MiloIcon::Folder, 14, None, 1.8));
                    let col = GtkBox::new(Orientation::Vertical, 1);
                    col.set_hexpand(true);
                    let l = Label::new(Some(&p.name));
                    l.set_xalign(0.0);
                    l.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&l);
                    let sub_txt = if p.subtitle.is_empty() {
                        &p.workspace_path
                    } else {
                        &p.subtitle
                    };
                    if !sub_txt.is_empty() {
                        let sub = Label::new(Some(sub_txt));
                        sub.add_css_class("milo-muted");
                        sub.set_xalign(0.0);
                        sub.set_ellipsize(pango::EllipsizeMode::End);
                        col.append(&sub);
                    }
                    r.append(&col);
                    let br = Label::new(Some(&p.branch));
                    br.add_css_class("milo-muted");
                    r.append(&br);
                    b.set_child(Some(&r));
                    let cc = c.clone();
                    let ww = w.clone();
                    let pid = p.id.clone();
                    let qr = q_record.clone();
                    b.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        ww.close();
                        cc.open_project_overview(&pid);
                    });
                    rb.append(&b);
                }
            }

            // 6. TASKS
            if !res.scheduled_tasks.is_empty() {
                let limit = if is_all { 3 } else { res.scheduled_tasks.len() };
                rb.append(&make_search_section_header(
                    t("任务", "Tasks"),
                    if is_all && res.scheduled_tasks.len() > 3 {
                        Some(res.scheduled_tasks.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::Tasks),
                    ac.clone(),
                    rf.clone(),
                ));
                for tk in res.scheduled_tasks.iter().take(limit) {
                    let b = Button::new();
                    b.add_css_class("milo-sidebar-row");
                    let r = GtkBox::new(Orientation::Horizontal, 8);
                    r.append(&icon_widget(MiloIcon::Clock, 14, None, 1.8));
                    let col = GtkBox::new(Orientation::Vertical, 1);
                    col.set_hexpand(true);
                    let l = Label::new(Some(&tk.title));
                    l.set_xalign(0.0);
                    l.set_ellipsize(pango::EllipsizeMode::End);
                    let sub = Label::new(Some(&tk.prompt));
                    sub.add_css_class("milo-muted");
                    sub.set_xalign(0.0);
                    sub.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&l);
                    col.append(&sub);
                    r.append(&col);
                    let nxt = Label::new(Some(&localize_dynamic(&tk.next_run_label)));
                    nxt.add_css_class("milo-muted");
                    r.append(&nxt);
                    b.set_child(Some(&r));
                    let cc = c.clone();
                    let ww = w.clone();
                    let qr = q_record.clone();
                    b.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        ww.close();
                        cc.open_scheduled_tasks();
                    });
                    rb.append(&b);
                }
            }

            // 7. MINI_PROGRAMS
            if !res.mini_programs.is_empty() {
                let limit = if is_all { 3 } else { res.mini_programs.len() };
                rb.append(&make_search_section_header(
                    t("小程序", "Mini Apps"),
                    if is_all && res.mini_programs.len() > 3 {
                        Some(res.mini_programs.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::MiniPrograms),
                    ac.clone(),
                    rf.clone(),
                ));
                for mp in res.mini_programs.iter().take(limit) {
                    let b = Button::new();
                    b.add_css_class("milo-sidebar-row");
                    let r = GtkBox::new(Orientation::Horizontal, 8);
                    r.append(&icon_widget(MiloIcon::MiniProgram, 14, None, 1.8));
                    let col = GtkBox::new(Orientation::Vertical, 1);
                    col.set_hexpand(true);
                    let l = Label::new(Some(t(mp.name_zh, mp.name_en)));
                    l.set_xalign(0.0);
                    let sub = Label::new(Some(t(mp.summary_zh, mp.summary_en)));
                    sub.add_css_class("milo-muted");
                    sub.set_xalign(0.0);
                    sub.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&l);
                    col.append(&sub);
                    r.append(&col);
                    let tag = Label::new(Some(t(mp.category_zh, mp.category_en)));
                    tag.add_css_class("milo-badge");
                    r.append(&tag);
                    b.set_child(Some(&r));
                    let cc = c.clone();
                    let ww = w.clone();
                    let qr = q_record.clone();
                    b.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        ww.close();
                        {
                            let mut st = cc.state.borrow_mut();
                            st.active_dock = ActiveDock::Panel;
                            st.panel_section = PanelSection::Workspaces;
                        }
                        cc.refresh_all();
                    });
                    rb.append(&b);
                }
            }

            // 8. TOOLS (Studios + Plugins)
            if !res.tools.is_empty() {
                let limit = if is_all { 4 } else { res.tools.len() };
                rb.append(&make_search_section_header(
                    t("工具", "Tools"),
                    if is_all && res.tools.len() > 4 {
                        Some(res.tools.len())
                    } else {
                        None
                    },
                    Some(SearchCategory::Tools),
                    ac.clone(),
                    rf.clone(),
                ));
                for tool in res.tools.iter().take(limit) {
                    let b = Button::new();
                    b.add_css_class("milo-sidebar-row");
                    let r = GtkBox::new(Orientation::Horizontal, 8);
                    let ic = match tool.kind {
                        SearchToolKind::Plugin => MiloIcon::Plugin,
                        SearchToolKind::Studio => match tool.target_id.as_str() {
                            "feat_drawing" => MiloIcon::Drawing,
                            "feat_voice" => MiloIcon::Voice,
                            "feat_sandbox" => MiloIcon::Code,
                            "feat_research" => MiloIcon::Globe,
                            _ => MiloIcon::Sparkle,
                        },
                    };
                    r.append(&icon_widget(ic, 14, None, 1.8));
                    let col = GtkBox::new(Orientation::Vertical, 1);
                    col.set_hexpand(true);
                    let l = Label::new(Some(&localize_dynamic(&tool.title)));
                    l.set_xalign(0.0);
                    let sub = Label::new(Some(&localize_dynamic(&tool.subtitle)));
                    sub.add_css_class("milo-muted");
                    sub.set_xalign(0.0);
                    sub.set_ellipsize(pango::EllipsizeMode::End);
                    col.append(&l);
                    col.append(&sub);
                    r.append(&col);
                    let badge = Label::new(Some(&tool.badge));
                    badge.add_css_class(if tool.is_enabled && tool.kind == SearchToolKind::Plugin {
                        "milo-badge-success"
                    } else {
                        "milo-badge"
                    });
                    r.append(&badge);
                    b.set_child(Some(&r));

                    let cc = c.clone();
                    let ww = w.clone();
                    let rf_t = rf.clone();
                    let tool_c = tool.clone();
                    let qr = q_record.clone();
                    b.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        match tool_c.kind {
                            SearchToolKind::Studio => {
                                ww.close();
                                {
                                    let mut st = cc.state.borrow_mut();
                                    st.active_dock = ActiveDock::Panel;
                                    st.panel_section = PanelSection::Workspaces;
                                }
                                cc.refresh_all();
                            }
                            SearchToolKind::Plugin => {
                                let next = !tool_c.is_enabled;
                                cc.daemon.fire_rpc(
                                    "plugins.toggle",
                                    json!({ "pluginId": tool_c.target_id, "isEnabled": next }),
                                );
                                {
                                    let mut st = cc.state.borrow_mut();
                                    if let Some(p) = st.plugins.iter_mut().find(|p| p.id == tool_c.target_id) {
                                        p.is_enabled = next;
                                    }
                                }
                                cc.show_toast(if next {
                                    t("已启用插件", "Plugin enabled")
                                } else {
                                    t("已停用插件", "Plugin disabled")
                                });
                                if let Some(f) = rf_t.borrow().as_ref() {
                                    f();
                                }
                            }
                        }
                    });
                    rb.append(&b);
                }
            }
        })
    };

    *render_fn.borrow_mut() = Some(rebuild.clone());

    let rf_filter = render_fn.clone();
    let ac_filter = active_cat.clone();
    let af_filter = active_filters.clone();
    filter_btn.connect_clicked(move |_| {
        let cat = *ac_filter.borrow();
        {
            let mut f = af_filter.borrow_mut();
            match cat {
                SearchCategory::All | SearchCategory::Chats => {
                    f.include_archived_chats = !f.include_archived_chats;
                }
                SearchCategory::Bots => {
                    f.bot_scope = match f.bot_scope {
                        SearchBotScopeFilter::All => SearchBotScopeFilter::ContactsOnly,
                        SearchBotScopeFilter::ContactsOnly => SearchBotScopeFilter::MessagesOnly,
                        SearchBotScopeFilter::MessagesOnly => SearchBotScopeFilter::All,
                    };
                }
                SearchCategory::Images => {
                    f.image_scope = match f.image_scope {
                        SearchImageScopeFilter::All => SearchImageScopeFilter::StudioOnly,
                        SearchImageScopeFilter::StudioOnly => SearchImageScopeFilter::ConversationOnly,
                        SearchImageScopeFilter::ConversationOnly => SearchImageScopeFilter::All,
                    };
                }
                SearchCategory::Tools => {
                    f.tool_scope = match f.tool_scope {
                        SearchToolScopeFilter::All => SearchToolScopeFilter::StudiosOnly,
                        SearchToolScopeFilter::StudiosOnly => SearchToolScopeFilter::EnabledPluginsOnly,
                        SearchToolScopeFilter::EnabledPluginsOnly => SearchToolScopeFilter::All,
                    };
                }
                _ => {}
            }
        }
        if let Some(func) = rf_filter.borrow().as_ref() {
            func();
        }
    });

    let en_clear = entry.clone();
    clear_btn.connect_clicked(move |_| {
        en_clear.set_text("");
        en_clear.grab_focus();
    });

    // Debounce Ctrl+K search typing by 100ms so fast keystrokes never stall on 9-category full scans
    let search_debounce: Rc<RefCell<Option<glib::SourceId>>> = Rc::new(RefCell::new(None));
    {
        let rf_change = render_fn.clone();
        let db_change = search_debounce.clone();
        entry.connect_changed(move |e| {
            if let Some(prev) = db_change.borrow_mut().take() {
                prev.remove();
            }
            if e.text().trim().is_empty() {
                if let Some(f) = rf_change.borrow().as_ref() {
                    f();
                }
                return;
            }
            let rf_run = rf_change.clone();
            let db_clear = db_change.clone();
            let sid = glib::timeout_add_local_once(
                std::time::Duration::from_millis(100),
                move || {
                    *db_clear.borrow_mut() = None;
                    if let Some(f) = rf_run.borrow().as_ref() {
                        f();
                    }
                },
            );
            *db_change.borrow_mut() = Some(sid);
        });
    }

    let c_act = ctrl.clone();
    let fc_act = first_activate_cb.clone();
    let rf_act = render_fn.clone();
    let db_act = search_debounce.clone();
    entry.connect_activate(move |e| {
        if let Some(prev) = db_act.borrow_mut().take() {
            prev.remove();
            if let Some(f) = rf_act.borrow().as_ref() {
                f();
            }
        }
        let txt = e.text().to_string();
        c_act.state.borrow_mut().record_recent_search(&txt);
        if let Some(cb) = fc_act.borrow().clone() {
            cb();
        }
    });

    // Break Rc self-cycle & cancel pending debounce on close so search modal frees all widgets immediately
    {
        let rf_cl = render_fn.clone();
        let fc_cl = first_activate_cb.clone();
        let db_cl = search_debounce.clone();
        win.connect_close_request(move |_| {
            if let Some(prev) = db_cl.borrow_mut().take() {
                prev.remove();
            }
            *rf_cl.borrow_mut() = None;
            *fc_cl.borrow_mut() = None;
            glib::Propagation::Proceed
        });
    }

    rebuild();
    win.present();
    entry.grab_focus();
}

// ============================================================================
// Deep Link `milo://pair#offer=...` Confirmation Dialog
// ============================================================================

pub fn open_pair_confirm_dialog(ctrl: &Rc<AppController>, offer: PairingOffer, raw_uri: String) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(t("确认连接远程宿主机", "Confirm Remote Host Pairing"))
        .default_width(440)
        .build();
    win.add_css_class("milo-window");
    let modal_hb = HeaderBar::new();
    modal_hb.add_css_class("milo-titlebar");
    win.set_titlebar(Some(&modal_hb));
    attach_escape_to_close(&win);

    let bx = GtkBox::new(Orientation::Vertical, 12);
    bx.set_margin_top(18);
    bx.set_margin_bottom(18);
    bx.set_margin_start(18);
    bx.set_margin_end(18);

    let host_name = offer.n.as_deref().unwrap_or(&offer.sid);
    let ep = offer
        .ts
        .as_ref()
        .and_then(|v| v.first())
        .or_else(|| offer.ep.as_ref().and_then(|v| v.first()))
        .map(|s| s.as_str())
        .unwrap_or_else(|| t("中继节点", "Relay Node"));
    let pk_prefix: String = offer.pk.chars().take(14).collect();

    let msg = Label::new(Some(&if is_english() {
        format!(
            "Target Host: {host_name}\nEndpoint: {ep}\nPublic Key Prefix: {pk_prefix}…\n\nConfirm pairing only if you trust this host."
        )
    } else {
        format!(
            "目标主机：{host_name}\n节点：{ep}\n公钥指纹前缀：{pk_prefix}…\n\n仅在你信任此宿主机时确认配对。"
        )
    }));
    msg.set_wrap(true);
    msg.set_xalign(0.0);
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

    let confirm = Button::with_label(t("信任并配对", "Trust & Pair"));
    confirm.add_css_class("milo-primary-btn");
    let c = ctrl.clone();
    let ws = win.downgrade();
    let fallback_host = host_name.to_string();
    confirm.connect_clicked(move |_| {
        if let Some(w) = ws.upgrade() {
            w.close();
        }
        let host = gethostname_fallback();
        let dev_name = format!("{host} (Linux)");
        let c2 = c.clone();
        let fh = fallback_host.clone();
        let rx = c
            .daemon
            .exchange_remote_pair_future(raw_uri.clone(), dev_name.clone());
        glib::MainContext::default().spawn_local(async move {
            match rx.await {
                Ok(Ok((ex, ws_url, pinned_pk))) => {
                    if let Some(tok) = ex.device_token.filter(|s| !s.is_empty()) {
                        {
                            let mut st = c2.state.borrow_mut();
                            st.prefs.daemon_ws_url = ws_url.clone();
                            st.prefs.remote_device_token = Some(tok.clone());
                            st.prefs.remote_host_pub_key = pinned_pk.clone();
                            st.prefs.remote_host_name = ex.host_name.clone().or(Some(fh));
                            st.save_prefs();
                        }
                        c2.daemon.reconnect(ConnectionConfig {
                            ws_url,
                            device_token: Some(tok),
                            pinned_host_pub_key: pinned_pk,
                        });
                        c2.show_toast(t(
                            "已安全连接到远程宿主机",
                            "Securely connected to remote host",
                        ));
                    } else if ex.pending_approval {
                        let code = ex.approval_code.unwrap_or_default();
                        let dev_id = ex.device_id.unwrap_or_default();
                        c2.show_toast(&if is_english() {
                            format!("Please approve on the target host (Code {code}) — waiting automatically…")
                        } else {
                            format!("请在目标主机确认审批（验证码 {code}），正在自动等待…")
                        });
                        start_pending_pair_approval_poll(
                            c2.clone(),
                            ws_url,
                            pinned_pk,
                            dev_id,
                            code,
                            dev_name,
                        );
                    } else {
                        c2.show_toast(&format!(
                            "{}{}",
                            t("配对失败：", "Pairing failed: "),
                            ex.error
                                .unwrap_or_else(|| t("被目标主机拒绝", "Rejected by host").into())
                        ));
                    }
                }
                Ok(Err(e)) => {
                    c2.show_toast(&format!("{}{e}", t("配对失败：", "Pairing failed: ")))
                }
                Err(_) => {}
            }
        });
    });

    row.append(&cancel);
    row.append(&confirm);
    bx.append(&row);
    win.set_child(Some(&bx));
    win.present();
}

fn gethostname_fallback() -> String {
    std::fs::read_to_string("/etc/hostname")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Linux".into())
}
