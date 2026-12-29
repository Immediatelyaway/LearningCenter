package io.lingua.workspace.media;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.storage.StorageCleanup;
import io.lingua.workspace.storage.StorageService;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class MediaAccessService {
    private static final String URL = "/api/v1/media/";
    private final JdbcClient db;
    private final LibraryService library;
    private final StorageService storage;
    private final StorageCleanup cleanup;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public static String coverUrl(String id, String storageKey) {
        if (id == null) return null;
        String version = storageKey == null ? "" : "?v=" + storageKey.substring(storageKey.lastIndexOf('/') + 1);
        return "/api/v1/media/" + id + "/content" + version;
    }

    public record Asset(long id, String type, String key, String mimeType, long bytes, String originalFilename) {
        public String url() { return URL + id + "/content"; }
    }

    public MediaAccessService(JdbcClient db, LibraryService library, StorageService storage,
                              StorageCleanup cleanup, TransactionTemplate tx,ObjectMapper json) {
        this.db=db; this.library=library; this.storage=storage; this.cleanup=cleanup; this.tx=tx; this.json=json;
    }

    public Path original(long user,long video) {
        library.requireAvailableVideo(user,video);
        var asset=findType(user,video,"ORIGINAL").orElseThrow(ApiException::notFound);
        return path(asset);
    }

    public Path path(Asset asset) {
        Path file=storage.resolve(asset.key());
        if (!Files.isRegularFile(file)) throw ApiException.notFound();
        return file;
    }

    public Asset require(long user,long id) {
        return db.sql("""
            SELECT m.id,m.asset_type,m.storage_key,m.mime_type,m.size_bytes,v.original_filename
             FROM media_asset m JOIN video v ON m.video_id=v.id AND m.user_id=v.user_id
            WHERE m.id=:id AND m.user_id=:user AND m.status='READY' AND v.deleted_at IS NULL
            """).param("id",id).param("user",user).query(this::map).optional().orElseThrow(ApiException::notFound);
    }

    public Optional<Asset> findType(long user,long video,String type) {
        return db.sql("""
            SELECT m.id,m.asset_type,m.storage_key,m.mime_type,m.size_bytes,v.original_filename
             FROM media_asset m JOIN video v ON m.video_id=v.id AND m.user_id=v.user_id
            WHERE m.video_id=:video AND m.user_id=:user AND m.asset_type=:type AND m.status='READY' AND v.deleted_at IS NULL
            """).param("video",video).param("user",user).param("type",type).query(this::map).optional();
    }

    public Map<String,Object> playback(long user,long video) {
        var row=library.requireVideo(user,video);
        var original=findType(user,video,"ORIGINAL");
        var playback=findType(user,video,"PLAYBACK").or(() -> original.filter(asset -> "video/mp4".equals(asset.mimeType())));
        var result=new LinkedHashMap<String,Object>();
        result.put("mediaStatus",row.get("mediaStatus"));
        result.put("status",row.get("mediaStatus"));
        result.put("durationMs",row.get("durationMs"));
        result.put("mediaKind",row.get("mediaKind"));
        result.put("localFileKey",row.get("localFileKey"));
        boolean ready="READY".equals(row.get("mediaStatus"));
        result.put("url",ready ? playback.map(Asset::url).orElse(null) : null);
        if (ready && row.get("online")!=null) {
            result.put("online",row.get("online"));
            result.put("title",row.get("title"));
        }
        if ("AUDIO".equals(row.get("mediaKind"))) {
            result.put("waveform",ready ? waveform(user,video) : json.createArrayNode());
            result.put("audioSampleRate",row.get("audioSampleRate"));
            result.put("audioChannels",row.get("audioChannels"));
        }
        result.put("downloadUrl",original.map(asset -> asset.url()+"?download=true").orElse(null));
        result.put("coverUrl",row.get("coverUrl"));
        return result;
    }

    private JsonNode waveform(long user,long video) {
        String peaks=db.sql("SELECT audio_waveform FROM video WHERE id=:id AND user_id=:user AND deleted_at IS NULL")
                .param("id",video).param("user",user).query(String.class).optional().orElse("[]");
        try { return json.readTree(peaks); }
        catch(JsonProcessingException error) { throw new IllegalStateException("Stored audio waveform is invalid",error); }
    }

    // Called inside the processing task's write transaction. Serialize with manual cover changes.
    boolean needsDefaultCover(long user, long video) {
        library.lockUser(user);
        return findType(user,video,"COVER").isEmpty();
    }

    public Map<String,Object> cover(long user,long video,MultipartFile file) throws IOException {
        library.requireAvailableVideo(user,video);
        if (file.getSize()<=0 || file.getSize()>10*1024*1024) {
            throw ApiException.badRequest("INVALID_COVER","封面须为 10 MiB 以内的图片");
        }
        BufferedImage image;
        try (var input=file.getInputStream(); var stream=ImageIO.createImageInputStream(input)) {
            var readers=ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw ApiException.badRequest("INVALID_COVER","请选择 JPEG 或 PNG 图片");
            var reader=readers.next();
            try {
                reader.setInput(stream,true,true);
                if (reader.getWidth(0)>4096 || reader.getHeight(0)>4096) {
                    throw ApiException.badRequest("INVALID_COVER","封面边长不能超过 4096 像素");
                }
                image=reader.read(0);
            } finally { reader.dispose(); }
        }
        Path scratch=storage.resolve("staging/"+UUID.randomUUID()+".jpg");
        Files.createDirectories(scratch.getParent());
        try {
            BufferedImage rgb=new BufferedImage(image.getWidth(),image.getHeight(),BufferedImage.TYPE_INT_RGB);
            var graphics=rgb.createGraphics();
            try { graphics.drawImage(image,0,0,null); } finally { graphics.dispose(); }
            ImageIO.write(rgb,"jpg",scratch.toFile());
            String key="assets/"+user+"/"+video+"/cover-"+UUID.randomUUID()+".jpg";
            return tx.execute(transaction -> {
                library.lockUser(user);
                library.requireAvailableVideo(user,video);
                var previous=findType(user,video,"COVER");
                try {
                    long bytes=Files.size(scratch);
                    storage.publish(scratch,key);
                    save(user,video,"COVER",key,"image/jpeg",bytes,null);
                } catch(IOException ex) { throw new IllegalStateException("Unable to save video cover",ex); }
                previous.ifPresent(asset -> cleanup.enqueue(List.of(asset.key())));
                return Map.of("coverUrl",findType(user,video,"COVER").orElseThrow().url());
            });
        } finally { Files.deleteIfExists(scratch); }
    }

    void save(long user,long video,String type,String key,String mime,long bytes,String hash) {
        db.sql("""
            INSERT INTO media_asset(user_id,video_id,asset_type,storage_key,mime_type,size_bytes,checksum)
            VALUES (:user,:video,:type,:key,:mime,:bytes,:hash) AS incoming
            ON DUPLICATE KEY UPDATE storage_key=incoming.storage_key,mime_type=incoming.mime_type,
                size_bytes=incoming.size_bytes,checksum=incoming.checksum
            """).param("user",user).param("video",video).param("type",type).param("key",key).param("mime",mime)
            .param("bytes",bytes).param("hash",hash).update();
    }

    private Asset map(java.sql.ResultSet rs,int index) throws java.sql.SQLException {
        return new Asset(rs.getLong("id"),rs.getString("asset_type"),rs.getString("storage_key"),
            rs.getString("mime_type"),rs.getLong("size_bytes"),rs.getString("original_filename"));
    }
}
