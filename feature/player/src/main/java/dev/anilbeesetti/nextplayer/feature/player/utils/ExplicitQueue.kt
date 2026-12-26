package dev.anilbeesetti.nextplayer.feature.player.utils

import android.os.Bundle
import androidx.media3.common.MediaItem

private const val EXPLICIT_PLAYLIST_KEY = "dev.anilbeesetti.nextplayer.extra.EXPLICIT_PLAYLIST"

internal val MediaItem.isExplicitPlaylistItem: Boolean
    get() = requestMetadata.extras?.getBoolean(EXPLICIT_PLAYLIST_KEY) == true

internal fun MediaItem.asExplicitPlaylistItem(): MediaItem = buildUpon()
    .setRequestMetadata(
        requestMetadata.buildUpon().setExtras(
            (requestMetadata.extras?.let(block = ::Bundle) ?: Bundle()).apply {
                putBoolean(
                    EXPLICIT_PLAYLIST_KEY,
                    true,
                )
            },
        ).build(),
    ).build()
