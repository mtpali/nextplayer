package dev.anilbeesetti.nextplayer.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPreferencesSubtitleTest {
    @Test
    fun customAppearanceKeepsStyledSubtitlesAsText() {
        val preferences = PlayerPreferences(applyEmbeddedStyles = true)
        assertTrue(preferences.renderEmbeddedStyles)
        assertFalse(preferences.copy(subtitleFont = Font.CUSTOM).renderEmbeddedStyles)
        assertFalse(preferences.copy(subtitleTextColor = -256).renderEmbeddedStyles)
        assertFalse(preferences.copy(subtitleBlackShadow = true).renderEmbeddedStyles)
    }

    @Test
    fun `old subtitle settings retain defaults for new appearance options`() {
        val preferences = Json.decodeFromString(
            PlayerPreferences.serializer(),
            """{"subtitleFont":"SERIF","subtitleTextSize":24,"subtitleBackground":true}""",
        )

        assertEquals(
            Font.SERIF,
            preferences.subtitleFont,
        )
        assertEquals(
            24,
            preferences.subtitleTextSize,
        )
        assertEquals(
            PlayerPreferences.DEFAULT_SUBTITLE_VERTICAL_POSITION,
            preferences.subtitleVerticalPosition,
        )
        assertEquals(
            PlayerPreferences.DEFAULT_SUBTITLE_TEXT_COLOR,
            preferences.subtitleTextColor,
        )
        assertFalse(preferences.subtitleBlackShadow)
        assertNull(preferences.customSubtitleFontId)
    }

    @Test
    fun `custom font selection and appearance survive serialization`() {
        val preferences = PlayerPreferences(
            subtitleFont = Font.CUSTOM,
            customSubtitleFontId = "d38d13c1-6df1-4f1f-8cb0-b116782ad8d2.ttf",
            customSubtitleFontName = "My Font.ttf",
            subtitleTextColor = 0xFFFFFF00.toInt(),
            subtitleBlackShadow = true,
            subtitleVerticalPosition = 15,
        )

        val encoded = Json.encodeToString(
            PlayerPreferences.serializer(),
            preferences,
        )
        assertEquals(
            preferences,
            Json.decodeFromString(
                PlayerPreferences.serializer(),
                encoded,
            ),
        )
    }

    @Test
    fun `existing outline setting becomes a black shadow`() {
        val preferences = Json.decodeFromString(
            PlayerPreferences.serializer(),
            """{"subtitleBlackOutline":true}""",
        )

        assertEquals(
            true,
            preferences.subtitleBlackShadow,
        )
    }
}
