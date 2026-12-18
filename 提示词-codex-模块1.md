开始模块 1：项目骨架与启动。先读当前目录的 PLAN-codex.md 和 PLAN-v2-修订决议.md，两者冲突时以修订决议为准。只做模块 1，不要提前做题库、登录、答题、AI 等后续模块，不要改动计划文件，不要 push。

环境事实：本机 JDK 21、Maven 3.9.9 在 ~/.local/bin/mvn、Node 24、npm 10.9。当前云环境没有 Docker 和 PostgreSQL，所以 docker compose 只能写好并做静态检查，无法实测启动；后端编译测试和前端构建必须实测。Maven 拉依赖若遇 SSL/代理问题，先看 ~/workspace/codex-workbench/经验日志.md 里的既有结论，不要擅自改全局配置。

要交付的结构：
- backend/：Spring Boot 3（Java 21），包名 com.shibo.coach。依赖只加 Web、Actuator、Data JPA、PostgreSQL 驱动、Flyway、Validation、Test。不加 Spring Security（模块 3 再加），不加 Lombok。
- frontend/：Vue 3 + Vite + TypeScript 占位首页，只显示项目名和后端健康状态（通过 Vite 代理 /api 到 localhost:8091）。真实页面后续由 Antigravity 做，不要提前写业务页面。
- docker-compose.yml：postgres、backend、frontend 三个服务，端口后端 8091、前端 5176，数据库数据卷持久化，健康检查，环境变量从 .env 读。
- backend/Dockerfile、frontend/Dockerfile：多阶段构建。
- .env.example：只放占位值，不许写真实密钥；.gitignore 覆盖 .env、target、node_modules、dist。
- README.md：项目一句话、结构、启动方式（compose 和本地分别写）、环境变量表、模块进度表、验证记录、已知未验证项。

后端骨架只做这些：
1. GET /api/v1/config 返回 mock 是否启用、游客每轮题数与每日轮数、登录每轮题数与每日轮数、时区 Asia/Shanghai。数值走配置文件，不硬编码在控制器里，不返回任何密钥或预算明细。
2. Actuator 健康检查可用。
3. 统一错误响应格式 code/message/requestId，带全局异常处理。
4. 配置全部走环境变量占位：端口、数据库连接、时区；forwarded headers 按修订决议预留可信代理配置。
5. Flyway 依赖和迁移目录就位，但模块 1 不建业务表。

验收（你必须实测并贴出结果）：
- 后端 mvn test 通过（至少覆盖 /api/v1/config 返回值），命令用 ~/.local/bin/mvn。
- 前端 npm install 后 npm run build 通过。
- docker-compose.yml 做 YAML 静态校验并说明无法实测启动的原因。
- 检查仓库里没有真实密钥、没有 .env 文件。

最后用中文汇报：建了哪些文件、一个请求从前端到后端怎么走、我怎么自己验证、哪些没验证。讲给一个还在逐块学 AI 生成代码的人听，不要假设我懂。汇报区分已生成、已检查、已实测。
