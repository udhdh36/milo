package com.nexusai.app.runtime

import com.nexusai.app.model.HostOsKind
import org.json.JSONObject
import java.net.URI
import java.util.Base64

data class ParsedPairingOffer(
    val version: Int,
    val serverId: String,
    val name: String,
    val osKind: HostOsKind,
    val hostPubKey: String,
    val offerToken: String,
    val expiresAtUnix: Long,
    val endpoints: List<String>,
    val tailscaleEndpoints: List<String>,
    val tunnelUrl: String,
    val relayUrl: String,
) {
    val isExpired: Boolean
        get() = expiresAtUnix > 0L && (System.currentTimeMillis() / 1000L) > expiresAtUnix

    fun allDirectEndpoints(): List<String> = buildList {
        endpoints.forEach { if (it.isNotBlank() && !contains(it)) add(it) }
        tailscaleEndpoints.forEach { if (it.isNotBlank() && !contains(it)) add(it) }
        if (tunnelUrl.isNotBlank() && !contains(tunnelUrl)) add(tunnelUrl)
    }
}

/**
 * Decodes Paseo-style `#offer=<base64url>` pairing payloads from:
 * - `milo://pair#offer=<b64url>` deep links
 * - `http(s)://<host>:<port>/pair#offer=<b64url>`
 * - `?offer=<b64url>` or raw `#offer=` strings
 */
object MiloOfferCodec {

    fun isOfferInput(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("milo://", ignoreCase = true)) {
            // Only `milo://pair` (optionally followed by #, ?, or /) is a pairing offer;
            // internal notification or navigation links like `milo://notify/...` are NOT pairing offers.
            val rest = trimmed.substring("milo://".length)
            if (!rest.startsWith("pair", ignoreCase = true)) return false
            if (rest.length == 4) return true
            val next = rest[4]
            return next == '#' || next == '?' || next == '/'
        }
        return trimmed.contains("#offer=", ignoreCase = true) ||
            trimmed.contains("?offer=", ignoreCase = true) ||
            trimmed.contains("&offer=", ignoreCase = true) ||
            trimmed.startsWith("offer=", ignoreCase = true)
    }

    fun parsePairingOffer(input: String, rejectExpired: Boolean = true): ParsedPairingOffer? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("milo://", ignoreCase = true) && !isOfferInput(trimmed)) {
            return null
        }

        var encoded = trimmed
        val hashIdx = trimmed.indexOf("#offer=", ignoreCase = true)
        if (hashIdx >= 0) {
            encoded = trimmed.substring(hashIdx + "#offer=".length)
        } else {
            val eqIdx = trimmed.indexOf("offer=", ignoreCase = true)
            if (eqIdx >= 0) {
                encoded = trimmed.substring(eqIdx + "offer=".length)
            } else {
                val parsedUri = runCatching { URI(trimmed) }.getOrNull()
                val frag = parsedUri?.rawFragment.orEmpty()
                if (frag.startsWith("offer=")) {
                    encoded = frag.removePrefix("offer=")
                } else {
                    val query = parsedUri?.rawQuery.orEmpty()
                    query.split('&').firstOrNull { it.startsWith("offer=") }?.let {
                        encoded = it.removePrefix("offer=")
                    }
                }
            }
        }

        val ampIdx = encoded.indexOf('&')
        if (ampIdx >= 0) encoded = encoded.substring(0, ampIdx)
        encoded = encoded.trim()
        if (encoded.isEmpty()) return null

        val rawBytes = decodeBase64Flexible(encoded) ?: return null
        val json = runCatching { JSONObject(String(rawBytes, Charsets.UTF_8)) }.getOrNull() ?: return null

        val serverId = json.optString("sid", "").ifBlank { json.optString("serverId", "") }
        val hostPubKey = json.optString("pk", "").ifBlank { json.optString("hostPubKey", "") }
        if (serverId.isBlank() || hostPubKey.isBlank()) return null

        val eps = decodeStringArray(json, "ep").ifEmpty { decodeStringArray(json, "eps") }
        val ts = decodeStringArray(json, "ts").ifEmpty { decodeStringArray(json, "tailscaleEndpoints") }
        val osStr = json.optString("os", "MACOS").uppercase()
        val osKind = runCatching { HostOsKind.valueOf(osStr) }.getOrDefault(HostOsKind.MACOS)

        val parsed = ParsedPairingOffer(
            version = json.optInt("v", 2),
            serverId = serverId,
            name = json.optString("n", "").ifBlank { json.optString("name", "Mac Host") },
            osKind = osKind,
            hostPubKey = hostPubKey,
            offerToken = json.optString("ot", "").ifBlank { json.optString("tok", "") },
            expiresAtUnix = json.optLong("exp", 0L),
            endpoints = eps,
            tailscaleEndpoints = ts,
            tunnelUrl = json.optString("tu", "").ifBlank { json.optString("tun", "") },
            relayUrl = json.optString("ru", "").ifBlank { json.optString("relay", "") },
        )
        if (rejectExpired && parsed.isExpired) return null
        return parsed
    }

    private fun decodeStringArray(obj: JSONObject, key: String): List<String> {
        val arr = obj.optJSONArray(key) ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    private fun decodeBase64Flexible(s: String): ByteArray? {
        val decoders = listOf(
            Base64.getUrlDecoder(),
            Base64.getDecoder(),
        )
        for (dec in decoders) {
            val out = runCatching { dec.decode(s) }.getOrNull()
            if (out != null && out.isNotEmpty()) return out
        }
        return null
    }
}
