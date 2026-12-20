package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.learningplan.PlanController;
import io.lingua.workspace.learningplan.PlanService;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.practice.PracticeDrawService;
import io.lingua.workspace.practice.PracticeRoundController;
import io.lingua.workspace.practice.PracticeRoundService;
import io.lingua.workspace.vocabulary.DictionaryService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
class WorkspaceStudyActions {
    private static final String PREFIX = "^(?:(?:请问|请你|请帮我|我想|帮我|可以|能不能|给我|请)\\s*)*";
    private static final String PRACTICE_VERB = "(?:随机\\s*)?(?:生成|创建|新建|出|抽取|抽|做|来)";
    private static final String PLAN_VERB = "(?:新建|创建|添加|建立|新增|保存)";
    private static final String VOCABULARY_LIST = "雅思|IELTS|四级|CET\\s*-?\\s*4|六级|CET\\s*-?\\s*6|托福|TOEFL|考研|GRE";
    private static final String MODALITY = "英文选中文|英译中|中文选英文|中译英|首字母填空|认识判断|听单词写单词|听台词写句子";
    private static final String PUNCTUATION = "[。！!？?]?";
    private static final Pattern PRACTICE_REQUEST = Pattern.compile(PREFIX + "(?:(?:从|用|根据|基于|为|以|针对|给).{1,140}?)?" + PRACTICE_VERB
            + ".{0,200}(练习|自我检测|自测|测试|测验|习题|选择题|填空题|判断题|个题|道题|套题|组题|份题|出题|[0-9]\\s*题)");
    private static final Pattern PLAN_REQUEST = Pattern.compile(PREFIX + PLAN_VERB + ".{0,160}(?:学习|复习|子)?计划");
    private static final Pattern SIMPLE_PRACTICE = Pattern.compile(PREFIX + PRACTICE_VERB
            + "(?:\\s*(?:一套|一组|一次|一轮))?\\s*(?:[：:]\\s*)?(?:(?<count>\\d{1,4})\\s*(?:个|道|套|题)?\\s*)?"
            + "(?:(?<level>" + VOCABULARY_LIST + ")\\s*)?"
            + "(?:(?:的)?\\s*(?:英语|英文|单词|词汇|互译))*\\s*(?:(?<mode>" + MODALITY + ")\\s*)?"
            + "(?:自我检测|自测|测试的题|测试|测验|练习|题)" + PUNCTUATION + "$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LIST_PRACTICE = Pattern.compile(PREFIX + "从(?<level>" + VOCABULARY_LIST + ")\\s*(?:词表|词库|单词中|词汇中)?\\s*"
            + PRACTICE_VERB + "\\s*(?<count>\\d{1,4})\\s*(?:个|道)?\\s*(?:(?<mode>" + MODALITY + ")\\s*)?"
            + "(?:题|练习|自测)(?:[，,]\\s*创建自测)?" + PUNCTUATION + "$", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUOTED_VIDEO = Pattern.compile("「([^」\n]+)」|“([^”\n]+)”|\"([^\"\n]+)\"|『([^』\n]+)』");
    private static final Pattern VIDEO_SCOPE = Pattern.compile(PREFIX + "(?:从|用|根据|基于|为|以|针对|给)\\s*"
            + "(?:我的)?(?<title>[^，,；;。！？\\n]{1,120}?)(?:这[个部段]|的)?\\s*(?:视频|字幕|台词)");
    private static final Pattern ACTION_VIDEO_SCOPE = Pattern.compile(PREFIX + PRACTICE_VERB
            + "\\s*(?:一套|一组|一轮|一个|一份|\\d{1,4}\\s*(?:道|个|题))?\\s*(?:基于|根据|从|关于|关于我的|用|为)?"
            + "(?<title>[^，,；;。！？\\n]{1,120}?)(?:这[个部段]|的)?\\s*(?:视频|字幕|台词)");
    private static final Pattern LINK_IN_REQUEST = Pattern.compile("(?<![\\w/])/study/([1-9][0-9]{0,17})(?![0-9])");
    private static final Pattern QUOTED_SCOPE = Pattern.compile(PREFIX + "(?:从|用|根据|基于|为|以|针对|给)\\s*[「“\\\"『]");
    private static final Pattern REQUESTED_COUNT = Pattern.compile("(?<![\\d:.])(\\d{1,4})\\s*(?:道|个|题)(?!\\d)");
    private static final Pattern LIST_IN_REQUEST = Pattern.compile(VOCABULARY_LIST, Pattern.CASE_INSENSITIVE);
    private static final Pattern MODE_IN_REQUEST = Pattern.compile(MODALITY);
    private static final Pattern SIMPLE_PLAN = Pattern.compile(PREFIX + PLAN_VERB
            + "\\s*(?:一份|一个)?\\s*(?:英语)?学习计划\\s*[：:]\\s*[「“]?([^，,；;「」“”\\n]{1,160}?)[」”]?\\s*[，,；;]\\s*"
            + "(?:(\\d{4}-\\d{2}-\\d{2})\\s*(?:至|到|~|～|—|–)\\s*)?(\\d{4}-\\d{2}-\\d{2})[。！!？?]?$");
    private static final Pattern RELATIVE_PLAN = Pattern.compile(PREFIX + PLAN_VERB
            + "\\s*(?:一份|一个)?\\s*从今天(?:开始)?[、，,\\s]*(?:持续|为期)?\\s*(\\d{1,3})\\s*天\\s*的\\s*(英语|英文)?学习计划[。！!？?]?$");
    private static final Pattern VIDEO_REFERENCE = Pattern.compile("^/study/([1-9][0-9]{0,17})(?:[?#].*)?$");
    private static final Pattern PARENT_REFERENCE = Pattern.compile("(?:[?&]plan=|计划编号\\s*)([1-9][0-9]{0,17})(?!\\d)");

    record PracticeDraft(String title, Integer count, List<String> sources, List<String> modes, String judgeMode,
                         List<String> levels, List<String> topics, List<String> videos, boolean favoritesOnly) {}
    record VideoPractice(PracticeDraft draft, String target) {}
    record PlanDraft(String title, String startDate, String dueDate, String notes, String parentId, List<String> videos,
                     List<PlanDraft> children) {}
    record PlanWrite(PlanController.Create input, List<PlanWrite> children, List<String> videoTitles) {}
    private record Video(String id, String title) {}

    private final ObjectMapper json;
    private final PracticeDrawService draw;
    private final PracticeRoundService rounds;
    private final PlanService plans;
    private final LibraryService library;
    private final DictionaryService dictionary;

    WorkspaceStudyActions(ObjectMapper json, PracticeDrawService draw, PracticeRoundService rounds,
                          PlanService plans, LibraryService library, DictionaryService dictionary) {
        this.json = json;
        this.draw = draw;
        this.rounds = rounds;
        this.plans = plans;
        this.library = library;
        this.dictionary = dictionary;
    }

    static boolean requestsPractice(String text) {
        String request=text.strip().replaceAll("\\s+"," ");
        return (PRACTICE_REQUEST.matcher(request).find()
                || request.matches(PREFIX+"(?:(?:从|用|根据|基于|为|以|针对|给).{1,140}?)?(?:出题|帮我出题|出.{0,60}道.{0,20}题).*"))
                && !request.matches(".*(?:不要|不用|不需要|无需|别再|不能|如何|怎么|只想了解|只预览|先别|不保存|只看|取消出题).*");
    }
    static boolean requestsPlan(String text) { return PLAN_REQUEST.matcher(text.strip()).find(); }

    JsonNode simplePractice(String text) {
        var match = SIMPLE_PRACTICE.matcher(text.strip());
        if (!match.matches()) {
            match = LIST_PRACTICE.matcher(text.strip());
            if (!match.matches()) return null;
        }
        String level = match.group("level");
        var categories = level == null ? List.<String>of() : List.of(levelCode(level));
        String mode = practiceMode(match.group("mode"));
        if (mode.equals("listen-line")) return null;
        return json.valueToTree(new PracticeDraft((level == null ? "英语" : level) + "词汇自测",
                match.group("count") == null ? 10 : Integer.parseInt(match.group("count")),
                List.of("DICTIONARY"), List.of(mode), "IMMEDIATE", categories, List.of(), List.of(), false));
    }

    VideoPractice videoPractice(String text) {
        String request = text.strip();
        if (!requestsPractice(request)) return null;
        var link = LINK_IN_REQUEST.matcher(request);
        var quoted = QUOTED_VIDEO.matcher(request);
        boolean hasLink = link.find();
        boolean hasQuote = quoted.find();
        boolean mentionsVideo = request.matches("(?s).*(?:视频|字幕|台词|\\.(?:mp4|mov|mkv|webm)).*");
        if (!hasLink && !mentionsVideo && !(hasQuote && QUOTED_SCOPE.matcher(request).find())) return null;
        if (request.matches("(?s).*(?:所有|全部|多个|每个|每部|两部|两个)\\s*视频.*")) return null;
        String target = "";
        String settings = request;
        if (hasLink) {
            target = "/study/" + link.group(1);
            settings = omit(request, link.start(), link.end());
        } else if (hasQuote) {
            for (int group = 1; group <= quoted.groupCount(); group++) {
                if (quoted.group(group) != null) target = quoted.group(group).strip();
            }
            settings = omit(request, quoted.start(), quoted.end());
            if (quoted.find()) return null;
        } else {
            var scope = VIDEO_SCOPE.matcher(request);
            if (!scope.find()) scope = ACTION_VIDEO_SCOPE.matcher(request);
            if (scope.find(0)) {
                target = scope.group("title").strip();
                settings = omit(request, scope.start("title"), scope.end("title"));
            }
        }
        // A deictic reference needs a concrete selection. It must never silently widen to the entire library.
        if (target.matches("(?:我(?:的)?|这|那|该|刚才|当前|此|上面)(?:的|个|部|段|条|一个|一部)?")
                || target.matches("(?:指定|这个|那个|该视频|视频词汇|视频|字幕|台词)")) target = "";
        var levelMatches = LIST_IN_REQUEST.matcher(settings);
        var levels = new LinkedHashSet<String>();
        while (levelMatches.find()) levels.add(levelCode(levelMatches.group()));
        var modeMatches = MODE_IN_REQUEST.matcher(settings);
        var modes = new LinkedHashSet<String>();
        while (modeMatches.find()) modes.add(practiceMode(modeMatches.group()));
        if (modes.isEmpty()) modes.add("en-zh");
        var count = REQUESTED_COUNT.matcher(settings);
        var sources = new ArrayList<String>();
        if (modes.stream().anyMatch(mode -> !mode.equals("listen-line"))) sources.add("VIDEO_WORDS");
        if (modes.contains("listen-line")) sources.add("VIDEO_LINES");
        return new VideoPractice(new PracticeDraft(modes.contains("listen-line") ? "视频听写自测" : "视频词汇自测",
                count.find() ? Integer.parseInt(count.group(1)) : 10, sources, List.copyOf(modes), settings.contains("提交后判题") ? "AFTER_SUBMIT" : "IMMEDIATE",
                List.copyOf(levels), List.of(), List.of(), settings.matches("(?s).*只(?:选择|用|抽|看|从)?(?:已)?收藏.*")), target);
    }

    private static String omit(String content, int start, int end) {
        return content.substring(0, start) + " " + content.substring(end);
    }

    private static String practiceMode(String mode) {
        return switch (mode) {
            case "中文选英文", "中译英" -> "zh-en";
            case "首字母填空" -> "fill";
            case "认识判断" -> "self";
            case "听单词写单词" -> "listen-word";
            case "听台词写句子" -> "listen-line";
            case null, default -> "en-zh";
        };
    }

    JsonNode simplePlan(String text) {
        var match = SIMPLE_PLAN.matcher(text.strip());
        if (match.matches()) {
            return json.valueToTree(new PlanDraft(match.group(1).strip(), match.group(2), match.group(3), "",
                    null, List.of(), List.of()));
        }
        match = RELATIVE_PLAN.matcher(text.strip());
        if (!match.matches()) return null;
        int days = Integer.parseInt(match.group(1));
        if (days < 1) throw invalid("计划天数应至少为 1 天。");
        LocalDate today = today();
        return json.valueToTree(new PlanDraft("英语学习计划", today.toString(), today.plusDays(days - 1).toString(),
                "", null, List.of(), List.of()));
    }

    static LocalDate today() { return LocalDate.now(ZoneId.of("Asia/Shanghai")); }

    PracticeDrawService.Draw practice(long user, JsonNode input) {
        var draft = decode(input, PracticeDraft.class);
        String title = draft.title() == null || draft.title().isBlank() ? "英语自测" : checkedText(draft.title(), 100, "自测名称");
        int count = draft.count() == null ? 10 : draft.count();
        if (count < 1 || count > 100) throw invalid("一轮自测最多 100 题，请指定 1 至 100 题。");
        var modes = list(draft.modes()).isEmpty() ? List.of("en-zh") : list(draft.modes());
        var sources = list(draft.sources()).isEmpty() && !modes.contains("listen-line") ? List.of("DICTIONARY") : list(draft.sources());
        if (modes.contains("listen-line") && !sources.contains("VIDEO_LINES") && !sources.contains("FAVORITE_LINES")) {
            throw invalid("听台词写句子需要选择视频台词或收藏台词。");
        }
        var judge = draft.judgeMode() == null ? "IMMEDIATE" : draft.judgeMode();
        if (!List.of("IMMEDIATE", "AFTER_SUBMIT").contains(judge)) throw invalid("请选择边做边判题或提交后判题。");
        var videos = resolveVideos(user,list(draft.videos()));
        var topics = categoryCodes(list(draft.topics()), true);
        var levels = categoryCodes(list(draft.levels()), false);
        return new PracticeDrawService.Draw(title, judge, count, new PracticeDrawService.Settings(sources,
                videos.stream().map(Video::id).toList(), topics, levels, draft.favoritesOnly(), modes, null, false));
    }

    List<PracticeDrawService.Draw> separatePractices(long user,JsonNode input) {
        var draft=decode(input,PracticeDraft.class);
        var videos=resolveVideos(user,list(draft.videos()));
        if(videos.size()!=draft.videos().size())throw invalid("多个标题指向了同一视频，请核对每套题的来源。");
        var draws=new ArrayList<PracticeDrawService.Draw>();
        for(var video:videos){
            ObjectNode scoped=input.deepCopy();
            scoped.put("title",AgentText.limit(video.title(),88)+" · 自测");
            scoped.putArray("videos").add("/study/"+video.id());
            draws.add(practice(user,scoped));
        }
        return draws;
    }

    PlanWrite plan(long user, JsonNode input, String request) {
        var draft = decode(input, PlanDraft.class);
        String parent = draft.parentId();
        if (parent != null && !parent.isBlank()) {
            var matcher = PARENT_REFERENCE.matcher(request);
            if (!matcher.find() || !parent.equals(matcher.group(1))) throw invalid("请提供主计划的链接或计划编号。");
            plans.detail(user, Long.parseLong(parent));
        } else {
            parent = null;
        }
        return plan(user, draft, parent, null, 1, new int[1]);
    }

    private PlanWrite plan(long user, PlanDraft draft, String parent, LocalDate parentDue, int depth, int[] total) {
        if (draft == null || ++total[0] > 30 || depth > 8) throw invalid("每次最多创建 30 项计划，计划最多嵌套 8 层。");
        String title = checkedText(draft.title(), 160, "计划名称");
        var due = draft.dueDate() == null || draft.dueDate().isBlank() ? parentDue : date(draft.dueDate());
        if (due == null) throw invalid("请补充计划的结束日期，例如 2027-01-05。");
        var start = draft.startDate() == null || draft.startDate().isBlank() ? due : date(draft.startDate());
        if (start.isAfter(due)) {
            throw invalid("开始日期须早于或等于结束日期。");
        }
        String notes = draft.notes() == null || draft.notes().isBlank() ? "" : checkedText(draft.notes(), 4000, "计划备注");
        var videos = resolveVideos(user, list(draft.videos()));
        var children = new ArrayList<PlanWrite>();
        for (var child : list(draft.children())) children.add(plan(user, child, null, due, depth + 1, total));
        return new PlanWrite(new PlanController.Create(title, notes, start, due, parent, videos.stream().map(Video::id).toList()),
                List.copyOf(children), videos.stream().map(Video::title).toList());
    }

    PracticeRoundController.Create preparePractice(long user, PracticeDrawService.Draw input) { return draw.prepare(user,input); }

    ObjectNode savePractice(long user, PracticeRoundController.Create input) {
        var summary = rounds.create(user,input).summary();
        return json.createObjectNode().put("practiceRoundId", summary.id()).put("title", summary.title())
                .put("requested", summary.requested()).put("questionCount", summary.questionCount())
                .put("href", "/practice?round=" + summary.id());
    }

    ObjectNode savePlan(long user, PlanWrite write) {
        var plan = savePlan(user,write,write.input().parentId());
        return json.createObjectNode().put("planId", plan.id()).put("title", plan.title()).put("startDate", plan.startDate().toString())
                .put("dueDate", plan.dueDate().toString()).put("subplanCount", childCount(write))
                .put("href", "/plans?date=" + plan.startDate() + "&plan=" + plan.id());
    }

    private PlanService.Plan savePlan(long user, PlanWrite write, String parent) {
        var input = write.input();
        var created = plans.create(user, new PlanController.Create(input.title(),input.notes(),input.startDate(),input.dueDate(),parent,input.videoIds()));
        for (var child : write.children()) savePlan(user,child,created.id());
        return created;
    }

    static String practicePreview(PracticeDrawService.Draw input) {
        var settings = input.settings();
        var sources = settings.sources().stream().map(source -> switch (source) {
            case "DICTIONARY" -> "公共词库";
            case "VIDEO_WORDS" -> "视频词汇";
            case "FAVORITE_WORDS" -> "收藏单词";
            case "FAVORITE_LINES" -> "收藏台词";
            case "VIDEO_LINES" -> "视频台词";
            default -> source;
        }).toList();
        var modes = settings.modes().stream().map(mode -> switch (mode) {
            case "en-zh" -> "英文选中文";
            case "zh-en" -> "中文选英文";
            case "fill" -> "首字母填空";
            case "self" -> "认识判断";
            case "listen-word" -> "听单词写单词";
            case "listen-line" -> "听台词写句子";
            default -> mode;
        }).toList();
        return "「" + input.title() + "」，抽取 " + input.requested() + " 题。"
                + "题源为" + String.join("、",sources) + "，题型为" + String.join("、",modes) + "。"
                + (settings.levelCodes().isEmpty() ? "" : " 词表 " + String.join("、", settings.levelCodes()) + "。")
                + (settings.topicCodes().isEmpty() ? "" : " 主题 " + String.join("、", settings.topicCodes()) + "。")
                + (settings.videoIds().isEmpty() ? "" : " 已选 " + settings.videoIds().size() + " 个视频。")
                + (settings.favoritesOnly() ? " 视频词汇只抽已收藏单词。" : "");
    }

    static String planPreview(PlanWrite write) {
        var input = write.input();
        return "「" + input.title() + "」，" + input.startDate() + " 至 " + input.dueDate() + "。"
                + (write.children().isEmpty() ? "" : "包括 " + childCount(write) + " 项子计划（"
                + String.join("、",write.children().stream().map(item -> item.input().title()).toList()) + "）。")
                + (write.videoTitles().isEmpty() ? "" : "关联视频 " + String.join("、", write.videoTitles()) + "。");
    }

    private static int childCount(PlanWrite write) {
        return write.children().stream().mapToInt(child -> 1 + childCount(child)).sum();
    }

    private List<String> categoryCodes(List<String> requested, boolean topics) {
        if (requested.isEmpty()) return List.of();
        var categories = dictionary.categories();
        var matched = new LinkedHashSet<String>();
        for (String requestedName : requested) {
            if (requestedName == null) throw invalid("词表或主题名称不完整。");
            var category = categories.stream().filter(item -> topics == (item.code().startsWith("TOPIC_") || item.code().startsWith("DOMAIN_") || item.code().startsWith("PHRASE_")))
                    .filter(item -> item.code().equalsIgnoreCase(levelCode(requestedName)) || item.name().equals(requestedName.strip()))
                    .findFirst().orElseThrow(() -> invalid("没有找到「" + requestedName + "」对应的" + (topics ? "主题。" : "词表。")));
            matched.add(category.code());
        }
        return List.copyOf(matched);
    }

    private static String levelCode(String name) {
        return switch (name.toUpperCase(Locale.ROOT).replaceAll("[\\s-]+", "")) {
            case "雅思","IELTS" -> "IELTS";
            case "四级","大学英语四级","CET4" -> "CET4";
            case "六级","大学英语六级","CET6" -> "CET6";
            case "托福","TOEFL" -> "TOEFL";
            case "考研","考研英语","POSTGRAD" -> "POSTGRAD";
            case "GRE" -> "GRE";
            default -> name.strip();
        };
    }

    private List<Video> resolveVideos(long user, List<String> names) {
        if (names.size() > 30) throw invalid("每次请为一个项目选择至多 30 个视频。");
        return names.stream().distinct().map(name -> resolveVideo(user, name)).distinct().toList();
    }

    private Video resolveVideo(long user, String name) {
        name = checkedText(name, 200, "视频名称");
        var direct = VIDEO_REFERENCE.matcher(name);
        if (direct.matches()) return video(library.requireVideo(user, Long.parseLong(direct.group(1))));
        var page = library.search(user,new LibraryService.Search(name,null,null,null,null,null,null,null,
                null,null,null,null,null,null,"name_asc",1,100));
        var candidates = json.valueToTree(page).path("items");
        var exact = new ArrayList<JsonNode>();
        for (var item : candidates) if (name.equalsIgnoreCase(item.path("title").asText())) exact.add(item);
        if (exact.size() == 1) return jsonVideo(exact.getFirst());
        if (exact.isEmpty() && ((Number) page.get("total")).intValue() == 1
                && candidates.get(0).path("title").asText().toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT))) {
            return jsonVideo(candidates.get(0));
        }
        String problem = candidates.isEmpty() ? "没有找到视频「" + name + "」。" : "「" + name + "」不能唯一确定视频。";
        throw invalid(problem + "请用完整标题或视频链接指定。");
    }

    private static Video video(Map<String,Object> source) { return new Video(String.valueOf(source.get("id")),String.valueOf(source.get("title"))); }
    private static Video jsonVideo(JsonNode source) { return new Video(source.path("id").asText(),source.path("title").asText()); }
    private static <T> List<T> list(List<T> items) { return items == null ? List.of() : items; }

    private static String checkedText(String input, int limit, String label) {
        if (input == null || input.isBlank() || input.length() > limit) throw invalid("请填写有效的" + label + "（最多 " + limit + " 个字符）。");
        return input.strip();
    }

    private static LocalDate date(String value) {
        try {
            LocalDate date = LocalDate.parse(value);
            if (date.getYear() >= 1000 && date.getYear() <= 9999) return date;
        } catch (DateTimeParseException ignored) {}
        throw invalid("计划日期应为有效的年月日，例如 2027-01-05。");
    }

    private <T> T decode(JsonNode input, Class<T> type) {
        if (input == null || !input.isObject()) throw invalid("还需要补充这项操作的具体设置。");
        try {
            return json.convertValue(input,type);
        } catch (IllegalArgumentException malformed) {
            throw invalid("没有识别到完整的设置，请说明题源与题数，或计划名称与开始、结束日期。");
        }
    }

    private static ApiException invalid(String message) { return ApiException.badRequest("STUDY_ACTION_INVALID",message); }
}
