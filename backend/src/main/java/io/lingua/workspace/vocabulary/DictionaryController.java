package io.lingua.workspace.vocabulary;

import java.util.List;
import java.util.Optional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/dictionary")
public class DictionaryController {
    private final DictionaryService dictionary;

    private final Optional<PhraseDictionaryImporter> phrases;

    public DictionaryController(DictionaryService dictionary, Optional<PhraseDictionaryImporter> phrases) {
        this.phrases = phrases;
        this.dictionary = dictionary;
    }

    @GetMapping("/categories")
    List<DictionaryService.Category> categories() {
        return dictionary.categories();
    }

    record Results(List<DictionaryService.Entry> items, long total, PhraseDictionaryImporter.State phraseImport) {}

    @GetMapping("/search")
    Results search(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "en") String language,
                                     @RequestParam(required = false) String category, @RequestParam(defaultValue = "PREFIX") String match,
                                     @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "24") int size) {
        // Capture before querying so a search racing the final batch also gets refreshed.
        var state = phrases.map(PhraseDictionaryImporter::state).orElse(PhraseDictionaryImporter.State.READY);
        // A partially populated phrase list has unstable counts and page boundaries.
        // Avoid an expensive browse across the tables being populated. Exact lookups still work.
        if (state == PhraseDictionaryImporter.State.IMPORTING && q.isBlank()
                && category != null && category.matches("PHRASE_(ALL|GENERAL|DAILY|VERB|TERM)")) {
            return new Results(List.of(), 0, state);
        }
        var result = dictionary.search(q, language, category, match, page, size);
        return new Results(result.items(), result.total(), state);
    }

    @GetMapping("/entries/{id}")
    DictionaryService.Entry entry(@PathVariable long id) {
        return dictionary.entry(id);
    }
}
