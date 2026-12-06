package com.neomix.ai.glasses.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "neomix_settings")

enum class AiProviderType(val displayName: String) {
    GEMINI_LIVE("Gemini Live (Audio + Vision)"),
    OPENAI_REALTIME("OpenAI Realtime (Audio + Vision)"),
    CUSTOM_PIPELINE("Custom / OpenAI-Compatible Pipeline")
}

enum class AudioOutputPreference(val displayName: String) {
    GLASSES_WITH_FALLBACK("Glasses Bluetooth (Auto Fallback to Phone)"),
    PHONE_SPEAKER("Phone Speaker Only")
}

/** What new glasses captures (Ask Vision / auto-analyzed photos, memos, videos) are used for. */
enum class AiCaptureMode(val displayName: String, val description: String) {
    DESCRIBE("Describe", "Normal AI descriptions of what you see and hear"),
    TRANSLATE("Translate", "Extract & translate text/speech into your language"),
    TEXT_CAPTURE("Text Capture", "Capture ALL text verbatim + short summary")
}

data class AppSettings(
    val pairedDeviceAddress: String = "",
    val pairedDeviceName: String = "",
    val autoReconnect: Boolean = true,
    val aiProvider: AiProviderType = AiProviderType.GEMINI_LIVE,
    val geminiApiKey: String = "",
    val geminiModel: String = "gemini-2.5-flash-native-audio-preview-12-2025",
    val openAiApiKey: String = "",
    val openAiModel: String = "gpt-4o-realtime-preview",
    val customBaseUrl: String = "https://api.openai.com/v1",
    val customApiKey: String = "",
    val customSttModel: String = "whisper-1",
    val customVisionModel: String = "gpt-4o-mini",
    val customTtsModel: String = "tts-1",
    val customTtsVoice: String = "alloy",
    val customChatModel: String = "gpt-4o-mini",
    val geminiVisionModel: String = "gemini-2.5-flash",
    val geminiTextModel: String = "gemini-2.5-flash",
    val geminiAudioModel: String = "gemini-2.5-flash",
    val geminiVideoModel: String = "gemini-2.5-flash",
    val openAiVisionModel: String = "gpt-4o-mini",
    val openAiTextModel: String = "gpt-4o-mini",
    val openAiAudioModel: String = "whisper-1",
    val openAiVideoModel: String = "gpt-4o-mini",
    val useDeviceTtsFallback: Boolean = true,
    val systemPrompt: String = "You are a concise, helpful smart-glasses assistant. Describe what the user sees clearly and follow spoken instructions directly.",
    val autoAnalyzeBlePhotos: Boolean = true,
    val autoAnalyzeSyncedPhotos: Boolean = true,
    val autoSyncAndDescribeNewPhotos: Boolean = true,
    val autoTranscribeAudioNotes: Boolean = true,
    val responseLanguage: String = "English",
    val aiCaptureMode: AiCaptureMode = AiCaptureMode.DESCRIBE,
    val continuousVoiceSession: Boolean = false,
    val tripleTapStartsMemo: Boolean = false,
    val audioOutputPreference: AudioOutputPreference = AudioOutputPreference.GLASSES_WITH_FALLBACK
) {
    /** Never leak API keys if settings are logged or formatted. */
    override fun toString(): String {
        val g = if (geminiApiKey.isBlank()) "-" else "set"
        val o = if (openAiApiKey.isBlank()) "-" else "set"
        val c = if (customApiKey.isBlank()) "-" else "set"
        return "AppSettings(provider=$aiProvider, keys=[gemini=$g, openai=$o, custom=$c], lang=$responseLanguage, autoSync=$autoSyncAndDescribeNewPhotos)"
    }
}

/**
 * Encrypts/decrypts sensitive credentials via an Android Keystore AES-256-GCM key so API keys are
 * not persisted as plaintext in DataStore preferences.
 */
private object SecretBox {
    private const val KEY_ALIAS = "neomix_secrets_aes_v1"
    private const val PREFIX = "enc:v1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        ).apply {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }.getOrNull()

    fun encrypt(plain: String): String {
        if (plain.isEmpty() || plain.startsWith(PREFIX)) return plain
        val key = getOrCreateKey() ?: return plain
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ctB64 = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            "$PREFIX$ivB64:$ctB64"
        }.getOrDefault(plain)
    }

    fun decrypt(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        if (!stored.startsWith(PREFIX)) return stored
        val parts = stored.removePrefix(PREFIX).split(":", limit = 2)
        if (parts.size != 2) return ""
        val key = getOrCreateKey() ?: return ""
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrDefault("")
    }
}

/** Persists user preferences, AI provider credentials, and automation flags via Jetpack DataStore. */
class SettingsRepository(private val context: Context) {

    private object Keys {
        val PAIRED_ADDRESS = stringPreferencesKey("paired_address")
        val PAIRED_NAME = stringPreferencesKey("paired_name")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val AI_PROVIDER = stringPreferencesKey("ai_provider")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model")
        val OPENAI_API_KEY = stringPreferencesKey("openai_api_key")
        val OPENAI_MODEL = stringPreferencesKey("openai_model")
        val CUSTOM_BASE_URL = stringPreferencesKey("custom_base_url")
        val CUSTOM_API_KEY = stringPreferencesKey("custom_api_key")
        val CUSTOM_STT_MODEL = stringPreferencesKey("custom_stt_model")
        val CUSTOM_VISION_MODEL = stringPreferencesKey("custom_vision_model")
        val CUSTOM_TTS_MODEL = stringPreferencesKey("custom_tts_model")
        val CUSTOM_TTS_VOICE = stringPreferencesKey("custom_tts_voice")
        val CUSTOM_CHAT_MODEL = stringPreferencesKey("custom_chat_model")
        val GEMINI_VISION_MODEL = stringPreferencesKey("gemini_vision_model")
        val GEMINI_TEXT_MODEL = stringPreferencesKey("gemini_text_model")
        val GEMINI_AUDIO_MODEL = stringPreferencesKey("gemini_audio_model")
        val GEMINI_VIDEO_MODEL = stringPreferencesKey("gemini_video_model")
        val OPENAI_VISION_MODEL = stringPreferencesKey("openai_vision_model")
        val OPENAI_TEXT_MODEL = stringPreferencesKey("openai_text_model")
        val OPENAI_AUDIO_MODEL = stringPreferencesKey("openai_audio_model")
        val OPENAI_VIDEO_MODEL = stringPreferencesKey("openai_video_model")
        val DEVICE_TTS_FALLBACK = booleanPreferencesKey("device_tts_fallback")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val AUTO_ANALYZE_BLE_PHOTOS = booleanPreferencesKey("auto_analyze_ble_photos")
        val AUTO_ANALYZE_SYNCED_PHOTOS = booleanPreferencesKey("auto_analyze_synced_photos_v2")
        val AUTO_SYNC_DESCRIBE_NEW = booleanPreferencesKey("auto_sync_describe_new_v2")
        val AUTO_TRANSCRIBE_AUDIO = booleanPreferencesKey("auto_transcribe_audio_notes")
        val RESPONSE_LANGUAGE = stringPreferencesKey("response_language")
        val AI_CAPTURE_MODE = stringPreferencesKey("ai_capture_mode")
        val CONTINUOUS_VOICE = booleanPreferencesKey("continuous_voice")
        val TRIPLE_TAP_MEMO = booleanPreferencesKey("triple_tap_memo")
        val AUDIO_OUTPUT = stringPreferencesKey("audio_output")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val defaults = AppSettings()
        AppSettings(
            pairedDeviceAddress = prefs[Keys.PAIRED_ADDRESS] ?: defaults.pairedDeviceAddress,
            pairedDeviceName = prefs[Keys.PAIRED_NAME] ?: defaults.pairedDeviceName,
            autoReconnect = prefs[Keys.AUTO_RECONNECT] ?: defaults.autoReconnect,
            aiProvider = prefs[Keys.AI_PROVIDER]
                ?.let { runCatching { AiProviderType.valueOf(it) }.getOrNull() }
                ?: defaults.aiProvider,
            geminiApiKey = SecretBox.decrypt(prefs[Keys.GEMINI_API_KEY]).ifEmpty { defaults.geminiApiKey },
            geminiModel = prefs[Keys.GEMINI_MODEL] ?: defaults.geminiModel,
            openAiApiKey = SecretBox.decrypt(prefs[Keys.OPENAI_API_KEY]).ifEmpty { defaults.openAiApiKey },
            openAiModel = prefs[Keys.OPENAI_MODEL] ?: defaults.openAiModel,
            customBaseUrl = prefs[Keys.CUSTOM_BASE_URL] ?: defaults.customBaseUrl,
            customApiKey = SecretBox.decrypt(prefs[Keys.CUSTOM_API_KEY]).ifEmpty { defaults.customApiKey },
            customSttModel = prefs[Keys.CUSTOM_STT_MODEL] ?: defaults.customSttModel,
            customVisionModel = prefs[Keys.CUSTOM_VISION_MODEL] ?: defaults.customVisionModel,
            customTtsModel = prefs[Keys.CUSTOM_TTS_MODEL] ?: defaults.customTtsModel,
            customTtsVoice = prefs[Keys.CUSTOM_TTS_VOICE] ?: defaults.customTtsVoice,
            customChatModel = prefs[Keys.CUSTOM_CHAT_MODEL] ?: defaults.customChatModel,
            geminiVisionModel = prefs[Keys.GEMINI_VISION_MODEL] ?: defaults.geminiVisionModel,
            geminiTextModel = prefs[Keys.GEMINI_TEXT_MODEL] ?: defaults.geminiTextModel,
            geminiAudioModel = prefs[Keys.GEMINI_AUDIO_MODEL] ?: defaults.geminiAudioModel,
            geminiVideoModel = prefs[Keys.GEMINI_VIDEO_MODEL] ?: defaults.geminiVideoModel,
            openAiVisionModel = prefs[Keys.OPENAI_VISION_MODEL] ?: defaults.openAiVisionModel,
            openAiTextModel = prefs[Keys.OPENAI_TEXT_MODEL] ?: defaults.openAiTextModel,
            openAiAudioModel = prefs[Keys.OPENAI_AUDIO_MODEL] ?: defaults.openAiAudioModel,
            openAiVideoModel = prefs[Keys.OPENAI_VIDEO_MODEL] ?: defaults.openAiVideoModel,
            useDeviceTtsFallback = prefs[Keys.DEVICE_TTS_FALLBACK] ?: defaults.useDeviceTtsFallback,
            systemPrompt = prefs[Keys.SYSTEM_PROMPT] ?: defaults.systemPrompt,
            autoAnalyzeBlePhotos = prefs[Keys.AUTO_ANALYZE_BLE_PHOTOS] ?: defaults.autoAnalyzeBlePhotos,
            autoAnalyzeSyncedPhotos = prefs[Keys.AUTO_ANALYZE_SYNCED_PHOTOS] ?: defaults.autoAnalyzeSyncedPhotos,
            autoSyncAndDescribeNewPhotos = prefs[Keys.AUTO_SYNC_DESCRIBE_NEW] ?: defaults.autoSyncAndDescribeNewPhotos,
            autoTranscribeAudioNotes = prefs[Keys.AUTO_TRANSCRIBE_AUDIO] ?: defaults.autoTranscribeAudioNotes,
            responseLanguage = prefs[Keys.RESPONSE_LANGUAGE] ?: defaults.responseLanguage,
            aiCaptureMode = prefs[Keys.AI_CAPTURE_MODE]
                ?.let { runCatching { AiCaptureMode.valueOf(it) }.getOrNull() }
                ?: defaults.aiCaptureMode,
            continuousVoiceSession = prefs[Keys.CONTINUOUS_VOICE] ?: defaults.continuousVoiceSession,
            tripleTapStartsMemo = prefs[Keys.TRIPLE_TAP_MEMO] ?: defaults.tripleTapStartsMemo,
            audioOutputPreference = prefs[Keys.AUDIO_OUTPUT]
                ?.let { runCatching { AudioOutputPreference.valueOf(it) }.getOrNull() }
                ?: defaults.audioOutputPreference
        )
    }

    suspend fun savePairedDevice(address: String, name: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.PAIRED_ADDRESS] = address
            prefs[Keys.PAIRED_NAME] = name
        }
    }

    suspend fun clearPairedDevice() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.PAIRED_ADDRESS)
            prefs.remove(Keys.PAIRED_NAME)
        }
    }

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { prefs ->
            val current = AppSettings(
                pairedDeviceAddress = prefs[Keys.PAIRED_ADDRESS] ?: "",
                pairedDeviceName = prefs[Keys.PAIRED_NAME] ?: "",
                autoReconnect = prefs[Keys.AUTO_RECONNECT] ?: true,
                aiProvider = prefs[Keys.AI_PROVIDER]
                    ?.let { runCatching { AiProviderType.valueOf(it) }.getOrNull() }
                    ?: AiProviderType.GEMINI_LIVE,
                geminiApiKey = SecretBox.decrypt(prefs[Keys.GEMINI_API_KEY]),
                geminiModel = prefs[Keys.GEMINI_MODEL] ?: AppSettings().geminiModel,
                openAiApiKey = SecretBox.decrypt(prefs[Keys.OPENAI_API_KEY]),
                openAiModel = prefs[Keys.OPENAI_MODEL] ?: AppSettings().openAiModel,
                customBaseUrl = prefs[Keys.CUSTOM_BASE_URL] ?: AppSettings().customBaseUrl,
                customApiKey = SecretBox.decrypt(prefs[Keys.CUSTOM_API_KEY]),
                customSttModel = prefs[Keys.CUSTOM_STT_MODEL] ?: AppSettings().customSttModel,
                customVisionModel = prefs[Keys.CUSTOM_VISION_MODEL] ?: AppSettings().customVisionModel,
                customTtsModel = prefs[Keys.CUSTOM_TTS_MODEL] ?: AppSettings().customTtsModel,
                customTtsVoice = prefs[Keys.CUSTOM_TTS_VOICE] ?: AppSettings().customTtsVoice,
                customChatModel = prefs[Keys.CUSTOM_CHAT_MODEL] ?: AppSettings().customChatModel,
                geminiVisionModel = prefs[Keys.GEMINI_VISION_MODEL] ?: AppSettings().geminiVisionModel,
                geminiTextModel = prefs[Keys.GEMINI_TEXT_MODEL] ?: AppSettings().geminiTextModel,
                geminiAudioModel = prefs[Keys.GEMINI_AUDIO_MODEL] ?: AppSettings().geminiAudioModel,
                geminiVideoModel = prefs[Keys.GEMINI_VIDEO_MODEL] ?: AppSettings().geminiVideoModel,
                openAiVisionModel = prefs[Keys.OPENAI_VISION_MODEL] ?: AppSettings().openAiVisionModel,
                openAiTextModel = prefs[Keys.OPENAI_TEXT_MODEL] ?: AppSettings().openAiTextModel,
                openAiAudioModel = prefs[Keys.OPENAI_AUDIO_MODEL] ?: AppSettings().openAiAudioModel,
                openAiVideoModel = prefs[Keys.OPENAI_VIDEO_MODEL] ?: AppSettings().openAiVideoModel,
                useDeviceTtsFallback = prefs[Keys.DEVICE_TTS_FALLBACK] ?: true,
                systemPrompt = prefs[Keys.SYSTEM_PROMPT] ?: AppSettings().systemPrompt,
                autoAnalyzeBlePhotos = prefs[Keys.AUTO_ANALYZE_BLE_PHOTOS] ?: true,
                autoAnalyzeSyncedPhotos = prefs[Keys.AUTO_ANALYZE_SYNCED_PHOTOS] ?: AppSettings().autoAnalyzeSyncedPhotos,
                autoSyncAndDescribeNewPhotos = prefs[Keys.AUTO_SYNC_DESCRIBE_NEW] ?: AppSettings().autoSyncAndDescribeNewPhotos,
                autoTranscribeAudioNotes = prefs[Keys.AUTO_TRANSCRIBE_AUDIO] ?: AppSettings().autoTranscribeAudioNotes,
                responseLanguage = prefs[Keys.RESPONSE_LANGUAGE] ?: AppSettings().responseLanguage,
                aiCaptureMode = prefs[Keys.AI_CAPTURE_MODE]
                    ?.let { runCatching { AiCaptureMode.valueOf(it) }.getOrNull() }
                    ?: AiCaptureMode.DESCRIBE,
                continuousVoiceSession = prefs[Keys.CONTINUOUS_VOICE] ?: false,
                tripleTapStartsMemo = prefs[Keys.TRIPLE_TAP_MEMO] ?: false,
                audioOutputPreference = prefs[Keys.AUDIO_OUTPUT]
                    ?.let { runCatching { AudioOutputPreference.valueOf(it) }.getOrNull() }
                    ?: AudioOutputPreference.GLASSES_WITH_FALLBACK
            )
            val updated = transform(current)
            prefs[Keys.AUTO_RECONNECT] = updated.autoReconnect
            prefs[Keys.AI_PROVIDER] = updated.aiProvider.name
            prefs[Keys.GEMINI_API_KEY] = SecretBox.encrypt(updated.geminiApiKey)
            prefs[Keys.GEMINI_MODEL] = updated.geminiModel
            prefs[Keys.OPENAI_API_KEY] = SecretBox.encrypt(updated.openAiApiKey)
            prefs[Keys.OPENAI_MODEL] = updated.openAiModel
            prefs[Keys.CUSTOM_BASE_URL] = updated.customBaseUrl
            prefs[Keys.CUSTOM_API_KEY] = SecretBox.encrypt(updated.customApiKey)
            prefs[Keys.CUSTOM_STT_MODEL] = updated.customSttModel
            prefs[Keys.CUSTOM_VISION_MODEL] = updated.customVisionModel
            prefs[Keys.CUSTOM_TTS_MODEL] = updated.customTtsModel
            prefs[Keys.CUSTOM_TTS_VOICE] = updated.customTtsVoice
            prefs[Keys.CUSTOM_CHAT_MODEL] = updated.customChatModel
            prefs[Keys.GEMINI_VISION_MODEL] = updated.geminiVisionModel
            prefs[Keys.GEMINI_TEXT_MODEL] = updated.geminiTextModel
            prefs[Keys.GEMINI_AUDIO_MODEL] = updated.geminiAudioModel
            prefs[Keys.GEMINI_VIDEO_MODEL] = updated.geminiVideoModel
            prefs[Keys.OPENAI_VISION_MODEL] = updated.openAiVisionModel
            prefs[Keys.OPENAI_TEXT_MODEL] = updated.openAiTextModel
            prefs[Keys.OPENAI_AUDIO_MODEL] = updated.openAiAudioModel
            prefs[Keys.OPENAI_VIDEO_MODEL] = updated.openAiVideoModel
            prefs[Keys.DEVICE_TTS_FALLBACK] = updated.useDeviceTtsFallback
            prefs[Keys.SYSTEM_PROMPT] = updated.systemPrompt
            prefs[Keys.AUTO_ANALYZE_BLE_PHOTOS] = updated.autoAnalyzeBlePhotos
            prefs[Keys.AUTO_ANALYZE_SYNCED_PHOTOS] = updated.autoAnalyzeSyncedPhotos
            prefs[Keys.AUTO_SYNC_DESCRIBE_NEW] = updated.autoSyncAndDescribeNewPhotos
            prefs[Keys.AUTO_TRANSCRIBE_AUDIO] = updated.autoTranscribeAudioNotes
            prefs[Keys.RESPONSE_LANGUAGE] = updated.responseLanguage
            prefs[Keys.AI_CAPTURE_MODE] = updated.aiCaptureMode.name
            prefs[Keys.CONTINUOUS_VOICE] = updated.continuousVoiceSession
            prefs[Keys.TRIPLE_TAP_MEMO] = updated.tripleTapStartsMemo
            prefs[Keys.AUDIO_OUTPUT] = updated.audioOutputPreference.name
        }
    }
}
