package com.neomix.ai.glasses.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
import com.neomix.ai.glasses.data.AudioOutputPreference
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

data class AudioRouteState(
    val activeRouteLabel: String = "Phone Speaker",
    val isGlassesAudioConnected: Boolean = false,
    val preferredDeviceName: String = ""
)

/**
 * Manages Bluetooth audio routing (preferring A2DP / BLE Audio over SCO for media speech,
 * with automatic fallback to phone speaker), streaming PCM playback, locale-matched TTS fallback,
 * mic capture, and optional Bluetooth AVRCP triple-tap / media button capture for voice memos.
 */
class BluetoothAudioRouter(private val context: Context) {

    companion object {
        /** Maps a user-selected language label into an Android TTS [Locale]. */
        fun resolveLocaleForLanguage(languageName: String): Locale {
            val lower = languageName.trim().lowercase()
            return when {
                lower.isBlank() || lower.startsWith("auto") -> Locale.getDefault()
                lower.contains("hungarian") || lower.contains("magyar") || lower == "hu" -> Locale("hu", "HU")
                lower.contains("deutsch") || lower.contains("german") || lower == "de" -> Locale.GERMANY
                lower.contains("español") || lower.contains("espanol") || lower.contains("spanish") || lower == "es" -> Locale("es", "ES")
                lower.contains("français") || lower.contains("francais") || lower.contains("french") || lower == "fr" -> Locale.FRANCE
                lower.contains("italiano") || lower.contains("italian") || lower == "it" -> Locale.ITALY
                lower.contains("portugu") || lower == "pt" -> Locale("pt", "PT")
                lower.contains("中文") || lower.contains("chinese") || lower == "zh" -> Locale.SIMPLIFIED_CHINESE
                lower.contains("日本") || lower.contains("japanese") || lower == "ja" -> Locale.JAPAN
                lower.contains("polsk") || lower.contains("polish") || lower == "pl" -> Locale("pl", "PL")
                lower.contains("turk") || lower.contains("türk") || lower == "tr" -> Locale("tr", "TR")
                lower.contains("slovak") || lower.contains("sloven") || lower == "sk" -> Locale("sk", "SK")
                lower.contains("czech") || lower.contains("češt") || lower == "cs" -> Locale("cs", "CZ")
                lower.contains("nederland") || lower.contains("dutch") || lower == "nl" -> Locale("nl", "NL")
                lower.contains("english") || lower == "en" -> Locale.US
                else -> Locale.forLanguageTag(languageName.trim()).takeIf { it.language.isNotBlank() } ?: Locale.US
            }
        }
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _routeState = MutableStateFlow(AudioRouteState())
    val routeState: StateFlow<AudioRouteState> = _routeState.asStateFlow()

    private var preference: AudioOutputPreference = AudioOutputPreference.GLASSES_WITH_FALLBACK
    private var audioTrack: AudioTrack? = null
    private var currentSampleRate: Int = 0
    private var currentUseScoVoiceCall = false
    private var preferredBtOutput: AudioDeviceInfo? = null
    private var totalPcmWrittenBytes = 0L
    private var turnChunksWritten = 0
    @Volatile
    private var lastChunkEnqueuedMs = 0L
    private var micJob: Job? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile
    private var targetSpeechLocale: Locale = Locale.US
    private var mediaSession: MediaSession? = null
    @Volatile
    private var lastMediaButtonTriggerMs = 0L
    private sealed interface PlaybackItem {
        data class PcmChunk(val bytes: ByteArray, val sampleRate: Int) : PlaybackItem
        data object EndOfTurn : PlaybackItem
    }

    private val pcmQueue = Channel<PlaybackItem>(Channel.UNLIMITED)
    private val playbackJob: Job

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshRoute()
        }
    }

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
        tts = TextToSpeech(context) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                val res = tts?.setLanguage(targetSpeechLocale)
                DebugLogger.i(LogCategory.AUDIO, "Android TTS init status=$status locale=$targetSpeechLocale langRes=$res")
            } else {
                DebugLogger.i(LogCategory.AUDIO, "Android TTS init status=$status ready=$ttsReady")
            }
        }
        refreshRoute()
        playbackJob = scope.launch {
            for (item in pcmQueue) {
                when (item) {
                    is PlaybackItem.PcmChunk -> writePcmBlocking(item.bytes, item.sampleRate)
                    is PlaybackItem.EndOfTurn -> pauseAfterTurnDrains()
                }
            }
        }
    }

    fun setPreference(pref: AudioOutputPreference) {
        preference = pref
        refreshRoute()
    }

    /** Updates Android fallback TTS voice locale to match the active feedback language. */
    fun setSpeechLanguage(languageName: String) {
        val next = resolveLocaleForLanguage(languageName)
        if (next != targetSpeechLocale) {
            targetSpeechLocale = next
            if (ttsReady) {
                val res = runCatching { tts?.setLanguage(next) }.getOrNull()
                DebugLogger.i(LogCategory.AUDIO, "Updated TTS speech locale=$next (res=$res)")
            }
        }
    }

    /**
     * Enables or disables a passive MediaSession to intercept Bluetooth AVRCP Previous/Next track
     * events sent when the user triple-taps the glasses touchpad, toggling WAV voice memo recording.
     */
    fun setMediaButtonCallback(enabled: Boolean, onTripleTapGesture: () -> Unit) {
        if (!enabled) {
            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null
            return
        }
        if (mediaSession != null) return
        runCatching {
            val session = MediaSession(context, "NeomixClearerViewControls").apply {
                @Suppress("DEPRECATION")
                setFlags(
                    MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                        MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
                )
                setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(
                            PlaybackState.ACTION_PLAY or
                                PlaybackState.ACTION_PAUSE or
                                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                                PlaybackState.ACTION_SKIP_TO_NEXT
                        )
                        .setState(PlaybackState.STATE_PAUSED, 0L, 1f)
                        .build()
                )
                setCallback(object : MediaSession.Callback() {
                    override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                        val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                        }
                        if (keyEvent?.action == KeyEvent.ACTION_DOWN) {
                            val code = keyEvent.keyCode
                            if (code == KeyEvent.KEYCODE_MEDIA_PREVIOUS || code == KeyEvent.KEYCODE_MEDIA_NEXT) {
                                val now = System.currentTimeMillis()
                                if (now - lastMediaButtonTriggerMs > 800L) {
                                    lastMediaButtonTriggerMs = now
                                    DebugLogger.i(LogCategory.AUDIO, "Bluetooth triple-tap / media button ($code) -> toggling voice memo")
                                    onTripleTapGesture()
                                }
                                return true
                            }
                        }
                        return super.onMediaButtonEvent(mediaButtonIntent)
                    }

                    override fun onSkipToPrevious() {
                        val now = System.currentTimeMillis()
                        if (now - lastMediaButtonTriggerMs > 800L) {
                            lastMediaButtonTriggerMs = now
                            DebugLogger.i(LogCategory.AUDIO, "Bluetooth AVRCP Previous (triple-tap) -> toggling voice memo")
                            onTripleTapGesture()
                        }
                    }
                })
                isActive = true
            }
            mediaSession = session
            DebugLogger.i(LogCategory.AUDIO, "MediaSession active for triple-tap / AVRCP voice memo shortcut")
        }.onFailure { err ->
            DebugLogger.w(LogCategory.AUDIO, "Could not start MediaSession shortcut: ${err.message}")
        }
    }

    fun refreshRoute() {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val btOutputs = outputs.filter { dev ->
            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }

        // Prefer A2DP / BLE Audio over SCO so USAGE_MEDIA AudioTrack plays cleanly on glasses speakers!
        val a2dpOrBle = btOutputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
        }
        val scoOnly = btOutputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val chosenBt = a2dpOrBle ?: scoOnly
        preferredBtOutput = chosenBt

        val useGlasses = preference == AudioOutputPreference.GLASSES_WITH_FALLBACK && chosenBt != null
        val useScoCall = useGlasses && a2dpOrBle == null && scoOnly != null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (useScoCall && scoOnly != null) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                val ok = runCatching { audioManager.setCommunicationDevice(scoOnly) }.getOrDefault(false)
                DebugLogger.i(LogCategory.AUDIO, "SCO fallback setCommunicationDevice(${scoOnly.productName}) -> $ok")
            } else {
                runCatching { audioManager.clearCommunicationDevice() }
                if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION) {
                    audioManager.mode = AudioManager.MODE_NORMAL
                }
            }
        }

        val musicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val musicMax = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val allBtDesc = btOutputs.joinToString { "${it.productName}(t=${it.type})" }.ifEmpty { "none" }

        val label = when {
            useGlasses -> "Glasses BT (${chosenBt.productName})"
            chosenBt != null -> "Phone Speaker (BT available)"
            else -> "Phone Speaker"
        }
        DebugLogger.i(
            LogCategory.AUDIO,
            "Audio route: $label | btOutputs=[$allBtDesc] | musicVol=$musicVol/$musicMax | scoMode=$useScoCall"
        )

        if (currentUseScoVoiceCall != useScoCall) {
            releaseTrack()
        }

        _routeState.value = AudioRouteState(
            activeRouteLabel = label,
            isGlassesAudioConnected = chosenBt != null,
            preferredDeviceName = chosenBt?.productName?.toString().orEmpty()
        )
    }

    fun startNewResponseTurn() {
        turnChunksWritten = 0
        pcmQueue.trySend(PlaybackItem.EndOfTurn)
    }

    /**
     * Enqueues PCM audio onto a single-consumer FIFO channel so network/callback bursts
     * never contend or reorder on AudioTrack writes.
     */
    fun playPcmChunk(pcmBytes: ByteArray, sampleRate: Int = 24_000) {
        if (pcmBytes.isEmpty()) return
        lastChunkEnqueuedMs = System.currentTimeMillis()
        pcmQueue.trySend(PlaybackItem.PcmChunk(pcmBytes, sampleRate))
    }

    private suspend fun pauseAfterTurnDrains() {
        val track = audioTrack ?: return
        val rate = currentSampleRate
        if (rate <= 0 || track.playState != AudioTrack.PLAYSTATE_PLAYING) return

        val startChunkAt = lastChunkEnqueuedMs
        val remainingMs = runCatching {
            val writtenFrames = totalPcmWrittenBytes / 2L
            val playedFrames = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            val pendingFrames = (writtenFrames - playedFrames).coerceAtLeast(0L)
            ((pendingFrames * 1000L) / rate).coerceIn(150L, 2_000L)
        }.getOrDefault(400L) + 150L

        val stepMs = 50L
        var waited = 0L
        while (waited < remainingMs) {
            if (lastChunkEnqueuedMs != startChunkAt) return // Next speech turn already queued; stay active
            delay(stepMs)
            waited += stepMs
        }
        if (lastChunkEnqueuedMs != startChunkAt) return

        synchronized(this) {
            val activeTrack = audioTrack ?: return
            if (activeTrack.playState == AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { activeTrack.pause() }
                DebugLogger.i(
                    LogCategory.AUDIO,
                    "Paused AudioTrack after AI turn (${remainingMs}ms drain) -> BT audio idle"
                )
            }
        }
    }

    @Synchronized
    private fun writePcmBlocking(pcmBytes: ByteArray, sampleRate: Int) {
        val bt = preferredBtOutput
        val useScoCall = preference == AudioOutputPreference.GLASSES_WITH_FALLBACK &&
            bt != null && bt.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO

        if (audioTrack == null || currentSampleRate != sampleRate || currentUseScoVoiceCall != useScoCall) {
            releaseTrack()
            currentSampleRate = sampleRate
            currentUseScoVoiceCall = useScoCall
            totalPcmWrittenBytes = 0L

            if (useScoCall) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            } else if (audioManager.mode != AudioManager.MODE_NORMAL) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }

            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(sampleRate / 4)
            val bufferBytes = (minBuf * 8).coerceAtLeast(sampleRate * 2)

            val usage = if (useScoCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA
            val attrs = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            audioTrack = AudioTrack(
                attrs,
                format,
                bufferBytes,
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
            ).apply {
                if (preference == AudioOutputPreference.PHONE_SPEAKER) {
                    val speaker = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (speaker != null) {
                        setPreferredDevice(speaker)
                    }
                } else if (bt != null) {
                    val prefOk = setPreferredDevice(bt)
                    DebugLogger.i(LogCategory.AUDIO, "AudioTrack setPreferredDevice(${bt.productName}, type=${bt.type}) -> $prefOk")
                }
                setVolume(AudioTrack.getMaxVolume())
                play()
                DebugLogger.i(
                    LogCategory.AUDIO,
                    "AudioTrack started rate=$sampleRate buf=${bufferBytes}B usage=${if (useScoCall) "VOICE_COMM" else "MEDIA"} state=$state playState=$playState routed=${routedDevice?.productName}(t=${routedDevice?.type})"
                )
            }
        } else if (audioTrack?.playState != AudioTrack.PLAYSTATE_PLAYING) {
            audioTrack?.play()
        }

        val track = audioTrack ?: return
        var offset = 0
        while (offset < pcmBytes.size) {
            val written = track.write(pcmBytes, offset, pcmBytes.size - offset)
            if (written <= 0) {
                DebugLogger.e(LogCategory.AUDIO, "AudioTrack.write failed code=$written")
                break
            }
            offset += written
            totalPcmWrittenBytes += written
        }
        if (offset > 0) {
            turnChunksWritten++
            if (turnChunksWritten == 1) {
                DebugLogger.i(
                    LogCategory.AUDIO,
                    "Playing AI PCM turn (${offset}B @ ${sampleRate}Hz) routed=${track.routedDevice?.productName}"
                )
            }
        }
    }

    fun speakWithDeviceTts(text: String) {
        if (!ttsReady || text.isBlank()) {
            DebugLogger.w(LogCategory.AUDIO, "TTS skipped (ready=$ttsReady, blank=${text.isBlank()})")
            return
        }
        DebugLogger.i(LogCategory.AUDIO, "Speaking via Android TTS (${text.length} chars)")
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "neomix_${System.currentTimeMillis()}")
    }

    @Synchronized
    fun stopPlayback() {
        while (pcmQueue.tryReceive().isSuccess) {
            // Drain queued chunks before flushing hardware buffer
        }
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
        }
        tts?.stop()
    }

    @Synchronized
    private fun releaseTrack() {
        runCatching {
            audioTrack?.stop()
            audioTrack?.release()
        }
        audioTrack = null
        currentSampleRate = 0
    }

    @SuppressLint("MissingPermission")
    fun startMicStream(
        sampleRate: Int = 16_000,
        onPcmFrame: suspend (ByteArray) -> Unit
    ) {
        stopMicStream()
        micJob = scope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                DebugLogger.e(LogCategory.AUDIO, "AudioRecord failed to initialize (state=${recorder.state})")
                recorder.release()
                return@launch
            }

            if (preference == AudioOutputPreference.GLASSES_WITH_FALLBACK) {
                val btIn = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (btIn != null) {
                    val prefOk = recorder.setPreferredDevice(btIn)
                    DebugLogger.i(LogCategory.AUDIO, "Mic preferred BT input: ${btIn.productName} -> $prefOk")
                } else {
                    DebugLogger.i(LogCategory.AUDIO, "Mic using phone mic (no BT SCO/BLE input found)")
                }
            }

            val buf = ByteArray(1280)
            var frameCount = 0
            try {
                recorder.startRecording()
                DebugLogger.i(LogCategory.AUDIO, "Mic recording started @ ${sampleRate}Hz")
                while (isActive) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        frameCount++
                        if (frameCount == 1) {
                            DebugLogger.i(LogCategory.AUDIO, "First mic PCM frame captured (${read}B)")
                        }
                        onPcmFrame(buf.copyOf(read))
                    }
                }
            } finally {
                DebugLogger.i(LogCategory.AUDIO, "Mic recording stopped ($frameCount frames)")
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
            }
        }
    }

    fun stopMicStream() {
        micJob?.cancel()
        micJob = null
    }

    fun release() {
        stopMicStream()
        setMediaButtonCallback(false) {}
        playbackJob.cancel()
        pcmQueue.close()
        releaseTrack()
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        tts?.shutdown()
        tts = null
    }
}
