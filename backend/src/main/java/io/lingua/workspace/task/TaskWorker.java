package io.lingua.workspace.task;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
public final class TaskWorker {
    private static final Logger LOG = LoggerFactory.getLogger(TaskWorker.class);
    private final Map<String, TaskHandler> handlers = new HashMap<>();
    private final Map<Long, TaskService.Task> running = new ConcurrentHashMap<>();
    private final TaskService tasks;
    private final List<Pool> pools;

    public TaskWorker(TaskService tasks, List<TaskHandler> handlers,
                      @Value("${workspace.task.media-concurrency:2}") int mediaThreads,
                      @Value("${workspace.task.ai-concurrency:2}") int aiThreads) {
        this.tasks = tasks;
        for (TaskHandler handler : handlers) {
            for (String type : handler.types()) {
                if (this.handlers.putIfAbsent(type, handler) != null) throw new IllegalStateException("Duplicate task handler: " + type);
            }
        }
        Set<String> ai = this.handlers.keySet().stream().filter(type -> type.startsWith("AI_")).collect(Collectors.toSet());
        Set<String> agent = this.handlers.containsKey("WORKSPACE_AGENT") ? Set.of("WORKSPACE_AGENT") : Set.of();
        Set<String> media = this.handlers.keySet().stream().filter(type -> !ai.contains(type) && !agent.contains(type)).collect(Collectors.toSet());
        pools = List.of(new Pool("media", mediaThreads, media), new Pool("ai", aiThreads, ai), new Pool("agent", 2, agent));
    }

    @Scheduled(fixedDelayString = "${workspace.task.poll-delay-ms:500}")
    public void poll() {
        for (Pool pool : pools) {
            if (pool.types().isEmpty()) continue;
            int slots = pool.executor().getMaximumPoolSize() - pool.executor().getActiveCount() - pool.executor().getQueue().size();
            for (int i = 0; i < slots; i++) {
                var claim = tasks.claim(pool.types());
                if (claim.isEmpty()) break;
                TaskService.Task task = claim.get();
                running.put(task.id(), task);
                pool.executor().execute(() -> execute(task));
            }
        }
    }

    @Scheduled(fixedDelay = 10000)
    public void refreshLeases() {
        Collection<TaskService.Task> active = running.values();
        for (TaskService.Task task : active) tasks.heartbeat(task);
    }

    private void execute(TaskService.Task task) {
        TaskHandler handler = handlers.get(task.type());
        try {
            JsonNode result = null;
            Exception failure = null;
            try {
                TaskExecution execution = new TaskExecution(tasks, task);
                execution.checkCancelled();
                result = handler.handle(execution);
            } catch (Exception ex) {
                failure = ex;
                if (!(ex instanceof TaskExecution.TaskCancelled)) LOG.warn("Task {} ({}) failed", task.id(), task.type(), ex);
            }
            if (!Thread.currentThread().isInterrupted()) {
                try { tasks.finish(task, result, failure, handler); }
                catch (RuntimeException ex) {
                    LOG.warn("Task {} finalization failed", task.id(), ex);
                    tasks.finish(task, null, ex, handler);
                }
            }
        } finally {
            running.remove(task.id(), task);
        }
    }

    @PreDestroy
    public void stop() { pools.forEach(pool -> pool.executor().shutdownNow()); }

    private record Pool(ThreadPoolExecutor executor, Set<String> types) {
        Pool(String name, int threads, Set<String> types) {
            this((ThreadPoolExecutor) Executors.newFixedThreadPool(Math.clamp(threads, 1, 16),
                Thread.ofPlatform().name("workspace-" + name + "-", 0).factory()), types);
        }
    }
}
