# ClockLauncher Exporter

可选的只读心跳汇总器。ClockLauncher 的时钟、本机指标和离线模板不需要它。适用于 Linux（含手机上的 Ubuntu / proot）；使用 Go 1.22+ 标准库，无第三方模块、数据库或云端依赖。

**数据由各服务主动写入。** Exporter 只读明确指定的心跳目录和自身配对状态，不探测端口、不枚举进程、不连接被监控服务，也不接受网络写入、命令或管理请求。服务没发布过心跳时不会凭空出现在列表里。心跳过期不等于已经确认服务崩溃。

## 快速开始

在本目录执行，使用专用的私有目录，而非 Android 共享存储。`-input` 必须存在，`-state` 首次运行可自动创建。

```sh
go test ./...
go build -o clocklauncher-exporter .
base="$HOME/.local/share/clocklauncher-exporter"
mkdir -p -m 700 "$base/heartbeats"
./clocklauncher-exporter -input "$base/heartbeats" -state "$base/state"
```

在手机 Termux 的 Linux 容器内使用宿主的 Android Go 工具链时，可在编译和测试前执行 `export GOOS=linux CGO_ENABLED=0`。默认只监听 `127.0.0.1:18763`，在同一手机内使用。`Ctrl+C` 结束。无需 root 或 ADB。

- 首次运行自动生成 ECDSA P-256 自签名证书（IP SAN，有效期两年）和独立随机 32 字节令牌。私有目录权限 `0700`，`identity.json`、`pair.json` 权限 `0600`。必须使用支持这些权限的本地文件系统。
- **只通过可信本地渠道把 `state/pair.json` 交给手机。** 其中 `url` 为完整指标地址，`sha256` 为证书 DER 的 SHA-256 小写 64 位十六进制，`token` 为 64 位小写十六进制。令牌不是一次性口令；请勿截图、打印、提交到仓库、放进看板或公开静态目录。不要导出 `identity.json`，其中包含 TLS 私钥。清理导入产生的中转副本。
- 若手机和服务不在同一台机器，仅在可信私网显式传入 `-listen 192.168.1.20:18763`（替换为服务器自身的 RFC 1918 IPv4），按需限制来源。不能使用 `0.0.0.0`、主机名、公网地址或通配监听。私网模式并不自动限制客户端来源。不要映射到公网。
- 正常重启沿用同一份身份。更换 IP、证书到期或令牌泄露时，先停止旧实例，指定全新的空 `-state` 目录并重新配对。只改端口需重新导入配对地址。不要并发运行多个实例共享同一个状态目录。

## 试发心跳

保持上面的前台进程，在另一个终端进入相同源码目录并执行：

```sh
sh examples/heartbeat.sh "$HOME/.local/share/clocklauncher-exporter/heartbeats" 3
```

示例任务会每 10 秒写一次 `demo.json`，总共三次；期间可看到 `completed` 增长，最后一次更新超过 60 秒后变为 `stale`。示例不注册自启动、不接触其他服务，需 GNU `mktemp`、`mv` 和 POSIX shell。真实集成时由服务在自己的业务循环中更新心跳，不要用独立定时脚本无条件报告服务健康。

每个服务一个 `<id>.json`，使用 UTF-8，先写同目录临时文件，再原子重命名。示例 `web.json`：

```json
{
  "id": "web",
  "name": "Web",
  "status": "healthy",
  "updatedAt": 1798700000,
  "uptimeSeconds": 240,
  "metrics": {"cpuPercent": 12.5, "memoryBytes": 268435456}
}
```

- `id` 必须和文件名主体完全相同，`exporter` 保留。标识符与指标名匹配 `[A-Za-z][A-Za-z0-9_-]{0,31}`。`name` 为 1–40 个字符，不接受控制字符。
- `status` 允许 `healthy`、`degraded`、`down`、`unknown`、`stale`。`updatedAt` 必须是正整数 Unix 秒，发布时请替换示例时间。超过 `-stale 60s`（可设为其他正整数秒，例如 `2m`）标记过期，超过服务器时间 30 秒的未来数据忽略。`uptimeSeconds` 可选，必须非负整数。
- `metrics` 可省略，最多 16 个有限数值，绝对值不超过 2⁵³−1。不要写入密钥、用户输入、日志和私人数据。建议用 `cpuPercent`（百分数）、`memoryBytes`（字节）等自描述字段，不提供的指标请省略，不要用零填充。
- 目录必须专用且只由受信任的发布者写入。只读顶层、单链接普通文件；忽略软链接、管道、超过 4096 字节、格式无效、未知字段或重复字段的心跳。不会修改或删除心跳。删除文件意味着移除该服务；保留过期文件可展示最后更新时间。

## 接口与边界

仅支持 TLS 1.2+ `GET /v1/metrics`，无查询参数、无请求体。客户端验证配对证书指纹和 IP 后再发送 `Authorization: Bearer <token>`。不得关闭证书校验或在命令行中填写真实令牌。固定结构：

```json
{
  "schemaVersion": 1,
  "generatedAt": 1798700000,
  "services": [
    {"id":"exporter","name":"Exporter","status":"healthy","updatedAt":1798700000,"uptimeSeconds":45,"metrics":{"heapBytes":1835008}},
    {"id":"web","name":"Web","status":"healthy","updatedAt":1798700000,"uptimeSeconds":240,"metrics":{"cpuPercent":12.5,"memoryBytes":268435456}}
  ]
}
```

`generatedAt` 和 `updatedAt` 都是 Unix 秒。首项始终为 Exporter 自身，`heapBytes` 是 Go 已分配堆，不是进程 RSS；其余按文件名字典序排列。按需生成、最多复用 1 秒。无效令牌返回 `401`；目录被替换、不可用、超过 256 个目录项、超过 31 个有效外部服务或总响应超过 64 KiB 时返回 `503`，避免截断数据造成误判。请求失败应视为监控数据不可用，而不是所有服务都已停机。
