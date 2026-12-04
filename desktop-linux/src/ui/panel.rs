use crate::avatars::bot_avatar_widget;
use crate::i18n::{localize_dynamic, t};
use crate::icons::{icon_widget, provider_icon_widget, MiloIcon};
use crate::models::*;
use crate::ui::{make_scrolled_list, AppController};
use gtk4::glib;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, Entry, Label, Orientation, ProgressBar, Switch, TextView,
    WrapMode,
};
use serde_json::json;
use std::collections::HashMap;
use std::rc::Rc;

pub fn build_panel_dashboard(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-canvas");
    root.set_hexpand(true);
    root.set_vexpand(true);

    let sec = ctrl.state.borrow().panel_section;

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let sb = Button::new();
    sb.add_css_class("milo-icon-btn");
    sb.set_child(Some(&icon_widget(MiloIcon::PanelLeft, 17, None, 1.85)));
    let c_sb = ctrl.clone();
    sb.connect_clicked(move |_| c_sb.toggle_sidebar());
    bar.append(&sb);

    let title_str = match sec {
        PanelSection::Overview => t("面板总览", "Panel Overview"),
        PanelSection::Quota => t("额度与订阅", "Quota & Subscriptions"),
        PanelSection::Workspaces => t("工作台与实用工具", "Workspace & Tools"),
        PanelSection::Plugins => t("扩展插件", "Extensions"),
    };
    let title = Label::new(Some(title_str));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    bar.append(&title);

    let search_btn = Button::new();
    search_btn.add_css_class("milo-pill-btn");
    let search_inner = GtkBox::new(Orientation::Horizontal, 6);
    search_inner.set_valign(Align::Center);
    search_inner.append(&icon_widget(MiloIcon::Search, 14, None, 1.85));
    let search_lbl = Label::new(Some(t("搜索", "Search")));
    search_inner.append(&search_lbl);
    search_btn.set_child(Some(&search_inner));
    let c_search = ctrl.clone();
    search_btn.connect_clicked(move |_| crate::ui::modals::open_search_modal(&c_search));
    bar.append(&search_btn);

    let ref_btn = Button::with_label(t("刷新订阅", "Refresh Subscriptions"));
    ref_btn.add_css_class("milo-pill-btn");
    let c_r = ctrl.clone();
    ref_btn.connect_clicked(move |_| {
        c_r.daemon.fire_rpc("subscriptions.refresh", json!({}));
        c_r.show_toast(t(
            "正在刷新本地 CLI 订阅探测…",
            "Refreshing local CLI subscriptions…",
        ));
    });
    bar.append(&ref_btn);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 18);
    body.set_margin_top(20);
    body.set_margin_bottom(28);
    body.set_margin_start(28);
    body.set_margin_end(28);
    body.set_width_request(780);
    body.set_halign(Align::Center);

    match sec {
        PanelSection::Overview => {
            body.append(&build_hero_quota_card(ctrl));
            body.append(&build_quick_entries_section(ctrl));
            body.append(&build_subscriptions_cards(ctrl));
            body.append(&build_plugins_section(ctrl));
        }
        PanelSection::Quota => {
            body.append(&build_hero_quota_card(ctrl));
            body.append(&build_subscriptions_cards(ctrl));
        }
        PanelSection::Workspaces => {
            body.append(&build_tools_workspace(ctrl));
        }
        PanelSection::Plugins => {
            body.append(&build_plugins_section(ctrl));
        }
    }

    root.append(&make_scrolled_list(&body));
    root
}

fn build_hero_quota_card(ctrl: &Rc<AppController>) -> GtkBox {
    let subs = ctrl.state.borrow().provider_subscriptions.clone();
    let card = GtkBox::new(Orientation::Vertical, 10);
    card.add_css_class("milo-hero-card");

    let windowed: Vec<&ProviderSubscription> = subs
        .iter()
        .filter(|s| s.is_enabled && s.authenticated && s.has_quota_window)
        .collect();

    if windowed.is_empty() {
        let enabled_ready = subs.iter().any(|s| s.is_enabled && s.authenticated);
        let label = Label::new(Some(if enabled_ready {
            t("按需通道", "On-Demand")
        } else {
            t("订阅详情", "Subscriptions")
        }));
        label.set_xalign(0.0);
        card.append(&label);
        return card;
    }

    for s in windowed {
        let pct = s.weekly_remaining_percent();
        let row = GtkBox::new(Orientation::Horizontal, 10);
        row.set_valign(Align::Center);

        row.append(&provider_icon_widget(&s.provider, 16));

        let name = Label::new(Some(&s.provider));
        name.set_xalign(0.0);
        name.set_hexpand(true);
        row.append(&name);

        let pb = ProgressBar::new();
        pb.add_css_class("milo-progress");
        pb.set_width_request(112);
        pb.set_valign(Align::Center);
        let visual_frac = if pct <= 0 {
            0.0
        } else {
            (pct as f64 / 100.0).clamp(0.08, 1.0)
        };
        pb.set_fraction(visual_frac);
        row.append(&pb);

        let pct_lbl = Label::new(Some(&format!("{pct}%")));
        pct_lbl.set_width_chars(4);
        pct_lbl.set_xalign(1.0);
        row.append(&pct_lbl);

        card.append(&row);
    }

    card
}

fn build_quick_entries_section(ctrl: &Rc<AppController>) -> GtkBox {
    let wrap = GtkBox::new(Orientation::Vertical, 10);
    let head = Label::new(Some(t("快捷入口", "Quick Actions")));
    head.add_css_class("milo-title");
    head.set_xalign(0.0);
    wrap.append(&head);

    let (chief_style, chief_color, is_dark) = {
        let st = ctrl.state.borrow();
        let (style, color) = st.chief_avatar_style_and_color();
        (style, color, st.effective_dark())
    };

    let row1 = GtkBox::new(Orientation::Horizontal, 10);
    row1.set_homogeneous(true);
    let row2 = GtkBox::new(Orientation::Horizontal, 10);
    row2.set_homogeneous(true);

    fn make_card(leading: &impl IsA<gtk4::Widget>, title: &str) -> Button {
        let btn = Button::new();
        btn.add_css_class("milo-card-flat");
        let inner = GtkBox::new(Orientation::Horizontal, 10);
        inner.set_margin_top(6);
        inner.set_margin_bottom(6);
        inner.set_margin_start(6);
        inner.set_margin_end(6);
        inner.set_valign(Align::Center);
        inner.append(leading);
        let t_lbl = Label::new(Some(title));
        t_lbl.add_css_class("milo-title");
        t_lbl.set_xalign(0.0);
        t_lbl.set_hexpand(true);
        t_lbl.set_valign(Align::Center);
        inner.append(&t_lbl);
        btn.set_child(Some(&inner));
        btn
    }

    let proj_icon = icon_widget(MiloIcon::Folder, 18, None, 1.85);
    let proj_btn = make_card(&proj_icon, t("项目", "Projects"));
    let c_proj = ctrl.clone();
    proj_btn.connect_clicked(move |_| c_proj.open_projects_hub());
    row1.append(&proj_btn);

    let chief_avatar = bot_avatar_widget(&chief_style, &chief_color, 26, is_dark);
    let chief_btn = make_card(&chief_avatar, t("幕僚长", "Chief of Staff"));
    let c_chief = ctrl.clone();
    chief_btn.connect_clicked(move |_| c_chief.open_chief_conversation());
    row1.append(&chief_btn);

    let task_icon = icon_widget(MiloIcon::Clock, 18, None, 1.85);
    let task_btn = make_card(&task_icon, t("定时任务", "Scheduled Tasks"));
    let c_task = ctrl.clone();
    task_btn.connect_clicked(move |_| c_task.open_scheduled_tasks());
    row2.append(&task_btn);

    let mp_icon = icon_widget(MiloIcon::MiniProgram, 18, None, 1.85);
    let mp_btn = make_card(&mp_icon, t("小程序与工具", "Mini Apps & Tools"));
    let c_mp = ctrl.clone();
    mp_btn.connect_clicked(move |_| {
        c_mp.state.borrow_mut().panel_section = PanelSection::Workspaces;
        c_mp.refresh_all();
    });
    row2.append(&mp_btn);

    wrap.append(&row1);
    wrap.append(&row2);
    wrap
}

fn build_subscriptions_cards(ctrl: &Rc<AppController>) -> GtkBox {
    let wrap = GtkBox::new(Orientation::Vertical, 10);
    let head = Label::new(Some(t(
        "本地 CLI 与 API 订阅通道",
        "Local CLI & API Subscriptions",
    )));
    head.add_css_class("milo-title");
    head.set_xalign(0.0);
    wrap.append(&head);

    let subs = ctrl.state.borrow().provider_subscriptions.clone();
    for s in subs {
        let card = GtkBox::new(Orientation::Vertical, 6);
        card.add_css_class("milo-card-flat");

        let top = GtkBox::new(Orientation::Horizontal, 8);
        top.set_valign(Align::Center);
        top.append(&provider_icon_widget(&s.provider, 18));
        let lbl = Label::new(Some(&s.provider));
        lbl.add_css_class("milo-title");
        lbl.set_xalign(0.0);
        top.append(&lbl);

        let tier = compact_plan_tier(&s.provider, &s.plan_label);
        if !tier.is_empty() {
            let tier_lbl = Label::new(Some(&tier));
            tier_lbl.add_css_class("milo-muted");
            tier_lbl.set_xalign(0.0);
            top.append(&tier_lbl);
        }

        let sp = GtkBox::new(Orientation::Horizontal, 0);
        sp.set_hexpand(true);
        top.append(&sp);

        let badge = Label::new(Some(if s.authenticated {
            if s.has_quota_window {
                t("已认证", "Authenticated")
            } else {
                t("按需", "On-Demand")
            }
        } else if s.has_api_key {
            "API Key"
        } else if s.installed {
            t("已安装未登录", "Installed (Signed Out)")
        } else {
            t("未安装", "Not Installed")
        }));
        badge.add_css_class(if s.authenticated || s.has_api_key {
            "milo-badge-success"
        } else {
            "milo-badge"
        });
        top.append(&badge);

        let sw = Switch::new();
        sw.set_active(s.is_enabled);
        let c_sw = ctrl.clone();
        let prov = s.provider.clone();
        sw.connect_state_set(move |_, active| {
            c_sw.daemon.fire_rpc(
                "subscriptions.toggle",
                json!({ "provider": prov, "enabled": active }),
            );
            glib::Propagation::Proceed
        });
        top.append(&sw);
        card.append(&top);

        let detail = Label::new(Some(&format!(
            "{} {}",
            localize_dynamic(&s.cli_label),
            s.binary_path.as_deref().unwrap_or("")
        )));
        detail.add_css_class("milo-muted");
        detail.set_xalign(0.0);
        card.append(&detail);

        if s.authenticated && s.has_quota_window {
            if !s.quota_windows.is_empty() {
                let bars = GtkBox::new(Orientation::Vertical, 6);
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
                card.append(&bars);
            } else {
                let w_reset = compact_reset_countdown(&s.window_reset_label);
                card.append(&crate::ui::rail::build_quota_window_bar(
                    t("额度", "Quota"),
                    &w_reset,
                    s.window_remaining_percent,
                    s.is_enabled,
                ));
            }
        }
        wrap.append(&card);
    }

    wrap
}

fn build_tools_workspace(ctrl: &Rc<AppController>) -> GtkBox {
    let wrap = GtkBox::new(Orientation::Vertical, 16);

    // 1. Code Sandbox Evaluator (sandbox.eval)
    let sb_card = GtkBox::new(Orientation::Vertical, 8);
    sb_card.add_css_class("milo-card");
    let sb_title = Label::new(Some(t(
        "代码沙盒即时执行（Python / Bash / Node）",
        "Code Sandbox (Python / Bash / Node)",
    )));
    sb_title.add_css_class("milo-title");
    sb_title.set_xalign(0.0);
    sb_card.append(&sb_title);

    let lang_e = Entry::new();
    lang_e.add_css_class("milo-entry");
    lang_e.set_text("python");
    sb_card.append(&lang_e);

    let code_tv = TextView::new();
    code_tv.add_css_class("milo-textarea");
    code_tv.set_monospace(true);
    code_tv.set_height_request(95);
    code_tv
        .buffer()
        .set_text("import platform\nprint('Hello from', platform.node(), platform.release())");
    sb_card.append(&code_tv);

    let sb_out = Label::new(Some(""));
    sb_out.add_css_class("milo-mono");
    sb_out.add_css_class("milo-secondary");
    sb_out.set_xalign(0.0);
    sb_out.set_wrap(true);
    sb_out.set_selectable(true);

    let run_sb = Button::with_label(t("运行代码", "Run Code"));
    run_sb.add_css_class("milo-primary-btn");
    run_sb.set_halign(Align::Start);
    let c1 = ctrl.clone();
    let le1 = lang_e.clone();
    let tv1 = code_tv.clone();
    let out1 = sb_out.clone();
    run_sb.connect_clicked(move |_| {
        let lang = le1.text().trim().to_string();
        let buf = tv1.buffer();
        let code = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
        out1.set_text(t("执行中…", "Running…"));
        let out_c = out1.clone();
        let rx = c1
            .daemon
            .call_rpc_future("sandbox.eval", json!({ "language": lang, "code": code }), 20);
        glib::MainContext::default().spawn_local(async move {
            match rx.await {
                Ok(Ok(v)) => {
                    let o = v.get("output").and_then(|x| x.as_str()).unwrap_or("");
                    let e = v.get("error").and_then(|x| x.as_str()).unwrap_or("");
                    let ms = v.get("elapsedMs").and_then(|x| x.as_i64()).unwrap_or(0);
                    out_c.set_text(&format!(
                        "{o}{}\n({ms}ms)",
                        if e.is_empty() {
                            String::new()
                        } else {
                            format!("\nERR: {e}")
                        }
                    ));
                }
                Ok(Err(e)) => out_c.set_text(&format!("{}{e}", t("失败：", "Failed: "))),
                Err(_) => out_c.set_text(t("请求取消", "Request cancelled")),
            }
        });
    });
    sb_card.append(&run_sb);
    sb_card.append(&sb_out);
    wrap.append(&sb_card);

    // 2. Quick HTTP API Tester (http.proxy)
    let http_card = GtkBox::new(Orientation::Vertical, 8);
    http_card.add_css_class("milo-card");
    let ht = Label::new(Some(t(
        "HTTP 接口调试（经由守护进程代理）",
        "HTTP API Tester (via Daemon Proxy)",
    )));
    ht.add_css_class("milo-title");
    ht.set_xalign(0.0);
    http_card.append(&ht);

    let h_row = GtkBox::new(Orientation::Horizontal, 6);
    let method_e = Entry::new();
    method_e.add_css_class("milo-entry");
    method_e.set_width_chars(7);
    method_e.set_text("GET");
    let url_e = Entry::new();
    url_e.add_css_class("milo-entry");
    url_e.set_hexpand(true);
    url_e.set_placeholder_text(Some("https://api.github.com/zen"));
    let send_h = Button::with_label(t("发送请求", "Send Request"));
    send_h.add_css_class("milo-primary-btn");
    h_row.append(&method_e);
    h_row.append(&url_e);
    h_row.append(&send_h);
    http_card.append(&h_row);

    let http_out = Label::new(Some(""));
    http_out.add_css_class("milo-mono");
    http_out.add_css_class("milo-secondary");
    http_out.set_xalign(0.0);
    http_out.set_wrap(true);
    http_out.set_selectable(true);
    http_card.append(&http_out);

    let c2 = ctrl.clone();
    let me2 = method_e.clone();
    let ue2 = url_e.clone();
    let ho2 = http_out.clone();
    send_h.connect_clicked(move |_| {
        let m = me2.text().trim().to_uppercase();
        let u = ue2.text().trim().to_string();
        if u.is_empty() {
            return;
        }
        ho2.set_text(t("请求中…", "Requesting…"));
        let ho_c = ho2.clone();
        let hdrs: HashMap<String, String> = HashMap::new();
        let rx = c2.daemon.call_rpc_future(
            "http.proxy",
            json!({ "method": m, "url": u, "headers": hdrs, "body": "" }),
            20,
        );
        glib::MainContext::default().spawn_local(async move {
            match rx.await {
                Ok(Ok(v)) => {
                    let code = v.get("statusCode").and_then(|x| x.as_i64()).unwrap_or(0);
                    let ms = v.get("elapsedMs").and_then(|x| x.as_i64()).unwrap_or(0);
                    let body = v.get("body").and_then(|x| x.as_str()).unwrap_or("");
                    let preview: String = body.chars().take(1200).collect();
                    ho_c.set_text(&format!("HTTP {code} ({ms}ms)\n{preview}"));
                }
                Ok(Err(e)) => ho_c.set_text(&format!("{}{e}", t("请求失败：", "Request failed: "))),
                Err(_) => ho_c.set_text(t("请求取消", "Request cancelled")),
            }
        });
    });
    wrap.append(&http_card);

    // 3. Quick LLM Assistant (llm.quick)
    let llm_card = GtkBox::new(Orientation::Vertical, 8);
    llm_card.add_css_class("milo-card");
    let lt = Label::new(Some(t("AI 速译与润色", "AI Quick Translate & Polish")));
    lt.add_css_class("milo-title");
    lt.set_xalign(0.0);
    llm_card.append(&lt);

    let in_tv = TextView::new();
    in_tv.add_css_class("milo-textarea");
    in_tv.set_wrap_mode(WrapMode::WordChar);
    in_tv.set_height_request(70);
    llm_card.append(&in_tv);

    let llm_out = Label::new(Some(""));
    llm_out.add_css_class("milo-secondary");
    llm_out.set_xalign(0.0);
    llm_out.set_wrap(true);
    llm_out.set_selectable(true);

    let l_btns = GtkBox::new(Orientation::Horizontal, 8);
    let tr_btn = Button::with_label(t("中英互译", "Translate"));
    tr_btn.add_css_class("milo-primary-btn");
    let c3 = ctrl.clone();
    let tv3 = in_tv.clone();
    let lo3 = llm_out.clone();
    tr_btn.connect_clicked(move |_| {
        let b = tv3.buffer();
        let text = b.text(&b.start_iter(), &b.end_iter(), false).trim().to_string();
        if text.is_empty() {
            return;
        }
        lo3.set_text(t("生成中…", "Generating…"));
        let lo_c = lo3.clone();
        let rx = c3.daemon.call_rpc_future(
            "llm.quick",
            json!({ "task": "translate", "input": text, "targetLang": "auto" }),
            45,
        );
        glib::MainContext::default().spawn_local(async move {
            match rx.await {
                Ok(Ok(v)) => {
                    let txt = v.get("text").and_then(|x| x.as_str()).unwrap_or("");
                    lo_c.set_text(txt);
                }
                Ok(Err(e)) => lo_c.set_text(&format!("{}{e}", t("失败：", "Failed: "))),
                Err(_) => lo_c.set_text(t("请求取消", "Request cancelled")),
            }
        });
    });

    l_btns.append(&tr_btn);
    llm_card.append(&l_btns);
    llm_card.append(&llm_out);
    wrap.append(&llm_card);

    wrap
}

fn build_plugins_section(ctrl: &Rc<AppController>) -> GtkBox {
    let wrap = GtkBox::new(Orientation::Vertical, 10);
    let head = Label::new(Some(t("扩展插件", "Extensions")));
    head.add_css_class("milo-title");
    head.set_xalign(0.0);
    wrap.append(&head);

    let plugins = ctrl.state.borrow().plugins.clone();
    if plugins.is_empty() {
        let em = Label::new(Some(t(
            "暂无已注册扩展插件",
            "No extensions registered yet",
        )));
        em.add_css_class("milo-muted");
        em.set_xalign(0.0);
        wrap.append(&em);
        return wrap;
    }

    for p in plugins {
        let card = GtkBox::new(Orientation::Horizontal, 10);
        card.add_css_class("milo-card-flat");
        let col = GtkBox::new(Orientation::Vertical, 2);
        col.set_hexpand(true);
        let p_name = localize_dynamic(&p.name);
        let p_desc = localize_dynamic(&p.description);
        let nm = Label::new(Some(&p_name));
        nm.add_css_class("milo-title");
        nm.set_xalign(0.0);
        let desc = Label::new(Some(&p_desc));
        desc.add_css_class("milo-muted");
        desc.set_xalign(0.0);
        desc.set_wrap(true);
        col.append(&nm);
        col.append(&desc);
        card.append(&col);

        let sw = Switch::new();
        sw.set_active(p.is_enabled);
        sw.set_valign(Align::Center);
        let c = ctrl.clone();
        let pid = p.id.clone();
        sw.connect_state_set(move |_, active| {
            c.daemon.fire_rpc(
                "plugins.toggle",
                json!({ "pluginId": pid, "isEnabled": active }),
            );
            glib::Propagation::Proceed
        });
        card.append(&sw);
        wrap.append(&card);
    }

    wrap
}
