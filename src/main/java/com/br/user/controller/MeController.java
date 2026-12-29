package com.br.user.controller;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.ChangePasswordRequest;
import com.br.user.dto.KakaoLinkRequest;
import com.br.user.dto.KakaoLinkResponse;
import com.br.user.dto.MeResponse;
import com.br.user.dto.PasswordVerificationRequest;
import com.br.user.dto.PasswordVerificationResponse;
import com.br.user.dto.WithdrawMemberRequest;
import com.br.user.service.KakaoLinkService;
import com.br.user.service.MeQueryService;
import com.br.user.service.MemberWithdrawalService;
import com.br.user.service.PasswordChangeService;
import com.br.user.service.PasswordVerificationService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 카카오 연동·내 정보·비밀번호·탈퇴 HTTP 진입점.
 */
@RestController
@RequestMapping("/api/v1/me")
@RequiredArgsConstructor
public class MeController {

    private final KakaoLinkService kakaoLinkService;
    private final MeQueryService meQueryService;
    private final PasswordVerificationService passwordVerificationService;
    private final PasswordChangeService passwordChangeService;
    private final MemberWithdrawalService memberWithdrawalService;

    @Operation(summary = "API-USR-15 / F-USR-12 카카오 계정 연동")
    @PostMapping("/social/kakao")
    public KakaoLinkResponse linkKakao(
        @CurrentUser AuthUser user,
        @RequestHeader(value = "X-Session-Id", required = false) String sessionId,
        @Valid @RequestBody KakaoLinkRequest request
    ) {
        return kakaoLinkService.link(user, sessionId, request);
    }

    @Operation(summary = "API-USR-19 / F-CTR-03·F-USR-01 내 정보 조회")
    @GetMapping
    public ResponseEntity<MeResponse> getMe(
        @RequestHeader(value = "X-User-Id", required = false) String rawUserId
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(meQueryService.getMe(parseUserId(rawUserId)));
    }

    @Operation(summary = "API-USR-24 / F-USR-13·F-USR-10 현재 비밀번호 확인")
    @PostMapping("/password/verifications")
    public ResponseEntity<PasswordVerificationResponse> verifyPassword(
        @CurrentUser AuthUser user,
        @Valid @RequestBody PasswordVerificationRequest request
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(passwordVerificationService.verifyCurrentPassword(user.userId(), request));
    }

    @Operation(summary = "API-USR-21 / F-USR-13 비밀번호 변경")
    @PutMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(
        @CurrentUser AuthUser user,
        @RequestHeader(value = "X-Session-Id", required = false) String sessionId,
        @Valid @RequestBody ChangePasswordRequest request
    ) {
        passwordChangeService.changePassword(user.userId(), sessionId, request);
    }

    @Operation(summary = "API-USR-22 / F-USR-10 회원 탈퇴")
    @PostMapping("/withdrawal")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(
        @CurrentUser AuthUser user,
        @RequestHeader(value = "X-Session-Id", required = false) String sessionId,
        @Valid @RequestBody WithdrawMemberRequest request
    ) {
        memberWithdrawalService.withdraw(user.userId(), sessionId, request);
    }

    private static long parseUserId(String rawUserId) {
        if (rawUserId == null || rawUserId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        try {
            long parsed = Long.parseLong(rawUserId.strip());
            if (parsed <= 0) {
                throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
    }
}
