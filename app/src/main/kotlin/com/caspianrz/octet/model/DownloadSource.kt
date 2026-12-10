package com.caspianrz.octet.model

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

data class DownloadSource(val uri: String, val name: String, val protocol: Protocol, val selectFiles: Boolean = false) {
    companion object {
        fun fromLink(input: String): DownloadSource? {
            val link = input.trim()
            val uri = try {
                URI(link)
            } catch (_: URISyntaxException) {
                return null
            }
            val protocol = when (uri.scheme?.lowercase(Locale.ROOT)) {
                "http", "https" -> Protocol.HTTP
                "ftp" -> Protocol.FTP
                "magnet" -> Protocol.BITTORRENT
                else -> return null
            }
            if (protocol == Protocol.BITTORRENT) {
                val query = uri.rawSchemeSpecificPart.takeIf { it.startsWith('?') }
                    ?: return null
                val hasTopic = query.drop(1).split('&').any {
                    it.startsWith("xt=") && it.length > 3
                }
                if (link.length > 32768 || !hasTopic) return null
                return DownloadSource(link, "Magnet download", protocol)
            }
            val host = uri.host ?: return null
            val name = uri.path.orEmpty().trimEnd('/').substringAfterLast('/').ifBlank { host }
            return DownloadSource(link, name, protocol)
        }
    }
}
