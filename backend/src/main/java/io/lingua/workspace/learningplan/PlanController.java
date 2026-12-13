package io.lingua.workspace.learningplan;

import io.lingua.workspace.common.Auth;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/learning-plans")
public class PlanController {
    private final PlanService plans;

    public PlanController(PlanService plans) {
        this.plans = plans;
    }

    public record Create(@NotBlank @Size(max = 160) String title, @Size(max = 4000) String notes,
                  LocalDate startDate, @NotNull LocalDate dueDate, String parentId, @Size(max = 300) List<String> videoIds, @Size(max=2000) List<PlanService.Edge> dependencies) {
        public Create(String title,String notes,LocalDate startDate,LocalDate dueDate,String parentId,List<String> videoIds){
            this(title,notes,startDate,dueDate,parentId,videoIds,null);
        }
    }
    record Update(@Size(max = 160) String title, @Size(max = 4000) String notes, LocalDate startDate, LocalDate dueDate,
                  @Size(max = 300) List<String> videoIds, PlanService.Status status, @Size(max=2000) List<PlanService.Edge> dependencies) {
        Update(String title,String notes,LocalDate startDate,LocalDate dueDate,List<String> videoIds,PlanService.Status status){
            this(title,notes,startDate,dueDate,videoIds,status,null);
        }
    }

    @GetMapping
    List<PlanService.Plan> calendar(Principal principal,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return plans.calendar(Auth.userId(principal), from, to);
    }

    @GetMapping("/{id}")
    PlanService.Detail detail(Principal principal, @PathVariable long id) {
        return plans.detail(Auth.userId(principal), id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    PlanService.Plan create(Principal principal, @Valid @RequestBody Create input) {
        return plans.create(Auth.userId(principal), input);
    }

    record Completion(@NotNull Boolean completed) {}

    @PutMapping("/{id}/videos/{videoId}/completion")
    PlanService.Detail completion(Principal principal, @PathVariable long id, @PathVariable long videoId,
                                  @Valid @RequestBody Completion input) {
        return plans.setVideoCompletion(Auth.userId(principal), id, videoId, input.completed());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        plans.delete(Auth.userId(principal), id);
    }

    @PatchMapping("/{id}")
    PlanService.Plan update(Principal principal, @PathVariable long id, @Valid @RequestBody Update input) {
        return plans.update(Auth.userId(principal), id, input);
    }
}
