package ru.rustvpn.app.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID

data class ServerProfile(
    val id: String,
    val name: String,
    val protocol: String,
    val server: String,
    val rawConfig: String
)

object ProfileStore {
    private const val PREFS = "rust_vpn_profiles"
    private const val KEY = "profiles"

    fun load(context: Context): List<ServerProfile> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                ServerProfile(
                    item.getString("id"), item.getString("name"),
                    item.getString("protocol"), item.getString("server"),
                    item.getString("rawConfig")
                )
            }
        }.getOrDefault(emptyList())
    }

    fun add(context: Context, input: String): List<ServerProfile> {
        val parsed = parse(input)
        val all = (load(context) + parsed).distinctBy { it.rawConfig }
        val array = JSONArray()
        all.forEach { profile ->
            array.put(JSONObject().apply {
                put("id", profile.id)
                put("name", profile.name)
                put("protocol", profile.protocol)
                put("server", profile.server)
                put("rawConfig", profile.rawConfig)
            })
        }
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).commit()) {
            "Не удалось сохранить конфигурации"
        }
        return all
    }

    private fun parse(input: String): List<ServerProfile> {
        val text = input.trim()
        require(text.isNotEmpty()) { "Вставь ссылку или подписку" }
        val candidates = decodeSubscription(text).lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val profiles = candidates.mapNotNull { line -> parseOne(line) }
        require(profiles.isNotEmpty()) {
            "Не найдены поддерживаемые ссылки. Поддерживаются VLESS, VMess, Trojan, Shadowsocks, Hysteria2, TUIC и WireGuard."
        }
        return profiles
    }

    private fun decodeSubscription(value: String): String {
        if (value.contains("://")) return value
        val compact = value.replace("\\s".toRegex(), "")
        val decoded = runCatching {
            String(Base64.decode(compact, Base64.DEFAULT or Base64.URL_SAFE or Base64.NO_WRAP), StandardCharsets.UTF_8)
        }.getOrNull()
        return if (decoded != null && decoded.contains("://")) decoded else value
    }

    private fun parseOne(raw: String): ServerProfile? {
        val scheme = raw.substringBefore("://", "").lowercase()
        val supported = mapOf(
            "vless" to "VLESS", "vmess" to "VMess", "trojan" to "Trojan",
            "ss" to "Shadowsocks", "shadowsocks" to "Shadowsocks",
            "hysteria2" to "Hysteria 2", "hy2" to "Hysteria 2",
            "tuic" to "TUIC", "wireguard" to "WireGuard"
        )
        val protocol = supported[scheme] ?: return null
        if (scheme == "vmess") {
            val payload = raw.substringAfter("://", "")
            val jsonText = runCatching {
                String(Base64.decode(payload, Base64.DEFAULT or Base64.URL_SAFE or Base64.NO_WRAP), StandardCharsets.UTF_8)
            }.getOrNull()
            val json = runCatching { JSONObject(jsonText ?: "") }.getOrNull() ?: return null
            val server = json.optString("add")
            if (server.isBlank()) return null
            val name = json.optString("ps").ifBlank { "$protocol — $server" }
            return ServerProfile(UUID.randomUUID().toString(), name, protocol, server, raw)
        }
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val server = uri.host ?: return null
        val fragment = uri.fragment?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        val name = fragment?.takeIf { it.isNotBlank() } ?: "$protocol — $server"
        return ServerProfile(UUID.randomUUID().toString(), name, protocol, server, raw)
    }
}
