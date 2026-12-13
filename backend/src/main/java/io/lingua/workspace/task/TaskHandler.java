package io.lingua.workspace.task;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;

public interface TaskHandler {
    Set<String> types();
    JsonNode handle(TaskExecution execution) throws Exception;
    default void onSuccess(TaskService.Task task, JsonNode result) {}
    default void onFailure(TaskService.Task task, String status) {}
}
