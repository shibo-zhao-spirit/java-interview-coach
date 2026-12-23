export interface Config {
  activeSessionId: string | null
  remainingSessionsToday: number
  mockEnabled: boolean
  aiAvailable: boolean
  aiBreakerOpen: boolean
  aiBreakerReason: string | null
  guestQuestionsPerSession: number
  guestSessionsPerDay: number
  userQuestionsPerSession: number
  userSessionsPerDay: number
}

export function quotaNotice({ user, config }: Workspace) {
  if (config.remainingSessionsToday > 0) return ''
  if (user) return '今日练习次数已用完，明天再来练习。'
  return `今日游客次数已用完。登录后体验更多问题，每天 ${config.userSessionsPerDay} 轮，每轮 ${config.userQuestionsPerSession} 题。`
}

export interface User {
  id: string
  email: string
}

export interface Category {
  category: string
  questionCount: number
  privateQuestionCount: number
}

export interface Workspace {
  user: User | null
  config: Config
  categories: Category[] | null
}

interface Original {
  questionId: string
  prompt: string
  category: string
  title: string
}

export interface Result {
  outcome?: string
  mock: boolean
  scoreStatus: 'SCORED' | 'DEGRADED'
  totalScore: number | null
  maxScore: number | null
  degradedCode: string | null
  referenceAnswer: string
  oralSummary: string
  score: null | {
    code: string
    description: string
    weight: number
    score: number | null
    evidence: string
    initialScore?: number | null
    conceptError?: boolean
    initialMissing?: boolean
    evidenceAt?: number | null
    sources?: { turn: number, quote: string }[] | null
    deepEvidence?: string | null
    missing: boolean
    supplementedAt: number | null
  }[]
}

export interface Session {
  id: string
  status: 'IN_PROGRESS' | 'SETTLED' | 'ABANDONED'
  currentIndex: number
  questionCount: number
  category: string | null
  supplementedQuestionCount: number
  remainingSessionsToday: number
  currentQuestion: null | {
    id: string
    supplemented: boolean
    originalQuestion: Original
    status: 'ANSWERING' | 'FOLLOW_UP' | 'PROCESSING' | 'SCORED' | 'DEGRADED'
    interactionStatus: string
    activeInteractionId: string | null
    answers: { id: string, sequenceNo: number, answerText: string }[]
    followups: { id: string, sequenceNo: number, prompt: string }[]
    result: Result | null
  }
}

export interface Report {
  sessionId: string
  scoreStatus: 'SCORED' | 'DEGRADED' | 'PARTIAL'
  totalScore: number | null
  maxScore: number
  scoredMaxScore: number
  questions: { id: string, originalQuestion: Original, followUpCount: number, result: Result }[]
}

export const scoreLabels = { SCORED: '完整评分', PARTIAL: '部分评分', DEGRADED: '未评分' }
export type ReviewSection = 'history' | 'mistakes'

export interface HistoryItem {
  sessionId: string
  category: string | null
  questionCount: number
  scoreStatus: Report['scoreStatus']
  totalScore: number | null
  scoredMaxScore: number
  settledAt: string
}

export interface Mistake {
  questionId: string
  title: string
  category: string
  latestScore: number | null
  bestScore: number | null
  maxScore: number | null
  latestSessionId: string | null
  reportAvailable: boolean
  updatedAt: string
}

export function reviewPage(section: ReviewSection, cursor: string | null) {
  const query = cursor ? '?cursor=' + encodeURIComponent(cursor) : ''
  return api<{ items: (HistoryItem | Mistake)[], nextCursor: string | null, hasMore: boolean }>(section + query)
}

export function loadReport(sessionId: string) {
  return api<Report>('sessions/' + encodeURIComponent(sessionId) + '/report')
}

export function removeMistake(questionId: string) {
  return api<void>('mistakes/' + encodeURIComponent(questionId), { method: 'DELETE' })
}

export class ApiError extends Error {
  status: number
  code: string
  activeSessionId?: string
  retryAfter = 0

  constructor(status: number, data: { message: string, code: string, activeSessionId?: string }) {
    super(data.message || '请求失败，请重新加载。')
    this.status = status
    this.code = data.code
    this.activeSessionId = data.activeSessionId
  }
}

async function responseError(response: Response) {
  const data = await response.json().catch(() => ({ code: '', message: '' }))
  const error = new ApiError(response.status, data)
  if (response.status === 429 && error.code !== 'DAILY_LIMIT_REACHED' && error.code !== 'REGISTER_RATE_LIMITED') {
    const seconds = Number(response.headers.get('Retry-After'))
    if (Number.isFinite(seconds) && seconds > 0) error.retryAfter = Math.ceil(seconds)
  }
  return error
}

export async function api<T>(path: string, options?: RequestInit): Promise<T> {
  const response = await fetch('/api/v1/' + path, { signal: AbortSignal.timeout(12000), ...options })
  if (response.status === 204) return undefined as T
  if (!response.ok) throw await responseError(response)
  return response.json()
}

export function post<T>(path: string, body?: unknown, key?: string) {
  const headers = new Headers()
  if (body !== undefined) headers.set('Content-Type', 'application/json')
  if (key) headers.set('Idempotency-Key', key)
  return api<T>(path, { method: 'POST', headers, body: JSON.stringify(body) })
}

export async function currentUser() {
  try {
    return await api<User>('me')
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) return null
    throw e
  }
}

export async function loadWorkspace(): Promise<Workspace> {
  const [user, config, categories] = await Promise.all([
    currentUser(), api<Config>('config'),
    // 分类暂时不可用时，仍允许恢复进行中的轮次。
    api<Category[]>('categories').catch(() => null)
  ])
  return { user, config, categories }
}

export type Question = NonNullable<Session['currentQuestion']>
export type AnswerUpdate =
  | { type: 'status', interactionStatus: string }
  | { type: 'token', text: string }
  | { type: 'followup', followupId: string, prompt: string, sequenceNo: number }
  | { type: 'result', result: Result }

type AnswerEvent = { sessionId: string, sessionQuestionId: string, mock: boolean } & (
  | Exclude<AnswerUpdate, { type: 'result' }>
  | { type: 'score', outcome?: string, totalScore: number, maxScore: number, criteria: NonNullable<Result['score']>,
      referenceAnswer: string, oralSummary: string }
  | { type: 'degraded', code: string, referenceAnswer: string, oralSummary: string }
  | { type: 'done' | 'error' }
)

// 流中只展示服务端已经给出的字段，结束后由轮次快照确认可执行的下一步。
export async function sendAnswer(session: Session, text: string, update: (value: AnswerUpdate) => void) {
  const q = session.currentQuestion!
  const followupId = q.activeInteractionId
  const response = await fetch('/api/v1/sessions/' + session.id + '/questions/' + q.id + '/answers', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': q.id + '-' + (followupId || 'initial')
    },
    body: JSON.stringify({ answerText: text, followupId }),
    signal: AbortSignal.timeout(25000)
  })
  if (!response.ok) throw await responseError(response)
  if (!response.body) return
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader()
  let buffer = ''
  try {
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      const lines = (buffer + value).split('\n')
      buffer = lines.pop()!
      for (const line of lines) {
        if (!line.startsWith('data:')) continue
        const event: AnswerEvent = JSON.parse(line.slice(5))
        if (event.sessionId !== session.id || event.sessionQuestionId !== q.id) continue
        switch (event.type) {
          case 'done':
          case 'error':
            return
          case 'status':
          case 'token':
          case 'followup':
            update(event)
            break
          case 'score':
          case 'degraded':
            update({ type: 'result', result: {
              mock: event.mock,
              referenceAnswer: event.referenceAnswer,
              oralSummary: event.oralSummary,
              ...(event.type === 'score'
                ? { scoreStatus: 'SCORED', totalScore: event.totalScore, maxScore: event.maxScore,
                    score: event.criteria, degradedCode: null, ...(event.outcome && { outcome: event.outcome }) }
                : { scoreStatus: 'DEGRADED', totalScore: null, maxScore: null,
                    score: null, degradedCode: event.code })
            } })
        }
      }
    }
  } finally {
    await reader.cancel()
  }
}
