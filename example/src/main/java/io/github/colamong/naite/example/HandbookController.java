package io.github.colamong.naite.example;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.VersionInfo;
import io.github.colamong.naite.VersionNotFoundException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class HandbookController {

    static final String BUNDLE = "handbook";

    record Edit(long basedOn, Map<String, String> documents, String author, String message) {}

    record Restore(long version, long basedOn, String author) {}

    record Saved(long version) {}

    record Diff(long before, long after, List<String> documents, String unified) {}

    private final Naite naite;

    HandbookController(Naite naite) {
        this.naite = naite;
        if (naite.latest(BUNDLE).isEmpty()) {
            SampleHistory.save(naite, BUNDLE);
        }
    }

    @GetMapping("/handbook")
    Snapshot latest() {
        return naite.latest(BUNDLE).orElseThrow();
    }

    @GetMapping("/versions")
    List<VersionInfo> versions() {
        return naite.versions(BUNDLE, Long.MAX_VALUE, 50);
    }

    @GetMapping("/diff")
    Diff diff(@RequestParam long before, @RequestParam long after) {
        var diff = naite.diff(BUNDLE, before, after);
        return new Diff(before, after, List.copyOf(diff.changes().keySet()), diff.toUnifiedDiff());
    }

    @PutMapping("/handbook")
    Saved save(@RequestBody Edit edit) {
        Commit commit = Commit.by(edit.author()).message(edit.message());
        return new Saved(naite.save(BUNDLE, edit.basedOn(), edit.documents(), commit));
    }

    @PostMapping("/restore")
    Saved restore(@RequestBody Restore restore) {
        Commit commit = Commit.by(restore.author()).message("Restore version " + restore.version());
        return new Saved(naite.restore(BUNDLE, restore.version(), restore.basedOn(), commit));
    }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> conflict(VersionConflictException e) {
        return Map.of("error", "Someone saved a newer version. Reload to see it, then save again.");
    }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, String> notFound(VersionNotFoundException e) {
        return Map.of("error", "This version does not exist any more.");
    }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> invalid(IllegalArgumentException e) {
        return Map.of("error", String.valueOf(e.getMessage()));
    }
}
