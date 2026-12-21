package com.stansful.sshvpnclient.xray

import com.stansful.sshvpnclient.domain.model.ProxyProfile
import com.stansful.sshvpnclient.domain.model.ProxyProfileSource
import com.stansful.sshvpnclient.domain.model.ProxyProtocol
import com.stansful.sshvpnclient.domain.model.ProxySecurity
import com.stansful.sshvpnclient.domain.model.ProxyTestStatus
import com.stansful.sshvpnclient.domain.model.ProxyTransport
import com.stansful.sshvpnclient.domain.usecase.proxy.ProxyShareLinkParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The DNS over HTTPS part of the TUN config. */
class XrayConfigBuilderDohTest {
    private val builder = XrayConfigBuilder(ProxyShareLinkParser())

    @Test
    fun `dns over https sends the tun's A and AAAA lookups to the built-in resolver`() {
        val config = JSONObject(builder.buildTunConfig(profile(), null, dnsOverHttps = true))
        val outbounds = config.getJSONArray("outbounds")
        val dnsOutbound = outbounds.getJSONObject(1)
        val dnsRules = dnsOutbound.getJSONObject("settings").getJSONArray("rules")
        val route = config.getJSONObject("routing").getJSONArray("rules").getJSONObject(0)

        assertEquals(
            listOf("https://1.1.1.1/dns-query", "https://8.8.8.8/dns-query"),
            config.getJSONObject("dns").getJSONArray("servers").strings(),
        )
        assertEquals("UseIP", config.getJSONObject("dns").getString("queryStrategy"))
        // The proxy outbound stays the default, and so the way the resolver's own DoH queries leave.
        assertEquals(2, outbounds.length())
        assertEquals("proxy-out", outbounds.getJSONObject(0).getString("tag"))
        assertEquals("dns-out", dnsOutbound.getString("tag"))
        assertEquals("dns", dnsOutbound.getString("protocol"))
        assertEquals("hijack", dnsRules.getJSONObject(0).getString("action"))
        assertEquals("1,28", dnsRules.getJSONObject(0).getString("qType"))
        // Everything else keeps going to the resolver the app asked for.
        assertEquals("direct", dnsRules.getJSONObject(1).getString("action"))
        assertEquals(listOf("tun-in"), route.getJSONArray("inboundTag").strings())
        assertEquals(53, route.getInt("port"))
        assertEquals("dns-out", route.getString("outboundTag"))
    }

    @Test
    fun `dns over https stays out of the tun config when it is off`() {
        val config = JSONObject(builder.buildTunConfig(profile(), null, dnsOverHttps = false))

        assertFalse(config.has("dns"))
        assertFalse(config.has("routing"))
        assertEquals(1, config.getJSONArray("outbounds").length())
    }

    @Test
    fun `dns over https is matched before the live health rule`() {
        val config = JSONObject(
            builder.buildTunConfig(
                profile = profile(),
                liveHealthEndpoint = XrayLiveHealthEndpoint(
                    port = 12_345,
                    username = "health-user",
                    password = "health-password",
                ),
                dnsOverHttps = true,
            ),
        )
        val rules = config.getJSONObject("routing").getJSONArray("rules")

        assertEquals(2, rules.length())
        assertEquals("dns-out", rules.getJSONObject(0).getString("outboundTag"))
        assertEquals("proxy-out", rules.getJSONObject(1).getString("outboundTag"))
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)

    private fun profile() = ProxyProfile(
        id = "profile",
        name = "Example",
        protocol = ProxyProtocol.VLESS,
        host = "example.com",
        port = 443,
        transport = ProxyTransport.RAW,
        security = ProxySecurity.REALITY,
        flow = "xtls-rprx-vision",
        source = ProxyProfileSource.MANUAL,
        sourceUrl = null,
        rawUri = "vless://id@example.com:443?security=reality&type=tcp&pbk=public-key&sni=example.org",
        fingerprint = "fingerprint",
        isSelected = true,
        isPinned = false,
        isStale = false,
        lastTestStatus = ProxyTestStatus.NOT_TESTED,
        lastLatencyMs = null,
        lastTestAt = null,
        createdAt = 0L,
        updatedAt = 0L,
        lastSeenAt = 0L,
    )
}
