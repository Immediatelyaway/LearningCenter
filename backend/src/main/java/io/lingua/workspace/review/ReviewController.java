package io.lingua.workspace.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.Auth;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/review")
class ReviewController {
    enum Format { JSON, CSV }
    private final ReviewService service;
    private final ObjectMapper json;

    ReviewController(ReviewService service, ObjectMapper json) { this.service = service; this.json = json; }

    @PostMapping("/items")
    ReviewService.Card add(Principal principal, @RequestBody ReviewSources.AddItem item) {
        return service.add(Auth.userId(principal), item);
    }

    @GetMapping("/due")
    ReviewService.Cards due(Principal principal, @RequestParam(required=false) String category,
                            @RequestParam(required=false) Long videoId, @RequestParam(required=false) Integer page,
                            @RequestParam(required=false) Integer size, @RequestParam(required=false) String timeZone) {
        return service.cards(Auth.userId(principal), new ReviewService.Filter(category, videoId, page, size), true, timeZone);
    }

    @GetMapping("/items")
    ReviewService.Cards items(Principal principal, @RequestParam(required=false) String category,
                              @RequestParam(required=false) Long videoId, @RequestParam(required=false) Integer page,
                              @RequestParam(required=false) Integer size, @RequestParam(required=false) String timeZone) {
        return service.cards(Auth.userId(principal), new ReviewService.Filter(category, videoId, page, size), false, timeZone);
    }

    @PostMapping("/items/{id}/answer")
    ReviewService.Event answer(Principal principal, @PathVariable long id,
                               @RequestHeader(value="Idempotency-Key", required=false) String key,
                               @RequestBody ReviewService.Answer answer) {
        return service.answer(Auth.userId(principal), id, key, answer);
    }

    @PatchMapping("/items/{id}")
    ReviewService.Card status(Principal principal, @PathVariable long id, @RequestBody ReviewService.StatusChange change) {
        return service.status(Auth.userId(principal), id, change);
    }

    @GetMapping("/history")
    ReviewService.History history(Principal principal, @RequestParam(required=false) String category,
                                  @RequestParam(required=false) Long videoId, @RequestParam(required=false) Integer page,
                                  @RequestParam(required=false) Integer size) {
        return service.history(Auth.userId(principal), new ReviewService.Filter(category, videoId, page, size));
    }

    @GetMapping("/sources")
    List<ReviewService.VideoSource> sources(Principal principal) {
        return service.videoSources(Auth.userId(principal));
    }

    @GetMapping("/export")
    ResponseEntity<byte[]> export(Principal principal, @RequestParam(defaultValue="JSON") Format format) throws IOException {
        var data = service.export(Auth.userId(principal));
        boolean csv = format == Format.CSV;
        byte[] bytes = csv ? csv(data).getBytes(StandardCharsets.UTF_8) : json.writeValueAsBytes(data);
        String filename = csv ? "lingua-review.csv" : "lingua-review.json";
        return ResponseEntity.ok().contentType(csv ? MediaType.parseMediaType("text/csv;charset=UTF-8") : MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                .body(bytes);
    }

    private static String csv(ReviewService.Export data) {
        var output = new StringBuilder("\uFEFF");
        output.append(line("type","itemId","kind","prompt","definition","source","startMs","endMs","learningText",
                "nativeText","status","rating","reviewedAt","dueAt","reviews"));
        for (var item : data.cards()) {
            var s = item.snapshot();
            output.append(line("card",item.id(),s.kind(),s.prompt(),s.definition(),s.videoTitle(),s.startMs(),
                    s.endMs(),s.learningText(),s.nativeText(),item.status(),null,item.lastReviewedAt(),
                    item.dueAt(),item.state().reviews()));
        }
        for (var event : data.history()) {
            var s = event.snapshot();
            output.append(line("review",event.itemId(),s.kind(),s.prompt(),s.definition(),s.videoTitle(),s.startMs(),
                    s.endMs(),s.learningText(),s.nativeText(),null,event.rating(),event.reviewedAt(),
                    event.nextDueAt(),event.state().reviews()));
        }
        return output.toString();
    }

    private static String line(Object... fields) {
        return java.util.Arrays.stream(fields).map(ReviewController::cell).collect(Collectors.joining(",")) + "\r\n";
    }

    private static String cell(Object field) {
        String value = Objects.toString(field, "");
        String start = value.stripLeading();
        if (!start.isEmpty() && "=+-@".indexOf(start.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}
