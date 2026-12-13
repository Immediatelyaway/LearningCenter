package io.lingua.workspace.user;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.security.Principal;
import java.util.Arrays;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/users/me")
public class AccountController {
    record ProfilePatch(@Pattern(regexp = ".*\\S.*") @Size(max = 80) String nickname,
                        @Pattern(regexp = "[\\p{L}\\p{N}_.-]{3,40}") String username) {}
    record PasswordPatch(@NotBlank @Size(max = 256) String currentPassword,
                         @NotBlank @Size(min = 8, max = 256) String newPassword) {}

    private final AccountService accounts;

    AccountController(AccountService accounts) { this.accounts = accounts; }

    @GetMapping
    AccountService.Profile me(Principal principal) { return accounts.profile(Auth.userId(principal)); }

    @PatchMapping
    AccountService.Profile update(Principal principal, @Valid @RequestBody ProfilePatch form) {
        return accounts.update(Auth.userId(principal), form.nickname(), form.username());
    }

    @PutMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void password(Principal principal, @Valid @RequestBody PasswordPatch form) {
        accounts.changePassword(Auth.userId(principal), form.currentPassword(), form.newPassword());
    }

    @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    AccountService.Profile avatar(Principal principal, @RequestParam MultipartFile file) throws IOException {
        if (file.isEmpty() || file.getSize() > 2 * 1024 * 1024) {
            throw ApiException.badRequest("INVALID_AVATAR", "请选择 2 MB 以内的 PNG 或 JPEG 图片");
        }
        byte[] bytes = file.getBytes();
        byte[] png = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
        String type;
        if (bytes.length > 8 && Arrays.equals(png, Arrays.copyOf(bytes, 8))) type = MediaType.IMAGE_PNG_VALUE;
        else if (bytes.length > 3 && bytes[0] == (byte) 255 && bytes[1] == (byte) 216 && bytes[2] == (byte) 255) {
            type = MediaType.IMAGE_JPEG_VALUE;
        } else throw ApiException.badRequest("INVALID_AVATAR", "仅支持 PNG 或 JPEG 图片");
        return accounts.updateAvatar(Auth.userId(principal), type, bytes);
    }

    @GetMapping("/avatar")
    ResponseEntity<byte[]> avatar(Principal principal) {
        var image = accounts.avatar(Auth.userId(principal));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(image.type())).body(image.content());
    }
}
