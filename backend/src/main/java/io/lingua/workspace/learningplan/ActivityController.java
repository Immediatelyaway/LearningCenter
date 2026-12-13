package io.lingua.workspace.learningplan;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class ActivityController {
    private final ActivityService activity;

    public ActivityController(ActivityService activity) {
        this.activity = activity;
    }

    @PostMapping("/videos/{id}/learning-activity")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void save(@PathVariable long id, @RequestBody ActivityService.Input input, Principal principal) {
        activity.save(Auth.userId(principal), id, input);
    }

    @GetMapping("/videos/{id}/learning-activity")
    ActivityService.VideoSummary videoSummary(@PathVariable long id, Principal principal) {
        return activity.videoSummary(Auth.userId(principal), id);
    }

    @GetMapping("/learning-activity")
    ActivityService.Summary summary(@RequestParam int year, @RequestParam(defaultValue = "UTC") String timeZone,
                                    Principal principal) {
        return activity.summary(Auth.userId(principal), year, timeZone);
    }
}
