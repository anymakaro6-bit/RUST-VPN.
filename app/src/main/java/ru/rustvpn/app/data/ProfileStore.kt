package ru.rustvpn.app.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import io.nekohasekai.libbox.Libbox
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

    fun toSingBoxConfig(profile: ServerProfile): String {
        require(profile.protocol == "VLESS") {
            "На этом этапе подключение включено для VLESS. Остальные протоколы уже импортируются, их преобразователи добавлю следующим этапом."
        }
        val uri = Uri.parse(profile.rawConfig)
        val uuid = uri.userInfo?.substringBefore(':')?.takeIf { it.isNotBlank() }
            ?: error("В ссылке VLESS отсутствует UUID")
        val host = uri.host ?: error("В ссылке VLESS отсутствует адрес сервера")
        val port = if (uri.port > 0) uri.port else 443
        val query = uri.queryParameterNames.associateWith { uri.getQueryParameter(it).orEmpty() }
        val outbound = JSONObject().apply {
            put("type", "vless")
            put("tag", "proxy")
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            query["flow"]?.takeIf { it.isNotBlank() }?.let { put("flow", it) }
            query["packetEncoding"]?.takeIf { it.isNotBlank() }?.let { put("packet_encoding", it) }
            val security = query["security"].orEmpty()
            if (security.isNotBlank() && security != "none") {
                put("tls", JSONObject().apply {
                    put("enabled", true)
                    put("server_name", query["sni"]?.takeIf { it.isNotBlank() } ?: host)
                    query["alpn"]?.takeIf { it.isNotBlank() }?.let { value ->
                        put("alpn", JSONArray().apply {
                            value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { item -> put(item) }
                        })
                    }
                    query["fp"]?.takeIf { it.isNotBlank() }?.let {
                        put("utls", JSONObject().put("enabled", true).put("fingerprint", it))
                    }
                    if (query["allowInsecure"] == "1" || query["insecure"] == "1") put("insecure", true)
                    if (security == "reality") {
                        val publicKey = query["pbk"].orEmpty()
                        require(publicKey.isNotBlank()) { "Для Reality в ссылке отсутствует параметр pbk" }
                        put("reality", JSONObject().apply {
                            put("enabled", true)
                            put("public_key", publicKey)
                            query["sid"]?.takeIf { it.isNotBlank() }?.let { put("short_id", it) }
                        })
                    }
                })
            }
            val transport = query["type"].orEmpty()
            when (transport) {
                "ws" -> put("transport", JSONObject().apply {
                    put("type", "ws")
                    query["path"]?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                    query["host"]?.takeIf { it.isNotBlank() }?.let {
                        put("headers", JSONObject().put("Host", it))
                    }
                })
                "grpc" -> put("transport", JSONObject().apply {
                    put("type", "grpc")
                    query["serviceName"]?.takeIf { it.isNotBlank() }?.let { put("service_name", it) }
                })
                "httpupgrade" -> put("transport", JSONObject().apply {
                    put("type", "httpupgrade")
                    query["path"]?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                    query["host"]?.takeIf { it.isNotBlank() }?.let { put("host", it) }
                })
                "http" -> put("transport", JSONObject().apply {
                    put("type", "http")
                    query["path"]?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                    query["host"]?.takeIf { it.isNotBlank() }?.let { hostValue ->
                        put("host", JSONArray().put(hostValue))
                    }
                })
                "tcp", "" -> Unit
                "xhttp", "splithttp" -> error("Транспорт XHTTP пока не подключён к используемому ядру")
                else -> error("Неизвестный транспорт VLESS: $transport")
            }
        }
        val config = JSONObject().apply {
            put("log", JSONObject().put("level", "info"))
            put("dns", JSONObject().apply {
                put("servers", JSONArray().put(JSONObject().apply {
                    put("tag", "dns-direct")
                    put("address", "tls://1.1.1.1")
                    put("detour", "direct")
                }))
                put("final", "dns-direct")
                put("strategy", "prefer_ipv4")
            })
            put("inbounds", JSONArray().put(JSONObject().apply {
                put("type", "tun")
                put("tag", "tun-in")
                put("interface_name", "tun0")
                put("address", JSONArray().put("172.19.0.1/30"))
                put("mtu", 9000)
                put("auto_route", true)
                put("strict_route", true)
                put("stack", "system")
            }))
            put("outbounds", JSONArray()
                .put(outbound)
                .put(JSONObject().put("type", "direct").put("tag", "direct"))
                .put(JSONObject().put("type", "block").put("tag", "block")))
            put("route", JSONObject().put("final", "proxy").put("auto_detect_interface", true))
        }.toString()
        Libbox.checkConfig(config)
        return config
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
