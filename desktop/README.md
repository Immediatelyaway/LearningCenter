# 映语桌面版 0.9.7

[下载压缩包](https://github.com/Immediatelyaway/LearningCenter/releases/latest)。首次打开会创建个人资料和词库，随后直接进入资料库。无需注册、配置服务器、另装 Java 或启动 Docker。退出应用时内置服务随之停止。

| 版本 | 功能 |
| --- | --- |
| 精简版（文件名含 Lite） | 最近学习、收藏、音视频资料库、字幕搜索、公共词库、学习计划、任务中心、设置与模型配置 |
| 完整版 | 上述功能，以及独立智能体、文档导入与编辑、自我检测 |

公共词库在主页的「搜索字幕」下方。两版都能用内置的 Whisper Base Q5 在本机转写语音。智能体按对白探测画面字幕，未发现时以语音为准。在线翻译、远程模型需要联网，相关内容会发送到所选服务。使用外部模型请到「设置 → AI 供应商」配置并测试。使用本机 Ollama 需要另备模型。

在资料库点「＋」，Windows 版选择「添加本地链接」，Mac 版选择「添加资源」。链接只记录音视频的位置和文件信息，播放时从原位置读取。文件移到别处后，请在学习页点「手动重新定位」，选择同名、大小一致的原文件。若需要在拔掉移动硬盘后继续使用，添加时选择「导入副本」，电脑会额外保存一份文件。Windows 版的文档也从「导入副本」进入。

桌面版的后退、前进和刷新图标放在侧栏标题旁，侧栏收起或太窄时移到左侧图标栏。模型设置在「设置 → AI 供应商」。配置了更新地址的 Windows 安装包还可在左下角账户菜单检查更新。

Windows 本地链接使用 WebView2 播放，能否直接播放取决于媒体编码和系统解码支持。Mac 本地链接的 H.264、AAC 格式 MKV 在索引可用时按需播放，支持跳转。其他编码、缺少索引或播放失败时可能需要等待兼容副本。

完整版导入 PDF 时会用原页位置校对居中、上标与图注，把定位到的插图从原页裁出并嵌入文稿。识别前会遮住已保留的图，减少图中文字混入正文。扫描页和复杂版面可在预览中对照 PDF 原页。已保存的文稿保持原样，需要重新导入原 PDF 才能补回过去丢失的图。

PDF 视觉识别单页最长等待 90 秒，超时后重试最长等待 150 秒。无需修改已有供应商的超时配置。

智能体字幕识别会过滤非对白的演唱提示。遇到格式错误会自动请求修正，补译缺失时只重试缺少的句子。仍无法补译时保留原文并标记待核对。

## 打开和备份

- macOS 14 及以上，支持 Apple 芯片和 Intel。解压后把应用放入「应用程序」。使用临时签名，尚未公证，系统可能拦截。默认链接原媒体，移动文件后可重新关联。也可以选择保存副本。
- Windows 10 / 11 x64。完整解压，保留 Service 和所有 DLL，运行 Lingua.exe。使用 WebView2 Runtime 和 .NET Framework 4.8。程序未签名，尚未在 Windows 实机验证。
- 完整版数据目录为 macOS 的 `~/Library/Application Support/Lingua Desktop` 或 Windows 的 `%LOCALAPPDATA%\Lingua Desktop`。精简版将末级目录换为 `Lingua Lite`。两版独立保存，旧网页账户和旧离线资料库不会自动迁入。请保留原环境以便查阅和导出。
- 备份前退出程序，保管好整个目录，包括数据库、媒体副本和模型密钥文件。请另外备份链接指向的源文件。不要公开备份或仅删除密钥文件。

## 构建

在仓库根目录运行，构建机需要 Node.js、Python 3、JDK 21、Maven，Mac 需要 Xcode 命令行工具和 CMake，Windows 交叉构建使用 Mono 的 mcs。首次构建需联网下载依赖。

```sh
npm --prefix frontend ci
for edition in lite full; do
  LINGUA_EDITION=$edition bash desktop/build.sh
  LINGUA_EDITION=$edition bash desktop/windows/build.sh
done
```

可选的 `LINGUA_ORIGIN` 为检查更新使用的 HTTPS 站点。复用同一轮构建的服务时，先运行以下命令，变更后端或词库后重新生成。

```sh
export LINGUA_SERVICE_DIR="$PWD/desktop/dist/service"
bash desktop/service/build.sh "$LINGUA_SERVICE_DIR"
python3 desktop/service/runtime.py desktop/dist/cache "$LINGUA_SERVICE_DIR" mac-aarch64 mac-x64 windows-x64
```

`service/build.sh` 从后端源码和桌面专用入口构建服务，生成空白 H2 资料库和词库。变更服务器表结构时同步检查 `schema.py`、`DesktopSql.java` 和已有资料库的升级兼容性。桌面入口只监听 127.0.0.1，应用通过启动管道获取临时访问凭据。精简版在前端构建和本机接口两处限制功能。

`service/smoke.py --help` 提供隔离数据目录的服务测试。Mac 窗口测试使用 `python3 desktop/smoke.py <应用路径> --full-ui`，请在测试副本上运行。

### 运行组件

[依赖清单与 SHA-256](service/runtime.json) 固定了 Temurin、[FFmpeg 与 FFprobe 构建](https://github.com/eugeneware/ffmpeg-static/releases/tag/b6.1.1)、[whisper.cpp](https://github.com/ggml-org/whisper.cpp/tree/v1.7.6) 和模型。词典来自 [ECDICT](../frontend/src/local/ECDICT-LICENSE.txt)。保留压缩包内随附的第三方许可说明。
