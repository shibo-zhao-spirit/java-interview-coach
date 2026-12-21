<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api, sendAnswer, type Config, type Session, type Report } from './practice'
import ScoreDetails from './ScoreDetails.vue'

const config = ref<Config>()
const session = ref<Session>()
const report = ref<Report>()
const question = computed(() => session.value?.currentQuestion)
const draft = ref('')
const phase = ref('')
const busy = ref(false)
const error = ref('')
const remaining = computed(() => session.value?.remainingSessionsToday ?? config.value?.remainingSessionsToday)
const processing = computed(() => phase.value || (question.value?.status === 'PROCESSING'
  ? question.value.interactionStatus : ''))
const statusText: Record<string, string> = {
  SUBMITTING: '正在提交回答…',
  ASSESSING: '正在核对回答要点…',
  GENERATING_FOLLOW_UP: '正在生成追问…',
  SCORING: '正在评分…'
}
let poll: number | undefined
let createKey = ''
const savedId = 'coach.currentSession'

async function display(view: Session) {
  window.clearTimeout(poll)
  session.value = view
  sessionStorage.setItem(savedId, view.id)
  if (view.status === 'SETTLED') {
    report.value = await api<Report>('sessions/' + view.id + '/report')
  } else if (view.currentQuestion?.status === 'PROCESSING') {
    poll = window.setTimeout(restore, 1500)
  }
}

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await action()
  } catch (e) {
    error.value = e instanceof Error && !(e instanceof TypeError || e instanceof DOMException)
      ? e.message : '连接中断，重新连接后可继续作答。'
  } finally {
    phase.value = ''
    busy.value = false
  }
}

function restore() {
  return run(async () => {
    config.value = await api<Config>('config')
    const id = config.value.activeSessionId || sessionStorage.getItem(savedId)
    if (!id) return
    const view = await api<Session>('sessions/' + id).catch(e => {
      if (!config.value?.activeSessionId) sessionStorage.removeItem(savedId)
      throw e
    })
    if (question.value?.id !== view.currentQuestion?.id ||
        question.value?.answers.length !== view.currentQuestion?.answers.length) draft.value = ''
    await display(view)
  })
}

function start() {
  return run(async () => {
    createKey ||= crypto.randomUUID()
    const view = await api<Session>('sessions', { method: 'POST', headers: { 'Idempotency-Key': createKey } })
    createKey = ''
    report.value = undefined
    draft.value = ''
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
    draft.value = ''
  })
}

function next() {
  return run(async () => {
    const url = 'sessions/' + session.value!.id + '/questions/' + question.value!.id + '/next'
    await display(await api<Session>(url, { method: 'POST' }))
    window.scrollTo(0, 0)
  })
}

function reconnect() {
  if (error.value || processing.value) void restore()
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
  <header>
    <div class="bar">
      <div class="brand">
        <svg width="34" height="34" viewBox="0 0 36 36" aria-hidden="true">
          <rect x="1" y="1" width="34" height="34" rx="10" fill="#116854"/>
          <path d="m13 11-7 7 7 7m10-14 7 7-7 7M20 8l-4 20" stroke="#fff" stroke-width="2.3"
            stroke-linecap="round" stroke-linejoin="round" fill="none"/>
        </svg>
        Java 面试陪练
      </div>
      <div v-if="config" class="meta">
        <span v-if="config.mockEnabled" class="tag">模拟评分</span>
        今日剩余 {{ remaining }} 轮
      </div>
    </div>
  </header>

  <main>
    <div v-if="error" class="notice error" role="alert">
      <span>{{ error }}</span>
      <button class="link" :disabled="busy" @click="restore">重新加载</button>
    </div>
    <template v-if="report">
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
      <button v-if="remaining" :disabled="busy" @click="start">再练一轮 <span>→</span></button>
    </template>

    <template v-else-if="session?.status === 'IN_PROGRESS' && question">
      <div class="progress">
        <span>第 {{ session.currentIndex + 1 }} / {{ session.questionCount }} 题</span>
        <div class="steps" aria-hidden="true">
          <i v-for="n in session.questionCount" :key="n" :class="{ filled: n <= session.currentIndex + 1 }"></i>
        </div>
        <span>{{ question.originalQuestion.category }}</span>
      </div>
      <article class="card">
        <div class="eyebrow">原题</div>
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
            <button :disabled="busy" @click="next">
              {{ session.currentIndex + 1 === session.questionCount ? '查看本轮报告' : '下一题' }} <span>→</span>
            </button>
          </div>
        </template>
        <form v-else-if="!processing" @submit.prevent="submit">
          <label for="answer">{{ question.status === 'FOLLOW_UP' ? '补充回答' : '我的回答' }}</label>
          <textarea id="answer" v-model="draft" maxlength="2000" :disabled="busy" required
            :rows="question.followups.length ? 4 : 7"
            :placeholder="question.followups.length ? '只需补充上面追问的内容…' : '像面试时一样，用自己的话回答…'"></textarea>
          <div class="actions">
            <small>{{ draft.length }} / 2000</small>
            <button :disabled="busy || !draft.trim()">
              {{ question.status === 'FOLLOW_UP' ? '提交补充' : '提交回答' }} <span>→</span>
            </button>
          </div>
        </form>
      </article>
    </template>

    <section v-else-if="config && !error && !busy" class="card intro">
      <div class="eyebrow">Java 实习面试</div>
      <h1>练习把答案讲清楚</h1>
      <p>用自己的话回答。漏掉要点或没讲清时，面试官会针对那一点追问，每题最多两次。答完就能查看得分和漏点。</p>
      <div class="facts">
        <div><b>{{ config.guestQuestionsPerSession }}</b> 题 / 游客每轮</div>
        <div><b>{{ config.userQuestionsPerSession }}</b> 题 / 登录用户每轮</div>
      </div>
      <button :disabled="!remaining" @click="start">
        {{ remaining ? '开始练习' : '今日练习已完成' }} <span v-if="remaining">→</span>
      </button>
    </section>
    <p v-else-if="!error" role="status">正在加载练习…</p>
  </main>
</template>

<style src="./practice.css"></style>
