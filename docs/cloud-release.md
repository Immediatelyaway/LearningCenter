# 映语发布

用 macOS 构建，需 Xcode 命令行工具、Node 22、Mono mcs、Python 3、curl、zip，先在 frontend 执行 npm ci。运行 `bash scripts/release.sh --local` 生成本机服务版和下载文件，再按原 Compose 流程部署。本机版只连接本机服务。首次 Windows 构建会校验 NuGet 组件的 SHA-256。Mac 使用本机临时签名，Windows 为未签名的 WebView2 x64 客户端。两端默认使用本机服务。带 HTTPS 源站的桌面包可手动切换到该工作区。更新检查使用所选服务。网页资源按 release.json 独立更新。

## 云端

使用专用 Linux 主机、Docker Compose、可用的 80/443 端口、解析到主机的域名和已验证主机指纹的 SSH 别名。在主机上单独创建权限 600 的 ~/.lingua.env，按 deploy/.env.example 设置独立强随机 DB_PASSWORD、DB_ROOT_PASSWORD 和 AI_ENCRYPTION_KEY，设置 WEB_PORT 为未使用的回环端口。保留密钥备份。上线前核定访问范围、注册策略、存储与备份。Caddy 提供 HTTPS，数据库和 Redis 留在内部网络。

```sh
LINGUA_SSH=your-host LINGUA_ORIGIN=https://your-domain.example bash scripts/release.sh --cloud
```

云版安装包提供指定 HTTPS 站点作为可选工作区。脚本按发布 ID 保留构建目录，固定 Compose 项目名复用远端卷，并校验 release.json、CSRF 及安装包。数据库结构变更前先备份。失败后按迁移兼容性选择旧版构建目录或恢复备份，勿删除卷。

## 首次迁移

云发布不迁移用户。单独核对指定账户、文档、计划、字幕、学习数据、收藏、对话、资源和关联表。排除其他账户、回收站、会话、本机密钥和媒体源文件。保留本地文件标识和原名大小，其他设备自行关联。模型凭据可在新服务重配。迁移前需核对范围，迁移后比对数量、媒体校验值、登录和播放，保留本机副本。

### 已有 HTTPS 网关的共享主机

现有 80 和 443 端口由独立网关管理，禁止用上面的专用主机流程抢占。设置 LINGUA_ORIGIN 后，使用同一地址构建 macOS 和 Windows 包到 LINGUA_PACKAGE_DIR。以已验证的后端可执行 JAR 和 frontend/dist 执行以下步骤，输出目录必须是新目录。

```sh
bash scripts/package-shared.sh "$JAR" "$RELEASE_DIR"
```

默认 HTTPS 端口采用现有网关转发至 127.0.0.1:3000，切换前确认原应用可下线。若使用独立高端口，在远程环境文件中指定只含 fullchain.pem 和 privkey.pem 的 LINGUA_TLS_DIR，证书续期后需重载映语 Nginx。只同步生成目录至远程私有发布目录，进入该目录后运行以下命令。先核对端口、环境文件和项目卷，再执行 up。

```sh
docker compose --env-file "$HOME/.lingua.env" --env-file ports.env -p lingua-cloud -f deploy/compose.yaml -f deploy/shared-host.yaml config -q
docker compose --env-file "$HOME/.lingua.env" --env-file ports.env -p lingua-cloud -f deploy/compose.yaml -f deploy/shared-host.yaml up -d --build --wait
```

从外网验证 HTTPS、release.json、/api/v1/auth/csrf 和 /downloads/ 下两份 ZIP 的 SHA-256。网关、证书续期服务与原业务服务独立，保留网关及续期服务。


实际部署地址、SSH 指纹、版本目录和网关配置仅记录在本机的 `docs/cloud-release.local.md`。新环境需要自行配置发布目标。
