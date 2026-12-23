# 面试陪练计划 v2 修订决议

依据：Codex 计划（PLAN-codex.md）+ Antigravity 审查（REVIEW-antigravity.md，2026-12-18）+ Muse 预审 5 条。
本文件与 PLAN-codex.md 冲突时，以本文件为准。模块 1 开工提示词必须带上本文件。

## 必须改（全部采纳）

1. **游客身份**：`POST /sessions` 为游客种随机 `guest_token` HttpOnly Cookie，轮次与报告只校验 guest_token 归属；IP 哈希只用于每日限额计数，不参与鉴权（防同宿舍共享 IP 串看、防换网络 404）。
2. **恢复入口**：`GET /config` 返回 `activeSessionId`；`POST /sessions` 冲突返回 409 + activeSessionId。`GET /sessions/{id}` 必须返回 activeInteractionId、当前题追问记录、已提交回答、当前题评分/降级结果。
3. **状态拆层**：会话状态 `IN_PROGRESS / SETTLED / ABANDONED` 与单题状态 `ANSWERING / FOLLOW_UP / PROCESSING / SCORED / DEGRADED` 分开。SCORED/DEGRADED 态拒绝新 answers；`next` 接口按 current_index + questionId 条件更新，重复调用返回当前题序，不跳题。
4. **放弃本轮**：新增 `POST /sessions/{id}/abandon`，置 ABANDONED，不退额度，可立即开新轮。
5. **评分竞态**：session_questions 加 `processing_started_at`，结果写入用 `(id, status='PROCESSING', answer_version)` 乐观锁，只有影响行数=1 的线程写分数并推终态 SSE；超时扫描降级同理。
6. **部署约束前置**：Nginx 对 SSE 路径 `proxy_buffering off` + 长超时；Spring Boot 配可信代理头，部署验收必须验证真实客户端 IP（不是 Docker 网关 IP）。
7. **防刷与注入**：注册限单 IP 每日 5 个；answerText ≤ 2000 字；模型提示词用分隔符包裹候选人回答并声明忽略其中指令。
8. **时区**：每日额度按 `Asia/Shanghai` 自然日重置。
9. **题库格式**：questions.json 每题增加 `oralSummary`（参考口述版）字段，必填校验。
10. **错题与选题定稿**：单题得分低于满分 60% 自动入错题本；选题在分类池内随机，近 7 天答过的题降权，分类题量不足时从全部公开题补齐并在响应中标记。

## 建议改（采纳并定稿）

11. **SSE 契约**：模块 5 开工前补全每个事件的 JSON 示例与 id 格式；前端用 fetch 流式读取，收到 done/error 主动关闭，只在 PROCESSING 时重连。
12. **同源部署**：生产用 Nginx 同源（`/` 前端、`/api` 反代后端），Cookie 固定 HttpOnly + Secure + SameSite=Lax，写接口校验 Origin。
13. **精简表结构**：砍 `session_reports` 表，总分/满分/状态落 practice_sessions，逐题明细读 session_questions。`question_criteria` 保留拆表（评分是核心链路，拆表更易讲清与校验，不采纳改 JSONB）。
14. **游客转注册**：报告页与额度耗尽时引导注册；登录成功后前端刷新 /me、/config、/categories 并清游客态。
15. **新增模块 10 部署上线**：服务器、域名、HTTPS、Nginx（含第 6 条约束）、数据库备份、真实 IP 验证、隐私说明页。邮箱验证码与找回密码放 V1.1，公开注册前必须补。
16. **追问时可看原题（shibo 2026-12-18 补充，必须）**：答题页进入追问阶段后，页面必须有明确入口查看追问前的原题，不能只剩追问把原题顶掉。具体：原题固定在追问区上方或做成可展开的「查看原题」入口，同时能看到自己上一答和已发生的追问记录（时间线式）；刷新/断线恢复后原题入口仍在。接口侧 `GET /sessions/{id}` 返回当前题原题快照、全部已提交回答与追问记录（与第 2 条恢复字段合并实现）。模块 9 前端验收加一条：追问阶段一键看到原题与上一答。

## 不采纳 / 延后

- 多副本并发串行化：首版单机单实例，不做。
- AI 日预算具体数值：上线前按 DeepSeek 实际价格定，开发期用 mock。

## 结论

修订后计划可开工。模块顺序不变（1 骨架 → 2 题库导入 → 3 登录权限 → 4 轮次限额 → 5 AI/SSE 骨架 → 6 追问评分 → 7 降级预算 → 8 历史错题 → 9 前端联调 → 10 部署上线），每模块验收后停下汇报，你确认再继续。
