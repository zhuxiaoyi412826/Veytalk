<script setup>
/**
 * 多人会议板块（直播大厅第 7 个 tab 的内容区）。
 *
 * 三种进入方式对应会议「不落库、凭码即入」的定位：
 * 1. 发起会议：REST 建房拿 meetingId/会议码，store 内部随即 ws join 进 mesh；
 * 2. 进行中的会议：读 /api/meeting/active 的卡片列表，点「加入」；
 * 3. 输入会议码：知道码（口头/群聊传来）直接进。
 *
 * 进入会议后本组件不用做任何切换——MeetingStage 挂在 Live.vue 上、由
 * meeting.isActive 驱动显隐，这里只需在重进大厅时刷新列表。
 * enabled=false（后台关掉功能）时发起按钮禁用并给出说明，而不是隐藏整块：
 * 让人知道功能存在但被管理员关闭，比凭空少一个板块少一份疑惑。
 */
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useMeetingStore } from '@/stores/meeting'
import { formatConvTime } from '@/utils/format'

const meeting = useMeetingStore()

const createForm = reactive({ title: '', mediaType: 'video' })
const creating = ref(false)

async function onCreate() {
  if (creating.value) return
  creating.value = true
  try {
    await meeting.create(createForm.title.trim(), createForm.mediaType)
  } finally {
    creating.value = false
  }
}

/* ---------- 进行中的会议 ---------- */
const activeList = ref([])
const listLoading = ref(false)

async function loadActive() {
  listLoading.value = true
  try {
    activeList.value = await meeting.fetchActiveMeetings()
  } finally {
    listLoading.value = false
  }
}

async function onJoin(item) {
  // 满员判断交给服务端（本地列表天然滞后一帧），failed(full) 帧会给出准确提示
  await meeting.joinMeeting(item)
}

/* ---------- 会议码加入 ---------- */
const joinCode = ref('')
const joining = ref(false)

async function onJoinByCode() {
  const code = joinCode.value.trim()
  if (!code) {
    ElMessage.warning('请输入会议码')
    return
  }
  if (joining.value) return
  joining.value = true
  try {
    const ok = await meeting.joinByCode(code)
    if (ok) {
      joinCode.value = ''
    }
  } finally {
    joining.value = false
  }
}

onMounted(() => {
  // ensureConfig 正常已被 Live.vue onMounted 预热过，这里幂等兜底（直接深链进本页的场景）
  meeting.ensureConfig()
  loadActive()
})
</script>

<template>
  <div class="meeting-panel">
    <div class="meeting-panel__intro">
      <h3>多人会议</h3>
      <p>
        最多 {{ meeting.maxSlots }} 人的实时音视频会议（全员互通）。默认只传语音，
        仅「发言人」与「屏幕共享者」开启画面；主持人可设发言、静音、移人，主持人离开即散会。
      </p>
      <p v-if="!meeting.enabled" class="meeting-panel__off">多人会议功能当前已关闭，仅可观看不参与。</p>
    </div>

    <div class="meeting-panel__cols">
      <!-- 发起会议 -->
      <section class="meeting-panel__card">
        <div class="meeting-panel__card-head">发起会议</div>
        <el-form label-position="top" @submit.prevent>
          <el-form-item label="会议主题">
            <el-input v-model="createForm.title" maxlength="30" placeholder="给会议起个主题（可空）" />
          </el-form-item>
          <el-form-item label="会议类型">
            <el-radio-group v-model="createForm.mediaType">
              <el-radio-button value="video">视频会议</el-radio-button>
              <el-radio-button value="audio">语音会议</el-radio-button>
            </el-radio-group>
          </el-form-item>
        </el-form>
        <el-button
          type="primary"
          class="meeting-panel__create"
          :disabled="!meeting.enabled"
          :loading="creating"
          @click="onCreate"
        >
          {{ meeting.enabled ? '发起会议' : '功能已关闭' }}
        </el-button>
        <div class="meeting-panel__tip">视频会议拿不到摄像头时会自动降级为语音会议。</div>

        <div class="meeting-panel__code-row">
          <el-input
            v-model="joinCode"
            maxlength="6"
            placeholder="输入 6 位会议码"
            @keyup.enter="onJoinByCode"
          />
          <el-button :disabled="!meeting.enabled" :loading="joining" @click="onJoinByCode">加入</el-button>
        </div>
      </section>

      <!-- 进行中的会议 -->
      <section class="meeting-panel__card meeting-panel__card--list">
        <div class="meeting-panel__card-head">
          <span>进行中的会议</span>
          <el-button text size="small" :loading="listLoading" @click="loadActive">刷新</el-button>
        </div>
        <div v-loading="listLoading" class="meeting-panel__list">
          <div v-for="item in activeList" :key="item.meetingId" class="meeting-item">
            <div class="meeting-item__main">
              <div class="meeting-item__title im-ellipsis">{{ item.title }}</div>
              <div class="meeting-item__meta im-ellipsis">
                <el-tag size="small" :type="item.mediaType === 'video' ? 'primary' : 'info'" effect="plain">
                  {{ item.mediaType === 'video' ? '视频' : '语音' }}
                </el-tag>
                <span>{{ item.memberCount }}/{{ meeting.maxSlots }} 人</span>
                <span>码 {{ item.meetingCode }}</span>
                <span>{{ formatConvTime(item.createdAt) }} 开始</span>
              </div>
            </div>
            <el-button
              size="small"
              type="primary"
              plain
              :disabled="!meeting.enabled || item.memberCount >= meeting.maxSlots"
              @click="onJoin(item)"
            >
              {{ item.memberCount >= meeting.maxSlots ? '已满' : '加入' }}
            </el-button>
          </div>
          <el-empty v-if="!listLoading && !activeList.length" description="暂无进行中的会议" :image-size="70" />
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.meeting-panel {
  padding: 8px 4px 24px;
}
.meeting-panel__intro h3 {
  margin: 0 0 6px;
  font-size: 18px;
}
.meeting-panel__intro p {
  margin: 4px 0;
  color: var(--im-text-secondary, #8a8f99);
  font-size: 13px;
  line-height: 1.7;
  max-width: 860px;
}
.meeting-panel__off {
  color: var(--el-color-warning, #e6a23c);
}
.meeting-panel__cols {
  display: grid;
  grid-template-columns: 340px 1fr;
  gap: 16px;
  margin-top: 16px;
  align-items: start;
}
@media (max-width: 900px) {
  .meeting-panel__cols {
    grid-template-columns: 1fr;
  }
}
.meeting-panel__card {
  border: 1px solid var(--im-border-color, #e7e7e7);
  border-radius: 12px;
  padding: 16px;
  background: var(--im-bg-card, #fff);
}
.meeting-panel__card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-weight: 600;
  margin-bottom: 12px;
}
.meeting-panel__create {
  width: 100%;
}
.meeting-panel__tip {
  margin-top: 8px;
  font-size: 12px;
  color: var(--im-text-placeholder, #a8abb2);
}
.meeting-panel__code-row {
  display: flex;
  gap: 8px;
  margin-top: 16px;
}
.meeting-panel__code-row .el-input {
  flex: 1;
  text-transform: uppercase;
}
.meeting-panel__list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 160px;
}
.meeting-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border: 1px solid var(--im-border-color, #ececec);
  border-radius: 10px;
}
.meeting-item__main {
  min-width: 0;
}
.meeting-item__title {
  font-weight: 600;
  margin-bottom: 4px;
}
.meeting-item__meta {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
  color: var(--im-text-secondary, #8a8f99);
  flex-wrap: wrap;
}
</style>
