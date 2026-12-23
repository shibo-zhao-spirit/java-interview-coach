# 虚拟机配置 SMTP

在运行 Docker Compose 的 Linux 虚拟机上使用 Bash，进入已有项目根目录，保留原数据库和 AI 配置。先在发信服务商后台启用 SMTP，按服务商要求准备授权码。只在虚拟机终端输入凭据，不发到聊天，不写入仓库。

## 第一次配置或更换授权码

下面的命令在当前用户主目录保存仅本人可读的配置，重新执行会替换这份 SMTP 配置。465 使用隐式 TLS，587 和其他端口要求 STARTTLS。发件地址需获服务商授权。

```bash
(
  set +x
  set -eu
  umask 077
  dir="$HOME/.config/java-interview-coach"
  mkdir -p "$dir"
  chmod 700 "$dir"
  read -rp 'SMTP 主机名（不带协议）> ' SMTP_HOST
  read -rp 'SMTP 端口（465 或 587）> ' SMTP_PORT
  read -rp 'SMTP 登录账号 > ' SMTP_USER
  read -rp '发件邮箱 > ' SMTP_FROM
  read -rsp 'SMTP 密码或授权码（输入不回显）> ' SMTP_PASS
  printf '\n'
  for key in SMTP_HOST SMTP_PORT SMTP_USER SMTP_FROM SMTP_PASS; do
    [[ -n "${!key}" ]] || { echo "$key 不能为空"; exit 1; }
  done
  tmp=$(mktemp "$dir/smtp.XXXXXX")
  for key in SMTP_HOST SMTP_PORT SMTP_USER SMTP_FROM SMTP_PASS; do
    printf 'export %s=%q\n' "$key" "${!key}" >> "$tmp"
  done
  mv -f "$tmp" "$dir/smtp.bash"
  chmod 600 "$dir/smtp.bash"
)
```

## 部署或更新

每次重建容器前在同一子 Shell 加载上面的自有配置。保留项目原有的 `.env`，其中同名空占位符会被导出的变量覆盖。生产不要加载 `docker-compose.local.yml`。

```bash
(
  set +x
  set -eu
  source "$HOME/.config/java-interview-coach/smtp.bash"
  chmod 600 .env
  docker compose config --quiet
  docker compose up -d --build backend frontend
  docker compose ps
  docker compose logs --tail=60 backend
)
```

基础 Compose 将这五项传入后端。不要公开 `docker compose config` 完整输出或容器检查结果，其中可能含有凭据。生产缺配置会启动失败。启动成功只表示配置已加载，实际投递需在页面用自己的邮箱测试。发送失败时检查出站端口、TLS、授权码和发件地址权限。不要把包含敏感信息的完整日志贴到聊天。

## 本地开发与验收

仅当活动环境只有 `local` 且五个 SMTP 变量均为空时才打印开发验证码。单独启动见 [README](../README.md)。本地 Compose 使用以下命令查看开发日志。

```bash
docker compose -f docker-compose.yml -f docker-compose.local.yml logs -f backend
```

1. 点击「登录 → 还没有账号？注册」，填写邮箱并发送，使用日志中对应邮箱的 REGISTER 码完成注册，确认自动登录。
2. 退出后点「忘记密码？」。同邮箱 60 秒内重发应返回 429 和 Retry-After，倒计时结束后再获取 RESET 码。
3. 输入新密码两次并提交。检查旧密码不能登录、新密码能登录，其他设备的旧会话也已失效。

注册和重置分别调用 `POST /api/v1/auth/register/code` 和 `POST /api/v1/auth/password-reset/code`，请求体只有 `email`。提交时去掉路径末尾的 `/code`，传入 `email`、`password`、`code`，其中验证码是保留前导零的六位字符串。未注册或禁用邮箱请求重置也返回 204，但不会收到有效验证码。
