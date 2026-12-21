<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import type { AnswerUpdate, Question, Session } from './practice'
import ScoreDetails from './ScoreDetails.vue'
import Icon from './Icon.vue'

const props = defineProps<{
  session: Session
  question: Question
  live?: AnswerUpdate
  busy: boolean
  cooldown: number
  failed: boolean
}>()
const draft = defineModel<string>({ required: true })
defineEmits<{ submit: [], next: [] }>()

const statusText: Record<string, string> = {
  SUBMITTING: '正在提交回答…',
  ASSESSING: '正在核对回答要点…',
  GENERATING_FOLLOW_UP: '正在生成追问…',
  SCORING: '正在评分…'
}
const result = computed(() => props.live?.type === 'result' ? props.live.result : props.question.result)
const waiting = computed(() => !!props.live || props.question.status === 'PROCESSING')
const progress = computed(() => {
  const event = props.live
  if (event?.type === 'token') return event.text
  if (event?.type === 'followup') return '正在同步追问…'
  const phase = event?.type === 'status' ? event.interactionStatus : props.question.interactionStatus
  return statusText[phase] || '正在处理回答…'
})

// 同一序号先展示追问，再展示其补充回答。快照到达后整体替换临时内容。
const timeline = computed(() => {
  const { answers, followups } = props.question
  const entries = answers.map(a => ({ order: 2 * a.sequenceNo, text: a.answerText }))
  for (const f of followups) entries.push({ order: 2 * f.sequenceNo - 1, text: f.prompt })
  if (props.live) {
    entries.push({ order: 2 * followups.length, text: draft.value.trim() })
    if (props.live.type === 'followup') {
      entries.push({ order: 2 * props.live.sequenceNo - 1, text: props.live.prompt })
    }
  }
  return entries.sort((a, b) => a.order - b.order)
})
const thread = ref<HTMLElement>()
function showPrevious() {
  const answers = thread.value?.querySelectorAll('.answer')
  answers?.[answers.length - 1]?.scrollIntoView({ block: 'start' })
}
function showLatest() {
  const el = thread.value
  if (!el) return
  const last = el.lastElementChild
  if (last && (result.value || last.clientHeight > el.clientHeight)) {
    last.scrollIntoView({ block: 'start' })
  } else {
    el.scrollTop = el.scrollHeight
  }
}
onMounted(showLatest)
// 同步完成后输入框重新占用底部空间，需要按新的可视高度定位追问。
watch([() => timeline.value.length, () => !!result.value, waiting], showLatest, { flush: 'post' })
</script>

<template>
  <article class="interview">
    <div class="original">
      <div class="progress">
        <span>第 {{ session.currentIndex + 1 }} / {{ session.questionCount }} 题</span>
        <div class="steps" aria-hidden="true">
          <i v-for="n in session.questionCount" :key="n" :class="{ filled: n <= session.currentIndex + 1 }"></i>
        </div>
        <span>{{ question.originalQuestion.category }}{{ question.supplemented ? ' · 补充题' : '' }}</span>
      </div>
      <div class="label">
        <strong>原题</strong>
        <button v-if="timeline.length" class="link" @click="showPrevious">查看上一答</button>
      </div>
      <h1>{{ question.originalQuestion.prompt }}</h1>
      <small v-if="session.supplementedQuestionCount">
        {{ session.category }} 题量不足，本轮从其他公开题中补齐 {{ session.supplementedQuestionCount }} 题。
      </small>
    </div>

    <div v-if="timeline.length || result || waiting" ref="thread" class="thread" role="region"
      aria-label="答题记录与评分" tabindex="0">
      <div v-for="entry in timeline" :key="entry.order" :class="entry.order % 2 ? 'followup' : 'answer'">
        <strong v-if="entry.order % 2">追问 {{ (entry.order + 1) / 2 }} / 2</strong>
        <strong v-else>{{ entry.order ? '我的补充' : '我的初答' }}</strong>
        <p>{{ entry.text }}</p>
      </div>
      <ScoreDetails v-if="result" :result="result" expanded />
    </div>

    <div v-if="result" class="footer actions">
      <button class="primary" :disabled="busy || waiting" @click="$emit('next')">
        {{ session.currentIndex + 1 === session.questionCount ? '查看本轮报告' : '下一题' }}
        <Icon name="arrow" />
      </button>
    </div>
    <div v-else-if="waiting" class="footer pending" role="status">
      {{ failed ? '正在等待确认答题状态，请查询进度。' : progress }}
    </div>
    <form v-else class="footer answer-form" :class="{ initial: !timeline.length }" @submit.prevent="$emit('submit')">
      <div class="label">
        <label for="answer">{{ question.status === 'FOLLOW_UP' ? '补充回答' : '我的回答' }}</label>
        <small>{{ draft.length }} / 2000</small>
      </div>
      <textarea id="answer" v-model="draft" maxlength="2000" :disabled="busy" required
        :rows="question.followups.length ? 3 : 6"
        :placeholder="question.followups.length ? '只需补充上面追问的内容…' : '像面试时一样，用自己的话回答…'"></textarea>
      <div class="actions">
        <small v-if="cooldown" role="status">提交过于频繁，请在 {{ cooldown }} 秒后重试。</small>
        <button class="primary" :disabled="busy || !!cooldown || !draft.trim()">
          {{ question.status === 'FOLLOW_UP' ? '提交补充' : '提交回答' }} <Icon name="arrow" />
        </button>
      </div>
    </form>
  </article>
</template>

<style scoped>
.interview { display: flex; flex-direction: column; flex: 1; min-height: 0 }
.original { flex: none; max-height: 38%; overflow: auto; border-bottom: 1px solid var(--line); padding-bottom: 18px }
.original h1 { font-size: clamp(18px, 2vw, 24px); margin-top: 6px; white-space: pre-wrap }
.original small { display: block; margin-top: 10px }
.label { display: flex; align-items: center; justify-content: space-between; font-size: 14px }
.label button { font-size: 13px; margin-right: 4px }
.thread { flex: 1; overflow: auto; min-height: 0; padding-right: 6px; overscroll-behavior: contain }
.thread:focus-visible { outline-offset: -2px }
.thread > div { margin: 18px 0 }
.thread strong { font-size: 14px }
.thread p { margin-top: 4px }
.followup { padding: 4px 16px; border-left: 3px solid }
.footer { flex: none; border-top: 1px solid var(--line); margin-top: 0; padding: 16px 0 24px }
.answer-form label { font-weight: 600 }
textarea {
  display: block; background: white; color: inherit; font: inherit; width: 100%; resize: none;
  border: 1px solid #bbb; border-radius: 10px; padding: 12px; margin-top: 8px; max-height: 25dvh;
}
.answer-form .actions { margin-top: 12px }
.initial { flex: 1; display: flex; flex-direction: column; min-height: 0; border-top: none }
.initial textarea { flex: 1; min-height: 0; max-height: none }
.actions button { flex: none }
@media (max-height: 700px), (max-width: 560px) {
  .footer { padding: 10px 0 12px }
  .progress { margin-bottom: 8px }
  .original { padding-bottom: 10px }
  .original small { margin-top: 4px; font-size: 12px }
  textarea { max-height: 15dvh; padding: 8px }
  .answer-form .actions { margin-top: 8px }
}
</style>
