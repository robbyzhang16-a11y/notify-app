# 通知收件箱 · Notify App

这是一个 Android 通知客户端和一个可选的单消息流示例后台。没有后台时，App 仍可打开本地 Markdown 示例。

## 首次使用

1. 从本仓库的 Releases 下载并安装 `notify.apk`，或使用随交付提供的安装包。
2. 打开「设置」，输入后台的 HTTPS 基础地址或完整的 `/api/v1/messages` 地址、读取验证码和前台拉取间隔。
3. 首页显示最近一次成功同步的手机本地时间，空队列也会更新，失败时保留上次时间。前台立即同步，默认每 5 秒再拉取，允许 1–86400 秒；上轮未结束不重叠。错误逐步退避；401/403 暂停，重新保存验证码后恢复。
4. 后台使用 Android JobScheduler（周期 15 分钟，受网络、省电及系统调度影响），不是按秒实时推送。App 内渲染 Markdown，通知栏只放纯文本摘要。
5. 在收件箱点「开启通知」授予权限。首次拉到消息也会提醒；同一轮多条消息合并为一条通知，点击打开最新消息。已同步消息不会重复提醒。横幅、声音和震动遵循系统设置；旧版覆盖安装保留原通知渠道设置，可在「通知设置」中开启横幅和震动。

## 运行示例后台

需要 Python 3.10+，无第三方依赖。为读取和写入分别设置不同的高熵随机值；请勿将这些值提交到 Git。用 loopback HTTP 做服务器本地联调，手机端始终需要受信任的 HTTPS。实际部署推荐仅绑定 loopback，由 HTTPS 反向代理或私有网络 HTTPS 入口转发；不要暴露未加密接口。

```bash
# 在 shell 中读取验证码，避免真实值进入命令历史
read -rsp 'Read code: ' NOTIFY_READ_CODE; echo
read -rsp 'Write code: ' NOTIFY_WRITE_CODE; echo
export NOTIFY_READ_CODE NOTIFY_WRITE_CODE
python3 backend/server.py --db notify.sqlite
```

也可通过 `--tls-cert` 和 `--tls-key` 给示例服务直接启用 TLS。服务器使用一个 SQLite 数据库，应保护数据库文件和备份。示例是单消息流，不做多用户隔离；持有读取验证码的人能访问这一消息流。

### 接口

- `GET /api/v1/messages?after=<UTC 创建时间>&limit=50`：请求头 `X-Access-Code` 填读取验证码。首次省略 `after`；默认条数 50，上限 100；只返回严格比 `after` 更新的消息，升序排序。
- `POST /api/v1/messages`：相同请求头填**写入**验证码，JSON 仅需 `body` 字段，返回 HTTP 201 和创建后的消息。正文 UTF-8 Markdown，不超过 64 KiB。来自重复 POST 的正文视为新消息。
- 返回记录只有 `body` 和 `createdAt`，没有 ID、标题或独立游标。`createdAt` 是 UTC RFC 3339，最多六位小数。后台事务串行分配严格递增的时间，并处理同一微秒和时钟倒退。拉取的 `hasMore` 为真时继续翻页；只在消息与时间一起入库后推进客户端读到的位置。

示例返回：

```json
{"messages":[{"body":"**测试通知**","createdAt":"2026-12-14T02:16:52.123456Z"}],"hasMore":false}
```

执行测试：`python3 -m unittest discover -s tests -v`。

## 构建 Android App

- Android 8.0+；本工程使用 Android SDK 35、Java 17+ 和可匹配 AGP 8.9 的 Gradle（例如 8.11.1），可在 Android Studio 打开。
- 日常测试：`gradle :app:assembleDebug`。调试签名与正式签名不是同一个签名，不能相互覆盖更新。
- 正式构建：`gradle :app:assembleRelease -PnotifyVersionCode=1 -PnotifyVersionName=1.0.0`，然后用 Android SDK 的 `zipalign`、`apksigner` 与固定的正式密钥生成签名 APK。
- `tools/build-local.sh` 是独立命令行构建路径。输入依赖目录 `SDK_DEPS`、CommonMark JAR 的 `COMMONMARK_JAR`、固定的 `NOTIFY_KEYSTORE` 和 `NOTIFY_STOREPASS_FILE`，版本号作为参数。HTTP/2 版本还需 `OKHTTP_RUNTIME_DIR`（OkHttp 及其运行时依赖 JAR）。它生成并验证 APK，输出同时匹配的 `version.json`。私钥或密码文件放到仓库之外并做受保护的备份。

## GitHub Release

每版都上传同名的 `notify.apk` 与 `version.json`；标签与 JSON 的 `tag` 一致，例如 `v1.0.0`。JSON 包含 `versionCode`、`versionName`、`tag` 和 APK 的 SHA-256。版本号严格递增，签名私钥不得更换。

App 启动检查 `releases/latest/download/version.json`。下载使用对应标签的 APK 文件，避免“最新”在升级过程中切换到另一版。APK 会核验哈希、包名、版本及签名。系统可能要求允许从此来源安装更新，或确认安装；更新失败时当前版本继续可用；首页显示失败步骤和原因，可长按复制诊断信息。用真实设备验证从旧版到新版，并检查设置和消息是否保留。公开仓库中不要放签名私钥、密码、真实验证码或数据库。

稳定下载地址：https://github.com/robbyzhang16-a11y/notify-app/releases/latest/download/notify.apk

### Redis 队列模式

若消息由现有程序写入 Redis，改用 [Redis 队列后台](backend/redis.md)。它支持可配置的 Redis 连接和队列名，每个已验证的 App 请求只消费一条；原 SQLite 后台保留；同一文档也有 HTTP/2 实时监听的启用步骤。
