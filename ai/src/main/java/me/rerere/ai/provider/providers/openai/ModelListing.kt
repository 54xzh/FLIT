package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Request

internal fun modelListRequest(url: String, key: String): Request =
    Request.Builder()
        .url(url)
        .header("Authorization", "Bearer $key")
        .header("User-Agent", "deepseek-harness/compatible FLIT")
        .header("Accept", "application/json")
        .build()

internal fun JsonObject.channelLabel(): String? {
    fun field(key: String) = (this[key] as? JsonPrimitive)
        ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

    val displayName = field("display_name") ?: return null
    val name = field("name") ?: return null
    val prefix = "$displayName · "
    if (!name.startsWith(prefix)) return null
    return name.removePrefix(prefix).trim().takeIf { it.isNotEmpty() }
}
