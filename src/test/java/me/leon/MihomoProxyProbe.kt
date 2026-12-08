package me.leon

import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import me.leon.support.b64Encode
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.Yaml

/**
 * Verifies a real protocol connection and an HTTPS request through Mihomo.
 * A TCP socket check alone is never counted as a verified proxy.
 */
object MihomoProxyProbe {
    private val TEST_URLS = listOf(
        "https://www.cloudflare.com/cdn-cgi/trace",
        "https://www.google.com/generate_204",
        "https://www.microsoft.com/",
    )
    private const val SPEED_URL = "https://speed.cloudflare.com/__down?bytes=262144"
    private const val API_SECRET = "mianfeijiedian-ci-probe"

    private data class RequestMetrics(
        val status: Int,
        val latencyMs: Long,
        val downloadMbps: Double?,
        val errorType: String = "",
        val errorDetail: String = "",
        val testEndpoint: String = "",
        val endpointTrace: String = "",
    )

    private data class VerifiedProxy(
        val node: Sub,
        val latencyMs: Long,
        val downloadMbps: Double?,
    )

    private data class ProbeCheck(
        val protocol: String,
        val result: String,
        val httpStatus: Int? = null,
        val latencyMs: Long? = null,
        val downloadMbps: Double? = null,
        val errorType: String = "",
        val errorDetail: String = "",
        val elapsedMs: Long = 0,
        val sourceFlow: String = "",
        val serializedFlow: String = "",
        val mihomoErrorDetail: String = "",
        val testEndpoint: String = "",
        val endpointTrace: String = "",
    )
    private const val MIXED_PORT = 17890
    private const val CONTROLLER_PORT = 17891

    fun probe(nodes: List<Sub>, maxCandidates: Int = 18): List<Sub> {
        val binaryPath = System.getenv("MIHOMO_BINARY")
            ?: throw IllegalStateException("MIHOMO_BINARY is required for live proxy validation")
        val binary = File(binaryPath)
        require(binary.isFile && binary.canExecute()) { "Mihomo executable is missing or not executable" }

        val candidates = balancedCandidates(nodes, maxCandidates)
        val passed = mutableListOf<VerifiedProxy>()
        val checks = mutableListOf<ProbeCheck>()
        var tested = 0
        var coreStartFailures = 0

        candidates.forEach { node ->
            val unsupportedFlow = unsupportedLegacyXtlsFlow(node)
            if (unsupportedFlow != null) {
                checks.add(ProbeCheck(
                    protocolName(node),
                    "unsupported",
                    errorType = "unsupported_xtls_flow",
                    errorDetail = "Mihomo does not support legacy flow: $unsupportedFlow",
                ))
                println(
                    "PROXY_CHECK protocol=${protocolName(node)} result=unsupported " +
                        "error_type=unsupported_xtls_flow flow=$unsupportedFlow"
                )
                return@forEach
            }

            val proxy = proxyMap(node, "candidate")
            if (proxy == null) {
                val protocol = protocolName(node)
                checks.add(ProbeCheck(protocol, "unsupported"))
                println("PROXY_CHECK protocol=$protocol result=unsupported")
                return@forEach
            }

            // Defense in depth: validate the exact proxy map that will be sent to Mihomo.
            // This also catches legacy flows if a future parser/model bypasses the VLESS check.
            val mappedUnsupportedFlow = unsupportedLegacyXtlsFlow(proxy)
            if (mappedUnsupportedFlow != null) {
                checks.add(ProbeCheck(
                    protocolName(node),
                    "unsupported",
                    errorType = "unsupported_xtls_flow_config_guard",
                    errorDetail = "Mihomo config contains unsupported legacy flow: $mappedUnsupportedFlow",
                ))
                println(
                    "PROXY_CHECK protocol=${protocolName(node)} result=unsupported " +
                        "error_type=unsupported_xtls_flow_config_guard flow=$mappedUnsupportedFlow"
                )
                return@forEach
            }

            tested++
            val directory = Files.createTempDirectory("mihomo-node-probe-").toFile()
            val configFile = File(directory, "config.yaml")
            val processLog = File(directory, "mihomo.log")
            var process: Process? = null
            val startedAt = System.currentTimeMillis()

            try {
                configFile.writeText(configYaml(proxy))
                process = ProcessBuilder(
                    binary.absolutePath,
                    "-f",
                    configFile.absolutePath,
                    "-d",
                    directory.absolutePath,
                ).redirectErrorStream(true).redirectOutput(processLog).start()

                if (!waitForController(process)) {
                    coreStartFailures++
                    val startupDetail = readMihomoErrorLog(processLog, node)
                    checks.add(ProbeCheck(protocolName(node), "core_start_failed",
                        errorType = "controller_not_ready",
                        errorDetail = "Mihomo controller did not become ready",
                        elapsedMs = System.currentTimeMillis() - startedAt,
                        sourceFlow = safeFlowTrace(node),
                        serializedFlow = proxy["flow"]?.toString().orEmpty(),
                        mihomoErrorDetail = startupDetail))
                    println(
                        "PROXY_CHECK protocol=${protocolName(node)} result=core_start_failed " +
                            "error_detail=${startupDetail.take(180)}"
                    )
                    return@forEach
                }

                if (!selectProxy()) {
                    checks.add(ProbeCheck(protocolName(node), "selector_failed",
                        errorType = "controller_selector_rejected",
                        elapsedMs = System.currentTimeMillis() - startedAt))
                    println("PROXY_CHECK protocol=${protocolName(node)} result=selector_failed")
                    return@forEach
                }

                val metrics = requestThroughProxy()
                val success = metrics.status in 200..299
                if (success) {
                    passed.add(VerifiedProxy(node, metrics.latencyMs, metrics.downloadMbps))
                }
                checks.add(ProbeCheck(
                    protocolName(node),
                    if (success) "pass" else "request_failed",
                    metrics.status,
                    metrics.latencyMs.takeIf { it != Long.MAX_VALUE },
                    metrics.downloadMbps,
                    metrics.errorType,
                    metrics.errorDetail,
                    elapsedMs = System.currentTimeMillis() - startedAt,
                    mihomoErrorDetail = if (success) "" else readMihomoErrorLog(processLog, node),
                    testEndpoint = metrics.testEndpoint,
                    endpointTrace = metrics.endpointTrace,
                ))
                val speed = metrics.downloadMbps
                    ?.let { String.format(java.util.Locale.US, "%.2f", it) }
                    ?: "n/a"
                println(
                    "PROXY_CHECK protocol=${protocolName(node)} " +
                        "result=${if (success) "pass" else "request_failed"} " +
                        "http_status=${metrics.status} latency_ms=${metrics.latencyMs} " +
                        "download_mbps=$speed process_elapsed_ms=${System.currentTimeMillis() - startedAt}"
                )
            } catch (error: Exception) {
                checks.add(ProbeCheck(protocolName(node), "error",
                    errorType = error.javaClass.simpleName,
                    elapsedMs = System.currentTimeMillis() - startedAt,
                    mihomoErrorDetail = readMihomoErrorLog(processLog, node)))
                println(
                    "PROXY_CHECK protocol=${protocolName(node)} " +
                        "result=error error_type=${error.javaClass.simpleName}"
                )
            } finally {
                process?.let {
                    it.destroy()
                    if (!it.waitFor(1, TimeUnit.SECONDS)) {
                        it.destroyForcibly()
                        it.waitFor(1, TimeUnit.SECONDS)
                    }
                }
                directory.walkBottomUp().forEach { it.delete() }
            }
        }

        val ranked = passed.sortedWith(
            compareBy<VerifiedProxy> { it.latencyMs }
                .thenByDescending { it.downloadMbps ?: -1.0 }
        )
        writeProbeMetrics(ranked)
        writeProbeChecks(checks)
        println(
            "MIHOMO_PROBE_SUMMARY candidates=${candidates.size} tested=${tested} " +
                "passed=${ranked.size} core_start_failures=${coreStartFailures} " +
                "fastest_latency_ms=${ranked.firstOrNull()?.latencyMs ?: -1}"
        )
        return ranked.map { it.node }
    }

    fun clashSubscriptionYaml(nodes: List<Sub>): String {
        val proxies = nodes.mapIndexedNotNull { index, node ->
            proxyMap(node, "verified-${(index + 1).toString().padStart(3, '0')}")
        }
        val options = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isPrettyFlow = true
        }
        return Yaml(options).dump(linkedMapOf("proxies" to proxies))
    }

    // V2Ray-compatible output excludes SSR and Hysteria2, which are not Xray/V2Ray protocols.
    fun v2raySubscription(nodes: List<Sub>): String =
        nodes.filter { it is V2ray || it is Vless || it is Trojan || it is SS }
            .joinToString("\n") { it.toUri() }
            .b64Encode()

    private fun configYaml(proxy: Map<String, Any>): String {
        val config = linkedMapOf<String, Any>(
            "mixed-port" to MIXED_PORT,
            "allow-lan" to false,
            "bind-address" to "127.0.0.1",
            "mode" to "rule",
            "log-level" to "debug",
            "external-controller" to "127.0.0.1:$CONTROLLER_PORT",
            "secret" to API_SECRET,
            "proxies" to listOf(proxy),
            "proxy-groups" to listOf(
                linkedMapOf(
                    "name" to "PROBE",
                    "type" to "select",
                    "proxies" to listOf("candidate"),
                )
            ),
            "rules" to listOf("MATCH,PROBE"),
        )
        val options = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isPrettyFlow = true
        }
        return Yaml(options).dump(config)
    }

    /** Legacy XTLS flow names are rejected by the current Mihomo core. */
    internal fun unsupportedLegacyXtlsFlow(node: Sub): String? {
        if (node !is Vless) return null
        // Inspect every flow parameter, including duplicate or percent-encoded keys.
        // Some feeds double-encode query values; decode at most twice for classification.
        return queryValues(node.query, "flow")
            .firstNotNullOfOrNull { unsupportedLegacyXtlsFlow(it) }
    }

    /** Only emits the VLESS flow query value; never includes endpoint or credential data. */
    private fun safeFlowTrace(node: Sub): String =
        if (node is Vless) queryValues(node.query, "flow")
            .joinToString("|") { it.take(80) }
        else ""

    private fun queryValues(query: String, targetKey: String): List<String> =
        query.trimStart('?').split("&").mapNotNull { part ->
            val rawKey = part.substringBefore("=")
            val rawValue = part.substringAfter("=", "")
            val key = decodeQueryComponent(rawKey)
            if (key.equals(targetKey, ignoreCase = true)) decodeQueryComponent(rawValue) else null
        }

    private fun decodeQueryComponent(raw: String): String {
        var value = raw
        repeat(2) {
            val decoded = runCatching {
                URLDecoder.decode(value, StandardCharsets.UTF_8)
            }.getOrDefault(value)
            if (decoded == value) return value
            value = decoded
        }
        return value
    }

    /** Checks the exact normalized flow value that would be serialized into Mihomo config. */
    internal fun unsupportedLegacyXtlsFlow(proxy: Map<String, Any>): String? =
        unsupportedLegacyXtlsFlow(proxy["flow"]?.toString())

    private fun unsupportedLegacyXtlsFlow(value: String?): String? {
        // Subscription feeds may percent-encode or pad query values with whitespace.
        // Normalize before matching so legacy flows never reach Mihomo config parsing.
        val flow = value?.trim()?.lowercase() ?: return null
        // Some malformed feeds append transport/port fragments to legacy XTLS values,
        // e.g. "xtls-rprx-direct-udp443". These are still invalid legacy-flow variants.
        return listOf("xtls-rprx-direct", "xtls-rprx-origin")
            .firstOrNull { flow == it || flow.startsWith("$it-") }
    }

    internal fun proxyMap(node: Sub, name: String): LinkedHashMap<String, Any>? {
        if (node is NoSub || node.serverPort !in 1..65535 || node.SERVER.isBlank()) return null
        val map = linkedMapOf<String, Any>(
            "name" to name,
            "server" to node.SERVER.removeSurrounding("[", "]"),
            "port" to node.serverPort,
        )

        when (node) {
            is V2ray -> {
                map["type"] = "vmess"
                map["uuid"] = node.id
                map["alterId"] = node.aid.toIntOrNull() ?: 0
                map["cipher"] = node.scy.ifBlank { "auto" }
                if (node.tls.isNotBlank()) map["tls"] = true
                if (node.sni.isNotBlank()) map["servername"] = node.sni
                if (node.net.isNotBlank() && node.net != "tcp") map["network"] = node.net
                if (node.net == "ws") {
                    val ws = linkedMapOf<String, Any>()
                    if (node.path.isNotBlank()) ws["path"] = node.path
                    if (node.host.isNotBlank()) ws["headers"] = mapOf("Host" to node.host)
                    map["ws-opts"] = ws
                }
                if (node.net == "grpc" && node.path.isNotBlank()) {
                    map["grpc-opts"] = mapOf("grpc-service-name" to node.path)
                }
            }
            is SS -> {
                map["type"] = "ss"
                map["cipher"] = node.method
                map["password"] = node.pwd
                map["udp"] = true
            }
            is SSR -> {
                map["type"] = "ssr"
                map["cipher"] = node.method
                map["password"] = node.password
                map["protocol"] = node.protocol
                map["obfs"] = node.obfs
                if (node.obfs_param.isNotBlank()) map["obfs-param"] = node.obfs_param
                if (node.protocol_param.isNotBlank()) map["protocol-param"] = node.protocol_param
            }
            is Trojan -> {
                val query = queryMap(node.query)
                map["type"] = "trojan"
                map["password"] = node.password
                map["tls"] = true
                query["sni"]?.takeIf { it.isNotBlank() }?.let {
                    map["sni"] = it
                    map["servername"] = it
                }
                if (isInsecure(query)) map["skip-cert-verify"] = true
            }
            is Vless -> {
                val query = queryMap(node.query)
                map["type"] = "vless"
                map["uuid"] = node.uuid
                val security = query["security"].orEmpty().lowercase()
                val tlsEnabled = security == "tls" || security == "reality" || query["sni"].orEmpty().isNotBlank()
                if (tlsEnabled) map["tls"] = true
                query["sni"]?.takeIf { it.isNotBlank() }?.let { map["servername"] = it }
                // Re-check the original query at the final serialization boundary.
                // This catches duplicate, encoded-key, and double-encoded legacy flow values.
                if (unsupportedLegacyXtlsFlow(node) != null) return null
                val flow = query["flow"]?.trim()?.lowercase()
                flow?.takeIf { it.isNotBlank() }?.let { map["flow"] = it }
                query["fp"]?.takeIf { it.isNotBlank() }?.let { map["client-fingerprint"] = it }
                if (security == "reality") {
                    val reality = linkedMapOf<String, String>()
                    query["pbk"]?.takeIf { it.isNotBlank() }?.let { reality["public-key"] = it }
                    query["sid"]?.takeIf { it.isNotBlank() }?.let { reality["short-id"] = it }
                    if (reality.isNotEmpty()) map["reality-opts"] = reality
                    if (!map.containsKey("client-fingerprint")) map["client-fingerprint"] = "chrome"
                }
                val network = query["type"].orEmpty()
                if (network.isNotBlank() && network != "tcp") map["network"] = network
                if (network == "ws") {
                    val ws = linkedMapOf<String, Any>()
                    query["path"]?.takeIf { it.isNotBlank() }?.let { ws["path"] = it }
                    query["host"]?.takeIf { it.isNotBlank() }?.let { ws["headers"] = mapOf("Host" to it) }
                    map["ws-opts"] = ws
                }
                if (network == "grpc") {
                    query["serviceName"]?.takeIf { it.isNotBlank() }?.let {
                        map["grpc-opts"] = mapOf("grpc-service-name" to it)
                    }
                }
            }
            is Hysteria2 -> {
                val query = queryMap(node.query)
                map["type"] = "hysteria2"
                map["password"] = node.uuid
                query["sni"]?.takeIf { it.isNotBlank() }?.let {
                    map["sni"] = it
                    map["servername"] = it
                }
                query["obfs"]?.takeIf { it.isNotBlank() }?.let { map["obfs"] = it }
                query["obfs-password"]?.takeIf { it.isNotBlank() }?.let { map["obfs-password"] = it }
                if (isInsecure(query)) map["skip-cert-verify"] = true
            }
            else -> return null
        }
        return map
    }

    private fun queryMap(query: String): Map<String, String> =
        query.trimStart('?').split("&")
            .filter { it.isNotBlank() }
            .mapNotNull { part ->
                val key = part.substringBefore("=").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val value = part.substringAfter("=", "")
                key to runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8) }.getOrDefault(value)
            }.toMap()

    private fun isInsecure(query: Map<String, String>): Boolean =
        query["allowInsecure"] == "1" ||
            query["allowInsecure"]?.equals("true", ignoreCase = true) == true ||
            query["insecure"] == "1" ||
            query["insecure"]?.equals("true", ignoreCase = true) == true

    private fun readMihomoErrorLog(logFile: File, node: Sub): String =
        if (!logFile.isFile) {
            ""
        } else {
            val lines = logFile.readLines().filter { it.isNotBlank() }
            // Prefer actual warnings/errors; retain a small tail only as fallback context.
            val diagnosticLines = lines.filter {
                it.contains("level=warning") || it.contains("level=error") ||
                    it.contains("level=debug") && (
                        it.contains("dial") || it.contains("handshake") ||
                        it.contains("proxy") || it.contains("connect")
                    )
            }.takeLast(12).ifEmpty { lines.takeLast(8) }
            val detail = diagnosticLines.joinToString(" | ")
                .replace(Regex("[\\r\\n]+"), " ")
            redactProbeSecrets(detail, node).take(600)
        }

    /** Redacts node endpoints and credentials before runtime logs enter CI artifacts. */
    internal fun redactProbeSecrets(detail: String, node: Sub): String {
        val secrets = buildList {
            add(node.SERVER)
            when (node) {
                is V2ray -> add(node.id)
                is SS -> add(node.pwd)
                is SSR -> add(node.password)
                is Trojan -> add(node.password)
                is Vless -> add(node.uuid)
                is Hysteria2 -> add(node.uuid)
                else -> Unit
            }
        }.filter { it.isNotBlank() }.distinct()
        return secrets.fold(detail) { text, secret ->
            text.replace(secret, "[redacted]", ignoreCase = true)
        }
    }

    private fun waitForController(process: Process): Boolean {
        repeat(40) {
            if (!process.isAlive) return false
            val ready = runCatching {
                val connection =
                    URL("http://127.0.0.1:$CONTROLLER_PORT/version").openConnection() as HttpURLConnection
                connection.connectTimeout = 300
                connection.readTimeout = 300
                connection.setRequestProperty("Authorization", "Bearer $API_SECRET")
                val code = connection.responseCode
                connection.disconnect()
                code in 200..299
            }.getOrDefault(false)
            if (ready) return true
            Thread.sleep(200)
        }
        return false
    }

    private fun selectProxy(): Boolean =
        runCatching {
            val connection =
                URL("http://127.0.0.1:$CONTROLLER_PORT/proxies/PROBE").openConnection() as HttpURLConnection
            connection.requestMethod = "PUT"
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $API_SECRET")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write("{\"name\":\"candidate\"}".toByteArray()) }
            val code = connection.responseCode
            connection.disconnect()
            code in 200..299
        }.getOrDefault(false)

    private fun requestThroughProxy(): RequestMetrics {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", MIXED_PORT))
        var lastStatus = -1
        var lastLatency = Long.MAX_VALUE
        var lastErrorType = ""
        var lastErrorDetail = ""
        var lastEndpoint = ""
        val endpointAttempts = mutableListOf<String>()

        // A single public test host can be blocked or rate-limited independently.
        // Accept a node only if at least one independent HTTPS endpoint succeeds.
        for (endpoint in TEST_URLS) {
            lastEndpoint = endpoint
            val endpointHost = runCatching { URL(endpoint).host }.getOrDefault("unknown")
            var endpointErrorType = ""
            var endpointErrorDetail = ""
            val status = runCatching {
                val connection = URL(endpoint).openConnection(proxy) as HttpURLConnection
                connection.connectTimeout = 5000
                connection.readTimeout = 8000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", "mianfeijiedian-proxy-check/1.0")
                try {
                    val started = System.nanoTime()
                    val code = connection.responseCode
                    lastLatency = (System.nanoTime() - started) / 1_000_000
                    if (code in 200..299) {
                        connection.inputStream.use { it.readBytes() }
                    }
                    code
                } finally {
                    connection.disconnect()
                }
            }.getOrElse { error ->
                endpointErrorType = error.javaClass.simpleName
                endpointErrorDetail = generateSequence(error as Throwable?) { it.cause }
                    .take(4)
                    .joinToString(" <- ") { cause ->
                        "${cause.javaClass.simpleName}:${cause.message.orEmpty().replace(Regex("[\\r\\n]+"), " ")}"
                    }
                    .take(300)
                -1
            }
            lastStatus = status
            lastErrorType = endpointErrorType
            lastErrorDetail = endpointErrorDetail
            endpointAttempts.add("$endpointHost:$status:${endpointErrorType.ifBlank { "none" }}")
            if (status in 200..299) {
                val speed = measureDownloadMbps(proxy)
                return RequestMetrics(status, lastLatency, speed, "", "", endpoint, endpointAttempts.joinToString("|"))
            }
            if (lastErrorType.isBlank()) {
                lastErrorType = "HttpStatus"
                lastErrorDetail = "HTTPS endpoint returned HTTP $status"
            }
        }
        return RequestMetrics(lastStatus, lastLatency, null, lastErrorType, lastErrorDetail, lastEndpoint, endpointAttempts.joinToString("|"))
    }

    /**
     * Measures a separate 256 KiB HTTPS download. A speed-test failure does not
     * invalidate a proxy that already passed the protocol and HTTPS request check.
     */
    private fun measureDownloadMbps(proxy: Proxy): Double? =
        runCatching {
            val connection = URL(SPEED_URL).openConnection(proxy) as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 12000
            connection.instanceFollowRedirects = false
            try {
                val started = System.nanoTime()
                val status = connection.responseCode
                if (status !in 200..299) {
                    null
                } else {
                    val bytes = connection.inputStream.use { it.readBytes().size }
                    val seconds = (System.nanoTime() - started) / 1_000_000_000.0
                    if (bytes > 0 && seconds > 0.0) {
                        bytes * 8.0 / seconds / 1_000_000.0
                    } else {
                        null
                    }
                }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()

    private fun writeProbeChecks(checks: List<ProbeCheck>) {
        val directory = File("build/reports/subscription-diagnostics").apply { mkdirs() }
        val csv = buildString {
            appendLine("protocol,result,http_status,response_latency_ms,download_mbps,error_type,error_detail,elapsed_ms,source_flow,serialized_flow,mihomo_error_detail,test_endpoint,endpoint_trace")
            checks.forEach { check ->
                appendLine(listOf(
                    check.protocol,
                    check.result,
                    check.httpStatus?.toString().orEmpty(),
                    check.latencyMs?.toString().orEmpty(),
                    check.downloadMbps?.let { String.format(java.util.Locale.US, "%.2f", it) }.orEmpty(),
                    check.errorType,
                    check.errorDetail,
                    check.elapsedMs.toString(),
                    check.sourceFlow,
                    check.serializedFlow,
                    check.mihomoErrorDetail,
                    check.testEndpoint,
                    check.endpointTrace,
                ).joinToString(",") { "\"${it.replace("\"", "\"\"")}\"" })
            }
        }
        File(directory, "probe-checks.csv").writeText(csv)
    }

    private fun writeProbeMetrics(results: List<VerifiedProxy>) {
        val directory = File("build/reports/subscription-diagnostics").apply { mkdirs() }
        val csv = buildString {
            appendLine("protocol,response_latency_ms,download_mbps")
            results.forEach { result ->
                val speed = result.downloadMbps
                    ?.let { String.format(java.util.Locale.US, "%.2f", it) }
                    .orEmpty()
                appendLine(protocolName(result.node) + "," + result.latencyMs + "," + speed)
            }
        }
        File(directory, "proxy-metrics.csv").writeText(csv)
    }

    private fun balancedCandidates(nodes: List<Sub>, limit: Int): List<Sub> {
        // Reorder candidates within each protocol by a stable connection-key hash.
        // This avoids repeatedly probing the same early entries from large feeds.
        val groups = nodes.filterNot { it is NoSub || it.methodUnSupported() }
            .groupBy { protocolName(it) }
            .mapValues { (_, values) -> values.sortedBy(::candidateRank) }
            .toSortedMap()
        val positions = groups.keys.associateWith { 0 }.toMutableMap()
        val result = mutableListOf<Sub>()
        while (result.size < limit) {
            var added = false
            groups.forEach { (key, values) ->
                val position = positions[key] ?: 0
                if (position < values.size && result.size < limit) {
                    result.add(values[position])
                    positions[key] = position + 1
                    added = true
                }
            }
            if (!added) break
        }
        return result
    }

    private fun candidateRank(node: Sub): String =
        MessageDigest.getInstance("SHA-256")
            .digest(node.connectionKey().toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun protocolName(node: Sub): String =
        when (node) {
            is V2ray -> "vmess"
            is Vless -> "vless"
            is Trojan -> "trojan"
            is SS -> "ss"
            is SSR -> "ssr"
            is Hysteria2 -> "hysteria2"
            else -> "unknown"
        }
}
