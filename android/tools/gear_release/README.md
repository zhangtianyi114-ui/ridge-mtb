# 国内 Android 商店版装备手册

该工具只读预览版的 `app/src/main/assets/gear/index.html`，离线生成商店版装备页。只需 Python 3 和标准库，无需联网、Android SDK 或 APK 签名。工具不会改写预览版、运行 Gradle 或操作手机。

## 生成并接入

在 `RIDGE-Android` 根目录执行以下命令。

```bash
python3 -B tools/gear_release/generate.py --out /tmp/ridge-gear-store/assets
```

输出仅含 `gear/index.html`。首次生成时指定不存在的目录或空目录。再次生成时只接收原样的专用目录，前一次生成的页面必须带有可校验的末尾标记。其他文件、手改页面、路径中的符号链接、上级目录跳转或 `app/src` 下的路径都会被拒绝。源页面锚点、分类或资源格式变化时先更新脚本并复测。末尾校验用于识别误改，不提供签名或真实性保证。

商店渠道单独合并资源时，按以下顺序接入。

1. 以预览版 `index.html`、本目录的 `generate.py`、`parts.js` 和 `store.css` 作为生成任务输入，专用输出放在构建目录。输出不可与其他资产共用目录。
2. 从商店包排除原始 `assets/gear/**`（含前叉手册、序列号页图和厂商照片）及 `assets/gear-sources.json`。合并生成结果，确保包内只有 `assets/gear/index.html`。覆盖同名索引不足以排除原有图片。请勿把工具、测试或截图作为资产目录。
3. 单独复核 `assets/credits.txt` 中“首次引导与装备手册”一节，去掉已失效的图片说明和文件索引，保留实际仍在使用的引导素材及其他必要署名。引导页、路线图、天气素材不属于本脚本的处理范围。
4. 保留 WebView 地址 `https://appassets.androidplatform.net/gear/index.html?<主题>` 和既有本地存储，保证手势返回、车库照片、收藏与整车方案可继续使用。厂商资料链接由用户主动点击，在系统浏览器中打开。预览包沿用原始资源。

如已有待验的商店 APK，可只读核对其装备目录及页面字节。此项检查独立于整包签名及渠道校验。

```bash
python3 -B tools/gear_release/verify_apk.py /path/to/store.apk
```

## 验证

```bash
python3 -B -m unittest discover -s tools/gear_release -p 'test_*.py' -v
GEAR_BROWSER=/usr/bin/microsoft-edge node tools/gear_release/store.test.cjs
```

交互测试需要 Node.js、可解析的 `playwright-core` 和 Chromium 系浏览器。若模块位于全局目录，可通过 `NODE_PATH` 指定。可选 `GEAR_SHOTS` 为截图目录。测试仅在本工具目录下创建临时装备页，结束时清理。测试使用本地响应模拟 WebView 域名，拦截并检查所有额外页面请求，不访问厂商站点。[proof](proof) 中为设备宽度下的浏览器回归截图。

## 功能边界

- 型号、年款、零件号、已收录的规格和厂商外链保留。搜 V10 可查看参考车型及官网入口。目录与筛选、对比、收藏、选配和本机照片不依赖网络。
- 新增的部件矢量图按类别展示。整车选配图依原有绘图规则响应更改，主要用于预览外观。图示不代表具体商品实拍，也不能验证机械适配。无法确定类别时显示资料图标。
- 三拓前叉手册、序列号说明和禧玛诺资料只保留章节索引或官网链接。部分浏览器可能忽略 PDF 页码，入口保留了页码提示。链接是否可达、厂商数据可用范围和版本时效需在提审前另核实。
- 原始车库与方案键分别为 `ridge.workshop.photo.v2`、`ridge.workshop.bike.v1`、`ridge.workshop.build.v1`。本页没有上传和自动远程取图逻辑。
