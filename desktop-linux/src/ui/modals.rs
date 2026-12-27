use crate::avatars::bot_avatar_widget;
use crate::crypto::PairingOffer;
use crate::daemon::ConnectionConfig;
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{icon_widget, MiloIcon};
use crate::models::*;
use crate::ui::{attach_escape_to_close, clear_box, make_scrolled_list, AppController};
use gtk4::gdk;
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{Align, Box as GtkBox, Button, Entry, EventControllerKey, HeaderBar, Label, Orientation, Window};
use serde_json::json;
use std::cell::RefCell;
use std::rc::Rc;
use std::time::Duration;

pub use super::settings_modal::open_settings_modal;

pub(crate) fn start_pending_pair_approval_poll(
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
                        let resolved_pk = pinned_pk
                            .clone()
                            .filter(|s| !s.trim().is_empty())
                            .or_else(|| ex.host_pub_key.clone().filter(|s| !s.trim().is_empty()));
                        {
                            let mut st = ctrl.state.borrow_mut();
                            st.reset_transient_state_for_host_switch();
                            st.prefs.daemon_ws_url = ws_url.clone();
                            st.prefs.remote_device_token = Some(tok.clone());
                            st.prefs.remote_host_pub_key = resolved_pk.clone();
                            st.prefs.remote_host_name = ex.host_name.clone();
                            st.remember_remote_host(
                                ex.server_id.as_deref(),
                                ex.host_name.as_deref(),
                                None,
                                &ws_url,
                                Some(&tok),
                                resolved_pk.as_deref(),
                            );
                            st.save_prefs();
                        }
                        ctrl.daemon.reconnect(ConnectionConfig {
                            ws_url,
                            device_token: Some(tok),
                            pinned_host_pub_key: resolved_pk,
                        });
                        ctrl.show_toast(t(
                            "目标宿主机已批准，已建立加密连接！",
                            "Approved on target host — encrypted connection active!",
                        ));
                        ctrl.notify_settings_refresh();
                        return;
                    }
                    let still_pending = ex.pending_approval
                        || ex
                            .status
                            .as_deref()
                            .map(|s| s.eq_ignore_ascii_case("PENDING"))
                            .unwrap_or(false);
                    if !still_pending {
                        if let Some(err) = ex.error.filter(|e| !e.is_empty()) {
                            ctrl.show_toast(&format!(
                                "{}{err}",
                                t("配对未通过：", "Pairing rejected: ")
                            ));
                        } else if ex
                            .status
                            .as_deref()
                            .map(|s| s.eq_ignore_ascii_case("REJECTED"))
                            .unwrap_or(false)
                        {
                            ctrl.show_toast(t("配对请求已被目标宿主机拒绝", "Pairing request denied by host"));
                        }
                        return;
                    }
                }
                Ok(Err(e)) => {
                    if e.contains("Fail-Closed") {
                        ctrl.show_toast(&e);
                        return;
                    }
                }
                Err(_) => return,
            }
        }
    });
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
                            let hname = ex.host_name.clone().or(Some(fh));
                            st.reset_transient_state_for_host_switch();
                            st.prefs.daemon_ws_url = ws_url.clone();
                            st.prefs.remote_device_token = Some(tok.clone());
                            st.prefs.remote_host_pub_key = pinned_pk.clone();
                            st.prefs.remote_host_name = hname.clone();
                            st.remember_remote_host(
                                ex.server_id.as_deref(),
                                hname.as_deref(),
                                None,
                                &ws_url,
                                Some(&tok),
                                pinned_pk.as_deref(),
                            );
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

pub(crate) fn gethostname_fallback() -> String {
    std::fs::read_to_string("/etc/hostname")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Linux".into())
}
