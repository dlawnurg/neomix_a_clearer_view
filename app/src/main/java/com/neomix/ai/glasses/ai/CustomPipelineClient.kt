package com.neomix.ai.glasses.ai

import android.util.Base64
import com.neomix.ai.glasses.audio.WavAudioUtils
import com.neomix.ai.glasses.data.AppSettings
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * Modular OpenAI-compatible pipeline:
 *   1) Audio (PCM -> WAV) -> /audio/transcriptions (STT)
 *   2) User text + optional glasses JPEG -> /chat/completions (Vision LLM)
 *   3) Reply text -> /audio/speech (PCM TTS) or Android TextToSpeech fallback
 */
class CustomPipelineClient : AiVoiceVisionClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val _events = MutableSharedFlow<AiClientEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<AiClientEvent> = _events.asSharedFlow()

    private var currentSettings: AppSettings = AppSettings()
    private val audioBuffer = ByteArrayOutputStream()
    private var bufferedSampleRate = 16_000

    override suspend fun connect(settings: AppSettings) {
        currentSettings = settings
        audioBuffer.reset()
        val trimmedUrl = settings.customBaseUrl.trim()
        if (trimmedUrl.startsWith("http://", ignoreCase = true) && !isLocalOrPrivateHttpHost(trimmedUrl)) {
            DebugLogger.w(
                LogCategory.AI,
                "Custom base URL uses plaintext http:// for a non-LAN host; prefer https:// to protect credentials."
            )
        }
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.READY, "Custom pipeline ready"))
    }

    private fun isLocalOrPrivateHttpHost(rawUrl: String): Boolean {
        val host = rawUrl.removePrefix("http://").removePrefix("HTTP://")
            .substringBefore('/').substringBefore(':').lowercase()
        return host == "localhost" ||
            host == "127.0.0.1" ||
            host.startsWith("192.168.") ||
            host.startsWith("10.") ||
            Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(host)
    }

    override suspend fun sendPcmAudio(pcm16Bytes: ByteArray, sampleRate: Int) {
        synchronized(audioBuffer) {
            bufferedSampleRate = sampleRate
            audioBuffer.write(pcm16Bytes)
        }
    }

    override suspend fun commitAudioTurn(pendingImageBytes: ByteArray?) {
        val pcmBytes = synchronized(audioBuffer) {
            audioBuffer.toByteArray().also { audioBuffer.reset() }
        }
        if (pcmBytes.isEmpty()) {
            if (pendingImageBytes != null) {
                sendImageWithPrompt(pendingImageBytes, "Describe what you see in this photo from my glasses.")
            }
            return
        }

        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Transcribing audio..."))
        val transcriptResult = transcribeWav(pcmToWav(pcmBytes, bufferedSampleRate))
        transcriptResult.onSuccess { text ->
            val clean = text.trim()
            if (clean.isEmpty()) {
                _events.emit(AiClientEvent.Error("No speech detected in audio"))
                _events.emit(AiClientEvent.StateChanged(AiConnectionState.READY))
            } else {
                _events.emit(AiClientEvent.UserTranscript(clean))
                runVisionChatAndSpeak(clean, listOfNotNull(pendingImageBytes))
            }
        }.onFailure { err ->
            _events.emit(AiClientEvent.Error("STT failed: ${err.message}"))
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, err.message))
        }
    }

    override suspend fun sendImageWithPrompt(jpegBytes: ByteArray, prompt: String) {
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Analyzing glasses photo..."))
        runVisionChatAndSpeak(prompt, listOf(jpegBytes))
    }

    override suspend fun sendTextPrompt(text: String, imageBytes: ByteArray?) {
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Thinking..."))
        runVisionChatAndSpeak(text, listOfNotNull(imageBytes))
    }

    override suspend fun sendAudioFileWithPrompt(audioBytes: ByteArray, fileName: String, prompt: String) {
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Transcribing $fileName..."))
        val mimeType = WavAudioUtils.inferAudioMimeType(fileName)
        val transcriptResult = transcribeAudioBytes(audioBytes, fileName, mimeType)
        transcriptResult.onSuccess { text ->
            val clean = text.trim()
            if (clean.isEmpty()) {
                _events.emit(AiClientEvent.Error("No speech detected in $fileName"))
                _events.emit(AiClientEvent.StateChanged(AiConnectionState.READY))
            } else {
                _events.emit(AiClientEvent.UserTranscript("[Voice Note ($fileName)]: $clean"))
                runVisionChatAndSpeak("Voice note ($fileName) transcript:\n$clean\n\n$prompt", emptyList())
            }
        }.onFailure { err ->
            _events.emit(AiClientEvent.Error("Audio transcription failed: ${err.message}"))
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, err.message))
        }
    }

    override suspend fun sendVideoFileWithPrompt(
        videoBytes: ByteArray,
        fileName: String,
        frames: List<ByteArray>,
        durationMs: Long,
        prompt: String,
        audioWavBytes: ByteArray
    ) {
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Analyzing $fileName..."))
        val audioTranscript = if (audioWavBytes.isNotEmpty()) {
            transcribeAudioBytes(audioWavBytes, "$fileName.wav", "audio/wav").getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (frames.isEmpty() && audioTranscript == null) {
            _events.emit(AiClientEvent.Error("Could not extract frames or audio from $fileName"))
            return
        }
        val secLabel = if (durationMs > 0) "${(durationMs / 1000.0).toInt().coerceAtLeast(1)}s" else "unknown length"
        val audioNote = if (audioTranscript != null) "\nAudio track transcript: \"$audioTranscript\"" else ""
        runVisionChatAndSpeak(
            "These ${frames.size} keyframes span a $secLabel smart-glasses video ($fileName).$audioNote\n$prompt",
            frames
        )
    }

    override suspend fun disconnect() {
        synchronized(audioBuffer) { audioBuffer.reset() }
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.IDLE))
    }

    private suspend fun transcribeWav(wavBytes: ByteArray): Result<String> =
        transcribeAudioBytes(wavBytes, "glasses_voice.wav", "audio/wav")

    private suspend fun transcribeAudioBytes(
        audioBytes: ByteArray,
        fileName: String,
        mimeType: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val baseUrl = currentSettings.customBaseUrl.trimEnd('/')
        val apiKey = currentSettings.customApiKey.trim()
        if (baseUrl.isBlank()) return@withContext Result.failure(IllegalStateException("Custom Base URL is empty"))

        runCatching {
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    fileName,
                    audioBytes.toRequestBody(mimeType.toMediaType())
                )
                .addFormDataPart("model", currentSettings.customSttModel.ifBlank { "whisper-1" })
                .build()

            val reqBuilder = Request.Builder()
                .url("$baseUrl/audio/transcriptions")
                .post(multipart)
            if (apiKey.isNotEmpty()) {
                reqBuilder.addHeader("Authorization", "Bearer $apiKey")
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: ${bodyStr.take(200)}")
                JSONObject(bodyStr).optString("text")
            }
        }
    }

    private suspend fun runVisionChatAndSpeak(prompt: String, images: List<ByteArray>) = withContext(Dispatchers.IO) {
        val baseUrl = currentSettings.customBaseUrl.trimEnd('/')
        val apiKey = currentSettings.customApiKey.trim()
        if (baseUrl.isBlank()) {
            _events.emit(AiClientEvent.Error("Custom Base URL is missing"))
            return@withContext
        }

        val chatResult = runCatching {
            val userContent = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", prompt))
                images.forEach { jpegBytes ->
                    val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                    put(JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                    })
                }
            }

            val messages = JSONArray().apply {
                if (currentSettings.systemPrompt.isNotBlank()) {
                    put(JSONObject().put("role", "system").put("content", currentSettings.systemPrompt))
                }
                put(JSONObject().put("role", "user").put("content", userContent))
            }

            val bodyJson = JSONObject().apply {
                put("model", currentSettings.customChatModel.trim().ifBlank {
                    currentSettings.customVisionModel.trim().ifBlank { "gpt-4o-mini" }
                })
                put("messages", messages)
                put("max_tokens", 500)
            }

            val reqBuilder = Request.Builder()
                .url("$baseUrl/chat/completions")
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            if (apiKey.isNotEmpty()) {
                reqBuilder.addHeader("Authorization", "Bearer $apiKey")
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                val respStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: ${respStr.take(220)}")
                val root = JSONObject(respStr)
                root.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                    .trim()
            }
        }

        chatResult.onSuccess { reply ->
            _events.emit(AiClientEvent.AssistantTranscriptDelta(reply, isFinal = true))
            val ttsOk = synthesizeSpeechPcm(reply)
            if (!ttsOk && currentSettings.useDeviceTtsFallback) {
                _events.emit(AiClientEvent.StateChanged(AiConnectionState.SPEAKING))
                _events.emit(AiClientEvent.AssistantTextFallbackSpeak(reply))
            }
            _events.emit(AiClientEvent.TurnCompleted)
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.READY))
        }.onFailure { err ->
            _events.emit(AiClientEvent.Error("Chat failed: ${err.message}"))
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, err.message))
        }
    }

    private suspend fun synthesizeSpeechPcm(text: String): Boolean = withContext(Dispatchers.IO) {
        val baseUrl = currentSettings.customBaseUrl.trimEnd('/')
        val apiKey = currentSettings.customApiKey.trim()
        val ttsModel = currentSettings.customTtsModel.trim()
        if (ttsModel.isBlank()) return@withContext false

        runCatching {
            val payload = JSONObject().apply {
                put("model", ttsModel)
                put("input", text)
                put("voice", currentSettings.customTtsVoice.ifBlank { "alloy" })
                put("response_format", "pcm")
            }
            val reqBuilder = Request.Builder()
                .url("$baseUrl/audio/speech")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
            if (apiKey.isNotEmpty()) {
                reqBuilder.addHeader("Authorization", "Bearer $apiKey")
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) error("TTS HTTP ${resp.code}")
                val pcm = resp.body?.bytes() ?: ByteArray(0)
                if (pcm.isEmpty()) error("Empty TTS audio")
                _events.emit(AiClientEvent.StateChanged(AiConnectionState.SPEAKING))
                _events.emit(AiClientEvent.AssistantAudioPcm(pcm, 24_000))
                true
            }
        }.getOrDefault(false)
    }

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(totalDataLen)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // block align
            putShort(16) // bits per sample
            put("data".toByteArray())
            putInt(pcm.size)
        }.array()
        return header + pcm
    }
}
