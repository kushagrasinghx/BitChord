package com.music.bitchord.data.sources.tidal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Small JSON helpers shared by the Tidal API and its tests. */
internal val TidalJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

internal fun parseTidalObject(text: String): JsonObject? =
    runCatching { TidalJson.parseToJsonElement(text) as? JsonObject }.getOrNull()

internal fun JsonObject.tidalString(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

internal fun JsonObject.tidalLong(name: String): Long? =
    (this[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.toLongOrNull()

internal fun JsonObject.tidalInt(name: String): Int? = tidalLong(name)?.toInt()

internal fun JsonObject.tidalDouble(name: String): Double? =
    (this[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.toDoubleOrNull()

internal fun JsonObject.tidalBool(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.let { value ->
        when (value.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }

internal fun JsonObject.tidalObject(name: String): JsonObject? = this[name] as? JsonObject

internal fun JsonObject.tidalArray(name: String): JsonArray? = this[name] as? JsonArray
