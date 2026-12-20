package io.lingua.workspace.ai;

import java.util.List;

/** Stable names are persisted in tasks and pending approvals. Keep read and write capabilities explicit. */
enum AgentTool {
    SEARCH_LESSONS("检索字幕讲解", Kind.RESOURCE, Target.NONE),
    LOOKUP_WORD("查询本地词库", Kind.RESOURCE, Target.NONE),
    LIST_DOCUMENTS("查找文档", Kind.RESOURCE, Target.NONE),
    READ_DOCUMENT("阅读文档", Kind.RESOURCE, Target.NONE),
    LIST_PLANS("查找计划", Kind.RESOURCE, Target.NONE),
    PLAN_DETAILS("查看学习路线", Kind.RESOURCE, Target.NONE),
    LIST_WORDS("查找收藏单词", Kind.RESOURCE, Target.NONE),
    LIST_FAVORITES("查找收藏视频", Kind.RESOURCE, Target.NONE),
    SEARCH_NOTES("搜索笔记", Kind.RESOURCE, Target.NONE),
    LIST_TASKS("查看任务状态", Kind.RESOURCE, Target.NONE),
    LIST_TAGS("查看标签", Kind.RESOURCE, Target.NONE),
    LIST_FILES("列出附件", Kind.RESOURCE, Target.NONE),
    READ_FILE("阅读附件", Kind.RESOURCE, Target.NONE),
    APPLY_CHANGES("更新学习资料", Kind.WRITE, Target.NONE),
    LIBRARY_OVERVIEW("统计视频", Kind.LOOKUP, Target.FOLDER),
    SEARCH_VIDEOS("查找视频", Kind.PAGED, Target.NONE),
    LIST_FOLDERS("浏览资料库目录", Kind.PAGED, Target.NONE),
    RELINK_FOLDER("批量重新链接", Kind.WRITE, Target.FOLDER),
    FAVORITE_VIDEO("收藏视频", Kind.WRITE, Target.VIDEO),
    UNFAVORITE_VIDEO("取消收藏视频", Kind.WRITE, Target.VIDEO),
    FIND_LOCAL_SOURCE("查找本地源文件", Kind.OTHER, Target.NONE),
    FOLDER_CONTENTS("查看目录内容", Kind.PAGED, Target.FOLDER),
    RECENT_VIDEOS("查看最近学习", Kind.LOOKUP, Target.NONE),
    LEARNING_ANALYSIS("分析最近学习", Kind.LOOKUP, Target.NONE),
    VIDEO_DETAILS("查看视频详情", Kind.LOOKUP, Target.VIDEO),
    STUDY_NOTES("读取视频笔记", Kind.LOOKUP, Target.VIDEO),
    FIND_SUBTITLES("检索字幕", Kind.LOOKUP, Target.NONE),
    READ_SUBTITLES("查看字幕", Kind.PAGED, Target.VIDEO),
    VIDEO_VOCABULARY("查看视频词汇", Kind.LOOKUP, Target.VIDEO),
    SUMMARIZE_VIDEO("总结视频", Kind.OTHER, Target.VIDEO),
    SUMMARIZE_ATTACHMENT("总结附件", Kind.OTHER, Target.NONE),
    TRANSLATE_SUBTITLES("翻译现有字幕", Kind.WRITE, Target.VIDEO),
    RECOGNIZE_VIDEO("识别字幕", Kind.WRITE, Target.VIDEO),
    BATCH_RECOGNIZE("批量识别字幕", Kind.WRITE, Target.NONE),
    UPLOAD_VIDEO("上传视频", Kind.WRITE, Target.NONE),
    IMPORT_SUBTITLES("导入字幕", Kind.WRITE, Target.NONE),
    CREATE_PRACTICE("创建自测", Kind.WRITE, Target.NONE),
    CREATE_PLAN("创建学习计划", Kind.WRITE, Target.NONE),
    WRITE_DOCUMENT("整理文档", Kind.OTHER, Target.NONE),
    ANSWER("整理学习回答", Kind.OTHER, Target.NONE),
    HELP("使用帮助", Kind.OTHER, Target.NONE);

    enum Kind { LOOKUP, PAGED, RESOURCE, WRITE, OTHER }
    enum Target { FOLDER, VIDEO, NONE }

    final String label;
    final Target target;
    private final Kind kind;

    AgentTool(String label, Kind kind, Target target) {
        this.label = label;
        this.kind = kind;
        this.target = target;
    }

    boolean writes() { return kind == Kind.WRITE; }
    boolean resourceLookup() { return kind == Kind.RESOURCE; }
    boolean paged() { return kind == Kind.PAGED || resourceLookup(); }
    boolean readable() { return kind == Kind.LOOKUP || paged(); }

    // Actions that may use an earlier lookup as their final, explicitly requested target.
    static final List<AgentTool> RESOLVED_ACTIONS = List.of(
            FAVORITE_VIDEO, UNFAVORITE_VIDEO, RECOGNIZE_VIDEO, RELINK_FOLDER, SUMMARIZE_VIDEO);
}
