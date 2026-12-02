package me.leon

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConnectionIdentityTest {

    @Test
    fun ignoresDifferentDisplayRemarksForSameVlessConnection() {
        val first = Vless(
            uuid = "21f181f3-2f66-47a8-b4d5-7aef046cc087",
            server = "NODE.EXAMPLE",
            port = "443",
        ).apply {
            name = "feed-one-name"
            query = "security=tls&type=ws&host=cdn.example&path=%2Fedge"
        }
        val second = Vless(
            uuid = "21f181f3-2f66-47a8-b4d5-7aef046cc087",
            server = "node.example",
            port = "443",
        ).apply {
            name = "completely-different-remark"
            query = "path=%2Fedge&host=cdn.example&type=ws&security=tls"
        }

        assertEquals(first.connectionKey(), second.connectionKey())
    }

    @Test
    fun ignoresQueryParameterOrderButRetainsDifferentCredentials() {
        val first = Trojan("password-a", "gateway.example", "443").apply {
            query = "sni=front.example&allowInsecure=0"
        }
        val reordered = Trojan("password-a", "gateway.example", "443").apply {
            query = "allowInsecure=0&sni=front.example"
        }
        val differentPassword = Trojan("password-b", "gateway.example", "443").apply {
            query = "sni=front.example&allowInsecure=0"
        }

        assertEquals(first.connectionKey(), reordered.connectionKey())
        assertNotEquals(first.connectionKey(), differentPassword.connectionKey())
    }

    @Test
    fun keepsDifferentTransportParametersAsDifferentVmessNodes() {
        val websocket = V2ray(
            add = "node.example",
            port = "443",
            id = "123e4567-e89b-12d3-a456-426614174000",
            net = "ws",
        ).apply {
            host = "cdn.example"
            path = "/edge"
            tls = "tls"
        }
        val tcp = websocket.copy(net = "tcp")

        assertNotEquals(websocket.connectionKey(), tcp.connectionKey())
    }

    @Test
    fun identifiesLegacyXtlsFlowsUnsupportedByCurrentMihomo() {
        val direct = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=tls&flow=xtls-rprx-direct"
        }
        val origin = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=reality&flow=xtls-rprx-origin"
        }
        val paddedDirect = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=tls&flow=%20xtls-rprx-direct%20"
        }
        val vision = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=reality&flow=xtls-rprx-vision"
        }
        val encodedKey = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=tls&fl%6Fw=xtls-rprx-direct"
        }
        val doubleEncoded = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=tls&flow=xtls-rprx%252Ddirect"
        }
        val duplicateFlow = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=tls&flow=xtls-rprx-vision&flow=xtls-rprx-direct"
        }
        val suffixedDirect = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=tls&flow=xtls-rprx-direct-udp443"
        }
        val suffixedOrigin = Vless(uuid = "uuid", server = "node.example", port = "443").apply {
            query = "security=tls&flow=xtls-rprx-origin-tcp443"
        }
        val vmess = V2ray(add = "node.example", port = "443")

        assertEquals("xtls-rprx-direct", MihomoProxyProbe.unsupportedLegacyXtlsFlow(encodedKey))
        assertEquals("xtls-rprx-direct", MihomoProxyProbe.unsupportedLegacyXtlsFlow(doubleEncoded))
        assertEquals("xtls-rprx-direct", MihomoProxyProbe.unsupportedLegacyXtlsFlow(duplicateFlow))
        assertEquals("xtls-rprx-direct", MihomoProxyProbe.unsupportedLegacyXtlsFlow(suffixedDirect))
        assertEquals("xtls-rprx-origin", MihomoProxyProbe.unsupportedLegacyXtlsFlow(suffixedOrigin))
        assertEquals(null, MihomoProxyProbe.proxyMap(encodedKey, "encoded-key"))
        assertEquals(null, MihomoProxyProbe.proxyMap(doubleEncoded, "double-encoded"))
        assertEquals(null, MihomoProxyProbe.proxyMap(duplicateFlow, "duplicate-flow"))
        assertEquals(null, MihomoProxyProbe.proxyMap(suffixedDirect, "suffixed-direct"))
        assertEquals(null, MihomoProxyProbe.proxyMap(suffixedOrigin, "suffixed-origin"))
        assertEquals("xtls-rprx-direct", MihomoProxyProbe.unsupportedLegacyXtlsFlow(direct))
        assertEquals("xtls-rprx-origin", MihomoProxyProbe.unsupportedLegacyXtlsFlow(origin))
        assertEquals("xtls-rprx-direct", MihomoProxyProbe.unsupportedLegacyXtlsFlow(paddedDirect))
        // Guard the serialized config too: the exact flow passed to Mihomo must be rejected.
        assertEquals(
            "xtls-rprx-direct",
            MihomoProxyProbe.unsupportedLegacyXtlsFlow(mapOf("flow" to " xtls-rprx-direct ")),
        )
        assertEquals(
            "xtls-rprx-origin",
            MihomoProxyProbe.unsupportedLegacyXtlsFlow(mapOf("flow" to "xtls-rprx-origin")),
        )
        assertEquals(null, MihomoProxyProbe.unsupportedLegacyXtlsFlow(mapOf("flow" to "xtls-rprx-vision")))
        assertEquals(null, MihomoProxyProbe.unsupportedLegacyXtlsFlow(vision))
        assertEquals(null, MihomoProxyProbe.unsupportedLegacyXtlsFlow(vmess))

        // The serialization boundary must reject these values, not merely flag them beforehand.
        assertEquals(null, MihomoProxyProbe.proxyMap(direct, "direct"))
        assertEquals(null, MihomoProxyProbe.proxyMap(origin, "origin"))
        assertEquals(null, MihomoProxyProbe.proxyMap(paddedDirect, "padded-direct"))
        assertEquals("xtls-rprx-vision", MihomoProxyProbe.proxyMap(vision, "vision")?.get("flow"))
    }

    @Test
    fun redactsNodeEndpointAndCredentialsFromMihomoDiagnostics() {
        val node = Vless(uuid = "sensitive-uuid", server = "private.node.example", port = "443")
        val detail = "dial tcp private.node.example:443 using uuid sensitive-uuid"
        val redacted = MihomoProxyProbe.redactProbeSecrets(detail, node)

        assertEquals("dial tcp [redacted]:443 using uuid [redacted]", redacted)
        assertTrue(!redacted.contains("private.node.example"))
        assertTrue(!redacted.contains("sensitive-uuid"))
    }

    @Test
    fun deduplicatesIdenticalShadowsocksConnectionsAcrossFeeds() {
        val first = SS("chacha20-ietf-poly1305", "secret", "node.example", "1443")
            .apply { name = "source-a" }
        val second = SS("chacha20-ietf-poly1305", "secret", "NODE.EXAMPLE", "1443")
            .apply { name = "source-b" }

        assertEquals(first.connectionKey(), second.connectionKey())
        assertEquals(1, listOf(first, second).distinctBy { it.connectionKey() }.size)
    }
}
