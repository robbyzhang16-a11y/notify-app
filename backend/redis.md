# Redis 队列后台

这个服务是原 SQLite 示例后台的可选替代，用同一个 App 接口。App 无需升级。每个通过验证的 `GET /api/v1/messages` 最多取走一条 Redis List 消息，空队列立即返回，不阻塞。

## 安装和启动

需要 Python 3.10+ 和 Redis 7+（独立 Redis 实例；此实现不使用 Redis Cluster 客户端）。

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r backend/requirements-redis.txt

export REDIS_URL='redis://127.0.0.1:6379/0'
export REDIS_QUEUE='notify:messages'
read -rsp 'App access code: ' NOTIFY_READ_CODE; echo
export NOTIFY_READ_CODE
python -m backend.redis_server
```

### 已有 TA_REDIS 环境变量的 Linux 服务器

如果当前进程已能读取 `TA_REDIS_HOST`、`TA_REDIS_PORT` 和 `TA_REDIS_PASSWORD`，不用再拼 `REDIS_URL`。若此前设置过 `REDIS_URL`，执行 `unset REDIS_URL` 改用这三个变量。Redis 数据库默认 0，可用 `TA_REDIS_DB` 指定。Redis 密码可以包含 URI 特殊字符，程序会自动编码。若要使用 TLS 或指定 ACL 用户名，请通过 `REDIS_URL` 配置。

`NOTIFY_READ_CODE` 是单独的 App 验证码，不是 Redis 密码。设置完 `NOTIFY_READ_CODE` 和队列名后，在同一个 shell 启动服务；由 systemd 或容器启动时，要把环境变量配置到服务本身。

验证码用 16–256 位无空格 ASCII 字符。App 的「接口验证码」填写同一个值。`REDIS_URL` 可指定主机、端口、ACL 用户、密码和数据库编号；生产可用 `rediss://`，连接凭证不要提交到 Git。如果凭证包含 URI 保留字符，需做 URL 编码。服务不会打印 Redis 地址或凭证。

| 配置 | 默认值 |
| --- | --- |
| `REDIS_URL` | 优先使用；未设置时读取 `TA_REDIS_*`，再回退本机 6379、DB 0 |
| `REDIS_QUEUE` | `notify:messages` |
| `REDIS_CLOCK_KEY` | `<队列名>:last_created_us`。用于保证时间严格递增，不要过期或覆盖 |
| `NOTIFY_READ_CODE` | 无，必须设置。对应 HTTP 请求头 `X-Access-Code` |
| `NOTIFY_HOST` / `NOTIFY_PORT` | `127.0.0.1` / `8765` |

默认端口只供同机测试，或放在 HTTPS 反向代理之后。安卓 App 配置的是这个服务的 **HTTPS 地址**，不是 Redis 地址。反向代理不要缓存、预取或自动重试这个读取接口。也可给 Python 进程指定 `--tls-cert` 和 `--tls-key`，证书需被手机信任。

## 写入与读取

生产者用 `RPUSH` 投递一条 UTF-8 Markdown，服务用 `LPOP` 从同一条 List 取出最早入队的一条。每项最多 64 KiB。队列键、Redis 连接和数据库应与生产者一致。

已有后端环境变量时，可在仓库根目录直接运行入队脚本（若后端用了 `.venv`，先激活）。脚本沿用 `REDIS_URL` / `TA_REDIS_*` 和 `REDIS_QUEUE`，不需要 `NOTIFY_READ_CODE`：

```bash
python3 -m backend.redis_push '**测试通知**：Redis 已写入'
python3 -m backend.redis_push --file message.md
printf '%s\n' '## 测试通知' '这是多行 Markdown。' | python3 -m backend.redis_push
```

```bash
# 本地 Redis 示例；远程实例请使用你实际的连接配置
redis-cli RPUSH notify:messages '**测试通知**'
curl -H "X-Access-Code: $NOTIFY_READ_CODE" http://127.0.0.1:8765/api/v1/messages
```

响应示例：

```json
{"messages":[{"body":"**测试通知**","createdAt":"2026-12-14T02:45:00.000001Z"}],"hasMore":false}
```

没有消息返回 `{"messages":[],"hasMore":false}`。同一个请求只消费一条，即使 App 传 `limit=50`。响应保留 App 需要的时间字段和分页标志，但 `hasMore` 固定为 `false`，因此下一条会在下一次轮询读取。这里的 `createdAt` 是服务器出队时生成的时间，不是生产者入队时间。验证码错误返回 401，不取走消息；Redis 不可用返回 503。

**消费语义**：这是共享的破坏性队列，不是广播。消息一旦出队，其他设备看不到；HTTP 返回前断线也可能导致消息丢失。需要断线重投或每台设备都收同一条时，应改用有 ACK 的队列，而不是在此接口上自动重试。生产者必须写 UTF-8 文本；超 64 KiB 的队首会被保留并返回错误，直到修正，非 UTF-8 的项会被取出并返回错误。

## 测试

```bash
NOTIFY_TEST_REDIS_URL=redis://127.0.0.1:6379/0 python -m unittest tests.test_redis_backend -v
```

测试使用随机前缀的临时键，不清空 Redis 数据库。

### 个人使用：IP 地址与自签证书

先设置上面的 Redis 参数和 `NOTIFY_READ_CODE`，然后用仓库根目录的 `start_backend.sh`。首次把示例 IP 换成手机能访问的 Linux 实际 IP：

```bash
./start_backend.sh --ip 192.168.1.20 --port 9000
# 再启动时复用 ~/notify-tls 里的 PEM：
./start_backend.sh --port 9000
```

默认监听 `0.0.0.0:9000`，可用 `--host`、`--port` 和 `--cert-dir` 调整。若只在 Linux 本机测试，可用 `--ip 127.0.0.1 --host 127.0.0.1`。脚本不会覆盖既有证书；换 IP 或证书过期时，用 `--cert-dir` 选一个新的目录。

也可以在 Linux 手动生成 PEM 并启动：

```bash
SERVER_IP=192.168.1.20
bash backend/make-selfsigned.sh "$SERVER_IP" "$HOME/notify-tls"
python3 -m backend.redis_server --host 0.0.0.0 --port 9000 \
  --tls-cert "$HOME/notify-tls/fullchain.pem" \
  --tls-key "$HOME/notify-tls/privkey.pem"
```

在 App 中填 `https://实际IP:9000`，IPv6 使用 `https://[实际IPv6]:9000`。App v1.0.1 起，「IP 地址接受任意证书」默认开启，只允许在用户配置的 IP 消息接口处理证书错误，不跟随消息服务器重定向。域名和 GitHub 更新依旧严格校验。这个选项会降低服务器身份验证强度，公网请使用真正受信任的证书，或仅使用临时验证码并在用完后关闭选项。请勿上传私钥、验证码或让 Redis 端口直接暴露到公网。

## 可选：HTTP/2 实时监听

v1.0.5 起可在手机主动开启「实时监听」。升级后端依赖，使用已有证书启动：

```bash
python3 -m pip install -r backend/requirements-redis.txt
./start_backend.sh --http2 --port 9600 --cert-dir "$HOME/notify-tls-9000"
openssl x509 -in "$HOME/notify-tls-9000/fullchain.pem" -noout -fingerprint -sha256
```

如果后端使用 `.venv`，先激活它再执行 pip。手机仍填原 HTTPS 地址。从可信的 Linux 终端复制指纹中等号后的部分到手机（不要复制私钥）。自签证书必须包含该地址的 IP SAN；证书更换后更新手机里的指纹。公开受信证书可以留空。配置指纹后，实时连接与该地址的消息读取都会验证它；不会回退到接受任意证书。

`GET /api/v1/events` 必须协商 HTTP/2，要求同样的 `X-Access-Code`。它只发唤醒事件，不返回或取走正文。服务端每秒检查 Redis List 长度；现有 `redis_push` 和直接 `RPUSH` 的生产者无需修改。App 仍通过旧接口取正文。HTTP/1.1 客户端可以继续拉取；省略 `--http2` 即恢复旧服务器实现。若 Redis 用 ACL，请给后端账号同一队列的 `LLEN` 权限。

安卓开启实时监听后会显示常驻状态通知。停止监听、系统限制或杀进程时不能保证秒到；短暂断线会重连并补拉，普通定时同步保留。Android 15+ 对面向 API 35 的 dataSync 前台服务有后台时限；此方案不是厂商推送。
