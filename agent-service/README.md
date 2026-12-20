# 映语智能体 0.12.1

## 用户如何开始

Windows 完整版包含 Python 运行环境。打开映语，进入智能体，选择已经配置的文本模型。首次提问时 Spring 会自动启动本机服务。可用下面几种输入检查典型路径。

| 输入 | 应有行为 |
| --- | --- |
| abandon | 直接给出常用释义、搭配和例句。无需挑选功能。 |
| 为什么这里用 would | 在视频侧栏提问，按需读取当前选区、台词、相邻句和播放时间。 |
| 把它加入生词本 | 在同一聊天复用上文词条，按当前策略执行或展示待确认的修改。 |
| D:\\Videos\\English.mp4，帮我生成英文字幕 | Windows 原生窗口处理路径授权和本地链接。检查已有轨道，根据目标确定是否转写。 |
| 找出参考分低于 0.75 的台词，帮我核对 | 在指定视频读取候选台词。需要看画面时，显示送往视觉模型的时段和费用提示。改原文前展示修改前后两句。 |
| 上次识别完成了吗 | 可以在新聊天查询本人最近一条仍有对应视频的识别任务，按需要继续查进度和读结果。 |

### 从视频收藏分别出题

例如输入“帮我生成两套题（分别是第一课、第二课中收藏的词汇和台词）”。模型用一次 CREATE_PRACTICE 调用传入多项视频。Spring 核对原始要求，按视频拆成独立题组，使用与视频有来源关联的收藏单词和台词。视频标题无法唯一确定时请补充完整标题。每套默认最多抽取 10 题，未指定题型时可用认识判断补充缺少干扰选项的题目。

分套请求会先显示题源和题量，获批后在同一事务中保存。任意一套没有可用材料时，本批不会写入。每套自测都有独立的开始答题链接。重试仅恢复当前对话中尚未完成的出题请求，无法代替批准。旧版误显示的工具调用只在读取时替换提示，保留原始聊天记录。

## 原实现中影响体验的问题

原先 `WorkspaceAgent.plan` 会在调用模型前处理大量固定语句，未命中时由模型选择单个动作。多轮读取与写入分别使用专门分支。工具报错、用户改口和跨步骤引用缺少共同的结果表示。选区、邻句、播放速度和本地文件授权分别在播放器、前端与原生窗口里，仅调整系统提示词无法取得这些信息。之前桌面服务返回通用错误的问题还涉及内置数据库的任务标识读取，已在前版修复。

0.12.0 把启用了模型的对话交给独立状态图。已有导入、语音识别、帧采样、字幕校正、翻译及学习计划服务继续负责有明确顺序的工作。模型决定何时调用、是否继续或需要询问。保留旧服务给未选模型、未安装独立服务及首次连接失败的情况。图已进入业务操作后不会切回旧流程重做。

## 组件与协议

| 组件 | 职责与入口 |
| --- | --- |
| Vue | `AgentPage.vue` 发送用户提问、受限场景和参数，消费已有任务 SSE、文本增量、识别进度、结果卡片、停止和审批。播放器回执仅在对应播放器接受操作后发送。 |
| Spring Boot | `WorkspaceAgentController` 认证，`WorkspaceAgent` 复用现有业务接口，`AgentChatStore` 保管会话、附件和批准记录。`GraphExchange` 绑定用户、会话、运行、已核实资源与中断标识。 |
| 本机通信 | `AgentRuntimeClient` 通过回环 HTTP 发送 `POST /v1/step`。FastAPI 验证 Bearer、Pydantic 入参和当前中断。浏览器只与 Spring 通信。 |
| LangGraph | `lingua_agent/graph.py` 定义状态和条件边。直接回答从 decide 结束。操作经过 execute 和 verify 后，可以结束、回到模型、换工具或等待授权。审核结果按原中断标识恢复。 |
| LangChain | `model.py` 的 SpringChat 继承 BaseChatModel，组织消息、选用工具协议并计算预算。`tools.py` 使用 StructuredTool 注册 49 个工具。参数由 Pydantic 校验。 |
| 模型与业务执行 | Python 请求模型或工具时挂起。Spring 在原登录身份下完成请求，将真实结果送回图。密钥、媒体和文件访问权限保留在原服务。避免了额外的公开回调端点。 |

Spring 发送的请求都具有 user、chat 和 run。首次带 start，继续时带 expected 与 result，取消时带 cancel。返回的 kind 为 model、tool、done 等。模型请求含 messages、maxOutput 和可选 tools，工具请求含 name 和 args。回执包含 ok、text 及可选 evidence、tokens。对外可见文本与内部参数分开。模型建议无法自行批准操作。旧中断、错误用户或错误会话会得到 409。并发任务由 Spring 的会话锁、运行令牌、图的分线程存储和服务端锁隔离。

实现依据包括 [LangGraph 中断与重入规则](https://docs.langchain.com/oss/python/langgraph/interrupts)、[状态持久化](https://docs.langchain.com/oss/python/langgraph/persistence)、[SQLite 存储接口](https://reference.langchain.com/python/langgraph.checkpoint.sqlite/SqliteSaver)、[LangChain 模型](https://docs.langchain.com/oss/python/langchain/models)与[工具定义](https://docs.langchain.com/oss/python/langchain/tools)。FastAPI 使用 [lifespan](https://fastapi.tiangolo.com/advanced/events/) 管理本机 SQLite 连接。追踪使用 [OpenTelemetry Python SDK](https://opentelemetry.io/docs/languages/python/instrumentation/)。

## 记忆与隐私

- **短期对话**　Spring 取最近 18 条记录，去掉工具日志。模型最多收到 8 条先前对话、6 条最新观测和 25 个附件名称与类型。先压缩为短文本和已核实的结构化引用。超出容量时继续从最旧的条目裁剪。
- **任务工作记忆**　目标、计划、模型、历史动作、预算、已用步数、错误与待执行操作保存在 SQLite 检查点。Spring 保存业务回执、任务编号和审批。已完成或取消的图正常清理，遗留记录在启动时清理超过七天的部分。若在写入期间异常中断且无法证明结果，停止并提示核查，避免盲目重试。
- **实时环境**　视频侧栏取当前视频、选区、台词、前后文和播放时间。离开学习页后短期在前端内存保留引用，超过五分钟的快照不再提供为当前台词。视频标题和编号可供查找旧资料。SCENE 工具按需读取有效字幕。发送消息时的场景会随本次聊天保存在本地数据库。
- **长期学习记忆**　使用原有语言偏好、生词本、字幕讲解、笔记、学习记录和任务中心。通过 PREFERENCES、LIST_WORDS、SEARCH_LESSONS、SEARCH_NOTES、RECENT_VIDEOS 和 LAST_RECOGNITION 检索。不跨用户读取历史。新聊天可查本人的最近识别任务，待确认操作需回到原聊天处理。

Windows 完整版工作目录为 `%LOCALAPPDATA%\Lingua Desktop`。其中 `agent-state/checkpoints.sqlite3` 可能含对话、片段和工具结果，应按私人资料保护。检查点未单独加密。运行日志 `metrics.jsonl` 约 4 MB 轮换一次，只记追踪号、耗时、状态计数和边界名称。默认不向 LangSmith 或其他追踪平台上传。选择外部模型会按任务向该供应商发送需要的文本、图片或证据。不要把本机状态、数据库或凭据提交到仓库。

## 模型及运行设置

供应商、Base URL、API Key、模型名及视觉能力沿用映语设置。密钥由 Spring 的模型网关使用。用户可在输入框模型菜单里展开「模型参数」。温度留空遵循供应商默认值，支持 0 至 2。默认上下文 32768，每轮决策预算 65536 Token，单次输出上限 2048。极速、均衡、精细最多决策 6、10、16 次，可以分别选择更适合短问答或复杂任务的模型，参数按本机账户和模型保存。独立语音转写和视觉复核沿用原有媒体设置。

默认用文本模型，直接回答可流式显示，工具选择用带 schema 校验的单个 JSON 请求。启用原生工具后发送 OpenAI 兼容的 tools 和 parallel_tool_calls=false，逐个核验操作，回复整段显示。若供应商拒绝 tools、工具数较多或上下文过小，关闭原生工具模式。两种模式都不直接展示工具调用 JSON。配置变更从下一轮提问开始生效。

部署默认值也可通过 JVM 系统属性 `lingua.agent.steps`、`lingua.agent.tokens`、`lingua.agent.context`、`lingua.agent.output`、`lingua.agent.temperature`、`lingua.agent.native` 设置。界面覆盖相应默认值。供应商返回实际用量时优先使用，缺失时从文本和固定开销估算。限制覆盖主图决策调用，专业工作流、图片消耗和重试另行计量，不能作为费用硬上限。

## 运行、构建和回滚

Windows 完整版无需另装 Python。桌面启动器使用 `Service/agent/python/python.exe`，从父进程标准输入接收一次性凭据和父进程存活信号。首次启动会有加载时间。设置 `LINGUA_AGENT_RUNTIME=off` 并重启桌面程序可临时切回兼容路径。恢复之前先完成已有审批。常规更新应保留数据目录。

开发环境使用 Python 3.12，在仓库根目录运行下列命令。独立 Web 服务可由 Spring 拉起，或选用同一台主机上的独立进程。

```powershell
py -3.12 -m venv agent-service\.venv
$python=(Resolve-Path agent-service\.venv\Scripts\python.exe).Path
& $python -m pip install -e ".\agent-service[test]"
& $python -m pytest agent-service/tests -q
& $python agent-service/evaluate.py --out .\trial.json
$env:LINGUA_AGENT_PYTHON=$python
$env:LINGUA_AGENT_STATE=Join-Path $env:LOCALAPPDATA "Lingua Agent Dev"
# 在这个环境中启动 Spring Boot
```

独立运行时，给 Spring 和 Python 同时配置 `LINGUA_AGENT_PORT` 和 `LINGUA_AGENT_SECRET`，后者用密钥管理器生成至少 32 字符的高随机值。启动 `python -m lingua_agent --standalone`。只绑定 127.0.0.1。请使用单个服务进程和独立的状态目录。多主机或多个 worker 需要替换 SQLite、互斥及通信方式。

Windows 构建入口为 `desktop/windows/build.sh`。完整版本调用 `python3 agent-service/package_windows.py <全新目标目录>`，下载并校验 [CPython 3.12.10 嵌入式发行包](https://www.python.org/downloads/release/python-31210/)，按 requirements-win.lock 将指定版本的 x64 wheel 放进隔离搜索路径。支持 --archive 和 --wheels 指定离线文件。不要把测试数据库或个人模型配置打入应用。版本及构建号在 desktop 目录维护。

## 扩展与实验

1. 在 tools.py 创建继承 Args 的 Pydantic 参数类。定义枚举、长度、单位和范围，调用 register，名称唯一。描述中写明是否只读、所需资源及结果形式。普通业务工具可映射同名 AgentTool。
2. 在 Spring 的 dispatchGraphTool 复用已有业务服务。按用户校验资源、版本及授权，写入先生成预览或审批。提供面向用户的简短结果和结构化证据。新审批在 resumeGraphTool 处理。禁止模型传任意路径、用户编号、凭据或 shell。
3. 纯推理策略可替换 graph.py 中的 decide 或 verify。提示词、预算、原生工具接口在 model.py。字幕选择策略在 SubtitleReview，视觉抽帧在 reviewFrames。文件链接由原生桥接处理，抽音轨和保存字幕属于识别工作流，避免多次处理同一媒体。
4. 为新增场景写 pytest、evaluate.py 用例和临时资料库集成测试。若要比较不同模型，可单独指定 `python agent-service/evaluate.py --url http://127.0.0.1:11434/v1 --model 模型标识 --out trial.json`。远端仅支持 HTTPS，单独设置 LINGUA_EVAL_KEY。该入口仅使用合成输入和固定工具回执，不读取实际账户或调用实际业务写入。评分包含预设工具顺序和答案关键词，替代路线可能被判失败。

## 本次验证与边界

| 检查 | 本机结果 |
| --- | --- |
| pytest | 16 项通过。覆盖短问答、场景读取、过期、输入校验、注入隔离、预算、重复调用、取消、重启、用户和会话隔离。 |
| [固定场景结果](evaluation.json) | 8/8 通过，额外询问 0 次，图执行中位数 80.1 ms，估算总用量 70902 Token。含原先失败的单词、短语、隐式引用、已授权路径、多工具和失败恢复。 |
| desktop/service/smoke_graph.py | 使用临时数据、真实 Spring、独立 Python、H2、Whisper 及模拟模型。测试分套出题、拒绝、重试、题源隔离、两种工具协议、播放回执、校正、跨聊天识别查询、重启后审批及生词写入。 |
| desktop/service/smoke_tutor.py | 关闭独立服务测试旧路径。拒绝未授权文件、授权后识别、拒绝及批准翻译、保留时间轴均通过。 |
| 前端 | 类型检查、普通网页与 Windows 完整版生产构建成功。119 项单元测试与 4 项 Edge 场景通过，浏览器场景使用模拟 API 和原生桥接。 |

本次评测使用脚本化模型，测试的是执行与恢复，未测外部模型真实意图准确率、翻译质量或网络延迟。未使用个人 API Key，也未实测付费视觉模型。合成语音测试有漏词，Whisper 给出的文本 token 概率均值用于排序，无法检测所有漏句，不能理解为经校准的正确率。旧字幕若没有分数显示未知。按阈值查询时每页检查 100 条，返回其中最低的 8 条，必要时应继续翻页。

以上只验证了 Windows 本机和网页构建。独立服务没有随 macOS、移动端或云端发布。后续优先补充经授权的真实模型对比、多说话人及长视频测试、按任务聚合费用，以及更高并发环境的持久化。
