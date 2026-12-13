package io.lingua.workspace.subtitle;

import io.lingua.workspace.common.Auth;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class SubtitleController {
    record Rename(String title, Long revision) {}
    record PickTrack(String trackId) {}
    record Preview(SubtitleDocument.Track track, List<SubtitleDocument.Segment> items, int total,
                   List<SubtitleFormats.ImportError> errors) {}

    private final SubtitleService subtitles;
    private final SubtitleSearchService search;

    public SubtitleController(SubtitleService subtitles, SubtitleSearchService search) {
        this.subtitles = subtitles;
        this.search = search;
    }

    @GetMapping("/videos/{video}/subtitle-tracks")
    List<SubtitleService.TrackView> tracks(@PathVariable long video, Principal principal) {
        return subtitles.list(Auth.userId(principal), video);
    }

    @PostMapping("/videos/{video}/subtitle-tracks")
    @ResponseStatus(HttpStatus.CREATED)
    SubtitleService.TrackView create(@PathVariable long video, @RequestBody SubtitleDocument.Track input, Principal principal) {
        return subtitles.createManual(Auth.userId(principal), video, input);
    }

    @PatchMapping("/subtitle-tracks/{id}")
    SubtitleService.TrackView rename(@PathVariable long id, @RequestBody Rename input, Principal principal) {
        return subtitles.rename(Auth.userId(principal), id, input.title(), input.revision());
    }

    @DeleteMapping("/subtitle-tracks/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteTrack(@PathVariable long id, Principal principal) {
        subtitles.delete(Auth.userId(principal), id);
    }

    @GetMapping("/subtitle-tracks/{id}/segments")
    SubtitleService.SegmentPage segments(@PathVariable long id, @RequestParam(required = false) Long fromMs,
                                         @RequestParam(required = false) Long toMs, @RequestParam(required = false) Integer page,
                                         @RequestParam(required = false) Integer size, Principal principal) {
        return subtitles.segments(Auth.userId(principal), id, fromMs, toMs, page, size);
    }

    @PostMapping("/subtitle-tracks/{id}/segments")
    @ResponseStatus(HttpStatus.CREATED)
    SubtitleDocument.Segment addSegment(@PathVariable long id, @RequestBody SubtitleDocument.Segment input, Principal principal) {
        return subtitles.createSegment(Auth.userId(principal), id, input);
    }

    @PatchMapping("/subtitle-segments/{id}")
    SubtitleDocument.Segment editSegment(@PathVariable long id, @RequestBody SubtitleDocument.Segment input, Principal principal) {
        return subtitles.editSegment(Auth.userId(principal), id, input);
    }

    @DeleteMapping("/subtitle-segments/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteSegment(@PathVariable long id, @RequestParam(required = false) Long revision, Principal principal) {
        subtitles.deleteSegment(Auth.userId(principal), id, revision);
    }

    @PostMapping("/subtitle-tracks/{id}/batch-edit")
    SubtitleService.TrackView editBatch(@PathVariable long id, @RequestBody SubtitleService.BatchEdit input, Principal principal) {
        return subtitles.batchEdit(Auth.userId(principal), id, input);
    }

    @PostMapping(value = "/videos/{video}/subtitles/import-preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    Preview preview(@PathVariable long video, @RequestParam MultipartFile file,
                    @RequestParam(required = false) String charset, @RequestParam(required = false) String title,
                    @RequestParam(required = false) String nativeLanguage, @RequestParam(required = false) String learningLanguage,
                    @RequestParam(defaultValue = "LEARNING") SubtitleFormats.ImportMode mode,
                    @RequestParam(required = false) String delimiter, Principal principal) throws IOException {
        var parsed = parse(Auth.userId(principal), video, file, charset, title, nativeLanguage, learningLanguage, mode, delimiter);
        return new Preview(parsed.track(), parsed.segments().stream().limit(50).toList(), parsed.total(), parsed.errors());
    }

    @PostMapping(value = "/videos/{video}/subtitles/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    SubtitleService.TrackView importFile(@PathVariable long video, @RequestParam MultipartFile file,
                                         @RequestParam(required = false) String charset, @RequestParam(required = false) String title,
                                         @RequestParam(required = false) String nativeLanguage,
                                         @RequestParam(required = false) String learningLanguage,
                                         @RequestParam(defaultValue = "LEARNING") SubtitleFormats.ImportMode mode,
                                         @RequestParam(required = false) String delimiter, Principal principal) throws IOException {
        long user = Auth.userId(principal);
        return subtitles.importDocument(user, video, parse(user, video, file, charset, title, nativeLanguage, learningLanguage,
                mode, delimiter));
    }

    @GetMapping("/subtitle-tracks/{id}/export")
    ResponseEntity<byte[]> export(@PathVariable long id, @RequestParam(defaultValue = "JSON") SubtitleFormats.Format format,
                                  @RequestParam(defaultValue = "BILINGUAL") SubtitleFormats.ExportMode mode,
                                  @RequestParam(defaultValue = "false") boolean nativeFirst, Principal principal) {
        long user = Auth.userId(principal);
        var track = subtitles.track(user, id);
        String language = switch (mode) {
            case LEARNING -> track.learningLanguage();
            case NATIVE -> track.nativeLanguage();
            case BILINGUAL -> track.learningLanguage() + "-" + track.nativeLanguage();
        };
        String title = subtitles.videoTitle(user, id).replaceAll("[\\p{Cntrl}/\\\\]", "_");
        var disposition = ContentDisposition.attachment()
                .filename(title + "-" + language + "." + format.extension, StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(format.contentType))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(subtitles.export(user, id, format, mode, nativeFirst));
    }

    @PutMapping("/videos/{video}/corpus-track")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setIndexTrack(@PathVariable long video, @RequestBody PickTrack input, Principal principal) {
        subtitles.setCorpusTrack(Auth.userId(principal), video, SubtitleService.id(input.trackId()));
    }

    @PostMapping("/library/subtitle-search")
    SubtitleSearchService.Result search(@RequestBody SubtitleSearchService.Request input, Principal principal) {
        return search.search(Auth.userId(principal), input);
    }

    private SubtitleFormats.Parsed parse(long user, long video, MultipartFile file, String charset, String title,
                                         String nativeLanguage, String learningLanguage, SubtitleFormats.ImportMode mode,
                                         String delimiter) throws IOException {
        if (file.getSize() > SubtitleFormats.MAX_FILE_BYTES) throw SubtitleDocument.invalid("字幕文件不能超过 12 MiB");
        return subtitles.parse(user, video, file.getOriginalFilename(), file.getBytes(), charset, title,
                nativeLanguage, learningLanguage, mode, delimiter);
    }
}
