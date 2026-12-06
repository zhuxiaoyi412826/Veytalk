<template>
  <div class="audit">
    <div class="toolbar">
      <h2 class="page-title">操作审计</h2>
      <span class="grow" />
      <el-button :loading="verifying" type="warning" plain @click="runVerify">
        <el-icon><Lock /></el-icon>
        <span>哈希链验真</span>
      </el-button>
    </div>

    <el-alert
      class="hint"
      :closable="false"
      type="info"
      title="这里记录的是「管理员在后台干了什么」：只读 + 验链，后端没有任何删除或修改端点"
      description="每一行都带 prevHash / rowHash 前后咬合成链：删一行、改一格内容或插一行重排，验链都会指出第一个断点。params 入库前已脱敏截断（密码 / token 一类只留 ***）；验链是 O(n) 全表计算，手动点，别挂轮询。"
    />

    <div class="filters">
      <el-input
        v-model="query.keyword"
        :maxlength="50"
        class="keyword"
        clearable
        placeholder="管理员名 / 对象 / URI 关键词"
        @clear="reload"
        @keyup.enter="reload"
      >
        <template #prefix>
          <el-icon><Search /></el-icon>
        </template>
      </el-input>
      <el-input
        v-model="query.module"
        :maxlength="32"
        class="mini"
        clearable
        placeholder="模块，如 wallet"
        @clear="reload"
        @keyup.enter="reload"
      />
      <el-input
        v-model="query.action"
        :maxlength="64"
        class="mini"
        clearable
        placeholder="动作，如 批量调账"
        @clear="reload"
        @keyup.enter="reload"
      />
      <el-select v-model="query.result" class="status" clearable placeholder="全部结果" @change="reload">
        <el-option :value="1" label="成功" />
        <el-option :value="0" label="失败" />
      </el-select>
      <el-date-picker
        v-model="range"
        type="datetimerange"
        class="range"
        value-format="YYYY-MM-DDTHH:mm:ss"
        start-placeholder="开始时间"
        end-placeholder="结束时间"
        @change="reload"
      />
      <el-button :loading="loading" @click="reload">
        <el-icon><Refresh /></el-icon>
        <span>查询</span>
      </el-button>
      <span class="muted">固定按链序号倒序（最新在前）</span>
    </div>

    <el-card shadow="never">
      <el-table v-loading="loading" :data="rows" @expand-change="onExpand">
        <!-- 展开行拉详情：列表接口对 params 有截断，验链字段也要原文才看得懂链断在哪 -->
        <el-table-column type="expand">
          <template #default="{ row }">
            <div v-loading="row._detailLoading" class="detail">
              <div class="detail-block">
                <div class="detail-label">请求参数（入库前已脱敏截断）</div>
                <pre class="detail-pre">{{ row._detail?.params || EMPTY_TEXT }}</pre>
              </div>
              <div v-if="row._detail?.errorMsg" class="detail-block">
                <div class="detail-label error">错误信息</div>
                <pre class="detail-pre">{{ row._detail.errorMsg }}</pre>
              </div>
              <div class="detail-block">
                <div class="detail-label">接口</div>
                <div>{{ row._detail?.method }} {{ row._detail?.uri }}</div>
              </div>
              <div class="detail-block mono">
                <div class="detail-label">哈希链（改一个字符，重算就对不上）</div>
                <div>prevHash: {{ row._detail?.prevHash || EMPTY_TEXT }}</div>
                <div>rowHash : {{ row._detail?.rowHash || EMPTY_TEXT }}</div>
              </div>
              <div class="detail-meta">
                <span>操作人：{{ row._detail?.adminName || '已注销' }}（#{{ row.adminId }}）</span>
                <span>耗时：{{ row._detail?.costMs ?? EMPTY_TEXT }} ms</span>
                <span>IP：{{ row._detail?.clientIp || EMPTY_TEXT }}</span>
                <span v-if="row._detail?.critical === 1">高危操作（留痕失败会中止请求）</span>
                <span>时间：{{ formatDateTime(row._detail?.createTime) }}</span>
              </div>
              <div class="detail-ua">{{ row._detail?.userAgent || EMPTY_TEXT }}</div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="链序号" width="90">
          <template #default="{ row }">
            <span class="num">{{ row.seq }}</span>
          </template>
        </el-table-column>
        <el-table-column label="管理员" width="130">
          <template #default="{ row }">
            <span class="ellipsis">{{ row.adminName || '已注销' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="模块" width="110">
          <template #default="{ row }">
            <el-tag effect="plain" size="small">{{ row.module }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="动作" width="150">
          <template #default="{ row }">
            <span class="ellipsis">{{ row.action }}</span>
          </template>
        </el-table-column>
        <el-table-column label="对象" min-width="180">
          <template #default="{ row }">
            <span class="ellipsis muted">{{ row.target || EMPTY_TEXT }}</span>
          </template>
        </el-table-column>
        <el-table-column label="结果" width="90">
          <template #default="{ row }">
            <el-tag :type="resultTag(row.result)" effect="plain" size="small">
              {{ row.result === 1 ? '成功' : '失败' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="耗时" width="90">
          <template #default="{ row }">
            <span class="num">{{ row.costMs ?? EMPTY_TEXT }}</span>
          </template>
        </el-table-column>
        <el-table-column label="IP" width="130">
          <template #default="{ row }">
            <span class="ellipsis num">{{ row.clientIp || EMPTY_TEXT }}</span>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="120">
          <template #default="{ row }">
            <span class="num">{{ formatListTime(row.createTime) }}</span>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有审计记录（注解铺设后新产生的写操作才会留痕）" :image-size="80" />
        </template>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="query.current"
          v-model:page-size="query.size"
          :page-sizes="[10, 20, 50]"
          :total="total"
          layout="total, sizes, prev, pager, next"
          @size-change="reload"
          @current-change="load"
        />
      </div>
    </el-card>

    <el-dialog v-model="verify.visible" title="哈希链验真结果" width="520px">
      <el-result
        v-if="verify.data"
        :icon="verify.data.ok ? 'success' : 'error'"
        :title="verify.data.ok ? '链完整' : '链异常'"
        :sub-title="verify.data.message"
      >
        <template #extra>
          <div class="verify-stat">
            <span>库内总行数：<b class="num">{{ verify.data.total }}</b></span>
            <span>本次校验：<b class="num">{{ verify.data.checked }}</b> 行{{ verify.data.checked < verify.data.total ? '（截断上限 2 万）' : '' }}</span>
            <span v-if="!verify.data.ok && verify.data.brokenSeq != null">
              首个异常 seq：<b class="num">{{ verify.data.brokenSeq }}</b>（{{ verify.data.brokenType }}）
            </span>
          </div>
        </template>
      </el-result>
      <template #footer>
        <el-button type="primary" @click="verify.visible = false">知道了</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import {
  fetchAdminAuditDetail,
  fetchAdminAuditPage,
  verifyAdminAuditChain
} from '@/api/admin'
import { EMPTY_TEXT, formatDateTime, formatListTime } from '@/utils/format'

/**
 * 操作审计（V1.0.12 / 权限点 135）。
 *
 * 整页没有任何写按钮——这是设计的一部分：审计表「只能追加」的叙事要一路贯穿到 UI，
 * 拿到全权限的账号在这里也抹不掉一行。唯一主动作是「哈希链验真」（POST /verify），
 * 它只重算不改数据，行数大时是一次全表扫，所以放工具条而不放进每行操作里。
 *
 * 行展开时才调详情接口：列表页一屏二十行，若每行都带 params 原文与两组哈希，
 * 翻页带宽就浪费在大概率没人看的长字段上。
 */
const rows = ref([])
const total = ref(0)
const loading = ref(false)
const verifying = ref(false)

const query = reactive({ keyword: '', module: '', action: '', result: undefined, startTime: undefined, endTime: undefined, current: 1, size: 20 })
const range = ref(null)
const verify = reactive({ visible: false, data: null })

async function load() {
  loading.value = true
  try {
    query.startTime = range.value?.[0]
    query.endTime = range.value?.[1]
    const page = await fetchAdminAuditPage({
      keyword: query.keyword || undefined,
      module: query.module || undefined,
      action: query.action || undefined,
      result: query.result,
      startTime: query.startTime,
      endTime: query.endTime,
      current: query.current,
      size: query.size
    })
    rows.value = page.records || []
    total.value = Number(page.total) || 0
  } catch {
    // 提示已由 request.js 弹过；保留上一次的结果，不把列表清成空白
  } finally {
    loading.value = false
  }
}

function reload() {
  query.current = 1
  load()
}

/** 展开时拉一次详情缓存到行上；收起再展开不重复请求（审计行不可变，缓存永远新鲜） */
async function onExpand(row, expanded) {
  if (!expanded || row._detail) {
    return
  }
  row._detailLoading = true
  try {
    row._detail = await fetchAdminAuditDetail(row.id)
  } catch {
    // 已提示；_detail 留空，再展开一次会重试
  } finally {
    row._detailLoading = false
  }
}

async function runVerify() {
  verifying.value = true
  try {
    verify.data = await verifyAdminAuditChain()
    verify.visible = true
  } catch {
    // 已提示
  } finally {
    verifying.value = false
  }
}

/** 失败行要用 danger 催看：写操作失败可能意味着越权尝试或半截状态，是审计页最该盯的东西 */
function resultTag(result) {
  return result === 1 ? 'success' : 'danger'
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

.filters {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 12px;
}

.keyword {
  width: 220px;
}

.mini {
  width: 150px;
}

.status {
  width: 120px;
}

.range {
  max-width: 400px;
}

.detail {
  padding: 4px 48px 12px;
}

.detail-block {
  margin-bottom: 10px;
}

.detail-label {
  color: #909399;
  font-size: 12px;
  margin-bottom: 4px;
}

.detail-label.error {
  color: #f56c6c;
}

.detail-pre {
  background: #fafafa;
  border-radius: 4px;
  margin: 0;
  padding: 8px 12px;
  white-space: pre-wrap;
  word-break: break-all;
}

.mono {
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
  word-break: break-all;
}

.detail-meta {
  border-top: 1px dashed #dcdfe6;
  color: #909399;
  display: flex;
  flex-wrap: wrap;
  font-size: 12px;
  gap: 16px;
  margin-top: 10px;
  padding-top: 8px;
}

.detail-ua {
  color: #c0c4cc;
  font-size: 12px;
  margin-top: 6px;
  word-break: break-all;
}

.verify-stat {
  color: #606266;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
</style>
