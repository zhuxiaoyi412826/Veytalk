package com.im.nativeapp.core.media

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.log.AppLog
import com.im.nativeapp.core.network.ApiClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 视频播放器持有者（单例）：点视频卡片时预建 ExoPlayer 并开始缓冲，
 * 导航转场期间完成首帧，进入全屏播放页直接 attach Surface 出声画 —— 无缝切入。
 * 退出播放页时 release。
 */
@Singleton
class VideoPlayerHolder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiClient: ApiClient,
    private val session: SessionStore
) {
    var player: ExoPlayer? = null
        private set

    private val cacheLock = Any()

    /** 跨视频复用的磁盘缓存单例（约 200MB）；创建失败保持 null，播放退回直连 */
    @Volatile
    private var mediaCache: SimpleCache? = null

    /** 懒加载创建缓存；同一目录只能有一个 SimpleCache 实例，故加锁双检 */
    private fun cacheOrNull(): SimpleCache? {
        mediaCache?.let { return it }
        synchronized(cacheLock) {
            mediaCache?.let { return it }
            return runCatching {
                SimpleCache(
                    File(context.cacheDir, "media_cache"),
                    LeastRecentlyUsedCacheEvictor(200L * 1024 * 1024),
                    StandaloneDatabaseProvider(context)
                )
            }.getOrNull().also { mediaCache = it }
        }
    }

    /**
     * 预建并缓冲（鉴权数据源：受控接口需 satoken 头）。
     * autoPlay=false 时只 prepare 首帧不自动播，由播放页等用户点播放（设置项「视频自动播放」）。
     */
    fun prepare(fileUrl: String?, autoPlay: Boolean = true) {
        release()
        val url = session.resolveUrl(fileUrl) ?: ""
        if (url.isEmpty()) {
            AppLog.w("PLAYER", "prepare 跳过：url 为空")
            return
        }
        AppLog.i("PLAYER", "prepare autoPlay=$autoPlay url=$url")
        val upstream = OkHttpDataSource.Factory(apiClient.mediaHttpClient)
        // 缓存可用时走 CacheDataSource，重复观看不再重复下载；不支持 Range 的接口靠 IGNORE_CACHE_ON_ERROR 兜底
        val dsFactory: DataSource.Factory = cacheOrNull()?.let { cache ->
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } ?: upstream
        // 缓冲区调大一些：弱网/自签证书握手抖动时不容易一卡一顿
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                15_000, // 最小缓冲
                60_000, // 最大缓冲
                1_000,  // 起播所需
                2_000   // 重缓冲所需
            )
            .build()
        player = ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(dsFactory))
            .build().apply {
                playWhenReady = autoPlay
                setMediaItem(MediaItem.fromUri(url))
                prepare()
            }
    }

    fun release() {
        player?.let {
            AppLog.i("PLAYER", "release")
            it.release()
        }
        player = null
        // 注意：mediaCache 是跨视频复用的单例，这里不释放
    }
}
