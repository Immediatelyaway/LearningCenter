# 学习与词汇数据

## 字幕时间轴

- 轨道 ID、数据库字幕 `resourceId`、视频 ID、词条 ID 与收藏 ID 在 JSON 中使用字符串。字幕 `id` 是轨道内稳定的外部标识，可用于 JSON 交换和后台增量事件。编辑或删除的路由使用 `resourceId`。
- `subtitle_track` 记录来源、语言、生成状态及修订号。修改条目会同时递增轨道修订。后台识别只写草稿或部分结果，生成成功后提交为 `READY`。
- `subtitle_segment` 独立存储毫秒时间轴和原文、译文。片段区间为左闭右开，可合法重叠。分割、合并、偏移在同一事务中校验并保存。改变外语文本或时间段会清除失效的词级时间。
- 导入请求为 multipart，包含 `file` 及可选的 `title`、`nativeLanguage`、`learningLanguage`、`charset`、`mode` 和 `delimiter`。预览最多返回前 50 个通过校验的条目，以及总条数和错误列表。确认提交重新解析原文件。
- 导出支持 `format=JSON|SRT|VTT|TXT`、`mode=BILINGUAL|LEARNING|NATIVE` 和 `nativeFirst`。JSON 始终保留双语与支持的扩展字段。
- `study_progress` 按用户和视频保存播放状态。`study_note` 保存毫秒时间点的笔记。回收视频从最近学习隐藏，恢复后原有学习记录可继续使用。

## 资料库字幕检索

`video.corpus_track_id` 保存每个视频参与检索的一个 READY 轨道。首个 READY 轨道自动被选中，删除选中轨道后回退到最早的剩余 READY 轨道。播放器轨道选择独立保存。

查询按字面匹配不区分大小写的连续字符串，保留原文和译文中匹配区间的 UTF-16 偏移。目录条件包含子目录，标签条件须同时满足。结果实时读取当前字幕，不搜索草稿、部分结果、回收视频或非索引轨道。`SubtitleSearchService` 提供独立的检索边界，后续可接入增量索引和词法检索。

## 公共和个人词汇

公共词条通过 `dictionary_entry`、`dictionary_sense`、`dictionary_form`、`dictionary_example` 和多对多分类关系建模。词形查询使用 NFKC、大小写、空白及撇号规范化，按词条和导入词形查询。每个来源版本独立维护词义和分类关系。

`user_word` 以用户、语言、规范词形去重。收藏的字幕上下文由服务端验证并在 `user_word_context` 保存原句和译文快照；关联媒体、轨道或条目删除后，原句和译文仍可读取。`word_tag` 关联用户自己的标签。收藏日期筛选接受 ISO 日期或带时区的 ISO 时间。日期值使用 UTC，起止日期均包含。个人词汇掌握状态作为基础字段保留，可在后续阶段迁移到独立掌握模型。
