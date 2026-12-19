package com.br.user.dto;

import java.time.Instant;

/**
 * API-USR-04 PUT /api/v1/me/terms-agreements 응답 DTO.
 * 프론트는 반환된 identityVerificationId로 포트원 본인인증 창을 열고 API-USR-05에 전달한다.
 */
public record TermsAgreementResponse(
    Instant agreedAt,
    String nextStep,
    String identityVerificationId
) {
}
