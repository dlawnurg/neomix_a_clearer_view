package com.neomix.ai.glasses.hardware

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Extracts evenly-spaced JPEG keyframes and duration metadata from local smart-glasses videos.
 */
object VideoFrameExtractor {

    data class ExtractedVideo(
        val durationMs: Long,
        val frames: List<ByteArray>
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
            DebugLogger.i(
                LogCategory.AI,
                "Extracted ${frames.size} keyframes from ${videoFile.name} (duration=${durationMs}ms)"
            )
            ExtractedVideo(durationMs, frames)
        } catch (t: Throwable) {
            DebugLogger.w(LogCategory.AI, "Video frame extraction failed for ${videoFile.name}: ${t.message}")
            ExtractedVideo(0L, emptyList())
        } finally {
            runCatching { retriever.release() }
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
