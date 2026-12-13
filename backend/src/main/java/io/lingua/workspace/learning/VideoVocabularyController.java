package io.lingua.workspace.learning;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/videos")
class VideoVocabularyController {
    private final VideoVocabularyService vocabulary;

    VideoVocabularyController(VideoVocabularyService vocabulary) {
        this.vocabulary = vocabulary;
    }

    @GetMapping("/{videoId}/learning-analysis")
    VideoVocabularyService.Analysis analyze(Principal principal, @PathVariable long videoId) {
        return vocabulary.analyze(Auth.userId(principal), videoId);
    }

    @GetMapping("/{videoId}/vocabulary-distribution")
    VideoVocabularyService.Distribution distribution(Principal principal, @PathVariable long videoId) {
        return vocabulary.distribution(Auth.userId(principal), videoId);
    }

    @GetMapping("/{videoId}/practice-words")
    VideoVocabularyService.PracticeWords practiceWords(Principal principal, @PathVariable long videoId) {
        return vocabulary.practiceWords(Auth.userId(principal), videoId);
    }
}
