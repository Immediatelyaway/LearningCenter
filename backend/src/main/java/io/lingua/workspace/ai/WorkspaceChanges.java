package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.learningplan.PlanService;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.reading.ReadingDocumentStore;
import io.lingua.workspace.study.StudyService;
import io.lingua.workspace.vocabulary.WordbookService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** One validated mutation batch. All identifiers refer to typed results, never to arbitrary model output. */
@Component
class WorkspaceChanges {
    static final String GUIDE="""
            APPLY_CHANGES is a final action, only for explicit user instructions to modify the workspace.
            First look up existing targets. Use only ids from matching typed references. Resolve ambiguity before writing.
            For multiple related changes send ONE batch in order. Never assume the batch succeeded.
            {"tool":"APPLY_CHANGES","business":{"actions":[{"op":"CREATE_FOLDER","name":"Review"},{"op":"MOVE_VIDEO","videoId":"1","folderId":"$new"}]}}
            Allowed op and parameters:
            CREATE_FOLDER(name,folderId optional parent), CREATE_DOCUMENT(name,text,folderId optional) saves editable plain paragraphs,
            MOVE_VIDEO(videoId,folderId), MOVE_DOCUMENT(documentId,folderId), MOVE_FOLDER(sourceFolderId,folderId),
            RENAME_VIDEO(videoId,name), RENAME_FOLDER(sourceFolderId,name), RENAME_DOCUMENT(documentId,name),
            ADD_NOTE(videoId,text,positionMs optional defaults to saved position), SAVE_WORD(name English lemma),
            TAG_VIDEO(videoId,name tag name, created if missing), FAVORITE(videoId), UNFAVORITE(videoId),
            COMPLETE_VIDEO(planId,videoId) or REOPEN_VIDEO(planId,videoId) changes only that plan entry.
            folderId may be "root" or "$new" for the latest folder created in THIS batch.
            Up to 30 actions. For advice, previews or questions do not modify anything. No commands or file paths.
            """;
    enum Op {
        CREATE_FOLDER("新建|创建|建个|建立|create"), CREATE_DOCUMENT("生成|整理|保存|新建|写入|创建|save|create"),
        MOVE_FOLDER("移动|移入|移到|搬到|归类|放入|放到|move"), MOVE_DOCUMENT(MOVE_FOLDER.intent), MOVE_VIDEO(MOVE_FOLDER.intent),
        RENAME_FOLDER("重命名|改名|更名|改成|rename"), RENAME_VIDEO(RENAME_FOLDER.intent), RENAME_DOCUMENT(RENAME_FOLDER.intent),
        ADD_NOTE("笔记|记录|记下|note"), SAVE_WORD("收藏|加入|生词本|save|bookmark"),
        TAG_VIDEO("标签|标记|tag"), FAVORITE("收藏|favorite"), UNFAVORITE("取消收藏|移出收藏|unfavorite"),
        COMPLETE_VIDEO("勾选|标记|标为|完成|complete"), REOPEN_VIDEO("取消勾选|取消完成|未完成|reopen");
        final String intent;
        Op(String intent) {this.intent=intent;}
    }
    record Action(Op op,Long videoId,Long documentId,Long planId,Long sourceFolderId,String folderId,String name,String text,Long positionMs) {}
    record Batch(List<Action> actions,String preview,boolean automatic) {}
    private final LibraryService library;
    private final StudyService study;
    private final WordbookService words;
    private final ReadingDocumentStore docs;
    private final PlanService plans;
    private final ObjectMapper json;
    WorkspaceChanges(LibraryService library,StudyService study,WordbookService words,ReadingDocumentStore docs,PlanService plans,ObjectMapper json) {
        this.library=library; this.study=study; this.words=words; this.docs=docs; this.plans=plans; this.json=json;
    }

    private static ApiException invalid(String reason) {return ApiException.badRequest("AGENT_ACTION_INVALID",reason);}
    private static long id(JsonNode node,String field,String group,JsonNode refs) {
        String value=node.path(field).asText("");
        if (value.matches("[1-9][0-9]{0,17}")) {
            for (var ref:refs) {
                var data=ref.has("data")?ref.path("data"):ref.path("references");
                for (var item:data.path(group)) if (value.equals(item.path("id").asText())) return Long.parseLong(value);
            }
        }
        throw invalid("没有查到可核对的目标，请先查找对应的资源。");
    }

    static boolean enabled(String request) {
        return !request.matches("(?is).*(不要|不用|暂不|无需|别再|仅供|只(?:查|看|读|预览|建议|分析|解释)|如何|怎么|能否|是否|可以吗|do not|don't|how to|preview only).*");
    }
    static List<Action> parse(JsonNode business,String request,JsonNode refs) {
        var rows=business.path("actions");
        if (!enabled(request) || !rows.isArray() || rows.isEmpty() || rows.size()>30 || rows.toString().length()>20000)
            throw invalid("请明确要执行的修改，每批最多 30 项。");
        var actions=new ArrayList<Action>();
        Set<String> seen=new HashSet<>();
        boolean created=false;
        for (var row:rows) {
            Op op;
            try {op=Op.valueOf(row.path("op").asText());}
            catch(IllegalArgumentException e) {throw invalid("不支持这项修改。");}
            if (!Pattern.compile(op.intent,Pattern.CASE_INSENSITIVE).matcher(request).find()
                    || op==Op.FAVORITE && request.contains("取消收藏") || op==Op.COMPLETE_VIDEO && request.matches("(?s).*(未完成|取消完成|取消勾选).*"))
                throw invalid("未收到这项修改的明确指令。");
            boolean video=Set.of(Op.MOVE_VIDEO,Op.RENAME_VIDEO,Op.ADD_NOTE,Op.TAG_VIDEO,Op.FAVORITE,Op.UNFAVORITE,Op.COMPLETE_VIDEO,Op.REOPEN_VIDEO).contains(op);
            boolean doc=op==Op.MOVE_DOCUMENT || op==Op.RENAME_DOCUMENT;
            boolean folder=op==Op.RENAME_FOLDER || op==Op.MOVE_FOLDER;
            boolean move=op==Op.MOVE_VIDEO || op==Op.MOVE_DOCUMENT || op==Op.MOVE_FOLDER;
            boolean plan=op==Op.COMPLETE_VIDEO || op==Op.REOPEN_VIDEO;
            String dest=null;
            if (move || op==Op.CREATE_DOCUMENT || op==Op.CREATE_FOLDER) {
                dest=row.path("folderId").asText(move?"":"root");
                if (!dest.equals("root") && !(dest.equals("$new") && created)) id(row,"folderId","folders",refs);
            }
            if (op==Op.CREATE_FOLDER) created=true;
            String name=move || plan || op==Op.ADD_NOTE || op==Op.FAVORITE || op==Op.UNFAVORITE ? null : field(row,"name",200);
            String text=op==Op.ADD_NOTE || op==Op.CREATE_DOCUMENT ? field(row,"text",12000) : null;
            Long position=null;
            if (op==Op.ADD_NOTE && row.hasNonNull("positionMs")) {
                var value=row.get("positionMs");
                if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong()<0) throw invalid("笔记时间应为非负毫秒数。");
                position=value.asLong();
            }
            var action=new Action(op,video?id(row,"videoId","videos",refs):null,doc?id(row,"documentId","documents",refs):null,
                    plan?id(row,"planId","plans",refs):null,folder?id(row,"sourceFolderId","folders",refs):null,dest,name,text,position);
            if (!seen.add(action.toString())) throw invalid("同一批操作中存在重复项，请合并后重试。");
            actions.add(action);
        }
        return List.copyOf(actions);
    }
    private static String field(JsonNode row,String key,int max) {
        String value=row.path(key).isTextual()?row.path(key).asText().strip():"";
        if (value.isBlank() || value.length()>max || value.contains("\u0000") || key.equals("name") && value.matches("(?s).*\\p{Cc}.*"))
            throw invalid("操作缺少有效的名称或内容。");
        return value;
    }

    Batch preview(long user,List<Action> actions) {
        var descriptions=new ArrayList<String>();
        String last="";
        boolean automatic=true;
        for (var a:actions) {
            String target="",dest="";
            if (a.videoId()!=null) target=label(library.requireVideo(user,a.videoId()),"title");
            if (a.sourceFolderId()!=null) target=label(library.requireFolder(user,a.sourceFolderId()),"name");
            if (a.documentId()!=null) {
                var d=docs.read(user,a.documentId());
                target="「"+d.title()+"」#"+d.id()+" v"+d.revision();
            }
            if (a.folderId()!=null) dest=switch(a.folderId()) {
                case "root" -> "资料库根目录"; case "$new" -> last;
                default -> label(library.requireFolder(user,Long.parseLong(a.folderId())),"name");
            };
            if (a.op()==Op.CREATE_FOLDER) last="新目录「"+a.name()+"」";
            // Require a preview for location/name changes, status changes and model-authored content.
            automatic &= Set.of(Op.CREATE_FOLDER,Op.SAVE_WORD,Op.TAG_VIDEO,Op.FAVORITE).contains(a.op());
            descriptions.add(switch(a.op()) {
                case CREATE_FOLDER -> "在"+dest+"新建文件夹「"+a.name()+"」";
                case CREATE_DOCUMENT -> "在"+dest+"新建文档「"+a.name()+"」\n"+a.text();
                case MOVE_VIDEO,MOVE_DOCUMENT,MOVE_FOLDER -> "移动"+target+" 到"+dest;
                case RENAME_FOLDER,RENAME_VIDEO,RENAME_DOCUMENT -> "将"+target+" 改名为「"+a.name()+"」";
                case ADD_NOTE -> "为"+target+" 添加笔记（"+(a.positionMs()==null?"当前保存的进度":a.positionMs()+" 毫秒")+"）\n"+a.text();
                case TAG_VIDEO -> "为"+target+" 添加标签「"+a.name()+"」";
                case SAVE_WORD -> "收藏英语单词「"+a.name()+"」";
                case FAVORITE,UNFAVORITE -> (a.op()==Op.FAVORITE?"收藏":"取消收藏")+target;
                case COMPLETE_VIDEO,REOPEN_VIDEO -> {
                    var plan=plans.detail(user,a.planId()).plan();
                    if (plan.videos().stream().noneMatch(v->v.available() && v.id().equals(a.videoId().toString()))) throw invalid("该视频不在指定计划中。");
                    yield "在计划「"+plan.title()+"」#"+plan.id()+" 中将"+target+(a.op()==Op.COMPLETE_VIDEO?"标为完成":"改为未完成");
                }
            });
        }
        var lines=new StringBuilder();
        for (int i=0;i<descriptions.size();i++) lines.append(i+1).append(". ").append(descriptions.get(i)).append('\n');
        return new Batch(actions,lines.toString().strip(),automatic);
    }

    private static String label(Map<String,Object> item,String field) {return "「"+item.get(field)+"」#"+item.get("id");}

    @Transactional
    public ObjectNode apply(long user,Batch batch) {
        library.lockUser(user);
        if (!preview(user,batch.actions()).preview().equals(batch.preview())) throw invalid("目标已变化，请重新核对后再操作。");
        Long last=null;
        ObjectNode data=json.createObjectNode().put("count",batch.actions().size());
        for (var a:batch.actions()) {
            Long dest=a.folderId()==null?null:switch(a.folderId()) {
                case "root" -> Long.valueOf(library.rootId(user)); case "$new" -> last; default -> Long.valueOf(a.folderId());
            };
            switch (a.op()) {
                case CREATE_FOLDER -> {
                    var folder=library.createFolder(user,dest,a.name());
                    last=Long.valueOf(folder.get("id").toString());
                    data.withArray("folders").addObject().put("id",last.toString()).put("name",a.name());
                }
                case CREATE_DOCUMENT -> {
                    var body=json.createObjectNode().put("version",1);
                    var blocks=body.putObject("doc").put("type","doc").putArray("content");
                    for (var line:a.text().lines().toList()) {
                        var block=blocks.addObject().put("type","paragraph");
                        if (!line.isBlank()) block.putArray("content").addObject().put("type","text").put("text",line);
                    }
                    var doc=docs.create(user,new ReadingDocumentStore.Create(dest,a.name(),"TXT",body),true);
                    data.withArray("documents").addObject().put("id",doc.id()).put("title",doc.title());
                }
                case MOVE_VIDEO -> library.move(user,List.of(new LibraryService.Item("video",a.videoId())),dest);
                case MOVE_FOLDER -> library.move(user,List.of(new LibraryService.Item("folder",a.sourceFolderId())),dest);
                case MOVE_DOCUMENT -> library.move(user,List.of(new LibraryService.Item("document",a.documentId())),dest);
                case RENAME_VIDEO -> library.updateVideo(user,a.videoId(),a.name(),null,null);
                case RENAME_FOLDER -> library.updateFolder(user,a.sourceFolderId(),a.name(),null);
                case RENAME_DOCUMENT -> {
                    var d=docs.read(user,a.documentId());
                    docs.update(user,a.documentId(),new ReadingDocumentStore.Update(a.name(),d.revision(),d.content()),true);
                }
                case FAVORITE,UNFAVORITE -> library.setVideoFavorite(user,a.videoId(),a.op()==Op.FAVORITE);
                case ADD_NOTE -> study.createNote(user,a.videoId(),new StudyService.NoteInput(a.positionMs()==null?study.progress(user,a.videoId()).positionMs():a.positionMs(),a.text()));
                case SAVE_WORD -> words.add(user,new WordbookService.Save(null,a.name(),"en",null,null));
                case TAG_VIDEO -> {
                    var tag=library.tags(user).stream().filter(t->a.name().equalsIgnoreCase(t.get("name").toString())).findFirst()
                            .orElseGet(()->library.saveTag(user,null,a.name(),null));
                    library.setTags(user,List.of(a.videoId()),List.of(Long.valueOf(tag.get("id").toString())),"ADD");
                }
                case COMPLETE_VIDEO,REOPEN_VIDEO -> plans.setVideoCompletion(user,a.planId(),a.videoId(),a.op()==Op.COMPLETE_VIDEO);
            }
            if (a.videoId()!=null) {
                var v=library.requireVideo(user,a.videoId());
                data.withArray("videos").addObject().put("id",a.videoId().toString()).put("title",v.get("title").toString());
            }
        }
        return data;
    }
}
