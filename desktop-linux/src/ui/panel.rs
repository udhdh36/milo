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
        PanelSection::Overview => "面板总览",
        PanelSection::Quota => "额度与订阅",
        PanelSection::Workspaces => "工作台与实用工具",
        PanelSection::Plugins => "扩展插件",
    };
    let title = Label::new(Some(title_str));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    bar.append(&title);

    let ref_btn = Button::with_label("刷新订阅");
    ref_btn.add_css_class("milo-pill-btn");
    let c_r = ctrl.clone();
    ref_btn.connect_clicked(move |_| {
        c_r.daemon.fire_rpc("subscriptions.refresh", json!({}));
        c_r.show_toast("正在刷新本地 CLI 订阅探测…");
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
    let (quota, host_info, safety) = {
        let st = ctrl.state.borrow();
        (st.quota.clone(), st.host_info.clone(), st.safety_code.clone())
    };
    let card = GtkBox::new(Orientation::Vertical, 10);
    card.add_css_class("milo-hero-card");

    let top = GtkBox::new(Orientation::Horizontal, 8);
    let plan = Label::new(Some(&format!(
        "Milo 算力与本地通道 · {}",
        if host_info.name.is_empty() {
            "Ubuntu Host"
        } else {
            &host_info.name
        }
    )));
    plan.add_css_class("milo-title");
    plan.set_xalign(0.0);
    plan.set_hexpand(true);
    top.append(&plan);

    if let Some(code) = safety {
        let fp = Label::new(Some(&format!("E2EE {code}")));
        fp.add_css_class("milo-badge-success");
        top.append(&fp);
    }
    card.append(&top);

    let big = Label::new(Some(&format!("{}% 综合可用额度", quota.remaining_percent)));
    big.add_css_class("milo-hero-title");
    big.set_xalign(0.0);
    card.append(&big);

    let pb = ProgressBar::new();
    pb.add_css_class("milo-progress");
    pb.set_fraction((quota.remaining_percent as f64 / 100.0).clamp(0.0, 1.0));
    card.append(&pb);

    let meta = Label::new(Some(&format!(
        "平台：{} ({}) · 监听：{} · Tailscale 节点：{}",
        host_info.platform,
        host_info.os_kind,
        host_info.listen_addr,
        host_info
            .tailscale_endpoints
            .first()
            .map(|s| s.as_str())
            .unwrap_or("未检测到")
    )));
    meta.add_css_class("milo-hero-muted");
    meta.set_xalign(0.0);
    card.append(&meta);

    card
}

fn build_quick_entries_section(ctrl: &Rc<AppController>) -> GtkBox {
    let wrap = GtkBox::new(Orientation::Vertical, 10);
    let head = Label::new(Some("快捷入口"));
    head.add_css_class("milo-title");
    head.set_xalign(0.0);
    wrap.append(&head);

    let (proj_count, active_tasks, total_tasks) = {
        let st = ctrl.state.borrow();
        let active = st.scheduled_tasks.iter().filter(|t| t.is_enabled).count();
        (st.projects.len(), active, st.scheduled_tasks.len())
    };
    let proj_sub = if proj_count == 0 {
        "管理项目与代码仓库".to_string()
    } else {
        format!("{proj_count} 个项目 · 工作区总览")
    };
    let task_sub = format!("{active_tasks} 个运行中 · 共 {total_tasks} 个");

    let row1 = GtkBox::new(Orientation::Horizontal, 10);
    row1.set_homogeneous(true);
    let row2 = GtkBox::new(Orientation::Horizontal, 10);
    row2.set_homogeneous(true);

    let make_card = |icon: MiloIcon, title: &str, subtitle: &str| -> Button {
        let btn = Button::new();
        btn.add_css_class("milo-card-flat");
        let inner = GtkBox::new(Orientation::Horizontal, 10);
        inner.set_margin_top(6);
        inner.set_margin_bottom(6);
        inner.set_margin_start(6);
        inner.set_margin_end(6);
        inner.append(&icon_widget(icon, 18, None, 1.85));
        let col = GtkBox::new(Orientation::Vertical, 2);
        col.set_hexpand(true);
        let t = Label::new(Some(title));
        t.add_css_class("milo-title");
        t.set_xalign(0.0);
        let s = Label::new(Some(subtitle));
        s.add_css_class("milo-muted");
        s.set_xalign(0.0);
        col.append(&t);
        col.append(&s);
        inner.append(&col);
        btn.set_child(Some(&inner));
        btn
    };

    let proj_btn = make_card(MiloIcon::Folder, "项目", &proj_sub);
    let c_proj = ctrl.clone();
    proj_btn.connect_clicked(move |_| c_proj.open_projects_hub());
    row1.append(&proj_btn);

    let chief_btn = make_card(MiloIcon::Sparkle, "幕僚长", "多引擎总控与任务派发");
    let c_chief = ctrl.clone();
    chief_btn.connect_clicked(move |_| c_chief.open_chief_conversation());
    row1.append(&chief_btn);

    let task_btn = make_card(MiloIcon::Clock, "定时任务", &task_sub);
    let c_task = ctrl.clone();
    task_btn.connect_clicked(move |_| c_task.open_scheduled_tasks());
    row2.append(&task_btn);

    let mp_btn = make_card(MiloIcon::MiniProgram, "小程序与工具", "轻工具集合 · 即用即走");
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
    let head = Label::new(Some("本地 CLI 与 API 订阅通道"));
    head.add_css_class("milo-title");
    head.set_xalign(0.0);
    wrap.append(&head);

    let subs = ctrl.state.borrow().provider_subscriptions.clone();
    for s in subs {
        let card = GtkBox::new(Orientation::Vertical, 6);
        card.add_css_class("milo-card-flat");

        let top = GtkBox::new(Orientation::Horizontal, 8);
        top.append(&provider_icon_widget(&s.provider, 18));
        let lbl = Label::new(Some(&format!("{} · {}", s.provider, s.cli_label)));
        lbl.add_css_class("milo-title");
        lbl.set_xalign(0.0);
        lbl.set_hexpand(true);
        top.append(&lbl);

        let badge = Label::new(Some(if s.authenticated {
            "已认证"
        } else if s.has_api_key {
            "API Key"
        } else if s.installed {
            "已安装未登录"
        } else {
            "未安装"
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
            "{} · {} {}",
            s.plan_label,
            s.version_label.as_deref().unwrap_or(""),
            s.binary_path.as_deref().unwrap_or("")
        )));
        detail.add_css_class("milo-muted");
        detail.set_xalign(0.0);
        card.append(&detail);

        if s.has_quota_window {
            let pb = ProgressBar::new();
            pb.add_css_class("milo-progress");
            pb.set_fraction((s.window_remaining_percent as f64 / 100.0).clamp(0.0, 1.0));
            card.append(&pb);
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
    let sb_title = Label::new(Some("代码沙盒即时执行（Python / Bash / Node）"));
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

    let run_sb = Button::with_label("运行代码");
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
        out1.set_text("执行中…");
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
                Ok(Err(e)) => out_c.set_text(&format!("失败：{e}")),
                Err(_) => out_c.set_text("请求取消"),
            }
        });
    });
    sb_card.append(&run_sb);
    sb_card.append(&sb_out);
    wrap.append(&sb_card);

    // 2. Quick HTTP API Tester (http.proxy)
    let http_card = GtkBox::new(Orientation::Vertical, 8);
    http_card.add_css_class("milo-card");
    let ht = Label::new(Some("HTTP 接口调试（经由守护进程代理）"));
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
    let send_h = Button::with_label("发送请求");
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
        ho2.set_text("请求中…");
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
                Ok(Err(e)) => ho_c.set_text(&format!("请求失败：{e}")),
                Err(_) => ho_c.set_text("请求取消"),
            }
        });
    });
    wrap.append(&http_card);

    // 3. Quick LLM Assistant (llm.quick)
    let llm_card = GtkBox::new(Orientation::Vertical, 8);
    llm_card.add_css_class("milo-card");
    let lt = Label::new(Some("AI 速译与润色"));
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
    let tr_btn = Button::with_label("中英互译");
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
        lo3.set_text("生成中…");
        let lo_c = lo3.clone();
        let rx = c3.daemon.call_rpc_future(
            "llm.quick",
            json!({ "task": "translate", "input": text, "targetLang": "auto" }),
            45,
        );
        glib::MainContext::default().spawn_local(async move {
            match rx.await {
                Ok(Ok(v)) => {
                    let t = v.get("text").and_then(|x| x.as_str()).unwrap_or("");
                    lo_c.set_text(t);
                }
                Ok(Err(e)) => lo_c.set_text(&format!("失败：{e}")),
                Err(_) => lo_c.set_text("请求取消"),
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
    let head = Label::new(Some("扩展插件"));
    head.add_css_class("milo-title");
    head.set_xalign(0.0);
    wrap.append(&head);

    let plugins = ctrl.state.borrow().plugins.clone();
    if plugins.is_empty() {
        let em = Label::new(Some("暂无已注册扩展插件"));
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
        let nm = Label::new(Some(&p.name));
        nm.add_css_class("milo-title");
        nm.set_xalign(0.0);
        let desc = Label::new(Some(&p.description));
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
