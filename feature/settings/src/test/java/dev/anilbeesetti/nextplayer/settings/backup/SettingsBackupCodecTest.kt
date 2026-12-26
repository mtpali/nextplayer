package dev.anilbeesetti.nextplayer.settings.backup

import dev.anilbeesetti.nextplayer.core.model.ApplicationPreferences
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupCodecTest {
    private val codec = SettingsBackupCodec(
        subtitleEncodings = setOf(
            "",
            "UTF-8",
            "UTF-16",
        ),
    )
    private val application = ApplicationPreferences(useHighContrastDarkTheme = true)
    private val player = PlayerPreferences(
        autoplay = false,
        defaultPlaybackSpeed = 1.5f,
    )

    @Test
    fun exportIncludesDefaultsAndOmitsDeprecatedAndSensitiveFields() {
        val root = Json.parseToJsonElement(
            codec.encode(
                application,
                player,
            ),
        ).jsonObject

        assertTrue(
            root.getValue(
                "applicationPreferences",
            ).jsonObject.getValue("useHighContrastDarkTheme").jsonPrimitive.boolean,
        )
        assertFalse(
            root.getValue(
                "playerPreferences",
            ).jsonObject.getValue("autoplay").jsonPrimitive.boolean,
        )
        assertTrue(root.getValue("playerPreferences").jsonObject.containsKey("subtitleTextSize"))
        assertFalse(root.getValue("playerPreferences").jsonObject.containsKey("useSwipeControls"))
        assertFalse(root.containsKey("networkConnections"))
        assertFalse(root.containsKey("sshKeys"))
    }

    @Test
    fun allSettingsRoundTrip() {
        val restored = decode(
            codec.encode(
                application,
                player,
            ),
        )

        assertEquals(
            application,
            restored.applicationPreferences,
        )
        assertEquals(
            player,
            restored.playerPreferences,
        )
    }

    @Test
    fun missingUnknownAndDeprecatedFieldsPreserveCurrentSettings() {
        val restored = decode(
            """{"version":999,"playerPreferences":{"autoplay":true,"futureSetting":42,"useSwipeControls":false}}""",
        )

        assertEquals(
            application,
            restored.applicationPreferences,
        )
        assertEquals(
            player.copy(autoplay = true),
            restored.playerPreferences,
        )
    }

    @Test
    fun invalidTypesEnumsAndListsDoNotDiscardValidSiblings() {
        val restored = decode(
            """{
                "applicationPreferences":{"themeConfig":"FUTURE","excludeFolders":["/Movies",1],"showSizeField":true},
                "playerPreferences":{"autoplay":"true","seekIncrement":null,"defaultPlaybackSpeed":"2.0","subtitleFont":false,"rememberSelections":false}
            }""",
        )

        assertEquals(
            application.copy(showSizeField = true),
            restored.applicationPreferences,
        )
        assertEquals(
            player.copy(rememberSelections = false),
            restored.playerPreferences,
        )
    }

    @Test
    fun outOfRangeValuesAndUnknownEncodingsAreIgnoredIndividually() {
        val restored = decode(
            """{
                "applicationPreferences":{"newVideoThresholdDays":-1,"thumbnailFramePosition":2},
                "playerPreferences":{"defaultPlaybackSpeed":100,"seekIncrement":0,"controllerAutoHideTimeout":-1,"subtitleTextSize":1000,"subtitleTextEncoding":"not-a-charset","autoPip":false}
            }""",
        )

        assertEquals(
            application,
            restored.applicationPreferences,
        )
        assertEquals(
            player.copy(autoPip = false),
            restored.playerPreferences,
        )
    }

    @Test
    fun numericFloatsAcceptIntegralJsonValues() {
        val restored = decode("""{"playerPreferences":{"defaultPlaybackSpeed":2}}""")

        assertEquals(
            2f,
            restored.playerPreferences.defaultPlaybackSpeed,
        )
    }

    @Test
    fun invalidSectionDoesNotDiscardOtherSections() {
        val restored = decode(
            """{"applicationPreferences":[],"playerPreferences":{"autoplay":true}}""",
        )

        assertEquals(
            application,
            restored.applicationPreferences,
        )
        assertTrue(restored.playerPreferences.autoplay)
    }

    @Test(expected = IllegalArgumentException::class)
    fun unrelatedJsonIsRejected() {
        codec.parse("""{"other":"data"}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun malformedJsonIsRejected() {
        codec.parse("{broken")
    }

    private fun decode(content: String) = codec.decode(
        codec.parse(content),
        application,
        player,
    )
}
