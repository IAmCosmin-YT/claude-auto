package com.claudeauto.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.claudeauto.core.MediaItem
import com.claudeauto.core.Settings
import com.claudeauto.net.Connection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Downloads media from the PC over the pinned TLS connection into the app cache, and keeps
 * decoded bitmaps in memory for the car renderer. Files are evicted oldest-first past the
 * configured size.
 */
class MediaCache(private val context: Context, private val connection: Connection, private val settings: Settings) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir = File(context.cacheDir, "media").apply { mkdirs() }
    private val inflight = ConcurrentHashMap<String, Deferred<File?>>()
    private val bitmaps = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val trimLock = Mutex()

    private fun fileFor(path: String): File {
        val safe = path.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(dir, safe)
    }

    /** Local file for a media path (downloads on first use). */
    suspend fun file(path: String): File? {
        val f = fileFor(path)
        if (f.exists() && f.length() > 0) { f.setLastModified(System.currentTimeMillis()); return f }
        val job = inflight.getOrPut(path) {
            scope.async {
                try { connection.download(path, f); trim(); f } catch (e: Exception) { null } finally { inflight.remove(path) }
            }
        }
        return job.await()
    }

    suspend fun mediaFile(item: MediaItem) = file(item.url)

    /** Decoded bitmap of an image (or a video/audio thumbnail), sampled down to fit [maxSide]. */
    suspend fun bitmap(path: String, maxSide: Int = 1280): Bitmap? {
        val key = "$path@$maxSide"
        bitmaps.get(key)?.let { return it }
        val f = file(path) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        bitmaps.put(key, bmp)
        return bmp
    }

    fun cachedBitmap(path: String, maxSide: Int = 1280): Bitmap? = bitmaps.get("$path@$maxSide")

    suspend fun preview(item: MediaItem, maxSide: Int = 1280): Bitmap? = when {
        item.thumbUrl != null -> bitmap(item.thumbUrl, maxSide)
        else -> null
    }

    private suspend fun trim() = trimLock.withLock {
        val limit = settings.value.mediaCacheMb.toLong() * 1024 * 1024
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= limit) break
            total -= f.length()
            f.delete()
        }
    }

    fun clear() {
        bitmaps.evictAll()
        dir.listFiles()?.forEach { it.delete() }
    }

    fun sizeBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0
}
