package io.lingua.workspace.subtitle;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.corpus.SegmentMatches;
import io.lingua.workspace.corpus.SegmentScan;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SubtitleSearchService {
    private static final Set<String> SCOPES = Set.of("LEARNING", "NATIVE", "BOTH");
    private static final String MATCH_LEARNING = """
            LOCATE(LOWER(CONVERT(:query USING utf8mb4)) COLLATE utf8mb4_bin,LOWER(s.learning_text) COLLATE utf8mb4_bin)>0
            """;
    private static final String MATCH_NATIVE = """
            LOCATE(LOWER(CONVERT(:query USING utf8mb4)) COLLATE utf8mb4_bin,LOWER(s.native_text) COLLATE utf8mb4_bin)>0
            """;
    private static final String TRACKS = """
            FROM video v JOIN subtitle_track t ON t.id=v.corpus_track_id AND t.video_id=v.id AND t.user_id=v.user_id
            """;
    private static final String ACTIVE = " WHERE v.user_id=:user AND v.deleted_at IS NULL AND t.status='READY' ";
    private static final String SEARCH_BASE = TRACKS + " JOIN subtitle_segment s ON s.track_id=t.id "
            + ACTIVE + " AND s.status='final' ";
    private static final String ORDER = " ORDER BY v.updated_at DESC,v.id,s.start_ms,s.id";
    private static final String FOLDER_SCOPE = """
            WITH RECURSIVE scoped_folder AS (
                SELECT id FROM library_folder WHERE id=:folder AND user_id=:user AND deleted_at IS NULL
                UNION ALL
                SELECT child.id FROM library_folder child JOIN scoped_folder parent ON child.parent_id=parent.id
                WHERE child.user_id=:user AND child.deleted_at IS NULL
            )
            """;
    public record Request(String q, String folderId, List<String> tagIds, String language, Integer page, Integer size) {}
    public record Match(String field, int start, int end) {}
    public record Item(String videoId, String title, String folderId, List<String> directoryPath, String trackId,
                       long trackRevision, String segmentId, String resourceId, long segmentRevision, long startMs,
                       long endMs, String learningText, String nativeText, List<Match> matches, String status) {
        @JsonProperty("folderPath")
        public String displayFolderPath() {
            return String.join(" / ", directoryPath);
        }
    }
    public record Result(List<Item> items, long total) {}
    private record Folder(String id, String parentId, String name) {}

    private final JdbcClient jdbc;
    private final SegmentMatches cache;
    private final SegmentScan scanner;

    public SubtitleSearchService(JdbcClient jdbc, SegmentMatches cache, SegmentScan scanner) {
        this.jdbc = jdbc;
        this.cache = cache;
        this.scanner = scanner;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Result search(long user, Request request) {
        String q = request.q() == null ? "" : request.q().strip();
        if (q.isEmpty() || q.length() > 250) throw SubtitleDocument.invalid("请输入 1–250 个字符的检索词");
        String language = request.language() == null ? "BOTH" : request.language();
        if (!SCOPES.contains(language)) throw SubtitleDocument.invalid("字幕查询语言范围无效");
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("user", user);
        parameters.put("query", q);
        String folderPredicate = "";
        String cte = "";
        if (request.folderId() != null && !request.folderId().isBlank()) {
            long folderId = SubtitleService.id(request.folderId());
            jdbc.sql("SELECT id FROM library_folder WHERE id=:id AND user_id=:user AND deleted_at IS NULL")
                    .param("id", folderId).param("user", user).query(Long.class).optional().orElseThrow(ApiException::notFound);
            parameters.put("folder", folderId);
            cte = FOLDER_SCOPE;
            folderPredicate = " AND v.folder_id IN (SELECT id FROM scoped_folder)";
        }
        String tagPredicate = "";
        if (request.tagIds() != null && !request.tagIds().isEmpty()) {
            if (request.tagIds().size() > 30) throw SubtitleDocument.invalid("不能使用超过 30 个标签筛选");
            List<Long> tags = request.tagIds().stream().map(SubtitleService::id).distinct().toList();
            parameters.put("tags", tags);
            parameters.put("tagCount", tags.size());
            tagPredicate = """
                    AND :tagCount=(SELECT COUNT(*) FROM video_tag vt WHERE vt.video_id=v.id AND vt.tag_id IN (:tags))
                    """;
        }
        String matchPredicate = switch (language) {
            case "LEARNING" -> MATCH_LEARNING;
            case "NATIVE" -> MATCH_NATIVE;
            default -> MATCH_LEARNING + " OR " + MATCH_NATIVE;
        };
        String filters = folderPredicate + " " + tagPredicate;
        var tracks = jdbc.sql(cte + "SELECT t.id,t.revision " + TRACKS + ACTIVE + filters + " ORDER BY v.updated_at DESC,v.id")
                .params(parameters).query((rs,n) -> new SegmentMatches.Track(rs.getLong(1),rs.getLong(2))).list();
        if (tracks.isEmpty()) return new Result(List.of(),0);
        int limit = request.size() == null ? 20 : Math.max(1, Math.min(100, request.size()));
        int page = request.page()==null ? 1 : Math.max(1,request.page());
        var key = new SegmentMatches.Key(user,tracks,language,List.of(q),List.of());
        String scan = cte + "SELECT s.id " + SEARCH_BASE + filters + " AND (" + matchPredicate + ")" + ORDER;
        var result = cache.page(key,page,limit,window -> scanner.read(scan,parameters,
                rs -> window.accept(rs.getLong(1),0,1)));
        if (result.ids().isEmpty()) return new Result(List.of(),result.total());
        Pattern pattern = Pattern.compile(q, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        Map<String, Folder> folders = loadFolders(user);
        List<Item> items = jdbc.sql(cte + """
                SELECT v.id AS video_id,v.title,v.folder_id,t.id AS track_id,t.revision AS track_revision,
                       s.external_segment_key,s.id,s.revision,s.start_ms,s.end_ms,s.learning_text,s.native_text
                """ + SEARCH_BASE + filters + " AND s.id IN (:ids)" + ORDER)
                .params(parameters).param("ids",result.ids())
                .query((rs, row) -> item(rs, folders, language, pattern)).list();
        return new Result(items, result.total());
    }

    private Map<String, Folder> loadFolders(long user) {
        Map<String, Folder> folders = new HashMap<>();
        jdbc.sql("SELECT id,parent_id,name FROM library_folder WHERE user_id=:user AND deleted_at IS NULL")
                .param("user", user).query((rs, row) -> new Folder(rs.getString(1), rs.getString(2), rs.getString(3)))
                .list().forEach(folder -> folders.put(folder.id(), folder));
        return folders;
    }

    private Item item(ResultSet rs, Map<String, Folder> folders, String language, Pattern pattern) throws SQLException {
        List<Match> matches = new ArrayList<>();
        String learning = rs.getString("learning_text");
        String nativeText = rs.getString("native_text");
        if (!language.equals("NATIVE")) matches(learning, "learningText", pattern, matches);
        if (!language.equals("LEARNING")) matches(nativeText, "nativeText", pattern, matches);
        String folderId = rs.getString("folder_id");
        List<String> path = new ArrayList<>();
        for (Folder folder = folders.get(folderId); folder != null; folder = folders.get(folder.parentId())) {
            path.addFirst(folder.name());
        }
        return new Item(rs.getString("video_id"), rs.getString("title"), folderId, path, rs.getString("track_id"),
                rs.getLong("track_revision"), rs.getString("external_segment_key"), rs.getString("id"),
                rs.getLong("revision"), rs.getLong("start_ms"), rs.getLong("end_ms"), learning, nativeText, matches, "READY");
    }

    private void matches(String text, String field, Pattern pattern, List<Match> matches) {
        var matcher = pattern.matcher(text);
        while (matcher.find()) matches.add(new Match(field, matcher.start(), matcher.end()));
    }
}
