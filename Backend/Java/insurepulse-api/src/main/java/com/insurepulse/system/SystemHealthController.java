package com.insurepulse.system;

import java.util.concurrent.TimeUnit;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SystemHealthController {
    public enum State { UP, DOWN, UNREACHABLE }

    public record Probe(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) State status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long latencyMs) {}

    public record SystemHealth(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Probe api,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Probe ai) {}

    private final HealthEndpoint health;
    private final AiReadiness ai;

    public SystemHealthController(HealthEndpoint health, AiReadiness ai) {
        this.health = health;
        this.ai = ai;
    }

    @GetMapping(value = "/api/v1/system/health", produces = "application/json")
    @Operation(summary = "检查 Java 与 AI 服务就绪状态", operationId = "systemHealth")
    @ApiResponse(responseCode = "200", description = "两个服务均已就绪",
            content = @Content(schema = @Schema(implementation = SystemHealth.class)))
    @ApiResponse(responseCode = "503", description = "至少一个服务未就绪，保留各自的检查结果",
            content = @Content(schema = @Schema(implementation = SystemHealth.class)))
    public ResponseEntity<SystemHealth> check() {
        long start = System.nanoTime();
        var readiness = health.healthForPath("readiness");
        boolean ready = readiness != null && Status.UP.equals(readiness.getStatus());
        var api = new Probe(ready ? State.UP : State.DOWN, elapsed(start));
        start = System.nanoTime();
        var python = new Probe(ai.check(), elapsed(start));
        return ResponseEntity.status(ready && python.status() == State.UP ? 200 : 503)
                .cacheControl(CacheControl.noStore()).body(new SystemHealth(api, python));
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }
}
