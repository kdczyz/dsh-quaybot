package com.dsh.remote.antigravity

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal fun JsonElement?.ags(): String? = (this as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.agsStr(key: String): String? = this[key].ags()

internal fun JsonObject.agsInt(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.agsLong(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

internal fun JsonObject.agsDouble(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

internal fun JsonObject.agsBool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.agsObj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.agsArr(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonArray.agsObjects(): List<JsonObject> = mapNotNull { it as? JsonObject }
