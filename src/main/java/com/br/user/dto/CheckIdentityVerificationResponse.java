package com.br.user.dto;

import java.time.Instant;

/**
 * INT-USR-04 서명자 포트원 본인인증 CI 대조 응답 DTO.
 *
 * @param match      본인인증 완료·유효시간 이내·CI 일치 및 재사용 검증 통과 여부
 * @param verifiedAt 포트원 인증 완료 시각 (match=false이면 null)
 */
public record CheckIdentityVerificationResponse(
    boolean match,
    Instant verifiedAt
) {
}
