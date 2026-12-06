package dev.miyabisun.agenttalk

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One named agent-talkd server endpoint with primary (e.g. LAN) and fallback (e.g. Tailscale) URLs. */
data class ServerProfile(
    val name: String = ServerConfig.DEFAULT_SERVER_NAME,
    val primaryUrl: String = ServerConfig.DEFAULT_PRIMARY_URL,
    val fallbackUrl: String = ServerConfig.DEFAULT_FALLBACK_URL,
) {
    val candidateUrls: List<String>
        get() = listOfNotNull(
            ServerConfig.normalizeUrl(primaryUrl),
            ServerConfig.normalizeUrl(fallbackUrl),
        ).distinct()

    val displayName: String
        get() = name.trim().ifEmpty { ServerConfig.hostLabel(primaryUrl) }
}

/**
 * Local settings persisted in `agent-talk.yaml` under the app's external files directory.
 * Supports multiple agent-talkd server profiles with primary/fallback URL failover and Sumi/Kinari theme preference.
 */
data class ServerConfig(
    val servers: List<ServerProfile> = listOf(ServerProfile()),
    val activeServerIndex: Int = 0,
    val theme: ThemePref = ThemePref.DARK,
    val themeExplicit: Boolean = false,
    val backgroundMonitor: Boolean = true,
) {
    private val safeServers: List<ServerProfile>
        get() = servers.ifEmpty { listOf(ServerProfile()) }

    val resolvedActiveIndex: Int
        get() = activeServerIndex.coerceIn(0, safeServers.lastIndex)

    val activeServer: ServerProfile
        get() = safeServers[resolvedActiveIndex]

    val primaryUrl: String
        get() = activeServer.primaryUrl

    val fallbackUrl: String
        get() = activeServer.fallbackUrl

    val candidateUrls: List<String>
        get() = activeServer.candidateUrls

    fun selectServer(index: Int): ServerConfig {
        val list = safeServers
        return copy(servers = list, activeServerIndex = index.coerceIn(0, list.lastIndex))
    }

    fun updateActiveServer(transform: (ServerProfile) -> ServerProfile): ServerConfig {
        val list = safeServers.toMutableList()
        val idx = resolvedActiveIndex
        list[idx] = transform(list[idx])
        return copy(servers = list, activeServerIndex = idx)
    }

    fun addServer(profile: ServerProfile, select: Boolean = true): ServerConfig {
        val list = safeServers + profile
        val nextIndex = if (select) list.lastIndex else resolvedActiveIndex
        return copy(servers = list, activeServerIndex = nextIndex)
    }

    fun removeServer(index: Int): ServerConfig {
        val list = safeServers
        if (list.size <= 1 || index !in list.indices) return this
        val next = list.filterIndexed { i, _ -> i != index }
        val nextIndex = when {
            index < resolvedActiveIndex -> resolvedActiveIndex - 1
            resolvedActiveIndex >= next.size -> next.lastIndex
            else -> resolvedActiveIndex
        }
        return copy(servers = next, activeServerIndex = nextIndex)
    }

    fun toYaml(): String = buildString {
        appendLine("# agent-talk mobile settings")
        appendLine("active_server: $resolvedActiveIndex")
        appendLine("theme: ${quote(theme.key)}")
        appendLine("theme_explicit: $themeExplicit")
        appendLine("background_monitor: $backgroundMonitor")
        appendLine("servers:")
        for (server in safeServers) {
            appendLine("  - name: ${quote(server.name)}")
            appendLine("    url: ${quote(server.primaryUrl)}")
            appendLine("    fallback_url: ${quote(server.fallbackUrl)}")
        }
    }

    companion object {
        const val FILE = "agent-talk.yaml"
        const val DEFAULT_SERVER_NAME = "メイン"
        const val DEFAULT_PRIMARY_URL = "http://agent-talk.local:5002"
        const val DEFAULT_FALLBACK_URL = ""

        fun normalizeUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
            val stripped = withScheme.trimEnd('/')
            val uri = runCatching { URI(stripped) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (uri.host.isNullOrBlank()) return null
            return stripped
        }

        fun hostLabel(rawUrl: String): String {
            val normalized = normalizeUrl(rawUrl) ?: return rawUrl.trim().ifEmpty { DEFAULT_SERVER_NAME }
            val uri = runCatching { URI(normalized) }.getOrNull() ?: return normalized
            val host = uri.host ?: return normalized
            return if (uri.port > 0) "$host:${uri.port}" else host
        }

        fun parse(text: String): ServerConfig {
            val top = mutableMapOf<String, String>()
            val serverMaps = mutableListOf<MutableMap<String, String>>()
            var inServers = false
            var currentServer: MutableMap<String, String>? = null

            for (rawLine in text.removePrefix("\uFEFF").lines()) {
                val stripped = stripComment(rawLine)
                if (stripped.isBlank()) continue
                val trimmed = stripped.trim()
                if (trimmed == "servers:") {
                    inServers = true
                    currentServer = null
                    continue
                }
                val isIndented = rawLine.startsWith(" ") || rawLine.startsWith("\t")
                if (inServers && (trimmed.startsWith("- ") || trimmed == "-" || isIndented)) {
                    if (trimmed.startsWith("-")) {
                        val item = mutableMapOf<String, String>()
                        serverMaps += item
                        currentServer = item
                        val rest = trimmed.removePrefix("-").trim()
                        parseKeyValue(rest)?.let { (k, v) -> item[k] = v }
                    } else {
                        parseKeyValue(trimmed)?.let { (k, v) ->
                            currentServer?.put(k, v)
                        }
                    }
                    continue
                }
                inServers = false
                currentServer = null
                parseKeyValue(trimmed)?.let { (k, v) -> top[k] = v }
            }

            val themeExplicit = top["theme_explicit"]?.lowercase() == "true"
            val rawTheme = top["theme"]
            val theme = when {
                rawTheme == null -> ThemePref.DARK
                !themeExplicit && rawTheme == ThemePref.AUTO.key -> ThemePref.DARK
                else -> ThemePref.fromKey(rawTheme)
            }

            val parsedServers = if (serverMaps.isNotEmpty()) {
                serverMaps.map { m ->
                    val primary = m["url"]?.takeIf { it.isNotEmpty() } ?: DEFAULT_PRIMARY_URL
                    ServerProfile(
                        name = m["name"] ?: hostLabel(primary),
                        primaryUrl = primary,
                        fallbackUrl = m["fallback_url"] ?: DEFAULT_FALLBACK_URL,
                    )
                }
            } else {
                val primary = top["url"]?.takeIf { it.isNotEmpty() } ?: DEFAULT_PRIMARY_URL
                listOf(
                    ServerProfile(
                        name = top["name"]?.takeIf { it.isNotEmpty() } ?: DEFAULT_SERVER_NAME,
                        primaryUrl = primary,
                        fallbackUrl = top["fallback_url"] ?: DEFAULT_FALLBACK_URL,
                    ),
                )
            }

            val activeIndex = (top["active_server"]?.toIntOrNull() ?: 0)
                .coerceIn(0, parsedServers.lastIndex)
            val backgroundMonitor = top["background_monitor"]?.lowercase() != "false"

            return ServerConfig(
                servers = parsedServers,
                activeServerIndex = activeIndex,
                theme = theme,
                themeExplicit = themeExplicit,
                backgroundMonitor = backgroundMonitor,
            )
        }

        private fun stripComment(line: String): String {
            var inDouble = false
            var inSingle = false
            var escaped = false
            for (i in line.indices) {
                val ch = line[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\' && inDouble) {
                    escaped = true
                    continue
                }
                if (ch == '"' && !inSingle) inDouble = !inDouble
                else if (ch == '\'' && !inDouble) inSingle = !inSingle
                else if (ch == '#' && !inDouble && !inSingle && (i == 0 || line[i - 1].isWhitespace())) {
                    return line.substring(0, i)
                }
            }
            return line
        }

        private fun parseKeyValue(text: String): Pair<String, String>? {
            val colon = text.indexOf(':')
            if (colon <= 0) return null
            val key = text.substring(0, colon).trim()
            val value = unquote(text.substring(colon + 1).trim())
            return key to value
        }

        private fun file(context: Context): File? = context.getExternalFilesDir(null)?.resolve(FILE)

        fun load(context: Context): ServerConfig {
            val f = file(context) ?: return ServerConfig()
            if (!f.isFile) return ServerConfig()
            return runCatching { parse(f.readText()) }.getOrDefault(ServerConfig())
        }

        fun save(context: Context, config: ServerConfig): Boolean {
            val target = file(context) ?: return false
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            return try {
                tmp.writeText(config.toYaml())
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                true
            } catch (_: IOException) {
                tmp.delete()
                false
            }
        }

        private fun quote(v: String): String = "\"${v.replace("\\", "\\\\").replace("\"", "\\\"")}\""

        private fun unquote(v: String): String =
            if (v.length >= 2 && v.first() == v.last() && (v.first() == '"' || v.first() == '\'')) {
                v.substring(1, v.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
            } else {
                v
            }
    }
}
