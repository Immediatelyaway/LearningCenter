package io.lingua.workspace.library;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.media.MediaKind;
import io.lingua.workspace.storage.StorageCleanup;
import io.lingua.workspace.storage.StorageService;
import io.lingua.workspace.task.TaskService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class UploadService {
    private final JdbcClient db;
    private final LibraryService library;
    private final StorageService storage;
    private final StorageCleanup cleanup;
    private final TaskService tasks;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final long maxFile;
    private final long quota;
    private final int chunkSize;
    private final int retentionHours;
    private final int fileConcurrency;
    private final int chunkConcurrency;

    public record Upload(long id, long userId, Long folderId, String filename, long size, int chunkSize,
                         String status, Instant expiresAt, Long videoId, Long taskId) {}
    public record Part(int number, long size, String checksum, String storageKey) {}

    public UploadService(JdbcClient db, LibraryService library, StorageService storage, StorageCleanup cleanup,
            TaskService tasks, ObjectMapper json, TransactionTemplate tx,
            @Value("${workspace.upload.max-file-bytes:5368709120}") long maxFile,
            @Value("${workspace.upload.quota-bytes:53687091200}") long quota,
            @Value("${workspace.upload.chunk-size:8388608}") int chunkSize,
            @Value("${workspace.upload.retention-hours:48}") int retentionHours,
            @Value("${workspace.upload.file-concurrency:2}") int fileConcurrency,
            @Value("${workspace.upload.chunk-concurrency:3}") int chunkConcurrency) {
        this.db = db; this.library = library; this.storage = storage; this.cleanup = cleanup;
        this.tasks = tasks; this.json = json; this.tx = tx; this.maxFile = maxFile; this.quota = quota;
        this.chunkSize = Math.clamp(chunkSize, 64 * 1024, 64 * 1024 * 1024);
        this.retentionHours = Math.max(1,retentionHours);
        this.fileConcurrency = Math.clamp(fileConcurrency,1,8);
        this.chunkConcurrency = Math.clamp(chunkConcurrency,1,8);
    }

    public Map<String,Object> limits() {
        return Map.of("maxFileBytes",Math.min(maxFile,quota),"quotaBytes",quota,"chunkSize",chunkSize,
            "fileConcurrency",fileConcurrency,"chunkConcurrency",chunkConcurrency);
    }

    @Transactional
    public Map<String,Object> start(long user, Long folder, String filename, Long size, String fingerprint) {
        library.lockUser(user);
        long target = library.folderId(user,folder);
        validateFile(filename,size,fingerprint);
        var previous = db.sql("""
            SELECT * FROM upload_session WHERE user_id=:user AND folder_id=:folder AND filename=:filename
               AND expected_size=:size AND fingerprint=:fingerprint AND status='OPEN' AND expires_at>CURRENT_TIMESTAMP(3)
            ORDER BY id DESC LIMIT 1
            """).param("user",user).param("folder",target).param("filename",filename).param("size",size)
            .param("fingerprint",fingerprint).query(this::map).optional();
        if (previous.isPresent()) return view(previous.get());
        long videoBytes = db.sql("SELECT COALESCE(SUM(size_bytes),0) FROM video WHERE user_id=:user AND local_file_key IS NULL")
            .param("user",user).query(Long.class).single();
        long reserved = db.sql("""
            SELECT COALESCE(SUM(expected_size),0) FROM upload_session
            WHERE user_id=:user AND status='OPEN' AND expires_at>CURRENT_TIMESTAMP(3)
            """).param("user",user).query(Long.class).single();
        if (size > quota - videoBytes - reserved) {
            throw ApiException.conflict("UPLOAD_QUOTA_EXCEEDED","剩余存储空间不足");
        }
        var keys = new GeneratedKeyHolder();
        db.sql("""
            INSERT INTO upload_session(user_id,folder_id,filename,expected_size,chunk_size,fingerprint,status,expires_at)
            VALUES (:user,:folder,:filename,:size,:chunkSize,:fingerprint,'OPEN',TIMESTAMPADD(HOUR,:retention,CURRENT_TIMESTAMP(3)))
            """).param("user",user).param("folder",target).param("filename",filename).param("size",size)
            .param("chunkSize",chunkSize).param("fingerprint",fingerprint).param("retention",retentionHours).update(keys);
        return view(require(user,keys.getKey().longValue(),false));
    }

    private void validateFile(String filename,Long size,String fingerprint) {
        if (filename == null || filename.length()>255 || filename.indexOf('/')>=0 || filename.indexOf('\\')>=0 ||
                filename.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.badRequest("INVALID_MEDIA_FILENAME","文件名无效");
        }
        MediaKind.fromFilename(filename);
        if (size == null || size<1 || size>maxFile) {
            throw ApiException.badRequest("INVALID_VIDEO_SIZE","文件大小超出上传限制");
        }
        if (fingerprint == null || fingerprint.isBlank() || fingerprint.length()>200) {
            throw ApiException.badRequest("INVALID_FINGERPRINT","缺少文件指纹");
        }
    }

    public Map<String,Object> view(long user,long id) { return view(require(user,id,false)); }

    public Map<String,Object> part(long user,long id,int number,String checksum,long declaredLength,InputStream source) throws IOException {
        Upload upload = require(user,id,false);
        requireOpen(upload);
        if (checksum == null || !checksum.matches("[a-fA-F0-9]{64}")) {
            throw ApiException.badRequest("CHUNK_CHECKSUM_REQUIRED","请输入有效的分片 SHA-256 校验值");
        }
        String expectedHash = checksum.toLowerCase(Locale.ROOT);
        if (number < 0 || number >= totalParts(upload)) throw ApiException.badRequest("CHUNK_OUT_OF_RANGE","分片编号无效");
        long expected = Math.min(upload.chunkSize(),upload.size() - (long) number * upload.chunkSize());
        if (declaredLength>=0 && declaredLength!=expected) throw ApiException.badRequest("CHUNK_SIZE_MISMATCH","分片长度不正确");
        String scratchKey = "staging/" + UUID.randomUUID() + ".part";
        Path scratch = storage.resolve(scratchKey);
        Files.createDirectories(scratch.getParent());
        try {
            String actual = readChunk(source,scratch,expected);
            if (!actual.equals(expectedHash)) throw ApiException.badRequest("CHUNK_HASH_MISMATCH","分片校验失败，请重试");
            return tx.execute(transaction -> {
                Upload current = require(user,id,true);
                requireOpen(current);
                var known = db.sql("SELECT checksum FROM upload_part WHERE upload_id=:id AND part_number=:number")
                    .param("id",id).param("number",number).query(String.class).optional();
                if (known.isPresent()) {
                    if (!known.get().equals(expectedHash)) throw ApiException.conflict("CHUNK_CONFLICT","已上传同编号的不同分片");
                    return view(current);
                }
                String key = "uploads/" + user + "/" + id + "/" + number + ".part";
                try { storage.publish(scratch,key); }
                catch(IOException ex) { throw new IllegalStateException("Unable to persist upload part",ex); }
                db.sql("INSERT INTO upload_part(upload_id,part_number,size_bytes,checksum,storage_key) VALUES (:id,:number,:size,:hash,:key)")
                    .param("id",id).param("number",number).param("size",expected).param("hash",expectedHash).param("key",key).update();
                db.sql("UPDATE upload_session SET expires_at=TIMESTAMPADD(HOUR,:hours,CURRENT_TIMESTAMP(3)) WHERE id=:id")
                    .param("id",id).param("hours",retentionHours).update();
                return view(current);
            });
        } finally { Files.deleteIfExists(scratch); }
    }

    private String readChunk(InputStream source,Path target,long expected) throws IOException {
        var digest = sha256();
        try (var sink=Files.newOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            long remaining = expected;
            while (remaining>0) {
                int read = source.read(buffer,0,(int)Math.min(buffer.length,remaining));
                if (read<0) throw ApiException.badRequest("CHUNK_SIZE_MISMATCH","分片长度不正确");
                sink.write(buffer,0,read);
                digest.update(buffer,0,read);
                remaining -= read;
            }
            if (source.read()!=-1) throw ApiException.badRequest("CHUNK_SIZE_MISMATCH","分片长度不正确");
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    public static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    @Transactional
    public Map<String,Object> complete(long user,long id) {
        library.lockUser(user);
        Upload upload = require(user,id,true);
        if (upload.taskId()!=null) return completion(upload);
        requireOpen(upload);
        List<Part> parts = parts(id);
        if (parts.size()!=totalParts(upload) || parts.stream().mapToLong(Part::size).sum()!=upload.size()) {
            throw ApiException.conflict("UPLOAD_INCOMPLETE","请先上传所有分片");
        }
        long folder = library.folderId(user,upload.folderId());
        long video = library.insertVideo(user,folder,upload.filename(),upload.size());
        TaskService.Task task = tasks.enqueue(user,video,"MEDIA_PROCESS",
            json.createObjectNode().put("uploadId",Long.toString(id)).put("title",upload.filename()),"upload-"+id);
        db.sql("UPDATE upload_session SET status='PROCESSING',video_id=:video,task_id=:task WHERE id=:id")
            .param("video",video).param("task",task.id()).param("id",id).update();
        return completion(require(user,id,false));
    }

    private Map<String,Object> completion(Upload upload) {
        TaskService.Task task=tasks.require(upload.userId(),upload.taskId());
        return Map.of("taskId",Long.toString(upload.taskId()),"videoId",Long.toString(upload.videoId()),"status",task.status());
    }

    @Transactional
    public void cancel(long user,long id) {
        Upload upload=require(user,id,true);
        if (upload.status().equals("CANCELLED")) return;
        requireOpen(upload);
        removeParts(id);
        db.sql("UPDATE upload_session SET status='CANCELLED' WHERE id=:id").param("id",id).update();
    }

    @Scheduled(fixedDelayString="${workspace.upload.cleanup-delay-ms:60000}")
    public void cleanExpired() {
        var ids=db.sql("SELECT id FROM upload_session WHERE status='OPEN' AND expires_at<CURRENT_TIMESTAMP(3) ORDER BY expires_at LIMIT 25")
            .query(Long.class).list();
        for (Long id:ids) tx.executeWithoutResult(transaction -> {
            var expired=db.sql("SELECT id FROM upload_session WHERE id=:id AND status='OPEN' AND expires_at<CURRENT_TIMESTAMP(3) FOR UPDATE")
                .param("id",id).query(Long.class).optional();
            if (expired.isPresent()) {
                removeParts(id);
                db.sql("UPDATE upload_session SET status='EXPIRED' WHERE id=:id").param("id",id).update();
            }
        });
    }

    public Upload require(long user,long id,boolean lock) {
        return db.sql("SELECT * FROM upload_session WHERE id=:id AND user_id=:user" + (lock ? " FOR UPDATE" : ""))
            .param("id",id).param("user",user).query(this::map).optional().orElseThrow(ApiException::notFound);
    }

    public List<Part> parts(long id) {
        return db.sql("SELECT part_number,size_bytes,checksum,storage_key FROM upload_part WHERE upload_id=:id ORDER BY part_number")
            .param("id",id).query((rs,i) -> new Part(rs.getInt("part_number"),rs.getLong("size_bytes"),rs.getString("checksum"),rs.getString("storage_key"))).list();
    }

    public void removeParts(long id) {
        cleanup.enqueue(parts(id).stream().map(Part::storageKey).toList());
        db.sql("DELETE FROM upload_part WHERE upload_id=:id").param("id",id).update();
    }

    private void requireOpen(Upload upload) {
        if (!upload.status().equals("OPEN") || upload.expiresAt().isBefore(Instant.now())) {
            throw ApiException.conflict("UPLOAD_NOT_OPEN","上传会话已结束或过期");
        }
    }

    private int totalParts(Upload upload) { return Math.toIntExact(1+(upload.size()-1)/upload.chunkSize()); }

    private Map<String,Object> view(Upload upload) {
        var result = new LinkedHashMap<String,Object>();
        List<Part> parts = parts(upload.id());
        result.put("id",Long.toString(upload.id())); result.put("uploadId",Long.toString(upload.id()));
        result.put("filename",upload.filename()); result.put("folderId",asId(upload.folderId()));
        result.put("expectedSize",upload.size()); result.put("chunkSize",upload.chunkSize());
        result.put("status",upload.status()); result.put("videoId",asId(upload.videoId())); result.put("taskId",asId(upload.taskId()));
        result.put("receivedParts",parts.stream().map(Part::number).toList());
        result.put("confirmedBytes",upload.status().equals("COMPLETED") ? upload.size() : parts.stream().mapToLong(Part::size).sum());
        result.put("expiresAt",upload.expiresAt().toString());
        return result;
    }

    private String asId(Long id) { return id == null ? null : id.toString(); }

    private Upload map(ResultSet row,int index) throws SQLException {
        return new Upload(row.getLong("id"),row.getLong("user_id"),row.getObject("folder_id",Long.class),
            row.getString("filename"),row.getLong("expected_size"),row.getInt("chunk_size"),row.getString("status"),
            row.getTimestamp("expires_at").toInstant(),row.getObject("video_id",Long.class),row.getObject("task_id",Long.class));
    }
}
