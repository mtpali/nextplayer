package dev.anilbeesetti.nextplayer.feature.network

import java.net.URI

internal fun isValidPlayableUrl(rawUrl: String): Boolean = runCatching {
    val uri = URI(rawUrl.trim())
    uri.scheme?.lowercase() in setOf(
        "http",
        "https",
        "rtsp",
    ) && !uri.host.isNullOrBlank()
}.getOrDefault(false)
