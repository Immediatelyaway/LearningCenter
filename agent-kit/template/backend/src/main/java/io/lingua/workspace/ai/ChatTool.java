package io.lingua.workspace.ai;

import java.time.OffsetDateTime;
import org.springframework.stereotype.Component;

/** Spring beans handle explicit /commands. Validate authorization against userId inside every implementation. */
public interface ChatTool {
    String name();
    String label();
    /** Match the current user request only. Reject ambiguous input. */
    default boolean matches(String request) { return false; }
    default boolean readOnly() { return false; }
    String execute(long userId, String argument);
}

@Component
class ServerClock implements ChatTool {
    public String name() { return "time"; }
    public String label() { return "查询服务器时间"; }
    public boolean matches(String request) {
        return request.matches("^(现在几点了?|查询服务器时间|当前时间)[？?。]?$");
    }
    public boolean readOnly() { return true; }
    public String execute(long userId,String argument) {
        return "服务器时间 " + OffsetDateTime.now().withNano(0);
    }
}
