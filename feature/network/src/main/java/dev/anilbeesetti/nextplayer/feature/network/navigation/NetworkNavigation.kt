package dev.anilbeesetti.nextplayer.feature.network.navigation

import android.net.Uri
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.anilbeesetti.nextplayer.feature.network.screens.list.NetworkScreen
import kotlinx.serialization.Serializable

@Serializable
object NetworkRoute : NavKey

fun EntryProviderScope<NavKey>.networkEntry(
    onSettingsClick: () -> Unit,
    onOpenStream: (Uri) -> Unit,
) {
    entry<NetworkRoute> {
        NetworkScreen(
            onSettingsClick = onSettingsClick,
            onOpenStream = onOpenStream,
        )
    }
}
