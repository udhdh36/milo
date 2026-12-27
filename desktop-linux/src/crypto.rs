use crate::i18n::t;
use base64::engine::general_purpose::{STANDARD, STANDARD_NO_PAD, URL_SAFE, URL_SAFE_NO_PAD};
use base64::Engine;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};
use hmac::{Hmac, Mac};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use x25519_dalek::{PublicKey, StaticSecret};

type HmacSha256 = Hmac<Sha256>;

pub const DIR_CLIENT_TO_SERVER: u8 = 1;
pub const DIR_SERVER_TO_CLIENT: u8 = 2;

/// Zero-allocation 64-packet sliding-window replay filter.
/// Bit-exact match with daemon/internal/crypto/session.go ReplayWindow.
#[derive(Debug, Default, Clone)]
pub struct ReplayWindow {
    pub max_seq: u64,
    pub bitmap: u64,
}

impl ReplayWindow {
    pub fn check(&self, seq: u64) -> bool {
        if seq == 0 {
            return false;
        }
        if seq > self.max_seq {
            return true;
        }
        let diff = self.max_seq - seq;
        if diff >= 64 {
            return false;
        }
        ((self.bitmap >> diff) & 1) == 0
    }

    pub fn commit(&mut self, seq: u64) {
        if seq == 0 {
            return;
        }
        if seq > self.max_seq {
            let shift = seq - self.max_seq;
            if shift >= 64 {
                self.bitmap = 1;
            } else {
                self.bitmap = (self.bitmap << shift) | 1;
            }
            self.max_seq = seq;
            return;
        }
        let diff = self.max_seq - seq;
        if diff < 64 {
            self.bitmap |= 1u64 << diff;
        }
    }
}

pub fn random_nonce_b64url(byte_count: usize) -> String {
    let mut bytes = vec![0u8; byte_count.max(16)];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    URL_SAFE_NO_PAD.encode(&bytes)
}

#[derive(Clone)]
pub struct ClientKeyPair {
    pub secret: StaticSecret,
    pub pub_bytes: [u8; 32],
    pub pub_b64: String,
}

impl ClientKeyPair {
    pub fn generate() -> Self {
        let secret = StaticSecret::random_from_rng(rand::rngs::OsRng);
        Self::from_secret(secret)
    }

    fn from_secret(secret: StaticSecret) -> Self {
        let public = PublicKey::from(&secret);
        let pub_bytes = *public.as_bytes();
        let pub_b64 = STANDARD.encode(pub_bytes);
        Self {
            secret,
            pub_bytes,
            pub_b64,
        }
    }

    /// Loads the persistent client X25519 identity keypair from `~/.config/milo/client_x25519.key`
    /// (mode 0600), generating and persisting it on first run so Relay v2 and paired device records
    /// always share the exact same client public key.
    pub fn load_or_generate() -> Self {
        #[cfg(test)]
        {
            return Self::generate();
        }
        #[cfg(not(test))]
        {
            static CACHED_IDENTITY_KP: std::sync::OnceLock<ClientKeyPair> =
                std::sync::OnceLock::new();
            CACHED_IDENTITY_KP
                .get_or_init(|| {
                    let path = client_identity_key_path();
                    if let Ok(raw) = std::fs::read_to_string(&path) {
                        if let Ok(bytes) = STANDARD.decode(raw.trim()) {
                            if bytes.len() == 32 {
                                let mut arr = [0u8; 32];
                                arr.copy_from_slice(&bytes);
                                return Self::from_secret(StaticSecret::from(arr));
                            }
                        }
                    }
                    let kp = Self::generate();
                    if let Some(parent) = path.parent() {
                        let _ = std::fs::create_dir_all(parent);
                    }
                    let encoded = STANDARD.encode(kp.secret.to_bytes());
                    let tmp = path.with_extension("key.tmp");
                    #[cfg(unix)]
                    {
                        use std::io::Write;
                        use std::os::unix::fs::OpenOptionsExt;
                        if let Ok(mut f) = std::fs::OpenOptions::new()
                            .write(true)
                            .create(true)
                            .truncate(true)
                            .mode(0o600)
                            .open(&tmp)
                        {
                            if f.write_all(encoded.as_bytes()).is_ok() {
                                let _ = f.sync_all();
                                let _ = std::fs::rename(&tmp, &path);
                            }
                        }
                    }
                    #[cfg(not(unix))]
                    {
                        let _ = std::fs::write(&path, encoded.as_bytes());
                    }
                    kp
                })
                .clone()
        }
    }
}

#[cfg(not(test))]
fn client_identity_key_path() -> std::path::PathBuf {
    let base = dirs::config_dir().unwrap_or_else(|| {
        dirs::home_dir()
            .unwrap_or_else(|| std::path::PathBuf::from("/tmp"))
            .join(".config")
    });
    base.join("milo").join("client_x25519.key")
}

pub fn session_context(server_id: &str, client_nonce: &str, server_nonce: &str) -> String {
    let cn = client_nonce.trim();
    let sn = server_nonce.trim();
    if !cn.is_empty() && !sn.is_empty() {
        format!("{server_id}|{cn}|{sn}")
    } else {
        server_id.to_string()
    }
}

/// Derives directional keys `(c2s, s2c, safety_code)` bit-for-bit identical to
/// `daemon/internal/crypto/session.go` `DeriveDirectionalKeysFromShared`.
pub fn derive_directional_keys(
    raw_shared: &[u8; 32],
    client_pub: &[u8; 32],
    host_pub: &[u8; 32],
    ctx_id: &str,
) -> ([u8; 32], [u8; 32], u32) {
    let mut h = Sha256::new();
    h.update(b"milo-nk-v2|");
    h.update(ctx_id.as_bytes());
    h.update(b"|");
    h.update(client_pub);
    h.update(host_pub);
    let th = h.finalize();

    let mut prk_mac =
        <HmacSha256 as hmac::Mac>::new_from_slice(&th).expect("HMAC accepts any key size");
    prk_mac.update(raw_shared);
    let prk = prk_mac.finalize().into_bytes();

    let derive = |label: &[u8]| -> [u8; 32] {
        let mut m =
            <HmacSha256 as hmac::Mac>::new_from_slice(&prk).expect("HMAC accepts any key size");
        m.update(label);
        let sum = m.finalize().into_bytes();
        let mut out = [0u8; 32];
        out.copy_from_slice(&sum);
        out
    };

    let c2s = derive(&[b'c', b'2', b's', 0x01]);
    let s2c = derive(&[b's', b'2', b'c', 0x01]);
    let fp = derive(&[b'f', b'p', 0x01]);
    let safety_code = u32::from_le_bytes([fp[0], fp[1], fp[2], fp[3]]) % 1_000_000;
    (c2s, s2c, safety_code)
}

pub fn format_safety_code(code: u32) -> String {
    let c = code % 1_000_000;
    format!("{:03}-{:03}", c / 1000, c % 1000)
}

/// Generates a strictly advancing non-zero starting `send_seq` for Relay v2 sessions from
/// `((unix_millis as u64) << 16)` with a static `AtomicU64` floor (+256 guard band per handshake)
/// so rapid sub-millisecond static-key handshakes never overlap sequence counters.
pub fn next_relay_send_seq_seed() -> u64 {
    static LAST_RELAY_SEQ_FLOOR: std::sync::atomic::AtomicU64 =
        std::sync::atomic::AtomicU64::new(0);
    const STEP_PER_HANDSHAKE: u64 = 256;
    let now_ms = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(1)
        .max(1);
    let candidate = now_ms << 16;
    let mut prev = LAST_RELAY_SEQ_FLOOR.load(std::sync::atomic::Ordering::Relaxed);
    loop {
        let next = candidate.max(prev.saturating_add(STEP_PER_HANDSHAKE));
        match LAST_RELAY_SEQ_FLOOR.compare_exchange_weak(
            prev,
            next,
            std::sync::atomic::Ordering::SeqCst,
            std::sync::atomic::Ordering::Relaxed,
        ) {
            Ok(_) => return next,
            Err(actual) => prev = actual,
        }
    }
}

/// Active fail-closed nk-v2 E2EE directional session state (direct WS or Relay v2).
#[derive(Clone)]
pub struct NkV2Session {
    pub c2s_key: [u8; 32],
    pub s2c_key: [u8; 32],
    c2s_cipher: ChaCha20Poly1305,
    s2c_cipher: ChaCha20Poly1305,
    pub safety_code: String,
    pub send_seq: u64,
    pub recv_window: ReplayWindow,
    pub relay_client_pub: Option<[u8; 32]>,
}

impl NkV2Session {
    pub fn from_handshake(
        client_kp: &ClientKeyPair,
        host_pub_b64: &str,
        server_id: &str,
        client_nonce: &str,
        server_nonce: &str,
    ) -> Result<Self, String> {
        let raw_host = STANDARD
            .decode(host_pub_b64.trim())
            .map_err(|e| format!("invalid host pubkey base64: {e}"))?;
        if raw_host.len() != 32 {
            return Err(format!("invalid host pubkey length: {}", raw_host.len()));
        }
        let mut host_pub_arr = [0u8; 32];
        host_pub_arr.copy_from_slice(&raw_host);
        let peer_pub = PublicKey::from(host_pub_arr);
        let shared = client_kp.secret.diffie_hellman(&peer_pub);
        let shared_bytes = shared.as_bytes();
        // Reject low-order all-zero shared secret (RFC 7748)
        if shared_bytes.iter().all(|&b| b == 0) {
            return Err("low-order x25519 public key rejected".into());
        }
        let ctx_id = session_context(server_id, client_nonce, server_nonce);
        let (c2s_key, s2c_key, code) =
            derive_directional_keys(shared_bytes, &client_kp.pub_bytes, &host_pub_arr, &ctx_id);
        let c2s_cipher = ChaCha20Poly1305::new(Key::from_slice(&c2s_key));
        let s2c_cipher = ChaCha20Poly1305::new(Key::from_slice(&s2c_key));
        Ok(Self {
            c2s_key,
            s2c_key,
            c2s_cipher,
            s2c_cipher,
            safety_code: format_safety_code(code),
            send_seq: 0,
            recv_window: ReplayWindow::default(),
            relay_client_pub: None,
        })
    }

    /// Rekeys directional session keys and refreshes pre-initialized AEAD ciphers + replay counters.
    #[allow(dead_code)]
    pub fn rekey(&mut self, new_c2s_key: [u8; 32], new_s2c_key: [u8; 32]) {
        self.c2s_key = new_c2s_key;
        self.s2c_key = new_s2c_key;
        self.c2s_cipher = ChaCha20Poly1305::new(Key::from_slice(&self.c2s_key));
        self.s2c_cipher = ChaCha20Poly1305::new(Key::from_slice(&self.s2c_key));
        self.send_seq = 0;
        self.recv_window = ReplayWindow::default();
    }

    /// Derives a Relay v2 directional E2EE session (matching daemon `DeriveDirectionalSessionAsHost`).
    /// Seeds `send_seq` from monotonic wall-clock epoch `((unix_millis as u64) << 16)` with an
    /// `AtomicU64` floor so even static-identity Relay handshakes (`pair.exchange` / `pair.status`)
    /// never reuse a ChaCha20-Poly1305 `(key, nonce)` pair across rapid or multi-process calls.
    pub fn from_relay_handshake(
        client_kp: &ClientKeyPair,
        host_pub_b64: &str,
        server_id: &str,
    ) -> Result<Self, String> {
        let mut sess = Self::from_handshake(client_kp, host_pub_b64, server_id, "", "")?;
        sess.relay_client_pub = Some(client_kp.pub_bytes);
        sess.send_seq = next_relay_send_seq_seed();
        Ok(sess)
    }

    /// Seals plaintext into `{"e2ee2":"..."}` (direct) or `{"type":"relay.msg2","payload":"..."}` (relay).
    pub fn seal_frame(&mut self, plaintext: &[u8]) -> Result<String, String> {
        self.send_seq = self
            .send_seq
            .checked_add(1)
            .ok_or_else(|| "send seq overflow".to_string())?;
        let seq = self.send_seq;
        let seq_le = seq.to_le_bytes();

        let mut nonce_bytes = [0u8; 12];
        nonce_bytes[0] = DIR_CLIENT_TO_SERVER;
        nonce_bytes[4..12].copy_from_slice(&seq_le);

        let mut aad = [0u8; 9];
        aad[0] = DIR_CLIENT_TO_SERVER;
        aad[1..9].copy_from_slice(&seq_le);

        let ct_and_tag = self
            .c2s_cipher
            .encrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: plaintext,
                    aad: &aad,
                },
            )
            .map_err(|_| "e2ee2 encrypt failed".to_string())?;

        if let Some(cli_pub) = self.relay_client_pub {
            let mut packet = Vec::with_capacity(32 + 8 + ct_and_tag.len());
            packet.extend_from_slice(&cli_pub);
            packet.extend_from_slice(&seq_le);
            packet.extend_from_slice(&ct_and_tag);
            return Ok(format!(
                "{{\"type\":\"relay.msg2\",\"payload\":\"{}\"}}",
                STANDARD.encode(&packet)
            ));
        }

        let mut packet = Vec::with_capacity(8 + ct_and_tag.len());
        packet.extend_from_slice(&seq_le);
        packet.extend_from_slice(&ct_and_tag);

        Ok(format!("{{\"e2ee2\":\"{}\"}}", STANDARD.encode(&packet)))
    }

    /// Opens an incoming `{"e2ee2":"..."}` or `{"type":"relay.msg2","payload":"..."}` frame with fail-closed AEAD + replay protection.
    pub fn open_frame(&mut self, wire_text: &str) -> Result<Vec<u8>, String> {
        let trimmed = wire_text.trim();
        if self.relay_client_pub.is_some() {
            #[derive(Deserialize)]
            struct RelayEnv {
                #[serde(default, rename = "type")]
                kind: String,
                #[serde(default)]
                payload: Option<String>,
                #[serde(default)]
                error: Option<String>,
            }
            let parsed: RelayEnv = serde_json::from_str(trimmed)
                .map_err(|_| "malformed relay frame on nk-v2 socket".to_string())?;
            if parsed.kind == "relay.msg2" {
                let p = parsed
                    .payload
                    .ok_or_else(|| "missing relay.msg2 payload".to_string())?;
                return self.open_b64_packet(&p);
            }
            let detail = parsed.error.unwrap_or_else(|| parsed.kind.clone());
            return Err(format!("relay control/error frame: {detail}"));
        }

        // Fast path with safe bounds check (min length 12 for `{"e2ee2":""}` and no interior quotes).
        if trimmed.len() >= 12
            && trimmed.starts_with("{\"e2ee2\":\"")
            && trimmed.ends_with("\"}")
        {
            let inner = &trimmed[10..trimmed.len() - 2];
            if !inner.contains('"') {
                return self.open_b64_packet(inner);
            }
        }
        #[derive(Deserialize)]
        struct BoxEnv {
            e2ee2: Option<String>,
        }
        let parsed: BoxEnv = serde_json::from_str(trimmed)
            .map_err(|_| "plaintext or malformed frame on nk-v2 socket".to_string())?;
        match parsed.e2ee2 {
            Some(v) => self.open_b64_packet(&v),
            None => Err("missing e2ee2 payload on nk-v2 socket".to_string()),
        }
    }

    fn open_b64_packet(&mut self, b64: &str) -> Result<Vec<u8>, String> {
        let packet = STANDARD
            .decode(b64.trim())
            .map_err(|_| "invalid e2ee2 base64".to_string())?;
        self.open_raw_packet(&packet)
    }

    /// Opens a raw binary NK-v2 frame `[8B seq LE][ciphertext + 16B Poly1305 tag]` directly without Base64.
    pub fn open_raw_packet(&mut self, packet: &[u8]) -> Result<Vec<u8>, String> {
        if packet.len() < 24 {
            return Err("e2ee2 packet too short".to_string());
        }
        let mut seq_le = [0u8; 8];
        seq_le.copy_from_slice(&packet[0..8]);
        let seq = u64::from_le_bytes(seq_le);
        if !self.recv_window.check(seq) {
            return Err("e2ee2 replayed or zero sequence number".to_string());
        }

        let mut nonce_bytes = [0u8; 12];
        nonce_bytes[0] = DIR_SERVER_TO_CLIENT;
        nonce_bytes[4..12].copy_from_slice(&seq_le);

        let mut aad = [0u8; 9];
        aad[0] = DIR_SERVER_TO_CLIENT;
        aad[1..9].copy_from_slice(&seq_le);

        let plain = self
            .s2c_cipher
            .decrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: &packet[8..],
                    aad: &aad,
                },
            )
            .map_err(|_| "e2ee2 AEAD authentication failed".to_string())?;

        self.recv_window.commit(seq);
        Ok(plain)
    }
}

/// Self-contained pairing offer embedded in `milo://pair#offer=<base64url>`.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct PairingOffer {
    #[serde(default)]
    pub v: i32,
    #[serde(default)]
    pub sid: String,
    #[serde(default)]
    pub n: Option<String>,
    #[serde(default)]
    pub os: Option<String>,
    #[serde(default)]
    pub pk: String,
    #[serde(default)]
    pub ot: Option<String>,
    #[serde(default)]
    pub exp: Option<i64>,
    #[serde(default)]
    pub ep: Option<Vec<String>>,
    #[serde(default)]
    pub ts: Option<Vec<String>>,
    #[serde(default)]
    pub tu: Option<String>,
    #[serde(default)]
    pub ru: Option<String>,
}

impl PairingOffer {
    pub fn is_expired(&self) -> bool {
        if let Some(exp) = self.exp {
            if exp > 0 {
                let now = chrono::Utc::now().timestamp();
                return now >= exp;
            }
        }
        false
    }

    pub fn all_candidate_endpoints(&self) -> Vec<String> {
        let mut out: Vec<String> = Vec::new();
        let mut push_unique = |raw: &str| {
            let trimmed = raw.trim();
            if trimmed.is_empty() {
                return;
            }
            if !out.iter().any(|existing| existing == trimmed) {
                out.push(trimmed.to_string());
            }
        };
        if let Some(ref ts) = self.ts {
            for u in ts {
                push_unique(u);
            }
        }
        if let Some(ref ep) = self.ep {
            for u in ep {
                push_unique(u);
            }
        }
        if let Some(ref tu) = self.tu {
            push_unique(tu);
        }
        if let Some(ref ru) = self.ru {
            push_unique(ru);
        }
        out
    }

    pub fn is_offer_uri(input: &str) -> bool {
        let trimmed = input.trim();
        if trimmed.is_empty() {
            return false;
        }
        let lower = trimmed.to_ascii_lowercase();
        if let Some(rest) = lower.strip_prefix("milo://") {
            if !rest.starts_with("pair") {
                return false;
            }
            return match rest.as_bytes().get(4).copied() {
                None => true,
                Some(b'#' | b'?' | b'/') => true,
                _ => false,
            };
        }
        lower.contains("#offer=")
            || lower.contains("?offer=")
            || lower.contains("&offer=")
            || lower.starts_with("offer=")
    }

    pub fn decode_uri(input: &str, reject_expired: bool) -> Result<Self, String> {
        let trimmed = input.trim();
        if trimmed.is_empty() {
            return Err(t("空配对链接", "Empty pairing link").into());
        }
        if trimmed.to_ascii_lowercase().starts_with("milo://") && !Self::is_offer_uri(trimmed) {
            return Err(t("非配对链接", "Not a pairing link").into());
        }
        let mut encoded = if let Some(idx) = trimmed.find("#offer=") {
            &trimmed[idx + 7..]
        } else if let Some(idx) = trimmed.find("offer=") {
            &trimmed[idx + 6..]
        } else {
            trimmed
        };
        if let Some(amp) = encoded.find('&') {
            encoded = &encoded[..amp];
        }
        let encoded = encoded.trim();
        let raw = URL_SAFE_NO_PAD
            .decode(encoded)
            .or_else(|_| URL_SAFE.decode(encoded))
            .or_else(|_| STANDARD_NO_PAD.decode(encoded))
            .or_else(|_| STANDARD.decode(encoded))
            .map_err(|_| {
                t(
                    "配对链接 Base64 解码失败",
                    "Failed to decode pairing link Base64",
                )
                .to_string()
            })?;
        let offer: PairingOffer = serde_json::from_slice(&raw).map_err(|_| {
            t("配对链接 JSON 格式无效", "Invalid pairing link JSON").to_string()
        })?;
        if offer.sid.is_empty() || offer.pk.is_empty() {
            return Err(t(
                "配对链接缺少宿主机 ID 或公钥",
                "Pairing link missing host ID or public key",
            )
            .into());
        }
        if reject_expired && offer.is_expired() {
            return Err(t(
                "配对链接已过期（10 分钟有效期），请刷新宿主机二维码",
                "Pairing link expired (10-minute validity). Refresh the host QR code.",
            )
            .into());
        }
        Ok(offer)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_nk_v2_directional_seal_and_open_and_replay_reject() {
        let client_kp = ClientKeyPair::generate();
        let host_kp = ClientKeyPair::generate();

        let server_id = "srv_test_ubuntu";
        let cn = "client-nonce-abc";
        let sn = "server-nonce-xyz";

        // Client derives session
        let mut cli_sess =
            NkV2Session::from_handshake(&client_kp, &host_kp.pub_b64, server_id, cn, sn)
                .expect("client handshake");

        // Host derives mirror session
        let peer_cli = PublicKey::from(client_kp.pub_bytes);
        let shared = host_kp.secret.diffie_hellman(&peer_cli);
        let ctx_id = session_context(server_id, cn, sn);
        let (c2s, s2c, code) = derive_directional_keys(
            shared.as_bytes(),
            &client_kp.pub_bytes,
            &host_kp.pub_bytes,
            &ctx_id,
        );

        assert_eq!(cli_sess.c2s_key, c2s);
        assert_eq!(cli_sess.s2c_key, s2c);
        assert_eq!(cli_sess.safety_code, format_safety_code(code));

        // Seal manually with DIR_SERVER_TO_CLIENT to test client open_frame
        let seq = 1u64;
        let seq_le = seq.to_le_bytes();
        let mut nonce = [0u8; 12];
        nonce[0] = DIR_SERVER_TO_CLIENT;
        nonce[4..12].copy_from_slice(&seq_le);
        let mut aad = [0u8; 9];
        aad[0] = DIR_SERVER_TO_CLIENT;
        aad[1..9].copy_from_slice(&seq_le);
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&s2c));
        let payload = b"{\"type\":\"sync.snapshot\",\"ok\":true}";
        let ct = cipher
            .encrypt(Nonce::from_slice(&nonce), Payload { msg: payload, aad: &aad })
            .unwrap();
        let mut pkt = Vec::new();
        pkt.extend_from_slice(&seq_le);
        pkt.extend_from_slice(&ct);
        let wire = format!("{{\"e2ee2\":\"{}\"}}", STANDARD.encode(&pkt));

        let opened = cli_sess.open_frame(&wire).expect("decrypt valid s2c");
        assert_eq!(opened, payload);

        // Replay must fail closed!
        assert!(cli_sess.open_frame(&wire).is_err());

        // Plaintext on nk-v2 must fail closed!
        assert!(cli_sess.open_frame("{\"type\":\"pong\"}").is_err());

        // Client sealing c2s must increment seq
        let f1 = cli_sess.seal_frame(b"{\"method\":\"hello\"}").unwrap();
        let f2 = cli_sess.seal_frame(b"{\"method\":\"ping\"}").unwrap();
        assert_ne!(f1, f2);
        assert_eq!(cli_sess.send_seq, 2);
    }

    #[test]
    fn test_pairing_offer_decode() {
        let offer = PairingOffer {
            v: 2,
            sid: "srv_123".into(),
            n: Some("Demo-Ubuntu".into()),
            os: Some("LINUX".into()),
            pk: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=".into(),
            ot: Some("9999999999.deadbeef".into()),
            exp: Some(chrono::Utc::now().timestamp() + 600),
            ep: Some(vec!["ws://100.64.0.22:8787/ws".into()]),
            ts: None,
            tu: None,
            ru: None,
        };
        let uri = format!(
            "milo://pair#offer={}",
            URL_SAFE_NO_PAD.encode(serde_json::to_vec(&offer).unwrap())
        );
        let decoded = PairingOffer::decode_uri(&uri, true).unwrap();
        assert_eq!(decoded.sid, "srv_123");
        assert!(PairingOffer::is_offer_uri(&uri));
        assert!(!PairingOffer::is_offer_uri("milo://notify/bot/x_agent?kind=bot_reply"));
        assert!(PairingOffer::decode_uri("milo://notify/bot/x_agent?kind=bot_reply", false).is_err());
        assert_eq!(decoded.n.as_deref(), Some("Demo-Ubuntu"));
    }

    #[test]
    fn test_open_frame_handles_short_malformed_and_extra_json_without_panic() {
        let client_kp = ClientKeyPair::generate();
        let host_kp = ClientKeyPair::generate();
        let mut sess = NkV2Session::from_handshake(
            &client_kp,
            &host_kp.pub_b64,
            "srv_1",
            "cn",
            "sn",
        )
        .unwrap();
        // 11-byte frame that starts with `{"e2ee2":"` and ends with `"}` must NEVER panic!
        assert!(sess.open_frame("{\"e2ee2\":\"}").is_err());
        assert!(sess.open_frame("{\"e2ee2\":\"\"}").is_err());

        // Frame with extra JSON field must still decrypt cleanly via JSON fallback.
        let seq_le = 1u64.to_le_bytes();
        let mut nonce = [0u8; 12];
        nonce[0] = DIR_SERVER_TO_CLIENT;
        nonce[4..12].copy_from_slice(&seq_le);
        let mut aad = [0u8; 9];
        aad[0] = DIR_SERVER_TO_CLIENT;
        aad[1..9].copy_from_slice(&seq_le);
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&sess.s2c_key));
        let ct = cipher
            .encrypt(Nonce::from_slice(&nonce), Payload { msg: b"ok", aad: &aad })
            .unwrap();
        let mut pkt = Vec::new();
        pkt.extend_from_slice(&seq_le);
        pkt.extend_from_slice(&ct);
        let wire = format!(
            "{{\"e2ee2\":\"{}\",\"v\":\"2\"}}",
            STANDARD.encode(&pkt)
        );
        assert_eq!(sess.open_frame(&wire).unwrap(), b"ok");
    }

    #[test]
    fn test_relay_v2_seal_and_open_roundtrip() {
        let client_kp = ClientKeyPair::generate();
        let host_kp = ClientKeyPair::generate();
        let mut cli = NkV2Session::from_relay_handshake(
            &client_kp,
            &host_kp.pub_b64,
            "srv_relay_1",
        )
        .unwrap();
        let frame = cli.seal_frame(b"{\"method\":\"ping\"}").unwrap();
        let parsed: serde_json::Value = serde_json::from_str(&frame).unwrap();
        assert_eq!(parsed.get("type").and_then(|v| v.as_str()), Some("relay.msg2"));
        let payload = STANDARD
            .decode(parsed.get("payload").and_then(|v| v.as_str()).unwrap())
            .unwrap();
        assert_eq!(&payload[0..32], &client_kp.pub_bytes);

        // Simulate host response wrapped in relay.msg2 (no 32-byte pubkey prefix)
        let seq_le = 1u64.to_le_bytes();
        let mut nonce = [0u8; 12];
        nonce[0] = DIR_SERVER_TO_CLIENT;
        nonce[4..12].copy_from_slice(&seq_le);
        let mut aad = [0u8; 9];
        aad[0] = DIR_SERVER_TO_CLIENT;
        aad[1..9].copy_from_slice(&seq_le);
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&cli.s2c_key));
        let ct = cipher
            .encrypt(Nonce::from_slice(&nonce), Payload { msg: b"{\"ok\":true}", aad: &aad })
            .unwrap();
        let mut pkt = Vec::new();
        pkt.extend_from_slice(&seq_le);
        pkt.extend_from_slice(&ct);
        let resp_wire = format!(
            "{{\"type\":\"relay.msg2\",\"payload\":\"{}\"}}",
            STANDARD.encode(&pkt)
        );
        assert_eq!(cli.open_frame(&resp_wire).unwrap(), b"{\"ok\":true}");
    }

    #[test]
    fn test_nk_v2_preinit_cipher_encrypt_decrypt_and_rekey_parity() {
        let client_kp = ClientKeyPair::generate();
        let host_kp = ClientKeyPair::generate();
        let mut sess = NkV2Session::from_handshake(
            &client_kp,
            &host_kp.pub_b64,
            "srv_rekey",
            "cn_1",
            "sn_1",
        )
        .unwrap();

        let seal_as_host = |key: &[u8; 32], seq: u64, msg: &[u8]| -> String {
            let seq_le = seq.to_le_bytes();
            let mut nonce = [0u8; 12];
            nonce[0] = DIR_SERVER_TO_CLIENT;
            nonce[4..12].copy_from_slice(&seq_le);
            let mut aad = [0u8; 9];
            aad[0] = DIR_SERVER_TO_CLIENT;
            aad[1..9].copy_from_slice(&seq_le);
            let cipher = ChaCha20Poly1305::new(Key::from_slice(key));
            let ct = cipher
                .encrypt(Nonce::from_slice(&nonce), Payload { msg, aad: &aad })
                .unwrap();
            let mut pkt = Vec::with_capacity(8 + ct.len());
            pkt.extend_from_slice(&seq_le);
            pkt.extend_from_slice(&ct);
            format!("{{\"e2ee2\":\"{}\"}}", STANDARD.encode(&pkt))
        };

        let open_as_host = |key: &[u8; 32], wire: &str| -> (u64, Vec<u8>) {
            let v: serde_json::Value = serde_json::from_str(wire).unwrap();
            let raw = STANDARD.decode(v["e2ee2"].as_str().unwrap()).unwrap();
            let mut seq_le = [0u8; 8];
            seq_le.copy_from_slice(&raw[0..8]);
            let seq = u64::from_le_bytes(seq_le);
            let mut nonce = [0u8; 12];
            nonce[0] = DIR_CLIENT_TO_SERVER;
            nonce[4..12].copy_from_slice(&seq_le);
            let mut aad = [0u8; 9];
            aad[0] = DIR_CLIENT_TO_SERVER;
            aad[1..9].copy_from_slice(&seq_le);
            let cipher = ChaCha20Poly1305::new(Key::from_slice(key));
            let plain = cipher
                .decrypt(
                    Nonce::from_slice(&nonce),
                    Payload {
                        msg: &raw[8..],
                        aad: &aad,
                    },
                )
                .unwrap();
            (seq, plain)
        };

        // Encrypt & decrypt multiple frames using pre-initialized ciphers
        let old_c2s = sess.c2s_key;
        let old_s2c = sess.s2c_key;
        for i in 1..=5u64 {
            let msg = format!("{{\"i\":{i}}}");
            let wire_out = sess.seal_frame(msg.as_bytes()).unwrap();
            let (seq, plain_out) = open_as_host(&old_c2s, &wire_out);
            assert_eq!(seq, i);
            assert_eq!(plain_out, msg.as_bytes());

            let wire_in = seal_as_host(&old_s2c, i, msg.as_bytes());
            let plain_in = sess.open_frame(&wire_in).unwrap();
            assert_eq!(plain_in, msg.as_bytes());
        }

        // Rekey to new directional keys: pre-initialized ciphers MUST switch atomically
        let new_c2s = [0x42u8; 32];
        let new_s2c = [0x7Au8; 32];
        sess.rekey(new_c2s, new_s2c);
        assert_eq!(sess.send_seq, 0);

        // Old s2c ciphertext MUST fail authentication after rekey
        let stale_in = seal_as_host(&old_s2c, 1, b"stale");
        assert!(sess.open_frame(&stale_in).is_err());

        // New keys MUST encrypt/decrypt cleanly starting at seq 1
        let wire_out_new = sess.seal_frame(b"after-rekey").unwrap();
        let (seq_new, plain_new) = open_as_host(&new_c2s, &wire_out_new);
        assert_eq!(seq_new, 1);
        assert_eq!(plain_new, b"after-rekey");

        let wire_in_new = seal_as_host(&new_s2c, 1, b"hello-rekey");
        assert_eq!(sess.open_frame(&wire_in_new).unwrap(), b"hello-rekey");
    }

    #[test]
    fn test_relay_handshake_monotonic_epoch_seq_prevents_nonce_reuse() {
        let static_cli_kp = ClientKeyPair::generate();
        let host_kp = ClientKeyPair::generate();
        let mut host_replay_win = ReplayWindow::default();

        let mut sess1 = NkV2Session::from_relay_handshake(
            &static_cli_kp,
            &host_kp.pub_b64,
            "srv_relay_static",
        )
        .unwrap();
        let mut sess2 = NkV2Session::from_relay_handshake(
            &static_cli_kp,
            &host_kp.pub_b64,
            "srv_relay_static",
        )
        .unwrap();

        assert!(sess1.send_seq > (1_700_000_000_000u64 << 16));
        assert!(
            sess2.send_seq >= sess1.send_seq + 256,
            "Rapid sub-millisecond Relay handshakes must strictly advance send_seq floor"
        );

        let f1 = sess1.seal_frame(b"{\"method\":\"pair.status\"}").unwrap();
        let f2 = sess2.seal_frame(b"{\"method\":\"pair.status\"}").unwrap();
        assert_ne!(
            f1, f2,
            "Identical plaintext across static-key Relay handshakes must never reuse nonce/packet"
        );

        for wire in [&f1, &f2] {
            let v: serde_json::Value = serde_json::from_str(wire).unwrap();
            let pkt = STANDARD.decode(v["payload"].as_str().unwrap()).unwrap();
            assert_eq!(&pkt[0..32], &static_cli_kp.pub_bytes);
            let mut seq_le = [0u8; 8];
            seq_le.copy_from_slice(&pkt[32..40]);
            let seq = u64::from_le_bytes(seq_le);
            assert!(host_replay_win.check(seq), "Host ReplayWindow must accept advancing epoch seq");
            host_replay_win.commit(seq);
        }
    }
}
