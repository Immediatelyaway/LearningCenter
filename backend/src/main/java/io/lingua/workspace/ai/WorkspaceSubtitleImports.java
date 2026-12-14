package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.regex.Pattern;

/** Interpret file operations from the user's words and attachment metadata, never the subtitle text. */
final class WorkspaceSubtitleImports {
    private WorkspaceSubtitleImports() {}
    private static final Pattern FORMAT = Pattern.compile("(?i)\\.(?:srt|vtt|json)$");
    private static final Pattern SUBTITLE = Pattern.compile("(?i)字幕|台词文件|字幕轨|\\b(?:srt|vtt|json|subtitles?|captions?)\\b");
    private static final Pattern IMPORT = Pattern.compile("(?i)导入|上传|挂载|载入|装载|添加到|加到|同步到|绑定|关联|写入|覆盖|替换|匹配|对应|配对|\\b(?:import|attach|apply|match|upload)\\b");
    private static final Pattern PREVIEW = Pattern.compile("(?i)(?:不要|不用|不必|不需要|不许|不想|暂不|先不|别|禁止|取消|停止|无需|切勿).{0,16}(?:上传|导入|写入|替换|覆盖|修改|关联|绑定)|"
            + "(?:只|仅|先).{0,10}(?:预览|检查|查看|匹配|核对|对应|看一下|看看|对照|列出)|"
            + "如何|怎么|教程|支持.{0,10}吗|能否|是否|预览|只读|\\b(?:preview|do not|don.t|never|how to|without|dry run)\\b");
    private static final Pattern WRITE = Pattern.compile("(?i)导入|上传|挂载|载入|装载|添加到|加到|同步到|绑定|关联|写入|覆盖|替换|\\b(?:import|attach|apply|upload)\\b");

    static boolean mayReferToFiles(String text) {
        return IMPORT.matcher(text).find() && (SUBTITLE.matcher(text).find()
                || text.matches("(?is).*(?:附件|这些|它们|刚才|上面|文件|同名|这批|这一批|对应|按名称|按名字|继续导入|帮我导入|^导入[。！!\\s]*$|/study/|these files).*"));
    }

    static boolean subtitleFile(AgentChatStore.AttachmentInput file) {
        return "TEXT".equals(file.kind()) && FORMAT.matcher(file.name()).find();
    }

    static boolean requested(String text, List<AgentChatStore.AttachmentInput> files) {
        if (files.stream().noneMatch(WorkspaceSubtitleImports::subtitleFile)) return false;
        if (text.isBlank()) return true;
        if (!IMPORT.matcher(text).find()) return false;
        if (SUBTITLE.matcher(text).find()) return true;
        if (text.matches("(?s).*(?:视频|音频|资源).*") && !text.matches("(?s).*(?:同名|名称|名字|对应|附件|文件|匹配|/study/).*")) return false;
        return files.stream().noneMatch(it -> "VIDEO".equals(it.kind())) && !text.matches("(?s).*(?:创建计划|新建计划|生成自测|加入收藏).*");
    }

    static boolean needsFiles(String text) {
        return IMPORT.matcher(text).find() && SUBTITLE.matcher(text).find()
                && text.matches("(?is).*(?:导入|上传|挂载|载入|import|upload).*")
                && !text.matches("(?s).*(?:识别|转写|生成字幕|搜索|查找|总结|生成自测|学习计划).*");
    }

    static boolean previewOnly(String text) {
        return PREVIEW.matcher(text).find() || !WRITE.matcher(text).find();
    }

    static ArrayNode publicRows(JsonNode items) {
        var rows = JsonNodeFactory.instance.arrayNode();
        for (var item : items) {
            if (item instanceof ObjectNode object) {
                var row = object.deepCopy();
                row.remove("fingerprint");
                rows.add(row);
            }
        }
        return rows;
    }
}
