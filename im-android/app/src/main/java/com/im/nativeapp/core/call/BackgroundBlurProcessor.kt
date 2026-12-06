package com.im.nativeapp.core.call

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.im.nativeapp.core.log.AppLog
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import org.webrtc.YuvHelper
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 通话「背景虚化」处理器：ML Kit 人像分割 + I420 平面块模糊。
 *
 * 注入点是 CameraVideoCapturer 的 CapturerObserver（采集帧进入 VideoSource 之前），
 * 因为 stream-webrtc-android 1.3.8 的 VideoTrack 没有暴露 addProcessor/setCodecPreferences。
 *
 * 性能取舍：
 * - 分割输入缩到 256×256、最多每 100ms 提交一次，mask 允许 1~2 帧延迟；
 * - 背景用 8×8（Y）/4×4（UV）块平均近似模糊，避免逐像素高斯卷积；
 * - 全程在采集线程同步处理，帧率不够时自然丢帧，不堆积内存。
 */
class BackgroundBlurProcessor(context: Context) {

    companion object {
        private const val TAG = "BLUR"
        private const val MASK_SIZE = 256
        private const val SUBMIT_INTERVAL_MS = 100L
        private const val BLOCK_Y = 8
        private const val BLOCK_UV = 4
    }

    private val segmenter = Segmentation.getClient(
        SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .build()
    )
    private val bitmap = Bitmap.createBitmap(MASK_SIZE, MASK_SIZE, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(MASK_SIZE * MASK_SIZE)
    private val submitting = AtomicBoolean(false)

    @Volatile private var mask: FloatArray? = null
    @Volatile private var maskW = 0
    @Volatile private var maskH = 0
    @Volatile private var closed = false

    private var lastSubmitAt = 0L
    private var frameCount = 0L
    private var lastLogAt = 0L

    /** 处理一帧：返回新的 I420 VideoFrame；失败时原样返回（通话不因虚化中断） */
    fun process(frame: VideoFrame): VideoFrame {
        if (closed) return frame
        val src = try {
            frame.buffer.toI420() ?: return frame
        } catch (t: Throwable) {
            return frame
        }
        var out: JavaI420Buffer? = null
        try {
            val w = src.width
            val h = src.height
            if (w <= 0 || h <= 0) return frame
            submitMaskIfDue(src, frame.rotation)
            out = JavaI420Buffer.allocate(w, h)
            copyPlanes(src, out)
            applyMask(src, out, frame.rotation)
            frameCount++
            val now = SystemClock.elapsedRealtime()
            if (now - lastLogAt > 5000) {
                lastLogAt = now
                AppLog.i(
                    TAG,
                    "背景虚化已处理 $frameCount 帧，mask=" +
                        if (mask != null) "${maskW}x$maskH" else "等待分割"
                )
            }
            return VideoFrame(out, frame.rotation, frame.timestampNs)
        } catch (t: Throwable) {
            out?.release()
            AppLog.w(TAG, "背景虚化处理失败：${t.message}")
            return frame
        } finally {
            src.release()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { segmenter.close() }
    }

    /* ---------------------------- 分割 mask ---------------------------- */

    private fun submitMaskIfDue(src: VideoFrame.I420Buffer, rotation: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSubmitAt < SUBMIT_INTERVAL_MS) return
        if (!submitting.compareAndSet(false, true)) return
        lastSubmitAt = now
        runCatching {
            fillMaskBitmap(src, rotation)
            segmenter.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    val data = FloatArray(result.width * result.height)
                    val floats = result.buffer.asFloatBuffer()
                    floats.rewind()
                    floats.get(data)
                    mask = data
                    maskW = result.width
                    maskH = result.height
                    submitting.set(false)
                }
                .addOnFailureListener { e ->
                    AppLog.w(TAG, "人像分割失败：${e.message}")
                    submitting.set(false)
                }
        }.onFailure {
            submitting.set(false)
        }
    }

    /** 把 I420 采样成 256×256 的「显示方向」位图（先按 rotation 反向映射，否则人像是躺倒的） */
    private fun fillMaskBitmap(src: VideoFrame.I420Buffer, rotation: Int) {
        val w = src.width
        val h = src.height
        val yB = src.dataY
        val uB = src.dataU
        val vB = src.dataV
        val strideY = src.strideY
        val strideU = src.strideU
        val strideV = src.strideV
        val rotated = rotation == 90 || rotation == 270
        val dispW = if (rotated) h else w
        val dispH = if (rotated) w else h

        val dxLut = IntArray(MASK_SIZE) { it * dispW / MASK_SIZE }
        val dyLut = IntArray(MASK_SIZE) { it * dispH / MASK_SIZE }
        var idx = 0
        for (my in 0 until MASK_SIZE) {
            val dy = dyLut[my]
            for (mx in 0 until MASK_SIZE) {
                val dx = dxLut[mx]
                val sx: Int
                val sy: Int
                when (rotation) {
                    90 -> { sx = dy; sy = h - 1 - dx }
                    180 -> { sx = w - 1 - dx; sy = h - 1 - dy }
                    270 -> { sx = w - 1 - dy; sy = dx }
                    else -> { sx = dx; sy = dy }
                }
                val y = (yB.get(sy * strideY + sx).toInt() and 0xFF) - 16
                val u = (uB.get((sy / 2) * strideU + (sx / 2)).toInt() and 0xFF) - 128
                val v = (vB.get((sy / 2) * strideV + (sx / 2)).toInt() and 0xFF) - 128
                val r = clamp((298 * y + 409 * v + 128) shr 8)
                val g = clamp((298 * y - 100 * u - 208 * v + 128) shr 8)
                val b = clamp((298 * y + 516 * u + 128) shr 8)
                pixels[idx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        bitmap.setPixels(pixels, 0, MASK_SIZE, 0, 0, MASK_SIZE, MASK_SIZE)
    }

    private fun clamp(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

    /* ---------------------------- 模糊与合成 ---------------------------- */

    /**
     * 原图坐标 → mask 坐标的查表。旋转 90/270 时行列互换：
     * rot90: mx=(H-1-y)·mw/H, my=x·mh/W；rot270: mx=y·mw/H, my=(W-1-x)·mh/W。
     */
    private class MaskMap(val rotation: Int, val w: Int, val h: Int, val mw: Int, val mh: Int) {
        private val xLut = IntArray(w)
        private val yLut = IntArray(h)

        init {
            when (rotation) {
                90 -> {
                    for (x in 0 until w) xLut[x] = x * mh / w
                    for (y in 0 until h) yLut[y] = (h - 1 - y) * mw / h
                }
                270 -> {
                    for (x in 0 until w) xLut[x] = (w - 1 - x) * mh / w
                    for (y in 0 until h) yLut[y] = y * mw / h
                }
                180 -> {
                    for (x in 0 until w) xLut[x] = (w - 1 - x) * mw / w
                    for (y in 0 until h) yLut[y] = (h - 1 - y) * mh / h
                }
                else -> {
                    for (x in 0 until w) xLut[x] = x * mw / w
                    for (y in 0 until h) yLut[y] = y * mh / h
                }
            }
        }

        fun col(x: Int, y: Int): Int =
            (if (rotation == 90 || rotation == 270) yLut[y] else xLut[x]).coerceIn(0, mw - 1)

        fun row(x: Int, y: Int): Int =
            (if (rotation == 90 || rotation == 270) xLut[x] else yLut[y]).coerceIn(0, mh - 1)
    }

    private fun copyPlanes(src: VideoFrame.I420Buffer, out: JavaI420Buffer) {
        val w = src.width
        val h = src.height
        YuvHelper.copyPlane(src.dataY, src.strideY, out.dataY, out.strideY, w, h)
        YuvHelper.copyPlane(src.dataU, src.strideU, out.dataU, out.strideU, (w + 1) / 2, (h + 1) / 2)
        YuvHelper.copyPlane(src.dataV, src.strideV, out.dataV, out.strideV, (w + 1) / 2, (h + 1) / 2)
    }

    private fun applyMask(src: VideoFrame.I420Buffer, out: JavaI420Buffer, rotation: Int) {
        val m = mask ?: return
        val mw = maskW
        val mh = maskH
        if (mw <= 0 || mh <= 0) return
        val w = src.width
        val h = src.height
        val map = MaskMap(rotation, w, h, mw, mh)

        val srcY = src.dataY
        val dstY = out.dataY
        val strideSY = src.strideY
        val strideDY = out.strideY

        // Y：块平均（背景）与原值（前景）按 mask 概率混合
        val bw = (w + BLOCK_Y - 1) / BLOCK_Y
        val bh = (h + BLOCK_Y - 1) / BLOCK_Y
        val avgY = IntArray(bw * bh)
        for (by in 0 until bh) {
            val y0 = by * BLOCK_Y
            val y1 = minOf(y0 + BLOCK_Y, h)
            for (bx in 0 until bw) {
                val x0 = bx * BLOCK_Y
                val x1 = minOf(x0 + BLOCK_Y, w)
                var sum = 0
                for (y in y0 until y1) {
                    val row = y * strideSY
                    for (x in x0 until x1) sum += srcY.get(row + x).toInt() and 0xFF
                }
                avgY[by * bw + bx] = sum / ((y1 - y0) * (x1 - x0))
            }
        }
        for (y in 0 until h) {
            val by = y / BLOCK_Y
            val rowS = y * strideSY
            val rowD = y * strideDY
            for (x in 0 until w) {
                val a = m[map.row(x, y) * mw + map.col(x, y)].coerceIn(0f, 1f)
                val orig = srcY.get(rowS + x).toInt() and 0xFF
                val v = if (a >= 0.98f) orig else {
                    val blurred = avgY[by * bw + x / BLOCK_Y]
                    (orig * a + blurred * (1f - a)).toInt().coerceIn(0, 255)
                }
                dstY.put(rowD + x, v.toByte())
            }
        }

        blendChroma(src.dataU, out.dataU, src.strideU, out.strideU, (w + 1) / 2, (h + 1) / 2, m, mw, map)
        blendChroma(src.dataV, out.dataV, src.strideV, out.strideV, (w + 1) / 2, (h + 1) / 2, m, mw, map)
    }

    private fun blendChroma(
        src: ByteBuffer,
        dst: ByteBuffer,
        strideUS: Int,
        strideUD: Int,
        cw: Int,
        ch: Int,
        m: FloatArray,
        mw: Int,
        map: MaskMap
    ) {
        val bw = (cw + BLOCK_UV - 1) / BLOCK_UV
        val bh = (ch + BLOCK_UV - 1) / BLOCK_UV
        val avg = IntArray(bw * bh)
        for (by in 0 until bh) {
            val y0 = by * BLOCK_UV
            val y1 = minOf(y0 + BLOCK_UV, ch)
            for (bx in 0 until bw) {
                val x0 = bx * BLOCK_UV
                val x1 = minOf(x0 + BLOCK_UV, cw)
                var sum = 0
                for (y in y0 until y1) {
                    val row = y * strideUS
                    for (x in x0 until x1) sum += src.get(row + x).toInt() and 0xFF
                }
                avg[by * bw + bx] = sum / ((y1 - y0) * (x1 - x0))
            }
        }
        for (cy in 0 until ch) {
            val by = cy / BLOCK_UV
            val rowS = cy * strideUS
            val rowD = cy * strideUD
            for (cx in 0 until cw) {
                val x = cx * 2
                val y = cy * 2
                val a = m[map.row(x, y) * mw + map.col(x, y)].coerceIn(0f, 1f)
                val orig = src.get(rowS + cx).toInt() and 0xFF
                val v = if (a >= 0.98f) orig else {
                    val blurred = avg[by * bw + cx / BLOCK_UV]
                    (orig * a + blurred * (1f - a)).toInt().coerceIn(0, 255)
                }
                dst.put(rowD + cx, v.toByte())
            }
        }
    }
}