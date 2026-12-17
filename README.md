# RIDGE

RIDGE 是面向通勤、休闲、公路、长途和山地骑行的 Android 应用。0.11.2 内测支持 XC、Trail、Enduro、DH 和 FR 的记录与分趟。服务端使用 Go 和 PostgreSQL。

0.11.2 默认使用固定在内容下方的「简约蓝」底栏。想用悬浮玻璃底栏，可在「我的 → 设置 → 导航栏样式」选择「通透蓝」或「银灰」。在「记录」页点右上角的「历史」即可回看骑行报告。

## 在另一台电脑上测试登录和换机恢复

联网内测包名为 `cn.ridge.mtb.lab.net`，与旧应用和离线内测包并存。安装已签名的 APK 后进入「我的 → 内测登录」，使用单独交付的内测码，再点「测试上传与恢复」。同一个内测码对应同一个测试账号，不能在 GitHub 分享。

1. 点「生成模拟骑行」并确认备份。样本包含 10 分钟的公路骑行和两段成绩。它不读取手机定位。
2. 单机测试可点「移除本机模拟记录」，保留云端备份。双机测试直接在另一台手机登录同一账号即可。
3. 点「恢复全部报告」或点云端记录后选「恢复到骑行历史」。在「我的 → 骑行历史」检查里程、爬升和分段。删除云端副本是另一项独立操作。

联网内测仅向新加坡隔离环境上传生成的模拟骑行，真实 GPS 和导入文件保存在本机。此包不需要手机号认证 AAR。在有 Android SDK 36 和 JDK 21 的电脑上可运行以下命令。Windows PowerShell 可先执行 `$env:RIDGE_DEVICE_LAB="true"`，再用 `.\gradlew.bat :app:assemblePreview` 构建。

```bash
git clone --branch demo/ios-appearance https://github.com/zhangtianyi114-ui/ridge-mtb.git
cd ridge-mtb/android
RIDGE_DEVICE_LAB=true ./gradlew :app:assemblePreview
adb install -r app/build/outputs/apk/preview/app-preview.apk
```

已有本地仓库可执行 `git fetch origin`，再切换到 `demo/ios-appearance`。请使用同一签名更新已安装的内测包，不同电脑生成的调试签名通常不同。安装现成 APK 无需复制源码、私有 AAR 或签名密钥。另见[隔离服务说明](server/lab/README.md)。

## 从哪里开始

| 入口 | 操作 |
| --- | --- |
| 记录 | 游客点「直接去骑行」，选择车型和模式。首次记录需单独同意精确轨迹记录，并允许系统定位。锁屏后由前台服务继续记录。 |
| 我的 → 设置 | 可撤回精确轨迹记录授权。自动备份另行授权，默认关闭。 |
| 我的 → 骑行历史 → 轨迹备份 | 选择手动备份、开启自动备份、重试、恢复单条或全部报告、导出 GPX、删除云端副本。需要连接隔离服务并登录。 |
| 路线 → 私人路线与文件导入 | 选择 GPX 或 FIT，查看预览，再决定是否保存。单个文件上限 8 MiB、50,000 点。未提供完整时间的文件、计划路线和标明其他运动的 FIT 只作路线使用。 |
| 骑行报告 → 保存为私人路线 | 在本机收藏、跟骑、查看偏航提醒。私人路线不随骑行自动上传。 |
| 私人路线 → 投稿到公开路线 | 默认隐藏起终点周围各 300 米，可扩大到 500 米或 1 千米。查看裁剪结果，手动填写公开名称和城市，确认权利与公开范围后提交。可在「我的投稿」撤回。 |
| 我的 → 骑行分析 · Pro | 查看周报、月报、个人纪录、同路线对比和四段表现。可用系统分享面板发送不含位置的 PNG。内测期间全部免费。 |

**数据边界**　记录、照片和草稿保存在本机，退出账号后仍可见。开启自动备份后，仅处理该账号随后开始并保存的 GPS 骑行。游客、旧记录及导入活动必须手动选择。照片、私人路线和社区草稿不随报告恢复。删除本机记录与删除云端备份是两个独立操作。旧版只有轨迹的备份仍可预览和导出 GPX，无法凭空恢复分趟和用时。

## 本地构建

在项目根目录运行以下命令。使用完整 JDK 21、Android SDK 36 和 Gradle Wrapper 8.13。SDK 目录可由 ANDROID_HOME 或未跟踪的 android/local.properties 中的 sdk.dir 指定。普通离线包和正式包请按 [认证 SDK 说明](android/app/libs/README.md) 放置本地授权 AAR。FIT 依赖来自 [Garmin 官方 SDK](https://developer.garmin.com/fit/get-the-sdk)。后台任务使用 [Android WorkManager](https://developer.android.com/develop/background-work/background-tasks/persistent)。

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assemblePreview
python3 -B -m unittest discover -s tools -p 'test_check_delivery.py'
```

预览包输出到 `android/app/build/outputs/apk/preview/app-preview.apk`。默认调试包与预览包共用独立应用 ID `cn.ridge.mtb.lab`，与原应用并存，无法访问原应用的私有记录。不要卸载存有历史记录的旧应用。内测版本使用本地预览签名，禁止投放正式商店。

- 未指定 `RIDGE_TEST_ORIGIN` 且未启用联网内测开关时默认离线。可使用游客骑行、本机轨迹图、文件导入、报告与分享。账号、云端、社区和实时天气需要独立 HTTPS 测试服务。联网验证只用模拟数据。可选的 `MAPBOX_PUBLIC_TOKEN` 只放在本地配置中。
- 服务端接口、数据库与模拟器联调见 [服务端说明](server/README.md)。自定义测试地址与正式地址必须分开。联网内测包固定使用专有路径、专用套接字与独立 PostgreSQL 实例，共用现有域名的 HTTPS 入口。国内打包需要 `RIDGE_CHINA_ORIGIN` 与 `RIDGE_CHINA_STORAGE_CONFIRMED=true`，实际存储位置需人工核验。此次开发不迁移线上数据。
- 正式签名、认证、地图和天气凭据由正式构建或服务器环境提供。不要把本地配置、签名文件、密钥、骑行文件或验收数据提交到仓库。

## 三周内测

优先在一个骑行圈招募约 8 位山地、公路和休闲骑友。功能体验免费，参与体验记录另行选择。参加后仅在本机按天记录查看分析的情况，按从加入日起的三个七天区间统计有实骑的周数。用户可随时清除记录，分享反馈需要手动选择接收人。每人只计一次，以本人最终反馈为准。

建议先把持续使用定义为三周都有实际骑行，把重复查看定义为至少两个不同日期打开分析。分别统计持续使用人数、重复查看人数和明确愿按 68 元年价购买的人数。目标依次为 5、3、2 人。月价 9.9 元和年价 68 元都只用于测试意向。达到目标后再评估支付开发、渠道费用与实际服务成本。意向不等于成交。

## 正式运营前

核实大陆存储、备份及删除流程，完成敏感信息处理评估，复核地图服务资质、内容审核流程、第三方 SDK 授权与隐私告知。对照[个人信息保护法](https://www.cac.gov.cn/2021-08/20/c_1631050028355286.htm)、[工信部 APP 备案通知](https://wap.miit.gov.cn/jgsj/xgj/wjfb/art/2023/art_dd783a581c9644a4aee10afa582811db.html)和 [Open-Meteo 商业授权说明](https://open-meteo.com/en/pricing)逐项确认。正式运营前还应在不同品牌真机上验证锁屏、断网、恢复联网、账号切换和换机恢复。

尚未为本仓库指定开源许可证。公开可见不代表授予代码再分发或商用许可。
