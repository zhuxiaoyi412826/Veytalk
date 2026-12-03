<template>
  <div class="logs">
    <div class="toolbar">
      <h2 class="page-title">日志管理</h2>
      <span class="grow" />
      <el-button :loading="filesLoading" @click="loadFiles">
        <el-icon><Refresh /></el-icon>
        <span>刷新清单</span>
      </el-button>
    </div>

    <el-alert
      class="hint"
      :closable="false"
      type="info"
      title="只尾读、不下载；只认白名单档位、不传路径"
      description="前端永远只把 key（如 error）发给后端，路径映射表写死在服务端，这是路径穿越防线的主要一层。尾读行数有上限，关键词只在本页尾读窗口内过滤——不是全文件搜索。带日期的归档可在右侧选日期翻阅（保留期内），跨多文件的深挖仍该登录服务器 grep。日志原文可能含手机号等个人信息，别截图外发。"
    />

    <div class="cols">
      <el-card shadow="never" class="files">
        <template #header>日志档位</template>
        <el-table
          v-loading="filesLoading"
          :data="files"
          size="small"
          highlight-current-row
          @row-click="pickFile"
        >
          <el-table-column label="档" min-width="120">
            <template #default="{ row }">
              <div class="file-text">
                <span class="ellipsis">{{ row.label }}</span>
                <span class="muted code">{{ row.relPath }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="大小" width="90">
            <template #default="{ row }">
              <span class="num">{{ row.exists ? formatBytes(row.sizeBytes) : EMPTY_TEXT }}</span>
            </template>
          </el-table-column>
          <el-table-column label="修改" width="110">
            <template #default="{ row }">
              <span class="num">{{ row.exists ? formatListTime(row.lastModified) : EMPTY_TEXT }}</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="70">
            <template #default="{ row }">
              <el-tag :type="row.exists ? 'success' : 'info'" effect="plain" size="small">
                {{ row.exists ? '有' : '空' }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
        <p class="muted note">「空」表示这个档还没产生过内容（比如从没见过慢 SQL），不是错误。</p>
      </el-card>

      <el-card shadow="never" class="viewer">
        <template #header>
          <div class="viewer-head">
            <span>{{ current ? `尾读：${current.label}` : '尾读：先从左边选一个档' }}</span>
            <el-tag v-if="current?.sensitive" type="warning" effect="plain" size="small">敏感档</el-tag>
          </div>
        </template>
        <div class="read-bar">
          <el-select v-model="read.source" class="source" @change="onSourceChange">
            <el-option value="" label="当天（进行中）" />
            <el-option
              v-for="a in archives"
              :key="a.fileName"
              :value="a.date + ':' + a.index"
              :label="`归档 ${a.date} 第${a.index + 1}段（${formatBytes(a.sizeBytes)}）`"
            />
          </el-select>
          <el-select v-model="read.tail" class="tail" @change="loadContent">
            <el-option :value="200" label="最近 200 行" />
            <el-option :value="500" label="最近 500 行" />
            <el-option :value="1000" label="最近 1000 行" />
            <el-option :value="2000" label="最近 2000 行" />
          </el-select>
          <el-input
            v-model="read.keyword"
            :maxlength="50"
            clearable
            class="kw"
            placeholder="窗口内过滤关键词（回车）"
            @keyup.enter="loadContent"
            @clear="loadContent"
          />
          <el-button :disabled="!current" :loading="contentLoading" @click="loadContent">读取</el-button>
        </div>

        <div v-loading="contentLoading" class="content">
          <template v-if="content && content.exists && (content.lines || []).length">
            <pre class="lines">{{ content.lines.join('\n') }}</pre>
          </template>
          <el-empty
            v-else
            :description="content ? (content.exists ? '窗口里没有内容（或被关键词过滤光了）' : '这个档还不存在') : '选一个日志档再读取'"
            :image-size="60"
          />
        </div>

        <div v-if="content" class="muted meta">
          <span>{{ content.relPath }} · 返回 {{ content.returnedLines ?? 0 }} 行</span>
          <span v-if="content.truncated" class="bad">（已达尾读上限，还有更早的内容没给）</span>
          <span v-if="content.filterNote"> · {{ content.filterNote }}</span>
        </div>
      </el-card>
    </div>

    <el-card shadow="never" class="trace">
      <template #header>
        <div class="viewer-head">
          <span>全链路检索（traceId / userId 跨档拉一条时间线）</span>
        </div>
      </template>
      <el-alert
        class="hint"
        :closable="false"
        type="info"
        title="traceId 与 userId 至少填一个（都在时 AND 收窄）"
        description="不依赖 ELK：对 info/warn/error/慢SQL/慢接口 五个档各取尾部若干行，按行首时间戳匹配后跨档归并升序。每档只扫 trace-scan-lines 行，命中总数超上限会截断并明说。带日期则扫该天已滚存的归档分段。"
      />
      <div class="read-bar">
        <el-input v-model="traceForm.traceId" clearable class="trace-in" placeholder="traceId" @keyup.enter="loadTrace" />
        <el-input v-model="traceForm.userId" clearable class="trace-in" placeholder="userId" @keyup.enter="loadTrace" />
        <el-date-picker
          v-model="traceForm.date"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="归档日期（空=当天）"
          class="trace-date"
        />
        <el-select v-model="traceForm.scanLines" class="tail">
          <el-option :value="2000" label="每档 2000 行" />
          <el-option :value="5000" label="每档 5000 行" />
          <el-option :value="10000" label="每档 10000 行" />
        </el-select>
        <el-button type="primary" :loading="traceLoading" @click="loadTrace">检索</el-button>
      </div>

      <div v-loading="traceLoading" class="trace-body">
        <template v-if="traceResult && (traceResult.entries || []).length">
          <p class="muted note">
            命中 {{ traceResult.matched }} 条，展示 {{ traceResult.entries.length }} 条
            <span v-if="traceResult.truncated" class="bad">（已截断，仅最近部分）</span>
            · 扫了 {{ traceResult.scannedChannels }}
            <span v-if="traceResult.date"> · 归档 {{ traceResult.date }}</span>
          </p>
          <div class="timeline">
            <div v-for="(e, i) in traceResult.entries" :key="i" class="tl-row">
              <span class="tl-ts num">{{ e.ts }}</span>
              <el-tag :type="levelTagType(e.level)" effect="dark" size="small" class="tl-level">{{ e.level }}</el-tag>
              <el-tag type="info" effect="plain" size="small" class="tl-chan">{{ channelLabel(e.channel) }}</el-tag>
              <span class="tl-msg">{{ e.message }}</span>
            </div>
          </div>
        </template>
        <el-empty
          v-else
          :description="traceResult ? (traceResult.matched ? '命中但未落在展示窗口' : '没匹配到（traceId/userId 在尾窗内没出现）') : '填 traceId 或 userId 后检索'"
          :image-size="60"
        />
      </div>
    </el-card>

    <el-card shadow="never" class="trace">
      <template #header>
        <div class="viewer-head">
          <span>中间件运行体检（Redis / MySQL 走已有连接实时查询，非日志文件）</span>
        </div>
      </template>
      <el-alert
        class="hint"
        :closable="false"
        type="info"
        title="只读运行时查询，零 DDL；按需点刷新，不常驻轮询"
        description="数据来自应用已有的 Lettuce / JDBC 连接（Redis：INFO / CONFIG GET / SLOWLOG GET；MySQL：SHOW GLOBAL VARIABLES / STATUS / PROCESSLIST，log_output 含 TABLE 时再读 mysql.slow_log）。MySQL/Redis 在独立容器，应用读不到它们的服务器日志文件，所以查的是运行时状态而非文件。慢命令 / SQL 文本 / processlist Info 已过 PII 兜底，被遮的数字中段是有意为之。"
      />

      <div class="mw-cols">
        <div class="mw-block">
          <div class="mw-head">
            <h3 class="mw-title">Redis</h3>
            <el-button size="small" :loading="redisLoading" @click="loadRedis">
              <el-icon><Refresh /></el-icon>
              <span>刷新</span>
            </el-button>
          </div>
          <el-alert
            v-if="redis && !redis.available"
            :closable="false"
            type="warning"
            title="Redis 运行时不可用"
            :description="redis.note || '这次没取到运行时信息（未配置 / 命令被禁用），不代表 Redis 本身有问题'"
          />
          <template v-else-if="redis">
            <el-descriptions :column="2" size="small" border class="mw-desc">
              <el-descriptions-item v-for="m in REDIS_METRICS" :key="m.k" :label="m.label">
                <span class="num">{{ redis.info?.[m.k] ?? EMPTY_TEXT }}</span>
              </el-descriptions-item>
            </el-descriptions>
            <p v-if="redis.note" class="muted note">{{ redis.note }}</p>
            <div class="mw-sub">慢命令（SLOWLOG GET）</div>
            <el-table :data="redis.slowCommands || []" size="small" max-height="220" empty-text="无慢命令或 SLOWLOG 不可用">
              <el-table-column label="耗时" width="100">
                <template #default="{ row }"><span class="num">{{ formatMicros(row.durationMicros) }}</span></template>
              </el-table-column>
              <el-table-column label="时间" width="150">
                <template #default="{ row }"><span class="num">{{ formatEpochSec(row.timestampSeconds) }}</span></template>
              </el-table-column>
              <el-table-column label="命令" min-width="200">
                <template #default="{ row }"><span class="code clamp2">{{ row.command }}</span></template>
              </el-table-column>
            </el-table>
            <div class="mw-sub">CONFIG（关注项，取不到的不显示）</div>
            <el-descriptions v-if="Object.keys(redis.config || {}).length" :column="2" size="small" border class="mw-desc">
              <el-descriptions-item v-for="(v, k) in redis.config" :key="k" :label="k">
                <span class="code">{{ v }}</span>
              </el-descriptions-item>
            </el-descriptions>
            <p v-else class="muted note">CONFIG GET 不可用（很多云 Redis / 加固部署会禁用此命令）</p>
          </template>
          <el-empty v-else :image-size="50" description="点「刷新」查询 Redis" />
        </div>

        <div class="mw-block">
          <div class="mw-head">
            <h3 class="mw-title">MySQL</h3>
            <el-button size="small" :loading="mysqlLoading" @click="loadMysql">
              <el-icon><Refresh /></el-icon>
              <span>刷新</span>
            </el-button>
          </div>
          <el-alert
            v-if="mysql && !mysql.available"
            :closable="false"
            type="warning"
            title="MySQL 运行时不可用"
            :description="mysql.note || '这次没取到运行时信息（连接不可用 / 语句被拒）'"
          />
          <template v-else-if="mysql">
            <el-descriptions :column="2" size="small" border class="mw-desc">
              <el-descriptions-item v-for="m in MYSQL_METRICS" :key="m.k" :label="m.label">
                <span class="num">{{ (mysql.status?.[m.k] ?? mysql.variables?.[m.k]) || EMPTY_TEXT }}</span>
              </el-descriptions-item>
            </el-descriptions>
            <p v-if="mysql.note" class="muted note">{{ mysql.note }}</p>
            <div class="mw-sub">
              慢查询（mysql.slow_log）
              <el-tag v-if="!mysql.slowLogReadable" type="info" effect="plain" size="small">不可读，看 SQL/slow-sql.log 档</el-tag>
            </div>
            <el-table v-if="mysql.slowLogReadable" :data="mysql.slowQueries || []" size="small" max-height="220" empty-text="无慢查询记录">
              <el-table-column label="开始" width="150">
                <template #default="{ row }"><span class="num">{{ row.startTime }}</span></template>
              </el-table-column>
              <el-table-column label="耗时" width="90">
                <template #default="{ row }"><span class="num">{{ row.queryTime }}</span></template>
              </el-table-column>
              <el-table-column label="扫描" width="80">
                <template #default="{ row }"><span class="num">{{ row.rowsExamined ?? EMPTY_TEXT }}</span></template>
              </el-table-column>
              <el-table-column label="SQL" min-width="200">
                <template #default="{ row }"><span class="code clamp2">{{ row.sqlText }}</span></template>
              </el-table-column>
            </el-table>
            <div class="mw-sub">
              当前连接（SHOW FULL PROCESSLIST）
              <span v-if="mysql.processTruncated" class="bad">（已截断，仅前 {{ (mysql.processList || []).length }} 行）</span>
            </div>
            <el-table :data="mysql.processList || []" size="small" max-height="260" empty-text="无连接">
              <el-table-column prop="id" label="ID" width="80" />
              <el-table-column prop="user" label="用户" width="90" show-overflow-tooltip />
              <el-table-column prop="db" label="库" width="90" show-overflow-tooltip />
              <el-table-column prop="command" label="状态" width="80" />
              <el-table-column label="时长" width="70">
                <template #default="{ row }"><span class="num">{{ row.time ?? EMPTY_TEXT }}</span></template>
              </el-table-column>
              <el-table-column prop="state" label="阶段" width="110" show-overflow-tooltip />
              <el-table-column label="Info" min-width="180">
                <template #default="{ row }"><span class="code clamp2">{{ row.info }}</span></template>
              </el-table-column>
            </el-table>
          </template>
          <el-empty v-else :image-size="50" description="点「刷新」查询 MySQL" />
        </div>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { fetchLogArchives, fetchLogContent, fetchLogFiles, fetchLogTrace, fetchMiddlewareMysql, fetchMiddlewareRedis } from '@/api/admin'
import { EMPTY_TEXT, formatBytes, formatListTime } from '@/utils/format'

/**
 * 日志管理页（三期，五期·路线 1 加归档浏览）。
 *
 * 左列是七个逻辑档的清单，右列是尾读查看器。两列都手动触发、不自动轮询——
 * 这是排障页不是驾驶舱，「刷一下看新行」的点一下成本比常驻定时器低。
 *
 * 数据源下拉：默认读当天活动文件；选归档日期后读对应的 name-yyyy-MM-dd.N.log。
 * 归档清单按档懒加载（切档时拉一次），切档同时把数据源拨回当天——
 * 上一个档的日期对下一个档未必存在，留着只会读出一个让人误以为「没日志」的空页。
 *
 * 行序：后端返回与文件一致（旧→新），最后一行在最下面，和 tail -f 的肌肉记忆一致，
 * 前端不再倒序。
 *
 * 关键词只在本次尾读窗口内做不区分大小写过滤（后端注释里钉死的口径），
 * 空结果可能是「窗口里没有」也可能是「被过滤光了」，占位文案两种都说。
 */
const files = ref([])
const filesLoading = ref(false)
const current = ref(null)

const archives = ref([])
const content = ref(null)
const contentLoading = ref(false)
const read = reactive({ tail: 200, keyword: '', source: '' })

async function loadFiles() {
  filesLoading.value = true
  try {
    files.value = await fetchLogFiles()
    // 默认选中第一个存在的档，减少一次点击；全都不存在就留在空态
    if (!current.value) {
      const first = files.value.find((f) => f.exists) || files.value[0]
      if (first) {
        pickFile(first)
      }
    }
  } catch {
    // 接口层已弹提示
  } finally {
    filesLoading.value = false
  }
}

function pickFile(row) {
  if (!row || !row.key) {
    return
  }
  current.value = row
  read.source = ''
  archives.value = []
  loadArchives(row.key)
  loadContent()
}

async function loadArchives(key) {
  try {
    archives.value = await fetchLogArchives(key) || []
  } catch {
    // 归档清单拉不到不影响读当天文件，静默降级成只有「当天」一个选项
    archives.value = []
  }
}

function onSourceChange() {
  loadContent()
}

async function loadContent() {
  if (!current.value) {
    return
  }
  contentLoading.value = true
  try {
    // source 形如 '2026-10-14:0'；空串是当天活动文件
    const [date, index] = read.source ? read.source.split(':') : []
    content.value = await fetchLogContent(current.value.key, read.tail, read.keyword?.trim(), date, index)
  } catch {
    // 保留上一次读到的内容：读取失败不等于日志被删了
  } finally {
    contentLoading.value = false
  }
}

/**
 * 全链路检索面板（日志管理企业化增强）。
 *
 * traceId 与 userId 至少填一个，都在时后端按 AND 收窄；两个都空前端就拦下，
 * 省一次注定 400 的往返。date 空=扫当天活动文件，非空=扫该天已滚存的归档分段。
 * scanLines 是「每档」扫描上限（后端还会再夹一次配置上限），命中总数超上限后端截断并回 truncated。
 */
const traceForm = reactive({ traceId: '', userId: '', date: '', scanLines: 2000 })
const traceResult = ref(null)
const traceLoading = ref(false)

async function loadTrace() {
  const traceId = traceForm.traceId?.trim()
  const userId = traceForm.userId?.trim()
  if (!traceId && !userId) {
    ElMessage.warning('traceId 与 userId 至少填一个')
    return
  }
  traceLoading.value = true
  try {
    traceResult.value = await fetchLogTrace(traceId, userId, traceForm.date, traceForm.scanLines)
  } catch {
    // 接口层已弹提示，保留上一次结果不清空，免得把刚看到的时间线弄丢
  } finally {
    traceLoading.value = false
  }
}

/** level → el-tag 着色：ERROR 红 / WARN 橙 / INFO 绿，其余（含 DEBUG）灰 */
function levelTagType(level) {
  const l = (level || '').toUpperCase()
  if (l === 'ERROR') {
    return 'danger'
  }
  if (l === 'WARN' || l === 'WARNING') {
    return 'warning'
  }
  if (l === 'INFO') {
    return 'success'
  }
  return 'info'
}

/** channel key → 中文档名，与左列档位口径对齐（后端回的是内部 key） */
const CHANNEL_LABELS = { info: '运行', warn: '告警', error: '错误', slowSql: '慢SQL', slowApi: '慢接口', debug: '调试' }
function channelLabel(ch) {
  return CHANNEL_LABELS[ch] || ch
}

/**
 * 中间件运行体检面板（Redis / MySQL 实时查询）。
 *
 * 与上面的日志尾读同一取向：手动点一下才查，不常驻轮询——SLOWLOG / PROCESSLIST 每调一次
 * 都真打一趟中间件，高频刷会给本就繁忙的实例雪上加霜。取不到（available=false）不报错，只弹 note。
 * 指标白名单写在前端：后端 info/status/variables 是全量 Map，这里只挑「体检要看的那几项」。
 */
const redis = ref(null)
const redisLoading = ref(false)
const mysql = ref(null)
const mysqlLoading = ref(false)

// Redis INFO 里最该一眼看到的运行指标（key 是 Redis info 字段原名）
const REDIS_METRICS = [
  { k: 'redis_version', label: '版本' },
  { k: 'uptime_in_days', label: '已运行(天)' },
  { k: 'connected_clients', label: '客户端连接' },
  { k: 'used_memory_human', label: '内存占用' },
  { k: 'maxmemory_human', label: '内存上限' },
  { k: 'instantaneous_ops_per_sec', label: 'OPS(瞬时)' },
  { k: 'keyspace_hits', label: '命中次数' },
  { k: 'keyspace_misses', label: '未中次数' },
  { k: 'evicted_keys', label: '逐出键数' },
  { k: 'db0', label: 'db0 键数' }
]
// MySQL 体检头部指标：先从 status 找，找不到再从 variables 找（max_connections 是变量、Threads_* 是状态）
const MYSQL_METRICS = [
  { k: 'version', label: '版本' },
  { k: 'Uptime', label: '已运行(秒)' },
  { k: 'Threads_connected', label: '当前连接' },
  { k: 'Threads_running', label: '活跃线程' },
  { k: 'max_connections', label: '连接上限' },
  { k: 'Max_used_connections', label: '峰值连接' },
  { k: 'Slow_queries', label: '累计慢查询' },
  { k: 'slow_query_log', label: '慢日志开关' },
  { k: 'log_output', label: '慢日志输出' },
  { k: 'long_query_time', label: '慢查询阈值(s)' }
]

async function loadRedis() {
  redisLoading.value = true
  try {
    redis.value = await fetchMiddlewareRedis()
  } catch {
    // 接口层已弹提示；保留上一次结果，失败不等于 Redis 挂了
  } finally {
    redisLoading.value = false
  }
}

async function loadMysql() {
  mysqlLoading.value = true
  try {
    mysql.value = await fetchMiddlewareMysql()
  } catch {
    // 同上，后端已对分段失败做降级，这里只是整请求级别的兜网
  } finally {
    mysqlLoading.value = false
  }
}

/** 微秒耗时人读化：<1ms 显 µs，<1s 显 ms，否则显 s */
function formatMicros(micros) {
  if (micros == null || isNaN(micros)) {
    return EMPTY_TEXT
  }
  if (micros < 1000) {
    return `${micros} µs`
  }
  if (micros < 1000000) {
    return `${(micros / 1000).toFixed(1)} ms`
  }
  return `${(micros / 1000000).toFixed(2)} s`
}

/** Unix 秒 → 本地 yyyy-MM-dd HH:mm:ss */
function formatEpochSec(sec) {
  if (!sec) {
    return EMPTY_TEXT
  }
  const d = new Date(sec * 1000)
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

onMounted(loadFiles)
</script>

<style scoped>
.page-title {
  font-size: 18px;
  margin: 0;
}

.hint {
  margin-bottom: 16px;
}

.cols {
  align-items: start;
  display: grid;
  gap: 16px;
  grid-template-columns: minmax(360px, 460px) minmax(0, 1fr);
}

.file-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.code {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
}

.note {
  font-size: 12px;
  line-height: 1.6;
  margin: 12px 0 0;
}

.viewer-head {
  align-items: center;
  display: flex;
  gap: 8px;
  justify-content: space-between;
}

.read-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}

.source {
  width: 230px;
}

.tail {
  width: 150px;
}

.kw {
  flex: 1;
  max-width: 320px;
}

.content {
  background: #1e1e1e;
  border-radius: 6px;
  min-height: 320px;
  overflow: auto;
  max-height: 560px;
  padding: 12px;
}

.lines {
  color: #d4d4d4;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
  line-height: 1.7;
  margin: 0;
  white-space: pre-wrap;
  word-break: break-all;
}

.meta {
  font-size: 12px;
  margin-top: 8px;
}

.bad {
  color: #e6a23c;
}

.trace {
  margin-top: 16px;
}

.trace-in {
  width: 200px;
}

.trace-date {
  width: 180px;
}

.trace-body {
  min-height: 120px;
}

.timeline {
  border-left: 2px solid #ebeef5;
  margin-left: 4px;
  padding-left: 16px;
}

.tl-row {
  align-items: baseline;
  display: flex;
  gap: 8px;
  padding: 4px 0;
}

.tl-ts {
  color: #909399;
  flex: none;
  font-size: 12px;
  white-space: nowrap;
}

.tl-level,
.tl-chan {
  flex: none;
}

.tl-msg {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
  min-width: 0;
  word-break: break-all;
}

.mw-cols {
  display: grid;
  gap: 20px;
  grid-template-columns: repeat(auto-fit, minmax(340px, 1fr));
  align-items: start;
}

.mw-block {
  min-width: 0;
}

.mw-head {
  align-items: center;
  display: flex;
  justify-content: space-between;
  margin-bottom: 8px;
}

.mw-title {
  font-size: 15px;
  margin: 0;
}

.mw-sub {
  color: #606266;
  font-size: 13px;
  font-weight: 600;
  margin: 14px 0 6px;
}

.mw-desc {
  margin-top: 4px;
}

.clamp2 {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  overflow: hidden;
  word-break: break-all;
}

@media (max-width: 1100px) {
  .cols {
    grid-template-columns: 1fr;
  }
}
</style>
