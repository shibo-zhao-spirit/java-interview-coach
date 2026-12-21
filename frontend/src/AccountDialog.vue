<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ApiError, post, type User } from './practice'
import Icon from './Icon.vue'
import { useCooldown } from './useCooldown'

const props = defineProps<{ user: User | null, active: boolean, hasDraft: boolean }>()
const emit = defineEmits<{ close: [], changed: [] }>()
const dialog = ref<HTMLDialogElement>()
const register = ref(false)
const email = ref('')
const password = ref('')
const busy = ref(false)
const error = ref('')
const action = computed(() => props.user ? '退出登录' : register.value ? '注册' : '登录')
const { seconds, wait } = useCooldown('login')
const limited = computed(() => !props.user && !register.value && seconds.value > 0)

onMounted(() => dialog.value?.showModal())

async function submit() {
  if (busy.value || limited.value) return
  busy.value = true
  error.value = ''
  try {
    if (props.user) await post<void>('auth/logout')
    else await post<User>(register.value ? 'auth/register' : 'auth/login',
      { email: email.value.trim(), password: password.value })
    emit('changed')
  } catch (e) {
    if (e instanceof ApiError && e.retryAfter) wait(e.retryAfter)
    else error.value = e instanceof ApiError ? e.message : '连接中断，请检查网络后重试。'
  } finally {
    password.value = ''
    busy.value = false
  }
}
</script>

<template>
  <dialog ref="dialog" aria-labelledby="auth-title" @cancel.prevent="!busy && emit('close')"
    @click.self="!busy && emit('close')">
    <form @submit.prevent="submit">
      <div class="heading">
        <h2 id="auth-title">{{ action }}</h2>
        <button type="button" class="icon-button" aria-label="关闭" :disabled="busy" @click="emit('close')">
          <Icon name="close" />
        </button>
      </div>
      <p v-if="user">确认退出 {{ user.email }}？</p>
      <template v-else>
        <label>邮箱
          <input v-model="email" type="email" required maxlength="320" :disabled="busy" autofocus
            autocomplete="username" placeholder="请输入邮箱" />
        </label>
        <label>密码
          <input v-model="password" type="password" required minlength="8" maxlength="72" :disabled="busy"
            :autocomplete="register ? 'new-password' : 'current-password'" placeholder="8 至 72 个字符" />
        </label>
      </template>
      <p v-if="active" class="hint">
        {{ user ? '再次登录后可继续本轮练习。' : '当前游客练习会保留，退出账号后可在本浏览器继续。' }}
        {{ hasDraft ? '尚未提交的草稿将清空。' : '' }}
      </p>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="limited" class="hint" role="status">登录过于频繁，请在 {{ seconds }} 秒后重试。</p>
      <button class="primary" :disabled="busy || limited">{{ busy ? '处理中…' : action }}</button>
      <button v-if="!user" type="button" class="link" :disabled="busy"
        @click="register = !register; error = ''; password = ''">
        {{ register ? '已有账号，去登录' : '还没有账号？注册' }}
      </button>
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
.link { display: block; margin: 16px auto 0; font-size: 14px }
</style>
