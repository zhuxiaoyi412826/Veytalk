package com.im.nativeapp.core.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import kotlin.math.roundToInt

/**
 * 远控手势注入通道。
 *
 * <p>Android 上不 root 就没有全局鼠标/键盘注入，唯一可行的公开能力是
 * AccessibilityService.dispatchGesture：用真实的触摸手势（点按/滑动）代替点击。
 * 服务配置里开了 canPerformGestures，但刻意没开窗口内容读取——远控只需要
 * 「代替手指」，不需要读懂屏幕上的字。
 *
 * <p>所有注入动作都发生在用户已明确同意的远控会话里；服务本身常驻，
 * 但 [tap]/[swipe] 只在会话中被调用，未开启时直接返回 false 让 Agent 回
 * NO_ACCESSIBILITY，避免控制端误以为是网络问题。
 */
class ScreenAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "RemoteAccessibility"

        @Volatile
        private var instance: ScreenAccessibilityService? = null

        /** 服务是否已连接（真正可以注入手势） */
        fun isConnected(): Boolean = instance != null

        /** 系统设置里是否已启用本无障碍服务（UI 用来显示状态，不依赖进程内实例） */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) {
                return true
            }
            val expected = ComponentName(context, ScreenAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
        }

        /** 点按：坐标是真实屏幕像素（已由 Agent 从 0~10000 归一化换算） */
        fun tap(x: Float, y: Float): Boolean {
            val service = instance ?: return false
            return service.performTap(x, y)
        }

        /** 滑动：用于点击后拖动、上下滚动等；时长会被夹到系统可接受的区间 */
        fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
            val service = instance ?: return false
            return service.performSwipe(x1, y1, x2, y2, durationMs)
        }

        /** 系统级动作（返回/主页），键鼠事件里唯一有明确映射意义的两个 */
        fun globalAction(action: Int): Boolean {
            val service = instance ?: return false
            return try {
                service.performGlobalAction(action)
            } catch (e: Exception) {
                Log.w(TAG, "globalAction 失败: ${e.message}")
                false
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "无障碍手势服务已连接")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 不需要读取窗口内容；事件回调留空以降低系统开销
    }

    override fun onInterrupt() {
        // 无长任务可中断
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) {
            instance = null
        }
        Log.i(TAG, "无障碍手势服务已断开")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun performTap(x: Float, y: Float): Boolean {
        val (px, py) = clampPoint(x, y)
        val path = Path().apply {
            moveTo(px, py)
            // 零长度路径在部分 ROM 上会被判定为无效手势；补 1px 位移保证派发成功
            lineTo((px + 1f).coerceAtMost(maxX()), (py + 1f).coerceAtMost(maxY()))
        }
        return dispatch(path, 60)
    }

    private fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val (sx, sy) = clampPoint(x1, y1)
        val (ex, ey) = clampPoint(x2, y2)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        return dispatch(path, durationMs.coerceIn(50L, 2_000L))
    }

    private fun dispatch(path: Path, durationMs: Long): Boolean {
        return try {
            val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "手势派发失败: ${e.message}")
            false
        }
    }

    private fun maxX(): Float = (resources.displayMetrics.widthPixels - 1).coerceAtLeast(1).toFloat()
    private fun maxY(): Float = (resources.displayMetrics.heightPixels - 1).coerceAtLeast(1).toFloat()

    private fun clampPoint(x: Float, y: Float): Pair<Float, Float> {
        val px = x.roundToInt().coerceIn(0, maxX().roundToInt()).toFloat()
        val py = y.roundToInt().coerceIn(0, maxY().roundToInt()).toFloat()
        return px to py
    }
}
