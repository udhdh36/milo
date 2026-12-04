use crate::greeting::{self, EmptyChatGreeting};
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{brand_emblem_widget, icon_widget, provider_icon_widget, ring_gauge_widget, MiloIcon};
use crate::markdown::{inline_to_pango, make_rich_label, render_markdown_box};
use crate::models::*;
use crate::state::{
    build_timeline_segments, effective_step_status, effective_tool_kind, format_step_duration,
    resolve_bottom_streaming_hint, resolve_streaming_assistant_id, step_action_title,
    step_target_text, summarize_tool_group, summarize_unified_trace, AppState, TimelineSegment,
};
use crate::ui::projects_tasks;
use crate::ui::{
    attach_file_drop_target, build_message_attachments_widget, clear_box,
    open_multi_attachment_dialog, populate_staged_attachments_slot, AppController,
};
use gtk4::gdk;
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, EventControllerKey, Label, Orientation, Popover, ScrolledWindow,
    TextView, WrapMode,
};
use serde_json::json;
use std::cell::RefCell;
use std::rc::Rc;

pub struct ChatWorkspaceView {
    pub root: GtkBox,
    header_slot: GtkBox,
    scrolled: ScrolledWindow,
    messages_box: GtkBox,
    queued_slot: GtkBox,
    attachments_slot: GtkBox,
    composer_controls_slot: GtkBox,
    composer_tv: TextView,
    send_btn_slot: GtkBox,
    slash_box: GtkBox,

    /// Active live streaming label handles: (session_id, message_id, text_label, thinking_label)
    live_stream_target: RefCell<Option<(String, String, Label, Option<Label>)>>,
    editing_msg_id: RefCell<Option<String>>,
    last_rendered_session_id: RefCell<String>,
    empty_greeting: RefCell<Option<EmptyChatGreeting>>,
    was_showing_empty: RefCell<bool>,
    last_greeting_session_id: RefCell<String>,
}

impl ChatWorkspaceView {
    pub fn new(ctrl: &Rc<AppController>) -> Rc<Self> {
        let root = GtkBox::new(Orientation::Vertical, 0);
        root.add_css_class("milo-stage");
        root.set_hexpand(true);
        root.set_vexpand(true);

        let header_slot = GtkBox::new(Orientation::Horizontal, 0);
        root.append(&header_slot);

        let messages_box = GtkBox::new(Orientation::Vertical, 16);
        messages_box.set_margin_top(18);
        messages_box.set_margin_bottom(24);
        messages_box.set_margin_start(28);
        messages_box.set_margin_end(28);
        messages_box.set_halign(Align::Center);
        messages_box.set_hexpand(true);
        messages_box.set_width_request(560);

        let scrolled = ScrolledWindow::new();
        scrolled.set_vexpand(true);
        scrolled.set_hexpand(true);
        scrolled.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        scrolled.set_child(Some(&messages_box));
        root.append(&scrolled);

        // Floating Morph Composer Dock
        let dock_wrap = GtkBox::new(Orientation::Vertical, 6);
        dock_wrap.set_margin_start(24);
        dock_wrap.set_margin_end(24);
        dock_wrap.set_margin_bottom(16);
        dock_wrap.set_margin_top(6);
        dock_wrap.set_halign(Align::Center);
        dock_wrap.set_hexpand(true);

        let queued_slot = GtkBox::new(Orientation::Vertical, 4);
        dock_wrap.append(&queued_slot);

        let slash_box = GtkBox::new(Orientation::Vertical, 2);
        slash_box.set_visible(false);
        dock_wrap.append(&slash_box);

        let composer_shell = GtkBox::new(Orientation::Vertical, 6);
        composer_shell.add_css_class("milo-composer-shell");
        composer_shell.set_width_request(620);
        composer_shell.set_hexpand(true);

        let attachments_slot = GtkBox::new(Orientation::Horizontal, 6);
        attachments_slot.set_visible(false);
        composer_shell.append(&attachments_slot);

        let composer_tv = TextView::new();
        composer_tv.add_css_class("milo-composer-textview");
        composer_tv.set_wrap_mode(WrapMode::WordChar);
        composer_tv.set_accepts_tab(false);
        composer_tv.set_top_margin(4);
        composer_tv.set_bottom_margin(4);
        composer_tv.set_left_margin(4);
        composer_tv.set_right_margin(4);

        let tv_scroll = ScrolledWindow::new();
        tv_scroll.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        tv_scroll.set_min_content_height(42);
        tv_scroll.set_max_content_height(180);
        tv_scroll.set_propagate_natural_height(true);
        tv_scroll.set_child(Some(&composer_tv));
        composer_shell.append(&tv_scroll);

        let bottom_row = GtkBox::new(Orientation::Horizontal, 6);
        let composer_controls_slot = GtkBox::new(Orientation::Horizontal, 6);
        composer_controls_slot.set_hexpand(true);
        let send_btn_slot = GtkBox::new(Orientation::Horizontal, 4);
        bottom_row.append(&composer_controls_slot);
        bottom_row.append(&send_btn_slot);
        composer_shell.append(&bottom_row);

        dock_wrap.append(&composer_shell);
        root.append(&dock_wrap);

        // Drag-and-drop file upload onto Chat composer
        let c_drop = ctrl.clone();
        attach_file_drop_target(
            &composer_shell,
            ctrl,
            false,
            Rc::new(move || {
                if c_drop.state.borrow().active_session().is_none() {
                    c_drop.create_new_chat(None);
                }
                let sid = c_drop.state.borrow().active_session_id.clone();
                if sid.is_empty() { None } else { Some(sid) }
            }),
        );

        let view = Rc::new(Self {
            root,
            header_slot,
            scrolled,
            messages_box,
            queued_slot,
            attachments_slot,
            composer_controls_slot,
            composer_tv: composer_tv.clone(),
            send_btn_slot,
            slash_box,
            live_stream_target: RefCell::new(None),
            editing_msg_id: RefCell::new(None),
            last_rendered_session_id: RefCell::new(String::new()),
            empty_greeting: RefCell::new(None),
            was_showing_empty: RefCell::new(false),
            last_greeting_session_id: RefCell::new(String::new()),
        });

        // Keyboard handler: Enter sends, Shift+Enter inserts newline, Escape cancels edit/slash
        let key_ctrl = EventControllerKey::new();
        let v_key = view.clone();
        let c_key = ctrl.clone();
        key_ctrl.connect_key_pressed(move |_, key, _, mods| {
            if (key == gdk::Key::Return || key == gdk::Key::KP_Enter)
                && !mods.contains(gdk::ModifierType::SHIFT_MASK)
                && !mods.contains(gdk::ModifierType::CONTROL_MASK)
            {
                v_key.send_current_input(&c_key);
                return glib::Propagation::Stop;
            }
            if key == gdk::Key::Escape {
                v_key.slash_box.set_visible(false);
                *v_key.editing_msg_id.borrow_mut() = None;
            }
            glib::Propagation::Proceed
        });
        composer_tv.add_controller(key_ctrl);

        // Buffer changed -> update slash suggestions & persist draft in memory
        let v_buf = view.clone();
        let c_buf = ctrl.clone();
        composer_tv.buffer().connect_changed(move |buf| {
            let txt = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
            v_buf.update_slash_popup(&c_buf, &txt);
            if let Some(s) = c_buf.state.borrow_mut().active_session_mut() {
                s.draft_text = txt;
            }
        });

        view.refresh_full(ctrl);
        view
    }

    pub fn refresh_full(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        // Restore draft only when switching sessions
        let cur_sid = ctrl.state.borrow().active_session_id.clone();
        if *self.last_rendered_session_id.borrow() != cur_sid {
            *self.last_rendered_session_id.borrow_mut() = cur_sid.clone();
            *self.editing_msg_id.borrow_mut() = None;
            let draft = ctrl
                .state
                .borrow()
                .active_session()
                .map(|s| s.draft_text.clone())
                .unwrap_or_default();
            self.composer_tv.buffer().set_text(&draft);
        }

        self.refresh_header(ctrl);
        self.refresh_messages(ctrl, false);
        self.refresh_queued_bar(ctrl);
        self.refresh_attachments_bar(ctrl);
        self.refresh_composer_controls(ctrl);
    }

    fn refresh_header(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.header_slot);
        let bar = GtkBox::new(Orientation::Horizontal, 8);
        bar.add_css_class("milo-topbar");
        bar.set_hexpand(true);

        let sidebar_btn = Button::new();
        sidebar_btn.add_css_class("milo-icon-btn");
        sidebar_btn.set_tooltip_text(Some(t("切换侧栏 (Ctrl+B)", "Toggle Sidebar (Ctrl+B)")));
        sidebar_btn.set_child(Some(&icon_widget(MiloIcon::PanelLeft, 17, None, 1.85)));
        let c_sb = ctrl.clone();
        sidebar_btn.connect_clicked(move |_| c_sb.toggle_sidebar());
        bar.append(&sidebar_btn);

        let (sess_opt, proj_opt, right_open) = {
            let st = ctrl.state.borrow();
            let s = st.active_session().cloned();
            let p = s
                .as_ref()
                .and_then(|x| x.project_id.as_deref())
                .and_then(|pid| st.project_by_id(pid).cloned());
            (s, p, st.prefs.right_pane_open)
        };

        if let Some(ref s) = sess_opt {
            let title_str = if s.title.trim().is_empty() {
                t("新对话", "New Chat").to_string()
            } else {
                localize_dynamic(&s.title)
            };
            let title = Label::new(Some(&title_str));
            title.add_css_class("milo-title");
            title.set_ellipsize(pango::EllipsizeMode::End);
            title.set_xalign(0.0);
            bar.append(&title);

            if let Some(ref p) = proj_opt {
                let pb = Button::new();
                pb.add_css_class("milo-chip-btn");
                let pr = GtkBox::new(Orientation::Horizontal, 5);
                pr.append(&icon_widget(MiloIcon::Folder, 12, None, 1.9));
                let pl = Label::new(Some(&format!(
                    "{}{}",
                    p.name,
                    if !p.branch.is_empty() {
                        format!(" · {}", p.branch)
                    } else {
                        String::new()
                    }
                )));
                pr.append(&pl);
                pb.set_child(Some(&pr));
                let c_po = ctrl.clone();
                let pid = p.id.clone();
                pb.connect_clicked(move |_| c_po.open_project_overview(&pid));
                bar.append(&pb);
            } else if !s.worktree_branch.is_empty() {
                let br = Label::new(Some(&s.worktree_branch));
                br.add_css_class("milo-badge");
                bar.append(&br);
            }

            if s.is_running {
                let run = Label::new(Some(t("生成中…", "Generating…")));
                run.add_css_class("milo-badge-accent");
                bar.append(&run);
            }
        } else {
            let title = Label::new(Some("Milo"));
            title.add_css_class("milo-title");
            bar.append(&title);
        }

        let spacer = GtkBox::new(Orientation::Horizontal, 0);
        spacer.set_hexpand(true);
        bar.append(&spacer);

        // Quick session actions: Schedule, Fork, Compact, Clear
        if let Some(s) = sess_opt {
            let more_btn = Button::new();
            more_btn.add_css_class("milo-icon-btn");
            more_btn.set_tooltip_text(Some(t("更多会话操作", "More chat actions")));
            more_btn.set_child(Some(&icon_widget(MiloIcon::MoreDots, 17, None, 2.0)));
            let c_m = ctrl.clone();
            let s_m = s.clone();
            more_btn.connect_clicked(move |btn| {
                let pop = Popover::new();
                pop.connect_closed(|p| p.unparent());
                let box_m = GtkBox::new(Orientation::Vertical, 4);
                box_m.set_width_request(185);

                let b_sched = Button::with_label(t(
                    "为此会话创建定时任务",
                    "Schedule Recurring Task",
                ));
                b_sched.add_css_class("milo-sidebar-row");
                let cs = c_m.clone();
                let sid_s = s_m.id.clone();
                let ps = pop.clone();
                b_sched.connect_clicked(move |_| {
                    ps.popdown();
                    projects_tasks::open_schedule_form_dialog(&cs, None, Some(sid_s.clone()));
                });
                box_m.append(&b_sched);

                let b_compact = Button::with_label(t(
                    "压缩上下文 (/compact)",
                    "Compact Context (/compact)",
                ));
                b_compact.add_css_class("milo-sidebar-row");
                let cc = c_m.clone();
                let sid_c = s_m.id.clone();
                let pc = pop.clone();
                b_compact.connect_clicked(move |_| {
                    pc.popdown();
                    cc.daemon
                        .fire_rpc("chat.compact", json!({ "sessionId": sid_c }));
                    cc.show_toast(t("正在压缩上下文…", "Compacting context…"));
                });
                box_m.append(&b_compact);

                let b_fork = Button::with_label(t("分叉对话 (/fork)", "Fork Chat (/fork)"));
                b_fork.add_css_class("milo-sidebar-row");
                let cf = c_m.clone();
                let sid_f = s_m.id.clone();
                let pf = pop.clone();
                b_fork.connect_clicked(move |_| {
                    pf.popdown();
                    cf.daemon
                        .fire_rpc("chat.fork", json!({ "sourceSessionId": sid_f }));
                    cf.show_toast(t("已分叉新对话", "Forked into a new chat"));
                });
                box_m.append(&b_fork);

                let b_clear = Button::with_label(t(
                    "清空历史消息 (/clear)",
                    "Clear History (/clear)",
                ));
                b_clear.add_css_class("milo-sidebar-row");
                let ccl = c_m.clone();
                let sid_cl = s_m.id.clone();
                let pcl = pop.clone();
                b_clear.connect_clicked(move |_| {
                    pcl.popdown();
                    ccl.daemon
                        .fire_rpc("chat.clear", json!({ "sessionId": sid_cl }));
                    ccl.show_toast(t("已清空对话消息", "Chat messages cleared"));
                });
                box_m.append(&b_clear);

                pop.set_child(Some(&box_m));
                pop.set_parent(btn);
                pop.popup();
            });
            bar.append(&more_btn);
        }

        // Right Inspector toggle
        let insp_btn = Button::new();
        insp_btn.add_css_class("milo-icon-btn");
        if right_open {
            insp_btn.add_css_class("active");
        }
        insp_btn.set_tooltip_text(Some(t(
            "切换右侧检查器 (Ctrl+/)",
            "Toggle Inspector (Ctrl+/)",
        )));
        insp_btn.set_child(Some(&icon_widget(MiloIcon::PanelRight, 17, None, 1.85)));
        let c_in = ctrl.clone();
        insp_btn.connect_clicked(move |_| c_in.toggle_inspector());
        bar.append(&insp_btn);

        self.header_slot.append(&bar);
    }

    /// O(1) live token streaming update — mutates active streaming label in place with ZERO tree rebuild!
    pub fn apply_stream_chunk(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        session_id: &str,
        message_id: &str,
    ) {
        let should_stick = self.is_near_bottom();
        let has_inline_tools = {
            let st = ctrl.state.borrow();
            st.sessions
                .iter()
                .find(|s| s.id == session_id)
                .and_then(|s| s.messages.iter().rev().find(|m| m.id == message_id))
                .map(|m| build_timeline_segments(&m.id, &m.text, &m.process_steps).0)
                .unwrap_or(false)
        };
        if !has_inline_tools {
            let target = self.live_stream_target.borrow();
            if let Some((ref t_sid, ref t_mid, ref body_lbl, ref think_lbl_opt)) = *target {
                if t_sid == session_id && t_mid == message_id {
                    let st = ctrl.state.borrow();
                    if let Some(sess) = st.sessions.iter().find(|s| s.id == session_id) {
                        if let Some(msg) = sess.messages.iter().rev().find(|m| m.id == message_id) {
                            let needs_think_mount = !msg.thinking_text.is_empty()
                                && think_lbl_opt.is_none()
                                && !st.collapsed_live_steps.contains(&msg.id);
                            if !needs_think_mount {
                                body_lbl.set_text(&msg.text);
                                if let Some(tl) = think_lbl_opt {
                                    tl.set_text(&msg.thinking_text);
                                    tl.set_visible(!msg.thinking_text.is_empty());
                                }
                                if should_stick {
                                    self.scroll_to_bottom_soon();
                                }
                                return;
                            }
                        }
                    }
                }
            }
        }
        // First chunk or inline-tool message: rebuild cleanly so inline segments stay synchronized
        self.refresh_messages(ctrl, should_stick);
    }

    pub fn refresh_messages(self: &Rc<Self>, ctrl: &Rc<AppController>, force_scroll: bool) {
        let was_near_bottom = force_scroll || self.is_near_bottom();
        clear_box(&self.messages_box);
        *self.live_stream_target.borrow_mut() = None;

        let (
            sess_opt,
            pal,
            expanded_think,
            expanded_steps,
            collapsed_live_steps,
            connected,
            conn_status,
        ) = {
            let st = ctrl.state.borrow();
            (
                st.active_session().cloned(),
                ctrl.palette(),
                st.expanded_thinking.clone(),
                st.expanded_steps.clone(),
                st.collapsed_live_steps.clone(),
                st.connected,
                st.connection_status.clone(),
            )
        };

        let Some(sess) = sess_opt else {
            let g = self.resolve_empty_greeting("");
            self.render_empty_welcome(ctrl, &g, connected, &conn_status);
            return;
        };

        if sess.messages.is_empty() {
            let g = self.resolve_empty_greeting(&sess.id);
            self.render_empty_welcome(ctrl, &g, connected, &conn_status);
            return;
        }

        *self.was_showing_empty.borrow_mut() = false;

        let streaming_asst_id = resolve_streaming_assistant_id(&sess).map(|s| s.to_string());
        for msg in &sess.messages {
            let is_streaming_last = streaming_asst_id.as_deref() == Some(msg.id.as_str());
            if msg.is_user {
                self.messages_box.append(&self.build_user_row(ctrl, &sess, msg));
            } else {
                let row = self.build_assistant_row(
                    ctrl,
                    &sess,
                    msg,
                    &pal,
                    is_streaming_last,
                    expanded_think.contains(&msg.id),
                    &expanded_steps,
                    &collapsed_live_steps,
                );
                self.messages_box.append(&row);
            }
        }

        if was_near_bottom {
            self.scroll_to_bottom_soon();
        }
    }

    fn resolve_empty_greeting(&self, session_id: &str) -> EmptyChatGreeting {
        let now_slot = greeting::current_local_slot();
        let cur_en = is_english();
        let needs_roll = {
            let cur = self.empty_greeting.borrow();
            let was_empty = *self.was_showing_empty.borrow();
            let last_sid = self.last_greeting_session_id.borrow();
            match cur.as_ref() {
                None => true,
                Some(g) => {
                    !was_empty
                        || *last_sid != session_id
                        || g.is_english_ui != cur_en
                        || g.slot != now_slot
                }
            }
        };
        let resolved = if needs_roll {
            let prev_text = self.empty_greeting.borrow().as_ref().map(|g| g.text);
            let next = greeting::pick_for_now(prev_text);
            *self.empty_greeting.borrow_mut() = Some(next.clone());
            next
        } else {
            self.empty_greeting
                .borrow()
                .clone()
                .unwrap_or_else(|| greeting::pick_for_now(None))
        };
        *self.was_showing_empty.borrow_mut() = true;
        *self.last_greeting_session_id.borrow_mut() = session_id.to_string();
        resolved
    }

    pub fn roll_empty_greeting(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let is_empty = {
            let st = ctrl.state.borrow();
            st.active_session()
                .map(|s| s.messages.is_empty())
                .unwrap_or(true)
        };
        if !is_empty {
            return;
        }
        let prev_text = self.empty_greeting.borrow().as_ref().map(|g| g.text);
        let next = greeting::pick_for_now(prev_text);
        *self.empty_greeting.borrow_mut() = Some(next);
        self.refresh_messages(ctrl, false);
    }

    fn render_empty_welcome(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        greeting: &EmptyChatGreeting,
        connected: bool,
        conn_status: &str,
    ) {
        let wrap = GtkBox::new(Orientation::Vertical, 12);
        wrap.set_halign(Align::Center);
        wrap.set_valign(Align::Center);
        wrap.set_margin_top(72);

        wrap.append(&brand_emblem_widget(56, ctrl.palette().is_dark));

        let heading = Label::new(Some(greeting.text));
        heading.add_css_class(if greeting.is_latin_text() {
            "milo-greeting-quote-latin"
        } else {
            "milo-greeting-quote"
        });
        heading.set_margin_top(4);
        heading.set_wrap(true);
        heading.set_justify(gtk4::Justification::Center);
        heading.set_max_width_chars(38);
        wrap.append(&heading);

        let hint = if connected {
            t("输入 / 查看快捷指令", "Type / for commands").to_string()
        } else {
            localize_dynamic(conn_status)
        };
        let hint_label = Label::new(Some(&hint));
        hint_label.add_css_class("milo-secondary");
        wrap.append(&hint_label);

        let chips = GtkBox::new(Orientation::Horizontal, 8);
        chips.set_halign(Align::Center);
        chips.set_margin_top(8);
        for (title, prompt) in [
            (
                t("检查当前环境", "Inspect Environment"),
                t(
                    "帮我检查当前 Ubuntu 系统的 CPU、内存、磁盘与 Tailscale 网络状态",
                    "Check my Linux machine's CPU, memory, disk, and Tailscale network status",
                ),
            ),
            (
                t("代码审查", "Code Review"),
                t(
                    "请帮我审查当前工作区的最近改动，指出潜在 bug 和性能隐患",
                    "Review recent workspace changes and highlight potential bugs or performance issues",
                ),
            ),
            (
                t("架构规划", "Architecture Plan"),
                t(
                    "/plan 帮我设计一个高性能 Rust 并发任务调度器的模块架构",
                    "/plan Design a modular architecture for a high-performance Rust concurrent task scheduler",
                ),
            ),
        ] {
            let b = Button::with_label(title);
            b.add_css_class("milo-pill-btn");
            let tv = self.composer_tv.clone();
            let p_str = prompt.to_string();
            b.connect_clicked(move |_| {
                tv.buffer().set_text(&p_str);
                tv.grab_focus();
            });
            chips.append(&b);
        }
        wrap.append(&chips);

        let _ = ctrl;
        self.messages_box.append(&wrap);
    }

    fn build_user_row(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        sess: &ChatSession,
        msg: &ChatMessage,
    ) -> GtkBox {
        let outer = GtkBox::new(Orientation::Vertical, 4);
        outer.set_halign(Align::End);

        let bubble = GtkBox::new(Orientation::Vertical, 6);
        bubble.add_css_class("milo-user-bubble");
        bubble.set_halign(Align::End);

        let pal = ctrl.palette();
        if !msg.attachments.is_empty() {
            bubble.append(&build_message_attachments_widget(
                ctrl,
                &msg.attachments,
                &pal,
            ));
        }

        if !msg.text.is_empty() || msg.attachments.is_empty() {
            let c_link = ctrl.clone();
            let lbl = make_rich_label(
                &inline_to_pango(&msg.text, &pal),
                Rc::new(move |uri| c_link.open_uri(uri)),
            );
            lbl.add_css_class("milo-chat-body");
            lbl.set_max_width_chars(62);
            bubble.append(&lbl);
        }
        outer.append(&bubble);

        let actions = GtkBox::new(Orientation::Horizontal, 4);
        actions.set_halign(Align::End);
        let now_ms = chrono::Utc::now().timestamp_millis();
        let ts_txt = format_message_time(&msg.timestamp, 0, &msg.id, now_ms);
        let ts = Label::new(Some(&ts_txt));
        ts.add_css_class("milo-muted");
        actions.append(&ts);

        let copy_btn = Button::new();
        copy_btn.add_css_class("milo-icon-btn");
        copy_btn.set_tooltip_text(Some(t("复制消息", "Copy message")));
        copy_btn.set_child(Some(&icon_widget(MiloIcon::Copy, 13, None, 1.85)));
        let c1 = ctrl.clone();
        let t1 = msg.text.clone();
        copy_btn.connect_clicked(move |_| {
            c1.copy_to_clipboard(&t1, t("已复制消息", "Message copied"))
        });
        actions.append(&copy_btn);

        let edit_btn = Button::new();
        edit_btn.add_css_class("milo-icon-btn");
        edit_btn.set_tooltip_text(Some(t("编辑并重新发送", "Edit & resend")));
        edit_btn.set_child(Some(&icon_widget(MiloIcon::Edit, 13, None, 1.85)));
        let v_ed = self.clone();
        let c_ed = ctrl.clone();
        let mid_ed = msg.id.clone();
        let txt_ed = msg.text.clone();
        edit_btn.connect_clicked(move |_| {
            *v_ed.editing_msg_id.borrow_mut() = Some(mid_ed.clone());
            v_ed.composer_tv.buffer().set_text(&txt_ed);
            v_ed.composer_tv.grab_focus();
            c_ed.show_toast(t(
                "编辑模式：按 Enter 重新发送，Esc 取消",
                "Edit mode: press Enter to resend, Esc to cancel",
            ));
        });
        actions.append(&edit_btn);
        let _ = sess;
        outer.append(&actions);
        outer
    }

    #[allow(clippy::too_many_arguments)]
    fn build_assistant_row(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        sess: &ChatSession,
        msg: &ChatMessage,
        pal: &crate::theme::MiloPalette,
        is_streaming: bool,
        thinking_expanded: bool,
        expanded_steps: &std::collections::HashSet<String>,
        collapsed_live_steps: &std::collections::HashSet<String>,
    ) -> GtkBox {
        let outer = GtkBox::new(Orientation::Vertical, 8);
        outer.set_hexpand(true);

        // Header line: provider icon + model + "思考 · 高" pill
        let head = GtkBox::new(Orientation::Horizontal, 8);
        let prov = msg
            .provider_name
            .as_deref()
            .filter(|s| !s.is_empty())
            .unwrap_or(&sess.provider_name);
        let mdl = msg
            .model_name
            .as_deref()
            .filter(|s| !s.is_empty())
            .unwrap_or(&sess.model_name);
        head.append(&provider_icon_widget(prov, 16));

        let m_lbl = Label::new(Some(mdl));
        m_lbl.add_css_class("milo-title");
        head.append(&m_lbl);

        if let Some(ref eff) = msg.effort_label {
            if !eff.is_empty() {
                let pill = Label::new(Some(&format!(
                    "{} · {}",
                    t("思考", "Thinking"),
                    localize_dynamic(eff)
                )));
                pill.add_css_class("milo-badge");
                head.append(&pill);
            }
        }
        if !msg.timestamp.is_empty() {
            let now_ms = chrono::Utc::now().timestamp_millis();
            let ts_txt = format_message_time(&msg.timestamp, 0, &msg.id, now_ms);
            let ts = Label::new(Some(&ts_txt));
            ts.add_css_class("milo-muted");
            head.append(&ts);
        }
        outer.append(&head);

        let (has_inline_tools, top_trace_steps, timeline_segments) =
            build_timeline_segments(&msg.id, &msg.text, &msg.process_steps);

        // Unified Top Trace Pill + Collapsible Editorial Card (merges Thinking + leading/legacy steps)
        let mut live_think_lbl: Option<Label> = None;
        let has_thinking = !msg.thinking_text.trim().is_empty();
        let has_top_steps = !top_trace_steps.is_empty();
        let mid_text_running = has_inline_tools
            && timeline_segments.iter().any(|seg| match seg {
                TimelineSegment::ToolGroup { steps, .. } => steps
                    .iter()
                    .any(|s| effective_step_status(s, true) == "running"),
                TimelineSegment::TextChunk(_) => false,
            });
        let top_trace_streaming = is_streaming && !mid_text_running;
        let show_unified_trace = has_thinking
            || has_top_steps
            || (is_streaming && !has_inline_tools);
        if show_unified_trace {
            let (trace_widget, think_lbl) = self.build_unified_trace_card(
                ctrl,
                &msg.id,
                &msg.thinking_text,
                &top_trace_steps,
                top_trace_streaming,
                thinking_expanded,
                collapsed_live_steps,
            );
            live_think_lbl = think_lbl;
            outer.append(&trace_widget);
        }

        // Main Response Body: Inline chronological text + tool timeline groups, or fast legacy streaming
        if has_inline_tools {
            for seg in &timeline_segments {
                match seg {
                    TimelineSegment::TextChunk(chunk_text) => {
                        if is_streaming {
                            let lbl = Label::new(Some(chunk_text));
                            lbl.add_css_class("milo-chat-body");
                            lbl.set_wrap(true);
                            lbl.set_wrap_mode(pango::WrapMode::WordChar);
                            lbl.set_xalign(0.0);
                            lbl.set_selectable(true);
                            outer.append(&lbl);
                        } else {
                            let c_link = ctrl.clone();
                            let c_copy = ctrl.clone();
                            let md_widget = render_markdown_box(
                                chunk_text,
                                pal,
                                Rc::new(move |uri| c_link.open_uri(uri)),
                                Rc::new(move |code| {
                                    c_copy.copy_to_clipboard(
                                        code,
                                        t("已复制代码到剪贴板", "Code copied to clipboard"),
                                    )
                                }),
                            );
                            outer.append(&md_widget);
                        }
                    }
                    TimelineSegment::ToolGroup { group_key, steps } => {
                        let is_live_group = is_streaming
                            && steps
                                .iter()
                                .any(|s| effective_step_status(s, true) == "running");
                        let is_open = if is_live_group {
                            !collapsed_live_steps.contains(group_key)
                        } else {
                            expanded_steps.contains(group_key)
                        };
                        outer.append(&self.build_tool_group_card(
                            ctrl,
                            group_key,
                            steps,
                            is_streaming,
                            is_live_group,
                            is_open,
                        ));
                    }
                }
            }
            if let Some(hint) = resolve_bottom_streaming_hint(
                is_streaming,
                &msg.text,
                &msg.thinking_text,
                &msg.process_steps,
                true,
            ) {
                let hint_lbl = Label::new(Some(&hint));
                hint_lbl.add_css_class("milo-muted");
                hint_lbl.set_xalign(0.0);
                outer.append(&hint_lbl);
            }
        } else if is_streaming {
            let stream_lbl = Label::new(Some(if msg.text.is_empty() {
                t("正在推理中…", "Reasoning…")
            } else {
                &msg.text
            }));
            stream_lbl.add_css_class("milo-chat-body");
            stream_lbl.set_wrap(true);
            stream_lbl.set_wrap_mode(pango::WrapMode::WordChar);
            stream_lbl.set_xalign(0.0);
            stream_lbl.set_selectable(true);
            outer.append(&stream_lbl);
            *self.live_stream_target.borrow_mut() = Some((
                sess.id.clone(),
                msg.id.clone(),
                stream_lbl,
                live_think_lbl,
            ));
            if !msg.text.is_empty() {
                if let Some(hint) = resolve_bottom_streaming_hint(
                    true,
                    &msg.text,
                    &msg.thinking_text,
                    &msg.process_steps,
                    false,
                ) {
                    let hint_lbl = Label::new(Some(&hint));
                    hint_lbl.add_css_class("milo-muted");
                    hint_lbl.set_xalign(0.0);
                    outer.append(&hint_lbl);
                }
            }
        } else if !msg.text.is_empty() {
            let c_link = ctrl.clone();
            let c_copy = ctrl.clone();
            let md_widget = render_markdown_box(
                &msg.text,
                pal,
                Rc::new(move |uri| c_link.open_uri(uri)),
                Rc::new(move |code| {
                    c_copy.copy_to_clipboard(
                        code,
                        t("已复制代码到剪贴板", "Code copied to clipboard"),
                    )
                }),
            );
            outer.append(&md_widget);
        }

        // Model-generated / attached images, videos, and files
        if !msg.attachments.is_empty() {
            outer.append(&build_message_attachments_widget(ctrl, &msg.attachments, pal));
        }

        // Inline Approval Card (REVIEW_FIXES.md: APPROVAL mode pauses for Allow / Reject via chat.resolveApproval!)
        if let Some(ref card) = msg.approval_card {
            outer.append(&build_chat_approval_card(ctrl, &sess.id, card));
        }

        // Inline Run Diff Card
        if let Some(ref diff_card) = msg.run_diff_card {
            if !diff_card.files.is_empty() {
                outer.append(&build_run_diff_card(diff_card));
            }
        }

        // Footer actions (Copy / Regenerate / Fork)
        if !is_streaming {
            let foot = GtkBox::new(Orientation::Horizontal, 4);
            let copy_btn = Button::new();
            copy_btn.add_css_class("milo-icon-btn");
            copy_btn.set_tooltip_text(Some(t("复制全文", "Copy full reply")));
            copy_btn.set_child(Some(&icon_widget(MiloIcon::Copy, 14, None, 1.85)));
            let c1 = ctrl.clone();
            let txt1 = msg.text.clone();
            copy_btn.connect_clicked(move |_| {
                c1.copy_to_clipboard(&txt1, t("已复制回答", "Reply copied"))
            });
            foot.append(&copy_btn);

            let regen_btn = Button::new();
            regen_btn.add_css_class("milo-icon-btn");
            regen_btn.set_tooltip_text(Some(t("重新生成", "Regenerate")));
            regen_btn.set_child(Some(&icon_widget(MiloIcon::Refresh, 14, None, 1.85)));
            let c2 = ctrl.clone();
            let sid2 = sess.id.clone();
            let mid2 = msg.id.clone();
            regen_btn.connect_clicked(move |_| {
                c2.daemon.fire_rpc(
                    "chat.regenerate",
                    json!({ "sessionId": sid2, "assistantMessageId": mid2 }),
                );
            });
            foot.append(&regen_btn);

            let fork_btn = Button::new();
            fork_btn.add_css_class("milo-icon-btn");
            fork_btn.set_tooltip_text(Some(t("从此处分叉对话", "Fork chat from here")));
            fork_btn.set_child(Some(&icon_widget(MiloIcon::Fork, 14, None, 1.85)));
            let c3 = ctrl.clone();
            let sid3 = sess.id.clone();
            let mid3 = msg.id.clone();
            fork_btn.connect_clicked(move |_| {
                c3.daemon.fire_rpc(
                    "chat.fork",
                    json!({ "sourceSessionId": sid3, "upToMessageId": mid3 }),
                );
                c3.show_toast(t("已从此回复分叉新对话", "Forked from this reply"));
            });
            foot.append(&fork_btn);
            outer.append(&foot);
        }

        outer
    }

    #[allow(clippy::too_many_arguments)]
    fn build_unified_trace_card(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        msg_id: &str,
        thinking_text: &str,
        steps: &[BotProcessStep],
        is_streaming: bool,
        thinking_expanded: bool,
        collapsed_live_steps: &std::collections::HashSet<String>,
    ) -> (GtkBox, Option<Label>) {
        let wrap = GtkBox::new(Orientation::Vertical, 0);
        wrap.add_css_class("milo-trace-card");
        wrap.set_hexpand(true);
        let has_thinking = !thinking_text.trim().is_empty();
        let has_steps = !steps.is_empty();
        let is_live_steps = is_streaming
            && steps
                .iter()
                .any(|s| effective_step_status(s, true) == "running");
        let has_issue = !is_streaming
            && steps
                .iter()
                .any(|s| matches!(effective_step_status(s, false), "failed" | "blocked"));
        let is_open = if is_streaming {
            !collapsed_live_steps.contains(msg_id)
        } else {
            thinking_expanded
        };

        let (summary_title, meta_txt) = summarize_unified_trace(thinking_text, steps, is_streaming);

        let header_btn = Button::new();
        header_btn.add_css_class("milo-trace-header");
        header_btn.set_hexpand(true);
        header_btn.set_halign(Align::Fill);
        let head = GtkBox::new(Orientation::Horizontal, 8);
        head.set_hexpand(true);
        head.append(&icon_widget(
            if is_streaming {
                MiloIcon::Clock
            } else if has_issue {
                MiloIcon::CloseCircle
            } else {
                MiloIcon::Check
            },
            13,
            None,
            2.0,
        ));
        let title_lbl = Label::new(Some(&summary_title));
        title_lbl.add_css_class(if has_issue {
            "milo-badge-warning"
        } else {
            "milo-secondary"
        });
        title_lbl.set_hexpand(true);
        title_lbl.set_xalign(0.0);
        title_lbl.set_ellipsize(pango::EllipsizeMode::End);
        head.append(&title_lbl);

        let live_running_step = if is_live_steps {
            steps
                .iter()
                .rev()
                .find(|s| effective_step_status(s, true) == "running")
                .cloned()
        } else {
            None
        };
        if !meta_txt.is_empty() {
            let dl = Label::new(Some(&meta_txt));
            dl.add_css_class("milo-muted");
            if let Some(running_step) = live_running_step {
                if running_step.started_at_ms > 0 {
                    let weak_dl = dl.downgrade();
                    glib::timeout_add_local(std::time::Duration::from_secs(1), move || {
                        let Some(lbl) = weak_dl.upgrade() else {
                            return glib::ControlFlow::Break;
                        };
                        if lbl.parent().is_none() {
                            return glib::ControlFlow::Break;
                        }
                        lbl.set_text(&format_step_duration(&running_step, true));
                        glib::ControlFlow::Continue
                    });
                }
            }
            head.append(&dl);
        }
        head.append(&icon_widget(
            if is_open {
                MiloIcon::ChevronDown
            } else {
                MiloIcon::ChevronRight
            },
            12,
            None,
            2.0,
        ));
        header_btn.set_child(Some(&head));

        let c_tog = ctrl.clone();
        let mid_owned = msg_id.to_string();
        let v_tog = self.clone();
        header_btn.connect_clicked(move |_| {
            {
                let mut st = c_tog.state.borrow_mut();
                if is_streaming {
                    if !st.collapsed_live_steps.remove(&mid_owned) {
                        st.collapsed_live_steps.insert(mid_owned.clone());
                    }
                } else if !st.expanded_thinking.remove(&mid_owned) {
                    st.expanded_thinking.insert(mid_owned.clone());
                }
            }
            v_tog.refresh_messages(&c_tog, false);
        });
        wrap.append(&header_btn);

        let mut live_think_lbl: Option<Label> = None;
        if is_open && (has_thinking || has_steps) {
            let hdr_sep = GtkBox::new(Orientation::Horizontal, 0);
            hdr_sep.add_css_class("milo-trace-header-sep");
            wrap.append(&hdr_sep);

            let card = GtkBox::new(Orientation::Vertical, 8);
            card.add_css_class("milo-trace-body");

            if has_thinking {
                if has_steps {
                    let th_hdr = Label::new(Some(t("思考过程", "Thinking Process")));
                    th_hdr.add_css_class("milo-muted");
                    th_hdr.set_xalign(0.0);
                    card.append(&th_hdr);
                }
                let quote = GtkBox::new(Orientation::Vertical, 0);
                quote.add_css_class("milo-thinking-quote");
                let body_t = Label::new(Some(thinking_text));
                body_t.add_css_class("milo-secondary");
                body_t.set_wrap(true);
                body_t.set_wrap_mode(pango::WrapMode::WordChar);
                body_t.set_xalign(0.0);
                body_t.set_selectable(true);
                quote.append(&body_t);
                card.append(&quote);
                if is_streaming {
                    live_think_lbl = Some(body_t);
                }
            }

            if has_thinking && has_steps {
                let div = GtkBox::new(Orientation::Horizontal, 0);
                div.add_css_class("milo-trace-sep");
                card.append(&div);
            }

            if has_steps {
                let hidden_early = if is_live_steps && steps.len() > 3 {
                    steps.len() - 3
                } else {
                    0
                };
                if hidden_early > 0 {
                    let early_lbl = Label::new(Some(&if is_english() {
                        format!("Completed earlier {} steps", hidden_early)
                    } else {
                        format!("已完成前 {} 步", hidden_early)
                    }));
                    early_lbl.add_css_class("milo-muted");
                    early_lbl.set_xalign(0.0);
                    card.append(&early_lbl);
                }
                let visible = if hidden_early > 0 {
                    &steps[hidden_early..]
                } else {
                    steps
                };
                for step in visible {
                    card.append(&build_semantic_process_step_row(
                        step,
                        is_streaming,
                        is_live_steps,
                    ));
                }
            }

            wrap.append(&card);
        }

        (wrap, live_think_lbl)
    }

    fn build_tool_group_card(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        group_key: &str,
        steps: &[BotProcessStep],
        parent_is_streaming: bool,
        is_live: bool,
        is_open: bool,
    ) -> GtkBox {
        let wrap = GtkBox::new(Orientation::Vertical, 0);
        wrap.add_css_class("milo-trace-card");
        wrap.set_hexpand(true);

        let btn = Button::new();
        btn.add_css_class("milo-trace-header");
        btn.set_hexpand(true);
        btn.set_halign(Align::Fill);
        let head = GtkBox::new(Orientation::Horizontal, 8);
        head.set_hexpand(true);
        let has_issue = !is_live
            && steps.iter().any(|s| {
                matches!(
                    effective_step_status(s, false),
                    "failed" | "blocked"
                )
            });
        head.append(&icon_widget(
            if is_live {
                MiloIcon::Clock
            } else if has_issue {
                MiloIcon::CloseCircle
            } else {
                MiloIcon::Check
            },
            13,
            None,
            2.0,
        ));
        let summary = summarize_tool_group(steps, parent_is_streaming);
        let sl = Label::new(Some(&summary));
        sl.add_css_class(if has_issue {
            "milo-badge-warning"
        } else {
            "milo-secondary"
        });
        sl.set_hexpand(true);
        sl.set_xalign(0.0);
        sl.set_ellipsize(pango::EllipsizeMode::End);
        head.append(&sl);

        let total_ms: i64 = steps.iter().map(|s| s.duration_ms.max(0)).sum();
        let live_running_step = if is_live {
            steps
                .iter()
                .rev()
                .find(|s| effective_step_status(s, true) == "running")
                .cloned()
        } else {
            None
        };
        let dur_txt = if let Some(ref running_step) = live_running_step {
            format_step_duration(running_step, true)
        } else if total_ms > 0 {
            crate::state::format_duration_ms_compact(total_ms)
        } else {
            steps
                .last()
                .map(|s| format_step_duration(s, false))
                .unwrap_or_default()
        };
        if !dur_txt.is_empty() {
            let dl = Label::new(Some(&dur_txt));
            dl.add_css_class("milo-muted");
            if let Some(running_step) = live_running_step {
                if running_step.started_at_ms > 0 {
                    let weak_dl = dl.downgrade();
                    glib::timeout_add_local(std::time::Duration::from_secs(1), move || {
                        let Some(lbl) = weak_dl.upgrade() else {
                            return glib::ControlFlow::Break;
                        };
                        if lbl.parent().is_none() {
                            return glib::ControlFlow::Break;
                        }
                        lbl.set_text(&format_step_duration(&running_step, true));
                        glib::ControlFlow::Continue
                    });
                }
            }
            head.append(&dl);
        }
        head.append(&icon_widget(
            if is_open {
                MiloIcon::ChevronDown
            } else {
                MiloIcon::ChevronRight
            },
            12,
            None,
            2.0,
        ));
        btn.set_child(Some(&head));

        let c_st = ctrl.clone();
        let key_owned = group_key.to_string();
        let v_st = self.clone();
        btn.connect_clicked(move |_| {
            {
                let mut st = c_st.state.borrow_mut();
                if is_live {
                    if !st.collapsed_live_steps.remove(&key_owned) {
                        st.collapsed_live_steps.insert(key_owned.clone());
                    }
                } else if !st.expanded_steps.remove(&key_owned) {
                    st.expanded_steps.insert(key_owned.clone());
                }
            }
            v_st.refresh_messages(&c_st, false);
        });
        wrap.append(&btn);

        if is_open {
            let hdr_sep = GtkBox::new(Orientation::Horizontal, 0);
            hdr_sep.add_css_class("milo-trace-header-sep");
            wrap.append(&hdr_sep);

            let card = GtkBox::new(Orientation::Vertical, 6);
            card.add_css_class("milo-trace-body");
            let hidden_early = if is_live && steps.len() > 3 {
                steps.len() - 3
            } else {
                0
            };
            if hidden_early > 0 {
                let early_lbl = Label::new(Some(&if is_english() {
                    format!("Completed earlier {} steps", hidden_early)
                } else {
                    format!("已完成前 {} 步", hidden_early)
                }));
                early_lbl.add_css_class("milo-muted");
                early_lbl.set_xalign(0.0);
                card.append(&early_lbl);
            }
            let visible = if hidden_early > 0 {
                &steps[hidden_early..]
            } else {
                steps
            };
            for step in visible {
                card.append(&build_semantic_process_step_row(step, parent_is_streaming, is_live));
            }
            wrap.append(&card);
        }
        wrap
    }

    fn refresh_queued_bar(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.queued_slot);
        let sess_opt = ctrl.state.borrow().active_session().cloned();
        let Some(sess) = sess_opt else { return };
        if sess.queued_prompts.is_empty() {
            return;
        }
        for qp in &sess.queued_prompts {
            let row = GtkBox::new(Orientation::Horizontal, 8);
            row.add_css_class("milo-card-flat");
            let tag = Label::new(Some(t("队列中", "Queued")));
            tag.add_css_class("milo-badge-accent");
            row.append(&tag);
            let txt = Label::new(Some(&qp.text));
            txt.set_xalign(0.0);
            txt.set_hexpand(true);
            txt.set_ellipsize(pango::EllipsizeMode::End);
            row.append(&txt);

            let steer_btn = Button::with_label(t("立即插队", "Steer Now"));
            steer_btn.add_css_class("milo-chip-btn");
            let c1 = ctrl.clone();
            let sid1 = sess.id.clone();
            let qid1 = qp.id.clone();
            steer_btn.connect_clicked(move |_| {
                c1.daemon.fire_rpc(
                    "chat.queuePromoteSteer",
                    json!({ "sessionId": sid1, "promptId": qid1 }),
                );
            });
            row.append(&steer_btn);

            let rm_btn = Button::new();
            rm_btn.add_css_class("milo-icon-btn");
            rm_btn.set_child(Some(&icon_widget(MiloIcon::Close, 13, None, 2.0)));
            let c2 = ctrl.clone();
            let sid2 = sess.id.clone();
            let qid2 = qp.id.clone();
            rm_btn.connect_clicked(move |_| {
                c2.daemon.fire_rpc(
                    "chat.queueRemove",
                    json!({ "sessionId": sid2, "promptId": qid2 }),
                );
            });
            row.append(&rm_btn);
            self.queued_slot.append(&row);
        }
    }

    pub fn refresh_attachments_bar(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let sid = ctrl.state.borrow().active_session_id.clone();
        let atts = ctrl
            .state
            .borrow()
            .staged_attachments
            .get(&sid)
            .cloned()
            .unwrap_or_default();
        populate_staged_attachments_slot(&self.attachments_slot, ctrl, false, &atts);
    }

    fn refresh_composer_controls(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.composer_controls_slot);
        clear_box(&self.send_btn_slot);

        let (sess_opt, pal, catalog, usage_tuple) = {
            let st = ctrl.state.borrow();
            let s = st.active_session().cloned();
            let u = s.as_ref().map(|x| st.context_usage_fraction(x));
            (s, ctrl.palette(), st.model_catalog.clone(), u)
        };

        // Attach file button (+) — multi-select images, videos & files with immediate pre-upload
        let attach_btn = Button::new();
        attach_btn.add_css_class("milo-icon-btn");
        attach_btn.set_tooltip_text(Some(t(
            "添加图片、视频或文件附件",
            "Attach images, videos, or files",
        )));
        attach_btn.set_child(Some(&icon_widget(MiloIcon::Plus, 16, None, 2.0)));
        let c_att = ctrl.clone();
        attach_btn.connect_clicked(move |_| {
            if c_att.state.borrow().active_session().is_none() {
                c_att.create_new_chat(None);
            }
            let sid = c_att.state.borrow().active_session_id.clone();
            open_multi_attachment_dialog(&c_att, false, sid);
        });
        self.composer_controls_slot.append(&attach_btn);

        if let Some(sess) = sess_opt {
            // Model + Effort + Fast Popover button
            let model_btn = Button::new();
            model_btn.add_css_class("milo-chip-btn");
            let mb = GtkBox::new(Orientation::Horizontal, 6);
            mb.append(&provider_icon_widget(&sess.provider_name, 14));
            let matched_opt = find_model_option(&catalog, &sess.provider_name, &sess.model_name);
            let show_effort = matched_opt
                .map(|o| !o.supported_efforts.is_empty())
                .unwrap_or(!sess.reasoning_effort.eq_ignore_ascii_case("NONE"));
            if show_effort {
                let eff_code = matched_opt
                    .map(|o| o.coerce_effort(&sess.reasoning_effort))
                    .unwrap_or_else(|| sess.reasoning_effort.clone());
                let eff_txt = effort_label(&eff_code);
                mb.append(&Label::new(Some(&format!(
                    "{} · {} · {}",
                    sess.model_name,
                    t("思考", "Thinking"),
                    eff_txt
                ))));
            } else {
                mb.append(&Label::new(Some(&sess.model_name)));
            }
            if sess.fast_mode {
                mb.append(&icon_widget(MiloIcon::Zap, 12, Some(&pal.warning), 2.0));
            }
            model_btn.set_child(Some(&mb));

            let c_mod = ctrl.clone();
            let s_mod = sess.clone();
            let cat_c = catalog.clone();
            model_btn.connect_clicked(move |btn| {
                let pop = build_model_selector_popover(&c_mod, &s_mod, &cat_c);
                pop.set_parent(btn);
                pop.popup();
            });
            self.composer_controls_slot.append(&model_btn);

            // Permission selector button
            let (perm_lbl, perm_hint) = permission_label(&sess.permission);
            let perm_btn = Button::with_label(perm_lbl);
            perm_btn.add_css_class("milo-chip-btn");
            perm_btn.set_tooltip_text(Some(perm_hint));
            let c_perm = ctrl.clone();
            let s_perm = sess.clone();
            perm_btn.connect_clicked(move |btn| {
                let pop = Popover::new();
                pop.connect_closed(|p| p.unparent());
                let bx = GtkBox::new(Orientation::Vertical, 4);
                bx.set_width_request(220);
                for code in ["READ_ONLY", "APPROVAL", "AUTO_EDIT", "FULL_ACCESS"] {
                    let (lbl, hint) = permission_label(code);
                    let item = Button::new();
                    item.add_css_class("milo-sidebar-row");
                    if s_perm.permission.eq_ignore_ascii_case(code) {
                        item.add_css_class("active");
                    }
                    let vb = GtkBox::new(Orientation::Vertical, 1);
                    let l1 = Label::new(Some(lbl));
                    l1.set_xalign(0.0);
                    let l2 = Label::new(Some(hint));
                    l2.add_css_class("milo-muted");
                    l2.set_xalign(0.0);
                    vb.append(&l1);
                    vb.append(&l2);
                    item.set_child(Some(&vb));
                    let cp = c_perm.clone();
                    let sp = s_perm.clone();
                    let p_pop = pop.clone();
                    item.connect_clicked(move |_| {
                        p_pop.popdown();
                        let mut next = sp.clone();
                        next.permission = code.to_string();
                        cp.upsert_session(next);
                    });
                    bx.append(&item);
                }
                pop.set_child(Some(&bx));
                pop.set_parent(btn);
                pop.popup();
            });
            self.composer_controls_slot.append(&perm_btn);

            // Plan toggle chip
            let plan_btn = Button::with_label(t("计划", "Plan"));
            plan_btn.add_css_class("milo-chip-btn");
            if sess.plan_mode {
                plan_btn.add_css_class("active");
            }
            let c_pl = ctrl.clone();
            let s_pl = sess.clone();
            plan_btn.connect_clicked(move |_| {
                let mut next = s_pl.clone();
                next.plan_mode = !next.plan_mode;
                c_pl.upsert_session(next);
            });
            self.composer_controls_slot.append(&plan_btn);

            // Multi-Agent toggle chip
            let ag_btn = Button::with_label(t("多 Agent", "Multi-Agent"));
            ag_btn.add_css_class("milo-chip-btn");
            if sess.multi_agent_mode {
                ag_btn.add_css_class("active");
            }
            let c_ag = ctrl.clone();
            let s_ag = sess.clone();
            ag_btn.connect_clicked(move |_| {
                let mut next = s_ag.clone();
                next.multi_agent_mode = !next.multi_agent_mode;
                c_ag.upsert_session(next);
            });
            self.composer_controls_slot.append(&ag_btn);

            // Context ring gauge on right
            if let Some((toks, win, frac)) = usage_tuple {
                let track = if pal.is_dark {
                    (1.0, 1.0, 1.0, 0.14)
                } else {
                    (0.0, 0.0, 0.0, 0.12)
                };
                let col = if frac >= 0.88 {
                    &pal.danger
                } else if frac >= 0.65 {
                    &pal.warning
                } else {
                    &pal.accent
                };
                let ring = ring_gauge_widget(frac, 18, col, track);
                ring.set_tooltip_text(Some(&if is_english() {
                    format!("Context ~{} / {} tokens ({:.0}%)", toks, win, frac * 100.0)
                } else {
                    format!("上下文约 {} / {} tokens ({:.0}%)", toks, win, frac * 100.0)
                }));
                ring.set_margin_end(4);
                self.send_btn_slot.append(&ring);
            }

            // Stop button if running + Send button
            if sess.is_running {
                let stop_btn = Button::new();
                stop_btn.add_css_class("milo-stop-circle");
                stop_btn.set_tooltip_text(Some(t("停止当前生成", "Stop generating")));
                stop_btn.set_child(Some(&icon_widget(MiloIcon::Stop, 14, Some("#FFFFFF"), 2.0)));
                let c_stop = ctrl.clone();
                let sid_stop = sess.id.clone();
                stop_btn.connect_clicked(move |_| {
                    c_stop
                        .daemon
                        .fire_rpc("chat.stop", json!({ "sessionId": sid_stop }));
                });
                self.send_btn_slot.append(&stop_btn);
            }
        }

        let send_btn = Button::new();
        send_btn.add_css_class("milo-send-circle");
        send_btn.set_tooltip_text(Some(t("发送 (Enter)", "Send (Enter)")));
        send_btn.set_child(Some(&icon_widget(
            MiloIcon::SendUp,
            16,
            Some(&pal.on_accent),
            2.2,
        )));
        let v_send = self.clone();
        let c_send = ctrl.clone();
        send_btn.connect_clicked(move |_| v_send.send_current_input(&c_send));
        self.send_btn_slot.append(&send_btn);
    }

    fn update_slash_popup(self: &Rc<Self>, ctrl: &Rc<AppController>, text: &str) {
        let trimmed = text.trim();
        if !trimmed.starts_with('/') || trimmed.contains(' ') || trimmed.contains('\n') {
            self.slash_box.set_visible(false);
            return;
        }
        let query = trimmed.to_lowercase();
        let hits: Vec<_> = slash_commands()
            .into_iter()
            .filter(|(cmd, title, _)| {
                cmd.starts_with(&query)
                    || title
                        .to_lowercase()
                        .contains(query.trim_start_matches('/'))
            })
            .collect();
        if hits.is_empty() {
            self.slash_box.set_visible(false);
            return;
        }
        clear_box(&self.slash_box);
        let card = GtkBox::new(Orientation::Vertical, 2);
        card.add_css_class("milo-card-flat");
        for (cmd, title, desc) in hits {
            let b = Button::new();
            b.add_css_class("milo-sidebar-row");
            let row = GtkBox::new(Orientation::Horizontal, 8);
            let cl = Label::new(Some(cmd));
            cl.add_css_class("milo-mono");
            cl.add_css_class("milo-badge-accent");
            let tl = Label::new(Some(title));
            let dl = Label::new(Some(desc));
            dl.add_css_class("milo-muted");
            dl.set_xalign(0.0);
            dl.set_hexpand(true);
            row.append(&cl);
            row.append(&tl);
            row.append(&dl);
            b.set_child(Some(&row));

            let v = self.clone();
            let c = ctrl.clone();
            let cmd_s = cmd.to_string();
            b.connect_clicked(move |_| {
                v.slash_box.set_visible(false);
                v.composer_tv.buffer().set_text("");
                v.execute_slash_command(&c, &cmd_s);
            });
            card.append(&b);
        }
        self.slash_box.append(&card);
        self.slash_box.set_visible(true);
    }

    fn execute_slash_command(self: &Rc<Self>, ctrl: &Rc<AppController>, cmd: &str) {
        let sess_opt = ctrl.state.borrow().active_session().cloned();
        match cmd {
            "/new" => ctrl.create_new_chat(None),
            "/plan" => {
                if let Some(mut s) = sess_opt {
                    s.plan_mode = !s.plan_mode;
                    let on = s.plan_mode;
                    ctrl.upsert_session(s);
                    ctrl.show_toast(if on {
                        t("已开启计划模式", "Plan Mode enabled")
                    } else {
                        t("已关闭计划模式", "Plan Mode disabled")
                    });
                }
            }
            "/agents" => {
                if let Some(mut s) = sess_opt {
                    s.multi_agent_mode = !s.multi_agent_mode;
                    let on = s.multi_agent_mode;
                    ctrl.upsert_session(s);
                    ctrl.show_toast(if on {
                        t("已开启多 Agent 协同模式", "Multi-Agent mode enabled")
                    } else {
                        t("已关闭多 Agent 协同模式", "Multi-Agent mode disabled")
                    });
                }
            }
            "/fast" => {
                if let Some(mut s) = sess_opt {
                    s.fast_mode = !s.fast_mode;
                    let on = s.fast_mode;
                    ctrl.upsert_session(s);
                    ctrl.show_toast(if on {
                        t("已开启 Fast 极速通道", "Fast Mode enabled")
                    } else {
                        t("已关闭 Fast 极速通道", "Fast Mode disabled")
                    });
                }
            }
            "/compact" => {
                if let Some(s) = sess_opt {
                    ctrl.daemon
                        .fire_rpc("chat.compact", json!({ "sessionId": s.id }));
                    ctrl.show_toast(t("正在压缩上下文…", "Compacting context…"));
                }
            }
            "/fork" => {
                if let Some(s) = sess_opt {
                    ctrl.daemon
                        .fire_rpc("chat.fork", json!({ "sourceSessionId": s.id }));
                    ctrl.show_toast(t("已分叉新对话", "Forked into a new chat"));
                }
            }
            "/clear" => {
                if let Some(s) = sess_opt {
                    ctrl.daemon
                        .fire_rpc("chat.clear", json!({ "sessionId": s.id }));
                    ctrl.show_toast(t("已清空历史消息", "Chat history cleared"));
                }
            }
            "/schedule" => {
                let sid = sess_opt.map(|s| s.id);
                projects_tasks::open_schedule_form_dialog(ctrl, None, sid);
            }
            _ => {}
        }
    }

    fn send_current_input(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let buf = self.composer_tv.buffer();
        let text = buf
            .text(&buf.start_iter(), &buf.end_iter(), false)
            .trim()
            .to_string();

        // Pure slash command execution
        if text.starts_with('/') && !text.contains(' ') && !text.contains('\n') {
            if slash_commands().iter().any(|(c, _, _)| *c == text) {
                buf.set_text("");
                self.slash_box.set_visible(false);
                self.execute_slash_command(ctrl, &text);
                return;
            }
        }

        // Ensure an active session exists
        if ctrl.state.borrow().active_session().is_none() {
            ctrl.create_new_chat(None);
        }

        let sid = ctrl.state.borrow().active_session_id.clone();
        let staged_preview = ctrl
            .state
            .borrow()
            .staged_attachments
            .get(&sid)
            .cloned()
            .unwrap_or_default();
        if text.is_empty() && staged_preview.is_empty() {
            return;
        }
        if AppState::has_failed_attachments(&staged_preview) {
            ctrl.show_toast(t(
                "有附件上传失败，请点击重试或移除后再发送",
                "Some attachments failed to upload; retry or remove them before sending",
            ));
            return;
        }
        if AppState::has_uploading_attachments(&staged_preview) {
            ctrl.show_toast(t(
                "附件正在上传中，请等待上传完成后再发送",
                "Attachments are still uploading; please wait before sending",
            ));
            return;
        }
        let atts = ctrl
            .state
            .borrow_mut()
            .staged_attachments
            .remove(&sid)
            .unwrap_or_default();

        buf.set_text("");
        self.slash_box.set_visible(false);
        self.refresh_attachments_bar(ctrl);

        if let Some(s) = ctrl.state.borrow_mut().active_session_mut() {
            s.draft_text.clear();
        }

        // Edit & resend flow
        if let Some(edit_uid) = self.editing_msg_id.borrow_mut().take() {
            ctrl.daemon.fire_rpc(
                "chat.editResend",
                json!({
                    "sessionId": sid,
                    "userMessageId": edit_uid,
                    "newText": text,
                    "attachments": atts,
                }),
            );
            return;
        }

        let sess = ctrl.state.borrow().active_session().cloned();
        if let Some(s) = sess {
            let user_msg_id = format!("msg_u_{}", uuid::Uuid::new_v4().simple());
            let asst_msg_id = format!("msg_a_{}", uuid::Uuid::new_v4().simple());
            let params = json!({
                "sessionId": s.id,
                "session": s,
                "text": text,
                "userMessageId": user_msg_id,
                "assistantMessageId": asst_msg_id,
                "attachments": atts,
                "forceMultiAgent": s.multi_agent_mode,
            });
            ctrl.daemon.fire_rpc("chat.send", params);
            self.scroll_to_bottom_soon();
        }
    }

    fn is_near_bottom(&self) -> bool {
        let adj = self.scrolled.vadjustment();
        let upper = adj.upper();
        let page = adj.page_size();
        if upper <= page + 20.0 {
            return true;
        }
        (upper - page - adj.value()) < 90.0
    }

    fn scroll_to_bottom_soon(&self) {
        let sc = self.scrolled.clone();
        glib::idle_add_local_once(move || {
            let adj = sc.vadjustment();
            adj.set_value((adj.upper() - adj.page_size()).max(0.0));
        });
    }
}

fn build_chat_approval_card(
    ctrl: &Rc<AppController>,
    session_id: &str,
    card: &BotApprovalCard,
) -> GtkBox {
    let box_el = GtkBox::new(Orientation::Vertical, 8);
    box_el.add_css_class("milo-approval-card");

    let top = GtkBox::new(Orientation::Horizontal, 8);
    let title = Label::new(Some(&format!(
        "{} · {}",
        t("需要审批", "Approval Required"),
        localize_dynamic(&card.title)
    )));
    title.add_css_class("milo-title");
    title.set_xalign(0.0);
    title.set_hexpand(true);
    top.append(&title);

    if !card.risk_label.is_empty() {
        let risk_txt = localize_dynamic(&card.risk_label);
        let risk = Label::new(Some(&risk_txt));
        risk.add_css_class("milo-badge-warning");
        top.append(&risk);
    }
    box_el.append(&top);

    if !card.command_preview.is_empty() {
        let cmd = Label::new(Some(&card.command_preview));
        cmd.add_css_class("milo-mono");
        cmd.set_xalign(0.0);
        cmd.set_wrap(true);
        cmd.set_selectable(true);
        box_el.append(&cmd);
    }

    let dec = card.decision.to_uppercase();
    if dec == "PENDING" || dec.is_empty() {
        let row = GtkBox::new(Orientation::Horizontal, 8);
        row.set_halign(Align::End);

        let rej = Button::with_label(t("拒绝", "Reject"));
        rej.add_css_class("milo-pill-btn");
        let c1 = ctrl.clone();
        let sid1 = session_id.to_string();
        let cid1 = card.id.clone();
        rej.connect_clicked(move |_| {
            c1.daemon.fire_rpc(
                "chat.resolveApproval",
                json!({ "sessionId": sid1, "cardId": cid1, "approve": false }),
            );
        });

        let ok = Button::with_label(t("允许执行", "Allow"));
        ok.add_css_class("milo-primary-btn");
        let c2 = ctrl.clone();
        let sid2 = session_id.to_string();
        let cid2 = card.id.clone();
        ok.connect_clicked(move |_| {
            c2.daemon.fire_rpc(
                "chat.resolveApproval",
                json!({ "sessionId": sid2, "cardId": cid2, "approve": true }),
            );
        });

        row.append(&rej);
        row.append(&ok);
        box_el.append(&row);
    } else {
        let status = Label::new(Some(if dec == "APPROVED" {
            t("✓ 已允许执行", "✓ Allowed")
        } else {
            t("✕ 已拒绝", "✕ Rejected")
        }));
        status.add_css_class(if dec == "APPROVED" {
            "milo-badge-success"
        } else {
            "milo-badge"
        });
        status.set_halign(Align::Start);
        box_el.append(&status);
    }

    box_el
}

pub fn build_run_diff_card(diff_card: &BotRunDiffCard) -> GtkBox {
    let box_el = GtkBox::new(Orientation::Vertical, 6);
    box_el.add_css_class("milo-card-flat");
    let head_txt = if diff_card.summary.is_empty() {
        t("文件变更摘要", "File Changes Summary").to_string()
    } else {
        localize_dynamic(&diff_card.summary)
    };
    let head = Label::new(Some(&head_txt));
    head.add_css_class("milo-title");
    head.set_xalign(0.0);
    box_el.append(&head);

    for f in &diff_card.files {
        let row = GtkBox::new(Orientation::Horizontal, 8);
        let p = Label::new(Some(&f.path));
        p.add_css_class("milo-mono");
        p.set_xalign(0.0);
        p.set_hexpand(true);
        p.set_ellipsize(pango::EllipsizeMode::Middle);
        row.append(&p);

        let a = Label::new(Some(&format!("+{}", f.additions)));
        a.add_css_class("milo-diff-add");
        let d = Label::new(Some(&format!("-{}", f.deletions)));
        d.add_css_class("milo-diff-del");
        row.append(&a);
        row.append(&d);
        box_el.append(&row);
    }
    box_el
}

pub fn icon_for_tool_kind(kind: &str) -> MiloIcon {
    match kind {
        "shell" => MiloIcon::Code,
        "read" => MiloIcon::File,
        "edit" => MiloIcon::Edit,
        "search" => MiloIcon::Search,
        "web" => MiloIcon::Globe,
        "mcp" => MiloIcon::Plugin,
        "subagent" => MiloIcon::Fork,
        "plan" => MiloIcon::Plan,
        _ => MiloIcon::Zap,
    }
}

pub fn build_semantic_process_step_row(
    step: &BotProcessStep,
    parent_is_streaming: bool,
    group_is_live: bool,
) -> GtkBox {
    let kind = effective_tool_kind(step);
    let status = effective_step_status(step, parent_is_streaming);
    let is_running = status == "running";
    let is_failed = matches!(status, "failed" | "blocked");

    let row = GtkBox::new(Orientation::Vertical, 4);
    row.add_css_class("milo-step-row");

    let top = GtkBox::new(Orientation::Horizontal, 6);
    top.append(&icon_widget(
        if is_running {
            MiloIcon::Clock
        } else if is_failed {
            MiloIcon::CloseCircle
        } else {
            MiloIcon::Check
        },
        12,
        None,
        2.0,
    ));
    top.append(&icon_widget(icon_for_tool_kind(kind), 13, None, 1.9));

    let action_title = step_action_title(step);
    let t_lbl = Label::new(Some(&action_title));
    if is_failed {
        t_lbl.add_css_class("milo-badge-warning");
    } else {
        t_lbl.add_css_class("milo-title");
    }
    t_lbl.set_xalign(0.0);
    t_lbl.set_hexpand(true);
    t_lbl.set_ellipsize(pango::EllipsizeMode::End);
    top.append(&t_lbl);

    let dur_txt = format_step_duration(step, parent_is_streaming);
    if !dur_txt.is_empty() {
        let d_lbl = Label::new(Some(&dur_txt));
        d_lbl.add_css_class("milo-muted");
        if is_running && step.started_at_ms > 0 {
            let weak_d = d_lbl.downgrade();
            let step_clone = step.clone();
            glib::timeout_add_local(std::time::Duration::from_secs(1), move || {
                let Some(lbl) = weak_d.upgrade() else {
                    return glib::ControlFlow::Break;
                };
                if lbl.parent().is_none() {
                    return glib::ControlFlow::Break;
                }
                lbl.set_text(&format_step_duration(&step_clone, true));
                glib::ControlFlow::Continue
            });
        }
        top.append(&d_lbl);
    }
    row.append(&top);

    let target_txt = step_target_text(step);
    if kind == "shell" {
        let cmd_text = if !step.command.trim().is_empty() {
            step.command.trim().to_string()
        } else {
            target_txt
        };
        if !cmd_text.is_empty() {
            let cmd_lbl = Label::new(Some(&format!("$ {}", cmd_text)));
            cmd_lbl.add_css_class("milo-mono");
            cmd_lbl.set_xalign(0.0);
            cmd_lbl.set_wrap(true);
            cmd_lbl.set_wrap_mode(pango::WrapMode::WordChar);
            cmd_lbl.set_selectable(true);
            row.append(&cmd_lbl);
        }
    } else {
        if !target_txt.is_empty() {
            let tgt_lbl = Label::new(Some(&target_txt));
            if matches!(kind, "plan" | "subagent") {
                tgt_lbl.add_css_class("milo-secondary");
            } else {
                tgt_lbl.add_css_class("milo-mono");
            }
            tgt_lbl.set_xalign(0.0);
            tgt_lbl.set_wrap(true);
            tgt_lbl.set_wrap_mode(pango::WrapMode::WordChar);
            tgt_lbl.set_selectable(true);
            row.append(&tgt_lbl);
        }
        if !step.args_summary.is_empty() {
            let chips_box = GtkBox::new(Orientation::Horizontal, 5);
            for arg in &step.args_summary {
                let chip_txt = if arg.key.trim().is_empty() {
                    arg.value.trim().to_string()
                } else {
                    format!("{}: {}", arg.key.trim(), arg.value.trim())
                };
                if chip_txt.is_empty() {
                    continue;
                }
                let chip = Label::new(Some(&chip_txt));
                chip.add_css_class("milo-badge");
                chip.set_ellipsize(pango::EllipsizeMode::End);
                chip.set_max_width_chars(36);
                chips_box.append(&chip);
            }
            let sc = ScrolledWindow::new();
            sc.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
            sc.set_child(Some(&chips_box));
            row.append(&sc);
        }
    }

    let trimmed_out = step.output_log.trim();
    if !trimmed_out.is_empty() && (!group_is_live || is_failed) {
        let preview: String = if trimmed_out.chars().count() > 400 {
            format!("{}…", trimmed_out.chars().take(400).collect::<String>())
        } else {
            trimmed_out.to_string()
        };
        let out_lbl = Label::new(Some(&preview));
        out_lbl.add_css_class("milo-muted");
        out_lbl.set_xalign(0.0);
        out_lbl.set_wrap(true);
        out_lbl.set_wrap_mode(pango::WrapMode::WordChar);
        out_lbl.set_selectable(true);
        row.append(&out_lbl);
    }

    row
}

fn build_model_selector_popover(
    ctrl: &Rc<AppController>,
    sess: &ChatSession,
    catalog: &[ModelOption],
) -> Popover {
    let pop = Popover::new();
    pop.connect_closed(|p| p.unparent());
    let root = GtkBox::new(Orientation::Vertical, 10);
    root.set_width_request(360);

    let title = Label::new(Some(t(
        "选择模型与思考深度",
        "Select Model & Reasoning Effort",
    )));
    title.add_css_class("milo-title");
    title.set_xalign(0.0);
    root.append(&title);

    // Provider segmented tabs (matches macOS/Android session model selector card)
    let mut providers_list: Vec<String> = Vec::new();
    for m in catalog {
        if !m.provider.trim().is_empty() && !providers_list.contains(&m.provider) {
            providers_list.push(m.provider.clone());
        }
    }
    let init_prov = if providers_list.contains(&sess.provider_name) {
        sess.provider_name.clone()
    } else {
        providers_list.first().cloned().unwrap_or_default()
    };
    let active_prov = Rc::new(RefCell::new(init_prov));
    let prov_bar = GtkBox::new(Orientation::Horizontal, 4);
    let prov_scroll = ScrolledWindow::new();
    prov_scroll.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
    prov_scroll.set_child(Some(&prov_bar));
    root.append(&prov_scroll);

    let list = GtkBox::new(Orientation::Vertical, 3);
    let sc = ScrolledWindow::new();
    sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    sc.set_max_content_height(260);
    sc.set_propagate_natural_height(true);
    sc.set_child(Some(&list));
    root.append(&sc);

    let rebuild_fn: Rc<RefCell<Option<Box<dyn Fn()>>>> = Rc::new(RefCell::new(None));
    {
        let rb_ref = rebuild_fn.clone();
        let prov_bar_c = prov_bar.clone();
        let list_c = list.clone();
        let active_prov_c = active_prov.clone();
        let providers_c = providers_list.clone();
        let catalog_c = catalog.to_vec();
        let ctrl_c = ctrl.clone();
        let sess_c = sess.clone();
        let pop_c = pop.clone();

        *rebuild_fn.borrow_mut() = Some(Box::new(move || {
            clear_box(&prov_bar_c);
            clear_box(&list_c);
            let cur_p = active_prov_c.borrow().clone();

            for p_name in &providers_c {
                let tb = Button::new();
                tb.add_css_class(if *p_name == cur_p {
                    "milo-primary-btn"
                } else {
                    "milo-chip-btn"
                });
                let tr = GtkBox::new(Orientation::Horizontal, 4);
                tr.append(&provider_icon_widget(p_name, 13));
                tr.append(&Label::new(Some(p_name)));
                tb.set_child(Some(&tr));
                let ap = active_prov_c.clone();
                let pn = p_name.clone();
                let rb_inner = rb_ref.clone();
                tb.connect_clicked(move |_| {
                    *ap.borrow_mut() = pn.clone();
                    if let Some(f) = rb_inner.borrow().as_ref() {
                        f();
                    }
                });
                prov_bar_c.append(&tb);
            }

            for m in catalog_c.iter().filter(|m| m.provider == cur_p) {
                let is_sel = m.name == sess_c.model_name && m.provider == sess_c.provider_name;
                let btn = Button::new();
                btn.add_css_class("milo-sidebar-row");
                if is_sel {
                    btn.add_css_class("active");
                }
                let r = GtkBox::new(Orientation::Horizontal, 8);
                r.append(&provider_icon_widget(&m.provider, 15));
                let col = GtkBox::new(Orientation::Vertical, 1);
                col.set_hexpand(true);
                let nl = Label::new(Some(&m.name));
                nl.set_xalign(0.0);
                let ctx_str = format_token_count(m.context_window_tokens);
                let tag_loc = localize_dynamic(&m.tag);
                let sub_txt = match (tag_loc.trim().is_empty(), ctx_str.is_empty()) {
                    (false, false) => format!("{tag_loc} · {ctx_str}"),
                    (false, true) => tag_loc,
                    (true, false) => ctx_str,
                    (true, true) => m.provider.clone(),
                };
                let tl = Label::new(Some(&sub_txt));
                tl.add_css_class("milo-muted");
                tl.set_xalign(0.0);
                col.append(&nl);
                col.append(&tl);
                r.append(&col);
                if is_sel {
                    r.append(&icon_widget(MiloIcon::Check, 14, None, 2.0));
                }
                btn.set_child(Some(&r));

                let c = ctrl_c.clone();
                let s_next = sess_c.clone();
                let prov = m.provider.clone();
                let name = m.name.clone();
                let def_eff = m.default_effort.clone();
                let p_pop = pop_c.clone();
                btn.connect_clicked(move |_| {
                    p_pop.popdown();
                    let mut next = s_next.clone();
                    next.provider_name = prov.clone();
                    next.model_name = name.clone();
                    if !def_eff.is_empty() {
                        next.reasoning_effort = def_eff.clone();
                    }
                    c.upsert_session(next);
                });
                list_c.append(&btn);
            }
        }));
        if let Some(f) = rebuild_fn.borrow().as_ref() {
            f();
        }
    }

    // Effort pills (auto-adapts to real selectable tiers from provider backend; omitted when empty)
    let selected_opt = find_model_option(&catalog, &sess.provider_name, &sess.model_name);
    let supported_efforts: Vec<String> = selected_opt
        .map(|o| o.supported_efforts.clone())
        .unwrap_or_else(|| vec!["LOW".into(), "MEDIUM".into(), "HIGH".into()]);
    if !supported_efforts.is_empty() {
        let eff_lbl = Label::new(Some(t("思考深度", "Reasoning Effort")));
        eff_lbl.add_css_class("milo-secondary");
        eff_lbl.set_xalign(0.0);
        root.append(&eff_lbl);

        let eff_row = GtkBox::new(Orientation::Horizontal, 4);
        let active_eff = selected_opt
            .map(|o| o.coerce_effort(&sess.reasoning_effort))
            .unwrap_or_else(|| sess.reasoning_effort.clone());
        for eff in &supported_efforts {
            let b = Button::with_label(effort_label(eff));
            b.add_css_class("milo-chip-btn");
            if active_eff.eq_ignore_ascii_case(eff) {
                b.add_css_class("active");
            }
            let c = ctrl.clone();
            let s_e = sess.clone();
            let p_pop = pop.clone();
            let eff_val = eff.clone();
            b.connect_clicked(move |_| {
                p_pop.popdown();
                let mut next = s_e.clone();
                next.reasoning_effort = eff_val.clone();
                c.upsert_session(next);
            });
            eff_row.append(&b);
        }
        if supported_efforts.len() > 4 {
            let eff_scroll = ScrolledWindow::new();
            eff_scroll.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
            eff_scroll.set_propagate_natural_height(true);
            eff_scroll.set_child(Some(&eff_row));
            root.append(&eff_scroll);
        } else {
            root.append(&eff_row);
        }
    }

    // Fast mode toggle (only when selected model supports Fast mode)
    if selected_opt.map(|o| o.supports_fast_mode).unwrap_or(false) {
    let fast_btn = Button::with_label(if sess.fast_mode {
        t("⚡ Fast 极速通道：已开启", "⚡ Fast Lane: On")
    } else {
        t("⚡ Fast 极速通道：关闭", "⚡ Fast Lane: Off")
    });
    fast_btn.add_css_class("milo-pill-btn");
    if sess.fast_mode {
        fast_btn.add_css_class("active");
    }
    let c_f = ctrl.clone();
    let s_f = sess.clone();
    let p_f = pop.clone();
    fast_btn.connect_clicked(move |_| {
        p_f.popdown();
        let mut next = s_f.clone();
        next.fast_mode = !next.fast_mode;
        c_f.upsert_session(next);
    });
    root.append(&fast_btn);
    }

    pop.set_child(Some(&root));
    pop
}
