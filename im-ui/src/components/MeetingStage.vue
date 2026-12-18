<script setup>
/**
 * 多人会议进行时的舞台（挂在 Live.vue 上，meeting.visible 即整屏覆盖）。
 *
 * 画面布局按「强降级」口径来设计：9 人 mesh 里只有 floor（发言人）与屏幕共享者真正传视频，
 * 其余格子的对端视频轨是 disabled 的——所以焦点位放大 floor/共享者，宫格里大多数人
 * 本来就该是头像态，这不是降级展示，这就是设计本身。
 *
 * ★ 一条流永远只绑一个 <video>，放大/换位只切 CSS 类——这是 1:1 通话（CallOverlay）立下的
 * 铁律：移动端（尤其 iOS Safari）把一条正在播放的 MediaStream 重挂到新 video 会白屏/卡第一帧，
 * 且每个 uid 的流由自己那一格 GroupCallTile 永久持有（格内 :key=uid，实例与成员一一对应），
 * 宫格用 order 把焦点格排到第一位放大显示，绝不在宫格之外再挂第二个 video 指同一条流
 * （那既是双份音频出口，又要在换 floor 时重挂 srcObject，两头都踩坑）。
 * 音频出口沿用群通话的写法：远端格不静音（那是能听到的唯一出口）、自己那格恒 muted 防回音。
 *
 * 屏幕共享的接收端策略（与 1:1 通话同口径）：共享格放大且 object-fit: contain 保证内容完整
 * 不裁剪；移动端由**用户点击**「横屏观看」按钮再请求全屏 + 锁向（裸手势调用在 Android 会被拒），
 * 失败优雅降级为竖屏完整显示。
 */
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Microphone, Mute, PhoneFilled, UserFilled, VideoCamera, Monitor } from '@element-plus/icons-vue'
import GroupCallTile from '@/components/GroupCallTile.vue'
import { useMeetingStore } from '@/stores/meeting'
import { useAuthStore } from '@/stores/auth'
import { useFriendStore } from '@/stores/friend'
import { asId, sameId } from '@/utils/id'
import { formatDuration } from '@/utils/format'
import { isPcPointer } from '@/utils/device'

const meeting = useMeetingStore()
const auth = useAuthStore()
const friends = useFriendStore()

const elapsedText = computed(() => formatDuration(meeting.seconds))
const isVideoMeeting = computed(() => meeting.mediaType === 'video')

/** 会议里查人只查好友表（会议不锚定任何群）：查不到就退回 ID 尾号，不影响通话本身 */
function nameOf(uid) {
  if (sameId(uid, auth.userId)) return auth.nickname || '我'
  const f = friends.friendOf(uid)
  return (f && (f.remark || f.displayName || f.nickname)) || `成员${String(uid).slice(-4)}`
}

function avatarOf(uid) {
  if (sameId(uid, auth.userId)) return auth.avatarRaw || ''
  const f = friends.friendOf(uid)
  return (f && f.avatar) || ''
}

/* ---------- 宫格（self + 成员）：每格的流绑定是永久的，谁被放大只改类 ---------- */
const tiles = computed(() => {
  const list = [
    {
      userId: asId(auth.userId),
      name: nameOf(auth.userId),
      avatar: avatarOf(auth.userId),
      stream: meeting.localStream,
      muted: meeting.muted,
      // 共享时 store 把同一条视频轨 replaceTrack 成 screen 轨，画面资格跟 sharing 走而不是跟 floor 走；
      // 非 floor 但主持人单独批过视频（myVideoAllowed）时同样有资格，与 store 的 videoWanted 口径一致
      cameraOff: meeting.sharing
        ? false
        : meeting.cameraOff || (!meeting.iAmFloor && !meeting.myVideoAllowed),
      sharing: meeting.sharing,
      videoAllowed: meeting.myVideoAllowed,
      shareAllowed: meeting.myShareAllowed,
      faceText: '',
      state: 'connected',
      self: true
    }
  ]
  meeting.members.forEach((m) => {
    // 强降级口径下「谁有资格被看到画面」由 floor/sharing/视频许可推导：三者都不沾的
    // 上行视频轨是 disabled 的黑帧，若照搬花名册 cameraOff（成员手动点过一次摄像头就是 false），
    // 接收端 showVideo 会成立、把黑帧铺成纯黑格——本该是头像态。故这几类强制头像态。
    const videoEligible = !!m.sharing || !!m.videoAllowed || sameId(m.userId, meeting.floorUserId)
    list.push({
      userId: m.userId,
      name: nameOf(m.userId),
      avatar: avatarOf(m.userId),
      stream: meeting.remoteStreams[m.userId] || null,
      muted: m.muted,
      // 共享者恒有画面（replaceTrack 后同一条轨的新内容）；floor / 获批视频者看 TA 自己报的 cameraOff
      cameraOff: m.sharing ? false : videoEligible ? m.cameraOff : true,
      sharing: !!m.sharing,
      videoAllowed: !!m.videoAllowed,
      shareAllowed: !!m.shareAllowed,
      faceText: videoEligible ? '' : '未发言',
      state: meeting.peerStates[m.userId] || 'connecting',
      self: false
    })
  })
  return list
})

/** 焦点格：屏幕共享者优先（共享内容值得整屏），其次开像的 floor；都没有就平铺不放大 */
const focusUserId = computed(() => {
  const sharer = tiles.value.find((t) => t.sharing)
  if (sharer) return sharer.userId
  const floor = tiles.value.find(
    (t) => sameId(t.userId, meeting.floorUserId) && !t.cameraOff
  )
  return floor ? floor.userId : null
})

const focusTile = computed(() => tiles.value.find((t) => sameId(t.userId, focusUserId.value)) || null)
const remoteSharing = computed(() => !!focusTile.value && focusTile.value.sharing && !focusTile.value.self)
/** 有焦点格时首行整宽放大它；floor 本来就关着像的格子不占焦点（头像没资格铺满屏幕） */
const focused = computed(() => !!focusTile.value)

/** 移动端「横屏观看」：必须由点击发起（手势内），自动请求 fullscreen 在 Android 会被拒 */
const stageRef = ref(null)

function landscapeWatch() {
  const root = stageRef.value
  if (!root || !root.requestFullscreen) return
  root.requestFullscreen().then(() => {
    if (screen.orientation && screen.orientation.lock) {
      screen.orientation.lock('landscape').catch(() => {})
    }
  }).catch(() => {
    ElMessage.info('全屏失败，已按竖屏完整显示')
  })
}

/* ---------- 控制条 ---------- */
async function onLeave() {
  if (meeting.isHost && meeting.participantCount > 1) {
    // 主持人离开即散会：这个后果必须在按钮前说清楚
    try {
      await ElMessageBox.confirm('你是主持人，离开后本场会议将结束，所有成员会被移出。确定离开？', '离开会议', {
        type: 'warning',
        confirmButtonText: '结束并离开',
        cancelButtonText: '再想想'
      })
    } catch {
      return
    }
  }
  meeting.hangup()
}

function copyCode() {
  const code = meeting.meetingCode
  if (!code) return
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(code).then(
      () => ElMessage.success(`会议码 ${code} 已复制`),
      () => ElMessage.info(`会议码：${code}`)
    )
  } else {
    ElMessage.info(`会议码：${code}`)
  }
}

/* ---------- 主持人面板：直接复用宫格数据，self 格即我自己 ---------- */
const rosterVisible = ref(false)

function onFloor(uid) {
  meeting.grantFloor(uid)
  rosterVisible.value = false
}

/* ---------- 主持人审批条：成员的发言/视频/投屏申请逐条批复 ---------- */
function kindText(kind) {
  return kind === 'floor' ? '发言' : kind === 'video' ? '开启视频' : '屏幕共享'
}
</script>

<template>
  <transition name="mtg-fade">
    <div v-if="meeting.visible" ref="stageRef" class="mtg-stage">
      <!-- ==================== 已结束：留帧看一眼原因，store 800ms 后自动复位 ==================== -->
      <div v-if="meeting.status === 'ended'" class="mtg-stage__center">
        <div class="mtg-stage__title">会议已结束</div>
        <div class="mtg-stage__sub">{{ meeting.hint || '感谢参与' }}</div>
      </div>

      <!-- ==================== 进行中 ==================== -->
      <template v-else>
        <header class="mtg-stage__top">
          <div class="mtg-stage__meta">
            <span class="mtg-stage__title im-ellipsis">{{ meeting.title || '未命名会议' }}</span>
            <button v-if="meeting.meetingCode" class="mtg-stage__code" title="复制会议码" @click="copyCode">
              码 {{ meeting.meetingCode }}
            </button>
            <span class="mtg-stage__count">{{ meeting.participantCount }}/{{ meeting.maxSlots }} 人</span>
            <span class="mtg-stage__timer">{{ elapsedText }}</span>
            <el-tag v-if="meeting.isHost" size="small" type="warning" effect="dark">主持人</el-tag>
          </div>
          <div class="mtg-stage__flags">
            <el-button
              v-if="remoteSharing && !isPcPointer()"
              size="small"
              text
              class="mtg-stage__landscape"
              @click="landscapeWatch"
            >
              ⟳ 横屏观看
            </el-button>
            <span v-if="meeting.sharing" class="mtg-stage__flag">共享中</span>
            <span v-else-if="meeting.iAmFloor" class="mtg-stage__flag">你是发言人</span>
            <span v-else-if="meeting.floorUserId" class="mtg-stage__flag">
              发言人：{{ nameOf(meeting.floorUserId) }}
            </span>
            <span v-else class="mtg-stage__flag mtg-stage__flag--dim">无人发言（全员只传语音）</span>
          </div>
        </header>

        <!-- 宫格：焦点格排到第一位整行放大（order + span，流绑定不动）。
             没有焦点时就是纯头像宫格——语音会议的本来的样子 -->
        <div class="mtg-grid" :class="{ 'mtg-grid--focused': focused }" :data-count="tiles.length">
          <div
            v-for="tile in tiles"
            :key="tile.userId"
            class="mtg-cell"
            :class="{ 'mtg-cell--main': sameId(tile.userId, focusUserId), 'mtg-cell--sharing': tile.sharing }"
          >
            <GroupCallTile
              :stream="tile.stream"
              :name="tile.name"
              :avatar="tile.avatar"
              :video="isVideoMeeting"
              :muted="tile.muted"
              :camera-off="tile.cameraOff"
              :face-text="tile.faceText"
              :state="tile.state"
              :self="tile.self"
            />
            <span v-if="sameId(tile.userId, focusUserId)" class="mtg-cell__badge">
              {{ tile.sharing ? '🖥 屏幕共享' : '🎙 发言人' }}
            </span>
          </div>
        </div>

        <!-- 主持人审批条：非主持人的发言/视频/投屏申请都要在这里同意或拒绝 -->
        <div v-if="meeting.isHost && meeting.incomingRequests.length" class="mtg-requests">
          <div
            v-for="r in meeting.incomingRequests"
            :key="`${r.userId}-${r.kind}`"
            class="mtg-requests__item"
          >
            <span class="im-ellipsis">{{ nameOf(r.userId) }} 申请{{ kindText(r.kind) }}</span>
            <el-button size="small" type="success" text @click="meeting.respondRequest(r.userId, r.kind, true)">
              同意
            </el-button>
            <el-button size="small" type="danger" text @click="meeting.respondRequest(r.userId, r.kind, false)">
              拒绝
            </el-button>
          </div>
        </div>

        <div v-if="meeting.hint" class="mtg-stage__hint">{{ meeting.hint }}</div>

        <!-- 主持人成员面板 -->
        <aside v-if="rosterVisible" class="mtg-roster">
          <div class="mtg-roster__head">
            <span>成员（{{ tiles.length }}）</span>
            <el-button text size="small" @click="rosterVisible = false">收起</el-button>
          </div>
          <div v-for="m in tiles" :key="m.userId" class="mtg-roster__item">
            <div class="mtg-roster__who">
              <span class="im-ellipsis">{{ m.name }}{{ m.self ? '（我）' : '' }}</span>
              <el-tag v-if="sameId(meeting.hostUserId, m.userId)" size="small" type="warning" effect="plain">主持</el-tag>
              <el-tag v-if="sameId(meeting.floorUserId, m.userId)" size="small" type="success" effect="plain">发言</el-tag>
              <el-tag v-if="m.sharing" size="small" effect="plain">共享</el-tag>
              <el-tag v-if="m.videoAllowed" size="small" type="success" effect="plain">视频已准</el-tag>
              <el-tag v-if="m.shareAllowed" size="small" type="success" effect="plain">投屏已准</el-tag>
              <el-tag v-if="m.muted" size="small" type="danger" effect="plain">已静音</el-tag>
            </div>
            <div v-if="meeting.isHost && !m.self" class="mtg-roster__btns">
              <el-button size="small" text @click="onFloor(m.userId)">设为发言人</el-button>
              <el-button size="small" text @click="meeting.muteMember(m.userId, !m.muted)">
                {{ m.muted ? '解除静音' : '静音' }}
              </el-button>
              <!-- 主动授予/收回视频与投屏许可：与审批条同一条 approve 链路，不等成员先申请 -->
              <el-button size="small" text @click="meeting.respondRequest(m.userId, 'video', !m.videoAllowed)">
                {{ m.videoAllowed ? '收回视频' : '准许视频' }}
              </el-button>
              <el-button size="small" text @click="meeting.respondRequest(m.userId, 'share', !m.shareAllowed)">
                {{ m.shareAllowed ? '收回投屏' : '准许投屏' }}
              </el-button>
              <el-button size="small" text type="danger" @click="meeting.kickMember(m.userId)">移出</el-button>
            </div>
          </div>
          <div v-if="meeting.isHost" class="mtg-roster__foot">
            <el-button size="small" text :disabled="!meeting.floorUserId" @click="onFloor(null)">
              收回发言权
            </el-button>
          </div>
        </aside>

        <!-- 控制条 -->
        <footer class="mtg-stage__controls">
          <button
            class="mtg-btn"
            :class="{ 'mtg-btn--off': meeting.muted }"
            :title="meeting.muted ? '取消静音' : '静音'"
            @click="meeting.toggleMute()"
          >
            <el-icon :size="20"><Mute v-if="meeting.muted" /><Microphone v-else /></el-icon>
            <span>{{ meeting.muted ? '已静音' : '静音' }}</span>
          </button>

          <button
            v-if="isVideoMeeting"
            class="mtg-btn"
            :class="{ 'mtg-btn--off': meeting.cameraOff }"
            :title="meeting.iAmFloor || meeting.myVideoAllowed ? (meeting.cameraOff ? '开摄像头' : '关摄像头') : '向主持人申请开启视频'"
            @click="meeting.toggleCamera()"
          >
            <el-icon :size="20"><VideoCamera /></el-icon>
            <span>摄像头</span>
          </button>

          <button
            v-if="!meeting.isHost && !meeting.iAmFloor"
            class="mtg-btn"
            title="向主持人申请发言权"
            @click="meeting.requestPermission('floor')"
          >
            <el-icon :size="20"><Microphone /></el-icon>
            <span>申请发言</span>
          </button>

          <button
            class="mtg-btn"
            :class="{ 'mtg-btn--off': meeting.sharing }"
            :title="meeting.isHost || meeting.myShareAllowed ? '屏幕共享（仅桌面端，共享期间你的画面即全场焦点）' : '向主持人申请屏幕共享'"
            @click="meeting.toggleScreen()"
          >
            <el-icon :size="20"><Monitor /></el-icon>
            <span>{{ meeting.sharing ? '停止共享' : '共享' }}</span>
          </button>

          <button
            v-if="meeting.isHost"
            class="mtg-btn"
            :class="{ 'mtg-btn--on': rosterVisible }"
            title="成员管理"
            @click="rosterVisible = !rosterVisible"
          >
            <el-icon :size="20"><UserFilled /></el-icon>
            <span>成员</span>
          </button>

          <button class="mtg-btn mtg-btn--hangup" title="离开会议" @click="onLeave">
            <el-icon :size="22"><PhoneFilled /></el-icon>
            <span>离开</span>
          </button>
        </footer>
      </template>
    </div>
  </transition>
</template>

<style scoped>
.mtg-stage {
  position: fixed;
  inset: 0;
  z-index: 3000;
  background: rgba(20, 22, 26, 0.97);
  color: #fff;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 64px 24px 120px;
  box-sizing: border-box;
  overflow-y: auto;
}
.mtg-fade-enter-active,
.mtg-fade-leave-active {
  transition: opacity 0.24s ease;
}
.mtg-fade-enter-from,
.mtg-fade-leave-to {
  opacity: 0;
}
.mtg-stage__center {
  margin: auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}
.mtg-stage__top {
  position: absolute;
  top: 16px;
  left: 24px;
  right: 24px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}
.mtg-stage__meta {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}
.mtg-stage__title {
  font-weight: 600;
  max-width: 320px;
}
.mtg-stage__code {
  border: 1px dashed rgba(255, 255, 255, 0.35);
  background: none;
  color: #c9cdd4;
  border-radius: 6px;
  font-size: 12px;
  padding: 2px 8px;
  cursor: pointer;
}
.mtg-stage__code:hover {
  color: #fff;
}
.mtg-stage__count,
.mtg-stage__timer {
  font-size: 13px;
  color: #c9cdd4;
  font-variant-numeric: tabular-nums;
}
.mtg-stage__flags {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}
.mtg-stage__landscape {
  color: #ffd591;
}
.mtg-stage__flag {
  color: #ffd591;
}
.mtg-stage__flag--dim {
  color: #86909c;
}
.mtg-stage__sub {
  color: #c9cdd4;
  font-size: 13px;
}
.mtg-grid {
  display: grid;
  gap: 10px;
  width: 100%;
  max-width: 860px;
  margin-top: 12px;
  grid-template-columns: repeat(3, minmax(0, 1fr));
}
.mtg-grid[data-count='1'] {
  grid-template-columns: repeat(1, minmax(0, 1fr));
  max-width: 300px;
}
.mtg-grid[data-count='2'],
.mtg-grid[data-count='4'] {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  max-width: 560px;
}
/* 焦点格：排到第一位并独占整行（16:9），其余格按 4:3 小格排布。
   放大靠 order/span，格内 GroupCallTile 的流绑定与音频出口纹丝不动 */
.mtg-grid--focused .mtg-cell--main {
  grid-column: 1 / -1;
  order: -1;
}
.mtg-grid--focused .mtg-cell--main :deep(.gctile) {
  aspect-ratio: 16 / 9;
}
/* 屏幕共享那一路内容完整不裁剪（同 1:1 通话接收端口径）；发言人仍 cover 铺满 */
.mtg-cell--main :deep(.gctile__media:not(.gctile__media--hidden)) {
  object-fit: cover;
}
.mtg-cell--main.mtg-cell--sharing :deep(.gctile__media:not(.gctile__media--hidden)) {
  object-fit: contain;
}
.mtg-cell {
  position: relative;
  min-width: 0;
}
.mtg-cell__badge {
  position: absolute;
  top: 6px;
  right: 6px;
  z-index: 2;
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 8px;
  background: rgba(0, 0, 0, 0.55);
}
.mtg-stage__hint {
  margin-top: 12px;
  font-size: 13px;
  color: #e6a23c;
  min-height: 18px;
}
.mtg-requests {
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 100%;
  max-width: 420px;
}
.mtg-requests__item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  padding: 4px 12px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 213, 145, 0.35);
}
.mtg-requests__item span {
  flex: 1;
  min-width: 0;
}
.mtg-roster {
  position: absolute;
  top: 56px;
  right: 24px;
  width: 300px;
  max-height: calc(100% - 180px);
  overflow-y: auto;
  background: rgba(34, 37, 43, 0.96);
  border: 1px solid rgba(255, 255, 255, 0.08);
  border-radius: 12px;
  padding: 12px;
  z-index: 5;
}
.mtg-roster__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-weight: 600;
  margin-bottom: 8px;
}
.mtg-roster__item {
  padding: 8px 0;
  border-top: 1px solid rgba(255, 255, 255, 0.06);
}
.mtg-roster__who {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  flex-wrap: wrap;
}
.mtg-roster__btns {
  margin-top: 4px;
  display: flex;
  gap: 2px;
  flex-wrap: wrap;
}
.mtg-roster__foot {
  margin-top: 8px;
  border-top: 1px solid rgba(255, 255, 255, 0.06);
  padding-top: 6px;
}
.mtg-stage__controls {
  position: absolute;
  bottom: 28px;
  left: 50%;
  transform: translateX(-50%);
  display: flex;
  align-items: center;
  gap: 16px;
}
.mtg-btn {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  width: 60px;
  height: 60px;
  border: none;
  cursor: pointer;
  color: #fff;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.12);
  transition: background 0.15s ease;
}
.mtg-btn span {
  font-size: 11px;
}
.mtg-btn:hover {
  background: rgba(255, 255, 255, 0.22);
}
.mtg-btn--off {
  background: rgba(245, 108, 108, 0.55);
}
.mtg-btn--on {
  background: rgba(33, 166, 117, 0.55);
}
.mtg-btn--hangup {
  background: #e34d59;
}
.mtg-btn--hangup:hover {
  background: #c93f4a;
}
@media (max-width: 720px) {
  .mtg-stage {
    padding: 88px 12px 110px;
  }
  .mtg-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .mtg-roster {
    left: 12px;
    right: 12px;
    width: auto;
  }
}
</style>
