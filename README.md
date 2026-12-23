# Java 实习面试陪练

给找 Java 实习的学生用的面试陪练。游客每天 1 轮，每轮 3 题，仅第一题可追问一次。登录用户每天 5 轮，每轮 5 题。基础题按需引导一次，机制题按缺口补问或高分深挖，整轮报告区分初答覆盖、追问补齐和缺失。

## 结构

- `backend/` Spring Boot 3 后端，使用 MyBatis-Plus + XML Mapper（数据层），端口 8080
- `frontend/` Vue 3 + Vite 前端，端口 5173，支持练习、刷新恢复和本轮报告
- `PLAN-codex.md` Codex 实施计划，`PLAN-v2-修订决议.md` 修订决议（冲突时以修订版为准）

## 启动

基础 Docker Compose 使用生产模式。先把 `.env.example` 复制为 `.env`，设置一致的数据库密码，并按[虚拟机 SMTP 配置](docs/SMTP.md)配置发信。未配齐 SMTP 时生产后端拒绝启动。

```powershell
cd D:\Project\java-interview-coach
docker compose up --build
```

本地分别启动：

```powershell
cd D:\Project\java-interview-coach\backend
$env:SPRING_PROFILES_ACTIVE = "local"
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

该文件将后端端口绑定到 `127.0.0.1:8080` 并启用 `local`。前端默认端口为 5173。本地五个 SMTP 变量均为空时，验证码只输出到后端日志。不要把本地模式开放到公网。

新用户注册和忘记密码都需邮箱验证码。已有账号可直接登录。验证码 10 分钟有效，输错 5 次作废，重发使同用途旧码失效。同邮箱两种用途合计每 60 秒 1 条、北京时间每天 10 条。重置密码会退出该账号所有会话。

`.env` 中必须设置 `POSTGRES_PASSWORD` 和 `DB_PASSWORD`，Compose 不提供默认密码。

## 环境变量

见 `.env.example`。

- 真实模型接入、虚拟机重启、五题脚本、预算熔断和恢复命令见 [DeepSeek 验收指南](docs/DEEPSEEK-ACCEPTANCE.md)。
- 仅从后端进程环境读取 `AI_API_KEY`。无密钥自动使用本地 mock，配置非空密钥后启用百炼兼容客户端。模型地址和名称使用 `AI_BASE_URL`、`AI_MODEL`。
- `AI_DAILY_BUDGET=1` 表示全应用每日人民币预算 1 元。按[百炼北京忙时原价](https://help.aliyun.com/zh/model-studio/deepseek-v4-1-flash)估算，每个输入 Token 2 微元、输出 Token 8 微元，按北京时间自然日记账。无效预算禁止真实外呼，mock 不使用金额账本。配置接口返回 `aiAvailable`、`aiBreakerOpen`、`aiBreakerReason`。
- 模型连续失败（默认 3 次，可设 `AI_BREAKER_FAILURE_THRESHOLD`）触发熔断；余额不足或凭证被拒会立即熔断。5 分钟后只允许一个半开探测；成功关闭，失败重新冷却。日预算耗尽不探测，上海零点启用新账本。单实例重启会把遗留预留一次性计入用量。
- 回答接口为 `POST /api/v1/sessions/{id}/questions/{questionId}/answers`，请求带 `Idempotency-Key` 和 `answerText`。追答还要带当前 `followupId`，这样可以在不同追问中提交相同文字。见 [回答、恢复和报告协议](docs/SSE-EVENTS.md)。

- 入口短窗按可信客户端 IP 和操作独立核算，默认 60 秒窗口：开始练习 12 次、新答案 20 次、登录 8 次。超限返回 HTTP 429 (`BURST_RATE_LIMITED`) 和 `Retry-After`；同键建轮/答题重放及读取恢复信息不消耗短窗，也不影响游客和登录用户的日轮次额度。窗口及上限见 `.env.example`。
- 直接运行后端默认不信任转发头。基础 Compose 不发布后端端口，Nginx 用自身看到的客户端地址覆盖外来 `X-Forwarded-For`。若代理不在默认 Docker 桥接地址范围，或部署另有入口，将 `SERVER_TRUSTED_PROXIES` 设成实际代理地址的正则；不要公开直连后端端口。

## 追问与结算

游客轮次按 IP 计算每日额度，登录后按账号计算。建轮即消耗一次，当前轮次不受剩余额度影响。游客第二、三题直接按初答评分。游客首题和登录用户各题适用以下规则，游客首题最多追问一次。

提交后先在事务里记录回答，再让模型合并初答和历次追答，按题目快照核对每个评分点。有缺口时只追问仍缺失且未问过的评分点，最多两次。同一评分点、同一句问题都不重问。真实模型在机制题初答覆盖全部要点且得分达到 80% 时，结合原题、评分点和回答现场生成一次深挖，种子题问句只作兜底。深挖只调整目标评分点，完整答出记 5，部分答出记 4，答不出记 3，明确错误记 0 至 2。

基础概念题完整答出直接进入下一题，部分正确或混淆时纠正一次。未作有效回答时给一次方向提示，得分上限为该题满分的 60%，登录用户无论是否补答成功都记入错题本。

初答概念错误、缺失或部分覆盖的评分点，追答后最多恢复至该点的 4/5。已答对的其他点保留原分。初答加权得分低于 60%、有明确概念错误或触发方向提示时收入错题本，最近分和最高分按最终成绩显示。初答正好 60% 且没有概念错误或提示时不自动收录。

登录用户每题最多两次追问。只有最终结果对外给分，按 `Σ(快照权重 × 要点比例分) / 5` 计算。本地 mock 按各评分点的子要点、别名和关键顺序进行匹配，支持部分分。报告逐点列出初答和补充回答的原文，已完整覆盖的初答不会因重复补充而改变来源，深挖证据独立显示。真实模型每条引文最多 80 字，无法核实时清空该引文，单点最高 4/5。缺分时只补评缺分项一次，补评也受预算限制。仍无法确定的评分点不计入满分。服务故障、没有任何可用分数或调用前额度不足时可对照参考答案继续。

## 模块进度

| 模块 | 状态 |
|---|---|
| 1 项目骨架与启动 | 已完成：后端 mvn test 通过（1/1），前端 npm run build 通过（2026-12-18 本机验证） |
| 2 数据结构与题库导入 | 已完成：Flyway 建表（11 表）、53 道公开题与独立私有题库幂等导入、旧 10 题按编码原位迁移、题目快照组件；Docker 构建改用阿里云 Maven 镜像 |
| 3 登录与访问权限 | 已完成：注册、登录、Cookie 会话、登出、当前用户、题目可见性与写请求 Origin 校验；邮箱验证码/找回密码留待 V1.1，公开注册前必须补。 |
| 4 轮次与日限额 | 已完成：游客 3 题×1 轮/日、登录 5 题×5 轮/日可选分类，选题随机且近 7 天降权、分类不足补齐标记，题目快照冻结，建轮幂等与进行中冲突 409，轮次恢复/放弃（不退额度），分类列表；mvn test 33/33（H2） |
| 5 AI 适配与 Mock/SSE | 已完成，本地 Mock 与模拟提供商响应均已验证 |
| 6 追问与评分结算 | [五项验收](docs/MODULE-6-ACCEPTANCE.md)通过，含合并评分、恢复、并发幂等、本轮报告和 30 份本地分档样本 |
| 7 降级、预算与限流 | 已完成：预算与持久化熔断、超时与重启后参考答案降级、三类接口短窗限流 |
| 8 历史与错题本 | 已完成：按初答判定入本、历史与快照报告、错题本分页与移除 |
| 9 前端联调 | 已完成工作台、登录建轮、追问恢复、报告、历史记录和错题本。Chrome 与隔离 PostgreSQL 16 联调通过。 |
| 10 部署上线 | 未开始 |

## 验证

V3 按数据库方言分目录加载。更新后首次本地构建请用 `mvn clean test`，清除旧路径中的 V3 副本。虚拟机验收见 [PostgreSQL 16 迁移验证](docs/POSTGRESQL-16-MIGRATION.md)。

```powershell
cd D:\Project\java-interview-coach\backend
D:\develop\apache-maven-3.9.4\bin\mvn.cmd clean test
cd ..\frontend
npm install
npm test
npm run build
```

后端自动化测试使用 H2、Mock 和本地 HTTP 模拟服务。前端测试使用 Node.js 内置测试运行器和 TypeScript 类型剥离，本次验证使用 Node.js 24。实际端口为后端 8080、前端 5173。题库文件默认 `backend/src/main/resources/questions.json`，启动时幂等导入，可用环境变量 `QUESTIONS_PATH` 覆盖路径。私有题库由 `PRIVATE_QUESTIONS_PATH` 单独加载，详见[虚拟机题库部署与验收](docs/QUESTION-BANK.md)。

### 模块 9 浏览器验收

本次使用 Chrome、Vite、Spring Boot 和独立的 PostgreSQL 16.16 空库，Flyway 成功执行 V1–V7。仅在本机回环地址的 HTTP 验收环境中设置 `APP_COOKIE_SECURE=false` 并清空 `AI_API_KEY`。未调用付费模型，未验证 Docker Compose 部署和真实模型评分准确率。

1. 注册测试账号，退出后重新登录，选择 JVM 建立 5 题练习。初答后在追问中刷新，核对原题、回答和追问，确认没有重发答案。练习中切换到历史记录再返回，草稿仍在。
2. 初答和后续追问均使用未覆盖要点的回答。在本轮结算前检查错题没有报告入口。结算后从历史记录重开报告，核对轮次 ID 和完整报告内容。再从错题本定位到对应题目，确认移除后重新进入列表检查结果。
3. 为快速覆盖限流边界，验收进程单独设置 `API_BURST_WINDOW_SECONDS=4`、`API_BURST_ANSWER_LIMIT=5`。触发 429 后核对倒计时和草稿，等待后手动提交。金额预算验证见 [DeepSeek 验收指南](docs/DEEPSEEK-ACCEPTANCE.md)。
4. 验收时将历史和错题请求的 `limit` 分别设为 1 和 2，使用真实响应中的 `nextCursor` 加载后续记录。工作台默认使用后端页大小。
