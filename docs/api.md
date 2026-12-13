# API 与数据约定

REST API 以 `/api/v1` 为前缀。JSON 成功响应为 `{"data":…}`，错误为 `{"code":"…","message":"…","requestId":"…","fieldErrors":{}}`。资源 ID 为字符串，字幕时间、视频时长与定位是整数毫秒。列表分页从 1 开始。文件下载、HTTP Range、SSE 及 204 响应使用各自的传输格式。

## 会话

先读 `GET /auth/csrf`，将返回的 token 放入指定请求头。注册或登录后会话 ID 和 CSRF token 会更新，下一次写操作前重新获取 token。浏览器通过 HttpOnly Cookie 携带会话。用户资源通过当前认证 ID 过滤。

`GET /auth/capabilities` 提供邮件功能的配置状态。改邮箱时向已认证的 `/users/me/email/request` 提交新地址和当前密码，再用 `/users/me/email/confirm` 一次性核验新邮箱。找回密码用 `/auth/password-reset/request` 和 `/auth/password-reset/confirm`。

## 阅读文档

所有文档接口均按当前用户隔离。文档由前端解析，服务端接收 JSON，不接收原文件或本地路径。

- `GET /documents` 按最近修改时间降序返回摘要数组，包含 `id`、`title`、`format`、`revision`、`updatedAt` 和 `folderId`（空值表示根目录）。`GET /documents/{id}` 另返回 `content`。
- `POST /documents` 接收 `title`、`format`、`content` 和可选的 `folderId`。指定目录须属于当前用户且未移入回收站。成功返回 201。来源类型可为 `DOCX`、`PDF`、`MD`、`TXT` 或 `BLANK`。标题为 1 至 240 个字符的单行文本。
- `PUT /documents/{id}` 接收 `title`、`revision` 和整份 `content`。版本冲突返回 409 和 `DOCUMENT_REVISION_CONFLICT`，前端可另存副本或重新加载。创建、更新时可传 `?summary=true` 省略响应正文。删除使用 `DELETE /documents/{id}`，成功返回 204。
- `content` 包含 `version: 1`、ProseMirror 格式的 `doc`、批注和笔记 `notes`、本文收藏引用 `words`、逐段译文 `translations`，合计上限 16 MiB。内嵌图片限 PNG、JPEG、GIF 和 WebP 数据地址。正文、收藏引用和笔记锚点以文档位置关联，显示译文还需匹配对应原文。选段译文使用可选的 `selection` 对象保存稳定的 `id` 及 ProseMirror 的 `from`、`to`，整段译文沿用 `pos`。编辑后前端映射锚点，只渲染仍与原文一致的译文。
- `POST /documents/{id}/assist` 校验文档归属，使用请求中明确提供的文字和当前用户的模型配置。可指定 `modelId`。操作 `action` 为 `SUMMARY`、`ASK` 或 `ANNOTATE` 时传入 `text`（单次最多 12 万字符），提问另传 `question`（最多 2,000 字符），返回 `text`。翻译用 `TRANSLATE`，传入 `sourceLanguage`、`targetLanguage` 和 `texts`（1 至 30 段，合计最多 6,000 字符），返回等长的 `texts`。该接口不会自动写入文档。

- `POST /documents/organize` 在创建文稿前分析结构。传入 `format`、可选 `modelId` 和 `blocks`。支持 DOCX、MD、PDF、TXT。每批 1 至 80 项，最多 12,000 字符。每项含递增的非负 `index`、`type` 和 `text`。返回 `changes`，每项必须有原始编号、`reason` 和 `action`。操作限正文升级为 `heading`（附 1 至 6 的 `level`）、PDF 标题恢复为 `paragraph`、PDF 或 TXT 相邻正文 `join`。拒绝越界索引、冲突、额外字段或替换文字。表格、代码、图片和公式不参与整理。
- `POST /documents/recognize-page` 使用指定视觉模型转录一页 PDF。传入 `modelId`、原稿页码 `page`（1 至 800）和 `image`（不超过 3 MiB 的 JPEG 数据地址）。返回 `markdown` 字符串，最多 100,000 字符。前端核对页面、排序和检查转换结果。两种模型接口均不创建文稿，用户确认后单独调用 `POST /documents`。

## 资源与事件

- `GET /folders/{id}/children`、`POST /library/search` 和 `GET /trash` 可传 `includeDocuments=true`，把 `type=document` 与文件夹及媒体统一分页。目录查询可传 `revealDocument` 返回指定文档所在页。资料库搜索匹配文档标题，媒体专用筛选不包含文档。移动、放入回收站、恢复和永久删除接口接受 `document` 项目。

- 分片以字节校验值校验，服务端分片清单可供重传前恢复。上传完成返回持久化处理任务；播放从授权媒体端点读取。原始文件、播放衍生件与封面可分别存在。
- 字幕 JSON 按 PRD 10.1 交换。字幕的稳定交换标识为 `id`，服务器编辑资源标识为 `resourceId`。编辑并发通过修订号控制。全库字幕搜索基于每视频选定的 READY 轨道，以原文/译文中的不区分大小写连续子串匹配，返回 UTF-16 偏移。
- 任务 SSE 使用持久化事件 ID。通过 `Last-Event-ID`恢复已读位置。消费者以事件 ID 去重，字幕以稳定 ID 和修订号合并。后台生成轨道与手动编辑轨道隔离。任务列表 `GET /tasks` 可同时传入 `status` 和 `type` 筛选，`MEDIA_PROCESS` 包含同类历史 `UPLOAD_FINALIZE` 任务。任务尝试历史可通过 `GET /tasks/{id}/attempts` 获取。
- 供应商地址由后端解析及校验，默认仅访问公网 HTTPS。自管模型可通过 `AI_ALLOWED_PRIVATE_HOSTS` 明确允许单个主机名。连接固定到已校验的解析结果且禁止重定向。普通 API 返回密钥掩码。测试可做真实的 OpenAI 兼容模型列表请求，选择文本模型时执行固定文本请求。

## 表与模块

| 迁移 | 数据与约束 | 所属模块 |
| --- | --- | --- |
| V1 | 用户、头像、偏好和版本化布局 | auth、user |
| V2 | 目录、视频、媒体、标签、上传、任务、尝试、事件和清理清单 | library、media、storage、task |
| V3 | 学习进度、时间笔记、字幕轨道和条目、全库索引轨道 | study、subtitle |
| V4 | 公共词条、义项、词形、例句、分类、来源、个人收藏和上下文 | vocabulary |
| V5 | 加密供应商凭据、模型、用途绑定、任务快照 | ai |
| V6 | 独立复习卡快照、排期状态与幂等评分事件 | review |
| V7 | 当前自动字幕轨道槽位及逐句笔记关联 | subtitle、study |
| V8 | 视频收藏状态，已有视频默认未收藏 | library |
| V9 | 词表分组、词频排序字段、未标地区的音标和中文释义全文索引 | vocabulary |
| V10 | 台词收藏及旧字幕、语境卡片的快照导入 | favorites |
| V11 | 按账户、任务、供应商和模型记录调用及可用的输入、输出、总 Token | ai |
| V12 | 文件夹图标与填充颜色 | library |
| V13 | 账户内的智能体聊天、文件夹、消息、附件及待批准事项，后台任务关联聊天 | ai, task |
| V14 | 聊天思考强度，普通二进制附件按消息分开保存 | ai |

`POST /folders` 和 `PATCH /folders/{id}` 可传 `icon` 和 `color`。`icon` 支持 `folder`、`book`、`film`、`star`、`globe`、`music`、`game`、`code`、`briefcase` 或 `symbol:` 加一个符号。`color` 使用 `#RRGGBB`，传空字符串恢复主题色。更新时省略这些字段会保留当前值。目录列表、目录树和路径均返回外观字段。

真实 ASR、OCR、翻译和融合可接入 `RecognitionEngine` 及其适配契约。视频经 `MediaAccessService` 授权后提供给引擎。索引轨道、字幕修订号、UTF-16 偏移与可选词级时间为后续语料分析留出契约。

## 资料库智能体

`GET /agent/models` 列出当前账户可用的聊天模型。`GET /agent/chats?q=…` 按标题及消息内容查询聊天。`POST /agent/chats` 创建，`PATCH /agent/chats/{id}` 可移动到聊天文件夹、改名、收藏、切换模型或变更批准方式。新聊天的 `modelId` 为空，发送 `modelId: null` 可清除所选模型。`strength` 接受 `FAST`、`BALANCED` 或 `PRECISE`。文件夹使用 `/agent/groups`，聊天详情包含消息、忙碌状态及唯一当前待处理事项。

`POST /agent/chats/{id}/turns` 接收 `text` 与可选 `attachments`，将执行交给任务队列。附件条目包含 `name`、`kind`、可选 `size`，文本附件包含 `content`。每条消息最多 200 个附件，非媒体附件单个至多 4 MiB、合计至多 12 MiB。音视频共用 `kind=VIDEO`，聊天只接收媒体元数据。网页版使用资料库的上传接口，桌面链接通过 `/library/local-files` 登记。`POST /agent/chats/{id}/resolve` 使用 `pendingId` 和 `decision` 提交一次性选择或批准。若待办类型为 `CLIENT_UPLOAD`，浏览器完成同一资料库目录的上传后通过 `/client-upload` 提交 `pendingId` 和 `videoIds`。选择、批准、上传结果与工具调用会写入聊天记录。

智能体的 `IMPORT_SUBTITLES` 工具按附件名匹配当前账户的音视频，支持 JSON、SRT、VTT。待确认事项的 `data.subtitleFiles` 逐项列出原附件下标、文件名、目标、条数、已有字幕状态和处理说明。`decision` 支持待办返回的选项，也可提交 `rematch:<附件下标>:<资源编号>` 手动指定资源。重新匹配会生成新待办，不立即写入。写入前会重复校验资源归属、匹配和字幕版本。若替换已有字幕，必须单独确认。仅预览时不会写入。

普通文件的 `kind=FILE`，`content` 为 Base64。`GET /agent/chats/{chat}/messages/{message}/attachments/{index}` 下载附件，`preview=true` 可提取 Word 正文。`GET /agent/chats/{chat}/messages/{message}/document?format=md|docx` 下载生成的文档。两个接口均校验聊天与消息归属，聊天详情只返回附件元数据。

聊天有活动轮次时，详情返回 `activeTaskId`。连接该任务的 `/events` 可接收 `AGENT_TEXT_DELTA`（`payload.delta` 为可见正文增量）、`AGENT_TEXT_RESET`（模型重试时清除本轮草稿）和 `AGENT_CHAT_CHANGED`（可刷新保存的消息）。终止事件后读取最终消息。SSE 支持 `Last-Event-ID` 续接，`view=trace` 可仅回放任务阶段和状态，供识别进度及历史记录使用。

工具消息的 `details.callId` 对应一次调用。`RUNNING` 可带 `input`，完成事件复用同一个编号并可带 `output`。终态为 `COMPLETE`、`FAILED`、`CANCELLED`，需要补充选择时记为 `WAITING`。无参数时省略 `input`。客户端按调用编号把开始和结果展示为同一条记录，并支持缺少编号的旧消息。

批准方式 `ASK` 每次询问，`CHANGES` 仅在写操作前询问，`AUTO` 可直接使用常规映语工具。识别结果覆盖已有字幕时始终需要独立确认。每个视频只有一条当前字幕轨道。识别成功后，结果会在原轨道内整体替换字幕。任务类型 `WORKSPACE_AGENT` 使用独立工作队列，任务视图通过 `chatId` 关联聊天，模型用量仍计入账户统计。

选用模型的多步查询会在每次读取后根据结构化结果决定下一步，并汇总已取得的证据。选择或批准未完成时，待办会保留当前工作进度。学习分析可直接读取账户进度、收藏笔记和自测数据。批量字幕识别递归检查指定目录及子目录，单次最多提交 100 个候选视频，提交前再次检查字幕、媒体和任务状态。

`CREATE_PRACTICE` 使用自测模块抽题并保存练习，返回 `practiceRoundId`、实际题数和答题入口。词表范围从词典读取，候选题不足时按实际数量保存。`CREATE_PLAN` 使用学习计划模块保存标题、起止日期及已选资源，返回 `planId` 和计划详情入口。两种创建操作均遵守当前聊天的批准方式。

## 视频简介

`PUT /videos/{id}/favorite` 提交布尔字段 `favorited` 更新当前账户的视频收藏，重复设为同一值安全。视频详情与列表均返回这一字段。`GET /videos/{id}/playback` 在原文件可用时返回授权的 `downloadUrl`。简介中的目录列表沿用 `POST /library/search`，传入 `folderId` 和 `recursive=false` 仅返回所选目录下的视频。

## 真实识别和个人语料

智能体使用 `mode=ASR_OCR`、`options.engine=AGENT`，并要求显式传入 `agentModelId`。`agentStrength` 接受 `FAST`、`BALANCED`、`PRECISE`，默认均衡。需要翻译时传入字符串 `agentTranslate=true` 和目标语言 `nativeLanguage`。基座模型须为 OpenAI 兼容并同时标为 `TEXT` 与 `VISION`，可通过供应商测试接口的 `purpose=AGENT` 验证。任务进度阶段为 `AGENT_EVIDENCE`、`AGENT_RECOGNITION`、`AGENT_REVIEW`。字幕可附 `speaker`、`evidenceRefs` 及 `metadata.agent` 中的待复核标记和词句讲解。

`GET /ai/model-usage?days=30` 查询当前账户最近 1–90 天的用量，返回汇总和每个模型的调用数、可测量调用数及输入、输出、总 Token。没有供应商计数的调用保留次数。`AI_LOCAL_OLLAMA_URL` 可向部署配置中加入一个精确的本机 OpenAI 兼容 HTTP 地址。

`GET /ai/recognition-capabilities` 给出本部署支持的引擎和模型标签，`ocrLanguages` 列出画面识别可用的源语言，`providerAsrEnabled` 表示当前账户有启用的 OpenAI 兼容 ASR 模型。提交 `POST /videos/{videoId}/recognitions` 时，本地音轨识别使用 `options.engine=WHISPER` 和 `mode=ASR`。供应商音轨识别使用 `options.engine=OPENAI_ASR` 和 `mode=ASR`，从显式 `asrModelId` 或账户的 ASR 用途绑定选择模型。

画面文字识别使用 `options.engine=TESSERACT` 和 `mode=OCR`。可在 `options` 中传入 `ocrRegion`（`BOTTOM`、`MIDDLE` 或 `TOP`）和字符串 `ocrFps`（`1`、`2` 或 `4`）。缺省时扫描底部、每秒两帧。网页使用账户偏好中的 `recognition` 作为任务参数的初始值。任务快照保存语言包、扫描区域和抽帧频率。

`learningLanguage` 为 BCP 47 源语言，`startMs` 与 `endMs` 可限定时段。音轨识别可以传入 `options.proofreadModelId` 启用原文校对。Whisper 与供应商语音模型接收所选时段的 PCM 16 kHz 音频。供应商转录使用 `/audio/transcriptions` 的 multipart 请求和带 `segments` 的 `verbose_json` 响应。测试供应商时，可传入 `modelId` 和 `purpose: "ASR"`，服务使用生成的静音样本测试接口。任务返回 `taskId` 和 `trackId`，沿用已有 SSE 与幂等机制。每个视频复用同一条自动轨道。已有生成字幕时，提交未确认的请求返回 `409 RECOGNITION_REPLACE_REQUIRED`。客户端取得当前自动轨道后，确认请求需在 `options` 提供字符串 `replaceTrackId`、`replaceRevision`。覆盖清空该轨道上的原自动条目，保留已标为手动的条目和所有独立轨道。

识别时可以显式开启翻译。提交目标语言 `nativeLanguage`，并从 `translationModelId` 和 `options.translationSource=MYMEMORY` 中选择一种。两项均省略时只保留识别原文。自定义翻译可使用支持文本输出的 OpenAI 兼容模型，或注册 `apiProtocol=LIBRETRANSLATE` 的供应商。LibreTranslate 使用服务根地址和可选密钥，保存后由 API 自动注册可绑定的翻译模型，连接测试读取实例的语言列表。

`GET /ai/recognition-capabilities` 的 `freeTranslationEnabled` 表示部署是否开放 MyMemory。该服务无需密钥，仅接收字幕文本和语言对。部署内共享首个请求起 24 小时内 5,000 个字符的上限，并受服务方出口 IP 额度限制。长文本按最多 500 UTF-8 字节分段。可设置 `AI_FREE_TRANSLATION_ENABLED=false` 关闭。翻译中断或超额时保留原文及已写入的译文，重试使用原任务的翻译源，不自动切换供应商。

`GET /wordbook/favorites?entryIds=1,2` 返回当前账户已收藏的词库词条 ID，每次最多查询 100 个。

`GET /wordbook/lookup` 使用 `entryId` 或 `lemma`、`language` 精确查询当前账户的收藏。命中时返回单词本记录 `id`，可通过 `DELETE /wordbook/{id}` 取消收藏。没有命中时返回空对象。

`GET /wordbook/highlights` 按语言返回当前账户已收藏的规范化词头及词库已知词形，供字幕和文字稿标记。响应包含语言代码和对应词形列表，可用于跨视频保留高亮。

`GET /dictionary/search` 支持 `match=SMART`、`EXACT`、`PREFIX` 和 `MEANING`。智能查询遇到汉字时查中文释义，英文则按完全匹配词头、完全匹配词形、词头前缀、词形前缀排序。中文按连续子串匹配。可与 `category` 参数组合。使用逗号分隔多个词表代码，返回属于任一所选词表的词条。`GET /dictionary/categories` 返回可选 `groupName`。词条详情返回可选 `phoneticUnspecified`、`entryType`、`spellings`，各义项可附来源。

`POST /corpus/search` 支持词形、词元或连续短语，结果附带轨道、字幕与精确匹配范围。结果链接携带 `track` 和 `at` 进入工作台。`GET /videos/{videoId}/learning-analysis` 从该视频已选 READY 英语轨道返回词次、覆盖范围、掌握状态和预习位置。

`GET /videos/{videoId}/vocabulary-distribution` 使用同一索引轨道，返回全部统计词的词头、频次、首次字幕时间和词库标签代码。`tags` 提供匹配的主题、领域及级别词表信息，每个标签的 `words` 为匹配的不同单词数。一个单词可以属于多个标签。

`GET /videos/{videoId}/practice-words` 返回当前账户视频的 `trackId`，以及所选索引轨道中有中文释义的英语词汇。每个 `words` 条目包含 `lemma`、`definitionNative`、`tagCodes` 和首次出现的 `startMs`。没有可用的英语索引轨道时返回空词表。

`GET /practice/rounds?page=1` 每页列出 20 条账户内的抽题记录。`POST /practice/rounds` 接收自测名称、`judgeMode`（`IMMEDIATE` 或 `AFTER_SUBMIT`）、计划题数、抽题条件和实际题目快照。`GET /practice/rounds/{id}` 读取完整练习，`PUT` 接收 `revision` 和当前作答 `state`。提交后或版本不匹配时拒绝覆盖，已完成记录可继续查看。

`POST /practice/rounds/draw` 接收 `title`、`judgeMode`、`requested`（1 至 100）和 `settings`，由服务端生成题目后保存。公共词库的题源代码为 `DICTIONARY`，词表通过 `settings.levelCodes` 选择，例如 `IELTS`。返回结构与 `POST /practice/rounds` 一致。

分页列表先排序再分页。`sort` 使用 `列,asc` 或 `列,desc`。任务列表支持 `name`、`status`、`progress`、`created`。单词本支持 `lemma`、`mastery`、`created`。抽题记录支持 `title`、`count`、`judge`、`created`、`status`。回收站沿用资料库的名称、大小、时长和更新时间排序键。省略 `sort` 时沿用各接口原有的顺序。

## 导入字幕与收藏封面

导入窗口在选定文件或更改解析设置后调用 `POST /videos/{id}/subtitles/import-preview`。预览不创建轨道。确认后仍调用现有导入接口。JSON 未提供可选名称或语言参数时沿用文件内的轨道信息，显式参数会覆盖对应字段。

台词收藏及单词的视频语境返回可空的 `coverUrl`，指向仍可访问的来源视频封面。来源被移入回收站或删除后，台词和语境快照仍可显示。

## 字幕笔记

`GET /videos/{id}/notes` 返回视频笔记，包含可空的字幕资源 ID `segmentId`。`POST /videos/{id}/notes` 提交 `segmentId` 和 `content` 时按该字幕新增或更新一条笔记。字幕改动时间时显示新的位置，字幕删掉后原笔记回到该视频的时间点笔记。旧调用仍可提交 `positionMs` 和 `content` 创建时间点笔记。

## 收藏夹

- 收藏单词沿用 `/wordbook`。台词收藏使用 `GET /favorite-lines`，支持 `q`、`page` 和 `size`。每个结果带收藏 ID、来源 ID、文字和时间快照，以及 `videoAvailable` 和 `playable`。
- `GET /favorite-lines/groups` 接受相同参数，按台词组分页。每组按字幕时间排序并保留各句的收藏 ID。来源轨道相同且在该轨道中相邻的已收藏字幕合为一组。
- `PUT /favorite-lines/segments/{segmentId}` 使用当前字幕资源 ID 与请求体 `{"revision":1}`。通过 `GET /videos/{videoId}/favorite-segments` 可一次读取该视频已收藏的字幕资源 ID。
- 个人单词本语境通过 `PUT /favorite-lines/contexts/{contextId}` 收藏。用 `GET /favorite-lines/contexts?ids=1,2` 可以查询一批语境收藏状态。
- `DELETE /favorite-lines/{id}` 根据收藏 ID 取消收藏。字幕和语境也可通过各自的来源路径取消收藏。视频或字幕删除后，收藏文本仍可查询。旧版台词和语境卡片由 V10 一次性复制到收藏夹，历史数据仍可供旧客户端访问。

## 旧版复习接口

现行工作区通过收藏夹浏览和回听台词。以下接口为旧客户保留历史数据和操作兼容性。

- `POST /review/items` 以 `kind=WORD`、`CONTEXT` 或 `SENTENCE` 创建卡片。分别提供单词本的 `wordId`、收藏语境的 `contextId`，或字幕资源的 `segmentId` 和 `segmentRevision`。重复加入同一对象返回原卡，不重置排期。卡片包含加入时的释义、双语例句及可用的原声时间范围。
- `GET /review/due` 返回已到期的活动卡片。可选 `category`、`videoId`、`page`、`size` 和 IANA `timeZone`。按浏览器时区统计 `reviewedToday`。同样的过滤条件适用于 `GET /review/items` 和 `GET /review/history`。词表过滤使用卡片保存的词库分类。
- `POST /review/items/{id}/answer` 接收 `rating` 和当前 `revision`，并要求客户端提供 `Idempotency-Key`。同一操作重放返回原结果。卡片改期和评分事件同事务写入。过期版本返回冲突，客户端刷新队列。
- `PATCH /review/items/{id}` 传 `status=ACTIVE|PAUSED` 与当前 `revision`。暂停或恢复保持原到期时间和历史。`GET /review/sources` 提供复习卡的来源视频选项。
- `GET /review/export?format=CSV|JSON` 下载个人复习卡、时间和历史。基于原媒体 Range 接口回听，无需生成外部音频文件。删除视频、字幕或原收藏后，已加入的快照依然可访问。
