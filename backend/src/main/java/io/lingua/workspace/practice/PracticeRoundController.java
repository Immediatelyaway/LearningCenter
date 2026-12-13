package io.lingua.workspace.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import io.lingua.workspace.common.TableOrder;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/practice/rounds")
public class PracticeRoundController {
    private static final String SUMMARY = """
            id,title,judge_mode,requested,question_count,submitted,created_at,updated_at
            """;
    private static final Set<String> MODES = Set.of("en-zh", "zh-en", "fill", "self");
    private static final Set<String> STATUSES = Set.of("correct", "incorrect", "known", "unknown", "revealed", "submitted");
    private final JdbcClient db;
    private final ObjectMapper json;

    public PracticeRoundController(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Summary(String id, String title, String judgeMode, int requested, int questionCount,
                   boolean submitted, Instant createdAt, Instant updatedAt) {}
    record Page(List<Summary> items, long total) {}
    record Round(Summary summary, JsonNode settings, JsonNode questions, JsonNode state, int revision) {}
    record Create(@NotBlank @Size(max = 100) String title, @NotNull @Pattern(regexp = "IMMEDIATE|AFTER_SUBMIT") String judgeMode,
                  @Min(1) @Max(100) int requested, @NotNull JsonNode settings, @NotNull JsonNode questions) {}
    record Save(@Min(1) int revision, @NotNull JsonNode state) {}

    @GetMapping
    Page list(Principal principal, @RequestParam(defaultValue = "1") int page, @RequestParam(required = false) String sort) {
        var user = Auth.userId(principal);
        var order = TableOrder.by(sort, Map.of("title", "title", "count", "question_count", "judge", "judge_mode",
                "created", "created_at", "status", "submitted"), "updated_at DESC,id DESC", "id DESC");
        var items = db.sql("SELECT " + SUMMARY + " FROM practice_round WHERE user_id=:user ORDER BY " + order + " LIMIT 20 OFFSET :offset")
                .param("user", user).param("offset", (Math.max(1L, page) - 1) * 20)
                .query((rs, row) -> summary(rs)).list();
        var total = db.sql("SELECT COUNT(*) FROM practice_round WHERE user_id=:user")
                .param("user", user).query(Long.class).single();
        return new Page(items, total);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Round create(Principal principal, @Valid @RequestBody Create input) {
        var user = Auth.userId(principal);
        if (!input.settings().isObject() || input.settings().toString().length() > 32_000
                || !input.questions().isArray() || input.questions().isEmpty() || input.questions().size() > input.requested()
                || input.questions().toString().length() > 1_000_000) throw invalid();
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
            if (id.isBlank() || id.length() > 300 || !ids.add(id) || !MODES.contains(mode)
                    || !nonempty(question, "prompt") || !nonempty(question, "answer") || !nonempty(item, "english")
                    || !nonempty(item, "chinese") || !Set.of("word", "sentence").contains(item.path("kind").asText(""))
                    || !options.isArray() || options.size() > 4) throw invalid();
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
        return find(user, Objects.requireNonNull(key.getKey()).longValue());
    }

    @GetMapping("/{id}")
    Round get(Principal principal, @PathVariable long id) {
        return find(Auth.userId(principal), id);
    }

    @PutMapping("/{id}")
    @Transactional
    Round save(Principal principal, @PathVariable long id, @Valid @RequestBody Save input) {
        long user = Auth.userId(principal);
        var round = find(user, id);
        var state = input.state();
        var position = state.path("position");
        var finished = state.path("finished");
        if (!position.isIntegralNumber() || !position.canConvertToInt() || position.intValue() < 0
                || position.intValue() >= round.summary().questionCount() || !finished.isBoolean()
                || !state.path("responses").isObject() || !state.path("statuses").isObject()
                || state.toString().length() > 450_000) throw invalid();
        var ids = new HashSet<String>();
        round.questions().forEach(question -> ids.add(question.get("id").asText()));
        checkState(state.get("responses"), ids, false);
        checkState(state.get("statuses"), ids, true);
        if (db.sql("""
                UPDATE practice_round SET state=:state, submitted=:submitted, revision=revision+1
                WHERE id=:id AND user_id=:user AND revision=:revision AND submitted=false
                """).param("state", state.toString()).param("submitted", finished.booleanValue())
                .param("id", id).param("user", user).param("revision", input.revision()).update() == 0) {
            throw ApiException.conflict("PRACTICE_CHANGED", "本轮练习已提交或在其他页面更新，请从抽题记录重新打开。");
        }
        return find(user, id);
    }

    private void checkState(JsonNode values, Set<String> ids, boolean statuses) {
        values.fields().forEachRemaining(entry -> {
            var value = entry.getValue();
            if (!ids.contains(entry.getKey()) || !value.isTextual() || value.asText().length() > 4000
                    || (statuses && !STATUSES.contains(value.asText()))) throw invalid();
        });
    }

    private Round find(long user, long id) {
        return db.sql("SELECT " + SUMMARY + ", settings,questions,state,revision FROM practice_round WHERE id=:id AND user_id=:user")
                .param("id", id).param("user", user).query((rs, row) -> new Round(summary(rs),
                        document(rs, "settings"), document(rs, "questions"), document(rs, "state"), rs.getInt("revision")))
                .optional().orElseThrow(ApiException::notFound);
    }

    private Summary summary(ResultSet rs) throws SQLException {
        return new Summary(rs.getString("id"), rs.getString("title"), rs.getString("judge_mode"),
                rs.getInt("requested"), rs.getInt("question_count"), rs.getBoolean("submitted"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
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

    private static ApiException invalid() {
        return ApiException.badRequest("PRACTICE_INVALID", "抽题或者作答数据无效，请重新打开练习。");
    }
}
