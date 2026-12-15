package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.task.TaskExecution;
import io.lingua.workspace.task.TaskService;
import io.lingua.workspace.task.TaskWorker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DirtiesContext
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class WorkspaceBatchRecognitionIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired WorkspaceBatchRecognition batches;
    @Autowired LibraryService library;
    @Autowired TaskService tasks;
    @Autowired RecognitionService recognition;
    @Autowired JdbcClient db;
    @Autowired TransactionTemplate tx;
    @Autowired ObjectMapper json;
    @MockitoBean TaskWorker worker;

    @Test
    void scansRecursivelyAndOnlySubmitsTheApprovedVideosStillEligibleUnderThePinnedModel() {
        long user = 921;
        user(user);
        user(922);
        model(user, 921);
        model(user, 923);
        long root = library.rootId(user);
        long folder = folder(user,root,"赛博朋克");
        long nested = folder(user,folder,"续集");
        long first = video(user,folder,"第一课",true);
        long second = video(user,nested,"第二课",true);
        long moved = video(user,nested,"后移到目录外",true);
        long changed = video(user,nested,"后来添加了字幕",true);
        long existingDraft = video(user,folder,"已有草稿",true);
        track(user,existingDraft,"AI","DRAFT",true);
        long queued = video(user,nested,"已有任务",true);
        tasks.enqueue(user,queued,RecognitionService.TYPE,json.createObjectNode(),null);
        video(user,nested,"视频未就绪",false);
        video(user,root,"同名但不在目录内",true);
        video(922,library.rootId(922),"其他账户视频",true);

        var preview = batches.preview(user,folder,"921");
        assertThat(preview.path("total").asLong()).isEqualTo(7);
        assertThat(preview.path("eligible").asLong()).isEqualTo(4);
        assertThat(preview.path("active").asLong()).isEqualTo(1);
        assertThat(preview.path("hasSubtitles").asLong()).isEqualTo(1);
        assertThat(preview.path("mediaNotReady").asLong()).isEqualTo(1);
        assertThatThrownBy(() -> batches.preview(922,folder,null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> batches.preview(user,folder,null)).isInstanceOfSatisfying(ApiException.class,
                failure -> assertThat(failure.code()).isEqualTo("AGENT_MODEL_REQUIRED"));

        move(user,moved,root);
        track(user,changed,"IMPORT","READY",true);
        long added = video(user,nested,"确认前新增",true);
        var execution = mock(TaskExecution.class);
        doAnswer(invocation -> {
            tx.executeWithoutResult(status -> invocation.<Runnable>getArgument(0).run());
            return null;
        }).when(execution).atomic(any(Runnable.class));
        assertThatThrownBy(() -> batches.submit(execution,user,118,preview,"923","en","zh-CN","BALANCED"))
                .isInstanceOfSatisfying(ApiException.class,failure -> assertThat(failure.code()).isEqualTo("BATCH_MODEL_CHANGED"));

        var result = batches.submit(execution,user,118,preview,"921","en","zh-CN","BALANCED").details();
        assertThat(result.path("submittedCount").asInt()).isEqualTo(2);
        assertThat(result.path("skipped").findValuesAsText("videoId")).containsExactlyInAnyOrder(Long.toString(moved),Long.toString(changed));
        assertThat(result.path("tasks").findValuesAsText("videoId")).containsExactlyInAnyOrder(Long.toString(first),Long.toString(second));
        assertThat(result.toString()).doesNotContain("providerRevision","keyVersion","providerId");
        assertThat(tasks.active(user,added,RecognitionService.TYPE)).isEmpty();
        var taskId = tasks.active(user,first,RecognitionService.TYPE).orElseThrow().id();
        assertThat(recognition.config(user,taskId).path("AGENT").path("id").asText()).isEqualTo("921");

        var retried = batches.submit(execution,user,118,preview,"921","en","zh-CN","BALANCED").details();
        assertThat(retried.path("tasks").findValuesAsText("taskId"))
                .containsExactlyElementsOf(result.path("tasks").findValuesAsText("taskId"));
        assertThat(tasks.page(user,null,RecognitionService.TYPE,1,20).get("total")).isEqualTo(3L);
    }

    @Test
    void returnsAllCandidatesInALargeOrdinaryBatchAndRefusesToSilentlyTruncateABiggerOne() {
        long user = 924;
        user(user);
        model(user,924);
        long folder = folder(user,library.rootId(user),"系列课程");
        track(user,video(user,folder,"空的手动轨道",true),"MANUAL","READY",false);
        for (int i = 2; i <= 27; i++) video(user,folder,"片段"+i,true);
        assertThat(batches.preview(user,folder,"924").path("videos").size()).isEqualTo(27);
        for (int i = 28; i <= WorkspaceBatchRecognition.LIMIT + 1; i++) video(user,folder,"片段"+i,true);
        var oversized = batches.preview(user,folder,null);
        assertThat(oversized.path("eligible").asInt()).isEqualTo(WorkspaceBatchRecognition.LIMIT + 1);
        assertThat(oversized.path("tooMany").asBoolean()).isTrue();
        assertThat(oversized.path("videos").size()).isZero();
        assertThat(tasks.page(user,null,null,1,20).get("total")).isEqualTo(0L);
    }

    @Test
    void audioAgentAcceptsTextOnlyWithDedicatedAsrButVideoStillRequiresVision() {
        long owner = 932;
        user(owner);
        model(owner,932);
        model(owner,933);
        db.sql("UPDATE ai_model SET capabilities_json=JSON_ARRAY('TEXT') WHERE id=932").update();
        db.sql("UPDATE ai_model SET capabilities_json=JSON_ARRAY('ASR') WHERE id=933").update();
        long root = library.rootId(owner);
        long audio = video(owner,root,"播客",true);
        long film = video(owner,root,"影片",true);
        db.sql("UPDATE video SET media_kind='AUDIO' WHERE id=?").param(audio).update();
        var options = java.util.Map.of("engine","AGENT","agentModelId","932");
        var request = new RecognitionEngine.Request("en","en",RecognitionEngine.Mode.ASR,
                "933",null,null,1000,3000L,null,options);
        var accepted = recognition.start(owner,audio,"audio-text-only",request);
        var config = recognition.config(owner,Long.parseLong(accepted.taskId()));
        assertThat(config.path("agent").path("audioOnly").asBoolean()).isTrue();
        assertThat(config.path("ASR").path("id").asText()).isEqualTo("933");
        assertThat(config.path("AGENT").path("id").asText()).isEqualTo("932");
        assertThat(config.has("whisperModel")).isFalse();
        var videoRequest = new RecognitionEngine.Request("en","en",RecognitionEngine.Mode.ASR_OCR,
                null,null,null,0,null,null,options);
        assertThatThrownBy(() -> recognition.start(owner,film,"need-vision",videoRequest))
                .isInstanceOfSatisfying(ApiException.class,error -> assertThat(error.code()).isEqualTo("INVALID_BINDING"));
    }

    @Autowired ProviderService providers;
    @Autowired io.lingua.workspace.subtitle.SubtitleService subtitles;

    @Test
    void resumesStaleRevisionAtLastGoodWindowAndChecksActualDestination() {
        long owner = 946;
        user(owner);
        model(owner, owner);
        long film = video(owner, library.rootId(owner), "Adaptive", true);
        db.sql("UPDATE video SET duration_ms=6000000 WHERE id=?").param(film).update();
        var options = java.util.Map.of("engine","AGENT","agentModelId","946");
        var request = new RecognitionEngine.Request("en","en",RecognitionEngine.Mode.ASR_OCR,
                null,null,null,0,null,null,options);
        var started = recognition.start(owner,film,null,request);
        long task = Long.parseLong(started.taskId());
        long track = Long.parseLong(started.trackId());
        var config = recognition.config(owner,task).path("AGENT");
        db.sql("UPDATE ai_provider SET revision=revision+2,timeout_ms=7200,name='renamed' WHERE id=946").update();
        assertThat(providers.subtitleConnection(owner,config,"AGENT").timeoutMs()).isEqualTo(7200);
        db.sql("UPDATE async_task SET status='FAILED',attempt=3,progress=NULL WHERE id=?").param(task).update();
        db.sql("""
                INSERT INTO task_attempt(task_id,attempt_no,status,checkpoint_json) VALUES
                (:id,1,'FAILED',JSON_OBJECT('nextAgentMs',288000,'segmentCount',42)),
                (:id,2,'FAILED',NULL),(:id,3,'FAILED',NULL)
                """).param("id",task).update();
        for (int i=0;i<42;i++) {
            var cue = io.lingua.workspace.subtitle.SubtitleDocument.Segment.recognized("line-"+i,
                    i*1000L,i*1000L+750,"Speech "+i,"",java.util.List.of("ASR","FRAME"),"final",1);
            subtitles.recordRecognitionSegment(owner,track,task,cue);
        }
        assertThatThrownBy(() -> recognition.start(owner,film,null,request)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("RECOGNITION_DRAFT_EXISTS"));
        var resumed = tasks.retry(owner,task);
        assertThat(resumed.progress()).isEqualTo(4);
        assertThat(resumed.processedDurationMs()).isEqualTo(288000L);
        assertThat(resumed.segmentCount()).isEqualTo(42);
        assertThat(subtitles.generatedSegments(owner,track,task,1,80)).hasSize(42);
        db.sql("UPDATE ai_provider SET key_version=key_version+1 WHERE id=946").update();
        assertThatThrownBy(() -> providers.subtitleConnection(owner,config,"AGENT"))
                .isInstanceOf(ApiException.class).hasMessageContaining("密钥版本");
        db.sql("UPDATE ai_provider SET key_version=key_version-1,base_url='https://elsewhere.invalid' WHERE id=946").update();
        assertThatThrownBy(() -> providers.subtitleConnection(owner,config,"AGENT"))
                .isInstanceOf(ApiException.class).hasMessageContaining("地址");
    }

    private void user(long id) {
        db.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES (:id,:name,:email,'test-fixture',:name)
                """).param("id",id).param("name","batch"+id).param("email","batch"+id+"@example.invalid").update();
    }

    private void model(long user, long id) {
        db.sql("""
                INSERT INTO ai_provider(id,user_id,name,provider_type,api_protocol,base_url,timeout_ms,extra_config_json)
                VALUES (:id,:user,:name,'LOCAL','OPENAI_COMPATIBLE','http://127.0.0.1:11434/v1',1000,JSON_OBJECT())
                """).param("id",id).param("user",user).param("name","model"+id).update();
        db.sql("""
                INSERT INTO ai_model(id,provider_id,model_identifier,display_name,capabilities_json)
                VALUES (:id,:id,:name,:name,JSON_ARRAY('TEXT','VISION'))
                """).param("id",id).param("name","vision"+id).update();
    }

    private long folder(long user,long parent,String name) {
        return Long.parseLong(String.valueOf(library.createFolder(user,parent,name).get("id")));
    }

    private long video(long user, long folder, String name, boolean ready) {
        long id = library.insertVideo(user,folder,name+".mp4",15_000);
        if (ready) db.sql("UPDATE video SET duration_ms=3000,media_status='READY' WHERE id=?").param(id).update();
        return id;
    }

    private void track(long user,long video,String source,String status,boolean withSegment) {
        db.sql("""
                INSERT INTO subtitle_track(user_id,video_id,title,native_language,learning_language,source,status,metadata_json)
                VALUES (:user,:video,'字幕','zh-CN','en',:source,:status,JSON_OBJECT())
                """).param("user",user).param("video",video).param("source",source).param("status",status).update();
        if (withSegment) db.sql("""
                INSERT INTO subtitle_segment(track_id,external_segment_key,start_ms,end_ms,learning_text,native_text,status,revision,sources_json,metadata_json)
                SELECT id,'sample',0,1000,'Text','文字','draft',1,JSON_ARRAY(:source),JSON_OBJECT() FROM subtitle_track
                 WHERE user_id=:user AND video_id=:video
                """).param("user",user).param("video",video).param("source",source).update();
    }

    private void move(long user,long video,long folder) {
        db.sql("UPDATE video SET folder_id=? WHERE user_id=? AND id=?").params(folder,user,video).update();
    }
}
