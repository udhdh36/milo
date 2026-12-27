use crate::avatars::{bot_avatar_widget, group_mosaic_avatar_widget, BOT_AVATAR_CATALOG};
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{icon_widget, provider_icon_widget, MiloIcon};
use crate::markdown::{
    inline_to_pango_for_surface, make_rich_label, render_markdown_box, StreamingInkLabelAnimator,
};
use crate::models::*;
use crate::state::{
    bot_live_stream_fast_path_eligible, compute_anchored_stream_follow_delta,
    compute_model_list_target_height, compute_viewport_shrink_scroll_y, effective_step_status,
    process_steps_live_sig, select_turn_anchor_index, should_full_pin_to_bottom_on_incremental,
    should_scroll_to_bottom_on_refresh, summarize_unified_trace, visible_process_steps, AppState,
    BotMarkReadRequest,
};
use crate::ui::chat::{
    attach_shimmer_animation, build_model_rows_box, build_run_diff_card,
    build_semantic_process_step_row, fast_str_edge_sig, make_live_dot, PopoverHeightSpring,
};
use crate::ui::sidebar::open_confirm_dialog;
use crate::ui::{
    attach_escape_to_close, attach_file_drop_target, build_message_attachments_widget, clear_box,
    make_scrolled_list, open_multi_attachment_dialog, populate_staged_attachments_slot,
    wrap_clamped_column, AppController,
};
use base64::engine::general_purpose::STANDARD as BASE64_STD;
use base64::Engine as _;
use gtk4::gdk;
use gtk4::gio;
use gtk4::glib;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, CheckButton, ContentFit, Entry, EventControllerKey,
    EventControllerMotion, EventControllerScroll, EventControllerScrollFlags, FlowBox,
    GestureDrag, HeaderBar, Label, Orientation, Overlay, PasswordEntry, Picture,
    Popover, Revealer, RevealerTransitionType, ScrolledWindow, Stack, StackTransitionType, Switch,
    TextView, Window, WrapMode,
};
use serde_json::json;
use std::cell::{Cell, RefCell};
use std::collections::hash_map::DefaultHasher;
use std::collections::{HashMap, VecDeque};
use std::hash::{Hash, Hasher};
use std::rc::Rc;
use std::time::{Duration, Instant};

struct BotLiveStreamTarget {
    body_ink: StreamingInkLabelAnimator,
    think_lbl: Option<Label>,
    think_ink: Option<StreamingInkLabelAnimator>,
    expected_steps_sig: u64,
    last_text_len: Cell<usize>,
    last_text_edge: Cell<u64>,
    last_thinking_len: Cell<usize>,
    last_thinking_edge: Cell<u64>,
}

struct RenderedBotRow {
    bubble_id: String,
    is_from_user: bool,
    is_context_reset_marker: bool,
    fingerprint: u64,
    widget: GtkBox,
}

struct BotConvRenderMeta {
    id: String,
    bot_id: String,
    scope_key: String,
    is_running: bool,
    tickets_fp: u64,
    tickets: Vec<BotTicketItem>,
}

fn tickets_fingerprint(tickets: &[BotTicketItem]) -> u64 {
    let mut h = DefaultHasher::new();
    tickets.len().hash(&mut h);
    for tk in tickets {
        tk.id.hash(&mut h);
        tk.status.hash(&mut h);
        tk.title.hash(&mut h);
        tk.engine_name.hash(&mut h);
    }
    is_english().hash(&mut h);
    h.finish()
}

fn bot_bubble_fingerprint(
    conv_id: &str,
    default_bot_id: &str,
    b: &BotChatBubble,
    bots: &[BotContact],
    streaming: bool,
    pal: &crate::theme::MiloPalette,
    font_scale: ChatFontScale,
) -> u64 {
    let mut h = DefaultHasher::new();
    conv_id.hash(&mut h);
    b.id.hash(&mut h);
    b.is_from_user.hash(&mut h);
    b.text.hash(&mut h);
    b.thinking_text.hash(&mut h);
    b.timestamp.hash(&mut h);
    b.created_at_ms.hash(&mut h);
    b.engine_badge.hash(&mut h);
    b.proactive_kind.hash(&mut h);
    b.activity_label.hash(&mut h);
    b.delivery_status.hash(&mut h);
    b.is_process_expanded.hash(&mut h);
    streaming.hash(&mut h);
    pal.is_dark.hash(&mut h);
    pal.accent.hash(&mut h);
    pal.user_bubble.hash(&mut h);
    std::mem::discriminant(&font_scale).hash(&mut h);
    is_english().hash(&mut h);

    if !b.is_from_user {
        let speaker_id = b.speaker_bot_id.as_deref().unwrap_or(default_bot_id);
        speaker_id.hash(&mut h);
        if let Some(sp) = bots.iter().find(|x| x.id == speaker_id) {
            sp.name.hash(&mut h);
            sp.avatar_style.hash(&mut h);
            sp.avatar_color.hash(&mut h);
        }
    }

    b.process_steps.len().hash(&mut h);
    for st in &b.process_steps {
        st.uid.hash(&mut h);
        st.title.hash(&mut h);
        st.command.hash(&mut h);
        st.duration_label.hash(&mut h);
        st.output_log.hash(&mut h);
        st.is_warning.hash(&mut h);
        st.status.hash(&mut h);
        st.tool_kind.hash(&mut h);
        st.tool_name.hash(&mut h);
        st.target.hash(&mut h);
        st.args_summary.len().hash(&mut h);
        for arg in &st.args_summary {
            arg.key.hash(&mut h);
            arg.value.hash(&mut h);
        }
        st.duration_ms.hash(&mut h);
    }

    b.attachments.len().hash(&mut h);
    for att in &b.attachments {
        att.id.hash(&mut h);
        att.kind.hash(&mut h);
        att.name.hash(&mut h);
        att.remote_path.hash(&mut h);
        att.uri_string.hash(&mut h);
        att.mime_type.hash(&mut h);
        att.size_bytes.hash(&mut h);
        std::mem::discriminant(&att.upload_status).hash(&mut h);
    }

    if let Some(ref ap) = b.approval_card {
        ap.id.hash(&mut h);
        ap.title.hash(&mut h);
        ap.command_preview.hash(&mut h);
        ap.decision.hash(&mut h);
    }
    if let Some(ref q) = b.question_card {
        q.id.hash(&mut h);
        q.question.hash(&mut h);
        q.options.hash(&mut h);
        q.selected_option.hash(&mut h);
    }
    if let Some(ref tk) = b.takeover_card {
        tk.id.hash(&mut h);
        tk.title.hash(&mut h);
        tk.detail.hash(&mut h);
        tk.is_resolved.hash(&mut h);
        tk.page_url.hash(&mut h);
        tk.session_id.hash(&mut h);
        tk.preview_base64.as_deref().map(fast_str_edge_sig).hash(&mut h);
    }
    if let Some(ref rd) = b.run_diff_card {
        rd.files.len().hash(&mut h);
        for f in &rd.files {
            f.path.hash(&mut h);
            f.additions.hash(&mut h);
            f.deletions.hash(&mut h);
            f.diff_snippet.hash(&mut h);
        }
    }
    if let Some(ref rq) = b.reply_quote {
        rq.bubble_id.hash(&mut h);
        rq.sender_name.hash(&mut h);
        rq.excerpt.hash(&mut h);
    }
    if let Some(ref fw) = b.forward_record {
        fw.title.hash(&mut h);
        fw.lines.len().hash(&mut h);
    }
    b.reactions.len().hash(&mut h);
    for rx in &b.reactions {
        rx.emoji.hash(&mut h);
    }
    h.finish()
}

fn mutate_live_bot(
    ctrl: &Rc<AppController>,
    bot_id: &str,
    f: impl FnOnce(&mut BotContact),
) -> Option<BotContact> {
    let next = {
        let mut st = ctrl.state.borrow_mut();
        st.bots.iter_mut().find(|b| b.id == bot_id).map(|b| {
            f(b);
            b.clone()
        })
    };
    if let Some(ref b) = next {
        if let Ok(v) = serde_json::to_value(b) {
            ctrl.daemon.fire_rpc("bot.upsert", v);
        }
    }
    next
}

fn mutate_live_bot_conv(
    ctrl: &Rc<AppController>,
    conv_id: &str,
    f: impl FnOnce(&mut BotConversation),
) -> Option<BotConversation> {
    let next = {
        let mut st = ctrl.state.borrow_mut();
        st.bot_conversations
            .iter_mut()
            .find(|c| c.id == conv_id)
            .map(|c| {
                f(c);
                c.clone()
            })
    };
    if let Some(ref c) = next {
        let wire = c.without_drafts();
        if let Ok(v) = serde_json::to_value(&wire) {
            ctrl.daemon.fire_rpc("botConv.upsert", v);
        }
    }
    next
}

fn bot_scope_key(conv: &BotConversation) -> String {
    format!(
        "{}|{}|{}",
        conv.id,
        conv.active_topic_id.as_deref().unwrap_or(""),
        conv.active_side_chat_id.as_deref().unwrap_or("")
    )
}

pub struct BotWorkspaceView {
    pub root: GtkBox,
    mode_slot: GtkBox,
    chat_container: GtkBox,
    header_slot: GtkBox,
    topics_scroll: ScrolledWindow,
    topics_slot: GtkBox,
    scrolled: ScrolledWindow,
    tickets_slot: GtkBox,
    messages_box: GtkBox,
    reply_banner_slot: GtkBox,
    attachments_scroll: ScrolledWindow,
    attachments_slot: GtkBox,
    composer_controls_slot: GtkBox,
    composer_tv: TextView,
    placeholder_lbl: Label,
    send_slot: GtkBox,
    live_stream_targets: RefCell<HashMap<(String, String), BotLiveStreamTarget>>,
    rendered_rows: RefCell<Vec<RenderedBotRow>>,
    last_tickets_fp: Cell<u64>,
    drafts_by_scope: RefCell<HashMap<String, String>>,
    last_scope_key: RefCell<String>,
    last_scroll_scope_key: RefCell<String>,
    last_message_count: Cell<usize>,
    was_in_chat_mode: Cell<bool>,
    user_scrolled_up: Cell<bool>,
    last_scroll_value: Cell<f64>,
    last_page_size: Cell<f64>,
    pin_latch_active: Cell<bool>,
    pin_latch_anchored: Cell<bool>,
    pin_latch_deadline: Cell<Instant>,
    scroll_idle_pending: Rc<Cell<bool>>,
    scroll_expire_pending: Rc<Cell<bool>>,
    programmatic_scroll: Cell<bool>,
    in_preedit: Cell<bool>,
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
        let topics_scroll = ScrolledWindow::new();
        topics_scroll.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
        topics_scroll.set_propagate_natural_height(true);
        topics_scroll.set_child(Some(&topics_slot));
        topics_scroll.set_visible(false);
        chat_container.append(&header_slot);
        chat_container.append(&topics_scroll);

        let scroll_content = GtkBox::new(Orientation::Vertical, 12);
        scroll_content.set_margin_top(16);
        scroll_content.set_margin_bottom(22);
        scroll_content.set_hexpand(true);
        scroll_content.set_vexpand(true);

        let tickets_slot = GtkBox::new(Orientation::Vertical, 0);
        tickets_slot.set_hexpand(true);
        tickets_slot.set_visible(false);
        scroll_content.append(&tickets_slot);

        let messages_box = GtkBox::new(Orientation::Vertical, 14);
        messages_box.set_hexpand(true);
        messages_box.set_vexpand(true);
        scroll_content.append(&messages_box);

        let clamped_messages = wrap_clamped_column(&scroll_content, 820, 20);
        clamped_messages.set_vexpand(true);

        let scrolled = ScrolledWindow::new();
        scrolled.set_vexpand(true);
        scrolled.set_hexpand(true);
        scrolled.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        scrolled.set_child(Some(&clamped_messages));
        chat_container.append(&scrolled);

        let dock_wrap = GtkBox::new(Orientation::Vertical, 4);
        dock_wrap.set_margin_bottom(14);
        dock_wrap.set_margin_top(6);
        dock_wrap.set_hexpand(true);

        let shell = GtkBox::new(Orientation::Vertical, 6);
        shell.add_css_class("milo-composer-shell");
        shell.set_hexpand(true);

        let reply_banner_slot = GtkBox::new(Orientation::Horizontal, 8);
        reply_banner_slot.add_css_class("milo-md-quote");
        reply_banner_slot.set_visible(false);
        shell.append(&reply_banner_slot);

        let attachments_slot = GtkBox::new(Orientation::Horizontal, 6);
        let attachments_scroll = ScrolledWindow::new();
        attachments_scroll.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
        attachments_scroll.set_propagate_natural_height(true);
        attachments_scroll.set_child(Some(&attachments_slot));
        attachments_scroll.set_visible(false);
        shell.append(&attachments_scroll);

        let composer_tv = TextView::new();
        composer_tv.add_css_class("milo-composer-textview");
        composer_tv.set_wrap_mode(WrapMode::WordChar);
        composer_tv.set_accepts_tab(false);
        composer_tv.set_top_margin(4);
        composer_tv.set_bottom_margin(4);
        composer_tv.set_left_margin(4);
        composer_tv.set_right_margin(4);

        let tv_sc = ScrolledWindow::new();
        tv_sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        tv_sc.set_min_content_height(42);
        tv_sc.set_max_content_height(180);
        tv_sc.set_propagate_natural_height(true);
        tv_sc.set_child(Some(&composer_tv));

        let placeholder_lbl = Label::new(Some(t("发消息…", "Message…")));
        placeholder_lbl.add_css_class("milo-composer-placeholder");
        placeholder_lbl.set_halign(Align::Start);
        placeholder_lbl.set_valign(Align::Start);
        placeholder_lbl.set_xalign(0.0);
        placeholder_lbl.set_margin_top(4);
        placeholder_lbl.set_margin_start(4);
        placeholder_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        placeholder_lbl.set_can_target(false);

        let tv_overlay = Overlay::new();
        tv_overlay.set_child(Some(&tv_sc));
        tv_overlay.add_overlay(&placeholder_lbl);
        tv_overlay.set_measure_overlay(&placeholder_lbl, false);
        shell.append(&tv_overlay);

        let bottom = GtkBox::new(Orientation::Horizontal, 6);
        bottom.set_valign(Align::Center);
        let composer_controls_slot = GtkBox::new(Orientation::Horizontal, 6);
        composer_controls_slot.set_hexpand(true);
        composer_controls_slot.set_valign(Align::Center);
        let send_slot = GtkBox::new(Orientation::Horizontal, 4);
        send_slot.set_valign(Align::Center);
        bottom.append(&composer_controls_slot);
        bottom.append(&send_slot);
        shell.append(&bottom);
        dock_wrap.append(&shell);
        let clamped_dock = wrap_clamped_column(&dock_wrap, 820, 20);
        chat_container.append(&clamped_dock);

        // Drag-and-drop file upload onto Bot composer (scope-keyed)
        let c_drop = ctrl.clone();
        attach_file_drop_target(
            &shell,
            ctrl,
            true,
            Rc::new(move || c_drop.state.borrow().active_bot_conv().map(bot_scope_key)),
        );

        root.append(&mode_slot);
        root.append(&chat_container);

        let view = Rc::new(Self {
            root,
            mode_slot,
            chat_container,
            header_slot,
            topics_scroll,
            topics_slot,
            scrolled,
            tickets_slot,
            messages_box,
            reply_banner_slot,
            attachments_scroll,
            attachments_slot,
            composer_controls_slot,
            composer_tv: composer_tv.clone(),
            placeholder_lbl: placeholder_lbl.clone(),
            send_slot,
            live_stream_targets: RefCell::new(HashMap::new()),
            rendered_rows: RefCell::new(Vec::new()),
            last_tickets_fp: Cell::new(0),
            drafts_by_scope: RefCell::new(HashMap::new()),
            last_scope_key: RefCell::new(String::new()),
            last_scroll_scope_key: RefCell::new(String::new()),
            last_message_count: Cell::new(0),
            was_in_chat_mode: Cell::new(false),
            user_scrolled_up: Cell::new(false),
            last_scroll_value: Cell::new(0.0),
            last_page_size: Cell::new(0.0),
            pin_latch_active: Cell::new(false),
            pin_latch_anchored: Cell::new(false),
            pin_latch_deadline: Cell::new(Instant::now()),
            scroll_idle_pending: Rc::new(Cell::new(false)),
            scroll_expire_pending: Rc::new(Cell::new(false)),
            programmatic_scroll: Cell::new(false),
            in_preedit: Cell::new(false),
        });

        // Track user upward scrolling & re-pin bottom across multi-pass GTK4 layout / async image loads
        {
            let scroll_ctrl = EventControllerScroll::new(EventControllerScrollFlags::VERTICAL);
            let vw = Rc::downgrade(&view);
            scroll_ctrl.connect_scroll(move |_, _, dy| {
                if dy < -0.01 {
                    if let Some(v) = vw.upgrade() {
                        v.disarm_bottom_pin_latch();
                        v.user_scrolled_up.set(true);
                    }
                }
                glib::Propagation::Proceed
            });
            view.scrolled.add_controller(scroll_ctrl);

            let adj = view.scrolled.vadjustment();
            let vw_val = Rc::downgrade(&view);
            adj.connect_value_changed(move |a| {
                if let Some(v) = vw_val.upgrade() {
                    let cur = a.value();
                    let prev = v.last_scroll_value.replace(cur);
                    if v.programmatic_scroll.get() {
                        return;
                    }
                    let upper = a.upper();
                    let page = a.page_size();
                    if upper > page + 20.0 {
                        let dist = (upper - page - cur).max(0.0);
                        if cur < prev - 0.5 {
                            v.disarm_bottom_pin_latch();
                            v.user_scrolled_up.set(true);
                        } else if dist >= 90.0 {
                            v.disarm_bottom_pin_latch();
                            v.user_scrolled_up.set(true);
                        } else if cur > prev + 0.5 && dist < 24.0 {
                            v.user_scrolled_up.set(false);
                        }
                    }
                }
            });

            let vw_upper = Rc::downgrade(&view);
            adj.connect_notify_local(Some("upper"), move |_, _| {
                if let Some(v) = vw_upper.upgrade() {
                    if v.pin_latch_active.get() && !v.user_scrolled_up.get() {
                        v.apply_active_pin_latch_now();
                    }
                }
            });

            let vw_page = Rc::downgrade(&view);
            adj.connect_notify_local(Some("page-size"), move |a, _| {
                if let Some(v) = vw_page.upgrade() {
                    let new_page = a.page_size();
                    let prev_page = v.last_page_size.replace(new_page);
                    if v.pin_latch_active.get() && !v.user_scrolled_up.get() {
                        v.apply_active_pin_latch_now();
                    } else if let Some(target) = compute_viewport_shrink_scroll_y(
                        a.upper(),
                        prev_page,
                        new_page,
                        a.value(),
                        v.user_scrolled_up.get(),
                        0.0,
                    ) {
                        v.programmatic_scroll.set(true);
                        a.set_value(target);
                        v.last_scroll_value.set(target);
                        v.programmatic_scroll.set(false);
                    }
                }
            });
        }

        // CJK IME preedit tracking so Enter commits IME candidates instead of sending broken text
        {
            let v_ime = view.clone();
            composer_tv.connect_preedit_changed(move |tv, preedit| {
                let composing = !preedit.is_empty();
                v_ime.in_preedit.set(composing);
                let empty = tv.buffer().char_count() == 0;
                v_ime.placeholder_lbl.set_visible(empty && !composing);
            });
        }

        let v_buf = view.clone();
        composer_tv.buffer().connect_changed(move |buf| {
            let txt = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
            v_buf
                .placeholder_lbl
                .set_visible(txt.is_empty() && !v_buf.in_preedit.get());
            let scope = v_buf.last_scope_key.borrow().clone();
            if !scope.is_empty() {
                v_buf.drafts_by_scope.borrow_mut().insert(scope, txt);
            }
        });

        let key_ctrl = EventControllerKey::new();
        let v_k = view.clone();
        let c_k = ctrl.clone();
        key_ctrl.connect_key_pressed(move |_, key, _, mods| {
            if v_k.in_preedit.get() {
                return glib::Propagation::Proceed;
            }
            let ctrl_or_meta = mods.contains(gdk::ModifierType::CONTROL_MASK)
                || mods.contains(gdk::ModifierType::META_MASK);
            if ctrl_or_meta
                && !mods.contains(gdk::ModifierType::SHIFT_MASK)
                && !mods.contains(gdk::ModifierType::ALT_MASK)
                && matches!(key, gdk::Key::v | gdk::Key::V)
            {
                if v_k.try_paste_clipboard_media(&c_k) {
                    return glib::Propagation::Stop;
                }
                return glib::Propagation::Proceed;
            }
            if (key == gdk::Key::Return || key == gdk::Key::KP_Enter)
                && !mods.contains(gdk::ModifierType::SHIFT_MASK)
                && !mods.contains(gdk::ModifierType::CONTROL_MASK)
                && !mods.contains(gdk::ModifierType::ALT_MASK)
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

    fn try_paste_clipboard_media(self: &Rc<Self>, ctrl: &Rc<AppController>) -> bool {
        let Some(scope) = ctrl.state.borrow().active_bot_conv().map(bot_scope_key) else {
            return false;
        };
        let Some(display) = gdk::Display::default() else {
            return false;
        };
        let clipboard = display.clipboard();
        let formats = clipboard.formats();
        if formats.contains_type(gdk::FileList::static_type()) {
            let c = ctrl.clone();
            clipboard.read_value_async(
                gdk::FileList::static_type(),
                glib::Priority::DEFAULT,
                gio::Cancellable::NONE,
                move |res| {
                    if let Ok(val) = res {
                        if let Ok(fl) = val.get::<gdk::FileList>() {
                            for f in fl.files() {
                                if let Some(path) = f.path() {
                                    if path.is_file() {
                                        c.start_attachment_upload(true, scope.clone(), path);
                                    }
                                }
                            }
                        }
                    }
                },
            );
            return true;
        }
        if formats.contain_mime_type("image/png")
            || formats.contain_mime_type("image/jpeg")
            || formats.contain_mime_type("image/webp")
            || formats.contains_type(gdk::Texture::static_type())
        {
            let c = ctrl.clone();
            clipboard.read_texture_async(gio::Cancellable::NONE, move |res| {
                if let Ok(Some(tex)) = res {
                    let dir = dirs::cache_dir()
                        .unwrap_or_else(std::env::temp_dir)
                        .join("milo-desktop")
                        .join("pasted");
                    let _ = std::fs::create_dir_all(&dir);
                    let path = dir.join(format!("bot_clip_{}.png", uuid::Uuid::new_v4().simple()));
                    if tex.save_to_png(&path).is_ok() {
                        c.start_attachment_upload(true, scope, path);
                    }
                }
            });
            return true;
        }
        false
    }

    pub fn refresh_full(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let mode = ctrl.state.borrow().bot_view_mode;
        match mode {
            BotViewMode::Chat => {
                let returned_to_chat = !self.was_in_chat_mode.replace(true);
                let cur_scope = ctrl
                    .state
                    .borrow()
                    .active_bot_conv()
                    .map(bot_scope_key)
                    .unwrap_or_default();
                let scope_changed = *self.last_scope_key.borrow() != cur_scope;
                if scope_changed {
                    *self.last_scope_key.borrow_mut() = cur_scope.clone();
                    ctrl.state.borrow_mut().bot_reply_quote = None;
                    let draft = self
                        .drafts_by_scope
                        .borrow()
                        .get(&cur_scope)
                        .cloned()
                        .unwrap_or_default();
                    self.composer_tv.buffer().set_text(&draft);
                    self.placeholder_lbl
                        .set_visible(draft.is_empty() && !self.in_preedit.get());
                }
                self.mode_slot.set_visible(false);
                self.chat_container.set_visible(true);
                self.refresh_header(ctrl);
                self.refresh_topics(ctrl);
                self.refresh_messages(ctrl, scope_changed || returned_to_chat);
                self.refresh_reply_banner(ctrl);
                self.refresh_attachments_bar(ctrl);
                self.refresh_composer(ctrl);
            }
            BotViewMode::Profile => {
                self.was_in_chat_mode.set(false);
                self.chat_container.set_visible(false);
                self.mode_slot.set_visible(true);
                clear_box(&self.mode_slot);
                self.mode_slot.append(&build_bot_profile_page(ctrl));
            }
            BotViewMode::CreateBot => {
                self.was_in_chat_mode.set(false);
                self.chat_container.set_visible(false);
                self.mode_slot.set_visible(true);
                clear_box(&self.mode_slot);
                self.mode_slot.append(&build_create_bot_page(ctrl));
            }
            BotViewMode::CreateGroup => {
                self.was_in_chat_mode.set(false);
                self.chat_container.set_visible(false);
                self.mode_slot.set_visible(true);
                clear_box(&self.mode_slot);
                self.mode_slot.append(&build_create_group_page(ctrl));
            }
        }
    }

    /// Fine-grained chrome refresh for Bot stage (header, topics, attachments, composer)
    /// without rebuilding the message history when in Chat mode.
    pub fn refresh_chrome(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        if ctrl.state.borrow().bot_view_mode != BotViewMode::Chat {
            self.refresh_full(ctrl);
            return;
        }
        self.refresh_header(ctrl);
        self.refresh_topics(ctrl);
        self.refresh_reply_banner(ctrl);
        self.refresh_attachments_bar(ctrl);
        self.refresh_composer(ctrl);
    }

    pub fn apply_stream_chunk(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        conv_id: &str,
        bubble_id: &str,
    ) {
        // Guard: ignore chunks for background bot conversations so they never rebuild foreground UI
        if ctrl.state.borrow().active_bot_conv_id.as_deref() != Some(conv_id) {
            return;
        }
        let near = self.is_near_bottom();
        let pal = ctrl.palette();
        let targets = self.live_stream_targets.borrow();
        if let Some(lt) = targets.get(&(conv_id.to_string(), bubble_id.to_string())) {
            let st = ctrl.state.borrow();
            if let Some(conv) = st.bot_conversations.iter().find(|c| c.id == conv_id) {
                if let Some(b) = st
                    .active_bot_bubbles(conv)
                    .iter()
                    .rev()
                    .find(|b| b.id == bubble_id)
                {
                    if bot_live_stream_fast_path_eligible(
                        &b.thinking_text,
                        lt.think_lbl.is_some(),
                        &b.process_steps,
                        lt.expected_steps_sig,
                    ) {
                        let mut any_mutated = false;
                        let display_txt = if !b.text.is_empty() {
                            b.text.as_str()
                        } else if !b.thinking_text.trim().is_empty() {
                            t("正在深度思考…", "Thinking…")
                        } else {
                            ""
                        };
                        if !display_txt.is_empty() {
                            let t_len = display_txt.len();
                            let t_edge = fast_str_edge_sig(display_txt);
                            if t_len != lt.last_text_len.get() || t_edge != lt.last_text_edge.get()
                            {
                                lt.body_ink.update_streaming_markdown(display_txt, &pal);
                                lt.last_text_len.set(t_len);
                                lt.last_text_edge.set(t_edge);
                                any_mutated = true;
                            }
                        }
                        // O(1) guard: prose-only chunks NEVER touch `think_lbl` redundantly!
                        if let Some(ref tl) = lt.think_lbl {
                            let trimmed_th = b.thinking_text.trim();
                            let th_len = trimmed_th.len();
                            let th_edge = fast_str_edge_sig(trimmed_th);
                            if th_len != lt.last_thinking_len.get()
                                || th_edge != lt.last_thinking_edge.get()
                            {
                                if let Some(ref t_ink) = lt.think_ink {
                                    t_ink.update_streaming_plain(trimmed_th);
                                } else {
                                    tl.set_text(trimmed_th);
                                }
                                tl.set_visible(!trimmed_th.is_empty());
                                lt.last_thinking_len.set(th_len);
                                lt.last_thinking_edge.set(th_edge);
                                any_mutated = true;
                            }
                        }
                        if any_mutated && !self.user_scrolled_up.get() {
                            self.follow_stream_anchored_soon();
                        }
                        return;
                    }
                }
            }
        }
        drop(targets);
        let _ = near;
        self.refresh_messages(ctrl, false);
    }

    pub fn refresh_header(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.header_slot);
        let bar = GtkBox::new(Orientation::Horizontal, 8);
        bar.add_css_class("milo-topbar");
        bar.set_hexpand(true);

        struct BotHeaderMeta {
            id: String,
            bot_id: String,
            kind: String,
            title: String,
            live_status_text: String,
            discussion_mode: String,
            member_bot_ids: Vec<String>,
        }

        let (conv_opt, bots, is_dark) = {
            let st = ctrl.state.borrow();
            let meta = st.active_bot_conv().map(|c| BotHeaderMeta {
                id: c.id.clone(),
                bot_id: c.bot_id.clone(),
                kind: c.kind.clone(),
                title: st.conversation_display_name(c),
                live_status_text: c.live_status_text.clone(),
                discussion_mode: c.discussion_mode.clone(),
                member_bot_ids: c.member_bot_ids.clone(),
            });
            (meta, st.bots.clone(), st.effective_dark())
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
            col.set_valign(Align::Center);
            let title = Label::new(Some(&localize_dynamic(&conv.title)));
            title.add_css_class("milo-title");
            title.set_xalign(0.0);
            title.set_ellipsize(gtk4::pango::EllipsizeMode::End);
            col.append(&title);
            if !conv.live_status_text.is_empty() {
                let st_lbl = Label::new(Some(&localize_dynamic(&conv.live_status_text)));
                st_lbl.add_css_class("milo-muted");
                st_lbl.set_xalign(0.0);
                st_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
                col.append(&st_lbl);
            }
            bar.append(&col);

            let browser_btn = Button::with_label(t("打开浏览器", "Open Browser"));
            browser_btn.add_css_class("milo-chip-btn");
            browser_btn.set_valign(Align::Center);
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
                dm_btn.set_valign(Align::Center);
                let c_dm = ctrl.clone();
                let cid_dm = conv.id.clone();
                let cur_mode = conv.discussion_mode.clone();
                dm_btn.connect_clicked(move |btn| {
                    let pop = Popover::new();
                    pop.connect_closed(|p| p.unparent());
                    let bx = GtkBox::new(Orientation::Vertical, 4);
                    for mode in ["MENTION_ONLY", "PARALLEL", "ROUNDTABLE", "BLIND_REVIEW"] {
                        let (l, d) = discussion_mode_label(mode);
                        let item = Button::with_label(&format!("{l} — {d}"));
                        item.add_css_class("milo-sidebar-row");
                        if cur_mode.eq_ignore_ascii_case(mode) {
                            item.add_css_class("active");
                        }
                        let c2 = c_dm.clone();
                        let cid2 = cid_dm.clone();
                        let p2 = pop.downgrade();
                        item.connect_clicked(move |_| {
                            if let Some(p) = p2.upgrade() {
                                p.popdown();
                            }
                            mutate_live_bot_conv(&c2, &cid2, |cv| {
                                cv.discussion_mode = mode.into();
                            });
                            c2.refresh_all();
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
                prof_btn.set_valign(Align::Center);
                let c_p = ctrl.clone();
                let bid = conv.bot_id.clone();
                prof_btn.connect_clicked(move |_| {
                    c_p.mark_active_visible_targets_read();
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
        struct TopicsMeta {
            id: String,
            kind: String,
            active_topic_id: Option<String>,
            active_side_chat_id: Option<String>,
            topics: Vec<(String, String, bool)>,
            side_chats: Vec<(String, String, bool)>,
        }
        let conv_opt = ctrl.state.borrow().active_bot_conv().map(|c| TopicsMeta {
            id: c.id.clone(),
            kind: c.kind.clone(),
            active_topic_id: c.active_topic_id.clone(),
            active_side_chat_id: c.active_side_chat_id.clone(),
            topics: c
                .topics
                .iter()
                .map(|tp| (tp.id.clone(), tp.title.clone(), tp.has_unread))
                .collect(),
            side_chats: c
                .side_chats
                .iter()
                .map(|sc| (sc.id.clone(), sc.title.clone(), sc.has_unread))
                .collect(),
        });
        let Some(conv) = conv_opt else {
            self.topics_scroll.set_visible(false);
            return;
        };
        let is_group = conv.kind.eq_ignore_ascii_case("GROUP");
        self.topics_scroll.set_visible(true);
        self.topics_slot.set_margin_start(14);
        self.topics_slot.set_margin_end(14);
        self.topics_slot.set_margin_top(6);

        let main_btn = Button::with_label(t("主频道", "Main"));
        main_btn.add_css_class("milo-chip-btn");
        if conv.active_topic_id.is_none() && conv.active_side_chat_id.is_none() {
            main_btn.add_css_class("active");
        }
        let c0 = ctrl.clone();
        let cid0 = conv.id.clone();
        main_btn.connect_clicked(move |_| {
            if let Some(snap) = mutate_live_bot_conv(&c0, &cid0, |cv| {
                cv.active_topic_id = None;
                cv.active_side_chat_id = None;
                cv.unread_count = 0;
                let latest = crate::state::latest_bot_conv_bubble_id(cv);
                if !latest.is_empty() {
                    cv.last_read_bubble_id = latest;
                }
            }) {
                c0.state
                    .borrow_mut()
                    .record_bot_read_watermark(&snap, None, None, false);
                c0.send_bot_conv_mark_read(BotMarkReadRequest {
                    conversation_id: cid0.clone(),
                    topic_id: None,
                    side_chat_id: None,
                    clear_all_scopes: false,
                });
                c0.withdraw_notification(&crate::state::AppState::build_notify_id(
                    "bot", &cid0, "", "",
                ));
                c0.refresh_all();
            }
        });
        self.topics_slot.append(&main_btn);

        for (tp_id, tp_title, tp_unread) in &conv.topics {
            let b = Button::new();
            b.add_css_class("milo-chip-btn");
            if conv.active_topic_id.as_deref() == Some(tp_id.as_str()) {
                b.add_css_class("active");
            }
            let tr = GtkBox::new(Orientation::Horizontal, 5);
            tr.append(&Label::new(Some(&format!("# {tp_title}"))));
            if *tp_unread && conv.active_topic_id.as_deref() != Some(tp_id.as_str()) {
                let dot = GtkBox::new(Orientation::Horizontal, 0);
                dot.add_css_class("milo-unread-dot");
                dot.set_valign(Align::Center);
                tr.append(&dot);
            }
            b.set_child(Some(&tr));
            let c1 = ctrl.clone();
            let cid1 = conv.id.clone();
            let tid = tp_id.clone();
            b.connect_clicked(move |_| {
                if let Some(snap) = mutate_live_bot_conv(&c1, &cid1, |cv| {
                    cv.active_topic_id = Some(tid.clone());
                    cv.active_side_chat_id = None;
                    cv.unread_count = 0;
                    if let Some(t) = cv.topics.iter_mut().find(|t| t.id == tid) {
                        t.has_unread = false;
                    }
                    let latest = crate::state::latest_bot_conv_bubble_id(cv);
                    if !latest.is_empty() {
                        cv.last_read_bubble_id = latest;
                    }
                }) {
                    c1.state
                        .borrow_mut()
                        .record_bot_read_watermark(&snap, Some(&tid), None, false);
                    c1.send_bot_conv_mark_read(BotMarkReadRequest {
                        conversation_id: cid1.clone(),
                        topic_id: Some(tid.clone()),
                        side_chat_id: None,
                        clear_all_scopes: false,
                    });
                    c1.withdraw_notification(&crate::state::AppState::build_notify_id(
                        "bot", &cid1, &tid, "",
                    ));
                    c1.refresh_all();
                }
            });
            self.topics_slot.append(&b);
        }

        for (sc_id, sc_title, sc_unread) in &conv.side_chats {
            let b = Button::new();
            b.add_css_class("milo-chip-btn");
            if conv.active_side_chat_id.as_deref() == Some(sc_id.as_str()) {
                b.add_css_class("active");
            }
            let sr = GtkBox::new(Orientation::Horizontal, 5);
            sr.append(&Label::new(Some(&format!(
                "{} · {sc_title}",
                t("旁聊", "Side Chat"),
            ))));
            if *sc_unread && conv.active_side_chat_id.as_deref() != Some(sc_id.as_str()) {
                let dot = GtkBox::new(Orientation::Horizontal, 0);
                dot.add_css_class("milo-unread-dot");
                dot.set_valign(Align::Center);
                sr.append(&dot);
            }
            b.set_child(Some(&sr));
            let c2 = ctrl.clone();
            let cid2 = conv.id.clone();
            let sid = sc_id.clone();
            b.connect_clicked(move |_| {
                if let Some(snap) = mutate_live_bot_conv(&c2, &cid2, |cv| {
                    cv.active_side_chat_id = Some(sid.clone());
                    cv.active_topic_id = None;
                    cv.unread_count = 0;
                    if let Some(s) = cv.side_chats.iter_mut().find(|s| s.id == sid) {
                        s.has_unread = false;
                    }
                    let latest = crate::state::latest_bot_conv_bubble_id(cv);
                    if !latest.is_empty() {
                        cv.last_read_bubble_id = latest;
                    }
                }) {
                    c2.state
                        .borrow_mut()
                        .record_bot_read_watermark(&snap, None, Some(&sid), false);
                    c2.send_bot_conv_mark_read(BotMarkReadRequest {
                        conversation_id: cid2.clone(),
                        topic_id: None,
                        side_chat_id: Some(sid.clone()),
                        clear_all_scopes: false,
                    });
                    c2.withdraw_notification(&crate::state::AppState::build_notify_id(
                        "bot", &cid2, "", &sid,
                    ));
                    c2.refresh_all();
                }
            });
            self.topics_slot.append(&b);
        }

        // "+ New Topic / Side Chat" chip
        let add_scope_btn = Button::with_label(if is_group {
            t("+ 新话题", "+ New Topic")
        } else {
            t("+ 新旁聊", "+ Side Chat")
        });
        add_scope_btn.add_css_class("milo-chip-btn");
        let c_ns = ctrl.clone();
        let cid_ns = conv.id.clone();
        add_scope_btn.connect_clicked(move |_| {
            open_new_bot_scope_dialog(&c_ns, &cid_ns, is_group);
        });
        self.topics_slot.append(&add_scope_btn);
    }

    pub fn refresh_messages(self: &Rc<Self>, ctrl: &Rc<AppController>, force_scroll: bool) {
        let was_near_bottom_before = self.is_near_bottom();
        let prev_scroll_y = self.scrolled.vadjustment().value();

        enum BotPatchPlan {
            NoConv,
            FullRebuild {
                meta: BotConvRenderMeta,
                total_len: usize,
                rows: Vec<(u64, bool, BotChatBubble)>,
            },
            Incremental {
                meta: BotConvRenderMeta,
                total_len: usize,
                truncate_to: Option<usize>,
                replacements: Vec<(usize, u64, bool, BotChatBubble)>,
                appends: Vec<(u64, bool, BotChatBubble)>,
            },
        }

        let (plan, bots, pal, expanded_steps, collapsed_live_steps) = {
            let st = ctrl.state.borrow();
            let pal = ctrl.palette();
            let font_scale = st.prefs.chat_font_scale;
            let bots = st.bots.clone();
            let plan = if let Some(conv) = st.active_bot_conv() {
                let bubbles = st.active_bot_bubbles(conv);
                let scope_key = bot_scope_key(conv);
                let is_running = conv.run_state.eq_ignore_ascii_case("RUNNING");
                let tk_fp = tickets_fingerprint(&conv.tickets);
                let meta = BotConvRenderMeta {
                    id: conv.id.clone(),
                    bot_id: conv.bot_id.clone(),
                    scope_key: scope_key.clone(),
                    is_running,
                    tickets_fp: tk_fp,
                    tickets: if tk_fp != self.last_tickets_fp.get() {
                        conv.tickets.clone()
                    } else {
                        Vec::new()
                    },
                };
                let scope_changed = *self.last_scroll_scope_key.borrow() != scope_key;
                let existing = self.rendered_rows.borrow();
                let can_patch = !scope_changed && !existing.is_empty() && !bubbles.is_empty();
                let last_idx = bubbles.len().saturating_sub(1);

                let new_meta: Vec<(u64, bool)> = bubbles
                    .iter()
                    .enumerate()
                    .map(|(idx, b)| {
                        let streaming = is_running
                            && !b.is_from_user
                            && (b.delivery_status.eq_ignore_ascii_case("REPLYING")
                                || (idx == last_idx && b.delivery_status.is_empty()));
                        let fp = bot_bubble_fingerprint(
                            &meta.id,
                            &meta.bot_id,
                            b,
                            &bots,
                            streaming,
                            &pal,
                            font_scale,
                        );
                        (fp, streaming)
                    })
                    .collect();

                if !can_patch {
                    let rows = bubbles
                        .iter()
                        .zip(new_meta)
                        .map(|(b, (fp, s))| (fp, s, b.clone()))
                        .collect();
                    BotPatchPlan::FullRebuild {
                        meta,
                        total_len: bubbles.len(),
                        rows,
                    }
                } else {
                    let old_len = existing.len();
                    let new_len = bubbles.len();
                    let prefix_ids_match = new_len >= old_len
                        && existing
                            .iter()
                            .zip(bubbles.iter())
                            .all(|(old, nb)| old.bubble_id == nb.id);

                    if prefix_ids_match {
                        let mut replacements = Vec::new();
                        for (idx, (old, (nb, &(fp, s)))) in existing
                            .iter()
                            .zip(bubbles.iter().zip(new_meta.iter()))
                            .enumerate()
                        {
                            if old.fingerprint != fp {
                                replacements.push((idx, fp, s, nb.clone()));
                            }
                        }
                        let mut appends = Vec::with_capacity(new_len - old_len);
                        for idx in old_len..new_len {
                            let (fp, s) = new_meta[idx];
                            appends.push((fp, s, bubbles[idx].clone()));
                        }
                        BotPatchPlan::Incremental {
                            meta,
                            total_len: new_len,
                            truncate_to: None,
                            replacements,
                            appends,
                        }
                    } else {
                        let mut prefix = 0usize;
                        while prefix < old_len
                            && prefix < new_len
                            && existing[prefix].bubble_id == bubbles[prefix].id
                            && existing[prefix].fingerprint == new_meta[prefix].0
                        {
                            prefix += 1;
                        }
                        let mut appends = Vec::with_capacity(new_len.saturating_sub(prefix));
                        for idx in prefix..new_len {
                            let (fp, s) = new_meta[idx];
                            appends.push((fp, s, bubbles[idx].clone()));
                        }
                        BotPatchPlan::Incremental {
                            meta,
                            total_len: new_len,
                            truncate_to: Some(prefix),
                            replacements: Vec::new(),
                            appends,
                        }
                    }
                }
            } else {
                BotPatchPlan::NoConv
            };
            (
                plan,
                bots,
                pal,
                st.expanded_steps.clone(),
                st.collapsed_live_steps.clone(),
            )
        };

        let update_tickets_slot = |tickets_fp: u64, tickets: &[BotTicketItem]| {
            if tickets_fp != self.last_tickets_fp.get() {
                self.last_tickets_fp.set(tickets_fp);
                clear_box(&self.tickets_slot);
                if !tickets.is_empty() {
                    let tk_box = GtkBox::new(Orientation::Vertical, 4);
                    tk_box.add_css_class("milo-card-flat");
                    for tk in tickets {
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
                    self.tickets_slot.append(&tk_box);
                    self.tickets_slot.set_visible(true);
                } else {
                    self.tickets_slot.set_visible(false);
                }
            }
        };

        match plan {
            BotPatchPlan::NoConv => {
                clear_box(&self.messages_box);
                clear_box(&self.tickets_slot);
                self.tickets_slot.set_visible(false);
                self.last_tickets_fp.set(0);
                self.rendered_rows.borrow_mut().clear();
                self.live_stream_targets.borrow_mut().clear();
                self.last_message_count.set(0);
                *self.last_scroll_scope_key.borrow_mut() = String::new();
                self.user_scrolled_up.set(false);
                self.disarm_bottom_pin_latch();
                let empty = GtkBox::new(Orientation::Vertical, 12);
                empty.set_halign(Align::Center);
                empty.set_valign(Align::Center);
                empty.set_vexpand(true);
                empty.append(&icon_widget(MiloIcon::Bot, 38, None, 1.7));
                let title_lbl = Label::new(Some(t("暂无助手对话", "No Bot Chats")));
                title_lbl.add_css_class("milo-title");
                empty.append(&title_lbl);
                let btns = GtkBox::new(Orientation::Horizontal, 8);
                btns.set_halign(Align::Center);
                let b1 = Button::with_label(t("新建助手", "New Bot"));
                b1.add_css_class("milo-primary-btn");
                let c1 = ctrl.clone();
                b1.connect_clicked(move |_| {
                    c1.mark_active_visible_targets_read();
                    c1.state.borrow_mut().bot_view_mode = BotViewMode::CreateBot;
                    c1.refresh_stage();
                });
                let b2 = Button::with_label(t("新建团队群", "New Team Group"));
                b2.add_css_class("milo-pill-btn");
                let c2 = ctrl.clone();
                b2.connect_clicked(move |_| {
                    c2.mark_active_visible_targets_read();
                    c2.state.borrow_mut().bot_view_mode = BotViewMode::CreateGroup;
                    c2.refresh_stage();
                });
                btns.append(&b1);
                btns.append(&b2);
                empty.append(&btns);
                self.messages_box.append(&empty);
            }
            BotPatchPlan::FullRebuild {
                meta,
                total_len,
                rows,
            } => {
                clear_box(&self.messages_box);
                self.rendered_rows.borrow_mut().clear();
                self.live_stream_targets.borrow_mut().clear();
                update_tickets_slot(meta.tickets_fp, &meta.tickets);

                let scope_changed = *self.last_scroll_scope_key.borrow() != meta.scope_key;
                let prev_count = self.last_message_count.get();
                *self.last_scroll_scope_key.borrow_mut() = meta.scope_key.clone();
                self.last_message_count.set(total_len);

                let near = should_scroll_to_bottom_on_refresh(
                    force_scroll,
                    scope_changed,
                    false,
                    prev_count,
                    total_len,
                    was_near_bottom_before,
                    self.user_scrolled_up.get(),
                );
                let now_ms = chrono::Utc::now().timestamp_millis();
                let mut slots = Vec::with_capacity(rows.len());
                for (fp, streaming, b) in &rows {
                    let row_w = self.build_bot_bubble_row(
                        ctrl,
                        &meta.id,
                        &meta.bot_id,
                        b,
                        &bots,
                        &pal,
                        *streaming,
                        now_ms,
                        &expanded_steps,
                        &collapsed_live_steps,
                    );
                    self.messages_box.append(&row_w);
                    slots.push(RenderedBotRow {
                        bubble_id: b.id.clone(),
                        is_from_user: b.is_from_user,
                        is_context_reset_marker: b.is_context_reset_marker,
                        fingerprint: *fp,
                        widget: row_w,
                    });
                }
                *self.rendered_rows.borrow_mut() = slots;

                if near {
                    self.scroll_to_bottom_soon();
                } else if prev_scroll_y > 0.5 {
                    let vw = Rc::downgrade(self);
                    glib::idle_add_local_once(move || {
                        if let Some(v) = vw.upgrade() {
                            let adj = v.scrolled.vadjustment();
                            let max_v = (adj.upper() - adj.page_size()).max(0.0);
                            v.programmatic_scroll.set(true);
                            adj.set_value(prev_scroll_y.min(max_v));
                            v.programmatic_scroll.set(false);
                        }
                    });
                }
            }
            BotPatchPlan::Incremental {
                meta,
                total_len,
                truncate_to,
                replacements,
                appends,
            } => {
                update_tickets_slot(meta.tickets_fp, &meta.tickets);
                let prev_count = self.last_message_count.get();
                self.last_message_count.set(total_len);
                if !meta.is_running {
                    self.live_stream_targets.borrow_mut().clear();
                }

                let now_ms = chrono::Utc::now().timestamp_millis();
                let mut dom_changed = false;

                if let Some(prefix) = truncate_to {
                    let mut slots = self.rendered_rows.borrow_mut();
                    while slots.len() > prefix {
                        if let Some(old) = slots.pop() {
                            self.live_stream_targets
                                .borrow_mut()
                                .remove(&(meta.id.clone(), old.bubble_id));
                            self.messages_box.remove(&old.widget);
                            dom_changed = true;
                        }
                    }
                    drop(slots);
                }

                for (idx, fp, streaming, b) in &replacements {
                    self.live_stream_targets
                        .borrow_mut()
                        .remove(&(meta.id.clone(), b.id.clone()));
                    let new_w = self.build_bot_bubble_row(
                        ctrl,
                        &meta.id,
                        &meta.bot_id,
                        b,
                        &bots,
                        &pal,
                        *streaming,
                        now_ms,
                        &expanded_steps,
                        &collapsed_live_steps,
                    );
                    let mut slots = self.rendered_rows.borrow_mut();
                    if let Some(slot) = slots.get_mut(*idx) {
                        self.messages_box
                            .insert_child_after(&new_w, Some(&slot.widget));
                        self.messages_box.remove(&slot.widget);
                        slot.is_from_user = b.is_from_user;
                        slot.is_context_reset_marker = b.is_context_reset_marker;
                        slot.fingerprint = *fp;
                        slot.widget = new_w;
                        dom_changed = true;
                    }
                }

                for (fp, streaming, b) in &appends {
                    let new_w = self.build_bot_bubble_row(
                        ctrl,
                        &meta.id,
                        &meta.bot_id,
                        b,
                        &bots,
                        &pal,
                        *streaming,
                        now_ms,
                        &expanded_steps,
                        &collapsed_live_steps,
                    );
                    self.messages_box.append(&new_w);
                    self.rendered_rows.borrow_mut().push(RenderedBotRow {
                        bubble_id: b.id.clone(),
                        is_from_user: b.is_from_user,
                        is_context_reset_marker: b.is_context_reset_marker,
                        fingerprint: *fp,
                        widget: new_w,
                    });
                    dom_changed = true;
                }

                let (last_is_user, is_fresh_empty_placeholder) = {
                    let st = ctrl.state.borrow();
                    st.active_bot_conv()
                        .and_then(|c| st.active_bot_bubbles(c).last())
                        .map(|b| {
                            let empty_placeholder = !b.is_from_user
                                && !b.is_context_reset_marker
                                && b.delivery_status.eq_ignore_ascii_case("REPLYING")
                                && b.text.is_empty()
                                && b.thinking_text.is_empty()
                                && b.process_steps.is_empty()
                                && b.approval_card.is_none()
                                && b.question_card.is_none()
                                && b.takeover_card.is_none()
                                && b.run_diff_card.is_none();
                            (b.is_from_user, empty_placeholder)
                        })
                        .unwrap_or((false, false))
                };
                let needs_full_pin = should_full_pin_to_bottom_on_incremental(
                    force_scroll,
                    prev_count,
                    total_len,
                    last_is_user,
                    is_fresh_empty_placeholder,
                    self.user_scrolled_up.get(),
                );
                if needs_full_pin {
                    self.scroll_to_bottom_soon();
                } else if dom_changed && !self.user_scrolled_up.get() {
                    self.follow_stream_anchored_soon();
                }
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn build_bot_bubble_row(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        conv_id: &str,
        conv_bot_id: &str,
        b: &BotChatBubble,
        bots: &[BotContact],
        pal: &crate::theme::MiloPalette,
        streaming: bool,
        now_ms: i64,
        expanded_steps: &std::collections::HashSet<String>,
        _collapsed_live_steps: &std::collections::HashSet<String>,
    ) -> GtkBox {
        if b.is_from_user {
            let outer = GtkBox::new(Orientation::Vertical, 3);
            outer.set_halign(Align::End);
            let bub = GtkBox::new(Orientation::Vertical, 6);
            bub.add_css_class("milo-user-bubble");
            if let Some(ref rq) = b.reply_quote {
                let qbox = GtkBox::new(Orientation::Vertical, 2);
                qbox.add_css_class("milo-md-quote");
                let qt = if rq.sender_name.trim().is_empty() {
                    rq.excerpt.clone()
                } else {
                    format!("{}：{}", localize_dynamic(&rq.sender_name), rq.excerpt)
                };
                let qlbl = Label::new(Some(&qt));
                qlbl.add_css_class("milo-secondary");
                qlbl.set_xalign(0.0);
                qlbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
                qlbl.set_max_width_chars(46);
                qbox.append(&qlbl);
                bub.append(&qbox);
            }
            if !b.attachments.is_empty() {
                bub.append(&build_message_attachments_widget(ctrl, &b.attachments, pal));
            }
            let clean_user_txt = strip_milo_ref_context(&b.text);
            if !clean_user_txt.is_empty() || b.attachments.is_empty() {
                let cl = ctrl.clone();
                let lbl = make_rich_label(
                    &inline_to_pango_for_surface(&clean_user_txt, pal, true),
                    Rc::new(move |u| cl.open_uri(u)),
                );
                lbl.add_css_class("milo-chat-body");
                lbl.set_max_width_chars(60);
                bub.append(&lbl);
            }
            outer.append(&bub);
            let foot = GtkBox::new(Orientation::Horizontal, 6);
            foot.set_halign(Align::End);
            let ts_txt = format_message_time(&b.timestamp, b.created_at_ms, &b.id, now_ms);
            if !ts_txt.is_empty() {
                let ts = Label::new(Some(&ts_txt));
                ts.add_css_class("milo-muted");
                foot.append(&ts);
            }
            let reply_u_btn = Button::new();
            reply_u_btn.add_css_class("milo-icon-btn");
            reply_u_btn.set_tooltip_text(Some(t("引用回复", "Quote & Reply")));
            reply_u_btn.set_child(Some(&icon_widget(MiloIcon::Reply, 13, None, 1.85)));
            let c_ru = ctrl.clone();
            let v_ru = self.clone();
            let bid_ru = b.id.clone();
            let exc_ru = bot_bubble_quote_excerpt(b, is_english());
            reply_u_btn.connect_clicked(move |_| {
                c_ru.state.borrow_mut().bot_reply_quote = Some(BotReplyQuote {
                    bubble_id: bid_ru.clone(),
                    sender_name: t("我", "Me").to_string(),
                    excerpt: exc_ru.clone(),
                });
                v_ru.refresh_reply_banner(&c_ru);
                v_ru.composer_tv.grab_focus();
            });
            foot.append(&reply_u_btn);
            outer.append(&foot);
            return outer;
        }

        let row = GtkBox::new(Orientation::Horizontal, 10);
        let speaker_id = b.speaker_bot_id.as_deref().unwrap_or(conv_bot_id);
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
        let ts_txt = format_message_time(&b.timestamp, b.created_at_ms, &b.id, now_ms);
        if !ts_txt.is_empty() {
            let ts = Label::new(Some(&ts_txt));
            ts.add_css_class("milo-muted");
            meta.append(&ts);
        }
        if !streaming {
            let reply_btn = Button::new();
            reply_btn.add_css_class("milo-icon-btn");
            reply_btn.set_tooltip_text(Some(t("引用回复", "Quote & Reply")));
            reply_btn.set_child(Some(&icon_widget(MiloIcon::Reply, 13, None, 1.85)));
            let c_rb = ctrl.clone();
            let v_rb = self.clone();
            let bid_rb = b.id.clone();
            let spk_rb = speaker_name.clone();
            let exc_rb = bot_bubble_quote_excerpt(b, is_english());
            reply_btn.connect_clicked(move |_| {
                c_rb.state.borrow_mut().bot_reply_quote = Some(BotReplyQuote {
                    bubble_id: bid_rb.clone(),
                    sender_name: spk_rb.clone(),
                    excerpt: exc_rb.clone(),
                });
                v_rb.refresh_reply_banner(&c_rb);
                v_rb.composer_tv.grab_focus();
            });
            meta.append(&reply_btn);
        }
        col.append(&meta);

        let bub = GtkBox::new(Orientation::Vertical, 8);
        bub.add_css_class("milo-bot-bubble");
        bub.set_halign(Align::Start);
        bub.set_margin_end(56);
        if let Some(ref rq) = b.reply_quote {
            let qbox = GtkBox::new(Orientation::Vertical, 2);
            qbox.add_css_class("milo-md-quote");
            let qt = if rq.sender_name.trim().is_empty() {
                rq.excerpt.clone()
            } else {
                format!("{}：{}", localize_dynamic(&rq.sender_name), rq.excerpt)
            };
            let qlbl = Label::new(Some(&qt));
            qlbl.add_css_class("milo-secondary");
            qlbl.set_xalign(0.0);
            qlbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
            qlbl.set_max_width_chars(52);
            qbox.append(&qlbl);
            bub.append(&qbox);
        }

        let mut live_think_lbl: Option<Label> = None;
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
            let step_key = format!("bot:{conv_id}:{}", b.id);
            // Always collapsed by default (including while running tools/thinking);
            // expand strictly on explicit user click.
            let is_open = expanded_steps.contains(&step_key);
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
            if is_live_steps || streaming {
                hdr_row.append(&make_live_dot());
            } else {
                hdr_row.append(&icon_widget(
                    if has_issue {
                        MiloIcon::CloseCircle
                    } else {
                        MiloIcon::Check
                    },
                    13,
                    None,
                    2.0,
                ));
            }
            let summary_lbl = Label::new(Some(&summary_title));
            summary_lbl.add_css_class(if has_issue {
                "milo-trace-title-error"
            } else {
                "milo-secondary"
            });
            summary_lbl.set_hexpand(true);
            summary_lbl.set_xalign(0.0);
            summary_lbl.set_valign(Align::Center);
            summary_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
            if (is_live_steps || streaming) && !has_issue {
                attach_shimmer_animation(&summary_lbl, pal.is_dark);
            }
            hdr_row.append(&summary_lbl);
            let meta_lbl_opt = if !meta_txt.is_empty() {
                let dl = Label::new(Some(&meta_txt));
                dl.add_css_class("milo-muted");
                dl.set_valign(Align::Center);
                dl.set_visible(!is_open || is_live_steps);
                hdr_row.append(&dl);
                Some(dl)
            } else {
                None
            };
            let chev_slot = GtkBox::new(Orientation::Horizontal, 0);
            chev_slot.set_valign(Align::Center);
            chev_slot.add_css_class("milo-trace-chevron");
            if is_open {
                chev_slot.add_css_class("milo-open");
            }
            chev_slot.append(&icon_widget(MiloIcon::ChevronDown, 12, None, 2.0));
            hdr_row.append(&chev_slot);
            hdr_btn.set_child(Some(&hdr_row));
            trace_wrap.append(&hdr_btn);

            // Smooth in-place Revealer (zero DOM rebuild, zero scroll jump)
            let revealer = Revealer::new();
            revealer.set_transition_type(RevealerTransitionType::SlideDown);
            revealer.set_transition_duration(240);
            revealer.set_reveal_child(is_open);

            let body_wrap = GtkBox::new(Orientation::Vertical, 0);
            let hdr_sep = GtkBox::new(Orientation::Horizontal, 0);
            hdr_sep.add_css_class("milo-trace-header-sep");
            body_wrap.append(&hdr_sep);

            let s_card = GtkBox::new(Orientation::Vertical, 6);
            s_card.add_css_class("milo-trace-body");
            if is_open {
                s_card.add_css_class("milo-open");
            }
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
                if streaming {
                    live_think_lbl = Some(th_lbl);
                }
            }
            if has_bot_thinking && !visible_bot_steps.is_empty() {
                let div = GtkBox::new(Orientation::Horizontal, 0);
                div.add_css_class("milo-trace-sep");
                s_card.append(&div);
            }
            for st in &visible_bot_steps {
                s_card.append(&build_semantic_process_step_row(st, streaming, is_live_steps));
            }
            if has_bot_thinking || !visible_bot_steps.is_empty() {
                s_card.append(&crate::ui::chat::build_full_execution_log_button(
                    ctrl,
                    &visible_bot_steps,
                    b.thinking_text.trim(),
                ));
            }
            body_wrap.append(&s_card);
            revealer.set_child(Some(&body_wrap));
            trace_wrap.append(&revealer);

            let c_st = ctrl.clone();
            let k_st = step_key.clone();
            let rev_st = revealer.clone();
            let chev_st = chev_slot.clone();
            let body_st = s_card.clone();
            let meta_st = meta_lbl_opt.clone();
            hdr_btn.connect_clicked(move |_| {
                let next_open = {
                    let mut st = c_st.state.borrow_mut();
                    st.collapsed_live_steps.remove(&k_st);
                    if !st.expanded_steps.remove(&k_st) {
                        st.expanded_steps.insert(k_st.clone());
                        true
                    } else {
                        false
                    }
                };
                rev_st.set_reveal_child(next_open);
                if next_open {
                    body_st.add_css_class("milo-open");
                    chev_st.add_css_class("milo-open");
                } else {
                    body_st.remove_css_class("milo-open");
                    chev_st.remove_css_class("milo-open");
                }
                if let Some(ref ml) = meta_st {
                    ml.set_visible(!next_open || is_live_steps);
                }
            });
            bub.append(&trace_wrap);
        }

        if streaming {
            let init_txt = if b.text.is_empty() {
                t("正在回复…", "Replying…")
            } else {
                &b.text
            };
            let lbl = Label::new(None);
            lbl.add_css_class("milo-chat-body");
            lbl.set_wrap(true);
            lbl.set_wrap_mode(gtk4::pango::WrapMode::WordChar);
            lbl.set_max_width_chars(64);
            lbl.set_xalign(0.0);
            lbl.set_selectable(true);
            let body_ink = StreamingInkLabelAnimator::new(lbl.clone());
            body_ink.update_streaming_markdown(init_txt, pal);
            bub.append(&lbl);
            let trimmed_th = b.thinking_text.trim();
            let think_ink = live_think_lbl.as_ref().map(|tl| {
                let anim = StreamingInkLabelAnimator::new(tl.clone());
                if !trimmed_th.is_empty() {
                    anim.update_streaming_plain(trimmed_th);
                }
                anim
            });
            self.live_stream_targets.borrow_mut().insert(
                (conv_id.to_string(), b.id.clone()),
                BotLiveStreamTarget {
                    body_ink,
                    think_lbl: live_think_lbl,
                    think_ink,
                    expected_steps_sig: process_steps_live_sig(&b.process_steps),
                    last_text_len: Cell::new(init_txt.len()),
                    last_text_edge: Cell::new(fast_str_edge_sig(init_txt)),
                    last_thinking_len: Cell::new(trimmed_th.len()),
                    last_thinking_edge: Cell::new(fast_str_edge_sig(trimmed_th)),
                },
            );
        } else if !b.text.is_empty() {
            let cl = ctrl.clone();
            let cc = ctrl.clone();
            bub.append(&render_markdown_box(
                &b.text,
                pal,
                Rc::new(move |u| cl.open_uri(u)),
                Rc::new(move |c| cc.copy_to_clipboard(c, t("已复制代码", "Code copied"))),
            ));
        }

        // Bot-generated / received images, videos, and files
        if !b.attachments.is_empty() {
            bub.append(&build_message_attachments_widget(ctrl, &b.attachments, pal));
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
                let yes = Button::with_label(t("允许", "Approve"));
                yes.add_css_class("milo-primary-btn");
                let c1 = ctrl.clone();
                let cid1 = conv_id.to_string();
                let bid1 = b.id.clone();
                let no_c1 = no.clone();
                let yes_c1 = yes.clone();
                no.connect_clicked(move |_| {
                    no_c1.set_sensitive(false);
                    yes_c1.set_sensitive(false);
                    c1.daemon.fire_rpc(
                        "bot.resolveApproval",
                        json!({ "conversationId": cid1, "bubbleId": bid1, "approve": false }),
                    );
                });
                let c2 = ctrl.clone();
                let cid2 = conv_id.to_string();
                let bid2 = b.id.clone();
                let no_c2 = no.clone();
                let yes_c2 = yes.clone();
                yes.connect_clicked(move |_| {
                    no_c2.set_sensitive(false);
                    yes_c2.set_sensitive(false);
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
            let opts = FlowBox::new();
            opts.set_selection_mode(gtk4::SelectionMode::None);
            opts.set_row_spacing(6);
            opts.set_column_spacing(6);
            opts.set_max_children_per_line(4);
            for opt in &q.options {
                let ob = Button::with_label(opt);
                ob.add_css_class("milo-pill-btn");
                ob.set_valign(Align::Center);
                if q.selected_option.as_deref() == Some(opt.as_str()) {
                    ob.add_css_class("active");
                }
                let cq = ctrl.clone();
                let cid_q = conv_id.to_string();
                let bid_q = b.id.clone();
                let opt_s = opt.clone();
                let spk_q = speaker_name.clone();
                let exc_q = bot_bubble_quote_excerpt(b, is_english());
                ob.connect_clicked(move |_| {
                    let native_ok = {
                        let st = cq.state.borrow();
                        is_milo_version_at_least(&st.host_info.version, 2, 35, 14)
                    };
                    if native_ok {
                        cq.daemon.fire_rpc(
                            "bot.answerQuestion",
                            json!({ "conversationId": cid_q, "bubbleId": bid_q, "option": opt_s }),
                        );
                    } else {
                        let is_conn = cq.daemon.is_connected();
                        let updated_conv = mutate_live_bot_conv(&cq, &cid_q, |cv| {
                            apply_legacy_question_selection(cv, &bid_q, &opt_s, is_conn);
                        });
                        let clean_opt = opt_s.trim();
                        if !clean_opt.is_empty() {
                            let lower = clean_opt.to_lowercase();
                            let is_neg = lower.contains("少推这类")
                                || lower.contains("少发这类")
                                || lower.contains("别推这类")
                                || lower.contains("不感兴趣")
                                || lower.contains("less like this");
                            let reply_txt = if is_neg {
                                format!("我选择：「{clean_opt}」。")
                            } else {
                                format!("我确认选择：「{clean_opt}」，请按此方案继续推进。")
                            };
                            let rq = BotReplyQuote {
                                bubble_id: bid_q.clone(),
                                sender_name: spk_q.clone(),
                                excerpt: exc_q.clone(),
                            };
                            let (wire_txt, topic_id, side_id, as_steer) = {
                                let st = cq.state.borrow();
                                if let Some(ref cv) = updated_conv {
                                    let wt = build_legacy_remote_ref_context_envelope(
                                        &reply_txt,
                                        cv,
                                        &st.bots,
                                        Some(&rq),
                                    );
                                    let busy = !cv.kind.eq_ignore_ascii_case("GROUP")
                                        && cv.run_state.eq_ignore_ascii_case("RUNNING");
                                    (
                                        wt,
                                        cv.active_topic_id.clone(),
                                        cv.active_side_chat_id.clone(),
                                        busy,
                                    )
                                } else {
                                    (reply_txt.clone(), None, None, false)
                                }
                            };
                            cq.daemon.fire_rpc(
                                "bot.send",
                                json!({
                                    "conversationId": cid_q,
                                    "text": wire_txt,
                                    "topicId": topic_id,
                                    "sideChatId": side_id,
                                    "asSteer": as_steer,
                                    "replyQuote": rq,
                                }),
                            );
                        }
                    }
                });
                opts.insert(&ob, -1);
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
                let cid_d = conv_id.to_string();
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
                    let cid_o = conv_id.to_string();
                    let bid_o = b.id.clone();
                    let sid_o = tk
                        .session_id
                        .clone()
                        .filter(|s| !s.trim().is_empty())
                        .unwrap_or_else(|| {
                            if conv_bot_id.is_empty() {
                                conv_id.to_string()
                            } else {
                                conv_bot_id.to_string()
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

                let done = Button::with_label(t("继续", "Continue"));
                if !is_browser {
                    done.add_css_class("milo-primary-btn");
                } else {
                    done.add_css_class("milo-chip-btn");
                }
                let ct = ctrl.clone();
                let cid_t = conv_id.to_string();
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
        row
    }

    pub fn refresh_reply_banner(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.reply_banner_slot);
        let rq_opt = ctrl.state.borrow().bot_reply_quote.clone();
        let Some(rq) = rq_opt else {
            self.reply_banner_slot.set_visible(false);
            return;
        };
        let sender = localize_dynamic(&rq.sender_name);
        let banner_txt = if is_english() {
            format!("Replying to {sender}: {}", rq.excerpt)
        } else {
            format!("回复 {sender}：{}", rq.excerpt)
        };
        let lbl = Label::new(Some(&banner_txt));
        lbl.add_css_class("milo-secondary");
        lbl.set_hexpand(true);
        lbl.set_xalign(0.0);
        lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        self.reply_banner_slot.append(&lbl);

        let close_btn = Button::new();
        close_btn.add_css_class("milo-icon-btn");
        close_btn.set_tooltip_text(Some(t("取消引用", "Cancel quote")));
        close_btn.set_child(Some(&icon_widget(MiloIcon::Close, 13, None, 1.85)));
        let c_cl = ctrl.clone();
        let v_cl = self.clone();
        close_btn.connect_clicked(move |_| {
            c_cl.state.borrow_mut().bot_reply_quote = None;
            v_cl.refresh_reply_banner(&c_cl);
        });
        self.reply_banner_slot.append(&close_btn);
        self.reply_banner_slot.set_visible(true);
    }

    pub fn refresh_attachments_bar(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let scope = ctrl
            .state
            .borrow()
            .active_bot_conv()
            .map(bot_scope_key)
            .unwrap_or_default();
        let atts = ctrl
            .state
            .borrow()
            .bot_staged_attachments
            .get(&scope)
            .cloned()
            .unwrap_or_default();
        populate_staged_attachments_slot(&self.attachments_slot, ctrl, true, &atts);
        self.attachments_scroll.set_visible(!atts.is_empty());
    }

    fn refresh_composer(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.composer_controls_slot);
        clear_box(&self.send_slot);

        struct BotComposerMeta {
            id: String,
            scope_key: String,
            kind: String,
            title: String,
            run_state: String,
            member_bot_ids: Vec<String>,
        }

        let (conv_opt, bots, pal) = {
            let st = ctrl.state.borrow();
            let meta = st.active_bot_conv().map(|c| BotComposerMeta {
                id: c.id.clone(),
                scope_key: bot_scope_key(c),
                kind: c.kind.clone(),
                title: st.conversation_display_name(c),
                run_state: c.run_state.clone(),
                member_bot_ids: c.member_bot_ids.clone(),
            });
            (meta, st.bots.clone(), ctrl.palette())
        };

        if let Some(conv) = conv_opt {
            if conv.kind.eq_ignore_ascii_case("GROUP") {
                self.placeholder_lbl.set_text(t(
                    "输入消息，@ 点名成员…",
                    "Message group, or @ to mention…",
                ));
            } else {
                let name = localize_dynamic(&conv.title);
                let ph = if is_english() {
                    format!("Message {name}…")
                } else {
                    format!("向 {name} 发消息…")
                };
                self.placeholder_lbl.set_text(&ph);
            }
            // Attach file button (+) for Bot conversations (scope-keyed)
            let attach_btn = Button::new();
            attach_btn.add_css_class("milo-icon-btn");
            attach_btn.set_valign(Align::Center);
            attach_btn.set_tooltip_text(Some(t(
                "添加图片、视频或文件附件",
                "Attach image, video, or file",
            )));
            attach_btn.set_child(Some(&icon_widget(MiloIcon::Plus, 16, None, 2.0)));
            let c_att = ctrl.clone();
            let scope_att = conv.scope_key.clone();
            attach_btn.connect_clicked(move |_| {
                open_multi_attachment_dialog(&c_att, true, scope_att.clone());
            });
            self.composer_controls_slot.append(&attach_btn);
            if conv.kind.eq_ignore_ascii_case("GROUP") {
                let mention_btn = Button::with_label(t("@ 队友", "@ Mention"));
                mention_btn.add_css_class("milo-chip-btn");
                mention_btn.set_valign(Align::Center);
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
                        let p2 = pop.downgrade();
                        item.connect_clicked(move |_| {
                            if let Some(p) = p2.upgrade() {
                                p.popdown();
                            }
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

            if can_stop_bot(&conv.run_state) {
                let stop_btn = Button::new();
                stop_btn.add_css_class("milo-stop-circle");
                stop_btn.set_valign(Align::Center);
                stop_btn.set_child(Some(&icon_widget(MiloIcon::Stop, 14, Some("#FFFFFF"), 2.0)));
                let c_st = ctrl.clone();
                let cid = conv.id.clone();
                stop_btn.connect_clicked(move |_| {
                    c_st.daemon
                        .fire_rpc("bot.stop", json!({ "conversationId": cid }));
                });
                self.send_slot.append(&stop_btn);
            }
        } else {
            self.placeholder_lbl.set_text(t("发消息…", "Message…"));
        }

        let send_btn = Button::new();
        send_btn.add_css_class("milo-send-circle");
        send_btn.set_valign(Align::Center);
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
        let scope_key = bot_scope_key(&conv);
        let staged_preview = ctrl
            .state
            .borrow()
            .bot_staged_attachments
            .get(&scope_key)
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
        if !ctrl.daemon.is_connected() {
            ctrl.show_toast(t(
                "未连接到电脑，未发送，已保留内容和附件，请重新连接",
                "Not connected to host; draft and attachments preserved — please reconnect",
            ));
            return;
        }
        let atts = ctrl
            .state
            .borrow_mut()
            .bot_staged_attachments
            .remove(&scope_key)
            .unwrap_or_default();
        let reply_quote = ctrl.state.borrow_mut().bot_reply_quote.take();
        buf.set_text("");
        self.drafts_by_scope.borrow_mut().remove(&scope_key);
        self.placeholder_lbl.set_visible(true);
        self.refresh_reply_banner(ctrl);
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
        let wire_text = {
            let st = ctrl.state.borrow();
            if is_milo_version_at_least(&st.host_info.version, 2, 35, 14) {
                text.clone()
            } else {
                build_legacy_remote_ref_context_envelope(
                    &text,
                    &conv,
                    &st.bots,
                    reply_quote.as_ref(),
                )
            }
        };
        let mut params = json!({
            "conversationId": conv.id,
            "text": wire_text,
            "topicId": conv.active_topic_id,
            "sideChatId": conv.active_side_chat_id,
            "attachments": atts,
        });
        if let Some(rq) = reply_quote {
            if let Ok(rq_val) = serde_json::to_value(rq) {
                params["replyQuote"] = rq_val;
            }
        }
        let rx = ctrl.daemon.call_rpc_future("bot.send", params, 20);
        let c_fail = ctrl.clone();
        let v_fail = self.clone();
        let scope_fail = scope_key.clone();
        let saved_text = text.clone();
        let saved_atts = atts.clone();
        glib::MainContext::default().spawn_local(async move {
            if !matches!(rx.await, Ok(Ok(_))) {
                {
                    let mut drafts = v_fail.drafts_by_scope.borrow_mut();
                    let existing = drafts.get(&scope_fail).map(|s| s.as_str()).unwrap_or("");
                    if existing.trim().is_empty() && !saved_text.trim().is_empty() {
                        drafts.insert(scope_fail.clone(), saved_text.clone());
                    }
                }
                if !saved_atts.is_empty() {
                    let mut st = c_fail.state.borrow_mut();
                    let entry = st.bot_staged_attachments.entry(scope_fail.clone()).or_default();
                    for att in &saved_atts {
                        if !entry.iter().any(|e| e.id == att.id) {
                            entry.push(att.clone());
                        }
                    }
                }
                let active_scope = c_fail
                    .state
                    .borrow()
                    .active_bot_conv()
                    .map(bot_scope_key);
                if active_scope.as_deref() == Some(scope_fail.as_str()) {
                    let b = v_fail.composer_tv.buffer();
                    let cur = b.text(&b.start_iter(), &b.end_iter(), false).to_string();
                    if cur.trim().is_empty() && !saved_text.trim().is_empty() {
                        b.set_text(&saved_text);
                        v_fail.placeholder_lbl.set_visible(false);
                    }
                    v_fail.refresh_attachments_bar(&c_fail);
                }
                c_fail.show_toast(t(
                    "发送失败，已保留内容和附件，请重连后重试",
                    "Send failed; draft and attachments preserved — reconnect and retry",
                ));
            }
        });
        if !conv.run_state.eq_ignore_ascii_case("RUNNING") {
            self.scroll_to_bottom_soon();
        }
    }

    fn is_near_bottom(&self) -> bool {
        let adj = self.scrolled.vadjustment();
        let upper = adj.upper();
        let page = adj.page_size();
        upper <= page + 20.0 || (upper - page - adj.value()) < 90.0
    }

    fn disarm_bottom_pin_latch(&self) {
        self.pin_latch_active.set(false);
        self.pin_latch_anchored.set(false);
    }

    fn apply_active_pin_latch_now(&self) {
        if self.pin_latch_anchored.get() {
            self.snap_anchored_turn_now();
        } else {
            self.snap_scroll_to_bottom_now();
        }
    }

    fn snap_scroll_to_bottom_now(&self) {
        let adj = self.scrolled.vadjustment();
        let target = (adj.upper() - adj.page_size()).max(0.0);
        self.programmatic_scroll.set(true);
        adj.set_value(target);
        self.programmatic_scroll.set(false);
    }

    fn snap_anchored_turn_now(&self) {
        let adj = self.scrolled.vadjustment();
        let max_v = (adj.upper() - adj.page_size()).max(0.0);
        let cur_v = adj.value();
        let dist = (max_v - cur_v).max(0.0);
        if dist <= 0.5 {
            return;
        }
        let viewport_h = adj.page_size().max(self.scrolled.height() as f64).max(1.0);
        let rows = self.rendered_rows.borrow();
        let descriptors: Vec<(bool, bool)> = rows
            .iter()
            .map(|r| (r.is_from_user, r.is_context_reset_marker))
            .collect();
        let anchor_top = select_turn_anchor_index(
            &descriptors,
            viewport_h,
            |idx| {
                rows.get(idx)
                    .and_then(|r| r.widget.compute_bounds(&self.scrolled))
                    .map(|rect| rect.height() as f64)
            },
            true,
        )
        .and_then(|idx| rows.get(idx))
        .and_then(|r| r.widget.compute_bounds(&self.scrolled))
        .map(|rect| rect.y() as f64);
        drop(rows);

        let delta = compute_anchored_stream_follow_delta(dist, anchor_top, 18.0);
        if delta > 0.5 {
            let target = (cur_v + delta).min(max_v);
            self.programmatic_scroll.set(true);
            adj.set_value(target);
            self.programmatic_scroll.set(false);
        }
    }

    pub fn scroll_to_bottom_for_entry(self: &Rc<Self>) {
        if self.last_message_count.get() > 0 {
            self.scroll_to_bottom_soon();
        }
    }

    fn schedule_pin_latch_expiry(self: &Rc<Self>, delay: Duration) {
        let vw_expire = Rc::downgrade(self);
        let pending_flag = self.scroll_expire_pending.clone();
        glib::timeout_add_local_once(delay, move || {
            let Some(v) = vw_expire.upgrade() else {
                pending_flag.set(false);
                return;
            };
            if !v.pin_latch_active.get() || v.user_scrolled_up.get() {
                v.pin_latch_active.set(false);
                v.pin_latch_anchored.set(false);
                pending_flag.set(false);
                return;
            }
            let now = Instant::now();
            let deadline = v.pin_latch_deadline.get();
            if now < deadline {
                v.schedule_pin_latch_expiry(deadline.saturating_duration_since(now));
                return;
            }
            v.apply_active_pin_latch_now();
            v.pin_latch_active.set(false);
            v.pin_latch_anchored.set(false);
            pending_flag.set(false);
        });
    }

    /// Coalesced turn-top anchored stream follow: advances smoothly only while headroom remains
    /// above the current turn's top anchor, and stops cleanly once it reaches the viewport top.
    fn follow_stream_anchored_soon(self: &Rc<Self>) {
        if self.user_scrolled_up.get() {
            return;
        }
        self.pin_latch_active.set(true);
        self.pin_latch_anchored.set(true);
        self.pin_latch_deadline
            .set(Instant::now() + Duration::from_millis(280));
        self.snap_anchored_turn_now();

        if !self.scroll_idle_pending.replace(true) {
            let vw_idle = Rc::downgrade(self);
            let idle_flag = self.scroll_idle_pending.clone();
            glib::idle_add_local_once(move || {
                idle_flag.set(false);
                if let Some(v) = vw_idle.upgrade() {
                    if v.pin_latch_active.get() && !v.user_scrolled_up.get() {
                        v.apply_active_pin_latch_now();
                    }
                }
            });
        }

        if !self.scroll_expire_pending.replace(true) {
            self.schedule_pin_latch_expiry(Duration::from_millis(280));
        }
    }

    /// Coalesced bottom scroll: at most ONE GLib idle callback and ONE 650ms expiry timer
    /// ever exist concurrently regardless of token chunk frequency.
    fn scroll_to_bottom_soon(self: &Rc<Self>) {
        // Cancel any active GTK4 kinetic deceleration so explicit scroll-to-bottom strictly outranks coasting inertia.
        self.scrolled.set_kinetic_scrolling(false);
        self.scrolled.set_kinetic_scrolling(true);
        self.user_scrolled_up.set(false);
        self.pin_latch_active.set(true);
        self.pin_latch_anchored.set(false);
        self.pin_latch_deadline
            .set(Instant::now() + Duration::from_millis(650));
        self.snap_scroll_to_bottom_now();

        if !self.scroll_idle_pending.replace(true) {
            let vw_idle = Rc::downgrade(self);
            let idle_flag = self.scroll_idle_pending.clone();
            glib::idle_add_local_once(move || {
                idle_flag.set(false);
                if let Some(v) = vw_idle.upgrade() {
                    if v.pin_latch_active.get() && !v.user_scrolled_up.get() {
                        v.apply_active_pin_latch_now();
                    }
                }
            });
        }

        if !self.scroll_expire_pending.replace(true) {
            self.schedule_pin_latch_expiry(Duration::from_millis(650));
        }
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
    back.set_valign(Align::Center);
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.return_to_bot_chat();
    });
    bar.append(&back);
    let title_lbl = Label::new(Some(&format!(
        "{} · {}",
        localize_dynamic(&bot.name),
        t("助手档案", "Bot Profile")
    )));
    title_lbl.add_css_class("milo-title");
    title_lbl.set_valign(Align::Center);
    title_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    bar.append(&title_lbl);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 14);
    body.set_margin_top(20);
    body.set_margin_bottom(24);
    body.set_hexpand(true);

    let head = GtkBox::new(Orientation::Horizontal, 16);
    head.add_css_class("milo-card");
    head.append(&bot_avatar_widget(&bot.avatar_style, &bot.avatar_color, 64, is_dark));
    let info = GtkBox::new(Orientation::Vertical, 4);
    info.set_hexpand(true);
    let nm_row = GtkBox::new(Orientation::Horizontal, 8);
    nm_row.set_valign(Align::Center);
    let nm = Label::new(Some(&localize_dynamic(&bot.name)));
    nm.add_css_class("milo-title-lg");
    nm.set_xalign(0.0);
    nm_row.append(&nm);
    if bot.role_kind.eq_ignore_ascii_case("DISPATCHER") {
        let role_badge = Label::new(Some(t("总控", "Hub")));
        role_badge.add_css_class("milo-pill-btn");
        role_badge.add_css_class("active");
        nm_row.append(&role_badge);
    }
    let meta = Label::new(Some(&format!(
        "{} · {} · {} · {}",
        localize_dynamic(&bot.role_tag),
        bot.provider_name,
        bot.model,
        permission_label(&bot.permission).0
    )));
    meta.add_css_class("milo-secondary");
    meta.set_xalign(0.0);
    info.append(&nm_row);
    info.append(&meta);
    head.append(&info);
    body.append(&head);

    let soul_lbl = Label::new(Some(t("人设", "Persona")));
    soul_lbl.add_css_class("milo-title");
    soul_lbl.set_xalign(0.0);
    body.append(&soul_lbl);

    let soul_tv = TextView::new();
    soul_tv.add_css_class("milo-textarea");
    soul_tv.set_wrap_mode(WrapMode::WordChar);
    soul_tv.buffer().set_text(&bot.soul_prompt);
    let soul_sc = ScrolledWindow::new();
    soul_sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    soul_sc.set_min_content_height(110);
    soul_sc.set_max_content_height(240);
    soul_sc.set_propagate_natural_height(true);
    soul_sc.set_child(Some(&soul_tv));
    body.append(&soul_sc);

    let mem_lbl = Label::new(Some(t("长期记忆", "Long-Term Memory")));
    mem_lbl.add_css_class("milo-title");
    mem_lbl.set_xalign(0.0);
    body.append(&mem_lbl);

    let mem_tv = TextView::new();
    mem_tv.add_css_class("milo-textarea");
    mem_tv.set_wrap_mode(WrapMode::WordChar);
    mem_tv.buffer().set_text(&bot.memory_markdown);
    let mem_sc = ScrolledWindow::new();
    mem_sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    mem_sc.set_min_content_height(130);
    mem_sc.set_max_content_height(260);
    mem_sc.set_propagate_natural_height(true);
    mem_sc.set_child(Some(&mem_tv));
    body.append(&mem_sc);

    // Proactive Messages Card (Clean Master Switch + Stepper + 2-way Scope + Quiet Popover + Focus + Collapsed Advanced)
    let proactive_card = GtkBox::new(Orientation::Vertical, 10);
    proactive_card.add_css_class("milo-card");
    let effective_mode = if !bot.proactive_mode.trim().is_empty() {
        bot.proactive_mode.trim().to_uppercase()
    } else if bot.role_kind.eq_ignore_ascii_case("DISPATCHER") || bot.id == "bot_chief" {
        "SMART".to_string()
    } else {
        "OFF".to_string()
    };
    let is_proactive_on = effective_mode != "OFF";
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
    let today_sent = proactive_effective_today_sent(bot.proactive_today_sent, bot.proactive_last_sent_at_ms);
    let gap_hint = proactive_estimated_gap_label(effective_limit, &effective_quiet, is_english());

    // 1. Master Header Row: Title + Live Status + Preview + Switch
    let pr_head = GtkBox::new(Orientation::Horizontal, 8);
    pr_head.set_valign(Align::Center);
    let pr_title_col = GtkBox::new(Orientation::Vertical, 2);
    pr_title_col.set_hexpand(true);
    let pr_title = Label::new(Some(t("主动消息", "Proactive Messages")));
    pr_title.add_css_class("milo-title");
    pr_title.set_xalign(0.0);
    pr_title_col.append(&pr_title);

    let muted_primary_conv_id = ctrl
        .state
        .borrow()
        .bot_conversations
        .iter()
        .find(|c| c.bot_id == bot.id && !c.kind.eq_ignore_ascii_case("GROUP") && c.is_muted)
        .map(|c| c.id.clone());
    let is_primary_conv_muted = muted_primary_conv_id.is_some();
    let status_sub_text = if !is_proactive_on {
        t("已关闭", "Off").to_string()
    } else {
        let mut parts = vec![
            if is_english() {
                format!("Today {today_sent}/{effective_limit}")
            } else {
                format!("今日 {today_sent}/{effective_limit} 次")
            },
            gap_hint,
        ];
        let trimmed_status = bot.proactive_last_status.trim();
        if !trimmed_status.is_empty() && trimmed_status != "跳过：会话已静音" {
            parts.push(localize_dynamic(trimmed_status));
        }
        if is_primary_conv_muted && !trimmed_status.contains("免打扰静默") {
            parts.push(t("免打扰静默送达", "Quiet in-chat delivery").to_string());
        }
        parts.join(" · ")
    };
    let pr_sub = Label::new(Some(&status_sub_text));
    pr_sub.add_css_class("milo-muted");
    pr_sub.set_xalign(0.0);
    pr_sub.set_wrap(true);
    pr_sub.set_lines(2);
    pr_sub.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    pr_title_col.append(&pr_sub);
    pr_head.append(&pr_title_col);

    if is_proactive_on {
        let preview_btn = Button::with_label(t("试发一条", "Preview"));
        preview_btn.add_css_class("milo-chip-btn");
        preview_btn.set_valign(Align::Center);
        let c_p = ctrl.clone();
        let bid_p = bot.id.clone();
        preview_btn.connect_clicked(move |_| {
            c_p.daemon.fire_rpc(
                "bot.proactive.trigger",
                json!({ "botId": bid_p, "force": true }),
            );
            c_p.show_toast(t(
                "正在生成试发消息，稍后推送到对话",
                "Generating preview message…",
            ));
        });
        pr_head.append(&preview_btn);
    }

    let pr_sw = Switch::new();
    pr_sw.set_active(is_proactive_on);
    pr_sw.set_valign(Align::Center);
    {
        let c_m = ctrl.clone();
        let bot_m = bot.clone();
        let eq = effective_quiet.clone();
        pr_sw.connect_state_set(move |_, active| {
            let mut next = c_m
                .state
                .borrow()
                .bot_by_id(&bot_m.id)
                .cloned()
                .unwrap_or_else(|| bot_m.clone());
            next.proactive_mode = if active { "SMART".into() } else { "OFF".into() };
            if next.proactive_daily_limit <= 0 {
                next.proactive_daily_limit = effective_limit;
            }
            if next.proactive_quiet_hours.trim().is_empty() {
                next.proactive_quiet_hours = eq.clone();
            }
            clear_stale_proactive_status_if_enabled(&mut next);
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
            glib::Propagation::Proceed
        });
    }
    pr_head.append(&pr_sw);
    proactive_card.append(&pr_head);

    if is_proactive_on {
        if let Some(muted_cid) = muted_primary_conv_id.clone() {
            let mute_warn = GtkBox::new(Orientation::Horizontal, 8);
            mute_warn.add_css_class("milo-approval-card");
            mute_warn.set_valign(Align::Center);
            mute_warn.append(&icon_widget(MiloIcon::BellOff, 14, None, 1.8));
            let warn_lbl = Label::new(Some(t(
                "当前对话已开启免打扰，主动消息不会弹通知或红点",
                "Chat is muted — proactive messages won't trigger alerts or badges",
            )));
            warn_lbl.set_hexpand(true);
            warn_lbl.set_xalign(0.0);
            warn_lbl.set_wrap(true);
            mute_warn.append(&warn_lbl);
            let unmute_btn = Button::with_label(t("恢复提醒", "Unmute"));
            unmute_btn.add_css_class("milo-chip-btn");
            unmute_btn.set_valign(Align::Center);
            let c_u = ctrl.clone();
            unmute_btn.connect_clicked(move |_| {
                let next = {
                    let mut st = c_u.state.borrow_mut();
                    if let Some(cv) = st.bot_conversations.iter_mut().find(|x| x.id == muted_cid) {
                        cv.is_muted = false;
                        Some(cv.clone())
                    } else {
                        None
                    }
                };
                if let Some(cv) = next {
                    if let Ok(v) = serde_json::to_value(&cv) {
                        c_u.daemon.fire_rpc("botConv.upsert", v);
                    }
                    c_u.show_toast(t("已恢复消息提醒", "Notifications restored"));
                    c_u.refresh_sidebar();
                    c_u.refresh_stage();
                }
            });
            mute_warn.append(&unmute_btn);
            proactive_card.append(&mute_warn);
        }

        // 2a. Daily Limit Row (compact stepper only)
        let lim_row = GtkBox::new(Orientation::Horizontal, 6);
        lim_row.set_valign(Align::Center);
        let lim_lbl = Label::new(Some(t("每日次数", "Daily Limit")));
        lim_lbl.add_css_class("milo-secondary");
        lim_lbl.set_hexpand(true);
        lim_lbl.set_xalign(0.0);
        lim_row.append(&lim_lbl);

        let minus_btn = Button::with_label("−");
        minus_btn.add_css_class("milo-chip-btn");
        minus_btn.set_valign(Align::Center);
        minus_btn.set_sensitive(effective_limit > 1);
        let cur_lim_text = if is_english() {
            format!("{effective_limit}/day")
        } else {
            format!("{effective_limit} 次/天")
        };
        let cur_lim_lbl = Label::new(Some(&cur_lim_text));
        cur_lim_lbl.add_css_class("milo-title");
        cur_lim_lbl.set_valign(Align::Center);
        let plus_btn = Button::with_label("+");
        plus_btn.add_css_class("milo-chip-btn");
        plus_btn.set_valign(Align::Center);
        plus_btn.set_sensitive(effective_limit < 12);
        for (btn, delta) in [(minus_btn.clone(), -1i32), (plus_btn.clone(), 1i32)] {
            let c_l = ctrl.clone();
            let bot_l = bot.clone();
            let em = effective_mode.clone();
            let eq = effective_quiet.clone();
            btn.connect_clicked(move |_| {
                let mut next = c_l
                    .state
                    .borrow()
                    .bot_by_id(&bot_l.id)
                    .cloned()
                    .unwrap_or_else(|| bot_l.clone());
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = (effective_limit + delta).clamp(1, 12);
                next.proactive_quiet_hours = eq.clone();
                clear_stale_proactive_status_if_enabled(&mut next);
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

        // 2b. Content Scope Row (2-way toggle: Smart vs Important)
        let scope_row = GtkBox::new(Orientation::Horizontal, 6);
        scope_row.set_valign(Align::Center);
        let scope_lbl = Label::new(Some(t("内容范围", "Content")));
        scope_lbl.add_css_class("milo-secondary");
        scope_lbl.set_hexpand(true);
        scope_lbl.set_xalign(0.0);
        scope_row.append(&scope_lbl);
        for (val, lbl_zh, lbl_en) in [
            ("SMART", "智能推荐", "Smart"),
            ("IMPORTANT_ONLY", "仅重要", "Important"),
        ] {
            let btn = Button::with_label(t(lbl_zh, lbl_en));
            btn.add_css_class("milo-pill-btn");
            btn.set_valign(Align::Center);
            if effective_mode == val {
                btn.add_css_class("active");
            }
            let c_m = ctrl.clone();
            let bot_m = bot.clone();
            let eq = effective_quiet.clone();
            let next_mode = val.to_string();
            btn.connect_clicked(move |_| {
                let mut next = c_m
                    .state
                    .borrow()
                    .bot_by_id(&bot_m.id)
                    .cloned()
                    .unwrap_or_else(|| bot_m.clone());
                next.proactive_mode = next_mode.clone();
                next.proactive_daily_limit = effective_limit;
                next.proactive_quiet_hours = eq.clone();
                clear_stale_proactive_status_if_enabled(&mut next);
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
            scope_row.append(&btn);
        }
        proactive_card.append(&scope_row);

        // 2c. Quiet Hours Row (single compact popover pill)
        let quiet_row = GtkBox::new(Orientation::Horizontal, 8);
        quiet_row.set_valign(Align::Center);
        let q_lbl = Label::new(Some(t("免打扰", "Quiet Hours")));
        q_lbl.add_css_class("milo-secondary");
        q_lbl.set_hexpand(true);
        q_lbl.set_xalign(0.0);
        quiet_row.append(&q_lbl);

        let quiet_display = if effective_quiet.eq_ignore_ascii_case("OFF") {
            t("关闭", "Off").to_string()
        } else {
            effective_quiet.replace('-', "–")
        };
        let q_btn = Button::new();
        q_btn.add_css_class("milo-chip-btn");
        let q_btn_row = GtkBox::new(Orientation::Horizontal, 6);
        q_btn_row.append(&Label::new(Some(&quiet_display)));
        q_btn_row.append(&icon_widget(MiloIcon::ChevronDown, 12, None, 1.8));
        q_btn.set_child(Some(&q_btn_row));

        {
            let c_qo = ctrl.clone();
            let bid_qo = bot.id.clone();
            let em_qo = effective_mode.clone();
            let eq_qo = effective_quiet.clone();
            q_btn.connect_clicked(move |btn| {
                let q_pop = Popover::new();
                q_pop.connect_closed(|p| p.unparent());
                let q_pop_box = GtkBox::new(Orientation::Vertical, 4);
                q_pop_box.set_width_request(180);
                for (val, lbl_zh, lbl_en) in [
                    ("22:30-08:30", "22:30–08:30", "22:30–08:30"),
                    ("23:00-08:00", "23:00–08:00", "23:00–08:00"),
                    ("00:00-07:00", "00:00–07:00", "00:00–07:00"),
                    ("OFF", "关闭", "Off"),
                ] {
                    let item = Button::with_label(t(lbl_zh, lbl_en));
                    item.add_css_class("milo-sidebar-row");
                    if eq_qo.eq_ignore_ascii_case(val) {
                        item.add_css_class("active");
                    }
                    let c_q = c_qo.clone();
                    let bid_q = bid_qo.clone();
                    let em = em_qo.clone();
                    let qv = val.to_string();
                    let qp_w = q_pop.downgrade();
                    item.connect_clicked(move |_| {
                        if let Some(p) = qp_w.upgrade() {
                            p.popdown();
                        }
                        mutate_live_bot(&c_q, &bid_q, |next| {
                            next.proactive_mode = em.clone();
                            next.proactive_daily_limit = effective_limit;
                            next.proactive_quiet_hours = qv.clone();
                            clear_stale_proactive_status_if_enabled(next);
                        });
                        c_q.refresh_stage();
                    });
                    q_pop_box.append(&item);
                }
                q_pop.set_child(Some(&q_pop_box));
                q_pop.set_parent(btn);
                q_pop.popup();
            });
        }
        quiet_row.append(&q_btn);
        proactive_card.append(&quiet_row);

        // 2d. Optional Focus Topics input
        let focus_row = GtkBox::new(Orientation::Horizontal, 6);
        focus_row.set_valign(Align::Center);
        let focus_entry = Entry::new();
        focus_entry.add_css_class("milo-entry");
        focus_entry.set_hexpand(true);
        focus_entry.set_text(&bot.proactive_focus);
        focus_entry.set_placeholder_text(Some(t(
            "关注方向（选填）",
            "Focus topics (optional)",
        )));
        let focus_save_btn = Button::with_label(t("保存", "Save"));
        focus_save_btn.add_css_class("milo-chip-btn");
        {
            let c_fc = ctrl.clone();
            let bot_fc = bot.clone();
            let fe = focus_entry.clone();
            let save_focus = Rc::new(move || {
                let txt = fe.text().trim().to_string();
                let mut next = c_fc
                    .state
                    .borrow()
                    .bot_by_id(&bot_fc.id)
                    .cloned()
                    .unwrap_or_else(|| bot_fc.clone());
                next.proactive_focus = txt;
                clear_stale_proactive_status_if_enabled(&mut next);
                if let Ok(v) = serde_json::to_value(&next) {
                    c_fc.daemon.fire_rpc("bot.upsert", v);
                }
                {
                    let mut st = c_fc.state.borrow_mut();
                    if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                        *b = next;
                    }
                }
                c_fc.show_toast(t("已保存关注方向", "Saved focus topics"));
            });
            let sf1 = save_focus.clone();
            focus_save_btn.connect_clicked(move |_| sf1());
            let sf2 = save_focus.clone();
            focus_entry.connect_activate(move |_| sf2());
        }
        focus_row.append(&focus_entry);
        focus_row.append(&focus_save_btn);
        proactive_card.append(&focus_row);
    }

    // 3. Collapsed Advanced Disclosure (Scout Model Popover + Scheduled Report)
    let scout_summary = if bot.proactive_scout_model.trim().is_empty() {
        t("自动轻量", "Auto Fast").to_string()
    } else {
        bot.proactive_scout_model.clone()
    };
    let cron_summary = bot
        .cron_label
        .as_deref()
        .map(|raw| format_cron_label_for_display(raw, is_english()))
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| t("定时关", "Schedule off").to_string());
    let adv_toggle_label = if is_proactive_on {
        format!(
            "{} · {} · {}",
            t("高级选项", "Advanced"),
            scout_summary,
            cron_summary
        )
    } else {
        format!("{} · {}", t("高级选项", "Advanced"), cron_summary)
    };
    let adv_btn = Button::new();
    adv_btn.add_css_class("milo-sidebar-row");
    let adv_btn_row = GtkBox::new(Orientation::Horizontal, 6);
    let adv_btn_lbl = Label::new(Some(&adv_toggle_label));
    adv_btn_lbl.add_css_class("milo-muted");
    adv_btn_lbl.set_hexpand(true);
    adv_btn_lbl.set_xalign(0.0);
    adv_btn_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
    adv_btn_row.append(&adv_btn_lbl);
    let adv_chev_slot = GtkBox::new(Orientation::Horizontal, 0);
    adv_chev_slot.set_valign(Align::Center);
    adv_chev_slot.append(&icon_widget(MiloIcon::ChevronRight, 12, None, 1.8));
    adv_btn_row.append(&adv_chev_slot);
    adv_btn.set_child(Some(&adv_btn_row));
    proactive_card.append(&adv_btn);

    let adv_box = GtkBox::new(Orientation::Vertical, 8);
    let adv_revealer = Revealer::new();
    adv_revealer.set_transition_type(RevealerTransitionType::SlideDown);
    adv_revealer.set_transition_duration(180);
    adv_revealer.set_reveal_child(false);
    adv_revealer.set_child(Some(&adv_box));
    {
        let ar = adv_revealer.clone();
        let cs = adv_chev_slot.clone();
        adv_btn.connect_clicked(move |_| {
            let next_open = !ar.reveals_child();
            ar.set_reveal_child(next_open);
            clear_box(&cs);
            cs.append(&icon_widget(
                if next_open {
                    MiloIcon::ChevronDown
                } else {
                    MiloIcon::ChevronRight
                },
                12,
                None,
                1.8,
            ));
        });
    }

    if is_proactive_on {
        // Scout Model Picker Popover inside collapsed Advanced box
        let scout_row = GtkBox::new(Orientation::Horizontal, 8);
        scout_row.set_valign(Align::Center);
        let scout_lbl = Label::new(Some(t("后台侦察模型", "Scout Model")));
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
        let scout_perm_short = permission_label(&effective_scout_perm).0;
        let scout_base_label = if is_auto_scout {
            t("自动轻量", "Auto Fast").to_string()
        } else {
            bot.proactive_scout_model.clone()
        };
        let scout_opt_btn = if is_auto_scout {
            None
        } else {
            find_model_option(&catalog, &resolved_scout_prov, &bot.proactive_scout_model)
        };
        let show_scout_eff = is_auto_scout
            || scout_opt_btn
                .map(|o| !o.supported_efforts.is_empty())
                .unwrap_or(!effective_scout_effort.eq_ignore_ascii_case("NONE"));
        let scout_btn_text = if show_scout_eff {
            format!(
                "{} · {} · {} · {}",
                scout_base_label,
                t("思考", "Thinking"),
                effort_label(&effective_scout_effort),
                scout_perm_short
            )
        } else {
            format!("{} · {}", scout_base_label, scout_perm_short)
        };
        let scout_btn_lbl = Label::new(Some(&scout_btn_text));
        scout_btn_row.append(&scout_btn_lbl);
        if effective_scout_fast {
            let pal_sc = ctrl.palette();
            scout_btn_row.append(&icon_widget(MiloIcon::Zap, 12, Some(&pal_sc.warning), 2.0));
        }
        scout_btn_row.append(&icon_widget(MiloIcon::ChevronDown, 12, None, 1.8));
        scout_btn.set_child(Some(&scout_btn_row));

        // Build scout popover lazily on click & break Rc self-cycle on close (zero widget leak, live bot mutation)
        {
            let c_sp = ctrl.clone();
            let bid_sp = bot.id.clone();
            let em_sp = effective_mode.clone();
            let eq_sp = effective_quiet.clone();
            scout_btn.connect_clicked(move |btn| {
                let pop = build_scout_model_popover(&c_sp, &bid_sp, &em_sp, effective_limit, &eq_sp);
                pop.set_parent(btn);
                pop.popup();
            });
        }
        scout_row.append(&scout_btn);
        adv_box.append(&scout_row);
    }

    let cron_enabled = bot
        .cron_label
        .as_deref()
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);
    let cron_row = GtkBox::new(Orientation::Horizontal, 8);
    cron_row.set_valign(Align::Center);
    let cron_lbl = Label::new(Some(t("固定定时汇报", "Scheduled Reports")));
    cron_lbl.add_css_class("milo-secondary");
    cron_lbl.set_hexpand(true);
    cron_lbl.set_xalign(0.0);
    cron_row.append(&cron_lbl);
    if let Some(raw_cron) = bot.cron_label.as_deref().filter(|s| !s.trim().is_empty()) {
        let formatted_cron = format_cron_label_for_display(raw_cron, is_english());
        if !formatted_cron.is_empty() {
            let cron_val = Label::new(Some(&formatted_cron));
            cron_val.add_css_class("milo-muted");
            cron_val.set_valign(Align::Center);
            cron_row.append(&cron_val);
        }
    }
    let cron_sw = Switch::new();
    cron_sw.set_active(cron_enabled);
    cron_sw.set_valign(Align::Center);
    {
        let c_cr = ctrl.clone();
        let bot_cr = bot.clone();
        cron_sw.connect_state_set(move |_, active| {
            let mut next = c_cr
                .state
                .borrow()
                .bot_by_id(&bot_cr.id)
                .cloned()
                .unwrap_or_else(|| bot_cr.clone());
            next.cron_label = if active {
                Some("每天 18:00 日终总结".into())
            } else {
                None
            };
            if let Ok(v) = serde_json::to_value(&next) {
                c_cr.daemon.fire_rpc("bot.upsert", v);
            }
            {
                let mut st = c_cr.state.borrow_mut();
                if let Some(b) = st.bots.iter_mut().find(|b| b.id == next.id) {
                    *b = next;
                }
            }
            c_cr.refresh_stage();
            glib::Propagation::Proceed
        });
    }
    cron_row.append(&cron_sw);
    adv_box.append(&cron_row);

    proactive_card.append(&adv_revealer);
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
            st.bot_conversations.insert(0, conv);
            st.active_bot_conv_id = Some(cid);
            st.bot_view_mode = BotViewMode::Chat;
        }
        c_ch.refresh_all();
    });

    actions.append(&save_btn);
    actions.append(&chat_btn);

    if bot.id != "bot_chief" && !bot.role_kind.eq_ignore_ascii_case("DISPATCHER") {
        let sp_del = GtkBox::new(Orientation::Horizontal, 0);
        sp_del.set_hexpand(true);
        actions.append(&sp_del);
        let del_bot_btn = Button::with_label(t("删除助手…", "Delete Bot…"));
        del_bot_btn.add_css_class("milo-danger-btn");
        let c_del = ctrl.clone();
        let bid_del = bot.id.clone();
        let bname_del = localize_dynamic(&bot.name);
        del_bot_btn.connect_clicked(move |_| {
            let c_go = c_del.clone();
            let bid_go = bid_del.clone();
            open_confirm_dialog(
                &c_del,
                t("确认删除助手", "Delete Bot"),
                &if is_english() {
                    format!("Delete bot \"{bname_del}\" and its local profile?")
                } else {
                    format!("确定删除助手「{bname_del}」？此操作不可撤销。")
                },
                t("删除", "Delete"),
                move || {
                    c_go.daemon
                        .fire_rpc("bot.delete", json!({ "botId": bid_go }));
                    {
                        let mut st = c_go.state.borrow_mut();
                        st.delete_bot_local(&bid_go);
                    }
                    c_go.return_to_bot_chat();
                    c_go.show_toast(t("已删除助手", "Bot deleted"));
                },
            );
        });
        actions.append(&del_bot_btn);
    }
    body.append(&actions);

    root.add_css_class("milo-panel-canvas");
    root.append(&make_scrolled_list(&wrap_clamped_column(&body, 740, 24)));
    root
}

fn open_new_bot_scope_dialog(ctrl: &Rc<AppController>, conv_id: &str, is_group: bool) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(if is_group {
            t("新建群话题", "New Group Topic")
        } else {
            t("新建旁聊分支", "New Side Chat")
        })
        .default_width(380)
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
    entry.set_placeholder_text(Some(if is_group {
        t("输入话题名称（如：发布排期）…", "Topic title (e.g. Release Plan)…")
    } else {
        t("输入旁聊主题…", "Side chat title…")
    }));
    body.append(&entry);

    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let w_c = win.downgrade();
    cancel.connect_clicked(move |_| {
        if let Some(w) = w_c.upgrade() {
            w.close();
        }
    });
    let ok = Button::with_label(t("创建", "Create"));
    ok.add_css_class("milo-primary-btn");

    let commit: Rc<dyn Fn()> = {
        let c = ctrl.clone();
        let cid = conv_id.to_string();
        let e = entry.clone();
        let w = win.downgrade();
        Rc::new(move || {
            let title = e.text().trim().to_string();
            if title.is_empty() {
                return;
            }
            let new_id = format!(
                "{}_{}",
                if is_group { "topic" } else { "side" },
                uuid::Uuid::new_v4().simple()
            );
            mutate_live_bot_conv(&c, &cid, |cv| {
                if is_group {
                    cv.topics.push(BotGroupTopic {
                        id: new_id.clone(),
                        title: title.clone(),
                        ..Default::default()
                    });
                    cv.active_topic_id = Some(new_id.clone());
                    cv.active_side_chat_id = None;
                } else {
                    cv.side_chats.push(BotSideChat {
                        id: new_id.clone(),
                        title: title.clone(),
                        ..Default::default()
                    });
                    cv.active_side_chat_id = Some(new_id.clone());
                    cv.active_topic_id = None;
                }
            });
            if let Some(win_up) = w.upgrade() {
                win_up.close();
            }
            c.refresh_all();
        })
    };
    let cm1 = commit.clone();
    ok.connect_clicked(move |_| cm1());
    let cm2 = commit.clone();
    entry.connect_activate(move |_| cm2());

    row.append(&cancel);
    row.append(&ok);
    body.append(&row);
    win.set_child(Some(&body));
    win.present();
    entry.grab_focus();
}

fn build_scout_model_popover(
    ctrl: &Rc<AppController>,
    bot_id: &str,
    effective_mode: &str,
    effective_limit: i32,
    effective_quiet: &str,
) -> Popover {
    const MAX_SCOUT_LIST_H: i32 = 219;
    let pop = Popover::new();
    let pop_root = GtkBox::new(Orientation::Vertical, 10);
    pop_root.set_width_request(368);
    pop_root.set_margin_top(4);
    pop_root.set_margin_bottom(4);
    pop_root.set_margin_start(4);
    pop_root.set_margin_end(4);

    let (bot_opt, catalog, providers_list) = {
        let st = ctrl.state.borrow();
        let b = st.bot_by_id(bot_id).cloned();
        let active_hint = b.as_ref().map(|x| {
            if !x.proactive_scout_provider.trim().is_empty() {
                x.proactive_scout_provider.as_str()
            } else {
                x.provider_name.as_str()
            }
        });
        let providers = st.configured_providers_for_selector(active_hint);
        (b, st.model_catalog.clone(), providers)
    };
    let Some(bot) = bot_opt else {
        pop.connect_closed(|p| p.unparent());
        return pop;
    };

    let is_auto_scout = bot.proactive_scout_model.trim().is_empty();
    let effective_scout_perm = if bot.proactive_scout_permission.trim().is_empty() {
        "READ_ONLY".to_string()
    } else {
        bot.proactive_scout_permission.trim().to_uppercase()
    };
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
    let initial_tab_prov = if providers_list.contains(&resolved_scout_prov) {
        resolved_scout_prov.clone()
    } else {
        providers_list.first().cloned().unwrap_or_default()
    };
    let active_tab_prov = Rc::new(RefCell::new(initial_tab_prov.clone()));
    let page_seq = Rc::new(Cell::new(0u64));

    // 1. Execution Permission Segmented Track (matches session model selector)
    let perm_track = GtkBox::new(Orientation::Horizontal, 2);
    perm_track.add_css_class("milo-segmented-track");
    perm_track.set_homogeneous(true);
    let perm_codes = ["READ_ONLY", "APPROVAL", "AUTO_EDIT", "FULL_ACCESS"];
    let perm_btns: Rc<Vec<(String, Button)>> = Rc::new(
        perm_codes
            .iter()
            .map(|pval| {
                let (lbl, hint) = permission_label(pval);
                let pb = Button::with_label(lbl);
                pb.add_css_class("milo-seg-btn");
                pb.set_tooltip_text(Some(hint));
                if effective_scout_perm.eq_ignore_ascii_case(pval) {
                    pb.add_css_class("active");
                }
                perm_track.append(&pb);
                ((*pval).to_string(), pb)
            })
            .collect(),
    );
    for (pval, btn) in perm_btns.iter() {
        let c_p = ctrl.clone();
        let bid_p = bot_id.to_string();
        let em = effective_mode.to_string();
        let eq = effective_quiet.to_string();
        let perm_val = pval.clone();
        let all_btns = perm_btns.clone();
        btn.connect_clicked(move |_| {
            for (k, b) in all_btns.iter() {
                if k.eq_ignore_ascii_case(&perm_val) {
                    b.add_css_class("active");
                } else {
                    b.remove_css_class("active");
                }
            }
            mutate_live_bot(&c_p, &bid_p, |next| {
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = effective_limit;
                next.proactive_quiet_hours = eq.clone();
                next.proactive_scout_permission = perm_val.clone();
            });
            c_p.refresh_stage();
        });
    }
    pop_root.append(&perm_track);

    // 2. Reasoning Effort Segmented Track + Compact Fast Track beside it
    let effort_fast_row = GtkBox::new(Orientation::Horizontal, 6);
    effort_fast_row.set_valign(Align::Center);
    pop_root.append(&effort_fast_row);

    // 3. Auto Fast (Recommended) Framed Card Row
    let auto_btn = Button::new();
    auto_btn.add_css_class("milo-model-list-card");
    if is_auto_scout {
        auto_btn.add_css_class("active");
    }
    let auto_row = GtkBox::new(Orientation::Horizontal, 10);
    auto_row.set_valign(Align::Center);
    auto_row.append(&icon_widget(MiloIcon::Sparkle, 16, None, 1.8));
    let auto_col = GtkBox::new(Orientation::Vertical, 1);
    auto_col.set_hexpand(true);
    let auto_title = Label::new(Some(t("自动轻量（推荐）", "Auto Fast (Recommended)")));
    auto_title.add_css_class("milo-model-row-title");
    if is_auto_scout {
        auto_title.add_css_class("selected");
    }
    auto_title.set_xalign(0.0);
    let auto_sub = Label::new(Some(t("自动优选轻量模型", "Auto-pick fast model")));
    auto_sub.add_css_class("milo-muted");
    auto_sub.set_xalign(0.0);
    auto_col.append(&auto_title);
    auto_col.append(&auto_sub);
    auto_row.append(&auto_col);
    let auto_check = icon_widget(MiloIcon::Check, 15, None, 2.1);
    auto_check.set_visible(is_auto_scout);
    auto_row.append(&auto_check);
    auto_btn.set_child(Some(&auto_row));
    pop_root.append(&auto_btn);

    // 4. Provider Vertical-Tab Segmented Track (persistent for smooth transitions)
    let scrollable_providers = providers_list.len() > 4;
    let prov_track = GtkBox::new(Orientation::Horizontal, 2);
    if !scrollable_providers {
        prov_track.add_css_class("milo-segmented-track");
        prov_track.set_homogeneous(true);
    }
    let prov_btns: Rc<Vec<(String, Button)>> = Rc::new(
        providers_list
            .iter()
            .map(|p_name| {
                let enabled = ctrl.state.borrow().is_provider_enabled(p_name);
                let tb = Button::new();
                tb.add_css_class("milo-provider-seg-btn");
                if *p_name == initial_tab_prov {
                    tb.add_css_class("active");
                }
                if !enabled && *p_name != initial_tab_prov {
                    tb.add_css_class("disabled-provider");
                }
                if scrollable_providers {
                    tb.set_width_request(86);
                }
                let col = GtkBox::new(Orientation::Vertical, 3);
                col.set_halign(Align::Center);
                col.set_valign(Align::Center);
                let ico = provider_icon_widget(p_name, 16);
                ico.set_halign(Align::Center);
                col.append(&ico);
                let lbl = Label::new(Some(p_name));
                lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
                col.append(&lbl);
                tb.set_child(Some(&col));
                prov_track.append(&tb);
                (p_name.clone(), tb)
            })
            .collect(),
    );
    if scrollable_providers {
        let prov_outer = GtkBox::new(Orientation::Horizontal, 0);
        prov_outer.add_css_class("milo-segmented-track");
        let prov_scroll = ScrolledWindow::new();
        prov_scroll.set_hexpand(true);
        prov_scroll.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
        prov_scroll.set_propagate_natural_height(true);
        prov_scroll.set_child(Some(&prov_track));
        prov_outer.append(&prov_scroll);
        pop_root.append(&prov_outer);
    } else if !providers_list.is_empty() {
        pop_root.append(&prov_track);
    }

    // 5. Framed Model List Card (.milo-model-list-card) with Stack Slide + Frame-Clock Height Spring
    let init_count = catalog.iter().filter(|m| m.provider == initial_tab_prov).count();
    let init_list_h = compute_model_list_target_height(init_count, MAX_SCOUT_LIST_H);
    let height_spring = PopoverHeightSpring::new(init_list_h);

    let model_card = GtkBox::new(Orientation::Vertical, 0);
    model_card.add_css_class("milo-model-list-card");
    model_card.set_overflow(gtk4::Overflow::Hidden);

    let list_stack = Stack::new();
    list_stack.set_vhomogeneous(false);
    list_stack.set_hhomogeneous(true);
    list_stack.set_transition_duration(180);
    list_stack.set_transition_type(StackTransitionType::Crossfade);

    let sc_scroll = ScrolledWindow::new();
    sc_scroll.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    sc_scroll.set_min_content_height(init_list_h);
    sc_scroll.set_max_content_height(init_list_h);
    sc_scroll.set_child(Some(&list_stack));
    model_card.append(&sc_scroll);
    pop_root.append(&model_card);

    let refresh_effort_fn: Rc<RefCell<Option<Box<dyn Fn()>>>> = Rc::new(RefCell::new(None));
    let render_models_fn: Rc<RefCell<Option<Box<dyn Fn(i32)>>>> = Rc::new(RefCell::new(None));
    {
        let e_clear = refresh_effort_fn.clone();
        let m_clear = render_models_fn.clone();
        let hs_stop = height_spring.clone();
        pop.connect_closed(move |p| {
            hs_stop.stop();
            *e_clear.borrow_mut() = None;
            *m_clear.borrow_mut() = None;
            p.unparent();
        });
    }

    {
        let ef_row_c = effort_fast_row.clone();
        let catalog_c = catalog.clone();
        let ctrl_c = ctrl.clone();
        let bid_c = bot_id.to_string();
        let em_c = effective_mode.to_string();
        let eq_c = effective_quiet.to_string();
        let ef_self = refresh_effort_fn.clone();

        *refresh_effort_fn.borrow_mut() = Some(Box::new(move || {
            clear_box(&ef_row_c);
            let live_bot = ctrl_c.state.borrow().bot_by_id(&bid_c).cloned();
            let (cur_prov, cur_model, cur_eff, cur_fast) = live_bot
                .as_ref()
                .map(|b| {
                    (
                        b.proactive_scout_provider.trim().to_string(),
                        b.proactive_scout_model.trim().to_string(),
                        if b.proactive_scout_effort.trim().is_empty() {
                            "LOW".to_string()
                        } else {
                            b.proactive_scout_effort.trim().to_uppercase()
                        },
                        b.proactive_scout_fast_mode,
                    )
                })
                .unwrap_or_else(|| (String::new(), String::new(), "LOW".to_string(), false));

            let is_auto = cur_model.is_empty();
            let scout_opt = if is_auto {
                None
            } else {
                find_model_option(&catalog_c, &cur_prov, &cur_model)
            };
            let supported_efforts: Vec<String> = if is_auto {
                vec!["LOW".into(), "MEDIUM".into(), "HIGH".into(), "XHIGH".into()]
            } else {
                scout_opt
                    .map(|o| o.supported_efforts.clone())
                    .unwrap_or_else(|| vec!["LOW".into(), "MEDIUM".into(), "HIGH".into()])
            };
            let show_fast = is_auto || scout_opt.map(|o| o.supports_fast_mode).unwrap_or(false);

            if !supported_efforts.is_empty() {
                let eff_track = GtkBox::new(Orientation::Horizontal, 2);
                eff_track.add_css_class("milo-segmented-track");
                eff_track.set_homogeneous(true);
                eff_track.set_hexpand(true);
                let active_eff = scout_opt
                    .map(|o| o.coerce_effort(&cur_eff))
                    .unwrap_or_else(|| cur_eff.clone());
                for eff in &supported_efforts {
                    let eb = Button::with_label(effort_label(eff));
                    eb.add_css_class("milo-seg-btn");
                    if active_eff.eq_ignore_ascii_case(eff) {
                        eb.add_css_class("active");
                    }
                    let c_e = ctrl_c.clone();
                    let bid_e = bid_c.clone();
                    let em = em_c.clone();
                    let eq = eq_c.clone();
                    let eff_val = eff.clone();
                    let ef_ref = ef_self.clone();
                    eb.connect_clicked(move |_| {
                        mutate_live_bot(&c_e, &bid_e, |next| {
                            next.proactive_mode = em.clone();
                            next.proactive_daily_limit = effective_limit;
                            next.proactive_quiet_hours = eq.clone();
                            next.proactive_scout_effort = eff_val.clone();
                        });
                        c_e.refresh_stage();
                        if let Some(f) = ef_ref.borrow().as_ref() {
                            f();
                        }
                    });
                    eff_track.append(&eb);
                }
                ef_row_c.append(&eff_track);
            }

            if show_fast {
                let fast_track = GtkBox::new(Orientation::Horizontal, 0);
                fast_track.add_css_class("milo-segmented-track");
                let fast_btn = Button::new();
                fast_btn.add_css_class("milo-fast-seg-btn");
                if cur_fast {
                    fast_btn.add_css_class("active");
                }
                let fb = GtkBox::new(Orientation::Horizontal, 4);
                fb.set_halign(Align::Center);
                fb.set_valign(Align::Center);
                let pal_sf = ctrl_c.palette();
                fb.append(&icon_widget(
                    MiloIcon::Zap,
                    13,
                    if cur_fast { Some(&pal_sf.accent) } else { None },
                    1.9,
                ));
                fb.append(&Label::new(Some("Fast")));
                fast_btn.set_child(Some(&fb));
                let c_f = ctrl_c.clone();
                let bid_f = bid_c.clone();
                let em = em_c.clone();
                let eq = eq_c.clone();
                let ef_ref = ef_self.clone();
                fast_btn.connect_clicked(move |_| {
                    mutate_live_bot(&c_f, &bid_f, |next| {
                        next.proactive_mode = em.clone();
                        next.proactive_daily_limit = effective_limit;
                        next.proactive_quiet_hours = eq.clone();
                        next.proactive_scout_fast_mode = !next.proactive_scout_fast_mode;
                    });
                    c_f.refresh_stage();
                    if let Some(f) = ef_ref.borrow().as_ref() {
                        f();
                    }
                });
                fast_track.append(&fast_btn);
                ef_row_c.append(&fast_track);
            }
            ef_row_c.set_visible(!supported_efforts.is_empty() || show_fast);
        }));
    }

    {
        let list_stack_c = list_stack.clone();
        let sc_c = sc_scroll.clone();
        let hs_c = height_spring.clone();
        let active_tab_c = active_tab_prov.clone();
        let catalog_c = catalog.clone();
        let ctrl_c = ctrl.clone();
        let bid_c = bot_id.to_string();
        let em_c = effective_mode.to_string();
        let eq_c = effective_quiet.to_string();
        let seq_c = page_seq.clone();
        let ef_ref = refresh_effort_fn.clone();
        let rm_self = render_models_fn.clone();
        let auto_btn_c = auto_btn.clone();
        let auto_title_c = auto_title.clone();
        let auto_check_c = auto_check.clone();

        *render_models_fn.borrow_mut() = Some(Box::new(move |direction: i32| {
            let cur_prov = active_tab_c.borrow().clone();
            let (cur_scout_prov, cur_scout_model) = ctrl_c
                .state
                .borrow()
                .bot_by_id(&bid_c)
                .map(|b| {
                    (
                        b.proactive_scout_provider.trim().to_string(),
                        b.proactive_scout_model.trim().to_string(),
                    )
                })
                .unwrap_or_default();
            let now_auto = cur_scout_model.is_empty();
            if now_auto {
                auto_btn_c.add_css_class("active");
                auto_title_c.add_css_class("selected");
                auto_check_c.set_visible(true);
            } else {
                auto_btn_c.remove_css_class("active");
                auto_title_c.remove_css_class("selected");
                auto_check_c.set_visible(false);
            }

            let models: Vec<&ModelOption> =
                catalog_c.iter().filter(|m| m.provider == cur_prov).collect();
            let target_h = compute_model_list_target_height(models.len(), MAX_SCOUT_LIST_H);

            let c_pick = ctrl_c.clone();
            let bid_pick = bid_c.clone();
            let em_pick = em_c.clone();
            let eq_pick = eq_c.clone();
            let ef_pick = ef_ref.clone();
            let rm_pick = rm_self.clone();
            let on_pick: Rc<dyn Fn(ModelOption)> = Rc::new(move |opt_c: ModelOption| {
                mutate_live_bot(&c_pick, &bid_pick, |next| {
                    next.proactive_mode = em_pick.clone();
                    next.proactive_daily_limit = effective_limit;
                    next.proactive_quiet_hours = eq_pick.clone();
                    next.proactive_scout_provider = opt_c.provider.clone();
                    next.proactive_scout_model = opt_c.name.clone();
                    let desired = if next.proactive_scout_effort.trim().is_empty()
                        && !opt_c.default_effort.is_empty()
                    {
                        opt_c.default_effort.clone()
                    } else {
                        next.proactive_scout_effort.clone()
                    };
                    next.proactive_scout_effort = opt_c.coerce_effort(&desired);
                    next.proactive_scout_fast_mode =
                        next.proactive_scout_fast_mode && opt_c.supports_fast_mode;
                });
                c_pick.refresh_stage();
                if let Some(f) = ef_pick.borrow().as_ref() {
                    f();
                }
                if let Some(f) = rm_pick.borrow().as_ref() {
                    f(0);
                }
            });

            let rows = build_model_rows_box(
                &models,
                |opt| {
                    !now_auto
                        && cur_scout_model == opt.name
                        && (cur_scout_prov.is_empty() || cur_scout_prov == opt.provider)
                },
                on_pick,
            );

            let prev_child = list_stack_c.visible_child();
            let next_id = seq_c.get().wrapping_add(1);
            seq_c.set(next_id);
            let page_name = format!("sm_{next_id}");

            list_stack_c.set_transition_type(if direction > 0 {
                StackTransitionType::SlideLeft
            } else if direction < 0 {
                StackTransitionType::SlideRight
            } else {
                StackTransitionType::None
            });
            list_stack_c.add_named(&rows, Some(&page_name));
            list_stack_c.set_visible_child_name(&page_name);

            if direction != 0 {
                sc_c.vadjustment().set_value(0.0);
                hs_c.animate_to(&sc_c, target_h);
            } else {
                sc_c.set_min_content_height(target_h);
                sc_c.set_max_content_height(target_h);
            }

            if let Some(old) = prev_child {
                let stack_w = list_stack_c.downgrade();
                let delay = if direction != 0 { 220 } else { 0 };
                if delay == 0 {
                    list_stack_c.remove(&old);
                } else {
                    glib::timeout_add_local_once(Duration::from_millis(delay), move || {
                        if let Some(st) = stack_w.upgrade() {
                            if st.visible_child().as_ref() != Some(&old) {
                                st.remove(&old);
                            }
                        }
                    });
                }
            }
        }));
    }

    {
        let c_sc = ctrl.clone();
        let bid_sc = bot_id.to_string();
        let em = effective_mode.to_string();
        let eq = effective_quiet.to_string();
        let ef_ref = refresh_effort_fn.clone();
        let rm_ref = render_models_fn.clone();
        auto_btn.connect_clicked(move |_| {
            mutate_live_bot(&c_sc, &bid_sc, |next| {
                next.proactive_mode = em.clone();
                next.proactive_daily_limit = effective_limit;
                next.proactive_quiet_hours = eq.clone();
                next.proactive_scout_provider.clear();
                next.proactive_scout_model.clear();
            });
            c_sc.refresh_stage();
            if let Some(f) = ef_ref.borrow().as_ref() {
                f();
            }
            if let Some(f) = rm_ref.borrow().as_ref() {
                f(0);
            }
        });
    }

    for (idx, (p_name, btn)) in prov_btns.iter().enumerate() {
        let pn = p_name.clone();
        let ap = active_tab_prov.clone();
        let all_prov = prov_btns.clone();
        let all_names = providers_list.clone();
        let ctrl_p = ctrl.clone();
        let rm_ref = render_models_fn.clone();
        btn.connect_clicked(move |_| {
            if !ctrl_p.state.borrow().is_provider_enabled(&pn) {
                ctrl_p.show_toast(&if is_english() {
                    format!("\"{pn}\" is disabled. Re-enable it in Settings")
                } else {
                    format!("「{pn}」通道已停用，可在设置中重新启用")
                });
                return;
            }
            let prev_p = ap.borrow().clone();
            if prev_p == pn {
                return;
            }
            let old_idx = all_names.iter().position(|x| x == &prev_p).unwrap_or(0);
            let dir = if idx >= old_idx { 1 } else { -1 };
            *ap.borrow_mut() = pn.clone();
            for (k, b) in all_prov.iter() {
                if k == &pn {
                    b.add_css_class("active");
                } else {
                    b.remove_css_class("active");
                }
            }
            if let Some(f) = rm_ref.borrow().as_ref() {
                f(dir);
            }
        });
    }

    if let Some(f) = refresh_effort_fn.borrow().as_ref() {
        f();
    }
    if let Some(f) = render_models_fn.borrow().as_ref() {
        f(0);
    }

    pop.set_child(Some(&pop_root));
    pop
}

fn build_create_bot_page(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-panel-canvas");
    let (is_dark, initial_avatar_idx) = {
        let st = ctrl.state.borrow();
        (st.effective_dark(), st.bots.len() % BOT_AVATAR_CATALOG.len())
    };

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let back = Button::with_label(t("← 返回", "← Back"));
    back.add_css_class("milo-chip-btn");
    back.set_valign(Align::Center);
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.return_to_bot_chat();
    });
    bar.append(&back);
    let title_lbl = Label::new(Some(t("创建助手", "New Bot")));
    title_lbl.add_css_class("milo-title");
    title_lbl.set_valign(Align::Center);
    bar.append(&title_lbl);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 12);
    body.set_margin_top(18);
    body.set_margin_bottom(24);
    body.set_hexpand(true);

    let name_entry = Entry::new();
    name_entry.add_css_class("milo-entry");
    name_entry.set_placeholder_text(Some(t(
        "助手名称（留空自动命名）",
        "Assistant name (auto if blank)",
    )));

    let role_entry = Entry::new();
    role_entry.add_css_class("milo-entry");
    role_entry.set_placeholder_text(Some(t(
        "角色标签（可选，如：后端 / 运维 / 研究）",
        "Role tag (optional, e.g. Backend / DevOps / Research)",
    )));

    let soul_lbl = Label::new(Some(t(
        "这个助手要帮你做什么？",
        "What should this assistant do for you?",
    )));
    soul_lbl.add_css_class("milo-title");
    soul_lbl.set_xalign(0.0);

    let soul_tv = TextView::new();
    soul_tv.add_css_class("milo-textarea");
    soul_tv.set_wrap_mode(WrapMode::WordChar);
    let soul_sc = ScrolledWindow::new();
    soul_sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    soul_sc.set_min_content_height(96);
    soul_sc.set_max_content_height(200);
    soul_sc.set_propagate_natural_height(true);
    soul_sc.set_child(Some(&soul_tv));

    let role_kind = Rc::new(RefCell::new("SPECIALIST".to_string()));
    let role_row = GtkBox::new(Orientation::Horizontal, 8);
    let role_hdr = Label::new(Some(t("角色类型", "Role Type")));
    role_hdr.add_css_class("milo-title");
    role_hdr.set_xalign(0.0);
    let spec_btn = Button::with_label(t("专职队友", "Specialist"));
    spec_btn.add_css_class("milo-pill-btn");
    spec_btn.add_css_class("active");
    spec_btn.set_hexpand(true);
    let disp_btn = Button::with_label(t("幕僚长", "Chief of Staff"));
    disp_btn.add_css_class("milo-pill-btn");
    disp_btn.set_hexpand(true);
    {
        let rk = role_kind.clone();
        let sb = spec_btn.clone();
        let db = disp_btn.clone();
        spec_btn.connect_clicked(move |_| {
            *rk.borrow_mut() = "SPECIALIST".into();
            sb.add_css_class("active");
            db.remove_css_class("active");
        });
    }
    {
        let rk = role_kind.clone();
        let sb = spec_btn.clone();
        let db = disp_btn.clone();
        disp_btn.connect_clicked(move |_| {
            *rk.borrow_mut() = "DISPATCHER".into();
            db.add_css_class("active");
            sb.remove_css_class("active");
        });
    }
    role_row.append(&spec_btn);
    role_row.append(&disp_btn);

    let auto_mem_row = GtkBox::new(Orientation::Horizontal, 8);
    auto_mem_row.set_valign(Align::Center);
    let auto_mem_lbl = Label::new(Some(t(
        "对话中自动更新 MEMORY.md",
        "Auto-update MEMORY.md in chats",
    )));
    auto_mem_lbl.add_css_class("milo-secondary");
    auto_mem_lbl.set_hexpand(true);
    auto_mem_lbl.set_xalign(0.0);
    let auto_mem_sw = Switch::new();
    auto_mem_sw.set_active(true);
    auto_mem_row.append(&auto_mem_lbl);
    auto_mem_row.append(&auto_mem_sw);

    let cron_row = GtkBox::new(Orientation::Horizontal, 8);
    cron_row.set_valign(Align::Center);
    let cron_lbl = Label::new(Some(t("定时汇报", "Scheduled Reports")));
    cron_lbl.add_css_class("milo-secondary");
    cron_lbl.set_hexpand(true);
    cron_lbl.set_xalign(0.0);
    let cron_sw = Switch::new();
    cron_sw.set_active(false);
    cron_row.append(&cron_lbl);
    cron_row.append(&cron_sw);

    let selected_cron = Rc::new(RefCell::new("每天 18:00 日终总结".to_string()));
    let cron_presets_box = GtkBox::new(Orientation::Horizontal, 6);
    cron_presets_box.set_visible(false);
    let cron_preset_btns: Rc<RefCell<Vec<(String, Button)>>> = Rc::new(RefCell::new(Vec::new()));
    for preset in [
        "每天 09:30 晨间简报",
        "每天 18:00 日终总结",
        "每 4 小时健康巡检",
    ] {
        let p_lbl = format_cron_label_for_display(preset, is_english());
        let pbtn = Button::with_label(&p_lbl);
        pbtn.add_css_class("milo-pill-btn");
        if preset == "每天 18:00 日终总结" {
            pbtn.add_css_class("active");
        }
        cron_preset_btns
            .borrow_mut()
            .push((preset.to_string(), pbtn.clone()));
        let sc_ref = selected_cron.clone();
        let btns_ref = cron_preset_btns.clone();
        let p_str = preset.to_string();
        pbtn.connect_clicked(move |_| {
            *sc_ref.borrow_mut() = p_str.clone();
            for (k, b) in btns_ref.borrow().iter() {
                if *k == p_str {
                    b.add_css_class("active");
                } else {
                    b.remove_css_class("active");
                }
            }
        });
        cron_presets_box.append(&pbtn);
    }
    {
        let cpb = cron_presets_box.clone();
        cron_sw.connect_state_set(move |_, active| {
            cpb.set_visible(active);
            glib::Propagation::Proceed
        });
    }

    let selected_style = Rc::new(RefCell::new(
        BOT_AVATAR_CATALOG[initial_avatar_idx].style.to_string(),
    ));
    let selected_color = Rc::new(RefCell::new(
        BOT_AVATAR_CATALOG[initial_avatar_idx]
            .default_color
            .to_string(),
    ));
    let avatar_buttons: Rc<RefCell<Vec<(String, Button)>>> = Rc::new(RefCell::new(Vec::new()));

    let pick_hdr = Label::new(Some(t("选择头像", "Choose Avatar")));
    pick_hdr.add_css_class("milo-title");
    pick_hdr.set_xalign(0.0);
    body.append(&pick_hdr);
    let flow = FlowBox::new();
    flow.set_max_children_per_line(10);
    flow.set_selection_mode(gtk4::SelectionMode::None);
    flow.set_row_spacing(6);
    flow.set_column_spacing(6);
    for (idx, meta) in BOT_AVATAR_CATALOG.iter().enumerate() {
        let btn = Button::new();
        btn.add_css_class("milo-avatar-pick-btn");
        if idx == initial_avatar_idx {
            btn.add_css_class("active");
        }
        btn.set_tooltip_text(Some(meta.localized_label()));
        btn.set_child(Some(&bot_avatar_widget(
            meta.style,
            meta.default_color,
            34,
            is_dark,
        )));
        avatar_buttons
            .borrow_mut()
            .push((meta.style.to_string(), btn.clone()));
        let ss = selected_style.clone();
        let sc = selected_color.clone();
        let st_str = meta.style.to_string();
        let col_str = meta.default_color.to_string();
        let btns_ref = avatar_buttons.clone();
        btn.connect_clicked(move |_| {
            *ss.borrow_mut() = st_str.clone();
            *sc.borrow_mut() = col_str.clone();
            for (s, b) in btns_ref.borrow().iter() {
                if *s == st_str {
                    b.add_css_class("active");
                } else {
                    b.remove_css_class("active");
                }
            }
        });
        flow.insert(&btn, -1);
    }
    body.append(&flow);
    body.append(&name_entry);
    body.append(&role_entry);
    body.append(&soul_lbl);
    body.append(&soul_sc);
    body.append(&role_hdr);
    body.append(&role_row);
    body.append(&auto_mem_row);
    body.append(&cron_row);
    body.append(&cron_presets_box);

    let submit = Button::with_label(t("创建助手", "Create Assistant"));
    submit.add_css_class("milo-primary-btn");
    let c_sub = ctrl.clone();
    let ne = name_entry.clone();
    let re = role_entry.clone();
    let stv = soul_tv.clone();
    let ss = selected_style.clone();
    let sc = selected_color.clone();
    let rk_sub = role_kind.clone();
    let am_sw = auto_mem_sw.clone();
    let cr_sw = cron_sw.clone();
    let cr_val = selected_cron.clone();
    submit.connect_clicked(move |_| {
        let custom_name = ne.text().trim().to_string();
        let role = re.text().trim().to_string();
        let sb = stv.buffer();
        let clean_soul = sb
            .text(&sb.start_iter(), &sb.end_iter(), false)
            .trim()
            .to_string();
        let is_dispatcher = rk_sub.borrow().eq_ignore_ascii_case("DISPATCHER");
        let (bot_count, host_id, next_seq, def_prov, def_mdl, def_eff, def_perm) = {
            let st = c_sub.state.borrow();
            let max_seq = st
                .bot_conversations
                .iter()
                .map(|c| c.order_seq)
                .max()
                .unwrap_or(1000)
                + 10;
            let cur_host = st
                .connected_hosts
                .iter()
                .find(|d| d.is_current)
                .or_else(|| st.connected_hosts.first())
                .map(|d| d.id.clone())
                .unwrap_or_else(|| "local_host".into());
            (
                st.bots.len(),
                cur_host,
                max_seq,
                if st.settings.default_provider_name.is_empty() {
                    "Claude".into()
                } else {
                    st.settings.default_provider_name.clone()
                },
                if st.settings.default_model_name.is_empty() {
                    "Claude 4.6 Opus".into()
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
        let derived_name = if !custom_name.is_empty() {
            custom_name
        } else {
            let stripped = clean_soul
                .trim_start_matches("帮我")
                .trim_start_matches("负责");
            let before_punct = stripped
                .split(['，', '。', '；', '！', '？', '、', '：', ':', ',', '.', '!', '?'])
                .next()
                .unwrap_or("")
                .trim();
            let cand: String = before_punct.chars().take(10).collect();
            if !cand.is_empty() {
                cand
            } else if is_dispatcher {
                format!("幕僚长 #{}", bot_count + 1)
            } else {
                format!("专属队友 #{}", bot_count + 1)
            }
        };
        let clean_role = if !role.is_empty() {
            role
        } else if is_dispatcher {
            "目标拆解与派工".into()
        } else {
            "自定义助手".into()
        };
        let final_soul = if !clean_soul.is_empty() {
            clean_soul
        } else {
            format!("围绕「{clean_role}」提供高信噪比的专业协助与执行反馈。")
        };
        let final_cron = if cr_sw.is_active() {
            Some(cr_val.borrow().clone())
        } else {
            None
        };
        let bot_id = format!("bot_{}", uuid::Uuid::new_v4().simple());
        let glyph: String = derived_name.chars().take(1).collect();
        let slug: String = derived_name
            .to_lowercase()
            .chars()
            .filter(|ch| ch.is_ascii_alphanumeric())
            .take(10)
            .collect();
        let handle = if slug.is_empty() {
            format!("@bot{}", bot_count + 1)
        } else {
            format!("@{slug}")
        };
        let run_state = if final_cron.is_some() {
            "SCHEDULED_WATCH".to_string()
        } else {
            "IDLE".to_string()
        };
        let bot = BotContact {
            id: bot_id.clone(),
            name: derived_name.clone(),
            role_tag: clean_role.clone(),
            category: if is_dispatcher {
                "星标助手".into()
            } else {
                "效率与创作".into()
            },
            avatar_glyph: glyph,
            is_starred: is_dispatcher,
            status_text: "刚刚就绪".into(),
            handle,
            host_id: host_id.clone(),
            provider_name: def_prov,
            model: def_mdl.clone(),
            effort: def_eff,
            permission: def_perm,
            role_kind: if is_dispatcher {
                "DISPATCHER".into()
            } else {
                "SPECIALIST".into()
            },
            workspace_path: "~/Workspace".into(),
            run_state: run_state.clone(),
            skills: if is_dispatcher {
                vec!["目标拆解".into(), "并行工单".into(), "多引擎汇总".into()]
            } else {
                vec!["代码与文档分析".into(), "宿主机 CLI 执行".into()]
            },
            memories: vec!["输出保持高信噪比，避免空泛总结".into()],
            cron_label: final_cron,
            avatar_style: ss.borrow().clone(),
            avatar_color: sc.borrow().clone(),
            soul_prompt: final_soul.clone(),
            memory_markdown: format!("# MEMORY.md\n\n## 偏好与准则\n- 输出保持高信噪比，避免空泛总结\n\n## 环境与上下文\n- 职责定位：{clean_role}\n"),
            auto_update_memory: am_sw.is_active(),
            reply_rhythm: "EFFICIENT".into(),
            ..Default::default()
        };
        let welcome = if is_dispatcher {
            format!("你好，我是「{derived_name}」（幕僚长 · {def_mdl}）。职责定义：{final_soul}")
        } else {
            format!("你好，我是「{derived_name}」（{clean_role} · {def_mdl}）。职责定义：{final_soul}")
        };
        let conv = BotConversation {
            id: format!("bconv_{}", uuid::Uuid::new_v4().simple()),
            bot_id: bot_id.clone(),
            title: derived_name.clone(),
            kind: if is_dispatcher {
                "DISPATCHER".into()
            } else {
                "DIRECT".into()
            },
            member_bot_ids: vec![bot_id.clone()],
            host_id,
            last_time: "刚刚".into(),
            run_state,
            order_seq: next_seq,
            soul_prompt: final_soul,
            has_custom_title: false,
            messages: vec![BotChatBubble {
                id: format!("bc_init_{}", uuid::Uuid::new_v4().simple()),
                is_from_user: false,
                text: welcome,
                timestamp: "刚刚".into(),
                speaker_bot_id: Some(bot_id),
                engine_badge: Some(def_mdl),
                ..Default::default()
            }],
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
            st.bots.insert(0, bot);
            let cid = conv.id.clone();
            st.bot_conversations.insert(0, conv);
            st.active_bot_conv_id = Some(cid);
            st.bot_view_mode = BotViewMode::Chat;
        }
        c_sub.refresh_all();
        c_sub.show_toast(&format!(
            "{}「{}」",
            t("已创建", "Created "),
            derived_name
        ));
    });
    body.append(&submit);

    root.append(&make_scrolled_list(&wrap_clamped_column(&body, 700, 24)));
    root
}

fn build_create_group_page(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-panel-canvas");

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let back = Button::with_label(t("← 返回", "← Back"));
    back.add_css_class("milo-chip-btn");
    back.set_valign(Align::Center);
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| {
        c_b.return_to_bot_chat();
    });
    bar.append(&back);
    let title_lbl = Label::new(Some(t("创建群聊", "New Group")));
    title_lbl.add_css_class("milo-title");
    title_lbl.set_valign(Align::Center);
    bar.append(&title_lbl);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 12);
    body.set_margin_top(18);
    body.set_margin_bottom(24);
    body.set_hexpand(true);

    let title_entry = Entry::new();
    title_entry.add_css_class("milo-entry");
    title_entry.set_placeholder_text(Some(t(
        "输入群聊名称（留空自动生成）",
        "Enter group name (auto if blank)",
    )));
    body.append(&title_entry);

    let bots = ctrl.state.borrow().bots.clone();
    let member_hdr = GtkBox::new(Orientation::Horizontal, 8);
    let member_lbl = Label::new(Some(t("选择成员", "Select Members")));
    member_lbl.add_css_class("milo-title");
    member_lbl.set_xalign(0.0);
    member_lbl.set_hexpand(true);
    let toggle_all_btn = Button::with_label(t("全选", "Select All"));
    toggle_all_btn.add_css_class("milo-chip-btn");
    member_hdr.append(&member_lbl);
    member_hdr.append(&toggle_all_btn);
    body.append(&member_hdr);

    let search_entry = Entry::new();
    search_entry.add_css_class("milo-entry");
    search_entry.set_placeholder_text(Some(t("搜索联系人…", "Search contacts…")));
    body.append(&search_entry);

    let checks: Rc<RefCell<Vec<(String, String, CheckButton)>>> = Rc::new(RefCell::new(Vec::new()));
    for (idx, b) in bots.iter().enumerate() {
        let chk = CheckButton::with_label(&format!(
            "{} ({})",
            localize_dynamic(&b.name),
            localize_dynamic(&b.role_tag)
        ));
        if idx < 3 {
            chk.set_active(true);
        }
        body.append(&chk);
        checks
            .borrow_mut()
            .push((b.id.clone(), b.name.to_lowercase(), chk));
    }
    {
        let chks = checks.clone();
        search_entry.connect_changed(move |en| {
            let q = en.text().trim().to_lowercase();
            for (_, name_l, chk) in chks.borrow().iter() {
                chk.set_visible(q.is_empty() || name_l.contains(&q));
            }
        });
    }
    {
        let chks = checks.clone();
        toggle_all_btn.connect_clicked(move |btn| {
            let all_active = chks.borrow().iter().all(|(_, _, c)| c.is_active());
            for (_, _, c) in chks.borrow().iter() {
                c.set_active(!all_active);
            }
            btn.set_label(if all_active {
                t("全选", "Select All")
            } else {
                t("清空", "Clear")
            });
        });
    }

    // Discussion Mode selector (default PARALLEL, matching Android / macOS / iOS)
    let mode_lbl = Label::new(Some(t("讨论模式", "Discussion Mode")));
    mode_lbl.add_css_class("milo-title");
    mode_lbl.set_xalign(0.0);
    body.append(&mode_lbl);

    let selected_mode = Rc::new(RefCell::new("PARALLEL".to_string()));
    let mode_row = GtkBox::new(Orientation::Horizontal, 6);
    let mode_btns: Rc<RefCell<Vec<(String, Button)>>> = Rc::new(RefCell::new(Vec::new()));
    for mode_key in ["MENTION_ONLY", "PARALLEL", "ROUNDTABLE", "BLIND_REVIEW"] {
        let (lbl, _) = discussion_mode_label(mode_key);
        let mbtn = Button::with_label(lbl);
        mbtn.add_css_class("milo-pill-btn");
        mbtn.set_hexpand(true);
        if mode_key == "PARALLEL" {
            mbtn.add_css_class("active");
        }
        mode_btns
            .borrow_mut()
            .push((mode_key.to_string(), mbtn.clone()));
        let sm = selected_mode.clone();
        let mb_ref = mode_btns.clone();
        let mk = mode_key.to_string();
        mbtn.connect_clicked(move |_| {
            *sm.borrow_mut() = mk.clone();
            for (k, b) in mb_ref.borrow().iter() {
                if *k == mk {
                    b.add_css_class("active");
                } else {
                    b.remove_css_class("active");
                }
            }
        });
        mode_row.append(&mbtn);
    }
    body.append(&mode_row);

    let create_btn = Button::with_label(t("创建群聊", "Create Group"));
    create_btn.add_css_class("milo-primary-btn");
    let c_cr = ctrl.clone();
    let te = title_entry.clone();
    let chks = checks.clone();
    let sm_cr = selected_mode.clone();
    create_btn.connect_clicked(move |_| {
        let raw_title = te.text().trim().to_string();
        let members: Vec<String> = chks
            .borrow()
            .iter()
            .filter(|(_, _, chk)| chk.is_active())
            .map(|(id, _, _)| id.clone())
            .collect();
        let total_bots = c_cr.state.borrow().bots.len();
        let min_members = if total_bots >= 2 { 2 } else { 1 };
        if members.len() < min_members {
            c_cr.show_toast(&if is_english() {
                format!("Select at least {min_members} assistant(s)")
            } else {
                format!("请至少选择 {min_members} 位助手")
            });
            return;
        }
        let (resolved_title, host_id, lead_model, next_seq) = {
            let st = c_cr.state.borrow();
            let auto_title = if !raw_title.is_empty() {
                raw_title
            } else {
                let lead_names: Vec<String> = members
                    .iter()
                    .take(2)
                    .filter_map(|id| st.bot_by_id(id).map(|b| b.name.clone()))
                    .collect();
                format!("{} 协同群", lead_names.join(" · "))
            };
            let lead = st.bot_by_id(&members[0]);
            let hid = lead
                .map(|b| b.host_id.clone())
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "local_host".into());
            let lm = lead
                .map(|b| b.model.clone())
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "Claude 4.6 Opus".into());
            let max_seq = st
                .bot_conversations
                .iter()
                .map(|c| c.order_seq)
                .max()
                .unwrap_or(1000)
                + 10;
            (auto_title, hid, lm, max_seq)
        };
        let mode_val = sm_cr.borrow().clone();
        let (mode_lbl_txt, _) = discussion_mode_label(&mode_val);
        let topic_id = format!("topic_{}", uuid::Uuid::new_v4().simple());
        let conv = BotConversation {
            id: format!("bgrp_{}", uuid::Uuid::new_v4().simple()),
            bot_id: members[0].clone(),
            title: resolved_title.clone(),
            kind: "GROUP".into(),
            member_bot_ids: members.clone(),
            host_id,
            last_time: "刚刚".into(),
            discussion_mode: mode_val,
            topics: vec![BotGroupTopic {
                id: topic_id.clone(),
                title: "全部讨论".into(),
                messages: vec![BotChatBubble {
                    id: format!("bg_init_{}", uuid::Uuid::new_v4().simple()),
                    is_from_user: false,
                    text: format!(
                        "已创建协同群「{resolved_title}」（模式：**{mode_lbl_txt}**）。发送消息或输入 `@` 点名队友即可开始协作。"
                    ),
                    timestamp: "刚刚".into(),
                    speaker_bot_id: Some(members[0].clone()),
                    engine_badge: Some(lead_model),
                    ..Default::default()
                }],
                ..Default::default()
            }],
            active_topic_id: Some(topic_id),
            order_seq: next_seq,
            has_custom_title: true,
            ..Default::default()
        };
        if let Ok(v) = serde_json::to_value(&conv) {
            c_cr.daemon.fire_rpc("botConv.upsert", v);
        }
        {
            let mut st = c_cr.state.borrow_mut();
            let cid = conv.id.clone();
            st.bot_conversations.insert(0, conv);
            st.active_bot_conv_id = Some(cid);
            st.bot_view_mode = BotViewMode::Chat;
        }
        c_cr.refresh_all();
        c_cr.show_toast(&format!(
            "{}「{}」",
            t("已创建", "Created "),
            resolved_title
        ));
    });
    body.append(&create_btn);

    root.append(&make_scrolled_list(&wrap_clamped_column(&body, 620, 24)));
    root
}

fn can_stop_bot(state: &str) -> bool {
    state.eq_ignore_ascii_case("RUNNING") || state.eq_ignore_ascii_case("APPROVAL_PAUSED")
}

fn clear_stale_proactive_status_if_enabled(bot: &mut BotContact) {
    if bot.proactive_mode.eq_ignore_ascii_case("OFF") {
        return;
    }
    let st = bot.proactive_last_status.trim();
    if st.starts_with("跳过：")
        || st.starts_with("静默：")
        || st.contains("休眠")
        || st.starts_with("侦察阶段失败")
        || st.starts_with("成稿失败")
    {
        bot.proactive_last_status = "已就绪 · 等待下次检查".to_string();
    }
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

type B64TexCache = (HashMap<(usize, u64), gdk::Texture>, VecDeque<(usize, u64)>);

thread_local! {
    static B64_TEX_CACHE: RefCell<B64TexCache> =
        RefCell::new((HashMap::new(), VecDeque::new()));
}

fn decode_raw_jpeg_texture(bytes: &[u8]) -> Option<gdk::Texture> {
    if bytes.is_empty() {
        return None;
    }
    let gbytes = glib::Bytes::from(bytes);
    gdk::Texture::from_bytes(&gbytes).ok()
}

fn decode_base64_texture(b64: &str) -> Option<gdk::Texture> {
    let clean = b64.trim();
    if clean.is_empty() {
        return None;
    }
    let mut hasher = DefaultHasher::new();
    clean.hash(&mut hasher);
    let key = (clean.len(), hasher.finish());
    if let Some(hit) = B64_TEX_CACHE.with(|c| c.borrow().0.get(&key).cloned()) {
        return Some(hit);
    }
    let bytes = BASE64_STD.decode(clean).ok()?;
    if bytes.is_empty() {
        return None;
    }
    let gbytes = glib::Bytes::from(&bytes);
    let tex = gdk::Texture::from_bytes(&gbytes).ok()?;
    B64_TEX_CACHE.with(|c| {
        let mut guard = c.borrow_mut();
        if guard.0.len() >= 16 {
            while let Some(oldest) = guard.1.pop_front() {
                if guard.0.remove(&oldest).is_some() {
                    break;
                }
            }
        }
        guard.1.push_back(key);
        guard.0.insert(key, tex.clone());
    });
    Some(tex)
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

fn is_blank_or_init_browser_url(raw: &str) -> bool {
    let trimmed = raw.trim();
    trimmed.is_empty()
        || trimmed.eq_ignore_ascii_case("about:blank")
        || trimmed.to_ascii_lowercase().starts_with("data:text/html,")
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
        t("实时浏览器", "Live Browser").to_string()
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
    let modal_hb = HeaderBar::new();
    modal_hb.add_css_class("milo-titlebar");
    win.set_titlebar(Some(&modal_hb));
    attach_escape_to_close(&win);

    let root = GtkBox::new(Orientation::Vertical, 8);
    root.set_margin_top(12);
    root.set_margin_bottom(12);
    root.set_margin_start(14);
    root.set_margin_end(14);

    // Header Row
    let top_row = GtkBox::new(Orientation::Horizontal, 8);
    top_row.set_valign(Align::Center);
    let url_sub = Label::new(Some(if is_blank_or_init_browser_url(initial_url) {
        t("输入网址或点击页面", "Enter URL or click page")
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
    cred_btn.set_valign(Align::Center);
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
            u_entry.add_css_class("milo-entry");
            u_entry.set_placeholder_text(Some(t("账号 / 邮箱 / 手机号", "Username / Email / Phone")));
            let p_entry = PasswordEntry::new();
            p_entry.add_css_class("milo-entry");
            p_entry.set_placeholder_text(Some(t("密码", "Password")));
            p_entry.set_show_peek_icon(true);
            let o_entry = Entry::new();
            o_entry.add_css_class("milo-entry");
            o_entry.set_placeholder_text(Some(t("验证码（选填）", "OTP / Code (Optional)")));
            let sub_btn = Button::with_label(t("加密填入并登录", "Autofill & Submit"));
            sub_btn.add_css_class("milo-primary-btn");

            let c2 = c_cred.clone();
            let sid2 = sid_cred.clone();
            let pop2 = pop.downgrade();
            let ue = u_entry.clone();
            let pe = p_entry.clone();
            let oe = o_entry.clone();
            sub_btn.connect_clicked(move |_| {
                let u = ue.text().to_string();
                let pw = pe.text().to_string();
                let otp = oe.text().to_string();
                pe.set_text("");
                oe.set_text("");
                if let Some(p) = pop2.upgrade() {
                    p.popdown();
                }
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

    let local_open_btn = Button::with_label(t("本机打开", "Open Locally"));
    local_open_btn.add_css_class("milo-chip-btn");
    local_open_btn.set_valign(Align::Center);
    {
        let sub_lo = url_sub.clone();
        let c_lo = ctrl.clone();
        local_open_btn.connect_clicked(move |_| {
            let cur = sub_lo.text().trim().to_string();
            if is_blank_or_init_browser_url(&cur) || !crate::ui::is_valid_http_https_url(&cur) {
                c_lo.show_toast(t("当前还没有打开网页", "No webpage open yet"));
                return;
            }
            c_lo.open_external_uri(&cur);
        });
    }
    top_row.append(&local_open_btn);

    if !bubble_id.is_empty() {
        let paste_token_btn = Button::with_label(t("粘贴凭证交回", "Paste Token"));
        paste_token_btn.add_css_class("milo-chip-btn");
        paste_token_btn.set_valign(Align::Center);
        let c_pt = ctrl.clone();
        let cid_pt = conv_id.to_string();
        let bid_pt = bubble_id.to_string();
        let win_pt = win.downgrade();
        paste_token_btn.connect_clicked(move |btn| {
            let cb = btn.clipboard();
            let c2 = c_pt.clone();
            let cid2 = cid_pt.clone();
            let bid2 = bid_pt.clone();
            let w2 = win_pt.clone();
            glib::MainContext::default().spawn_local(async move {
                match cb.read_text_future().await {
                    Ok(Some(txt)) if !txt.trim().is_empty() => {
                        c2.daemon.fire_rpc(
                            "bot.resolveTakeover",
                            json!({
                                "conversationId": cid2,
                                "bubbleId": bid2,
                                "handoffValue": txt.trim(),
                            }),
                        );
                        c2.show_toast(t("已加密回传凭证并交回给助手", "Sent token via E2EE & handed back"));
                        if let Some(w) = w2.upgrade() {
                            w.close();
                        }
                    }
                    _ => {
                        c2.show_toast(t("剪贴板为空，请先复制密钥或回调链接", "Clipboard is empty; copy key or callback link first"));
                    }
                }
            });
        });
        top_row.append(&paste_token_btn);
    }

    let handback_btn = Button::with_label(t("继续", "Continue"));
    handback_btn.add_css_class("milo-primary-btn");
    handback_btn.set_valign(Align::Center);
    {
        let c_hb = ctrl.clone();
        let cid_hb = conv_id.to_string();
        let bid_hb = bubble_id.to_string();
        let sid_hb = session_id.to_string();
        let win_hb = win.downgrade();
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
            if let Some(w) = win_hb.upgrade() {
                w.close();
            }
        });
    }
    top_row.append(&handback_btn);
    root.append(&top_row);

    // Navigation Bar
    let nav_row = GtkBox::new(Orientation::Horizontal, 6);
    nav_row.set_valign(Align::Center);
    let back_btn = Button::new();
    back_btn.add_css_class("milo-icon-btn");
    back_btn.set_valign(Align::Center);
    back_btn.set_tooltip_text(Some(t("后退", "Back")));
    back_btn.set_child(Some(&icon_widget(MiloIcon::ArrowLeft, 15, None, 1.9)));
    let fwd_btn = Button::new();
    fwd_btn.add_css_class("milo-icon-btn");
    fwd_btn.set_valign(Align::Center);
    fwd_btn.set_tooltip_text(Some(t("前进", "Forward")));
    fwd_btn.set_child(Some(&icon_widget(MiloIcon::ChevronRight, 15, None, 1.9)));
    let reload_btn = Button::new();
    reload_btn.add_css_class("milo-icon-btn");
    reload_btn.set_valign(Align::Center);
    reload_btn.set_tooltip_text(Some(t("刷新页面", "Reload")));
    reload_btn.set_child(Some(&icon_widget(MiloIcon::Refresh, 15, None, 1.9)));
    let addr_entry = Entry::new();
    addr_entry.add_css_class("milo-entry");
    addr_entry.set_hexpand(true);
    addr_entry.set_valign(Align::Center);
    addr_entry.set_placeholder_text(Some(t("输入网址或搜索…", "Enter URL or search…")));
    if !is_blank_or_init_browser_url(initial_url) {
        addr_entry.set_text(initial_url);
    }
    let go_btn = Button::with_label(t("前往", "Go"));
    go_btn.add_css_class("milo-chip-btn");
    go_btn.set_valign(Align::Center);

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

    // Live Canvas Picture + Click / Drag / Scroll / Direct Key Controllers
    let pic = Picture::new();
    pic.set_content_fit(ContentFit::Contain);
    pic.set_hexpand(true);
    pic.set_vexpand(true);
    pic.set_focusable(true);
    pic.set_can_focus(true);
    pic.set_size_request(390, 560);
    if let Some(b64) = preview_b64 {
        if let Some(tex) = decode_base64_texture(b64) {
            pic.set_paintable(Some(&tex));
        }
    }

    let vp_size: Rc<RefCell<(f64, f64)>> = Rc::new(RefCell::new((390.0, 780.0)));
    let drag_active: Rc<RefCell<bool>> = Rc::new(RefCell::new(false));
    let drag_start_xy: Rc<RefCell<(f64, f64)>> = Rc::new(RefCell::new((0.0, 0.0)));
    let hover_norm: Rc<RefCell<(f64, f64)>> = Rc::new(RefCell::new((0.5, 0.5)));

    let map_widget_to_norm = {
        let pic_m = pic.clone();
        let vp_m = vp_size.clone();
        Rc::new(move |wx: f64, wy: f64| -> Option<(f64, f64)> {
            let ww = pic_m.width().max(1) as f64;
            let wh = pic_m.height().max(1) as f64;
            let (mut vw, mut vh) = *vp_m.borrow();
            if let Some(paintable) = pic_m.paintable() {
                let pw = paintable.intrinsic_width();
                let ph = paintable.intrinsic_height();
                if pw > 1 && ph > 1 {
                    vw = pw as f64;
                    vh = ph as f64;
                }
            }
            Some(compute_contained_browser_norm(wx, wy, ww, wh, vw, vh))
        })
    };

    // Track pointer hover position so mouseWheel / touchpad scrolling targets the exact inner scroll container
    {
        let motion = EventControllerMotion::new();
        let map_hv = map_widget_to_norm.clone();
        let hv_slot = hover_norm.clone();
        motion.connect_motion(move |_, x, y| {
            if let Some(norm) = map_hv(x, y) {
                *hv_slot.borrow_mut() = norm;
            }
        });
        pic.add_controller(motion);
    }

    // Direct hardware keyboard forwarding when canvas holds focus (Backspace, Enter, Delete, Tab, Arrows, Ctrl+V, characters)
    {
        let key_ctrl = EventControllerKey::new();
        let c_key = ctrl.clone();
        let sid_key = session_id.to_string();
        let pic_clip = pic.clone();
        key_ctrl.connect_key_pressed(move |_, keyval, _, state| {
            let ctrl_down = state.contains(gdk::ModifierType::CONTROL_MASK);
            let alt_down = state.contains(gdk::ModifierType::ALT_MASK);
            if ctrl_down && !alt_down {
                if keyval == gdk::Key::v || keyval == gdk::Key::V {
                    let cb = pic_clip.clipboard();
                    let c_paste = c_key.clone();
                    let sid_paste = sid_key.clone();
                    glib::MainContext::default().spawn_local(async move {
                        if let Ok(Some(txt)) = cb.read_text_future().await {
                            let s = txt.to_string();
                            if !s.is_empty() {
                                c_paste.daemon.send_transient_rpc(
                                    "browser.takeover.input",
                                    json!({ "sessionId": sid_paste, "action": "paste", "text": s }),
                                );
                            }
                        }
                    });
                    return glib::Propagation::Stop;
                }
                return glib::Propagation::Proceed;
            }
            let named = match keyval {
                gdk::Key::BackSpace => Some("Backspace"),
                gdk::Key::Delete | gdk::Key::KP_Delete => Some("Delete"),
                gdk::Key::Return | gdk::Key::KP_Enter => Some("Enter"),
                gdk::Key::Tab | gdk::Key::ISO_Left_Tab => Some("Tab"),
                gdk::Key::Escape => Some("Escape"),
                gdk::Key::Up | gdk::Key::KP_Up => Some("ArrowUp"),
                gdk::Key::Down | gdk::Key::KP_Down => Some("ArrowDown"),
                gdk::Key::Left | gdk::Key::KP_Left => Some("ArrowLeft"),
                gdk::Key::Right | gdk::Key::KP_Right => Some("ArrowRight"),
                _ => None,
            };
            if let Some(k) = named {
                c_key.daemon.send_transient_rpc(
                    "browser.takeover.input",
                    json!({ "sessionId": sid_key, "action": "key", "key": k }),
                );
                return glib::Propagation::Stop;
            }
            if !alt_down {
                if let Some(ch) = keyval.to_unicode() {
                    if !ch.is_control() {
                        c_key.daemon.send_transient_rpc(
                            "browser.takeover.input",
                            json!({ "sessionId": sid_key, "action": "text", "text": ch.to_string() }),
                        );
                        return glib::Propagation::Stop;
                    }
                }
            }
            glib::Propagation::Proceed
        });
        pic.add_controller(key_ctrl);
    }

    // Unified single-controller pointer gesture:
    // - Movement < 8.0px -> atomic "tap" + grab keyboard focus (eliminates GestureClick vs GestureDrag race)
    // - Movement >= 8.0px -> "touchStart" / "touchMove" / "touchEnd" (CAPTCHA sliders & mobile touch drags)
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
            if !*da2.borrow() && ox.hypot(oy) < 8.0 {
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
        let pic_focus = pic.clone();
        drag.connect_drag_end(move |_, ox, oy| {
            let (sx, sy) = *ds3.borrow();
            let was_drag = *da3.borrow();
            *da3.borrow_mut() = false;
            let _ = pic_focus.grab_focus();
            if was_drag {
                if let Some((nx, ny)) = map_de(sx + ox, sy + oy) {
                    c_de.daemon.send_transient_rpc(
                        "browser.takeover.input",
                        json!({ "sessionId": sid_de, "action": "touchEnd", "x": nx, "y": ny }),
                    );
                }
            } else if ox.hypot(oy) < 8.0 {
                if let Some((nx, ny)) = map_de(sx + ox, sy + oy) {
                    c_de.daemon.send_transient_rpc(
                        "browser.takeover.input",
                        json!({ "sessionId": sid_de, "action": "tap", "x": nx, "y": ny }),
                    );
                }
            }
        });
        let c_dc = ctrl.clone();
        let sid_dc = session_id.to_string();
        let map_dc = map_widget_to_norm.clone();
        let da4 = drag_active.clone();
        let ds4 = drag_start_xy.clone();
        drag.connect_cancel(move |_, _| {
            if *da4.borrow() {
                *da4.borrow_mut() = false;
                let (sx, sy) = *ds4.borrow();
                if let Some((nx, ny)) = map_dc(sx, sy) {
                    c_dc.daemon.send_transient_rpc(
                        "browser.takeover.input",
                        json!({ "sessionId": sid_dc, "action": "touchCancel", "x": nx, "y": ny }),
                    );
                }
            }
        });
        pic.add_controller(drag);
    }

    // Mouse wheel / touchpad scroll (leading-edge 0ms + 8ms 120Hz trailing coalescer)
    {
        let scroll = EventControllerScroll::new(EventControllerScrollFlags::BOTH_AXES);
        let c_sc = ctrl.clone();
        let sid_sc = session_id.to_string();
        let hv_sc = hover_norm.clone();
        let acc_scroll: Rc<RefCell<(f64, f64, bool)>> = Rc::new(RefCell::new((0.0, 0.0, false)));
        let last_flush = Rc::new(RefCell::new(std::time::Instant::now() - std::time::Duration::from_millis(20)));
        scroll.connect_scroll(move |_, dx, dy| {
            let add_dx = dx * 48.0;
            let add_dy = dy * 64.0;
            let (hx, hy) = *hv_sc.borrow();
            let now = std::time::Instant::now();
            let can_lead = {
                let st = acc_scroll.borrow();
                !st.2 && st.0.abs() < 0.01 && st.1.abs() < 0.01 && now.duration_since(*last_flush.borrow()).as_millis() >= 8
            };
            if can_lead {
                *last_flush.borrow_mut() = now;
                c_sc.daemon.send_transient_rpc(
                    "browser.takeover.input",
                    json!({
                        "sessionId": sid_sc,
                        "action": "scroll",
                        "x": hx,
                        "y": hy,
                        "deltaX": add_dx,
                        "deltaY": add_dy,
                    }),
                );
                return glib::Propagation::Stop;
            }
            let should_arm = {
                let mut st = acc_scroll.borrow_mut();
                st.0 += add_dx;
                st.1 += add_dy;
                if st.2 {
                    false
                } else {
                    st.2 = true;
                    true
                }
            };
            if should_arm {
                let acc2 = acc_scroll.clone();
                let lf2 = last_flush.clone();
                let c2 = c_sc.clone();
                let sid2 = sid_sc.clone();
                let hv2 = hv_sc.clone();
                glib::timeout_add_local_once(std::time::Duration::from_millis(8), move || {
                    let (fdx, fdy) = {
                        let mut st = acc2.borrow_mut();
                        let out = (st.0, st.1);
                        *st = (0.0, 0.0, false);
                        out
                    };
                    if fdx.abs() > 0.05 || fdy.abs() > 0.05 {
                        let (tx, ty) = *hv2.borrow();
                        *lf2.borrow_mut() = std::time::Instant::now();
                        c2.daemon.send_transient_rpc(
                            "browser.takeover.input",
                            json!({
                                "sessionId": sid2,
                                "action": "scroll",
                                "x": tx,
                                "y": ty,
                                "deltaX": fdx,
                                "deltaY": fdy,
                            }),
                        );
                    }
                });
            }
            glib::Propagation::Stop
        });
        pic.add_controller(scroll);
    }
    root.append(&pic);

    // Bottom Text / Key Input Row
    let input_row = GtkBox::new(Orientation::Horizontal, 6);
    input_row.set_valign(Align::Center);
    let txt_entry = Entry::new();
    txt_entry.add_css_class("milo-entry");
    txt_entry.set_hexpand(true);
    txt_entry.set_valign(Align::Center);
    txt_entry.set_placeholder_text(Some(t("输入文字…", "Type text…")));
    let type_btn = Button::with_label(t("填入", "Type"));
    type_btn.add_css_class("milo-chip-btn");
    type_btn.set_valign(Align::Center);
    let bksp_btn = Button::with_label("⌫");
    bksp_btn.add_css_class("milo-chip-btn");
    bksp_btn.set_valign(Align::Center);
    let enter_btn = Button::with_label("↵");
    enter_btn.add_css_class("milo-primary-btn");
    enter_btn.set_valign(Align::Center);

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
            if let Some(ref raw) = ev.raw_jpeg {
                if let Some(tex) = decode_raw_jpeg_texture(raw) {
                    pic_ev.set_paintable(Some(&tex));
                }
            } else if !ev.data.is_empty() {
                if let Some(tex) = decode_base64_texture(&ev.data) {
                    pic_ev.set_paintable(Some(&tex));
                }
            }
            if !is_blank_or_init_browser_url(&ev.page_url) {
                sub_ev.set_text(&ev.page_url);
                if !ae_ev.has_focus() {
                    ae_ev.set_text(&ev.page_url);
                }
            }
        }))
    };

    {
        let ws_cfg = ctrl.daemon.current_config();
        let is_local_ws = url::Url::parse(&ws_cfg.ws_url)
            .ok()
            .map(|u| crate::daemon::is_loopback_host(u.host_str()))
            .unwrap_or(false);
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
                "transportHint": if is_local_ws { "lan" } else { "fast" },
                "binaryFrames": true,
            }),
            18,
        );
        let pic_att = pic.clone();
        let sub_att = url_sub.clone();
        let ae_att = addr_entry.clone();
        let vp_att = vp_size.clone();
        let c_err = ctrl.clone();
        glib::MainContext::default().spawn_local(async move {
            match rx_att.await {
                Ok(Ok(res)) => {
                    let vw = res.get("viewportWidth").and_then(|v| v.as_i64()).unwrap_or(390);
                    let vh = res.get("viewportHeight").and_then(|v| v.as_i64()).unwrap_or(780);
                    *vp_att.borrow_mut() = (vw as f64, vh as f64);
                    if let Some(b64) = res.get("frameBase64").and_then(|v| v.as_str()) {
                        if let Some(tex) = decode_base64_texture(b64) {
                            pic_att.set_paintable(Some(&tex));
                        }
                    }
                    if let Some(u) = res.get("pageUrl").and_then(|v| v.as_str()) {
                        if !is_blank_or_init_browser_url(u) {
                            sub_att.set_text(u);
                            if !ae_att.has_focus() {
                                ae_att.set_text(u);
                            }
                        }
                    }
                }
                Ok(Err(e)) => {
                    let msg = format!("{}{e}", t("实时浏览器连接失败：", "Live browser attach failed: "));
                    sub_att.set_text(&msg);
                    c_err.show_toast(&msg);
                }
                Err(_) => {
                    sub_att.set_text(t("实时浏览器连接已中断", "Live browser connection interrupted"));
                }
            }
        });

        // First-frame auto-heal watchdog at +1.4s in case cold X11 Chrome boot raced initial attach
        let win_wd = win.downgrade();
        let pic_wd = pic.clone();
        let c_wd = ctrl.clone();
        let sid_wd = session_id.to_string();
        let url_wd = initial_url.to_string();
        let hint_wd = if is_local_ws { "lan" } else { "fast" };
        glib::timeout_add_local_once(std::time::Duration::from_millis(1400), move || {
            if win_wd.upgrade().is_none() || pic_wd.paintable().is_some() {
                return;
            }
            c_wd.daemon.fire_rpc(
                "browser.takeover.attach",
                json!({
                    "sessionId": sid_wd,
                    "mode": "fullscreen",
                    "url": url_wd,
                    "viewportMode": "MOBILE",
                    "width": 390,
                    "height": 780,
                    "controlMode": "USER",
                    "transportHint": hint_wd,
                    "binaryFrames": true,
                }),
            );
        });
    }

    {
        let c_cl = ctrl.clone();
        let sid_cl = session_id.to_string();
        let da_cl = drag_active.clone();
        win.connect_close_request(move |_| {
            c_cl.unregister_browser_listener(listener_id);
            if *da_cl.borrow() {
                *da_cl.borrow_mut() = false;
                c_cl.daemon.send_transient_rpc(
                    "browser.takeover.input",
                    json!({ "sessionId": sid_cl, "action": "touchCancel", "x": 0.5, "y": 0.5 }),
                );
            }
            c_cl.daemon.send_transient_rpc(
                "browser.takeover.detach",
                json!({ "sessionId": sid_cl }),
            );
            glib::Propagation::Proceed
        });
    }

    win.present();
}

pub(crate) fn compute_contained_browser_norm(
    wx: f64,
    wy: f64,
    widget_w: f64,
    widget_h: f64,
    src_w: f64,
    src_h: f64,
) -> (f64, f64) {
    let ww = widget_w.max(1.0);
    let wh = widget_h.max(1.0);
    let src_ratio = (src_w.max(1.0) / src_h.max(1.0)).max(0.1);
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
    (nx, ny)
}

pub(crate) fn apply_legacy_question_selection(
    cv: &mut BotConversation,
    bubble_id: &str,
    option: &str,
    is_connected: bool,
) {
    if cv.run_state == "QUESTION_PENDING" {
        cv.run_state = "IDLE".to_string();
    }
    if !is_connected {
        cv.message_seq = cv.message_seq.saturating_add(1);
    }
    for m in &mut cv.messages {
        if m.id == bubble_id {
            if let Some(ref mut card) = m.question_card {
                card.selected_option = Some(option.to_string());
            }
        }
    }
    for tp in &mut cv.topics {
        for m in &mut tp.messages {
            if m.id == bubble_id {
                if let Some(ref mut card) = m.question_card {
                    card.selected_option = Some(option.to_string());
                }
            }
        }
    }
    for sc in &mut cv.side_chats {
        for m in &mut sc.messages {
            if m.id == bubble_id {
                if let Some(ref mut card) = m.question_card {
                    card.selected_option = Some(option.to_string());
                }
            }
        }
    }
}

#[cfg(test)]
mod browser_url_tests {
    use super::{
        apply_legacy_question_selection, can_stop_bot, compute_contained_browser_norm,
        is_blank_or_init_browser_url,
    };
    use crate::models::{BotChatBubble, BotConversation, BotQuestionCard};

    #[test]
    fn contained_browser_norm_maps_letterboxed_and_pillarboxed_points_accurately() {
        let (nx_center, ny_center) = compute_contained_browser_norm(250.0, 390.0, 500.0, 780.0, 390.0, 780.0);
        assert!((nx_center - 0.5).abs() < 1e-6);
        assert!((ny_center - 0.5).abs() < 1e-6);

        let (nx_right_edge, _) = compute_contained_browser_norm(55.0 + 390.0, 100.0, 500.0, 780.0, 390.0, 780.0);
        assert!((nx_right_edge - 1.0).abs() < 1e-6);
    }

    #[test]
    fn stop_available_while_awaiting_approval() {
        assert!(can_stop_bot("APPROVAL_PAUSED"));
        assert!(can_stop_bot("RUNNING"));
        assert!(!can_stop_bot("IDLE"));
    }

    #[test]
    fn blank_and_x11_init_data_urls_are_filtered() {
        assert!(is_blank_or_init_browser_url(""));
        assert!(is_blank_or_init_browser_url("about:blank"));
        assert!(is_blank_or_init_browser_url(
            "data:text/html,<html><head><title>MILO_X11_TAB_1</title></head><body></body></html>"
        ));
        assert!(!is_blank_or_init_browser_url("https://app.monid.ai/access/api-keys"));
    }

    #[test]
    fn legacy_answer_question_only_increments_message_seq_when_offline() {
        let mut conv = BotConversation {
            id: "bconv_q".into(),
            run_state: "QUESTION_PENDING".into(),
            message_seq: 10,
            messages: vec![BotChatBubble {
                id: "bb_q".into(),
                question_card: Some(BotQuestionCard {
                    question: "Which mode?".into(),
                    options: vec!["Fast".into(), "Deep".into()],
                    selected_option: None,
                    ..Default::default()
                }),
                ..Default::default()
            }],
            ..Default::default()
        };

        // Connected: must NOT pre-bump message_seq ahead of daemon
        apply_legacy_question_selection(&mut conv, "bb_q", "Fast", true);
        assert_eq!(conv.run_state, "IDLE");
        assert_eq!(conv.message_seq, 10);
        assert_eq!(
            conv.messages[0].question_card.as_ref().and_then(|q| q.selected_option.as_deref()),
            Some("Fast")
        );

        // Offline: increments message_seq so local mutation carries newer seq
        apply_legacy_question_selection(&mut conv, "bb_q", "Deep", false);
        assert_eq!(conv.message_seq, 11);
        assert_eq!(
            conv.messages[0].question_card.as_ref().and_then(|q| q.selected_option.as_deref()),
            Some("Deep")
        );
    }
}
