<template>
  <div class="users">
    <div class="toolbar">
      <h2 class="page-title">用户管理</h2>
      <span class="grow" />
      <el-input
        v-model="query.keyword"
        :maxlength="30"
        clearable
        class="keyword"
        placeholder="账号 / 昵称 / 手机号前缀"
        @clear="reload"
        @keyup.enter="reload"
      >
        <template #prefix>
          <el-icon><Search /></el-icon>
        </template>
      </el-input>
      <el-select v-model="query.status" class="status" clearable placeholder="全部状态" @change="reload">
        <el-option :value="1" label="正常" />
        <el-option :value="0" label="已禁用" />
      </el-select>
      <el-button :loading="loading" @click="reload">
        <el-icon><Refresh /></el-icon>
        <span>查询</span>
      </el-button>
    </div>

    <el-alert
      class="hint"
      :closable="false"
      type="info"
      title="点一行用户即可打开详情：历史登录、放大头像、代改资料（账号/手机号/头像）、违规标记与积分调整"
      description="★ 没有代改昵称与代改密码：昵称只走「违规标记→重置随机用户名→用户本人重设后解除」那条链路（代填等于绕过敏感词校验），代改密码等于把「知道账号即可接管账号」做成常规操作。手机号是脱敏值，关键词按手机号搜需输完整前缀。限时封禁到期后由服务端自动解封（分钟级误差）；永久封禁不会自己开。积分调整单独校 system:wallet 权限，无该权限的运营看不到调积分按钮。"
    />

    <el-card shadow="never">
      <el-table v-loading="loading" :data="rows" class="clickable" @row-click="openDetail">
        <el-table-column label="用户" min-width="220">
          <template #default="{ row }">
            <div class="user-cell">
              <AvatarCell :url="row.avatar" :name="row.nickname" :size="34" />
              <div class="user-text">
                <span class="ellipsis">{{ row.nickname || row.account }}</span>
                <span class="muted">#{{ row.userId }}</span>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="账号" min-width="120" prop="account" show-overflow-tooltip />
        <el-table-column label="手机号" min-width="130" prop="phone" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="num">{{ row.phone || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="190">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'danger'" effect="plain" size="small">
              {{ row.status === 1 ? '正常' : '已禁用' }}
            </el-tag>
            <!-- 封禁时长直接写在行上：管理员下一个要回答的问题就是「什么时候得再看他」。
                 永久封禁单独标出来，因为它意味着「不手动恢复就永远不会自己开」 -->
            <el-tag
              v-if="row.status !== 1"
              class="ml"
              effect="plain"
              size="small"
              :type="row.disableUntil ? 'warning' : 'info'"
            >
              {{ row.disableUntil ? `剩 ${banRemainingText(row.disableUntil)}` : '永久' }}
            </el-tag>
            <el-tag v-if="row.admin" class="ml" effect="plain" size="small" type="warning">管理员</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="在线" width="80">
          <template #default="{ row }">
            <span :class="row.online ? 'online' : 'muted'">{{ row.online ? '在线' : '离线' }}</span>
          </template>
        </el-table-column>
        <el-table-column align="right" label="积分" width="100">
          <template #default="{ row }">
            <span class="num">{{ formatNumber(row.balance) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="注册时间" width="150">
          <template #default="{ row }">
            <span class="num">{{ formatListTime(row.createTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column align="center" label="未处置工单" width="110">
          <template #default="{ row }">
            <el-button v-if="row.pendingReportCount > 0" text type="danger" @click.stop="goReports(row)">
              {{ row.pendingReportCount }}
            </el-button>
            <span v-else class="muted">0</span>
          </template>
        </el-table-column>
        <el-table-column
          v-if="auth.can('system:role:manage')"
          align="center"
          label="后台角色"
          width="110"
        >
          <template #default="{ row }">
            <el-button text type="primary" @click.stop="openRoles(row)">配角色</el-button>
          </template>
        </el-table-column>
        <el-table-column fixed="right" label="操作" width="150">
          <template #default="{ row }">
            <el-button text type="primary" @click.stop="openDetail(row)">详情</el-button>
            <!-- 当前登录的自己：后端直接拒（禁了就没人能进后台），
                 把按钮换成一句说明比让人点了才知道要好 -->
            <span v-if="row.userId === auth.userId" class="muted">当前账号</span>
            <el-button v-else-if="row.status === 1" text type="danger" @click.stop="confirmDisable(row)">禁用</el-button>
            <el-button v-else text type="success" @click.stop="confirmEnable(row)">恢复</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="没有匹配的用户" :image-size="80" />
        </template>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="query.current"
          v-model:page-size="query.size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          layout="total, sizes, prev, pager, next"
          @size-change="reload"
          @current-change="load"
        />
      </div>
    </el-card>

    <!-- 角色分配弹框：整体替换语义，提交的是复选框最终状态 -->
    <el-dialog v-model="roleDialog.visible" :title="roleDialogTitle" width="440px">
      <el-alert
        class="role-hint"
        :closable="false"
        type="info"
        title="勾选的结果会整体替换该用户的后台角色；清空全部勾选即收回其所有后台权限"
      />
      <el-checkbox-group v-model="roleDialog.checked" v-loading="roleDialog.loading" class="role-group">
        <el-checkbox v-for="role in roleDialog.options" :key="role.id" :value="role.id" class="role-item">
          <div class="role-line">
            <span class="role-name">{{ role.roleName }}</span>
            <span class="code muted">{{ role.roleCode }}</span>
          </div>
          <div class="muted role-desc">{{ role.description }}</div>
        </el-checkbox>
      </el-checkbox-group>
      <template #footer>
        <el-button :disabled="roleDialog.saving" @click="roleDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="roleDialog.saving" @click="saveRoles">保存</el-button>
     </template>
    </el-dialog>

    <!-- 禁用弹框：事由必填 + 时长可选。用一个表单而不是 ElMessageBox.prompt，
         是因为 prompt 只装得下一个输入框，而这里要同时收两件都不传就会出错的事 -->
    <el-dialog v-model="banDialog.visible" :title="`禁用账号：${banDialog.name}`" width="460px">
      <el-alert
        class="ban-hint"
        :closable="false"
        type="warning"
        title="确认后立即踢下线且无法重新登录；事由会写进服务端日志，并随踢下线报文送达对方"
      />
      <el-form label-position="top">
        <el-form-item label="事由（必填）">
          <el-input
            v-model="banDialog.reason"
            :maxlength="200"
            :rows="2"
            show-word-limit
            type="textarea"
            placeholder="写清依据，事后没人能替你回忆当时为什么关掉了这个人"
          />
        </el-form-item>
        <el-form-item label="封禁时长">
          <div class="ban-row">
            <el-select v-model="banDialog.minutes" class="ban-pick" placeholder="选择时长">
              <el-option
                v-for="opt in BAN_DURATIONS"
                :key="String(opt.value)"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-input-number
              v-if="banDialog.minutes === CUSTOM"
              v-model="banDialog.customMinutes"
              :max="CUSTOM_MAX_MINUTES"
              :min="1"
              :step="60"
              class="ban-custom"
              controls-position="right"
            />
          </div>
          <div class="muted ban-note">{{ banPreview }}</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="banDialog.saving" @click="banDialog.visible = false">取消</el-button>
        <el-button
          :disabled="!banReasonReady"
          :loading="banDialog.saving"
          type="danger"
          @click="submitBan"
        >
          确认禁用
        </el-button>
      </template>
    </el-dialog>

    <!-- 用户详情弹窗：档案 + 违规横幅 + 历史登录。整行可点打开，这里只读展示，
         写动作（编辑/违规/积分/禁恢）都在页脚，避免把详情做成第二个表单页 -->
    <el-dialog v-model="detailDialog.visible" :title="`用户详情：${detailDialog.name}`" width="680px">
      <div v-loading="detailDialog.loading">
        <div v-if="detailDialog.row" class="detail">
          <div class="detail-head">
            <!-- 头像可点放大：受控地址得先过 fetchMedia 换 blob，直接塞 img src 会 401 裂图 -->
            <div class="detail-avatar" title="点击放大头像" @click="zoomAvatar(detailDialog.row.avatar)">
              <AvatarCell :url="detailDialog.row.avatar" :name="detailDialog.row.nickname || detailDialog.row.account" :size="64" />
              <el-icon class="zoom-badge"><ZoomIn /></el-icon>
            </div>
            <div class="detail-grid">
              <span class="dt">账号</span><span>{{ detailDialog.row.account }}</span>
              <span class="dt">昵称</span><span>{{ detailDialog.row.nickname || '—' }}</span>
              <span class="dt">手机号</span><span class="num">{{ detailDialog.row.phone || '未绑定' }}</span>
              <span class="dt">状态</span>
              <span>
                <el-tag :type="detailDialog.row.status === 1 ? 'success' : 'danger'" effect="plain" size="small">
                  {{ detailDialog.row.status === 1 ? '正常' : '已禁用' }}
                </el-tag>
                <el-tag v-if="detailDialog.row.status !== 1" class="ml" :type="detailDialog.row.disableUntil ? 'warning' : 'info'" effect="plain" size="small">
                  {{ detailDialog.row.disableUntil ? `剩 ${banRemainingText(detailDialog.row.disableUntil)}` : '永久' }}
                </el-tag>
                <el-tag v-if="detailDialog.row.admin" class="ml" effect="plain" size="small" type="warning">管理员</el-tag>
              </span>
              <span class="dt">在线</span><span :class="detailDialog.row.online ? 'online' : 'muted'">{{ detailDialog.row.online ? '在线' : '离线' }}</span>
              <span class="dt">积分</span><span class="num">{{ formatNumber(detailDialog.row.balance) }}</span>
              <span class="dt">注册</span><span class="num">{{ formatListTime(detailDialog.row.createTime) }}</span>
            </div>
          </div>

          <el-alert
            v-if="detailDialog.row.violationType"
            class="viol-banner"
            :closable="false"
            type="error"
            :title="violationTitle"
            :description="violationDesc"
          />

          <div class="detail-actions">
            <el-button
              v-if="detailDialog.row.userId !== auth.userId"
              :type="detailDialog.row.status === 1 ? 'danger' : 'success'"
              plain
              @click="detailToggleStatus"
            >
              {{ detailDialog.row.status === 1 ? '禁用' : '恢复' }}
            </el-button>
            <el-button type="primary" plain @click="openEdit">编辑资料</el-button>
            <el-button type="warning" plain @click="openViolation">标记违规</el-button>
            <el-button v-if="auth.can('system:wallet')" plain @click="openAdjust">调整积分</el-button>
          </div>

          <el-alert
            class="login-hint"
            :closable="false"
            type="info"
            title="历史登录（时间倒序，最多 50 条）"
            description="★ 服务端没有 IP 归属地库，「地点」只能到 IP 不到城市；保留期外的流水已被定时清理，列表为空表示近期无登录。"
          />
          <el-table v-loading="detailDialog.recordsLoading" :data="detailDialog.records" size="small" max-height="280">
            <el-table-column label="时间" width="150">
              <template #default="{ row }"><span class="num">{{ formatListTime(row.createTime) }}</span></template>
            </el-table-column>
            <el-table-column label="事件" prop="eventDesc" min-width="120" show-overflow-tooltip />
            <el-table-column label="方式" width="110">
              <template #default="{ row }">
                <el-tag effect="plain" size="small">{{ row.deviceTypeDesc || row.deviceType || '—' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="设备" prop="deviceName" min-width="120" show-overflow-tooltip />
            <el-table-column label="IP" min-width="120">
              <template #default="{ row }"><span class="num">{{ row.ip || '—' }}</span></template>
            </el-table-column>
            <template #empty>
              <el-empty description="近期没有可查的登录记录" :image-size="60" />
            </template>
          </el-table>
        </div>
      </div>
      <template #footer>
        <el-button @click="detailDialog.visible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- 头像放大：嵌套在详情之上，必须 append-to-body，否则被详情弹窗的层叠上下文裁掉 -->
    <el-dialog v-model="avatarViewer.visible" title="头像" width="360px" append-to-body align-center>
      <div class="avatar-viewer">
        <img v-if="avatarViewer.src" :src="avatarViewer.src" alt="头像" />
        <el-empty v-else description="该用户没有头像或图片加载失败" :image-size="70" />
      </div>
    </el-dialog>

    <!-- 代改资料弹窗：null 字段不改，只把改动过的项提交（后端据此判断哪些列要动） -->
    <el-dialog v-model="editDialog.visible" :title="`编辑资料：${editDialog.name}`" width="480px" append-to-body>
      <el-alert
        class="edit-hint"
        :closable="false"
        type="info"
        title="账号 / 手机号 / 头像，留空的项不改动；不含昵称与密码（昵称只走违规标记链路，密码需补审计表）"
      />
      <el-form label-position="top">
        <el-form-item label="登录账号">
          <el-input v-model="editDialog.account" :maxlength="32" placeholder="字母开头，4-32 位字母数字下划线" />
        </el-form-item>
        <el-form-item label="手机号">
          <el-input v-model="editDialog.phone" :maxlength="11" placeholder="填完整新号（当前为脱敏值）；留空表示不改" />
          <el-checkbox v-model="editDialog.phoneUnbind" class="mt">清空并解绑该手机号</el-checkbox>
        </el-form-item>
        <el-form-item label="头像">
          <div class="avatar-edit">
            <AvatarCell :url="editPreviewUrl" :name="editDialog.name" :size="56" />
            <el-button :loading="editDialog.uploading" plain @click="pickEditAvatar">上传新头像</el-button>
            <el-button v-if="editDialog.avatar" text type="danger" @click="clearEditAvatar">清除头像</el-button>
            <input ref="editAvatarInput" type="file" accept="image/*" class="hidden-input" @change="onEditAvatarPicked" />
          </div>
          <div class="muted edit-note">新选的图片会立即上传拿到受控地址，保存时一并写回资料</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="editDialog.saving" @click="editDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="editDialog.saving" @click="submitEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 违规标记弹窗：范围（昵称/头像可多选）+ 必填事由，提交后昵称重置为随机名、头像清除并推送本人 -->
    <el-dialog v-model="vioDialog.visible" :title="`标记违规：${vioDialog.name}`" width="480px" append-to-body>
      <el-alert
        class="vio-hint"
        :closable="false"
        type="error"
        title="确认后立即生效且不可由后台撤销：昵称被重置为随机用户名、头像被清除，违规原文不保留"
        description="用户会收到在线通知，解除只能由他本人重新设置昵称 / 头像触发。事由会原样送达用户，请写清楚。"
      />
      <el-form label-position="top">
        <el-form-item label="违规范围">
          <el-checkbox-group v-model="vioDialog.scopes">
            <el-checkbox :value="1">昵称违规（重置为「用户+随机数」）</el-checkbox>
            <el-checkbox :value="2">头像违规（清除头像）</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="事由（必填，会送达用户）">
          <el-input
            v-model="vioDialog.reason"
            type="textarea"
            :rows="2"
            :maxlength="200"
            show-word-limit
            placeholder="例如：昵称包含违规导流信息"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="vioDialog.saving" @click="vioDialog.visible = false">取消</el-button>
        <el-button :disabled="!vioReady" :loading="vioDialog.saving" type="danger" @click="submitViolation">确认标记</el-button>
      </template>
    </el-dialog>

    <!-- 积分调整弹窗：走 system:wallet 的 wallet adjust，与「管人」刻意分开 -->
    <el-dialog v-model="adjustDialog.visible" :title="`调整积分：${adjustDialog.name}`" width="420px" append-to-body>
      <el-form label-position="top">
        <el-form-item label="变动数量（正数增加 / 负数扣减）">
          <el-input-number v-model="adjustDialog.delta" :step="10" class="w-full" controls-position="right" />
        </el-form-item>
        <el-form-item label="事由（必填，进账本备注）">
          <el-input v-model="adjustDialog.reason" :maxlength="100" placeholder="例如：活动补偿" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="adjustDialog.saving" @click="adjustDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="adjustDialog.saving" @click="submitAdjust">确认调整</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import dayjs from 'dayjs'
import { ElMessage, ElMessageBox } from 'element-plus'
import { assignUserRoles, adjustWalletBalance, disableUser, enableUser, fetchUserLoginRecords, fetchRoles, fetchUserDetail, fetchUserPage, fetchUserRoles, markUserViolation, updateUserProfile, uploadWorkFile } from '@/api/admin'
import { fetchMedia } from '@/api/request'
import AvatarCell from '@/components/AvatarCell.vue'
import { formatListTime, formatNumber } from '@/utils/format'
import { BAN_DURATIONS, CUSTOM, CUSTOM_MAX_MINUTES, banRemainingText, durationText } from '@/utils/ban'
import { useAuthStore } from '@/stores/auth'

/**
 * 用户管理列表。
 *
 * 列表口径由后端钉死为<b>注册时间倒序</b>（接口没有 order by 参数），这里也就不放排序表头：
 * 放一个点了没反应的排序箭头比不放更糟。
 *
 * 关键词的匹配范围与工单队列<b>不一样</b>，值得写清楚：这里按账号 / 昵称 / 手机号前缀，
 * 而工单队列的纯数字关键词是按 ID。所以看板上「被举报榜」那一行点进的是工单页而不是本页——
 * 传用户 ID 到这里只会搜出一个空列表。
 */
const auth = useAuthStore()
const router = useRouter()

const rows = ref([])
const total = ref(0)
const loading = ref(false)

const query = reactive({ keyword: '', status: undefined, current: 1, size: 20 })

/**
 * 禁用弹框的状态。
 *
 * minutes 存的是选项原值（可能是 null 也可能是 'custom'），而不是一个算好的分钟数：
 * 下拉得能回显「你选的是永久还是自定义」，把它们提前收敛成数字就回不去了。
 * 真正的分钟数由 {@link banMinutes} 现算。
 */
const banDialog = reactive({
  visible: false,
  saving: false,
  userId: null,
  name: '',
  reason: '',
  minutes: 1440,
  customMinutes: 1440
})

async function load() {
  loading.value = true
  try {
    const page = await fetchUserPage({
      keyword: query.keyword || undefined,
      status: query.status,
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

async function confirmDisable(row) {
  banDialog.userId = row.userId
  banDialog.name = row.nickname || row.account || String(row.userId)
  banDialog.reason = ''
  // 默认 1 天而不是永久：「反悔了还要人工来解」比「多封几小时」麻烦得多，
  // 弹框默认值应当倒向可逆的那一档
  banDialog.minutes = 1440
  banDialog.customMinutes = 1440
  banDialog.visible = true
}

/** 真正要下发的分钟数：自定义档取输入框，永久档取 null（axios 会把 null 参数整个省掉） */
const banMinutes = computed(() => {
  if (banDialog.minutes === CUSTOM) {
    return banDialog.customMinutes > 0 ? banDialog.customMinutes : null
  }
  return banDialog.minutes
})

const banReasonReady = computed(() => banDialog.reason.trim().length > 0)

/**
 * 弹框里那句「预计什么时候开」。
 *
 * 标<b>预计</b>是必需的：这一行按浏览器时钟算，而真正的到期时间由服务端算并落库，
 * 两边差几分钟很常见。不把这句话写成「将于」，管理员就会拿它去回答用户的「我几时能登」。
 */
const banPreview = computed(() => {
  const minutes = banMinutes.value
  if (!minutes) {
    return '永久封禁：不会自动解封，只能由管理员在本页恢复'
  }
  return `预计 ${dayjs().add(minutes, 'minute').format('YYYY-MM-DD HH:mm')} 自动解封（以服务端时间为准）`
})

async function submitBan() {
  if (!banReasonReady.value) {
    return
  }
  banDialog.saving = true
  try {
    const updated = await disableUser(banDialog.userId, banDialog.reason.trim(), banMinutes.value)
    const row = rows.value.find((item) => item.userId === banDialog.userId)
    applyRow(row, updated)
    ElMessage.success(banMinutes.value ? `已禁用 ${durationText(banMinutes.value)}，到期自动解封` : '账号已永久禁用')
    banDialog.visible = false
  } catch {
    // 后端可能回「不能禁自己」「最后一个可用管理员」「时长非法」，提示已统一弹过；
    // 弹框不关，让管理员改一下再试，而不是重新填一遍事由
  } finally {
    banDialog.saving = false
  }
}

async function confirmEnable(row) {
  // 限时封禁还在期内时，这个按钮的真实含义是「提前解封」，得说破：
  // 只说「恢复」会让人以为自己点了个中性操作，而他其实是把一个判了 7 天的人当天放出去
  const early = row.status !== 1 && row.disableUntil && dayjs(row.disableUntil).isAfter(dayjs())
  try {
    await ElMessageBox.confirm(
      early
        ? `${row.nickname || row.account} 的封禁原本还有 ${banRemainingText(row.disableUntil)} 到期，确认提前解封？到期时间会被清空。`
        : `恢复 ${row.nickname || row.account} 的登录能力；已断开的连接不会自动重连，需要他重新登录。`,
      early ? '提前解封' : '恢复账号',
      { confirmButtonText: early ? '确认提前解封' : '确认恢复', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  try {
    const updated = await enableUser(row.userId)
    applyRow(row, updated)
    ElMessage.success('账号已恢复')
  } catch {
    // 同上
  }
}

/**
 * 用响应里的最新那一行就地替换，而不是整页重查。
 *
 * 重查会把当前页翻回第一页之外的位置也可能变化（禁用不影响排序，但在线状态会变），
 * 更麻烦的是：一屏 20 行里只有一行动了，其余 19 行的滚动位置与 hover 全被抹掉。
 */
function applyRow(row, updated) {
  if (!updated) {
    return
  }
  Object.assign(row, updated)
}

function goReports(row) {
  router.push({ name: 'reports', query: { keyword: String(row.userId) } })
}

/* ==================== 角色分配 ==================== */

const roleDialog = reactive({
  visible: false,
  loading: false,
  saving: false,
  userId: null,
  options: [],
  checked: []
})

const roleDialogTitle = computed(() => {
  const row = rows.value.find((r) => r.userId === roleDialog.userId)
  return row ? `配角色：${row.nickname || row.account}` : '配角色'
})

/**
 * 先拉可分配角色（下拉选项），再拉该用户现有角色并回填勾选。
 *
 * 两个接口分开而不是一个回「带当前选中标记的角色列表」：后端把「列角色」与「查某人角色」
 * 当成两件事（前者给下拉、后者可单独复用），前端就顺这个形状拼，不要求后端为界面合并接口。
 */
async function openRoles(row) {
  roleDialog.userId = row.userId
  roleDialog.checked = []
  roleDialog.visible = true
  roleDialog.loading = true
  try {
    const [options, owned] = await Promise.all([roleDialog.options.length ? roleDialog.options : fetchRoles(), fetchUserRoles(row.userId)])
    roleDialog.options = options || []
    roleDialog.checked = (owned || []).map((role) => role.id)
  } catch {
    // 接口层已弹提示；拉失败就留空选项，不阻断弹框（用户可取消）
  } finally {
    roleDialog.loading = false
  }
}

async function saveRoles() {
  roleDialog.saving = true
  try {
    await assignUserRoles(roleDialog.userId, roleDialog.checked)
    ElMessage.success('角色已更新')
    roleDialog.visible = false
    // 就地刷这一行的「管理员」标记（角色变了可能影响 admin 列）：重查当页而不整表重刷，
    // 保留滚动位置；后端 setUserRoles 已即时失效该用户权限缓存
    const updated = await fetchUserDetail(roleDialog.userId)
    const target = rows.value.find((r) => r.userId === roleDialog.userId)
    if (updated && target) {
      Object.assign(target, updated)
    }
  } catch {
    // 后端会拒「改自己 / 摘最后一个管理员 / 未知角色」，提示已统一弹过
  } finally {
    roleDialog.saving = false
  }
}

/* ==================== 用户详情弹窗（1.0.10） ==================== */

/**
 * 详情弹窗状态。{@code row} 存的是 rows 里那一行的<b>引用</b>而不是副本：
 * 禁用/恢复/编辑/违规成功后调 applyRow 会 Object.assign 回同一对象，弹窗就地跟着变，
 * 不必为了刷新再拉一次接口。
 */
const detailDialog = reactive({
  visible: false,
  loading: false,
  recordsLoading: false,
  name: '',
  row: null,
  records: []
})

async function openDetail(row) {
  detailDialog.row = row
  detailDialog.name = row.nickname || row.account || String(row.userId)
  detailDialog.records = []
  detailDialog.visible = true
  detailDialog.recordsLoading = true
  try {
    detailDialog.records = (await fetchUserLoginRecords(row.userId, 50)) || []
  } catch {
    // 记录拉取失败不影响看档案，弹窗留着空表；提示已由 request.js 弹过
  } finally {
    detailDialog.recordsLoading = false
  }
}

/** 动作成功后用返回的最新档案就地刷这一行（详情因引用同一对象一并更新） */
function afterAction(updated) {
  if (!updated || !detailDialog.row) {
    return
  }
  if (updated.userId === detailDialog.row.userId) {
    Object.assign(detailDialog.row, updated)
    const inTable = rows.value.find((r) => r.userId === updated.userId)
    if (inTable && inTable !== detailDialog.row) {
      Object.assign(inTable, updated)
    }
  }
}

const violationTitle = computed(() => {
  const t = detailDialog.row?.violationType || 0
  const parts = []
  if (t & 1) {
    parts.push('昵称已被重置为随机用户名')
  }
  if (t & 2) {
    parts.push('头像已被清除')
  }
  return parts.length ? `违规标记中：${parts.join('、')}` : ''
})

const violationDesc = computed(() => {
  const row = detailDialog.row
  if (!row || !row.violationType) {
    return ''
  }
  const when = row.violationTime ? formatListTime(row.violationTime) : '—'
  return `事由：${row.violationReason || '（未填写）'}　标记时间：${when}。用户在客户端重新设置昵称/头像后对应标记会自动解除，后台不提供撤销。`
})

/* ------------------------------ 头像放大 ------------------------------ */

const avatarViewer = reactive({ visible: false, src: '' })

async function zoomAvatar(url) {
  avatarViewer.src = ''
  avatarViewer.visible = true
  if (url) {
    // 受控地址必须先换 blob：img 带不了登录头，直塞地址只会 401
    avatarViewer.src = await fetchMedia(url)
  }
}

/* ------------------------------ 代改资料 ------------------------------ */

const editDialog = reactive({
  visible: false,
  saving: false,
  uploading: false,
  userId: null,
  name: '',
  account: '',
  phone: '',
  phoneUnbind: false,
  avatar: '',
  // 新上传拿到的地址；提交时优先于 avatar，与 phoneUnbind 一起表达「改成什么 / 清掉」
  newAvatar: ''
})
const editAvatarInput = ref(null)

/** 头像预览取新上传优先，其次原地址 */
const editPreviewUrl = computed(() => editDialog.newAvatar || editDialog.avatar)

function openEdit() {
  const row = detailDialog.row
  if (!row) {
    return
  }
  editDialog.userId = row.userId
  editDialog.name = row.nickname || row.account || String(row.userId)
  editDialog.account = row.account || ''
  editDialog.phone = ''
  editDialog.phoneUnbind = false
  editDialog.avatar = row.avatar || ''
  editDialog.newAvatar = ''
  editDialog.saving = false
  editDialog.visible = true
}

function pickEditAvatar() {
  editAvatarInput.value?.click()
}

async function onEditAvatarPicked(event) {
  const input = event.target
  const file = input.files && input.files[0]
  input.value = ''
  if (!file) {
    return
  }
  editDialog.uploading = true
  try {
    const vo = await uploadWorkFile(file, 'avatar')
    // 上传接口回的是受控访问地址，存进 newAvatar，保存时随资料一并写回
    editDialog.newAvatar = vo?.url || ''
    if (!editDialog.newAvatar) {
      ElMessage.error('上传成功但未取回地址，请重试')
    }
  } catch {
    // 失败提示已统一弹过
  } finally {
    editDialog.uploading = false
  }
}

function clearEditAvatar() {
  editDialog.newAvatar = ''
  // 空串是「清除」的真值，与「不改」（不传该列）区分开；这里标记为待清除
  editDialog.avatar = ''
  editDialog.__avatarCleared = true
}

async function submitEdit() {
  // 只把真正改动过的字段发出去：账号变动、手机号（新号或解绑）、头像（新地址或清除）
  const row = detailDialog.row || {}
  const payload = {}
  const account = editDialog.account.trim()
  if (account && account !== row.account) {
    payload.account = account
  }
  if (editDialog.phoneUnbind) {
    payload.phone = ''
  } else if (editDialog.phone.trim()) {
    payload.phone = editDialog.phone.trim()
  }
  if (editDialog.newAvatar) {
    payload.avatar = editDialog.newAvatar
  } else if (editDialog.__avatarCleared) {
    payload.avatar = ''
  }
  if (!payload.account && payload.phone === undefined && payload.avatar === undefined) {
    ElMessage.warning('没有需要修改的字段')
    return
  }
  editDialog.saving = true
  try {
    const updated = await updateUserProfile(editDialog.userId, payload)
    afterAction(updated)
    ElMessage.success('资料已更新')
    editDialog.visible = false
  } catch {
    // 后端会拒「账号非法/已存在、手机号非法/已存在」，弹框不关让管理员改
  } finally {
    editDialog.saving = false
  }
}

/* ------------------------------ 违规标记 ------------------------------ */

const vioDialog = reactive({
  visible: false,
  saving: false,
  userId: null,
  name: '',
  scopes: [],
  reason: ''
})

const vioReady = computed(() => vioDialog.scopes.length > 0 && vioDialog.reason.trim().length > 0)

function openViolation() {
  const row = detailDialog.row
  if (!row) {
    return
  }
  vioDialog.userId = row.userId
  vioDialog.name = row.nickname || row.account || String(row.userId)
  vioDialog.scopes = []
  vioDialog.reason = ''
  vioDialog.visible = true
}

async function submitViolation() {
  if (!vioReady.value) {
    return
  }
  // 复选框值就是位：勾选昵称=1、头像=2，都勾则按位或成 3
  const scope = vioDialog.scopes.reduce((acc, v) => acc | v, 0)
  vioDialog.saving = true
  try {
    const updated = await markUserViolation(vioDialog.userId, scope, vioDialog.reason.trim())
    afterAction(updated)
    ElMessage.success('已标记违规并通知用户')
    vioDialog.visible = false
  } catch {
    // 系统保留账号 / 越界范围会被拒，提示已弹过
  } finally {
    vioDialog.saving = false
  }
}

/* ------------------------------ 积分调整 ------------------------------ */

const adjustDialog = reactive({
  visible: false,
  saving: false,
  userId: null,
  name: '',
  delta: 0,
  reason: ''
})

function openAdjust() {
  const row = detailDialog.row
  if (!row) {
    return
  }
  adjustDialog.userId = row.userId
  adjustDialog.name = row.nickname || row.account || String(row.userId)
  adjustDialog.delta = 0
  adjustDialog.reason = ''
  adjustDialog.visible = true
}

async function submitAdjust() {
  if (!adjustDialog.delta || adjustDialog.delta === 0) {
    ElMessage.warning('变动数量不能为 0')
    return
  }
  if (!adjustDialog.reason.trim()) {
    ElMessage.warning('请填写调整事由')
    return
  }
  adjustDialog.saving = true
  try {
    // wallet adjust 返回的是钱包档案不是用户档案，改完重拉一次详情刷 balance
    await adjustWalletBalance(adjustDialog.userId, adjustDialog.delta, adjustDialog.reason.trim())
    const updated = await fetchUserDetail(adjustDialog.userId)
    afterAction(updated)
    ElMessage.success('积分已调整')
    adjustDialog.visible = false
  } catch {
    // 后端拒 0 值与超上限，提示已弹过
  } finally {
    adjustDialog.saving = false
  }
}

/* ------------------------------ 详情内禁用/恢复 ------------------------------ */

async function detailToggleStatus() {
  const row = detailDialog.row
  if (!row) {
    return
  }
  if (row.status === 1) {
    // 禁用走原来的弹框（要收事由与时长），复用而不重写一套
    confirmDisable(row)
    return
  }
  await confirmEnable(row)
}

onMounted(load)
</script>

<style scoped>
.page-title {
  font-size: 18px;
  margin: 0;
}

.keyword {
  width: 240px;
}

.status {
  width: 130px;
}

.hint {
  margin-bottom: 16px;
}

.user-cell {
  align-items: center;
  display: flex;
  gap: 8px;
  min-width: 0;
}

.user-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.ml {
  margin-left: 6px;
}

.online {
  color: #67c23a;
}

.role-hint {
  margin-bottom: 12px;
}

.role-group {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.role-item {
  align-items: flex-start;
  height: auto;
  margin-right: 0;
}

.role-line {
  display: flex;
  gap: 8px;
}

.role-name {
  font-weight: 600;
}

.role-desc {
  font-size: 12px;
  line-height: 1.5;
  white-space: normal;
}

.code {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
}

.ban-hint {
  margin-bottom: 12px;
}

.ban-row {
  align-items: center;
  display: flex;
  gap: 8px;
}

.ban-pick {
  width: 160px;
}

.ban-custom {
  width: 130px;
}

.ban-note {
  font-size: 12px;
  line-height: 1.6;
}

/* 以下为用户详情弹窗（1.0.10）相关样式 */
.clickable :deep(.el-table__row) {
  cursor: pointer;
}

.detail-head {
  display: flex;
  gap: 16px;
}

.detail-avatar {
  position: relative;
  cursor: pointer;
  flex-shrink: 0;
}

.zoom-badge {
  position: absolute;
  right: -2px;
  bottom: -2px;
  color: var(--el-color-primary);
  background: var(--el-bg-color);
  border-radius: 50%;
  font-size: 14px;
}

.detail-grid {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 6px 12px;
  align-content: start;
  flex: 1;
  min-width: 0;
}

.dt {
  color: var(--el-text-color-secondary);
}

.viol-banner {
  margin-top: 14px;
}

.detail-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin: 16px 0;
}

.login-hint {
  margin-bottom: 10px;
}

.avatar-viewer {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 220px;
}

.avatar-viewer img {
  max-width: 100%;
  border-radius: 8px;
}

.edit-hint,
.vio-hint {
  margin-bottom: 12px;
}

.avatar-edit {
  display: flex;
  align-items: center;
  gap: 12px;
}

.edit-note {
  font-size: 12px;
  margin-top: 6px;
}

.hidden-input {
  display: none;
}

.mt {
  margin-top: 6px;
}

.w-full {
  width: 100%;
}
</style>
