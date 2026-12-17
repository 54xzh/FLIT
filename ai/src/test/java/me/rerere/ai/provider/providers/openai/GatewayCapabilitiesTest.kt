package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.withAutomaticCapabilities
import me.rerere.ai.registry.RemoteModelCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GatewayCapabilitiesTest {
    private fun parse(body: String) = Json.parseToJsonElement(body).jsonObject.gatewayCapabilities()

    @Test
    fun readsGatewayFieldsAndKeepsUnspecifiedOutput() {
        val gateway = parse("""{"modalities":{"input":["text","image","audio"]},"tool_call":true,"reasoning":true}""")
        val model = Model(modelId = "auto/test", gatewayCapabilities = gateway)
        val remote = RemoteModelCapability(model.modelId, outputModalities = listOf(Modality.IMAGE))
        val resolved = model.withAutomaticCapabilities(remote)
        assertEquals(listOf(Modality.TEXT, Modality.IMAGE, Modality.AUDIO), resolved.inputModalities)
        assertEquals(listOf(Modality.IMAGE), resolved.outputModalities)
        assertEquals(listOf(ModelAbility.TOOL, ModelAbility.REASONING), resolved.abilities)
    }

    @Test
    fun explicitFalseAndTextOnlyOverrideDefaults() {
        val gateway = parse("""{"modalities":{"input":["text"]},"tool_call":false,"supported_parameters":["tools"]}""")
        val remote = RemoteModelCapability(
            "test", inputModalities = listOf(Modality.TEXT, Modality.IMAGE),
            abilities = listOf(ModelAbility.TOOL, ModelAbility.REASONING),
        )
        val model = Model(modelId = "test", gatewayCapabilities = gateway).withAutomaticCapabilities(remote)
        assertEquals(listOf(Modality.TEXT), model.inputModalities)
        assertEquals(listOf(ModelAbility.REASONING), model.abilities)
    }

    @Test
    fun malformedAndUnknownFieldsLeaveDefaultsAlone() {
        assertNull(parse("""{"modalities":{"input":[{},null,"video"],"output":[]},"reasoning":{},"tool_call":null}"""))
        assertEquals(true, parse("""{"supported_parameters":["tools"]}""")?.toolCall)
    }
}
