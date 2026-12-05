use crate::avatars::bot_avatar_widget;
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{icon_widget, provider_icon_widget, MiloIcon};
use crate::models::*;
use crate::ui::{make_scrolled_list, wrap_clamped_column, AppController};
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, Entry, Label, Orientation, ProgressBar, ScrolledWindow, Switch,
    TextView, WrapMode,
};
use serde_json::json;
use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;

struct PanelToolsDraft {
    sandbox_lang: String,
    sandbox_code: String,
    sandbox_out: String,
    http_method: String,
    http_url: String,
    http_body: String,
    http_out: String,
    llm_input: String,
    llm_out: String,
}

impl Default for PanelToolsDraft {
    fn default() -> Self {
        Self {
            sandbox_lang: "python".into(),
            sandbox_code: "import platform\nprint('Hello from', platform.node(), platform.release())"
                .into(),
            sandbox_out: String::new(),
            http_method: "GET".into(),
            http_url: String::new(),
            http_body: String::new(),
            http_out: String::new(),
            llm_input: String::new(),
            llm_out: String::new(),
        }
    }
}

thread_local! {
    static PANEL_TOOLS_DRAFT: RefCell<PanelToolsDraft> = RefCell::new(PanelToolsDraft::default());
}

pub fn build_panel_dashboard(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-panel-canvas");
    root.set_hexpand(true);
    root.set_vexpand(true);

    let sec = ctrl.state.borrow().panel_section;

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");

    let title_str = match sec {
        PanelSection::Overview => t("总览", "Overview"),
        PanelSection::Quota => t("额度与订阅", "Quota & Subscriptions"),
        PanelSection::Workspaces => t("工作台", "Workspace"),
        PanelSection::Plugins => t("扩展插件", "Extensions"),
    };
    let title = Label::new(Some(title_str));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_valign(Align::Center);
    title.set_hexpand(true);
    title.set_ellipsize(pango::EllipsizeMode::End);
    bar.append(&title);

    let search_btn = Button::new();
    search_btn.add_css_class("milo-pill-btn");
    search_btn.set_valign(Align::Center);
    let search_inner = GtkBox::new(Orientation::Horizontal, 6);
    search_inner.set_valign(Align::Center);
    search_inner.append(&icon_widget(MiloIcon::Search, 14, None, 1.85));
    let search_lbl = Label::new(Some(t("搜索", "Search")));
    search_inner.append(&search_lbl);
    search_btn.set_child(Some(&search_inner));
    let c_search = ctrl.clone();
    search_btn.connect_clicked(move |_| crate::ui::modals::open_search_modal(&c_search));
    bar.append(&search_btn);

    let ref_btn = Button::with_label(t("刷新用量", "Refresh Usage"));
    ref_btn.add_css_class("milo-pill-btn");
    ref_btn.set_valign(Align::Center);
    let c_r = ctrl.clone();
    ref_btn.connect_clicked(move |_| {
        c_r.daemon.fire_rpc("subscriptions.refresh", json!({}));
        c_r.show_toast(t("正在刷新用量…", "Refreshing usage…"));
    });
    bar.append(&ref_btn);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 18);
    body.set_margin_top(20);
    body.set_margin_bottom(28);
    body.set_hexpand(true);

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

    root.append(&make_scrolled_list(&wrap_clamped_column(&body, 860, 24)));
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
        let active_ready: Vec<&ProviderSubscription> = subs
            .iter()
            .filter(|s| s.is_enabled && (s.authenticated || s.has_api_key))
            .collect();
        let hdr = GtkBox::new(Orientation::Horizontal, 8);
        hdr.set_valign(Align::Center);
        let title = Label::new(Some(if active_ready.is_empty() {
            t("订阅通道", "Model Channels")
        } else {
            t("按需通道就绪", "On-Demand Channels Ready")
        }));
        title.add_css_class("milo-title");
        title.set_xalign(0.0);
        title.set_hexpand(true);
        hdr.append(&title);

        let count_txt = if active_ready.is_empty() {
            t("待配置", "Not Configured").to_string()
        } else if is_english() {
            format!("{} ready", active_ready.len())
        } else {
            format!("{} 个已就绪", active_ready.len())
        };
        let pill = Label::new(Some(&count_txt));
        pill.add_css_class("milo-muted");
        pill.set_valign(Align::Center);
        hdr.append(&pill);
        card.append(&hdr);

        if active_ready.is_empty() {
            let sub_hint = Label::new(Some(t("未配置通道", "No channels configured")));
            sub_hint.add_css_class("milo-muted");
            sub_hint.set_xalign(0.0);
            sub_hint.set_wrap(true);
            card.append(&sub_hint);
        } else {
            for s in active_ready.into_iter().take(4) {
                let row = GtkBox::new(Orientation::Horizontal, 10);
                row.set_valign(Align::Center);
                row.append(&provider_icon_widget(&s.provider, 16));
                let name = Label::new(Some(&s.provider));
                name.set_xalign(0.0);
                name.set_hexpand(true);
                row.append(&name);
                let tier = compact_plan_tier(&s.provider, &s.plan_label);
                let status_str = if !tier.is_empty() {
                    tier
                } else if s.has_api_key {
                    "API Key".to_string()
                } else {
                    t("按需", "On-Demand").to_string()
                };
                let st = Label::new(Some(&status_str));
                st.add_css_class("milo-muted");
                st.set_xalign(1.0);
                row.append(&st);
                card.append(&row);
            }
        }
        return card;
    }

    let hdr = GtkBox::new(Orientation::Horizontal, 8);
    hdr.set_valign(Align::Center);
    let title = Label::new(Some(t("订阅额度余量", "Subscription Quota Remaining")));
    title.add_css_class("milo-title");
    title.set_xalign(0.0);
    title.set_hexpand(true);
    hdr.append(&title);
    card.append(&hdr);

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
        if pct <= 20 {
            pb.add_css_class("milo-bar-danger");
        } else if pct <= 45 {
            pb.add_css_class("milo-bar-warn");
        }
        pb.set_width_request(112);
        pb.set_valign(Align::Center);
        let visual_frac = if pct <= 0 {
            0.0
        } else {
            (pct as f64 / 100.0).clamp(0.04, 1.0)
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
    let mp_btn = make_card(&mp_icon, t("工作台", "Workspace"));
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
    let head = Label::new(Some(t("提供商与用量", "Providers & Usage")));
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
        badge.set_valign(Align::Center);
        top.append(&badge);

        let sw = Switch::new();
        sw.set_active(s.is_enabled);
        sw.set_valign(Align::Center);
        let c_sw = ctrl.clone();
        let prov = s.provider.clone();
        sw.connect_state_set(move |sw_w, active| {
            let sw_rb = sw_w.clone();
            let c_err = c_sw.clone();
            let rx = c_sw.daemon.call_rpc_future(
                "subscriptions.toggle",
                json!({ "provider": prov, "enabled": active }),
                8,
            );
            glib::MainContext::default().spawn_local(async move {
                if let Ok(Err(e)) = rx.await {
                    sw_rb.set_state(!active);
                    sw_rb.set_active(!active);
                    c_err.show_toast(&e);
                }
            });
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
        detail.set_ellipsize(pango::EllipsizeMode::Middle);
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

    let (
        init_lang,
        init_code,
        init_sb_out,
        init_method,
        init_url,
        init_body,
        init_http_out,
        init_llm_in,
        init_llm_out,
    ) = PANEL_TOOLS_DRAFT.with(|d| {
        let d = d.borrow();
        (
            d.sandbox_lang.clone(),
            d.sandbox_code.clone(),
            d.sandbox_out.clone(),
            d.http_method.clone(),
            d.http_url.clone(),
            d.http_body.clone(),
            d.http_out.clone(),
            d.llm_input.clone(),
            d.llm_out.clone(),
        )
    });

    // 1. Code Sandbox Evaluator (sandbox.eval) with language pills & persisted code/output
    let sb_card = GtkBox::new(Orientation::Vertical, 8);
    sb_card.add_css_class("milo-card");
    let sb_title = Label::new(Some(t("代码沙盒", "Code Sandbox")));
    sb_title.add_css_class("milo-title");
    sb_title.set_xalign(0.0);
    sb_card.append(&sb_title);

    let active_lang = Rc::new(RefCell::new(init_lang));
    let lang_row = GtkBox::new(Orientation::Horizontal, 6);
    let lang_btns: Rc<RefCell<Vec<(String, Button)>>> = Rc::new(RefCell::new(Vec::new()));
    for lang in ["python", "bash", "node"] {
        let b = Button::with_label(lang);
        b.add_css_class("milo-pill-btn");
        if active_lang.borrow().eq_ignore_ascii_case(lang) {
            b.add_css_class("active");
        }
        lang_btns.borrow_mut().push((lang.into(), b.clone()));
        let al = active_lang.clone();
        let lbs = lang_btns.clone();
        let l_val = lang.to_string();
        b.connect_clicked(move |_| {
            *al.borrow_mut() = l_val.clone();
            PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().sandbox_lang = l_val.clone());
            for (k, btn) in lbs.borrow().iter() {
                if *k == l_val {
                    btn.add_css_class("active");
                } else {
                    btn.remove_css_class("active");
                }
            }
        });
        lang_row.append(&b);
    }
    sb_card.append(&lang_row);

    let code_tv = TextView::new();
    code_tv.add_css_class("milo-textarea");
    code_tv.set_monospace(true);
    code_tv.set_wrap_mode(WrapMode::WordChar);
    code_tv.buffer().set_text(&init_code);
    code_tv.buffer().connect_changed(|buf| {
        let txt = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
        PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().sandbox_code = txt);
    });
    let code_sc = ScrolledWindow::new();
    code_sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    code_sc.set_min_content_height(96);
    code_sc.set_max_content_height(200);
    code_sc.set_propagate_natural_height(true);
    code_sc.set_child(Some(&code_tv));
    sb_card.append(&code_sc);

    let sb_out = Label::new(Some(&init_sb_out));
    sb_out.add_css_class("milo-mono");
    sb_out.add_css_class("milo-secondary");
    sb_out.set_xalign(0.0);
    sb_out.set_wrap(true);
    sb_out.set_wrap_mode(pango::WrapMode::WordChar);
    sb_out.set_selectable(true);

    let run_sb = Button::with_label(t("运行代码", "Run Code"));
    run_sb.add_css_class("milo-primary-btn");
    run_sb.set_halign(Align::Start);
    let c1 = ctrl.clone();
    let al1 = active_lang.clone();
    let tv1 = code_tv.clone();
    let out1 = sb_out.clone();
    run_sb.connect_clicked(move |btn| {
        let lang = al1.borrow().clone();
        let buf = tv1.buffer();
        let code = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
        btn.set_sensitive(false);
        let btn_done = btn.clone();
        out1.set_text(t("执行中…", "Running…"));
        let out_c = out1.clone();
        let rx = c1
            .daemon
            .call_rpc_future("sandbox.eval", json!({ "language": lang, "code": code }), 20);
        glib::MainContext::default().spawn_local(async move {
            btn_done.set_sensitive(true);
            let txt = match rx.await {
                Ok(Ok(v)) => {
                    let o = v.get("output").and_then(|x| x.as_str()).unwrap_or("");
                    let e = v.get("error").and_then(|x| x.as_str()).unwrap_or("");
                    let ms = v.get("elapsedMs").and_then(|x| x.as_i64()).unwrap_or(0);
                    format!(
                        "{o}{}\n({ms}ms)",
                        if e.is_empty() {
                            String::new()
                        } else {
                            format!("\nERR: {e}")
                        }
                    )
                }
                Ok(Err(e)) => format!("{}{e}", t("失败：", "Failed: ")),
                Err(_) => t("请求取消", "Request cancelled").to_string(),
            };
            PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().sandbox_out = txt.clone());
            out_c.set_text(&txt);
        });
    });
    sb_card.append(&run_sb);
    sb_card.append(&sb_out);
    wrap.append(&sb_card);

    // 2. Quick HTTP API Tester (http.proxy) with method pills + optional JSON body
    let http_card = GtkBox::new(Orientation::Vertical, 8);
    http_card.add_css_class("milo-card");
    let ht = Label::new(Some(t("HTTP 调试", "HTTP Tester")));
    ht.add_css_class("milo-title");
    ht.set_xalign(0.0);
    http_card.append(&ht);

    let active_method = Rc::new(RefCell::new(init_method));
    let m_row = GtkBox::new(Orientation::Horizontal, 6);
    let m_btns: Rc<RefCell<Vec<(String, Button)>>> = Rc::new(RefCell::new(Vec::new()));
    for meth in ["GET", "POST", "PUT", "DELETE"] {
        let b = Button::with_label(meth);
        b.add_css_class("milo-chip-btn");
        if active_method.borrow().eq_ignore_ascii_case(meth) {
            b.add_css_class("active");
        }
        m_btns.borrow_mut().push((meth.into(), b.clone()));
        let am = active_method.clone();
        let mbs = m_btns.clone();
        let mv = meth.to_string();
        b.connect_clicked(move |_| {
            *am.borrow_mut() = mv.clone();
            PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().http_method = mv.clone());
            for (k, btn) in mbs.borrow().iter() {
                if *k == mv {
                    btn.add_css_class("active");
                } else {
                    btn.remove_css_class("active");
                }
            }
        });
        m_row.append(&b);
    }
    http_card.append(&m_row);

    let h_row = GtkBox::new(Orientation::Horizontal, 6);
    h_row.set_valign(Align::Center);
    let url_e = Entry::new();
    url_e.add_css_class("milo-entry");
    url_e.set_text(&init_url);
    url_e.set_hexpand(true);
    url_e.set_valign(Align::Center);
    url_e.set_placeholder_text(Some("https://api.github.com/zen"));
    url_e.connect_changed(|e| {
        let t_val = e.text().to_string();
        PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().http_url = t_val);
    });
    let send_h = Button::with_label(t("发送请求", "Send Request"));
    send_h.add_css_class("milo-primary-btn");
    send_h.set_valign(Align::Center);
    h_row.append(&url_e);
    h_row.append(&send_h);
    http_card.append(&h_row);

    let body_e = Entry::new();
    body_e.add_css_class("milo-entry");
    body_e.set_text(&init_body);
    body_e.set_placeholder_text(Some(t(
        "请求体（POST/PUT 可选 JSON）",
        "Request body (optional JSON for POST/PUT)",
    )));
    body_e.connect_changed(|e| {
        let t_val = e.text().to_string();
        PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().http_body = t_val);
    });
    http_card.append(&body_e);

    let http_out = Label::new(Some(&init_http_out));
    http_out.add_css_class("milo-mono");
    http_out.add_css_class("milo-secondary");
    http_out.set_xalign(0.0);
    http_out.set_wrap(true);
    http_out.set_wrap_mode(pango::WrapMode::WordChar);
    http_out.set_selectable(true);
    http_card.append(&http_out);

    let c2 = ctrl.clone();
    let am2 = active_method.clone();
    let ue2 = url_e.clone();
    let be2 = body_e.clone();
    let ho2 = http_out.clone();
    send_h.connect_clicked(move |btn| {
        let m = am2.borrow().trim().to_uppercase();
        let u = ue2.text().trim().to_string();
        let b_txt = be2.text().to_string();
        if u.is_empty() {
            return;
        }
        btn.set_sensitive(false);
        let btn_done = btn.clone();
        ho2.set_text(t("请求中…", "Requesting…"));
        let ho_c = ho2.clone();
        let mut hdrs: HashMap<String, String> = HashMap::new();
        if !b_txt.trim().is_empty() {
            hdrs.insert("Content-Type".into(), "application/json".into());
        }
        let rx = c2.daemon.call_rpc_future(
            "http.proxy",
            json!({ "method": m, "url": u, "headers": hdrs, "body": b_txt }),
            20,
        );
        glib::MainContext::default().spawn_local(async move {
            btn_done.set_sensitive(true);
            let txt = match rx.await {
                Ok(Ok(v)) => {
                    let code = v.get("statusCode").and_then(|x| x.as_i64()).unwrap_or(0);
                    let ms = v.get("elapsedMs").and_then(|x| x.as_i64()).unwrap_or(0);
                    let body = v.get("body").and_then(|x| x.as_str()).unwrap_or("");
                    let preview: String = body.chars().take(1600).collect();
                    format!("HTTP {code} ({ms}ms)\n{preview}")
                }
                Ok(Err(e)) => format!("{}{e}", t("请求失败：", "Request failed: ")),
                Err(_) => t("请求取消", "Request cancelled").to_string(),
            };
            PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().http_out = txt.clone());
            ho_c.set_text(&txt);
        });
    });
    wrap.append(&http_card);

    // 3. Quick LLM Assistant (llm.quick: Translate / Polish / Summarize)
    let llm_card = GtkBox::new(Orientation::Vertical, 8);
    llm_card.add_css_class("milo-card");
    let lt = Label::new(Some(t("翻译与润色", "Translate & Polish")));
    lt.add_css_class("milo-title");
    lt.set_xalign(0.0);
    llm_card.append(&lt);

    let in_tv = TextView::new();
    in_tv.add_css_class("milo-textarea");
    in_tv.set_wrap_mode(WrapMode::WordChar);
    in_tv.buffer().set_text(&init_llm_in);
    in_tv.buffer().connect_changed(|buf| {
        let txt = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
        PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().llm_input = txt);
    });
    let in_sc = ScrolledWindow::new();
    in_sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    in_sc.set_min_content_height(74);
    in_sc.set_max_content_height(180);
    in_sc.set_propagate_natural_height(true);
    in_sc.set_child(Some(&in_tv));
    llm_card.append(&in_sc);

    let llm_out = Label::new(Some(&init_llm_out));
    llm_out.add_css_class("milo-secondary");
    llm_out.set_xalign(0.0);
    llm_out.set_wrap(true);
    llm_out.set_wrap_mode(pango::WrapMode::WordChar);
    llm_out.set_selectable(true);

    let l_btns = GtkBox::new(Orientation::Horizontal, 8);
    for (task_id, lbl_zh, lbl_en, is_primary) in [
        ("translate", "中英互译", "Translate", true),
        ("polish", "流畅润色", "Polish", false),
        ("summarize", "精炼总结", "Summarize", false),
    ] {
        let b = Button::with_label(t(lbl_zh, lbl_en));
        b.add_css_class(if is_primary {
            "milo-primary-btn"
        } else {
            "milo-pill-btn"
        });
        let c3 = ctrl.clone();
        let tv3 = in_tv.clone();
        let lo3 = llm_out.clone();
        b.connect_clicked(move |btn| {
            let b_buf = tv3.buffer();
            let text = b_buf
                .text(&b_buf.start_iter(), &b_buf.end_iter(), false)
                .trim()
                .to_string();
            if text.is_empty() {
                return;
            }
            btn.set_sensitive(false);
            let btn_done = btn.clone();
            lo3.set_text(t("生成中…", "Generating…"));
            let lo_c = lo3.clone();
            let rx = c3.daemon.call_rpc_future(
                "llm.quick",
                json!({ "task": task_id, "input": text, "targetLang": "auto" }),
                45,
            );
            glib::MainContext::default().spawn_local(async move {
                btn_done.set_sensitive(true);
                let txt = match rx.await {
                    Ok(Ok(v)) => v.get("text").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    Ok(Err(e)) => format!("{}{e}", t("失败：", "Failed: ")),
                    Err(_) => t("请求取消", "Request cancelled").to_string(),
                };
                PANEL_TOOLS_DRAFT.with(|d| d.borrow_mut().llm_out = txt.clone());
                lo_c.set_text(&txt);
            });
        });
        l_btns.append(&b);
    }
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
        sw.connect_state_set(move |sw_w, active| {
            let sw_rb = sw_w.clone();
            let c_err = c.clone();
            let rx = c.daemon.call_rpc_future(
                "plugins.toggle",
                json!({ "pluginId": pid, "isEnabled": active }),
                8,
            );
            glib::MainContext::default().spawn_local(async move {
                if let Ok(Err(e)) = rx.await {
                    sw_rb.set_state(!active);
                    sw_rb.set_active(!active);
                    c_err.show_toast(&e);
                }
            });
            glib::Propagation::Proceed
        });
        card.append(&sw);
        wrap.append(&card);
    }

    wrap
}
