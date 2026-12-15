package sequenceflow.service;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Collator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LibraryService {
    private static final int PAGE_SIZE = 90;
    private static final int SEARCH_LIMIT = 12_000;
    private static final long CATALOG_LIFETIME = TimeUnit.SECONDS.toNanos(20);
    private static final String WINDOWS_APPS = "Windows 앱";
    private static final List<String> FAVORITES =
        List.of("charmap.exe", "notepad.exe", "mspaint.exe", "calc.exe", "explorer.exe", "cmd.exe");

    public record Root(String id, String label, String path) {}
    public record Entry(String name, String path, String relative, String kind) {}
    public record LocatedEntry(String rootId, Entry entry) {}
    public record Page(List<Entry> entries, boolean hasMore, boolean truncated) {}
    public record SearchPage(List<LocatedEntry> entries, boolean hasMore, boolean truncated) {}
    private record Location(String label, Path path) {}
    private record Scan(List<Entry> entries, boolean truncated) {}
    private record Catalog(List<LocatedEntry> entries, boolean truncated, long loadedAt) {}

    private final List<Root> roots = availableRoots();
    private Catalog catalog;

    public List<Root> roots() {
        return roots;
    }

    public LocatedEntry locate(String value) {
        try {
            String input = value.strip();
            if (input.matches("(?i)[a-z]:")) {
                input += File.separator;
            }
            Path candidate = Path.of(input).normalize();
            if (!candidate.isAbsolute()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "드라이브 문자를 포함한 전체 경로를 입력하세요.");
            }
            Root location = roots.stream().filter(root -> candidate.startsWith(Path.of(root.path())))
                .max(Comparator.comparingInt(root -> Path.of(root.path()).getNameCount()))
                .orElseThrow(LibraryService::outsideRoot);
            Path rootPath = Path.of(location.path());
            Path real = candidate.toRealPath();
            if (!real.startsWith(rootPath)) {
                throw outsideRoot();
            }
            var attributes = Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() && !attributes.isRegularFile()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "추가할 수 있는 파일 또는 폴더가 아닙니다.");
            }
            return new LocatedEntry(location.id(), entry(rootPath, real, attributes.isDirectory()));
        } catch (IOException | InvalidPathException | SecurityException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "입력한 경로의 파일 또는 폴더를 읽을 수 없습니다.", exception);
        }
    }

    public SearchPage search(String query, int offset) {
        String needle = normalizeQuery(query);
        if (needle.isEmpty()) {
            return new SearchPage(List.of(), false, false);
        }
        Catalog snapshot = searchCatalog();
        var collator = Collator.getInstance(Locale.KOREAN);
        List<LocatedEntry> matches = snapshot.entries().stream()
            .filter(result -> result.entry().name().toLowerCase(Locale.ROOT).contains(needle))
            .sorted(Comparator.comparingInt((LocatedEntry result) -> nameRank(result.entry().name(), needle))
                .thenComparing(result -> result.entry().name(), collator)
                .thenComparing(result -> result.entry().path()))
            .toList();
        int from = pageStart(offset, matches.size());
        int to = Math.min(matches.size(), from + PAGE_SIZE);
        return new SearchPage(matches.subList(from, to), to < matches.size(), snapshot.truncated());
    }

    private synchronized Catalog searchCatalog() {
        if (catalog != null && System.nanoTime() - catalog.loadedAt() < CATALOG_LIFETIME) {
            return catalog;
        }
        // Reserve each configured location so a containing drive does not scan it again.
        var visited = new HashSet<Path>();
        for (Root root : roots) {
            visited.add(Path.of(root.path()));
        }
        var entries = new LinkedHashMap<Path, LocatedEntry>();
        boolean truncated = false;
        for (Root root : roots) {
            Path path = Path.of(root.path());
            Scan scan = scan(path, path, "", true, visited, false);
            truncated |= scan.truncated();
            for (Entry entry : scan.entries()) {
                entries.putIfAbsent(Path.of(entry.path()), new LocatedEntry(root.id(), entry));
            }
        }
        catalog = new Catalog(List.copyOf(entries.values()), truncated, System.nanoTime());
        return catalog;
    }

    public Page browse(String rootId, String folder, String query, int offset) {
        var root = roots.stream().filter(candidate -> candidate.id().equals(rootId)).findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "위치를 찾을 수 없습니다."));
        Path rootPath = Path.of(root.path());
        Path start = resolveFolder(rootPath, folder);
        String needle = normalizeQuery(query);
        Scan scan = scan(rootPath, start, needle, !needle.isEmpty(), new HashSet<>(), true);
        List<Entry> entries = scan.entries();
        boolean windows = WINDOWS_APPS.equals(root.label());
        var collator = Collator.getInstance(Locale.KOREAN);
        entries.sort(Comparator.comparingInt((Entry entry) -> rank(entry, windows, start.equals(rootPath) && needle.isEmpty()))
            .thenComparing(Entry::name, collator).thenComparing(Entry::relative));
        int from = pageStart(offset, entries.size());
        int to = Math.min(entries.size(), from + PAGE_SIZE);
        return new Page(List.copyOf(entries.subList(from, to)), to < entries.size(), scan.truncated());
    }

    private static Scan scan(
            Path rootPath, Path start, String needle, boolean recursive, Set<Path> visited, boolean strict) {
        var entries = new ArrayList<Entry>();
        var folders = new ArrayDeque<Path>();
        folders.add(start);
        visited.add(start);
        int scanned = 0;
        boolean truncated = false;

        search:
        while (!folders.isEmpty()) {
            Path current = folders.remove();
            try (var children = Files.newDirectoryStream(current)) {
                for (Path child : children) {
                    if (scanned++ == SEARCH_LIMIT) {
                        truncated = true;
                        break search;
                    }
                    String name = child.getFileName().toString();
                    if (recursive && name.startsWith(".")) {
                        continue;
                    }
                    BasicFileAttributes attributes;
                    try {
                        attributes = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (!attributes.isDirectory() && !attributes.isRegularFile()) {
                            continue;
                        }
                        if (attributes.isDirectory()) {
                            Path real = child.toRealPath();
                            if (!real.startsWith(rootPath) || !real.equals(child)) {
                                continue;
                            }
                            if (recursive && visited.add(real)) {
                                folders.add(real);
                            }
                        }
                    } catch (IOException | SecurityException ignored) {
                        continue;
                    }
                    String lowerName = name.toLowerCase(Locale.ROOT);
                    if (lowerName.contains(needle)) {
                        entries.add(entry(rootPath, child, attributes.isDirectory()));
                    }
                }
            } catch (IOException | DirectoryIteratorException | SecurityException exception) {
                if (strict && current.equals(start)) {
                    throw unreadable(exception);
                }
            }
        }

        return new Scan(entries, truncated);
    }

    private static String normalizeQuery(String query) {
        return query.substring(0, Math.min(150, query.length())).strip().toLowerCase(Locale.ROOT);
    }

    private static int pageStart(int offset, int size) {
        return Math.min(size, Math.max(offset, 0));
    }

    private static int nameRank(String name, String needle) {
        String normalized = name.toLowerCase(Locale.ROOT);
        if (normalized.equals(needle)) {
            return 0;
        }
        return normalized.startsWith(needle) ? 1 : 2;
    }

    private static Entry entry(Path root, Path path, boolean directory) {
        String name = path.getFileName() == null ? path.toString() : path.getFileName().toString();
        String kind = directory ? "folder" : name.toLowerCase(Locale.ROOT).endsWith(".exe") ? "program" : "file";
        return new Entry(name, path.toString(), root.relativize(path).toString(), kind);
    }

    private static int rank(Entry entry, boolean windows, boolean atRoot) {
        if (windows && atRoot) {
            int favorite = FAVORITES.indexOf(entry.name().toLowerCase(Locale.ROOT));
            if (favorite >= 0) {
                return favorite;
            }
        }
        return switch (entry.kind()) {
            case "folder" -> 11;
            case "program" -> windows ? 10 : 12;
            default -> 13;
        };
    }

    private static Path resolveFolder(Path root, String folder) {
        try {
            Path relative = Path.of(folder);
            Path candidate = root.resolve(relative).normalize();
            if (relative.getRoot() != null || !candidate.startsWith(root)) {
                throw outsideRoot();
            }
            Path real = candidate.toRealPath();
            if (!real.startsWith(root)) {
                throw outsideRoot();
            }
            return real;
        } catch (IOException | InvalidPathException | SecurityException exception) {
            throw unreadable(exception);
        }
    }

    private static ResponseStatusException outsideRoot() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "선택한 위치 밖의 파일은 열 수 없습니다.");
    }

    private static ResponseStatusException unreadable(Exception exception) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "폴더를 읽을 수 없습니다.", exception);
    }

    private static List<Root> availableRoots() {
        var locations = new ArrayList<Location>();
        String configured = System.getenv("SEQUENCEFLOW_LIBRARY_ROOTS");
        if (configured != null && !configured.isBlank()) {
            for (String value : configured.split(Pattern.quote(File.pathSeparator))) {
                if (!value.isBlank()) {
                    try {
                        Path path = Path.of(value);
                        locations.add(new Location(path.getFileName() == null ? value : path.getFileName().toString(), path));
                    } catch (InvalidPathException ignored) {
                        // Other configured roots can still be browsed.
                    }
                }
            }
        } else {
            Path home = Path.of(System.getProperty("user.home"));
            String oneDrive = System.getenv("OneDrive");
            String windows = System.getenv("SystemRoot");
            if (windows != null) {
                locations.add(new Location(WINDOWS_APPS, Path.of(windows, "System32")));
            }
            Path cloud = oneDrive == null ? home.resolve("OneDrive") : Path.of(oneDrive);
            locations.add(new Location("바탕 화면", cloud.resolve("Desktop")));
            locations.add(new Location("로컬 바탕 화면", home.resolve("Desktop")));
            locations.add(new Location("다운로드", home.resolve("Downloads")));
            locations.add(new Location("문서", home.resolve("Documents")));
            addEnvironmentLocation(locations, "설치된 프로그램", "ProgramFiles");
            addEnvironmentLocation(locations, "설치된 프로그램 (x86)", "ProgramFiles(x86)");
            for (File drive : File.listRoots()) {
                int type = Kernel32.INSTANCE.GetDriveType(drive.getPath());
                if (type == WinBase.DRIVE_FIXED || type == WinBase.DRIVE_REMOVABLE) {
                    String label = drive.toString().replace(File.separator, "");
                    locations.add(new Location(label + " 드라이브", drive.toPath()));
                }
            }
        }

        var result = new ArrayList<Root>();
        var seen = new HashSet<Path>();
        for (int i = 0; i < locations.size(); i++) {
            var location = locations.get(i);
            try {
                Path real = location.path().toRealPath();
                try (var children = Files.newDirectoryStream(real)) {
                    if (seen.add(real)) {
                        result.add(new Root(Integer.toString(i), location.label(), real.toString()));
                    }
                }
            } catch (IOException | SecurityException ignored) {
                // A default location can be absent or unreadable on this computer.
            }
        }
        return List.copyOf(result);
    }

    private static void addEnvironmentLocation(List<Location> locations, String label, String variable) {
        String path = System.getenv(variable);
        if (path != null && !path.isBlank()) {
            locations.add(new Location(label, Path.of(path)));
        }
    }
}
