package com.dsh.remote.ui.screens.chat

import com.dsh.remote.gateway.LiveSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSelectorFavouriteTest {

    private val sampleCatalog = listOf(
        LiveSession.ModelOption("antigravity", "Antigravity", "gemini-neon-high", "Gemini Neon (High)"),
        LiveSession.ModelOption("antigravity", "Antigravity", "gemini-neon-low", "Gemini Neon (Low)"),
        LiveSession.ModelOption("antigravity", "Antigravity", "gemini-carbon-high", "Gemini Carbon (High)"),
        LiveSession.ModelOption("openai", "OpenAI", "gpt-5", "GPT-5"),
        // duplicate should be deduplicated
        LiveSession.ModelOption("openai", "OpenAI", "gpt-5", "GPT-5"),
    )

    @Test
    fun `favourited models are pinned at top and removed from provider groups`() {
        val grouped = partitionAndGroupModels(
            catalog = sampleCatalog,
            query = "",
            favouriteIds = setOf("openai/gpt-5", "antigravity/gemini-carbon-high"),
        )

        assertEquals(
            listOf("gemini-carbon-high", "gpt-5"),
            grouped.favourites.map { it.modelId },
        )
        assertEquals(listOf("Antigravity"), grouped.othersByProvider.keys.toList())
        assertEquals(
            listOf("gemini-neon-high", "gemini-neon-low"),
            grouped.othersByProvider["Antigravity"]?.map { it.modelId },
        )
    }

    @Test
    fun `search filter applies to both pinned favourites and remaining models`() {
        val grouped = partitionAndGroupModels(
            catalog = sampleCatalog,
            query = "neon",
            favouriteIds = setOf("openai/gpt-5", "antigravity/gemini-neon-low"),
        )

        assertEquals(listOf("gemini-neon-low"), grouped.favourites.map { it.modelId })
        assertEquals(listOf("gemini-neon-high"), grouped.othersByProvider["Antigravity"]?.map { it.modelId })
        assertTrue("openai" !in grouped.othersByProvider.keys.map { it.lowercase() })
    }

    @Test
    fun `empty favourites leaves all models grouped by provider`() {
        val grouped = partitionAndGroupModels(
            catalog = sampleCatalog,
            query = "",
            favouriteIds = emptySet(),
        )

        assertTrue(grouped.favourites.isEmpty())
        assertEquals(listOf("Antigravity", "OpenAI"), grouped.othersByProvider.keys.toList())
        assertEquals(1, grouped.othersByProvider["OpenAI"]?.size)
    }
}
