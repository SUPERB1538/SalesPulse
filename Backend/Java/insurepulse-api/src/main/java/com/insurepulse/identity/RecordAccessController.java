package com.insurepulse.identity;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/access/records")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "401", description = "访问令牌缺失或无效", content = @Content)
@ApiResponse(responseCode = "403", description = "无有效业务账户或团队归属", content = @Content)
public class RecordAccessController {
    private final RecordAccessService records;

    public RecordAccessController(RecordAccessService records) {
        this.records = records;
    }

    @GetMapping
    @Operation(summary = "列出当前账户可见的示例记录", operationId = "visibleRecords")
    @ApiResponse(responseCode = "200", description = "可见记录", useReturnTypeSchema = true)
    public ResponseEntity<List<RecordAccessService.Summary>> list(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(records.list(jwt.getClaimAsString("iss"), jwt.getSubject()));
    }

    @GetMapping("/{id}")
    @Operation(summary = "查询一条可见的示例记录", operationId = "visibleRecord")
    @ApiResponse(responseCode = "200", description = "可见记录详情", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "404", description = "记录不存在或不可见", content = @Content)
    public ResponseEntity<RecordAccessService.Detail> detail(@AuthenticationPrincipal Jwt jwt,
                                                              @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(records.detail(jwt.getClaimAsString("iss"), jwt.getSubject(), id));
    }
}
