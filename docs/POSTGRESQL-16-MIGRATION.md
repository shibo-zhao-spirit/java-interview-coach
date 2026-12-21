# PostgreSQL 16 迁移验证

## V3 的兼容性修复

`practice_sessions.active_user_id` 和 `active_guest_token_hash` 是生成列。[PostgreSQL 16 要求在生成表达式后写 STORED](https://www.postgresql.org/docs/16/ddl-generated-columns.html)，H2 2.3.232 的 PostgreSQL 兼容模式不接受该关键字。旧脚本在第一条生成列语句末尾就会报 `syntax error at end of input`，新增后续版本无法让空库越过 V3。

应用和测试均通过 [Spring Boot 的 {vendor} 占位符](https://docs.spring.io/spring-boot/3.4/how-to/data-initialization.html) 配置两个扫描位置。

| 路径 | 内容 |
|---|---|
| `db/migration` | 共用的 V1、V2、V4 |
| `db/vendor/postgresql` | PostgreSQL 的 V3，仅两处增加 `STORED` |
| `db/vendor/h2` | H2 的 V3，保留原文件及校验和 |

实际加载公共目录和当前数据库的一个方言目录。方言目录与公共目录并列，避免 Flyway 递归扫描到两个 V3。两版的表达式和唯一约束一致，每个用户、每个游客各自最多拥有一轮进行中的练习。

## 1. 在虚拟机上从空库启动

在包含修复的项目根目录中，用同一个 Bash 终端依次执行。需要 Docker Compose v2 和 OpenSSL。下面的命令单独生成项目名、数据卷和临时密码，只启动数据库和后端，不使用项目的 `.env`。

```bash
project="coach-v3-$(date +%s)-$$"
export POSTGRES_DB=coach_v3_check POSTGRES_USER=coach_v3
export POSTGRES_PASSWORD="$(openssl rand -hex 24)"
export DB_URL="jdbc:postgresql://db:5432/$POSTGRES_DB"
export DB_USERNAME="$POSTGRES_USER" DB_PASSWORD="$POSTGRES_PASSWORD"
export APP_MOCK_ENABLED=true DEEPSEEK_API_KEY=''
coach_compose() {
  docker compose --env-file /dev/null -f docker-compose.yml -p "${project:?}" "$@"
}
coach_psql() {
  coach_compose exec -T db psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"
}
echo "$project"
coach_compose up -d --build backend
coach_compose logs -f backend
```

确认首次启动日志中依次出现 V1 至 V4，包含 `3 - review fixes`、迁移至 v4 和 `Started CoachApplication`。按 Ctrl+C 退出日志跟踪，容器继续运行。若首次启动就显示无需迁移，检查项目名、数据卷和连接地址是否指向新库。

## 2. 核对迁移记录与生成列

```bash
coach_psql <<'SQL'
SHOW server_version;
SELECT installed_rank, version, script, checksum, success
FROM flyway_schema_history ORDER BY installed_rank;
SELECT attname, attgenerated
FROM pg_attribute
WHERE attrelid = 'practice_sessions'::regclass
  AND attname IN ('active_user_id', 'active_guest_token_hash')
ORDER BY attname;
SQL
```

预期为 PostgreSQL 16.x，V1 至 V4 各一条成功记录，V3 为 `V3__review_fixes.sql`。两列的 `attgenerated` 均为 `s`，表示存储生成列。记下 V3 的校验和供重启后比对。

## 3. 验证用户和游客的唯一约束

下列检查在事务中运行。第二次创建进行中轮次时应命中对应的唯一约束，原轮次结算或放弃后应可重新创建。约束缺失或行为不符时，psql 会报错并退出。

```bash
coach_psql <<'SQL'
BEGIN;
DO $check$
DECLARE
    uid uuid := gen_random_uuid();
    guest text := gen_random_uuid()::text;
BEGIN
    INSERT INTO users (id, email, password_hash)
        VALUES (uid, uid::text || '@example.test', 'fixture');
    INSERT INTO practice_sessions (id, user_id, status, question_count)
        VALUES (gen_random_uuid(), uid, 'IN_PROGRESS', 1);
    INSERT INTO practice_sessions (id, user_id, status, question_count)
        VALUES (gen_random_uuid(), uid, 'IN_PROGRESS', 1)
        ON CONFLICT ON CONSTRAINT uq_active_session_user DO NOTHING;
    IF FOUND THEN RAISE EXCEPTION '用户重复建轮未被拦截'; END IF;
    UPDATE practice_sessions SET status = 'SETTLED' WHERE user_id = uid;
    INSERT INTO practice_sessions (id, user_id, status, question_count)
        VALUES (gen_random_uuid(), uid, 'IN_PROGRESS', 1);

    INSERT INTO practice_sessions (id, guest_token_hash, status, question_count)
        VALUES (gen_random_uuid(), guest, 'IN_PROGRESS', 1);
    INSERT INTO practice_sessions (id, guest_token_hash, status, question_count)
        VALUES (gen_random_uuid(), guest, 'IN_PROGRESS', 1)
        ON CONFLICT ON CONSTRAINT uq_active_session_guest DO NOTHING;
    IF FOUND THEN RAISE EXCEPTION '游客重复建轮未被拦截'; END IF;
    UPDATE practice_sessions SET status = 'ABANDONED' WHERE guest_token_hash = guest;
    INSERT INTO practice_sessions (id, guest_token_hash, status, question_count)
        VALUES (gen_random_uuid(), guest, 'IN_PROGRESS', 1);
END;
$check$;
ROLLBACK;
SQL
```

预期依次显示 `BEGIN`、`DO` 和 `ROLLBACK`，没有错误，也不保留测试数据。

## 4. 重启复验

```bash
coach_compose restart backend
coach_compose logs --since 30s -f backend
```

等待本次启动完成后按 Ctrl+C，重复第 2 步。预期 Flyway 校验通过，当前版本仍为 4，没有重新执行 V3，记录数和 V3 校验和保持不变。

已有数据库若报告校验和不一致，先比对部署过的脚本、实际列定义和 [Flyway 历史记录](https://documentation.red-gate.com/flyway/flyway-concepts/migrations/flyway-schema-history-table)。不要自动执行 `repair`、修改历史表或删除已有数据卷。

验收结束后，用 `echo "$project"` 确认仍是第 1 步的临时项目。仅在确认无需保留该临时库时，运行 `coach_compose down --volumes` 清理它。
