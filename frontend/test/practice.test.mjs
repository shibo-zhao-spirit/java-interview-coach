import assert from 'node:assert/strict'
import test from 'node:test'
import { ApiError, loadReport, post, quotaNotice, removeMistake, reviewPage, sendAnswer } from '../src/practice.ts'

const session = { id: 's', currentQuestion: { id: 'q', activeInteractionId: null } }
const submit = (update, view = session) => sendAnswer(view, '不知道', update)

function stream(...events) {
  const text = events.map(event => {
    const data = { sessionId: 's', sessionQuestionId: 'q', mock: true, ...event }
    return 'event: ' + event.type + '\r\ndata: ' + JSON.stringify(data) + '\r\n\r\n'
  }).join('')
  const bytes = new TextEncoder().encode(text)
  return new Response(new ReadableStream({
    start(controller) {
      // 覆盖中文字符与事件行在网络分块处被截断的情况。
      for (let i = 0; i < bytes.length; i += 7) controller.enqueue(bytes.slice(i, i + 7))
      controller.close()
    }
  }))
}

test('进度与追问按顺序显示，忽略其他轮次、其他题和 done 之后的事件', async t => {
  const expected = [
    { type: 'status', interactionStatus: 'ASSESSING' },
    { type: 'token', text: '正在核对回答…' },
    { type: 'followup', sequenceNo: 1, prompt: '为什么？', followupId: 'f1' }
  ]
  t.mock.method(globalThis, 'fetch', async () => stream(
    { ...expected[0], sessionId: 'other' }, { ...expected[0], sessionQuestionId: 'other' },
    ...expected, { type: 'done' }, expected[0]
  ))
  const updates = []
  await submit(event => updates.push(event))
  assert.deepEqual(updates.map(e => e.type), ['status', 'token', 'followup'])
  assert.equal(updates[1].text, expected[1].text)
  assert.equal(updates[2].prompt, expected[2].prompt)
})

test('同一交互使用相同幂等键，两次相同追答按追问 ID 区分', async t => {
  const calls = []
  t.mock.method(globalThis, 'fetch', async (_, options) => {
    calls.push([options.headers['Idempotency-Key'], JSON.parse(options.body).followupId])
    return stream({ type: 'done', status: 'PROCESSING' })
  })
  for (const activeInteractionId of [null, null, 'f1', 'f2']) {
    await submit(assert.fail, { ...session, currentQuestion: { id: 'q', activeInteractionId } })
  }
  assert.deepEqual(calls, [['q-initial', null], ['q-initial', null], ['q-f1', 'f1'], ['q-f2', 'f2']])
})

test('评分直接展示后端总分与要点，忽略错误终态后的内容', async t => {
  const criteria = [{ code: 'flow', weight: 3, score: 4, supplementedAt: 1, evidenceAt: 1, evidence: '原话',
    sources: [{ turn: 0, quote: '初答部分' }, { turn: 1, quote: '原话' }] }]
  const score = { type: 'score', outcome: 'CORRECTION', criteria, totalScore: 2.4, maxScore: 3, referenceAnswer: '参考', oralSummary: '口述' }
  t.mock.method(globalThis, 'fetch', async () => stream(score, { type: 'error' }, score))
  const updates = []
  await submit(event => updates.push(event))
  assert.equal(updates.length, 1)
  assert.deepEqual(updates[0].result, {
    mock: true, scoreStatus: 'SCORED', outcome: 'CORRECTION', score: criteria, totalScore: 2.4, maxScore: 3,
    degradedCode: null, referenceAnswer: '参考', oralSummary: '口述'
  })
})

test('预算降级保留参考答案和口述示例，不能补零分', async t => {
  t.mock.method(globalThis, 'fetch', async () => stream({
    type: 'degraded', code: 'AI_BUDGET_EXCEEDED', referenceAnswer: '参考', oralSummary: '口述'
  }))
  let result
  await submit(event => { result = event.result })
  assert.equal(result.scoreStatus, 'DEGRADED')
  assert.equal(result.totalScore, null)
  assert.equal(result.score, null)
  assert.equal(result.degradedCode, 'AI_BUDGET_EXCEEDED')
  assert.equal(result.referenceAnswer, '参考')
  assert.equal(result.oralSummary, '口述')
})

test('答题、登录、建轮读取 Retry-After，日额度耗尽单独处理', async t => {
  let code = 'BURST_RATE_LIMITED'
  t.mock.method(globalThis, 'fetch', async () => Response.json({ code, message: '已限流' },
    { status: 429, headers: { 'Retry-After': '13' } }))
  for (const request of [() => submit(assert.fail), () => post('auth/login'), () => post('sessions')]) {
    await assert.rejects(request(), error => error instanceof ApiError && error.status === 429 && error.retryAfter === 13)
  }
  code = 'DAILY_LIMIT_REACHED'
  await assert.rejects(post('sessions'), { code, retryAfter: 0 })
})

test('历史记录和错题本按服务端游标请求下一页并保留末页标志', async t => {
  const paths = []
  t.mock.method(globalThis, 'fetch', async path => {
    paths.push(path)
    const hasMore = !path.includes('?')
    return Response.json({ items: [], hasMore, nextCursor: hasMore ? 'abc_123-xyz' : null })
  })
  for (const section of ['history', 'mistakes']) {
    const first = await reviewPage(section, null)
    const last = await reviewPage(section, first.nextCursor)
    assert.equal(last.hasMore, false)
    assert.equal(last.nextCursor, null)
  }
  assert.deepEqual(paths, [
    '/api/v1/history', '/api/v1/history?cursor=abc_123-xyz',
    '/api/v1/mistakes', '/api/v1/mistakes?cursor=abc_123-xyz'
  ])
})

test('读取原轮次报告，移除使用题目 ID 并接受 204 空响应', async t => {
  const calls = []
  const report = { sessionId: 's1', scoreStatus: 'PARTIAL', totalScore: 0, scoredMaxScore: 5, maxScore: 10 }
  t.mock.method(globalThis, 'fetch', async (path, init) => {
    calls.push([init.method ?? 'GET', path])
    return init.method === 'DELETE' ? new Response(null, { status: 204 }) : Response.json(report)
  })
  assert.deepEqual(await loadReport('s1'), report)
  await removeMistake('q1')
  assert.deepEqual(calls, [['GET', '/api/v1/sessions/s1/report'], ['DELETE', '/api/v1/mistakes/q1']])
})

test('错题移除失败时保留鉴权错误，不当作移除成功', async t => {
  t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 'UNAUTHENTICATED', message: '需要登录' }, { status: 401 }))
  await assert.rejects(removeMistake('q1'), { status: 401, code: 'UNAUTHENTICATED' })
})

test('额度用完只向游客引导登录，轮数与题数读取后端配置', () => {
  const config = { remainingSessionsToday: 0, userSessionsPerDay: 5, userQuestionsPerSession: 5 }
  assert.equal(quotaNotice({ config, user: null }), '今日游客次数已用完。登录后体验更多问题，每天 5 轮，每轮 5 题。')
  assert.equal(quotaNotice({ config, user: {} }), '今日练习次数已用完，明天再来练习。')
  assert.match(quotaNotice({ config: { ...config, userSessionsPerDay: 6, userQuestionsPerSession: 7 } }), /每天 6 轮，每轮 7 题/)
  assert.equal(quotaNotice({ config: { ...config, remainingSessionsToday: 1 } }), '')
})
