import assert from 'node:assert/strict'
import test from 'node:test'
import { ApiError, post, sendAnswer } from '../src/practice.ts'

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
  const criteria = [{ code: 'flow', weight: 3, score: 4, supplementedAt: 1 }]
  const score = { type: 'score', criteria, totalScore: 2.4, maxScore: 3, referenceAnswer: '参考', oralSummary: '口述' }
  t.mock.method(globalThis, 'fetch', async () => stream(score, { type: 'error' }, score))
  const updates = []
  await submit(event => updates.push(event))
  assert.equal(updates.length, 1)
  assert.deepEqual(updates[0].result, {
    mock: true, scoreStatus: 'SCORED', score: criteria, totalScore: 2.4, maxScore: 3,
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
