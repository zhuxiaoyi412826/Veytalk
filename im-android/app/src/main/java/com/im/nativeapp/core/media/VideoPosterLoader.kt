package com.im.nativeapp.core.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.network.ApiClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** 视频首帧 + 原始宽高（宽高决定气泡按竖版/横版取不同尺寸） */
data class VideoPoster(val bitmap: Bitmap, val width: Int, val height: Int)

/**
 * 聊天视频气泡的封面帧加载器。
 *
 * 后端聊天视频走文件通道，extra 里没有封面字段，只能在客户端抽首帧：
 * 1) 先让 MediaMetadataRetriever 直接读远端 URL（证书有效时可省一次整文件下载）；
 * 2) 媒体栈不认登录头 / 自签证书握手失败时，退回「带鉴权头下载到缓存 → 本地抽帧 → 删缓存」。
 * 抽帧结果按 URL 做内存 LRU 缓存，滚动列表不会重复抽。
 */
@Singleton
class VideoPosterLoader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiClient: ApiClient,
    private val session: SessionStore
) {
    companion object {
        /** 兜底下载上限：超过这个体积就不做封面，避免为一张缩略图拉几十兆 */
        private const val MAX_DOWNLOAD_BYTES = 30L * 1024 * 1024
        private const val MAX_POSTER_WIDTH = 480
    }

    /** 只留最近 16 张封面，按字节估算，避免长列表滚下去吃光内存 */
    private val cache = object : LruCache<String, VideoPoster>(16) {
        override fun sizeOf(key: String, value: VideoPoster): Int =
            value.bitmap.byteCount.coerceAtLeast(1)
    }
    private val locks = mutableMapOf<String, Mutex>()
    private val lockGuard = Any()

    suspend fun load(url: String): VideoPoster? {
        cache.get(url)?.let { return it }
        val mutex = synchronized(lockGuard) { locks.getOrPut(url) { Mutex() } }
        return mutex.withLock {
            cache.get(url) ?: withContext(Dispatchers.IO) {
                runCatching { extract(url) }.getOrNull()
            }?.also { cache.put(url, it) }
        }
    }

    private fun extract(url: String): VideoPoster? {
        direct(url)?.let { return it }
        val file = downloadToCache(url) ?: return null
        return try {
            local(file.absolutePath)
        } finally {
            runCatching { file.delete() }
        }
    }

    private fun headers(): Map<String, String> {
        val token = session.currentToken()
        return if (token.isEmpty()) emptyMap() else mapOf(session.currentTokenName() to token)
    }

    private fun direct(url: String): VideoPoster? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(url, headers())
            read(r)
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    private fun local(path: String): VideoPoster? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(path)
            read(r)
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    private fun read(r: MediaMetadataRetriever): VideoPoster? {
        var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) {
            val t = w; w = h; h = t
        }
        if (w <= 0 || h <= 0) return null
        val frame = r.getFrameAtTime(80_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: r.getFrameAtTime(0)
            ?: return null
        val scaled = if (frame.width > MAX_POSTER_WIDTH) {
            val ratio = MAX_POSTER_WIDTH.toFloat() / frame.width
            Bitmap.createScaledBitmap(frame, MAX_POSTER_WIDTH, (frame.height * ratio).toInt().coerceAtLeast(1), true)
        } else frame
        return VideoPoster(scaled, w, h)
    }

    private fun downloadToCache(url: String): File? = runCatching {
        val req = Request.Builder().url(url).build()
        apiClient.mediaHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val declared = resp.body?.contentLength() ?: -1L
            if (declared > MAX_DOWNLOAD_BYTES) return null
            val out = File(context.cacheDir, "vposter_${url.hashCode()}.tmp")
            resp.body?.byteStream()?.use { input ->
                out.outputStream().use { fos ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_DOWNLOAD_BYTES) throw IllegalStateException("视频过大")
                        fos.write(buf, 0, n)
                    }
                }
            }
            out.takeIf { it.length() > 0 }
        }
    }.getOrNull()
}
