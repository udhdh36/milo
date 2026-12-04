use crate::i18n::{self, t};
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
    pub studio_artworks: Vec<StudioArtwork>,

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
    pub collapsed_live_steps: HashSet<String>,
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
        #[cfg(not(test))]
        let prefs = load_prefs();
        #[cfg(test)]
        let prefs = DesktopPrefs::default();
        i18n::sync_from_pref(prefs.app_language);
        Self {
            connected: false,
            connection_status: t("正在连接本地守护进程…", "Connecting to local daemon…").into(),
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
            studio_artworks: Vec::new(),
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
            collapsed_live_steps: HashSet::new(),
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

    pub fn effective_is_english(&self) -> bool {
        let sys_en = if self.prefs.app_language == AppLanguage::SYSTEM {
            i18n::detect_system_is_english()
        } else {
            false
        };
        i18n::resolve_is_english(self.prefs.app_language, sys_en)
    }

    pub fn set_app_language(&mut self, lang: AppLanguage) {
        self.prefs.app_language = lang;
        i18n::sync_from_pref(lang);
        self.save_prefs();
    }

    pub fn save_prefs(&self) {
        #[cfg(not(test))]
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
        let now_ms = chrono::Utc::now().timestamp_millis();
        self.sessions = snap.sessions;
        for s in &mut self.sessions {
            s.draft_text = prev_drafts.get(&s.id).cloned().unwrap_or_default();
            if s.updated_at_ms <= 0 {
                let backfilled = resolve_session_updated_at_ms(s, now_ms);
                if backfilled > 0 {
                    s.updated_at_ms = backfilled;
                }
            }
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
            self.model_catalog = sanitize_model_catalog(snap.model_catalog);
        }
        self.quota = snap.quota;
        self.connected_hosts = snap.connected_hosts;
        self.settings = snap.settings;
        self.plugins = snap.plugins;
        self.provider_configs = snap.provider_configs;
        self.replace_studio_artworks(snap.studio_artworks);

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
                                sess.updated_at = t("进行中", "Running").into();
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
                                sess.updated_at = t("进行中", "Running").into();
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
                            sess.updated_at = t("进行中", "Running").into();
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
                                sess.updated_at = t("进行中", "Running").into();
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
            let now_ms = chrono::Utc::now().timestamp_millis();
            if sess.updated_at_ms <= 0 {
                sess.updated_at_ms = resolve_session_updated_at_ms(&sess, now_ms);
            }
            if let Some(existing) = self.sessions.iter_mut().find(|s| s.id == sess.id) {
                sess.draft_text = existing.draft_text.clone();
                if sess.updated_at_ms <= 0 && existing.updated_at_ms > 0 {
                    sess.updated_at_ms = existing.updated_at_ms;
                }
                *existing = sess;
            } else {
                sess.draft_text.clear();
                self.sessions.insert(0, sess);
            }
        }
        if let Some(list) = delta.sessions {
            let now_ms = chrono::Utc::now().timestamp_millis();
            for mut sess in list {
                if sess.updated_at_ms <= 0 {
                    sess.updated_at_ms = resolve_session_updated_at_ms(&sess, now_ms);
                }
                if let Some(existing) = self.sessions.iter_mut().find(|s| s.id == sess.id) {
                    sess.draft_text = existing.draft_text.clone();
                    if sess.updated_at_ms <= 0 && existing.updated_at_ms > 0 {
                        sess.updated_at_ms = existing.updated_at_ms;
                    }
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
                self.model_catalog = sanitize_model_catalog(mc);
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
        if let Some(arts) = delta.studio_artworks {
            self.replace_studio_artworks(arts);
        }
        if let Some(art) = delta.studio_artwork {
            self.upsert_studio_artwork(art);
        }
        if let Some(del_aid) = delta.deleted_artwork_id {
            if !del_aid.is_empty() {
                self.studio_artworks.retain(|a| a.id != del_aid);
            }
        }

        DeltaChangeKind::Structural
    }

    pub fn replace_studio_artworks(&mut self, incoming: Vec<StudioArtwork>) {
        let mut seen = HashSet::new();
        let mut deduped = Vec::new();
        for art in incoming {
            let dl = art.download_path.trim().to_ascii_lowercase();
            let key = if !dl.is_empty() {
                format!("dl:{dl}")
            } else {
                format!("id:{}", art.id)
            };
            if seen.insert(key) {
                deduped.push(art);
            }
        }
        deduped.sort_by(|a, b| b.created_at_ms.cmp(&a.created_at_ms));
        deduped.truncate(200);
        self.studio_artworks = deduped;
    }

    pub fn upsert_studio_artwork(&mut self, art: StudioArtwork) {
        let dl = art.download_path.trim().to_ascii_lowercase();
        self.studio_artworks.retain(|existing| {
            if !art.id.is_empty() && existing.id == art.id {
                return false;
            }
            if !dl.is_empty() && existing.download_path.trim().to_ascii_lowercase() == dl {
                return false;
            }
            true
        });
        self.studio_artworks.insert(0, art);
        self.studio_artworks
            .sort_by(|a, b| b.created_at_ms.cmp(&a.created_at_ms));
        self.studio_artworks.truncate(200);
    }

    pub fn record_recent_search(&mut self, raw: &str) {
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            return;
        }
        let lower = trimmed.to_lowercase();
        self.prefs
            .recent_searches
            .retain(|s| s.to_lowercase() != lower);
        self.prefs.recent_searches.insert(0, trimmed.to_string());
        self.prefs.recent_searches.truncate(8);
        self.save_prefs();
    }

    pub fn remove_recent_search(&mut self, raw: &str) {
        let lower = raw.trim().to_lowercase();
        self.prefs
            .recent_searches
            .retain(|s| s.to_lowercase() != lower);
        self.save_prefs();
    }

    pub fn clear_recent_searches(&mut self) {
        self.prefs.recent_searches.clear();
        self.save_prefs();
    }

    pub fn default_mini_programs_catalog() -> Vec<MiniProgramCatalogItem> {
        vec![
            MiniProgramCatalogItem {
                id: "mp_prompt".into(),
                name_zh: "提示词工坊",
                name_en: "Prompt Workshop",
                category_zh: "创作",
                category_en: "Creative",
                summary_zh: "可复用提示词模板库",
                summary_en: "Reusable prompt templates",
            },
            MiniProgramCatalogItem {
                id: "mp_token".into(),
                name_zh: "Token 估算器",
                name_en: "Token Estimator",
                category_zh: "效率",
                category_en: "Productivity",
                summary_zh: "实时估算字符与成本",
                summary_en: "Live character & cost estimator",
            },
            MiniProgramCatalogItem {
                id: "mp_translate".into(),
                name_zh: "翻译润色",
                name_en: "Translate & Polish",
                category_zh: "语言",
                category_en: "Language",
                summary_zh: "多语种翻译与语气润色",
                summary_en: "Multilingual translation & tone polish",
            },
            MiniProgramCatalogItem {
                id: "mp_json".into(),
                name_zh: "JSON 格式化",
                name_en: "JSON Formatter",
                category_zh: "工具",
                category_en: "Utilities",
                summary_zh: "结构化预览与校验",
                summary_en: "Structured preview & validation",
            },
            MiniProgramCatalogItem {
                id: "mp_regex".into(),
                name_zh: "正则助手",
                name_en: "Regex Helper",
                category_zh: "研发",
                category_en: "Engineering",
                summary_zh: "生成并实时测试正则表达式",
                summary_en: "Generate & test regex patterns",
            },
            MiniProgramCatalogItem {
                id: "mp_api".into(),
                name_zh: "接口调试",
                name_en: "API Tester",
                category_zh: "研发",
                category_en: "Engineering",
                summary_zh: "快捷发送 HTTP 请求与响应预览",
                summary_en: "Quick HTTP request & response preview",
            },
            MiniProgramCatalogItem {
                id: "mp_sketch".into(),
                name_zh: "灵感草图本",
                name_en: "Sketch Notes",
                category_zh: "灵感",
                category_en: "Ideas",
                summary_zh: "随手速记与草图卡片",
                summary_en: "Quick sketches & note cards",
            },
            MiniProgramCatalogItem {
                id: "mp_todo".into(),
                name_zh: "待办清单",
                name_en: "Todo Checklist",
                category_zh: "协作",
                category_en: "Collaboration",
                summary_zh: "快速生成可勾选任务列表",
                summary_en: "Generate checkable task lists",
            },
        ]
    }

    /// Studio tools strictly excluding the 4 items that have dedicated search tabs
    /// (`feat_projects`, `feat_chief`, `feat_scheduled_tasks`, `feat_miniprograms`).
    pub fn default_studio_tools_catalog() -> Vec<(&'static str, &'static str, &'static str, &'static str, &'static str)> {
        vec![
            ("feat_drawing", "绘画", "Drawing", "AI 图像生成与构图工坊", "AI image generation studio"),
            ("feat_voice", "实时语音", "Live Voice", "低延迟语音交互通道", "Low-latency live voice"),
            ("feat_sandbox", "代码沙盒", "Code Sandbox", "Python / Bash / Node 即时执行", "Instant Python / Bash / Node runner"),
            ("feat_research", "深度研究", "Deep Research", "多源检索报告与文献整理", "Multi-source research briefs"),
        ]
    }

    fn search_bot_conv_title(&self, conv: &BotConversation) -> String {
        let trimmed = conv.title.trim();
        if !trimmed.is_empty() {
            return trimmed.to_string();
        }
        if let Some(bot) = self.bots.iter().find(|b| b.id == conv.bot_id) {
            return bot.name.clone();
        }
        t("Bot 对话", "Bot Chat").to_string()
    }

    pub fn search_workspace(
        &self,
        query: &str,
        category: SearchCategory,
        filters: &SearchFilterOptions,
    ) -> WorkspaceSearchResult {
        let q_raw = query.trim();
        let q = q_raw.to_lowercase();
        let mut out = WorkspaceSearchResult::default();
        let task_session_ids: HashSet<&str> = self
            .scheduled_tasks
            .iter()
            .map(|t| t.session_id.as_str())
            .collect();

        fn contains_ci(hay: &str, q_lower: &str) -> bool {
            q_lower.is_empty() || hay.to_lowercase().contains(q_lower)
        }

        fn make_snippet(raw: &str, q_lower: &str) -> String {
            let clean = raw.replace(['\r', '\n'], " ");
            let trimmed = clean.trim();
            if trimmed.is_empty() {
                return String::new();
            }
            if q_lower.is_empty() {
                let mut s: String = trimmed.chars().take(72).collect();
                if trimmed.chars().count() > 72 {
                    s.push('…');
                }
                return s;
            }
            let chars: Vec<char> = trimmed.chars().collect();
            let lower = trimmed.to_lowercase();
            let hit_char = lower
                .find(q_lower)
                .map(|byte_idx| lower[..byte_idx].chars().count())
                .unwrap_or(0);
            let start = hit_char.saturating_sub(24).min(chars.len());
            let end = (start + 80).min(chars.len());
            let mut s: String = chars[start..end].iter().collect();
            if start > 0 {
                s.insert(0, '…');
            }
            if end < chars.len() {
                s.push('…');
            }
            s.trim().to_string()
        }

        fn media_dedup_key(remote_path: Option<&str>, local_path: Option<&str>, fallback: &str) -> String {
            if let Some(rp) = remote_path {
                let t = rp.trim();
                if !t.is_empty() {
                    return format!("remote:{}", t.to_ascii_lowercase());
                }
            }
            if let Some(lp) = local_path {
                let t = lp.trim();
                if !t.is_empty() {
                    return format!("local:{}", t.to_ascii_lowercase());
                }
            }
            format!("id:{fallback}")
        }

        fn file_name_from_path(path: &str) -> String {
            path.rsplit('/').next().unwrap_or(path).to_string()
        }

        fn ext_badge_from_path(path: &str) -> String {
            let base = file_name_from_path(path);
            if let Some(dot) = base.rfind('.') {
                let ext = base[dot + 1..].trim();
                if !ext.is_empty() && ext.len() <= 6 {
                    return ext.to_ascii_uppercase();
                }
            }
            "FILE".into()
        }

        // 1. CHATS
        if matches!(category, SearchCategory::All | SearchCategory::Chats) {
            for sess in &self.sessions {
                let is_empty_placeholder = sess.messages.is_empty() && sess.draft_text.trim().is_empty();
                if is_empty_placeholder && task_session_ids.contains(sess.id.as_str()) {
                    continue;
                }
                if sess.parent_session_id.is_some() {
                    continue;
                }
                if sess.is_archived && !filters.include_archived_chats {
                    continue;
                }
                if is_empty_placeholder && sess.title == "新对话" {
                    continue;
                }

                if q.is_empty() {
                    if let Some(last) = sess.messages.iter().rev().find(|m| !m.text.trim().is_empty()) {
                        out.session_snippets
                            .insert(sess.id.clone(), make_snippet(&last.text, ""));
                    }
                    out.sessions.push(sess.clone());
                    continue;
                }

                let title_hit = contains_ci(&sess.title, &q);
                let draft_hit = contains_ci(&sess.draft_text, &q);
                let mut body_snippet: Option<String> = None;
                for msg in sess.messages.iter().rev() {
                    if contains_ci(&msg.text, &q) {
                        body_snippet = Some(make_snippet(&msg.text, &q));
                        break;
                    }
                    if let Some(ref code) = msg.code_snippet {
                        if contains_ci(code, &q) {
                            body_snippet = Some(make_snippet(code, &q));
                            break;
                        }
                    }
                    if let Some(att) = msg.attachments.iter().find(|a| contains_ci(&a.name, &q)) {
                        body_snippet = Some(format!("{}{}", t("附件：", "Attachment: "), att.name));
                        break;
                    }
                }
                if title_hit || draft_hit || body_snippet.is_some() {
                    if let Some(snip) = body_snippet {
                        out.session_snippets.insert(sess.id.clone(), snip);
                    } else if draft_hit {
                        out.session_snippets
                            .insert(sess.id.clone(), make_snippet(&sess.draft_text, &q));
                    } else if let Some(last) = sess.messages.iter().rev().find(|m| !m.text.trim().is_empty()) {
                        out.session_snippets
                            .insert(sess.id.clone(), make_snippet(&last.text, ""));
                    }
                    out.sessions.push(sess.clone());
                }
            }
            out.sessions.sort_by(|a, b| {
                b.is_pinned
                    .cmp(&a.is_pinned)
                    .then_with(|| a.is_archived.cmp(&b.is_archived))
                    .then_with(|| b.updated_at_ms.cmp(&a.updated_at_ms))
            });
        }

        // 2. BOTS (Teammates + Messages across main, topics, side_chats)
        if matches!(category, SearchCategory::All | SearchCategory::Bots) {
            if filters.bot_scope != SearchBotScopeFilter::MessagesOnly {
                for bot in &self.bots {
                    let skills = bot.skills.join(" ");
                    if q.is_empty()
                        || contains_ci(&bot.name, &q)
                        || contains_ci(&bot.handle, &q)
                        || contains_ci(&bot.role_tag, &q)
                        || contains_ci(&skills, &q)
                    {
                        out.bots.push(bot.clone());
                    }
                }
            }
            if filters.bot_scope != SearchBotScopeFilter::ContactsOnly {
                for conv in &self.bot_conversations {
                    let conv_title = self.search_bot_conv_title(conv);
                    let is_group = conv.kind.eq_ignore_ascii_case("GROUP");
                    let mut scan = |bubbles: &[BotChatBubble],
                                    topic_id: Option<&str>,
                                    topic_title: Option<&str>,
                                    side_chat_id: Option<&str>,
                                    side_chat_title: Option<&str>| {
                        for b in bubbles {
                            if b.is_context_reset_marker {
                                continue;
                            }
                            let speaker = b
                                .speaker_bot_id
                                .as_deref()
                                .and_then(|id| self.bot_by_id(id))
                                .or_else(|| if !is_group { self.bot_by_id(&conv.bot_id) } else { None })
                                .cloned();
                            let sender_name = if b.is_from_user {
                                t("我", "Me").to_string()
                            } else {
                                speaker
                                    .as_ref()
                                    .map(|s| s.name.clone())
                                    .unwrap_or_else(|| conv_title.clone())
                            };
                            let fwd = b
                                .forward_record
                                .as_ref()
                                .map(|r| format!("{} {}", r.title, r.lines.join(" ")))
                                .unwrap_or_default();
                            let att_names = b
                                .attachments
                                .iter()
                                .map(|a| a.name.as_str())
                                .collect::<Vec<_>>()
                                .join(" ");

                            let matched_snip = if q.is_empty() {
                                if !b.text.trim().is_empty() {
                                    Some(make_snippet(&b.text, ""))
                                } else {
                                    None
                                }
                            } else if contains_ci(&b.text, &q) {
                                Some(make_snippet(&b.text, &q))
                            } else if !fwd.is_empty() && contains_ci(&fwd, &q) {
                                Some(make_snippet(&fwd, &q))
                            } else if !att_names.is_empty() && contains_ci(&att_names, &q) {
                                Some(format!("{}{}", t("附件：", "Attachment: "), att_names))
                            } else if topic_title.map(|tt| contains_ci(tt, &q)).unwrap_or(false)
                                && !b.text.trim().is_empty()
                            {
                                Some(make_snippet(&b.text, ""))
                            } else if side_chat_title.map(|st| contains_ci(st, &q)).unwrap_or(false)
                                && !b.text.trim().is_empty()
                            {
                                Some(make_snippet(&b.text, ""))
                            } else if contains_ci(&sender_name, &q) && !b.text.trim().is_empty() {
                                Some(make_snippet(&b.text, ""))
                            } else {
                                None
                            };

                            if let Some(snippet) = matched_snip {
                                if !snippet.is_empty() {
                                    out.bot_messages.push(SearchBotMessageHit {
                                        id: format!(
                                            "bm_{}_{}_{}",
                                            conv.id,
                                            topic_id.or(side_chat_id).unwrap_or("main"),
                                            b.id
                                        ),
                                        conversation_id: conv.id.clone(),
                                        conversation_title: conv_title.clone(),
                                        is_group,
                                        topic_id: topic_id.map(str::to_string),
                                        topic_title: topic_title.map(str::to_string),
                                        side_chat_id: side_chat_id.map(str::to_string),
                                        side_chat_title: side_chat_title.map(str::to_string),
                                        bubble_id: b.id.clone(),
                                        sender_name,
                                        speaker_bot: if b.is_from_user { None } else { speaker },
                                        snippet,
                                        timestamp: b.timestamp.clone(),
                                        created_at_ms: b.created_at_ms,
                                    });
                                }
                            }
                        }
                    };

                    scan(&conv.messages, None, None, None, None);
                    for topic in &conv.topics {
                        scan(&topic.messages, Some(&topic.id), Some(&topic.title), None, None);
                    }
                    for side in &conv.side_chats {
                        scan(&side.messages, None, None, Some(&side.id), Some(&side.title));
                    }
                }
                out.bot_messages
                    .sort_by(|a, b| b.created_at_ms.cmp(&a.created_at_ms));
                out.bot_messages.truncate(40);
            }
        }

        // 3. IMAGES (Studio artworks + chat & Bot image attachments, deduplicated)
        if matches!(category, SearchCategory::All | SearchCategory::Images) {
            let mut seen_imgs = HashSet::new();
            if filters.image_scope != SearchImageScopeFilter::ConversationOnly {
                for art in &self.studio_artworks {
                    let hay = format!(
                        "{} {} {} {} {}",
                        art.prompt,
                        art.style,
                        art.ratio,
                        art.file_name,
                        art.provider_used.as_deref().unwrap_or("")
                    );
                    if contains_ci(&hay, &q) {
                        let key = media_dedup_key(
                            Some(art.download_path.as_str()),
                            art.local_path.as_deref(),
                            &art.id,
                        );
                        if seen_imgs.insert(key) {
                            let title = if art.prompt.trim().is_empty() {
                                t("AI 绘画作品", "AI Artwork").to_string()
                            } else {
                                art.prompt.clone()
                            };
                            let subtitle = format!(
                                "{} · {}",
                                if art.style.is_empty() { t("默认", "Default") } else { &art.style },
                                if art.ratio.is_empty() { "1:1" } else { &art.ratio }
                            );
                            out.images.push(SearchImageHit {
                                id: format!("img_art_{}", art.id),
                                title,
                                subtitle,
                                source: SearchImageSource::StudioArtwork,
                                file_name: if art.file_name.is_empty() {
                                    format!("artwork_{}.png", art.id)
                                } else {
                                    art.file_name.clone()
                                },
                                local_path: art.local_path.clone(),
                                remote_path: if art.download_path.trim().is_empty() {
                                    None
                                } else {
                                    Some(art.download_path.clone())
                                },
                                session_id: None,
                                bot_conversation_id: None,
                                bot_topic_id: None,
                                bot_side_chat_id: None,
                                created_at_ms: art.created_at_ms,
                            });
                        }
                    }
                }
            }
            if filters.image_scope != SearchImageScopeFilter::StudioOnly {
                for sess in &self.sessions {
                    if sess.parent_session_id.is_some() {
                        continue;
                    }
                    if sess.is_archived && !filters.include_archived_chats {
                        continue;
                    }
                    for (m_idx, msg) in sess.messages.iter().enumerate() {
                        for att in msg.attachments.iter().filter(|a| a.is_image()) {
                            let hay = format!("{} {} {}", att.name, sess.title, msg.text);
                            if contains_ci(&hay, &q) {
                                let key = media_dedup_key(
                                    att.remote_path.as_deref(),
                                    att.local_file_path.as_deref().or(att.uri_string.as_deref()),
                                    &format!("{}_{}_{}", sess.id, msg.id, att.id),
                                );
                                if seen_imgs.insert(key) {
                                    out.images.push(SearchImageHit {
                                        id: format!("img_chat_{}_{}_{}", sess.id, msg.id, att.id),
                                        title: if att.name.trim().is_empty() {
                                            t("聊天图片", "Chat Image").to_string()
                                        } else {
                                            att.name.clone()
                                        },
                                        subtitle: sess.title.clone(),
                                        source: SearchImageSource::ChatAttachment,
                                        file_name: att.name.clone(),
                                        local_path: att
                                            .local_file_path
                                            .clone()
                                            .or_else(|| att.uri_string.clone()),
                                        remote_path: att.remote_path.clone(),
                                        session_id: Some(sess.id.clone()),
                                        bot_conversation_id: None,
                                        bot_topic_id: None,
                                        bot_side_chat_id: None,
                                        created_at_ms: sess.updated_at_ms + m_idx as i64,
                                    });
                                }
                            }
                        }
                    }
                }
                for conv in &self.bot_conversations {
                    let conv_title = self.search_bot_conv_title(conv);
                    let mut scan_imgs = |bubbles: &[BotChatBubble],
                                         topic_id: Option<&str>,
                                         side_chat_id: Option<&str>| {
                        for b in bubbles {
                            for att in b.attachments.iter().filter(|a| a.is_image()) {
                                let hay = format!("{} {} {}", att.name, conv_title, b.text);
                                if contains_ci(&hay, &q) {
                                    let key = media_dedup_key(
                                        att.remote_path.as_deref(),
                                        att.local_file_path.as_deref().or(att.uri_string.as_deref()),
                                        &format!("{}_{}_{}", conv.id, b.id, att.id),
                                    );
                                    if seen_imgs.insert(key) {
                                        out.images.push(SearchImageHit {
                                            id: format!("img_bot_{}_{}_{}", conv.id, b.id, att.id),
                                            title: if att.name.trim().is_empty() {
                                                t("Bot 图片", "Bot Image").to_string()
                                            } else {
                                                att.name.clone()
                                            },
                                            subtitle: conv_title.clone(),
                                            source: SearchImageSource::BotAttachment,
                                            file_name: att.name.clone(),
                                            local_path: att
                                                .local_file_path
                                                .clone()
                                                .or_else(|| att.uri_string.clone()),
                                            remote_path: att.remote_path.clone(),
                                            session_id: None,
                                            bot_conversation_id: Some(conv.id.clone()),
                                            bot_topic_id: topic_id.map(str::to_string),
                                            bot_side_chat_id: side_chat_id.map(str::to_string),
                                            created_at_ms: b.created_at_ms,
                                        });
                                    }
                                }
                            }
                        }
                    };
                    scan_imgs(&conv.messages, None, None);
                    for topic in &conv.topics {
                        scan_imgs(&topic.messages, Some(&topic.id), None);
                    }
                    for side in &conv.side_chats {
                        scan_imgs(&side.messages, None, Some(&side.id));
                    }
                }
            }
            out.images
                .sort_by(|a, b| b.created_at_ms.cmp(&a.created_at_ms));
        }

        // 4. DOCUMENTS (Non-image attachments + runDiffCard files)
        if matches!(category, SearchCategory::All | SearchCategory::Documents) {
            let mut seen_docs = HashSet::new();
            for sess in &self.sessions {
                if sess.parent_session_id.is_some() {
                    continue;
                }
                if sess.is_archived && !filters.include_archived_chats {
                    continue;
                }
                for (m_idx, msg) in sess.messages.iter().enumerate() {
                    let msg_ms = sess.updated_at_ms + m_idx as i64;
                    for att in msg.attachments.iter().filter(|a| !a.is_image()) {
                        let hay = format!(
                            "{} {} {}",
                            att.name,
                            sess.title,
                            att.mime_type.as_deref().unwrap_or("")
                        );
                        if contains_ci(&hay, &q) {
                            let key = media_dedup_key(
                                att.remote_path.as_deref(),
                                att.local_file_path.as_deref().or(att.uri_string.as_deref()),
                                &format!("doc_chat_{}_{}_{}", sess.id, msg.id, att.id),
                            );
                            if seen_docs.insert(key) {
                                out.documents.push(SearchDocumentHit {
                                    id: format!("doc_chat_{}_{}_{}", sess.id, msg.id, att.id),
                                    title: att.name.clone(),
                                    subtitle: sess.title.clone(),
                                    extension_badge: att.inferred_extension(),
                                    local_path: att
                                        .local_file_path
                                        .clone()
                                        .or_else(|| att.uri_string.clone()),
                                    remote_path: att.remote_path.clone(),
                                    diff_path: None,
                                    session_id: Some(sess.id.clone()),
                                    bot_conversation_id: None,
                                    bot_topic_id: None,
                                    bot_side_chat_id: None,
                                    created_at_ms: msg_ms,
                                });
                            }
                        }
                    }
                    if let Some(ref diff) = msg.run_diff_card {
                        for df in &diff.files {
                            let hay = format!("{} {}", df.path, df.diff_snippet);
                            if contains_ci(&hay, &q) {
                                let key = format!("diff_chat:{}:{}", sess.id, df.path.to_lowercase());
                                if seen_docs.insert(key) {
                                    out.documents.push(SearchDocumentHit {
                                        id: format!("doc_diff_chat_{}_{}_{}", sess.id, msg.id, df.path),
                                        title: file_name_from_path(&df.path),
                                        subtitle: format!(
                                            "{} · +{} -{}",
                                            sess.title, df.additions, df.deletions
                                        ),
                                        extension_badge: ext_badge_from_path(&df.path),
                                        local_path: None,
                                        remote_path: None,
                                        diff_path: Some(df.path.clone()),
                                        session_id: Some(sess.id.clone()),
                                        bot_conversation_id: None,
                                        bot_topic_id: None,
                                        bot_side_chat_id: None,
                                        created_at_ms: msg_ms,
                                    });
                                }
                            }
                        }
                    }
                }
            }
            for conv in &self.bot_conversations {
                let conv_title = self.search_bot_conv_title(conv);
                let mut scan_docs = |bubbles: &[BotChatBubble],
                                     topic_id: Option<&str>,
                                     side_chat_id: Option<&str>| {
                    for b in bubbles {
                        for att in b.attachments.iter().filter(|a| !a.is_image()) {
                            let hay = format!(
                                "{} {} {}",
                                att.name,
                                conv_title,
                                att.mime_type.as_deref().unwrap_or("")
                            );
                            if contains_ci(&hay, &q) {
                                let key = media_dedup_key(
                                    att.remote_path.as_deref(),
                                    att.local_file_path.as_deref().or(att.uri_string.as_deref()),
                                    &format!("doc_bot_{}_{}_{}", conv.id, b.id, att.id),
                                );
                                if seen_docs.insert(key) {
                                    out.documents.push(SearchDocumentHit {
                                        id: format!("doc_bot_{}_{}_{}", conv.id, b.id, att.id),
                                        title: att.name.clone(),
                                        subtitle: conv_title.clone(),
                                        extension_badge: att.inferred_extension(),
                                        local_path: att
                                            .local_file_path
                                            .clone()
                                            .or_else(|| att.uri_string.clone()),
                                        remote_path: att.remote_path.clone(),
                                        diff_path: None,
                                        session_id: None,
                                        bot_conversation_id: Some(conv.id.clone()),
                                        bot_topic_id: topic_id.map(str::to_string),
                                        bot_side_chat_id: side_chat_id.map(str::to_string),
                                        created_at_ms: b.created_at_ms,
                                    });
                                }
                            }
                        }
                        if let Some(ref diff) = b.run_diff_card {
                            for df in &diff.files {
                                let hay = format!("{} {}", df.path, df.diff_snippet);
                                if contains_ci(&hay, &q) {
                                    let key = format!("diff_bot:{}:{}", conv.id, df.path.to_lowercase());
                                    if seen_docs.insert(key) {
                                        out.documents.push(SearchDocumentHit {
                                            id: format!("doc_diff_bot_{}_{}_{}", conv.id, b.id, df.path),
                                            title: file_name_from_path(&df.path),
                                            subtitle: format!(
                                                "{} · +{} -{}",
                                                conv_title, df.additions, df.deletions
                                            ),
                                            extension_badge: ext_badge_from_path(&df.path),
                                            local_path: None,
                                            remote_path: None,
                                            diff_path: Some(df.path.clone()),
                                            session_id: None,
                                            bot_conversation_id: Some(conv.id.clone()),
                                            bot_topic_id: topic_id.map(str::to_string),
                                            bot_side_chat_id: side_chat_id.map(str::to_string),
                                            created_at_ms: b.created_at_ms,
                                        });
                                    }
                                }
                            }
                        }
                    }
                };
                scan_docs(&conv.messages, None, None);
                for topic in &conv.topics {
                    scan_docs(&topic.messages, Some(&topic.id), None);
                }
                for side in &conv.side_chats {
                    scan_docs(&side.messages, None, Some(&side.id));
                }
            }
            out.documents
                .sort_by(|a, b| b.created_at_ms.cmp(&a.created_at_ms));
        }

        // 5. PROJECTS
        if matches!(category, SearchCategory::All | SearchCategory::Projects) {
            for p in &self.projects {
                if q.is_empty()
                    || contains_ci(&p.name, &q)
                    || contains_ci(&p.subtitle, &q)
                    || contains_ci(&p.branch, &q)
                    || contains_ci(&p.workspace_path, &q)
                {
                    out.projects.push(p.clone());
                }
            }
            out.projects.sort_by(|a, b| b.is_pinned.cmp(&a.is_pinned));
        }

        // 6. TASKS
        if matches!(category, SearchCategory::All | SearchCategory::Tasks) {
            for tk in &self.scheduled_tasks {
                if q.is_empty()
                    || contains_ci(&tk.title, &q)
                    || contains_ci(&tk.prompt, &q)
                    || contains_ci(&tk.cadence, &q)
                    || contains_ci(&tk.time_label, &q)
                    || contains_ci(&tk.model_name, &q)
                    || contains_ci(&tk.next_run_label, &q)
                {
                    out.scheduled_tasks.push(tk.clone());
                }
            }
        }

        // 7. MINI_PROGRAMS
        if matches!(category, SearchCategory::All | SearchCategory::MiniPrograms) {
            for mp in Self::default_mini_programs_catalog() {
                if q.is_empty()
                    || contains_ci(mp.name_zh, &q)
                    || contains_ci(mp.name_en, &q)
                    || contains_ci(mp.category_zh, &q)
                    || contains_ci(mp.category_en, &q)
                    || contains_ci(mp.summary_zh, &q)
                    || contains_ci(mp.summary_en, &q)
                {
                    out.mini_programs.push(mp);
                }
            }
        }

        // 8. TOOLS (Non-overlapping studios + plugins)
        if matches!(category, SearchCategory::All | SearchCategory::Tools) {
            if filters.tool_scope != SearchToolScopeFilter::EnabledPluginsOnly {
                for (target_id, zh, en, sub_zh, sub_en) in Self::default_studio_tools_catalog() {
                    if q.is_empty()
                        || contains_ci(zh, &q)
                        || contains_ci(en, &q)
                        || contains_ci(sub_zh, &q)
                        || contains_ci(sub_en, &q)
                    {
                        out.tools.push(SearchToolHit {
                            id: format!("tool_studio_{target_id}"),
                            kind: SearchToolKind::Studio,
                            target_id: target_id.to_string(),
                            title: t(zh, en).to_string(),
                            subtitle: t(sub_zh, sub_en).to_string(),
                            badge: t("工具", "Studio").to_string(),
                            is_enabled: true,
                        });
                    }
                }
            }
            if filters.tool_scope != SearchToolScopeFilter::StudiosOnly {
                for pl in &self.plugins {
                    if filters.tool_scope == SearchToolScopeFilter::EnabledPluginsOnly && !pl.is_enabled {
                        continue;
                    }
                    if q.is_empty()
                        || contains_ci(&pl.name, &q)
                        || contains_ci(&pl.category, &q)
                        || contains_ci(&pl.description, &q)
                    {
                        out.tools.push(SearchToolHit {
                            id: format!("tool_plugin_{}", pl.id),
                            kind: SearchToolKind::Plugin,
                            target_id: pl.id.clone(),
                            title: pl.name.clone(),
                            subtitle: pl.description.clone(),
                            badge: if pl.is_enabled {
                                t("已启用", "Enabled").to_string()
                            } else {
                                t("插件", "Plugin").to_string()
                            },
                            is_enabled: pl.is_enabled,
                        });
                    }
                }
            }
        }

        out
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

    pub fn resolve_chief_bot(&self) -> Option<&BotContact> {
        self.bots
            .iter()
            .find(|b| b.id == "bot_chief")
            .or_else(|| {
                self.bots
                    .iter()
                    .find(|b| b.role_kind.eq_ignore_ascii_case("DISPATCHER"))
            })
            .or_else(|| self.bots.first())
    }

    pub fn chief_avatar_style_and_color(&self) -> (String, String) {
        match self.resolve_chief_bot() {
            Some(b) => (
                if b.avatar_style.trim().is_empty() {
                    "WISE_OWL".to_string()
                } else {
                    b.avatar_style.clone()
                },
                if b.avatar_color.trim().is_empty() {
                    "#171922".to_string()
                } else {
                    b.avatar_color.clone()
                },
            ),
            None => ("WISE_OWL".to_string(), "#171922".to_string()),
        }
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
                if !step.title.is_empty() {
                    existing.title = step.title;
                }
                if !step.command.is_empty()
                    && (!existing.command.starts_with(&step.command)
                        || step.command.len() > existing.command.len())
                {
                    existing.command = step.command;
                }
                if !step.duration_label.is_empty() {
                    existing.duration_label = step.duration_label;
                }
                if !step.output_log.is_empty() {
                    existing.output_log = step.output_log;
                }
                if step.is_warning {
                    existing.is_warning = true;
                }
                if !step.status.is_empty() {
                    existing.status = step.status;
                }
                if !step.tool_kind.is_empty() {
                    existing.tool_kind = step.tool_kind;
                }
                if !step.tool_name.is_empty() {
                    existing.tool_name = step.tool_name;
                }
                if !step.target.is_empty() {
                    existing.target = step.target;
                }
                if !step.args_summary.is_empty() {
                    existing.args_summary = step.args_summary;
                }
                if existing.started_at_ms == 0 && step.started_at_ms > 0 {
                    existing.started_at_ms = step.started_at_ms;
                }
                if step.duration_ms > 0 {
                    existing.duration_ms = step.duration_ms;
                }
                if existing.after_text_offset.is_none() && step.after_text_offset.is_some() {
                    existing.after_text_offset = step.after_text_offset;
                }
                return;
            }
        }
    }
    steps.push(step);
}

pub fn resolve_streaming_assistant_id(sess: &ChatSession) -> Option<&str> {
    if !sess.is_running {
        return None;
    }
    if let Some(ref aid) = sess.active_message_id {
        let trimmed = aid.trim();
        if !trimmed.is_empty() && sess.messages.iter().any(|m| !m.is_user && m.id == trimmed) {
            return Some(trimmed);
        }
    }
    sess.messages
        .last()
        .filter(|m| !m.is_user)
        .map(|m| m.id.as_str())
}

pub fn effective_tool_kind(step: &BotProcessStep) -> &str {
    let raw = step.tool_kind.trim();
    if !raw.is_empty() {
        return raw;
    }
    let n = step.tool_name.trim().to_ascii_lowercase();
    let t = step.title.trim().to_ascii_lowercase();
    let c = step.command.trim().to_ascii_lowercase();
    if n == "todowrite" || n == "todo_write" || t.contains("执行计划") {
        return "plan";
    }
    if matches!(
        n.as_str(),
        "agent" | "task" | "invoke_subagent" | "delegate_subagent" | "delegate_subagents"
    ) || n.contains("subagent")
        || t.contains("子代理")
        || t.contains("委派")
    {
        return "subagent";
    }
    if n.starts_with("mcp__")
        || n.starts_with("mcp_")
        || t.starts_with("调用工具 · mcp_")
        || t.starts_with("调用工具 · mcp__")
    {
        return "mcp";
    }
    if matches!(
        n.as_str(),
        "bash" | "run_command" | "run_shell" | "shell" | "terminal" | "exec" | "command_execution"
    ) || t.contains("终端命令")
        || t.contains("执行命令")
        || t.contains("命令执行")
        || c.starts_with("run_command ")
        || c.starts_with("bash ")
    {
        return "shell";
    }
    if matches!(
        n.as_str(),
        "read" | "read_file" | "view_file" | "list_dir" | "list_files" | "ls"
    ) || t.contains("读取文件")
        || t.contains("查看文件")
        || c.starts_with("read_file ")
    {
        return "read";
    }
    if matches!(
        n.as_str(),
        "edit" | "write" | "multiedit" | "notebookedit" | "edit_file" | "write_file" | "file_change"
    ) || t.contains("文件变更")
        || t.contains("编辑文件")
        || t.contains("写入文件")
    {
        return "edit";
    }
    if matches!(
        n.as_str(),
        "grep" | "glob" | "grep_search" | "find_by_name" | "search_files" | "search_code"
    ) || t.contains("检索代码")
        || t.contains("搜索文件")
    {
        return "search";
    }
    if matches!(
        n.as_str(),
        "websearch" | "webfetch" | "web_search" | "web_fetch" | "search_web" | "fetch_url"
    ) || n.contains("browser")
        || t.contains("检索网页")
        || t.contains("联网")
    {
        return "web";
    }
    "tool"
}

pub fn effective_step_status(step: &BotProcessStep, parent_is_streaming: bool) -> &'static str {
    let explicit = step.status.trim().to_ascii_lowercase();
    let resolved = match explicit.as_str() {
        "running" | "in_progress" | "pending" | "active" => "running",
        "blocked" | "rejected" | "denied" => "blocked",
        "failed" | "error" | "cancelled" | "canceled" => "failed",
        "completed" | "done" | "success" => {
            if step.is_warning {
                "failed"
            } else {
                "completed"
            }
        }
        _ => {
            let dl = step.duration_label.trim().to_ascii_lowercase();
            if step.title.contains("已拦截") || step.title.contains("已阻止") {
                "blocked"
            } else if matches!(
                dl.as_str(),
                "运行中" | "执行中" | "running" | "in_progress" | "pending"
            ) {
                "running"
            } else if matches!(
                dl.as_str(),
                "失败" | "异常" | "已中断" | "未就绪" | "failed" | "error"
            ) {
                "failed"
            } else if matches!(dl.as_str(), "已拦截" | "已拒绝" | "blocked" | "rejected") {
                "blocked"
            } else if step.is_warning {
                "failed"
            } else {
                "completed"
            }
        }
    };
    if !parent_is_streaming && resolved == "running" {
        if step.is_warning {
            "failed"
        } else {
            "completed"
        }
    } else {
        resolved
    }
}

pub fn step_action_title(step: &BotProcessStep) -> String {
    let kind = effective_tool_kind(step);
    let raw = step.title.trim();
    let is_generic = raw.is_empty()
        || raw.starts_with("调用工具 · ")
        || raw.starts_with("内置工具 · ")
        || raw == "调用工具"
        || raw == "终端命令执行"
        || raw == "命令执行"
        || raw == "执行命令";
    if !is_generic {
        return i18n::localize_dynamic(raw);
    }
    match kind {
        "shell" => t("终端命令", "Command").into(),
        "read" => t("读取文件", "Read file").into(),
        "edit" => t("编辑文件", "Edit file").into(),
        "search" => t("检索代码", "Search").into(),
        "web" => t("联网检索", "Web search").into(),
        "subagent" => t("委派子代理", "Subagent").into(),
        "plan" => t("执行计划", "Plan").into(),
        "mcp" => {
            let src = if !step.tool_name.is_empty() {
                step.tool_name.as_str()
            } else {
                raw.trim_start_matches("调用工具 · ")
            };
            let srv = extract_mcp_server_label(src);
            if srv.is_empty() {
                t("扩展工具", "Extension").into()
            } else if i18n::is_english() {
                format!("Call {}", srv)
            } else {
                format!("调用 {}", srv)
            }
        }
        _ => {
            let clean = if !step.tool_name.is_empty() {
                step.tool_name.trim()
            } else {
                raw.trim_start_matches("调用工具 · ")
                    .trim_start_matches("内置工具 · ")
            };
            if clean.is_empty() {
                t("调用工具", "Tool").into()
            } else if i18n::is_english() {
                format!("Call {}", clean)
            } else {
                format!("调用 {}", clean)
            }
        }
    }
}

fn extract_mcp_server_label(raw: &str) -> String {
    let s = raw.trim();
    let lower = s.to_ascii_lowercase();
    let srv = if lower.starts_with("mcp__") {
        s[5..].split("__").next().unwrap_or("")
    } else if lower.starts_with("mcp_") {
        s[4..].split('_').next().unwrap_or("")
    } else {
        ""
    };
    srv.split(|c| c == '-' || c == '_' || c == ' ')
        .filter(|p| !p.is_empty())
        .map(|p| {
            if p.len() <= 2 {
                p.to_ascii_uppercase()
            } else {
                let mut ch = p.chars();
                match ch.next() {
                    Some(first) => format!("{}{}", first.to_ascii_uppercase(), ch.as_str()),
                    None => String::new(),
                }
            }
        })
        .collect::<Vec<_>>()
        .join(" ")
}

pub fn step_target_text(step: &BotProcessStep) -> String {
    let explicit = step.target.trim();
    if !explicit.is_empty() {
        return explicit.to_string();
    }
    let kind = effective_tool_kind(step);
    let cleaned = step.command.trim();
    if cleaned.is_empty() {
        return String::new();
    }
    let tool = step.tool_name.trim();
    if kind != "shell" && !tool.is_empty() {
        if cleaned.eq_ignore_ascii_case(tool) {
            return String::new();
        }
        let prefix = format!("{} ", tool);
        if cleaned.len() > prefix.len()
            && cleaned[..prefix.len()].eq_ignore_ascii_case(&prefix)
        {
            return cleaned[prefix.len()..].trim().to_string();
        }
    }
    cleaned.chars().take(64).collect()
}

pub fn format_duration_ms_compact(ms: i64) -> String {
    if ms <= 0 {
        return String::new();
    }
    if ms < 1000 {
        return format!("{}ms", ms);
    }
    if ms < 60_000 {
        return format!("{:.1}s", ms as f64 / 1000.0);
    }
    let secs = ms / 1000;
    format!("{}m {}s", secs / 60, secs % 60)
}

pub fn format_step_duration(step: &BotProcessStep, parent_is_streaming: bool) -> String {
    let status = effective_step_status(step, parent_is_streaming);
    if status == "running" {
        if step.started_at_ms > 0 {
            let now_ms = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0);
            let elapsed = ((now_ms - step.started_at_ms) / 1000).max(0);
            return if elapsed >= 15 {
                if i18n::is_english() {
                    format!("Still running · {}s", elapsed)
                } else {
                    format!("仍在执行 · {}s", elapsed)
                }
            } else {
                format!("{}s", elapsed)
            };
        }
        return t("运行中", "Running").into();
    }
    if step.duration_ms > 0 {
        return format_duration_ms_compact(step.duration_ms);
    }
    let raw = step.duration_label.trim();
    let lower = raw.to_ascii_lowercase();
    if raw.is_empty()
        || matches!(
            lower.as_str(),
            "已完成" | "完成" | "运行中" | "执行中" | "completed" | "done" | "running" | "exit 0"
        )
    {
        String::new()
    } else {
        i18n::localize_dynamic(raw)
    }
}

pub fn summarize_tool_group(steps: &[BotProcessStep], parent_is_streaming: bool) -> String {
    summarize_tool_group_limited(steps, parent_is_streaming, 3)
}

pub fn summarize_tool_group_limited(
    steps: &[BotProcessStep],
    parent_is_streaming: bool,
    max_buckets: usize,
) -> String {
    if steps.is_empty() {
        return t("执行过程", "Steps").into();
    }
    let running: Vec<&BotProcessStep> = steps
        .iter()
        .filter(|s| effective_step_status(s, parent_is_streaming) == "running")
        .collect();
    if !running.is_empty() {
        if running.len() > 1 {
            return if i18n::is_english() {
                format!("{} tools running", running.len())
            } else {
                format!("{} 个工具并行运行中", running.len())
            };
        }
        let act = step_action_title(running[running.len() - 1]);
        return if steps.len() > 1 {
            if i18n::is_english() {
                format!("{} · Step {}", act, steps.len())
            } else {
                format!("正在{} · 第 {} 步", act, steps.len())
            }
        } else if i18n::is_english() {
            format!("{}…", act)
        } else {
            format!("正在{}", act)
        };
    }

    if steps.len() == 1 {
        let st = &steps[0];
        let act = step_action_title(st);
        let tgt = step_target_text(st);
        let clipped: String = if tgt.chars().count() > 28 {
            format!("{}…", tgt.chars().take(27).collect::<String>())
        } else {
            tgt
        };
        if !clipped.is_empty() && !act.to_ascii_lowercase().contains(&clipped.to_ascii_lowercase())
        {
            return format!("{} · {}", act, clipped);
        }
        return act;
    }

    let mut order: Vec<String> = Vec::new();
    let mut counts: HashMap<String, usize> = HashMap::new();
    for st in steps {
        let kind = effective_tool_kind(st);
        let key = if kind == "mcp" {
            format!("mcp:{}", step_action_title(st))
        } else {
            kind.to_string()
        };
        if !counts.contains_key(&key) {
            order.push(key.clone());
        }
        *counts.entry(key).or_insert(0) += 1;
    }
    let eng = i18n::is_english();
    let parts: Vec<String> = order
        .into_iter()
        .take(max_buckets.max(1))
        .map(|k| {
            let c = counts.get(&k).copied().unwrap_or(0);
            match k.as_str() {
                "read" => {
                    if eng {
                        format!("Read {} file{}", c, if c > 1 { "s" } else { "" })
                    } else {
                        format!("读取 {} 个文件", c)
                    }
                }
                "edit" => {
                    if eng {
                        format!("Edited {} file{}", c, if c > 1 { "s" } else { "" })
                    } else {
                        format!("编辑 {} 个文件", c)
                    }
                }
                "shell" => {
                    if eng {
                        format!("Ran {} cmd{}", c, if c > 1 { "s" } else { "" })
                    } else {
                        format!("运行 {} 条命令", c)
                    }
                }
                "search" => {
                    if eng {
                        format!("{} search{}", c, if c > 1 { "es" } else { "" })
                    } else {
                        format!("检索 {} 次", c)
                    }
                }
                "web" => {
                    if eng {
                        format!("{} web lookup{}", c, if c > 1 { "s" } else { "" })
                    } else {
                        format!("联网 {} 次", c)
                    }
                }
                "subagent" => {
                    if eng {
                        format!("{} subagent{}", c, if c > 1 { "s" } else { "" })
                    } else {
                        format!("委派 {} 个子代理", c)
                    }
                }
                "plan" => t("更新计划", "Updated plan").into(),
                _ if k.starts_with("mcp:") => {
                    let lbl = &k[4..];
                    if c > 1 {
                        if eng {
                            format!("{} ({})", lbl, c)
                        } else {
                            format!("{} ({} 次)", lbl, c)
                        }
                    } else {
                        lbl.to_string()
                    }
                }
                _ => {
                    if eng {
                        format!("{} tool call{}", c, if c > 1 { "s" } else { "" })
                    } else {
                        format!("调用工具 {} 次", c)
                    }
                }
            }
        })
        .collect();
    parts.join(" · ")
}

pub fn is_synthetic_thought_usage_step(step: &BotProcessStep) -> bool {
    let uid = step.uid.as_deref().unwrap_or("").trim();
    if uid.eq_ignore_ascii_case("agy_thought_usage") {
        return true;
    }
    let title = step.title.trim();
    let cmd = step.command.trim().to_ascii_lowercase();
    (title == "模型内部深度思考" || title.eq_ignore_ascii_case("Internal deep thinking"))
        && cmd.contains("thought tokens")
}

pub fn visible_process_steps(steps: &[BotProcessStep]) -> Vec<BotProcessStep> {
    steps
        .iter()
        .filter(|s| !is_synthetic_thought_usage_step(s))
        .cloned()
        .collect()
}

/// Computes the unified top trace header `(title, duration_meta)` merging Thinking and
/// pre-text/leading steps into a single concise Quiet-Luxury summary.
pub fn summarize_unified_trace(
    thinking: &str,
    steps: &[BotProcessStep],
    is_streaming: bool,
) -> (String, String) {
    let visible = visible_process_steps(steps);
    let steps = visible.as_slice();
    let has_thinking = !thinking.trim().is_empty();
    let has_steps = !steps.is_empty();

    let title = if is_streaming {
        if has_steps {
            let has_explicit_running = steps.iter().any(|s| {
                matches!(
                    s.status.trim().to_ascii_lowercase().as_str(),
                    "running" | "in_progress" | "pending" | "active"
                )
            });
            if has_explicit_running {
                summarize_tool_group_limited(steps, true, 2)
            } else {
                let s = summarize_tool_group_limited(steps, false, 2);
                if has_thinking {
                    format!("{} · {}", t("思考中", "Thinking"), s)
                } else {
                    s
                }
            }
        } else if has_thinking {
            t("正在思考…", "Thinking…").into()
        } else {
            t("正在分析上下文与规划…", "Analyzing context & planning…").into()
        }
    } else {
        match (has_thinking, has_steps) {
            (true, true) => format!(
                "{} · {}",
                t("已思考", "Thought"),
                summarize_tool_group_limited(steps, false, 2)
            ),
            (true, false) => t("已思考", "Thought").into(),
            (false, true) => summarize_tool_group_limited(steps, false, 3),
            (false, false) => t("执行过程", "Trace").into(),
        }
    };

    let meta = if is_streaming {
        if let Some(running) = steps
            .iter()
            .rev()
            .find(|s| effective_step_status(s, true) == "running")
        {
            format_step_duration(running, true)
        } else if has_steps {
            if i18n::is_english() {
                format!("Step {}", steps.len())
            } else {
                format!("第 {} 步", steps.len())
            }
        } else {
            String::new()
        }
    } else if has_steps {
        let total_ms: i64 = steps.iter().map(|s| s.duration_ms.max(0)).sum();
        if total_ms > 0 {
            format_duration_ms_compact(total_ms)
        } else {
            steps
                .last()
                .map(|s| {
                    let raw = format_step_duration(s, false);
                    let low = raw.to_ascii_lowercase();
                    if matches!(
                        raw.as_str(),
                        "失败" | "异常" | "未就绪" | "已拦截" | "已拒绝"
                    ) || matches!(low.as_str(), "failed" | "error" | "blocked" | "rejected")
                    {
                        String::new()
                    } else {
                        raw
                    }
                })
                .unwrap_or_default()
        }
    } else {
        String::new()
    };

    (title, meta)
}

#[derive(Debug, Clone, PartialEq)]
pub enum TimelineSegment {
    TextChunk(String),
    ToolGroup {
        group_key: String,
        steps: Vec<BotProcessStep>,
    },
}

fn slice_by_chars(text: &str, start: usize, end: usize) -> String {
    if start >= end {
        return String::new();
    }
    text.chars().skip(start).take(end - start).collect()
}

pub fn build_timeline_segments(
    msg_id: &str,
    text: &str,
    steps: &[BotProcessStep],
) -> (bool, Vec<BotProcessStep>, Vec<TimelineSegment>) {
    let visible = visible_process_steps(steps);
    let inline: Vec<&BotProcessStep> = visible
        .iter()
        .filter(|s| s.after_text_offset.is_some())
        .collect();
    let legacy: Vec<BotProcessStep> = visible
        .iter()
        .filter(|s| s.after_text_offset.is_none())
        .cloned()
        .collect();
    if inline.is_empty() {
        let segs = if text.trim().is_empty() {
            Vec::new()
        } else {
            vec![TimelineSegment::TextChunk(text.to_string())]
        };
        return (false, legacy, segs);
    }

    let lead_trimmed = text.trim_start_matches(|c| matches!(c, ' ' | '\t' | '\r' | '\n'));
    let total_chars = lead_trimmed.chars().count();
    let mut segments: Vec<TimelineSegment> = Vec::new();
    let mut cursor: usize = 0;
    let mut group_idx: usize = 0;
    let mut pending: Vec<BotProcessStep> = Vec::new();

    let flush_group = |pending: &mut Vec<BotProcessStep>,
                       segments: &mut Vec<TimelineSegment>,
                       group_idx: &mut usize| {
        if pending.is_empty() {
            return;
        }
        segments.push(TimelineSegment::ToolGroup {
            group_key: format!("{}#tg_{}", msg_id, *group_idx),
            steps: std::mem::take(pending),
        });
        *group_idx += 1;
    };

    for st in inline {
        let raw_off = st.after_text_offset.unwrap_or(0).max(0) as usize;
        let clamped = raw_off.clamp(cursor, total_chars);
        let between = slice_by_chars(lead_trimmed, cursor, clamped);
        if !between.trim().is_empty() {
            flush_group(&mut pending, &mut segments, &mut group_idx);
            segments.push(TimelineSegment::TextChunk(between.trim().to_string()));
            cursor = clamped;
        } else if clamped > cursor {
            cursor = clamped;
        }
        pending.push(st.clone());
    }
    flush_group(&mut pending, &mut segments, &mut group_idx);

    let tail = slice_by_chars(lead_trimmed, cursor, total_chars);
    if !tail.trim().is_empty() {
        segments.push(TimelineSegment::TextChunk(tail.trim().to_string()));
    }

    // Absorb leading pre-text tool calls into the unified top trace bar so two bars never stack.
    let mut top_steps = legacy;
    if matches!(segments.first(), Some(TimelineSegment::ToolGroup { .. })) {
        if let TimelineSegment::ToolGroup { steps: leading, .. } = segments.remove(0) {
            top_steps.extend(leading);
        }
    }

    let has_mid_text_inline = segments
        .iter()
        .any(|s| matches!(s, TimelineSegment::ToolGroup { .. }));
    let final_segments = if has_mid_text_inline {
        segments
    } else if text.trim().is_empty() {
        Vec::new()
    } else {
        vec![TimelineSegment::TextChunk(text.to_string())]
    };

    (has_mid_text_inline, top_steps, final_segments)
}

pub fn resolve_bottom_streaming_hint(
    is_streaming: bool,
    text: &str,
    thinking: &str,
    steps: &[BotProcessStep],
    has_inline: bool,
) -> Option<String> {
    if !is_streaming {
        return None;
    }
    let visible = visible_process_steps(steps);
    let steps = visible.as_slice();
    let has_running = steps
        .iter()
        .any(|s| effective_step_status(s, true) == "running");
    if has_running && (has_inline || text.trim().is_empty()) {
        return None;
    }
    if text.trim().is_empty() {
        if !steps.is_empty() {
            return Some(
                if thinking.trim().is_empty() {
                    t("正在整理工具结果并回复…", "Reviewing tool output & replying…")
                } else {
                    t("正在整理工具结果并思考…", "Reviewing tool output & thinking…")
                }
                .into(),
            );
        }
        return Some(
            if thinking.trim().is_empty() {
                t("正在推理中…", "Reasoning…")
            } else {
                t("正在推进任务并整理回复…", "Working on task & drafting reply…")
            }
            .into(),
        );
    }
    if !steps.is_empty() && !has_running {
        return Some(
            if thinking.trim().is_empty() {
                t("正在整理结果并继续回复…", "Processing results & continuing…")
            } else {
                t("正在整理结果并继续思考…", "Processing results & thinking…")
            }
            .into(),
        );
    }
    Some(t("正在继续生成…", "Continuing response…").into())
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

#[allow(dead_code)]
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

#[allow(dead_code)]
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
    let now_ms = chrono::Utc::now().timestamp_millis();
    let embedded = resolve_bot_conv_updated_at_ms(incoming, now_ms);
    if incoming.updated_at_ms <= 0 || embedded > incoming.updated_at_ms {
        if embedded > 0 {
            incoming.updated_at_ms = embedded;
        } else if let Some(prev) = existing {
            if prev.updated_at_ms > 0 && incoming.last_time.trim() != "就绪" {
                incoming.updated_at_ms = prev.updated_at_ms;
            }
        }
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
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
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
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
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
    fn chief_avatar_style_and_color_tracks_chief_bot_and_fallback() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);
        assert_eq!(
            st.chief_avatar_style_and_color(),
            ("WISE_OWL".to_string(), "#171922".to_string())
        );

        st.bots.push(BotContact {
            id: "bot_disp".into(),
            name: "总控".into(),
            role_kind: "DISPATCHER".into(),
            avatar_style: "KITSUNE_FOX".into(),
            avatar_color: "#7357FF".into(),
            ..Default::default()
        });
        assert_eq!(
            st.chief_avatar_style_and_color(),
            ("KITSUNE_FOX".to_string(), "#7357FF".to_string())
        );

        st.bots.push(BotContact {
            id: "bot_chief".into(),
            name: "幕僚长".into(),
            role_kind: "DISPATCHER".into(),
            avatar_style: "SHIBA_INU".into(),
            avatar_color: "#E68A15".into(),
            ..Default::default()
        });
        assert_eq!(
            st.chief_avatar_style_and_color(),
            ("SHIBA_INU".to_string(), "#E68A15".to_string())
        );
    }

    #[test]
    fn session_and_bot_attachment_deltas_deduplicate() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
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

    #[test]
    fn app_language_defaults_and_prefs_backwards_compat() {
        let def = DesktopPrefs::default();
        assert_eq!(def.app_language, AppLanguage::ZH_CN);
        assert_eq!(AppLanguage::default(), AppLanguage::ZH_CN);

        // Legacy desktop-prefs.json without `app_language` must deserialize cleanly to ZH_CN
        let legacy_json = r#"{
            "theme_mode": "DARK",
            "theme_color_preset": "OCEAN_BLUE",
            "sidebar_open": false
        }"#;
        let parsed: DesktopPrefs = serde_json::from_str(legacy_json).expect("legacy prefs");
        assert_eq!(parsed.app_language, AppLanguage::ZH_CN);
        assert_eq!(parsed.theme_mode, ThemeMode::DARK);
        assert_eq!(parsed.theme_color_preset, ThemeColorPreset::OCEAN_BLUE);
        assert!(!parsed.sidebar_open);

        // Round-trip all AppLanguage variants in DesktopPrefs
        for lang in [AppLanguage::SYSTEM, AppLanguage::ZH_CN, AppLanguage::EN] {
            let mut prefs = DesktopPrefs::default();
            prefs.app_language = lang;
            let raw = serde_json::to_string(&prefs).expect("serialize prefs");
            let back: DesktopPrefs = serde_json::from_str(&raw).expect("deserialize prefs");
            assert_eq!(back.app_language, lang);
        }

        // ExecutionSettings wire field `appLanguage`
        let wire = r#"{"defaultProviderName":"Antigravity","appLanguage":"EN"}"#;
        let es: ExecutionSettings = serde_json::from_str(wire).expect("parse execution settings");
        assert_eq!(es.app_language.as_deref(), Some("EN"));
        let serialized = serde_json::to_string(&es).expect("serialize execution settings");
        assert!(serialized.contains("\"appLanguage\":\"EN\""));
    }

    #[test]
    fn app_state_language_switching_updates_i18n_and_model_labels() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);

        st.set_app_language(AppLanguage::EN);
        assert_eq!(st.prefs.app_language, AppLanguage::EN);
        assert!(st.effective_is_english());
        assert!(i18n::is_english());
        assert_eq!(AppLanguage::SYSTEM.label(), "Follow System");
        assert_eq!(ThemeColorPreset::OBSIDIAN.label(), "Obsidian");
        assert_eq!(ChatFontScale::LARGE.label(), "Large");
        assert_eq!(ticket_status_label("RUNNING"), "Running");
        assert_eq!(effort_label("HIGH"), "High");
        assert_eq!(permission_label("APPROVAL").0, "Ask Approval");
        assert_eq!(discussion_mode_label("PARALLEL").0, "Parallel");
        assert_eq!(AppLanguage::SYSTEM.resolved_wire_code(true), "EN");
        assert_eq!(AppLanguage::SYSTEM.resolved_wire_code(false), "ZH_CN");

        st.set_app_language(AppLanguage::ZH_CN);
        assert_eq!(st.prefs.app_language, AppLanguage::ZH_CN);
        assert!(!st.effective_is_english());
        assert!(!i18n::is_english());
        assert_eq!(AppLanguage::SYSTEM.label(), "跟随系统");
        assert_eq!(ThemeColorPreset::OBSIDIAN.label(), "曜石黑");
        assert_eq!(ChatFontScale::LARGE.label(), "大号");
        assert_eq!(ticket_status_label("RUNNING"), "执行中");
        assert_eq!(effort_label("HIGH"), "高");
        assert_eq!(permission_label("APPROVAL").0, "需审批");
        assert_eq!(discussion_mode_label("PARALLEL").0, "并行会诊");
    }

    #[test]
    fn resolve_streaming_assistant_id_ignores_historical_blank_message() {
        let sess = ChatSession {
            id: "sess_live".into(),
            is_running: true,
            active_message_id: Some("a_live".into()),
            messages: vec![
                ChatMessage {
                    id: "u_1".into(),
                    is_user: true,
                    text: "old".into(),
                    ..Default::default()
                },
                ChatMessage {
                    id: "a_old_blank".into(),
                    is_user: false,
                    text: String::new(),
                    ..Default::default()
                },
                ChatMessage {
                    id: "u_2".into(),
                    is_user: true,
                    text: "可".into(),
                    ..Default::default()
                },
                ChatMessage {
                    id: "a_live".into(),
                    is_user: false,
                    text: "开始。先确认 G4 会跳过 Flow 已经出好的镜头：".into(),
                    ..Default::default()
                },
            ],
            ..Default::default()
        };

        assert_eq!(resolve_streaming_assistant_id(&sess), Some("a_live"));

        let mut no_active = sess.clone();
        no_active.active_message_id = None;
        assert_eq!(resolve_streaming_assistant_id(&no_active), Some("a_live"));

        let mut stopped = sess.clone();
        stopped.is_running = false;
        assert_eq!(resolve_streaming_assistant_id(&stopped), None);
    }

    #[test]
    fn upsert_process_step_preserves_metadata_and_after_text_offset() {
        let mut steps = Vec::new();
        upsert_process_step(
            &mut steps,
            BotProcessStep {
                uid: Some("tool_1".into()),
                title: "调用工具 · mcp__flow__list_shots".into(),
                tool_kind: "mcp".into(),
                tool_name: "mcp__flow__list_shots".into(),
                target: "list shots".into(),
                status: "running".into(),
                started_at_ms: 1733184000000,
                after_text_offset: Some(26),
                ..Default::default()
            },
        );
        upsert_process_step(
            &mut steps,
            BotProcessStep {
                uid: Some("tool_1".into()),
                status: "completed".into(),
                duration_ms: 1400,
                output_log: "ok".into(),
                after_text_offset: Some(80),
                ..Default::default()
            },
        );

        assert_eq!(steps.len(), 1);
        assert_eq!(steps[0].after_text_offset, Some(26));
        assert_eq!(steps[0].started_at_ms, 1733184000000);
        assert_eq!(steps[0].duration_ms, 1400);
        assert_eq!(steps[0].tool_kind, "mcp");
        assert_eq!(steps[0].target, "list shots");
        assert_eq!(steps[0].status, "completed");
        assert_eq!(steps[0].output_log, "ok");
    }

    #[test]
    fn build_timeline_segments_and_bottom_hint_handle_unicode_and_legacy_steps() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let p1 = "开始。先确认 Flow 🎬：";
        let p2 = "\n执行完成！";
        let full = format!("  \n{}{}", p1, p2);
        let off1 = p1.chars().count() as i32;

        let legacy = BotProcessStep {
            uid: Some("leg_1".into()),
            title: "读取文件".into(),
            tool_kind: "read".into(),
            status: "completed".into(),
            after_text_offset: None,
            ..Default::default()
        };
        let running_mcp = BotProcessStep {
            uid: Some("mcp_1".into()),
            title: "调用工具 · mcp__flow__list_shots".into(),
            tool_kind: "mcp".into(),
            tool_name: "mcp__flow__list_shots".into(),
            target: "list shots".into(),
            status: "running".into(),
            after_text_offset: Some(off1),
            ..Default::default()
        };

        let (has_inline, legacy_top, segments) =
            build_timeline_segments("m_1", &full, &[legacy.clone(), running_mcp.clone()]);
        assert!(has_inline);
        assert_eq!(legacy_top.len(), 1);
        assert_eq!(segments.len(), 3);
        assert_eq!(segments[0], TimelineSegment::TextChunk(p1.to_string()));
        assert_eq!(
            segments[2],
            TimelineSegment::TextChunk(p2.trim().to_string())
        );

        // Live inline tool running -> bottom hint suppressed
        assert_eq!(
            resolve_bottom_streaming_hint(true, &full, "", &[running_mcp.clone()], true),
            None
        );

        // Settled inline tool while still streaming -> phase-aware hint returned
        let mut done_mcp = running_mcp;
        done_mcp.status = "completed".into();
        let hint = resolve_bottom_streaming_hint(true, &full, "", &[done_mcp.clone()], true);
        assert!(hint.is_some());

        // Serde backward compatibility: legacy step JSON without new fields
        let legacy_json = r#"{"uid":"s1","title":"执行命令","command":"ls","durationLabel":"0.2s","outputLog":"ok","isWarning":false}"#;
        let parsed: BotProcessStep = serde_json::from_str(legacy_json).expect("legacy step");
        assert_eq!(parsed.status, "");
        assert_eq!(parsed.after_text_offset, None);
        assert!(parsed.args_summary.is_empty());

        let summary = summarize_tool_group(&[legacy, done_mcp], false);
        assert!(summary.contains("Flow"));
    }

    #[test]
    fn leading_pre_text_tools_merge_into_single_unified_top_trace() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let answer = "根据目前的全球区服订阅追踪数据，土耳其区最便宜。";
        let web_steps: Vec<BotProcessStep> = (1..=6)
            .map(|idx| BotProcessStep {
                uid: Some(format!("web_{}", idx)),
                title: "联网检索".into(),
                tool_kind: "web".into(),
                tool_name: "web_search".into(),
                target: format!("Google AI Ultra price {}", idx),
                status: "completed".into(),
                duration_ms: if idx == 6 { 4600 } else { 4400 },
                after_text_offset: Some(0),
                ..Default::default()
            })
            .collect();

        let (has_inline, top_steps, segments) =
            build_timeline_segments("m_uni", answer, &web_steps);
        assert!(!has_inline);
        assert_eq!(top_steps.len(), 6);
        assert_eq!(segments.len(), 1);
        assert_eq!(segments[0], TimelineSegment::TextChunk(answer.to_string()));

        let (title, meta) = summarize_unified_trace(
            "先对比各国 Apple App Store 定价与汇率。",
            &top_steps,
            false,
        );
        assert_eq!(title, "已思考 · 联网 6 次");
        assert_eq!(meta, "26.6s");

        // Hybrid: offset-0 absorbs into top trace while mid-text tool stays inline
        let intro = "我已查完定价，现在运行脚本核对汇率：";
        let outro = "\n核对完毕。";
        let mid_bash = BotProcessStep {
            uid: Some("sh_mid".into()),
            title: "终端命令".into(),
            command: "python3 fx.py".into(),
            tool_kind: "shell".into(),
            status: "completed".into(),
            duration_ms: 500,
            after_text_offset: Some(intro.chars().count() as i32),
            ..Default::default()
        };
        let (hyb_inline, hyb_top, hyb_segs) = build_timeline_segments(
            "m_hyb",
            &format!("{}{}", intro, outro),
            &[web_steps[0].clone(), mid_bash],
        );
        assert!(hyb_inline);
        assert_eq!(hyb_top.len(), 1);
        assert_eq!(hyb_top[0].uid.as_deref(), Some("web_1"));
        assert_eq!(hyb_segs.len(), 3);
        assert!(matches!(hyb_segs[1], TimelineSegment::ToolGroup { .. }));

        // Running leading step suppresses redundant bottom hint
        let mut running_web = web_steps[0].clone();
        running_web.status = "running".into();
        running_web.duration_ms = 0;
        assert_eq!(
            resolve_bottom_streaming_hint(true, "", "思考中", &[running_web], false),
            None
        );
    }

    #[test]
    fn synthetic_thought_usage_steps_filtered_from_timeline_and_trace() {
        let reply = "确实，谷歌最狠的就是全套生态绑一起。";
        let synthetic_end = BotProcessStep {
            uid: Some("agy_thought_usage".into()),
            title: "模型内部深度思考".into(),
            command: "已消耗 90 thought tokens".into(),
            duration_label: "已完成".into(),
            status: "completed".into(),
            after_text_offset: Some(reply.chars().count() as i32),
            ..Default::default()
        };
        let synthetic_no_uid = BotProcessStep {
            uid: None,
            title: "模型内部深度思考".into(),
            command: "已消耗 110 thought tokens".into(),
            duration_label: "已完成".into(),
            after_text_offset: None,
            ..Default::default()
        };

        let (has_inline, top_steps, segs) = build_timeline_segments(
            "m_agy_clean",
            reply,
            &[synthetic_end.clone(), synthetic_no_uid],
        );
        assert!(!has_inline);
        assert!(top_steps.is_empty());
        assert_eq!(segs, vec![TimelineSegment::TextChunk(reply.to_string())]);

        let real_web = BotProcessStep {
            uid: Some("web_real_1".into()),
            title: "联网检索".into(),
            tool_kind: "web".into(),
            tool_name: "web_search".into(),
            status: "completed".into(),
            after_text_offset: Some(0),
            ..Default::default()
        };
        let (mixed_inline, mixed_top, mixed_segs) =
            build_timeline_segments("m_agy_mixed", reply, &[real_web, synthetic_end]);
        assert!(!mixed_inline);
        assert_eq!(mixed_top.len(), 1);
        assert_eq!(mixed_top[0].uid.as_deref(), Some("web_real_1"));
        assert_eq!(
            mixed_segs,
            vec![TimelineSegment::TextChunk(reply.to_string())]
        );
    }

    #[test]
    fn unified_nine_category_search_and_studio_artwork_sync() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        i18n::sync_from_pref(AppLanguage::ZH_CN);
        let mut st = AppState::new(false);

        // 1. Verify all 9 categories and exact labels (图像 not 绘画; 任务/小程序/工具 separated)
        assert_eq!(SearchCategory::ALL.len(), 9);
        let labels: Vec<&str> = SearchCategory::ALL.iter().map(|c| c.label()).collect();
        assert_eq!(
            labels,
            vec!["全部", "聊天", "Bot", "图像", "文档", "项目", "任务", "小程序", "工具"]
        );

        // 2. Sync studio_artworks via snapshot & delta (with dedup and delete)
        let snap = WorkspaceSyncSnapshot {
            rev: 1,
            studio_artworks: vec![StudioArtwork {
                id: "art_1".into(),
                prompt: "赛博朋克雨夜猫".into(),
                style: "电影感".into(),
                ratio: "16:9".into(),
                file_name: "cyber_cat.png".into(),
                download_path: "/v1/attachments/cyber_cat.png".into(),
                created_at_ms: 2000,
                ..Default::default()
            }],
            projects: vec![Project {
                id: "p_1".into(),
                name: "MiloCore".into(),
                branch: "main".into(),
                subtitle: "核心引擎".into(),
                workspace_path: "/workspace/milo".into(),
                ..Default::default()
            }],
            sessions: vec![ChatSession {
                id: "s_1".into(),
                title: "渲染架构讨论".into(),
                model_name: "Claude 4".into(),
                updated_at_ms: 1500,
                messages: vec![ChatMessage {
                    id: "m_1".into(),
                    is_user: true,
                    text: "请帮我排查雨夜猫渲染管线".into(),
                    attachments: vec![
                        Attachment {
                            id: "att_img_dup".into(),
                            kind: "IMAGE".into(),
                            name: "cyber_cat.png".into(),
                            remote_path: Some("/v1/attachments/cyber_cat.png".into()),
                            ..Default::default()
                        },
                        Attachment {
                            id: "att_pdf".into(),
                            kind: "FILE".into(),
                            name: "architecture.pdf".into(),
                            mime_type: Some("application/pdf".into()),
                            ..Default::default()
                        },
                    ],
                    run_diff_card: Some(BotRunDiffCard {
                        summary: "update".into(),
                        files: vec![BotDiffFile {
                            path: "src/renderer.rs".into(),
                            additions: 12,
                            deletions: 3,
                            diff_snippet: "+render_pass()".into(),
                            ..Default::default()
                        }],
                    }),
                    ..Default::default()
                }],
                ..Default::default()
            }],
            bots: vec![BotContact {
                id: "bot_1".into(),
                name: "幕僚长".into(),
                handle: "chief".into(),
                role_tag: "总控编排".into(),
                ..Default::default()
            }],
            bot_conversations: vec![BotConversation {
                id: "bc_1".into(),
                bot_id: "bot_1".into(),
                title: "架构评审群".into(),
                kind: "GROUP".into(),
                topics: vec![BotGroupTopic {
                    id: "tp_1".into(),
                    title: "性能压测".into(),
                    messages: vec![BotChatBubble {
                        id: "bb_1".into(),
                        speaker_bot_id: Some("bot_1".into()),
                        text: "雨夜猫渲染帧率稳定在 120fps".into(),
                        created_at_ms: 3000,
                        ..Default::default()
                    }],
                    ..Default::default()
                }],
                ..Default::default()
            }],
            scheduled_tasks: vec![ScheduledTask {
                id: "tk_1".into(),
                title: "每日构建巡检".into(),
                prompt: "检查 CI 状态".into(),
                cadence: "DAILY".into(),
                time_label: "09:00".into(),
                model_name: "Claude 4".into(),
                is_enabled: true,
                next_run_label: "明天 09:00".into(),
                ..Default::default()
            }],
            plugins: vec![PluginItem {
                id: "pl_github".into(),
                name: "GitHub 仓库连接器".into(),
                description: "读取 Issues 与 PR".into(),
                category: "代码".into(),
                is_enabled: true,
                ..Default::default()
            }],
            ..Default::default()
        };
        st.apply_snapshot(snap);
        assert_eq!(st.studio_artworks.len(), 1);

        // Images tab deduplicates studio artwork & chat attachment sharing download_path (keeps AI 绘画)
        let img_res = st.search_workspace("雨夜猫", SearchCategory::Images, &SearchFilterOptions::default());
        assert_eq!(img_res.images.len(), 1);
        assert_eq!(img_res.images[0].source, SearchImageSource::StudioArtwork);

        // Bots tab matches group topic bubble
        let bot_res = st.search_workspace("120fps", SearchCategory::Bots, &SearchFilterOptions::default());
        assert_eq!(bot_res.bot_messages.len(), 1);
        assert_eq!(bot_res.bot_messages[0].topic_id.as_deref(), Some("tp_1"));

        // Documents tab matches PDF attachment and diff file
        let doc_pdf = st.search_workspace("architecture.pdf", SearchCategory::Documents, &SearchFilterOptions::default());
        assert_eq!(doc_pdf.documents.len(), 1);
        assert_eq!(doc_pdf.documents[0].extension_badge, "PDF");
        let doc_diff = st.search_workspace("renderer.rs", SearchCategory::Documents, &SearchFilterOptions::default());
        assert_eq!(doc_diff.documents.len(), 1);

        // Tasks, MiniPrograms, and Tools are strictly separated with zero overlap
        let tasks_res = st.search_workspace("巡检", SearchCategory::Tasks, &SearchFilterOptions::default());
        assert_eq!(tasks_res.scheduled_tasks.len(), 1);

        let mp_res = st.search_workspace("JSON", SearchCategory::MiniPrograms, &SearchFilterOptions::default());
        assert_eq!(mp_res.mini_programs.len(), 1);
        assert_eq!(mp_res.mini_programs[0].id, "mp_json");

        let tools_all = st.search_workspace("", SearchCategory::Tools, &SearchFilterOptions::default());
        let tool_targets: Vec<&str> = tools_all.tools.iter().map(|t| t.target_id.as_str()).collect();
        assert!(!tool_targets.contains(&"feat_projects"));
        assert!(!tool_targets.contains(&"feat_chief"));
        assert!(!tool_targets.contains(&"feat_scheduled_tasks"));
        assert!(!tool_targets.contains(&"feat_miniprograms"));
        assert!(tool_targets.contains(&"feat_drawing"));
        assert!(tool_targets.contains(&"pl_github"));

        // Delta upsert & delete for studio artworks
        st.apply_delta(DeltaPatch {
            rev: 2,
            kind: "studioArtwork".into(),
            studio_artwork: Some(StudioArtwork {
                id: "art_2".into(),
                prompt: "极简瓷白图标".into(),
                download_path: "/v1/attachments/icon.png".into(),
                created_at_ms: 4000,
                ..Default::default()
            }),
            ..Default::default()
        });
        assert_eq!(st.studio_artworks.len(), 2);
        assert_eq!(st.studio_artworks[0].id, "art_2");

        st.apply_delta(DeltaPatch {
            rev: 3,
            kind: "studioArtworkDeleted".into(),
            deleted_artwork_id: Some("art_2".into()),
            ..Default::default()
        });
        assert_eq!(st.studio_artworks.len(), 1);
        assert_eq!(st.studio_artworks[0].id, "art_1");
    }

    #[test]
    fn bot_conv_and_session_backfill_updated_at_ms_on_snapshot_and_delta() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);
        let hist_ms: i64 = 1_764_420_000_000;

        st.apply_snapshot(WorkspaceSyncSnapshot {
            rev: 1,
            sessions: vec![ChatSession {
                id: "s_hist".into(),
                updated_at: "刚刚".into(),
                updated_at_ms: 0,
                messages: vec![ChatMessage {
                    id: format!("msg_a_1_{hist_ms}"),
                    timestamp: "刚刚".into(),
                    ..Default::default()
                }],
                ..Default::default()
            }],
            bot_conversations: vec![BotConversation {
                id: "bc_hist".into(),
                last_time: "刚刚".into(),
                updated_at_ms: 0,
                messages: vec![BotChatBubble {
                    id: format!("ba_1_{hist_ms}"),
                    timestamp: "刚刚".into(),
                    created_at_ms: 0,
                    ..Default::default()
                }],
                ..Default::default()
            }],
            ..Default::default()
        });

        assert_eq!(st.sessions[0].updated_at_ms, hist_ms);
        assert_eq!(st.bot_conversations[0].updated_at_ms, hist_ms);
    }

    #[test]
    fn model_catalog_sanitization_preserves_live_backend_efforts_and_heals_poisoned_models() {
        let mut st = AppState::new(false);
        st.apply_snapshot(WorkspaceSyncSnapshot {
            rev: 2,
            model_catalog: vec![
                ModelOption {
                    provider: "Antigravity".into(),
                    slug: Some("gemini-4-carbon".into()),
                    name: "Gemini 4 Carbon".into(),
                    tag: "AGY CLI".into(),
                    context_window_tokens: 1_000_000,
                    supported_efforts: vec![],
                    default_effort: "NONE".into(),
                    supports_fast_mode: false,
                    fast_mode_hint: None,
                },
                ModelOption {
                    provider: "Antigravity".into(),
                    slug: Some("gemini-pro-orchestrator-neon".into()),
                    name: "Orchestrator (Neon)".into(),
                    tag: "多智能体编排".into(),
                    context_window_tokens: 1_000_000,
                    supported_efforts: vec!["LOW".into(), "MEDIUM".into(), "HIGH".into(), "XHIGH".into()],
                    default_effort: "HIGH".into(),
                    supports_fast_mode: false,
                    fast_mode_hint: None,
                },
                ModelOption {
                    provider: "Antigravity".into(),
                    slug: Some("gemini-pro-orchestrator".into()),
                    name: "Orchestrator (Carbon)".into(),
                    tag: "多智能体编排".into(),
                    context_window_tokens: 1_000_000,
                    supported_efforts: vec![],
                    default_effort: "NONE".into(),
                    supports_fast_mode: false,
                    fast_mode_hint: None,
                },
                ModelOption {
                    provider: "Claude".into(),
                    slug: Some("claude-fable-5-2".into()),
                    name: "Claude Fable 5.2".into(),
                    tag: "支持极速".into(),
                    context_window_tokens: 1_000_000,
                    supported_efforts: vec!["LOW".into(), "MEDIUM".into(), "HIGH".into(), "XHIGH".into(), "MAX".into()],
                    default_effort: "HIGH".into(),
                    supports_fast_mode: true,
                    fast_mode_hint: None,
                },
                ModelOption {
                    provider: "OpenCode".into(),
                    slug: Some("opencode/big-pickle".into()),
                    name: "Big Pickle".into(),
                    tag: "OpenCode".into(),
                    context_window_tokens: 200_000,
                    supported_efforts: vec![],
                    default_effort: "NONE".into(),
                    supports_fast_mode: false,
                    fast_mode_hint: None,
                },
            ],
            ..Default::default()
        });

        let carbon = find_model_option(&st.model_catalog, "Antigravity", "Gemini 4 Carbon").unwrap();
        assert_eq!(
            carbon.supported_efforts,
            vec!["LOW".to_string(), "MEDIUM".to_string(), "HIGH".to_string()]
        );
        assert_eq!(carbon.default_effort, "HIGH");
        assert_eq!(carbon.coerce_effort("NONE"), "HIGH");

        let orch_neon =
            find_model_option(&st.model_catalog, "Antigravity", "Orchestrator (Neon)").unwrap();
        assert_eq!(
            orch_neon.supported_efforts,
            vec![
                "LOW".to_string(),
                "MEDIUM".to_string(),
                "HIGH".to_string(),
                "XHIGH".to_string()
            ]
        );
        assert_eq!(orch_neon.default_effort, "HIGH");

        let orch =
            find_model_option(&st.model_catalog, "Antigravity", "Orchestrator (Carbon)").unwrap();
        assert!(orch.supported_efforts.is_empty());
        assert_eq!(orch.default_effort, "NONE");
        assert_eq!(orch.coerce_effort("HIGH"), "NONE");

        let fable = find_model_option(&st.model_catalog, "Claude", "Claude Fable 5.2").unwrap();
        assert_eq!(fable.context_window_tokens, 1_000_000);
        assert_eq!(fable.supported_efforts.len(), 5);
        assert!(fable.supports_fast_mode);

        let big_pickle = find_model_option(&st.model_catalog, "OpenCode", "Big Pickle").unwrap();
        assert!(big_pickle.supported_efforts.is_empty());
        assert_eq!(big_pickle.default_effort, "NONE");
        assert_eq!(format_token_count(1_000_000), "1M");
        assert_eq!(format_token_count(1_048_576), "1M");
        assert_eq!(format_token_count(500_000), "500K");
        assert_eq!(format_token_count(272_000), "272K");
        assert_eq!(format_token_count(200_000), "200K");
    }
}
