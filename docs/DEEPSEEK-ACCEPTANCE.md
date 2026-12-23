# 百炼 DeepSeek 虚拟机接入与验收

在部署项目的 Linux 虚拟机上操作。需要 Bash、Docker Compose v2、curl 和 Python 3.9 或更高版本。以下命令在已有仓库根目录、同一个终端中执行。真实模型验收由部署者执行，使用专用测试账号和不含个人信息的回答。

## 1. 核对配置

保留已有 `.env` 和数据库卷。仅后端容器接收以下四个变量。直接运行 Java 时需要由进程管理器注入环境变量。

| 名称 | 本次设置 | 用途 |
| --- | --- | --- |
| `AI_API_KEY` | 仅在虚拟机本地填写 | 未设置、空串或全空白自动使用 mock |
| `AI_BASE_URL` | `https://dashscope.aliyuncs.com/compatible-mode/v1` | 北京地域 OpenAI 兼容入口，不再手工加 `/chat/completions` |
| `AI_MODEL` | `deepseek-v4.1-flash` | 模型名称，需有对应地域的调用权限 |
| `AI_DAILY_BUDGET` | `1` | 全应用每天 1 元人民币，正数，最多六位小数 |

旧的 `APP_MOCK_ENABLED`、`DEEPSEEK_*` 和 `AI_DAILY_BUDGET_UNITS` 不再参与选择。Key 存在但授权、余额或配置异常时按失败降级。请勿打印 `.env`、完整 Compose 配置、容器环境或认证请求头。不要开启 shell 跟踪、HTTP 请求头调试和全量上游报文日志。Docker 管理员有权限查看容器环境，应限制其访问权限。

[百炼接入地址](https://help.aliyun.com/zh/model-studio/base-url)和[DeepSeek 调用说明](https://help.aliyun.com/zh/model-studio/deepseek-api)可用于核对地域和模型权限。

## 2. 更新与重启

首次升级会执行 Flyway V8，新增按微元记录的 `ai_cost_usage`。保留原有 Token 账本 `ai_budget_usage`，不会把历史用量转成金额。升级前按原部署流程备份数据库。选在没有正在评分请求的时间操作，重启会把未完成的评分降级并保守结清遗留预留。

```bash
set +x
git status --short
git pull --ff-only origin main
git rev-parse HEAD
test -f .env && git check-ignore -q .env
chmod 600 .env
unset AI_API_KEY AI_BASE_URL AI_MODEL AI_DAILY_BUDGET
dc() { docker compose --env-file .env -f docker-compose.yml "$@"; }
dc config --quiet
dc up -d db
dc up -d --build --force-recreate backend frontend
dc ps
```

如果更新失败、有未合并的改动或 `.env` 未被 Git 忽略，先排查再继续。环境变量更新后必须重建后端容器。仅执行 `restart` 不会更新容器环境。

定义检查命令。所有请求只访问虚拟机本机的工作台端口。只打印公开状态和每日估算金额。

```bash
base=http://127.0.0.1:5173
check_ai() {
  curl -fsS --retry 30 --retry-delay 2 --retry-connrefused "$base/actuator/health" &&
  printf '\n' &&
  curl -fsS "$base/api/v1/config" | python3 -c '
import json, sys
c = json.load(sys.stdin)
for k in ("mockEnabled","aiAvailable","aiBreakerOpen","aiBreakerReason",
          "guestQuestionsPerSession","guestSessionsPerDay","userQuestionsPerSession","userSessionsPerDay"):
    print(k, c[k])'
}
cost_today() {
  dc exec -T db sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
SELECT usage_date, used_micros / 1000000.0 AS used_yuan,
       reserved_micros / 1000000.0 AS reserved_yuan,
       breaker_state, breaker_reason, consecutive_failures, retry_at
FROM ai_cost_usage
WHERE usage_date = (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Shanghai')::date;
SQL
}
check_ai
cost_today
dc exec -T backend sh -ec '
  test -n "$AI_API_KEY"
  test "$AI_BASE_URL" = "https://dashscope.aliyuncs.com/compatible-mode/v1"
  test "$AI_MODEL" = "deepseek-v4.1-flash"
  test "$AI_DAILY_BUDGET" = "1"
  echo "四个变量已注入，密钥未回显"
'
```

预期 `mockEnabled=false`、`aiAvailable=true`、`aiBreakerOpen=false`、`aiBreakerReason=null`。这说明已选择真实客户端且本地允许调用，实际授权情况要通过第一道题验证。首次调用前当日账本可以为空。

## 3. 登录并完成真实五题

脚本仅通过工作台 API 操作，账号密码在终端交互输入，Cookie 仅保留在内存。脚本不会读取模型密钥。建议使用独立测试账号，每次启动消耗一次建轮机会。同一账号每天可用 5 轮。注册限流和答题限流均照常生效。

```bash
check_ai
cost_today
python3 scripts/verify_ai.py real
cost_today
check_ai
```

若还没有测试账号，首次将上面的脚本命令换为 `python3 scripts/verify_ai.py real --register`，随后均用原账号登录。只运行二者之一。脚本会逐题展示题干和追问，每次输入一行回答。真实模式每题最多三次常规评估，一轮最多 15 次。每次评估若缺少 `score`，只针对缺分项额外补评一次，共享原超时期限，单独预留并结算费用。极端情况下五题最多发出 30 次模型请求，均受同一个应用预算限制。

- 五题中请分别尝试只答一半、明确回答“不会”、给出一个具体的错误解释，另外两题正常发挥。核对每题均出分，答错或不会时的 0 分也算有效评分。
- 机制题尽量完整回答一次，核对仅深挖尚未回答的原理、边界或实战内容。故意漏一个子点时，核对只补问缺口。例如 HashMap 只说非线程安全，追答再给出 ConcurrentHashMap。
- 遇到纯概念题时，完整答对应直接评分，部分正确最多纠正一次。完全答不出时只给一次方向提示，补答后得分封顶 60%，登录用户记入错题本。随机抽题不保证一轮覆盖所有分支。
- 脚本校验追问次数、相同问句和评分点重复、每段引文的逐字来源、补齐序号及五题报告一致性。人工对照打印的问句和证据，确认没有换个说法重复已答内容，证据能支撑对应评分点。深挖只调整目标点。已补齐的评分点最高 4/5，未核实引文的评分点也不能满分。对照初答中的概念错误、初答低于 60% 或提示路径核对错题收录，追答后分数升高也应收录。
- 真实模式每条引文最多 80 字。标点或空白不同的引文应还原为回答中的原文，无法核实的引文留空，单点得分最高 4/5。补评失败优先保留已有评分，没有可靠分数的要点显示“未评分”，仅统计已评分权重。若所有要点均无可用分数且无法推导，应核对参考答案和失败日志，不得当作 0 分通过验收。
- 最终应显示 `SCORED` 和五题报告。刷新工作台，确认没有“模拟评分”标识，登录后可通过历史记录打开同一份报告。查看当日估算成本增量和预留归零情况。

若脚本中断，请在工作台登录同一账号恢复。脚本不会重发答案或放弃正在进行的轮次。不要把整份报告、账户密码或未脱敏日志公开分享。

## 4. 用极小预算与无 Key 验证降级

此步骤会暂时改变整套服务的评分方式，在测试环境或维护窗口执行。测试会额外使用测试账号的两轮配额。使用子 shell 临时覆盖变量，不修改 `.env`，退出时自动恢复真实配置。两轮都自动填写测试回答。

```bash
(
  set -e
  restore_ai() {
    unset AI_API_KEY AI_DAILY_BUDGET
    dc up -d --no-deps --force-recreate backend frontend
    check_ai
  }
  trap restore_ai EXIT
  export AI_DAILY_BUDGET=0.000001
  dc up -d --no-deps --force-recreate backend frontend
  check_ai
  cost_today
  python3 scripts/verify_ai.py budget
  cost_today

  unset AI_DAILY_BUDGET
  export AI_API_KEY=''
  dc up -d --no-deps --force-recreate backend frontend
  check_ai
  python3 scripts/verify_ai.py mock
  cost_today
)
check_ai
```

极小预算时应看到 `mockEnabled=false`、`aiAvailable=false`、`aiBreakerOpen=true`、`BUDGET_EXHAUSTED`。预留不足会在外呼前拦截，不需要写入一笔假费用。每题显示未评分和参考答案，报告为 `DEGRADED`，总分为空。无 Key 时应看到 `mockEnabled=true`，页面恢复模拟评分标识，五题报告为 `SCORED`。在没有其他请求时，两轮都不增加金额。

如终端异常退出，回到仓库根目录手动恢复。此命令从原始 `.env` 重建服务。

```bash
unset AI_API_KEY AI_BASE_URL AI_MODEL AI_DAILY_BUDGET
docker compose --env-file .env -f docker-compose.yml up -d --no-deps --force-recreate backend frontend
curl -fsS --retry 30 --retry-delay 2 --retry-connrefused http://127.0.0.1:5173/actuator/health
```

## 5. 预算与排查

按[百炼北京地域忙时原价](https://help.aliyun.com/zh/model-studio/deepseek-v4-1-flash)估算，每百万输入 Token 2 元、每百万输出 Token 8 元。每次费用为 `(输入 Token × 2 + 输出 Token × 8) / 1000000` 元，忽略缓存、免费额度和折扣。若更换模型或平台改价，应先核对 `AiCost` 中的单价。实际扣款以百炼账单为准。

调用前按输入 UTF-8 字节数加安全余量及 2048 个输出 Token 上限原子预留。成功后按返回用量结算，可信的用量即使遇到评分解析失败也会记账。明确被拒的请求不计费，超时或缺少用量时按预留上限记账。并发预留占用可用余额，具体长请求可能在剩余预算尚能承受较短请求时就被拒绝。次日北京时间零点切换账本。当前采用单后端实例，避免同时启动多个后端对同一账本执行启动恢复。

| `aiBreakerReason` | 含义和处理 |
| --- | --- |
| `null` | 当前没有熔断 |
| `INVALID_BUDGET` | 预算缺失、非正或格式无效。检查变量后重新创建后端容器 |
| `BUDGET_EXHAUSTED` | 今日额度不足以预留最小请求。次日自动恢复 |
| `BUDGET_RESERVED` | 其他在途请求占用额度，等其结算后再查 |
| `INSUFFICIENT_BALANCE` | 供应商余额不足或欠费，检查百炼账户 |
| `ACCESS_DENIED` | 核对密钥、业务空间、地域和模型权限 |
| `PROVIDER_UNAVAILABLE` | 连续故障达到阈值，核对网关、网络、模型名称与返回格式 |
| `PROBE_READY` / `PROBING` | 冷却结束，允许下一次实际答题做单次探测，或已有探测正在进行 |

供应商拒绝凭证或欠费会立即熔断。普通故障默认连续 3 次后熔断，冷却 5 分钟。配置查询不会调用模型。上游失败显示未评分和参考答案。工作台自己的 HTTP 429 分别按 `DAILY_LIMIT_REACHED` 和 `BURST_RATE_LIMITED` 处理。

## 6. 查询追答降级原因

在已更新并重建后端的虚拟机仓库根目录执行。下面只提取最近 30 分钟内应用记录的脱敏字段。旧版日志无法恢复具体校验原因。

```bash
docker compose --env-file .env -f docker-compose.yml logs --since 30m --no-color backend |
  grep -oE '答题处理失败 interaction=[a-f0-9-]+ turn=[0-9]+ stage=[A-Z_]+ reason=[A-Za-z0-9_]+( field=[A-Za-z0-9_.]+(\[[0-9]+\]\.[A-Za-z]+)? length=-?[0-9]+)?'
```

没有匹配行时 grep 会返回 1。需要定位单次追答时，可按 SSE 中的 `interactionId` 对照日志中的 `interaction`。初答为 `turn=0`，第一次和第二次追答分别为 `turn=1`、`turn=2`。只分享过滤后的行，不要打印请求体、候选人答案、模型响应或环境变量。

| 日志阶段 | 排查方向 |
| --- | --- |
| `UPSTREAM` | `AI_TIMEOUT` 表示超时，`UPSTREAM_ERROR` 表示请求或上游响应流失败。结合 `/api/v1/config` 检查熔断原因 |
| `OUTPUT_VALIDATION` | 已收到响应，评分内容未通过校验。查看 `reason`、`field` 和 `length` |
| `PROCESSING` | 本地处理或持久化异常，查看异常类型 |

字段路径由后端生成，`criteria[0]` 指模型输出的第一项。`deepGrade` 只用于深挖追答。`length=-1` 表示长度不适用。

- `MISSING_FIELD`、`INVALID_TYPE`、`INVALID_SCORE`、`INVALID_CRITERIA` 分别表示缺少必填字段、类型错误、分数非法或评分点不匹配。
- `INVALID_JSON` 或 `OUTPUT_TRUNCATED` 表示 JSON 不合法或模型达到输出长度限制。
- `REUSED_EVIDENCE` 表示同一引文重复使用过多，`INVALID_DEEP_GRADE` 表示深挖评分依据无效。

检查自动修正时，可在同一目录执行以下命令。只提取固定字段，不输出答题内容。

```bash
docker compose --env-file .env -f docker-compose.yml logs --since 30m --no-color backend |
  grep -oE '评分修正 interaction=[a-f0-9-]+ turn=[0-9]+ reason=[A-Z_]+( (count|pending|length)=[0-9]+| cause=[A-Z_]+| field=[A-Za-z0-9_.]+(\[[0-9]+\]\.[A-Za-z]+)?)*'
```

- `EVIDENCE_NORMALIZED` 表示忽略标点和空白后已匹配原文，`EVIDENCE_TRUNCATED` 表示已截短，`EVIDENCE_CLEARED` 表示引文无法核实或来源不唯一。匹配和截短保留合法分数，清空引文后该点最高 4/5。
- `SCORE_RETRY` 表示尝试补评，`SCORE_REPAIRED` 中的 `count` 为补回数量，`pending` 为仍然缺分的数量。`SCORE_RETRY_SKIPPED` 或 `SCORE_RETRY_BLOCKED` 表示时间、预算或熔断限制下未发起补评，`SCORE_RETRY_FAILED` 表示补评未成功。

若没有失败日志但仍出现未评分，查看该题的 `degradedCode` 和 `/api/v1/config`。预算不足或已熔断时可能在请求发出前就返回参考答案。验收应确认五题均为 `SCORED`，逐题检查补漏的来源序号、深挖引文和初答中已确认的分数。
