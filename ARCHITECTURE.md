# Architecture Guide — Neomix - A Clearer View

This document explains how every module in `com.neomix.ai.glasses` works and interacts.

---

## Module Map

| Package / File | Responsibility |
| :--- | :--- |
| `NeoMixApp.kt` | Application singleton initializing `SettingsRepository`, `S1BleManager`, `S1WifiMediaClient`, `BluetoothAudioRouter`, and `GlassesAiOrchestrator`. |
| `MainActivity.kt` | Single-activity Compose UI shell hosting the 5 tabs (`Assistant`, `Media`, `Glasses`, `Setup`, `Logs`) and runtime permission requests. |
| `MainViewModel.kt` | Combines hardware, audio, Wi-Fi, and AI StateFlows into `MainUiState` and handles UI user actions. |
| `data/SettingsRepository.kt` | Jetpack DataStore persistence for paired device info, API credentials, feedback language, AI persona style prompt, automation toggles, and `tripleTapStartsMemo`. |
| `hardware/S1BleProtocol.kt` | Hex framing, checksum math, GATT UUIDs (`0000aa12`–`0000aa15`), command constants (`AB55...`), and ASCII/telemetry payload decoders. |
| `hardware/S1BleManager.kt` | Android BLE GATT client (`BluetoothGattCallback`), MTU negotiation (`512`), CCCD subscriptions, command serialization (`Mutex`), parsed telemetry event bus (`S1BleEvent`), and post-Wi-Fi GATT session refresh so the physical shutter stays armed. |
| `hardware/S1WifiMediaClient.kt` | Wi-Fi Direct (`WifiP2pManager`) peer discovery & connection to the glasses `192.168.49.x` HTTP server (`?custom=1&cmd=3015` XML & directory scans), file download/delete, local media index, and clean Wi-Fi P2P teardown. |
| `hardware/S1ForegroundService.kt` | Foreground service holding `connectedDevice | dataSync` notification while BLE/Wi-Fi sessions run. |
| `hardware/VideoFrameExtractor.kt` | Uses `MediaMetadataRetriever` to extract duration metadata and up to 8 evenly-spaced JPEG keyframes (`<= 1024px`) from `.mp4`/`.mov` videos. |
| `audio/OpusAudioDecoder.kt` | Pure Concentus Opus decoder converting 16 kHz BLE voice frames from the glasses mic into PCM16. |
| `audio/WavAudioUtils.kt` | RIFF/WAVE header & chunk walker supporting 8/16-bit PCM mono/stereo downmixing, resampling, and MIME detection. |
| `audio/BluetoothAudioRouter.kt` | Dual-mode Bluetooth A2DP/BLE/SCO audio routing, FIFO `AudioTrack` PCM streaming with automatic `EndOfTurn` A2DP idle pause, locale-matched Android `TextToSpeech` fallback, mic capture, and `MediaSession` triple-tap shortcut hook. |
| `ai/AiModels.kt` | Unified `AiVoiceVisionClient` interface, `AiClientEvent` stream, and chat message models. |
| `ai/GeminiLiveClient.kt` | Bidirectional Gemini Live WebSocket client (`BidiGenerateContent`) + `gemini-2.5-flash` REST multimodal & Gemini Files Upload API (`<= 50 MB` videos / `.wav` notes) + native Live speech readout. |
| `ai/OpenAiRealtimeClient.kt` | Bidirectional OpenAI Realtime API WebSocket client (24 kHz PCM) + `/v1/audio/transcriptions` Whisper support for `.wav` memos + multi-frame video support. |
| `ai/CustomPipelineClient.kt` | Modular OpenAI-compatible REST pipeline (STT -> Vision Chat -> PCM TTS or device TTS fallback). |
| `ai/GlassesAiOrchestrator.kt` | Ties BLE triggers (`Opus` stream, BLE JPEG snaps, `ThumbnailCount` photo auto-sync), local media analysis, continuous note prompts, and language rules together. |
| `ui/screens/*.kt` | `HomeAiScreen`, `GalleryScreen`, `DevicesAndSettingsScreen` (Glasses & Setup tabs), and `LogsScreen` (live searchable diagnostics export). |
| `util/DebugLogger.kt` | Circular in-memory diagnostic ring buffer formatted for one-tap copy/share from the **Logs** tab. |

---

## Core Data Flows

### 1. Capture -> Auto-Sync -> Multilingual Spoken Description
```
Glasses Shutter / BLE Photo
   └─► RX cmd=22 / cmd=42 (ThumbnailCount ↑)
         └─► GlassesAiOrchestrator.autoDownloadAndDescribeNewestPhoto()
               ├─► S1BleManager.enableWifiMode() (ab5500033931)
               ├─► S1WifiMediaClient.connectViaWifiP2p() -> download newest JPG
               ├─► S1WifiMediaClient.disconnectWifiAndWait() + S1BleManager.ensureWifiModeDisabled() + refreshGattSessionIfConnected()
               └─► Active AI Client (photo + feedback language directive)
                     └─► BluetoothAudioRouter plays PCM audio -> pauses AudioTrack cleanly at TurnCompleted
```

### 2. Audio Memo (`.wav`) & Video (`.mp4`) Analysis
```
Media Tab -> Tap Audio Note or Video -> Analyze / Transcribe
   ├─► Audio Note (.wav/.mp3/.opus)
   │     ├─► Gemini: REST generateContent -> transcript + summary -> spoken via Live WS (or hu-HU/locale TTS)
   │     ├─► OpenAI: /v1/audio/transcriptions (Whisper) -> Realtime summary + voice
   │     └─► Custom: customSttModel -> customVisionModel -> TTS
   └─► Video (.mp4/.mov)
         ├─► Gemini <= 8 MB: inline video/mp4 (visual + audio)
         ├─► Gemini 8..50 MB: Gemini Files API upload -> ACTIVE -> generateContent (visual + audio)
         └─► Fallback / OpenAI / Custom: 8 keyframes from VideoFrameExtractor
```

### 3. Bluetooth Audio Idle Safety
Keeping an `AudioTrack` in `PLAYSTATE_PLAYING` over A2DP keeps the Bluetooth media sink open and can inhibit camera shutter actions on dual-chip glasses. On every `TurnCompleted`, `BluetoothAudioRouter` calculates the remaining buffered PCM frames via `playbackHeadPosition`, waits cleanly until the final syllable finishes playing, and calls `audioTrack.pause()` so the Bluetooth link returns to idle immediately.
