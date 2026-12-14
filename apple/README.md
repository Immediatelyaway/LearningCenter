# 映语 Apple 离线学习版 0.6.0

以下说明针对 v0.6.0 标签。当前 Mac 构建请参阅[桌面版说明](../desktop/README.md)。

[公开下载](https://github.com/Immediatelyaway/LearningCenter/releases/tag/v0.6.0) · 支持 macOS 14、iOS 17 和 iPadOS 17 起的系统。Mac 为本地临时签名，未经开发者签名与公证，系统可能阻止启动。移动端附件只适用于 Xcode 模拟器。真机需要自行配置签名。

## 使用

- 首次打开进入本地资料库。点加号选择本地链接、导入副本或新建文件夹。链接使用系统书签，移动源文件或更换设备后可能需要重新选择。移除链接会保留源文件。导入副本占用本机空间。
- 在 iCloud 资源中选择 iCloud 云盘中的私人目录。各设备选择相同的父目录，系统负责同步其中「映语资料库/访客」的文件。本地资源可通过更多操作或多选复制到云盘根目录。断开授权会保留云盘原件。此版本不自动同步计划、收藏、布局或播放进度。
- 点击音视频开始播放。优先选择 H.264/AAC 的 MP4 或系统支持的音频。Mac 播放 MKV 需本机安装 FFmpeg 及 FFprobe。移动端限系统解码能力。同名 SRT/VTT 需要目录读取权限。听写使用设备本地语音识别，在媒体目录写同名 SRT，需要写入权限和可用的离线语言包。文件提供商只授权单个文件时，可先导入副本再听写。
- 学习计划保留日历、活动统计、子计划和路线画布。选择计划中的资源可播放，关闭播放器后刷新进度。公共词库支持拼写、词形、中文释义、分类、朗读和本机收藏。设置可调整字号、主题、列表密度、词条发音与字幕优先语言，无需模型密钥。
- 独立安装包只提供以上功能。旧站保留供导出，文档、自测、独立智能体及账号界面不在本次 Apple 版中。沿用 0.5 的访客音视频目录，不自动合并已有账号文件、旧版任务或词卡。此版本未启用 Apple 登录。

## 构建

准备 Xcode 26、Node 22，仓库根目录执行以下命令。

```sh
npm --prefix frontend ci
npm --prefix frontend run typecheck
npm --prefix frontend test
npm --prefix frontend run build:apple
node frontend/tests/local-release.mjs
bash apple/tests/run.sh
bash desktop/build.sh
bash mobile/build.sh
```

浏览器测试需要 Playwright Chromium 或使用 CHANNEL=chrome 选择已装的 Chrome。Mac 和移动构建脚本分别调用 build:apple，请依次运行。直接在 Xcode 打开 mobile/Lingua.xcodeproj 前先构建前端资源，之后每次修改 Web 组件都要重新运行 build:apple。模拟器与未签名设备构建位于 mobile/dist/Build/Products 下。可在 mobile/Signing.local.xcconfig 配置自己的 DEVELOPMENT_TEAM、PRODUCT_BUNDLE_IDENTIFIER，在 Xcode 选择真机运行。Mac 构建时如设置 LINGUA_ORIGIN，将用于菜单中的手动版本检查。学习功能无需配置服务。

## 运行边界

- frontend/vite.apple.ts 打包本地 HTML、样式及单个经典脚本。frontend/src/local/main.ts 仅注册公开页面。复用库列表、计划和词典组件，采用内存路由。打包资源禁止联网请求。旧网页入口独立构建。
- frontend/src/local/runtime.ts 在启动前接管共享组件的数据接口，未实现的操作直接报错。计划与词库查询在设备上执行。序列化写入通过 Swift 原子替换工作区文件并检查修订号，路线位置及标注使用本机 WebKit 存储。
- LocalBridge.swift 只接收安装包主页面的指定操作。LocalCatalog.swift 管理文件索引和书签。Web 层持有资源标识与小图，原文件保留在 Swift 一侧。播放器使用 AVFoundation。0.5 原生文档及智能体界面源码保留，未编入离线发行包。
- [ECDICT](https://github.com/skywind3000/ECDICT/tree/39cfb9672c0906b63569e0453c2e6abfb9ab182a) 词条按词频与已有标签选取，共 21,762 条。见 [MIT 许可](../frontend/src/local/ECDICT-LICENSE.txt)。可使用 python3 scripts/build-offline-lexicon.py /path/to/ecdict.csv 重建数据。标签采用上游分类，不代表完整官方考试范围。
