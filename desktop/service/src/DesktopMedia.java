package io.lingua.embedded;

import java.io.IOException;
import java.nio.file.*;
import java.security.Principal;
import java.util.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** Only the native picker writes grants. The desktop access filter also verifies the startup ticket. */
@RestController
final class DesktopMedia {
    private final String directory;
    DesktopMedia(String directory) { this.directory = directory; }

    @GetMapping("/api/v1/desktop-media/{token}")
    ResponseEntity<FileSystemResource> stream(@PathVariable UUID token, Principal user) {
        if (directory == null || user == null || !user.getName().matches("[0-9]+")) return ResponseEntity.notFound().build();
        try {
            Path grant = Path.of(directory, "play-" + user.getName() + "-" + token);
            var lines = Files.readAllLines(grant);
            if (lines.size() != 2) return ResponseEntity.notFound().build();
            Path file = Path.of(lines.get(1));
            if (!file.isAbsolute() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isReadable(file) || Files.size(file) != Long.parseLong(lines.getFirst())) {
                return ResponseEntity.notFound().build();
            }
            String name = file.getFileName().toString();
            String type = switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
                case "mp4", "m4v" -> "video/mp4";
                case "mov" -> "video/quicktime";
                case "webm" -> "video/webm";
                case "mkv" -> "video/x-matroska";
                case "mp3" -> "audio/mpeg";
                case "m4a" -> "audio/mp4";
                case "aac" -> "audio/aac";
                case "wav" -> "audio/wav";
                case "flac" -> "audio/flac";
                case "ogg", "opus" -> "audio/ogg";
                default -> null;
            };
            if (type != null) {
                // Spring's Resource converter serves byte ranges without buffering the entire file.
                return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .contentType(MediaType.parseMediaType(type)).body(new FileSystemResource(file));
            }
        } catch (IOException | IllegalArgumentException unavailable) {
            // A moved or replaced file must be selected again by its owner.
        }
        return ResponseEntity.notFound().build();
    }
}
