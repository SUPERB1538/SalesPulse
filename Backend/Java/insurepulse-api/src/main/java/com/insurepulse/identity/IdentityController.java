package com.insurepulse.identity;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class IdentityController {
    private final AccountService accounts;

    public IdentityController(AccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping(value = "/api/v1/auth/me", produces = "application/json")
    @Operation(summary = "读取当前业务账户和有效组织归属", operationId = "currentAccount")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "当前业务账户",
            content = @Content(schema = @Schema(implementation = AccountService.AccountProfile.class)))
    @ApiResponse(responseCode = "401", description = "访问令牌缺失或无效", content = @Content)
    @ApiResponse(responseCode = "403", description = "无有效业务账户或团队归属", content = @Content)
    public ResponseEntity<AccountService.AccountProfile> me(@AuthenticationPrincipal Jwt jwt) {
        return accounts.findCurrent(jwt.getClaimAsString("iss"), jwt.getSubject())
                .map(profile -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile))
                .orElseGet(() -> ResponseEntity.status(403).cacheControl(CacheControl.noStore()).build());
    }

    public record Identity(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String issuer,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String subject) {}

    @GetMapping(value = "/api/v1/auth/identity", produces = "application/json")
    @Operation(summary = "获取当前登录身份", operationId = "currentIdentity")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "已验证的签发者和主体标识",
            content = @Content(schema = @Schema(implementation = Identity.class)))
    @ApiResponse(responseCode = "401", description = "访问令牌缺失或无效", content = @Content)
    public ResponseEntity<Identity> identity(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Identity(jwt.getClaimAsString("iss"), jwt.getSubject()));
    }
}
