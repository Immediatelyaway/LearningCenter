package io.lingua.workspace.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.library.UploadService;
import io.lingua.workspace.media.MediaAccessService;
import io.lingua.workspace.media.MediaTaskHandler;
import io.lingua.workspace.storage.LocalStorageService;
import io.lingua.workspace.storage.StorageCleanup;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class AudioMediaIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");

    @TempDir Path temp;

    @Test
    void processesAnMp3AndServesItsWaveformAndAudioOnlyPlaybackToItsOwner() throws Exception {
        assumeTrue(available("ffmpeg") && available("ffprobe"));
        var source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(source).load().migrate();
        var db = JdbcClient.create(source);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        var storage = new LocalStorageService(temp.resolve("assets").toString());
        var cleanup = new StorageCleanup(db, storage);
        var library = new LibraryService(db, cleanup);
        var json = new ObjectMapper();
        var tasks = new TaskService(db, json, transactions);
        var uploads = new UploadService(db, library, storage, cleanup, tasks, json, transactions,
                1_048_576, 1_048_576, 65_536, 48, 2, 3);
        var media = new MediaAccessService(db, library, storage, cleanup, transactions, json);
        var handler = new MediaTaskHandler(db, json, storage, media, uploads, "ffmpeg", "ffprobe", 20);
        db.sql("""
            INSERT INTO sys_user(id,username,email,password_hash,nickname)
            VALUES (601,'audio-test','audio-test@example.test','fixture','Audio'),
                   (602,'other-test','other-test@example.test','fixture','Other')
            """).update();

        byte[] mp3 = mp3Fixture();
        var started = transactions.execute(status -> uploads.start(601, null, "Voice lesson.MP3", (long)mp3.length, "voice-fixture"));
        long uploadId = Long.parseLong((String)started.get("id"));
        String checksum = HexFormat.of().formatHex(UploadService.sha256().digest(mp3));
        uploads.part(601, uploadId, 0, checksum, mp3.length, new ByteArrayInputStream(mp3));
        var accepted = transactions.execute(status -> uploads.complete(601, uploadId));
        long id = Long.parseLong((String)accepted.get("videoId"));
        assertThat(library.requireVideo(601,id)).containsEntry("mediaKind","AUDIO");

        var claimed = tasks.claim(Set.of("MEDIA_PROCESS")).orElseThrow();
        assertThat(claimed.resourceId()).isEqualTo(id);
        var result = handler.handle(new TaskExecution(tasks,claimed));
        tasks.finish(claimed,result,null,handler);

        assertThat(library.requireVideo(601,id)).containsEntry("mediaKind","AUDIO").containsEntry("mediaStatus","READY")
                .containsEntry("mimeType","audio/mpeg").containsEntry("audioSampleRate",16000)
                .containsEntry("audioChannels",1).containsEntry("width",null).containsEntry("height",null);
        var playback = media.playback(601,id);
        assertThat(playback).containsEntry("mediaKind","AUDIO").containsEntry("coverUrl",null)
                .containsEntry("audioSampleRate",16000).containsEntry("audioChannels",1);
        var asset = media.findType(601,id,"PLAYBACK").orElseThrow();
        assertThat(asset.mimeType()).isEqualTo("audio/mp4");
        assertThat(playback.get("url")).isEqualTo(asset.url());
        assertThat(playback.get("downloadUrl")).isEqualTo(media.findType(601,id,"ORIGINAL").orElseThrow().url()+"?download=true");
        assertThat(media.path(asset)).isRegularFile();
        var peaks = (JsonNode)playback.get("waveform");
        assertThat(peaks.size()).isBetween(25,60);
        assertThat(peaks).allSatisfy(peak -> assertThat(peak.asDouble()).isBetween(0.0,1.0))
                .anySatisfy(peak -> assertThat(peak.asDouble()).isGreaterThan(0.4))
                .anySatisfy(peak -> assertThat(peak.asDouble()).isLessThan(0.02));
        assertThatThrownBy(() -> media.playback(602,id)).isInstanceOf(ApiException.class);
    }

    private boolean available(String binary) throws InterruptedException {
        try {
            var process = new ProcessBuilder(binary,"-version").redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            return process.waitFor(3,TimeUnit.SECONDS) && process.exitValue()==0;
        } catch(IOException missing) { return false; }
    }

    private byte[] mp3Fixture() throws Exception {
        int rate=16000;
        var bytes=ByteBuffer.allocate(44+rate*2).order(ByteOrder.LITTLE_ENDIAN);
        bytes.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(bytes.capacity()-8);
        bytes.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short)1).putShort((short)1);
        bytes.putInt(rate).putInt(rate*2).putShort((short)2).putShort((short)16);
        bytes.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(rate*2);
        for (int i=0; i<rate; i++) {
            double volume=i<4000 || i>=12000 ? 0 : i<8000 ? 0.1 : 0.6;
            bytes.putShort((short)(volume*32767*Math.sin(2*Math.PI*440*i/rate)));
        }
        Path wave=Files.write(temp.resolve("example.wav"),bytes.array());
        Path output=temp.resolve("example.mp3");
        var process=new ProcessBuilder("ffmpeg","-loglevel","error","-i",wave.toString(),"-b:a","64k",output.toString())
                .redirectErrorStream(true).start();
        assertThat(process.waitFor(10,TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isZero();
        return Files.readAllBytes(output);
    }
}
