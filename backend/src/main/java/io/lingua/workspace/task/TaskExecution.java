package io.lingua.workspace.task;

import com.fasterxml.jackson.databind.JsonNode;

public final class TaskExecution {
    private final TaskService service;
    private final TaskService.Task task;

    TaskExecution(TaskService service, TaskService.Task task) {
        this.service = service;
        this.task = task;
    }

    public TaskService.Task task() { return task; }

    public boolean cancelled() {
        return Thread.currentThread().isInterrupted() || !service.isOwned(task);
    }

    public void checkCancelled() {
        if (cancelled()) throw new TaskCancelled();
    }

    public void emit(String eventType, String stage, Integer progress, Long processedDurationMs,
                     Long totalDurationMs, Integer segmentCount, JsonNode payload) {
        service.emit(task, eventType, stage, progress, processedDurationMs, totalDurationMs, segmentCount, payload);
    }

    public void atomic(Runnable write) { service.atomic(task, write); }
    public void note(String type, JsonNode payload) { service.note(task, type, payload); }
    public void checkpoint(JsonNode payload) { service.checkpoint(task, payload); }
    public JsonNode checkpoint() { return service.checkpoint(task); }

    static final class TaskCancelled extends RuntimeException {}
}
