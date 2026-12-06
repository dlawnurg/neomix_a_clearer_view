package com.neomix.ai.glasses

import com.neomix.ai.glasses.ai.AiModelCatalog
import com.neomix.ai.glasses.ai.AiModelCategory
import com.neomix.ai.glasses.ai.AiModelTier
import com.neomix.ai.glasses.data.AiProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiModelCatalogTest {

    @Test
    fun `every provider has suggestions for every category`() {
        for (provider in AiProviderType.entries) {
            for (category in AiModelCategory.entries) {
                assertTrue(
                    "Missing catalog for $provider/$category",
                    AiModelCatalog.modelsFor(provider, category).isNotEmpty()
                )
            }
        }
    }

    @Test
    fun `gemini catalog contains expected curated models`() {
        val image = AiModelCatalog.modelsFor(AiProviderType.GEMINI_LIVE, AiModelCategory.IMAGE).map { it.id }
        assertTrue(image.contains("gemini-2.5-flash"))
        assertTrue(image.contains("gemini-2.5-pro"))
        assertTrue(image.contains("gemini-2.5-flash-lite"))
    }

    @Test
    fun `openai audio catalog contains transcription and tts models`() {
        val audio = AiModelCatalog.modelsFor(AiProviderType.OPENAI_REALTIME, AiModelCategory.AUDIO).map { it.id }
        assertTrue(audio.contains("whisper-1"))
        assertTrue(audio.contains("gpt-4o-transcribe"))
        assertTrue(audio.contains("tts-1"))
    }

    @Test
    fun `budget models are ordered before premium`() {
        for (provider in AiProviderType.entries) {
            for (category in AiModelCategory.entries) {
                val tiers = AiModelCatalog.modelsFor(provider, category).map { it.tier }
                val firstPremium = tiers.indexOf(AiModelTier.PREMIUM)
                val lastBudget = tiers.lastIndexOf(AiModelTier.BUDGET)
                if (firstPremium >= 0 && lastBudget >= 0) {
                    assertTrue("Budget after premium in $provider/$category", lastBudget < firstPremium)
                }
            }
        }
    }

    @Test
    fun `gemini TEXT catalog only contains Live-capable models`() {
        val text = AiModelCatalog.modelsFor(AiProviderType.GEMINI_LIVE, AiModelCategory.TEXT).map { it.id }
        assertTrue(text.isNotEmpty())
        assertTrue(text.all { it.contains("live", ignoreCase = true) || it.contains("native-audio") })
        assertTrue("Standard chat model must not appear in Live catalog", !text.contains("gemini-2.5-flash"))
    }

    @Test
    fun `defaultIdFor falls back to CUSTOM for unknown model`() {
        assertEquals(
            AiModelCatalog.CUSTOM_PICK,
            AiModelCatalog.defaultIdFor(AiProviderType.GEMINI_LIVE, AiModelCategory.TEXT, "my-own-model")
        )
        assertEquals(
            "gemini-2.5-flash",
            AiModelCatalog.defaultIdFor(AiProviderType.GEMINI_LIVE, AiModelCategory.IMAGE, "gemini-2.5-flash")
        )
    }
}
