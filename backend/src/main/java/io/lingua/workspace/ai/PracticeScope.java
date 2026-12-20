package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Validate the model's draft against the requested source and grouping before drawing anything. */
record PracticeScope(ObjectNode draft, boolean separate) {
    private static final Pattern SETS = Pattern.compile("([一二两三四五六七八九十]|\\d{1,2})\\s*(?:套|份|组)(?:练习|自测|测试)?题?");
    private static final Pattern TITLES = Pattern.compile("[「『“《\"]([^」』”》\"\\n]+)[」』”》\"]");
    private static final Pattern LIST = Pattern.compile(
            "(?:分别(?:是|为|用|从)?|从|根据|基于|用|针对|在|[（(：:])\\s*([^（()）\\n]{1,400}?)\\s*(?:这[些两二]个视频)?(?:中|里面|里|内|下)(?:我|的|已|所|曾经|之前|自己|在|已被|\\s)*收藏");
    private static final Pattern NUMBER = Pattern.compile("(?:每套|各|每组|每份)?\\s*(\\d{1,3})\\s*(?:道|个)题");
    private static final Pattern RETRY = Pattern.compile("^(?:请|帮我|麻烦)?(?:再试一次|重新尝试|重试|继续|再试试|重新执行|我要授权|我授权|同意授权|授权继续|为什么会这样[，, ]*我要授权)[！!。？?]*$");

    static boolean retry(String text) { return RETRY.matcher(text.strip()).matches(); }

    private static int sets(String goal) {
        var m=SETS.matcher(goal);
        if (!m.find()) return 0;
        String n=m.group(1).replace("两","二");
        return Character.isDigit(n.charAt(0)) ? Integer.parseInt(n) : "〇一二三四五六七八九十".indexOf(n);
    }

    private static List<String> namedVideos(String goal) {
        var titles=new ArrayList<String>();
        var quoted=TITLES.matcher(goal);
        while (quoted.find()) titles.add(quoted.group(1).strip());
        if (titles.size()>1) return titles;
        var match=LIST.matcher(goal);
        if (match.find()) {
            String scope=match.group(1).replaceFirst("^分别(?:是|为|用|从)?","").strip();
            if (scope.matches(".*[、，,].*")) return List.of(scope.split("\\s*[、，,]\\s*"));
            if (scope.matches(".*(?:和|与|以及).*") && sets(goal)==2) return List.of(scope.split("\\s*(?:和|与|以及)\\s*"));
        }
        return titles;
    }

    static boolean separateFavorites(String goal) {
        return sets(goal)>1 && goal.contains("收藏") && namedVideos(goal).size()==sets(goal);
    }

    static PracticeScope from(String goal, JsonNode business) {
        if(!business.isObject())throw ApiException.badRequest("PRACTICE_SCOPE","自测缺少有效的出题设置。");
        ObjectNode draft=business.deepCopy();
        int requested=sets(goal);
        boolean separate=draft.path("separate").asBoolean() || requested>1 ||
                goal.matches("(?s).*(?:分别|各出|各生成|每(?:个|部|段)视频).*");
        draft.remove("separate");
        boolean favorites=goal.matches("(?s).*(?:收藏|生词本).*") &&
                !goal.matches("(?s).*(?:不限于|不只|不含|排除|除了|未)收藏.*");
        if (favorites) {
            boolean words=goal.matches("(?s).*(词汇|单词|生词|词组|短语|收藏的词).*");
            boolean lines=goal.matches("(?s).*(台词|句子|例句|字幕).*");
            if (words || lines) {
                var sources=draft.putArray("sources");
                if(words)sources.add("FAVORITE_WORDS");
                if(lines)sources.add("FAVORITE_LINES");
                draft.put("favoritesOnly",false);
                // A choice needs a distractor of the same kind. Allow self-check when a deck is small.
                if(!goal.matches("(?s).*(选择题|填空|听写|听台词|英译中|中译英|英文选中文|中文选英文|判断题).*"))
                    draft.putArray("modes").add("en-zh").add("self");
            }
        }
        if(separate || favorites) {
            var names=namedVideos(goal);
            if (!names.isEmpty() && (names.size()>1 || draft.path("videos").isEmpty())) {
                var target=draft.putArray("videos");
                names.forEach(target::add);
            }
            if(favorites && draft.path("videos").isEmpty() && goal.matches("(?s).*(?:视频|这[部集段]|里面|中收藏|里收藏).*"))
                throw ApiException.badRequest("PRACTICE_SCOPE","请指定从哪个视频的收藏出题。没有扩大到全部收藏。");
        }
        var count=NUMBER.matcher(goal);
        if(count.find())draft.put("count",Integer.parseInt(count.group(1)));
        else if(requested>1 && !goal.matches("(?s).*\\d+\\s*(?:道|题|个).*"))draft.put("count",10);
        if (separate) {
            int videos=draft.path("videos").size();
            if (videos<2 || requested>1 && requested!=videos)
                throw ApiException.badRequest("PRACTICE_SCOPE","分套出题需要为每套指定一个视频。请补充对应的视频标题或链接。");
            if (videos>30) throw ApiException.badRequest("PRACTICE_SCOPE","一次最多为 30 个视频分别出题。");
            if (draft.path("sources").isEmpty() || draft.path("sources").toString().contains("DICTIONARY"))
                throw ApiException.badRequest("PRACTICE_SCOPE","分视频出题需要指定视频词汇、视频台词或对应的收藏，未使用公共词库。");
        }
        return new PracticeScope(draft,separate);
    }
}
