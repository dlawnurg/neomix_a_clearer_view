# Security & Privacy Policy

## Supported Versions

Only the latest state on the `main` branch of **Neomix - A Clearer View** receives security updates.

## Security & Privacy Architecture

This companion app runs locally on Android (`minSdk 26`, `targetSdk 34`) without any backend relay or telemetry server:

- **Credential Storage:** API keys (`Gemini`, `OpenAI`, `Custom`) are encrypted at rest inside `DataStore` using an Android Keystore AES-256-GCM key (`SecretBox` in `SettingsRepository`).
- **Header-Based API Authentication:** Gemini REST and Files API requests send credentials in the `x-goog-api-key` HTTP header rather than query parameters.
- **Transient Cloud Uploads:** Videos sent through the Gemini Files API are deleted immediately after inference inside a `finally` block so private media does not persist on remote storage.
- **Log Redaction:** `DebugLogger` strips `AIza...` keys, `sk-...` tokens, `Bearer` credentials, `?key=` parameters, and `password=`/`pwd=` fields before displaying or exporting diagnostics. `AppSettings.toString()` masks all secret fields.
- **Backup Disabled:** `android:allowBackup="false"` prevents cloud ADB backups from copying app data or preferences.
- **Scoped Cleartext Policy:** `network_security_config.xml` enforces HTTPS globally and permits plaintext HTTP only for the local glasses P2P/hotspot endpoints (`192.168.49.207`, `192.168.49.1`, `192.168.43.1`, `192.168.1.1`) and localhost.
- **Safe Media Downloads:** `S1WifiMediaClient` disables HTTP redirects, sanitizes filenames against path traversal, verifies canonical destination paths inside private storage, streams through `.part` temp files, and enforces download size limits (`500 MB` video cap, `25 MB` photo/audio cap).
- **Bounded BLE Buffers:** `JpegDataAssembler` drops corrupted/unterminated BLE JPEG streams exceeding `2 MB` to prevent unbounded heap allocation.
- **Minimal Bluetooth Permissions:** `BLUETOOTH_SCAN` declares `android:usesPermissionFlags="neverForLocation"`, and unnecessary `BLUETOOTH_ADVERTISE` is omitted.

## Reporting a Vulnerability

Please do not open public issues with exploit details, private logs containing MAC addresses/SSIDs, or personal API keys. Report suspected security or privacy bugs privately to the repository maintainer with steps to reproduce.
