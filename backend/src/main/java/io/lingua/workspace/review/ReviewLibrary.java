package io.lingua.workspace.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** A favorite can be removed independently of its review history. Only capture it on explicit selection. */
@Service
public class ReviewLibrary {
    enum Kind { WORD, PHRASE, LINE }
    record Candidate(String id, String text, String detail) {}
    record Choices(List<Candidate> items, long total, Map<Kind,Long> counts) {}
    record Selection(Kind kind, List<Long> ids) {}
    record Added(int added) {}

    private final JdbcClient jdbc;
    private final ReviewService review;
    private final ReviewSources sources;
    private final ObjectMapper json;

    ReviewLibrary(JdbcClient jdbc, ReviewService review, ReviewSources sources, ObjectMapper json) {
        this.jdbc = jdbc;
        this.review = review;
        this.sources = sources;
        this.json = json;
    }

    private static final String WORDS = """
                FROM user_word w
                WHERE w.user_id=:user AND w.unfavorited_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM review_item i WHERE i.user_id=w.user_id AND i.item_key=CONCAT('word:',w.id))
                """;

    private static String words(Kind kind) {
        return WORDS + (kind == Kind.PHRASE ? " AND LOCATE(' ',w.lemma)>0 " : " AND LOCATE(' ',w.lemma)=0 ");
    }

    private static final String LINES = """
            FROM favorite_line f
            WHERE f.user_id=:user AND f.cancelled_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM review_item i WHERE i.user_id=f.user_id AND i.item_key=f.source_key)
            """;

    @Transactional(readOnly = true)
    public Choices choices(long user, Kind kind, String query, int page) {
        String term = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (kind == null || term.length() > 200) throw invalid();
        boolean line = kind == Kind.LINE;
        String from = line ? LINES : words(kind);
        if (!term.isEmpty()) {
            from += line ? """
                    AND (LOCATE(:term,LOWER(f.snapshot_json->>'$.learningText'))>0
                      OR LOCATE(:term,LOWER(f.snapshot_json->>'$.nativeText'))>0)
                    """ : " AND (LOCATE(:term,LOWER(w.lemma))>0 OR LOCATE(:term,LOWER("
                    + ReviewSources.WORD_DEFINITION + "))>0) ";
        }
        var count = jdbc.sql("SELECT COUNT(*) " + from).param("user", user);
        String fields = line ? "f.id,f.snapshot_json" : "w.id,w.lemma," + ReviewSources.WORD_DEFINITION;
        var items = jdbc.sql("SELECT " + fields + " " + from + " ORDER BY created_at DESC,id DESC LIMIT 20 OFFSET :offset")
                .param("user", user).param("offset", (Math.max(1L, page) - 1L) * 20L);
        if (!term.isEmpty()) {
            count.param("term", term);
            items.param("term", term);
        }
        var rows = items.query((rs, n) -> {
            if (!line) return new Candidate(rs.getString(1), rs.getString(2), rs.getString(3));
            var snapshot = decode(rs.getString(2));
            return new Candidate(rs.getString(1), snapshot.learningText(), snapshot.nativeText());
        }).list();
        // Help first-time learners land in a category which actually has cards.
        if (term.isEmpty() && page<=1) {
            var counts=available(user);
            return new Choices(rows,counts.get(kind),counts);
        }
        return new Choices(rows, count.query(Long.class).single(), Map.of());
    }

    private Map<Kind,Long> available(long user) {
        return jdbc.sql("""
                SELECT COUNT(CASE WHEN LOCATE(' ',w.lemma)=0 THEN 1 END),
                       COUNT(CASE WHEN LOCATE(' ',w.lemma)>0 THEN 1 END),
                       (SELECT COUNT(*)
                """ + LINES + ") " + WORDS).param("user",user)
                .query((rs,n)->Map.of(Kind.WORD,rs.getLong(1), Kind.PHRASE,rs.getLong(2), Kind.LINE,rs.getLong(3))).single();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Added add(long user, Selection selection) {
        if (selection==null) throw invalid();
        return addBatch(user,List.of(selection));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Added addBatch(long user, List<Selection> groups) {
        if (groups==null || groups.isEmpty() || groups.size()>Kind.values().length) throw invalid();
        var seen=java.util.EnumSet.noneOf(Kind.class);
        int size=0;
        for (Selection selection : groups) {
            if (selection == null || selection.kind() == null || !seen.add(selection.kind())
                    || selection.ids() == null || selection.ids().isEmpty() || selection.ids().size()>50
                    || selection.ids().stream().anyMatch(id -> id == null || id <= 0)) throw invalid();
            size+=selection.ids().size();
        }
        if (size>50) throw invalid();
        jdbc.sql("SELECT id FROM sys_user WHERE id=? FOR UPDATE").param(user).query(Long.class).single();
        return new Added(groups.stream().mapToInt(group->store(user,group)).sum());
    }

    private int store(long user, Selection selection) {
        var ids = selection.ids().stream().distinct().sorted().toList();
        int added = 0;
        if (selection.kind() == Kind.LINE) {
            var rows = jdbc.sql("SELECT f.source_key,f.source_video_id,f.context_id,f.snapshot_json " + LINES
                    + " AND f.id IN (:ids) ORDER BY f.id").param("user", user).param("ids", ids)
                    .query((rs, n) -> new ReviewSources.Source(rs.getString(1), null, rs.getObject(3, Long.class),
                            rs.getObject(2, Long.class), decode(rs.getString(4)))).list();
            for (var row : rows) {
                review.store(user, row);
                added++;
            }
        } else {
            var rows = jdbc.sql("SELECT w.id " + words(selection.kind()) + " AND w.id IN (:ids) ORDER BY w.id")
                    .param("user", user).param("ids", ids).query(Long.class).list();
            for (var id : rows) {
                review.store(user, sources.wordForStudy(user, id));
                added++;
            }
        }
        return added;
    }

    private ReviewSources.Snapshot decode(String source) {
        try { return json.readValue(source, ReviewSources.Snapshot.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法读取收藏的台词", e); }
    }

    private static ApiException invalid() {
        return ApiException.badRequest("INVALID_REVIEW_SELECTION", "请选择 1 至 50 条收藏，搜索词不超过 200 个字符");
    }
}
