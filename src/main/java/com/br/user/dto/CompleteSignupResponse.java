package com.br.user.dto;

/**
 * API-USR-08 PUT /api/v1/me/pin 가입 완료 응답 DTO.
 * 성공 시 회원은 ACTIVE가 되며 정식 USER TokenPair를 반환한다(기존 ONBOARDING 토큰 즉시 종료).
 */
public record CompleteSignupResponse(
    String status,
    TokenPair tokens
) {
}
