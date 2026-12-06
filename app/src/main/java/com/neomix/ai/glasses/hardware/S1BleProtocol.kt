package com.neomix.ai.glasses.hardware

import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Defines BLE GATT service/characteristic UUIDs, outbound hex command frames, checksum calculation,
 * and inbound packet decoders used to communicate with S1 smart glasses hardware.
 */
object S1BleProtocol {
    val SERVICE_UUID: UUID = UUID.fromString("0000aa12-0000-1000-8000-00805f9b34fb")
    val WRITE_CHAR_UUID: UUID = UUID.fromString("0000aa13-0000-1000-8000-00805f9b34fb")
    val MAIN_NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000aa14-0000-1000-8000-00805f9b34fb")
    val THUMB_NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000aa15-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val VOICE_START_HEX = "ac550003970097"
    const val VOICE_END_HEX = "ac550003990099"
    const val THUMB_LIST_END_HEX = "aa550106"
    const val WIFI_CLOSE_HTTP_QUERY = "?custom=1&cmd=3036"

    object Commands {
        const val QUERY_ALL_STATE = "AB5500034800"
        const val QUERY_BATTERY = "AB5500031700"
        const val QUERY_FIRMWARE_VERSION = "AB5500035500"
        const val QUERY_THUMBNAIL_COUNT = "AB5500034000"

        // Capture & Media actions (verified against S1 firmware protocol)
        const val TRIGGER_TAKE_PHOTO = "AB5500032230"
        const val TRIGGER_AI_CAPTURE = "AB5500032231"
        const val TRIGGER_START_VIDEO = "AB5500032300"
        const val TRIGGER_STOP_VIDEO = "AB5500032400"
        const val TRIGGER_STOP_OPERATION = "AB5500032400"
        const val TRIGGER_START_AUDIO_RECORD = "AB5500033401"
        const val TRIGGER_STOP_AUDIO_RECORD = "AB5500033400"
        const val TRIGGER_AI_VOICE = "ab5500037203"

        // Media & Call Remote Controls
        const val MEDIA_PREV_TRACK = "AB5500033000"
        const val MEDIA_NEXT_TRACK = "AB5500033001"
        const val MEDIA_PAUSE = "AB5500033100"
        const val MEDIA_PLAY = "AB5500033101"
        const val MEDIA_VOL_DOWN = "AB5500033200"
        const val MEDIA_VOL_UP = "AB5500033201"
        const val CALL_HANG_UP = "AB5500033300"
        const val CALL_ANSWER = "AB5500033301"

        // Burst photo count (cmd=54)
        const val BURST_COUNT_1 = "AB5500035401"
        const val BURST_COUNT_2 = "AB5500035402"
        const val BURST_COUNT_3 = "AB5500035403"
        const val BURST_COUNT_4 = "AB5500035404"
        const val BURST_COUNT_5 = "AB5500035405"

        // Wi-Fi P2P mode
        const val ENABLE_WIFI_MODE = "ab5500033931"
        const val TOGGLE_WIFI_MODE = "ab5500033931"

        // AI Recognition state acknowledgements
        const val AI_STATE_IDLE = "ab5500035030"
        const val AI_STATE_ACTIVE = "ab5500035031"
        const val AI_HELPER_OFF = "ab5500037200"
        const val AI_HELPER_ON = "ab5500037203"

        // Language sync (> 1.3.0 firmware)
        const val LANG_ZH = "ab5500036200"
        const val LANG_EN = "ab5500036201"

        // Device maintenance
        const val RESET_DEVICE = "AB5500031400"
        const val CLEAR_CACHE = "AB5500031500"
        const val RESET_GESTURES = "AB5500034300"

        // LED settings (Low / Medium / High)
        const val LED_OFF = "AB5500030130"
        const val LED_LOW = "AB5500030131"
        const val LED_HIGH = "AB5500030132"

        // Sensors & Wellness
        const val WEAR_CHECK_OFF = "AB5500030430"
        const val WEAR_CHECK_ON = "AB5500030431"
        const val VOICE_WAKE_OFF = "AB5500030530"
        const val VOICE_WAKE_ON = "AB5500030531"
        const val SHAKE_DETECT_OFF = "AB5500035800"
        const val SHAKE_DETECT_ON = "AB5500035801"
        const val FALL_DETECT_OFF = "ab5500036600"
        const val FALL_DETECT_ON = "ab5500036601"

        // Sedentary / Long-sit reminder (cmd=12)
        const val SEDENTARY_OFF = "AB5500031200"
        const val SEDENTARY_30M = "AB550003121E"
        const val SEDENTARY_1H = "AB550003123C"
        const val SEDENTARY_2H = "AB5500031278"

        // Video duration presets (cmd=02, seconds in hex)
        const val VIDEO_DURATION_1M = "AB55000402003C"
        const val VIDEO_DURATION_3M = "AB5500040200B4"
        const val VIDEO_DURATION_5M = "AB55000402012C"
        const val VIDEO_DURATION_9M = "AB55000402021C"
        const val VIDEO_DURATION_15M = "AB550004020384"

        // Video aspect ratio & stabilization mode (cmd=35: 30=9:16 vs 31=3:4, 30=Standard vs 31=Sport)
        const val VIDEO_RATIO_9_16_STANDARD = "AB550004353030"
        const val VIDEO_RATIO_9_16_SPORT = "AB550004353031"
        const val VIDEO_RATIO_3_4_STANDARD = "AB550004353130"
        const val VIDEO_RATIO_3_4_SPORT = "AB550004353131"

        // Delete thumbnails
        const val DELETE_THUMBS_ALL = "AB550004443000"
        const val DELETE_THUMBS_SINGLE = "AB550004443001"
    }

    /**
     * Gesture slot command IDs:
     * "07" = Forward Slide, "08" = Back Slide, "09" = Single Tap, "10" = Double Tap, "11" = Triple Tap.
     * Action codes: "30" = Vol Down, "31" = Vol Up, "32" = Answer/End Call, "33" = Prev Track, "34" = Next Track.
     */
    fun buildGestureCommand(slotCmd: String, actionCode: String): String = "AB550003$slotCmd$actionCode"

    /**
     * Builds the S1 real-time clock sync frame (`AB55000859` + 6 decimal-to-hex byte fields: yy MM dd HH mm ss).
     */
    fun buildTimeSyncCommand(
        yearTwoDigits: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int
    ): String {
        val tail = "%02X%02X%02X%02X%02X%02X".format(
            yearTwoDigits.coerceIn(0, 99),
            month.coerceIn(1, 12),
            day.coerceIn(1, 31),
            hour.coerceIn(0, 23),
            minute.coerceIn(0, 59),
            second.coerceIn(0, 59)
        )
        return "AB55000859$tail"
    }

    fun gestureActionLabel(code: String): String = when (code) {
        "30" -> "Volume -"
        "31" -> "Volume +"
        "32" -> "Call / Play"
        "33" -> "Prev Track"
        "34" -> "Next Track"
        else -> "Default ($code)"
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(" ", "").trim()
        require(clean.length % 2 == 0) { "Odd hex length: ${clean.length}" }
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }

    /**
     * S1 outgoing command frames (AB55 <len_hi> <len_lo> <cmd> [args...]) require a trailing
     * 1-byte checksum equal to (sum of bytes from index 4 to end) & 0xFF.
     */
    fun appendCommandChecksum(bytes: ByteArray): ByteArray {
        if (bytes.size <= 4) return bytes
        var sum = 0
        for (i in 4 until bytes.size) {
            sum += bytes[i].toInt() and 0xFF
        }
        return bytes + (sum and 0xFF).toByte()
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    fun parseAsciiFromHexPayload(
        hex: String,
        startCharIndex: Int = 10,
        dropTrailingChecksumBytes: Int = 0
    ): String {
        val endCharIndex = (hex.length - dropTrailingChecksumBytes * 2).coerceAtLeast(startCharIndex)
        if (endCharIndex <= startCharIndex) return ""
        val sub = hex.substring(startCharIndex, endCharIndex)
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < sub.length) {
            val code = sub.substring(i, i + 2).toIntOrNull(16) ?: break
            if (code in 0x20..0x7E) sb.append(code.toChar())
            i += 2
        }
        return sb.toString().trim()
    }

    /**
     * Parses ASCII battery payloads from `cmd=17`, normalizing firmware 1.4.8's `":0"` encoding
     * (`0x3A 0x30`, where `'9' + 1 = ':'`) to `100%` and detecting `:1` / `<n>:0` charging suffix.
     */
    fun parseBatteryAscii(rawAscii: String): Pair<Int?, Boolean> {
        val clean = rawAscii.trim()
        val normalized = when {
            clean == ":0" -> "100"
            clean.startsWith(":0") -> "100" + clean.removePrefix(":0")
            else -> clean
        }
        val charging = normalized.endsWith(":1") || (normalized != "100" && normalized.endsWith(":0"))
        val percent = normalized.substringBefore(":").toIntOrNull()?.coerceIn(0, 100)
        return percent to charging
    }
}

sealed interface S1BleEvent {
    data class BatteryUpdated(val percent: Int, val isCharging: Boolean) : S1BleEvent
    data class FirmwareVersion(val version: String) : S1BleEvent
    data class WifiCredentials(val ssid: String?, val password: String?, val rawHex: String) : S1BleEvent
    data class WifiModeChanged(val enabled: Boolean) : S1BleEvent
    data class ThumbnailCount(val count: Int) : S1BleEvent
    data class VideoDurationUpdated(val label: String) : S1BleEvent
    data class LedModeUpdated(val levelCode: String) : S1BleEvent
    data class WearCheckUpdated(val enabled: Boolean) : S1BleEvent
    data class AiCaptureTriggered(val stateCode: String) : S1BleEvent
    data object VoiceStreamStarted : S1BleEvent
    data class OpusAudioFrame(val opusBytes: ByteArray) : S1BleEvent
    data object VoiceStreamEnded : S1BleEvent
    data class BleJpegCaptured(val jpegBytes: ByteArray) : S1BleEvent
    data class RecordingStopped(val rawHex: String) : S1BleEvent
    data class SensorAlert(val cmd: String, val message: String) : S1BleEvent
    data class RawPacket(val cmd: String, val hex: String) : S1BleEvent
}

/**
 * Reassembles chunked JPEG streams (SOI 0xFF 0xD8 .. EOI 0xFF 0xD9) received over BLE notifications.
 */
class JpegDataAssembler {
    companion object {
        const val MAX_JPEG_BYTES = 2 * 1024 * 1024
    }

    private val startMarker = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val endMarker = byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    private var buffer: ByteArrayOutputStream? = null

    @Synchronized
    fun appendChunk(chunk: ByteArray): ByteArray? {
        if (chunk.isEmpty()) return null

        val activeBuffer = buffer
        if (activeBuffer == null) {
            val startIdx = indexOf(chunk, startMarker)
            if (startIdx < 0) return null
            val initialLen = chunk.size - startIdx
            if (initialLen > MAX_JPEG_BYTES) {
                buffer = null
                return null
            }
            buffer = ByteArrayOutputStream().apply {
                write(chunk, startIdx, initialLen)
            }
        } else {
            if (activeBuffer.size() + chunk.size > MAX_JPEG_BYTES) {
                // Drop unterminated/corrupted frames instead of growing unboundedly in RAM.
                buffer = null
                return null
            }
            activeBuffer.write(chunk)
        }

        val current = buffer?.toByteArray() ?: return null
        val endIdx = indexOf(current, endMarker)
        if (endIdx >= 0) {
            val completeEnd = endIdx + endMarker.size
            val completeImage = current.copyOfRange(0, completeEnd)
            buffer = null
            if (completeEnd < current.size) {
                val remainder = current.copyOfRange(completeEnd, current.size)
                val nextStart = indexOf(remainder, startMarker)
                if (nextStart >= 0) {
                    buffer = ByteArrayOutputStream().apply {
                        write(remainder, nextStart, remainder.size - nextStart)
                    }
                }
            }
            return completeImage
        }
        return null
    }

    @Synchronized
    fun clear() {
        buffer = null
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray): Int {
        if (data.size < pattern.size) return -1
        for (i in 0..(data.size - pattern.size)) {
            var matched = true
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return i
        }
        return -1
    }
}
