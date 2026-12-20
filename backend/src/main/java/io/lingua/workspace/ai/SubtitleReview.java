package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.subtitle.SubtitleService;
import io.lingua.workspace.subtitle.SubtitleDocument;
import java.util.Comparator;
import java.util.Locale;

/** Score is evidence from recognition, never a verdict. Keep the editable revision in server state. */
record SubtitleReview(String text, ObjectNode details) {
    static SubtitleReview select(SubtitleService.SegmentPage rows, String video, String track, int page,
                                 int size, Double threshold, ObjectNode checked) {
        var selected=rows.items().stream();
        String summary="第 "+page+" 页共检查 "+rows.items().size()+" 条字幕。";
        if (threshold!=null) {
            var sorted=selected.filter(row->row.confidence()!=null && row.confidence()<threshold)
                    .sorted(Comparator.comparingDouble(SubtitleDocument.Segment::confidence)).toList();
            long missing=rows.items().stream().filter(row->row.confidence()==null).count();
            summary+=sorted.size()+" 条低于 "+threshold+"，"+missing+" 条置信度未知。";
            if(sorted.size()>8)summary+="以下是分数最低的 8 条。";
            selected=sorted.stream().limit(8);
        }
        var details=JsonNodeFactory.instance.objectNode().put("videoId",video).put("trackId",track)
                .put("page",page).put("total",rows.total()).put("hasMore",(long)page*size<rows.total());
        var cues=details.putArray("cues");
        var text=new StringBuilder(summary).append("分数仅供复核。\n");
        for(var row:selected.toList()){
            String line=row.learningText()==null?"":row.learningText();
            if(line.length()>1200)line=line.substring(0,1200);
            checked.putObject(row.resourceId()).put("video",video).put("track",track)
                    .put("start",row.startMs()).put("text",line).put("revision",row.revision());
            cues.addObject().put("segmentId",row.resourceId()).put("revision",row.revision())
                    .put("startMs",row.startMs()).put("text",line).put("confidence",row.confidence());
            text.append("\n- ").append(String.format(Locale.ROOT,"%02d:%02d",row.startMs()/60000,row.startMs()/1000%60))
                    .append(" · ").append(row.confidence()==null?"置信度未知":String.format(Locale.ROOT,"参考分 %.2f",row.confidence()))
                    .append("  ").append(line);
        }
        return new SubtitleReview(text.toString(),details);
    }
}
