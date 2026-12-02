package me.leon

import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import me.leon.support.readLines
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

@EnabledIfEnvironmentVariable(named = "RUN_SUBSCRIPTION_INTEGRATION", matches = "true")
class LiveQualityTest {
    private data class Fetch(val status: Int?, val body: String, val error: String? = null)
    private data class SourceListRow(
        val label: String,
        val http: Int?,
        val outcome: String,
        val discovered: Int,
        val millis: Long,
        val error: String?,
    )
    private data class SourceListFetch(val row: SourceListRow, val urls: List<String>)
    private data class Row(
        val label: String,
        val http: Int?,
        val outcome: String,
        val format: String,
        val entries: Int,
        val count: Int,
        val millis: Long,
        val error: String?,
        val nodes: List<Sub>,
    )

    @Test
    fun fetchClassifyProbeAndExport() = runBlocking {
        val gate = Semaphore(12)
        val direct = "$ROOT/pool/subs".readLines()
            .map { expandDateTokens(it.trim()) }
            .filter(::isHttp)
        val listUrls = "$ROOT/pool/sublists".readLines()
            .map { expandDateTokens(it.trim()) }
            .filter(::isHttp)

        // Match the crawler's date-token expansion before fetching dynamic sources.
        val listResults = listUrls.map { url ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val startedAt = System.currentTimeMillis()
                    val got = fetch(url)
                    val discovered = if (got.error == null && got.status?.let { it in 200..299 } == true) {
                        got.body.lineSequence()
                            .map { expandDateTokens(it.trim()) }
                            .filter(::isHttp)
                            .toList()
                    } else {
                        emptyList()
                    }
                    val outcome = when {
                        got.error != null -> "fetch_error"
                        got.status?.let { it in 200..299 } != true -> "http_error"
                        discovered.isEmpty() -> "parsed_empty"
                        else -> "parsed"
                    }
                    val row = SourceListRow(
                        label(url),
                        got.status,
                        outcome,
                        discovered.size,
                        System.currentTimeMillis() - startedAt,
                        got.error,
                    )
                    println(
                        "SOURCE_LIST ${row.label} http=${row.http ?: "error"} " +
                            "outcome=${row.outcome} discovered=${row.discovered} " +
                            "elapsed_ms=${row.millis} error=${row.error.orEmpty()}"
                    )
                    SourceListFetch(row, discovered)
                }
            }
        }.awaitAll()

        val sourceListRows = listResults.map { it.row }
        val dynamic = listResults.flatMap { it.urls }
        val uniqueDynamicSources = dynamic.distinct().size
        // Optional frozen input list lets the independent Subs-Check PRO comparison
        // consume exactly the same subscription URLs in this workflow run.
        val sourceOverride = System.getenv("SUBS_CHECK_SOURCE_LIST")
            ?.takeIf { it.isNotBlank() }
            ?.let { path ->
                File(path).takeIf { it.isFile }?.readLines()
                    ?.map { it.trim() }
                    ?.filter(::isHttp)
                    ?.distinct()
            }
        val sources = sourceOverride ?: (direct + dynamic).distinct()
        println(
            "SOURCE_DISCOVERY direct=${direct.size} list_urls=${listUrls.size} " +
                "dynamic_urls=${dynamic.size} unique_dynamic_urls=${uniqueDynamicSources} " +
                "unique_sources=${sources.size} frozen_override=${sourceOverride != null}"
        )

        // Export the exact URL set used by this Kotlin run so the independent
        // Subs-Check PRO engine can consume the identical frozen inputs.
        System.getenv("SUBS_CHECK_SOURCE_LIST_EXPORT")
            ?.takeIf { it.isNotBlank() }
            ?.let { exportPath ->
                val target = File(exportPath)
                target.parentFile?.mkdirs()
                target.writeText(sources.joinToString("\\n") + "\\n", StandardCharsets.UTF_8)
                println("SOURCE_LIST_EXPORTED count=${sources.size}")
            }

        assertTrue(sources.isNotEmpty(), "No public subscription source configured")

        val rows = sources.map { source ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val start = System.currentTimeMillis()
                    val got = fetch(source)
                    val report = if (got.error == null && got.status?.let { it in 200..299 } == true) {
                        Parser.parseSubscriptionContent(got.body)
                    } else null
                    val outcome = when {
                        got.error != null -> "fetch_error"
                        got.status?.let { it in 200..299 } != true -> "http_error"
                        report == null -> "parse_not_run"
                        else -> report.status
                    }
                    val row = Row(
                        label(source), got.status, outcome, report?.format ?: "not-fetched",
                        report?.entryCount ?: 0, report?.nodes?.size ?: 0,
                        System.currentTimeMillis() - start, got.error ?: report?.errorType,
                        report?.nodes?.toList().orEmpty(),
                    )
                    println(
                        "SOURCE ${row.label} http=${row.http ?: "error"} format=${row.format} " +
                            "outcome=${row.outcome} entries=${row.entries} nodes=${row.count} " +
                            "elapsed_ms=${row.millis} error=${row.error.orEmpty()}"
                    )
                    row
                }
            }
        }.awaitAll()

        val nodes = rows.flatMap { it.nodes }.distinctBy { it.connectionKey() }
        val counts = rows.groupingBy { it.outcome }.eachCount().toSortedMap()
        println(
            "SUMMARY sources=${sources.size} parsed_sources=${rows.count { it.count > 0 }} " +
                "unique_nodes=${nodes.size} outcomes=" +
                counts.entries.joinToString(",") { "${it.key}:${it.value}" }
        )

        val tcpSample = balanced(nodes, 100)
        val checks = tcpSample.map { node ->
            async(Dispatchers.IO) {
                runCatching {
                    Socket().use { it.connect(InetSocketAddress(node.SERVER, node.serverPort), 1500) }
                    true
                }.getOrDefault(false)
            }
        }.awaitAll()
        val tcpOk = tcpSample.zip(checks).filter { it.second }.map { it.first }
        println("TCP_SAMPLE tested=${tcpSample.size} passed=${tcpOk.size}")

        // Expand real protocol checks beyond the previous 30-node cap.
        // The TCP sample is already bounded and protocol-balanced, while the
        // end-to-end job has a 45-minute timeout for this deeper validation.
        val verified = MihomoProxyProbe.probe(tcpOk, 60)
        writeArtifact(
            rows,
            sourceListRows,
            uniqueDynamicSources,
            nodes.size,
            tcpSample.size,
            tcpOk.size,
            verified,
        )
        assertTrue(nodes.isNotEmpty(), "No nodes parsed from configured sources")
        assertTrue(verified.isNotEmpty(), "No tested node passed Mihomo handshake plus HTTPS request")
    }

    private fun expandDateTokens(value: String): String {
        val date = LocalDate.now(ZoneId.of("Asia/Shanghai"))
        val yyyy = date.format(DateTimeFormatter.ofPattern("yyyy"))
        val mm = date.format(DateTimeFormatter.ofPattern("MM"))
        val m = date.monthValue.toString()
        val dd = date.format(DateTimeFormatter.ofPattern("dd"))
        val d = date.dayOfMonth.toString()
        return value
            .replace("{YYYY}", yyyy)
            .replace("{MM}", mm)
            .replace("{M}", m)
            .replace("{DD}", dd)
            .replace("{D}", d)
    }

    private fun fetch(url: String): Fetch =
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 12000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "mianfeijiedian-quality-check/1.0")
            c.setRequestProperty("Accept", "text/plain, application/yaml, */*")
            try {
                val status = c.responseCode
                if (status !in 200..299) Fetch(status, "")
                else {
                    val bytes = c.inputStream.use { it.readNBytes(MAX_BYTES + 1) }
                    if (bytes.size > MAX_BYTES) Fetch(status, "", "BodyTooLarge")
                    else Fetch(status, String(bytes, StandardCharsets.UTF_8))
                }
            } finally {
                c.disconnect()
            }
        }.getOrElse { Fetch(null, "", it.javaClass.simpleName) }

    private fun writeArtifact(
        rows: List<Row>,
        sourceLists: List<SourceListRow>,
        uniqueDynamicSources: Int,
        unique: Int,
        tcpTested: Int,
        tcpPassed: Int,
        verified: List<Sub>,
    ) {
        val dir = File("build/reports/subscription-diagnostics").apply { mkdirs() }
        val listCsv = buildString {
            appendLine("source_list_id,http_status,outcome,discovered_urls,elapsed_ms,error_type")
            sourceLists.sortedBy { it.label }.forEach { r ->
                appendLine(
                    listOf(r.label, r.http?.toString().orEmpty(), r.outcome,
                        r.discovered.toString(), r.millis.toString(), r.error.orEmpty())
                        .joinToString(",") { csv(it) }
                )
            }
        }
        File(dir, "source-lists.csv").writeText(listCsv)

        val csv = buildString {
            appendLine("source_id,http_status,outcome,format,entries,nodes,elapsed_ms,error_type")
            rows.sortedBy { it.label }.forEach { r ->
                appendLine(
                    listOf(r.label, r.http?.toString().orEmpty(), r.outcome, r.format,
                        r.entries.toString(), r.count.toString(), r.millis.toString(), r.error.orEmpty())
                        .joinToString(",") { csv(it) }
                )
            }
        }
        File(dir, "sources.csv").writeText(csv)
        val summary = buildString {
            appendLine("# Node quality report")
            appendLine()
            appendLine("- Source lists checked: ${sourceLists.size}")
            appendLine("- Source lists yielding URLs: ${sourceLists.count { it.discovered > 0 }}")
            appendLine("- Unique URLs discovered from source lists: ${uniqueDynamicSources}")
            appendLine("- Subscription sources checked: ${rows.size}")
            appendLine("- Sources yielding nodes: ${rows.count { it.count > 0 }}")
            appendLine("- Unique parsed nodes: ${unique}")
            appendLine("- TCP sample: ${tcpPassed} / ${tcpTested}")
            appendLine("- Mihomo protocol + HTTPS verified: ${verified.size}")
            appendLine("- Verified proxies are ranked by response latency, then download throughput.")
            appendLine()
            appendLine("## Source-list outcome counts")
            sourceLists.groupingBy { it.outcome }.eachCount().toSortedMap().forEach { (k, v) ->
                appendLine("- ${k}: ${v}")
            }
            appendLine()
            appendLine("## Subscription-source outcome counts")
            rows.groupingBy { it.outcome }.eachCount().toSortedMap().forEach { (k, v) ->
                appendLine("- ${k}: ${v}")
            }
            appendLine()
            appendLine("TCP means socket connection only. Mihomo-verified means a real proxy protocol " +
                "connection and a successful HTTPS request through that proxy.")
        }
        File(dir, "summary.md").writeText(summary)
        File(dir, "clash.yaml").writeText(MihomoProxyProbe.clashSubscriptionYaml(verified))
        File(dir, "v2ray.txt").writeText(MihomoProxyProbe.v2raySubscription(verified))
        println("ARTIFACTS path=build/reports/subscription-diagnostics clash=${verified.size} " +
            "v2ray=${verified.count { it is V2ray || it is Vless || it is Trojan || it is SS }}")
    }

    private fun balanced(nodes: List<Sub>, limit: Int): List<Sub> {
        // Hash ordering removes dependence on source-file order, so the TCP sample
        // is not repeatedly dominated by whichever subscription appears first.
        val groups = nodes.filterNot { it is NoSub || it.methodUnSupported() }
            .groupBy { protocol(it) }
            .mapValues { (_, values) -> values.sortedBy(::candidateRank) }
            .toSortedMap()
        val index = groups.keys.associateWith { 0 }.toMutableMap()
        val chosen = mutableListOf<Sub>()
        while (chosen.size < limit) {
            var added = false
            groups.forEach { (key, values) ->
                val i = index[key] ?: 0
                if (i < values.size && chosen.size < limit) {
                    chosen.add(values[i])
                    index[key] = i + 1
                    added = true
                }
            }
            if (!added) break
        }
        return chosen
    }

    private fun candidateRank(node: Sub): String =
        MessageDigest.getInstance("SHA-256")
            .digest(node.connectionKey().toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun protocol(n: Sub) = when (n) {
        is V2ray -> "vmess"
        is Vless -> "vless"
        is Trojan -> "trojan"
        is SS -> "ss"
        is SSR -> "ssr"
        is Hysteria2 -> "hysteria2"
        else -> "unknown"
    }

    private fun isHttp(s: String) = s.startsWith("https://", true) || s.startsWith("http://", true)

    private fun label(url: String): String {
        val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("source").ifBlank { "source" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(StandardCharsets.UTF_8))
            .take(4).joinToString("") { "%02x".format(it) }
        return "${host}#${digest}"
    }

    private fun csv(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

    private companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}
