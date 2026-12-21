package io.lingua.workspace.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.TableOrder;
import io.lingua.workspace.practice.PracticeRoundController.Create;
import io.lingua.workspace.practice.PracticeRoundController.Page;
import io.lingua.workspace.practice.PracticeRoundController.Round;
import io.lingua.workspace.practice.PracticeRoundController.Save;
import io.lingua.workspace.practice.PracticeRoundController.Summary;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PracticeRoundService {
    private static final String FAVORITE = "EXISTS (SELECT 1 FROM practice_bookmark b WHERE b.round_id=practice_round.id AND b.question_no=0)";
    private static final String SUMMARY = """
            id,title,judge_mode,requested,question_count,submitted,created_at,updated_at,
            """ + FAVORITE + " AS favorite";
    private static final Set<String> STATUSES = Set.of("correct", "incorrect", "known", "unknown", "revealed", "submitted");
    private final JdbcClient db;
    private final ObjectMapper json;
    private final PracticeItems items;

    public PracticeRoundService(JdbcClient db, ObjectMapper json, PracticeItems items) {
        this.items = items;
        this.db = db;
        this.json = json;
    }

    public Page list(long user, int page, String sort) {
        return list(user, page, sort, false);
    }

    public Page list(long user, int page, String sort, boolean favoritesOnly) {
        String filter = " FROM practice_round WHERE user_id=:user" + (favoritesOnly ? " AND " + FAVORITE : "");
        var order = TableOrder.by(sort, Map.of("title", "title", "count", "question_count", "judge", "judge_mode",
                "created", "created_at", "status", "submitted"), "updated_at DESC,id DESC", "id DESC");
        var items = db.sql("SELECT " + SUMMARY + filter + " ORDER BY " + order + " LIMIT 20 OFFSET :offset")
                .param("user", user).param("offset", (Math.max(1L, page) - 1) * 20)
                .query((rs, row) -> summary(rs)).list();
        var total = db.sql("SELECT COUNT(*)" + filter)
                .param("user", user).query(Long.class).single();
        return new Page(items, total);
    }

    // Bookmarks remain editable after completion and never change the revision of an answer.
    @Transactional
    public void bookmark(long user, long id, int number, boolean favorite) {
        int count = db.sql("SELECT question_count FROM practice_round WHERE id=? AND user_id=? FOR UPDATE")
                .params(id, user).query(Integer.class).optional().orElseThrow(ApiException::notFound);
        if (number < 0 || number > count) throw invalid();
        db.sql(favorite ? "INSERT IGNORE INTO practice_bookmark(round_id,question_no) VALUES (?,?)"
                : "DELETE FROM practice_bookmark WHERE round_id=? AND question_no=?").params(id, number).update();
    }

    @Transactional
    public void delete(long user, long id) {
        if (db.sql("DELETE FROM practice_round WHERE id=? AND user_id=?").params(id,user).update() == 0) {
            throw ApiException.notFound();
        }
    }

    @Transactional
    public Round create(long user, Create input) {
        if (input.title() == null || input.title().isBlank() || input.title().length() > 100
                || !("IMMEDIATE".equals(input.judgeMode()) || "AFTER_SUBMIT".equals(input.judgeMode()))
                || input.requested() < 1 || input.requested() > 5000
                || input.settings() == null || input.questions() == null
                || !input.settings().isObject() || input.settings().toString().length() > 32_000
                || !input.questions().isArray() || input.questions().isEmpty() || input.questions().size() > input.requested()
                || input.questions().toString().length() > 40_000_000) throw invalid();
        for (var field : List.of("sources", "videoIds", "topicCodes", "levelCodes", "modes")) {
            var values = input.settings().path(field);
            if (!values.isArray()) throw invalid();
            for (var value : values) if (!value.isTextual()) throw invalid();
        }
        if (!input.settings().path("favoritesOnly").isBoolean()) throw invalid();
        var ids = new HashSet<String>();
        for (var question : input.questions()) {
            var id = question.path("id").asText("");
            var mode = question.path("mode").asText("");
            var item = question.path("item");
            var options = question.path("options");
            boolean listening = mode.equals("listen-word") || mode.equals("listen-line");
            if (id.isBlank() || id.length() > 300 || !ids.add(id) || !PracticeDrawService.MODES.contains(mode)
                    || !nonempty(question, "prompt") || !nonempty(question, "answer") || !nonempty(item, "english")
                    || !(listening ? item.path("chinese").isTextual() : nonempty(item, "chinese"))
                    || !Set.of("word", "sentence").contains(item.path("kind").asText(""))
                    || !options.isArray() || options.size() > 4) throw invalid();
            if (listening && !validListeningQuestion(mode, item, options)) throw invalid();
            for (var option : options) if (!option.isTextual() || option.asText().isBlank()) throw invalid();
        }

        var key = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO practice_round(user_id,title,judge_mode,requested,question_count,settings,questions,state)
                VALUES (:user,:title,:judge,:requested,:count,:settings,:questions,:state)
                """).param("user", user).param("title", input.title().strip()).param("judge", input.judgeMode())
                .param("requested", input.requested()).param("count", input.questions().size())
                .param("settings", input.settings().toString()).param("questions", input.questions().toString())
                .param("state", """
                        {"position":0,"responses":{},"statuses":{},"finished":false}
                        """).update(key, "id");
        long id = Objects.requireNonNull(key.getKey()).longValue();
        items.index(id, input.questions(), json.createObjectNode(), Instant.now());
        return find(user, id);
    }

    public Round get(long user, long id) {
        return find(user, id);
    }

    @Transactional
    public Round save(long user, long id, Save input) {
        progress(user, id, input);
        return find(user, id);
    }

    public record Progress(int revision, boolean submitted) {}

    @Transactional
    public Progress progress(long user, long id, Save input) {
        // Avoid reading or transmitting thousands of immutable questions on every answer.
        var previous = db.sql("SELECT state FROM practice_round WHERE user_id=? AND id=? FOR UPDATE")
                .params(user, id).query((rs,n) -> document(rs,"state")).optional().orElseThrow(ApiException::notFound);
        var keys = items.keys(user, id);
        var state = input.state();
        var position = state.path("position");
        var finished = state.path("finished");
        if (!position.isIntegralNumber() || !position.canConvertToInt() || position.intValue() < 0
                || position.intValue() >= keys.size() || !finished.isBoolean()
                || !state.path("responses").isObject() || !state.path("statuses").isObject()
                || state.toString().length() > 25_000_000) throw invalid();
        var ids = new HashSet<>(keys);
        checkState(state.get("responses"), ids, false);
        checkState(state.get("statuses"), ids, true);
        if (db.sql("""
                UPDATE practice_round SET state=:state, submitted=:submitted, revision=revision+1
                WHERE id=:id AND user_id=:user AND revision=:revision AND submitted=false
                """).param("state", state.toString()).param("submitted", finished.booleanValue())
                .param("id", id).param("user", user).param("revision", input.revision()).update() == 0) {
            throw ApiException.conflict("PRACTICE_CHANGED", "本轮练习已提交或在其他页面更新，请从抽题记录重新打开。");
        }
        items.update(id, keys, previous, state);
        return new Progress(input.revision()+1, finished.booleanValue());
    }

    private void checkState(JsonNode values, Set<String> ids, boolean statuses) {
        values.fields().forEachRemaining(entry -> {
            var value = entry.getValue();
            if (!ids.contains(entry.getKey()) || !value.isTextual() || value.asText().length() > 4000
                    || (statuses && !STATUSES.contains(value.asText()))) throw invalid();
        });
    }

    private Round find(long user, long id) {
        var favorites = db.sql("""
                SELECT b.question_no FROM practice_bookmark b JOIN practice_round r ON r.id=b.round_id
                WHERE b.round_id=? AND r.user_id=? AND b.question_no>0 ORDER BY b.question_no
                """).params(id,user).query(Integer.class).list();
        return db.sql("SELECT " + SUMMARY + ", settings,questions,state,revision FROM practice_round WHERE id=:id AND user_id=:user")
                .param("id", id).param("user", user).query((rs, row) -> new Round(summary(rs),
                        document(rs, "settings"), document(rs, "questions"), document(rs, "state"), rs.getInt("revision"), favorites))
                .optional().orElseThrow(ApiException::notFound);
    }

    private Summary summary(ResultSet rs) throws SQLException {
        return new Summary(rs.getString("id"), rs.getString("title"), rs.getString("judge_mode"),
                rs.getInt("requested"), rs.getInt("question_count"), rs.getBoolean("submitted"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getBoolean("favorite"));
    }

    private JsonNode document(ResultSet rs, String field) throws SQLException {
        try {
            return json.readTree(rs.getString(field));
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new SQLException("Invalid persisted practice document", error);
        }
    }

    private static boolean nonempty(JsonNode value, String field) {
        return value.path(field).isTextual() && !value.path(field).asText().isBlank();
    }

    private static boolean validListeningQuestion(String mode, JsonNode item, JsonNode options) {
        if (!options.isEmpty()) return false;
        if (mode.equals("listen-word")) return item.path("kind").asText().equals("word");
        var origin = item.path("origin");
        var start = origin.path("startMs");
        var end = origin.path("endMs");
        return item.path("kind").asText().equals("sentence") && origin.path("videoId").asText().matches("[1-9][0-9]{0,17}")
                && start.isIntegralNumber() && start.canConvertToLong() && start.longValue() >= 0
                && end.isIntegralNumber() && end.canConvertToLong() && end.longValue() > start.longValue()
                && end.longValue() - start.longValue() <= 30_000;
    }

    private static ApiException invalid() {
        return ApiException.badRequest("PRACTICE_INVALID", "抽题或者作答数据无效，请重新打开练习。");
    }
}
