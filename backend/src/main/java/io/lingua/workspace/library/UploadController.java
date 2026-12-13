package io.lingua.workspace.library;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.lingua.workspace.common.Auth;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.security.Principal;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/uploads")
public class UploadController {
    private final UploadService uploads;
    public UploadController(UploadService uploads) { this.uploads=uploads; }

    public record Start(Long folderId,@JsonAlias("fileName") String filename,@JsonAlias({"size","expectedSize"}) Long sizeBytes,String fingerprint) {}

    @GetMapping("/limits")
    public Map<String,Object> limits() { return uploads.limits(); }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> create(Principal p,@RequestBody Start input) {
        return uploads.start(Auth.userId(p),input.folderId(),input.filename(),input.sizeBytes(),input.fingerprint());
    }
    @GetMapping("/{id}")
    public Map<String,Object> get(Principal p,@PathVariable long id) {
        return uploads.view(Auth.userId(p),id);
    }
    @PutMapping("/{id}/parts/{partNumber}")
    public Map<String,Object> part(Principal p,@PathVariable long id,@PathVariable int partNumber,
            @RequestHeader(name="X-Chunk-SHA256",required=false) String checksum,HttpServletRequest request) throws IOException {
        return uploads.part(Auth.userId(p),id,partNumber,checksum,request.getContentLengthLong(),request.getInputStream());
    }
    @PostMapping("/{id}/complete")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String,Object> complete(Principal p,@PathVariable long id) {
        return uploads.complete(Auth.userId(p),id);
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(Principal p,@PathVariable long id) { uploads.cancel(Auth.userId(p),id); }
}
