# 映语维护指南

Apple 客户端自 0.6.0 起使用 [本地 Vue 界面与 Swift 原生能力](../apple/README.md)。Mac、iPhone 和 iPad 共用源码，需分别构建发布。文件、媒体和学习处理在设备上运行，按需使用 iCloud 文件同步或 Mac 版本检查。管理操作使用[管理控制台](administration.md)。

以下内容适用于浏览器、Windows 和旧版在线工作区，共用 Vue 前端与 Spring Boot 服务。开发环境见 [README](../README.md)，发布与回退见 [发布说明](cloud-release.md)。

## 从哪里改起

| 变更 | 入口 | 需要保持的行为 |
| --- | --- | --- |
| 新增智能体工具 | [AgentTool](../backend/src/main/java/io/lingua/workspace/ai/AgentTool.java)、[WorkspaceAgent](../backend/src/main/java/io/lingua/workspace/ai/WorkspaceAgent.java) | 只读查询与写操作分开，已有会话的工具名可继续解析 |
| 增加文件格式 | [mediaFiles.ts](../frontend/src/app/mediaFiles.ts)、[阅读文稿模型](../frontend/src/features/reading/model.ts)、[resourceFiles.ts](../frontend/src/features/library/resourceFiles.ts) | 文件选择、拖入、粘贴一致，保留文件顺序，解释不支持的格式 |
| 调整上传与链接 | [useLibraryIntake](../frontend/src/features/library/useLibraryIntake.ts)、[上传弹窗](../frontend/src/features/library/LibraryUploadDialog.vue) | 打开时固定目标目录。桌面默认链接，只有明确上传副本才传输本地媒体 |
| 更换播放源与波形读取 | [useStudyMedia](../frontend/src/features/study/useStudyMedia.ts) | 切换资源后忽略旧请求，释放临时 URL，取消旧波形读取 |
| 修改字幕面板 | [studyLayout.ts](../frontend/src/features/study/studyLayout.ts)、[useStudyLayout](../frontend/src/features/study/useStudyLayout.ts) | 预览与实际布局共用尺寸限制，应用时保留账户其他偏好，调整布局不重建播放器 |

## 给智能体增加一种操作

1. 在 `AgentTool` 中声明工具名、展示名称、能力类别及目标类型。工具名和 `AgentPlan` 的字段会用于恢复任务，重命名时需要兼容旧数据。
2. 明确指令在 `AgentIntent` 中识别。需要模型规划时，在 `WorkspaceAgent` 中同步模型可见的工具说明和分发逻辑。模型给出的参数先经过 `AgentPlanValidator`，资源引用通过 `AgentEvidence` 核对。
3. 资源查询由 `WorkspaceResources` 处理。对批量变更，在 `WorkspaceChanges` 中验证目标、生成预览并执行。业务服务在执行时再次检查账户归属。附件正文只作为资料读取。
4. 以 `AgentToolTest`、`WorkspaceAgentRoutingTest` 为起点，覆盖命中、否定指令、无效引用、分页及只读轮次。涉及写入时补充审批、取消和恢复测试。流程示例见 [智能体说明](workspace-agent.md)。

## 如何验证

安装前端依赖后，在项目根目录运行单元测试和生产构建。后端集成测试需要可用的 Docker 环境。

```sh
(cd backend && mvn test)
(cd frontend && npm test && npm run build)
```

针对文件与播放改动，可以先在独立测试实例运行以下回归集。将 `PLAYWRIGHT_BASE_URL` 指向该实例。用例会创建测试账户和文件，勿指向正式服务。

```sh
cd frontend
npm run test:e2e -- library-paste.spec.ts reading.spec.ts workspace.spec.ts apple-clients.spec.ts \
  -g 'library pastes|desktop Finder|library keeps document|audio resources have|study overview exposes|desktop first frame|touch navigation|touch video upload'
```

桌面桥接还要在原生窗口验证。手机和平板的浏览器模拟可以检查视口、触控与旋转，原生工程改动需另做设备验证。版本提交、推送与发布约定见 [AGENTS.md](../AGENTS.md)。
