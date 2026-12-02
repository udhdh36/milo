use crate::icons::{brand_emblem_widget, icon_widget, ring_gauge_widget, MiloIcon};
use crate::models::{ActiveDock, ChatSubPage, PanelSection, SettingsCategory};
use crate::ui::modals;
use crate::ui::AppController;
use gtk4::prelude::*;
use gtk4::{Align, Box as GtkBox, Button, Label, Orientation, Overlay, Popover, ProgressBar};
use serde_json::json;
use std::rc::Rc;

pub fn build_rail(ctrl: &Rc<AppController>) -> GtkBox {
    let rail = GtkBox::new(Orientation::Vertical, 6);
    rail.add_css_class("milo-rail");
    rail.set_width_request(52);
    rail.set_vexpand(true);

    let (
        active_dock,
        chat_sub_page,
        unread_chat,
        unread_bots,
        remaining_pct,
        connected,
        pal,
    ) = {
        let st = ctrl.state.borrow();
        (
            st.active_dock,
            st.chat_sub_page,
            st.unread_chat_exists(),
            st.total_unread_bots(),
            st.quota.remaining_percent,
            st.connected,
            ctrl.palette(),
        )
    };

    // Brand mark + connection dot at top
    let brand_ov = Overlay::new();
    let emblem = brand_emblem_widget(30);
    emblem.set_tooltip_text(Some(if connected {
        "Milo · 已加密连接本地守护进程"
    } else {
        "Milo · 正在连接守护进程…"
    }));
    brand_ov.set_child(Some(&emblem));
    let conn_dot = GtkBox::new(Orientation::Horizontal, 0);
    conn_dot.set_width_request(8);
    conn_dot.set_height_request(8);
    conn_dot.set_halign(Align::End);
    conn_dot.set_valign(Align::End);
    conn_dot.add_css_class(if connected {
        "milo-badge-success"
    } else {
        "milo-badge-warning"
    });
    brand_ov.add_overlay(&conn_dot);
    brand_ov.set_margin_bottom(4);
    rail.append(&brand_ov);

    // Core Dock: Chat
    let chat_active = active_dock == ActiveDock::Chat && chat_sub_page == ChatSubPage::Chat;
    let chat_btn = rail_button(
        MiloIcon::Chat,
        "对话",
        chat_active,
        unread_chat,
        0,
        &pal.accent,
    );
    let c1 = ctrl.clone();
    chat_btn.connect_clicked(move |_| c1.select_dock(ActiveDock::Chat));
    rail.append(&chat_btn);

    // Core Dock: Bot
    let bot_active = active_dock == ActiveDock::Bot;
    let bot_btn = rail_button(
        MiloIcon::Bot,
        if unread_bots > 0 {
            "助手（有未读）"
        } else {
            "助手"
        },
        bot_active,
        false,
        unread_bots,
        &pal.accent,
    );
    let c2 = ctrl.clone();
    bot_btn.connect_clicked(move |_| c2.select_dock(ActiveDock::Bot));
    rail.append(&bot_btn);

    // Core Dock: Panel
    let panel_active = active_dock == ActiveDock::Panel;
    let panel_btn = rail_button(MiloIcon::Panel, "面板", panel_active, false, 0, &pal.accent);
    let c3 = ctrl.clone();
    panel_btn.connect_clicked(move |_| c3.select_dock(ActiveDock::Panel));
    rail.append(&panel_btn);

    // Divider
    let sep = GtkBox::new(Orientation::Horizontal, 0);
    sep.add_css_class("milo-rail-sep");
    rail.append(&sep);

    // Quick workspace shortcuts: Projects Hub, Scheduled Tasks, Search
    let proj_active = active_dock == ActiveDock::Chat
        && (chat_sub_page == ChatSubPage::ProjectsHub || chat_sub_page == ChatSubPage::ProjectOverview);
    let proj_btn = rail_button(MiloIcon::Folder, "项目工作区", proj_active, false, 0, &pal.accent);
    let c4 = ctrl.clone();
    proj_btn.connect_clicked(move |_| c4.open_projects_hub());
    rail.append(&proj_btn);

    let sched_active =
        active_dock == ActiveDock::Chat && chat_sub_page == ChatSubPage::ScheduledTasks;
    let sched_btn = rail_button(MiloIcon::Clock, "定时任务", sched_active, false, 0, &pal.accent);
    let c5 = ctrl.clone();
    sched_btn.connect_clicked(move |_| c5.open_scheduled_tasks());
    rail.append(&sched_btn);

    let search_btn = rail_button(MiloIcon::Search, "全局搜索 (Ctrl+K)", false, false, 0, &pal.accent);
    let c6 = ctrl.clone();
    search_btn.connect_clicked(move |_| modals::open_search_modal(&c6));
    rail.append(&search_btn);

    // Spacer
    let spacer = GtkBox::new(Orientation::Vertical, 0);
    spacer.set_vexpand(true);
    rail.append(&spacer);

    // Bottom: Quota Ring Button with live Popover
    let quota_btn = Button::new();
    quota_btn.add_css_class("milo-rail-btn");
    quota_btn.set_tooltip_text(Some(&format!(
        "额度剩余 {}% · 点击查看订阅与用量",
        remaining_pct
    )));
    let track = if pal.is_dark {
        (1.0, 1.0, 1.0, 0.14)
    } else {
        (0.0, 0.0, 0.0, 0.12)
    };
    let ring_col = if remaining_pct <= 15 {
        &pal.danger
    } else if remaining_pct <= 35 {
        &pal.warning
    } else {
        &pal.accent
    };
    quota_btn.set_child(Some(&ring_gauge_widget(
        (remaining_pct as f64 / 100.0).clamp(0.0, 1.0),
        22,
        ring_col,
        track,
    )));
    let c_q = ctrl.clone();
    quota_btn.connect_clicked(move |btn| {
        let pop = build_usage_popover(&c_q);
        pop.set_parent(btn);
        pop.set_position(gtk4::PositionType::Right);
        pop.popup();
    });
    rail.append(&quota_btn);

    // Bottom: Settings Button
    let settings_btn = rail_button(
        MiloIcon::Settings,
        "偏好设置 (Ctrl+,)",
        false,
        false,
        0,
        &pal.accent,
    );
    let c7 = ctrl.clone();
    settings_btn.connect_clicked(move |_| {
        modals::open_settings_modal(&c7, SettingsCategory::Appearance);
    });
    rail.append(&settings_btn);

    rail
}

fn rail_button(
    icon: MiloIcon,
    tooltip: &str,
    active: bool,
    dot: bool,
    badge_count: i32,
    accent_hex: &str,
) -> Button {
    let btn = Button::new();
    btn.add_css_class("milo-rail-btn");
    if active {
        btn.add_css_class("active");
    }
    btn.set_tooltip_text(Some(tooltip));

    let ov = Overlay::new();
    let ic = icon_widget(
        icon,
        19,
        if active { Some(accent_hex) } else { None },
        if active { 2.0 } else { 1.75 },
    );
    ov.set_child(Some(&ic));

    if badge_count > 0 {
        let txt = if badge_count > 99 {
            "99+".into()
        } else {
            badge_count.to_string()
        };
        let b = Label::new(Some(&txt));
        b.add_css_class("milo-badge-danger");
        b.set_halign(Align::End);
        b.set_valign(Align::Start);
        ov.add_overlay(&b);
    } else if dot {
        let d = GtkBox::new(Orientation::Horizontal, 0);
        d.add_css_class("milo-unread-dot");
        d.set_halign(Align::End);
        d.set_valign(Align::Start);
        d.set_margin_top(4);
        d.set_margin_end(4);
        ov.add_overlay(&d);
    }

    btn.set_child(Some(&ov));
    btn
}

fn build_usage_popover(ctrl: &Rc<AppController>) -> Popover {
    let pop = Popover::new();
    pop.connect_closed(|p| p.unparent());
    let body = GtkBox::new(Orientation::Vertical, 10);
    body.set_width_request(280);
    body.set_margin_top(6);
    body.set_margin_bottom(6);
    body.set_margin_start(6);
    body.set_margin_end(6);

    let (quota, subs, host_name, safety) = {
        let st = ctrl.state.borrow();
        (
            st.quota.clone(),
            st.provider_subscriptions.clone(),
            if st.host_info.name.is_empty() {
                "本机守护进程".into()
            } else {
                st.host_info.name.clone()
            },
            st.safety_code.clone(),
        )
    };

    let head = GtkBox::new(Orientation::Horizontal, 8);
    let title = Label::new(Some("用量与通道状态"));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    head.append(&title);

    let refresh_btn = Button::new();
    refresh_btn.add_css_class("milo-icon-btn");
    refresh_btn.set_tooltip_text(Some("刷新订阅探测"));
    refresh_btn.set_child(Some(&icon_widget(MiloIcon::Refresh, 14, None, 1.9)));
    let c_ref = ctrl.clone();
    let pop_ref = pop.clone();
    refresh_btn.connect_clicked(move |_| {
        c_ref.daemon.fire_rpc("subscriptions.refresh", json!({}));
        c_ref.show_toast("正在刷新 CLI 通道与额度…");
        pop_ref.popdown();
    });
    head.append(&refresh_btn);
    body.append(&head);

    let sub_info = Label::new(Some(&format!(
        "{} · {}% 剩余{}",
        host_name,
        quota.remaining_percent,
        safety
            .as_deref()
            .map(|s| format!(" · E2EE {s}"))
            .unwrap_or_default()
    )));
    sub_info.add_css_class("milo-muted");
    sub_info.set_xalign(0.0);
    body.append(&sub_info);

    for s in subs.iter().take(5) {
        let row = GtkBox::new(Orientation::Vertical, 3);
        let top = GtkBox::new(Orientation::Horizontal, 6);
        let name = Label::new(Some(&format!("{} ({})", s.provider, s.cli_label)));
        name.add_css_class("milo-secondary");
        name.set_halign(Align::Start);
        name.set_hexpand(true);
        top.append(&name);

        let badge = Label::new(Some(if s.authenticated {
            "已就绪"
        } else if s.installed {
            "未登录"
        } else {
            "未安装"
        }));
        badge.add_css_class(if s.authenticated {
            "milo-badge-success"
        } else {
            "milo-badge"
        });
        top.append(&badge);
        row.append(&top);

        if s.has_quota_window {
            let pb = ProgressBar::new();
            pb.add_css_class("milo-progress");
            pb.set_fraction((s.window_remaining_percent as f64 / 100.0).clamp(0.0, 1.0));
            row.append(&pb);
        }
        body.append(&row);
    }

    let actions = GtkBox::new(Orientation::Horizontal, 8);
    actions.set_margin_top(4);
    let open_panel = Button::with_label("完整面板");
    open_panel.add_css_class("milo-pill-btn");
    open_panel.set_hexpand(true);
    let c_p = ctrl.clone();
    let pop_p = pop.clone();
    open_panel.connect_clicked(move |_| {
        pop_p.popdown();
        {
            let mut st = c_p.state.borrow_mut();
            st.panel_section = PanelSection::Quota;
            st.active_dock = ActiveDock::Panel;
        }
        c_p.refresh_all();
    });

    let open_set = Button::with_label("通道设置");
    open_set.add_css_class("milo-primary-btn");
    open_set.set_hexpand(true);
    let c_s = ctrl.clone();
    let pop_s = pop.clone();
    open_set.connect_clicked(move |_| {
        pop_s.popdown();
        modals::open_settings_modal(&c_s, SettingsCategory::Subscriptions);
    });

    actions.append(&open_panel);
    actions.append(&open_set);
    body.append(&actions);

    pop.set_child(Some(&body));
    pop
}
