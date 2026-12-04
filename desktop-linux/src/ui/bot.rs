use crate::avatars::{bot_avatar_widget, group_mosaic_avatar_widget, BOT_AVATAR_CATALOG};
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{icon_widget, provider_icon_widget, MiloIcon};
use crate::markdown::{inline_to_pango, make_rich_label, render_markdown_box};
use crate::models::*;
use crate::state::{
    effective_step_status, summarize_unified_trace, visible_process_steps, AppState,
    BotMarkReadRequest,
};
use crate::ui::chat::{build_run_diff_card, build_semantic_process_step_row};
use crate::ui::{
    attach_file_drop_target, build_message_attachments_widget, clear_box, make_scrolled_list,
    open_multi_attachment_dialog, populate_staged_attachments_slot, AppController,
};
use base64::engine::general_purpose::STANDARD as BASE64_STD;
use base64::Engine as _;
use gtk4::gdk;
use gtk4::glib;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, CheckButton, ContentFit, Entry, EventControllerKey,
    EventControllerScroll, EventControllerScrollFlags, FlowBox, GestureClick, GestureDrag, Label,
    Orientation, PasswordEntry, Picture, Popover, ScrolledWindow, TextView, Window, WrapMode,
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
            let title = Label::new(Some(&localize_dynamic(&conv.title)));
            title.add_css_class("milo-title");
            title.set_xalign(0.0);
            col.append(&title);
            if !conv.live_status_text.is_empty() {
                let st_lbl = Label::new(Some(&localize_dynamic(&conv.live_status_text)));
                st_lbl.add_css_class("milo-muted");
                st_lbl.set_xalign(0.0);
                col.append(&st_lbl);
            }
            bar.append(&col);

            let browser_btn = Button::with_label(t("打开浏览器", "Open Browser"));
            browser_btn.add_css_class("milo-chip-btn");
            let c_bw = ctrl.clone();
            let sid_bw = if conv.bot_id.is_empty() {
                conv.id.clone()
            } else {
                conv.bot_id.clone()
            };
            let cid_bw = conv.id.clone();
            let title_bw = conv.title.clone();
            browser_btn.connect_clicked(move |_| {
                open_browser_takeover_dialog(
                    &c_bw,
                    &cid_bw,
                    "",
                    &sid_bw,
                    &title_bw,
                    "",
                    None,
                );
            });
            bar.append(&browser_btn);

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
                let prof_btn = Button::with_label(t("资料与记忆", "Profile & Memory"));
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
            let title = Label::new(Some(t("助手工作区", "Bot Workspace")));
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

        let main_btn = Button::with_label(t("主频道", "Main"));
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
            let b = Button::with_label(&format!("{} · {}", t("旁聊", "Side Chat"), sc.title));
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

        let (conv_opt, bots, pal, expanded_steps, collapsed_live_steps) = {
            let st = ctrl.state.borrow();
            (
                st.active_bot_conv().cloned(),
                st.bots.clone(),
                ctrl.palette(),
                st.expanded_steps.clone(),
                st.collapsed_live_steps.clone(),
            )
        };

        let Some(conv) = conv_opt else {
            let empty = GtkBox::new(Orientation::Vertical, 12);
            empty.set_halign(Align::Center);
            empty.set_margin_top(80);
            empty.append(&icon_widget(MiloIcon::Bot, 38, None, 1.7));
            let title_lbl = Label::new(Some(t("暂无进行中的助手对话", "No Active Bot Chats")));
            title_lbl.add_css_class("milo-title");
            empty.append(&title_lbl);
            let btns = GtkBox::new(Orientation::Horizontal, 8);
            btns.set_halign(Align::Center);
            let b1 = Button::with_label(t("新建助手", "New Bot"));
            b1.add_css_class("milo-primary-btn");
            let c1 = ctrl.clone();
            b1.connect_clicked(move |_| {
                c1.state.borrow_mut().bot_view_mode = BotViewMode::CreateBot;
                c1.refresh_stage();
            });
            let b2 = Button::with_label(t("新建团队群", "New Team Group"));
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
                    localize_dynamic(&tk.title),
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
            let speaker_name = speaker
                .map(|s| localize_dynamic(&s.name))
                .unwrap_or_else(|| t("助手", "Bot").to_string());
            let name = Label::new(Some(&speaker_name));
            name.add_css_class("milo-title");
            meta.append(&name);
            if let Some(ref eng) = b.engine_badge {
                let eb = Label::new(Some(eng));
                eb.add_css_class("milo-badge");
                meta.append(&eb);
            }
            if let Some(pk_lbl) = proactive_kind_badge_label(&b.proactive_kind) {
                let pk = Label::new(Some(pk_lbl));
                pk.add_css_class("milo-badge-accent");
                meta.append(&pk);
            }
            if !b.activity_label.is_empty() {
                let al = Label::new(Some(&localize_dynamic(&b.activity_label)));
                al.add_css_class("milo-badge-accent");
                meta.append(&al);
            }
            col.append(&meta);

            let bub = GtkBox::new(Orientation::Vertical, 8);
            bub.add_css_class("milo-bot-bubble");

            let has_bot_thinking = !b.thinking_text.trim().is_empty();
            let visible_bot_steps = visible_process_steps(&b.process_steps);
            if has_bot_thinking || !visible_bot_steps.is_empty() {
                let trace_wrap = GtkBox::new(Orientation::Vertical, 0);
                trace_wrap.add_css_class("milo-trace-card");
                trace_wrap.set_hexpand(true);
                let is_live_steps = streaming
                    && visible_bot_steps
                        .iter()
                        .any(|s| effective_step_status(s, true) == "running");
                let step_key = format!("bot:{}:{}", conv.id, b.id);
                let is_open = if is_live_steps {
                    !collapsed_live_steps.contains(&step_key)
                } else {
                    b.is_process_expanded || expanded_steps.contains(&step_key)
                };
                let has_issue = !is_live_steps
                    && visible_bot_steps.iter().any(|s| {
                        matches!(effective_step_status(s, false), "failed" | "blocked")
                    });
                let (summary_title, meta_txt) =
                    summarize_unified_trace(&b.thinking_text, &visible_bot_steps, streaming);
                let hdr_btn = Button::new();
                hdr_btn.add_css_class("milo-trace-header");
                hdr_btn.set_hexpand(true);
                hdr_btn.set_halign(Align::Fill);
                let hdr_row = GtkBox::new(Orientation::Horizontal, 8);
                hdr_row.set_hexpand(true);
                hdr_row.append(&icon_widget(
                    if is_live_steps || streaming {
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
                let summary_lbl = Label::new(Some(&summary_title));
                summary_lbl.add_css_class(if has_issue {
                    "milo-badge-warning"
                } else {
                    "milo-secondary"
                });
                summary_lbl.set_hexpand(true);
                summary_lbl.set_xalign(0.0);
                summary_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
                hdr_row.append(&summary_lbl);
                if !meta_txt.is_empty() {
                    let dl = Label::new(Some(&meta_txt));
                    dl.add_css_class("milo-muted");
                    hdr_row.append(&dl);
                }
                hdr_row.append(&icon_widget(
                    if is_open {
                        MiloIcon::ChevronDown
                    } else {
                        MiloIcon::ChevronRight
                    },
                    12,
                    None,
                    2.0,
                ));
                hdr_btn.set_child(Some(&hdr_row));
                let c_st = ctrl.clone();
                let v_st = self.clone();
                let k_st = step_key.clone();
                hdr_btn.connect_clicked(move |_| {
                    {
                        let mut st = c_st.state.borrow_mut();
                        if is_live_steps {
                            if !st.collapsed_live_steps.remove(&k_st) {
                                st.collapsed_live_steps.insert(k_st.clone());
                            }
                        } else if !st.expanded_steps.remove(&k_st) {
                            st.expanded_steps.insert(k_st.clone());
                        }
                    }
                    v_st.refresh_messages(&c_st, false);
                });
                trace_wrap.append(&hdr_btn);
                if is_open {
                    let hdr_sep = GtkBox::new(Orientation::Horizontal, 0);
                    hdr_sep.add_css_class("milo-trace-header-sep");
                    trace_wrap.append(&hdr_sep);

                    let s_card = GtkBox::new(Orientation::Vertical, 6);
                    s_card.add_css_class("milo-trace-body");
                    if has_bot_thinking {
                        if !visible_bot_steps.is_empty() {
                            let th_hdr = Label::new(Some(t("思考过程", "Thinking Process")));
                            th_hdr.add_css_class("milo-muted");
                            th_hdr.set_xalign(0.0);
                            s_card.append(&th_hdr);
                        }
                        let quote = GtkBox::new(Orientation::Vertical, 0);
                        quote.add_css_class("milo-thinking-quote");
                        let th_lbl = Label::new(Some(b.thinking_text.trim()));
                        th_lbl.add_css_class("milo-secondary");
                        th_lbl.set_wrap(true);
                        th_lbl.set_wrap_mode(gtk4::pango::WrapMode::WordChar);
                        th_lbl.set_xalign(0.0);
                        th_lbl.set_selectable(true);
                        quote.append(&th_lbl);
                        s_card.append(&quote);
                    }
                    if has_bot_thinking && !visible_bot_steps.is_empty() {
                        let div = GtkBox::new(Orientation::Horizontal, 0);
                        div.add_css_class("milo-trace-sep");
                        s_card.append(&div);
                    }
                    for st in &visible_bot_steps {
                        s_card.append(&build_semantic_process_step_row(st, streaming, is_live_steps));
                    }
                    trace_wrap.append(&s_card);
                }
                bub.append(&trace_wrap);
            }

            if streaming {
                let lbl = Label::new(Some(if b.text.is_empty() {
                    t("正在回复…", "Replying…")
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
                    Rc::new(move |c| cc.copy_to_clipboard(c, t("已复制代码", "Code copied"))),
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
                let title_lbl = Label::new(Some(&format!(
                    "{} · {}",
                    t("审批请求", "Approval Request"),
                    localize_dynamic(&ap.title)
                )));
                title_lbl.add_css_class("milo-title");
                title_lbl.set_xalign(0.0);
                card.append(&title_lbl);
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
                    let no = Button::with_label(t("拒绝", "Reject"));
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
                    let yes = Button::with_label(t("允许", "Approve"));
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
                        t("✓ 已允许", "✓ Approved")
                    } else {
                        t("✕ 已拒绝", "✕ Rejected")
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
                let is_browser = tk.is_browser_takeover();
                let tcard = GtkBox::new(Orientation::Vertical, 6);
                tcard.add_css_class("milo-approval-card");

                let head_row = GtkBox::new(Orientation::Horizontal, 6);
                let tl = Label::new(Some(&format!(
                    "{} · {}",
                    if tk.is_resolved {
                        t("接管已完成", "Takeover Complete")
                    } else {
                        t("人工接管", "Manual Takeover")
                    },
                    localize_dynamic(&tk.title)
                )));
                tl.add_css_class("milo-title");
                tl.set_xalign(0.0);
                tl.set_hexpand(true);
                head_row.append(&tl);

                if !tk.is_resolved {
                    let dismiss_btn = Button::new();
                    dismiss_btn.add_css_class("milo-icon-btn");
                    dismiss_btn.set_child(Some(&icon_widget(MiloIcon::Close, 14, None, 1.85)));
                    let cd = ctrl.clone();
                    let cid_d = conv.id.clone();
                    let bid_d = b.id.clone();
                    dismiss_btn.connect_clicked(move |_| {
                        cd.daemon.fire_rpc(
                            "bot.dismissTakeover",
                            json!({ "conversationId": cid_d, "bubbleId": bid_d }),
                        );
                    });
                    head_row.append(&dismiss_btn);
                }
                tcard.append(&head_row);

                if let Some(ref purl) = tk.page_url {
                    if !purl.trim().is_empty() {
                        let url_lbl = Label::new(Some(purl));
                        url_lbl.add_css_class("milo-muted");
                        url_lbl.set_xalign(0.0);
                        url_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
                        tcard.append(&url_lbl);
                    }
                }

                let dl = Label::new(Some(&localize_dynamic(&tk.detail)));
                dl.set_wrap(true);
                dl.set_xalign(0.0);
                tcard.append(&dl);

                if let Some(ref b64) = tk.preview_base64 {
                    if let Some(tex) = decode_base64_texture(b64) {
                        let pic = Picture::for_paintable(&tex);
                        pic.set_content_fit(ContentFit::Contain);
                        pic.set_size_request(280, 220);
                        tcard.append(&pic);
                    }
                }

                if !tk.is_resolved {
                    let act_row = GtkBox::new(Orientation::Horizontal, 8);
                    act_row.set_halign(Align::End);
                    if is_browser {
                        let open_btn = Button::with_label(t("接管实时网页", "Take Over Live Page"));
                        open_btn.add_css_class("milo-primary-btn");
                        let co = ctrl.clone();
                        let cid_o = conv.id.clone();
                        let bid_o = b.id.clone();
                        let sid_o = tk
                            .session_id
                            .clone()
                            .filter(|s| !s.trim().is_empty())
                            .unwrap_or_else(|| {
                                if conv.bot_id.is_empty() {
                                    conv.id.clone()
                                } else {
                                    conv.bot_id.clone()
                                }
                            });
                        let ttl_o = tk.title.clone();
                        let url_o = tk.page_url.clone().unwrap_or_default();
                        let prev_o = tk.preview_base64.clone();
                        open_btn.connect_clicked(move |_| {
                            open_browser_takeover_dialog(
                                &co,
                                &cid_o,
                                &bid_o,
                                &sid_o,
                                &ttl_o,
                                &url_o,
                                prev_o.as_deref(),
                            );
                        });
                        act_row.append(&open_btn);
                    }

                    let done = Button::with_label(if is_browser {
                        t("登好了 · 交回继续", "Done — Hand Back")
                    } else {
                        t("我已完成操作，继续执行", "Done, continue")
                    });
                    if !is_browser {
                        done.add_css_class("milo-primary-btn");
                    } else {
                        done.add_css_class("milo-chip-btn");
                    }
                    let ct = ctrl.clone();
                    let cid_t = conv.id.clone();
                    let bid_t = b.id.clone();
                    done.connect_clicked(move |_| {
                        ct.daemon.fire_rpc(
                            "bot.resolveTakeover",
                            json!({ "conversationId": cid_t, "bubbleId": bid_t }),
                        );
                    });
                    act_row.append(&done);
                    tcard.append(&act_row);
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
            attach_btn.set_tooltip_text(Some(t(
                "添加图片、视频或文件附件",
                "Attach image, video, or file",
            )));
            attach_btn.set_child(Some(&icon_widget(MiloIcon::Plus, 16, None, 2.0)));
            let c_att = ctrl.clone();
            let cid_att = conv.id.clone();
            attach_btn.connect_clicked(move |_| {
                open_multi_attachment_dialog(&c_att, true, cid_att.clone());
            });
            self.composer_controls_slot.append(&attach_btn);
            if conv.kind.eq_ignore_ascii_case("GROUP") {
                let mention_btn = Button::with_label(t("@ 队友", "@ Mention"));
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
                        let item = Button::with_label(&format!(
                            "{} ({})",
                            localize_dynamic(&m.name),
                            handle
                        ));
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
            ctrl.show_toast(t(
                "请先选择或创建一个助手对话",
                "Select or create a bot conversation first",
            ));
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
            ctrl.show_toast(t(
                "有附件上传失败，请点击重试或移除后再发送",
                "Some attachments failed to upload. Retry or remove them before sending.",
            ));
            return;
        }
        if AppState::has_uploading_attachments(&staged_preview) {
            ctrl.show_toast(t(
                "附件正在上传中，请等待上传完成后再发送",
                "Attachments are still uploading. Please wait before sending.",
            ));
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
    let back = Button::with_label(t("← 返回对话", "← Back to Chat"));
    back.add_css_class("milo-chip-btn");
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.state.borrow_mut().bot_view_mode = BotViewMode::Chat;
        c_b.refresh_stage();
    });
    bar.append(&back);
    let title_lbl = Label::new(Some(&format!(
        "{} · {}",
        localize_dynamic(&bot.name),
        t("助手档案", "Bot Profile")
    )));
    title_lbl.add_css_class("milo-title");
    bar.append(&title_lbl);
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
    let nm = Label::new(Some(&localize_dynamic(&bot.name)));
    nm.add_css_class("milo-title-lg");
    nm.set_xalign(0.0);
    let meta = Label::new(Some(&format!(
        "{} · {} · {} · {}",
        localize_dynamic(&bot.role_tag),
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

    let soul_lbl = Label::new(Some(t("灵魂人设（Soul Prompt）", "Soul Prompt")));
    soul_lbl.add_css_class("milo-title");
    soul_lbl.set_xalign(0.0);
    body.append(&soul_lbl);

    let soul_tv = TextView::new();
    soul_tv.add_css_class("milo-textarea");
    soul_tv.set_wrap_mode(WrapMode::WordChar);
    soul_tv.set_height_request(110);
    soul_tv.buffer().set_text(&bot.soul_prompt);
    body.append(&soul_tv);

    let mem_lbl = Label::new(Some(t(
        "长期记忆（MEMORY.md）",
        "Long-Term Memory (MEMORY.md)",
    )));
    mem_lbl.add_css_class("milo-title");
    mem_lbl.set_xalign(0.0);
    body.append(&mem_lbl);

    let mem_tv = TextView::new();
    mem_tv.add_css_class("milo-textarea");
    mem_tv.set_wrap_mode(WrapMode::WordChar);
    mem_tv.set_height_request(130);
    mem_tv.buffer().set_text(&bot.memory_markdown);
    body.append(&mem_tv);

    // Proactive Pulse Card (Mode, Daily Limit 1..12, Scout Model Picker, Quiet Hours & Preview)
    let proactive_card = GtkBox::new(Orientation::Vertical, 10);
    proactive_card.add_css_class("milo-card");
    let effective_mode = if !bot.proactive_mode.trim().is_empty() {
        bot.proactive_mode.trim().to_uppercase()
    } else if bot.role_kind.eq_ignore_ascii_case("DISPATCHER") || bot.id == "bot_chief" {
        "SMART".to_string()
    } else {
        "OFF".to_string()
    };
    let effective_limit = if bot.proactive_daily_limit > 0 {
        bot.proactive_daily_limit.clamp(1, 12)
    } else {
        2
    };
    let effective_quiet = if bot.proactive_quiet_hours.trim().is_empty() {
        "22:30-08:30".to_string()
    } else {
        bot.proactive_quiet_hours.trim().to_string()
    };

    let pr_head = GtkBox::new(Orientation::Horizontal, 8);
    let pr_title = Label::new(Some(if bot.role_kind.eq_ignore_ascii_case("DISPATCHER") {
        t("CEO 主动脉搏（有用 · 有趣）", "CEO Proactive Pulse (Useful & Fun)")
    } else {
        t("主动脉搏（有用 · 有趣）", "Proactive Pulse (Useful & Fun)")
    }));
    pr_title.add_css_class("milo-title");
    pr_title.set_xalign(0.0);
    pr_title.set_hexpand(true);
    pr_head.append(&pr_title);

    if effective_mode != "OFF" {
        let preview_btn = Button::with_label(t("试发一条", "Preview Now"));
        preview_btn.add_css_class("milo-chip-btn");
        let c_p = ctrl.clone();
        let bid_p = bot.id.clone();
        preview_btn.connect_clicked(move |_| {
            c_p.daemon.fire_rpc(
                "bot.proactive.trigger",
                json!({ "botId": bid_p, "force": true }),
            );
            c_p.show_toast(t(
                "已触发一轮主动脉搏侦察，高价值发现将直接推送到对话",
                "Triggered a proactive pulse check — results will appear in chat",
            ));
        });
        pr_head.append(&preview_btn);
    }
    proactive_card.append(&pr_head);

    let mode_row = GtkBox::new(Orientation::Horizontal, 6);
    for (val, lbl_zh, lbl_en) in [
        ("OFF", "关闭", "Off"),
        ("IMPORTANT_ONLY", "仅重要事项", "Important Only"),
        ("SMART", "聪明伙伴", "Smart Pulse"),
    ] {
        let btn = Button::with_label(t(lbl_zh, lbl_en));
        btn.add_css_class(if effective_mode == val {
            "milo-primary-btn"
        } else {
            "milo-chip-btn"
        });
        let c_m = ctrl.clone();
        let bot_m = bot.clone();
        let next_mode = val.to_string();
        btn.connect_clicked(move |_| {
            let mut next = bot_m.clone();
            next.proactive_mode = next_mode.clone();
            if next.proactive_daily_limit <= 0 {
                next.proactive_daily_limit = 2;
            }
            if next.proactive_quiet_hours.trim().is_empty() {
                next.proactive_quiet_hours = "22:30-08:30".into();
            }
            if let Ok(v) = serde_json::to_value(&next) {
                c_m.daemon.fire_rpc("bot.upsert", v);
            }
            {
                let mut st = c_m.state.borrow_mut();
                if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                    *b = next;
                }
            }
            c_m.refresh_stage();
        });
        mode_row.append(&btn);
    }
    proactive_card.append(&mode_row);

    if effective_mode != "OFF" {
        // Daily Limit row (1..12)
        let lim_row = GtkBox::new(Orientation::Horizontal, 6);
        let lim_lbl = Label::new(Some(t("每日主动条数上限", "Daily Limit")));
        lim_lbl.add_css_class("milo-secondary");
        lim_lbl.set_hexpand(true);
        lim_lbl.set_xalign(0.0);
        lim_row.append(&lim_lbl);
        for count in [1i32, 2, 3, 5, 8] {
            let b_cnt = Button::with_label(&format!("{count}"));
            b_cnt.add_css_class(if effective_limit == count {
                "milo-primary-btn"
            } else {
                "milo-chip-btn"
            });
            let c_l = ctrl.clone();
            let bot_l = bot.clone();
            let em = effective_mode.clone();
            let eq = effective_quiet.clone();
            b_cnt.connect_clicked(move |_| {
                let mut next = bot_l.clone();
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = count;
                next.proactive_quiet_hours = eq.clone();
                if let Ok(v) = serde_json::to_value(&next) {
                    c_l.daemon.fire_rpc("bot.upsert", v);
                }
                {
                    let mut st = c_l.state.borrow_mut();
                    if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                        *b = next;
                    }
                }
                c_l.refresh_stage();
            });
            lim_row.append(&b_cnt);
        }
        let minus_btn = Button::with_label("−");
        minus_btn.add_css_class("milo-chip-btn");
        let cur_lim_lbl = Label::new(Some(&format!("{effective_limit}/d")));
        cur_lim_lbl.add_css_class("milo-secondary");
        let plus_btn = Button::with_label("+");
        plus_btn.add_css_class("milo-chip-btn");
        for (btn, delta) in [(minus_btn.clone(), -1i32), (plus_btn.clone(), 1i32)] {
            let c_l = ctrl.clone();
            let bot_l = bot.clone();
            let em = effective_mode.clone();
            let eq = effective_quiet.clone();
            btn.connect_clicked(move |_| {
                let mut next = bot_l.clone();
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = (effective_limit + delta).clamp(1, 12);
                next.proactive_quiet_hours = eq.clone();
                if let Ok(v) = serde_json::to_value(&next) {
                    c_l.daemon.fire_rpc("bot.upsert", v);
                }
                {
                    let mut st = c_l.state.borrow_mut();
                    if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                        *b = next;
                    }
                }
                c_l.refresh_stage();
            });
        }
        lim_row.append(&minus_btn);
        lim_row.append(&cur_lim_lbl);
        lim_row.append(&plus_btn);
        proactive_card.append(&lim_row);

        // Scout Model Picker Popover (Session-style card: Auto Fast + Provider Tabs + Models + Effort + Permission + Fast)
        let scout_row = GtkBox::new(Orientation::Horizontal, 8);
        let scout_lbl = Label::new(Some(t("侦察模型与权限（Scout）", "Scout Model & Permissions")));
        scout_lbl.add_css_class("milo-secondary");
        scout_lbl.set_hexpand(true);
        scout_lbl.set_xalign(0.0);
        scout_row.append(&scout_lbl);

        let catalog = ctrl.state.borrow().model_catalog.clone();
        let is_auto_scout = bot.proactive_scout_model.trim().is_empty();
        let effective_scout_effort = if bot.proactive_scout_effort.trim().is_empty() {
            "LOW".to_string()
        } else {
            bot.proactive_scout_effort.trim().to_uppercase()
        };
        let effective_scout_perm = if bot.proactive_scout_permission.trim().is_empty() {
            "READ_ONLY".to_string()
        } else {
            bot.proactive_scout_permission.trim().to_uppercase()
        };
        let effective_scout_fast = bot.proactive_scout_fast_mode;
        let resolved_scout_prov = if !bot.proactive_scout_provider.trim().is_empty() {
            bot.proactive_scout_provider.trim().to_string()
        } else if !is_auto_scout {
            catalog
                .iter()
                .find(|m| m.name == bot.proactive_scout_model)
                .map(|m| m.provider.clone())
                .unwrap_or_else(|| bot.provider_name.clone())
        } else {
            bot.provider_name.clone()
        };

        let scout_btn = Button::new();
        scout_btn.add_css_class("milo-chip-btn");
        let scout_btn_row = GtkBox::new(Orientation::Horizontal, 6);
        if is_auto_scout {
            scout_btn_row.append(&icon_widget(MiloIcon::Sparkle, 13, None, 1.8));
        } else {
            scout_btn_row.append(&provider_icon_widget(&resolved_scout_prov, 14));
        }
        let scout_perm_short = match effective_scout_perm.as_str() {
            "APPROVAL" => t("需确认", "Ask"),
            "AUTO_EDIT" => t("自动编辑", "Auto"),
            "FULL_ACCESS" => t("完全权限", "Full"),
            _ => t("只读", "Read"),
        };
        let scout_base_label = if is_auto_scout {
            t("自动轻量", "Auto Fast").to_string()
        } else {
            bot.proactive_scout_model.clone()
        };
        let fast_mark = if effective_scout_fast { " ⚡" } else { "" };
        let scout_btn_text = format!(
            "{}{} · {} · {}",
            scout_base_label,
            fast_mark,
            effort_label(&effective_scout_effort),
            scout_perm_short
        );
        let scout_btn_lbl = Label::new(Some(&scout_btn_text));
        scout_btn_row.append(&scout_btn_lbl);
        scout_btn_row.append(&icon_widget(MiloIcon::ChevronDown, 12, None, 1.8));
        scout_btn.set_child(Some(&scout_btn_row));

        let scout_pop = Popover::new();
        scout_pop.set_parent(&scout_btn);
        let pop_root = GtkBox::new(Orientation::Vertical, 10);
        pop_root.set_width_request(370);
        pop_root.set_margin_top(8);
        pop_root.set_margin_bottom(8);
        pop_root.set_margin_start(8);
        pop_root.set_margin_end(8);

        // 1. Auto Fast Card Row
        let auto_btn = Button::new();
        auto_btn.add_css_class("milo-sidebar-row");
        if is_auto_scout {
            auto_btn.add_css_class("active");
        }
        let auto_row = GtkBox::new(Orientation::Horizontal, 8);
        auto_row.append(&icon_widget(MiloIcon::Sparkle, 15, None, 1.8));
        let auto_col = GtkBox::new(Orientation::Vertical, 1);
        auto_col.set_hexpand(true);
        let auto_title = Label::new(Some(t("自动轻量（推荐）", "Auto Fast (Recommended)")));
        auto_title.set_xalign(0.0);
        let auto_sub = Label::new(Some(t(
            "自动优选最快轻量模型做侦察，最省 Token",
            "Automatically picks fastest lightweight model",
        )));
        auto_sub.add_css_class("milo-muted");
        auto_sub.set_xalign(0.0);
        auto_col.append(&auto_title);
        auto_col.append(&auto_sub);
        auto_row.append(&auto_col);
        if is_auto_scout {
            auto_row.append(&icon_widget(MiloIcon::Check, 14, None, 2.0));
        }
        auto_btn.set_child(Some(&auto_row));
        {
            let c_sc = ctrl.clone();
            let bot_sc = bot.clone();
            let sp = scout_pop.clone();
            let em = effective_mode.clone();
            let eq = effective_quiet.clone();
            let eff_cur = effective_scout_effort.clone();
            let perm_cur = effective_scout_perm.clone();
            auto_btn.connect_clicked(move |_| {
                let mut next = bot_sc.clone();
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = effective_limit;
                next.proactive_quiet_hours = eq.clone();
                next.proactive_scout_provider.clear();
                next.proactive_scout_model.clear();
                next.proactive_scout_effort = eff_cur.clone();
                next.proactive_scout_permission = perm_cur.clone();
                next.proactive_scout_fast_mode = effective_scout_fast;
                if let Ok(v) = serde_json::to_value(&next) {
                    c_sc.daemon.fire_rpc("bot.upsert", v);
                }
                {
                    let mut st = c_sc.state.borrow_mut();
                    if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                        *b = next;
                    }
                }
                sp.popdown();
                c_sc.refresh_stage();
            });
        }
        pop_root.append(&auto_btn);

        // 2. Provider Segmented Tabs + Filtered Models Card
        let mut providers_list: Vec<String> = Vec::new();
        for m in &catalog {
            if !m.provider.trim().is_empty() && !providers_list.contains(&m.provider) {
                providers_list.push(m.provider.clone());
            }
        }
        let initial_tab_prov = if providers_list.contains(&resolved_scout_prov) {
            resolved_scout_prov.clone()
        } else {
            providers_list.first().cloned().unwrap_or_default()
        };
        let active_tab_prov = Rc::new(RefCell::new(initial_tab_prov));
        let prov_bar = GtkBox::new(Orientation::Horizontal, 4);
        let prov_scroll = ScrolledWindow::new();
        prov_scroll.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
        prov_scroll.set_child(Some(&prov_bar));
        pop_root.append(&prov_scroll);

        let models_list = GtkBox::new(Orientation::Vertical, 3);
        let sc_scroll = ScrolledWindow::new();
        sc_scroll.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        sc_scroll.set_max_content_height(210);
        sc_scroll.set_propagate_natural_height(true);
        sc_scroll.set_child(Some(&models_list));
        pop_root.append(&sc_scroll);

        let rebuild_scout_list: Rc<RefCell<Option<Box<dyn Fn()>>>> = Rc::new(RefCell::new(None));
        {
            let rb_ref = rebuild_scout_list.clone();
            let prov_bar_c = prov_bar.clone();
            let models_list_c = models_list.clone();
            let active_tab_c = active_tab_prov.clone();
            let providers_c = providers_list.clone();
            let catalog_c = catalog.clone();
            let ctrl_c = ctrl.clone();
            let bot_c = bot.clone();
            let sp_c = scout_pop.clone();
            let em_c = effective_mode.clone();
            let eq_c = effective_quiet.clone();
            let eff_c = effective_scout_effort.clone();
            let perm_c = effective_scout_perm.clone();

            *rebuild_scout_list.borrow_mut() = Some(Box::new(move || {
                clear_box(&prov_bar_c);
                clear_box(&models_list_c);
                let cur_prov = active_tab_c.borrow().clone();

                for p_name in &providers_c {
                    let tb = Button::new();
                    tb.add_css_class(if *p_name == cur_prov {
                        "milo-primary-btn"
                    } else {
                        "milo-chip-btn"
                    });
                    let tr = GtkBox::new(Orientation::Horizontal, 4);
                    tr.append(&provider_icon_widget(p_name, 13));
                    tr.append(&Label::new(Some(p_name)));
                    tb.set_child(Some(&tr));
                    let ap = active_tab_c.clone();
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

                for opt in catalog_c.iter().filter(|m| m.provider == cur_prov) {
                    let is_sel = !bot_c.proactive_scout_model.trim().is_empty()
                        && bot_c.proactive_scout_model == opt.name
                        && (bot_c.proactive_scout_provider.trim().is_empty()
                            || bot_c.proactive_scout_provider == opt.provider);
                    let mb = Button::new();
                    mb.add_css_class("milo-sidebar-row");
                    if is_sel {
                        mb.add_css_class("active");
                    }
                    let mr = GtkBox::new(Orientation::Horizontal, 8);
                    mr.append(&provider_icon_widget(&opt.provider, 15));
                    let col = GtkBox::new(Orientation::Vertical, 1);
                    col.set_hexpand(true);
                    let nl = Label::new(Some(&opt.name));
                    nl.set_xalign(0.0);
                    let ctx_str = format_token_count(opt.context_window_tokens);
                    let tag_loc = localize_dynamic(&opt.tag);
                    let sub_txt = match (tag_loc.trim().is_empty(), ctx_str.is_empty()) {
                        (false, false) => format!("{tag_loc} · {ctx_str}"),
                        (false, true) => tag_loc,
                        (true, false) => ctx_str,
                        (true, true) => opt.provider.clone(),
                    };
                    let tl = Label::new(Some(&sub_txt));
                    tl.add_css_class("milo-muted");
                    tl.set_xalign(0.0);
                    col.append(&nl);
                    col.append(&tl);
                    mr.append(&col);
                    if is_sel {
                        mr.append(&icon_widget(MiloIcon::Check, 14, None, 2.0));
                    }
                    mb.set_child(Some(&mr));

                    let c_sc = ctrl_c.clone();
                    let bot_sc = bot_c.clone();
                    let sp = sp_c.clone();
                    let em = em_c.clone();
                    let eq = eq_c.clone();
                    let eff_cur = eff_c.clone();
                    let perm_cur = perm_c.clone();
                    let p_name = opt.provider.clone();
                    let m_name = opt.name.clone();
                    let def_eff = opt.default_effort.clone();
                    let sup_fast = opt.supports_fast_mode;
                    mb.connect_clicked(move |_| {
                        let mut next = bot_sc.clone();
                        next.proactive_mode = em.clone();
                        next.proactive_daily_limit = effective_limit;
                        next.proactive_quiet_hours = eq.clone();
                        next.proactive_scout_provider = p_name.clone();
                        next.proactive_scout_model = m_name.clone();
                        next.proactive_scout_effort = if eff_cur.is_empty() && !def_eff.is_empty() {
                            def_eff.clone()
                        } else {
                            eff_cur.clone()
                        };
                        next.proactive_scout_permission = perm_cur.clone();
                        next.proactive_scout_fast_mode = effective_scout_fast && sup_fast;
                        if let Ok(v) = serde_json::to_value(&next) {
                            c_sc.daemon.fire_rpc("bot.upsert", v);
                        }
                        {
                            let mut st = c_sc.state.borrow_mut();
                            if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                                *b = next;
                            }
                        }
                        sp.popdown();
                        c_sc.refresh_stage();
                    });
                    models_list_c.append(&mb);
                }
            }));
            if let Some(f) = rebuild_scout_list.borrow().as_ref() {
                f();
            }
        }

        // 3. Reasoning Effort Pills (auto-adapts to real selectable tiers; omitted when empty)
        let scout_opt = if is_auto_scout {
            None
        } else {
            find_model_option(&catalog, &resolved_scout_prov, &bot.proactive_scout_model)
        };
        let scout_supported_efforts: Vec<String> = if is_auto_scout {
            vec!["LOW".into(), "MEDIUM".into(), "HIGH".into(), "XHIGH".into()]
        } else {
            scout_opt
                .map(|o| o.supported_efforts.clone())
                .unwrap_or_else(|| vec!["LOW".into(), "MEDIUM".into(), "HIGH".into()])
        };

        if !scout_supported_efforts.is_empty() {
            let eff_lbl = Label::new(Some(t("推理强度", "Reasoning Effort")));
            eff_lbl.add_css_class("milo-secondary");
            eff_lbl.set_xalign(0.0);
            pop_root.append(&eff_lbl);

            let eff_row = GtkBox::new(Orientation::Horizontal, 4);
            let active_scout_eff = scout_opt
                .map(|o| o.coerce_effort(&effective_scout_effort))
                .unwrap_or_else(|| effective_scout_effort.clone());
            for eff in &scout_supported_efforts {
                let eb = Button::with_label(effort_label(eff));
                eb.add_css_class("milo-pill-btn");
                eb.set_valign(Align::Center);
                if active_scout_eff.eq_ignore_ascii_case(eff) {
                    eb.add_css_class("active");
                }
                let c_e = ctrl.clone();
                let bot_e = bot.clone();
                let sp = scout_pop.clone();
                let em = effective_mode.clone();
                let eq = effective_quiet.clone();
                let perm_cur = effective_scout_perm.clone();
                let eff_val = eff.clone();
                eb.connect_clicked(move |_| {
                    let mut next = bot_e.clone();
                    next.proactive_mode = em.clone();
                    next.proactive_daily_limit = effective_limit;
                    next.proactive_quiet_hours = eq.clone();
                    next.proactive_scout_effort = eff_val.clone();
                    next.proactive_scout_permission = perm_cur.clone();
                    next.proactive_scout_fast_mode = effective_scout_fast;
                    if let Ok(v) = serde_json::to_value(&next) {
                        c_e.daemon.fire_rpc("bot.upsert", v);
                    }
                    {
                        let mut st = c_e.state.borrow_mut();
                        if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                            *b = next;
                        }
                    }
                    sp.popdown();
                    c_e.refresh_stage();
                });
                eff_row.append(&eb);
            }
            pop_root.append(&eff_row);
        }

        // 4. Execution Permission Pills (READ_ONLY / APPROVAL / AUTO_EDIT / FULL_ACCESS)
        let perm_lbl = Label::new(Some(t("执行权限", "Permissions")));
        perm_lbl.add_css_class("milo-secondary");
        perm_lbl.set_xalign(0.0);
        pop_root.append(&perm_lbl);

        let perm_row = GtkBox::new(Orientation::Horizontal, 4);
        for (pval, pzh, pen) in [
            ("READ_ONLY", "只读", "Read-Only"),
            ("APPROVAL", "需确认", "Ask"),
            ("AUTO_EDIT", "自动编辑", "Auto Edit"),
            ("FULL_ACCESS", "完全权限", "Full"),
        ] {
            let pb = Button::with_label(t(pzh, pen));
            pb.set_hexpand(true);
            pb.add_css_class(if effective_scout_perm.eq_ignore_ascii_case(pval) {
                "milo-primary-btn"
            } else {
                "milo-chip-btn"
            });
            let c_p = ctrl.clone();
            let bot_p = bot.clone();
            let sp = scout_pop.clone();
            let em = effective_mode.clone();
            let eq = effective_quiet.clone();
            let eff_cur = effective_scout_effort.clone();
            let perm_val = pval.to_string();
            pb.connect_clicked(move |_| {
                let mut next = bot_p.clone();
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = effective_limit;
                next.proactive_quiet_hours = eq.clone();
                next.proactive_scout_effort = eff_cur.clone();
                next.proactive_scout_permission = perm_val.clone();
                next.proactive_scout_fast_mode = effective_scout_fast;
                if let Ok(v) = serde_json::to_value(&next) {
                    c_p.daemon.fire_rpc("bot.upsert", v);
                }
                {
                    let mut st = c_p.state.borrow_mut();
                    if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                        *b = next;
                    }
                }
                sp.popdown();
                c_p.refresh_stage();
            });
            perm_row.append(&pb);
        }
        pop_root.append(&perm_row);

        // 5. Fast Lane Toggle
        let fast_btn = Button::with_label(if effective_scout_fast {
            t("⚡ Fast 极速通道：已开启", "⚡ Fast Lane: On")
        } else {
            t("⚡ Fast 极速通道：关闭", "⚡ Fast Lane: Off")
        });
        fast_btn.add_css_class("milo-pill-btn");
        if effective_scout_fast {
            fast_btn.add_css_class("active");
        }
        {
            let c_f = ctrl.clone();
            let bot_f = bot.clone();
            let sp = scout_pop.clone();
            let em = effective_mode.clone();
            let eq = effective_quiet.clone();
            let eff_cur = effective_scout_effort.clone();
            let perm_cur = effective_scout_perm.clone();
            fast_btn.connect_clicked(move |_| {
                let mut next = bot_f.clone();
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = effective_limit;
                next.proactive_quiet_hours = eq.clone();
                next.proactive_scout_effort = eff_cur.clone();
                next.proactive_scout_permission = perm_cur.clone();
                next.proactive_scout_fast_mode = !effective_scout_fast;
                if let Ok(v) = serde_json::to_value(&next) {
                    c_f.daemon.fire_rpc("bot.upsert", v);
                }
                {
                    let mut st = c_f.state.borrow_mut();
                    if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                        *b = next;
                    }
                }
                sp.popdown();
                c_f.refresh_stage();
            });
        }
        pop_root.append(&fast_btn);

        scout_pop.set_child(Some(&pop_root));
        let sp_open = scout_pop.clone();
        scout_btn.connect_clicked(move |_| {
            sp_open.popup();
        });
        scout_row.append(&scout_btn);
        proactive_card.append(&scout_row);

        if let Some(raw_cron) = bot.cron_label.as_deref() {
            let formatted_cron = format_cron_label_for_display(raw_cron, is_english());
            if !formatted_cron.is_empty() {
                let cron_row = GtkBox::new(Orientation::Horizontal, 8);
                let cron_lbl = Label::new(Some(t("显式定时汇报", "Scheduled Report")));
                cron_lbl.add_css_class("milo-secondary");
                cron_lbl.set_hexpand(true);
                cron_lbl.set_xalign(0.0);
                let cron_val = Label::new(Some(&formatted_cron));
                cron_val.add_css_class("milo-muted");
                cron_val.set_xalign(1.0);
                cron_row.append(&cron_lbl);
                cron_row.append(&cron_val);
                proactive_card.append(&cron_row);
            }
        }

        // Quiet hours presets
        let quiet_row = GtkBox::new(Orientation::Horizontal, 6);
        let q_lbl = Label::new(Some(t("免打扰时段", "Quiet Hours")));
        q_lbl.add_css_class("milo-secondary");
        q_lbl.set_hexpand(true);
        q_lbl.set_xalign(0.0);
        quiet_row.append(&q_lbl);
        for (val, lbl_zh, lbl_en) in [
            ("22:30-08:30", "22:30–08:30", "22:30–08:30"),
            ("23:00-08:00", "23:00–08:00", "23:00–08:00"),
            ("00:00-07:00", "00:00–07:00", "00:00–07:00"),
            ("OFF", "不免打扰", "Off"),
        ] {
            let qb = Button::with_label(t(lbl_zh, lbl_en));
            qb.add_css_class(if effective_quiet.eq_ignore_ascii_case(val) {
                "milo-primary-btn"
            } else {
                "milo-chip-btn"
            });
            let c_q = ctrl.clone();
            let bot_q = bot.clone();
            let em = effective_mode.clone();
            let qv = val.to_string();
            qb.connect_clicked(move |_| {
                let mut next = bot_q.clone();
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = effective_limit;
                next.proactive_quiet_hours = qv.clone();
                if let Ok(v) = serde_json::to_value(&next) {
                    c_q.daemon.fire_rpc("bot.upsert", v);
                }
                {
                    let mut st = c_q.state.borrow_mut();
                    if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                        *b = next;
                    }
                }
                c_q.refresh_stage();
            });
            quiet_row.append(&qb);
        }
        proactive_card.append(&quiet_row);
    }
    body.append(&proactive_card);

    let actions = GtkBox::new(Orientation::Horizontal, 8);
    let save_btn = Button::with_label(t("保存修改", "Save Changes"));
    save_btn.add_css_class("milo-primary-btn");
    let c_s = ctrl.clone();
    let bot_s = bot.clone();
    let stv = soul_tv.clone();
    let mtv = mem_tv.clone();
    save_btn.connect_clicked(move |_| {
        let sb = stv.buffer();
        let mb = mtv.buffer();
        let mut next = c_s
            .state
            .borrow()
            .bot_by_id(&bot_s.id)
            .cloned()
            .unwrap_or_else(|| bot_s.clone());
        next.soul_prompt = sb.text(&sb.start_iter(), &sb.end_iter(), false).to_string();
        next.memory_markdown = mb.text(&mb.start_iter(), &mb.end_iter(), false).to_string();
        if let Ok(val) = serde_json::to_value(&next) {
            c_s.daemon.fire_rpc("bot.upsert", val);
            c_s.show_toast(t("已保存助手人设与记忆", "Saved bot profile and memory"));
        }
    });

    let chat_btn = Button::with_label(t("发起对话", "Start Chat"));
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
    let back = Button::with_label(t("← 返回", "← Back"));
    back.add_css_class("milo-chip-btn");
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.state.borrow_mut().bot_view_mode = BotViewMode::Chat;
        c_b.refresh_stage();
    });
    bar.append(&back);
    let title_lbl = Label::new(Some(t("创建新助手", "Create New Bot")));
    title_lbl.add_css_class("milo-title");
    bar.append(&title_lbl);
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
    name_entry.set_placeholder_text(Some(t(
        "助手名称（如：系统架构师）",
        "Bot name (e.g. System Architect)",
    )));

    let role_entry = Entry::new();
    role_entry.add_css_class("milo-entry");
    role_entry.set_placeholder_text(Some(t(
        "角色标签（如：后端 / 运维 / 研究）",
        "Role tag (e.g. Backend / DevOps / Research)",
    )));

    let soul_tv = TextView::new();
    soul_tv.add_css_class("milo-textarea");
    soul_tv.set_wrap_mode(WrapMode::WordChar);
    soul_tv.set_height_request(90);

    let selected_style = Rc::new(RefCell::new(BOT_AVATAR_CATALOG[0].style.to_string()));
    let selected_color = Rc::new(RefCell::new(BOT_AVATAR_CATALOG[0].default_color.to_string()));

    body.append(&Label::new(Some(t(
        "选择 Grokbot 形象（全部 50 款）",
        "Choose Grokbot Avatar (All 50)",
    ))));
    let flow = FlowBox::new();
    flow.set_max_children_per_line(10);
    flow.set_selection_mode(gtk4::SelectionMode::None);
    flow.set_row_spacing(6);
    flow.set_column_spacing(6);
    for meta in BOT_AVATAR_CATALOG {
        let btn = Button::new();
        btn.add_css_class("milo-icon-btn");
        btn.set_tooltip_text(Some(meta.localized_label()));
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
        let lbl_s = meta.localized_label();
        btn.connect_clicked(move |_| {
            *ss.borrow_mut() = st_str.clone();
            *sc.borrow_mut() = col_str.clone();
            c_toast.show_toast(&format!("{}{lbl_s}", t("已选择形象：", "Selected avatar: ")));
        });
        flow.insert(&btn, -1);
    }
    body.append(&flow);
    body.append(&name_entry);
    body.append(&role_entry);
    body.append(&soul_tv);

    let submit = Button::with_label(t("创建助手并开始对话", "Create Bot & Start Chat"));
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
            c_sub.show_toast(t("请填写助手名称", "Please enter a bot name"));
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
            role_tag: if role.is_empty() {
                t("专职助手", "Specialist Bot").into()
            } else {
                role
            },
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
        c_sub.show_toast(t("已创建新助手", "Created new bot"));
    });
    body.append(&submit);

    root.append(&make_scrolled_list(&body));
    root
}

fn build_create_group_page(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let back = Button::with_label(t("← 返回", "← Back"));
    back.add_css_class("milo-chip-btn");
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.state.borrow_mut().bot_view_mode = BotViewMode::Chat;
        c_b.refresh_stage();
    });
    bar.append(&back);
    let title_lbl = Label::new(Some(t("新建多助手协作群", "New Multi-Bot Group")));
    title_lbl.add_css_class("milo-title");
    bar.append(&title_lbl);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 12);
    body.set_margin_top(18);
    body.set_margin_start(28);
    body.set_margin_end(28);
    body.set_width_request(540);
    body.set_halign(Align::Center);

    let title_entry = Entry::new();
    title_entry.add_css_class("milo-entry");
    title_entry.set_placeholder_text(Some(t(
        "团队群名称（如：全栈攻坚组）",
        "Team group name (e.g. Full-Stack Squad)",
    )));
    body.append(&title_entry);

    let bots = ctrl.state.borrow().bots.clone();
    let checks: Rc<RefCell<Vec<(String, CheckButton)>>> = Rc::new(RefCell::new(Vec::new()));
    for b in &bots {
        let chk = CheckButton::with_label(&format!(
            "{} ({})",
            localize_dynamic(&b.name),
            localize_dynamic(&b.role_tag)
        ));
        body.append(&chk);
        checks.borrow_mut().push((b.id.clone(), chk));
    }

    let create_btn = Button::with_label(t("创建协作群", "Create Group"));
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
            c_cr.show_toast(t(
                "请填写群名称并至少勾选一位助手",
                "Enter a group name and select at least one bot",
            ));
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
        c_cr.show_toast(t("已创建协作群", "Created collaboration group"));
    });
    body.append(&create_btn);

    root.append(&make_scrolled_list(&body));
    root
}

fn proactive_kind_badge_label(raw: &str) -> Option<&'static str> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "ceo_radar" => Some(t("全局雷达", "CEO Radar")),
        "memory_echo" => Some(t("记忆回响", "Memory Echo")),
        "serendipity" => Some(t("灵感火花", "Spark")),
        "delight" => Some(t("小彩蛋", "Delight")),
        _ => None,
    }
}

fn decode_base64_texture(b64: &str) -> Option<gdk::Texture> {
    let clean = b64.trim();
    if clean.is_empty() {
        return None;
    }
    let bytes = BASE64_STD.decode(clean).ok()?;
    if bytes.is_empty() {
        return None;
    }
    let gbytes = glib::Bytes::from(&bytes);
    gdk::Texture::from_bytes(&gbytes).ok()
}

fn normalize_browser_address_input(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return trimmed.to_string();
    }
    if !trimmed.contains(' ') && trimmed.contains('.') && !trimmed.starts_with('.') && !trimmed.ends_with('.') {
        return format!("https://{trimmed}");
    }
    let encoded: String = url::form_urlencoded::byte_serialize(trimmed.as_bytes()).collect();
    format!("https://www.google.com/search?q={encoded}")
}

fn open_browser_takeover_dialog(
    ctrl: &Rc<AppController>,
    conv_id: &str,
    bubble_id: &str,
    session_id: &str,
    title: &str,
    initial_url: &str,
    preview_b64: Option<&str>,
) {
    let win_title = if title.trim().is_empty() {
        t("应用内实时浏览器", "In-App Live Browser").to_string()
    } else {
        localize_dynamic(title)
    };
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(&win_title)
        .default_width(580)
        .default_height(740)
        .build();
    win.add_css_class("milo-window");

    let root = GtkBox::new(Orientation::Vertical, 8);
    root.set_margin_top(12);
    root.set_margin_bottom(12);
    root.set_margin_start(14);
    root.set_margin_end(14);

    // Header Row
    let top_row = GtkBox::new(Orientation::Horizontal, 8);
    let url_sub = Label::new(Some(if initial_url.is_empty() {
        t("输入网址或直接点击画面操控", "Enter a URL or click directly on the live page")
    } else {
        initial_url
    }));
    url_sub.add_css_class("milo-muted");
    url_sub.set_xalign(0.0);
    url_sub.set_hexpand(true);
    url_sub.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    top_row.append(&url_sub);

    // Encrypted credential autofill button + popover
    let cred_btn = Button::with_label(t("加密填密码", "Encrypted Autofill"));
    cred_btn.add_css_class("milo-chip-btn");
    {
        let c_cred = ctrl.clone();
        let sid_cred = session_id.to_string();
        cred_btn.connect_clicked(move |btn| {
            let pop = Popover::new();
            pop.connect_closed(|p| p.unparent());
            let bx = GtkBox::new(Orientation::Vertical, 6);
            bx.set_margin_top(10);
            bx.set_margin_bottom(10);
            bx.set_margin_start(10);
            bx.set_margin_end(10);

            let u_entry = Entry::new();
            u_entry.set_placeholder_text(Some(t("账号 / 邮箱 / 手机号", "Username / Email / Phone")));
            let p_entry = PasswordEntry::new();
            p_entry.set_show_peek_icon(true);
            let o_entry = Entry::new();
            o_entry.set_placeholder_text(Some(t("验证码（选填）", "OTP / Code (Optional)")));
            let sub_btn = Button::with_label(t("加密填入并登录", "Autofill & Submit"));
            sub_btn.add_css_class("milo-primary-btn");

            let c2 = c_cred.clone();
            let sid2 = sid_cred.clone();
            let pop2 = pop.clone();
            let ue = u_entry.clone();
            let pe = p_entry.clone();
            let oe = o_entry.clone();
            sub_btn.connect_clicked(move |_| {
                let u = ue.text().to_string();
                let pw = pe.text().to_string();
                let otp = oe.text().to_string();
                pe.set_text("");
                oe.set_text("");
                pop2.popdown();
                let rx = c2.daemon.call_rpc_future(
                    "browser.takeover.fillCredentials",
                    json!({
                        "sessionId": sid2,
                        "username": u,
                        "password": pw,
                        "otp": otp,
                        "autoSubmit": true,
                    }),
                    8,
                );
                let c_toast = c2.clone();
                glib::MainContext::default().spawn_local(async move {
                    match rx.await {
                        Ok(Ok(_)) => c_toast.show_toast(t("已加密填入登录信息", "Encrypted credentials autofilled")),
                        Ok(Err(e)) => c_toast.show_toast(&e),
                        Err(_) => {}
                    }
                });
            });

            bx.append(&u_entry);
            bx.append(&p_entry);
            bx.append(&o_entry);
            bx.append(&sub_btn);
            pop.set_child(Some(&bx));
            pop.set_parent(btn);
            pop.popup();
        });
    }
    top_row.append(&cred_btn);

    let handback_btn = Button::with_label(t("登好了 · 交回继续", "Done — Hand Back"));
    handback_btn.add_css_class("milo-primary-btn");
    {
        let c_hb = ctrl.clone();
        let cid_hb = conv_id.to_string();
        let bid_hb = bubble_id.to_string();
        let sid_hb = session_id.to_string();
        let win_hb = win.clone();
        handback_btn.connect_clicked(move |_| {
            if !bid_hb.is_empty() {
                c_hb.daemon.fire_rpc(
                    "bot.resolveTakeover",
                    json!({ "conversationId": cid_hb, "bubbleId": bid_hb }),
                );
            } else {
                c_hb.daemon.fire_rpc(
                    "browser.takeover.setControl",
                    json!({ "sessionId": sid_hb, "controlMode": "BOT" }),
                );
            }
            win_hb.close();
        });
    }
    top_row.append(&handback_btn);
    root.append(&top_row);

    // Navigation Bar
    let nav_row = GtkBox::new(Orientation::Horizontal, 6);
    let back_btn = Button::with_label("←");
    back_btn.add_css_class("milo-chip-btn");
    let fwd_btn = Button::with_label("→");
    fwd_btn.add_css_class("milo-chip-btn");
    let reload_btn = Button::with_label("↻");
    reload_btn.add_css_class("milo-chip-btn");
    let addr_entry = Entry::new();
    addr_entry.set_hexpand(true);
    addr_entry.set_placeholder_text(Some(t("输入网址或搜索词，回车前往…", "Enter URL or search query…")));
    if !initial_url.is_empty() {
        addr_entry.set_text(initial_url);
    }
    let go_btn = Button::with_label(t("前往", "Go"));
    go_btn.add_css_class("milo-chip-btn");

    {
        let c_b = ctrl.clone();
        let sid_b = session_id.to_string();
        back_btn.connect_clicked(move |_| {
            c_b.daemon.fire_rpc("browser.takeover.input", json!({ "sessionId": sid_b, "action": "back" }));
        });
        let c_f = ctrl.clone();
        let sid_f = session_id.to_string();
        fwd_btn.connect_clicked(move |_| {
            c_f.daemon.fire_rpc("browser.takeover.input", json!({ "sessionId": sid_f, "action": "forward" }));
        });
        let c_r = ctrl.clone();
        let sid_r = session_id.to_string();
        reload_btn.connect_clicked(move |_| {
            c_r.daemon.fire_rpc("browser.takeover.input", json!({ "sessionId": sid_r, "action": "reload" }));
        });
        let c_go = ctrl.clone();
        let sid_go = session_id.to_string();
        let ae_go = addr_entry.clone();
        let sub_go = url_sub.clone();
        let do_nav = Rc::new(move || {
            let norm = normalize_browser_address_input(&ae_go.text());
            if !norm.is_empty() {
                ae_go.set_text(&norm);
                sub_go.set_text(&norm);
                c_go.daemon.fire_rpc(
                    "browser.takeover.input",
                    json!({ "sessionId": sid_go, "action": "navigate", "url": norm }),
                );
            }
        });
        let dn1 = do_nav.clone();
        addr_entry.connect_activate(move |_| dn1());
        let dn2 = do_nav.clone();
        go_btn.connect_clicked(move |_| dn2());
    }
    nav_row.append(&back_btn);
    nav_row.append(&fwd_btn);
    nav_row.append(&reload_btn);
    nav_row.append(&addr_entry);
    nav_row.append(&go_btn);
    root.append(&nav_row);

    // Live Canvas Picture + Click / Drag / Scroll Controllers
    let pic = Picture::new();
    pic.set_content_fit(ContentFit::Contain);
    pic.set_hexpand(true);
    pic.set_vexpand(true);
    pic.set_size_request(390, 560);
    if let Some(b64) = preview_b64 {
        if let Some(tex) = decode_base64_texture(b64) {
            pic.set_paintable(Some(&tex));
        }
    }

    let vp_size: Rc<RefCell<(f64, f64)>> = Rc::new(RefCell::new((390.0, 780.0)));
    let drag_active: Rc<RefCell<bool>> = Rc::new(RefCell::new(false));
    let drag_start_xy: Rc<RefCell<(f64, f64)>> = Rc::new(RefCell::new((0.0, 0.0)));

    let map_widget_to_norm = {
        let pic_m = pic.clone();
        let vp_m = vp_size.clone();
        Rc::new(move |wx: f64, wy: f64| -> Option<(f64, f64)> {
            let ww = pic_m.width().max(1) as f64;
            let wh = pic_m.height().max(1) as f64;
            let (vw, vh) = *vp_m.borrow();
            let src_ratio = (vw / vh.max(1.0)).max(0.1);
            let dst_ratio = ww / wh;
            let (dw, dh, left, top) = if src_ratio > dst_ratio {
                let h = ww / src_ratio;
                (ww, h, 0.0, (wh - h) * 0.5)
            } else {
                let w = wh * src_ratio;
                (w, wh, (ww - w) * 0.5, 0.0)
            };
            let nx = ((wx - left) / dw.max(1.0)).clamp(0.0, 1.0);
            let ny = ((wy - top) / dh.max(1.0)).clamp(0.0, 1.0);
            Some((nx, ny))
        })
    };

    // Click -> atomic tap (skipped when a drag gesture occurred)
    {
        let click = GestureClick::new();
        let c_tap = ctrl.clone();
        let sid_tap = session_id.to_string();
        let map_tap = map_widget_to_norm.clone();
        let da_tap = drag_active.clone();
        click.connect_released(move |_, _, x, y| {
            if *da_tap.borrow() {
                return;
            }
            if let Some((nx, ny)) = map_tap(x, y) {
                c_tap.daemon.fire_rpc(
                    "browser.takeover.input",
                    json!({ "sessionId": sid_tap, "action": "tap", "x": nx, "y": ny }),
                );
            }
        });
        pic.add_controller(click);
    }

    // Drag -> touchStart / touchMove / touchEnd (CAPTCHA sliders & mobile touch drags)
    {
        let drag = GestureDrag::new();
        let da1 = drag_active.clone();
        let ds1 = drag_start_xy.clone();
        drag.connect_drag_begin(move |_, sx, sy| {
            *da1.borrow_mut() = false;
            *ds1.borrow_mut() = (sx, sy);
        });
        let c_dm = ctrl.clone();
        let sid_dm = session_id.to_string();
        let map_dm = map_widget_to_norm.clone();
        let da2 = drag_active.clone();
        let ds2 = drag_start_xy.clone();
        drag.connect_drag_update(move |_, ox, oy| {
            if ox.hypot(oy) < 6.0 {
                return;
            }
            let (sx, sy) = *ds2.borrow();
            if !*da2.borrow() {
                *da2.borrow_mut() = true;
                if let Some((snx, sny)) = map_dm(sx, sy) {
                    c_dm.daemon.send_transient_rpc(
                        "browser.takeover.input",
                        json!({ "sessionId": sid_dm, "action": "touchStart", "x": snx, "y": sny }),
                    );
                }
            }
            if let Some((nx, ny)) = map_dm(sx + ox, sy + oy) {
                c_dm.daemon.send_transient_rpc(
                    "browser.takeover.input",
                    json!({ "sessionId": sid_dm, "action": "touchMove", "x": nx, "y": ny }),
                );
            }
        });
        let c_de = ctrl.clone();
        let sid_de = session_id.to_string();
        let map_de = map_widget_to_norm.clone();
        let da3 = drag_active.clone();
        let ds3 = drag_start_xy.clone();
        drag.connect_drag_end(move |_, ox, oy| {
            if *da3.borrow() {
                let (sx, sy) = *ds3.borrow();
                if let Some((nx, ny)) = map_de(sx + ox, sy + oy) {
                    c_de.daemon.fire_rpc(
                        "browser.takeover.input",
                        json!({ "sessionId": sid_de, "action": "touchEnd", "x": nx, "y": ny }),
                    );
                }
                let da_reset = da3.clone();
                glib::idle_add_local_once(move || {
                    *da_reset.borrow_mut() = false;
                });
            }
        });
        pic.add_controller(drag);
    }

    // Mouse wheel / touchpad scroll
    {
        let scroll = EventControllerScroll::new(EventControllerScrollFlags::BOTH_AXES);
        let c_sc = ctrl.clone();
        let sid_sc = session_id.to_string();
        scroll.connect_scroll(move |_, dx, dy| {
            c_sc.daemon.send_transient_rpc(
                "browser.takeover.input",
                json!({
                    "sessionId": sid_sc,
                    "action": "scroll",
                    "x": 0.5,
                    "y": 0.5,
                    "deltaX": dx * 48.0,
                    "deltaY": dy * 64.0,
                }),
            );
            glib::Propagation::Stop
        });
        pic.add_controller(scroll);
    }
    root.append(&pic);

    // Bottom Text / Key Input Row
    let input_row = GtkBox::new(Orientation::Horizontal, 6);
    let txt_entry = Entry::new();
    txt_entry.set_hexpand(true);
    txt_entry.set_placeholder_text(Some(t(
        "先点击网页中的输入框，再在此输入文字并回车提交…",
        "Click a webpage input field, then type here & press Enter…",
    )));
    let type_btn = Button::with_label(t("填入", "Type"));
    type_btn.add_css_class("milo-chip-btn");
    let bksp_btn = Button::with_label("⌫");
    bksp_btn.add_css_class("milo-chip-btn");
    let enter_btn = Button::with_label("↵");
    enter_btn.add_css_class("milo-primary-btn");

    {
        let c_t = ctrl.clone();
        let sid_t = session_id.to_string();
        let te_t = txt_entry.clone();
        type_btn.connect_clicked(move |_| {
            let txt = te_t.text().to_string();
            if !txt.is_empty() {
                te_t.set_text("");
                c_t.daemon.send_transient_rpc(
                    "browser.takeover.input",
                    json!({ "sessionId": sid_t, "action": "text", "text": txt }),
                );
            }
        });

        let c_bk = ctrl.clone();
        let sid_bk = session_id.to_string();
        bksp_btn.connect_clicked(move |_| {
            c_bk.daemon.fire_rpc(
                "browser.takeover.input",
                json!({ "sessionId": sid_bk, "action": "key", "key": "Backspace" }),
            );
        });

        let c_en = ctrl.clone();
        let sid_en = session_id.to_string();
        let te_en = txt_entry.clone();
        let send_enter = Rc::new(move || {
            let txt = te_en.text().to_string();
            te_en.set_text("");
            if !txt.is_empty() {
                c_en.daemon.fire_rpc(
                    "browser.takeover.input",
                    json!({ "sessionId": sid_en, "action": "text", "text": txt }),
                );
            }
            c_en.daemon.fire_rpc(
                "browser.takeover.input",
                json!({ "sessionId": sid_en, "action": "key", "key": "Enter" }),
            );
        });
        let se1 = send_enter.clone();
        txt_entry.connect_activate(move |_| se1());
        let se2 = send_enter.clone();
        enter_btn.connect_clicked(move |_| se2());
    }
    input_row.append(&txt_entry);
    input_row.append(&type_btn);
    input_row.append(&bksp_btn);
    input_row.append(&enter_btn);
    root.append(&input_row);

    win.set_child(Some(&root));

    // Register live frame listener & attach stream
    let listener_id = {
        let c_ack = ctrl.clone();
        let sid_ev = session_id.to_string();
        let pic_ev = pic.clone();
        let sub_ev = url_sub.clone();
        let ae_ev = addr_entry.clone();
        let vp_ev = vp_size.clone();
        ctrl.register_browser_listener(Rc::new(move |ev: &BrowserFrameEvent| {
            if ev.session_id != sid_ev {
                return;
            }
            if ev.seq > 0 {
                c_ack.daemon.send_transient_rpc(
                    "browser.takeover.ack",
                    json!({ "sessionId": sid_ev, "seq": ev.seq }),
                );
            }
            if ev.viewport_width > 0 && ev.viewport_height > 0 {
                *vp_ev.borrow_mut() = (ev.viewport_width as f64, ev.viewport_height as f64);
            }
            if !ev.data.is_empty() {
                if let Some(tex) = decode_base64_texture(&ev.data) {
                    pic_ev.set_paintable(Some(&tex));
                }
            }
            if !ev.page_url.is_empty() && ev.page_url != "about:blank" {
                sub_ev.set_text(&ev.page_url);
                if ae_ev.text().is_empty() || ae_ev.text() == "about:blank" {
                    ae_ev.set_text(&ev.page_url);
                }
            }
        }))
    };

    {
        let rx_att = ctrl.daemon.call_rpc_future(
            "browser.takeover.attach",
            json!({
                "sessionId": session_id,
                "mode": "fullscreen",
                "url": initial_url,
                "viewportMode": "MOBILE",
                "width": 390,
                "height": 780,
                "controlMode": "USER",
                "transportHint": "fast",
            }),
            18,
        );
        let pic_att = pic.clone();
        let sub_att = url_sub.clone();
        let ae_att = addr_entry.clone();
        let vp_att = vp_size.clone();
        glib::MainContext::default().spawn_local(async move {
            if let Ok(Ok(res)) = rx_att.await {
                let vw = res.get("viewportWidth").and_then(|v| v.as_i64()).unwrap_or(390);
                let vh = res.get("viewportHeight").and_then(|v| v.as_i64()).unwrap_or(780);
                *vp_att.borrow_mut() = (vw as f64, vh as f64);
                if let Some(b64) = res.get("frameBase64").and_then(|v| v.as_str()) {
                    if let Some(tex) = decode_base64_texture(b64) {
                        pic_att.set_paintable(Some(&tex));
                    }
                }
                if let Some(u) = res.get("pageUrl").and_then(|v| v.as_str()) {
                    if !u.is_empty() && u != "about:blank" {
                        sub_att.set_text(u);
                        ae_att.set_text(u);
                    }
                }
            }
        });
    }

    {
        let c_cl = ctrl.clone();
        let sid_cl = session_id.to_string();
        win.connect_close_request(move |_| {
            c_cl.unregister_browser_listener(listener_id);
            c_cl.daemon.send_transient_rpc(
                "browser.takeover.detach",
                json!({ "sessionId": sid_cl }),
            );
            glib::Propagation::Proceed
        });
    }

    win.present();
}
