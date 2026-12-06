<template>
  <div class="settings im-scroll">
    <div class="settings__inner">
      <header class="settings__head">
        <h2 class="settings__title">设置</h2>
        <div class="settings__head-ops">
          <!-- 12 张卡默认全收，先给一个一键展开的口子：想从头到尾扫一遍的人不该被迫点十二下 -->
          <el-button link type="primary" @click="toggleAllCards">{{ allCardsOpen ? '收起全部' : '展开全部' }}</el-button>
          <el-button link type="primary" :icon="User" @click="router.push({ name: 'profile' })">
            编辑个人信息
          </el-button>
        </div>
      </header>

      <!-- ==================== 一、外观设置 ==================== -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('appearance') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('appearance')" @click="toggleCard('appearance')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('appearance') }"><ArrowRight /></el-icon>
          <span>外观设置</span>
        </button>

        <div class="settings__row">
          <div class="settings__label">
            <span>主题模式</span>
            <span class="settings__desc">浅色 / 深色 / 跟随系统</span>
          </div>
          <el-radio-group v-model="themeMode">
            <el-radio-button value="light">浅色</el-radio-button>
            <el-radio-button value="dark">深色</el-radio-button>
            <el-radio-button value="system">跟随系统</el-radio-button>
          </el-radio-group>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>主题色</span>
            <span class="settings__desc">主色调，影响按钮、链接与选中态</span>
          </div>
          <div class="settings__colors">
            <button
              v-for="c in themeColors"
              :key="c.value"
              type="button"
              class="settings__swatch"
              :class="{ 'settings__swatch--active': themeColor.toLowerCase() === c.value }"
              :style="{ background: c.value }"
              :title="c.label"
              @click="settings.update({ themeColor: c.value })"
            ></button>
            <el-color-picker v-model="themeColor" size="small" />
          </div>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>全局字号</span>
            <span class="settings__desc">{{ globalFontPx }}px</span>
          </div>
          <el-slider v-model="globalFontPx" :min="8" :max="22" :step="1" class="settings__slider" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>气泡字号</span>
            <span class="settings__desc">{{ bubbleFontPx }}px</span>
          </div>
          <el-slider v-model="bubbleFontPx" :min="8" :max="22" :step="1" class="settings__slider" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>字体种类</span>
            <span class="settings__desc">全局字体族</span>
          </div>
          <el-select v-model="fontFamily" style="width: 200px">
            <el-option v-for="f in fontFamilies" :key="f.value" :label="f.label" :value="f.value" />
          </el-select>
        </div>

        <div class="settings__row settings__row--stack">
          <div class="settings__label">
            <span>聊天背景</span>
            <span class="settings__desc">默认底色 / 纯色 / 自定义图片</span>
          </div>
          <div class="settings__bg">
            <el-radio-group v-model="chatBgType" @change="onBgTypeChange">
              <el-radio-button value="default">默认</el-radio-button>
              <el-radio-button value="color">纯色</el-radio-button>
              <el-radio-button value="image">自定义图片</el-radio-button>
            </el-radio-group>
            <el-color-picker
              v-if="chatBgType === 'color'"
              v-model="chatBgValue"
              size="small"
            />
            <template v-if="chatBgType === 'image'">
              <el-button size="small" :icon="Picture" @click="openFilePicker(bgInputRef)">选择图片</el-button>
              <el-button v-if="chatBgValue" size="small" link type="danger" @click="settings.clearChatBackground()">
                清除
              </el-button>
              <span v-if="chatBgValue" class="settings__opacity">
                不透明度
                <el-slider v-model="chatBgOpacity" :min="10" :max="100" :step="5" size="small" style="width: 120px; display: inline-flex; vertical-align: middle; margin-left: 8px" />
                {{ chatBgOpacity }}%
              </span>
            </template>
            <input ref="bgInputRef" type="file" accept="image/*" class="settings__file" @change="onBgPicked" />
          </div>
          <div class="settings__preview" :style="previewStyle">
            <span class="settings__preview-bubble settings__preview-bubble--other">对方消息</span>
            <span class="settings__preview-bubble settings__preview-bubble--self">我的消息</span>
          </div>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>会话列表宽度</span>
            <span class="settings__desc">{{ listWidth }} px</span>
          </div>
          <el-slider v-model="listWidth" :min="220" :max="460" :step="10" class="settings__slider" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>头像大小</span>
            <span class="settings__desc">会话列表中的头像尺寸</span>
          </div>
          <el-radio-group v-model="avatarSize">
            <el-radio-button value="small">小</el-radio-button>
            <el-radio-button value="medium">中</el-radio-button>
            <el-radio-button value="large">大</el-radio-button>
          </el-radio-group>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>消息气泡样式</span>
            <span class="settings__desc">圆角带尖角 / 简约直角</span>
          </div>
          <el-radio-group v-model="bubbleStyle">
            <el-radio-button value="rounded">圆角</el-radio-button>
            <el-radio-button value="simple">简约</el-radio-button>
          </el-radio-group>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>气泡颜色</span>
            <span class="settings__desc">我方 / 对方气泡底色</span>
          </div>
          <div class="settings__colors">
            <span class="settings__color-label">我方</span>
            <el-color-picker v-model="bubbleColorSelf" size="small" />
            <span class="settings__color-label">对方</span>
            <el-color-picker v-model="bubbleColorOther" size="small" />
          </div>
        </div>
      </section>

      <!-- ==================== 二、消息行为设置 ==================== -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('message') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('message')" @click="toggleCard('message')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('message') }"><ArrowRight /></el-icon>
          <span>消息行为</span>
        </button>

        <div class="settings__row">
          <div class="settings__label">
            <span>发送快捷键</span>
            <span class="settings__desc">另一组合键用于换行</span>
          </div>
          <el-radio-group v-model="sendKey">
            <el-radio-button value="enter">Enter 发送</el-radio-button>
            <el-radio-button value="ctrlEnter">Ctrl+Enter 发送</el-radio-button>
          </el-radio-group>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>自动加载历史消息</span>
            <span class="settings__desc">滚动到顶部时自动加载更早的消息</span>
          </div>
          <el-switch v-model="autoLoadHistory" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>消息预览</span>
            <span class="settings__desc">会话列表展示最新一条消息摘要</span>
          </div>
          <el-switch v-model="showPreview" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>时间戳显示</span>
            <span class="settings__desc">在消息流中显示时间分隔线</span>
          </div>
          <el-switch v-model="showTimestamp" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>显示已读回执</span>
            <span class="settings__desc">单聊中显示「已送达 / 已读」标记</span>
          </div>
          <el-switch v-model="showReadReceipt" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>图片预览</span>
            <span class="settings__desc">点击图片自动放大预览</span>
          </div>
          <el-switch v-model="imagePreview" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>自动播放</span>
            <span class="settings__desc">视频消息自动预加载以便播放</span>
          </div>
          <el-switch v-model="autoPlay" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>直播默认清晰度</span>
            <span class="settings__desc">进直播间时的默认档位，直播间右上角随时可改；本场没铺到的档位会置灰并自动回落</span>
          </div>
          <el-select v-model="liveQuality" style="width: 140px">
            <el-option label="自动" value="auto" />
            <el-option label="480p" value="480" />
            <el-option label="720p" value="720" />
            <el-option label="1080p" value="1080" />
            <el-option label="1440p" value="1440" />
          </el-select>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>位置消息默认地图</span>
            <span class="settings__desc">点聊天里的位置卡片时用哪家地图打开；选「每次询问」则每次都弹选择框（聊天窗里勾「记住我的选择」会写到这里）</span>
          </div>
          <el-select v-model="mapProvider" style="width: 140px">
            <el-option label="每次询问" value="" />
            <el-option v-for="item in MAP_PROVIDERS" :key="item.key" :label="item.label" :value="item.key" />
          </el-select>
        </div>
      </section>

      <!-- ==================== 三、消息提醒 ==================== -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('notify') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('notify')" @click="toggleCard('notify')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('notify') }"><ArrowRight /></el-icon>
          <span>消息提醒</span>
        </button>
        <div class="settings__notice">
          这一组只管这台设备要不要提醒，与单个会话的「免打扰」是两个层面（免打扰优先，但被 @ 我会打破它）。
          桌面客户端的系统通知由主进程弹，不受浏览器授权约束；纯浏览器需要用户先授权，而且
          http://局域网IP 这类非安全上下文里浏览器根本不给权限，这时自动降级为「提示音 + 标签页标题与图标角标」。
          ★ 手机浏览器没有后台常驻通道，页面一关就收不到提醒，这条限制绕不过去（要稳定接收得用桌面客户端或 App 推送）。
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>消息提醒</span>
            <span class="settings__desc">总开关：关掉后不出声也不弹通知，未读角标照常更新</span>
          </div>
          <el-switch v-model="notifyEnabled" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>提示音</span>
            <span class="settings__desc">新消息到一声短提示，由浏览器现合成，不加载音频文件</span>
          </div>
          <el-switch v-model="notifySound" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>试听一声</span>
            <span class="settings__desc">没声音通常是浏览器自动播放策略拦住了（本页还没点过），再点一次试试</span>
          </div>
          <el-button size="small" @click="onTestChime">试听</el-button>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>系统桌面通知</span>
            <span class="settings__desc">页面在后台/最小化时弹一条系统通知，点击直接跳到那个会话</span>
          </div>
          <el-switch v-model="notifyDesktop" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>通知权限</span>
            <span class="settings__desc">{{ notifyPermissionText }}</span>
          </div>
          <el-button v-if="canAskNotifyPermission" size="small" @click="onAskNotifyPermission">允许通知</el-button>
          <el-tag v-else size="small" :type="notifyPermissionTag" effect="plain">{{ notifyPermissionLabel }}</el-tag>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>断线时轮询未读数</span>
            <span class="settings__desc">实时连接断开后每 15 秒只问一次未读总数（不拉正文），多出来了补一条提醒</span>
          </div>
          <el-switch v-model="notifyUnreadPoll" />
        </div>
      </section>

      <!-- ==================== 四、隐私与安全 ==================== -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('privacy') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('privacy')" @click="toggleCard('privacy')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('privacy') }"><ArrowRight /></el-icon>
          <span>隐私与安全</span>
        </button>

        <div class="settings__row">
          <div class="settings__label">
            <span>聊天界面水印</span>
            <span class="settings__desc">开启后在当前账号的聊天区叠加账号信息，防截图泄露（仅当前设备生效）</span>
          </div>
          <el-switch v-model="chatWatermark" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>预览时禁止下载</span>
            <span class="settings__desc">开启后文件预览弹窗不再提供“另存为”，只能在线查看（仅当前设备生效）</span>
          </div>
          <el-switch v-model="previewNoDownload" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>多端信息共享</span>
            <span class="settings__desc">开启后自己在某台设备上发的消息会实时显示在其它登录端（手机/PC/浏览器）；关闭后其它端不实时上屏，拉取历史仍可见（仅当前设备生效）</span>
          </div>
          <el-switch v-model="shareMultiDevice" />
        </div>
      </section>

      <!-- ==================== 五、钱包与积分 ====================
           站内积分不涉真实货币：充值走后端模拟支付桩（D1 降级模式），所以文案里必须留着
           「模拟」两个字，不能让人以为真付了钱。额度上下界与签到赠送额一律读服务端下发的
           配置（GET /wallet），前端不另写一套数字——两边漂移就会出现「前端能提交、后端拒收」。
           钱包被平台关掉时不整块隐藏：余额与流水仍是用户的数据，藏起来等于不让人查账；
           只把两个会动钱的按钮禁用，并留一句说明。 -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('wallet') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('wallet')" @click="toggleCard('wallet')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('wallet') }"><ArrowRight /></el-icon>
          <span>钱包与积分</span>
        </button>

        <div v-if="!wallet.loaded" class="settings__notice">正在读取钱包信息…</div>
        <div v-else-if="!wallet.enabled" class="settings__notice">
          钱包功能当前已由平台关闭，充值与签到暂停；余额和历史积分明细仍可在这里查看，恢复后接着用。
        </div>
        <div v-else class="settings__notice">
          积分是站内虚拟值，<b>不涉真实货币、不可提现、不支持反向兑换人民币</b>；充值本轮走模拟支付，点了就到账，不会产生任何真实扣款。
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>当前积分</span>
            <span class="settings__desc">送礼、付费入场、转账与红包都从这里扣；发出去的红包没人领会在到期后自动退回</span>
          </div>
          <div class="settings__bg">
            <span class="settings__points">{{ wallet.balance }}</span>
            <el-button link type="primary" :icon="Refresh" @click="loadWallet">刷新</el-button>
          </div>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>每日签到</span>
            <span class="settings__desc">每天赠送 {{ wallet.checkinBonus }} 积分，按自然日去重（今天签过再点服务端会拒）</span>
          </div>
          <el-button
            type="primary"
            plain
            :loading="wallet.checking"
            :disabled="!wallet.enabled || wallet.signedToday"
            @click="onCheckin"
          >
            {{ wallet.signedToday ? '今日已签到' : '签到' }}
          </el-button>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>充值积分（模拟）</span>
            <span class="settings__desc">单笔 {{ wallet.rechargeMin }} ~ {{ wallet.rechargeMax }} 积分，上下界由服务端配置给出；限流每分钟 10 次</span>
          </div>
          <div class="settings__bg">
            <el-input-number
              v-model="rechargeAmount"
              :min="wallet.rechargeMin"
              :max="wallet.rechargeMax"
              :step="100"
              size="small"
              style="width: 150px"
            />
            <el-button
              v-for="n in rechargeQuick"
              :key="n"
              size="small"
              :disabled="!wallet.enabled"
              @click="rechargeAmount = n"
            >
              {{ n }}
            </el-button>
            <el-button
              type="primary"
              :loading="wallet.recharging"
              :disabled="!wallet.enabled"
              @click="onRecharge"
            >
              充值
            </el-button>
          </div>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>AI 面试计费</span>
            <span class="settings__desc">{{ aiChargeText }}</span>
          </div>
          <el-button link type="primary" @click="loadAiCharge">刷新</el-button>
        </div>

        <div class="settings__row settings__row--stack">
          <div class="settings__label">
            <span>AI 充值套餐</span>
            <span class="settings__desc">面试按积分扣，选套餐模拟支付后按「到账」立即加到余额；价格与积分均可后台调整</span>
          </div>
          <div v-if="packages.loading" class="settings__notice">正在读取充值套餐…</div>
          <div v-else-if="!packages.items.length" class="settings__desc">暂无可购买的套餐，可改用上方「充值积分（模拟）」直接充值</div>
          <div v-else class="settings__packages">
            <div v-for="pkg in packages.items" :key="pkg.id" class="settings__package">
              <span v-if="pkg.tag" class="settings__package-tag">{{ pkg.tag }}</span>
              <div class="settings__package-name">{{ pkg.name }}</div>
              <div class="settings__package-points">
                {{ pkg.total }} 积分<span v-if="Number(pkg.bonus) > 0">（含赠送 {{ pkg.bonus }}）</span>
              </div>
              <div class="settings__package-price">¥{{ (Number(pkg.price) / 100).toFixed(2) }}</div>
              <el-button
                type="primary"
                size="small"
                plain
                :loading="pkg.id === packages.buyingId"
                :disabled="!wallet.enabled"
                @click="onBuyPackage(pkg)"
              >
                立即购买
              </el-button>
            </div>
          </div>
        </div>

        <div class="settings__row settings__row--stack">
          <div class="settings__label">
            <span>积分明细</span>
            <span class="settings__desc">账本只增不改，共 {{ tx.total }} 条；按发生时间倒序，一次加载 {{ tx.size }} 条</span>
          </div>
          <div class="settings__bg">
            <el-select v-model="tx.type" placeholder="全部类型" clearable size="small" style="width: 140px" @change="loadTx(true)">
              <el-option v-for="item in TX_TYPES" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
            <el-button size="small" :icon="Refresh" :loading="tx.loading" @click="loadTx(true)">刷新</el-button>
          </div>

          <div v-if="tx.rows.length" class="settings__tx">
            <div v-for="item in tx.rows" :key="item.txId" class="settings__tx-row">
              <div class="settings__tx-main">
                <span class="settings__tx-name">{{ txTypeLabel(item.type) }}</span>
                <span class="settings__tx-amount" :class="item.amount < 0 ? 'is-out' : 'is-in'">
                  {{ item.amount < 0 ? '' : '+' }}{{ item.amount }}
                </span>
              </div>
              <div class="settings__tx-sub">
                <span class="settings__tx-remark">{{ item.remark || txTypeLabel(item.type) }}</span>
                <span>{{ formatDateTime(item.createTime) }} · 余额 {{ item.balanceAfter }}</span>
              </div>
            </div>
            <el-button
              v-if="tx.rows.length < tx.total"
              link
              type="primary"
              :loading="tx.loading"
              @click="loadTx(false)"
            >
              加载更多
            </el-button>
          </div>
          <div v-else-if="!tx.loading" class="settings__desc">还没有积分变动记录（充值、签到、送礼或转账后这里才会有行）</div>
        </div>
      </section>

      <!-- ==================== 六、远程控制录屏审计 ==================== -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('remote') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('remote')" @click="toggleCard('remote')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('remote') }"><ArrowRight /></el-icon>
          <span>远程控制录屏审计</span>
        </button>
        <div class="settings__notice">
          仅桌面端提供：录屏要把视频写进本机指定目录，浏览器既没有这个权限，也不应在用户不知情下落地录像文件，
          因此 Web 端整体关闭该功能。录制范围只有远控画面本身，不含本端的工具栏与聊天窗口；
          录制前请确认已取得被控方同意。
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>
              会话录屏
              <el-tag v-if="!recordAvailable" size="small" type="info" effect="plain">需桌面版</el-tag>
            </span>
            <span class="settings__desc">开启后每次发起远程控制都会录像留档，会话结束自动落盘（约 15 MB/分钟）</span>
          </div>
          <el-switch v-model="remoteRecordEnabled" :disabled="!recordAvailable" />
        </div>

        <div class="settings__row settings__row--stack">
          <div class="settings__label">
            <span>存储位置</span>
            <span class="settings__desc">{{ recordDirText }}</span>
          </div>
          <div class="settings__bg">
            <el-input
              class="settings__dir"
              :model-value="remoteRecordDir"
              :placeholder="recordDirPlaceholder"
              readonly
              :disabled="!recordAvailable"
            />
            <el-button :icon="FolderOpened" :disabled="!recordAvailable" @click="onPickRecordDir">选择目录</el-button>
            <el-button :disabled="!recordAvailable" @click="onOpenRecordDir">打开目录</el-button>
            <el-button
              link
              type="primary"
              :disabled="!recordAvailable || !remoteRecordDir"
              @click="onResetRecordDir"
            >
              恢复默认
            </el-button>
          </div>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>附带操作审计</span>
            <span class="settings__desc">在录像旁写一份同名 .json，记录会话双方、时长与本次会话的全部操作审计事件</span>
          </div>
          <el-switch v-model="remoteRecordAudit" :disabled="!recordAvailable" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>
              直播录制
              <el-tag v-if="!recordAvailable" size="small" type="info" effect="plain">需桌面版</el-tag>
            </span>
            <span class="settings__desc">开启后直播播放页显示“录制”按钮，手动录制并保存到本地</span>
          </div>
          <el-switch v-model="liveRecordEnabled" :disabled="!recordAvailable" />
        </div>

        <div class="settings__row" v-if="liveRecordEnabled">
          <div class="settings__label">
            <span>直播录制目录</span>
            <span class="settings__desc">{{ liveRecordDir || '默认（与远控录屏同目录）' }}</span>
          </div>
          <div class="settings__bg">
            <el-input class="settings__dir" :model-value="liveRecordDir" placeholder="默认目录" readonly :disabled="!recordAvailable" />
            <el-button :icon="FolderOpened" :disabled="!recordAvailable" @click="onPickLiveRecordDir">选择目录</el-button>
          </div>
        </div>
      </section>

      <!-- ==================== 七、本地缓存 ==================== -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('cache') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('cache')" @click="toggleCard('cache')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('cache') }"><ArrowRight /></el-icon>
          <span>本地缓存</span>
        </button>
        <div class="settings__notice">
          本地缓存不是云端备份：清理浏览器数据 / 卸载客户端 / 换设备后缓存即丢失，
          可随时重新登录由服务端按需补齐历史；重要记录请用下方「导出」自行备份。
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>存储占用</span>
            <span class="settings__desc">{{ cacheUsageText }}</span>
          </div>
          <el-button link type="primary" :icon="Refresh" @click="loadCacheStats">刷新</el-button>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>媒体缓存</span>
            <span class="settings__desc">本地缓存图片/视频/文件，减少重复网络请求；关闭后每次都从服务端重新拉取</span>
          </div>
          <el-switch v-model="mediaCacheEnabled" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>媒体缓存上限</span>
            <span class="settings__desc">超出上限时自动淘汰最久未访问的媒体（消息记录不受影响）；0 为不限制</span>
          </div>
          <el-slider
            v-model="mediaCacheMaxMb"
            :min="0"
            :max="2048"
            :step="64"
            :format-tooltip="(v) => (v === 0 ? '不限制' : v + ' MB')"
            class="settings__slider"
          />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>清除媒体缓存</span>
            <span class="settings__desc">只删本地文件/视频缓存，服务端原件不受影响，下次浏览重新拉取</span>
          </div>
          <el-button size="small" @click="onClearMedia">立即清除</el-button>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>清除消息缓存</span>
            <span class="settings__desc">删除本地消息库与离线缓存；断网待发送队列会保留，直到发送完成</span>
          </div>
          <el-button size="small" type="danger" plain @click="onClearMessages">立即清除</el-button>
        </div>
      </section>

      <!-- ==================== 八、桌面端设置（仅 Electron） ==================== -->
      <section v-if="isDesktop" class="settings__card" :class="{ 'is-collapsed': !isCardOpen('desktop') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('desktop')" @click="toggleCard('desktop')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('desktop') }"><ArrowRight /></el-icon>
          <span>桌面端设置</span>
        </button>

        <div class="settings__row">
          <div class="settings__label">
            <span>文件下载路径</span>
            <span class="settings__desc">{{ downloadDir || '每次询问保存位置' }}</span>
          </div>
          <div class="settings__bg">
            <el-button size="small" @click="pickDownloadDir">选择目录</el-button>
            <el-button v-if="downloadDir" size="small" link type="danger" @click="downloadDir = ''">清除</el-button>
          </div>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>网络代理</span>
            <span class="settings__desc">开启后所有请求走代理（格式 http://host:port 或 socks5://host:port）</span>
          </div>
          <div class="settings__bg">
            <el-switch v-model="proxyEnabled" />
            <el-input v-if="proxyEnabled" v-model="proxyUrl" placeholder="http://127.0.0.1:7890" style="width: 220px; margin-left: 10px" size="small" />
          </div>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>全局快捷键：最小化</span>
            <span class="settings__desc">{{ shortcutMinimize || '未设置' }}</span>
          </div>
          <el-input v-model="shortcutMinimize" placeholder="按下组合键" size="small" style="width: 180px" @keydown.capture="captureShortcut($event, 'shortcutMinimize')" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>全局快捷键：窗口置顶</span>
            <span class="settings__desc">{{ shortcutAlwaysOnTop || '未设置' }}</span>
          </div>
          <el-input v-model="shortcutAlwaysOnTop" placeholder="按下组合键" size="small" style="width: 180px" @keydown.capture="captureShortcut($event, 'shortcutAlwaysOnTop')" />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>全局快捷键：显示/隐藏</span>
            <span class="settings__desc">{{ shortcutToggleVisible || '未设置' }}</span>
          </div>
          <el-input v-model="shortcutToggleVisible" placeholder="按下组合键" size="small" style="width: 180px" @keydown.capture="captureShortcut($event, 'shortcutToggleVisible')" />
        </div>
      </section>

      <!-- ==================== 九、高级设置 ==================== -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('advanced') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('advanced')" @click="toggleCard('advanced')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('advanced') }"><ArrowRight /></el-icon>
          <span>高级设置</span>
        </button>

        <div class="settings__row">
          <div class="settings__label">
            <span>前端调试日志</span>
            <span class="settings__desc">开启后桌面端在右上角浮层实时显示连接与消息日志（可拖拽，关闭浮层时导出为文件并自动复制到剪贴板）；Web 端输出到浏览器控制台</span>
          </div>
          <el-switch v-model="debugLog" />
        </div>

        <div class="settings__row settings__row--stack">
          <div class="settings__label">
            <span>数据备份</span>
            <span class="settings__desc">导出当前已在本地加载的聊天记录为 JSON 文件</span>
          </div>
          <div class="settings__bg">
            <el-button :icon="Download" @click="exportChatRecords">导出本地聊天记录</el-button>
            <span class="settings__desc">导出本地库已缓存的全部消息，仅下载到本机磁盘，不会上传云端</span>
          </div>
        </div>

        <div class="settings__row settings__row--stack">
          <div class="settings__label">
            <span>导出云端完整记录（合规备份 / 迁移）</span>
            <span class="settings__desc">从服务端拉取全部会话的完整消息历史（非仅本地已加载部分）导出为 JSON / CSV；服务端单次上限 20000 条/会话</span>
          </div>
          <div class="settings__bg">
            <el-button :icon="Download" :loading="cloudExporting" @click="exportCloudRecords('json')">导出 JSON</el-button>
            <el-button :icon="Download" :loading="cloudExporting" @click="exportCloudRecords('csv')">导出 CSV</el-button>
          </div>
        </div>

        <!-- 后端地址（仅桌面端）：登录页那个「开发调试」入口的同一套弹窗，登录后也要能改——
             换环境（测试机 → 正式机）往往是登进去之后才想到的事。
             放在那三行「需桌面版」占位之前，是因为这一项在桌面版是**真能用**的。 -->
        <div v-if="canServerDebug" class="settings__row">
          <div class="settings__label">
            <span>后端地址 <el-tag size="small" :type="serverTagType" effect="plain">{{ serverSourceText }}</el-tag></span>
            <span class="settings__desc">桌面端从本地文件加载页面，没有同源代理，HTTP 与 WebSocket 都发往这里；保存后页面自动重载生效，不必重启程序（Web 部署走同源，无此项）</span>
          </div>
          <div class="settings__bg">
            <span class="settings__desc">{{ serverBaseText }}</span>
            <el-button :icon="Tools" @click="serverDebugVisible = true">修改 / 测试连接</el-button>
          </div>
        </div>

        <!-- 桌面端专属：当前为纯 Web，无法落地，保留入口但禁用并标注 -->
        <div class="settings__row">
          <div class="settings__label">
            <span>文件下载路径 <el-tag size="small" type="info" effect="plain">需桌面版</el-tag></span>
            <span class="settings__desc">浏览器接管下载位置，Web 端无法自定义保存目录；Electron 版另存为对话框可选路径</span>
          </div>
          <el-input class="settings__disabled" placeholder="集成 Tauri / Electron 后可用" disabled />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>网络代理 <el-tag size="small" type="info" effect="plain">需桌面版</el-tag></span>
            <span class="settings__desc">Web 端无权修改系统代理设置</span>
          </div>
          <el-input class="settings__disabled" placeholder="集成桌面壳后可用" disabled />
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>全局快捷键 <el-tag size="small" type="info" effect="plain">需桌面版</el-tag></span>
            <span class="settings__desc">唤起 IM 窗口需要系统级权限，Web 端仅支持应用内快捷键</span>
          </div>
          <el-input class="settings__disabled" placeholder="集成桌面壳后可用" disabled />
        </div>
      </section>

      <!-- ==================== 十、账号 ==================== -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('account') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('account')" @click="toggleCard('account')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('account') }"><ArrowRight /></el-icon>
          <span>账号</span>
        </button>
        <div class="settings__row">
          <div class="settings__label">
            <span>退出登录</span>
            <span class="settings__desc">侧边栏的退出入口已让位给直播，退出统一收在这里与「个人信息」页</span>
          </div>
          <el-button type="danger" plain :icon="SwitchButton" @click="onLogout">退出登录</el-button>
        </div>

        <div class="settings__row">
          <div class="settings__label">
            <span>注销账号</span>
            <span class="settings__desc">合规（GDPR/个保法）要求的销号：验证登录密码后匿名化并删除本人资料，级联清除好友关系、会话成员、群组与消息行为数据，历史消息按去标识化处理。此操作不可逆，须输入登录密码确认</span>
          </div>
          <el-button type="danger" :icon="DeleteFilled" @click="onCancelAccount">注销账号</el-button>
        </div>
      </section>

      <!-- ==================== 十一、意见反馈 ====================
           给用户一个「有话想说」的正式入口：类型码表由服务端给出（前端不自造串），
           正文入库前 trim、空串拒收。提交端点登录即可达、按用户限流，不设权限点——
           加权限点等于把大多数用户挡在门外，与功能初衷相反。 -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('feedback') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('feedback')" @click="toggleCard('feedback')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('feedback') }"><ArrowRight /></el-icon>
          <span>意见反馈</span>
        </button>

        <el-form
          ref="feedbackFormRef"
          :model="feedbackForm"
          :rules="feedbackRules"
          label-position="top"
          class="settings__feedback"
          @submit.prevent
        >
          <el-form-item label="反馈类型" prop="type">
            <el-radio-group v-model="feedbackForm.type">
              <el-radio-button v-for="t in feedbackTypes" :key="t.code" :value="t.code">
                {{ t.name }}
              </el-radio-button>
            </el-radio-group>
          </el-form-item>

          <el-form-item label="反馈内容" prop="content">
            <el-input
              v-model="feedbackForm.content"
              type="textarea"
              :rows="4"
              maxlength="1000"
              show-word-limit
              resize="none"
              placeholder="把你遇到的问题或建议告诉我们，尽量说清出现的场景与步骤"
            />
          </el-form-item>

          <el-form-item label="联系方式（选填）" prop="contact">
            <el-input
              v-model="feedbackForm.contact"
              maxlength="64"
              placeholder="愿意被回访时才填，如手机号 / 邮箱"
              style="max-width: 320px"
            />
          </el-form-item>

          <el-form-item>
            <el-button
              type="primary"
              :icon="Promotion"
              :loading="feedbackSubmitting"
              @click="onSubmitFeedback"
            >
              提交反馈
            </el-button>
            <span class="settings__desc settings__feedback-tip">提交后由后台处理，处理结果可能通过你留下的联系方式回访</span>
          </el-form-item>
        </el-form>
      </section>

      <!-- ==================== 十二、法律与隐私 ====================
           合规要求的「便捷入口」：个保法与各类应用商店审核都要在应用内能随时看到
           隐私政策与用户协议，不能只藏在注册页那一个勾选框里（人注册完就不再看第二眼）。
           链接开在新的公示页而不是站内弹窗：那份文本要能打印、能收藏、能发给别人。 -->
      <section class="settings__card" :class="{ 'is-collapsed': !isCardOpen('legal') }">
        <button type="button" class="settings__card-title" :aria-expanded="isCardOpen('legal')" @click="toggleCard('legal')">
          <el-icon class="settings__caret" :class="{ 'is-open': isCardOpen('legal') }"><ArrowRight /></el-icon>
          <span>法律与隐私</span>
        </button>

        <div v-for="item in agreement.list" :key="item.code" class="settings__row">
          <div class="settings__label">
            <span>
              {{ item.codeName }}
              <el-tag v-if="item.required === false" size="small" type="info" effect="plain">可选</el-tag>
            </span>
            <span class="settings__desc">
              第 {{ item.version }} 版{{ formatEffective(item.effectiveTime) }}
              <template v-if="item.summary">｜{{ item.summary }}</template>
            </span>
          </div>
          <router-link :to="{ name: 'legal', params: { code: item.code } }" target="_blank">
            <el-button plain>查看全文</el-button>
          </router-link>
        </div>

        <div v-if="!agreement.list.length" class="settings__row">
          <div class="settings__label">
            <span>法律文本</span>
            <span class="settings__desc">暂无已发布的条款文本（后端未执行 sql/migration_agreement.sql）</span>
          </div>
        </div>
      </section>

      <div class="settings__footer">
        <el-button :icon="RefreshLeft" @click="onReset">恢复默认设置</el-button>
      </div>
    </div>

    <ServerDebugDialog v-model="serverDebugVisible" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowRight, Download, FolderOpened, Picture, Refresh, RefreshLeft, SwitchButton, Tools, User, DeleteFilled, Promotion } from '@element-plus/icons-vue'
import ServerDebugDialog from '@/components/ServerDebugDialog.vue'
import { canDebug, sourceLabel, sourceTagType } from '@/utils/servercfg'
import { getServerBridge } from '@/utils/serverBridge'
import { serverBaseInfo } from '@/utils/env'
import { signOut } from '@/stores'
import { useSettingsStore, THEME_COLORS, FONT_FAMILIES } from '@/stores/settings'
import { MAP_PROVIDERS } from '@/utils/geo'
import { useChatStore } from '@/stores/chat'
import { useConversationStore } from '@/stores/conversation'
import { useAgreementStore } from '@/stores/agreement'
import { dbStats, dbClearAllMessages, dbExportAll, localDbEnabled } from '@/utils/localdb'
import { mediaCacheStats, mediaCacheClear } from '@/utils/medacache'
import { clearMediaCache } from '@/utils/media'
import { openFilePicker } from '@/utils/picker'
import { fetchDefaultRecordDir, openRecordDir, pickRecordDir, recordSupported } from '@/utils/recorder'
import { exportConversationMessages } from '@/api/message'
import { cancelAccount } from '@/api/user'
import { submitFeedback } from '@/api/feedback'
import { fetchWallet, fetchWalletTx, checkin as checkinApi, recharge as rechargeApi, fetchPackages, buyPackage } from '@/api/wallet'
import { fetchInterviewStatus } from '@/api/ai'
import { formatDateTime } from '@/utils/format'
import { notifyCapability, requestNotifyPermission, previewChime } from '@/utils/notify'

defineOptions({ name: 'Settings' })

/* ------------------------------ 后端地址（原生壳） ------------------------------ */

// 从 env.js 的统一口径同步读：Electron 是主进程注入值、Tauri / 安卓是 覆盖>回落>编译期默认，Web 同源为空：
// 这一行要显的就是「当前页面实际在用哪个地址」，serverBase() 本身就是权威
const injectedServer = serverBaseInfo()
const serverDebugVisible = ref(false)
const canServerDebug = computed(() => canDebug(getServerBridge()))
const serverBaseText = computed(() => injectedServer.baseUrl || '同源（Web 部署，由 Nginx / vite 转发）')
const serverSourceText = computed(() => (injectedServer.source ? sourceLabel(injectedServer.source) : '同源'))
const serverTagType = computed(() => sourceTagType(injectedServer.source))

const router = useRouter()
const settings = useSettingsStore()
const chat = useChatStore()
const conversations = useConversationStore()
const agreement = useAgreementStore()

/** 「2026-11-01 00:00:00」→「｜2026-11-01 起生效」；没给时间就不拼这一句，不留一个光秃秃的分隔符 */
function formatEffective(value) {
  const day = String(value || '').replace('T', ' ').slice(0, 10)
  return day ? `｜${day} 起生效` : ''
}

const themeColors = THEME_COLORS
const fontFamilies = FONT_FAMILIES

/* ------------------------------ 卡片折叠 ------------------------------ */

/**
 * 12 张设置卡片的折叠状态，默认全部收起。
 *
 * 展开的那几张记在 sessionStorage 而不是 localStorage：「默认折叠」说的是新一次进入时的
 * 初始态，会话级存储刚好既能撑住站内来回切栏目与刷新，又不会把上次关标签前展开的卡片
 * 当成这一次的开页状态。
 *
 * 存的是「展开集合」而不是「折叠集合」：将来再加一张卡片，它天然落在默认折叠那一侧，
 * 不必先往这份表里补一条。
 */
const CARD_OPEN_KEY = 'im-settings-card-open'
const CARD_KEYS = [
  'appearance',
  'message',
  'notify',
  'privacy',
  'wallet',
  'remote',
  'cache',
  'desktop',
  'advanced',
  'account',
  'feedback',
  'legal'
]

function readOpenCards() {
  try {
    const raw = sessionStorage.getItem(CARD_OPEN_KEY)
    return new Set(raw ? JSON.parse(raw) : [])
  } catch {
    // 无痕模式下访问 storage 会直接抛：折叠只是观感功能，不该把整页设置带崩
    return new Set()
  }
}

const openCards = ref(readOpenCards())

function isCardOpen(key) {
  return openCards.value.has(key)
}

function writeOpenCards(set) {
  try {
    sessionStorage.setItem(CARD_OPEN_KEY, JSON.stringify([...set]))
  } catch {
    // 存不下就算了，本次会话内的折叠照常可用
  }
}

function toggleCard(key) {
  const next = new Set(openCards.value)
  if (next.has(key)) {
    next.delete(key)
  } else {
    next.add(key)
  }
  openCards.value = next
  writeOpenCards(next)
}

// 桌面端那张卡在 Web 下整块不渲染，但仍占一个键位：展开全部时一并记上，不影响渲染
const allCardsOpen = computed(() => CARD_KEYS.every((key) => openCards.value.has(key)))

function toggleAllCards() {
  const next = allCardsOpen.value ? new Set() : new Set(CARD_KEYS)
  openCards.value = next
  writeOpenCards(next)
}

/** 背景图以 data URL 存进 localStorage，过大易撞配额，这里限 2MB */
const MAX_BG_BYTES = 2 * 1024 * 1024

/**
 * 为每个设置项生成一个双向 computed：读走 store，写走 store.update（内部会持久化 + 应用）。
 * 这样模板里能直接用 v-model，而不必为每个控件手写 :model-value + @change。
 */
function setting(key) {
  return computed({
    get: () => settings[key],
    set: (value) => settings.update({ [key]: value })
  })
}

const themeMode = setting('themeMode')
const themeColor = setting('themeColor')
const fontSize = setting('fontSize')
const globalFontPx = setting('globalFontPx')
const bubbleFontPx = setting('bubbleFontPx')
const fontFamily = setting('fontFamily')
const chatBgType = setting('chatBgType')
const chatBgValue = setting('chatBgValue')
const chatBgOpacity = setting('chatBgOpacity')
const listWidth = setting('listWidth')
const avatarSize = setting('avatarSize')
const bubbleStyle = setting('bubbleStyle')
const bubbleColorSelf = setting('bubbleColorSelf')
const bubbleColorOther = setting('bubbleColorOther')
const sendKey = setting('sendKey')
const autoLoadHistory = setting('autoLoadHistory')
const showPreview = setting('showPreview')
const showTimestamp = setting('showTimestamp')
const showReadReceipt = setting('showReadReceipt')
const imagePreview = setting('imagePreview')
const autoPlay = setting('autoPlay')
const liveQuality = setting('liveQuality')
const mapProvider = setting('mapProvider')
const chatWatermark = setting('chatWatermark')
const previewNoDownload = setting('previewNoDownload')
const shareMultiDevice = setting('shareMultiDevice')
const mediaCacheEnabled = setting('mediaCacheEnabled')
const mediaCacheMaxMb = setting('mediaCacheMaxMb')
const remoteRecordEnabled = setting('remoteRecordEnabled')
const remoteRecordDir = setting('remoteRecordDir')
const remoteRecordAudit = setting('remoteRecordAudit')
const debugLog = setting('debugLog')
const notifyEnabled = setting('notifyEnabled')
const notifySound = setting('notifySound')
const notifyDesktop = setting('notifyDesktop')
const notifyUnreadPoll = setting('notifyUnreadPoll')
const downloadDir = setting('downloadDir')
const proxyEnabled = setting('proxyEnabled')
const proxyUrl = setting('proxyUrl')
const shortcutMinimize = setting('shortcutMinimize')
const shortcutAlwaysOnTop = setting('shortcutAlwaysOnTop')
const shortcutToggleVisible = setting('shortcutToggleVisible')
const liveRecordEnabled = setting('liveRecordEnabled')
const liveRecordDir = setting('liveRecordDir')

/** 桌面端标记：仅 Electron 环境为 true */
const isDesktop = typeof window !== 'undefined' && !!window.imBridge

/** 选择下载目录 */
async function pickDownloadDir() {
  if (!window.imBridge?.desktop) return
  const dir = await window.imBridge.desktop.pickDownloadDir()
  if (dir) downloadDir.value = dir
}

/** 快捷键捕获：把 keydown 事件转为 Electron accelerator 格式 */
function captureShortcut(e, key) {
  e.preventDefault()
  e.stopPropagation()
  const parts = []
  if (e.ctrlKey) parts.push('CommandOrControl')
  if (e.altKey) parts.push('Alt')
  if (e.shiftKey) parts.push('Shift')
  if (e.metaKey && navigator.platform !== 'Win32') parts.push('Super')
  const code = e.code
  if (!['ControlLeft', 'ControlRight', 'AltLeft', 'AltRight', 'ShiftLeft', 'ShiftRight', 'MetaLeft', 'MetaRight'].includes(code)) {
    let label = e.key.toUpperCase()
    if (code.startsWith('Key')) label = code.slice(3)
    else if (code.startsWith('Digit')) label = code.slice(5)
    else if (label === 'SPACE') label = 'Space'
    else if (label === 'ARROWUP') label = 'Up'
    else if (label === 'ARROWDOWN') label = 'Down'
    else if (label === 'ARROWLEFT') label = 'Left'
    else if (label === 'ARROWRIGHT') label = 'Right'
    parts.push(label)
  }
  if (parts.length >= 2) {
    settings.update({ [key]: parts.join('+') })
  }
}

/* ------------------------------ 消息提醒 ------------------------------ */

/**
 * 通知权限态，同步取一次就够（notifyCapability 是纯读，不弹任何东西）。
 * 'desktop' 桌面壳主进程直弹 / 'prompt' | 'granted' | 'denied' 浏览器三态 / 'unsupported' 环境不支持。
 */
const notifyPerm = ref(notifyCapability())

/** 只有 prompt 才该给「允许通知」按钮：granted 没必要再点，denied 时浏览器已不再理会网页的请求 */
const canAskNotifyPermission = computed(() => notifyPerm.value === 'prompt')

const NOTIFY_PERM_LABEL = {
  desktop: '桌面端原生',
  granted: '已授权',
  prompt: '未申请',
  denied: '已拒绝',
  unsupported: '不支持'
}

const notifyPermissionLabel = computed(() => NOTIFY_PERM_LABEL[notifyPerm.value] || notifyPerm.value)

const notifyPermissionTag = computed(() => {
  if (notifyPerm.value === 'granted' || notifyPerm.value === 'desktop') {
    return 'success'
  }
  if (notifyPerm.value === 'denied') {
    return 'danger'
  }
  if (notifyPerm.value === 'unsupported') {
    return 'info'
  }
  return 'warning'
})

const NOTIFY_PERM_TEXT = {
  desktop: '系统通知由桌面客户端的主进程直弹，不受浏览器授权约束，这一项无需设置',
  granted: '已授权：页面切后台 / 最小化时新消息仍会弹到系统通知中心',
  prompt: '浏览器要用户亲自点一下才放行；未放行时只降级为提示音 + 标题与图标角标',
  denied: '本地址的通知权限已被浏览器记为拒绝，再点也不会弹问；要放开得去地址栏左侧的站点设置里手动改',
  unsupported: '非安全上下文（如 http://局域网IP）下浏览器直接屏蔽了通知 API；仍会出提示音与标签页角标'
}

const notifyPermissionText = computed(() => NOTIFY_PERM_TEXT[notifyPerm.value] || '无法判定当前环境的通知能力')

async function onTestChime() {
  const audible = await previewChime('message')
  if (!audible) {
    ElMessage.warning('浏览器把声音拦在了自动播放策略里，再点一次「试听」试试')
  }
}

async function onAskNotifyPermission() {
  const result = await requestNotifyPermission()
  notifyPerm.value = result
  if (result === 'granted') {
    ElMessage.success('已授权，后台收到新消息会弹系统通知')
    // 授权完就响一声：让用户当场确认「声音 + 通知」这两条路都通了
    previewChime('system')
  } else if (result === 'denied') {
    ElMessage.warning('浏览器拒绝了通知请求，需到地址栏左侧的站点设置里手动放开')
  } else {
    ElMessage.info('当前环境弹不了系统通知，会继续用提示音与标签页角标提醒')
  }
}

/* ------------------------------ 远程控制录屏审计（仅桌面端） ------------------------------ */

// 运行环境不会中途变，算一次就够了；浏览器端拿不到主进程录制桥，
// 控件全部置灰并标「需桌面版」，而不是直接隐藏——用户能看到能力存在与为何用不了
const recordAvailable = recordSupported()
const recordDefaultDir = ref('')

const recordDirPlaceholder = computed(() =>
  recordDefaultDir.value ? `默认：${recordDefaultDir.value}` : '默认：系统「视频」\\IM远程录屏'
)

const recordDirText = computed(() => {
  if (!recordAvailable) {
    return '浏览器端不提供录屏，此项不可用'
  }
  return remoteRecordDir.value
    ? '录像与审计 JSON 都写到这里；正在进行的会话不受影响，下次会话生效'
    : '未自定义，使用默认目录（首次录制时自动创建）'
})

onMounted(async () => {
  // 法律文本清单单独一路：下面那个 onMounted 在「本环境不支持录屏」时会直接 return，
  // 把协议拉取搭在那条路上会让非桌面端的用户永远看不到设置页那三行入口
  agreement.refreshList()
})

onMounted(async () => {
  if (!recordAvailable) {
    return
  }
  try {
    recordDefaultDir.value = await fetchDefaultRecordDir()
  } catch {
    // 拿不到默认目录只影响占位提示，不值得为此报错
  }
})

async function onPickRecordDir() {
  try {
    const picked = await pickRecordDir(remoteRecordDir.value || recordDefaultDir.value)
    if (picked) {
      settings.update({ remoteRecordDir: picked })
      ElMessage.success('录制目录已更新，下次会话生效')
    }
  } catch (e) {
    ElMessage.error(e.message || '选择目录失败')
  }
}

/** 清空自定义值即回到默认目录：存一个空串比存一份重复的默认路径更好维护 */
function onResetRecordDir() {
  settings.update({ remoteRecordDir: '' })
}

async function onOpenRecordDir() {
  try {
    await openRecordDir('', remoteRecordDir.value || recordDefaultDir.value)
  } catch (e) {
    ElMessage.error(e.message || '打开目录失败')
  }
}

async function onPickLiveRecordDir() {
  try {
    const picked = await pickRecordDir(liveRecordDir.value || recordDefaultDir.value)
    if (picked) {
      settings.update({ liveRecordDir: picked })
      ElMessage.success('直播录制目录已更新')
    }
  } catch (e) {
    ElMessage.error(e.message || '选择目录失败')
  }
}

/* ------------------------------ 本地缓存管理 ------------------------------ */

const cacheStats = reactive({ messages: 0, pending: 0, backend: '', mediaCount: 0, mediaBytes: 0 })

function formatBytes(bytes) {
  const value = Number(bytes) || 0
  if (value < 1024) return `${value} B`
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KB`
  if (value < 1024 * 1024 * 1024) return `${(value / 1024 / 1024).toFixed(1)} MB`
  return `${(value / 1024 / 1024 / 1024).toFixed(2)} GB`
}

const BACKEND_TEXT = { web: '浏览器 SQLite(WASM)', electron: 'Electron 本地库', disabled: '不可用（已降级为服务端直读）' }

const cacheUsageText = computed(() => {
  if (!localDbEnabled()) {
    return '本地消息库不可用，历史记录每次从服务端拉取'
  }
  return `消息 ${cacheStats.messages} 条 · 待发送 ${cacheStats.pending} 条 · 媒体 ${cacheStats.mediaCount} 个 / ${formatBytes(cacheStats.mediaBytes)} · 引擎：${BACKEND_TEXT[cacheStats.backend] || cacheStats.backend || '—'}`
})

async function loadCacheStats() {
  const db = await dbStats()
  Object.assign(cacheStats, db)
  try {
    const media = await mediaCacheStats()
    cacheStats.mediaCount = media.count
    cacheStats.mediaBytes = media.bytes
  } catch {
    // 统计失败不影响页面其它功能
  }
}
loadCacheStats()

async function onClearMedia() {
  try {
    await ElMessageBox.confirm('将删除本地缓存的图片/视频/文件（不影响聊天记录与服务端原件），确定继续？', '清除媒体缓存', {
      confirmButtonText: '清除',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  await mediaCacheClear().catch(() => undefined)
  // 内存里的 objectUrl 也一并作废，界面下次渲染会从空缓存重新拉
  clearMediaCache()
  await loadCacheStats()
  ElMessage.success('媒体缓存已清除')
}

async function onClearMessages() {
  try {
    await ElMessageBox.confirm(
      '将删除本机保存的全部消息缓存（不影响服务端记录，滚动历史时重新拉取）；断网待发送的消息会保留。确定继续？',
      '清除消息缓存',
      { confirmButtonText: '清除', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  await dbClearAllMessages()
  // 内存分桶同步清空，否则界面还展示着已删的旧消息，下次变更又会写回库
  chat.$patch({ messages: {}, hasMore: {}, loadingHistory: {} })
  await loadCacheStats()
  ElMessage.success('消息缓存已清除')
}

/** 背景预览区，实时反映聊天背景设置 */
const previewStyle = computed(() => ({ ...settings.chatBackgroundStyle }))

/** 切换背景类型时清掉不匹配的旧值，避免选了纯色却残留图片 data URL */
function onBgTypeChange(value) {
  if (value === 'default') {
    settings.update({ chatBgValue: '' })
  } else if (value === 'color' && (!chatBgValue.value || chatBgValue.value.startsWith('data:'))) {
    settings.update({ chatBgValue: '#f5f5f5' })
  } else if (value === 'image' && chatBgValue.value && !chatBgValue.value.startsWith('data:')) {
    settings.update({ chatBgValue: '' })
  }
}

const bgInputRef = ref(null)

function onBgPicked(event) {
  const input = event.target
  const file = input.files && input.files[0]
  input.value = ''
  if (!file) {
    return
  }
  if (!file.type.startsWith('image/')) {
    ElMessage.error('请选择图片文件')
    return
  }
  if (file.size > MAX_BG_BYTES) {
    ElMessage.error('背景图不能超过 2MB（需存入浏览器本地，过大易超出存储配额）')
    return
  }
  const reader = new FileReader()
  reader.onload = () => settings.setChatBackgroundImage(reader.result)
  reader.readAsDataURL(file)
}

/**
 * 导出本地聊天记录。
 *
 * 优先从本地消息库取全量（比内存分桶完整）；本地库不可用时退化到导出已加载部分。
 * 导出仅下载一个 JSON 文件到本机磁盘，不会上传云端。
 */
async function exportChatRecords() {
  const format = (m) => ({
    messageId: m.messageId || m.clientMsgId || '',
    from: m.fromNickname || '',
    self: !!m.self,
    type: m.msgTypeDesc || '',
    content: m.recalled ? '[已撤回]' : m.content || '',
    time: m.sendTime || '',
    status: m.statusDesc || ''
  })
  let data = []
  const rows = await dbExportAll()
  if (rows.length) {
    const buckets = {}
    rows.forEach(([cid, message]) => {
      ;(buckets[cid] = buckets[cid] || []).push(message)
    })
    data = Object.entries(buckets)
      .map(([cid, list]) => ({
        conversationId: cid,
        name: conversations.find(cid)?.name || cid,
        exportedAt: new Date().toISOString(),
        source: 'local-db',
        messages: list.map(format)
      }))
      .filter((item) => item.messages.length > 0)
  } else {
    data = Object.keys(chat.messages)
      .map((cid) => ({
        conversationId: cid,
        name: conversations.find(cid)?.name || cid,
        exportedAt: new Date().toISOString(),
        source: 'memory',
        messages: (chat.messages[cid] || []).map(format)
      }))
      .filter((item) => item.messages.length > 0)
  }

  if (!data.length) {
    ElMessage.warning('本地暂无已缓存的聊天记录，先打开几个会话加载历史再导出')
    return
  }
  const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `im-chat-export-${Date.now()}.json`
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
  ElMessage.success('已导出本地聊天记录到 JSON 文件（仅本机磁盘，非云端备份）')
}

/** 云端导出进行中标志，避免会话较多时重复点击 */
const cloudExporting = ref(false)

/**
 * 从服务端导出全部会话的完整聊天记录（合规备份 / 迁移）。
 *
 * 与本地导出的区别：这里拉的是服务端权威数据，覆盖从未在本地打开过的历史，不依赖本地缓存。
 * 逐个会话调 /message/export，拼成统一结构后按选定的 json / csv 下载到本机磁盘。
 */
async function exportCloudRecords(format) {
  if (cloudExporting.value) {
    return
  }
  if (!conversations.list.length) {
    await conversations.fetchList()
  }
  const items = conversations.list
  if (!items.length) {
    ElMessage.warning('当前没有任何会话可导出')
    return
  }
  cloudExporting.value = true
  const groups = []
  try {
    for (const item of items) {
      const messages = (await exportConversationMessages(item.conversationId)) || []
      if (!messages.length) {
        continue
      }
      groups.push({
        conversationId: item.conversationId,
        name: item.name || item.conversationId,
        exportedAt: new Date().toISOString(),
        source: 'server',
        messages: messages.map((m) => ({
          messageId: m.messageId || m.clientMsgId || '',
          from: m.fromNickname || '',
          self: !!m.self,
          type: m.msgTypeDesc || '',
          content: m.recalled ? '[已撤回]' : m.content || '',
          time: m.sendTime || '',
          status: m.statusDesc || ''
        }))
      })
    }
  } catch (e) {
    ElMessage.error(e?.message || '导出失败，请稍后重试')
    return
  } finally {
    cloudExporting.value = false
  }
  if (!groups.length) {
    ElMessage.warning('没有可导出的消息记录')
    return
  }
  const stamp = Date.now()
  if (format === 'csv') {
    const esc = (v) => `"${String(v == null ? '' : v).replace(/"/g, '""')}"`
    const lines = ['"会话","发送者","是否本人","类型","内容","时间","状态"']
    groups.forEach((g) => {
      g.messages.forEach((m) => {
        lines.push([esc(g.name), esc(m.from), esc(m.self ? '是' : '否'), esc(m.type), esc(m.content), esc(m.time), esc(m.status)].join(','))
      })
    })
    // 前置 BOM 让 Excel 能按 UTF-8 正确识别中文
    const blob = new Blob(['\ufeff' + lines.join('\r\n')], { type: 'text/csv;charset=utf-8' })
    triggerDownload(blob, `im-chat-export-${stamp}.csv`)
  } else {
    const blob = new Blob([JSON.stringify(groups, null, 2)], { type: 'application/json' })
    triggerDownload(blob, `im-chat-export-${stamp}.json`)
  }
  ElMessage.success(`已从服务端导出 ${groups.length} 个会话的完整记录`)
}

/** 统一的 Blob 落盘：创建临时 <a> 触发下载后释放 URL */
function triggerDownload(blob, filename) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
}

async function onReset() {
  try {
    await ElMessageBox.confirm('将把外观、消息行为等所有设置恢复为默认值，确定继续？', '恢复默认设置', {
      confirmButtonText: '恢复默认',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  settings.reset()
  ElMessage.success('已恢复默认设置')
}

/* ------------------------------ 钱包与积分 ------------------------------ */

/**
 * 流水类型码表：与后端 ImConstants.WALLET_TX_* 一一对应，文案沿用后台 WalletView 的 TX_TYPES，
 * 只把「后台调整」写成「平台调整」——用户不需要知道是哪个后台动的。
 * 真新增一个类型串时这里要跟着补；漏了不报错，只会原样显示英文串（可接受的降级）。
 */
const TX_TYPES = [
  { value: 'recharge', label: '充值' },
  { value: 'gift', label: '送礼' },
  { value: 'checkin', label: '签到' },
  { value: 'adjust', label: '平台调整' },
  { value: 'transfer', label: '转账' },
  { value: 'packet', label: '红包' },
  { value: 'refund', label: '红包退回' },
  { value: 'live_pay', label: '付费入场' },
  { value: 'ai_text', label: 'AI 文字' },
  { value: 'ai_voice', label: 'AI 电话' },
  { value: 'ai_video', label: 'AI 视频' }
]
const TX_TYPE_LABELS = TX_TYPES.reduce((map, item) => ({ ...map, [item.value]: item.label }), {})

function txTypeLabel(type) {
  return TX_TYPE_LABELS[type] || type || '其他'
}

/**
 * 钱包面板状态。字段全从 GET /wallet 来，包拮上下界与签到赠送额——前端不硬编码任何金额边界。
 * checking/recharging 是两个独立的进行中标志：签到与充值可以各自转自己的圈，不互相拖。
 */
const wallet = reactive({
  loaded: false,
  enabled: true,
  balance: 0,
  checkinBonus: 0,
  signedToday: false,
  rechargeMin: 1,
  rechargeMax: 1000,
  checking: false,
  recharging: false
})

const rechargeAmount = ref(0)

/** 充值快捷额度：只列落在服务端上下界内的，避免出现点了必被拒的按钮 */
const rechargeQuick = computed(() =>
  [100, 500, 1000, 5000].filter((n) => n >= wallet.rechargeMin && n <= wallet.rechargeMax)
)

const tx = reactive({ rows: [], total: 0, current: 1, size: 20, loading: false, type: '' })

/**
 * AI 充值套餐（V1.0.14）：只回上架档位，点「立即购买」走模拟支付后立即刷新余额与明细。
 * buyingId 记正在下的单，让对应按钮转圈、防连点。
 */
const packages = reactive({ items: [], loading: false, buyingId: '' })

async function loadPackages() {
  packages.loading = true
  try {
    packages.items = (await fetchPackages()) || []
  } catch {
    // silent：套餐拉不到不值得弹红，退化成「暂无套餐用自由充值」
    packages.items = []
  } finally {
    packages.loading = false
  }
}

async function onBuyPackage(pkg) {
  try {
    await ElMessageBox.confirm(
      `确认购买「${pkg.name}」，支付 ¥${(Number(pkg.price) / 100).toFixed(2)}（模拟，不产生真实扣款）后立即到账 ${pkg.total} 积分？`,
      '购买 AI 充值套餐',
      { confirmButtonText: '确认购买', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  packages.buyingId = pkg.id
  try {
    applyWallet(await buyPackage(pkg.id))
    ElMessage.success(`购买成功，+${pkg.total} 积分（模拟支付）`)
    loadTx(true)
  } catch {
    // 错误提示由 request.js 统一弹
  } finally {
    packages.buyingId = ''
  }
}

/** AI 面试计费概况：从 /api/ai/interview/status 的 quota 读三档单价，只作说明展示 */
const aiCharge = reactive({ loaded: false, unlimited: false, textPoints: 0, voiceRate: 0, videoRate: 0 })
const aiChargeText = computed(() => {
  if (!aiCharge.loaded) {
    return '正在读取 AI 计费信息…'
  }
  if (aiCharge.unlimited) {
    return '当前 AI 护栏已关闭或服务端未接钱包，面试调用不扣积分'
  }
  return `文字 ${aiCharge.textPoints} 积分/条 · 电话 ${aiCharge.voiceRate} 积分/分钟 · 视频 ${aiCharge.videoRate} 积分/分钟（通话按分钟向上取整），余额不足时面试页会引导充值`
})

async function loadAiCharge() {
  try {
    const status = await fetchInterviewStatus()
    const q = (status && status.quota) || {}
    aiCharge.textPoints = Number(q.textPoints || 0)
    aiCharge.voiceRate = Number(q.voicePointsPerMinute || 0)
    aiCharge.videoRate = Number(q.videoPointsPerMinute || 0)
    aiCharge.unlimited = q.unlimited === true || q.pointsEnabled === false
  } catch {
    // silent：拉不到就当「未接通」，这一屏其余设置照常用
  } finally {
    aiCharge.loaded = true
  }
}

function applyWallet(vo) {
  if (!vo) {
    return
  }
  wallet.enabled = vo.enabled !== false
  wallet.balance = Number(vo.balance || 0)
  wallet.checkinBonus = Number(vo.checkinBonus || 0)
  wallet.signedToday = !!vo.signedToday
  wallet.rechargeMin = Number(vo.rechargeMin ?? 1)
  wallet.rechargeMax = Number(vo.rechargeMax ?? 1000)
  // 默认给下界而不是 0：输入框停在 0 会让「充值」按钮看上去能点、提交又被服务端拒
  if (!rechargeAmount.value || rechargeAmount.value < wallet.rechargeMin) {
    rechargeAmount.value = wallet.rechargeMin
  }
}

/** fetchWallet 是 silent 的（钱包未开时不该弹一屏红），失败就只标记 loaded、按默认值渲染 */
async function loadWallet() {
  try {
    applyWallet(await fetchWallet())
  } catch {
    // 余额拿不到不值得报错打扰：这一屏其它设置项照样能用，用户自己会点「刷新」
  } finally {
    wallet.loaded = true
  }
}

async function onCheckin() {
  wallet.checking = true
  try {
    applyWallet(await checkinApi())
    ElMessage.success(`签到成功，+${wallet.checkinBonus} 积分`)
    loadTx(true)
  } catch {
    // 失败提示已由 request.js 弹过（重复签到、钱包已关、钱包被冻结都在这条路上），不再叠一层
  } finally {
    wallet.checking = false
  }
}

async function onRecharge() {
  const amount = Number(rechargeAmount.value)
  if (!Number.isFinite(amount) || amount < wallet.rechargeMin || amount > wallet.rechargeMax) {
    ElMessage.warning(`单笔充值需在 ${wallet.rechargeMin} ~ ${wallet.rechargeMax} 积分之间`)
    return
  }
  wallet.recharging = true
  try {
    applyWallet(await rechargeApi(amount))
    ElMessage.success(`已充值 ${amount} 积分（模拟支付，未产生真实扣款）`)
    loadTx(true)
  } catch {
    // 同上：错误提示由 request.js 统一弹
  } finally {
    wallet.recharging = false
  }
}

/**
 * 积分明细分页。reset=true 回到第一页（换筛选、手动刷新、刚动完账），false 往后追加一页。
 * 用「加载更多」而不是分页器：设置页里一个列表不值得摆整套 pagination。
 */
async function loadTx(reset) {
  if (reset) {
    tx.current = 1
  } else {
    tx.current += 1
  }
  tx.loading = true
  try {
    const page = await fetchWalletTx({ current: tx.current, size: tx.size, type: tx.type || undefined })
    const records = page?.records || []
    tx.rows = reset ? records : tx.rows.concat(records)
    tx.total = Number(page?.total || 0)
  } catch {
    if (!reset) {
      // 翻页没成就别把页码推进，否则下次「加载更多」会跳过中间那一页
      tx.current -= 1
    }
  } finally {
    tx.loading = false
  }
}

onMounted(() => {
  loadWallet()
  loadTx(true)
  loadPackages()
  loadAiCharge()
})

/* ------------------------------ 退出登录 ------------------------------ */

// 与「个人信息」页的退出入口同一套流程：确认 → signOut 清本地态 → 回登录页
async function onLogout() {
  try {
    await ElMessageBox.confirm('退出后需要重新登录才能收发消息，确定退出？', '退出登录', {
      confirmButtonText: '退出',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  await signOut()
  ElMessage.success('已退出登录')
  router.replace({ name: 'login' })
}

// ==================== 意见反馈 ====================
// 类型码表与后端 FeedbackType 一一对应（前端不自造串）：用户提交端点没有 types 接口，
// 而后台的 /api/admin/feedback/types 要 system:feedback 权限、普通用户拿不到，故在此固化这份契约。
const feedbackTypes = [
  { code: 'bug', name: '功能异常' },
  { code: 'suggestion', name: '产品建议' },
  { code: 'experience', name: '体验问题' },
  { code: 'other', name: '其他' },
]
const feedbackFormRef = ref(null)
const feedbackSubmitting = ref(false)
const feedbackForm = reactive({ type: 'bug', content: '', contact: '' })
const feedbackRules = {
  type: [{ required: true, message: '请选择反馈类型', trigger: 'change' }],
  content: [
    { required: true, message: '反馈内容不能为空', trigger: 'blur' },
    { max: 1000, message: '反馈内容最多 1000 字', trigger: 'blur' },
  ],
  contact: [{ max: 64, message: '联系方式最多 64 个字符', trigger: 'blur' }],
}

// 提交反馈：先本地校验（后端还会再校一遍，不信任前端），成功后清空正文与联系方式、类型保留
async function onSubmitFeedback() {
  if (!feedbackFormRef.value) return
  try {
    await feedbackFormRef.value.validate()
  } catch {
    return // 校验不过：错误提示已由 el-form 就地渲染，不再弹一屏红条
  }
  feedbackSubmitting.value = true
  try {
    await submitFeedback({
      type: feedbackForm.type,
      content: feedbackForm.content.trim(),
      contact: feedbackForm.contact.trim(),
    })
    ElMessage.success('反馈已提交，感谢你的意见')
    feedbackForm.content = ''
    feedbackForm.contact = ''
    feedbackFormRef.value.clearValidate()
  } catch (e) {
    ElMessage.error(e?.message || '提交失败，请稍后再试')
  } finally {
    feedbackSubmitting.value = false
  }
}

// 账号注销：先二次确认不可逆后果，再弹密码框，通过后提交。成功后本地无态可留，直接 signOut 回登录页
async function onCancelAccount() {
  try {
    await ElMessageBox.confirm(
      '注销将永久删除账号及全部个人数据，且无法恢复。历史消息会做去标识化处理但仍保留在他人会话中。确定继续？',
      '注销账号',
      { confirmButtonText: '继续注销', cancelButtonText: '取消', type: 'warning', confirmButtonClass: 'el-button--danger' }
    )
  } catch {
    return
  }
  let password = ''
  try {
    const { value } = await ElMessageBox.prompt('请输入登录密码以确认注销', '身份验证', {
      inputType: 'password',
      inputPlaceholder: '登录密码',
      inputValidator: (v) => (v && v.length ? true : '密码不能为空'),
      confirmButtonText: '确认注销',
      cancelButtonText: '取消'
    })
    password = value
  } catch {
    return
  }
  try {
    await cancelAccount({ password })
  } catch (e) {
    ElMessage.error(e?.message || '注销失败，请检查密码或稍后重试')
    return
  }
  await signOut()
  ElMessage.success('账号已注销')
  router.replace({ name: 'login' })
}
</script>

<style scoped>
.settings {
  height: 100%;
  overflow-y: auto;
}

.settings__inner {
  max-width: 760px;
  margin: 0 auto;
  padding: 20px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

@media (max-width: 768px) {
  .settings__inner {
    padding: 12px;
    gap: 12px;
  }
}

.settings__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.settings__title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}

.settings__head-ops {
  display: flex;
  align-items: center;
  gap: 12px;
}

.settings__card {
  padding: 8px 20px;
  background: var(--im-panel);
  border: 1px solid var(--im-border);
  border-radius: var(--im-radius);
}

/* 标题现在是个按钮（原生就能 Tab 聚焦与回车触发，不必再补 role / tabindex / keyup 那一套）：
   把浏览器默认的边框底色清掉，看上去仍是原来那行小标题 */
.settings__card-title {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  padding: 14px 0 6px;
  border: 0;
  background: none;
  font-family: inherit;
  font-size: 15px;
  font-weight: 600;
  color: var(--im-primary);
  text-align: left;
  cursor: pointer;
}

.settings__card-title:hover {
  opacity: 0.75;
}

.settings__caret {
  font-size: 12px;
  transition: transform 0.15s ease;
}

.settings__caret.is-open {
  transform: rotate(90deg);
}

/* 折叠靠「藏掉标题以外的直接子元素」实现，没给 12 张卡各套一层 body 容器：
   页内无 el-dialog，也没有需要在收起态留在 DOM 里的东西，而包一层要动 24 处结构，
   漏一处就是整页白屏。代价是以后给卡片加直属子元素时得记得它会被这一条盖住。 */
.settings__card.is-collapsed > :not(.settings__card-title) {
  display: none;
}

.settings__card.is-collapsed .settings__card-title {
  padding-bottom: 14px;
}

.settings__notice {
  margin: 4px 0 10px;
  padding: 8px 12px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--im-text-secondary);
  background: var(--im-primary-light);
  border-radius: 6px;
}

.settings__row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px 0;
  border-top: 1px solid var(--im-border);
}

.settings__row--stack {
  flex-direction: column;
  align-items: stretch;
  gap: 10px;
}

.settings__label {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
  font-size: 14px;
}

.settings__desc {
  font-size: 12px;
  color: var(--im-text-secondary);
}

/* 意见反馈：提交按钮旁的一句说明，与按钮同一行、留点间距 */
.settings__feedback-tip {
  margin-left: 12px;
}

.settings__colors {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.settings__color-label {
  font-size: 12px;
  color: var(--im-text-secondary);
}

.settings__opacity {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--im-text-secondary);
  margin-left: 12px;
}

.settings__swatch {
  width: 24px;
  height: 24px;
  padding: 0;
  border: 2px solid transparent;
  border-radius: 50%;
  cursor: pointer;
  transition: transform 0.1s;
}

.settings__swatch:hover {
  transform: scale(1.12);
}

.settings__swatch--active {
  border-color: var(--im-text);
  box-shadow: 0 0 0 2px var(--im-panel) inset;
}

.settings__bg {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

/* 同聊天页：display:none 的 input 在部分手机浏览器上 click() 无效，改为渲染但不可见 */
.settings__file {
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

.settings__preview {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px;
  border-radius: 8px;
  background: var(--im-chat-bg);
  border: 1px solid var(--im-border);
}

.settings__preview-bubble {
  max-width: 60%;
  padding: 6px 12px;
  font-size: 13px;
  border-radius: var(--im-bubble-radius);
}

.settings__preview-bubble--other {
  align-self: flex-start;
  background: var(--im-bubble-other);
  color: var(--im-text);
}

.settings__preview-bubble--self {
  align-self: flex-end;
  background: var(--im-bubble-self);
  color: #1a1a1a;
}

.settings__slider {
  width: 220px;
  flex: none;
}

.settings__disabled {
  width: 240px;
  flex: none;
}

/* 录像目录：路径往往很长，占满一行剩余宽度才看得全 */
.settings__dir {
  flex: 1;
  min-width: 220px;
}

.settings__footer {
  display: flex;
  justify-content: center;
  padding: 4px 0 24px;
}

/* 钱包与积分：余额是个要一眼看清的数字，字号压过四周的说明文字 */
.settings__points {
  font-size: 22px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.settings__packages {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 10px;
}

.settings__package {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  padding: 14px 12px;
  border: 1px solid var(--im-border);
  border-radius: 10px;
  text-align: center;
}

.settings__package-tag {
  position: absolute;
  top: -8px;
  right: 8px;
  padding: 1px 8px;
  font-size: 12px;
  color: #fff;
  background: var(--im-primary);
  border-radius: 10px;
}

.settings__package-name {
  font-weight: 600;
}

.settings__package-points {
  font-size: 13px;
  color: var(--im-text-secondary, inherit);
}

.settings__package-price {
  margin-bottom: 4px;
  font-size: 18px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.settings__tx {
  display: flex;
  flex-direction: column;
  padding: 6px 12px;
  border: 1px solid var(--im-border);
  border-radius: 8px;
}

.settings__tx-row {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 0;
  border-bottom: 1px dashed var(--im-border);
  font-size: 13px;
}

.settings__tx-row:last-of-type {
  border-bottom: 0;
}

.settings__tx-main {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.settings__tx-name {
  font-weight: 600;
}

/* 红绿不依赖主题变量（项目里没有 --im-success/--im-danger），取 EP 中间调，浅色深色都能读 */
.settings__tx-amount {
  font-variant-numeric: tabular-nums;
}

.settings__tx-amount.is-in {
  color: #67c23a;
}

.settings__tx-amount.is-out {
  color: #f56c6c;
}

.settings__tx-sub {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  font-size: 12px;
  color: var(--im-text-secondary);
}

.settings__tx-remark {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

@media (max-width: 768px) {
  .settings__row {
    flex-direction: column;
    align-items: stretch;
    gap: 10px;
  }

  .settings__slider,
  .settings__disabled {
    width: 100%;
  }

  .settings__dir {
    min-width: 0;
  }
}
</style>
