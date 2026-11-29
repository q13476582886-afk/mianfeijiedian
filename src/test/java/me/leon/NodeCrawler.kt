package me.leon

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import me.leon.support.*
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.text.SimpleDateFormat
import java.util.*
import kotlin.text.replace

@Suppress("LongMethod")
class NodeCrawler {

    private val onlyGenerateAll = true

    private val maps = linkedMapOf<String, LinkedHashSet<Sub>>()

    private val typeMapper = mapOf(
        SS::class.java to (NODE_SS to "ss节点: "),
        SSR::class.java to (NODE_SSR to "ssr节点: "),
        V2ray::class.java to (NODE_V2 to "v2ray节点: "),
        Trojan::class.java to (NODE_TR to "trojan节点: "),
        Vless::class.java to (NODE_VLESS to "vless节点: "),
        Hysteria2::class.java to (NODE_HYS2 to "hysteria2节点: "),
    )


    /** 1.爬取配置文件对应链接的节点,并去重 2.同时进行可用性测试 tcping */
    @Test
    fun crawl() {
        // 1.爬取配置文件的订阅
        crawlNodes()
        SpeedTest().exec()
        nodeGroup()
    }

    /** 爬取配置文件数据，并去重写入文件 */
    @Test
    @Disabled
    fun crawlNodes() {
        // Use calendar year yyyy; week-based YYYY can be wrong around New Year.
        val format =
            SimpleDateFormat("yyyyMMddHH").apply {
                timeZone = TimeZone.getTimeZone("Asia/Shanghai")
            }.format(Date())
        val prefix = format.substring(4)
        val yyyy = format.substring(0, 4)
        val mm = prefix.substring(0, 2)
        val m = mm.trimStart('0')
        val dd = prefix.substring(2, 4)
        val d = dd.trimStart('0')

        val sources = mergeAllNodesUrl()
        println("订阅来源数量: ${sources.size}")

        // Keep each source result separately so one failed source cannot hide the others.
        val sourceResults =
            runBlocking {
                sources
                    .map { source ->
                        source to
                            async(DISPATCHER) {
                                val uri =
                                    source
                                        .replace(YEAR, yyyy)
                                        .replace(MONTH, mm)
                                        .replace(MONTH1, m)
                                        .replace(DAY, dd)
                                        .replace(DAY1, d)
                                val startedAt = System.currentTimeMillis()
                                val nodes =
                                    runCatching { Parser.parseFromSub(uri) }
                                        .onFailure {
                                            println("订阅源抓取失败: ${sourceLabel(source)} - ${it.message}")
                                        }
                                        .getOrElse { linkedSetOf() }
                                SourceResult(
                                    source = source,
                                    nodes = nodes,
                                    elapsedMs = System.currentTimeMillis() - startedAt,
                                )
                            }
                    }
                    .map { (source, deferred) -> deferred.await() }
            }

        sourceResults.forEach { result ->
            println(
                "${sourceLabel(result.source)}: ${result.nodes.size} 个节点, ${result.elapsedMs} ms"
            )
        }

        val mergedNodes =
            sourceResults.fold(linkedSetOf<Sub>()) { acc, result ->
                acc.apply { addAll(result.nodes) }
            }
        val totalNodeCount = mergedNodes.size

        val tcpPassed =
            runBlocking {
                mergedNodes
                    .filterNot { it.methodUnSupported() }
                    .map { node ->
                        node to async(DISPATCHER) { node.SERVER.quickConnect(node.serverPort, 2000) }
                    }
                    .filter { it.second.await() > -1 }
                    .map { it.first }
            }

        val countryMap = mutableMapOf<String, Int>()
        val validNodes =
            tcpPassed
                .map { node ->
                    node.apply {
                        val country = ipCountryZh()
                        countryMap[country] = countryMap.getOrDefault(country, 0) + 1
                        name = "${country}_$prefix${"%03d".format(countryMap[country])}"
                    }
                }
                .sortedBy { it.name }

        NODE_OK.writeLine(validNodes.joinToString("\\n") { it.toUri() }, false)

        println("合并去重后节点: $totalNodeCount")
        println("TCP 连通节点: ${validNodes.size}")
        nodeInfo.writeLine("更新时间${timeStamp()}\\r\\n", false)
        nodeInfo.writeLine("**总订阅来源: ${sources.size}**")
        nodeInfo.writeLine("**成功解析来源: ${sourceResults.count { it.nodes.isNotEmpty() }}**")
        nodeInfo.writeLine("**合并去重后节点: $totalNodeCount**")
        nodeInfo.writeLine("**TCP 筛选后节点: ${validNodes.size}**")
        writeSourceReport(sourceResults)

        validNodes
            .filterIsInstance<Vless>()
            .groupBy { it.javaClass }
            .forEach { (clazz, subList) ->
                subList.firstOrNull()?.run { name = CUSTOM_INFO + name }
                val data = subList.joinToString("\\n") { it.toUri() }.b64Encode()
                NODE_VLESS.writeLine()
                writeData(clazz, data, subList)
            }
        validNodes
            .filterIsInstance<Hysteria2>()
            .groupBy { it.javaClass }
            .forEach { (clazz, subList) ->
                subList.firstOrNull()?.run { name = CUSTOM_INFO + name }
                val data = subList.joinToString("\\n") { it.toUri() }.b64Encode()
                NODE_HYS2.writeLine()
                writeData(clazz, data, subList)
            }

        val failedSources = sourceResults.filter { it.nodes.isEmpty() }.map { sourceLabel(it.source) }
        println(
            "无有效节点的来源（可能失效、超时或格式不兼容）:\\n" +
                failedSources.joinToString(System.lineSeparator())
        )
    }

    private fun nodeGroup() {
        val nodes = Parser.parseFromSub(NODE_OK)
        val regex = "[a-zA-Z]".toRegex()
        nodes.filterNot { it.SERVER.contains(regex) }
            .forEach {
                kotlin.runCatching {
                    it.name += " " + it.SERVER.ipScore().lvl
                }.onFailure {
                    println("${it.message}")
                }
            }
        nodeInfo.writeLine("\n**google ping有效节点: ${nodes.size}**")
        NODE_ALL.writeLine(
            nodes.filterNot { it is Vless || it is Hysteria2 }.joinToString("\n") { it.toUri() }.b64Encode(),
            false
        )

        nodes
            .groupBy { it.javaClass }
            .forEach { (clazz, subList) ->
                subList.firstOrNull()?.run { name = CUSTOM_INFO + name }
                val data = subList.joinToString("\n") { it.toUri() }.b64Encode()
                writeData(clazz, data, subList)
            }
    }

    private fun writeData(clazz: Class<out Sub>, data: String, subList: List<Sub>) {
        if (onlyGenerateAll && clazz != Vless::class.java && clazz != Hysteria2::class.java) {
            return
        }
        typeMapper[clazz]?.run {
            first.writeLine(data, false).also {
                println("$second${subList.size}".also { nodeInfo.writeLine("- $it") })
            }
        }
    }

    private data class SourceResult(
        val source: String,
        val nodes: LinkedHashSet<Sub>,
        val elapsedMs: Long,
    )

    private fun mergeAllNodesUrl(): LinkedHashSet<String> {
        val directSources = "$ROOT/pool/subs".readLines()
        val sourceLists = "$ROOT/pool/sublists".readLines()

        // Read each dynamic source list independently; one bad list must not stop the rest.
        val discoveredSources =
            sourceLists
                .asSequence()
                .map { it.trim() }
                .filter { it.startsWith("https://") || it.startsWith("http://") }
                .flatMap { listUrl ->
                    runCatching { listUrl.readFromNet() }
                        .onFailure {
                            println("来源列表读取失败: ${sourceLabel(listUrl)} - ${it.message}")
                        }
                        .getOrDefault("")
                        .lineSequence()
                }
                .toList()

        return (directSources + discoveredSources)
            .asSequence()
            .map { it.trim() }
            .filter { it.startsWith("https://") || it.startsWith("http://") }
            .filterNot { it.startsWith("#") }
            .filter { it.isNotBlank() }
            .distinct()
            .toCollection(linkedSetOf())
            .also { println("合并后的唯一订阅源: ${it.size}") }
    }

    /** Never print query strings: third-party URLs may include subscription tokens. */
    private fun sourceLabel(source: String): String =
        runCatching {
            java.net.URI(source).let { "${it.host.orEmpty()}${it.path.orEmpty()}" }
        }
            .getOrDefault("unrecognized-source")
            .take(140)

    private fun writeSourceReport(results: List<SourceResult>) {
        nodeInfo.writeLine("\\n### 订阅来源抓取统计")
        nodeInfo.writeLine("| 来源 | 解析节点数 | 耗时 | 结果 |")
        nodeInfo.writeLine("|---|---:|---:|---|")
        results
            .sortedByDescending { it.nodes.size }
            .forEach { result ->
                val status = if (result.nodes.isNotEmpty()) "成功" else "失败/无有效节点"
                nodeInfo.writeLine(
                    "| ${sourceLabel(result.source)} | ${result.nodes.size} | ${result.elapsedMs} ms | $status |"
                )
            }
    }

    companion object {
        private val nodeInfo = "$ROOT/info.md"
        const val CUSTOM_INFO = "防失效github SubCrawler"
        private var subCount = 0
        private var nodeCount = 0
        private const val YEAR = "{YYYY}"
        private const val MONTH = "{MM}"
        private const val DAY = "{DD}"
        private const val MONTH1 = "{M}"
        private const val DAY1 = "{D}"
    }
}
