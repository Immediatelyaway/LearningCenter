package io.lingua.workspace.task;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/tasks")
public class TaskController {
    private final TaskService tasks;
    private final TaskEvents events;

    public TaskController(TaskService tasks, TaskEvents events) {
        this.tasks = tasks;
        this.events = events;
    }

    @GetMapping
    public Map<String, Object> list(Principal p, @RequestParam(required=false) String status,
            @RequestParam(required=false) String type, @RequestParam(required=false) String sort,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="30") int size) {
        return tasks.page(Auth.userId(p), status, type, page, size, sort);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(Principal p, @PathVariable long id) {
        return tasks.view(tasks.require(Auth.userId(p), id));
    }

    @GetMapping("/{id}/attempts")
    public List<Map<String,Object>> attempts(Principal p, @PathVariable long id) {
        return tasks.attempts(Auth.userId(p), id);
    }

    @GetMapping(path="/{id}/events", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter taskEvents(Principal p, @PathVariable long id,
            @RequestHeader(name="Last-Event-ID", required=false) String last,
            @RequestParam(required=false) String view) {
        return events.open(Auth.userId(p), id, last, "trace".equals(view));
    }

    @GetMapping(path="/events", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter userEvents(Principal p, @RequestHeader(name="Last-Event-ID", required=false) String last) {
        return events.open(Auth.userId(p), null, last);
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancel(Principal p, @PathVariable long id) {
        return tasks.view(tasks.cancel(Auth.userId(p), id));
    }

    @PostMapping("/{id}/retry")
    public Map<String, Object> retry(Principal p, @PathVariable long id) {
        return tasks.view(tasks.retry(Auth.userId(p), id));
    }
}
