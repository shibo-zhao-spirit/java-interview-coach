<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  api, ApiError, currentUser, loadReport, loadWorkspace, post, quotaNotice, sendAnswer,
  type Workspace, type Session, type Report, type AnswerUpdate, type ReviewSection
} from './practice'
import AccountDialog from './AccountDialog.vue'
import QuestionPanel from './QuestionPanel.vue'
import { useCooldown } from './useCooldown'
import Icon from './Icon.vue'
import NewPractice from './NewPractice.vue'
import ReviewPage from './ReviewPage.vue'
import RoundReport from './RoundReport.vue'
import WorkspaceShell from './WorkspaceShell.vue'

const workspace = ref<Workspace>()
const session = ref<Session>()
const report = ref<Report>()
const review = ref<ReviewSection>()
const question = computed(() => session.value?.currentQuestion)
const active = computed(() => session.value?.status === 'IN_PROGRESS')
const accountOpen = ref(false)
const draft = ref('')
const live = ref<AnswerUpdate>()
const { seconds: startWait, wait: limitStart } = useCooldown('start')
const { seconds: answerWait, wait: limitAnswer } = useCooldown('answer')
const busy = ref(false)
const error = ref('')
const notice = ref('')
const processing = computed(() => !!live.value || question.value?.status === 'PROCESSING')
let pollStarted = 0
let poll: number | undefined
let pendingCreate: { key: string, category: string | null } | undefined
const savedId = 'coach.currentSession'

function clearSession() {
  window.clearTimeout(poll)
  live.value = undefined
  pollStarted = 0
  session.value = undefined
  report.value = undefined
  draft.value = ''
  pendingCreate = undefined
  sessionStorage.removeItem(savedId)
}

async function display(view: Session) {
  window.clearTimeout(poll)
  const config = workspace.value!.config
  config.remainingSessionsToday = view.remainingSessionsToday
  config.activeSessionId = view.status === 'IN_PROGRESS' ? view.id : null
  if (view.status === 'ABANDONED') {
    clearSession()
    return
  }
  const changedQuestion = question.value?.id !== view.currentQuestion?.id
  if (changedQuestion || question.value?.answers.length !== view.currentQuestion?.answers.length) {
    draft.value = ''
  }
  if (session.value?.id !== view.id) report.value = undefined
  if (changedQuestion) window.scrollTo(0, 0)
  live.value = undefined
  session.value = view
  pendingCreate = undefined
  sessionStorage.setItem(savedId, view.id)
  if (view.currentQuestion?.status !== 'PROCESSING') pollStarted = 0
  if (view.status === 'SETTLED') {
    report.value = await loadReport(view.id)
  } else if (view.currentQuestion?.status === 'PROCESSING') {
    pollStarted ||= Date.now()
    if (Date.now() - pollStarted > 90000) {
      error.value = '处理时间较长，已暂停自动查询。请稍后查询进度，无需重新提交。'
      return
    }
    poll = window.setTimeout(() => run(() => fetchSession(view.id)), 1500)
  }
}

async function fetchSession(id: string) {
  await display(await api<Session>('sessions/' + id))
}

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await action()
  } catch (e) {
    error.value = e instanceof Error && !(e instanceof TypeError || e instanceof DOMException || e instanceof SyntaxError)
      ? e.message : '连接中断，重新连接后可继续练习。'
  } finally {
    busy.value = false
  }
}

async function restoreWorkspace() {
  const fresh = await loadWorkspace()
  if (workspace.value && workspace.value.user?.id !== fresh.user?.id) clearSession()
  workspace.value = fresh
  const activeId = fresh.config.activeSessionId
  const id = activeId || sessionStorage.getItem(savedId)
  if (!id) return
  try {
    await fetchSession(id)
  } catch (e) {
    if (activeId || !(e instanceof ApiError && e.status === 404)) throw e
    // 缓存的旧报告可能已不可访问，不能阻止当前身份建轮。
    clearSession()
  }
}

function restore() {
  pollStarted = 0
  return run(restoreWorkspace)
}

function accountChanged() {
  accountOpen.value = false
  clearSession()
  workspace.value = undefined
  void restore().then(() => {
    if (active.value) review.value = undefined
  })
}

function navigate(section?: ReviewSection) {
  // 翻看历史报告不会覆盖当前轮次、草稿或用于刷新的轮次 ID。
  review.value = section
  notice.value = ''
  window.scrollTo(0, 0)
}

function newPractice() {
  if (review.value && active.value) return navigate()
  navigate()
  return run(async () => {
    if (!active.value) clearSession()
    await restoreWorkspace()
    if (active.value) notice.value = '已有进行中的练习，请完成本轮后再新建。'
    window.scrollTo(0, 0)
  })
}

function start(category: string | null) {
  const config = workspace.value?.config
  if (startWait.value || !config?.remainingSessionsToday || config.activeSessionId || active.value) return
  return run(async () => {
    // 另一标签页可能已切换账号，不能按旧页面的题数和分类直接扣轮次。
    if ((await currentUser())?.id !== workspace.value?.user?.id) {
      await restoreWorkspace()
      notice.value = '登录状态已变更，已刷新练习信息。'
      return
    }
    if (!pendingCreate || pendingCreate.category !== category) {
      pendingCreate = { key: crypto.randomUUID(), category }
    }
    let view: Session
    try {
      view = await post<Session>('sessions', { category }, pendingCreate.key)
    } catch (e) {
      if (!(e instanceof ApiError)) throw e
      if (e.retryAfter) return limitStart(e.retryAfter)
      if (e.code === 'DAILY_LIMIT_REACHED') {
        config.remainingSessionsToday = 0
        return
      }
      if (e.status !== 409 || !e.activeSessionId) throw e
      config.activeSessionId = e.activeSessionId
      await fetchSession(e.activeSessionId)
      notice.value = '已恢复进行中的练习，没有新建轮次。'
      return
    }
    await display(view)
  })
}

function submit() {
  const view = session.value
  const q = view?.currentQuestion
  const text = draft.value.trim()
  if (!view || !q || processing.value || answerWait.value || !text) return
  if (q.status !== 'ANSWERING' && q.status !== 'FOLLOW_UP') return
  return run(async () => {
    live.value = { type: 'status', interactionStatus: 'SUBMITTING' }
    let failure: unknown
    try {
      await sendAnswer(view, text, event => { live.value = event })
    } catch (e) {
      // 应用限流发生在接收回答之前，保留输入，不进入 AI 处理或降级流程。
      if (e instanceof ApiError && e.status === 429) {
        live.value = undefined
        if (e.retryAfter) return limitAnswer(e.retryAfter)
        throw e
      }
      failure = e
    }
    // 断线后若查询也失败，保留流中已收到的内容并锁住提交，只允许查询。
    const fresh = await api<Session>('sessions/' + view.id)
    await display(fresh)
    const current = fresh.currentQuestion
    if (current?.id === q.id && current.status === 'SCORED'
        && ['BASIC_COMPLETE', 'HINT_MISSED'].includes(current.result?.outcome || '')) {
      await advance(view.id, q.id)
      return
    }
    if (current?.id === q.id && current.status === q.status && current.answers.length === q.answers.length) {
      throw failure || new Error('回答尚未收到，请重试。')
    }
  })
}

async function advance(sessionId: string, questionId: string) {
  await display(await post<Session>('sessions/' + sessionId + '/questions/' + questionId + '/next'))
}

function next() {
  return run(() => advance(session.value!.id, question.value!.id))
}

function reconnect() {
  if (!accountOpen.value && (error.value || processing.value)) void restore()
}
onMounted(() => {
  void restore()
  window.addEventListener('online', reconnect)
})
onBeforeUnmount(() => {
  window.clearTimeout(poll)
  window.removeEventListener('online', reconnect)
})
</script>

<template>
  <WorkspaceShell :workspace="workspace" :busy="busy || processing" :active="active" :review="review"
    @account="accountOpen = true" @create="newPractice" @review="navigate">
    <div v-if="notice" class="notice" role="status">{{ notice }}</div>
    <div v-if="error && !(review && workspace)" class="notice error" role="alert">
      <span>{{ error }}</span>
      <button class="link" :disabled="busy" @click="restore">{{ processing ? '查询进度' : '重新加载' }}</button>
    </div>
    <ReviewPage v-if="review && workspace" :key="review + (workspace.user?.id ?? 'guest')"
      :section="review" :user="workspace.user"
      :active="active" :has-report="!!report" @back="navigate()" @login="accountOpen = true"
      @identity-changed="accountChanged" />
    <template v-else-if="report && workspace">
      <div v-if="!workspace.user" class="notice" role="status">
        <p v-if="!workspace.config.remainingSessionsToday">{{ quotaNotice(workspace) }}</p>
        <p>登录后每题都有追问深挖与错题记录</p>
        <button class="link" :disabled="busy" @click="accountOpen = true">登录或注册</button>
      </div>
      <RoundReport :report="report" />
      <div class="actions">
        <button v-if="workspace.config.remainingSessionsToday" class="primary" :disabled="busy" @click="newPractice">
          再练一轮 <Icon name="arrow" />
        </button>
        <span v-else-if="workspace.user">{{ quotaNotice(workspace) }}</span>
        <button v-else class="primary" :disabled="busy" @click="accountOpen = true">登录后继续练习</button>
      </div>
    </template>

    <QuestionPanel v-else-if="session?.status === 'IN_PROGRESS' && question"
      :key="question.id" v-model="draft" :session="session" :question="question" :live="live"
      :busy="busy" :cooldown="answerWait" :failed="!!error" @submit="submit" @next="next" />

    <NewPractice v-else-if="workspace && !session && !workspace.config.activeSessionId"
      :key="workspace.user?.id ?? 'guest'" :workspace="workspace" :busy="busy" :cooldown="startWait"
      @account="accountOpen = true" @start="start" @retry="restore" />
    <p v-else-if="!error" role="status">正在加载练习…</p>
  </WorkspaceShell>

  <AccountDialog v-if="accountOpen && workspace" :user="workspace.user" :active="active"
    :has-draft="!!draft" @close="accountOpen = false" @changed="accountChanged" />
</template>

<style src="./practice.css"></style>
