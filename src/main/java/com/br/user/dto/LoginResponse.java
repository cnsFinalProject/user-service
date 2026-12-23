package com.br.user.dto;

/**
 * API-USR-11 일반 로그인 및 API-USR-14 카카오 로그인 공통 응답 DTO.
 * ACTIVE 회원은 USER 토큰과 nextStep=NONE, PENDING 회원은 ONBOARDING 토큰과 nextStep=ACCOUNT를 반환한다.
 */
public record LoginResponse(
    TokenPair tokens,
    String status,
    String nextStep,
    boolean replacedOtherDevice
) {
}
