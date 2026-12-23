<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ApiError, post, type User } from './practice'
import Icon from './Icon.vue'
import { useCooldown } from './useCooldown'

const props = defineProps<{ user: User | null, active: boolean, hasDraft: boolean }>()
const emit = defineEmits<{ close: [], changed: [] }>()
const dialog = ref<HTMLDialogElement>()
type Mode = 'login' | 'register' | 'password-reset'
const mode = ref<Mode>('login')
const reset = computed(() => mode.value === 'password-reset')
const emailInput = ref<HTMLInputElement>()
const email = ref('')
const address = computed(() => email.value.trim().toLowerCase())
const code = ref('')
const password = ref('')
const confirmation = ref('')
const sending = ref(false)
const busy = ref(false)
const pending = computed(() => busy.value || sending.value)
const error = ref('')
const notice = ref('')
const action = computed(() => props.user ? '退出登录' : reset.value ? '重置密码' : mode.value === 'register' ? '注册' : '登录')
const { seconds, wait } = useCooldown('login')
const limited = computed(() => !props.user && mode.value === 'login' && seconds.value > 0)
const deadlines = ref(new Map<string, number>())
const now = ref(Date.now())
const remaining = computed(() => Math.max(0, Math.ceil(((deadlines.value.get(address.value) ?? 0) - now.value) / 1000)))
let timer: number

onMounted(() => {
  dialog.value?.showModal()
  timer = window.setInterval(() => { now.value = Date.now() }, 1000)
})
onBeforeUnmount(() => window.clearInterval(timer))

function switchMode(next: Mode) {
  mode.value = next
  error.value = notice.value = code.value = password.value = confirmation.value = ''
}

function cooldown(seconds: number) {
  now.value = Date.now()
  deadlines.value.set(address.value, now.value + seconds * 1000)
}

async function sendCode() {
  if (pending.value || remaining.value || !emailInput.value?.reportValidity()) return
  sending.value = true
  error.value = notice.value = ''
  try {
    await post<void>('auth/' + mode.value + '/code', { email: address.value })
    code.value = ''
    cooldown(60)
    notice.value = reset.value ? '若该邮箱已注册，请查收重置验证码，10 分钟内有效。' : '验证码已发送，10 分钟内有效。'
  } catch (e) {
    if (e instanceof ApiError && e.retryAfter) cooldown(e.retryAfter)
    error.value = e instanceof ApiError ? e.message : '发送请求未确认，请检查收件箱或稍后重试。'
  } finally {
    sending.value = false
  }
}

async function submit() {
  if (pending.value || limited.value) return
  if (reset.value && password.value !== confirmation.value) {
    error.value = '两次输入的密码不一致。'
    return
  }
  busy.value = true
  error.value = notice.value = ''
  try {
    if (props.user) await post<void>('auth/logout')
    else {
      await post('auth/' + mode.value, { email: address.value, password: password.value,
        code: mode.value === 'login' ? undefined : code.value })
      if (reset.value) {
        switchMode('login')
        notice.value = '密码已重置，请使用新密码登录。'
        return
      }
    }
    emit('changed')
  } catch (e) {
    if (e instanceof ApiError && e.retryAfter) wait(e.retryAfter)
    else error.value = e instanceof ApiError ? e.message : '连接中断，请检查网络后重试。'
  } finally {
    password.value = confirmation.value = ''
    busy.value = false
  }
}
</script>

<template>
  <dialog ref="dialog" aria-labelledby="auth-title" @cancel.prevent="!pending && emit('close')"
    @click.self="!pending && emit('close')">
    <form @submit.prevent="submit">
      <div class="heading">
        <h2 id="auth-title">{{ action }}</h2>
        <button type="button" class="icon-button" aria-label="关闭" :disabled="pending" @click="emit('close')">
          <Icon name="close" />
        </button>
      </div>
      <p v-if="user">确认退出 {{ user.email }}？</p>
      <template v-else>
        <label>邮箱
          <input ref="emailInput" v-model="email" type="email" required maxlength="320" :disabled="pending" autofocus
            @input="code = notice = error = ''"
            autocomplete="username" placeholder="请输入邮箱" />
        </label>
        <template v-if="mode !== 'login'">
          <label for="email-code">验证码</label>
          <div class="code-row">
            <input id="email-code" v-model="code" required inputmode="numeric" pattern="[0-9]{6}"
              autocomplete="one-time-code" maxlength="6" :disabled="pending" placeholder="6 位数字" />
            <button type="button" :disabled="pending || remaining > 0" @click="sendCode">
              {{ sending ? '发送中…' : remaining > 60 ? '今日已达上限' : remaining ? remaining + ' 秒后重发' : '发送验证码' }}
            </button>
          </div>
        </template>
        <p v-if="notice" class="hint" role="status">{{ notice }}</p>
        <label>{{ reset ? '新密码' : '密码' }}
          <input v-model="password" type="password" required minlength="8" maxlength="72" :disabled="pending"
            :autocomplete="mode === 'login' ? 'current-password' : 'new-password'" placeholder="8 至 72 个字符" />
        </label>
        <label v-if="reset">确认新密码
          <input v-model="confirmation" type="password" required minlength="8" maxlength="72" :disabled="pending"
            autocomplete="new-password" placeholder="再次输入新密码" />
        </label>
      </template>
      <p v-if="active && !reset" class="hint">
        {{ user ? '再次登录后可继续本轮练习。' : '当前游客练习会保留，退出账号后可在本浏览器继续。' }}
        {{ hasDraft ? '尚未提交的草稿将清空。' : '' }}
      </p>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="limited" class="hint" role="status">登录过于频繁，请在 {{ seconds }} 秒后重试。</p>
      <button class="primary" :disabled="pending || limited">{{ busy ? '处理中…' : mode === 'register' ? '注册并登录' : action }}</button>
      <div v-if="!user" class="links">
        <button type="button" class="link" :disabled="pending" @click="switchMode(mode === 'login' ? 'register' : 'login')">
          {{ reset ? '返回登录' : mode === 'register' ? '已有账号，去登录' : '还没有账号？注册' }}
        </button>
        <button v-if="mode === 'login'" type="button" class="link" :disabled="pending"
          @click="switchMode('password-reset')">忘记密码？</button>
      </div>
    </form>
  </dialog>
</template>

<style scoped>
dialog { width: min(404px, 92vw); padding: 0; border: 1px solid var(--line); border-radius: 16px; color: black }
form { padding: 26px 30px 30px; overflow-wrap: anywhere }
.heading { display: flex; align-items: center; justify-content: space-between }
.heading h2 { font-size: 23px }
label { display: block; margin-top: 18px; font-size: 14px; font-weight: 600 }
input { width: 100%; margin-top: 6px; padding: 10px 12px; font: inherit; font-weight: 400; font-size: 16px;
  background: white; color: inherit; border: 1px solid var(--line); border-radius: 8px }
.hint, [role=alert] { font-size: 14px; margin-top: 16px }
[role=alert] { font-weight: 600 }
.primary { width: 100%; margin-top: 24px }
.links { display: flex; justify-content: center; flex-wrap: wrap; gap: 8px 24px; margin-top: 16px; font-size: 14px }
.code-row { display: flex; gap: 10px; margin-top: 6px }
.code-row input { min-width: 0; margin: 0 }
.code-row button { flex: none; padding: 8px 12px; border-color: var(--line); font-size: 14px }
</style>
