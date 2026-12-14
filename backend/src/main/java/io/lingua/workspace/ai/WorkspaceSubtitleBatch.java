package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import io.lingua.workspace.subtitle.SubtitleBatchImport.Item;
import io.lingua.workspace.subtitle.SubtitleBatchImport.Source;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The workspace batch importer is separate from attachment classification and chat persistence. */
final class WorkspaceSubtitleBatch {
    private WorkspaceSubtitleBatch() {}

    static List<Source> sources(List<AgentChatStore.AttachmentInput> files, String targetId, JsonNode targets) {
        var sources = new ArrayList<Source>();
        for (int index = 0; index < files.size(); index++) {
            var file = files.get(index);
            if (WorkspaceSubtitleImports.subtitleFile(file)) {
                sources.add(new Source(index, file.name(), file.content().getBytes(StandardCharsets.UTF_8),
                        targets.path(Integer.toString(index)).asText(targetId)));
            }
        }
        return sources;
    }

    static long replacements(List<Item> items) {
        return items.stream().filter(Item::ready).filter(Item::overwrite).count();
    }
    static String summary(List<Item> items, int ignored) {
        long ready = items.stream().filter(Item::ready).count();
        long overwrite = replacements(items);
        var summary = new StringBuilder("检查了 " + items.size() + " 份字幕，" + ready + " 份可导入。");
        if (overwrite > 0) summary.append("其中 ").append(overwrite).append(" 份会替换已有字幕。");
        if (ready > 0 && ready < items.size()) summary.append("另有 ").append(items.size() - ready).append(" 份将跳过，原因见下方。");
        if (ignored > 0) summary.append("其余 ").append(ignored).append(" 个附件未参与字幕导入。");
        return summary.toString();
    }
}
