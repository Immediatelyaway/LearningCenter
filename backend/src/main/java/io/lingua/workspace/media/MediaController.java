package io.lingua.workspace.media;

import io.lingua.workspace.common.Auth;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class MediaController {
    private final MediaAccessService media;
    public MediaController(MediaAccessService media) { this.media=media; }

    @GetMapping("/videos/{id}/playback")
    public Map<String,Object> playback(Principal p,@PathVariable long id) {
        return media.playback(Auth.userId(p),id);
    }

    @PutMapping(path="/videos/{id}/cover",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> cover(Principal p,@PathVariable long id,@RequestPart("file") MultipartFile file) throws IOException {
        return media.cover(Auth.userId(p),id,file);
    }

    @GetMapping("/media/{id}/content")
    public ResponseEntity<Resource> content(Principal p,@PathVariable long id,@RequestParam(defaultValue="false") boolean download) {
        var asset=media.require(Auth.userId(p),id);
        var response=ResponseEntity.ok()
            .header(HttpHeaders.ACCEPT_RANGES,"bytes")
            .header("X-Content-Type-Options","nosniff")
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(asset.mimeType()));
        if (download && asset.type().equals("ORIGINAL")) {
            response.header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                .filename(asset.originalFilename(),StandardCharsets.UTF_8).build().toString());
        }
        return response.body(new FileSystemResource(media.path(asset)));
    }
}
