package io.lingua.workspace.corpus;

import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/corpus")
class CorpusController {
    private final CorpusSearchService corpus;

    CorpusController(CorpusSearchService corpus) {
        this.corpus = corpus;
    }

    @PostMapping("/search")
    CorpusSearchService.Result search(Principal principal, @RequestBody CorpusSearchService.Search input) {
        return corpus.search(Auth.userId(principal), input);
    }

    @GetMapping("/words/{lemma}/contexts")
    CorpusSearchService.Result contexts(Principal principal, @PathVariable String lemma,
                                        @RequestParam(required = false) String language,
                                        @RequestParam(required = false) String folderId,
                                        @RequestParam(required = false) List<String> tagIds,
                                        @RequestParam(required = false) String videoId,
                                        @RequestParam(required = false) Integer page,
                                        @RequestParam(required = false) Integer size) {
        return corpus.search(Auth.userId(principal),
                new CorpusSearchService.Search(lemma, CorpusSearchService.Mode.LEMMA, language, folderId, tagIds, videoId, page, size));
    }
}
