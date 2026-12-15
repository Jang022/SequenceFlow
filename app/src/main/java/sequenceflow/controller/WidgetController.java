package sequenceflow.controller;

import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import sequenceflow.service.LibraryService;

@RestController
public class WidgetController {
    private final LibraryService library;

    public WidgetController(LibraryService library) {
        this.library = library;
    }

    @GetMapping("/widget")
    public ResponseEntity<Resource> widget() {
        return ResponseEntity.ok().header("X-SequenceFlow-UI", "1")
            .cacheControl(CacheControl.noStore()).contentType(MediaType.TEXT_HTML)
            .body(new ClassPathResource("static/widget-ui/index.html"));
    }

    @GetMapping("/library/roots")
    public List<LibraryService.Root> roots() {
        return library.roots();
    }

    @GetMapping("/library/path")
    public LibraryService.LocatedEntry locate(@RequestParam("value") String value) {
        return library.locate(value);
    }

    @GetMapping("/library/search")
    public LibraryService.SearchPage search(
        @RequestParam("query") String query,
        @RequestParam(name = "offset", defaultValue = "0") int offset
    ) {
        return library.search(query, offset);
    }

    @GetMapping("/library/files")
    public LibraryService.Page browse(
        @RequestParam("root") String root,
        @RequestParam(name = "folder", defaultValue = "") String folder,
        @RequestParam(name = "query", defaultValue = "") String query,
        @RequestParam(name = "offset", defaultValue = "0") int offset
    ) {
        return library.browse(root, folder, query, offset);
    }
}
