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

pub struct ClientKeyPair {
    pub secret: StaticSecret,
    pub pub_bytes: [u8; 32],
    pub pub_b64: String,
}

impl ClientKeyPair {
    pub fn generate() -> Self {
        let secret = StaticSecret::random_from_rng(rand::rngs::OsRng);
        let public = PublicKey::from(&secret);
        let pub_bytes = *public.as_bytes();
        let pub_b64 = STANDARD.encode(pub_bytes);
        Self {
            secret,
            pub_bytes,
            pub_b64,
        }
    }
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

/// Active fail-closed nk-v2 E2EE directional session state.
#[derive(Clone)]
pub struct NkV2Session {
    pub c2s_key: [u8; 32],
    pub s2c_key: [u8; 32],
    pub safety_code: String,
    pub send_seq: u64,
    pub recv_window: ReplayWindow,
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
        Ok(Self {
            c2s_key,
            s2c_key,
            safety_code: format_safety_code(code),
            send_seq: 0,
            recv_window: ReplayWindow::default(),
        })
    }

    /// Seals plaintext into `{"e2ee2":"<base64(seq_le(8) || ciphertext || tag(16))>"}`.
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

        let cipher = ChaCha20Poly1305::new(Key::from_slice(&self.c2s_key));
        let ct_and_tag = cipher
            .encrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: plaintext,
                    aad: &aad,
                },
            )
            .map_err(|_| "e2ee2 encrypt failed".to_string())?;

        let mut packet = Vec::with_capacity(8 + ct_and_tag.len());
        packet.extend_from_slice(&seq_le);
        packet.extend_from_slice(&ct_and_tag);

        Ok(format!("{{\"e2ee2\":\"{}\"}}", STANDARD.encode(&packet)))
    }

    /// Opens an incoming `{"e2ee2":"..."}` frame with fail-closed AEAD + replay protection.
    pub fn open_frame(&mut self, wire_text: &str) -> Result<Vec<u8>, String> {
        let trimmed = wire_text.trim();
        let b64 = if trimmed.starts_with("{\"e2ee2\":\"") && trimmed.ends_with("\"}") {
            &trimmed[10..trimmed.len() - 2]
        } else {
            #[derive(Deserialize)]
            struct BoxEnv {
                e2ee2: Option<String>,
            }
            let parsed: BoxEnv = serde_json::from_str(trimmed)
                .map_err(|_| "plaintext or malformed frame on nk-v2 socket".to_string())?;
            return match parsed.e2ee2 {
                Some(v) => self.open_b64_packet(&v),
                None => Err("missing e2ee2 payload on nk-v2 socket".to_string()),
            };
        };
        self.open_b64_packet(b64)
    }

    fn open_b64_packet(&mut self, b64: &str) -> Result<Vec<u8>, String> {
        let packet = STANDARD
            .decode(b64.trim())
            .map_err(|_| "invalid e2ee2 base64".to_string())?;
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

        let cipher = ChaCha20Poly1305::new(Key::from_slice(&self.s2c_key));
        let plain = cipher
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

    pub fn decode_uri(input: &str, reject_expired: bool) -> Result<Self, String> {
        let trimmed = input.trim();
        if trimmed.is_empty() {
            return Err(t("空配对链接", "Empty pairing link").into());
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
        assert_eq!(decoded.n.as_deref(), Some("Demo-Ubuntu"));
    }
}
