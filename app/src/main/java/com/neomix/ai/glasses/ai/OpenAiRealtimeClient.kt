package com.neomix.ai.glasses.ai

import android.util.Base64
import com.neomix.ai.glasses.audio.WavAudioUtils
import com.neomix.ai.glasses.data.AppSettings
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Bidirectional WebSocket client for OpenAI Realtime API (audio + vision).
 * Resamples 16 kHz glasses PCM to OpenAI Realtime's native 24 kHz PCM16 automatically.
 */
class OpenAiRealtimeClient : AiVoiceVisionClient {

    companion object {
        private const val TAG = "OpenAiRealtimeClient"
        private const val OPENAI_PCM_RATE = 24_000
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _events = MutableSharedFlow<AiClientEvent>(extraBufferCapacity = 512)
    val events: SharedFlow<AiClientEvent> = _events.asSharedFlow()

    private fun emitOrdered(event: AiClientEvent) {
        if (!_events.tryEmit(event)) {
            scope.launch { _events.emit(event) }
        }
    }

    private var webSocket: WebSocket? = null
    private var readyDeferred: CompletableDeferred<Boolean>? = null
    @Volatile
    private var isSocketReady = false
    private var lastSettings: AppSettings? = null

    override fun isConnected(): Boolean = webSocket != null && isSocketReady

    override suspend fun connect(settings: AppSettings) {
        lastSettings = settings
        val apiKey = settings.openAiApiKey.trim()
        if (apiKey.isBlank()) {
            _events.emit(AiClientEvent.Error("OpenAI API key is missing. Add it in AI Settings."))
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, "Missing API key"))
            return
        }

        disconnect()
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.CONNECTING, "Connecting to OpenAI Realtime..."))

        val deferred = CompletableDeferred<Boolean>()
        readyDeferred = deferred

        val model = settings.openAiTextModel.trim().ifBlank {
            settings.openAiModel.trim().ifBlank { "gpt-4o-realtime-preview" }
        }
        val request = Request.Builder()
            .url("wss://api.openai.com/v1/realtime?model=$model")
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("OpenAI-Beta", "realtime=v1")
            .build()

        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val sessionUpdate = JSONObject().apply {
                    put("type", "session.update")
                    put("session", JSONObject().apply {
                        put("modalities", JSONArray().put("audio").put("text"))
                        put("instructions", settings.systemPrompt)
                        put("input_audio_format", "pcm16")
                        put("output_audio_format", "pcm16")
                        put("input_audio_transcription", JSONObject().put("model", "whisper-1"))
                        put("turn_detection", JSONObject().apply {
                            put("type", "server_vad")
                            put("threshold", 0.5)
                            put("silence_duration_ms", 600)
                        })
                    })
                }
                webSocket.send(sessionUpdate.toString())
                isSocketReady = true
                if (!deferred.isCompleted) deferred.complete(true)
                scope.launch {
                    _events.emit(AiClientEvent.StateChanged(AiConnectionState.READY, "OpenAI Realtime ready"))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleEventJson(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val detail = response?.body?.string()?.take(200) ?: t.message ?: "WebSocket error"
                DebugLogger.e(LogCategory.AI, "OpenAI Realtime error: $detail", t)
                isSocketReady = false
                if (this@OpenAiRealtimeClient.webSocket === webSocket) {
                    this@OpenAiRealtimeClient.webSocket = null
                }
                if (!deferred.isCompleted) deferred.complete(false)
                emitOrdered(AiClientEvent.Error("OpenAI Realtime: $detail"))
                emitOrdered(AiClientEvent.StateChanged(AiConnectionState.ERROR, detail))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isSocketReady = false
                if (this@OpenAiRealtimeClient.webSocket === webSocket) {
                    this@OpenAiRealtimeClient.webSocket = null
                }
                if (!deferred.isCompleted) deferred.complete(false)
                emitOrdered(AiClientEvent.StateChanged(AiConnectionState.IDLE))
            }
        })

        val ok = runCatching { withTimeout(12_000) { deferred.await() } }.getOrDefault(false)
        if (!ok) {
            _events.emit(AiClientEvent.Error("Timed out connecting to OpenAI Realtime"))
        }
    }

    private fun handleEventJson(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (json.optString("type")) {
            "conversation.item.input_audio_transcription.completed" -> {
                val transcript = json.optString("transcript").trim()
                if (transcript.isNotEmpty()) {
                    emitOrdered(AiClientEvent.UserTranscript(transcript))
                }
            }
            "response.audio_transcript.delta" -> {
                val delta = json.optString("delta")
                if (delta.isNotEmpty()) {
                    emitOrdered(AiClientEvent.AssistantTranscriptDelta(delta))
                }
            }
            "response.audio.delta" -> {
                val b64 = json.optString("delta")
                if (b64.isNotEmpty()) {
                    val pcm = Base64.decode(b64, Base64.DEFAULT)
                    emitOrdered(AiClientEvent.StateChanged(AiConnectionState.SPEAKING))
                    emitOrdered(AiClientEvent.AssistantAudioPcm(pcm, OPENAI_PCM_RATE))
                }
            }
            "response.done" -> {
                emitOrdered(AiClientEvent.TurnCompleted)
                emitOrdered(AiClientEvent.StateChanged(AiConnectionState.READY))
            }
            "error" -> {
                val errMsg = json.optJSONObject("error")?.optString("message") ?: "OpenAI error"
                emitOrdered(AiClientEvent.Error(errMsg))
            }
        }
    }

    override suspend fun sendPcmAudio(pcm16Bytes: ByteArray, sampleRate: Int) {
        val ws = webSocket ?: return
        val resampled = if (sampleRate == OPENAI_PCM_RATE) {
            pcm16Bytes
        } else {
            WavAudioUtils.resamplePcm16(pcm16Bytes, sampleRate, OPENAI_PCM_RATE)
        }
        val payload = JSONObject().apply {
            put("type", "input_audio_buffer.append")
            put("audio", Base64.encodeToString(resampled, Base64.NO_WRAP))
        }
        ws.send(payload.toString())
    }

    override suspend fun commitAudioTurn(pendingImageBytes: ByteArray?) {
        val ws = webSocket ?: return
        if (pendingImageBytes != null) {
            val b64 = Base64.encodeToString(pendingImageBytes, Base64.NO_WRAP)
            val imgItem = JSONObject().apply {
                put("type", "conversation.item.create")
                put("item", JSONObject().apply {
                    put("type", "message")
                    put("role", "user")
                    put("content", JSONArray().put(JSONObject().apply {
                        put("type", "input_image")
                        put("image_url", "data:image/jpeg;base64,$b64")
                    }))
                })
            }
            ws.send(imgItem.toString())
        }
        ws.send(JSONObject().put("type", "input_audio_buffer.commit").toString())
        ws.send(JSONObject().put("type", "response.create").toString())
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING))
    }

    override suspend fun sendImageWithPrompt(jpegBytes: ByteArray, prompt: String) {
        val ws = ensureConnected() ?: return
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val item = JSONObject().apply {
            put("type", "conversation.item.create")
            put("item", JSONObject().apply {
                put("type", "message")
                put("role", "user")
                put("content", JSONArray().apply {
                    put(JSONObject().apply {
                        put("type", "input_image")
                        put("image_url", "data:image/jpeg;base64,$b64")
                    })
                    put(JSONObject().apply {
                        put("type", "input_text")
                        put("text", prompt)
                    })
                })
            })
        }
        ws.send(item.toString())
        ws.send(JSONObject().put("type", "response.create").toString())
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING))
    }

    override suspend fun sendTextPrompt(text: String, imageBytes: ByteArray?) {
        if (imageBytes != null) {
            sendImageWithPrompt(imageBytes, text)
            return
        }
        val ws = ensureConnected() ?: return
        val item = JSONObject().apply {
            put("type", "conversation.item.create")
            put("item", JSONObject().apply {
                put("type", "message")
                put("role", "user")
                put("content", JSONArray().put(JSONObject().apply {
                    put("type", "input_text")
                    put("text", text)
                }))
            })
        }
        ws.send(item.toString())
        ws.send(JSONObject().put("type", "response.create").toString())
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING))
    }

    override suspend fun sendAudioFileWithPrompt(audioBytes: ByteArray, fileName: String, prompt: String) {
        val apiKey = lastSettings?.openAiApiKey?.trim().orEmpty()
        if (apiKey.isBlank()) {
            _events.emit(AiClientEvent.Error("OpenAI API key is missing. Add it in AI Setup."))
            return
        }
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Transcribing $fileName..."))

        val whisperResult = transcribeAudioWithWhisper(audioBytes, fileName, apiKey)
        val transcript = whisperResult.getOrNull().orEmpty()
        if (whisperResult.isSuccess && transcript.isNotEmpty()) {
            _events.emit(AiClientEvent.UserTranscript("[Voice Note ($fileName)]: $transcript"))
            sendTextPrompt("Voice note ($fileName) transcript:\n$transcript\n\n$prompt", null)
            return
        }

        val decoded = WavAudioUtils.parseWavToMonoPcm16(audioBytes, OPENAI_PCM_RATE)
        val ws = ensureConnected()
        if (decoded != null && ws != null) {
            val chunkSize = 8192
            var offset = 0
            while (offset < decoded.pcm16Mono.size) {
                val end = (offset + chunkSize).coerceAtMost(decoded.pcm16Mono.size)
                sendPcmAudio(decoded.pcm16Mono.copyOfRange(offset, end), decoded.sampleRate)
                offset = end
                delay(5)
            }
            sendTextPrompt(prompt, null)
            commitAudioTurn(null)
        } else {
            val err = whisperResult.exceptionOrNull()?.message ?: "Empty transcription"
            _events.emit(AiClientEvent.Error("Voice note transcription failed: $err"))
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, err))
        }
    }

    private suspend fun transcribeAudioWithWhisper(
        audioBytes: ByteArray,
        fileName: String,
        apiKey: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val mime = WavAudioUtils.inferAudioMimeType(fileName)
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", fileName, audioBytes.toRequestBody(mime.toMediaType()))
                .addFormDataPart("model", lastSettings?.openAiAudioModel?.trim()?.ifBlank { null } ?: "whisper-1")
                .build()
            val req = Request.Builder()
                .url("https://api.openai.com/v1/audio/transcriptions")
                .addHeader("Authorization", "Bearer $apiKey")
                .post(multipart)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: ${bodyStr.take(200)}")
                JSONObject(bodyStr).optString("text").trim()
            }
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
        val apiKey = lastSettings?.openAiApiKey?.trim().orEmpty()
        val audioTranscript = if (audioWavBytes.isNotEmpty() && apiKey.isNotBlank()) {
            transcribeAudioWithWhisper(audioWavBytes, "$fileName.wav", apiKey).getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        if (frames.isEmpty() && audioTranscript == null) {
            _events.emit(AiClientEvent.Error("Could not extract frames or audio from $fileName"))
            return
        }
        if (frames.isEmpty() && audioTranscript != null) {
            sendTextPrompt("Smart-glasses video ($fileName) audio track transcript:\n\"$audioTranscript\"\n\n$prompt", null)
            return
        }
        val ws = ensureConnected() ?: return
        val secLabel = if (durationMs > 0) "${(durationMs / 1000.0).toInt().coerceAtLeast(1)}s" else "unknown length"
        val audioNote = if (audioTranscript != null) "\nAudio track transcript: \"$audioTranscript\"" else ""
        val content = JSONArray().apply {
            frames.forEach { jpeg ->
                val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                put(JSONObject().apply {
                    put("type", "input_image")
                    put("image_url", "data:image/jpeg;base64,$b64")
                })
            }
            put(JSONObject().apply {
                put("type", "input_text")
                put("text", "These ${frames.size} keyframes span a $secLabel smart-glasses video ($fileName).$audioNote\n$prompt")
            })
        }
        val item = JSONObject().apply {
            put("type", "conversation.item.create")
            put("item", JSONObject().apply {
                put("type", "message")
                put("role", "user")
                put("content", content)
            })
        }
        ws.send(item.toString())
        ws.send(JSONObject().put("type", "response.create").toString())
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Analyzing $fileName..."))
    }

    private suspend fun ensureConnected(): WebSocket? {
        if (webSocket != null && isSocketReady) return webSocket
        val settings = lastSettings ?: return null
        connect(settings)
        return webSocket
    }

    override suspend fun disconnect() {
        isSocketReady = false
        runCatching { webSocket?.close(1000, "Session closed") }
        webSocket = null
        readyDeferred = null
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.IDLE))
    }
}
