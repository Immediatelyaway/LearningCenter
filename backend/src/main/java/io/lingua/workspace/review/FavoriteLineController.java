package io.lingua.workspace.review;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class FavoriteLineController {
    record SegmentInput(Long revision) {}
    private final FavoriteLineService service;

    FavoriteLineController(FavoriteLineService service) { this.service = service; }

    @GetMapping("/favorite-lines")
    FavoriteLineService.Page list(Principal user, @RequestParam(required = false) String q,
                                  @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return service.list(Auth.userId(user), q, page, size);
    }

    @GetMapping("/favorite-lines/groups")
    FavoriteLineService.GroupPage groups(Principal user, @RequestParam(required = false) String q,
                                        @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return service.grouped(Auth.userId(user), q, page, size);
    }

    @GetMapping("/videos/{videoId}/favorite-segments")
    List<String> videoSegments(Principal user, @PathVariable long videoId) {
        return service.videoSegments(Auth.userId(user), videoId);
    }

    @GetMapping("/favorite-lines/contexts")
    List<String> contexts(Principal user, @RequestParam List<Long> ids) {
        return service.contexts(Auth.userId(user), ids);
    }

    @PutMapping("/favorite-lines/segments/{segmentId}")
    FavoriteLineService.Line addSegment(Principal user, @PathVariable long segmentId, @RequestBody SegmentInput input) {
        return service.addSegment(Auth.userId(user), segmentId, input.revision());
    }

    @PutMapping("/favorite-lines/contexts/{contextId}")
    FavoriteLineService.Line addContext(Principal user, @PathVariable long contextId) {
        return service.addContext(Auth.userId(user), contextId);
    }

    @DeleteMapping("/favorite-lines/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(Principal user, @PathVariable long id) {
        service.remove(Auth.userId(user), id);
    }

    @PutMapping("/favorite-lines/{id}/restore")
    FavoriteLineService.Line restore(Principal user, @PathVariable long id) {
        return service.restore(Auth.userId(user), id);
    }

    @DeleteMapping("/favorite-lines/segments/{segmentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeSegment(Principal user, @PathVariable long segmentId) {
        service.removeSource(Auth.userId(user), "sentence:" + segmentId);
    }

    @DeleteMapping("/favorite-lines/contexts/{contextId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeContext(Principal user, @PathVariable long contextId) {
        service.removeSource(Auth.userId(user), "context:" + contextId);
    }
}
