package dev.miyabisun.agenttalk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerConfigTest {
    @Test
    fun normalizeUrlHandlesSchemeHostAndTrailingSlash() {
        assertEquals("http://agent-talk.local:5002", ServerConfig.normalizeUrl("agent-talk.local:5002/"))
        assertEquals("https://talk.example.ts.net:8443", ServerConfig.normalizeUrl("  https://talk.example.ts.net:8443/// "))
        assertNull(ServerConfig.normalizeUrl(""))
        assertNull(ServerConfig.normalizeUrl("ftp://example.com"))
        assertNull(ServerConfig.normalizeUrl("http://"))
    }

    @Test
    fun yamlRoundTripPreservesServersActiveIndexAndTheme() {
        val original = ServerConfig(
            servers = listOf(
                ServerProfile(
                    name = "自宅 LAN",
                    primaryUrl = "http://agent-talk.local:5002",
                    fallbackUrl = "https://agent-talk.tailnet.ts.net",
                ),
                ServerProfile(
                    name = "別ホスト",
                    primaryUrl = "http://100.64.0.10:5002",
                    fallbackUrl = "",
                ),
            ),
            activeServerIndex = 1,
            theme = ThemePref.LIGHT,
            themeExplicit = true,
            backgroundMonitor = false,
        )
        val parsed = ServerConfig.parse(original.toYaml())
        assertEquals(original, parsed)
        assertEquals(listOf("http://agent-talk.local:5002", "https://agent-talk.tailnet.ts.net"), parsed.servers[0].candidateUrls)
        assertEquals("別ホスト", parsed.activeServer.displayName)
    }

    @Test
    fun backgroundMonitorDefaultsToTrueWhenOmittedFromYaml() {
        val parsed = ServerConfig.parse("url: \"http://agent-talk.local:5002\"\n")
        assertTrue(parsed.backgroundMonitor)
    }

    @Test
    fun candidateUrlsDeduplicateIdenticalPrimaryAndFallback() {
        val profile = ServerProfile(
            name = "テスト",
            primaryUrl = "http://agent-talk.local:5002/",
            fallbackUrl = "http://agent-talk.local:5002",
        )
        assertEquals(listOf("http://agent-talk.local:5002"), profile.candidateUrls)
    }

    @Test
    fun addSelectAndRemoveServersClampIndicesSafely() {
        val base = ServerConfig()
        val added = base.addServer(ServerProfile(name = "2台目", primaryUrl = "http://100.64.0.2:5002"))
        assertEquals(2, added.servers.size)
        assertEquals(1, added.resolvedActiveIndex)

        val removed = added.removeServer(1)
        assertEquals(1, removed.servers.size)
        assertEquals(0, removed.resolvedActiveIndex)

        // Removing the last remaining server is a no-op
        val stillOne = removed.removeServer(0)
        assertEquals(1, stillOne.servers.size)
        assertTrue(stillOne.activeServer.primaryUrl.isNotEmpty())
    }
}
