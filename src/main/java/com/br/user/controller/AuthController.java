package com.br.user.controller;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.user.dto.FindLoginIdRequest;
import com.br.user.dto.FindLoginIdResponse;
import com.br.user.dto.KakaoLoginRequest;
import com.br.user.dto.LoginRequest;
import com.br.user.dto.LoginResponse;
import com.br.user.dto.PasswordResetRequest;
import com.br.user.dto.TokenRefreshRequest;
import com.br.user.dto.TokenRefreshResponse;
import com.br.user.service.AccountRecoveryService;
import com.br.user.service.AuthService;
import com.br.user.service.KakaoLoginService;
import com.br.user.service.LogoutService;
import com.br.user.service.TokenRefreshService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 인증(로그인 · 토큰 재발급 · 로그아웃) HTTP 진입점.
 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final KakaoLoginService kakaoLoginService;
    private final TokenRefreshService tokenRefreshService;
    private final LogoutService logoutService;
    private final AccountRecoveryService accountRecoveryService;

    @Operation(summary = "API-USR-11 / F-USR-03 일반 로그인(ID/PW)")
    @PostMapping("/login")
    public LoginResponse login(
        @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
        @Valid @RequestBody LoginRequest request
    ) {
        return authService.login(request, deviceId);
    }

    @Operation(summary = "API-USR-12 / F-USR-03 토큰 재발급")
    @PostMapping("/token/refresh")
    public TokenRefreshResponse refresh(@Valid @RequestBody TokenRefreshRequest request) {
        return tokenRefreshService.refresh(request);
    }

    @Operation(summary = "API-USR-13 / F-USR-03 로그아웃")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(
        @CurrentUser AuthUser user,
        @RequestHeader(value = "X-Session-Id", required = false) String sessionId,
        @RequestHeader(value = "X-Device-Id", required = false) String deviceId
    ) {
        logoutService.logout(user.userId(), sessionId, deviceId);
    }

    @Operation(summary = "API-USR-14 / F-USR-03 카카오 로그인")
    @PostMapping("/kakao/login")
    public LoginResponse kakaoLogin(
        @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
        @Valid @RequestBody KakaoLoginRequest request
    ) {
        return kakaoLoginService.login(request, deviceId);
    }

    @Operation(summary = "API-USR-17 / F-USR-04-1 아이디 찾기")
    @PostMapping("/find-login-id")
    public FindLoginIdResponse findLoginId(@Valid @RequestBody FindLoginIdRequest request) {
        return accountRecoveryService.findLoginId(request);
    }

    @Operation(summary = "API-USR-18 / F-USR-04-2 비밀번호 재설정")
    @PostMapping("/password/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@Valid @RequestBody PasswordResetRequest request) {
        accountRecoveryService.resetPassword(request);
    }
}
