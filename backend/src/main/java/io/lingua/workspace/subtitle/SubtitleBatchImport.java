package io.lingua.workspace.subtitle;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.UploadService;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** A batch is previewed without writes. Only previously matched, unchanged items can be applied. */
@Service
public class SubtitleBatchImport {
    public record Source(int index, String name, byte[] bytes, String targetVideoId) {
        public Source(int index, String name, byte[] bytes) { this(index, name, bytes, null); }
    }

    public record Item(int index, String name, String videoId, String videoTitle, int segments,
                       boolean overwrite, String status, String message, String fingerprint) {
        public boolean ready() { return "READY".equals(status); }

        private Item result(String state, String reason) {
            return new Item(index, name, videoId, videoTitle, segments, overwrite, state, reason, null);
        }
    }

    private record Target(String id, String title, String original, Long duration, Long trackId, long revision,
                          boolean populated, boolean busy) {}

    private static final Logger log = LoggerFactory.getLogger(SubtitleBatchImport.class);
    private static final Pattern SPACES = Pattern.compile("(?U)\\s+");
    private static final Pattern MEDIA = Pattern.compile("\\.(?:mp4|mov|mkv|webm|m4v|mp3|m4a|wav|ogg|flac|aac|opus)$");
    private static final Pattern SUBTITLE = Pattern.compile("\\.(?:json|srt|vtt)$");
    // SubtitleController.export appends a language or a pair of languages to the video title.
    private static final String LANGUAGE = "(?:en(?:-us|-gb)?|zh(?:-cn|-tw|-hk|-hans|-hant)?|ja|ko|es|fr|de|pt|it|ru|ar|hi|vi|th|id)";
    private static final Pattern EXPORTED = Pattern.compile("[._-]" + LANGUAGE + "(?:-" + LANGUAGE + ")?$");
    private static final String TARGETS = """
            SELECT v.id,v.title,v.original_filename,v.duration_ms,t.id AS track_id,t.revision,
                   EXISTS(SELECT 1 FROM subtitle_segment s WHERE s.track_id=t.id) AS populated,
                   EXISTS(SELECT 1 FROM subtitle_recognition_draft d JOIN async_task a ON a.id=d.task_id
                          WHERE d.track_id=t.id AND a.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED')) AS busy
            FROM video v
            LEFT JOIN subtitle_track t ON t.video_id=v.id AND t.user_id=v.user_id AND t.canonical_slot=1
            WHERE v.user_id=:user AND v.deleted_at IS NULL
            """;

    private final JdbcClient jdbc;
    private final SubtitleFormats formats;
    private final SubtitleService subtitles;
    private final TransactionTemplate perFile;

    public SubtitleBatchImport(JdbcClient jdbc, SubtitleFormats formats, SubtitleService subtitles,
                               PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.formats = formats;
        this.subtitles = subtitles;
        this.perFile = new TransactionTemplate(transactions);
        perFile.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        perFile.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public List<Item> preview(long user, List<Source> files) {
        var catalog = new Catalog(targets(user, null));
        var matches = files.stream().map(catalog::match).toList();
        var counts = new HashMap<String, Integer>();
        for (var match : matches) {
            if (match.size() == 1) counts.merge(match.iterator().next().id(), 1, Integer::sum);
        }
        var results = new ArrayList<Item>(files.size());
        for (int i = 0; i < files.size(); i++) {
            var file = files.get(i);
            var match = matches.get(i);
            var target = match.size() == 1 ? match.iterator().next() : null;
            var item = new Item(file.index(), file.name(), target == null ? null : target.id(),
                    target == null ? null : target.title(), 0, target != null && target.populated(), null, null, null);
            if (match.isEmpty()) {
                results.add(item.result("UNMATCHED", file.targetVideoId() == null ? "未找到同名资源" : "指定的资源不存在或已移除"));
            } else if (match.size() > 1) {
                results.add(item.result("AMBIGUOUS", "找到 " + match.size() + " 个同名资源，请指定要导入的资源"));
            } else if (counts.get(target.id()) > 1) {
                results.add(item.result("DUPLICATE", "多个附件对应同一资源，请只保留一份字幕"));
            } else if (target.busy()) {
                results.add(item.result("BUSY", "正在识别字幕，请在识别结束后重试"));
            } else {
                try {
                    var parsed = parse(file, target);
                    results.add(new Item(file.index(), file.name(), target.id(), target.title(), parsed.total(),
                            target.populated(), "READY", target.populated() ? "将替换已有字幕" : "可导入",
                            fingerprint(user, file, target)));
                } catch (ApiException e) {
                    results.add(item.result("INVALID", e.getMessage()));
                }
            }
        }
        return results;
    }

    public List<Item> apply(long user, List<Source> files, List<Item> confirmed) {
        return apply(user, files, confirmed, () -> false);
    }

    public List<Item> apply(long user, List<Source> files, List<Item> confirmed, BooleanSupplier cancelled) {
        var catalog = new Catalog(targets(user, null));
        var byIndex = new HashMap<Integer, Source>();
        for (var file : files) byIndex.put(file.index(), file);
        var results = new ArrayList<Item>(confirmed.size());
        boolean stopped = false;
        for (var item : confirmed) {
            if (!item.ready()) {
                results.add(item);
                continue;
            }
            if (stopped || cancelled.getAsBoolean()) {
                stopped = true;
                results.add(item.result("CANCELLED", "已停止，未导入"));
                continue;
            }
            var file = byIndex.get(item.index());
            var match = file == null ? Set.<Target>of() : catalog.match(file);
            var target = match.size() == 1 ? match.iterator().next() : null;
            if (target == null || !target.id().equals(item.videoId()) || !file.name().equals(item.name())
                    || file.bytes() == null || target.populated() != item.overwrite() || target.busy()
                    || !fingerprint(user, file, target).equals(item.fingerprint())) {
                results.add(stale(item));
                continue;
            }
            try {
                var parsed = parse(file, target);
                results.add(perFile.execute(tx -> {
                    // All track edits lock this video before writing. A newer revision must never be overwritten.
                    var locked = targets(user, target.id());
                    if (locked.size() != 1 || !target.equals(locked.getFirst())) return stale(item);
                    subtitles.importDocument(user, Long.parseLong(target.id()), parsed);
                    return item.result("IMPORTED", "已导入 " + parsed.total() + " 条字幕");
                }));
            } catch (ApiException e) {
                results.add(item.result("FAILED", e.getMessage()));
            } catch (RuntimeException e) {
                log.warn("Could not import subtitles for video {} ({})", target.id(), e.getClass().getSimpleName());
                results.add(item.result("FAILED", "字幕保存失败，原字幕已保留，请重试"));
            }
        }
        return results;
    }

    private static Item stale(Item item) {
        return item.result("STALE", "附件、匹配的资源或字幕已变更，请重新确认");
    }

    private SubtitleFormats.Parsed parse(Source file, Target target) {
        if (file.bytes() == null) throw SubtitleDocument.invalid("附件内容不可用，请重新添加");
        var parsed = formats.parse(file.name(), file.bytes(), null, null, null, null,
                SubtitleFormats.ImportMode.AUTO, null, target.duration());
        if (!parsed.errors().isEmpty()) {
            var error = parsed.errors().getFirst();
            throw SubtitleDocument.invalid((error.entry() > 0 ? "第 " + error.entry() + " 条：" : "") + error.message());
        }
        return parsed;
    }

    private List<Target> targets(long user, String lockId) {
        var query = jdbc.sql(TARGETS + (lockId == null ? "" : " AND v.id=:id FOR UPDATE")).param("user", user);
        if (lockId != null) query.param("id", Long.parseLong(lockId));
        return query.query((rs, row) -> new Target(rs.getString("id"), rs.getString("title"),
                rs.getString("original_filename"), rs.getObject("duration_ms", Long.class),
                rs.getObject("track_id", Long.class), rs.getLong("revision"),
                rs.getBoolean("populated"), rs.getBoolean("busy"))).list();
    }

    private static String fingerprint(long user, Source file, Target target) {
        var hash = UploadService.sha256();
        for (var part : List.of(Long.toString(user), Integer.toString(file.index()), file.name(),
                String.valueOf(file.targetVideoId()), target.id(), target.title(), target.original(),
                String.valueOf(target.duration()), String.valueOf(target.trackId()), Long.toString(target.revision()))) {
            hash.update(part.getBytes(StandardCharsets.UTF_8));
            hash.update((byte) 0);
        }
        return HexFormat.of().formatHex(hash.digest(file.bytes()));
    }

    private static String normalize(String name) {
        var canonical = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return SPACES.matcher(canonical).replaceAll("");
    }

    private static class Catalog {
        private final Map<String, Target> ids = new HashMap<>();
        private final Map<String, Set<Target>> names = new HashMap<>();

        Catalog(List<Target> targets) {
            for (var target : targets) {
                ids.put(target.id(), target);
                for (var title : List.of(target.title(), target.original())) {
                    var key = MEDIA.matcher(normalize(title)).replaceFirst("");
                    if (!key.isEmpty()) names.computeIfAbsent(key, k -> new HashSet<>()).add(target);
                }
            }
        }

        Set<Target> match(Source file) {
            if (file.targetVideoId() != null) {
                var target = ids.get(file.targetVideoId());
                return target == null ? Set.of() : Set.of(target);
            }
            var stem = SUBTITLE.matcher(normalize(file.name())).replaceFirst("");
            var plain = MEDIA.matcher(stem).replaceFirst("");
            if (names.containsKey(plain)) return names.get(plain);
            var exported = MEDIA.matcher(EXPORTED.matcher(stem).replaceFirst("")).replaceFirst("");
            return names.getOrDefault(exported, Set.of());
        }
    }
}
