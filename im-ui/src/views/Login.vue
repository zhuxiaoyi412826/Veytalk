<template>
  <div class="login">
    <div class="login__card">
      <div class="login__brand">
        <h1 class="login__title">IM 即时通讯</h1>
        <p class="login__subtitle">单聊 · 消息回执 · 多端同步</p>
      </div>

      <!-- ==================== 双栏布局：左扫码、右账号类登录（抖音式） ==================== -->
      <div class="login__body">
        <!-- 左：扫码登录（本机出码 + 轮询，手机 APP 确认授权） -->
        <div class="login__side login__side--qr">
          <div class="login__qr-head">
            <span class="login__side-title">扫码登录</span>
            <el-popover placement="bottom" :width="250" trigger="click">
              <template #reference>
                <el-button link size="small" class="login__qr-help">如何扫码</el-button>
              </template>
              <div class="login__qr-help-body">
                1. 打开手机上的 <b>IM APP</b><br />
                2. 点击左上角的「扫一扫」<br />
                3. 对准下方二维码，在手机上点确认登录
              </div>
            </el-popover>
          </div>

          <div class="login__qr">
            <div v-loading="qr.loading" class="login__qr-box">
              <img v-if="qr.image && !qr.failed" :src="qr.image" alt="登录二维码" class="login__qr-img" />
              <div v-else-if="!qr.loading && !qr.failed" class="login__qr-blank">暂无二维码</div>
              <div v-if="qr.phase === 'scanned'" class="login__qr-mask">
                <el-icon class="is-loading" :size="24"><Loading /></el-icon>
                <span>已扫码<br />请在手机上确认</span>
              </div>
              <!-- 过期/失效：不再只靠一行小字，整块盖一层可点遮罩，引导直接落在「点击刷新」上 -->
              <div v-if="qr.failed" class="login__qr-mask login__qr-mask--expired" @click="startQr">
                <el-icon :size="26"><Refresh /></el-icon>
                <span>{{ qr.error || '二维码已过期' }}</span>
                <b class="login__qr-refresh">点击刷新</b>
              </div>
            </div>
            <p class="login__qr-tip" :class="{ 'login__qr-tip--error': qr.failed }">{{ qrTip }}</p>
            <el-button link :loading="qr.loading" @click="startQr">刷新二维码</el-button>
          </div>
        </div>

        <div class="login__divider" aria-hidden="true" />

        <!-- 右：验证码 / 密码 / 邮箱三种账号类登录，文字切换器代替页签 -->
        <div class="login__side login__side--form">
          <div class="login__switch">
            <span :class="{ 'is-active': tab === 'sms' }" @click="tab = 'sms'">验证码登录</span>
            <em>|</em>
            <span :class="{ 'is-active': tab === 'account' }" @click="tab = 'account'">密码登录</span>
            <em>|</em>
            <span :class="{ 'is-active': tab === 'email' }" @click="tab = 'email'">邮箱登录</span>
            <em>|</em>
            <span :class="{ 'is-active': tab === 'oauth' }" @click="tab = 'oauth'">第三方登录</span>
          </div>

          <!-- 第三方登录（仅展示入口，暂未接入具体授权流程） -->
          <div v-show="tab === 'oauth'" class="login__oauth">
            <p class="login__oauth-tip">以下方式一键登录，无需注册</p>
            <div class="login__oauth-list">
              <div class="login__oauth-item" @click="onOAuthLogin('wechat')">
                <span class="login__oauth-icon login__oauth-icon--wechat">微</span>
                <span class="login__oauth-name">微信小程序</span>
              </div>
              <div class="login__oauth-item" @click="onOAuthLogin('qq')">
                <span class="login__oauth-icon login__oauth-icon--qq">Q</span>
                <span class="login__oauth-name">QQ</span>
              </div>
              <div class="login__oauth-item" @click="onOAuthLogin('github')">
                <span class="login__oauth-icon login__oauth-icon--github">G</span>
                <span class="login__oauth-name">GitHub</span>
              </div>
            </div>
          </div>

          <!-- 验证码登录（先图形验证码，再短信验证码） -->
          <el-form
            v-show="tab === 'sms'"
            ref="smsFormRef"
            :model="smsForm"
            :rules="smsRules"
            size="large"
            @submit.prevent="submitSms"
          >
            <el-form-item prop="phone">
              <el-input v-model.trim="smsForm.phone" placeholder="请输入手机号" maxlength="11" clearable>
                <template #prepend>+86</template>
              </el-input>
            </el-form-item>
            <el-form-item prop="captchaCode">
              <div class="login__captcha-row">
                <el-input
                  v-model.trim="smsForm.captchaCode"
                  placeholder="先完成图形验证"
                  maxlength="8"
                  :prefix-icon="Key"
                />
                <CaptchaImage :src="captcha.image" :loading="captchaLoading" @refresh="loadCaptcha" />
              </div>
            </el-form-item>
            <el-form-item prop="smsCode">
              <div class="login__captcha-row">
                <el-input
                  v-model.trim="smsForm.smsCode"
                  placeholder="请输入验证码"
                  maxlength="6"
                  :prefix-icon="Message"
                  @keyup.enter="submitSms"
                />
                <el-button :disabled="smsCountdown > 0 || !smsForm.phone || !smsForm.captchaCode" :loading="smsSending" @click="sendSmsCode">
                  {{ smsCountdown > 0 ? `${smsCountdown} 秒后重发` : '获取验证码' }}
                </el-button>
              </div>
            </el-form-item>
            <p v-if="smsDebugCode" class="login__debug">
              开发环境回显短信验证码：<b>{{ smsDebugCode }}</b>
            </p>
            <el-button type="primary" class="login__submit" :loading="submitting" @click="submitSms">
              登录
            </el-button>
            <p class="login__form-hint">
              验证通过即自动注册，登录即代表同意
              <router-link class="login__legal-link" :to="{ name: 'legal', params: { code: 'terms' } }" target="_blank">《用户协议》</router-link>与
              <router-link class="login__legal-link" :to="{ name: 'legal', params: { code: 'privacy' } }" target="_blank">《隐私政策》</router-link>
            </p>
          </el-form>

          <!-- 密码登录（无需验证码） -->
          <el-form
            v-show="tab === 'account'"
            ref="accountFormRef"
            :model="accountForm"
            :rules="accountRules"
            size="large"
            @submit.prevent="submitAccount"
          >
            <el-form-item prop="account">
              <el-input
                v-model.trim="accountForm.account"
                name="username"
                autocomplete="username"
                placeholder="账号或手机号"
                clearable
                :prefix-icon="User"
              />
            </el-form-item>
            <el-form-item prop="password">
              <el-input
                v-model="accountForm.password"
                name="password"
                autocomplete="current-password"
                type="password"
                placeholder="请输入密码"
                show-password
                :prefix-icon="Lock"
                @keyup.enter="submitAccount"
              />
            </el-form-item>
            <el-button type="primary" class="login__submit" :loading="submitting" @click="submitAccount">
              登录
            </el-button>
          </el-form>

          <!-- 邮箱登录（先图形验证码，再邮箱验证码） -->
          <el-form
            v-show="tab === 'email'"
            ref="emailFormRef"
            :model="emailForm"
            :rules="emailRules"
            size="large"
            @submit.prevent="submitEmail"
          >
            <el-form-item prop="email">
              <el-input v-model.trim="emailForm.email" placeholder="请输入邮箱" clearable :prefix-icon="Message" />
            </el-form-item>
            <el-form-item prop="captchaCode">
              <div class="login__captcha-row">
                <el-input
                  v-model.trim="emailForm.captchaCode"
                  placeholder="先完成图形验证"
                  maxlength="8"
                  :prefix-icon="Key"
                />
                <CaptchaImage :src="captcha.image" :loading="captchaLoading" @refresh="loadCaptcha" />
              </div>
            </el-form-item>
            <el-form-item prop="emailCode">
              <div class="login__captcha-row">
                <el-input
                  v-model.trim="emailForm.emailCode"
                  placeholder="请输入验证码"
                  maxlength="6"
                  :prefix-icon="Key"
                  @keyup.enter="submitEmail"
                />
                <el-button :disabled="emailCountdown > 0 || !emailForm.email || !emailForm.captchaCode" :loading="emailSending" @click="sendEmailCode">
                  {{ emailCountdown > 0 ? `${emailCountdown} 秒后重发` : '获取验证码' }}
                </el-button>
              </div>
            </el-form-item>
            <p v-if="emailDebugCode" class="login__debug">
              开发环境回显邮箱验证码：<b>{{ emailDebugCode }}</b>
            </p>
            <el-button type="primary" class="login__submit" :loading="submitting" @click="submitEmail">
              登录
            </el-button>
            <p class="login__form-hint">
              验证通过即自动注册，登录即代表同意
              <router-link class="login__legal-link" :to="{ name: 'legal', params: { code: 'terms' } }" target="_blank">《用户协议》</router-link>与
              <router-link class="login__legal-link" :to="{ name: 'legal', params: { code: 'privacy' } }" target="_blank">《隐私政策》</router-link>
            </p>
          </el-form>
        </div>
      </div>

      <!-- 注册入口与找回密码都放在底部 -->
      <p class="login__tip">
        未登录请
        <el-link type="primary" underline="never" @click="openRegister">注册</el-link>
        <span class="login__tip-sep">|</span>
        <el-link type="primary" underline="never" @click="openReset">忘记密码</el-link>
        <span class="login__tip-sep">|</span>
        <!-- 合规刚需：用户协议与隐私政策对未登录访客也必须可达（LegalView 按 code 独立取正文，public 路由） -->
        <router-link class="login__legal-link" :to="{ name: 'legal', params: { code: 'terms' } }" target="_blank">用户协议</router-link>
        <span class="login__tip-sep">|</span>
        <router-link class="login__legal-link" :to="{ name: 'legal', params: { code: 'privacy' } }" target="_blank">隐私政策</router-link>
        <span class="login__tip-sep">|</span>
        <!-- 用 APP 扫码进入「文件传输助手 · 网页版」，电脑与手机互传文件 -->
        <el-link type="primary" underline="never" @click="goFileHelper">文件传输助手</el-link>
        <!-- 桌面端专属：后端地址不对的时候，这里是唯一的自救入口，所以必须挂在登录页
             而不是设置页（后端不通就登不进去，永远进不到设置页）。Web 部署同源，不显。 -->
        <template v-if="canServerDebug">
          <span class="login__tip-sep">|</span>
          <el-link type="info" underline="never" @click="serverDebugVisible = true">开发调试</el-link>
        </template>
      </p>
    </div>

    <!-- ==================== 注册弹窗（无需验证码） ==================== -->
    <el-dialog
      v-model="registerVisible"
      class="im-dialog--fit"
      title="注册账号"
      width="min(420px, calc(100vw - 32px))"
      append-to-body
    >
      <el-form
        ref="registerFormRef"
        :model="registerForm"
        :rules="registerRules"
        label-position="top"
        size="large"
        scroll-to-error
        @submit.prevent="submitRegister"
      >
        <el-form-item label="账号" prop="username">
          <el-input v-model.trim="registerForm.username" placeholder="字母开头，4-32 位字母数字下划线" clearable :prefix-icon="User" />
        </el-form-item>
        <el-form-item label="昵称" prop="nickname">
          <el-input v-model.trim="registerForm.nickname" placeholder="留空则与账号相同" maxlength="32" clearable />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input v-model="registerForm.password" type="password" placeholder="6-32 位" show-password :prefix-icon="Lock" />
        </el-form-item>
        <el-form-item label="确认密码" prop="confirmPassword">
          <el-input v-model="registerForm.confirmPassword" type="password" placeholder="再输入一次" show-password :prefix-icon="Lock" />
        </el-form-item>
        <el-form-item label="手机号" prop="phone">
          <el-input v-model.trim="registerForm.phone" placeholder="选填，用于短信登录" maxlength="11" clearable :prefix-icon="Iphone" />
        </el-form-item>
        <el-form-item label="邮箱" prop="email">
          <el-input v-model.trim="registerForm.email" placeholder="选填，用于邮箱登录" clearable :prefix-icon="Message" />
        </el-form-item>
        <!--
          协议勾选。文本名与版本号都从 /api/agreement/list 来，前端不写死三份：
          后台哪天多发布一份必签文本，这里的句子与提交的版本号会自动跟上。
          整行按「有没有已发布的文本」决定显不显示 —— 迁移脚本没跑时后端也会放行注册（见
          AgreementServiceImpl.validateForRegister），此时摆一个点开只能看到空页的必选框比不摆更糟。
        -->
        <el-form-item v-if="requiredAgreements.length" prop="agree">
          <el-checkbox v-model="registerForm.agree">
            我已阅读并同意
            <router-link
              v-for="item in requiredAgreements"
              :key="item.code"
              class="login__legal-link"
              :to="{ name: 'legal', params: { code: item.code }, query: { version: item.version } }"
              target="_blank"
            >《{{ item.codeName }} v{{ item.version }}》</router-link>
          </el-checkbox>
        </el-form-item>
        <!--
          可选条款单独一个框，而且只在勾了的时候才提交：
          没勾不等于「他拒绝过」，把空框翻译成 accept=false 是在伪造一份他没做过的表态。
          没交的那一份会在首次登录的再同意弹窗里再问一次，那时才拿得到真表态。
        -->
        <el-form-item v-if="optionalAgreements.length" prop="agreeOptional">
          <el-checkbox v-model="registerForm.agreeOptional">
            （可选）同意
            <router-link
              v-for="item in optionalAgreements"
              :key="item.code"
              class="login__legal-link"
              :to="{ name: 'legal', params: { code: item.code }, query: { version: item.version } }"
              target="_blank"
            >《{{ item.codeName }} v{{ item.version }}》</router-link>
            <span class="login__legal-tip">，不勾选不影响注册</span>
          </el-checkbox>
        </el-form-item>
        <!--
          清单没拉下来时把「为什么」和「下一步做什么」摆在脸上。以前这里只会安静地什么都不显示：
          dev 代理连不上后端（后端正在重启）与后台一份文本都没发布，在页面上是同一种样子，
          而前者会让注册请求注定失败却看不出缘由。这一行只在「列表为空 且 拉过失败」时出现。
        -->
        <el-form-item v-if="agreementError">
          <span class="login__legal-error">
            条款未能加载：{{ agreementError }}
            <el-link type="primary" underline="never" :disabled="agreementLoading" @click="retryAgreements">
              {{ agreementLoading ? '重试中…' : '重试' }}
            </el-link>
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="registerVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitRegister">注册并登录</el-button>
      </template>
    </el-dialog>

    <!-- ==================== 找回密码弹窗 ====================
         两条通道共用一个弹窗：发码接口不同，但校验链路完全一样
         （图形验证码 → 6 位码 → 新密码）。图形验证码与登录 Tab 共用一份，
         因为它本来就是一次性的，分开存反而会出现“两张图都只能用一个答案”。 -->
    <el-dialog
      v-model="resetVisible"
      class="im-dialog--fit"
      title="找回密码"
      width="min(420px, calc(100vw - 32px))"
      append-to-body
    >
      <el-form
        ref="resetFormRef"
        :model="resetForm"
        :rules="resetRules"
        label-position="top"
        size="large"
        scroll-to-error
        @submit.prevent="submitReset"
      >
        <el-form-item label="找回方式">
          <el-radio-group v-model="resetForm.resetType" @change="onResetTypeChange">
            <el-radio-button value="phone">手机验证码</el-radio-button>
            <el-radio-button value="email">邮箱验证码</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <el-form-item v-if="resetForm.resetType === 'phone'" label="手机号" prop="phone">
          <el-input
            v-model.trim="resetForm.phone"
            placeholder="注册时绑定的手机号"
            maxlength="11"
            clearable
            :prefix-icon="Iphone"
          />
        </el-form-item>
        <el-form-item v-else label="邮箱" prop="email">
          <el-input
            v-model.trim="resetForm.email"
            placeholder="注册时绑定的邮箱"
            clearable
            :prefix-icon="Message"
          />
        </el-form-item>

        <el-form-item label="图形验证码" prop="captchaCode">
          <div class="login__captcha-row">
            <el-input v-model.trim="resetForm.captchaCode" placeholder="先完成图形验证" maxlength="8" :prefix-icon="Key" />
            <CaptchaImage :src="captcha.image" :loading="captchaLoading" @refresh="loadCaptcha" />
          </div>
        </el-form-item>

        <el-form-item label="验证码" prop="code">
          <div class="login__captcha-row">
            <el-input
              v-model.trim="resetForm.code"
              placeholder="6 位数字"
              maxlength="6"
              :prefix-icon="Key"
              @keyup.enter="submitReset"
            />
            <el-button :disabled="resetCountdown > 0" :loading="resetSending" @click="sendResetCode">
              {{ resetCountdown > 0 ? `${resetCountdown} 秒后重发` : '获取验证码' }}
            </el-button>
          </div>
        </el-form-item>
        <p v-if="resetDebugCode" class="login__debug">
          开发环境回显验证码：<b>{{ resetDebugCode }}</b>
        </p>

        <el-form-item label="新密码" prop="newPassword">
          <el-input v-model="resetForm.newPassword" type="password" placeholder="6-32 位" show-password :prefix-icon="Lock" />
        </el-form-item>
        <el-form-item label="确认新密码" prop="confirmPassword">
          <el-input
            v-model="resetForm.confirmPassword"
            type="password"
            placeholder="再输入一次"
            show-password
            :prefix-icon="Lock"
            @keyup.enter="submitReset"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="resetVisible = false">取消</el-button>
        <el-button type="primary" :loading="resetting" @click="submitReset">重置密码</el-button>
      </template>
    </el-dialog>

    <!-- ==================== 后端地址（开发调试，原生壳） ====================
         Electron 读写走主进程 IPC、Tauri / 安卓壳走 localStorage 覆盖，都不依赖后端链路可达——
         这正是要修「请求发不出去」的那个场景，弹窗自己不能依赖那条路。 -->
    <ServerDebugDialog v-model="serverDebugVisible" />
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, reactive, ref, watch, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Iphone, Key, Loading, Lock, Message, Refresh, User } from '@element-plus/icons-vue'
import CaptchaImage from '@/components/CaptchaImage.vue'
import ServerDebugDialog from '@/components/ServerDebugDialog.vue'
import { canDebug } from '@/utils/servercfg'
import { getServerBridge } from '@/utils/serverBridge'
import {
  fetchCaptchaImage,
  sendSmsCode as sendSmsCodeApi,
  sendEmailCode as sendEmailCodeApi,
  sendResetSmsCode as sendResetSmsCodeApi,
  sendResetEmailCode as sendResetEmailCodeApi,
  resetPassword as resetPasswordApi
} from '@/api/auth'
import { createQrLogin, pollQrLoginStatus } from '@/api/qrLogin'
import { useAuthStore } from '@/stores/auth'
import { useAgreementStore } from '@/stores/agreement'

defineOptions({ name: 'Login' })

/**
 * 后端 ResultCode：2023 协议版本不符 / 2024 必签项缺一份。
 * 两个码对应两种完全不同的引导，见 handleRegisterConsentError。
 */
const CODE_AGREEMENT_VERSION_MISMATCH = 2023
const CODE_AGREEMENT_REQUIRED = 2024

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const agreement = useAgreementStore()

// 右侧登录区的当前模式：sms | account | email；扫码常驻左栏，不再参与页签切换
const tab = ref('sms')
const submitting = ref(false)

/* ------------------------------ 后端地址（原生壳） ------------------------------ */

const serverDebugVisible = ref(false)
// 判定交给纯函数：拿不到调试桥（Web 同源部署）就整条不显，
// 给一个点了只能报「不支持」的入口比没有入口更糟；桥在 Electron 走 IPC、Tauri / 安卓走 localStorage
const canServerDebug = computed(() => canDebug(getServerBridge()))

/* ------------------------------ 图形验证码 ------------------------------ */

const captcha = reactive({ key: '', image: '' })
const captchaLoading = ref(false)

/**
 * 拉取图形验证码。
 *
 * 失败时不弹提示（request.js 已经弹过），但要把 key 清空：
 * 留着旧 key 的话用户填了旧图上的字，提交时后端返回「验证码已过期」，
 * 而界面上显示的图跟提示完全对不上，排查起来很费劲。
 */
async function loadCaptcha() {
  captchaLoading.value = true
  try {
    const vo = await fetchCaptchaImage()
    captcha.key = vo?.captchaKey || ''
    captcha.image = vo?.image || ''
  } catch {
    captcha.key = ''
    captcha.image = ''
  } finally {
    captchaLoading.value = false
  }
}

/* ------------------------------ 通用倒计时 ------------------------------ */

function useCountdown() {
  const seconds = ref(0)
  let timer = null
  function stop() {
    if (timer) {
      clearInterval(timer)
      timer = null
    }
    seconds.value = 0
  }
  function start(value) {
    stop()
    seconds.value = Math.max(1, Math.ceil(Number(value) || 60))
    timer = setInterval(() => {
      seconds.value -= 1
      if (seconds.value <= 0) {
        stop()
      }
    }, 1000)
  }
  return { seconds, start, stop }
}

/* ------------------------------ 短信验证码 ------------------------------ */

const smsSending = ref(false)
const smsDebugCode = ref('')
const sms = useCountdown()
const smsCountdown = sms.seconds

/**
 * 发送短信验证码：先校验手机号与图形验证码，图形验证码通过后后端才发短信。
 *
 * 图形验证码是一次性的——无论发送成功还是被拒，这张图都已作废，
 * 因此每次尝试后都要换新图并清空输入，避免用户拿旧答案反复提交。
 */
async function sendSmsCode() {
  try {
    await smsFormRef.value.validateField(['phone', 'captchaCode'])
  } catch {
    return
  }
  smsSending.value = true
  try {
    const vo = await sendSmsCodeApi({
      phone: smsForm.phone,
      scene: 'login',
      captchaKey: captcha.key,
      captchaCode: smsForm.captchaCode
    })
    smsDebugCode.value = vo?.debugCode || ''
    sms.start(vo?.retryAfter || vo?.expiresIn || 60)
    ElMessage.success('短信验证码已发送')
  } finally {
    smsSending.value = false
    loadCaptcha()
    smsForm.captchaCode = ''
  }
}

/* ------------------------------ 邮箱验证码 ------------------------------ */

const emailSending = ref(false)
const emailDebugCode = ref('')
const email = useCountdown()
const emailCountdown = email.seconds

/**
 * 发送邮箱验证码：先校验邮箱与图形验证码，图形验证码通过后后端才发邮件。
 *
 * 图形验证码是一次性的——无论发送成功还是被拒，这张图都已作废，
 * 因此每次尝试后都要换新图并清空输入，避免用户拿旧答案反复提交。
 */
async function sendEmailCode() {
  try {
    await emailFormRef.value.validateField(['email', 'captchaCode'])
  } catch {
    return
  }
  emailSending.value = true
  try {
    const vo = await sendEmailCodeApi({
      email: emailForm.email,
      captchaKey: captcha.key,
      captchaCode: emailForm.captchaCode
    })
    // 开发环境（im.captcha.expose-email-code=true）才带 debugCode；
    // 没配 SMTP 的开发机靠 mock-mail-when-unconfigured 降级，同样从这儿拿码。
    emailDebugCode.value = vo?.debugCode || ''
    email.start(vo?.retryAfter || vo?.expiresIn || 60)
    ElMessage.success(emailDebugCode.value ? '邮箱验证码已发送' : '邮箱验证码已发送，请注意查收')
  } finally {
    emailSending.value = false
    loadCaptcha()
    emailForm.captchaCode = ''
  }
}

/* ------------------------------ 扫码登录 ------------------------------ */

/**
 * 扫码登录的前端状态机，phase 取 idle | qrcode | scanned。
 *
 * 后端契约是「本机出码 + 匿名轮询」：create 拿 scene 与 base64 二维码，每 2 秒 poll 一次状态
 * （0 待扫码 / 1 已扫码待确认 / 2 已授权并附一次性登录包 / 3 已失效），
 * 扫码与确认都由手机 APP 调 scanned / authorize 完成，本页面只负责等。
 * scene 在服务端只活 120 秒，倒计时走完本地直接判过期，不等后端回 3——
 * 早一秒把「请刷新」摆出来，用户就少一秒对着已经扫不动的码费劲。
 */
const qr = reactive({ scene: '', image: '', remain: 0, phase: 'idle', loading: false, failed: false, error: '' })

let qrPollTimer = null
let qrDeadline = 0
// 递增即作废在途请求的结果：切走页签后才回来的 create 响应不能再把码画上去（那是一张没人轮询的死码）
let qrSeq = 0

const qrTip = computed(() => {
  if (qr.failed) {
    return qr.error || '二维码已失效，请刷新后重新扫码'
  }
  if (qr.loading && !qr.image) {
    return '正在生成二维码…'
  }
  if (qr.phase === 'scanned') {
    return '请在手机 APP 上点「确认登录」'
  }
  if (!qr.image) {
    return '点下方「刷新二维码」重新获取'
  }
  return `打开「IM APP」点左上角扫一扫（剩余 ${qr.remain} 秒）`
})

function stopQrPoll() {
  if (qrPollTimer) {
    clearInterval(qrPollTimer)
    qrPollTimer = null
  }
}

async function startQr() {
  stopQrPoll()
  qrSeq += 1
  const seq = qrSeq
  qr.image = ''
  qr.scene = ''
  qr.remain = 0
  qr.phase = 'idle'
  qr.failed = false
  qr.error = ''
  qr.loading = true
  try {
    // base 传当前 origin，后端只取 scheme://host[:port] 拼扫码回跳链接（防开放重定向）
    const vo = await createQrLogin(window.location.origin)
    if (seq !== qrSeq) {
      return
    }
    qr.scene = vo.scene
    qr.image = vo.qrcode
    qr.remain = Number(vo.expiresIn) || 120
    qrDeadline = Date.now() + qr.remain * 1000
    qr.phase = 'qrcode'
    qrPollTimer = setInterval(pollQr, 2000)
  } catch (e) {
    if (seq !== qrSeq) {
      return
    }
    // 提示已由 request.js 弹过，这里只把「为什么没有码」摆成看得见的常驻状态
    qr.failed = true
    qr.error = (e && e.message) || '二维码获取失败，请稍后重试'
  } finally {
    if (seq === qrSeq) {
      qr.loading = false
    }
  }
}

/**
 * 切回/重进时的续轮询已不需要：扫码常驻左栏，create 只在进页与点「刷新二维码」时发生。
 * （历史备注：旧版扫码在独立页签里靠 resumeQrPoll 续轮询，目的是不吃 create 的 IP 限流配额。）
 */

async function pollQr() {
  if (!qr.scene) {
    return
  }
  const left = Math.max(0, Math.ceil((qrDeadline - Date.now()) / 1000))
  qr.remain = left
  if (left <= 0) {
    stopQrPoll()
    // 倒计时归零：自动换一张新码，不等用户手点（create 限流 20 次/分钟，120 秒一次不会触顶）。
    // 若这次 create 本身失败，startQr 会把 qr.failed 置上，由二维码区的「点击刷新」遮罩兜底。
    startQr()
    return
  }
  try {
    const vo = await pollQrLoginStatus(qr.scene)
    if (vo.status === 1) {
      qr.phase = 'scanned'
    } else if (vo.status === 2) {
      stopQrPoll()
      await finishQrLogin(vo)
    } else if (vo.status === 3) {
      stopQrPoll()
      qr.failed = true
      qr.error = '二维码已失效，请刷新后重新扫码'
    }
  } catch (e) {
    // 单次轮询失败不打断流程（网络抖动下一轮会重来）；只有明确的业务错误才停下来给原因
    if (e && e.code && e.code !== -1) {
      stopQrPoll()
      qr.failed = true
      qr.error = e.message || '登录状态获取失败'
    }
  }
}

async function finishQrLogin(vo) {
  qr.loading = true
  try {
    if (!(await auth.loginByQr(vo.token, vo.tokenName))) {
      // 拿到了登录包却拉不到资料（多半是这一 token 已失效），不能说「登录成功」
      qr.failed = true
      qr.error = '登录状态校验失败，请重新扫码'
      return
    }
    ElMessage.success('登录成功')
    redirectAfterLogin()
  } finally {
    qr.loading = false
  }
}

/* -------------------------------- 表单 -------------------------------- */

const accountFormRef = ref(null)
const smsFormRef = ref(null)
const emailFormRef = ref(null)
const registerFormRef = ref(null)

const accountForm = reactive({ account: '', password: '' })
const smsForm = reactive({ phone: '', captchaCode: '', smsCode: '' })
const emailForm = reactive({ email: '', captchaCode: '', emailCode: '' })

const registerVisible = ref(false)
const registerForm = reactive({
  username: '',
  nickname: '',
  password: '',
  confirmPassword: '',
  phone: '',
  email: '',
  agree: false,
  agreeOptional: false
})

/**
 * 必签与可选各一堆，划分依据是当前生效版上的 required 字段。
 *
 * required 是后台发布时定的法务口径，不是前端能猜的：将来加一份「未成年人保护规则」只需
 * 后台发一版，这里三处（勾选行、提交项、错误提示）会自动跟上。
 */
const requiredAgreements = computed(() => agreement.list.filter((item) => item.required !== false))
const optionalAgreements = computed(() => agreement.list.filter((item) => item.required === false))
const requiredNames = computed(() => requiredAgreements.value.map((item) => `《${item.codeName}》`).join('、'))

/**
 * 「清单为空 且 上一次拉取失败」才有的错误文案（成功一次就自动消失）。
 *
 * 为什么要附带「清单为空」这个条件：拉取失败时 store 故意留着旧 list（见 stores/agreement.js），
 * 那种情况下勾选行照常渲染、提交带的是上一个成功版本，不必再多喊一句失败；
 * 只有从来没成功过（典型就是后端没起、dev 代理回了 502）才真的需要解释为什么没有协议可勾。
 */
const agreementError = computed(() => (!agreement.list.length ? agreement.listError : ''))

/** 拉清单的进行态：只用来给「重试」那个链接一个 loading 文案，避免连点发一串请求 */
const agreementLoading = ref(false)

async function loadAgreements() {
  agreementLoading.value = true
  try {
    await agreement.refreshList(true)
  } finally {
    agreementLoading.value = false
  }
}

/**
 * 注册随表单一起交出去的表态项：必签那几份必然在内（不勾就上不去校验），
 * 可选的那一份只有他主动勾了才提交。
 *
 * 这里不会出现 accept=false：注册页的空框是「没问过」而不是「问过且拒了」，
 * 把前者写成后者就是往证据表里塞一条伪造的拒签记录。
 */
const consentItems = computed(() => {
  const items = requiredAgreements.value.map((item) => ({ code: item.code, version: item.version, accept: true }))
  if (registerForm.agreeOptional) {
    optionalAgreements.value.forEach((item) => items.push({ code: item.code, version: item.version, accept: true }))
  }
  return items
})

/** 与后端 LoginRequest / SmsLoginRequest / EmailLoginRequest 上的注解保持一致 */
const accountRules = {
  account: [{ required: true, message: '请输入账号', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

const smsRules = {
  phone: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '手机号格式不正确', trigger: 'blur' }
  ],
  captchaCode: [{ required: true, message: '请输入图形验证码', trigger: 'blur' }],
  smsCode: [
    { required: true, message: '请输入短信验证码', trigger: 'blur' },
    { pattern: /^\d{6}$/, message: '验证码为 6 位数字', trigger: 'blur' }
  ]
}

const emailRules = {
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '邮箱格式不正确', trigger: 'blur' }
  ],
  captchaCode: [{ required: true, message: '请输入图形验证码', trigger: 'blur' }],
  emailCode: [
    { required: true, message: '请输入邮箱验证码', trigger: 'blur' },
    { pattern: /^\d{6}$/, message: '验证码为 6 位数字', trigger: 'blur' }
  ]
}

const registerRules = {
  username: [
    { required: true, message: '请输入账号', trigger: 'blur' },
    { pattern: /^[A-Za-z][A-Za-z0-9_]{3,31}$/, message: '字母开头，4-32 位字母、数字或下划线', trigger: 'blur' }
  ],
  nickname: [{ max: 32, message: '昵称最多 32 个字符', trigger: 'blur' }],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 32, message: '密码长度 6-32 位', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请再输入一次密码', trigger: 'blur' },
    {
      validator: (rule, value, callback) => {
        if (value !== registerForm.password) {
          callback(new Error('两次输入的密码不一致'))
          return
        }
        callback()
      },
      trigger: 'blur'
    }
  ],
  phone: [{ pattern: /^$|^1[3-9]\d{9}$/, message: '手机号格式不正确', trigger: 'blur' }],
  email: [{ type: 'email', message: '邮箱格式不正确', trigger: 'blur' }],
  agree: [
    {
      validator: (rule, value, callback) => {
        if (!registerForm.agree) {
          callback(new Error(`请先阅读并同意${requiredNames.value}`))
          return
        }
        callback()
      },
      trigger: 'change'
    }
  ]
}

/**
 * 登录成功后的跳转。
 *
 * redirect 只接受站内绝对路径：`//evil.com` 这类协议相对地址同样以 '/' 开头，
 * 但会被浏览器当成外部站点，等于开了一个重定向漏洞。
 */
function redirectAfterLogin() {
  const target = route.query.redirect
  if (typeof target === 'string' && target.startsWith('/') && !target.startsWith('//')) {
    router.replace(target)
    return
  }
  router.replace({ name: 'chat' })
}

async function submitAccount() {
  // 安卓 WebView / 密码管理器自动填充只改 DOM 的 value，不派发 input 事件，
  // 于是页面上「明明已经填了」但 v-model 还是空串，校验报「请输入账号」、登录什么也不做。
  // 提交前以 DOM 实际内容为准回填（浏览器里两者一致，无副作用）。
  syncAccountFormFromDom()
  const account = accountForm.account.trim()
  if (!account) return ElMessage.warning('请输入账号')
  if (!accountForm.password.trim()) return ElMessage.warning('请输入密码')
  const valid = await (accountFormRef.value
    ? accountFormRef.value.validate().catch(() => false)
    : true)
  if (valid === false) {
    return
  }
  submitting.value = true
  try {
    await auth.login({
      loginType: 'username',
      account,
      password: accountForm.password
    })
    ElMessage.success('登录成功')
    redirectAfterLogin()
  } finally {
    submitting.value = false
  }
}

/**
 * 把表单内真实输入框的值同步回 accountForm。
 *
 * 顺序与模板一致：账号、密码（show-password 会额外插一个隐藏按钮，但只取 input 元素）。
 * 只在值与模型不同时才写，避免覆盖 IME 组合中的内容。
 */
function syncAccountFormFromDom() {
  const el = accountFormRef.value && accountFormRef.value.$el
  if (!el) return
  const inputs = el.querySelectorAll('input')
  const accountInput = inputs[0]
  const passwordInput = inputs[1]
  if (accountInput && accountInput.value !== accountForm.account) {
    accountForm.account = accountInput.value
  }
  if (passwordInput && passwordInput.value !== accountForm.password) {
    accountForm.password = passwordInput.value
  }
}

async function submitSms() {
  // 登录只校验手机号与短信验证码：图形验证码仅是「发送验证码」的闸门，
  // 发送成功后已被后端消费并清空，登录阶段不能再拿它卡住用户
  try {
    await smsFormRef.value.validateField(['phone', 'smsCode'])
  } catch {
    return
  }
  submitting.value = true
  try {
    await auth.loginBySms({ phone: smsForm.phone, smsCode: smsForm.smsCode })
    ElMessage.success('登录成功')
    redirectAfterLogin()
  } finally {
    submitting.value = false
  }
}

async function submitEmail() {
  // 同短信登录：登录只校验邮箱与邮箱验证码，不再校验已被消费的图形验证码
  try {
    await emailFormRef.value.validateField(['email', 'emailCode'])
  } catch {
    return
  }
  submitting.value = true
  try {
    await auth.loginByEmail({ email: emailForm.email, emailCode: emailForm.emailCode })
    ElMessage.success('登录成功')
    redirectAfterLogin()
  } finally {
    submitting.value = false
  }
}

function openRegister() {
  registerForm.agree = false
  registerForm.agreeOptional = false
  registerVisible.value = true
  // 每次打开都重拉一次清单：可能有人正好在填表时后台发了新版，
  // 拿旧版本号提交会被服务端挡回 2023，不如开口前先对一次真值
  // 不 await：弹窗得立即开，拉失败会由 agreementError 那一行自己说清楚
  loadAgreements()
}

/**
 * 第三方登录入口：目前只做展示占位，尚未接入微信/QQ/GitHub 的 OAuth 授权流程。
 * 后续按 type 分别走对应授权（微信小程序码 / QQ 互联 / GitHub OAuth）时再在此分发。
 */
function onOAuthLogin() {
  ElMessage.info('第三方登录即将开放，敬请期待')
}

function goFileHelper() {
  // 盖会话级标记：本标签页内已登录则直进传文件界面；关标签即失效，需重新扫码
  sessionStorage.setItem('im-fh-session', '1')
  router.push({ name: 'file-helper' })
}

/**
 * 前端校验没过时给一句 toast。
 *
 * 光靠表单内联红字不够：注册弹窗有 8 个表单项，实测在 490px 高的视口里首屏只露到
 * 「确认密码」，协议那一行连它的错误文字都在屏幕外——用户点完按钮看到的就是
 * 「什么都没发生」（这就是这个 bug 被报上来的原话）。所以内联错误之外再补一条 toast，
 * 文案取第一条失败信息；配合 el-form 的 scroll-to-error（把出错那一项滚进视野）
 * 与 .im-dialog--fit（让弹窗本身不超出屏幕），三处一起才把这条路铺平。
 * 没勾协议也走这里：它是这一整套合规链路上唯一会静默拦住注册的一步，必须喊得响。
 */
function hintInvalid(fields) {
  const first = fields && typeof fields === 'object' ? Object.values(fields)[0] : null
  const message = Array.isArray(first) && first[0] ? first[0].message : '请先按提示完善表单'
  ElMessage.warning(message)
}

async function submitRegister() {
  // validate() 失败时 reject 的是「字段 -> 错误」映射，接住它才能拿到第一条文案
  const fields = await registerFormRef.value.validate().then(() => null).catch((f) => f)
  if (fields) {
    hintInvalid(fields)
    return
  }
  // 清单从没拉到过 = 后端不可用（或迁移脚本没跑），此时不发注定失败的注册请求：
  // 再碰一次墙只会让用户读到第二遍同样的报错，不如把「重试」这个动作直接指给他，
  // 同时顺手重拉一次——后端刚重启完的情形在这里就能自行恢复
  if (agreementError.value) {
    ElMessage.error(`条款未能加载（${agreementError.value}），请确认后端已启动`)
    loadAgreements()
    return
  }
  submitting.value = true
  try {
    await auth.register({
      username: registerForm.username,
      password: registerForm.password,
      // 昵称留空时后端会拿账号顶上，前端不必代劳
      nickname: registerForm.nickname || undefined,
      phone: registerForm.phone || undefined,
      email: registerForm.email || undefined,
      // version 原样回传清单里的那一版：后端据此判定「他同意的是哪一份文本」，
      // 不传或传旧版都会被拒，这一位是整条同意链能对上的唯一凭据。
      // 必须写 .value：consentItems 是 computed，直接把 ref 本体交出去的话，axios 在
      // JSON.stringify 阶段就抛「Converting circular structure to JSON」（ComputedRefImpl.dep
      // → Dep.computed 成环），请求压根没发出去，却被 request.js 报成「无法连接服务器」——
      // 2026-11-08 那次「点注册报后端没起、网络面板却一个请求都没有」就是漏了这六个字符
      agreements: consentItems.value
    })
    registerVisible.value = false
    ElMessage.success('注册成功，已自动登录')
    // 注册成功后端直接返回登录态，跳转到聊天页面
    redirectAfterLogin()
  } catch (e) {
    handleRegisterConsentError(e)
  } finally {
    submitting.value = false
  }
}

/**
 * 注册被协议环节挡下来时的两种引导（后端把两个码分开给，就是为了让这两句话能分开写）：
 *  2023 版本不符——清单过期了，重拉一次让勾选框指向新版，他再勾一次就是同意新版；
 *  2024 必签缺项——通常是清单没拉下来（勾选行因此被隐藏了），补拉一次把行摆出来。
 * request.js 已经把后端文案弹过了，这里只补一句「下一步做什么」。
 */
async function handleRegisterConsentError(e) {
  if (!e || (e.code !== CODE_AGREEMENT_VERSION_MISMATCH && e.code !== CODE_AGREEMENT_REQUIRED)) {
    return
  }
  registerForm.agree = false
  registerForm.agreeOptional = false
  await loadAgreements()
  ElMessage.warning(
    e.code === CODE_AGREEMENT_VERSION_MISMATCH ? '条款已有更新，请重新勾选确认' : '请先阅读并勾选必签条款'
  )
}

/* ------------------------------ 找回密码 ------------------------------ */

const resetVisible = ref(false)
const resetSending = ref(false)
const resetting = ref(false)
const resetDebugCode = ref('')
const resetFormRef = ref(null)
const resetCd = useCountdown()
const resetCountdown = resetCd.seconds

const resetForm = reactive({
  resetType: 'phone',
  phone: '',
  email: '',
  captchaCode: '',
  code: '',
  newPassword: '',
  confirmPassword: ''
})

/**
 * 手机号与邮箱二选一必填，且只对当前选中的通道生效。
 *
 * 用 validator 而不是 required：隐藏起来的那一项不应该参与校验，
 * 否则切到邮箱通道后，空的手机号会一直报错挡住提交。
 * 同样的约束后端放在服务层做（Bean Validation 表达不了“二选一必填”）。
 */
const resetRules = {
  phone: [
    {
      validator: (rule, value, callback) => {
        if (resetForm.resetType !== 'phone') {
          callback()
          return
        }
        if (!value) {
          callback(new Error('请输入手机号'))
          return
        }
        if (!/^1[3-9]\d{9}$/.test(value)) {
          callback(new Error('手机号格式不正确'))
          return
        }
        callback()
      },
      trigger: 'blur'
    }
  ],
  email: [
    {
      validator: (rule, value, callback) => {
        if (resetForm.resetType !== 'email') {
          callback()
          return
        }
        if (!value) {
          callback(new Error('请输入邮箱'))
          return
        }
        if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value)) {
          callback(new Error('邮箱格式不正确'))
          return
        }
        callback()
      },
      trigger: 'blur'
    }
  ],
  captchaCode: [{ required: true, message: '请输入图形验证码', trigger: 'blur' }],
  code: [
    { required: true, message: '请输入验证码', trigger: 'blur' },
    { pattern: /^\d{6}$/, message: '验证码为 6 位数字', trigger: 'blur' }
  ],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 6, max: 32, message: '密码长度 6-32 位', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请再输入一次新密码', trigger: 'blur' },
    {
      validator: (rule, value, callback) => {
        if (value !== resetForm.newPassword) {
          callback(new Error('两次输入的密码不一致'))
          return
        }
        callback()
      },
      trigger: 'blur'
    }
  ]
}

function onResetTypeChange() {
  // 切通道时清掉已填的码：两个通道的验证码在后端是分场景分目标存的，
  // 手机通道的码填进邮箱通道一律校验不过，留在框里只会误导用户。
  resetForm.captchaCode = ''
  resetForm.code = ''
  resetDebugCode.value = ''
  resetFormRef.value?.clearValidate()
}

function openReset() {
  // 把当前 Tab 里已经填好的手机号 / 邮箱带过去，省一次重复输入
  if (tab.value === 'sms' && smsForm.phone) {
    resetForm.resetType = 'phone'
    resetForm.phone = smsForm.phone
  } else if (tab.value === 'email' && emailForm.email) {
    resetForm.resetType = 'email'
    resetForm.email = emailForm.email
  }
  resetVisible.value = true
  if (!captcha.image) {
    loadCaptcha()
  }
}

/**
 * 发找回验证码。
 *
 * 不传 scene：场景由后端 AuthServiceImpl 钉死为 reset。
 * 客户端能自己选场景的话，登录场景的码就能拿去改密码。
 */
async function sendResetCode() {
  const byEmail = resetForm.resetType === 'email'
  try {
    await resetFormRef.value.validateField(byEmail ? ['email', 'captchaCode'] : ['phone', 'captchaCode'])
  } catch {
    return
  }
  resetSending.value = true
  try {
    const payload = byEmail
      ? { email: resetForm.email, captchaKey: captcha.key, captchaCode: resetForm.captchaCode }
      : { phone: resetForm.phone, captchaKey: captcha.key, captchaCode: resetForm.captchaCode }
    const vo = await (byEmail ? sendResetEmailCodeApi(payload) : sendResetSmsCodeApi(payload))
    resetDebugCode.value = vo?.debugCode || ''
    resetCd.start(vo?.retryAfter || vo?.expiresIn || 60)
    ElMessage.success(resetDebugCode.value ? '验证码已发送' : '验证码已发送，请注意查收')
  } finally {
    resetSending.value = false
    // 图形验证码是一次性的，无论成功还是被拒都要换新图
    loadCaptcha()
    resetForm.captchaCode = ''
  }
}

async function submitReset() {
  const byEmail = resetForm.resetType === 'email'
  const fields = byEmail
    ? ['email', 'code', 'newPassword', 'confirmPassword']
    : ['phone', 'code', 'newPassword', 'confirmPassword']
  const bad = await resetFormRef.value.validateField(fields).then(() => null).catch((f) => f)
  if (bad) {
    hintInvalid(bad)
    return
  }
  resetting.value = true
  try {
    const payload = {
      resetType: resetForm.resetType,
      code: resetForm.code,
      newPassword: resetForm.newPassword
    }
    // 只传当前通道的目标：另一项传空字符串反而会撞上 DTO 上的格式校验
    if (byEmail) {
      payload.email = resetForm.email
    } else {
      payload.phone = resetForm.phone
    }
    await resetPasswordApi(payload)
    resetVisible.value = false
    ElMessage.success('密码已重置，该账号在所有设备上的登录态已失效，请用新密码重新登录')
    // 手机本身就是账号登录的入参，直接填回去；邮箱登录不用密码，只切 Tab
    tab.value = 'account'
    if (!byEmail) {
      accountForm.account = resetForm.phone
    }
    accountForm.password = ''
    resetForm.code = ''
    resetForm.newPassword = ''
    resetForm.confirmPassword = ''
    resetDebugCode.value = ''
    resetCd.stop()
  } finally {
    resetting.value = false
  }
}

/* ------------------------------- 生命周期 ------------------------------- */

onMounted(() => {
  loadCaptcha()
  // 扫码常驻左栏：进页即出码开始轮询（create 按 IP 限流 20 次/分钟，只在进页时出一次）
  startQr()
})

onBeforeUnmount(() => {
  sms.stop()
  email.stop()
  resetCd.stop()
  stopQrPoll()
})

/**
 * 切到验证码 / 邮箱登录时，若图形验证码还没加载出来就补一次。
 * 不在每次切换都刷新：验证码有 5 分钟有效期，频繁刷新只会白白增加后端画图开销。
 *
 * 扫码不再参与切换：它常驻左栏，出码与轮询在 onMounted 就开始，
 * 用户随时可能去扫码，也随时可能改走右侧任一登录方式，两者互不影响。
 */
watch(tab, (value) => {
  if ((value === 'sms' || value === 'email') && !captcha.image) {
    loadCaptcha()
  }
})
</script>

<style scoped>
.login {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  background: linear-gradient(135deg, #3a7bd5 0%, #2e3238 100%);
  overflow: auto;
}

.login__card {
  /* min() 而不是固定宽度：视口比它窄时固定宽度会横向溢出，
     而登录页是 overflow:auto，溢出表现为要左右拖才能看到输入框 */
  width: min(820px, calc(100vw - 32px));
  padding: 32px 36px 24px;
  background: var(--im-panel);
  border-radius: 12px;
  box-shadow: 0 12px 40px rgba(0, 0, 0, 0.24);
}

.login__brand {
  text-align: center;
  margin-bottom: 8px;
}

.login__title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}

.login__subtitle {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--im-text-secondary);
}

.login__captcha-row {
  display: flex;
  gap: 8px;
  width: 100%;
}

.login__captcha-row :deep(.el-input) {
  flex: 1;
}

.login__submit {
  width: 100%;
  margin-top: 4px;
}

.login__debug {
  margin: 10px 0 0;
  font-size: 12px;
  color: #e6a23c;
}

/* 抖音式双栏：左扫码、右账号类登录，中间一条竖分隔线 */
.login__body {
  display: flex;
  align-items: stretch;
}

.login__side--qr {
  flex: 0 0 44%;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 8px 28px 0 0;
}

.login__divider {
  width: 1px;
  margin: 8px 0;
  background: var(--im-border);
  opacity: 0.6;
}

.login__side--form {
  flex: 1;
  min-width: 0;
  padding: 8px 0 0 36px;
}

.login__qr-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 18px;
}

.login__side-title {
  font-size: 16px;
  font-weight: 600;
}

.login__qr-help {
  color: var(--im-text-secondary);
}

.login__qr-help-body {
  font-size: 13px;
  line-height: 2;
}

/* 右上角文字切换器：选中项加深加大，未选中项保持次要色可点 */
.login__switch {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  margin-bottom: 24px;
  font-size: 15px;
  color: var(--im-text-secondary);
}

.login__switch span {
  cursor: pointer;
  user-select: none;
  padding-bottom: 4px;
  border-bottom: 2px solid transparent;
  transition: color 0.15s, border-color 0.15s;
}

.login__switch span:hover {
  color: var(--im-text);
}

.login__switch span.is-active {
  color: var(--im-primary);
  border-bottom-color: var(--im-primary);
  font-weight: 600;
}

.login__switch em {
  font-style: normal;
  color: var(--im-border);
}

/* 第三方登录：竖向列表，每行一个品牌圆形图标 + 名称，整行可点 */
.login__oauth {
  padding-top: 4px;
}

.login__oauth-tip {
  margin: 0 0 18px;
  font-size: 13px;
  color: var(--im-text-secondary);
  text-align: center;
}

.login__oauth-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.login__oauth-item {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 16px;
  border: 1px solid var(--im-border);
  border-radius: 10px;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
}

.login__oauth-item:hover {
  background: var(--im-bg);
  border-color: var(--im-text-secondary);
}

.login__oauth-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 36px;
  width: 36px;
  height: 36px;
  border-radius: 50%;
  font-size: 18px;
  font-weight: 600;
  color: #fff;
}

.login__oauth-icon--wechat {
  background: #07c160;
}

.login__oauth-icon--qq {
  background: #12b7f5;
}

.login__oauth-icon--github {
  background: #24292f;
}

.login__oauth-name {
  font-size: 15px;
  color: var(--im-text);
}

.login__form-hint {
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--im-text-secondary);
  text-align: center;
}

/* 抖音式粉色提交按钮：盖掉默认蓝主色，只在本页生效、不碰全局主题变量 */
.login__submit.el-button--primary {
  border: none;
  background: linear-gradient(90deg, #ff5277, #ff86ad);
  color: #fff;
}

.login__submit.el-button--primary:hover,
.login__submit.el-button--primary:focus {
  background: linear-gradient(90deg, #ff6b8c, #ff96b5);
  color: #fff;
}

/* 抖音式圆角灰底输入框：去描边改落底，底色用 --im-bg（深色模式自动跟随）。
   选择器以 .login 为限，注册/找回密码弹窗都是 append-to-body 传送到体外，不受波及 */
.login :deep(.el-input__wrapper) {
  background: var(--im-bg);
  box-shadow: none;
  border-radius: 10px;
}

.login :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px var(--im-primary) inset;
}

/* 校验未过：聚焦主色让位给红色；错误文案由 el-form-item 在字段下方行内呈现，不用 alert 弹窗 */
.login :deep(.el-form-item.is-error .el-input__wrapper) {
  box-shadow: 0 0 0 1px var(--el-color-danger, #f56c6c) inset;
}

/* +86 前缀段与输入体拼成同一颗圆角块：左段只圆左边，右体只圆右边 */
.login :deep(.el-input-group__prepend) {
  background: var(--im-bg);
  box-shadow: none;
  border-radius: 10px 0 0 10px;
}

.login :deep(.el-input-group--prepend .el-input__wrapper) {
  border-radius: 0 10px 10px 0;
}

/* 获取验证码按钮：与输入框同一块灰底风格，不再带白底描边 */
.login__captcha-row > .el-button {
  border: none;
  border-radius: 10px;
  background: var(--im-bg);
  color: var(--im-text);
}

/* 窄屏（手机 / 壳内 WebView）没有左右两栏的空间：堆叠成扫码在上、表单在下 */
@media (max-width: 720px) {
  .login__card {
    width: min(460px, calc(100vw - 24px));
    padding: 24px 20px 18px;
  }

  .login__body {
    flex-direction: column;
  }

  .login__side--qr {
    flex: none;
    padding: 0 0 18px;
  }

  .login__divider {
    width: auto;
    height: 1px;
    margin: 0;
  }

  .login__side--form {
    padding: 18px 0 0;
  }

  .login__switch {
    justify-content: center;
  }
}

.login__qr {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding-top: 4px;
}

.login__qr-box {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 200px;
  height: 200px;
  border: 1px solid var(--im-border);
  border-radius: 8px;
  /* 二维码是白底 PNG，深色主题下不铺白就扫不出来 */
  background: #fff;
}

.login__qr-img {
  display: block;
  width: 190px;
  height: 190px;
}

.login__qr-blank {
  font-size: 13px;
  color: #909399;
}

.login__qr-mask {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.92);
  color: var(--im-primary);
  font-size: 13px;
  line-height: 1.5;
  text-align: center;
}

/* 过期/失效遮罩：整块可点，底部一枚「点击刷新」胶囊把动作指清楚 */
.login__qr-mask--expired {
  cursor: pointer;
  gap: 8px;
  color: var(--im-text-secondary);
}

.login__qr-refresh {
  padding: 4px 14px;
  border-radius: 999px;
  background: var(--im-primary);
  color: #fff;
  font-size: 13px;
  font-weight: 500;
}

.login__qr-tip {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.6;
  text-align: center;
  color: var(--im-text-secondary);
}

/* 项目没有 --im-danger 这个变量（见 styles/index.css），跟设置页钱包那里一样用字面色 */
.login__qr-tip--error {
  color: #f56c6c;
}

.login__tip {
  margin: 16px 0 0;
  padding-top: 12px;
  border-top: 1px solid var(--im-border);
  font-size: 13px;
  color: var(--im-text-secondary);
  text-align: center;
}

.login__tip-sep {
  margin: 0 8px;
  color: var(--im-border);
}

/* 注册弹窗里的协议链接：跟在勾选框文案后面，不能把行高撑开 */
.login__legal-link {
  color: var(--im-primary, #409eff);
  text-decoration: none;
}

.login__legal-link:hover {
  text-decoration: underline;
}

.login__legal-tip {
  font-size: 12px;
  color: var(--im-text-secondary);
}

/* 清单加载失败那一行：得比旁边的辅助文案略略抢一眼，但不能当成错误红吓 */
.login__legal-error {
  font-size: 12px;
  line-height: 1.6;
  color: var(--el-color-warning, #e6a23c);
}
</style>
