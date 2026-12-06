<template>
  <router-view />
  <!-- 桌面端调试日志浮层：挂到最外层，登录页与主界面都能常驻显示连接/消息日志 -->
  <DebugLogOverlay v-if="showDebugOverlay" @close="closeDebugOverlay" />
</template>

<script setup>
import { computed } from 'vue'
import DebugLogOverlay from '@/components/DebugLogOverlay.vue'
import { useSettingsStore } from '@/stores/settings'

// 根组件只负责承载路由。
// 登录页与主界面用的是两套完全不同的布局（前者居中卡片、后者三栏），
// 所以这里不放任何公共外壳，公共部分全部在 layout/MainLayout.vue 里。
// 唯一的例外是调试日志浮层：它要跨登录页与主界面常驻（连不上后端时登录页正是最需要看日志的地方），
// 所以挂在这最外层，而不是某个具体页面里。

const settings = useSettingsStore()

/** 仅桌面端（有 imBridge）且开了前端调试日志时才渲染浮层；Web 端不显，日志仍走浏览器控制台 */
const showDebugOverlay = computed(
  () => settings.debugLog && typeof window !== 'undefined' && !!window.imBridge
)

/** 浮层关闭（内部已导出文件 + 复制剪贴板）后把开关关掉，下次要看得再开 */
function closeDebugOverlay() {
  settings.update({ debugLog: false })
}
</script>
