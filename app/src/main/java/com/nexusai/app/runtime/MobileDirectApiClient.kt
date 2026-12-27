package com.nexusai.app.runtime

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.webkit.MimeTypeMap
import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ProviderUserConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class DirectStreamRun {
    @Volatile var cancelled = false
        private set
    @Volatile private var connection: HttpURLConnection? = null

    fun attach(conn: HttpURLConnection) {
        connection = conn
        check(!cancelled) { "已停止生成" }
    }

    fun detach() { connection = null }

    fun cancel() {
        cancelled = true
        connection?.let { conn ->
            kotlin.concurrent.thread(isDaemon = true) { runCatching { conn.disconnect() } }
        }
    }
}

internal fun parseDirectStreamEvent(data: String): JSONObject? {
    val event = runCatching { JSONObject(data) }.getOrNull() ?: return null
    val errVal = event.opt("error")
    val hasErrorField = when (errVal) {
        null, JSONObject.NULL -> false
        is Boolean -> errVal
        is String -> errVal.isNotBlank()
        is JSONObject -> errVal.length() > 0
        is JSONArray -> errVal.length() > 0
        else -> true
    }
    check(!hasErrorField && event.optString("type") != "error") { "模型服务在生成过程中返回错误" }
    return event
}

internal fun JSONObject.streamText(field: String): String = opt(field) as? String ?: ""

/**
 * Optional standalone mobile API fallback when the user configures an API Key directly
 * on the phone without an active computer daemon connection.
 */
object MobileDirectApiClient {

    private const val PREFS = "milo_mobile_direct_keys"
    private const val KEYSTORE_ALIAS = "milo_mobile_direct_aes_key_v1"
    private const val ENC_PREF_PREFIX = "enc_v1:"

    private val keyStoreLock = Any()
    @Volatile
    private var cachedAesKey: SecretKey? = null
    @Volatile
    private var keyStoreUnavailable: Boolean = false

    // Authoritative in-memory caches avoid repeating AndroidKeyStore TEE Binder IPC on every read.
    private val decryptedKeyCache = ConcurrentHashMap<String, String>()
    private val baseUrlCache = ConcurrentHashMap<String, String>()

    private fun getOrCreateKeyStoreAesKey(): SecretKey? {
        cachedAesKey?.let { return it }
        if (keyStoreUnavailable) return null
        synchronized(keyStoreLock) {
            cachedAesKey?.let { return it }
            if (keyStoreUnavailable) return null
            val resolved = runCatching {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return@runCatching it }
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                val spec = KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                kg.init(spec)
                kg.generateKey()
            }.getOrNull()
            if (resolved != null) {
                cachedAesKey = resolved
            } else {
                // In JVM unit tests AndroidKeyStore provider is absent; avoid repeated provider lookup failures.
                val hasProvider = java.security.Security.getProvider("AndroidKeyStore") != null
                if (!hasProvider) keyStoreUnavailable = true
            }
            return resolved
        }
    }

    private fun encryptSecret(plain: String): String? {
        if (plain.isEmpty()) return ""
        val key = getOrCreateKeyStoreAesKey() ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            ENC_PREF_PREFIX + Base64.getEncoder().encodeToString(combined)
        }.getOrNull()
    }

    private fun decryptSecret(stored: String?): String? {
        if (stored == null) return null
        if (!stored.startsWith(ENC_PREF_PREFIX)) return stored
        val key = getOrCreateKeyStoreAesKey() ?: return null
        return runCatching {
            val combined = Base64.getDecoder().decode(stored.removePrefix(ENC_PREF_PREFIX))
            if (combined.size <= 12) return@runCatching null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, combined, 0, 12))
            String(cipher.doFinal(combined, 12, combined.size - 12), Charsets.UTF_8)
        }.getOrNull()
    }

    fun saveProviderConfig(context: Context, provider: String, apiKey: String?, baseUrl: String?, model: String?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (apiKey != null) {
            val cleanKey = apiKey.trim()
            if (cleanKey.isEmpty()) {
                decryptedKeyCache[provider] = ""
                prefs.remove("key_$provider")
            } else {
                val enc = encryptSecret(cleanKey)
                if (enc != null) {
                    decryptedKeyCache[provider] = cleanKey
                    prefs.putString("key_$provider", enc)
                }
            }
        }
        if (baseUrl != null) {
            val cleanBase = baseUrl.trim()
            baseUrlCache[provider] = cleanBase
            prefs.putString("base_$provider", cleanBase)
        }
        if (model != null) prefs.putString("model_$provider", model.trim())
        prefs.apply()
    }

    fun clearApiKey(context: Context, provider: String) {
        decryptedKeyCache[provider] = ""
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("key_$provider")
            .apply()
    }

    fun saveConfig(
        context: Context,
        provider: String,
        apiKey: String?,
        baseUrl: String,
        defaultModel: String,
        customModels: List<String>,
    ) {
        saveProviderConfig(context, provider, apiKey, baseUrl, defaultModel)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("custom_$provider", customModels.joinToString(","))
            .apply()
    }

    fun loadConfig(context: Context, provider: String): ProviderUserConfig? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val outcome = readKeyOutcome(context, provider)
        val key = (outcome as? MiloRemoteClient.SecretReadOutcome.Plain)?.value.orEmpty()
        val hasPersistedKey = key.isNotBlank() || outcome is MiloRemoteClient.SecretReadOutcome.DecryptionFailed
        val base = prefs.getString("base_$provider", "") ?: ""
        val model = prefs.getString("model_$provider", "") ?: ""
        val custom = (prefs.getString("custom_$provider", "") ?: "")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (!hasPersistedKey && base.isBlank() && model.isBlank() && custom.isEmpty()) return null
        return ProviderUserConfig(
            provider = provider,
            baseUrl = base,
            defaultModel = model,
            customModels = custom,
            hasApiKey = hasPersistedKey,
        )
    }

    fun hasProviderKey(context: Context, provider: String): Boolean =
        getKey(context, provider).isNotBlank() || (provider == "Ollama" && getBaseUrl(context, provider).isNotBlank())

    fun hasAnyMobileKey(context: Context?): Boolean {
        val ctx = context ?: return false
        return listOf("Claude", "ChatGPT", "Antigravity", "DeepSeek", "Custom", "Ollama")
            .any { p -> getKey(ctx, p).isNotBlank() || (p == "Ollama" && getBaseUrl(ctx, "Ollama").isNotBlank()) }
    }

    private const val MAX_DIRECT_BINARY_BYTES = 20L * 1024L * 1024L
    private const val MAX_DIRECT_TEXT_BYTES = 128L * 1024L
    private val TEXT_EXTS = setOf(
        "txt", "md", "markdown", "json", "yaml", "yml", "xml", "csv", "tsv", "log",
        "kt", "kts", "java", "swift", "go", "py", "js", "ts", "tsx", "jsx", "rs",
        "c", "cc", "cpp", "h", "hpp", "sh", "zsh", "bash", "sql", "html", "css", "toml", "ini", "env",
    )

    private data class DirectAttachmentPayload(
        val name: String,
        val mimeType: String,
        val kind: AttachmentKind,
        val inlineText: String?,
        val base64Data: String?,
    )

    private fun readAttachmentBytes(context: Context, att: ComposerAttachment, maxBytes: Long): ByteArray? {
        AttachmentMediaPreview.resolveLocalFile(context, att)?.takeIf { it.length() in 1L..maxBytes }?.let { f ->
            return runCatching { FileInputStream(f).use { it.readBytes() } }.getOrNull()
        }
        val raw = att.uriString?.trim().orEmpty()
        if (raw.startsWith("content://")) {
            return runCatching {
                context.contentResolver.openInputStream(Uri.parse(raw))?.use { inp ->
                    val buf = ByteArray(16 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) return@runCatching null
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            }.getOrNull()
        }
        return null
    }

    private fun loadDirectAttachmentPayloads(context: Context, atts: List<ComposerAttachment>): List<DirectAttachmentPayload> {
        if (atts.isEmpty()) return emptyList()
        return atts.mapNotNull { att ->
            val ext = att.inferredExtension().lowercase(Locale.US)
            val mime = att.mimeType?.trim()?.takeIf { it.isNotEmpty() }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: when (att.kind) {
                    AttachmentKind.VIDEO -> "video/mp4"
                    AttachmentKind.IMAGE, AttachmentKind.CAMERA_PHOTO -> "image/jpeg"
                    AttachmentKind.FILE -> "application/octet-stream"
                }
            val isText = ext in TEXT_EXTS || mime.startsWith("text/") || mime.contains("json") || mime.contains("xml")
            if (isText) {
                val raw = readAttachmentBytes(context, att, MAX_DIRECT_TEXT_BYTES) ?: return@mapNotNull null
                return@mapNotNull DirectAttachmentPayload(
                    name = att.name,
                    mimeType = mime,
                    kind = att.kind,
                    inlineText = String(raw, StandardCharsets.UTF_8),
                    base64Data = null,
                )
            }
            val raw = readAttachmentBytes(context, att, MAX_DIRECT_BINARY_BYTES) ?: return@mapNotNull null
            DirectAttachmentPayload(
                name = att.name,
                mimeType = mime,
                kind = att.kind,
                inlineText = null,
                base64Data = Base64.getEncoder().encodeToString(raw),
            )
        }
    }

    internal fun streamChat(
        context: Context,
        provider: String,
        model: String,
        systemPrompt: String,
        messages: List<Pair<String, String>>,
        lastTurnAttachments: List<ComposerAttachment> = emptyList(),
        onModelConnected: (() -> Unit)? = null,
        onThinkingDelta: ((String) -> Unit)? = null,
        streamRun: DirectStreamRun? = null,
        onChunk: (String) -> Unit,
    ): String? {
        val withSys = if (systemPrompt.isNotBlank()) {
            listOf("system" to systemPrompt) + messages
        } else {
            messages
        }
        return streamCompletion(
            context = context,
            provider = provider,
            model = model,
            messages = withSys,
            lastTurnAttachments = lastTurnAttachments,
            onModelConnected = onModelConnected,
            onThinkingDelta = onThinkingDelta,
            streamRun = streamRun,
            onDelta = onChunk,
        ).fold(
            onSuccess = { if (it.isEmpty()) "模型未返回正文" else null },
            onFailure = { it.message ?: "请求异常中断" },
        )
    }

    internal fun readKeyOutcome(context: Context, provider: String): MiloRemoteClient.SecretReadOutcome {
        decryptedKeyCache[provider]?.let { cached ->
            return if (cached.isEmpty()) MiloRemoteClient.SecretReadOutcome.Missing else MiloRemoteClient.SecretReadOutcome.Plain(cached)
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("key_$provider")) {
            decryptedKeyCache[provider] = ""
            return MiloRemoteClient.SecretReadOutcome.Missing
        }
        val stored = prefs.getString("key_$provider", null)
        if (stored == null) {
            decryptedKeyCache[provider] = ""
            return MiloRemoteClient.SecretReadOutcome.Missing
        }
        val plain = decryptSecret(stored) ?: return MiloRemoteClient.SecretReadOutcome.DecryptionFailed
        decryptedKeyCache[provider] = plain
        if (!stored.startsWith(ENC_PREF_PREFIX) && plain.isNotBlank()) {
            encryptSecret(plain)?.takeIf { it.startsWith(ENC_PREF_PREFIX) }?.let { enc ->
                prefs.edit().putString("key_$provider", enc).apply()
            }
        }
        return MiloRemoteClient.SecretReadOutcome.Plain(plain)
    }

    fun getKey(context: Context, provider: String): String =
        (readKeyOutcome(context, provider) as? MiloRemoteClient.SecretReadOutcome.Plain)?.value.orEmpty()

    fun getBaseUrl(context: Context, provider: String): String {
        baseUrlCache[provider]?.let { return it }
        val resolved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("base_$provider", "") ?: ""
        baseUrlCache[provider] = resolved
        return resolved
    }

    private fun writeUtf8RequestBody(conn: HttpURLConnection, body: String) {
        BufferedWriter(OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8), 16 * 1024).use { writer ->
            writer.write(body)
        }
    }

    private fun streamCompletion(
        context: Context,
        provider: String,
        model: String,
        messages: List<Pair<String, String>>,
        lastTurnAttachments: List<ComposerAttachment> = emptyList(),
        onModelConnected: (() -> Unit)? = null,
        onThinkingDelta: ((String) -> Unit)? = null,
        streamRun: DirectStreamRun?,
        onDelta: (String) -> Unit,
    ): Result<String> {
        val key = getKey(context, provider)
        val customBase = getBaseUrl(context, provider).trimEnd('/')
        if (key.isBlank() && provider != "Ollama") {
            return Result.failure(IllegalStateException("手机端未配置 $provider API Key，且当前未连接电脑宿主机"))
        }

        return runCatching {
            check(streamRun?.cancelled != true) { "已停止生成" }
            val payloads = loadDirectAttachmentPayloads(context, lastTurnAttachments)
            val baseUrl = when {
                customBase.isNotEmpty() -> customBase
                provider == "Claude" -> "https://api.anthropic.com"
                provider == "DeepSeek" -> "https://api.deepseek.com"
                provider == "Ollama" -> "http://127.0.0.1:11434"
                provider == "Antigravity" -> "https://generativelanguage.googleapis.com"
                else -> "https://api.openai.com"
            }
            if (provider == "Claude") {
                return@runCatching runAnthropic(baseUrl, key, mapClaudeModel(model), messages, payloads, onModelConnected, onThinkingDelta, streamRun, onDelta)
            }
            if (provider == "Antigravity") {
                return@runCatching runGemini(baseUrl, key, mapGeminiModel(model), messages, payloads, onModelConnected, onThinkingDelta, streamRun, onDelta)
            }
            val path = if (baseUrl.endsWith("/v1")) "/chat/completions" else "/v1/chat/completions"
            runOpenAICompat("$baseUrl$path", key, mapOpenAIModel(provider, model), messages, payloads, onModelConnected, onThinkingDelta, streamRun, onDelta)
        }.also { streamRun?.detach() }
    }

    private fun runOpenAICompat(
        urlStr: String,
        key: String,
        modelSlug: String,
        messages: List<Pair<String, String>>,
        lastPayloads: List<DirectAttachmentPayload>,
        onModelConnected: (() -> Unit)?,
        onThinkingDelta: ((String) -> Unit)?,
        streamRun: DirectStreamRun?,
        onDelta: (String) -> Unit,
    ): String {
        val lastUserIdx = messages.indexOfLast { it.first == "user" }
        val body = JSONObject().apply {
            put("model", modelSlug)
            put("stream", true)
            put(
                "messages",
                JSONArray().apply {
                    messages.forEachIndexed { idx, (role, txt) ->
                        if (idx == lastUserIdx && lastPayloads.isNotEmpty()) {
                            val parts = JSONArray()
                            val combinedText = buildString {
                                if (txt.isNotBlank()) append(txt)
                                for (p in lastPayloads) {
                                    if (p.inlineText != null) {
                                        if (isNotEmpty()) append("\n\n")
                                        append("[文件 ${p.name}]\n```\n${p.inlineText}\n```")
                                    } else if (p.mimeType.startsWith("video/")) {
                                        if (isNotEmpty()) append("\n\n")
                                        append("[视频附件 ${p.name}：当前 OpenAI 兼容直连接口不支持直接上传视频二进制流]")
                                    }
                                }
                            }
                            if (combinedText.isNotEmpty()) {
                                parts.put(JSONObject().apply { put("type", "text"); put("text", combinedText) })
                            }
                            for (p in lastPayloads) {
                                if (p.base64Data != null && p.mimeType.startsWith("image/")) {
                                    parts.put(
                                        JSONObject().apply {
                                            put("type", "image_url")
                                            put("image_url", JSONObject().apply { put("url", "data:${p.mimeType};base64,${p.base64Data}") })
                                        },
                                    )
                                }
                            }
                            if (parts.length() > 0) {
                                put(JSONObject().apply { put("role", role); put("content", parts) })
                            } else {
                                put(JSONObject().apply { put("role", role); put("content", txt) })
                            }
                        } else {
                            put(JSONObject().apply { put("role", role); put("content", txt) })
                        }
                    }
                },
            )
        }.toString()
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            if (key.isNotBlank()) setRequestProperty("Authorization", "Bearer $key")
        }
        streamRun?.attach(conn)
        writeUtf8RequestBody(conn, body)
        if (conn.responseCode >= 400) {
            val err = runCatching { conn.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
            conn.disconnect()
            throw IllegalStateException("HTTP ${conn.responseCode}: ${err.take(240)}")
        }
        onModelConnected?.invoke()
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { br ->
            while (true) {
                if (streamRun?.cancelled == true) break
                val line = br.readLine() ?: break
                val t = line.trim()
                if (!t.startsWith("data:")) {
                    if (t.startsWith("{")) parseDirectStreamEvent(t)
                    continue
                }
                val data = t.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val obj = parseDirectStreamEvent(data) ?: continue
                val deltaObj = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                val reasoning = deltaObj.streamText("reasoning_content")
                    .ifEmpty { deltaObj.streamText("reasoning") }
                if (reasoning.isNotEmpty()) {
                    onThinkingDelta?.invoke(reasoning)
                }
                val delta = deltaObj.streamText("content")
                if (delta.isNotEmpty()) {
                    sb.append(delta)
                    onDelta(delta)
                }
            }
        }
        // Keep healthy 2xx HTTP/1.1 connection eligible for keep-alive pooling (closing inputStream returns socket to pool).
        return sb.toString()
    }

    private fun runAnthropic(
        baseUrl: String,
        key: String,
        modelSlug: String,
        messages: List<Pair<String, String>>,
        lastPayloads: List<DirectAttachmentPayload>,
        onModelConnected: (() -> Unit)?,
        onThinkingDelta: ((String) -> Unit)?,
        streamRun: DirectStreamRun?,
        onDelta: (String) -> Unit,
    ): String {
        val sysText = messages.filter { it.first == "system" }.joinToString("\n\n") { it.second }.trim()
        val chatMsgs = messages.filter { it.first != "system" }
        val lastUserIdx = chatMsgs.indexOfLast { it.first != "assistant" }
        val body = JSONObject().apply {
            put("model", modelSlug)
            put("max_tokens", 4096)
            put("stream", true)
            if (sysText.isNotBlank()) put("system", sysText)
            put(
                "messages",
                JSONArray().apply {
                    chatMsgs.forEachIndexed { idx, (role, txt) ->
                        val mappedRole = if (role == "assistant") "assistant" else "user"
                        if (idx == lastUserIdx && mappedRole == "user" && lastPayloads.isNotEmpty()) {
                            val blocks = JSONArray()
                            for (p in lastPayloads) {
                                if (p.base64Data != null && (p.mimeType.startsWith("image/") || p.mimeType == "application/pdf")) {
                                    blocks.put(
                                        JSONObject().apply {
                                            put("type", if (p.mimeType == "application/pdf") "document" else "image")
                                            put(
                                                "source",
                                                JSONObject().apply {
                                                    put("type", "base64")
                                                    put("media_type", p.mimeType)
                                                    put("data", p.base64Data)
                                                },
                                            )
                                        },
                                    )
                                }
                            }
                            val combinedText = buildString {
                                if (txt.isNotBlank()) append(txt)
                                for (p in lastPayloads) {
                                    if (p.inlineText != null) {
                                        if (isNotEmpty()) append("\n\n")
                                        append("[文件 ${p.name}]\n```\n${p.inlineText}\n```")
                                    } else if (p.mimeType.startsWith("video/")) {
                                        if (isNotEmpty()) append("\n\n")
                                        append("[视频附件 ${p.name}：当前 Anthropic 直连接口不支持直接上传视频二进制流]")
                                    }
                                }
                            }
                            if (combinedText.isNotEmpty() || blocks.length() == 0) {
                                blocks.put(JSONObject().apply { put("type", "text"); put("text", combinedText.ifEmpty { txt }) })
                            }
                            put(JSONObject().apply { put("role", "user"); put("content", blocks) })
                        } else {
                            put(JSONObject().apply { put("role", mappedRole); put("content", txt) })
                        }
                    }
                },
            )
        }.toString()
        val conn = (URL("$baseUrl/v1/messages").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-api-key", key)
            setRequestProperty("anthropic-version", "2023-06-01")
        }
        streamRun?.attach(conn)
        writeUtf8RequestBody(conn, body)
        if (conn.responseCode >= 400) {
            val err = runCatching { conn.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
            conn.disconnect()
            throw IllegalStateException("HTTP ${conn.responseCode}: ${err.take(240)}")
        }
        onModelConnected?.invoke()
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { br ->
            while (true) {
                if (streamRun?.cancelled == true) break
                val line = br.readLine() ?: break
                val t = line.trim()
                if (!t.startsWith("data:")) {
                    if (t.startsWith("{")) parseDirectStreamEvent(t)
                    continue
                }
                val data = t.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val obj = parseDirectStreamEvent(data) ?: continue
                if (obj.optString("type") == "message_stop") break
                if (obj.optString("type") == "content_block_delta") {
                    val deltaObj = obj.optJSONObject("delta") ?: continue
                    val thinking = deltaObj.streamText("thinking")
                    if (thinking.isNotEmpty()) {
                        onThinkingDelta?.invoke(thinking)
                    }
                    val delta = deltaObj.streamText("text")
                    if (delta.isNotEmpty()) {
                        sb.append(delta)
                        onDelta(delta)
                    }
                }
            }
        }
        // Keep healthy 2xx HTTP/1.1 connection eligible for keep-alive pooling.
        return sb.toString()
    }

    private fun runGemini(
        baseUrl: String,
        key: String,
        modelSlug: String,
        messages: List<Pair<String, String>>,
        lastPayloads: List<DirectAttachmentPayload>,
        onModelConnected: (() -> Unit)?,
        onThinkingDelta: ((String) -> Unit)?,
        streamRun: DirectStreamRun?,
        onDelta: (String) -> Unit,
    ): String {
        val urlStr = "$baseUrl/v1beta/models/$modelSlug:streamGenerateContent?alt=sse"
        val sysText = messages.filter { it.first == "system" }.joinToString("\n\n") { it.second }.trim()
        val chatMsgs = messages.filter { it.first != "system" }
        val lastUserIdx = chatMsgs.indexOfLast { it.first != "assistant" }
        val body = JSONObject().apply {
            val lowerModel = modelSlug.trim().lowercase()
            if (lowerModel.startsWith("gemini-2.5") ||
                lowerModel.startsWith("gemini-3") ||
                lowerModel.startsWith("gemini-4") ||
                lowerModel.contains("thinking")
            ) {
                put(
                    "generationConfig",
                    JSONObject().apply {
                        put("thinkingConfig", JSONObject().apply { put("includeThoughts", true) })
                    },
                )
            }
            if (sysText.isNotBlank()) {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().apply { put(JSONObject().apply { put("text", sysText) }) })
                })
            }
            put(
                "contents",
                JSONArray().apply {
                    chatMsgs.forEachIndexed { idx, (role, txt) ->
                        val mappedRole = if (role == "assistant") "model" else "user"
                        val parts = JSONArray()
                        if (idx == lastUserIdx && mappedRole == "user" && lastPayloads.isNotEmpty()) {
                            for (p in lastPayloads) {
                                if (p.base64Data != null && (p.mimeType.startsWith("image/") || p.mimeType.startsWith("video/") || p.mimeType == "application/pdf")) {
                                    parts.put(
                                        JSONObject().apply {
                                            put(
                                                "inlineData",
                                                JSONObject().apply {
                                                    put("mimeType", p.mimeType)
                                                    put("data", p.base64Data)
                                                },
                                            )
                                        },
                                    )
                                }
                            }
                            val combinedText = buildString {
                                if (txt.isNotBlank()) append(txt)
                                for (p in lastPayloads) {
                                    if (p.inlineText != null) {
                                        if (isNotEmpty()) append("\n\n")
                                        append("[文件 ${p.name}]\n```\n${p.inlineText}\n```")
                                    }
                                }
                            }
                            if (combinedText.isNotEmpty() || parts.length() == 0) {
                                parts.put(JSONObject().apply { put("text", combinedText.ifEmpty { txt }) })
                            }
                        } else {
                            parts.put(JSONObject().apply { put("text", txt) })
                        }
                        put(
                            JSONObject().apply {
                                put("role", mappedRole)
                                put("parts", parts)
                            },
                        )
                    }
                },
            )
        }.toString()
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000
            readTimeout = 60000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "text/event-stream")
            if (key.isNotBlank()) setRequestProperty("x-goog-api-key", key)
        }
        streamRun?.attach(conn)
        writeUtf8RequestBody(conn, body)
        if (conn.responseCode >= 400) {
            val err = runCatching { conn.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
            conn.disconnect()
            val sanitized = if (key.isNotBlank()) err.replace(key, "***") else err
            throw IllegalStateException("HTTP ${conn.responseCode}: ${sanitized.take(240)}")
        }
        onModelConnected?.invoke()
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { br ->
            while (true) {
                if (streamRun?.cancelled == true) break
                val line = br.readLine() ?: break
                val t = line.trim()
                if (!t.startsWith("data:")) {
                    if (t.startsWith("{")) parseDirectStreamEvent(t)
                    continue
                }
                val data = t.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val obj = parseDirectStreamEvent(data) ?: continue
                val partsArr = obj.optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                for (i in 0 until partsArr.length()) {
                    val part = partsArr.optJSONObject(i) ?: continue
                    val delta = part.streamText("text")
                    if (delta.isEmpty()) continue
                    if (part.optBoolean("thought", false)) {
                        onThinkingDelta?.invoke(delta)
                        continue
                    }
                    sb.append(delta)
                    onDelta(delta)
                }
            }
        }
        // Keep healthy 2xx HTTP/1.1 connection eligible for keep-alive pooling.
        return sb.toString()
    }

    internal fun mapClaudeModel(m: String): String {
        val clean = m.trim()
        if (clean.isEmpty()) return "claude-sonnet-4-6"
        return when {
            !clean.contains(' ') -> clean
            clean.contains("Opus", true) -> "claude-opus-4-6"
            clean.contains("Haiku", true) -> "claude-haiku-4-5"
            clean.contains("Sonnet", true) -> "claude-sonnet-4-6"
            else -> clean
        }
    }

    internal fun mapGeminiModel(m: String): String {
        val clean = m.trim()
        if (clean.isEmpty()) return "gemini-2.5-pro"
        return when {
            !clean.contains(' ') -> clean
            clean.contains("Flash", true) -> "gemini-2.5-flash"
            clean.contains("Gemini", true) -> "gemini-2.5-pro"
            else -> clean
        }
    }

    internal fun mapOpenAIModel(provider: String, m: String): String {
        val clean = m.trim()
        if (clean.isEmpty()) return if (provider == "DeepSeek") "deepseek-chat" else "gpt-5.4"
        return when {
            clean.equals("GPT-5.4", true) || clean.equals("GPT-5.4 Pro", true) -> "gpt-5.4"
            clean.equals("o3-pro", true) -> "o4-mini"
            !clean.contains(' ') -> clean
            provider == "DeepSeek" && (clean.contains("R2", true) || clean.contains("Reasoner", true)) -> "deepseek-reasoner"
            provider == "DeepSeek" && clean.contains("DeepSeek", true) -> "deepseek-chat"
            clean.contains("o3", true) -> "o4-mini"
            clean.contains("5.4", true) -> "gpt-5.4"
            else -> clean
        }
    }
}
