package com.br.user.controller;

import com.br.user.dto.LoginRequest;
import com.br.user.dto.LoginResponse;
import com.br.user.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 인증(로그인 · 토큰 재발급 · 로그아웃) HTTP 진입점.
 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @Operation(summary = "API-USR-11 / F-USR-03 일반 로그인(ID/PW)")
    @PostMapping("/login")
    public LoginResponse login(
        @RequestHeader(value = "X-Device-Id", required = false) String deviceId,
        @Valid @RequestBody LoginRequest request
    ) {
        return authService.login(request, deviceId);
    }
}
