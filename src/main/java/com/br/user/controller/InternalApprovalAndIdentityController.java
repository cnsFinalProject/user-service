package com.br.user.controller;

import com.br.user.dto.CheckIdentityVerificationRequest;
import com.br.user.dto.CheckIdentityVerificationResponse;
import com.br.user.dto.ConsumePinApprovalRequest;
import com.br.user.dto.ConsumePinApprovalResponse;
import com.br.user.service.PinApprovalService;
import com.br.user.service.SignerIdentityCheckService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내부 서비스 간 PIN 승인 토큰 소비(INT-USR-03) · 서명자 본인인증 확인(INT-USR-04) HTTP 진입점 (WBS 3.2.6.2).
 *
 * <p>{@code /internal/**} 경로는 Gateway에서 외부 차단되며 {@code common-web}의
 * {@code ServiceTokenInterceptor}가 {@code X-Service-Token} 헤더를 검증한다.
 */
@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
public class InternalApprovalAndIdentityController {

    private final PinApprovalService pinApprovalService;
    private final SignerIdentityCheckService signerIdentityCheckService;

    @Operation(summary = "INT-USR-03 / F-TR-02·04 PIN 1회용 승인 토큰 소비 및 작업 멱등 확인")
    @PostMapping("/approvals/consume")
    public ConsumePinApprovalResponse consumePinApproval(@Valid @RequestBody ConsumePinApprovalRequest request) {
        return pinApprovalService.consumeApprovalToken(request);
    }

    @Operation(summary = "INT-USR-04 / F-CTR-18·28 서명자 포트원 본인인증 CI 대조")
    @PostMapping("/identity-verifications/check")
    public CheckIdentityVerificationResponse checkSignerIdentity(
        @Valid @RequestBody CheckIdentityVerificationRequest request
    ) {
        return signerIdentityCheckService.checkSignerIdentity(request);
    }
}
