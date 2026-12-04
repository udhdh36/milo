use crate::avatars::{bot_avatar_widget, group_mosaic_avatar_widget};
use crate::i18n::{localize_dynamic, t};
use crate::icons::{icon_widget, MiloIcon};
use crate::models::*;
use crate::ui::projects_tasks;
use crate::ui::{clear_box, make_scrolled_list, AppController};
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{Align, Box as GtkBox, Button, Entry, Label, Orientation, Popover};
use serde_json::json;
use std::rc::Rc;

pub fn build_sidebar(ctrl: &Rc<AppController>) -> GtkBox {
    let active_dock = ctrl.state.borrow().active_dock;
    match active_dock {
        ActiveDock::Chat => build_chat_sidebar(ctrl),
        ActiveDock::Bot => build_bot_sidebar(ctrl),
        ActiveDock::Panel => build_panel_sidebar(ctrl),
    }
}

fn build_chat_sidebar(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-sidebar");
    root.set_width_request(256);
    root.set_vexpand(true);

    // Header: Title + New Chat button
    let header = GtkBox::new(Orientation::Horizontal, 6);
    header.add_css_class("milo-sidebar-header");
    let title = Label::new(Some(t("对话", "Chats")));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    header.append(&title);

    let new_proj_btn = Button::new();
    new_proj_btn.add_css_class("milo-icon-btn");
    new_proj_btn.set_tooltip_text(Some(t("新建项目工作区", "New Project Workspace")));
    new_proj_btn.set_child(Some(&icon_widget(MiloIcon::Folder, 16, None, 1.85)));
    let c_np = ctrl.clone();
    new_proj_btn.connect_clicked(move |_| projects_tasks::open_project_form_dialog(&c_np, None));
    header.append(&new_proj_btn);

    let new_btn = Button::new();
    new_btn.add_css_class("milo-icon-btn");
    new_btn.set_tooltip_text(Some(t("新建对话 (Ctrl+N)", "New Chat (Ctrl+N)")));
    new_btn.set_child(Some(&icon_widget(MiloIcon::NewChat, 16, None, 1.85)));
    let c_new = ctrl.clone();
    new_btn.connect_clicked(move |_| c_new.create_new_chat(None));
    header.append(&new_btn);
    root.append(&header);

    // Search + archived toggle
    let search_row = GtkBox::new(Orientation::Horizontal, 6);
    search_row.set_margin_top(8);
    search_row.set_margin_bottom(6);
    search_row.set_margin_start(10);
    search_row.set_margin_end(10);

    // Scrollable list of projects + sessions (repopulated in-place so Entry focus/IME stays intact)
    let list_box = GtkBox::new(Orientation::Vertical, 3);
    list_box.set_margin_start(8);
    list_box.set_margin_end(8);
    list_box.set_margin_bottom(12);

    let search_entry = Entry::new();
    search_entry.add_css_class("milo-entry");
    search_entry.set_placeholder_text(Some(t("筛选对话…", "Filter chats…")));
    search_entry.set_hexpand(true);
    search_entry.set_text(&ctrl.state.borrow().sidebar_search);
    let c_s = ctrl.clone();
    let lb_s = list_box.clone();
    search_entry.connect_changed(move |e| {
        c_s.state.borrow_mut().sidebar_search = e.text().to_string();
        populate_chat_sidebar_list(&c_s, &lb_s);
    });
    search_row.append(&search_entry);

    let show_arch = ctrl.state.borrow().prefs.show_archived;
    let arch_btn = Button::new();
    arch_btn.add_css_class("milo-icon-btn");
    if show_arch {
        arch_btn.add_css_class("active");
    }
    arch_btn.set_tooltip_text(Some(if show_arch {
        t("隐藏已归档对话", "Hide archived chats")
    } else {
        t("显示已归档对话", "Show archived chats")
    }));
    arch_btn.set_child(Some(&icon_widget(MiloIcon::Archive, 15, None, 1.8)));
    let c_a = ctrl.clone();
    let lb_a = list_box.clone();
    arch_btn.connect_clicked(move |btn| {
        let now_show = {
            let mut st = c_a.state.borrow_mut();
            st.prefs.show_archived = !st.prefs.show_archived;
            st.save_prefs();
            st.prefs.show_archived
        };
        if now_show {
            btn.add_css_class("active");
            btn.set_tooltip_text(Some(t("隐藏已归档对话", "Hide archived chats")));
        } else {
            btn.remove_css_class("active");
            btn.set_tooltip_text(Some(t("显示已归档对话", "Show archived chats")));
        }
        populate_chat_sidebar_list(&c_a, &lb_a);
    });
    search_row.append(&arch_btn);
    root.append(&search_row);

    populate_chat_sidebar_list(ctrl, &list_box);
    root.append(&make_scrolled_list(&list_box));
    root
}

fn populate_chat_sidebar_list(ctrl: &Rc<AppController>, list_box: &GtkBox) {
    clear_box(list_box);

    let (sessions, projects, active_sid, query, show_archived) = {
        let st = ctrl.state.borrow();
        (
            st.sessions.clone(),
            st.projects.clone(),
            st.active_session_id.clone(),
            st.sidebar_search.trim().to_lowercase(),
            st.prefs.show_archived,
        )
    };

    let matches = |s: &ChatSession| -> bool {
        if !show_archived && s.is_archived {
            return false;
        }
        if s.parent_session_id.is_some() {
            return false;
        }
        if query.is_empty() {
            return true;
        }
        s.title.to_lowercase().contains(&query)
            || s.model_name.to_lowercase().contains(&query)
            || s.provider_name.to_lowercase().contains(&query)
    };

    // Pinned sessions first
    let pinned: Vec<&ChatSession> = sessions
        .iter()
        .filter(|s| s.is_pinned && matches(s))
        .collect();
    if !pinned.is_empty() {
        let sec = Label::new(Some(t("置顶", "Pinned")));
        sec.add_css_class("milo-section-title");
        sec.set_xalign(0.0);
        list_box.append(&sec);
        for s in pinned {
            append_session_and_children(ctrl, list_box, s, &sessions, &active_sid);
        }
    }

    // Projects with their sessions
    for proj in &projects {
        let proj_sessions: Vec<&ChatSession> = sessions
            .iter()
            .filter(|s| {
                !s.is_pinned
                    && s.project_id.as_deref() == Some(proj.id.as_str())
                    && matches(s)
            })
            .collect();
        if !query.is_empty()
            && proj_sessions.is_empty()
            && !proj.name.to_lowercase().contains(&query)
        {
            continue;
        }

        let p_row = GtkBox::new(Orientation::Horizontal, 6);
        p_row.set_margin_top(6);
        let p_btn = Button::new();
        p_btn.add_css_class("milo-sidebar-row");
        p_btn.set_hexpand(true);
        let inner = GtkBox::new(Orientation::Horizontal, 6);
        inner.append(&icon_widget(
            MiloIcon::Folder,
            14,
            if proj.accent_color.is_empty() {
                None
            } else {
                Some(&proj.accent_color)
            },
            1.9,
        ));
        let plbl = Label::new(Some(&proj.name));
        plbl.add_css_class("milo-secondary");
        plbl.set_ellipsize(pango::EllipsizeMode::End);
        plbl.set_xalign(0.0);
        plbl.set_hexpand(true);
        inner.append(&plbl);
        if !proj.branch.is_empty() {
            let br = Label::new(Some(&proj.branch));
            br.add_css_class("milo-muted");
            br.set_ellipsize(pango::EllipsizeMode::End);
            br.set_max_width_chars(10);
            inner.append(&br);
        }
        p_btn.set_child(Some(&inner));
        let c_po = ctrl.clone();
        let pid_o = proj.id.clone();
        p_btn.connect_clicked(move |_| c_po.open_project_overview(&pid_o));
        p_row.append(&p_btn);

        let add_chat = Button::new();
        add_chat.add_css_class("milo-icon-btn");
        add_chat.set_tooltip_text(Some(t("在此项目中新建对话", "New chat in this project")));
        add_chat.set_child(Some(&icon_widget(MiloIcon::Plus, 13, None, 2.0)));
        let c_pc = ctrl.clone();
        let pid_c = proj.id.clone();
        add_chat.connect_clicked(move |_| c_pc.create_new_chat(Some(pid_c.clone())));
        p_row.append(&add_chat);
        list_box.append(&p_row);

        for s in proj_sessions {
            append_session_and_children(ctrl, list_box, s, &sessions, &active_sid);
        }
    }

    // Standalone sessions
    let standalone: Vec<&ChatSession> = sessions
        .iter()
        .filter(|s| !s.is_pinned && s.project_id.is_none() && matches(s))
        .collect();
    if !standalone.is_empty() {
        let sec = Label::new(Some(t("最近对话", "Recent Chats")));
        sec.add_css_class("milo-section-title");
        sec.set_xalign(0.0);
        list_box.append(&sec);
        for s in standalone {
            append_session_and_children(ctrl, list_box, s, &sessions, &active_sid);
        }
    }

    if list_box.first_child().is_none() {
        let empty = Label::new(Some(t(
            "点击右上角「新建对话」开始",
            "Click \"New Chat\" above to get started",
        )));
        empty.add_css_class("milo-muted");
        empty.set_margin_top(28);
        list_box.append(&empty);
    }
}

fn append_session_and_children(
    ctrl: &Rc<AppController>,
    container: &GtkBox,
    s: &ChatSession,
    all_sessions: &[ChatSession],
    active_sid: &str,
) {
    container.append(&build_session_row(ctrl, s, active_sid, false));
    for child in all_sessions
        .iter()
        .filter(|c| c.parent_session_id.as_deref() == Some(s.id.as_str()))
    {
        container.append(&build_session_row(ctrl, child, active_sid, true));
    }
}

fn build_session_row(
    ctrl: &Rc<AppController>,
    s: &ChatSession,
    active_sid: &str,
    is_subagent: bool,
) -> GtkBox {
    let wrap = GtkBox::new(Orientation::Horizontal, 2);
    if is_subagent {
        wrap.set_margin_start(16);
    }
    let active = s.id == active_sid;
    let btn = Button::new();
    btn.add_css_class("milo-sidebar-row");
    if active {
        btn.add_css_class("active");
    }
    btn.set_hexpand(true);

    let col = GtkBox::new(Orientation::Vertical, 2);
    let top = GtkBox::new(Orientation::Horizontal, 6);

    if is_subagent {
        top.append(&icon_widget(MiloIcon::BranchSplit, 12, None, 1.8));
    }

    let title_str = if s.title.trim().is_empty() {
        t("新对话", "New Chat").to_string()
    } else {
        localize_dynamic(&s.title)
    };
    let title = Label::new(Some(&title_str));
    title.set_xalign(0.0);
    title.set_hexpand(true);
    title.set_ellipsize(pango::EllipsizeMode::End);
    top.append(&title);

    if s.is_running {
        let badge = Label::new(Some(t("运行", "Running")));
        badge.add_css_class("milo-badge-accent");
        top.append(&badge);
    } else if s.has_unread_completion && !active {
        let dot = GtkBox::new(Orientation::Horizontal, 0);
        dot.add_css_class("milo-unread-dot");
        dot.set_valign(Align::Center);
        top.append(&dot);
    }
    col.append(&top);

    let meta = GtkBox::new(Orientation::Horizontal, 6);
    let now_ms = chrono::Utc::now().timestamp_millis();
    let sub_txt = if let Some(ref role) = s.subagent_role_badge {
        format!(
            "{} · {}",
            localize_dynamic(role),
            localize_dynamic(&s.subagent_status)
        )
    } else {
        format!(
            "{} · {}",
            s.model_name,
            format_session_sidebar_time(s, s.is_running, now_ms)
        )
    };
    let sub = Label::new(Some(&sub_txt));
    sub.add_css_class("milo-muted");
    sub.set_xalign(0.0);
    sub.set_hexpand(true);
    sub.set_ellipsize(pango::EllipsizeMode::End);
    meta.append(&sub);

    if s.diff_added > 0 || s.diff_removed > 0 {
        let diff_lbl = Label::new(Some(&format!("+{} -{}", s.diff_added, s.diff_removed)));
        diff_lbl.add_css_class("milo-muted");
        meta.append(&diff_lbl);
    }
    col.append(&meta);
    btn.set_child(Some(&col));

    let c_sel = ctrl.clone();
    let sid = s.id.clone();
    btn.connect_clicked(move |_| c_sel.select_session(&sid));
    wrap.append(&btn);

    // Quick row actions menu button
    let more_btn = Button::new();
    more_btn.add_css_class("milo-icon-btn");
    more_btn.set_valign(Align::Center);
    more_btn.set_tooltip_text(Some(t("会话操作", "Chat actions")));
    more_btn.set_child(Some(&icon_widget(MiloIcon::MoreDots, 14, None, 2.0)));
    let c_menu = ctrl.clone();
    let sess_clone = s.clone();
    more_btn.connect_clicked(move |b| {
        let pop = build_session_actions_popover(&c_menu, &sess_clone);
        pop.set_parent(b);
        pop.popup();
    });
    wrap.append(&more_btn);

    wrap
}

fn build_session_actions_popover(ctrl: &Rc<AppController>, sess: &ChatSession) -> Popover {
    let pop = Popover::new();
    pop.connect_closed(|p| p.unparent());
    let menu = GtkBox::new(Orientation::Vertical, 4);
    menu.set_width_request(160);

    // Pin / Unpin
    let pin_btn = Button::with_label(if sess.is_pinned {
        t("取消置顶", "Unpin")
    } else {
        t("置顶对话", "Pin Chat")
    });
    pin_btn.add_css_class("milo-sidebar-row");
    let c1 = ctrl.clone();
    let s1 = sess.clone();
    let p1 = pop.clone();
    pin_btn.connect_clicked(move |_| {
        p1.popdown();
        let mut next = s1.clone();
        next.is_pinned = !next.is_pinned;
        c1.upsert_session(next);
    });
    menu.append(&pin_btn);

    // Fork
    let fork_btn = Button::with_label(t("分叉此对话", "Fork Chat"));
    fork_btn.add_css_class("milo-sidebar-row");
    let c2 = ctrl.clone();
    let sid2 = sess.id.clone();
    let p2 = pop.clone();
    fork_btn.connect_clicked(move |_| {
        p2.popdown();
        c2.daemon
            .fire_rpc("chat.fork", json!({ "sourceSessionId": sid2 }));
        c2.show_toast(t("已分叉新对话", "Forked into a new chat"));
    });
    menu.append(&fork_btn);

    // Archive / Unarchive
    let arch_btn = Button::with_label(if sess.is_archived {
        t("取消归档", "Unarchive")
    } else {
        t("归档对话", "Archive Chat")
    });
    arch_btn.add_css_class("milo-sidebar-row");
    let c3 = ctrl.clone();
    let s3 = sess.clone();
    let p3 = pop.clone();
    arch_btn.connect_clicked(move |_| {
        p3.popdown();
        let mut next = s3.clone();
        next.is_archived = !next.is_archived;
        c3.upsert_session(next);
    });
    menu.append(&arch_btn);

    // Delete
    let del_btn = Button::with_label(t("删除对话", "Delete Chat"));
    del_btn.add_css_class("milo-sidebar-row");
    let c4 = ctrl.clone();
    let sid4 = sess.id.clone();
    let p4 = pop.clone();
    del_btn.connect_clicked(move |_| {
        p4.popdown();
        c4.daemon
            .fire_rpc("session.delete", json!({ "sessionId": sid4 }));
        c4.show_toast(t("已删除对话", "Chat deleted"));
    });
    menu.append(&del_btn);

    pop.set_child(Some(&menu));
    pop
}

fn build_bot_sidebar(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-sidebar");
    root.set_width_request(256);
    root.set_vexpand(true);

    let header = GtkBox::new(Orientation::Horizontal, 6);
    header.add_css_class("milo-sidebar-header");
    let title = Label::new(Some(t("助手", "Bots")));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    header.append(&title);

    let add_bot = Button::new();
    add_bot.add_css_class("milo-icon-btn");
    add_bot.set_tooltip_text(Some(t("新建助手", "New Bot")));
    add_bot.set_child(Some(&icon_widget(MiloIcon::Plus, 16, None, 1.9)));
    let c_ab = ctrl.clone();
    add_bot.connect_clicked(move |_| {
        c_ab.state.borrow_mut().bot_view_mode = BotViewMode::CreateBot;
        c_ab.refresh_stage();
    });
    header.append(&add_bot);

    let add_grp = Button::new();
    add_grp.add_css_class("milo-icon-btn");
    add_grp.set_tooltip_text(Some(t("新建团队群", "New Team Group")));
    add_grp.set_child(Some(&icon_widget(MiloIcon::Users, 16, None, 1.85)));
    let c_ag = ctrl.clone();
    add_grp.connect_clicked(move |_| {
        c_ag.state.borrow_mut().bot_view_mode = BotViewMode::CreateGroup;
        c_ag.refresh_stage();
    });
    header.append(&add_grp);
    root.append(&header);

    // Sub-tabs: Messages / Contacts
    let tabs = GtkBox::new(Orientation::Horizontal, 6);
    tabs.set_margin_top(8);
    tabs.set_margin_bottom(6);
    tabs.set_margin_start(10);
    tabs.set_margin_end(10);
    let cur_tab = ctrl.state.borrow().bot_sub_tab;
    for (tab, lbl) in [
        (BotSubTab::Messages, t("消息", "Messages")),
        (BotSubTab::Contacts, t("通讯录", "Contacts")),
    ] {
        let b = Button::with_label(lbl);
        b.add_css_class("milo-pill-btn");
        if cur_tab == tab {
            b.add_css_class("active");
        }
        b.set_hexpand(true);
        let c = ctrl.clone();
        b.connect_clicked(move |_| {
            c.state.borrow_mut().bot_sub_tab = tab;
            c.refresh_sidebar();
        });
        tabs.append(&b);
    }
    root.append(&tabs);

    let list = GtkBox::new(Orientation::Vertical, 4);
    list.set_margin_start(8);
    list.set_margin_end(8);
    list.set_margin_bottom(12);

    let (convs, bots, active_cid, is_dark) = {
        let st = ctrl.state.borrow();
        (
            st.bot_conversations.clone(),
            st.bots.clone(),
            st.active_bot_conv_id.clone(),
            st.effective_dark(),
        )
    };

    if cur_tab == BotSubTab::Messages {
        let now_ms = chrono::Utc::now().timestamp_millis();
        for conv in &convs {
            let btn = Button::new();
            btn.add_css_class("milo-sidebar-row");
            if active_cid.as_deref() == Some(conv.id.as_str()) {
                btn.add_css_class("active");
            }
            let row = GtkBox::new(Orientation::Horizontal, 10);
            if conv.kind.eq_ignore_ascii_case("GROUP") {
                let members: Vec<BotContact> = conv
                    .member_bot_ids
                    .iter()
                    .filter_map(|id| bots.iter().find(|b| &b.id == id).cloned())
                    .collect();
                row.append(&group_mosaic_avatar_widget(&members, 36, is_dark));
            } else {
                let bot = bots.iter().find(|b| b.id == conv.bot_id);
                let style = bot.map(|b| b.avatar_style.as_str()).unwrap_or("WISE_OWL");
                let col = bot.map(|b| b.avatar_color.as_str()).unwrap_or("#4F46E5");
                row.append(&bot_avatar_widget(style, col, 36, is_dark));
            }

            let meta = GtkBox::new(Orientation::Vertical, 2);
            meta.set_hexpand(true);
            let top = GtkBox::new(Orientation::Horizontal, 4);
            let conv_title = if conv.title.is_empty() {
                t("助手对话", "Bot Chat").to_string()
            } else {
                localize_dynamic(&conv.title)
            };
            let title_lbl = Label::new(Some(&conv_title));
            title_lbl.set_xalign(0.0);
            title_lbl.set_hexpand(true);
            title_lbl.set_ellipsize(pango::EllipsizeMode::End);
            top.append(&title_lbl);
            if conv.unread_count > 0 {
                let b = Label::new(Some(&conv.unread_count.to_string()));
                b.add_css_class("milo-badge-danger");
                top.append(&b);
            }
            let time_lbl = Label::new(Some(&format_bot_conv_sidebar_time(conv, now_ms)));
            time_lbl.add_css_class("milo-muted");
            top.append(&time_lbl);
            meta.append(&top);

            let last_preview = if !conv.live_status_text.is_empty() {
                localize_dynamic(&conv.live_status_text)
            } else {
                conv.messages
                    .last()
                    .map(|m| m.text.lines().next().unwrap_or("").to_string())
                    .unwrap_or_else(|| t("暂无消息", "No messages yet").into())
            };
            let sub = Label::new(Some(&last_preview));
            sub.add_css_class("milo-muted");
            sub.set_xalign(0.0);
            sub.set_ellipsize(pango::EllipsizeMode::End);
            meta.append(&sub);
            row.append(&meta);
            btn.set_child(Some(&row));

            let c = ctrl.clone();
            let cid = conv.id.clone();
            btn.connect_clicked(move |_| {
                c.open_bot_conversation(&cid);
            });
            list.append(&btn);
        }
    } else {
        for bot in &bots {
            let btn = Button::new();
            btn.add_css_class("milo-sidebar-row");
            let row = GtkBox::new(Orientation::Horizontal, 10);
            row.append(&bot_avatar_widget(&bot.avatar_style, &bot.avatar_color, 34, is_dark));
            let col = GtkBox::new(Orientation::Vertical, 2);
            col.set_hexpand(true);
            let bot_name = localize_dynamic(&bot.name);
            let name = Label::new(Some(&bot_name));
            name.set_xalign(0.0);
            name.set_ellipsize(pango::EllipsizeMode::End);
            let tag = Label::new(Some(&format!(
                "{} · {}",
                localize_dynamic(&bot.role_tag),
                bot.model
            )));
            tag.add_css_class("milo-muted");
            tag.set_xalign(0.0);
            tag.set_ellipsize(pango::EllipsizeMode::End);
            col.append(&name);
            col.append(&tag);
            row.append(&col);
            btn.set_child(Some(&row));

            let c = ctrl.clone();
            let bid = bot.id.clone();
            btn.connect_clicked(move |_| {
                {
                    let mut st = c.state.borrow_mut();
                    st.viewing_bot_profile_id = Some(bid.clone());
                    st.bot_view_mode = BotViewMode::Profile;
                }
                c.refresh_stage();
            });
            list.append(&btn);
        }
    }

    root.append(&make_scrolled_list(&list));
    root
}

fn build_panel_sidebar(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-sidebar");
    root.set_width_request(256);
    root.set_vexpand(true);

    let header = GtkBox::new(Orientation::Horizontal, 6);
    header.add_css_class("milo-sidebar-header");
    let title = Label::new(Some(t("控制面板", "Panel")));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    header.append(&title);
    root.append(&header);

    let list = GtkBox::new(Orientation::Vertical, 4);
    list.set_margin_top(10);
    list.set_margin_start(10);
    list.set_margin_end(10);

    let cur = ctrl.state.borrow().panel_section;
    let items = [
        (PanelSection::Overview, t("总览", "Overview"), MiloIcon::Panel),
        (
            PanelSection::Quota,
            t("额度与订阅", "Quota & Subscriptions"),
            MiloIcon::Usage,
        ),
        (
            PanelSection::Workspaces,
            t("工作台与工具", "Workspace & Tools"),
            MiloIcon::Drawing,
        ),
        (
            PanelSection::Plugins,
            t("扩展插件", "Extensions"),
            MiloIcon::Plugin,
        ),
    ];
    for (sec, label, ic) in items {
        let btn = Button::new();
        btn.add_css_class("milo-sidebar-row");
        if cur == sec {
            btn.add_css_class("active");
        }
        let row = GtkBox::new(Orientation::Horizontal, 10);
        row.append(&icon_widget(ic, 16, None, 1.85));
        let l = Label::new(Some(label));
        l.set_xalign(0.0);
        row.append(&l);
        btn.set_child(Some(&row));
        let c = ctrl.clone();
        btn.connect_clicked(move |_| {
            c.state.borrow_mut().panel_section = sec;
            c.refresh_all();
        });
        list.append(&btn);
    }

    root.append(&list);
    root
}
