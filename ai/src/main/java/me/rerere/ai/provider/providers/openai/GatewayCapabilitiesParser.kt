package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import me.rerere.ai.provider.GatewayCapabilities
import me.rerere.ai.provider.Modality

internal fun JsonObject.gatewayCapabilities(): GatewayCapabilities? {
    val modalities = this["modalities"] as? JsonObject
    val architecture = this["architecture"] as? JsonObject
    fun readModalities(key: String): List<Modality>? {
        val values = modalities?.get(key) as? JsonArray
            ?: architecture?.get("${key}_modalities") as? JsonArray
            ?: return null
        return values.mapNotNull { item ->
            val value = (item as? JsonPrimitive)?.content
            Modality.entries.find { it.name.equals(value, ignoreCase = true) }
        }.distinct().ifEmpty { null }
    }

    val parameters = (this["supported_parameters"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
    return GatewayCapabilities(
        input = readModalities("input"),
        output = readModalities("output"),
        toolCall = (this["tool_call"] as? JsonPrimitive)?.booleanOrNull
            ?: true.takeIf { "tools" in parameters },
        reasoning = (this["reasoning"] as? JsonPrimitive)?.booleanOrNull
            ?: true.takeIf { "reasoning" in parameters },
    ).takeUnless { it == GatewayCapabilities() }
}
