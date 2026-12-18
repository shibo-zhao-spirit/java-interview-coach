# Java 实习面试陪练

给找 Java 实习的学生用的面试陪练：每天答 5 道题，AI 追问并按评分要点打分，答完出报告指出漏了什么。

## 结构

- `backend/` Spring Boot 3 后端，使用 MyBatis-Plus + XML Mapper（数据层），端口 8080
- `frontend/` Vue 3 + Vite 前端，端口 5173（模块 1 仅占位页）
- `PLAN-codex.md` Codex 实施计划，`PLAN-v2-修订决议.md` 修订决议（冲突时以修订版为准）

## 启动

Docker Compose（需先把 `.env.example` 复制为 `.env` 并设置强密码；两个密码变量须一致）：

```powershell
cd D:\Project\java-interview-coach
docker compose up --build
```

本地分别启动：

```powershell
cd D:\Project\java-interview-coach\backend
D:\develop\apache-maven-3.9.4\bin\mvn.cmd spring-boot:run
```

```powershell
cd D:\Project\java-interview-coach\frontend
npm install
npm run dev
```

本地后端需要 PostgreSQL，连接信息走环境变量 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`。
Compose 默认不发布后端 8080 端口。本地需要直连后端时，使用本地 override 文件：

```powershell
docker compose -f docker-compose.yml -f docker-compose.local.yml up --build
```

该文件仅将后端端口绑定到 `127.0.0.1:8080`。前端默认端口为 5173。

`.env` 中必须设置 `POSTGRES_PASSWORD` 和 `DB_PASSWORD`，Compose 不提供默认密码。

## 环境变量

见 `.env.example`。

- `APP_MOCK_ENABLED=true` 时 AI 使用本地 mock 评分，不需要 DeepSeek Key；mock 会通过 SSE 发送 status、token、score、done 事件，并在 score 数据中标记 `"mock":true`。
- `APP_MOCK_ENABLED=false` 时调用 DeepSeek。将 Key 设置在环境变量 `DEEPSEEK_API_KEY` 中；不要将 Key 写入仓库。DeepSeek 使用 `DEEPSEEK_BASE_URL` 配置 API 地址，默认值见 `.env.example`。
- 后端 SSE 回答接口为 `POST /api/v1/sessions/{id}/questions/{questionId}/answers`，请求需带 `Idempotency-Key` 和 `answerText`，流式事件协议见 `docs/SSE-EVENTS.md`。

## 模块进度

| 模块 | 状态 |
|---|---|
| 1 项目骨架与启动 | 已完成：后端 mvn test 通过（1/1），前端 npm run build 通过（2026-12-18 本机验证） |
| 2 数据结构与题库导入 | 已完成：Flyway 建表（11 表）、questions.json 幂等导入（10 道种子题）、题目快照组件；Docker 构建改用阿里云 Maven 镜像 |
| 3 登录与访问权限 | 已完成：注册、登录、Cookie 会话、登出、当前用户、题目可见性与写请求 Origin 校验；邮箱验证码/找回密码留待 V1.1，公开注册前必须补。 |
| 4 轮次与日限额 | 已完成：游客 3 题×2 轮/日、登录 5 题×3 轮/日可选分类，选题随机且近 7 天降权、分类不足补齐标记，题目快照冻结，建轮幂等与进行中冲突 409，轮次恢复/放弃（不退额度），分类列表；mvn test 33/33（H2） |
| 5 AI 适配与 Mock/SSE | 已完成：DeepSeek 与本地 mock AI 适配、回答幂等提交、SSE 流式评分和终态重放；AnswerControllerTest 已生成，尚未实测 |
| 6 追问与评分结算 | 未开始 |
| 7 降级、预算与限流 | 未开始 |
| 8 历史与错题本 | 未开始 |
| 9 前端联调 | 未开始 |
| 10 部署上线 | 未开始 |

## 验证

```powershell
cd D:\Project\java-interview-coach\backend
D:\develop\apache-maven-3.9.4\bin\mvn.cmd test
cd ..\frontend
npm install
npm run build
```

已知未验证：Docker compose 启动未实测（按计划延后）。实际端口以本 README 和 Compose 配置为准：后端 8080、前端 5173。题库文件默认 `backend/src/main/resources/questions.json`，启动时幂等导入，可用环境变量 `QUESTIONS_PATH` 覆盖路径。
