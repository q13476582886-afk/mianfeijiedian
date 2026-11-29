package me.leon

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import me.leon.support.readFromNet
import me.leon.support.readLines
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * Opt-in live test. Run with:
 * RUN_SUBSCRIPTION_INTEGRATION=true ./gradlew test --tests me.leon.SubscriptionIntegrationTest
 *
 * Never prints subscription URLs, node URIs, passwords, UUIDs, or query strings.
 */
@EnabledIfEnvironmentVariable(named = "RUN_SUBSCRIPTION_INTEGRATION", matches = "true")
class SubscriptionIntegrationTest {

    private data class SourceResult(
        val label: String,
        val nodeCount: Int,
        val elapsedMs: Long,
    )

    @Test
    fun fetchParseAndTcpProbePublicSources() = runBlocking {
        val directSources = "$ROOT/pool/subs".readLines()
        val sourceLists = "$ROOT/pool/sublists".readLines()
            .map { it.trim() }
            .filter { it.startsWith("https://") || it.startsWith("http://") }

        val discoveredSources = sourceLists.flatMap { listUrl ->
            runCatching { listUrl.readFromNet().lineSequence().toList() }
                .getOrDefault(emptyList())
        }

        val sources = (directSources + discoveredSources)
            .map { it.trim() }
            .filter { it.startsWith("https://") || it.startsWith("http://") }
            .distinct()

        assertTrue(sources.isNotEmpty(), "No subscription sources were configured")

        val results = sources.map { source ->
            async(Dispatchers.IO) {
                val started = System.currentTimeMillis()
                val nodes = runCatching { Parser.parseFromSub(source) }
                    .getOrElse { linkedSetOf() }
                SourceResult(
                    label = safeLabel(source),
                    nodeCount = nodes.size,
                    elapsedMs = System.currentTimeMillis() - started,
                ) to nodes
            }
        }.awaitAll()

        results.map { it.first }
            .sortedByDescending { it.nodeCount }
            .forEach {
                println("SOURCE ${it.label} nodes=${it.nodeCount} elapsed_ms=${it.elapsedMs}")
            }

        val allNodes = results.flatMap { it.second }.distinct()
        println("SUMMARY sources=${sources.size} parsed_sources=${results.count { it.first.nodeCount > 0 }} unique_nodes=${allNodes.size}")

        // Probe a bounded sample only; TCP reachability is not a full proxy handshake.
        val sample = allNodes.take(100)
        val tcpResults = sample.map { node ->
            async(Dispatchers.IO) {
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(node.SERVER, node.serverPort), 1500)
                    }
                    true
                }.getOrDefault(false)
            }
        }.awaitAll()
        val tcpPassed = tcpResults.count { it }
        println("TCP_SAMPLE tested=${sample.size} passed=$tcpPassed")

        assertTrue(allNodes.isNotEmpty(), "No nodes were parsed from any configured source")
    }

    private fun safeLabel(source: String): String =
        runCatching {
            URI(source).let { "${it.host.orEmpty()}${it.path.orEmpty()}" }
        }.getOrDefault("unrecognized-source").take(140)
}
