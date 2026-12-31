package com.insurepulse.feedback;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
@RequestMapping("/internal/v1/ingest/feedback")
class FeedbackIndexController {
    private final FeedbackIndexQueue queue;

    FeedbackIndexController(FeedbackIndexQueue queue) {
        this.queue = queue;
    }

    @PostMapping("/claim")
    ResponseEntity<FeedbackIndexQueue.Job> claim() {
        var job = queue.claim();
        if (job == null) return ResponseEntity.noContent().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(job);
    }

    record Result(@NotBlank String key, @NotBlank String model, @NotNull Boolean purge) {}

    @PostMapping("/{lease}/result")
    ResponseEntity<Void> result(@PathVariable UUID lease, @RequestBody @Valid Result result) {
        if (!queue.finish(lease, result.key(), result.model(), result.purge())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{lease}/retry")
    ResponseEntity<Void> retry(@PathVariable UUID lease) {
        if (!queue.retry(lease)) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return ResponseEntity.noContent().build();
    }
}
