# RIDGE 服务端

当前版本已接入两种登录方式、逐小时天气、[骑友圈](骑友圈.md)、车队和私密轨迹备份。源码、进程、数据库和运行身份独立于旧岭迹。旧账号、帖子、照片和轨迹均未导入。本机动态与公开目录、骑友圈各自独立。

## 公开只读目录

基础地址为 `https://trails.maplezhang.top`。仅接受 GET 和 HEAD。列表默认每页 20 条，通过 `limit` 选择 1 至 30 条。下一页沿用响应的 `nextCursor` 作为 `cursor`，值为 null 表示没有下一页。ID 是十进制字符串，长度按 PostgreSQL bigint 支持。发布时间为带时区的 RFC 3339 格式。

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

Go 模块声明最低版本 1.26，本次构建使用 Go 1.27.5、pgx 5.13.0。独立集成测试需要 Go、C 编译器以及 PostgreSQL 16 的 initdb、pg_ctl、psql 加入 PATH，使用普通 Linux 用户运行。脚本创建独立且仅本机 Unix 套接字可见的临时集群，验证目录后才写入合成数据，退出时移除这次测试创建的临时目录。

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
| `/v1/community/photo` | 带一张照片的文字动态，按需取缩略图或原帖图 | 2 MB |
| `/v1/community/teams` | 查找、创建、加入和退出车队，队员名单、约骑和报名 | 16 KB |
| `/v1/rides/backup` | 个人轨迹的列表、单条备份、取回和删除 | 2 MB |

队名、地区和简介对登录用户可见，队员和约骑详情只对队友开放。退出车队前若是最后一名成员，需确认解散。不会实时共享队员位置。

轨迹备份只接收用户主动确认的已保存 GPS 记录。每账号最多 32 条、合计 16 MiB，每条最多 5 万点。相同内容去重。取回后可查看轨迹或保存为 GPX，不能直接恢复照片、分趟或本机历史。数据存放于新加坡，按账号隔离，未做端到端加密。

在旧库上升级时，依次核对 deploy 下的 05、06、07 增量脚本、请求体限制和对应的 ridge-auth 版本。2026 年 12 月 15 日已完成这次升级。测试用 `bash tests/isolated.sh` 创建隔离库，禁止把演示内容写入生产环境。
