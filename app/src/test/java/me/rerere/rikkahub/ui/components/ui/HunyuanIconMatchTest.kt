package me.rerere.rikkahub.ui.components.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class HunyuanIconMatchTest {
    @Test
    fun matchesHunyuanAndHy3Hy4Variants() {
        listOf(
            "hy3",
            "hy4",
            "HY3",
            "HY4",
            "hy-3",
            "hy-4",
            "hy_3.0",
            "hy4-turbo",
            "tencent/hy-3",
            "hunyuan-turbo",
            "混元",
            "腾讯混元",
        ).forEach { name ->
            assertEquals(name, "hunyuan-color.svg", computeAIIconByName(name))
        }
    }

    @Test
    fun doesNotMatchUnrelatedHyNames() {
        listOf(
            "why3",
            "python3",
            "hy30",
            "hy4o",
        ).forEach { name ->
            assertNotEquals(name, "hunyuan-color.svg", computeAIIconByName(name))
        }
    }
}
