package me.leon

import me.leon.support.*

private const val UUID_LENGTH = 36

data class SubscriptionParseReport(
    val nodes: LinkedHashSet<Sub>,
    val format: String,
    val status: String,
    val entryCount: Int,
    val errorType: String? = null,
)

object Parser {
    private val REG_SCHEMA_HASH = "(\\w+)://([^ #]+)(?:#([^#]+)?)?".toRegex()
    private val REG_SS = "([^:]+):([^@]+)@([^:]+):(\\d{1,5})/?".toRegex()
    private val REG_SSR_PARAM = "([^/]+)/\\?(.+)".toRegex()
    private val REG_TROJAN = "([^@]+)@(.+?):(\\d{1,5})/?(?:\\?(.+))?".toRegex()

    var debug = false

    fun parse(uri: String) =
        runCatching {
            when (uri.substringBefore(':')) {
                "vmess" -> parseV2ray(uri.trim())
                "ss" -> parseSs(uri.trim())
                "ssr" -> parseSsr(uri.trim())
                "trojan" -> parseTrojan(uri.trim())
                "vless" -> parseVless(uri.trim())
                "hysteria2" -> parseHysteria2(uri.trim())
                else -> NoSub
            }
        }
            .getOrDefault(NoSub)

    fun parseV2ray(uri: String): Sub =
        runCatching {
            "parseV2ray ".debug(uri)
            REG_SCHEMA_HASH.matchEntire(uri)?.run {
                groupValues[2]
                    .b64SafeDecode()
                    .also { "parseV2ray base64 decode: ".debug(it) }
                    .fromJson<V2ray>()
                    .takeIf { node -> runCatching { node.id.length == UUID_LENGTH && !node.add.contains("baidu.com") }.getOrDefault(false) }
            }
                ?: NoSub
        }
            .getOrElse {
                "parseV2ray err".debug(uri)
                println("VMess entry rejected (" + it.javaClass.simpleName + ")")
                NoSub
            }

    fun parseSs(uri: String): Sub {
        "parseSs ".debug(uri)
        REG_SCHEMA_HASH.matchEntire(uri)?.run {
            val remark = groupValues[3].urlDecode()
            "parseSs match".debug(remark)
            "parseSs match".debug(groupValues[2])
            val decoded =
                groupValues[2].takeUnless { it.contains("@") }?.b64Decode()
                // 兼容异常
                    ?: with(groupValues[2]) {
                        "${substringBefore('@').b64Decode()}${substring(indexOf('@'))}".also {
                            "parseSs b64 format correct".debug("___$it")
                        }
                    }
            decoded.also {
                "parseSs b64 decode".debug(it)
                REG_SS.matchEntire(it)?.run {
                    "parseSs ss match".debug(this.groupValues.toString())
                    return SS(groupValues[1], groupValues[2], groupValues[3], groupValues[4])
                        .apply { this.remark = remark }
                }
            }
        }
        "parseSs failed".debug(uri)
        return NoSub
    }

    fun parseSsr(uri: String): Sub {
        "parseSsr ".debug(uri)
        return runCatching {
            REG_SCHEMA_HASH.matchEntire(uri)?.run {
                groupValues[2].b64SafeDecode().split(":").run {
                    "parseSsr query".debug(this[5])
                    REG_SSR_PARAM.matchEntire(this[5])?.let {
                        "parseSsr query match".debug(it.groupValues[2])
                        val q = it.groupValues[2].queryParamMapB64()
                        "parseSsr query maps".debug(q.toString())
                        return SSR(
                            this[0],
                            this[1],
                            this[2],
                            this[3],
                            this[4],
                            it.groupValues[1].b64SafeDecode(),
                            q["obfsparam"].orEmpty(),
                            q["protoparam"].orEmpty(),
                        )
                            .apply {
                                remarks = q["remarks"].orEmpty()
                                group = q["group"].orEmpty()
                            }
                    }
                }
            }
                ?: NoSub
        }
            .getOrElse {
                "parseSsr err not match".debug(uri)
                NoSub
            }
    }

    fun parseTrojan(uri: String): Sub {
        "parseTrojan".debug(uri)
        REG_SCHEMA_HASH.matchEntire(uri)?.run {
            val remark = groupValues[3].urlDecode()
            "parseTrojan remark".debug(remark)
            groupValues[2].also {
                "parseTrojan data".debug(it)
                REG_TROJAN.matchEntire(it)?.run {
                    return Trojan(groupValues[1], groupValues[2].removeSurrounding("[", "]"), groupValues[3]).apply {
                        this.remark = remark
                        query = groupValues[4]
                    }
                }
            }
        }
        "parseTrojan ".debug("failed")
        return NoSub
    }

    fun parseVless(uri: String): Sub {
        "parseVless".debug(uri)
        REG_SCHEMA_HASH.matchEntire(uri)?.run {
            val remark = groupValues[3].urlDecode()
            "parseVless remark".debug(remark)
            groupValues[2].also {
                "parseVless data".debug(it)
                REG_TROJAN.matchEntire(it)?.run {
                    return Vless(groupValues[1], groupValues[2].removeSurrounding("[", "]"), groupValues[3]).apply {
                        this.remark = remark
                        query = groupValues[4]
                    }
                }
            }
        }
        "parseVless ".debug("failed")
        return NoSub
    }

    fun parseHysteria2(uri: String): Sub {
        "parseHysteria2".debug(uri)
        REG_SCHEMA_HASH.matchEntire(uri)?.run {
            val remark = groupValues[3].urlDecode()
            "parseHysteria2 remark".debug(remark)
            groupValues[2].also {
                "parseHysteria2 data".debug(it)
                REG_TROJAN.matchEntire(it)?.run {
                    return Hysteria2(groupValues[1], groupValues[2].removeSurrounding("[", "]"), groupValues[3]).apply {
                        this.remark = remark
                        query = groupValues[4]
                    }
                }
            }
        }
        "parseHysteria2 ".debug("failed")
        return NoSub
    }

    /**
     * Parse URI-list, Base64 subscription, and Clash YAML bodies with explicit
     * status information so source failures can be diagnosed separately.
     */
    fun parseSubscriptionContent(rawContent: String): SubscriptionParseReport {
        val raw = rawContent.trim().removePrefix("\uFEFF").trim()
        if (raw.isEmpty()) return SubscriptionParseReport(linkedSetOf(), "unknown", "empty_body", 0)

        val (data, encoding) = decodeSubscriptionContent(raw)
        if (encoding == "base64_invalid") {
            return SubscriptionParseReport(linkedSetOf(), "base64", "invalid_base64", 0, "Base64DecodeException")
        }
        if (data.isBlank()) {
            return SubscriptionParseReport(linkedSetOf(), encoding, "empty_decoded_body", 0)
        }

        val yamlLike = Regex("""(?m)^\s*proxies\s*:""").containsMatchIn(data)
        if (Regex("(?im)^[ \\t]*proxies[ \\t]*:[ \\t]*(?:null|~)?[ \\t]*(?:#.*)?$").containsMatchIn(data)) {
            return SubscriptionParseReport(linkedSetOf(), "clash-yaml", "yaml_empty", 0)
        }
        if (yamlLike) {
            return runCatching {
                val clash = data
                    .replace(Regex("""\[[^"]+?]"""), "")
                    .parseYaml<Clash>() as? Clash
                    ?: return@runCatching SubscriptionParseReport(
                        linkedSetOf(), "clash-yaml", "yaml_root_invalid", 0, "NullYamlRoot"
                    )
                // SnakeYAML may assign null when the upstream YAML says proxies: null.
                val rows = clash.proxies.orEmpty()
                val nodes = linkedSetOf<Sub>()
                rows.forEach { row ->
                    val parsed = runCatching { row.toNode() }.getOrNull()
                    if (parsed != null && parsed !is NoSub && isValidNode(parsed)) nodes.add(parsed)
                }
                val status = when {
                    nodes.isNotEmpty() -> "parsed"
                    rows.isEmpty() -> "yaml_empty"
                    else -> "yaml_no_supported_nodes"
                }
                SubscriptionParseReport(nodes, "clash-yaml", status, rows.size)
            }.getOrElse {
                SubscriptionParseReport(
                    linkedSetOf(), "clash-yaml", "yaml_parse_error", 0, it.javaClass.simpleName
                )
            }
        }

        val entries = data.lineSequence()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { it.contains("://") }
            .toList()
        val supported = setOf("vmess", "vless", "trojan", "ss", "ssr", "hysteria2")
        val supportedEntries = entries.filter { it.substringBefore("://").lowercase() in supported }
        val nodes = linkedSetOf<Sub>()
        supportedEntries.forEach { line ->
            val parsed = runCatching { parse(line.replace("/#", "#")) }.getOrNull()
            if (parsed != null && parsed !is NoSub && isValidNode(parsed)) nodes.add(parsed)
        }
        val status = when {
            nodes.isNotEmpty() -> "parsed"
            supportedEntries.isNotEmpty() -> "recognized_but_unparsed"
            entries.isNotEmpty() -> "unsupported_protocols"
            else -> "unsupported_format"
        }
        return SubscriptionParseReport(
            nodes = nodes,
            format = if (encoding.startsWith("base64")) encoding else if (entries.isEmpty()) encoding else "uri-list",
            status = status,
            entryCount = entries.size,
        )
    }

    private fun decodeSubscriptionContent(raw: String): Pair<String, String> {
        if (raw.contains("://") || Regex("(?m)^\\s*proxies\\s*:").containsMatchIn(raw)) {
            return raw to "plain"
        }
        val compact = raw.filterNot { it.isWhitespace() }
        if (compact.length < 16 || !compact.matches(Regex("^[A-Za-z0-9+/=_-]+$"))) {
            return raw to "plain"
        }
        return runCatching {
            val urlSafe = compact.contains('-') || compact.contains('_')
            val normalized = compact.replace('-', '+').replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            val bytes = java.util.Base64.getDecoder().decode(padded)
            String(bytes, java.nio.charset.StandardCharsets.UTF_8) to if (urlSafe) "base64url" else "base64"
        }.getOrElse {
            raw to "base64_invalid"
        }
    }

    private fun isValidNode(node: Sub): Boolean =
        runCatching {
            if (node is NoSub) {
                false
            } else {
                // Gson/SnakeYAML can inject null into Kotlin non-null data-class
                // constructor fields. Force hashCode and every field used later
                // while still inside this guard, before adding to a LinkedHashSet.
                node.hashCode()
                val server = node.SERVER
                val port = node.serverPort
                val validConfigFields =
                    when (node) {
                        is V2ray -> {
                            node.aid.length >= 0 && node.scy.length >= 0 && node.net.length >= 0 &&
                                node.ps.length >= 0 && node.host.length >= 0 && node.path.length >= 0 &&
                                node.tls.length >= 0 && node.sni.length >= 0 && node.type.length >= 0
                        }
                        is SS -> node.method.isNotBlank() && node.pwd.isNotBlank() && node.remark.length >= 0
                        is SSR -> {
                            node.method.isNotBlank() && node.protocol.isNotBlank() && node.password.isNotBlank() &&
                                node.obfs.length >= 0 && node.obfs_param.length >= 0 &&
                                node.protocol_param.length >= 0 && node.remarks.length >= 0 && node.group.length >= 0
                        }
                        is Trojan -> node.password.isNotBlank() && node.query.length >= 0 && node.remark.length >= 0
                        is Vless -> node.uuid.isNotBlank() && node.query.length >= 0 && node.remark.length >= 0
                        is Hysteria2 -> node.uuid.isNotBlank() && node.query.length >= 0 && node.remark.length >= 0
                        else -> false
                    }
                server.isNotBlank() && port in 1..65535 && validConfigFields
            }
        }.getOrDefault(false)

    private fun parseFromFileSub(path: String): LinkedHashSet<Sub> =
        parseSubscriptionContent(path.readText()).nodes

    private fun parseFromNetwork(url: String): LinkedHashSet<Sub> {
        val body = runCatching { url.readFromNet() }.getOrElse {
            println("Subscription fetch failed: ${safeSourceLabel(url)} (${it.javaClass.simpleName})")
            return linkedSetOf()
        }
        val report = parseSubscriptionContent(body)
        if (report.nodes.isEmpty() && report.status != "empty_body") {
            println(
                "Subscription parse: ${safeSourceLabel(url)} status=${report.status} " +
                    "format=${report.format} entries=${report.entryCount} " +
                    "error=${report.errorType.orEmpty()}"
            )
        }
        return report.nodes
    }

    fun parseFromSub(uri: String) =
        when {
            uri.startsWith("http") -> parseFromNetwork(uri)
            uri.startsWith("/") -> parseFromFileSub(uri)
            "^[A-Za-z]:".toRegex().find(uri) != null -> parseFromFileSub(uri)
            else -> linkedSetOf()
        }

    private fun safeSourceLabel(url: String): String =
        runCatching { java.net.URI(url).host.orEmpty() }
            .getOrDefault("source")
            .ifBlank { "source" }
            .take(80)

    fun String.debug(extra: String = "") {
        if (debug) println("$this $extra")
    }
}
