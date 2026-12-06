package com.im.nativeapp.core.remote

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle

/**
 * 录屏授权透明壳。
 *
 * <p>MediaProjection 的系统授权弹窗只能由 Activity 触发，而前台服务没有
 * Activity 上下文；这个页面的唯一职责就是弹出系统对话框，把 resultCode/data
 * 原样交给 [RemoteAgentManager]，然后立刻 finish——用户看到的只有系统弹窗，
 * 不会有一次页面跳转（主题在 Manifest 里配了 Translucent.NoTitleBar）。
 */
class ProjectionConsentActivity : Activity() {

    companion object {
        private const val REQUEST_PROJECTION = 4001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RemoteAgentManager.init(this)
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            RemoteAgentManager.onProjectionResult(RESULT_CANCELED, null)
            finish()
            return
        }
        // 用户在系统弹窗里拒绝/返回也会走 onActivityResult，统一在那边 finish
        runCatching { startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_PROJECTION) }
            .onFailure {
                RemoteAgentManager.onProjectionResult(RESULT_CANCELED, null)
                finish()
            }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PROJECTION) {
            // data 只在 RESULT_OK 时有效；拒绝时传 null，由 Manager 归一成 null
            RemoteAgentManager.onProjectionResult(resultCode, data)
            finish()
            overridePendingTransition(0, 0)
        }
    }
}
