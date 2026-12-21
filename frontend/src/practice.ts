export interface Config {
  activeSessionId: string | null
  remainingSessionsToday: number
  mockEnabled: boolean
  guestQuestionsPerSession: number
  guestSessionsPerDay: number
  userQuestionsPerSession: number
  userSessionsPerDay: number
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
  prompt: string
  category: string
  title: string
}

export interface Result {
  mock: boolean
  scoreStatus: 'SCORED' | 'DEGRADED'
  totalScore: number | null
  maxScore: number
  degradedCode: string | null
  referenceAnswer: string
  oralSummary: string
  score: null | {
    code: string
    description: string
    weight: number
    score: number
    evidence: string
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
  scoreStatus: 'SCORED' | 'DEGRADED' | 'PARTIAL'
  totalScore: number | null
  maxScore: number
  scoredMaxScore: number
  questions: { id: string, originalQuestion: Original, result: Result }[]
}

export class ApiError extends Error {
  status: number
  code: string
  activeSessionId?: string

  constructor(status: number, data: { message: string, code: string, activeSessionId?: string }) {
    super(data.message || '请求失败，请重新加载。')
    this.status = status
    this.code = data.code
    this.activeSessionId = data.activeSessionId
  }
}

export async function api<T>(path: string, options?: RequestInit): Promise<T> {
  const response = await fetch('/api/v1/' + path, { signal: AbortSignal.timeout(12000), ...options })
  if (response.status === 204) return undefined as T
  const data = await response.json()
  if (!response.ok) throw new ApiError(response.status, data)
  return data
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

// SSE 只更新处理阶段。收到终态或断开时都从服务端恢复完整时间线。
export async function sendAnswer(session: Session, text: string, onPhase: (phase: string) => void) {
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
  if (!response.ok) throw new Error((await response.json()).message || '提交失败，请重试。')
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
        const event = JSON.parse(line.slice(5))
        if (event.type === 'status') onPhase(event.interactionStatus)
        if (event.type === 'done' || event.type === 'error') return
      }
    }
  } finally {
    await reader.cancel()
  }
}
