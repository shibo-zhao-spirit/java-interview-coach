# 历史记录与错题本接口

## 历史记录

登录后访问 `GET /api/v1/history?limit=10`。下一页传回上一页的 `nextCursor`，例如 `GET /api/v1/history?cursor=xxx&limit=10`。`limit` 默认 10，范围 1–50；空游标表示首页。游标不透明，不含身份凭据，不能更改接口的访问权限。

只返回登录用户自己已结算的轮次，按结算时间和轮次 UUID 降序排列。进行中、已放弃的轮次不显示。末页 `hasMore` 为 false，`nextCursor` 为 null。

```json
{
  "items": [
    {
      "sessionId": "a38bbf94-85b1-46a9-a38d-212501f815c8",
      "category": "Java基础",
      "questionCount": 5,
      "totalScore": 320,
      "maxScore": 500,
      "scoredMaxScore": 400,
      "scoreStatus": "PARTIAL",
      "settledAt": "2026-12-21T10:30:00Z"
    }
  ],
  "nextCursor": null,
  "hasMore": false
}
```

- 未指定练习分类时 `category` 为 null。
- `SCORED`：`totalScore` / `scoredMaxScore`（本轮满分）。
- `PARTIAL`：`totalScore` / `scoredMaxScore`（仅已评分题满分），标记「未完整评分」。
- `DEGRADED`：`totalScore` 为 null，`scoredMaxScore` 为 0，展示「本轮未评分，可查看参考答案」，不展示 0 分。

未登录返回 401 / UNAUTHENTICATED，非法游标或超出范围的页大小返回 400 / VALIDATION_ERROR。

## 历史报告

用返回的 `sessionId` 调用已有的 `GET /api/v1/sessions/{id}/report`。其他用户的轮次返回 404，未结算的本人轮次返回 409。报告来自题目及评分快照，题库更新不会改变历史题目、参考答案或评分。读取历史列表和报告不调用 AI，也不消耗练习额度。

## 错题本

`GET /api/v1/mistakes?cursor=&limit=10`：仅登录用户可用。只查本人的错题，展示公开题和自己的私有题。按 `updatedAt` 倒序、同刻按内部记录 ID 倒序；分页规则和历史列表一致。记录在翻页期间有新成绩或被删除时，刷新首页可看到最新顺序。

```json
{
  "items": [
    {
      "questionId": "a38bbf94-85b1-46a9-a38d-212501f815c8",
      "title": "HashMap 为什么线程不安全？",
      "category": "Java集合",
      "latestScore": 45,
      "bestScore": 55,
      "maxScore": 100,
      "latestSessionId": "7c55fbc2-b288-4ad4-aec1-a26b5fdf03e8",
      "reportAvailable": true,
      "addedAt": "2026-12-20T08:00:00Z",
      "updatedAt": "2026-12-21T10:30:00Z"
    }
  ],
  "nextCursor": null,
  "hasMore": false
}
```

- `maxScore` 取最近对应的单题评分快照，不读取现行评分权重；无可用单题快照时为 null。旧数据无本人的最近轮次引用时，`latestSessionId` 也为 null。
- 只有最近轮次属于本人且已结算时，`reportAvailable` 为 true。进行中、已放弃或无引用时不得提供报告入口。
- `DELETE /api/v1/mistakes/{questionId}`：只移除本人的记录。成功、重复移除、不存在或仅有别人记录均返回 204，无响应体，不改变题库、作答、评分或历史报告。后续有效评分低于 60% 才会重新入本。
- 未登录返回 401 / UNAUTHENTICATED，非法游标或超出范围的页大小返回 400 / VALIDATION_ERROR。
