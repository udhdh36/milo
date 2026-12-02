use crate::crypto::PairingOffer;
use crate::daemon::ConnectionConfig;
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
        .title("偏好设置")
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
            (SettingsCategory::Appearance, "外观与排版", MiloIcon::ThemeToggle),
            (SettingsCategory::Execution, "默认模型与权限", MiloIcon::Sparkle),
            (SettingsCategory::Hosts, "连接手机与宿主机", MiloIcon::Devices),
            (SettingsCategory::Subscriptions, "CLI 订阅与通道", MiloIcon::Usage),
            (SettingsCategory::ProjectManagement, "项目与 Worktree", MiloIcon::Folder),
            (SettingsCategory::About, "关于 Milo", MiloIcon::Code),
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
            SettingsCategory::Appearance => build_appearance_settings(&ctrl_c, &content_c, trigger),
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
    refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some("外观与排版"));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    box_el.append(&h);

    let (mode, effective_dark, preset, custom_hex, scale) = {
        let st = ctrl.state.borrow();
        (
            st.prefs.theme_mode,
            st.effective_dark(),
            st.prefs.theme_color_preset,
            st.prefs.custom_theme_color_hex.clone(),
            st.prefs.chat_font_scale,
        )
    };

    // Theme mode
    let card1 = GtkBox::new(Orientation::Vertical, 10);
    card1.add_css_class("milo-card-flat");
    let l1 = Label::new(Some("外观模式（Porcelain 瓷白 / Obsidian 曜黑）"));
    l1.add_css_class("milo-title");
    l1.set_xalign(0.0);
    card1.append(&l1);

    let mode_row = GtkBox::new(Orientation::Horizontal, 8);
    for (m, lbl) in [
        (ThemeMode::SYSTEM, "跟随系统"),
        (ThemeMode::LIGHT, "浅色 · 瓷白"),
        (ThemeMode::DARK, "深色 · 曜黑"),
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

    if mode == ThemeMode::SYSTEM {
        let follow_hint = Label::new(Some(if effective_dark {
            "已开启跟随系统，当前系统外观：深色 · 曜黑"
        } else {
            "已开启跟随系统，当前系统外观：浅色 · 瓷白"
        }));
        follow_hint.add_css_class("milo-muted");
        follow_hint.set_xalign(0.0);
        card1.append(&follow_hint);
    }

    // Theme color presets
    let l2 = Label::new(Some("主题色预设"));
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
        let apply = Button::with_label("应用色值");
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
                c.show_toast("请输入合法 7 位十六进制色值（如 #2563EB）");
            }
        });
        row.append(&hex_e);
        row.append(&apply);
        card1.append(&row);
    }

    // Chat Font Scale
    let l3 = Label::new(Some("对话字号"));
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
    let h = Label::new(Some("默认模型与执行权限"));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    box_el.append(&h);

    let (settings, catalog) = {
        let st = ctrl.state.borrow();
        (st.settings.clone(), st.model_catalog.clone())
    };

    let card = GtkBox::new(Orientation::Vertical, 12);
    card.add_css_class("milo-card-flat");

    let l_perm = Label::new(Some("新建对话默认权限模式"));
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

    let l_mid = Label::new(Some("生成中再次发送消息的行为"));
    l_mid.add_css_class("milo-title");
    l_mid.set_xalign(0.0);
    card.append(&l_mid);

    let m_row = GtkBox::new(Orientation::Horizontal, 6);
    for (code, lbl) in [("QUEUE", "排队等待本轮结束"), ("STEER", "实时插队引导")] {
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

    let l_mod = Label::new(Some("默认主力模型"));
    l_mod.add_css_class("milo-title");
    l_mod.set_xalign(0.0);
    card.append(&l_mod);

    for m in catalog.iter().take(8) {
        let b = Button::new();
        b.add_css_class("milo-sidebar-row");
        if settings.default_model_name == m.name && settings.default_provider_name == m.provider {
            b.add_css_class("active");
        }
        let r = GtkBox::new(Orientation::Horizontal, 8);
        r.append(&provider_icon_widget(&m.provider, 15));
        let lbl = Label::new(Some(&format!("{} · {} ({})", m.name, m.provider, m.tag)));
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
            c.show_toast(&format!("已设置默认模型：{name}"));
            rm();
        });
        card.append(&b);
    }

    box_el.append(&card);
}

fn build_hosts_settings(
    ctrl: &Rc<AppController>,
    box_el: &GtkBox,
    _win: &Window,
    refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some("连接手机与多机协同"));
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
        let placeholder = Label::new(Some("等待守护进程生成配对二维码…"));
        placeholder.add_css_class("milo-muted");
        qr_card.append(&placeholder);
    }

    let info_col = GtkBox::new(Orientation::Vertical, 8);
    info_col.set_hexpand(true);
    let t = Label::new(Some("扫码免密安全配对（10 分钟有效）"));
    t.add_css_class("milo-title");
    t.set_xalign(0.0);
    info_col.append(&t);

    let desc = Label::new(Some(
        "使用 Milo 手机端扫描二维码即可建立端到端加密（Noise_NK-v2）直连。刷新二维码或撤销设备将立即作废旧令牌。",
    ));
    desc.add_css_class("milo-secondary");
    desc.set_wrap(true);
    desc.set_xalign(0.0);
    info_col.append(&desc);

    if !hi.tailscale_endpoints.is_empty() {
        let ts = Label::new(Some(&format!(
            "Tailscale 节点：{}",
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
    let copy_uri = Button::with_label("复制配对链接");
    copy_uri.add_css_class("milo-primary-btn");
    let c1 = ctrl.clone();
    let u1 = offer_uri.clone();
    copy_uri.connect_clicked(move |_| {
        if !u1.is_empty() {
            c1.copy_to_clipboard(&u1, "已复制加密配对链接");
        }
    });

    let rotate_btn = Button::with_label("刷新二维码");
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
                    c3.show_toast("已轮换配对令牌并作废旧二维码");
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
    let ap_lbl = Label::new(Some("新设备连接需在本机点「允许」审批"));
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
    let dt = Label::new(Some(&format!(
        "已配对 / 待审批设备（{}）",
        hi.paired_devices.len()
    )));
    dt.add_css_class("milo-title");
    dt.set_xalign(0.0);
    dev_card.append(&dt);

    if hi.paired_devices.is_empty() {
        let em = Label::new(Some("尚无外部配对设备"));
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
                "{} · 指纹 {}",
                d.remote_addr.as_deref().unwrap_or("—"),
                d.safety_fingerprint.as_deref().unwrap_or("—")
            )));
            sub.add_css_class("milo-muted");
            sub.set_xalign(0.0);
            col.append(&nl);
            col.append(&sub);
            row.append(&col);

            if d.status.eq_ignore_ascii_case("PENDING") {
                let ok_b = Button::with_label("允许");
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
                let rv_b = Button::with_label("撤销");
                rv_b.add_css_class("milo-chip-btn");
                let cr = ctrl.clone();
                let did = d.device_id.clone();
                rv_b.connect_clicked(move |_| {
                    cr.daemon
                        .fire_rpc("device.revoke", json!({ "deviceId": did }));
                    cr.show_toast("已撤销设备令牌");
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
    let nt = Label::new(Some("公网隧道与远程宿主机切换"));
    nt.add_css_class("milo-title");
    nt.set_xalign(0.0);
    net_card.append(&nt);

    let tun_row = GtkBox::new(Orientation::Horizontal, 8);
    let tun_lbl = Label::new(Some(&format!(
        "Cloudflare 隧道：{} {}",
        hi.tunnel_status.as_deref().unwrap_or("未开启"),
        hi.tunnel_url.as_deref().unwrap_or("")
    )));
    tun_lbl.add_css_class("milo-secondary");
    tun_lbl.set_xalign(0.0);
    tun_lbl.set_hexpand(true);
    tun_lbl.set_ellipsize(pango::EllipsizeMode::End);
    tun_row.append(&tun_lbl);

    let start_tun = Button::with_label("启动隧道");
    start_tun.add_css_class("milo-pill-btn");
    let c_ts = ctrl.clone();
    start_tun.connect_clicked(move |_| {
        c_ts.daemon.fire_rpc("tunnel.start", json!({}));
        c_ts.show_toast("正在启动 Cloudflare Quick Tunnel…");
    });
    let stop_tun = Button::with_label("停止");
    stop_tun.add_css_class("milo-chip-btn");
    let c_tp = ctrl.clone();
    stop_tun.connect_clicked(move |_| {
        c_tp.daemon.fire_rpc("tunnel.stop", json!({}));
        c_tp.show_toast("已停止隧道");
    });
    tun_row.append(&start_tun);
    tun_row.append(&stop_tun);
    net_card.append(&tun_row);

    let cur_lbl = Label::new(Some(&format!(
        "当前连接端点：{current_ws}{}",
        safety
            .as_deref()
            .map(|s| format!(" · 安全指纹 {s}"))
            .unwrap_or_default()
    )));
    cur_lbl.add_css_class("milo-mono");
    cur_lbl.add_css_class("milo-muted");
    cur_lbl.set_xalign(0.0);
    net_card.append(&cur_lbl);

    let remote_row = GtkBox::new(Orientation::Horizontal, 6);
    let remote_e = Entry::new();
    remote_e.add_css_class("milo-entry");
    remote_e.set_placeholder_text(Some("粘贴 milo://pair#offer=... 或远程 Tailscale 地址"));
    remote_e.set_hexpand(true);

    let conn_btn = Button::with_label("配对连接");
    conn_btn.add_css_class("milo-primary-btn");
    let c_rem = ctrl.clone();
    let re_c = remote_e.clone();
    conn_btn.connect_clicked(move |_| {
        let input = re_c.text().trim().to_string();
        if input.is_empty() {
            return;
        }
        let host_label = gethostname_fallback();
        c_rem.show_toast("正在与远程宿主机交换配对凭证…");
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
                            c2.show_toast("远程宿主机配对成功，已切换连接！");
                            return;
                        }
                    }
                    if ex.pending_approval {
                        let code = ex.approval_code.unwrap_or_default();
                        c2.show_toast(&format!(
                            "请在目标宿主机点「允许」（验证码：{code}）"
                        ));
                    } else {
                        c2.show_toast(&format!(
                            "配对失败：{}",
                            ex.error.unwrap_or_else(|| "被拒绝".into())
                        ));
                    }
                }
                Ok(Err(e)) => c2.show_toast(&e),
                Err(_) => {}
            }
        });
    });

    let local_btn = Button::with_label("切回本机");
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
        c_loc.show_toast("已切换回本机 Ubuntu 守护进程");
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
    _refresh_modal: Rc<dyn Fn()>,
) {
    let h = Label::new(Some("CLI 订阅与 API 通道配置"));
    h.add_css_class("milo-title-lg");
    h.set_xalign(0.0);
    box_el.append(&h);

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
        top.append(&provider_icon_widget(prov_name, 16));
        let tl = Label::new(Some(prov_name));
        tl.add_css_class("milo-title");
        tl.set_xalign(0.0);
        tl.set_hexpand(true);
        top.append(&tl);
        if let Some(s) = sub {
            let b = Label::new(Some(if s.authenticated {
                "CLI 已登录"
            } else if s.has_api_key {
                "已配 API Key"
            } else if s.installed {
                "CLI 已安装"
            } else {
                "仅 API 模式"
            }));
            b.add_css_class(if s.authenticated || s.has_api_key {
                "milo-badge-success"
            } else {
                "milo-badge"
            });
            top.append(&b);
        }
        card.append(&top);

        let key_e = PasswordEntry::new();
        key_e.set_show_peek_icon(true);
        key_e.set_placeholder_text(Some(if cfg.map(|c| c.has_api_key).unwrap_or(false) {
            "已保存 API Key（留空保持不变）"
        } else {
            "API Key（可选，留空优先使用本地 CLI 登录态）"
        }));

        let base_e = Entry::new();
        base_e.add_css_class("milo-entry");
        base_e.set_placeholder_text(Some("自定义 Base URL（可选）"));
        if let Some(u) = cfg.and_then(|c| c.base_url.as_deref()) {
            base_e.set_text(u);
        }

        let models_e = Entry::new();
        models_e.add_css_class("milo-entry");
        models_e.set_placeholder_text(Some("自定义模型列表（逗号分隔，可选）"));
        if let Some(c) = cfg {
            if !c.custom_models.is_empty() {
                models_e.set_text(&c.custom_models.join(", "));
            }
        }

        let action_row = GtkBox::new(Orientation::Horizontal, 8);
        action_row.set_halign(Align::End);

        if cfg.map(|c| c.has_api_key).unwrap_or(false) {
            let clear_key = Button::with_label("清除已存 Key");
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
                c_clr.show_toast(&format!("已清除 {pname_clr} 的已保存 API Key"));
            });
            action_row.append(&clear_key);
        }

        let save = Button::with_label("保存通道配置");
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
            c_s.show_toast(&format!("已更新 {pname} 通道配置"));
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
    let h = Label::new(Some("项目与 Worktree 隔离设置"));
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

    card.append(&Label::new(Some("默认项目根目录")));
    card.append(&root_e);
    card.append(&Label::new(Some("默认 Worktree 分支前缀")));
    card.append(&prefix_e);

    let r1 = GtkBox::new(Orientation::Horizontal, 8);
    let l1 = Label::new(Some("创建项目时自动初始化 Git 仓库"));
    l1.set_xalign(0.0);
    l1.set_hexpand(true);
    r1.append(&l1);
    r1.append(&auto_git);
    card.append(&r1);

    let r2 = GtkBox::new(Orientation::Horizontal, 8);
    let l2 = Label::new(Some("创建 Worktree 前自动同步远端最新提交"));
    l2.set_xalign(0.0);
    l2.set_hexpand(true);
    r2.append(&l2);
    r2.append(&auto_pull);
    card.append(&r2);

    let save = Button::with_label("保存 Worktree 设置");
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
        c.show_toast("已保存项目与 Worktree 设置");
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
    head.append(&brand_emblem_widget(64));
    let col = GtkBox::new(Orientation::Vertical, 3);
    let t = Label::new(Some("Milo Desktop for Linux"));
    t.add_css_class("milo-title-lg");
    t.set_xalign(0.0);
    let v = Label::new(Some("版本 2.35.2 · 原生 Rust + GTK4 (Vulkan/Wayland) + Go milod"));
    v.add_css_class("milo-secondary");
    v.set_xalign(0.0);
    col.append(&t);
    col.append(&v);
    head.append(&col);
    card.append(&head);

    let lines = [
        format!(
            "守护进程状态：{} (v{})",
            if connected { "已加密连接" } else { "离线 / 重连中" },
            hi.version
        ),
        format!("宿主机：{} · ServerID {}", hi.name, hi.server_id),
        format!(
            "端到端加密：Noise_NK-v2 (X25519 + ChaCha20-Poly1305) · 安全码 {}",
            safety.as_deref().unwrap_or("—")
        ),
        "渲染引擎：GTK 4.22 Native Wayland + Cairo 矢量图标 + 50 款 Grokbot 头像矩阵".into(),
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
// Global Search Modal (Ctrl+K)
// ============================================================================

pub fn open_search_modal(ctrl: &Rc<AppController>) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title("全局搜索")
        .default_width(560)
        .default_height(460)
        .build();
    win.add_css_class("milo-window");

    let root = GtkBox::new(Orientation::Vertical, 10);
    root.set_margin_top(14);
    root.set_margin_bottom(14);
    root.set_margin_start(14);
    root.set_margin_end(14);

    let entry = Entry::new();
    entry.add_css_class("milo-entry");
    entry.set_placeholder_text(Some("搜索对话、消息内容、项目、助手或定时任务…"));
    root.append(&entry);

    let results_box = GtkBox::new(Orientation::Vertical, 4);
    root.append(&make_scrolled_list(&results_box));
    win.set_child(Some(&root));

    let populate = {
        let c = ctrl.clone();
        let rb = results_box.clone();
        let w = win.clone();
        Rc::new(move |query: String| {
            clear_box(&rb);
            let q = query.trim().to_lowercase();
            let (sessions, projects, bots) = {
                let st = c.state.borrow();
                (st.sessions.clone(), st.projects.clone(), st.bots.clone())
            };

            for s in sessions
                .iter()
                .filter(|s| {
                    q.is_empty()
                        || s.title.to_lowercase().contains(&q)
                        || s.messages.iter().any(|m| m.text.to_lowercase().contains(&q))
                })
                .take(12)
            {
                let b = Button::new();
                b.add_css_class("milo-sidebar-row");
                let r = GtkBox::new(Orientation::Horizontal, 8);
                r.append(&icon_widget(MiloIcon::Chat, 14, None, 1.8));
                let l = Label::new(Some(&s.title));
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

            for p in projects
                .iter()
                .filter(|p| q.is_empty() || p.name.to_lowercase().contains(&q))
                .take(6)
            {
                let b = Button::new();
                b.add_css_class("milo-sidebar-row");
                let r = GtkBox::new(Orientation::Horizontal, 8);
                r.append(&icon_widget(MiloIcon::Folder, 14, None, 1.8));
                let l = Label::new(Some(&format!("项目 · {}", p.name)));
                l.set_xalign(0.0);
                r.append(&l);
                b.set_child(Some(&r));
                let cc = c.clone();
                let ww = w.clone();
                let pid = p.id.clone();
                b.connect_clicked(move |_| {
                    ww.close();
                    cc.open_project_overview(&pid);
                });
                rb.append(&b);
            }

            for bot in bots
                .iter()
                .filter(|b| q.is_empty() || b.name.to_lowercase().contains(&q))
                .take(6)
            {
                let b = Button::new();
                b.add_css_class("milo-sidebar-row");
                let r = GtkBox::new(Orientation::Horizontal, 8);
                r.append(&icon_widget(MiloIcon::Bot, 14, None, 1.8));
                let l = Label::new(Some(&format!("助手 · {} ({})", bot.name, bot.role_tag)));
                l.set_xalign(0.0);
                r.append(&l);
                b.set_child(Some(&r));
                let cc = c.clone();
                let ww = w.clone();
                let bid = bot.id.clone();
                b.connect_clicked(move |_| {
                    ww.close();
                    {
                        let mut st = cc.state.borrow_mut();
                        st.active_dock = ActiveDock::Bot;
                        st.viewing_bot_profile_id = Some(bid.clone());
                        st.bot_view_mode = BotViewMode::Profile;
                    }
                    cc.refresh_all();
                });
                rb.append(&b);
            }
        })
    };

    populate(String::new());
    let pop_c = populate.clone();
    entry.connect_changed(move |e| pop_c(e.text().to_string()));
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
        .title("确认连接远程宿主机")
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
        .unwrap_or("中继节点");
    let pk_prefix: String = offer.pk.chars().take(14).collect();

    let msg = Label::new(Some(&format!(
        "目标主机：{host_name}\n节点：{ep}\n公钥指纹前缀：{pk_prefix}…\n\n仅在你信任此宿主机时确认配对。"
    )));
    msg.set_wrap(true);
    msg.set_xalign(0.0);
    bx.append(&msg);

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_halign(Align::End);
    let cancel = Button::with_label("取消");
    cancel.add_css_class("milo-pill-btn");
    let wc = win.clone();
    cancel.connect_clicked(move |_| wc.close());

    let confirm = Button::with_label("信任并配对");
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
                        c2.show_toast("已安全连接到远程宿主机");
                    } else if ex.pending_approval {
                        c2.show_toast(&format!(
                            "请在目标主机确认审批（验证码 {}）",
                            ex.approval_code.unwrap_or_default()
                        ));
                    }
                }
                Ok(Err(e)) => c2.show_toast(&format!("配对失败：{e}")),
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
