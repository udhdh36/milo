use crate::greeting::{self, EmptyChatGreeting};
use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{brand_emblem_widget, icon_widget, provider_icon_widget, ring_gauge_widget, MiloIcon};
use crate::markdown::{
    inline_to_pango_for_surface, make_rich_label, render_markdown_box, StreamingInkLabelAnimator,
};
use crate::models::*;
use crate::state::{
    build_timeline_segments, compute_anchored_stream_follow_delta,
    compute_model_list_target_height, compute_send_stage_spacer_height,
    compute_send_stage_target_y, compute_viewport_shrink_scroll_y, effective_step_status,
    effective_tool_kind, format_step_duration, process_steps_live_sig,
    resolve_bottom_streaming_hint, resolve_effective_process_expanded,
    resolve_streaming_assistant_id, select_turn_anchor_index,
    should_full_pin_to_bottom_on_incremental, should_scroll_to_bottom_on_refresh,
    step_action_title, step_model_popover_height_spring, step_target_text, summarize_tool_group,
    summarize_unified_trace, AppState, TimelineSegment,
};
use crate::ui::projects_tasks;
use crate::ui::sidebar::open_confirm_dialog;
use crate::ui::{
    attach_file_drop_target, build_message_attachments_widget, clear_box,
    open_multi_attachment_dialog, populate_staged_attachments_slot, wrap_clamped_column,
    AppController,
};
use gtk4::gdk;
use gtk4::gio;
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, EventControllerKey, EventControllerScroll,
    EventControllerScrollFlags, Label, Orientation, Overlay, Popover, Revealer,
    RevealerTransitionType, ScrolledWindow, Stack, StackTransitionType, TextView, WrapMode,
};
use serde_json::json;
use std::cell::{Cell, RefCell};
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::rc::Rc;
use std::sync::OnceLock;
use std::time::{Duration, Instant};

/// O(1) edge signature for streaming strings (hashes byte length + up to 16 head & 16 tail bytes).
#[inline]
pub(crate) fn fast_str_edge_sig(s: &str) -> u64 {
    let b = s.as_bytes();
    let mut h = DefaultHasher::new();
    b.len().hash(&mut h);
    let head_len = b.len().min(16);
    b[..head_len].hash(&mut h);
    if b.len() > 16 {
        b[b.len() - 16..].hash(&mut h);
    }
    h.finish()
}

/// Breathing live indicator dot driven by CSS `@keyframes milo-breathe` (`.milo-live-dot`).
pub fn make_live_dot() -> GtkBox {
    let dot = GtkBox::new(Orientation::Horizontal, 0);
    dot.add_css_class("milo-live-dot");
    dot.set_halign(Align::Center);
    dot.set_valign(Align::Center);
    dot
}

fn shimmer_clock_origin() -> Instant {
    static ORIGIN: OnceLock<Instant> = OnceLock::new();
    *ORIGIN.get_or_init(Instant::now)
}

/// Attaches a Quiet-Luxury left-to-right monochrome silk shimmer wave (`2.8s` sweep)
/// driven by GTK4's frame clock (`add_tick_callback`), matching Android/iOS/macOS 1:1.
/// Respects `gtk-enable-animations` and automatically stops when the label unmounts.
pub fn attach_shimmer_animation(label: &Label, is_dark: bool) {
    let reduce_motion = gtk4::Settings::default()
        .is_some_and(|s| !s.is_gtk_enable_animations());
    let text_now = label.text();
    if reduce_motion {
        let (base, _, _) = crate::theme::shimmer_gray_stops(is_dark);
        let c16 = (base as u16) * 257;
        let attrs = pango::AttrList::new();
        let mut attr = pango::AttrColor::new_foreground(c16, c16, c16);
        attr.set_start_index(0);
        attr.set_end_index(text_now.len() as u32);
        attrs.insert(attr);
        label.set_attributes(Some(&attrs));
        return;
    }

    let origin = shimmer_clock_origin();
    let initial_phase = crate::theme::shimmer_phase(origin.elapsed().as_secs_f64());
    let initial_attrs =
        crate::theme::build_shimmer_pango_attrs(&text_now, 160.0, initial_phase, is_dark);
    label.set_attributes(Some(&initial_attrs));

    label.add_tick_callback(move |lbl, _clock| {
        if lbl.root().is_none() {
            return glib::ControlFlow::Break;
        }
        if !lbl.is_mapped() {
            return glib::ControlFlow::Continue;
        }
        let txt = lbl.text();
        if txt.is_empty() {
            return glib::ControlFlow::Continue;
        }
        let phase = crate::theme::shimmer_phase(origin.elapsed().as_secs_f64());
        let width_px = (lbl.width().max(48)) as f64;
        let attrs = crate::theme::build_shimmer_pango_attrs(&txt, width_px, phase, is_dark);
        lbl.set_attributes(Some(&attrs));
        glib::ControlFlow::Continue
    });
}

/// Calm inline status row pairing a breathing dot with a left-to-right silk shimmering label.
pub fn make_live_streaming_status_row(hint: &str, is_dark: bool) -> GtkBox {
    let row = GtkBox::new(Orientation::Horizontal, 8);
    row.set_valign(Align::Center);
    row.append(&make_live_dot());
    let lbl = Label::new(Some(hint));
    lbl.add_css_class("milo-secondary");
    lbl.set_xalign(0.0);
    lbl.set_valign(Align::Center);
    lbl.set_ellipsize(pango::EllipsizeMode::End);
    attach_shimmer_animation(&lbl, is_dark);
    row.append(&lbl);
    row
}

struct LiveStreamTarget {
    session_id: String,
    message_id: String,
    body_lbl: Label,
    body_ink: StreamingInkLabelAnimator,
    think_lbl: Option<Label>,
    think_ink: Option<StreamingInkLabelAnimator>,
    expected_steps_sig: u64,
    text_offset: usize,
    last_text_len: Cell<usize>,
    last_text_edge: Cell<u64>,
    last_thinking_len: Cell<usize>,
    last_thinking_edge: Cell<u64>,
}

struct RenderedChatRow {
    msg_id: String,
    is_user: bool,
    fingerprint: u64,
    widget: GtkBox,
}

struct ChatSessionRenderMeta {
    id: String,
    provider_name: String,
    model_name: String,
    is_read_only: bool,
    regeneratable_ids: std::collections::HashSet<String>,
}

pub(crate) fn can_submit_composer(
    connected: bool,
    is_locked: bool,
    is_archived: bool,
    text: &str,
    attachments: &[Attachment],
) -> Result<(), &'static str> {
    if is_locked || is_archived {
        return Err("read_only");
    }
    if text.trim().is_empty() && attachments.is_empty() {
        return Err("empty");
    }
    if AppState::has_failed_attachments(attachments) {
        return Err("failed_attachments");
    }
    if AppState::has_uploading_attachments(attachments) {
        return Err("uploading_attachments");
    }
    if !connected {
        return Err("not_connected");
    }
    Ok(())
}

pub(crate) fn restore_failed_draft_without_overwriting(current_draft: &str, failed_text: &str) -> String {
    if current_draft.trim().is_empty() {
        failed_text.to_string()
    } else {
        current_draft.to_string()
    }
}

fn queue_action_accepted(result: &serde_json::Value, promote: bool) -> bool {
    result[if promote { "promoted" } else { "removed" }].as_bool() == Some(true)
}

fn change_chat_queue(ctrl: &Rc<AppController>, sid: &str, prompt_id: &str, promote: bool) {
    if !ctrl.daemon.is_connected() {
        ctrl.show_toast(t("未连接电脑，队列未更改，请重新连接", "Reconnect to the computer to change the queue."));
        return;
    }
    let method = if promote { "chat.queuePromoteSteer" } else { "chat.queueRemove" };
    let rx = ctrl.daemon.call_rpc_future(method, json!({ "sessionId": sid, "promptId": prompt_id }), 15);
    let c = ctrl.clone();
    glib::MainContext::default().spawn_local(async move {
        if !matches!(rx.await, Ok(Ok(result)) if queue_action_accepted(&result, promote)) {
            c.show_toast(t("未能确认操作，请检查最新队列", "Action unconfirmed. Check the latest queue."));
        }
    });
}

pub(crate) fn can_regenerate_assistant_message(sess: &ChatSession, assistant_msg_id: &str) -> bool {
    if sess.is_locked || sess.is_archived || sess.messages.is_empty() {
        return false;
    }
    let Some(t_idx) = sess
        .messages
        .iter()
        .position(|m| m.id == assistant_msg_id && !m.is_user)
    else {
        return false;
    };
    if t_idx == 0 {
        return false;
    }
    let Some(prev_user) = sess.messages[..t_idx].iter().rev().find(|m| m.is_user) else {
        return false;
    };
    !prev_user.text.trim().is_empty() || !prev_user.attachments.is_empty()
}

pub(crate) fn format_standalone_code_snippet_markdown(msg: &ChatMessage) -> Option<String> {
    let raw = msg.code_snippet.as_deref()?;
    if raw.trim().is_empty() {
        return None;
    }
    let lang = msg.code_language.as_deref().unwrap_or("").trim();
    Some(format!("```{}\n{}\n```", lang, raw))
}

pub(crate) fn full_copy_text_for_message(msg: &ChatMessage) -> String {
    let Some(fenced) = format_standalone_code_snippet_markdown(msg) else {
        return msg.text.clone();
    };
    if msg.text.trim().is_empty() {
        fenced
    } else {
        format!("{}\n\n{}", msg.text, fenced)
    }
}

#[allow(clippy::too_many_arguments)]
fn chat_message_fingerprint(
    msg: &ChatMessage,
    default_provider: &str,
    default_model: &str,
    is_streaming: bool,
    is_read_only: bool,
    can_regenerate: bool,
    pal: &crate::theme::MiloPalette,
    font_scale: ChatFontScale,
) -> u64 {
    let mut h = DefaultHasher::new();
    can_regenerate.hash(&mut h);
    msg.id.hash(&mut h);
    msg.is_user.hash(&mut h);
    msg.text.hash(&mut h);
    msg.code_snippet.hash(&mut h);
    msg.code_language.hash(&mut h);
    msg.thinking_text.hash(&mut h);
    msg.timestamp.hash(&mut h);
    msg.provider_name
        .as_deref()
        .filter(|s| !s.is_empty())
        .unwrap_or(default_provider)
        .hash(&mut h);
    msg.model_name
        .as_deref()
        .filter(|s| !s.is_empty())
        .unwrap_or(default_model)
        .hash(&mut h);
    msg.effort_label.hash(&mut h);
    is_streaming.hash(&mut h);
    is_read_only.hash(&mut h);
    can_regenerate.hash(&mut h);
    pal.is_dark.hash(&mut h);
    pal.accent.hash(&mut h);
    pal.user_bubble.hash(&mut h);
    std::mem::discriminant(&font_scale).hash(&mut h);
    is_english().hash(&mut h);

    msg.process_steps.len().hash(&mut h);
    for st in &msg.process_steps {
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
        st.after_text_offset.hash(&mut h);
    }

    msg.attachments.len().hash(&mut h);
    for att in &msg.attachments {
        att.id.hash(&mut h);
        att.kind.hash(&mut h);
        att.name.hash(&mut h);
        att.remote_path.hash(&mut h);
        att.uri_string.hash(&mut h);
        att.mime_type.hash(&mut h);
        att.size_bytes.hash(&mut h);
        std::mem::discriminant(&att.upload_status).hash(&mut h);
    }

    if let Some(ref card) = msg.approval_card {
        card.id.hash(&mut h);
        card.title.hash(&mut h);
        card.command_preview.hash(&mut h);
        card.decision.hash(&mut h);
    }
    if let Some(ref diff) = msg.run_diff_card {
        diff.files.len().hash(&mut h);
        for f in &diff.files {
            f.path.hash(&mut h);
            f.additions.hash(&mut h);
            f.deletions.hash(&mut h);
            f.diff_snippet.hash(&mut h);
        }
    }
    h.finish()
}

fn mutate_live_session(ctrl: &Rc<AppController>, session_id: &str, f: impl FnOnce(&mut ChatSession)) {
    let live = ctrl
        .state
        .borrow()
        .sessions
        .iter()
        .find(|s| s.id == session_id)
        .cloned();
    if let Some(mut s) = live {
        f(&mut s);
        ctrl.upsert_session(s);
    }
}

pub struct ChatWorkspaceView {
    pub root: GtkBox,
    header_slot: GtkBox,
    scrolled: ScrolledWindow,
    messages_box: GtkBox,
    send_stage_spacer: GtkBox,
    queued_slot: GtkBox,
    readonly_revealer: Revealer,
    readonly_banner: GtkBox,
    edit_revealer: Revealer,
    attachments_scroll: ScrolledWindow,
    attachments_slot: GtkBox,
    composer_controls_slot: GtkBox,
    composer_tv: TextView,
    placeholder_lbl: Label,
    send_btn_slot: GtkBox,
    send_btn_ref: RefCell<Option<Button>>,
    model_btn_ref: RefCell<Option<Button>>,
    slash_box: GtkBox,

    /// Active live streaming label handles with O(1) thinking/text change tracking
    live_stream_target: RefCell<Option<LiveStreamTarget>>,
    rendered_rows: RefCell<Vec<RenderedChatRow>>,
    editing_msg_id: RefCell<Option<String>>,
    pre_edit_draft: RefCell<Option<String>>,
    in_preedit: Cell<bool>,
    slash_hits: RefCell<Vec<String>>,
    slash_selected_idx: Cell<usize>,
    last_rendered_session_id: RefCell<String>,
    last_scroll_session_id: RefCell<String>,
    last_message_count: Cell<usize>,
    user_scrolled_up: Cell<bool>,
    last_scroll_value: Cell<f64>,
    last_page_size: Cell<f64>,
    pin_latch_active: Cell<bool>,
    pin_latch_anchored: Cell<bool>,
    pin_latch_deadline: Cell<Instant>,
    scroll_idle_pending: Rc<Cell<bool>>,
    scroll_expire_pending: Rc<Cell<bool>>,
    programmatic_scroll: Cell<bool>,
    send_stage_user_msg_id: RefCell<Option<String>>,
    needs_send_stage_glide: Cell<bool>,
    send_stage_glide_gen: Cell<u64>,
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
        messages_box.set_hexpand(true);
        messages_box.set_vexpand(true);
        let send_stage_spacer = GtkBox::new(Orientation::Vertical, 0);
        send_stage_spacer.set_size_request(-1, 0);
        let feed_column = GtkBox::new(Orientation::Vertical, 0);
        feed_column.set_hexpand(true);
        feed_column.set_vexpand(true);
        feed_column.append(&messages_box);
        feed_column.append(&send_stage_spacer);
        let clamped_messages = wrap_clamped_column(&feed_column, 820, 20);
        clamped_messages.set_vexpand(true);

        let scrolled = ScrolledWindow::new();
        scrolled.set_vexpand(true);
        scrolled.set_hexpand(true);
        scrolled.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
        scrolled.set_child(Some(&clamped_messages));
        root.append(&scrolled);

        // Floating Morph Composer Dock (clamped to the exact same 820px axis as messages)
        let dock_wrap = GtkBox::new(Orientation::Vertical, 6);
        dock_wrap.set_margin_bottom(14);
        dock_wrap.set_margin_top(6);
        dock_wrap.set_hexpand(true);

        let queued_slot = GtkBox::new(Orientation::Vertical, 4);
        dock_wrap.append(&queued_slot);

        let readonly_banner = GtkBox::new(Orientation::Horizontal, 8);
        readonly_banner.add_css_class("milo-card-flat");
        let readonly_revealer = Revealer::new();
        readonly_revealer.set_transition_type(RevealerTransitionType::SlideDown);
        readonly_revealer.set_transition_duration(160);
        readonly_revealer.set_reveal_child(false);
        readonly_revealer.set_child(Some(&readonly_banner));
        dock_wrap.append(&readonly_revealer);

        let slash_box = GtkBox::new(Orientation::Vertical, 2);
        slash_box.set_visible(false);
        dock_wrap.append(&slash_box);

        let composer_shell = GtkBox::new(Orientation::Vertical, 6);
        composer_shell.add_css_class("milo-composer-shell");
        composer_shell.set_hexpand(true);

        let edit_banner = GtkBox::new(Orientation::Horizontal, 8);
        let edit_lbl = Label::new(Some(t(
            "编辑消息 · Enter 重发，Esc 取消",
            "Editing · Enter to resend, Esc to cancel",
        )));
        edit_lbl.add_css_class("milo-badge-accent");
        edit_lbl.set_valign(Align::Center);
        edit_banner.append(&edit_lbl);
        let edit_sp = GtkBox::new(Orientation::Horizontal, 0);
        edit_sp.set_hexpand(true);
        edit_banner.append(&edit_sp);
        let cancel_edit_btn = Button::with_label(t("取消", "Cancel"));
        cancel_edit_btn.add_css_class("milo-chip-btn");
        cancel_edit_btn.set_valign(Align::Center);
        edit_banner.append(&cancel_edit_btn);
        let edit_revealer = Revealer::new();
        edit_revealer.set_transition_type(RevealerTransitionType::SlideDown);
        edit_revealer.set_transition_duration(160);
        edit_revealer.set_reveal_child(false);
        edit_revealer.set_child(Some(&edit_banner));
        composer_shell.append(&edit_revealer);

        let attachments_slot = GtkBox::new(Orientation::Horizontal, 6);
        let attachments_scroll = ScrolledWindow::new();
        attachments_scroll.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
        attachments_scroll.set_propagate_natural_height(true);
        attachments_scroll.set_child(Some(&attachments_slot));
        attachments_scroll.set_visible(false);
        composer_shell.append(&attachments_scroll);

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

        let placeholder_lbl = Label::new(Some(t(
            "输入消息，或 / 命令…",
            "Message Milo, or /…",
        )));
        placeholder_lbl.add_css_class("milo-composer-placeholder");
        placeholder_lbl.set_halign(Align::Start);
        placeholder_lbl.set_valign(Align::Start);
        placeholder_lbl.set_xalign(0.0);
        placeholder_lbl.set_margin_top(4);
        placeholder_lbl.set_margin_start(4);
        placeholder_lbl.set_ellipsize(pango::EllipsizeMode::End);
        placeholder_lbl.set_can_target(false);

        let tv_overlay = Overlay::new();
        tv_overlay.set_child(Some(&tv_scroll));
        tv_overlay.add_overlay(&placeholder_lbl);
        tv_overlay.set_measure_overlay(&placeholder_lbl, false);
        composer_shell.append(&tv_overlay);

        let bottom_row = GtkBox::new(Orientation::Horizontal, 6);
        bottom_row.set_valign(Align::Center);
        let composer_controls_slot = GtkBox::new(Orientation::Horizontal, 6);
        composer_controls_slot.set_hexpand(true);
        composer_controls_slot.set_valign(Align::Center);
        let send_btn_slot = GtkBox::new(Orientation::Horizontal, 4);
        send_btn_slot.set_valign(Align::Center);
        bottom_row.append(&composer_controls_slot);
        bottom_row.append(&send_btn_slot);
        composer_shell.append(&bottom_row);

        dock_wrap.append(&composer_shell);
        let clamped_dock = wrap_clamped_column(&dock_wrap, 820, 20);
        root.append(&clamped_dock);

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
            send_stage_spacer,
            queued_slot,
            readonly_revealer,
            readonly_banner,
            edit_revealer,
            attachments_scroll,
            attachments_slot,
            composer_controls_slot,
            composer_tv: composer_tv.clone(),
            placeholder_lbl: placeholder_lbl.clone(),
            send_btn_slot,
            send_btn_ref: RefCell::new(None),
            model_btn_ref: RefCell::new(None),
            slash_box,
            live_stream_target: RefCell::new(None),
            rendered_rows: RefCell::new(Vec::new()),
            editing_msg_id: RefCell::new(None),
            pre_edit_draft: RefCell::new(None),
            in_preedit: Cell::new(false),
            slash_hits: RefCell::new(Vec::new()),
            slash_selected_idx: Cell::new(0),
            last_rendered_session_id: RefCell::new(String::new()),
            last_scroll_session_id: RefCell::new(String::new()),
            last_message_count: Cell::new(0),
            user_scrolled_up: Cell::new(false),
            pin_latch_active: Cell::new(false),
            pin_latch_anchored: Cell::new(false),
            pin_latch_deadline: Cell::new(Instant::now()),
            scroll_idle_pending: Rc::new(Cell::new(false)),
            scroll_expire_pending: Rc::new(Cell::new(false)),
            programmatic_scroll: Cell::new(false),
            send_stage_user_msg_id: RefCell::new(None),
            needs_send_stage_glide: Cell::new(false),
            send_stage_glide_gen: Cell::new(0),
            empty_greeting: RefCell::new(None),
            was_showing_empty: RefCell::new(false),
            last_greeting_session_id: RefCell::new(String::new()),
            last_scroll_value: Cell::new(0.0),
            last_page_size: Cell::new(0.0),
        });

        let v_cancel = view.clone();
        cancel_edit_btn.connect_clicked(move |_| {
            v_cancel.cancel_edit_mode();
        });

        // Track user upward scrolling & re-pin bottom across multi-pass GTK4 layout / async image loads
        {
            let scroll_ctrl = EventControllerScroll::new(EventControllerScrollFlags::VERTICAL);
            let vw = Rc::downgrade(&view);
            scroll_ctrl.connect_scroll(move |_, _, dy| {
                if dy < -0.01 {
                    if let Some(v) = vw.upgrade() {
                        v.cancel_send_stage_glide();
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
                        // Directional latch: upward scroll ALWAYS detaches auto-scroll immediately
                        // (never undone by `dist < 24.0` on the very next adjustment tick); only
                        // explicit downward scrolling back to the bottom re-attaches.
                        if cur < prev - 0.5 {
                            v.cancel_send_stage_glide();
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
                        v.send_stage_spacer.height_request().max(0) as f64,
                    ) {
                        v.programmatic_scroll.set(true);
                        a.set_value(target);
                        v.last_scroll_value.set(target);
                        v.programmatic_scroll.set(false);
                    }
                }
            });
        }

        // CJK / Dead-key IME preedit tracking: hides placeholder and suppresses Enter/Esc interception during IME composition!
        {
            let v_ime = view.clone();
            composer_tv.connect_preedit_changed(move |tv, preedit| {
                let composing = !preedit.is_empty();
                v_ime.in_preedit.set(composing);
                let buf = tv.buffer();
                let empty = buf.char_count() == 0;
                v_ime.placeholder_lbl.set_visible(empty && !composing);
            });
        }

        // Keyboard handler: Enter sends (when not composing IME), Up/Down/Tab navigate slash menu,
        // Ctrl+V pastes clipboard image/files, Shift+Enter inserts newline, Escape cancels edit/slash.
        let key_ctrl = EventControllerKey::new();
        let v_key = view.clone();
        let c_key = ctrl.clone();
        key_ctrl.connect_key_pressed(move |_, key, _, mods| {
            if v_key.in_preedit.get() {
                return glib::Propagation::Proceed;
            }
            let ctrl_or_meta = mods.contains(gdk::ModifierType::CONTROL_MASK)
                || mods.contains(gdk::ModifierType::META_MASK);
            // Ctrl+V: intercept clipboard image or file list upload before falling back to text paste
            if ctrl_or_meta
                && !mods.contains(gdk::ModifierType::SHIFT_MASK)
                && !mods.contains(gdk::ModifierType::ALT_MASK)
                && matches!(key, gdk::Key::v | gdk::Key::V)
            {
                if v_key.try_paste_clipboard_media(&c_key) {
                    return glib::Propagation::Stop;
                }
                return glib::Propagation::Proceed;
            }
            // Slash menu keyboard navigation
            if v_key.slash_box.is_visible() {
                let count = v_key.slash_hits.borrow().len();
                if count > 0 {
                    match key {
                        gdk::Key::Down => {
                            let next = (v_key.slash_selected_idx.get() + 1) % count;
                            v_key.slash_selected_idx.set(next);
                            let buf = v_key.composer_tv.buffer();
                            let txt = buf.text(&buf.start_iter(), &buf.end_iter(), false);
                            v_key.update_slash_popup(&c_key, &txt);
                            return glib::Propagation::Stop;
                        }
                        gdk::Key::Up => {
                            let cur = v_key.slash_selected_idx.get();
                            let next = if cur == 0 { count - 1 } else { cur - 1 };
                            v_key.slash_selected_idx.set(next);
                            let buf = v_key.composer_tv.buffer();
                            let txt = buf.text(&buf.start_iter(), &buf.end_iter(), false);
                            v_key.update_slash_popup(&c_key, &txt);
                            return glib::Propagation::Stop;
                        }
                        gdk::Key::Tab => {
                            let sel = v_key.slash_selected_idx.get().min(count - 1);
                            if let Some(cmd) = v_key.slash_hits.borrow().get(sel).cloned() {
                                v_key.composer_tv.buffer().set_text(&format!("{cmd} "));
                                v_key.slash_box.set_visible(false);
                                return glib::Propagation::Stop;
                            }
                        }
                        gdk::Key::Return | gdk::Key::KP_Enter
                            if !mods.contains(gdk::ModifierType::SHIFT_MASK)
                                && !mods.contains(gdk::ModifierType::CONTROL_MASK)
                                && !mods.contains(gdk::ModifierType::ALT_MASK) =>
                        {
                            let sel = v_key.slash_selected_idx.get().min(count - 1);
                            if let Some(cmd) = v_key.slash_hits.borrow().get(sel).cloned() {
                                v_key.slash_box.set_visible(false);
                                v_key.composer_tv.buffer().set_text("");
                                v_key.execute_slash_command(&c_key, &cmd, None);
                                return glib::Propagation::Stop;
                            }
                        }
                        _ => {}
                    }
                }
            }
            if (key == gdk::Key::Return || key == gdk::Key::KP_Enter)
                && !mods.contains(gdk::ModifierType::SHIFT_MASK)
                && !mods.contains(gdk::ModifierType::CONTROL_MASK)
                && !mods.contains(gdk::ModifierType::ALT_MASK)
            {
                v_key.send_current_input(&c_key);
                return glib::Propagation::Stop;
            }
            if key == gdk::Key::Escape {
                if v_key.slash_box.is_visible() {
                    v_key.slash_box.set_visible(false);
                    return glib::Propagation::Stop;
                }
                if v_key.editing_msg_id.borrow().is_some() {
                    v_key.cancel_edit_mode();
                    return glib::Propagation::Stop;
                }
            }
            glib::Propagation::Proceed
        });
        composer_tv.add_controller(key_ctrl);

        // Buffer changed -> toggle placeholder, update slash suggestions, send sensitivity & persist draft
        let v_buf = view.clone();
        let c_buf = ctrl.clone();
        composer_tv.buffer().connect_changed(move |buf| {
            let txt = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
            let has_text = !txt.trim().is_empty();
            v_buf
                .placeholder_lbl
                .set_visible(txt.is_empty() && !v_buf.in_preedit.get());
            v_buf.slash_selected_idx.set(0);
            v_buf.update_slash_popup(&c_buf, &txt);
            if v_buf.editing_msg_id.borrow().is_none() {
                if let Some(s) = c_buf.state.borrow_mut().active_session_mut() {
                    s.draft_text = txt;
                }
            }
            v_buf.update_send_sensitivity_with_text(&c_buf, has_text);
        });

        view.refresh_full(ctrl);
        view
    }

    fn cancel_edit_mode(&self) {
        *self.editing_msg_id.borrow_mut() = None;
        self.edit_revealer.set_reveal_child(false);
        let restored = self.pre_edit_draft.borrow_mut().take().unwrap_or_default();
        self.composer_tv.buffer().set_text(&restored);
        self.placeholder_lbl
            .set_visible(restored.is_empty() && !self.in_preedit.get());
    }

    fn update_send_sensitivity(&self, ctrl: &Rc<AppController>) {
        let buf = self.composer_tv.buffer();
        let has_text = !buf
            .text(&buf.start_iter(), &buf.end_iter(), false)
            .trim()
            .is_empty();
        self.update_send_sensitivity_with_text(ctrl, has_text);
    }

    fn update_send_sensitivity_with_text(&self, ctrl: &Rc<AppController>, has_text: bool) {
        let Some(btn) = self.send_btn_ref.borrow().clone() else {
            return;
        };
        let (has_atts, readonly) = {
            let st = ctrl.state.borrow();
            let sid = &st.active_session_id;
            let atts = st
                .staged_attachments
                .get(sid)
                .map(|a| !a.is_empty())
                .unwrap_or(false);
            let ro = st
                .active_session()
                .map(|s| s.is_locked || s.is_archived)
                .unwrap_or(false);
            (atts, ro)
        };
        btn.set_sensitive(!readonly && (has_text || has_atts));
    }

    fn try_paste_clipboard_media(self: &Rc<Self>, ctrl: &Rc<AppController>) -> bool {
        let Some(display) = gdk::Display::default() else {
            return false;
        };
        let clipboard = display.clipboard();
        let formats = clipboard.formats();
        let has_files = formats.contains_type(gdk::FileList::static_type());
        let has_image = formats.contain_mime_type("image/png")
            || formats.contain_mime_type("image/jpeg")
            || formats.contain_mime_type("image/webp")
            || formats.contains_type(gdk::Texture::static_type());

        if has_files {
            let c = ctrl.clone();
            clipboard.read_value_async(
                gdk::FileList::static_type(),
                glib::Priority::DEFAULT,
                gio::Cancellable::NONE,
                move |res| {
                    if let Ok(val) = res {
                        if let Ok(fl) = val.get::<gdk::FileList>() {
                            if c.state.borrow().active_session().is_none() {
                                c.create_new_chat(None);
                            }
                            let sid = c.state.borrow().active_session_id.clone();
                            for f in fl.files() {
                                if let Some(path) = f.path() {
                                    if path.is_file() {
                                        c.start_attachment_upload(false, sid.clone(), path);
                                    }
                                }
                            }
                        }
                    }
                },
            );
            return true;
        }
        if has_image {
            let c = ctrl.clone();
            clipboard.read_texture_async(gio::Cancellable::NONE, move |res| {
                if let Ok(Some(tex)) = res {
                    let dir = dirs::cache_dir()
                        .unwrap_or_else(std::env::temp_dir)
                        .join("milo-desktop")
                        .join("pasted");
                    let _ = std::fs::create_dir_all(&dir);
                    let fname = format!("clipboard_{}.png", uuid::Uuid::new_v4().simple());
                    let path = dir.join(fname);
                    if tex.save_to_png(&path).is_ok() {
                        if c.state.borrow().active_session().is_none() {
                            c.create_new_chat(None);
                        }
                        let sid = c.state.borrow().active_session_id.clone();
                        c.start_attachment_upload(false, sid, path);
                    }
                }
            });
            return true;
        }
        false
    }

    pub fn refresh_full(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        // Restore draft only when switching sessions
        let cur_sid = ctrl.state.borrow().active_session_id.clone();
        let session_changed = *self.last_rendered_session_id.borrow() != cur_sid;
        if session_changed {
            *self.last_rendered_session_id.borrow_mut() = cur_sid.clone();
            *self.editing_msg_id.borrow_mut() = None;
            *self.pre_edit_draft.borrow_mut() = None;
            self.edit_revealer.set_reveal_child(false);
            let draft = ctrl
                .state
                .borrow()
                .active_session()
                .map(|s| s.draft_text.clone())
                .unwrap_or_default();
            self.composer_tv.buffer().set_text(&draft);
            self.placeholder_lbl
                .set_visible(draft.is_empty() && !self.in_preedit.get());
        }

        self.refresh_header(ctrl);
        self.refresh_messages(ctrl, session_changed);
        self.refresh_composer_chrome(ctrl);
    }

    /// Fine-grained refresh for composer chrome (queued prompts, readonly banner, attachments, controls)
    /// without touching the historical message list.
    pub fn refresh_composer_chrome(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        self.refresh_queued_bar(ctrl);
        self.refresh_readonly_banner(ctrl);
        self.refresh_attachments_bar(ctrl);
        self.refresh_composer_controls(ctrl);
        self.update_send_sensitivity(ctrl);
    }

    fn refresh_readonly_banner(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        let sess_meta = ctrl
            .state
            .borrow()
            .active_session()
            .map(|s| (s.id.clone(), s.is_locked, s.is_archived));
        let Some((sess_id, is_locked, is_archived)) = sess_meta else {
            self.readonly_revealer.set_reveal_child(false);
            self.composer_tv.set_editable(true);
            return;
        };
        if !is_locked && !is_archived {
            self.readonly_revealer.set_reveal_child(false);
            self.composer_tv.set_editable(true);
            return;
        }
        clear_box(&self.readonly_banner);
        self.composer_tv.set_editable(false);
        self.readonly_banner.append(&icon_widget(
            if is_locked {
                MiloIcon::Lock
            } else {
                MiloIcon::Archive
            },
            14,
            None,
            1.9,
        ));
        let lbl = Label::new(Some(if is_locked {
            t("已锁定 · 只读", "Locked · Read-only")
        } else {
            t("已归档 · 只读", "Archived · Read-only")
        }));
        lbl.add_css_class("milo-secondary");
        lbl.set_hexpand(true);
        lbl.set_xalign(0.0);
        self.readonly_banner.append(&lbl);

        let unlock_btn = Button::with_label(if is_locked {
            t("解锁", "Unlock")
        } else {
            t("恢复", "Unarchive")
        });
        unlock_btn.add_css_class("milo-chip-btn");
        let c = ctrl.clone();
        unlock_btn.connect_clicked(move |_| {
            mutate_live_session(&c, &sess_id, |s| {
                if is_locked {
                    s.is_locked = false;
                } else {
                    s.is_archived = false;
                }
            });
        });
        self.readonly_banner.append(&unlock_btn);
        self.readonly_revealer.set_reveal_child(true);
    }

    pub fn refresh_header(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.header_slot);
        let bar = GtkBox::new(Orientation::Horizontal, 8);
        bar.add_css_class("milo-topbar");
        bar.set_hexpand(true);

        struct HeaderSessionMeta {
            id: String,
            title: String,
            is_locked: bool,
            is_running: bool,
            worktree_branch: String,
        }
        struct HeaderProjectMeta {
            id: String,
            name: String,
            branch: String,
            path: String,
        }

        let (sess_opt, proj_opt) = {
            let st = ctrl.state.borrow();
            let s = st.active_session().map(|x| HeaderSessionMeta {
                id: x.id.clone(),
                title: x.title.clone(),
                is_locked: x.is_locked,
                is_running: x.is_running,
                worktree_branch: x.worktree_branch.clone(),
            });
            let p = st
                .active_session()
                .and_then(|x| x.project_id.as_deref())
                .and_then(|pid| st.project_by_id(pid))
                .map(|p| HeaderProjectMeta {
                    id: p.id.clone(),
                    name: p.name.clone(),
                    branch: p.branch.clone(),
                    path: p.workspace_path.clone(),
                });
            (s, p)
        };

        if let Some(ref s) = sess_opt {
            if s.is_locked {
                bar.append(&icon_widget(MiloIcon::Lock, 13, None, 1.9));
            }
            let title_str = if s.title.trim().is_empty() {
                t("新对话", "New Chat").to_string()
            } else {
                localize_dynamic(&s.title)
            };
            let title = Label::new(Some(&title_str));
            title.add_css_class("milo-title");
            title.set_ellipsize(pango::EllipsizeMode::End);
            title.set_xalign(0.0);
            title.set_valign(Align::Center);
            bar.append(&title);

            if let Some(ref p) = proj_opt {
                let pb = Button::new();
                pb.add_css_class("milo-chip-btn");
                pb.set_valign(Align::Center);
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
                pl.set_ellipsize(pango::EllipsizeMode::End);
                pl.set_max_width_chars(24);
                pr.append(&pl);
                pb.set_child(Some(&pr));
                pb.set_tooltip_text(Some(&p.path));
                let c_po = ctrl.clone();
                let pid = p.id.clone();
                pb.connect_clicked(move |_| c_po.open_project_overview(&pid));
                bar.append(&pb);
            } else if !s.worktree_branch.is_empty() {
                let br = Label::new(Some(&s.worktree_branch));
                br.add_css_class("milo-badge");
                br.set_valign(Align::Center);
                bar.append(&br);
            }

            if s.is_running {
                let run = Label::new(Some(t("生成中…", "Generating…")));
                run.add_css_class("milo-badge-accent");
                run.set_valign(Align::Center);
                bar.append(&run);
            }
        } else {
            let title = Label::new(Some("Milo"));
            title.add_css_class("milo-title");
            title.set_valign(Align::Center);
            bar.append(&title);
        }

        let spacer = GtkBox::new(Orientation::Horizontal, 0);
        spacer.set_hexpand(true);
        bar.append(&spacer);

        // Quick session actions: Schedule, Fork, Compact, Clear (all using weak pop refs)
        if let Some(s) = sess_opt {
            let more_btn = Button::new();
            more_btn.add_css_class("milo-icon-btn");
            more_btn.set_valign(Align::Center);
            more_btn.set_tooltip_text(Some(t("更多会话操作", "More chat actions")));
            more_btn.set_child(Some(&icon_widget(MiloIcon::MoreDots, 17, None, 2.0)));
            let c_m = ctrl.clone();
            let sid_m = s.id.clone();
            more_btn.connect_clicked(move |btn| {
                let pop = Popover::new();
                pop.connect_closed(|p| p.unparent());
                let box_m = GtkBox::new(Orientation::Vertical, 4);
                box_m.set_width_request(192);

                let b_sched = Button::with_label(t("定时任务", "Schedule Task"));
                b_sched.add_css_class("milo-sidebar-row");
                let cs = c_m.clone();
                let sid_s = sid_m.clone();
                let ps = pop.downgrade();
                b_sched.connect_clicked(move |_| {
                    if let Some(p) = ps.upgrade() {
                        p.popdown();
                    }
                    projects_tasks::open_schedule_form_dialog(&cs, None, Some(sid_s.clone()));
                });
                box_m.append(&b_sched);

                let b_compact = Button::with_label(t("压缩上下文", "Compact Context"));
                b_compact.add_css_class("milo-sidebar-row");
                let cc = c_m.clone();
                let sid_c = sid_m.clone();
                let pc = pop.downgrade();
                b_compact.connect_clicked(move |_| {
                    if let Some(p) = pc.upgrade() {
                        p.popdown();
                    }
                    cc.daemon
                        .fire_rpc("chat.compact", json!({ "sessionId": sid_c }));
                    cc.show_toast(t("正在压缩上下文…", "Compacting context…"));
                });
                box_m.append(&b_compact);

                let b_fork = Button::with_label(t("分叉对话", "Fork Chat"));
                b_fork.add_css_class("milo-sidebar-row");
                let cf = c_m.clone();
                let sid_f = sid_m.clone();
                let pf = pop.downgrade();
                b_fork.connect_clicked(move |_| {
                    if let Some(p) = pf.upgrade() {
                        p.popdown();
                    }
                    cf.daemon
                        .fire_rpc("chat.fork", json!({ "sourceSessionId": sid_f }));
                    cf.show_toast(t("已分叉新对话", "Forked into a new chat"));
                });
                box_m.append(&b_fork);

                let b_clear = Button::with_label(t("清空消息…", "Clear Messages…"));
                b_clear.add_css_class("milo-sidebar-row");
                b_clear.set_sensitive(c_m.state.borrow().can_remove_history(&sid_m));
                let ccl = c_m.clone();
                let sid_cl = sid_m.clone();
                let pcl = pop.downgrade();
                b_clear.connect_clicked(move |_| {
                    if let Some(p) = pcl.upgrade() {
                        p.popdown();
                    }
                    let c_go = ccl.clone();
                    let sid_go = sid_cl.clone();
                    open_confirm_dialog(
                        &ccl,
                        t("确认清空历史消息", "Clear Chat History"),
                        t(
                            "将清空当前对话中的所有历史消息，且无法撤销。是否继续？",
                            "Clear all messages in this chat? This cannot be undone.",
                        ),
                        t("清空", "Clear"),
                        move || {
                            if !c_go.state.borrow().can_remove_history(&sid_go) {
                                return;
                            }
                            c_go.daemon
                                .fire_rpc("chat.clear", json!({ "sessionId": sid_go }));
                            c_go.show_toast(t("已清空对话消息", "Chat messages cleared"));
                        },
                    );
                });
                box_m.append(&b_clear);

                pop.set_child(Some(&box_m));
                pop.set_parent(btn);
                pop.popup();
            });
            bar.append(&more_btn);
        }

        self.header_slot.append(&bar);
    }

    /// O(1) live token streaming update — mutates ONLY the changed streaming label in place!
    pub fn apply_stream_chunk(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        session_id: &str,
        message_id: &str,
    ) {
        // Guard: ignore chunks from background/subagent sessions so they NEVER nuke foreground chat!
        if ctrl.state.borrow().active_session_id != session_id {
            return;
        }
        let should_stick = self.is_near_bottom();
        let pal = ctrl.palette();
        {
            let target = self.live_stream_target.borrow();
            if let Some(ref lt) = *target {
                if lt.session_id == session_id && lt.message_id == message_id {
                    let st = ctrl.state.borrow();
                    if let Some(sess) = st.sessions.iter().find(|s| s.id == session_id) {
                        if let Some(msg) = sess.messages.iter().rev().find(|m| m.id == message_id) {
                            let needs_think_mount = !msg.thinking_text.is_empty()
                                && lt.think_lbl.is_none()
                                && !st.collapsed_live_steps.contains(&msg.id);
                            let needs_trace_settle = !msg.text.trim().is_empty()
                                && !lt.body_lbl.is_visible()
                                && !st.expanded_thinking.contains(&msg.id);
                            let steps_unchanged =
                                process_steps_live_sig(&msg.process_steps) == lt.expected_steps_sig;
                            if !needs_think_mount
                                && !needs_trace_settle
                                && steps_unchanged
                                && lt.text_offset <= msg.text.len()
                                && msg.text.is_char_boundary(lt.text_offset)
                            {
                                let tail = &msg.text[lt.text_offset..];
                                let mut any_mutated = false;
                                if !tail.is_empty() {
                                    let t_len = tail.len();
                                    let t_edge = fast_str_edge_sig(tail);
                                    if t_len != lt.last_text_len.get()
                                        || t_edge != lt.last_text_edge.get()
                                    {
                                        lt.body_ink.update_streaming_markdown(tail, &pal);
                                        lt.last_text_len.set(t_len);
                                        lt.last_text_edge.set(t_edge);
                                        any_mutated = true;
                                    }
                                    if !lt.body_lbl.is_visible() {
                                        lt.body_lbl.set_visible(true);
                                    }
                                }
                                // O(1) guard: prose-only chunks NEVER touch `think_lbl` redundantly!
                                if let Some(ref tl) = lt.think_lbl {
                                    let th_len = msg.thinking_text.len();
                                    let th_edge = fast_str_edge_sig(&msg.thinking_text);
                                    if th_len != lt.last_thinking_len.get()
                                        || th_edge != lt.last_thinking_edge.get()
                                    {
                                        if let Some(ref t_ink) = lt.think_ink {
                                            t_ink.update_streaming_plain(&msg.thinking_text);
                                        } else {
                                            tl.set_text(&msg.thinking_text);
                                        }
                                        tl.set_visible(!msg.thinking_text.is_empty());
                                        lt.last_thinking_len.set(th_len);
                                        lt.last_thinking_edge.set(th_edge);
                                        any_mutated = true;
                                    }
                                }
                                if any_mutated && !self.user_scrolled_up.get() {
                                    if self.send_stage_user_msg_id.borrow().is_some() {
                                        self.sync_chat_send_stage_soon(false);
                                    } else {
                                        self.follow_stream_anchored_soon();
                                    }
                                }
                                return;
                            }
                        }
                    }
                }
            }
        }
        // Structural step change or first chunk: patch incrementally without forcing full-bottom yank
        let _ = should_stick;
        self.refresh_messages(ctrl, false);
    }

    pub fn refresh_messages(self: &Rc<Self>, ctrl: &Rc<AppController>, force_scroll: bool) {
        let was_near_bottom_before = self.is_near_bottom();
        let prev_scroll_y = self.scrolled.vadjustment().value();

        enum PatchPlan {
            NoSession {
                connected: bool,
                conn_status: String,
            },
            EmptySession {
                session_id: String,
                connected: bool,
                conn_status: String,
            },
            FullRebuild {
                meta: ChatSessionRenderMeta,
                total_len: usize,
                streaming_asst_id: Option<String>,
                rows: Vec<(u64, ChatMessage)>,
            },
            Incremental {
                meta: ChatSessionRenderMeta,
                total_len: usize,
                streaming_asst_id: Option<String>,
                /// Either truncate to `truncate_to` and append `appends`, OR replace individual indices in-place
                truncate_to: Option<usize>,
                replacements: Vec<(usize, u64, ChatMessage)>,
                appends: Vec<(u64, ChatMessage)>,
            },
        }

        let (plan, pal, expanded_think, expanded_steps, collapsed_live_steps) = {
            let st = ctrl.state.borrow();
            let pal = ctrl.palette();
            let font_scale = st.prefs.chat_font_scale;
            let plan = if let Some(sess) = st.active_session() {
                if sess.messages.is_empty() {
                    PatchPlan::EmptySession {
                        session_id: sess.id.clone(),
                        connected: st.connected,
                        conn_status: st.connection_status.clone(),
                    }
                } else {
                    let regeneratable_ids: std::collections::HashSet<String> = sess
                        .messages
                        .iter()
                        .filter(|m| !m.is_user && can_regenerate_assistant_message(sess, &m.id))
                        .map(|m| m.id.clone())
                        .collect();
                    let meta = ChatSessionRenderMeta {
                        id: sess.id.clone(),
                        provider_name: sess.provider_name.clone(),
                        model_name: sess.model_name.clone(),
                        is_read_only: sess.is_locked || sess.is_archived,
                        regeneratable_ids,
                    };
                    let streaming_asst_id =
                        resolve_streaming_assistant_id(sess).map(|s| s.to_string());
                    let scope_changed = *self.last_scroll_session_id.borrow() != sess.id;
                    let existing = self.rendered_rows.borrow();
                    let can_patch = !scope_changed
                        && !*self.was_showing_empty.borrow()
                        && !existing.is_empty();

                    let new_fps: Vec<u64> = sess
                        .messages
                        .iter()
                        .map(|msg| {
                            let is_streaming =
                                streaming_asst_id.as_deref() == Some(msg.id.as_str());
                            chat_message_fingerprint(
                                msg,
                                &meta.provider_name,
                                &meta.model_name,
                                is_streaming,
                                meta.is_read_only,
                                meta.regeneratable_ids.contains(&msg.id),
                                &pal,
                                font_scale,
                            )
                        })
                        .collect();

                    if !can_patch {
                        let rows = sess
                            .messages
                            .iter()
                            .zip(new_fps)
                            .map(|(m, fp)| (fp, m.clone()))
                            .collect();
                        PatchPlan::FullRebuild {
                            meta,
                            total_len: sess.messages.len(),
                            streaming_asst_id,
                            rows,
                        }
                    } else {
                        let old_len = existing.len();
                        let new_len = sess.messages.len();
                        let prefix_ids_match = new_len >= old_len
                            && existing
                                .iter()
                                .zip(sess.messages.iter())
                                .all(|(old, new_m)| old.msg_id == new_m.id);

                        if prefix_ids_match {
                            let mut replacements = Vec::new();
                            for (idx, (old, (new_m, &fp))) in existing
                                .iter()
                                .zip(sess.messages.iter().zip(new_fps.iter()))
                                .enumerate()
                            {
                                if old.fingerprint != fp {
                                    replacements.push((idx, fp, new_m.clone()));
                                }
                            }
                            let mut appends = Vec::with_capacity(new_len - old_len);
                            for idx in old_len..new_len {
                                appends.push((new_fps[idx], sess.messages[idx].clone()));
                            }
                            PatchPlan::Incremental {
                                meta,
                                total_len: new_len,
                                streaming_asst_id,
                                truncate_to: None,
                                replacements,
                                appends,
                            }
                        } else {
                            let mut prefix = 0usize;
                            while prefix < old_len
                                && prefix < new_len
                                && existing[prefix].msg_id == sess.messages[prefix].id
                                && existing[prefix].fingerprint == new_fps[prefix]
                            {
                                prefix += 1;
                            }
                            let mut appends = Vec::with_capacity(new_len.saturating_sub(prefix));
                            for idx in prefix..new_len {
                                appends.push((new_fps[idx], sess.messages[idx].clone()));
                            }
                            PatchPlan::Incremental {
                                meta,
                                total_len: new_len,
                                streaming_asst_id,
                                truncate_to: Some(prefix),
                                replacements: Vec::new(),
                                appends,
                            }
                        }
                    }
                }
            } else {
                PatchPlan::NoSession {
                    connected: st.connected,
                    conn_status: st.connection_status.clone(),
                }
            };
            (
                plan,
                pal,
                st.expanded_thinking.clone(),
                st.expanded_steps.clone(),
                st.collapsed_live_steps.clone(),
            )
        };

        match plan {
            PatchPlan::NoSession {
                connected,
                conn_status,
            } => {
                self.clear_chat_send_stage();
                clear_box(&self.messages_box);
                self.rendered_rows.borrow_mut().clear();
                *self.live_stream_target.borrow_mut() = None;
                self.last_message_count.set(0);
                *self.last_scroll_session_id.borrow_mut() = String::new();
                let g = self.resolve_empty_greeting("");
                self.render_empty_welcome(ctrl, &g, connected, &conn_status);
            }
            PatchPlan::EmptySession {
                session_id,
                connected,
                conn_status,
            } => {
                self.clear_chat_send_stage();
                clear_box(&self.messages_box);
                self.rendered_rows.borrow_mut().clear();
                *self.live_stream_target.borrow_mut() = None;
                *self.last_scroll_session_id.borrow_mut() = session_id.clone();
                self.last_message_count.set(0);
                self.user_scrolled_up.set(false);
                self.disarm_bottom_pin_latch();
                let g = self.resolve_empty_greeting(&session_id);
                self.render_empty_welcome(ctrl, &g, connected, &conn_status);
            }
            PatchPlan::FullRebuild {
                meta,
                total_len,
                streaming_asst_id,
                rows,
            } => {
                clear_box(&self.messages_box);
                self.rendered_rows.borrow_mut().clear();
                *self.live_stream_target.borrow_mut() = None;

                let scope_changed = *self.last_scroll_session_id.borrow() != meta.id;
                if scope_changed {
                    self.clear_chat_send_stage();
                }
                let prev_count = self.last_message_count.get();
                *self.last_scroll_session_id.borrow_mut() = meta.id.clone();
                self.last_message_count.set(total_len);
                *self.was_showing_empty.borrow_mut() = false;

                let should_scroll_bottom = should_scroll_to_bottom_on_refresh(
                    force_scroll,
                    scope_changed,
                    false,
                    prev_count,
                    total_len,
                    was_near_bottom_before,
                    self.user_scrolled_up.get(),
                );

                let mut slots = Vec::with_capacity(rows.len());
                for (fp, msg) in &rows {
                    let is_streaming_last =
                        streaming_asst_id.as_deref() == Some(msg.id.as_str());
                    let row_w = if msg.is_user {
                        self.build_user_row(ctrl, msg, meta.is_read_only)
                    } else {
                        self.build_assistant_row(
                            ctrl,
                            &meta,
                            meta.regeneratable_ids.contains(&msg.id),
                            msg,
                            &pal,
                            is_streaming_last,
                            expanded_think.contains(&msg.id),
                            &expanded_steps,
                            &collapsed_live_steps,
                        )
                    };
                    self.messages_box.append(&row_w);
                    slots.push(RenderedChatRow {
                        msg_id: msg.id.clone(),
                        is_user: msg.is_user,
                        fingerprint: *fp,
                        widget: row_w,
                    });
                }
                *self.rendered_rows.borrow_mut() = slots;

                if should_scroll_bottom {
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
            PatchPlan::Incremental {
                meta,
                total_len,
                streaming_asst_id,
                truncate_to,
                replacements,
                appends,
            } => {
                let prev_count = self.last_message_count.get();
                self.last_message_count.set(total_len);
                *self.was_showing_empty.borrow_mut() = false;

                if streaming_asst_id.is_none() {
                    *self.live_stream_target.borrow_mut() = None;
                }

                let mut dom_changed = false;
                if let Some(prefix) = truncate_to {
                    let mut slots = self.rendered_rows.borrow_mut();
                    while slots.len() > prefix {
                        if let Some(old) = slots.pop() {
                            self.messages_box.remove(&old.widget);
                            dom_changed = true;
                        }
                    }
                    drop(slots);
                }

                for (idx, fp, msg) in &replacements {
                    let is_streaming_last =
                        streaming_asst_id.as_deref() == Some(msg.id.as_str());
                    if is_streaming_last {
                        *self.live_stream_target.borrow_mut() = None;
                    }
                    let new_w = if msg.is_user {
                        self.build_user_row(ctrl, msg, meta.is_read_only)
                    } else {
                        self.build_assistant_row(
                            ctrl,
                            &meta,
                            meta.regeneratable_ids.contains(&msg.id),
                            msg,
                            &pal,
                            is_streaming_last,
                            expanded_think.contains(&msg.id),
                            &expanded_steps,
                            &collapsed_live_steps,
                        )
                    };
                    let mut slots = self.rendered_rows.borrow_mut();
                    if let Some(slot) = slots.get_mut(*idx) {
                        self.messages_box
                            .insert_child_after(&new_w, Some(&slot.widget));
                        self.messages_box.remove(&slot.widget);
                        slot.is_user = msg.is_user;
                        slot.fingerprint = *fp;
                        slot.widget = new_w;
                        dom_changed = true;
                    }
                }

                for (fp, msg) in &appends {
                    let is_streaming_last =
                        streaming_asst_id.as_deref() == Some(msg.id.as_str());
                    let new_w = if msg.is_user {
                        self.build_user_row(ctrl, msg, meta.is_read_only)
                    } else {
                        self.build_assistant_row(
                            ctrl,
                            &meta,
                            meta.regeneratable_ids.contains(&msg.id),
                            msg,
                            &pal,
                            is_streaming_last,
                            expanded_think.contains(&msg.id),
                            &expanded_steps,
                            &collapsed_live_steps,
                        )
                    };
                    self.messages_box.append(&new_w);
                    self.rendered_rows.borrow_mut().push(RenderedChatRow {
                        msg_id: msg.id.clone(),
                        is_user: msg.is_user,
                        fingerprint: *fp,
                        widget: new_w,
                    });
                    dom_changed = true;
                }

                let (last_is_user, is_fresh_empty_placeholder) = {
                    let st = ctrl.state.borrow();
                    st.active_session()
                        .and_then(|s| s.messages.last())
                        .map(|m| {
                            let empty_placeholder = !m.is_user
                                && m.text.is_empty()
                                && m.thinking_text.is_empty()
                                && m.process_steps.is_empty()
                                && m.approval_card.is_none()
                                && m.run_diff_card.is_none();
                            (m.is_user, empty_placeholder)
                        })
                        .unwrap_or((false, false))
                };
                let is_send_stage_active = self.send_stage_user_msg_id.borrow().is_some();
                let needs_full_pin = !is_send_stage_active
                    && should_full_pin_to_bottom_on_incremental(
                        force_scroll,
                        prev_count,
                        total_len,
                        last_is_user,
                        is_fresh_empty_placeholder,
                        self.user_scrolled_up.get(),
                    );
                if is_send_stage_active {
                    if !self.user_scrolled_up.get() {
                        let allow_glide = self.needs_send_stage_glide.get();
                        self.sync_chat_send_stage_soon(allow_glide);
                    }
                } else if needs_full_pin {
                    self.scroll_to_bottom_soon();
                } else if dom_changed && !self.user_scrolled_up.get() {
                    self.follow_stream_anchored_soon();
                }
            }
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
        wrap.set_vexpand(true);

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

        if !connected && !conn_status.trim().is_empty() {
            let hint = localize_dynamic(conn_status);
            let hint_label = Label::new(Some(&hint));
            hint_label.add_css_class("milo-secondary");
            wrap.append(&hint_label);
        }

        self.messages_box.append(&wrap);
    }

    fn build_user_row(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        msg: &ChatMessage,
        is_read_only: bool,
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
                &inline_to_pango_for_surface(&msg.text, &pal, true),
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

        if !is_read_only {
            let edit_btn = Button::new();
            edit_btn.add_css_class("milo-icon-btn");
            edit_btn.set_tooltip_text(Some(t("编辑并重新发送", "Edit & resend")));
            edit_btn.set_child(Some(&icon_widget(MiloIcon::Edit, 13, None, 1.85)));
            let v_ed = self.clone();
            let mid_ed = msg.id.clone();
            let txt_ed = msg.text.clone();
            edit_btn.connect_clicked(move |_| {
                if v_ed.editing_msg_id.borrow().is_none() {
                    let buf = v_ed.composer_tv.buffer();
                    let cur_draft = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
                    *v_ed.pre_edit_draft.borrow_mut() = Some(cur_draft);
                }
                *v_ed.editing_msg_id.borrow_mut() = Some(mid_ed.clone());
                v_ed.edit_revealer.set_reveal_child(true);
                v_ed.composer_tv.buffer().set_text(&txt_ed);
                v_ed.composer_tv.grab_focus();
            });
            actions.append(&edit_btn);
        }
        outer.append(&actions);
        outer
    }

    #[allow(clippy::too_many_arguments)]
    fn build_assistant_row(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        sess: &ChatSessionRenderMeta,
        _can_regenerate: bool,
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
        let top_step_running = is_streaming
            && top_trace_steps
                .iter()
                .any(|s| effective_step_status(s, true) == "running");
        let top_trace_streaming =
            is_streaming && (!has_inline_tools || top_step_running) && (msg.text.trim().is_empty() || top_step_running);
        let show_unified_trace = has_thinking
            || has_top_steps
            || (is_streaming && !has_inline_tools && msg.text.trim().is_empty());
        if show_unified_trace {
            let (trace_widget, think_lbl) = self.build_unified_trace_card(
                ctrl,
                &msg.id,
                &msg.text,
                &msg.thinking_text,
                &top_trace_steps,
                top_trace_streaming,
                thinking_expanded,
                collapsed_live_steps,
                pal.is_dark,
            );
            live_think_lbl = think_lbl;
            outer.append(&trace_widget);
        }

        // Main Response Body: Inline chronological text + tool timeline groups, or fast legacy streaming
        if has_inline_tools {
            let mut last_stream_tail: Option<(Label, StreamingInkLabelAnimator, usize)> = None;
            let mut text_cursor_bytes = 0usize;
            for (seg_idx, seg) in timeline_segments.iter().enumerate() {
                let is_last_seg = seg_idx + 1 == timeline_segments.len();
                match seg {
                    TimelineSegment::TextChunk(chunk_text) => {
                        let start_off = if let Some(rel) = msg.text[text_cursor_bytes..].find(chunk_text.as_str()) {
                            let s = text_cursor_bytes + rel;
                            text_cursor_bytes = s + chunk_text.len();
                            s
                        } else {
                            text_cursor_bytes
                        };
                        if is_streaming {
                            let lbl = Label::new(None);
                            lbl.add_css_class("milo-chat-body");
                            lbl.set_wrap(true);
                            lbl.set_wrap_mode(pango::WrapMode::WordChar);
                            lbl.set_xalign(0.0);
                            lbl.set_selectable(true);
                            lbl.set_focusable(false);
                            let ink = StreamingInkLabelAnimator::new(lbl.clone());
                            ink.update_streaming_markdown(chunk_text, pal);
                            outer.append(&lbl);
                            if is_last_seg {
                                last_stream_tail = Some((lbl, ink, start_off));
                            }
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
                        let is_open = expanded_steps.contains(group_key);
                        outer.append(&self.build_tool_group_card(
                            ctrl,
                            group_key,
                            steps,
                            is_streaming,
                            is_live_group,
                            is_open,
                            pal.is_dark,
                        ));
                    }
                }
            }
            if is_streaming {
                if let Some((tail_lbl, tail_ink, tail_off)) = last_stream_tail {
                    let tail_slice = if tail_off <= msg.text.len() && msg.text.is_char_boundary(tail_off) {
                        &msg.text[tail_off..]
                    } else {
                        ""
                    };
                    let think_ink = live_think_lbl.as_ref().map(|tl| {
                        let anim = StreamingInkLabelAnimator::new(tl.clone());
                        if !msg.thinking_text.is_empty() {
                            anim.update_streaming_plain(&msg.thinking_text);
                        }
                        anim
                    });
                    *self.live_stream_target.borrow_mut() = Some(LiveStreamTarget {
                        session_id: sess.id.clone(),
                        message_id: msg.id.clone(),
                        body_lbl: tail_lbl,
                        body_ink: tail_ink,
                        think_lbl: live_think_lbl,
                        think_ink,
                        expected_steps_sig: process_steps_live_sig(&msg.process_steps),
                        text_offset: tail_off,
                        last_text_len: Cell::new(tail_slice.len()),
                        last_text_edge: Cell::new(fast_str_edge_sig(tail_slice)),
                        last_thinking_len: Cell::new(msg.thinking_text.len()),
                        last_thinking_edge: Cell::new(fast_str_edge_sig(&msg.thinking_text)),
                    });
                }
            }
            if let Some(hint) = resolve_bottom_streaming_hint(
                is_streaming,
                &msg.text,
                &msg.thinking_text,
                &msg.process_steps,
                true,
            ) {
                outer.append(&make_live_streaming_status_row(&hint, pal.is_dark));
            }
        } else if is_streaming {
            let stream_lbl = Label::new(None);
            stream_lbl.add_css_class("milo-chat-body");
            stream_lbl.set_wrap(true);
            stream_lbl.set_wrap_mode(pango::WrapMode::WordChar);
            stream_lbl.set_xalign(0.0);
            stream_lbl.set_selectable(true);
            stream_lbl.set_focusable(false);
            let stream_ink = StreamingInkLabelAnimator::new(stream_lbl.clone());
            if !msg.text.is_empty() {
                stream_ink.update_streaming_markdown(&msg.text, pal);
            }
            stream_lbl.set_visible(!msg.text.trim().is_empty());
            outer.append(&stream_lbl);
            let think_ink = live_think_lbl.as_ref().map(|tl| {
                let anim = StreamingInkLabelAnimator::new(tl.clone());
                if !msg.thinking_text.is_empty() {
                    anim.update_streaming_plain(&msg.thinking_text);
                }
                anim
            });
            *self.live_stream_target.borrow_mut() = Some(LiveStreamTarget {
                session_id: sess.id.clone(),
                message_id: msg.id.clone(),
                body_lbl: stream_lbl,
                body_ink: stream_ink,
                think_lbl: live_think_lbl,
                think_ink,
                expected_steps_sig: process_steps_live_sig(&msg.process_steps),
                text_offset: 0,
                last_text_len: Cell::new(msg.text.len()),
                last_text_edge: Cell::new(fast_str_edge_sig(&msg.text)),
                last_thinking_len: Cell::new(msg.thinking_text.len()),
                last_thinking_edge: Cell::new(fast_str_edge_sig(&msg.thinking_text)),
            });
            if let Some(hint) = resolve_bottom_streaming_hint(
                true,
                &msg.text,
                &msg.thinking_text,
                &msg.process_steps,
                false,
            ) {
                outer.append(&make_live_streaming_status_row(&hint, pal.is_dark));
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

        // Standalone codeSnippet (rendered even when msg.text is empty or inline tools are present)
        if let Some(code_md) = format_standalone_code_snippet_markdown(msg) {
            let c_link = ctrl.clone();
            let c_copy = ctrl.clone();
            let snippet_widget = render_markdown_box(
                &code_md,
                pal,
                Rc::new(move |uri| c_link.open_uri(uri)),
                Rc::new(move |code| {
                    c_copy.copy_to_clipboard(
                        code,
                        t("已复制代码到剪贴板", "Code copied to clipboard"),
                    )
                }),
            );
            outer.append(&snippet_widget);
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

        // Footer actions (Copy / Regenerate / Fork): reserve identical vertical footprint while
        // streaming (opacity 0, non-interactive) so stream completion never triggers a +34px row jump.
        let foot = GtkBox::new(Orientation::Horizontal, 4);
        let copy_btn = Button::new();
        copy_btn.add_css_class("milo-icon-btn");
        copy_btn.set_tooltip_text(Some(t("复制全文", "Copy full reply")));
        copy_btn.set_child(Some(&icon_widget(MiloIcon::Copy, 14, None, 1.85)));
        let c1 = ctrl.clone();
        let txt1 = full_copy_text_for_message(msg);
        copy_btn.connect_clicked(move |_| {
            c1.copy_to_clipboard(&txt1, t("已复制回答", "Reply copied"))
        });
        foot.append(&copy_btn);

        if sess.regeneratable_ids.contains(&msg.id) {
            let regen_btn = Button::new();
            regen_btn.add_css_class("milo-icon-btn");
            regen_btn.set_tooltip_text(Some(t("重新生成", "Regenerate")));
            regen_btn.set_child(Some(&icon_widget(MiloIcon::Refresh, 14, None, 1.85)));
            let c2 = ctrl.clone();
            let sid2 = sess.id.clone();
            let mid2 = msg.id.clone();
            regen_btn.connect_clicked(move |_| {
                if !c2.daemon.is_connected() {
                    c2.show_toast(t(
                        "未连接电脑，无法重新生成",
                        "Not connected; cannot regenerate right now",
                    ));
                    return;
                }
                let can_regen = c2
                    .state
                    .borrow()
                    .sessions
                    .iter()
                    .find(|s| s.id == sid2)
                    .map(|s| can_regenerate_assistant_message(s, &mid2))
                    .unwrap_or(false);
                if !can_regen {
                    c2.show_toast(t(
                        "当前无法重新生成此回复",
                        "Cannot regenerate this reply right now",
                    ));
                    return;
                }
                let rx = c2.daemon.call_rpc_future(
                    "chat.regenerate",
                    json!({ "sessionId": sid2, "assistantMessageId": mid2 }),
                    15,
                );
                let c_res = c2.clone();
                glib::MainContext::default().spawn_local(async move {
                    if let Ok(Err(err)) = rx.await {
                        let detail = err.trim();
                        if detail.is_empty() {
                            c_res.show_toast(t(
                                "重新生成失败，已保留原回复",
                                "Regenerate failed; original reply preserved",
                            ));
                        } else {
                            c_res.show_toast(&format!(
                                "{}{}",
                                t("重新生成失败：", "Regenerate failed: "),
                                detail
                            ));
                        }
                    }
                });
            });
            foot.append(&regen_btn);
        }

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
        if is_streaming {
            foot.set_opacity(0.0);
            foot.set_sensitive(false);
            foot.set_can_target(false);
        }
        outer.append(&foot);

        outer
    }

    #[allow(clippy::too_many_arguments)]
    fn build_unified_trace_card(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        msg_id: &str,
        msg_text: &str,
        thinking_text: &str,
        steps: &[BotProcessStep],
        is_streaming: bool,
        thinking_expanded: bool,
        collapsed_live_steps: &std::collections::HashSet<String>,
        is_dark: bool,
    ) -> (GtkBox, Option<Label>) {
        let wrap = GtkBox::new(Orientation::Vertical, 0);
        wrap.add_css_class("milo-trace-card");
        wrap.set_hexpand(true);
        let has_thinking = !thinking_text.trim().is_empty();
        let has_steps = !steps.is_empty();
        let has_content = has_thinking || has_steps;
        let is_live_steps = is_streaming
            && steps
                .iter()
                .any(|s| effective_step_status(s, true) == "running");
        let has_issue = !is_streaming
            && steps
                .iter()
                .any(|s| matches!(effective_step_status(s, false), "failed" | "blocked"));
        let is_open = resolve_effective_process_expanded(
            is_streaming,
            msg_text,
            thinking_text,
            steps,
            thinking_expanded,
            collapsed_live_steps.contains(msg_id),
        );

        let (summary_title, meta_txt) = summarize_unified_trace(thinking_text, steps, is_streaming);

        let header_btn = Button::new();
        header_btn.add_css_class("milo-trace-header");
        header_btn.set_hexpand(true);
        header_btn.set_halign(Align::Fill);
        let head = GtkBox::new(Orientation::Horizontal, 8);
        head.set_hexpand(true);
        if is_streaming {
            head.append(&make_live_dot());
        } else {
            head.append(&icon_widget(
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
        let title_lbl = Label::new(Some(&summary_title));
        title_lbl.add_css_class(if has_issue {
            "milo-trace-title-error"
        } else {
            "milo-secondary"
        });
        title_lbl.set_hexpand(true);
        title_lbl.set_xalign(0.0);
        title_lbl.set_valign(Align::Center);
        title_lbl.set_ellipsize(pango::EllipsizeMode::End);
        if is_streaming && !has_issue {
            attach_shimmer_animation(&title_lbl, is_dark);
        }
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
        let meta_lbl_opt: Option<Label> = if !meta_txt.is_empty() {
            let dl = Label::new(Some(&meta_txt));
            dl.add_css_class("milo-muted");
            dl.set_valign(Align::Center);
            // DESIGN_SYSTEM.md: meta shown on collapsed header (or while actively ticking live step)
            dl.set_visible(!is_open || is_live_steps);
            if let Some(running_step) = live_running_step {
                if running_step.started_at_ms > 0 {
                    let weak_dl = dl.downgrade();
                    glib::timeout_add_local(std::time::Duration::from_secs(1), move || {
                        let Some(lbl) = weak_dl.upgrade() else {
                            return glib::ControlFlow::Break;
                        };
                        if lbl.root().is_none() {
                            return glib::ControlFlow::Break;
                        }
                        if !lbl.is_mapped() {
                            return glib::ControlFlow::Continue;
                        }
                        let next = format_step_duration(&running_step, true);
                        if lbl.text() != next {
                            lbl.set_text(&next);
                        }
                        glib::ControlFlow::Continue
                    });
                }
            }
            head.append(&dl);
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
        if has_content {
            chev_slot.append(&icon_widget(MiloIcon::ChevronDown, 11, None, 1.8));
            head.append(&chev_slot);
        }
        header_btn.set_sensitive(has_content);
        header_btn.set_child(Some(&head));
        wrap.append(&header_btn);

        let mut live_think_lbl: Option<Label> = None;
        let mut trace_body_opt: Option<GtkBox> = None;
        let revealer = Revealer::new();
        revealer.set_transition_type(RevealerTransitionType::SlideDown);
        revealer.set_transition_duration(240);
        revealer.set_reveal_child(is_open && (has_thinking || has_steps));

        if has_thinking || has_steps {
            let body_wrap = GtkBox::new(Orientation::Vertical, 0);
            let hdr_sep = GtkBox::new(Orientation::Horizontal, 0);
            hdr_sep.add_css_class("milo-trace-header-sep");
            body_wrap.append(&hdr_sep);

            let card = GtkBox::new(Orientation::Vertical, 8);
            card.add_css_class("milo-trace-body");
            if is_open {
                card.add_css_class("milo-open");
            }
            trace_body_opt = Some(card.clone());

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
                append_process_rows(&card, steps, is_streaming, is_live_steps);
            }
            if has_steps || has_thinking {
                card.append(&build_full_execution_log_button(
                    ctrl,
                    steps,
                    thinking_text,
                ));
            }

            body_wrap.append(&card);
            revealer.set_child(Some(&body_wrap));
            wrap.append(&revealer);
        }

        // In-place accordion toggle: zero DOM rebuild, zero scroll jump!
        let c_tog = ctrl.clone();
        let mid_owned = msg_id.to_string();
        let rev_tog = revealer.clone();
        let chev_tog = chev_slot.clone();
        let body_tog = trace_body_opt.clone();
        let meta_tog = meta_lbl_opt.clone();
        let open_state = std::rc::Rc::new(std::cell::Cell::new(is_open));
        header_btn.connect_clicked(move |_| {
            if !has_content {
                return;
            }
            let currently_open = open_state.get();
            let next_open = !currently_open;
            open_state.set(next_open);
            {
                let mut st = c_tog.state.borrow_mut();
                if next_open {
                    st.expanded_thinking.insert(mid_owned.clone());
                    st.collapsed_live_steps.remove(&mid_owned);
                } else {
                    st.expanded_thinking.remove(&mid_owned);
                    if is_streaming {
                        st.collapsed_live_steps.insert(mid_owned.clone());
                    }
                }
            }
            rev_tog.set_reveal_child(next_open);
            if let Some(ref body) = body_tog {
                if next_open {
                    body.add_css_class("milo-open");
                } else {
                    body.remove_css_class("milo-open");
                }
            }
            if let Some(ref ml) = meta_tog {
                ml.set_visible(!next_open || is_live_steps);
            }
            if next_open {
                chev_tog.add_css_class("milo-open");
            } else {
                chev_tog.remove_css_class("milo-open");
            }
        });

        (wrap, live_think_lbl)
    }

    #[allow(clippy::too_many_arguments)]
    fn build_tool_group_card(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        group_key: &str,
        steps: &[BotProcessStep],
        parent_is_streaming: bool,
        is_live: bool,
        is_open: bool,
        is_dark: bool,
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
        if is_live {
            head.append(&make_live_dot());
        } else {
            head.append(&icon_widget(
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
        let summary = summarize_tool_group(steps, parent_is_streaming);
        let sl = Label::new(Some(&summary));
        sl.add_css_class(if has_issue {
            "milo-trace-title-error"
        } else {
            "milo-secondary"
        });
        sl.set_hexpand(true);
        sl.set_xalign(0.0);
        sl.set_valign(Align::Center);
        sl.set_ellipsize(pango::EllipsizeMode::End);
        if is_live && !has_issue {
            attach_shimmer_animation(&sl, is_dark);
        }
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
        let meta_lbl_opt: Option<Label> = if !dur_txt.is_empty() {
            let dl = Label::new(Some(&dur_txt));
            dl.add_css_class("milo-muted");
            dl.set_valign(Align::Center);
            dl.set_visible(!is_open || is_live);
            if let Some(running_step) = live_running_step {
                if running_step.started_at_ms > 0 {
                    let weak_dl = dl.downgrade();
                    glib::timeout_add_local(std::time::Duration::from_secs(1), move || {
                        let Some(lbl) = weak_dl.upgrade() else {
                            return glib::ControlFlow::Break;
                        };
                        if lbl.root().is_none() {
                            return glib::ControlFlow::Break;
                        }
                        if !lbl.is_mapped() {
                            return glib::ControlFlow::Continue;
                        }
                        let next = format_step_duration(&running_step, true);
                        if lbl.text() != next {
                            lbl.set_text(&next);
                        }
                        glib::ControlFlow::Continue
                    });
                }
            }
            head.append(&dl);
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
        head.append(&chev_slot);
        btn.set_child(Some(&head));
        wrap.append(&btn);

        let revealer = Revealer::new();
        revealer.set_transition_type(RevealerTransitionType::SlideDown);
        revealer.set_transition_duration(240);
        revealer.set_reveal_child(is_open);

        let body_wrap = GtkBox::new(Orientation::Vertical, 0);
        let hdr_sep = GtkBox::new(Orientation::Horizontal, 0);
        hdr_sep.add_css_class("milo-trace-header-sep");
        body_wrap.append(&hdr_sep);

        let card = GtkBox::new(Orientation::Vertical, 6);
        card.add_css_class("milo-trace-body");
        if is_open {
            card.add_css_class("milo-open");
        }
        append_process_rows(&card, steps, parent_is_streaming, is_live);
        if !steps.is_empty() {
            card.append(&build_full_execution_log_button(ctrl, steps, ""));
        }
        body_wrap.append(&card);
        revealer.set_child(Some(&body_wrap));
        wrap.append(&revealer);

        let c_st = ctrl.clone();
        let key_owned = group_key.to_string();
        let rev_st = revealer.clone();
        let chev_st = chev_slot.clone();
        let body_st = card.clone();
        let meta_st = meta_lbl_opt.clone();
        btn.connect_clicked(move |_| {
            let next_open = {
                let mut st = c_st.state.borrow_mut();
                st.collapsed_live_steps.remove(&key_owned);
                if !st.expanded_steps.remove(&key_owned) {
                    st.expanded_steps.insert(key_owned.clone());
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
                ml.set_visible(!next_open || is_live);
            }
        });
        wrap
    }

    fn refresh_queued_bar(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.queued_slot);
        let queued_opt = ctrl
            .state
            .borrow()
            .active_session()
            .filter(|s| !s.is_archived && !s.is_locked)
            .map(|s| (s.id.clone(), s.queued_prompts.clone()));
        let Some((sess_id, queued_prompts)) = queued_opt else { return };
        if queued_prompts.is_empty() {
            return;
        }
        for qp in &queued_prompts {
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
            let sid1 = sess_id.clone();
            let qid1 = qp.id.clone();
            steer_btn.connect_clicked(move |_| {
                change_chat_queue(&c1, &sid1, &qid1, true);
            });
            row.append(&steer_btn);

            let rm_btn = Button::new();
            rm_btn.add_css_class("milo-icon-btn");
            rm_btn.set_child(Some(&icon_widget(MiloIcon::Close, 13, None, 2.0)));
            let c2 = ctrl.clone();
            let sid2 = sess_id.clone();
            let qid2 = qp.id.clone();
            rm_btn.connect_clicked(move |_| {
                change_chat_queue(&c2, &sid2, &qid2, false);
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
        self.attachments_scroll.set_visible(!atts.is_empty());
        self.update_send_sensitivity(ctrl);
    }

    fn refresh_composer_controls(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.composer_controls_slot);
        clear_box(&self.send_btn_slot);
        *self.model_btn_ref.borrow_mut() = None;

        struct ComposerSessionMeta {
            id: String,
            provider_name: String,
            model_name: String,
            reasoning_effort: String,
            permission: String,
            fast_mode: bool,
            plan_mode: bool,
            multi_agent_mode: bool,
            is_running: bool,
        }

        let (sess_opt, pal, catalog, usage_tuple) = {
            let st = ctrl.state.borrow();
            let s = st.active_session();
            let u = s.map(|x| st.context_usage_fraction(x));
            let meta = s.map(|x| ComposerSessionMeta {
                id: x.id.clone(),
                provider_name: x.provider_name.clone(),
                model_name: x.model_name.clone(),
                reasoning_effort: x.reasoning_effort.clone(),
                permission: x.permission.clone(),
                fast_mode: x.fast_mode,
                plan_mode: x.plan_mode,
                multi_agent_mode: x.multi_agent_mode,
                is_running: x.is_running,
            });
            (meta, ctrl.palette(), st.model_catalog.clone(), u)
        };

        // Compact "+" menu button: Attach Files, Plan Mode, Multi-Agent Mode (fits cleanly at 860px)
        let plus_btn = Button::new();
        plus_btn.add_css_class("milo-icon-btn");
        plus_btn.set_valign(Align::Center);
        plus_btn.set_tooltip_text(Some(t(
            "附件、计划与多 Agent 模式",
            "Attachments, Plan & Multi-Agent Modes",
        )));
        plus_btn.set_child(Some(&icon_widget(MiloIcon::Plus, 16, None, 2.0)));
        {
            let c_plus = ctrl.clone();
            let v_plus = self.clone();
            let sid_opt = sess_opt.as_ref().map(|s| s.id.clone());
            plus_btn.connect_clicked(move |btn| {
                let pop = Popover::new();
                pop.connect_closed(|p| p.unparent());
                let menu = GtkBox::new(Orientation::Vertical, 4);
                menu.set_width_request(216);

                let att_item = Button::new();
                att_item.add_css_class("milo-sidebar-row");
                let r1 = GtkBox::new(Orientation::Horizontal, 8);
                r1.append(&icon_widget(MiloIcon::Image, 15, None, 1.85));
                let l1 = Label::new(Some(t("添加附件", "Attach Files")));
                l1.set_xalign(0.0);
                r1.append(&l1);
                att_item.set_child(Some(&r1));
                let c1 = c_plus.clone();
                let p1 = pop.downgrade();
                att_item.connect_clicked(move |_| {
                    if let Some(p) = p1.upgrade() {
                        p.popdown();
                    }
                    if c1.state.borrow().active_session().is_none() {
                        c1.create_new_chat(None);
                    }
                    let sid = c1.state.borrow().active_session_id.clone();
                    open_multi_attachment_dialog(&c1, false, sid);
                });
                menu.append(&att_item);

                let paste_item = Button::new();
                paste_item.add_css_class("milo-sidebar-row");
                let r_p = GtkBox::new(Orientation::Horizontal, 8);
                r_p.append(&icon_widget(MiloIcon::Copy, 15, None, 1.85));
                let l_p = Label::new(Some(t("粘贴图片", "Paste Image")));
                l_p.set_xalign(0.0);
                r_p.append(&l_p);
                paste_item.set_child(Some(&r_p));
                let v_p = v_plus.clone();
                let c_p = c_plus.clone();
                let p_p = pop.downgrade();
                paste_item.connect_clicked(move |_| {
                    if let Some(p) = p_p.upgrade() {
                        p.popdown();
                    }
                    if !v_p.try_paste_clipboard_media(&c_p) {
                        c_p.show_toast(t("剪贴板中无图片或文件", "No image or files in clipboard"));
                    }
                });
                menu.append(&paste_item);

                if let Some(ref sid) = sid_opt {
                    let (plan_on, multi_on) = c_plus
                        .state
                        .borrow()
                        .sessions
                        .iter()
                        .find(|s| &s.id == sid)
                        .map(|s| (s.plan_mode, s.multi_agent_mode))
                        .unwrap_or((false, false));

                    let plan_item = Button::new();
                    plan_item.add_css_class("milo-sidebar-row");
                    if plan_on {
                        plan_item.add_css_class("active");
                    }
                    let r2 = GtkBox::new(Orientation::Horizontal, 8);
                    r2.append(&icon_widget(MiloIcon::Plan, 15, None, 1.85));
                    let l2 = Label::new(Some(t("计划模式", "Plan Mode")));
                    l2.set_xalign(0.0);
                    l2.set_hexpand(true);
                    r2.append(&l2);
                    if plan_on {
                        r2.append(&icon_widget(MiloIcon::Check, 13, None, 2.0));
                    }
                    plan_item.set_child(Some(&r2));
                    let c2 = c_plus.clone();
                    let sid2 = sid.clone();
                    let p2 = pop.downgrade();
                    plan_item.connect_clicked(move |_| {
                        if let Some(p) = p2.upgrade() {
                            p.popdown();
                        }
                        mutate_live_session(&c2, &sid2, |s| s.plan_mode = !s.plan_mode);
                    });
                    menu.append(&plan_item);

                    let ag_item = Button::new();
                    ag_item.add_css_class("milo-sidebar-row");
                    if multi_on {
                        ag_item.add_css_class("active");
                    }
                    let r3 = GtkBox::new(Orientation::Horizontal, 8);
                    r3.append(&icon_widget(MiloIcon::Users, 15, None, 1.85));
                    let l3 = Label::new(Some(t("多 Agent 协同", "Multi-Agent")));
                    l3.set_xalign(0.0);
                    l3.set_hexpand(true);
                    r3.append(&l3);
                    if multi_on {
                        r3.append(&icon_widget(MiloIcon::Check, 13, None, 2.0));
                    }
                    ag_item.set_child(Some(&r3));
                    let c3 = c_plus.clone();
                    let sid3 = sid.clone();
                    let p3 = pop.downgrade();
                    ag_item.connect_clicked(move |_| {
                        if let Some(p) = p3.upgrade() {
                            p.popdown();
                        }
                        mutate_live_session(&c3, &sid3, |s| {
                            s.multi_agent_mode = !s.multi_agent_mode;
                        });
                    });
                    menu.append(&ag_item);
                }

                pop.set_child(Some(&menu));
                pop.set_parent(btn);
                pop.popup();
            });
        }
        self.composer_controls_slot.append(&plus_btn);

        if let Some(sess) = sess_opt {
            // Unified Model + Thinking Effort + Permission + Fast Popover trigger pill (matches macOS & Android)
            let model_btn = Button::new();
            model_btn.add_css_class("milo-model-trigger");
            model_btn.set_valign(Align::Center);
            let mb = GtkBox::new(Orientation::Horizontal, 6);
            mb.set_valign(Align::Center);
            mb.append(&provider_icon_widget(&sess.provider_name, 14));
            let matched_opt = find_model_option(&catalog, &sess.provider_name, &sess.model_name);
            let show_effort = matched_opt
                .map(|o| !o.supported_efforts.is_empty())
                .unwrap_or(!sess.reasoning_effort.eq_ignore_ascii_case("NONE"));
            let (perm_lbl, perm_hint) = permission_label(&sess.permission);
            let model_text = if show_effort {
                let eff_code = matched_opt
                    .map(|o| o.coerce_effort(&sess.reasoning_effort))
                    .unwrap_or_else(|| sess.reasoning_effort.clone());
                let eff_txt = effort_label(&eff_code);
                format!("{} · {} · {}", sess.model_name, eff_txt, perm_lbl)
            } else {
                format!("{} · {}", sess.model_name, perm_lbl)
            };
            let ml = Label::new(Some(&model_text));
            ml.set_ellipsize(pango::EllipsizeMode::End);
            ml.set_max_width_chars(34);
            mb.append(&ml);
            if sess.fast_mode {
                mb.append(&icon_widget(MiloIcon::Zap, 12, Some(&pal.warning), 2.0));
            }
            mb.append(&icon_widget(MiloIcon::ChevronDown, 11, None, 2.0));
            model_btn.set_child(Some(&mb));
            model_btn.set_tooltip_text(Some(perm_hint));

            let c_mod = ctrl.clone();
            let sid_mod = sess.id.clone();
            model_btn.connect_clicked(move |btn| {
                let pop = build_model_selector_popover(&c_mod, &sid_mod);
                pop.set_parent(btn);
                pop.popup();
            });
            *self.model_btn_ref.borrow_mut() = Some(model_btn.clone());
            self.composer_controls_slot.append(&model_btn);

            // Active mode pills shown only when toggled ON (click to dismiss) -> ultra-clean bar at 860px!
            if sess.plan_mode {
                let plan_pill = Button::new();
                plan_pill.add_css_class("milo-chip-btn");
                plan_pill.add_css_class("active");
                plan_pill.set_valign(Align::Center);
                plan_pill.set_tooltip_text(Some(t("点击关闭计划模式", "Click to disable Plan Mode")));
                let pr = GtkBox::new(Orientation::Horizontal, 4);
                pr.append(&icon_widget(MiloIcon::Plan, 12, None, 1.9));
                pr.append(&Label::new(Some(t("计划", "Plan"))));
                pr.append(&icon_widget(MiloIcon::Close, 10, None, 2.0));
                plan_pill.set_child(Some(&pr));
                let c_pl = ctrl.clone();
                let sid_pl = sess.id.clone();
                plan_pill.connect_clicked(move |_| {
                    mutate_live_session(&c_pl, &sid_pl, |s| s.plan_mode = false);
                });
                self.composer_controls_slot.append(&plan_pill);
            }

            if sess.multi_agent_mode {
                let ag_pill = Button::new();
                ag_pill.add_css_class("milo-chip-btn");
                ag_pill.add_css_class("active");
                ag_pill.set_valign(Align::Center);
                ag_pill.set_tooltip_text(Some(t(
                    "点击关闭多 Agent 模式",
                    "Click to disable Multi-Agent Mode",
                )));
                let ar = GtkBox::new(Orientation::Horizontal, 4);
                ar.append(&icon_widget(MiloIcon::Users, 12, None, 1.9));
                ar.append(&Label::new(Some(t("多 Agent", "Multi"))));
                ar.append(&icon_widget(MiloIcon::Close, 10, None, 2.0));
                ag_pill.set_child(Some(&ar));
                let c_ag = ctrl.clone();
                let sid_ag = sess.id.clone();
                ag_pill.connect_clicked(move |_| {
                    mutate_live_session(&c_ag, &sid_ag, |s| s.multi_agent_mode = false);
                });
                self.composer_controls_slot.append(&ag_pill);
            }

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
                ring.set_valign(Align::Center);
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
                stop_btn.set_valign(Align::Center);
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
        send_btn.set_valign(Align::Center);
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
        *self.send_btn_ref.borrow_mut() = Some(send_btn.clone());
        self.send_btn_slot.append(&send_btn);
        self.update_send_sensitivity(ctrl);
    }

    fn update_slash_popup(self: &Rc<Self>, ctrl: &Rc<AppController>, text: &str) {
        let trimmed = text.trim();
        if !trimmed.starts_with('/') || trimmed.contains(' ') || trimmed.contains('\n') {
            self.slash_box.set_visible(false);
            self.slash_hits.borrow_mut().clear();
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
            self.slash_hits.borrow_mut().clear();
            return;
        }
        *self.slash_hits.borrow_mut() = hits.iter().map(|(c, _, _)| (*c).to_string()).collect();
        let sel_idx = self.slash_selected_idx.get().min(hits.len().saturating_sub(1));
        self.slash_selected_idx.set(sel_idx);

        clear_box(&self.slash_box);
        let card = GtkBox::new(Orientation::Vertical, 2);
        card.add_css_class("milo-card-flat");
        for (idx, (cmd, title, desc)) in hits.into_iter().enumerate() {
            let b = Button::new();
            b.add_css_class("milo-sidebar-row");
            if idx == sel_idx {
                b.add_css_class("active");
            }
            let row = GtkBox::new(Orientation::Horizontal, 8);
            let cl = Label::new(Some(cmd));
            cl.add_css_class("milo-mono");
            cl.add_css_class("milo-badge-accent");
            let tl = Label::new(Some(title));
            let dl = Label::new(Some(desc));
            dl.add_css_class("milo-muted");
            dl.set_xalign(0.0);
            dl.set_hexpand(true);
            dl.set_ellipsize(pango::EllipsizeMode::End);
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
                v.execute_slash_command(&c, &cmd_s, None);
            });
            card.append(&b);
        }
        self.slash_box.append(&card);
        self.slash_box.set_visible(true);
    }

    fn execute_slash_command(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        cmd: &str,
        trailing_prompt: Option<String>,
    ) {
        let sid_opt = ctrl.state.borrow().active_session().map(|s| s.id.clone());
        match cmd {
            "/new" => ctrl.create_new_chat(None),
            "/model" => {
                if sid_opt.is_none() {
                    ctrl.create_new_chat(None);
                }
                if let Some(btn) = self.model_btn_ref.borrow().clone() {
                    btn.emit_clicked();
                }
            }
            "/plan" => {
                let sid = if let Some(s) = sid_opt {
                    s
                } else {
                    ctrl.create_new_chat(None);
                    ctrl.state.borrow().active_session_id.clone()
                };
                if let Some(prompt) = trailing_prompt.filter(|p| !p.trim().is_empty()) {
                    mutate_live_session(ctrl, &sid, |s| s.plan_mode = true);
                    self.composer_tv.buffer().set_text(prompt.trim());
                    self.send_current_input(ctrl);
                } else {
                    let mut next_on = false;
                    mutate_live_session(ctrl, &sid, |s| {
                        s.plan_mode = !s.plan_mode;
                        next_on = s.plan_mode;
                    });
                    ctrl.show_toast(if next_on {
                        t("已开启计划模式", "Plan Mode enabled")
                    } else {
                        t("已关闭计划模式", "Plan Mode disabled")
                    });
                }
            }
            "/agents" => {
                let sid = if let Some(s) = sid_opt {
                    s
                } else {
                    ctrl.create_new_chat(None);
                    ctrl.state.borrow().active_session_id.clone()
                };
                if let Some(prompt) = trailing_prompt.filter(|p| !p.trim().is_empty()) {
                    mutate_live_session(ctrl, &sid, |s| s.multi_agent_mode = true);
                    self.composer_tv.buffer().set_text(prompt.trim());
                    self.send_current_input(ctrl);
                } else {
                    let mut next_on = false;
                    mutate_live_session(ctrl, &sid, |s| {
                        s.multi_agent_mode = !s.multi_agent_mode;
                        next_on = s.multi_agent_mode;
                    });
                    ctrl.show_toast(if next_on {
                        t("已开启多 Agent 协同模式", "Multi-Agent mode enabled")
                    } else {
                        t("已关闭多 Agent 协同模式", "Multi-Agent mode disabled")
                    });
                }
            }
            "/fast" => {
                if let Some(sid) = sid_opt {
                    let mut next_on = false;
                    mutate_live_session(ctrl, &sid, |s| {
                        s.fast_mode = !s.fast_mode;
                        next_on = s.fast_mode;
                    });
                    ctrl.show_toast(if next_on {
                        t("已开启 Fast", "Fast enabled")
                    } else {
                        t("已关闭 Fast", "Fast disabled")
                    });
                }
            }
            "/compact" => {
                if let Some(sid) = sid_opt {
                    ctrl.daemon
                        .fire_rpc("chat.compact", json!({ "sessionId": sid }));
                    ctrl.show_toast(t("正在压缩上下文…", "Compacting context…"));
                }
            }
            "/fork" => {
                if let Some(sid) = sid_opt {
                    ctrl.daemon
                        .fire_rpc("chat.fork", json!({ "sourceSessionId": sid }));
                    ctrl.show_toast(t("已分叉新对话", "Forked into a new chat"));
                }
            }
            "/clear" => {
                if let Some(sid) = sid_opt {
                    let c_go = ctrl.clone();
                    open_confirm_dialog(
                        ctrl,
                        t("确认清空历史消息", "Clear Chat History"),
                        t(
                            "将清空当前对话中的所有历史消息，且无法撤销。是否继续？",
                            "Clear all messages in this chat? This cannot be undone.",
                        ),
                        t("清空", "Clear"),
                        move || {
                            if !c_go.state.borrow().can_remove_history(&sid) {
                                return;
                            }
                            c_go.daemon
                                .fire_rpc("chat.clear", json!({ "sessionId": sid }));
                            c_go.show_toast(t("已清空历史消息", "Chat history cleared"));
                        },
                    );
                }
            }
            "/schedule" => {
                projects_tasks::open_schedule_form_dialog(ctrl, None, sid_opt);
            }
            _ => {}
        }
    }

    fn send_current_input(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        // Respect locked / archived read-only sessions
        if let Some(s) = ctrl.state.borrow().active_session() {
            if s.is_locked || s.is_archived {
                ctrl.show_toast(t(
                    "当前对话为只读状态，请先解除锁定或取消归档",
                    "This chat is read-only; unlock or unarchive first",
                ));
                return;
            }
        }

        let buf = self.composer_tv.buffer();
        let text = buf
            .text(&buf.start_iter(), &buf.end_iter(), false)
            .trim()
            .to_string();

        // Slash command execution (including `/plan <prompt>` and `/agents <prompt>`)
        if text.starts_with('/') {
            let mut parts = text.splitn(2, char::is_whitespace);
            let cmd = parts.next().unwrap_or("");
            let rest = parts.next().map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
            if rest.is_none() && slash_commands().iter().any(|(c, _, _)| *c == cmd) {
                buf.set_text("");
                self.slash_box.set_visible(false);
                self.execute_slash_command(ctrl, cmd, None);
                return;
            }
            if matches!(cmd, "/plan" | "/agents") && rest.is_some() {
                buf.set_text("");
                self.slash_box.set_visible(false);
                self.execute_slash_command(ctrl, cmd, rest);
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
        if let Err(reason) = can_submit_composer(
            ctrl.daemon.is_connected(),
            false,
            false,
            &text,
            &staged_preview,
        ) {
            match reason {
                "failed_attachments" => ctrl.show_toast(t(
                    "有附件上传失败，请点击重试或移除后再发送",
                    "Some attachments failed to upload; retry or remove them before sending",
                )),
                "uploading_attachments" => ctrl.show_toast(t(
                    "附件正在上传中，请等待上传完成后再发送",
                    "Attachments are still uploading; please wait before sending",
                )),
                "not_connected" => ctrl.show_toast(t(
                    "未连接到电脑，未发送，已保留内容和附件，请重新连接",
                    "Not connected to host; draft and attachments preserved — please reconnect",
                )),
                _ => {}
            }
            return;
        }
        let atts = ctrl
            .state
            .borrow_mut()
            .staged_attachments
            .remove(&sid)
            .unwrap_or_default();

        buf.set_text("");
        self.placeholder_lbl.set_visible(true);
        self.slash_box.set_visible(false);
        self.refresh_attachments_bar(ctrl);

        if let Some(s) = ctrl.state.borrow_mut().active_session_mut() {
            s.draft_text.clear();
        }

        // Edit & resend flow
        if let Some(edit_uid) = self.editing_msg_id.borrow_mut().take() {
            *self.pre_edit_draft.borrow_mut() = None;
            self.edit_revealer.set_reveal_child(false);
            let rx = ctrl.daemon.call_rpc_future(
                "chat.editResend",
                json!({
                    "sessionId": sid,
                    "userMessageId": edit_uid,
                    "newText": text,
                    "attachments": atts,
                }),
                20,
            );
            let c_fail = ctrl.clone();
            let v_fail = self.clone();
            let sid_fail = sid.clone();
            let saved_text = text.clone();
            let saved_atts = atts.clone();
            glib::MainContext::default().spawn_local(async move {
                if !matches!(rx.await, Ok(Ok(_))) {
                    v_fail.restore_failed_send(&c_fail, &sid_fail, &saved_text, &saved_atts);
                    c_fail.show_toast(t(
                        "发送失败，已保留内容和附件，请重连后重试",
                        "Send failed; draft and attachments preserved — reconnect and retry",
                    ));
                }
            });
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
            let rx = ctrl.daemon.call_rpc_future("chat.send", params, 20);
            if !s.is_running {
                self.arm_chat_send_stage(user_msg_id);
            }
            let c_fail = ctrl.clone();
            let v_fail = self.clone();
            let sid_fail = s.id.clone();
            let saved_text = text.clone();
            let saved_atts = atts.clone();
            glib::MainContext::default().spawn_local(async move {
                if !matches!(rx.await, Ok(Ok(_))) {
                    v_fail.clear_chat_send_stage();
                    v_fail.restore_failed_send(&c_fail, &sid_fail, &saved_text, &saved_atts);
                    c_fail.show_toast(t(
                        "发送失败，已保留内容和附件，请重连后重试",
                        "Send failed; draft and attachments preserved — reconnect and retry",
                    ));
                }
            });
        }
    }

    fn restore_failed_send(
        self: &Rc<Self>,
        ctrl: &Rc<AppController>,
        session_id: &str,
        failed_text: &str,
        failed_atts: &[Attachment],
    ) {
        let mut restored_for_active = None;
        {
            let mut st = ctrl.state.borrow_mut();
            if let Some(sess) = st.sessions.iter_mut().find(|s| s.id == session_id) {
                let merged = restore_failed_draft_without_overwriting(&sess.draft_text, failed_text);
                sess.draft_text = merged.clone();
                if st.active_session_id == session_id {
                    restored_for_active = Some(merged);
                }
            }
            if !failed_atts.is_empty() {
                let entry = st.staged_attachments.entry(session_id.to_string()).or_default();
                for att in failed_atts {
                    if !entry.iter().any(|e| e.id == att.id) {
                        entry.push(att.clone());
                    }
                }
            }
        }
        if let Some(merged) = restored_for_active {
            let buf = self.composer_tv.buffer();
            let cur_buf = buf.text(&buf.start_iter(), &buf.end_iter(), false).to_string();
            let next_buf = restore_failed_draft_without_overwriting(&cur_buf, &merged);
            if next_buf != cur_buf {
                buf.set_text(&next_buf);
                self.placeholder_lbl.set_visible(next_buf.is_empty());
            }
            self.refresh_attachments_bar(ctrl);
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
        let descriptors: Vec<(bool, bool)> = rows.iter().map(|r| (r.is_user, false)).collect();
        let anchor_top = select_turn_anchor_index(
            &descriptors,
            viewport_h,
            |idx| {
                rows.get(idx)
                    .and_then(|r| r.widget.compute_bounds(&self.scrolled))
                    .map(|rect| rect.height() as f64)
            },
            false,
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
        self.clear_chat_send_stage();
        if self.last_message_count.get() > 0 {
            self.scroll_to_bottom_soon();
        }
    }

    fn cancel_send_stage_glide(&self) {
        self.send_stage_glide_gen
            .set(self.send_stage_glide_gen.get().wrapping_add(1));
    }

    fn clear_chat_send_stage(&self) {
        self.cancel_send_stage_glide();
        *self.send_stage_user_msg_id.borrow_mut() = None;
        self.needs_send_stage_glide.set(false);
        self.send_stage_spacer.set_size_request(-1, 0);
    }

    fn arm_chat_send_stage(self: &Rc<Self>, user_msg_id: String) {
        self.cancel_send_stage_glide();
        self.disarm_bottom_pin_latch();
        self.user_scrolled_up.set(false);
        *self.send_stage_user_msg_id.borrow_mut() = Some(user_msg_id);
        self.needs_send_stage_glide.set(true);
        self.sync_chat_send_stage_soon(true);
    }

    fn sync_chat_send_stage_soon(self: &Rc<Self>, allow_glide: bool) {
        let vw = Rc::downgrade(self);
        glib::idle_add_local_once(move || {
            if let Some(v) = vw.upgrade() {
                v.sync_chat_send_stage_now(allow_glide);
            }
        });
    }

    fn sync_chat_send_stage_now(self: &Rc<Self>, allow_glide: bool) {
        let stage_id = match self.send_stage_user_msg_id.borrow().clone() {
            Some(id) => id,
            None => return,
        };
        let adj = self.scrolled.vadjustment();
        let viewport_h = adj.page_size().max(self.scrolled.height() as f64);
        if viewport_h <= 20.0 {
            return;
        }
        let rows = self.rendered_rows.borrow();
        let Some(user_idx) = rows.iter().rposition(|r| r.msg_id == stage_id) else {
            drop(rows);
            return;
        };
        let Some(user_rect) = rows[user_idx].widget.compute_bounds(&self.scrolled) else {
            drop(rows);
            return;
        };
        let cur_v = adj.value();
        let user_doc_min_y = cur_v + (user_rect.y() as f64);
        let user_h = (user_rect.height() as f64).max(1.0);
        let last_doc_max_y = rows
            .last()
            .and_then(|r| r.widget.compute_bounds(&self.scrolled))
            .map(|r| cur_v + (r.y() as f64) + (r.height() as f64))
            .unwrap_or(user_doc_min_y + user_h);
        drop(rows);

        let top_limit = 18.0;
        let usable_h = (viewport_h - top_limit - 24.0).max(0.0);
        let active_turn_h = (last_doc_max_y - user_doc_min_y).max(user_h);
        let spacer_h = compute_send_stage_spacer_height(usable_h, active_turn_h, user_h);
        let desired_spacer_i32 = spacer_h.round().max(0.0) as i32;
        if self.send_stage_spacer.height_request() != desired_spacer_i32 {
            self.send_stage_spacer
                .set_size_request(-1, desired_spacer_i32);
            if allow_glide && self.needs_send_stage_glide.get() {
                // Re-enter once GTK commits the updated spacer height to `vadjustment.upper`.
                self.sync_chat_send_stage_soon(true);
                return;
            }
        }

        if !allow_glide || !self.needs_send_stage_glide.get() || self.user_scrolled_up.get() {
            return;
        }
        self.needs_send_stage_glide.set(false);
        let target_v = compute_send_stage_target_y(user_doc_min_y, user_h, top_limit, usable_h);
        let max_v = (adj.upper() - adj.page_size()).max(0.0);
        let clamped_goal = target_v.min(max_v).max(0.0);
        if (clamped_goal - cur_v).abs() <= 0.5 {
            return;
        }
        let animations_enabled = gtk4::Settings::default()
            .map(|s| s.is_gtk_enable_animations())
            .unwrap_or(true);
        if !animations_enabled {
            self.programmatic_scroll.set(true);
            adj.set_value(clamped_goal);
            self.programmatic_scroll.set(false);
            return;
        }

        // Hardware-vsync GdkFrameClock glide (native monitor Hz: 60/120/144/240Hz, cubic ease-out)
        self.cancel_send_stage_glide();
        let gen = self.send_stage_glide_gen.get();
        let start_v = cur_v;
        let start_time = Instant::now();
        let duration_sec = 0.32;
        let vw = Rc::downgrade(self);
        self.scrolled.add_tick_callback(move |_, _| {
            let Some(v) = vw.upgrade() else {
                return glib::ControlFlow::Break;
            };
            if v.send_stage_glide_gen.get() != gen || v.user_scrolled_up.get() {
                return glib::ControlFlow::Break;
            }
            let raw_t = (start_time.elapsed().as_secs_f64() / duration_sec).clamp(0.0, 1.0);
            let inv = 1.0 - raw_t;
            let eased = 1.0 - inv * inv * inv;
            let adj_now = v.scrolled.vadjustment();
            let live_max = (adj_now.upper() - adj_now.page_size()).max(0.0);
            let live_goal = clamped_goal.min(live_max).max(0.0);
            let next_v = start_v + (live_goal - start_v) * eased;
            v.programmatic_scroll.set(true);
            adj_now.set_value(next_v);
            v.programmatic_scroll.set(false);
            if raw_t >= 1.0 {
                glib::ControlFlow::Break
            } else {
                glib::ControlFlow::Continue
            }
        });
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
                // Deadline was extended by newer chunks: reschedule ONE timer for remaining duration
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
        let ok = Button::with_label(t("允许执行", "Allow"));
        ok.add_css_class("milo-primary-btn");

        let c1 = ctrl.clone();
        let sid1 = session_id.to_string();
        let cid1 = card.id.clone();
        let rej_c1 = rej.clone();
        let ok_c1 = ok.clone();
        rej.connect_clicked(move |_| {
            rej_c1.set_sensitive(false);
            ok_c1.set_sensitive(false);
            c1.daemon.fire_rpc(
                "chat.resolveApproval",
                json!({ "sessionId": sid1, "cardId": cid1, "approve": false }),
            );
        });

        let c2 = ctrl.clone();
        let sid2 = session_id.to_string();
        let cid2 = card.id.clone();
        let rej_c2 = rej.clone();
        let ok_c2 = ok.clone();
        ok.connect_clicked(move |_| {
            rej_c2.set_sensitive(false);
            ok_c2.set_sensitive(false);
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

fn should_show_step_target(kind: &str, action_title: &str, target_txt: &str) -> bool {
    if kind == "shell" {
        return false;
    }
    let target = target_txt.trim();
    let action = action_title.trim();
    if target.is_empty() {
        return false;
    }
    if action.is_empty() {
        return true;
    }
    let norm_action = action.to_lowercase();
    let norm_target = target.to_lowercase();
    if norm_action.contains(&norm_target) || norm_target.contains(&norm_action) {
        return false;
    }
    let stripped = norm_target
        .trim_matches(|c| c == '"' || c == '\'' || c == '`')
        .replace("~/", "");
    let stripped = stripped.trim_start_matches('/');
    if !stripped.is_empty() && norm_action.contains(stripped) {
        return false;
    }
    let clean_core = stripped.trim_matches(|c| c == '.' || c == '…' || c == ' ');
    if clean_core.chars().count() >= 8 {
        let probe: String = clean_core.chars().take(12).collect();
        if norm_action.contains(&probe) {
            return false;
        }
    }
    true
}

fn previews_reads(steps: &[BotProcessStep], streaming: bool) -> bool {
    !streaming && steps.len() > 1 && steps.iter().all(|s| {
        !s.is_warning
            && matches!(s.status.trim().to_ascii_lowercase().as_str(), "completed" | "done" | "success")
            && effective_tool_kind(s) == "read"
            && !s.target.trim().is_empty()
            && !matches!(s.tool_name.trim().to_ascii_lowercase().as_str(), "ls" | "list_dir" | "list_directory" | "list_files")
    })
}

fn append_process_rows(card: &GtkBox, steps: &[BotProcessStep], streaming: bool, live: bool) {
    let preview = previews_reads(steps, streaming);
    let fold_middle = steps.len() > 7 && steps[2..steps.len() - 4].iter().all(|s| {
        !s.is_warning && effective_step_status(s, true) == "completed"
            && !matches!(s.status.as_str(), "approval" | "waiting" | "paused")
    });
    if !preview && !fold_middle {
        for step in steps {
            card.append(&build_semantic_process_step_row(step, streaming, live));
        }
        return;
    }

    let preview_box = GtkBox::new(Orientation::Vertical, 6);
    for step in &steps[..2] {
        if preview {
            let line = GtkBox::new(Orientation::Horizontal, 8);
            line.append(&icon_widget(MiloIcon::Check, 13, None, 1.8));
            let path = Label::new(Some(&step.target));
            path.add_css_class("milo-mono");
            path.add_css_class("milo-secondary");
            path.set_ellipsize(pango::EllipsizeMode::Middle);
            path.set_tooltip_text(Some(&step.target));
            line.append(&path);
            preview_box.append(&line);
        } else {
            preview_box.append(&build_semantic_process_step_row(step, streaming, live));
        }
    }
    card.append(&preview_box);
    let hidden = if preview { steps } else { &steps[2..steps.len() - 4] };
    let count = hidden.len();
    let label = match (is_english(), preview) {
        (true, true) => format!("Show all {count} steps"),
        (true, false) => format!("Show {count} more steps"),
        (false, true) => format!("查看全部 {count} 步"),
        (false, false) => format!("展开中间 {count} 步"),
    };
    let expand = Button::with_label(&label);
    expand.add_css_class("milo-trace-header");
    expand.add_css_class("milo-secondary");
    expand.set_halign(Align::Start);
    card.append(&expand);
    let details = Revealer::new();
    details.set_transition_type(RevealerTransitionType::SlideDown);
    details.set_transition_duration(220);
    card.append(&details);
    let rows = hidden.to_vec();
    expand.connect_clicked(move |button| {
        let list = GtkBox::new(Orientation::Vertical, 6);
        for step in &rows {
            list.append(&build_semantic_process_step_row(step, streaming, live));
        }
        details.set_child(Some(&list));
        if preview {
            preview_box.set_visible(false);
        }
        button.set_visible(false);
        details.set_reveal_child(true);
    });
    if !preview {
        for step in &steps[steps.len() - 4..] {
            card.append(&build_semantic_process_step_row(step, streaming, live));
        }
    }
}

#[test]
fn read_preview_requires_settled_successful_files() {
    let read = BotProcessStep {
        status: "completed".into(),
        tool_kind: "read".into(),
        target: "src/report.rs".into(),
        ..Default::default()
    };
    let mut steps = vec![read; 12];
    assert!(previews_reads(&steps, false));
    assert!(!previews_reads(&steps, true));
    steps[4].is_warning = true;
    assert!(!previews_reads(&steps, false));
    steps[4].is_warning = false;
    steps[4].status = "approval".into();
    assert!(!previews_reads(&steps, false));
}

#[test]
fn full_execution_log_preview_and_report_preserve_long_outputs() {
    let (short_prev, short_trunc) = format_step_output_inline_preview("line1\nline2\nline3");
    assert!(!short_trunc);
    assert_eq!(short_prev, "line1\nline2\nline3");

    let long_out = (1..=20)
        .map(|i| format!("12-24 10:14:{i:02} charge={}", 6100 + i))
        .collect::<Vec<_>>()
        .join("\n");
    let (long_prev, long_trunc) = format_step_output_inline_preview(&long_out);
    assert!(long_trunc);
    assert!(long_prev.ends_with('…'));

    let step = BotProcessStep {
        title: "终端命令执行".into(),
        command: "adb shell dumpsys batterystats".into(),
        duration_label: "1.8s".into(),
        output_log: long_out.clone(),
        status: "completed".into(),
        tool_kind: "shell".into(),
        ..Default::default()
    };
    let report = format_full_execution_log_report(&[step], "检查完整电池日志");
    assert!(report.contains("检查完整电池日志"));
    assert!(report.contains("$ adb shell dumpsys batterystats"));
    assert!(report.contains("charge=6120"));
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
    top.set_valign(Align::Center);
    if is_running {
        let dot = make_live_dot();
        dot.set_valign(Align::Center);
        top.append(&dot);
    } else {
        let st_ic = icon_widget(
            if is_failed {
                MiloIcon::CloseCircle
            } else {
                MiloIcon::Check
            },
            12,
            None,
            2.0,
        );
        st_ic.set_valign(Align::Center);
        top.append(&st_ic);
    }
    let tool_ic = icon_widget(icon_for_tool_kind(kind), 13, None, 1.9);
    tool_ic.set_valign(Align::Center);
    top.append(&tool_ic);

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
                if lbl.root().is_none() {
                    return glib::ControlFlow::Break;
                }
                if !lbl.is_mapped() {
                    return glib::ControlFlow::Continue;
                }
                let next = format_step_duration(&step_clone, true);
                if lbl.text() != next {
                    lbl.set_text(&next);
                }
                glib::ControlFlow::Continue
            });
        }
        top.append(&d_lbl);
    }
    row.append(&top);

    let target_txt = step_target_text(step);
    if kind == "shell" {
        let cleaned_cmd = crate::state::clean_shell_command_preview(&step.command);
        let cmd_text = if !cleaned_cmd.is_empty() {
            cleaned_cmd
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
        if should_show_step_target(kind, &action_title, &target_txt) {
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
            sc.set_propagate_natural_height(true);
            sc.set_child(Some(&chips_box));
            row.append(&sc);
        }
    }

    let trimmed_out = step.output_log.trim();
    if !trimmed_out.is_empty() && (!group_is_live || is_failed) {
        let (preview, is_truncated) = format_step_output_inline_preview(trimmed_out);
        let out_lbl = Label::new(Some(&preview));
        out_lbl.add_css_class("milo-muted");
        out_lbl.set_xalign(0.0);
        out_lbl.set_wrap(true);
        out_lbl.set_wrap_mode(pango::WrapMode::WordChar);
        out_lbl.set_selectable(true);
        row.append(&out_lbl);

        if is_truncated {
            let toggle_btn = Button::with_label(t("查看完整日志", "View full log"));
            toggle_btn.add_css_class("milo-chip-btn");
            toggle_btn.set_halign(Align::Start);
            let expanded = Rc::new(Cell::new(false));
            let full_txt = trimmed_out.to_string();
            let prev_txt = preview;
            let lbl_ref = out_lbl.clone();
            let exp_ref = expanded.clone();
            toggle_btn.connect_clicked(move |btn| {
                let next = !exp_ref.get();
                exp_ref.set(next);
                if next {
                    lbl_ref.set_text(&full_txt);
                    btn.set_label(t("收起完整日志", "Collapse full log"));
                } else {
                    lbl_ref.set_text(&prev_txt);
                    btn.set_label(t("查看完整日志", "View full log"));
                }
            });
            row.append(&toggle_btn);
        }
    }

    row
}

pub(crate) fn format_full_execution_log_report(steps: &[BotProcessStep], thinking: &str) -> String {
    let mut parts: Vec<String> = Vec::new();
    let th = thinking.trim();
    if !th.is_empty() {
        parts.push(format!("[{}]\n{th}", t("思考过程", "Thinking Process")));
    }
    for (idx, st) in steps.iter().enumerate() {
        let title = step_action_title(st);
        let target = step_target_text(st);
        let mut header = format!("#{} {}", idx + 1, title);
        if !target.is_empty() && !title.to_lowercase().contains(&target.to_lowercase()) {
            header.push_str(&format!(" · {target}"));
        }
        let dur = st.duration_label.trim();
        if !dur.is_empty() {
            header.push_str(&format!(" ({dur})"));
        }
        let mut lines = vec![header];
        let cmd = st.command.trim();
        if !cmd.is_empty() {
            lines.push(format!("$ {cmd}"));
        }
        let out = st.output_log.trim();
        if !out.is_empty() {
            lines.push(out.to_string());
        }
        parts.push(lines.join("\n"));
    }
    parts.join("\n\n")
}

pub(crate) fn build_full_execution_log_button(
    ctrl: &Rc<AppController>,
    steps: &[BotProcessStep],
    thinking: &str,
) -> Button {
    let btn = Button::with_label(t("查看完整日志", "View full log"));
    btn.add_css_class("milo-chip-btn");
    btn.set_halign(Align::Start);
    let steps_owned = steps.to_vec();
    let think_owned = thinking.trim().to_string();
    let c_ref = ctrl.clone();
    btn.connect_clicked(move |b| {
        let report = format_full_execution_log_report(&steps_owned, &think_owned);
        let win = gtk4::Window::builder()
            .title(t("执行日志", "Execution Log"))
            .default_width(640)
            .default_height(480)
            .modal(true)
            .build();
        if let Some(parent) = b.root().and_then(|r| r.downcast::<gtk4::Window>().ok()) {
            win.set_transient_for(Some(&parent));
        }
        let root = GtkBox::new(Orientation::Vertical, 10);
        root.set_margin_top(14);
        root.set_margin_bottom(14);
        root.set_margin_start(14);
        root.set_margin_end(14);

        let hdr = GtkBox::new(Orientation::Horizontal, 8);
        let title_lbl = Label::new(Some(t("执行日志", "Execution Log")));
        title_lbl.add_css_class("milo-title");
        title_lbl.set_xalign(0.0);
        title_lbl.set_hexpand(true);
        hdr.append(&title_lbl);

        let copy_btn = Button::with_label(t("复制全部", "Copy all"));
        copy_btn.add_css_class("milo-chip-btn");
        let c_copy = c_ref.clone();
        let rep_copy = report.clone();
        copy_btn.connect_clicked(move |_| {
            c_copy.copy_to_clipboard(&rep_copy, t("已复制完整日志", "Full log copied"));
        });
        hdr.append(&copy_btn);
        root.append(&hdr);

        let sc = ScrolledWindow::new();
        sc.set_vexpand(true);
        sc.set_hexpand(true);
        let body_lbl = Label::new(Some(&report));
        body_lbl.add_css_class("milo-mono");
        body_lbl.set_xalign(0.0);
        body_lbl.set_yalign(0.0);
        body_lbl.set_wrap(true);
        body_lbl.set_wrap_mode(pango::WrapMode::WordChar);
        body_lbl.set_selectable(true);
        sc.set_child(Some(&body_lbl));
        root.append(&sc);

        win.set_child(Some(&root));
        win.present();
    });
    btn
}

pub(crate) fn format_step_output_inline_preview(trimmed_out: &str) -> (String, bool) {
    let mut lines_iter = trimmed_out.lines();
    let mut preview_lines = Vec::with_capacity(3);
    for _ in 0..3 {
        if let Some(l) = lines_iter.next() {
            preview_lines.push(l);
        } else {
            break;
        }
    }
    let has_more_lines = lines_iter.next().is_some();
    let joined = preview_lines.join("\n");
    let char_count = joined.chars().count();
    if char_count > 320 {
        let clipped: String = joined.chars().take(320).collect();
        (format!("{clipped}…"), true)
    } else if has_more_lines {
        (format!("{joined}…"), true)
    } else {
        (trimmed_out.to_string(), false)
    }
}

/// Display-vsync critically damped height spring for smooth GTK4 model-selector popover transitions.
pub(crate) struct PopoverHeightSpring {
    pos: Cell<f64>,
    vel: Cell<f64>,
    target: Cell<f64>,
    last_us: Cell<i64>,
    active: Cell<bool>,
}

impl PopoverHeightSpring {
    pub(crate) fn new(initial: i32) -> Rc<Self> {
        Rc::new(Self {
            pos: Cell::new(initial as f64),
            vel: Cell::new(0.0),
            target: Cell::new(initial as f64),
            last_us: Cell::new(0),
            active: Cell::new(false),
        })
    }

    pub(crate) fn animate_to(self: &Rc<Self>, sc: &ScrolledWindow, next_height: i32) {
        let tgt = next_height as f64;
        self.target.set(tgt);
        if (self.pos.get() - tgt).abs() < 0.5 {
            self.pos.set(tgt);
            self.vel.set(0.0);
            self.active.set(false);
            sc.set_min_content_height(next_height);
            sc.set_max_content_height(next_height);
            return;
        }
        if self.active.get() {
            return;
        }
        self.active.set(true);
        self.last_us.set(0);
        let h = self.clone();
        sc.add_tick_callback(move |w, clock| {
            if !h.active.get() {
                return glib::ControlFlow::Break;
            }
            let now_us = clock.frame_time();
            let prev_us = h.last_us.replace(now_us);
            let dt = if prev_us <= 0 || now_us <= prev_us {
                1.0 / 60.0
            } else {
                (now_us - prev_us) as f64 / 1_000_000.0
            };
            let (next_pos, next_vel, settled) =
                step_model_popover_height_spring(h.pos.get(), h.vel.get(), h.target.get(), dt);
            h.pos.set(next_pos);
            h.vel.set(next_vel);
            let px = next_pos.round().max(54.0) as i32;
            w.set_min_content_height(px);
            w.set_max_content_height(px);
            if settled {
                h.active.set(false);
                glib::ControlFlow::Break
            } else {
                glib::ControlFlow::Continue
            }
        });
    }

    pub(crate) fn stop(&self) {
        self.active.set(false);
    }
}

/// Builds a unified framed model-list page inside `.milo-model-list-card` (matches Android & macOS 1:1).
pub(crate) fn build_model_rows_box(
    models: &[&ModelOption],
    is_selected: impl Fn(&ModelOption) -> bool,
    on_pick: Rc<dyn Fn(ModelOption)>,
) -> GtkBox {
    let vbox = GtkBox::new(Orientation::Vertical, 0);
    if models.is_empty() {
        let empty = Label::new(Some(t("暂无可用模型", "No models available")));
        empty.add_css_class("milo-muted");
        empty.set_halign(Align::Center);
        empty.set_valign(Align::Center);
        empty.set_margin_top(16);
        empty.set_margin_bottom(16);
        vbox.append(&empty);
        return vbox;
    }
    let last_idx = models.len() - 1;
    for (idx, m) in models.iter().enumerate() {
        let sel = is_selected(m);
        let btn = Button::new();
        btn.add_css_class("milo-model-row");
        let r = GtkBox::new(Orientation::Horizontal, 10);
        r.set_valign(Align::Center);
        r.append(&provider_icon_widget(&m.provider, 17));
        let col = GtkBox::new(Orientation::Vertical, 1);
        col.set_hexpand(true);
        let nl = Label::new(Some(&m.name));
        nl.add_css_class("milo-model-row-title");
        if sel {
            nl.add_css_class("selected");
        }
        nl.set_xalign(0.0);
        nl.set_ellipsize(pango::EllipsizeMode::End);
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
        tl.set_ellipsize(pango::EllipsizeMode::End);
        col.append(&nl);
        col.append(&tl);
        r.append(&col);
        if sel {
            r.append(&icon_widget(MiloIcon::Check, 15, None, 2.1));
        }
        btn.set_child(Some(&r));

        let pick = on_pick.clone();
        let opt_c = (*m).clone();
        btn.connect_clicked(move |_| {
            pick(opt_c.clone());
        });
        vbox.append(&btn);
        if idx < last_idx {
            let div = GtkBox::new(Orientation::Horizontal, 0);
            div.add_css_class("milo-model-divider");
            vbox.append(&div);
        }
    }
    vbox
}

fn build_model_selector_popover(ctrl: &Rc<AppController>, session_id: &str) -> Popover {
    const MAX_LIST_H: i32 = 274;
    let pop = Popover::new();
    let root = GtkBox::new(Orientation::Vertical, 10);
    root.set_width_request(368);
    root.set_margin_top(4);
    root.set_margin_bottom(4);
    root.set_margin_start(4);
    root.set_margin_end(4);

    let (init_prov_name, init_perm, catalog, providers_list) = {
        let st = ctrl.state.borrow();
        let sess = st.sessions.iter().find(|s| s.id == session_id);
        let p = sess.map(|s| s.provider_name.clone()).unwrap_or_default();
        let perm = sess
            .map(|s| s.permission.clone())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "AUTO_EDIT".to_string());
        let providers = st.configured_providers_for_selector(Some(&p));
        (p, perm, st.model_catalog.clone(), providers)
    };

    let init_prov = if providers_list.contains(&init_prov_name) {
        init_prov_name
    } else {
        providers_list.first().cloned().unwrap_or_default()
    };
    let active_prov = Rc::new(RefCell::new(init_prov.clone()));
    let page_seq = Rc::new(Cell::new(0u64));

    // 1. Execution Permission Segmented Track (persistent buttons for smooth CSS transitions)
    let perm_track = GtkBox::new(Orientation::Horizontal, 2);
    perm_track.add_css_class("milo-segmented-track");
    perm_track.set_homogeneous(true);
    let perm_codes = ["READ_ONLY", "APPROVAL", "AUTO_EDIT", "FULL_ACCESS"];
    let perm_btns: Rc<Vec<(String, Button)>> = Rc::new(
        perm_codes
            .iter()
            .map(|code| {
                let (lbl, hint) = permission_label(code);
                let b = Button::with_label(lbl);
                b.add_css_class("milo-seg-btn");
                b.set_tooltip_text(Some(hint));
                if init_perm.eq_ignore_ascii_case(code) {
                    b.add_css_class("active");
                }
                perm_track.append(&b);
                ((*code).to_string(), b)
            })
            .collect(),
    );
    for (code, btn) in perm_btns.iter() {
        let c_p = ctrl.clone();
        let sid_p = session_id.to_string();
        let code_c = code.clone();
        let all_btns = perm_btns.clone();
        btn.connect_clicked(move |_| {
            for (k, b) in all_btns.iter() {
                if k.eq_ignore_ascii_case(&code_c) {
                    b.add_css_class("active");
                } else {
                    b.remove_css_class("active");
                }
            }
            mutate_live_session(&c_p, &sid_p, |next| {
                next.permission = code_c.clone();
            });
        });
    }
    root.append(&perm_track);

    // 2. Reasoning Effort Segmented Track + Compact Fast Track beside it
    let effort_fast_row = GtkBox::new(Orientation::Horizontal, 6);
    effort_fast_row.set_valign(Align::Center);
    root.append(&effort_fast_row);

    // 3. Provider Vertical-Tab Segmented Track (persistent buttons so CSS transitions & scroll stay smooth)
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
                if *p_name == init_prov {
                    tb.add_css_class("active");
                }
                if !enabled && *p_name != init_prov {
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
                lbl.set_ellipsize(pango::EllipsizeMode::End);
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
        root.append(&prov_outer);
    } else if !providers_list.is_empty() {
        root.append(&prov_track);
    }

    // 4. Framed Model List Card (.milo-model-list-card) with Stack Crossfade/Slide + Frame-Clock Height Spring
    let init_count = catalog.iter().filter(|m| m.provider == init_prov).count();
    let init_list_h = compute_model_list_target_height(init_count, MAX_LIST_H);
    let height_spring = PopoverHeightSpring::new(init_list_h);

    let model_card = GtkBox::new(Orientation::Vertical, 0);
    model_card.add_css_class("milo-model-list-card");
    model_card.set_overflow(gtk4::Overflow::Hidden);

    let list_stack = Stack::new();
    list_stack.set_vhomogeneous(false);
    list_stack.set_hhomogeneous(true);
    list_stack.set_transition_duration(180);
    list_stack.set_transition_type(StackTransitionType::Crossfade);

    let sc = ScrolledWindow::new();
    sc.set_policy(gtk4::PolicyType::Never, gtk4::PolicyType::Automatic);
    sc.set_min_content_height(init_list_h);
    sc.set_max_content_height(init_list_h);
    sc.set_child(Some(&list_stack));
    model_card.append(&sc);
    root.append(&model_card);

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
        let sid_c = session_id.to_string();
        let ef_self = refresh_effort_fn.clone();

        *refresh_effort_fn.borrow_mut() = Some(Box::new(move || {
            clear_box(&ef_row_c);
            let live_sess = ctrl_c
                .state
                .borrow()
                .sessions
                .iter()
                .find(|s| s.id == sid_c)
                .cloned();
            let (cur_prov_sel, cur_mdl_sel, cur_eff_sel, cur_fast_sel) = live_sess
                .as_ref()
                .map(|s| {
                    (
                        s.provider_name.clone(),
                        s.model_name.clone(),
                        s.reasoning_effort.clone(),
                        s.fast_mode,
                    )
                })
                .unwrap_or_default();

            let selected_opt = find_model_option(&catalog_c, &cur_prov_sel, &cur_mdl_sel);
            let supported_efforts: Vec<String> = selected_opt
                .map(|o| o.supported_efforts.clone())
                .unwrap_or_else(|| vec!["LOW".into(), "MEDIUM".into(), "HIGH".into()]);
            let show_fast = selected_opt.map(|o| o.supports_fast_mode).unwrap_or(false);

            if !supported_efforts.is_empty() {
                let eff_track = GtkBox::new(Orientation::Horizontal, 2);
                eff_track.add_css_class("milo-segmented-track");
                eff_track.set_homogeneous(true);
                eff_track.set_hexpand(true);
                let active_eff = selected_opt
                    .map(|o| o.coerce_effort(&cur_eff_sel))
                    .unwrap_or_else(|| cur_eff_sel.clone());
                for eff in &supported_efforts {
                    let b = Button::with_label(effort_label(eff));
                    b.add_css_class("milo-seg-btn");
                    if active_eff.eq_ignore_ascii_case(eff) {
                        b.add_css_class("active");
                    }
                    let c = ctrl_c.clone();
                    let sid_e = sid_c.clone();
                    let eff_val = eff.clone();
                    let ef_ref = ef_self.clone();
                    b.connect_clicked(move |_| {
                        mutate_live_session(&c, &sid_e, |next| {
                            next.reasoning_effort = eff_val.clone();
                        });
                        if let Some(f) = ef_ref.borrow().as_ref() {
                            f();
                        }
                    });
                    eff_track.append(&b);
                }
                ef_row_c.append(&eff_track);
            }

            if show_fast {
                let fast_track = GtkBox::new(Orientation::Horizontal, 0);
                fast_track.add_css_class("milo-segmented-track");
                let fast_btn = Button::new();
                fast_btn.add_css_class("milo-fast-seg-btn");
                if cur_fast_sel {
                    fast_btn.add_css_class("active");
                }
                let fb = GtkBox::new(Orientation::Horizontal, 4);
                fb.set_halign(Align::Center);
                fb.set_valign(Align::Center);
                let pal_f = ctrl_c.palette();
                fb.append(&icon_widget(
                    MiloIcon::Zap,
                    13,
                    if cur_fast_sel {
                        Some(&pal_f.accent)
                    } else {
                        None
                    },
                    1.9,
                ));
                fb.append(&Label::new(Some("Fast")));
                fast_btn.set_child(Some(&fb));
                let c_f = ctrl_c.clone();
                let sid_f = sid_c.clone();
                let ef_ref = ef_self.clone();
                fast_btn.connect_clicked(move |_| {
                    mutate_live_session(&c_f, &sid_f, |next| {
                        next.fast_mode = !next.fast_mode;
                    });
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
        let sc_c = sc.clone();
        let hs_c = height_spring.clone();
        let active_prov_c = active_prov.clone();
        let catalog_c = catalog.clone();
        let ctrl_c = ctrl.clone();
        let sid_c = session_id.to_string();
        let seq_c = page_seq.clone();
        let ef_ref = refresh_effort_fn.clone();
        let rm_self = render_models_fn.clone();

        *render_models_fn.borrow_mut() = Some(Box::new(move |direction: i32| {
            let cur_p = active_prov_c.borrow().clone();
            let (cur_prov_sel, cur_mdl_sel) = ctrl_c
                .state
                .borrow()
                .sessions
                .iter()
                .find(|s| s.id == sid_c)
                .map(|s| (s.provider_name.clone(), s.model_name.clone()))
                .unwrap_or_default();

            let models: Vec<&ModelOption> =
                catalog_c.iter().filter(|m| m.provider == cur_p).collect();
            let target_h = compute_model_list_target_height(models.len(), MAX_LIST_H);

            let c_pick = ctrl_c.clone();
            let sid_pick = sid_c.clone();
            let ef_pick = ef_ref.clone();
            let rm_pick = rm_self.clone();
            let on_pick: Rc<dyn Fn(ModelOption)> = Rc::new(move |model_opt: ModelOption| {
                mutate_live_session(&c_pick, &sid_pick, |next| {
                    next.provider_name = model_opt.provider.clone();
                    next.model_name = model_opt.name.clone();
                    let desired = if !model_opt.default_effort.is_empty() {
                        &model_opt.default_effort
                    } else {
                        &next.reasoning_effort
                    };
                    next.reasoning_effort = model_opt.coerce_effort(desired);
                    next.fast_mode = next.fast_mode && model_opt.supports_fast_mode;
                });
                if let Some(f) = ef_pick.borrow().as_ref() {
                    f();
                }
                if let Some(f) = rm_pick.borrow().as_ref() {
                    f(0);
                }
            });

            let rows = build_model_rows_box(
                &models,
                |m| m.name == cur_mdl_sel && m.provider == cur_prov_sel,
                on_pick,
            );

            let prev_child = list_stack_c.visible_child();
            let next_id = seq_c.get().wrapping_add(1);
            seq_c.set(next_id);
            let page_name = format!("m_{next_id}");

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

    for (idx, (p_name, btn)) in prov_btns.iter().enumerate() {
        let pn = p_name.clone();
        let ap = active_prov.clone();
        let all_prov = prov_btns.clone();
        let all_names = providers_list.clone();
        let catalog_p = catalog.clone();
        let ctrl_p = ctrl.clone();
        let sid_p = session_id.to_string();
        let ef_ref = refresh_effort_fn.clone();
        let rm_ref = render_models_fn.clone();
        btn.connect_clicked(move |_| {
            if !ctrl_p.state.borrow().is_provider_enabled(&pn) {
                ctrl_p.show_toast(&format!(
                    "{}",
                    if is_english() {
                        format!("\"{pn}\" is disabled. Re-enable it in Settings")
                    } else {
                        format!("「{pn}」通道已停用，可在设置中重新启用")
                    }
                ));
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
            if let Some(first_opt) = catalog_p.iter().find(|m| m.provider == pn) {
                let opt_c = first_opt.clone();
                mutate_live_session(&ctrl_p, &sid_p, |next| {
                    next.provider_name = opt_c.provider.clone();
                    next.model_name = opt_c.name.clone();
                    let desired = if !opt_c.default_effort.is_empty() {
                        &opt_c.default_effort
                    } else {
                        &next.reasoning_effort
                    };
                    next.reasoning_effort = opt_c.coerce_effort(desired);
                    next.fast_mode = next.fast_mode && opt_c.supports_fast_mode;
                });
            }
            if let Some(f) = ef_ref.borrow().as_ref() {
                f();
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

    pop.set_child(Some(&root));
    pop
}

#[cfg(test)]
mod ux_review_tests {
    use super::*;
    use crate::models::{Attachment, ChatFontScale, ThemeColorPreset};
    use crate::theme::MiloPalette;

    fn sample_msg(id: &str, is_user: bool, text: &str) -> ChatMessage {
        ChatMessage {
            id: id.into(),
            is_user,
            text: text.into(),
            timestamp: "刚刚".into(),
            ..Default::default()
        }
    }

    fn sample_session(locked: bool, archived: bool, msgs: Vec<ChatMessage>) -> ChatSession {
        ChatSession {
            id: "sess_ux".into(),
            title: "UX".into(),
            group_label: "今天".into(),
            model_name: "Sonnet".into(),
            updated_at: "刚刚".into(),
            messages: msgs,
            provider_name: "Claude".into(),
            reasoning_effort: "HIGH".into(),
            permission: "AUTO_EDIT".into(),
            is_locked: locked,
            is_archived: archived,
            message_seq: 1,
            ..Default::default()
        }
    }

    #[test]
    fn queue_replies_must_confirm_the_requested_action() {
        assert!(!queue_action_accepted(&json!({}), false));
        assert!(!queue_action_accepted(&json!({"promoted":false, "removed":true}), true));
        assert!(queue_action_accepted(&json!({"promoted":true}), true));
        assert!(queue_action_accepted(&json!({"removed":true}), false));
    }

    #[test]
    fn test_can_regenerate_assistant_message_guards() {
        let u = sample_msg("u1", true, "explain");
        let a = sample_msg("a1", false, "answer");
        assert!(can_regenerate_assistant_message(
            &sample_session(false, false, vec![u.clone(), a.clone()]),
            "a1"
        ));
        assert!(!can_regenerate_assistant_message(
            &sample_session(true, false, vec![u.clone(), a.clone()]),
            "a1"
        ));
        assert!(!can_regenerate_assistant_message(
            &sample_session(false, true, vec![u.clone(), a.clone()]),
            "a1"
        ));
        assert!(!can_regenerate_assistant_message(
            &sample_session(false, false, vec![a.clone(), u.clone()]),
            "a1"
        ));
        let mut att_user = sample_msg("u_att", true, "   ");
        att_user.attachments.push(Attachment {
            id: "att1".into(),
            kind: "IMAGE".into(),
            name: "shot.png".into(),
            ..Default::default()
        });
        assert!(can_regenerate_assistant_message(
            &sample_session(false, false, vec![att_user, a]),
            "a1"
        ));
    }

    #[test]
    fn test_code_snippet_markdown_full_copy_and_fingerprint() {
        let mut m = sample_msg("a_code", false, "摘要");
        let pal = MiloPalette::resolve(false, ThemeColorPreset::OBSIDIAN, "");
        let fp_plain = chat_message_fingerprint(&m, "Claude", "Sonnet", false, false, true, &pal, ChatFontScale::STANDARD);
        m.code_snippet = Some("fn main() {}".into());
        m.code_language = Some("rust".into());
        let fp_code = chat_message_fingerprint(&m, "Claude", "Sonnet", false, false, true, &pal, ChatFontScale::STANDARD);
        let fp_ro = chat_message_fingerprint(&m, "Claude", "Sonnet", false, true, false, &pal, ChatFontScale::STANDARD);
        assert_ne!(fp_plain, fp_code);
        assert_ne!(fp_code, fp_ro);
        assert_eq!(
            format_standalone_code_snippet_markdown(&m).as_deref(),
            Some("```rust\nfn main() {}\n```")
        );
        assert_eq!(full_copy_text_for_message(&m), "摘要\n\n```rust\nfn main() {}\n```");

        m.text = "  ".into();
        assert_eq!(full_copy_text_for_message(&m), "```rust\nfn main() {}\n```");
    }

    #[test]
    fn test_offline_composer_guard_and_non_destructive_draft_restore() {
        assert_eq!(can_submit_composer(false, false, false, "hello", &[]), Err("not_connected"));
        assert_eq!(can_submit_composer(true, true, false, "hello", &[]), Err("read_only"));
        assert_eq!(can_submit_composer(true, false, true, "hello", &[]), Err("read_only"));
        assert_eq!(can_submit_composer(true, false, false, "hello", &[]), Ok(()));
        assert_eq!(restore_failed_draft_without_overwriting("", "failed prompt"), "failed prompt");
        assert_eq!(restore_failed_draft_without_overwriting("new typing", "failed prompt"), "new typing");
    }
}
