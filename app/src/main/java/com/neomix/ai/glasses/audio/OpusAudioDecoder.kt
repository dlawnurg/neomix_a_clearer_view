package com.neomix.ai.glasses.audio

import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import io.github.jaredmdobson.concentus.OpusDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes S1 glasses BLE Opus audio packets (16 kHz, mono, 20 ms / 320 samples per frame)
 * into little-endian 16-bit PCM bytes suitable for AI voice streaming.
 */
class OpusAudioDecoder {

    companion object {
        const val SAMPLE_RATE = 16_000
        const val CHANNELS = 1
        const val FRAME_SAMPLES = 320
        const val ENCODED_FRAME_BYTES = 40
    }

    private var decoder: OpusDecoder = OpusDecoder(SAMPLE_RATE, CHANNELS)
    private var loggedFailureCount = 0
    private var loggedSuccessCount = 0

    @Synchronized
    fun reset() {
        decoder = OpusDecoder(SAMPLE_RATE, CHANNELS)
        loggedFailureCount = 0
        loggedSuccessCount = 0
    }

    @Synchronized
    fun decodePacketToPcm16(opusBytes: ByteArray): ByteArray {
        if (opusBytes.isEmpty()) return ByteArray(0)

        val chunks: List<ByteArray> = if (opusBytes.size > ENCODED_FRAME_BYTES && opusBytes.size % ENCODED_FRAME_BYTES == 0) {
            opusBytes.toList().chunked(ENCODED_FRAME_BYTES).map { it.toByteArray() }
        } else {
            listOf(opusBytes)
        }

        val pcmShorts = ShortArray(FRAME_SAMPLES * CHANNELS)
        val out = ByteBuffer.allocate(chunks.size * FRAME_SAMPLES * 2).order(ByteOrder.LITTLE_ENDIAN)

        for (chunk in chunks) {
            val decodedSamples = runCatching {
                decoder.decode(chunk, 0, chunk.size, pcmShorts, 0, FRAME_SAMPLES, false)
            }.onFailure { err ->
                loggedFailureCount++
                if (loggedFailureCount <= 5) {
                    DebugLogger.e(LogCategory.OPUS, "Opus decode error on ${chunk.size}B chunk", err)
                }
            }.getOrDefault(0)

            if (decodedSamples > 0) {
                loggedSuccessCount++
                if (loggedSuccessCount == 1) {
                    DebugLogger.i(LogCategory.OPUS, "First Opus chunk decoded OK: ${chunk.size}B -> $decodedSamples samples")
                }
            }
            for (i in 0 until decodedSamples) {
                out.putShort(pcmShorts[i])
            }
        }

        val result = ByteArray(out.position())
        out.flip()
        out.get(result)
        return result
    }
}
