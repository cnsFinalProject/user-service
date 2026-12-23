package com.br.user.controller;

import com.br.user.dto.LoginIdAvailabilityResponse;
import com.br.user.dto.SignupIdentityRequest;
import com.br.user.dto.SignupIdentityResponse;
import com.br.user.dto.SignupStartRequest;
import com.br.user.dto.SignupStartResponse;
import com.br.user.dto.TermsAgreementRequest;
import com.br.user.dto.TermsAgreementResponse;
import com.br.user.dto.TermsListResponse;
import com.br.user.service.SignupService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원가입(API-USR-01~05) HTTP 진입점.
 * 요청 경로 매핑과 입력 형식 검증(@Valid, @Pattern)만 담당하고, 실제 업무 판단은 SignupService에 위임한다.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class SignupController {

    private final SignupService signupService;

    /**
     * API-USR-01: 아이디 중복 확인 (조회 전용, 예약하지 않음).
     * 형식 위반 시 common의 GlobalExceptionHandler가 자동으로 400 VALIDATION_FAILED를 반환한다.
     */
    @Operation(summary = "API-USR-01 / F-USR-01 아이디 중복 확인")
    @GetMapping("/auth/login-ids/{loginId}/availability")
    public LoginIdAvailabilityResponse checkLoginIdAvailability(
        @PathVariable
        @Pattern(regexp = "^[a-z0-9]{4,20}$", message = "아이디는 4~20자의 영문 소문자와 숫자만 사용할 수 있습니다.")
        String loginId
    ) {
        return signupService.checkLoginIdAvailability(loginId);
    }

    /**
     * API-USR-02: 회원가입 시작 (201 Created).
     * 아이디·비밀번호를 검증해 Valkey에 30분 임시 예약하고, SIGNUP 전용 토큰을 반환한다.
     */
    @Operation(summary = "API-USR-02 / F-USR-01 회원가입 시작")
    @PostMapping("/auth/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public SignupStartResponse startSignup(@Valid @RequestBody SignupStartRequest request) {
        return signupService.startSignup(request);
    }

    @Operation(summary = "API-USR-03 / F-USR-07 약관 목록 조회")
    @GetMapping("/terms")
    public TermsListResponse getTerms(@RequestParam(defaultValue = "SIGNUP") String scope) {
        return signupService.getTerms(scope);
    }

    @Operation(summary = "API-USR-04 / F-USR-07 약관 동의")
    @PutMapping("/me/terms-agreements")
    public TermsAgreementResponse agreeTerms(
        @RequestHeader(value = "X-Signup-Id", required = false) String signupId,
        @Valid @RequestBody TermsAgreementRequest request
    ) {
        return signupService.agreeTerms(signupId, request);
    }

    @Operation(summary = "API-USR-05 / F-USR-05 가입 본인인증")
    @PostMapping("/me/identity")
    public SignupIdentityResponse completeIdentityVerification(
        @RequestHeader(value = "X-Signup-Id", required = false) String signupId,
        @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
        @Valid @RequestBody SignupIdentityRequest request
    ) {
        return deviceId == null
            ? signupService.completeIdentityVerification(signupId, request)
            : signupService.completeIdentityVerification(signupId, deviceId, request);
    }
}
