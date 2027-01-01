package com.insurepulse.qa;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.EnumFeature;

@RestController
@SecurityRequirement(name = "bearerAuth")
class QaStreamController {
    @Schema(requiredProperties = {"version", "question"})
    record QaMessage(int version, @Schema(minLength = 1, maxLength = 500) String question) {
        @JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            throw new IllegalArgumentException("Unsupported message field");
        }
    }

    private final QaTools tools;
    private final QaGrants grants;
    private final QaConnections connections;
    private final ObjectMapper json;
    private final String key;
    private final int port;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();
    private final ExecutorService pool = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS, new SynchronousQueue<>());

    QaStreamController(QaTools tools, QaGrants grants, QaConnections connections, ObjectMapper json,
                       @Value("${QA_TOOL_PASSWORD:}") String key, @Value("${AI_PORT:8000}") int port) {
        this.tools = tools;
        this.grants = grants;
        this.connections = connections;
        this.json = json;
        this.key = key.strip();
        this.port = port;
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }

    @PostMapping(value = "/api/v1/qa/threads/{id}/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @ApiResponse(responseCode = "200", description = "UTF-8 SSE 事件流",
            content = @Content(mediaType = "text/event-stream", schema = @Schema(implementation = String.class)))
    @Operation(summary = "按当前绑定提问，返回经复核的引用与回答事件", operationId = "streamQaAnswer",
            description = "POST SSE。qa.scope 后返回 qa.citation、qa.delta 或 qa.refusal，异常时返回 "
                    + "qa.scope_changed 或 system.degraded，正常连接以 qa.done 结束。")
    SseEmitter ask(@AuthenticationPrincipal Jwt user, @PathVariable UUID id, @RequestBody QaMessage input,
                   HttpServletResponse response) {
        String text = Normalizer.normalize(input.question() == null ? "" : input.question(), Normalizer.Form.NFKC).strip();
        if (input.version() < 1 || text.isBlank() || text.indexOf(0) >= 0 || text.codePointCount(0, text.length()) > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length < 32) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        var grant = tools.issue(user, id, input.version());
        QaConnections.Lease lease = null;
        try {
            var ctx = grants.read(grant.token(), id, input.version());
            lease = connections.open(ctx);
            var stream = new Stream(ctx, lease, grant.token());
            response.setHeader("Cache-Control", "no-store, no-transform");
            response.setHeader("X-Accel-Buffering", "no");
            pool.execute(() -> stream.run(text));
            return stream.emitter;
        } catch (RuntimeException e) {
            if (lease != null) connections.release(lease);
            grants.revoke(grant.token());
            if (e instanceof RejectedExecutionException) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            throw e;
        }
    }

    private final class Stream {
        private final QaGrants.Context ctx;
        private final QaConnections.Lease lease;
        private final String token;
        private final SseEmitter emitter = new SseEmitter(25000L);
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile CompletableFuture<HttpResponse<byte[]>> pending;
        private int sequence;

        Stream(QaGrants.Context ctx, QaConnections.Lease lease, String token) {
            this.ctx = ctx;
            this.lease = lease;
            this.token = token;
            emitter.onCompletion(this::close);
            emitter.onTimeout(this::close);
            emitter.onError(error -> close());
        }

        void close() {
            if (!closed.compareAndSet(false, true)) return;
            var request = pending;
            if (request != null) request.cancel(true);
            connections.release(lease);
            grants.revoke(token);
        }

        void send(String event, Object data) throws IOException {
            if (closed.get()) throw new IOException("closed");
            emitter.send(SseEmitter.event().id(lease.id() + ":" + (++sequence)).name(event)
                    .data(data, MediaType.APPLICATION_JSON));
        }

        void run(String text) {
            try {
                send("qa.scope", Map.of("version", ctx.version(), "baseId", ctx.baseId(),
                        "scopeCode", ctx.scopeCode() == null ? "none" : ctx.scopeCode()));
                String status;
                try {
                    status = deliver(text);
                } catch (ResponseStatusException e) {
                    int code = e.getStatusCode().value();
                    if (code == 401 || code == 403 || code == 404 || code == 409) {
                        send("qa.scope_changed", Map.of("reason", "refresh_scope"));
                        status = "scope_changed";
                    } else if (code == 422) {
                        send("qa.refusal", Map.of("reason", "redaction_required"));
                        status = "refused";
                    } else {
                        send("system.degraded", Map.of("reason", "unavailable"));
                        status = "failed";
                    }
                } catch (ExecutionException | TimeoutException | RuntimeException e) {
                    send("system.degraded", Map.of("reason",
                            e instanceof TimeoutException || e.getCause() instanceof java.net.http.HttpTimeoutException
                                    ? "timeout" : "unavailable"));
                    status = "failed";
                }
                send("qa.done", Map.of("status", status));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalStateException disconnected) {
                // The servlet container completes a disconnected request.
            } finally {
                close();
                emitter.complete();
            }
        }

        String deliver(String text) throws IOException, ExecutionException, InterruptedException, TimeoutException {
            var url = URI.create("http://127.0.0.1:" + port + "/internal/v1/qa/threads/" + ctx.threadId()
                    + "/versions/" + ctx.version() + "/answer");
            var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(20))
                    .header("X-QA-Key", key).header("X-QA-Grant", token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of("question", text)))).build();
            pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!pending.isDone()) {
                if (closed.get()) {
                    pending.cancel(true);
                    throw new IOException("closed");
                }
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new TimeoutException();
                try {
                    pending.get(Math.min(left, TimeUnit.SECONDS.toNanos(2)), TimeUnit.NANOSECONDS);
                } catch (TimeoutException wait) {
                    if (!Instant.now().isBefore(ctx.expiresAt())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                    emitter.send(SseEmitter.event().comment("keepalive"));
                }
            }
            var response = pending.get();
            if (response.statusCode() != 200) {
                throw new ResponseStatusException(HttpStatusCode.valueOf(response.statusCode()));
            }
            if (response.body().length > 32768) throw new IllegalArgumentException();
            QaAnswer answer = json.readerFor(QaAnswer.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .with(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS).readValue(response.body());
            if (answer == null || !answer.valid()) throw new IllegalArgumentException();
            var active = grants.read(token, ctx.threadId(), ctx.version());
            var citations = tools.review(active, answer);
            if (!Instant.now().isBefore(active.expiresAt())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if (answer.status() == QaAnswer.Status.refused) {
                send("qa.refusal", Map.of("reason", answer.reason()));
            } else {
                if (answer.status() == QaAnswer.Status.sources) {
                    send("system.degraded", Map.of("reason", answer.reason()));
                }
                for (var citation : citations) {
                    send("qa.citation", citation);
                    String label = citation.kind().equals("document") ? "部门文件" : "跟进观察";
                    send("qa.delta", Map.of("text", label + "「" + citation.quote() + "」[" + citation.number() + "]\n",
                            "citation", citation.number(), "asOf", answer.asOf(), "intent", answer.intent()));
                }
            }
            return answer.status().name();
        }
    }
}
