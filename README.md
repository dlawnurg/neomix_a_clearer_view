# Neomix - A Clearer View

**Neomix - A Clearer View** is an independent, open-source Android companion app built with Kotlin and Jetpack Compose for S1-series smart AI eyeglasses. It unifies direct BLE hardware control, Wi-Fi Direct media sync, Bluetooth A2DP/SCO voice routing, and real-time multimodal AI (vision, voice conversation, `.wav` memo transcription, and `.mp4` video + audio-track analysis) in a clean dark Material 3 interface.

---

## Why This Exists (The Story)

Like many others who bought these smart glasses, I wanted the everyday experience to live up to the hardware's promise. Instead, I was left disappointed by the original companion software—especially its limitations around AI providers, languages, media workflows, and reliability—and after waiting a long time for meaningful updates that never seemed to arrive, I decided to build an in-between solution myself.

I am not a professional programmer, so I took my time, tested obsessively on real hardware, and leaned on modern AI coding tools to create a companion app that actually solves the day-to-day pain points. This project is meant as a practical community bridge—nothing more, nothing less. **If the original manufacturer eventually ships an official update that fixes everything and outperforms this app, I will happily step back and switch to their software.** Until then, please feel free to use, test, fork, and improve this app.

---

## Screenshots (Live Hardware Captures)

| Assistant | Media Gallery | Glasses Hub | AI Setup | Live Logs |
| :---: | :---: | :---: | :---: | :---: |
| ![Assistant](docs/screenshots/01_assistant.png) | ![Media](docs/screenshots/02_media.png) | ![Glasses](docs/screenshots/03_glasses.png) | ![Setup](docs/screenshots/04_setup.png) | ![Logs](docs/screenshots/05_logs.png) |

*(Device identifiers, MAC addresses, P2P suffixes, and personal photo previews are intentionally blurred in the public screenshots.)*

---

## Prebuilt APK

A signed debug build compiled directly from the latest `main` commit is included in the repository:

- **[Download `Neomix-A-Clearer-View-debug.apk`](releases/Neomix-A-Clearer-View-debug.apk)**

Install on an Android phone with USB debugging enabled:
```bash
adb install -r releases/Neomix-A-Clearer-View-debug.apk
```

---

## Comparison: Original App vs. Neomix - A Clearer View

| Area | Original Stock Software | Neomix - A Clearer View (Additional & Improved Functions) |
| :--- | :--- | :--- |
| **AI Backends** | Tied to vendor-managed AI service with minimal control | **Bring Your Own AI**: switch freely between **Google Gemini Live**, **OpenAI Realtime**, or any **Custom / Self-Hosted OpenAI-Compatible** endpoint (`/audio/transcriptions`, `/chat/completions`, `/audio/speech`). |
| **Assistant Personality & Chat Behavior** | Fixed default assistant behavior | Editable **AI Style & Personality Prompt** with presets (**Concise Helper**, **Detailed Narrator**, **Note Taker**, **Language Tutor**), free-text customization (e.g., humorous, brief, technical), and **Continuous Note Mode** for structured hands-free bullet notes. |
| **Language Support & Voice Replies** | Fixed or limited built-in languages | Presets including **Auto**, **English**, **Hungarian**, **Deutsch**, **Español**, **Français**, **Italiano**, **Português**, **中文**, **日本語**, plus **free-text entry for any language**. Video and WAV analyses are spoken back natively in your chosen language (with locale-matched Android TTS fallback). |
| **Photo Workflow** | Manual capture/view; physical shutter lockups on some firmware revisions after Wi-Fi sync | **Auto-sync & auto-describe** new captures over Wi-Fi Direct (`192.168.49.207`), **Ask Vision** quick AI capture, plus automated Wi-Fi teardown (`cmd=39` state check + HTTP pool eviction + clean GATT refresh) so the **physical shutter button remains armed** across consecutive shots. |
| **Video Analysis (Visuals + Audio)** | Playback/download only | Inline **Media3 ExoPlayer** playback plus multimodal AI analysis of **both the video visuals and the extracted audio track** (`MediaExtractor` + `MediaCodec` PCM/WAV extraction for Gemini inline/Files API/keyframe fallback, and Whisper transcription for OpenAI/Custom). |
| **Voice Memos (`.wav`)** | Basic local file playback | Play hardware `.wav` recordings directly, or tap to **transcribe verbatim and summarize** key points & action items in your selected language. Includes an optional **Triple-Tap Touchpad → Voice Memo** Bluetooth media-button shortcut. |
| **Bluetooth Pairing & Hardware Controls** | Cluttered generic BLE lists; limited diagnostics | Confident *"Smart Glasses Found — Is this your device?"* card hiding unrelated devices, live battery & charging telemetry, accurate firmware `1.4.8` video aspect presets (`9:16` / `3:4` Standard & Sport), duration, burst count, LED brightness, Wear Check, Voice Wake (`Hey Neo`), Head-Shake & Fall Detection, gesture remapping, clock sync, and an **in-app quick manual**. |
| **Privacy, Security & Diagnostics** | Closed-source black box | **100% open source**, zero vendor telemetry: API keys encrypted in Android Keystore AES-256-GCM, header-based Gemini REST auth (`x-goog-api-key`), immediate `DELETE` cleanup of temporary Gemini Files API uploads, path-traversal-safe atomic downloads, automatic key/password redaction, and a live filterable `BLE / OPUS / AUDIO / AI / WIFI` log console. |

---

## Detailed Breakdown of All Features (5-Tab Interface)

> **What's new:** AI models are now picked from a **built-in per-category catalog** (Vision / Chat / Audio / Video dropdowns per provider, budget models tagged and listed first, with a `Custom…` free-text fallback) — you only enter your API key. Also fixed: Wi-Fi transfers and post-capture downloads no longer fail until a glasses reboot (BLE cmd=39 toggle-parity drift is now self-correcting against the glasses' verified state).

### 1. Assistant Tab
- **Live Status Header:** Connected device indicator, firmware version (`FW 1.4.8`), live battery percentage chip, Bluetooth audio route readout (`Glasses BT` / phone fallback), active feedback language pill, and active AI provider badge.
- **Voice & Vision Controls:** **Ask Vision** (captures via glasses and pairs with your voice/prompt), **Voice Talk** (phone/BT mic conversation), plus one-tap **Photo**, **Video**, **Memo**, and **Sync** buttons.
- **Session Controls & Chat:** Active connection state (`AI READY`, `THINKING`, etc.) with **Stop Audio**, **Reconnect/Refresh**, and **Clear Chat** buttons, alongside a multimodal chat timeline supporting follow-up questions on photos, videos, and audio notes.

### 2. Media Tab
- **Phone & Glasses Dual Views:** Browse synced local files (`Phone`) and remote files still on the glasses (`Glasses`).
- **Wi-Fi Direct Sync:** One-tap P2P discovery & HTTP transfer (`192.168.49.207`), manual credential fallback if needed, safe atomic `.part` downloads, and remote file deletion.
- **Built-In Player & AI Dispatch:** Preview photos, stream `.mp4` videos or `.wav` memos inline with Media3 ExoPlayer, and send any item straight to the active AI model with one tap.

### 3. Glasses Tab
- **Smart BLE Discovery:** Surfaces your Neomix smart glasses cleanly and hides noisy unrelated Bluetooth peripherals, with optional auto-reconnect on launch and saved-device management.
- **Remote Capture & Audio Deck:** Software shutter buttons (`Take Photo`, `AI Snap`, `Start Video`, `Voice Memo`) plus playback and call remote controls (volume, previous/next track, play/pause).
- **Hardware & Sensor Settings:** Clock sync, Video Format (`9:16 Standard`, `9:16 Sport`, `3:4 Standard`, `3:4 Sport`), Video Clip Length (`1min`–`15min`), Burst Count (`1`–`5`), LED Brightness (`Off`, `Low`, `High`), Wear Detection, Voice Wake, Head-Shake & Fall Detection, Sedentary Reminder, Touchpad Gesture Assignment, Triple-Tap Voice Memo shortcut toggle, and the built-in Hardware Quick Reference card.

### 4. Setup Tab
- **AI Provider Switcher:** Configure **Gemini Live**, **OpenAI Realtime**, or a **Custom / OpenAI-Compatible** base URL + STT/Vision/TTS models, with masked API key fields and visibility toggle.
- **AI Style & Personality Prompt:** Choose a preset chip or write custom instructions directly; edits auto-save when switching tabs and apply deterministically via **Apply & Connect AI Session**.
- **Feedback Language & Automation:** Select a preset language or enter any custom language, and toggle Continuous Note Mode, auto-download/describe new captures, BLE AI Snap auto-analysis, gallery photo auto-analysis, auto WAV transcription, and audio playback routing (`Glasses BT` with phone speaker fallback).

### 5. Logs Tab
- **Live Debug Console:** Circular buffer of up to 600 timestamped entries filterable by category (`ALL`, `BLE`, `OPUS`, `AUDIO`, `AI`, `WIFI`) with **Copy All** and **Clear** actions. API keys, bearer tokens, and passwords are automatically masked.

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

*(Full step-by-step instructions are in [USER_MANUAL.md](USER_MANUAL.md) and built directly into the app's **Glasses → Quick Guide** card.)*

---

## Building from Source

### Requirements
- Android Studio Jellyfish+ or Gradle `8.7+`
- Android SDK `34` (`minSdk 26`, `targetSdk 34`) & JDK `17`

### Build & Test Commands
```bash
# Run unit tests (protocol framing, WAV encode/decode, Opus decoder, redaction, locale resolution)
gradle testDebugUnitTest --no-daemon

# Build debug APK -> app/build/outputs/apk/debug/Neomix-A-Clearer-View-debug.apk
gradle assembleDebug --no-daemon
```

*(Note: `./gradlew` is replaced by system/action `gradle 8.7` in this repo; CI runs via [`.github/workflows/android-ci.yml`](.github/workflows/android-ci.yml).)*

---

## Architecture & Documentation

- **[ARCHITECTURE.md](ARCHITECTURE.md)** — Detailed breakdown of every package, file, BLE GATT flow, Wi-Fi Direct transfer lifecycle, audio routing, and AI pipeline.
- **[USER_MANUAL.md](USER_MANUAL.md)** — End-user setup, hardware controls, troubleshooting, and diagnostics manual.
- **[SECURITY.md](SECURITY.md)** — Security controls, local Keystore credential encryption, API key handling, and media download safeguards.

---

## License

Released under the [MIT License](LICENSE).
