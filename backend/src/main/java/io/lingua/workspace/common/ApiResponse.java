package io.lingua.workspace.common;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.slf4j.MDC;

public record ApiResponse<T>(T data) {
    public record Error(String code, String message, String requestId, Map<String, String> fieldErrors) {
        public Error(String code, String message) {
            this(code, message, MDC.get("requestId"), Map.of());
        }

        public static Error of(HttpServletRequest request, String code, String message) {
            return new Error(code, message, (String) request.getAttribute("requestId"), Map.of());
        }
    }

    public record Page<T>(List<T> items, long total) {}
}
