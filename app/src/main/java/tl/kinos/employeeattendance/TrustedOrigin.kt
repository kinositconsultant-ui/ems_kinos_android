package tl.kinos.employeeattendance

import android.net.Uri
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException

/** Exact scheme, host and effective port used by the attendance WebView. */
@ConsistentCopyVisibility
data class TrustedOrigin private constructor(val scheme: String, val host: String, val port: Int) {
    val baseUrl: String
        get() = "$scheme://$host" + if (port == defaultPort(scheme)) "" else ":$port"

    val entryUrl: String
        get() = "$baseUrl/m/"

    fun matches(uri: Uri): Boolean = matches(uri.toString())

    fun matches(url: String): Boolean = parse(url)?.let { candidate ->
        candidate.scheme == scheme && candidate.port == port &&
            (candidate.host == host || (host.startsWith("[") && candidate.host.startsWith("[") &&
                InetAddress.getByName(candidate.host) == InetAddress.getByName(host)))
    } ?: false

    companion object {
        private fun defaultPort(scheme: String) = if (scheme == "https") 443 else 80

        /** Operator-entered URLs must be HTTPS and contain only an origin. */
        fun httpsOrigin(input: String): TrustedOrigin? = fromConfig(input)?.takeIf { it.scheme == "https" }

        // Keep support for a developer-configured legacy origin. Network security still
        // controls whether cleartext traffic is permitted for that build.
        fun fromConfig(input: String): TrustedOrigin? {
            val url = input.trim()
            val uri = parseUri(url) ?: return null
            if (uri.rawPath.any { it != '/' } || uri.rawQuery != null || uri.rawFragment != null) return null
            return parse(url)
        }

        private fun parse(url: String): TrustedOrigin? {
            val uri = parseUri(url) ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http") return null
            val host = uri.host?.lowercase() ?: return null
            if (uri.rawUserInfo != null || '%' in host) return null
            if (!host.startsWith("[")) {
                val dnsName = host.removeSuffix(".")
                if (dnsName.length > 253 || dnsName.split('.').any { it.length !in 1..63 }) return null
            }
            val authority = uri.rawAuthority ?: return null
            if (!authority.equals(host, ignoreCase = true)) {
                val portText = authority.substring(host.length)
                if (!portText.matches(Regex(":[0-9]+")) || uri.port !in 1..65535) return null
            }
            // Chromium interprets numeric final labels as IPv4, including legacy
            // shorthand and octal spellings. Accept only canonical dotted decimal.
            val lastLabel = host.trimEnd('.').substringAfterLast('.')
            if (lastLabel.matches(Regex("[0-9]+|0x[0-9a-f]*"))) {
                val octets = host.split('.')
                if (octets.size != 4 || octets.any {
                        it.toIntOrNull() !in 0..255 || it != it.toIntOrNull().toString()
                    }) return null
            }
            return TrustedOrigin(scheme, host, if (uri.port == -1) defaultPort(scheme) else uri.port)
        }

        private fun parseUri(url: String): URI? = try {
            URI(url)
        } catch (_: URISyntaxException) {
            null
        }
    }
}
