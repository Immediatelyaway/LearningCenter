package io.lingua.workspace.library;

import io.lingua.workspace.media.MediaAccessService;
import io.lingua.workspace.media.MediaKind;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.storage.StorageCleanup;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LibraryService {
    private static final Set<String> FOLDER_ICONS = Set.of("folder", "book", "film", "star", "globe", "music", "game", "code", "briefcase");
    private static final Pattern FOLDER_SYMBOL = Pattern.compile("\\X");
    private static final Pattern FOLDER_COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final String RECENT_FIRST = "updated_at DESC,id DESC";
    private static final String DOCUMENT_ENTRY = """
        UNION ALL
        SELECT d.id,'document',d.title,d.updated_at,NULL,NULL FROM reading_document d
        """;
    private static final String FOLDER = """
        SELECT f.*, EXISTS(SELECT 1 FROM library_folder child
             WHERE child.parent_id=f.id AND child.deleted_at IS NULL) AS has_children FROM library_folder f
        """;
    private static final String VIDEO = """
        SELECT v.id,v.title,v.folder_id,v.original_filename,v.mime_type,v.duration_ms,v.width,v.height,
             v.media_kind,v.local_file_key,v.audio_sample_rate,v.audio_channels,v.size_bytes,v.media_status,v.note,v.favorited,
             v.updated_at,v.created_at,v.deleted_at,m.id AS cover_id,m.storage_key AS cover_key,
             s.position_ms,s.completed,s.last_studied_at,o.source_url,o.start_seconds,
             CASE WHEN EXISTS(SELECT 1 FROM subtitle_track t WHERE t.video_id=v.id AND t.status='READY') THEN 'READY'
                  WHEN EXISTS(SELECT 1 FROM subtitle_track t WHERE t.video_id=v.id AND t.status='PARTIAL') THEN 'PARTIAL'
                  WHEN EXISTS(SELECT 1 FROM subtitle_track t WHERE t.video_id=v.id AND t.status='DRAFT') THEN 'DRAFT'
                  ELSE 'NONE' END subtitle_status
        FROM video v LEFT JOIN media_asset m ON m.video_id=v.id AND m.asset_type='COVER'
           LEFT JOIN study_progress s ON s.video_id=v.id AND s.user_id=v.user_id
           LEFT JOIN online_video o ON o.video_id=v.id
        """;
    private static final String SUBTREE = """
        WITH RECURSIVE subtree(id,depth) AS (
          SELECT id,0 FROM library_folder WHERE user_id=:user AND id=:folder
          UNION ALL
          SELECT f.id,t.depth+1 FROM library_folder f JOIN subtree t ON f.parent_id=t.id WHERE f.user_id=:user
        )
        """;
    private final JdbcClient db;
    private final StorageCleanup cleanup;

    public record Item(String type, Long id) {}
    private record NamedItem(Item item, String name) {}
    private record ItemPage(List<Item> items, long total, int number) {}
    public record Search(String keyword, Long folderId, Boolean recursive, List<Long> tagIds,
                         String tagMatch, String mediaStatus, String subtitleStatus, String studyStatus,
                         Long minDurationMs, Long maxDurationMs, Instant createdAfter, Instant createdBefore,
                         Instant updatedAfter, Instant updatedBefore, String sort, Integer page, Integer size) {}

    public LibraryService(JdbcClient db, StorageCleanup cleanup) {
        this.db = db;
        this.cleanup = cleanup;
    }

    public void lockUser(long user) {
        db.sql("SELECT id FROM sys_user WHERE id=:user FOR UPDATE").param("user", user)
            .query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    public long rootId(long user) {
        var id = db.sql("SELECT id FROM library_folder WHERE root_owner=:user")
            .param("user", user).query(Long.class).optional();
        if (id.isPresent()) return id.get();
        db.sql("INSERT IGNORE INTO library_folder(user_id,name,root_flag) VALUES (:user,'我的资料库',TRUE)")
            .param("user", user).update();
        return db.sql("SELECT id FROM library_folder WHERE root_owner=:user").param("user", user).query(Long.class).single();
    }

    public long folderId(long user, Long folder) {
        if (folder == null || folder == 0) return rootId(user);
        requireFolder(user, folder);
        return folder;
    }

    public Map<String,Object> requireFolder(long user, long id) {
        return db.sql(FOLDER + " WHERE f.user_id=:user AND f.id=:id AND f.deleted_at IS NULL")
            .param("user", user).param("id", id).query(this::mapFolder).optional().orElseThrow(ApiException::notFound);
    }

    public Map<String,Object> requireVideo(long user, long id) {
        var row = db.sql(VIDEO + " WHERE v.user_id=:user AND v.id=:id AND v.deleted_at IS NULL")
            .param("user", user).param("id", id).query(this::mapVideo).optional().orElseThrow(ApiException::notFound);
        attachTags(user, List.of(row));
        return row;
    }

    public void requireAvailableVideo(long user, long id) {
        db.sql("SELECT id FROM video WHERE id=:id AND user_id=:user AND deleted_at IS NULL")
            .param("id", id).param("user", user).query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    public Map<String,Object> tree(long user, Long parent) {
        long root = rootId(user);
        if (parent != null) requireFolder(user, parent);
        var query = db.sql(FOLDER + " WHERE f.user_id=:user AND f.deleted_at IS NULL" +
            (parent == null ? "" : " AND f.parent_id=:parent") + " ORDER BY f.id").param("user", user);
        if (parent != null) query.param("parent", parent);
        var folders = query.query(this::mapFolder).list().stream()
            .sorted(Comparator.comparing(folder -> (String) folder.get("name"), new LibraryNameOrder())).toList();
        return Map.of("rootId", Long.toString(root), "items", folders);
    }

    public List<Map<String,Object>> directoryPath(long user, long folder) {
        requireFolder(user, folder);
        List<Map<String,Object>> path = new ArrayList<>(db.sql("""
            WITH RECURSIVE ancestors(id,parent_id,name,icon,color,depth) AS (
                SELECT id,parent_id,name,icon,color,0 FROM library_folder WHERE id=:folder AND user_id=:user AND deleted_at IS NULL
                UNION ALL
                SELECT f.id,f.parent_id,f.name,f.icon,f.color,a.depth+1 FROM library_folder f JOIN ancestors a ON f.id=a.parent_id
                  WHERE f.user_id=:user AND f.deleted_at IS NULL
            )
            SELECT id,name,icon,color FROM ancestors ORDER BY depth DESC
            """).param("user", user).param("folder", folder)
            .query((rs, i) -> {
                var item = new LinkedHashMap<String,Object>();
                item.put("id", rs.getString("id"));
                item.put("name", rs.getString("name"));
                mapFolderAppearance(rs, item);
                return item;
            }).list());
        return path;
    }

    @Transactional(readOnly = true)
    public Map<String,Object> children(long user, long folder, int page, int size, String sort) {
        return children(user,folder,page,size,sort,false,null);
    }

    @Transactional(readOnly = true)
    public Map<String,Object> children(long user, long folder, int page, int size, String sort, boolean includeDocuments, Long revealDocument) {
        List<Map<String,Object>> path = directoryPath(user, folder);
        Page window = new Page(page,size);
        String entries = """
            SELECT f.id, 'folder' AS entry_type, f.name AS name, f.updated_at, 0 AS size_bytes, 0 AS duration_ms
              FROM library_folder f WHERE f.user_id=:user AND f.parent_id=:folder AND f.deleted_at IS NULL
            UNION ALL
            SELECT v.id, 'video', v.title, v.updated_at, v.size_bytes, v.duration_ms
              FROM video v WHERE v.user_id=:user AND v.folder_id=:folder AND v.deleted_at IS NULL
            """;
        long root = includeDocuments ? Long.parseLong(path.getFirst().get("id").toString()) : 0;
        if (includeDocuments) {
            entries += DOCUMENT_ENTRY + " WHERE d.user_id=:user AND d.deleted_at IS NULL AND ";
            entries += folder == root ? "(d.folder_id=:folder OR d.folder_id IS NULL)" : "d.folder_id=:folder";
        }
        var params = Map.of("user", user, "folder", folder);
        var result = itemPage("", entries, params, window, sort, true, RECENT_FIRST,
            includeDocuments && revealDocument != null ? new Item("document",revealDocument) : null);
        return Map.of("items", details(user, result.items()), "total", result.total(),
            "page", result.number(), "size", window.size(), "path", path);
    }

    private List<Map<String,Object>> details(long user, List<Item> keys) {
        List<Long> folders = keys.stream().filter(item -> item.type().equals("folder")).map(Item::id).toList();
        List<Long> videos = keys.stream().filter(item -> item.type().equals("video")).map(Item::id).toList();
        List<Long> documents = keys.stream().filter(item -> item.type().equals("document")).map(Item::id).toList();
        Map<String,Map<String,Object>> resolved = new LinkedHashMap<>();
        if (!folders.isEmpty()) db.sql(FOLDER + " WHERE f.user_id=:user AND f.id IN (:ids)")
            .param("user", user).param("ids", folders).query(this::mapFolder).list()
            .forEach(row -> resolved.put("folder" + row.get("id"), row));
        if (!videos.isEmpty()) {
            var rows = db.sql(VIDEO + " WHERE v.user_id=:user AND v.id IN (:ids)")
                .param("user", user).param("ids", videos).query(this::mapVideo).list();
            attachTags(user, rows);
            rows.forEach(row -> resolved.put("video" + row.get("id"), row));
        }
        if (!documents.isEmpty()) db.sql("""
            SELECT id,title,source_format,folder_id,created_at,updated_at,deleted_at FROM reading_document
               WHERE user_id=:user AND id IN (:ids)
            """).param("user",user).param("ids",documents).query(this::mapDocument).list()
            .forEach(row -> resolved.put("document" + row.get("id"), row));
        return keys.stream().map(item -> resolved.get(item.type() + item.id())).filter(Objects::nonNull).toList();
    }

    @Transactional
    public Map<String,Object> search(long user, Search search) {
        return search(user,search,false);
    }

    @Transactional
    public Map<String,Object> search(long user, Search search, boolean includeDocuments) {
        Page page = new Page(Objects.requireNonNullElse(search.page(), 1), Objects.requireNonNullElse(search.size(), 50));
        StringBuilder sql = new StringBuilder(" WHERE v.user_id=:user AND v.deleted_at IS NULL");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("user", user);
        String prefix = "";
        if (search.folderId() != null) {
            params.put("folder", folderId(user, search.folderId()));
            if (Boolean.FALSE.equals(search.recursive())) sql.append(" AND v.folder_id=:folder");
            else {
                prefix = SUBTREE;
                sql.append(" AND v.folder_id IN (SELECT id FROM subtree)");
            }
        }
        if (search.keyword() != null && !search.keyword().isBlank()) {
            params.put("keyword", search.keyword().trim());
            sql.append(" AND (LOCATE(LOWER(:keyword),LOWER(v.title))>0 OR LOCATE(LOWER(:keyword),LOWER(v.note))>0"
                + " OR EXISTS(SELECT 1 FROM online_video o WHERE o.video_id=v.id AND LOCATE(LOWER(:keyword),LOWER(o.source_url))>0))");
        }
        if (search.tagIds() != null && !search.tagIds().isEmpty()) {
            List<Long> ids = search.tagIds().stream().distinct().toList();
            params.put("tags", ids);
            String matching = " FROM video_tag vt WHERE vt.user_id=:user AND vt.video_id=v.id AND vt.tag_id IN (:tags)";
            if ("ALL".equalsIgnoreCase(search.tagMatch())) {
                params.put("tagCount", ids.size());
                sql.append(" AND (SELECT COUNT(*)").append(matching).append(")=:tagCount");
            } else sql.append(" AND EXISTS(SELECT 1").append(matching).append(")");
        }
        if (search.subtitleStatus() != null && !search.subtitleStatus().isBlank()) {
            String state = search.subtitleStatus().toUpperCase(Locale.ROOT);
            if (state.equals("NONE")) sql.append(" AND NOT EXISTS(SELECT 1 FROM subtitle_track t WHERE t.video_id=v.id AND t.canonical_slot=1)");
            else {
                params.put("subtitleState", state);
                sql.append(" AND EXISTS(SELECT 1 FROM subtitle_track t WHERE t.video_id=v.id AND t.canonical_slot=1 AND t.status=:subtitleState)");
            }
        }
        if (search.studyStatus() != null) {
            switch (search.studyStatus().toUpperCase(Locale.ROOT)) {
                case "NOT_STARTED", "UNSTARTED" -> sql.append(" AND NOT EXISTS(SELECT 1 FROM study_progress sp WHERE sp.video_id=v.id AND sp.user_id=:user AND (sp.position_ms>0 OR sp.completed=TRUE))");
                case "IN_PROGRESS", "LEARNING" -> sql.append(" AND EXISTS(SELECT 1 FROM study_progress sp WHERE sp.video_id=v.id AND sp.user_id=:user AND sp.position_ms>0 AND sp.completed=FALSE)");
                case "COMPLETED" -> sql.append(" AND EXISTS(SELECT 1 FROM study_progress sp WHERE sp.video_id=v.id AND sp.user_id=:user AND sp.completed=TRUE)");
                default -> { }
            }
        }
        addFilter(sql, params, "v.media_status=:media", "media", search.mediaStatus());
        addFilter(sql, params, "v.duration_ms>=:minDuration", "minDuration", search.minDurationMs());
        addFilter(sql, params, "v.duration_ms<=:maxDuration", "maxDuration", search.maxDurationMs());
        addFilter(sql, params, "v.created_at>=:createdAfter", "createdAfter", timestamp(search.createdAfter()));
        addFilter(sql, params, "v.created_at<=:createdBefore", "createdBefore", timestamp(search.createdBefore()));
        addFilter(sql, params, "v.updated_at>=:updatedAfter", "updatedAfter", timestamp(search.updatedAfter()));
        addFilter(sql, params, "v.updated_at<=:updatedBefore", "updatedBefore", timestamp(search.updatedBefore()));
        String entries = """
            SELECT v.id, 'video' AS entry_type, v.title AS name, v.updated_at, v.size_bytes, v.duration_ms FROM video v
            """ + sql;
        if (includeDocuments && !params.containsKey("tags") && !hasMediaFilters(search)) {
            StringBuilder documentFilters = new StringBuilder("""
                WHERE d.user_id=:user AND d.deleted_at IS NULL
                  AND (d.folder_id IS NULL OR EXISTS(SELECT 1 FROM library_folder f WHERE f.id=d.folder_id AND f.user_id=:user AND f.deleted_at IS NULL))
                """);
            if (search.folderId() != null) {
                documentFilters.append(" AND (");
                documentFilters.append(Boolean.FALSE.equals(search.recursive()) ? "d.folder_id=:folder" : "d.folder_id IN (SELECT id FROM subtree)");
                if (Objects.equals(params.get("folder"),rootId(user))) documentFilters.append(" OR d.folder_id IS NULL");
                documentFilters.append(")");
            }
            if (params.containsKey("keyword")) documentFilters.append(" AND LOCATE(LOWER(:keyword),LOWER(d.title))>0");
            addFilter(documentFilters,params,"d.created_at>=:createdAfter","createdAfter",timestamp(search.createdAfter()));
            addFilter(documentFilters,params,"d.created_at<=:createdBefore","createdBefore",timestamp(search.createdBefore()));
            addFilter(documentFilters,params,"d.updated_at>=:updatedAfter","updatedAfter",timestamp(search.updatedAfter()));
            addFilter(documentFilters,params,"d.updated_at<=:updatedBefore","updatedBefore",timestamp(search.updatedBefore()));
            entries += DOCUMENT_ENTRY + documentFilters;
        }
        var result = itemPage(prefix, entries, params, page, search.sort(), false, RECENT_FIRST);
        return Map.of("items", details(user, result.items()), "total", result.total(), "page", page.number(), "size", page.size());
    }

    private static boolean hasMediaFilters(Search search) {
        return search.mediaStatus() != null && !search.mediaStatus().isBlank()
            || search.subtitleStatus() != null && !search.subtitleStatus().isBlank()
            || search.studyStatus() != null && !search.studyStatus().isBlank()
            || search.minDurationMs() != null || search.maxDurationMs() != null;
    }

    private Timestamp timestamp(Instant value) { return value == null ? null : Timestamp.from(value); }

    private ItemPage itemPage(String prefix, String entries, Map<String,?> params, Page page, String sort,
                              boolean foldersFirst, String defaultOrder) {
        return itemPage(prefix,entries,params,page,sort,foldersFirst,defaultOrder,null);
    }

    private ItemPage itemPage(String prefix, String entries, Map<String,?> params, Page page, String sort,
                              boolean foldersFirst, String defaultOrder, Item reveal) {
        String from = " FROM (" + entries + ") entries";
        String mode = Objects.requireNonNullElse(sort, "").strip().toLowerCase(Locale.ROOT);
        switch (mode) {
            case "name", "name,asc", "title,asc", "name_asc" -> {
                return pageByName(prefix, from, params, page, foldersFirst, false, reveal);
            }
            case "name,desc", "title,desc", "name_desc" -> {
                return pageByName(prefix, from, params, page, foldersFirst, true, reveal);
            }
            default -> { }
        }
        String order = switch (mode) {
            case "size,asc", "sizebytes,asc", "size_asc" -> "size_bytes ASC,id ASC";
            case "size,desc", "sizebytes,desc", "size_desc" -> "size_bytes DESC,id DESC";
            case "duration,asc", "durationms,asc", "duration_asc" -> "duration_ms ASC,id ASC";
            case "duration,desc", "durationms,desc", "duration_desc" -> "duration_ms DESC,id DESC";
            case "updated,asc", "updatedat,asc", "updated_asc" -> "updated_at ASC,id ASC";
            case "" -> defaultOrder;
            default -> RECENT_FIRST;
        };
        long total = db.sql(prefix + " SELECT COUNT(*)" + from).params(params).query(Long.class).single();
        String queryOrder = (foldersFirst ? "(entry_type<>'folder')," : "") + order + ",entry_type";
        if (reveal != null) {
            var row = db.sql(prefix + " SELECT rank_no FROM (SELECT id,entry_type,ROW_NUMBER() OVER (ORDER BY "
                    + queryOrder + ") rank_no" + from + ") ranked WHERE id=:revealId AND entry_type=:revealType")
                    .params(params).param("revealId",reveal.id()).param("revealType",reveal.type()).query(Long.class).optional();
            if (row.isPresent()) page = new Page((int)((row.get()-1)/page.size()+1), page.size());
        }
        var items = db.sql(prefix + " SELECT id,entry_type" + from + " ORDER BY " + queryOrder + " LIMIT :size OFFSET :offset")
            .params(params).param("size", page.size()).param("offset", page.offset())
            .query(this::mapItem).list();
        return new ItemPage(items, total, page.number());
    }

    private ItemPage pageByName(String prefix, String from, Map<String,?> params, Page page,
                                boolean foldersFirst, boolean descending, Item reveal) {
        var matches = db.sql(prefix + " SELECT id,entry_type,name" + from).params(params)
            .query((row, index) -> new NamedItem(mapItem(row,index),row.getString("name"))).list();
        Comparator<NamedItem> order = Comparator.comparing(NamedItem::name, new LibraryNameOrder())
            .thenComparingLong(row -> row.item().id()).thenComparing(row -> row.item().type());
        if (descending) order = order.reversed();
        if (foldersFirst) order = Comparator.comparing((NamedItem row) -> !row.item().type().equals("folder")).thenComparing(order);
        matches = matches.stream().sorted(order).toList();
        if (reveal != null) {
            for (int index=0; index<matches.size(); index++) {
                if (reveal.equals(matches.get(index).item())) {
                    page = new Page(index/page.size()+1,page.size());
                    break;
                }
            }
        }
        var items = matches.stream().skip(page.offset()).limit(page.size()).map(NamedItem::item).toList();
        return new ItemPage(items, matches.size(), page.number());
    }

    private Item mapItem(ResultSet row, int index) throws SQLException {
        return new Item(row.getString("entry_type"), row.getLong("id"));
    }

    private void addFilter(StringBuilder sql, Map<String,Object> params, String clause, String name, Object value) {
        if (value == null || value instanceof String text && text.isBlank()) return;
        sql.append(" AND ").append(clause);
        params.put(name, value);
    }

    @Transactional
    public Map<String,Object> createFolder(long user, Long parent, String name) {
        return createFolder(user, parent, name, null, null);
    }

    @Transactional
    public Map<String,Object> createFolder(long user, Long parent, String name, String icon, String color) {
        lockUser(user);
        long folder = folderId(user, parent);
        String cleaned = title(name, 200);
        var holder = new GeneratedKeyHolder();
        try {
            db.sql("INSERT INTO library_folder(user_id,parent_id,name,icon,color) VALUES (:user,:folder,:name,:icon,:color)")
                .param("user", user).param("folder", folder).param("name", cleaned)
                .param("icon", icon == null ? "folder" : folderIcon(icon)).param("color", folderColor(color)).update(holder);
        } catch (DuplicateKeyException ex) { throw nameExists(); }
        return requireFolder(user, holder.getKey().longValue());
    }

    @Transactional
    public Map<String,Object> updateFolder(long user, long id, String name, Long destination) {
        return updateFolder(user, id, name, destination, null, null);
    }

    @Transactional
    public Map<String,Object> updateFolder(long user, long id, String name, Long destination, String icon, String color) {
        lockUser(user);
        Map<String,Object> folder = requireFolder(user, id);
        if (Boolean.TRUE.equals(folder.get("root"))) throw ApiException.badRequest("ROOT_FOLDER", "不能修改根目录");
        long parent = destination == null ? Long.parseLong(folder.get("parentId").toString()) : folderId(user, destination);
        if (destination != null && descendants(user, id).contains(parent)) {
            throw ApiException.badRequest("FOLDER_CYCLE", "不能将目录移动到自身或其子目录");
        }
        try {
            db.sql("UPDATE library_folder SET name=:name,parent_id=:parent,icon=:icon,color=:color WHERE id=:id AND user_id=:user")
                .param("name", name == null ? folder.get("name") : title(name,200)).param("parent", parent)
                .param("icon", icon == null ? folder.get("icon") : folderIcon(icon))
                .param("color", color == null ? folder.get("color") : folderColor(color))
                .param("id", id).param("user", user).update();
        } catch (DuplicateKeyException ex) { throw nameExists(); }
        return requireFolder(user, id);
    }

    @Transactional
    public Map<String,Object> updateVideo(long user, long id, String name, Long destination, String note) {
        lockUser(user);
        Map<String,Object> video = requireVideo(user,id);
        long folder = destination == null ? Long.parseLong(video.get("folderId").toString()) : folderId(user,destination);
        if (note != null && note.length()>15000) throw ApiException.badRequest("NOTE_TOO_LONG", "备注最多 15000 字符");
        try {
            db.sql("UPDATE video SET title=:title,folder_id=:folder,note=:note WHERE id=:id AND user_id=:user")
                .param("title", name == null ? video.get("title") : title(name,200)).param("folder", folder)
                .param("note", note == null ? video.get("note") : note).param("id", id).param("user", user).update();
        } catch (DuplicateKeyException ex) { throw nameExists(); }
        return requireVideo(user,id);
    }

    @Transactional
    public void setVideoFavorite(long user, long id, boolean favorited) {
        lockUser(user);
        requireAvailableVideo(user,id);
        db.sql("UPDATE video SET favorited=:favorited,updated_at=updated_at WHERE id=:id AND user_id=:user AND deleted_at IS NULL")
            .param("favorited", favorited).param("id", id).param("user", user).update();
    }

    @Transactional
    public Map<String,Object> linkLocalFile(long user, LibraryController.LocalFile input) {
        lockUser(user);
        long folder = folderId(user,input.folderId());
        String filename = input.filename().strip();
        if (filename.contains("/") || filename.contains("\\") || filename.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiException.badRequest("INVALID_LOCAL_FILENAME","请选择有效的本地媒体文件");
        }
        MediaKind.fromFilename(filename);
        var previous = db.sql("SELECT id FROM video WHERE user_id=:user AND local_file_key=:key")
            .param("user",user).param("key",input.key()).query(Long.class).optional();
        if (previous.isPresent()) return requireVideo(user,previous.get());
        long id = insertVideo(user,folder,filename,input.sizeBytes());
        db.sql("UPDATE video SET local_file_key=:key,duration_ms=:duration,media_status='READY' WHERE id=:id AND user_id=:user")
            .param("key",input.key()).param("duration",input.durationMs()).param("id",id).param("user",user).update();
        return requireVideo(user,id);
    }

    private Long existingOnline(long user,long folder,String url) {
        return db.sql("""
            SELECT v.id,o.source_url FROM video v JOIN online_video o ON o.video_id=v.id
            WHERE v.user_id=:user AND v.folder_id=:folder AND v.deleted_at IS NULL AND o.source_url=:url
            """).param("user",user).param("folder",folder).param("url",url)
            .query((rs,n)->url.equals(rs.getString(2))?rs.getLong(1):null)
            .list().stream().filter(Objects::nonNull).findFirst().orElse(null);
    }

    @Transactional
    public Map<String,Object> linkOnlineVideo(long user,Long destination,String name,OnlineVideo link,OnlineVideo pasted) {
        lockUser(user);
        long folder=folderId(user,destination);
        Long previous=existingOnline(user,folder,link.url());
        if (previous!=null) return Map.of("video",requireVideo(user,previous),"created",false,
                "openAtMs",link.startSeconds() * 1000L);
        if (pasted.shortLink() && !link.shortLink()) {
            Long saved=existingOnline(user,folder,pasted.url());
            if (saved!=null) return Map.of("video",completeLink(user,saved,link),"created",false,
                    "openAtMs",link.startSeconds()*1000L);
        }
        String suggested=link.defaultTitle();
        String unique=availableName("video",user,folder,title(name==null || name.isBlank()?suggested:name,200));
        var holder=new GeneratedKeyHolder();
        db.sql("""
            INSERT INTO video(user_id,folder_id,title,original_filename,size_bytes,media_kind,media_status)
            VALUES (:user,:folder,:title,:filename,0,'VIDEO','READY')
            """).param("user",user).param("folder",folder).param("title",unique)
            .param("filename",suggested).update(holder);
        long id=holder.getKey().longValue();
        db.sql("INSERT INTO online_video(video_id,source_url,start_seconds) VALUES (?,?,?)")
            .params(id,link.url(),link.startSeconds()).update();
        return Map.of("video",requireVideo(user,id),"created",true);
    }

    @Transactional
    public Map<String,Object> completeLink(long user,long id,OnlineVideo link) {
        lockUser(user);
        var video=requireVideo(user,id);
        if (!(video.get("online") instanceof OnlineVideo old) || !old.shortLink() || link.shortLink()
                || !old.platform().equals(link.platform())) {
            throw ApiException.badRequest("FULL_LINK_REQUIRED","请填写同一平台的视频详情页完整链接。");
        }
        if (existingOnline(user,Long.parseLong(video.get("folderId").toString()),link.url())!=null)
            throw ApiException.conflict("VIDEO_ALREADY_ADDED","当前文件夹已有这个视频。请核对完整链接。");
        db.sql("UPDATE online_video SET source_url=?,start_seconds=? WHERE video_id=?")
            .params(link.url(),link.startSeconds()>0 ? link.startSeconds() : old.startSeconds(),id).update();
        if (video.get("localFileKey")==null) {
            String title = old.defaultTitle().equals(video.get("title"))
                    ? availableName("video",user,Long.parseLong(video.get("folderId").toString()),link.defaultTitle())
                    : video.get("title").toString();
            db.sql("UPDATE video SET original_filename=?,title=? WHERE id=? AND user_id=?")
                .params(link.defaultTitle(),title,id,user).update();
        }
        return requireVideo(user,id);
    }

    @Transactional
    public Map<String,Object> attachLocal(long user,long id,LibraryController.LocalFile file) {
        lockUser(user);
        var video=requireVideo(user,id);
        if (video.get("online")==null || video.get("localFileKey")!=null)
            throw ApiException.conflict("ALREADY_LINKED","仅支持为未关联源文件的在线视频添加本地视频。");
        String filename=file.filename().strip();
        if (filename.contains("/") || filename.contains("\\") || filename.codePoints().anyMatch(Character::isISOControl)
                || MediaKind.fromFilename(filename)!=MediaKind.VIDEO)
            throw ApiException.badRequest("INVALID_LOCAL_FILENAME","请选择对应的本地视频。");
        try {
            db.sql("""
                UPDATE video SET local_file_key=:key,original_filename=:filename,size_bytes=:size,duration_ms=:duration
                WHERE id=:id AND user_id=:user
                """).param("key",file.key()).param("filename",filename).param("size",file.sizeBytes())
                .param("duration",file.durationMs()).param("id",id).param("user",user).update();
        } catch (DuplicateKeyException ex) {
            throw ApiException.conflict("FILE_ALREADY_LINKED","该源文件已关联到其他资源。");
        }
        return requireVideo(user,id);
    }

    public List<Map<String,Object>> localFiles(long user, String query) {
        return db.sql(VIDEO + """
            WHERE v.user_id=:user AND v.deleted_at IS NULL AND v.local_file_key IS NOT NULL
              AND (LOCATE(:query,v.title)>0 OR LOCATE(:query,v.original_filename)>0 OR :query='')
            ORDER BY (v.title=:query OR v.original_filename=:query) DESC,v.updated_at DESC,v.id DESC LIMIT 12
            """).param("user",user).param("query",query).query(this::mapVideo).list();
    }

    public long insertVideo(long user, long folder, String filename, long size) {
        String name = title(filename.length() > 190 ? filename.substring(0, 190) : filename, 200);
        String unique = availableName("video", user, folder, name);
        var holder = new GeneratedKeyHolder();
        db.sql("""
            INSERT INTO video(user_id,folder_id,title,original_filename,size_bytes,media_kind)
            VALUES (:user,:folder,:title,:filename,:size,:kind)
            """).param("user",user).param("folder",folder).param("title",unique).param("filename",filename)
            .param("size",size).param("kind",MediaKind.fromFilename(filename).name()).update(holder);
        return holder.getKey().longValue();
    }

    @Transactional
    public void move(long user, List<Item> requested, Long destination) {
        lockUser(user);
        long target = folderId(user,destination);
        for (Item item : items(requested)) {
            switch (item.type()) {
                case "folder" -> updateFolder(user,item.id(),null,target);
                case "video" -> updateVideo(user,item.id(),null,target,null);
                case "document" -> {
                    requireAvailableDocument(user,item.id());
                    db.sql("UPDATE reading_document SET folder_id=:folder WHERE user_id=:user AND id=:id AND deleted_at IS NULL")
                        .param("folder",target).param("user",user).param("id",item.id()).update();
                }
                default -> throw new IllegalStateException("Unexpected library item");
            }
        }
    }

    @Transactional
    public void trash(long user, List<Item> requested) {
        lockUser(user);
        List<Item> request = items(requested);
        var selected = new LinkedHashSet<Item>();
        for (Item item : request) {
            if (item.type().equals("folder")) {
                var folder = requireFolder(user,item.id());
                if (Boolean.TRUE.equals(folder.get("root"))) throw ApiException.badRequest("ROOT_FOLDER","不能回收根目录");
                List<Long> ids = descendants(user, item.id());
                for (Long id : ids) if (!id.equals(item.id())) selected.add(new Item("folder", id));
                db.sql("SELECT id FROM video WHERE user_id=:user AND folder_id IN (:ids) AND deleted_at IS NULL")
                    .param("user",user).param("ids",ids).query(Long.class).list()
                    .forEach(id -> selected.add(new Item("video",id)));
                db.sql("SELECT id FROM reading_document WHERE user_id=:user AND folder_id IN (:ids) AND deleted_at IS NULL")
                    .param("user",user).param("ids",ids).query(Long.class).list()
                    .forEach(id -> selected.add(new Item("document",id)));
            } else if (item.type().equals("document")) requireAvailableDocument(user,item.id());
            else requireAvailableVideo(user,item.id());
        }
        for (Item item : request) {
            if (selected.contains(item)) continue;
            String batch = UUID.randomUUID().toString();
            if (item.type().equals("folder")) {
                List<Long> ids = descendants(user,item.id());
                markTrash("library_folder", "id", user, ids, batch);
                markTrash("video", "folder_id", user, ids, batch);
                markTrash("reading_document", "folder_id", user, ids, batch);
            } else {
                markTrash(item.type().equals("document") ? "reading_document" : "video", "id", user, List.of(item.id()), batch);
            }
        }
    }

    private void requireAvailableDocument(long user, long id) {
        db.sql("SELECT id FROM reading_document WHERE id=:id AND user_id=:user AND deleted_at IS NULL")
            .param("id",id).param("user",user).query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    private void markTrash(String table, String column, long user, List<Long> ids, String batch) {
        db.sql("UPDATE " + table + " SET deleted_at=CURRENT_TIMESTAMP(3),trash_batch_id=:batch WHERE user_id=:user AND " +
            column + " IN (:ids) AND deleted_at IS NULL").param("batch",batch).param("user",user).param("ids",ids).update();
    }

    public Map<String,Object> trashPage(long user, int page, int size) {
        return trashPage(user, page, size, null);
    }

    @Transactional(readOnly = true)
    public Map<String,Object> trashPage(long user, int page, int size, String sort) {
        return trashPage(user,page,size,sort,false);
    }

    @Transactional(readOnly = true)
    public Map<String,Object> trashPage(long user, int page, int size, String sort, boolean includeDocuments) {
        Page window = new Page(page,size);
        String entries = """
            SELECT f.id,'folder' AS entry_type,f.name,f.deleted_at,f.updated_at,0 AS duration_ms,0 AS size_bytes FROM library_folder f
                 LEFT JOIN library_folder p ON p.id=f.parent_id
              WHERE f.user_id=:user AND f.deleted_at IS NOT NULL AND (p.trash_batch_id IS NULL OR p.trash_batch_id<>f.trash_batch_id)
            UNION ALL
            SELECT v.id,'video',v.title,v.deleted_at,v.updated_at,v.duration_ms,v.size_bytes FROM video v JOIN library_folder p ON p.id=v.folder_id
              WHERE v.user_id=:user AND v.deleted_at IS NOT NULL AND (p.trash_batch_id IS NULL OR p.trash_batch_id<>v.trash_batch_id)
            """;
        if (includeDocuments) entries += """
            UNION ALL
            SELECT d.id,'document',d.title,d.deleted_at,d.updated_at,NULL,NULL FROM reading_document d LEFT JOIN library_folder p ON p.id=d.folder_id
               WHERE d.user_id=:user AND d.deleted_at IS NOT NULL AND (p.trash_batch_id IS NULL OR p.trash_batch_id<>d.trash_batch_id)
            """;
        var result = itemPage("", entries, Map.of("user",user), window, sort, false, "deleted_at DESC,id DESC");
        return Map.of("items",details(user,result.items()),"total",result.total(),"page",window.number(),"size",window.size());
    }

    @Transactional
    public void restore(long user, List<Item> requested) {
        lockUser(user);
        for (Item item : items(requested)) {
            if (item.type().equals("video")) {
                var row = deletedVideo(user,item.id());
                restoreVideo(user,item.id(), usableParent(user, (Long) row.get("folder_id")),row.get("title").toString());
                continue;
            }
            if (item.type().equals("document")) {
                var row = deletedDocument(user,item.id());
                restoreDocument(user,item.id(),usableParent(user,(Long)row.get("folder_id")));
                continue;
            }
            var row = deletedFolder(user,item.id());
            long destination = usableParent(user, (Long) row.get("parent_id"));
            String batch = row.get("trash_batch_id").toString();
            List<Long> subtree = descendants(user,item.id());
            restoreFolder(user,item.id(),destination,row.get("name").toString());
            if (subtree.size()>1) {
                db.sql("""
                    UPDATE library_folder SET deleted_at=NULL,trash_batch_id=NULL WHERE user_id=:user
                       AND id IN (:ids) AND trash_batch_id=:batch
                    """).param("user",user).param("ids",subtree).param("batch",batch).update();
            }
            var videos = db.sql("""
                SELECT id,folder_id,title FROM video WHERE user_id=:user AND folder_id IN (:ids) AND trash_batch_id=:batch
                """).param("user",user).param("ids",subtree).param("batch",batch).query().listOfRows();
            for (var video : videos) restoreVideo(user,(Long)video.get("id"),(Long)video.get("folder_id"),video.get("title").toString());
            db.sql("""
                UPDATE reading_document SET deleted_at=NULL,trash_batch_id=NULL WHERE user_id=:user
                   AND folder_id IN (:ids) AND trash_batch_id=:batch
                """).param("user",user).param("ids",subtree).param("batch",batch).update();
        }
    }

    private void restoreFolder(long user, long id, long parent, String name) {
        db.sql("UPDATE library_folder SET parent_id=:parent,name=:name,deleted_at=NULL,trash_batch_id=NULL WHERE id=:id AND user_id=:user")
            .param("parent",parent).param("name",availableName("folder",user,parent,name)).param("id",id).param("user",user).update();
    }

    private void restoreVideo(long user, long id, long folder, String title) {
        db.sql("UPDATE video SET folder_id=:folder,title=:title,deleted_at=NULL,trash_batch_id=NULL WHERE id=:id AND user_id=:user")
            .param("folder",folder).param("title",availableName("video",user,folder,title)).param("id",id).param("user",user).update();
    }

    private void restoreDocument(long user, long id, long folder) {
        db.sql("UPDATE reading_document SET folder_id=:folder,deleted_at=NULL,trash_batch_id=NULL WHERE id=:id AND user_id=:user")
            .param("folder",folder).param("id",id).param("user",user).update();
    }

    private long usableParent(long user, Long parent) {
        if (parent == null) return rootId(user);
        return db.sql("SELECT id FROM library_folder WHERE id=:id AND user_id=:user AND deleted_at IS NULL")
            .param("id",parent).param("user",user).query(Long.class).optional().orElseGet(() -> rootId(user));
    }

    @Transactional
    public void deleteForever(long user, Item request) {
        lockUser(user);
        Item item = items(List.of(request)).getFirst();
        if (item.type().equals("video")) {
            deletedVideo(user,item.id());
            deleteVideos(user,List.of(item.id()));
            return;
        }
        if (item.type().equals("document")) {
            deletedDocument(user,item.id());
            db.sql("DELETE FROM reading_document WHERE id=:id AND user_id=:user")
                .param("id",item.id()).param("user",user).update();
            return;
        }
        var folder = deletedFolder(user,item.id());
        List<Long> folders = new ArrayList<>(descendants(user,item.id()));
        var videos = db.sql("SELECT id FROM video WHERE user_id=:user AND folder_id IN (:ids)")
            .param("user",user).param("ids",folders).query(Long.class).list();
        if (!videos.isEmpty()) deleteVideos(user,videos);
        // Delete only documents placed in the bin with this folder. Older or separately
        // removed documents retain their existing state and fall back to the root.
        db.sql("DELETE FROM reading_document WHERE user_id=:user AND folder_id IN (:ids) AND trash_batch_id=:batch")
            .param("user",user).param("ids",folders).param("batch",folder.get("trash_batch_id")).update();
        Collections.reverse(folders);
        for (Long id : folders) {
            cleanup.enqueue(db.sql("""
                SELECT p.storage_key FROM upload_part p JOIN upload_session s ON s.id=p.upload_id
                WHERE s.user_id=:user AND s.folder_id=:id AND s.video_id IS NULL
                """).param("user",user).param("id",id).query(String.class).list());
            db.sql("DELETE FROM upload_session WHERE user_id=:user AND folder_id=:id AND video_id IS NULL")
                .param("user",user).param("id",id).update();
            db.sql("DELETE FROM library_folder WHERE user_id=:user AND id=:id").param("user",user).param("id",id).update();
        }
    }

    private void deleteVideos(long user,List<Long> videos) {
        cleanup.enqueue(db.sql("""
            SELECT CONCAT('recognition-audio/',id,'.m4a') FROM async_task WHERE user_id=:user AND resource_id IN (:ids)
                AND type='AI_RECOGNITION' AND JSON_UNQUOTE(JSON_EXTRACT(input_json,'$.audioExcerpt'))='true'
            """).param("user",user).param("ids",videos).query(String.class).list());
        cleanup.enqueue(db.sql("SELECT storage_key FROM media_asset WHERE user_id=:user AND video_id IN (:ids)")
            .param("user",user).param("ids",videos).query(String.class).list());
        cleanup.enqueue(db.sql("""
            SELECT p.storage_key FROM upload_part p JOIN upload_session s ON s.id=p.upload_id
            WHERE s.user_id=:user AND s.video_id IN (:ids)
            """).param("user",user).param("ids",videos).query(String.class).list());
        db.sql("DELETE FROM video WHERE user_id=:user AND id IN (:ids)").param("user",user).param("ids",videos).update();
    }

    private Map<String,Object> deletedFolder(long user,long id) {
        return db.sql("SELECT id,parent_id,name,trash_batch_id FROM library_folder WHERE user_id=:user AND id=:id AND deleted_at IS NOT NULL")
            .param("user",user).param("id",id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private Map<String,Object> deletedVideo(long user,long id) {
        return db.sql("SELECT id,folder_id,title FROM video WHERE user_id=:user AND id=:id AND deleted_at IS NOT NULL")
            .param("user",user).param("id",id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private Map<String,Object> deletedDocument(long user,long id) {
        return db.sql("SELECT id,folder_id FROM reading_document WHERE user_id=:user AND id=:id AND deleted_at IS NOT NULL")
            .param("user",user).param("id",id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private List<Long> descendants(long user,long folder) {
        return db.sql(SUBTREE + " SELECT id FROM subtree ORDER BY depth,id").param("user",user).param("folder",folder)
            .query(Long.class).list();
    }

    private String availableName(String type,long user,long container,String original) {
        boolean video = type.equals("video");
        String table = video ? "video" : "library_folder";
        String name = video ? "title" : "name";
        String parent = video ? "folder_id" : "parent_id";
        String candidate = original;
        for (int number = 2; occupied(table,name,parent,user,container,candidate); number++) {
            String suffix = " (" + number + ")";
            candidate = original.substring(0, Math.min(original.length(),200-suffix.length())) + suffix;
        }
        return candidate;
    }

    private boolean occupied(String table,String name,String parent,long user,long container,String candidate) {
        return db.sql("SELECT id FROM " + table + " WHERE " + name + "=:name AND " + parent + "=:parent AND user_id=:user AND deleted_at IS NULL")
            .param("name",candidate).param("parent",container).param("user",user).query(Long.class).optional().isPresent();
    }

    public List<Map<String,Object>> tags(long user) {
        return db.sql("SELECT id,name,color FROM user_tag WHERE user_id=:user ORDER BY name,id")
            .param("user",user).query(this::mapTag).list();
    }

    @Transactional
    public Map<String,Object> saveTag(long user, Long id, String name, String color) {
        lockUser(user);
        Map<String,Object> old = id == null ? Map.of() : requireTag(user,id);
        String displayName = name == null && id != null ? old.get("name").toString() : title(name,100);
        String tint = color != null ? color : old.getOrDefault("color","#2563EB").toString();
        if (!tint.matches("#[0-9a-fA-F]{6}")) throw ApiException.badRequest("INVALID_COLOR","颜色须为六位十六进制");
        try {
            if (id == null) {
                var holder = new GeneratedKeyHolder();
                db.sql("INSERT INTO user_tag(user_id,name,color) VALUES (:user,:name,:color)")
                    .param("user",user).param("name",displayName).param("color",tint).update(holder);
                id = holder.getKey().longValue();
            } else db.sql("UPDATE user_tag SET name=:name,color=:color WHERE user_id=:user AND id=:id")
                .param("name",displayName).param("color",tint).param("user",user).param("id",id).update();
        } catch (DuplicateKeyException ex) { throw nameExists(); }
        return requireTag(user,id);
    }

    private Map<String,Object> requireTag(long user,long id) {
        return db.sql("SELECT id,name,color FROM user_tag WHERE user_id=:user AND id=:id")
            .param("user",user).param("id",id).query(this::mapTag).optional().orElseThrow(ApiException::notFound);
    }

    @Transactional
    public void deleteTag(long user,long id) {
        lockUser(user);
        requireTag(user,id);
        db.sql("DELETE FROM user_tag WHERE user_id=:user AND id=:id").param("user",user).param("id",id).update();
    }

    @Transactional
    public void setTags(long user, List<Long> suppliedVideos, List<Long> suppliedTags, String operation) {
        lockUser(user);
        if (suppliedVideos == null || suppliedTags == null || suppliedVideos.isEmpty() ||
                suppliedVideos.size()>200 || suppliedTags.size()>100 || suppliedVideos.stream().anyMatch(Objects::isNull) || suppliedTags.stream().anyMatch(Objects::isNull)) {
            throw ApiException.badRequest("INVALID_TAG_SELECTION","无效的标签或视频选择");
        }
        String action = Objects.requireNonNullElse(operation,"REPLACE").toUpperCase(Locale.ROOT);
        if (!List.of("ADD","REMOVE","REPLACE").contains(action)) throw ApiException.badRequest("INVALID_TAG_OPERATION","不支持的标签操作");
        var videos = new LinkedHashSet<>(suppliedVideos);
        var tags = new LinkedHashSet<>(suppliedTags);
        for (Long video : videos) requireAvailableVideo(user,video);
        for (Long tag : tags) requireTag(user,tag);
        if (action.equals("REPLACE")) {
            db.sql("DELETE FROM video_tag WHERE user_id=:user AND video_id IN (:ids)")
                .param("user",user).param("ids",videos).update();
        }
        if (tags.isEmpty()) return;
        if (action.equals("REMOVE")) {
            db.sql("DELETE FROM video_tag WHERE user_id=:user AND video_id IN (:ids) AND tag_id IN (:tags)")
                .param("user",user).param("ids",videos).param("tags",tags).update();
        } else for (Long video : videos) {
            db.sql("""
                INSERT IGNORE INTO video_tag(user_id,video_id,tag_id)
                  SELECT :user,:id,id FROM user_tag WHERE user_id=:user AND id IN (:tags)
                """).param("user",user).param("id",video).param("tags",tags).update();
        }
    }

    private List<Item> items(List<Item> requested) {
        if (requested == null || requested.isEmpty() || requested.size()>200) {
            throw ApiException.badRequest("INVALID_SELECTION","请选择 1 至 200 项资源");
        }
        var clean = new LinkedHashSet<Item>();
        for (Item item : requested) {
            if (item == null || item.id() == null || item.id()<1 || item.type()==null) {
                throw ApiException.badRequest("INVALID_RESOURCE","资源类型或标识无效");
            }
            String type = item.type().toLowerCase(Locale.ROOT);
            if (!List.of("folder","video","document").contains(type)) throw ApiException.badRequest("INVALID_RESOURCE","资源类型无效");
            clean.add(new Item(type,item.id()));
        }
        return List.copyOf(clean);
    }

    private void attachTags(long user,List<Map<String,Object>> videos) {
        if (videos.isEmpty()) return;
        Map<String,List<Map<String,Object>>> byVideo = new LinkedHashMap<>();
        var ids = videos.stream().map(video -> Long.parseLong(video.get("id").toString())).toList();
        db.sql("""
            SELECT vt.video_id,t.id,t.name,t.color FROM video_tag vt JOIN user_tag t ON t.id=vt.tag_id
            WHERE vt.user_id=:user AND t.user_id=:user AND vt.video_id IN (:ids) ORDER BY t.name,t.id
            """).param("user",user).param("ids",ids).query((rs,i) -> {
                byVideo.computeIfAbsent(rs.getString("video_id"), ignored -> new ArrayList<>()).add(mapTag(rs,i));
                return 0;
            }).list();
        for (var video : videos) video.put("tags",byVideo.getOrDefault(video.get("id"),List.of()));
    }

    private static String folderIcon(String icon) {
        if (FOLDER_ICONS.contains(icon)) return icon;
        if (icon.startsWith("symbol:")) {
            String symbol = icon.substring("symbol:".length());
            if (symbol.length() <= 32 && !symbol.isBlank() && FOLDER_SYMBOL.matcher(symbol).matches()
                    && symbol.codePoints().noneMatch(Character::isISOControl)) return icon;
        }
        throw ApiException.badRequest("INVALID_FOLDER_ICON", "请选择一个图标或输入一个符号");
    }

    private static String folderColor(String color) {
        if (color == null || color.isEmpty()) return null;
        if (!FOLDER_COLOR.matcher(color).matches()) throw ApiException.badRequest("INVALID_FOLDER_COLOR", "请选择有效的文件夹颜色");
        return color.toUpperCase(Locale.ROOT);
    }

    private static void mapFolderAppearance(ResultSet row, Map<String,Object> result) throws SQLException {
        result.put("icon", row.getString("icon"));
        result.put("color", row.getString("color"));
    }

    private Map<String,Object> mapFolder(ResultSet row,int index) throws SQLException {
        var result = new LinkedHashMap<String,Object>();
        result.put("id",row.getString("id")); result.put("type","folder"); result.put("name",row.getString("name"));
        result.put("parentId",row.getString("parent_id")); result.put("hasChildren",row.getBoolean("has_children"));
        result.put("root",row.getBoolean("root_flag")); result.put("updatedAt",iso(row.getTimestamp("updated_at")));
        mapFolderAppearance(row, result);
        result.put("deletedAt",iso(row.getTimestamp("deleted_at")));
        return result;
    }

    private Map<String,Object> mapVideo(ResultSet row,int index) throws SQLException {
        var result = new LinkedHashMap<String,Object>();
        result.put("id",row.getString("id")); result.put("type","video");
        result.put("name",row.getString("title")); result.put("title",row.getString("title"));
        result.put("folderId",row.getString("folder_id")); result.put("originalFilename",row.getString("original_filename"));
        result.put("mimeType",row.getString("mime_type")); result.put("durationMs",row.getObject("duration_ms",Long.class));
        result.put("mediaKind",row.getString("media_kind"));
        result.put("localFileKey",row.getString("local_file_key"));
        if (row.getString("source_url")!=null)
            result.put("online",OnlineVideo.stored(row.getString("source_url"),row.getInt("start_seconds")));
        result.put("audioSampleRate",row.getObject("audio_sample_rate",Integer.class)); result.put("audioChannels",row.getObject("audio_channels",Integer.class));
        result.put("width",row.getObject("width",Integer.class)); result.put("height",row.getObject("height",Integer.class));
        result.put("sizeBytes",row.getLong("size_bytes")); result.put("mediaStatus",row.getString("media_status"));
        result.put("subtitleStatus",row.getString("subtitle_status")); result.put("note",row.getString("note"));
        result.put("lastStudiedAt",iso(row.getTimestamp("last_studied_at")));
        result.put("positionMs",row.getLong("position_ms")); result.put("completed",row.getBoolean("completed"));
        result.put("favorited",row.getBoolean("favorited"));
        result.put("updatedAt",iso(row.getTimestamp("updated_at"))); result.put("createdAt",iso(row.getTimestamp("created_at")));
        result.put("deletedAt",iso(row.getTimestamp("deleted_at")));
        result.put("coverUrl", MediaAccessService.coverUrl(row.getString("cover_id"), row.getString("cover_key")));
        return result;
    }

    private Map<String,Object> mapDocument(ResultSet row,int index) throws SQLException {
        var result = new LinkedHashMap<String,Object>();
        result.put("id",row.getString("id")); result.put("type","document"); result.put("name",row.getString("title"));
        result.put("format",row.getString("source_format")); result.put("folderId",row.getString("folder_id"));
        result.put("createdAt",iso(row.getTimestamp("created_at"))); result.put("updatedAt",iso(row.getTimestamp("updated_at")));
        result.put("deletedAt",iso(row.getTimestamp("deleted_at")));
        return result;
    }

    private Map<String,Object> mapTag(ResultSet row,int index) throws SQLException {
        return Map.of("id",row.getString("id"),"name",row.getString("name"),"color",row.getString("color"));
    }

    private String title(String value,int max) {
        String cleaned = value == null ? "" : value.strip();
        if (cleaned.isBlank() || cleaned.length()>max || cleaned.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.badRequest("INVALID_NAME","名称须为 1 至 " + max + " 字符");
        }
        return cleaned;
    }
    private String iso(Timestamp value) { return value == null ? null : value.toInstant().toString(); }
    private ApiException nameExists() { return ApiException.conflict("NAME_EXISTS","该位置已有同名资源"); }

    private record Page(int number,int size) {
        Page { number = Math.max(1,number); size = Math.clamp(size,1,100); }
        long offset() { return (long)(number-1)*size; }
    }
}
