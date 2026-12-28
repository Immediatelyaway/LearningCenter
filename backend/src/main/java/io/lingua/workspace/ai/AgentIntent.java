package io.lingua.workspace.ai;

import io.lingua.workspace.ai.AgentPlan.Source;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static io.lingua.workspace.ai.AgentText.limit;

/** Parses literal requests and decides which actions the user actually requested. No I/O. */
final class AgentIntent {
    private AgentIntent() {}

    private static final Pattern LIBRARY_COUNT = Pattern.compile(
            "^(?:(?:统计|查一下|查看)(?:一下)?(?:我的)?(?:资料库(?:里|中|内|的)?)?视频(?:的)?(?:总数|数量)"
            + "|(?:我的?(?:资料库(?:里|中|内)?)?|资料库(?:里|中|内)?|这(?:里|个资料库))?(?:(?:目前|现在|一共|总共|已经|已)\\s*)*"
            + "(?:上传了?|有|存了?|保存了?)?(?:(?:一共|总共|目前|现在)\\s*)*(?:多少|几)(?:个|条|部|段|份)?视频"
            + "|(?:我的?)?(?:资料库)?(?:视频)(?:的)?(?:数量|总数)(?:是)?(?:多少|几(?:个|部|条))?)$");
    private static final Pattern LIBRARY_BROWSE = Pattern.compile(
            "^(?:打开|浏览|查看|列出)(?:我的)?资料库$|^(?:(?:我的?)?资料库(?:里|中|内)?|我)?(?:有)?(?:哪些|什么)视频$|^我的视频有哪些$");
    private static final Pattern SIMPLE_REQUEST = Pattern.compile(
            "^(查找视频|搜索视频|查找字幕|搜索字幕|在台词中搜索|在个人语料中查找|查看字幕|总结视频|总结字幕|识别字幕|智能识别字幕|识别音频字幕|转写音频|识别音频|"
            + "查看视频词汇|视频词汇统计|上传(?:附件中的|这个)?视频|总结附件|查看文件夹|列出文件夹|列出目录|浏览目录|视频详情|查看视频详情|查看笔记|学习笔记)\\s*[：:]?\\s*(.*)$",
            Pattern.DOTALL);
    private static final Set<String> LANGUAGES = Set.of("en","zh-CN","zh-TW","ja","ko","es","fr","de","pt","it","ru","ar","hi","vi","th","id");
    private static final Map<String, String> LANGUAGE_NAMES = Map.ofEntries(
            Map.entry("英语|英文|English", "en"), Map.entry("简体中文|普通话|中文|Mandarin|Chinese", "zh-CN"),
            Map.entry("繁体中文|繁體中文|Traditional Chinese", "zh-TW"), Map.entry("日语|日文|Japanese", "ja"),
            Map.entry("韩语|韩文|Korean", "ko"), Map.entry("西班牙语|西语|Spanish", "es"),
            Map.entry("法语|法文|French", "fr"), Map.entry("德语|德文|German", "de"),
            Map.entry("葡萄牙语|葡语|Portuguese", "pt"), Map.entry("意大利语|意语|Italian", "it"),
            Map.entry("俄语|俄文|Russian", "ru"), Map.entry("阿拉伯语|阿语|Arabic", "ar"),
            Map.entry("印地语|Hindi", "hi"), Map.entry("越南语|越语|Vietnamese", "vi"),
            Map.entry("泰语|泰文|Thai", "th"), Map.entry("印尼语|印度尼西亚语|Indonesian", "id"));
    private static final String SOURCE_LANGUAGE = "(?:(?:源语言|原声语言|原文语言|source language)(?:\\s*(?:为|是|设为|设置为|is|[:：=]))?|\\bfrom)";
    private static final String TARGET_LANGUAGE = "(?:翻译?成|翻译?为|译成|译为|目标语言(?:\\s*(?:为|是|设为|设置为|[:：=]))?|translate\\s+(?:to|into))";

    record RecognitionLanguages(String source, String target) {}

    static AgentPlan shortcut(String text) {
        String request=text.strip().replaceFirst("^(?:请|帮我|请帮我)+","").replaceFirst("[。！？?]$","");
        // Parse pagination before treating the entire suffix as a search term.
        var pageSuffix=Pattern.compile("^([^：: ]+|.+ )第 *([1-9][0-9]{0,2}) *页$").matcher(request);
        int page=1;
        if (pageSuffix.matches()) {
            page=Integer.parseInt(pageSuffix.group(2));
            request=pageSuffix.group(1).stripTrailing();
        }
        var matcher=Pattern.compile("^(列出文档|查看文档列表|搜索文档|阅读文档|查看文档|查看计划列表|列出计划|查看计划|计划进度|查看生词本|收藏单词列表|查看收藏视频|搜索笔记|查看任务|任务列表|查看标签|列出附件|读取附件|查看附件)(?:[：: ]+(.{1,150}))?$").matcher(request);
        if (!matcher.matches() || compound(request)) return null;
        String query=matcher.group(2)==null?"":matcher.group(2).strip();
        AgentTool tool=switch(matcher.group(1)) {
            case "查看文档","阅读文档" -> query.isEmpty()?AgentTool.LIST_DOCUMENTS:AgentTool.READ_DOCUMENT;
            case "查看计划","计划进度" -> query.isEmpty()?AgentTool.LIST_PLANS:AgentTool.PLAN_DETAILS;
            case "列出计划","查看计划列表" -> AgentTool.LIST_PLANS;
            case "查看生词本","收藏单词列表" -> AgentTool.LIST_WORDS;
            case "查看收藏视频" -> AgentTool.LIST_FAVORITES;
            case "搜索笔记" -> AgentTool.SEARCH_NOTES;
            case "查看任务","任务列表" -> AgentTool.LIST_TASKS;
            case "查看标签" -> AgentTool.LIST_TAGS;
            case "列出附件" -> AgentTool.LIST_FILES;
            case "读取附件","查看附件" -> query.isEmpty()?AgentTool.LIST_FILES:AgentTool.READ_FILE;
            default -> AgentTool.LIST_DOCUMENTS;
        };
        return AgentPlan.of(tool,query).page(page);
    }

    static boolean compound(String text) {
        return text.matches("(?s).*(然后|接着|随后|并且|并(?:把|将|保存|创建|移动|收藏|标记|添加|写入|打上|生成|新建)|再(?:查|看|分析|总结|找|比较|对比|整理)|并(?:分析|对比|比较|查找|总结|整理|给出|解释)|对比|比较|结合).+");
    }

    static boolean looksLikeWorkspaceRequest(String text) {
        return text.matches("(?s).*(资料库|素材库|视频|字幕|台词|笔记|最近学习|词汇|学情|自测|收藏|分析|总结|翻译).*");
    }

    static boolean explicitWrite(AgentTool tool,String text) {
        return switch (tool) {
            case CREATE_PRACTICE -> WorkspaceStudyActions.requestsPractice(text) && !negates(text,"生成|创建|抽题|出题|测试|练习");
            case CREATE_PLAN -> WorkspaceStudyActions.requestsPlan(text) && !negates(text,"创建|新建|添加|保存|计划");
            case RELINK_FOLDER -> localWrite(text,"重新(?:链接|连接|定位)|重连|恢复链接|relink");
            case FAVORITE_VIDEO -> localWrite(text,"收藏") && !text.contains("取消收藏") && text.matches("(?s).*(?:^|请|请把|帮我|并|再|然后|并将其|把它|将其|加入)收藏(?!的|夹中|夹里).*");
            case UNFAVORITE_VIDEO -> localWrite(text,"取消收藏");
            case UPLOAD_VIDEO -> text.contains("上传") && !negates(text,"上传");
            case TRANSLATE_SUBTITLES -> text.contains("字幕") && localWrite(text,"翻译|翻成|译成|译为");
            case RECOGNIZE_VIDEO, BATCH_RECOGNIZE -> recognitionCommand(text);
            default -> false;
        };
    }

    static boolean favoriteTool(AgentTool tool) {
        return tool==AgentTool.FAVORITE_VIDEO || tool==AgentTool.UNFAVORITE_VIDEO;
    }

    private static boolean localWrite(String text, String action) {
        return Pattern.compile(action,Pattern.CASE_INSENSITIVE).matcher(text).find()
                && !negates(text,action) && !text.matches("(?is).*(?:如何|怎么|是否|能否|可以吗|不要|不用|无需|不必|别再|先别|how to|do not|don't|[？?]).*");
    }

    static boolean negates(String text, String action) {
        return text.matches("(?s).*(不要|不用|(?<!识)别(?!的)|不需要|暂不).{0,25}(?:" + action + ").*");
    }

    static boolean recognitionCommand(String text) {
        // Remove status descriptions such as “未识别字幕” before deciding whether the user asked to write.
        String action = "识别|生成|补字幕|加字幕|转写";
        String instruction = text.replaceAll("(?:尚未|还没有|还没|没有|不曾|未|没|已|(?<!不)需要|待)(?:经|智能|自动)*(?:识别|生成|补|加)(?:过|了)?(?:任何|的)?字幕", "字幕");
        boolean audio = instruction.matches("(?s).*(?:音频|录音|播客|语音).*") && instruction.matches("(?s).*(?:转写|识别).*");
        return (instruction.contains("字幕") || audio) && instruction.matches("(?s).*(?:" + action + ").*") && !negates(instruction,action);
    }

    static boolean requestedAction(AgentTool tool,String goal) {
        return tool==AgentTool.SUMMARIZE_VIDEO ? localWrite(goal,"总结|概括|summari[sz]e") : explicitWrite(tool,goal);
    }

    static boolean direct(AgentPlan plan) {
        return Set.of(AgentTool.RELINK_FOLDER,AgentTool.FAVORITE_VIDEO,AgentTool.UNFAVORITE_VIDEO,AgentTool.LIBRARY_OVERVIEW,AgentTool.LIST_FOLDERS,AgentTool.RECENT_VIDEOS,AgentTool.FOLDER_CONTENTS,AgentTool.SEARCH_VIDEOS,
                AgentTool.FIND_SUBTITLES,AgentTool.VIDEO_DETAILS,AgentTool.STUDY_NOTES,AgentTool.VIDEO_VOCABULARY).contains(plan.tool());
    }

    static boolean batchRequest(String text) {
        return text.matches("(?s).*(所有|全部|批量|每个|每部|一键|批次).*") && recognitionCommand(text);
    }

    static String windowsDirectory(String request) {
        var paths=Pattern.compile("[a-zA-Z]:\\\\[^:\\r\\n\"“”「」<>|?*，。；]+").matcher(request);
        if(!paths.find()) return "";
        String path=paths.group().strip().replaceFirst("[,'\u0060]+$","");
        if(paths.find() || path.matches("(?i).*\\.(mp4|mov|webm|mkv|m4v|vtt|srt)$")) return "";
        return path;
    }

    static AgentPlan directoryRequest(String request) {
        if(!explicitWrite(AgentTool.RELINK_FOLDER,request)) return null;
        String path=windowsDirectory(request);
        if(path.isBlank()) return null;
        String goal=request.replace(path,"");
        if(goal.matches("(?s).*(删除|移动|生成|识别|上传|下载|导入|翻译|然后|并且|再帮我).*"))return null;
        var named=Pattern.compile("(?:资料库|资源库)(?:中|里)?(?:的)?[「“']?([^，。；\\n]+?)[」”']?(?:文件夹|目录|的视频)").matcher(goal);
        String name=path.replaceFirst("\\\\+$","");
        name=name.substring(name.lastIndexOf('\\')+1);
        if(named.find() && !named.group(1).matches("已有|所有|全部|已存在"))name=named.group(1).strip();
        else if(goal.matches("(?s).*(?:文件夹|目录).*")){
            var explicit=simple(goal);
            if(explicit.tool()==AgentTool.RELINK_FOLDER && !explicit.query().isBlank())name=explicit.query();
        }
        if(name.contains(":") || name.length()>150 || name.isBlank())return null;
        return AgentPlan.of(AgentTool.RELINK_FOLDER,name);
    }

    static String localDirectory(String request) {
        String windows=windowsDirectory(request);
        if(!windows.isEmpty())return windows;
        var quoted=Pattern.compile("[‘'\"“「【`](/[^\\r\\n]+?)[’'\"”」】`]").matcher(request);
        String found="";
        while (quoted.find()) {
            String path=quoted.group(1);
            if (path.startsWith("/library/") || path.startsWith("/study/")) continue;
            if (!found.isEmpty() && !found.equals(path)) return "";
            found=path;
        }
        if (!found.isEmpty()) return found;
        var plain=Pattern.compile("(?:^|[\\s到为在：:])(/(?!library/|study/)[^\\r\\n，。；]+?)[。]?\\s*$").matcher(request);
        return plain.find()?plain.group(1).strip():"";
    }

    static RecognitionLanguages recognitionLanguages(String text, String plannedSource, String plannedTarget, String preferredSource, String preferredTarget) {
        String intent = text.replaceAll("「[^」]*」|『[^』]*』|“[^”]*”|\\\"[^\\\"]*\\\"","");
        String sourceFallback = intent.matches("(?is).*(源语言|原声|原文|source language|\\bfrom\\b).*")
                ? language(plannedSource,preferredSource) : preferredSource;
        String source = language(languageIn(text,SOURCE_LANGUAGE),sourceFallback);
        if (intent.matches("(?s).*(?:生成|识别|转写)(?:英文|英语)字幕.*")) source="en";
        if (intent.matches("(?s).*(?:生成|识别|转写)中文字幕.*")) source="zh-CN";
        boolean translates = !negates(intent,"翻译|翻成|译成|双语")
                && !intent.matches("(?is).*(不翻译|不译|无需翻译|不生成译文|仅原文|do not translate|don't translate|without translation).*")
                && intent.matches("(?is).*(翻译|翻成|翻为|译成|译为|译文|双语|目标语言|\\btranslate\\b|\\bbilingual\\b).*");
        String target = "";
        if (translates) {
            String explicit = intent.matches("(?s).*(中英双语|英中双语|中文译文).*") ? "zh-CN" : languageIn(text,TARGET_LANGUAGE);
            String targetFallback = Pattern.compile("(?i)" + TARGET_LANGUAGE).matcher(intent).find()
                    ? language(plannedTarget,preferredTarget) : preferredTarget;
            target = language(explicit,targetFallback);
        }
        return new RecognitionLanguages(source,source.equals(target) ? "" : target);
    }

    private static String languageIn(String text, String prefix) {
        for (var names : LANGUAGE_NAMES.entrySet()) {
            String tag = names.getValue();
            if (Pattern.compile("(?i)" + prefix + "\\s*[「『“\\\"]?(?:" + names.getKey() + "|" + tag + ")(?![a-z-])").matcher(text).find()) return tag;
        }
        return "";
    }

    static AgentPlan simple(String text) {
        String request = text.strip().replaceFirst("^(?:(?:请问|请帮我|帮我|我想|请|能否|可以)(?:一下)?\\s*)+", "")
                .replaceFirst("^[，,：:\\s]+", "").replaceFirst("[？?。！!]+$", "").strip();
        if (localWrite(text,"重新(?:链接|连接|定位)|重连|恢复链接|relink") && request.matches("(?is).*(文件夹|目录|folder).*")) {
            var named=Pattern.compile("(?:重新(?:链接|连接|定位)|重连|恢复链接|把|将)\\s*(?:一下)?[「“']?([^，。]+?)[」”']?(?:文件夹|目录)").matcher(request);
            return AgentPlan.of(AgentTool.RELINK_FOLDER,named.find()?named.group(1).strip():"");
        }
        var favorite=Pattern.compile("^(取消收藏|收藏)(?:视频)?[：:\\s]*[「“]?(.+?)[」”]?$").matcher(request);
        if (favorite.matches() && localWrite(text,favorite.group(1)) && !request.startsWith("收藏单词") && !request.startsWith("收藏夹") && !request.startsWith("收藏的")) {
            return AgentPlan.of(favorite.group(1).equals("收藏")?AgentTool.FAVORITE_VIDEO:AgentTool.UNFAVORITE_VIDEO,favorite.group(2).strip());
        }
        String count = request.replaceFirst("^(?:目前|现在|当前|一共|总共)\\s*", "");
        if (LIBRARY_COUNT.matcher(count).matches()) return AgentPlan.of(AgentTool.LIBRARY_OVERVIEW,"");
        if (LIBRARY_BROWSE.matcher(request).matches()) return AgentPlan.of(AgentTool.SEARCH_VIDEOS,"");
        if (request.matches("^(?:我的?|资料库)?(?:里|中|内)?(?:有)?(?:哪些|什么)文件夹$|^(?:查看|列出)(?:所有)?(?:文件夹|目录)$")) {
            return AgentPlan.of(AgentTool.LIST_FOLDERS,"");
        }
        if (request.matches("^(?:我)?最近(?:看过|学过|学习过|学习)(?:的)?(?:有哪些|哪些)?视频$|^查看最近学习$")) {
            return AgentPlan.of(AgentTool.RECENT_VIDEOS,"");
        }
        if (request.matches("(?i)^(?:导出|生成|整理)(?:我的)?资料库(?:视频)?(?:清单|列表)(?:为|成|到)?\\s*(?:word|docx|markdown|md|文档)$")) {
            return new AgentPlan(AgentTool.WRITE_DOCUMENT,"","en","","BALANCED",null,null,Source.LIBRARY,null);
        }
        Matcher matcher = SIMPLE_REQUEST.matcher(request);
        if (!matcher.matches()) return AgentPlan.of(AgentTool.HELP,"");
        AgentTool tool = switch (matcher.group(1)) {
            case "查找视频","搜索视频" -> AgentTool.SEARCH_VIDEOS;
            case "查找字幕","搜索字幕","在台词中搜索","在个人语料中查找" -> AgentTool.FIND_SUBTITLES;
            case "查看字幕" -> AgentTool.READ_SUBTITLES;
            case "查看视频词汇","视频词汇统计" -> AgentTool.VIDEO_VOCABULARY;
            case "列出文件夹","列出目录" -> AgentTool.LIST_FOLDERS;
            case "查看文件夹","浏览目录" -> AgentTool.FOLDER_CONTENTS;
            case "视频详情","查看视频详情" -> AgentTool.VIDEO_DETAILS;
            case "查看笔记","学习笔记" -> AgentTool.STUDY_NOTES;
            case "总结视频","总结字幕" -> AgentTool.SUMMARIZE_VIDEO;
            case "识别字幕","智能识别字幕","识别音频字幕","转写音频","识别音频" -> AgentTool.RECOGNIZE_VIDEO;
            case "总结附件" -> AgentTool.SUMMARIZE_ATTACHMENT;
            case "上传视频","上传附件中的视频","上传这个视频" -> AgentTool.UPLOAD_VIDEO;
            default -> AgentTool.HELP;
        };
        String query = matcher.group(2).strip();
        if (tool == AgentTool.RECOGNIZE_VIDEO) {
            query = query.split("(?i)(?:[，,；;]\\s*(?:" + SOURCE_LANGUAGE + "|" + TARGET_LANGUAGE + "|并(?:翻译|生成译文)|翻译)|并(?:翻译|生成译文))",2)[0].strip();
            return new AgentPlan(tool,limit(query,160),"","","BALANCED",null,null);
        }
        return AgentPlan.of(tool,limit(query,160));
    }

    static String language(String value,String otherwise) { return LANGUAGES.contains(value) ? value : otherwise; }
}
