package com.neomix.ai.glasses.ai

import com.neomix.ai.glasses.data.AppSettings
import java.util.UUID

enum class AiConnectionState {
    IDLE,
    CONNECTING,
    READY,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR
}

enum class MessageRole {
    USER,
    ASSISTANT,
    SYSTEM
}

data class AiChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val imageBytes: ByteArray? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

sealed interface AiClientEvent {
    data class StateChanged(val state: AiConnectionState, val detail: String? = null) : AiClientEvent
    data class UserTranscript(val text: String) : AiClientEvent
    data class AssistantTranscriptDelta(val delta: String, val isFinal: Boolean = false) : AiClientEvent
    data class AssistantAudioPcm(val pcmBytes: ByteArray, val sampleRate: Int) : AiClientEvent
    data class AssistantTextFallbackSpeak(val text: String) : AiClientEvent
    data object TurnCompleted : AiClientEvent
    data class Error(val message: String) : AiClientEvent
}

interface AiVoiceVisionClient {
    fun isConnected(): Boolean = true
    suspend fun connect(settings: AppSettings)
    suspend fun startAudioTurn() {}
    suspend fun sendPcmAudio(pcm16Bytes: ByteArray, sampleRate: Int)
    suspend fun commitAudioTurn(pendingImageBytes: ByteArray? = null)
    suspend fun sendImageWithPrompt(jpegBytes: ByteArray, prompt: String)
    suspend fun sendTextPrompt(text: String, imageBytes: ByteArray? = null)
    suspend fun sendAudioFileWithPrompt(audioBytes: ByteArray, fileName: String, prompt: String) {
        sendTextPrompt(prompt)
    }
    suspend fun sendVideoFileWithPrompt(
        videoBytes: ByteArray,
        fileName: String,
        frames: List<ByteArray>,
        durationMs: Long,
        prompt: String,
        audioWavBytes: ByteArray = ByteArray(0)
    ) {
        val firstFrame = frames.firstOrNull()
        if (firstFrame != null) {
            sendImageWithPrompt(firstFrame, prompt)
        } else {
            sendTextPrompt(prompt)
        }
    }
    suspend fun disconnect()
}
