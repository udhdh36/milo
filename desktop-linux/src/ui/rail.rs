use crate::i18n::{is_english, t};
use crate::icons::{brand_emblem_widget, icon_widget, provider_icon_widget, ring_gauge_widget, MiloIcon};
use crate::models::{
    compact_cost_usd_label, compact_plan_tier, compact_reset_countdown, compact_tokens_label,
    compact_window_label, ActiveDock, ChatSubPage, PanelSection, SettingsCategory,
};
use crate::ui::modals;
use crate::ui::AppController;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, Label, Orientation, Overlay, Popover, ProgressBar, ScrolledWindow,
};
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
        host_label,
        is_local,
        pal,
    ) = {
        let st = ctrl.state.borrow();
        let host = if !st.host_info.name.trim().is_empty() {
            st.host_info.name.trim().to_string()
        } else if let Some(rh) = st
            .prefs
            .remote_host_name
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            rh.to_string()
        } else {
            t("本机", "Local").to_string()
        };
        (
            st.active_dock,
            st.chat_sub_page,
            st.unread_chat_exists(),
            st.total_unread_bots(),
            st.quota.remaining_percent,
            st.connected,
            host,
            ctrl.daemon.is_loopback_connection(),
            ctrl.palette(),
        )
    };

    // Brand mark + connection dot at top
    let brand_ov = Overlay::new();
    let emblem = brand_emblem_widget(30, pal.is_dark);
    let conn_tooltip = if connected {
        if is_local {
            if is_english() {
                format!("Milo · Connected to local host ({host_label})")
            } else {
                format!("Milo · 已连接本机守护进程（{host_label}）")
            }
        } else if is_english() {
            format!("Milo · Connected to {host_label} (E2EE)")
        } else {
            format!("Milo · 已端到端加密连接 {host_label}")
        }
    } else {
        t("Milo · 正在连接守护进程…", "Milo · Connecting to daemon…").to_string()
    };
    emblem.set_tooltip_text(Some(&conn_tooltip));
    brand_ov.set_child(Some(&emblem));
    let conn_dot = GtkBox::new(Orientation::Horizontal, 0);
    conn_dot.set_width_request(8);
    conn_dot.set_height_request(8);
    conn_dot.set_halign(Align::End);
    conn_dot.set_valign(Align::End);
    conn_dot.add_css_class(if connected {
        "milo-conn-dot-online"
    } else {
        "milo-conn-dot-connecting"
    });
    brand_ov.add_overlay(&conn_dot);
    brand_ov.set_margin_bottom(4);
    rail.append(&brand_ov);

    // Core Dock: Chat
    let chat_active = active_dock == ActiveDock::Chat && chat_sub_page == ChatSubPage::Chat;
    let chat_btn = rail_button(
        MiloIcon::Chat,
        t("对话", "Chat"),
        chat_active,
        unread_chat,
        0,
        &pal.text_primary,
    );
    let c1 = ctrl.clone();
    chat_btn.connect_clicked(move |_| c1.select_dock(ActiveDock::Chat));
    rail.append(&chat_btn);

    // Core Dock: Bot
    let bot_active = active_dock == ActiveDock::Bot;
    let bot_btn = rail_button(
        MiloIcon::Bot,
        if unread_bots > 0 {
            t("助手（有未读）", "Bots (Unread)")
        } else {
            t("助手", "Bots")
        },
        bot_active,
        false,
        unread_bots,
        &pal.text_primary,
    );
    let c2 = ctrl.clone();
    bot_btn.connect_clicked(move |_| c2.select_dock(ActiveDock::Bot));
    rail.append(&bot_btn);

    // Core Dock: Panel
    let panel_active = active_dock == ActiveDock::Panel;
    let panel_btn = rail_button(
        MiloIcon::Panel,
        t("面板", "Panel"),
        panel_active,
        false,
        0,
        &pal.text_primary,
    );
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
    let proj_btn = rail_button(
        MiloIcon::Folder,
        t("项目", "Projects"),
        proj_active,
        false,
        0,
        &pal.text_primary,
    );
    let c4 = ctrl.clone();
    proj_btn.connect_clicked(move |_| c4.open_projects_hub());
    rail.append(&proj_btn);

    let sched_active =
        active_dock == ActiveDock::Chat && chat_sub_page == ChatSubPage::ScheduledTasks;
    let sched_btn = rail_button(
        MiloIcon::Clock,
        t("定时任务", "Scheduled Tasks"),
        sched_active,
        false,
        0,
        &pal.text_primary,
    );
    let c5 = ctrl.clone();
    sched_btn.connect_clicked(move |_| c5.open_scheduled_tasks());
    rail.append(&sched_btn);

    let search_btn = rail_button(
        MiloIcon::Search,
        t("搜索 (Ctrl+K)", "Search (Ctrl+K)"),
        false,
        false,
        0,
        &pal.text_primary,
    );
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
    quota_btn.set_tooltip_text(Some(&if is_english() {
        format!("{remaining_pct}% quota remaining · Click for subscriptions & usage")
    } else {
        format!("额度剩余 {remaining_pct}% · 点击查看订阅与用量")
    }));
    let track = if pal.is_dark {
        (1.0, 1.0, 1.0, 0.14)
    } else {
        (0.0, 0.0, 0.0, 0.12)
    };
    let ring_col = if remaining_pct <= 20 {
        &pal.danger
    } else if remaining_pct <= 45 {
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
        t("设置 (Ctrl+,)", "Settings (Ctrl+,)"),
        false,
        false,
        0,
        &pal.text_primary,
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
        b.set_margin_top(2);
        b.set_margin_end(2);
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

pub fn build_quota_window_bar(
    label: &str,
    reset_label: &str,
    remaining_percent: i32,
    enabled: bool,
) -> Overlay {
    let clamped = remaining_percent.clamp(0, 100);
    let ov = Overlay::new();
    ov.set_hexpand(true);

    let pb = ProgressBar::new();
    pb.add_css_class("milo-quota-pill");
    if enabled {
        if clamped <= 20 {
            pb.add_css_class("milo-quota-danger");
        } else if clamped <= 45 {
            pb.add_css_class("milo-quota-warn");
        }
        let frac = if clamped <= 0 {
            0.0
        } else {
            (clamped as f64 / 100.0).clamp(0.04, 1.0)
        };
        pb.set_fraction(frac);
    } else {
        pb.set_fraction(0.0);
    }
    pb.set_hexpand(true);
    ov.set_child(Some(&pb));

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_valign(Align::Center);
    row.set_margin_start(12);
    row.set_margin_end(12);

    let title_lbl = Label::new(Some(label));
    title_lbl.add_css_class(if enabled {
        "milo-quota-pill-label"
    } else {
        "milo-muted"
    });
    title_lbl.set_xalign(0.0);
    title_lbl.set_hexpand(true);
    title_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    row.append(&title_lbl);

    if !reset_label.is_empty() {
        let reset_lbl = Label::new(Some(reset_label));
        reset_lbl.add_css_class("milo-quota-pill-reset");
        row.append(&reset_lbl);
    }

    let pct_lbl = Label::new(Some(&format!("{clamped}%")));
    pct_lbl.add_css_class(if !enabled {
        "milo-muted"
    } else if clamped <= 20 {
        "milo-quota-pill-pct-danger"
    } else {
        "milo-quota-pill-pct"
    });
    pct_lbl.set_width_chars(4);
    pct_lbl.set_xalign(1.0);
    row.append(&pct_lbl);

    ov.add_overlay(&row);
    ov
}

fn build_usage_popover(ctrl: &Rc<AppController>) -> Popover {
    let pop = Popover::new();
    pop.connect_closed(|p| p.unparent());
    let body = GtkBox::new(Orientation::Vertical, 12);
    body.set_width_request(320);
    body.set_margin_top(10);
    body.set_margin_bottom(8);
    body.set_margin_start(10);
    body.set_margin_end(10);

    let subs = ctrl.state.borrow().provider_subscriptions.clone();
    let visible_subs: Vec<_> = subs.into_iter().filter(|s| s.authenticated).collect();

    let head = GtkBox::new(Orientation::Horizontal, 8);
    head.set_valign(Align::Center);
    let title = Label::new(Some(t("用量", "Usage")));
    title.add_css_class("milo-title-lg");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    head.append(&title);

    let refresh_btn = Button::new();
    refresh_btn.add_css_class("milo-icon-btn");
    refresh_btn.set_tooltip_text(Some(t("刷新用量", "Refresh usage")));
    refresh_btn.set_child(Some(&icon_widget(MiloIcon::Refresh, 15, None, 1.9)));
    let c_ref = ctrl.clone();
    let pop_ref = pop.downgrade();
    refresh_btn.connect_clicked(move |_| {
        c_ref.daemon.fire_rpc("subscriptions.refresh", json!({}));
        c_ref.show_toast(t("正在刷新用量…", "Refreshing usage…"));
        if let Some(p) = pop_ref.upgrade() {
            p.popdown();
        }
    });
    head.append(&refresh_btn);
    body.append(&head);

    if visible_subs.is_empty() {
        let empty = Label::new(Some(t("暂无已登录订阅", "No signed-in subscriptions")));
        empty.add_css_class("milo-muted");
        empty.set_xalign(0.0);
        body.append(&empty);
    } else {
        let list = GtkBox::new(Orientation::Vertical, 14);
        for s in &visible_subs {
            let group = GtkBox::new(Orientation::Vertical, 8);
            if !s.is_enabled {
                group.set_opacity(0.56);
            }

            let top = GtkBox::new(Orientation::Horizontal, 7);
            top.set_valign(Align::Center);
            top.append(&provider_icon_widget(&s.provider, 17));

            let name = Label::new(Some(&s.provider));
            name.add_css_class("milo-title");
            name.set_halign(Align::Start);
            top.append(&name);

            let tier = compact_plan_tier(&s.provider, &s.plan_label);
            if !tier.is_empty() {
                let tier_lbl = Label::new(Some(&tier));
                tier_lbl.add_css_class("milo-muted");
                tier_lbl.set_halign(Align::Start);
                top.append(&tier_lbl);
            }

            let sp = GtkBox::new(Orientation::Horizontal, 0);
            sp.set_hexpand(true);
            top.append(&sp);

            let show_bars = s.is_enabled && s.has_quota_window;
            if !show_bars {
                let summary_text = if !s.is_enabled {
                    t("已停用", "Disabled").to_string()
                } else if let Some(ref st) = s.usage_stats {
                    let m = &st.month;
                    let tok = format!("{} Tokens", compact_tokens_label(m.tokens));
                    if m.cost_usd > 0.0 || s.provider == "DeepSeek" {
                        format!("{tok} · {}", compact_cost_usd_label(m.cost_usd))
                    } else {
                        tok
                    }
                } else {
                    t("按需", "On-Demand").to_string()
                };
                let status_lbl = Label::new(Some(&summary_text));
                status_lbl.add_css_class("milo-muted");
                top.append(&status_lbl);
            }
            group.append(&top);

            if show_bars {
                let bars = GtkBox::new(Orientation::Vertical, 6);
                if !s.quota_windows.is_empty() {
                    for win in &s.quota_windows {
                        let w_label = compact_window_label(&win.id, &win.label);
                        let w_reset = compact_reset_countdown(&win.reset_label);
                        bars.append(&build_quota_window_bar(
                            &w_label,
                            &w_reset,
                            win.remaining_percent,
                            true,
                        ));
                    }
                } else {
                    let w_reset = compact_reset_countdown(&s.window_reset_label);
                    bars.append(&build_quota_window_bar(
                        t("额度", "Quota"),
                        &w_reset,
                        s.window_remaining_percent,
                        true,
                    ));
                }
                group.append(&bars);
            }
            list.append(&group);
        }

        let sc = ScrolledWindow::new();
        sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        sc.set_max_content_height(440);
        sc.set_propagate_natural_height(true);
        sc.set_child(Some(&list));
        body.append(&sc);
    }

    let sep = GtkBox::new(Orientation::Horizontal, 0);
    sep.add_css_class("milo-quota-divider");
    body.append(&sep);

    let actions = GtkBox::new(Orientation::Horizontal, 8);
    let open_panel = Button::with_label(t("额度面板", "Quota"));
    open_panel.add_css_class("milo-chip-btn");
    let c_p = ctrl.clone();
    let pop_p = pop.downgrade();
    open_panel.connect_clicked(move |_| {
        if let Some(p) = pop_p.upgrade() {
            p.popdown();
        }
        {
            let mut st = c_p.state.borrow_mut();
            st.panel_section = PanelSection::Quota;
            st.active_dock = ActiveDock::Panel;
        }
        c_p.refresh_all();
    });

    let act_sp = GtkBox::new(Orientation::Horizontal, 0);
    act_sp.set_hexpand(true);

    let open_set = Button::with_label(t("设置", "Settings"));
    open_set.add_css_class("milo-chip-btn");
    let c_s = ctrl.clone();
    let pop_s = pop.downgrade();
    open_set.connect_clicked(move |_| {
        if let Some(p) = pop_s.upgrade() {
            p.popdown();
        }
        modals::open_settings_modal(&c_s, SettingsCategory::Subscriptions);
    });

    actions.append(&open_panel);
    actions.append(&act_sp);
    actions.append(&open_set);
    body.append(&actions);

    pop.set_child(Some(&body));
    pop
}

#[cfg(test)]
mod tests {
    #[test]
    fn quota_window_bar_embeds_percentage_inside_overlay_without_empty_dash() {
        let src = include_str!("rail.rs");
        let fn_start = src
            .find("pub fn build_quota_window_bar(")
            .expect("build_quota_window_bar must exist");
        let fn_end = src[fn_start..]
            .find("fn build_usage_popover(")
            .map(|off| fn_start + off)
            .expect("build_usage_popover must follow build_quota_window_bar");
        let body = &src[fn_start..fn_end];

        assert!(
            body.contains(") -> Overlay {"),
            "build_quota_window_bar must return Overlay directly without an external percentage column"
        );
        assert!(
            body.contains("if !reset_label.is_empty()"),
            "empty reset countdown must be omitted"
        );
        assert!(
            !body.contains("\"—\""),
            "empty reset countdown must not render an em-dash placeholder"
        );
        let pct_append = body
            .find("row.append(&pct_lbl);")
            .expect("pct_lbl must be appended inside inner row");
        let overlay_add = body
            .find("ov.add_overlay(&row);")
            .expect("row must be overlaid on progress bar");
        assert!(
            pct_append < overlay_add,
            "percentage label must be embedded inside overlay row"
        );
    }
}
