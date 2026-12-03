<template>
  <div class="monitor">
    <div class="toolbar">
      <h2 class="page-title">监控告警</h2>
      <span class="muted">数据截至 {{ formatFromNow(data?.collectedAt) }}</span>
      <span class="grow" />
      <el-button :loading="loading" @click="load">
        <el-icon><Refresh /></el-icon>
        <span>刷新</span>
      </el-button>
    </div>

    <el-alert
      class="hint"
      :closable="false"
      type="info"
      title="这一屏与 Prometheus 抓的是同一本账"
      description="后台页面读的是进程内的 MeterRegistry，与 /actuator/prometheus（management 端口，默认只绑 127.0.0.1 供 Prometheus 抓取）出自同一个注册表，不存在「页面说健康、Prometheus 说宕了」的双账本。取不到的指标显示「—」而不是 0——把「没注册」画成 0 等于制造一个永远不会告警的假健康值。"
    />

    <div v-loading="loading">
      <!-- 健康检查：聚合状态一个大字 + 逐组件小标签，缺席的组件不硬凑 DOWN -->
      <el-card shadow="never" class="block">
        <template #header>
          <div class="card-head">
            <span>健康检查（actuator）</span>
            <el-tag v-if="health" :type="health.status === 'UP' ? 'success' : 'danger'" effect="dark" size="small">
              {{ health.status || EMPTY_TEXT }}
            </el-tag>
          </div>
        </template>
        <div class="health-row">
          <el-tag v-for="(value, key) in health?.components || {}" :key="key" effect="plain" size="small" :type="value === 'UP' ? 'success' : 'danger'">
            {{ key }}: {{ value }}
          </el-tag>
          <span v-if="!health || !Object.keys(health.components || {}).length" class="muted">
            没有可读的组件状态（health 端点未装配或全部被禁用）
          </span>
        </div>
        <p class="muted up">进程已运行 {{ formatUptime(data?.uptimeSeconds) }}</p>
      </el-card>

      <div class="grid">
        <el-card shadow="never" class="block">
          <template #header>JVM</template>
          <div class="metric-line"><span class="label">堆内存</span><span class="num">{{ metric(data?.jvm?.heapUsedMb) }} / {{ metric(data?.jvm?.heapMaxMb) }} MB</span></div>
          <el-progress
            v-if="data?.jvm?.heapPct != null"
            :percentage="Math.min(Math.round(data.jvm.heapPct), 100)"
            :status="heapStatus"
            :stroke-width="10"
            :show-text="false"
            class="heap-bar"
          />
          <div class="metric-line"><span class="label">堆占用</span><span class="num">{{ data?.jvm?.heapPct != null ? `${data.jvm.heapPct.toFixed(1)}%` : EMPTY_TEXT }}</span></div>
          <div class="metric-line"><span class="label">非堆</span><span class="num">{{ metric(data?.jvm?.nonHeapUsedMb) }} MB</span></div>
          <div class="metric-line"><span class="label">线程</span><span class="num">{{ metric(data?.jvm?.threadCount) }}</span></div>
          <div class="metric-line"><span class="label">CPU 核数 / 进程占用</span><span class="num">{{ metric(data?.jvm?.cpuCores) }} / {{ pctText(data?.jvm?.processCpuPct) }}</span></div>
          <div class="metric-line"><span class="label">系统 1 分钟负载</span><span class="num">{{ loadText(data?.jvm?.systemLoadAverage) }}</span></div>
        </el-card>

        <el-card shadow="never" class="block">
          <template #header>HTTP 请求</template>
          <div class="metric-line"><span class="label">累计请求</span><span class="num">{{ metric(data?.http?.requestCount) }}</span></div>
          <div class="metric-line"><span class="label">其中 5xx</span><span class="num">{{ metric(data?.http?.serverErrorCount) }}</span></div>
          <div class="metric-line"><span class="label">平均耗时</span><span class="num">{{ msText(data?.http?.avgMs) }}</span></div>
          <div class="metric-line"><span class="label">P50</span><span class="num">{{ msText(data?.http?.p50Ms) }}</span></div>
          <div class="metric-line"><span class="label">P95</span><span class="num">{{ msText(data?.http?.p95Ms) }}</span></div>
          <div class="metric-line"><span class="label">P99</span><span class="num">{{ msText(data?.http?.p99Ms) }}</span></div>
        </el-card>

        <el-card shadow="never" class="block">
          <template #header>连接池（HikariCP）</template>
          <div class="metric-line"><span class="label">活跃</span><span class="num">{{ metric(data?.pool?.active) }}</span></div>
          <div class="metric-line"><span class="label">空闲</span><span class="num">{{ metric(data?.pool?.idle) }}</span></div>
          <div class="metric-line"><span class="label">上限</span><span class="num">{{ metric(data?.pool?.max) }}</span></div>
          <div class="metric-line">
            <span class="label">排队等待</span>
            <!-- pending 持续 >0 说明池小了或有慢 SQL 占着连接，标红提醒 -->
            <span class="num" :class="{ bad: (data?.pool?.pending ?? 0) > 0 }">{{ metric(data?.pool?.pending) }}</span>
          </div>
        </el-card>

        <el-card shadow="never" class="block">
          <template #header>慢接口</template>
          <div class="metric-line"><span class="label">阈值</span><span class="num">{{ msText(data?.slow?.thresholdMs) }}</span></div>
          <div class="metric-line"><span class="label">累计触发</span><span class="num">{{ metric(Math.round(data?.slow?.slowTotal ?? 0)) }}</span></div>
          <div class="metric-line"><span class="label">明细缓冲</span><span class="num">{{ (data?.slow?.recent || []).length }} 条</span></div>
          <p class="muted tip">同一条记录还走 WARN 日志（SLOW-API 档）与 Prometheus counter（im.slow.request.total），告警规则认后者。</p>
        </el-card>
      </div>

      <el-card shadow="never" class="block">
        <template #header>最近慢接口（时间倒序，进程内存环形缓冲，重启清零）</template>
        <el-table :data="data?.slow?.recent || []" max-height="320">
          <el-table-column label="时间" width="140">
            <template #default="{ row }">
              <span class="num">{{ formatListTime(row.time) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="方法" width="80" prop="method" />
          <el-table-column label="路径" min-width="240" prop="path" show-overflow-tooltip />
          <el-table-column label="状态" width="80">
            <template #default="{ row }">
              <span class="num">{{ row.status ?? EMPTY_TEXT }}</span>
            </template>
          </el-table-column>
          <el-table-column align="right" label="耗时" width="100">
            <template #default="{ row }">
              <span class="num slow">{{ row.durationMs }} ms</span>
            </template>
          </el-table-column>
          <el-table-column label="请求者" width="110">
            <template #default="{ row }">
              <span class="muted">{{ row.userId != null ? `#${row.userId}` : '匿名' }}</span>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="还没有慢接口记录——这是好消息" :image-size="60" />
          </template>
        </el-table>
      </el-card>
    </div>

    <!-- 日志磁盘水位（相对 im.log.total-size-cap 的保守参照，非整机磁盘） -->
    <el-card shadow="never" class="block">
      <template #header>
        <div class="card-head">
          <span>日志磁盘水位</span>
          <el-button link :loading="diskLoading" @click="loadDisk">刷新</el-button>
        </div>
      </template>
      <template v-if="disk">
        <el-progress :percentage="Math.min(disk.percent ?? 0, 100)" :status="diskStatus" :stroke-width="14" />
        <div class="metric-line">
          <span class="label">总占用 / 参照上限</span>
          <span class="num">{{ formatBytes(disk.totalBytes) }} / {{ disk.capText || EMPTY_TEXT }}</span>
        </div>
        <div class="metric-line">
          <span class="label">占比</span>
          <span class="num" :class="{ bad: (disk.percent ?? 0) >= 80 }">
            {{ disk.percent != null ? disk.percent + '%' : EMPTY_TEXT }}
            <span v-if="(disk.percent ?? 0) > 100" class="muted">（已超参照上限）</span>
          </span>
        </div>
        <div v-if="(disk.perChannel || []).length" class="chan-row">
          <el-tag v-for="c in disk.perChannel" :key="c.key" effect="plain" size="small">
            {{ c.label }}: {{ formatBytes(c.bytes) }}
          </el-tag>
        </div>
        <p class="muted tip">
          占比分母是 im.log.total-size-cap（单 appender 滚动上限）而非整机磁盘，可能 &gt;100%，是相对配置的保守参照。
          截至 {{ formatListTime(disk.at) }}{{ disk.cached ? '（缓存值）' : '' }}
        </p>
      </template>
      <el-empty v-else description="磁盘水位取不到" :image-size="60" />
    </el-card>

    <!-- 应用内系统告警（定时扫描写表，此处展示 + 确认；不依赖外部 Alertmanager） -->
    <el-card shadow="never" class="block">
      <template #header>
        <div class="card-head">
          <span class="alert-title">
            系统告警
            <el-badge v-if="firingCount" :value="firingCount" type="danger" class="firing-badge" />
          </span>
          <div class="alert-tools">
            <el-select v-model="alertQuery.status" class="alert-sel" @change="resetAndLoadAlerts">
              <el-option value="FIRING" label="未确认" />
              <el-option value="ACK" label="已确认" />
              <el-option value="" label="全部" />
            </el-select>
            <el-select v-model="alertQuery.type" class="alert-sel" clearable placeholder="全部类型" @change="resetAndLoadAlerts">
              <el-option value="ERROR_SPIKE" label="错误突增" />
              <el-option value="LOGIN_ANOMALY" label="登录异常" />
              <el-option value="TRANSCODE_FAIL" label="转码失败" />
              <el-option value="DISK_WATERMARK" label="磁盘水位" />
            </el-select>
            <el-button link :loading="alertsLoading" @click="loadAlerts">刷新</el-button>
          </div>
        </div>
      </template>
      <el-table v-loading="alertsLoading" :data="alerts" max-height="420">
        <el-table-column label="级别" width="90">
          <template #default="{ row }">
            <el-tag :type="severityType(row.severity)" effect="dark" size="small">{{ row.severity }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="100">
          <template #default="{ row }"><span class="muted">{{ typeLabel(row.type) }}</span></template>
        </el-table-column>
        <el-table-column label="标题" min-width="200" prop="title" show-overflow-tooltip />
        <el-table-column align="right" label="次数" width="70">
          <template #default="{ row }"><span class="num">{{ row.occurCount ?? EMPTY_TEXT }}</span></template>
        </el-table-column>
        <el-table-column label="最近命中" width="150">
          <template #default="{ row }"><span class="num">{{ formatListTime(row.lastTime) }}</span></template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.status === 'FIRING' ? 'danger' : 'info'" effect="plain" size="small">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'FIRING'" link type="primary" @click="onAck(row)">确认</el-button>
            <span v-else class="muted">{{ EMPTY_TEXT }}</span>
          </template>
        </el-table-column>
        <el-table-column type="expand">
          <template #default="{ row }">
            <pre class="detail-json">{{ prettyDetail(row.detail) }}</pre>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="当前筛选下没有告警——这是好消息" :image-size="60" />
        </template>
      </el-table>
      <el-pagination
        v-if="alertTotal > alertQuery.size"
        class="pager"
        layout="prev, pager, next, total"
        :current-page="alertQuery.current"
        :page-size="alertQuery.size"
        :total="alertTotal"
        @current-change="onAlertPage"
      />
    </el-card>

    <!-- 错误聚合（被动查看：同因异常归一簇，签名不含易变数字） -->
    <el-card shadow="never" class="block">
      <template #header>
        <div class="card-head">
          <span>错误聚合（error.log 尾窗按归一签名聚类）</span>
          <el-button link :loading="clustersLoading" @click="loadClusters">刷新</el-button>
        </div>
      </template>
      <el-table v-loading="clustersLoading" :data="clusters" max-height="420">
        <el-table-column align="right" label="次数" width="80">
          <template #default="{ row }"><span class="num bad">{{ row.count }}</span></template>
        </el-table-column>
        <el-table-column label="归一签名" min-width="260" prop="signature" show-overflow-tooltip />
        <el-table-column label="样本" min-width="260" prop="sample" show-overflow-tooltip />
        <el-table-column label="最近出现" width="170">
          <template #default="{ row }"><span class="num">{{ row.lastSeen || EMPTY_TEXT }}</span></template>
        </el-table-column>
        <template #empty>
          <el-empty description="尾窗内没有 ERROR——这是好消息" :image-size="60" />
        </template>
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ackAlert, fetchAlerts, fetchAlertsFiringCount, fetchErrorClusters, fetchLogDisk, fetchMonitorOverview } from '@/api/admin'
import { EMPTY_TEXT, formatBytes, formatFromNow, formatListTime, formatNumber, formatUptime } from '@/utils/format'

/**
 * 监控告警页（三期）。
 *
 * 手动刷新而不是自动轮询：先把「看得懂的一屏」做对，再谈「不用点刷新」。
 * 取数是内存读为主（MeterRegistry 现值 + 健康聚合里一个 SELECT 1），代价可控，
 * 但 60 秒轮询在一个只有管理员偶尔打开的页面上仍然是白烧。
 *
 * 所有指标格走同一个空值口径：null/undefined 显示「—」（metric/pctText/msText 都兜这件事），
 * 绝不把「取不到」渲染成 0。
 */
const data = ref(null)
const loading = ref(false)

// 磁盘水位 / 系统告警 / 错误聚合：各自独立 loading，共用顶部「刷新」一并重拉，也支持卡片内单独刷新
const disk = ref(null)
const diskLoading = ref(false)
const alerts = ref([])
const alertTotal = ref(0)
const firingCount = ref(0)
const alertsLoading = ref(false)
const alertQuery = reactive({ current: 1, size: 20, status: 'FIRING', type: '' })
const clusters = ref([])
const clustersLoading = ref(false)

// 80/95 与后端 disk-warn/critical-percent 默认值对齐，仅用于本页着色；权威判定在后端 scanner
const diskStatus = computed(() => {
  const pct = disk.value?.percent
  if (pct == null) {
    return ''
  }
  if (pct >= 95) {
    return 'exception'
  }
  return pct >= 80 ? 'warning' : 'success'
})

const health = computed(() => data.value?.health)

const heapStatus = computed(() => {
  const pct = data.value?.jvm?.heapPct
  if (pct == null) {
    return ''
  }
  if (pct >= 90) {
    return 'exception'
  }
  return pct >= 75 ? 'warning' : 'success'
})

/** 空值占位与千分位一步到位：数字类指标全走它 */
function metric(value) {
  if (value === null || value === undefined || Number.isNaN(value)) {
    return EMPTY_TEXT
  }
  return formatNumber(value)
}

function msText(value) {
  if (value === null || value === undefined || Number.isNaN(value)) {
    return EMPTY_TEXT
  }
  return `${Math.round(value)} ms`
}

/** processCpuPct 后端给的是 0~1 的小数，乘 100 显示；采不到为 null */
function pctText(value) {
  if (value === null || value === undefined || Number.isNaN(value)) {
    return EMPTY_TEXT
  }
  return `${(value * 100).toFixed(1)}%`
}

/** systemLoadAverage 的 -1 是「该 JDK 不支持采集」的意思，不是负载真为负，按取不到处理 */
function loadText(value) {
  if (value === null || value === undefined || Number.isNaN(value) || value < 0) {
    return EMPTY_TEXT
  }
  return value.toFixed(2)
}

async function load() {
  loading.value = true
  try {
    data.value = await fetchMonitorOverview()
  } catch {
    // 提示已由 request.js 弹过；保留上一次快照，刷新失败不等于服务宕了
  } finally {
    loading.value = false
  }
  // 三个新面板并行重拉，不阻塞主指标块
  loadDisk()
  loadAlerts()
  loadClusters()
}

async function loadDisk() {
  diskLoading.value = true
  try {
    disk.value = await fetchLogDisk()
  } catch {
    // 保留上一次水位读数
  } finally {
    diskLoading.value = false
  }
}

async function loadAlerts() {
  alertsLoading.value = true
  try {
    const res = await fetchAlerts({
      current: alertQuery.current,
      size: alertQuery.size,
      status: alertQuery.status || undefined,
      type: alertQuery.type || undefined
    })
    alerts.value = res?.records || []
    alertTotal.value = res?.total || 0
  } catch {
    // 保留上一次列表
  } finally {
    alertsLoading.value = false
  }
  loadFiringCount()
}

async function loadFiringCount() {
  try {
    firingCount.value = (await fetchAlertsFiringCount()) || 0
  } catch {
    // 红点计数取不到不影响列表展示，静默
  }
}

function resetAndLoadAlerts() {
  alertQuery.current = 1
  loadAlerts()
}

function onAlertPage(page) {
  alertQuery.current = page
  loadAlerts()
}

async function onAck(row) {
  try {
    await ElMessageBox.confirm(`确认告警「${row.title}」？确认会记下你的账号与时刻。`, '确认告警', { type: 'warning' })
  } catch {
    return
  }
  try {
    await ackAlert(row.id)
    ElMessage.success('已确认')
    loadAlerts()
  } catch {
    // 非 FIRING / 已被他人确认等，后端拒绝并弹提示
  }
}

async function loadClusters() {
  clustersLoading.value = true
  try {
    clusters.value = (await fetchErrorClusters()) || []
  } catch {
    // 保留上一次聚类结果
  } finally {
    clustersLoading.value = false
  }
}

function severityType(severity) {
  const s = (severity || '').toUpperCase()
  if (s === 'CRITICAL') {
    return 'danger'
  }
  return s === 'WARN' ? 'warning' : 'info'
}

function typeLabel(type) {
  return { ERROR_SPIKE: '错误突增', LOGIN_ANOMALY: '登录异常', TRANSCODE_FAIL: '转码失败', DISK_WATERMARK: '磁盘水位' }[type] || type
}

function statusLabel(status) {
  return { FIRING: '未确认', ACK: '已确认', RESOLVED: '已恢复' }[status] || status
}

/** detail 是后端原样回传的结构化 JSON 串，展开时美化；不是合法 JSON 就原样显示 */
function prettyDetail(detail) {
  if (!detail) {
    return EMPTY_TEXT
  }
  try {
    return JSON.stringify(JSON.parse(detail), null, 2)
  } catch {
    return detail
  }
}

onMounted(load)
</script>

<style scoped>
.page-title {
  font-size: 18px;
  margin: 0;
}

.hint {
  margin-bottom: 16px;
}

.grid {
  display: grid;
  gap: 16px;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  margin-bottom: 16px;
}

.block {
  margin-bottom: 0;
}

.grid .block {
  margin-bottom: 0;
}

/* 主 v-loading 块之后的三张卡（磁盘/告警/聚合）是 .monitor 直接子元素，彼此留缝 */
.monitor > .block {
  margin-top: 16px;
}

.card-head {
  align-items: center;
  display: flex;
  justify-content: space-between;
}

.health-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.up {
  margin: 12px 0 0;
}

.metric-line {
  display: flex;
  justify-content: space-between;
  line-height: 2;
}

.metric-line .label {
  color: #909399;
}

.heap-bar {
  margin: 4px 0 8px;
}

.bad {
  color: #f56c6c;
}

.slow {
  color: #e6a23c;
}

.tip {
  font-size: 12px;
  line-height: 1.6;
  margin: 8px 0 0;
}

.chan-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}

.alert-title {
  align-items: center;
  display: inline-flex;
  gap: 8px;
}

.firing-badge {
  margin-right: 8px;
}

.alert-tools {
  align-items: center;
  display: flex;
  gap: 8px;
}

.alert-sel {
  width: 130px;
}

.pager {
  justify-content: flex-end;
  margin-top: 12px;
}

.detail-json {
  color: #606266;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
  margin: 0;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
