package io.lingua.workspace.study;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class StudyController {
    private final StudyService study;

    public StudyController(StudyService study) {
        this.study = study;
    }

    @GetMapping("/videos/{id}/study-progress")
    StudyService.Progress getProgress(@PathVariable long id, Principal principal) {
        return study.progress(Auth.userId(principal), id);
    }

    @PutMapping("/videos/{id}/study-progress")
    StudyService.Progress saveProgress(@PathVariable long id, @RequestBody StudyService.ProgressInput input, Principal principal) {
        return study.saveProgress(Auth.userId(principal), id, input);
    }

    @GetMapping("/study/recent")
    StudyService.RecentPage recent(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "30") int size,
                                   @RequestParam(defaultValue = "false") boolean inProgress, Principal principal) {
        return study.recent(Auth.userId(principal), page, size, inProgress);
    }

    @GetMapping("/videos/{id}/notes")
    List<StudyService.Note> notes(@PathVariable long id, Principal principal) {
        return study.notes(Auth.userId(principal), id);
    }

    @PostMapping("/videos/{id}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    StudyService.Note createNote(@PathVariable long id, @RequestBody StudyService.NoteInput input, Principal principal) {
        return study.createNote(Auth.userId(principal), id, input);
    }

    @PatchMapping("/study/notes/{id}")
    StudyService.Note editNote(@PathVariable long id, @RequestBody StudyService.NoteInput input, Principal principal) {
        return study.editNote(Auth.userId(principal), id, input);
    }

    @DeleteMapping("/study/notes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteNote(@PathVariable long id, Principal principal) {
        study.deleteNote(Auth.userId(principal), id);
    }
}
