# SSE 事件协议

服务端通过 `text/event-stream` 推送事件。每个事件的 `id` 为 `<interactionId>:<seq>`，其中 `seq` 是该次交互内递增的序号。`data` 是 JSON，公共字段为 `type`、`sessionId`、`sessionQuestionId`、`interactionId` 和 `mock`。

客户端使用 `fetch` 读取响应流并解析 SSE 行。收到 `done` 或 `error` 后关闭读取流。连接断开时，先调用 `GET /sessions/{id}` 获取当前会话状态；只有会话仍为 `PROCESSING` 时才重连。

## 事件示例

### status

```text
id: 7b8f:1
event: status
data: {"type":"status","sessionId":"session-1","sessionQuestionId":"question-1","interactionId":"7b8f","mock":false,"status":"PROCESSING"}
```

### token

```text
id: 7b8f:2
event: token
data: {"type":"token","sessionId":"session-1","sessionQuestionId":"question-1","interactionId":"7b8f","mock":true,"text":"正在评分"}
```

### followup

```text
id: 7b8f:3
event: followup
data: {"type":"followup","sessionId":"session-1","sessionQuestionId":"question-1","interactionId":"7b8f","mock":false,"followupId":"followup-1","sequenceNo":1,"prompt":"请补充说明复杂度。","maxFollowUps":2,"targetCriteria":["complexity"]}
```

### score

```text
id: 7b8f:4
event: score
data: {"type":"score","sessionId":"session-1","sessionQuestionId":"question-1","interactionId":"7b8f","mock":false,"scoreStatus":"COMPLETED","totalScore":7.5,"maxScore":10,"criteria":[{"code":"correctness","score":4,"evidence":"解释了关键步骤","missing":false}],"referenceAnswer":"参考答案","oralSummary":"表达清晰"}
```

### degraded

```text
id: 7b8f:5
event: degraded
data: {"type":"degraded","sessionId":"session-1","sessionQuestionId":"question-1","interactionId":"7b8f","mock":false,"code":"AI_UNAVAILABLE","message":"评分服务暂不可用","referenceAnswer":"参考答案","oralSummary":"回答有条理"}
```

### error

```text
id: 7b8f:6
event: error
data: {"type":"error","sessionId":"session-1","sessionQuestionId":"question-1","interactionId":"7b8f","mock":false,"code":"AI_ERROR","message":"评分失败","retryable":true}
```

### done

```text
id: 7b8f:7
event: done
data: {"type":"done","sessionId":"session-1","sessionQuestionId":"question-1","interactionId":"7b8f","mock":false,"status":"COMPLETED"}
```
