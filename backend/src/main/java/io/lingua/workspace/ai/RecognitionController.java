package io.lingua.workspace.ai;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class RecognitionController {
    private final RecognitionService recognition;

    RecognitionController(RecognitionService recognition) { this.recognition = recognition; }

    @GetMapping("/ai/recognition-capabilities")
    Map<String, Object> capabilities(Principal principal) { return recognition.capabilities(Auth.userId(principal)); }

    @PostMapping(value="/videos/{videoId}/recognitions", consumes=MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    RecognitionService.Accepted start(Principal principal, @PathVariable long videoId,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                      @RequestBody RecognitionEngine.Request request) {
        return recognition.start(Auth.userId(principal), videoId, key, request);
    }
    @PostMapping(value="/videos/{videoId}/recognitions", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    RecognitionService.Accepted startWithAudio(Principal principal, @PathVariable long videoId,
            @RequestHeader(value="Idempotency-Key", required=false) String key,
            @RequestPart("request") RecognitionEngine.Request request, @RequestPart("audio") MultipartFile audio) {
        return recognition.startWithAudio(Auth.userId(principal), videoId, key, request, audio);
    }
}
