package com.br.user.dto;

/**
 * API-USR-05 POST /api/v1/me/identity 응답 DTO.
 * 신규 PENDING 생성 또는 유효한 기존 PENDING 재개 시 ONBOARDING 전용 TokenPair를 반환한다.
 */
public record SignupIdentityResponse(
    String status,
    String nextStep,
    String name,
    String birthDateMasked,
    String phoneMasked,
    TokenPair tokens,
    String resumeLoginId
) {
}
