package org.dhiksn.yomika.parsers.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Extension helpers for kotlinx.serialization JsonElement.
 */

internal fun JsonElement?.stringOrNull(): String? =
    (this as? JsonPrimitive)?.contentOrNull?.ifBlank { null }

internal fun JsonElement?.jsonObjectOrNull(): JsonObject? =
    this as? JsonObject

internal fun JsonElement?.jsonArrayOrNull(): JsonArray? =
    this as? JsonArray

/** Safe parse of a JSON string, returns null on failure. */
internal fun String.parseJsonOrNull(): JsonElement? = try {
    Json.parseToJsonElement(this)
} catch (_: Exception) {
    null
}

/** Safe parse, throws on failure. */
internal fun String.parseJson(): JsonElement =
    Json.parseToJsonElement(this)
