package me.rerere.rikkahub.ui.pages.setting

import me.rerere.ai.provider.Model
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelChannelFilterTest {
    private val route = Model(modelId = "auto/test", displayName = "Test Flash", channelLabel = "routing group", ownedBy = "codearts")
    private val direct = Model(modelId = "direct/test", displayName = "Test Flash", channelLabel = "CodeArts", ownedBy = "codearts")
    private val fallback = Model(modelId = "other", channelLabel = " ", ownedBy = "WorkBuddy AI")
    private val unknown = Model(modelId = "unknown")
    private val models = listOf(route, direct, fallback, unknown)

    @Test
    fun channelsPreferTheNameSuffixOverTheOwner() {
        assertEquals(listOf("CodeArts", "routing group", "WorkBuddy AI"), availableModelChannels(models + direct))
        assertEquals(listOf(route), filterListedModels(models, "routing group", ""))
        assertEquals(listOf(fallback), filterListedModels(models, "WorkBuddy AI", ""))
    }

    @Test
    fun searchAndChannelConstrainTheSameSelection() {
        assertEquals(listOf(direct), filterListedModels(models, "CodeArts", "DIRECT flash"))
        assertEquals(emptyList<Model>(), filterListedModels(models, "CodeArts", "auto"))
        assertEquals(listOf(route, direct), filterListedModels(models, null, "flash"))
        assertEquals(models, filterListedModels(models, null, ""))
    }

    @Test
    fun onlyShowTabsWhenTheyCanNarrowTheList() {
        assertEquals(emptyList<String>(), availableModelChannels(listOf(unknown)))
        assertEquals(emptyList<String>(), availableModelChannels(listOf(route, route)))
        assertEquals(listOf("CodeArts"), availableModelChannels(listOf(direct, unknown)))
    }
}
