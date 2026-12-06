package com.neomix.ai.glasses

import com.neomix.ai.glasses.audio.BluetoothAudioRouter
import com.neomix.ai.glasses.audio.OpusAudioDecoder
import com.neomix.ai.glasses.audio.WavAudioUtils
import com.neomix.ai.glasses.data.AppSettings
import com.neomix.ai.glasses.hardware.JpegDataAssembler
import com.neomix.ai.glasses.hardware.S1BleProtocol
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class S1BleProtocolTest {

    @Test
    fun hexRoundTripAndAsciiParse() {
        val bytes = S1BleProtocol.hexToBytes("AB5500031700")
        assertEquals("ab5500031700", S1BleProtocol.bytesToHex(bytes))

        val batteryHex = "aa5500071738353a31" // "85:1"
        assertEquals("85:1", S1BleProtocol.parseAsciiFromHexPayload(batteryHex))
        assertEquals(85 to true, S1BleProtocol.parseBatteryAscii("85:1"))
        assertEquals(100 to false, S1BleProtocol.parseBatteryAscii(":0"))
        assertEquals(100 to true, S1BleProtocol.parseBatteryAscii(":0:1"))
        assertEquals(58 to true, S1BleProtocol.parseBatteryAscii("58:0"))

        // cmd=25 Wi-Fi SSID with trailing 1-byte checksum (e.g., 0x41 = 'A')
        val wifiHex = "aa55000b2553315f415041"
        assertEquals("S1_AP", S1BleProtocol.parseAsciiFromHexPayload(wifiHex, 10, dropTrailingChecksumBytes = 1))

        // Outgoing command checksum verification (sum of bytes from index 4..end & 0xFF)
        val wifiCmd = S1BleProtocol.appendCommandChecksum(S1BleProtocol.hexToBytes(S1BleProtocol.Commands.TOGGLE_WIFI_MODE))
        assertEquals("ab55000339316a", S1BleProtocol.bytesToHex(wifiCmd))
        assertEquals("?custom=1&cmd=3036", S1BleProtocol.WIFI_CLOSE_HTTP_QUERY)

        val videoModeCmd = S1BleProtocol.appendCommandChecksum(S1BleProtocol.hexToBytes("AB550004353131"))
        assertEquals("ab55000435313197", S1BleProtocol.bytesToHex(videoModeCmd))

        // Verified capture, gesture, and time-sync frames
        val photoCmd = S1BleProtocol.appendCommandChecksum(S1BleProtocol.hexToBytes(S1BleProtocol.Commands.TRIGGER_TAKE_PHOTO))
        assertEquals("ab550003223052", S1BleProtocol.bytesToHex(photoCmd))

        val videoStartCmd = S1BleProtocol.appendCommandChecksum(S1BleProtocol.hexToBytes(S1BleProtocol.Commands.TRIGGER_START_VIDEO))
        assertEquals("ab550003230023", S1BleProtocol.bytesToHex(videoStartCmd))

        val gestureCmd = S1BleProtocol.appendCommandChecksum(
            S1BleProtocol.hexToBytes(S1BleProtocol.buildGestureCommand("07", "31"))
        )
        assertEquals("ab550003073138", S1BleProtocol.bytesToHex(gestureCmd))

        val timeHex = S1BleProtocol.buildTimeSyncCommand(26, 12, 6, 3, 55, 10)
        assertEquals("AB550008591A0C0603370A", timeHex)
        val timeWithCsum = S1BleProtocol.appendCommandChecksum(S1BleProtocol.hexToBytes(timeHex))
        assertEquals("ab550008591a0c0603370ac9", S1BleProtocol.bytesToHex(timeWithCsum))
    }

    @Test
    fun jpegAssemblerReconstructsMultiChunkImage() {
        val assembler = JpegDataAssembler()
        val chunk1 = byteArrayOf(0x00, 0x01, 0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22)
        val chunk2 = byteArrayOf(0x33, 0x44)
        val chunk3 = byteArrayOf(0x55, 0xFF.toByte(), 0xD9.toByte(), 0x99.toByte())

        assertNull(assembler.appendChunk(chunk1))
        assertNull(assembler.appendChunk(chunk2))
        val assembled = assembler.appendChunk(chunk3)
        assertNotNull(assembled)
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0x33, 0x44, 0x55, 0xFF.toByte(), 0xD9.toByte()),
            assembled
        )
    }

    @Test
    fun opusDecoderDecodes16kHzMonoFrame() {
        val encoder = OpusEncoder(OpusAudioDecoder.SAMPLE_RATE, OpusAudioDecoder.CHANNELS, OpusApplication.OPUS_APPLICATION_VOIP)
        encoder.bitrate = 16_000
        val pcmIn = ShortArray(OpusAudioDecoder.FRAME_SAMPLES) { idx -> (idx * 20).toShort() }
        val encoded = ByteArray(128)
        val len = encoder.encode(pcmIn, 0, OpusAudioDecoder.FRAME_SAMPLES, encoded, 0, encoded.size)
        assertTrue(len > 0)

        val decoder = OpusAudioDecoder()
        val pcmOut = decoder.decodePacketToPcm16(encoded.copyOf(len))
        assertEquals(OpusAudioDecoder.FRAME_SAMPLES * 2, pcmOut.size)
    }

    @Test
    fun wavAudioUtilsParsesStereoPcmWavWithMetadataChunkAndResamples() {
        assertEquals("audio/wav", WavAudioUtils.inferAudioMimeType("REC0001.WAV"))
        assertEquals("audio/mp3", WavAudioUtils.inferAudioMimeType("note.mp3"))

        // Build stereo 8kHz PCM16 WAV containing an extra LIST chunk before data
        val frames = 8
        val dataBytes = frames * 4
        val listPayload = byteArrayOf(1, 2, 3, 4)
        val totalRiff = 4 + (8 + 16) + (8 + listPayload.size) + (8 + dataBytes)
        val wav = ByteBuffer.allocate(8 + totalRiff).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(totalRiff)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(2) // stereo
            putInt(8_000)
            putInt(32_000)
            putShort(4)
            putShort(16)
            put("LIST".toByteArray())
            putInt(listPayload.size)
            put(listPayload)
            put("data".toByteArray())
            putInt(dataBytes)
            for (i in 0 until frames) {
                putShort(1000.toShort())
                putShort(3000.toShort()) // mono avg = 2000
            }
        }.array()

        val decoded = WavAudioUtils.parseWavToMonoPcm16(wav, targetSampleRate = 16_000)
        assertNotNull(decoded)
        assertEquals(16_000, decoded!!.sampleRate)
        assertEquals(frames * 2 * 2, decoded.pcm16Mono.size) // 2x resampled mono 16-bit
        val firstSample = ByteBuffer.wrap(decoded.pcm16Mono).order(ByteOrder.LITTLE_ENDIAN).getShort(0).toInt()
        assertEquals(2000, firstSample)
    }

    @Test
    fun feedbackLanguageResolvesCorrectTtsLocales() {
        assertEquals("hu", BluetoothAudioRouter.resolveLocaleForLanguage("Hungarian").language)
        assertEquals("hu", BluetoothAudioRouter.resolveLocaleForLanguage("Magyar").language)
        assertEquals("de", BluetoothAudioRouter.resolveLocaleForLanguage("Deutsch").language)
        assertEquals("en", BluetoothAudioRouter.resolveLocaleForLanguage("English").language)
        assertEquals("es", BluetoothAudioRouter.resolveLocaleForLanguage("Español").language)
    }

    @Test
    fun secretRedactionMasksApiKeysAndSettingsToString() {
        val sample = AppSettings(
            geminiApiKey = "AIzaSyDummySecretValue123456",
            openAiApiKey = "sk-proj-dummysecretvalue123456",
            customApiKey = "secret-custom-token"
        )
        val rendered = sample.toString()
        assertTrue(!rendered.contains("AIzaSyDummy"))
        assertTrue(!rendered.contains("sk-proj-dummy"))
        assertTrue(!rendered.contains("secret-custom-token"))

        val redacted = DebugLogger.redact(
            "URL ?key=AIzaSyDummySecretValue123456 Authorization: Bearer sk-proj-dummysecretvalue123456 password=MyWifiSecret01"
        )
        assertTrue(!redacted.contains("AIzaSyDummy"))
        assertTrue(!redacted.contains("sk-proj-dummy"))
        assertTrue(!redacted.contains("MyWifiSecret01"))
    }

    @Test
    fun jpegAssemblerDropsOversizedUnterminatedStream() {
        val assembler = JpegDataAssembler()
        val soiChunk = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(64)
        assertNull(assembler.appendChunk(soiChunk))

        val hugeChunk = ByteArray(JpegDataAssembler.MAX_JPEG_BYTES)
        assertNull(assembler.appendChunk(hugeChunk))

        val valid = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte())
        val recovered = assembler.appendChunk(valid)
        assertNotNull(recovered)
        assertArrayEquals(valid, recovered)
    }

    @Test
    fun wavEncodeAndDecodeRoundTripPreservesPcmSamples() {
        val pcm = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(1234.toShort())
            putShort((-2345).toShort())
            putShort(32000.toShort())
            putShort(0.toShort())
        }.array()
        val wav = WavAudioUtils.encodeMonoPcm16ToWav(pcm, sampleRate = 16_000)
        assertEquals(44 + pcm.size, wav.size)
        val decoded = WavAudioUtils.parseWavToMonoPcm16(wav, targetSampleRate = 16_000)
        assertNotNull(decoded)
        assertEquals(16_000, decoded!!.sampleRate)
        assertArrayEquals(pcm, decoded.pcm16Mono)
    }

    @Test
    fun debugLoggerExportFiltersErrorsAndWarningsOnly() {
        DebugLogger.clear()
        DebugLogger.i(LogCategory.BLE, "Info line")
        DebugLogger.w(LogCategory.WIFI, "Warn line")
        DebugLogger.e(LogCategory.AI, "Error line")

        val filtered = DebugLogger.exportText(onlyErrorsAndWarnings = true)
        assertTrue(!filtered.contains("Info line"))
        assertTrue(filtered.contains("Warn line"))
        assertTrue(filtered.contains("Error line"))
        DebugLogger.clear()
    }
}
