<template>
  <div
    class="chat-window"
    @dragenter.prevent="onDragEnter"
    @dragover.prevent="onDragOver"
    @dragleave="onDragLeave"
    @drop.prevent="onDrop"
  >
    <!-- ==================== 头部 ==================== -->
    <header class="chat-window__header">
      <!-- 窄屏下聊天窗口全屏，这是回到会话列表的唯一入口；宽屏有左侧列表，按钮隐藏 -->
      <el-button class="chat-window__back" text :icon="ArrowLeft" @click="router.push({ name: 'chat' })" />
      <div class="chat-window__heading">
        <span class="chat-window__name im-ellipsis">{{ title }}</span>
        <span v-if="subtitle" class="chat-window__subtitle">{{ subtitle }}</span>
      </div>
      <div class="chat-window__actions">
        <el-tooltip v-if="canCall" content="语音通话" placement="bottom">
          <el-button text :icon="Microphone" :disabled="callBusy" @click="startCall('audio')" />
        </el-tooltip>
        <el-tooltip v-if="canCall" content="视频通话" placement="bottom">
          <el-button text :icon="VideoCamera" :disabled="callBusy" @click="startCall('video')" />
        </el-tooltip>
        <!-- 群通话入口只在群聊出现：与单聊那两个按钮并存，因为两者是不同的 store、不同的浮层 -->
        <el-tooltip v-if="canGroupCall" content="群语音通话" placement="bottom">
          <el-button text :icon="Microphone" :disabled="callBusy" @click="openGroupCall('audio')" />
        </el-tooltip>
        <el-tooltip v-if="canGroupCall" content="群视频通话" placement="bottom">
          <el-button text :icon="VideoCamera" :disabled="callBusy" @click="openGroupCall('video')" />
        </el-tooltip>
        <el-tooltip v-if="peerUserId" content="查看资料" placement="bottom">
          <el-button text :icon="User" @click="openProfile" />
        </el-tooltip>
        <el-tooltip content="多选（选中多条消息可合并转发）" placement="bottom">
          <el-button text :icon="Finished" @click="enterSelectMode" />
        </el-tooltip>
        <el-tooltip content="搜索消息" placement="bottom">
          <el-button text :icon="Search" @click="toggleSearch" />
        </el-tooltip>
        <el-tooltip v-if="isGroup" content="群设置" placement="bottom">
          <el-button text :icon="Setting" @click="showGroupSettings = true" />
        </el-tooltip>
        <el-tooltip content="全部标记已读" placement="bottom">
          <el-button text :icon="Select" @click="markAllRead" />
        </el-tooltip>
        <el-tooltip content="清空聊天记录" placement="bottom">
          <el-button text :icon="Delete" @click="confirmClearRecords" />
        </el-tooltip>
        <el-tooltip content="刷新消息" placement="bottom">
          <el-button text :icon="Refresh" :loading="loading" @click="reload" />
        </el-tooltip>
      </div>
    </header>

    <!-- 本群已有群通话在进行时的提示条。
         数据来源是「进入这个群聊时查一次 REST」（服务端不往全群广播开了一路通话：
         im-websocket 手上没有群成员名单，要广播就得让业务模块反向喂名单，星型约束不允许）。
         已知边界：进群之后别人才开的通话，这条不出现，退出重进或点刷新才会再查到。 -->
    <div v-if="groupCallBanner" class="chat-window__gcall-bar">
      <el-icon :size="14"><Microphone /></el-icon>
      <span class="im-ellipsis">群里正在进行{{ groupCallBanner.mediaLabel }}（{{ groupCallBanner.count }} 人）</span>
      <el-button text size="small" type="primary" :disabled="callBusy" @click="joinGroupCall">加入</el-button>
      <el-button text size="small" @click="groupcall.clearActive()">忽略</el-button>
    </div>

    <!-- ==================== 搜索栏 ==================== -->
    <div v-if="searchVisible" class="chat-window__search">
      <el-input
        v-model.trim="searchKeyword"
        placeholder="搜索消息内容"
        clearable
        :prefix-icon="Search"
        @clear="closeSearch"
        @keyup.enter="doSearch"
      />
      <el-button text size="small" @click="closeSearch">
        <el-icon><Close /></el-icon>
      </el-button>
    </div>

    <!-- 搜索结果 -->
    <div v-if="searching" class="chat-window__search-results im-scroll">
      <div class="chat-window__search-header">
        <span>搜索结果（{{ searchResults.length }}{{ searchHasMore ? '+' : '' }}）</span>
        <el-button v-if="searchHasMore" link type="primary" :loading="searchLoading" @click="loadMoreSearch">
          加载更多
        </el-button>
      </div>
      <div
        v-for="item in searchResults"
        :key="item.messageId"
        class="chat-window__search-item"
        @click="onSearchResultClick(item)"
      >
        <span class="chat-window__search-sender">{{ item.fromNickname }}</span>
        <span class="chat-window__search-content" v-html="highlightSearch(item.content)"></span>
      </div>
      <div v-if="!searchResults.length && !searchLoading" class="chat-window__search-empty">
        未找到匹配的消息
      </div>
    </div>

    <!-- ==================== 消息区 ==================== -->
    <div class="chat-window__main">
    <div
      ref="scrollRef"
      class="chat-window__body im-scroll"
      @scroll.passive="onScroll"
      @wheel.passive="onUserScrollIntent"
      @touchmove.passive="onUserScrollIntent"
      @mousedown="onUserScrollIntent"
    >
      <!-- 内容层：给 ResizeObserver 监听高度变化，图片加载/气泡重排后才能补钉到底部 -->
      <div ref="contentRef" class="chat-window__content">
        <div v-if="hasMore" class="chat-window__more">
          <el-button link type="primary" :loading="loadingMore" @click="loadMore">查看更早的消息</el-button>
        </div>
        <div v-else-if="messages.length" class="chat-window__more chat-window__more--end">没有更早的消息了</div>

        <template v-for="(item, index) in messages" :key="item.messageId || item.clientMsgId">
          <div v-if="showDivider(index)" class="chat-window__divider">{{ formatMsgTime(item.sendTime) }}</div>
          <div :data-msg-id="item.messageId ? asId(item.messageId) : undefined">
            <MessageBubble
              :message="item"
              :show-sender="isGroup"
              :is-group="isGroup"
              :selectable="selectMode"
              :selected="isSelected(item)"
              @menu="(event) => onBubbleMenu(event, item)"
              @resend="onResend"
              @discard="onDiscard"
              @view-file="onViewFile"
              @view-image="onViewImage"
              @view-flash="onViewFlash"
              @jump-quote="onJumpQuote"
              @react="onReact"
              @view-card="onViewCard"
              @open-location="onOpenLocation"
              @view-merged="onViewMerged"
              @toggle-select="toggleSelect"
              @vote="onVote"
              @close-vote="onCloseVote"
              @chain="onChain"
              @close-chain="onCloseChain"
              @open-packet="onOpenPacket"
              @view-moment="onViewMoment"
            />
          </div>
        </template>

        <div v-if="!messages.length && !loading" class="chat-window__empty">
          <el-empty description="还没有消息，发一条打个招呼吧" :image-size="80" />
        </div>
      </div>
    </div>
      <WatermarkOverlay v-if="settings.chatWatermark && selfWatermark" :text="selfWatermark" />
    </div>

    <!-- 滚上去看历史时来了新消息，不强行拽回底部，改成给一个入口 -->
    <transition name="el-fade-in">
      <div v-if="showJump" class="chat-window__jump" @click="jumpToBottom">
        <el-icon><ArrowDown /></el-icon>
        <span>新消息</span>
      </div>
    </transition>

    <!-- ==================== 多选操作栏（选中模式下顶替输入区） ==================== -->
    <footer v-show="selectMode" class="chat-window__select-bar">
      <span class="chat-window__select-count">已选 {{ selectedCount }} 条</span>
      <el-button text @click="toggleSelectAll">全选</el-button>
      <span class="chat-window__select-spacer"></span>
      <el-button @click="exitSelectMode">取消</el-button>
      <el-button type="primary" :disabled="selectedCount < 2" @click="openMergedPicker">合并转发</el-button>
    </footer>

    <!-- ==================== 输入区 ==================== -->
    <footer v-show="!selectMode" class="chat-window__input">
      <div class="chat-window__toolbar">
        <!-- 键盘 / 语音切换：与微信同构，语音模式下输入框换成「按住说话」。
             用文字而不是图标：图标库里没有合适的键盘图标，而「语音/键盘」在手机上比猜图标快 -->
        <el-tooltip v-if="canVoice" :content="voiceMode ? '改用键盘输入' : '改用语音输入（按住说话，松开发送，上滑取消）'" placement="top">
          <el-button text size="small" class="chat-window__mode-toggle" @click="toggleVoiceMode">
            {{ voiceMode ? '键盘' : '语音' }}
          </el-button>
        </el-tooltip>

        <el-popover
          v-model:visible="emojiVisible"
          placement="top-start"
          trigger="click"
          :width="360"
          :show-arrow="false"
        >
          <template #reference>
            <el-button text :icon="Sunny" title="表情" />
          </template>
          <EmojiPicker @select="onEmoji" />
        </el-popover>

        <!-- 图标按钮 + 隐藏 input（JS 调起）。注：荣耀自带浏览器会对本站点拦截
             文件选择框（隔离测试页证实连原生可见 input 都不弹，微信内正常），
             属浏览器站点级风控，非代码问题 -->
        <el-tooltip v-if="canUpload" content="添加图片到输入框（可一次勾多个，也能把图片拖进窗口或 Ctrl+V 粘贴截图）" placement="top">
          <el-button text :icon="Picture" @click="pickImage" />
        </el-tooltip>
        <el-tooltip v-if="canUpload" content="添加文件到输入框（可拖进窗口或 Ctrl+V 粘贴；音频会作为语音消息）" placement="top">
          <el-button text :icon="FolderOpened" @click="pickFile" />
        </el-tooltip>
        <el-tooltip content="发送名片（把一位好友的资料卡发到当前会话）" placement="top">
          <el-button text :icon="Postcard" @click="openCardPicker" />
        </el-tooltip>
        <el-tooltip content="发送位置（一个坐标 + 文字地址，对方可在地图里打开）" placement="top">
          <el-button text :icon="Location" @click="openLocationPicker" />
        </el-tooltip>
        <!-- 投票/接龙只给群聊：计票与汇总的对象是「群成员」，单聊好友之间没有这个语义，入口隐藏 -->
        <el-tooltip v-if="isGroup" content="发起投票（一个主题 + 多个选项，成员可选并实时计票）" placement="top">
          <el-button text :icon="Histogram" @click="openVoteDialog" />
        </el-tooltip>
        <el-tooltip v-if="isGroup" content="发起接龙（一个主题，成员依次加入自己的一条，实时汇总）" placement="top">
          <el-button text :icon="Operation" @click="openChainDialog" />
        </el-tooltip>
        <!-- 转账只给单聊：群聊里「转给会话」没有明确目标，一人转全群等于变相发红包，那条路已经有入口 -->
        <el-tooltip v-if="!isGroup && walletState.transferEnabled" content="转账（仅单聊，即时到账）" placement="top">
          <el-button text :icon="Coin" @click="openTransferDialog" />
        </el-tooltip>
        <el-tooltip v-if="walletState.transferEnabled" content="发红包（单聊对方独占一份，群聊拼手气）" placement="top">
          <el-button text :icon="Present" @click="openPacketDialog" />
        </el-tooltip>

        <!-- 常用语：点一条直接发送，行右侧铅笔才是「先填入输入框」；增删在「管理」里 -->
        <el-popover
          v-model:visible="quickVisible"
          placement="top-start"
          trigger="click"
          :width="300"
          :show-arrow="false"
          @show="onQuickShow"
        >
          <template #reference>
            <el-button text :icon="Collection" title="常用语" />
          </template>
          <div class="chat-window__quick">
            <div class="chat-window__quick-head">
              <span>常用语</span>
              <el-button v-if="!quickEditing" text size="small" :icon="Setting" @click="startQuickEdit">
                管理
              </el-button>
              <template v-else>
                <el-button text size="small" :loading="quickSaving" @click="saveQuickList">保存</el-button>
                <el-button text size="small" @click="cancelQuickEdit">取消</el-button>
              </template>
            </div>
            <div v-if="!quickEditing" class="chat-window__quick-list im-scroll">
              <div
                v-for="(q, idx) in quickList"
                :key="idx"
                class="chat-window__quick-item"
                title="点击直接发送"
                @click="sendQuickReply(q)"
              >
                <span class="chat-window__quick-item-text">{{ q }}</span>
                <el-button
                  class="chat-window__quick-insert"
                  text
                  size="small"
                  :icon="EditPen"
                  title="填入输入框（不直接发送）"
                  @click.stop="useQuickReply(q)"
                />
              </div>
              <div v-if="quickLoading" class="chat-window__quick-empty">加载中…</div>
              <div v-else-if="!quickList.length" class="chat-window__quick-empty">
                还没有常用语，点「管理」加几句
              </div>
            </div>
            <template v-else>
              <div class="chat-window__quick-list im-scroll">
                <div v-for="(q, idx) in quickEditList" :key="`${idx}-${q}`" class="chat-window__quick-row">
                  <span class="chat-window__quick-text">{{ q }}</span>
                  <el-button text size="small" :icon="DeleteIcon" @click="removeQuickItem(idx)" />
                </div>
                <div v-if="!quickEditList.length" class="chat-window__quick-empty">
                  清单已空，保存后常用语就全部清掉了
                </div>
              </div>
              <el-input
                v-model="quickNew"
                size="small"
                :maxlength="MAX_QUICK_LENGTH"
                placeholder="新增一条，回车确认"
                @keyup.enter="addQuickItem"
              />
              <el-button
                class="chat-window__quick-draft"
                size="small"
                text
                :icon="Plus"
                :disabled="!(draft || '').trim()"
                @click="saveDraftAsQuick"
              >
                把当前输入存为常用语
              </el-button>
            </template>
          </div>
        </el-popover>
        <input ref="imageInputRef" type="file" accept="image/*" multiple class="chat-window__file-input" @change="onPicked" />
        <input ref="fileInputRef" type="file" multiple class="chat-window__file-input" @change="onPicked" />

        <el-tooltip
          v-if="canUpload"
          content="开启后本次发送的图片/文件/视频会带上你的昵称水印，接收方查看时可见"
          placement="top"
        >
          <el-checkbox v-model="attachWatermark" class="chat-window__wm-check">附件加水印</el-checkbox>
        </el-tooltip>

        <el-tooltip
          v-if="canUpload && !isGroup"
          content="开启后本次发送的图片作为闪照：对方只能查看一次，倒计时结束自动销毁（仅单聊支持，群聊不生效）"
          placement="top"
        >
          <span class="chat-window__flash-group">
            <el-checkbox v-model="attachFlash" class="chat-window__wm-check">闪照</el-checkbox>
            <el-input-number
              v-if="attachFlash"
              v-model="flashSeconds"
              :min="1"
              :max="60"
              size="small"
              controls-position="right"
              class="chat-window__flash-seconds"
            />
          </span>
        </el-tooltip>

        <!-- 后台上传进度：每个在传附件一行，仅提示不阻塞；传完自行从队列消失 -->
        <div v-if="uploading" class="chat-window__progress-stack">
          <span
            v-for="t in uploadTasks"
            :key="t.id"
            class="chat-window__progress"
            :title="t.name"
          >
            <el-progress
              :percentage="t.percent"
              :stroke-width="4"
              :show-text="false"
              :status="t.stage === 'instant' || t.stage === 'done' ? 'success' : undefined"
              style="width: 120px"
            />
            <span class="chat-window__progress-text">{{ t.name }} · {{ taskStageText(t) }}</span>
          </span>
        </div>
      </div>

      <!-- 被禁言时的提示 -->
      <div v-if="isMuted" class="chat-window__muted-notice">
        {{ isMuteAll ? '群聊已开启全员禁言，仅管理员与群主可发言' : '你已被禁言，无法发送消息' }}
      </div>

      <!-- 回复横幅：选定了要回复的消息后在输入框上方展示，点右侧 X 取消 -->
      <div v-if="replyTarget" class="chat-window__reply-banner">
        <div class="chat-window__reply-info">
          <span class="chat-window__reply-label">回复 {{ replyTarget.fromNickname }}</span>
          <span class="chat-window__reply-content im-ellipsis">{{ replyPreview }}</span>
        </div>
        <el-button text :icon="Close" size="small" @click="cancelReply" />
      </div>

      <!-- 编辑横幅：进入编辑态后在输入框上方展示，把原文回填进输入框，点右侧 X 取消 -->
      <div v-if="editingMessage" class="chat-window__reply-banner">
        <div class="chat-window__reply-info">
          <span class="chat-window__reply-label">编辑消息</span>
          <span class="chat-window__reply-content im-ellipsis">{{ editingMessage.content }}</span>
        </div>
        <el-button text :icon="Close" size="small" @click="cancelEdit" />
      </div>

      <!-- 待发送附件托盘：选 / 拖 / 粘 三个入口都先落这里，点「发送」才真正上传发送。
           卡片在左侧一个挨着一个横向排，「待发送 N / 9」与「清空」放在同一行的右侧 -->
      <div v-if="tray.length" class="chat-window__tray">
        <div class="chat-window__tray-list im-scroll">
          <div v-for="item in tray" :key="item.id" class="chat-window__tray-item">
            <!-- 图片看缩略图，点开能放大；发送前发现选错了直接叉掉 -->
            <img
              v-if="item.url"
              :src="item.url"
              :alt="item.name"
              :title="item.name + '（点击放大）'"
              class="chat-window__tray-thumb"
              @click="onViewImage({ url: item.url })"
            />
            <div v-else class="chat-window__tray-card">
              <el-icon :size="22"><component :is="trayIcon(item.kind)" /></el-icon>
              <span class="chat-window__tray-name im-ellipsis" :title="item.name">{{ item.name }}</span>
              <span class="chat-window__tray-size">{{ trayLabel(item) }}</span>
            </div>
            <!-- 马赛克入口只对图片显形；常驻可见（旧版 hover 才显形，用户普遍找不到入口） -->
            <el-button
              v-if="item.kind === 'image'"
              class="chat-window__tray-mosaic"
              text
              :icon="Grid"
              size="small"
              title="打马赛克（发送前像素化敏感区域，纯本地处理不上传原图）"
              @click="openMosaic(item)"
            />
            <!-- ✕ 默认藏着，鼠标移到这张卡片上才显形（位置与样式里的说明配套） -->
            <el-button
              class="chat-window__tray-del"
              text
              :icon="Close"
              size="small"
              :title="item.kind === 'image' ? '移除（点缩略图可放大）' : '移除'"
              @click="removeTrayItem(item)"
            />
          </div>
        </div>
        <div class="chat-window__tray-side">
          <span class="chat-window__tray-count">待发送 {{ tray.length }} / {{ MAX_PENDING_FILES }}</span>
          <el-button text size="small" @click="clearTray">清空</el-button>
        </div>
      </div>

      <el-input
        ref="inputRef"
        v-show="!talkActive"
        v-model="draft"
        type="textarea"
        :rows="isMobile ? 1 : 3"
        resize="none"
        :maxlength="MAX_TEXT_LENGTH"
        :show-word-limit="!isMobile"
        :disabled="isMuted"
        :placeholder="inputPlaceholder"
        @keydown.enter="onEnter"
      />

      <!-- 语音模式：输不进去字，改为按住说话。上传中置 busy，免得连按发出一串语音 -->
      <HoldTalkButton
        v-if="talkActive"
        class="chat-window__talk"
        label="按住说话"
        :busy="transcribing"
        busy-label="发送中…"
        @result="onTalkResult"
        @state="onTalkState"
      />

      <!-- @ 提及选择器 -->
      <el-popover
        :visible="mentionVisible"
        placement="top-start"
        :width="240"
        :show-arrow="false"
      >
        <template #reference>
          <span />
        </template>
        <div class="chat-window__mention-list im-scroll">
          <div
            v-if="isGroup"
            class="chat-window__mention-item"
            @mousedown.prevent="selectMention({ userId: 0, displayName: '所有人' })"
          >
            @所有人
          </div>
          <div
            v-for="m in mentionMembers"
            :key="m.userId"
            class="chat-window__mention-item"
            @mousedown.prevent="selectMention(m)"
          >
            {{ m.nicknameInGroup || m.displayName || m.nickname }}
          </div>
          <div v-if="!mentionMembers.length && !isGroup" class="chat-window__mention-empty">
            暂无群成员
          </div>
        </div>
      </el-popover>

      <div class="chat-window__send-row">
        <el-button type="primary" :loading="sending" :disabled="!canSend" @click="sendMessage">
          {{ editingMessage ? '保存' : '发送' }}<span v-if="!editingMessage && tray.length">（{{ pendingCount }} 条）</span>
        </el-button>
      </div>

    </footer>

    <!-- 拖拽进托盘（PC 浏览器 / Electron 桌面端）：手机没有 HTML5 拖放，acceptsDrop 里已排除 -->
    <div v-if="dropActive" class="chat-window__drop">
      <el-icon :size="30"><FolderOpened /></el-icon>
      <span>松开即可添加到「{{ title }}」的待发送</span>
      <span class="chat-window__drop-sub">图片 / 文件 / 视频都能拖进来，一次最多 {{ MAX_PENDING_FILES }} 个（也可以 Ctrl+V 粘贴）</span>
    </div>

    <!-- 录音遮罩（微信同款三层）：中部波形气泡悬空、底部两颗落点胶囊、最底「松开」面板。
         手指盖住了按钮，所以在窗口中部给可读反馈；整体 pointer-events:none 不抢手势 -->
    <div v-if="talkActive && talkState !== 'idle'" class="chat-window__talk-mask">
      <div class="chat-window__talk-stage">
        <div class="chat-window__talk-bubble">
          <div class="chat-window__talk-wave">
            <span
              v-for="(h, i) in TALK_WAVE"
              :key="i"
              class="chat-window__talk-bar"
              :style="{ height: h * 100 + '%', animationDelay: (i % 5) * -0.16 + 's' }"
            />
          </div>
          <span class="chat-window__talk-seconds">{{ talkSeconds }}″</span>
        </div>
        <div class="chat-window__talk-tip">{{ talkZoneTip }}</div>
      </div>
      <div class="chat-window__talk-pills">
        <div class="chat-window__talk-pill chat-window__talk-pill--cancel" :class="{ 'is-active': talkState === 'cancel' }">取消</div>
        <div class="chat-window__talk-pill chat-window__talk-pill--text" :class="{ 'is-active': talkState === 'toText' }">滑到这里 转文字</div>
      </div>
      <div class="chat-window__talk-sheet" :class="{ 'is-cancel': talkState === 'cancel', 'is-text': talkState === 'toText' }">
        {{ talkSheetText }}
      </div>
    </div>

    <ContextMenu
      v-model:visible="menu.visible"
      :x="menu.x"
      :y="menu.y"
      :items="menuItems"
      @select="onMenuSelect"
    />

    <FileViewer
      v-model:visible="viewer.visible"
      :file-url="viewer.fileUrl"
      :file-name="viewer.fileName"
      :file-size="viewer.fileSize"
      :watermark="viewer.watermark"
      :allow-download="!settings.previewNoDownload"
    />

    <!-- 带水印图片的放大预览：内置灯箱只显示 <img>、盖不上水印层，故用自绘弹窗 -->
    <el-dialog
      v-model="imageViewer.visible"
      title="图片预览"
      width="70vw"
      top="5vh"
      append-to-body
      destroy-on-close
      class="im-image-viewer"
    >
      <div class="im-image-viewer__stage">
        <img v-if="imageViewer.url" :src="imageViewer.url" alt="图片预览" />
        <WatermarkOverlay v-if="imageViewer.watermark" :text="imageViewer.watermark" />
      </div>
    </el-dialog>

    <ForwardDialog
      v-model:visible="forwardDialog.visible"
      :message-id="forwardDialog.messageId"
    />

    <!-- 合并转发目标选择：多选会话，一次把打包记录发到多个会话 -->
    <el-dialog v-model="mergedPicker.visible" title="合并转发到" width="400px" append-to-body>
      <el-input
        v-model="mergedPicker.keyword"
        placeholder="搜索会话名称"
        clearable
        :prefix-icon="Search"
        style="margin-bottom: 10px"
      />
      <div class="chat-window__merged-list im-scroll">
        <div
          v-for="conv in mergedTargets"
          :key="asId(conv.conversationId)"
          class="chat-window__merged-item"
          :class="{ 'is-selected': mergedPicker.selected.some((sid) => sameId(sid, conv.conversationId)) }"
          @click="toggleMergedTarget(conv)"
        >
          <UserAvatar :src="conv.avatar" :name="conv.name" :size="36" />
          <div class="chat-window__merged-item-name im-ellipsis">{{ conv.name }}</div>
          <el-icon v-if="mergedPicker.selected.some((sid) => sameId(sid, conv.conversationId))" class="chat-window__merged-check"><Select /></el-icon>
        </div>
        <el-empty v-if="!mergedTargets.length" description="暂无匹配的会话" :image-size="60" />
      </div>
      <template #footer>
        <el-button @click="mergedPicker.visible = false">取消</el-button>
        <el-button type="primary" :disabled="!mergedPicker.selected.length" @click="doMergedForward">
          发送{{ mergedPicker.selected.length ? `（${mergedPicker.selected.length}）` : '' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 聊天记录查看器：展开气泡里的合并转发快照 -->
    <MergedRecordDialog
      v-model:visible="mergedViewer.visible"
      :title="mergedViewer.title"
      :messages="mergedViewer.messages"
    />

    <!-- 动态卡片（msgType=15）点开的那一屏：与交友页复用同一个组件，2050 的提示与评论口径只长一处 -->
    <MomentDetailDialog v-model:visible="momentViewer.visible" :moment-id="momentViewer.momentId" />

    <!-- 名片选择器：搜好友、选中即把他资料卡发到当前会话 -->
    <el-dialog v-model="cardPicker.visible" title="发送名片" width="420px" append-to-body>
      <el-input
        v-model="cardPicker.keyword"
        placeholder="搜索好友昵称 / 备注"
        clearable
        :prefix-icon="Search"
        class="chat-window__card-search"
      />
      <div class="chat-window__card-list im-scroll">
        <el-empty v-if="!cardCandidates.length" description="没有可分享的好友" :image-size="60" />
        <div
          v-for="f in cardCandidates"
          :key="asId(f.friendId)"
          class="chat-window__card-item"
          @click="sendCard(f)"
        >
          <UserAvatar :src="f.avatar" :name="friendDisplayName(f)" :size="36" />
          <div class="chat-window__card-item-name im-ellipsis">
            {{ friendDisplayName(f) }}
            <span v-if="f.isSelf" class="chat-window__card-self">我的名片</span>
          </div>
          <el-button link type="primary" size="small">发送</el-button>
        </div>
      </div>
    </el-dialog>

    <!-- 位置发送：填地址 + 经纬度（可一键取本机定位） -->
    <el-dialog v-model="locationDialog.visible" title="发送位置" width="420px" append-to-body>
      <el-form label-width="72px" @submit.prevent>
        <el-form-item label="地址">
          <el-input v-model="locationDialog.name" placeholder="例如：公司楼下 / XX 路 XX 号" maxlength="200" />
        </el-form-item>
        <el-form-item label="纬度">
          <el-input v-model="locationDialog.latitude" placeholder="-90 ~ 90" />
        </el-form-item>
        <el-form-item label="经度">
          <el-input v-model="locationDialog.longitude" placeholder="-180 ~ 180" />
        </el-form-item>
      </el-form>
      <template #footer>
        <div class="chat-window__loc-footer">
          <el-button text :loading="locationDialog.locating" :icon="Location" @click="useMyLocation">获取我的位置</el-button>
          <span class="chat-window__loc-spacer"></span>
          <el-button @click="locationDialog.visible = false">取消</el-button>
          <el-button type="primary" @click="sendLocation">发送</el-button>
        </div>
      </template>
    </el-dialog>

    <!-- 点位置卡片后选地图：默认每次都问，勾了「记住」就把这家钉进设置，以后直接开 -->
    <el-dialog v-model="mapPicker.visible" title="用哪个地图打开" width="360px" append-to-body>
      <div class="chat-window__map-picker">
        <div class="chat-window__map-addr im-ellipsis" :title="mapPicker.name">{{ mapPicker.name || '位置' }}</div>
        <el-button
          v-for="item in MAP_PROVIDERS"
          :key="item.key"
          class="chat-window__map-item"
          @click="chooseMap(item.key)"
        >{{ item.label }}</el-button>
      </div>
      <template #footer>
        <div class="chat-window__loc-footer">
          <el-checkbox v-model="mapPicker.remember">记住我的选择，以后直接打开</el-checkbox>
          <span class="chat-window__loc-spacer"></span>
          <el-button @click="mapPicker.visible = false">取消</el-button>
        </div>
      </template>
    </el-dialog>

    <!-- 发起投票：主题 + 动态选项 + 单选/多选 + 是否匿名 -->
    <el-dialog v-model="voteDialog.visible" title="发起投票" width="440px" append-to-body>
      <el-form label-width="64px" @submit.prevent>
        <el-form-item label="主题">
          <el-input v-model="voteDialog.title" placeholder="例如：周会时间怎么定？" maxlength="200" />
        </el-form-item>
        <el-form-item label="选项">
          <div class="chat-window__vote-options">
            <div v-for="(opt, idx) in voteDialog.options" :key="idx" class="chat-window__vote-option">
              <el-input v-model="voteDialog.options[idx]" :placeholder="'选项 ' + (idx + 1)" maxlength="100" />
              <el-button
                text
                :icon="DeleteIcon"
                :disabled="voteDialog.options.length <= 2"
                @click="removeVoteOption(idx)"
              />
            </div>
            <el-button text :icon="Plus" :disabled="voteDialog.options.length >= MAX_VOTE_OPTIONS" @click="addVoteOption">添加选项</el-button>
          </div>
        </el-form-item>
        <el-form-item label="方式">
          <el-switch v-model="voteDialog.multiple" active-text="多选" inactive-text="单选" />
          <el-switch v-model="voteDialog.anonymous" class="chat-window__vote-anon" active-text="匿名" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="voteDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="voteDialog.submitting" @click="sendVote">发送</el-button>
      </template>
    </el-dialog>

    <!-- 发起接龙：主题 + 可选的第一条（序号与昵称快照由服务端权威生成） -->
    <el-dialog v-model="chainDialog.visible" title="发起接龙" width="440px" append-to-body>
      <el-form label-width="72px" @submit.prevent>
        <el-form-item label="主题">
          <el-input v-model="chainDialog.title" placeholder="例如：周六聚餐报名接龙" maxlength="200" />
        </el-form-item>
        <el-form-item label="第一条">
          <el-input
            v-model="chainDialog.firstEntry"
            type="textarea"
            :rows="2"
            placeholder="你这一条接龙内容（可留空，发送后再点「参与接龙」补）"
            maxlength="200"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="chainDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="chainDialog.submitting" @click="sendChain">发送</el-button>
      </template>
    </el-dialog>

    <!-- 转账：收款人就是当前单聊的对方，金额与附言才是用户要填的 -->
    <el-dialog v-model="transferDialog.visible" title="转账" width="400px" append-to-body>
      <el-form label-width="64px" @submit.prevent>
        <el-form-item label="收款人">
          <span class="chat-window__money-peer">{{ transferDialog.peerName }}</span>
        </el-form-item>
        <el-form-item label="金额">
          <el-input v-model="transferDialog.amount" type="number" :min="1" placeholder="积分" />
          <div class="chat-window__money-tip">
            余额 {{ walletState.balance }} 积分，单笔 {{ walletState.transferMin }} ~ {{ walletState.transferMax }}
          </div>
        </el-form-item>
        <el-form-item label="附言">
          <el-input v-model="transferDialog.memo" maxlength="60" placeholder="可空，最多 60 字" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="transferDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="transferDialog.submitting" @click="submitTransfer">确认转账</el-button>
      </template>
    </el-dialog>

    <!-- 发红包：单聊不露份数（后端强制 1 份），群聊才需要选份数 -->
    <el-dialog v-model="packetDialog.visible" :title="isGroup ? '发群红包' : '发专属红包'" width="420px" append-to-body>
      <el-form label-width="64px" @submit.prevent>
        <el-form-item label="总额">
          <el-input v-model="packetDialog.amount" type="number" :min="1" placeholder="积分" />
          <div class="chat-window__money-tip">
            余额 {{ walletState.balance }} 积分，单个红包最多 {{ walletState.packetMax }}，且每份至少 1 积分
          </div>
        </el-form-item>
        <el-form-item v-if="isGroup" label="份数">
          <el-input v-model="packetDialog.count" type="number" :min="1" :max="walletState.packetMaxCount" />
          <div class="chat-window__money-tip">最多 {{ walletState.packetMaxCount }} 份，{{ walletState.packetExpireHours }} 小时没人领自动退回</div>
        </el-form-item>
        <el-form-item label="祝福语">
          <el-input v-model="packetDialog.greeting" maxlength="30" placeholder="可空，默认「恭喜发财，大吉大利」" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="packetDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="packetDialog.submitting" @click="submitPacket">发红包</el-button>
      </template>
    </el-dialog>

    <!-- 红包详情：领取态每次都是现取，所以关闭后再开能看到最新名单 -->
    <el-dialog v-model="packetView.visible" title="红包" width="360px" append-to-body>
      <div v-loading="packetView.loading" class="chat-window__packet">
        <template v-if="packetView.data">
          <div class="chat-window__packet-greeting">{{ packetView.data.greeting || '恭喜发财，大吉大利' }}</div>
          <div class="chat-window__packet-sub">来自 {{ packetView.senderName }} · {{ packetView.data.claimedCount }}/{{ packetView.data.totalCount }} 份</div>
          <div class="chat-window__packet-amount">{{ packetView.data.claimedAmount }} / {{ packetView.data.totalAmount }} 积分</div>
          <div class="chat-window__packet-state">{{ packetStateText(packetView.data.status) }}</div>
          <div class="chat-window__packet-records">
            <div v-for="r in packetView.data.records" :key="r.userId" class="chat-window__packet-record">
              <span class="chat-window__packet-seq">{{ r.seq }}</span>
              <span class="chat-window__packet-name im-ellipsis">{{ r.nickname || '用户' }}</span>
              <span class="chat-window__packet-num">{{ r.amount }}</span>
            </div>
            <div v-if="!packetView.data.records.length" class="chat-window__packet-none">还没人领取</div>
          </div>
        </template>
      </div>
      <template #footer>
        <el-button @click="packetView.visible = false">关闭</el-button>
        <el-button
          v-if="packetView.data && packetView.data.status === 'unclaimed' && !packetView.isSelf"
          type="primary"
          :loading="packetView.claiming"
          @click="claimCurrentPacket"
        >
          拆开
        </el-button>
      </template>
    </el-dialog>

    <!-- 待发图片的马赛克编辑器：保存产物就地替换托盘里的 File -->
    <ImageMosaicDialog
      v-model:visible="mosaic.visible"
      :file="mosaic.item?.file"
      @apply="onMosaicApply"
    />

    <!-- 闪照查看弹窗：倒计时由发送方选定，归零或手动关闭即抹除本地字节；
         禁掉遮罩点击与右上角关闭，避免没看清就误触销毁 -->
    <el-dialog
      v-model="flashViewer.visible"
      title="闪照预览"
      width="auto"
      top="8vh"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
      class="im-flash-viewer"
    >
      <div class="im-flash-viewer__stage">
        <img v-if="flashViewer.url" :src="flashViewer.url" alt="闪照" />
        <div class="im-flash-viewer__bar">
          <span class="im-flash-viewer__countdown">{{ flashViewer.left }}s 后自动销毁</span>
          <el-button text type="primary" size="small" @click="closeFlashViewer">立即关闭</el-button>
        </div>
      </div>
    </el-dialog>

    <GroupSettings
      v-if="isGroup"
      v-model="showGroupSettings"
      :group-id="groupId"
    />

    <!-- 发起群通话的成员选择器：它只负责选人，发信令由 groupcall store 决定（create）；
         通话进行中的追加邀请用的是 GroupCallOverlay 里自己的那一份实例 -->
    <GroupCallInviteDialog
      v-model="groupCallPickerVisible"
      :group-id="groupId"
      :max-slots="callStore.groupMaxSlots"
      title="发起群通话"
      confirm-text="呼叫"
      @confirm="startGroupCall"
    />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowLeft, Close, Delete, Document, FolderOpened, Grid, Location, Microphone, Picture, Postcard, Refresh, Search, Select, Setting, Sunny, User, VideoCamera, Finished, Histogram, Operation, Plus, Collection, Coin, Present, EditPen, Delete as DeleteIcon } from '@element-plus/icons-vue'
import MessageBubble from '@/components/MessageBubble.vue'
import HoldTalkButton from '@/components/HoldTalkButton.vue'
import EmojiPicker from '@/components/EmojiPicker.vue'
import ContextMenu from '@/components/ContextMenu.vue'
import FileViewer from '@/components/FileViewer.vue'
import WatermarkOverlay from '@/components/WatermarkOverlay.vue'
import GroupSettings from '@/components/GroupSettings.vue'
import GroupCallInviteDialog from '@/components/GroupCallInviteDialog.vue'
import ForwardDialog from '@/components/ForwardDialog.vue'
import MergedRecordDialog from '@/components/MergedRecordDialog.vue'
import MomentDetailDialog from '@/components/MomentDetailDialog.vue'
import ImageMosaicDialog from '@/components/ImageMosaicDialog.vue'
import UserAvatar from '@/components/UserAvatar.vue'
import { useChatStore, newClientMsgId } from '@/stores/chat'
import { useConversationStore } from '@/stores/conversation'
import { useAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'
import { useCallStore } from '@/stores/call'
import { useGroupcallStore } from '@/stores/groupcall'
import { useGroupStore, ROLE_ADMIN, ROLE_OWNER } from '@/stores/group'
import { useFriendStore } from '@/stores/friend'
import { useReportStore } from '@/stores/report'
import { uploadFileSmart } from '@/api/file'
import { fetchQuickReplies, replaceQuickReplies } from '@/api/conversation'
import { fetchWallet, transfer as transferApi, sendPacket, fetchPacket, claimPacket } from '@/api/wallet'
import { searchMessages, clearConversationMessages, flashViewMessage, toMessageText, translateMessage } from '@/api/message'
import { transcribeAudio } from '@/api/ai'
import { beginQuotaCall, endQuotaCall } from '@/utils/aiQuota'
import { downloadFile, readAudioDuration, readImageSize, readVideoMetadata, isVideo, mediaUrlAsync, mediaForget } from '@/utils/media'
import { openFilePicker } from '@/utils/picker'
import { ocrImageText } from '@/utils/ocr'
import { guardImage } from '@/utils/nsfw'
import { riskCategoryOf, riskConfirmText } from '@/utils/riskFile'
// 视频压缩只在桌面端启用：调 Electron 主进程的原生 ffmpeg（GPU 硬件编码）压缩后上传；
// Web 端不压缩、直传原片（window.__IM_NATIVE__ 只在 Electron 里存在，据此区分）。
import { isElectron } from '@/utils/env'
import { formatFileSize, formatMsgTime, needTimeDivider } from '@/utils/format'
import { asId, sameId } from '@/utils/id'
import { externalMapUrl, MAP_PROVIDERS } from '@/utils/geo'
import { requestLocation } from '@/utils/location'

defineOptions({ name: 'ChatWindow' })

const props = defineProps({
  conversationId: { type: [String, Number], required: true }
})

/** 后端 im.message.max-text-length，超了会被拒；在输入框上就拦住比发出去再报错好 */
const MAX_TEXT_LENGTH = 5000

/** 前端选文件的总大小上限，对齐后端分片通道 im.file.upload.max-size（2GB）。
 *  ≤5MB 走直传（受 spring.servlet.multipart.max-file-size=100MB 约束，远未触及）；
 *  >5MB 自动走分片上传，边切边传，单个分片请求体才 ~5MB，不受那道 100MB multipart 限制。
 *  要传更大的文件，需同时调大后端 im.file.upload.max-size 与 max-chunks。 */
const MAX_UPLOAD_BYTES = 2 * 1024 * 1024 * 1024

/** 待发送附件托盘的容量：再多就该打包成压缩包，逐个排队上传太慢，缩略图也摆不下 */
const MAX_PENDING_FILES = 9

/** 消息类型与文件业务类型，与后端 MsgType / im-file 的约定对齐 */
const TYPE_IMAGE = 2
const TYPE_FILE = 3
const TYPE_VOICE = 4
const TYPE_CARD = 7

const router = useRouter()
const chat = useChatStore()
const conversations = useConversationStore()
const friends = useFriendStore()
const auth = useAuthStore()
const groupStore = useGroupStore()
const settings = useSettingsStore()
const report = useReportStore()

/** 是否为窄屏（移动端），用于控制工具栏显隐与输入框行数 */
function checkMobile() {
  if (typeof window === 'undefined') return false
  const w = window.innerWidth
  // 宽度 <= 768 一定是移动端
  if (w <= 768) return true
  // 宽度 <= 1024 且有触摸能力，也视为移动端（平板 / 大屏手机）
  if (w <= 1024 && ('ontouchstart' in window || navigator.maxTouchPoints > 0)) return true
  return false
}
const isMobile = ref(checkMobile())
if (typeof window !== 'undefined') {
  window.addEventListener('resize', () => {
    isMobile.value = checkMobile()
  })
}

const key = computed(() => asId(props.conversationId))

const messages = computed(() => chat.listOf(props.conversationId))
const hasMore = computed(() => chat.hasMoreOf(props.conversationId))
const loadingMore = computed(() => chat.isLoadingOf(props.conversationId))

/* ------------------------------ 会话信息 ------------------------------ */

/**
 * 列表里没有这个会话时的兜底详情。
 *
 * 直接刷新到 /chat/{id} 或者点开一个刚被隐藏的会话时会走到这里，
 * 此时 store 的列表还没加载完，头部不能空着。
 */
const detail = ref(null)

const conv = computed(() => conversations.find(props.conversationId) || detail.value)

const isGroup = computed(() => Number(conv.value?.type) === 2)
const peerUserId = computed(() => (Number(conv.value?.type) === 1 ? conv.value.targetId : null))

/** 群聊时 targetId 即为群 ID，供群设置抽屉与 @ 提及使用 */
const groupId = computed(() => (isGroup.value ? conv.value?.targetId : null))

/**
 * 当前用户在群聊中是否被禁言。
 * myMuted 为单人禁言，muteAll 为全员禁言（管理员以上不受影响，但此处仅做展示提示）。
 */
const isMuted = computed(() => {
  if (!isGroup.value) return false
  const g = groupStore.currentGroup
  return !!(g && (g.myMuted || g.muteAll))
})
const isMuteAll = computed(() => {
  if (!isGroup.value) return false
  return !!groupStore.currentGroup?.muteAll
})

/** 群内我的角色（进群时 fetchDetail 已回填 currentGroup.myRole） */
const myGroupRole = computed(() => Number(groupStore.currentGroup?.myRole) || 0)
/** 仅群主 / 管理员可将消息设为精华（与后端 requireGroupManager 同口径） */
const canMarkEssence = computed(() =>
  isGroup.value && (myGroupRole.value === ROLE_OWNER || myGroupRole.value === ROLE_ADMIN))

const title = computed(() => conv.value?.name || '会话')

const subtitle = computed(() => {
  const target = conv.value
  if (!target) {
    return ''
  }
  if (isGroup.value) {
    return target.memberCount ? `${target.memberCount} 人` : ''
  }
  // 群聊的 online 后端固定给 false，只有单聊这个字段才有意义
  return target.online ? '在线' : '离线'
})

function openProfile() {
  if (peerUserId.value) {
    router.push({ name: 'user-profile', params: { id: asId(peerUserId.value) } })
  }
}

/* ------------------------------ 名片 ------------------------------ */

/** 名片选择弹窗：从好友里选一个联系人，把他的名片发到当前会话 */
const cardPicker = reactive({ visible: false, keyword: '' })
const cardCandidates = computed(() => {
  const kw = (cardPicker.keyword || '').trim().toLowerCase()
  // 「我的名片」排第一位（微信也是把自己放在好友前面）：服务端名片校验只要求
  // 目标用户存在、不要求好友关系，所以发自己走的是同一条链路，零后端改动
  const self = { friendId: auth.userId, nickname: auth.nickname, avatar: auth.avatarRaw, isSelf: true }
  const list = !kw
    ? friends.friends
    : friends.friends.filter((f) => {
        const name = (f.remark || f.displayName || f.nickname || '').toLowerCase()
        return name.includes(kw) || String(f.friendId).includes(kw)
      })
  const selfMatched =
    !kw ||
    (self.nickname || '').toLowerCase().includes(kw) ||
    String(self.friendId || '').includes(kw)
  return self.friendId && selfMatched ? [self, ...list] : list
})

function openCardPicker() {
  cardPicker.keyword = ''
  cardPicker.visible = true
  // 好友列表未加载过时拉一次（本地快照为空时 friends 长度为 0）
  if (!friends.friends.length && !friends.loading) {
    friends.fetchFriends().catch(() => {})
  }
}

function friendDisplayName(f) {
  return f.remark || f.displayName || f.nickname || `用户${f.friendId}`
}

/**
 * 发送一张名片。服务端会按 cardUserId 重查并定格昵称/头像快照，所以本地只传 ID；
 * 乐观占位先把昵称/头像填上，免得气泡在回执回来前空一下（随后会被服务端权威快照覆盖）。
 */
async function sendCard(f) {
  if (!f || !f.friendId) {
    return
  }
  cardPicker.visible = false
  try {
    await chat.send(props.conversationId, {
      msgType: TYPE_CARD,
      extra: { cardUserId: f.friendId, cardNickname: friendDisplayName(f), cardAvatar: f.avatar }
    })
  } catch {
    /* 失败已由占位气泡标红并提重发，全局 toast 提示原因 */
  }
}

/** 点击气泡里的名片→打开那个用户的资料页 */
function onViewCard(userId) {
  if (userId) {
    router.push({ name: 'user-profile', params: { id: asId(userId) } })
  }
}

/* ------------------------------ 动态分享卡片 ------------------------------ */

const momentViewer = reactive({ visible: false, momentId: null })

/**
 * 点开气泡里的动态卡片。
 *
 * 不在本地拿 extra 的快照填屏：快照是发送者当时的可见范围算出来的，而这条动态可能已被删、
 * 已被作者收紧，所以只把 momentId 交给详情弹层，由它按查看者重算一次（报 2050 就原地空态）。
 */
function onViewMoment(momentId) {
  momentViewer.momentId = asId(momentId)
  momentViewer.visible = true
}

/* ------------------------------ 位置 ------------------------------ */

const TYPE_LOCATION = 8
const locationDialog = reactive({ visible: false, name: '', latitude: '', longitude: '', locating: false })

function openLocationPicker() {
  locationDialog.name = ''
  locationDialog.latitude = ''
  locationDialog.longitude = ''
  locationDialog.visible = true
}

/** 调浏览器定位 API 填回当前坐标（非安全上下文/拒授权时提示改手写） */
async function useMyLocation() {
  locationDialog.locating = true
  // 走统一的 requestLocation：它把「等你在弹窗里点允许」那段时间算在授权等待里而不是取坐标超时，
  // 否则会重现「第一次提示失败、其实已经定位成功、还要再点一次」那个假失败
  const got = await requestLocation({ highAccuracy: true, maxAgeMs: 0 })
  locationDialog.locating = false
  if (!got.ok) {
    ElMessage.warning(got.message)
    return
  }
  locationDialog.latitude = String(got.lat)
  locationDialog.longitude = String(got.lng)
}

async function sendLocation() {
  const lat = Number(locationDialog.latitude)
  const lng = Number(locationDialog.longitude)
  const name = (locationDialog.name || '').trim()
  if (!name) {
    ElMessage.warning('请填写地址 / 地点名称')
    return
  }
  if (!Number.isFinite(lat) || !Number.isFinite(lng) || lat < -90 || lat > 90 || lng < -180 || lng > 180) {
    ElMessage.warning('经纬度不合法（纬 -90~90，经 -180~180）')
    return
  }
  locationDialog.visible = false
  try {
    await chat.send(props.conversationId, {
      msgType: TYPE_LOCATION,
      content: name,
      extra: { locationName: name, latitude: lat, longitude: lng }
    })
  } catch {
    /* 失败已由占位气泡标红并提重发，全局 toast 提示原因 */
  }
}

/**
 * 点击气泡里的位置→选一家地图，在新标签页打开。
 * 坐标一律按 WGS-84 交给对方（转换由地图服务端做），理由与各家参数口径见 utils/geo.js。
 */
const mapPicker = reactive({ visible: false, latitude: null, longitude: null, name: '', remember: false })

/** 拼链接并开新页。三处调用共用，保证「记住」与「每次问」两条路开出来的是同一个 URL */
function openInMap(providerKey, latitude, longitude, name) {
  window.open(externalMapUrl(latitude, longitude, providerKey, name), '_blank', 'noopener')
}

function onOpenLocation({ latitude, longitude, name }) {
  // 已经钉了一家就不再问；要改回去走设置页「位置消息默认地图」或把它改成「每次询问」
  if (settings.mapProvider) {
    openInMap(settings.mapProvider, latitude, longitude, name)
    return
  }
  mapPicker.latitude = latitude
  mapPicker.longitude = longitude
  mapPicker.name = name || ''
  mapPicker.remember = false
  mapPicker.visible = true
}

function chooseMap(providerKey) {
  openInMap(providerKey, mapPicker.latitude, mapPicker.longitude, mapPicker.name)
  // 先开页再写设置：写在前面的话，万一 open 被拦用户就被钉在一个根本没打开的选择上
  if (mapPicker.remember) {
    settings.update({ mapProvider: providerKey })
  }
  mapPicker.visible = false
}

/* ------------------------------ 合并转发（多选） ------------------------------ */

const TYPE_MERGED = 9
/** 多选模式开关：开启后每条消息气泡左侧出现勾选框，底部浮现操作栏 */
const selectMode = ref(false)
/** 已选消息 ID 列表（asId 字符串），按消息时序累积 */
const selectedIds = ref([])
/** 合并记录查看器 */
const mergedViewer = reactive({ visible: false, title: '', messages: [] })
/** 合并转发目标会话选择器 */
const mergedPicker = reactive({ visible: false, keyword: '', selected: [] })

const selectedCount = computed(() => selectedIds.value.length)

/** 可选：有真实 messageId、未撤回、非系统消息。本地占位/失败态消息不能打包 */
function canSelect(m) {
  return !!m.messageId && !m.recalled && Number(m.msgType) !== 5
}

function isSelected(m) {
  return m.messageId ? selectedIds.value.includes(asId(m.messageId)) : false
}

function toggleSelect(m) {
  if (!canSelect(m)) {
    return
  }
  const id = asId(m.messageId)
  const idx = selectedIds.value.findIndex((sid) => sameId(sid, id))
  if (idx >= 0) {
    selectedIds.value.splice(idx, 1)
  } else {
    selectedIds.value.push(id)
  }
}

function enterSelectMode() {
  selectedIds.value = []
  selectMode.value = true
}

function exitSelectMode() {
  selectMode.value = false
  selectedIds.value = []
  mergedPicker.visible = false
  mergedPicker.selected = []
  mergedPicker.keyword = ''
}

/** 全选当前可选项：已全选则清空，否则全选 */
function toggleSelectAll() {
  const selectable = messages.value.filter(canSelect)
  const allChecked = selectable.length > 0 && selectable.every((m) => isSelected(m))
  selectedIds.value = allChecked ? [] : selectable.map((m) => asId(m.messageId))
}

/** 快照摘要：与气泡一致，附件类给类型占位 + 关键文字，不回表取原文 */
function mergedSummaryOf(m) {
  const ex = m.extra || {}
  if (m.recalled) return '[已撤回]'
  switch (Number(m.msgType)) {
    case 2: return ex.flash ? '[闪照]' : '[图片]'
    case 3: return `[文件] ${ex.fileName || ''}`.trim()
    case 4: return '[语音]'
    case 6: return '[通话]'
    case 7: return `[名片] ${ex.cardNickname || ''}`.trim()
    case 8: return `[位置] ${ex.locationName || ''}`.trim()
    case 9: return `[聊天记录] ${ex.mergedTitle || ''}`.trim()
    // 动态卡片本身不带正文全文，只有定格摘要；附言（content）在这里排不上用场，
    // 合并查看器那一栏要认的是「这是一张什么卡片」
    case 15: return `[动态] ${ex.momentAuthor || ''}`.trim()
    default: return m.content || ''
  }
}

/** 把选中消息按列表原有时序折算成快照数组 */
function buildMergedItems() {
  return messages.value
    .filter((m) => isSelected(m))
    .map((m) => ({
      nickname: m.self ? auth.nickname || '我' : m.fromNickname || '',
      msgType: Number(m.msgType),
      summary: mergedSummaryOf(m),
      time: m.sendTime
    }))
}

/** 合并转发按钮：至少选 2 条，打开目标会话选择器 */
function openMergedPicker() {
  if (selectedCount.value < 2) {
    ElMessage.warning('请至少选择 2 条消息再合并转发')
    return
  }
  mergedPicker.keyword = ''
  mergedPicker.selected = []
  mergedPicker.visible = true
}

const mergedTargets = computed(() => {
  const list = conversations.list || []
  const kw = (mergedPicker.keyword || '').trim().toLowerCase()
  if (!kw) return list
  return list.filter((conv) => (conv.name || '').toLowerCase().includes(kw))
})

function toggleMergedTarget(conv) {
  const id = asId(conv.conversationId)
  const idx = mergedPicker.selected.findIndex((sid) => sameId(sid, id))
  if (idx >= 0) {
    mergedPicker.selected.splice(idx, 1)
  } else {
    mergedPicker.selected.push(id)
  }
}

async function doMergedForward() {
  const items = buildMergedItems()
  if (items.length < 2) {
    ElMessage.warning('请至少选择 2 条消息')
    return
  }
  if (!mergedPicker.selected.length) {
    ElMessage.warning('请选择目标会话')
    return
  }
  const title = `聊天记录（${items.length} 条）`
  let ok = 0
  let fail = 0
  for (const cid of mergedPicker.selected) {
    try {
      await chat.send(cid, {
        msgType: TYPE_MERGED,
        content: title,
        extra: { mergedTitle: title, mergedMessages: items }
      })
      ok++
    } catch {
      fail++
    }
  }
  if (fail === 0) {
    ElMessage.success(`已合并转发到 ${ok} 个会话`)
  } else if (ok === 0) {
    ElMessage.error('合并转发失败')
  } else {
    ElMessage.warning(`已转发到 ${ok} 个会话，${fail} 个失败`)
  }
  exitSelectMode()
}

/** 点击气泡里的聊天记录卡片→展开查看器 */
function onViewMerged({ title, messages: items }) {
  mergedViewer.title = title || '聊天记录'
  mergedViewer.messages = Array.isArray(items) ? items : []
  mergedViewer.visible = true
}

/* ---------------------------- 转账 / 红包 ---------------------------- */
// 上下界与余额都来自 GET /wallet：前端不做第二套数字，否则会出现「能提交、被拒收」。
// 只在真要发钱时拉一次（点开对话框），会话打开时不顺手拉：绝大多数聊天不涉及资金。
// 转账与红包的消息都不走 chat.send：12/13 型只能由服务端在钱真正动过之后产生，所以入口直接调钱包接口。
const walletState = reactive({
  loaded: false,
  transferEnabled: true,
  balance: 0,
  transferMin: 1,
  transferMax: 10000,
  packetMax: 10000,
  packetMaxCount: 20,
  packetExpireHours: 24
})

async function ensureWalletConfig(force = false) {
  if (walletState.loaded && !force) {
    return
  }
  try {
    const vo = await fetchWallet()
    if (vo) {
      walletState.loaded = true
      // 钱包总开关与转账开关串在一起：任一处关掉，前端就不露这两个入口
      walletState.transferEnabled = vo.enabled !== false && vo.transferEnabled !== false
      walletState.balance = Number(vo.balance || 0)
      walletState.transferMin = Number(vo.transferMin ?? 1)
      walletState.transferMax = Number(vo.transferMax ?? 10000)
      walletState.packetMax = Number(vo.packetMax ?? 10000)
      walletState.packetMaxCount = Number(vo.packetMaxCount ?? 20)
      walletState.packetExpireHours = Number(vo.packetExpireHours ?? 24)
    }
  } catch {
    /* 拉不到就用默认值，真正的额度校验在服务端 */
  }
}

const transferDialog = reactive({ visible: false, peerName: '', amount: '', memo: '', submitting: false })
const packetDialog = reactive({ visible: false, amount: '', count: 1, greeting: '', submitting: false })
const packetView = reactive({ visible: false, loading: false, claiming: false, packetId: '', senderName: '', isSelf: false, data: null })

/** 积分是整数：写了 10.9 就按 10 算，而不是静默四舍五入到 11——多给的那 1 分是用户的钱 */
function parsePoints(raw) {
  const n = Number(raw)
  return Number.isFinite(n) ? Math.floor(n) : 0
}

async function openTransferDialog() {
  await ensureWalletConfig()
  if (!walletState.transferEnabled) {
    ElMessage.warning('转账与红包暂未开放')
    return
  }
  transferDialog.peerName = title.value
  transferDialog.amount = ''
  transferDialog.memo = ''
  transferDialog.visible = true
}

async function openPacketDialog() {
  await ensureWalletConfig()
  if (!walletState.transferEnabled) {
    ElMessage.warning('转账与红包暂未开放')
    return
  }
  packetDialog.amount = ''
  packetDialog.count = 1
  packetDialog.greeting = ''
  packetDialog.visible = true
}

async function submitTransfer() {
  const amount = parsePoints(transferDialog.amount)
  if (amount < walletState.transferMin || amount > walletState.transferMax) {
    ElMessage.warning(`单次转账 ${walletState.transferMin} ~ ${walletState.transferMax} 积分`)
    return
  }
  transferDialog.submitting = true
  try {
    const res = await transferApi({
      conversationId: props.conversationId,
      amount,
      memo: (transferDialog.memo || '').trim() || undefined
    })
    walletState.balance = Number(res.balance || 0)
    // 这条 12 型消息只能由服务端在扣款成功后产生，本次响应是它唯一的来源：
    // 不就地追加，而是等 WebSocket 回放的话，关了「多端共享」那一端会完全看不见
    if (res.message) {
      chat.appendMessage(props.conversationId, res.message, true)
    }
    transferDialog.visible = false
    ElMessage.success(`已转出 ${amount} 积分`)
  } catch {
    /* 余额不足 / 非好友等由服务端给准确文案，全局已 toast */
  } finally {
    transferDialog.submitting = false
  }
}

async function submitPacket() {
  const amount = parsePoints(packetDialog.amount)
  if (amount < walletState.transferMin || amount > walletState.packetMax) {
    ElMessage.warning(`单个红包 ${walletState.transferMin} ~ ${walletState.packetMax} 积分`)
    return
  }
  const count = parsePoints(packetDialog.count) || 1
  if (isGroup.value && amount < count) {
    ElMessage.warning('总额不够分光：每份至少 1 积分')
    return
  }
  packetDialog.submitting = true
  try {
    const res = await sendPacket({
      conversationId: props.conversationId,
      amount,
      count: isGroup.value ? count : undefined,
      greeting: (packetDialog.greeting || '').trim() || undefined
    })
    walletState.balance = Number(res.balance || 0)
    if (res.message) {
      chat.appendMessage(props.conversationId, res.message, true)
    }
    packetDialog.visible = false
    ElMessage.success('红包已发出')
  } catch {
    /* 同上：额度越界、余额不足都交给服务端说清楚 */
  } finally {
    packetDialog.submitting = false
  }
}

/** 点开红包气泡：先取一次领取态，再根据 status 决定能不能拆 */
async function onOpenPacket(payload) {
  const packetId = payload && payload.packetId
  if (!packetId) {
    return
  }
  packetView.packetId = packetId
  packetView.senderName = (payload.message && payload.message.fromNickname) || '好友'
  packetView.isSelf = !!(payload.message && payload.message.self)
  packetView.data = null
  packetView.visible = true
  await refreshPacket()
}

async function refreshPacket() {
  packetView.loading = true
  try {
    packetView.data = await fetchPacket(packetView.packetId)
  } catch {
    // 红包不存在（已被清理或从未存在）：留一个空弹窗比报错更让人迷惑
    packetView.visible = false
  } finally {
    packetView.loading = false
  }
}

async function claimCurrentPacket() {
  packetView.claiming = true
  try {
    const res = await claimPacket(packetView.packetId)
    walletState.balance = Number(res.balance || 0)
    ElMessage.success(`抢到 ${res.amount} 积分`)
    await refreshPacket()
  } catch {
    /* 已领过 / 被领完 / 已过期，服务端给结论，详情维持原样 */
  } finally {
    packetView.claiming = false
  }
}

function packetStateText(status) {
  if (status === 'claimed') return '你已领过这个红包'
  if (status === 'empty') return '已被领完'
  if (status === 'expired') return '已过期，未领的积分已退回发送人'
  return packetView.isSelf ? '你发的红包 · 等待领取' : '手气如何，拆开看看'
}

/* ------------------------------ 投票 ------------------------------ */

const TYPE_VOTE = 10
const MAX_VOTE_OPTIONS = 20
const voteDialog = reactive({
  visible: false,
  title: '',
  options: ['', ''],
  multiple: false,
  anonymous: false,
  submitting: false
})

function openVoteDialog() {
  voteDialog.title = ''
  voteDialog.options = ['', '']
  voteDialog.multiple = false
  voteDialog.anonymous = false
  voteDialog.visible = true
}

function addVoteOption() {
  if (voteDialog.options.length < MAX_VOTE_OPTIONS) {
    voteDialog.options.push('')
  }
}

function removeVoteOption(index) {
  if (voteDialog.options.length > 2) {
    voteDialog.options.splice(index, 1)
  }
}

async function sendVote() {
  const title = (voteDialog.title || '').trim()
  if (!title) {
    ElMessage.warning('请填写投票主题')
    return
  }
  const options = voteDialog.options.map((o) => (o || '').trim()).filter(Boolean)
  if (options.length < 2) {
    ElMessage.warning('至少需要 2 个非空选项')
    return
  }
  voteDialog.submitting = true
  try {
    await chat.send(props.conversationId, {
      msgType: TYPE_VOTE,
      content: title,
      extra: { voteTitle: title, voteOptions: options, voteMultiple: voteDialog.multiple, voteAnonymous: voteDialog.anonymous }
    })
    voteDialog.visible = false
  } catch {
    /* 失败已由占位气泡标红并提重发 */
  } finally {
    voteDialog.submitting = false
  }
}

/** 气泡里选中选项→提交投票（整体替换旧票） */
async function onVote({ message, options }) {
  try {
    await chat.vote(props.conversationId, message.messageId, options, false)
  } catch {
    /* 服务端拒绝（越界/已截止等）已由全局 toast 提示 */
  }
}

/** 发起人截止投票 */
async function onCloseVote(message) {
  try {
    await ElMessageBox.confirm('截止后所有人不能再投票，确定吗？', '截止投票', {
      confirmButtonText: '截止',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await chat.vote(props.conversationId, message.messageId, [], true)
  } catch {
    /* 同上 */
  }
}

/* ------------------------------ 接龙 ------------------------------ */

const TYPE_CHAIN = 14
const chainDialog = reactive({
  visible: false,
  title: '',
  firstEntry: '',
  submitting: false
})

function openChainDialog() {
  chainDialog.title = ''
  chainDialog.firstEntry = ''
  chainDialog.visible = true
}

async function sendChain() {
  const title = (chainDialog.title || '').trim()
  if (!title) {
    ElMessage.warning('请填写接龙主题')
    return
  }
  chainDialog.submitting = true
  try {
    const vo = await chat.send(props.conversationId, {
      msgType: TYPE_CHAIN,
      content: title,
      extra: { chainTitle: title }
    })
    chainDialog.visible = false
    // 发起人填了第一条就紧接着以自己的身份 append：序号与昵称快照一律由服务端权威生成，本端不自拼
    const first = (chainDialog.firstEntry || '').trim()
    if (first && vo && vo.messageId) {
      await chat.chain(props.conversationId, vo.messageId, first, false)
    }
  } catch {
    /* 发送失败已由占位气泡标红并提重发；append 失败已由全局 toast 提示 */
  } finally {
    chainDialog.submitting = false
  }
}

/** 气泡里「参与接龙」：用 ElMessageBox.prompt 拿正文，交回 store 走 HTTP（序号/时刻由服务端定） */
async function onChain(message) {
  let value = ''
  try {
    const r = await ElMessageBox.prompt('填写你这一条接龙内容（留空则显示你的昵称）', '参与接龙', {
      confirmButtonText: '接龙',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：张三 +1',
      inputValue: '',
      inputValidator: (v) => (v && v.length > 200 ? '不能超过 200 字' : true)
    })
    value = (r.value || '').trim()
  } catch {
    return // 取消
  }
  try {
    await chat.chain(props.conversationId, message.messageId, value, false)
  } catch {
    /* 服务端拒绝（已截止 / 抢锁失败等）已由全局 toast 提示 */
  }
}

/** 发起人截止接龙 */
async function onCloseChain(message) {
  try {
    await ElMessageBox.confirm('截止后不能再加入条目，确定吗？', '截止接龙', {
      confirmButtonText: '截止',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await chat.chain(props.conversationId, message.messageId, '', true)
  } catch {
    /* 同上 */
  }
}

/* -------------------------------- 音视频通话 -------------------------------- */

const callStore = useCallStore()
const groupcall = useGroupcallStore()
// 单聊（peerUserId 非空）且服务端开启通话时才展示入口
const canCall = computed(() => !!peerUserId.value && callStore.enabled)
// 本机已在通话中（1:1 或群通话任一非 idle）时禁用，避免拨第二路。
// 服务端那三套忙线键（im:call:user: / im:link:user: / im:gcall:user:）互不相认，
// 跨类型不并发只能靠前端把入口关严实（另一个兜底在 ws/dispatch.js 的拒绝分支）
const callBusy = computed(() => callStore.status !== 'idle' || groupcall.busy)

async function startCall(type) {
  if (!peerUserId.value) {
    return
  }
  await callStore.ensureConfig()
  if (!callStore.enabled) {
    ElMessage.warning('通话功能已关闭')
    return
  }
  callStore.dial(peerUserId.value, type, { conversationId: props.conversationId })
}

/* ---------------------------- 群通话（多人 mesh） ---------------------------- */

// 入口显隐：群聊 + 服务端开了通话 + 开了群通话。后两个字段由 onMounted 里那次
// callStore.ensureConfig() 顺带下发（同一个 /api/call/config，不为群通话单开端点）
const canGroupCall = computed(() => isGroup.value && callStore.enabled && callStore.groupEnabled)
const groupCallPickerVisible = ref(false)
const groupCallMediaType = ref('audio')

/** 提示条数据：本机空闲、且查到的那路通话确实属于当前群时才出现 */
const groupCallBanner = computed(() => {
  const room = groupcall.roomActive
  if (!room || !isGroup.value || !sameId(room.groupId, groupId.value)) {
    return null
  }
  return { mediaLabel: room.mediaType === 'video' ? '视频通话' : '语音通话', count: room.count }
})

function openGroupCall(type) {
  groupCallMediaType.value = type
  groupCallPickerVisible.value = true
}

/** 选择器确认后建房：store 内部会采集一次本地流并邀首批成员（弹窗自己在 emit 后关闭） */
async function startGroupCall(userIds) {
  await groupcall.start(groupId.value, groupCallMediaType.value, userIds, {
    conversationId: props.conversationId
  })
}

function joinGroupCall() {
  const room = groupcall.roomActive
  if (!room) {
    return
  }
  groupcall.joinActive(room.callId, room.groupId, room.mediaType)
}

/* -------------------------------- 滚动 -------------------------------- */

const scrollRef = ref(null)
const contentRef = ref(null)
const showJump = ref(false)
const loading = ref(false)

/**
 * 是否贴着底部。
 *
 * 新消息到达时只有贴底才自动滚：用户正往上翻历史时被拽回底部，
 * 会直接丢掉他正在看的位置，这是聊天界面最招骂的行为之一。
 */
let nearBottom = true

function isNearBottom() {
  const el = scrollRef.value
  if (!el) {
    return true
  }
  return el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

/** 平滑滚动动画期间的豁免窗口：不让锚底观察器用瞬时滚动打断动画 */
let animatingUntil = 0
/**
 * 本次钉底的豁免窗口：窗口内的 scroll 事件不重算 nearBottom。
 *
 * 没有这个窗口时，自己发起的钉底会被自己的中间位置拆台：平滑滚动途中的 scroll
 * 事件位置一定不贴底，onScroll 一重算就把 nearBottom 判成 false，后面的补钉与观察器
 * 全部失效——表现就是「向上滚了一点，最后一条仍然被输入框挡住半截」。
 */
let pinOverrideUntil = 0
/** 前插历史消息期间的豁免窗口：补偿 scrollTop 后不应被钉回底部 */
let pinSuspendUntil = 0
let contentObserver = null

function applyScrollToBottom(behavior = 'auto') {
  const el = scrollRef.value
  if (el) {
    el.scrollTo({ top: el.scrollHeight, behavior })
  }
}

function scrollToBottom(smooth = false) {
  nextTick(() => {
    const el = scrollRef.value
    if (!el) {
      return
    }
    nearBottom = true
    showJump.value = false
    pinOverrideUntil = Date.now() + (smooth ? 700 : 300)
    if (smooth) {
      animatingUntil = Date.now() + 400
      // 动画的目标是发起那一刻的 scrollHeight；途中图片加载完、输入区塌陷都会让真正的
      // 底部继续往下移，所以动画结束后按最新高度再钉一次
      setTimeout(() => {
        if (nearBottom) {
          applyScrollToBottom('auto')
        }
      }, 430)
    } else {
      // nextTick 时拿到的 scrollHeight 还是「半成品高度」：气泡与图片在其后才完成布局，
      // 双 rAF 后按最新高度再补一次。自己发的消息走这一档而不是平滑滚动：
      // 用户刚按下发送，一定要完整看到它，不能等 400ms 动画，也不能差一截
      requestAnimationFrame(() => requestAnimationFrame(() => {
        if (nearBottom) {
          applyScrollToBottom('auto')
        }
      }))
    }
  })
}

function jumpToBottom() {
  scrollToBottom(true)
}

/** 用户自己的滚动动作：立刻取消钉底豁免，不让自动滚动跟他抢位置 */
function onUserScrollIntent() {
  pinOverrideUntil = 0
}

function onScroll() {
  // 豁免窗口内不重算：那些位置是自己滚出来的，不代表用户意图；窗口最多几百毫秒，
  // 期间用户真动了滚轮 / 拖了滚动条会走 onUserScrollIntent 把窗口清掉
  nearBottom = Date.now() < pinOverrideUntil ? true : isNearBottom()
  if (nearBottom) {
    showJump.value = false
  }
  const el = scrollRef.value
  // 触顶自动加载上一页。store 里的 loadingHistory 会挡掉并发，
  // 所以这里不必再做节流，惯性滚动连续触发也只会真正发一次请求；
  // 关闭「自动加载历史」后，触顶不再拉取，用户仍可用顶部按钮手动加载
  if (settings.autoLoadHistory && el && el.scrollTop < 40 && hasMore.value && !loadingMore.value) {
    loadMore()
  }
}

/**
 * 加载更早的一页，并保持视觉位置不动。
 *
 * 前插内容会把 scrollTop 的语义整体下移，不补偿的话用户眼前的消息会突然跳走。
 * 补偿量就是「新增内容的高度」= 新的 scrollHeight - 旧的 scrollHeight。
 */
async function loadMore() {
  const el = scrollRef.value
  if (!el) {
    return
  }
  const prevHeight = el.scrollHeight
  const prevTop = el.scrollTop
  // 前插会让内容层高跳一截，观察器不能把它当成「用户贴底时来了新消息」钉回底部
  pinSuspendUntil = Date.now() + 600
  await chat.loadHistory(props.conversationId, false)
  await nextTick()
  el.scrollTop = prevTop + (el.scrollHeight - prevHeight)
  // 位置是人为设回去的，别让下一次 onScroll 误判成「用户滚到了顶部」而再拉一页
  nearBottom = isNearBottom()
}

/** 时间分隔线：与上一条间隔够久才显示，否则每条消息上都挂一个时间戳；关闭「时间戳显示」后一律不显示 */
function showDivider(index) {
  if (!settings.showTimestamp) {
    return false
  }
  return needTimeDivider(index > 0 ? messages.value[index - 1] : null, messages.value[index])
}

/** 消息条数变化时决定是否跟随滚动 */
watch(
  () => messages.value.length,
  (length, previous) => {
    if (length <= (previous || 0)) {
      return
    }
    const last = messages.value[length - 1]
    // 自己发的消息无条件、瞬时滚到底：用户刚按下发送，一定要完整看到它出去了
    if (last && last.self) {
      scrollToBottom()
      return
    }
    if (nearBottom) {
      scrollToBottom(true)
    } else {
      showJump.value = true
    }
  }
)

/* ------------------------------ 数据加载 ------------------------------ */

async function loadInitial() {
  loading.value = true
  try {
    // 头部信息与历史消息互不依赖，并发拉
    const [, detailVo] = await Promise.all([
      chat.loadHistory(props.conversationId, true),
      conversations.ensureLoaded(props.conversationId)
    ])
    if (detailVo && !conversations.find(props.conversationId)) {
      detail.value = detailVo
    }
  } finally {
    loading.value = false
  }
  scrollToBottom()
  markAllRead()
  // 从「我的收藏」等面板跨会话跳过来时，先滚到底部，再改滚到那条消息上
  await consumeLocateTarget()
  // 群聊时拉取群详情（禁言状态与角色）与群成员列表。
  // 成员列表是 @ 提及选择器的数据源：不加载的话进群聊打 @ 只会弹出「@所有人」，
  // 单个成员一个都列不出来（此前只有打开「群设置」抽屉才会加载成员，@ 选人因此形同虚设）。
  if (isGroup.value && groupId.value) {
    groupStore.fetchDetail(groupId.value)
    groupStore.fetchMembers(groupId.value)
    // 顺手查一次本群是否有进行中的群通话（提示条的数据源）：一次 HTTP，失败就当没有，不弹错
    groupcall.refreshActive(groupId.value)
  }
}

async function reload() {
  await loadInitial()
  ElMessage.success('已刷新')
}

/**
 * 清空聊天记录：仅对自己生效，对方不受影响。
 *
 * 服务端清空后必须同时清掉本地 store 与 localStorage 缓存，
 * 否则 loadHistory(reset=true) 合并 readCache 时会把刚清掉的消息复活。
 */
async function confirmClearRecords() {
  try {
    await ElMessageBox.confirm(
      '将清除你在本会话的全部聊天记录（仅对你生效，对方不受影响），且无法恢复。',
      '清空聊天记录',
      {
        confirmButtonText: '清空',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
        type: 'warning'
      }
    )
  } catch {
    return
  }
  await clearConversationMessages(props.conversationId)
  chat.clearConversation(props.conversationId)
  ElMessage.success('聊天记录已清空')
}

/* -------------------------------- 已读 -------------------------------- */

/**
 * 把当前会话标记为已读，并给对方发已读回执。
 *
 * 位点取列表里最后一条有 seq 的消息：本地发送中的占位没有 seq，
 * 拿它当位点会把 ack 位置推到一个服务端不存在的值上。
 */
function markAllRead() {
  const list = messages.value
  let maxSeq = null
  for (let i = list.length - 1; i >= 0; i--) {
    const seq = Number(list[i].seq)
    if (Number.isFinite(seq) && seq > 0) {
      maxSeq = seq
      break
    }
  }
  if (maxSeq === null) {
    return
  }
  chat.reportRead(props.conversationId, maxSeq).catch(() => {})
  conversations.markRead(props.conversationId, maxSeq)
}

/**
 * 标签页从后台切回来时补一次已读。
 *
 * WS 分发只在页面可见时才自动标已读（不可见时不该替用户「已读」），
 * 所以回到前台后要由这里补上，否则未读红点会一直挂着。
 */
function onVisibilityChange() {
  if (document.visibilityState === 'visible') {
    markAllRead()
  }
}

/* -------------------------------- 发送 -------------------------------- */

const inputRef = ref(null)
const sending = ref(false)
const emojiVisible = ref(false)

/** 输入框占位提示跟随发送快捷键设置变化，让用户一眼知道当前怎么发送 */
const inputPlaceholder = computed(() => {
  if (isMuted.value) {
    return '你已被禁言'
  }
  return settings.sendKey === 'ctrlEnter'
    ? '输入消息，Ctrl + Enter 发送，Enter 换行'
    : '输入消息，Enter 发送，Shift + Enter 换行'
})

/**
 * 草稿按会话暂存。
 *
 * ChatHome 用 :key 让切换会话时本组件重新挂载，挂载即丢失输入内容。
 * 放到模块级的 Map 里，切回来还能看到刚才打到一半的话。
 * 刻意不放 localStorage：草稿是即时状态，重启浏览器后还留着一堆半句话反而奇怪。
 */
const drafts = new Map()
const draft = ref(drafts.get(key.value) || '')

watch(draft, (value) => {
  if (value) {
    drafts.set(key.value, value)
  } else {
    drafts.delete(key.value)
  }
})

/* ------------------------------ 语音输入（按住说话） ------------------------------ */

/**
 * 输入区在「键盘」与「语音」之间切换，与微信同一套手势：语音模式下输入框换成按住说话条。
 * 不需要跟会话切换做复位——ChatHome 用 :key 让本组件重新挂载，跟 draft 一个道理。
 */
const voiceMode = ref(false)
/** 录音态与已录秒数：只给遮罩层读数用，不接也不影响发送 */
const talkState = ref('idle')
const talkSeconds = ref(0)

/**
 * 能不能发语音：录音产物要当文件上传（file:upload），被禁言时也不该给一个发送入口。
 * 与图片/文件按钮同源，不给点了必然失败的入口。
 */
const canVoice = computed(() => canUpload.value && !isMuted.value)
const talkActive = computed(() => voiceMode.value && canVoice.value)

function toggleVoiceMode() {
  if (!canVoice.value) {
    ElMessage.info(isMuted.value ? '你已被禁言，发不了语音' : '当前账号没有上传文件的权限')
    return
  }
  voiceMode.value = !voiceMode.value
}

function onTalkState(name, seconds) {
  // 滑入功能区给一次短震动（微信也有）：只在分区变化时振，每秒计时刷新与回 idle 不振；
  // iOS Safari 没有 navigator.vibrate，可选链直接跳过
  if (name !== talkState.value && (name === 'cancel' || name === 'toText')) {
    navigator.vibrate?.(35)
  }
  talkState.value = name
  talkSeconds.value = seconds || 0
}

/** 气泡下方的小字提示：录音态引导滑动，进入分区后确认动作 */
const talkZoneTip = computed(() => {
  if (talkState.value === 'cancel') {
    return '松开手指，取消发送'
  }
  if (talkState.value === 'toText') {
    return '松开手指，转成文字发送'
  }
  return '手指不离开屏幕 · 左滑取消 · 右滑转文字'
})

/** 最底面板的大字：与微信一致，随手指所在分区切换 */
const talkSheetText = computed(() => {
  if (talkState.value === 'cancel') {
    return '松开 取消'
  }
  if (talkState.value === 'toText') {
    return '松开 转文字'
  }
  return '松开 发送'
})

/** 波形条的固定高度配比（伪随机排布）：CSS 动画摆动即可，不值得接真实音量 */
const TALK_WAVE = [0.3, 0.62, 0.44, 0.88, 0.52, 1, 0.68, 0.38, 0.84, 0.5, 0.94, 0.58, 0.34, 0.72]

/**
 * 录好的 WAV 直接交给现成的附件发送链路：包成 File 后 kindOf 按 audio/ 命中 'voice'，
 * 消息类型、bizType=chat_voice、时长读取、占位气泡与失败重发全部无需改动。
 */
function onTalkResult({ blob, action }) {
  // 右滑「转文字」：直接把这段音频转写并发成文本消息（微信式），不走上传链路
  if (action === 'text') {
    transcribeVoiceToTextAndSend(blob)
    return
  }
  const now = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  const stamp = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}-${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`
  uploadAndSend(new File([blob], `语音_${stamp}.wav`, { type: 'audio/wav' }))
}

/**
 * 录音右滑「转文字」：把刚录的 WAV 直接调 ASR 转写，成功即作为文本消息发出。
 * 用独立的 `transcribing` 忙锁占住按钮（busy），转写期间不让连按；与附件后台上传解耦。
 * 识别为空 → 提示「没有识别到文字」；服务未配置/失败 → 弹后端原因（与微信一致，不静默吞）。
 */
async function transcribeVoiceToTextAndSend(blob) {
  if (transcribing.value) {
    return
  }
  transcribing.value = true
  let billed = false
  try {
    beginQuotaCall()
    billed = true
    const text = ((await transcribeAudio(blob)) || '').trim()
    endQuotaCall()
    billed = false
    if (!text) {
      ElMessage.warning('没有识别到文字，请确认是否说清楚了')
      return
    }
    await chat.send(props.conversationId, { msgType: 1, content: text })
  } catch (error) {
    // 转写本身失败（服务未配置/网络/额度尽）时补扣一次，不让在跑计数漏下去
    if (billed) {
      endQuotaCall()
    }
    // 转写失败（服务未配置/网络）弹后端原因；文本发送失败（敏感词等）走业务错误文案
    if (isBusinessError(error)) {
      ElMessage.error(sendErrorText(error))
    } else {
      ElMessage.error(error?.message || '转文字失败，请稍后重试')
    }
  } finally {
    transcribing.value = false
  }
}

/* ------------------------------ 常用语（快捷回复） ------------------------------ */
// 清单只在打开面板时拉一次，编辑全在本地副本 quickEditList 上做，点「保存」才发一次 PUT：
// 服务端只提供了整表替换一个写接口，逐条增删反而要多打很多轮请求。
// 关掉面板不退出编辑态：没保存的那几条不该静默丢在键盘底下，下次进来还能接着改。
const quickVisible = ref(false)
const quickEditing = ref(false)
const quickList = ref([])
const quickEditList = ref([])
const quickNew = ref('')
const quickLoading = ref(false)
const quickSaving = ref(false)
// 与服务端 QuickReplyService 里的常量一致：本地先拦一次是为了立即给反馈，不是拿它当权威
const MAX_QUICK_ITEMS = 20
const MAX_QUICK_LENGTH = 200

async function onQuickShow() {
  quickLoading.value = true
  try {
    quickList.value = (await fetchQuickReplies()) || []
  } catch {
    quickList.value = []
  } finally {
    quickLoading.value = false
  }
}

/** 点某一条右侧铅笔：追加到输入框末尾，不自动发送——发不发、要不要再补一句，留给用户 */
function useQuickReply(text) {
  if (quickEditing.value) {
    return
  }
  const current = draft.value || ''
  // 已有文本且末尾没空白时补一个空格：不然两句会粘成「好的收到」这种读起来很怪的短句
  draft.value = current && !/\s$/.test(current) ? `${current} ${text}` : `${current}${text}`
  quickVisible.value = false
  nextTick(() => inputRef.value?.focus?.())
}

/**
 * 点常用语正文 = 直接发送（本轮需求）。失败口径与 sendText 一致：
 * 网络类失败由占位气泡红叹号 + 离线队列兜住，业务类拒绝（敏感词/限流）弹原因。
 */
async function sendQuickReply(text) {
  if (quickEditing.value || sending.value) {
    return
  }
  quickVisible.value = false
  sending.value = true
  try {
    await chat.send(props.conversationId, { msgType: 1, content: text })
  } catch (error) {
    if (isBusinessError(error)) {
      ElMessage.error(sendErrorText(error))
    }
  } finally {
    sending.value = false
  }
}

function startQuickEdit() {
  quickEditing.value = true
  quickEditList.value = [...quickList.value]
  quickNew.value = ''
}

function cancelQuickEdit() {
  quickEditing.value = false
  quickEditList.value = []
  quickNew.value = ''
}

function addQuickItem() {
  const text = quickNew.value.trim()
  if (!text) {
    return
  }
  if (text.length > MAX_QUICK_LENGTH) {
    ElMessage.warning(`单条常用语最多 ${MAX_QUICK_LENGTH} 字`)
    return
  }
  if (quickEditList.value.includes(text)) {
    ElMessage.info('这条已经在清单里了')
    quickNew.value = ''
    return
  }
  if (quickEditList.value.length >= MAX_QUICK_ITEMS) {
    ElMessage.warning(`常用语最多 ${MAX_QUICK_ITEMS} 条，先删几条再加`)
    return
  }
  quickEditList.value = [...quickEditList.value, text]
  quickNew.value = ''
}

/** 把打到一半的话术直接存下来：这是最高频的「加常用语」场景，比让用户去面板里重打一遍顺手 */
function saveDraftAsQuick() {
  const text = (draft.value || '').trim()
  if (!text) {
    return
  }
  if (!quickEditing.value) {
    startQuickEdit()
  }
  quickNew.value = text
  addQuickItem()
}

function removeQuickItem(idx) {
  quickEditList.value = quickEditList.value.filter((_, i) => i !== idx)
}

async function saveQuickList() {
  quickSaving.value = true
  try {
    // 用服务端回传的清洗结果覆盖本地：去重与去空白都由它做，两边看到的就是同一份
    const saved = await replaceQuickReplies(quickEditList.value)
    quickList.value = saved || []
    cancelQuickEdit()
    ElMessage.success('常用语已保存')
  } catch {
    // 超限/超长由服务端给准确文案，面板维持编辑态，好让用户改完再试一次
  } finally {
    quickSaving.value = false
  }
}

/* --------------------------- 待发送附件托盘 --------------------------- */

/**
 * 选 / 拖 / 粘 三个入口都先把文件放进这里，点「发送」才真正上传发送。
 *
 * 刻意不做成「选中即发」：一次挑七八张时中途发现选错了要能撤，手滑选中也不该把
 * 图直接发出去。校验（体积 / 空文件 / 风险格式）放在入托盘这一刻，
 * 发送时不再弹任何确认框，一批文件不会被弹窗打断。
 *
 * 与草稿同一套「按会话暂存」机制（ChatHome 用 :key 让切会话时本组件重挂载），
 * 切到别的会话再回来，挑了一半的附件还在。
 */
const trays = new Map()
let traySeq = 0
const tray = ref(trays.get(key.value) || [])

/** 把当前会话的托盘写回模块级 Map（数组每次重新赋值，不需要 deep watch） */
function syncTray() {
  if (tray.value.length) {
    trays.set(key.value, tray.value)
  } else {
    trays.delete(key.value)
  }
}

/** 缩略图的 objectURL 是唯一要手动放的东西：不 revoke 会一直占着那份文件字节 */
function releaseTrayUrls(items) {
  items.forEach((one) => one.url && URL.revokeObjectURL(one.url))
}

/**
 * 一个待发文件放进托盘（图标选、拖进来、粘贴进来都走这里）。
 *
 * 校验只写一份：三入口如果各判各的，就会出现「同一个文件点着进能过、拖着进绕过风险确认」。
 */
async function stageFile(file) {
  if (!file) {
    return
  }
  if (!canUpload.value) {
    ElMessage.warning('当前账号没有上传文件的权限')
    return
  }
  if (isMuted.value) {
    ElMessage.warning('本会话已禁言，无法发送文件')
    return
  }
  // 文件夹与 0 字节文件后端一律拒（无扩展名 / FILE_EMPTY），挑出来比让红条弹一排友好
  if (!file.size) {
    ElMessage.warning('文件夹或空文件无法发送')
    return
  }
  if (file.size > MAX_UPLOAD_BYTES) {
    ElMessage.error(`文件不能超过 ${formatFileSize(MAX_UPLOAD_BYTES)}，当前 ${formatFileSize(file.size)}`)
    return
  }
  if (tray.value.length >= MAX_PENDING_FILES) {
    ElMessage.warning(`待发送附件最多 ${MAX_PENDING_FILES} 个，请先发送或移除一些`)
    return
  }
  // 高风险格式（安装包 / 证书私钥 / 凭据库）：后端已放行，但得让人知情后才继续（需求 2）。
  // 取消则静默返回：不进托盘，也不会像以前那样在发送一批文件时反复弹确认
  const risk = riskCategoryOf(file.name)
  if (risk) {
    try {
      await ElMessageBox.confirm(riskConfirmText(file.name), '高风险文件提醒', {
        confirmButtonText: '仍要添加',
        cancelButtonText: '取消',
        type: 'warning'
      })
    } catch {
      return
    }
  }
  const kind = kindOf(file)
  const item = {
    id: ++traySeq,
    file,
    kind,
    name: file.name || '未命名文件',
    size: file.size,
    // 图片才做缩略图；视频/语音/文件用类型图标 + 名字，不必为预览多解一遍元数据
    url: kind === 'image' ? URL.createObjectURL(file) : ''
  }
  tray.value = [...tray.value, item]
  syncTray()
}

/** 多文件入口（拖拽 / 粘贴）共用的批量入托盘：数量裁剪与提示口径只写一份 */
async function stageFiles(files) {
  const room = MAX_PENDING_FILES - tray.value.length
  if (!files.length || room <= 0) {
    if (files.length) {
      ElMessage.warning(`待发送附件最多 ${MAX_PENDING_FILES} 个，请先发送或移除一些`)
    }
    return
  }
  let list = files
  if (list.length > room) {
    ElMessage.warning(`还能放 ${room} 个，已取前 ${room} 个`)
    list = list.slice(0, room)
  }
  for (const file of list) {
    await stageFile(file)
  }
}

function removeTrayItem(item) {
  if (item.url) {
    URL.revokeObjectURL(item.url)
  }
  tray.value = tray.value.filter((one) => one.id !== item.id)
  syncTray()
}

/* ------------------------------ 待发图马赛克 ------------------------------ */

const mosaic = reactive({ visible: false, item: null })

function openMosaic(item) {
  mosaic.item = item
  mosaic.visible = true
}

/** 编辑产物就地替换：旧缩略图地址必须撤销，否则每张编辑过的图都漏一小段内存 */
function onMosaicApply(newFile) {
  const item = mosaic.item
  if (!item) {
    return
  }
  if (item.url) {
    URL.revokeObjectURL(item.url)
  }
  item.file = newFile
  item.name = newFile.name
  item.size = newFile.size
  item.url = URL.createObjectURL(newFile)
  tray.value = [...tray.value]
  syncTray()
}

function clearTray() {
  releaseTrayUrls(tray.value)
  tray.value = []
  syncTray()
}

/** 托盘里非图片项的类型图标（图片直接看缩略图，不需要图标） */
function trayIcon(kind) {
  return kind === 'voice' ? Microphone : kind === 'video' ? VideoCamera : Document
}

/** 托盘卡片的副标题：类型 + 体积，让语音/视频/文件一眼能分辨 */
function trayLabel(item) {
  const kindText = item.kind === 'voice' ? '语音' : item.kind === 'video' ? '视频' : '文件'
  return `${kindText} · ${formatFileSize(item.size)}`
}

/** 本次要发的条数（文字一条 + 附件若干条），只给按钮当文案用 */
const pendingCount = computed(() => (draft.value.trim() ? 1 : 0) + tray.value.length)

/** 有文字或有待发附件就能点：只挑了图没打字时也得发得出去 */
const canSend = computed(() => !!draft.value.trim() || tray.value.length > 0)

/**
 * Enter 发送。
 *
 * 不能用模板上的 .prevent 修饰符：中文输入法按回车是「确认候选词」，
 * 那时 isComposing 为真，一律拦下来会把还没上屏的拼音当成消息发出去。
 */
function onEnter(event) {
  if (event.isComposing || event.keyCode === 229) {
    return
  }
  // Ctrl+Enter 模式：只有按住 Ctrl（或 Mac 的 Cmd）才发送，普通回车照常换行
  if (settings.sendKey === 'ctrlEnter') {
    if (event.ctrlKey || event.metaKey) {
      event.preventDefault()
      sendMessage()
    }
    return
  }
  if (event.shiftKey) {
    // Shift + Enter 换行，交给浏览器默认行为
    return
  }
  event.preventDefault()
  sendMessage()
}

async function sendText() {
  const text = draft.value.trim()
  if (!text || sending.value) {
    return
  }
  // 先解析 @ 提及再清输入框，否则 parseMentions 拿到的是空串
  const { text: cleanText, atUserIds, atAll } = parseMentions(text)
  // 引用消息：发送前先拿到 quoteMsgId 再清空，发送失败时 replyTarget 已经清空，
  // 用户重新点回复才能再引用，避免失败消息带者一个看不见的引用关系
  const quoteMsgId = replyTarget.value?.messageId || undefined
  // 同时本地拼一份引用预览给占位气泡，不让「回复 某人」那一行等 HTTP 回包（原因见 buildQuotePreview）
  const quote = replyTarget.value ? buildQuotePreview(replyTarget.value) : undefined
  replyTarget.value = null
  // 先清输入框再发：失败时内容还在气泡里（带「重发」入口），
  // 留在输入框反而会让用户以为没发出去而再按一次，制造重复消息
  draft.value = ''
  sending.value = true
  try {
    await chat.send(props.conversationId, {
      msgType: 1,
      content: cleanText,
      atUserIds: atUserIds.length ? atUserIds : undefined,
      atAll: atAll || undefined,
      quoteMsgId,
      quote
    })
  } catch (error) {
    // 网络类失败：气泡红叹号 + 离线队列自动重发，断网时不弹 toast；
    // 业务类拒绝（敏感词/限流）：重试一万次也不会成，必须把原因弹出来
    if (isBusinessError(error)) {
      ElMessage.error(sendErrorText(error))
    }
  } finally {
    sending.value = false
  }
}

/**
 * 发送 = 文字 + 托盘里的附件一批走。
 *
 * 先文字后附件：文字是主句、图是补充。附件不再串行阻塞，而是逐个投递到后台上传队列
 * （uploadAndSend 自带占位气泡与按任务进度，并发不互捣）：sendMessage 发完立即返回，
 * 传图/大文件期间用户能继续打字、发文字、再挑附件（需求 L40）。
 * 先把托盘腾空再投递：发送过程中新粘进来的文件属于下一批，不会跟着这次发出去。
 * 失败不回摆托盘：uploadAndSend 已经把 File 存进 store，消息上的红叹号「重发」会直接复用。
 */
async function sendMessage() {
  const items = tray.value
  if (sending.value || (!draft.value.trim() && !items.length)) {
    return
  }
  // 编辑态：无论托盘如何，本次只提交对新正文的编辑，不发送附件
  if (editingMessage.value) {
    await submitEdit()
    return
  }
  if (!items.length) {
    await sendText()
    return
  }
  if (draft.value.trim()) {
    await sendText()
  }
  tray.value = []
  syncTray()
  // 并发投递到后台队列：不 await 整批，每个任务自管理进度与出队；
  // uploadAndSend 内部已吞掉业务/网络错误，这里再兜一层防未处理 rejection
  for (const item of items) {
    uploadAndSend(item.file).catch(() => {})
  }
  // 托盘缩略图的 objectURL 可立即释放：上传用的是 File 本体，不依赖预览地址
  releaseTrayUrls(items)
}

function onEmoji(emoji) {
  draft.value += emoji
  // 面板保持打开，连续挑几个表情更顺手；焦点还给输入框以便接着打字
  nextTick(() => inputRef.value?.focus())
}

/* -------------------------------- 消息搜索 -------------------------------- */

const searchVisible = ref(false)
const searchKeyword = ref('')
const searchResults = ref([])
const searchLoading = ref(false)
const searchHasMore = ref(false)
const searching = ref(false)
let searchTimer = null

function toggleSearch() {
  searchVisible.value = !searchVisible.value
  if (!searchVisible.value) {
    closeSearch()
  }
}

function closeSearch() {
  if (searchTimer) clearTimeout(searchTimer)
  searchVisible.value = false
  searchKeyword.value = ''
  searchResults.value = []
  searching.value = false
  searchHasMore.value = false
}

/** 300ms 防抖搜索，后端要求必须指定 conversationId */
watch(searchKeyword, (val) => {
  if (searchTimer) clearTimeout(searchTimer)
  if (!val) {
    searchResults.value = []
    searching.value = false
    searchHasMore.value = false
    return
  }
  searchTimer = setTimeout(doSearch, 300)
})

async function doSearch() {
  if (!searchKeyword.value) return
  searchLoading.value = true
  try {
    const page = await searchMessages({
      conversationId: props.conversationId,
      keyword: searchKeyword.value,
      current: 1,
      size: 20
    })
    searchResults.value = (page && page.records) || []
    searchHasMore.value = searchResults.value.length >= 20
    searching.value = true
  } catch {
    // request.js 已处理
  } finally {
    searchLoading.value = false
  }
}

async function loadMoreSearch() {
  if (!searchKeyword.value || searchLoading.value) return
  searchLoading.value = true
  try {
    const nextPage = Math.ceil(searchResults.value.length / 20) + 1
    const page = await searchMessages({
      conversationId: props.conversationId,
      keyword: searchKeyword.value,
      current: nextPage,
      size: 20
    })
    const records = (page && page.records) || []
    searchResults.value.push(...records)
    searchHasMore.value = records.length >= 20
  } catch {
    // request.js 已处理
  } finally {
    searchLoading.value = false
  }
}

/** 点击会话内搜索结果：收起面板并定位到那条消息（必要时向上补拉历史） */
async function onSearchResultClick(item) {
  if (!item || !item.messageId) {
    return
  }
  const messageId = item.messageId
  closeSearch()
  await chat.ensureMessageLoaded(props.conversationId, messageId)
  await nextTick()
  if (!flashMessage(messageId)) {
    ElMessage.info('该消息太早或已被你删除，请向上滚动查看历史消息')
  }
}

/** 搜索结果关键字高亮，转义 HTML 后替换关键字为 <mark> 标签 */
function highlightSearch(text) {
  if (!text) return ''
  const escaped = text.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]))
  const kw = searchKeyword.value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return escaped.replace(new RegExp(kw, 'gi'), (match) => `<mark>${match}</mark>`)
}

/* -------------------------------- @ 提醒 -------------------------------- */

const mentionVisible = ref(false)
const mentionQuery = ref('')

/** 按输入过滤的群成员列表，排除自己 */
const mentionMembers = computed(() => {
  if (!isGroup.value || !groupId.value) return []
  const members = groupStore.members || []
  const kw = mentionQuery.value.toLowerCase()
  return members.filter((m) => {
    if (sameId(m.userId, auth.userId)) return false
    if (!kw) return true
    const name = (m.nicknameInGroup || m.displayName || m.nickname || '').toLowerCase()
    return name.includes(kw)
  })
})

/**
 * 监听输入框内容，检测 @ 符号以弹出成员选择器。
 *
 * 取最后一个 @ 之后的文本作为过滤关键字，遇到空白字符则关闭选择器。
 */
watch(draft, (val) => {
  if (!isGroup.value) {
    mentionVisible.value = false
    return
  }
  const lastAt = val.lastIndexOf('@')
  if (lastAt < 0) {
    mentionVisible.value = false
    return
  }
  const afterAt = val.slice(lastAt + 1)
  // @ 后已有空白或换行，说明这段文本不再是昵称的一部分
  if (/\s/.test(afterAt)) {
    mentionVisible.value = false
    return
  }
  mentionQuery.value = afterAt
  mentionVisible.value = true
})

function selectMention(member) {
  const lastAt = draft.value.lastIndexOf('@')
  if (lastAt < 0) return
  const isAll = member.userId === 0 || member.userId === '0'
  const name = isAll ? '所有人 ' : `${member.nicknameInGroup || member.displayName || member.nickname} `
  draft.value = draft.value.slice(0, lastAt) + '@' + name
  mentionVisible.value = false
  mentionQuery.value = ''
  nextTick(() => inputRef.value?.focus())
}

/**
 * 解析草稿中的 @提及，返回清洗后的文本与 atUserIds / atAll。
 *
 * 扫描所有 @xxx 模式，在群成员列表中查找匹配项；匹配不到的保留原文但不出现在 atUserIds 中。
 */
function parseMentions(text) {
  const atUserIds = []
  let atAll = false
  const members = groupStore.members || []
  const regex = /@(\S+)/g
  let match
  while ((match = regex.exec(text)) !== null) {
    const name = match[1]
    if (name === '所有人') {
      atAll = true
      continue
    }
    const found = members.find((m) => {
      const mname = m.nicknameInGroup || m.displayName || m.nickname || ''
      return mname === name
    })
    if (found && !sameId(found.userId, auth.userId)) {
      atUserIds.push(found.userId)
    }
  }
  return { text, atUserIds, atAll }
}

/* -------------------------------- 上传 -------------------------------- */

const imageInputRef = ref(null)
const fileInputRef = ref(null)
/**
 * 后台上传队列：每个在传的附件一个任务对象，进度/阶段各记各的，多个附件并发上传互不覆盖。
 * 发送时并发投递、不阻塞输入区——传图片/大文件期间照常打字、发文字、再挑文件（需求 L40）。
 */
const uploadTasks = ref([])
let uploadTaskSeq = 0
/** 是否还有后台上传在跑：只驱动顶部提示条，不再锁住任何输入控件 */
const uploading = computed(() => uploadTasks.value.length > 0)
/** 语音「转文字」的独立忙锁：与附件上传解耦，转写期间不让连按 */
const transcribing = ref(false)

/**
 * 把某个上传任务的阶段翻译成人话：分片上传时额外带上分片进度，秒传/合并阶段没有百分比意义直接用文案覆盖。
 */
function taskStageText(task) {
  const p = task.percent
  switch (task.stage) {
    case 'compress':
      return `压缩中 ${p}%`
    case 'nsfw':
      return '检测图片内容…'
    case 'ocr':
      return '识别图内文字…'
    case 'hash':
      return `计算文件中 ${p}%`
    case 'instant':
      return '秒传完成'
    case 'merge':
      return '合并中…'
    case 'done':
      return '上传完成'
    case 'upload': {
      const info = task.chunkInfo
      return info ? `上传中 ${info.loaded}/${info.total} 片 · ${p}%` : `上传中 ${p}%`
    }
    default:
      return `上传中 ${p}%`
  }
}

/** 没有上传权限就把入口藏掉：种子数据里 user 角色是有 file:upload 的，管理员同样有 */
const canUpload = computed(() => auth.hasPermission('file:upload'))

/** 本次发送是否为图片/文件/视频附加发送者水印（作为发送时的模式开关，跨多条保持） */
const attachWatermark = ref(false)

/** 闪照模式开关与查看时长：只对图片生效，秒数服务端还会限幅 1~60 兜底默认 5 */
const attachFlash = ref(false)
const flashSeconds = ref(5)

/**
 * 聊天窗口全局水印文字：当前登录账号的昵称 + 账号标识。
 * 只有查看者看得到自己的水印（仅本机生效），不泄露他人账号。
 */
const selfWatermark = computed(() => {
  const idPart = auth.username || auth.phone || (auth.userId ? 'ID' + auth.userId : '')
  return [auth.nickname, idPart].filter(Boolean).join(' ')
})

/** 点「发送图片」图标：调起隐藏的图片 input（showPicker 优先，见 utils/picker.js） */
function pickImage() {
  openFilePicker(imageInputRef.value)
}

/** 点「发送文件」图标：调起隐藏的文件 input */
function pickFile() {
  openFilePicker(fileInputRef.value)
}

/**
 * 两个隐藏 input（图片 / 文件）选完都回到这里，一次能勾多个。
 *
 * input 的 value 必须清空：连续两次选同一个文件时，
 * 值没变则 change 事件不触发，表现为「第二次点没反应」。
 */
async function onPicked(event) {
  const input = event.target
  const files = Array.from(input.files || [])
  input.value = ''
  await stageFiles(files)
}

/* ---------------- 拖拽进托盘（PC 浏览器 / Electron 桌面端） ---------------- */

/**
 * dragenter / dragleave 的配对计数。
 *
 * 这两个事件会在每个子元素上冒泡到根节点，鼠标从消息气泡划过头像时
 * 会连续 enter/leave，用布尔值判「离开了吗」会让提示遮罩一闪一闪。
 */
let dragDepth = 0
const dropActive = ref(false)

/** 只认真正在拖文件：从浏览器地址栏拖个链接进来不该触发发送 */
function hasFilePayload(event) {
  const types = event.dataTransfer && event.dataTransfer.types
  return !!types && Array.from(types).includes('Files')
}

/** 遮罩只在「拖了文件 + 本机确实能发」时出现，否则给了入口又发不出去更让人火 */
function acceptsDrop(event) {
  return !isMobile.value && canUpload.value && !isMuted.value && hasFilePayload(event)
}

function onDragEnter(event) {
  if (!acceptsDrop(event)) {
    return
  }
  dragDepth += 1
  dropActive.value = true
}

function onDragOver(event) {
  if (!acceptsDrop(event)) {
    return
  }
  // 不显式声明 copy，光标会按链接拖放显示成「移动/复制」，看着不像能发文件
  event.dataTransfer.dropEffect = 'copy'
}

function onDragLeave() {
  if (dragDepth > 0) {
    dragDepth -= 1
  }
  if (dragDepth === 0) {
    dropActive.value = false
  }
}

async function onDrop(event) {
  dragDepth = 0
  dropActive.value = false
  if (isMobile.value || !hasFilePayload(event)) {
    return
  }
  // 权限 / 禁言 / 空文件 / 体积这些全交给 stageFile 判，入口只负责把文件捞出来
  await stageFiles(Array.from((event.dataTransfer && event.dataTransfer.files) || []))
}

/* ------------------ 粘贴进托盘（截图 / 复制的图片与文件） ------------------ */

/** 剪贴板内容的 MIME → 补名用的扩展名；表里没有的图片一律按 png 兜（截图几乎都是 png） */
const PASTE_MIME_EXT = {
  'image/png': 'png',
  'image/jpeg': 'jpg',
  'image/webp': 'webp',
  'image/gif': 'gif',
  'image/bmp': 'bmp',
  'image/avif': 'avif',
  'audio/ogg': 'ogg',
  'audio/opus': 'opus',
  'audio/mpeg': 'mp3',
  'audio/mp4': 'm4a',
  'audio/wav': 'wav',
  'audio/x-wav': 'wav',
  'audio/flac': 'flac',
  'application/pdf': 'pdf'
}

/**
 * 文档级粘贴：剪贴板里带文件（截屏、复制的图片）就放进托盘，纯文字粘贴一切照旧。
 *
 * 为什么绑在 document 而不是输入框的 @paste：后者只在焦点就在本输入框时才会触发，
 * 而截完图最常见的动作是「回到聊天窗口直接按 Ctrl+V」，那时焦点多半在消息列表或页面上，
 * 绑在输入框上就表现为「粘贴没反应」。
 *
 * 焦点在别的可编辑区域（会话内搜索框、改昵称输入框这类）时一律让开，不抢它的粘贴。
 */
function onDocumentPaste(event) {
  const source = event.target
  const tag = String((source && source.tagName) || '').toLowerCase()
  const editable = tag === 'textarea' || tag === 'input' || !!(source && source.isContentEditable)
  const composer = inputRef.value && (inputRef.value.textarea || inputRef.value.input)
  if (editable && source !== composer) {
    return
  }
  handlePaste(event)
}

/**
 * 粘贴内容的取法，三个得小心的点：
 * 1. 富文本粘贴（Word / 网页复制）会同时给 text/plain 与图片，只有没文字时才 preventDefault，
 *    否则会把用户以为要粘进输入框的字吃掉；有文字就是「文字留在框里、图片进托盘」，与微信一致；
 * 2. 资源管理器里复制的文件，浏览器多数只给文件名不给字节，读不到 file 项时什么都不做
 *    （退化成普通文字粘贴），不弹「粘贴失败」这种无能为力的提示；
 * 3. 手机长按粘贴与桌面 Ctrl+V 都走同一个 paste 事件，所以不像拖拽那样排除移动端。
 */
function handlePaste(event) {
  const data = event.clipboardData
  const items = data && data.items
  if (!items || !items.length) {
    return
  }
  const pasted = []
  for (const item of Array.from(items)) {
    if (item.kind === 'file') {
      const one = item.getAsFile()
      if (one) {
        pasted.push(one)
      }
    }
  }
  if (!pasted.length) {
    return
  }
  // 剪贴板里没文字时，默认行为本来也不会往输入框里放东西，preventDefault 只是把意图写明确；
  // 图文混贴时不拦，文字照常进输入框（焦点不在输入框时不会被贴到任何地方）
  if (!data.getData('text/plain')) {
    event.preventDefault()
  }
  stageFiles(pasted.map(ensureFileNameExtension))
}

/**
 * 给没扩展名的剪贴板文件补一个名字。
 *
 * 后端放行哪种类型、能不能发，看的都是文件名后缀（白名单按类型放行，
 * 判不出类型就判不出风险，无扩展名直接拒），而部分系统的截图只给字节与 MIME、
 * 名字里没后缀，不补一下必被拒。补完仍旧走 stageFile，风险格式确认那套照常生效。
 */
function ensureFileNameExtension(file) {
  if (/\.[A-Za-z0-9]{1,8}$/.test(file.name || '')) {
    return file
  }
  const mime = (file.type || '').toLowerCase()
  const isImage = mime.startsWith('image/')
  const ext = PASTE_MIME_EXT[mime] || (isImage ? 'png' : 'bin')
  const now = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  const stamp = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}-${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`
  return new File([file], `${isImage ? '粘贴图片' : '粘贴文件'}_${stamp}.${ext}`, {
    type: file.type || (isImage ? 'image/png' : 'application/octet-stream'),
    lastModified: now.getTime()
  })
}

/**
 * 上传 + 发送一条龙。
 *
 * 先挂「发送中」占位气泡再上传：上传同样要走网络，等上传成功才挂气泡的话，
 * 断网时界面上什么都不会出现，刷新后更会彻底找不到这些没发出去的消息。
 * 上传失败的 File 暂存进 store，网络恢复自动补传、手动重发直接复用；
 * 上传成功即移交 pending 队列/手动重发（fileId 已在手，不必再传字节）。
 *
 * @param retryClientMsgId 重发时带原占位的 clientMsgId，就地升级而不是新增气泡
 */
async function uploadAndSend(file, retryClientMsgId = null) {
  const kind = kindOf(file)
  const msgType = kind === 'image' ? TYPE_IMAGE : kind === 'voice' ? TYPE_VOICE : TYPE_FILE
  // 闪照只对图片生效：新发读工具栏开关，重发沿用占位气泡里已记录的选择，
  // 免得失败重试期间开关被碰过就把状态改飞；群聊一律不套闪照（一次性销毁对多成员语义不清，
  // 工具栏开关也已隐藏，这里再兜一道防拖拽/粘贴等旁路带着旧开关发出去）
  let flashOn = false
  let flashSecs = 5
  if (kind === 'image' && !isGroup.value) {
    if (retryClientMsgId) {
      const placeholder = messages.value.find((m) => !m.messageId && sameId(m.clientMsgId, retryClientMsgId))
      if (placeholder?.extra?.flash) {
        flashOn = true
        flashSecs = placeholder.extra.flashSeconds || 5
      }
    } else {
      flashOn = attachFlash.value
      flashSecs = flashSeconds.value
    }
  }
  // 后台上传任务：进度/阶段各记各的，多个附件并发上传互不覆盖；出队由最外层 finally 统一负责
  const task = reactive({ id: ++uploadTaskSeq, name: file.name || '附件', percent: 0, stage: 'upload', chunkInfo: null })
  uploadTasks.value = [...uploadTasks.value, task]
  let clientMsgId = retryClientMsgId || null
  try {
    // 内容审核闸门：跑在挂占位气泡之前——被拒发的图不该在聊天记录里留下一条带「重发」按钮的
    // 失败气泡（重发必然再被拦一次），拦下就只给一句提示。OCR 排在它后面：识别一张
    // 反正要被拦掉的图纯属白花时间（OCR 首次要加载十几 MB，比本模型贵得多）。
    if (kind === 'image') {
      task.stage = 'nsfw'
      const guard = await guardImage(file, { scene: 'chat_image', conversationId: props.conversationId })
      task.stage = 'upload'
      if (!guard.pass) {
        // 重发路径上占位气泡已经挂着了，把它落到失败态并撤掉本地 File，免得网络恢复又被自动补传
        if (retryClientMsgId) {
          chat.markFailed(props.conversationId, retryClientMsgId)
          chat.forgetRetryFile(retryClientMsgId)
        }
        ElMessage.error(guard.message)
        return
      }
    }
    clientMsgId = retryClientMsgId || newClientMsgId()
    chat.appendMessage(
      props.conversationId,
      {
        clientMsgId,
        conversationId: props.conversationId,
        fromUserId: auth.userId,
        fromNickname: auth.nickname,
        fromAvatar: auth.avatarRaw,
        msgType,
        content: file.name || '',
        extra: {
          fileName: file.name || '',
          fileSize: file.size,
          contentType: file.type || '',
          flash: flashOn ? true : undefined,
          flashSeconds: flashOn ? flashSecs : undefined
        },
        seq: null,
        status: 0,
        recalled: false,
        sendTime: new Date().toISOString()
      },
      true
    )
    chat.rememberRetryFile(clientMsgId, file, props.conversationId)
    // 桌面端视频压缩后，真正上传的是压缩产物；其余情况就是原文件
    let uploadTarget = file
    task.percent = 0
    task.stage = 'upload'
    task.chunkInfo = null
    const extra = {}
    let duration = null
    if (kind === 'image') {
      // 宽高服务端不回填，只能上传前自己读；读不到就让它自然撑开
      const size = await readImageSize(file)
      if (size) {
        extra.width = size.width
        extra.height = size.height
      }
      // 发送端本地 OCR：识别结果随消息上传，服务端过敏感词遮蔽后存入 extra.ocrText。
      // 任何异常只会得到空串（照常发送），不阻断主流程；闪照不跑 OCR，
      // 否则图内文字成了销毁后还能看到内容的后门
      if (!flashOn) {
        task.stage = 'ocr'
        const ocrText = await ocrImageText(file)
        if (ocrText) {
          extra.ocrText = ocrText
        }
      }
    } else if (kind === 'voice') {
      duration = await readAudioDuration(file)
      if (duration) {
        extra.duration = duration
      }
    } else if (kind === 'video') {
      // 视频：先读原始元数据（时长、宽高），供气泡初始尺寸用
      const meta = await readVideoMetadata(file)
      if (meta) {
        if (meta.duration) { extra.duration = meta.duration }
        if (meta.width) { extra.width = meta.width }
        if (meta.height) { extra.height = meta.height }
      }
      // 仅桌面端压缩：调 Electron 主进程的原生 ffmpeg（GPU 硬件编码，缺驱动回落软编）转成 720p MP4。
      // scale=-2:720 保持宽高比，上面读到的 width/height 比例依旧适用，无需重读元数据。
      // Web 端没有 window.__IM_NATIVE__，跳过压缩直传原片；压缩失败或没变小也回退原片。
      const native = typeof window !== 'undefined' ? window.__IM_NATIVE__ : null
      if (isElectron() && native && typeof native.compressVideo === 'function') {
        const inputPath = native.getPathForFile(file)
        if (inputPath) {
          task.stage = 'compress'
          task.percent = 0
          try {
            const res = await native.compressVideo(
              inputPath,
              { duration: (meta && meta.duration) || 0 },
              (pct) => { task.percent = Math.min(99, Math.max(0, pct | 0)) }
            )
            if (res && res.compressed && res.data) {
              uploadTarget = new File([res.data], res.name || 'video.mp4', { type: 'video/mp4' })
              task.name = uploadTarget.name
            }
          } catch {
            // 压缩异常不阻断发送，回退原片直传
          }
        }
      }
    }

    const bizType = kind === 'image' ? 'chat_image' : kind === 'voice' ? 'chat_voice' : 'chat_file'
    const vo = await uploadFileSmart(uploadTarget, bizType, duration, (percent, stage, chunkInfo) => {
      task.percent = percent
      if (stage) {
        task.stage = stage
      }
      task.chunkInfo = chunkInfo || null
    })
    // 文件已经在服务器上，本地不用再留字节：后续失败由 pending 队列与手动重发接管
    chat.forgetRetryFile(clientMsgId)

    // 这里传的 fileName / fileSize / fileUrl 会被服务端按文件记录覆盖（防越权改写），
    // 但仍然要传：本地占位气泡要靠它在服务端响应回来之前就把内容渲染出来
    await chat.sendAttachment(props.conversationId, {
      msgType,
      fileId: vo.fileId,
      clientMsgId,
      extra: {
        ...extra,
        fileName: vo.originalName,
        fileSize: vo.size,
        contentType: vo.contentType,
        ext: vo.ext,
        fileUrl: vo.url,
        // 语音没有可视化预览界面，水印只对图片/文件/视频有意义；关时传 undefined 避免存个 false
        watermark: kind !== 'voice' && attachWatermark.value ? true : undefined,
        // 闪照标记与时长：服务端会再收敛一次（非图片清掉、秒数限幅、flashViewed 强制置空）
        flash: flashOn ? true : undefined,
        flashSeconds: flashOn ? flashSecs : undefined
      }
    })
  } catch (error) {
    // sendMessage 与上传链路都已 silent：业务类拒绝要在这里弹出原因；
    // 网络类只标失败（红叹号 + 恢复后自动重发），不弹「网络有问题」toast
    // 审核闸门在挂占位气泡之前就被拦下时 clientMsgId 仍为空，无需标失败气泡
    if (clientMsgId) {
      chat.markFailed(props.conversationId, clientMsgId)
    }
    if (isBusinessError(error)) {
      ElMessage.error(sendErrorText(error))
    }
  } finally {
    // 无论成功、失败、还是审核拦下早退，都把这个任务移出后台队列（uploading 随之回落）
    uploadTasks.value = uploadTasks.value.filter((t) => t.id !== task.id)
  }
}

/**
 * 按 MIME 判断消息类型。
 *
 * 只看扩展名不可靠（.png 改名 .txt 很常见），而 type 是浏览器按内容嗅探出来的。
 * type 为空时（少数系统上会发生）退化成扩展名判断，最后兜底为普通文件。
 */
function kindOf(file) {
  const type = file.type || ''
  if (type.startsWith('image/')) {
    return 'image'
  }
  if (type.startsWith('audio/')) {
    return 'voice'
  }
  if (type.startsWith('video/')) {
    return 'video'
  }
  if (!type) {
    const name = (file.name || '').toLowerCase()
    if (/\.(png|jpe?g|gif|webp|bmp|avif|jfif|heic|heif|tiff|tif)$/.test(name)) {
      return 'image'
    }
    if (/\.(mp3|wav|m4a|aac|ogg|opus|flac|amr)$/.test(name)) {
      return 'voice'
    }
    if (isVideoFile(file)) {
      return 'video'
    }
  }
  return 'file'
}

/** 按 MIME 或扩展名判断是否为视频文件 */
function isVideoFile(file) {
  if (file.type && file.type.startsWith('video/')) {
    return true
  }
  return isVideo(file.name)
}

/* ------------------------------ 文件预览 ------------------------------ */

const viewer = reactive({ visible: false, fileUrl: '', fileName: '', fileSize: 0, watermark: '' })
/** 带水印图片的自绘预览弹窗状态 */
const imageViewer = reactive({ visible: false, url: '', watermark: '' })

function onViewFile({ fileUrl, fileName, fileSize, watermark }) {
  viewer.fileUrl = fileUrl
  viewer.fileName = fileName
  viewer.fileSize = Number(fileSize) || 0
  viewer.watermark = watermark || ''
  viewer.visible = true
}

function onViewImage({ url, watermark }) {
  imageViewer.url = url
  imageViewer.watermark = watermark || ''
  imageViewer.visible = true
}

/* ------------------------------ 闪照查看 ------------------------------ */

const flashViewer = reactive({ visible: false, url: '', rawUrl: '', left: 0 })
let flashTimer = null

function clearFlashTimer() {
  if (flashTimer) {
    clearInterval(flashTimer)
    flashTimer = null
  }
}

/**
 * 拆闪照：取字节 -> 上报销毁 -> 倒计时预览。
 *
 * 时序是硬约束：服务端收到查看上报就逻辑删文件记录，字节必须先取回本地；
 * noStore 跳过 IndexedDB 持久缓存，关闭后 mediaForget 连内存里的 blob 地址也抹掉，
 * 这台设备上就不该再有办法翻出原图。
 */
async function onViewFlash(message) {
  const rawUrl = message.extra?.fileUrl
  if (!rawUrl || !message.messageId || flashViewer.visible) {
    return
  }
  const url = await mediaUrlAsync(rawUrl, { noStore: true })
  if (!url) {
    // 取不到字节 = 别人已经拆过了：本地直接标销毁，气泡只剩占位
    markFlashViewed(message)
    ElMessage.info('闪照已被查看过，原图已销毁')
    return
  }
  let vo = null
  try {
    vo = await flashViewMessage(message.messageId)
  } catch {
    // 上报失败（如断网）不拦预览：销毁标记没打上，下次还能再拆 ——
    // 宁可多给一次机会也不能让人对着已经下载失败的字节干看
  }
  if (vo) {
    chat.appendMessage(props.conversationId, vo, false)
  } else {
    markFlashViewed(message)
  }
  const seconds = Number(message.extra?.flashSeconds)
  flashViewer.url = url
  flashViewer.rawUrl = rawUrl
  flashViewer.left = seconds > 0 ? seconds : 5
  flashViewer.visible = true
  // 桌面端拆照期间把窗口从截屏/录屏里抹掉（主进程 SetWindowDisplayAffinity）；
  // 浏览器/手机端没有这个桥也没有对应 Web API，静默跳过 —— 防截图仅 Electron 能做到
  window.__IM_NATIVE__?.setContentProtection?.(true)?.catch?.(() => {})
  clearFlashTimer()
  flashTimer = setInterval(() => {
    flashViewer.left -= 1
    if (flashViewer.left <= 0) {
      closeFlashViewer()
    }
  }, 1000)
}

function closeFlashViewer() {
  clearFlashTimer()
  flashViewer.visible = false
  // 预览关了就撤销防截图，不要把整个应用长期屏蔽在截图工具外
  window.__IM_NATIVE__?.setContentProtection?.(false)?.catch?.(() => {})
  if (flashViewer.rawUrl) {
    mediaForget(flashViewer.rawUrl)
  }
  flashViewer.url = ''
  flashViewer.rawUrl = ''
}

/** 服务端权威标记拿不到时的本地兜底：就地改 extra 让气泡变「已销毁」 */
function markFlashViewed(message) {
  const target = messages.value.find((m) => m.messageId && sameId(m.messageId, message.messageId))
  if (target?.extra) {
    target.extra.flashViewed = true
  }
}

/* ------------------------------ 右键菜单 ------------------------------ */

const menu = reactive({ visible: false, x: 0, y: 0, target: null })

/**
 * 当前正在回复的消息，不为空时在输入框上方展示回复横幅。
 * 发送后清空，切换会话时也要清空（否则上一条会话的回复对象会泄露到新会话里）。
 */
const replyTarget = ref(null)

/** 转发对话框状态 */
const forwardDialog = reactive({ visible: false, messageId: null })

/**
 * 引用块里那行摘要的唯一口径（与 MessageBubble 的 quoteContent 逐字对齐）。
 *
 * 附件类消息的 content 存的是文件 ID，不转就会在窄窄的引用条里露出一串雪花数字。
 * 回复横幅与发出去的气泡共用这一份：上一版两处各写一套（一处 `[文件]`、一处
 * `[文件] 名字`，且都漏了闪照与通话），同一句话在横幅里和气泡里长得不一样的问题就是这么来的。
 */
function quoteSummaryText(msg) {
  if (!msg) {
    return ''
  }
  if (msg.recalled) return '[引用内容已撤回]'
  const type = Number(msg.msgType)
  if (type === 2) return msg.extra?.flash ? '[闪照]' : '[图片]'
  if (type === 3) return '[文件]'
  if (type === 4) return '[语音]'
  if (type === 6) return '[通话]'
  // 动态卡片的 content 存的是附言（可空），直接露出来会让人以为引用的是对方写的一句话而不是那张卡
  if (type === 15) return '[动态]'
  return msg.content || ''
}

/**
 * 本地即时构造一份引用预览，字段与服务端的 QuotePreview 同形。
 *
 * ★ 为什么不等服务端回包再画：发送时的占位消息过去只带了 quoteMsgId、没带 quote，
 * 而气泡上的引用块认的是 `message.quote`，所以「回复 某人」那一行要等 HTTP 回包落地才出现；
 * 网络慢、发送失败进离线队列、或走 WS 回执路径时，引用行就看不见（引用本身在服务端是完好入库的，
 * 刷新又能看到——正是「回复颜文字时引用不显示」这类现象的形态）。占位阶段就本地拼一份，
 * 回包来了再用权威内容覆盖（服务端还会带上昵称快照与已撤回标记）。
 */
function buildQuotePreview(msg) {
  return {
    messageId: msg.messageId,
    fromUserId: msg.fromUserId,
    fromNickname: msg.fromNickname,
    msgType: msg.msgType,
    content: quoteSummaryText(msg),
    recalled: !!msg.recalled
  }
}

/**
 * 回复横幅里的内容摘要。
 */
const replyPreview = computed(() => quoteSummaryText(replyTarget.value))

function cancelReply() {
  replyTarget.value = null
}

/**
 * 当前正在编辑的消息（仅自己的文本消息）。
 * 不为空时把正文回填进输入框、上方展示编辑横幅，此时「发送」按钮改为提交编辑。
 * 切换会话由 ChatHome 的 :key 重挂载自然重置。
 */
const editingMessage = ref(null)

function startEdit(message) {
  // 进编辑态先退出回复，两者互斥；编辑只针对文本，忽略托盘附件
  replyTarget.value = null
  editingMessage.value = message
  draft.value = message.content || ''
  nextTick(() => inputRef.value?.focus())
}

function cancelEdit() {
  editingMessage.value = null
  draft.value = ''
}

/**
 * 提交编辑：内容未变直接退出，变了才走后端。
 * editMessage 非 silent，失败（超时限/无权/内容不合法）的提示由全局拦截器弹出。
 */
async function submitEdit() {
  const target = editingMessage.value
  const text = draft.value.trim()
  if (!target) {
    return
  }
  if (!text) {
    ElMessage.warning('消息内容不能为空')
    return
  }
  if (text === target.content) {
    cancelEdit()
    return
  }
  sending.value = true
  try {
    await chat.edit(props.conversationId, target.messageId, text)
    ElMessage.success('已编辑')
    cancelEdit()
  } catch {
    // 提示已由下层弹出
  } finally {
    sending.value = false
  }
}

/**
 * 贴/取消表情回应。
 *
 * 发 HTTP 后用服务端回包的权威聚合快照整份覆盖（chat.react 里做），本端因此不依赖 WebSocket 也能即时变对；
 * 随后到达的本端回执不会把 count 算重。messageId 为空（尚在发送中/失败）时忽略。
 */
async function onReact({ message, emoji, remove }) {
  if (!message?.messageId || !emoji) {
    return
  }
  try {
    await chat.react(props.conversationId, message.messageId, emoji, remove)
  } catch {
    /* 失败原因（无权 / 已撤回 / 限流）由全局 toast 弹出 */
  }
}

/**
 * 滚动到一条已渲染的消息上并短暂高亮；DOM 里找不到就返回 false，怎么提示交给调用方。
 *
 * 引用跳转与收藏定位共用这一份：两者的差异只在「要不要先补拉历史」，落到 DOM 上是同一件事。
 */
function flashMessage(messageId) {
  const el = document.querySelector(`[data-msg-id="${asId(messageId)}"]`)
  if (!el) {
    return false
  }
  // 已经离开底部了，得暂停一下「贴着底就钉回底部」的观察器：
  // 定位期间图片陆续加载完会撑高内容高度，不暂停的话刚滚过去就被拉回最新一条
  pinSuspendUntil = Date.now() + 1500
  el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  el.classList.add('chat-window__msg--highlight')
  setTimeout(() => el.classList.remove('chat-window__msg--highlight'), 1600)
  return true
}

/**
 * 点击气泡里的引用块时跳转到原消息。
 *
 * 当前列表里能找到就滚过去并短暂高亮；
 * 找不到（历史分页尚未加载到）时提示用户向上滚动。
 */
function onJumpQuote(quoteMsgId) {
  if (!quoteMsgId) return
  if (!flashMessage(quoteMsgId)) {
    ElMessage.info('原消息尚未加载，请向上滚动查看历史消息')
  }
}

/**
 * 消费「跳转到某条消息」的待定位请求（目前唯一写入者是收藏面板）。
 *
 * loadInitial 已经把本地缓存 + 服务端最新一屏渲染完并钉到底部，这里再按需往上补拉；
 * 收藏的多半是老消息，补拉封顶 10 页仍找不到就只好提示手动滚动——宁可提示，不为一条消息把会话拉穿。
 */
async function consumeLocateTarget() {
  const target = chat.locateTarget
  if (!target || !sameId(target.conversationId, props.conversationId)) {
    return
  }
  // 先摘目标再干活：一次跳转只定位一次，事后手动点刷新不该又跳回去
  chat.locateTarget = null
  await chat.ensureMessageLoaded(props.conversationId, target.messageId)
  await nextTick()
  if (!flashMessage(target.messageId)) {
    ElMessage.info('该消息太早或已被你删除，请向上滚动查看历史消息')
  }
}

/** 时限窗口，与后端 im.message.recall-limit-seconds 保持一致（2 分钟）；目前只给「编辑」入口做软判断用 */
const RECALL_LIMIT_MS = 2 * 60 * 1000

/**
 * 消息是否还在可撤回的时间窗口内。
 *
 * 客户端时钟可能有偏差，这里只做「隐藏入口」的软判断，
 * 最终时限仍由后端 recall 接口裁决（超时会返回 MESSAGE_RECALL_TIMEOUT）。
 */
function withinRecallWindow(message) {
  const sent = new Date(message.sendTime).getTime()
  if (Number.isNaN(sent)) {
    return false
  }
  return Date.now() - sent <= RECALL_LIMIT_MS
}

/**
 * 举报弹窗顶部那一行「举报对象」的摘要。
 * 文案复用合并转发的快照摘要（mergedSummaryOf），两处语义本来就是一个东西：
 * 「这条消息看起来是什么」。截 30 字是因为弹窗宽度只有 460px，长句子会把标题栏顶成两行。
 */
function reportTitleOf(message) {
  const summary = mergedSummaryOf(message) || '（无内容）'
  const brief = summary.length > 30 ? `${summary.slice(0, 30)}…` : summary
  return `${message.fromNickname || '对方'}：${brief}`
}

function itemsFor(message) {
  if (!message || !message.messageId) {
    // 还没落库的本地占位（发送中 / 发送失败）没有可撤回、可删除的对象，
    // 失败的补救入口直接画在气泡下面，不需要菜单
    return []
  }
  const items = [
    { key: 'copy', label: '复制', show: Number(message.msgType) === 1 && !message.recalled },
    {
      key: 'edit',
      label: '编辑',
      // 只能改自己发的、未撤回的文本消息，且在时限内（与后端同源）
      show: message.self && Number(message.msgType) === 1 && !message.recalled && withinRecallWindow(message)
    },
    {
      key: 'reply',
      label: '回复',
      // 已撤回的消息不能回复；自己发的消息也没必要回复自己
      show: !message.recalled && !message.self
    },
    {
      key: 'forward',
      label: '转发',
      // 闪照看过即销毁，转发等于绕过一次性语义（后端同样会拒），前端直接藏掉入口
      show: !message.recalled && !message.extra?.flash
    },
    {
      key: 'recall',
      label: '撤回',
      // 撤回别人的消息需要 message:recall:any 权限（群主/管理员/运营），普通用户只能撤自己的；
      // ★ 不按时间隐藏入口：超过 2 分钟仍展示，点击后由后端回 MESSAGE_RECALL_TIMEOUT，
      // 全局 toast 弹「已经超出2分钟，无法撤回」（用户要求超出时给提示，而不是静默收起入口）
      show: !message.recalled && (message.self || auth.hasPermission('message:recall:any'))
    },
    { key: 'download', label: '另存为', show: [TYPE_IMAGE, TYPE_FILE, TYPE_VOICE].includes(Number(message.msgType)) && !message.extra?.flash },
    // 发送端 OCR 提取的图内文字（已经过服务端敏感词遮蔽），有才给入口；闪照不存 ocrText
    { key: 'ocr-text', label: '图内文字', show: Number(message.msgType) === TYPE_IMAGE && !message.recalled && !!message.extra?.ocrText },
    // 语音转文字 / 文本翻译：依赖服务端外部能力，未接入时点击会降级为一句提示（入口照常展示）
    { key: 'to-text', label: '转文字', show: Number(message.msgType) === TYPE_VOICE && !message.recalled },
    { key: 'translate', label: '翻译', show: Number(message.msgType) === 1 && !message.recalled && !!message.content },
    // 收藏：用户维度的私人书签，单聊群聊都能收、不需要任何权限；只对自己可见，对方不知道
    { key: 'favorite', label: message.favorite ? '取消收藏' : '收藏', show: !message.recalled },
    {
      key: 'report',
      label: '举报',
      // 只举报别人的内容：自己的消息后端按自举报拒（REPORT_SELF_FORBIDDEN），别给个点了必报错的入口；
      // 已撤回的消息内容已经拿不到了，证据快照也没意义；report.enabled 来自服务端开关，功能关了入口一起消失
      show: report.enabled && !message.recalled && !message.self
    },
    // 精华：仅群主/管理员可标记，未撤回的消息才能操作；已标则文案变“取消精华”
    { key: 'essence', label: message.essence ? '取消精华' : '设为精华', show: canMarkEssence.value && !message.recalled },
    // 单端删除：只从自己的记录里移除，对方仍可见；自己发的和对方发的都能删
    { key: 'delete', label: '删除', danger: true, show: true }
  ]
  return items.filter((item) => item.show)
}

const menuItems = computed(() => itemsFor(menu.target))

function onBubbleMenu(event, message) {
  const items = itemsFor(message)
  if (!items.length) {
    return
  }
  menu.target = message
  menu.x = event.clientX
  menu.y = event.clientY
  menu.visible = true
}

async function onMenuSelect(action) {
  const message = menu.target
  if (!message) {
    return
  }
  try {
    switch (action) {
      case 'copy':
        await copyText(message.content || '')
        break
      case 'edit':
        startEdit(message)
        break
      case 'reply':
        replyTarget.value = message
        // 回复时自动把焦点拉回输入框，省得用户再点一次
        nextTick(() => inputRef.value?.focus())
        break
      case 'forward':
        forwardDialog.messageId = message.messageId
        forwardDialog.visible = true
        break
      case 'recall':
        await chat.recall(props.conversationId, message.messageId)
        ElMessage.success('已撤回')
        break
      case 'download':
        await onDownload(message)
        break
      case 'ocr-text':
        await ElMessageBox.alert(message.extra.ocrText, '图内文字（由发送端自动识别，仅供参考）', {
          confirmButtonText: '关闭',
          customClass: 'chat-window__ocr-box'
        })
        break
      case 'to-text': {
        // 微信那个手感：结果贴在语音条下面，不弹框。只写在本地消息对象上（extra 不变、
        // 不推送），所以只本端可见、切会话重进就没了——转写是“我看一下”，不是发布一条新消息。
        // 接口 silent：服务端未配置外部 ASR 会回一句降级文案，这里捕获后弹提示
        if (message.transcript) {
          // 已经转过就不白花一次模型调用，把被收起的文字重新展开就行
          message.transcriptHidden = false
          break
        }
        try {
          const text = await toMessageText(message.messageId)
          message.transcript = text
        } catch (e) {
          ElMessage.error(e?.message || '转文字失败，请稍后重试')
        }
        break
      }
      case 'translate': {
        try {
          const text = await translateMessage(message.messageId)
          await ElMessageBox.alert(text, '消息翻译（仅供参考）', { confirmButtonText: '关闭', customClass: 'chat-window__ocr-box' })
        } catch (e) {
          ElMessage.error(e?.message || '翻译失败，请稍后重试')
        }
        break
      }
      case 'favorite':
        await chat.markFavorite(props.conversationId, message.messageId, !message.favorite)
        ElMessage.success(message.favorite ? '已取消收藏' : '已加入收藏')
        break
      case 'report':
        // title 只是弹窗顶部给人看的一行摘要，真正的证据由后端按 messageId 回库抓快照
        report.openReport({
          targetType: 'message',
          targetId: message.messageId,
          title: reportTitleOf(message)
        })
        break
      case 'essence':
        await chat.markEssence(props.conversationId, message.messageId, !message.essence)
        ElMessage.success(message.essence ? '已取消精华' : '已设为精华')
        break
      case 'delete':
        await confirmDelete(message)
        break
      default:
        break
    }
  } catch {
    // 提示已由下层弹出
  }
}

async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制')
  } catch {
    // 非 HTTPS 且非 localhost 时 clipboard API 不可用，退回老办法
    const area = document.createElement('textarea')
    area.value = text
    area.style.position = 'fixed'
    area.style.opacity = '0'
    document.body.appendChild(area)
    area.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(area)
    if (ok) {
      ElMessage.success('已复制')
    } else {
      ElMessage.warning('当前浏览器不允许自动复制，请手动选择文本')
    }
  }
}

async function onDownload(message) {
  const url = message.extra?.fileUrl
  if (!url) {
    ElMessage.warning('文件地址缺失，无法保存')
    return
  }
  const name = message.extra?.fileName || `message-${asId(message.messageId)}`
  try {
    await downloadFile(url, name)
  } catch {
    // 换取直链失败（如登录态失效）已由 request.js 弹过提示，这里只兜住异常避免未捕获拒绝
  }
}

/**
 * 删除消息。
 *
 * 后端的删除是「单端删除」：只对自己不可见，对方那边还在。
 * 提示语要把这一点讲明白，否则用户会以为消息从双方都消失了。
 */
async function confirmDelete(message) {
  try {
    await ElMessageBox.confirm('删除后这条消息只从你的记录中消失，对方仍然可以看到。', '删除消息', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  await chat.remove(props.conversationId, message.messageId)
  ElMessage.success('已删除')
}

/* ------------------------------ 失败重发 ------------------------------ */

/** 区分业务失败与网络失败：传输层错误 code 固定 -1（见 request.js）；1002/2010 由跳登录逻辑接管不重复弹 */
function isBusinessError(error) {
  const code = Number(error && error.code)
  return code > 0 && code !== 1002 && code !== 2010
}

/** 后端 ResultCode.FRIEND_BLOCKED（3006）：对方把我拉黑了，我发的消息会被单向拦下 */
const CODE_BLOCKED_BY_OTHER = 3006

/**
 * 发送失败的提示文案。
 *
 * 被拉黑这一条后端只能给通用文案「对方已将你加入黑名单」，而这里就是单聊窗口，
 * 会话名正是那个「对方」，换成带名字的提示才不会让人以为是自己网断了。
 */
function sendErrorText(error) {
  if (Number(error && error.code) === CODE_BLOCKED_BY_OTHER && !isGroup.value && conv.value?.name) {
    return `你已被「${conv.value.name}」拉入黑名单，消息未送达`
  }
  return (error && error.message) || '发送失败'
}

/** 网络恢复：上传阶段失败的附件自动重走上传+发送（文本类由 WS 重连的 pending 队列接管） */
async function onOnline() {
  const waiting = chat.pendingRetryFiles(props.conversationId)
  for (const item of waiting) {
    // 循环途中已被手动处理（重发/删除）就跳过
    if (!chat.retryFileOf(item.clientMsgId)) {
      continue
    }
    await uploadAndSend(item.file, item.clientMsgId)
  }
}

async function onResend(message) {
  const isAttachment = [TYPE_IMAGE, TYPE_FILE, TYPE_VOICE].includes(Number(message.msgType))
  // extra.fileId 为空说明死在上传阶段（还没拿到文件 ID），走本地 File 重传
  if (isAttachment && !message.messageId && !message.extra?.fileId) {
    const entry = chat.retryFileOf(message.clientMsgId)
    if (entry) {
      await uploadAndSend(entry.file, message.clientMsgId)
    } else {
      // 刷新后内存里的 File 已丢失，这条占位再也发不出去了：提示重新选择并清掉僵尸气泡
      ElMessage.warning('原文件已无法取回，请重新选择发送')
      chat.discard(props.conversationId, message.clientMsgId)
    }
    return
  }
  try {
    await chat.resend(props.conversationId, message)
  } catch (error) {
    if (isBusinessError(error)) {
      ElMessage.error(sendErrorText(error))
    }
  }
}

function onDiscard(message) {
  chat.discard(props.conversationId, message.clientMsgId)
  chat.forgetRetryFile(message.clientMsgId)
}

/* ------------------------------ 生命周期 ------------------------------ */

onMounted(async () => {
  document.addEventListener('visibilitychange', onVisibilityChange)
  document.addEventListener('paste', onDocumentPaste)
  window.addEventListener('online', onOnline)
  // 内容高度变化（图片加载完成、气泡重排）且当前贴着底时，跟随钉回底部：
  // 首次进会话时列表渲染是分批完成的，只在 nextTick 滚一次会落在中途，
  // 表现为「重进同一会话却从头显示」
  if (contentRef.value && scrollRef.value && typeof ResizeObserver !== 'undefined') {
    contentObserver = new ResizeObserver(() => {
      if (!nearBottom || Date.now() < animatingUntil || Date.now() < pinSuspendUntil) {
        return
      }
      applyScrollToBottom('auto')
    })
    // 两个都观察：contentRef 长高是「内容变了」，scrollRef 变高是「视口变了」。
    // 后者专属于发送这一步：回复横幅与附件托盘就在 footer 里、发送时同时被清空，
    // footer 缩下去、消息区被撑高，内容高度一点没变——只观察 contentRef 就漏掉这种，
    // 滚到底的判定仍是「旧视口下的底部」，最后一条就被输入框挡掉一截
    contentObserver.observe(contentRef.value)
    contentObserver.observe(scrollRef.value)
  }
  // 通话入口的显隐依赖 callStore.enabled，而它只有 ensureConfig() 拉到配置后才置真；
  // 不在此预热，canCall 永远为假 → 单聊头部两个通话按钮根本不渲染（点不到也就永不触发 ensureConfig 的死循环）。
  // ★ 必须放在 loadInitial 之前且不被其 await 串联：loadInitial 里 loadHistory 一旦抛错（如缺表回 1007「系统繁忙」），
  //   后面的代码整段不执行，通话预热就被历史加载失败连带掐死、按钮永久消失（与历史接口本无依赖关系）。
  //   不 await：这是一次独立 HTTP，失败或慢都不该挡住消息加载；结果在 store 里缓存，只发一次。
  callStore.ensureConfig()
  await loadInitial()
})

onBeforeUnmount(() => {
  if (contentObserver) {
    contentObserver.disconnect()
    contentObserver = null
  }
  // 倒计时弹窗开着的时候切走：抹掉本地字节并停表，不给后台留一张能被翻出来的闪照
  closeFlashViewer()
  document.removeEventListener('visibilitychange', onVisibilityChange)
  document.removeEventListener('paste', onDocumentPaste)
  window.removeEventListener('online', onOnline)
  // 离开会话时把已经看到的消息标成已读，避免回到列表还挂着红点
  if (document.visibilityState === 'visible') {
    markAllRead()
  }
})

// 切换会话时 ChatHome 用 :key 强制重挂载，所以这里不需要监听 conversationId；
// 万一将来去掉了 :key，靠这个 watcher 也能正确重新加载
watch(key, async () => {
  detail.value = null
  exitSelectMode()
  draft.value = drafts.get(key.value) || ''
  // 托盘按会话各自一份：切走时不清掉刚挑的图，切回来还在（与草稿同一套机制）
  tray.value = trays.get(key.value) || []
  replyTarget.value = null
  editingMessage.value = null
  nearBottom = true
  showJump.value = false
  await loadInitial()
})
</script>

<style scoped>
.chat-window {
  position: relative;
  display: flex;
  flex-direction: column;
  height: 100%;
  overflow: hidden;
}

.chat-window__gcall-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: none;
  padding: 6px 16px;
  font-size: 12px;
  color: var(--im-primary);
  background: var(--im-primary-light);
  border-bottom: 1px solid var(--im-border);
}

.chat-window__gcall-bar .im-ellipsis {
  min-width: 0;
  flex: 1;
}

.chat-window__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 52px;
  flex: none;
  padding: 0 12px 0 16px;
  background: var(--im-panel);
  border-bottom: 1px solid var(--im-border);
}

.chat-window__back {
  display: none;
}

.chat-window__heading {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.chat-window__name {
  font-size: 15px;
  font-weight: 600;
}

.chat-window__subtitle {
  flex: none;
  font-size: 12px;
  color: var(--im-text-secondary);
}

.chat-window__actions {
  display: flex;
  align-items: center;
  flex: none;
}

.chat-window__body {
  flex: 1;
  overflow-y: auto;
  padding: 8px 0 12px;
}

/* 消息区外层：作为全局水印定位宿主，水印绝对铺满此区且不随消息滚动 */
.chat-window__main {
  position: relative;
  display: flex;
  flex: 1;
  min-height: 0;
}

/* 工具栏里的「附件加水印」复选框，高度与相邻图标按钮对齐 */
.chat-window__wm-check {
  margin-left: 4px;
  height: 32px;
}

/* 闪照开关与秒数控件同一组，中间不留断档 */
.chat-window__flash-group {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.chat-window__flash-seconds {
  width: 86px;
}

/* 闪照查看弹窗舞台：图居中、倒计时条贴在图下方 */
.im-flash-viewer__stage {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.im-flash-viewer__stage img {
  display: block;
  max-width: 72vw;
  max-height: 70vh;
  border-radius: 6px;
}

.im-flash-viewer__bar {
  display: flex;
  align-items: center;
  gap: 12px;
}

/* 名片选择器 */
.chat-window__card-search {
  margin-bottom: 10px;
}

.chat-window__card-list {
  max-height: 320px;
  overflow-y: auto;
}

.chat-window__card-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 6px;
  border-radius: 6px;
  cursor: pointer;
}

.chat-window__card-item:hover {
  background: var(--im-hover-bg, #f5f7fa);
}

.chat-window__card-item-name {
  flex: 1;
  min-width: 0;
  font-size: 14px;
}

/* 列表第一项是本人：给个小标记，免得误以为把名片发给了某个叫自己昵称的“好友” */
.chat-window__card-self {
  margin-left: 6px;
  font-size: 11px;
  color: var(--im-primary, #409eff);
}

.chat-window__loc-footer {
  display: flex;
  align-items: center;
  gap: 8px;
}

.chat-window__loc-spacer {
  flex: 1;
}

/* 选地图弹窗：地址一行 + 三家竖排按钮（撑满宽度，手机上好点） */
.chat-window__map-picker {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.chat-window__map-addr {
  color: var(--im-text-secondary, #909399);
  font-size: 13px;
}

.chat-window__map-item {
  width: 100%;
  /* 竖排时 Element Plus 的 `.el-button + .el-button` 左边距会把按钮推歪，在这里抵掉 */
  margin-left: 0;
}

/* 多选操作栏：与输入区同层，选中模式时顶替它 */
.chat-window__select-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  border-top: 1px solid var(--im-border, #ebeef5);
  background: var(--im-panel, #fff);
}

.chat-window__select-count {
  font-size: 13px;
  color: var(--im-text, #303133);
}

.chat-window__select-spacer {
  flex: 1;
}

/* 合并转发目标列表 */
.chat-window__merged-list {
  max-height: 320px;
  overflow-y: auto;
}

.chat-window__merged-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border-radius: 6px;
  cursor: pointer;
  transition: background 0.15s;
}

.chat-window__merged-item:hover {
  background: var(--im-bg-hover, rgba(0, 0, 0, 0.04));
}

.chat-window__merged-item.is-selected {
  background: var(--el-color-primary-light-9, #ecf5ff);
}

.chat-window__merged-item-name {
  flex: 1;
  min-width: 0;
  font-size: 14px;
  color: var(--im-text, #303133);
}

.chat-window__merged-check {
  flex: none;
  color: var(--el-color-primary, #409eff);
  font-size: 18px;
}

/* 发起投票：选项行 */
.chat-window__vote-options {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}

.chat-window__vote-option {
  display: flex;
  align-items: center;
  gap: 6px;
}

.chat-window__vote-anon {
  margin-left: 16px;
}

.im-flash-viewer__countdown {
  font-size: 13px;
  color: #f56c6c;
}

/* 带水印图片的放大预览舞台 */
.im-image-viewer__stage {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  max-height: 78vh;
  overflow: hidden;
}

.im-image-viewer__stage img {
  display: block;
  max-width: 100%;
  max-height: 78vh;
}

.chat-window__more {
  padding: 6px 0;
  text-align: center;
  font-size: 12px;
}

.chat-window__more--end {
  color: var(--im-text-secondary);
}

.chat-window__divider {
  margin: 10px auto 6px;
  padding: 2px 10px;
  width: fit-content;
  font-size: 11px;
  color: #ffffff;
  background: #dadada;
  border-radius: 3px;
}

.chat-window__empty {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
}

.chat-window__jump {
  position: absolute;
  right: 24px;
  bottom: 190px;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 5px 12px;
  font-size: 12px;
  color: var(--im-primary);
  background: var(--im-panel);
  border: 1px solid var(--im-primary);
  border-radius: 14px;
  cursor: pointer;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.12);
}

.chat-window__input {
  flex: none;
  padding: 6px 12px 10px;
  background: var(--im-panel);
  border-top: 1px solid var(--im-border);
}

.chat-window__toolbar {
  display: flex;
  align-items: center;
  gap: 2px;
  height: 34px;
}

.chat-window__progress {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: 8px;
}

/* 后台上传堆叠：多个并发任务竖排，每个一行；不占满整行，仅做提示 */
.chat-window__progress-stack {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin-left: 8px;
}

.chat-window__progress-stack .chat-window__progress {
  margin-left: 0;
}

.chat-window__progress-text {
  font-size: 12px;
  color: var(--im-text-secondary);
  white-space: nowrap;
}

.chat-window__send-row {
  display: flex;
  justify-content: flex-end;
  margin-top: 8px;
}

/* 隐藏的文件 input：渲染但不可见（不能 display:none，部分手机浏览器会拒绝对其
   调起选择框），由图标按钮经 openFilePicker() 调起 */
.chat-window__file-input {
  position: fixed;
  top: 0;
  left: 0;
  width: 1px;
  height: 1px;
  padding: 0;
  border: 0;
  opacity: 0;
  pointer-events: none;
  z-index: -1;
}

/* 拖拽遮罩：盖满整个聊天区域提示「松手即发」。 */
.chat-window__drop {
  position: absolute;
  inset: 0;
  z-index: 20;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  font-size: 15px;
  color: var(--im-primary);
  background: rgba(64, 158, 255, 0.08);
  border: 2px dashed var(--im-primary);
  border-radius: 8px;

  /* 必须穿透：不写 pointer-events:none，遮罩自己会变成新的 dragenter/dragleave 源，
     提示条会一闪一闪，且鼠标落在遮罩上时反而接不到下面元素的 drop */
  pointer-events: none;
}

/* 语音模式下的「按住说话」：把输入框那一行占满，与微信一致 */
.chat-window__talk {
  width: 100%;
  min-height: 40px;
  flex: 1;
  font-size: 15px;
}

/* 键盘/语音切换：与旁边的图标按钮同高，不抻高工具栏 */
.chat-window__mode-toggle {
  min-height: 32px;
  font-size: 13px;
}

/* 录音遮罩（微信同款三层）：中部波形气泡 / 底部两颗落点胶囊 / 最底松开面板。
   与拖拽遮罩同理——纯展示，不能把手势抢走（pointer-events:none）；overflow:hidden 让面板底角跟窗口圆角裁切 */
.chat-window__talk-mask {
  position: absolute;
  inset: 0;
  z-index: 20;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  color: #ffffff;
  background: rgba(0, 0, 0, 0.55);
  border-radius: 8px;
  pointer-events: none;
}

.chat-window__talk-stage {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 18px;
}

/* 绿色波形气泡：微信发送气泡同款色，下方小尾巴指向松开面板 */
.chat-window__talk-bubble {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-width: 210px;
  padding: 26px 36px 20px;
  border-radius: 16px;
  background: #95ec69;
  color: #1d1d1d;
  box-shadow: 0 10px 28px rgba(0, 0, 0, 0.28);
}

.chat-window__talk-bubble::after {
  content: '';
  position: absolute;
  left: 50%;
  bottom: -9px;
  margin-left: -9px;
  border: 9px solid transparent;
  border-bottom: 0;
  border-top-color: #95ec69;
}

.chat-window__talk-wave {
  display: flex;
  align-items: center;
  gap: 4px;
  height: 30px;
}

.chat-window__talk-bar {
  width: 4px;
  border-radius: 2px;
  background: #3e8e2f;
  transform-origin: center;
  animation: talk-wave 0.8s ease-in-out infinite alternate;
}

@keyframes talk-wave {
  from {
    transform: scaleY(0.3);
  }
  to {
    transform: scaleY(1);
  }
}

.chat-window__talk-seconds {
  font-size: 15px;
  font-weight: 600;
  color: rgba(0, 0, 0, 0.55);
}

.chat-window__talk-tip {
  font-size: 13px;
  opacity: 0.85;
}

/* 两颗落点胶囊：微信里它们是「滑到哪侧哪颗亮」的落指区，所以给足高度（含手指宽度）而不是小圆钮 */
.chat-window__talk-pills {
  flex: none;
  display: flex;
  align-items: stretch;
  justify-content: space-between;
  gap: 16px;
  padding: 0 18px 16px;
}

.chat-window__talk-pill {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 84px;
  border-radius: 42px;
  background: rgba(255, 255, 255, 0.16);
  font-size: 15px;
  transition: background 0.15s, color 0.15s, transform 0.15s;
}

.chat-window__talk-pill.is-active {
  transform: scale(1.03);
  color: #ffffff;
}

/* 取消红 / 转文字绿：与 HoldTalkButton 按钮高亮同两色，遮罩与按钮一处亮一处不矛盾 */
.chat-window__talk-pill--cancel.is-active {
  background: #fa5151;
}

.chat-window__talk-pill--text.is-active {
  background: #07c160;
}

/* 最底松开面板：浅色圆角托底，大字随分区切文案并染该分区色 */
.chat-window__talk-sheet {
  flex: none;
  padding: 22px 0 calc(22px + env(safe-area-inset-bottom, 0px));
  border-radius: 28px 28px 0 0;
  background: linear-gradient(180deg, #f8f8f8, #e8e8e8);
  color: #111111;
  font-size: 19px;
  font-weight: 500;
  text-align: center;
}

.chat-window__talk-sheet.is-cancel {
  color: #fa5151;
}

.chat-window__talk-sheet.is-text {
  color: #07c160;
}

.chat-window__drop-sub {
  font-size: 12px;
  color: var(--im-text-secondary);
}

/* 输入框去掉边框，聊天场景里外层已经有分隔线了 */
.chat-window__input :deep(.el-textarea__inner) {
  box-shadow: none;
  padding: 4px 2px;
}

.chat-window__input :deep(.el-textarea__inner:focus) {
  box-shadow: none;
}

.chat-window__input :deep(.el-input__count) {
  right: 4px;
  bottom: 2px;
  background: transparent;
}

/* ------------------------------ 搜索栏 ------------------------------ */
.chat-window__search {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  flex: none;
  background: var(--im-panel);
  border-bottom: 1px solid var(--im-border);
}

.chat-window__search-results {
  flex: none;
  max-height: 200px;
  overflow-y: auto;
  padding: 8px 12px;
  background: #fafafa;
  border-bottom: 1px solid var(--im-border);
}

.chat-window__search-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--im-text-secondary);
  margin-bottom: 6px;
}

.chat-window__search-item {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 4px 0;
  font-size: 13px;
  border-bottom: 1px solid var(--im-border);
  /* 整行可点：点一下收起面板并跳到那条消息 */
  cursor: pointer;
}

.chat-window__search-item:hover {
  background: var(--im-bg-hover, #f5f7fa);
}

.chat-window__search-item:last-child {
  border-bottom: none;
}

.chat-window__search-sender {
  flex: none;
  font-size: 12px;
  color: var(--im-primary);
  max-width: 80px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-window__search-content {
  flex: 1;
  min-width: 0;
  color: var(--im-text);
  word-break: break-all;
}

.chat-window__search-content :deep(mark) {
  background: #fff3cd;
  padding: 0 2px;
  border-radius: 2px;
}

.chat-window__search-empty {
  padding: 12px 0;
  text-align: center;
  font-size: 12px;
  color: var(--im-text-secondary);
}

/* ------------------------------ 禁言提示 ------------------------------ */
.chat-window__muted-notice {
  padding: 6px 12px;
  font-size: 12px;
  color: #e6a23c;
  background: #fdf6ec;
  border-radius: 4px;
  margin-bottom: 4px;
}

/* ------------------------------ 回复横幅 ------------------------------ */
.chat-window__reply-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  margin-bottom: 4px;
  background: var(--im-bg, #f5f5f5);
  border-left: 3px solid var(--im-primary, #409eff);
  border-radius: 0 4px 4px 0;
}

.chat-window__reply-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.chat-window__reply-label {
  font-size: 12px;
  font-weight: 500;
  color: var(--im-primary, #409eff);
}

.chat-window__reply-content {
  font-size: 12px;
  color: var(--im-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ------------------------------ 待发送附件托盘 ------------------------------ */
/* 一行两栏：左侧卡片一个挨着一个（放不下就横向滚），右侧竖排放「待发送 N / 9」与「清空」 */
.chat-window__tray {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  margin-bottom: 4px;
  padding: 6px 8px;
  background: var(--im-bg, #f5f5f5);
  border-radius: 6px;
}

/* 卡片区占满剩下的宽度；min-width: 0 才能被挤窄（否则 flex 子项最小宽度等于内容宽度，滚不起来） */
.chat-window__tray-list {
  flex: 1;
  min-width: 0;
  display: flex;
  gap: 6px;
  overflow-x: auto;
  padding-bottom: 2px;
}

.chat-window__tray-item {
  position: relative;
  flex: none;
}

/* 图片缩略图：正方形裁切，点开走那个自绘的图片放大弹窗 */
.chat-window__tray-thumb {
  display: block;
  width: 68px;
  height: 68px;
  object-fit: cover;
  border: 1px solid var(--im-border);
  border-radius: 4px;
  background: #fff;
  cursor: zoom-in;
}

/* 语音 / 视频 / 文件：类型图标 + 名字 + 体积，比缩略图宽一点才放得下名字 */
.chat-window__tray-card {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 2px;
  width: 132px;
  height: 68px;
  /* 右上角留给 ✕（34px）：不给这点内边距，名字末尾会被按钮压住 */
  padding: 4px 20px 4px 10px;
  border: 1px solid var(--im-border);
  border-radius: 4px;
  background: var(--im-panel);
  color: var(--im-text-secondary);
}

/* 右侧这一列宽度由内容撑起且不参与压缩（flex: none），所以卡片区不会被名字长短拽得左右跳 */
.chat-window__tray-side {
  flex: none;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  justify-content: flex-end;
  gap: 2px;
  font-size: 12px;
  color: var(--im-text-secondary);
}

.chat-window__tray-name {
  font-size: 12px;
  color: var(--im-text);
}

.chat-window__tray-size {
  font-size: 11px;
  color: var(--im-text-secondary);
}

/* 移除按钮放在卡片内的右上角（必须是卡片内部的正值偏移：列表横向滚动会让溢出的部分被裁掉，
   压到卡片外就成了「叉看得见却少一半」）。默认藏着，鼠标移到这张卡片上才显形。
   两条要一起看：① 隐藏时要同时关掉 pointer-events，否则看不见也能被点到，
   变成「没看到叉却把文件删了」；② 名字列右内边距留出按钮的位置，长名会被 ✕ 挡住 */
.chat-window__tray-item .chat-window__tray-del {
  position: absolute;
  top: 2px;
  right: 2px;
  z-index: 1;
  width: 18px;
  min-width: 18px;
  height: 18px;
  min-height: 18px;
  padding: 0;
  opacity: 0;
  pointer-events: none;
  border-radius: 50%;
  background: rgba(0, 0, 0, 0.45);
  color: #fff;
  transition: opacity 0.15s;
}

.chat-window__tray-item:hover .chat-window__tray-del,
.chat-window__tray-item .chat-window__tray-del:focus-visible {
  opacity: 1;
  pointer-events: auto;
}

.chat-window__tray-item .chat-window__tray-del:hover {
  background: rgba(0, 0, 0, 0.7);
  color: #fff;
}

/* 马赛克按钮常驻可见：之前和 ✕ 一样 hover 才显形，反馈普遍说找不到编辑器入口 */
.chat-window__tray-item .chat-window__tray-mosaic {
  position: absolute;
  top: 2px;
  right: 24px;
  z-index: 1;
  width: 18px;
  min-width: 18px;
  height: 18px;
  min-height: 18px;
  padding: 0;
  opacity: 1;
  pointer-events: auto;
  border-radius: 50%;
  background: rgba(0, 0, 0, 0.45);
  color: #fff;
  transition: opacity 0.15s;
}

.chat-window__tray-item .chat-window__tray-mosaic:hover {
  background: rgba(0, 0, 0, 0.7);
  color: #fff;
}

/* 触屏没得 hover，✕ 一直藏着就是删不掉：这类设备上常显（马赛克按钮已改为全端常显） */
@media (hover: none) {
  .chat-window__tray-item .chat-window__tray-del {
    opacity: 1;
    pointer-events: auto;
  }
}

/* ------------------------------ 跳转高亮 ------------------------------ */
.chat-window__msg--highlight :deep(.bubble__box) {
  animation: quote-flash 1.4s ease-out;
}

@keyframes quote-flash {
  0%, 30% { box-shadow: 0 0 0 3px var(--im-primary, #409eff); }
  100%    { box-shadow: 0 0 0 0 transparent; }
}

/* ------------------------------ @ 提及 ------------------------------ */
.chat-window__mention-list {
  max-height: 200px;
  overflow-y: auto;
}

.chat-window__mention-item {
  padding: 6px 10px;
  font-size: 13px;
  cursor: pointer;
}

.chat-window__mention-item:hover {
  background: #f5f5f5;
}

.chat-window__mention-empty {
  padding: 10px;
  text-align: center;
  font-size: 12px;
  color: var(--im-text-secondary);
}

/* ------------------------------ 转账 / 红包 ------------------------------ */
.chat-window__money-peer {
  font-size: 14px;
  font-weight: 600;
  color: var(--im-text);
}

/* 余额与上下界这类提示放在输入框下方：el-form-item 的内容区是 flex-wrap，给宽 100% 才会换行 */
.chat-window__money-tip {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--im-text-secondary);
}

/* 领取态拉回前先留个高度，不然弹窗会从空的一片突然撑开 */
.chat-window__packet {
  min-height: 120px;
}

.chat-window__packet-greeting {
  font-size: 15px;
  font-weight: 600;
  color: #e6544a;
}

.chat-window__packet-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--im-text-secondary);
}

.chat-window__packet-amount {
  margin-top: 10px;
  font-size: 20px;
  font-weight: 700;
  color: var(--im-text);
}

.chat-window__packet-state {
  margin-top: 2px;
  font-size: 12px;
  color: var(--im-text-secondary);
}

/* 群红包几十人，限高滚动而不是把弹窗顶到屏外 */
.chat-window__packet-records {
  max-height: 180px;
  margin-top: 10px;
  overflow-y: auto;
  border-top: 1px solid var(--im-border, #ebeef5);
}

.chat-window__packet-record {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 0;
  font-size: 13px;
  border-bottom: 1px solid rgba(128, 128, 128, 0.12);
}

.chat-window__packet-seq {
  flex: none;
  width: 20px;
  font-size: 11px;
  color: var(--im-text-secondary);
}

.chat-window__packet-name {
  flex: 1;
  min-width: 0;
}

.chat-window__packet-num {
  flex: none;
  font-weight: 600;
  color: #e6544a;
}

.chat-window__packet-none {
  padding: 12px 0;
  text-align: center;
  font-size: 12px;
  color: var(--im-text-secondary);
}

/* ------------------------------ 常用语面板 ------------------------------ */
.chat-window__quick-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
}

/* 限高 + 滚动：20 条常用语全列出来会把整个聊天区顶满 */
.chat-window__quick-list {
  max-height: 220px;
  overflow-y: auto;
  margin-bottom: 6px;
}

.chat-window__quick-item {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 6px 8px;
  border-radius: 6px;
  font-size: 13px;
  line-height: 1.5;
  cursor: pointer;
  /* 常用语可能是一整段话，不给换行规则就会把面板撑宽 */
  word-break: break-word;
  white-space: pre-wrap;
}

.chat-window__quick-item-text {
  flex: 1;
  min-width: 0;
}

/* 行右侧铅笔：保留「填入输入框」的老能力，直接发送不堵死想补一句的路 */
.chat-window__quick-insert {
  flex: none;
  color: var(--im-text-secondary);
}

.chat-window__quick-item:hover {
  background: rgba(128, 128, 128, 0.14);
}

.chat-window__quick-row {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 2px 4px;
}

.chat-window__quick-text {
  flex: 1;
  min-width: 0;
  font-size: 13px;
  line-height: 1.5;
  word-break: break-word;
  white-space: pre-wrap;
}

.chat-window__quick-empty {
  padding: 12px 6px;
  text-align: center;
  font-size: 12px;
  color: var(--im-text-secondary);
}

.chat-window__quick-draft {
  width: 100%;
  margin-top: 6px;
}

/* ------------------------------ 窄屏 ------------------------------ */
@media (max-width: 768px) {
  .chat-window__back {
    display: inline-flex;
    margin-right: 4px;
  }

  .chat-window__header {
    padding-left: 4px;
  }

  .chat-window__jump {
    right: 12px;
  }

  /* 移动端输入区紧凑布局 */
  .chat-window__input {
    padding: 4px 8px 6px;
  }

  .chat-window__input :deep(.el-textarea__inner) {
    padding: 6px 4px !important;
  }
}
</style>
