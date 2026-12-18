package com.br.user.controller;

import com.br.user.dto.SignupIdentityRequest;
import com.br.user.dto.SignupStartRequest;
import com.br.user.dto.TermsAgreementRequest;
import com.br.user.service.SignupService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class SignupController {

    private final SignupService signupService;

    @Operation(summary = "API-USR-01 / F-USR-01 아이디 중복 확인")
    @GetMapping("/auth/login-ids/{loginId}/availability")
    public void checkLoginIdAvailability(@PathVariable String loginId) {
        signupService.checkLoginIdAvailability(loginId);
    }

    @Operation(summary = "API-USR-02 / F-USR-01 회원가입 시작")
    @PostMapping("/auth/signup")
    public void startSignup(@Valid @RequestBody SignupStartRequest request) {
        signupService.startSignup(request);
    }

    @Operation(summary = "API-USR-03 / F-USR-07 약관 목록 조회")
    @GetMapping("/terms")
    public void getTerms(@RequestParam(defaultValue = "SIGNUP") String scope) {
        signupService.getTerms(scope);
    }

    @Operation(summary = "API-USR-04 / F-USR-07 약관 동의")
    @PutMapping("/me/terms-agreements")
    public void agreeTerms(@Valid @RequestBody TermsAgreementRequest request) {
        signupService.agreeTerms(request);
    }

    @Operation(summary = "API-USR-05 / F-USR-05 가입 본인인증")
    @PostMapping("/me/identity")
    public void completeIdentityVerification(@Valid @RequestBody SignupIdentityRequest request) {
        signupService.completeIdentityVerification(request);
    }
}
