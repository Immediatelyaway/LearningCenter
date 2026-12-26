"""LangChain tools. Spring is the only authority for business operations."""
from typing import Literal
from langchain_core.tools import StructuredTool
from langgraph.types import interrupt
from pydantic import BaseModel, ConfigDict, Field, model_validator


class Args(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True, strict=True)


class Query(Args):
    query: str = Field("", max_length=160)
    page: int = Field(1, ge=1, le=2000)


class Target(Query):
    resourceId: str | None = Field(None, pattern=r"^[1-9][0-9]{0,17}$")


class Media(Target):
    language: str = Field("", max_length=12)
    targetLanguage: str = Field("", max_length=12)
    startMs: int | None = Field(None, ge=0, le=864000000)
    endMs: int | None = Field(None, gt=0, le=864000000)
    strength: Literal["FAST", "BALANCED", "PRECISE", "ULTRA"] | None = None

    @model_validator(mode="after")
    def valid_range(self):
        if self.endMs is not None and self.endMs <= (self.startMs or 0):
            raise ValueError("endMs must follow startMs")
        return self


class Review(Media):
    threshold: float | None = Field(None, ge=0, le=1, allow_inf_nan=False)


class Word(Args):
    word: str = Field(min_length=1, max_length=100, pattern=r"^[a-zA-Z][a-zA-Z’' -]*$")


class PracticeSettings(Args):
    title: str = Field("", max_length=100)
    count: int = Field(10, ge=1, le=100)
    sources: list[Literal["DICTIONARY","VIDEO_WORDS","VIDEO_LINES","FAVORITE_WORDS","FAVORITE_LINES"]] = Field(default_factory=list, max_length=5)
    modes: list[Literal["en-zh","zh-en","fill","self","listen-word","listen-line"]] = Field(default_factory=list, max_length=6)
    judgeMode: Literal["IMMEDIATE","AFTER_SUBMIT"] = "IMMEDIATE"
    videos: list[str] = Field(default_factory=list, max_length=30)
    levels: list[str] = Field(default_factory=list, max_length=100)
    topics: list[str] = Field(default_factory=list, max_length=100)
    favoritesOnly: bool = False
    separate: bool = False


class Practice(Args):
    business: PracticeSettings


class Business(Args):
    business: dict


class Document(Target):
    source: Literal["VIDEO", "LIBRARY", "ATTACHMENTS", "BRIEF"]


class Ask(Args):
    question: str = Field(min_length=1, max_length=350)


class Player(Args):
    action: Literal["speed", "seek"]
    value: float = Field(ge=0, le=864000000, allow_inf_nan=False)

    @model_validator(mode="after")
    def speed(self):
        if self.action == "speed" and self.value not in (.5, .75, 1, 1.25, 1.5, 1.75, 2):
            raise ValueError("unsupported playback rate")
        return self


class Correction(Args):
    resourceId: str = Field(pattern=r"^[1-9][0-9]{0,17}$")
    segmentId: str = Field(pattern=r"^[1-9][0-9]{0,17}$")
    revision: int = Field(ge=0)
    text: str = Field(min_length=1, max_length=1200)


REGISTRY: dict[str, StructuredTool] = {}


def register(name, schema, description):
    def execute(**args):
        # The graph is suspended here, with no app credentials in the checkpoint.
        return interrupt({"kind": "tool", "name": name,
                          "args": schema.model_validate(args).model_dump(exclude_none=True)})
    REGISTRY[name] = StructuredTool.from_function(
        execute, name=name, description=description, args_schema=schema)


for key, label in {
    "LOOKUP_WORD": "本地英汉词库精确查询", "LIST_WORDS": "搜索生词本",
    "SEARCH_LESSONS": "查找曾保存的字幕讲解", "RECENT_VIDEOS": "最近学习记录",
    "LEARNING_ANALYSIS": "学习统计，query 填天数", "SEARCH_VIDEOS": "按标题查资料库视频",
    "FIND_SUBTITLES": "在全库搜索台词", "LIST_FOLDERS": "目录列表",
    "LIST_FILES": "列出附件", "READ_FILE": "分段阅读附件，query 是从1开始的文件序号",
    "LIST_PLANS": "搜索计划", "PLAN_DETAILS": "按标题或#编号查看计划进度",
    "LIST_TASKS": "查询后台任务", "LIST_FAVORITES": "收藏视频", "SEARCH_NOTES": "搜索笔记",
    "LIST_DOCUMENTS": "搜索文档", "READ_DOCUMENT": "读文档，query 用标题或#编号",
    "LIST_TAGS": "列出标签", "LIBRARY_OVERVIEW": "统计资料库",
    "UPLOAD_VIDEO": "添加已选择文件到资料库，query 用目标目录",
    "IMPORT_SUBTITLES": "匹配并导入附件中的现成字幕，优先于重新转写",
    "FIND_LOCAL_SOURCE": "检查已授权的本地链接，不接收磁盘路径",
    "BATCH_RECOGNIZE": "按目录批量识别字幕", "SUMMARIZE_ATTACHMENT": "总结附件",
}.items():
    register(key, Query, label)

for key, label in {
    "VIDEO_DETAILS": "视频信息、时长及字幕状态", "STUDY_NOTES": "视频笔记",
    "READ_SUBTITLES": "读取已有字幕，每页8条", "VIDEO_VOCABULARY": "从全部字幕提取带等级的词汇",
    "SUMMARIZE_VIDEO": "总结视频", "FAVORITE_VIDEO": "收藏视频", "UNFAVORITE_VIDEO": "取消视频收藏",
    "FOLDER_CONTENTS": "查看目录内容", "RELINK_FOLDER": "重连目录内本地资源",
}.items():
    register(key, Target, label)

register("SCENE", Args, "按需获取当前选中词、字幕、前后台词、播放时间和状态")
register("PREFERENCES", Args, "用户长期学习语言偏好")
register("SAVE_WORD", Word, "将当前讨论的英文单词或短语加入生词本")
register("PLAYER", Player, "视频侧栏操作，speed 倍速 0.5 到 2 每档0.25，seek 毫秒")
register("ASK", Ask, "关键信息缺失且无法从现有材料查到时问一个具体问题")
register("RECOGNIZE_VIDEO", Media, "对指定视频生成字幕。在线链接返回授权分享标签页声音的入口，等待用户操作。其他授权媒体可提交识别任务。")
register("LAST_RECOGNITION", Args, "跨对话查找本人最近一次字幕任务的真实状态和视频编号，复用原任务，未查到时不要猜测")
register("WAIT_RECOGNITION", Args, "等待刚提交的识别任务并取得真实完成状态，再做后续工作")
register("REVIEW_CUES", Review, "读取字幕编号、版本、时间、置信度。可选 threshold 例如 0.75，按分数升序仅取低于阈值的台词，未知分数单独计数")
register("REVIEW_FRAME", Media, "对明确要求复核的授权视频指定时段抽帧，请视觉模型核对字幕，不写入")
register("CORRECT_CUE", Correction, "确认后修正一条已核对的字幕原文，segmentId 和 revision 来自 REVIEW_CUES")
register("TRANSLATE_SUBTITLES", Media, "整轨翻译并保存，保留时间轴，需确认")
register("WRITE_DOCUMENT", Document, "创建可下载的学习文档")
register("CREATE_PLAN", Business, "保存学习计划，business 为 title,startDate,dueDate,notes,videos,children，日期为 YYYY-MM-DD")
register("CREATE_PRACTICE", Practice, "创建自测。business 含 title、count(每套题数默认10)、videos(标题或/study/编号)、separate(按视频分别出题用true，一次传全部视频)、sources(收藏词汇用FAVORITE_WORDS，收藏台词用FAVORITE_LINES，可同时选；另有DICTIONARY、VIDEO_WORDS、VIDEO_LINES)、modes(en-zh/zh-en/fill/self/listen-word/listen-line)、levels、topics。不必先提取全片词汇。")
register("APPLY_CHANGES", Business, "批量修改学习资料，business.actions 为操作数组，按业务协议传参")
