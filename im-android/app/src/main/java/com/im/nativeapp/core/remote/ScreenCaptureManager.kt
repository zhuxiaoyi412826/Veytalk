package com.im.nativeapp.core.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 屏幕采集：MediaProjection → VirtualDisplay → ImageReader → JPEG。
 *
 * <p>采集分辨率按「长边 ≤ 1280」做了缩放：手机 1080p 画面整帧 JPEG 编码
 * 与上传都更贵，而控制端 canvas 仍按真实屏幕尺寸（screenW/H）建画布，
 * 解码后由浏览器放大，观感几乎无差。帧元数据里的 w/h 是实际 JPEG 尺寸，
 * screenW/H 才是本机真实分辨率——输入归一化坐标按后者换算，不会点击错位。
 *
 * <p>帧率固定 4fps、质量 60（控制端 screen-start 的档位只作为上限参考）。
 * 远控是「看清 + 能操作」，不是看视频；再高只会挤占反向输入与心跳。
 */
class ScreenCaptureManager(
    private val context: Context,
    private val projection: MediaProjection,
    private val onFrame: (metaJson: String, jpeg: ByteArray) -> Unit,
    private val onProjectionStopped: () -> Unit
) {

    companion object {
        private const val TAG = "RemoteScreenCapture"
        private const val MAX_SIDE = 1280
        private const val JPEG_QUALITY = 60
        const val MAX_FPS = 4
    }

    private val thread = HandlerThread("remote-screen-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val densityDpi = context.resources.displayMetrics.densityDpi

    /** 真实屏幕像素，输入坐标映射用 */
    val screenWidth: Int
    val screenHeight: Int

    @Volatile private var running = false
    @Volatile private var released = false
    @Volatile private var lastFrameAt = 0L
    @Volatile private var fps = MAX_FPS

    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (released) {
                return
            }
            // 用户从系统状态栏/通知里中止了录屏：释放本地资源并交给 Service 收尾
            releaseInternal()
            onProjectionStopped()
        }
    }

    init {
        val size = realScreenSize(context)
        screenWidth = size.first
        screenHeight = size.second
        runCatching { projection.registerCallback(projectionCallback, handler) }
    }

    /** 开始/继续推流；返回 false 表示本次无法建立采集（系统拒绝或投影已失效） */
    @Synchronized
    fun start(fps: Int): Boolean {
        if (released) {
            return false
        }
        this.fps = fps.coerceIn(1, MAX_FPS)
        if (virtualDisplay == null && !createDisplay()) {
            return false
        }
        running = true
        return true
    }

    /** 暂停推流但保留投影与 VirtualDisplay（控制端 screen-stop 后可立即恢复） */
    fun pause() {
        running = false
    }

    /**
     * 结束会话时必须调用：释放 VirtualDisplay/ImageReader 并 stopProjection。
     * 重复调用安全；不 stop 会让系统状态栏的录屏图标一直挂着。
     */
    @Synchronized
    fun stopProjection() {
        if (released) {
            return
        }
        released = true
        running = false
        runCatching { projection.unregisterCallback(projectionCallback) }
        releaseInternal()
        runCatching { projection.stop() }
        runCatching { thread.quitSafely() }
    }

    private fun createDisplay(): Boolean {
        return try {
            val scale = min(1.0, MAX_SIDE.toDouble() / max(screenWidth, screenHeight).toDouble())
            val width = max(2, (screenWidth * scale).roundToInt())
            val height = max(2, (screenHeight * scale).roundToInt())
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            reader.setOnImageAvailableListener({ r -> handleImage(r) }, handler)
            // 先挂到字段上：createVirtualDisplay 失败时统一走 releaseInternal 关闭 reader
            imageReader = reader
            val display = projection.createVirtualDisplay(
                "im-remote-screen",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
            if (display == null) {
                Log.w(TAG, "createVirtualDisplay 返回 null")
                releaseInternal()
                return false
            }
            virtualDisplay = display
            Log.i(TAG, "采集已启动 ${width}x${height}（真实 ${screenWidth}x$screenHeight）")
            true
        } catch (e: Exception) {
            Log.w(TAG, "创建采集失败: ${e.message}")
            releaseInternal()
            false
        }
    }

    private fun handleImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return
        try {
            if (!running || released) {
                return
            }
            val now = SystemClock.uptimeMillis()
            // 控制端可能给 15fps，这里仍按 MAX_FPS 限流；超出的帧直接丢，不排队
            if (now - lastFrameAt < 1000L / fps) {
                return
            }
            lastFrameAt = now
            val jpeg = encode(image) ?: return
            val meta = JSONObject()
                .put("x", 0)
                .put("y", 0)
                // w/h 报「原尺寸」而不是 JPEG 实际尺寸：控制端据此把缩小后的图铺回整屏
                .put("w", screenWidth)
                .put("h", screenHeight)
                .put("screenW", screenWidth)
                .put("screenH", screenHeight)
                .put("key", true)
                // full=1 让控制端走「最新整帧优先」，避免旧脏块盖回新画面
                .put("full", 1)
                .put("fmt", "jpeg")
                .toString()
            onFrame(meta, jpeg)
        } catch (e: Exception) {
            Log.w(TAG, "帧处理异常: ${e.message}")
        } finally {
            image.close()
        }
    }

    /** Image(RGBA_8888) → Bitmap → JPEG；行跨距带 padding 时先按 padding 宽度取再裁掉 */
    private fun encode(image: Image): ByteArray? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        if (pixelStride <= 0 || rowPadding < 0) {
            return null
        }
        val paddedWidth = image.width + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        var frame = padded
        try {
            buffer.rewind()
            padded.copyPixelsFromBuffer(buffer)
            if (paddedWidth != image.width) {
                frame = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            }
            val out = ByteArrayOutputStream(192 * 1024)
            if (!frame.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                return null
            }
            return out.toByteArray()
        } finally {
            if (frame !== padded) {
                frame.recycle()
            }
            padded.recycle()
        }
    }

    private fun releaseInternal() {
        imageReader?.setOnImageAvailableListener(null, null)
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        virtualDisplay = null
        imageReader = null
    }

    private fun realScreenSize(context: Context): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val wm = context.getSystemService(WindowManager::class.java)
                val bounds = wm.maximumWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }
}
