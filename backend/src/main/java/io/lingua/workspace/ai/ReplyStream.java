package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.lingua.workspace.task.TaskExecution;

/** Coalesce model deltas before persisting task events. The final answer lives in chat history. */
final class ReplyStream {
    private final TaskExecution task;
    private final StringBuilder buffer = new StringBuilder();
    private int sent;
    private long updated;
    private boolean closed;

    ReplyStream(TaskExecution task) { this.task = task; }

    synchronized void accept(String delta) {
        if (closed) return;
        int left = 9000 - sent - buffer.length();
        if (left <= 0) return;
        int size = Math.min(left, delta.length());
        if (size > 0 && Character.isHighSurrogate(delta.charAt(size - 1))) size--;
        buffer.append(delta, 0, size);
        if (sent == 0 || buffer.length() >= 480 || System.nanoTime() - updated >= 130_000_000) flush();
    }

    synchronized void flush() {
        if (buffer.isEmpty()) return;
        task.note("AGENT_TEXT_DELTA", JsonNodeFactory.instance.objectNode().put("delta", buffer.toString()));
        sent += buffer.length();
        buffer.setLength(0);
        updated = System.nanoTime();
    }

    synchronized void close() { closed = true; }
}
