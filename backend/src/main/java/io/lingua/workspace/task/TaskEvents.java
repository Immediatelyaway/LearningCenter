package io.lingua.workspace.task;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class TaskEvents {
    private final TaskService tasks;
    private final Set<Feed> feeds = ConcurrentHashMap.newKeySet();

    public TaskEvents(TaskService tasks) { this.tasks = tasks; }

    public SseEmitter open(long user, Long id, String lastEventId) {
        return open(user, id, lastEventId, false);
    }

    public SseEmitter open(long user, Long id, String lastEventId, boolean trace) {
        if (id != null) tasks.require(user, id);
        long cursor = id == null ? tasks.eventCursor(user) : 0;
        if (lastEventId != null) {
            try { cursor = Math.max(0, Long.parseLong(lastEventId)); }
            catch (NumberFormatException ignored) { }
        }
        SseEmitter emitter = new SseEmitter(120_000L);
        Feed feed = new Feed(user, id, cursor, emitter, trace);
        emitter.onCompletion(() -> feeds.remove(feed));
        emitter.onTimeout(() -> feeds.remove(feed));
        emitter.onError(ex -> feeds.remove(feed));
        feeds.add(feed);
        return emitter;
    }

    @Scheduled(fixedDelayString = "${workspace.task.event-delay-ms:400}")
    public void flush() {
        for (Feed feed : feeds) {
            try {
                for (ObjectNode event : tasks.events(feed.user, feed.task, feed.cursor, feed.trace)) {
                    String id = event.path("eventId").asText();
                    feed.emitter.send(SseEmitter.event().id(id).data(event));
                    feed.cursor = Long.parseLong(id);
                    feed.lastActivity = System.currentTimeMillis();
                }
                if (System.currentTimeMillis() - feed.lastActivity > 15000) {
                    // A snapshot keeps low-frequency task-center notifications consistent across horizontally scaled workers.
                    if (feed.task == null) feed.emitter.send(SseEmitter.event().data(Map.of("type", "TASK_SNAPSHOT_REQUIRED")));
                    else feed.emitter.send(SseEmitter.event().comment("heartbeat"));
                    feed.lastActivity = System.currentTimeMillis();
                }
            } catch (IOException | IllegalStateException ex) {
                feeds.remove(feed);
                feed.emitter.complete();
            }
        }
    }

    private static final class Feed {
        final long user;
        final Long task;
        final SseEmitter emitter;
        final boolean trace;
        long cursor;
        long lastActivity;

        Feed(long user, Long task, long cursor, SseEmitter emitter, boolean trace) {
            this.user = user;
            this.task = task;
            this.cursor = cursor;
            this.emitter = Objects.requireNonNull(emitter);
            this.trace = trace;
        }
    }
}
