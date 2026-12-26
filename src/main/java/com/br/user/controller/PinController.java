package com.br.user.controller;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.user.dto.ChangePinRequest;
import com.br.user.dto.CompleteSignupRequest;
import com.br.user.dto.CompleteSignupResponse;
import com.br.user.dto.PinApprovalRequest;
import com.br.user.dto.PinApprovalResponse;
import com.br.user.service.PinApprovalService;
import com.br.user.service.PinChangeService;
import com.br.user.service.SignupCompleteService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 송금·상환 PIN 및 가입 완료(API-USR-08) HTTP 진입점.
 */
@RestController
@RequestMapping("/api/v1/me/pin")
@RequiredArgsConstructor
public class PinController {

    private final SignupCompleteService signupCompleteService;
    private final PinApprovalService pinApprovalService;
    private final PinChangeService pinChangeService;

    @Operation(summary = "API-USR-08 / F-USR-08-2 가입 완료(주계좌 확정 · PIN 설정 · ACTIVE 전환)")
    @PutMapping
    public CompleteSignupResponse completeSignup(
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestHeader(value = "X-Session-Id", required = false) String sessionId,
        @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
        @Valid @RequestBody CompleteSignupRequest request
    ) {
        return deviceId == null
            ? signupCompleteService.completeSignup(userId, sessionId, request)
            : signupCompleteService.completeSignup(userId, sessionId, deviceId, request);
    }

    @Operation(summary = "API-USR-09 / F-TR-02·04·F-USR-15 PIN 인증 및 1회용 승인 토큰 발급")
    @PostMapping("/approvals")
    public PinApprovalResponse issueApprovalToken(
        @CurrentUser AuthUser user,
        @Valid @RequestBody PinApprovalRequest request
    ) {
        return pinApprovalService.issueApprovalToken(user.userId(), request);
    }

    @Operation(summary = "API-USR-23 / F-USR-15 PIN 변경")
    @PatchMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePin(
        @CurrentUser AuthUser user,
        @Valid @RequestBody ChangePinRequest request
    ) {
        pinChangeService.changePin(user.userId(), request);
    }
}
