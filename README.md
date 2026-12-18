# Java 实习面试陪练

给找 Java 实习的学生用的面试陪练：每天答 5 道题，AI 追问并按评分要点打分，答完出报告指出漏了什么。

## 结构

- `backend/` Spring Boot 3 后端，端口 8080
- `frontend/` Vue 3 + Vite 前端，端口 5173（模块 1 仅占位页）
- `PLAN-codex.md` Codex 实施计划，`PLAN-v2-修订决议.md` 修订决议（冲突时以修订版为准）

## 启动

Docker Compose（需先把 `.env.example` 复制为 `.env` 并改密码）：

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

## 环境变量

见 `.env.example`。`APP_MOCK_ENABLED=true` 时 AI 走 mock；真实调用的 Key 只放环境变量 `DEEPSEEK_API_KEY`，不进仓库。

## 模块进度

| 模块 | 状态 |
|---|---|
| 1 项目骨架与启动 | 已完成：后端 mvn test 通过（1/1），前端 npm run build 通过（2026-12-18 本机验证） |
| 2 数据结构与题库导入 | 未开始 |
| 3 登录与访问权限 | 未开始 |
| 4 轮次与日限额 | 未开始 |
| 5 AI 适配与 Mock/SSE | 未开始 |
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

已知未验证：本机 Docker 不在 PATH，compose 启动未实测。
