package com.insurepulse.knowledge;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@Hidden
@RestController
@RequestMapping("/internal/v1/ingest/vectors")
class VectorController {
    private final VectorQueue queue;

    VectorController(VectorQueue queue) {
        this.queue = queue;
    }

    @PostMapping("/claim")
    ResponseEntity<VectorQueue.Job> claim() {
        var job = queue.claim();
        if (job == null) return ResponseEntity.noContent().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(job);
    }

    record Result(String model, @NotEmpty @Size(max = 10000) List<VectorQueue.Span> spans) {}

    @PostMapping("/{lease}/result")
    ResponseEntity<Void> result(@PathVariable UUID lease, @RequestBody @Valid Result result) {
        if (!queue.finish(lease, result.model(), result.spans())) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{lease}/retry")
    ResponseEntity<Void> retry(@PathVariable UUID lease) {
        if (!queue.finish(lease, null, null)) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return ResponseEntity.noContent().build();
    }
}
