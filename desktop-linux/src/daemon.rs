use crate::crypto::{ClientKeyPair, NkV2Session, PairingOffer, random_nonce_b64url};
use crate::i18n::{is_english, t};
use crate::models::*;
use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, VecDeque};
use std::fs::{self, OpenOptions};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::sync::{mpsc, oneshot};
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::header::{AUTHORIZATION, HeaderValue};
use tokio_tungstenite::tungstenite::Message;

// ============================================================================
// Events emitted from DaemonClient -> GTK UI Main Loop
// ============================================================================

#[derive(Debug, Clone)]
pub enum DaemonEvent {
    ConnectionChanged {
        connected: bool,
        safety_code: Option<String>,
        host_info: Option<HostInfo>,
        status_message: String,
    },
    Snapshot(WorkspaceSyncSnapshot),
    Delta(DeltaPatch),
    Notify(NotifyEvent),
    BrowserFrame(BrowserFrameEvent),
}

// ============================================================================
// Local `milod` Daemon Supervisor
// ============================================================================

pub struct DaemonSupervisor {
    owned_child: Mutex<Option<Child>>,
    active_port: AtomicU64,
}

#[allow(dead_code)]
impl DaemonSupervisor {
    pub fn new(port: u16) -> Self {
        Self {
            owned_child: Mutex::new(None),
            active_port: AtomicU64::new(port as u64),
        }
    }

    pub fn current_port(&self) -> u16 {
        self.active_port.load(Ordering::Relaxed) as u16
    }

    pub fn locate_binary() -> Option<PathBuf> {
        let mut candidates: Vec<PathBuf> = Vec::new();
        if let Ok(exe) = std::env::current_exe() {
            if let Some(dir) = exe.parent() {
                candidates.push(dir.join("milod"));
            }
        }
        if let Ok(env_bin) = std::env::var("MILO_DAEMON_BIN") {
            if !env_bin.trim().is_empty() {
                candidates.push(PathBuf::from(env_bin.trim()));
            }
        }
        if let Some(home) = dirs::home_dir() {
            candidates.push(home.join(".local/bin/milod"));
        }
        candidates.push(PathBuf::from("/usr/local/bin/milod"));
        candidates.push(PathBuf::from("/usr/bin/milod"));
        if let Ok(cwd) = std::env::current_dir() {
            let arch_dir = if cfg!(target_arch = "aarch64") {
                "bin-linux-arm64"
            } else {
                "bin-linux-amd64"
            };
            candidates.push(cwd.join("daemon").join(arch_dir).join("milod"));
            candidates.push(cwd.join("..").join("daemon").join(arch_dir).join("milod"));
            candidates.push(cwd.join("daemon/bin-linux-amd64/milod"));
            candidates.push(cwd.join("../daemon/bin-linux-amd64/milod"));
            candidates.push(cwd.join("daemon/bin-linux-arm64/milod"));
            candidates.push(cwd.join("../daemon/bin-linux-arm64/milod"));
            candidates.push(cwd.join("daemon/bin/milod"));
        }

        for c in candidates {
            if c.is_file() {
                #[cfg(unix)]
                {
                    use std::os::unix::fs::PermissionsExt;
                    if let Ok(md) = fs::metadata(&c) {
                        if md.permissions().mode() & 0o111 != 0 {
                            return Some(c);
                        }
                    }
                }
                #[cfg(not(unix))]
                return Some(c);
            }
        }
        None
    }

    pub async fn is_healthy(&self, http: &reqwest::Client, port: u16) -> bool {
        let url = format!("http://127.0.0.1:{port}/v1/health");
        match http.get(&url).timeout(Duration::from_millis(800)).send().await {
            Ok(resp) => resp.status().is_success(),
            Err(_) => false,
        }
    }

    pub async fn ensure_running(&self, http: &reqwest::Client, port: u16) -> bool {
        // Never spawn a local daemon on non-default loopback ports (e.g. SSH tunnels or isolated probes).
        if port != 8787 {
            return self.is_healthy(http, port).await;
        }
        self.active_port.store(port as u64, Ordering::Relaxed);
        if self.is_healthy(http, port).await {
            return true;
        }
        // Prefer systemd --user unit on Linux when installed so daemon lifecycle & journald remain clean.
        #[cfg(target_os = "linux")]
        {
            if let Ok(out) = tokio::process::Command::new("systemctl")
                .args(["--user", "is-enabled", "milod.service"])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status()
                .await
            {
                if out.success() {
                    let _ = tokio::process::Command::new("systemctl")
                        .args(["--user", "start", "milod.service"])
                        .stdin(Stdio::null())
                        .stdout(Stdio::null())
                        .stderr(Stdio::null())
                        .status()
                        .await;
                    for _ in 0..35 {
                        tokio::time::sleep(Duration::from_millis(80)).await;
                        if self.is_healthy(http, port).await {
                            return true;
                        }
                    }
                }
            }
        }
        let Some(bin) = Self::locate_binary() else {
            return false;
        };
        {
            let mut guard = self.owned_child.lock().unwrap();
            let already_alive = guard
                .as_mut()
                .map(|c| matches!(c.try_wait(), Ok(None)))
                .unwrap_or(false);
            if !already_alive {
                let mut cmd = Command::new(&bin);
                cmd.args(["-addr", &format!("0.0.0.0:{port}")]);
                let home = dirs::home_dir().unwrap_or_else(|| PathBuf::from("/tmp"));
                let existing_path = std::env::var("PATH").unwrap_or_else(|_| "/usr/bin:/bin".into());
                let enriched_path = format!(
                    "{}:{}/.local/bin:{}/.cargo/bin:{}/.bun/bin:/usr/local/bin:/snap/bin",
                    existing_path,
                    home.display(),
                    home.display(),
                    home.display()
                );
                cmd.env("PATH", enriched_path);

                let log_dir = home.join(".milo");
                let _ = fs::create_dir_all(&log_dir);
                let log_path = log_dir.join("milod.log");
                #[cfg(unix)]
                let log_open = {
                    use std::os::unix::fs::OpenOptionsExt;
                    OpenOptions::new()
                        .create(true)
                        .append(true)
                        .mode(0o600)
                        .open(&log_path)
                };
                #[cfg(not(unix))]
                let log_open = OpenOptions::new().create(true).append(true).open(&log_path);
                if let Ok(file) = log_open {
                    if let Ok(err_file) = file.try_clone() {
                        cmd.stdout(Stdio::from(file));
                        cmd.stderr(Stdio::from(err_file));
                    } else {
                        cmd.stdout(Stdio::null());
                        cmd.stderr(Stdio::null());
                    }
                } else {
                    cmd.stdout(Stdio::null());
                    cmd.stderr(Stdio::null());
                }
                cmd.stdin(Stdio::null());
                #[cfg(unix)]
                {
                    use std::os::unix::process::CommandExt;
                    cmd.process_group(0);
                }

                if let Ok(child) = cmd.spawn() {
                    *guard = Some(child);
                }
            }
        }

        for _ in 0..50 {
            tokio::time::sleep(Duration::from_millis(80)).await;
            if self.is_healthy(http, port).await {
                return true;
            }
        }
        false
    }

    pub fn terminate_if_owned(&self) {
        if let Ok(mut guard) = self.owned_child.lock() {
            if let Some(mut child) = guard.take() {
                let _ = child.kill();
                let _ = child.wait();
            }
        }
    }
}

// ============================================================================
// Connection Target & Auth Helpers
// ============================================================================

#[derive(Debug, Clone)]
pub struct ConnectionConfig {
    pub ws_url: String,
    pub device_token: Option<String>,
    pub pinned_host_pub_key: Option<String>,
}

impl Default for ConnectionConfig {
    fn default() -> Self {
        Self {
            ws_url: "ws://127.0.0.1:8787/ws".into(),
            device_token: None,
            pinned_host_pub_key: None,
        }
    }
}

pub fn is_loopback_host(host: Option<&str>) -> bool {
    match host.map(|h| h.to_lowercase()) {
        Some(h) if h == "127.0.0.1" || h == "localhost" || h == "::1" || h == "[::1]" => true,
        _ => false,
    }
}

pub fn read_local_auth_token() -> Option<String> {
    let home = dirs::home_dir()?;
    let path = home.join(".milo/local_auth_token");
    let raw = fs::read_to_string(path).ok()?;
    let trimmed = raw.trim().to_string();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed)
    }
}

pub fn derive_http_base(ws_url: &str) -> String {
    if let Ok(mut u) = url::Url::parse(ws_url) {
        let scheme = if u.scheme() == "wss" { "https" } else { "http" };
        let _ = u.set_scheme(scheme);
        u.set_path("");
        u.set_query(None);
        u.set_fragment(None);
        return u.to_string().trim_end_matches('/').to_string();
    }
    "http://127.0.0.1:8787".to_string()
}

pub fn is_relay_ws_url(ws_url: &str) -> bool {
    url::Url::parse(ws_url)
        .ok()
        .map(|u| u.path().contains("/v1/relay/"))
        .unwrap_or(false)
}

pub fn can_use_direct_http_transport(ws_url: &str) -> bool {
    if is_relay_ws_url(ws_url) {
        return false;
    }
    if let Ok(u) = url::Url::parse(ws_url) {
        if u.scheme() == "wss" || u.scheme() == "https" {
            return true;
        }
        return is_loopback_host(u.host_str());
    }
    false
}

pub const DEFAULT_SUPERVISED_PORT: u16 = 8787;

pub fn is_supervised_local_url(ws_url: &str, supervised_port: u16) -> bool {
    url::Url::parse(ws_url)
        .ok()
        .map(|u| {
            is_loopback_host(u.host_str())
                && u.port_or_known_default() == Some(supervised_port)
        })
        .unwrap_or(false)
}

pub(crate) fn resolve_effective_bearer_token<F>(
    ws_url: &str,
    remote_token: Option<&str>,
    supervised_port: u16,
    read_local: F,
) -> Option<String>
where
    F: FnOnce() -> Option<String>,
{
    if !can_use_direct_http_transport(ws_url) {
        return None;
    }
    if let Some(tok) = remote_token
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
    {
        return Some(tok);
    }
    if is_supervised_local_url(ws_url, supervised_port) {
        if let Some(local) = read_local() {
            return Some(local);
        }
    }
    None
}

pub fn effective_bearer_token_for_port(
    ws_url: &str,
    remote_token: Option<&str>,
    supervised_port: u16,
) -> Option<String> {
    resolve_effective_bearer_token(ws_url, remote_token, supervised_port, read_local_auth_token)
}

pub fn effective_bearer_token(ws_url: &str, remote_token: Option<&str>) -> Option<String> {
    effective_bearer_token_for_port(ws_url, remote_token, DEFAULT_SUPERVISED_PORT)
}

fn is_valid_single_label_hostname(host: &str) -> bool {
    let h = host.trim();
    if h.is_empty() || h.len() > 63 || h.contains('.') || h.contains(':') || h.contains('/') {
        return false;
    }
    if h.starts_with('-') || h.ends_with('-') {
        return false;
    }
    let mut has_letter = false;
    for b in h.bytes() {
        if b.is_ascii_alphabetic() {
            has_letter = true;
        } else if b.is_ascii_digit() || b == b'-' {
            continue;
        } else {
            return false;
        }
    }
    has_letter
}

pub fn should_bypass_system_proxy(host_opt: Option<&str>) -> bool {
    if is_loopback_host(host_opt) {
        return true;
    }
    let Some(raw) = host_opt else {
        return false;
    };
    let h = raw
        .trim()
        .trim_start_matches('[')
        .trim_end_matches(']')
        .split('%')
        .next()
        .unwrap_or("")
        .to_ascii_lowercase();
    if h.is_empty() {
        return false;
    }
    if h.ends_with(".local")
        || h.ends_with(".lan")
        || h.ends_with(".ts.net")
        || h.ends_with(".tailscale.net")
        || is_valid_single_label_hostname(&h)
    {
        return true;
    }
    if let Ok(ip4) = h.parse::<std::net::Ipv4Addr>() {
        let [a, b, _, _] = ip4.octets();
        if ip4.is_private()
            || ip4.is_loopback()
            || ip4.is_link_local()
            || (a == 100 && (64..=127).contains(&b))
        {
            return true;
        }
    }
    if let Ok(ip6) = h.parse::<std::net::Ipv6Addr>() {
        let seg0 = ip6.segments()[0];
        if ip6.is_loopback() || (seg0 & 0xfe00) == 0xfc00 || (seg0 & 0xffc0) == 0xfe80 {
            return true;
        }
    }
    false
}

fn pick_http_client<'a>(
    http: &'a reqwest::Client,
    http_loopback: &'a reqwest::Client,
    url_str: &str,
) -> &'a reqwest::Client {
    if url::Url::parse(url_str)
        .ok()
        .map(|u| should_bypass_system_proxy(u.host_str()))
        .unwrap_or(false)
    {
        http_loopback
    } else {
        http
    }
}

// ============================================================================
// 24ms Causal Streaming Chunk Coalescer
// ============================================================================

#[derive(Debug, Clone, Hash, PartialEq, Eq)]
struct SessionChunkKey {
    session_id: String,
    message_id: String,
}

#[derive(Debug, Clone, Hash, PartialEq, Eq)]
struct BotChunkKey {
    bot_conv_id: String,
    topic_id: String,
    side_chat_id: String,
    bubble_id: String,
}

#[derive(Default)]
struct ChunkBuffers {
    session_thinking: HashMap<SessionChunkKey, String>,
    session_thinking_order: VecDeque<SessionChunkKey>,
    session_message: HashMap<SessionChunkKey, String>,
    session_message_order: VecDeque<SessionChunkKey>,
    bot_thinking: HashMap<BotChunkKey, String>,
    bot_thinking_order: VecDeque<BotChunkKey>,
    bot_bubble: HashMap<BotChunkKey, String>,
    bot_bubble_order: VecDeque<BotChunkKey>,
}

impl ChunkBuffers {
    fn is_empty(&self) -> bool {
        self.session_thinking_order.is_empty()
            && self.session_message_order.is_empty()
            && self.bot_thinking_order.is_empty()
            && self.bot_bubble_order.is_empty()
    }

    fn push_delta(&mut self, delta: &DeltaPatch) -> bool {
        if delta.text_replace.is_some() {
            return false;
        }
        let Some(ref append) = delta.text_append else {
            return false;
        };
        if append.is_empty() {
            return false;
        }
        match delta.kind.as_str() {
            "thinkingChunk" => {
                if let (Some(sid), Some(mid)) = (&delta.session_id, &delta.message_id) {
                    let key = SessionChunkKey {
                        session_id: sid.clone(),
                        message_id: mid.clone(),
                    };
                    if !self.session_thinking.contains_key(&key) {
                        self.session_thinking_order.push_back(key.clone());
                    }
                    self.session_thinking.entry(key).or_default().push_str(append);
                    return true;
                }
            }
            "messageChunk" => {
                if let (Some(sid), Some(mid)) = (&delta.session_id, &delta.message_id) {
                    let key = SessionChunkKey {
                        session_id: sid.clone(),
                        message_id: mid.clone(),
                    };
                    if !self.session_message.contains_key(&key) {
                        self.session_message_order.push_back(key.clone());
                    }
                    self.session_message.entry(key).or_default().push_str(append);
                    return true;
                }
            }
            "botThinkingChunk" => {
                if let (Some(cid), Some(bid)) = (&delta.bot_conv_id, &delta.bubble_id) {
                    let key = BotChunkKey {
                        bot_conv_id: cid.clone(),
                        topic_id: delta.topic_id.clone().unwrap_or_default(),
                        side_chat_id: delta.side_chat_id.clone().unwrap_or_default(),
                        bubble_id: bid.clone(),
                    };
                    if !self.bot_thinking.contains_key(&key) {
                        self.bot_thinking_order.push_back(key.clone());
                    }
                    self.bot_thinking.entry(key).or_default().push_str(append);
                    return true;
                }
            }
            "botBubbleChunk" => {
                if let (Some(cid), Some(bid)) = (&delta.bot_conv_id, &delta.bubble_id) {
                    let key = BotChunkKey {
                        bot_conv_id: cid.clone(),
                        topic_id: delta.topic_id.clone().unwrap_or_default(),
                        side_chat_id: delta.side_chat_id.clone().unwrap_or_default(),
                        bubble_id: bid.clone(),
                    };
                    if !self.bot_bubble.contains_key(&key) {
                        self.bot_bubble_order.push_back(key.clone());
                    }
                    self.bot_bubble.entry(key).or_default().push_str(append);
                    return true;
                }
            }
            _ => {}
        }
        false
    }

    /// Drains in causal order: thinkingChunk -> messageChunk -> botThinkingChunk -> botBubbleChunk.
    fn drain_causal(&mut self) -> Vec<DeltaPatch> {
        let mut out = Vec::new();
        while let Some(k) = self.session_thinking_order.pop_front() {
            if let Some(txt) = self.session_thinking.remove(&k) {
                if !txt.is_empty() {
                    out.push(DeltaPatch {
                        kind: "thinkingChunk".into(),
                        session_id: Some(k.session_id),
                        message_id: Some(k.message_id),
                        text_append: Some(txt),
                        ..Default::default()
                    });
                }
            }
        }
        while let Some(k) = self.session_message_order.pop_front() {
            if let Some(txt) = self.session_message.remove(&k) {
                if !txt.is_empty() {
                    out.push(DeltaPatch {
                        kind: "messageChunk".into(),
                        session_id: Some(k.session_id),
                        message_id: Some(k.message_id),
                        text_append: Some(txt),
                        ..Default::default()
                    });
                }
            }
        }
        while let Some(k) = self.bot_thinking_order.pop_front() {
            if let Some(txt) = self.bot_thinking.remove(&k) {
                if !txt.is_empty() {
                    out.push(DeltaPatch {
                        kind: "botThinkingChunk".into(),
                        bot_conv_id: Some(k.bot_conv_id),
                        topic_id: if k.topic_id.is_empty() { None } else { Some(k.topic_id) },
                        side_chat_id: if k.side_chat_id.is_empty() { None } else { Some(k.side_chat_id) },
                        bubble_id: Some(k.bubble_id),
                        text_append: Some(txt),
                        ..Default::default()
                    });
                }
            }
        }
        while let Some(k) = self.bot_bubble_order.pop_front() {
            if let Some(txt) = self.bot_bubble.remove(&k) {
                if !txt.is_empty() {
                    out.push(DeltaPatch {
                        kind: "botBubbleChunk".into(),
                        bot_conv_id: Some(k.bot_conv_id),
                        topic_id: if k.topic_id.is_empty() { None } else { Some(k.topic_id) },
                        side_chat_id: if k.side_chat_id.is_empty() { None } else { Some(k.side_chat_id) },
                        bubble_id: Some(k.bubble_id),
                        text_append: Some(txt),
                        ..Default::default()
                    });
                }
            }
        }
        out
    }
}

// ============================================================================
// RPC Commands & Responses
// ============================================================================

enum ClientCommand {
    Rpc {
        method: String,
        params: Value,
        timeout: Duration,
        reply: oneshot::Sender<Result<Value, String>>,
    },
    FireAndForgetRpc {
        method: String,
        params: Value,
    },
    TransientRpc {
        method: String,
        params: Value,
    },
    Reconnect(ConnectionConfig),
    Shutdown,
}

#[allow(dead_code)]
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairOfferInfo {
    #[serde(default, deserialize_with = "de_null_default")]
    pub server_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub host_name: String,
    #[serde(default, alias = "pubKey", deserialize_with = "de_null_default")]
    pub host_public_key: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub offer_uri: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub pairing_offer_uri: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub expires_at_unix: i64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub endpoints: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub tailscale_endpoints: Vec<String>,
    #[serde(default)]
    pub tunnel_url: Option<String>,
    #[serde(default)]
    pub relay_url: Option<String>,
}

#[allow(dead_code)]
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairExchangeResult {
    #[serde(default, deserialize_with = "de_null_default")]
    pub ok: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub pending_approval: bool,
    #[serde(default)]
    pub status: Option<String>,
    #[serde(default)]
    pub approval_code: Option<String>,
    #[serde(default)]
    pub device_id: Option<String>,
    #[serde(default)]
    pub device_token: Option<String>,
    #[serde(default)]
    pub server_id: Option<String>,
    #[serde(default)]
    pub host_name: Option<String>,
    #[serde(default)]
    pub host_pub_key: Option<String>,
    #[serde(default)]
    pub safety_fingerprint: Option<String>,
    #[serde(default)]
    pub endpoints: Option<Vec<String>>,
    #[serde(default)]
    pub tailscale_endpoints: Option<Vec<String>>,
    #[serde(default)]
    pub error: Option<String>,
}

#[allow(dead_code)]
#[derive(Debug, Clone)]
pub struct UploadedAttachment {
    pub file_name: String,
    pub local_path: String,
    pub download_path: String,
    pub size_bytes: i64,
    pub mime_type: String,
}

// ============================================================================
// DaemonClient Handle (thread-safe, cloneable, drives Tokio background runtime)
// ============================================================================

#[allow(dead_code)]
#[derive(Clone)]
pub struct DaemonClient {
    runtime: Arc<tokio::runtime::Runtime>,
    cmd_tx: mpsc::UnboundedSender<ClientCommand>,
    config: Arc<Mutex<ConnectionConfig>>,
    supervisor: Arc<DaemonSupervisor>,
    http: reqwest::Client,
    http_loopback: reqwest::Client,
    connected: Arc<AtomicBool>,
}

#[allow(dead_code)]
impl DaemonClient {
    pub fn start(
        initial_cfg: ConnectionConfig,
        event_tx: std::sync::mpsc::Sender<DaemonEvent>,
        wake_ui: Arc<dyn Fn() + Send + Sync>,
    ) -> Self {
        let runtime = Arc::new(
            tokio::runtime::Builder::new_multi_thread()
                .worker_threads(3)
                .enable_all()
                .build()
                .expect("failed to start Tokio runtime"),
        );
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(5))
            .build()
            .expect("failed to build reqwest client");
        let http_loopback = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(5))
            .no_proxy()
            .build()
            .expect("failed to build loopback reqwest client");
        let supervisor = Arc::new(DaemonSupervisor::new(8787));
        let config = Arc::new(Mutex::new(initial_cfg.clone()));
        let connected = Arc::new(AtomicBool::new(false));
        let (cmd_tx, cmd_rx) = mpsc::unbounded_channel();

        let sup_clone = supervisor.clone();
        let http_lb_clone = http_loopback.clone();
        let cfg_clone = config.clone();
        let conn_clone = connected.clone();

        runtime.spawn(async move {
            run_connection_loop(
                initial_cfg,
                cmd_rx,
                event_tx,
                wake_ui,
                sup_clone,
                http_lb_clone,
                cfg_clone,
                conn_clone,
            )
            .await;
        });

        Self {
            runtime,
            cmd_tx,
            config,
            supervisor,
            http,
            http_loopback,
            connected,
        }
    }

    pub fn is_connected(&self) -> bool {
        self.connected.load(Ordering::Relaxed)
    }

    pub fn current_config(&self) -> ConnectionConfig {
        self.config.lock().unwrap().clone()
    }

    pub fn reconnect(&self, cfg: ConnectionConfig) {
        *self.config.lock().unwrap() = cfg.clone();
        let _ = self.cmd_tx.send(ClientCommand::Reconnect(cfg));
    }

    pub fn shutdown(&self) {
        let _ = self.cmd_tx.send(ClientCommand::Shutdown);
        // Do NOT kill milod if we want background Tailscale availability, OR only leave systemd running.
        // Wait: if we spawned milod directly without systemd, keep it alive if detached or leave clean?
        // Per QUALITY_STANDARD, clean subprocess lifecycle: if systemd runs milod, owned_child is None so nothing is killed.
        let _ = &self.supervisor;
    }

    pub fn fire_rpc(&self, method: impl Into<String>, params: Value) {
        let _ = self.cmd_tx.send(ClientCommand::FireAndForgetRpc {
            method: method.into(),
            params,
        });
    }

    pub fn send_transient_rpc(&self, method: impl Into<String>, params: Value) {
        let _ = self.cmd_tx.send(ClientCommand::TransientRpc {
            method: method.into(),
            params,
        });
    }

    pub fn call_rpc_future(
        &self,
        method: impl Into<String>,
        params: Value,
        timeout_secs: u64,
    ) -> oneshot::Receiver<Result<Value, String>> {
        let (tx, rx) = oneshot::channel();
        let _ = self.cmd_tx.send(ClientCommand::Rpc {
            method: method.into(),
            params,
            timeout: Duration::from_secs(timeout_secs),
            reply: tx,
        });
        rx
    }

    pub fn spawn_blocking_io<T, F>(&self, f: F) -> oneshot::Receiver<T>
    where
        T: Send + 'static,
        F: FnOnce() -> T + Send + 'static,
    {
        let (tx, rx) = oneshot::channel();
        self.runtime.spawn_blocking(move || {
            let _ = tx.send(f());
        });
        rx
    }

    pub fn fetch_pair_offer_future(&self, rotate: bool) -> oneshot::Receiver<Result<PairOfferInfo, String>> {
        let (tx, rx) = oneshot::channel();
        let cfg = self.current_config();
        let http = self.http.clone();
        let http_lb = self.http_loopback.clone();
        let cmd_tx = self.cmd_tx.clone();
        let is_conn = self.is_connected();
        let sup_port = self.supervisor.current_port();
        self.runtime.spawn(async move {
            // Prefer encrypted WebSocket RPC `pair.offer` whenever connected (works over loopback, LAN, Tailscale, Tunnel & Relay).
            if is_conn {
                let (rpc_tx, rpc_rx) = oneshot::channel();
                if cmd_tx
                    .send(ClientCommand::Rpc {
                        method: "pair.offer".into(),
                        params: json!({ "rotate": rotate }),
                        timeout: Duration::from_secs(6),
                        reply: rpc_tx,
                    })
                    .is_ok()
                {
                    if let Ok(Ok(val)) = rpc_rx.await {
                        if let Ok(info) = serde_json::from_value::<PairOfferInfo>(val) {
                            let _ = tx.send(Ok(info));
                            return;
                        }
                    }
                }
            }

            if !can_use_direct_http_transport(&cfg.ws_url) {
                let _ = tx.send(Err(t(
                    "尚未连接到宿主机，无法生成配对二维码",
                    "Not connected to host; cannot fetch pairing offer",
                )
                .into()));
                return;
            }

            let base = derive_http_base(&cfg.ws_url);
            let url = format!("{base}/v1/pair/offer");
            let client = pick_http_client(&http, &http_lb, &url);
            let mut req = if rotate {
                client.post(&url)
            } else {
                client.get(&url)
            }
            .timeout(Duration::from_secs(5));
            if let Some(tok) =
                effective_bearer_token_for_port(&cfg.ws_url, cfg.device_token.as_deref(), sup_port)
            {
                req = req.header(AUTHORIZATION, format!("Bearer {tok}"));
            }
            let res = match req.send().await {
                Ok(resp) => {
                    if resp.status().is_success() {
                        resp.json::<PairOfferInfo>()
                            .await
                            .map_err(|e| {
                                format!("{}: {e}", t("解析配对信息失败", "Failed to parse pairing offer"))
                            })
                    } else {
                        Err(format!(
                            "{}: HTTP {}",
                            t("获取配对信息失败", "Failed to fetch pairing offer"),
                            resp.status()
                        ))
                    }
                }
                Err(e) => Err(format!("{}: {e}", t("无法连接守护进程", "Unable to reach daemon"))),
            };
            let _ = tx.send(res);
        });
        rx
    }

    pub fn exchange_remote_pair_future(
        &self,
        offer_or_endpoint: String,
        device_name: String,
    ) -> oneshot::Receiver<Result<(PairExchangeResult, String, Option<String>), String>> {
        let (tx, rx) = oneshot::channel();
        let http = self.http.clone();
        let http_lb = self.http_loopback.clone();
        self.runtime.spawn(async move {
            let trimmed = offer_or_endpoint.trim().to_string();
            let (candidates, offer_token, pinned_pk, expected_sid) =
                if PairingOffer::is_offer_uri(&trimmed) {
                    match PairingOffer::decode_uri(&trimmed, true) {
                        Ok(offer) => {
                            let eps: Vec<String> = offer
                                .all_candidate_endpoints()
                                .into_iter()
                                .map(|ep| normalize_ws_url(&ep))
                                .collect();
                            if eps.is_empty() {
                                let _ = tx.send(Err(t(
                                    "配对链接中没有可用地址",
                                    "No reachable address in pairing link",
                                )
                                .into()));
                                return;
                            }
                            (
                                eps,
                                offer.ot.unwrap_or_default(),
                                Some(offer.pk),
                                Some(offer.sid),
                            )
                        }
                        Err(e) => {
                            let _ = tx.send(Err(e));
                            return;
                        }
                    }
                } else {
                    (vec![normalize_ws_url(&trimmed)], String::new(), None, None)
                };

            let client_kp = ClientKeyPair::load_or_generate();
            let device_id = format!(
                "linux_{}",
                &uuid::Uuid::new_v4().simple().to_string()[..12]
            );
            let body = json!({
                "offerToken": offer_token,
                "deviceId": device_id,
                "deviceName": device_name,
                "osKind": "LINUX",
                "platform": "Linux",
                "clientPubKey": client_kp.pub_b64,
            });

            let mut last_err = t("无法连接目标主机", "Unable to connect to target host").to_string();

            if candidates.len() <= 1 {
                if let Some(ws_url) = candidates.into_iter().next() {
                    match attempt_pair_exchange(
                        &http,
                        &http_lb,
                        &ws_url,
                        pinned_pk.as_deref(),
                        &client_kp,
                        &body,
                    )
                    .await
                    {
                        Ok(parsed) => {
                            let _ = tx.send(validate_pair_exchange_response(
                                parsed,
                                ws_url,
                                &pinned_pk,
                                expected_sid.as_deref(),
                            ));
                            return;
                        }
                        Err(e) => {
                            let _ = tx.send(Err(e));
                            return;
                        }
                    }
                }
                let _ = tx.send(Err(last_err));
                return;
            }

            // Parallel Happy-Eyeballs reachability probes across all candidate endpoints so
            // unreachable LAN/Tailscale IPs never stall tunnel/relay pairing sequentially.
            let (probe_tx, mut probe_rx) = mpsc::unbounded_channel::<(usize, String)>();
            let mut probe_handles = Vec::with_capacity(candidates.len());
            for (idx, ws_url) in candidates.iter().enumerate() {
                let p_tx = probe_tx.clone();
                let p_http = http.clone();
                let p_http_lb = http_lb.clone();
                let p_url = ws_url.clone();
                probe_handles.push(tokio::spawn(async move {
                    if probe_candidate_reachable(&p_http, &p_http_lb, &p_url).await {
                        let _ = p_tx.send((idx, p_url));
                    }
                }));
            }
            drop(probe_tx);

            let mut tried = vec![false; candidates.len()];
            while let Some((idx, ws_url)) = probe_rx.recv().await {
                tried[idx] = true;
                match attempt_pair_exchange(
                    &http,
                    &http_lb,
                    &ws_url,
                    pinned_pk.as_deref(),
                    &client_kp,
                    &body,
                )
                .await
                {
                    Ok(parsed) => {
                        for h in &probe_handles {
                            h.abort();
                        }
                        let _ = tx.send(validate_pair_exchange_response(
                            parsed,
                            ws_url,
                            &pinned_pk,
                            expected_sid.as_deref(),
                        ));
                        return;
                    }
                    Err(e) => {
                        // Do not swallow cryptographic fingerprint or explicit rejection errors silently.
                        if e.contains("Fail-Closed") || e.contains("过期") || e.contains("expired") {
                            for h in &probe_handles {
                                h.abort();
                            }
                            let _ = tx.send(Err(e));
                            return;
                        }
                        last_err = e;
                    }
                }
            }

            // Fallback: try any candidate whose lightweight probe did not respond (e.g. proxy-only endpoint)
            for (idx, ws_url) in candidates.into_iter().enumerate() {
                if tried[idx] {
                    continue;
                }
                match attempt_pair_exchange(
                    &http,
                    &http_lb,
                    &ws_url,
                    pinned_pk.as_deref(),
                    &client_kp,
                    &body,
                )
                .await
                {
                    Ok(parsed) => {
                        let _ = tx.send(validate_pair_exchange_response(
                            parsed,
                            ws_url,
                            &pinned_pk,
                            expected_sid.as_deref(),
                        ));
                        return;
                    }
                    Err(e) => {
                        if e.contains("Fail-Closed") || e.contains("过期") || e.contains("expired") {
                            let _ = tx.send(Err(e));
                            return;
                        }
                        last_err = e;
                    }
                }
            }
            let _ = tx.send(Err(last_err));
        });
        rx
    }

    pub fn poll_pair_status_future(
        &self,
        ws_url: String,
        pinned_pk: Option<String>,
        device_id: String,
        approval_code: String,
        _device_name: String,
    ) -> oneshot::Receiver<Result<PairExchangeResult, String>> {
        let (tx, rx) = oneshot::channel();
        let http = self.http.clone();
        let http_lb = self.http_loopback.clone();
        self.runtime.spawn(async move {
            let res = if can_use_direct_http_transport(&ws_url) {
                let base_http = derive_http_base(&ws_url);
                let url = format!(
                    "{base_http}/v1/pair/status?deviceId={}&approvalCode={}",
                    urlencoding_simple(&device_id),
                    urlencoding_simple(&approval_code)
                );
                let client = pick_http_client(&http, &http_lb, &url);
                match client.get(&url).timeout(Duration::from_secs(5)).send().await {
                    Ok(resp) => match resp.json::<PairExchangeResult>().await {
                        Ok(parsed) => {
                            finalize_pair_status_response(parsed, pinned_pk.as_deref(), None)
                        }
                        Err(e) => Err(e.to_string()),
                    },
                    Err(e) => Err(e.to_string()),
                }
            } else {
                let client_kp = ClientKeyPair::load_or_generate();
                poll_pair_status_over_encrypted_ws(
                    &ws_url,
                    pinned_pk.as_deref(),
                    &client_kp,
                    &device_id,
                    &approval_code,
                )
                .await
            };
            let _ = tx.send(res);
        });
        rx
    }

    pub fn is_loopback_connection(&self) -> bool {
        let cfg = self.current_config();
        is_supervised_local_url(&cfg.ws_url, self.supervisor.current_port())
    }

    pub fn current_cache_namespace(&self) -> String {
        let cfg = self.current_config();
        let raw = url::Url::parse(&cfg.ws_url)
            .ok()
            .and_then(|u| {
                u.host_str()
                    .map(|h| format!("{}_{}", h, u.port_or_known_default().unwrap_or(0)))
            })
            .unwrap_or_else(|| "default".into());
        let safe: String = raw
            .chars()
            .map(|c| {
                if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' {
                    c
                } else {
                    '_'
                }
            })
            .take(48)
            .collect();
        if safe.is_empty() {
            "default".into()
        } else {
            safe
        }
    }

    pub fn upload_attachment_with_progress(
        &self,
        path: PathBuf,
        kind: String,
        upload_id: String,
        cancel: Arc<AtomicBool>,
        on_progress: Arc<dyn Fn(i64, i64) + Send + Sync>,
    ) -> oneshot::Receiver<Result<UploadedAttachment, String>> {
        let (tx, rx) = oneshot::channel();
        let cfg = self.current_config();
        let http = pick_http_client(&self.http, &self.http_loopback, &cfg.ws_url).clone();
        let cmd_tx = self.cmd_tx.clone();
        self.runtime.spawn(async move {
            let res = upload_attachment_impl(
                &http,
                &cfg,
                &cmd_tx,
                &path,
                &kind,
                &upload_id,
                cancel,
                on_progress,
            )
            .await;
            let _ = tx.send(res);
        });
        rx
    }

    #[allow(dead_code)]
    pub fn upload_attachment_future(
        &self,
        path: PathBuf,
        kind: String,
    ) -> oneshot::Receiver<Result<UploadedAttachment, String>> {
        let upload_id = format!("up_{}", uuid::Uuid::new_v4().simple());
        self.upload_attachment_with_progress(
            path,
            kind,
            upload_id,
            Arc::new(AtomicBool::new(false)),
            Arc::new(|_, _| {}),
        )
    }

    pub fn abort_attachment_upload(&self, upload_id: String) {
        let clean = upload_id.trim().to_string();
        if clean.is_empty() {
            return;
        }
        let cfg = self.current_config();
        let http = pick_http_client(&self.http, &self.http_loopback, &cfg.ws_url).clone();
        let cmd_tx = self.cmd_tx.clone();
        self.runtime.spawn(async move {
            abort_attachment_upload_impl(&http, &cfg, &cmd_tx, &clean).await;
        });
    }

    pub fn fetch_attachment_thumb_future(
        &self,
        download_path_or_name: String,
        dest_path: PathBuf,
        max_dim: u32,
    ) -> oneshot::Receiver<Result<PathBuf, String>> {
        let (tx, rx) = oneshot::channel();
        let cfg = self.current_config();
        let http = pick_http_client(&self.http, &self.http_loopback, &cfg.ws_url).clone();
        let cmd_tx = self.cmd_tx.clone();
        self.runtime.spawn(async move {
            let res = fetch_attachment_thumb_impl(
                &http,
                &cfg,
                &cmd_tx,
                &download_path_or_name,
                &dest_path,
                max_dim,
            )
            .await;
            let _ = tx.send(res);
        });
        rx
    }

    pub fn download_attachment_future(
        &self,
        download_path_or_name: String,
        dest_path: PathBuf,
    ) -> oneshot::Receiver<Result<PathBuf, String>> {
        let (tx, rx) = oneshot::channel();
        let cfg = self.current_config();
        let http = pick_http_client(&self.http, &self.http_loopback, &cfg.ws_url).clone();
        let cmd_tx = self.cmd_tx.clone();
        self.runtime.spawn(async move {
            let res =
                download_attachment_impl(&http, &cfg, &cmd_tx, &download_path_or_name, &dest_path)
                    .await;
            let _ = tx.send(res);
        });
        rx
    }
}

fn urlencoding_simple(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || b == b'-' || b == b'_' || b == b'.' || b == b'~' {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

pub fn sanitize_direct_address_input(raw: &str) -> String {
    let mut s = raw.trim().to_string();
    while s.chars().count() >= 2
        && ((s.starts_with('"') && s.ends_with('"'))
            || (s.starts_with('\'') && s.ends_with('\''))
            || (s.starts_with('“') && s.ends_with('”')))
    {
        let mut chars = s.chars();
        chars.next();
        chars.next_back();
        s = chars.as_str().trim().to_string();
    }
    let lower = s.to_ascii_lowercase();
    if lower.starts_with("milo://") || lower.contains("#offer=") || lower.contains("offer=") {
        return s;
    }
    s.replace('：', ":")
        .replace(['。', '．'], ".")
        .replace('／', "/")
        .replace('［', "[")
        .replace('］', "]")
        .replace('\u{3000}', " ")
        .trim()
        .to_string()
}

pub fn normalize_ws_url(raw: &str) -> String {
    let sanitized = sanitize_direct_address_input(raw);
    let t = sanitized.replace("/v1/relay/host", "/v1/relay/client");
    if t.is_empty() {
        return "ws://127.0.0.1:8787/ws".to_string();
    }
    let lower = t.to_ascii_lowercase();
    if lower.starts_with("ws://")
        || lower.starts_with("wss://")
        || lower.starts_with("http://")
        || lower.starts_with("https://")
    {
        if let Ok(mut u) = url::Url::parse(&t) {
            match u.scheme() {
                "http" => {
                    let _ = u.set_scheme("ws");
                }
                "https" => {
                    let _ = u.set_scheme("wss");
                }
                _ => {}
            }
            if u.scheme() == "ws"
                && u.port().is_none()
                && should_bypass_system_proxy(u.host_str())
            {
                let _ = u.set_port(Some(8787));
            }
            let p = u.path().to_string();
            if p.is_empty() || p == "/" {
                u.set_path("/ws");
            } else if p != "/ws" && !p.contains("/v1/relay/") && p.ends_with('/') {
                u.set_path(&format!("{}/ws", p.trim_end_matches('/')));
            }
            return u.to_string();
        }
    }

    let trimmed = t.trim_end_matches('/');
    let trimmed = trimmed.strip_suffix("/ws").unwrap_or(trimmed);
    let host_port = if trimmed.starts_with('[') {
        if trimmed.contains("]:") {
            trimmed.to_string()
        } else {
            format!("{trimmed}:8787")
        }
    } else if trimmed.matches(':').count() >= 2 {
        format!("[{trimmed}]:8787")
    } else if trimmed.contains(':') {
        trimmed.to_string()
    } else {
        format!("{trimmed}:8787")
    }
    ;
    format!("ws://{host_port}/ws")
}

async fn perform_ws_e2ee_handshake<S, R>(
    ws_url: &str,
    pinned_pk: Option<&str>,
    relay_client_kp: Option<&ClientKeyPair>,
    ws_sink: &mut S,
    ws_read: &mut R,
    upg_id: &str,
) -> Result<(NkV2Session, String, String), String>
where
    S: futures_util::Sink<Message, Error = tokio_tungstenite::tungstenite::Error> + Unpin,
    R: futures_util::Stream<Item = Result<Message, tokio_tungstenite::tungstenite::Error>> + Unpin,
{
    let deadline = tokio::time::Instant::now() + Duration::from_secs(6);
    if is_relay_ws_url(ws_url) {
        // Active session loop (`relay_client_kp == None`) authenticates via `pair.auth` + `deviceToken`,
        // so always generate a fresh ephemeral X25519 keypair per Relay connection to guarantee unique
        // `(c2s_key, s2c_key)` across reconnects and prevent `(key, nonce)` reuse or relay digest drops.
        let kp = relay_client_kp
            .cloned()
            .unwrap_or_else(ClientKeyPair::generate);
        loop {
            let rem = deadline.saturating_duration_since(tokio::time::Instant::now());
            if rem.is_zero() {
                return Err(t("中继握手超时", "Relay handshake timed out").into());
            }
            let msg = tokio::time::timeout(rem, ws_read.next())
                .await
                .map_err(|_| t("中继握手超时", "Relay handshake timed out").to_string())?
                .ok_or_else(|| {
                    t("中继握手时连接关闭", "Connection closed during relay handshake").to_string()
                })?
                .map_err(|e| format!("{}: {e}", t("中继读取错误", "Relay read error")))?;
            let txt = match msg {
                Message::Text(s) => s.to_string(),
                Message::Binary(b) => String::from_utf8(b.to_vec()).map_err(|_| "invalid utf8")?,
                Message::Ping(p) => {
                    let _ = ws_sink.send(Message::Pong(p)).await;
                    continue;
                }
                Message::Pong(_) => continue,
                _ => return Err(t("中继握手通道关闭", "Relay handshake channel closed").into()),
            };
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase")]
            struct RelayReady {
                #[serde(default, rename = "type")]
                kind: String,
                #[serde(default)]
                server_id: String,
                #[serde(default)]
                pub_key: String,
                #[serde(default)]
                error: Option<String>,
            }
            let ctrl: RelayReady = serde_json::from_str(&txt).map_err(|e| {
                format!("{}: {e}", t("中继响应解析失败", "Failed to parse relay frame"))
            })?;
            if ctrl.kind == "relay.ready" {
                let host_pub = ctrl.pub_key.trim();
                if host_pub.is_empty() {
                    return Err(t("中继缺少宿主机公钥", "Relay missing host public key").into());
                }
                if let Some(p) = pinned_pk {
                    if !p.trim().is_empty() && p.trim() != host_pub {
                        return Err(t(
                            "宿主机公钥指纹不匹配，已拒绝连接（Fail-Closed）",
                            "Host public key fingerprint mismatch; connection rejected (Fail-Closed)",
                        )
                        .into());
                    }
                }
                let session = NkV2Session::from_relay_handshake(&kp, host_pub, &ctrl.server_id)?;
                return Ok((session, ctrl.server_id, host_pub.to_string()));
            }
            if ctrl.kind == "relay.error" || ctrl.kind == "relay.peer_offline" {
                let err_msg = ctrl
                    .error
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or_else(|| {
                        t("宿主机当前离线或中继不可达", "Host offline or relay unreachable")
                            .to_string()
                    });
                return Err(err_msg);
            }
        }
    }

    let client_kp = ClientKeyPair::generate();
    let client_nonce = random_nonce_b64url(32);
    let upg_params = json!({
        "clientPubKey": client_kp.pub_b64,
        "protocol": "nk-v2",
        "clientNonce": client_nonce,
        "binaryFrames": true,
    });
    let upg_payload = serde_json::to_string(&OutgoingRpc {
        id: upg_id,
        method: "e2ee.upgrade",
        params: &upg_params,
    })
    .unwrap();
    ws_sink
        .send(Message::Text(upg_payload.into()))
        .await
        .map_err(|e| {
            format!(
                "{}: {e}",
                t("发送加密握手失败", "Failed to send encrypted handshake")
            )
        })?;

    loop {
        let rem = deadline.saturating_duration_since(tokio::time::Instant::now());
        if rem.is_zero() {
            return Err(t("E2EE 握手超时", "E2EE handshake timed out").into());
        }
        let msg = tokio::time::timeout(rem, ws_read.next())
            .await
            .map_err(|_| t("E2EE 握手超时", "E2EE handshake timed out").to_string())?
            .ok_or_else(|| {
                t("E2EE 握手时连接关闭", "Connection closed during E2EE handshake").to_string()
            })?
            .map_err(|e| format!("{}: {e}", t("E2EE 读取错误", "E2EE read error")))?;
        let txt = match msg {
            Message::Text(s) => s.to_string(),
            Message::Binary(b) => String::from_utf8(b.to_vec()).map_err(|_| "invalid utf8")?,
            Message::Ping(p) => {
                let _ = ws_sink.send(Message::Pong(p)).await;
                continue;
            }
            Message::Pong(_) => continue,
            _ => return Err(t("非文本 E2EE 响应", "Non-text E2EE response").into()),
        };
        let env: RpcEnvelope = serde_json::from_str(&txt).map_err(|e| {
            format!("{}: {e}", t("E2EE 响应解析失败", "Failed to parse E2EE response"))
        })?;
        if env.id.as_deref() != Some(upg_id) && env.id.is_some() {
            continue;
        }
        if env.ok != Some(true) {
            return Err(env
                .error
                .unwrap_or_else(|| t("E2EE 握手被拒绝", "E2EE handshake rejected").into()));
        }
        let res = env.result.ok_or_else(|| {
            t("缺少 E2EE 握手结果", "Missing E2EE handshake result").to_string()
        })?;
        let proto_ver = res.get("protocol").and_then(|v| v.as_str()).unwrap_or("");
        if proto_ver != "nk-v2" {
            return Err(format!(
                "{}: {proto_ver}",
                t("不支持的 E2EE 协议", "Unsupported E2EE protocol")
            ));
        }
        let host_pub = res
            .get("hostPubKey")
            .and_then(|v| v.as_str())
            .ok_or_else(|| t("缺少宿主机公钥", "Missing host public key").to_string())?;
        if let Some(p) = pinned_pk {
            if !p.trim().is_empty() && p.trim() != host_pub.trim() {
                return Err(t(
                    "宿主机公钥指纹不匹配，已拒绝连接（Fail-Closed）",
                    "Host public key fingerprint mismatch; connection rejected (Fail-Closed)",
                )
                .into());
            }
        }
        let server_id = res
            .get("serverId")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        let server_nonce = res
            .get("serverNonce")
            .and_then(|v| v.as_str())
            .unwrap_or("");
        if server_nonce.trim().is_empty() {
            return Err(t(
                "缺少服务端随机挑战数 serverNonce（Fail-Closed）",
                "Missing server challenge serverNonce (Fail-Closed)",
            )
            .into());
        }
        let session = NkV2Session::from_handshake(
            &client_kp,
            host_pub,
            &server_id,
            &client_nonce,
            server_nonce,
        )?;
        return Ok((session, server_id, host_pub.trim().to_string()));
    }
}

pub(crate) fn validate_pair_exchange_response(
    parsed: PairExchangeResult,
    ws_url: String,
    pinned_pk: &Option<String>,
    expected_sid: Option<&str>,
) -> Result<(PairExchangeResult, String, Option<String>), String> {
    let has_token = parsed
        .device_token
        .as_deref()
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);
    if let Some(ref pinned) = pinned_pk {
        let p_trim = pinned.trim();
        if !p_trim.is_empty() {
            let got_trim = parsed
                .host_pub_key
                .as_deref()
                .map(|s| s.trim())
                .unwrap_or("");
            if got_trim.is_empty() {
                if parsed.ok || has_token {
                    return Err(t(
                        "宿主机响应缺少公钥指纹，已拒绝配对（Fail-Closed）",
                        "Host response missing public key fingerprint; pairing rejected (Fail-Closed)",
                    )
                    .into());
                }
            } else if got_trim != p_trim {
                return Err(t(
                    "宿主机公钥指纹不匹配，已拒绝配对（Fail-Closed）",
                    "Host public key fingerprint mismatch; pairing rejected (Fail-Closed)",
                )
                .into());
            }
        }
    }
    if let Some(exp_sid) = expected_sid.map(|s| s.trim()).filter(|s| !s.is_empty()) {
        if let Some(got_sid) = parsed
            .server_id
            .as_deref()
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
        {
            if got_sid != exp_sid {
                return Err(t(
                    "宿主机实例 ID 不匹配，已拒绝配对（Fail-Closed）",
                    "Host server ID mismatch; pairing rejected (Fail-Closed)",
                )
                .into());
            }
        }
    }
    let pk = pinned_pk
        .clone()
        .filter(|s| !s.trim().is_empty())
        .or_else(|| parsed.host_pub_key.clone().filter(|s| !s.trim().is_empty()));
    Ok((parsed, ws_url, pk))
}

pub(crate) fn finalize_pair_status_response(
    mut parsed: PairExchangeResult,
    pinned_pk: Option<&str>,
    handshake_host_pub: Option<&str>,
) -> Result<PairExchangeResult, String> {
    if parsed
        .status
        .as_deref()
        .map(|s| s.eq_ignore_ascii_case("PENDING"))
        .unwrap_or(false)
    {
        parsed.pending_approval = true;
    }
    let has_token = parsed
        .device_token
        .as_deref()
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);
    let hs_trim = handshake_host_pub.map(|s| s.trim()).filter(|s| !s.is_empty());
    if let Some(hs) = hs_trim {
        let got_trim = parsed
            .host_pub_key
            .as_deref()
            .map(|s| s.trim())
            .unwrap_or("");
        if got_trim.is_empty() {
            parsed.host_pub_key = Some(hs.to_string());
        } else if got_trim != hs {
            return Err(t(
                "宿主机公钥指纹不匹配，已拒绝配对（Fail-Closed）",
                "Host public key fingerprint mismatch; pairing rejected (Fail-Closed)",
            )
            .into());
        }
    }
    if let Some(p_trim) = pinned_pk.map(|s| s.trim()).filter(|s| !s.is_empty()) {
        let got_trim = parsed
            .host_pub_key
            .as_deref()
            .map(|s| s.trim())
            .unwrap_or("");
        if got_trim.is_empty() {
            if parsed.ok || has_token {
                return Err(t(
                    "宿主机响应缺少公钥指纹，已拒绝配对（Fail-Closed）",
                    "Host response missing public key fingerprint; pairing rejected (Fail-Closed)",
                )
                .into());
            }
        } else if got_trim != p_trim {
            return Err(t(
                "宿主机公钥指纹不匹配，已拒绝配对（Fail-Closed）",
                "Host public key fingerprint mismatch; pairing rejected (Fail-Closed)",
            )
            .into());
        }
    }
    Ok(parsed)
}

async fn exchange_pair_over_encrypted_ws(
    ws_url: &str,
    pinned_pk: Option<&str>,
    client_kp: &ClientKeyPair,
    body: &Value,
) -> Result<PairExchangeResult, String> {
    let dial_url = match url::Url::parse(ws_url) {
        Ok(mut u) => {
            if u.path() == "/ws" && !u.query().unwrap_or("").contains("e2ee=") {
                u.query_pairs_mut().append_pair("e2ee", "1");
            }
            u.to_string()
        }
        Err(_) => ws_url.to_string(),
    };
    let req = dial_url
        .into_client_request()
        .map_err(|e| format!("{}: {e}", t("无效配对地址", "Invalid pairing address")))?;
    let (ws_stream, _) = tokio::time::timeout(
        Duration::from_secs(6),
        tokio_tungstenite::connect_async(req),
    )
    .await
    .map_err(|_| t("配对握手超时", "Pairing handshake timed out").to_string())?
    .map_err(|e| format!("{}: {e}", t("无法连接目标主机", "Unable to connect to target host")))?;

    let (mut ws_sink, mut ws_read) = ws_stream.split();
    let (mut e2ee, hs_server_id, host_pub) = match perform_ws_e2ee_handshake(
        ws_url,
        pinned_pk,
        Some(client_kp),
        &mut ws_sink,
        &mut ws_read,
        "pair_upg_1",
    )
    .await
    {
        Ok(v) => v,
        Err(e) => {
            let _ = ws_sink.close().await;
            return Err(e);
        }
    };

    let ex_raw = serde_json::to_vec(&OutgoingRpc {
        id: "pair_ex_1",
        method: "pair.exchange",
        params: body,
    })
    .unwrap();
    let sealed = e2ee.seal_frame(&ex_raw)?;
    ws_sink
        .send(Message::Text(sealed.into()))
        .await
        .map_err(|e| {
            format!(
                "{}: {e}",
                t(
                    "发送加密配对请求失败",
                    "Failed to send encrypted pairing request"
                )
            )
        })?;

    let reply_deadline = tokio::time::Instant::now() + Duration::from_secs(8);
    let reply_res = loop {
        let rem = reply_deadline.saturating_duration_since(tokio::time::Instant::now());
        if rem.is_zero() {
            break Err(t(
                "等待加密配对响应超时",
                "Timed out waiting for encrypted pairing response",
            )
            .to_string());
        }
        let next_msg = tokio::time::timeout(rem, ws_read.next())
            .await
            .map_err(|_| {
                t(
                    "等待加密配对响应超时",
                    "Timed out waiting for encrypted pairing response",
                )
                .to_string()
            })?
            .ok_or_else(|| t("配对通道已关闭", "Pairing channel closed").to_string())?
            .map_err(|e| {
                format!(
                    "{}: {e}",
                    t(
                        "读取加密配对响应失败",
                        "Failed to read encrypted pairing response"
                    )
                )
            })?;
        let wire = match next_msg {
            Message::Text(s) => s.to_string(),
            Message::Binary(b) => String::from_utf8(b.to_vec()).map_err(|_| "invalid utf8")?,
            Message::Ping(p) => {
                let _ = ws_sink.send(Message::Pong(p)).await;
                continue;
            }
            Message::Pong(_) => continue,
            _ => return Err(t("配对通道关闭", "Pairing channel closed").into()),
        };
        let plain = e2ee.open_frame(&wire)?;
        let rep_env: RpcEnvelope = serde_json::from_slice(&plain).map_err(|e| {
            format!(
                "{}: {e}",
                t(
                    "解析加密配对响应失败",
                    "Failed to parse encrypted pairing response"
                )
            )
        })?;
        if rep_env.id.as_deref() != Some("pair_ex_1") {
            continue;
        }
        let val = rep_env.result.unwrap_or(Value::Null);
        if rep_env.ok != Some(true) {
            if let Ok(mut pending) = serde_json::from_value::<PairExchangeResult>(val) {
                if pending.pending_approval {
                    if pending.server_id.as_deref().unwrap_or("").trim().is_empty()
                        && !hs_server_id.trim().is_empty()
                    {
                        pending.server_id = Some(hs_server_id.trim().to_string());
                    }
                    break finalize_pair_status_response(pending, pinned_pk, Some(&host_pub));
                }
            }
            break Err(rep_env
                .error
                .unwrap_or_else(|| t("配对被拒绝", "Pairing rejected").into()));
        }
        let mut parsed: PairExchangeResult = serde_json::from_value(val).map_err(|e| {
            format!(
                "{}: {e}",
                t("解析配对结果失败", "Failed to parse pairing result")
            )
        })?;
        if parsed.server_id.as_deref().unwrap_or("").trim().is_empty()
            && !hs_server_id.trim().is_empty()
        {
            parsed.server_id = Some(hs_server_id.trim().to_string());
        }
        break finalize_pair_status_response(parsed, pinned_pk, Some(&host_pub));
    };
    let _ = ws_sink.close().await;
    reply_res
}

async fn poll_pair_status_over_encrypted_ws(
    ws_url: &str,
    pinned_pk: Option<&str>,
    client_kp: &ClientKeyPair,
    device_id: &str,
    approval_code: &str,
) -> Result<PairExchangeResult, String> {
    let dial_url = match url::Url::parse(ws_url) {
        Ok(mut u) => {
            if u.path() == "/ws" && !u.query().unwrap_or("").contains("e2ee=") {
                u.query_pairs_mut().append_pair("e2ee", "1");
            }
            u.to_string()
        }
        Err(_) => ws_url.to_string(),
    };
    let req = dial_url
        .into_client_request()
        .map_err(|e| format!("{}: {e}", t("无效配对地址", "Invalid pairing address")))?;
    let (ws_stream, _) = tokio::time::timeout(
        Duration::from_secs(6),
        tokio_tungstenite::connect_async(req),
    )
    .await
    .map_err(|_| t("配对握手超时", "Pairing handshake timed out").to_string())?
    .map_err(|e| format!("{}: {e}", t("无法连接目标主机", "Unable to connect to target host")))?;

    let (mut ws_sink, mut ws_read) = ws_stream.split();
    let (mut e2ee, hs_server_id, host_pub) = match perform_ws_e2ee_handshake(
        ws_url,
        pinned_pk,
        Some(client_kp),
        &mut ws_sink,
        &mut ws_read,
        "pair_st_upg_1",
    )
    .await
    {
        Ok(v) => v,
        Err(e) => {
            let _ = ws_sink.close().await;
            return Err(e);
        }
    };

    let st_params = json!({
        "deviceId": device_id,
        "approvalCode": approval_code,
    });
    let st_raw = serde_json::to_vec(&OutgoingRpc {
        id: "pair_st_1",
        method: "pair.status",
        params: &st_params,
    })
    .unwrap();
    let sealed = e2ee.seal_frame(&st_raw)?;
    ws_sink
        .send(Message::Text(sealed.into()))
        .await
        .map_err(|e| {
            format!(
                "{}: {e}",
                t(
                    "发送加密配对状态查询失败",
                    "Failed to send encrypted pairing status check"
                )
            )
        })?;

    let reply_deadline = tokio::time::Instant::now() + Duration::from_secs(8);
    let reply_res = loop {
        let rem = reply_deadline.saturating_duration_since(tokio::time::Instant::now());
        if rem.is_zero() {
            break Err(t(
                "等待加密配对状态响应超时",
                "Timed out waiting for encrypted pairing status response",
            )
            .to_string());
        }
        let next_msg = tokio::time::timeout(rem, ws_read.next())
            .await
            .map_err(|_| {
                t(
                    "等待加密配对状态响应超时",
                    "Timed out waiting for encrypted pairing status response",
                )
                .to_string()
            })?
            .ok_or_else(|| t("配对通道已关闭", "Pairing channel closed").to_string())?
            .map_err(|e| {
                format!(
                    "{}: {e}",
                    t(
                        "读取加密配对状态响应失败",
                        "Failed to read encrypted pairing status response"
                    )
                )
            })?;
        let wire = match next_msg {
            Message::Text(s) => s.to_string(),
            Message::Binary(b) => String::from_utf8(b.to_vec()).map_err(|_| "invalid utf8")?,
            Message::Ping(p) => {
                let _ = ws_sink.send(Message::Pong(p)).await;
                continue;
            }
            Message::Pong(_) => continue,
            _ => return Err(t("配对通道关闭", "Pairing channel closed").into()),
        };
        let plain = e2ee.open_frame(&wire)?;
        let rep_env: RpcEnvelope = serde_json::from_slice(&plain).map_err(|e| {
            format!(
                "{}: {e}",
                t(
                    "解析加密配对状态响应失败",
                    "Failed to parse encrypted pairing status response"
                )
            )
        })?;
        if rep_env.id.as_deref() != Some("pair_st_1") {
            continue;
        }
        let val = rep_env.result.unwrap_or(Value::Null);
        if rep_env.ok != Some(true) {
            if let Ok(mut pending) = serde_json::from_value::<PairExchangeResult>(val) {
                if pending.pending_approval
                    || pending
                        .status
                        .as_deref()
                        .map(|s| s.eq_ignore_ascii_case("PENDING"))
                        .unwrap_or(false)
                {
                    if pending.server_id.as_deref().unwrap_or("").trim().is_empty()
                        && !hs_server_id.trim().is_empty()
                    {
                        pending.server_id = Some(hs_server_id.trim().to_string());
                    }
                    break finalize_pair_status_response(pending, pinned_pk, Some(&host_pub));
                }
            }
            break Err(rep_env
                .error
                .unwrap_or_else(|| t("配对被拒绝", "Pairing rejected").into()));
        }
        let mut parsed: PairExchangeResult = serde_json::from_value(val).map_err(|e| {
            format!(
                "{}: {e}",
                t("解析配对结果失败", "Failed to parse pairing result")
            )
        })?;
        if parsed.server_id.as_deref().unwrap_or("").trim().is_empty()
            && !hs_server_id.trim().is_empty()
        {
            parsed.server_id = Some(hs_server_id.trim().to_string());
        }
        break finalize_pair_status_response(parsed, pinned_pk, Some(&host_pub));
    };
    let _ = ws_sink.close().await;
    reply_res
}

async fn abort_attachment_upload_impl(
    http: &reqwest::Client,
    cfg: &ConnectionConfig,
    cmd_tx: &mpsc::UnboundedSender<ClientCommand>,
    upload_id: &str,
) {
    if can_use_direct_http_transport(&cfg.ws_url) {
        let base = derive_http_base(&cfg.ws_url);
        let url = format!(
            "{base}/v1/attachments?uploadId={}",
            urlencoding_simple(upload_id)
        );
        let mut req = http.delete(&url).timeout(Duration::from_secs(8));
        if let Some(tok) = effective_bearer_token(&cfg.ws_url, cfg.device_token.as_deref()) {
            req = req.header(AUTHORIZATION, format!("Bearer {tok}"));
        }
        if let Ok(resp) = req.send().await {
            if resp.status().is_success() {
                return;
            }
        }
    }
    let (tx, rx) = oneshot::channel();
    let _ = cmd_tx.send(ClientCommand::Rpc {
        method: "attachment.uploadAbort".into(),
        params: json!({ "uploadId": upload_id }),
        timeout: Duration::from_secs(8),
        reply: tx,
    });
    let _ = rx.await;
}

#[allow(clippy::too_many_arguments)]
async fn upload_attachment_impl(
    http: &reqwest::Client,
    cfg: &ConnectionConfig,
    cmd_tx: &mpsc::UnboundedSender<ClientCommand>,
    path: &Path,
    kind: &str,
    upload_id: &str,
    cancel: Arc<AtomicBool>,
    on_progress: Arc<dyn Fn(i64, i64) + Send + Sync>,
) -> Result<UploadedAttachment, String> {
    if cancel.load(Ordering::Relaxed) {
        return Err("CANCELLED".into());
    }
    let meta = tokio::fs::metadata(path)
        .await
        .map_err(|e| format!("{}: {e}", t("读取文件属性失败", "Failed to read file metadata")))?;
    let file_size = meta.len() as i64;
    if file_size == 0 {
        return Err(t("附件为空文件（0 字节），无法上传", "Attachment file is empty (0 bytes)").into());
    }
    if file_size > 512 * 1024 * 1024 {
        return Err(t(
            "附件超过 512 MiB 上限",
            "Attachment exceeds 512 MiB limit",
        )
        .into());
    }
    let name = path
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("attachment")
        .to_string();

    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct UploadResp {
        #[serde(default)]
        ok: bool,
        #[serde(default)]
        error: Option<String>,
        #[serde(default)]
        file_name: Option<String>,
        #[serde(default)]
        local_path: Option<String>,
        #[serde(default)]
        download_path: Option<String>,
        #[serde(default)]
        size_bytes: Option<i64>,
        #[serde(default)]
        mime_type: Option<String>,
    }

    let base = derive_http_base(&cfg.ws_url);
    let allow_http = can_use_direct_http_transport(&cfg.ws_url);

    if allow_http {
        if let Ok(file) = tokio::fs::File::open(path).await {
            let cancel_c = cancel.clone();
            let progress_c = on_progress.clone();
            let total_c = file_size;
            let state = (file, 0i64, Instant::now());
            let stream = futures_util::stream::unfold(state, move |(mut f, mut sent, mut last_emit)| {
                let cancel_inner = cancel_c.clone();
                let progress_inner = progress_c.clone();
                async move {
                    if cancel_inner.load(Ordering::Relaxed) {
                        return Some((
                            Err(std::io::Error::new(
                                std::io::ErrorKind::Interrupted,
                                "CANCELLED",
                            )),
                            (f, sent, last_emit),
                        ));
                    }
                    let mut buf = vec![0u8; 64 * 1024];
                    match f.read(&mut buf).await {
                        Ok(0) => None,
                        Ok(n) => {
                            buf.truncate(n);
                            sent += n as i64;
                            if sent >= total_c || last_emit.elapsed() >= Duration::from_millis(80) {
                                last_emit = Instant::now();
                                progress_inner(sent, total_c.max(sent));
                            }
                            Some((Ok::<Vec<u8>, std::io::Error>(buf), (f, sent, last_emit)))
                        }
                        Err(e) => Some((Err(e), (f, sent, last_emit))),
                    }
                }
            });
            let url = format!(
                "{base}/v1/attachments?name={}&kind={}",
                urlencoding_simple(&name),
                urlencoding_simple(kind)
            );
            let timeout_secs = (180 + (file_size / (1024 * 1024)).max(0) as u64).clamp(180, 900);
            let mut req = http
                .post(&url)
                .header("Content-Type", "application/octet-stream")
                .header("X-Milo-Upload-Mode", "raw")
                .header("Content-Length", file_size.to_string())
                .timeout(Duration::from_secs(timeout_secs))
                .body(reqwest::Body::wrap_stream(stream));
            if let Some(tok) = effective_bearer_token(&cfg.ws_url, cfg.device_token.as_deref()) {
                req = req.header(AUTHORIZATION, format!("Bearer {tok}"));
            }
            match req.send().await {
                Ok(resp) => {
                    if cancel.load(Ordering::Relaxed) {
                        return Err("CANCELLED".into());
                    }
                    let status = resp.status();
                    if status.is_success() {
                        if let Ok(parsed) = resp.json::<UploadResp>().await {
                            if parsed.ok {
                                if let (Some(fn_), Some(lp), Some(dp)) =
                                    (parsed.file_name, parsed.local_path, parsed.download_path)
                                {
                                    let final_sz = parsed.size_bytes.unwrap_or(file_size);
                                    on_progress(final_sz, final_sz);
                                    return Ok(UploadedAttachment {
                                        file_name: fn_,
                                        local_path: lp,
                                        download_path: dp,
                                        size_bytes: final_sz,
                                        mime_type: parsed.mime_type.unwrap_or_default(),
                                    });
                                }
                            } else if let Some(err) = parsed.error.filter(|s| !s.trim().is_empty()) {
                                return Err(err);
                            }
                        }
                    } else if status.as_u16() == 401 || status.as_u16() == 403 {
                        return Err(if is_english() {
                            format!("Device auth expired (HTTP {}); please re-pair", status.as_u16())
                        } else {
                            format!("设备鉴权失效（HTTP {}），请重新配对", status.as_u16())
                        });
                    } else if status.as_u16() == 413 {
                        return Err(t(
                            "附件体积超过宿主机 512 MiB 上限",
                            "Attachment size exceeds host 512 MiB limit",
                        )
                        .into());
                    } else if status.is_client_error() {
                        let detail = resp
                            .json::<UploadResp>()
                            .await
                            .ok()
                            .and_then(|p| p.error)
                            .filter(|s| !s.trim().is_empty())
                            .unwrap_or_else(|| format!("HTTP {}", status.as_u16()));
                        return Err(detail);
                    }
                }
                Err(_) => {
                    if cancel.load(Ordering::Relaxed) {
                        return Err("CANCELLED".into());
                    }
                }
            }
        }
    }

    if cancel.load(Ordering::Relaxed) {
        return Err("CANCELLED".into());
    }

    // Fallback: streamed 512 KiB chunked E2EE WebSocket RPC (bounded O(1) RAM)
    let mut file = tokio::fs::File::open(path)
        .await
        .map_err(|e| format!("{}: {e}", t("打开附件失败", "Failed to open attachment")))?;
    let chunk_size = 512 * 1024;
    let mut buf = vec![0u8; chunk_size];
    let mut offset: i64 = 0;
    loop {
        if cancel.load(Ordering::Relaxed) {
            abort_attachment_upload_impl(http, cfg, cmd_tx, upload_id).await;
            return Err("CANCELLED".into());
        }
        let mut read_len = 0usize;
        while read_len < chunk_size {
            match file.read(&mut buf[read_len..]).await {
                Ok(0) => break,
                Ok(n) => read_len += n,
                Err(e) => {
                    abort_attachment_upload_impl(http, cfg, cmd_tx, upload_id).await;
                    return Err(format!(
                        "{}: {e}",
                        t("读取附件分片失败", "Failed to read attachment chunk")
                    ));
                }
            }
        }
        if read_len as i64 != (file_size - offset).min(chunk_size as i64) {
            abort_attachment_upload_impl(http, cfg, cmd_tx, upload_id).await;
            return Err(t("附件大小已变化，请重新选择", "Attachment size changed. Select it again.").into());
        }
        let eof = offset + read_len as i64 == file_size;
        let (tx, rx) = oneshot::channel();
        let _ = cmd_tx.send(ClientCommand::Rpc {
            method: "attachment.uploadChunk".into(),
            params: json!({
                "uploadId": upload_id,
                "name": name,
                "kind": kind,
                "offset": offset,
                "dataBase64": STANDARD.encode(&buf[..read_len]),
                "eof": eof,
            }),
            timeout: Duration::from_secs(45),
            reply: tx,
        });
        let val = match rx.await {
            Ok(Ok(v)) => v,
            Ok(Err(e)) => {
                abort_attachment_upload_impl(http, cfg, cmd_tx, upload_id).await;
                return Err(e);
            }
            Err(_) => {
                abort_attachment_upload_impl(http, cfg, cmd_tx, upload_id).await;
                return Err(t("上传通道断开", "Upload channel disconnected").into());
            }
        };
        if cancel.load(Ordering::Relaxed) {
            abort_attachment_upload_impl(http, cfg, cmd_tx, upload_id).await;
            return Err("CANCELLED".into());
        }
        offset += read_len as i64;
        on_progress(offset, file_size.max(offset));
        if eof {
            let parsed: UploadResp = serde_json::from_value(val).map_err(|e| {
                format!("{}: {e}", t("上传响应无效", "Invalid upload response"))
            })?;
            if parsed.ok {
                let lp = parsed.local_path.unwrap_or_default();
                let dp = parsed.download_path.unwrap_or_default();
                if lp.trim().is_empty() && dp.trim().is_empty() {
                    return Err(t("上传响应缺少文件路径", "Upload response missing file path").into());
                }
                let final_sz = parsed.size_bytes.unwrap_or(file_size);
                on_progress(final_sz, final_sz);
                return Ok(UploadedAttachment {
                    file_name: parsed.file_name.unwrap_or(name),
                    local_path: lp,
                    download_path: dp,
                    size_bytes: final_sz,
                    mime_type: parsed.mime_type.unwrap_or_default(),
                });
            }
            return Err(parsed
                .error
                .unwrap_or_else(|| t("附件分片上传失败", "Chunked attachment upload failed").into()));
        }
    }
}

fn clean_attachment_file_name(download_path_or_name: &str) -> Option<String> {
    let clean = download_path_or_name
        .split('?')
        .next()
        .unwrap_or(download_path_or_name)
        .trim();
    let name = clean.rsplit('/').next().unwrap_or(clean).trim();
    if name.is_empty() || name == "." || name == ".." || name.starts_with(".part_") {
        return None;
    }
    Some(name.to_string())
}

async fn fetch_attachment_thumb_impl(
    http: &reqwest::Client,
    cfg: &ConnectionConfig,
    cmd_tx: &mpsc::UnboundedSender<ClientCommand>,
    download_path_or_name: &str,
    dest_path: &Path,
    max_dim: u32,
) -> Result<PathBuf, String> {
    if tokio::fs::metadata(dest_path)
        .await
        .map(|m| m.is_file() && m.len() > 0)
        .unwrap_or(false)
    {
        return Ok(dest_path.to_path_buf());
    }
    let file_name = clean_attachment_file_name(download_path_or_name)
        .ok_or_else(|| t("无效的附件名称", "Invalid attachment name").to_string())?;
    if let Some(parent) = dest_path.parent() {
        let _ = tokio::fs::create_dir_all(parent).await;
    }
    let clamped = max_dim.clamp(64, 1024);
    let part_path = dest_path.with_extension(format!("part_{}", uuid::Uuid::new_v4().simple()));
    let dur_path = PathBuf::from(format!("{}.dur", dest_path.display()));

    if can_use_direct_http_transport(&cfg.ws_url) {
        let base = derive_http_base(&cfg.ws_url);
        let url = format!(
            "{base}/v1/attachments/{}/thumb?maxDim={clamped}",
            urlencoding_simple(&file_name)
        );
        let mut req = http.get(&url).timeout(Duration::from_secs(20));
        if let Some(tok) = effective_bearer_token(&cfg.ws_url, cfg.device_token.as_deref()) {
            req = req.header(AUTHORIZATION, format!("Bearer {tok}"));
        }
        if let Ok(resp) = req.send().await {
            if resp.status().is_success() {
                let hdr_dur_ms = resp
                    .headers()
                    .get("x-milo-duration-ms")
                    .and_then(|v| v.to_str().ok())
                    .and_then(|s| s.trim().parse::<i64>().ok())
                    .unwrap_or(0);
                if let Ok(bytes) = resp.bytes().await {
                    if !bytes.is_empty() && tokio::fs::write(&part_path, &bytes).await.is_ok() {
                        if tokio::fs::rename(&part_path, dest_path).await.is_ok() {
                            if hdr_dur_ms > 0 {
                                let _ = tokio::fs::write(&dur_path, hdr_dur_ms.to_string()).await;
                            }
                            return Ok(dest_path.to_path_buf());
                        }
                    }
                }
            }
        }
        let _ = tokio::fs::remove_file(&part_path).await;
    }

    let (tx, rx) = oneshot::channel();
    let _ = cmd_tx.send(ClientCommand::Rpc {
        method: "attachment.thumb".into(),
        params: json!({
            "fileName": file_name,
            "path": download_path_or_name.trim(),
            "maxDim": clamped,
        }),
        timeout: Duration::from_secs(20),
        reply: tx,
    });
    let val = rx
        .await
        .map_err(|_| t("缩略图拉取通道断开", "Thumbnail channel disconnected").to_string())??;
    let rpc_dur_ms = val
        .get("durationMs")
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    let b64 = val
        .get("dataBase64")
        .and_then(|v| v.as_str())
        .ok_or_else(|| t("无缩略图数据", "Missing thumbnail data").to_string())?;
    let bytes = STANDARD
        .decode(b64)
        .map_err(|e| format!("{}: {e}", t("缩略图解码失败", "Failed to decode thumbnail")))?;
    if bytes.is_empty() {
        return Err(t("缩略图为空", "Thumbnail is empty").into());
    }
    if let Err(e) = tokio::fs::write(&part_path, &bytes).await {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(format!("{}: {e}", t("写入缩略图失败", "Failed to write thumbnail")));
    }
    if let Err(e) = tokio::fs::rename(&part_path, dest_path).await {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(format!("{}: {e}", t("保存缩略图失败", "Failed to save thumbnail")));
    }
    if rpc_dur_ms > 0 {
        let _ = tokio::fs::write(&dur_path, rpc_dur_ms.to_string()).await;
    }
    Ok(dest_path.to_path_buf())
}

async fn download_attachment_impl(
    http: &reqwest::Client,
    cfg: &ConnectionConfig,
    cmd_tx: &mpsc::UnboundedSender<ClientCommand>,
    download_path_or_name: &str,
    dest_path: &Path,
) -> Result<PathBuf, String> {
    if tokio::fs::metadata(dest_path)
        .await
        .map(|m| m.is_file() && m.len() > 0)
        .unwrap_or(false)
    {
        return Ok(dest_path.to_path_buf());
    }
    let file_name = clean_attachment_file_name(download_path_or_name)
        .ok_or_else(|| t("无效的附件名称", "Invalid attachment name").to_string())?;
    if let Some(parent) = dest_path.parent() {
        let _ = tokio::fs::create_dir_all(parent).await;
    }
    let part_path = dest_path.with_extension(format!("part_{}", uuid::Uuid::new_v4().simple()));

    if can_use_direct_http_transport(&cfg.ws_url) {
        let base = derive_http_base(&cfg.ws_url);
        let url = format!("{base}/v1/attachments/{}", urlencoding_simple(&file_name));
        let mut req = http.get(&url).timeout(Duration::from_secs(180));
        if let Some(tok) = effective_bearer_token(&cfg.ws_url, cfg.device_token.as_deref()) {
            req = req.header(AUTHORIZATION, format!("Bearer {tok}"));
        }
        if let Ok(mut resp) = req.send().await {
            if resp.status().is_success() {
                let expected_len = resp.content_length();
                if let Ok(mut out) = tokio::fs::File::create(&part_path).await {
                    let mut total: u64 = 0;
                    let mut ok_stream = true;
                    loop {
                        match resp.chunk().await {
                            Ok(Some(chunk)) => {
                                total += chunk.len() as u64;
                                if total > 512 * 1024 * 1024 || out.write_all(&chunk).await.is_err()
                                {
                                    ok_stream = false;
                                    break;
                                }
                            }
                            Ok(None) => break,
                            Err(_) => {
                                ok_stream = false;
                                break;
                            }
                        }
                    }
                    let size_ok = total > 0 && expected_len.map(|e| e == total).unwrap_or(true);
                    if ok_stream && size_ok && out.flush().await.is_ok() {
                        drop(out);
                        if tokio::fs::rename(&part_path, dest_path).await.is_ok() {
                            return Ok(dest_path.to_path_buf());
                        }
                    }
                }
            }
        }
        let _ = tokio::fs::remove_file(&part_path).await;
    }

    // Fallback: E2EE WebSocket chunked fetch
    let mut out = tokio::fs::File::create(&part_path)
        .await
        .map_err(|e| format!("{}: {e}", t("创建缓存文件失败", "Failed to create cache file")))?;
    let mut offset: i64 = 0;
    let chunk_len: i64 = 512 * 1024;
    loop {
        let (tx, rx) = oneshot::channel();
        let _ = cmd_tx.send(ClientCommand::Rpc {
            method: "attachment.fetchChunk".into(),
            params: json!({
                "fileName": file_name,
                "path": download_path_or_name.trim(),
                "offset": offset,
                "length": chunk_len,
            }),
            timeout: Duration::from_secs(45),
            reply: tx,
        });
        let val = match rx.await {
            Ok(Ok(v)) => v,
            Ok(Err(e)) => {
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(e);
            }
            Err(_) => {
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(t("下载通道断开", "Download channel disconnected").into());
            }
        };
        let b64 = val
            .get("dataBase64")
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let chunk = match STANDARD.decode(b64) {
            Ok(c) => c,
            Err(e) => {
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(format!(
                    "{}: {e}",
                    t("附件分片解码失败", "Failed to decode attachment chunk")
                ));
            }
        };
        if offset + chunk.len() as i64 > 512 * 1024 * 1024 {
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(t(
                "附件超过 512 MiB 上限",
                "Attachment exceeds 512 MiB limit",
            )
            .into());
        }
        if !chunk.is_empty() {
            if let Err(e) = out.write_all(&chunk).await {
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(format!(
                    "{}: {e}",
                    t("写入附件缓存失败", "Failed to write attachment cache")
                ));
            }
            offset += chunk.len() as i64;
        }
        let total = val.get("totalBytes").and_then(|v| v.as_i64()).unwrap_or(0);
        let eof = val.get("eof").and_then(|v| v.as_bool()).unwrap_or(false);
        if eof || (chunk.is_empty() && total <= offset) {
            if offset == 0 {
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(t("下载附件为空", "Downloaded attachment is empty").into());
            }
            if let Err(e) = out.flush().await {
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(format!("{}: {e}", t("刷盘失败", "Failed to flush file")));
            }
            break;
        }
        if chunk.is_empty() {
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(t("附件下载提前中断", "Attachment download interrupted").into());
        }
    }
    drop(out);
    if let Err(e) = tokio::fs::rename(&part_path, dest_path).await {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(format!(
            "{}: {e}",
            t("保存下载文件失败", "Failed to save downloaded file")
        ));
    }
    Ok(dest_path.to_path_buf())
}

// ============================================================================
// Parallel Pairing Helpers, Backoff & Single-Pass Browser Frame Fast-Path
// ============================================================================

async fn probe_candidate_reachable(
    http: &reqwest::Client,
    http_lb: &reqwest::Client,
    ws_url: &str,
) -> bool {
    let is_relay = ws_url.contains("/v1/relay/");
    if is_relay {
        // Give direct LAN / Tailscale endpoints a brief head-start before racing Relay
        tokio::time::sleep(Duration::from_millis(180)).await;
    }
    if can_use_direct_http_transport(ws_url) {
        let base_http = derive_http_base(ws_url);
        let url = format!("{base_http}/v1/health");
        let client = pick_http_client(http, http_lb, &url);
        return match client
            .get(&url)
            .timeout(Duration::from_millis(2500))
            .send()
            .await
        {
            Ok(resp) => resp.status().is_success(),
            Err(_) => false,
        };
    }
    let Ok(u) = url::Url::parse(ws_url) else {
        return false;
    };
    let Some(host) = u.host_str() else {
        return false;
    };
    let port = u
        .port()
        .unwrap_or_else(|| if u.scheme().eq_ignore_ascii_case("wss") { 443 } else { 80 });
    let addr = if host.contains(':') && !host.starts_with('[') {
        format!("[{host}]:{port}")
    } else {
        format!("{host}:{port}")
    };
    tokio::time::timeout(
        Duration::from_millis(2500),
        tokio::net::TcpStream::connect(&addr),
    )
    .await
    .map(|r| r.is_ok())
    .unwrap_or(false)
}

async fn attempt_pair_exchange(
    http: &reqwest::Client,
    http_lb: &reqwest::Client,
    ws_url: &str,
    pinned_pk: Option<&str>,
    client_kp: &ClientKeyPair,
    body: &Value,
) -> Result<PairExchangeResult, String> {
    if can_use_direct_http_transport(ws_url) {
        let base_http = derive_http_base(ws_url);
        let url = format!("{base_http}/v1/pair/exchange");
        let client = pick_http_client(http, http_lb, &url);
        let mut req = client
            .post(&url)
            .json(body)
            .timeout(Duration::from_secs(6));
        if let Some(tok) = effective_bearer_token(ws_url, None) {
            req = req.header(AUTHORIZATION, format!("Bearer {tok}"));
        }
        match req.send().await {
            Ok(resp) => resp.json::<PairExchangeResult>().await.map_err(|e| {
                format!(
                    "{}: {e}",
                    t("解析配对响应失败", "Failed to parse pairing response")
                )
            }),
            Err(e) => Err(format!(
                "{}: {e}",
                t("连接目标主机失败", "Failed to connect to target host")
            )),
        }
    } else {
        exchange_pair_over_encrypted_ws(ws_url, pinned_pk, client_kp, body).await
    }
}

/// Capped exponential backoff schedule (`1s -> 2s -> 4s -> 8s -> 15s`) with bounded jitter.
pub(crate) fn compute_reconnect_backoff_ms(attempt: u32, jitter_unit: f64) -> u64 {
    const STEPS_MS: [u64; 5] = [1_000, 2_000, 4_000, 8_000, 15_000];
    let base = STEPS_MS[(attempt as usize).min(STEPS_MS.len() - 1)] as f64;
    let clamped = jitter_unit.clamp(0.0, 1.0);
    // ±10% jitter, strictly capped at 15s
    let factor = 0.90 + clamped * 0.20;
    (base * factor).round().clamp(900.0, 15_000.0) as u64
}

fn next_reconnect_delay(attempt: &mut u32) -> Duration {
    use rand::Rng;
    let jitter: f64 = rand::thread_rng().gen_range(0.0..=1.0);
    let ms = compute_reconnect_backoff_ms(*attempt, jitter);
    *attempt = attempt.saturating_add(1);
    Duration::from_millis(ms)
}

/// Parses flat `{"type":"browser.frame",...}` payloads in a single JSON pass without first
/// decoding (and discarding the huge base64 JPEG in) `RpcEnvelope`.
pub(crate) fn try_parse_flat_browser_frame(plain: &[u8]) -> Option<BrowserFrameEvent> {
    let mut i = 0;
    while i < plain.len() && plain[i].is_ascii_whitespace() {
        i += 1;
    }
    let slice = &plain[i..];
    if !(slice.starts_with(b"{\"type\":\"browser.frame\"")
        || slice.starts_with(b"{\"type\": \"browser.frame\""))
    {
        return None;
    }
    let head = &slice[..slice.len().min(128)];
    if head
        .windows(b"\"browserFrame\"".len())
        .any(|w| w == b"\"browserFrame\"")
    {
        return None;
    }
    serde_json::from_slice::<BrowserFrameEvent>(slice).ok()
}

// ============================================================================
// Persistent WebSocket Connection Loop with Fail-Closed E2EE & 24ms Coalescing
// ============================================================================

#[derive(Serialize)]
struct OutgoingRpc<'a> {
    id: &'a str,
    method: &'a str,
    params: &'a Value,
}

async fn run_connection_loop(
    mut cfg: ConnectionConfig,
    mut cmd_rx: mpsc::UnboundedReceiver<ClientCommand>,
    event_tx: std::sync::mpsc::Sender<DaemonEvent>,
    wake_ui: Arc<dyn Fn() + Send + Sync>,
    supervisor: Arc<DaemonSupervisor>,
    http: reqwest::Client,
    shared_cfg: Arc<Mutex<ConnectionConfig>>,
    connected_flag: Arc<AtomicBool>,
) {
    let emit = |ev: DaemonEvent| {
        let _ = event_tx.send(ev);
        wake_ui();
    };

    let mut req_counter: u64 = 0;
    let mut last_rev: u64 = 0;
    let mut last_state_hash = String::new();
    let mut last_server_id = String::new();
    let mut reconnect_attempt: u32 = 0;

    loop {
        // Auto-start local milod only if targeting default loopback port 8787
        if let Ok(u) = url::Url::parse(&cfg.ws_url) {
            if is_loopback_host(u.host_str()) {
                let port = u.port().unwrap_or(8787);
                if port == 8787 {
                    let _ = supervisor.ensure_running(&http, port).await;
                }
            }
        }

        // Build dial URL with ?e2ee=1 for direct /ws (relay uses /v1/relay/client?serverId=...)
        let dial_url = match url::Url::parse(&cfg.ws_url) {
            Ok(mut u) => {
                if u.path() == "/ws" && !u.query().unwrap_or("").contains("e2ee=") {
                    u.query_pairs_mut().append_pair("e2ee", "1");
                }
                u.to_string()
            }
            Err(_) => cfg.ws_url.clone(),
        };

        let mut request = match dial_url.clone().into_client_request() {
            Ok(r) => r,
            Err(e) => {
                emit(DaemonEvent::ConnectionChanged {
                    connected: false,
                    safety_code: None,
                    host_info: None,
                    status_message: format!("{}: {e}", t("无效地址", "Invalid address")),
                });
                let delay = next_reconnect_delay(&mut reconnect_attempt);
                if !wait_or_handle_idle_for(
                    &mut cmd_rx,
                    &mut cfg,
                    &shared_cfg,
                    &mut last_rev,
                    &mut last_state_hash,
                    &mut last_server_id,
                    &mut reconnect_attempt,
                    delay,
                )
                .await
                {
                    return;
                }
                continue;
            }
        };

        if let Some(tok) = effective_bearer_token_for_port(
            &cfg.ws_url,
            cfg.device_token.as_deref(),
            supervisor.current_port(),
        ) {
            if let Ok(hv) = HeaderValue::from_str(&format!("Bearer {tok}")) {
                request.headers_mut().insert(AUTHORIZATION, hv);
            }
        }

        let ws_stream = match tokio::time::timeout(
            Duration::from_secs(6),
            tokio_tungstenite::connect_async(request),
        )
        .await
        {
            Ok(Ok((stream, _resp))) => stream,
            Ok(Err(e)) => {
                connected_flag.store(false, Ordering::Relaxed);
                emit(DaemonEvent::ConnectionChanged {
                    connected: false,
                    safety_code: None,
                    host_info: None,
                    status_message: format!("{} ({e})", t("等待守护进程", "Waiting for daemon")),
                });
                let delay = next_reconnect_delay(&mut reconnect_attempt);
                if !wait_or_handle_idle_for(
                    &mut cmd_rx,
                    &mut cfg,
                    &shared_cfg,
                    &mut last_rev,
                    &mut last_state_hash,
                    &mut last_server_id,
                    &mut reconnect_attempt,
                    delay,
                )
                .await
                {
                    return;
                }
                continue;
            }
            Err(_) => {
                connected_flag.store(false, Ordering::Relaxed);
                emit(DaemonEvent::ConnectionChanged {
                    connected: false,
                    safety_code: None,
                    host_info: None,
                    status_message: t("连接超时，正在重试…", "Connection timed out, retrying…")
                        .into(),
                });
                let delay = next_reconnect_delay(&mut reconnect_attempt);
                if !wait_or_handle_idle_for(
                    &mut cmd_rx,
                    &mut cfg,
                    &shared_cfg,
                    &mut last_rev,
                    &mut last_state_hash,
                    &mut last_server_id,
                    &mut reconnect_attempt,
                    delay,
                )
                .await
                {
                    return;
                }
                continue;
            }
        };

        let (mut ws_sink, mut ws_read) = ws_stream.split();

        // Step 1: Fail-Closed Noise_NK-v2 E2EE Upgrade (or Relay v2 handshake)
        req_counter += 1;
        let upg_id = format!("rpc_{req_counter}");
        let nk_result = perform_ws_e2ee_handshake(
            &cfg.ws_url,
            cfg.pinned_host_pub_key.as_deref(),
            None,
            &mut ws_sink,
            &mut ws_read,
            &upg_id,
        )
        .await;

        let (mut e2ee, server_id, _host_pub) = match nk_result {
            Ok(triple) => triple,
            Err(err_msg) => {
                let _ = ws_sink.close().await;
                connected_flag.store(false, Ordering::Relaxed);
                emit(DaemonEvent::ConnectionChanged {
                    connected: false,
                    safety_code: None,
                    host_info: None,
                    status_message: err_msg,
                });
                let delay = next_reconnect_delay(&mut reconnect_attempt);
                if !wait_or_handle_idle_for(
                    &mut cmd_rx,
                    &mut cfg,
                    &shared_cfg,
                    &mut last_rev,
                    &mut last_state_hash,
                    &mut last_server_id,
                    &mut reconnect_attempt,
                    delay,
                )
                .await
                {
                    return;
                }
                continue;
            }
        };

        if !last_server_id.is_empty() && !server_id.is_empty() && last_server_id != server_id {
            last_rev = 0;
            last_state_hash.clear();
        }
        if !server_id.is_empty() {
            last_server_id = server_id;
        }
        let safety_code = e2ee.safety_code.clone();

        // Step 1.5: On non-loopback ws:// or Relay v2, authenticate deviceToken exclusively inside E2EE!
        if !can_use_direct_http_transport(&cfg.ws_url) {
            if let Some(tok) = cfg
                .device_token
                .as_deref()
                .map(|s| s.trim())
                .filter(|s| !s.is_empty())
            {
                req_counter += 1;
                let auth_id = format!("rpc_{req_counter}");
                let auth_params = json!({ "deviceToken": tok });
                let auth_raw = serde_json::to_vec(&OutgoingRpc {
                    id: &auth_id,
                    method: "pair.auth",
                    params: &auth_params,
                })
                .unwrap();
                let auth_send_ok = match e2ee.seal_frame(&auth_raw) {
                    Ok(sealed_auth) => ws_sink.send(Message::Text(sealed_auth.into())).await.is_ok(),
                    Err(_) => false,
                };
                if !auth_send_ok {
                    let _ = ws_sink.close().await;
                    let delay = next_reconnect_delay(&mut reconnect_attempt);
                    if !wait_or_handle_idle_for(
                        &mut cmd_rx,
                        &mut cfg,
                        &shared_cfg,
                        &mut last_rev,
                        &mut last_state_hash,
                        &mut last_server_id,
                        &mut reconnect_attempt,
                        delay,
                    )
                    .await
                    {
                        return;
                    }
                    continue;
                }
                let auth_deadline = tokio::time::Instant::now() + Duration::from_secs(6);
                let auth_check: Result<(), String> = async {
                    loop {
                        let rem = auth_deadline.saturating_duration_since(tokio::time::Instant::now());
                        if rem.is_zero() {
                            return Err(t("加密身份认证超时", "Encrypted authentication timed out").to_string());
                        }
                        let msg = tokio::time::timeout(rem, ws_read.next())
                            .await
                            .map_err(|_| {
                                t("加密身份认证超时", "Encrypted authentication timed out")
                                    .to_string()
                            })?
                            .ok_or_else(|| {
                                t(
                                    "加密身份认证时连接关闭",
                                    "Connection closed during encrypted auth",
                                )
                                .to_string()
                            })?
                            .map_err(|e| {
                                format!(
                                    "{}: {e}",
                                    t("加密身份认证读取错误", "Encrypted auth read error")
                                )
                            })?;
                        let wire = match msg {
                            Message::Text(s) => s.to_string(),
                            Message::Binary(b) => {
                                String::from_utf8(b.to_vec()).map_err(|_| "invalid utf8")?
                            }
                            Message::Ping(p) => {
                                let _ = ws_sink.send(Message::Pong(p)).await;
                                continue;
                            }
                            Message::Pong(_) => continue,
                            _ => {
                                return Err(t(
                                    "加密身份认证通道关闭",
                                    "Encrypted auth channel closed",
                                )
                                .into())
                            }
                        };
                        let plain = e2ee.open_frame(&wire)?;
                        let env: RpcEnvelope = serde_json::from_slice(&plain).map_err(|e| {
                            format!(
                                "{}: {e}",
                                t("认证响应解析失败", "Failed to parse auth response")
                            )
                        })?;
                        if env.id.as_deref() != Some(auth_id.as_str()) {
                            continue;
                        }
                        if env.ok != Some(true) {
                            let reason = env.error.unwrap_or_else(|| {
                                t("设备令牌无效或已被撤销", "Device token invalid or revoked")
                                    .into()
                            });
                            return Err(format!(
                                "{}{reason}",
                                t("设备认证失败：", "Device authentication failed: ")
                            ));
                        }
                        return Ok(());
                    }
                }
                .await;

                if let Err(auth_err) = auth_check {
                    let _ = ws_sink.close().await;
                    connected_flag.store(false, Ordering::Relaxed);
                    emit(DaemonEvent::ConnectionChanged {
                        connected: false,
                        safety_code: None,
                        host_info: None,
                        status_message: auth_err,
                    });
                    let delay = next_reconnect_delay(&mut reconnect_attempt);
                    if !wait_or_handle_idle_for(
                        &mut cmd_rx,
                        &mut cfg,
                        &shared_cfg,
                        &mut last_rev,
                        &mut last_state_hash,
                        &mut last_server_id,
                        &mut reconnect_attempt,
                        delay,
                    )
                    .await
                    {
                        return;
                    }
                    continue;
                }
            }
        }

        // Step 2: Send encrypted `hello` with lastRev + stateHash
        req_counter += 1;
        let hello_id = format!("rpc_{req_counter}");
        let hello_params = json!({
            "lastRev": last_rev,
            "stateHash": last_state_hash,
        });
        let hello_raw = serde_json::to_vec(&OutgoingRpc {
            id: &hello_id,
            method: "hello",
            params: &hello_params,
        })
        .unwrap();
        let hello_send_ok = match e2ee.seal_frame(&hello_raw) {
            Ok(sealed_hello) => ws_sink.send(Message::Text(sealed_hello.into())).await.is_ok(),
            Err(_) => false,
        };
        if !hello_send_ok {
            let _ = ws_sink.close().await;
            let delay = next_reconnect_delay(&mut reconnect_attempt);
            if !wait_or_handle_idle_for(
                &mut cmd_rx,
                &mut cfg,
                &shared_cfg,
                &mut last_rev,
                &mut last_state_hash,
                &mut last_server_id,
                &mut reconnect_attempt,
                delay,
            )
            .await
            {
                return;
            }
            continue;
        }

        // Active encrypted session loop — leading-edge 0ms TTFT + 14ms trailing coalescing window
        const CHUNK_COALESCE_MS: u64 = 14;
        let mut pending: HashMap<String, (oneshot::Sender<Result<Value, String>>, tokio::time::Instant)> =
            HashMap::new();
        let mut chunks = ChunkBuffers::default();
        // On-demand armed Sleep: ZERO timer wakeups when idle, leading-edge 0ms TTFT + 14ms coalescing while streaming!
        let chunk_sleep = tokio::time::sleep(Duration::from_secs(3600));
        tokio::pin!(chunk_sleep);
        let mut chunk_armed = false;
        let mut last_chunk_flush_at: Option<tokio::time::Instant> = None;
        let mut ping_tick = tokio::time::interval(Duration::from_secs(18));
        ping_tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        let mut watchdog_tick = tokio::time::interval(Duration::from_secs(2));
        watchdog_tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        let mut awaiting_initial_hello: Option<tokio::time::Instant> = Some(tokio::time::Instant::now());
        let mut resync_in_flight_since: Option<tokio::time::Instant> = None;
        let mut last_inbound_at = tokio::time::Instant::now();
        let mut ping_sent_at: Option<tokio::time::Instant> = None;
        let mut should_exit = false;
        let mut need_reconnect_now = false;
        let mut disconnect_reason: Option<String> = None;

        loop {
            tokio::select! {
                incoming = ws_read.next() => {
                    let Some(frame_res) = incoming else {
                        break;
                    };
                    last_inbound_at = tokio::time::Instant::now();
                    ping_sent_at = None;
                    // Fail-closed E2EE decryption (supports both `{"e2ee2":"..."}` text envelopes and raw NK-v2 binary `0xBF` frames)
                    let plain_res = match frame_res {
                        Ok(Message::Text(t)) => e2ee.open_frame(&t),
                        Ok(Message::Binary(b)) => {
                            if b.first() == Some(&b'{') {
                                match std::str::from_utf8(&b) {
                                    Ok(s) => e2ee.open_frame(s),
                                    Err(_) => Err("invalid utf8 json binary frame".to_string()),
                                }
                            } else {
                                e2ee.open_raw_packet(&b)
                            }
                        }
                        Ok(Message::Ping(p)) => {
                            let _ = ws_sink.send(Message::Pong(p)).await;
                            continue;
                        }
                        Ok(Message::Pong(_)) => continue,
                        Ok(Message::Close(_)) | Err(_) => break,
                        _ => continue,
                    };

                    let plain = match plain_res {
                        Ok(p) => p,
                        Err(e) => {
                            eprintln!("[milo-desktop] E2EE open_frame error: {e}");
                            let _ = ws_sink.close().await;
                            break;
                        }
                    };
                    // Zero-Base64 binary Live Browser frame: [0xBF][4B metaLen BE][compact meta JSON][raw JPEG bytes]
                    if plain.len() > 5 && plain[0] == 0xBF {
                        let meta_len = u32::from_be_bytes([plain[1], plain[2], plain[3], plain[4]]) as usize;
                        if meta_len > 0 && 5 + meta_len < plain.len() {
                            if let Ok(mut bf) = serde_json::from_slice::<BrowserFrameEvent>(&plain[5..5 + meta_len]) {
                                bf.raw_jpeg = Some(std::sync::Arc::new(plain[5 + meta_len..].to_vec()));
                                emit(DaemonEvent::BrowserFrame(bf));
                            }
                        }
                        continue;
                    }
                    // Fast single-pass parse for flat `browser.frame` frames (avoids parsing huge base64 JPEG twice)
                    if let Some(bf) = try_parse_flat_browser_frame(&plain) {
                        emit(DaemonEvent::BrowserFrame(bf));
                        continue;
                    }
                    let env = match serde_json::from_slice::<RpcEnvelope>(&plain) {
                        Ok(e) => e,
                        Err(e) => {
                            eprintln!("[milo-desktop] RpcEnvelope decode error: {e}");
                            if resync_in_flight_since.is_none() {
                                chunks = ChunkBuffers::default();
                                chunk_armed = false;
                                resync_in_flight_since = Some(tokio::time::Instant::now());
                                req_counter += 1;
                                let rid = format!("rpc_{req_counter}");
                                let raw = serde_json::to_vec(&OutgoingRpc {
                                    id: &rid,
                                    method: "hello",
                                    params: &json!({"lastRev": 0}),
                                }).unwrap();
                                if let Ok(sealed) = e2ee.seal_frame(&raw) {
                                    if ws_sink.send(Message::Text(sealed.into())).await.is_err() {
                                        break;
                                    }
                                } else {
                                    break;
                                }
                            }
                            continue;
                        }
                    };

                    if env.id.as_deref() == Some(hello_id.as_str()) && env.ok == Some(false) {
                        let reason = env.error.clone().unwrap_or_else(|| {
                            t("设备未授权或令牌已失效", "Device unauthorized or token expired")
                                .into()
                        });
                        disconnect_reason = Some(format!(
                            "{}{reason}",
                            t("同步握手被拒绝：", "Sync handshake rejected: ")
                        ));
                        let _ = ws_sink.close().await;
                        break;
                    }

                    if let Some(ref rid) = env.id {
                        if let Some((tx, _)) = pending.remove(rid) {
                            if env.ok == Some(true) {
                                let _ = tx.send(Ok(env.result.clone().unwrap_or(Value::Null)));
                            } else {
                                let msg = env
                                    .error
                                    .clone()
                                    .unwrap_or_else(|| t("操作失败", "Operation failed").into());
                                let _ = tx.send(Err(msg));
                            }
                        }
                    }

                    match env.kind.as_deref().unwrap_or("") {
                        "sync.snapshot" => {
                            chunks = ChunkBuffers::default();
                            chunk_armed = false;
                            awaiting_initial_hello = None;
                            resync_in_flight_since = None;
                            reconnect_attempt = 0;
                            if let Some(snap) = env.snapshot {
                                last_rev = snap.rev;
                                last_state_hash = snap.state_hash.clone();
                                let hi = snap.host_info.clone();
                                let was = connected_flag.swap(true, Ordering::Relaxed);
                                emit(DaemonEvent::Snapshot(snap));
                                if !was {
                                    emit(DaemonEvent::ConnectionChanged {
                                        connected: true,
                                        safety_code: Some(safety_code.clone()),
                                        host_info: Some(hi),
                                        status_message: t("已连接", "Connected").into(),
                                    });
                                }
                            }
                        }
                        "sync.delta" => {
                            if let Some(delta) = env.delta {
                                if delta.rev > 0 && last_rev > 0 && delta.rev <= last_rev {
                                    continue;
                                }
                                let gap = last_rev > 0 && delta.rev > last_rev.saturating_add(1);
                                let resyncing = resync_in_flight_since.is_some();
                                if !gap && !resyncing && delta.rev > last_rev {
                                    last_rev = delta.rev;
                                }
                                if !gap && !resyncing {
                                    if chunks.push_delta(&delta) {
                                        // Leading-edge 0ms TTFT flush when idle >= CHUNK_COALESCE_MS;
                                        // subsequent high-rate tokens coalesce cleanly at 14ms.
                                        let now = tokio::time::Instant::now();
                                        let idle_enough = last_chunk_flush_at
                                            .map(|t| now.saturating_duration_since(t) >= Duration::from_millis(CHUNK_COALESCE_MS))
                                            .unwrap_or(true);
                                        if !chunk_armed && idle_enough {
                                            last_chunk_flush_at = Some(now);
                                            for flushed in chunks.drain_causal() {
                                                emit(DaemonEvent::Delta(flushed));
                                            }
                                        } else if !chunk_armed {
                                            chunk_sleep.as_mut().reset(
                                                now + Duration::from_millis(CHUNK_COALESCE_MS),
                                            );
                                            chunk_armed = true;
                                        }
                                    } else {
                                        chunk_armed = false;
                                        last_chunk_flush_at = Some(tokio::time::Instant::now());
                                        for flushed in chunks.drain_causal() {
                                            emit(DaemonEvent::Delta(flushed));
                                        }
                                        emit(DaemonEvent::Delta(delta));
                                    }
                                }
                                if gap && !resyncing {
                                    chunks = ChunkBuffers::default();
                                    chunk_armed = false;
                                    resync_in_flight_since = Some(tokio::time::Instant::now());
                                    req_counter += 1;
                                    let rid = format!("rpc_{req_counter}");
                                    let raw = serde_json::to_vec(&OutgoingRpc {
                                        id: &rid,
                                        method: "hello",
                                        params: &json!({"lastRev": 0}),
                                    }).unwrap();
                                    let sent = match e2ee.seal_frame(&raw) {
                                        Ok(sealed) => ws_sink.send(Message::Text(sealed.into())).await.is_ok(),
                                        Err(_) => false,
                                    };
                                    if !sent {
                                        break;
                                    }
                                }
                            }
                        }
                        "sync.delta_batch" => {
                            awaiting_initial_hello = None;
                            reconnect_attempt = 0;
                            chunk_armed = false;
                            for flushed in chunks.drain_causal() {
                                emit(DaemonEvent::Delta(flushed));
                            }
                            let was = connected_flag.swap(true, Ordering::Relaxed);
                            if !was {
                                emit(DaemonEvent::ConnectionChanged {
                                    connected: true,
                                    safety_code: Some(safety_code.clone()),
                                    host_info: None,
                                    status_message: t("已连接", "Connected").into(),
                                });
                            }
                            let mut batch_gap = false;
                            let resyncing = resync_in_flight_since.is_some();
                            if let Some(deltas) = env.deltas {
                                for d in deltas {
                                    if d.rev > 0 && last_rev > 0 && d.rev <= last_rev {
                                        continue;
                                    }
                                    if last_rev > 0 && d.rev > last_rev.saturating_add(1) {
                                        batch_gap = true;
                                        break;
                                    }
                                    if !resyncing && d.rev > last_rev {
                                        last_rev = d.rev;
                                    }
                                    if !resyncing {
                                        emit(DaemonEvent::Delta(d));
                                    }
                                }
                            }
                            if batch_gap && !resyncing {
                                chunks = ChunkBuffers::default();
                                chunk_armed = false;
                                resync_in_flight_since = Some(tokio::time::Instant::now());
                                req_counter += 1;
                                let rid = format!("rpc_{req_counter}");
                                let raw = serde_json::to_vec(&OutgoingRpc {
                                    id: &rid,
                                    method: "hello",
                                    params: &json!({"lastRev": 0}),
                                }).unwrap();
                                let sent = match e2ee.seal_frame(&raw) {
                                    Ok(sealed) => ws_sink.send(Message::Text(sealed.into())).await.is_ok(),
                                    Err(_) => false,
                                };
                                if !sent {
                                    break;
                                }
                            }
                        }
                        "notify" => {
                            if resync_in_flight_since.is_none() {
                                chunk_armed = false;
                                for flushed in chunks.drain_causal() {
                                    emit(DaemonEvent::Delta(flushed));
                                }
                            }
                            if let Some(n) = env.notify {
                                emit(DaemonEvent::Notify(n));
                            }
                        }
                        "browser.frame" => {
                            if let Some(bf) = env.parse_browser_frame(&plain) {
                                emit(DaemonEvent::BrowserFrame(bf));
                            }
                        }
                        "turn.phase" => {
                            // Transient lifecycle signal (e.g. model handshake connected).
                        }
                        _ => {}
                    }
                }
                cmd = cmd_rx.recv() => {
                    match cmd {
                        Some(ClientCommand::Rpc { method, params, timeout, reply }) => {
                            req_counter += 1;
                            let rid = format!("rpc_{req_counter}");
                            let raw = match serde_json::to_vec(&OutgoingRpc {
                                id: &rid,
                                method: &method,
                                params: &params,
                            }) {
                                Ok(v) => v,
                                Err(e) => {
                                    let _ = reply.send(Err(e.to_string()));
                                    continue;
                                }
                            };
                            let sealed = match e2ee.seal_frame(&raw) {
                                Ok(s) => s,
                                Err(e) => {
                                    let _ = reply.send(Err(e));
                                    continue;
                                }
                            };
                            pending.insert(rid.clone(), (reply, tokio::time::Instant::now() + timeout));
                            if ws_sink.send(Message::Text(sealed.into())).await.is_err() {
                                if let Some((tx, _)) = pending.remove(&rid) {
                                    let _ = tx.send(Err(t("连接已断开", "Connection closed").into()));
                                }
                                break;
                            }
                        }
                        Some(ClientCommand::FireAndForgetRpc { method, params }) => {
                            req_counter += 1;
                            let rid = format!("ff_{req_counter}");
                            if let Ok(raw) = serde_json::to_vec(&OutgoingRpc {
                                id: &rid,
                                method: &method,
                                params: &params,
                            }) {
                                if let Ok(sealed) = e2ee.seal_frame(&raw) {
                                    if ws_sink.send(Message::Text(sealed.into())).await.is_err() {
                                        break;
                                    }
                                }
                            }
                        }
                        Some(ClientCommand::TransientRpc { method, params }) => {
                            if let Ok(raw) = serde_json::to_vec(&OutgoingRpc {
                                id: "",
                                method: &method,
                                params: &params,
                            }) {
                                if let Ok(sealed) = e2ee.seal_frame(&raw) {
                                    if ws_sink.send(Message::Text(sealed.into())).await.is_err() {
                                        break;
                                    }
                                }
                            }
                        }
                        Some(ClientCommand::Reconnect(new_cfg)) => {
                            cfg = new_cfg;
                            *shared_cfg.lock().unwrap() = cfg.clone();
                            last_rev = 0;
                            last_state_hash.clear();
                            last_server_id.clear();
                            reconnect_attempt = 0;
                            need_reconnect_now = true;
                            let _ = ws_sink.close().await;
                            break;
                        }
                        Some(ClientCommand::Shutdown) | None => {
                            should_exit = true;
                            let _ = ws_sink.close().await;
                            break;
                        }
                    }
                }
                _ = &mut chunk_sleep, if chunk_armed => {
                    chunk_armed = false;
                    last_chunk_flush_at = Some(tokio::time::Instant::now());
                    if resync_in_flight_since.is_none() && !chunks.is_empty() {
                        for flushed in chunks.drain_causal() {
                            emit(DaemonEvent::Delta(flushed));
                        }
                    }
                }
                _ = ping_tick.tick() => {
                    req_counter += 1;
                    let rid = format!("ping_{req_counter}");
                    let raw = serde_json::to_vec(&OutgoingRpc {
                        id: &rid,
                        method: "ping",
                        params: &json!({}),
                    }).unwrap();
                    if let Ok(sealed) = e2ee.seal_frame(&raw) {
                        if ping_sent_at.is_none() {
                            ping_sent_at = Some(tokio::time::Instant::now());
                        }
                        if ws_sink.send(Message::Text(sealed.into())).await.is_err() {
                            break;
                        }
                    }
                }
                _ = watchdog_tick.tick() => {
                    let now = tokio::time::Instant::now();
                    if !pending.is_empty() {
                        let expired: Vec<String> = pending
                            .iter()
                            .filter(|(_, (_, deadline))| *deadline <= now)
                            .map(|(k, _)| k.clone())
                            .collect();
                        for k in expired {
                            if let Some((tx, _)) = pending.remove(&k) {
                                let _ = tx.send(Err(t("RPC 请求超时", "RPC request timed out").into()));
                            }
                        }
                    }
                    if let Some(t0) = awaiting_initial_hello {
                        if now.duration_since(t0) > Duration::from_secs(7) {
                            disconnect_reason = Some(t("同步初始化超时，正在重连…", "Initial sync timed out, reconnecting…").into());
                            let _ = ws_sink.close().await;
                            break;
                        }
                    }
                    if let Some(t0) = resync_in_flight_since {
                        if now.duration_since(t0) > Duration::from_secs(7) {
                            disconnect_reason = Some(t("增量重同步超时，正在重连…", "Resync timed out, reconnecting…").into());
                            let _ = ws_sink.close().await;
                            break;
                        }
                    }
                    if let Some(pt) = ping_sent_at {
                        if now.duration_since(pt) > Duration::from_secs(12) {
                            disconnect_reason = Some(t("心跳超时，正在重连…", "Heartbeat timed out, reconnecting…").into());
                            let _ = ws_sink.close().await;
                            break;
                        }
                    }
                    if now.duration_since(last_inbound_at) > Duration::from_secs(42) {
                        disconnect_reason = Some(t("连接无响应，正在重连…", "Connection unresponsive, reconnecting…").into());
                        let _ = ws_sink.close().await;
                        break;
                    }
                }
            }
        }

        // Flush remaining chunks (unless a resync invalidated them) & fail pending requests on disconnect
        if resync_in_flight_since.is_none() {
            for flushed in chunks.drain_causal() {
                emit(DaemonEvent::Delta(flushed));
            }
        }
        for (_, (tx, _)) in pending.drain() {
            let _ = tx.send(Err(t("守护进程连接已断开", "Daemon connection lost").into()));
        }
        connected_flag.store(false, Ordering::Relaxed);
        emit(DaemonEvent::ConnectionChanged {
            connected: false,
            safety_code: None,
            host_info: None,
            status_message: disconnect_reason.unwrap_or_else(|| {
                t(
                    "守护进程连接已断开，正在重连…",
                    "Daemon disconnected, reconnecting…",
                )
                .into()
            }),
        });

        if should_exit {
            return;
        }
        if !need_reconnect_now {
            let delay = next_reconnect_delay(&mut reconnect_attempt);
            if !wait_or_handle_idle_for(
                &mut cmd_rx,
                &mut cfg,
                &shared_cfg,
                &mut last_rev,
                &mut last_state_hash,
                &mut last_server_id,
                &mut reconnect_attempt,
                delay,
            )
            .await
            {
                return;
            }
        }
    }
}

#[cfg(test)]
async fn wait_or_handle_idle(
    cmd_rx: &mut mpsc::UnboundedReceiver<ClientCommand>,
    cfg: &mut ConnectionConfig,
    shared_cfg: &Arc<Mutex<ConnectionConfig>>,
    last_rev: &mut u64,
    last_state_hash: &mut String,
    last_server_id: &mut String,
) -> bool {
    let mut attempt = 0u32;
    wait_or_handle_idle_for(
        cmd_rx,
        cfg,
        shared_cfg,
        last_rev,
        last_state_hash,
        last_server_id,
        &mut attempt,
        Duration::from_millis(1500),
    )
    .await
}

#[allow(clippy::too_many_arguments)]
async fn wait_or_handle_idle_for(
    cmd_rx: &mut mpsc::UnboundedReceiver<ClientCommand>,
    cfg: &mut ConnectionConfig,
    shared_cfg: &Arc<Mutex<ConnectionConfig>>,
    last_rev: &mut u64,
    last_state_hash: &mut String,
    last_server_id: &mut String,
    reconnect_attempt: &mut u32,
    delay: Duration,
) -> bool {
    let sleep = tokio::time::sleep(delay);
    tokio::pin!(sleep);
    loop {
        tokio::select! {
            _ = &mut sleep => return true,
            cmd = cmd_rx.recv() => {
                match cmd {
                    Some(ClientCommand::Rpc { reply, .. }) => {
                        let _ = reply.send(Err(t("守护进程未连接", "Daemon not connected").into()));
                    }
                    Some(ClientCommand::FireAndForgetRpc { .. })
                    | Some(ClientCommand::TransientRpc { .. }) => {}
                    Some(ClientCommand::Reconnect(new_cfg)) => {
                        *cfg = new_cfg;
                        *shared_cfg.lock().unwrap() = cfg.clone();
                        *last_rev = 0;
                        last_state_hash.clear();
                        last_server_id.clear();
                        *reconnect_attempt = 0;
                        return true;
                    }
                    Some(ClientCommand::Shutdown) | None => return false,
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_normalize_ws_url_ipv6_relay_and_query() {
        assert_eq!(normalize_ws_url("::1"), "ws://[::1]:8787/ws");
        assert_eq!(normalize_ws_url("[::1]"), "ws://[::1]:8787/ws");
        assert_eq!(normalize_ws_url("[::1]:9999"), "ws://[::1]:9999/ws");
        assert_eq!(normalize_ws_url("100.64.0.22"), "ws://100.64.0.22:8787/ws");
        assert_eq!(
            normalize_ws_url("ws://relay.example.com/v1/relay/host?serverId=srv_1"),
            "ws://relay.example.com/v1/relay/client?serverId=srv_1"
        );
        assert_eq!(
            normalize_ws_url("https://demo.trycloudflare.com"),
            "wss://demo.trycloudflare.com/ws"
        );
    }

    #[test]
    fn test_effective_bearer_token_blocks_cleartext_remote_ws_and_relay() {
        assert_eq!(
            effective_bearer_token("ws://192.168.1.50:8787/ws", Some("secret_tok")),
            None
        );
        assert_eq!(
            effective_bearer_token("wss://demo.trycloudflare.com/ws", Some("secret_tok")),
            Some("secret_tok".to_string())
        );
        // Untrusted Relay MUST never receive direct HTTP or Authorization Bearer tokens!
        assert!(!can_use_direct_http_transport(
            "wss://relay.example.com/v1/relay/client?serverId=srv_1"
        ));
        assert_eq!(
            effective_bearer_token(
                "wss://relay.example.com/v1/relay/client?serverId=srv_1",
                Some("secret_tok")
            ),
            None
        );
        // SSH tunnel loopback with explicit remote deviceToken MUST prefer remote token over local_auth_token!
        assert_eq!(
            effective_bearer_token("ws://127.0.0.1:18787/ws", Some("remote_ssh_tok")),
            Some("remote_ssh_tok".to_string())
        );
    }

    #[test]
    fn test_wait_or_handle_idle_resets_rev_and_server_id_on_reconnect() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_time()
            .build()
            .unwrap();
        rt.block_on(async {
            let (tx, mut rx) = mpsc::unbounded_channel();
            let mut cfg = ConnectionConfig {
                ws_url: "ws://192.168.1.10:8787/ws".into(),
                device_token: Some("tok_old".into()),
                pinned_host_pub_key: Some("pk_old".into()),
            };
            let shared = Arc::new(Mutex::new(cfg.clone()));
            let mut last_rev: u64 = 42;
            let mut last_state_hash = "hash_old".to_string();
            let mut last_server_id = "srv_old_host".to_string();

            tx.send(ClientCommand::Reconnect(ConnectionConfig {
                ws_url: "ws://127.0.0.1:8787/ws".into(),
                device_token: None,
                pinned_host_pub_key: None,
            }))
            .unwrap();

            let keep_running = wait_or_handle_idle(
                &mut rx,
                &mut cfg,
                &shared,
                &mut last_rev,
                &mut last_state_hash,
                &mut last_server_id,
            )
            .await;

            assert!(keep_running);
            assert_eq!(cfg.ws_url, "ws://127.0.0.1:8787/ws");
            assert_eq!(last_rev, 0, "Host reconnect while idle must reset last_rev to 0");
            assert!(last_state_hash.is_empty());
            assert!(
                last_server_id.is_empty(),
                "Host reconnect while idle must clear last_server_id"
            );
        });
    }

    #[test]
    fn test_reconnect_backoff_curve_and_cap() {
        // Midpoint jitter (0.5 -> factor 1.0) reproduces exact 1s -> 2s -> 4s -> 8s -> 15s curve
        assert_eq!(compute_reconnect_backoff_ms(0, 0.5), 1_000);
        assert_eq!(compute_reconnect_backoff_ms(1, 0.5), 2_000);
        assert_eq!(compute_reconnect_backoff_ms(2, 0.5), 4_000);
        assert_eq!(compute_reconnect_backoff_ms(3, 0.5), 8_000);
        assert_eq!(compute_reconnect_backoff_ms(4, 0.5), 15_000);
        assert_eq!(compute_reconnect_backoff_ms(99, 0.5), 15_000);

        // Jitter stays bounded and strictly capped at 15s
        assert!(compute_reconnect_backoff_ms(0, 0.0) >= 900);
        assert!(compute_reconnect_backoff_ms(0, 1.0) <= 1_100);
        assert!(compute_reconnect_backoff_ms(10, 1.0) <= 15_000);
    }

    #[test]
    fn test_try_parse_flat_browser_frame_single_pass() {
        let flat = br#"{"type":"browser.frame","sessionId":"bot_1","seq":7,"data":"aGVsbG8=","width":390,"height":760}"#;
        let bf = try_parse_flat_browser_frame(flat).expect("flat browser.frame parsed");
        assert_eq!(bf.session_id, "bot_1");
        assert_eq!(bf.seq, 7);
        assert_eq!(bf.data, "aGVsbG8=");

        // Wrapped browserFrame falls through to RpcEnvelope path
        let wrapped = br#"{"type":"browser.frame","browserFrame":{"sessionId":"bot_2","seq":8}}"#;
        assert!(try_parse_flat_browser_frame(wrapped).is_none());

        // Non-browser frames do not match
        let delta = br#"{"type":"sync.delta","delta":{"kind":"messageChunk","textAppend":"browser.frame"}}"#;
        assert!(try_parse_flat_browser_frame(delta).is_none());
    }

    #[test]
    fn test_rev_gap_no_u64_max_overflow() {
        let last_rev = u64::MAX;
        let incoming_zero = 0u64;
        let gap = last_rev > 0 && incoming_zero > last_rev.saturating_add(1);
        assert!(!gap);
        assert!(10u64 > 0 && 12u64 > 10u64.saturating_add(1));
        assert!(!(10u64 > 0 && 11u64 > 10u64.saturating_add(1)));
    }

    #[test]
    fn test_binary_0xbf_browser_frame_meta_and_raw_jpeg_unpack() {
        let meta = br#"{"sessionId":"bot_5","seq":19,"width":390,"height":760,"viewportWidth":390,"viewportHeight":760,"pageUrl":"https://app.monid.ai"}"#;
        let raw_jpeg: &[u8] = &[0xFF, 0xD8, 0xFF, 0xE0, 0x12, 0x34, 0xFF, 0xD9];
        let mut plain = Vec::with_capacity(5 + meta.len() + raw_jpeg.len());
        plain.push(0xBF);
        plain.extend_from_slice(&(meta.len() as u32).to_be_bytes());
        plain.extend_from_slice(meta);
        plain.extend_from_slice(raw_jpeg);

        assert_eq!(plain[0], 0xBF);
        let meta_len = u32::from_be_bytes([plain[1], plain[2], plain[3], plain[4]]) as usize;
        assert!(meta_len > 0 && 5 + meta_len < plain.len());
        let mut bf: BrowserFrameEvent = serde_json::from_slice(&plain[5..5 + meta_len]).expect("0xBF meta json");
        bf.raw_jpeg = Some(std::sync::Arc::new(plain[5 + meta_len..].to_vec()));
        assert_eq!(bf.session_id, "bot_5");
        assert_eq!(bf.seq, 19);
        assert_eq!(bf.raw_jpeg.as_deref().map(|v| v.as_slice()), Some(raw_jpeg));
    }

    #[test]
    fn test_normalize_ws_url_and_proxy_bypass_for_tailscale_and_fullwidth() {
        assert_eq!(normalize_ws_url("100.88.1.2：8787"), "ws://100.88.1.2:8787/ws");
        assert_eq!(normalize_ws_url("fd7a:115c:a1e0::1234"), "ws://[fd7a:115c:a1e0::1234]:8787/ws");
        assert_eq!(normalize_ws_url("macbook-pro"), "ws://macbook-pro:8787/ws");
        assert_eq!(normalize_ws_url("http://100.88.1.2"), "ws://100.88.1.2:8787/ws");
        assert_eq!(normalize_ws_url("https://demo.trycloudflare.com"), "wss://demo.trycloudflare.com/ws");

        assert!(should_bypass_system_proxy(Some("100.88.1.2")));
        assert!(should_bypass_system_proxy(Some("fd7a:115c:a1e0::1234")));
        assert!(should_bypass_system_proxy(Some("studio.tail99.ts.net")));
        assert!(should_bypass_system_proxy(Some("macbook-pro")));
        assert!(should_bypass_system_proxy(Some("192.168.1.10")));
        assert!(!should_bypass_system_proxy(Some("relay.milo.ai")));
        assert!(!should_bypass_system_proxy(Some("fdroid.org")));
    }

    #[test]
    fn test_local_auth_token_never_leaks_to_non_supervised_loopback_ports() {
        let fake_local = || Some("local_root_token_8787".to_string());

        // Default supervised local daemon port 8787 receives local_auth_token when remote_token is None
        assert_eq!(
            resolve_effective_bearer_token("ws://127.0.0.1:8787/ws", None, 8787, fake_local),
            Some("local_root_token_8787".to_string())
        );
        assert_eq!(
            resolve_effective_bearer_token("http://localhost:8787/v1/pair/offer", None, 8787, fake_local),
            Some("local_root_token_8787".to_string())
        );

        // Custom SSH port-forwards or non-supervised loopback ports MUST NEVER receive local_auth_token!
        assert_eq!(
            resolve_effective_bearer_token("ws://127.0.0.1:18787/ws", None, 8787, fake_local),
            None
        );
        assert_eq!(
            resolve_effective_bearer_token("ws://localhost:9999/ws", None, 8787, fake_local),
            None
        );
        assert_eq!(
            resolve_effective_bearer_token("ws://[::1]:28787/ws", None, 8787, fake_local),
            None
        );
        assert_eq!(
            resolve_effective_bearer_token("ws://127.0.0.1/ws", None, 8787, fake_local),
            None
        );

        // Explicit paired remote deviceToken on an SSH port-forward IS still sent
        assert_eq!(
            resolve_effective_bearer_token(
                "ws://127.0.0.1:18787/ws",
                Some("paired_ssh_device_token"),
                8787,
                fake_local
            ),
            Some("paired_ssh_device_token".to_string())
        );
    }

    #[test]
    fn test_validate_pair_exchange_response_fail_closed_on_missing_pk_or_sid_mismatch() {
        let pinned = Some("HOST_PUB_KEY_EXPECTED_B64".to_string());

        // 1. HTTPS response with ok=true / deviceToken present but missing hostPubKey MUST fail closed!
        let missing_pk_res = PairExchangeResult {
            ok: true,
            device_token: Some("tok_123".into()),
            server_id: Some("srv_expected".into()),
            host_pub_key: None,
            ..Default::default()
        };
        let err1 = validate_pair_exchange_response(
            missing_pk_res,
            "wss://tunnel.example.com/ws".into(),
            &pinned,
            Some("srv_expected"),
        )
        .unwrap_err();
        assert!(err1.contains("Fail-Closed"), "Expected Fail-Closed error, got: {err1}");

        // 2. Blank hostPubKey with non-empty deviceToken MUST also fail closed!
        let blank_pk_res = PairExchangeResult {
            ok: false,
            device_token: Some("tok_123".into()),
            server_id: Some("srv_expected".into()),
            host_pub_key: Some("   ".into()),
            ..Default::default()
        };
        let err2 = validate_pair_exchange_response(
            blank_pk_res,
            "wss://tunnel.example.com/ws".into(),
            &pinned,
            Some("srv_expected"),
        )
        .unwrap_err();
        assert!(err2.contains("Fail-Closed"), "Expected Fail-Closed error, got: {err2}");

        // 3. Mismatched offer.sid vs parsed.server_id MUST fail closed!
        let wrong_sid_res = PairExchangeResult {
            ok: true,
            device_token: Some("tok_123".into()),
            server_id: Some("srv_impostor".into()),
            host_pub_key: Some("HOST_PUB_KEY_EXPECTED_B64".into()),
            ..Default::default()
        };
        let err3 = validate_pair_exchange_response(
            wrong_sid_res,
            "wss://tunnel.example.com/ws".into(),
            &pinned,
            Some("srv_expected"),
        )
        .unwrap_err();
        assert!(err3.contains("Fail-Closed"), "Expected Fail-Closed error, got: {err3}");

        // 4. Matching hostPubKey + matching server_id succeeds
        let valid_res = PairExchangeResult {
            ok: true,
            device_token: Some("tok_123".into()),
            server_id: Some("srv_expected".into()),
            host_pub_key: Some("HOST_PUB_KEY_EXPECTED_B64".into()),
            ..Default::default()
        };
        let (ok_parsed, _, ok_pk) = validate_pair_exchange_response(
            valid_res,
            "wss://tunnel.example.com/ws".into(),
            &pinned,
            Some("srv_expected"),
        )
        .expect("matching pk and sid succeeds");
        assert!(ok_parsed.ok);
        assert_eq!(ok_pk.as_deref(), Some("HOST_PUB_KEY_EXPECTED_B64"));
    }

    #[test]
    fn test_relay_handshake_uses_ephemeral_keypair_when_unpinned_client_kp() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            let host_kp = ClientKeyPair::generate();
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let addr = listener.local_addr().unwrap();
            let host_pub_b64 = host_kp.pub_b64.clone();

            let srv = tokio::spawn(async move {
                for _ in 0..2 {
                    let (tcp, _) = listener.accept().await.unwrap();
                    let mut ws = tokio_tungstenite::accept_async(tcp).await.unwrap();
                    let ready = json!({
                        "type": "relay.ready",
                        "serverId": "srv_relay_ephem",
                        "pubKey": host_pub_b64,
                    });
                    ws.send(Message::Text(ready.to_string().into())).await.unwrap();
                    let _ = ws.close(None).await;
                }
            });

            let relay_url = format!("ws://{addr}/v1/relay/client?serverId=srv_relay_ephem");
            let mut derived_pubs = Vec::new();
            let mut derived_c2s = Vec::new();
            for _ in 0..2 {
                let (ws_stream, _) = tokio_tungstenite::connect_async(&relay_url).await.unwrap();
                let (mut sink, mut read) = ws_stream.split();
                let (sess, sid, hpub) = perform_ws_e2ee_handshake(
                    &relay_url,
                    Some(&host_kp.pub_b64),
                    None,
                    &mut sink,
                    &mut read,
                    "upg_test",
                )
                .await
                .expect("relay handshake ok");
                assert_eq!(sid, "srv_relay_ephem");
                assert_eq!(hpub, host_kp.pub_b64);
                derived_pubs.push(sess.relay_client_pub.expect("relay client pub"));
                derived_c2s.push(sess.c2s_key);
            }
            srv.await.unwrap();
            assert_ne!(
                derived_pubs[0], derived_pubs[1],
                "Active Relay connections must generate a fresh ephemeral X25519 keypair on each reconnect"
            );
            assert_ne!(derived_c2s[0], derived_c2s[1]);
        });
    }

    #[test]
    fn test_poll_pair_status_over_encrypted_ws_pending_approved_and_fail_closed() {
        use chacha20poly1305::aead::{Aead, KeyInit, Payload};
        use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};
        use x25519_dalek::PublicKey;

        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            let host_kp = ClientKeyPair::generate();
            let client_kp = ClientKeyPair::generate();
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let addr = listener.local_addr().unwrap();
            let host_kp_srv = host_kp.clone();

            let srv = tokio::spawn(async move {
                for poll_idx in 0..2 {
                    let (tcp, _) = listener.accept().await.unwrap();
                    let mut ws = tokio_tungstenite::accept_async(tcp).await.unwrap();

                    // 1. Receive e2ee.upgrade
                    let upg_msg = ws.next().await.unwrap().unwrap();
                    let upg_v: Value = serde_json::from_str(&upg_msg.into_text().unwrap()).unwrap();
                    assert_eq!(upg_v["method"].as_str(), Some("e2ee.upgrade"));
                    let upg_id = upg_v["id"].as_str().unwrap().to_string();
                    let cli_pub_b64 = upg_v["params"]["clientPubKey"].as_str().unwrap();
                    let cli_nonce = upg_v["params"]["clientNonce"].as_str().unwrap();
                    let srv_nonce = format!("srv_nonce_{poll_idx}");

                    let raw_cli = STANDARD.decode(cli_pub_b64).unwrap();
                    let mut cli_arr = [0u8; 32];
                    cli_arr.copy_from_slice(&raw_cli);
                    let shared = host_kp_srv.secret.diffie_hellman(&PublicKey::from(cli_arr));
                    let ctx = crate::crypto::session_context("srv_poll_host", cli_nonce, &srv_nonce);
                    let (c2s, s2c, _) = crate::crypto::derive_directional_keys(
                        shared.as_bytes(),
                        &cli_arr,
                        &host_kp_srv.pub_bytes,
                        &ctx,
                    );

                    let upg_resp = json!({
                        "id": upg_id,
                        "type": "rpc.result",
                        "ok": true,
                        "result": {
                            "protocol": "nk-v2",
                            "hostPubKey": host_kp_srv.pub_b64,
                            "serverId": "srv_poll_host",
                            "serverNonce": srv_nonce,
                        }
                    });
                    ws.send(Message::Text(upg_resp.to_string().into())).await.unwrap();

                    // 2. Receive encrypted pair.status
                    let enc_msg = ws.next().await.unwrap().unwrap();
                    let enc_v: Value = serde_json::from_str(&enc_msg.into_text().unwrap()).unwrap();
                    let pkt = STANDARD.decode(enc_v["e2ee2"].as_str().unwrap()).unwrap();
                    let mut seq_le = [0u8; 8];
                    seq_le.copy_from_slice(&pkt[0..8]);
                    let mut nonce = [0u8; 12];
                    nonce[0] = crate::crypto::DIR_CLIENT_TO_SERVER;
                    nonce[4..12].copy_from_slice(&seq_le);
                    let mut aad = [0u8; 9];
                    aad[0] = crate::crypto::DIR_CLIENT_TO_SERVER;
                    aad[1..9].copy_from_slice(&seq_le);
                    let c2s_cipher = ChaCha20Poly1305::new(Key::from_slice(&c2s));
                    let plain = c2s_cipher
                        .decrypt(Nonce::from_slice(&nonce), Payload { msg: &pkt[8..], aad: &aad })
                        .unwrap();
                    let req_v: Value = serde_json::from_slice(&plain).unwrap();
                    assert_eq!(req_v["id"].as_str(), Some("pair_st_1"));
                    assert_eq!(req_v["method"].as_str(), Some("pair.status"));
                    assert_eq!(req_v["params"]["deviceId"].as_str(), Some("linux_dev_1"));
                    assert_eq!(req_v["params"]["approvalCode"].as_str(), Some("884422"));

                    let body = if poll_idx == 0 {
                        // Pending response intentionally omits hostPubKey & pendingApproval (matches milod)
                        json!({
                            "id": "pair_st_1",
                            "type": "rpc.result",
                            "ok": true,
                            "result": {
                                "ok": false,
                                "status": "PENDING"
                            }
                        })
                    } else {
                        json!({
                            "id": "pair_st_1",
                            "type": "rpc.result",
                            "ok": true,
                            "result": {
                                "ok": true,
                                "status": "APPROVED",
                                "deviceId": "linux_dev_1",
                                "deviceToken": "tok_approved_99",
                                "serverId": "srv_poll_host",
                                "hostName": "Office Workstation"
                            }
                        })
                    };
                    let out_seq_le = 1u64.to_le_bytes();
                    let mut out_nonce = [0u8; 12];
                    out_nonce[0] = crate::crypto::DIR_SERVER_TO_CLIENT;
                    out_nonce[4..12].copy_from_slice(&out_seq_le);
                    let mut out_aad = [0u8; 9];
                    out_aad[0] = crate::crypto::DIR_SERVER_TO_CLIENT;
                    out_aad[1..9].copy_from_slice(&out_seq_le);
                    let s2c_cipher = ChaCha20Poly1305::new(Key::from_slice(&s2c));
                    let ct = s2c_cipher
                        .encrypt(
                            Nonce::from_slice(&out_nonce),
                            Payload {
                                msg: &serde_json::to_vec(&body).unwrap(),
                                aad: &out_aad,
                            },
                        )
                        .unwrap();
                    let mut out_pkt = Vec::with_capacity(8 + ct.len());
                    out_pkt.extend_from_slice(&out_seq_le);
                    out_pkt.extend_from_slice(&ct);
                    let out_wire = format!("{{\"e2ee2\":\"{}\"}}", STANDARD.encode(&out_pkt));
                    ws.send(Message::Text(out_wire.into())).await.unwrap();
                }
            });

            let ws_url = format!("ws://{addr}/ws");
            // Poll 1: PENDING -> sets pending_approval = true and backfills host_pub_key from handshake
            let st1 = poll_pair_status_over_encrypted_ws(
                &ws_url,
                Some(&host_kp.pub_b64),
                &client_kp,
                "linux_dev_1",
                "884422",
            )
            .await
            .expect("encrypted pair.status pending");
            assert!(!st1.ok);
            assert!(st1.pending_approval);
            assert_eq!(st1.status.as_deref(), Some("PENDING"));
            assert_eq!(st1.host_pub_key.as_deref(), Some(host_kp.pub_b64.as_str()));

            // Poll 2: APPROVED -> receives deviceToken
            let st2 = poll_pair_status_over_encrypted_ws(
                &ws_url,
                Some(&host_kp.pub_b64),
                &client_kp,
                "linux_dev_1",
                "884422",
            )
            .await
            .expect("encrypted pair.status approved");
            assert!(st2.ok);
            assert_eq!(st2.device_token.as_deref(), Some("tok_approved_99"));
            assert_eq!(st2.host_pub_key.as_deref(), Some(host_kp.pub_b64.as_str()));

            srv.await.unwrap();

            // Fail-closed check on finalize_pair_status_response when pinned_pk mismatches
            let wrong_pk = ClientKeyPair::generate().pub_b64;
            let fc_err = finalize_pair_status_response(st2, Some(&wrong_pk), None).unwrap_err();
            assert!(fc_err.contains("Fail-Closed"));
        });
    }
}
