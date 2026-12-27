package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import io.lingua.workspace.review.ReviewProgress;
import java.security.Principal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

/** Generate a bounded daily plan. The model never receives the user's media or direct navigation targets. */
@RestController
@RequestMapping("/api/v1/review")
class DailyCoach {
    enum Focus { BALANCED, VOCABULARY, LISTENING, SPEAKING }
    record Request(String timeZone, Focus focus, int minutes, String modelId, boolean lite, List<String> levels) {}
    record Step(String action, int minutes, String instruction) {}
    record Plan(LocalDate date, Focus focus, int minutes, boolean ai, String reason, String videoId, List<Step> steps) {}
    record Material(String id, boolean hasSpeech) {}
    record Signals(int again, int hard, int good, int easy, long listeningMinutes, long due, long reviewedToday) {}

    private final ReviewProgress progress;
    private final JdbcClient jdbc;
    private final ProviderService providers;
    private final OpenAiClient ai;
    private final ObjectMapper json;

    DailyCoach(ReviewProgress progress, JdbcClient jdbc, ProviderService providers, OpenAiClient ai, ObjectMapper json) {
        this.progress=progress;
        this.jdbc=jdbc;
        this.providers=providers;
        this.ai=ai;
        this.json=json;
    }

    @PostMapping("/daily-plan")
    Plan create(Principal principal, @RequestBody Request input) {
        long user = Auth.userId(principal);
        if (input.focus()==null || input.minutes()<5 || input.minutes()>60
                || input.levels()!=null && (input.levels().size()>12 || input.levels().stream()
                .anyMatch(s -> s==null || !s.matches("[A-Z0-9_]{1,32}")))) {
            throw ApiException.badRequest("INVALID_DAILY_PLAN","请选择学习方向和 5 至 60 分钟的学习时间");
        }
        var report=progress.report(user,input.timeZone());
        var days=report.days().reversed().stream().limit(7).toList();
        var signals=new Signals(days.stream().mapToInt(ReviewProgress.Day::again).sum(),
                days.stream().mapToInt(ReviewProgress.Day::hard).sum(), days.stream().mapToInt(ReviewProgress.Day::good).sum(),
                days.stream().mapToInt(ReviewProgress.Day::easy).sum(),
                days.stream().mapToLong(ReviewProgress.Day::watchedMs).sum()/60000,
                report.overview().due(),report.overview().distinctCards());
        // For speaking, prefer a resource which has usable English lines, even
        // if the learner has more recently opened a video without subtitles.
        var material=jdbc.sql("""
                SELECT v.id, CASE WHEN EXISTS (
                  SELECT 1 FROM subtitle_track t JOIN subtitle_segment c ON c.track_id=t.id
                  WHERE t.user_id=v.user_id AND t.video_id=v.id AND t.id=v.corpus_track_id
                    AND t.status='READY' AND LOWER(t.learning_language) LIKE 'en%'
                    AND c.status='final' AND LENGTH(TRIM(c.learning_text))>0
                ) THEN 1 ELSE 0 END AS has_speech
                FROM video v LEFT JOIN study_progress s ON s.video_id=v.id AND s.user_id=v.user_id
                WHERE v.user_id=? AND v.deleted_at IS NULL AND v.media_status='READY'
                ORDER BY
                """ + (input.focus()==Focus.SPEAKING ? " has_speech DESC, " : "")
                + " s.last_studied_at DESC,v.updated_at DESC,v.id DESC LIMIT 1")
                .param(user).query((rs,n)->new Material(rs.getString(1),rs.getBoolean(2)))
                .optional().orElse(new Material(null,false));
        boolean favorites = jdbc.sql("""
                SELECT CASE WHEN EXISTS(SELECT 1 FROM user_word WHERE user_id=? AND unfavorited_at IS NULL)
                  OR EXISTS(SELECT 1 FROM favorite_line WHERE user_id=? AND cancelled_at IS NULL) THEN 1 ELSE 0 END
                """).params(user,user).query(Integer.class).single()==1;
        return plan(user,input,report.overview().date(),signals,material,favorites);
    }

    Plan plan(long user, Request input, LocalDate date, Signals signals, Material material, boolean favorites) {
        String video=material.id();
        var actions = new LinkedHashMap<String,String>();
        if (signals.due()>0) actions.put("REVIEW","先不看释义，回想到期卡片。遇到忘记的内容就标记，稍后再练。");
        if (video!=null) {
            String task=material.hasSpeech() ? "听一小段，先关字幕听，再对照原文核对没听清的地方。" : "听一小段，记下关键词，重听一次并试着复述大意。";
            if (input.focus()==Focus.SPEAKING) task=material.hasSpeech()
                    ? "在字幕时间下方点麦克风，先听原声，再跟读并回放，对照重音和停顿。"
                    : "选一小段，听清一句后暂停，模仿重音和停顿复述两遍。";
            actions.put("LISTEN",task);
        }
        if (video==null) actions.put("LIBRARY","在资料库选一段感兴趣的英语音视频，听第一遍时只抓大意。");
        if (favorites && !input.lite()) actions.put("PRACTICE","用收藏内容做一次小测，找出需要再练的单词或台词。");
        if (favorites) actions.put("FAVORITES","从收藏里找一句用得上的表达，换个场景造句并大声读出来。");
        else actions.put("WORDS","在公共词库查找一个刚遇到的词，读出例句，把值得复习的词收藏起来。");
        if (input.modelId()==null || input.modelId().isBlank()) {
            return local(date,input,signals,video,actions);
        }
        var model=providers.snapshot(user,ProviderService.numericId(input.modelId()),"ASSISTANT");
        var connection=providers.checkedConnection(user,model,"ASSISTANT");
        var usage=new OpenAiClient.UsageContext(user,null,Long.valueOf(model.providerId()),model.providerName(),"DAILY_PLAN");
        var data=json.createObjectNode().put("focus",input.focus().name()).put("minutes",input.minutes());
        data.set("levels",json.valueToTree(input.levels()==null ? List.of() : input.levels()));
        data.set("last7Days",json.valueToTree(signals));
        data.set("actions",json.valueToTree(actions));
        String prompt="""
                你是映语的私人英语教师。根据学习目标、近七天自评次数和音视频分钟数、今日已复习张数、
                当前到期量，制定今天剩余时间的可行安排。仅选择 actions 中实际可执行的操作，不虚构素材、水平或正确率。
                SPEAKING 侧重模仿复述，LISTENING 侧重精听，VOCABULARY 侧重主动回忆。不要重复同一操作。
                若 REVIEW 可用必须安排。只有 1 至 3 步。每步用一句中文给出练习方法和可验证的小目标，
                用正整数 weight 表示相对时长，程序会分配分钟。不要写网址、具体分钟或格式标记。
                仅返回 JSON 对象 {"reason":"选择这些任务的具体依据","steps":[{"action":"操作代码","weight":2,"instruction":"具体做法"}]}。
                数据如下
                """+data;
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(48);
        Runnable check=()->{
            if (Thread.currentThread().isInterrupted() || System.nanoTime()>=deadline) {
                throw new ApiException(org.springframework.http.HttpStatus.GATEWAY_TIMEOUT,"DAILY_PLAN_TIMEOUT",
                        "模型响应较慢，请重试或使用本地安排。");
            }
        };
        var output=ModelCalls.run(connection,true,check,ignored->{},attempt ->
                ModelCalls.object(json,ai.structured(connection,model.modelIdentifier(),attempt.prompt(prompt),
                        List.of(),usage,check,attempt.jsonMode()),node->valid(node,actions),
                        "模型给出的学习安排不完整，请重试或使用本地安排。"));
        var choices=new ArrayList<Step>();
        for (var item:output.path("steps")) choices.add(new Step(item.path("action").asText(),
                item.path("weight").intValue(),item.path("instruction").asText().strip()));
        return new Plan(date,input.focus(),input.minutes(),true,output.path("reason").asText().strip(),
                video,allocate(choices,input.minutes()));
    }

    static boolean valid(JsonNode node, Map<String,String> actions) {
        var steps=node.path("steps");
        if (!text(node.path("reason")) || !steps.isArray() || steps.isEmpty() || steps.size()>3) return false;
        var seen=new HashSet<String>();
        for (var item:steps) {
            var action=item.path("action").asText();
            var weight=item.path("weight");
            if (!actions.containsKey(action) || !seen.add(action) || !text(item.path("instruction"))
                    || !weight.isIntegralNumber() || !weight.canConvertToInt()
                    || weight.intValue()<1 || weight.intValue()>100) return false;
        }
        return !actions.containsKey("REVIEW") || seen.contains("REVIEW");
    }

    private static boolean text(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank() && node.asText().length()<=180
                && !node.asText().contains("://");
    }

    static Plan local(LocalDate date, Request input, Signals data, String video, Map<String,String> actions) {
        var choices=new ArrayList<Step>();
        boolean difficult=data.again()+data.hard()>data.good()+data.easy();
        boolean speaking=input.focus()==Focus.SPEAKING;
        boolean words=input.focus()==Focus.VOCABULARY;
        String reason=data.due()>0 ? "现在有 "+data.due()+" 张到期，先做主动回忆。" :
                data.reviewedToday()>0 ? "今天已复习 "+data.reviewedToday()+" 张，接下来试着活用这些表达。" :
                data.listeningMinutes()==0 ? "今天没有到期卡片，先熟悉一小段素材，再挑一句自己能用的话。" :
                "近 7 天已听 "+data.listeningMinutes()+" 分钟，今天挑一句听过的话，换个场景说一遍。";
        if (actions.containsKey("REVIEW")) choices.add(new Step("REVIEW",difficult||words?4:2,actions.get("REVIEW")));
        String listening=video!=null?"LISTEN":"LIBRARY";
        String practice=words && actions.containsKey("PRACTICE")?"PRACTICE":actions.containsKey("FAVORITES")?"FAVORITES":"WORDS";
        if (words) choices.add(new Step(practice,3,actions.get(practice)));
        if (choices.size()<2 || input.minutes()>=10) choices.add(new Step(listening,speaking||input.focus()==Focus.LISTENING?4:2,actions.get(listening)));
        if (!words && (choices.size()<2 || input.minutes()>=10)) choices.add(new Step(practice,1,actions.get(practice)));
        return new Plan(date,input.focus(),input.minutes(),false,reason,video,allocate(choices,input.minutes()));
    }

    // Reserve one minute per task before apportioning the remaining whole minutes.
    static List<Step> allocate(List<Step> weights, int minutes) {
        int total=weights.stream().mapToInt(Step::minutes).sum();
        int available=minutes-weights.size(), cumulative=0, assigned=0;
        var result=new ArrayList<Step>();
        for (var step:weights) {
            cumulative+=step.minutes();
            int target=(int)Math.round((double)available*cumulative/total);
            result.add(new Step(step.action(),1+target-assigned,step.instruction()));
            assigned=target;
        }
        return List.copyOf(result);
    }
}
