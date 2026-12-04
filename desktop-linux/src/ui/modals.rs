use crate::avatars::bot_avatar_widget;
use crate::crypto::PairingOffer;
use crate::daemon::ConnectionConfig;
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{brand_emblem_widget, icon_widget, provider_icon_widget, qr_code_widget, MiloIcon};
use crate::models::*;
use crate::ui::{clear_box, make_scrolled_list, AppController};
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, Entry, Label, Orientation, PasswordEntry, Switch, Window,
};
use serde_json::json;
use std::cell::RefCell;
use std::rc::Rc;

// ============================================================================
// Preferences Modal (Ctrl+,)
// ============================================================================

pub fn open_settings_modal(ctrl: &Rc<AppController>, initial_cat: SettingsCategory) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(t("偏好设置", "Preferences"))
        .default_width(860)
        .default_height(610)
        .build();
    win.add_css_class("milo-window");

    let active_cat = Rc::new(RefCell::new(initial_cat));
    let root = GtkBox::new(Orientation::Horizontal, 0);
    root.set_hexpand(true);
    root.set_vexpand(true);

    let nav_slot = GtkBox::new(Orientation::Vertical, 4);
    nav_slot.add_css_class("milo-sidebar");
    nav_slot.set_width_request(210);
    nav_slot.set_margin_top(0);

    let content_slot = GtkBox::new(Orientation::Vertical, 16);
    content_slot.set_margin_top(20);
    content_slot.set_margin_bottom(24);
    content_slot.set_margin_start(22);
    content_slot.set_margin_end(22);
    content_slot.set_hexpand(true);

    let right_sc = make_scrolled_list(&content_slot);
    root.append(&nav_slot);
    root.append(&right_sc);
    win.set_child(Some(&root));

    let render: Rc<RefCell<Option<Rc<dyn Fn()>>>> = Rc::new(RefCell::new(None));
    let render_ref = render.clone();
    let ctrl_c = ctrl.clone();
    let active_c = active_cat.clone();
    let nav_c = nav_slot.clone();
    let content_c = content_slot.clone();
    let win_c = win.clone();

    let rebuild: Rc<dyn Fn()> = Rc::new(move || {
        let cur = *active_c.borrow();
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
                build_appearance_settings(&ctrl_c, &content_c, &win_c, trigger)
            }
            SettingsCategory::Execution => build_execution_settings(&ctrl_c, &content_c, trigger),
            SettingsCategory::Hosts => build_hosts_settings(&ctrl_c, &content_c, &win_c, trigger),
            SettingsCategory::Subscriptions => {
                build_subscriptions_settings(&ctrl_c, &content_c, trigger)
            }
            SettingsCategory::ProjectManagement => {
                build_project_settings(&ctrl_c, &content_c, trigger)
            }
            SettingsCategory::About => build_about_settings(&ctrl_c, &content_c),
        }
    });

    *render.borrow_mut() = Some(rebuild.clone());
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
        let w = win.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            c.set_app_language(lang);
            w.set_title(Some(t("偏好设置", "Preferences")));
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
        (ThemeMode::SYSTEM, t("跟随系统", "Follow System")),
        (ThemeMode::LIGHT, t("浅色 · 瓷白", "Light · Porcelain")),
        (ThemeMode::DARK, t("深色 · 曜黑", "Dark · Obsidian")),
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
        let b = Button::with_label(p.label());
        b.add_css_class("milo-pill-btn");
        if preset == p {
            b.add_css_class("active");
        }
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
        let st_base = settings.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            let mut st_next = st_base.clone();
            st_next.default_model_permission = code.into();
            if let Ok(v) = serde_json::to_value(&st_next) {
                c.daemon.fire_rpc("settings.update", v);
            }
            c.state.borrow_mut().settings = st_next;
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
        ("QUEUE", t("排队等待本轮结束", "Queue Until Turn Ends")),
        ("STEER", t("实时插队引导", "Steer Mid-Turn")),
    ] {
        let b = Button::with_label(lbl);
        b.add_css_class("milo-pill-btn");
        if settings.mid_turn_send_mode.eq_ignore_ascii_case(code)
            || (settings.mid_turn_send_mode.is_empty() && code == "QUEUE")
        {
            b.add_css_class("active");
        }
        let c = ctrl.clone();
        let st_base = settings.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            let mut st_next = st_base.clone();
            st_next.mid_turn_send_mode = code.into();
            if let Ok(v) = serde_json::to_value(&st_next) {
                c.daemon.fire_rpc("settings.update", v);
            }
            c.state.borrow_mut().settings = st_next;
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
        r.append(&provider_icon_widget(&m.provider, 15));
        let ctx_str = format_token_count(m.context_window_tokens);
        let ctx_part = if ctx_str.is_empty() { String::new() } else { format!(" · {ctx_str}") };
        let lbl = Label::new(Some(&format!(
            "{} · {} ({}){}",
            m.name,
            m.provider,
            localize_dynamic(&m.tag),
            ctx_part
        )));
        lbl.set_xalign(0.0);
        r.append(&lbl);
        b.set_child(Some(&r));
        let c = ctrl.clone();
        let st_base = settings.clone();
        let prov = m.provider.clone();
        let name = m.name.clone();
        let eff = m.default_effort.clone();
        let rm = refresh_modal.clone();
        b.connect_clicked(move |_| {
            let mut st_next = st_base.clone();
            st_next.default_provider_name = prov.clone();
            st_next.default_model_name = name.clone();
            if !eff.is_empty() {
                st_next.default_reasoning_effort = eff.clone();
            }
            if let Ok(v) = serde_json::to_value(&st_next) {
                c.daemon.fire_rpc("settings.update", v);
            }
            c.state.borrow_mut().settings = st_next;
            c.show_toast(&format!(
                "{}{name}",
                t("已设置默认模型：", "Default model set: ")
            ));
            rm();
        });
        model_list.append(&b);
    }
    let model_sc = gtk4::ScrolledWindow::new();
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
    refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some(t(
        "连接手机与多机协同",
        "Mobile Pairing & Multi-Host",
    )));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    box_el.append(&h);

    let (hi, current_ws, safety) = {
        let st = ctrl.state.borrow();
        (
            st.host_info.clone(),
            st.prefs.daemon_ws_url.clone(),
            st.safety_code.clone(),
        )
    };

    // 1. Mobile Pairing QR Card
    let qr_card = GtkBox::new(Orientation::Horizontal, 16);
    qr_card.add_css_class("milo-card");

    let offer_uri = hi.pairing_offer_uri.clone().unwrap_or_default();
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
    let t_lbl = Label::new(Some(t(
        "扫码免密安全配对（10 分钟有效）",
        "Passwordless QR Pairing (Valid 10 min)",
    )));
    t_lbl.add_css_class("milo-title");
    t_lbl.set_xalign(0.0);
    info_col.append(&t_lbl);

    let desc = Label::new(Some(t(
        "使用 Milo 手机端扫描二维码即可建立端到端加密（Noise_NK-v2）直连。刷新二维码或撤销设备将立即作废旧令牌。",
        "Scan this QR code with Milo Mobile to establish an end-to-end encrypted (Noise_NK-v2) connection. Refreshing the QR code or revoking a device invalidates old tokens immediately.",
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
    let ap_lbl = Label::new(Some(t(
        "新设备连接需在本机点「允许」审批",
        "Require local confirmation for new devices",
    )));
    ap_lbl.add_css_class("milo-secondary");
    ap_lbl.set_xalign(0.0);
    ap_lbl.set_hexpand(true);
    let ap_sw = Switch::new();
    ap_sw.set_active(hi.require_device_approval);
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
                rv_b.connect_clicked(move |_| {
                    cr.daemon
                        .fire_rpc("device.revoke", json!({ "deviceId": did }));
                    cr.show_toast(t("已撤销设备令牌", "Device token revoked"));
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
    net_card.append(&cur_lbl);

    let remote_row = GtkBox::new(Orientation::Horizontal, 6);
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
                        c2.show_toast(&if is_english() {
                            format!("Click Allow on the target host (Code: {code})")
                        } else {
                            format!("请在目标宿主机点「允许」（验证码：{code}）")
                        });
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
            "已切换回本机 Ubuntu 守护进程",
            "Switched back to local Linux daemon",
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
    refresh_modal: Rc<dyn Fn()>,
) {
    let hdr_row = GtkBox::new(Orientation::Horizontal, 10);
    hdr_row.set_valign(Align::Center);
    let model_count = ctrl.state.borrow().model_catalog.len();
    let h = Label::new(Some(&format!(
        "{} ({})",
        t("提供商与用量", "Providers & Usage"),
        format!("{} {}", model_count, t("个可用模型", "models"))
    )));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    h.set_hexpand(true);
    hdr_row.append(&h);

    let refresh_btn = Button::new();
    refresh_btn.add_css_class("milo-pill-btn");
    let rb_inner = GtkBox::new(Orientation::Horizontal, 6);
    rb_inner.append(&icon_widget(MiloIcon::Refresh, 13, None, 1.9));
    rb_inner.append(&Label::new(Some(t(
        "刷新模型与用量",
        "Refresh Models & Usage",
    ))));
    refresh_btn.set_child(Some(&rb_inner));
    let c_ref = ctrl.clone();
    let rm_ref = refresh_modal.clone();
    refresh_btn.connect_clicked(move |_| {
        c_ref.daemon.fire_rpc("subscriptions.refresh", serde_json::json!({}));
        c_ref.show_toast(t(
            "正在重新探测模型列表与订阅用量…",
            "Refreshing models & usage…",
        ));
        rm_ref();
    });
    hdr_row.append(&refresh_btn);
    box_el.append(&hdr_row);

    let (subs, cfgs) = {
        let st = ctrl.state.borrow();
        (st.provider_subscriptions.clone(), st.provider_configs.clone())
    };

    for prov_name in ["Antigravity", "Claude", "ChatGPT", "DeepSeek", "Custom"] {
        let sub = subs.iter().find(|s| s.provider == prov_name);
        let cfg = cfgs.get(prov_name);

        let card = GtkBox::new(Orientation::Vertical, 8);
        card.add_css_class("milo-card-flat");

        let top = GtkBox::new(Orientation::Horizontal, 8);
        top.set_valign(Align::Center);
        top.append(&provider_icon_widget(prov_name, 16));
        let tl = Label::new(Some(prov_name));
        tl.add_css_class("milo-title");
        tl.set_xalign(0.0);
        top.append(&tl);
        if let Some(s) = sub {
            let tier = compact_plan_tier(&s.provider, &s.plan_label);
            if !tier.is_empty() {
                let tier_lbl = Label::new(Some(&tier));
                tier_lbl.add_css_class("milo-muted");
                top.append(&tier_lbl);
            }
        }
        let sp = GtkBox::new(Orientation::Horizontal, 0);
        sp.set_hexpand(true);
        top.append(&sp);
        if let Some(s) = sub {
            let b = Label::new(Some(if s.authenticated {
                t("CLI 已登录", "CLI Signed In")
            } else if s.has_api_key {
                t("已配 API Key", "API Key Set")
            } else if s.installed {
                t("CLI 已安装", "CLI Installed")
            } else {
                t("仅 API 模式", "API Only")
            }));
            b.add_css_class(if s.authenticated || s.has_api_key {
                "milo-badge-success"
            } else {
                "milo-badge"
            });
            top.append(&b);
        }
        card.append(&top);

        if let Some(s) = sub {
            if s.authenticated && s.has_quota_window {
                let bars = GtkBox::new(Orientation::Vertical, 6);
                if !s.quota_windows.is_empty() {
                    for win in &s.quota_windows {
                        let w_label = compact_window_label(&win.id, &win.label);
                        let w_reset = compact_reset_countdown(&win.reset_label);
                        bars.append(&crate::ui::rail::build_quota_window_bar(
                            &w_label,
                            &w_reset,
                            win.remaining_percent,
                            s.is_enabled,
                        ));
                    }
                } else {
                    let w_reset = compact_reset_countdown(&s.window_reset_label);
                    bars.append(&crate::ui::rail::build_quota_window_bar(
                        t("额度", "Quota"),
                        &w_reset,
                        s.window_remaining_percent,
                        s.is_enabled,
                    ));
                }
                card.append(&bars);
            }
        }

        let key_e = PasswordEntry::new();
        key_e.set_show_peek_icon(true);
        key_e.set_placeholder_text(Some(if cfg.map(|c| c.has_api_key).unwrap_or(false) {
            t(
                "已保存 API Key（留空保持不变）",
                "API Key saved (leave blank to keep)",
            )
        } else {
            t(
                "API Key（可选，留空优先使用本地 CLI 登录态）",
                "API Key (optional; blank uses local CLI auth first)",
            )
        }));

        let base_e = Entry::new();
        base_e.add_css_class("milo-entry");
        base_e.set_placeholder_text(Some(t(
            "自定义 Base URL（可选）",
            "Custom Base URL (optional)",
        )));
        if let Some(u) = cfg.and_then(|c| c.base_url.as_deref()) {
            base_e.set_text(u);
        }

        let models_e = Entry::new();
        models_e.add_css_class("milo-entry");
        models_e.set_placeholder_text(Some(t(
            "自定义模型列表（逗号分隔，可选）",
            "Custom model IDs (comma-separated, optional)",
        )));
        if let Some(c) = cfg {
            if !c.custom_models.is_empty() {
                models_e.set_text(&c.custom_models.join(", "));
            }
        }

        let action_row = GtkBox::new(Orientation::Horizontal, 8);
        action_row.set_halign(Align::End);

        if cfg.map(|c| c.has_api_key).unwrap_or(false) {
            let clear_key = Button::with_label(t("清除已存 Key", "Clear Saved Key"));
            clear_key.add_css_class("milo-chip-btn");
            let c_clr = ctrl.clone();
            let pname_clr = prov_name.to_string();
            let ke_clr = key_e.clone();
            clear_key.connect_clicked(move |_| {
                ke_clr.set_text("");
                c_clr.daemon.fire_rpc(
                    "provider.configure",
                    json!({
                        "provider": pname_clr,
                        "clearApiKey": true,
                    }),
                );
                c_clr.show_toast(&if is_english() {
                    format!("Cleared saved API Key for {pname_clr}")
                } else {
                    format!("已清除 {pname_clr} 的已保存 API Key")
                });
            });
            action_row.append(&clear_key);
        }

        let save = Button::with_label(t("保存通道配置", "Save Channel"));
        save.add_css_class("milo-pill-btn");
        let c_s = ctrl.clone();
        let pname = prov_name.to_string();
        let ke = key_e.clone();
        let be = base_e.clone();
        let me = models_e.clone();
        save.connect_clicked(move |_| {
            let api_key = ke.text().trim().to_string();
            let base_url = be.text().trim().to_string();
            let custom_models: Vec<String> = me
                .text()
                .split(',')
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .collect();
            let key_val = if api_key.is_empty() {
                serde_json::Value::Null
            } else {
                json!(api_key)
            };
            let base_val = if base_url.is_empty() {
                serde_json::Value::Null
            } else {
                json!(base_url)
            };
            c_s.daemon.fire_rpc(
                "provider.configure",
                json!({
                    "provider": pname,
                    "apiKey": key_val,
                    "baseUrl": base_val,
                    "defaultModel": custom_models.first(),
                    "customModels": custom_models,
                }),
            );
            c_s.show_toast(&if is_english() {
                format!("Updated {pname} channel settings")
            } else {
                format!("已更新 {pname} 通道配置")
            });
        });
        action_row.append(&save);

        card.append(&key_e);
        card.append(&base_e);
        card.append(&models_e);
        card.append(&action_row);
        box_el.append(&card);
    }
}

fn build_project_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    _refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some(t(
        "项目与 Worktree 隔离设置",
        "Projects & Worktree Isolation",
    )));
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
    let auto_pull = Switch::new();
    auto_pull.set_active(settings.auto_pull_before_worktree);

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
    let l2 = Label::new(Some(t(
        "创建 Worktree 前自动同步远端最新提交",
        "Auto-pull latest remote commits before creating worktree",
    )));
    l2.set_xalign(0.0);
    l2.set_hexpand(true);
    r2.append(&l2);
    r2.append(&auto_pull);
    card.append(&r2);

    let save = Button::with_label(t("保存 Worktree 设置", "Save Worktree Settings"));
    save.add_css_class("milo-primary-btn");
    save.set_halign(Align::End);
    let c = ctrl.clone();
    let s_base = settings.clone();
    save.connect_clicked(move |_| {
        let mut s_next = s_base.clone();
        s_next.default_projects_root_path = root_e.text().trim().to_string();
        s_next.default_branch_prefix = prefix_e.text().trim().to_string();
        s_next.auto_init_git_on_create = auto_git.is_active();
        s_next.auto_pull_before_worktree = auto_pull.is_active();
        if let Ok(v) = serde_json::to_value(&s_next) {
            c.daemon.fire_rpc("settings.update", v);
        }
        c.state.borrow_mut().settings = s_next;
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
    head.append(&brand_emblem_widget(64, ctrl.palette().is_dark));
    let col = GtkBox::new(Orientation::Vertical, 3);
    let t_lbl = Label::new(Some("Milo Desktop for Linux"));
    t_lbl.add_css_class("milo-title-lg");
    t_lbl.set_xalign(0.0);
    let v = Label::new(Some(t(
        "版本 2.35.8 · 原生 Rust + GTK4 (Vulkan/Wayland) + Go milod",
        "Version 2.35.8 · Native Rust + GTK4 (Vulkan/Wayland) + Go milod",
    )));
    v.add_css_class("milo-secondary");
    v.set_xalign(0.0);
    col.append(&t_lbl);
    col.append(&v);
    head.append(&col);
    card.append(&head);

    let lines = [
        format!(
            "{}{} (v{})",
            t("守护进程状态：", "Daemon Status: "),
            if connected {
                t("已加密连接", "Connected (Encrypted)")
            } else {
                t("离线 / 重连中", "Offline / Reconnecting")
            },
            hi.version
        ),
        format!(
            "{}{} · ServerID {}",
            t("宿主机：", "Host: "),
            hi.name,
            hi.server_id
        ),
        format!(
            "{}{}",
            t(
                "端到端加密：Noise_NK-v2 (X25519 + ChaCha20-Poly1305) · 安全码 ",
                "End-to-End Encryption: Noise_NK-v2 (X25519 + ChaCha20-Poly1305) · Safety Code ",
            ),
            safety.as_deref().unwrap_or("—")
        ),
        t(
            "渲染引擎：GTK 4.22 Native Wayland + Cairo 矢量图标 + 50 款 Grokbot 头像矩阵",
            "Renderer: GTK4 Native Wayland + Cairo Vector Icons + 50 Grokbot Mascots",
        )
        .into(),
    ];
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
    entry.set_placeholder_text(Some(t("搜索", "Search")));
    search_bar.append(&entry);

    let clear_btn = Button::new();
    clear_btn.add_css_class("milo-icon-btn");
    clear_btn.set_child(Some(&icon_widget(MiloIcon::Close, 13, None, 1.85)));
    clear_btn.set_visible(false);
    search_bar.append(&clear_btn);

    root.append(&search_bar);

    // Scrollable 9-category pill bar + filter toggle (visible when query is non-empty)
    let tabs_strip_wrap = GtkBox::new(Orientation::Horizontal, 8);
    tabs_strip_wrap.set_visible(false);

    let filter_btn = Button::new();
    filter_btn.add_css_class("milo-pill-btn");
    tabs_strip_wrap.append(&filter_btn);

    let tabs_row = GtkBox::new(Orientation::Horizontal, 6);
    let tabs_sc = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Automatic)
        .vscrollbar_policy(gtk4::PolicyType::Never)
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

    let rebuild: Rc<dyn Fn()> = {
        let c = ctrl.clone();
        let rb = results_box.clone();
        let tr = tabs_row.clone();
        let tw = tabs_strip_wrap.clone();
        let fb = filter_btn.clone();
        let cb = clear_btn.clone();
        let en = entry.clone();
        let w = win.clone();
        let ac = active_cat.clone();
        let af = active_filters.clone();
        let rf = render_fn.clone();

        Rc::new(move || {
            clear_box(&rb);
            clear_box(&tr);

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
                    let ww = w.clone();
                    let sid = s.id.clone();
                    let qr = q_record.clone();
                    b.connect_clicked(move |_| {
                        cc.state.borrow_mut().record_recent_search(&qr);
                        ww.close();
                        cc.select_session(&sid);
                    });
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
                    let handle_lbl = Label::new(Some(&format!(
                        "@{} · {}",
                        bot.handle,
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
                            let pic = gtk4::Picture::for_filename(lp);
                            pic.set_height_request(104);
                            pic.set_can_shrink(true);
                            v.append(&pic);
                        }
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

    let rf_change = render_fn.clone();
    entry.connect_changed(move |_| {
        if let Some(f) = rf_change.borrow().as_ref() {
            f();
        }
    });

    let c_act = ctrl.clone();
    entry.connect_activate(move |e| {
        let txt = e.text().to_string();
        c_act.state.borrow_mut().record_recent_search(&txt);
    });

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
    let wc = win.clone();
    cancel.connect_clicked(move |_| wc.close());

    let confirm = Button::with_label(t("信任并配对", "Trust & Pair"));
    confirm.add_css_class("milo-primary-btn");
    let c = ctrl.clone();
    let ws = win.clone();
    confirm.connect_clicked(move |_| {
        ws.close();
        let host = gethostname_fallback();
        let c2 = c.clone();
        let rx = c
            .daemon
            .exchange_remote_pair_future(raw_uri.clone(), format!("{host} (Linux)"));
        glib::MainContext::default().spawn_local(async move {
            match rx.await {
                Ok(Ok((ex, ws_url, pinned_pk))) => {
                    if let Some(tok) = ex.device_token {
                        {
                            let mut st = c2.state.borrow_mut();
                            st.prefs.daemon_ws_url = ws_url.clone();
                            st.prefs.remote_device_token = Some(tok.clone());
                            st.prefs.remote_host_pub_key = pinned_pk.clone();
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
                        c2.show_toast(&if is_english() {
                            format!("Please approve on the target host (Code {code})")
                        } else {
                            format!("请在目标主机确认审批（验证码 {code}）")
                        });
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
        .unwrap_or_else(|| "Ubuntu".into())
}
