package com.bucket.chat

object LocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    fun hostFromUrl(raw: String): String? {
        val m = Regex("^[a-z][a-z0-9+.-]*://([^/?#]+)", RegexOption.IGNORE_CASE).find(raw.trim()) ?: return null
        var host = m.groupValues[1]
        val at = host.lastIndexOf('@')
        if (at != -1) host = host.substring(at + 1)
        if (host.startsWith("[")) {
            val end = host.indexOf(']')
            return if (end == -1) null else host.substring(1, end).lowercase()
        }
        return host.substringBefore(':').lowercase()
    }

    private fun isPrivateIpv4(host: String): Boolean {
        val octets = host.split('.').map { it.toIntOrNull() ?: return false }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return false
        val (a, b) = octets
        return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127)
    }

    private fun isPrivateIpv6(host: String) =
        host == "::1" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")

    fun isLocalNetworkUrl(raw: String): Boolean {
        val host = hostFromUrl(raw) ?: return false
        if (host == "localhost" || host.endsWith(".local")) return true
        if (host.contains(':')) return isPrivateIpv6(host)
        if (Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$").matches(host)) return isPrivateIpv4(host)
        return !host.contains('.')
    }
}
