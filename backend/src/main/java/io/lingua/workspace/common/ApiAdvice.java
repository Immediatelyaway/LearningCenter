package io.lingua.workspace.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

@RestControllerAdvice
public class ApiAdvice implements ResponseBodyAdvice<Object> {
    private final ObjectMapper json;

    public ApiAdvice(ObjectMapper json) { this.json = json; }

    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter method, MediaType type,
                                  Class<? extends HttpMessageConverter<?>> converter,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (!request.getURI().getPath().startsWith("/api/v1/")
                || !MediaType.APPLICATION_JSON.isCompatibleWith(type)
                || body instanceof byte[] || body instanceof org.springframework.core.io.Resource
                || body instanceof ApiResponse<?> || body instanceof ApiResponse.Error || body == null) {
            return body;
        }
        return body instanceof String ? json.valueToTree(new ApiResponse<>(body)).toString() : new ApiResponse<>(body);
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ApiResponse.Error> applicationError(ApiException error, HttpServletRequest request) {
        var response = ResponseEntity.status(error.status());
        if (error.retryAfterSeconds() > 0) response.header("Retry-After", Long.toString(error.retryAfterSeconds()));
        return response.contentType(MediaType.APPLICATION_JSON).body(ApiResponse.Error.of(request, error.code(), error.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiResponse.Error> invalidFields(MethodArgumentNotValidException error,
                                                     HttpServletRequest request) {
        var fields = new LinkedHashMap<String, String>();
        error.getBindingResult().getFieldErrors().forEach(field -> fields.putIfAbsent(field.getField(), field.getDefaultMessage()));
        return ResponseEntity.badRequest().body(new ApiResponse.Error("INVALID_FIELDS", "请检查输入",
                (String) request.getAttribute("requestId"), fields));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiResponse.Error> invalidBody(HttpServletRequest request) {
        return ResponseEntity.badRequest().body(ApiResponse.Error.of(request, "INVALID_BODY", "请求内容格式错误"));
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    void clientDisconnected() {
        // An SSE or media client disconnected before the response was finished.
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiResponse.Error> unexpected(Exception error, HttpServletRequest request) {
        if (error instanceof ErrorResponse webError) {
            return ResponseEntity.status(webError.getStatusCode())
                    .body(ApiResponse.Error.of(request, "REQUEST_REJECTED", "请求无法处理"));
        }
        LoggerFactory.getLogger(ApiAdvice.class).error("Unhandled API error type={}", error.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.Error.of(request, "INTERNAL_ERROR", "服务暂时无法处理请求"));
    }
}
