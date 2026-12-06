package com.neomix.ai.glasses.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure Kotlin helper for inspecting and normalizing `.wav` recordings from smart glasses.
 */
object WavAudioUtils {

    data class DecodedPcm(
        val pcm16Mono: ByteArray,
        val sampleRate: Int
    )

    fun inferAudioMimeType(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "wav" -> "audio/wav"
            "mp3" -> "audio/mp3"
            "opus", "ogg" -> "audio/ogg"
            "aac", "m4a" -> "audio/mp4"
            else -> "audio/wav"
        }
    }

    /**
     * Parses uncompressed PCM `.wav` bytes into 16-bit little-endian mono PCM and optionally
     * resamples it to [targetSampleRate]. Returns null for non-PCM / compressed audio files.
     */
    fun parseWavToMonoPcm16(wavBytes: ByteArray, targetSampleRate: Int? = null): DecodedPcm? {
        if (wavBytes.size < 44) return null
        if (String(wavBytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(wavBytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null

        val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var audioFormat = -1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataStart = -1
        var dataSize = 0

        while (offset + 8 <= wavBytes.size) {
            val chunkId = String(wavBytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = buf.getInt(offset + 4).coerceAtLeast(0)
            val payloadStart = offset + 8
            val available = (wavBytes.size - payloadStart).coerceAtLeast(0)
            val safeSize = chunkSize.coerceAtMost(available)

            when (chunkId) {
                "fmt " -> if (safeSize >= 16) {
                    audioFormat = buf.getShort(payloadStart).toInt() and 0xFFFF
                    channels = buf.getShort(payloadStart + 2).toInt() and 0xFFFF
                    sampleRate = buf.getInt(payloadStart + 4)
                    bitsPerSample = buf.getShort(payloadStart + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataStart = payloadStart
                    dataSize = safeSize
                }
            }

            // RIFF chunks are word-aligned (padded to even byte boundary)
            val step = 8 + safeSize + (safeSize and 1)
            if (step <= 8) break
            offset += step
        }

        if (audioFormat != 1 || channels <= 0 || sampleRate <= 0 || dataStart < 0 || dataSize <= 0) {
            return null
        }

        val monoPcm = when (bitsPerSample) {
            16 -> extractMonoFromPcm16(wavBytes, dataStart, dataSize, channels)
            8 -> extractMonoFromPcm8(wavBytes, dataStart, dataSize, channels)
            else -> return null
        }

        if (monoPcm.isEmpty()) return null
        return if (targetSampleRate != null && targetSampleRate != sampleRate) {
            DecodedPcm(resamplePcm16(monoPcm, sampleRate, targetSampleRate), targetSampleRate)
        } else {
            DecodedPcm(monoPcm, sampleRate)
        }
    }

    private fun extractMonoFromPcm16(bytes: ByteArray, start: Int, size: Int, channels: Int): ByteArray {
        val frameBytes = channels * 2
        val frames = size / frameBytes
        if (frames <= 0) return ByteArray(0)
        if (channels == 1) return bytes.copyOfRange(start, start + frames * 2)

        val out = ByteArray(frames * 2)
        val inBuf = ByteBuffer.wrap(bytes, start, frames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            var sum = 0
            for (ch in 0 until channels) {
                sum += inBuf.getShort().toInt()
            }
            outBuf.putShort((sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        return out
    }

    private fun extractMonoFromPcm8(bytes: ByteArray, start: Int, size: Int, channels: Int): ByteArray {
        val frames = size / channels
        if (frames <= 0) return ByteArray(0)
        val out = ByteArray(frames * 2)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            var sum = 0
            val base = start + i * channels
            for (ch in 0 until channels) {
                val u8 = bytes[base + ch].toInt() and 0xFF
                sum += (u8 - 128) shl 8
            }
            outBuf.putShort((sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        return out
    }

    fun resamplePcm16(pcm: ByteArray, srcRate: Int, dstRate: Int): ByteArray {
        if (srcRate == dstRate || pcm.size < 4 || srcRate <= 0 || dstRate <= 0) return pcm
        val srcSamples = pcm.size / 2
        val dstSamples = ((srcSamples.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val inBuf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val outBytes = ByteArray(dstSamples * 2)
        val outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        for (i in 0 until dstSamples) {
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, srcSamples - 1)
            val next = (idx + 1).coerceIn(0, srcSamples - 1)
            val frac = pos - idx
            val s0 = inBuf.getShort(idx * 2).toInt()
            val s1 = inBuf.getShort(next * 2).toInt()
            val interp = (s0 + ((s1 - s0) * frac)).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            outBuf.putShort(interp.toShort())
        }
        return outBytes
    }
}
