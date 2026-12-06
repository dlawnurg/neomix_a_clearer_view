package com.neomix.ai.glasses.ai

import android.util.Base64
import com.neomix.ai.glasses.audio.WavAudioUtils
import com.neomix.ai.glasses.data.AppSettings
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Bidirectional WebSocket client for Google Gemini Live API (audio + vision).
 */
class GeminiLiveClient : AiVoiceVisionClient {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Disable aggressive 20s ping timeouts so idle Gemini Live sessions stay stable across network transitions
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(0, TimeUnit.MILLISECONDS)
        .build()

    private val _events = MutableSharedFlow<AiClientEvent>(extraBufferCapacity = 512)
    val events: SharedFlow<AiClientEvent> = _events.asSharedFlow()

    private fun emitOrdered(event: AiClientEvent) {
        if (!_events.tryEmit(event)) {
            scope.launch { _events.emit(event) }
        }
    }

    private var webSocket: WebSocket? = null
    private var setupCompleteDeferred: CompletableDeferred<Boolean>? = null
    @Volatile
    private var isSetupComplete = false
    @Volatile
    private var activityActive = false
    @Volatile
    private var suppressNextTurnText = false
    @Volatile
    private var intentionalDisconnect = false
    private var reconnectJob: Job? = null
    private var consecutiveReconnectFailures = 0
    private var lastSettings: AppSettings? = null
    private var sentAudioChunks = 0

    override fun isConnected(): Boolean = webSocket != null && isSetupComplete

    override suspend fun connect(settings: AppSettings) {
        intentionalDisconnect = false
        reconnectJob?.cancel()
        reconnectJob = null
        connectWithRetry(settings, retriesRemaining = 1)
    }

    private fun scheduleBackgroundReconnect(reason: String) {
        val settings = lastSettings ?: return
        if (intentionalDisconnect || settings.geminiApiKey.isBlank()) return
        if (reconnectJob?.isActive == true) return
        if (consecutiveReconnectFailures >= 3) {
            DebugLogger.w(LogCategory.AI, "Gemini auto-reconnect paused after $consecutiveReconnectFailures failures ($reason)")
            return
        }
        reconnectJob = scope.launch {
            val backoffMs = (consecutiveReconnectFailures + 1) * 1_500L
            DebugLogger.i(LogCategory.AI, "Auto-reconnecting Gemini Live in ${backoffMs}ms ($reason)...")
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.CONNECTING, "Keeping AI session live..."))
            delay(backoffMs)
            if (!intentionalDisconnect && !isConnected()) {
                connectWithRetry(settings, retriesRemaining = 1)
            }
        }
    }

    private suspend fun connectWithRetry(settings: AppSettings, retriesRemaining: Int) {
        lastSettings = settings
        val apiKey = settings.geminiApiKey.trim()
        if (apiKey.isBlank()) {
            DebugLogger.e(LogCategory.AI, "Gemini connect aborted: API key is empty")
            _events.emit(AiClientEvent.Error("Gemini API key is missing. Add it in AI Setup."))
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, "Missing API key"))
            return
        }

        disconnect(markIntentional = false)
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.CONNECTING, "Connecting to Gemini Live..."))

        val deferred = CompletableDeferred<Boolean>()
        setupCompleteDeferred = deferred
        isSetupComplete = false
        activityActive = false
        sentAudioChunks = 0

        // Live WS only accepts Live-capable model names (e.g. *-native-audio-preview, *-live-*);
        // standard flash models are rejected with WS 1008. Keep using the dedicated Live model here.
        val modelName = settings.geminiModel.trim().let {
            if (it.startsWith("models/")) it else "models/$it"
        }
        DebugLogger.i(LogCategory.AI, "Opening Gemini Live WS model=$modelName")

        // Keep the Live WebSocket auth handshake compatible while ensuring the URL is never logged.
        val wsUrl =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        val request = Request.Builder().url(wsUrl).build()

        var failureDetail: String? = null
        var httpFailureCode: Int? = null
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                DebugLogger.i(LogCategory.AI, "Gemini WS onOpen HTTP ${response.code}; sending setup")
                val setupJson = JSONObject().apply {
                    put("setup", JSONObject().apply {
                        put("model", modelName)
                        put("generationConfig", JSONObject().apply {
                            put("responseModalities", JSONArray().put("AUDIO"))
                        })
                        if (settings.systemPrompt.isNotBlank()) {
                            put("systemInstruction", JSONObject().apply {
                                put("parts", JSONArray().put(JSONObject().put("text", settings.systemPrompt)))
                            })
                        }
                        put("realtimeInputConfig", JSONObject().apply {
                            put("automaticActivityDetection", JSONObject().apply {
                                put("disabled", true)
                            })
                        })
                        put("inputAudioTranscription", JSONObject())
                        put("outputAudioTranscription", JSONObject())
                    })
                }
                val sent = webSocket.send(setupJson.toString())
                DebugLogger.i(LogCategory.AI, "Gemini setup frame sent=$sent")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerJson(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerJson(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                DebugLogger.w(LogCategory.AI, "Gemini WS onClosing code=$code reason='$reason'")
                isSetupComplete = false
                activityActive = false
                if (this@GeminiLiveClient.webSocket === webSocket) {
                    this@GeminiLiveClient.webSocket = null
                }
                if (!deferred.isCompleted) deferred.complete(false)
                if (!intentionalDisconnect) {
                    scheduleBackgroundReconnect("ws_closing_$code")
                } else {
                    emitOrdered(AiClientEvent.StateChanged(AiConnectionState.IDLE, "Disconnected ($code: $reason)"))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val detail = response?.body?.string()?.take(250) ?: t.message ?: "WebSocket error"
                val code = response?.code
                val wasReady = isSetupComplete
                DebugLogger.e(LogCategory.AI, "Gemini WS onFailure HTTP=$code wasReady=$wasReady detail=$detail", t)
                isSetupComplete = false
                activityActive = false
                sentAudioChunks = 0
                failureDetail = detail
                httpFailureCode = code
                if (this@GeminiLiveClient.webSocket === webSocket) {
                    this@GeminiLiveClient.webSocket = null
                }
                if (!deferred.isCompleted) deferred.complete(false)
                val isAuthError = code != null && code in 400..499
                if (!intentionalDisconnect && !isAuthError && (wasReady || retriesRemaining == 0)) {
                    consecutiveReconnectFailures++
                    scheduleBackgroundReconnect("ws_failure")
                } else if (wasReady || retriesRemaining == 0 || isAuthError) {
                    emitOrdered(AiClientEvent.Error("Gemini Live: $detail"))
                    emitOrdered(AiClientEvent.StateChanged(AiConnectionState.ERROR, detail))
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                DebugLogger.w(LogCategory.AI, "Gemini WS onClosed code=$code reason='$reason'")
                isSetupComplete = false
                activityActive = false
                if (this@GeminiLiveClient.webSocket === webSocket) {
                    this@GeminiLiveClient.webSocket = null
                }
                if (!deferred.isCompleted) deferred.complete(false)
                if (!intentionalDisconnect) {
                    scheduleBackgroundReconnect("ws_closed_$code")
                } else {
                    emitOrdered(AiClientEvent.StateChanged(AiConnectionState.IDLE, "Disconnected ($code: $reason)"))
                }
            }
        })

        val ready = runCatching { withTimeout(12_000) { deferred.await() } }.getOrDefault(false)
        if (!ready) {
            val isAuthError = httpFailureCode != null && httpFailureCode!! in 400..499
            if (retriesRemaining > 0 && !isAuthError) {
                DebugLogger.w(LogCategory.AI, "Initial Gemini Live connect stalled (${failureDetail ?: "timeout"}); retrying once...")
                delay(1_200)
                connectWithRetry(settings, retriesRemaining - 1)
            } else if (failureDetail == null) {
                DebugLogger.e(LogCategory.AI, "Timed out waiting for Gemini setupComplete")
                _events.emit(AiClientEvent.Error("Timed out waiting for Gemini Live setup"))
                _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, "Timed out"))
            }
        }
    }

    private fun handleServerJson(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrElse {
            DebugLogger.w(LogCategory.AI, "Gemini non-JSON msg: ${raw.take(200)}")
            return
        }

        if (json.has("error")) {
            val err = json.opt("error")?.toString() ?: "Unknown error"
            DebugLogger.e(LogCategory.AI, "Gemini server error JSON: $err")
            if (setupCompleteDeferred?.isCompleted == false) setupCompleteDeferred?.complete(false)
            scope.launch {
                _events.emit(AiClientEvent.Error("Gemini API error: $err"))
                _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, err))
            }
            return
        }

        if (json.has("setupComplete")) {
            isSetupComplete = true
            consecutiveReconnectFailures = 0
            setupCompleteDeferred?.complete(true)
            DebugLogger.i(LogCategory.AI, "Gemini setupComplete received!")
            scope.launch {
                _events.emit(AiClientEvent.StateChanged(AiConnectionState.READY, "Gemini Live ready"))
            }
            return
        }

        if (json.has("goAway")) {
            DebugLogger.w(LogCategory.AI, "Gemini goAway: ${json.opt("goAway")}")
        }

        val serverContent = json.optJSONObject("serverContent")
        if (serverContent == null) {
            DebugLogger.i(LogCategory.AI, "Gemini server msg keys=${json.keys().asSequence().toList()}")
            return
        }

        serverContent.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let { txt ->
            DebugLogger.i(LogCategory.AI, "Gemini inputTranscript: '$txt'")
            emitOrdered(AiClientEvent.UserTranscript(txt))
        }

        serverContent.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let { txt ->
            DebugLogger.i(LogCategory.AI, "Gemini outputTranscript: '$txt'")
            if (!suppressNextTurnText) {
                emitOrdered(AiClientEvent.AssistantTranscriptDelta(txt))
            }
        }

        val modelTurn = serverContent.optJSONObject("modelTurn")
        val parts = modelTurn?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val isThought = part.optBoolean("thought", false)
                val text = part.optString("text")
                if (text.isNotBlank()) {
                    if (isThought) {
                        DebugLogger.i(LogCategory.AI, "Gemini thought (hidden): '${text.take(80)}'")
                    } else {
                        DebugLogger.i(LogCategory.AI, "Gemini text part: '${text.take(120)}'")
                        if (!suppressNextTurnText) {
                            emitOrdered(AiClientEvent.AssistantTranscriptDelta(text))
                        }
                    }
                }
                val inlineData = part.optJSONObject("inlineData")
                if (inlineData != null) {
                    val mime = inlineData.optString("mimeType")
                    val b64 = inlineData.optString("data")
                    if (mime.startsWith("audio/pcm") && b64.isNotEmpty()) {
                        val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24_000
                        val pcm = Base64.decode(b64, Base64.DEFAULT)
                        emitOrdered(AiClientEvent.StateChanged(AiConnectionState.SPEAKING))
                        emitOrdered(AiClientEvent.AssistantAudioPcm(pcm, rate))
                    } else {
                        DebugLogger.i(LogCategory.AI, "Gemini inlineData mime=$mime len=${b64.length}")
                    }
                }
            }
        }

        if (serverContent.optBoolean("interrupted", false)) {
            DebugLogger.i(LogCategory.AI, "Gemini turn interrupted")
        }

        if (serverContent.optBoolean("turnComplete", false)) {
            DebugLogger.i(LogCategory.AI, "Gemini turnComplete")
            suppressNextTurnText = false
            emitOrdered(AiClientEvent.TurnCompleted)
            emitOrdered(AiClientEvent.StateChanged(AiConnectionState.READY))
        }
    }

    override suspend fun startAudioTurn() {
        val ws = ensureReadySocket() ?: return
        if (!activityActive) {
            activityActive = true
            sentAudioChunks = 0
            val startMsg = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    put("activityStart", JSONObject())
                })
            }
            val ok = ws.send(startMsg.toString())
            DebugLogger.i(LogCategory.AI, "Gemini TX activityStart sent=$ok")
        }
    }

    override suspend fun sendPcmAudio(pcm16Bytes: ByteArray, sampleRate: Int) {
        val ws = ensureReadySocket() ?: return
        if (!activityActive) {
            startAudioTurn()
        }
        val b64 = Base64.encodeToString(pcm16Bytes, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("realtimeInput", JSONObject().apply {
                put("mediaChunks", JSONArray().put(JSONObject().apply {
                    put("mimeType", "audio/pcm;rate=$sampleRate")
                    put("data", b64)
                }))
            })
        }
        val ok = ws.send(payload.toString())
        sentAudioChunks++
        if (sentAudioChunks == 1 || sentAudioChunks % 25 == 0 || !ok) {
            DebugLogger.i(LogCategory.AI, "Gemini TX audio chunk#$sentAudioChunks (${pcm16Bytes.size}B @ ${sampleRate}Hz) sent=$ok")
        }
    }

    override suspend fun commitAudioTurn(pendingImageBytes: ByteArray?) {
        val ws = ensureReadySocket() ?: run {
            DebugLogger.e(LogCategory.AI, "commitAudioTurn aborted: Gemini WS not ready")
            activityActive = false
            sentAudioChunks = 0
            emitOrdered(AiClientEvent.StateChanged(AiConnectionState.ERROR, "Gemini session not connected"))
            return
        }
        if (pendingImageBytes != null) {
            val b64 = Base64.encodeToString(pendingImageBytes, Base64.NO_WRAP)
            val chunk = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    put("mediaChunks", JSONArray().put(JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("data", b64)
                    }))
                })
            }
            val imgOk = ws.send(chunk.toString())
            DebugLogger.i(LogCategory.AI, "Gemini TX paired JPEG (${pendingImageBytes.size}B) sent=$imgOk")
        }
        if (activityActive) {
            activityActive = false
            val endTurn = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    put("activityEnd", JSONObject())
                })
            }
            val endOk = ws.send(endTurn.toString())
            DebugLogger.i(LogCategory.AI, "Gemini TX activityEnd after $sentAudioChunks chunks sent=$endOk")
        } else {
            val endTurn = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    put("audioStreamEnd", true)
                })
            }
            val endOk = ws.send(endTurn.toString())
            DebugLogger.i(LogCategory.AI, "Gemini TX audioStreamEnd after $sentAudioChunks chunks sent=$endOk")
        }
        sentAudioChunks = 0
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING))
    }

    override suspend fun sendImageWithPrompt(jpegBytes: ByteArray, prompt: String) {
        val ws = ensureReadySocket() ?: return
        closeOpenAudioTurnIfNeeded(ws)
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val msg = JSONObject().apply {
            put("clientContent", JSONObject().apply {
                put("turns", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", b64)
                        }))
                        put(JSONObject().put("text", prompt))
                    })
                }))
                put("turnComplete", true)
            })
        }
        val ok = ws.send(msg.toString())
        DebugLogger.i(LogCategory.AI, "Gemini TX image+prompt (${jpegBytes.size}B, '${prompt.take(50)}') sent=$ok")
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING))
    }

    override suspend fun sendTextPrompt(text: String, imageBytes: ByteArray?) {
        val ws = ensureReadySocket() ?: return
        closeOpenAudioTurnIfNeeded(ws)
        val parts = JSONArray().apply {
            if (imageBytes != null) {
                put(JSONObject().put("inlineData", JSONObject().apply {
                    put("mimeType", "image/jpeg")
                    put("data", Base64.encodeToString(imageBytes, Base64.NO_WRAP))
                }))
            }
            put(JSONObject().put("text", text))
        }
        val msg = JSONObject().apply {
            put("clientContent", JSONObject().apply {
                put("turns", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", parts)
                }))
                put("turnComplete", true)
            })
        }
        val ok = ws.send(msg.toString())
        DebugLogger.i(LogCategory.AI, "Gemini TX textPrompt ('${text.take(60)}', hasImg=${imageBytes != null}) sent=$ok")
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING))
    }

    override suspend fun sendAudioFileWithPrompt(audioBytes: ByteArray, fileName: String, prompt: String) {
        val settings = lastSettings
        val apiKey = settings?.geminiApiKey?.trim().orEmpty()
        if (apiKey.isBlank()) {
            _events.emit(AiClientEvent.Error("Gemini API key is missing. Add it in AI Setup."))
            return
        }

        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Transcribing $fileName..."))
        val mimeType = WavAudioUtils.inferAudioMimeType(fileName)
        val restModel = preferredGeminiRestModel(settings, com.neomix.ai.glasses.ai.AiModelCategory.AUDIO)
        val parts = JSONArray().apply {
            put(JSONObject().put("inlineData", JSONObject().apply {
                put("mimeType", mimeType)
                put("data", Base64.encodeToString(audioBytes, Base64.NO_WRAP))
            }))
            put(JSONObject().put("text", prompt))
        }
        val ok = runGenerateContentMultimodal(
            restModel = restModel,
            apiKey = apiKey,
            settings = settings,
            partsJson = parts,
            logLabel = "audio note ($fileName)"
        )
        if (ok) return

        // Fallback: decode uncompressed WAV PCM16 and stream directly into Live WS
        val decoded = WavAudioUtils.parseWavToMonoPcm16(audioBytes, targetSampleRate = 16_000)
        if (decoded == null) {
            val msg = "Audio note analysis failed; non-PCM file could not fall back to Live PCM."
            _events.emit(AiClientEvent.Error(msg))
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, msg))
            return
        }

        startAudioTurn()
        val chunkSize = 4096
        var offset = 0
        while (offset < decoded.pcm16Mono.size) {
            val end = (offset + chunkSize).coerceAtMost(decoded.pcm16Mono.size)
            sendPcmAudio(decoded.pcm16Mono.copyOfRange(offset, end), decoded.sampleRate)
            offset = end
            delay(8)
        }
        commitAudioTurn(null)
    }

    override suspend fun sendVideoFileWithPrompt(
        videoBytes: ByteArray,
        fileName: String,
        frames: List<ByteArray>,
        durationMs: Long,
        prompt: String,
        audioWavBytes: ByteArray
    ) {
        val settings = lastSettings
        val apiKey = settings?.geminiApiKey?.trim().orEmpty()
        if (apiKey.isBlank()) {
            _events.emit(AiClientEvent.Error("Gemini API key is missing. Add it in AI Setup."))
            return
        }

        _events.emit(AiClientEvent.StateChanged(AiConnectionState.THINKING, "Analyzing video & audio $fileName..."))
        val restModel = preferredGeminiRestModel(settings, com.neomix.ai.glasses.ai.AiModelCategory.VIDEO)
        val mimeType = when (fileName.substringAfterLast('.', "").lowercase()) {
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            else -> "video/mp4"
        }
        val inlineAudioPart = audioWavBytes
            .takeIf { it.isNotEmpty() && it.size <= 6 * 1024 * 1024 }
            ?.let { wav ->
                JSONObject().put("inlineData", JSONObject().apply {
                    put("mimeType", "audio/wav")
                    put("data", Base64.encodeToString(wav, Base64.NO_WRAP))
                })
            }

        // 1. Native MP4 inline upload + extracted WAV audio when total binary payload <= 9 MB
        val inlineTotalBytes = videoBytes.size + (if (inlineAudioPart != null) audioWavBytes.size else 0)
        if (videoBytes.isNotEmpty() && videoBytes.size <= 8 * 1024 * 1024 && inlineTotalBytes <= 9 * 1024 * 1024) {
            val nativeParts = JSONArray().apply {
                put(JSONObject().put("inlineData", JSONObject().apply {
                    put("mimeType", mimeType)
                    put("data", Base64.encodeToString(videoBytes, Base64.NO_WRAP))
                }))
                if (inlineAudioPart != null) put(inlineAudioPart)
                put(JSONObject().put("text", prompt))
            }
            if (runGenerateContentMultimodal(restModel, apiKey, settings, nativeParts, "video+audio ($fileName)")) {
                return
            }
        }

        // 2. Files API upload for larger videos (8..50 MB) + extracted WAV audio track.
        // Always delete the remote file after inference so private captures do not persist server-side.
        if (videoBytes.isNotEmpty() && videoBytes.size <= 50 * 1024 * 1024) {
            val uploaded = uploadMediaToGeminiFilesApi(videoBytes, mimeType, fileName, apiKey)
            if (uploaded != null) {
                try {
                    val uploadedParts = JSONArray().apply {
                        put(JSONObject().put("fileData", JSONObject().apply {
                            put("mimeType", mimeType)
                            put("fileUri", uploaded.first)
                        }))
                        if (inlineAudioPart != null) put(inlineAudioPart)
                        put(JSONObject().put("text", prompt))
                    }
                    if (runGenerateContentMultimodal(restModel, apiKey, settings, uploadedParts, "video File API ($fileName)")) {
                        return
                    }
                } finally {
                    deleteGeminiUploadedFile(uploaded.second, apiKey)
                }
            }
        }

        // 3. Fallback: analyze extracted keyframes together with the extracted audio track via Gemini REST
        if (frames.isNotEmpty() || inlineAudioPart != null) {
            val secLabel = if (durationMs > 0) "${(durationMs / 1000.0).toInt().coerceAtLeast(1)}s" else "unknown length"
            val frameParts = JSONArray().apply {
                frames.forEach { jpeg ->
                    put(JSONObject().put("inlineData", JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                    }))
                }
                if (inlineAudioPart != null) put(inlineAudioPart)
                put(
                    JSONObject().put(
                        "text",
                        "These ${frames.size} keyframes and extracted audio track come from a $secLabel smart-glasses video ($fileName). $prompt"
                    )
                )
            }
            if (runGenerateContentMultimodal(restModel, apiKey, settings, frameParts, "video keyframes+audio ($fileName)")) {
                return
            }
            if (frames.isNotEmpty()) {
                sendImageWithPrompt(frames[frames.size / 2], prompt)
                return
            }
        }

        val err = "Could not analyze video $fileName (no upload path or keyframes/audio succeeded)"
        _events.emit(AiClientEvent.Error(err))
        _events.emit(AiClientEvent.StateChanged(AiConnectionState.ERROR, err))
    }

    private fun preferredGeminiRestModel(settings: AppSettings?, category: com.neomix.ai.glasses.ai.AiModelCategory? = null): String {
        val perCategory = when (category) {
            com.neomix.ai.glasses.ai.AiModelCategory.AUDIO -> settings?.geminiAudioModel?.trim()
            com.neomix.ai.glasses.ai.AiModelCategory.VIDEO -> settings?.geminiVideoModel?.trim()
            com.neomix.ai.glasses.ai.AiModelCategory.IMAGE -> settings?.geminiVisionModel?.trim()
            else -> null
        }
        val m = perCategory?.takeIf { it.isNotBlank() }
            ?: settings?.geminiModel?.trim().orEmpty()
        return if (m.isBlank() || m.contains("native-audio", ignoreCase = true) || m.contains("live", ignoreCase = true)) {
            "gemini-2.5-flash"
        } else {
            m.removePrefix("models/")
        }
    }

    private suspend fun runGenerateContentMultimodal(
        restModel: String,
        apiKey: String,
        settings: AppSettings?,
        partsJson: JSONArray,
        logLabel: String
    ): Boolean {
        val restResult = withContext(Dispatchers.IO) {
            runCatching {
                val bodyJson = JSONObject().apply {
                    if (!settings?.systemPrompt.isNullOrBlank()) {
                        put("systemInstruction", JSONObject().apply {
                            put("parts", JSONArray().put(JSONObject().put("text", settings?.systemPrompt)))
                        })
                    }
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("parts", partsJson)
                    }))
                }
                val restClient = httpClient.newBuilder()
                    .readTimeout(90, TimeUnit.SECONDS)
                    .writeTimeout(60, TimeUnit.SECONDS)
                    .build()
                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$restModel:generateContent")
                    .addHeader("x-goog-api-key", apiKey)
                    .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                restClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("HTTP ${resp.code}: ${raw.take(220)}")
                    val candidates = JSONObject(raw).optJSONArray("candidates")
                    val parts = candidates?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                    buildString {
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                                if (t.isNotBlank()) append(t)
                            }
                        }
                    }.trim()
                }
            }
        }
        val text = restResult.getOrNull().orEmpty()
        return if (restResult.isSuccess && text.isNotEmpty()) {
            DebugLogger.i(LogCategory.AI, "Gemini $logLabel REST success (${text.length} chars)")
            _events.emit(AiClientEvent.AssistantTranscriptDelta(text, isFinal = true))
            _events.emit(AiClientEvent.TurnCompleted)
            speakViaLiveWsOrTtsFallback(text, settings)
            true
        } else {
            DebugLogger.w(LogCategory.AI, "Gemini $logLabel REST failed: ${restResult.exceptionOrNull()?.message}")
            false
        }
    }

    /**
     * Speaks a completed REST analysis using Gemini Live's native multilingual voice so audio
     * notes and videos sound identical to live photos, falling back to locale-matched TTS only
     * if the Live WebSocket cannot connect.
     */
    private suspend fun speakViaLiveWsOrTtsFallback(text: String, settings: AppSettings?) {
        val ws = ensureReadySocket()
        if (ws != null) {
            closeOpenAudioTurnIfNeeded(ws)
            suppressNextTurnText = true
            val speakPrompt = "Read aloud this response naturally and fluently verbatim in its exact language without adding commentary:\n\n$text"
            val msg = JSONObject().apply {
                put("clientContent", JSONObject().apply {
                    put("turns", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", speakPrompt)))
                    }))
                    put("turnComplete", true)
                })
            }
            val sent = ws.send(msg.toString())
            if (sent) {
                DebugLogger.i(LogCategory.AI, "Spoken via Gemini Live native audio (${text.length} chars)")
                _events.emit(AiClientEvent.StateChanged(AiConnectionState.SPEAKING))
                return
            }
            suppressNextTurnText = false
        }
        if (settings?.useDeviceTtsFallback != false) {
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.SPEAKING))
            _events.emit(AiClientEvent.AssistantTextFallbackSpeak(text))
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.READY))
        }
    }

    /**
     * Uploads larger MP4 clips to the Gemini Files API, waits until ACTIVE, and returns `(fileUri, remoteName)`.
     */
    private suspend fun uploadMediaToGeminiFilesApi(
        bytes: ByteArray,
        mimeType: String,
        displayName: String,
        apiKey: String
    ): Pair<String, String>? = withContext(Dispatchers.IO) {
        var uploadedRemoteName: String? = null
        runCatching {
            val uploadClient = httpClient.newBuilder()
                .readTimeout(90, TimeUnit.SECONDS)
                .writeTimeout(90, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/upload/v1beta/files?uploadType=media")
                .addHeader("x-goog-api-key", apiKey)
                .addHeader("X-Goog-Upload-Protocol", "raw")
                .addHeader("Content-Type", mimeType)
                .post(bytes.toRequestBody(mimeType.toMediaType()))
                .build()
            val (fileUri, remoteName) = uploadClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Files upload HTTP ${resp.code}: ${raw.take(180)}")
                val fileObj = JSONObject(raw).getJSONObject("file")
                fileObj.getString("uri") to fileObj.getString("name")
            }
            uploadedRemoteName = remoteName
            var ready = false
            for (attempt in 0 until 15) {
                val pollReq = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/$remoteName")
                    .addHeader("x-goog-api-key", apiKey)
                    .get()
                    .build()
                val state = uploadClient.newCall(pollReq).execute().use { r ->
                    JSONObject(r.body?.string().orEmpty()).optString("state")
                }
                if (state == "ACTIVE") {
                    ready = true
                    break
                }
                if (state == "FAILED") error("Gemini file processing failed")
                delay(1_200)
            }
            if (!ready) error("Timed out waiting for Gemini file processing")
            DebugLogger.i(LogCategory.AI, "Uploaded $displayName (${bytes.size / 1024} KB) to Gemini Files API")
            fileUri to remoteName
        }.onFailure { err ->
            uploadedRemoteName?.let { deleteGeminiUploadedFile(it, apiKey) }
            DebugLogger.w(LogCategory.AI, "Gemini Files upload fallback triggered: ${err.message}")
        }.getOrNull()
    }

    /** Deletes a temporary Gemini Files API object so private media is not retained after analysis. */
    private suspend fun deleteGeminiUploadedFile(remoteName: String, apiKey: String) = withContext(Dispatchers.IO) {
        if (remoteName.isBlank()) return@withContext
        runCatching {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/$remoteName")
                .addHeader("x-goog-api-key", apiKey)
                .delete()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                DebugLogger.i(LogCategory.AI, "Deleted temporary Gemini file $remoteName (HTTP ${resp.code})")
            }
        }.onFailure { err ->
            DebugLogger.w(LogCategory.AI, "Failed to delete temporary Gemini file $remoteName: ${err.message}")
        }
    }

    private fun closeOpenAudioTurnIfNeeded(ws: WebSocket) {
        if (!activityActive) return
        activityActive = false
        val endTurn = JSONObject().apply {
            put("realtimeInput", JSONObject().apply {
                put("activityEnd", JSONObject())
            })
        }
        val ok = ws.send(endTurn.toString())
        DebugLogger.i(LogCategory.AI, "Closed dangling activityStart before clientContent (sent=$ok)")
        sentAudioChunks = 0
    }

    private suspend fun ensureReadySocket(): WebSocket? {
        val inFlightSetup = setupCompleteDeferred?.takeIf { !it.isCompleted }
        if (webSocket == null || (!isSetupComplete && inFlightSetup == null)) {
            val settings = lastSettings ?: return null
            connect(settings)
        }
        if (!isSetupComplete) {
            val deferred = setupCompleteDeferred
            if (deferred != null && !deferred.isCompleted) {
                runCatching { withTimeout(10_000) { deferred.await() } }
            }
        }
        return if (isSetupComplete) webSocket else null
    }

    override suspend fun disconnect() {
        disconnect(markIntentional = true)
    }

    private suspend fun disconnect(markIntentional: Boolean) {
        if (markIntentional) {
            intentionalDisconnect = true
            reconnectJob?.cancel()
            reconnectJob = null
        }
        isSetupComplete = false
        activityActive = false
        runCatching { webSocket?.close(1000, "Session closed") }
        webSocket = null
        setupCompleteDeferred = null
        if (markIntentional) {
            _events.emit(AiClientEvent.StateChanged(AiConnectionState.IDLE))
        }
    }
}
