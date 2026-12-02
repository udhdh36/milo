use crate::models::*;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BotReadWatermark {
    #[serde(default)]
    pub read_seq: i64,
    #[serde(default)]
    pub last_read_bubble_id: String,
    #[serde(default)]
    pub read_topic_ids: HashSet<String>,
    #[serde(default)]
    pub read_side_chat_ids: HashSet<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BotMarkReadRequest {
    pub conversation_id: String,
    pub topic_id: Option<String>,
    pub side_chat_id: Option<String>,
    pub clear_all_scopes: bool,
}

/// Complete reactive client state synchronized with `milod` + per-device UI navigation state.
#[allow(dead_code)]
pub struct AppState {
    // Connection state
    pub connected: bool,
    pub connection_status: String,
    pub safety_code: Option<String>,
    pub rev: u64,
    pub host_info: HostInfo,

    // Synced domain state (from milod)
    pub projects: Vec<Project>,
    pub sessions: Vec<ChatSession>,
    pub bots: Vec<BotContact>,
    pub bot_conversations: Vec<BotConversation>,
    pub scheduled_tasks: Vec<ScheduledTask>,
    pub provider_subscriptions: Vec<ProviderSubscription>,
    pub model_catalog: Vec<ModelOption>,
    pub quota: QuotaSnapshot,
    pub connected_hosts: Vec<ConnectedHost>,
    pub settings: ExecutionSettings,
    pub plugins: Vec<PluginItem>,
    pub provider_configs: HashMap<String, ProviderUserConfig>,

    // On-demand inspector caches
    pub git_statuses: HashMap<String, GitStatusSummary>,
    pub workspace_scripts: HashMap<String, Vec<WorkspaceScript>>,
    pub pull_requests: HashMap<String, Vec<PullRequestSummary>>,
    pub issues: HashMap<String, Vec<IssueSummary>>,

    // Local UI navigation & view state
    pub prefs: DesktopPrefs,
    pub active_dock: ActiveDock,
    pub chat_sub_page: ChatSubPage,
    pub active_session_id: String,
    pub viewing_project_id: Option<String>,
    pub bot_sub_tab: BotSubTab,
    pub bot_view_mode: BotViewMode,
    pub active_bot_conv_id: Option<String>,
    pub viewing_bot_profile_id: Option<String>,
    pub panel_section: PanelSection,
    pub inspector_tab: InspectorTab,
    pub sidebar_search: String,
    pub bot_search: String,
    pub plugin_search: String,

    // Local staged attachments & expanded states
    pub staged_attachments: HashMap<String, Vec<Attachment>>,
    pub bot_staged_attachments: HashMap<String, Vec<Attachment>>,
    pub expanded_thinking: HashSet<String>,
    pub expanded_steps: HashSet<String>,
    pub bot_reply_quote: Option<BotReplyQuote>,

    // Persistent bot read watermarks & queued offline markRead RPCs
    pub bot_read_watermarks: HashMap<String, BotReadWatermark>,
    pub pending_bot_mark_reads: HashMap<String, BotMarkReadRequest>,

    // Pending UI toast & system theme tracking
    pub system_is_dark: bool,
    pub toast_message: Option<String>,
    pub dismissed_approval_ids: HashSet<String>,
}

impl AppState {
    pub fn new(system_is_dark: bool) -> Self {
        let prefs = load_prefs();
        Self {
            connected: false,
            connection_status: "正在连接本地守护进程…".into(),
            safety_code: None,
            rev: 0,
            host_info: HostInfo::default(),
            projects: Vec::new(),
            sessions: Vec::new(),
            bots: Vec::new(),
            bot_conversations: Vec::new(),
            scheduled_tasks: Vec::new(),
            provider_subscriptions: Vec::new(),
            model_catalog: default_model_catalog(),
            quota: QuotaSnapshot {
                plan_name: "Milo".into(),
                remaining_percent: 100,
                ..Default::default()
            },
            connected_hosts: Vec::new(),
            settings: ExecutionSettings {
                default_provider_name: "Antigravity".into(),
                default_model_name: "Gemini 3 Pro".into(),
                default_reasoning_effort: "HIGH".into(),
                default_model_permission: "APPROVAL".into(),
                mid_turn_send_mode: "QUEUE".into(),
                default_projects_root_path: dirs::home_dir()
                    .map(|h| h.join("Projects").display().to_string())
                    .unwrap_or_else(|| "~/Projects".into()),
                default_branch_prefix: "milo/".into(),
                worktree_location_mode: "CENTRAL_CACHE".into(),
                ..Default::default()
            },
            plugins: Vec::new(),
            provider_configs: HashMap::new(),
            git_statuses: HashMap::new(),
            workspace_scripts: HashMap::new(),
            pull_requests: HashMap::new(),
            issues: HashMap::new(),
            prefs,
            active_dock: ActiveDock::Chat,
            chat_sub_page: ChatSubPage::Chat,
            active_session_id: String::new(),
            viewing_project_id: None,
            bot_sub_tab: BotSubTab::Messages,
            bot_view_mode: BotViewMode::Chat,
            active_bot_conv_id: None,
            viewing_bot_profile_id: None,
            panel_section: PanelSection::Overview,
            inspector_tab: InspectorTab::Diff,
            sidebar_search: String::new(),
            bot_search: String::new(),
            plugin_search: String::new(),
            staged_attachments: HashMap::new(),
            bot_staged_attachments: HashMap::new(),
            expanded_thinking: HashSet::new(),
            expanded_steps: HashSet::new(),
            bot_reply_quote: None,
            bot_read_watermarks: load_bot_read_watermarks(),
            pending_bot_mark_reads: HashMap::new(),
            system_is_dark,
            toast_message: None,
            dismissed_approval_ids: HashSet::new(),
        }
    }

    pub fn has_uploading_attachments(list: &[Attachment]) -> bool {
        list.iter().any(|a| {
            matches!(
                a.upload_status,
                AttachmentUploadStatus::Preparing | AttachmentUploadStatus::Uploading
            )
        })
    }

    pub fn has_failed_attachments(list: &[Attachment]) -> bool {
        list.iter()
            .any(|a| a.upload_status == AttachmentUploadStatus::Failed)
    }

    pub fn mutate_staged_attachment<F: FnMut(&mut Attachment)>(
        &mut self,
        attachment_id: &str,
        mut f: F,
    ) -> Option<bool> {
        for list in self.staged_attachments.values_mut() {
            if let Some(a) = list.iter_mut().find(|x| x.id == attachment_id) {
                f(a);
                return Some(false); // false => chat scope
            }
        }
        for list in self.bot_staged_attachments.values_mut() {
            if let Some(a) = list.iter_mut().find(|x| x.id == attachment_id) {
                f(a);
                return Some(true); // true => bot scope
            }
        }
        None
    }

    pub fn is_bot_conv_actively_viewed(&self, conv_id: &str) -> bool {
        self.active_dock == ActiveDock::Bot
            && self.bot_view_mode == BotViewMode::Chat
            && self.active_bot_conv_id.as_deref() == Some(conv_id)
    }

    pub fn record_bot_read_watermark(
        &mut self,
        conv: &BotConversation,
        topic_id: Option<&str>,
        side_chat_id: Option<&str>,
        clear_all_scopes: bool,
    ) {
        let latest = latest_bot_conv_bubble_id(conv);
        let entry = self
            .bot_read_watermarks
            .entry(conv.id.clone())
            .or_default();
        if conv.read_seq > entry.read_seq {
            entry.read_seq = conv.read_seq;
        }
        if !latest.is_empty() {
            entry.last_read_bubble_id = latest;
        }
        if clear_all_scopes {
            for t in &conv.topics {
                entry.read_topic_ids.insert(t.id.clone());
            }
            for s in &conv.side_chats {
                entry.read_side_chat_ids.insert(s.id.clone());
            }
        } else {
            if let Some(tid) = topic_id.or(conv.active_topic_id.as_deref()) {
                if !tid.is_empty() {
                    entry.read_topic_ids.insert(tid.to_string());
                }
            }
            if let Some(sid) = side_chat_id.or(conv.active_side_chat_id.as_deref()) {
                if !sid.is_empty() {
                    entry.read_side_chat_ids.insert(sid.to_string());
                }
            }
        }
        save_bot_read_watermarks(&self.bot_read_watermarks);
    }

    pub fn clear_bot_read_watermark(&mut self, conv_id: &str) {
        if self.bot_read_watermarks.remove(conv_id).is_some() {
            save_bot_read_watermarks(&self.bot_read_watermarks);
        }
        self.pending_bot_mark_reads.remove(conv_id);
    }

    pub fn queue_bot_mark_read(&mut self, req: BotMarkReadRequest) {
        if let Some(prev) = self.pending_bot_mark_reads.get_mut(&req.conversation_id) {
            if req.clear_all_scopes {
                prev.clear_all_scopes = true;
            }
            if req.topic_id.is_some() {
                prev.topic_id = req.topic_id;
            }
            if req.side_chat_id.is_some() {
                prev.side_chat_id = req.side_chat_id;
            }
        } else {
            self.pending_bot_mark_reads
                .insert(req.conversation_id.clone(), req);
        }
    }

    fn reconcile_incoming_bot_conv(&mut self, conv: &mut BotConversation) {
        if conv.unread_count < 0 {
            conv.unread_count = 0;
        }
        let latest_id = latest_bot_conv_bubble_id(conv);
        if self.is_bot_conv_actively_viewed(&conv.id) {
            let mut cleared = false;
            if conv.unread_count > 0 {
                conv.unread_count = 0;
                cleared = true;
            }
            if let Some(ref tid) = conv.active_topic_id {
                if let Some(tp) = conv.topics.iter_mut().find(|t| &t.id == tid) {
                    if tp.has_unread {
                        tp.has_unread = false;
                        cleared = true;
                    }
                }
            }
            if let Some(ref sid) = conv.active_side_chat_id {
                if let Some(sc) = conv.side_chats.iter_mut().find(|s| &s.id == sid) {
                    if sc.has_unread {
                        sc.has_unread = false;
                        cleared = true;
                    }
                }
            }
            self.record_bot_read_watermark(conv, None, None, false);
            if cleared {
                self.queue_bot_mark_read(BotMarkReadRequest {
                    conversation_id: conv.id.clone(),
                    topic_id: conv.active_topic_id.clone(),
                    side_chat_id: conv.active_side_chat_id.clone(),
                    clear_all_scopes: false,
                });
            }
            return;
        }

        if let Some(wm) = self.bot_read_watermarks.get(&conv.id).cloned() {
            let explicit_unread =
                conv.read_seq > wm.read_seq && conv.last_read_bubble_id.is_empty();
            if !explicit_unread {
                let same_bubble = !latest_id.is_empty() && wm.last_read_bubble_id == latest_id;
                let older_seq = conv.read_seq <= wm.read_seq;
                let mut suppressed = false;
                if conv.unread_count > 0 && (same_bubble || older_seq) {
                    conv.unread_count = 0;
                    suppressed = true;
                }
                if older_seq {
                    for tp in &mut conv.topics {
                        if tp.has_unread && wm.read_topic_ids.contains(&tp.id) {
                            tp.has_unread = false;
                            suppressed = true;
                        }
                    }
                    for sc in &mut conv.side_chats {
                        if sc.has_unread && wm.read_side_chat_ids.contains(&sc.id) {
                            sc.has_unread = false;
                            suppressed = true;
                        }
                    }
                }
                if suppressed {
                    self.queue_bot_mark_read(BotMarkReadRequest {
                        conversation_id: conv.id.clone(),
                        topic_id: None,
                        side_chat_id: None,
                        clear_all_scopes: false,
                    });
                    return;
                }
            }
        }

        if !conv.last_read_bubble_id.is_empty()
            && conv.last_read_bubble_id == latest_id
            && conv.unread_count > 0
        {
            conv.unread_count = 0;
            self.queue_bot_mark_read(BotMarkReadRequest {
                conversation_id: conv.id.clone(),
                topic_id: None,
                side_chat_id: None,
                clear_all_scopes: false,
            });
        }
    }

    pub fn effective_dark(&self) -> bool {
        match self.prefs.theme_mode {
            ThemeMode::DARK => true,
            ThemeMode::LIGHT => false,
            ThemeMode::SYSTEM => self.system_is_dark,
        }
    }

    /// Updates cached OS dark appearance. Returns true iff the effective theme changed.
    pub fn sync_system_dark_mode(&mut self, is_dark: bool) -> bool {
        if self.system_is_dark == is_dark {
            return false;
        }
        self.system_is_dark = is_dark;
        self.prefs.theme_mode == ThemeMode::SYSTEM
    }

    /// Updates user theme mode (and optionally refreshes system_is_dark), persisting prefs.
    pub fn set_theme_mode(&mut self, mode: ThemeMode, system_is_dark: Option<bool>) -> bool {
        let prev_mode = self.prefs.theme_mode;
        let prev_dark = self.effective_dark();
        if let Some(sys_dark) = system_is_dark {
            self.system_is_dark = sys_dark;
        }
        self.prefs.theme_mode = mode;
        self.save_prefs();
        prev_mode != mode || prev_dark != self.effective_dark()
    }

    pub fn save_prefs(&self) {
        save_prefs(&self.prefs);
    }

    pub fn apply_snapshot(&mut self, snap: WorkspaceSyncSnapshot) {
        self.rev = snap.rev;
        self.host_info = snap.host_info;
        self.projects = snap.projects;

        // Always preserve local drafts (including empty strings after deletion/send);
        // never let stale remote draft_text resurrect deleted composer text.
        let prev_drafts: HashMap<String, String> = self
            .sessions
            .iter()
            .map(|s| (s.id.clone(), s.draft_text.clone()))
            .collect();
        self.sessions = snap.sessions;
        for s in &mut self.sessions {
            s.draft_text = prev_drafts.get(&s.id).cloned().unwrap_or_default();
        }

        self.bots = snap.bots;
        let prev_convs: HashMap<String, BotConversation> = self
            .bot_conversations
            .iter()
            .map(|c| (c.id.clone(), c.clone()))
            .collect();
        let mut incoming_convs = snap.bot_conversations;
        for c in &mut incoming_convs {
            preserve_bot_conv_drafts(c, prev_convs.get(&c.id));
            self.reconcile_incoming_bot_conv(c);
        }
        self.bot_conversations = incoming_convs;
        self.scheduled_tasks = snap.scheduled_tasks;
        self.provider_subscriptions = snap.provider_subscriptions;
        if !snap.model_catalog.is_empty() {
            self.model_catalog = snap.model_catalog;
        }
        self.quota = snap.quota;
        self.connected_hosts = snap.connected_hosts;
        self.settings = snap.settings;
        self.plugins = snap.plugins;
        self.provider_configs = snap.provider_configs;

        // Ensure valid active session & bot conversation selection
        if self.active_session_id.is_empty()
            || !self.sessions.iter().any(|s| s.id == self.active_session_id)
        {
            self.active_session_id = self
                .sessions
                .iter()
                .find(|s| !s.is_archived && s.parent_session_id.is_none())
                .or_else(|| self.sessions.first())
                .map(|s| s.id.clone())
                .unwrap_or_default();
        }
        if self.active_bot_conv_id.is_none()
            || !self
                .bot_conversations
                .iter()
                .any(|c| Some(&c.id) == self.active_bot_conv_id.as_ref())
        {
            self.active_bot_conv_id = self.bot_conversations.first().map(|c| c.id.clone());
        }
    }

    /// Returns a coarse classification of what changed so the GTK UI only refreshes affected widgets!
    pub fn apply_delta(&mut self, delta: DeltaPatch) -> DeltaChangeKind {
        if delta.rev > self.rev {
            self.rev = delta.rev;
        }

        match delta.kind.as_str() {
            "messageChunk" => {
                if let (Some(sid), Some(mid)) = (&delta.session_id, &delta.message_id) {
                    if delta.text_replace.is_some() || delta.text_append.is_some() {
                        if let Some(sess) = self.sessions.iter_mut().find(|s| &s.id == sid) {
                            if let Some(msg) = sess.messages.iter_mut().rev().find(|m| &m.id == mid) {
                                if let Some(ref rep) = delta.text_replace {
                                    msg.text = rep.clone();
                                } else if let Some(ref append) = delta.text_append {
                                    msg.text.push_str(append);
                                }
                                sess.updated_at = "进行中".into();
                                return DeltaChangeKind::ChatStreamChunk {
                                    session_id: sid.clone(),
                                    message_id: mid.clone(),
                                };
                            }
                        }
                    }
                }
                return DeltaChangeKind::None;
            }
            "thinkingChunk" => {
                if let (Some(sid), Some(mid)) = (&delta.session_id, &delta.message_id) {
                    if delta.text_replace.is_some() || delta.text_append.is_some() {
                        if let Some(sess) = self.sessions.iter_mut().find(|s| &s.id == sid) {
                            if let Some(msg) = sess.messages.iter_mut().rev().find(|m| &m.id == mid) {
                                if let Some(ref rep) = delta.text_replace {
                                    msg.thinking_text = rep.clone();
                                } else if let Some(ref append) = delta.text_append {
                                    msg.thinking_text.push_str(append);
                                }
                                sess.updated_at = "进行中".into();
                                return DeltaChangeKind::ChatStreamChunk {
                                    session_id: sid.clone(),
                                    message_id: mid.clone(),
                                };
                            }
                        }
                    }
                }
                return DeltaChangeKind::None;
            }
            "sessionProcessStep" => {
                if let (Some(sid), Some(mid), Some(step)) =
                    (&delta.session_id, &delta.message_id, delta.process_step)
                {
                    if let Some(sess) = self.sessions.iter_mut().find(|s| &s.id == sid) {
                        if let Some(msg) = sess.messages.iter_mut().rev().find(|m| &m.id == mid) {
                            upsert_process_step(&mut msg.process_steps, step);
                            sess.updated_at = "进行中".into();
                            return DeltaChangeKind::ChatUpdated(sid.clone());
                        }
                    }
                }
                return DeltaChangeKind::None;
            }
            "sessionAttachment" => {
                if let (Some(sid), Some(mid), Some(att)) =
                    (&delta.session_id, &delta.message_id, delta.attachment)
                {
                    if let Some(sess) = self.sessions.iter_mut().find(|s| &s.id == sid) {
                        if let Some(msg) = sess.messages.iter_mut().rev().find(|m| &m.id == mid) {
                            let exists = msg.attachments.iter().any(|existing| {
                                existing.id == att.id
                                    || (att.remote_path.is_some()
                                        && existing.remote_path == att.remote_path)
                            });
                            if !exists {
                                msg.attachments.push(att);
                                sess.updated_at = "进行中".into();
                                return DeltaChangeKind::ChatUpdated(sid.clone());
                            }
                        }
                    }
                }
                return DeltaChangeKind::None;
            }
            "botThinkingChunk" => {
                if let (Some(cid), Some(bid)) = (&delta.bot_conv_id, &delta.bubble_id) {
                    if delta.text_replace.is_some() || delta.text_append.is_some() {
                        if let Some(conv) = self.bot_conversations.iter_mut().find(|c| &c.id == cid) {
                            update_bot_bubbles(
                                conv,
                                delta.topic_id.as_deref(),
                                delta.side_chat_id.as_deref(),
                                bid,
                                |b| {
                                    if let Some(ref rep) = delta.text_replace {
                                        b.thinking_text = rep.clone();
                                    } else if let Some(ref append) = delta.text_append {
                                        b.thinking_text.push_str(append);
                                    }
                                },
                            );
                            return DeltaChangeKind::BotStreamChunk {
                                conv_id: cid.clone(),
                                bubble_id: bid.clone(),
                            };
                        }
                    }
                }
                return DeltaChangeKind::None;
            }
            "botBubbleChunk" => {
                if let (Some(cid), Some(bid)) = (&delta.bot_conv_id, &delta.bubble_id) {
                    if delta.text_replace.is_some() || delta.text_append.is_some() {
                        if let Some(conv) = self.bot_conversations.iter_mut().find(|c| &c.id == cid) {
                            update_bot_bubbles(
                                conv,
                                delta.topic_id.as_deref(),
                                delta.side_chat_id.as_deref(),
                                bid,
                                |b| {
                                    if let Some(ref rep) = delta.text_replace {
                                        b.text = rep.clone();
                                    } else if let Some(ref append) = delta.text_append {
                                        b.text.push_str(append);
                                    }
                                    b.activity_label.clear();
                                },
                            );
                            return DeltaChangeKind::BotStreamChunk {
                                conv_id: cid.clone(),
                                bubble_id: bid.clone(),
                            };
                        }
                    }
                }
                return DeltaChangeKind::None;
            }
            "botActivity" => {
                if let Some(cid) = &delta.bot_conv_id {
                    if let Some(conv) = self.bot_conversations.iter_mut().find(|c| &c.id == cid) {
                        if let Some(ls) = delta.live_status_text {
                            conv.live_status_text = ls;
                        }
                        if let Some(bid) = &delta.bubble_id {
                            let act = delta.activity_label.unwrap_or_default();
                            update_bot_bubbles(
                                conv,
                                delta.topic_id.as_deref(),
                                delta.side_chat_id.as_deref(),
                                bid,
                                |b| b.activity_label = act.clone(),
                            );
                        }
                        return DeltaChangeKind::BotUpdated(cid.clone());
                    }
                }
                return DeltaChangeKind::None;
            }
            "botProcessStep" => {
                if let (Some(cid), Some(bid), Some(step)) =
                    (&delta.bot_conv_id, &delta.bubble_id, delta.process_step)
                {
                    if let Some(conv) = self.bot_conversations.iter_mut().find(|c| &c.id == cid) {
                        update_bot_bubbles(
                            conv,
                            delta.topic_id.as_deref(),
                            delta.side_chat_id.as_deref(),
                            bid,
                            |b| upsert_process_step(&mut b.process_steps, step.clone()),
                        );
                        return DeltaChangeKind::BotUpdated(cid.clone());
                    }
                }
                return DeltaChangeKind::None;
            }
            "botBubbleAttachment" => {
                if let (Some(cid), Some(bid), Some(att)) =
                    (&delta.bot_conv_id, &delta.bubble_id, delta.attachment)
                {
                    if let Some(conv) = self.bot_conversations.iter_mut().find(|c| &c.id == cid) {
                        let mut changed = false;
                        update_bot_bubbles(
                            conv,
                            delta.topic_id.as_deref(),
                            delta.side_chat_id.as_deref(),
                            bid,
                            |b| {
                                let exists = b.attachments.iter().any(|existing| {
                                    existing.id == att.id
                                        || (att.remote_path.is_some()
                                            && existing.remote_path == att.remote_path)
                                });
                                if !exists {
                                    b.attachments.push(att.clone());
                                    changed = true;
                                }
                            },
                        );
                        if changed {
                            return DeltaChangeKind::BotUpdated(cid.clone());
                        }
                    }
                }
                return DeltaChangeKind::None;
            }
            _ => {}
        }

        // Structural deltas
        if let Some(cfgs) = delta.provider_configs {
            self.provider_configs = cfgs;
        }
        if let Some(pls) = delta.plugins {
            if !pls.is_empty() {
                self.plugins = pls;
            }
        }
        if let Some(st) = delta.settings {
            self.settings = st;
        }
        if let Some(mut sess) = delta.session {
            if let Some(existing) = self.sessions.iter_mut().find(|s| s.id == sess.id) {
                sess.draft_text = existing.draft_text.clone();
                *existing = sess;
            } else {
                sess.draft_text.clear();
                self.sessions.insert(0, sess);
            }
        }
        if let Some(list) = delta.sessions {
            for mut sess in list {
                if let Some(existing) = self.sessions.iter_mut().find(|s| s.id == sess.id) {
                    sess.draft_text = existing.draft_text.clone();
                    *existing = sess;
                } else {
                    sess.draft_text.clear();
                    self.sessions.insert(0, sess);
                }
            }
        }
        if let Some(del_sid) = delta.deleted_session_id {
            if !del_sid.is_empty() {
                self.sessions.retain(|s| {
                    s.id != del_sid && s.parent_session_id.as_deref() != Some(del_sid.as_str())
                });
                if self.active_session_id == del_sid
                    || !self.sessions.iter().any(|s| s.id == self.active_session_id)
                {
                    self.active_session_id = self
                        .sessions
                        .iter()
                        .find(|s| !s.is_archived && s.parent_session_id.is_none())
                        .or_else(|| self.sessions.first())
                        .map(|s| s.id.clone())
                        .unwrap_or_default();
                }
            }
        }
        if let Some(proj) = delta.project {
            if let Some(existing) = self.projects.iter_mut().find(|p| p.id == proj.id) {
                *existing = proj;
            } else {
                self.projects.insert(0, proj);
            }
        }
        if let Some(del_pid) = delta.deleted_project_id {
            if !del_pid.is_empty() {
                self.projects.retain(|p| p.id != del_pid);
                if self.viewing_project_id.as_deref() == Some(del_pid.as_str()) {
                    self.viewing_project_id = None;
                    if self.chat_sub_page == ChatSubPage::ProjectOverview {
                        self.chat_sub_page = ChatSubPage::Chat;
                    }
                }
            }
        }
        if let Some(bot) = delta.bot {
            if let Some(existing) = self.bots.iter_mut().find(|b| b.id == bot.id) {
                *existing = bot;
            } else {
                self.bots.insert(0, bot);
            }
        }
        if let Some(del_bid) = delta.deleted_bot_id {
            if !del_bid.is_empty() {
                self.bots.retain(|b| b.id != del_bid);
                if self.viewing_bot_profile_id.as_deref() == Some(del_bid.as_str()) {
                    self.viewing_bot_profile_id = None;
                    if self.bot_view_mode == BotViewMode::Profile {
                        self.bot_view_mode = BotViewMode::Chat;
                    }
                }
            }
        }
        if let Some(mut bc) = delta.bot_conv {
            let prev = self
                .bot_conversations
                .iter()
                .find(|c| c.id == bc.id)
                .cloned();
            preserve_bot_conv_drafts(&mut bc, prev.as_ref());
            self.reconcile_incoming_bot_conv(&mut bc);
            if let Some(existing) = self.bot_conversations.iter_mut().find(|c| c.id == bc.id) {
                *existing = bc;
            } else {
                self.bot_conversations.insert(0, bc);
            }
        }
        if let Some(del_cid) = delta.deleted_bot_conv_id {
            if !del_cid.is_empty() {
                self.bot_conversations.retain(|c| c.id != del_cid);
                self.clear_bot_read_watermark(&del_cid);
                if self.active_bot_conv_id.as_deref() == Some(del_cid.as_str()) {
                    self.active_bot_conv_id = self.bot_conversations.first().map(|c| c.id.clone());
                }
            }
        }
        if let Some(task) = delta.scheduled_task {
            if let Some(existing) = self.scheduled_tasks.iter_mut().find(|t| t.id == task.id) {
                *existing = task;
            } else {
                self.scheduled_tasks.insert(0, task);
            }
        }
        if let Some(del_tid) = delta.deleted_task_id {
            if !del_tid.is_empty() {
                self.scheduled_tasks.retain(|t| t.id != del_tid);
            }
        }
        if let Some(subs) = delta.provider_subscriptions {
            self.provider_subscriptions = subs;
        }
        if let Some(mc) = delta.model_catalog {
            if !mc.is_empty() {
                self.model_catalog = mc;
            }
        }
        if let Some(hosts) = delta.connected_hosts {
            self.connected_hosts = hosts;
        }
        if let Some(q) = delta.quota {
            self.quota = q;
        }
        if let Some(hi) = delta.host_info {
            self.host_info = hi;
        }

        DeltaChangeKind::Structural
    }

    pub fn active_session(&self) -> Option<&ChatSession> {
        self.sessions
            .iter()
            .find(|s| s.id == self.active_session_id)
            .or_else(|| self.sessions.first())
    }

    pub fn active_session_mut(&mut self) -> Option<&mut ChatSession> {
        let id = self.active_session_id.clone();
        if let Some(idx) = self.sessions.iter().position(|s| s.id == id) {
            return self.sessions.get_mut(idx);
        }
        self.sessions.first_mut()
    }

    pub fn project_by_id(&self, id: &str) -> Option<&Project> {
        self.projects.iter().find(|p| p.id == id)
    }

    pub fn bot_by_id(&self, id: &str) -> Option<&BotContact> {
        self.bots.iter().find(|b| b.id == id)
    }

    pub fn active_bot_conv(&self) -> Option<&BotConversation> {
        if let Some(ref cid) = self.active_bot_conv_id {
            if let Some(c) = self.bot_conversations.iter().find(|c| &c.id == cid) {
                return Some(c);
            }
        }
        self.bot_conversations.first()
    }

    pub fn resolve_chief_conv_id(&self) -> Option<String> {
        let chief_bot_id = self
            .bots
            .iter()
            .find(|b| b.id == "bot_chief")
            .or_else(|| {
                self.bots
                    .iter()
                    .find(|b| b.role_kind.eq_ignore_ascii_case("DISPATCHER"))
            })
            .map(|b| b.id.as_str());
        if let Some(bid) = chief_bot_id {
            if let Some(c) = self
                .bot_conversations
                .iter()
                .find(|c| c.bot_id == bid && c.kind.eq_ignore_ascii_case("DISPATCHER"))
            {
                return Some(c.id.clone());
            }
            if let Some(c) = self
                .bot_conversations
                .iter()
                .find(|c| c.bot_id == bid && !c.kind.eq_ignore_ascii_case("GROUP"))
            {
                return Some(c.id.clone());
            }
        }
        self.bot_conversations
            .iter()
            .find(|c| c.kind.eq_ignore_ascii_case("DISPATCHER"))
            .or_else(|| self.bot_conversations.first())
            .map(|c| c.id.clone())
    }

    pub fn active_bot_bubbles<'a>(&self, conv: &'a BotConversation) -> &'a [BotChatBubble] {
        if let Some(ref sid) = conv.active_side_chat_id {
            if let Some(sc) = conv.side_chats.iter().find(|s| &s.id == sid) {
                return &sc.messages;
            }
        }
        if let Some(ref tid) = conv.active_topic_id {
            if let Some(tp) = conv.topics.iter().find(|t| &t.id == tid) {
                return &tp.messages;
            }
        }
        &conv.messages
    }

    pub fn subagents_for_parent(&self, parent_id: &str) -> Vec<&ChatSession> {
        self.sessions
            .iter()
            .filter(|s| s.parent_session_id.as_deref() == Some(parent_id))
            .collect()
    }

    pub fn unread_chat_exists(&self) -> bool {
        self.sessions
            .iter()
            .any(|s| s.has_unread_completion && !s.is_archived && s.id != self.active_session_id)
    }

    pub fn total_unread_bots(&self) -> i32 {
        self.bot_conversations
            .iter()
            .filter(|c| !c.is_muted)
            .map(|c| c.unread_count.max(0))
            .sum()
    }

    pub fn pending_devices(&self) -> Vec<&PairedDevice> {
        self.host_info
            .paired_devices
            .iter()
            .filter(|d| {
                d.status.eq_ignore_ascii_case("PENDING")
                    && !self.dismissed_approval_ids.contains(&d.device_id)
            })
            .collect()
    }

    pub fn context_usage_fraction(&self, sess: &ChatSession) -> (usize, usize, f64) {
        let mut tokens = 0usize;
        for m in &sess.messages {
            tokens += estimate_tokens(&m.text);
            if !m.thinking_text.is_empty() {
                tokens += estimate_tokens(&m.thinking_text) / 3;
            }
        }
        let saved = sess.compacted_tokens_saved.max(0) as usize;
        tokens = tokens.saturating_sub(saved);
        let window = self
            .model_catalog
            .iter()
            .find(|m| m.name == sess.model_name)
            .map(|m| m.context_window_tokens.max(16_384) as usize)
            .unwrap_or(200_000);
        let frac = (tokens as f64 / window as f64).clamp(0.0, 1.0);
        (tokens, window, frac)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DeltaChangeKind {
    None,
    ChatStreamChunk { session_id: String, message_id: String },
    ChatUpdated(String),
    BotStreamChunk { conv_id: String, bubble_id: String },
    BotUpdated(String),
    Structural,
}

fn upsert_process_step(steps: &mut Vec<BotProcessStep>, step: BotProcessStep) {
    if let Some(ref uid) = step.uid {
        if !uid.is_empty() {
            if let Some(existing) = steps
                .iter_mut()
                .find(|s| s.uid.as_deref() == Some(uid.as_str()))
            {
                *existing = step;
                return;
            }
        }
    }
    steps.push(step);
}

fn update_bot_bubbles<F>(
    conv: &mut BotConversation,
    topic_id: Option<&str>,
    side_chat_id: Option<&str>,
    bubble_id: &str,
    mut f: F,
) where
    F: FnMut(&mut BotChatBubble),
{
    if let Some(sid) = side_chat_id.filter(|s| !s.is_empty()) {
        if let Some(sc) = conv.side_chats.iter_mut().find(|s| s.id == sid) {
            if let Some(b) = sc.messages.iter_mut().rev().find(|b| b.id == bubble_id) {
                f(b);
            }
        }
        return;
    }
    if let Some(tid) = topic_id.filter(|s| !s.is_empty()) {
        if let Some(tp) = conv.topics.iter_mut().find(|t| t.id == tid) {
            if let Some(b) = tp.messages.iter_mut().rev().find(|b| b.id == bubble_id) {
                f(b);
            }
        }
        return;
    }
    if let Some(b) = conv.messages.iter_mut().rev().find(|b| b.id == bubble_id) {
        f(b);
    }
}

fn prefs_path() -> PathBuf {
    let base = dirs::config_dir().unwrap_or_else(|| {
        dirs::home_dir()
            .unwrap_or_else(|| PathBuf::from("/tmp"))
            .join(".config")
    });
    base.join("milo").join("desktop-prefs.json")
}

pub fn load_prefs() -> DesktopPrefs {
    let path = prefs_path();
    fs::read_to_string(&path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn write_private_file_atomic(path: &Path, content: &str) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(parent, fs::Permissions::from_mode(0o700));
        }
    }
    let tmp_path = path.with_extension(format!("json.tmp.{}", std::process::id()));
    let mut opts = OpenOptions::new();
    opts.write(true).create(true).truncate(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    if let Ok(mut f) = opts.open(&tmp_path) {
        if f.write_all(content.as_bytes()).is_ok() && f.sync_all().is_ok() {
            let _ = fs::rename(&tmp_path, path);
            return;
        }
    }
    let _ = fs::remove_file(&tmp_path);
}

pub fn save_prefs(prefs: &DesktopPrefs) {
    let path = prefs_path();
    if let Ok(json) = serde_json::to_string_pretty(prefs) {
        write_private_file_atomic(&path, &json);
    }
}

pub fn latest_bot_conv_bubble_id(conv: &BotConversation) -> String {
    let mut best_id = String::new();
    let mut best_ms: i64 = -1;
    let mut consider = |bubbles: &[BotChatBubble]| {
        for b in bubbles {
            if b.id.is_empty() || b.is_context_reset_marker {
                continue;
            }
            let key = if !b.is_from_user && b.delivery_status.eq_ignore_ascii_case("REPLYING") {
                if let Some(ref ap) = b.approval_card {
                    if ap.decision.is_empty() || ap.decision.eq_ignore_ascii_case("PENDING") {
                        format!("{}:appr:{}", b.id, ap.id)
                    } else {
                        continue;
                    }
                } else if let Some(ref tk) = b.takeover_card {
                    if !tk.is_resolved {
                        format!("{}:takeover:{}", b.id, tk.id)
                    } else {
                        continue;
                    }
                } else if let Some(ref q) = b.question_card {
                    if q.selected_option
                        .as_deref()
                        .unwrap_or("")
                        .trim()
                        .is_empty()
                    {
                        format!("{}:question:{}", b.id, q.id)
                    } else {
                        continue;
                    }
                } else {
                    continue;
                }
            } else {
                b.id.clone()
            };
            if b.created_at_ms >= best_ms {
                best_ms = b.created_at_ms;
                best_id = key;
            }
        }
    };
    consider(&conv.messages);
    for t in &conv.topics {
        consider(&t.messages);
    }
    for s in &conv.side_chats {
        consider(&s.messages);
    }
    best_id
}

pub fn preserve_bot_conv_drafts(
    incoming: &mut BotConversation,
    existing: Option<&BotConversation>,
) {
    incoming.draft_text = existing.map(|e| e.draft_text.clone()).unwrap_or_default();
    let old_topic_drafts: HashMap<&str, &str> = existing
        .map(|e| {
            e.topics
                .iter()
                .map(|t| (t.id.as_str(), t.draft_text.as_str()))
                .collect()
        })
        .unwrap_or_default();
    for t in &mut incoming.topics {
        t.draft_text = old_topic_drafts
            .get(t.id.as_str())
            .copied()
            .unwrap_or("")
            .to_string();
    }
    let old_side_drafts: HashMap<&str, &str> = existing
        .map(|e| {
            e.side_chats
                .iter()
                .map(|s| (s.id.as_str(), s.draft_text.as_str()))
                .collect()
        })
        .unwrap_or_default();
    for s in &mut incoming.side_chats {
        s.draft_text = old_side_drafts
            .get(s.id.as_str())
            .copied()
            .unwrap_or("")
            .to_string();
    }
}

fn bot_read_watermarks_path() -> PathBuf {
    let base = dirs::config_dir().unwrap_or_else(|| {
        dirs::home_dir()
            .unwrap_or_else(|| PathBuf::from("/tmp"))
            .join(".config")
    });
    base.join("milo").join("bot-read-watermarks.json")
}

fn load_bot_read_watermarks() -> HashMap<String, BotReadWatermark> {
    let path = bot_read_watermarks_path();
    fs::read_to_string(&path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn save_bot_read_watermarks(map: &HashMap<String, BotReadWatermark>) {
    let path = bot_read_watermarks_path();
    if let Ok(json) = serde_json::to_string_pretty(map) {
        write_private_file_atomic(&path, &json);
    }
}

#[cfg(test)]
mod theme_tests {
    use super::*;

    #[test]
    fn follow_system_tracks_live_os_dark_changes() {
        let mut st = AppState::new(false);
        st.prefs.theme_mode = ThemeMode::SYSTEM;
        assert!(!st.effective_dark());

        assert!(st.sync_system_dark_mode(true));
        assert!(st.effective_dark());
        // Redundant same-value sync does not trigger redraw
        assert!(!st.sync_system_dark_mode(true));

        assert!(st.sync_system_dark_mode(false));
        assert!(!st.effective_dark());

        // Fixed modes ignore OS theme transitions for effective_dark, while still caching latest OS state
        st.prefs.theme_mode = ThemeMode::DARK;
        assert!(!st.sync_system_dark_mode(true));
        assert!(st.effective_dark());
        assert!(!st.sync_system_dark_mode(false));
        assert!(st.effective_dark());

        // Switching back to SYSTEM immediately picks up latest OS state
        st.prefs.theme_mode = ThemeMode::SYSTEM;
        assert!(!st.effective_dark());
        assert!(st.sync_system_dark_mode(true));
        assert!(st.effective_dark());
    }

    #[test]
    fn resolve_chief_conv_id_prefers_dispatcher_chief() {
        let mut st = AppState::new(false);
        st.bots.push(BotContact {
            id: "bot_arch".into(),
            name: "架构师".into(),
            role_kind: "SPECIALIST".into(),
            ..Default::default()
        });
        st.bots.push(BotContact {
            id: "bot_chief".into(),
            name: "幕僚长".into(),
            role_kind: "DISPATCHER".into(),
            ..Default::default()
        });
        st.bot_conversations.push(BotConversation {
            id: "bconv_arch".into(),
            bot_id: "bot_arch".into(),
            kind: "DIRECT".into(),
            ..Default::default()
        });
        st.bot_conversations.push(BotConversation {
            id: "bconv_chief_main".into(),
            bot_id: "bot_chief".into(),
            kind: "DISPATCHER".into(),
            ..Default::default()
        });
        assert_eq!(st.resolve_chief_conv_id().as_deref(), Some("bconv_chief_main"));
    }

    #[test]
    fn session_and_bot_attachment_deltas_deduplicate() {
        let mut st = AppState::new(false);
        st.sessions.push(ChatSession {
            id: "s_1".into(),
            messages: vec![ChatMessage {
                id: "m_1".into(),
                is_user: false,
                text: "working".into(),
                ..Default::default()
            }],
            ..Default::default()
        });
        st.bot_conversations.push(BotConversation {
            id: "bc_1".into(),
            messages: vec![BotChatBubble {
                id: "bb_1".into(),
                is_from_user: false,
                text: "working".into(),
                ..Default::default()
            }],
            ..Default::default()
        });

        let att = Attachment {
            id: "att_1".into(),
            kind: "IMAGE".into(),
            name: "chart.png".into(),
            remote_path: Some("/v1/attachments/up_chart.png".into()),
            mime_type: Some("image/png".into()),
            size_bytes: 2048,
            ..Default::default()
        };
        let d_chat = DeltaPatch {
            rev: 1,
            kind: "sessionAttachment".into(),
            session_id: Some("s_1".into()),
            message_id: Some("m_1".into()),
            attachment: Some(att.clone()),
            ..Default::default()
        };
        st.apply_delta(d_chat.clone());
        st.apply_delta(d_chat);
        assert_eq!(st.sessions[0].messages[0].attachments.len(), 1);
        assert_eq!(
            st.sessions[0].messages[0].attachments[0]
                .remote_path
                .as_deref(),
            Some("/v1/attachments/up_chart.png")
        );

        let d_bot = DeltaPatch {
            rev: 2,
            kind: "botBubbleAttachment".into(),
            bot_conv_id: Some("bc_1".into()),
            bubble_id: Some("bb_1".into()),
            attachment: Some(att),
            ..Default::default()
        };
        st.apply_delta(d_bot.clone());
        st.apply_delta(d_bot);
        assert_eq!(st.bot_conversations[0].messages[0].attachments.len(), 1);
    }
}
