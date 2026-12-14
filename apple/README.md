# 映语 Apple 客户端

macOS 14、iOS 17 和 iPadOS 17 起使用同一套 SwiftUI 源码。应用启动进入本机访客资料库，无需 Docker、局域网连接码或网页服务器。Mac 和平板保留窄导航栏，手机使用底部六个入口。

## 使用

- 在「本地资源」点加号导入文件或创建文件夹、Markdown 文稿。导入会复制文件，大视频需要预留空间。不会扫描旧站账户、自动关联旧链接或自动同步到云盘。
- 在「iCloud 资源」选择 iCloud 云盘中的文件夹，在各设备上选择同一父目录并使用同一身份。系统负责传输。映语使用其中的「映语资料库」目录，访客和各登录账号有独立子目录。在「本地资源」中可用更多菜单或多选复制到云盘根目录。反向复制会保留云端原件。断开目录只移除当前设备的授权记录。
- 本机访客可离线使用。配置了服务地址的版本可手动登录原映语账号，访问同名身份下的本地文件。重启后默认进入访客，账号目录需要重新登录。不同的用户目录用于分类，不是加密保险箱。系统用户以及 iCloud 共享文件夹的成员可能直接打开文件，请选择私人目录。
- 文稿编辑支持 UTF-8 文本、Markdown、SRT、VTT、CSV，大小低于 8 MB。PDF 原页阅读，其他格式交给系统预览。播放器加载同名 SRT / VTT。设备支持时可使用本机听写生成 SRT，不会覆盖已有字幕。Mac 播放 MKV 需要本机 FFmpeg，移动端受系统编码支持限制。
- 学习助手可摘录文本开头或最近的字幕并保存为同目录 Markdown 笔记。支持 Apple Intelligence 且已下载模型的系统 26 或更新版本可以使用设备端问答，不会改用远程推理。学习任务、词卡、自测和播放位置保存在设备上。目前只有文件和同目录笔记、字幕跟随云盘。旧站的路线图、自测生成、全局搜索、富文本编辑和服务端智能体工具尚未完整迁移。
- 旧资料仍在原站，导出后手动导入。Windows 继续使用旧站。管理端只能管理账号、版本公告和审计，不能浏览个人设备或 iCloud 云盘。停用账号阻止后续登录和服务端请求，不会远程清除设备文件或禁用本机访客。

## 开发与验证

使用 Xcode 26 或更新版本。运行 bash apple/tests/run.sh 进行临时目录读写与字幕回归。bash desktop/build.sh 生成 Mac 通用测试包。bash mobile/build.sh 分别构建模拟器和设备架构，不签名。可在运行构建命令前设置 LINGUA_ORIGIN 为已有账号服务的 HTTPS 源站，留空时只用访客。Mac 可通过应用菜单主动检查版本。

iCloud 使用系统文件选择器、目录书签和 NSFileCoordinator，不需要自建 CloudKit 容器或服务端 iCloud 凭据。请用同一 Apple 账号登录两台真机验证同步，确认文件完整下载后再修改。可先用小文件验证双向复制、同名保护、断开重连及冲突提示。

## 配置 Apple 登录

1. 在 Apple Developer 注册自己的应用标识并启用 Sign in with Apple。需要跨平台关联同一身份时将两个 App ID 正确分组。为两个应用生成匹配的签名配置。此操作与 iCloud 云盘目录授权分开。
2. iOS 用自己的团队和 Bundle ID，在 mobile/Signing.local.xcconfig 设置 DEVELOPMENT_TEAM、PRODUCT_BUNDLE_IDENTIFIER、CODE_SIGN_ENTITLEMENTS = Lingua.entitlements 和 SWIFT_ACTIVE_COMPILATION_CONDITIONS = $(inherited) LINGUA_APPLE_SIGN_IN。在 Xcode 中设置 LINGUA_ACCOUNT_ORIGIN 为账号服务 HTTPS 源站。使用 Xcode 的真机签名流程。
3. Mac 签名构建需提供 LINGUA_SIGN_IDENTITY、LINGUA_PROFILE、LINGUA_SIGN_ENTITLEMENTS 和 LINGUA_ORIGIN。使用匹配的应用标识、团队和 com.apple.developer.applesignin 权限。不要提交签名资产。正式分发还需公证。
4. 账号服务中设置 APPLE_CLIENT_IDS 为签名应用的实际 audience 列表，逗号分隔，不含空格。默认关闭。Apple 账号首次登录新建独立用户，不以邮箱自动合并既有账号。服务端仅使用一次性挑战和 Apple 公钥验证令牌，未实现已有账号绑定、Apple 长期刷新授权或远程撤销接口。
