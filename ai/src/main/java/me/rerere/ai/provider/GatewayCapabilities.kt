package me.rerere.ai.provider

import kotlinx.serialization.Serializable
import me.rerere.ai.registry.ModelRegistry
import me.rerere.ai.registry.RemoteModelCapability

// Null means the gateway did not specify this field. Explicit false overrides defaults.
@Serializable
data class GatewayCapabilities(
    val input: List<Modality>? = null,
    val output: List<Modality>? = null,
    val toolCall: Boolean? = null,
    val reasoning: Boolean? = null,
)

fun Model.withAutomaticCapabilities(remote: RemoteModelCapability? = null): Model {
    val gateway = gatewayCapabilities
    val defaults = remote?.abilities ?: ModelRegistry.MODEL_ABILITIES.getData(modelId)
    val resolved = ModelAbility.entries.filter { ability ->
        when (ability) {
            ModelAbility.TOOL -> gateway?.toolCall
            ModelAbility.REASONING -> gateway?.reasoning
        } ?: (ability in defaults)
    }
    return copy(
        inputModalities = gateway?.input ?: remote?.inputModalities
            ?: ModelRegistry.MODEL_INPUT_MODALITIES.getData(modelId),
        outputModalities = gateway?.output ?: remote?.outputModalities
            ?: ModelRegistry.MODEL_OUTPUT_MODALITIES.getData(modelId),
        abilities = resolved,
        capabilitySource = ModelCapabilitySource.AUTO,
    )
}
