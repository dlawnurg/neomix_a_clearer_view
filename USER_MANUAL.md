# Neomix - A Clearer View — User Manual

---

## 1. Overview

**Neomix - A Clearer View** is an Android companion app (`minSdk 26`, `targetSdk 34`) for S1-series smart AI eyeglasses. It unifies BLE hardware management, Wi-Fi Direct media transfers, Bluetooth audio routing, and multimodal AI across three configurable backends:

- **Google Gemini Live API** (real-time speech + vision WebSocket, plus multimodal video & WAV audio note understanding)
- **OpenAI Realtime API** (real-time 24 kHz audio + image/keyframe vision + Whisper STT)
- **Custom / OpenAI-Compatible Pipeline** (custom base URL for local or cloud STT + Vision LLM + TTS)

---

## 2. Installation & Permissions

Install `app/build/outputs/apk/debug/Neomix-A-Clearer-View-debug.apk`:
```bash
adb install -r app/build/outputs/apk/debug/Neomix-A-Clearer-View-debug.apk
```

On first launch, approve the runtime permissions:
- **Nearby Devices / Bluetooth (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`)**
- **Location / Nearby Wi-Fi Devices (`ACCESS_FINE_LOCATION`, `NEARBY_WIFI_DEVICES`)**
- **Microphone (`RECORD_AUDIO`)**
- **Notifications (`POST_NOTIFICATIONS`)**

---

## 3. First-Time Setup

1. **Pair Glasses Bluetooth Audio** in **Android Settings → Bluetooth** so spoken AI replies play through the glasses speakers.
2. **Pair BLE Control Link** on the **Glasses** tab → tap **Scan** → confirm the **"Smart Glasses Found — Is this your device?"** prompt (`Yes, Connect`). *(Unrelated nearby Bluetooth devices stay hidden unless you choose to expand them.)*
3. **Configure AI & Feedback Language** on the **Setup** tab:
   - Enter your **Gemini API Key** (or OpenAI / Custom API details).
   - Pick a **Feedback Language** preset (e.g., **English**, **Hungarian**, **Deutsch**, **Español**, etc.) or type any custom language and tap **Save**.
   - Optionally customize **AI Style & Personality Prompt** via quick chips (`Concise Helper`, `Detailed Narrator`, `Note Taker`, `Language Tutor`) or free-text editing and tap **Save AI Style**.
   - Tap **Apply & Connect AI Session**.

---

## 4. Physical Glasses Controls & Touchpad Gestures

- **Shooting Button (Physical Key):**
  - **Single short press:** Take photo / Stop video recording / Answer or end call
  - **Press & hold 1–2s:** Start video recording (white status light on; front privacy light flashes)
  - **Double press:** Interrupt AI voice response
  - **Press & hold 8s:** Reset Bluetooth / enter pairing mode
- **Right Temple Touchpad:**
  - **Swipe backward:** Increase speaker volume
  - **Swipe forward:** Decrease speaker volume
  - **Single tap:** Play / Pause music or Answer / End call
  - **Double tap:** Next track
  - **Triple tap:** Previous track *(optional: enable **Triple-Tap Touchpad Starts Voice Memo** on the Glasses tab to start/stop `.wav` memos with a triple-tap)*
- **Voice Commands (`Hey Neo` / `Hi Neo`, when enabled on Glasses tab):**
  - Photos: `"Hi Neo, Photo"` or `"Two / Three / Four / Five in a row"`
  - Video & Notes: `"Hi Neo, Video / Stop"` · `"Hi Neo, Audio / Stop"`
  - Media & Volume: `"Hi Neo, Increase volume / Turn down volume / Play / Pause / Next track"`
- **Wearing Detection (`cmd=04`):**
  - When ON, removing the glasses pauses physical buttons and audio. Turn **Wear Detection Sensor OFF** on the **Glasses** tab if you want to trigger the physical shutter button while holding the glasses in your hand.

---

## 5. Taking Notes, Transcribing WAVs & Analyzing Videos

- **AI Continuous Note Mode:** Enable **Continuous Note Mode (AI)** in **Setup** and use **`Voice Talk`** to dictate continuously while AI organizes structured bullet points.
- **WAV Audio Memos:** Tap **`Memo`** on **Assistant** or **Glasses** (or enable **Triple-Tap Touchpad Starts Voice Memo**) to record `.wav` audio files onto the glasses. Sync via **Media**, then tap any `.wav` card to play, transcribe verbatim, and hear the summary in your chosen feedback language.
- **Video Analysis:** Sync `.mp4`/`.mov` videos in the **Media** tab, tap the video card (or the AI sparkle button), preview with the built-in Media3 player, and tap **Analyze Video**. Clips up to 50 MB on Gemini upload visuals + audio natively; larger clips or other providers sample evenly spaced keyframes.

---

## 6. Troubleshooting & Diagnostics

Open the **Logs** tab and tap **Copy Diagnostics** to inspect live BLE packets, Wi-Fi Direct group status, audio routing (`t=7` SCO / `t=8` A2DP), and AI WebSocket events.
