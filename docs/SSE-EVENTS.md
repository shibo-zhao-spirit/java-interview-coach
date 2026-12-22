# 答题事件、断线恢复与本轮报告

所有路径带 `/api/v1` 前缀。登录用户使用会话 Cookie，游客使用 `guest_token`。无权查看其他人的轮次或报告时返回 404。

## 提交与重放

`POST /sessions/{id}/questions/{questionId}/answers` 返回 `text/event-stream`。推荐用当前题的 `currentQuestion.id`。请求带 `Content-Type: application/json` 和 `Idempotency-Key`。初答只需 `answerText`（去除首尾空白后 1 至 2000 字符）。追答从等待中的 `activeInteractionId` 取得 `followupId`。

```json
{"answerText":"冲突时可以用链表保存同一个桶里的多个节点。","followupId":"94b05665-1ab4-4607-8b29-c053be886551"}
```

同一题内同键永远回放原交互。换键重发同一追问的同一答案也会回放。旧客户端未提供追问 ID 时，若同题中已有相同正文，按最近一次匹配的提交回放。因此两次追问都回答“不知道”时要带各自的 ID。过期 ID 携带新回答返回 409。

初答的交互 ID 是回答 ID，追答的交互 ID 是所答的追问 ID。重试历史交互时仍可得到当时的追问。若原请求仍在处理，返回 `status` 和 `done(PROCESSING)`，客户端读取恢复接口等待结果。重放不会再次调用模型、短窗计数或计费。新提交若超过应用短窗，开始 SSE 前返回 JSON HTTP 429（`BURST_RATE_LIMITED`）及 `Retry-After` 秒数；这与上游不可用时收到的 `degraded → done` 不同。

## 事件与状态

每个事件的 `id` 为 `<interactionId>:<seq>`。序号只在本次响应内递增。以下 ID 已缩写。

```text
id: a1:1
event: status
data: {"type":"status","sessionId":"s","sessionQuestionId":"q","interactionId":"a1","mock":true,"status":"PROCESSING","interactionStatus":"ASSESSING"}

id: a1:2
event: token
data: {"type":"token","sessionId":"s","sessionQuestionId":"q","interactionId":"a1","mock":true,"text":"正在核对回答…"}

id: a1:3
event: status
data: {"type":"status","sessionId":"s","sessionQuestionId":"q","interactionId":"a1","mock":true,"status":"PROCESSING","interactionStatus":"GENERATING_FOLLOW_UP"}

id: a1:4
event: followup
data: {"type":"followup","sessionId":"s","sessionQuestionId":"q","interactionId":"a1","mock":true,"followupId":"f1","sequenceNo":1,"prompt":"冲突时如何存放多个节点？","maxFollowUps":2,"targetCriteria":["collision"]}

id: a1:5
event: done
data: {"type":"done","sessionId":"s","sessionQuestionId":"q","interactionId":"a1","mock":true,"status":"FOLLOW_UP"}
```

| currentQuestion.status | interactionStatus | 页面行为 |
|---|---|---|
| ANSWERING | ANSWERING | 输入初答 |
| PROCESSING | ASSESSING | 核对要点，禁用提交 |
| PROCESSING | GENERATING_FOLLOW_UP | 正在生成补漏、纠正、提示或深挖追问 |
| FOLLOW_UP | FOLLOW_UP | 显示原题、全部回答、历次追问，可补充 |
| PROCESSING | SCORING | 正在评分，禁用提交 |
| SCORED | SCORED | 展示得分、漏点和参考答案 |
| DEGRADED | DEGRADED | 展示未评分提示和参考答案 |

游客每天 1 轮，每轮 3 题。只有第一题允许追问一次，事件中的 `maxFollowUps` 为 1，第二、三题直接评分。登录用户每天 5 轮，每轮 5 题，每题至多追问两次。首次建轮消耗额度，新建额度为 0 时仍能恢复和完成当前轮次。新建超额返回 HTTP 429 和 `DAILY_LIMIT_REACHED`。

在允许追问的题目中，补漏只问仍缺失且没有问过的评分点。基础题至多引导纠正或提示一次。初答无缺口且达到 80% 的机制题深挖一次。第二次追答直接进入 `SCORING`。每次回答只提交一次合并评估，模型返回的总分、自由文本和未验证的逐项分数不转发到客户端。可选的 `token` 只用于展示进度。成功评分后发送 `score`，再发送 `done(SCORED)`。

```text
id: f1:3
event: score
data: {"type":"score","sessionId":"s","sessionQuestionId":"q","interactionId":"f1","mock":false,"scoreStatus":"SCORED","totalScore":4.6,"maxScore":5,"outcome":"GAP","criteria":[{"code":"bucket","description":"桶定位","weight":3,"score":5,"evidence":"哈希定位","evidenceAt":0,"missing":false,"supplemented":false,"supplementedAt":null},{"code":"collision","description":"冲突处理","weight":2,"score":4,"evidence":"用链表","evidenceAt":1,"missing":false,"supplemented":true,"supplementedAt":1}],"referenceAnswer":"参考答案","oralSummary":"口述示例"}
```

要点必须按 code 完整匹配，比例分必须为 0 至 5 的整数。无依据记 0。mock 可给 1 至 4 的部分分，仍有缺口时记 `missing=true`，例如只说明 HashMap 非线程安全而没有给出替代方案得 3/5。证据必须能在回答中找到。补齐的要点按相同权重计分，`supplementedAt` 记录首次补齐的追问序号 1 或 2。`sources` 按顺序保留支撑要点的原文段落，每项含 `turn` 和 `quote`，每段至多 200 字符。`turn` 为 0 表示初答，1 或 2 表示相应追答。已有完整覆盖时保留初答证据，部分覆盖后补齐时保留两次来源。旧报告缺少 `sources` 时读取 `evidence` 和 `evidenceAt`。深挖点同时保留初答依据和单独的 deepEvidence。只有题目已结算时才返回这些信息。

score 事件和恢复、报告中的 result 都含 outcome。GAP 表示补漏，DEEP 表示深挖，BASIC_COMPLETE 表示基础题无需追问，CORRECTION 表示引导纠正。HINT_ANSWERED 和 HINT_MISSED 分别表示提示后答出和仍未答出，按权重算分后封顶 60%，登录用户均记入错题本。旧报告和无特殊路径的题可为空字符串。

无法有效评分时发送 `degraded`，再发送 `done(DEGRADED)`。原因包括 `AI_UNAVAILABLE`、`AI_BUDGET_EXCEEDED`、`AI_TIMEOUT` 、`AI_RESTARTED` 和 `PROCESSING_ERROR`。

```text
id: f1:2
event: degraded
data: {"type":"degraded","sessionId":"s","sessionQuestionId":"q","interactionId":"f1","mock":false,"code":"AI_BUDGET_EXCEEDED","message":"本题未评分，请查看参考答案","referenceAnswer":"参考答案","oralSummary":"口述示例"}
```

## 恢复与结算

- 启动时从 `GET /config` 取得 `activeSessionId`。SSE 结束、断线或收到错误后调用 `GET /sessions/{id}`。仅当当前题为 `PROCESSING` 时继续轮询，不重新提交回答。超时任务会将滞留的处理降级为 `AI_TIMEOUT`；单实例重启时，上一进程仍为 `PROCESSING` 的题目直接降级为 `AI_RESTARTED`，不重发模型调用。预算遗留预留按上限只结算一次。仍连着的旧流收到迟到结果时只返回同一答题版本的降级和结束事件，不发送评分或追问。
- `currentQuestion.originalQuestion` 始终提供原题。按 `sequenceNo` 排列 `answers` 和 `followups`，0 为初答，1、2 为对应的追问及追答。结算后 `result.score` 与事件 `criteria` 使用相同的要点结构，未评分时 `score`、`totalScore` 均为 null。
- 题目结算后调用 `POST /sessions/{id}/questions/{questionId}/next`。最后一题调用后轮次为 `SETTLED`，随后用 `GET /sessions/{id}/report` 获取报告，提前访问返回 409。
- 报告含 `scoreStatus`、`totalScore`、`maxScore`、`scoredMaxScore` 和 `questions[]`。每题含 `originalQuestion`、`followUpCount` 和 `result`。部分未评分时状态为 `PARTIAL`，展示已评分题得分之和与 `scoredMaxScore`。全部未评分时状态为 `DEGRADED`，总分为 null。
