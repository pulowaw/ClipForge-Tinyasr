package com.clipforge.ai.editor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.min

class ThumbnailCache(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)
    private val inFlight = Collections.synchronizedSet(HashSet<String>())
    @Volatile
    private var released = false

    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        min(16 * 1024, (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()).coerceAtLeast(4 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun getOrLoad(
        uriString: String,
        sourceTimeMs: Long,
        reqWidth: Int,
        reqHeight: Int,
        onReady: () -> Unit
    ): Bitmap? {
        if (released || reqWidth <= 0 || reqHeight <= 0) return null
        val bucketMs = (sourceTimeMs.coerceAtLeast(0L) / 500L) * 500L
        val key = "$uriString#$bucketMs#${reqWidth}x$reqHeight"
        cache.get(key)?.let { return it }

        if (!inFlight.add(key)) return null
        executor.execute {
            if (released) {
                inFlight.remove(key)
                return@execute
            }
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(appContext, Uri.parse(uriString))
                val raw = retriever.getFrameAtTime(
                    bucketMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )
                if (raw != null) {
                    val scaled = centerCropBitmap(raw, reqWidth, reqHeight)
                    if (scaled !== raw) raw.recycle()
                    cache.put(key, scaled)
                    if (!released) mainHandler.post(onReady)
                }
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
                inFlight.remove(key)
            }
        }
        return null
    }

    private fun centerCropBitmap(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val srcRatio = src.width.toFloat() / src.height.coerceAtLeast(1)
        val dstRatio = targetW.toFloat() / targetH.coerceAtLeast(1)
        val cropW: Int
        val cropH: Int
        if (srcRatio > dstRatio) {
            cropH = src.height
            cropW = (src.height * dstRatio).toInt().coerceIn(1, src.width)
        } else {
            cropW = src.width
            cropH = (src.width / dstRatio).toInt().coerceIn(1, src.height)
        }
        val x = ((src.width - cropW) / 2).coerceAtLeast(0)
        val y = ((src.height - cropH) / 2).coerceAtLeast(0)
        val cropped = Bitmap.createBitmap(src, x, y, cropW, cropH)
        val scaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }

    fun release() {
        released = true
        executor.shutdownNow()
        cache.evictAll()
        inFlight.clear()
    }
}