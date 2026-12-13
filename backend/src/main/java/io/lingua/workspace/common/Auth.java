package io.lingua.workspace.common;

import java.security.Principal;
import org.springframework.http.HttpStatus;

public final class Auth {
    private Auth() {}

    public static long userId(Principal principal) {
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "请先登录");
        }
        return Long.parseLong(principal.getName());
    }
}
