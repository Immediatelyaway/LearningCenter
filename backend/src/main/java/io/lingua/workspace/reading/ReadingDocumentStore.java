package io.lingua.workspace.reading;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReadingDocumentStore {
    public record Summary(String id, String title, String format, long revision, Instant updatedAt, String folderId) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Document(String id, String title, String format, long revision, Instant updatedAt, String folderId, JsonNode content) {}
    public record Create(Long folderId, String title, String format, JsonNode content) {}
    public record Update(String title, long revision, JsonNode content) {}

    private static final Set<String> FORMATS = Set.of("DOCX", "PDF", "MD", "TXT", "BLANK");
    private static final int MAX_CONTENT_BYTES = 16 * 1024 * 1024;
    private static final Pattern IMAGE = Pattern.compile("(?i)^data:image/(?:png|jpeg|gif|webp);base64,[a-z0-9+/=]+$");
    private static final Pattern LINK = Pattern.compile("(?i)^(?:https?://|mailto:)");
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final LibraryService library;

    ReadingDocumentStore(JdbcClient jdbc, ObjectMapper json, LibraryService library) {
        this.jdbc = jdbc;
        this.json = json;
        this.library = library;
    }

    List<Summary> list(long user) {
        return jdbc.sql("""
                SELECT id,title,source_format,revision,updated_at,folder_id FROM reading_document
                WHERE user_id=? AND deleted_at IS NULL ORDER BY updated_at DESC,id DESC
                """).param(user).query((rs,n) -> new Summary(rs.getString(1), rs.getString(2),
                    rs.getString(3), rs.getLong(4), rs.getTimestamp(5).toInstant(), rs.getString(6))).list();
    }

    public Document read(long user, long id) {
        return jdbc.sql("""
                SELECT id,title,source_format,revision,updated_at,folder_id,content_json FROM reading_document
                WHERE user_id=? AND id=? AND deleted_at IS NULL
                """).params(user,id).query((rs,n) -> new Document(rs.getString(1), rs.getString(2),
                    rs.getString(3), rs.getLong(4), rs.getTimestamp(5).toInstant(), rs.getString(6), decode(rs.getString(7))))
                .optional().orElseThrow(ApiException::notFound);
    }

    void requireOwned(long user, long id) {
        if (jdbc.sql("SELECT 1 FROM reading_document WHERE user_id=? AND id=? AND deleted_at IS NULL")
                .params(user,id).query(Integer.class).optional().isEmpty()) throw ApiException.notFound();
    }

    // Reuse the accepted content. Fetch only server-generated fields instead of pulling up to
    // 16 MiB of JSON (including image data) back through JDBC on every autosave.
    private Document saved(long user, long id, JsonNode content) {
        return jdbc.sql("""
                SELECT id,title,source_format,revision,updated_at,folder_id FROM reading_document
                WHERE user_id=? AND id=?
                """).params(user,id).query((rs,n) -> new Document(rs.getString(1), rs.getString(2),
                    rs.getString(3), rs.getLong(4), rs.getTimestamp(5).toInstant(), rs.getString(6), content)).single();
    }

    @Transactional
    public Document create(long user, Create input, boolean summary) {
        if (input.format() == null || !FORMATS.contains(input.format())) {
            throw ApiException.badRequest("DOCUMENT_FORMAT", "请选择 Word、PDF、Markdown 或纯文本文档");
        }
        if (input.folderId() != null && jdbc.sql("""
                SELECT id FROM library_folder WHERE id=? AND user_id=? AND deleted_at IS NULL FOR SHARE
                """).params(input.folderId(), user).query(Long.class).optional().isEmpty()) throw ApiException.notFound();
        var key = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO reading_document(user_id,title,source_format,content_json,folder_id) VALUES(?,?,?,?,?)")
                .params(user, title(input.title()), input.format(), encode(input.content()), input.folderId()).update(key, "id");
        return saved(user, key.getKey().longValue(), summary ? null : input.content());
    }

    @Transactional
    public Document update(long user, long id, Update input, boolean summary) {
        if (input.revision() < 1) throw ApiException.badRequest("DOCUMENT_REVISION", "请提供编辑前的文档版本");
        int changed = jdbc.sql("""
                UPDATE reading_document SET title=?,content_json=?,revision=revision+1
                WHERE user_id=? AND id=? AND revision=? AND deleted_at IS NULL
                """).params(title(input.title()), encode(input.content()), user, id, input.revision()).update();
        if (changed == 0) {
            requireOwned(user,id);
            throw ApiException.conflict("DOCUMENT_REVISION_CONFLICT", "这份文档已在其他窗口更新，请先保留当前修改再加载新版本。");
        }
        return saved(user, id, summary ? null : input.content());
    }

    // All tabs for one account share an identity independent of the editable title.
    @Transactional
    public Document favorite(long user, String selection) {
        if (selection!=null && (selection.isBlank() || selection.length()>32000))
            throw ApiException.badRequest("INVALID_SELECTION","请选取 1 至 32000 字的回复内容。");
        library.lockUser(user);
        var existing=jdbc.sql("""
                SELECT d.id FROM favorite_document f JOIN reading_document d ON d.id=f.document_id
                WHERE f.user_id=? AND d.user_id=? AND d.deleted_at IS NULL FOR UPDATE
                """).params(user,user).query(Long.class).optional();
        if (existing.isEmpty()) {
            var initial=json.createObjectNode().put("version",1);
            initial.putObject("doc").put("type","doc").putArray("content");
            for (String field:List.of("notes","words","translations")) initial.putArray(field);
            if (selection!=null) append(initial,selection);
            else initial.withObject("/doc").withArray("content").addObject().put("type","paragraph");
            var fresh=create(user,new Create(library.rootId(user),"收藏文档","BLANK",initial),true);
            jdbc.sql("DELETE FROM favorite_document WHERE user_id=?").param(user).update();
            jdbc.sql("INSERT INTO favorite_document(user_id,document_id) VALUES (?,?)")
                    .params(user,Long.valueOf(fresh.id())).update();
            return fresh;
        }
        long id=existing.get();
        if (selection==null) return saved(user,id,null);
        var current=read(user,id);
        var content=(ObjectNode)current.content();
        append(content,selection);
        return update(user,id,new Update(current.title(),current.revision(),content),true);
    }

    private void append(ObjectNode content,String selection) {
        var blocks=content.withObject("/doc").withArray("content");
        if (blocks.size()==1 && "paragraph".equals(blocks.get(0).path("type").asText())
                && blocks.get(0).path("content").isEmpty() && !blocks.get(0).has("attrs")) blocks.remove(0);
        if (!blocks.isEmpty()) blocks.addObject().put("type","horizontalRule");
        selection.strip().lines().forEach(line->{
            var paragraph=blocks.addObject().put("type","paragraph");
            if (!line.isEmpty()) paragraph.putArray("content").addObject().put("type","text").put("text",line);
        });
    }

    void delete(long user, long id) {
        library.trash(user,List.of(new LibraryService.Item("document",id)));
    }

    private static String title(String value) {
        String name = value == null ? "" : value.strip();
        if (name.isBlank() || name.length() > 240 || name.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.badRequest("DOCUMENT_TITLE", "标题不能为空，请使用不超过 240 个字符的单行标题");
        }
        return name;
    }

    private String encode(JsonNode content) {
        if (content == null || !content.path("version").isIntegralNumber() || content.path("version").asLong() != 1
                || !"doc".equals(content.path("doc").path("type").asText())) throw invalid();
        if (content.path("doc").has("content") && !content.path("doc").path("content").isArray()) throw invalid();
        for (String key : List.of("notes", "words", "translations")) {
            if (content.has(key) && !content.path(key).isArray()) throw invalid();
        }
        validate(content,0);
        String encoded = content.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "DOCUMENT_TOO_LARGE",
                    "转换后的文档超过 16 MiB，请压缩图片或拆分为多份文档。");
        }
        return encoded;
    }

    // Keep the editor's structured JSON. Do not retain source files or render untrusted HTML server-side.
    private static void validate(JsonNode node, int depth) {
        if (!node.isContainerNode()) return;
        if (depth > 90) throw invalid();
        JsonNode attrs = node.path("attrs");
        if (attrs.hasNonNull("src") && !IMAGE.matcher(attrs.path("src").asText()).find()) {
            throw ApiException.badRequest("DOCUMENT_IMAGE", "文档图片需要嵌入文件，请移除外部图片地址");
        }
        if (attrs.hasNonNull("href") && !LINK.matcher(attrs.path("href").asText()).find()) {
            throw ApiException.badRequest("DOCUMENT_LINK", "文档中包含不支持的链接地址");
        }
        for (var child : node) validate(child,depth+1);
    }

    private static ApiException invalid() {
        return ApiException.badRequest("DOCUMENT_CONTENT", "文档结构无效或版本不受支持，请重新导入");
    }

    private JsonNode decode(String encoded) {
        try { return json.readTree(encoded); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Invalid stored reading document"); }
    }
}
