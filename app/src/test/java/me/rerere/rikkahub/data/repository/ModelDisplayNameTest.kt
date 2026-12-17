package me.rerere.rikkahub.data.repository

import me.rerere.ai.provider.GatewayCapabilities
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelCapabilitySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelDisplayNameTest {
    private val id = "auto/deepseek-v4.1-flash"
    private val fetched = Model(modelId = id, displayName = "DeepSeek V4.1 Flash")

    @Test
    fun gatewayNameTakesPriorityWhenAvailable() {
        assertEquals("DeepSeek V4.1 Flash", fetched.explicitDisplayNameOrNull())
        assertNull(fetched.copy(displayName = " $id ").explicitDisplayNameOrNull())
        assertNull(fetched.copy(displayName = " ").explicitDisplayNameOrNull())
    }

    @Test
    fun refreshFillsMissingNamesWithoutChangingIdentity() {
        for (name in listOf("", id)) {
            val saved = Model(modelId = id, displayName = name)
            assertEquals(saved.copy(displayName = fetched.displayName), saved.withFetchedMetadata(fetched))
        }
    }

    @Test
    fun refreshPreservesCustomNameAndStillFillsMissingIcon() {
        val saved = Model(modelId = id, displayName = "主力")
        val remote = fetched.copy(iconUrl = "icon")
        assertEquals(saved.copy(iconUrl = "icon"), saved.withFetchedMetadata(remote))
        assertEquals(saved, saved.withFetchedMetadata(remote.copy(modelId = "other")))
    }

    @Test
    fun onlyAutomaticModelsAdoptGatewayCapabilities() {
        val remote = fetched.copy(
            capabilitySource = ModelCapabilitySource.AUTO,
            abilities = listOf(ModelAbility.TOOL),
            gatewayCapabilities = GatewayCapabilities(toolCall = true),
        )
        val saved = fetched.copy(capabilitySource = ModelCapabilitySource.AUTO)
        assertEquals(remote, saved.withFetchedMetadata(remote))
        val manual = saved.markCapabilitiesManual()
        assertEquals(manual, manual.withFetchedMetadata(remote))
    }

    @Test
    fun refreshPreservesRawOwnerAndClearsStaleOwner() {
        val saved = fetched.copy(ownedBy = "codex")
        for (owner in listOf("workbuddy-ai", "CodeArts", null)) {
            assertEquals(saved.copy(ownedBy = owner), saved.withFetchedMetadata(fetched.copy(ownedBy = owner)))
        }
    }

    @Test
    fun refreshUpdatesChannelIndependentlyOfNameAndOwner() {
        val saved = fetched.copy(displayName = "我的模型", ownedBy = "codearts")
        val remote = fetched.copy(ownedBy = "codearts", channelLabel = "routing group")
        val updated = saved.withFetchedMetadata(remote)
        assertEquals(saved.copy(channelLabel = "routing group"), updated)
        assertEquals(saved, updated.withFetchedMetadata(remote.copy(channelLabel = null)))
    }
}
