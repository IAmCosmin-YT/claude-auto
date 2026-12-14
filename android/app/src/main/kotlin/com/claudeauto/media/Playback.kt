package com.claudeauto.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.ImageReader
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.claudeauto.core.MediaItem
import com.claudeauto.core.MediaKind
import java.io.File
import kotlin.math.min

/**
 * Plays Claude's videos and voice/audio messages for the car screen.
 *
 * Android Auto gives the app a drawing surface, not a video view, so decoded video frames are
 * routed into an [ImageReader] and converted to bitmaps that the scene renderer draws. Audio goes
 * through ExoPlayer to the car speakers. If a device's decoder can't feed an ImageReader, frames
 * fall back to [MediaMetadataRetriever] snapshots.
 */
@OptIn(UnstableApi::class)
class Playback(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var reader: ImageReader? = null
    private val frameThread = HandlerThread("video-frames").apply { start() }
    private val frameHandler = Handler(frameThread.looper)
    private var retriever: MediaMetadataRetriever? = null
    private var fallbackRunning = false

    @Volatile var item: MediaItem? = null; private set
    @Volatile var frame: Bitmap? = null; private set
    @Volatile var playing = false; private set
    @Volatile var positionMs = 0L; private set
    @Volatile var durationMs = 0L; private set
    @Volatile var error: String = ""; private set
    @Volatile private var lastFrameAt = 0L
    private var argb = IntArray(0)
    private var frontBuffer: Bitmap? = null
    private var backBuffer: Bitmap? = null

    fun play(media: MediaItem, file: File, muted: Boolean = false) {
        main.post {
            stopInternal()
            item = media; error = ""; frame = null
            val p = ExoPlayer.Builder(context).build()
            p.setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(if (media.kind == MediaKind.AUDIO) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            p.volume = if (muted) 0f else 1f
            p.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) durationMs = p.duration.coerceAtLeast(0)
                    if (state == Player.STATE_ENDED) { playing = false; positionMs = durationMs }
                }
                override fun onVideoSizeChanged(size: VideoSize) { if (size.width > 0) attachReader(p, size.width, size.height) }
                override fun onPlayerError(e: androidx.media3.common.PlaybackException) { error = e.message ?: "Playback failed" }
            })
            if (media.kind == MediaKind.VIDEO) {
                retriever = runCatching { MediaMetadataRetriever().apply { setDataSource(file.path) } }.getOrNull()
                retriever?.getFrameAtTime(0)?.let { frame = it }
            }
            p.setMediaItem(ExoItem.fromUri(android.net.Uri.fromFile(file)))
            p.prepare()
            p.playWhenReady = true
            player = p
            tick()
        }
    }

    private fun attachReader(p: ExoPlayer, w: Int, h: Int) {
        if (reader?.width == w && reader?.height == h) return
        reader?.close()
        val r = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3)
        r.setOnImageAvailableListener({ ir ->
            val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try { convert(img) } catch (e: Exception) { /* keep last frame */ } finally { img.close() }
        }, frameHandler)
        reader = r
        p.setVideoSurface(r.surface)
        lastFrameAt = SystemClock.uptimeMillis()
        // If no frame arrives (decoder can't output to this reader), use retriever snapshots.
        main.postDelayed({ if (player === p && SystemClock.uptimeMillis() - lastFrameAt > 1800) startFallback() }, 2000)
    }

    private fun convert(img: android.media.Image) {
        val w = img.width; val h = img.height
        if (argb.size != w * h) argb = IntArray(w * h)
        val y = img.planes[0]; val u = img.planes[1]; val v = img.planes[2]
        val yb = y.buffer; val ub = u.buffer; val vb = v.buffer
        val yRow = y.rowStride; val yPix = y.pixelStride
        val uvRow = u.rowStride; val uvPix = u.pixelStride
        var o = 0
        for (j in 0 until h) {
            val yOff = j * yRow
            val uvOff = (j shr 1) * uvRow
            for (i in 0 until w) {
                val yy = (yb.get(yOff + i * yPix).toInt() and 0xff) - 16
                val uvi = uvOff + (i shr 1) * uvPix
                val uu = (ub.get(uvi).toInt() and 0xff) - 128
                val vv = (vb.get(uvi).toInt() and 0xff) - 128
                val yc = 1192 * (if (yy < 0) 0 else yy)
                var r = (yc + 1634 * vv) shr 10
                var g = (yc - 833 * vv - 400 * uu) shr 10
                var b = (yc + 2066 * uu) shr 10
                r = if (r < 0) 0 else if (r > 255) 255 else r
                g = if (g < 0) 0 else if (g > 255) 255 else g
                b = if (b < 0) 0 else if (b > 255) 255 else b
                argb[o++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        var bmp = backBuffer
        if (bmp == null || bmp.width != w || bmp.height != h) bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp!!.setPixels(argb, 0, w, 0, 0, w, h)
        backBuffer = frontBuffer
        frontBuffer = bmp
        frame = bmp
        lastFrameAt = SystemClock.uptimeMillis()
        fallbackRunning = false
    }

    private fun startFallback() {
        if (fallbackRunning) return
        fallbackRunning = true
        val r = retriever ?: return
        frameHandler.post(object : Runnable {
            override fun run() {
                if (!fallbackRunning || player == null) return
                val us = positionMs * 1000
                runCatching { r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 360) }.getOrNull()?.let { frame = it }
                frameHandler.postDelayed(this, 250)
            }
        })
    }

    private fun tick() {
        val p = player ?: return
        positionMs = p.currentPosition.coerceAtLeast(0)
        if (p.duration > 0) durationMs = p.duration
        main.postDelayed({ tick() }, 100)
    }

    fun toggle() = main.post { player?.let { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_ENDED) it.seekTo(0); it.play() } } }
    fun pause() = main.post { player?.pause() }
    fun seekBy(ms: Long) = main.post { player?.let { it.seekTo((it.currentPosition + ms).coerceIn(0, it.duration.coerceAtLeast(0))) } }

    fun stop() = main.post { stopInternal() }

    private fun stopInternal() {
        fallbackRunning = false
        player?.release(); player = null
        reader?.close(); reader = null
        retriever?.release(); retriever = null
        playing = false; positionMs = 0; durationMs = 0; item = null
    }

    /** 0..1 pseudo level for the audio visualizer (no RECORD permission tricks needed). */
    fun level(t: Float): Float = if (!playing) 0f else min(1f, 0.35f + 0.65f * kotlin.math.abs(kotlin.math.sin(t * 7.3f) * kotlin.math.sin(t * 3.1f + 1f)))

    fun release() { stop(); frameThread.quitSafely() }
}
