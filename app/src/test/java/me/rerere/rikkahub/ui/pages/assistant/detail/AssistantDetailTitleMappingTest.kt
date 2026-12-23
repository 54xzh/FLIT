package me.rerere.rikkahub.ui.pages.assistant.detail

import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantDetailTitleMappingTest {

    @Test
    fun `maps every sub-route to its localized string resource`() {
        assertEquals(
            R.string.assistant_page_tab_profile,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.PROFILE),
        )
        assertEquals(
            R.string.assistant_page_tab_prompt,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.PROMPTS),
        )
        assertEquals(
            R.string.context_management_title,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.CONTEXT_MANAGEMENT),
        )
        assertEquals(
            R.string.assistant_lorebooks_title,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.LOREBOOKS),
        )
        assertEquals(
            R.string.assistant_page_group_models,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.MODEL),
        )
        assertEquals(
            R.string.assistant_page_tab_memory,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.MEMORY),
        )
        assertEquals(
            R.string.assistant_page_tab_tools_search,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.TOOLS),
        )
        assertEquals(
            R.string.assistant_page_tab_ui_customization,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.UI),
        )
        assertEquals(
            R.string.assistant_page_tab_advanced,
            assistantDetailSubPageTitleRes(AssistantDetailRoutes.ADVANCED),
        )
    }

    @Test
    fun `returns null for home unknown and null routes`() {
        assertNull(assistantDetailSubPageTitleRes(AssistantDetailRoutes.HOME))
        assertNull(assistantDetailSubPageTitleRes("unknown_route"))
        assertNull(assistantDetailSubPageTitleRes(null))
    }
}
