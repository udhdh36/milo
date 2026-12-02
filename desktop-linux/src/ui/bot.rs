use crate::avatars::{bot_avatar_widget, group_mosaic_avatar_widget, BOT_AVATAR_CATALOG};
use crate::icons::{icon_widget, MiloIcon};
use crate::markdown::{inline_to_pango, make_rich_label, render_markdown_box};
use crate::models::*;
use crate::state::{AppState, BotMarkReadRequest};
use crate::ui::chat::build_run_diff_card;
use crate::ui::{
    attach_file_drop_target, build_message_attachments_widget, clear_box, make_scrolled_list,
    open_multi_attachment_dialog, populate_staged_attachments_slot, AppController,
};
use gtk4::gdk;
use gtk4::glib;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, CheckButton, Entry, EventControllerKey, FlowBox, Label,
    Orientation, Popover, ScrolledWindow, TextView, WrapMode,
};
use serde_json::json;
use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;

pub struct BotWorkspaceView {
    pub root: GtkBox,
    mode_slot: GtkBox,
    chat_container: GtkBox,
    header_slot: GtkBox,
    topics_slot: GtkBox,
    scrolled: ScrolledWindow,
    messages_box: GtkBox,
    attachments_slot: GtkBox,
    composer_controls_slot: GtkBox,
    composer_tv: TextView,
    send_slot: GtkBox,
    live_stream_targets: RefCell<HashMap<(String, String), Label>>,
}

impl BotWorkspaceView {
    pub fn new(ctrl: &Rc<AppController>) -> Rc<Self> {
        let root = GtkBox::new(Orientation::Vertical, 0);
        root.add_css_class("milo-stage");
        root.set_hexpand(true);
        root.set_vexpand(true);

        let mode_slot = GtkBox::new(Orientation::Vertical, 0);
        mode_slot.set_hexpand(true);
        mode_slot.set_vexpand(true);
        mode_slot.set_visible(false);

        let chat_container = GtkBox::new(Orientation::Vertical, 0);
        chat_container.set_hexpand(true);
        chat_container.set_vexpand(true);

        let header_slot = GtkBox::new(Orientation::Horizontal, 0);
        let topics_slot = GtkBox::new(Orientation::Horizontal, 6);
        chat_container.append(&header_slot);
        chat_container.append(&topics_slot);

        let messages_box = GtkBox::new(Orientation::Vertical, 14);
        messages_box.set_margin_top(16);
        messages_box.set_margin_bottom(22);
        messages_box.set_margin_start(24);
        messages_box.set_margin_end(24);
        messages_box.set_halign(Align::Center);
        messages_box.set_hexpand(true);
        messages_box.set_width_request(560);

        let scrolled = ScrolledWindow::new();
        scrolled.set_vexpand(true);
        scrolled.set_hexpand(true);
        scrolled.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        scrolled.set_child(Some(&messages_box));
        chat_container.append(&scrolled);

        let dock_wrap = GtkBox::new(Orientation::Vertical, 4);
        dock_wrap.set_margin_start(24);
        dock_wrap.set_margin_end(24);
        dock_wrap.set_margin_bottom(16);
        dock_wrap.set_halign(Align::Center);
        dock_wrap.set_hexpand(true);

        let shell = GtkBox::new(Orientation::Vertical, 6);
        shell.add_css_class("milo-composer-shell");
        shell.set_width_request(620);

        let attachments_slot = GtkBox::new(Orientation::Horizontal, 6);
        attachments_slot.set_visible(false);
        shell.append(&attachments_slot);

        let composer_tv = TextView::new();
        composer_tv.add_css_class("milo-composer-textview");
        composer_tv.set_wrap_mode(WrapMode::WordChar);
        composer_tv.set_accepts_tab(false);
        let tv_sc = ScrolledWindow::new();
        tv_sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        tv_sc.set_min_content_height(40);
        tv_sc.set_max_content_height(150);
        tv_sc.set_propagate_natural_height(true);
        tv_sc.set_child(Some(&composer_tv));
        shell.append(&tv_sc);

        let bottom = GtkBox::new(Orientation::Horizontal, 6);
        let composer_controls_slot = GtkBox::new(Orientation::Horizontal, 6);
        composer_controls_slot.set_hexpand(true);
        let send_slot = GtkBox::new(Orientation::Horizontal, 4);
        bottom.append(&composer_controls_slot);
        bottom.append(&send_slot);
        shell.append(&bottom);
        dock_wrap.append(&shell);
        chat_container.append(&dock_wrap);

        // Drag-and-drop file upload onto Bot composer
        let c_drop = ctrl.clone();
        attach_file_drop_target(
            &shell,
            ctrl,
            true,
            Rc::new(move || c_drop.state.borrow().active_bot_conv_id.clone()),
        );

        root.append(&mode_slot);
        root.append(&chat_container);

        let view = Rc::new(Self {
            root,
            mode_slot,
            chat_container,
            header_slot,
            topics_slot,
            scrolled,
            messages_box,
            attachments_slot,
            composer_controls_slot,
            composer_tv: composer_tv.clone(),
            send_slot,
            live_stream_targets: RefCell::new(HashMap::new()),
        });

        let key_ctrl = EventControllerKey::new();
        let v_k = view.clone();
        let c_k = ctrl.clone();
        key_ctrl.connect_key_pressed(move |_, key, _, mods| {
            if (key == gdk::Key::Return || key == gdk::Key::KP_Enter)
                && !mods.contains(gdk::ModifierType::SHIFT_MASK)
            {
                v_k.send_bot_message(&c_k);
                return glib::Propagation::Stop;
            }
            glib::Propagation::Proceed
        });
        composer_tv.add_controller(key_ctrl);

        view.refresh_full(ctrl);
        view
    }

    pub fn refresh_full(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let mode = ctrl.state.borrow().bot_view_mode;
        match mode {
            BotViewMode::Chat => {
                self.mode_slot.set_visible(false);
                self.chat_container.set_visible(true);
                self.refresh_header(ctrl);
                self.refresh_topics(ctrl);
                self.refresh_messages(ctrl, false);
                self.refresh_attachments_bar(ctrl);
                self.refresh_composer(ctrl);
            }
            BotViewMode::Profile => {
                self.chat_container.set_visible(false);
                self.mode_slot.set_visible(true);
                clear_box(&self.mode_slot);
                self.mode_slot.append(&build_bot_profile_page(ctrl));
            }
            BotViewMode::CreateBot => {
                self.chat_container.set_visible(false);
                self.mode_slot.set_visible(true);
                clear_box(&self.mode_slot);
                self.mode_slot.append(&build_create_bot_page(ctrl));
            }
            BotViewMode::CreateGroup => {
                self.chat_container.set_visible(false);
                self.mode_slot.set_visible(true);
                clear_box(&self.mode_slot);
                self.mode_slot.append(&build_create_group_page(ctrl));
            }
        }
    }

    pub fn apply_stream_chunk(self: &Rc<Self>, ctrl: &Rc<AppController>, conv_id: &str, bubble_id: &str) {
        let near = self.is_near_bottom();
        let targets = self.live_stream_targets.borrow();
        if let Some(lbl) = targets.get(&(conv_id.to_string(), bubble_id.to_string())) {
            let st = ctrl.state.borrow();
            if let Some(conv) = st.bot_conversations.iter().find(|c| c.id == conv_id) {
                if let Some(b) = st
                    .active_bot_bubbles(conv)
                    .iter()
                    .rev()
                    .find(|b| b.id == bubble_id)
                {
                    lbl.set_text(&b.text);
                    if near {
                        self.scroll_to_bottom_soon();
                    }
                    return;
                }
            }
        }
        drop(targets);
        self.refresh_messages(ctrl, near);
    }

    fn refresh_header(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.header_slot);
        let bar = GtkBox::new(Orientation::Horizontal, 8);
        bar.add_css_class("milo-topbar");
        bar.set_hexpand(true);

        let sb_btn = Button::new();
        sb_btn.add_css_class("milo-icon-btn");
        sb_btn.set_child(Some(&icon_widget(MiloIcon::PanelLeft, 17, None, 1.85)));
        let c_sb = ctrl.clone();
        sb_btn.connect_clicked(move |_| c_sb.toggle_sidebar());
        bar.append(&sb_btn);

        let (conv_opt, bots, is_dark) = {
            let st = ctrl.state.borrow();
            (st.active_bot_conv().cloned(), st.bots.clone(), st.effective_dark())
        };

        if let Some(conv) = conv_opt {
            let is_group = conv.kind.eq_ignore_ascii_case("GROUP");
            if is_group {
                let members: Vec<BotContact> = conv
                    .member_bot_ids
                    .iter()
                    .filter_map(|id| bots.iter().find(|b| &b.id == id).cloned())
                    .collect();
                bar.append(&group_mosaic_avatar_widget(&members, 28, is_dark));
            } else if let Some(bot) = bots.iter().find(|b| b.id == conv.bot_id) {
                bar.append(&bot_avatar_widget(&bot.avatar_style, &bot.avatar_color, 28, is_dark));
            }

            let col = GtkBox::new(Orientation::Vertical, 1);
            col.set_hexpand(true);
            let title = Label::new(Some(&conv.title));
            title.add_css_class("milo-title");
            title.set_xalign(0.0);
            col.append(&title);
            if !conv.live_status_text.is_empty() {
                let st_lbl = Label::new(Some(&conv.live_status_text));
                st_lbl.add_css_class("milo-muted");
                st_lbl.set_xalign(0.0);
                col.append(&st_lbl);
            }
            bar.append(&col);

            if is_group {
                let (mode_lbl, _) = discussion_mode_label(&conv.discussion_mode);
                let dm_btn = Button::with_label(mode_lbl);
                dm_btn.add_css_class("milo-chip-btn");
                let c_dm = ctrl.clone();
                let conv_dm = conv.clone();
                dm_btn.connect_clicked(move |btn| {
                    let pop = Popover::new();
                    pop.connect_closed(|p| p.unparent());
                    let bx = GtkBox::new(Orientation::Vertical, 4);
                    for mode in ["MENTION_ONLY", "PARALLEL", "ROUNDTABLE", "BLIND_REVIEW"] {
                        let (l, d) = discussion_mode_label(mode);
                        let item = Button::with_label(&format!("{l} — {d}"));
                        item.add_css_class("milo-sidebar-row");
                        let c2 = c_dm.clone();
                        let cv2 = conv_dm.clone();
                        let p2 = pop.clone();
                        item.connect_clicked(move |_| {
                            p2.popdown();
                            let mut next = cv2.without_drafts();
                            next.discussion_mode = mode.into();
                            if let Ok(v) = serde_json::to_value(&next) {
                                c2.daemon.fire_rpc("botConv.upsert", v);
                            }
                        });
                        bx.append(&item);
                    }
                    pop.set_child(Some(&bx));
                    pop.set_parent(btn);
                    pop.popup();
                });
                bar.append(&dm_btn);
            } else {
                let prof_btn = Button::with_label("资料与记忆");
                prof_btn.add_css_class("milo-chip-btn");
                let c_p = ctrl.clone();
                let bid = conv.bot_id.clone();
                prof_btn.connect_clicked(move |_| {
                    {
                        let mut st = c_p.state.borrow_mut();
                        st.viewing_bot_profile_id = Some(bid.clone());
                        st.bot_view_mode = BotViewMode::Profile;
                    }
                    c_p.refresh_stage();
                });
                bar.append(&prof_btn);
            }
        } else {
            let title = Label::new(Some("助手工作区"));
            title.add_css_class("milo-title");
            bar.append(&title);
        }

        self.header_slot.append(&bar);
    }

    fn refresh_topics(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.topics_slot);
        let conv_opt = ctrl.state.borrow().active_bot_conv().cloned();
        let Some(conv) = conv_opt else {
            self.topics_slot.set_visible(false);
            return;
        };
        if conv.topics.is_empty() && conv.side_chats.is_empty() {
            self.topics_slot.set_visible(false);
            return;
        }
        self.topics_slot.set_visible(true);
        self.topics_slot.set_margin_start(14);
        self.topics_slot.set_margin_end(14);
        self.topics_slot.set_margin_top(6);

        let main_btn = Button::with_label("主频道");
        main_btn.add_css_class("milo-chip-btn");
        if conv.active_topic_id.is_none() && conv.active_side_chat_id.is_none() {
            main_btn.add_css_class("active");
        }
        let c0 = ctrl.clone();
        let cv0 = conv.clone();
        main_btn.connect_clicked(move |_| {
            let mut next = cv0.without_drafts();
            next.active_topic_id = None;
            next.active_side_chat_id = None;
            next.unread_count = 0;
            {
                let mut st = c0.state.borrow_mut();
                let snap = st
                    .bot_conversations
                    .iter_mut()
                    .find(|x| x.id == next.id)
                    .map(|cv| {
                        cv.active_topic_id = None;
                        cv.active_side_chat_id = None;
                        cv.unread_count = 0;
                        cv.clone()
                    });
                if let Some(snap) = snap {
                    st.record_bot_read_watermark(&snap, None, None, false);
                }
            }
            if let Ok(v) = serde_json::to_value(&next) {
                c0.daemon.fire_rpc("botConv.upsert", v);
            }
            c0.send_bot_conv_mark_read(BotMarkReadRequest {
                conversation_id: next.id.clone(),
                topic_id: None,
                side_chat_id: None,
                clear_all_scopes: false,
            });
            c0.refresh_all();
        });
        self.topics_slot.append(&main_btn);

        for tp in &conv.topics {
            let b = Button::with_label(&format!("# {}", tp.title));
            b.add_css_class("milo-chip-btn");
            if conv.active_topic_id.as_deref() == Some(tp.id.as_str()) {
                b.add_css_class("active");
            }
            let c1 = ctrl.clone();
            let cv1 = conv.clone();
            let tid = tp.id.clone();
            b.connect_clicked(move |_| {
                let mut next = cv1.without_drafts();
                next.active_topic_id = Some(tid.clone());
                next.active_side_chat_id = None;
                next.unread_count = 0;
                if let Some(t) = next.topics.iter_mut().find(|t| t.id == tid) {
                    t.has_unread = false;
                }
                {
                    let mut st = c1.state.borrow_mut();
                    let snap = st
                        .bot_conversations
                        .iter_mut()
                        .find(|x| x.id == next.id)
                        .map(|cv| {
                            cv.active_topic_id = Some(tid.clone());
                            cv.active_side_chat_id = None;
                            cv.unread_count = 0;
                            if let Some(t) = cv.topics.iter_mut().find(|t| t.id == tid) {
                                t.has_unread = false;
                            }
                            cv.clone()
                        });
                    if let Some(snap) = snap {
                        st.record_bot_read_watermark(&snap, Some(&tid), None, false);
                    }
                }
                if let Ok(v) = serde_json::to_value(&next) {
                    c1.daemon.fire_rpc("botConv.upsert", v);
                }
                c1.send_bot_conv_mark_read(BotMarkReadRequest {
                    conversation_id: next.id.clone(),
                    topic_id: Some(tid.clone()),
                    side_chat_id: None,
                    clear_all_scopes: false,
                });
                c1.refresh_all();
            });
            self.topics_slot.append(&b);
        }

        for sc in &conv.side_chats {
            let b = Button::with_label(&format!("旁聊 · {}", sc.title));
            b.add_css_class("milo-chip-btn");
            if conv.active_side_chat_id.as_deref() == Some(sc.id.as_str()) {
                b.add_css_class("active");
            }
            let c2 = ctrl.clone();
            let cv2 = conv.clone();
            let sid = sc.id.clone();
            b.connect_clicked(move |_| {
                let mut next = cv2.without_drafts();
                next.active_side_chat_id = Some(sid.clone());
                next.active_topic_id = None;
                next.unread_count = 0;
                if let Some(s) = next.side_chats.iter_mut().find(|s| s.id == sid) {
                    s.has_unread = false;
                }
                {
                    let mut st = c2.state.borrow_mut();
                    let snap = st
                        .bot_conversations
                        .iter_mut()
                        .find(|x| x.id == next.id)
                        .map(|cv| {
                            cv.active_side_chat_id = Some(sid.clone());
                            cv.active_topic_id = None;
                            cv.unread_count = 0;
                            if let Some(s) = cv.side_chats.iter_mut().find(|s| s.id == sid) {
                                s.has_unread = false;
                            }
                            cv.clone()
                        });
                    if let Some(snap) = snap {
                        st.record_bot_read_watermark(&snap, None, Some(&sid), false);
                    }
                }
                if let Ok(v) = serde_json::to_value(&next) {
                    c2.daemon.fire_rpc("botConv.upsert", v);
                }
                c2.send_bot_conv_mark_read(BotMarkReadRequest {
                    conversation_id: next.id.clone(),
                    topic_id: None,
                    side_chat_id: Some(sid.clone()),
                    clear_all_scopes: false,
                });
                c2.refresh_all();
            });
            self.topics_slot.append(&b);
        }
    }

    pub fn refresh_messages(self: &Rc<Self>, ctrl: &Rc<AppController>, force_scroll: bool) {
        let near = force_scroll || self.is_near_bottom();
        clear_box(&self.messages_box);
        self.live_stream_targets.borrow_mut().clear();

        let (conv_opt, bots, pal) = {
            let st = ctrl.state.borrow();
            (st.active_bot_conv().cloned(), st.bots.clone(), ctrl.palette())
        };

        let Some(conv) = conv_opt else {
            let empty = GtkBox::new(Orientation::Vertical, 12);
            empty.set_halign(Align::Center);
            empty.set_margin_top(80);
            empty.append(&icon_widget(MiloIcon::Bot, 38, None, 1.7));
            let t = Label::new(Some("选择一个助手，或创建新的专属助手与协作群"));
            t.add_css_class("milo-title");
            empty.append(&t);
            let btns = GtkBox::new(Orientation::Horizontal, 8);
            btns.set_halign(Align::Center);
            let b1 = Button::with_label("新建助手");
            b1.add_css_class("milo-primary-btn");
            let c1 = ctrl.clone();
            b1.connect_clicked(move |_| {
                c1.state.borrow_mut().bot_view_mode = BotViewMode::CreateBot;
                c1.refresh_stage();
            });
            let b2 = Button::with_label("新建团队群");
            b2.add_css_class("milo-pill-btn");
            let c2 = ctrl.clone();
            b2.connect_clicked(move |_| {
                c2.state.borrow_mut().bot_view_mode = BotViewMode::CreateGroup;
                c2.refresh_stage();
            });
            btns.append(&b1);
            btns.append(&b2);
            empty.append(&btns);
            self.messages_box.append(&empty);
            return;
        };

        let bubbles: Vec<BotChatBubble> = ctrl.state.borrow().active_bot_bubbles(&conv).to_vec();
        let is_running = conv.run_state.eq_ignore_ascii_case("RUNNING");
        let last_idx = bubbles.len().saturating_sub(1);

        if !conv.tickets.is_empty() {
            let tk_box = GtkBox::new(Orientation::Vertical, 4);
            tk_box.add_css_class("milo-card-flat");
            for tk in &conv.tickets {
                let tk_lbl = Label::new(Some(&format!(
                    "[{}] {} · {}",
                    ticket_status_label(&tk.status),
                    tk.title,
                    tk.engine_name
                )));
                tk_lbl.add_css_class("milo-secondary");
                tk_lbl.set_xalign(0.0);
                tk_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
                tk_box.append(&tk_lbl);
            }
            self.messages_box.append(&tk_box);
        }

        for (idx, b) in bubbles.iter().enumerate() {
            let streaming = is_running
                && !b.is_from_user
                && (b.delivery_status.eq_ignore_ascii_case("REPLYING")
                    || (idx == last_idx && b.delivery_status.is_empty()));

            if b.is_from_user {
                let outer = GtkBox::new(Orientation::Vertical, 3);
                outer.set_halign(Align::End);
                let bub = GtkBox::new(Orientation::Vertical, 6);
                bub.add_css_class("milo-user-bubble");
                if !b.attachments.is_empty() {
                    bub.append(&build_message_attachments_widget(ctrl, &b.attachments, &pal));
                }
                if !b.text.is_empty() || b.attachments.is_empty() {
                    let cl = ctrl.clone();
                    let lbl = make_rich_label(
                        &inline_to_pango(&b.text, &pal),
                        Rc::new(move |u| cl.open_uri(u)),
                    );
                    lbl.add_css_class("milo-chat-body");
                    lbl.set_max_width_chars(60);
                    bub.append(&lbl);
                }
                outer.append(&bub);
                self.messages_box.append(&outer);
                continue;
            }

            let row = GtkBox::new(Orientation::Horizontal, 10);
            let speaker_id = b.speaker_bot_id.as_deref().unwrap_or(&conv.bot_id);
            let speaker = bots.iter().find(|x| x.id == speaker_id);
            let av_style = speaker.map(|s| s.avatar_style.as_str()).unwrap_or("WISE_OWL");
            let av_col = speaker.map(|s| s.avatar_color.as_str()).unwrap_or("#4F46E5");
            let av = bot_avatar_widget(av_style, av_col, 32, pal.is_dark);
            av.set_valign(Align::Start);
            row.append(&av);

            let col = GtkBox::new(Orientation::Vertical, 6);
            col.set_hexpand(true);

            let meta = GtkBox::new(Orientation::Horizontal, 6);
            let name = Label::new(Some(speaker.map(|s| s.name.as_str()).unwrap_or("助手")));
            name.add_css_class("milo-title");
            meta.append(&name);
            if let Some(ref eng) = b.engine_badge {
                let eb = Label::new(Some(eng));
                eb.add_css_class("milo-badge");
                meta.append(&eb);
            }
            if !b.activity_label.is_empty() {
                let al = Label::new(Some(&b.activity_label));
                al.add_css_class("milo-badge-accent");
                meta.append(&al);
            }
            col.append(&meta);

            let bub = GtkBox::new(Orientation::Vertical, 8);
            bub.add_css_class("milo-bot-bubble");

            if streaming {
                let lbl = Label::new(Some(if b.text.is_empty() {
                    "正在回复…"
                } else {
                    &b.text
                }));
                lbl.add_css_class("milo-chat-body");
                lbl.set_wrap(true);
                lbl.set_xalign(0.0);
                lbl.set_selectable(true);
                bub.append(&lbl);
                self.live_stream_targets
                    .borrow_mut()
                    .insert((conv.id.clone(), b.id.clone()), lbl);
            } else if !b.text.is_empty() {
                let cl = ctrl.clone();
                let cc = ctrl.clone();
                bub.append(&render_markdown_box(
                    &b.text,
                    &pal,
                    Rc::new(move |u| cl.open_uri(u)),
                    Rc::new(move |c| cc.copy_to_clipboard(c, "已复制代码")),
                ));
            }

            // Bot-generated / received images, videos, and files
            if !b.attachments.is_empty() {
                bub.append(&build_message_attachments_widget(ctrl, &b.attachments, &pal));
            }

            // Bot Approval Card
            if let Some(ref ap) = b.approval_card {
                let card = GtkBox::new(Orientation::Vertical, 6);
                card.add_css_class("milo-approval-card");
                let t = Label::new(Some(&format!("审批请求 · {}", ap.title)));
                t.add_css_class("milo-title");
                t.set_xalign(0.0);
                card.append(&t);
                if !ap.command_preview.is_empty() {
                    let cmd = Label::new(Some(&ap.command_preview));
                    cmd.add_css_class("milo-mono");
                    cmd.set_xalign(0.0);
                    cmd.set_wrap(true);
                    card.append(&cmd);
                }
                if ap.decision.eq_ignore_ascii_case("PENDING") || ap.decision.is_empty() {
                    let r = GtkBox::new(Orientation::Horizontal, 6);
                    r.set_halign(Align::End);
                    let no = Button::with_label("拒绝");
                    no.add_css_class("milo-pill-btn");
                    let c1 = ctrl.clone();
                    let cid1 = conv.id.clone();
                    let bid1 = b.id.clone();
                    no.connect_clicked(move |_| {
                        c1.daemon.fire_rpc(
                            "bot.resolveApproval",
                            json!({ "conversationId": cid1, "bubbleId": bid1, "approve": false }),
                        );
                    });
                    let yes = Button::with_label("允许");
                    yes.add_css_class("milo-primary-btn");
                    let c2 = ctrl.clone();
                    let cid2 = conv.id.clone();
                    let bid2 = b.id.clone();
                    yes.connect_clicked(move |_| {
                        c2.daemon.fire_rpc(
                            "bot.resolveApproval",
                            json!({ "conversationId": cid2, "bubbleId": bid2, "approve": true }),
                        );
                    });
                    r.append(&no);
                    r.append(&yes);
                    card.append(&r);
                } else {
                    let st = Label::new(Some(if ap.decision.eq_ignore_ascii_case("APPROVED") {
                        "✓ 已允许"
                    } else {
                        "✕ 已拒绝"
                    }));
                    st.add_css_class("milo-badge");
                    st.set_halign(Align::Start);
                    card.append(&st);
                }
                bub.append(&card);
            }

            // Bot Question Card
            if let Some(ref q) = b.question_card {
                let qcard = GtkBox::new(Orientation::Vertical, 6);
                qcard.add_css_class("milo-card-flat");
                let ql = Label::new(Some(&q.question));
                ql.add_css_class("milo-title");
                ql.set_xalign(0.0);
                ql.set_wrap(true);
                qcard.append(&ql);
                let opts = GtkBox::new(Orientation::Horizontal, 6);
                for opt in &q.options {
                    let ob = Button::with_label(opt);
                    ob.add_css_class("milo-pill-btn");
                    if q.selected_option.as_deref() == Some(opt.as_str()) {
                        ob.add_css_class("active");
                    }
                    let cq = ctrl.clone();
                    let cid_q = conv.id.clone();
                    let bid_q = b.id.clone();
                    let opt_s = opt.clone();
                    ob.connect_clicked(move |_| {
                        cq.daemon.fire_rpc(
                            "bot.answerQuestion",
                            json!({ "conversationId": cid_q, "bubbleId": bid_q, "option": opt_s }),
                        );
                    });
                    opts.append(&ob);
                }
                qcard.append(&opts);
                bub.append(&qcard);
            }

            // Bot Takeover Card
            if let Some(ref tk) = b.takeover_card {
                let tcard = GtkBox::new(Orientation::Vertical, 6);
                tcard.add_css_class("milo-approval-card");
                let tl = Label::new(Some(&format!("人工接管 · {}", tk.title)));
                tl.add_css_class("milo-title");
                tl.set_xalign(0.0);
                tcard.append(&tl);
                let dl = Label::new(Some(&tk.detail));
                dl.set_wrap(true);
                dl.set_xalign(0.0);
                tcard.append(&dl);
                if !tk.is_resolved {
                    let done = Button::with_label("我已完成操作，继续执行");
                    done.add_css_class("milo-primary-btn");
                    done.set_halign(Align::End);
                    let ct = ctrl.clone();
                    let cid_t = conv.id.clone();
                    let bid_t = b.id.clone();
                    done.connect_clicked(move |_| {
                        ct.daemon.fire_rpc(
                            "bot.resolveTakeover",
                            json!({ "conversationId": cid_t, "bubbleId": bid_t }),
                        );
                    });
                    tcard.append(&done);
                }
                bub.append(&tcard);
            }

            // Bot Run Diff Card
            if let Some(ref rd) = b.run_diff_card {
                if !rd.files.is_empty() {
                    bub.append(&build_run_diff_card(rd));
                }
            }

            col.append(&bub);

            // Reactions bar
            if !b.reactions.is_empty() {
                let rx_row = GtkBox::new(Orientation::Horizontal, 4);
                for rx in &b.reactions {
                    let chip = Label::new(Some(&rx.emoji));
                    chip.add_css_class("milo-badge");
                    rx_row.append(&chip);
                }
                col.append(&rx_row);
            }

            row.append(&col);
            self.messages_box.append(&row);
        }

        if near {
            self.scroll_to_bottom_soon();
        }
    }

    pub fn refresh_attachments_bar(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let cid = ctrl
            .state
            .borrow()
            .active_bot_conv_id
            .clone()
            .unwrap_or_default();
        let atts = ctrl
            .state
            .borrow()
            .bot_staged_attachments
            .get(&cid)
            .cloned()
            .unwrap_or_default();
        populate_staged_attachments_slot(&self.attachments_slot, ctrl, true, &atts);
    }

    fn refresh_composer(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.composer_controls_slot);
        clear_box(&self.send_slot);

        let (conv_opt, bots, pal) = {
            let st = ctrl.state.borrow();
            (st.active_bot_conv().cloned(), st.bots.clone(), ctrl.palette())
        };

        if let Some(conv) = conv_opt {
            // Attach file button (+) for Bot conversations
            let attach_btn = Button::new();
            attach_btn.add_css_class("milo-icon-btn");
            attach_btn.set_tooltip_text(Some("添加图片、视频或文件附件"));
            attach_btn.set_child(Some(&icon_widget(MiloIcon::Plus, 16, None, 2.0)));
            let c_att = ctrl.clone();
            let cid_att = conv.id.clone();
            attach_btn.connect_clicked(move |_| {
                open_multi_attachment_dialog(&c_att, true, cid_att.clone());
            });
            self.composer_controls_slot.append(&attach_btn);
            if conv.kind.eq_ignore_ascii_case("GROUP") {
                let mention_btn = Button::with_label("@ 队友");
                mention_btn.add_css_class("milo-chip-btn");
                let tv = self.composer_tv.clone();
                let members: Vec<BotContact> = conv
                    .member_bot_ids
                    .iter()
                    .filter_map(|id| bots.iter().find(|b| &b.id == id).cloned())
                    .collect();
                mention_btn.connect_clicked(move |btn| {
                    let pop = Popover::new();
                    pop.connect_closed(|p| p.unparent());
                    let bx = GtkBox::new(Orientation::Vertical, 4);
                    for m in &members {
                        let handle = if m.handle.is_empty() {
                            format!("@{}", m.name)
                        } else {
                            m.handle.clone()
                        };
                        let item = Button::with_label(&format!("{} ({})", m.name, handle));
                        item.add_css_class("milo-sidebar-row");
                        let tv2 = tv.clone();
                        let p2 = pop.clone();
                        item.connect_clicked(move |_| {
                            p2.popdown();
                            let buf = tv2.buffer();
                            let mut end = buf.end_iter();
                            buf.insert(&mut end, &format!("{handle} "));
                            tv2.grab_focus();
                        });
                        bx.append(&item);
                    }
                    pop.set_child(Some(&bx));
                    pop.set_parent(btn);
                    pop.popup();
                });
                self.composer_controls_slot.append(&mention_btn);
            }

            if conv.run_state.eq_ignore_ascii_case("RUNNING") {
                let stop_btn = Button::new();
                stop_btn.add_css_class("milo-stop-circle");
                stop_btn.set_child(Some(&icon_widget(MiloIcon::Stop, 14, Some("#FFFFFF"), 2.0)));
                let c_st = ctrl.clone();
                let cid = conv.id.clone();
                stop_btn.connect_clicked(move |_| {
                    c_st.daemon
                        .fire_rpc("bot.stop", json!({ "conversationId": cid }));
                });
                self.send_slot.append(&stop_btn);
            }
        }

        let send_btn = Button::new();
        send_btn.add_css_class("milo-send-circle");
        send_btn.set_child(Some(&icon_widget(MiloIcon::SendUp, 16, Some(&pal.on_accent), 2.2)));
        let v = self.clone();
        let c = ctrl.clone();
        send_btn.connect_clicked(move |_| v.send_bot_message(&c));
        self.send_slot.append(&send_btn);
    }

    fn send_bot_message(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let buf = self.composer_tv.buffer();
        let text = buf
            .text(&buf.start_iter(), &buf.end_iter(), false)
            .trim()
            .to_string();
        let conv_opt = ctrl.state.borrow().active_bot_conv().cloned();
        let Some(conv) = conv_opt else {
            ctrl.show_toast("请先选择或创建一个助手对话");
            return;
        };
        let staged_preview = ctrl
            .state
            .borrow()
            .bot_staged_attachments
            .get(&conv.id)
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
            .bot_staged_attachments
            .remove(&conv.id)
            .unwrap_or_default();
        buf.set_text("");
        self.refresh_attachments_bar(ctrl);
        {
            let mut st = ctrl.state.borrow_mut();
            let snap = st
                .bot_conversations
                .iter_mut()
                .find(|x| x.id == conv.id)
                .map(|cv| {
                    cv.unread_count = 0;
                    let tid = cv.active_topic_id.clone();
                    let sid = cv.active_side_chat_id.clone();
                    (cv.clone(), tid, sid)
                });
            if let Some((snap, tid, sid)) = snap {
                st.record_bot_read_watermark(&snap, tid.as_deref(), sid.as_deref(), false);
            }
        }
        ctrl.daemon.fire_rpc(
            "bot.send",
            json!({
                "conversationId": conv.id,
                "text": text,
                "topicId": conv.active_topic_id,
                "sideChatId": conv.active_side_chat_id,
                "attachments": atts,
            }),
        );
        self.scroll_to_bottom_soon();
    }

    fn is_near_bottom(&self) -> bool {
        let adj = self.scrolled.vadjustment();
        let upper = adj.upper();
        let page = adj.page_size();
        upper <= page + 20.0 || (upper - page - adj.value()) < 90.0
    }

    fn scroll_to_bottom_soon(&self) {
        let sc = self.scrolled.clone();
        glib::idle_add_local_once(move || {
            let adj = sc.vadjustment();
            adj.set_value((adj.upper() - adj.page_size()).max(0.0));
        });
    }
}

fn build_bot_profile_page(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    let (bot_opt, is_dark) = {
        let st = ctrl.state.borrow();
        let bid = st.viewing_bot_profile_id.as_deref().unwrap_or("");
        (st.bot_by_id(bid).cloned(), st.effective_dark())
    };
    let Some(bot) = bot_opt else {
        return root;
    };

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let back = Button::with_label("← 返回对话");
    back.add_css_class("milo-chip-btn");
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.state.borrow_mut().bot_view_mode = BotViewMode::Chat;
        c_b.refresh_stage();
    });
    bar.append(&back);
    let t = Label::new(Some(&format!("{} · 助手档案", bot.name)));
    t.add_css_class("milo-title");
    bar.append(&t);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 14);
    body.set_margin_top(20);
    body.set_margin_bottom(24);
    body.set_margin_start(28);
    body.set_margin_end(28);
    body.set_width_request(560);
    body.set_halign(Align::Center);

    let head = GtkBox::new(Orientation::Horizontal, 16);
    head.add_css_class("milo-card");
    head.append(&bot_avatar_widget(&bot.avatar_style, &bot.avatar_color, 64, is_dark));
    let info = GtkBox::new(Orientation::Vertical, 4);
    info.set_hexpand(true);
    let nm = Label::new(Some(&bot.name));
    nm.add_css_class("milo-title-lg");
    nm.set_xalign(0.0);
    let meta = Label::new(Some(&format!(
        "{} · {} · {} · {}",
        bot.role_tag,
        bot.provider_name,
        bot.model,
        permission_label(&bot.permission).0
    )));
    meta.add_css_class("milo-secondary");
    meta.set_xalign(0.0);
    info.append(&nm);
    info.append(&meta);
    head.append(&info);
    body.append(&head);

    let soul_lbl = Label::new(Some("灵魂人设（Soul Prompt）"));
    soul_lbl.add_css_class("milo-title");
    soul_lbl.set_xalign(0.0);
    body.append(&soul_lbl);

    let soul_tv = TextView::new();
    soul_tv.add_css_class("milo-textarea");
    soul_tv.set_wrap_mode(WrapMode::WordChar);
    soul_tv.set_height_request(110);
    soul_tv.buffer().set_text(&bot.soul_prompt);
    body.append(&soul_tv);

    let mem_lbl = Label::new(Some("长期记忆（MEMORY.md）"));
    mem_lbl.add_css_class("milo-title");
    mem_lbl.set_xalign(0.0);
    body.append(&mem_lbl);

    let mem_tv = TextView::new();
    mem_tv.add_css_class("milo-textarea");
    mem_tv.set_wrap_mode(WrapMode::WordChar);
    mem_tv.set_height_request(130);
    mem_tv.buffer().set_text(&bot.memory_markdown);
    body.append(&mem_tv);

    let actions = GtkBox::new(Orientation::Horizontal, 8);
    let save_btn = Button::with_label("保存修改");
    save_btn.add_css_class("milo-primary-btn");
    let c_s = ctrl.clone();
    let bot_s = bot.clone();
    let stv = soul_tv.clone();
    let mtv = mem_tv.clone();
    save_btn.connect_clicked(move |_| {
        let sb = stv.buffer();
        let mb = mtv.buffer();
        let mut next = bot_s.clone();
        next.soul_prompt = sb.text(&sb.start_iter(), &sb.end_iter(), false).to_string();
        next.memory_markdown = mb.text(&mb.start_iter(), &mb.end_iter(), false).to_string();
        if let Ok(val) = serde_json::to_value(&next) {
            c_s.daemon.fire_rpc("bot.upsert", val);
            c_s.show_toast("已保存助手人设与记忆");
        }
    });

    let chat_btn = Button::with_label("发起对话");
    chat_btn.add_css_class("milo-pill-btn");
    let c_ch = ctrl.clone();
    let bid_ch = bot.id.clone();
    let bname_ch = bot.name.clone();
    chat_btn.connect_clicked(move |_| {
        let existing = c_ch
            .state
            .borrow()
            .bot_conversations
            .iter()
            .find(|c| c.bot_id == bid_ch && !c.kind.eq_ignore_ascii_case("GROUP"))
            .map(|c| c.id.clone());
        if let Some(cid) = existing {
            c_ch.open_bot_conversation(&cid);
            return;
        } else {
            let conv = BotConversation {
                id: format!("bconv_{}", uuid::Uuid::new_v4().simple()),
                bot_id: bid_ch.clone(),
                title: bname_ch.clone(),
                kind: "DIRECT".into(),
                ..Default::default()
            };
            let cid = conv.id.clone();
            if let Ok(v) = serde_json::to_value(&conv) {
                c_ch.daemon.fire_rpc("botConv.upsert", v);
            }
            let mut st = c_ch.state.borrow_mut();
            st.active_bot_conv_id = Some(cid);
            st.bot_view_mode = BotViewMode::Chat;
        }
        c_ch.refresh_all();
    });

    actions.append(&save_btn);
    actions.append(&chat_btn);
    body.append(&actions);

    root.append(&make_scrolled_list(&body));
    root
}

fn build_create_bot_page(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    let is_dark = ctrl.state.borrow().effective_dark();

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let back = Button::with_label("← 返回");
    back.add_css_class("milo-chip-btn");
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.state.borrow_mut().bot_view_mode = BotViewMode::Chat;
        c_b.refresh_stage();
    });
    bar.append(&back);
    let t = Label::new(Some("创建新助手"));
    t.add_css_class("milo-title");
    bar.append(&t);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 12);
    body.set_margin_top(18);
    body.set_margin_bottom(24);
    body.set_margin_start(28);
    body.set_margin_end(28);
    body.set_width_request(600);
    body.set_halign(Align::Center);

    let name_entry = Entry::new();
    name_entry.add_css_class("milo-entry");
    name_entry.set_placeholder_text(Some("助手名称（如：系统架构师）"));

    let role_entry = Entry::new();
    role_entry.add_css_class("milo-entry");
    role_entry.set_placeholder_text(Some("角色标签（如：后端 / 运维 / 研究）"));

    let soul_tv = TextView::new();
    soul_tv.add_css_class("milo-textarea");
    soul_tv.set_wrap_mode(WrapMode::WordChar);
    soul_tv.set_height_request(90);

    let selected_style = Rc::new(RefCell::new(BOT_AVATAR_CATALOG[0].style.to_string()));
    let selected_color = Rc::new(RefCell::new(BOT_AVATAR_CATALOG[0].default_color.to_string()));

    body.append(&Label::new(Some("选择 Grokbot 形象（全部 50 款）")));
    let flow = FlowBox::new();
    flow.set_max_children_per_line(10);
    flow.set_selection_mode(gtk4::SelectionMode::None);
    flow.set_row_spacing(6);
    flow.set_column_spacing(6);
    for meta in BOT_AVATAR_CATALOG {
        let btn = Button::new();
        btn.add_css_class("milo-icon-btn");
        btn.set_tooltip_text(Some(meta.label));
        btn.set_child(Some(&bot_avatar_widget(
            meta.style,
            meta.default_color,
            34,
            is_dark,
        )));
        let ss = selected_style.clone();
        let sc = selected_color.clone();
        let st_str = meta.style.to_string();
        let col_str = meta.default_color.to_string();
        let c_toast = ctrl.clone();
        let lbl_s = meta.label;
        btn.connect_clicked(move |_| {
            *ss.borrow_mut() = st_str.clone();
            *sc.borrow_mut() = col_str.clone();
            c_toast.show_toast(&format!("已选择形象：{lbl_s}"));
        });
        flow.insert(&btn, -1);
    }
    body.append(&flow);
    body.append(&name_entry);
    body.append(&role_entry);
    body.append(&soul_tv);

    let submit = Button::with_label("创建助手并开始对话");
    submit.add_css_class("milo-primary-btn");
    let c_sub = ctrl.clone();
    let ne = name_entry.clone();
    let re = role_entry.clone();
    let stv = soul_tv.clone();
    let ss = selected_style.clone();
    let sc = selected_color.clone();
    submit.connect_clicked(move |_| {
        let name = ne.text().trim().to_string();
        if name.is_empty() {
            c_sub.show_toast("请填写助手名称");
            return;
        }
        let role = re.text().trim().to_string();
        let sb = stv.buffer();
        let soul = sb.text(&sb.start_iter(), &sb.end_iter(), false).to_string();
        let (def_prov, def_mdl, def_eff, def_perm) = {
            let st = c_sub.state.borrow();
            (
                if st.settings.default_provider_name.is_empty() {
                    "Antigravity".into()
                } else {
                    st.settings.default_provider_name.clone()
                },
                if st.settings.default_model_name.is_empty() {
                    "Gemini 3 Pro".into()
                } else {
                    st.settings.default_model_name.clone()
                },
                if st.settings.default_reasoning_effort.is_empty() {
                    "HIGH".into()
                } else {
                    st.settings.default_reasoning_effort.clone()
                },
                if st.settings.default_model_permission.is_empty() {
                    "APPROVAL".into()
                } else {
                    st.settings.default_model_permission.clone()
                },
            )
        };
        let bot_id = format!("bot_{}", uuid::Uuid::new_v4().simple());
        let bot = BotContact {
            id: bot_id.clone(),
            name: name.clone(),
            role_tag: if role.is_empty() { "专职助手".into() } else { role },
            handle: format!("@{}", name.replace(' ', "_")),
            provider_name: def_prov,
            model: def_mdl,
            effort: def_eff,
            permission: def_perm,
            role_kind: "SPECIALIST".into(),
            avatar_style: ss.borrow().clone(),
            avatar_color: sc.borrow().clone(),
            soul_prompt: soul,
            auto_update_memory: true,
            reply_rhythm: "EFFICIENT".into(),
            ..Default::default()
        };
        let conv = BotConversation {
            id: format!("bconv_{}", uuid::Uuid::new_v4().simple()),
            bot_id: bot_id.clone(),
            title: name,
            kind: "DIRECT".into(),
            ..Default::default()
        };
        if let Ok(v) = serde_json::to_value(&bot) {
            c_sub.daemon.fire_rpc("bot.upsert", v);
        }
        if let Ok(v) = serde_json::to_value(&conv) {
            c_sub.daemon.fire_rpc("botConv.upsert", v);
        }
        {
            let mut st = c_sub.state.borrow_mut();
            st.active_bot_conv_id = Some(conv.id);
            st.bot_view_mode = BotViewMode::Chat;
        }
        c_sub.refresh_all();
        c_sub.show_toast("已创建新助手");
    });
    body.append(&submit);

    root.append(&make_scrolled_list(&body));
    root
}

fn build_create_group_page(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let back = Button::with_label("← 返回");
    back.add_css_class("milo-chip-btn");
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.state.borrow_mut().bot_view_mode = BotViewMode::Chat;
        c_b.refresh_stage();
    });
    bar.append(&back);
    let t = Label::new(Some("新建多助手协作群"));
    t.add_css_class("milo-title");
    bar.append(&t);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 12);
    body.set_margin_top(18);
    body.set_margin_start(28);
    body.set_margin_end(28);
    body.set_width_request(540);
    body.set_halign(Align::Center);

    let title_entry = Entry::new();
    title_entry.add_css_class("milo-entry");
    title_entry.set_placeholder_text(Some("团队群名称（如：全栈攻坚组）"));
    body.append(&title_entry);

    let bots = ctrl.state.borrow().bots.clone();
    let checks: Rc<RefCell<Vec<(String, CheckButton)>>> = Rc::new(RefCell::new(Vec::new()));
    for b in &bots {
        let chk = CheckButton::with_label(&format!("{} ({})", b.name, b.role_tag));
        body.append(&chk);
        checks.borrow_mut().push((b.id.clone(), chk));
    }

    let create_btn = Button::with_label("创建协作群");
    create_btn.add_css_class("milo-primary-btn");
    let c_cr = ctrl.clone();
    let te = title_entry.clone();
    let chks = checks.clone();
    create_btn.connect_clicked(move |_| {
        let title = te.text().trim().to_string();
        let members: Vec<String> = chks
            .borrow()
            .iter()
            .filter(|(_, chk)| chk.is_active())
            .map(|(id, _)| id.clone())
            .collect();
        if title.is_empty() || members.is_empty() {
            c_cr.show_toast("请填写群名称并至少勾选一位助手");
            return;
        }
        let conv = BotConversation {
            id: format!("bgrp_{}", uuid::Uuid::new_v4().simple()),
            bot_id: members[0].clone(),
            title,
            kind: "GROUP".into(),
            member_bot_ids: members,
            discussion_mode: "PARALLEL".into(),
            ..Default::default()
        };
        if let Ok(v) = serde_json::to_value(&conv) {
            c_cr.daemon.fire_rpc("botConv.upsert", v);
        }
        {
            let mut st = c_cr.state.borrow_mut();
            st.active_bot_conv_id = Some(conv.id);
            st.bot_view_mode = BotViewMode::Chat;
        }
        c_cr.refresh_all();
        c_cr.show_toast("已创建协作群");
    });
    body.append(&create_btn);

    root.append(&make_scrolled_list(&body));
    root
}
