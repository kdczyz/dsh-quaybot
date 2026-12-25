package com.dsh.remote.hermes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal fun JsonElement?.hStr(): String? = (this as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.hs(key: String): String? = this[key].hStr()

internal fun JsonObject.hi(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.hl(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

internal fun JsonObject.hd(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

internal fun JsonObject.hb(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.hobj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.harr(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonArray.hobjects(): List<JsonObject> = mapNotNull { it as? JsonObject }
