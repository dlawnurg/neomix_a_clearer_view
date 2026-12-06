# Neomix - A Clearer View

**Neomix - A Clearer View** is an independent, open-source Android companion app built with Kotlin and Jetpack Compose for S1-series smart AI eyeglasses. It unites direct hardware BLE control, Wi-Fi Direct media sync, Bluetooth A2DP/SCO audio routing, and real-time multimodal AI (vision, voice conversation, `.wav` memo transcription, and `.mp4` video analysis) in a clean dark Material 3 interface.

---

## Key Highlights

- **Real-Time AI Vision & Voice**
  - **Google Gemini Live API** (`BidiGenerateContent` WebSocket + `gemini-2.5-flash` multimodal audio/video analysis & Files API).
  - **OpenAI Realtime API** (24 kHz bidirectional PCM streaming, `input_image`, and Whisper transcription).
  - **Custom / OpenAI-Compatible Pipeline** (connect local or self-hosted endpoints for `/audio/transcriptions`, `/chat/completions`, and `/audio/speech` with Android TTS fallback).
- **Multilingual Voice & Text Feedback**
  - Built-in language presets including **English**, **Hungarian**, **Deutsch**, **Español**, **Français**, **Italiano**, **Português**, **中文**, **日本語**, **Auto**, plus custom free-text language entry.
  - Video and WAV voice note analyses are spoken aloud in your selected feedback language using Gemini Live's native multilingual voice (with locale-aware Android TTS fallback).
- **Smart Media Gallery (Photos, Videos & WAV Voice Notes)**
  - Automatic Wi-Fi Direct (`192.168.49.207`) download, clean hardware Wi-Fi teardown (`cmd=39`), and automatic BLE GATT session refresh so the physical shutter button stays armed after every capture.
  - **Photo Analysis:** Auto-describe new photos or ask custom questions on synced photos.
  - **Video Analysis:** Stream full MP4 clips up to 50 MB (or multi-keyframe sequences via `MediaMetadataRetriever`) with Media3 ExoPlayer preview.
  - **WAV Voice Notes:** Download, play, transcribe verbatim, and summarize hardware audio memos.
- **Full Hardware Control & Customizable AI Persona**
  - Confident smart-glasses BLE discovery prompt (*"Smart Glasses Found — Is this your device?"*, hiding unrelated nearby Bluetooth devices), battery/charging telemetry, Wear Detection, Voice Wake (`Hey Neo`), Head-Shake & Fall Detection, LED brightness, Video format/length, Burst shooting, Touchpad gesture mapping, and an optional **Triple-Tap Touchpad → Voice Memo** Bluetooth shortcut.
  - Editable **AI Style & Personality Prompt** presets (`Concise Helper`, `Detailed Narrator`, `Note Taker`, `Language Tutor`) or free-form system prompt editing, plus **Continuous Note Mode** in Setup.

---

## Screenshots

| Assistant & Live Chat | Media Sync & Video/WAV AI | Glasses Controls | AI Setup & Languages |
| :---: | :---: | :---: | :---: |
| ![Assistant](docs/screenshots/01_ai_assistant.png) | ![Media](docs/screenshots/02_media_gallery.png) | ![Glasses](docs/screenshots/03_glasses_control.png) | ![Setup](docs/screenshots/04_ai_setup.png) |

---

## Quick Hardware Reference

| Input | Action |
| :--- | :--- |
| **Shooting Button — Short Press** | Take photo / Stop video recording / Answer or end call |
| **Shooting Button — Hold 1–2s** | Start video recording |
| **Shooting Button — Double Press** | Interrupt active AI response |
| **Shooting Button — Hold 8s** | Reset Bluetooth pairing mode |
| **Temple Touchpad — Swipe Back / Forward** | Increase / Decrease volume |
| **Temple Touchpad — Single / Double / Triple Tap** | Play/Pause · Next track · Previous track (optional: **Voice Memo** toggle) |
| **Temple Arms — Open / Fold** | Power ON / Power OFF |

*(Full step-by-step instructions are in [USER_MANUAL.md](USER_MANUAL.md) and built directly into the app's **Glasses → Glasses Controls & Quick Guide** panel.)*

---

## Building from Source

### Requirements
- Android Studio Jellyfish+ or Gradle `8.7+`
- Android SDK `34` (minSdk `26`, targetSdk `34`) & JDK `17`

### Build & Test Commands
```bash
# Run unit tests (protocol framing, WAV decoder, Opus decoder, locale resolver)
./gradlew testDebugUnitTest

# Build debug APK -> app/build/outputs/apk/debug/Neomix-A-Clearer-View-debug.apk
./gradlew assembleDebug
```

Install onto a connected Android device:
```bash
adb install -r app/build/outputs/apk/debug/Neomix-A-Clearer-View-debug.apk
```

---

## Architecture & Documentation

- **[ARCHITECTURE.md](ARCHITECTURE.md)** — Detailed breakdown of every package, file, BLE GATT flow, Wi-Fi Direct transfer lifecycle, audio routing, and AI pipeline.
- **[USER_MANUAL.md](USER_MANUAL.md)** — End-user setup, hardware controls, troubleshooting, and diagnostics manual.

---

## License

Released under the [MIT License](LICENSE).
