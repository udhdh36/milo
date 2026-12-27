use crate::i18n::{self, t};
use crate::models::*;
use serde::{Deserialize, Serialize};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, OnceLock};
use std::time::{Duration, Instant};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct CachedSessionTokens {
    msg_count: usize,
    message_seq: i64,
    last_text_len: usize,
    last_thinking_len: usize,
    raw_tokens: usize,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BotReadWatermark {
    #[serde(default)]
    pub read_seq: i64,
    #[serde(default)]
    pub last_read_bubble_id: String,
    #[serde(default)]
    pub pending_mark_read: bool,
    #[serde(default)]
    pub clear_all_scopes: bool,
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
    pub connection_failure_notified: bool,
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
    pub pending_bot_mark_read_scope: String,

    // Pending UI toast & system theme tracking
    pub is_window_active: bool,
    pub system_is_dark: bool,
    pub has_synced_system_dark: bool,
    pub toast_message: Option<String>,
    pub dismissed_approval_ids: HashSet<String>,
    pub pending_notify_target: Option<NotifyEvent>,

    // O(1) cached session token estimates (invalidated on snapshot/delta & validated by msg signature)
    session_tokens_cache: RefCell<HashMap<String, CachedSessionTokens>>,
}

impl AppState {
    #[allow(dead_code)]
    pub fn new(system_is_dark: bool) -> Self {
        Self::new_with_system_dark(system_is_dark, true)
    }

    pub fn new_with_system_dark(system_is_dark: bool, authoritative: bool) -> Self {
        #[cfg(not(test))]
        let prefs = load_prefs();
        #[cfg(test)]
        let prefs = DesktopPrefs::default();
        i18n::sync_from_pref(prefs.app_language);
        let mut st = Self {
            connected: false,
            connection_status: t("正在连接本地守护进程…", "Connecting to local daemon…").into(),
            connection_failure_notified: false,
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
            #[cfg(not(test))]
            bot_read_watermarks: load_bot_read_watermarks(),
            #[cfg(test)]
            bot_read_watermarks: HashMap::new(),
            pending_bot_mark_reads: HashMap::new(),
            pending_bot_mark_read_scope: String::new(),
            is_window_active: true,
            system_is_dark,
            has_synced_system_dark: authoritative,
            toast_message: None,
            dismissed_approval_ids: HashSet::new(),
            pending_notify_target: None,
            session_tokens_cache: RefCell::new(HashMap::new()),
        };
        if authoritative {
            st.reconcile_persisted_theme_with_system(system_is_dark);
        }
        st
    }

    pub fn format_not_connected_toast(&self, is_loopback: bool) -> String {
        if !is_loopback {
            let remote_name = self
                .prefs
                .remote_host_name
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .or_else(|| {
                    let h = self.host_info.name.trim();
                    if h.is_empty() { None } else { Some(h) }
                });
            if let Some(name) = remote_name {
                return if i18n::is_english() {
                    format!("Not connected to \"{name}\"")
                } else {
                    format!("未连接到「{name}」")
                };
            }
        }
        t("未连接到本地守护进程", "Not connected to local daemon").to_string()
    }

    pub fn reset_connection_failure_notice(&mut self) {
        self.connection_failure_notified = false;
    }

    pub fn take_connection_failure_toast(&mut self, is_loopback: bool) -> Option<String> {
        if self.connected || self.connection_failure_notified {
            return None;
        }
        self.connection_failure_notified = true;
        Some(self.format_not_connected_toast(is_loopback))
    }

    pub fn is_provider_enabled(&self, provider: &str) -> bool {
        self.provider_subscriptions
            .iter()
            .find(|s| s.provider == provider)
            .map(|s| s.is_enabled)
            .unwrap_or(true)
    }

    pub fn is_provider_configured(&self, provider: &str) -> bool {
        if let Some(cfg) = self.provider_configs.get(provider) {
            if cfg.has_api_key
                || cfg
                    .base_url
                    .as_deref()
                    .map(|u| !u.trim().is_empty())
                    .unwrap_or(false)
                || !cfg.custom_models.is_empty()
            {
                return true;
            }
        }
        self.provider_subscriptions.iter().any(|sub| {
            sub.provider == provider
                && (sub.authenticated
                    || sub.has_api_key
                    || sub
                        .base_url
                        .as_deref()
                        .map(|u| !u.trim().is_empty())
                        .unwrap_or(false))
        })
    }

    /// Configured & enabled providers shown in the model selector popover (1:1 parity with Android & macOS).
    pub fn configured_providers_for_selector(&self, active_provider: Option<&str>) -> Vec<String> {
        let defaults = ["Claude", "ChatGPT", "Antigravity", "DeepSeek"];
        let mut all: Vec<String> = defaults.iter().map(|s| (*s).to_string()).collect();
        for sub in &self.provider_subscriptions {
            if !sub.provider.trim().is_empty() && !all.contains(&sub.provider) {
                all.push(sub.provider.clone());
            }
        }
        for opt in &self.model_catalog {
            if !opt.provider.trim().is_empty() && !all.contains(&opt.provider) {
                all.push(opt.provider.clone());
            }
        }

        let configured: Vec<String> = all
            .iter()
            .filter(|p| self.is_provider_configured(p))
            .cloned()
            .collect();
        let mut result: Vec<String> = if configured.is_empty() {
            let enabled_defaults: Vec<String> = defaults
                .iter()
                .filter(|p| self.is_provider_enabled(p))
                .map(|s| (*s).to_string())
                .collect();
            if enabled_defaults.is_empty() {
                defaults.iter().map(|s| (*s).to_string()).collect()
            } else {
                enabled_defaults
            }
        } else {
            let enabled_cfg: Vec<String> = configured
                .iter()
                .filter(|p| self.is_provider_enabled(p))
                .cloned()
                .collect();
            if enabled_cfg.is_empty() {
                configured
            } else {
                enabled_cfg
            }
        };

        if let Some(active) = active_provider.map(str::trim).filter(|s| !s.is_empty()) {
            if !result.iter().any(|p| p == active) && all.iter().any(|p| p == active) {
                result.push(active.to_string());
            }
        }
        result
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
        self.is_window_active
            && self.active_dock == ActiveDock::Bot
            && self.bot_view_mode == BotViewMode::Chat
            && self.active_bot_conv_id.as_deref() == Some(conv_id)
    }

    pub fn is_bot_conv_scope_actively_viewed(
        &self,
        conv_id: &str,
        topic_id: &str,
        side_chat_id: &str,
    ) -> bool {
        if !self.is_bot_conv_actively_viewed(conv_id) {
            return false;
        }
        let Some(conv) = self.bot_conversations.iter().find(|c| c.id == conv_id) else {
            return true;
        };
        if conv.kind == "GROUP" {
            if topic_id.is_empty() {
                return true;
            }
            let active_topic = conv
                .active_topic_id
                .as_deref()
                .or_else(|| conv.topics.first().map(|t| t.id.as_str()))
                .unwrap_or("");
            active_topic.is_empty() || active_topic == topic_id
        } else {
            let active_side = conv.active_side_chat_id.as_deref().unwrap_or("");
            active_side == side_chat_id
        }
    }

    pub fn is_session_actively_viewed(&self, session_id: &str) -> bool {
        self.is_window_active
            && !session_id.is_empty()
            && self.active_dock == ActiveDock::Chat
            && self.chat_sub_page == ChatSubPage::Chat
            && self.active_session_id == session_id
    }

    // Missing targets can arrive on the next sync. A known target with a
    // conflicting sender must never redirect to that sender's first DM.
    pub fn bot_notify_target(&self, note: &NotifyEvent) -> Result<Option<&BotConversation>, ()> {
        let Some(c) = self.bot_conversations.iter().find(|c| c.id == note.target_id.trim()) else {
            return Ok(None);
        };
        let valid = if c.kind.eq_ignore_ascii_case("GROUP") {
            !matches!(note.kind.as_str(), "proactive_spark" | "proactive_status" | "routine_alert")
        } else {
            note.sender_id.is_empty() || c.bot_id == note.sender_id
        };
        if valid { Ok(Some(c)) } else { Err(()) }
    }

    pub fn infer_notify_target_type(&self, note: &NotifyEvent) -> &'static str {
        match note.target_type.trim().to_ascii_lowercase().as_str() {
            "bot" => return "bot",
            "session" => return "session",
            "device" => return "device",
            _ => {}
        }
        if note.kind == "deviceApprovalRequired" {
            return "device";
        }
        if note.is_group
            || !note.topic_id.is_empty()
            || !note.side_chat_id.is_empty()
            || matches!(
                note.kind.as_str(),
                "routine_alert" | "proactive_spark" | "proactive_status"
            )
        {
            return "bot";
        }
        if !note.target_id.is_empty() {
            if self.bot_conversations.iter().any(|c| c.id == note.target_id)
                || note.target_id.starts_with("bconv_")
            {
                return "bot";
            }
            if self.sessions.iter().any(|s| s.id == note.target_id) {
                return "session";
            }
            return "session";
        }
        ""
    }

    pub fn build_notify_id(
        target_type: &str,
        target_id: &str,
        topic_id: &str,
        side_chat_id: &str,
    ) -> String {
        match target_type {
            "device" => {
                if target_id.is_empty() {
                    "device:approval".to_string()
                } else {
                    format!("device:{target_id}")
                }
            }
            "bot" => {
                if !topic_id.is_empty() {
                    format!("bot:{target_id}:topic:{topic_id}")
                } else if !side_chat_id.is_empty() {
                    format!("bot:{target_id}:side:{side_chat_id}")
                } else {
                    format!("bot:{target_id}:main")
                }
            }
            "session" => format!("session:{target_id}"),
            _ => {
                if target_id.is_empty() {
                    "milo:general".to_string()
                } else {
                    format!("milo:{target_id}")
                }
            }
        }
    }

    pub fn strip_redundant_sender_prefix(body: &str, sender_name: &str) -> String {
        let clean_sender = sender_name.trim();
        if clean_sender.is_empty() {
            return body.to_string();
        }
        for sep in [": ", "：", ":"] {
            let prefix = format!("{clean_sender}{sep}");
            if let Some(rest) = body.strip_prefix(&prefix) {
                return rest.trim().to_string();
            }
        }
        body.to_string()
    }

    pub fn current_host_scope(&self) -> String {
        let sid = self.host_info.server_id.trim();
        if !sid.is_empty() {
            return sid.to_string();
        }
        let url = self.prefs.daemon_ws_url.trim();
        if !url.is_empty()
            && !crate::daemon::is_supervised_local_url(url, crate::daemon::DEFAULT_SUPERVISED_PORT)
        {
            return format!("url:{url}");
        }
        String::new()
    }

    pub fn watermark_storage_key(&self, conv_id: &str) -> String {
        let scope = self.current_host_scope();
        if scope.is_empty() {
            conv_id.to_string()
        } else {
            format!("{scope}::{conv_id}")
        }
    }

    pub fn lookup_bot_read_watermark(&self, conv_id: &str) -> Option<&BotReadWatermark> {
        let key = self.watermark_storage_key(conv_id);
        if let Some(wm) = self.bot_read_watermarks.get(&key) {
            return Some(wm);
        }
        if key != conv_id
            && crate::daemon::is_supervised_local_url(
                self.prefs.daemon_ws_url.trim(),
                crate::daemon::DEFAULT_SUPERVISED_PORT,
            )
        {
            return self.bot_read_watermarks.get(conv_id);
        }
        None
    }

    pub fn record_bot_read_watermark(
        &mut self,
        conv: &BotConversation,
        topic_id: Option<&str>,
        side_chat_id: Option<&str>,
        clear_all_scopes: bool,
    ) {
        self.record_bot_read_watermark_with_pending(
            conv,
            topic_id,
            side_chat_id,
            clear_all_scopes,
            true,
        );
    }

    pub fn record_bot_read_watermark_with_pending(
        &mut self,
        conv: &BotConversation,
        topic_id: Option<&str>,
        side_chat_id: Option<&str>,
        clear_all_scopes: bool,
        pending_mark_read: bool,
    ) {
        let latest = latest_bot_conv_bubble_id(conv);
        let key = self.watermark_storage_key(&conv.id);
        let entry = self.bot_read_watermarks.entry(key).or_default();
        let mut dirty = false;
        let prev_bubble = entry.last_read_bubble_id.clone();
        let next_bubble = if !latest.is_empty() {
            latest.clone()
        } else {
            prev_bubble.clone()
        };
        if conv.read_seq > entry.read_seq {
            entry.read_seq = conv.read_seq;
            dirty = true;
        }
        if !latest.is_empty() && entry.last_read_bubble_id != latest {
            entry.last_read_bubble_id = latest;
            dirty = true;
        }
        let keep_pending =
            entry.pending_mark_read && (prev_bubble.is_empty() || prev_bubble == next_bubble);
        let next_pending = pending_mark_read || keep_pending;
        if entry.pending_mark_read != next_pending {
            entry.pending_mark_read = next_pending;
            dirty = true;
        }
        if clear_all_scopes {
            if !entry.clear_all_scopes {
                entry.clear_all_scopes = true;
                dirty = true;
            }
            for t in &conv.topics {
                if entry.read_topic_ids.insert(t.id.clone()) {
                    dirty = true;
                }
            }
            for s in &conv.side_chats {
                if entry.read_side_chat_ids.insert(s.id.clone()) {
                    dirty = true;
                }
            }
        } else {
            let fallback_topic = if conv.kind.eq_ignore_ascii_case("GROUP") {
                topic_id
                    .or(conv.active_topic_id.as_deref())
                    .or_else(|| conv.topics.first().map(|t| t.id.as_str()))
            } else {
                topic_id.or(conv.active_topic_id.as_deref())
            };
            if let Some(tid) = fallback_topic {
                if !tid.is_empty() && entry.read_topic_ids.insert(tid.to_string()) {
                    dirty = true;
                }
            }
            if let Some(sid) = side_chat_id.or(conv.active_side_chat_id.as_deref()) {
                if !sid.is_empty() && entry.read_side_chat_ids.insert(sid.to_string()) {
                    dirty = true;
                }
            }
        }
        if dirty {
            #[cfg(not(test))]
            save_bot_read_watermarks(&self.bot_read_watermarks);
        }
    }

    /// Marks the currently visible foreground Bot conversation and/or Chat session read.
    /// Returns `(ui_changed, mark_read_session_id, withdraw_notify_ids)`.
    pub fn mark_active_visible_targets_read(&mut self) -> (bool, Option<String>, Vec<String>) {
        let mut changed = false;
        let mut mark_read_session_id: Option<String> = None;
        let mut withdraw_ids: Vec<String> = Vec::new();

        if let Some(cid) = self.active_bot_conv_id.clone() {
            if self.is_bot_conv_actively_viewed(&cid) {
                let existing_wm_bubble = self
                    .lookup_bot_read_watermark(&cid)
                    .map(|w| w.last_read_bubble_id.clone())
                    .unwrap_or_default();
                let mut cleared = false;
                let mut watermark_advanced = false;
                let mut snapshot: Option<(BotConversation, Option<String>, Option<String>, String)> =
                    None;
                if let Some(cv) = self.bot_conversations.iter_mut().find(|x| x.id == cid) {
                    if cv.unread_count > 0 {
                        cv.unread_count = 0;
                        cleared = true;
                    }
                    let mut active_tid = cv.active_topic_id.clone();
                    let active_sid = cv.active_side_chat_id.clone();
                    if cv.kind.eq_ignore_ascii_case("GROUP") {
                        let target_tp = if let Some(ref tid) = active_tid {
                            cv.topics.iter_mut().find(|t| &t.id == tid)
                        } else {
                            cv.topics.first_mut()
                        };
                        if let Some(tp) = target_tp {
                            active_tid = Some(tp.id.clone());
                            if tp.has_unread {
                                tp.has_unread = false;
                                cleared = true;
                            }
                        }
                    } else if let Some(ref sid) = active_sid {
                        if let Some(sc) = cv.side_chats.iter_mut().find(|s| &s.id == sid) {
                            if sc.has_unread {
                                sc.has_unread = false;
                                cleared = true;
                            }
                        }
                    }
                    let latest_id = latest_bot_conv_bubble_id(cv);
                    if !latest_id.is_empty() {
                        if cv.last_read_bubble_id != latest_id || existing_wm_bubble != latest_id {
                            watermark_advanced = true;
                        }
                        cv.last_read_bubble_id = latest_id;
                    }
                    let notif_id = Self::build_notify_id(
                        "bot",
                        &cid,
                        if cv.kind.eq_ignore_ascii_case("GROUP") {
                            active_tid.as_deref().unwrap_or("")
                        } else {
                            ""
                        },
                        if !cv.kind.eq_ignore_ascii_case("GROUP") {
                            active_sid.as_deref().unwrap_or("")
                        } else {
                            ""
                        },
                    );
                    snapshot = Some((cv.clone(), active_tid, active_sid, notif_id));
                }
                if let Some((cv_snap, tid, sid, notif_id)) = snapshot {
                    if cleared || watermark_advanced {
                        self.record_bot_read_watermark_with_pending(
                            &cv_snap,
                            tid.as_deref(),
                            sid.as_deref(),
                            false,
                            true,
                        );
                        self.queue_bot_mark_read(BotMarkReadRequest {
                            conversation_id: cid,
                            topic_id: tid,
                            side_chat_id: sid,
                            clear_all_scopes: false,
                        });
                        withdraw_ids.push(notif_id);
                        if cleared {
                            changed = true;
                        }
                    }
                }
            }
        }

        let active_sid = self.active_session_id.clone();
        if self.is_session_actively_viewed(&active_sid) {
            if let Some(sess) = self.sessions.iter_mut().find(|s| s.id == active_sid) {
                if !sess.is_running && sess.has_unread_completion {
                    sess.has_unread_completion = false;
                    mark_read_session_id = Some(active_sid.clone());
                    withdraw_ids.push(Self::build_notify_id("session", &active_sid, "", ""));
                    changed = true;
                }
            }
        }

        (changed, mark_read_session_id, withdraw_ids)
    }

    pub fn clear_bot_read_watermark(&mut self, conv_id: &str) {
        let key = self.watermark_storage_key(conv_id);
        let r1 = self.bot_read_watermarks.remove(&key).is_some();
        let r2 = if key != conv_id
            && crate::daemon::is_supervised_local_url(
                self.prefs.daemon_ws_url.trim(),
                crate::daemon::DEFAULT_SUPERVISED_PORT,
            )
        {
            self.bot_read_watermarks.remove(conv_id).is_some()
        } else {
            false
        };
        if r1 || r2 {
            #[cfg(not(test))]
            save_bot_read_watermarks(&self.bot_read_watermarks);
        }
        self.pending_bot_mark_reads.remove(conv_id);
    }

    pub fn queue_bot_mark_read(&mut self, req: BotMarkReadRequest) {
        let cur_scope = self.current_host_scope();
        if !self.pending_bot_mark_read_scope.is_empty()
            && !cur_scope.is_empty()
            && self.pending_bot_mark_read_scope != cur_scope
        {
            self.pending_bot_mark_reads.clear();
        }
        if !cur_scope.is_empty() {
            self.pending_bot_mark_read_scope = cur_scope;
        }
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

    pub fn take_pending_bot_mark_reads_for_current_host(&mut self) -> Vec<BotMarkReadRequest> {
        if !self.connected || self.pending_bot_mark_reads.is_empty() {
            return Vec::new();
        }
        let sid = self.host_info.server_id.trim();
        let url_scope = {
            let u = self.prefs.daemon_ws_url.trim();
            if !u.is_empty()
                && !crate::daemon::is_supervised_local_url(u, crate::daemon::DEFAULT_SUPERVISED_PORT)
            {
                format!("url:{u}")
            } else {
                String::new()
            }
        };
        if !self.pending_bot_mark_read_scope.is_empty()
            && !sid.is_empty()
            && self.pending_bot_mark_read_scope != sid
            && (url_scope.is_empty() || self.pending_bot_mark_read_scope != url_scope)
        {
            self.pending_bot_mark_reads.clear();
            self.pending_bot_mark_read_scope.clear();
            return Vec::new();
        }
        self.pending_bot_mark_read_scope.clear();
        self.pending_bot_mark_reads
            .drain()
            .map(|(_, req)| req)
            .collect()
    }

    pub fn reset_transient_state_for_host_switch(&mut self) {
        self.git_statuses.clear();
        self.workspace_scripts.clear();
        self.pull_requests.clear();
        self.issues.clear();
        self.staged_attachments.clear();
        self.bot_staged_attachments.clear();
        self.pending_bot_mark_reads.clear();
        self.pending_bot_mark_read_scope.clear();
        self.bot_reply_quote = None;
        self.dismissed_approval_ids.clear();
        self.viewing_project_id = None;
        self.viewing_bot_profile_id = None;
    }

    fn reconcile_incoming_bot_conv(&mut self, conv: &mut BotConversation) {
        for m in &mut conv.messages {
            if !m.is_from_user && !m.is_context_reset_marker && m.text.len() > 2_048 {
                m.text = crate::markdown::sanitize_runaway_markdown_urls(&m.text);
            }
        }
        for tp in &mut conv.topics {
            for m in &mut tp.messages {
                if !m.is_from_user && !m.is_context_reset_marker && m.text.len() > 2_048 {
                    m.text = crate::markdown::sanitize_runaway_markdown_urls(&m.text);
                }
            }
        }
        for sc in &mut conv.side_chats {
            for m in &mut sc.messages {
                if !m.is_from_user && !m.is_context_reset_marker && m.text.len() > 2_048 {
                    m.text = crate::markdown::sanitize_runaway_markdown_urls(&m.text);
                }
            }
        }
        conv.clear_group_session_overrides();
        if conv.unread_count < 0 {
            conv.unread_count = 0;
        }
        let raw_incoming_unread = conv.unread_count;
        let raw_unread_topic_ids: HashSet<String> = conv
            .topics
            .iter()
            .filter(|t| t.has_unread)
            .map(|t| t.id.clone())
            .collect();
        let raw_unread_side_ids: HashSet<String> = conv
            .side_chats
            .iter()
            .filter(|s| s.has_unread)
            .map(|s| s.id.clone())
            .collect();
        let latest_id = latest_bot_conv_bubble_id(conv);
        let mut should_sync_mark_read = false;
        let mut sync_topic_id: Option<String> = None;
        let mut sync_side_chat_id: Option<String> = None;
        let mut sync_clear_all = false;
        let mut cleared_fg = false;
        let mut suppressed_self = false;

        // 1. Actively viewed Bot conversation in foreground must clear unread immediately.
        if self.is_bot_conv_actively_viewed(&conv.id) {
            if conv.unread_count > 0 {
                conv.unread_count = 0;
                cleared_fg = true;
            }
            if conv.kind.eq_ignore_ascii_case("GROUP") {
                let target_tp = if let Some(ref tid) = conv.active_topic_id {
                    conv.topics.iter_mut().find(|t| &t.id == tid)
                } else {
                    conv.topics.first_mut()
                };
                if let Some(tp) = target_tp {
                    if tp.has_unread {
                        tp.has_unread = false;
                        sync_topic_id = Some(tp.id.clone());
                        cleared_fg = true;
                    }
                }
            } else if let Some(ref sid) = conv.active_side_chat_id {
                if let Some(sc) = conv.side_chats.iter_mut().find(|s| &s.id == sid) {
                    if sc.has_unread {
                        sc.has_unread = false;
                        sync_side_chat_id = Some(sid.clone());
                        cleared_fg = true;
                    }
                }
            }
            let fg_tid = if conv.kind.eq_ignore_ascii_case("GROUP") {
                sync_topic_id
                    .clone()
                    .or_else(|| conv.active_topic_id.clone())
                    .or_else(|| conv.topics.first().map(|t| t.id.clone()))
            } else {
                None
            };
            let fg_sid = if !conv.kind.eq_ignore_ascii_case("GROUP") {
                conv.active_side_chat_id.clone()
            } else {
                None
            };
            if cleared_fg {
                if !latest_id.is_empty() {
                    conv.last_read_bubble_id = latest_id.clone();
                }
                self.record_bot_read_watermark_with_pending(
                    conv,
                    fg_tid.as_deref(),
                    fg_sid.as_deref(),
                    false,
                    true,
                );
                self.queue_bot_mark_read(BotMarkReadRequest {
                    conversation_id: conv.id.clone(),
                    topic_id: sync_topic_id.or(fg_tid),
                    side_chat_id: sync_side_chat_id.or(fg_sid),
                    clear_all_scopes: false,
                });
                return;
            } else if !latest_id.is_empty() {
                let prev_bubble = self
                    .lookup_bot_read_watermark(&conv.id)
                    .map(|w| w.last_read_bubble_id.as_str())
                    .unwrap_or("");
                if prev_bubble != latest_id {
                    conv.last_read_bubble_id = latest_id.clone();
                    self.record_bot_read_watermark_with_pending(
                        conv,
                        fg_tid.as_deref(),
                        fg_sid.as_deref(),
                        false,
                        false,
                    );
                }
            }
        }

        // 2. Self-inconsistent stale snapshot where lastReadBubbleId already matches latest bubble.
        if !conv.last_read_bubble_id.is_empty()
            && conv.last_read_bubble_id == latest_id
            && conv.unread_count > 0
        {
            conv.unread_count = 0;
            suppressed_self = true;
            should_sync_mark_read = true;
        }

        // 3. Persistent local read watermark blocks stale unread resurrection across reconnects & restarts.
        let wm_key = self.watermark_storage_key(&conv.id);
        let existing_wm = self.lookup_bot_read_watermark(&conv.id).cloned();
        if let Some(wm) = existing_wm {
            let no_new_bubble = latest_id.is_empty() || wm.last_read_bubble_id == latest_id;
            let explicit_unread = conv.unread_count > 0
                && conv.read_seq > wm.read_seq
                && conv.last_read_bubble_id.is_empty()
                && !wm.pending_mark_read;
            if explicit_unread {
                self.clear_bot_read_watermark(&conv.id);
            } else {
                let older_seq = conv.read_seq <= wm.read_seq;
                let mut suppressed = false;
                if conv.unread_count > 0
                    && no_new_bubble
                    && (wm.pending_mark_read || older_seq || !conv.last_read_bubble_id.is_empty())
                {
                    conv.unread_count = 0;
                    suppressed = true;
                }
                if no_new_bubble && (wm.pending_mark_read || older_seq) {
                    for tp in &mut conv.topics {
                        if tp.has_unread
                            && (wm.clear_all_scopes || wm.read_topic_ids.contains(&tp.id))
                        {
                            tp.has_unread = false;
                            suppressed = true;
                        }
                    }
                    for sc in &mut conv.side_chats {
                        if sc.has_unread
                            && (wm.clear_all_scopes || wm.read_side_chat_ids.contains(&sc.id))
                        {
                            sc.has_unread = false;
                            suppressed = true;
                        }
                    }
                }
                if suppressed {
                    if !latest_id.is_empty() {
                        conv.last_read_bubble_id = latest_id.clone();
                    }
                    should_sync_mark_read = true;
                    if wm.clear_all_scopes {
                        sync_clear_all = true;
                    }
                } else if !suppressed_self
                    && raw_incoming_unread == 0
                    && conv.read_seq >= wm.read_seq
                    && raw_unread_topic_ids
                        .iter()
                        .all(|id| !wm.clear_all_scopes && !wm.read_topic_ids.contains(id))
                    && raw_unread_side_ids
                        .iter()
                        .all(|id| !wm.clear_all_scopes && !wm.read_side_chat_ids.contains(id))
                {
                    let next_seq = wm.read_seq.max(conv.read_seq);
                    if wm.pending_mark_read || next_seq != wm.read_seq {
                        let target_key = if self.bot_read_watermarks.contains_key(&wm_key) {
                            Some(wm_key)
                        } else if crate::daemon::is_supervised_local_url(
                            self.prefs.daemon_ws_url.trim(),
                            crate::daemon::DEFAULT_SUPERVISED_PORT,
                        ) && self.bot_read_watermarks.contains_key(&conv.id)
                        {
                            Some(conv.id.clone())
                        } else {
                            None
                        };
                        if let Some(tk) = target_key {
                            if let Some(entry) = self.bot_read_watermarks.get_mut(&tk) {
                                entry.read_seq = next_seq;
                                entry.pending_mark_read = false;
                                #[cfg(not(test))]
                                save_bot_read_watermarks(&self.bot_read_watermarks);
                            }
                        }
                    }
                }
            }
        }

        if should_sync_mark_read {
            self.queue_bot_mark_read(BotMarkReadRequest {
                conversation_id: conv.id.clone(),
                topic_id: sync_topic_id,
                side_chat_id: sync_side_chat_id,
                clear_all_scopes: sync_clear_all,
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

    /// Reconciles persisted theme preference against an authoritative startup/portal OS dark state.
    /// If the OS changed while the app was closed, system takes highest priority and restores SYSTEM.
    pub fn reconcile_persisted_theme_with_system(&mut self, current_system_dark: bool) -> bool {
        let prev_mode = self.prefs.theme_mode;
        let prev_dark = self.effective_dark();
        self.system_is_dark = current_system_dark;
        self.has_synced_system_dark = true;
        if self.prefs.theme_mode == ThemeMode::SYSTEM {
            self.prefs.theme_override_system_is_dark = None;
        } else if let Some(baseline) = self.prefs.theme_override_system_is_dark {
            if baseline != current_system_dark {
                self.prefs.theme_mode = ThemeMode::SYSTEM;
                self.prefs.theme_override_system_is_dark = None;
                self.save_prefs();
            }
        } else {
            self.prefs.theme_override_system_is_dark = Some(current_system_dark);
        }
        prev_mode != self.prefs.theme_mode || prev_dark != self.effective_dark()
    }

    /// Updates cached OS dark appearance with system-highest-priority semantics:
    /// whenever the OS transitions between light/dark (or diverges from a manual override's baseline),
    /// system takes over immediately and restores ThemeMode::SYSTEM.
    /// Returns true iff theme_mode or effective_dark changed.
    pub fn sync_system_dark_mode(&mut self, is_dark: bool) -> bool {
        let prev_mode = self.prefs.theme_mode;
        let prev_dark = self.effective_dark();
        let os_transitioned = self.has_synced_system_dark && self.system_is_dark != is_dark;
        let baseline_diverged = self.prefs.theme_mode != ThemeMode::SYSTEM
            && self
                .prefs
                .theme_override_system_is_dark
                .map_or(false, |b| b != is_dark);

        self.has_synced_system_dark = true;
        self.system_is_dark = is_dark;

        if self.prefs.theme_mode != ThemeMode::SYSTEM && (os_transitioned || baseline_diverged) {
            self.prefs.theme_mode = ThemeMode::SYSTEM;
            self.prefs.theme_override_system_is_dark = None;
            self.save_prefs();
        }
        prev_mode != self.prefs.theme_mode || prev_dark != self.effective_dark()
    }

    /// Updates user theme mode (and optionally refreshes system_is_dark), persisting prefs.
    pub fn set_theme_mode(&mut self, mode: ThemeMode, system_is_dark: Option<bool>) -> bool {
        let prev_mode = self.prefs.theme_mode;
        let prev_dark = self.effective_dark();
        if let Some(sys_dark) = system_is_dark {
            self.system_is_dark = sys_dark;
            self.has_synced_system_dark = true;
        }
        self.prefs.theme_mode = mode;
        self.prefs.theme_override_system_is_dark = if mode == ThemeMode::SYSTEM {
            None
        } else if self.has_synced_system_dark {
            Some(self.system_is_dark)
        } else {
            None
        };
        self.save_prefs();
        prev_mode != mode || prev_dark != self.effective_dark()
    }

    /// Quick-toggles effective dark mode; toggling back to match the current OS appearance
    /// automatically returns to ThemeMode::SYSTEM instead of locking a manual override.
    #[allow(dead_code)]
    pub fn toggle_dark_mode(&mut self) -> bool {
        let target_dark = !self.effective_dark();
        if self.has_synced_system_dark && target_dark == self.system_is_dark {
            self.set_theme_mode(ThemeMode::SYSTEM, None)
        } else {
            self.set_theme_mode(
                if target_dark {
                    ThemeMode::DARK
                } else {
                    ThemeMode::LIGHT
                },
                None,
            )
        }
    }

    #[allow(dead_code)]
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

    pub fn remember_remote_host(
        &mut self,
        server_id: Option<&str>,
        name: Option<&str>,
        os_kind: Option<&str>,
        ws_url: &str,
        device_token: Option<&str>,
        host_pub_key: Option<&str>,
    ) {
        let clean_url = ws_url.trim();
        if clean_url.is_empty()
            || crate::daemon::is_supervised_local_url(
                clean_url,
                crate::daemon::DEFAULT_SUPERVISED_PORT,
            )
        {
            return;
        }
        let sid = server_id.map(|s| s.trim()).unwrap_or("");
        let nm = name.map(|s| s.trim()).unwrap_or("");
        let os = os_kind.map(|s| s.trim()).unwrap_or("");
        let tok = device_token.map(|s| s.trim()).filter(|s| !s.is_empty());
        let pk = host_pub_key.map(|s| s.trim()).filter(|s| !s.is_empty());

        if let Some(existing) = self.prefs.saved_remote_hosts.iter_mut().find(|h| {
            (!sid.is_empty() && h.server_id == sid) || h.ws_url == clean_url
        }) {
            if !sid.is_empty() {
                existing.server_id = sid.to_string();
            }
            if !nm.is_empty() {
                existing.name = nm.to_string();
            }
            if !os.is_empty() {
                existing.os_kind = os.to_string();
            }
            existing.ws_url = clean_url.to_string();
            if let Some(t) = tok {
                existing.device_token = Some(t.to_string());
            }
            if let Some(p) = pk {
                existing.host_pub_key = Some(p.to_string());
            }
        } else {
            self.prefs.saved_remote_hosts.push(SavedRemoteHost {
                server_id: sid.to_string(),
                name: if !nm.is_empty() {
                    nm.to_string()
                } else {
                    clean_url.to_string()
                },
                os_kind: os.to_string(),
                ws_url: clean_url.to_string(),
                device_token: tok.map(|s| s.to_string()),
                host_pub_key: pk.map(|s| s.to_string()),
            });
        }
    }

    pub fn find_saved_remote_host(
        &self,
        server_id_or_id: Option<&str>,
        ws_url: Option<&str>,
    ) -> Option<&SavedRemoteHost> {
        let sid = server_id_or_id.map(|s| s.trim()).filter(|s| !s.is_empty());
        let url = ws_url.map(|s| s.trim()).filter(|s| !s.is_empty());
        if let Some(s) = sid {
            if let Some(found) = self
                .prefs
                .saved_remote_hosts
                .iter()
                .find(|h| !h.server_id.is_empty() && h.server_id == s)
            {
                return Some(found);
            }
        }
        if let Some(u) = url {
            if let Some(found) = self
                .prefs
                .saved_remote_hosts
                .iter()
                .find(|h| h.ws_url == u)
            {
                return Some(found);
            }
        }
        None
    }

    pub fn sync_active_remote_host_metadata(&mut self) {
        let ws_url = self.prefs.daemon_ws_url.trim().to_string();
        if ws_url.is_empty()
            || crate::daemon::is_supervised_local_url(
                &ws_url,
                crate::daemon::DEFAULT_SUPERVISED_PORT,
            )
        {
            return;
        }
        let sid = self.host_info.server_id.clone();
        let nm = if !self.host_info.name.trim().is_empty() {
            Some(self.host_info.name.clone())
        } else {
            self.prefs.remote_host_name.clone()
        };
        let os = self.host_info.os_kind.clone();
        let tok = self.prefs.remote_device_token.clone();
        let pk = self.prefs.remote_host_pub_key.clone();
        self.remember_remote_host(
            Some(&sid),
            nm.as_deref(),
            Some(&os),
            &ws_url,
            tok.as_deref(),
            pk.as_deref(),
        );
    }

    pub fn merge_connected_hosts(&self, incoming: Vec<ConnectedHost>) -> Vec<ConnectedHost> {
        let active_sid = self.host_info.server_id.trim();
        let active_ws = self.prefs.daemon_ws_url.trim();
        let active_is_remote = !active_ws.is_empty()
            && !crate::daemon::is_supervised_local_url(
                active_ws,
                crate::daemon::DEFAULT_SUPERVISED_PORT,
            );
        let mut merged = Vec::with_capacity(incoming.len() + self.prefs.saved_remote_hosts.len() + 1);
        let mut seen_ids: HashSet<String> = HashSet::new();
        let mut seen_urls: HashSet<String> = HashSet::new();

        for mut h in incoming {
            let h_sid = h
                .server_id
                .as_deref()
                .map(|s| s.trim())
                .filter(|s| !s.is_empty())
                .unwrap_or("")
                .to_string();
            let is_active = h.is_current
                || (!active_sid.is_empty() && (h.id == active_sid || h_sid == active_sid));
            h.is_current = is_active;
            if is_active && active_is_remote {
                h.endpoint = Some(active_ws.to_string());
                seen_urls.insert(active_ws.to_string());
            }
            if !h.id.trim().is_empty() {
                seen_ids.insert(h.id.trim().to_string());
            }
            if !h_sid.is_empty() {
                seen_ids.insert(h_sid);
            }
            if let Some(ep) = h
                .endpoint
                .as_deref()
                .map(|s| s.trim())
                .filter(|s| !s.is_empty())
            {
                if !is_active || !active_is_remote {
                    seen_urls.insert(ep.to_string());
                }
            }
            merged.push(h);
        }

        // Preserve all saved remote hosts from DesktopPrefs so delta/snapshot from one host never wipes other saved computers.
        for rec in &self.prefs.saved_remote_hosts {
            let url = rec.ws_url.trim();
            if url.is_empty()
                || crate::daemon::is_supervised_local_url(url, crate::daemon::DEFAULT_SUPERVISED_PORT)
            {
                continue;
            }
            let sid = rec.server_id.trim();
            if (!sid.is_empty() && seen_ids.contains(sid)) || seen_urls.contains(url) {
                continue;
            }
            if !sid.is_empty() {
                seen_ids.insert(sid.to_string());
            }
            seen_urls.insert(url.to_string());
            merged.push(ConnectedHost {
                id: if !sid.is_empty() {
                    sid.to_string()
                } else {
                    url.to_string()
                },
                name: if !rec.name.trim().is_empty() {
                    rec.name.trim().to_string()
                } else {
                    url.to_string()
                },
                platform: String::new(),
                status_label: String::new(),
                is_current: false,
                os_kind: rec.os_kind.clone(),
                endpoint: Some(url.to_string()),
                server_id: if sid.is_empty() {
                    None
                } else {
                    Some(sid.to_string())
                },
            });
        }

        // Also preserve any existing standby remote host entries already present in `self.connected_hosts`.
        for prev in &self.connected_hosts {
            if prev.is_current {
                continue;
            }
            let Some(ep) = prev
                .endpoint
                .as_deref()
                .map(|s| s.trim())
                .filter(|s| !s.is_empty())
            else {
                continue;
            };
            if crate::daemon::is_supervised_local_url(ep, crate::daemon::DEFAULT_SUPERVISED_PORT) {
                continue;
            }
            let psid = prev
                .server_id
                .as_deref()
                .map(|s| s.trim())
                .filter(|s| !s.is_empty())
                .unwrap_or("");
            if (!prev.id.trim().is_empty() && seen_ids.contains(prev.id.trim()))
                || (!psid.is_empty() && seen_ids.contains(psid))
                || seen_urls.contains(ep)
            {
                continue;
            }
            if !prev.id.trim().is_empty() {
                seen_ids.insert(prev.id.trim().to_string());
            }
            if !psid.is_empty() {
                seen_ids.insert(psid.to_string());
            }
            seen_urls.insert(ep.to_string());
            let mut standby = prev.clone();
            standby.is_current = false;
            merged.push(standby);
        }

        merged
    }

    pub fn apply_snapshot(&mut self, snap: WorkspaceSyncSnapshot) {
        let host_switched = !self.host_info.server_id.is_empty()
            && !snap.host_info.server_id.is_empty()
            && self.host_info.server_id != snap.host_info.server_id;
        if host_switched {
            self.reset_transient_state_for_host_switch();
        }

        self.rev = snap.rev;
        self.session_tokens_cache.borrow_mut().clear();
        self.host_info = snap.host_info;
        self.sync_active_remote_host_metadata();
        self.projects = snap.projects;

        // Always preserve local drafts (including empty strings after deletion/send);
        // never let stale remote draft_text resurrect deleted composer text.
        let prev_drafts: HashMap<String, String> = if host_switched {
            HashMap::new()
        } else {
            self.sessions
                .iter()
                .map(|s| (s.id.clone(), s.draft_text.clone()))
                .collect()
        };
        let now_ms = chrono::Utc::now().timestamp_millis();
        self.sessions = snap.sessions;
        for s in &mut self.sessions {
            for m in &mut s.messages {
                if !m.is_user && m.text.len() > 2_048 {
                    m.text = crate::markdown::sanitize_runaway_markdown_urls(&m.text);
                }
            }
            s.draft_text = prev_drafts.get(&s.id).cloned().unwrap_or_default();
            if s.updated_at_ms <= 0 {
                let backfilled = resolve_session_updated_at_ms(s, now_ms);
                if backfilled > 0 {
                    s.updated_at_ms = backfilled;
                }
            }
        }

        self.bots = snap.bots;
        let prev_convs: HashMap<String, BotConversation> = if host_switched {
            self.bot_conversations.clear();
            HashMap::new()
        } else {
            std::mem::take(&mut self.bot_conversations)
                .into_iter()
                .map(|c| (c.id.clone(), c))
                .collect()
        };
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
        self.connected_hosts = self.merge_connected_hosts(snap.connected_hosts);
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

    /// Invalidates cached token estimate for `session_id` (call after local mutations).
    pub fn invalidate_session_token_cache(&self, session_id: &str) {
        self.session_tokens_cache.borrow_mut().remove(session_id);
    }

    /// Applies an incremental delta and returns fine-grained `DirtyFlags` so the GTK UI
    /// updates ONLY affected regions (never rebuilding active chat or sidebar on quota or
    /// background session/bot deltas).
    pub fn apply_delta(&mut self, delta: DeltaPatch) -> DeltaOutcome {
        if delta.rev > self.rev {
            self.rev = delta.rev;
        }

        match delta.kind.as_str() {
            "messageChunk" => {
                if let (Some(sid), Some(mid)) = (&delta.session_id, &delta.message_id) {
                    if delta.text_replace.is_some() || delta.text_append.is_some() {
                        let is_active = self.active_session_id == *sid;
                        let on_chat_dock = self.active_dock == ActiveDock::Chat;
                        let running_lbl = t("进行中", "Running");
                        if let Some(sess) = self.sessions.iter_mut().find(|s| &s.id == sid) {
                            if let Some(msg) = sess.messages.iter_mut().rev().find(|m| &m.id == mid) {
                                if let Some(ref rep) = delta.text_replace {
                                    msg.text = rep.clone();
                                } else if let Some(ref append) = delta.text_append {
                                    msg.text.push_str(append);
                                }
                                let status_changed = sess.updated_at != running_lbl;
                                if status_changed {
                                    sess.updated_at = running_lbl.into();
                                }
                                self.session_tokens_cache.borrow_mut().remove(sid);
                                let mut dirty = DirtyFlags::NONE;
                                if status_changed && on_chat_dock {
                                    dirty.insert(DirtyFlags::SIDEBAR);
                                }
                                if is_active {
                                    dirty.insert(DirtyFlags::ACTIVE_CHAT_STREAM);
                                    return DeltaOutcome {
                                        dirty,
                                        chat_stream: Some((sid.clone(), mid.clone())),
                                        bot_stream: None,
                                    };
                                }
                                return DeltaOutcome {
                                    dirty,
                                    chat_stream: None,
                                    bot_stream: None,
                                };
                            }
                        }
                    }
                }
                return DeltaOutcome::default();
            }
            "thinkingChunk" => {
                if let (Some(sid), Some(mid)) = (&delta.session_id, &delta.message_id) {
                    if delta.text_replace.is_some() || delta.text_append.is_some() {
                        let is_active = self.active_session_id == *sid;
                        let on_chat_dock = self.active_dock == ActiveDock::Chat;
                        let running_lbl = t("进行中", "Running");
                        if let Some(sess) = self.sessions.iter_mut().find(|s| &s.id == sid) {
                            if let Some(msg) = sess.messages.iter_mut().rev().find(|m| &m.id == mid) {
                                if let Some(ref rep) = delta.text_replace {
                                    msg.thinking_text = rep.clone();
                                } else if let Some(ref append) = delta.text_append {
                                    msg.thinking_text.push_str(append);
                                }
                                let status_changed = sess.updated_at != running_lbl;
                                if status_changed {
                                    sess.updated_at = running_lbl.into();
                                }
                                self.session_tokens_cache.borrow_mut().remove(sid);
                                let mut dirty = DirtyFlags::NONE;
                                if status_changed && on_chat_dock {
                                    dirty.insert(DirtyFlags::SIDEBAR);
                                }
                                if is_active {
                                    dirty.insert(DirtyFlags::ACTIVE_CHAT_STREAM);
                                    return DeltaOutcome {
                                        dirty,
                                        chat_stream: Some((sid.clone(), mid.clone())),
                                        bot_stream: None,
                                    };
                                }
                                return DeltaOutcome {
                                    dirty,
                                    chat_stream: None,
                                    bot_stream: None,
                                };
                            }
                        }
                    }
                }
                return DeltaOutcome::default();
            }
            "sessionProcessStep" => {
                if let (Some(sid), Some(mid), Some(step)) =
                    (&delta.session_id, &delta.message_id, delta.process_step)
                {
                    let is_active = self.active_session_id == *sid;
                    let on_chat_dock = self.active_dock == ActiveDock::Chat;
                    let running_lbl = t("进行中", "Running");
                    if let Some(sess) = self.sessions.iter_mut().find(|s| &s.id == sid) {
                        if let Some(msg) = sess.messages.iter_mut().rev().find(|m| &m.id == mid) {
                            upsert_process_step(&mut msg.process_steps, step);
                            let status_changed = sess.updated_at != running_lbl;
                            if status_changed {
                                sess.updated_at = running_lbl.into();
                            }
                            let mut dirty = DirtyFlags::NONE;
                            if is_active {
                                dirty.insert(DirtyFlags::ACTIVE_CHAT_LIST);
                            }
                            if status_changed && on_chat_dock {
                                dirty.insert(DirtyFlags::SIDEBAR);
                            }
                            return DeltaOutcome {
                                dirty,
                                ..Default::default()
                            };
                        }
                    }
                }
                return DeltaOutcome::default();
            }
            "sessionAttachment" => {
                if let (Some(sid), Some(mid), Some(att)) =
                    (&delta.session_id, &delta.message_id, delta.attachment)
                {
                    let is_active = self.active_session_id == *sid;
                    let on_chat_dock = self.active_dock == ActiveDock::Chat;
                    let running_lbl = t("进行中", "Running");
                    if let Some(sess) = self.sessions.iter_mut().find(|s| &s.id == sid) {
                        if let Some(msg) = sess.messages.iter_mut().rev().find(|m| &m.id == mid) {
                            let exists = msg.attachments.iter().any(|existing| {
                                existing.id == att.id
                                    || (att.remote_path.is_some()
                                        && existing.remote_path == att.remote_path)
                            });
                            if !exists {
                                msg.attachments.push(att);
                                let status_changed = sess.updated_at != running_lbl;
                                if status_changed {
                                    sess.updated_at = running_lbl.into();
                                }
                                let mut dirty = DirtyFlags::NONE;
                                if is_active {
                                    dirty.insert(DirtyFlags::ACTIVE_CHAT_LIST);
                                }
                                if status_changed && on_chat_dock {
                                    dirty.insert(DirtyFlags::SIDEBAR);
                                }
                                return DeltaOutcome {
                                    dirty,
                                    ..Default::default()
                                };
                            }
                        }
                    }
                }
                return DeltaOutcome::default();
            }
            "botThinkingChunk" => {
                if let (Some(cid), Some(bid)) = (&delta.bot_conv_id, &delta.bubble_id) {
                    if delta.text_replace.is_some() || delta.text_append.is_some() {
                        let is_active = self.active_bot_conv_id.as_deref() == Some(cid.as_str());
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
                            if is_active {
                                return DeltaOutcome {
                                    dirty: DirtyFlags::ACTIVE_BOT_STREAM,
                                    chat_stream: None,
                                    bot_stream: Some((cid.clone(), bid.clone())),
                                };
                            }
                            return DeltaOutcome::default();
                        }
                    }
                }
                return DeltaOutcome::default();
            }
            "botBubbleChunk" => {
                if let (Some(cid), Some(bid)) = (&delta.bot_conv_id, &delta.bubble_id) {
                    if delta.text_replace.is_some() || delta.text_append.is_some() {
                        let is_active = self.active_bot_conv_id.as_deref() == Some(cid.as_str());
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
                            if is_active {
                                return DeltaOutcome {
                                    dirty: DirtyFlags::ACTIVE_BOT_STREAM,
                                    chat_stream: None,
                                    bot_stream: Some((cid.clone(), bid.clone())),
                                };
                            }
                            return DeltaOutcome::default();
                        }
                    }
                }
                return DeltaOutcome::default();
            }
            "botActivity" => {
                if let Some(cid) = &delta.bot_conv_id {
                    let is_active = self.active_bot_conv_id.as_deref() == Some(cid.as_str());
                    let on_bot_dock = self.active_dock == ActiveDock::Bot;
                    let has_bubble = delta.bubble_id.is_some();
                    if let Some(conv) = self.bot_conversations.iter_mut().find(|c| &c.id == cid) {
                        if let Some(ls) = delta.live_status_text {
                            conv.live_status_text = ls;
                        }
                        if let Some(em) = delta.live_emoji {
                            conv.live_emoji = if em.is_empty() { None } else { Some(em) };
                        }
                        if let Some(act) = delta.live_action {
                            conv.live_action = if act.is_empty() { None } else { Some(act) };
                        }
                        if let Some(eye) = delta.live_eye {
                            conv.live_eye = if eye.is_empty() { None } else { Some(eye) };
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
                        let mut dirty = DirtyFlags::NONE;
                        if is_active {
                            dirty.insert(DirtyFlags::ACTIVE_BOT_CHROME);
                            if has_bubble {
                                dirty.insert(DirtyFlags::ACTIVE_BOT_LIST);
                            }
                        }
                        if on_bot_dock {
                            dirty.insert(DirtyFlags::SIDEBAR);
                        }
                        return DeltaOutcome {
                            dirty,
                            ..Default::default()
                        };
                    }
                }
                return DeltaOutcome::default();
            }
            "botProcessStep" => {
                if let (Some(cid), Some(bid), Some(step)) =
                    (&delta.bot_conv_id, &delta.bubble_id, delta.process_step)
                {
                    let is_active = self.active_bot_conv_id.as_deref() == Some(cid.as_str());
                    if let Some(conv) = self.bot_conversations.iter_mut().find(|c| &c.id == cid) {
                        update_bot_bubbles(
                            conv,
                            delta.topic_id.as_deref(),
                            delta.side_chat_id.as_deref(),
                            bid,
                            |b| upsert_process_step(&mut b.process_steps, step.clone()),
                        );
                        let mut dirty = DirtyFlags::NONE;
                        if is_active {
                            dirty.insert(DirtyFlags::ACTIVE_BOT_LIST);
                        }
                        return DeltaOutcome {
                            dirty,
                            ..Default::default()
                        };
                    }
                }
                return DeltaOutcome::default();
            }
            "botBubbleAttachment" => {
                if let (Some(cid), Some(bid), Some(att)) =
                    (&delta.bot_conv_id, &delta.bubble_id, delta.attachment)
                {
                    let is_active = self.active_bot_conv_id.as_deref() == Some(cid.as_str());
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
                        if changed && is_active {
                            return DeltaOutcome {
                                dirty: DirtyFlags::ACTIVE_BOT_LIST,
                                ..Default::default()
                            };
                        }
                    }
                }
                return DeltaOutcome::default();
            }
            _ => {}
        }

        // Fine-grained structural deltas: compute exact DirtyFlags per mutated domain slice!
        let mut dirty = DirtyFlags::NONE;

        if let Some(cfgs) = delta.provider_configs {
            self.provider_configs = cfgs;
            dirty.insert(DirtyFlags::SETTINGS);
            dirty.insert(DirtyFlags::COMPOSER);
            if self.active_dock == ActiveDock::Panel {
                dirty.insert(DirtyFlags::NON_CHAT_STAGE);
            }
        }
        if let Some(pls) = delta.plugins {
            if !pls.is_empty() {
                self.plugins = pls;
                dirty.insert(DirtyFlags::SETTINGS);
                if self.active_dock == ActiveDock::Panel {
                    dirty.insert(DirtyFlags::NON_CHAT_STAGE);
                }
            }
        }
        if let Some(st) = delta.settings {
            self.settings = st;
            dirty.insert(DirtyFlags::SETTINGS);
            dirty.insert(DirtyFlags::COMPOSER);
            dirty.insert(DirtyFlags::HEADER);
        }

        let unread_chat_before = self.unread_chat_exists();
        let active_sid_before = self.active_session_id.clone();
        let mut any_session_touched = false;
        let mut active_session_touched = false;
        let mut subagent_of_active_touched = false;

        if let Some(mut sess) = delta.session {
            any_session_touched = true;
            self.session_tokens_cache.borrow_mut().remove(&sess.id);
            if sess.id == active_sid_before {
                active_session_touched = true;
            }
            if sess.parent_session_id.as_deref() == Some(active_sid_before.as_str()) {
                subagent_of_active_touched = true;
            }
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
            if !list.is_empty() {
                any_session_touched = true;
            }
            let now_ms = chrono::Utc::now().timestamp_millis();
            for mut sess in list {
                self.session_tokens_cache.borrow_mut().remove(&sess.id);
                if sess.id == active_sid_before {
                    active_session_touched = true;
                }
                if sess.parent_session_id.as_deref() == Some(active_sid_before.as_str()) {
                    subagent_of_active_touched = true;
                }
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
                any_session_touched = true;
                self.session_tokens_cache.borrow_mut().remove(&del_sid);
                if self.sessions.iter().any(|s| {
                    s.id == del_sid
                        && s.parent_session_id.as_deref() == Some(active_sid_before.as_str())
                }) {
                    subagent_of_active_touched = true;
                }
                self.sessions.retain_mut(|s| {
                    if s.id == del_sid {
                        return false;
                    }
                    if s.parent_session_id.as_deref() == Some(del_sid.as_str()) {
                        if !s.is_locked {
                            return false;
                        }
                        s.parent_session_id = None;
                    }
                    true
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
                    active_session_touched = true;
                }
            }
        }
        if any_session_touched {
            if self.active_session_id.is_empty() && !self.sessions.is_empty() {
                self.active_session_id = self
                    .sessions
                    .iter()
                    .find(|s| !s.is_archived && s.parent_session_id.is_none())
                    .or_else(|| self.sessions.first())
                    .map(|s| s.id.clone())
                    .unwrap_or_default();
                active_session_touched = true;
            }
            if self.active_dock == ActiveDock::Chat {
                dirty.insert(DirtyFlags::SIDEBAR);
                if matches!(
                    self.chat_sub_page,
                    ChatSubPage::ProjectsHub | ChatSubPage::ProjectOverview
                ) {
                    dirty.insert(DirtyFlags::NON_CHAT_STAGE);
                }
            }
            if self.unread_chat_exists() != unread_chat_before {
                dirty.insert(DirtyFlags::RAIL);
            }
            if active_session_touched {
                dirty.insert(DirtyFlags::ACTIVE_CHAT_LIST);
                dirty.insert(DirtyFlags::HEADER);
                dirty.insert(DirtyFlags::COMPOSER);
                dirty.insert(DirtyFlags::INSPECTOR);
            } else if subagent_of_active_touched {
                dirty.insert(DirtyFlags::INSPECTOR);
            }
        }

        if let Some(proj) = delta.project {
            let pid = proj.id.clone();
            if let Some(existing) = self.projects.iter_mut().find(|p| p.id == proj.id) {
                *existing = proj;
            } else {
                self.projects.insert(0, proj);
            }
            if self.active_dock == ActiveDock::Chat {
                dirty.insert(DirtyFlags::SIDEBAR);
                if matches!(
                    self.chat_sub_page,
                    ChatSubPage::ProjectsHub | ChatSubPage::ProjectOverview
                ) {
                    dirty.insert(DirtyFlags::NON_CHAT_STAGE);
                }
            }
            if self
                .active_session()
                .and_then(|s| s.project_id.as_deref())
                == Some(pid.as_str())
            {
                dirty.insert(DirtyFlags::HEADER);
                dirty.insert(DirtyFlags::INSPECTOR);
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
                if self.active_dock == ActiveDock::Chat {
                    dirty.insert(DirtyFlags::SIDEBAR);
                    dirty.insert(DirtyFlags::NON_CHAT_STAGE);
                    dirty.insert(DirtyFlags::HEADER);
                    dirty.insert(DirtyFlags::INSPECTOR);
                }
            }
        }
        if let Some(bot) = delta.bot {
            if let Some(existing) = self.bots.iter_mut().find(|b| b.id == bot.id) {
                *existing = bot;
            } else {
                self.bots.insert(0, bot);
            }
            if self.active_dock == ActiveDock::Bot {
                dirty.insert(DirtyFlags::SIDEBAR);
                dirty.insert(DirtyFlags::ACTIVE_BOT_CHROME);
                dirty.insert(DirtyFlags::ACTIVE_BOT_LIST);
            } else if self.active_dock == ActiveDock::Panel {
                dirty.insert(DirtyFlags::NON_CHAT_STAGE);
            }
        }
        if let Some(del_bid) = delta.deleted_bot_id {
            if !del_bid.is_empty() {
                self.delete_bot_local(&del_bid);
                if self.active_dock == ActiveDock::Bot {
                    dirty.insert(DirtyFlags::SIDEBAR);
                    dirty.insert(DirtyFlags::ACTIVE_BOT_CHROME);
                    dirty.insert(DirtyFlags::ACTIVE_BOT_LIST);
                } else if self.active_dock == ActiveDock::Panel {
                    dirty.insert(DirtyFlags::NON_CHAT_STAGE);
                }
            }
        }

        let unread_bots_before = self.total_unread_bots();
        let active_cid_before = self.active_bot_conv_id.clone();
        let mut any_bot_conv_touched = false;
        let mut active_bot_conv_touched = false;

        if let Some(mut bc) = delta.bot_conv {
            any_bot_conv_touched = true;
            if active_cid_before.as_deref() == Some(bc.id.as_str()) {
                active_bot_conv_touched = true;
            }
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
                any_bot_conv_touched = true;
                self.bot_conversations.retain(|c| c.id != del_cid);
                self.clear_bot_read_watermark(&del_cid);
                if self.active_bot_conv_id.as_deref() == Some(del_cid.as_str()) {
                    self.active_bot_conv_id = self.bot_conversations.first().map(|c| c.id.clone());
                    active_bot_conv_touched = true;
                }
            }
        }
        if any_bot_conv_touched {
            if self.active_bot_conv_id.is_none() && !self.bot_conversations.is_empty() {
                self.active_bot_conv_id = self.bot_conversations.first().map(|c| c.id.clone());
                active_bot_conv_touched = true;
            }
            if self.active_dock == ActiveDock::Bot {
                dirty.insert(DirtyFlags::SIDEBAR);
            }
            if self.total_unread_bots() != unread_bots_before {
                dirty.insert(DirtyFlags::RAIL);
            }
            if active_bot_conv_touched {
                dirty.insert(DirtyFlags::ACTIVE_BOT_LIST);
                dirty.insert(DirtyFlags::ACTIVE_BOT_CHROME);
            }
        }

        if let Some(task) = delta.scheduled_task {
            if let Some(existing) = self.scheduled_tasks.iter_mut().find(|t| t.id == task.id) {
                *existing = task;
            } else {
                self.scheduled_tasks.insert(0, task);
            }
            if self.active_dock == ActiveDock::Chat
                && self.chat_sub_page == ChatSubPage::ScheduledTasks
            {
                dirty.insert(DirtyFlags::NON_CHAT_STAGE);
            }
            dirty.insert(DirtyFlags::SETTINGS);
        }
        if let Some(del_tid) = delta.deleted_task_id {
            if !del_tid.is_empty() {
                self.scheduled_tasks.retain(|t| t.id != del_tid);
                if self.active_dock == ActiveDock::Chat
                    && self.chat_sub_page == ChatSubPage::ScheduledTasks
                {
                    dirty.insert(DirtyFlags::NON_CHAT_STAGE);
                }
                dirty.insert(DirtyFlags::SETTINGS);
            }
        }
        if let Some(subs) = delta.provider_subscriptions {
            self.provider_subscriptions = subs;
            dirty.insert(DirtyFlags::QUOTA);
            dirty.insert(DirtyFlags::RAIL);
            dirty.insert(DirtyFlags::SETTINGS);
            if self.active_dock == ActiveDock::Panel {
                dirty.insert(DirtyFlags::NON_CHAT_STAGE);
            }
        }
        if let Some(mc) = delta.model_catalog {
            if !mc.is_empty() {
                self.model_catalog = sanitize_model_catalog(mc);
                dirty.insert(DirtyFlags::COMPOSER);
                dirty.insert(DirtyFlags::SETTINGS);
                if self.active_dock == ActiveDock::Bot {
                    dirty.insert(DirtyFlags::ACTIVE_BOT_CHROME);
                }
            }
        }
        if let Some(hosts) = delta.connected_hosts {
            self.connected_hosts = self.merge_connected_hosts(hosts);
            dirty.insert(DirtyFlags::SETTINGS);
        }
        if let Some(q) = delta.quota {
            self.quota = q;
            dirty.insert(DirtyFlags::QUOTA);
            dirty.insert(DirtyFlags::RAIL);
            dirty.insert(DirtyFlags::SETTINGS);
            if self.active_dock == ActiveDock::Panel {
                dirty.insert(DirtyFlags::NON_CHAT_STAGE);
            }
        }
        if let Some(hi) = delta.host_info {
            let host_switched = !self.host_info.server_id.is_empty()
                && !hi.server_id.is_empty()
                && self.host_info.server_id != hi.server_id;
            if host_switched {
                self.reset_transient_state_for_host_switch();
            }
            let name_changed = self.host_info.name != hi.name;
            self.host_info = hi;
            self.sync_active_remote_host_metadata();
            dirty.insert(DirtyFlags::HEADER);
            dirty.insert(DirtyFlags::APPROVALS);
            dirty.insert(DirtyFlags::SETTINGS);
            if name_changed {
                dirty.insert(DirtyFlags::RAIL);
            }
        }
        if let Some(arts) = delta.studio_artworks {
            self.replace_studio_artworks(arts);
            if self.active_dock == ActiveDock::Panel {
                dirty.insert(DirtyFlags::NON_CHAT_STAGE);
            }
        }
        if let Some(art) = delta.studio_artwork {
            self.upsert_studio_artwork(art);
            if self.active_dock == ActiveDock::Panel {
                dirty.insert(DirtyFlags::NON_CHAT_STAGE);
            }
        }
        if let Some(del_aid) = delta.deleted_artwork_id {
            if !del_aid.is_empty() {
                self.studio_artworks.retain(|a| a.id != del_aid);
                if self.active_dock == ActiveDock::Panel {
                    dirty.insert(DirtyFlags::NON_CHAT_STAGE);
                }
            }
        }

        DeltaOutcome {
            dirty,
            ..Default::default()
        }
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

    pub fn conversation_display_name(&self, conv: &BotConversation) -> String {
        let primary = self.bots.iter().find(|b| b.id == conv.bot_id);
        let trimmed = conv.title.trim();
        if conv.kind.eq_ignore_ascii_case("GROUP") {
            if !trimmed.is_empty() {
                return trimmed.to_string();
            }
            let lead = primary
                .map(|b| b.name.as_str())
                .filter(|n| !n.is_empty())
                .unwrap_or("多联系人");
            return format!("{lead} 协同群");
        }
        let multi_for_same = self
            .bot_conversations
            .iter()
            .filter(|c| !c.kind.eq_ignore_ascii_case("GROUP") && c.bot_id == conv.bot_id)
            .count()
            > 1;
        if (conv.has_custom_title || multi_for_same) && !trimmed.is_empty() {
            return trimmed.to_string();
        }
        if let Some(bot) = primary {
            let bot_name = bot.name.trim();
            if !bot_name.is_empty() {
                return bot_name.to_string();
            }
        }
        if !conv.has_custom_title && (trimmed == "幕僚长总控" || trimmed == "幕僚长 · 总控") {
            return "幕僚长".to_string();
        }
        if !trimmed.is_empty() {
            return trimmed.to_string();
        }
        t("Bot 对话", "Bot Chat").to_string()
    }

    fn search_bot_conv_title(&self, conv: &BotConversation) -> String {
        self.conversation_display_name(conv)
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
                if is_empty_placeholder
                    && (sess.title == "新对话" || sess.title.eq_ignore_ascii_case("New Chat"))
                {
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

    pub fn can_remove_history(&self, id: &str) -> bool {
        self.sessions.iter().any(|s| s.id == id && !s.is_locked)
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

    pub fn delete_bot_local(&mut self, bot_id: &str) {
        if bot_id.trim().is_empty() {
            return;
        }
        self.bots.retain(|b| b.id != bot_id);
        for peer in &mut self.bots {
            peer.authorized_peer_ids.retain(|pid| pid != bot_id);
        }
        let mut removed_conv_ids = Vec::new();
        self.bot_conversations.retain_mut(|c| {
            if !c.kind.eq_ignore_ascii_case("GROUP") {
                if c.bot_id == bot_id {
                    removed_conv_ids.push(c.id.clone());
                    return false;
                }
                return true;
            }
            c.member_bot_ids.retain(|mid| mid != bot_id);
            if c.member_bot_ids.is_empty() {
                removed_conv_ids.push(c.id.clone());
                return false;
            }
            if c.bot_id == bot_id {
                c.bot_id = c.member_bot_ids[0].clone();
            }
            true
        });
        for cid in &removed_conv_ids {
            self.clear_bot_read_watermark(cid);
        }
        if self.viewing_bot_profile_id.as_deref() == Some(bot_id) {
            self.viewing_bot_profile_id = None;
            if self.bot_view_mode == BotViewMode::Profile {
                self.bot_view_mode = BotViewMode::Chat;
            }
        }
        if let Some(ref active_cid) = self.active_bot_conv_id {
            if !self.bot_conversations.iter().any(|c| &c.id == active_cid) {
                self.active_bot_conv_id = self.bot_conversations.first().map(|c| c.id.clone());
            }
        }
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
        let chief = self.resolve_chief_bot()?;
        self.bot_conversations
            .iter()
            .filter(|c| c.bot_id == chief.id && !c.kind.eq_ignore_ascii_case("GROUP"))
            .min_by_key(|c| !c.kind.eq_ignore_ascii_case("DISPATCHER"))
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
        let last_text_len = sess.messages.last().map(|m| m.text.len()).unwrap_or(0);
        let last_thinking_len = sess
            .messages
            .last()
            .map(|m| m.thinking_text.len())
            .unwrap_or(0);
        let raw_tokens = {
            let cache = self.session_tokens_cache.borrow();
            cache
                .get(&sess.id)
                .filter(|c| {
                    c.msg_count == sess.messages.len()
                        && c.message_seq == sess.message_seq
                        && c.last_text_len == last_text_len
                        && c.last_thinking_len == last_thinking_len
                })
                .map(|c| c.raw_tokens)
        }
        .unwrap_or_else(|| {
            let mut sum = 0usize;
            for m in &sess.messages {
                sum += estimate_tokens(&m.text);
                if !m.thinking_text.is_empty() {
                    sum += estimate_tokens(&m.thinking_text) / 3;
                }
            }
            if !sess.id.is_empty() {
                self.session_tokens_cache.borrow_mut().insert(
                    sess.id.clone(),
                    CachedSessionTokens {
                        msg_count: sess.messages.len(),
                        message_seq: sess.message_seq,
                        last_text_len,
                        last_thinking_len,
                        raw_tokens: sum,
                    },
                );
            }
            sum
        });
        let saved = sess.compacted_tokens_saved.max(0) as usize;
        let tokens = raw_tokens.saturating_sub(saved);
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

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct DirtyFlags(u32);

#[allow(dead_code)]
impl DirtyFlags {
    pub const NONE: Self = Self(0);
    pub const HEADER: Self = Self(1 << 0);
    pub const RAIL: Self = Self(1 << 1);
    pub const SIDEBAR: Self = Self(1 << 2);
    pub const ACTIVE_CHAT_LIST: Self = Self(1 << 3);
    pub const ACTIVE_CHAT_STREAM: Self = Self(1 << 4);
    pub const ACTIVE_BOT_LIST: Self = Self(1 << 5);
    pub const ACTIVE_BOT_STREAM: Self = Self(1 << 6);
    pub const ACTIVE_BOT_CHROME: Self = Self(1 << 7);
    pub const INSPECTOR: Self = Self(1 << 8);
    pub const COMPOSER: Self = Self(1 << 9);
    pub const QUOTA: Self = Self(1 << 10);
    pub const CONNECTION: Self = Self(1 << 11);
    pub const NON_CHAT_STAGE: Self = Self(1 << 12);
    pub const APPROVALS: Self = Self(1 << 13);
    pub const SETTINGS: Self = Self(1 << 14);
    pub const FULL: Self = Self(0x7FFF);

    pub const fn is_empty(self) -> bool {
        self.0 == 0
    }

    pub const fn contains(self, other: Self) -> bool {
        (self.0 & other.0) == other.0
    }

    pub const fn intersects(self, other: Self) -> bool {
        (self.0 & other.0) != 0
    }

    pub const fn union(self, other: Self) -> Self {
        Self(self.0 | other.0)
    }

    pub fn insert(&mut self, other: Self) {
        self.0 |= other.0;
    }

    pub fn remove(&mut self, other: Self) {
        self.0 &= !other.0;
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct DeltaOutcome {
    pub dirty: DirtyFlags,
    pub chat_stream: Option<(String, String)>,
    pub bot_stream: Option<(String, String)>,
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
                if !step.tool_kind.is_empty()
                    && (existing.tool_kind.is_empty()
                        || existing.tool_kind.eq_ignore_ascii_case("tool")
                        || !step.tool_kind.eq_ignore_ascii_case("tool"))
                {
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
    if !raw.is_empty() && !raw.eq_ignore_ascii_case("tool") {
        return raw;
    }
    let raw_title = step.title.trim();
    let fallback_name = raw_title
        .strip_prefix("调用工具 · ")
        .or_else(|| raw_title.strip_prefix("内置工具 · "))
        .unwrap_or("")
        .trim();
    let n = if step.tool_name.trim().is_empty() {
        fallback_name.to_ascii_lowercase()
    } else {
        step.tool_name.trim().to_ascii_lowercase()
    };
    let t = raw_title.to_ascii_lowercase();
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

pub fn sanitize_single_line_step_title(raw: &str, max_chars: usize) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let mut first_line = String::new();
    for seg in trimmed.split(['\n', '\r']) {
        let collapsed = seg.split_whitespace().collect::<Vec<_>>().join(" ");
        if !collapsed.is_empty() {
            first_line = collapsed;
            break;
        }
    }
    if first_line.is_empty() {
        first_line = trimmed.split_whitespace().collect::<Vec<_>>().join(" ");
    }
    if max_chars > 1 && first_line.chars().count() > max_chars {
        let clipped: String = first_line.chars().take(max_chars - 1).collect();
        format!("{}…", clipped.trim_end())
    } else {
        first_line
    }
}

pub fn step_action_title(step: &BotProcessStep) -> String {
    let kind = effective_tool_kind(step);
    let raw_owned = sanitize_single_line_step_title(&step.title, 96);
    let raw = raw_owned.as_str();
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

pub fn clean_shell_command_preview(raw: &str) -> String {
    let mut s = raw
        .replace(['\r', '\n'], " ")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");
    if let Some(rest) = s.strip_prefix("$ ") {
        s = rest.trim().to_string();
    }
    for pfx in ["run_command ", "RUN_COMMAND ", "run_shell ", "RUN_SHELL ", "Bash "] {
        if let Some(rest) = s.strip_prefix(pfx) {
            s = rest.trim().to_string();
            break;
        }
    }
    if matches!(
        s.to_ascii_lowercase().as_str(),
        "" | "bash" | "run_command" | "run_shell"
    ) {
        return String::new();
    }
    s
}

pub fn step_target_text(step: &BotProcessStep) -> String {
    let explicit = step.target.trim();
    if !explicit.is_empty() {
        return explicit.to_string();
    }
    let kind = effective_tool_kind(step);
    if kind == "shell" {
        return clean_shell_command_preview(&step.command)
            .chars()
            .take(64)
            .collect();
    }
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
            && cleaned.is_char_boundary(prefix.len())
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

/// Content-sensitive signature for live streaming step lists so in-place step transitions
/// (e.g. `running -> completed`, new `output_log`, `duration_ms`, or `is_warning` at constant len)
/// never stay trapped on the prose-only streaming fast path.
pub fn process_steps_live_sig(steps: &[BotProcessStep]) -> u64 {
    use std::collections::hash_map::DefaultHasher;
    use std::hash::{Hash, Hasher};
    let mut h = DefaultHasher::new();
    steps.len().hash(&mut h);
    for st in steps {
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
    h.finish()
}

/// Fast-path gate for live bot bubble chunk updates (`BotView::apply_stream_chunk`):
/// falls back to a full bubble rebuild whenever thinking arrives before a trace label is mounted
/// or whenever `process_steps` mutate (count or in-place status/command/output changes).
pub fn bot_live_stream_fast_path_eligible(
    thinking_text: &str,
    has_think_lbl: bool,
    steps: &[BotProcessStep],
    expected_steps_sig: u64,
) -> bool {
    let needs_think_mount = !thinking_text.trim().is_empty() && !has_think_lbl;
    let steps_unchanged = process_steps_live_sig(steps) == expected_steps_sig;
    !needs_think_mount && steps_unchanged
}

/// Computes whether the unified top trace (thinking + leading steps) should be expanded.
/// Always collapsed by default (even while actively reasoning or running tools);
/// expands strictly when explicitly clicked by the user.
pub fn resolve_effective_process_expanded(
    _is_streaming: bool,
    _displayed_text: &str,
    thinking: &str,
    steps: &[BotProcessStep],
    manually_expanded: bool,
    manually_collapsed_live: bool,
) -> bool {
    let visible = visible_process_steps(steps);
    let has_thinking = !thinking.trim().is_empty();
    let has_steps = !visible.is_empty();
    if !has_thinking && !has_steps {
        return false;
    }
    if manually_collapsed_live && !manually_expanded {
        return false;
    }
    manually_expanded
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
        } else {
            t("思考中", "Thinking").into()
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
                    t("正在整理结果…", "Synthesizing output…")
                } else {
                    t("正在整理结果并思考…", "Reviewing output & thinking…")
                }
                .into(),
            );
        }
        // Top editorial trace row already displays "思考中" / live thinking — avoid double-stacking.
        return None;
    }
    if has_inline && !steps.is_empty() && !has_running {
        return Some(
            if thinking.trim().is_empty() {
                t("正在整理结果…", "Synthesizing…")
            } else {
                t("正在整理结果并继续思考…", "Processing results & thinking…")
            }
            .into(),
        );
    }
    // Active prose streaming itself is the cleanest indicator — zero footer churn.
    None
}

/// Pure scroll-follow decision for Linux GTK4 chat and bot message feeds.
/// Ensures entering a session/bot/topic/side-chat, returning from a non-chat mode,
/// or populating messages from 0 -> N (cold start / snapshot sync) always lands at
/// the bottom, while respecting manual upward scrolling during background updates.
pub fn should_scroll_to_bottom_on_refresh(
    force_scroll: bool,
    scope_changed: bool,
    returned_to_chat_mode: bool,
    prev_message_count: usize,
    next_message_count: usize,
    was_near_bottom: bool,
    user_scrolled_up: bool,
) -> bool {
    if next_message_count == 0 {
        return false;
    }
    if force_scroll || scope_changed || returned_to_chat_mode {
        return true;
    }
    if prev_message_count == 0 {
        return true;
    }
    !user_scrolled_up && was_near_bottom
}

/// Maximum fraction of the visible viewport height a user prompt may occupy to serve as
/// the streaming turn-top anchor (matches Android `ChatScrollMath` / iOS / macOS 0.45).
pub const MAX_USER_ANCHOR_VIEWPORT_RATIO: f64 = 0.45;

/// Computes the maximum downward scroll delta (in pixels) allowed while auto-following an
/// active streaming turn (ChatGPT / Gemini / Claude mobile & desktop parity):
/// - Allows the current turn to rise smoothly until its top anchor reaches `top_anchor_limit`.
/// - Once the anchor reaches (or is already above) `top_anchor_limit`, returns `0.0` so
///   streaming output NEVER drags unread top content off-screen.
pub fn compute_anchored_stream_follow_delta(
    distance_from_bottom: f64,
    anchor_top_in_viewport: Option<f64>,
    top_anchor_limit: f64,
) -> f64 {
    if distance_from_bottom <= 0.5 {
        return 0.0;
    }
    let Some(anchor_top) = anchor_top_in_viewport else {
        return 0.0;
    };
    let available_headroom = (anchor_top - top_anchor_limit).max(0.0);
    distance_from_bottom.min(available_headroom)
}

pub const MAX_STAGE_USER_VIEWPORT_RATIO: f64 = 0.72;
pub const LONG_PROMPT_CONTEXT_PEEK_PX: f64 = 96.0;

/// Computes dynamic trailing stage spacer height below a newly sent Chat turn so the user bubble
/// glides smoothly to the top of the viewport and the reply pours downward with zero scroll jump,
/// shrinking 1:1 to `0.0` once the turn fills the viewport. (Chat ONLY, never Bot.)
pub fn compute_send_stage_spacer_height(
    usable_viewport_height: f64,
    active_turn_height: f64,
    user_row_height: f64,
) -> f64 {
    if usable_viewport_height <= 1.0 {
        return 0.0;
    }
    let safe_turn = active_turn_height.max(0.0);
    let safe_user = user_row_height.max(0.0);
    if safe_user <= usable_viewport_height * MAX_STAGE_USER_VIEWPORT_RATIO {
        return (usable_viewport_height - safe_turn).max(0.0);
    }
    let clipped_above = (safe_user - LONG_PROMPT_CONTEXT_PEEK_PX).max(0.0);
    let visible_turn_tail = (safe_turn - clipped_above).max(0.0);
    (usable_viewport_height - visible_turn_tail).max(0.0)
}

/// Computes target `vadjustment` scroll Y placing a newly sent Chat user row cleanly at
/// `top_anchor_limit` (or showing the bottom `96px` context + assistant reply for ultra-long pastes).
pub fn compute_send_stage_target_y(
    user_doc_min_y: f64,
    user_row_height: f64,
    top_anchor_limit: f64,
    usable_viewport_height: f64,
) -> f64 {
    let safe_user = user_row_height.max(0.0);
    if usable_viewport_height > 1.0 && safe_user > usable_viewport_height * MAX_STAGE_USER_VIEWPORT_RATIO {
        return ((user_doc_min_y + safe_user - LONG_PROMPT_CONTEXT_PEEK_PX) - top_anchor_limit).max(0.0);
    }
    (user_doc_min_y - top_anchor_limit).max(0.0)
}

/// Resolves `(user_anchor_idx, reply_anchor_idx)` candidates for the active turn in a
/// Chat (`is_bot_timeline = false`) or Bot (`is_bot_timeline = true`) timeline.
/// Each entry in `items` is `(is_user, is_reset_marker)`.
pub fn resolve_turn_anchor_indices(
    items: &[(bool, bool)],
    is_bot_timeline: bool,
) -> (Option<usize>, Option<usize>) {
    if items.is_empty() {
        return (None, None);
    }
    if !is_bot_timeline {
        let Some(asst_idx) = items
            .iter()
            .rposition(|&(is_user, is_reset)| !is_user && !is_reset)
        else {
            let user_only = items
                .iter()
                .rposition(|&(is_user, is_reset)| is_user && !is_reset);
            return (user_only, None);
        };
        let user_idx = if asst_idx > 0 && items[asst_idx - 1].0 && !items[asst_idx - 1].1 {
            Some(asst_idx - 1)
        } else {
            None
        };
        return (user_idx, Some(asst_idx));
    }
    if let Some(user_idx) = items
        .iter()
        .rposition(|&(is_user, is_reset)| is_user && !is_reset)
    {
        if user_idx + 1 < items.len() {
            let first_reply = items[(user_idx + 1)..]
                .iter()
                .position(|&(_, is_reset)| !is_reset)
                .map(|off| user_idx + 1 + off);
            return (Some(user_idx), first_reply);
        }
    }
    let fallback_reply = items.iter().rposition(|&(_, is_reset)| !is_reset);
    (None, fallback_reply)
}

/// Selects the effective turn-top anchor row index given measured row heights.
pub fn select_turn_anchor_index<F>(
    items: &[(bool, bool)],
    viewport_height: f64,
    height_for_idx: F,
    is_bot_timeline: bool,
) -> Option<usize>
where
    F: Fn(usize) -> Option<f64>,
{
    let (user_idx, reply_idx) = resolve_turn_anchor_indices(items, is_bot_timeline);
    let max_user_h = viewport_height.max(1.0) * MAX_USER_ANCHOR_VIEWPORT_RATIO;
    if let Some(uid) = user_idx {
        if let Some(h) = height_for_idx(uid) {
            if h > 0.5 && h <= max_user_h {
                return Some(uid);
            }
        }
    }
    reply_idx.or(user_idx)
}

/// Decides whether an incremental message refresh should perform a full bottom pin
/// (cold load, explicit force scroll, user message send, or fresh empty placeholder)
/// vs turn-top anchored stream follow.
pub fn should_full_pin_to_bottom_on_incremental(
    force_scroll: bool,
    prev_message_count: usize,
    next_message_count: usize,
    last_is_user: bool,
    is_fresh_empty_placeholder: bool,
    user_scrolled_up: bool,
) -> bool {
    if next_message_count == 0 {
        return false;
    }
    if force_scroll || prev_message_count == 0 {
        return true;
    }
    let count_grew = next_message_count > prev_message_count;
    if count_grew && last_is_user {
        return true;
    }
    !user_scrolled_up && count_grew && is_fresh_empty_placeholder
}

/// Computes compensated vertical scroll `value` when the conversation `ScrolledWindow` viewport
/// shrinks from below (`new_page < prev_page`, e.g. multi-line composer expansion or attachment strip)
/// while the reader is at the bottom, ensuring the bottom message is never occluded while avoiding
/// pushing short send-stage turns off the top through empty `trailing_spacer`.
pub fn compute_viewport_shrink_scroll_y(
    upper: f64,
    prev_page: f64,
    new_page: f64,
    cur_value: f64,
    user_scrolled_up: bool,
    trailing_spacer: f64,
) -> Option<f64> {
    if user_scrolled_up || prev_page <= 1.0 || new_page <= 1.0 || upper <= new_page + 1.0 {
        return None;
    }
    let shrink = prev_page - new_page;
    if shrink <= 0.5 {
        return None;
    }
    let prev_max = (upper - prev_page).max(0.0);
    let next_max = (upper - new_page).max(0.0);
    let spacer = trailing_spacer.max(0.0);
    if spacer > 0.5 {
        let real_upper = (upper - spacer).max(0.0);
        let prev_real_max = (real_upper - prev_page).max(0.0);
        let prev_stage_dist = (prev_max - cur_value).max(0.0);
        let prev_real_dist = (prev_real_max - cur_value).max(0.0);
        if prev_stage_dist > 36.0 && prev_real_dist > 36.0 {
            return None;
        }
        let next_real_max = (real_upper - new_page).max(0.0);
        let target = cur_value.max(next_real_max).clamp(0.0, next_max);
        return if (target - cur_value).abs() > 0.5 {
            Some(target)
        } else {
            None
        };
    }
    let prev_dist = (prev_max - cur_value).max(0.0);
    if prev_dist > 36.0 {
        return None;
    }
    let target = (next_max - prev_dist).clamp(0.0, next_max);
    if (target - cur_value).abs() > 0.5 {
        Some(target)
    } else {
        None
    }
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
                return;
            }
        }
    }
    if let Some(tid) = topic_id.filter(|s| !s.is_empty()) {
        if let Some(tp) = conv.topics.iter_mut().find(|t| t.id == tid) {
            if let Some(b) = tp.messages.iter_mut().rev().find(|b| b.id == bubble_id) {
                f(b);
                return;
            }
        }
    }
    if let Some(b) = conv.messages.iter_mut().rev().find(|b| b.id == bubble_id) {
        f(b);
        return;
    }
    for sc in &mut conv.side_chats {
        if let Some(b) = sc.messages.iter_mut().rev().find(|b| b.id == bubble_id) {
            f(b);
            return;
        }
    }
    for tp in &mut conv.topics {
        if let Some(b) = tp.messages.iter_mut().rev().find(|b| b.id == bubble_id) {
            f(b);
            return;
        }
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

struct PendingPrivateWrite {
    content: String,
    not_before: Instant,
}

#[derive(Default)]
struct PrivateWriterState {
    pending: HashMap<PathBuf, PendingPrivateWrite>,
    requested_flush_gen: u64,
    completed_flush_gen: u64,
}

static PRIVATE_WRITER: OnceLock<Arc<(Mutex<PrivateWriterState>, Condvar)>> = OnceLock::new();
static TMP_FILE_SEQ: AtomicU64 = AtomicU64::new(1);

fn write_private_file_atomic_sync(path: &Path, content: &str) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(parent, fs::Permissions::from_mode(0o700));
        }
    }
    let seq = TMP_FILE_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_path = path.with_extension(format!("json.tmp.{}.{seq}", std::process::id()));
    let mut opts = OpenOptions::new();
    opts.write(true).create(true).truncate(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    if let Ok(mut f) = opts.open(&tmp_path) {
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = f.set_permissions(fs::Permissions::from_mode(0o600));
        }
        if f.write_all(content.as_bytes()).is_ok() && f.sync_all().is_ok() {
            let _ = fs::rename(&tmp_path, path);
            return;
        }
    }
    let _ = fs::remove_file(&tmp_path);
}

fn ensure_private_writer() -> &'static Arc<(Mutex<PrivateWriterState>, Condvar)> {
    PRIVATE_WRITER.get_or_init(|| {
        let shared = Arc::new((Mutex::new(PrivateWriterState::default()), Condvar::new()));
        let bg = shared.clone();
        let _ = std::thread::Builder::new()
            .name("milo-prefs-writer".into())
            .spawn(move || {
                let (lock, cvar) = &*bg;
                loop {
                    let (batch, flush_target) = {
                        let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
                        loop {
                            let flush_pending = st.requested_flush_gen > st.completed_flush_gen;
                            if flush_pending {
                                let all: Vec<(PathBuf, String)> = st
                                    .pending
                                    .drain()
                                    .map(|(p, w)| (p, w.content))
                                    .collect();
                                break (all, Some(st.requested_flush_gen));
                            }
                            if st.pending.is_empty() {
                                st = cvar.wait(st).unwrap_or_else(|e| e.into_inner());
                                continue;
                            }
                            let now = Instant::now();
                            let earliest = st
                                .pending
                                .values()
                                .map(|w| w.not_before)
                                .min()
                                .unwrap_or(now);
                            if earliest <= now {
                                let due_paths: Vec<PathBuf> = st
                                    .pending
                                    .iter()
                                    .filter(|(_, w)| w.not_before <= now)
                                    .map(|(p, _)| p.clone())
                                    .collect();
                                let mut due = Vec::with_capacity(due_paths.len());
                                for p in due_paths {
                                    if let Some(w) = st.pending.remove(&p) {
                                        due.push((p, w.content));
                                    }
                                }
                                break (due, None);
                            }
                            let wait_dur = earliest.saturating_duration_since(now);
                            let (next_st, _) =
                                cvar.wait_timeout(st, wait_dur).unwrap_or_else(|e| e.into_inner());
                            st = next_st;
                        }
                    };

                    for (path, content) in batch {
                        write_private_file_atomic_sync(&path, &content);
                    }

                    if let Some(target_gen) = flush_target {
                        let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
                        if st.completed_flush_gen < target_gen {
                            st.completed_flush_gen = target_gen;
                        }
                        cvar.notify_all();
                    }
                }
            });
        shared
    })
}

/// Offloads atomic `0600` private file persistence + `fsync` to a debounced background writer thread
/// so the GTK4 main thread never stalls on disk I/O.
pub(crate) fn write_private_file_atomic(path: &Path, content: &str) {
    let shared = ensure_private_writer();
    let (lock, cvar) = &**shared;
    {
        let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
        st.pending.insert(
            path.to_path_buf(),
            PendingPrivateWrite {
                content: content.to_string(),
                not_before: Instant::now() + Duration::from_millis(250),
            },
        );
    }
    cvar.notify_one();
}

/// Synchronously flushes all queued debounced private file writes (used on clean shutdown & tests).
pub fn flush_private_file_writes() {
    let Some(shared) = PRIVATE_WRITER.get() else {
        return;
    };
    let (lock, cvar) = &**shared;
    let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
    st.requested_flush_gen = st.requested_flush_gen.saturating_add(1);
    let target = st.requested_flush_gen;
    cvar.notify_all();
    while st.completed_flush_gen < target {
        st = cvar.wait(st).unwrap_or_else(|e| e.into_inner());
    }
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
                if let Some(ref tk) = b.takeover_card {
                    if !tk.is_resolved {
                        format!("{}:takeover:{}", b.id, tk.id)
                    } else if let Some(ref ap) = b.approval_card {
                        if ap.decision.is_empty() || ap.decision.eq_ignore_ascii_case("PENDING") {
                            format!("{}:appr:{}", b.id, ap.id)
                        } else {
                            b.id.clone()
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
                            b.id.clone()
                        }
                    } else {
                        b.id.clone()
                    }
                } else if let Some(ref ap) = b.approval_card {
                    if ap.decision.is_empty() || ap.decision.eq_ignore_ascii_case("PENDING") {
                        format!("{}:appr:{}", b.id, ap.id)
                    } else {
                        b.id.clone()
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
                        b.id.clone()
                    }
                } else {
                    b.id.clone()
                }
            };
            if b.created_at_ms > best_ms || (b.created_at_ms == best_ms && !key.is_empty()) {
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
    if let Some(prev) = existing {
        fn preserve_live_timestamps(next: &mut [BotChatBubble], old: &[BotChatBubble]) {
            if next.is_empty() || old.is_empty() {
                return;
            }
            let by_id: HashMap<&str, (&str, i64)> = old
                .iter()
                .map(|b| (b.id.as_str(), (b.delivery_status.as_str(), b.created_at_ms)))
                .collect();
            for b in next.iter_mut() {
                if let Some(&(prev_status, prev_ms)) = by_id.get(b.id.as_str()) {
                    if prev_ms > 0 {
                        let is_live_replying = !b.is_from_user
                            && b.delivery_status.eq_ignore_ascii_case("REPLYING")
                            && prev_status.eq_ignore_ascii_case("REPLYING");
                        if is_live_replying || b.created_at_ms <= 0 {
                            b.created_at_ms = prev_ms;
                        }
                    }
                }
            }
        }
        preserve_live_timestamps(&mut incoming.messages, &prev.messages);
        for t in &mut incoming.topics {
            if let Some(old_t) = prev.topics.iter().find(|ot| ot.id == t.id) {
                preserve_live_timestamps(&mut t.messages, &old_t.messages);
            }
        }
        for s in &mut incoming.side_chats {
            if let Some(old_s) = prev.side_chats.iter().find(|os| os.id == s.id) {
                preserve_live_timestamps(&mut s.messages, &old_s.messages);
            }
        }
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

#[cfg(not(test))]
fn bot_read_watermarks_path() -> PathBuf {
    let base = dirs::config_dir().unwrap_or_else(|| {
        dirs::home_dir()
            .unwrap_or_else(|| PathBuf::from("/tmp"))
            .join(".config")
    });
    base.join("milo").join("bot-read-watermarks.json")
}

#[cfg(not(test))]
fn load_bot_read_watermarks() -> HashMap<String, BotReadWatermark> {
    let path = bot_read_watermarks_path();
    fs::read_to_string(&path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

#[cfg(not(test))]
fn save_bot_read_watermarks(map: &HashMap<String, BotReadWatermark>) {
    let path = bot_read_watermarks_path();
    if let Ok(json) = serde_json::to_string_pretty(map) {
        write_private_file_atomic(&path, &json);
    }
}

/// Target height (px) for the framed model-list card inside model selector popovers
/// (54px per row + 1px hairline divider, capped to `max_height` so long lists scroll cleanly).
pub fn compute_model_list_target_height(model_count: usize, max_height: i32) -> i32 {
    const ROW_H: i32 = 54;
    const DIV_H: i32 = 1;
    let natural = if model_count == 0 {
        ROW_H
    } else {
        (model_count as i32) * ROW_H + ((model_count.saturating_sub(1)) as i32) * DIV_H
    };
    natural.min(max_height.max(ROW_H))
}

/// Critically damped spring integrator (`stiffness = 440, damping_ratio = 0.94`, zero overshoot)
/// shared by GTK4 frame-clock model-list height animations (matching macOS & Android physics).
pub fn step_model_popover_height_spring(
    position: f64,
    velocity: f64,
    target: f64,
    dt_sec: f64,
) -> (f64, f64, bool) {
    const STIFFNESS: f64 = 440.0;
    const DAMPING_RATIO: f64 = 0.94;
    let clamped_dt = dt_sec.clamp(1.0 / 240.0, 1.0 / 30.0);
    let damping = 2.0 * DAMPING_RATIO * STIFFNESS.sqrt();
    let h = clamped_dt / 2.0;
    let mut pos = position;
    let mut vel = velocity;
    for _ in 0..2 {
        let accel = -STIFFNESS * (pos - target) - damping * vel;
        vel += accel * h;
        pos += vel * h;
    }
    if (pos - target).abs() < 0.35 && vel.abs() < 1.0 {
        (target, 0.0, true)
    } else {
        (pos, vel, false)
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

        // Temporary manual DARK while OS is Light: holds on redundant Light sync,
        // but OS switching Light -> Dark has highest priority and reclaims ThemeMode::SYSTEM.
        assert!(st.set_theme_mode(ThemeMode::DARK, None));
        assert_eq!(st.prefs.theme_override_system_is_dark, Some(false));
        assert!(st.effective_dark());
        assert!(!st.sync_system_dark_mode(false));
        assert_eq!(st.prefs.theme_mode, ThemeMode::DARK);

        assert!(st.sync_system_dark_mode(true));
        assert_eq!(st.prefs.theme_mode, ThemeMode::SYSTEM);
        assert_eq!(st.prefs.theme_override_system_is_dark, None);
        assert!(st.effective_dark());

        // Subsequent OS switch Dark -> Light immediately follows system
        assert!(st.sync_system_dark_mode(false));
        assert_eq!(st.prefs.theme_mode, ThemeMode::SYSTEM);
        assert!(!st.effective_dark());

        // Quick-toggle from SYSTEM(dark) -> LIGHT, then toggling back to match OS returns to SYSTEM
        assert!(st.sync_system_dark_mode(true));
        assert!(st.toggle_dark_mode());
        assert_eq!(st.prefs.theme_mode, ThemeMode::LIGHT);
        assert_eq!(st.prefs.theme_override_system_is_dark, Some(true));
        assert!(!st.effective_dark());
        assert!(st.toggle_dark_mode());
        assert_eq!(st.prefs.theme_mode, ThemeMode::SYSTEM);
        assert_eq!(st.prefs.theme_override_system_is_dark, None);
        assert!(st.effective_dark());

        // Cold-start reconciliation: OS changed while closed -> reclaims SYSTEM
        st.prefs.theme_mode = ThemeMode::LIGHT;
        st.prefs.theme_override_system_is_dark = Some(true);
        assert!(st.reconcile_persisted_theme_with_system(false));
        assert_eq!(st.prefs.theme_mode, ThemeMode::SYSTEM);
        assert_eq!(st.prefs.theme_override_system_is_dark, None);
        assert!(!st.effective_dark());

        // Cold-start reconciliation: OS unchanged -> preserves manual override
        st.prefs.theme_mode = ThemeMode::LIGHT;
        st.prefs.theme_override_system_is_dark = Some(true);
        assert!(!st.reconcile_persisted_theme_with_system(true));
        assert_eq!(st.prefs.theme_mode, ThemeMode::LIGHT);
        assert!(!st.effective_dark());

        // Legacy prefs without baseline: preserved once and anchored, then next OS change reclaims SYSTEM
        st.prefs.theme_mode = ThemeMode::DARK;
        st.prefs.theme_override_system_is_dark = None;
        assert!(!st.reconcile_persisted_theme_with_system(false));
        assert_eq!(st.prefs.theme_mode, ThemeMode::DARK);
        assert_eq!(st.prefs.theme_override_system_is_dark, Some(false));
        assert!(st.sync_system_dark_mode(true));
        assert_eq!(st.prefs.theme_mode, ThemeMode::SYSTEM);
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
    fn bot_reports_wait_for_exact_conversation_and_reject_wrong_owner() {
        let _guard = i18n::TEST_I18N_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);
        st.bots.push(BotContact {
            id: "bot_a".into(),
            role_kind: "SPECIALIST".into(),
            ..Default::default()
        });
        st.bot_conversations.push(BotConversation {
            id: "dm_a".into(),
            bot_id: "bot_a".into(),
            kind: "DIRECT".into(),
            ..Default::default()
        });
        assert!(st.resolve_chief_bot().is_none());
        assert!(st.resolve_chief_conv_id().is_none());
        let mut note = NotifyEvent {
            target_id: "dm_later".into(),
            sender_id: "bot_a".into(),
            kind: "routine_alert".into(),
            ..Default::default()
        };
        assert!(matches!(st.bot_notify_target(&note), Ok(None)));
        note.target_id = "dm_a".into();
        assert!(matches!(st.bot_notify_target(&note), Ok(Some(_))));
        note.sender_id = "bot_b".into();
        assert!(st.bot_notify_target(&note).is_err());
        st.bot_conversations[0].kind = "GROUP".into();
        assert!(st.bot_notify_target(&note).is_err());
        note.kind = "task_complete".into();
        assert!(matches!(st.bot_notify_target(&note), Ok(Some(_))));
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
    fn preserve_summary_and_locked_child() {
        let _guard = i18n::TEST_I18N_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);
        let mut child = ChatSession {
            id: "child".into(),
            parent_session_id: Some("parent".into()),
            messages: vec![
                ChatMessage { id: "summary".into(), text: "summary".into(), ..Default::default() },
                ChatMessage { id: "q".into(), text: "question".into(), is_user: true, ..Default::default() },
                ChatMessage { id: "a".into(), text: "answer".into(), ..Default::default() },
            ],
            ..Default::default()
        };
        assert!(!child.can_regenerate_at(0));
        assert!(child.can_regenerate_at(2));
        child.is_locked = true;
        assert!(!child.can_regenerate_at(2));
        st.sessions.push(child);
        assert!(!st.can_remove_history("child"));
        st.apply_delta(DeltaPatch {
            rev: 1,
            kind: "sessionDelete".into(),
            deleted_session_id: Some("parent".into()),
            ..Default::default()
        });
        let kept = st.sessions.iter().find(|s| s.id == "child").unwrap();
        assert!(kept.parent_session_id.is_none() && kept.is_locked);
        assert_eq!(kept.messages.len(), 3);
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
        assert_eq!(parsed.theme_override_system_is_dark, None);
        assert_eq!(parsed.theme_color_preset, ThemeColorPreset::OCEAN_BLUE);
        assert!(!parsed.sidebar_open);

        // Round-trip theme_override_system_is_dark in DesktopPrefs
        let mut override_prefs = DesktopPrefs::default();
        override_prefs.theme_mode = ThemeMode::LIGHT;
        override_prefs.theme_override_system_is_dark = Some(true);
        let override_raw = serde_json::to_string(&override_prefs).expect("serialize override prefs");
        let override_back: DesktopPrefs =
            serde_json::from_str(&override_raw).expect("deserialize override prefs");
        assert_eq!(override_back.theme_mode, ThemeMode::LIGHT);
        assert_eq!(override_back.theme_override_system_is_dark, Some(true));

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
    fn step_target_text_handles_multibyte_utf8_without_panic() {
        let step = BotProcessStep {
            tool_kind: "read".into(),
            tool_name: "read".into(),
            command: "读取文件中文路径/测试.rs".into(),
            ..Default::default()
        };
        let out = step_target_text(&step);
        assert!(out.contains("读取文件中文路径"));
    }

    #[test]
    fn apply_snapshot_host_switch_clears_cross_host_caches() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);
        st.host_info.server_id = "srv_host_a".into();
        st.git_statuses.insert("p1".into(), GitStatusSummary::default());
        st.staged_attachments.insert("s1".into(), vec![Attachment::default()]);
        st.viewing_project_id = Some("p1".into());

        let mut snap = WorkspaceSyncSnapshot::default();
        snap.host_info.server_id = "srv_host_b".into();
        st.apply_snapshot(snap);

        assert!(st.git_statuses.is_empty());
        assert!(st.staged_attachments.is_empty());
        assert!(st.viewing_project_id.is_none());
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

        // Corrupted generic `tool` kind self-heals from title/tool_name and never overwrites specific tool_kind
        let corrupted_read = BotProcessStep {
            uid: Some("rd_legacy".into()),
            title: "调用工具 · Read".into(),
            tool_kind: "tool".into(),
            status: "completed".into(),
            ..Default::default()
        };
        assert_eq!(effective_tool_kind(&corrupted_read), "read");
        assert_eq!(clean_shell_command_preview("Bash"), "");
        assert_eq!(
            clean_shell_command_preview("Bash timeout 20 ssh macbook-pro"),
            "timeout 20 ssh macbook-pro"
        );
        assert_eq!(
            clean_shell_command_preview("bash qa/scripts/run_qa_suite.sh"),
            "bash qa/scripts/run_qa_suite.sh"
        );

        // Serde backward compatibility: legacy step JSON without new fields
        let legacy_json = r#"{"uid":"s1","title":"执行命令","command":"ls","durationLabel":"0.2s","outputLog":"ok","isWarning":false}"#;
        let parsed: BotProcessStep = serde_json::from_str(legacy_json).expect("legacy step");
        assert_eq!(parsed.status, "");
        assert_eq!(parsed.after_text_offset, None);
        assert!(parsed.args_summary.is_empty());

        let summary = summarize_tool_group(&[legacy, done_mcp], false);
        assert!(summary.contains("Flow"));

        let heredoc = "python3 << 'EOF'\nimport os\nfor i in range(30):\n    print(i)\nEOF";
        let heredoc_step = BotProcessStep {
            uid: Some("hd_lin".into()),
            title: heredoc.into(),
            command: heredoc.into(),
            status: "running".into(),
            tool_kind: "shell".into(),
            ..Default::default()
        };
        let resolved_title = step_action_title(&heredoc_step);
        assert_eq!(resolved_title, "python3 << 'EOF'");
        assert!(!resolved_title.contains('\n'));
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
            resolve_bottom_streaming_hint(true, "", "思考中", &[running_web.clone()], false),
            None
        );

        // Quiet-Luxury streaming trace: concise wait, always collapsed by default until user clicks, no redundant footers
        let (wait_title, wait_meta) = summarize_unified_trace("", &[], true);
        assert_eq!(wait_title, "思考中");
        assert_eq!(wait_meta, "");
        assert!(!resolve_effective_process_expanded(true, "", "", &[], false, false));
        assert!(!resolve_effective_process_expanded(true, "", "正在推理", &[], false, false));
        assert!(!resolve_effective_process_expanded(true, "", "正在推理", &[running_web.clone()], false, false));
        assert!(!resolve_effective_process_expanded(true, "正文输出", "正在推理", &[], false, false));
        assert!(resolve_effective_process_expanded(true, "", "正在推理", &[running_web], true, false));
        assert!(resolve_effective_process_expanded(true, "正文输出", "正在推理", &[], true, false));
        assert!(!resolve_effective_process_expanded(true, "", "正在推理", &[], false, true));
        assert_eq!(resolve_bottom_streaming_hint(true, "", "", &[], false), None);
        assert_eq!(resolve_bottom_streaming_hint(true, "正文输出", "思路", &[], false), None);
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
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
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

    #[test]
    fn notification_attribution_legacy_decode_and_scope_checks() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        // Enriched notify JSON decode
        let full: NotifyEvent = serde_json::from_str(
            r##"{
                "kind": "task_complete",
                "title": "研发作战室 · 小狐狸",
                "body": "小狐狸: 压测已完成",
                "targetId": "bconv_grp",
                "targetType": "bot",
                "senderId": "bot_fox",
                "senderName": "小狐狸",
                "senderAvatarStyle": "KITSUNE_FOX",
                "senderAvatarColor": "#EA580C",
                "conversationName": "研发作战室",
                "topicId": "topic_perf",
                "bubbleId": "bb_1",
                "isGroup": true
            }"##,
        )
        .unwrap();
        assert_eq!(full.target_type, "bot");
        assert_eq!(full.sender_id, "bot_fox");
        assert_eq!(full.sender_avatar_style, "KITSUNE_FOX");
        assert_eq!(full.topic_id, "topic_perf");
        assert!(full.is_group);
        assert!(full.is_navigable());

        // Legacy 4-field JSON decode still works cleanly
        let legacy: NotifyEvent = serde_json::from_str(
            r#"{"kind":"task_complete","title":"幕僚长 已回复","body":"你好","targetId":"bconv_1"}"#,
        )
        .unwrap();
        assert_eq!(legacy.target_id, "bconv_1");
        assert!(legacy.target_type.is_empty());
        assert!(!legacy.is_group);

        // Redundant speaker prefix stripped cleanly
        assert_eq!(
            AppState::strip_redundant_sender_prefix("小狐狸: 压测已完成", "小狐狸"),
            "压测已完成"
        );
        assert_eq!(
            AppState::strip_redundant_sender_prefix("小狐狸：压测已完成", "小狐狸"),
            "压测已完成"
        );

        // Distinct per-sender/scope notification IDs
        let ids = [
            AppState::build_notify_id("bot", "bconv_a", "", ""),
            AppState::build_notify_id("bot", "bconv_b", "", ""),
            AppState::build_notify_id("bot", "bconv_a", "", "side_1"),
            AppState::build_notify_id("bot", "bconv_grp", "topic_1", ""),
            AppState::build_notify_id("bot", "bconv_grp", "topic_2", ""),
            AppState::build_notify_id("session", "sess_1", "", ""),
            AppState::build_notify_id("device", "dev_1", "", ""),
        ];
        let unique: HashSet<&str> = ids.iter().map(|s| s.as_str()).collect();
        assert_eq!(unique.len(), ids.len());

        // Scope-aware active view detection for DM side-chat, Group topic, and Chat session
        let mut st = AppState::new(true);
        st.sessions.push(ChatSession {
            id: "sess_1".into(),
            title: "会话一".into(),
            ..Default::default()
        });
        st.bot_conversations.push(BotConversation {
            id: "bconv_fox".into(),
            bot_id: "bot_fox".into(),
            kind: "DIRECT".into(),
            active_side_chat_id: Some("side_gpu".into()),
            ..Default::default()
        });
        st.bot_conversations.push(BotConversation {
            id: "bconv_grp".into(),
            kind: "GROUP".into(),
            active_topic_id: Some("topic_a".into()),
            ..Default::default()
        });

        assert_eq!(st.infer_notify_target_type(&legacy), "bot");
        assert_eq!(
            st.infer_notify_target_type(&NotifyEvent {
                kind: "approval_required".into(),
                target_id: "sess_1".into(),
                ..Default::default()
            }),
            "session"
        );
        assert_eq!(
            st.infer_notify_target_type(&NotifyEvent {
                kind: "deviceApprovalRequired".into(),
                ..Default::default()
            }),
            "device"
        );

        st.active_dock = ActiveDock::Chat;
        st.chat_sub_page = ChatSubPage::Chat;
        st.active_session_id = "sess_1".into();
        assert!(st.is_session_actively_viewed("sess_1"));
        assert!(!st.is_session_actively_viewed("sess_2"));

        st.active_dock = ActiveDock::Bot;
        st.bot_view_mode = BotViewMode::Chat;
        st.active_bot_conv_id = Some("bconv_fox".into());
        assert!(st.is_bot_conv_scope_actively_viewed("bconv_fox", "", "side_gpu"));
        assert!(!st.is_bot_conv_scope_actively_viewed("bconv_fox", "", ""));

        st.active_bot_conv_id = Some("bconv_grp".into());
        assert!(st.is_bot_conv_scope_actively_viewed("bconv_grp", "topic_a", ""));
        assert!(!st.is_bot_conv_scope_actively_viewed("bconv_grp", "topic_b", ""));
    }

    #[test]
    fn refresh_scroll_policy_lands_at_bottom_on_entry_scope_switch_and_cold_load() {
        // Switching session / bot / topic / side-chat must scroll to bottom even if user was scrolled up before
        assert!(should_scroll_to_bottom_on_refresh(
            false, true, false, 30, 12, false, true
        ));
        // Returning from BotProfile / CreateBot / CreateGroup back to BotChat must scroll to bottom
        assert!(should_scroll_to_bottom_on_refresh(
            false, false, true, 12, 12, false, true
        ));
        // Cold start / snapshot arrival (0 -> N messages in same scope) must scroll to bottom
        assert!(should_scroll_to_bottom_on_refresh(
            false, false, false, 0, 15, false, false
        ));
        // Explicit force_scroll (e.g. re-clicking session/bot or sending) scrolls to bottom
        assert!(should_scroll_to_bottom_on_refresh(
            true, false, false, 15, 15, false, true
        ));
        // Background update while user intentionally scrolled up preserves reading position
        assert!(!should_scroll_to_bottom_on_refresh(
            false, false, false, 15, 16, false, true
        ));
        // Already near bottom and not scrolled up -> keep following bottom
        assert!(should_scroll_to_bottom_on_refresh(
            false, false, false, 15, 16, true, false
        ));
        // Empty conversation does not trigger bottom scroll
        assert!(!should_scroll_to_bottom_on_refresh(
            true, true, true, 0, 0, true, false
        ));
    }

    #[test]
    fn anchored_stream_follow_stops_at_turn_top_across_chat_and_bot() {
        // 1. Anchored follow delta math (1:1 Android / iOS / macOS)
        assert_eq!(compute_anchored_stream_follow_delta(640.0, Some(18.0), 18.0), 0.0);
        assert_eq!(compute_anchored_stream_follow_delta(640.0, Some(-150.0), 18.0), 0.0);
        assert_eq!(compute_anchored_stream_follow_delta(500.0, Some(218.0), 18.0), 200.0);
        assert_eq!(compute_anchored_stream_follow_delta(64.0, Some(500.0), 18.0), 64.0);
        assert_eq!(compute_anchored_stream_follow_delta(400.0, None, 18.0), 0.0);
        assert_eq!(compute_anchored_stream_follow_delta(0.0, Some(500.0), 18.0), 0.0);

        // 2. Chat & Bot turn anchor selection (45% viewport cap on user prompt height)
        let chat_rows = [(true, false), (false, false), (true, false), (false, false)];
        assert_eq!(
            select_turn_anchor_index(&chat_rows, 700.0, |i| Some(if i == 2 { 64.0 } else { 900.0 }), false),
            Some(2)
        );
        assert_eq!(
            select_turn_anchor_index(&chat_rows, 700.0, |i| Some(if i == 2 { 420.0 } else { 900.0 }), false),
            Some(3)
        );

        let bot_group_rows = [
            (true, false),
            (false, false),
            (false, true), // context reset divider
            (true, false),
            (false, false),
            (false, false),
        ];
        assert_eq!(
            select_turn_anchor_index(&bot_group_rows, 700.0, |i| Some(if i == 3 { 56.0 } else { 500.0 }), true),
            Some(3)
        );
        assert_eq!(
            select_turn_anchor_index(&bot_group_rows, 700.0, |i| Some(if i == 3 { 480.0 } else { 500.0 }), true),
            Some(4)
        );

        // 3. Incremental full-pin vs anchored-follow decision rules
        assert!(should_full_pin_to_bottom_on_incremental(false, 0, 10, false, false, false));
        assert!(should_full_pin_to_bottom_on_incremental(false, 10, 11, true, false, true));
        assert!(should_full_pin_to_bottom_on_incremental(false, 11, 12, false, true, false));
        assert!(!should_full_pin_to_bottom_on_incremental(false, 12, 12, false, false, false));
        assert!(!should_full_pin_to_bottom_on_incremental(false, 12, 13, false, false, false));
    }

    #[test]
    fn provider_subscription_usage_stats_serde_and_formatters() {
        let raw = r#"{
            "provider": "DeepSeek",
            "cliLabel": "DeepSeek API 直连",
            "planLabel": "API",
            "windowRemainingPercent": 100,
            "windowResetLabel": "按需计量",
            "isEnabled": true,
            "installed": true,
            "authenticated": true,
            "hasQuotaWindow": false,
            "hasApiKey": true,
            "authMode": "API Key",
            "cliDisplayName": "",
            "latestVersion": "",
            "updateStatus": "",
            "balanceLabel": "¥12.40",
            "usageStats": {
                "today": {"tokens": 1200, "costUsd": 0.01},
                "week": {"tokens": 450000, "costUsd": 0.42},
                "month": {"tokens": 12840000, "costUsd": 3.26},
                "total": {"tokens": 20000000, "costUsd": 5.50}
            }
        }"#;
        let sub: ProviderSubscription = serde_json::from_str(raw).expect("decode subscription");
        assert_eq!(sub.auth_mode.as_deref(), Some("API Key"));
        assert_eq!(sub.balance_label.as_deref(), Some("¥12.40"));
        let stats = sub.usage_stats.expect("usageStats present");
        assert_eq!(stats.metrics(UsageStatsPeriod::Month).tokens, 12_840_000);
        assert_eq!(compact_tokens_label(2_360_000), "2.36M");
        assert_eq!(compact_cost_usd_label(3.26), "$3.26");
        assert_eq!(compact_cost_usd_label(0.0), "$0.00");
    }

    #[test]
    fn group_bot_conversation_strips_session_model_overrides_while_direct_keeps_them() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);
        let mut group_conv = BotConversation {
            id: "bconv_grp_1".into(),
            bot_id: "bot_a".into(),
            title: "核心协作群".into(),
            kind: "GROUP".into(),
            member_bot_ids: vec!["bot_a".into(), "bot_b".into()],
            session_provider_override: Some("Antigravity".into()),
            session_model_override: Some("Gemini 4 Hydrogen".into()),
            session_effort_override: Some("HIGH".into()),
            session_permission_override: Some("FULL_ACCESS".into()),
            session_fast_mode_override: Some(true),
            ..Default::default()
        };
        let wire_group = group_conv.without_drafts();
        assert!(wire_group.session_provider_override.is_none());
        assert!(wire_group.session_model_override.is_none());
        assert!(wire_group.session_effort_override.is_none());
        assert!(wire_group.session_permission_override.is_none());
        assert!(wire_group.session_fast_mode_override.is_none());

        st.reconcile_incoming_bot_conv(&mut group_conv);
        assert!(group_conv.session_provider_override.is_none());
        assert!(group_conv.session_model_override.is_none());
        assert!(group_conv.session_effort_override.is_none());
        assert!(group_conv.session_permission_override.is_none());
        assert!(group_conv.session_fast_mode_override.is_none());

        let mut direct_conv = BotConversation {
            id: "bconv_dir_1".into(),
            bot_id: "bot_a".into(),
            title: "首席注册官".into(),
            kind: "DIRECT".into(),
            session_provider_override: Some("ChatGPT".into()),
            session_model_override: Some("GPT-6.2-Sol".into()),
            ..Default::default()
        };
        let wire_direct = direct_conv.without_drafts();
        assert_eq!(wire_direct.session_provider_override.as_deref(), Some("ChatGPT"));
        assert_eq!(wire_direct.session_model_override.as_deref(), Some("GPT-6.2-Sol"));
        st.reconcile_incoming_bot_conv(&mut direct_conv);
        assert_eq!(direct_conv.session_model_override.as_deref(), Some("GPT-6.2-Sol"));
    }

    #[test]
    fn dirty_flags_filter_quota_and_background_deltas_from_active_chat() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);
        st.active_dock = ActiveDock::Chat;
        st.chat_sub_page = ChatSubPage::Chat;
        st.active_session_id = "sess_active".into();
        st.active_bot_conv_id = Some("bconv_active".into());
        st.sessions = vec![
            ChatSession {
                id: "sess_active".into(),
                title: "Active".into(),
                messages: vec![ChatMessage {
                    id: "msg_1".into(),
                    text: "hello".into(),
                    ..Default::default()
                }],
                ..Default::default()
            },
            ChatSession {
                id: "sess_bg".into(),
                title: "Background".into(),
                updated_at: t("进行中", "Running").into(),
                messages: vec![ChatMessage {
                    id: "msg_bg".into(),
                    text: "working".into(),
                    ..Default::default()
                }],
                ..Default::default()
            },
        ];
        st.bot_conversations = vec![
            BotConversation {
                id: "bconv_active".into(),
                title: "Active Bot".into(),
                messages: vec![BotChatBubble {
                    id: "bb_1".into(),
                    ..Default::default()
                }],
                ..Default::default()
            },
            BotConversation {
                id: "bconv_bg".into(),
                title: "BG Bot".into(),
                messages: vec![BotChatBubble {
                    id: "bb_bg".into(),
                    ..Default::default()
                }],
                ..Default::default()
            },
        ];

        // 1. Quota delta must ONLY dirty QUOTA | RAIL | SETTINGS (never ACTIVE_CHAT_LIST or SIDEBAR!)
        let q_out = st.apply_delta(DeltaPatch {
            rev: 10,
            kind: "quota".into(),
            quota: Some(QuotaSnapshot {
                remaining_percent: 82,
                ..Default::default()
            }),
            ..Default::default()
        });
        assert!(q_out.dirty.contains(DirtyFlags::QUOTA));
        assert!(q_out.dirty.contains(DirtyFlags::RAIL));
        assert!(!q_out.dirty.intersects(DirtyFlags::ACTIVE_CHAT_LIST));
        assert!(!q_out.dirty.intersects(DirtyFlags::SIDEBAR));
        assert!(!q_out.dirty.intersects(DirtyFlags::COMPOSER));

        // 2. Provider subscriptions delta must NEVER dirty active chat or sidebar
        let sub_out = st.apply_delta(DeltaPatch {
            rev: 11,
            kind: "providerSubscriptions".into(),
            provider_subscriptions: Some(vec![ProviderSubscription {
                provider: "Claude".into(),
                ..Default::default()
            }]),
            ..Default::default()
        });
        assert!(sub_out.dirty.contains(DirtyFlags::QUOTA));
        assert!(!sub_out.dirty.intersects(DirtyFlags::ACTIVE_CHAT_LIST));
        assert!(!sub_out.dirty.intersects(DirtyFlags::SIDEBAR));

        // 3. Background session streaming chunk must NOT dirty active chat or sidebar
        let bg_chunk = st.apply_delta(DeltaPatch {
            rev: 12,
            kind: "messageChunk".into(),
            session_id: Some("sess_bg".into()),
            message_id: Some("msg_bg".into()),
            text_append: Some(" more".into()),
            ..Default::default()
        });
        assert!(!bg_chunk.dirty.intersects(DirtyFlags::ACTIVE_CHAT_LIST));
        assert!(!bg_chunk.dirty.intersects(DirtyFlags::ACTIVE_CHAT_STREAM));
        assert!(bg_chunk.chat_stream.is_none());

        // 4. Background session structural update updates sidebar, NEVER active chat list
        let bg_sess = st.apply_delta(DeltaPatch {
            rev: 13,
            kind: "session".into(),
            session: Some(ChatSession {
                id: "sess_bg".into(),
                title: "Background Renamed".into(),
                ..Default::default()
            }),
            ..Default::default()
        });
        assert!(bg_sess.dirty.contains(DirtyFlags::SIDEBAR));
        assert!(!bg_sess.dirty.intersects(DirtyFlags::ACTIVE_CHAT_LIST));
        assert!(!bg_sess.dirty.intersects(DirtyFlags::COMPOSER));

        // 5. Background bot chunk must produce ZERO dirty flags
        let bg_bot = st.apply_delta(DeltaPatch {
            rev: 14,
            kind: "botBubbleChunk".into(),
            bot_conv_id: Some("bconv_bg".into()),
            bubble_id: Some("bb_bg".into()),
            text_append: Some("ping".into()),
            ..Default::default()
        });
        assert!(bg_bot.dirty.is_empty());
        assert!(bg_bot.bot_stream.is_none());

        // 6. Active session chunk MUST set ACTIVE_CHAT_STREAM and NOT ACTIVE_CHAT_LIST
        let act_chunk = st.apply_delta(DeltaPatch {
            rev: 15,
            kind: "messageChunk".into(),
            session_id: Some("sess_active".into()),
            message_id: Some("msg_1".into()),
            text_append: Some(" world".into()),
            ..Default::default()
        });
        assert!(act_chunk.dirty.contains(DirtyFlags::ACTIVE_CHAT_STREAM));
        assert!(!act_chunk.dirty.intersects(DirtyFlags::ACTIVE_CHAT_LIST));
        assert_eq!(
            act_chunk.chat_stream,
            Some(("sess_active".into(), "msg_1".into()))
        );
    }

    #[test]
    fn replace_wins_over_append_in_chat_and_bot_streams() {
        let mut st = AppState::new(false);
        st.sessions = vec![ChatSession {
            id: "s".into(),
            messages: vec![ChatMessage { id: "m".into(), ..Default::default() }],
            ..Default::default()
        }];
        st.bot_conversations = vec![BotConversation {
            id: "c".into(),
            messages: vec![BotChatBubble { id: "b".into(), ..Default::default() }],
            ..Default::default()
        }];
        for kind in ["messageChunk", "thinkingChunk", "botBubbleChunk", "botThinkingChunk"] {
            for replacement in [Some("new".into()), None] {
                st.apply_delta(DeltaPatch {
                    kind: kind.into(),
                    session_id: Some("s".into()),
                    message_id: Some("m".into()),
                    bot_conv_id: Some("c".into()),
                    bubble_id: Some("b".into()),
                    text_append: Some(" +".into()),
                    text_replace: replacement,
                    ..Default::default()
                });
            }
        }
        let msg = &st.sessions[0].messages[0];
        let bot = &st.bot_conversations[0].messages[0];
        for text in [&msg.text, &msg.thinking_text, &bot.text, &bot.thinking_text] {
            assert_eq!(text, "new +");
        }
    }

    #[test]
    fn bot_chunks_route_to_main_thread_while_viewing_side_chat_and_fallback_scans_scopes() {
        let mut st = AppState::new(false);
        st.bot_conversations = vec![BotConversation {
            id: "c_scope".into(),
            kind: "DIRECT".into(),
            active_side_chat_id: Some("sc_1".into()),
            messages: vec![BotChatBubble {
                id: "main_b".into(),
                text: "hi".into(),
                ..Default::default()
            }],
            side_chats: vec![BotSideChat {
                id: "sc_1".into(),
                title: "Side".into(),
                messages: vec![BotChatBubble {
                    id: "side_b".into(),
                    text: "side".into(),
                    ..Default::default()
                }],
                ..Default::default()
            }],
            ..Default::default()
        }];
        st.apply_delta(DeltaPatch {
            kind: "botBubbleChunk".into(),
            bot_conv_id: Some("c_scope".into()),
            bubble_id: Some("main_b".into()),
            text_append: Some(" there".into()),
            ..Default::default()
        });
        st.apply_delta(DeltaPatch {
            kind: "botBubbleChunk".into(),
            bot_conv_id: Some("c_scope".into()),
            bubble_id: Some("side_b".into()),
            text_append: Some(" ok".into()),
            ..Default::default()
        });
        assert_eq!(st.bot_conversations[0].messages[0].text, "hi there");
        assert_eq!(st.bot_conversations[0].side_chats[0].messages[0].text, "side ok");
    }

    #[test]
    fn session_token_cache_matches_exact_count_and_invalidates_on_delta() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut st = AppState::new(false);
        st.sessions.push(ChatSession {
            id: "sess_tok".into(),
            model_name: "Gemini 3 Pro".into(),
            messages: vec![ChatMessage {
                id: "m1".into(),
                text: "hello world ".repeat(100),
                ..Default::default()
            }],
            ..Default::default()
        });
        let (t1, w1, _) = st.context_usage_fraction(&st.sessions[0]);
        let (t2, w2, _) = st.context_usage_fraction(&st.sessions[0]);
        assert_eq!((t1, w1), (t2, w2));
        assert!(t1 > 0);

        st.apply_delta(DeltaPatch {
            rev: 2,
            kind: "messageChunk".into(),
            session_id: Some("sess_tok".into()),
            message_id: Some("m1".into()),
            text_append: Some("extra tokens ".repeat(200)),
            ..Default::default()
        });
        let (t3, _, _) = st.context_usage_fraction(&st.sessions[0]);
        assert!(t3 > t1, "Token cache must invalidate after delta chunk");
    }

    #[test]
    fn background_private_file_writer_preserves_0600_and_flushes_cleanly() {
        let dir = std::env::temp_dir().join(format!(
            "milo_priv_writer_test_{}",
            uuid::Uuid::new_v4().simple()
        ));
        let path = dir.join("prefs.json");

        // Enqueue multiple rapid writes to verify coalescing + clean flush
        write_private_file_atomic(&path, "{\"v\":1}");
        write_private_file_atomic(&path, "{\"v\":2}");
        flush_private_file_writes();

        let content = fs::read_to_string(&path).expect("flushed private file must exist");
        assert_eq!(content, "{\"v\":2}");

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let file_mode = fs::metadata(&path).unwrap().permissions().mode() & 0o777;
            assert_eq!(file_mode, 0o600, "Private file permissions must stay 0600");
            let dir_mode = fs::metadata(&dir).unwrap().permissions().mode() & 0o777;
            assert_eq!(dir_mode, 0o700, "Private parent dir permissions must stay 0700");
        }

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn configured_providers_for_selector_filters_unconfigured_and_respects_enabled() {
        let mut st = AppState::new(false);
        st.provider_subscriptions = vec![
            ProviderSubscription {
                provider: "Claude".into(),
                is_enabled: true,
                authenticated: false,
                ..Default::default()
            },
            ProviderSubscription {
                provider: "ChatGPT".into(),
                is_enabled: true,
                authenticated: false,
                ..Default::default()
            },
        ];
        // Unconfigured cold state falls back to default providers
        assert_eq!(
            st.configured_providers_for_selector(None),
            vec!["Claude", "ChatGPT", "Antigravity", "DeepSeek"]
        );

        // Once specific providers are configured/authenticated, only those appear
        st.provider_subscriptions[1].authenticated = true;
        st.provider_configs.insert(
            "Antigravity".into(),
            ProviderUserConfig {
                provider: "Antigravity".into(),
                has_api_key: true,
                enabled: true,
                ..Default::default()
            },
        );
        assert_eq!(
            st.configured_providers_for_selector(None),
            vec!["ChatGPT", "Antigravity"]
        );
    }

    #[test]
    fn model_list_target_height_and_critically_damped_spring_converge_without_overshoot() {
        assert_eq!(compute_model_list_target_height(0, 274), 54);
        assert_eq!(compute_model_list_target_height(1, 274), 54);
        assert_eq!(compute_model_list_target_height(4, 274), 219);
        assert_eq!(compute_model_list_target_height(5, 274), 274);
        assert_eq!(compute_model_list_target_height(12, 274), 274);

        for (start, target) in [(54.0_f64, 274.0_f64), (274.0_f64, 54.0_f64)] {
            let mut pos = start;
            let mut vel = 0.0;
            let mut settled = false;
            let growing = target > start;
            for _ in 0..120 {
                let (np, nv, done) =
                    step_model_popover_height_spring(pos, vel, target, 1.0 / 120.0);
                if growing {
                    assert!(np <= target + 0.5, "Must not overshoot when growing: {np}");
                } else {
                    assert!(np >= target - 0.5, "Must not undershoot when shrinking: {np}");
                }
                pos = np;
                vel = nv;
                if done {
                    settled = true;
                    break;
                }
            }
            assert!(settled, "Height spring must settle cleanly");
            assert!((pos - target).abs() < 0.01);
        }
    }

    #[test]
    fn settings_multi_level_android_parity_and_legacy_prefs_compat() {
        let _guard = i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        i18n::set_english(false);

        // Legacy DesktopPrefs JSON without newly added fields deserializes cleanly with defaults.
        let legacy_json = r#"{"app_language":"ZH_CN","theme_mode":"SYSTEM"}"#;
        let prefs: DesktopPrefs = serde_json::from_str(legacy_json).expect("legacy prefs decode");
        assert!(prefs.code_word_wrap);
        assert!(prefs.keep_background_stream_alive);
        assert!(prefs.haptics_enabled);
        assert_eq!(prefs.haptic_connect_style, HapticConnectStyle::MAGNETIC);
        assert_eq!(prefs.mini_program_scheme, MiniProgramScheme::DUAL_ACTIVE);
        assert!(!prefs.show_other_devices);

        // Android-verbatim WorktreeLocationMode, HapticConnectStyle, MiniProgramScheme, and REVIEW_FIXES.md hints.
        assert_eq!(WorktreeLocationMode::from_wire("SIBLING_DIR"), WorktreeLocationMode::SIBLING_DIR);
        assert_eq!(WorktreeLocationMode::from_wire("REPO_HIDDEN"), WorktreeLocationMode::REPO_HIDDEN);
        assert_eq!(WorktreeLocationMode::from_wire("unknown"), WorktreeLocationMode::CENTRAL_CACHE);
        assert_eq!(WorktreeLocationMode::CENTRAL_CACHE.label(), "独立缓存目录");
        assert_eq!(WorktreeLocationMode::SIBLING_DIR.label(), "项目同级目录");
        assert_eq!(WorktreeLocationMode::REPO_HIDDEN.label(), "仓库内子目录");
        assert_eq!(build_default_project_path("~/Workspace/", "Milo/Core"), "~/Workspace/Milo-Core");
        assert_eq!(HapticConnectStyle::MAGNETIC.label(), "磁吸");
        assert_eq!(HapticConnectStyle::WARM_PULSE.label(), "温润");
        assert_eq!(HapticConnectStyle::CHARGE_LOCK.label(), "蓄力");
        assert_eq!(MiniProgramScheme::SCHEME_1_BOT_PULL.label(), "Bot 下拉");
        assert_eq!(permission_label("AUTO_EDIT").1, "仅读改文件，不执行命令");
        assert_eq!(effort_label("NONE"), "无思考");
        assert_eq!(effort_hint("HIGH"), "深度多步思考，适合复杂工程分析与调试");
    }

    #[test]
    fn preserve_bot_conv_drafts_keeps_live_replying_bubble_created_at_ms() {
        let mut prev = BotConversation::default();
        prev.id = "bconv_1".to_string();
        prev.messages.push(BotChatBubble {
            id: "bb_live".to_string(),
            is_from_user: false,
            delivery_status: "REPLYING".to_string(),
            created_at_ms: 1_796_021_100_000,
            ..Default::default()
        });

        let mut incoming = BotConversation::default();
        incoming.id = "bconv_1".to_string();
        incoming.messages.push(BotChatBubble {
            id: "bb_live".to_string(),
            is_from_user: false,
            delivery_status: "REPLYING".to_string(),
            created_at_ms: 1_796_021_195_000,
            ..Default::default()
        });

        preserve_bot_conv_drafts(&mut incoming, Some(&prev));
        assert_eq!(incoming.messages[0].created_at_ms, 1_796_021_100_000);
    }

    #[test]
    fn conversation_display_name_normalizes_legacy_chief_title() {
        let mut st = AppState::new(false);
        st.bots.push(BotContact {
            id: "bot_chief".into(),
            name: "幕僚长".into(),
            role_kind: "DISPATCHER".into(),
            ..Default::default()
        });

        let chief_conv = BotConversation {
            id: "bconv_chief_main".into(),
            bot_id: "bot_chief".into(),
            title: "幕僚长总控".into(),
            kind: "DISPATCHER".into(),
            has_custom_title: false,
            ..Default::default()
        };
        assert_eq!(st.conversation_display_name(&chief_conv), "幕僚长");

        let orphaned_legacy = BotConversation {
            id: "bconv_orphan_chief".into(),
            bot_id: "bot_missing".into(),
            title: "幕僚长 · 总控".into(),
            kind: "DISPATCHER".into(),
            has_custom_title: false,
            ..Default::default()
        };
        assert_eq!(st.conversation_display_name(&orphaned_legacy), "幕僚长");

        let custom_conv = BotConversation {
            id: "bconv_custom".into(),
            bot_id: "bot_chief".into(),
            title: "自定义总控台".into(),
            kind: "DISPATCHER".into(),
            has_custom_title: true,
            ..Default::default()
        };
        assert_eq!(st.conversation_display_name(&custom_conv), "自定义总控台");

        let group_conv = BotConversation {
            id: "bconv_group".into(),
            bot_id: "bot_chief".into(),
            title: "架构评审群".into(),
            kind: "GROUP".into(),
            has_custom_title: true,
            ..Default::default()
        };
        assert_eq!(st.conversation_display_name(&group_conv), "架构评审群");
    }

    #[test]
    fn connection_failure_notice_is_silent_when_connected_and_fires_once_when_offline() {
        let mut st = AppState::new(false);
        st.connected = true;
        assert_eq!(st.take_connection_failure_toast(true), None);

        // Disconnected local daemon emits once, then latches
        st.connected = false;
        let first = st.take_connection_failure_toast(true);
        assert!(first.is_some());
        assert_eq!(st.take_connection_failure_toast(true), None);

        // Reconnect resets latch silently; remote failure includes host name
        st.connected = true;
        st.reset_connection_failure_notice();
        assert_eq!(st.take_connection_failure_toast(false), None);

        st.connected = false;
        st.prefs.remote_host_name = Some("Studio Mac".into());
        let remote_msg = st.take_connection_failure_toast(false).unwrap();
        assert!(
            remote_msg.contains("Studio Mac"),
            "remote failure toast should include host name: {remote_msg}"
        );
        assert_eq!(st.take_connection_failure_toast(false), None);
    }

    #[test]
    fn chat_send_to_top_stage_math_shrinks_and_respects_long_prompts() {
        let viewport = 800.0;
        let user_h = 68.0;
        assert!((compute_send_stage_spacer_height(viewport, user_h, user_h) - 732.0).abs() < 0.5);
        assert!((compute_send_stage_spacer_height(viewport, 420.0, user_h) - 380.0).abs() < 0.5);
        assert!((compute_send_stage_spacer_height(viewport, 950.0, user_h) - 0.0).abs() < 0.5);
        assert!((compute_send_stage_target_y(1640.0, user_h, 24.0, viewport) - 1616.0).abs() < 0.5);

        // Ultra-long prompt (> 72% viewport) keeps 96px context peek visible at top
        let tall_user = 720.0;
        assert!(
            (compute_send_stage_target_y(1640.0, tall_user, 24.0, viewport) - (1640.0 + 720.0 - 96.0 - 24.0)).abs()
                < 0.5
        );
        assert!(
            (compute_send_stage_spacer_height(viewport, tall_user + 100.0, tall_user) - (viewport - 96.0 - 100.0)).abs()
                < 0.5
        );
    }

    #[test]
    fn bot_latest_bubble_id_includes_unresolved_cards_on_replied_bubbles() {
        let conv = BotConversation {
            id: "bconv_card_key".into(),
            bot_id: "bot_1".into(),
            kind: "DIRECT".into(),
            messages: vec![BotChatBubble {
                id: "b1".into(),
                is_from_user: false,
                text: "请接管浏览器".into(),
                delivery_status: "REPLIED".into(),
                created_at_ms: 2_000,
                takeover_card: Some(BotTakeoverCard {
                    id: "tk_1".into(),
                    is_resolved: false,
                    ..Default::default()
                }),
                ..Default::default()
            }],
            ..Default::default()
        };
        assert_eq!(latest_bot_conv_bubble_id(&conv), "b1:takeover:tk_1");

        let mut resolved = conv.clone();
        resolved.messages[0].takeover_card.as_mut().unwrap().is_resolved = true;
        assert_eq!(latest_bot_conv_bubble_id(&resolved), "b1");
    }

    #[test]
    fn bot_unread_pending_mark_read_and_window_focus_or_profile_return() {
        let mut st = AppState::new(false);
        st.active_dock = ActiveDock::Bot;
        st.bot_view_mode = BotViewMode::Chat;
        st.active_bot_conv_id = Some("bconv_1".into());
        st.is_window_active = true;

        // 1. Foreground reply clears unread immediately & keeps pending_mark_read = true until server confirms 0.
        let mut fg_reply = BotConversation {
            id: "bconv_1".into(),
            bot_id: "bot_1".into(),
            kind: "DIRECT".into(),
            unread_count: 1,
            read_seq: 10,
            last_read_bubble_id: String::new(),
            messages: vec![BotChatBubble {
                id: "bb_1".into(),
                is_from_user: false,
                text: "已回复".into(),
                delivery_status: "REPLIED".into(),
                created_at_ms: 1_000,
                ..Default::default()
            }],
            ..Default::default()
        };
        st.reconcile_incoming_bot_conv(&mut fg_reply);
        assert_eq!(fg_reply.unread_count, 0);
        assert_eq!(fg_reply.last_read_bubble_id, "bb_1");
        let wm_key = st.watermark_storage_key("bconv_1");
        assert!(st.bot_read_watermarks[&wm_key].pending_mark_read);
        assert!(st.pending_bot_mark_reads.contains_key("bconv_1"));
        st.bot_conversations = vec![fg_reply.clone()];

        // User switches away before daemon ACK arrives; in-flight stale delta with bumped read_seq must NOT resurrect unread.
        st.active_dock = ActiveDock::Chat;
        let mut stale_in_flight = fg_reply.clone();
        stale_in_flight.unread_count = 1;
        stale_in_flight.read_seq = 11;
        stale_in_flight.last_read_bubble_id.clear();
        st.reconcile_incoming_bot_conv(&mut stale_in_flight);
        assert_eq!(stale_in_flight.unread_count, 0);
        assert!(st.bot_read_watermarks[&wm_key].pending_mark_read);

        // Daemon confirms unread_count == 0 -> pending_mark_read clears to false.
        let mut ack = stale_in_flight.clone();
        ack.unread_count = 0;
        ack.read_seq = 12;
        ack.last_read_bubble_id = "bb_1".into();
        st.reconcile_incoming_bot_conv(&mut ack);
        assert_eq!(ack.unread_count, 0);
        assert!(!st.bot_read_watermarks[&wm_key].pending_mark_read);
        assert_eq!(st.bot_read_watermarks[&wm_key].read_seq, 12);

        // Subsequent remote manual mark-unread (read_seq = 13, empty last_read_bubble_id) IS honored.
        let mut remote_manual = ack.clone();
        remote_manual.unread_count = 1;
        remote_manual.read_seq = 13;
        remote_manual.last_read_bubble_id.clear();
        st.reconcile_incoming_bot_conv(&mut remote_manual);
        assert_eq!(remote_manual.unread_count, 1);

        // 2. Window-inactive reply counts as unread, then regaining focus clears unread.
        st.active_dock = ActiveDock::Bot;
        st.bot_view_mode = BotViewMode::Chat;
        st.active_bot_conv_id = Some("bconv_1".into());
        st.is_window_active = false;
        let mut bg_reply = remote_manual.clone();
        bg_reply.unread_count = 1;
        bg_reply.read_seq = 14;
        bg_reply.messages.push(BotChatBubble {
            id: "bb_2".into(),
            is_from_user: false,
            text: "窗口后台回复".into(),
            delivery_status: "REPLIED".into(),
            created_at_ms: 2_000,
            ..Default::default()
        });
        st.reconcile_incoming_bot_conv(&mut bg_reply);
        assert_eq!(bg_reply.unread_count, 1);
        st.bot_conversations = vec![bg_reply.clone()];

        st.is_window_active = true;
        st.pending_bot_mark_reads.clear();
        let (changed, _, _) = st.mark_active_visible_targets_read();
        assert!(changed);
        assert_eq!(st.bot_conversations[0].unread_count, 0);
        assert!(st.pending_bot_mark_reads.contains_key("bconv_1"));

        // 3. Profile-mode reply counts as unread, then returning to BotViewMode::Chat clears unread.
        st.bot_view_mode = BotViewMode::Profile;
        let mut prof_reply = st.bot_conversations[0].clone();
        prof_reply.unread_count = 1;
        prof_reply.read_seq = 15;
        prof_reply.messages.push(BotChatBubble {
            id: "bb_3".into(),
            is_from_user: false,
            text: "资料页期间回复".into(),
            delivery_status: "REPLIED".into(),
            created_at_ms: 3_000,
            ..Default::default()
        });
        st.reconcile_incoming_bot_conv(&mut prof_reply);
        assert_eq!(prof_reply.unread_count, 1);
        st.bot_conversations = vec![prof_reply];

        st.bot_view_mode = BotViewMode::Chat;
        st.pending_bot_mark_reads.clear();
        let (changed_ret, _, _) = st.mark_active_visible_targets_read();
        assert!(changed_ret);
        assert_eq!(st.bot_conversations[0].unread_count, 0);
        assert!(st.pending_bot_mark_reads.contains_key("bconv_1"));
    }

    #[test]
    fn test_delete_bot_local_cascades_convs_groups_and_peers() {
        let mut st = AppState::new(false);
        st.bots = vec![
            BotContact {
                id: "bot_chief".into(),
                name: "Chief".into(),
                authorized_peer_ids: vec!["bot_del".into(), "bot_keep".into()],
                ..Default::default()
            },
            BotContact {
                id: "bot_del".into(),
                name: "Worker".into(),
                ..Default::default()
            },
            BotContact {
                id: "bot_keep".into(),
                name: "Reviewer".into(),
                ..Default::default()
            },
        ];
        st.bot_conversations = vec![
            BotConversation {
                id: "conv_direct_del".into(),
                bot_id: "bot_del".into(),
                kind: "DIRECT".into(),
                ..Default::default()
            },
            BotConversation {
                id: "conv_grp_keep".into(),
                bot_id: "bot_del".into(),
                kind: "GROUP".into(),
                member_bot_ids: vec!["bot_del".into(), "bot_keep".into()],
                ..Default::default()
            },
            BotConversation {
                id: "conv_grp_empty".into(),
                bot_id: "bot_del".into(),
                kind: "GROUP".into(),
                member_bot_ids: vec!["bot_del".into()],
                ..Default::default()
            },
        ];
        st.active_bot_conv_id = Some("conv_direct_del".into());
        st.viewing_bot_profile_id = Some("bot_del".into());
        st.bot_view_mode = BotViewMode::Profile;

        st.delete_bot_local("bot_del");

        assert_eq!(st.bots.len(), 2);
        assert!(!st.bots.iter().any(|b| b.id == "bot_del"));
        assert_eq!(st.bots[0].authorized_peer_ids, vec!["bot_keep".to_string()]);
        assert_eq!(st.bot_conversations.len(), 1);
        assert_eq!(st.bot_conversations[0].id, "conv_grp_keep");
        assert_eq!(st.bot_conversations[0].bot_id, "bot_keep");
        assert_eq!(
            st.bot_conversations[0].member_bot_ids,
            vec!["bot_keep".to_string()]
        );
        assert_eq!(st.active_bot_conv_id.as_deref(), Some("conv_grp_keep"));
        assert_eq!(st.viewing_bot_profile_id, None);
        assert_eq!(st.bot_view_mode, BotViewMode::Chat);
    }

    #[test]
    fn test_compute_viewport_shrink_scroll_y_avoids_bottom_occlusion_and_anchors_history() {
        // 1. Pinned at bottom: 90px composer growth advances scroll Y by exact +90px
        assert_eq!(
            compute_viewport_shrink_scroll_y(2400.0, 800.0, 710.0, 1600.0, false, 0.0),
            Some(1690.0)
        );
        // 2. Near bottom within 36px tolerance: preserves bottom distance without occluding tail
        assert_eq!(
            compute_viewport_shrink_scroll_y(2400.0, 800.0, 710.0, 1580.0, false, 0.0),
            Some(1670.0)
        );
        // 3. Scrolled up reading history (> 36px or user_scrolled_up = true): stays anchored
        assert_eq!(
            compute_viewport_shrink_scroll_y(2400.0, 800.0, 710.0, 1200.0, false, 0.0),
            None
        );
        assert_eq!(
            compute_viewport_shrink_scroll_y(2400.0, 800.0, 710.0, 1600.0, true, 0.0),
            None
        );
        // 4. Send-stage trailing spacer absorbs shrink when blank stage exceeds shrink delta
        assert_eq!(
            compute_viewport_shrink_scroll_y(2400.0, 800.0, 710.0, 1600.0, false, 300.0),
            None
        );
        // 5. Partial send-stage trailing spacer (40px free, 90px shrink) lifts only the 50px real-content overlap
        assert_eq!(
            compute_viewport_shrink_scroll_y(2400.0, 800.0, 710.0, 1600.0, false, 40.0),
            Some(1650.0)
        );
    }

    #[test]
    fn test_process_steps_live_sig_detects_in_place_step_transitions_at_constant_len() {
        let mut step = BotProcessStep {
            uid: Some("cmd_1".into()),
            title: "终端命令".into(),
            command: "python3 run.py".into(),
            duration_label: "运行中".into(),
            status: "running".into(),
            tool_kind: "shell".into(),
            ..Default::default()
        };
        let sig_running = process_steps_live_sig(&[step.clone()]);
        step.status = "completed".into();
        step.duration_label = "1.8s".into();
        step.duration_ms = 1800;
        let sig_done = process_steps_live_sig(&[step.clone()]);
        step.output_log = "saved spectrogram.png".into();
        let sig_with_output = process_steps_live_sig(&[step.clone()]);
        step.is_warning = true;
        let sig_warn = process_steps_live_sig(&[step]);

        assert_ne!(sig_running, sig_done);
        assert_ne!(sig_done, sig_with_output);
        assert_ne!(sig_with_output, sig_warn);
    }

    #[test]
    fn test_bot_live_stream_fast_path_eligible_rebuilds_on_thinking_mount_and_step_mutations() {
        let mut step = BotProcessStep {
            uid: Some("bot_cmd_1".into()),
            title: "终端命令".into(),
            command: "python3 run.py".into(),
            duration_label: "运行中".into(),
            status: "running".into(),
            tool_kind: "shell".into(),
            ..Default::default()
        };
        let initial_sig = process_steps_live_sig(&[]);
        // Empty thinking + unchanged empty steps -> prose fast path allowed
        assert!(bot_live_stream_fast_path_eligible("", false, &[], initial_sig));
        // Thinking arrives before trace label is mounted -> must fall back to full rebuild
        assert!(!bot_live_stream_fast_path_eligible("Analyzing schema…", false, &[], initial_sig));
        // Once trace label is mounted and steps are unchanged -> fast path allowed
        assert!(bot_live_stream_fast_path_eligible("Analyzing schema…", true, &[], initial_sig));
        // New process step arrives -> must fall back to full rebuild
        assert!(!bot_live_stream_fast_path_eligible(
            "Analyzing schema…",
            true,
            &[step.clone()],
            initial_sig
        ));
        let running_sig = process_steps_live_sig(&[step.clone()]);
        assert!(bot_live_stream_fast_path_eligible(
            "Analyzing schema…",
            true,
            &[step.clone()],
            running_sig
        ));
        // In-place step transition (running -> completed) at constant len -> must fall back
        step.status = "completed".into();
        step.duration_ms = 1400;
        assert!(!bot_live_stream_fast_path_eligible(
            "Analyzing schema…",
            true,
            &[step],
            running_sig
        ));
    }

    #[test]
    fn test_i64_message_seq_serde_and_token_cache_above_i32_max() {
        let large_seq: i64 = (i32::MAX as i64) + 123_456_789;
        let raw = format!(
            r#"{{"id":"s_large","title":"64-bit seq","messageSeq":{large_seq},"messages":[{{"id":"m1","isUser":true,"text":"hello world"}}]}}"#
        );
        let mut sess: ChatSession = serde_json::from_str(&raw).expect("deserialize i64 messageSeq > i32::MAX");
        assert_eq!(sess.message_seq, large_seq);

        let st = AppState::new(false);
        let (tok1, _, _) = st.context_usage_fraction(&sess);
        assert!(tok1 > 0);
        // Bump message_seq above i32::MAX and replace text of identical byte length -> cache must invalidate cleanly
        sess.message_seq = large_seq + 1;
        let (tok2, _, _) = st.context_usage_fraction(&sess);
        assert_eq!(tok1, tok2);
        assert_eq!(
            st.session_tokens_cache.borrow().get("s_large").map(|c| c.message_seq),
            Some(large_seq + 1)
        );
    }

    #[test]
    fn test_delta_and_snapshot_connected_hosts_preserve_saved_remote_hosts() {
        let mut st = AppState::new(false);
        st.host_info.server_id = "srv_local".into();
        st.remember_remote_host(
            Some("srv_office"),
            Some("Office Workstation"),
            Some("LINUX"),
            "ws://100.64.10.5:8787/ws",
            Some("tok_office"),
            Some("PK_OFFICE"),
        );
        st.remember_remote_host(
            Some("srv_mac"),
            Some("Mac Studio"),
            Some("MACOS"),
            "wss://relay.milo.ai/v1/relay/client?serverId=srv_mac",
            Some("tok_mac"),
            Some("PK_MAC"),
        );

        // Apply delta.connected_hosts from local milod (which only reports itself)
        let local_only = vec![ConnectedHost {
            id: "srv_local".into(),
            name: "Local Ubuntu".into(),
            is_current: true,
            os_kind: "LINUX".into(),
            endpoint: Some("ws://127.0.0.1:8787/ws".into()),
            server_id: Some("srv_local".into()),
            ..Default::default()
        }];
        st.apply_delta(DeltaPatch {
            rev: 5,
            kind: "hostsUpdated".into(),
            connected_hosts: Some(local_only),
            ..Default::default()
        });

        assert_eq!(st.connected_hosts.len(), 3, "Saved remote hosts must be preserved on delta.connected_hosts");
        assert!(st.connected_hosts.iter().any(|h| h.id == "srv_local" && h.is_current));
        assert!(st.connected_hosts.iter().any(|h| {
            h.id == "srv_office"
                && !h.is_current
                && h.endpoint.as_deref() == Some("ws://100.64.10.5:8787/ws")
        }));
        assert!(st.connected_hosts.iter().any(|h| {
            h.id == "srv_mac"
                && !h.is_current
                && h.endpoint.as_deref() == Some("wss://relay.milo.ai/v1/relay/client?serverId=srv_mac")
        }));
    }

    #[test]
    fn test_cross_host_bot_watermarks_and_pending_mark_reads_stay_isolated() {
        let mut st = AppState::new(false);
        st.connected = false;
        st.host_info.server_id = "srv_host_a".into();
        // Legacy unscoped watermark from local host must NOT suppress unread on remote host B
        st.bot_read_watermarks.insert(
            "bconv_chief".into(),
            BotReadWatermark {
                read_seq: 99,
                last_read_bubble_id: "bb_same".into(),
                pending_mark_read: true,
                ..Default::default()
            },
        );
        st.queue_bot_mark_read(BotMarkReadRequest {
            conversation_id: "bconv_chief".into(),
            topic_id: None,
            side_chat_id: None,
            clear_all_scopes: true,
        });
        assert!(st.pending_bot_mark_reads.contains_key("bconv_chief"));

        // Switch to remote Host B before pending markRead could flush
        st.prefs.daemon_ws_url = "ws://100.64.0.44:8787/ws".into();
        let mut snap_b = WorkspaceSyncSnapshot::default();
        snap_b.host_info.server_id = "srv_host_b".into();
        snap_b.bot_conversations = vec![BotConversation {
            id: "bconv_chief".into(),
            bot_id: "bot_chief".into(),
            kind: "DIRECT".into(),
            unread_count: 1,
            read_seq: 1,
            messages: vec![BotChatBubble {
                id: "bb_same".into(),
                is_from_user: false,
                text: "Hello from Host B".into(),
                delivery_status: "REPLIED".into(),
                created_at_ms: 1000,
                ..Default::default()
            }],
            ..Default::default()
        }];
        st.apply_snapshot(snap_b);
        st.connected = true;

        assert!(
            st.pending_bot_mark_reads.is_empty(),
            "Host A pending markRead must never leak to Host B"
        );
        assert!(st.take_pending_bot_mark_reads_for_current_host().is_empty());
        assert_eq!(
            st.bot_conversations[0].unread_count, 1,
            "Host B unread count must not be suppressed by local host's unscoped watermark"
        );
    }
}
