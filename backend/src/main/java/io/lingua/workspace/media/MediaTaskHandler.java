package io.lingua.workspace.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.UploadService;
import io.lingua.workspace.storage.StorageService;
import io.lingua.workspace.task.TaskExecution;
import io.lingua.workspace.task.TaskHandler;
import io.lingua.workspace.task.TaskService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class MediaTaskHandler implements TaskHandler {
    private final JdbcClient db;
    private final ObjectMapper json;
    private final StorageService storage;
    private final MediaAccessService media;
    private final UploadService uploads;
    private final String ffmpeg;
    private final String ffprobe;
    private final int timeoutSeconds;
    static final List<String> INPUT_LIMITS=List.of("-protocol_whitelist","file,pipe","-format_whitelist","mov,matroska,webm");

    public MediaTaskHandler(JdbcClient db,ObjectMapper json,StorageService storage,MediaAccessService media,
            UploadService uploads,@Value("${workspace.media.ffmpeg:ffmpeg}") String ffmpeg,
            @Value("${workspace.media.ffprobe:ffprobe}") String ffprobe,
            @Value("${workspace.media.timeout-seconds:7200}") int timeoutSeconds) {
        this.db=db; this.json=json; this.storage=storage; this.media=media; this.uploads=uploads;
        this.ffmpeg=ffmpeg; this.ffprobe=ffprobe; this.timeoutSeconds=Math.max(15,timeoutSeconds);
    }

    @Override
    public Set<String> types() { return Set.of("MEDIA_PROCESS"); }

    @Override
    public JsonNode handle(TaskExecution execution) throws Exception {
        var task=execution.task();
        long uploadId=task.input().path("uploadId").asLong();
        long user=task.userId();
        long video=task.resourceId();
        var upload=uploads.require(user,uploadId,false);
        if (upload.videoId()==null || upload.videoId()!=video) throw ApiException.notFound();
        Path assembled=stage(".media");
        Path playback=stage(".mp4");
        Path cover=stage(".jpg");
        try {
            execution.atomic(() -> db.sql("UPDATE video SET media_status='PROCESSING' WHERE id=:id AND user_id=:user")
                .param("id",video).param("user",user).update());
            var existing=media.findType(user,video,"ORIGINAL");
            Path input;
            String checksum=null;
            if (existing.isPresent()) input=media.path(existing.get());
            else {
                execution.emit("STAGE_CHANGED","ASSEMBLING",null,null,null,null,null);
                checksum=assemble(execution,upload,assembled);
                input=assembled;
            }
            execution.emit("STAGE_CHANGED","PROBING",null,null,null,null,null);
            Metadata info=inspect(execution,input);
            if (existing.isEmpty()) {
                String key="assets/"+user+"/"+video+"/original."+info.extension();
                String hash=checksum;
                execution.atomic(() -> {
                    publish(assembled,key);
                    media.save(user,video,"ORIGINAL",key,info.mimeType(),upload.size(),hash);
                });
                input=storage.resolve(key);
            }
            if (!info.direct() && media.findType(user,video,"PLAYBACK").isEmpty()) {
                execution.emit("STAGE_CHANGED","TRANSCODING",null,null,info.duration(),null,null);
                run(execution,ffmpeg,List.of("-i",input.toString(),"-map","0:v:0","-map","0:a:0?",
                    "-c:v","libx264","-preset","fast","-threads","2","-pix_fmt","yuv420p","-c:a","aac",
                    "-movflags","+faststart","-y",playback.toString()));
            }
            if (media.findType(user,video,"COVER").isEmpty()) {
                execution.emit("STAGE_CHANGED","COVER",null,null,info.duration(),null,null);
                double sample = Math.min(30, info.duration() * 0.12 / 1000);
                for (double position : new double[]{sample, 0}) {
                    run(execution,ffmpeg,List.of("-ss",String.format(Locale.ROOT,"%.3f",position),
                        "-i",input.toString(),"-map","0:v:0","-frames:v","1",
                        "-vf","scale=640:-2:force_original_aspect_ratio=decrease","-q:v","5","-y",cover.toString()));
                    if (Files.isRegularFile(cover) && Files.size(cover) > 0) break;
                    Files.deleteIfExists(cover);
                }
            }
            execution.atomic(() -> {
                if (Files.isRegularFile(playback)) save(user,video,"PLAYBACK",playback,"playback.mp4","video/mp4");
                if (Files.isRegularFile(cover) && media.findType(user,video,"COVER").isEmpty()) {
                    save(user,video,"COVER",cover,"cover.jpg","image/jpeg");
                }
                db.sql("""
                    UPDATE video SET mime_type=:mime,duration_ms=:duration,width=:width,height=:height
                    WHERE user_id=:user AND id=:id
                    """).param("mime",info.mimeType()).param("duration",info.duration()).param("width",info.width())
                    .param("height",info.height()).param("user",user).param("id",video).update();
            });
            return json.createObjectNode().put("videoId",Long.toString(video)).put("durationMs",info.duration());
        } finally {
            Files.deleteIfExists(assembled);
            Files.deleteIfExists(playback);
            Files.deleteIfExists(cover);
        }
    }

    @Override
    public void onSuccess(TaskService.Task task,JsonNode result) {
        updateVideo(task,"READY");
        long uploadId=task.input().path("uploadId").asLong();
        db.sql("UPDATE upload_session SET status='COMPLETED' WHERE id=:id AND user_id=:user")
            .param("id",uploadId).param("user",task.userId()).update();
        uploads.removeParts(uploadId);
    }

    @Override
    public void onFailure(TaskService.Task task,String status) { updateVideo(task,"FAILED"); }

    private void updateVideo(TaskService.Task task,String status) {
        db.sql("UPDATE video SET media_status=:state WHERE id=:id AND user_id=:user")
            .param("state",status).param("id",task.resourceId()).param("user",task.userId()).update();
    }

    private String assemble(TaskExecution execution,UploadService.Upload upload,Path output) throws IOException {
        var checksum=UploadService.sha256();
        long total=0;
        try(var target=Files.newOutputStream(output)) {
            byte[] buffer=new byte[128*1024];
            for(var part:uploads.parts(upload.id())) {
                var partDigest=UploadService.sha256();
                long partBytes=0;
                try(var data=Files.newInputStream(storage.resolve(part.storageKey()))) {
                    int read;
                    while((read=data.read(buffer))!=-1) {
                        target.write(buffer,0,read);
                        checksum.update(buffer,0,read);
                        partDigest.update(buffer,0,read);
                        partBytes+=read;
                    }
                }
                execution.checkCancelled();
                if (partBytes!=part.size() || !HexFormat.of().formatHex(partDigest.digest()).equals(part.checksum())) {
                    throw ApiException.badRequest("MEDIA_CHECKSUM_MISMATCH","视频分片校验失败");
                }
                total+=partBytes;
            }
        }
        if (total!=upload.size()) throw ApiException.badRequest("MEDIA_SIZE_MISMATCH","合并后的文件长度错误");
        return HexFormat.of().formatHex(checksum.digest());
    }

    private Metadata inspect(TaskExecution execution,Path file) throws Exception {
        String output=run(execution,ffprobe,List.of("-show_streams","-show_format","-of","json","-i",file.toString()));
        JsonNode info=json.readTree(output);
        var video=java.util.stream.StreamSupport.stream(info.path("streams").spliterator(),false).filter(stream -> stream.path("codec_type").asText().equals("video")
            && stream.path("disposition").path("attached_pic").asInt()==0).findFirst()
            .orElseThrow(() -> ApiException.badRequest("NO_VIDEO_STREAM","文件没有可用的视频轨道"));
        var audio=java.util.stream.StreamSupport.stream(info.path("streams").spliterator(),false).filter(stream -> stream.path("codec_type").asText().equals("audio")).findFirst();
        var format=info.path("format");
        double seconds=format.path("duration").asDouble(0);
        int width=video.path("width").asInt();
        int height=video.path("height").asInt();
        if (!(seconds>0) || !Double.isFinite(seconds) || width<=0 || height<=0 || (long)width*height>67108864L) {
            throw ApiException.badRequest("INVALID_MEDIA_METADATA","无法读取有效的视频时长或分辨率");
        }
        boolean mp4Container=format.path("format_name").asText().contains("mp4");
        boolean mov=mp4Container && format.path("tags").path("major_brand").asText().strip().equals("qt");
        boolean mp4=mp4Container && !mov;
        boolean direct=mp4 && video.path("codec_name").asText().equals("h264") &&
            Set.of("yuv420p","yuvj420p").contains(video.path("pix_fmt").asText()) &&
            audio.map(stream -> stream.path("codec_name").asText().equals("aac")).orElse(true);
        return new Metadata(Math.round(seconds*1000),width,height,direct,mp4 ? "mp4" : mov ? "mov" : "mkv",
            mp4 ? "video/mp4" : mov ? "video/quicktime" : "video/x-matroska");
    }

    private String run(TaskExecution execution,String tool,List<String> arguments) throws Exception {
        Path log=stage(".log");
        Process process=null;
        try {
            var command=new ArrayList<>(List.of(tool,"-loglevel","error"));
            if(tool.equals(ffmpeg)) command.add("-nostdin");
            command.addAll(INPUT_LIMITS);
            command.addAll(arguments);
            process=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while(!process.waitFor(500,TimeUnit.MILLISECONDS)) {
                execution.checkCancelled();
                if(System.nanoTime()>deadline) throw ApiException.badRequest("MEDIA_TIMEOUT","媒体处理超时，请重试或检查文件");
            }
            if(process.exitValue()!=0) throw ApiException.badRequest("MEDIA_PROCESS_FAILED","媒体格式无法处理或文件已损坏");
            if(Files.size(log)>4*1024*1024) throw ApiException.badRequest("MEDIA_METADATA_LIMIT","媒体元数据超出处理限制");
            return Files.readString(log);
        } finally {
            if(process!=null && process.isAlive()) process.destroyForcibly();
            Files.deleteIfExists(log);
        }
    }

    private Path stage(String extension) throws IOException {
        Path path=storage.resolve("staging/"+UUID.randomUUID()+extension);
        Files.createDirectories(path.getParent());
        return path;
    }

    private void publish(Path path,String key) {
        try { storage.publish(path,key); }
        catch(IOException ex) { throw new IllegalStateException("Unable to publish media asset",ex); }
    }

    private void save(long user,long video,String type,Path source,String filename,String mime) {
        String key="assets/"+user+"/"+video+"/"+filename;
        try {
            long bytes=Files.size(source);
            storage.publish(source,key);
            media.save(user,video,type,key,mime,bytes,null);
        } catch(IOException ex) { throw new IllegalStateException("Unable to save processed media",ex); }
    }

    private record Metadata(long duration,int width,int height,boolean direct,String extension,String mimeType) {}
}
