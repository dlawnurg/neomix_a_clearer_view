package com.neomix.ai.glasses.hardware

import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.neomix.ai.glasses.audio.WavAudioUtils
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * Extracts evenly-spaced JPEG keyframes and duration metadata from local smart-glasses videos.
 */
object VideoFrameExtractor {

    data class ExtractedVideo(
        val durationMs: Long,
        val frames: List<ByteArray>,
        val audioWavBytes: ByteArray = ByteArray(0)
    )

    fun extractKeyframes(
        videoFile: File,
        maxFrames: Int = 5,
        maxDim: Int = 1024
    ): ExtractedVideo {
        if (!videoFile.exists()) return ExtractedVideo(0L, emptyList())
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L

            val count = maxFrames.coerceIn(1, 8)
            val frames = ArrayList<ByteArray>(count)
            for (i in 0 until count) {
                val timeUs = if (durationMs > 500L && count > 1) {
                    val frac = (i + 0.5) / count.toDouble()
                    ((durationMs * frac) * 1000.0).toLong()
                } else {
                    0L
                }
                val bmp = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: continue
                val jpeg = compressBitmap(bmp, maxDim)
                bmp.recycle()
                if (jpeg.isNotEmpty()) frames.add(jpeg)
            }
            val audioWav = extractAudioWav(videoFile)
            DebugLogger.i(
                LogCategory.AI,
                "Extracted ${frames.size} keyframes and ${audioWav.size}B audio WAV from ${videoFile.name} (duration=${durationMs}ms)"
            )
            ExtractedVideo(durationMs, frames, audioWav)
        } catch (t: Throwable) {
            DebugLogger.w(LogCategory.AI, "Video frame extraction failed for ${videoFile.name}: ${t.message}")
            ExtractedVideo(0L, emptyList(), extractAudioWav(videoFile))
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Decodes the first audio track of [videoFile] using [MediaExtractor] and [MediaCodec]
     * into a compact 16 kHz mono PCM16 `.wav` byte array so AI models can analyze spoken
     * dialogue and ambient sounds alongside visual frames.
     */
    fun extractAudioWav(
        videoFile: File,
        maxDurationMs: Long = 90_000L,
        targetSampleRate: Int = 16_000
    ): ByteArray {
        if (!videoFile.exists()) return ByteArray(0)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(videoFile.absolutePath)
            var audioTrackIdx = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/", ignoreCase = true)) {
                    audioTrackIdx = i
                    trackFormat = fmt
                    break
                }
            }
            val fmt = trackFormat ?: return ByteArray(0)
            val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
            extractor.selectTrack(audioTrackIdx)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            var sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else targetSampleRate
            var channelCount = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
            var bitsPerSample = if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) && fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_8BIT) 8 else 16

            val rawPcmOut = ByteArrayOutputStream()
            val maxDurationUs = maxDurationMs * 1_000L
            val maxRawBytes = 12 * 1024 * 1024 // safety cap for decoded PCM
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone && rawPcmOut.size() < maxRawBytes) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf: ByteBuffer? = codec.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        val samplePtsUs = extractor.sampleTime
                        if (sampleSize < 0 || samplePtsUs > maxDurationUs) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, samplePtsUs, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            bitsPerSample = if (outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_8BIT) 8 else 16
                        }
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null) {
                                val chunk = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.get(chunk)
                                rawPcmOut.write(chunk)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            val rawPcm = rawPcmOut.toByteArray()
            if (rawPcm.isEmpty()) return ByteArray(0)
            val mono = WavAudioUtils.extractMonoFromPcm(
                bytes = rawPcm,
                channels = channelCount.coerceAtLeast(1),
                bitsPerSample = bitsPerSample
            ) ?: return ByteArray(0)
            val resampled = WavAudioUtils.resamplePcm16(mono, sampleRate.coerceAtLeast(8_000), targetSampleRate)
            if (resampled.isEmpty()) ByteArray(0) else WavAudioUtils.encodeMonoPcm16ToWav(resampled, targetSampleRate)
        } catch (t: Throwable) {
            DebugLogger.w(LogCategory.AI, "Audio track extraction skipped for ${videoFile.name}: ${t.message}")
            ByteArray(0)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun compressBitmap(bmp: Bitmap, maxDim: Int): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val scale = maxOf(w, h).toFloat() / maxDim.toFloat()
        val scaled = if (scale > 1f) {
            Bitmap.createScaledBitmap(
                bmp,
                (w / scale).toInt().coerceAtLeast(1),
                (h / scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bmp
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
        if (scaled !== bmp) scaled.recycle()
        return out.toByteArray()
    }
}
