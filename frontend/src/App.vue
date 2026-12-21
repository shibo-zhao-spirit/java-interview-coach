<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api, ApiError, currentUser, loadWorkspace, post, sendAnswer, type Workspace, type Session, type Report } from './practice'
import AccountDialog from './AccountDialog.vue'
import Icon from './Icon.vue'
import NewPractice from './NewPractice.vue'
import ScoreDetails from './ScoreDetails.vue'
import WorkspaceShell from './WorkspaceShell.vue'

const workspace = ref<Workspace>()
const session = ref<Session>()
const report = ref<Report>()
const question = computed(() => session.value?.currentQuestion)
const active = computed(() => session.value?.status === 'IN_PROGRESS')
const accountOpen = ref(false)
const draft = ref('')
const phase = ref('')
const busy = ref(false)
const error = ref('')
const notice = ref('')
const processing = computed(() => phase.value || (question.value?.status === 'PROCESSING'
  ? question.value.interactionStatus || 'PROCESSING' : ''))
const statusText: Record<string, string> = {
  SUBMITTING: '正在提交回答…',
  ASSESSING: '正在核对回答要点…',
  GENERATING_FOLLOW_UP: '正在生成追问…',
  SCORING: '正在评分…'
}
let poll: number | undefined
let pendingCreate: { key: string, category: string | null } | undefined
const savedId = 'coach.currentSession'

function clearSession() {
  window.clearTimeout(poll)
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
  session.value = view
  pendingCreate = undefined
  sessionStorage.setItem(savedId, view.id)
  if (view.status === 'SETTLED') {
    report.value = await api<Report>('sessions/' + view.id + '/report')
  } else if (view.currentQuestion?.status === 'PROCESSING') {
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
    phase.value = ''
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
  return run(restoreWorkspace)
}

function accountChanged() {
  accountOpen.value = false
  clearSession()
  workspace.value = undefined
  void restore()
}

function newPractice() {
  return run(async () => {
    if (!active.value) clearSession()
    await restoreWorkspace()
    if (active.value) notice.value = '已有进行中的练习，请完成本轮后再新建。'
    window.scrollTo(0, 0)
  })
}

function start(category: string | null) {
  const config = workspace.value?.config
  if (!config?.remainingSessionsToday || config.activeSessionId || active.value) return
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
      if (e.code === 'DAILY_LIMIT_REACHED') config.remainingSessionsToday = 0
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
  if (!view || !q || processing.value || !draft.value.trim()) return
  return run(async () => {
    phase.value = 'SUBMITTING'
    let failure: unknown
    try {
      await sendAnswer(view, draft.value.trim(), value => { phase.value = value })
    } catch (e) {
      failure = e
    }
    const fresh = await api<Session>('sessions/' + view.id)
    await display(fresh)
    if (fresh.currentQuestion?.id === q.id && fresh.currentQuestion.answers.length === q.answers.length) {
      throw failure || new Error('回答尚未收到，请重试。')
    }
  })
}

function next() {
  return run(async () => {
    const url = 'sessions/' + session.value!.id + '/questions/' + question.value!.id + '/next'
    await display(await post<Session>(url))
  })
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
  <WorkspaceShell :workspace="workspace" :busy="busy || !!processing" :active="active"
    @account="accountOpen = true" @create="newPractice">
    <div v-if="notice" class="notice" role="status">{{ notice }}</div>
    <div v-if="error" class="notice error" role="alert">
      <span>{{ error }}</span>
      <button class="link" :disabled="busy" @click="restore">重新加载</button>
    </div>
    <template v-if="report && workspace">
      <section class="report-head">
        <div>
          <div class="eyebrow">本轮共 {{ report.questions.length }} 题</div>
          <h1>本轮报告</h1>
        </div>
        <div v-if="report.totalScore !== null" class="total">
          <b>{{ report.totalScore }}</b> / {{ report.scoredMaxScore }} 分
        </div>
      </section>
      <p v-if="report.scoreStatus !== 'SCORED'" class="notice">
        {{ report.scoreStatus === 'PARTIAL' ? '本轮未完整评分，得分和满分只统计已评分题。' : '本轮未评分，可逐题查看参考答案。' }}
      </p>
      <article v-for="(item, i) in report.questions" :key="item.id" class="card">
        <div class="eyebrow">第 {{ i + 1 }} 题 · {{ item.originalQuestion.category }}</div>
        <h2>{{ item.originalQuestion.prompt }}</h2>
        <ScoreDetails :result="item.result" />
      </article>
      <div class="actions">
        <button v-if="!workspace.user" class="link" :disabled="busy" @click="accountOpen = true">登录或注册</button>
        <button v-if="workspace.config.remainingSessionsToday" class="primary" :disabled="busy" @click="newPractice">
          再练一轮 <Icon name="arrow" />
        </button>
        <span v-else>今日练习次数已用完</span>
      </div>
    </template>

    <template v-else-if="session?.status === 'IN_PROGRESS' && question">
      <div class="progress">
        <span>第 {{ session.currentIndex + 1 }} / {{ session.questionCount }} 题</span>
        <div class="steps" aria-hidden="true">
          <i v-for="n in session.questionCount" :key="n" :class="{ filled: n <= session.currentIndex + 1 }"></i>
        </div>
        <span>{{ question.originalQuestion.category }}</span>
      </div>
      <div v-if="session.supplementedQuestionCount" class="supplement">
        {{ session.category }} 题量不足，本轮从其他公开题中补齐 {{ session.supplementedQuestionCount }} 题。
      </div>
      <article class="card">
        <div class="eyebrow">原题{{ question.supplemented ? ' · 补充题' : '' }}</div>
        <h1>{{ question.originalQuestion.prompt }}</h1>
        <div v-if="question.answers.length" class="timeline">
          <div class="answer">
            <strong>我的初答</strong><p>{{ question.answers[0].answerText }}</p>
          </div>
          <template v-for="f in question.followups" :key="f.id">
            <div class="followup">
              <strong>追问 {{ f.sequenceNo }} / 2</strong>
              <p>{{ f.prompt }}</p>
            </div>
            <div v-if="question.answers[f.sequenceNo]" class="answer">
              <strong>我的补充</strong><p>{{ question.answers[f.sequenceNo].answerText }}</p>
            </div>
          </template>
        </div>

        <div v-if="processing && !error" class="pending" role="status">
          {{ statusText[processing] || '正在处理回答…' }}
        </div>
        <template v-else-if="question.result">
          <ScoreDetails :result="question.result" />
          <div class="actions">
            <button class="primary" :disabled="busy" @click="next">
              {{ session.currentIndex + 1 === session.questionCount ? '查看本轮报告' : '下一题' }} <Icon name="arrow" />
            </button>
          </div>
        </template>
        <form v-else-if="!processing" class="answer-form" @submit.prevent="submit">
          <label for="answer">{{ question.status === 'FOLLOW_UP' ? '补充回答' : '我的回答' }}</label>
          <textarea id="answer" v-model="draft" maxlength="2000" :disabled="busy" required
            :rows="question.followups.length ? 4 : 7"
            :placeholder="question.followups.length ? '只需补充上面追问的内容…' : '像面试时一样，用自己的话回答…'"></textarea>
          <div class="actions">
            <small>{{ draft.length }} / 2000</small>
            <button class="primary" :disabled="busy || !draft.trim()">
              {{ question.status === 'FOLLOW_UP' ? '提交补充' : '提交回答' }} <Icon name="arrow" />
            </button>
          </div>
        </form>
      </article>
    </template>

    <NewPractice v-else-if="workspace && !session && !workspace.config.activeSessionId"
      :key="workspace.user?.id ?? 'guest'" :workspace="workspace" :busy="busy"
      @account="accountOpen = true" @start="start" @retry="restore" />
    <p v-else-if="!error" role="status">正在加载练习…</p>
  </WorkspaceShell>

  <AccountDialog v-if="accountOpen && workspace" :user="workspace.user" :active="active"
    :has-draft="!!draft" @close="accountOpen = false" @changed="accountChanged" />
</template>

<style src="./practice.css"></style>
