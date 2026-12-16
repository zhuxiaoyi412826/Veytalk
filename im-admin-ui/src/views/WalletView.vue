<template>
  <div class="wallet">
    <div class="toolbar">
      <h2 class="page-title">资金管理</h2>
      <span class="grow" />
      <span v-if="overview" class="muted">数据截至 {{ formatDateTime(overview.generatedAt) }}</span>
      <el-button :loading="overviewLoading" @click="loadOverview">
        <el-icon><Refresh /></el-icon>
        <span>刷新数字</span>
      </el-button>
    </div>

    <el-row :gutter="16" class="overview">
      <el-col :lg="6" :md="12" :sm="12" :xs="24">
        <el-card class="mb" shadow="never">
          <div class="kpi">
            <span class="kpi-value">
              <el-tag :type="overview?.walletEnabled === false ? 'info' : 'success'" effect="plain" size="large">
                {{ overview?.walletEnabled === false ? '已关闭' : '已开启' }}
              </el-tag>
            </span>
            <span class="muted">
              钱包总开关
              <el-tooltip placement="top" content="运行态取自 im.wallet.enabled；关掉后充值、送礼、转账入口全部停摆，本页只读数字">
                <el-icon class="hint-icon"><QuestionFilled /></el-icon>
              </el-tooltip>
            </span>
          </div>
        </el-card>
      </el-col>
      <el-col :lg="6" :md="12" :sm="12" :xs="24">
        <el-card class="mb" shadow="never">
          <div class="kpi">
            <span class="kpi-value num">{{ displayValue(overview?.accountCount) }}</span>
            <span class="muted">开户数（有钱包行的用户）</span>
          </div>
        </el-card>
      </el-col>
      <el-col :lg="6" :md="12" :sm="12" :xs="24">
        <el-card class="mb" shadow="never">
          <div class="kpi">
            <span class="kpi-value num">{{ formatNumber(overview?.totalBalance) }}</span>
            <span class="muted">全站当前余额合计</span>
          </div>
        </el-card>
      </el-col>
      <el-col :lg="6" :md="12" :sm="12" :xs="24">
        <el-card class="mb" shadow="never">
          <div class="kpi">
            <span class="kpi-value num">{{ formatNumber(overview?.totalRecharged) }}</span>
            <span class="muted">累计充值（type=recharge 入账之和）</span>
          </div>
        </el-card>
      </el-col>
      <el-col :lg="6" :md="12" :sm="12" :xs="24">
        <el-card class="mb" shadow="never">
          <div class="kpi">
            <span class="kpi-value num">{{ formatNumber(overview?.totalConsumed) }}</span>
            <span class="muted">累计消费</span>
          </div>
        </el-card>
      </el-col>
      <el-col :lg="6" :md="12" :sm="12" :xs="24">
        <el-card class="mb" shadow="never">
          <div class="kpi">
            <span class="kpi-value num">{{ formatNumber(overview?.todayTxCount) }}</span>
            <span class="muted">今日流水笔数</span>
          </div>
        </el-card>
      </el-col>
      <el-col :lg="6" :md="12" :sm="12" :xs="24">
        <el-card class="mb" shadow="never">
          <div class="kpi">
            <span class="kpi-value num" :class="netClass(overview?.todayTxAmount)">
              {{ signedAmount(overview?.todayTxAmount) }}
            </span>
            <span class="muted">今日流水净额（入 - 出）</span>
          </div>
        </el-card>
      </el-col>
      <el-col :lg="6" :md="12" :sm="12" :xs="24">
        <el-card class="mb" shadow="never">
          <div class="kpi">
            <span class="kpi-value num warning">{{ displayValue(overview?.todayAdjustCount) }}</span>
            <span class="muted">
              今日后台调账
              <el-tooltip placement="top" content="这几笔不是用户自己动钱，是我们动的。它就是这一屏的对自身问责指标">
                <el-icon class="hint-icon"><QuestionFilled /></el-icon>
              </el-tooltip>
            </span>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-alert
      class="hint"
      :closable="false"
      type="warning"
      title="「调整余额」与「批量调整」是整个后台唯一能凭空造出货币的按钮，扣减也不允许把余额调成负数"
      description="调账走的是用户侧同一条 credit/debit：条件 UPDATE 加同事务补一条 balance_after 流水，事由必填、操作人进备注，所以每一笔都查得到是谁在什么时候为什么改的。冻结是资金总闸：扣上后充值、送礼、转账乃至后台调账全被拦下，先解冻再调账。礼物目录只改上下架——不改价、不改名、不删行：im_gift_record 冗余了礼物名与成交单价，改价会让「今天卖 100、明天卖 10」变成两个人各执一词。送礼流水与账本流水都是账本，本体一个写动作都没有——流水的「异常标记」写在附表 im_wallet_tx_flag 里，不改账本行。"
    />

    <el-tabs v-model="tab" class="mb" @tab-change="onTabChange">
      <el-tab-pane label="钱包台账" name="wallet">
        <div class="filters">
          <el-input
            v-model="walletQuery.keyword"
            :maxlength="30"
            clearable
            class="keyword"
            placeholder="昵称关键词 / 用户 ID"
            @clear="reloadWallets"
            @keyup.enter="reloadWallets"
          >
            <template #prefix>
              <el-icon><Search /></el-icon>
            </template>
          </el-input>
          <el-input
            v-model="walletQuery.userId"
            :maxlength="20"
            clearable
            class="uid"
            placeholder="用户 ID 精确"
            @clear="reloadWallets"
            @keyup.enter="reloadWallets"
          />
          <el-input
            v-model="walletQuery.minBalance"
            :maxlength="12"
            clearable
            class="uid"
            placeholder="余额下限"
            @clear="reloadWallets"
            @keyup.enter="reloadWallets"
          />
          <el-button :loading="walletLoading" @click="reloadWallets">
            <el-icon><Refresh /></el-icon>
            <span>查询</span>
          </el-button>
        </div>

        <el-card shadow="never">
          <el-table v-loading="walletLoading" :data="wallets">
            <el-table-column label="用户" min-width="180">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.nickname || DELETED_NAME }}</span>
                  <span class="muted">#{{ row.userId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column align="right" label="余额" width="120">
              <template #default="{ row }">
                <span class="num strong">{{ formatNumber(row.balance) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="累计充值" width="110">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.totalRecharged) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="累计消费" width="110">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.totalConsumed) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="最近签到" width="110">
              <template #default="{ row }">
                <span class="num">{{ row.signLastDate || EMPTY_TEXT }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="80">
              <template #default="{ row }">
                <el-tag v-if="row.frozen === 1" effect="plain" size="small" type="danger">已冻结</el-tag>
                <el-tag v-else effect="plain" size="small" type="success">正常</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="变动时间" width="130">
              <template #default="{ row }">
                <span class="num">{{ formatListTime(row.updateTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column fixed="right" label="操作" width="220">
              <template #default="{ row }">
                <el-button text type="primary" @click="openWallet(row.userId)">档案</el-button>
                <el-button text type="warning" @click="openAdjust(row)">调账</el-button>
                <el-button v-if="row.frozen === 1" text type="success" @click="openFreeze(row, false)">解冻</el-button>
                <el-button v-else text type="danger" @click="openFreeze(row, true)">冻结</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="没有匹配的钱包" :image-size="80" />
            </template>
          </el-table>

          <div class="pager">
            <el-pagination
              v-model:current-page="walletQuery.current"
              v-model:page-size="walletQuery.size"
              :page-sizes="[10, 20, 50, 100]"
              :total="walletTotal"
              layout="total, sizes, prev, pager, next"
              @size-change="reloadWallets"
              @current-change="loadWallets"
            />
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="账本流水" name="tx">
        <div class="filters">
          <el-input
            v-model="txQuery.userId"
            :maxlength="20"
            clearable
            class="uid"
            placeholder="用户 ID（留空=全站）"
            @clear="reloadTxs"
            @keyup.enter="reloadTxs"
          />
          <el-select v-model="txQuery.type" class="status" clearable placeholder="全部类型" @change="reloadTxs">
            <el-option v-for="item in TX_TYPES" :key="item.value" :value="item.value" :label="item.label" />
          </el-select>
          <el-input
            v-model="txQuery.keyword"
            :maxlength="30"
            clearable
            class="keyword"
            placeholder="备注关键词"
            @clear="reloadTxs"
            @keyup.enter="reloadTxs"
          />
          <el-date-picker
            v-model="txRange"
            :default-time="defaultTime"
            class="range"
            end-placeholder="结束"
            start-placeholder="开始"
            type="datetimerange"
            unlink-panels
            value-format="YYYY-MM-DDTHH:mm:ss"
            @change="reloadTxs"
          />
          <el-checkbox v-model="txQuery.minusOnly" @change="reloadTxs">只看扣减</el-checkbox>
          <el-button :loading="txLoading" @click="reloadTxs">
            <el-icon><Refresh /></el-icon>
            <span>查询</span>
          </el-button>
          <span class="grow" />
          <el-button :loading="exporting" @click="downloadTx">
            <el-icon><Download /></el-icon>
            <span>导出 CSV</span>
          </el-button>
        </div>

        <el-alert
          class="hint"
          :closable="false"
          type="info"
          title="不带用户 ID 就是全站检索，im_wallet_transaction 只有 idx_user_time 一条索引"
          description="所以全站口径下单页被服务端夹到 50 条（带用户 ID 才放到 100）。想查一个人的完整账本，把用户 ID 填上，或者直接在「钱包台账」那一行点档案——那里带最近 10 条。"
        />

        <el-card shadow="never">
          <el-table v-loading="txLoading" :data="txs">
            <el-table-column label="时间" width="130">
              <template #default="{ row }">
                <span class="num">{{ formatListTime(row.createTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="用户" min-width="150">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.nickname || DELETED_NAME }}</span>
                  <span class="muted">#{{ row.userId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="110">
              <template #default="{ row }">
                <el-tag :type="txTypeTag(row.type)" effect="plain" size="small">{{ txTypeText(row.type) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column align="right" label="变动额" width="110">
              <template #default="{ row }">
                <span class="num strong" :class="netClass(row.amount)">{{ signedAmount(row.amount) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="变动后余额" width="110">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.balanceAfter) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="关联" width="130">
              <template #default="{ row }">
                <span class="muted code">{{ refText(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="备注" min-width="180" show-overflow-tooltip>
              <template #default="{ row }">
                <span>{{ row.remark || EMPTY_TEXT }}</span>
              </template>
            </el-table-column>
            <el-table-column label="标记" width="110">
              <template #default="{ row }">
                <el-tooltip v-if="row.flagStatus === 1 || row.flagStatus === 2" :content="row.flagReason || ''" placement="top">
                  <el-tag :type="row.flagStatus === 1 ? 'danger' : 'success'" effect="plain" size="small">
                    {{ row.flagStatus === 1 ? '疑似异常' : '已核实' }}
                  </el-tag>
                </el-tooltip>
                <span v-else class="muted">-</span>
              </template>
            </el-table-column>
            <el-table-column fixed="right" label="操作" width="100">
              <template #default="{ row }">
                <el-button text type="primary" @click="openFlag(row)">标记</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="没有匹配的流水" :image-size="80" />
            </template>
          </el-table>

          <div class="pager">
            <el-pagination
              v-model:current-page="txQuery.current"
              v-model:page-size="txQuery.size"
              :page-sizes="[10, 20, 50]"
              :total="txTotal"
              layout="total, sizes, prev, pager, next"
              @size-change="reloadTxs"
              @current-change="loadTxs"
            />
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="送礼流水" name="giftRecord">
        <div class="filters">
          <el-input
            v-model="giftRecordQuery.roomId"
            :maxlength="20"
            clearable
            class="uid"
            placeholder="房间 ID"
            @clear="reloadGiftRecords"
            @keyup.enter="reloadGiftRecords"
          />
          <el-input
            v-model="giftRecordQuery.senderId"
            :maxlength="20"
            clearable
            class="uid"
            placeholder="送礼人 ID"
            @clear="reloadGiftRecords"
            @keyup.enter="reloadGiftRecords"
          />
          <el-input
            v-model="giftRecordQuery.receiverId"
            :maxlength="20"
            clearable
            class="uid"
            placeholder="收礼人 ID"
            @clear="reloadGiftRecords"
            @keyup.enter="reloadGiftRecords"
          />
          <el-date-picker
            v-model="giftRecordRange"
            :default-time="defaultTime"
            class="range"
            end-placeholder="结束"
            start-placeholder="开始"
            type="datetimerange"
            unlink-panels
            value-format="YYYY-MM-DDTHH:mm:ss"
            @change="reloadGiftRecords"
          />
          <el-button :loading="giftRecordLoading" @click="reloadGiftRecords">
            <el-icon><Refresh /></el-icon>
            <span>查询</span>
          </el-button>
        </div>

        <el-alert
          class="hint"
          :closable="false"
          type="info"
          title="这一屏是只读账本：没有「撤销这笔礼」，也没有「退回积分」"
          description="送礼是即时消耗，逆向退款等于篡改他人之间的交易记录。每行的礼物名与单价是下单那一刻的快照，所以礼物后来改名、下架乃至删行都不影响这里读出来的历史。im_gift_record 只有 idx_room_time / idx_receiver_time 两条索引，单页夹 50，建议带上房间或时间窗。"
        />

        <el-card shadow="never">
          <el-table v-loading="giftRecordLoading" :data="giftRecords">
            <el-table-column label="时间" width="130">
              <template #default="{ row }">
                <span class="num">{{ formatListTime(row.createTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="送礼人" min-width="140">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.senderName || DELETED_NAME }}</span>
                  <span class="muted">#{{ row.senderId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="收礼人" min-width="140">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.receiverName || DELETED_NAME }}</span>
                  <span class="muted">#{{ row.receiverId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="礼物" min-width="130">
              <template #default="{ row }">
                <span class="gift-icon">{{ row.giftIcon || '' }}</span>
                <span>{{ row.giftName || EMPTY_TEXT }}</span>
                <span class="muted">#{{ row.giftId }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="数量" width="80">
              <template #default="{ row }">
                <span class="num">×{{ formatNumber(row.count) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="单价" width="90">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.unitPrice) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="总价" width="110">
              <template #default="{ row }">
                <span class="num strong">{{ formatNumber(row.totalPrice) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="房间" min-width="160">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.roomTitle || '（房间已清理）' }}</span>
                  <span class="muted">#{{ row.roomId }}</span>
                </div>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="没有匹配的送礼记录" :image-size="80" />
            </template>
          </el-table>

          <div class="pager">
            <el-pagination
              v-model:current-page="giftRecordQuery.current"
              v-model:page-size="giftRecordQuery.size"
              :page-sizes="[10, 20, 50]"
              :total="giftRecordTotal"
              layout="total, sizes, prev, pager, next"
              @size-change="reloadGiftRecords"
              @current-change="loadGiftRecords"
            />
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="礼物目录" name="gift">
        <div class="filters">
          <span class="muted">全量 {{ gifts.length }} 个（含已下架），按 sort 升序；目录不长，所以这里不分页</span>
          <span class="grow" />
          <el-button :loading="giftLoading" @click="loadGifts">
            <el-icon><Refresh /></el-icon>
            <span>刷新</span>
          </el-button>
        </div>

        <el-card shadow="never">
          <el-table v-loading="giftLoading" :data="gifts">
            <el-table-column label="排序" width="70">
              <template #default="{ row }">
                <span class="num">{{ displayValue(row.sort) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="图标" width="70">
              <template #default="{ row }">
                <span class="gift-icon">{{ row.icon || '' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="名称" min-width="140">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.name }}</span>
                  <span class="muted">#{{ row.giftId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column align="right" label="单价" width="100">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.price) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="90">
              <template #default="{ row }">
                <el-tag :type="row.kind === 'effect' ? 'warning' : 'info'" effect="plain" size="small">
                  {{ kindText(row.kind) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="row.status === 1 ? 'success' : 'info'" effect="plain" size="small">
                  {{ row.status === 1 ? '已上架' : '已下架' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="更新时间" width="130">
              <template #default="{ row }">
                <span class="num">{{ formatListTime(row.updateTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column fixed="right" label="操作" width="110">
              <template #default="{ row }">
                <el-button v-if="row.status === 1" text type="warning" @click="toggleGift(row, false)">下架</el-button>
                <el-button v-else text type="success" @click="toggleGift(row, true)">上架</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="礼物目录是空的" :image-size="80" />
            </template>
          </el-table>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="AI 积分使用" name="aiPoints">
        <el-row :gutter="16" class="ai-overview">
          <el-col :lg="6" :md="12" :sm="12" :xs="24">
            <el-card class="mb" shadow="never">
              <div class="kpi">
                <span class="kpi-value num out">{{ formatNumber(aiOverview?.totalSpent) }}</span>
                <span class="muted">累计 AI 扣分</span>
              </div>
            </el-card>
          </el-col>
          <el-col :lg="6" :md="12" :sm="12" :xs="24">
            <el-card class="mb" shadow="never">
              <div class="kpi">
                <span class="kpi-value num">{{ formatNumber(aiOverview?.todaySpent) }}</span>
                <span class="muted">今日 AI 扣分</span>
              </div>
            </el-card>
          </el-col>
          <el-col :lg="6" :md="12" :sm="12" :xs="24">
            <el-card class="mb" shadow="never">
              <div class="kpi">
                <span class="kpi-value num">{{ formatNumber(aiOverview?.textSpent) }}</span>
                <span class="muted">文字扣分</span>
              </div>
            </el-card>
          </el-col>
          <el-col :lg="6" :md="12" :sm="12" :xs="24">
            <el-card class="mb" shadow="never">
              <div class="kpi">
                <span class="kpi-value num">{{ formatNumber(aiOverview?.voiceSpent) }}</span>
                <span class="muted">电话扣分</span>
              </div>
            </el-card>
          </el-col>
          <el-col :lg="6" :md="12" :sm="12" :xs="24">
            <el-card class="mb" shadow="never">
              <div class="kpi">
                <span class="kpi-value num">{{ formatNumber(aiOverview?.videoSpent) }}</span>
                <span class="muted">视频扣分</span>
              </div>
            </el-card>
          </el-col>
          <el-col :lg="6" :md="12" :sm="12" :xs="24">
            <el-card class="mb" shadow="never">
              <div class="kpi">
                <span class="kpi-value num">{{ displayValue(aiOverview?.spendUsers) }}</span>
                <span class="muted">扣费人数</span>
              </div>
            </el-card>
          </el-col>
          <el-col :lg="6" :md="12" :sm="12" :xs="24">
            <el-card class="mb" shadow="never">
              <div class="kpi">
                <span class="kpi-value num in">{{ formatNumber(aiOverview?.rechargeTotal) }}</span>
                <span class="muted">全站充值盘子</span>
              </div>
            </el-card>
          </el-col>
          <el-col :lg="6" :md="12" :sm="12" :xs="24">
            <el-card class="mb" shadow="never">
              <div class="kpi">
                <span class="kpi-value num">{{ formatNumber(aiOverview?.balanceTotal) }}</span>
                <span class="muted">全站余额合计</span>
              </div>
            </el-card>
          </el-col>
        </el-row>

        <div class="filters">
          <el-date-picker
            v-model="aiRange"
            :default-time="defaultTime"
            class="range"
            end-placeholder="结束"
            start-placeholder="开始"
            type="datetimerange"
            unlink-panels
            value-format="YYYY-MM-DDTHH:mm:ss"
            @change="reloadAi"
          />
          <el-button :loading="aiLoading" @click="reloadAi">
            <el-icon><Refresh /></el-icon>
            <span>查询</span>
          </el-button>
        </div>

        <el-card shadow="never">
          <el-table v-loading="aiLoading" :data="aiRows">
            <el-table-column label="用户" min-width="160">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.userName || DELETED_NAME }}</span>
                  <span class="muted">#{{ row.userId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column align="right" label="文字次数" width="90">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.textCount) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="电话次数" width="90">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.voiceCount) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="视频次数" width="90">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.videoCount) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="电话分钟" width="90">
              <template #default="{ row }">
                <span class="num muted">{{ formatNumber(row.voiceMinutes) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="视频分钟" width="90">
              <template #default="{ row }">
                <span class="num muted">{{ formatNumber(row.videoMinutes) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="累计扣分" width="110">
              <template #default="{ row }">
                <span class="num strong out">{{ formatNumber(row.totalSpent) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="当前余额" width="100">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.balance) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="最近使用" width="130">
              <template #default="{ row }">
                <span class="num">{{ formatListTime(row.lastUsedTime) }}</span>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="还没有 AI 扣分记录" :image-size="80" />
            </template>
          </el-table>

          <div class="pager">
            <el-pagination
              v-model:current-page="aiQuery.current"
              v-model:page-size="aiQuery.size"
              :page-sizes="[10, 20, 50]"
              :total="aiTotal"
              layout="total, sizes, prev, pager, next"
              @size-change="reloadAi"
              @current-change="loadAiPage"
            />
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="充值套餐" name="package">
        <div class="filters">
          <span class="muted">前台按 sort 升序只展示上架套餐；下架仅前台隐藏，历史流水不受影响</span>
          <span class="grow" />
          <el-button :loading="pkgLoading" @click="loadPackages">
            <el-icon><Refresh /></el-icon>
            <span>刷新</span>
          </el-button>
          <el-button type="primary" @click="openPkgCreate">新增套餐</el-button>
        </div>

        <el-card shadow="never">
          <el-table v-loading="pkgLoading" :data="packages">
            <el-table-column label="排序" width="70">
              <template #default="{ row }">
                <span class="num">{{ displayValue(row.sort) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="套餐" min-width="150">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.name }}</span>
                  <span class="muted">#{{ row.id }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="角标" width="100">
              <template #default="{ row }">
                <el-tag v-if="row.tag" effect="plain" size="small">{{ row.tag }}</el-tag>
                <span v-else class="muted">-</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="价格" width="100">
              <template #default="{ row }">
                <span class="num">{{ yuanText(row.price) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="到账积分" width="110">
              <template #default="{ row }">
                <span class="num strong">{{ formatNumber(row.points) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="赠送" width="90">
              <template #default="{ row }">
                <span class="num in">{{ row.bonus ? '+' + formatNumber(row.bonus) : '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="合计" width="110">
              <template #default="{ row }">
                <span class="num">{{ formatNumber((Number(row.points) || 0) + (Number(row.bonus) || 0)) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="row.status === 1 ? 'success' : 'info'" effect="plain" size="small">
                  {{ row.status === 1 ? '已上架' : '已下架' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column fixed="right" label="操作" width="150">
              <template #default="{ row }">
                <el-button text type="primary" @click="openPkgEdit(row)">编辑</el-button>
                <el-button v-if="row.status === 1" text type="warning" @click="togglePkg(row, false)">下架</el-button>
                <el-button v-else text type="success" @click="togglePkg(row, true)">上架</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="还没有充值套餐" :image-size="80" />
            </template>
          </el-table>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="批量调整" name="batch">
        <div class="filters">
          <span class="muted">给名单里每人同一额度各调一笔；单批上限 200 人，重复 ID 自动去重</span>
        </div>

        <el-alert
          class="hint"
          :closable="false"
          type="error"
          title="批量入账与批量扣减同样是凭空造钱 / 抹钱，且每人一个独立事务——失败不整批回滚"
          description="名单里被冻结、已注销或余额不够扣的号会逐条列在失败明细里，其余人照常落账；所以提交后务必把「失败」那一段抄下来补处理，而不是只看成功数。每笔都会生成独立的 type=adjust 流水并进操作审计。"
        />

        <el-card shadow="never">
          <el-form label-width="88px" @submit.prevent>
            <el-form-item label="用户名单">
              <el-input
                v-model="batch.userIdsText"
                :rows="6"
                placeholder="粘贴用户 ID，换行 / 逗号 / 空格分隔都行"
                type="textarea"
              />
              <div class="muted tip">已识别 {{ batchIds.length }} 个有效 ID（去重后）</div>
            </el-form-item>
            <el-form-item label="变动额">
              <el-input v-model="batch.delta" class="uid" type="number" placeholder="正数加、负数扣" />
              <span class="muted tip" style="margin-left: 8px">每人各调这一笔额度</span>
            </el-form-item>
            <el-form-item label="事由">
              <el-input
                v-model="batch.reason"
                :maxlength="80"
                placeholder="必填，会连同操作人一起写进每人流水备注"
                show-word-limit
                :rows="2"
                type="textarea"
              />
            </el-form-item>
            <el-form-item>
              <el-button :loading="batch.submitting" type="danger" @click="submitBatch">确认批量调整</el-button>
            </el-form-item>
          </el-form>

          <template v-if="batch.result">
            <el-divider />
            <p class="result-line">
              <span class="in strong">成功 {{ batch.result.successCount }}</span>
              <span class="out strong" style="margin-left: 16px">失败 {{ batch.result.failureCount }}</span>
            </p>
            <el-table v-if="batch.result.failures?.length" :data="batch.result.failures" size="small">
              <el-table-column label="失败明细（userId: 原因）" min-width="300">
                <template #default="{ row }">
                  <span class="out">{{ row }}</span>
                </template>
              </el-table-column>
            </el-table>
          </template>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="对账" name="recon">
        <div class="filters">
          <span class="muted">核对①流水合计与②钱包余额是否对得上（余额自洽 / 快照链 / 累计充值 / 负余额四条不变量）</span>
          <el-button :loading="recon.running" type="primary" @click="runReconcile">立即对账</el-button>
        </div>

        <el-alert
          class="hint"
          :closable="false"
          type="info"
          title="对账只发现差异、绝不自动改钱；定时任务每天凌晨跑一轮，受「系统配置 → 钱包对账开关」控制"
          description="「立即对账」不受开关限制、随时可点。发现的差异进下面的差错队列，由人工处置：确认 / 忽略 / 生成调整流水。其中「生成调整流水」对余额不符只补一条不改余额的账本流水使 Σ流水追平当前余额，对累计充值不符只拉平计数——原账本行一个字不动。"
        />

        <el-card shadow="never" class="mb">
          <template #header><span class="strong">对账历史</span></template>
          <el-table v-loading="recon.runsLoading" :data="recon.runs" size="small">
            <el-table-column label="批次号" min-width="180" prop="batchNo" />
            <el-table-column label="触发" width="80">
              <template #default="{ row }">
                <el-tag :type="row.triggerType === 'manual' ? 'warning' : 'info'" effect="plain" size="small">
                  {{ row.triggerType === 'manual' ? '手动' : '定时' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="reconRunStatusType(row.status)" effect="plain" size="small">{{ reconRunStatusLabel(row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="扫描人数" width="100" prop="checkedUsers" />
            <el-table-column label="差异用户" width="100" prop="diffUsers" />
            <el-table-column label="差异条数" width="100">
              <template #default="{ row }">
                <span :class="row.diffCount > 0 ? 'out strong' : ''">{{ row.diffCount }}</span>
              </template>
            </el-table-column>
            <el-table-column label="耗时" width="90">
              <template #default="{ row }">{{ row.costMs }} ms</template>
            </el-table-column>
            <el-table-column label="时间" min-width="160">
              <template #default="{ row }">{{ formatListTime(row.createTime) }}</template>
            </el-table-column>
            <el-table-column label="失败原因" min-width="160" show-overflow-tooltip>
              <template #default="{ row }"><span class="out">{{ row.errorMsg || EMPTY_TEXT }}</span></template>
            </el-table-column>
            <template #empty><el-empty description="还没有对账记录，点右上「立即对账」跑一轮" :image-size="80" /></template>
          </el-table>
          <div class="pager">
            <el-pagination
              v-model:current-page="recon.runQuery.current"
              v-model:page-size="recon.runQuery.size"
              :page-sizes="[10, 20, 50]"
              :total="recon.runTotal"
              layout="total, sizes, prev, pager, next"
              @size-change="reloadRuns"
              @current-change="loadRuns"
            />
          </div>
        </el-card>

        <el-card shadow="never">
          <template #header><span class="strong">差错队列</span></template>
          <div class="filters">
            <el-select v-model="recon.diffQuery.status" class="status" clearable placeholder="全部状态" @change="reloadDiffs">
              <el-option label="待处理" value="pending" />
              <el-option label="已核实" value="confirmed" />
              <el-option label="已修" value="fixed" />
              <el-option label="已忽略" value="ignored" />
            </el-select>
            <el-select v-model="recon.diffQuery.diffType" class="status" clearable placeholder="全部类型" @change="reloadDiffs">
              <el-option v-for="t in RECON_DIFF_TYPES" :key="t.value" :label="t.label" :value="t.value" />
            </el-select>
            <el-input v-model="recon.diffQuery.userId" class="uid" clearable placeholder="按用户 ID" @change="reloadDiffs" />
            <el-button @click="reloadDiffs">查询</el-button>
          </div>
          <el-table v-loading="recon.diffsLoading" :data="recon.diffs" size="small">
            <el-table-column label="类型" width="130">
              <template #default="{ row }">
                <el-tag :type="reconDiffTagType(row.diffType)" effect="plain" size="small">{{ row.diffTypeLabel || row.diffType }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="用户" min-width="150">
              <template #default="{ row }">
                <el-button text type="primary" @click="openWallet(row.userId)">{{ row.userName || DELETED_NAME }} #{{ row.userId }}</el-button>
              </template>
            </el-table-column>
            <el-table-column label="应有值" width="110">
              <template #default="{ row }">{{ formatNumber(row.expectedValue) }}</template>
            </el-table-column>
            <el-table-column label="实际值" width="110">
              <template #default="{ row }">{{ formatNumber(row.actualValue) }}</template>
            </el-table-column>
            <el-table-column label="差值" width="110">
              <template #default="{ row }"><span :class="row.delta > 0 ? 'in' : 'out'">{{ row.delta > 0 ? '+' : '' }}{{ formatNumber(row.delta) }}</span></template>
            </el-table-column>
            <el-table-column label="判据 / 结论" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">{{ row.remark || EMPTY_TEXT }}</template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="reconDiffStatusType(row.status)" effect="plain" size="small">{{ reconDiffStatusLabel(row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="发现时间" min-width="160">
              <template #default="{ row }">{{ formatListTime(row.createTime) }}</template>
            </el-table-column>
            <el-table-column fixed="right" label="处置" width="190">
              <template #default="{ row }">
                <template v-if="row.status === 'pending' || row.status === 'confirmed'">
                  <el-button v-if="reconCanFix(row.diffType) && row.status !== 'fixed'" text type="danger" @click="handleDiff(row, 'fix')">修</el-button>
                  <el-button v-if="row.status === 'pending'" text type="primary" @click="handleDiff(row, 'confirm')">核实</el-button>
                  <el-button text @click="handleDiff(row, 'ignore')">忽略</el-button>
                </template>
                <span v-else class="muted">{{ row.status === 'fixed' ? '已修' : '已忽略' }}</span>
              </template>
            </el-table-column>
            <template #empty><el-empty description="没有匹配的差异" :image-size="80" /></template>
          </el-table>
          <div class="pager">
            <el-pagination
              v-model:current-page="recon.diffQuery.current"
              v-model:page-size="recon.diffQuery.size"
              :page-sizes="[10, 20, 50]"
              :total="recon.diffTotal"
              layout="total, sizes, prev, pager, next"
              @size-change="reloadDiffs"
              @current-change="loadDiffs"
            />
          </div>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <!-- 单人钱包档案：详情接口回同一个 AdminWalletDTO，顺带最近 10 条流水 -->
    <el-dialog v-model="detail.visible" :title="`钱包档案：#${detail.userId}`" width="720px">
      <div v-loading="detail.loading">
        <el-empty
          v-if="detail.loaded && !detail.wallet"
          description="该用户从未开过钱包行（读一次不会顺手建行）"
          :image-size="80"
        />
        <template v-else-if="detail.wallet">
          <el-descriptions :column="2" border class="block">
            <el-descriptions-item label="用户">
              {{ detail.wallet.nickname || DELETED_NAME }} #{{ detail.wallet.userId }}
            </el-descriptions-item>
            <el-descriptions-item label="余额">
              <span class="num strong">{{ formatNumber(detail.wallet.balance) }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="累计充值">
              <span class="num">{{ formatNumber(detail.wallet.totalRecharged) }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="累计消费">
              <span class="num">{{ formatNumber(detail.wallet.totalConsumed) }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="最近签到">{{ detail.wallet.signLastDate || EMPTY_TEXT }}</el-descriptions-item>
            <el-descriptions-item label="资金状态">
              <el-tag :type="detail.wallet.frozen === 1 ? 'danger' : 'success'" effect="plain" size="small">
                {{ detail.wallet.frozen === 1 ? '已冻结' : '正常' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="建档 / 变动">
              <span class="num">{{ formatListTime(detail.wallet.createTime) }} → {{ formatListTime(detail.wallet.updateTime) }}</span>
            </el-descriptions-item>
          </el-descriptions>

          <h4 class="sub-title">最近 10 条流水</h4>
          <el-table :data="detail.wallet.recentTransactions || []" size="small">
            <el-table-column label="时间" width="120">
              <template #default="{ row }">
                <span class="num">{{ formatListTime(row.createTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="100">
              <template #default="{ row }">
                <el-tag :type="txTypeTag(row.type)" effect="plain" size="small">{{ txTypeText(row.type) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column align="right" label="变动额" width="100">
              <template #default="{ row }">
                <span class="num" :class="netClass(row.amount)">{{ signedAmount(row.amount) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="余额" width="100">
              <template #default="{ row }">
                <span class="num">{{ formatNumber(row.balanceAfter) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="备注" min-width="180" show-overflow-tooltip>
              <template #default="{ row }">
                <span>{{ row.remark || EMPTY_TEXT }}</span>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="还没有一笔流水" :image-size="60" />
            </template>
          </el-table>
        </template>
      </div>
      <template #footer>
        <el-button @click="detail.visible = false">关闭</el-button>
        <el-button
          v-if="detail.wallet"
          type="warning"
          @click="openAdjust(detail.wallet, detail.userId)"
        >
          调整余额
        </el-button>
      </template>
    </el-dialog>

    <!-- 调账：后台唯一改别人钱的入口，所以把「改完会变成几」当场算给对方看 -->
    <el-dialog v-model="adjust.visible" title="调整余额" width="460px">
      <el-form label-width="88px" @submit.prevent>
        <el-form-item label="用户">
          {{ adjust.row?.nickname || DELETED_NAME }} #{{ adjust.userId }}
        </el-form-item>
        <el-form-item label="当前余额">
          <span class="num strong">{{ formatNumber(adjust.row?.balance) }}</span>
        </el-form-item>
        <el-form-item label="变动额">
          <el-input v-model="adjust.delta" type="number" placeholder="正数加、负数扣" />
          <div class="muted tip">
            调整后约 {{ formatNumber(previewBalance) }} 积分。扣减不允许把余额调成负数——
            那条不变量是账本可信赖的前提，给管理员开后门等于取消它。
          </div>
        </el-form-item>
        <el-form-item label="事由">
          <el-input
            v-model="adjust.reason"
            :maxlength="80"
            placeholder="必填，会连同操作人一起写进流水备注"
            show-word-limit
            type="textarea"
            :rows="2"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="adjust.visible = false">取消</el-button>
        <el-button :loading="adjust.submitting" type="warning" @click="submitAdjust">确认调整</el-button>
      </template>
    </el-dialog>

    <!-- 冻结 / 解冻：资金总闸，扣上后充值、送礼、转账乃至后台调账全被拦 -->
    <el-dialog v-model="freeze.visible" :title="freeze.on ? '冻结资金功能' : '解冻资金功能'" width="460px">
      <el-form label-width="88px" @submit.prevent>
        <el-form-item label="用户">
          {{ freeze.row?.nickname || DELETED_NAME }} #{{ freeze.userId }}
        </el-form-item>
        <el-form-item label="事由">
          <el-input
            v-model="freeze.reason"
            :maxlength="80"
            placeholder="必填，进操作审计与日志"
            show-word-limit
            :rows="2"
            type="textarea"
          />
        </el-form-item>
      </el-form>
      <div class="muted tip">
        {{
          freeze.on
            ? '冻结后该用户的充值、送礼、转账入口全部停摆，后台调账也会被一并拦下（风控优先，先解冻再调账）。'
            : '解冻后上述入口立即恢复，无需补数据——账本一直没动，只是闸门拉开。'
        }}
      </div>
      <template #footer>
        <el-button @click="freeze.visible = false">取消</el-button>
        <el-button :loading="freeze.submitting" :type="freeze.on ? 'danger' : 'success'" @click="submitFreeze">
          确认{{ freeze.on ? '冻结' : '解冻' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 流水异常标记：写附表 im_wallet_tx_flag，账本本体不动 -->
    <el-dialog v-model="flag.visible" title="流水异常标记" width="460px">
      <div v-if="flag.row" class="muted tip block">标记的是流水 #{{ flag.txId }}（{{ flag.row.nickname || DELETED_NAME }} 的{{ txTypeText(flag.row.type) }}），只进附表，不改账本行。</div>
      <el-form label-width="88px" @submit.prevent>
        <el-form-item label="状态">
          <el-radio-group v-model="flag.status">
            <el-radio :value="1">疑似异常</el-radio>
            <el-radio :value="2">已核实</el-radio>
            <el-radio :value="0">撤销标记</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="flag.status !== 0" label="事由">
          <el-input
            v-model="flag.reason"
            :maxlength="120"
            placeholder="必填，列表悬浮标记列时展示"
            show-word-limit
            :rows="2"
            type="textarea"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="flag.visible = false">取消</el-button>
        <el-button :loading="flag.submitting" type="primary" @click="submitFlag">保存标记</el-button>
      </template>
    </el-dialog>

    <!-- 充值套餐新增 / 编辑：price 存分，表单按元录入后换算；到账 = points + bonus -->
    <el-dialog v-model="pkgDialog.visible" :title="pkgDialog.edit ? '编辑套餐' : '新增套餐'" width="480px">
      <el-form label-width="90px" @submit.prevent>
        <el-form-item label="套餐名">
          <el-input v-model="pkgForm.name" :maxlength="20" show-word-limit placeholder="如：标准包" />
        </el-form-item>
        <el-form-item label="价格（元）">
          <el-input v-model="pkgForm.priceYuan" type="number" placeholder="展示价，仅模拟支付用，可填小数" />
        </el-form-item>
        <el-form-item label="到账积分">
          <el-input v-model="pkgForm.points" type="number" placeholder="基础到账积分，正整数" />
        </el-form-item>
        <el-form-item label="赠送积分">
          <el-input v-model="pkgForm.bonus" type="number" placeholder="额外赠送，可为 0" />
        </el-form-item>
        <el-form-item label="角标">
          <el-input v-model="pkgForm.tag" :maxlength="8" placeholder="如：最划算，可留空" />
        </el-form-item>
        <el-form-item label="排序">
          <el-input v-model="pkgForm.sort" type="number" placeholder="升序展示" />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="pkgForm.status">
            <el-radio :value="1">上架</el-radio>
            <el-radio :value="0">下架</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="pkgDialog.visible = false">取消</el-button>
        <el-button :loading="pkgDialog.submitting" type="primary" @click="submitPkg">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adjustWalletBalance,
  adminWalletBatchAdjust,
  adminWalletSetFrozen,
  adminWalletTxExport,
  adminWalletTxFlag,
  fetchGiftCatalog,
  fetchGiftRecordPage,
  fetchWalletAiPage,
  fetchWalletAiOverview,
  fetchWalletDetail,
  fetchWalletOverview,
  fetchWalletPage,
  fetchWalletTxPage,
  fetchRechargePackages,
  saveRechargePackage,
  setRechargePackageStatus,
  runWalletReconcile,
  fetchReconRuns,
  fetchReconDiffs,
  handleReconDiff,
  setGiftStatus
} from '@/api/admin'
import { EMPTY_TEXT, displayValue, formatDateTime, formatListTime, formatNumber } from '@/utils/format'

/**
 * 资金管理（四期第五批 + V1.0.11 资金运营台）。
 *
 * 五个页签是同一条钱路上的五种切法：谁有多少（台账）、每一笔怎么动的（账本流水）、
 * 礼物流向（送礼流水）、礼簿本身（目录）、批量发钱/扣钱（批量调整）。顶部那八个数字是全站口径，与页签里的筛选条件无关，
 * 所以它只人手刷新——那几个 SUM 走的是全表扫描，轮询等于把 COUNT 直接打到库上。
 *
 * 危险按钮是「调账」与「批量调整」，因此前者做成会当场算出结果的对话框，
 * 后者把失败明细逐行摊开：不整批回滚的代价就是必须看见没成功的那几个名字。
 * 冻结是总闸（frozen 列 + 行内开关），标记是附表（账本本体只增不改）。
 */

/** 用户注销后 im_user 那行没了，但钱包行与流水行还在：说「已注销」而不是画个空 */
const DELETED_NAME = '已注销用户'

const TX_TYPES = [
  { value: 'recharge', label: '充值' },
  { value: 'gift', label: '送礼' },
  { value: 'checkin', label: '签到' },
  { value: 'adjust', label: '后台调整' },
  { value: 'transfer', label: '转账' },
  { value: 'packet', label: '红包' },
  { value: 'refund', label: '红包退回' },
  { value: 'live_pay', label: '付费入场' },
  { value: 'ai_text', label: 'AI 文字' },
  { value: 'ai_voice', label: 'AI 电话' },
  { value: 'ai_video', label: 'AI 视频' }
]

/** 对账差异类型：与后端 WalletReconDiff.TYPE_* 一致，人话标签供筛选下拉用 */
const RECON_DIFF_TYPES = [
  { value: 'BALANCE_MISMATCH', label: '余额与流水不符' },
  { value: 'SNAPSHOT_BREAK', label: '余额快照断链' },
  { value: 'RECHARGE_MISMATCH', label: '累计充值不符' },
  { value: 'NEGATIVE_BALANCE', label: '负余额' }
]

const tab = ref('wallet')
const overview = ref(null)
const overviewLoading = ref(false)

const wallets = ref([])
const walletTotal = ref(0)
const walletLoading = ref(false)
const walletQuery = reactive({ keyword: '', userId: '', minBalance: '', current: 1, size: 20 })

const txs = ref([])
const txTotal = ref(0)
const txLoading = ref(false)
const txLoaded = ref(false)
const txQuery = reactive({ userId: '', type: undefined, keyword: '', minusOnly: false, current: 1, size: 20 })
const txRange = ref(null)

const giftRecords = ref([])
const giftRecordTotal = ref(0)
const giftRecordLoading = ref(false)
const giftRecordLoaded = ref(false)
const giftRecordQuery = reactive({ roomId: '', senderId: '', receiverId: '', current: 1, size: 20 })
const giftRecordRange = ref(null)

const gifts = ref([])
const giftLoading = ref(false)
const giftLoaded = ref(false)

const exporting = ref(false)
const batch = reactive({ userIdsText: '', delta: '', reason: '', submitting: false, result: null })
const freeze = reactive({ visible: false, submitting: false, userId: null, row: null, on: true, reason: '' })
const flag = reactive({ visible: false, submitting: false, txId: null, row: null, status: 1, reason: '' })

/* 钱包对账（V1.0.23）：历史与差错队列各自分页，首次点开「对账」页签才取数 */
const recon = reactive({
  running: false,
  loaded: false,
  runs: [],
  runTotal: 0,
  runsLoading: false,
  runQuery: { current: 1, size: 20 },
  diffs: [],
  diffTotal: 0,
  diffsLoading: false,
  diffQuery: { status: undefined, diffType: undefined, userId: '', current: 1, size: 20 }
})

/** el-date-picker 的范围端点：开始那天取 00:00:00、结束那天取 23:59:59，不然「今天」会漏掉一整天 */
const defaultTime = [new Date(2000, 0, 1, 0, 0, 0), new Date(2000, 0, 1, 23, 59, 59)]

const detail = reactive({ visible: false, loading: false, loaded: false, userId: null, wallet: null })
const adjust = reactive({ visible: false, submitting: false, userId: null, row: null, delta: '', reason: '' })

const previewBalance = computed(() => {
  const base = Number(adjust.row?.balance ?? 0)
  const delta = Number(adjust.delta)
  return Number.isFinite(delta) && adjust.delta !== '' ? base + delta : base
})

async function loadOverview() {
  overviewLoading.value = true
  try {
    overview.value = await fetchWalletOverview()
  } catch {
    // 接口层已弹提示：数字取不到时保留上一次的，别让一屏空白替一条错误说话
  } finally {
    overviewLoading.value = false
  }
}

/** 只把纯数字送进后端那些 Long 字段：塞一句昵称会在参数绑定阶段就报错，而报错信息看不出是哪一格 */
function digitsOrUndefined(value) {
  const text = String(value ?? '').trim()
  return /^\d+$/.test(text) ? text : undefined
}

function numberOrUndefined(value) {
  const text = String(value ?? '').trim()
  return /^\d+$/.test(text) ? text : undefined
}

async function loadWallets() {
  walletLoading.value = true
  try {
    const page = await fetchWalletPage({
      keyword: walletQuery.keyword || undefined,
      userId: digitsOrUndefined(walletQuery.userId),
      minBalance: numberOrUndefined(walletQuery.minBalance),
      current: walletQuery.current,
      size: walletQuery.size
    })
    wallets.value = page.records || []
    walletTotal.value = Number(page.total) || 0
  } catch {
    // 提示已由 request.js 弹过；保留上一次的结果
  } finally {
    walletLoading.value = false
  }
}

function reloadWallets() {
  walletQuery.current = 1
  loadWallets()
}

async function loadTxs() {
  txLoading.value = true
  try {
    const page = await fetchWalletTxPage({
      userId: digitsOrUndefined(txQuery.userId),
      type: txQuery.type || undefined,
      keyword: txQuery.keyword || undefined,
      minusOnly: txQuery.minusOnly || undefined,
      startTime: txRange.value?.[0] || undefined,
      endTime: txRange.value?.[1] || undefined,
      current: txQuery.current,
      size: txQuery.size
    })
    txs.value = page.records || []
    txTotal.value = Number(page.total) || 0
    txLoaded.value = true
  } catch {
    // 同上
  } finally {
    txLoading.value = false
  }
}

function reloadTxs() {
  txQuery.current = 1
  loadTxs()
}

async function loadGiftRecords() {
  giftRecordLoading.value = true
  try {
    const page = await fetchGiftRecordPage({
      roomId: digitsOrUndefined(giftRecordQuery.roomId),
      senderId: digitsOrUndefined(giftRecordQuery.senderId),
      receiverId: digitsOrUndefined(giftRecordQuery.receiverId),
      startTime: giftRecordRange.value?.[0] || undefined,
      endTime: giftRecordRange.value?.[1] || undefined,
      current: giftRecordQuery.current,
      size: giftRecordQuery.size
    })
    giftRecords.value = page.records || []
    giftRecordTotal.value = Number(page.total) || 0
    giftRecordLoaded.value = true
  } catch {
    // 直播模块没装配时后端会明确报错而不是回空列表，这里只需保留上一次结果
  } finally {
    giftRecordLoading.value = false
  }
}

function reloadGiftRecords() {
  giftRecordQuery.current = 1
  loadGiftRecords()
}

async function loadGifts() {
  giftLoading.value = true
  try {
    gifts.value = (await fetchGiftCatalog()) || []
    giftLoaded.value = true
  } catch {
    // 同上
  } finally {
    giftLoading.value = false
  }
}

/** 三个非默认页签首次点开才取数：一屏多个列表同时打多个请求，其中几个多半这一趟不会看（批量页签纯表单无需取数） */
function onTabChange(name) {
  if (name === 'tx' && !txLoaded.value) {
    loadTxs()
  } else if (name === 'giftRecord' && !giftRecordLoaded.value) {
    loadGiftRecords()
  } else if (name === 'gift' && !giftLoaded.value) {
    loadGifts()
  } else if (name === 'aiPoints' && !aiLoaded.value) {
    loadAiOverview()
    loadAiPage()
  } else if (name === 'package' && !pkgLoaded.value) {
    loadPackages()
  } else if (name === 'recon' && !recon.loaded) {
    recon.loaded = true
    loadRuns()
    loadDiffs()
  }
}

/* ==================== 钱包对账（V1.0.23） ==================== */

function reconRunStatusLabel(status) {
  return { running: '进行中', done: '已完成', failed: '失败' }[status] || status
}
function reconRunStatusType(status) {
  return { running: 'warning', done: 'success', failed: 'danger' }[status] || 'info'
}
function reconDiffStatusLabel(status) {
  return { pending: '待处理', confirmed: '已核实', fixed: '已修', ignored: '已忽略' }[status] || status
}
function reconDiffStatusType(status) {
  return { pending: 'danger', confirmed: 'warning', fixed: 'success', ignored: 'info' }[status] || 'info'
}
function reconDiffTagType(diffType) {
  return { BALANCE_MISMATCH: 'danger', SNAPSHOT_BREAK: 'warning', RECHARGE_MISMATCH: 'primary', NEGATIVE_BALANCE: 'danger' }[diffType] || 'info'
}
/** 只有余额不符与累计充值不符支持生成调整流水（与后端 applyFix 口径一致） */
function reconCanFix(diffType) {
  return diffType === 'BALANCE_MISMATCH' || diffType === 'RECHARGE_MISMATCH'
}

async function loadRuns() {
  recon.runsLoading = true
  try {
    const page = await fetchReconRuns({ current: recon.runQuery.current, size: recon.runQuery.size })
    recon.runs = page.records || []
    recon.runTotal = Number(page.total) || 0
  } catch {
    // 提示已由 request.js 弹过；保留上一次结果
  } finally {
    recon.runsLoading = false
  }
}

function reloadRuns() {
  recon.runQuery.current = 1
  loadRuns()
}

async function loadDiffs() {
  recon.diffsLoading = true
  try {
    const page = await fetchReconDiffs({
      status: recon.diffQuery.status || undefined,
      diffType: recon.diffQuery.diffType || undefined,
      userId: digitsOrUndefined(recon.diffQuery.userId),
      current: recon.diffQuery.current,
      size: recon.diffQuery.size
    })
    recon.diffs = page.records || []
    recon.diffTotal = Number(page.total) || 0
  } catch {
    // 同上
  } finally {
    recon.diffsLoading = false
  }
}

function reloadDiffs() {
  recon.diffQuery.current = 1
  loadDiffs()
}

async function runReconcile() {
  recon.running = true
  try {
    const run = await runWalletReconcile()
    ElMessage.success(`对账完成：扫描 ${run.checkedUsers} 人，发现 ${run.diffCount} 条差异`)
    reloadRuns()
    reloadDiffs()
  } catch {
    // 抢不到锁（13030）等失败已由接口层弹提示
  } finally {
    recon.running = false
  }
}

async function handleDiff(row, action) {
  const label = { confirm: '标记为已核实', ignore: '忽略', fix: '生成调整流水' }[action] || action
  const tip = action === 'fix'
    ? `将对用户 #${row.userId} 的「${row.diffTypeLabel || row.diffType}」生成调整流水（不改余额、只补账本或拉平计数），确认？`
    : `确认${label}这条差异？`
  try {
    await ElMessageBox.confirm(tip, '处置确认', { type: action === 'fix' ? 'warning' : 'info' })
  } catch {
    return
  }
  try {
    await handleReconDiff(row.id, action)
    ElMessage.success('已处置')
    loadDiffs()
    loadRuns()
  } catch {
    // 提示已由 request.js 弹过
  }
}

async function openWallet(userId) {
  detail.userId = userId
  detail.wallet = null
  detail.loaded = false
  detail.visible = true
  detail.loading = true
  try {
    detail.wallet = await fetchWalletDetail(userId)
    detail.loaded = true
  } catch {
    // 拉失败时保留空态：档案是附加信息，列表那一行才是事实来源
  } finally {
    detail.loading = false
  }
}

function openAdjust(row, userId = undefined) {
  adjust.userId = userId ?? row.userId
  adjust.row = row
  adjust.delta = ''
  adjust.reason = ''
  adjust.visible = true
}

async function submitAdjust() {
  const delta = Number(adjust.delta)
  if (!Number.isFinite(delta) || delta === 0 || !Number.isInteger(delta)) {
    ElMessage.warning('请输入非零整数变动额')
    return
  }
  if (!String(adjust.reason || '').trim()) {
    ElMessage.warning('请填写调账事由')
    return
  }
  try {
    await ElMessageBox.confirm(
      `将 #${adjust.userId} 的余额 ${formatNumber(adjust.row?.balance)} 调整为 ` +
        `${formatNumber(previewBalance.value)} 积分（${delta > 0 ? '入账' : '扣减'} ${Math.abs(delta)}）。` +
        `这一步会立刻产生一条 type=adjust 的流水，事后无法撤销，只能再调回去。`,
      '确认调整余额',
      { confirmButtonText: '确认调整', cancelButtonText: '取消', type: 'error' }
    )
  } catch {
    return
  }
  adjust.submitting = true
  try {
    const updated = await adjustWalletBalance(adjust.userId, delta, adjust.reason.trim())
    // 后端带回调整后的最新档案，就地刷那一行，不再重拉整页
    if (updated) {
      const row = wallets.value.find((item) => item.userId === updated.userId)
      if (row) {
        Object.assign(row, updated)
      }
      if (detail.visible && detail.wallet?.userId === updated.userId) {
        detail.wallet = updated
      }
    }
    adjust.visible = false
    ElMessage.success('余额已调整')
  } catch {
    // 余额不足（会被后端拦成「扣减超出余额」）等已由接口层弹提示
  } finally {
    adjust.submitting = false
  }
}

async function toggleGift(row, onShelf) {
  try {
    const updated = await setGiftStatus(row.giftId, onShelf)
    if (updated) {
      Object.assign(row, updated)
    } else {
      loadGifts()
    }
  } catch {
    // 接口层已弹提示（礼物 ID 不存在回 13003）
  }
}

/* ==================== 资金运营台（V1.0.11） ==================== */

/** 粘贴进来的名单按非数字切分，过滤空段并去重：只滤纯数字，非数字段（昵称、表头）直接丢 */
const batchIds = computed(() => {
  const parts = String(batch.userIdsText || '').split(/[^0-9]+/).filter((item) => item)
  return [...new Set(parts)]
})

async function submitBatch() {
  const delta = Number(batch.delta)
  if (!batchIds.value.length) {
    ElMessage.warning('请先粘贴至少一个用户 ID')
    return
  }
  if (batchIds.value.length > 200) {
    ElMessage.warning('单批上限 200 人，当前 ' + batchIds.value.length + ' 个，请拆批提交')
    return
  }
  if (!Number.isInteger(delta) || delta === 0) {
    ElMessage.warning('请输入非零整数变动额')
    return
  }
  if (!String(batch.reason || '').trim()) {
    ElMessage.warning('请填写批量调整事由')
    return
  }
  try {
    await ElMessageBox.confirm(
      `将给 ${batchIds.value.length} 个账号各${delta > 0 ? '入账' : '扣减'} ${Math.abs(delta)} 积分，`
        + '合计' + (delta > 0 ? '凭空造出' : '抹掉') + ` ${formatNumber(Math.abs(delta) * batchIds.value.length)}。`
        + '每人一个独立事务，失败不整批回滚，这一步无法撤销。',
      '确认批量调整',
      { confirmButtonText: '确认执行', cancelButtonText: '取消', type: 'error' }
    )
  } catch {
    return
  }
  batch.submitting = true
  try {
    batch.result = await adminWalletBatchAdjust(batchIds.value.join(','), delta, batch.reason.trim())
    ElMessage.success(`批量调整完成：成功 ${batch.result.successCount}，失败 ${batch.result.failureCount}`)
    // 台账页签若已加载过就重拉，把新余额带回去
    if (wallets.value.length) {
      loadWallets()
    }
  } catch {
    // 接口层已弹提示；上一次结果不清空，方便对照重提
  } finally {
    batch.submitting = false
  }
}

function openFreeze(row, on) {
  freeze.userId = row.userId
  freeze.row = row
  freeze.on = on
  freeze.reason = ''
  freeze.visible = true
}

async function submitFreeze() {
  if (!String(freeze.reason || '').trim()) {
    ElMessage.warning('请填写冻结/解冻事由')
    return
  }
  freeze.submitting = true
  try {
    const updated = await adminWalletSetFrozen(freeze.userId, freeze.on, freeze.reason.trim())
    const row = wallets.value.find((item) => item.userId === freeze.userId)
    if (row) {
      row.frozen = freeze.on ? 1 : 0
    }
    if (detail.visible && detail.wallet?.userId === freeze.userId) {
      detail.wallet = updated || { ...detail.wallet, frozen: freeze.on ? 1 : 0 }
    }
    freeze.visible = false
    ElMessage.success(freeze.on ? '资金功能已冻结' : '资金功能已解冻')
  } catch {
    // 接口层已弹提示
  } finally {
    freeze.submitting = false
  }
}

function openFlag(row) {
  flag.txId = row.txId
  flag.row = row
  // 已有标记时回填当前状态与事由，方便改成「已核实」或直接撤销
  flag.status = row.flagStatus === 1 || row.flagStatus === 2 ? row.flagStatus : 1
  flag.reason = row.flagReason || ''
  flag.visible = true
}

async function submitFlag() {
  if (flag.status !== 0 && !String(flag.reason || '').trim()) {
    ElMessage.warning('非撤销的标记必须写清事由')
    return
  }
  flag.submitting = true
  try {
    const vo = await adminWalletTxFlag(flag.txId, flag.status, String(flag.reason || '').trim() || undefined)
    const row = txs.value.find((item) => item.txId === flag.txId)
    if (row) {
      // 撤销时后端回 status=0，列表侧按「无标记」展示
      row.flagStatus = vo ? vo.status : 0
      row.flagReason = vo?.reason || ''
    }
    flag.visible = false
    ElMessage.success('标记已保存')
  } catch {
    // 流水不存在/参数越界等已由接口层弹提示
  } finally {
    flag.submitting = false
  }
}

/** 导出按当前筛选条件全量拉（不是只导当页），上限 5 万行由后端夹 */
function txFilterParams() {
  return {
    userId: digitsOrUndefined(txQuery.userId),
    type: txQuery.type || undefined,
    keyword: txQuery.keyword || undefined,
    minusOnly: txQuery.minusOnly || undefined,
    startTime: txRange.value?.[0] || undefined,
    endTime: txRange.value?.[1] || undefined
  }
}

async function downloadTx() {
  exporting.value = true
  try {
    const { blob, truncated } = await adminWalletTxExport(txFilterParams())
    const stamp = new Date().toISOString().slice(0, 19).replace(/[-:T]/g, '')
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `wallet-tx-${stamp}.csv`
    a.click()
    URL.revokeObjectURL(url)
    if (truncated) {
      ElMessage.warning('命中 5 万行上限，仅导出最近部分，请收窄时间窗分批导')
    } else {
      ElMessage.success('CSV 已开始下载')
    }
  } catch (err) {
    ElMessage.error(err?.message || '导出失败')
  } finally {
    exporting.value = false
  }
}

function txTypeText(type) {
  return TX_TYPES.find((item) => item.value === type)?.label || type || EMPTY_TEXT
}

/**
 * 类型标签的颜色：入账类绿、扣减类红、后台调整黄。
 *
 * 按「钱往哪边走」上色而不是按类型上色，是因为读这一屏的人关心的是「今天谁的钱少了」，
 * 而不是这是第几号枚举。adjust 单独一种颜色是刻意醒目——它是唯一一条不是用户自己动的行。
 */
function txTypeTag(type) {
  switch (type) {
    case 'recharge':
    case 'checkin':
    case 'refund':
      return 'success'
    case 'adjust':
      return 'warning'
    case 'gift':
    case 'transfer':
    case 'packet':
    case 'live_pay':
      return 'danger'
    case 'ai_text':
    case 'ai_voice':
    case 'ai_video':
      return 'danger'
    default:
      return 'info'
  }
}

/** 带符号金额：0 也写「+0」而不是「0」，账本里一个不带方向的 0 会让人以为是显示故障 */
function signedAmount(value) {
  if (value === null || value === undefined || value === '') {
    return EMPTY_TEXT
  }
  const num = Number(value)
  if (!Number.isFinite(num)) {
    return String(value)
  }
  const text = formatNumber(Math.abs(num))
  return num > 0 ? `+${text}` : num < 0 ? `-${text}` : `+${text}`
}

function netClass(value) {
  const num = Number(value)
  if (!Number.isFinite(num) || num === 0) {
    return ''
  }
  return num > 0 ? 'in' : 'out'
}

function kindText(kind) {
  if (kind === 'effect') {
    return '特效'
  }
  if (kind === 'normal') {
    return '普通'
  }
  return kind || EMPTY_TEXT
}

/**
 * ref_id 的语义随类型变（ImConstants 里那段注释是唯一口径）：转账存对方用户 ID、
 * 红包与退回存红包 ID、送礼与入场费存房间 ID。原样贴一串雪花 ID 等于没贴，
 * 所以按类型给它一个前缀，让读的人知道这个数字该往哪张表里去查。
 */
function refText(row) {
  if (row.refId === null || row.refId === undefined) {
    return EMPTY_TEXT
  }
  switch (row.type) {
    case 'transfer':
      return `对方 #${row.refId}`
    case 'packet':
    case 'refund':
      return `红包 #${row.refId}`
    case 'gift':
    case 'live_pay':
      return `房间 #${row.refId}`
    default:
      return `#${row.refId}`
  }
}

/* ==================== AI 积分使用与充值套餐（V1.0.14，沿用权限点 system:wallet） ==================== */

const aiOverview = ref(null)
const aiOverviewLoading = ref(false)
const aiRows = ref([])
const aiTotal = ref(0)
const aiLoading = ref(false)
const aiLoaded = ref(false)
const aiQuery = reactive({ current: 1, size: 20 })
const aiRange = ref(null)

const packages = ref([])
const pkgLoading = ref(false)
const pkgLoaded = ref(false)
const pkgDialog = reactive({ visible: false, submitting: false, edit: false })
const pkgForm = reactive({ id: null, name: '', priceYuan: '', points: '', bonus: 0, tag: '', sort: 0, status: 1 })

async function loadAiOverview() {
  aiOverviewLoading.value = true
  try {
    aiOverview.value = await fetchWalletAiOverview()
  } catch {
    // 接口层已弹提示，保留上一次数字
  } finally {
    aiOverviewLoading.value = false
  }
}

async function loadAiPage() {
  aiLoading.value = true
  try {
    const page = await fetchWalletAiPage({
      startTime: aiRange.value?.[0] || undefined,
      endTime: aiRange.value?.[1] || undefined,
      current: aiQuery.current,
      size: aiQuery.size
    })
    aiRows.value = page.records || []
    aiTotal.value = Number(page.total) || 0
    aiLoaded.value = true
  } catch {
    // 保留上一次
  } finally {
    aiLoading.value = false
  }
}

function reloadAi() {
  aiQuery.current = 1
  loadAiPage()
}

async function loadPackages() {
  pkgLoading.value = true
  try {
    packages.value = (await fetchRechargePackages()) || []
    pkgLoaded.value = true
  } catch {
    // 保留上一次
  } finally {
    pkgLoading.value = false
  }
}

function openPkgCreate() {
  pkgDialog.edit = false
  Object.assign(pkgForm, {
    id: null,
    name: '',
    priceYuan: '',
    points: '',
    bonus: 0,
    tag: '',
    sort: packages.value.length + 1,
    status: 1
  })
  pkgDialog.visible = true
}

function openPkgEdit(row) {
  pkgDialog.edit = true
  Object.assign(pkgForm, {
    id: row.id,
    name: row.name,
    priceYuan: row.price != null ? String(row.price / 100) : '',
    points: row.points,
    bonus: row.bonus ?? 0,
    tag: row.tag || '',
    sort: row.sort ?? 0,
    status: row.status
  })
  pkgDialog.visible = true
}

async function submitPkg() {
  if (!String(pkgForm.name || '').trim()) {
    ElMessage.warning('请填写套餐名')
    return
  }
  const price = Math.round(Number(pkgForm.priceYuan) * 100)
  const points = Number(pkgForm.points)
  const bonus = Number(pkgForm.bonus) || 0
  if (!Number.isFinite(price) || price < 0) {
    ElMessage.warning('价格（元）不合法')
    return
  }
  if (!Number.isInteger(points) || points <= 0) {
    ElMessage.warning('到账积分须为正整数')
    return
  }
  if (!Number.isInteger(bonus) || bonus < 0) {
    ElMessage.warning('赠送积分不合法')
    return
  }
  pkgDialog.submitting = true
  try {
    await saveRechargePackage({
      id: pkgForm.id,
      name: pkgForm.name.trim(),
      price,
      points,
      bonus,
      tag: String(pkgForm.tag || '').trim() || undefined,
      sort: Number(pkgForm.sort) || 0,
      status: pkgForm.status
    })
    ElMessage.success(pkgDialog.edit ? '套餐已保存' : '套餐已新增')
    pkgDialog.visible = false
    loadPackages()
  } catch {
    // 接口层已弹提示
  } finally {
    pkgDialog.submitting = false
  }
}

async function togglePkg(row, onShelf) {
  try {
    await setRechargePackageStatus(row.id, onShelf)
    row.status = onShelf ? 1 : 0
    ElMessage.success(onShelf ? '已上架' : '已下架')
  } catch {
    // 接口层已弹提示
  }
}

/** 展示价格：库内单位为分，前端按元两位小数呈现 */
function yuanText(price) {
  if (price === null || price === undefined || price === '') {
    return EMPTY_TEXT
  }
  const num = Number(price)
  if (!Number.isFinite(num)) {
    return String(price)
  }
  return '¥' + (num / 100).toFixed(2)
}

onMounted(() => {
  loadOverview()
  loadWallets()
})
</script>

<style scoped>
.page-title {
  font-size: 18px;
  margin: 0;
}

.mb {
  margin-bottom: 16px;
}

.hint {
  margin-bottom: 16px;
}

.kpi {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.kpi-value {
  font-size: 26px;
  font-weight: 600;
}

.kpi-value.warning {
  color: #e6a23c;
}

.overview {
  margin-bottom: -8px;
}

.ai-overview {
  margin-bottom: 4px;
}

.stack {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.filters {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.filters .grow {
  flex: 1;
}

.keyword {
  width: 220px;
}

.status {
  width: 130px;
}

.uid {
  width: 160px;
}

.range {
  width: 340px;
}

.code {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
}

.strong {
  font-weight: 600;
}

.in {
  color: #67c23a;
}

.out {
  color: #f56c6c;
}

.gift-icon {
  font-size: 18px;
  margin-right: 4px;
}

.block {
  margin-bottom: 16px;
}

.sub-title {
  align-items: center;
  display: flex;
  font-size: 14px;
  margin: 0 0 8px;
}

.tip {
  line-height: 1.6;
  margin-top: 4px;
}

.hint-icon {
  color: #909399;
  margin-left: 2px;
}

.result-line {
  font-size: 14px;
  margin: 0 0 12px;
}
</style>
