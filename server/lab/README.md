# RIDGE 联网内测

该目录用于一台已有 PostgreSQL 16、Caddy 和 systemd 的 Linux 主机。测试服务只接收内测码、会话、预览配置和私密骑行备份请求。与正式站共用 HTTPS 域名，独立前缀为 `/ridge-lab/`。客户端不跟随重定向。Caddy 原有接口继续使用原套接字，测试服务停止后此路径无法连接，不会转发到原服务。

## 从其他电脑安装

已签名的联网内测 APK 可直接安装，包名为 `cn.ridge.mtb.lab.net`，不要卸载原应用。用同一个内测码在两台设备上登录，就能在第二台设备恢复第一台的模拟记录。下载链接和内测码单独保管，不添加到仓库或问题报告中。

如果需要本地构建，使用 Android SDK 36 和 JDK 21，在仓库的 `android` 目录运行以下命令。不同电脑的调试签名通常不同，不能直接覆盖由另一把密钥签名的包。

```sh
RIDGE_DEVICE_LAB=true ./gradlew :app:assemblePreview
adb install -r app/build/outputs/apk/preview/app-preview.apk
```

不设置该变量时，预览包默认离线。联网包固定使用独立路径，不能同时指定 `RIDGE_TEST_ORIGIN`。无需短信、本机号码认证或真实定位。仅可在此环境测试模拟数据。用户可在「我的 → 测试上传与恢复」生成一条 10 分钟模拟骑行，确认备份，移除本机样本，再恢复全部报告。自动备份默认关闭，打开后只处理新生成的模拟骑行。

## 服务器边界

- `ridge-lab-db.service` 使用独立的 `ridgelabdb` 用户、数据目录 `/var/lib/ridge-labpg` 和本地套接字 `/run/ridge-lab-db/.s.PGSQL.55432`。没有 TCP 监听。库名沿用迁移脚本要求的 `ridge`，集群名为 `ridge_lab`。禁止在日常数据库连接或默认 psql 会话执行安装脚本中的 SQL。
- `ridge-lab.socket` 与 `ridge-lab.service` 只使用独立的 `/run/ridge-lab.sock`。服务账号 `ridgelabauth` 以 peer 映射连接到测试实例的 `ridge_auth`。服务启动会检查集群名、端口、数据库名和本地连接。数据库与应用均使用专用系统用户、私有网络命名空间和 CPU、内存限额。与原站共用物理资源，仍需监控磁盘和带宽。
- 使用 `go build -trimpath -tags ridgelab -o ridge-lab ./cmd/ridge-auth` 构建专用服务。常规构建不包含内测入口。对外开放前先运行 `go test -tags ridgelab ./cmd/ridge-auth -run TestLabIsolation`。安装包独立存放在 `/opt/ridge-lab/preview.apk`，由 root 管理，组为 ridgelabauth，权限 0640。有效期从该文件的修改时间起计 7 天，过期后重新下载会返回 404。下载口令与登录码必须独立随机生成。
- `bootstrap.sh` 仅适用于首次安装。把脚本和 systemd 文件置于 `lab/`，在上层存放 `deploy/`、`migrations/`、专用二进制 `ridge-lab`、`invites` 与 `install.sha`，整个安装目录应仅管理员可读。它会拒绝已有目录、用户或数据库。初始化前先核对脚本指定的集群。不会复制业务数据或读取正式服务的配置。
- 每个登录码需从 `23456789ABCDEFGHJKLMNPQRSTUVWXYZ` 中用密码学随机源选取 24 个字符。文件 `invites` 每行是四位账号标识、空格和登录码的 SHA-256 小写十六进制摘要。`install.sha` 为独立下载口令的 SHA-256。服务通过 systemd 读取 `/etc/ridge-lab/` 中的凭据。保留该目录的身份密钥，换码时保留账号标识。移除登录码仅关闭新登录，撤销已登录会话需在核对集群后单独删除对应测试账号的会话。
- 在本机套接字健康检查通过后，以管理员身份运行 `enable-route.sh`，唯一参数为 `ridge-lab.caddy` 的绝对路径。它会核对运行中配置、保留站点原件、验证候选配置、平滑重载并检查两个服务。配置不匹配时不会强行覆盖。
- 公网回归使用 `python3 lab/smoke.py <9001临时码文件> <9002临时码文件>`。两组账号专门用于自动测试。只创建并删除当前测试生成的报告。完成后停用临时凭据和会话。真实试用账号请单独分配。
- 回退时只移除站点中 `import /etc/caddy/ridge-lab.caddy` 这一行。验证并平滑重载 Caddy，确认主站健康且内测路径返回 404，再停用 `ridge-lab.socket`、`ridge-lab.service` 和 `ridge-lab-db.service`。保留独立数据目录，避免覆盖后续站点变更或误删数据。

## 2026-12-16 验收记录

0.11.1 联网内测 APK 已从纯 Git 跟踪文件构建，独立构建不使用本地配置或私有运营商 AAR。Android 268 项单元测试、11 项安装包校验测试和独立 PostgreSQL 环境的服务端测试通过。公网 HTTPS 双账号验收覆盖授权、重复上传、账号隔离、重新登录、完整报告恢复与云端删除。

在本地 Android 15 模拟器上安装了最终 APK，实测内测码登录、保存模拟骑行、手动上传、仅移除本机样本、从云端恢复以及报告和分趟显示。恢复结果为 2.80 km、10 分钟、30 m 爬升、121 个轨迹点和两趟各 5 分钟成绩。另实测关闭 Wi-Fi 和移动数据后生成新样本，界面显示「等待同步」，恢复网络并退到后台后上传完成，公网确认云端有两份报告。

安装包私有下载经过 HTTPS HEAD、分段请求、无效口令拒绝和完整文件哈希比对。交付页面在手机与电脑宽度下验证，通过本机生成的二维码下载，登录码与下载口令均在仓库外私下交付。

以上记录来自模拟器与隔离服务，尚未完成实体手机和不同厂商后台限制下的验证。当前测试环境只用于模拟骑行数据，真实 GPS 和用户导入资料留在手机。
