package io.lingua.workspace.practice;

import com.fasterxml.jackson.databind.JsonNode;
import io.lingua.workspace.common.Auth;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/practice/rounds")
public class PracticeRoundController {
    private final PracticeRoundService rounds;
    private final PracticeDrawService draw;

    public PracticeRoundController(PracticeRoundService rounds, PracticeDrawService draw) {
        this.rounds = rounds;
        this.draw = draw;
    }

    public record Summary(String id, String title, String judgeMode, int requested, int questionCount,
                   boolean submitted, Instant createdAt, Instant updatedAt, boolean favorite) {}
    public record Page(List<Summary> items, long total) {}
    public record Round(Summary summary, JsonNode settings, JsonNode questions, JsonNode state, int revision, List<Integer> favoriteQuestions) {}
    public record Create(@NotBlank @Size(max = 100) String title, @NotNull @Pattern(regexp = "IMMEDIATE|AFTER_SUBMIT") String judgeMode,
                  @Min(1) @Max(5000) int requested, @NotNull JsonNode settings, @NotNull JsonNode questions) {}
    public record Save(@Min(1) int revision, @NotNull JsonNode state) {}

    public record Bookmark(@NotNull Boolean favorite) {}

    @PutMapping("/{id}/bookmarks/{number}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void bookmark(Principal principal, @PathVariable long id, @PathVariable int number, @Valid @RequestBody Bookmark input) {
        rounds.bookmark(Auth.userId(principal), id, number, input.favorite());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        rounds.delete(Auth.userId(principal), id);
    }

    @GetMapping
    Page list(Principal principal, @RequestParam(defaultValue = "1") int page, @RequestParam(required = false) String sort,
              @RequestParam(defaultValue = "false") boolean favoritesOnly) {
        return rounds.list(Auth.userId(principal), page, sort, favoritesOnly);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Round create(Principal principal, @Valid @RequestBody Create input) {
        return rounds.create(Auth.userId(principal), input);
    }

    @PostMapping("/available")
    PracticeDrawService.Availability available(Principal principal, @RequestBody PracticeDrawService.Settings settings) {
        return draw.available(Auth.userId(principal), settings);
    }

    @PutMapping("/{id}/progress")
    PracticeRoundService.Progress progress(Principal principal, @PathVariable long id, @Valid @RequestBody Save input) {
        return rounds.progress(Auth.userId(principal), id, input);
    }

    @PostMapping("/draw")
    @ResponseStatus(HttpStatus.CREATED)
    Round draw(Principal principal, @Valid @RequestBody PracticeDrawService.Draw input) {
        return draw.draw(Auth.userId(principal), input);
    }

    @GetMapping("/{id}")
    Round get(Principal principal, @PathVariable long id) {
        return rounds.get(Auth.userId(principal), id);
    }

    @PutMapping("/{id}")
    Round save(Principal principal, @PathVariable long id, @Valid @RequestBody Save input) {
        return rounds.save(Auth.userId(principal), id, input);
    }
}
