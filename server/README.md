# RIDGE 服务端

当前版本已接入两种登录方式、逐小时天气、[骑友圈](骑友圈.md)、车队和私密轨迹备份。源码、进程、数据库和运行身份独立于旧岭迹。旧账号、帖子、照片和轨迹均未导入。本机动态与公开目录、骑友圈各自独立。

## 公开只读目录

服务根地址按构建环境独立配置。仅接受 GET 和 HEAD。列表默认每页 20 条，通过 `limit` 选择 1 至 30 条。下一页沿用响应的 `nextCursor` 作为 `cursor`，值为 null 表示没有下一页。ID 是十进制字符串，长度按 PostgreSQL bigint 支持。发布时间为带时区的 RFC 3339 格式。

| 路径 | 返回内容 |
| --- | --- |
| `/health` | 服务名称及存活状态 |
| `/v1/trails` | 已发布路线的 id、name、city、difficulty、distanceM、ascentM、publishedAt |
| `/v1/trails/{id}` | 路线摘要及 description |
| `/v1/community/posts` | 已发布动态的 id、author、title、preview、trailId、publishedAt |
| `/v1/community/posts/{id}` | 完整正文使用 body 字段 |
| `/readyz` | 仅本机套接字可用，检查数据库连接与视图权限 |

空列表返回 `{"items":[],"nextCursor":null}`。客户端可用 If-None-Match 取回 304。无效参数返回 400，缺失或未发布的详情返回 404，写请求返回 405，过载返回 503 并提示 2 秒后重试。默认首页在进程中缓存 8 秒，公开响应在客户端可缓存 5 秒，撤回显示可能延迟约 13 秒。不要把个人数据加入这些公开响应。

## 本地验证

Go 模块声明最低版本 1.26。独立集成测试需要 Go、C 编译器以及 PostgreSQL 16 的 initdb、pg_ctl、psql 加入 PATH，使用普通 Linux 用户运行。脚本创建独立且仅本机 Unix 套接字可见的临时集群，验证目录后才写入合成数据，退出时移除这次测试创建的临时目录。

```bash
go mod verify
bash tests/isolated.sh
CGO_ENABLED=0 go build -trimpath -buildvcs=false -ldflags="-s -w" -o /tmp/ridge-api .
```

## 运行与资源

- 运行目录为 `/opt/ridge/current`，当前发布为 `20261214-02`。应用由 `ridge-api.socket` 和 `ridge-api.service` 启动。Caddy 经 `/run/ridge-api.sock` 转发，应用没有单独的 TCP 监听端口。
- 新库为 `ridge`。运行用户 `ridge_api` 通过本机 PostgreSQL peer 认证，只能读取两个公开视图。所有者 `ridge_owner` 禁止登录。应用连接池最多 6 个连接，角色连接上限 8。进程最多同时处理 24 个业务请求，内存软阈值 112 MiB，硬上限 160 MiB。
- `deploy/01-bootstrap.sql` 仅适用于首次建库。之后使用新迁移。发布文件放入全新的 release 目录，校验哈希并验证单元和 Caddy 配置，再切换 current 软链接。避免直接覆盖共享的 Caddyfile。保留 Git 站点、登录保护和管理套接字。
- 每日北京时间 04:10 至 04:12 由 `ridge-backup.timer` 生成本机备份到 `/var/backups/ridge`，成功后保留约 14 天。首次已将空库恢复至临时库并比对结构及访问权限。还需要配置独立于本机的备份，并在有业务数据后再次演练。
- 只读检查可使用下列命令。

```bash
systemctl is-active ridge-api.socket ridge-api.service postgresql@16-main caddy aws-forgejo
sudo curl --fail --silent --show-error --unix-socket /run/ridge-api.sock http://localhost/readyz
curl --fail --silent --show-error https://trails.maplezhang.top/health
systemctl list-timers ridge-backup.timer
sudo journalctl -u ridge-api.service --since '1 hour ago' --no-pager
```

## 0.6.0 账号功能

以下 POST 接口沿用现有登录会话。账号由会话确定。登录不会把本机图文、位置或骑行记录自动发到线上。

| 路径 | 用途 | 请求体上限 |
| --- | --- | --- |
| `/v1/community/club` | 文字动态、消息、评论、点赞、举报和删除 | 16 KB |
| `/v1/community/photo` | 带照片的文字动态，按需取缩略图或原帖图 | 2 MB |
| `/v1/community/teams` | 查找、创建、加入和退出车队，队员名单、约骑和报名 | 16 KB |
| `/v1/rides/backup` | 兼容旧版轨迹列表、备份、取回和删除 | 2 MiB |
| `/v2/rides/backup` | 私密完整报告的列表、备份、恢复和删除 | 2 MiB |
| `/v1/community/route-submissions` | 裁剪后的路线投稿、个人列表和撤回 | 256 KiB |

队名、地区和简介对登录用户可见，队员和约骑详情只对队友开放。退出车队前若是最后一名成员，需确认解散。不会实时共享队员位置。

## 0.11.0 内测接口

现有环境如已执行 01 至 12，在隔离库按顺序应用 `deploy/13-reports.sql` 和 `deploy/14-submissions.sql`。迁移完成后再启动对应版本的公开目录、认证服务与管理后台。反向代理需将上表中的两个新 POST 路径精确转到 ridge-auth，覆盖客户端传入的 X-Ridge-Peer，设置与应用一致的请求体限制。不要记录正文、轨迹、会话令牌或具体位置。管理入口保持仅本机访问。本文没有执行线上迁移。

### 私密报告

- `put` 携带 confirmed、稳定 UUID recordId、RGT1 轨迹 packet、报告 report 和两份摘要 sha256、reportSha256。二进制字段使用 Base64，摘要为原始字节的 SHA-256 小写十六进制。服务端从会话确定账号。报告字段按白名单接收，最多 256 KiB。重复请求沿用同一备份。同一编号对应不同轨迹，或相同轨迹对应不同报告时返回 409，保留原件。
- `list` 只传摘要，`get` 按备份 id 返回数据。旧版缺少 report 的轨迹支持预览、GPX 导出和删除。保留原始报告的设备可主动重新备份同一轨迹以补齐报告。每账号上限 32 条、总计 16 MiB，单条至多 50,000 点。未做端到端加密。
- `delete` 需传 id、confirmed。云端删除与清理手机记录分开。客户端先保存本机，再调度需要联网的工作。临时故障指数退避，反复失败后可手动重试。切换账号、退出、撤回自动备份会取消等待任务并使旧授权失效。照片、私人路线库、图文草稿不进入报告。
- 既有新加坡服务不作为国内内测地址。国内正式运营需独立核验存储、备份、删除及灾难恢复，不能仅凭域名判断数据位置。

### 路线审核

`submit` 接受 confirmed、clientId、name、city、category、difficulty 和 points。类型为 road、greenway、mountain 或 tour，难度 1 至 5。points 为 2 至 5,000 个整数坐标对，顺序为纬度、经度，单位百万分之一度。只上传用户看到的裁剪副本。客户端不附加原始路线名称、海拔、设备、时间或骑行 id。重复提交沿用同一 clientId。每人同时最多 10 个待审项目。用户可用 `list` 和 before 分页，或用 `withdraw`、id 和 confirmed 撤回。

本机管理端通过 `GET /admin/route-submissions?offset=0` 读取审核队列，每页 10 条。POST 同一路径，用 id、confirmed 和 action 执行 publish、return 或 withdraw，退回需填写 reason。待审内容不进入公开目录。审核通过后在公开路线列表显示 category，详情增加裁剪后的 points，不提供爬升实测值。撤回时删除投稿点并下架公开副本，已有的第三方副本无法收回。公开列表沿用上文的短时缓存。

## Android 和服务端联合验证

在已具备 Go 工具链、adb、Android SDK 和本地 `postgres:17-alpine` 镜像的开发机上使用。Docker 脚本禁止拉取镜像，数据库只监听临时 Unix 套接字，运行于无网络的容器，退出即清理。单独测试服务端可在 server 目录运行 `bash tests/docker.sh -race`。非 Docker 环境沿用 `tests/isolated.sh`。

以下命令从仓库根目录执行。请选择无真实数据、未登录、无未完成骑行的专用 Android 模拟器，替换序列号。测试会暂时关闭该模拟器的 Wi-Fi 和移动数据，再恢复两者。需要初始两者均开启。测试包与预览包共用内测应用 ID。

```bash
export RIDGE_ANDROID_TEST_SERIAL=emulator-5582
cd android
RIDGE_TEST_ORIGIN=https://127.0.0.1:19463 ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb -s "$RIDGE_ANDROID_TEST_SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk
adb -s "$RIDGE_ANDROID_TEST_SERIAL" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
cd ../server
bash tests/docker.sh -race -timeout 5m
```

TestAndroidLoopback 只在指定模拟器时启用。Go 测试启动临时 HTTPS 服务并创建两个虚构会话。测试进程只信任本次测试证书，通过 adb reverse 连接本机，完成后撤销映射。验证内容包括旧表升级、重复导入、断网保存、恢复联网后首次返回 503、WorkManager 重试、重复上传、单条与批量恢复、切换账号、删除、图文发送与草稿恢复。内测 APK 不包含测试账号、服务端密钥或测试证书。
