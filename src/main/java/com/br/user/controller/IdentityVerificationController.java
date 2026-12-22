package com.br.user.controller;

import com.br.user.dto.IdentityVerificationTokenRequest;
import com.br.user.dto.IdentityVerificationTokenResponse;
import com.br.user.service.IdentityVerificationTokenService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 공용 포트원 본인인증 확인 토큰 발급(API-USR-16) HTTP 진입점.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class IdentityVerificationController {

    private final IdentityVerificationTokenService identityVerificationTokenService;

    @Operation(summary = "API-USR-16 / F-USR-04-1·04-2·09 본인인증 확인 토큰 발급")
    @PostMapping("/auth/identity-verifications")
    public IdentityVerificationTokenResponse issueVerificationToken(
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @Valid @RequestBody IdentityVerificationTokenRequest request
    ) {
        return identityVerificationTokenService.issueVerificationToken(userId, request);
    }
}
