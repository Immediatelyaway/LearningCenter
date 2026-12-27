package io.lingua.workspace.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** No saved papers: resolve membership from current favorites, scope progress to one video. */
@RestController
@RequestMapping("/api/v1/practice/videos/{video}")
public class VideoPractice {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final ReviewScheduler scheduler;

    VideoPractice(JdbcClient jdbc, ObjectMapper mapper, ReviewScheduler scheduler) {
        this.jdbc=jdbc;
        this.mapper=mapper;
        this.scheduler=scheduler;
    }

    record Example(String trackId, long startMs, Long endMs, String learningText, String nativeText) {}
    record Card(String key, String material, String prompt, String meaning, List<Example> examples, Progress progress) {}
    record Deck(String title, boolean playable, boolean localPlayable, List<Card> items) {}
    record Answer(String key, String previous, String attempt, String response) {}
    record Progress(String id, String outcome, Instant dueAt, ReviewScheduler.State state) {}

    private String title(long user,long video,boolean lock) {
        return jdbc.sql("SELECT title FROM video WHERE user_id=? AND id=? AND deleted_at IS NULL"+(lock?" FOR UPDATE":""))
                .params(user,video).query(String.class).optional().orElseThrow(ApiException::notFound);
    }

    // The contexts contain the exact text as saved, even if the active subtitle track has changed.
    private static final String WORDS = """
            SELECT w.id,w.lemma,c.track_id,c.start_ms,c.learning_text,c.native_text,
              CASE WHEN s.start_ms=c.start_ms AND s.learning_text=c.learning_text THEN s.end_ms END AS end_ms,
            """ + ReviewSources.WORD_DEFINITION + """
             AS meaning FROM user_word_context c JOIN user_word w ON w.id=c.user_word_id
             LEFT JOIN subtitle_segment s ON s.id=c.segment_id AND s.track_id=c.track_id
             WHERE c.video_id=:video AND w.user_id=:user AND w.unfavorited_at IS NULL
            """;
    private static final String LINES = """
            SELECT id,snapshot_json FROM favorite_line
            WHERE source_video_id=:video AND user_id=:user AND cancelled_at IS NULL
            """;

    @GetMapping
    @Transactional(readOnly=true)
    public Deck load(Principal principal,@PathVariable long video) {
        long user=Auth.userId(principal);
        String title=title(user,video,false);
        Map<String,Progress> progress=new HashMap<>();
        jdbc.sql("""
                SELECT a.* FROM video_practice_answer a JOIN (
                    SELECT MAX(id) AS latest FROM video_practice_answer
                    WHERE user_id=? AND video_id=? GROUP BY item_key
                ) p ON p.latest=a.id
                """).params(user,video).query((org.springframework.jdbc.core.RowCallbackHandler) rs ->
                    progress.put(rs.getString("item_key"),progress(rs)));
        Map<String,Card> items=new LinkedHashMap<>();
        jdbc.sql(WORDS+" ORDER BY c.created_at DESC,c.id DESC").param("video",video).param("user",user)
                .query((org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    String key="w:"+rs.getString("id");
                    String word=rs.getString("lemma");
                    var card=items.get(key);
                    if (card==null) {
                        card=new Card(key,word.contains(" ")?"PHRASES":"WORDS",word,rs.getString("meaning"),
                                new ArrayList<>(),progress.get(key));
                        items.put(key,card);
                    }
                    card.examples().add(new Example(rs.getString("track_id"),rs.getLong("start_ms"),rs.getObject("end_ms",Long.class),
                            rs.getString("learning_text"),rs.getString("native_text")));
                });
        jdbc.sql(LINES+" ORDER BY created_at DESC,id DESC").param("video",video).param("user",user)
                .query((org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    String key="l:"+rs.getString("id");
                    try {
                        var s=mapper.readValue(rs.getString("snapshot_json"),ReviewSources.Snapshot.class);
                        items.put(key,new Card(key,"LINES",s.learningText(),Objects.toString(s.nativeText(),""),
                                List.of(new Example(s.trackId(),Objects.requireNonNullElse(s.startMs(),0L),s.endMs(),
                                        s.learningText(),s.nativeText())),progress.get(key)));
                    } catch (JsonProcessingException e) { throw new SQLException("Invalid saved caption",e); }
                });
        return jdbc.sql("SELECT "+ReviewSources.PLAYBACK_COLUMNS+" FROM video v WHERE v.id=? AND v.user_id=? AND v.deleted_at IS NULL")
                .params(video,user).query((rs,n)->new Deck(title,rs.getBoolean("media_available"),
                        rs.getBoolean("local_available"),List.copyOf(items.values()))).optional().orElseThrow(ApiException::notFound);
    }

    private Progress progress(ResultSet rs) throws SQLException {
        return new Progress(rs.getString("id"),rs.getString("outcome"),rs.getTimestamp("due_at").toInstant(),
                new ReviewScheduler.State(rs.getInt("interval_minutes"),rs.getInt("streak"),
                        rs.getInt("reviews"),rs.getInt("lapses")));
    }

    private static final String WORD_KEY="SELECT w.lemma FROM user_word_context c JOIN user_word w ON w.id=c.user_word_id "
            +"WHERE w.user_id=? AND c.video_id=? AND w.id=? AND w.unfavorited_at IS NULL LIMIT 1";
    private static final String LINE_KEY="SELECT id FROM favorite_line WHERE user_id=? AND source_video_id=? "
            +"AND id=? AND cancelled_at IS NULL";

    private String material(long user,long video,String key) {
        if (key==null || !key.matches("[wl]:[1-9][0-9]{0,17}")) throw invalid();
        boolean word=key.startsWith("w:");
        String value=jdbc.sql((word?WORD_KEY:LINE_KEY)+" FOR SHARE")
                .params(user,video,Long.parseLong(key.substring(2))).query(String.class)
                .optional().orElseThrow(()->ApiException.conflict("VIDEO_FAVORITES_CHANGED","收藏已变化，请刷新本片自测"));
        return !word?"LINES":value.contains(" ")?"PHRASES":"WORDS";
    }

    private ApiException invalid() {
        return ApiException.badRequest("INVALID_VIDEO_PRACTICE","本次作答无效，请刷新后重试");
    }

    @PostMapping("/answers")
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Progress answer(Principal principal,@PathVariable long video,@RequestBody Answer answer) {
        long user=Auth.userId(principal);
        if (answer.key()==null || answer.attempt()==null || !answer.attempt().matches("[A-Za-z0-9-]{8,64}") || answer.response()==null)
            throw invalid();
        // Serialize per video, then distinguish a lost response from another tab's newer answer.
        title(user,video,true);
        Progress duplicate=jdbc.sql("""
                SELECT * FROM video_practice_answer WHERE user_id=? AND video_id=? AND item_key=? AND attempt=?
                """).params(user,video,answer.key(),answer.attempt()).query((rs,n)->progress(rs)).optional().orElse(null);
        if (duplicate!=null) return duplicate;
        String material=material(user,video,answer.key());
        String outcome=switch (answer.response()) {
            case "known","unknown" -> answer.response();
            default -> {
                if (!material(user,video,answer.response()).equals(material)) throw invalid();
                yield answer.key().equals(answer.response())?"correct":"incorrect";
            }
        };
        Progress previous=jdbc.sql("""
                SELECT * FROM video_practice_answer WHERE user_id=? AND video_id=? AND item_key=? ORDER BY id DESC LIMIT 1
                """).params(user,video,answer.key()).query((rs,n)->progress(rs)).optional().orElse(null);
        if (!Objects.equals(answer.previous(),previous==null?null:previous.id()))
            throw ApiException.conflict("VIDEO_ANSWER_CHANGED","本题已在其他页面作答，请刷新进度");
        Instant now=Instant.now();
        var rating=outcome.equals("known")||outcome.equals("correct") ? ReviewScheduler.Rating.GOOD : ReviewScheduler.Rating.AGAIN;
        var plan=scheduler.schedule(previous==null?ReviewScheduler.State.initial():previous.state(),rating,now);
        var state=plan.state();
        jdbc.sql("""
                INSERT INTO video_practice_answer(user_id,video_id,item_key,material,outcome,attempt,answered_at,due_at,
                                                 interval_minutes,streak,reviews,lapses)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """).params(user,video,answer.key(),material,outcome,answer.attempt(),Timestamp.from(now),Timestamp.from(plan.dueAt()),
                        state.intervalMinutes(),state.streak(),state.reviews(),state.lapses()).update();
        return jdbc.sql("SELECT * FROM video_practice_answer WHERE user_id=? AND video_id=? AND item_key=? AND attempt=?")
                .params(user,video,answer.key(),answer.attempt()).query((rs,n)->progress(rs)).single();
    }
}
