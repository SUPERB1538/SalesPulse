package com.insurepulse.knowledge;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Hidden
@RestController
@RequestMapping("/internal/v1/ingest")
class IngestController {
    private static final Logger log = LoggerFactory.getLogger(IngestController.class);
    private final IngestQueue queue;
    private final QuarantineStorage storage;
    private final VirusScanner scanner;
    private final ObjectMapper json;

    IngestController(IngestQueue queue, QuarantineStorage storage, VirusScanner scanner, ObjectMapper json) {
        this.queue = queue;
        this.storage = storage;
        this.scanner = scanner;
        this.json = json;
    }

    @PostMapping("/claim")
    ResponseEntity<byte[]> claim() {
        var job = queue.reserve();
        if (job == null) return ResponseEntity.noContent().build();
        byte[] bytes;
        boolean clean;
        try {
            bytes = storage.read(job);
            clean = bytes.length == job.size()
                    && job.sha256().equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                    && scanner.clean(bytes);
        } catch (Exception e) {
            log.warn("Ingest dependency unavailable ({})", e.getClass().getSimpleName());
            queue.scanFailed(job.lease(), false);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (!clean) {
            queue.scanFailed(job.lease(), true);
            return ResponseEntity.noContent().build();
        }
        if (!queue.scanned(job.lease())) return ResponseEntity.noContent().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Lease-Id", job.lease().toString())
                .header("X-Document-Id", job.document().toString())
                .header("X-Document-Version", Integer.toString(job.version()))
                .header("X-Source-Type", job.type())
                .header("X-Source-Sha256", job.sha256()).body(bytes);
    }

    record Part(@Min(1) @Max(500) Integer page, @Min(1) int paragraph,
                @NotNull @Pattern(regexp = "paragraph|heading|table") String kind,
                @NotBlank @Size(max = 32000) String text) {}
    record Result(@NotNull String outcome, @NotNull @Size(max = 4000) List<@NotNull @Valid Part> parts) {}

    @PostMapping("/{lease}/result")
    ResponseEntity<Void> result(@PathVariable UUID lease, @Valid @RequestBody Result result) {
        var parts = result.parts();
        boolean parsed = result.outcome().equals("PARSED");
        if (!Set.of("PARSED", "NEEDS_REVIEW", "PARSE_FAILED").contains(result.outcome())
                || parsed == parts.isEmpty()
                || parts.stream().mapToLong(p -> p.text().length()).sum() > 1_000_000
                || parts.stream().anyMatch(p -> p.text().indexOf(0) >= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (!queue.finish(lease, result.outcome(), parsed ? json.writeValueAsString(parts) : null)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return ResponseEntity.noContent().build();
    }
}
