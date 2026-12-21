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