package dev.anilbeesetti.nextplayer.settings.backup

import android.content.Context
import android.net.Uri
import android.util.Base64
import dev.anilbeesetti.nextplayer.core.data.repository.PreferencesRepository
import dev.anilbeesetti.nextplayer.core.ui.R
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.annotation.Single

@Single
class SettingsBackupService(
    private val context: Context,
    private val preferencesRepository: PreferencesRepository,
) {
    private val codec = SettingsBackupCodec(
        subtitleEncodings = context.resources.getStringArray(R.array.charsets_list).map {
            it.substringAfterLast(
                delimiter = "(",
                missingDelimiterValue = "",
            )
                .substringBeforeLast(delimiter = ")")
        }.toSet(),
    )

    suspend fun exportSettings(uri: Uri): Unit = withContext(Dispatchers.IO) {
        val bytes = codec.encode(
            applicationPreferences = preferencesRepository.applicationPreferences.value,
            playerPreferences = preferencesRepository.playerPreferences.value,
        ).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BACKUP_BYTES)
        checkNotNull(
            context.contentResolver.openOutputStream(
                uri,
                "wt",
            ),
        ).use {
            it.write(bytes)
        }
    }

    suspend fun readSettings(uri: Uri): String = withContext(Dispatchers.IO) {
        val content = checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_BACKUP_BYTES)
                output.write(
                    buffer,
                    0,
                    count,
                )
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
                .removePrefix("\uFEFF")
        }
        codec.parse(content)
        content
    }

    suspend fun importSettings(content: String): Unit = withContext(Dispatchers.IO) {
        val imported = codec.decode(
            content = codec.parse(content),
            applicationPreferences = preferencesRepository.applicationPreferences.value,
            playerPreferences = preferencesRepository.playerPreferences.value,
        )
        preferencesRepository.updateApplicationPreferences { imported.applicationPreferences }
        preferencesRepository.updatePlayerPreferences { imported.playerPreferences }
        // Preference data sources log storage failures; do not report an import that did not persist.
        check(
            withTimeoutOrNull(5_000) {
                preferencesRepository.applicationPreferences.first {
                    it ==
                        imported.applicationPreferences
                }
                preferencesRepository.playerPreferences.first { it == imported.playerPreferences }
                true
            } == true,
        )
    }

    private companion object {
        const val MAX_BACKUP_BYTES = 32 * 1024 * 1024
    }
}
