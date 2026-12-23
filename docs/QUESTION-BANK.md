# 题库部署与验收

仓库内的 `backend/src/main/resources/questions.json` 只含公开题。私有文件放在仓库根目录的 `private-bank/questions.private.json`，与后端和前端构建目录分开。Compose 以只读方式挂载该目录。独立运行 Java 时可设置 `PRIVATE_QUESTIONS_PATH=file:/实际路径/questions.private.json`。本机的 `bank-backup/questions.full.json` 是完整原件备份，不要上传、提交或放进构建目录。

## 1. 核实所有者

请先在工作台确认能用私有文件中 `ownerEmail` 对应的已有账号登录。注册已需邮箱验证码（V1.1），但私有题保护仍以 ownerEmail 对应账号的登录态为准，不要把账号借给他人。新环境先启动仅含公开题的服务，限制外部访问，注册并确认自己的账号后再挂载文件。不要向他人提供数据库、Docker、主机、备份或日志的访问权限。

公开文件和私有文件一起校验和提交。私有文件只能包含 private 题，所有者不存在、编码冲突或跨用户覆盖时导入失败，不会转为公开。重新部署时无需删除数据库卷。文件缺失时只导入主库，已入库的私有题仍保留。要下架某题，在私有文件中把对应项的 `active` 设为 `false` 后重新导入。

## 2. 传输

在本机仓库根目录使用 PowerShell，输入实际的 SSH 登录地址。只传私有题文件。

```powershell
$vm = Read-Host 'SSH 用户名@虚拟机地址'
ssh $vm 'install -d -m 700 "$HOME/coach-upload"'
if ($LASTEXITCODE -ne 0) { throw '创建上传目录失败' }
scp .\private-bank\questions.private.json "${vm}:coach-upload/"
if ($LASTEXITCODE -ne 0) { throw '上传失败' }
ssh $vm
```

## 3. 部署

在虚拟机上进入已有仓库根目录。选择没有正在处理的答案时操作，先检查本地改动，保留原有 `.env`。下列命令使用 Compose v2、Bash 和 Python 3。备份只保存在虚拟机用户的私有目录内。

```bash
set -euo pipefail
umask 077
git status --short
git pull --ff-only origin main
git rev-parse HEAD
test -f .env
git check-ignore -q private-bank/questions.private.json
dc() { docker compose --env-file .env -f docker-compose.yml "$@"; }
dc config --quiet
dc up -d --wait db
install -d -m 700 "$HOME/coach-backups" private-bank
dc exec -T db sh -ec 'pg_dump -Fc -U "$POSTGRES_USER" "$POSTGRES_DB"' > "$HOME/coach-backups/before-bank-$(date +%Y%m%d-%H%M%S).dump"
python3 - "$HOME/coach-upload/questions.private.json" <<'PY'
import json, pathlib, sys
questions = json.loads(pathlib.Path(sys.argv[1]).read_bytes())["questions"]
assert len(questions) == len({q["code"] for q in questions}) == 72
assert all(q["visibility"] == "private" and q["ownerEmail"].strip() for q in questions)
assert len({q["ownerEmail"].strip().lower() for q in questions}) == 1
print("已验证 72 道私有题，归属同一账号")
PY
install -m 600 "$HOME/coach-upload/questions.private.json" private-bank/questions.private.json
dc up -d --build --force-recreate backend frontend
dc ps
```

若之前由 Docker 创建的空目录归 root 所有，请先核实 `private-bank` 是当前项目的目录，再用管理员权限把该目录交给部署账号。不要赋予全局读写权限。

## 4. 核对导入、权限和幂等

以下命令在同一终端中运行。等待日志出现题库导入完成，再执行 SQL。已有 10 道旧种子题时，应新增 115、更新 10，保留原有题目 ID 和历史快照。新库会新增 125 道。若之前已经导入过公开题，首次加挂私有文件时应新增 72 道。

```bash
dc logs --tail 100 --no-color backend | grep -F '题库导入完成'
dc exec -T db sh -ec 'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
SELECT visibility, count(*) AS questions, count(DISTINCT category) AS categories,
       count(DISTINCT owner_user_id) AS owners
FROM questions WHERE active GROUP BY visibility;
SELECT count(*) AS active_questions, count(DISTINCT code) AS codes
FROM questions WHERE active;
SQL
curl -fsS http://127.0.0.1:5173/api/v1/categories | python3 -c '
import sys, json
rows = json.load(sys.stdin)
assert len(rows) == 8 and sum(r["questionCount"] for r in rows) == 53
assert all(r["privateQuestionCount"] == 0 for r in rows)
print("游客只可见 8 个公开分类、53 题")'
```

本次题库预期公开 53 题、8 类，私有 72 题、3 类、1 个所有者，有效题和不同编码均为 125。所有者登录后应看到 11 类，其他账号只见 8 类。用其他账号指定私有分类建轮应返回分类不存在，不可读取所有者轮次。私有题的题目和作答在真实模型模式下会发送到已配置的推理服务，请按项目保密要求决定是否启用。

确认没有进行中的评分后，可重启后端复核幂等。等待新一条导入日志，预期新增 0、更新 0、未变化 125。

```bash
dc restart backend
dc logs --since 1m --no-color -f backend | grep --line-buffered -F '题库导入完成'
```

看到本次启动的结果后按 Ctrl+C 停止跟踪日志。若拥有者账号不存在，先将私有文件暂存到挂载目录外，恢复仅公开题的启动方式，核对账号后再挂载。不要用更换所有者邮箱来绕过校验。
