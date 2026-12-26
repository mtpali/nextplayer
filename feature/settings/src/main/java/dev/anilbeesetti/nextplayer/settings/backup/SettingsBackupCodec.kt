package dev.anilbeesetti.nextplayer.settings.backup

import dev.anilbeesetti.nextplayer.core.model.ApplicationPreferences
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer

internal data class ImportedSettings(
    val applicationPreferences: ApplicationPreferences,
    val playerPreferences: PlayerPreferences,
)

@OptIn(ExperimentalSerializationApi::class)
internal class SettingsBackupCodec(private val subtitleEncodings: Set<String>) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    fun encode(
        applicationPreferences: ApplicationPreferences,
        playerPreferences: PlayerPreferences,
    ): String = buildJsonObject {
        put(
            "version",
            1,
        )
        put(
            "applicationPreferences",
            json.encodeToJsonElement(applicationPreferences),
        )
        put(
            "playerPreferences",
            JsonObject(
                json.encodeToJsonElement(playerPreferences).jsonObject -
                    setOf(
                        "useSwipeControls",
                        "customSubtitleFontId",
                        "customSubtitleFontName",
                    ),
            ),
        )
    }.let {
        json.encodeToString(
            JsonObject.serializer(),
            it,
        )
    }

    fun parse(content: String): JsonObject {
        val root = json.parseToJsonElement(content) as? JsonObject
            ?: throw IllegalArgumentException("Settings must be a JSON object")
        require(
            root["applicationPreferences"] is JsonObject ||
                root["playerPreferences"] is JsonObject,
        ) { "No supported settings found" }
        return root
    }

    fun decode(
        content: JsonObject,
        applicationPreferences: ApplicationPreferences,
        playerPreferences: PlayerPreferences,
    ): ImportedSettings = ImportedSettings(
        applicationPreferences = merge(
            applicationPreferences,
            content["applicationPreferences"],
        ),
        playerPreferences = merge(
            playerPreferences,
            content["playerPreferences"],
        ),
    )

    private inline fun <reified T> merge(current: T, fields: JsonElement?): T {
        if (fields !is JsonObject) return current
        val serializer = serializer<T>()
        var result = current
        fields.forEach { (name, value) ->
            val index = serializer.descriptor.getElementIndex(name)
            if (index < 0 || name == "useSwipeControls") return@forEach
            if (!isValidValue(
                    value,
                    serializer.descriptor.getElementDescriptor(index),
                ) ||
                !isValidSetting(
                    name,
                    value,
                )
            ) {
                return@forEach
            }
            val updated = json.encodeToJsonElement(
                serializer,
                result,
            ).jsonObject.toMutableMap()
            updated[name] = value
            try {
                result = json.decodeFromJsonElement(
                    serializer,
                    JsonObject(updated),
                )
            } catch (_: SerializationException) {
                // A single unsupported field must not discard the other imported preferences.
            }
        }
        return result
    }

    private fun isValidValue(value: JsonElement, descriptor: SerialDescriptor): Boolean {
        if (value == JsonNull) return descriptor.isNullable
        val primitive = value as? JsonPrimitive
        return when (descriptor.kind) {
            PrimitiveKind.BOOLEAN -> primitive?.let { !it.isString && it.booleanOrNull != null } ==
                true

            PrimitiveKind.STRING, PrimitiveKind.CHAR -> primitive?.isString == true

            PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG ->
                primitive?.let { !it.isString && it.longOrNull != null } == true

            PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> primitive?.let {
                !it.isString && it.doubleOrNull?.isFinite() == true &&
                    (
                        descriptor.kind != PrimitiveKind.FLOAT ||
                            it.doubleOrNull!!.toFloat().isFinite()
                        )
            } == true

            SerialKind.ENUM -> primitive?.let {
                it.isString && descriptor.getElementIndex(it.content) >= 0
            } == true

            StructureKind.LIST ->
                value is JsonArray &&
                    value.all {
                        isValidValue(
                            it,
                            descriptor.getElementDescriptor(0),
                        )
                    }

            else -> false
        }
    }

    private fun isValidSetting(name: String, value: JsonElement): Boolean {
        val number = (value as? JsonPrimitive)?.doubleOrNull
        return when (name) {
            "playerBrightness", "thumbnailFramePosition" -> number != null && number in 0.0..1.0

            "defaultPlaybackSpeed", "longPressControlsSpeed" -> number != null && number in 0.2..4.0

            "seekSensitivity", "volumeGestureSensitivity", "brightnessGestureSensitivity" ->
                number != null && number in 0.1..2.0

            "seekIncrement" -> number != null && number in 1.0..60.0

            "controllerAutoHideTimeout" -> number != null && number in 0.0..600.0

            "customSubtitleFontId", "customSubtitleFontName" -> false

            "subtitleVerticalPosition" -> number != null && number in 0.0..30.0

            "subtitleTextColor" -> number == -1.0 || number == -256.0

            "subtitleOffsetY" -> number != null && number in -1.0..1.0

            "subtitleTextSize" -> number != null && number in 10.0..60.0

            "newVideoThresholdDays" -> number != null && number in 0.0..30.0

            "minDurationForFastSeek" -> number != null && number >= 0

            "subtitleTextEncoding" -> (value as? JsonPrimitive)?.content in subtitleEncodings

            else -> true
        }
    }
}
