package io.lingua.workspace.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@Service
public class PracticeItems {
    private final JdbcClient db;
    private final JdbcTemplate batch;
    private final ObjectMapper json;

    public PracticeItems(JdbcClient db, JdbcTemplate batch, ObjectMapper json) {
        this.db = db;
        this.batch = batch;
        this.json = json;
    }

    public record Item(String roundId, String title, int number, String material, String mode, String english,
                       String translation, String outcome, String response, Instant activityAt, boolean favorite) {}
    public record Page(List<Item> items, long total) {}

    void index(long id, JsonNode questions, JsonNode state, Instant at) {
        var rows = new ArrayList<Object[]>();
        for (var q : questions) {
            var item = q.path("item");
            String english = item.path("english").asText();
            String kind = item.path("kind").asText().equals("sentence") ? "LINES"
                    : english.strip().contains(" ") ? "PHRASES" : "WORDS";
            String key = q.path("id").asText();
            rows.add(new Object[]{id, rows.size()+1, key, kind, q.path("mode").asText(), english,
                    item.path("chinese").asText(), state.path("statuses").path(key).asText("unanswered"),
                    state.path("responses").path(key).asText(null), Timestamp.from(at)});
        }
        batch.batchUpdate("""
                INSERT INTO practice_item(round_id,question_no,question_key,material,mode_code,english,translation,
                                          outcome,response,activity_at) VALUES (?,?,?,?,?,?,?,?,?,?)
                """, rows);
    }

    // Read old papers only once, including those created before the per-question history existed.
    private void backfill(long user, long id) {
        db.sql("""
                SELECT questions,state,updated_at FROM practice_round WHERE user_id=? AND id=? FOR UPDATE
                """).params(user,id).query((org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            if (db.sql("SELECT 1 FROM practice_item WHERE round_id=? LIMIT 1").param(id)
                    .query(Integer.class).optional().isPresent()) return;
            try {
                index(id, json.readTree(rs.getString(1)), json.readTree(rs.getString(2)), rs.getTimestamp(3).toInstant());
            } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                throw new SQLException("Invalid practice document", ex);
            }
        });
    }

    List<String> keys(long user, long id) {
        String sql = "SELECT question_key FROM practice_item WHERE round_id=? ORDER BY question_no";
        var keys = db.sql(sql).param(id).query(String.class).list();
        if (!keys.isEmpty()) return keys;
        backfill(user,id);
        return db.sql(sql).param(id).query(String.class).list();
    }

    void update(long id, List<String> keys, JsonNode before, JsonNode after) {
        var changes = new ArrayList<Object[]>();
        for (int i=0; i<keys.size(); i++) {
            String key = keys.get(i);
            var result = after.path("statuses").path(key);
            var answer = after.path("responses").path(key);
            if (!result.equals(before.path("statuses").path(key)) || !answer.equals(before.path("responses").path(key))) {
                changes.add(new Object[]{result.asText("unanswered"), answer.asText(null), id, i+1});
            }
        }
        if (!changes.isEmpty()) batch.batchUpdate("""
                UPDATE practice_item SET outcome=?,response=?,activity_at=CURRENT_TIMESTAMP(3)
                WHERE round_id=? AND question_no=?
                """, changes);
    }

    @Transactional
    public Page list(long user, String material, String result, String query, boolean favorite, int page) {
        var missing = db.sql("""
                SELECT r.id FROM practice_round r WHERE r.user_id=?
                AND NOT EXISTS (SELECT 1 FROM practice_item i WHERE i.round_id=r.id) ORDER BY r.id
                """).param(user).query(Long.class).list();
        for (long id : missing) backfill(user,id);
        var params = new LinkedHashMap<String,Object>();
        params.put("user", user);
        String scope = """
                FROM practice_item i JOIN practice_round r ON r.id=i.round_id
                LEFT JOIN practice_bookmark b ON b.round_id=i.round_id AND b.question_no=i.question_no
                WHERE r.user_id=:user AND i.hidden=FALSE
                """;
        if (!material.isBlank()) {
            scope += " AND i.material=:material";
            params.put("material",material);
        }
        scope += switch (result) {
            case "" -> "";
            case "correct" -> " AND i.outcome IN ('correct','known')";
            case "incorrect" -> " AND i.outcome IN ('incorrect','unknown')";
            case "revealed" -> " AND i.outcome='revealed'";
            case "unanswered" -> " AND i.outcome='unanswered'";
            default -> throw ApiException.badRequest("PRACTICE_INVALID", "筛选条件无效");
        };
        if (favorite) scope += " AND b.question_no IS NOT NULL";
        if (!query.isBlank()) {
            scope += " AND (LOCATE(LOWER(:q),LOWER(i.english))>0 OR LOCATE(:q,i.translation)>0 OR LOCATE(LOWER(:q),LOWER(r.title))>0)";
            params.put("q", query.strip());
        }
        long total = db.sql("SELECT COUNT(*) " + scope).params(params).query(Long.class).single();
        var rows = db.sql("""
                SELECT r.id,r.title,i.question_no,i.material,i.mode_code,i.english,i.translation,i.outcome,
                       i.response,i.activity_at,b.question_no IS NOT NULL AS favorite
                """ + scope + " ORDER BY i.activity_at DESC,r.id DESC,i.question_no LIMIT 30 OFFSET :offset")
                .params(params).param("offset", Math.max(0L,page-1L)*30)
                .query((rs,n)->new Item(rs.getString(1),rs.getString(2),rs.getInt(3),rs.getString(4),rs.getString(5),
                        rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),rs.getTimestamp(10).toInstant(),
                        rs.getBoolean(11))).list();
        return new Page(rows,total);
    }

    public void hide(long user, long round, int number) {
        if (db.sql("""
                UPDATE practice_item SET hidden=TRUE WHERE round_id=? AND question_no=?
                AND round_id IN (SELECT id FROM practice_round WHERE user_id=?)
                """).params(round,number,user).update()==0) throw ApiException.notFound();
    }
}

@RestController
@RequestMapping("/api/v1/practice/results")
class PracticeResultsController {
    private final PracticeItems items;

    PracticeResultsController(PracticeItems items) { this.items=items; }

    @GetMapping
    PracticeItems.Page list(Principal principal, @RequestParam(defaultValue="") String material,
            @RequestParam(defaultValue="") String result, @RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="false") boolean favorite, @RequestParam(defaultValue="1") int page) {
        return items.list(Auth.userId(principal),material,result,q,favorite,page);
    }

    @DeleteMapping("/{round}/{number}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void hide(Principal principal,@PathVariable long round,@PathVariable int number) {
        items.hide(Auth.userId(principal),round,number);
    }
}
