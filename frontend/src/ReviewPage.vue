<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  ApiError, currentUser, loadReport, removeMistake, reviewPage, scoreLabels,
  type HistoryItem, type Mistake, type Report, type ReviewSection, type User
} from './practice'
import Icon from './Icon.vue'
import RoundReport from './RoundReport.vue'

const props = defineProps<{ section: ReviewSection, user: User | null, active: boolean, hasReport: boolean }>()
const emit = defineEmits<{ back: [], login: [], identityChanged: [] }>()
const history = computed(() => props.section === 'history')
const title = computed(() => history.value ? '历史记录' : '错题本')
const items = ref<(HistoryItem | Mistake)[]>([])
const cursor = ref<string | null>(null)
const busy = ref(false)
const error = ref('')
const feedback = ref('')
const confirming = ref<string>()
const opened = ref<Report>()
const questionId = ref<string>()
let listScroll = 0
let disposed = false

const dateFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hour12: false
})
function date(value: string) {
  return dateFormat.format(new Date(value))
}

async function run(action: () => Promise<void>) {
  if (busy.value || !props.user) return
  busy.value = true
  error.value = ''
  feedback.value = ''
  try {
    // 另一标签页可能切换过账号，不能混入其他人的分页数据或移除其错题。
    const user = await currentUser()
    if (disposed) return
    if (user?.id !== props.user.id) return emit('identityChanged')
    await action()
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) return emit('identityChanged')
    error.value = e instanceof ApiError ? e.message : '连接中断，请稍后重试。'
  } finally {
    busy.value = false
  }
}

async function appendPage() {
  const page = await reviewPage(props.section, cursor.value)
  items.value.push(...page.items)
  cursor.value = page.hasMore ? page.nextCursor : null
}

function openReport(sessionId: string, focusId?: string) {
  return run(async () => {
    const report = await loadReport(sessionId)
    listScroll = window.scrollY
    confirming.value = undefined
    questionId.value = focusId
    opened.value = report
  })
}

async function backToList() {
  opened.value = undefined
  await nextTick()
  window.scrollTo(0, listScroll)
}

function remove(item: Mistake) {
  return run(async () => {
    await removeMistake(item.questionId)
    items.value = items.value.filter(row => !('questionId' in row) || row.questionId !== item.questionId)
    confirming.value = undefined
    feedback.value = '已从错题本移除「' + item.title + '」。'
    if (!items.value.length && cursor.value) await appendPage()
  })
}

onMounted(() => run(appendPage))
onBeforeUnmount(() => { disposed = true })
</script>

<template>
  <template v-if="opened">
    <div class="return">
      <button class="link" @click="backToList">返回{{ title }}</button>
    </div>
    <RoundReport :report="opened" :question-id="questionId" />
  </template>
  <section v-else class="review">
    <div class="heading">
      <h1>{{ title }}</h1>
      <button class="link" @click="emit('back')">
        {{ active ? '继续练习' : hasReport ? '返回本轮报告' : '返回新建练习' }}
      </button>
    </div>
    <div v-if="!user" class="empty">
      <Icon :name="history ? 'history' : 'book'" />
      <h2>登录后查看{{ title }}</h2>
      <p>{{ history ? '查看账号下已完成的练习与评分报告。' : '集中复习账号下的低分题目。' }}</p>
      <button class="primary" @click="emit('login')">登录或注册 <Icon name="arrow" /></button>
    </div>
    <template v-else>
      <p class="hint">{{ history ? '按结算时间从近到远排列。' : '初答低于 60%、存在概念错误或接受过方向提示时，自动收录。最近和最高得分按最终成绩显示。' }}</p>
      <p v-if="feedback" role="status" class="notice">{{ feedback }}</p>
      <p v-if="error" role="alert" class="notice">{{ error }}</p>
      <ul>
        <li v-for="item in items" :key="'sessionId' in item ? item.sessionId : item.questionId">
          <template v-if="'sessionId' in item">
            <div class="info">
              <h2>{{ item.category || '综合练习' }} · {{ item.questionCount }} 题</h2>
              <time :datetime="item.settledAt">{{ date(item.settledAt) }}</time>
            </div>
            <div class="score">
              <strong v-if="item.scoreStatus !== 'DEGRADED' && item.totalScore !== null">
                {{ item.totalScore }} / {{ item.scoredMaxScore }} 分
              </strong>
              <span class="tag">{{ scoreLabels[item.scoreStatus] }}</span>
            </div>
            <button class="action" :disabled="busy" @click="openReport(item.sessionId)">查看报告 <Icon name="arrow" /></button>
          </template>
          <template v-else>
            <div class="info">
              <div class="meta"><span class="tag">{{ item.category }}</span>
                <time :datetime="item.updatedAt">{{ date(item.updatedAt) }}</time>
              </div>
              <h2>{{ item.title }}</h2>
              <div class="meta">
                <span>最近得分 {{ item.latestScore ?? '—' }}{{ item.maxScore == null ? '' : ' / ' + item.maxScore }}</span>
                <span>最高得分 {{ item.bestScore ?? '—' }}{{ item.maxScore == null ? '' : ' / ' + item.maxScore }}</span>
              </div>
            </div>
            <div v-if="confirming === item.questionId" class="controls">
              <button class="link" :disabled="busy" @click="confirming = undefined">取消</button>
              <button class="action" :disabled="busy" @click="remove(item)">确认移除</button>
            </div>
            <div v-else class="controls">
              <button class="link" :disabled="busy" @click="confirming = item.questionId">移除</button>
              <button v-if="item.reportAvailable && item.latestSessionId" class="action" :disabled="busy"
                @click="openReport(item.latestSessionId, item.questionId)">查看报告 <Icon name="arrow" /></button>
            </div>
          </template>
        </li>
      </ul>
      <div v-if="busy && !items.length" class="empty" role="status">正在加载{{ title }}…</div>
      <button v-else-if="cursor || (!items.length && error)" class="more action" :disabled="busy"
        @click="run(appendPage)">{{ busy ? '加载中…' : items.length ? '加载更多' : '重新加载' }}</button>
      <div v-else-if="!items.length" class="empty">
        <Icon :name="history ? 'history' : 'book'" />
        <h2>{{ history ? '还没有已完成的练习' : '错题本暂无题目' }}</h2>
        <button v-if="!active && !hasReport" class="primary" @click="emit('back')">去练习</button>
      </div>
    </template>
  </section>
</template>

<style scoped>
.heading, li, .score, .meta, .controls { display: flex; align-items: center; gap: 16px }
.heading { justify-content: space-between }
.heading h1 { font-size: 30px }
.hint { margin: 8px 0 26px; font-size: 14px }
ul { margin: 0; padding: 0; list-style: none }
li { border-top: 1px solid var(--line); padding: 24px 0; gap: 24px }
li:last-child { border-bottom: 1px solid var(--line) }
.info { flex: 1; min-width: 0 }
h2 { font-size: 17px; margin: 4px 0 }
time, .meta, button, .score { font-size: 14px }
.score { gap: 10px; flex-wrap: wrap }
.controls, .meta { gap: 14px }
.meta { flex-wrap: wrap; row-gap: 4px }
.action { border-color: var(--line); padding: 8px 14px; white-space: nowrap }
.action:hover { border-color: black }
.action svg { width: 16px }
.more { display: flex; margin: 24px auto }
.empty { text-align: center; padding: 10vh 0 }
.empty > svg { width: 36px; height: 36px; margin-bottom: 10px }
.empty p { font-size: 14px }
.empty .primary { margin-top: 22px }
.return { position: sticky; top: 0; background: white; padding: 14px 0; margin-bottom: 16px; z-index: 1 }
@media (max-width: 680px), (min-width: 761px) and (max-width: 950px) {
  li { flex-wrap: wrap; padding: 18px 0; gap: 14px; justify-content: space-between }
  .info { flex-basis: 100% }
  .controls { margin-left: auto }
  .heading h1 { font-size: 24px }
  .score { gap: 6px }
  .action { padding: 8px 12px }
}
</style>
