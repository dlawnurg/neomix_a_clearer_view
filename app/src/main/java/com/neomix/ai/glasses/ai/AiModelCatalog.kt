package com.neomix.ai.glasses.ai

import com.neomix.ai.glasses.data.AiProviderType

/** AI capability categories exposed as per-category model pickers in Settings. */
enum class AiModelCategory(val displayName: String) {
    IMAGE("Vision / Image"),
    TEXT("Chat / Text"),
    AUDIO("Audio / Speech"),
    VIDEO("Video")
}

/** Budget tier shown as a tag in the model dropdown (cheap models listed first). */
enum class AiModelTier(val label: String) {
    BUDGET("Budget"),
    PREMIUM("Premium"),
    PREVIEW("Preview")
}

data class AiCatalogModel(
    val id: String,
    val tier: AiModelTier,
    val note: String = ""
)

/**
 * Curated per-provider model catalog. Custom providers get editable suggestions plus the
 * built-in "Custom…" free-text escape hatch in the UI.
 */
object AiModelCatalog {

    const val CUSTOM_PICK = "__custom__"

    private val geminiLive = listOf(
        AiCatalogModel("gemini-2.5-flash-native-audio-preview-09-2025", AiModelTier.BUDGET, "Live voice (current)"),
        AiCatalogModel("gemini-2.5-flash-native-audio-preview-12-2025", AiModelTier.BUDGET, "Live voice (newest preview)"),
        AiCatalogModel("gemini-2.0-flash-live-001", AiModelTier.BUDGET, "Live voice (older)")
    )

    private val gemini = mapOf(
        AiModelCategory.IMAGE to listOf(
            AiCatalogModel("gemini-2.5-flash-lite", AiModelTier.BUDGET, "Cheap vision"),
            AiCatalogModel("gemini-2.5-flash", AiModelTier.BUDGET, "Fast multimodal"),
            AiCatalogModel("gemini-2.0-flash", AiModelTier.BUDGET, "Older multimodal"),
            AiCatalogModel("gemini-2.5-pro", AiModelTier.PREMIUM, "Best quality")
        ),
        AiModelCategory.TEXT to geminiLive,
        AiModelCategory.AUDIO to listOf(
            AiCatalogModel("gemini-2.5-flash-lite", AiModelTier.BUDGET, "Cheapest audio"),
            AiCatalogModel("gemini-2.5-flash", AiModelTier.BUDGET, "Native audio"),
            AiCatalogModel("gemini-2.5-pro", AiModelTier.PREMIUM, "Best audio understanding")
        ),
        AiModelCategory.VIDEO to listOf(
            AiCatalogModel("gemini-2.5-flash", AiModelTier.BUDGET, "Video understanding"),
            AiCatalogModel("gemini-2.5-pro", AiModelTier.PREMIUM, "Long-video analysis")
        )
    )

    private val openai = mapOf(
        AiModelCategory.IMAGE to listOf(
            AiCatalogModel("gpt-4o-mini", AiModelTier.BUDGET, "Cheap vision"),
            AiCatalogModel("gpt-4.1-mini", AiModelTier.BUDGET, "Cheap, newer"),
            AiCatalogModel("gpt-4o", AiModelTier.PREMIUM, "Strong vision"),
            AiCatalogModel("gpt-4.1", AiModelTier.PREMIUM, "Best quality")
        ),
        AiModelCategory.TEXT to listOf(
            AiCatalogModel("gpt-4o-mini", AiModelTier.BUDGET, "Cheap chat"),
            AiCatalogModel("gpt-4.1-mini", AiModelTier.BUDGET, "Cheap, newer"),
            AiCatalogModel("o4-mini", AiModelTier.PREVIEW, "Reasoning preview"),
            AiCatalogModel("gpt-4o", AiModelTier.PREMIUM, "Balanced"),
            AiCatalogModel("gpt-4.1", AiModelTier.PREMIUM, "Best quality")
        ),
        AiModelCategory.AUDIO to listOf(
            AiCatalogModel("whisper-1", AiModelTier.BUDGET, "Transcription"),
            AiCatalogModel("gpt-4o-transcribe", AiModelTier.BUDGET, "Newer STT"),
            AiCatalogModel("tts-1", AiModelTier.BUDGET, "TTS"),
            AiCatalogModel("gpt-4o-mini-tts", AiModelTier.BUDGET, "Steerable TTS")
        ),
        AiModelCategory.VIDEO to listOf(
            AiCatalogModel("gpt-4o-mini", AiModelTier.BUDGET, "Frame-based video"),
            AiCatalogModel("gpt-4o", AiModelTier.PREMIUM, "Better frames"),
            AiCatalogModel("gpt-4.1", AiModelTier.PREMIUM, "Best frames")
        )
    )

    private val custom = mapOf(
        AiModelCategory.IMAGE to listOf(
            AiCatalogModel("gpt-4o-mini", AiModelTier.BUDGET, "Common on OpenAI-compatible servers"),
            AiCatalogModel("llava", AiModelTier.BUDGET, "Local vision model"),
            AiCatalogModel("qwen2.5-vl", AiModelTier.BUDGET, "Local vision model")
        ),
        AiModelCategory.TEXT to listOf(
            AiCatalogModel("gpt-4o-mini", AiModelTier.BUDGET, "Common default"),
            AiCatalogModel("llama-3.3-70b", AiModelTier.BUDGET, "Open weights"),
            AiCatalogModel("qwen2.5", AiModelTier.BUDGET, "Local chat model")
        ),
        AiModelCategory.AUDIO to listOf(
            AiCatalogModel("whisper-1", AiModelTier.BUDGET, "Standard STT"),
            AiCatalogModel("faster-whisper", AiModelTier.BUDGET, "Local STT")
        ),
        AiModelCategory.VIDEO to listOf(
            AiCatalogModel("gpt-4o-mini", AiModelTier.BUDGET, "Frame-based video")
        )
    )

    fun modelsFor(provider: AiProviderType, category: AiModelCategory): List<AiCatalogModel> {
        val table = when (provider) {
            AiProviderType.GEMINI_LIVE -> gemini
            AiProviderType.OPENAI_REALTIME -> openai
            AiProviderType.CUSTOM_PIPELINE -> custom
        }
        return table[category] ?: emptyList()
    }

    /** Default dropdown selection per category; falls back to [AiModelCatalog.CUSTOM_PICK]. */
    fun defaultIdFor(provider: AiProviderType, category: AiModelCategory, currentModel: String): String {
        val list = modelsFor(provider, category)
        list.firstOrNull { it.id == currentModel }?.let { return it.id }
        return CUSTOM_PICK
    }
}
