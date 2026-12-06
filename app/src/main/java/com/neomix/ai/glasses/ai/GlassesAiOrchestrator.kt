package com.neomix.ai.glasses.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.neomix.ai.glasses.audio.BluetoothAudioRouter
import com.neomix.ai.glasses.audio.OpusAudioDecoder
import com.neomix.ai.glasses.data.AiProviderType
import com.neomix.ai.glasses.data.AppSettings
import com.neomix.ai.glasses.hardware.BleConnectionState
import com.neomix.ai.glasses.hardware.S1BleEvent
import com.neomix.ai.glasses.hardware.S1BleManager
import com.neomix.ai.glasses.hardware.S1BleProtocol
import com.neomix.ai.glasses.hardware.S1WifiMediaClient
import com.neomix.ai.glasses.hardware.VideoFrameExtractor
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Coordinates the S1 Glasses BLE voice & photo streams with the active AI provider
 * and routes spoken AI responses back to the glasses Bluetooth speakers.
 */
class GlassesAiOrchestrator(
    private val bleManager: S1BleManager,
    private val wifiClient: S1WifiMediaClient,
    private val audioRouter: BluetoothAudioRouter
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opusDecoder = OpusAudioDecoder()
    private val aiConnectMutex = Mutex()
    private val audioBufferMutex = Mutex()

    private val geminiClient = GeminiLiveClient()
    private val openAiClient = OpenAiRealtimeClient()
    private val customClient = CustomPipelineClient()

    private val _aiState = MutableStateFlow(AiConnectionState.IDLE)
    val aiState: StateFlow<AiConnectionState> = _aiState.asStateFlow()

    private val _statusDetail = MutableStateFlow<String?>(null)
    val statusDetail: StateFlow<String?> = _statusDetail.asStateFlow()

    private val _messages = MutableStateFlow<List<AiChatMessage>>(emptyList())
    val messages: StateFlow<List<AiChatMessage>> = _messages.asStateFlow()

    private val _isPhoneMicListening = MutableStateFlow(false)
    val isPhoneMicListening: StateFlow<Boolean> = _isPhoneMicListening.asStateFlow()

    private var currentSettings: AppSettings = AppSettings()
    private var pendingPhotoBytes: ByteArray? = null
    private var pendingPhotoJob: Job? = null
    private var scoFallbackJob: Job? = null
    private var lastKnownThumbCount: Int? = null
    private var lastBleJpegAtMs: Long = 0L
    private var lastAutoHandledMediaName: String? = null
    private var isGlassesVoiceStreaming = false
    private var bleOpusFrameCount = 0
    private var bleDecodedPcmBytes = 0L
    private var maxPcmPeak = 0
    private var pcmSumSquares = 0.0
    private var pcmSampleCount = 0L
    private var usedScoMicFallback = false
    private var isVoiceTurnConnecting = false
    private val bufferedPreConnectPcm = ArrayList<ByteArray>()
    private val userTextBuffer = StringBuilder()
    private var activeUserMessageId: String? = null
    private val assistantTextBuffer = StringBuilder()
    private var activeAssistantMessageId: String? = null

    init {
        observeAiClientEvents()
        observeGlassesEvents()
    }

    fun updateSettings(settings: AppSettings) {
        val providerChanged = currentSettings.aiProvider != settings.aiProvider
        val noteModeChanged = currentSettings.continuousVoiceSession != settings.continuousVoiceSession
        val languageChanged = currentSettings.responseLanguage != settings.responseLanguage
        val systemPromptChanged = currentSettings.systemPrompt != settings.systemPrompt
        val keyNewlySet = hasActiveKey(settings) && !hasActiveKey(currentSettings)
        currentSettings = settings
        audioRouter.setPreference(settings.audioOutputPreference)
        audioRouter.setSpeechLanguage(settings.responseLanguage)
        audioRouter.setMediaButtonCallback(settings.tripleTapStartsMemo) {
            if (bleManager.status.value.connectionState == BleConnectionState.CONNECTED) {
                val started = bleManager.toggleAudioRecord()
                val label = if (started) "Voice memo started" else "Voice memo stopped"
                DebugLogger.i(LogCategory.BLE, "Triple-tap / AVRCP -> $label")
                _statusDetail.value = "$label (glasses WAV)"
            } else {
                DebugLogger.w(LogCategory.BLE, "Triple-tap voice memo ignored: glasses BLE not connected")
            }
        }
        if (providerChanged || ((noteModeChanged || languageChanged || systemPromptChanged) && _aiState.value != AiConnectionState.IDLE)) {
            scope.launch {
                reconnectAi()
            }
        } else if (keyNewlySet && _aiState.value == AiConnectionState.IDLE) {
            scope.launch {
                delay(600)
                ensureAiConnected()
            }
        }
    }

    /** Updates live settings and reconnects the active AI provider without DataStore race conditions. */
    suspend fun applySettingsAndReconnect(settings: AppSettings) {
        updateSettings(settings)
        if (hasActiveKey(settings)) {
            reconnectAi()
        }
    }

    private fun languageDirective(s: AppSettings = currentSettings): String {
        val lang = s.responseLanguage.trim()
        return if (lang.isBlank() || lang.startsWith("Auto", ignoreCase = true)) {
            "Respond in the same language the user uses."
        } else {
            "Always respond and speak feedback in $lang."
        }
    }

    private fun customStyleOrNull(s: AppSettings = currentSettings): String? {
        val trimmed = s.systemPrompt.trim()
        val defaultPrompt = AppSettings().systemPrompt.trim()
        return trimmed.takeIf { it.isNotEmpty() && it != defaultPrompt }
    }

    /**
     * Appends the configured language and custom assistant style instructions to user-turn
     * prompts so both Gemini Live and REST models consistently respect style (e.g. "be funny")
     * even alongside default capture prompts.
     */
    fun decoratePromptWithPreferences(
        base: String,
        includeDefaultStyleHint: Boolean = true,
        s: AppSettings = currentSettings
    ): String {
        val directives = mutableListOf<String>()
        val style = if (includeDefaultStyleHint) customStyleOrNull(s) else null
        if (style != null) {
            directives.add("Follow your configured assistant style strictly: ${style.take(300)}")
        }
        val lang = s.responseLanguage.trim()
        if (lang.isNotBlank() && !lang.startsWith("Auto", ignoreCase = true)) {
            directives.add("Respond in $lang.")
        }
        return if (directives.isEmpty()) base else "$base\n[${directives.joinToString(" ")}]"
    }

    fun buildPhotoFeedbackPrompt(
        base: String = "Analyze this photo from my smart glasses and describe what you see."
    ): String = decoratePromptWithPreferences(base)

    /**
     * Translator mode: extracts ONLY text (signs, menus, labels, screens) from captures and
     * translates it into the app's response language. No scene/background description.
     */
    fun buildTranslatorPhotoPrompt(): String {
        val lang = currentSettings.responseLanguage.trim().takeIf { it.isNotBlank() && !it.startsWith("Auto", ignoreCase = true) } ?: ""
        return decoratePromptWithPreferences(
            "You are a real-time translator. Look at this photo from my smart glasses and extract ONLY the " +
                "visible text (signs, menus, labels, documents, screens). Ignore the scene and background entirely — " +
                "do not describe what is depicted. Detect the source language automatically, then present each " +
                "text block as: original text → translation${if (lang.isNotBlank()) " into $lang" else ""}. " +
                "If there is no readable text, reply with exactly: No text found."
        )
    }

    /** Translator mode for audio/video: transcribe spoken content and translate into the response language. */
    fun buildTranslatorMediaPrompt(isVideo: Boolean): String {
        val lang = currentSettings.responseLanguage.trim().takeIf { it.isNotBlank() && !it.startsWith("Auto", ignoreCase = true) } ?: ""
        val kind = if (isVideo) "video (including any visible on-screen text and the audio track)" else "voice recording"
        return decoratePromptWithPreferences(
            "You are a real-time translator. Listen to this $kind from my smart glasses. Detect the spoken language " +
                "automatically, transcribe the speech, and translate ALL of it${if (lang.isNotBlank()) " into $lang" else ""}. " +
                "Output only the translation as flowing text; do not describe the environment, sounds, or scene. " +
                "If there is no speech, reply with exactly: No speech found."
        )
    }

    /**
     * Text Capturer mode: captures EVERY piece of text on the picture verbatim, then adds a short summary.
     */
    fun buildTextCapturePrompt(): String {
        val lang = currentSettings.responseLanguage.trim().takeIf { it.isNotBlank() && !it.startsWith("Auto", ignoreCase = true) } ?: ""
        return decoratePromptWithPreferences(
            "You are a precise text-capture OCR assistant. Read this photo from my smart glasses and transcribe " +
                "ALL visible text verbatim, complete and in reading order (signs, menus, labels, documents, screens, " +
                "handwriting). Keep the original language exactly as written — do not translate. After the full " +
                "transcription add a section '--- Summary ---' with a 2-3 sentence summary of what was captured" +
                (if (lang.isNotBlank()) " written in $lang" else "") + "."
        )
    }

    fun buildAudioNotePrompt(customPrompt: String? = null): String {
        val base = customPrompt?.takeIf { it.isNotBlank() }
            ?: "Transcribe this voice note accurately, then summarize the key points and any action items."
        return decoratePromptWithPreferences(base)
    }

    fun buildVideoAnalysisPrompt(customPrompt: String? = null): String {
        val base = customPrompt?.takeIf { it.isNotBlank() }
            ?: "Analyze both the visuals and the audio track of this video from my smart glasses. Describe what is happening visually (actions, scene, objects, text), listen carefully to the audio (transcribe or summarize any spoken words, dialogue, and key sounds), and combine both visual and audio context in your response."
        return decoratePromptWithPreferences(base)
    }

    private fun effectiveSettings(s: AppSettings): AppSettings {
        val parts = mutableListOf<String>()
        if (s.systemPrompt.isNotBlank()) {
            parts.add("[Assistant Style & Persona — follow strictly in every response]:\n${s.systemPrompt.trim()}")
        }
        parts.add("[Feedback Language]: ${languageDirective(s)}")
        if (s.continuousVoiceSession) {
            parts.add(
                "[Continuous Note Mode Active]: Act as a hands-free note-taking assistant. " +
                    "Capture and organize what the user says or shows into clean, concise bulleted notes, " +
                    "keeping key names, numbers, and action items accurate. Acknowledge briefly in one short sentence " +
                    "so the user can keep dictating continuous thoughts without interruption."
            )
        }
        return s.copy(systemPrompt = parts.joinToString("\n\n"))
    }

    private fun hasActiveKey(s: AppSettings): Boolean = when (s.aiProvider) {
        AiProviderType.GEMINI_LIVE -> s.geminiApiKey.isNotBlank()
        AiProviderType.OPENAI_REALTIME -> s.openAiApiKey.isNotBlank()
        AiProviderType.CUSTOM_PIPELINE -> s.customBaseUrl.isNotBlank()
    }

    private fun activeClient(): AiVoiceVisionClient = when (currentSettings.aiProvider) {
        AiProviderType.GEMINI_LIVE -> geminiClient
        AiProviderType.OPENAI_REALTIME -> openAiClient
        AiProviderType.CUSTOM_PIPELINE -> customClient
    }

    suspend fun ensureAiConnected() {
        aiConnectMutex.withLock {
            val client = activeClient()
            if (!client.isConnected() || _aiState.value == AiConnectionState.IDLE || _aiState.value == AiConnectionState.ERROR) {
                client.connect(effectiveSettings(currentSettings))
            }
        }
    }

    fun ensureAiReadyIfConfigured() {
        if (hasActiveKey(currentSettings) &&
            (_aiState.value == AiConnectionState.IDLE || _aiState.value == AiConnectionState.ERROR)
        ) {
            scope.launch { ensureAiConnected() }
        }
    }

    suspend fun reconnectAi() {
        disconnectAi()
        ensureAiConnected()
    }

    suspend fun disconnectAi() {
        stopPhoneMicSession()
        geminiClient.disconnect()
        openAiClient.disconnect()
        customClient.disconnect()
        _aiState.value = AiConnectionState.IDLE
    }

    fun togglePhoneMicSession() {
        if (_isPhoneMicListening.value) {
            stopPhoneMicSession()
        } else {
            startPhoneMicSession()
        }
    }

    fun startPhoneMicSession() {
        scope.launch {
            audioRouter.stopPlayback()
            ensureAiConnected()
            activeClient().startAudioTurn()
            _isPhoneMicListening.value = true
            _aiState.value = AiConnectionState.LISTENING
            _statusDetail.value = "Listening via microphone..."
            audioRouter.startMicStream(OpusAudioDecoder.SAMPLE_RATE) { pcm ->
                activeClient().sendPcmAudio(pcm, OpusAudioDecoder.SAMPLE_RATE)
            }
        }
    }

    fun stopPhoneMicSession() {
        if (!_isPhoneMicListening.value) return
        _isPhoneMicListening.value = false
        audioRouter.stopMicStream()
        scope.launch {
            val photo = pendingPhotoBytes.also { pendingPhotoBytes = null }
            pendingPhotoJob?.cancel()
            activeClient().commitAudioTurn(photo)
        }
    }

    fun capturePhotoAndAskAi(prompt: String = "What am I looking at?") {
        val resolvedPrompt = when (currentSettings.aiCaptureMode) {
            com.neomix.ai.glasses.data.AiCaptureMode.TRANSLATE -> buildTranslatorPhotoPrompt()
            com.neomix.ai.glasses.data.AiCaptureMode.TEXT_CAPTURE -> buildTextCapturePrompt()
            else -> buildPhotoFeedbackPrompt(prompt)
        }
        scope.launch {
            ensureAiConnected()
            _statusDetail.value = "Requesting photo from glasses..."
            DebugLogger.i(LogCategory.AI, "User tapped Capture & Ask AI")
            bleManager.triggerAiCapture()
            delay(4_000)
            val photo = pendingPhotoBytes
            if (photo != null && !isGlassesVoiceStreaming && !_isPhoneMicListening.value) {
                pendingPhotoBytes = null
                sendPhotoToAi(photo, resolvedPrompt)
            }
        }
    }

    fun sendPhotoToAi(jpegBytes: ByteArray, prompt: String) {
        val resolvedPrompt = when (currentSettings.aiCaptureMode) {
            com.neomix.ai.glasses.data.AiCaptureMode.TRANSLATE -> buildTranslatorPhotoPrompt()
            com.neomix.ai.glasses.data.AiCaptureMode.TEXT_CAPTURE -> buildTextCapturePrompt()
            else -> buildPhotoFeedbackPrompt(prompt)
        }
        scope.launch {
            ensureAiConnected()
            val preparedBytes = shrinkJpegIfLarge(jpegBytes)
            appendMessage(
                AiChatMessage(
                    role = MessageRole.USER,
                    text = resolvedPrompt,
                    imageBytes = preparedBytes
                )
            )
            activeClient().sendImageWithPrompt(preparedBytes, resolvedPrompt)
        }
    }

    fun sendAudioFileToAi(file: File, customPrompt: String? = null) {
        if (!file.exists()) return
        val resolvedPrompt = when {
            customPrompt?.isNotBlank() == true -> buildAudioNotePrompt(customPrompt)
            currentSettings.aiCaptureMode == com.neomix.ai.glasses.data.AiCaptureMode.TRANSLATE ->
                decoratePromptWithPreferences(buildTranslatorMediaPrompt(isVideo = false))
            else -> buildAudioNotePrompt(customPrompt)
        }
        scope.launch {
            ensureAiConnected()
            val bytes = runCatching { file.readBytes() }.getOrElse { err ->
                appendMessage(AiChatMessage(role = MessageRole.SYSTEM, text = "Could not read ${file.name}: ${err.message}"))
                return@launch
            }
            appendMessage(
                AiChatMessage(
                    role = MessageRole.USER,
                    text = "[Voice Note: ${file.name} (${bytes.size / 1024} KB)]\n$resolvedPrompt"
                )
            )
            _statusDetail.value = "Transcribing ${file.name}..."
            activeClient().sendAudioFileWithPrompt(bytes, file.name, resolvedPrompt)
        }
    }

    fun sendVideoFileToAi(file: File, customPrompt: String? = null) {
        if (!file.exists()) return
        val resolvedPrompt = when {
            customPrompt?.isNotBlank() == true -> buildVideoAnalysisPrompt(customPrompt)
            currentSettings.aiCaptureMode == com.neomix.ai.glasses.data.AiCaptureMode.TRANSLATE ->
                decoratePromptWithPreferences(buildTranslatorMediaPrompt(isVideo = true))
            else -> buildVideoAnalysisPrompt(customPrompt)
        }
        scope.launch {
            ensureAiConnected()
            _statusDetail.value = "Preparing video ${file.name}..."
            val extracted = kotlinx.coroutines.withContext(Dispatchers.IO) {
                VideoFrameExtractor.extractKeyframes(file, maxFrames = 8)
            }
            val rawVideoBytes = kotlinx.coroutines.withContext(Dispatchers.IO) {
                if (file.length() <= 50L * 1024L * 1024L) {
                    runCatching { file.readBytes() }.getOrDefault(ByteArray(0))
                } else {
                    ByteArray(0)
                }
            }
            val thumb = extracted.frames.getOrNull(extracted.frames.size / 2)
            val secLabel = if (extracted.durationMs > 0) "${(extracted.durationMs / 1000.0).toInt().coerceAtLeast(1)}s, " else ""
            val audioLabel = if (extracted.audioWavBytes.isNotEmpty()) ", audio ${(extracted.audioWavBytes.size / 1024)} KB" else ""
            appendMessage(
                AiChatMessage(
                    role = MessageRole.USER,
                    text = "[Video: ${file.name} (${secLabel}${file.length() / 1024} KB$audioLabel)]\n$resolvedPrompt",
                    imageBytes = thumb
                )
            )
            _statusDetail.value = "Analyzing video & audio ${file.name}..."
            activeClient().sendVideoFileWithPrompt(
                videoBytes = rawVideoBytes,
                fileName = file.name,
                frames = extracted.frames,
                durationMs = extracted.durationMs,
                prompt = resolvedPrompt,
                audioWavBytes = extracted.audioWavBytes
            )
        }
    }

    private fun shrinkJpegIfLarge(jpegBytes: ByteArray, maxDim: Int = 1280): ByteArray {
        if (jpegBytes.size <= 280_000) return jpegBytes
        return runCatching {
            val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return jpegBytes
            val w = bmp.width
            val h = bmp.height
            val scale = maxOf(w, h).toFloat() / maxDim.toFloat()
            val scaled = if (scale > 1f) {
                Bitmap.createScaledBitmap(bmp, (w / scale).toInt().coerceAtLeast(1), (h / scale).toInt().coerceAtLeast(1), true)
            } else {
                bmp
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            if (scaled !== bmp) bmp.recycle()
            scaled.recycle()
            val result = out.toByteArray()
            DebugLogger.i(LogCategory.AI, "Compressed photo for AI WebSocket: ${jpegBytes.size}B -> ${result.size}B")
            result
        }.getOrDefault(jpegBytes)
    }

    fun sendTextToAi(text: String) {
        if (text.isBlank()) return
        val promptForAi = decoratePromptWithPreferences(text)
        scope.launch {
            ensureAiConnected()
            val photo = pendingPhotoBytes.also { pendingPhotoBytes = null }
            pendingPhotoJob?.cancel()
            appendMessage(
                AiChatMessage(
                    role = MessageRole.USER,
                    text = text,
                    imageBytes = photo
                )
            )
            activeClient().sendTextPrompt(promptForAi, photo)
        }
    }

    fun stopAiAudio() {
        audioRouter.stopPlayback()
    }

    fun clearConversation() {
        _messages.value = emptyList()
    }

    private suspend fun sendOrBufferPcm(pcm: ByteArray) {
        if (isVoiceTurnConnecting) {
            audioBufferMutex.withLock {
                if (isVoiceTurnConnecting) {
                    // Cap pre-connect buffer at ~5s (250 x 20ms frames) to prevent unbounded growth
                    while (bufferedPreConnectPcm.size >= 250) {
                        bufferedPreConnectPcm.removeAt(0)
                    }
                    bufferedPreConnectPcm.add(pcm)
                    return
                }
            }
        }
        activeClient().sendPcmAudio(pcm, OpusAudioDecoder.SAMPLE_RATE)
    }

    private fun recordPcmStats(pcm: ByteArray) {
        val shorts = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        while (shorts.hasRemaining()) {
            val s = shorts.get().toInt()
            val a = abs(s)
            if (a > maxPcmPeak) maxPcmPeak = a
            pcmSumSquares += s.toDouble() * s.toDouble()
            pcmSampleCount++
        }
    }

    private fun observeGlassesEvents() {
        scope.launch {
            bleManager.status.collect { st ->
                if (st.connectionState != BleConnectionState.CONNECTED && !bleManager.isRefreshingGatt) {
                    lastKnownThumbCount = null
                    lastAutoHandledMediaName = null
                }
            }
        }
        scope.launch {
            bleManager.events.collect { event ->
                when (event) {
                    is S1BleEvent.VoiceStreamStarted -> {
                        audioRouter.stopPlayback()
                        audioRouter.startNewResponseTurn()
                        opusDecoder.reset()
                        activeUserMessageId = null
                        userTextBuffer.clear()
                        isGlassesVoiceStreaming = true
                        bleOpusFrameCount = 0
                        bleDecodedPcmBytes = 0L
                        maxPcmPeak = 0
                        pcmSumSquares = 0.0
                        pcmSampleCount = 0L
                        usedScoMicFallback = false
                        audioBufferMutex.withLock {
                            bufferedPreConnectPcm.clear()
                            isVoiceTurnConnecting = true
                        }
                        _aiState.value = AiConnectionState.LISTENING
                        _statusDetail.value = "Glasses listening..."
                        DebugLogger.i(LogCategory.AI, "Glasses voice started; preparing AI session")

                        scope.launch {
                            ensureAiConnected()
                            activeClient().startAudioTurn()
                            val queued = audioBufferMutex.withLock {
                                isVoiceTurnConnecting = false
                                bufferedPreConnectPcm.toList().also { bufferedPreConnectPcm.clear() }
                            }
                            if (queued.isNotEmpty()) {
                                DebugLogger.i(LogCategory.AI, "Flushing ${queued.size} buffered PCM chunks to AI")
                                for (chunk in queued) {
                                    activeClient().sendPcmAudio(chunk, OpusAudioDecoder.SAMPLE_RATE)
                                }
                            }
                        }

                        scoFallbackJob?.cancel()
                        scoFallbackJob = scope.launch {
                            delay(350)
                            if (isGlassesVoiceStreaming && bleOpusFrameCount == 0 && !_isPhoneMicListening.value) {
                                usedScoMicFallback = true
                                DebugLogger.i(
                                    LogCategory.AUDIO,
                                    "No BLE Opus packets after 350ms -> starting BT SCO/mic capture fallback"
                                )
                                _statusDetail.value = "Listening via BT/phone mic..."
                                audioRouter.startMicStream(OpusAudioDecoder.SAMPLE_RATE) { pcm ->
                                    sendOrBufferPcm(pcm)
                                }
                            }
                        }
                    }

                    is S1BleEvent.OpusAudioFrame -> {
                        bleOpusFrameCount++
                        if (usedScoMicFallback) {
                            usedScoMicFallback = false
                            audioRouter.stopMicStream()
                        }
                        val pcm = opusDecoder.decodePacketToPcm16(event.opusBytes)
                        if (pcm.isNotEmpty()) {
                            bleDecodedPcmBytes += pcm.size
                            recordPcmStats(pcm)
                            sendOrBufferPcm(pcm)
                        }
                    }

                    is S1BleEvent.VoiceStreamEnded -> {
                        scoFallbackJob?.cancel()
                        isGlassesVoiceStreaming = false
                        if (usedScoMicFallback) {
                            usedScoMicFallback = false
                            audioRouter.stopMicStream()
                        }
                        val rms = if (pcmSampleCount > 0) sqrt(pcmSumSquares / pcmSampleCount).toInt() else 0
                        DebugLogger.i(
                            LogCategory.AI,
                            "Glasses voice ended: opusFrames=$bleOpusFrameCount pcm=${bleDecodedPcmBytes}B peak=$maxPcmPeak rms=$rms"
                        )

                        // Wait briefly if pre-connect/flush is still finishing
                        ensureAiConnected()
                        val remaining = audioBufferMutex.withLock {
                            isVoiceTurnConnecting = false
                            bufferedPreConnectPcm.toList().also { bufferedPreConnectPcm.clear() }
                        }
                        if (remaining.isNotEmpty()) {
                            activeClient().startAudioTurn()
                            for (chunk in remaining) {
                                activeClient().sendPcmAudio(chunk, OpusAudioDecoder.SAMPLE_RATE)
                            }
                        }

                        val photo = pendingPhotoBytes.also { pendingPhotoBytes = null }
                        pendingPhotoJob?.cancel()
                        if (photo != null) {
                            appendMessage(
                                AiChatMessage(
                                    role = MessageRole.USER,
                                    text = "(Glasses voice + photo)",
                                    imageBytes = photo
                                )
                            )
                        }
                        activeClient().commitAudioTurn(photo)
                        bleManager.sendHexCommand(S1BleProtocol.Commands.AI_STATE_IDLE)
                    }

                    is S1BleEvent.BleJpegCaptured -> {
                        lastBleJpegAtMs = System.currentTimeMillis()
                        wifiClient.saveBlePhotoLocally(event.jpegBytes)
                        pendingPhotoJob?.cancel()
                        pendingPhotoBytes = event.jpegBytes

                        if (isGlassesVoiceStreaming || _isPhoneMicListening.value) {
                            _statusDetail.value = "Photo captured — paired with active voice"
                            DebugLogger.i(LogCategory.AI, "BLE JPEG (${event.jpegBytes.size}B) paired with active voice")
                        } else if (currentSettings.autoAnalyzeBlePhotos) {
                            pendingPhotoJob = scope.launch {
                                delay(1_800)
                                if (!isGlassesVoiceStreaming && !_isPhoneMicListening.value) {
                                    val photo = pendingPhotoBytes.also { pendingPhotoBytes = null }
                                    if (photo != null) {
                                        sendPhotoToAi(
                                            photo,
                                            "Describe what is in this photo from my glasses and respond to any visible text or instruction."
                                        )
                                    }
                                }
                            }
                        } else {
                            appendMessage(
                                AiChatMessage(
                                    role = MessageRole.SYSTEM,
                                    text = "Photo received from glasses (tap 'Ask AI' to analyze)",
                                    imageBytes = event.jpegBytes
                                )
                            )
                        }
                    }

                    is S1BleEvent.AiCaptureTriggered -> {
                        _statusDetail.value = "Glasses AI trigger (${event.stateCode})"
                        ensureAiConnected()
                    }

                    is S1BleEvent.ThumbnailCount -> {
                        val prev = lastKnownThumbCount
                        lastKnownThumbCount = event.count
                        if (event.count == 0) {
                            lastAutoHandledMediaName = null
                        }
                        if (prev == null) {
                            DebugLogger.i(LogCategory.AI, "Initial glasses media baseline count=${event.count}")
                        } else if (event.count > prev) {
                            DebugLogger.i(
                                LogCategory.AI,
                                "New photo detected on glasses ($prev -> ${event.count}); autoSync=${currentSettings.autoSyncAndDescribeNewPhotos}"
                            )
                            val recentBleJpeg = System.currentTimeMillis() - lastBleJpegAtMs < 4_000L
                            if (currentSettings.autoSyncAndDescribeNewPhotos && !recentBleJpeg) {
                                scope.launch { autoDownloadAndDescribeNewestPhoto() }
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private suspend fun autoDownloadAndDescribeNewestPhoto() {
        wifiClient.sessionMutex.withLock {
            _statusDetail.value = "New capture detected! Downloading via Wi-Fi Direct..."
            var st = bleManager.status.value
            if (st.connectionState != BleConnectionState.CONNECTED) {
                DebugLogger.w(LogCategory.WIFI, "Auto-sync skipped: BLE disconnected")
                return
            }

            var wifiSessionOpened = false
            try {
                if (!st.wifiModeEnabled || st.wifiSsid.isBlank()) {
                    wifiSessionOpened = true
                    val enabled = bleManager.ensureWifiModeEnabled()
                    st = bleManager.status.value
                    if (!enabled || !st.wifiModeEnabled) {
                        val msg = "Glasses Wi-Fi Direct did not turn on cleanly; aborting auto-download."
                        _statusDetail.value = msg
                        appendMessage(AiChatMessage(role = MessageRole.SYSTEM, text = msg))
                        return
                    }
                    delay(500)
                } else {
                    wifiSessionOpened = true
                }

                val peerName = st.wifiSsid.ifBlank { "Neomix" }
                val connected = wifiClient.connectViaWifiP2p(peerName)
                if (!connected) {
                    val msg = "Auto-download could not connect to glasses Wi-Fi Direct ($peerName)."
                    _statusDetail.value = msg
                    appendMessage(AiChatMessage(role = MessageRole.SYSTEM, text = msg))
                    return
                }
                wifiSessionOpened = true

                delay(500)
                var listResult = wifiClient.fetchRemoteMediaList()
                if (listResult.isFailure || listResult.getOrNull().isNullOrEmpty()) {
                    delay(1_500)
                    listResult = wifiClient.fetchRemoteMediaList()
                }

                val allRemote = listResult.getOrNull().orEmpty()
                val localNames = wifiClient.localMedia.value.map { it.name }.toSet()
                // allRemote is sorted newest-first by filename; inspect only the newest capture so
                // stopping a video or missing a duplicate photo never falls back to an older WAV note.
                val newestCapture = allRemote.firstOrNull()
                val shouldProcessNewest = newestCapture != null &&
                    newestCapture.name != lastAutoHandledMediaName &&
                    !localNames.contains(newestCapture.name)

                if (shouldProcessNewest && newestCapture != null) {
                    val target = newestCapture
                    when {
                        target.isVideo -> {
                            _statusDetail.value = "Downloading video ${target.name}..."
                            val downloaded = wifiClient.downloadItem(target)
                            downloaded.onSuccess { file ->
                                lastAutoHandledMediaName = target.name
                                _statusDetail.value = "Analyzing video ${target.name}..."
                                sendVideoFileToAi(file)
                            }.onFailure { err ->
                                val msg = "Auto-download failed for ${target.name}: ${err.message}"
                                _statusDetail.value = msg
                                appendMessage(AiChatMessage(role = MessageRole.SYSTEM, text = msg))
                            }
                        }
                        target.isAudio && currentSettings.autoTranscribeAudioNotes -> {
                            _statusDetail.value = "Downloading audio note ${target.name}..."
                            val downloaded = wifiClient.downloadItem(target)
                            downloaded.onSuccess { file ->
                                lastAutoHandledMediaName = target.name
                                sendAudioFileToAi(file)
                            }.onFailure { err ->
                                val msg = "Auto-download failed for ${target.name}: ${err.message}"
                                _statusDetail.value = msg
                                appendMessage(AiChatMessage(role = MessageRole.SYSTEM, text = msg))
                            }
                        }
                        !target.isAudio -> {
                            _statusDetail.value = "Downloading ${target.name}..."
                            val downloaded = wifiClient.downloadItem(target)
                            downloaded.onSuccess { file ->
                                lastAutoHandledMediaName = target.name
                                val bytes = file.readBytes()
                                _statusDetail.value = "Asking AI to describe ${target.name}..."
                                sendPhotoToAi(
                                    bytes,
                                    "I just took this photo on my smart glasses. Describe what is in the picture."
                                )
                            }.onFailure { err ->
                                val msg = "Auto-download failed for ${target.name}: ${err.message}"
                                _statusDetail.value = msg
                                appendMessage(AiChatMessage(role = MessageRole.SYSTEM, text = msg))
                            }
                        }
                        else -> {
                            lastAutoHandledMediaName = target.name
                            DebugLogger.i(LogCategory.WIFI, "Skipping auto-transcription of ${target.name} (disabled)")
                        }
                    }
                } else if (allRemote.isEmpty()) {
                    val err = listResult.exceptionOrNull()?.message ?: "No media found on glasses server"
                    val msg = "Auto-download failed: $err"
                    _statusDetail.value = msg
                    appendMessage(AiChatMessage(role = MessageRole.SYSTEM, text = msg))
                } else {
                    DebugLogger.i(LogCategory.WIFI, "Newest media (${newestCapture?.name}) already processed; skipping duplicate auto-sync")
                }
            } finally {
                // Always tear down Wi-Fi Direct, exit hardware Wi-Fi mode, and refresh GATT so the
                // physical shutter button remains armed for subsequent shots.
                delay(250)
                wifiClient.disconnectWifiAndWait()
                bleManager.ensureWifiModeDisabled(skipHttpWait = wifiClient.lastHttpCloseUnsupported)
                if (wifiSessionOpened) {
                    bleManager.refreshGattSessionIfConnected()
                }
            }
        }
    }

    private fun observeAiClientEvents() {
        val flows = listOf(geminiClient.events, openAiClient.events, customClient.events)
        for (flow in flows) {
            scope.launch {
                flow.collect { ev ->
                    when (ev) {
                        is AiClientEvent.StateChanged -> {
                            _aiState.value = ev.state
                            if (ev.detail != null) _statusDetail.value = ev.detail
                        }

                        is AiClientEvent.UserTranscript -> {
                            updateUserTranscript(ev.text)
                        }

                        is AiClientEvent.AssistantTranscriptDelta -> {
                            activeUserMessageId = null
                            userTextBuffer.clear()
                            updateAssistantTranscript(ev.delta, ev.isFinal)
                        }

                        is AiClientEvent.AssistantAudioPcm -> {
                            audioRouter.playPcmChunk(ev.pcmBytes, ev.sampleRate)
                        }

                        is AiClientEvent.AssistantTextFallbackSpeak -> {
                            audioRouter.speakWithDeviceTts(ev.text)
                        }

                        is AiClientEvent.TurnCompleted -> {
                            activeUserMessageId = null
                            userTextBuffer.clear()
                            activeAssistantMessageId = null
                            assistantTextBuffer.clear()
                            audioRouter.startNewResponseTurn()
                        }

                        is AiClientEvent.Error -> {
                            _statusDetail.value = ev.message
                            appendMessage(AiChatMessage(role = MessageRole.SYSTEM, text = "Error: ${ev.message}"))
                        }
                    }
                }
            }
        }
    }

    private fun appendMessage(msg: AiChatMessage) {
        _messages.update { current -> (current + msg).takeLast(100) }
    }

    private fun updateUserTranscript(delta: String) {
        userTextBuffer.append(delta)
        val fullText = userTextBuffer.toString().trimStart()
        val existingId = activeUserMessageId
        if (existingId == null) {
            val newMsg = AiChatMessage(role = MessageRole.USER, text = fullText)
            activeUserMessageId = newMsg.id
            appendMessage(newMsg)
        } else {
            _messages.update { list ->
                list.map { if (it.id == existingId) it.copy(text = fullText) else it }
            }
        }
    }

    private fun updateAssistantTranscript(delta: String, isFinal: Boolean) {
        if (isFinal && activeAssistantMessageId == null) {
            appendMessage(AiChatMessage(role = MessageRole.ASSISTANT, text = delta))
            return
        }
        assistantTextBuffer.append(delta)
        val fullText = assistantTextBuffer.toString()
        val existingId = activeAssistantMessageId
        if (existingId == null) {
            val newMsg = AiChatMessage(role = MessageRole.ASSISTANT, text = fullText)
            activeAssistantMessageId = newMsg.id
            appendMessage(newMsg)
        } else {
            _messages.update { list ->
                list.map { if (it.id == existingId) it.copy(text = fullText) else it }
            }
        }
    }
}
