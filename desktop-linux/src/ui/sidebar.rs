use crate::avatars::{bot_avatar_widget, group_mosaic_avatar_widget};
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{icon_widget, MiloIcon};
use crate::models::*;
use crate::ui::projects_tasks;
use crate::ui::{attach_escape_to_close, clear_box, make_scrolled_list, AppController};
use gtk4::gdk;
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, Entry, HeaderBar, Label, Orientation, Overlay, Popover,
    ScrolledWindow, Window,
};
use serde_json::json;
use std::cell::{Cell, RefCell};
use std::rc::Rc;
use std::time::Duration;

/// Lightweight sidebar projection of `ChatSession` (zero `Vec<ChatMessage>` cloning!).
struct SidebarSessionMeta {
    id: String,
    title: String,
    project_id: Option<String>,
    parent_session_id: Option<String>,
    provider_name: String,
    model_name: String,
    is_pinned: bool,
    is_archived: bool,
    is_locked: bool,
    is_running: bool,
    has_unread_completion: bool,
    subagent_role_badge: Option<String>,
    subagent_status: String,
    diff_added: i32,
    diff_removed: i32,
    sidebar_time: String,
}

/// Lightweight sidebar projection of `BotConversation` (zero full bubble-history cloning!).
struct SidebarBotConvMeta {
    id: String,
    title: String,
    kind: String,
    bot_id: String,
    member_bot_ids: Vec<String>,
    is_muted: bool,
    unread_count: i32,
    sidebar_time: String,
    last_preview: String,
}

thread_local! {
    static CHAT_SIDEBAR_SCROLL_Y: Cell<f64> = const { Cell::new(0.0) };
    static BOT_SIDEBAR_SCROLL_Y: Cell<f64> = const { Cell::new(0.0) };
}

fn attach_scroll_persistence(sc: &ScrolledWindow, is_bot: bool) {
    let vadj = sc.vadjustment();
    vadj.connect_value_changed(move |adj| {
        let v = adj.value();
        if is_bot {
            BOT_SIDEBAR_SCROLL_Y.with(|c| c.set(v));
        } else {
            CHAT_SIDEBAR_SCROLL_Y.with(|c| c.set(v));
        }
    });
    let saved = if is_bot {
        BOT_SIDEBAR_SCROLL_Y.with(|c| c.get())
    } else {
        CHAT_SIDEBAR_SCROLL_Y.with(|c| c.get())
    };
    if saved > 0.5 {
        let vadj_restore = vadj.clone();
        glib::idle_add_local_once(move || {
            let max_v = (vadj_restore.upper() - vadj_restore.page_size()).max(0.0);
            vadj_restore.set_value(saved.min(max_v));
        });
    }
}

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
    root.set_hexpand(true);
    root.set_vexpand(true);

    // Header: Title + New Chat button
    let header = GtkBox::new(Orientation::Horizontal, 6);
    header.add_css_class("milo-sidebar-header");
    let title = Label::new(Some(t("对话", "Chats")));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_valign(Align::Center);
    title.set_hexpand(true);
    header.append(&title);

    let new_proj_btn = Button::new();
    new_proj_btn.add_css_class("milo-icon-btn");
    new_proj_btn.set_valign(Align::Center);
    new_proj_btn.set_tooltip_text(Some(t("新建项目", "New Project")));
    new_proj_btn.set_child(Some(&icon_widget(MiloIcon::Folder, 16, None, 1.85)));
    let c_np = ctrl.clone();
    new_proj_btn.connect_clicked(move |_| projects_tasks::open_project_form_dialog(&c_np, None));
    header.append(&new_proj_btn);

    let new_btn = Button::new();
    new_btn.add_css_class("milo-icon-btn");
    new_btn.set_valign(Align::Center);
    new_btn.set_tooltip_text(Some(t("新对话 (Ctrl+N)", "New Chat (Ctrl+N)")));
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
    {
        let c_s = ctrl.clone();
        let lb_s = list_box.downgrade();
        let debounce_id: Rc<RefCell<Option<glib::SourceId>>> = Rc::new(RefCell::new(None));
        let debounce_destroy = debounce_id.clone();
        search_entry.connect_destroy(move |_| {
            if let Some(id) = debounce_destroy.borrow_mut().take() {
                id.remove();
            }
        });
        search_entry.connect_changed(move |e| {
            let txt = e.text().to_string();
            c_s.state.borrow_mut().sidebar_search = txt;
            if let Some(prev) = debounce_id.borrow_mut().take() {
                prev.remove();
            }
            let c_run = c_s.clone();
            let lb_run = lb_s.clone();
            let db_clear = debounce_id.clone();
            let sid = glib::timeout_add_local_once(Duration::from_millis(100), move || {
                *db_clear.borrow_mut() = None;
                if let Some(lb) = lb_run.upgrade() {
                    populate_chat_sidebar_list(&c_run, &lb);
                }
            });
            *debounce_id.borrow_mut() = Some(sid);
        });
    }
    search_row.append(&search_entry);

    let show_arch = ctrl.state.borrow().prefs.show_archived;
    let arch_btn = Button::new();
    arch_btn.add_css_class("milo-icon-btn");
    arch_btn.set_valign(Align::Center);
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
    let sc = make_scrolled_list(&list_box);
    attach_scroll_persistence(&sc, false);
    root.append(&sc);
    root
}

fn populate_chat_sidebar_list(ctrl: &Rc<AppController>, list_box: &GtkBox) {
    clear_box(list_box);

    let now_ms = chrono::Utc::now().timestamp_millis();
    let (sessions, projects, active_sid, query, show_archived) = {
        let st = ctrl.state.borrow();
        let sess_meta: Vec<SidebarSessionMeta> = st
            .sessions
            .iter()
            .map(|s| SidebarSessionMeta {
                id: s.id.clone(),
                title: s.title.clone(),
                project_id: s.project_id.clone(),
                parent_session_id: s.parent_session_id.clone(),
                provider_name: s.provider_name.clone(),
                model_name: s.model_name.clone(),
                is_pinned: s.is_pinned,
                is_archived: s.is_archived,
                is_locked: s.is_locked,
                is_running: s.is_running,
                has_unread_completion: s.has_unread_completion,
                subagent_role_badge: s.subagent_role_badge.clone(),
                subagent_status: s.subagent_status.clone(),
                diff_added: s.diff_added,
                diff_removed: s.diff_removed,
                sidebar_time: format_session_sidebar_time(s, s.is_running, now_ms),
            })
            .collect();
        (
            sess_meta,
            st.projects.clone(),
            st.active_session_id.clone(),
            st.sidebar_search.trim().to_lowercase(),
            st.prefs.show_archived,
        )
    };

    let matches = |s: &SidebarSessionMeta| -> bool {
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

    let mut children_by_parent: std::collections::HashMap<&str, Vec<&SidebarSessionMeta>> =
        std::collections::HashMap::new();
    for s in &sessions {
        if !show_archived && s.is_archived {
            continue;
        }
        if let Some(pid) = s.parent_session_id.as_deref() {
            children_by_parent.entry(pid).or_default().push(s);
        }
    }

    // Pinned sessions first
    let pinned: Vec<&SidebarSessionMeta> = sessions
        .iter()
        .filter(|s| s.is_pinned && matches(s))
        .collect();
    if !pinned.is_empty() {
        let sec = Label::new(Some(t("置顶", "Pinned")));
        sec.add_css_class("milo-section-title");
        sec.set_xalign(0.0);
        list_box.append(&sec);
        for s in pinned {
            append_session_and_children(ctrl, list_box, s, &children_by_parent, &active_sid);
        }
    }

    // Projects with their sessions
    for proj in &projects {
        let proj_sessions: Vec<&SidebarSessionMeta> = sessions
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
            append_session_and_children(ctrl, list_box, s, &children_by_parent, &active_sid);
        }
    }

    // Standalone sessions
    let standalone: Vec<&SidebarSessionMeta> = sessions
        .iter()
        .filter(|s| !s.is_pinned && s.project_id.is_none() && matches(s))
        .collect();
    if !standalone.is_empty() {
        let sec = Label::new(Some(t("最近对话", "Recent Chats")));
        sec.add_css_class("milo-section-title");
        sec.set_xalign(0.0);
        list_box.append(&sec);
        for s in standalone {
            append_session_and_children(ctrl, list_box, s, &children_by_parent, &active_sid);
        }
    }

    if list_box.first_child().is_none() {
        let empty = Label::new(Some(t("暂无对话", "No chats yet")));
        empty.add_css_class("milo-muted");
        empty.set_margin_top(28);
        list_box.append(&empty);
    }
}

fn append_session_and_children(
    ctrl: &Rc<AppController>,
    container: &GtkBox,
    s: &SidebarSessionMeta,
    children_by_parent: &std::collections::HashMap<&str, Vec<&SidebarSessionMeta>>,
    active_sid: &str,
) {
    container.append(&build_session_row(ctrl, s, active_sid, false));
    if let Some(children) = children_by_parent.get(s.id.as_str()) {
        for child in children {
            container.append(&build_session_row(ctrl, child, active_sid, true));
        }
    }
}

fn build_session_row(
    ctrl: &Rc<AppController>,
    s: &SidebarSessionMeta,
    active_sid: &str,
    is_subagent: bool,
) -> Overlay {
    let ov = Overlay::new();
    ov.set_hexpand(true);
    if is_subagent {
        ov.set_margin_start(16);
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
    if s.is_locked {
        top.append(&icon_widget(MiloIcon::Lock, 11, None, 1.8));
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
        badge.set_valign(Align::Center);
        top.append(&badge);
    } else if s.has_unread_completion && !active {
        let dot = GtkBox::new(Orientation::Horizontal, 0);
        dot.add_css_class("milo-unread-dot");
        dot.set_valign(Align::Center);
        top.append(&dot);
    }
    col.append(&top);

    let meta = GtkBox::new(Orientation::Horizontal, 6);
    let sub_txt = if let Some(ref role) = s.subagent_role_badge {
        format!(
            "{} · {}",
            localize_dynamic(role),
            localize_dynamic(&s.subagent_status)
        )
    } else {
        format!("{} · {}", s.model_name, s.sidebar_time)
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
    ov.set_child(Some(&btn));

    // Overlay action button: zero horizontal space stolen from idle titles; opacity-revealed on hover/active
    let more_btn = Button::new();
    more_btn.add_css_class("milo-icon-btn");
    more_btn.add_css_class("milo-row-more-btn");
    if active {
        more_btn.add_css_class("revealed");
    }
    more_btn.set_halign(Align::End);
    more_btn.set_valign(Align::Center);
    more_btn.set_margin_end(4);
    more_btn.set_tooltip_text(Some(t("会话操作", "Chat actions")));
    more_btn.set_child(Some(&icon_widget(MiloIcon::MoreDots, 14, None, 2.0)));
    let c_menu = ctrl.clone();
    let sid_menu = s.id.clone();
    more_btn.connect_clicked(move |b| {
        let pop = build_session_actions_popover(&c_menu, &sid_menu);
        pop.set_parent(b);
        pop.popup();
    });
    let hover = gtk4::EventControllerMotion::new();
    let mb_enter = more_btn.clone();
    hover.connect_enter(move |_, _, _| mb_enter.add_css_class("revealed"));
    let mb_leave = more_btn.clone();
    hover.connect_leave(move |_| {
        if !active {
            mb_leave.remove_css_class("revealed");
        }
    });
    ov.add_controller(hover);

    let rclick = gtk4::GestureClick::builder().button(3).build();
    let c_rc = ctrl.clone();
    let sid_rc = s.id.clone();
    let btn_rc = btn.clone();
    rclick.connect_pressed(move |_, _, x, y| {
        let pop = build_session_actions_popover(&c_rc, &sid_rc);
        pop.set_parent(&btn_rc);
        pop.set_pointing_to(Some(&gdk::Rectangle::new(x as i32, y as i32, 1, 1)));
        pop.popup();
    });
    ov.add_controller(rclick);
    ov.add_overlay(&more_btn);

    ov
}

fn build_session_actions_popover(ctrl: &Rc<AppController>, session_id: &str) -> Popover {
    let pop = Popover::new();
    pop.connect_closed(|p| p.unparent());
    let menu = GtkBox::new(Orientation::Vertical, 4);
    menu.set_width_request(176);

    let (is_pinned, is_archived, is_locked, title_snapshot) = ctrl
        .state
        .borrow()
        .sessions
        .iter()
        .find(|s| s.id == session_id)
        .map(|s| (s.is_pinned, s.is_archived, s.is_locked, s.title.clone()))
        .unwrap_or((false, false, false, String::new()));

    // Rename
    let ren_btn = Button::with_label(t("重命名对话", "Rename Chat"));
    ren_btn.add_css_class("milo-sidebar-row");
    let c_ren = ctrl.clone();
    let sid_ren = session_id.to_string();
    let p_ren = pop.downgrade();
    ren_btn.connect_clicked(move |_| {
        if let Some(p) = p_ren.upgrade() {
            p.popdown();
        }
        open_rename_session_dialog(&c_ren, &sid_ren);
    });
    menu.append(&ren_btn);

    // Pin / Unpin (mutates live state by ID, never stale clone)
    let pin_btn = Button::with_label(if is_pinned {
        t("取消置顶", "Unpin")
    } else {
        t("置顶对话", "Pin Chat")
    });
    pin_btn.add_css_class("milo-sidebar-row");
    let c1 = ctrl.clone();
    let sid1 = session_id.to_string();
    let p1 = pop.downgrade();
    pin_btn.connect_clicked(move |_| {
        if let Some(p) = p1.upgrade() {
            p.popdown();
        }
        let next = c1
            .state
            .borrow()
            .sessions
            .iter()
            .find(|s| s.id == sid1)
            .cloned();
        if let Some(mut s) = next {
            s.is_pinned = !s.is_pinned;
            c1.upsert_session(s);
        }
    });
    menu.append(&pin_btn);

    // Lock / Unlock
    let lock_btn = Button::with_label(if is_locked {
        t("解除锁定", "Unlock Chat")
    } else {
        t("锁定对话（只读）", "Lock Chat (Read-only)")
    });
    lock_btn.add_css_class("milo-sidebar-row");
    let c_lk = ctrl.clone();
    let sid_lk = session_id.to_string();
    let p_lk = pop.downgrade();
    lock_btn.connect_clicked(move |_| {
        if let Some(p) = p_lk.upgrade() {
            p.popdown();
        }
        let next = c_lk
            .state
            .borrow()
            .sessions
            .iter()
            .find(|s| s.id == sid_lk)
            .cloned();
        if let Some(mut s) = next {
            s.is_locked = !s.is_locked;
            c_lk.upsert_session(s);
        }
    });
    menu.append(&lock_btn);

    // Fork
    let fork_btn = Button::with_label(t("分叉此对话", "Fork Chat"));
    fork_btn.add_css_class("milo-sidebar-row");
    let c2 = ctrl.clone();
    let sid2 = session_id.to_string();
    let p2 = pop.downgrade();
    fork_btn.connect_clicked(move |_| {
        if let Some(p) = p2.upgrade() {
            p.popdown();
        }
        c2.daemon
            .fire_rpc("chat.fork", json!({ "sourceSessionId": sid2 }));
        c2.show_toast(t("已分叉新对话", "Forked into a new chat"));
    });
    menu.append(&fork_btn);

    // Archive / Unarchive
    let arch_btn = Button::with_label(if is_archived {
        t("取消归档", "Unarchive")
    } else {
        t("归档对话", "Archive Chat")
    });
    arch_btn.add_css_class("milo-sidebar-row");
    let c3 = ctrl.clone();
    let sid3 = session_id.to_string();
    let p3 = pop.downgrade();
    arch_btn.connect_clicked(move |_| {
        if let Some(p) = p3.upgrade() {
            p.popdown();
        }
        let next = c3
            .state
            .borrow()
            .sessions
            .iter()
            .find(|s| s.id == sid3)
            .cloned();
        if let Some(mut s) = next {
            s.is_archived = !s.is_archived;
            c3.upsert_session(s);
        }
    });
    menu.append(&arch_btn);

    // Delete (with locked guard + confirmation dialog)
    let del_btn = Button::with_label(t("删除对话…", "Delete Chat…"));
    del_btn.add_css_class("milo-sidebar-row");
    del_btn.set_sensitive(!is_locked);
    let c4 = ctrl.clone();
    let sid4 = session_id.to_string();
    let p4 = pop.downgrade();
    del_btn.connect_clicked(move |_| {
        if let Some(p) = p4.upgrade() {
            p.popdown();
        }
        let locked_now = c4
            .state
            .borrow()
            .sessions
            .iter()
            .find(|s| s.id == sid4)
            .map(|s| s.is_locked)
            .unwrap_or(false);
        if locked_now {
            c4.show_toast(t(
                "该聊天已锁定，请先解锁后再删除",
                "This chat is locked; unlock it before deleting",
            ));
            return;
        }
        let label_title = if title_snapshot.trim().is_empty() {
            t("该对话", "this chat").to_string()
        } else {
            localize_dynamic(&title_snapshot)
        };
        let c_del = c4.clone();
        let sid_del = sid4.clone();
        open_confirm_dialog(
            &c4,
            t("确认删除对话", "Delete Chat"),
            &if is_english() {
                format!("Permanently delete \"{label_title}\"? This action cannot be undone.")
            } else {
                format!("确定永久删除「{label_title}」？删除后无法恢复。")
            },
            t("删除", "Delete"),
            move || {
                if !c_del.state.borrow().can_remove_history(&sid_del) {
                    return;
                }
                c_del
                    .daemon
                    .fire_rpc("session.delete", json!({ "sessionId": sid_del }));
                c_del.show_toast(t("已删除对话", "Chat deleted"));
            },
        );
    });
    menu.append(&del_btn);

    pop.set_child(Some(&menu));
    pop
}

fn open_rename_session_dialog(ctrl: &Rc<AppController>, session_id: &str) {
    let cur_title = ctrl
        .state
        .borrow()
        .sessions
        .iter()
        .find(|s| s.id == session_id)
        .map(|s| s.title.clone())
        .unwrap_or_default();

    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(t("重命名对话", "Rename Chat"))
        .default_width(400)
        .resizable(false)
        .build();
    win.add_css_class("milo-window");
    let hb = HeaderBar::new();
    hb.add_css_class("milo-titlebar");
    win.set_titlebar(Some(&hb));
    attach_escape_to_close(&win);

    let body = GtkBox::new(Orientation::Vertical, 12);
    body.set_margin_top(16);
    body.set_margin_bottom(16);
    body.set_margin_start(18);
    body.set_margin_end(18);

    let entry = Entry::new();
    entry.add_css_class("milo-entry");
    entry.set_text(&cur_title);
    entry.set_placeholder_text(Some(t("输入新对话名称…", "Enter new chat title…")));
    body.append(&entry);

    let actions = GtkBox::new(Orientation::Horizontal, 8);
    actions.set_halign(Align::End);
    let cancel_btn = Button::with_label(t("取消", "Cancel"));
    cancel_btn.add_css_class("milo-pill-btn");
    let w_cancel = win.downgrade();
    cancel_btn.connect_clicked(move |_| {
        if let Some(w) = w_cancel.upgrade() {
            w.close();
        }
    });
    let save_btn = Button::with_label(t("保存", "Save"));
    save_btn.add_css_class("milo-primary-btn");

    let commit: Rc<dyn Fn()> = {
        let c = ctrl.clone();
        let sid = session_id.to_string();
        let e = entry.clone();
        let w = win.downgrade();
        Rc::new(move || {
            let next_title = e.text().trim().to_string();
            if next_title.is_empty() {
                return;
            }
            let live = c
                .state
                .borrow()
                .sessions
                .iter()
                .find(|s| s.id == sid)
                .cloned();
            if let Some(mut s) = live {
                if apply_custom_session_rename(&mut s, &next_title) {
                    c.upsert_session(s);
                }
            }
            if let Some(win_up) = w.upgrade() {
                win_up.close();
            }
        })
    };
    let cm1 = commit.clone();
    save_btn.connect_clicked(move |_| cm1());
    let cm2 = commit.clone();
    entry.connect_activate(move |_| cm2());

    actions.append(&cancel_btn);
    actions.append(&save_btn);
    body.append(&actions);
    win.set_child(Some(&body));
    win.present();
    entry.grab_focus();
}

pub fn open_confirm_dialog(
    ctrl: &Rc<AppController>,
    title: &str,
    message: &str,
    confirm_label: &str,
    on_confirm: impl Fn() + 'static,
) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(title)
        .default_width(400)
        .resizable(false)
        .build();
    win.add_css_class("milo-window");
    let hb = HeaderBar::new();
    hb.add_css_class("milo-titlebar");
    win.set_titlebar(Some(&hb));
    attach_escape_to_close(&win);

    let body = GtkBox::new(Orientation::Vertical, 14);
    body.set_margin_top(16);
    body.set_margin_bottom(16);
    body.set_margin_start(18);
    body.set_margin_end(18);

    let msg_lbl = Label::new(Some(message));
    msg_lbl.set_wrap(true);
    msg_lbl.set_xalign(0.0);
    body.append(&msg_lbl);

    let actions = GtkBox::new(Orientation::Horizontal, 8);
    actions.set_halign(Align::End);
    let cancel_btn = Button::with_label(t("取消", "Cancel"));
    cancel_btn.add_css_class("milo-pill-btn");
    let w_cancel = win.downgrade();
    cancel_btn.connect_clicked(move |_| {
        if let Some(w) = w_cancel.upgrade() {
            w.close();
        }
    });
    let ok_btn = Button::with_label(confirm_label);
    ok_btn.add_css_class("milo-danger-btn");
    let w_ok = win.downgrade();
    ok_btn.connect_clicked(move |_| {
        on_confirm();
        if let Some(w) = w_ok.upgrade() {
            w.close();
        }
    });
    actions.append(&cancel_btn);
    actions.append(&ok_btn);
    body.append(&actions);

    win.set_child(Some(&body));
    win.present();
}

fn build_bot_sidebar(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-sidebar");
    root.set_hexpand(true);
    root.set_vexpand(true);

    let header = GtkBox::new(Orientation::Horizontal, 6);
    header.add_css_class("milo-sidebar-header");
    let title = Label::new(Some(t("助手", "Bots")));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_valign(Align::Center);
    title.set_hexpand(true);
    header.append(&title);

    let add_bot = Button::new();
    add_bot.add_css_class("milo-icon-btn");
    add_bot.set_valign(Align::Center);
    add_bot.set_tooltip_text(Some(t("新建助手", "New Bot")));
    add_bot.set_child(Some(&icon_widget(MiloIcon::Plus, 16, None, 1.9)));
    let c_ab = ctrl.clone();
    add_bot.connect_clicked(move |_| {
        c_ab.mark_active_visible_targets_read();
        c_ab.state.borrow_mut().bot_view_mode = BotViewMode::CreateBot;
        c_ab.refresh_stage();
    });
    header.append(&add_bot);

    let add_grp = Button::new();
    add_grp.add_css_class("milo-icon-btn");
    add_grp.set_valign(Align::Center);
    add_grp.set_tooltip_text(Some(t("新建团队群", "New Team Group")));
    add_grp.set_child(Some(&icon_widget(MiloIcon::Users, 16, None, 1.85)));
    let c_ag = ctrl.clone();
    add_grp.connect_clicked(move |_| {
        c_ag.mark_active_visible_targets_read();
        c_ag.state.borrow_mut().bot_view_mode = BotViewMode::CreateGroup;
        c_ag.refresh_stage();
    });
    header.append(&add_grp);
    root.append(&header);

    // Sub-tabs: Messages / Contacts (segmented track matching macOS & Android)
    let tabs = GtkBox::new(Orientation::Horizontal, 4);
    tabs.add_css_class("milo-segmented-track");
    tabs.set_homogeneous(true);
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
        b.add_css_class("milo-seg-btn");
        if cur_tab == tab {
            b.add_css_class("active");
        }
        b.set_hexpand(true);
        b.set_valign(Align::Center);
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

    let now_ms = chrono::Utc::now().timestamp_millis();
    let (convs, bots, active_cid, is_dark) = {
        let st = ctrl.state.borrow();
        let conv_meta: Vec<SidebarBotConvMeta> = st
            .bot_conversations
            .iter()
            .map(|conv| {
                let last_preview = if !conv.live_status_text.is_empty() {
                    localize_dynamic(&conv.live_status_text)
                } else {
                    conv.messages
                        .last()
                        .map(|m| crate::markdown::strip_markdown_preview(&m.text, 300))
                        .filter(|s| !s.is_empty())
                        .unwrap_or_else(|| t("暂无消息", "No messages yet").into())
                };
                SidebarBotConvMeta {
                    id: conv.id.clone(),
                    title: st.conversation_display_name(conv),
                    kind: conv.kind.clone(),
                    bot_id: conv.bot_id.clone(),
                    member_bot_ids: conv.member_bot_ids.clone(),
                    is_muted: conv.is_muted,
                    unread_count: conv.unread_count,
                    sidebar_time: format_bot_conv_sidebar_time(conv, now_ms),
                    last_preview,
                }
            })
            .collect();
        (
            conv_meta,
            st.bots.clone(),
            st.active_bot_conv_id.clone(),
            st.effective_dark(),
        )
    };

    if cur_tab == BotSubTab::Messages {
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
            title_lbl.set_valign(Align::Center);
            title_lbl.set_hexpand(true);
            title_lbl.set_ellipsize(pango::EllipsizeMode::End);
            top.append(&title_lbl);
            if conv.is_muted {
                let mute_ic = icon_widget(MiloIcon::BellOff, 12, None, 1.85);
                mute_ic.set_valign(Align::Center);
                top.append(&mute_ic);
            }
            if conv.unread_count > 0 {
                let b = Label::new(Some(&conv.unread_count.to_string()));
                b.add_css_class("milo-badge-danger");
                b.set_valign(Align::Center);
                top.append(&b);
            }
            let time_lbl = Label::new(Some(&conv.sidebar_time));
            time_lbl.add_css_class("milo-muted");
            time_lbl.set_valign(Align::Center);
            top.append(&time_lbl);
            meta.append(&top);

            let sub = Label::new(Some(&conv.last_preview));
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

            // Right-click context menu for bot conversations (Pin / Mute / Clear Unread / Delete)
            let rclick = gtk4::GestureClick::builder().button(3).build();
            let c_rc = ctrl.clone();
            let cid_rc = conv.id.clone();
            let btn_rc = btn.clone();
            rclick.connect_pressed(move |_, _, x, y| {
                let pop = build_bot_conv_actions_popover(&c_rc, &cid_rc);
                pop.set_parent(&btn_rc);
                pop.set_pointing_to(Some(&gdk::Rectangle::new(x as i32, y as i32, 1, 1)));
                pop.popup();
            });
            btn.add_controller(rclick);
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
                c.mark_active_visible_targets_read();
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

    let sc = make_scrolled_list(&list);
    attach_scroll_persistence(&sc, true);
    root.append(&sc);
    root
}

fn build_bot_conv_actions_popover(ctrl: &Rc<AppController>, conv_id: &str) -> Popover {
    let pop = Popover::new();
    pop.connect_closed(|p| p.unparent());
    let menu = GtkBox::new(Orientation::Vertical, 4);
    menu.set_width_request(170);

    let (is_pinned, is_muted, title_snap, unread) = ctrl
        .state
        .borrow()
        .bot_conversations
        .iter()
        .find(|c| c.id == conv_id)
        .map(|c| (c.is_pinned, c.is_muted, c.title.clone(), c.unread_count))
        .unwrap_or((false, false, String::new(), 0));

    let pin_btn = Button::with_label(if is_pinned {
        t("取消置顶", "Unpin")
    } else {
        t("置顶会话", "Pin Conversation")
    });
    pin_btn.add_css_class("milo-sidebar-row");
    let c1 = ctrl.clone();
    let cid1 = conv_id.to_string();
    let p1 = pop.downgrade();
    pin_btn.connect_clicked(move |_| {
        if let Some(p) = p1.upgrade() {
            p.popdown();
        }
        let next = {
            let mut st = c1.state.borrow_mut();
            if let Some(cv) = st.bot_conversations.iter_mut().find(|x| x.id == cid1) {
                cv.is_pinned = !cv.is_pinned;
                Some(cv.clone())
            } else {
                None
            }
        };
        if let Some(cv) = next {
            if let Ok(v) = serde_json::to_value(&cv) {
                c1.daemon.fire_rpc("botConv.upsert", v);
            }
            c1.refresh_sidebar();
        }
    });
    menu.append(&pin_btn);

    let mute_btn = Button::with_label(if is_muted {
        t("取消免打扰", "Unmute")
    } else {
        t("消息免打扰", "Mute Notifications")
    });
    mute_btn.add_css_class("milo-sidebar-row");
    let c2 = ctrl.clone();
    let cid2 = conv_id.to_string();
    let p2 = pop.downgrade();
    mute_btn.connect_clicked(move |_| {
        if let Some(p) = p2.upgrade() {
            p.popdown();
        }
        let next = {
            let mut st = c2.state.borrow_mut();
            if let Some(cv) = st.bot_conversations.iter_mut().find(|x| x.id == cid2) {
                cv.is_muted = !cv.is_muted;
                Some(cv.clone())
            } else {
                None
            }
        };
        if let Some(cv) = next {
            if let Ok(v) = serde_json::to_value(&cv) {
                c2.daemon.fire_rpc("botConv.upsert", v);
            }
            c2.refresh_sidebar();
        }
    });
    menu.append(&mute_btn);

    let read_btn = Button::with_label(if unread > 0 {
        t("标为已读", "Mark as Read")
    } else {
        t("标为未读", "Mark as Unread")
    });
    read_btn.add_css_class("milo-sidebar-row");
    let c3 = ctrl.clone();
    let cid3 = conv_id.to_string();
    let p3 = pop.downgrade();
    read_btn.connect_clicked(move |_| {
        if let Some(p) = p3.upgrade() {
            p.popdown();
        }
        if unread > 0 {
            let snap = {
                let mut st = c3.state.borrow_mut();
                let mut out = None;
                if let Some(cv) = st.bot_conversations.iter_mut().find(|x| x.id == cid3) {
                    cv.unread_count = 0;
                    for tp in &mut cv.topics {
                        tp.has_unread = false;
                    }
                    for sc in &mut cv.side_chats {
                        sc.has_unread = false;
                    }
                    let latest = crate::state::latest_bot_conv_bubble_id(cv);
                    if !latest.is_empty() {
                        cv.last_read_bubble_id = latest;
                    }
                    out = Some(cv.clone());
                }
                if let Some(ref cv) = out {
                    st.record_bot_read_watermark(cv, None, None, true);
                }
                out
            };
            if snap.is_some() {
                c3.send_bot_conv_mark_read(crate::state::BotMarkReadRequest {
                    conversation_id: cid3.clone(),
                    topic_id: None,
                    side_chat_id: None,
                    clear_all_scopes: true,
                });
                c3.refresh_rail();
                c3.refresh_sidebar();
            }
        } else {
            {
                let mut st = c3.state.borrow_mut();
                if let Some(cv) = st.bot_conversations.iter_mut().find(|x| x.id == cid3) {
                    cv.unread_count = 1;
                    cv.last_read_bubble_id.clear();
                }
                st.clear_bot_read_watermark(&cid3);
            }
            c3.daemon.fire_rpc(
                "botConv.setUnread",
                json!({ "conversationId": cid3, "unreadCount": 1 }),
            );
            c3.refresh_rail();
            c3.refresh_sidebar();
        }
    });
    menu.append(&read_btn);

    let del_btn = Button::with_label(t("删除会话…", "Delete Conversation…"));
    del_btn.add_css_class("milo-sidebar-row");
    let c4 = ctrl.clone();
    let cid4 = conv_id.to_string();
    let p4 = pop.downgrade();
    del_btn.connect_clicked(move |_| {
        if let Some(p) = p4.upgrade() {
            p.popdown();
        }
        let label = if title_snap.trim().is_empty() {
            t("该助手会话", "this conversation").to_string()
        } else {
            localize_dynamic(&title_snap)
        };
        let c_del = c4.clone();
        let cid_del = cid4.clone();
        open_confirm_dialog(
            &c4,
            t("确认删除助手会话", "Delete Bot Conversation"),
            &if is_english() {
                format!("Delete conversation \"{label}\"?")
            } else {
                format!("确定删除「{label}」会话？")
            },
            t("删除", "Delete"),
            move || {
                c_del
                    .daemon
                    .fire_rpc("botConv.delete", json!({ "conversationId": cid_del }));
                c_del.show_toast(t("已删除会话", "Conversation deleted"));
            },
        );
    });
    menu.append(&del_btn);

    pop.set_child(Some(&menu));
    pop
}

fn build_panel_sidebar(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-sidebar");
    root.set_hexpand(true);
    root.set_vexpand(true);

    let header = GtkBox::new(Orientation::Horizontal, 6);
    header.add_css_class("milo-sidebar-header");
    let title = Label::new(Some(t("面板", "Panel")));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_valign(Align::Center);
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
            t("工作台", "Workspace"),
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

pub(crate) fn apply_custom_session_rename(sess: &mut ChatSession, raw_title: &str) -> bool {
    let trimmed = raw_title.trim();
    if trimmed.is_empty() {
        return false;
    }
    sess.title = trimmed.to_string();
    sess.has_custom_title = true;
    true
}

#[cfg(test)]
mod tests {
    use super::apply_custom_session_rename;
    use crate::models::ChatSession;

    #[test]
    fn renaming_session_marks_has_custom_title_true() {
        let mut sess = ChatSession {
            id: "s_1".into(),
            title: "新对话".into(),
            has_custom_title: false,
            ..Default::default()
        };
        assert!(!apply_custom_session_rename(&mut sess, "   "));
        assert!(!sess.has_custom_title);

        assert!(apply_custom_session_rename(&mut sess, "  Release Audit  "));
        assert_eq!(sess.title, "Release Audit");
        assert!(sess.has_custom_title);
    }
}
