package io.lingua.workspace.vocabulary;

import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/dictionary")
public class DictionaryController {
    private final DictionaryService dictionary;

    public DictionaryController(DictionaryService dictionary) {
        this.dictionary = dictionary;
    }

    @GetMapping("/categories")
    List<DictionaryService.Category> categories() {
        return dictionary.categories();
    }

    @GetMapping("/search")
    DictionaryService.Entries search(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "en") String language,
                                     @RequestParam(required = false) String category, @RequestParam(defaultValue = "PREFIX") String match,
                                     @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "24") int size) {
        return dictionary.search(q, language, category, match, page, size);
    }

    @GetMapping("/entries/{id}")
    DictionaryService.Entry entry(@PathVariable long id) {
        return dictionary.entry(id);
    }
}
