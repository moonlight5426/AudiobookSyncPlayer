package com.listensync.audiobook.data.comments

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

internal object CommentJson {
    fun parse(raw: String): JsonElement = try {
        Json.parseToJsonElement(raw)
    } catch (_: SerializationException) {
        throw CommentSourceException(CommentFailure.RESPONSE, "评论源返回了无效的 JSON")
    }

    fun field(root: JsonElement?, path: String): JsonElement? {
        if (path.isEmpty() || path == "$") return root
        return path.removePrefix("$.").split('.').fold(root) { value, key ->
            when (value) {
                is JsonObject -> value[key]
                is JsonArray -> key.toIntOrNull()?.let(value::getOrNull)
                else -> null
            }
        }
    }

    fun text(root: JsonElement?, vararg paths: String): String? = paths.firstNotNullOfOrNull {
        (field(root, it) as? JsonPrimitive)?.takeIf { value -> value != JsonNull }?.content
            ?.takeIf(String::isNotBlank)
    }

    fun number(root: JsonElement?, vararg paths: String): Int? = paths.firstNotNullOfOrNull {
        (field(root, it) as? JsonPrimitive)?.intOrNull
    }

    fun array(root: JsonElement, vararg paths: String): JsonArray =
        (root as? JsonArray) ?: paths.firstNotNullOfOrNull { field(root, it) as? JsonArray }
        ?: throw CommentSourceException(CommentFailure.RESPONSE, "响应中找不到评论列表")
}
