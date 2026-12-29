package io.lingua.workspace.library;

import io.lingua.workspace.common.Auth;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class LibraryController {
    private final LibraryService library;

    public LibraryController(LibraryService library) { this.library = library; }

    public record FolderInput(String name, Long parentId, String icon, String color) {}
    public record VideoInput(String title, String name, Long folderId, String note) {}
    public record FavoriteInput(@NotNull Boolean favorited) {}
    public record Items(List<LibraryService.Item> items, Long folderId) {}
    public record TagInput(String name, String color) {}
    public record Tags(List<Long> tagIds, List<Long> videoIds, String operation) {}

    @GetMapping("/folders/tree")
    public Map<String,Object> tree(Principal p, @RequestParam(required=false) Long parentId) {
        return library.tree(Auth.userId(p),parentId);
    }
    @GetMapping("/folders/{id}/children")
    public Map<String,Object> children(Principal p,@PathVariable long id, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="50") int size,@RequestParam(required=false) String sort,
            @RequestParam(defaultValue="false") boolean includeDocuments, @RequestParam(required=false) Long revealDocument) {
        long user = Auth.userId(p);
        return library.children(user,library.folderId(user,id),page,size,sort,includeDocuments,revealDocument);
    }
    @PostMapping("/folders")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> createFolder(Principal p,@RequestBody FolderInput input) {
        return library.createFolder(Auth.userId(p),input.parentId(),input.name(),input.icon(),input.color());
    }
    @PatchMapping("/folders/{id}")
    public Map<String,Object> updateFolder(Principal p,@PathVariable long id,@RequestBody FolderInput input) {
        return library.updateFolder(Auth.userId(p),id,input.name(),input.parentId(),input.icon(),input.color());
    }
    @DeleteMapping("/folders/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void trashFolder(Principal p,@PathVariable long id) {
        library.trash(Auth.userId(p),List.of(new LibraryService.Item("folder",id)));
    }
    public record LocalFile(Long folderId,
            @NotBlank @Pattern(regexp="[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}") String key,
            @NotBlank @Size(max=255) String filename, @Positive long sizeBytes, @Positive Long durationMs) {}

    @PostMapping("/library/local-files")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> linkLocalFile(Principal p,@Valid @RequestBody LocalFile input) {
        return library.linkLocalFile(Auth.userId(p),input);
    }

    public record OnlineInput(Long folderId, @NotBlank @Size(max=4096) String link, @Size(max=200) String title,
                              boolean expandShortLink, boolean readTitle) {}

    @PostMapping("/library/online-videos")
    public Map<String,Object> addOnline(Principal p, @Valid @RequestBody OnlineInput input) {
        long user = Auth.userId(p);
        var pasted = OnlineVideo.parse(input.link());
        var link = input.expandShortLink() ? pasted.expand(OnlineLookup::redirect) : pasted;
        String title = input.title();
        if (input.readTitle() && (title==null || title.isBlank())) title=OnlineLookup.title(link);
        return library.linkOnlineVideo(user,input.folderId(),title,link,pasted);
    }

    @PutMapping("/videos/{id}/online-link")
    public Map<String,Object> completeLink(Principal p, @PathVariable long id, @Valid @RequestBody OnlineInput input) {
        long user=Auth.userId(p);
        var link=OnlineVideo.parse(input.link());
        if (input.expandShortLink() && link.shortLink()) {
            var video=library.requireVideo(user,id);
            if (!(video.get("online") instanceof OnlineVideo saved) || !link.url().equals(saved.url()))
                throw io.lingua.workspace.common.ApiException.conflict("LINK_CHANGED","视频链接已更改，请刷新。");
            link=saved.expand(OnlineLookup::redirect);
            if (link.shortLink())
                throw io.lingua.workspace.common.ApiException.badRequest("SHORT_LINK_UNRESOLVED","暂时无法展开短链接，已保留原链接。可重试或补充完整链接。");
        }
        return library.completeLink(user,id,link);
    }

    @PutMapping("/videos/{id}/local-file")
    public Map<String,Object> attachLocal(Principal p, @PathVariable long id, @Valid @RequestBody LocalFile input) {
        return library.attachLocal(Auth.userId(p),id,input);
    }

    @GetMapping("/videos/{id}")
    public Map<String,Object> video(Principal p,@PathVariable long id) {
        return library.requireVideo(Auth.userId(p),id);
    }
    @PatchMapping("/videos/{id}")
    public Map<String,Object> editVideo(Principal p,@PathVariable long id,@RequestBody VideoInput input) {
        return library.updateVideo(Auth.userId(p),id,input.title() == null ? input.name() : input.title(),input.folderId(),input.note());
    }
    @PutMapping("/videos/{id}/favorite")
    public Map<String,Boolean> favoriteVideo(Principal p,@PathVariable long id,@Valid @RequestBody FavoriteInput input) {
        library.setVideoFavorite(Auth.userId(p),id,input.favorited());
        return Map.of("favorited", input.favorited());
    }
    @DeleteMapping("/videos/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void trashVideo(Principal p,@PathVariable long id) {
        library.trash(Auth.userId(p),List.of(new LibraryService.Item("video",id)));
    }
    @PostMapping("/library/search")
    public Map<String,Object> search(Principal p,@RequestBody LibraryService.Search input,
            @RequestParam(defaultValue="false") boolean includeDocuments) {
        return library.search(Auth.userId(p),input,includeDocuments);
    }
    @PostMapping("/library/batch-move")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void move(Principal p,@RequestBody Items input) {
        library.move(Auth.userId(p),input.items(),input.folderId());
    }
    @PostMapping("/library/batch-trash")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void trashBatch(Principal p,@RequestBody Items input) {
        library.trash(Auth.userId(p),input.items());
    }
    @GetMapping("/trash")
    public Map<String,Object> trash(Principal p,@RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="50") int size, @RequestParam(required=false) String sort,
            @RequestParam(defaultValue="false") boolean includeDocuments) {
        return library.trashPage(Auth.userId(p),page,size,sort,includeDocuments);
    }
    @PostMapping("/trash/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(Principal p,@RequestBody Items input) {
        library.restore(Auth.userId(p),input.items());
    }
    @DeleteMapping("/trash/{type}/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteForever(Principal p,@PathVariable String type,@PathVariable long id) {
        library.deleteForever(Auth.userId(p),new LibraryService.Item(type,id));
    }
    @GetMapping("/tags")
    public List<Map<String,Object>> tags(Principal p) { return library.tags(Auth.userId(p)); }
    @PostMapping("/tags")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> createTag(Principal p,@RequestBody TagInput input) {
        return library.saveTag(Auth.userId(p),null,input.name(),input.color());
    }
    @PatchMapping("/tags/{id}")
    public Map<String,Object> updateTag(Principal p,@PathVariable long id,@RequestBody TagInput input) {
        return library.saveTag(Auth.userId(p),id,input.name(),input.color());
    }
    @DeleteMapping("/tags/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTag(Principal p,@PathVariable long id) { library.deleteTag(Auth.userId(p),id); }
    @PutMapping("/videos/{id}/tags")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setTags(Principal p,@PathVariable long id,@RequestBody Tags input) {
        library.setTags(Auth.userId(p),List.of(id),input.tagIds(),"REPLACE");
    }
    @PostMapping("/videos/batch-tags")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void batchTags(Principal p,@RequestBody Tags input) {
        library.setTags(Auth.userId(p),input.videoIds(),input.tagIds(),input.operation());
    }
}
