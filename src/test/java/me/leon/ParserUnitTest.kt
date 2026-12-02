package me.leon

import me.leon.support.b64Encode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParserUnitTest {

    @Test
    fun parsesVmessUri() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        val json =
            """{"v":"2","ps":"unit-test","add":"node.example","port":"443","id":"$uuid","aid":"0","scy":"auto","net":"tcp"}"""
        val parsed = Parser.parse("vmess://${json.b64Encode()}")

        val node = assertInstanceOf(V2ray::class.java, parsed)
        assertEquals("node.example", node.add)
        assertEquals("443", node.port)
        assertEquals(uuid, node.id)
    }

    @Test
    fun parsesVlessUri() {
        val uri =
            "vless://21f181f3-2f66-47a8-b4d5-7aef046cc087@104.19.146.137:443" +
                "?encryption=none&security=tls&sni=ap.utopub.com&type=ws&host=ap.utopub.com&path=%2futopub-vless#unit-test"
        val node = assertInstanceOf(Vless::class.java, Parser.parse(uri))

        assertEquals("104.19.146.137", node.server)
        assertEquals("443", node.port)
        assertTrue(node.query.contains("security=tls"))
    }

    @Test
    fun parsesTrojanUri() {
        val node =
            assertInstanceOf(
                Trojan::class.java,
                Parser.parse("trojan://secret@example.com:443?sni=example.com#unit-test"),
            )

        assertEquals("example.com", node.server)
        assertEquals("443", node.port)
        assertEquals("sni=example.com", node.query)
    }

    @Test
    fun parsesShadowsocksUri() {
        val uri =
            "ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpyNFRlRXQ1YkswVURAc3MuY2Euc3NobWF4Lm5ldDoxNDQz"
        val node = assertInstanceOf(SS::class.java, Parser.parse(uri))

        assertEquals("ss.ca.sshmax.net", node.server)
        assertEquals("1443", node.port)
    }

    @Test
    fun parsesHysteria2Uri() {
        val uri =
            "hysteria2://HowdyHysteria2023w0W@hysteria.udpgw.com:8443" +
                "?insecure=1&sni=sni-here.com&obfs=salamander&obfs-password=HysteriaHowdy#unit-test"
        val node = assertInstanceOf(Hysteria2::class.java, Parser.parse(uri))

        assertEquals("hysteria.udpgw.com", node.server)
        assertEquals("8443", node.port)
        assertTrue(node.query.contains("obfs=salamander"))
    }

    @Test
    fun rejectsUnknownProtocol() {
        assertInstanceOf(NoSub::class.java, Parser.parse("unknown://example.com:1234"))
    }

    @Test
    fun rejectsVmessJsonWithNullIdWithoutThrowing() {
        val json = "{\"v\":\"2\",\"ps\":\"bad\",\"add\":\"node.example\",\"port\":\"443\",\"id\":null}"
        assertInstanceOf(NoSub::class.java, Parser.parse("vmess://${json.b64Encode()}"))
    }

    @Test
    fun parsesBase64SubscriptionAndReportsParsedNodes() {
        val plain = "vless://21f181f3-2f66-47a8-b4d5-7aef046cc087@node.example:443?security=tls#base64"
        val report = Parser.parseSubscriptionContent(plain.b64Encode())
        assertEquals("base64", report.format)
        assertEquals("parsed", report.status)
        assertEquals(1, report.nodes.size)
    }

    @Test
    fun parsesVlessIpv6Uri() {
        val uri = "vless://21f181f3-2f66-47a8-b4d5-7aef046cc087@[2001:db8::1]:443?security=tls#ipv6"
        val node = assertInstanceOf(Vless::class.java, Parser.parse(uri))
        assertEquals("2001:db8::1", node.server)
        assertEquals("443", node.port)
    }

    @Test
    fun classifiesEmptyClashYamlWithoutThrowing() {
        val report = Parser.parseSubscriptionContent("proxies: null\n")
        assertEquals("clash-yaml", report.format)
        assertEquals("yaml_empty", report.status)
        assertTrue(report.nodes.isEmpty())
    }

    @Test
    fun classifiesUnsupportedProtocol() {
        val report = Parser.parseSubscriptionContent("anytls://secret@example.com:443\n")
        assertEquals("unsupported_protocols", report.status)
        assertTrue(report.nodes.isEmpty())
    }
}
