package io.lingua.workspace.vocabulary;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.Auth;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v1/wordbook")
public class WordbookController {
    enum Format { CSV, JSON }

    private final WordbookService words;
    private final ObjectMapper mapper;

    public WordbookController(WordbookService words, ObjectMapper mapper) {
        this.words = words;
        this.mapper = mapper;
    }

    @GetMapping
    WordbookService.Page list(@ModelAttribute WordbookService.Filters filters, @RequestParam(defaultValue = "1") int page,
                              @RequestParam(defaultValue = "24") int size, @RequestParam(required = false) String sort, Principal principal) {
        return words.list(Auth.userId(principal), filters, page, size, sort);
    }

    @GetMapping("/favorites")
    List<String> favorites(@RequestParam List<String> entryIds, Principal principal) {
        return words.favorites(Auth.userId(principal), entryIds);
    }

    @GetMapping("/lookup")
    Map<String, String> lookup(@RequestParam(required = false) String entryId,
                               @RequestParam(required = false) String lemma,
                               @RequestParam(required = false) String language, Principal principal) {
        return words.favoriteId(Auth.userId(principal), entryId, lemma, language)
                .map(id -> Map.of("id", id)).orElseGet(Map::of);
    }

    @GetMapping("/highlights")
    Map<String, List<String>> highlights(Principal principal) {
        return words.highlights(Auth.userId(principal));
    }

    @GetMapping("/reading-index")
    List<WordbookService.ReadingTerm> readingIndex(Principal principal) {
        return words.readingIndex(Auth.userId(principal));
    }

    @PostMapping
    WordbookService.Word add(@RequestBody WordbookService.Save input, Principal principal) {
        return words.add(Auth.userId(principal), input);
    }

    @GetMapping("/{id}")
    WordbookService.Word detail(@PathVariable long id, Principal principal) {
        return words.detail(Auth.userId(principal), id);
    }

    @PatchMapping("/{id}")
    WordbookService.Word edit(@PathVariable long id, @RequestBody WordbookService.Edit input, Principal principal) {
        return words.edit(Auth.userId(principal), id, input);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id, Principal principal) {
        words.delete(Auth.userId(principal), id);
    }

    @PostMapping("/{id}/contexts")
    WordbookService.Word addContext(@PathVariable long id, @RequestBody WordbookService.ContextInput input, Principal principal) {
        return words.addContext(Auth.userId(principal), id, input);
    }

    @PostMapping("/batch")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void batch(@RequestBody WordbookService.Batch input, Principal principal) {
        words.batch(Auth.userId(principal), input);
    }

    @GetMapping("/export")
    ResponseEntity<StreamingResponseBody> export(@RequestParam(defaultValue = "JSON") Format format,
                                                 @ModelAttribute WordbookService.Filters filters, Principal principal) {
        long user = Auth.userId(principal);
        boolean csv = format == Format.CSV;
        String filename = "wordbook-" + LocalDate.now(java.time.ZoneOffset.UTC) + (csv ? ".csv" : ".json");
        StreamingResponseBody stream = output -> {
            try {
                if (csv) {
                    try (var writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
                        writer.write("\uFEFFlemma,language,masteryStatus,customDefinition,note,createdAt,lastReviewedAt,tagIds,contexts\r\n");
                        words.export(user, filters, word -> {
                            try {
                                writer.write(String.join(",", csv(word.lemma()), csv(word.language()), csv(word.masteryStatus()),
                                        csv(word.customDefinition()), csv(word.note()), csv(word.createdAt().toString()),
                                        csv(word.lastReviewedAt() == null ? null : word.lastReviewedAt().toString()),
                                        csv(String.join(" ", word.tagIds())), csv(mapper.writeValueAsString(word.contexts()))));
                                writer.write("\r\n");
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        });
                    }
                } else {
                    try (JsonGenerator writer = mapper.createGenerator(output)) {
                        writer.writeStartArray();
                        words.export(user, filters, word -> {
                            try {
                                writer.writeObject(word);
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        });
                        writer.writeEndArray();
                    }
                }
            } catch (UncheckedIOException e) {
                throw e.getCause();
            }
        };
        return ResponseEntity.ok().contentType(csv ? MediaType.parseMediaType("text/csv;charset=UTF-8") : MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                .body(stream);
    }

    private static String csv(String input) {
        if (input == null) return "\"\"";
        String value = input.stripLeading();
        if (!value.isEmpty() && "=+-@".indexOf(value.charAt(0)) >= 0) input = "'" + input;
        return "\"" + input.replace("\"", "\"\"") + "\"";
    }
}
