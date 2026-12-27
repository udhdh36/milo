package com.nexusai.app.runtime

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

enum class SshAuthKind(val label: String) {
    PASSWORD("密码"),
    PRIVATE_KEY("私钥"),
}

data class ParsedSshTarget(
    val user: String,
    val host: String,
    val port: Int = 22,
) {
    val hostPortKey: String get() = "$host:$port"
    val displayLabel: String get() = if (port == 22) "$user@$host" else "$user@$host:$port"
}

data class SshTunnelConfig(
    val target: String,
    val authKind: SshAuthKind = SshAuthKind.PASSWORD,
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = "",
    val remotePort: Int = 8787,
)

data class SshTunnelResult(
    val ok: Boolean,
    val localWsUrl: String = "",
    val localPort: Int = 0,
    val targetLabel: String = "",
    val fingerprint: String = "",
    val localAuthToken: String = "",
    val hostKeyMismatch: Boolean = false,
    val error: String = "",
)

/**
 * Manages an encrypted local SSH port-forward tunnel (127.0.0.1:<ephemeral> -> 127.0.0.1:<remotePort>)
 * so Milo Android can reach remote Mac/Linux hosts exposing only port 22.
 *
 * Security invariants:
 * - Credentials & TOFU SSH host key fingerprints are encrypted at rest via Android Keystore AES/GCM.
 * - Host keys use Trust-On-First-Use (TOFU) pinning; any subsequent host key change is rejected (MITM defense).
 * - Milo traffic inside the SSH tunnel still runs full Noise_NK v2 E2EE + device token auth.
 */
object MiloSshTunnelManager {

    private const val PREF_SSH_CONFIG = "ssh_tunnel_config_v1"
    private const val PREF_SSH_HOST_KEYS = "ssh_host_keys_v1"

    private val lock = Any()
    private val memHostKeys = ConcurrentHashMap<String, String>()

    @Volatile
    private var activeSession: Session? = null

    @Volatile
    var activeTargetLabel: String = ""
        private set

    @Volatile
    var activeLocalPort: Int = 0
        private set

    @Volatile
    var activeLocalWsUrl: String = ""
        private set

    @Volatile
    var activeHostFingerprint: String = ""
        private set

    val isConnected: Boolean
        get() = activeSession?.isConnected == true && activeLocalPort > 0

    fun isSshTunnelUrl(wsUrl: String?): Boolean {
        val u = wsUrl?.trim().orEmpty()
        val p = activeLocalPort
        return p > 0 && isConnected && (u.contains("127.0.0.1:$p") || u.contains("localhost:$p"))
    }

    /**
     * Parses common user inputs:
     * - `user@1.2.3.4`
     * - `user@1.2.3.4:2222`
     * - `ssh user@1.2.3.4 -p 2222`
     * - `ssh -p 2222 user@my-vps.example.com`
     * - `ssh://user@1.2.3.4:2222`
     * - `user@[2001:db8::1]:2222`
     */
    fun parseSshTarget(raw: String): ParsedSshTarget? {
        var s = raw.trim()
        if (s.isEmpty()) return null

        var portOverride: Int? = null
        if (s.startsWith("ssh://", ignoreCase = true)) {
            s = s.substring(6).substringBefore('/').trim()
        } else if (s.startsWith("ssh ", ignoreCase = true) || s.contains(' ')) {
            val tokens = s.split(Regex("\\s+")).filter { it.isNotEmpty() }
            var i = 0
            var candidate: String? = null
            while (i < tokens.size) {
                val tok = tokens[i]
                when {
                    i == 0 && tok.equals("ssh", ignoreCase = true) -> i++
                    tok == "-p" && i + 1 < tokens.size -> {
                        portOverride = tokens[i + 1].toIntOrNull()
                        i += 2
                    }
                    tok.startsWith("-p") && tok.length > 2 -> {
                        portOverride = tok.substring(2).toIntOrNull()
                        i++
                    }
                    tok.startsWith("-") -> {
                        // Skip flag and optional value for known value-taking SSH flags
                        val takesArg = tok in setOf("-i", "-l", "-L", "-R", "-D", "-o", "-F", "-J", "-W", "-b", "-c", "-m")
                        i += if (takesArg && i + 1 < tokens.size) 2 else 1
                    }
                    else -> {
                        if (candidate == null || tok.contains('@')) candidate = tok
                        i++
                    }
                }
            }
            s = candidate?.trim().orEmpty()
        }

        val atIdx = s.lastIndexOf('@')
        if (atIdx <= 0 || atIdx >= s.length - 1) return null
        val user = s.substring(0, atIdx).trim()
        val hostPort = s.substring(atIdx + 1).trim()
        if (user.isEmpty() || hostPort.isEmpty()) return null

        val host: String
        var port = portOverride ?: 22
        if (hostPort.startsWith("[")) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket <= 1) return null
            host = hostPort.substring(1, closeBracket)
            val rest = hostPort.substring(closeBracket + 1)
            if (rest.startsWith(":")) {
                val p = rest.substring(1).toIntOrNull() ?: return null
                if (portOverride == null) port = p
            } else if (rest.isNotEmpty()) {
                return null
            }
        } else {
            val colonIdx = hostPort.lastIndexOf(':')
            if (colonIdx > 0 && hostPort.indexOf(':') == colonIdx) {
                val p = hostPort.substring(colonIdx + 1).toIntOrNull() ?: return null
                host = hostPort.substring(0, colonIdx).trim()
                if (portOverride == null) port = p
            } else {
                host = hostPort
            }
        }
        if (host.isEmpty() || port !in 1..65535) return null
        return ParsedSshTarget(user = user, host = host, port = port)
    }

    fun computeSha256Fingerprint(keyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    /**
     * Checks a server host key against our TOFU store.
     * Returns pair(allowed, fingerprint):
     * - First seen -> pins and returns true.
     * - Matches pinned -> returns true.
     * - Mismatch -> returns false (MITM protection).
     */
    internal fun verifyOrPinHostKey(hostPortKey: String, keyType: String, keyBytes: ByteArray): Pair<Boolean, String> {
        val fp = computeSha256Fingerprint(keyBytes)
        val recordVal = "$keyType|$fp"
        synchronized(lock) {
            val map = loadHostKeyMapLocked()
            val existing = map[hostPortKey]
            if (existing == null) {
                map[hostPortKey] = recordVal
                saveHostKeyMapLocked(map)
                return true to fp
            }
            return (existing == recordVal) to fp
        }
    }

    fun clearPinnedHostKey(targetRaw: String) {
        val parsed = parseSshTarget(targetRaw) ?: return
        synchronized(lock) {
            val map = runCatching { loadHostKeyMapLocked() }.getOrNull() ?: return
            if (map.remove(parsed.hostPortKey) != null) {
                saveHostKeyMapLocked(map)
            }
        }
    }

    fun clearAllPinnedHostKeys() {
        synchronized(lock) {
            memHostKeys.clear()
            hostKeyStoreDecryptionFailed = false
            MiloRemoteClient.writeEncryptedSecret(PREF_SSH_HOST_KEYS, null)
        }
    }

    internal fun resetInMemoryHostKeysForTests() {
        synchronized(lock) {
            memHostKeys.clear()
            hostKeyStoreDecryptionFailed = false
        }
    }

    fun loadSavedConfig(): SshTunnelConfig? {
        val raw = MiloRemoteClient.readEncryptedSecret(PREF_SSH_CONFIG) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val authStr = obj.optString("authKind", SshAuthKind.PASSWORD.name)
            SshTunnelConfig(
                target = obj.optString("target", ""),
                authKind = runCatching { SshAuthKind.valueOf(authStr) }.getOrDefault(SshAuthKind.PASSWORD),
                password = obj.optString("password", ""),
                privateKey = obj.optString("privateKey", ""),
                passphrase = obj.optString("passphrase", ""),
                remotePort = obj.optInt("remotePort", 8787).coerceIn(1, 65535),
            )
        }.getOrNull()?.takeIf { it.target.isNotBlank() }
    }

    fun saveConfig(config: SshTunnelConfig) {
        val obj = JSONObject().apply {
            put("target", config.target.trim())
            put("authKind", config.authKind.name)
            put("password", config.password)
            put("privateKey", config.privateKey)
            put("passphrase", config.passphrase)
            put("remotePort", config.remotePort.coerceIn(1, 65535))
        }
        MiloRemoteClient.writeEncryptedSecret(PREF_SSH_CONFIG, obj.toString())
    }

    fun connect(config: SshTunnelConfig): SshTunnelResult {
        val parsed = parseSshTarget(config.target)
            ?: return SshTunnelResult(ok = false, error = "SSH 地址格式不正确，请填写如 user@1.2.3.4")
        val remotePort = config.remotePort.coerceIn(1, 65535)

        if (config.authKind == SshAuthKind.PASSWORD && config.password.isEmpty()) {
            return SshTunnelResult(ok = false, error = "请输入 SSH 登录密码")
        }
        if (config.authKind == SshAuthKind.PRIVATE_KEY && config.privateKey.isBlank()) {
            return SshTunnelResult(ok = false, error = "请粘贴 SSH 私钥内容")
        }

        disconnect()

        var mismatchDetected = false
        var verifiedFp = ""
        var session: Session? = null
        return try {
            val jsch = JSch()
            if (config.authKind == SshAuthKind.PRIVATE_KEY) {
                val keyBytes = config.privateKey.trim().toByteArray(Charsets.UTF_8)
                val passBytes = config.passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
                jsch.addIdentity("milo-ssh-identity", keyBytes, null, passBytes)
            }

            jsch.hostKeyRepository = object : HostKeyRepository {
                override fun check(host: String, key: ByteArray): Int {
                    val hk = runCatching { HostKey(host, key) }.getOrNull()
                    val keyType = hk?.type ?: "ssh"
                    val (allowed, fp) = verifyOrPinHostKey(parsed.hostPortKey, keyType, key)
                    verifiedFp = fp
                    if (!allowed) {
                        mismatchDetected = true
                        return HostKeyRepository.CHANGED
                    }
                    return HostKeyRepository.OK
                }
                override fun add(hostkey: HostKey?, ui: UserInfo?) {}
                override fun remove(host: String?, type: String?) {}
                override fun remove(host: String?, type: String?, key: ByteArray?) {}
                override fun getKnownHostsRepositoryID(): String = "milo-tofu-keystore"
                override fun getHostKey(): Array<HostKey> = emptyArray()
                override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
            }

            val s = jsch.getSession(parsed.user, parsed.host, parsed.port)
            session = s
            s.setConfig("StrictHostKeyChecking", "yes")
            s.setConfig(
                "PreferredAuthentications",
                if (config.authKind == SshAuthKind.PRIVATE_KEY) {
                    "publickey,password,keyboard-interactive"
                } else {
                    "password,keyboard-interactive,publickey"
                },
            )
            if (config.authKind == SshAuthKind.PASSWORD) {
                s.setPassword(config.password)
                s.userInfo = object : UserInfo, UIKeyboardInteractive {
                    override fun getPassphrase(): String? = null
                    override fun getPassword(): String = config.password
                    override fun promptPassword(message: String?): Boolean = true
                    override fun promptPassphrase(message: String?): Boolean = false
                    override fun promptYesNo(message: String?): Boolean = false
                    override fun showMessage(message: String?) {}
                    override fun promptKeyboardInteractive(
                        destination: String?,
                        name: String?,
                        instruction: String?,
                        prompt: Array<out String>?,
                        echo: BooleanArray?,
                    ): Array<String> = Array(prompt?.size ?: 1) { config.password }
                }
            }
            s.serverAliveInterval = 25_000
            s.serverAliveCountMax = 3
            s.connect(12_000)

            val localPort = s.setPortForwardingL("127.0.0.1", 0, "127.0.0.1", remotePort)
            val wsUrl = "ws://127.0.0.1:$localPort/ws"
            // Read the remote user's local_auth_token once in memory over the authenticated SSH channel
            // so first-time SSH connections auto-register a revocable per-device token without any pairing code.
            val remoteLocalToken = readRemoteLocalAuthToken(s)

            synchronized(lock) {
                activeSession = s
                activeTargetLabel = parsed.displayLabel
                activeLocalPort = localPort
                activeLocalWsUrl = wsUrl
                activeHostFingerprint = verifiedFp
            }
            saveConfig(config)
            SshTunnelResult(
                ok = true,
                localWsUrl = wsUrl,
                localPort = localPort,
                targetLabel = parsed.displayLabel,
                fingerprint = verifiedFp,
                localAuthToken = remoteLocalToken,
            )
        } catch (t: Throwable) {
            runCatching { session?.disconnect() }
            val errMsg = when {
                mismatchDetected -> "主机 SSH 指纹已变更，已拒绝连接（如重装过系统请先清除指纹）"
                t is JSchException && (t.message?.contains("Auth fail", ignoreCase = true) == true ||
                    t.message?.contains("Auth cancel", ignoreCase = true) == true) ->
                    "SSH 认证失败，请检查用户名、密码或私钥"
                t is JSchException && t.message?.contains("invalid privatekey", ignoreCase = true) == true ->
                    "SSH 私钥格式无效或密钥口令不正确"
                t is JSchException && (t.message?.contains("timeout", ignoreCase = true) == true ||
                    t.message?.contains("UnknownHost", ignoreCase = true) == true ||
                    t.message?.contains("ConnectException", ignoreCase = true) == true) ->
                    "无法连接到 ${parsed.host}:${parsed.port}，请检查地址与网络"
                else -> "SSH 连接失败：${t.message?.take(80) ?: "未知错误"}"
            }
            SshTunnelResult(
                ok = false,
                targetLabel = parsed.displayLabel,
                fingerprint = verifiedFp,
                hostKeyMismatch = mismatchDetected,
                error = errMsg,
            )
        }
    }

    internal const val REMOTE_LOCAL_TOKEN_EXEC_CMD =
        "/bin/sh -c 'cat \"\$HOME/.milo/local_auth_token\" 2>/dev/null'"

    @Volatile
    private var hostKeyStoreDecryptionFailed: Boolean = false

    internal fun drainExecTokenStream(
        inp: java.io.InputStream,
        isChannelClosed: () -> Boolean,
        timeoutMs: Long = 2500L,
    ): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(256)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (out.size() < 256 && System.currentTimeMillis() < deadline) {
            if (inp.available() > 0) {
                val n = inp.read(buf, 0, minOf(buf.size, 256 - out.size()))
                if (n <= 0) break
                out.write(buf, 0, n)
            } else if (isChannelClosed()) {
                break
            } else {
                Thread.sleep(25L)
            }
        }
        // Final drain so fast 64-byte outputs arriving simultaneously with SSH_MSG_CHANNEL_CLOSE are never missed.
        while (out.size() < 256) {
            val n = inp.read(buf, 0, minOf(buf.size, 256 - out.size()))
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        val tok = String(out.toByteArray(), Charsets.UTF_8).trim()
        return if (tok.length >= 24 && tok.none { it.isWhitespace() }) tok else ""
    }

    /**
     * Reads ~/.milo/local_auth_token over the already-authenticated SSH session in memory only.
     * Never persists or logs the token; returns empty string if absent (e.g. jump-host/bastion).
     */
    private fun readRemoteLocalAuthToken(session: Session): String {
        var ch: ChannelExec? = null
        return try {
            ch = (session.openChannel("exec") as? ChannelExec) ?: return ""
            ch.setCommand(REMOTE_LOCAL_TOKEN_EXEC_CMD)
            val inp = ch.inputStream
            ch.connect(2500)
            drainExecTokenStream(inp, isChannelClosed = { ch.isClosed }, timeoutMs = 2500L)
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { ch?.disconnect() }
        }
    }

    fun disconnect() {
        val old: Session?
        synchronized(lock) {
            old = activeSession
            activeSession = null
            activeTargetLabel = ""
            activeLocalPort = 0
            activeLocalWsUrl = ""
            activeHostFingerprint = ""
        }
        runCatching { old?.disconnect() }
    }

    private fun loadHostKeyMapLocked(): MutableMap<String, String> {
        val out = LinkedHashMap<String, String>()
        out.putAll(memHostKeys)
        when (val outcome = MiloRemoteClient.readEncryptedSecretOutcome(PREF_SSH_HOST_KEYS)) {
            is MiloRemoteClient.SecretReadOutcome.DecryptionFailed -> {
                hostKeyStoreDecryptionFailed = true
                if (memHostKeys.isEmpty()) {
                    throw JSchException("SSH 主机密钥库解密失败，已拒绝连接以防指纹被覆盖")
                }
            }
            is MiloRemoteClient.SecretReadOutcome.Missing -> {
                hostKeyStoreDecryptionFailed = false
            }
            is MiloRemoteClient.SecretReadOutcome.Plain -> {
                hostKeyStoreDecryptionFailed = false
                val stored = outcome.value
                if (stored.isNotBlank()) {
                    runCatching {
                        val obj = JSONObject(stored)
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = obj.optString(k, "")
                            if (k.isNotBlank() && v.isNotBlank()) out[k] = v
                        }
                    }
                }
            }
        }
        return out
    }

    private fun saveHostKeyMapLocked(map: Map<String, String>) {
        memHostKeys.clear()
        memHostKeys.putAll(map)
        if (hostKeyStoreDecryptionFailed) {
            // Never overwrite an unreadable encrypted host-key database on disk.
            return
        }
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        MiloRemoteClient.writeEncryptedSecret(PREF_SSH_HOST_KEYS, obj.toString())
    }
}
