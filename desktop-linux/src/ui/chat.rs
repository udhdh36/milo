use crate::icons::{brand_emblem_widget, icon_widget, provider_icon_widget, ring_gauge_widget, MiloIcon};
use crate::markdown::{inline_to_pango, make_rich_label, render_markdown_box};
use crate::models::*;
use crate::state::AppState;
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
        sidebar_btn.set_tooltip_text(Some("切换侧栏 (Ctrl+B)"));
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
                "新对话"
            } else {
                s.title.as_str()
            };
            let title = Label::new(Some(title_str));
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
                let run = Label::new(Some("生成中…"));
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
            more_btn.set_tooltip_text(Some("更多会话操作"));
            more_btn.set_child(Some(&icon_widget(MiloIcon::MoreDots, 17, None, 2.0)));
            let c_m = ctrl.clone();
            let s_m = s.clone();
            more_btn.connect_clicked(move |btn| {
                let pop = Popover::new();
                pop.connect_closed(|p| p.unparent());
                let box_m = GtkBox::new(Orientation::Vertical, 4);
                box_m.set_width_request(170);

                let b_sched = Button::with_label("为此会话创建定时任务");
                b_sched.add_css_class("milo-sidebar-row");
                let cs = c_m.clone();
                let sid_s = s_m.id.clone();
                let ps = pop.clone();
                b_sched.connect_clicked(move |_| {
                    ps.popdown();
                    projects_tasks::open_schedule_form_dialog(&cs, None, Some(sid_s.clone()));
                });
                box_m.append(&b_sched);

                let b_compact = Button::with_label("压缩上下文 (/compact)");
                b_compact.add_css_class("milo-sidebar-row");
                let cc = c_m.clone();
                let sid_c = s_m.id.clone();
                let pc = pop.clone();
                b_compact.connect_clicked(move |_| {
                    pc.popdown();
                    cc.daemon
                        .fire_rpc("chat.compact", json!({ "sessionId": sid_c }));
                    cc.show_toast("正在压缩上下文…");
                });
                box_m.append(&b_compact);

                let b_fork = Button::with_label("分叉对话 (/fork)");
                b_fork.add_css_class("milo-sidebar-row");
                let cf = c_m.clone();
                let sid_f = s_m.id.clone();
                let pf = pop.clone();
                b_fork.connect_clicked(move |_| {
                    pf.popdown();
                    cf.daemon
                        .fire_rpc("chat.fork", json!({ "sourceSessionId": sid_f }));
                    cf.show_toast("已分叉新对话");
                });
                box_m.append(&b_fork);

                let b_clear = Button::with_label("清空历史消息 (/clear)");
                b_clear.add_css_class("milo-sidebar-row");
                let ccl = c_m.clone();
                let sid_cl = s_m.id.clone();
                let pcl = pop.clone();
                b_clear.connect_clicked(move |_| {
                    pcl.popdown();
                    ccl.daemon
                        .fire_rpc("chat.clear", json!({ "sessionId": sid_cl }));
                    ccl.show_toast("已清空对话消息");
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
        insp_btn.set_tooltip_text(Some("切换右侧检查器 (Ctrl+/)"));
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
        let target = self.live_stream_target.borrow();
        if let Some((ref t_sid, ref t_mid, ref body_lbl, ref think_lbl_opt)) = *target {
            if t_sid == session_id && t_mid == message_id {
                let st = ctrl.state.borrow();
                if let Some(sess) = st.sessions.iter().find(|s| s.id == session_id) {
                    if let Some(msg) = sess.messages.iter().rev().find(|m| m.id == message_id) {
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
        drop(target);
        // First chunk for this message: do one clean build so the live handle binds
        self.refresh_messages(ctrl, should_stick);
    }

    pub fn refresh_messages(self: &Rc<Self>, ctrl: &Rc<AppController>, force_scroll: bool) {
        let was_near_bottom = force_scroll || self.is_near_bottom();
        clear_box(&self.messages_box);
        *self.live_stream_target.borrow_mut() = None;

        let (sess_opt, pal, expanded_think, expanded_steps, connected, conn_status) = {
            let st = ctrl.state.borrow();
            (
                st.active_session().cloned(),
                ctrl.palette(),
                st.expanded_thinking.clone(),
                st.expanded_steps.clone(),
                st.connected,
                st.connection_status.clone(),
            )
        };

        let Some(sess) = sess_opt else {
            self.render_empty_welcome(ctrl, connected, &conn_status);
            return;
        };

        if sess.messages.is_empty() {
            self.render_empty_welcome(ctrl, connected, &conn_status);
            return;
        }

        let last_idx = sess.messages.len().saturating_sub(1);
        for (idx, msg) in sess.messages.iter().enumerate() {
            let is_streaming_last = sess.is_running && idx == last_idx && !msg.is_user;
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
                    expanded_steps.contains(&msg.id),
                );
                self.messages_box.append(&row);
            }
        }

        if was_near_bottom {
            self.scroll_to_bottom_soon();
        }
    }

    fn render_empty_welcome(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        connected: bool,
        conn_status: &str,
    ) {
        let wrap = GtkBox::new(Orientation::Vertical, 12);
        wrap.set_halign(Align::Center);
        wrap.set_valign(Align::Center);
        wrap.set_margin_top(72);

        wrap.append(&brand_emblem_widget(56));
        let heading = Label::new(Some("今天想一起完成什么？"));
        heading.add_css_class("milo-hero-title");
        wrap.append(&heading);

        let sub = Label::new(Some(if connected {
            "支持本地 CLI（Antigravity / Claude / Codex）与 API 通道 · 输入 / 查看快捷指令"
        } else {
            conn_status
        }));
        sub.add_css_class("milo-secondary");
        wrap.append(&sub);

        let chips = GtkBox::new(Orientation::Horizontal, 8);
        chips.set_halign(Align::Center);
        chips.set_margin_top(8);
        for (title, prompt) in [
            ("检查当前环境", "帮我检查当前 Ubuntu 系统的 CPU、内存、磁盘与 Tailscale 网络状态"),
            ("代码审查", "请帮我审查当前工作区的最近改动，指出潜在 bug 和性能隐患"),
            ("架构规划", "/plan 帮我设计一个高性能 Rust 并发任务调度器的模块架构"),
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
        let ts = Label::new(Some(&msg.timestamp));
        ts.add_css_class("milo-muted");
        actions.append(&ts);

        let copy_btn = Button::new();
        copy_btn.add_css_class("milo-icon-btn");
        copy_btn.set_tooltip_text(Some("复制消息"));
        copy_btn.set_child(Some(&icon_widget(MiloIcon::Copy, 13, None, 1.85)));
        let c1 = ctrl.clone();
        let t1 = msg.text.clone();
        copy_btn.connect_clicked(move |_| c1.copy_to_clipboard(&t1, "已复制消息"));
        actions.append(&copy_btn);

        let edit_btn = Button::new();
        edit_btn.add_css_class("milo-icon-btn");
        edit_btn.set_tooltip_text(Some("编辑并重新发送"));
        edit_btn.set_child(Some(&icon_widget(MiloIcon::Edit, 13, None, 1.85)));
        let v_ed = self.clone();
        let c_ed = ctrl.clone();
        let mid_ed = msg.id.clone();
        let txt_ed = msg.text.clone();
        edit_btn.connect_clicked(move |_| {
            *v_ed.editing_msg_id.borrow_mut() = Some(mid_ed.clone());
            v_ed.composer_tv.buffer().set_text(&txt_ed);
            v_ed.composer_tv.grab_focus();
            c_ed.show_toast("编辑模式：按 Enter 重新发送，Esc 取消");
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
        steps_expanded: bool,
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
                let pill = Label::new(Some(&format!("思考 · {eff}")));
                pill.add_css_class("milo-badge");
                head.append(&pill);
            }
        }
        if !msg.timestamp.is_empty() {
            let ts = Label::new(Some(&msg.timestamp));
            ts.add_css_class("milo-muted");
            head.append(&ts);
        }
        outer.append(&head);

        // Collapsible Thinking block
        let mut live_think_lbl: Option<Label> = None;
        if !msg.thinking_text.is_empty() || is_streaming {
            let t_card = GtkBox::new(Orientation::Vertical, 6);
            t_card.add_css_class("milo-trace-card");
            if msg.thinking_text.is_empty() {
                t_card.set_visible(false);
            }

            let t_btn = Button::new();
            t_btn.add_css_class("milo-sidebar-row");
            let tr = GtkBox::new(Orientation::Horizontal, 6);
            tr.append(&icon_widget(
                if thinking_expanded || is_streaming {
                    MiloIcon::ChevronDown
                } else {
                    MiloIcon::ChevronRight
                },
                13,
                None,
                2.0,
            ));
            let tl = Label::new(Some(if is_streaming {
                "正在思考…"
            } else {
                "思考过程"
            }));
            tl.add_css_class("milo-secondary");
            tr.append(&tl);
            t_btn.set_child(Some(&tr));
            let c_th = ctrl.clone();
            let mid_th = msg.id.clone();
            let v_th = self.clone();
            t_btn.connect_clicked(move |_| {
                {
                    let mut st = c_th.state.borrow_mut();
                    if !st.expanded_thinking.remove(&mid_th) {
                        st.expanded_thinking.insert(mid_th.clone());
                    }
                }
                v_th.refresh_messages(&c_th, false);
            });
            t_card.append(&t_btn);

            if thinking_expanded || is_streaming {
                let body_t = Label::new(Some(&msg.thinking_text));
                body_t.add_css_class("milo-secondary");
                body_t.set_wrap(true);
                body_t.set_wrap_mode(pango::WrapMode::WordChar);
                body_t.set_xalign(0.0);
                body_t.set_selectable(true);
                t_card.append(&body_t);
                if is_streaming {
                    live_think_lbl = Some(body_t);
                }
            }
            outer.append(&t_card);
        }

        // Collapsible Process Steps (tool executions / blocked notices)
        if !msg.process_steps.is_empty() {
            let s_card = GtkBox::new(Orientation::Vertical, 6);
            s_card.add_css_class("milo-trace-card");
            let s_btn = Button::new();
            s_btn.add_css_class("milo-sidebar-row");
            let sr = GtkBox::new(Orientation::Horizontal, 6);
            sr.append(&icon_widget(
                if steps_expanded {
                    MiloIcon::ChevronDown
                } else {
                    MiloIcon::ChevronRight
                },
                13,
                None,
                2.0,
            ));
            let sl = Label::new(Some(&format!(
                "执行步骤（{} 项）",
                msg.process_steps.len()
            )));
            sl.add_css_class("milo-secondary");
            sr.append(&sl);
            s_btn.set_child(Some(&sr));
            let c_st = ctrl.clone();
            let mid_st = msg.id.clone();
            let v_st = self.clone();
            s_btn.connect_clicked(move |_| {
                {
                    let mut st = c_st.state.borrow_mut();
                    if !st.expanded_steps.remove(&mid_st) {
                        st.expanded_steps.insert(mid_st.clone());
                    }
                }
                v_st.refresh_messages(&c_st, false);
            });
            s_card.append(&s_btn);

            if steps_expanded || is_streaming {
                for step in &msg.process_steps {
                    let row = GtkBox::new(Orientation::Vertical, 3);
                    row.add_css_class("milo-step-row");
                    let top = GtkBox::new(Orientation::Horizontal, 6);
                    let st_title = Label::new(Some(&step.title));
                    st_title.add_css_class(if step.is_warning {
                        "milo-badge-warning"
                    } else {
                        "milo-secondary"
                    });
                    st_title.set_xalign(0.0);
                    st_title.set_hexpand(true);
                    st_title.set_ellipsize(pango::EllipsizeMode::End);
                    top.append(&st_title);
                    if !step.duration_label.is_empty() {
                        let dur = Label::new(Some(&step.duration_label));
                        dur.add_css_class("milo-muted");
                        top.append(&dur);
                    }
                    row.append(&top);

                    if !step.command.is_empty() {
                        let cmd_lbl = Label::new(Some(&step.command));
                        cmd_lbl.add_css_class("milo-mono");
                        cmd_lbl.add_css_class("milo-muted");
                        cmd_lbl.set_xalign(0.0);
                        cmd_lbl.set_wrap(true);
                        cmd_lbl.set_selectable(true);
                        row.append(&cmd_lbl);
                    }
                    if !step.output_log.is_empty() {
                        let preview: String = step.output_log.chars().take(600).collect();
                        let out_lbl = Label::new(Some(&preview));
                        out_lbl.add_css_class("milo-mono");
                        out_lbl.add_css_class("milo-secondary");
                        out_lbl.set_xalign(0.0);
                        out_lbl.set_wrap(true);
                        out_lbl.set_selectable(true);
                        row.append(&out_lbl);
                    }
                    s_card.append(&row);
                }
            }
            outer.append(&s_card);
        }

        // Main Response Body: Fast streaming plain label while running, full rich Markdown once settled!
        if is_streaming {
            let stream_lbl = Label::new(Some(if msg.text.is_empty() {
                "思考与执行中…"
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
        } else if !msg.text.is_empty() {
            let c_link = ctrl.clone();
            let c_copy = ctrl.clone();
            let md_widget = render_markdown_box(
                &msg.text,
                pal,
                Rc::new(move |uri| c_link.open_uri(uri)),
                Rc::new(move |code| c_copy.copy_to_clipboard(code, "已复制代码到剪贴板")),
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
            copy_btn.set_tooltip_text(Some("复制全文"));
            copy_btn.set_child(Some(&icon_widget(MiloIcon::Copy, 14, None, 1.85)));
            let c1 = ctrl.clone();
            let txt1 = msg.text.clone();
            copy_btn.connect_clicked(move |_| c1.copy_to_clipboard(&txt1, "已复制回答"));
            foot.append(&copy_btn);

            let regen_btn = Button::new();
            regen_btn.add_css_class("milo-icon-btn");
            regen_btn.set_tooltip_text(Some("重新生成"));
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
            fork_btn.set_tooltip_text(Some("从此处分叉对话"));
            fork_btn.set_child(Some(&icon_widget(MiloIcon::Fork, 14, None, 1.85)));
            let c3 = ctrl.clone();
            let sid3 = sess.id.clone();
            let mid3 = msg.id.clone();
            fork_btn.connect_clicked(move |_| {
                c3.daemon.fire_rpc(
                    "chat.fork",
                    json!({ "sourceSessionId": sid3, "upToMessageId": mid3 }),
                );
                c3.show_toast("已从此回复分叉新对话");
            });
            foot.append(&fork_btn);
            outer.append(&foot);
        }

        outer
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
            let tag = Label::new(Some("队列中"));
            tag.add_css_class("milo-badge-accent");
            row.append(&tag);
            let txt = Label::new(Some(&qp.text));
            txt.set_xalign(0.0);
            txt.set_hexpand(true);
            txt.set_ellipsize(pango::EllipsizeMode::End);
            row.append(&txt);

            let steer_btn = Button::with_label("立即插队");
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
        attach_btn.set_tooltip_text(Some("添加图片、视频或文件附件"));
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
            let eff_txt = effort_label(&sess.reasoning_effort);
            mb.append(&Label::new(Some(&format!(
                "{} · 思考 · {}",
                sess.model_name, eff_txt
            ))));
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
            let plan_btn = Button::with_label("计划");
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
            let ag_btn = Button::with_label("多 Agent");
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
                ring.set_tooltip_text(Some(&format!(
                    "上下文约 {} / {} tokens ({:.0}%)",
                    toks,
                    win,
                    frac * 100.0
                )));
                ring.set_margin_end(4);
                self.send_btn_slot.append(&ring);
            }

            // Stop button if running + Send button
            if sess.is_running {
                let stop_btn = Button::new();
                stop_btn.add_css_class("milo-stop-circle");
                stop_btn.set_tooltip_text(Some("停止当前生成"));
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
        send_btn.set_tooltip_text(Some("发送 (Enter)"));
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
        let hits: Vec<_> = SLASH_COMMANDS
            .iter()
            .filter(|(cmd, title, _)| {
                cmd.starts_with(&query) || title.to_lowercase().contains(query.trim_start_matches('/'))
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
                    ctrl.show_toast(if on { "已开启计划模式" } else { "已关闭计划模式" });
                }
            }
            "/agents" => {
                if let Some(mut s) = sess_opt {
                    s.multi_agent_mode = !s.multi_agent_mode;
                    let on = s.multi_agent_mode;
                    ctrl.upsert_session(s);
                    ctrl.show_toast(if on {
                        "已开启多 Agent 协同模式"
                    } else {
                        "已关闭多 Agent 协同模式"
                    });
                }
            }
            "/fast" => {
                if let Some(mut s) = sess_opt {
                    s.fast_mode = !s.fast_mode;
                    let on = s.fast_mode;
                    ctrl.upsert_session(s);
                    ctrl.show_toast(if on { "已开启 Fast 极速通道" } else { "已关闭 Fast 极速通道" });
                }
            }
            "/compact" => {
                if let Some(s) = sess_opt {
                    ctrl.daemon
                        .fire_rpc("chat.compact", json!({ "sessionId": s.id }));
                    ctrl.show_toast("正在压缩上下文…");
                }
            }
            "/fork" => {
                if let Some(s) = sess_opt {
                    ctrl.daemon
                        .fire_rpc("chat.fork", json!({ "sourceSessionId": s.id }));
                    ctrl.show_toast("已分叉新对话");
                }
            }
            "/clear" => {
                if let Some(s) = sess_opt {
                    ctrl.daemon
                        .fire_rpc("chat.clear", json!({ "sessionId": s.id }));
                    ctrl.show_toast("已清空历史消息");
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
            if SLASH_COMMANDS.iter().any(|(c, _, _)| *c == text) {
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
            ctrl.show_toast("有附件上传失败，请点击重试或移除后再发送");
            return;
        }
        if AppState::has_uploading_attachments(&staged_preview) {
            ctrl.show_toast("附件正在上传中，请等待上传完成后再发送");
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
    let title = Label::new(Some(&format!("需要审批 · {}", card.title)));
    title.add_css_class("milo-title");
    title.set_xalign(0.0);
    title.set_hexpand(true);
    top.append(&title);

    if !card.risk_label.is_empty() {
        let risk = Label::new(Some(&card.risk_label));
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

        let rej = Button::with_label("拒绝");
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

        let ok = Button::with_label("允许执行");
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
            "✓ 已允许执行"
        } else {
            "✕ 已拒绝"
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
    let head = Label::new(Some(if diff_card.summary.is_empty() {
        "文件变更摘要"
    } else {
        &diff_card.summary
    }));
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

fn build_model_selector_popover(
    ctrl: &Rc<AppController>,
    sess: &ChatSession,
    catalog: &[ModelOption],
) -> Popover {
    let pop = Popover::new();
    pop.connect_closed(|p| p.unparent());
    let root = GtkBox::new(Orientation::Vertical, 10);
    root.set_width_request(320);

    let title = Label::new(Some("选择模型与思考深度"));
    title.add_css_class("milo-title");
    title.set_xalign(0.0);
    root.append(&title);

    let list = GtkBox::new(Orientation::Vertical, 3);
    for m in catalog {
        let btn = Button::new();
        btn.add_css_class("milo-sidebar-row");
        if m.name == sess.model_name && m.provider == sess.provider_name {
            btn.add_css_class("active");
        }
        let r = GtkBox::new(Orientation::Horizontal, 8);
        r.append(&provider_icon_widget(&m.provider, 15));
        let col = GtkBox::new(Orientation::Vertical, 1);
        col.set_hexpand(true);
        let nl = Label::new(Some(&m.name));
        nl.set_xalign(0.0);
        let tl = Label::new(Some(&format!("{} · {}", m.provider, m.tag)));
        tl.add_css_class("milo-muted");
        tl.set_xalign(0.0);
        col.append(&nl);
        col.append(&tl);
        r.append(&col);
        btn.set_child(Some(&r));

        let c = ctrl.clone();
        let s_next = sess.clone();
        let prov = m.provider.clone();
        let name = m.name.clone();
        let def_eff = m.default_effort.clone();
        let p_pop = pop.clone();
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
        list.append(&btn);
    }
    let sc = ScrolledWindow::new();
    sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    sc.set_max_content_height(260);
    sc.set_propagate_natural_height(true);
    sc.set_child(Some(&list));
    root.append(&sc);

    // Effort pills
    let eff_lbl = Label::new(Some("思考深度"));
    eff_lbl.add_css_class("milo-secondary");
    eff_lbl.set_xalign(0.0);
    root.append(&eff_lbl);

    let eff_row = GtkBox::new(Orientation::Horizontal, 4);
    for eff in ["NONE", "LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"] {
        let b = Button::with_label(effort_label(eff));
        b.add_css_class("milo-chip-btn");
        if sess.reasoning_effort.eq_ignore_ascii_case(eff) {
            b.add_css_class("active");
        }
        let c = ctrl.clone();
        let s_e = sess.clone();
        let p_pop = pop.clone();
        b.connect_clicked(move |_| {
            p_pop.popdown();
            let mut next = s_e.clone();
            next.reasoning_effort = eff.to_string();
            c.upsert_session(next);
        });
        eff_row.append(&b);
    }
    root.append(&eff_row);

    // Fast mode toggle
    let fast_btn = Button::with_label(if sess.fast_mode {
        "⚡ Fast 极速通道：已开启"
    } else {
        "⚡ Fast 极速通道：关闭"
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

    pop.set_child(Some(&root));
    pop
}
